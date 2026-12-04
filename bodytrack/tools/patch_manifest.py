#!/usr/bin/env python3
"""Patches a compiled (binary XML) AndroidManifest.xml in place of rebuilding it.

Replaces strings in the string pool (same length only, so no offsets move) and
sets android:versionCode.

usage: patch_manifest.py IN OUT [--replace OLD=NEW ...] [--version-code N]
"""
import argparse
import struct
import sys

RES_STRING_POOL = 0x0001
RES_XML_START_ELEMENT = 0x0102
UTF8_FLAG = 0x100
TYPE_INT_DEC = 0x10


def read_pool(data, offset):
    _, header_size, _ = struct.unpack_from("<HHI", data, offset)
    count, _, flags, strings_start, _ = struct.unpack_from("<IIIII", data, offset + 8)
    if flags & UTF8_FLAG:
        sys.exit("UTF-8 string pools are not supported")
    offsets = struct.unpack_from(f"<{count}I", data, offset + header_size)
    strings = []
    for o in offsets:
        p = offset + strings_start + o
        (n,) = struct.unpack_from("<H", data, p)
        p += 2
        if n & 0x8000:
            (low,) = struct.unpack_from("<H", data, p)
            n = ((n & 0x7FFF) << 16) | low
            p += 2
        strings.append((p, data[p : p + 2 * n].decode("utf-16le")))
    return strings


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("src")
    ap.add_argument("dst")
    ap.add_argument("--replace", action="append", default=[], metavar="OLD=NEW")
    ap.add_argument("--version-code", type=int)
    args = ap.parse_args()

    data = bytearray(open(args.src, "rb").read())
    file_type, file_header, _ = struct.unpack_from("<HHI", data, 0)
    if file_type != 0x0003:
        sys.exit("not a binary XML file")
    pool_offset = file_header
    if struct.unpack_from("<H", data, pool_offset)[0] != RES_STRING_POOL:
        sys.exit("string pool not found")
    strings = read_pool(data, pool_offset)

    for pair in args.replace:
        old, new = pair.split("=", 1)
        if len(old) != len(new):
            sys.exit(f"replacement must keep the length: {old!r} -> {new!r}")
        hits = [p for p, s in strings if s == old]
        if len(hits) != 1:
            sys.exit(f"expected exactly one string {old!r}, found {len(hits)}")
        data[hits[0] : hits[0] + 2 * len(old)] = new.encode("utf-16le")

    if args.version_code is not None:
        names = [s for _, s in strings]
        target = names.index("versionCode")
        offset = pool_offset + struct.unpack_from("<I", data, pool_offset + 4)[0]
        patched = False
        while offset < len(data):
            chunk_type, header_size, size = struct.unpack_from("<HHI", data, offset)
            if chunk_type == RES_XML_START_ELEMENT:
                ext = offset + header_size
                attr_start, attr_size, attr_count = struct.unpack_from("<HHH", data, ext + 8)
                for i in range(attr_count):
                    a = ext + attr_start + i * attr_size
                    (name,) = struct.unpack_from("<I", data, a + 4)
                    data_type = data[a + 15]
                    if name == target and data_type == TYPE_INT_DEC:
                        struct.pack_into("<I", data, a + 16, args.version_code)
                        patched = True
            offset += size
        if not patched:
            sys.exit("versionCode attribute not found")

    open(args.dst, "wb").write(data)


if __name__ == "__main__":
    main()
