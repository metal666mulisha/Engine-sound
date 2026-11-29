package com.tyson.enginesound;

import java.util.Random;

/**
 * Real-time stereo procedural engine synth with asymmetric exhaust-valve pressure pulses,
 * explicit crank-order harmonic bed (0.5x/1x/1.5x/2x/3x), organic idle cam lope,
 * true stereo dual-bank exhaust waveguide + cabin reflections, RPM-tracking formants,
 * load-driven intake roar, acoustic pitch-dropping exhaust pops, turbo BOV flutter,
 * and linear RPM-tracking supercharger whine.
 */
public final class EngineSynth implements EngineVoice {
    private static final int PIPE_MASK = 2047;
    private final double sr;
    private EngineProfile p;
    private final Random rnd = new Random();

    private double crank;          // 0..720 degrees
    private double rpm, load;      // smoothed
    private double targetRpm, targetLoad;
    private double lopePhase;      // slow organic idle cam-lope wander
    private double[] lastD, amp, fireJitter;

    // Dual-bank exhaust waveguide (left/right headers + collector + cabin reflections)
    private final double[] bank0Buf = new double[PIPE_MASK + 1];
    private final double[] bank1Buf = new double[PIPE_MASK + 1];
    private final double[] collBuf = new double[PIPE_MASK + 1];
    private int pipeIdx;
    private int dlyBank0, dlyBank1, dlyColl, dlyCabL, dlyCabR;
    private double collLp, cabLpL, cabLpR;

    private final Biquad[] formants = new Biquad[3];
    private final Biquad intakeBp = new Biquad();
    private final Biquad bodyShelf = new Biquad();
    private final Biquad lowpass = new Biquad();
    private final Biquad hpOut = new Biquad();
    private final Biquad popHigh = new Biquad();
    private final Biquad bovFilter = new Biquad();

    // Acoustic exhaust detonation pop (pitch-sweeping muffler thump + crisp crack)
    private double popThumpEnv, popThumpPhase, popThumpFreq, popCrackEnv;
    private int popBurstCount, popBurstWait;
    private double bovEnv, bovFlutterPhase, boost, whistlePhase, scPhase, prevLoadForBov;
    private double dcXL, dcYL, dcXR, dcYR;
    private int ctrlCounter;
    private double volume = 0.8;

    public EngineSynth(double sampleRate, EngineProfile profile) {
        this.sr = sampleRate;
        for (int i = 0; i < formants.length; i++) formants[i] = new Biquad();
        hpOut.highpass(sr, 30, 0.707);
        popHigh.bandpass(sr, 1500, 1.0);
        bovFilter.bandpass(sr, 2500, 1.8);
        intakeBp.bandpass(sr, 950, 0.9);
        bodyShelf.lowShelf(sr, 95, 2.0);
        dlyCabL = Math.max(32, Math.min(PIPE_MASK - 1, (int) (0.0054 * sr)));
        dlyCabR = Math.max(32, Math.min(PIPE_MASK - 1, (int) (0.0079 * sr)));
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
        double baseMs = 2.4 + (300.0 / Math.max(150.0, p.pulseFreq[0])) * 1.1;
        dlyBank0 = Math.max(16, Math.min(PIPE_MASK - 1, (int) (baseMs * 0.001 * sr)));
        dlyBank1 = Math.max(16, Math.min(PIPE_MASK - 1, (int) ((baseMs * 1.24) * 0.001 * sr)));
        dlyColl = Math.max(32, Math.min(PIPE_MASK - 1, (int) ((baseMs * 2.15) * 0.001 * sr)));
        java.util.Arrays.fill(bank0Buf, 0);
        java.util.Arrays.fill(bank1Buf, 0);
        java.util.Arrays.fill(collBuf, 0);
        collLp = cabLpL = cabLpR = 0;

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

    @Override
    public void setTarget(double rpm, double load) {
        targetRpm = rpm;
        targetLoad = Math.max(-1, Math.min(1, load));
    }

    @Override
    public synchronized void triggerPop(double strength) {
        double s = Math.max(0.35, Math.min(1.25, strength));
        fireDetonation(s);
        popBurstCount = Math.max(popBurstCount, 1 + rnd.nextInt(2));
        popBurstWait = (int) (sr * (0.030 + 0.030 * rnd.nextDouble()));
    }

    private void fireDetonation(double strength) {
        popThumpEnv = Math.max(popThumpEnv, 0.85 * strength);
        popThumpFreq = 215 + 55 * rnd.nextDouble();
        popCrackEnv = Math.max(popCrackEnv, 0.95 * strength);
    }

    @Override
    public synchronized void renderStereo(float[] out, int frames) {
        final EngineProfile pr = p;
        final int cyl = pr.cylinders;
        final boolean isCrossplaneV8 = (cyl == 8 && pr.jitter > 0.25);
        // Ultra-fast internal tracking (2.5 ms RPM, 8 ms load)
        final double rpmCoef = 1 - Math.exp(-1 / (0.0025 * sr));
        final double loadCoef = 1 - Math.exp(-1 / (0.008 * sr));
        final double thumpDecay = Math.exp(-1 / (0.018 * sr));
        final double crackDecay = Math.exp(-1 / (0.004 * sr));
        final double freqDrop = Math.exp(-1 / (0.012 * sr));
        final double bovDecay = Math.exp(-1 / (0.28 * sr));
        final double lowDecayT = pr.pulseDecay * 2.5;
        final double attackT = Math.max(0.00022, pr.pulseDecay * 0.12);

        for (int s = 0; s < frames; s++) {
            if ((ctrlCounter++ & 63) == 0) updateControl(pr);

            rpm += (targetRpm - rpm) * rpmCoef;
            load += (targetLoad - load) * loadCoef;
            double posLoad = Math.max(0, load);
            double overrun = Math.max(0, -load);

            // Organic cam-lope idle RPM wander (+/- 18 RPM at low RPM)
            lopePhase += 2.0 * Math.PI * 2.8 / sr;
            if (lopePhase > 2.0 * Math.PI) lopePhase -= 2.0 * Math.PI;
            double idleAmt = Math.max(0, 1.0 - (rpm - pr.idleRpm) / 900.0);
            double liveRpm = rpm + Math.sin(lopePhase) * 18.0 * pr.jitter * idleAmt;

            double degPerSec = liveRpm / 60.0 * 360.0;
            crank += degPerSec / sr;
            if (crank >= 720) crank -= 720;

            double strength = 0.36 + 0.98 * posLoad - 0.14 * overrun;
            double bank0 = 0, bank1 = 0, pressure = 0, breath = 0;

            for (int c = 0; c < cyl; c++) {
                double fireAt = pr.fireAngles[c] + fireJitter[c];
                double d = crank - fireAt;
                if (d < 0) d += 720;
                if (d >= 720) d -= 720;
                if (d < lastD[c]) {
                    double lope = pr.jitter * (liveRpm < 2200 ? 1.0 : 2200 / liveRpm);
                    amp[c] = 1 + lope * (rnd.nextDouble() * 2 - 1);
                    fireJitter[c] = lope * 4.0 * (rnd.nextDouble() * 2 - 1);
                    if (overrun > 0.15 && liveRpm > 2100 && popBurstCount == 0
                            && rnd.nextDouble() < 0.09 * overrun * pr.crackle) {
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
                // Skewed asymmetric exhaust-valve pressure pulse with rich harmonic stack
                double pulse = a * e * (Math.sin(w) + 0.48 * Math.sin(2.0 * w) + 0.24 * Math.sin(3.0 * w) + 0.11 * Math.sin(4.0 * w));
                if (pr.bank[c] == 0) bank0 += pulse;
                else bank1 += pulse;

                double el = rise * Math.exp(-t / lowDecayT);
                pressure += a * el * (pr.bank[c] == 0 ? 1.0 : 0.88);
                breath += e;
            }

            // Explicit crank-order harmonic bed (0.5x/1.5x half-order burble for crossplane V8, smooth orders for I6/V12)
            double cRad = crank * (Math.PI / 360.0); // 0..2*PI per 720 deg (0.5x crank order)
            double orderBed;
            if (isCrossplaneV8) {
                orderBed = 0.28 * Math.sin(cRad) + 0.34 * Math.sin(2.0 * cRad)
                        + 0.24 * Math.sin(3.0 * cRad) + 0.42 * Math.sin(4.0 * cRad);
            } else {
                double fireOrder = cyl * 0.5;
                orderBed = 0.16 * Math.sin(2.0 * cRad)
                        + 0.42 * Math.sin(fireOrder * 2.0 * cRad)
                        + 0.22 * Math.sin(fireOrder * 4.0 * cRad);
            }
            pressure += orderBed * (0.14 + 0.26 * posLoad);

            // Stereo dual-bank exhaust header & H/X-pipe collector waveguide
            int idx = pipeIdx;
            bank0Buf[idx] = bank0;
            bank1Buf[idx] = bank1;
            double h0 = bank0 + 0.44 * bank0Buf[(idx - dlyBank0) & PIPE_MASK];
            double h1 = bank1 + 0.44 * bank1Buf[(idx - dlyBank1) & PIPE_MASK];
            double merged = (h0 + h1) * 0.46 + pressure * 0.54;
            double stereoDiff = (h0 - h1) * 0.22; // genuine L/R bank separation

            double refl = collBuf[(idx - dlyColl) & PIPE_MASK];
            collLp += (refl - collLp) * 0.35;
            double pipeOut = merged + collLp * 0.34;
            collBuf[idx] = pipeOut;
            pipeIdx = (idx + 1) & PIPE_MASK;

            // Intake induction roar (opens up under heavy throttle)
            double noise = rnd.nextDouble() * 2 - 1;
            double intake = intakeBp.process(noise) * pr.noise * (0.20 + 1.45 * posLoad) * Math.min(1.6, breath);
            double x = pipeOut + intake * 0.58;

            // Exhaust formants + chest-thump body shelf + load-dependent lowpass
            double f = x * 0.28;
            for (int i = 0; i < 3; i++) f += formants[i].process(x) * pr.formants[i][2];
            f = bodyShelf.process(f);
            double y = lowpass.process(f);

            // Acoustic exhaust detonation pops (pitch-dropping muffler thump + metallic crack)
            if (popBurstCount > 0 && --popBurstWait <= 0) {
                fireDetonation(0.65 + 0.45 * rnd.nextDouble());
                popBurstCount--;
                popBurstWait = (int) (sr * (0.030 + 0.052 * rnd.nextDouble()));
            }
            if (popThumpEnv > 0.001) {
                popThumpPhase += 2.0 * Math.PI * popThumpFreq / sr;
                if (popThumpPhase > 2.0 * Math.PI) popThumpPhase -= 2.0 * Math.PI;
                y += Math.tanh(Math.sin(popThumpPhase) * 2.3) * popThumpEnv * 0.65;
                popThumpFreq = 72.0 + (popThumpFreq - 72.0) * freqDrop;
                popThumpEnv *= thumpDecay;
            }
            if (popCrackEnv > 0.001) {
                y += popHigh.process(noise * popCrackEnv * 2.1);
                popCrackEnv *= crackDecay;
            }

            // Warm asymmetric exhaust saturation
            double drive = pr.drive * (0.74 + 0.68 * posLoad);
            y = Math.tanh(y * drive + 0.08 * posLoad * y * y) / Math.tanh(drive);

            // Roots/TVS Supercharger whine (linear with RPM under throttle load)
            if (pr.supercharger) {
                double scFreq = liveRpm * 0.42; // ~300 Hz idle -> ~2800 Hz redline
                scPhase += 2.0 * Math.PI * scFreq / sr;
                if (scPhase > 2.0 * Math.PI) scPhase -= 2.0 * Math.PI;
                double scAmt = Math.max(0, posLoad - 0.15) * (0.04 + 0.10 * (liveRpm / pr.redline));
                y += (Math.sin(scPhase) + 0.35 * Math.sin(2.0 * scPhase)) * scAmt;
            }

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
                    y += bovFilter.process(noise * bovEnv * flutter) * 1.15;
                    bovEnv *= bovDecay;
                }
            }

            y = hpOut.process(y);

            // True stereo output: bank separation + subtle damped cabin early reflections
            double cabL = collBuf[(idx - dlyCabL) & PIPE_MASK];
            double cabR = collBuf[(idx - dlyCabR) & PIPE_MASK];
            cabLpL += (cabL - cabLpL) * 0.25;
            cabLpR += (cabR - cabLpR) * 0.25;

            double rawL = (y + stereoDiff * 0.35 + cabLpL * 0.12) * pr.gain * volume;
            double rawR = (y - stereoDiff * 0.35 + cabLpR * 0.12) * pr.gain * volume;

            double dcL = rawL - dcXL + 0.995 * dcYL; dcXL = rawL; dcYL = dcL;
            double dcR = rawR - dcXR + 0.995 * dcYR; dcXR = rawR; dcYR = dcR;

            if (dcL > 0.94 || dcL < -0.94) dcL = Math.tanh(dcL);
            if (dcR > 0.94 || dcR < -0.94) dcR = Math.tanh(dcR);
            out[2 * s] = (float) dcL;
            out[2 * s + 1] = (float) dcR;
        }
    }

    private void updateControl(EngineProfile pr) {
        double posLoad = Math.max(0, load);
        double rpmFrac = Math.max(0, Math.min(1, rpm / pr.redline));
        lowpass.lowpass(sr, pr.lpBase + pr.lpLoad * posLoad + pr.lpRpm * rpmFrac, 0.75);
        bodyShelf.lowShelf(sr, 92, 1.2 + 4.8 * posLoad);
        intakeBp.bandpass(sr, 550 + 1450 * rpmFrac + 450 * posLoad, 0.95);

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
