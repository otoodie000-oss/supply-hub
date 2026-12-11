package com.supplyhub.volumebooster;

import android.app.Instrumentation;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.service.notification.StatusBarNotification;
import android.test.InstrumentationTestCase;
import android.util.Log;
import android.view.View;
import android.webkit.WebView;

import org.json.JSONObject;

/**
 * Runs on a phone or emulator: opens the app, then drives the same bridge calls the fader makes,
 * checking nothing crashes and the boost, notification, volume and stop all behave.
 * Run: ./gradlew connectedDebugAndroidTest (or am instrument -w).
 */
public class DeviceTest extends InstrumentationTestCase {
    private static final String TAG = "VolumeBoosterTest";

    private static WebView findWeb(View v) {
        if (v instanceof WebView) return (WebView) v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { WebView w = findWeb(g.getChildAt(i)); if (w != null) return w; }
        }
        return null;
    }

    private static String title(Context c) {
        for (StatusBarNotification n : c.getSystemService(NotificationManager.class).getActiveNotifications())
            if (n.getId() == 1) return n.getNotification().extras.getString("android.title");
        return null;
    }

    public void testOpenBoostMaxAndStop() throws Exception {
        Instrumentation ins = getInstrumentation();
        Context target = ins.getTargetContext();
        CrashLog.clear(target);
        if (android.os.Build.VERSION.SDK_INT >= 33)   // so the boost notification can show
            ins.getUiAutomation().grantRuntimePermission(target.getPackageName(), android.Manifest.permission.POST_NOTIFICATIONS);
        Intent i = new Intent(target, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        MainActivity a = (MainActivity) ins.startActivitySync(i);
        ins.waitForIdleSync();
        assertFalse("activity finished on launch", a.isFinishing());
        final WebView[] web = new WebView[1];
        ins.runOnMainSync(() -> web[0] = findWeb(a.getWindow().getDecorView()));
        assertNotNull("the fader page is on screen", web[0]);
        Log.i(TAG, "opened, root padding top=" + ((View) web[0].getParent()).getPaddingTop());

        MainActivity.Bridge b = a.new Bridge();
        AudioManager am = target.getSystemService(AudioManager.class);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0);

        JSONObject s = new JSONObject(b.state());
        Log.i(TAG, "state at open " + s);
        assertFalse(s.getBoolean("running"));

        s = new JSONObject(b.setBoost(100));
        b.setSpeaker(false);
        for (String k : new String[]{"tap", "tick", "bump", "max", "nonsense"}) b.haptic(k);

        s = new JSONObject(b.setBoost(400));
        Log.i(TAG, "state at 400 " + s);
        assertTrue(s.getBoolean("running"));
        assertEquals(400, s.getInt("level"));
        b.settled();
        b.setSpeaker(true);
        Thread.sleep(3000);
        assertTrue("boost service running", BoostService.running);
        Log.i(TAG, "notification at 400: " + title(target));

        s = new JSONObject(b.setBoost(1000));
        Thread.sleep(4000);
        Log.i(TAG, "state at MAX " + s + " notification: " + title(target));
        assertEquals("Boosting at MAX", title(target));
        assertEquals("MAX raises media volume to full on the speaker", am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                am.getStreamVolume(AudioManager.STREAM_MUSIC));
        b.maxVolume();

        // Notification Stop button.
        target.startService(new Intent(target, BoostService.class).setAction(BoostService.ACTION_STOP));
        Thread.sleep(4000);
        s = new JSONObject(b.state());
        Log.i(TAG, "state after Stop " + s + " service running=" + BoostService.running);
        assertFalse(s.getBoolean("running"));
        assertFalse("service stopped", BoostService.running);

        // Boost again, back to Normal: the service goes away by itself.
        b.setBoost(250);
        Thread.sleep(2000);
        assertTrue(BoostService.running);
        b.setBoost(100);
        Thread.sleep(4000);
        assertFalse("service stops after returning to Normal", BoostService.running);

        // Leave and come back: listeners unregister and register cleanly.
        ins.runOnMainSync(() -> { ins.callActivityOnPause(a); ins.callActivityOnResume(a); });
        ins.waitForIdleSync();
        assertNull("no crash was recorded", CrashLog.read(target));
        Log.i(TAG, "PASS");
        a.finish();
    }
}
