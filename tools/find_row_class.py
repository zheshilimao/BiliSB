#!/usr/bin/env python3
"""Find ViewGroup subclasses implementing IControlWidget with a simple (Context[,AttributeSet]) ctor."""
import sys
import dexscan as D

apk = sys.argv[1]
iface = "Ltv/danmaku/biliplayerv2/widget/IControlWidget;"
rows = []
for name, dex in D.load(apk):
    for desc, sup, cdo, ifaces in dex.classes():
        if iface not in ifaces or not cdo:
            continue
        simple = None
        for midx, acc, code, st in dex.class_methods(cdo):
            c, mn, ret, params = dex.method(midx)
            if mn == "<init>":
                if params in (["Landroid/content/Context;"],
                              ["Landroid/content/Context;", "Landroid/util/AttributeSet;"]):
                    simple = params
            if mn in ("onWidgetActive", "onWidgetInactive", "bindToView", "bindPlayerContainer"):
                simple = simple  # ignore overrides
        rows.append((name, desc, sup, simple))
for name, desc, sup, simple in rows:
    print(f"[{name}] {desc} extends {sup} ctor={simple}")
print("# hits", len(rows))
