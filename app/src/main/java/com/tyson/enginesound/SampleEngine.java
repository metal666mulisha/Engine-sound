package com.tyson.enginesound;

import java.util.Random;

/**
 * Plays real engine recordings using 2-voice cross-correlation phase-locked WSOLA
 * (50% Hann overlap) with live per-sample pitch tracking and cubic Hermite resampling.
 * Eliminates granular phase-cancellation artefacts and pitch lag while adding
 * load-responsive exhaust body EQ, warm harmonic saturation, and dual-band overrun/shift pops.
 */
public final class SampleEngine implements EngineVoice {
    private final double sr;
    private final WsolaPlayer on, off;
    private final Biquad lowpass = new Biquad();
    private final Biquad bodyShelf = new Biquad();
    private final Biquad growlPeak = new Biquad();
    private final Biquad popLow = new Biquad();
    private final Biquad popHigh = new Biquad();
    private final Random rnd = new Random();
    private double rpm = 800, load, targetRpm = 800, targetLoad;
    private double volume = 0.8, popLowEnv, popHighEnv, dcX, dcY;
    private int popBurstCount, popBurstWait;
    private int ctrl;

    public SampleEngine(double sampleRate, SampleBank onBank, SampleBank offBank) {
        sr = sampleRate;
        on = new WsolaPlayer(onBank);
        off = offBank != null ? new WsolaPlayer(offBank) : null;
        popLow.bandpass(sr, 175, 1.1);
        popHigh.bandpass(sr, 1400, 1.0);
        lowpass.lowpass(sr, 8000, 0.7);
        bodyShelf.lowShelf(sr, 95, 2.0);
        growlPeak.peaking(sr, 300, 1.1, 1.0);
    }

    @Override
    public void setTarget(double r, double l) {
        targetRpm = r;
        targetLoad = Math.max(-1, Math.min(1, l));
    }

    @Override
    public void setVolume(double v) {
        volume = Math.max(0, Math.min(1, v));
    }

    @Override
    public void triggerPop(double strength) {
        double s = Math.max(0.3, Math.min(1.2, strength));
        popLowEnv = Math.max(popLowEnv, 0.85 * s);
        popHighEnv = Math.max(popHighEnv, 0.95 * s);
        popBurstCount = Math.max(popBurstCount, 1 + rnd.nextInt(2));
        popBurstWait = (int) (sr * (0.035 + 0.03 * rnd.nextDouble()));
    }

    @Override
    public void render(float[] out, int n) {
        // Fast internal tracking (5 ms RPM, 18 ms load) for razor-sharp response
        final double rc = 1 - Math.exp(-1 / (0.005 * sr));
        final double lc = 1 - Math.exp(-1 / (0.018 * sr));
        final double popLowDecay = Math.exp(-1 / (0.014 * sr));
        final double popHighDecay = Math.exp(-1 / (0.0045 * sr));

        for (int i = 0; i < n; i++) {
            if ((ctrl++ & 63) == 0) control();
            rpm += (targetRpm - rpm) * rc;
            load += (targetLoad - load) * lc;
            double pos = Math.max(0, load), over = Math.max(0, -load);

            double y;
            if (off != null) {
                double wOff = smooth(Math.min(1, over * 1.5));
                double a = wOff < 0.999 ? on.next(rpm) * (1 - wOff) : 0;
                double b = wOff > 0.001 ? off.next(rpm) * wOff : 0;
                if (wOff >= 0.999) on.idle();
                if (wOff <= 0.001) off.idle();
                y = a + b * 0.92;
            } else {
                y = on.next(rpm);
            }

            // Load dynamics + exhaust EQ sculpture
            y *= 0.52 + 0.50 * pos + (off == null ? -0.18 * over : 0);
            y = bodyShelf.process(y);
            y = growlPeak.process(y);
            y = lowpass.process(y);

            // Subtle asymmetric exhaust saturation under heavy load for throatier bark
            if (pos > 0.15) {
                double drive = 1.0 + 0.9 * pos;
                y = Math.tanh(y * drive + 0.08 * pos * y * y) / Math.tanh(drive);
            }

            // Burst-scheduled overrun & upshift pops (deep thump + crisp crack)
            if (popBurstCount > 0 && --popBurstWait <= 0) {
                popLowEnv = Math.max(popLowEnv, 0.55 + 0.45 * rnd.nextDouble());
                popHighEnv = Math.max(popHighEnv, 0.50 + 0.55 * rnd.nextDouble());
                popBurstCount--;
                popBurstWait = (int) (sr * (0.035 + 0.055 * rnd.nextDouble()));
            }
            if (popLowEnv > 0.001 || popHighEnv > 0.001) {
                double nz = rnd.nextDouble() * 2 - 1;
                if (popLowEnv > 0.001) {
                    y += popLow.process(nz * popLowEnv * 2.2);
                    popLowEnv *= popLowDecay;
                }
                if (popHighEnv > 0.001) {
                    y += popHigh.process(nz * popHighEnv * 1.6);
                    popHighEnv *= popHighDecay;
                }
            }

            double dc = y - dcX + 0.995 * dcY;
            dcX = y;
            dcY = dc;
            y = dc * 1.25 * volume;
            if (y > 0.92 || y < -0.92) y = Math.tanh(y);
            out[i] = (float) y;
        }
    }

    private void control() {
        double pos = Math.max(0, load), over = Math.max(0, -load);
        double rpmFrac = Math.max(0, Math.min(1, (rpm - 800) / 5500.0));
        double cutoff = off != null ? 5000 + 10000 * pos : 2400 + 12500 * pos;
        if (off == null && over > 0) cutoff = 1750 + 600 * rpmFrac;
        lowpass.lowpass(sr, cutoff, 0.72);
        bodyShelf.lowShelf(sr, 95, 0.5 + 4.5 * pos);
        growlPeak.peaking(sr, 260 + 160 * rpmFrac, 1.1, -0.5 + 3.2 * pos);

        // Overrun crackle clusters when lifting off above 2200 RPM
        if (over > 0.2 && rpm > 2200 && popBurstCount == 0 && rnd.nextDouble() < 0.015 * over) {
            popBurstCount = 1 + rnd.nextInt(3);
            popBurstWait = 1;
        }
    }

    private static double smooth(double x) { return x * x * (3 - 2 * x); }

    /**
     * 2-voice WSOLA player with 50% Hann overlap (constant-sum = 1.0),
     * cross-correlation phase alignment, and live per-sample pitch tracking.
     */
    private final class WsolaPlayer {
        private final SampleBank bank;
        private final int len, hop;
        private final float[] win;
        private final double[] gPos = new double[2];
        private final double[] gBaseRpm = new double[2];
        private final int[] gAge = new int[2];
        private final boolean[] gOn = new boolean[2];
        private final double[] pick = new double[2];
        private int lastFrame = -1;
        private int countdown;
        private int nextSlot;

        WsolaPlayer(SampleBank b) {
            bank = b;
            int half = Math.max(256, (int) Math.round(0.032 * sr)); // 32 ms hop -> 64 ms grain
            hop = half;
            len = half * 2;
            win = new float[len];
            for (int i = 0; i < len; i++) {
                win[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / len));
            }
        }

        void idle() {
            countdown = 0;
            gOn[0] = false;
            gOn[1] = false;
            lastFrame = -1;
        }

        double next(double liveRpm) {
            if (--countdown <= 0) {
                spawn(liveRpm);
                countdown = hop;
            }
            float[] d = bank.data;
            int dLen = d.length;
            double srRatio = bank.sampleRate / sr;
            double sum = 0;

            for (int g = 0; g < 2; g++) {
                if (!gOn[g]) continue;
                double p = gPos[g];
                int ip = (int) p;
                if (ip < 0 || ip + 1 >= dLen) {
                    gOn[g] = false;
                    continue;
                }
                double fr = p - ip;
                double sample;
                if (ip >= 1 && ip + 2 < dLen) {
                    // Cubic Hermite interpolation for clean high-frequency pitching
                    double y0 = d[ip - 1], y1 = d[ip], y2 = d[ip + 1], y3 = d[ip + 2];
                    double c0 = y1;
                    double c1 = 0.5 * (y2 - y0);
                    double c2 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3;
                    double c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2);
                    sample = ((c3 * fr + c2) * fr + c1) * fr + c0;
                } else {
                    sample = d[ip] * (1.0 - fr) + d[ip + 1] * fr;
                }

                sum += sample * win[gAge[g]];

                // Live pitch tracking: responds immediately to RPM changes with zero grain lag
                double rate = liveRpm / Math.max(200.0, gBaseRpm[g]);
                if (rate < 0.50) rate = 0.50;
                else if (rate > 1.95) rate = 1.95;
                gPos[g] += rate * srRatio;

                if (++gAge[g] >= len) gOn[g] = false;
            }
            return sum;
        }

        private void spawn(double liveRpm) {
            int slot = nextSlot;
            int other = 1 - slot;
            nextSlot = other;

            bank.pickNear(liveRpm, lastFrame, pick);
            lastFrame = (int) pick[0];
            double candStart = bank.frameToSample(pick[0]);
            double chosenStart = candStart;

            float[] d = bank.data;
            int dLen = d.length;

            if (gOn[other]) {
                int ref = (int) gPos[other];
                // If already close to target position in the bank, continue seamlessly without jumping
                if (Math.abs(candStart - ref) < 0.06 * bank.sampleRate
                        && ref >= 2 && ref + hop + 64 < dLen) {
                    chosenStart = gPos[other];
                } else if (ref >= 2 && ref + 128 < dLen) {
                    // Cross-correlation phase alignment (WSOLA) over +/- 1 firing cycle
                    int search = (int) (bank.sampleRate * 30.0 / Math.max(500.0, liveRpm));
                    if (search < 80) search = 80;
                    else if (search > 320) search = 320;
                    int base = (int) candStart;
                    int lo = Math.max(2, base - search);
                    int hi = Math.min(dLen - 130, base + search);
                    int bestPos = Math.max(2, Math.min(dLen - 130, base));
                    double bestScore = -2.0;

                    double refEnergy = 1e-9;
                    for (int k = 0; k < 96; k += 2) {
                        double rv = d[ref + k];
                        refEnergy += rv * rv;
                    }

                    for (int pos = lo; pos <= hi; pos += 2) {
                        double dot = 0, candEnergy = 1e-9;
                        for (int k = 0; k < 96; k += 2) {
                            double rv = d[ref + k];
                            double cv = d[pos + k];
                            dot += rv * cv;
                            candEnergy += cv * cv;
                        }
                        double score = dot / Math.sqrt(refEnergy * candEnergy);
                        if (score > bestScore) {
                            bestScore = score;
                            bestPos = pos;
                        }
                    }
                    chosenStart = bestPos;
                }
            }

            if (chosenStart < 2) chosenStart = 2;
            if (chosenStart > dLen - 64) chosenStart = Math.max(2, dLen - 64);

            gOn[slot] = true;
            gAge[slot] = 0;
            gPos[slot] = chosenStart;
            gBaseRpm[slot] = Math.max(200.0, bank.rpmAtSample(chosenStart));
        }
    }
}
