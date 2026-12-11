import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

PREF = (
    "Ltv/danmaku/biliplayerv2/service/Video$PlayableParams;",
    "Ltv/danmaku/biliplayerv2/service/Video;",
    "Ltv/danmaku/videoplayer/coreV2/MediaItem;",
)

seen = set()
for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        hit = desc in PREF
        if not hit and ("DisplayParams" in desc and desc.endswith(";")):
            hit = True
        if not hit:
            continue
        key = (desc, name)
        print(f"[{name}] {desc} extends {sup}")
        if cdo:
            for idx, acc, code, is_static in dex.class_methods(cdo):
                cls, mname, ret, params = dex.method(idx)
                if mname.startswith(("get", "is")):
                    print(f"    {mname}{params} -> {ret}")
