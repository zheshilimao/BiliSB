import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

WANT = {
    "Lcom/bilibili/lib/media/resolver2/IResolveParams;",
    "Ltv/danmaku/biliplayerv2/IPlayerContainer;",
    "Ltv/danmaku/biliplayerv2/PlayerParamsV2;",
}

for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        if desc not in WANT:
            continue
        print(f"[{name}] {desc} extends {sup} ifaces={ifaces}")
        if not cdo:
            continue
        for idx, acc, code, is_static in dex.class_methods(cdo):
            cls, mname, ret, params = dex.method(idx)
            if mname.startswith(("get", "is")) and len(mname) < 30:
                print(f"    {mname}{params} -> {ret}")
