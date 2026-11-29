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
    private double bovEnv, bovFlutterPhase, boost, whistlePhase, scPhase, gearWhinePhase, prevLoadForBov;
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
        double baseMs = p.f1 ? 1.15 : (2.4 + (300.0 / Math.max(150.0, p.pulseFreq[0])) * 1.1);
        dlyBank0 = Math.max(12, Math.min(PIPE_MASK - 1, (int) (baseMs * 0.001 * sr)));
        dlyBank1 = Math.max(12, Math.min(PIPE_MASK - 1, (int) ((baseMs * (p.f1 ? 1.08 : 1.24)) * 0.001 * sr)));
        dlyColl = Math.max(24, Math.min(PIPE_MASK - 1, (int) ((baseMs * 2.05) * 0.001 * sr)));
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
        final boolean isF1 = pr.f1;
        final boolean isCrossplaneV8 = (cyl == 8 && pr.jitter > 0.25);
        // Ultra-fast internal tracking (2.5 ms RPM, 8 ms load; even tighter 1.8 ms for F1)
        final double rpmCoef = 1 - Math.exp(-1 / ((isF1 ? 0.0018 : 0.0025) * sr));
        final double loadCoef = 1 - Math.exp(-1 / ((isF1 ? 0.005 : 0.008) * sr));
        final double thumpDecay = Math.exp(-1 / ((isF1 ? 0.008 : 0.018) * sr));
        final double crackDecay = Math.exp(-1 / ((isF1 ? 0.003 : 0.004) * sr));
        final double freqDrop = Math.exp(-1 / (0.012 * sr));
        final double bovDecay = Math.exp(-1 / (0.28 * sr));
        final double lowDecayT = pr.pulseDecay * (isF1 ? 1.8 : 2.5);
        final double attackT = Math.max(0.00012, pr.pulseDecay * 0.12);

        for (int s = 0; s < frames; s++) {
            if ((ctrlCounter++ & 63) == 0) updateControl(pr);

            rpm += (targetRpm - rpm) * rpmCoef;
            load += (targetLoad - load) * loadCoef;
            double posLoad = Math.max(0, load);
            double overrun = Math.max(0, -load);

            // Organic cam-lope idle RPM wander (fierce hunting grid idle on F1, deep lope on V8)
            lopePhase += 2.0 * Math.PI * (isF1 ? 5.8 : 2.8) / sr;
            if (lopePhase > 2.0 * Math.PI) lopePhase -= 2.0 * Math.PI;
            double liveRpm;
            if (isF1) {
                double idleAmt = Math.max(0, 1.0 - (rpm - pr.idleRpm) / 2200.0);
                double hunt = Math.sin(lopePhase) * 0.6 + Math.sin(lopePhase * 1.73) * 0.4;
                liveRpm = rpm + hunt * 170.0 * idleAmt;
            } else {
                double idleAmt = Math.max(0, 1.0 - (rpm - pr.idleRpm) / 900.0);
                liveRpm = rpm + Math.sin(lopePhase) * 18.0 * pr.jitter * idleAmt;
            }

            double degPerSec = liveRpm / 60.0 * 360.0;
            crank += degPerSec / sr;
            if (crank >= 720) crank -= 720;

            double strength = 0.36 + 0.98 * posLoad - 0.14 * overrun;
            double bank0 = 0, bank1 = 0, pressure = 0, breath = 0;
            double maxPulseT = isF1 ? 0.008 : 0.032;

            for (int c = 0; c < cyl; c++) {
                double fireAt = pr.fireAngles[c] + fireJitter[c];
                double d = crank - fireAt;
                if (d < 0) d += 720;
                if (d >= 720) d -= 720;
                if (d < lastD[c]) {
                    double lopeRef = isF1 ? 6500.0 : 2200.0;
                    double lope = pr.jitter * (liveRpm < lopeRef ? 1.0 : lopeRef / liveRpm);
                    amp[c] = 1 + lope * (rnd.nextDouble() * 2 - 1);
                    fireJitter[c] = lope * (isF1 ? 2.8 : 4.0) * (rnd.nextDouble() * 2 - 1);
                    double popRpmMin = isF1 ? 6800 : 2100;
                    if (overrun > 0.15 && liveRpm > popRpmMin && popBurstCount == 0
                            && rnd.nextDouble() < (isF1 ? 0.045 : 0.09) * overrun * pr.crackle) {
                        popBurstCount = 1 + rnd.nextInt(isF1 ? 4 : 3);
                        popBurstWait = 1;
                    }
                }
                lastD[c] = d;
                double t = d / degPerSec;
                if (t > maxPulseT) continue;

                double a = amp[c] * strength;
                double rise = 1.0 - Math.exp(-t / attackT);
                double e = rise * Math.exp(-t / pr.pulseDecay);
                double w = 2.0 * Math.PI * pr.pulseFreq[pr.bank[c]] * t;
                double pulse = a * e * (Math.sin(w) + 0.48 * Math.sin(2.0 * w) + 0.24 * Math.sin(3.0 * w) + 0.11 * Math.sin(4.0 * w));
                if (pr.bank[c] == 0) bank0 += pulse;
                else bank1 += pulse;

                double el = rise * Math.exp(-t / lowDecayT);
                pressure += a * el * (pr.bank[c] == 0 ? 1.0 : 0.88);
                breath += e;
            }

            // Explicit crank-order harmonic bed
            double cRad = crank * (Math.PI / 360.0); // 0..2*PI per 720 deg (0.5x crank order)
            double rpmFrac = Math.max(0, Math.min(1, (liveRpm - pr.idleRpm) / Math.max(1000.0, pr.redline - pr.idleRpm)));
            double orderBed;
            if (isF1) {
                // Iconic F1 V10 chord: 2.5x fifth + 5x primary scream + 7.5x rasp + 10x/15x banshee shriek
                double scream = 0.45 + 0.55 * rpmFrac;
                double v10 = 0.34 * Math.sin(5.0 * cRad)                     // 2.5x half-order V10 signature
                        + 0.72 * Math.sin(10.0 * cRad)                       // 5x primary firing scream
                        + 0.36 * scream * Math.sin(15.0 * cRad)              // 7.5x metallic rasp
                        + 0.50 * scream * Math.sin(20.0 * cRad)              // 10x piercing 2nd harmonic
                        + 0.24 * rpmFrac * Math.sin(30.0 * cRad);            // 15x upper banshee overtone
                orderBed = Math.tanh(v10 * (1.35 + 1.15 * posLoad));
                pressure += orderBed * (0.38 + 0.62 * posLoad);
            } else if (isCrossplaneV8) {
                orderBed = 0.28 * Math.sin(cRad) + 0.34 * Math.sin(2.0 * cRad)
                        + 0.24 * Math.sin(3.0 * cRad) + 0.42 * Math.sin(4.0 * cRad);
                pressure += orderBed * (0.14 + 0.26 * posLoad);
            } else {
                double fireOrder = cyl * 0.5;
                orderBed = 0.16 * Math.sin(2.0 * cRad)
                        + 0.42 * Math.sin(fireOrder * 2.0 * cRad)
                        + 0.22 * Math.sin(fireOrder * 4.0 * cRad);
                pressure += orderBed * (0.14 + 0.26 * posLoad);
            }

            // Stereo dual-bank exhaust header & H/X-pipe collector waveguide
            int idx = pipeIdx;
            bank0Buf[idx] = bank0;
            bank1Buf[idx] = bank1;
            double h0 = bank0 + (isF1 ? 0.48 : 0.44) * bank0Buf[(idx - dlyBank0) & PIPE_MASK];
            double h1 = bank1 + (isF1 ? 0.48 : 0.44) * bank1Buf[(idx - dlyBank1) & PIPE_MASK];
            double merged = (h0 + h1) * (isF1 ? 0.36 : 0.46) + pressure * (isF1 ? 0.66 : 0.54);
            double stereoDiff = (h0 - h1) * (isF1 ? 0.18 : 0.22);

            double refl = collBuf[(idx - dlyColl) & PIPE_MASK];
            collLp += (refl - collLp) * (isF1 ? 0.65 : 0.35); // thin-wall Inconel stays bright & metallic
            double pipeOut = merged + collLp * (isF1 ? 0.38 : 0.34);
            collBuf[idx] = pipeOut;
            pipeIdx = (idx + 1) & PIPE_MASK;

            // Intake induction / F1 carbon airbox roar
            double noise = rnd.nextDouble() * 2 - 1;
            double intakeGain = isF1 ? (0.35 + 1.65 * posLoad) * (0.4 + 0.8 * rpmFrac) : (0.20 + 1.45 * posLoad);
            double intake = intakeBp.process(noise) * pr.noise * intakeGain * Math.min(1.8, breath + (isF1 ? 0.5 : 0));
            double x = pipeOut + intake * 0.58;

            // Exhaust formants + body shelf + load-dependent lowpass
            double f = x * (isF1 ? 0.35 : 0.28);
            for (int i = 0; i < 3; i++) f += formants[i].process(x) * pr.formants[i][2];
            f = bodyShelf.process(f);
            double y = lowpass.process(f);

            // Acoustic exhaust detonation pops / F1 crisp overrun rasp
            if (popBurstCount > 0 && --popBurstWait <= 0) {
                fireDetonation(0.65 + 0.45 * rnd.nextDouble());
                popBurstCount--;
                popBurstWait = (int) (sr * ((isF1 ? 0.018 : 0.030) + (isF1 ? 0.025 : 0.052) * rnd.nextDouble()));
            }
            if (popThumpEnv > 0.001) {
                popThumpPhase += 2.0 * Math.PI * popThumpFreq / sr;
                if (popThumpPhase > 2.0 * Math.PI) popThumpPhase -= 2.0 * Math.PI;
                y += Math.tanh(Math.sin(popThumpPhase) * 2.3) * popThumpEnv * (isF1 ? 0.35 : 0.65);
                popThumpFreq = (isF1 ? 140.0 : 72.0) + (popThumpFreq - (isF1 ? 140.0 : 72.0)) * freqDrop;
                popThumpEnv *= thumpDecay;
            }
            if (popCrackEnv > 0.001) {
                y += popHigh.process(noise * popCrackEnv * (isF1 ? 2.5 : 2.1));
                popCrackEnv *= crackDecay;
            }

            // Warm asymmetric exhaust saturation
            double drive = pr.drive * (0.74 + 0.68 * posLoad);
            y = Math.tanh(y * drive + 0.08 * posLoad * y * y) / Math.tanh(drive);

            // Straight-cut sequential F1 gearbox whine (audible on both throttle & coasting)
            if (isF1) {
                double gwFreq = liveRpm * 0.26; // ~1100 Hz idle -> ~4900 Hz redline
                gearWhinePhase += 2.0 * Math.PI * gwFreq / sr;
                if (gearWhinePhase > 2.0 * Math.PI) gearWhinePhase -= 2.0 * Math.PI;
                double gwAmt = (0.018 + 0.045 * rpmFrac) * (0.45 + 0.55 * Math.abs(load));
                y += (Math.sin(gearWhinePhase) + 0.30 * Math.sin(2.0 * gearWhinePhase)) * gwAmt;
            }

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
        if (pr.f1) {
            bodyShelf.lowShelf(sr, 180, -2.0 + 3.0 * posLoad); // tight, lean F1 low end (no muddy V8 boom)
            intakeBp.bandpass(sr, 1100 + 2600 * rpmFrac + 500 * posLoad, 1.3);
        } else {
            bodyShelf.lowShelf(sr, 92, 1.2 + 4.8 * posLoad);
            intakeBp.bandpass(sr, 550 + 1450 * rpmFrac + 450 * posLoad, 0.95);
        }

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
