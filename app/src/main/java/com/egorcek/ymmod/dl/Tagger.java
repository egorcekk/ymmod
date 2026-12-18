package com.egorcek.ymmod.dl;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Теги без сторонних библиотек: ID3v2.3 для mp3 и VorbisComment+Picture для flac.
 * Обложка вшивается в файл — как в десктопном моде через ffmpeg.
 *
 * tagFile работает потоком: аудио не поднимается в память целиком.
 */
public final class Tagger {

    public static final class Meta {
        public String title = "";
        public String version = "";
        public String artists = "";
        public String album = "";
        public String genre = "";
        public String trackNo = "";
        public String year = "";
    }

    /** Больше этого метаданные из чужого файла не читаем. */
    private static final int MAX_META = 2 * 1024 * 1024;

    private Tagger() {
    }

    public static boolean tagFile(File in, File out, boolean flac, Meta meta, byte[] cover) {
        try {
            return flac ? flacFile(in, out, meta, cover) : mp3File(in, out, meta, cover);
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------- mp3

    private static boolean mp3File(File in, File out, Meta m, byte[] cover) throws Exception {
        int skip = 0;
        byte[] head = new byte[10];
        try (FileInputStream fis = new FileInputStream(in)) {
            int n = fis.read(head);
            if (n >= 10 && head[0] == 'I' && head[1] == 'D' && head[2] == '3') {
                int size = ((head[6] & 0x7f) << 21) | ((head[7] & 0x7f) << 14)
                        | ((head[8] & 0x7f) << 7) | (head[9] & 0x7f);
                long total = 10L + size;
                skip = (int) Math.min(total, in.length());
            }
        }

        byte[] id3 = id3Header(m, cover);
        try (FileInputStream fis = new FileInputStream(in);
             FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(id3);
            long skipped = 0;
            while (skipped < skip) {
                long s = fis.skip(skip - skipped);
                if (s <= 0) break;
                skipped += s;
            }
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = fis.read(buf)) > 0) fos.write(buf, 0, r);
        }
        return out.length() > skip;
    }

    private static byte[] id3Header(Meta m, byte[] cover) {
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        write(frames, textFrame("TIT2", m.title));
        write(frames, textFrame("TPE1", m.artists));
        write(frames, textFrame("TALB", m.album));
        write(frames, textFrame("TCON", m.genre));
        write(frames, textFrame("TRCK", m.trackNo));
        write(frames, textFrame("TYER", m.year));
        if (m.version != null && !m.version.isEmpty()) write(frames, textFrame("TIT3", m.version));
        write(frames, textFrame("TXXX", "encoded_by\u0000ymmod by egorcek"));
        if (cover != null && cover.length > 0) write(frames, apic(cover));

        byte[] body = frames.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream(10 + body.length);
        out.write('I');
        out.write('D');
        out.write('3');
        out.write(3);
        out.write(0);
        out.write(0);
        byte[] size = syncSafe(body.length);
        out.write(size, 0, 4);
        write(out, body);
        return out.toByteArray();
    }

    private static byte[] textFrame(String id, String value) {
        if (value == null || value.isEmpty()) return new byte[0];
        // 0x01 = UTF-16 с BOM, безопасно для кириллицы в ID3v2.3
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(1);
        payload.write(0xFF);
        payload.write(0xFE);
        byte[] utf16 = value.getBytes(StandardCharsets.UTF_16LE);
        write(payload, utf16);
        return frame(id, payload.toByteArray());
    }

    private static byte[] apic(byte[] cover) {
        String mime = isPng(cover) ? "image/png" : "image/jpeg";
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(0); // ISO-8859-1 для mime/описания
        write(p, mime.getBytes(StandardCharsets.ISO_8859_1));
        p.write(0);
        p.write(3); // front cover
        p.write(0); // пустое описание
        write(p, cover);
        return frame("APIC", p.toByteArray());
    }

    private static byte[] frame(String id, byte[] data) {
        if (data.length == 0) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream(10 + data.length);
        write(out, id.getBytes(StandardCharsets.ISO_8859_1));
        out.write((data.length >>> 24) & 0xFF);
        out.write((data.length >>> 16) & 0xFF);
        out.write((data.length >>> 8) & 0xFF);
        out.write(data.length & 0xFF);
        out.write(0);
        out.write(0);
        write(out, data);
        return out.toByteArray();
    }

    private static byte[] syncSafe(int n) {
        return new byte[]{(byte) ((n >>> 21) & 0x7f), (byte) ((n >>> 14) & 0x7f), (byte) ((n >>> 7) & 0x7f), (byte) (n & 0x7f)};
    }

    // ------------------------------------------------------------------ flac

    private static final class Block {
        int type;
        byte[] data;
    }

    private static boolean flacFile(File in, File out, Meta m, byte[] cover) throws Exception {
        List<Block> kept = new ArrayList<>();
        long audioStart;
        try (RandomAccessFile raf = new RandomAccessFile(in, "r")) {
            byte[] magic = new byte[4];
            if (raf.read(magic) != 4 || magic[0] != 'f' || magic[1] != 'L' || magic[2] != 'a' || magic[3] != 'C') {
                return false;
            }
            long pos = 4;
            int metaBytes = 0;
            audioStart = raf.length();
            while (pos + 4 <= raf.length()) {
                raf.seek(pos);
                byte[] hdr = new byte[4];
                if (raf.read(hdr) != 4) break;
                boolean last = (hdr[0] & 0x80) != 0;
                int type = hdr[0] & 0x7F;
                int len = ((hdr[1] & 0xFF) << 16) | ((hdr[2] & 0xFF) << 8) | (hdr[3] & 0xFF);
                pos += 4;
                if (pos + len > raf.length()) break;
                metaBytes += len;
                // теги и картинки выбрасываем, остальные блоки держим в памяти
                if (type != 4 && type != 6 && type != 3 && metaBytes <= MAX_META) {
                    Block b = new Block();
                    b.type = type;
                    b.data = new byte[len];
                    raf.seek(pos);
                    raf.readFully(b.data);
                    kept.add(b);
                }
                pos += len;
                if (last) {
                    audioStart = pos;
                    break;
                }
            }
        }
        if (kept.isEmpty()) return false;

        Block vc = new Block();
        vc.type = 4;
        vc.data = vorbisComment(m);
        kept.add(vc);

        if (cover != null && cover.length > 0) {
            Block pic = new Block();
            pic.type = 6;
            pic.data = flacPicture(cover);
            if (pic.data.length > 0) kept.add(pic);
        }

        try (FileInputStream fis = new FileInputStream(in);
             FileOutputStream fos = new FileOutputStream(out)) {
            write(fos, "fLaC".getBytes(StandardCharsets.ISO_8859_1));
            for (int i = 0; i < kept.size(); i++) {
                Block b = kept.get(i);
                boolean last = i == kept.size() - 1;
                fos.write((last ? 0x80 : 0x00) | (b.type & 0x7F));
                fos.write((b.data.length >>> 16) & 0xFF);
                fos.write((b.data.length >>> 8) & 0xFF);
                fos.write(b.data.length & 0xFF);
                write(fos, b.data);
            }
            long skipped = 0;
            while (skipped < audioStart) {
                long s = fis.skip(audioStart - skipped);
                if (s <= 0) break;
                skipped += s;
            }
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = fis.read(buf)) > 0) fos.write(buf, 0, r);
        }
        return out.length() > audioStart;
    }

    private static byte[] vorbisComment(Meta m) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        putLe(out, "ymmod by egorcek");
        List<String> tags = new ArrayList<>();
        if (!m.title.isEmpty()) tags.add("TITLE=" + m.title);
        if (!m.version.isEmpty()) tags.add("VERSION=" + m.version);
        if (!m.artists.isEmpty()) tags.add("ARTIST=" + m.artists);
        if (!m.album.isEmpty()) tags.add("ALBUM=" + m.album);
        if (!m.genre.isEmpty()) tags.add("GENRE=" + m.genre);
        if (!m.year.isEmpty()) tags.add("DATE=" + m.year);
        if (!m.trackNo.isEmpty()) tags.add("TRACKNUMBER=" + m.trackNo);
        tags.add("ENCODED_BY=ymmod by egorcek");
        putLeInt(out, tags.size());
        for (String t : tags) putLe(out, t);
        return out.toByteArray();
    }

    private static byte[] flacPicture(byte[] cover) {
        boolean png = isPng(cover);
        int[] size = imageSize(cover, png);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        putBeInt(out, 3);
        putBe(out, (png ? "image/png" : "image/jpeg").getBytes(StandardCharsets.ISO_8859_1));
        putBeInt(out, 0);
        putBeInt(out, size[0]);
        putBeInt(out, size[1]);
        putBeInt(out, 24);
        putBeInt(out, 0);
        putBeInt(out, cover.length);
        write(out, cover);
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- helpers

    private static boolean isPng(byte[] b) {
        return b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
    }

    private static int[] imageSize(byte[] b, boolean png) {
        try {
            if (png) {
                int w = ((b[16] & 0xFF) << 24) | ((b[17] & 0xFF) << 16) | ((b[18] & 0xFF) << 8) | (b[19] & 0xFF);
                int h = ((b[20] & 0xFF) << 24) | ((b[21] & 0xFF) << 16) | ((b[22] & 0xFF) << 8) | (b[23] & 0xFF);
                return new int[]{w, h};
            }
            int i = 2;
            while (i + 9 < b.length) {
                if ((b[i] & 0xFF) != 0xFF) {
                    i++;
                    continue;
                }
                int marker = b[i + 1] & 0xFF;
                int len = ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
                if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                    int h = ((b[i + 5] & 0xFF) << 8) | (b[i + 6] & 0xFF);
                    int w = ((b[i + 7] & 0xFF) << 8) | (b[i + 8] & 0xFF);
                    return new int[]{w, h};
                }
                i += 2 + len;
            }
        } catch (Throwable ignored) {
        }
        return new int[]{0, 0};
    }

    private static void putLe(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        putLeInt(out, b.length);
        write(out, b);
    }

    private static void putLeInt(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    private static void putBe(ByteArrayOutputStream out, byte[] b) {
        putBeInt(out, b.length);
        write(out, b);
    }

    private static void putBeInt(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void write(ByteArrayOutputStream out, byte[] b) {
        out.write(b, 0, b.length);
    }

    private static void write(OutputStream out, byte[] b) throws Exception {
        out.write(b, 0, b.length);
    }
}
