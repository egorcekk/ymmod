package com.egorcek.ymmod.net;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Минимальный HTTP/1.1 разбор: только то, что гоняет okhttp. */
public final class Http {

    public static final class Head {
        public String startLine = "";
        public final List<String[]> headers = new ArrayList<>();

        public String header(String name) {
            for (String[] h : headers) {
                if (h[0].equalsIgnoreCase(name)) return h[1];
            }
            return null;
        }

        public void removeHeader(String name) {
            headers.removeIf(h -> h[0].equalsIgnoreCase(name));
        }

        public void setHeader(String name, String value) {
            removeHeader(name);
            headers.add(new String[]{name, value});
        }

        public String host() {
            String h = header("Host");
            if (h == null) return "";
            int i = h.lastIndexOf(':');
            return i > 0 && h.indexOf(']') < 0 ? h.substring(0, i) : h;
        }

        public String path() {
            // startLine: GET https://host/path?q HTTP/1.1  |  GET /path?q HTTP/1.1
            int sp1 = startLine.indexOf(' ');
            int sp2 = startLine.indexOf(' ', sp1 + 1);
            if (sp1 < 0) return "/";
            String target = sp2 < 0 ? startLine.substring(sp1 + 1) : startLine.substring(sp1 + 1, sp2);
            int scheme = target.indexOf("://");
            if (scheme > 0) {
                int slash = target.indexOf('/', scheme + 3);
                target = slash < 0 ? "/" : target.substring(slash);
            }
            return target.isEmpty() ? "/" : target;
        }

        public String method() {
            int sp = startLine.indexOf(' ');
            return sp < 0 ? "GET" : startLine.substring(0, sp);
        }
    }

    private Http() {
    }

    public static Head readHead(InputStream in, int max) throws IOException {
        Head head = new Head();
        StringBuilder sb = new StringBuilder();
        int prev1 = -1, prev2 = -1, prev3 = -1, prev4 = -1;
        while (true) {
            int b = in.read();
            if (b < 0) {
                if (sb.length() == 0) throw new EOFException("empty");
                break;
            }
            sb.append((char) b);
            if (sb.length() > max) throw new IOException("head too big");
            if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') {
                sb.setLength(sb.length() - 4);
                break;
            }
            prev4 = prev3;
            prev3 = prev2;
            prev2 = prev1;
            prev1 = b;
        }
        String[] lines = sb.toString().split("\r\n");
        if (lines.length == 0) throw new IOException("bad head");
        head.startLine = lines[0];
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            int c = line.indexOf(':');
            if (c <= 0) continue;
            head.headers.add(new String[]{line.substring(0, c).trim(), line.substring(c + 1).trim()});
        }
        return head;
    }

    public static byte[] readBody(InputStream in, Head head) throws IOException {
        String te = head.header("Transfer-Encoding");
        if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
            return readChunked(in);
        }
        String cl = head.header("Content-Length");
        if (cl != null) {
            int len;
            try {
                len = Integer.parseInt(cl.trim());
            } catch (NumberFormatException e) {
                return new byte[0];
            }
            if (len <= 0) return new byte[0];
            return readExact(in, len);
        }
        return new byte[0];
    }

    public static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r < 0) throw new EOFException("short body");
            off += r;
        }
        return buf;
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String line = readLine(in);
            int semi = line.indexOf(';');
            if (semi >= 0) line = line.substring(0, semi);
            int size = Integer.parseInt(line.trim(), 16);
            if (size == 0) {
                readLine(in); // трейлер
                return out.toByteArray();
            }
            out.write(readExact(in, size));
            readLine(in);
        }
    }

    public static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') break;
            if (b != '\r') sb.append((char) b);
            if (sb.length() > 16384) throw new IOException("line too long");
        }
        return sb.toString();
    }

    public static byte[] buildHead(String statusOrRequest, List<String[]> headers) {
        StringBuilder sb = new StringBuilder();
        sb.append(statusOrRequest).append("\r\n");
        for (String[] h : headers) {
            sb.append(h[0]).append(": ").append(h[1]).append("\r\n");
        }
        sb.append("\r\n");
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    public static int statusCode(Head head) {
        try {
            String[] p = head.startLine.split(" ");
            return Integer.parseInt(p[1]);
        } catch (Throwable t) {
            return 0;
        }
    }
}
