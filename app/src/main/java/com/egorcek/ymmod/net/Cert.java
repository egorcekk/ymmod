package com.egorcek.ymmod.net;

import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.util.Base64;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import com.egorcek.ymmod.Log;

/** Самоподписанный сертификат прокси (SAN: api.music.yandex.net, *.music.yandex.nd и т.д.). */
public final class Cert {

    private static final String PASS = "egorcek";
    private static final String B64 = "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";

    private Cert() {
    }

    public static SSLContext serverContext() {
        try {
            TrustHook.BYPASS.set(Boolean.TRUE);
            byte[] p12 = Base64.getMimeDecoder().decode(B64);
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(new ByteArrayInputStream(p12), PASS.toCharArray());
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, PASS.toCharArray());
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), null, null);
            return ctx;
        } catch (Throwable t) {
            Log.e("cert", t);
            return null;
        } finally {
            TrustHook.BYPASS.remove();
        }
    }
}
