// Payload .so. Two ways in load it: ptrace-injected by injector.c (root/VMOS),
// or baked into a target APK via patch_apk.sh (no root, no UI). Either way the
// constructor runs the instant the process maps it.
//
// Dependency-free so bare Termux clang builds it:
//   clang -O2 -shared -fPIC payload.c -o libpayload.so
// liblog is loaded at runtime, not link time, so no NDK/-llog needed.

#include <dlfcn.h>
#include <stdio.h>
#include <unistd.h>

typedef int (*log_fn)(int prio, const char *tag, const char *fmt, ...);

__attribute__((constructor))
static void on_load(void) {
    int pid = getpid();

    // Log to logcat if liblog is around (it is, inside any real app).
    void *h = dlopen("liblog.so", RTLD_NOW);
    if (h) {
        log_fn p = (log_fn)dlsym(h, "__android_log_print");
        if (p) p(4 /*INFO*/, "inject", "payload live in pid %d", pid);
    }

    // File fallback so you can confirm even without logcat.
    FILE *f = fopen("/data/local/tmp/injected.txt", "a");
    if (f) { fprintf(f, "payload live in pid %d\n", pid); fclose(f); }

    // You are now executing inside the target. Hook / patch / scan from here.
}
