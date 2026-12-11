package com.supplyhub.volumebooster;

import android.annotation.TargetApi;
import android.media.audiofx.DynamicsProcessing;

/**
 * The speaker engine (Android 9+, phone speaker, speaker tuning on): Android's DynamicsProcessing set up like
 * a broadcast loudness processor. In order: input gain, speaker tuning EQ, a three-band compressor, a limiter.
 *
 * Why it is louder on a phone speaker: deep bass takes up most of a song's peak level but a phone speaker
 * can't play it, so cutting it leaves that room for sound you can hear; and squeezing bass, mids and treble
 * separately lets the average level sit closer to the ceiling.
 *
 * Every number here was measured on a device (LoudnessTest). Android's limiter in this effect is soft (it
 * lets short peaks through), so the drive stops at +20 dB: past that, music got under 1 dB louder while
 * clipping went up several times. At MAX, on a loud music master, the speaker band is about 8 dB louder than
 * version 1.0's MAX with a similar share of clipped samples. Without the bass cut it clipped about ten times
 * as often, so with speaker tuning off the app uses 1.0's engine instead.
 */
@TargetApi(28)
final class Maximizer {
    // Pre-EQ bands, by upper edge (Hz), and the speaker tuning curve (dB).
    static final float[] EQ_EDGES = {60, 120, 250, 500, 1200, 3000, 6000, 20000};
    static final float[] SPEAKER_EQ = {-24, -18, -9, -2, 0, 1.5f, 2, 0.5f};
    // Compressor bands: bass, mids, treble (upper edges, Hz). Fast attacks catch more of each hit.
    static final float[] MBC_EDGES = {300, 3000, 20000};
    private static final float[] ATTACK_MS = {2, 1, 0.5f}, RELEASE_MS = {200, 120, 80};

    /** Input gain at MAX. */
    static final float MAX_DB = 20;

    private final DynamicsProcessing dp;
    private float lastIn = Float.NaN, lastEq = Float.NaN, lastAmount = Float.NaN;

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
        // Linked across channels so stereo stays centred.
        dp.setLimiterAllChannelsTo(new DynamicsProcessing.Limiter(true, true, 0, 1f, 50f, 20f, -3f, 0f));
    }

    /** Input gain for a fader level: 100% = 0 dB, 1000% (MAX) = +20 dB, as the readout shows. */
    static float boostDb(int level) {
        if (level <= Booster.MIN) return 0;
        return Math.min(MAX_DB, (float) (20 * Math.log10(level / 100.0)));
    }

    /** Sets every stage for this level. Skips work when nothing audible changed (the fader sends ~30 updates a second). */
    void apply(int level) {
        float in = boostDb(level);
        // How hard the compressor works: 0 at Normal, 1 at MAX.
        float amount = in / MAX_DB;
        // Speaker tuning fades in over the first +6 dB so the sound doesn't jump just above Normal.
        float eq = Math.min(1f, in / 6f);

        if (Float.isNaN(lastEq) || Math.abs(eq - lastEq) > 0.02f || (eq == 0) != (lastEq == 0)) {
            DynamicsProcessing.Eq pre = new DynamicsProcessing.Eq(true, eq > 0, EQ_EDGES.length);
            for (int b = 0; b < EQ_EDGES.length; b++)
                pre.setBand(b, new DynamicsProcessing.EqBand(true, EQ_EDGES[b], SPEAKER_EQ[b] * eq));
            dp.setPreEqAllChannelsTo(pre);
            lastEq = eq;
        }
        if (Float.isNaN(lastAmount) || Math.abs(amount - lastAmount) > 0.01f || (amount == 0) != (lastAmount == 0)) {
            float ratio = 1 + 2.5f * amount;        // up to 3.5:1
            float threshold = -4 - 10f * amount;    // down to -14 dB
            float makeup = 2f * amount;             // up to +2 dB
            DynamicsProcessing.Mbc mbc = new DynamicsProcessing.Mbc(true, amount > 0, MBC_EDGES.length);
            for (int b = 0; b < MBC_EDGES.length; b++)
                mbc.setBand(b, new DynamicsProcessing.MbcBand(true, MBC_EDGES[b], ATTACK_MS[b], RELEASE_MS[b],
                        ratio, threshold, 6f, -90f, 1f, 0f, makeup));
            dp.setMbcAllChannelsTo(mbc);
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
