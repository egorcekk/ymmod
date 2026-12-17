package com.egorcek.ymmod.dl;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Теги без сторонних библиотек: ID3v2.3 для mp3 и VorbisComment+Picture для flac.
 * Обложка вшивается в файл — как в десктопном моде через ffmpeg.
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

    private Tagger() {
    }

    public static byte[] tag(byte[] audio, boolean flac, Meta meta, byte[] cover) {
        try {
            return flac ? flac(audio, meta, cover) : mp3(audio, meta, cover);
        } catch (Throwable t) {
            return audio;
        }
    }

    // ------------------------------------------------------------------- mp3

    private static byte[] mp3(byte[] data, Meta m, byte[] cover) {
        int offset = 0;
        if (data.length > 10 && data[0] == 'I' && data[1] == 'D' && data[2] == '3') {
            int size = ((data[6] & 0x7f) << 21) | ((data[7] & 0x7f) << 14) | ((data[8] & 0x7f) << 7) | (data[9] & 0x7f);
            offset = 10 + size;
            if (offset > data.length) offset = 0;
        }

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
        ByteArrayOutputStream out = new ByteArrayOutputStream(10 + body.length + data.length - offset);
        out.write('I');
        out.write('D');
        out.write('3');
        out.write(3);
        out.write(0);
        out.write(0);
        byte[] size = syncSafe(body.length);
        out.write(size, 0, 4);
        write(out, body);
        write(out, data, offset, data.length - offset);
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

    private static byte[] flac(byte[] data, Meta m, byte[] cover) throws Exception {
        if (data.length < 8 || data[0] != 'f' || data[1] != 'L' || data[2] != 'a' || data[3] != 'C') return data;

        int pos = 4;
        List<Block> blocks = new ArrayList<>();
        int audioStart = data.length;
        while (pos + 4 <= data.length) {
            int b0 = data[pos] & 0xFF;
            boolean last = (b0 & 0x80) != 0;
            int type = b0 & 0x7F;
            int len = ((data[pos + 1] & 0xFF) << 16) | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            pos += 4;
            if (pos + len > data.length) break;
            Block b = new Block();
            b.type = type;
            b.data = new byte[len];
            System.arraycopy(data, pos, b.data, 0, len);
            blocks.add(b);
            pos += len;
            if (last) {
                audioStart = pos;
                break;
            }
        }

        List<Block> kept = new ArrayList<>();
        for (Block b : blocks) {
            // выкидываем старые теги и картинки
            if (b.type == 4 || b.type == 6 || b.type == 3) continue;
            kept.add(b);
        }
        if (kept.isEmpty()) return data;

        Block vc = new Block();
        vc.type = 4;
        vc.data = vorbisComment(m);
        kept.add(vc);

        if (cover != null && cover.length > 0 && vc.data != null) {
            Block pic = new Block();
            pic.type = 6;
            pic.data = flacPicture(cover);
            if (pic.data.length > 0) kept.add(pic);
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length + 64 * 1024);
        write(out, "fLaC".getBytes(StandardCharsets.ISO_8859_1));
        for (int i = 0; i < kept.size(); i++) {
            Block b = kept.get(i);
            boolean last = i == kept.size() - 1;
            out.write((last ? 0x80 : 0x00) | (b.type & 0x7F));
            out.write((b.data.length >>> 16) & 0xFF);
            out.write((b.data.length >>> 8) & 0xFF);
            out.write(b.data.length & 0xFF);
            write(out, b.data);
        }
        write(out, data, audioStart, data.length - audioStart);
        return out.toByteArray();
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

    private static void write(ByteArrayOutputStream out, byte[] b, int off, int len) {
        out.write(b, off, len);
    }
}
