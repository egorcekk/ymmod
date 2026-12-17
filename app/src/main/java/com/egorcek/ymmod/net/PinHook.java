package com.egorcek.ymmod.net;

import de.robv.android.xposed.XC_MethodHook;import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * okhttp-пиннинг ломает подмену сертификата: цепочка — это наш прокси-серт,
 * а не yandex. Гасим проверку, если класс вообще есть в приложении.
 */
public final class PinHook {

    private PinHook() {
    }

    public static void install() {
        try {
            Class<?> pinner = XposedHelpers.findClass("okhttp3.CertificatePinner", PinHook.class.getClassLoader());
            XposedBridge.hookAllMethods(pinner, "check", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                }
            });
            XposedBridge.hookAllMethods(pinner, "check$okhttp", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                }
            });
        } catch (Throwable ignored) {
            // пиннинга нет или okhttp обфусцирован — тогда он и не мешает
        }
    }
}
