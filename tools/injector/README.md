# Android .so injector — two routes

Get your `libpayload.so` running inside a target process. Pick the route by what access you have.

| Route | Needs | UI | Works on |
|-------|-------|----|----------|
| **A. ptrace** (`injector.c`) | **root** (real root, or inside a rooted VMOS) | none | any running process |
| **B. APK patch** (`patch_apk.sh`) | **nothing** — no root, no VMOS | none | apps you can reinstall |

Both are headless. The payload's constructor (`payload.c`) fires the moment it loads — logs `inject` to logcat and appends to `/data/local/tmp/injected.txt`.

Build the payload once, with bare Termux clang (no NDK needed):

```bash
pkg install clang
clang -O2 -shared -fPIC payload.c -o libpayload.so
```

---

## Route A — ptrace injection (needs root)

Drives a live process through `mmap` + `dlopen` by hijacking its registers, catching the return at a `BRK` planted in libc, then restoring everything. `shell`-uid (plain wireless debugging) can only ptrace **debuggable** apps; real targets need root — a rooted phone, or run it from the `su` shell **inside VMOS**.

```bash
clang -O2 -std=c11 injector.c -o injector      # Termux, on-device, arm64
su -c './injector com.target.app /path/libpayload.so'   # pid or process name
```

Notes: arm64 only (32-bit needs a different register layout). On Android 7+ if `dlopen` returns NULL it's the linker namespace — drop the `.so` in the target's `nativeLibraryDir` or switch the call to `android_dlopen_ext`. SELinux `enforcing` can block ptrace even as root.

---

## Route B — APK patch (no root, no UI) ← the no-VMOS path

No ptrace at all. Unpack the target, drop your `.so` inside, splice one `System.loadLibrary` into its startup, repack, sign, install. The app loads your code itself on launch.

```bash
pkg install apktool apksigner openjdk-17 zipalign
./patch_apk.sh target.apk libpayload.so        # -> patched.apk
# uninstall the original (signature differs), then install patched.apk
adb logcat -s inject        # or: cat /data/local/tmp/injected.txt
```

`inject_loadlib.py` finds the right entry point automatically: the custom **Application** class if the app has one (loads earliest), else the **launcher Activity**, and injects the load into its static initializer (`<clinit>`) — the idiomatic JNI load point, so no `onCreate`/super juggling.

Getting the APK to patch: `adb shell pm path com.target.app` → `adb pull <path>`. Split APKs (multiple `base`/`split_*`) need merging first (SAI, or `apkeditor m`).

### Trade-offs — read these
- **Re-signing breaks the Play signature.** The patched app won't update through the Play Store, and anything doing signature or Play-Integrity checks will notice. Fine for offline/solo apps; a wall for hardened online ones.
- **`apktool b` can choke** on some apps' resources. If it does, do the same three steps by hand in **MT Manager** (decompile → add `lib/arm64-v8a/libpayload.so` + the `loadLibrary` smali → sign), or use **LSPatch** (turnkey no-root Xposed) instead.
- **No overlay, no menu** — your `.so` is just running. Make it *do* something by filling in `payload.c`'s constructor.
