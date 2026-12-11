import struct, sys, zipfile

APK = r"E:\Android\app\bilibili\BRX\01-official\iBiliPlayer-release-9.22.0-b32282519.apk"
data = zipfile.ZipFile(APK).read("resources.arsc")


def u16(b, o):
    return struct.unpack_from("<H", b, o)[0]


def u32(b, o):
    return struct.unpack_from("<I", b, o)[0]


def parse_pool(b, o):
    """Returns (strings, end_offset)."""
    assert u16(b, o) == 0x0001, hex(u16(b, o))
    header_size = u16(b, o + 2)
    size = u32(b, o + 4)
    count = u32(b, o + 8)
    flags = u32(b, o + 16)
    strings_start = u32(b, o + 20)
    utf8 = bool(flags & 0x100)
    offsets = [u32(b, o + header_size + 4 * i) for i in range(count)]
    base = o + strings_start
    out = []
    for off in offsets:
        p = base + off
        if utf8:
            # utf16 length, utf8 byte length, then bytes
            n = b[p]
            p += 1
            if n & 0x80:
                p += 1
            n = b[p]
            p += 1
            if n & 0x80:
                n = ((n & 0x7F) << 8) | b[p]
                p += 1
            out.append(b[p:p + n].decode("utf-8", "replace"))
        else:
            n = u16(b, p)
            p += 2
            if n & 0x8000:
                n = ((n & 0x7FFF) << 16) | u16(b, p)
                p += 2
            out.append(b[p:p + 2 * n].decode("utf-16-le", "replace"))
    return out, o + size


# global value string pool
pos = 12
globals_, _ = parse_pool(data, pos)
globals_end = pos + u32(data, pos + 4)

packages = []
o = globals_end
while o < len(data):
    ctype = u16(data, o)
    size = u32(data, o + 4)
    if ctype == 0x0200:
        packages.append(o)
    o += size

want = sys.argv[1] if len(sys.argv) > 1 else "main_preferences"
for pkg in packages:
    name = data[pkg + 12:pkg + 12 + 256].decode("utf-16-le", "replace").split("\x00")[0]
    type_strings_off = u32(data, pkg + 268)
    key_strings_off = u32(data, pkg + 276)
    types, _ = parse_pool(data, pkg + type_strings_off)
    keys, _ = parse_pool(data, pkg + key_strings_off)
    print(f"package {name} id=0x{u32(data, pkg + 8):02x} types={len(types)} keys={len(keys)}")
    if want not in keys:
        continue
    key_index = keys.index(want)
    o = pkg + u16(data, pkg + 2)
    while o < pkg + u32(data, pkg + 4):
        ctype = u16(data, o)
        csize = u32(data, o + 4)
        if ctype != 0x0201:
            o += csize
            continue
        type_id = data[o + 8]
        flags = data[o + 9]
        entry_count = u32(data, o + 12)
        entries_start = u32(data, o + 16)
        offs = o + u16(data, o + 2)
        for i in range(entry_count):
            eo = u32(data, offs + 4 * i)
            if eo == 0xFFFFFFFF:
                continue
            e = o + entries_start + eo
            k = u32(data, e + 4)
            if k != key_index:
                continue
            vsize = u16(data, e)
            data_type = data[e + vsize + 3]
            value = u32(data, e + vsize + 4)
            resolved = globals_[value] if data_type == 0x03 else f"type={data_type} raw={value}"
            print(f"  type={types[type_id - 1]}  config_flags={flags}  -> {resolved}")
        o += csize
