package com.egorcek.ymmod.net;

import java.net.InetAddress;

import com.egorcek.ymmod.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/** Подменяем DNS только для хостов, которые перехватывает наш прокси. */
public final class DnsHook {

    private static final byte[] LOOPBACK = {127, 0, 0, 1};

    /** true внутри потока прокси, чтобы он мог ходить на реальные IP. */
    public static final ThreadLocal<Boolean> BYPASS = new ThreadLocal<>();

    private DnsHook() {
    }

    public static boolean isTarget(String host) {
        if (host == null || host.isEmpty()) return false;
        String h = host.toLowerCase();
        if (h.endsWith(".local") || h.equals("localhost")) return false;
        return h.equals("api.music.yandex.net")
                || h.equals("music.yandex.net")
                || h.equals("music.yandex.ru")
                || h.equals("api.music.yandex.ru")
                || h.equals("api.music.yandex.by")
                || h.equals("api.music.yandex.kz");
    }

    public static void install() {
        XposedHelpers.findAndHookMethod(InetAddress.class, "getAllByName", String.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(BYPASS.get())) return;

                Object a0 = param.args[0];
                if (!(a0 instanceof String)) return;
                String host = (String) a0;
                if (!isTarget(host)) return;

                try {
                    param.setResult(new InetAddress[]{InetAddress.getByAddress(host, LOOPBACK)});
                } catch (Throwable t) {
                    Log.e("dns redirect " + host, t);
                }
            }
        });
    }
}
