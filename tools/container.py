import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

TARGET = "Ltv/danmaku/biliplayerv2/PlayerContainer;"
for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        if desc != TARGET:
            continue
        print(f"[{name}] {desc} extends {sup} ifaces={ifaces}")
        if cdo:
            for idx, acc, code, is_static in dex.class_methods(cdo):
                cls, mname, ret, params = dex.method(idx)
                print(f"    {mname}{params} -> {ret} (acc={acc:#x})")
