// Sample payload loaded by injector.c. Its constructor runs the instant the
// target dlopen()s it, so a successful inject is visible in logcat + a file.
// Build: compiled as libpayload.so by build.sh.

#include <android/log.h>
#include <stdio.h>
#include <unistd.h>

__attribute__((constructor))
static void on_load(void) {
    int pid = getpid();
    __android_log_print(ANDROID_LOG_INFO, "injector-payload",
                        "payload loaded into pid %d", pid);

    FILE *f = fopen("/data/local/tmp/injected.txt", "a");
    if (f) {
        fprintf(f, "payload running inside pid %d\n", pid);
        fclose(f);
    }
    // From here you're executing inside the target: hook, patch, scan, whatever.
}
