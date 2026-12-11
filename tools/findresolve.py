import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

want_classes = {"Ltv/danmaku/biliplayerv2/service/IPlayerCoreService;"}
want_methods = {
    "getResolveParams", "getBizType", "getPlayerCoreService",
    "getCurrentVideoIndex", "getCurrentIndex", "getAvid", "getCid",
    "getPlayerParams", "getPlayerDataSource",
}

lines = []
for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        if not cdo:
            continue
        is_wanted = desc in want_classes
        for idx, acc, code, is_static in dex.class_methods(cdo):
            cls, mname, ret, params = dex.method(idx)
            if is_wanted:
                lines.append(f"[{name}] IN {desc}::{mname}{params} -> {ret} acc={acc:#x} code={code}")
            elif mname in want_methods:
                lines.append(f"[{name}] {desc}::{mname}{params} -> {ret} code={code}")
print("\n".join(lines))
print("lines:", len(lines))
