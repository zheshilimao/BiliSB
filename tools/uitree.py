import re
import sys

path = sys.argv[1]
data = open(path, encoding="utf-8", errors="replace").read()
for m in re.finditer(r'<node[^>]*?text="([^"]*)"[^>]*?bounds="([^"]*)"', data):
    text = m.group(1).strip()
    if not text:
        continue
    print(f"{m.group(2)!s:22s} {text!a}")
