#!/usr/bin/env python3
"""Проверки готового APK перед публикацией.

1. Несжатые .so выровнены на 16 КиБ (иначе установка: Failed to extract native libraries, res=-2).
2. PT_LOAD в 64-битных .so выровнен на 2**14 (zip-офсет это не лечит).
3. В манифесте нет чужих <permission> — иначе INSTALL_FAILED_DUPLICATE_PERMISSION.

Код 1 при любой проблеме; печатает конкретные файлы.
"""
import struct
import sys
import zipfile

PAGE = 16384
ARCH64 = ("lib/arm64-v8a/", "lib/x86_64/")


def manifest(data):
    """Возвращает список объявленных <permission android:name=...>."""
    # плоский обход: строки в пуле + START_ELEMENT в 16-байтовых атрибутах
    if len(data) < 8 or struct.unpack_from("<H", data, 0)[0] != 0x0003:
        return ["манифест не бинарный"]
    pos = struct.unpack_from("<H", data, 2)[0]
    strings = []
    res_ids = []
    while pos + 8 <= len(data):
        typ, hsz, size = struct.unpack_from("<HHI", data, pos)
        if size < 8:
            break
        if typ == 0x0001:  # string pool
            count, _, flags, sstart = struct.unpack_from("<IIII", data, pos + 8)
            utf8 = (flags & (1 << 8)) != 0
            offs = [struct.unpack_from("<I", data, pos + hsz + 4 * i)[0] for i in range(count)]
            base = pos + sstart
            for off in offs:
                p = base + off
                if utf8:
                    n = data[p]
                    p += 2 if n & 0x80 else 1
                    n = data[p]
                    p += 2 if n & 0x80 else 1
                    strings.append(data[p:p + n].decode("utf-8", "replace"))
                else:
                    n = struct.unpack_from("<H", data, p)[0]
                    strings.append(data[p + 2:p + 2 + n * 2].decode("utf-16-le", "replace"))
        elif typ == 0x0180:  # resource map
            n = (size - hsz) // 4
            res_ids = [struct.unpack_from("<I", data, pos + hsz + 4 * i)[0] for i in range(n)]
        elif typ == 0x0102:  # start element
            name = struct.unpack_from("<I", data, pos + 20)[0]
            attr_start, attr_size, attr_count = struct.unpack_from("<HHH", data, pos + 24)
            if name < len(strings) and strings[name] == "permission":
                nm = None
                for i in range(attr_count):
                    a = pos + 16 + attr_start + i * attr_size
                    ns, aname, raw = struct.unpack_from("<III", data, a)
                    if res_ids and aname < len(res_ids) and res_ids[aname] == 0x01010003:
                        if raw < len(strings):
                            nm = strings[raw]
                return [nm or "<без name>"]
        pos += size
    return []


def elf_aligns(blob):
    if blob[:4] != b"\x7fELF":
        return None
    if blob[4] != 2:
        return []
    phoff = struct.unpack_from("<Q", blob, 0x20)[0]
    phentsize = struct.unpack_from("<H", blob, 0x36)[0]
    phnum = struct.unpack_from("<H", blob, 0x38)[0]
    out = []
    for i in range(phnum):
        off = phoff + i * phentsize
        if struct.unpack_from("<I", blob, off)[0] == 1:  # PT_LOAD
            out.append(struct.unpack_from("<Q", blob, off + 0x30)[0])
    return out


def main(path):
    z = zipfile.ZipFile(path)
    problems = []

    for info in z.infolist():
        name = info.filename
        if not name.endswith(".so"):
            continue
        if info.compress_type != 0:
            problems.append(f"{name}: сжат (нужен stored, иначе zipalign не выровняет)")
            continue
        with open(path, "rb") as f:
            f.seek(info.header_offset)
            hdr = f.read(30)
            if hdr[:4] != b"PK\x03\x04":
                problems.append(f"{name}: битый локальный заголовок")
                continue
            nlen, elen = struct.unpack_from("<HH", hdr, 26)
        data_off = info.header_offset + 30 + nlen + elen
        if data_off % PAGE:
            problems.append(f"{name}: zip-офсет {data_off} не кратен {PAGE}")

    for arch in ARCH64:
        for info in z.infolist():
            if info.filename.startswith(arch) and info.filename.endswith(".so"):
                aligns = elf_aligns(z.read(info))
                if aligns is None:
                    problems.append(f"{info.filename}: не ELF")
                elif min(aligns) < PAGE:
                    problems.append(f"{info.filename}: PT_LOAD align "
                                    + ", ".join(hex(a) for a in aligns) + " < 0x4000")

    for name in manifest(z.read("AndroidManifest.xml")):
        problems.append(f"<permission> в манифесте: {name}")

    if problems:
        print("\n".join("! " + p for p in problems))
        return 1
    print(f"ок: {path}: .so выровнены 16 КиБ, ELF 2**14, объявлений разрешений нет")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        print("usage: check_apk.py <apk>")
        sys.exit(2)
    sys.exit(main(sys.argv[1]))
