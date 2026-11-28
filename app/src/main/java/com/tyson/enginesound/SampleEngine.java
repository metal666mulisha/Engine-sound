package com.tyson.enginesound;

import java.util.Random;

/**
 * Plays real engine recordings, granular style: short overlapping grains are taken
 * from the part of the recording whose rpm matches the target and fine-tuned in pitch.
 * An on-throttle bank and an optional off-throttle bank are crossfaded by load.
 */
public final class SampleEngine implements EngineVoice {
    private final double sr;
    private final GrainPlayer on, off;
    private final Biquad lowpass = new Biquad();
    private final Biquad popFilter = new Biquad();
    private final Random rnd = new Random();
    private double rpm = 800, load, targetRpm = 800, targetLoad;
    private double volume = 0.8, popEnv, dcX, dcY;
    private int ctrl;

    public SampleEngine(double sampleRate, SampleBank onBank, SampleBank offBank) {
        sr = sampleRate;
        on = new GrainPlayer(onBank);
        off = offBank != null ? new GrainPlayer(offBank) : null;
        popFilter.bandpass(sr, 1500, 0.9);
        lowpass.lowpass(sr, 8000, 0.7);
    }

    @Override public void setTarget(double r, double l) { targetRpm = r; targetLoad = Math.max(-1, Math.min(1, l)); }
    @Override public void setVolume(double v) { volume = Math.max(0, Math.min(1, v)); }

    @Override
    public void render(float[] out, int n) {
        final double rc = 1 - Math.exp(-1 / (0.012 * sr));
        final double lc = 1 - Math.exp(-1 / (0.06 * sr));
        final double popDecay = Math.exp(-1 / (0.004 * sr));
        for (int i = 0; i < n; i++) {
            if ((ctrl++ & 63) == 0) control();
            rpm += (targetRpm - rpm) * rc;
            load += (targetLoad - load) * lc;
            double pos = Math.max(0, load), over = Math.max(0, -load);

            double y;
            if (off != null) {
                double wOff = smooth(Math.min(1, over * 1.6));
                double a = wOff < 0.999 ? on.next(rpm) * (1 - wOff) : 0;
                double b = wOff > 0.001 ? off.next(rpm) * wOff : 0;
                if (wOff >= 0.999) on.idle(); if (wOff <= 0.001) off.idle();
                y = a + b * 0.9;
            } else {
                y = on.next(rpm);
            }
            y *= 0.55 + 0.45 * pos + (off == null ? -0.2 * over : 0);
            y = lowpass.process(y);

            if (popEnv > 0.001) { y += popFilter.process((rnd.nextDouble() * 2 - 1) * popEnv * 1.2); popEnv *= popDecay; }

            double dc = y - dcX + 0.995 * dcY; dcX = y; dcY = dc;
            y = dc * 1.3 * volume;
            if (y > 0.9 || y < -0.9) y = Math.tanh(y);
            out[i] = (float) y;
        }
    }

    private void control() {
        double pos = Math.max(0, load), over = Math.max(0, -load);
        double cutoff = off != null ? 4500 + 9000 * pos : 2200 + 11000 * pos;
        if (off == null && over > 0) cutoff = 1800;
        lowpass.lowpass(sr, cutoff, 0.7);
        // overrun crackle
        if (over > 0.2 && rpm > 2300 && rnd.nextDouble() < 0.012 * over) popEnv = 0.5 + 0.5 * rnd.nextDouble();
    }

    private static double smooth(double x) { return x * x * (3 - 2 * x); }

    /** Overlapping Hann-windowed grains from one bank. */
    private final class GrainPlayer {
        private final SampleBank bank;
        private final int len, hop;
        private final float[] win;
        private final double[] gPos = new double[8], gRate = new double[8];
        private final int[] gAge = new int[8];
        private final boolean[] gOn = new boolean[8];
        private final double[] pick = new double[2];
        private int countdown;

        GrainPlayer(SampleBank b) {
            bank = b;
            len = (int) (0.085 * sr);
            hop = len / 3;
            win = new float[len];
            for (int i = 0; i < len; i++) win[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (len - 1)));
        }

        void idle() { countdown = 0; for (int g = 0; g < 8; g++) gOn[g] = false; }

        double next(double targetRpm) {
            if (--countdown <= 0) { spawn(targetRpm); countdown = hop; }
            double sum = 0;
            float[] d = bank.data;
            for (int g = 0; g < 8; g++) {
                if (!gOn[g]) continue;
                double p = gPos[g];
                int ip = (int) p;
                if (ip < 0 || ip + 1 >= d.length) { gOn[g] = false; continue; }
                double fr = p - ip;
                sum += (d[ip] * (1 - fr) + d[ip + 1] * fr) * win[gAge[g]];
                gPos[g] += gRate[g];
                if (++gAge[g] >= len) gOn[g] = false;
            }
            return sum / 1.5;
        }

        private void spawn(double targetRpm) {
            bank.pick(targetRpm, pick);
            double rate = targetRpm / Math.max(200, pick[1]);
            rate = Math.max(0.55, Math.min(1.75, rate)) * bank.sampleRate / sr;
            double center = bank.frameToSample(pick[0]) + (rnd.nextDouble() - 0.5) * 0.02 * bank.sampleRate;
            double start = center - rate * len / 2;
            for (int g = 0; g < 8; g++) {
                if (!gOn[g]) {
                    gOn[g] = true; gAge[g] = 0; gPos[g] = Math.max(0, start); gRate[g] = rate;
                    return;
                }
            }
        }
    }
}
