package com.egorcek.ymmod;

import de.robv.android.xposed.XposedBridge;

/** Лог в logcat под тегом Xposed. */
public final class Log {
    private static final String TAG = "[ymmod] ";

    private Log() {
    }

    public static void d(String msg) {
        try {
            XposedBridge.log(TAG + msg);
        } catch (Throwable ignored) {
            try {
                android.util.Log.i("ymmod", msg);
            } catch (Throwable ignored2) {
            }
        }
    }

    public static void e(String msg, Throwable t) {
        d(msg + ": " + (t == null ? "null" : t.toString()));
        try {
            XposedBridge.log(t);
        } catch (Throwable ignored) {
        }
    }
}
