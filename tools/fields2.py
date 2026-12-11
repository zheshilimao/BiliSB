import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from dexscan import load, uleb

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"

TARGETS = {
    "Lpm12;",
    "Ltv/danmaku/biliplayerv2/PlayerContainer;",
    "Ldk12;",
    "Lo80;",
}

FIELD_IDS_OFF = 84


def parse_fields(dex, class_data_off):
    d = dex.data
    off = class_data_off
    sf, off = uleb(d, off)
    inf, off = uleb(d, off)
    dm, off = uleb(d, off)
    vm, off = uleb(d, off)
    fid_off = int.from_bytes(d[FIELD_IDS_OFF:FIELD_IDS_OFF + 4], "little")
    out = []
    for count, is_static in ((sf, True), (inf, False)):
        idx = 0
        for _ in range(count):
            diff, off = uleb(d, off)
            acc, off = uleb(d, off)
            idx += diff
            fo = fid_off + idx * 8
            cls = int.from_bytes(d[fo:fo + 2], "little")
            typ = int.from_bytes(d[fo + 2:fo + 4], "little")
            nm = int.from_bytes(d[fo + 4:fo + 8], "little")
            out.append((is_static, acc, dex.type(cls), dex.type(typ), dex.string(nm)))
    return out


for name, dex in load(APK):
    for desc, sup, cdo, ifaces in dex.classes():
        if desc not in TARGETS:
            continue
        print(f"[{name}] {desc} extends {sup}")
        if not cdo:
            print("   (no class data)")
            continue
        for is_static, acc, cls, typ, fname in parse_fields(dex, cdo):
            print(f"   {'static ' if is_static else ''}{typ} {fname} (acc={acc:#x})")
