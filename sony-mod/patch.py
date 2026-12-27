#!/usr/bin/env python3
"""Adds the four calls into nyx.MaxNc to Sound Connect 13.4.0's decoded smali.

usage: patch.py <smali_classes5 folder>
The class names are 13.4.0's obfuscated ones; on another version this stops instead of guessing.
"""
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
MAXNC = "Lnyx/MaxNc;"


def at_start(file, signature, call):
    path = root / file
    text = path.read_text()
    pattern = re.compile(re.escape(".method " + signature) + r"\n    \.(?:locals|registers) \d+\n")
    if len(pattern.findall(text)) != 1:
        sys.exit(f"{file}: '{signature}' not found exactly once. Is this Sound Connect 13.4.0?")
    path.write_text(pattern.sub(lambda m: m.group(0) + "    " + call + "\n", text))


at_start("zl0/e.smali", "public l(Lcm0/b;)V",
         f"invoke-static {{p0, p1}}, {MAXNC}->onSend(Lzl0/e;Lcm0/b;)V")
at_start("zl0/e.smali", "public U0()V",
         f"invoke-static {{p0}}, {MAXNC}->onClosed(Lzl0/e;)V")
# p1 = data type, p2 = sequence number, p3 = payload
at_start("zl0/f.smali", "protected i(Lcom/sony/songpal/tandemfamily/message/DataType;B[B)V",
         f"invoke-static {{p1, p3}}, {MAXNC}->onReceive(Lcom/sony/songpal/tandemfamily/message/DataType;[B)V")

main = root / "com/sony/songpal/mdr/vim/activity/MdrMainActivity.smali"
text = main.read_text()
call = "invoke-super {p0, p1}, Lcom/sony/songpal/mdr/vim/activity/b;->onCreate(Landroid/os/Bundle;)V\n"
if text.count(call) != 1:
    sys.exit("MdrMainActivity: super.onCreate not found exactly once")
main.write_text(text.replace(call, call + f"    invoke-static {{p0}}, {MAXNC}->onActivity(Landroid/app/Activity;)V\n"))
print("patched 4 call sites")
