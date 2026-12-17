package com.egorcek.ymmod;

import android.app.Application;

import com.egorcek.ymmod.net.DnsHook;
import com.egorcek.ymmod.net.PinHook;
import com.egorcek.ymmod.net.ProxyServer;
import com.egorcek.ymmod.net.TrustHook;
import com.egorcek.ymmod.ui.PanelHook;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * Точка входа модуля.
 * Внутри приложения поднимаем локальный TLS-прокси, заворачиваем на него music.yandex.net
 * и правим запросы/ответы. Имена классов самого приложения обфусцированы,
 * поэтому хук цепляется только за стабильные API (InetAddress, SSLContext).
 */
public class Hook implements IXposedHookLoadPackage {

    public static final String TARGET = "ru.yandex.music";

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        if (!TARGET.equals(lpparam.packageName)) return;
        // в :push/:background процессах ни прокси, ни хуки не нужны — только конфликт портов
        String proc = lpparam.processName;
        if (proc != null && !proc.equals(lpparam.packageName)) return;

        Log.d("loading into " + lpparam.packageName + " (" + lpparam.processName + ")");

        try {
            Application app = appOf(lpparam);
            if (app != null) Config.init(app);
        } catch (Throwable t) {
            Log.e("config", t);
        }

        try {
            DnsHook.install();
        } catch (Throwable t) {
            Log.e("dns hook", t);
        }

        try {
            TrustHook.install();
        } catch (Throwable t) {
            Log.e("trust hook", t);
        }

        try {
            PinHook.install();
        } catch (Throwable t) {
            Log.e("pin hook", t);
        }

        try {
            ProxyServer.start();
        } catch (Throwable t) {
            Log.e("proxy start", t);
        }

        try {
            PanelHook.install(lpparam);
        } catch (Throwable t) {
            Log.e("panel hook", t);
        }
    }

    private static Application appOf(LoadPackageParam lpparam) {
        try {
            Object at = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", lpparam.classLoader),
                    "currentApplication");
            return at instanceof Application ? (Application) at : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
