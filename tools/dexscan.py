#!/usr/bin/env python3
"""Minimal DEX scanner: list classes/methods matching a filter inside an APK.

Usage:
  python dexscan.py <apk> <class-filter> [--methods]
  python dexscan.py <apk> --method <name-filter>
"""
import io
import re
import sys
import zipfile

sys.stdout.reconfigure(encoding="utf-8", errors="replace")


def uleb(data, off):
    result = 0
    shift = 0
    while True:
        b = data[off]
        off += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, off
        shift += 7


def sleb(data, off):
    result = 0
    shift = 0
    while True:
        b = data[off]
        off += 1
        result |= (b & 0x7F) << shift
        shift += 7
        if not (b & 0x80):
            if b & 0x40:
                result -= 1 << shift
            return result, off


class Dex:
    def __init__(self, data):
        self.data = data
        (
            string_ids_size, string_ids_off,
            type_ids_size, type_ids_off,
            proto_ids_size, proto_ids_off,
            field_ids_size, field_ids_off,
            method_ids_size, method_ids_off,
            class_defs_size, class_defs_off,
        ) = self._unpack_header()
        self.string_ids_size, self.string_ids_off = string_ids_size, string_ids_off
        self.type_ids_size, self.type_ids_off = type_ids_size, type_ids_off
        self.proto_ids_size, self.proto_ids_off = proto_ids_size, proto_ids_off
        self.method_ids_size, self.method_ids_off = method_ids_size, method_ids_off
        self.class_defs_size, self.class_defs_off = class_defs_size, class_defs_off
        self._strings = {}
        self._types = {}

    def _unpack_header(self):
        d = self.data
        return (
            int.from_bytes(d[56:60], "little"), int.from_bytes(d[60:64], "little"),
            int.from_bytes(d[64:68], "little"), int.from_bytes(d[68:72], "little"),
            int.from_bytes(d[72:76], "little"), int.from_bytes(d[76:80], "little"),
            int.from_bytes(d[80:84], "little"), int.from_bytes(d[84:88], "little"),
            int.from_bytes(d[88:92], "little"), int.from_bytes(d[92:96], "little"),
            int.from_bytes(d[96:100], "little"), int.from_bytes(d[100:104], "little"),
        )

    def string(self, idx):
        s = self._strings.get(idx)
        if s is not None:
            return s
        off = int.from_bytes(self.data[self.string_ids_off + idx * 4:self.string_ids_off + idx * 4 + 4], "little")
        n, off = uleb(self.data, off)
        # n is utf16 length; read until NUL
        end = off
        while self.data[end] != 0:
            end += 1
        s = self.data[off:end].decode("utf-8", "replace")
        self._strings[idx] = s
        return s

    def type(self, idx):
        t = self._types.get(idx)
        if t is not None:
            return t
        s_idx = int.from_bytes(self.data[self.type_ids_off + idx * 4:self.type_ids_off + idx * 4 + 4], "little")
        t = self.string(s_idx)
        self._types[idx] = t
        return t

    def proto(self, idx):
        off = self.proto_ids_off + idx * 12
        ret_idx = int.from_bytes(self.data[off + 4:off + 8], "little")
        params_off = int.from_bytes(self.data[off + 8:off + 12], "little")
        params = []
        if params_off:
            n = int.from_bytes(self.data[params_off:params_off + 4], "little")
            for i in range(n):
                t = int.from_bytes(
                    self.data[params_off + 4 + i * 2:params_off + 4 + i * 2 + 2], "little")
                params.append(self.type(t))
        return self.type(ret_idx), params

    def method(self, idx):
        off = self.method_ids_off + idx * 8
        cls = int.from_bytes(self.data[off:off + 2], "little")
        proto = int.from_bytes(self.data[off + 2:off + 4], "little")
        name = int.from_bytes(self.data[off + 4:off + 8], "little")
        ret, params = self.proto(proto)
        return self.type(cls), self.string(name), ret, params

    def classes(self):
        for i in range(self.class_defs_size):
            off = self.class_defs_off + i * 32
            class_idx = int.from_bytes(self.data[off:off + 4], "little")
            super_idx = int.from_bytes(self.data[off + 8:off + 12], "little")
            ifaces_off = int.from_bytes(self.data[off + 12:off + 16], "little")
            class_data_off = int.from_bytes(self.data[off + 24:off + 28], "little")
            ifaces = []
            if ifaces_off:
                n = int.from_bytes(self.data[ifaces_off:ifaces_off + 4], "little")
                for k in range(n):
                    t = int.from_bytes(
                        self.data[ifaces_off + 4 + k * 2:ifaces_off + 4 + k * 2 + 2], "little")
                    ifaces.append(self.type(t))
            yield self.type(class_idx), (self.type(super_idx) if super_idx else None), class_data_off, ifaces

    def class_methods(self, class_data_off):
        d = self.data
        off = class_data_off
        sf, off = uleb(d, off)
        inf, off = uleb(d, off)
        dm, off = uleb(d, off)
        vm, off = uleb(d, off)
        out = []
        for _ in range(sf):
            _, off = uleb(d, off)
            _, off = uleb(d, off)
        for _ in range(inf):
            _, off = uleb(d, off)
            _, off = uleb(d, off)
        for count, is_static in ((dm, True), (vm, False)):
            idx = 0
            for _ in range(count):
                diff, off = uleb(d, off)
                acc, off = uleb(d, off)
                code, off = uleb(d, off)
                idx += diff
                out.append((idx, acc, code, is_static))
        return out


def load(apk):
    z = zipfile.ZipFile(apk)
    names = [n for n in z.namelist() if re.match(r"classes\d*\.dex$", n)]
    names.sort(key=lambda n: (len(n), n))
    for n in names:
        yield n, Dex(z.read(n))


def main():
    apk = sys.argv[1]
    mode = "class"
    needle = sys.argv[2]
    if needle == "--method":
        mode = "method"
        needle = sys.argv[3]
    elif needle == "--impl":
        mode = "impl"
        needle = sys.argv[3]
    show = "--methods" in sys.argv
    hits = 0
    for name, dex in load(apk):
        for desc, sup, cdo, ifaces in dex.classes():
            if mode == "impl":
                if needle not in ifaces:
                    continue
                print(f"[{name}] {desc}  extends {sup}  implements {', '.join(ifaces)}")
                hits += 1
                continue
            if mode == "class":
                if needle not in desc:
                    continue
                print(f"[{name}] {desc}  extends {sup}")
                if show or "--methods" in sys.argv:
                    for midx, acc, code, st in dex.class_methods(cdo) if cdo else []:
                        c, mn, ret, params = dex.method(midx)
                        print(f"    {'static ' if st else ''}{mn}({', '.join(params)}) -> {ret}   code={code}")
                hits += 1
            else:
                if cdo:
                    for midx, acc, code, st in dex.class_methods(cdo):
                        c, mn, ret, params = dex.method(midx)
                        if needle in mn:
                            print(f"[{name}] {desc}  ->  {mn}({', '.join(params)}) {ret}  code={code}")
                            hits += 1
    print(f"# hits={hits}")


if __name__ == "__main__":
    main()
