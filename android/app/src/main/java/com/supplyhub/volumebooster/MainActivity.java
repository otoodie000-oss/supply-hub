package com.supplyhub.volumebooster;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;

/** Hosts the fader page and gives it a bridge (window.Native) to the system-wide boost, haptics and volume. */
public class MainActivity extends Activity {
    private static final String TAG = "VolumeBooster";
    private static final int FILE_REQ = 7, NOTIF_REQ = 8;
    private static volatile WeakReference<MainActivity> live = new WeakReference<>(null);

    private FrameLayout root;
    private WebView web;
    private ValueCallback<Uri[]> fileCb;
    private boolean listening;
    private int rendererDeaths;
    private boolean night;
    private int bg;

    private final BroadcastReceiver volumeRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { sync(); }
    };
    private final AudioDeviceCallback deviceCb = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { sync(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { sync(); }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        CrashLog.install(this);
        night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        bg = night ? 0xFF17171A : 0xFFE8E6E1;

        root = new FrameLayout(this);
        root.setBackgroundColor(bg);
        root.setOnApplyWindowInsetsListener((v, in) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets s = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(s.left, s.top, s.right, s.bottom);
            } else {
                v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                        in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            }
            return in;
        });
        setContentView(root);
        // Only after setContentView: before it the window has no decor view, and asking it for its
        // insets controller crashed version 1.0 on launch on Android 11 and newer.
        try { drawEdgeToEdge(); } catch (Throwable t) { Log.w(TAG, "edge to edge", t); }
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        // Last time the app closed on its own: say why, instead of closing again.
        String crash = CrashLog.read(this);
        if (crash != null) {
            showProblem("Volume Booster closed unexpectedly last time",
                    "Tap Copy and send this to whoever gave you the app, then Try again.", crash);
            return;
        }
        try {
            Booster.init(this);
        } catch (Throwable t) {
            Log.e(TAG, "booster init", t);   // the fader still works; only other apps' sessions are not followed
        }
        openPage();
    }

    /** Builds the WebView and loads the fader. Falls back to a plain message if the phone's WebView is missing. */
    private void openPage() {
        root.removeAllViews();
        try {
            web = new WebView(this);
        } catch (Throwable t) {
            web = null;
            CrashLog.save(this, "Could not start Android System WebView", t);
            String details = CrashLog.read(this);
            CrashLog.clear(this);
            showProblem("Android System WebView is not available",
                    "Volume Booster draws its screen with Android System WebView. Turn it on or update it in Settings > Apps, "
                            + "or from the Play Store, then open Volume Booster again.", details);
            return;
        }
        // Lets a computer inspect the page over USB, in debug builds only.
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true);
        web.setBackgroundColor(bg);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "Native");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    startActivityForResult(params.createIntent(), FILE_REQ);
                } catch (ActivityNotFoundException e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR)
                    Log.e(TAG, "page: " + m.message() + " @" + m.sourceId() + ":" + m.lineNumber());
                return false;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if ("file".equals(u.getScheme())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (ActivityNotFoundException ignored) {}
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (!req.isForMainFrame()) return;
                showProblem("The fader page did not load", "Close Volume Booster and open it again.",
                        err.getErrorCode() + " " + err.getDescription() + "\n" + CrashLog.device(MainActivity.this));
            }

            // Without this, Android closes the whole app when the page's renderer dies (low memory, a WebView update...).
            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                Log.e(TAG, "renderer gone, crashed=" + detail.didCrash());
                if (view == web) {
                    root.removeView(web);
                    web.destroy();
                    web = null;
                }
                if (++rendererDeaths <= 2) openPage();
                else showProblem("The fader page keeps stopping",
                        "Update Android System WebView from the Play Store, then open Volume Booster again.",
                        "Renderer " + (detail.didCrash() ? "crashed" : "was stopped by Android") + " " + rendererDeaths
                                + " times\n" + CrashLog.device(MainActivity.this));
                return true;
            }
        });
        web.loadUrl("file:///android_asset/index.html");
    }

    /** A plain native screen for when the page can't run. */
    private void showProblem(String title, String body, String details) {
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        root.removeAllViews();
        int ink = night ? 0xFFF1EFEA : 0xFF151515, muted = night ? 0xFFA5A29B : 0xFF5B5954;
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        col.setPadding(pad, pad, pad, pad);

        TextView h = new TextView(this);
        h.setText(title);
        h.setTextColor(ink);
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(h);

        TextView p = new TextView(this);
        p.setText(body);
        p.setTextColor(muted);
        p.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        p.setPadding(0, dp(8), 0, dp(14));
        col.addView(p);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button copy = new Button(this);
        copy.setText(R.string.copy);
        copy.setOnClickListener(v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Volume Booster error", details));
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        });
        Button retry = new Button(this);
        retry.setText(R.string.try_again);
        retry.setOnClickListener(v -> {
            CrashLog.clear(this);
            rendererDeaths = 0;
            try { Booster.init(this); } catch (Throwable t) { Log.e(TAG, "booster init", t); }
            openPage();
        });
        row.addView(copy);
        row.addView(retry);
        col.addView(row);

        TextView d = new TextView(this);
        d.setText(details == null ? "" : details);
        d.setTextColor(ink);
        d.setTextIsSelectable(true);
        d.setTypeface(Typeface.MONOSPACE);
        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        d.setPadding(0, dp(14), 0, 0);
        col.addView(d);

        ScrollView sv = new ScrollView(this);
        sv.addView(col);
        root.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP));
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @SuppressWarnings("deprecation")
    private void drawEdgeToEdge() {
        Window w = getWindow();
        w.getDecorView();   // makes sure the decor view exists
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            WindowInsetsController ic = w.getInsetsController();
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (ic != null) ic.setSystemBarsAppearance(night ? 0 : light, light);
        } else {
            int f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (!night) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            w.getDecorView().setSystemUiVisibility(f);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        live = new WeakReference<>(this);
        try {
            IntentFilter f = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(volumeRx, f, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(volumeRx, f);
            AudioManager am = getSystemService(AudioManager.class);
            if (am != null) am.registerAudioDeviceCallback(deviceCb, new Handler(Looper.getMainLooper()));
            listening = true;
        } catch (Throwable t) {
            Log.w(TAG, "volume listeners", t);   // the page just won't follow the volume keys live
        }
        sync();
    }

    @Override
    protected void onPause() {
        live.clear();
        if (listening) {
            listening = false;
            try { unregisterReceiver(volumeRx); } catch (Throwable ignored) {}
            try {
                AudioManager am = getSystemService(AudioManager.class);
                if (am != null) am.unregisterAudioDeviceCallback(deviceCb);
            } catch (Throwable ignored) {}
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == FILE_REQ && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            fileCb = null;
        }
    }

    /** Ask the page to re-read the boost, volume and headphone state. */
    void sync() {
        runOnUiThread(() -> {
            if (web != null && !isDestroyed()) web.evaluateJavascript("window.vbSync&&vbSync()", null);
        });
    }

    static void syncLive() {
        MainActivity a = live.get();
        if (a != null) a.sync();
    }

    /** Ask once, after the first boost, so the Stop button in the notification shows. */
    private void askForNotifications() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences p = getSharedPreferences("vb", MODE_PRIVATE);
        if (p.getBoolean("askedNotif", false)) return;
        p.edit().putBoolean("askedNotif", true).apply();
        runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIF_REQ));
    }

    /**
     * Called from the page's JavaScript as window.Native, on WebView's own thread. Each call is guarded:
     * a phone that refuses one audio feature must never take the whole app down.
     */
    final class Bridge {
        @JavascriptInterface public String setBoost(int level) {
            try { Booster.setLevel(MainActivity.this, level); } catch (Throwable t) { Log.e(TAG, "setBoost", t); }
            return state();
        }
        @JavascriptInterface public String state() {
            try { return Booster.state(MainActivity.this); } catch (Throwable t) { Log.e(TAG, "state", t); return "{}"; }
        }
        @JavascriptInterface public void settled() {
            try { if (Booster.level() > Booster.MIN) askForNotifications(); } catch (Throwable t) { Log.e(TAG, "settled", t); }
        }
        @JavascriptInterface public void haptic(String kind) {
            try { Haptics.play(MainActivity.this, kind == null ? "" : kind); } catch (Throwable t) { Log.w(TAG, "haptic", t); }
        }
        @JavascriptInterface public void setSpeaker(boolean on) {
            try { Booster.setSpeaker(on); } catch (Throwable t) { Log.e(TAG, "setSpeaker", t); }
        }
        @JavascriptInterface public void maxVolume() {
            try { Booster.maxVolume(MainActivity.this); } catch (Throwable t) { Log.e(TAG, "maxVolume", t); }
        }
    }
}
