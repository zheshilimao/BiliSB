import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load, uleb

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

CORE = "Ltv/danmaku/biliplayerv2/service/IPlayerCoreService;"
CONTAINER = "Ltv/danmaku/biliplayerv2/IPlayerContainer;"


def class_fields(dex, class_data_off):
    d = dex.data
    off = class_data_off
    sf, off = uleb(d, off)
    inf, off = uleb(d, off)
    dm, off = uleb(d, off)
    vm, off = uleb(d, off)
    out = []
    for count, is_static in ((sf, True), (inf, False)):
        idx = 0
        for _ in range(count):
            diff, off = uleb(d, off)
            acc, off = uleb(d, off)
            type_idx, off = uleb(d, off)
            idx += diff
            out.append((is_static, acc, dex.type(type_idx), idx))
    return out


def field_name(dex, idx):
    field_ids_off = int.from_bytes(dex.data[84:88], "little")
    off = field_ids_off + idx * 8
    name = int.from_bytes(dex.data[off + 4:off + 8], "little")
    return dex.string(name)


impls = []
for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        if CORE in ifaces or CONTAINER in ifaces:
            impls.append((name, dex, desc, sup, cdo, ifaces))

print("impl candidates:", len(impls))
for name, dex, desc, sup, cdo, ifaces in impls:
    print(f"[{name}] {desc} extends {sup} ifaces={ifaces}")
    if cdo:
        for is_static, acc, ftype, idx in class_fields(dex, cdo):
            print(f"    {'static ' if is_static else ''}{ftype} {field_name(dex, idx)}")
