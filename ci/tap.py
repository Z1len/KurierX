"""Tap a visible control in the debug-only Android emulator gallery."""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

tree = ET.parse("layout.xml")
title = sys.argv[1]
for entry in tree.iter("node"):
    if any((entry.get(k, "") == title if title == "Удалить" else entry.get(k, "").startswith(title))
           for k in ("text", "content-desc")):
        x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", entry.get("bounds")))
        subprocess.run(["adb", "shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2)], check=True)
        break
else:
    raise RuntimeError("Missing gallery control: " + title)
