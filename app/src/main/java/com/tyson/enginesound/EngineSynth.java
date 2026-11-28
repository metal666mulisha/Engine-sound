package com.tyson.enginesound;

import java.util.Random;

/**
 * Real-time procedural engine sound.
 * Each cylinder firing creates an exhaust pressure pulse that rings at the pipe
 * resonance; the pulses are shaped by exhaust formant filters, a load-dependent
 * low-pass, and saturation. Adds intake noise, overrun crackle and turbo sounds.
 */
public final class EngineSynth implements EngineVoice {
    private final double sr;
    private EngineProfile p;
    private final Random rnd = new Random();

    private double crank;          // 0..720 degrees
    private double rpm, load;      // smoothed
    private double targetRpm, targetLoad;
    private double[] lastD, amp;
    private final Biquad[] formants = new Biquad[3];
    private final Biquad lowpass = new Biquad();
    private final Biquad hpOut = new Biquad();
    private final Biquad popFilter = new Biquad();
    private final Biquad bovFilter = new Biquad();
    private double popEnv, bovEnv, boost, whistlePhase, prevLoadForBov;
    private double dcX, dcY;
    private int ctrlCounter;
    private double volume = 0.8;

    public EngineSynth(double sampleRate, EngineProfile profile) {
        this.sr = sampleRate;
        for (int i = 0; i < formants.length; i++) formants[i] = new Biquad();
        hpOut.highpass(sr, 35, 0.707);
        popFilter.bandpass(sr, 1600, 0.9);
        bovFilter.bandpass(sr, 2600, 1.5);
        setProfile(profile);
    }

    public synchronized void setProfile(EngineProfile profile) {
        this.p = profile;
        lastD = new double[p.cylinders];
        amp = new double[p.cylinders];
        for (int i = 0; i < p.cylinders; i++) { lastD[i] = 720; amp[i] = 1; }
        for (int i = 0; i < formants.length; i++) {
            formants[i].reset();
            formants[i].bandpass(sr, p.formants[i][0], p.formants[i][1]);
        }
        lowpass.reset();
        rpm = targetRpm = p.idleRpm;
        boost = 0;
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
    public synchronized void render(float[] out, int n) {
        final EngineProfile pr = p;
        final int cyl = pr.cylinders;
        final double rpmCoef = 1 - Math.exp(-1 / (0.012 * sr));
        final double loadCoef = 1 - Math.exp(-1 / (0.035 * sr));
        final double popDecay = Math.exp(-1 / (0.004 * sr));
        final double bovDecay = Math.exp(-1 / (0.30 * sr));
        final double lowDecayT = pr.pulseDecay * 2.2;

        for (int s = 0; s < n; s++) {
            if ((ctrlCounter++ & 63) == 0) updateControl(pr);

            rpm += (targetRpm - rpm) * rpmCoef;
            load += (targetLoad - load) * loadCoef;
            double posLoad = Math.max(0, load);
            double overrun = Math.max(0, -load);

            double degPerSec = rpm / 60.0 * 360.0;
            crank += degPerSec / sr;
            if (crank >= 720) crank -= 720;

            // Firing strength: idle is soft, throttle is strong, overrun is weak.
            double strength = 0.35 + 0.95 * posLoad - 0.12 * overrun;
            double tonal = 0, pressure = 0, breath = 0;

            for (int c = 0; c < cyl; c++) {
                double d = crank - pr.fireAngles[c];
                if (d < 0) d += 720;
                if (d < lastD[c]) {
                    // new combustion event
                    double lope = pr.jitter * (rpm < 2000 ? 1.0 : 2000 / rpm);
                    amp[c] = 1 + lope * (rnd.nextDouble() * 2 - 1);
                    if (overrun > 0.15 && rpm > 2300
                            && rnd.nextDouble() < 0.10 * overrun * pr.crackle) {
                        popEnv = 0.6 + 0.6 * rnd.nextDouble();
                    }
                }
                lastD[c] = d;
                double t = d / degPerSec;
                if (t > 0.03) continue;
                double a = amp[c] * strength;
                double e = Math.exp(-t / pr.pulseDecay);
                tonal += a * e * Math.sin(2 * Math.PI * pr.pulseFreq[pr.bank[c]] * t);
                double el = Math.exp(-t / lowDecayT);
                pressure += a * el * (pr.bank[c] == 0 ? 1.0 : 0.85);
                breath += e;
            }

            double noise = (rnd.nextDouble() * 2 - 1);
            double x = tonal * 0.6 + pressure * 0.5
                    + noise * pr.noise * (0.25 + posLoad) * Math.min(1.5, breath) * 0.6;

            // exhaust formants
            double f = x * 0.25;
            for (int i = 0; i < 3; i++) f += formants[i].process(x) * pr.formants[i][2];
            double y = lowpass.process(f);

            // overrun pops / crackle
            if (popEnv > 0.001) {
                y += popFilter.process(noise * popEnv * 3.0);
                popEnv *= popDecay;
            }

            // saturation
            double drive = pr.drive * (0.7 + 0.6 * posLoad);
            y = Math.tanh(y * drive) / Math.tanh(drive);

            // turbo whistle and blow-off valve
            if (pr.turbo) {
                double wf = 1800 + boost * 5200;
                whistlePhase += 2 * Math.PI * wf / sr;
                if (whistlePhase > 2 * Math.PI) whistlePhase -= 2 * Math.PI;
                y += Math.sin(whistlePhase) * boost * boost * 0.05;
                if (bovEnv > 0.001) {
                    y += bovFilter.process(noise * bovEnv) * 0.9;
                    bovEnv *= bovDecay;
                }
            }

            // DC block + rumble-safe high-pass
            double dc = y - dcX + 0.995 * dcY;
            dcX = y; dcY = dc;
            y = hpOut.process(dc);

            y *= pr.gain * volume;
            // soft limiter
            if (y > 0.95 || y < -0.95) y = Math.tanh(y);
            out[s] = (float) y;
        }
    }

    private void updateControl(EngineProfile pr) {
        double posLoad = Math.max(0, load);
        double rpmFrac = Math.max(0, Math.min(1, rpm / pr.redline));
        lowpass.lowpass(sr, pr.lpBase + pr.lpLoad * posLoad + pr.lpRpm * rpmFrac, 0.75);
        if (pr.turbo) {
            double target = posLoad > 0.3 ? Math.min(1, posLoad * (0.3 + rpmFrac)) : 0;
            double dt = 64 / sr;
            double rate = target > boost ? 1.2 : 4.0;   // spool up slower than it drops
            boost += (target - boost) * Math.min(1, rate * dt);
            // prevLoadForBov is a slowly-decaying peak of recent throttle
            prevLoadForBov = Math.max(load, prevLoadForBov * Math.exp(-dt / 0.6));
            if (prevLoadForBov > 0.45 && load < 0.1 && boost > 0.25) {
                bovEnv = Math.min(1, boost * 1.3);
                prevLoadForBov = 0;
            }
        }
    }
}
