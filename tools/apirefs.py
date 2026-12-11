import sys, os, zipfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

APK = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..",
                   "app", "build", "outputs", "apk", "debug", "app-debug.apk")

PREFIX = b"Lio/github/libxposed/api/"

names = set()
z = zipfile.ZipFile(APK)
for entry in z.namelist():
    if not entry.endswith(".dex"):
        continue
    data = z.read(entry)
    start = 0
    while True:
        i = data.find(PREFIX, start)
        if i < 0:
            break
        j = data.find(b";", i)
        if j < 0:
            break
        raw = data[i + 1:j].decode("ascii", "replace")
        names.add(raw.replace("/", "."))
        start = j

for n in sorted(names):
    print(n)
