package com.supplyhub.volumebooster;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

/** Keeps the app alive while boosting, so the effect keeps working when you switch to another app. */
public class BoostService extends Service {
    static final String ACTION_STOP = "com.supplyhub.volumebooster.STOP";
    static volatile boolean running;

    private static final String CHANNEL = "boost";
    private static final int ID = 1;
    private static final Handler main = new Handler(Looper.getMainLooper());
    @SuppressLint("StaticFieldLeak") // application context only
    private static Context appCtx;
    private static final Runnable refresh = () -> {
        if (!running || appCtx == null) return;
        try {
            appCtx.getSystemService(NotificationManager.class).notify(ID, build(appCtx));
        } catch (RuntimeException e) {
            Log.w("VolumeBooster", "notification", e);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Boost", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Shows while the volume boost is on");
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Booster.setLevel(this, Booster.MIN);
            MainActivity.syncLive();
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            Notification n = build(this);
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(ID, n);
        } catch (RuntimeException e) {
            // Android refused the notification: keep boosting while the app is open, just without it.
            Log.w("VolumeBooster", "startForeground", e);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (Booster.level() <= Booster.MIN) stopSelf();   // turned off while starting
        return START_NOT_STICKY;
    }

    static void refreshSoon(Context c) {
        appCtx = c.getApplicationContext();
        main.removeCallbacks(refresh);
        main.postDelayed(refresh, 250);
    }

    private static Notification build(Context c) {
        int lv = Booster.level();
        String title = lv >= Booster.MAX ? "Boosting at MAX" : lv <= Booster.MIN ? "Boost off" : "Boosting " + lv + "%";
        PendingIntent open = PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(c, 1, new Intent(c, BoostService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_boost)
                .setContentTitle(title)
                .setContentText("Every app is louder. Tap to adjust.")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_stat_boost), "Stop", stop).build());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    @Override
    public void onDestroy() {
        running = false;
        main.removeCallbacks(refresh);
        super.onDestroy();
        // The fader went back up while this service was shutting down: bring it straight back.
        if (Booster.level() > Booster.MIN) {
            try { startForegroundService(new Intent(this, BoostService.class)); } catch (RuntimeException ignored) {}
        }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
