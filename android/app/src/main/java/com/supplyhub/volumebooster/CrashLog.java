package com.supplyhub.volumebooster;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Process;
import android.webkit.WebView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;

/**
 * Remembers why the app last closed, so the next launch can show the error on screen instead of
 * vanishing again. Nothing leaves the phone: the text is only shown, and copied if you tap Copy.
 */
final class CrashLog {
    private static final String FILE = "last-crash.txt";
    private static boolean installed;

    private CrashLog() {}

    static synchronized void install(Context c) {
        if (installed) return;
        installed = true;
        final Context app = c.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try { save(app, "Crash on the " + t.getName() + " thread", e); } catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(t, e);
            else { Process.killProcess(Process.myPid()); System.exit(10); }
        });
    }

    /** Records a problem that stopped the app from working, even though it did not crash. */
    static void save(Context c, String what, Throwable e) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        pw.println(what);
        pw.println(device(c));
        pw.println();
        if (e != null) e.printStackTrace(pw);
        pw.flush();
        try (FileOutputStream out = new FileOutputStream(new File(c.getFilesDir(), FILE))) {
            out.write(sw.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    static String read(Context c) {
        File f = new File(c.getFilesDir(), FILE);
        if (!f.isFile()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 64 * 1024)];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static void clear(Context c) {
        //noinspection ResultOfMethodCallIgnored
        new File(c.getFilesDir(), FILE).delete();
    }

    static String device(Context c) {
        String app = "?";
        try { app = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Throwable ignored) {}
        String webview = "none";
        try {
            PackageInfo w = WebView.getCurrentWebViewPackage();
            if (w != null) webview = w.packageName + " " + w.versionName;
        } catch (Throwable ignored) {}
        return "App " + app + " · " + Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ") · WebView " + webview;
    }
}
