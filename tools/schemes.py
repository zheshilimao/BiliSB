import re
import sys

path = sys.argv[1]
lines = open(path, encoding="utf-8", errors="replace").read().splitlines()

activity = None
exported = None
data = {}
results = []


def flush():
    if activity and data.get("scheme") == "bilibili":
        results.append((activity, exported, dict(data)))


for line in lines:
    stripped = line.strip()
    if stripped.startswith("E: activity "):
        flush()
        activity = None
        exported = None
        data = {}
        continue
    if stripped.startswith("E: "):
        if not stripped.startswith("E: data "):
            data = {}
        continue
    m = re.search(r'android:name\(0x01010003\)="([^"]+)"', stripped)
    if m and activity is None:
        activity = m.group(1)
        continue
    m = re.search(r'android:exported\(0x01010010\)=\(type 0x12\)0x([0-9a-f]+)', stripped)
    if m and activity:
        exported = m.group(1) != "0"
        continue
    for key in ("scheme", "host", "path", "pathPrefix", "pathPattern"):
        m = re.search(rf'android:{key}\(0x[0-9a-f]+\)="([^"]+)"', stripped)
        if m:
            data[key] = m.group(1)

flush()
for act, exp, dat in results:
    print(f"{act}  exported={exp}  {dat}")
print("total", len(results))
