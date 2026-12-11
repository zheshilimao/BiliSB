import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

print("=== settings-related top level classes ===")
for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        if not desc.endswith(";"):
            continue
        cn = desc[1:-1].replace("/", ".")
        if "$" in cn:
            continue
        low = cn.lower()
        if "preferences" in low or ("setting" in low and "fragment" in low):
            parent = sup[1:-1].replace("/", ".") if sup else ""
            print(f"  [{name}] {cn}  ::  {parent}")
