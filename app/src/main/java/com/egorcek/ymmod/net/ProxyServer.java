package com.egorcek.ymmod.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import com.egorcek.ymmod.Log;

/**
 * Локальный TLS-прокси на 127.0.0.1.
 * Приложение думает, что говорит с api.music.yandex.net, а мы правим запросы и ответы.
 */
public final class ProxyServer {

    public static final int PORT = 47123;
    private static final int MAX_BODY = 24 * 1024 * 1024;

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ymmod-io");
        t.setDaemon(true);
        return t;
    });

    private static volatile boolean started;
    private static SSLContext ctx;
    private static SSLSocketFactory upstream;

    private ProxyServer() {
    }

    public static synchronized void start() {
        if (started) return;
        ctx = Cert.serverContext();
        if (ctx == null) return;
        try {
            SSLServerSocket ss = (SSLServerSocket) ctx.getServerSocketFactory().createServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), PORT), 128);
            Thread t = new Thread(() -> acceptLoop(ss), "ymmod-proxy");
            t.setDaemon(true);
            t.start();
            started = true;
            Log.d("proxy listening on " + PORT);
        } catch (Throwable t) {
            Log.e("proxy bind", t);
        }
    }

    /** Своя фабрика с обычной проверкой сертификатов — TrustHook её не трогает. */
    private static synchronized SSLSocketFactory upstream() throws Exception {
        if (upstream != null) return upstream;
        TrustHook.BYPASS.set(Boolean.TRUE);
        try {
            SSLContext c = SSLContext.getInstance("TLS");
            c.init(null, null, null);
            upstream = c.getSocketFactory();
            return upstream;
        } finally {
            TrustHook.BYPASS.remove();
        }
    }

    private static void acceptLoop(SSLServerSocket ss) {
        try {
            while (true) {
                final Socket s = ss.accept();
                try {
                    POOL.execute(() -> handle(s));
                } catch (Throwable ignored) {
                    close(s);
                }
            }
        } catch (Throwable t) {
            Log.e("proxy accept", t);
        }
    }

    private static void handle(Socket client) {
        try {
            client.setSoTimeout(30000);
            InputStream cin = client.getInputStream();
            OutputStream cout = client.getOutputStream();

            Http.Head req = Http.readHead(cin, 64 * 1024);
            byte[] reqBody = req.method().equals("GET") || req.method().equals("HEAD")
                    ? new byte[0] : Http.readBody(cin, req);

            String host = req.host();
            if (host.isEmpty()) {
                writeSimple(cout, 400, "bad host");
                return;
            }
            if (!DnsHook.isTarget(host)) {
                writeSimple(cout, 403, "blocked");
                return;
            }

            String auth = req.header("Authorization");
            if (auth != null && auth.startsWith("OAuth ")) {
                com.egorcek.ymmod.Config.token = auth;
            }

            String path = req.path();
            String newPath = Rewriter.rewritePath(path, auth);

            req.removeHeader("Accept-Encoding");
            req.setHeader("Host", host);
            req.removeHeader("Connection");
            req.setHeader("Connection", "close");

            Http.Head resp;
            byte[] respBody;
            SSLSocket up = null;
            try {
                up = connect(host);
                OutputStream uo = up.getOutputStream();
                uo.write(Http.buildHead(req.method() + " " + newPath + " HTTP/1.1", req.headers));
                if (reqBody.length > 0) uo.write(reqBody);
                uo.flush();

                InputStream ui = up.getInputStream();
                resp = Http.readHead(ui, 64 * 1024);
                respBody = Http.readBody(ui, resp);
            } finally {
                close(up);
            }

            boolean json = isJson(resp);
            boolean encoded = resp.header("Content-Encoding") != null;

            if (json && !encoded && respBody.length > 0 && respBody.length < MAX_BODY) {
                String text = new String(respBody, StandardCharsets.UTF_8);
                String rewritten = Rewriter.rewriteResponse(host, path, text, auth);
                if (rewritten != null && !rewritten.equals(text)) {
                    respBody = rewritten.getBytes(StandardCharsets.UTF_8);
                }
            }

            resp.removeHeader("Transfer-Encoding");
            resp.removeHeader("Connection");
            resp.removeHeader("Content-Length");
            resp.setHeader("Content-Length", String.valueOf(respBody.length));
            resp.setHeader("Connection", "close");

            String status = resp.startLine;
            if (status == null || !status.startsWith("HTTP/")) {
                status = "HTTP/1.1 200 OK";
            }
            cout.write(Http.buildHead(status, resp.headers));
            if (!req.method().equals("HEAD")) cout.write(respBody);
            cout.flush();
        } catch (Throwable t) {
            Log.e("proxy handle", t);
        } finally {
            close(client);
        }
    }

    private static boolean isJson(Http.Head resp) {
        String ct = resp.header("Content-Type");
        return ct != null && ct.toLowerCase().contains("json");
    }

    private static SSLSocket connect(String host) throws Exception {
        SSLSocket socket = (SSLSocket) upstream().createSocket();
        socket.setSoTimeout(30000);
        DnsHook.BYPASS.set(Boolean.TRUE);
        try {
            socket.connect(new InetSocketAddress(host, 443), 15000);
        } finally {
            DnsHook.BYPASS.remove();
        }
        try {
            SSLParameters p = socket.getSSLParameters();
            p.setServerNames(Collections.singletonList(new SNIHostName(host)));
            socket.setSSLParameters(p);
        } catch (Throwable ignored) {
        }
        socket.startHandshake();
        return socket;
    }

    private static void writeSimple(OutputStream out, int code, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " X\r\nContent-Type: text/plain\r\nContent-Length: "
                + body.length + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static void close(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (Throwable ignored) {
        }
    }
}
