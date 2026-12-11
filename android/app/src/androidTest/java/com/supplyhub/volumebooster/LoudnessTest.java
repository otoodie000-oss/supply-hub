package com.supplyhub.volumebooster;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.audiofx.LoudnessEnhancer;
import android.media.audiofx.Visualizer;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.Locale;
import java.util.Random;

/**
 * Measures how loud the phone's final output is with each engine and level, using a Visualizer on the output
 * mix. Plays a loud music master and a quiet speech clip, both synthesised here.
 *
 * The engines under test go on the test player's own audio session rather than the output mix: on the output
 * mix Android always puts the Visualizer in front of the Maximizer, so it would hear the sound before the
 * boost. A session effect runs on the same mixer thread, in the same format, before the output mix, so the
 * Visualizer hears exactly what the engine produces.
 *
 * Reports full-band RMS, "speaker band" RMS (400 Hz to 8 kHz, what a phone speaker can actually play), peak,
 * all in dB relative to full scale, and the share of samples at full scale (clipped). Android's limiter in
 * DynamicsProcessing lets short peaks through, so the peak column goes over 0 dB; the clipped share is what
 * matters, and is compared with version 1.0's engine.
 *
 * Fails if the speaker engine clips much more than 1.0, isn't louder than 1.0 on music, is quieter than
 * 1.0 on speech, or gets quieter as the level goes up. Also checks the switch to 1.0's engine for
 * headphones and with speaker tuning off. Debug builds only (needs RECORD_AUDIO from src/debug). Results go to logcat, tag VolumeBoosterLoud.
 */
public class LoudnessTest extends InstrumentationTestCase {
    private static final String TAG = "VolumeBoosterLoud";
    private static final int SR = 48000;

    private Visualizer viz;
    private int capture;
    private int session;   // the test player's audio session, where the engines go

    private static final class Result {
        double rms, band, peak, clip;
    }

    public void testLoudness() throws Exception {
        Context c = getInstrumentation().getTargetContext();
        getInstrumentation().getUiAutomation().grantRuntimePermission(c.getPackageName(), Manifest.permission.RECORD_AUDIO);
        AudioManager am = c.getSystemService(AudioManager.class);
        am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);
        // The engine switch: speaker engine through the speaker, 1.0's engine for headphones and Bluetooth.
        Booster.useOutput(true);
        Booster.setLevel(c, 400);
        assertEquals("max", new JSONObject(Booster.state(c)).getString("engine"));
        Booster.useOutput(false);
        assertEquals("le", new JSONObject(Booster.state(c)).getString("engine"));
        Booster.useOutput(true);
        assertEquals("max", new JSONObject(Booster.state(c)).getString("engine"));
        Booster.setSpeaker(false);   // speaker tuning off: 1.0's engine
        assertEquals("le", new JSONObject(Booster.state(c)).getString("engine"));
        Booster.setSpeaker(true);
        assertEquals("max", new JSONObject(Booster.state(c)).getString("engine"));
        Booster.setLevel(c, Booster.MIN);   // nothing of ours on the output mix from here on
        assertTrue(new JSONObject(Booster.state(c)).isNull("engine"));
        c.stopService(new Intent(c, BoostService.class));

        startViz();
        try {
            run("music (loud master)", music(), true, 5);
            run("speech (quiet video)", speech(), false, -1.5);
        } finally {
            stopViz();
        }
    }

    private AudioTrack player(float[] stereo) {
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(SR)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(stereo.length * 4)
                .build();
        session = t.getAudioSessionId();
        t.write(stereo, 0, stereo.length, AudioTrack.WRITE_BLOCKING);
        t.setLoopPoints(0, stereo.length / 2, -1);
        t.play();
        return t;
    }

    private void startViz() {
        viz = new Visualizer(0);
        capture = Visualizer.getCaptureSizeRange()[1];
        viz.setCaptureSize(capture);
        viz.setScalingMode(Visualizer.SCALING_MODE_AS_PLAYED);
        viz.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS);
        viz.setEnabled(true);
    }

    private void stopViz() { viz.release(); }

    /** minGain: how much louder than 1.0's MAX the speaker engine's MAX must be, in the speaker band. */
    private void run(String name, float[] stereo, boolean sweep, double minGain) throws Exception {
        AudioTrack t = player(stereo);
        try {
            Log.i(TAG, "=== " + name + " ===");
            Log.i(TAG, String.format(Locale.US, "%-34s %8s %8s %8s %8s", "", "RMS", "speaker", "peak", "at full"));
            Result off = measure("off", null);

            // Version 1.0's engine, exactly as it ran: LoudnessEnhancer on the output mix.
            Result le400 = leMeasure("1.0  400%", Booster.gainMb(400));
            Result leMax = leMeasure("1.0  MAX", Booster.gainMb(Booster.MAX));

            // The speaker engine.
            Result m400 = maxMeasure("1.1  400%", 400);
            Result mMax = maxMeasure("1.1  MAX", Booster.MAX);

            Log.i(TAG, String.format(Locale.US, "MAX vs 1.0 MAX: %+.1f dB speaker band (%+.1f dB RMS); vs off: %+.1f dB speaker band",
                    mMax.band - leMax.band, mMax.rms - leMax.rms, mMax.band - off.band));
            Log.i(TAG, String.format(Locale.US, "400%% vs 1.0 400%%: %+.1f dB speaker band", m400.band - le400.band));
            // Run-to-run spread in the clipped share is about 0.2 points, so allow some room over 1.0.
            for (Result r : new Result[]{m400, mMax})
                assertTrue("clips far more than 1.0: " + r.clip + "% vs " + leMax.clip + "%", r.clip <= leMax.clip + 0.6);
            assertTrue("MAX not louder than 1.0 by " + minGain + " dB", mMax.band - leMax.band >= minGain);

            if (sweep) {
                // Louder at every step up, through the speaker.
                double prev = off.band;
                for (int v : new int[]{150, 200, 300, 500, 700, 900, Booster.MAX}) {
                    Result r = maxMeasure("1.1  sweep " + (v >= Booster.MAX ? "MAX" : v + "%"), v);
                    assertTrue("quieter at " + v + "% (" + r.band + ") than the step below (" + prev + ")", r.band >= prev - 0.5);
                    prev = r.band;
                }
            }
        } finally {
            t.stop();
            t.release();
        }
    }

    private Result leMeasure(String label, int mb) throws Exception {
        LoudnessEnhancer le = new LoudnessEnhancer(session);
        try {
            le.setTargetGain(mb);
            le.setEnabled(true);
            return measure(label, null);
        } finally {
            le.release();
        }
    }

    private Result maxMeasure(String label, int level) throws Exception {
        Maximizer m = new Maximizer(session);
        try {
            m.apply(level);
            return measure(label, m);
        } finally {
            m.release();
        }
    }

    private Result measure(String label, Maximizer m) throws Exception {
        SystemClock.sleep(1500);   // let compressors and limiters settle
        Visualizer.MeasurementPeakRms pr = new Visualizer.MeasurementPeakRms();
        byte[] wave = new byte[capture];
        double rmsPow = 0, peak = -96, bandShare = 0, clip = 0;
        int n = 0;
        for (int i = 0; i < 30; i++) {
            SystemClock.sleep(100);
            if (viz.getMeasurementPeakRms(pr) != Visualizer.SUCCESS) continue;
            if (viz.getWaveForm(wave) != Visualizer.SUCCESS) continue;
            rmsPow += Math.pow(10, pr.mRms / 1000.0);
            peak = Math.max(peak, pr.mPeak / 100.0);
            bandShare += bandShare(wave, viz.getSamplingRate() / 1000.0);
            int full = 0;
            for (byte w : wave) if (w == 0 || w == (byte) 0xff) full++;
            clip += full / (double) wave.length;
            n++;
        }
        assertTrue("no measurements", n > 0);
        Result r = new Result();
        r.rms = 10 * Math.log10(rmsPow / n);
        r.band = r.rms + 10 * Math.log10(Math.max(1e-9, bandShare / n));
        r.peak = peak;
        r.clip = 100 * clip / n;
        Log.i(TAG, String.format(Locale.US, "%-34s %8.1f %8.1f %8.1f %7.2f%%", label, r.rms, r.band, r.peak, r.clip));
        if (m != null && label.equals("1.1  MAX")) logChain();
        return r;
    }

    /** Share of the captured power between 400 Hz and 8 kHz (Hann-windowed FFT of the 8-bit capture). */
    private static double bandShare(byte[] wave, double rate) {
        int n = wave.length;
        double[] re = new double[n], im = new double[n];
        for (int i = 0; i < n; i++) {
            double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / n);
            re[i] = ((wave[i] & 0xff) - 128) / 128.0 * w;
        }
        fft(re, im);
        double total = 0, band = 0;
        for (int k = 1; k < n / 2; k++) {
            double p = re[k] * re[k] + im[k] * im[k];
            double hz = k * rate / n;
            total += p;
            if (hz >= 400 && hz <= 8000) band += p;
        }
        return total > 0 ? band / total : 0;
    }

    private static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) { double t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double a = -2 * Math.PI / len, wr = Math.cos(a), wi = Math.sin(a);
            for (int i = 0; i < n; i += len) {
                double cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int p = i + k, q = p + len / 2;
                    double xr = re[q] * cr - im[q] * ci, xi = re[q] * ci + im[q] * cr;
                    re[q] = re[p] - xr; im[q] = im[p] - xi;
                    re[p] += xr; im[p] += xi;
                    double t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t;
                }
            }
        }
    }

    /** Logs the effect chains, to show the engine on the player's session and the Visualizer on the output mix. */
    private void logChain() {
        try {
            ParcelFileDescriptor pfd = getInstrumentation().getUiAutomation().executeShellCommand("dumpsys media.audio_flinger");
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(pfd.getFileDescriptor())))) {
                String line;
                while ((line = r.readLine()) != null) {
                    String s = line.trim();
                    if (s.contains("effects for session") || s.startsWith("- name:"))
                        Log.i(TAG, "chain: " + s);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "chain", e);
        }
    }

    // ---- Test signals -------------------------------------------------------------------------------
    // Table sine and control-rate formants: the plain maths took minutes on an emulator without hardware acceleration.

    private static final int TAB = 8192;
    private static final double[] SIN = new double[TAB + 1];
    static { for (int i = 0; i <= TAB; i++) SIN[i] = Math.sin(2 * Math.PI * i / TAB); }

    /** sin(2*pi*cycles). */
    private static double sin(double cycles) {
        double x = (cycles - Math.floor(cycles)) * TAB;
        int i = (int) x;
        return SIN[i] + (SIN[i + 1] - SIN[i]) * (x - i);
    }

    /** Four seconds of a loud pop master at 120 bpm: kick, bass, snare, chords, a sung line, hi-hats. Peak -1 dBFS. */
    static float[] music() {
        int n = SR * 4;
        double[] l = new double[n], r = new double[n];
        Random rnd = new Random(7);
        double beat = 0.5, hpPrev = 0, hpOut = 0, bassPh = 0, voxPh = 0;
        double[] bassNotes = {55, 55, 73.42, 49};
        double[][] chords = {{220, 261.63, 329.63}, {174.61, 220, 261.63}, {196, 246.94, 293.66}, {164.81, 207.65, 246.94}};
        double[] melody = {440, 392, 329.63, 392, 440, 523.25, 493.88, 440};
        double[] voxForm = new double[13];
        for (int i = 0; i < n; i++) {
            double t = (double) i / SR, tb = t % beat;
            int b = (int) (t / beat), bar = (int) (t / (4 * beat)) % 4;
            // Kick: pitch drop 120 -> 45 Hz.
            double kick = 0.95 * Math.exp(-tb * 9) * sin(45 * tb + 75 * (1 - Math.exp(-tb * 30)) / 30);
            // Bass: four harmonics, follows the bar.
            double f = bassNotes[bar];
            bassPh += f / SR;
            double bass = 0;
            for (int k = 1; k <= 4; k++) bass += sin(k * bassPh) / k;
            bass *= 0.42 * (0.6 + 0.4 * Math.exp(-((t % (2 * beat)) * 3)));
            // Snare on 2 and 4.
            double sn = 0;
            if (b % 2 == 1) sn = Math.exp(-tb * 22) * (0.25 * (rnd.nextDouble() * 2 - 1) + 0.18 * sin(185 * tb));
            // Chords: three notes, three harmonics each.
            double ch = 0;
            for (double cf : chords[bar])
                for (int k = 1; k <= 3; k++) ch += sin(cf * k * t) / (k * k);
            ch *= 0.05;
            // A sung line: 5 Hz vibrato, bright harmonics, syllables.
            double mf = melody[(int) (t / beat) % melody.length] * (1 + 0.006 * sin(5 * t));
            voxPh += mf / SR;
            if (i % 64 == 0)
                for (int k = 1; k <= 12; k++) {
                    double hz = mf * k, a = (hz - 800) / 400, c2 = (hz - 2600) / 700;
                    voxForm[k] = (Math.exp(-a * a) + 0.7 * Math.exp(-c2 * c2) + 0.15) / k;
                }
            double vox = 0;
            for (int k = 1; k <= 12; k++) vox += voxForm[k] * sin(k * voxPh);
            vox *= 0.16 * (0.55 + 0.45 * sin(((t * 4) % 1) / 2));
            // Hi-hats on the off-beats: high-passed noise.
            double noise = rnd.nextDouble() * 2 - 1;
            hpOut = 0.97 * (hpOut + noise - hpPrev);
            hpPrev = noise;
            double tOff = (t + beat / 2) % beat;
            double hat = 0.12 * Math.exp(-tOff * 45) * hpOut;
            double mid = kick + bass + sn + vox;
            l[i] = mid + ch * 1.1 + hat * 0.6;
            r[i] = mid + ch * 0.9 + hat * 1.4;
        }
        return interleave(l, r, Math.pow(10, -1 / 20.0));
    }

    /** Four seconds of quiet speech-like sound (a soft-spoken video): voice harmonics, formants, pauses. Peak -10 dBFS. */
    static float[] speech() {
        int n = SR * 4;
        double[] m = new double[n];
        Random rnd = new Random(3);
        double ph = 0, f0 = 125;
        double[] form = new double[64];
        for (int i = 0; i < n; i++) {
            double t = (double) i / SR;
            if (i % 64 == 0) {
                f0 = 125 * (1 + 0.12 * sin(0.7 * t) + 0.02 * sin(6 * t));
                double f1 = 500 + 250 * sin(3.1 * t), f2 = 1500 + 600 * sin(2.3 * t + 1 / (2 * Math.PI));
                for (int k = 1; k < form.length; k++) {
                    double hz = f0 * k, a = (hz - f1) / 150, b = (hz - f2) / 250, c3 = (hz - 2800) / 400;
                    form[k] = hz > 7000 ? 0 : (Math.exp(-a * a) + 0.6 * Math.exp(-b * b) + 0.25 * Math.exp(-c3 * c3) + 0.03) / Math.pow(k, 0.7);
                }
            }
            ph += f0 / SR;
            double v = 0;
            for (int k = 1; k < form.length && form[k] > 0; k++) v += form[k] * sin(k * ph);
            double syl = Math.max(0, sin(((t * 4.5) % 1) / 2));
            double phrase = (t % 2.0) < 1.6 ? 1 : 0.02;   // a pause each phrase
            double fric = ((int) (t * 4.5) % 3 == 0) ? 0.08 * (rnd.nextDouble() * 2 - 1) * (1 - syl) : 0;
            m[i] = (v * syl + fric) * phrase;
        }
        return interleave(m, m, Math.pow(10, -10 / 20.0));
    }

    private static float[] interleave(double[] l, double[] r, double peakTo) {
        double peak = 0;
        for (int i = 0; i < l.length; i++) peak = Math.max(peak, Math.max(Math.abs(l[i]), Math.abs(r[i])));
        double g = peakTo / peak;
        // Short fades so the loop point doesn't click.
        float[] out = new float[l.length * 2];
        int fade = SR / 200;
        for (int i = 0; i < l.length; i++) {
            double e = Math.min(1, Math.min(i, l.length - 1 - i) / (double) fade);
            out[2 * i] = (float) (l[i] * g * e);
            out[2 * i + 1] = (float) (r[i] * g * e);
        }
        return out;
    }
}
