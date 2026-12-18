package com.egorcek.ymmod;

import android.app.Application;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

/**
 * Диагностика без root и adb: пишет отчёт прямо в Downloads.
 * ymmod-load.txt — перезаписывается при каждом старте процесса (доказательство, что модуль загрузился);
 * ymmod-crash-*.txt — необработанное исключение или выход из процесса со стеком вызвавшего.
 */
public final class Crash {

    private static final StringBuilder notes = new StringBuilder();
    private static volatile Application ctx;
    private static volatile boolean installed;

    private Crash() {
    }

    public static void install(Application app) {
        if (installed) return;
        installed = true;
        ctx = app;

        note("module loaded в " + (app == null ? "null app" : app.getPackageName())
                + ", pid " + android.os.Process.myPid()
                + ", sdk " + Build.VERSION.SDK_INT + ", abi " + Build.SUPPORTED_ABIS[0]);
        save("ymmod-load.txt", report("загрузка модуля", null));

        try {
            Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
                save("ymmod-crash-" + stamp() + ".txt", report("uncaught в " + t.getName(), e));
                if (prev != null) {
                    try {
                        prev.uncaughtException(t, e);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            Log.e("crash handler", t);
        }

        exitHook("java.lang.Runtime", "halt", int.class);
        exitHook("java.lang.System", "exit", int.class);
        exitHook("android.os.Process", "killProcess", int.class);
    }

    public static void note(String msg) {
        synchronized (notes) {
            notes.append(now()).append(' ').append(msg).append('\n');
        }
        Log.d(msg);
    }

    private static void exitHook(String cls, String method, Class<?> arg) {
        try {
            XposedHelpers.findAndHookMethod(cls, Crash.class.getClassLoader(), method, arg,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            save("ymmod-exit-" + stamp() + ".txt",
                                    report(method + "(" + param.args[0] + ")", null));
                        }
                    });
        } catch (Throwable t) {
            Log.e("exit hook " + method, t);
        }
    }

    private static String report(String title, Throwable t) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        pw.println(title + " · " + now());
        pw.println("sdk=" + Build.VERSION.SDK_INT + " abi=" + Build.SUPPORTED_ABIS[0]
                + " pid=" + android.os.Process.myPid());
        pw.println("--- шаги ---");
        synchronized (notes) {
            pw.print(notes);
        }
        if (t != null) {
            pw.println("--- стек ---");
            t.printStackTrace(pw);
            Throwable c = t.getCause();
            while (c != null) {
                pw.println("--- причина ---");
                c.printStackTrace(pw);
                c = c.getCause();
            }
        }
        pw.flush();
        return sw.toString();
    }

    /** Пишет в /sdcard/Download; если не вышло — в Android/data/<пакет>/files и в logcat. */
    private static void save(String name, String body) {
        try {
            Application a = app();
            if (a == null) {
                Log.d("crash dump без контекста: " + body);
                return;
            }
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                // тот же файл уже есть — заменяем, иначе получим "ymmod-load (1).txt"
                try {
                    a.getContentResolver().delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            MediaStore.MediaColumns.DISPLAY_NAME + "=? AND "
                                    + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                            new String[]{name, Environment.DIRECTORY_DOWNLOADS + "/"});
                } catch (Throwable ignored) {
                }
                Uri uri = a.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    try (OutputStream out = a.getContentResolver().openOutputStream(uri)) {
                        if (out != null) out.write(body.getBytes("UTF-8"));
                    }
                    v.clear();
                    v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    a.getContentResolver().update(uri, v, null, null);
                    return;
                }
            }
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            File f = new File(dir, name);
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(body.getBytes("UTF-8"));
            }
        } catch (Throwable t) {
            Log.e("crash dump " + name, t);
            try {
                Application a2 = app();
                File f = a2 == null ? null : new File(a2.getExternalFilesDir(null), name);
                if (f != null) {
                    try (FileOutputStream out = new FileOutputStream(f)) {
                        out.write(body.getBytes("UTF-8"));
                    }
                }
            } catch (Throwable t2) {
                Log.e("crash dump fallback", t2);
            }
        }
    }

    /** Application может ещё не существовать в момент install — пробуем достать позже. */
    private static Application app() {
        Application a = ctx;
        if (a != null) return a;
        try {
            Object o = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", Crash.class.getClassLoader()),
                    "currentApplication");
            if (o instanceof Application) {
                ctx = (Application) o;
                return ctx;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String stamp() {
        return new SimpleDateFormat("MMdd-HHmmss", Locale.US).format(new Date());
    }

    private static String now() {
        return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
    }
}
