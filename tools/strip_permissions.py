#!/usr/bin/env python3
"""Вырезает из AndroidManifest.xml объявления <permission android:name="com.yandex.permission.*">.

Собранный нами APK подписан своим ключом, но объявляет те же разрешения, что и
остальные приложения Яндекса (com.yandex.permission.READ_CREDENTIALS занято
ru.yandex.weatherplugin). Android требует, чтобы объявитель был подписан тем же
сертификатом, иначе INSTALL_FAILED_DUPLICATE_PERMISSION. Режем объявления,
<uses-permission> не трогаем — приложению они и так не выдаются.

Правка бинарная: строки и ресурс-мапа не меняются, выкидываются целые узлы
(START_ELEMENT..END_ELEMENT), правится только общий размер XML в заголовке.
"""

import os
import struct
import sys
import zipfile

RES_STRING_POOL = 0x0001
START_ELEMENT = 0x0102
END_ELEMENT = 0x0103
DROP_PREFIX = "com.yandex.permission."


class Axml:
    def __init__(self, buf):
        self.buf = buf
        self.strings = []
        self._read_strings()

    def _read_strings(self):
        off = 8  # заголовок RES_XML_TYPE
        while off < len(self.buf):
            t, hs, sz = struct.unpack_from("<HHI", self.buf, off)
            if t == RES_STRING_POOL:
                self._read_pool(off)
                return
            off += sz
        raise ValueError("нет строкового пула")

    def _read_pool(self, off):
        count, _, flags, strings_start, _ = struct.unpack_from("<IIIII", self.buf, off + 8)
        utf8 = bool(flags & 0x100)
        for rel in struct.unpack_from("<%dI" % count, self.buf, off + 28):
            p = off + strings_start + rel
            if utf8:
                ln = self.buf[p]
                p += 1
                if ln & 0x80:
                    ln = ((ln & 0x7F) << 8) | self.buf[p]
                    p += 1
                n = self.buf[p]
                p += 1
                if n & 0x80:
                    n = ((n & 0x7F) << 8) | self.buf[p]
                    p += 1
                self.strings.append(self.buf[p:p + n].decode("utf-8", "replace"))
            else:
                n = struct.unpack_from("<H", self.buf, p)[0]
                p += 2
                self.strings.append(self.buf[p:p + n * 2].decode("utf-16-le", "replace"))

    def name_of(self, off):
        return self.strings[struct.unpack_from("<I", self.buf, off + 20)[0]]

    def attrs(self, off):
        _, hs, _ = struct.unpack_from("<HHI", self.buf, off)
        start, size, count = struct.unpack_from("<HHH", self.buf, off + hs + 8)
        for i in range(count):
            a = off + hs + start + i * size
            name_idx = struct.unpack_from("<I", self.buf, a + 4)[0]
            raw_idx = struct.unpack_from("<I", self.buf, a + 8)[0]
            dtype = self.buf[a + 15]
            data = struct.unpack_from("<I", self.buf, a + 16)[0]
            value = None
            if raw_idx != 0xFFFFFFFF:
                value = self.strings[raw_idx]
            elif dtype == 0x03:
                value = self.strings[data]
            yield self.strings[name_idx], value

    def build(self):
        buf = self.buf
        out, removed, skip = [], 0, 0
        off, end = 8, len(buf)
        while off < end:
            t, hs, sz = struct.unpack_from("<HHI", buf, off)
            if skip:
                if t == START_ELEMENT:
                    skip += 1
                elif t == END_ELEMENT:
                    skip -= 1
                off += sz
                continue
            if t == START_ELEMENT and self.name_of(off) == "permission":
                name_attr = dict(self.attrs(off)).get("name") or ""
                if name_attr.startswith(DROP_PREFIX):
                    print("выкинуто <permission>:", name_attr)
                    removed += sz
                    skip = 1
                    off += sz
                    continue
            out.append(buf[off:off + sz])
            off += sz

        if not removed:
            print("нечего выкидывать")
            return buf

        fixed = bytearray(buf[:8] + b"".join(out))
        struct.pack_into("<I", fixed, 4, len(fixed))
        return bytes(fixed)


def main(path):
    with zipfile.ZipFile(path) as zin:
        entries = [(i, zin.read(i.filename)) for i in zin.infolist()]

    manifest = dict((i.filename, d) for i, d in entries)["AndroidManifest.xml"]
    fixed = Axml(manifest).build()
    if fixed == manifest:
        return

    tmp = path + ".tmp"
    with zipfile.ZipFile(tmp, "w") as zout:
        for info, data in entries:
            if info.filename == "AndroidManifest.xml":
                data = fixed
            zi = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            zi.compress_type = info.compress_type
            zi.external_attr = info.external_attr
            zout.writestr(zi, data)
    os.replace(tmp, path)
    print("манифест обновлён:", len(manifest), "->", len(fixed))


if __name__ == "__main__":
    main(sys.argv[1])
