#!/usr/bin/env python3
"""List classes that declare both getAvid()J and getCid()J (or variants)."""
import sys
import dexscan as D

apk = sys.argv[1]
want = set(sys.argv[2].split(",")) if len(sys.argv) > 2 else {"getAvid", "getCid"}

for name, dex in D.load(apk):
    for desc, sup, cdo, ifaces in dex.classes():
        if not cdo:
            continue
        names = set()
        sigs = {}
        for midx, acc, code, st in dex.class_methods(cdo):
            c, mn, ret, params = dex.method(midx)
            names.add(mn)
            sigs[mn] = f"{ret} {params}"
        if want.issubset(names):
            interesting = {k: v for k, v in sigs.items() if k in want or k in ("getBvid", "getAid", "getId", "getOid", "getSeasonId", "getEpId")}
            print(f"{desc}  extends {sup}  {interesting}")
