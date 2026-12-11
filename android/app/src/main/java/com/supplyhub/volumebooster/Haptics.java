package com.supplyhub.volumebooster;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

/** Crisp system haptics: predefined tick/click effects where the phone has them, short pulses otherwise. */
final class Haptics {
    private Haptics() {}

    static void play(Context c, String kind) {
        Vibrator v = Build.VERSION.SDK_INT >= 31
                ? c.getSystemService(VibratorManager.class).getDefaultVibrator()
                : c.getSystemService(Vibrator.class);
        if (v == null || !v.hasVibrator()) return;
        VibrationEffect e;
        switch (kind) {
            case "tick":
                e = Build.VERSION.SDK_INT >= 29 ? VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                        : VibrationEffect.createOneShot(6, 90);
                break;
            case "bump":
                e = Build.VERSION.SDK_INT >= 29 ? VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                        : VibrationEffect.createOneShot(20, 255);
                break;
            case "max":
                e = maxEffect(v);
                break;
            default:
                e = Build.VERSION.SDK_INT >= 29 ? VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                        : VibrationEffect.createOneShot(12, 180);
        }
        v.vibrate(e);
    }

    /** A heavy double thump when the fader hits MAX. */
    private static VibrationEffect maxEffect(Vibrator v) {
        if (Build.VERSION.SDK_INT >= 31 && v.areAllPrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_THUD, VibrationEffect.Composition.PRIMITIVE_CLICK)) {
            return VibrationEffect.startComposition()
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 1f)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1f, 70)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 1f, 70)
                    .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 1f, 70)
                    .compose();
        }
        return VibrationEffect.createWaveform(new long[]{0, 30, 50, 30, 50, 90}, new int[]{0, 255, 0, 255, 0, 255}, -1);
    }
}
