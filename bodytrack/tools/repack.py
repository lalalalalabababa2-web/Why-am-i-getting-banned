#!/usr/bin/env python3
"""Builds an unsigned APK: the original shell (code, resources) with a new
manifest and a new web app in assets/web.

usage: repack.py ORIGINAL.apk WEB_DIST_DIR MANIFEST OUT.apk
"""
import os
import sys
import zipfile

# Already compressed or barely compressible: store them, so the WebView can
# read them without inflating. resources.arsc must be stored for API 30+.
STORE = (".png", ".webp", ".woff", ".woff2", ".task", ".onnx", "resources.arsc")
EPOCH = (1980, 1, 1, 0, 0, 0)


def add(out, name, payload):
    info = zipfile.ZipInfo(name, EPOCH)
    info.compress_type = zipfile.ZIP_STORED if name.endswith(STORE) else zipfile.ZIP_DEFLATED
    info.external_attr = 0o644 << 16
    out.writestr(info, payload, compresslevel=9)


def main():
    original, dist, manifest, target = sys.argv[1:5]
    with zipfile.ZipFile(original) as src, zipfile.ZipFile(target, "w") as out:
        add(out, "AndroidManifest.xml", open(manifest, "rb").read())
        for entry in src.infolist():
            name = entry.filename
            if name == "AndroidManifest.xml" or name.startswith(("META-INF/", "assets/web/")):
                continue
            add(out, name, src.read(entry))
        for root, _, files in os.walk(dist):
            for file in sorted(files):
                path = os.path.join(root, file)
                rel = os.path.relpath(path, dist).replace(os.sep, "/")
                add(out, f"assets/web/{rel}", open(path, "rb").read())


if __name__ == "__main__":
    main()
