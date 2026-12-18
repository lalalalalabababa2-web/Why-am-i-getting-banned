#!/usr/bin/env python3
# Splice System.loadLibrary("<name>") into an apktool-decompiled app so the app
# loads our payload .so itself at startup. Injected into the static initializer
# (<clinit>) of the custom Application class if the app has one (runs earliest),
# otherwise the launcher Activity. <clinit> is the idiomatic JNI load point, so
# this avoids touching onCreate / super-calls.
#
# Usage: inject_loadlib.py <apktool_work_dir> <lib_basename>
# Exit 0 on success, non-zero with a message on failure.

import os
import re
import sys
import glob
import xml.etree.ElementTree as ET

ANDROID = "http://schemas.android.com/apk/res/android"
A_NAME = f"{{{ANDROID}}}name"


def die(msg):
    print(f"[-] {msg}", file=sys.stderr)
    sys.exit(1)


def abs_class(name, pkg):
    """Manifest class name -> sm-style path 'com/foo/Bar' (no L; or .Bar form)."""
    if name.startswith("."):
        name = pkg + name
    elif "." not in name:
        name = pkg + "." + name
    return name.replace(".", "/")


def find_smali(work, class_path):
    for d in sorted(glob.glob(os.path.join(work, "smali*"))):
        p = os.path.join(d, class_path + ".smali")
        if os.path.isfile(p):
            return p
    return None


def launcher_and_app(manifest):
    tree = ET.parse(manifest)
    root = tree.getroot()
    pkg = root.get("package")
    app = root.find("application")
    app_name = app.get(A_NAME) if app is not None else None

    launcher = None
    for tag in ("activity", "activity-alias"):
        for a in app.findall(tag):
            for f in a.findall("intent-filter"):
                acts = {x.get(A_NAME) for x in f.findall("action")}
                cats = {x.get(A_NAME) for x in f.findall("category")}
                if ("android.intent.action.MAIN" in acts and
                        "android.intent.category.LAUNCHER" in cats):
                    launcher = (a.get(f"{{{ANDROID}}}targetActivity")
                                if tag == "activity-alias" else a.get(A_NAME))
                    break
            if launcher:
                break
        if launcher:
            break
    return pkg, app_name, launcher


def load_lines(reg, name):
    """Two smali lines that load the library using register v<reg>."""
    cs = f'    const-string v{reg}, "{name}"\n'
    if reg < 16:
        inv = (f'    invoke-static {{v{reg}}}, '
               f'Ljava/lang/System;->loadLibrary(Ljava/lang/String;)V\n')
    else:  # {} form only addresses v0..v15; use the range form above that
        inv = (f'    invoke-static/range {{v{reg} .. v{reg}}}, '
               f'Ljava/lang/System;->loadLibrary(Ljava/lang/String;)V\n')
    return cs + inv


def patch_clinit(path, name):
    with open(path, "r", encoding="utf-8") as fh:
        text = fh.read()

    m = re.search(r"^\.method static constructor <clinit>\(\)V\s*$",
                  text, re.MULTILINE)
    if m:
        # Existing <clinit>: bump .locals, insert right after it.
        start = m.end()
        loc = re.search(r"\n\s*\.locals (\d+)", text[start:])
        if not loc:
            die(f"<clinit> in {path} has no .locals line")
        n = int(loc.group(1))
        at = start + loc.end()
        head = re.sub(r"\.locals \d+", f".locals {n + 1}",
                      text[start:at], count=1)
        new = text[:start] + head + "\n" + load_lines(n, name) + text[at:]
    else:
        # No <clinit>: create one. Insert before the first method, else at EOF.
        method = f"""
.method static constructor <clinit>()V
    .locals 1
{load_lines(0, name)}    return-void
.end method
"""
        anchor = re.search(r"^# direct methods\s*$", text, re.MULTILINE)
        if anchor:
            pos = anchor.end()
            new = text[:pos] + "\n" + method + text[pos:]
        else:
            fm = re.search(r"^\.method ", text, re.MULTILINE)
            if fm:
                new = text[:fm.start()] + method.lstrip("\n") + "\n\n" + text[fm.start():]
            else:
                new = text.rstrip("\n") + "\n\n" + method

    with open(path, "w", encoding="utf-8") as fh:
        fh.write(new)


def main():
    if len(sys.argv) != 3:
        die("usage: inject_loadlib.py <apktool_work_dir> <lib_basename>")
    work, name = sys.argv[1], sys.argv[2]

    manifest = os.path.join(work, "AndroidManifest.xml")
    if not os.path.isfile(manifest):
        die(f"no AndroidManifest.xml under {work} (is it an apktool dir?)")

    pkg, app_name, launcher = launcher_and_app(manifest)
    if not pkg:
        die("manifest has no package attribute")

    for label, cls in (("Application", app_name), ("launcher activity", launcher)):
        if not cls:
            continue
        smali = find_smali(work, abs_class(cls, pkg))
        if smali:
            patch_clinit(smali, name)
            print(f"[+] injected loadLibrary(\"{name}\") into {label} {cls}")
            print(f"    -> {smali}")
            return
        print(f"[*] {label} {cls}: smali not found, trying next", file=sys.stderr)

    die("could not locate a class to patch (no custom Application or launcher "
        "smali). Point me at the target and I'll pick the entry point by hand.")


if __name__ == "__main__":
    main()
