// Android arm64 (aarch64) .so injector  —  C11, Android NDK, API 24+
// Build: ./build.sh     Run: see README.md     Requires: root on the device.
//
// How it works: PTRACE_ATTACH stops the target, we snapshot its registers, then
// drive the target's own PC through mmap() (to get a scratch page for the path
// string) and dlopen() by loading x0..x7 and catching the return at a BRK we
// plant in libc. Register/base-offset math is identical in both processes
// because the same libc/libdl are mapped in each; only the load base differs.

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <dirent.h>
#include <fcntl.h>
#include <signal.h>          // SIGTRAP
#include <dlfcn.h>
#include <elf.h>              // NT_PRSTATUS
#include <sys/mman.h>
#include <sys/ptrace.h>
#include <sys/uio.h>          // struct iovec
#include <sys/user.h>        // struct user_regs_struct
#include <sys/wait.h>
#include <sys/types.h>

#define BRK_A64   0xD4200000u            // BRK #0
#define RTLD_NOW_ 0x00002                // Android bionic RTLD_NOW

// ---- /proc/<pid>/maps helpers -------------------------------------------------

// First load base of a module whose path contains `name`. want_exec picks the
// first r-x mapping (used as a safe place to plant our BRK trap). pid<0 == self.
static uintptr_t module_base(pid_t pid, const char *name, int want_exec) {
    char path[64];
    if (pid < 0) snprintf(path, sizeof path, "/proc/self/maps");
    else         snprintf(path, sizeof path, "/proc/%d/maps", pid);

    FILE *f = fopen(path, "r");
    if (!f) return 0;

    char line[512];
    uintptr_t base = 0;
    while (fgets(line, sizeof line, f)) {
        if (!strstr(line, name)) continue;
        char *sp = strchr(line, ' ');               // space right after addr range
        if (want_exec && (!sp || sp[3] != 'x')) continue;  // perms = " r-xp"
        base = (uintptr_t)strtoull(line, NULL, 16);
        break;
    }
    fclose(f);
    return base;
}

// Translate a function pointer in *our* address space to the target's, via the
// shared module's differing load base.
static uintptr_t remote_addr(pid_t pid, const char *module, void *local_fn) {
    uintptr_t local_base  = module_base(-1,  module, 0);
    uintptr_t remote_base = module_base(pid, module, 0);
    if (!local_base || !remote_base) return 0;
    return remote_base + ((uintptr_t)local_fn - local_base);
}

// ---- register + memory access ------------------------------------------------

static int get_regs(pid_t pid, struct user_regs_struct *r) {
    struct iovec iov = { r, sizeof *r };
    return ptrace(PTRACE_GETREGSET, pid, (void *)NT_PRSTATUS, &iov);
}
static int set_regs(pid_t pid, struct user_regs_struct *r) {
    struct iovec iov = { r, sizeof *r };
    return ptrace(PTRACE_SETREGSET, pid, (void *)NT_PRSTATUS, &iov);
}

static void poke_mem(pid_t pid, uintptr_t addr, const void *buf, size_t len) {
    const uint8_t *p = buf;
    size_t i = 0;
    for (; i + sizeof(long) <= len; i += sizeof(long)) {
        long w;
        memcpy(&w, p + i, sizeof(long));
        ptrace(PTRACE_POKEDATA, pid, (void *)(addr + i), (void *)w);
    }
    if (i < len) {                                   // tail: read-modify-write
        long w = ptrace(PTRACE_PEEKDATA, pid, (void *)(addr + i), 0);
        memcpy(&w, p + i, len - i);
        ptrace(PTRACE_POKEDATA, pid, (void *)(addr + i), (void *)w);
    }
}

// ---- remote call -------------------------------------------------------------

// Run target: func(args...). LR -> brk_site (a BRK in libc) so the call returns
// straight into our trap, AND so bionic's dlopen caller-check sees a libc caller
// (system namespace). Return value comes back in x0.
static int remote_call(pid_t pid, const struct user_regs_struct *saved,
                       uintptr_t func, const uintptr_t *args, int nargs,
                       uintptr_t brk_site, uintptr_t *out) {
    struct user_regs_struct regs = *saved;
    for (int i = 0; i < nargs && i < 8; i++) regs.regs[i] = args[i];
    regs.pc       = func;
    regs.regs[30] = brk_site;        // x30 == LR
    regs.sp      &= ~0xFUL;          // AArch64 ABI: 16-byte aligned SP

    if (set_regs(pid, &regs) != 0)           return -1;
    if (ptrace(PTRACE_CONT, pid, 0, 0) != 0) return -1;

    int status;
    if (waitpid(pid, &status, 0) < 0)              return -1;
    if (WIFEXITED(status) || WIFSIGNALED(status))  return -1;
    if (WSTOPSIG(status) != SIGTRAP)               return -2;  // crashed mid-call

    struct user_regs_struct after;
    if (get_regs(pid, &after) != 0) return -1;
    *out = after.regs[0];
    return 0;
}

// ---- target resolution -------------------------------------------------------

static pid_t find_pid(const char *name) {
    for (const char *c = name; *c; c++)
        if (*c < '0' || *c > '9') goto by_name;
    return (pid_t)atoi(name);                        // all digits == literal PID

by_name:;
    DIR *d = opendir("/proc");
    if (!d) return -1;
    struct dirent *e;
    pid_t found = -1;
    while ((e = readdir(d))) {
        if (e->d_name[0] < '0' || e->d_name[0] > '9') continue;
        char p[64];
        snprintf(p, sizeof p, "/proc/%s/cmdline", e->d_name);
        FILE *f = fopen(p, "r");
        if (!f) continue;
        char buf[256] = {0};
        fread(buf, 1, sizeof buf - 1, f);            // argv[0] == package name
        fclose(f);
        if (buf[0] && (strcmp(buf, name) == 0 || strstr(buf, name))) {
            found = (pid_t)atoi(e->d_name);
            break;
        }
    }
    closedir(d);
    return found;
}

// ---- main --------------------------------------------------------------------

int main(int argc, char **argv) {
    if (argc != 3) {
        fprintf(stderr, "usage: %s <pid|process-name> <absolute /path/to/lib.so>\n", argv[0]);
        return 2;
    }

    pid_t pid = find_pid(argv[1]);
    if (pid <= 0) { fprintf(stderr, "[-] target '%s' not found\n", argv[1]); return 1; }

    const char *lib = argv[2];
    if (lib[0] != '/') { fprintf(stderr, "[-] use an absolute .so path\n"); return 1; }
    if (access(lib, R_OK) != 0) { perror("[-] cannot read lib"); return 1; }

    printf("[*] target pid=%d  lib=%s\n", pid, lib);

    if (ptrace(PTRACE_ATTACH, pid, 0, 0) != 0) { perror("[-] PTRACE_ATTACH"); return 1; }
    int st;
    waitpid(pid, &st, 0);

    int rc = 1;
    struct user_regs_struct saved;
    if (get_regs(pid, &saved) != 0) { perror("[-] GETREGSET"); goto detach; }

    uintptr_t brk_site = module_base(pid, "libc.so", 1);
    uintptr_t r_mmap   = remote_addr(pid, "libc.so",  (void *)mmap);
    uintptr_t r_dlopen = remote_addr(pid, "libdl.so", (void *)dlopen);
    if (!brk_site || !r_mmap || !r_dlopen) {
        fprintf(stderr, "[-] could not locate libc/libdl in target\n");
        goto restore;
    }

    // Plant BRK #0 at libc's first executable word (restored before detach).
    long orig_word = ptrace(PTRACE_PEEKTEXT, pid, (void *)brk_site, 0);
    long brk_word  = (orig_word & ~0xFFFFFFFFL) | (long)BRK_A64;
    ptrace(PTRACE_POKETEXT, pid, (void *)brk_site, (void *)brk_word);

    // 1) mmap a scratch page in the target for the path string.
    uintptr_t scratch = 0;
    uintptr_t margs[6] = { 0, 0x1000, PROT_READ | PROT_WRITE,
                           MAP_ANONYMOUS | MAP_PRIVATE, 0, 0 };
    if (remote_call(pid, &saved, r_mmap, margs, 6, brk_site, &scratch) != 0 ||
        (intptr_t)scratch <= 0) {
        fprintf(stderr, "[-] remote mmap failed\n");
        ptrace(PTRACE_POKETEXT, pid, (void *)brk_site, (void *)orig_word);
        goto restore;
    }
    printf("[*] scratch @ %p\n", (void *)scratch);

    // 2) write the library path, 3) remote dlopen it.
    poke_mem(pid, scratch, lib, strlen(lib) + 1);
    uintptr_t handle = 0;
    uintptr_t dargs[2] = { scratch, RTLD_NOW_ };
    remote_call(pid, &saved, r_dlopen, dargs, 2, brk_site, &handle);

    ptrace(PTRACE_POKETEXT, pid, (void *)brk_site, (void *)orig_word);  // un-plant BRK

    if (handle) { printf("[+] injected, dlopen handle = %p\n", (void *)handle); rc = 0; }
    else        fprintf(stderr, "[-] dlopen returned NULL (namespace/path — see README)\n");

restore:
    set_regs(pid, &saved);
detach:
    ptrace(PTRACE_DETACH, pid, 0, 0);
    return rc;
}
