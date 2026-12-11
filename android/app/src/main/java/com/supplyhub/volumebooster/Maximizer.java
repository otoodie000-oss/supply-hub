package com.supplyhub.volumebooster;

import android.annotation.TargetApi;
import android.media.audiofx.DynamicsProcessing;

/**
 * The strong engine (Android 9+): Android's DynamicsProcessing effect set up like a broadcast loudness
 * processor. In order: speaker tuning EQ, input gain, a three-band compressor, then a limiter that keeps
 * peaks just under full scale.
 *
 * Why it is louder than a plain limiter on a phone speaker: deep bass takes up most of a song's peak level
 * but a phone speaker can't play it, so cutting it leaves that room for sound you can hear; and squeezing
 * bass, mids and treble separately lets the average level sit much closer to the ceiling.
 */
@TargetApi(28)
final class Maximizer {
    // Pre-EQ bands, by upper edge (Hz), and the speaker tuning curve (dB).
    static final float[] EQ_EDGES = {60, 120, 250, 500, 1200, 3000, 6000, 20000};
    static final float[] SPEAKER_EQ = {-24, -18, -9, -2, 0, 3, 4, 1};
    // Compressor bands: bass, mids, treble (upper edges, Hz).
    static final float[] MBC_EDGES = {300, 3000, 20000};
    private static final float[] ATTACK_MS = {10, 4, 2}, RELEASE_MS = {200, 120, 80};

    /** Extra drive at MAX through the speaker, beyond 1000% (+20 dB). */
    static final float SPEAKER_MAX_DB = 34;
    /** With headphones or Bluetooth, MAX stays at 1.0's strength. */
    static final float HEADPHONE_MAX_DB = 26;

    private final DynamicsProcessing dp;
    private float lastIn = Float.NaN, lastAmount = Float.NaN, lastEq = Float.NaN;

    Maximizer(int session) {
        DynamicsProcessing.Config cfg = new DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                true, EQ_EDGES.length,      // pre-EQ
                true, MBC_EDGES.length,     // multiband compressor
                false, 0,                   // post-EQ
                true)                       // limiter
                .setPreferredFrameDuration(10)
                .build();
        dp = new DynamicsProcessing(0, session, cfg);
    }

    /** Gain into the processor for a fader level: 100% = 0 dB, 1000% = +20 dB, then MAX. */
    static float boostDb(int level, boolean speakerOut) {
        if (level <= Booster.MIN) return 0;
        if (level >= Booster.MAX) return speakerOut ? SPEAKER_MAX_DB : HEADPHONE_MAX_DB;
        return (float) (20 * Math.log10(level / 100.0));
    }

    /** Sets every stage for this level. Skips work when nothing audible changed (the fader sends ~30 updates a second). */
    void apply(int level, boolean speakerOut, boolean tuning) {
        float in = boostDb(level, speakerOut);
        // How hard the compressor works: 0 at Normal, 1 at 1000%, past 1 at MAX through the speaker.
        float amount = level >= Booster.MAX ? (speakerOut ? 1.4f : 1f) : Math.min(1f, in / 20f);
        if (!speakerOut) amount = Math.min(amount, 1f) * 0.5f;
        // Speaker tuning fades in over the first +6 dB so the sound doesn't jump just above Normal.
        float eq = speakerOut && tuning ? Math.min(1f, in / 6f) : 0f;

        if (Math.abs(eq - lastEq) > 0.02f || Float.isNaN(lastEq)) {
            DynamicsProcessing.Eq pre = new DynamicsProcessing.Eq(true, eq > 0, EQ_EDGES.length);
            for (int b = 0; b < EQ_EDGES.length; b++)
                pre.setBand(b, new DynamicsProcessing.EqBand(true, EQ_EDGES[b], SPEAKER_EQ[b] * eq));
            dp.setPreEqAllChannelsTo(pre);
            lastEq = eq;
        }
        if (Math.abs(amount - lastAmount) > 0.01f || Float.isNaN(lastAmount)) {
            DynamicsProcessing.Mbc mbc = new DynamicsProcessing.Mbc(true, amount > 0, MBC_EDGES.length);
            for (int b = 0; b < MBC_EDGES.length; b++) {
                float ratio = 1 + 2.2f * amount;               // up to 4:1 at MAX
                float threshold = -4 - 12f * amount;           // down to about -21 dB at MAX
                float makeup = 4f * amount;                    // up to about +6 dB at MAX
                mbc.setBand(b, new DynamicsProcessing.MbcBand(true, MBC_EDGES[b], ATTACK_MS[b], RELEASE_MS[b],
                        ratio, threshold, 6f, -90f, 1f, 0f, makeup));
            }
            dp.setMbcAllChannelsTo(mbc);
            // Brick-wall-style limiter just under full scale; linked so stereo stays centred.
            dp.setLimiterAllChannelsTo(new DynamicsProcessing.Limiter(true, true, 0, 1f, 50f, 20f, -0.5f, 0f));
            lastAmount = amount;
        }
        if (in != lastIn) {
            dp.setInputGainAllChannelsTo(in);
            lastIn = in;
        }
        if (!dp.getEnabled()) dp.setEnabled(true);
    }

    boolean hasControl() { return dp.hasControl(); }

    void release() { dp.release(); }
}
