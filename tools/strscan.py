import sys, re, zipfile
sys.path.insert(0, ".")
from dexscan import load

apk = sys.argv[1]
needle = sys.argv[2]
hits = 0
for name, dex in load(apk):
    for i in range(dex.string_ids_size):
        try:
            s = dex.string(i)
        except Exception:
            continue
        if needle in s:
            print(f"[{name}] {s}")
            hits += 1
print(f"# hits={hits}")
