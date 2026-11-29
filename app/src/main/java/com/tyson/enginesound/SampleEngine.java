package com.tyson.enginesound;

import java.util.Random;

/**
 * Plays real engine recordings using 2-voice output-domain cross-correlation WSOLA
 * (50% Hann overlap) with live per-sample pitch tracking and cubic Hermite resampling.
 * Layers load-responsive sub-order combustion weight (preventing high-RPM thinning),
 * intake induction roar, acoustic pitch-dropping exhaust detonation pops, and stereo
 * dual-tailpipe / cabin dispersion.
 */
public final class SampleEngine implements EngineVoice {
    private static final int STEREO_MASK = 1023;
    private final double sr;
    private final int cylinders;
    private final WsolaPlayer on, off;
    private final Biquad lowpass = new Biquad();
    private final Biquad bodyShelf = new Biquad();
    private final Biquad growlPeak = new Biquad();
    private final Biquad intakeBp = new Biquad();
    private final Biquad popHigh = new Biquad();
    private final Random rnd = new Random();

    // Stereo dual-pipe / cabin reflection ring buffer
    private final double[] stereoBuf = new double[STEREO_MASK + 1];
    private int stereoIdx;
    private final int dlyWidth, dlyReflL, dlyReflR;
    private double reflLpL, reflLpR;

    private double rpm = 800, load, targetRpm = 800, targetLoad;
    private double volume = 0.8, dcX, dcY;
    private double firePhase, subPhase;

    // Acoustic exhaust detonation pop (pitch-sweeping muffler thump + crisp crack)
    private double popThumpEnv, popThumpPhase, popThumpFreq;
    private double popCrackEnv;
    private int popBurstCount, popBurstWait;
    private int ctrl;

    public SampleEngine(double sampleRate, SampleBank onBank, SampleBank offBank, int cylinders) {
        this.sr = sampleRate;
        this.cylinders = Math.max(4, cylinders);
        this.on = new WsolaPlayer(onBank);
        this.off = offBank != null ? new WsolaPlayer(offBank) : null;
        this.dlyWidth = Math.max(4, Math.min(STEREO_MASK - 1, (int) (0.00038 * sr)));
        this.dlyReflL = Math.max(16, Math.min(STEREO_MASK - 1, (int) (0.0052 * sr)));
        this.dlyReflR = Math.max(16, Math.min(STEREO_MASK - 1, (int) (0.0076 * sr)));

        popHigh.bandpass(sr, 1500, 1.0);
        lowpass.lowpass(sr, 8500, 0.7);
        bodyShelf.lowShelf(sr, 95, 2.0);
        growlPeak.peaking(sr, 300, 1.1, 1.0);
        intakeBp.bandpass(sr, 900, 0.9);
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
        double s = Math.max(0.35, Math.min(1.25, strength));
        fireDetonation(s);
        popBurstCount = Math.max(popBurstCount, 1 + rnd.nextInt(2));
        popBurstWait = (int) (sr * (0.032 + 0.030 * rnd.nextDouble()));
    }

    private void fireDetonation(double strength) {
        popThumpEnv = Math.max(popThumpEnv, 0.75 * strength);
        popThumpFreq = 210 + 55 * rnd.nextDouble();
        popCrackEnv = Math.max(popCrackEnv, 0.90 * strength);
    }

    @Override
    public void renderStereo(float[] out, int frames) {
        // Ultra-fast internal tracking (2.5 ms RPM, 8 ms load)
        final double rc = 1 - Math.exp(-1 / (0.0025 * sr));
        final double lc = 1 - Math.exp(-1 / (0.008 * sr));
        final double thumpDecay = Math.exp(-1 / (0.018 * sr));
        final double crackDecay = Math.exp(-1 / (0.004 * sr));
        final double freqDrop = Math.exp(-1 / (0.012 * sr));

        for (int i = 0; i < frames; i++) {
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

            // Hybrid sub-order combustion weight: restores deep chest-thump under heavy load
            // and prevents high-RPM "chipmunk" thinning when pitching above the recording's max RPM
            double fireHz = rpm * cylinders / 120.0;
            double subHz = rpm / 120.0; // 0.5x crank order (deep burble)
            firePhase += 2.0 * Math.PI * fireHz / sr;
            if (firePhase > 2.0 * Math.PI) firePhase -= 2.0 * Math.PI;
            subPhase += 2.0 * Math.PI * subHz / sr;
            if (subPhase > 2.0 * Math.PI) subPhase -= 2.0 * Math.PI;

            double stretch = Math.max(0, (rpm / Math.max(1000.0, on.bank.maxRpm)) - 0.95);
            double subAmt = (0.05 + 0.14 * pos + 0.12 * Math.min(1.0, stretch));
            double subWave = Math.sin(firePhase) * 0.65 + Math.sin(subPhase * 2.0) * 0.25 + Math.sin(subPhase) * 0.20;
            y += subWave * subAmt;

            // Load-modulated intake induction air roar under wide-open throttle
            double nz = rnd.nextDouble() * 2 - 1;
            if (pos > 0.25) {
                double intake = intakeBp.process(nz) * (pos - 0.25) * 0.28;
                y += intake;
            }

            // Load dynamics + exhaust EQ sculpture
            y *= 0.50 + 0.52 * pos + (off == null ? -0.18 * over : 0);
            y = bodyShelf.process(y);
            y = growlPeak.process(y);
            y = lowpass.process(y);

            // Warm asymmetric exhaust saturation under throttle load
            if (pos > 0.12) {
                double drive = 1.0 + 0.95 * pos;
                y = Math.tanh(y * drive + 0.09 * pos * y * y) / Math.tanh(drive);
            }

            // Acoustic exhaust detonation pops (pitch-dropping muffler thump + metallic crack)
            if (popBurstCount > 0 && --popBurstWait <= 0) {
                fireDetonation(0.65 + 0.45 * rnd.nextDouble());
                popBurstCount--;
                popBurstWait = (int) (sr * (0.032 + 0.052 * rnd.nextDouble()));
            }
            if (popThumpEnv > 0.001) {
                popThumpPhase += 2.0 * Math.PI * popThumpFreq / sr;
                if (popThumpPhase > 2.0 * Math.PI) popThumpPhase -= 2.0 * Math.PI;
                double thump = Math.tanh(Math.sin(popThumpPhase) * 2.2) * popThumpEnv * 0.55;
                y += thump;
                popThumpFreq = 72.0 + (popThumpFreq - 72.0) * freqDrop;
                popThumpEnv *= thumpDecay;
            }
            if (popCrackEnv > 0.001) {
                y += popHigh.process(nz * popCrackEnv * 1.8);
                popCrackEnv *= crackDecay;
            }

            double dc = y - dcX + 0.995 * dcY;
            dcX = y;
            dcY = dc;
            double mono = dc * 1.22 * volume;

            // Stereo dual-pipe micro-width + subtle damped cabin reflections
            int idx = stereoIdx;
            stereoBuf[idx] = mono;
            double rL = stereoBuf[(idx - dlyReflL) & STEREO_MASK];
            double rR = stereoBuf[(idx - dlyReflR) & STEREO_MASK];
            reflLpL += (rL - reflLpL) * 0.30;
            reflLpR += (rR - reflLpR) * 0.28;
            double delayed = stereoBuf[(idx - dlyWidth) & STEREO_MASK];
            stereoIdx = (idx + 1) & STEREO_MASK;

            double outL = mono * 0.94 + reflLpL * 0.14;
            double outR = delayed * 0.94 + reflLpR * 0.14;
            if (outL > 0.92 || outL < -0.92) outL = Math.tanh(outL);
            if (outR > 0.92 || outR < -0.92) outR = Math.tanh(outR);
            out[2 * i] = (float) outL;
            out[2 * i + 1] = (float) outR;
        }
    }

    private void control() {
        double pos = Math.max(0, load), over = Math.max(0, -load);
        double rpmFrac = Math.max(0, Math.min(1, (rpm - 800) / 5500.0));
        double cutoff = off != null ? 5200 + 10500 * pos : 2500 + 13000 * pos;
        if (off == null && over > 0) cutoff = 1800 + 600 * rpmFrac;
        lowpass.lowpass(sr, cutoff, 0.72);
        bodyShelf.lowShelf(sr, 95, 0.8 + 4.8 * pos);
        growlPeak.peaking(sr, 260 + 170 * rpmFrac, 1.1, -0.4 + 3.4 * pos);
        intakeBp.bandpass(sr, 600 + 1250 * rpmFrac + 350 * pos, 0.95);

        if (over > 0.2 && rpm > 2100 && popBurstCount == 0 && rnd.nextDouble() < 0.018 * over) {
            popBurstCount = 1 + rnd.nextInt(3);
            popBurstWait = 1;
        }
    }

    private static double smooth(double x) { return x * x * (3 - 2 * x); }

    /**
     * 2-voice WSOLA player with 50% Hann overlap (constant-sum = 1.0),
     * output-domain cross-correlation phase alignment, and live per-sample pitch tracking.
     */
    private final class WsolaPlayer {
        final SampleBank bank;
        private final int len, hop;
        private final float[] win;
        private final double[] gPos = new double[2];
        private final double[] gBaseRpm = new double[2];
        private final int[] gAge = new int[2];
        private final boolean[] gOn = new boolean[2];
        private final double[] pick = new double[2];
        private final double[] hist = new double[64];
        private int histIdx;
        private int lastFrame = -1;
        private int countdown;
        private int nextSlot;

        WsolaPlayer(SampleBank b) {
            bank = b;
            int half = Math.max(256, (int) Math.round(0.030 * sr)); // 30 ms hop -> 60 ms grain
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

                double rate = liveRpm / Math.max(200.0, gBaseRpm[g]);
                if (rate < 0.50) rate = 0.50;
                else if (rate > 1.95) rate = 1.95;
                gPos[g] += rate * srRatio;

                if (++gAge[g] >= len) gOn[g] = false;
            }
            hist[histIdx] = sum;
            histIdx = (histIdx + 1) & 63;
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
                double refPos = gPos[other];
                if (Math.abs(candStart - refPos) < 0.06 * bank.sampleRate
                        && refPos >= 2 && refPos + hop + 64 < dLen) {
                    chosenStart = refPos;
                } else {
                    // Output-domain cross-correlation: align candidate (at its live playback rate)
                    // directly against the last 48 resampled output samples for true phase lock
                    double candRate = (liveRpm / Math.max(200.0, pick[1])) * (bank.sampleRate / sr);
                    if (candRate < 0.45) candRate = 0.45;
                    else if (candRate > 2.1) candRate = 2.1;

                    int search = (int) (bank.sampleRate * 30.0 / Math.max(500.0, liveRpm));
                    if (search < 80) search = 80;
                    else if (search > 300) search = 300;

                    int base = (int) candStart;
                    int margin = (int) Math.ceil(48 * candRate) + 4;
                    int lo = Math.max(margin, base - search);
                    int hi = Math.min(dLen - margin, base + search);
                    int bestPos = Math.max(margin, Math.min(dLen - margin, base));
                    double bestScore = -2.0;

                    double refEnergy = 1e-9;
                    for (int k = 0; k < 48; k += 2) {
                        double rv = hist[(histIdx - 48 + k) & 63];
                        refEnergy += rv * rv;
                    }

                    for (int pos = lo; pos <= hi; pos += 2) {
                        double dot = 0, candEnergy = 1e-9;
                        for (int k = 0; k < 48; k += 2) {
                            double rv = hist[(histIdx - 48 + k) & 63];
                            int ci = pos - (int) ((48 - k) * candRate);
                            double cv = d[ci];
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
