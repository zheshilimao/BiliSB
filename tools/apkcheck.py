import sys, zipfile, re
sys.path.insert(0, ".")
from dexscan import load
apk = r"E:\Open code\BiliSB\app\build\outputs\apk\debug\app-debug.apk"
z = zipfile.ZipFile(apk)
names = [n for n in z.namelist() if n.endswith(".dex")]
print("dex files:", names)
ours = set()
have_kt = have_lx = False
for name, dex in load(apk):
    for desc, sup, cdo, ifaces in dex.classes():
        if desc.startswith("Lcom/bilisponsor/module/"):
            ours.add(desc[1:-1].replace("/", "."))
        if desc.startswith("Lkotlin/Unit;"):
            have_kt = True
        if desc.startswith("Lio/github/libxposed/"):
            have_lx = True
print("ours:", len(ours))
for c in sorted(ours):
    print("  ", c)
print("kotlin runtime bundled:", have_kt)
print("libxposed api bundled (must be False):", have_lx)
print("module.prop:", z.read("META-INF/xposed/module.prop").decode("utf-8").splitlines()[:3])
