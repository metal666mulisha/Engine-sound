package com.tyson.enginesound;

import java.util.Random;

/**
 * Real-time procedural engine sound with multi-harmonic asymmetric combustion pulses,
 * dual-bank exhaust header + collector waveguide resonance, RPM-tracking formants,
 * load-driven intake roar, dual-band overrun/shift crackle, and fluttering turbo BOV.
 */
public final class EngineSynth implements EngineVoice {
    private static final int PIPE_MASK = 2047;
    private final double sr;
    private EngineProfile p;
    private final Random rnd = new Random();

    private double crank;          // 0..720 degrees
    private double rpm, load;      // smoothed
    private double targetRpm, targetLoad;
    private double[] lastD, amp, fireJitter;

    // Dual-bank exhaust waveguide (header + collector reflection)
    private final double[] bank0Buf = new double[PIPE_MASK + 1];
    private final double[] bank1Buf = new double[PIPE_MASK + 1];
    private final double[] collBuf = new double[PIPE_MASK + 1];
    private int pipeIdx;
    private int dlyBank0, dlyBank1, dlyColl;
    private double collLp;

    private final Biquad[] formants = new Biquad[3];
    private final Biquad intakeBp = new Biquad();
    private final Biquad bodyShelf = new Biquad();
    private final Biquad lowpass = new Biquad();
    private final Biquad hpOut = new Biquad();
    private final Biquad popLow = new Biquad();
    private final Biquad popHigh = new Biquad();
    private final Biquad bovFilter = new Biquad();

    private double popLowEnv, popHighEnv, bovEnv, bovFlutterPhase, boost, whistlePhase, prevLoadForBov;
    private int popBurstCount, popBurstWait;
    private double dcX, dcY;
    private int ctrlCounter;
    private double volume = 0.8;

    public EngineSynth(double sampleRate, EngineProfile profile) {
        this.sr = sampleRate;
        for (int i = 0; i < formants.length; i++) formants[i] = new Biquad();
        hpOut.highpass(sr, 32, 0.707);
        popLow.bandpass(sr, 175, 1.1);
        popHigh.bandpass(sr, 1450, 1.0);
        bovFilter.bandpass(sr, 2500, 1.8);
        intakeBp.bandpass(sr, 950, 0.9);
        bodyShelf.lowShelf(sr, 95, 2.0);
        setProfile(profile);
    }

    public synchronized void setProfile(EngineProfile profile) {
        this.p = profile;
        lastD = new double[p.cylinders];
        amp = new double[p.cylinders];
        fireJitter = new double[p.cylinders];
        for (int i = 0; i < p.cylinders; i++) {
            lastD[i] = 720;
            amp[i] = 1;
            fireJitter[i] = 0;
        }
        // Exhaust header & collector waveguide lengths scaled to engine character
        double baseMs = 2.4 + (300.0 / Math.max(150.0, p.pulseFreq[0])) * 1.1;
        dlyBank0 = Math.max(16, Math.min(PIPE_MASK - 1, (int) (baseMs * 0.001 * sr)));
        dlyBank1 = Math.max(16, Math.min(PIPE_MASK - 1, (int) ((baseMs * 1.24) * 0.001 * sr)));
        dlyColl = Math.max(32, Math.min(PIPE_MASK - 1, (int) ((baseMs * 2.15) * 0.001 * sr)));
        java.util.Arrays.fill(bank0Buf, 0);
        java.util.Arrays.fill(bank1Buf, 0);
        java.util.Arrays.fill(collBuf, 0);
        collLp = 0;

        for (int i = 0; i < formants.length; i++) {
            formants[i].reset();
            formants[i].bandpass(sr, p.formants[i][0], p.formants[i][1]);
        }
        lowpass.reset();
        intakeBp.reset();
        bodyShelf.reset();
        rpm = targetRpm = p.idleRpm;
        boost = 0;
        popBurstCount = 0;
    }

    public EngineProfile getProfile() { return p; }

    @Override
    public void setVolume(double v) { volume = Math.max(0, Math.min(1, v)); }

    /** rpm, and load from -1 (overrun) through 0 (idle) to 1 (full throttle). */
    @Override
    public void setTarget(double rpm, double load) {
        targetRpm = rpm;
        targetLoad = Math.max(-1, Math.min(1, load));
    }

    @Override
    public synchronized void triggerPop(double strength) {
        double s = Math.max(0.3, Math.min(1.2, strength));
        popLowEnv = Math.max(popLowEnv, 0.9 * s);
        popHighEnv = Math.max(popHighEnv, 1.0 * s);
        popBurstCount = Math.max(popBurstCount, 1 + rnd.nextInt(2));
        popBurstWait = (int) (sr * (0.03 + 0.03 * rnd.nextDouble()));
    }

    @Override
    public synchronized void render(float[] out, int n) {
        final EngineProfile pr = p;
        final int cyl = pr.cylinders;
        // Fast internal tracking (5 ms RPM, 15 ms load)
        final double rpmCoef = 1 - Math.exp(-1 / (0.005 * sr));
        final double loadCoef = 1 - Math.exp(-1 / (0.015 * sr));
        final double popLowDecay = Math.exp(-1 / (0.014 * sr));
        final double popHighDecay = Math.exp(-1 / (0.0045 * sr));
        final double bovDecay = Math.exp(-1 / (0.28 * sr));
        final double lowDecayT = pr.pulseDecay * 2.4;
        final double attackT = Math.max(0.00025, pr.pulseDecay * 0.14);

        for (int s = 0; s < n; s++) {
            if ((ctrlCounter++ & 63) == 0) updateControl(pr);

            rpm += (targetRpm - rpm) * rpmCoef;
            load += (targetLoad - load) * loadCoef;
            double posLoad = Math.max(0, load);
            double overrun = Math.max(0, -load);

            double degPerSec = rpm / 60.0 * 360.0;
            crank += degPerSec / sr;
            if (crank >= 720) crank -= 720;

            double strength = 0.36 + 0.96 * posLoad - 0.14 * overrun;
            double bank0 = 0, bank1 = 0, pressure = 0, breath = 0;

            for (int c = 0; c < cyl; c++) {
                double fireAt = pr.fireAngles[c] + fireJitter[c];
                double d = crank - fireAt;
                if (d < 0) d += 720;
                if (d >= 720) d -= 720;
                if (d < lastD[c]) {
                    // new combustion event with realistic low-RPM lope
                    double lope = pr.jitter * (rpm < 2200 ? 1.0 : 2200 / rpm);
                    amp[c] = 1 + lope * (rnd.nextDouble() * 2 - 1);
                    fireJitter[c] = lope * 3.5 * (rnd.nextDouble() * 2 - 1);
                    if (overrun > 0.15 && rpm > 2200 && popBurstCount == 0
                            && rnd.nextDouble() < 0.08 * overrun * pr.crackle) {
                        popBurstCount = 1 + rnd.nextInt(3);
                        popBurstWait = 1;
                    }
                }
                lastD[c] = d;
                double t = d / degPerSec;
                if (t > 0.032) continue;

                double a = amp[c] * strength;
                double rise = 1.0 - Math.exp(-t / attackT);
                double e = rise * Math.exp(-t / pr.pulseDecay);
                double w = 2.0 * Math.PI * pr.pulseFreq[pr.bank[c]] * t;
                // Multi-harmonic combustion pressure pulse (fundamental + 2nd + 3rd)
                double pulse = a * e * (Math.sin(w) + 0.42 * Math.sin(2.0 * w) + 0.20 * Math.sin(3.0 * w));
                if (pr.bank[c] == 0) bank0 += pulse;
                else bank1 += pulse;

                double el = rise * Math.exp(-t / lowDecayT);
                pressure += a * el * (pr.bank[c] == 0 ? 1.0 : 0.88);
                breath += e;
            }

            // Dual-bank exhaust header & collector waveguide
            int idx = pipeIdx;
            bank0Buf[idx] = bank0;
            bank1Buf[idx] = bank1;
            double h0 = bank0 + 0.42 * bank0Buf[(idx - dlyBank0) & PIPE_MASK];
            double h1 = bank1 + 0.42 * bank1Buf[(idx - dlyBank1) & PIPE_MASK];
            double merged = (h0 + h1) * 0.48 + pressure * 0.52;

            // Collector pipe reflection with low-pass wall damping
            double refl = collBuf[(idx - dlyColl) & PIPE_MASK];
            collLp += (refl - collLp) * 0.35;
            double pipeOut = merged + collLp * 0.32;
            collBuf[idx] = pipeOut;
            pipeIdx = (idx + 1) & PIPE_MASK;

            // Intake induction roar (opens up under heavy throttle)
            double noise = rnd.nextDouble() * 2 - 1;
            double intake = intakeBp.process(noise) * pr.noise * (0.20 + 1.35 * posLoad) * Math.min(1.6, breath);
            double x = pipeOut + intake * 0.55;

            // Exhaust formants + chest-thump body shelf + load-dependent lowpass
            double f = x * 0.28;
            for (int i = 0; i < 3; i++) f += formants[i].process(x) * pr.formants[i][2];
            f = bodyShelf.process(f);
            double y = lowpass.process(f);

            // Burst-scheduled overrun & upshift pops
            if (popBurstCount > 0 && --popBurstWait <= 0) {
                popLowEnv = Math.max(popLowEnv, 0.6 + 0.4 * rnd.nextDouble());
                popHighEnv = Math.max(popHighEnv, 0.55 + 0.5 * rnd.nextDouble());
                popBurstCount--;
                popBurstWait = (int) (sr * (0.03 + 0.055 * rnd.nextDouble()));
            }
            if (popLowEnv > 0.001) {
                y += popLow.process(noise * popLowEnv * 2.6);
                popLowEnv *= popLowDecay;
            }
            if (popHighEnv > 0.001) {
                y += popHigh.process(noise * popHighEnv * 2.2);
                popHighEnv *= popHighDecay;
            }

            // Warm asymmetric exhaust saturation
            double drive = pr.drive * (0.72 + 0.65 * posLoad);
            y = Math.tanh(y * drive + 0.07 * posLoad * y * y) / Math.tanh(drive);

            // Turbo spool whistle and fluttering blow-off valve ("stututu")
            if (pr.turbo) {
                double wf = 1900 + boost * 5600;
                whistlePhase += 2 * Math.PI * wf / sr;
                if (whistlePhase > 2 * Math.PI) whistlePhase -= 2 * Math.PI;
                y += Math.sin(whistlePhase) * boost * boost * 0.065;
                if (bovEnv > 0.001) {
                    bovFlutterPhase += 2 * Math.PI * 14.5 / sr;
                    if (bovFlutterPhase > 2 * Math.PI) bovFlutterPhase -= 2 * Math.PI;
                    double flutter = 0.55 + 0.45 * Math.sin(bovFlutterPhase);
                    y += bovFilter.process(noise * bovEnv * flutter) * 1.1;
                    bovEnv *= bovDecay;
                }
            }

            // DC block + rumble-safe high-pass
            double dc = y - dcX + 0.995 * dcY;
            dcX = y;
            dcY = dc;
            y = hpOut.process(dc);

            y *= pr.gain * volume;
            if (y > 0.94 || y < -0.94) y = Math.tanh(y);
            out[s] = (float) y;
        }
    }

    private void updateControl(EngineProfile pr) {
        double posLoad = Math.max(0, load);
        double rpmFrac = Math.max(0, Math.min(1, rpm / pr.redline));
        lowpass.lowpass(sr, pr.lpBase + pr.lpLoad * posLoad + pr.lpRpm * rpmFrac, 0.75);
        bodyShelf.lowShelf(sr, 92, 1.0 + 4.5 * posLoad);
        intakeBp.bandpass(sr, 550 + 1400 * rpmFrac + 450 * posLoad, 0.95);

        // Gently shift exhaust formants upward as RPM climbs so the engine opens up
        double shift = 0.92 + 0.22 * rpmFrac;
        for (int i = 0; i < 3; i++) {
            formants[i].bandpass(sr, pr.formants[i][0] * shift, pr.formants[i][1]);
        }

        if (pr.turbo) {
            double target = posLoad > 0.25 ? Math.min(1, posLoad * (0.35 + rpmFrac)) : 0;
            double dt = 64 / sr;
            double rate = target > boost ? 1.8 : 4.5;
            boost += (target - boost) * Math.min(1, rate * dt);
            prevLoadForBov = Math.max(load, prevLoadForBov * Math.exp(-dt / 0.55));
            if (prevLoadForBov > 0.42 && load < 0.1 && boost > 0.22) {
                bovEnv = Math.min(1, boost * 1.35);
                bovFlutterPhase = 0;
                prevLoadForBov = 0;
            }
        }
    }
}
