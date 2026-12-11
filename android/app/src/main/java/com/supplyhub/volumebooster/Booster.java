package com.supplyhub.volumebooster;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The boost itself, on audio session 0 (the phone's output mix) so every app gets louder.
 * Through the phone speaker with speaker tuning on (Android 9+): the Maximizer (speaker tuning, three-band
 * compressor, limiter). With headphones or Bluetooth, with tuning off, on older phones, or where a phone
 * refuses the Maximizer: Android's LoudnessEnhancer, version 1.0's engine, which has a hard ceiling.
 * Where a phone refuses effects on the output mix altogether, the booster attaches to each app that
 * announces its own audio session instead.
 */
final class Booster {
    static final int MIN = 100, MAX = 1000;

    @SuppressLint("StaticFieldLeak") // application context only
    private static Context app;
    private static int level = MIN;
    private static boolean speaker = true;         // speaker tuning; the page sends the saved choice on open
    private static Boolean global;                 // null until first tried
    private static boolean dpRefused = Build.VERSION.SDK_INT < 28;
    private static Maximizer mixMax;               // the speaker engine, or else...
    private static LoudnessEnhancer mixLe;         // ...the 1.0 engine
    private static Equalizer mixEq;                // speaker tuning for the 1.0 engine
    private static boolean speakerOut = true;      // false with headphones or Bluetooth
    private static final Set<Integer> openSessions = new HashSet<>();
    private static final Map<Integer, LoudnessEnhancer> sessionLe = new HashMap<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Runnable stopLater = () -> {
        synchronized (Booster.class) {
            if (level <= MIN && app != null) app.stopService(new Intent(app, BoostService.class));
        }
    };

    private Booster() {}

    /** Called once per process: listens for apps opening and closing their audio sessions. */
    static synchronized void init(Context c) {
        if (app != null) return;
        app = c.getApplicationContext();
        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent i) {
                int id = i.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioManager.ERROR);
                if (id <= 0) return;
                boolean open = AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION.equals(i.getAction());
                synchronized (Booster.class) {
                    if (open) {
                        openSessions.add(id);
                        if (level > MIN && Boolean.FALSE.equals(global)) attachSession(id);
                    } else {
                        openSessions.remove(id);
                        LoudnessEnhancer le = sessionLe.remove(id);
                        if (le != null) le.release();
                    }
                }
                MainActivity.syncLive();
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
        f.addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
        // Exported on purpose: music apps announce their sessions with this broadcast.
        app.registerReceiver(rx, f, Build.VERSION.SDK_INT >= 33 ? Context.RECEIVER_EXPORTED : 0);

        // Plugging in headphones or Bluetooth switches to 1.0's engine straight away, and back again.
        AudioManager am = app.getSystemService(AudioManager.class);
        speakerOut = !headphones(app);
        am.registerAudioDeviceCallback(new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] d) { outputChanged(); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] d) { outputChanged(); }
        }, main);
    }

    private static void outputChanged() {
        useOutput(!headphones(app));
    }

    /** Switches engine when sound moves between the speaker and headphones. Package-private for the tests. */
    static void useOutput(boolean toSpeaker) {
        synchronized (Booster.class) {
            if (toSpeaker == speakerOut) return;
            speakerOut = toSpeaker;
            switchEngine();
        }
        if (app != null) BoostService.refreshSoon(app);
        MainActivity.syncLive();
    }

    /** The speaker engine runs only through the speaker, with speaker tuning on, where the phone allows it. */
    private static boolean wantMaximizer() {
        return !dpRefused && speakerOut && speaker;
    }

    private static void switchEngine() {
        if (level <= MIN || !Boolean.TRUE.equals(global)) return;
        if ((mixMax != null) == wantMaximizer()) return;
        releaseMix();
        ensureEffects();
        applyGain();
        applySpeaker();
    }

    static synchronized int level() { return level; }

    /** The 1.0 engine's curve: 100% = no change, 1000% = +20 dB, MAX adds 6 dB of drive, as in the web version. */
    static int gainMb(int v) {
        if (v <= MIN) return 0;
        return (int) Math.round(2000 * Math.log10(v / 100.0)) + (v >= MAX ? 600 : 0);
    }

    static synchronized void setLevel(Context c, int v) {
        init(c);
        int prev = level;
        level = Math.max(MIN, Math.min(MAX, v));
        if (level <= MIN) {
            releaseEffects();
            // Wait a moment before dropping the notification: the fader often passes through Normal mid-drag.
            main.removeCallbacks(stopLater);
            main.postDelayed(stopLater, 1500);
            BoostService.refreshSoon(app);
            return;
        }
        main.removeCallbacks(stopLater);
        ensureEffects();
        applyGain();
        applySpeaker();
        // At MAX through the speaker, also take media volume to full. Never with headphones or Bluetooth.
        if (level >= MAX && prev < MAX && !headphones(app)) maxVolume(app);
        if (BoostService.running) BoostService.refreshSoon(app);
        else {
            try {
                app.startForegroundService(new Intent(app, BoostService.class));
            } catch (RuntimeException e) {
                // Android refused to start it (the app was in the background). The boost still works while the app is open.
                Log.w("VolumeBooster", "boost service", e);
            }
        }
    }

    static synchronized void setSpeaker(boolean on) {
        speaker = on;
        switchEngine();
        applySpeaker();
    }

    private static void ensureEffects() {
        if (global == null || (global && mixMax == null && mixLe == null)) {
            if (wantMaximizer()) {
                try {
                    mixMax = new Maximizer(0);
                    global = true;
                } catch (Throwable t) {
                    Log.w("VolumeBooster", "Maximizer refused, using LoudnessEnhancer", t);
                    mixMax = null;
                    dpRefused = true;
                }
            }
            if (mixMax == null) {
                try {
                    mixLe = new LoudnessEnhancer(0);
                    mixLe.setEnabled(true);
                    global = true;
                } catch (Throwable t) {
                    if (mixLe != null) mixLe.release();
                    mixLe = null;
                    global = false;
                }
            }
        }
        if (Boolean.FALSE.equals(global)) for (int id : openSessions) attachSession(id);
    }

    private static void attachSession(int id) {
        if (sessionLe.containsKey(id)) return;
        try {
            LoudnessEnhancer le = new LoudnessEnhancer(id);
            le.setTargetGain(gainMb(level));
            le.setEnabled(true);
            sessionLe.put(id, le);
        } catch (Throwable ignored) {
            // That app's session no longer exists or refuses effects.
        }
    }

    private static void applyGain() {
        if (mixMax != null) {
            try {
                mixMax.apply(level);
            } catch (Throwable t) {
                // Accepted at first, refused now: drop to the 1.0 engine rather than lose the boost.
                Log.w("VolumeBooster", "Maximizer failed, using LoudnessEnhancer", t);
                try { mixMax.release(); } catch (Throwable ignored) {}
                mixMax = null;
                dpRefused = true;
                global = null;
                ensureEffects();
            }
        }
        int mb = gainMb(level);
        if (mixLe != null) {
            try { mixLe.setTargetGain(mb); mixLe.setEnabled(true); } catch (Throwable ignored) {}
        }
        for (LoudnessEnhancer le : sessionLe.values()) {
            try { le.setTargetGain(mb); le.setEnabled(true); } catch (Throwable ignored) {}
        }
    }

    /** Speaker tuning for the 1.0 engine, where the Maximizer isn't available (it has its own): cut bass, lift 1.5–5 kHz. */
    private static void applySpeaker() {
        if (mixMax != null) return;
        boolean want = speaker && speakerOut && level > MIN && Boolean.TRUE.equals(global);
        if (!want) {
            if (mixEq != null) { mixEq.release(); mixEq = null; }
            return;
        }
        try {
            if (mixEq == null) mixEq = new Equalizer(0, 0);
            short[] range = mixEq.getBandLevelRange();
            short bands = mixEq.getNumberOfBands();
            for (short b = 0; b < bands; b++) {
                int hz = mixEq.getCenterFreq(b) / 1000;
                int mb = hz < 150 ? -1200 : (hz >= 1500 && hz <= 5000 ? 400 : 0);
                mixEq.setBandLevel(b, (short) Math.max(range[0], Math.min(range[1], mb)));
            }
            mixEq.setEnabled(true);
        } catch (Throwable t) {
            if (mixEq != null) mixEq.release();
            mixEq = null;
        }
    }

    private static void releaseEffects() {
        releaseMix();
        for (LoudnessEnhancer le : sessionLe.values()) le.release();
        sessionLe.clear();
    }

    private static void releaseMix() {
        if (mixMax != null) { mixMax.release(); mixMax = null; }
        if (mixLe != null) { mixLe.release(); mixLe = null; }
        if (mixEq != null) { mixEq.release(); mixEq = null; }
    }

    static boolean headphones(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                    return true;
                default:
                    if (Build.VERSION.SDK_INT >= 31 && d.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) return true;
            }
        }
        return false;
    }

    static void maxVolume(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        try {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), AudioManager.FLAG_SHOW_UI);
        } catch (SecurityException ignored) {
            // Do Not Disturb policies can refuse volume changes.
        }
    }

    static synchronized String state(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        JSONObject o = new JSONObject();
        try {
            o.put("running", level > MIN);
            o.put("level", level);
            o.put("global", global == null ? JSONObject.NULL : global);
            o.put("control", mixMax != null ? mixMax.hasControl() : mixLe == null || mixLe.hasControl());
            // Which engine boosts: "max" (speaker), "le" (1.0's), or null when off or per-app.
            o.put("engine", mixMax != null ? "max" : mixLe != null ? "le" : JSONObject.NULL);
            o.put("sessions", sessionLe.size());
            o.put("vol", am.getStreamVolume(AudioManager.STREAM_MUSIC));
            o.put("volMax", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            o.put("headphones", headphones(c));
            o.put("speaker", speaker);
        } catch (JSONException ignored) {}
        return o.toString();
    }
}
