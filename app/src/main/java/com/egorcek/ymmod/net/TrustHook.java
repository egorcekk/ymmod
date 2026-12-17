package com.egorcek.ymmod.net;

import java.net.Socket;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

import com.egorcek.ymmod.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Прокси отдаёт самоподписанный сертификат, поэтому подменяем TrustManager
 * в каждом SSLContext, который создаёт приложение. Хостнейм проверяется штатно —
 * в сертификате прописаны все нужные SAN.
 */
public final class TrustHook {

    private static final ThreadLocal<Boolean> BUSY = new ThreadLocal<>();

    /** true, когда TrustManager должен остаться штатным (наш собственный upstream). */
    public static final ThreadLocal<Boolean> BYPASS = new ThreadLocal<>();

    private TrustHook() {
    }

    public static void install() {
        XposedBridge.hookAllMethods(SSLContext.class, "init", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(BUSY.get())) return;
                if (Boolean.TRUE.equals(BYPASS.get())) return;
                if (param.args.length < 2) return;
                BUSY.set(Boolean.TRUE);
                try {
                    param.args[1] = new TrustManager[]{new TrustAll()};
                } catch (Throwable t) {
                    Log.e("trust hook", t);
                } finally {
                    BUSY.remove();
                }
            }
        });
    }

    public static final class TrustAll extends X509ExtendedTrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
