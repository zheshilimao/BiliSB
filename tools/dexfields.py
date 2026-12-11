#!/usr/bin/env python3
"""Dump the declared fields (name + type) of classes matching a filter.

Usage: python dexfields.py <apk> <class-filter>
"""
import re
import sys

sys.path.insert(0, ".")
sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from dexscan import load, uleb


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
    cls = int.from_bytes(dex.data[off:off + 2], "little")
    typ = int.from_bytes(dex.data[off + 2:off + 4], "little")
    name = int.from_bytes(dex.data[off + 4:off + 8], "little")
    return dex.type(cls), dex.type(typ), dex.string(name)


def main():
    apk = sys.argv[1]
    needle = sys.argv[2]
    for name, dex in load(apk):
        for desc, sup, cdo, ifaces in dex.classes():
            if needle not in desc or not cdo:
                continue
            print(f"[{name}] {desc} extends {sup}")
            for is_static, acc, ftype, idx in class_fields(dex, cdo):
                cls, typ, fname = field_name(dex, idx)
                print(f"    {'static ' if is_static else ''}{typ} {fname}")


if __name__ == "__main__":
    main()
