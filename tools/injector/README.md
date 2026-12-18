# Android arm64 .so injector

- **Language:** C11 (injector), C payload
- **Toolchain:** Android NDK r25+ (clang), target API 24+, `arm64-v8a` only
- **Needs:** a **rooted** device/emulator (`su`). ptrace of another app's process is denied to non-root on stock Android.

## How it works (the 3-line version)

1. `PTRACE_ATTACH` freezes the target; we snapshot its registers.
2. We point the target's own PC at `mmap` (scratch page for the path), then `dlopen`, passing args in `x0..x7` and catching the return at a one-word `BRK` we temporarily plant in libc. Function addresses are found by taking our own `&mmap`/`&dlopen` and rebasing by the difference in libc/libdl load addresses between the two processes.
3. We un-plant the BRK, restore the original registers, and detach — the target keeps running, now with your `.so` loaded. Its constructor fires immediately.

## Build

```bash
export ANDROID_NDK_HOME=/path/to/android-ndk   # r25 or newer
./build.sh
```

Produces `injector` and `libpayload.so`.

## Run

```bash
adb push injector libpayload.so /data/local/tmp/
adb shell su -c '
  chmod 755 /data/local/tmp/injector
  chmod 644 /data/local/tmp/libpayload.so
  /data/local/tmp/injector com.target.app /data/local/tmp/libpayload.so
'
```

First arg is a **PID or a process name** (the app's package = its `argv[0]`). Watch it land:

```bash
adb logcat -s injector-payload
adb shell cat /data/local/tmp/injected.txt
```

## Caveats (read before debugging)

- **arm64 only.** 32-bit targets use a different `user_regs_struct` and arg layout. Check the target: `adb shell cat /proc/<pid>/maps | grep -c lib64`.
- **`dlopen` namespace.** On Android 7+, bionic restricts which paths a namespace may load. We set the return address (`LR`) inside libc so the linker treats the call as a system caller, which is permissive on most rooted builds — but if `dlopen` returns NULL, the usual fixes are: put the `.so` in the target's own `nativeLibraryDir`, or swap the `dlopen` call for `android_dlopen_ext` with an explicit namespace.
- **SELinux.** Some hardened/production builds block ptrace even as root (`enforcing` + `init` domain). `adb shell su -c 'setenforce 0'` on a dev device confirms whether SELinux is the blocker.
- **Timing.** If the target is mid-syscall when attached the call can return `-2` (crashed mid-call); re-run, or inject right after the process spawns.
