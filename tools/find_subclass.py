#!/usr/bin/env python3
"""List classes whose superclass matches a needle."""
import sys
import dexscan as D

apk = sys.argv[1]
needle = sys.argv[2]
for name, dex in D.load(apk):
    for desc, sup, cdo, ifaces in dex.classes():
        if sup and needle in sup:
            print(f"[{name}] {desc} extends {sup}")
