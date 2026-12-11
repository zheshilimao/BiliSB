import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

BASE = "Landroidx/preference/PreferenceFragmentCompat;"

classes = []   # (dexname, desc, super)
supers = {}
for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        supers[desc] = sup
        if sup == BASE:
            classes.append((name, desc))

def chain(d):
    out = []
    cur = d
    for _ in range(8):
        cur = supers.get(cur)
        if not cur:
            break
        out.append(cur)
    return out

print("direct subclasses of PreferenceFragmentCompat:", len(classes))
for name, desc in sorted(classes, key=lambda x: x[1]):
    print(f"  {desc[1:-1].replace('/', '.')}")

print()
print("--- who extends com.bilibili.lib.ui.BasePreferenceFragment ---")
B = "Lcom/bilibili/lib/ui/BasePreferenceFragment;"
for desc, sup in supers.items():
    if sup == B:
        print(f"  {desc[1:-1].replace('/', '.')}")
