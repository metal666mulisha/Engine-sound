package com.tyson.enginesound;

import java.util.Random;

/**
 * Procedural layers added on top of a recorded engine: overrun crackle / shift pops,
 * turbo spool whistle + blow-off flutter, supercharger whine and intake roar.
 * Mono, sample by sample.
 */
public final class Extras {
    private final double sr;
    private final Random rnd = new Random();
    private final Biquad crackBp = new Biquad();
    private final Biquad thumpLp = new Biquad();
    private final Biquad bovBp = new Biquad();
    private final Biquad intakeBp = new Biquad();
    private final Biquad hissHp = new Biquad();

    public boolean turbo, supercharger;
    public double crackle = 1.0;      // overrun pop amount
    public double intake = 0.5;       // intake roar amount
    public double scRatio = 0.42;     // supercharger whine Hz per rpm

    private double thumpEnv, thumpPhase, thumpFreq, crackEnv;
    private int burst, burstWait;
    private double boost, whistlePhase, bovEnv, bovPhase, peakLoad;
    private double scPhase, scPhase2;
    private int ctrl;

    public Extras(double sr) {
        this.sr = sr;
        crackBp.bandpass(sr, 1700, 0.9);
        thumpLp.lowpass(sr, 900, 0.7);
        bovBp.bandpass(sr, 2400, 1.6);
        intakeBp.bandpass(sr, 900, 0.9);
        hissHp.highpass(sr, 3500, 0.7);
    }

    public void pop(double strength) {
        double s = Math.max(0.3, Math.min(1.3, strength));
        detonate(s);
        burst = Math.max(burst, 1 + rnd.nextInt(2));
        burstWait = (int) (sr * (0.028 + 0.03 * rnd.nextDouble()));
    }

    private void detonate(double s) {
        thumpEnv = Math.max(thumpEnv, 0.8 * s);
        thumpFreq = 190 + 70 * rnd.nextDouble();
        crackEnv = Math.max(crackEnv, 0.9 * s);
    }

    public double boost() { return boost; }

    /** One sample of extra layers.  rpmFrac 0..1 of the usable range. */
    public double next(double rpm, double load, double rpmFrac) {
        double pos = Math.max(0, load), over = Math.max(0, -load);
        if ((ctrl++ & 63) == 0) control(rpm, load, rpmFrac, pos, over);
        double nz = rnd.nextDouble() * 2 - 1;
        double y = 0;

        // overrun crackle bursts
        if (burst > 0 && --burstWait <= 0) {
            detonate(0.55 + 0.5 * rnd.nextDouble());
            burst--;
            burstWait = (int) (sr * (0.025 + 0.06 * rnd.nextDouble()));
        }
        if (thumpEnv > 0.0005) {
            thumpPhase += 2 * Math.PI * thumpFreq / sr;
            if (thumpPhase > 2 * Math.PI) thumpPhase -= 2 * Math.PI;
            y += thumpLp.process(Math.tanh(Math.sin(thumpPhase) * 2.5 + nz * 0.6)) * thumpEnv * 0.55;
            thumpFreq = 70 + (thumpFreq - 70) * 0.9993;
            thumpEnv *= 0.99875;
        }
        if (crackEnv > 0.0005) {
            y += crackBp.process(nz) * crackEnv * 1.6;
            crackEnv *= 0.9945;
        }

        // intake roar under throttle
        if (intake > 0 && pos > 0.2) {
            y += intakeBp.process(nz) * (pos - 0.2) * intake * 0.22 * (0.5 + rpmFrac);
        }

        if (turbo) {
            double wf = 1800 + boost * 6200;
            whistlePhase += 2 * Math.PI * wf / sr;
            if (whistlePhase > 2 * Math.PI) whistlePhase -= 2 * Math.PI;
            y += Math.sin(whistlePhase) * boost * boost * 0.05;
            y += hissHp.process(nz) * boost * pos * 0.05;
            if (bovEnv > 0.0005) {
                bovPhase += 2 * Math.PI * 15.0 / sr;
                double flutter = 0.5 + 0.5 * Math.sin(bovPhase);
                y += bovBp.process(nz) * bovEnv * (0.35 + 0.65 * flutter) * 0.9;
                bovEnv *= Math.exp(-1 / (0.30 * sr));
            }
        }

        if (supercharger) {
            double f = rpm * scRatio;
            scPhase += 2 * Math.PI * f / sr;
            if (scPhase > 2 * Math.PI) scPhase -= 2 * Math.PI;
            scPhase2 += 2 * Math.PI * f * 2.01 / sr;
            if (scPhase2 > 2 * Math.PI) scPhase2 -= 2 * Math.PI;
            double amt = (0.012 + 0.07 * pos) * (0.3 + 0.9 * rpmFrac);
            y += (Math.sin(scPhase) + 0.3 * Math.sin(scPhase2)) * amt;
        }
        return y;
    }

    private void control(double rpm, double load, double rpmFrac, double pos, double over) {
        double dt = 64 / sr;
        if (crackle > 0 && over > 0.2 && rpm > 2200 && burst == 0
                && rnd.nextDouble() < 0.012 * over * crackle) {
            burst = 1 + rnd.nextInt(3);
            burstWait = 1;
        }
        if (turbo) {
            double target = pos > 0.25 ? Math.min(1, pos * (0.3 + rpmFrac * 1.1)) : 0;
            double rate = target > boost ? 1.6 : 5.0;
            boost += (target - boost) * Math.min(1, rate * dt);
            peakLoad = Math.max(load, peakLoad * Math.exp(-dt / 0.5));
            if (peakLoad > 0.45 && load < 0.08 && boost > 0.2) {
                bovEnv = Math.min(1, boost * 1.3);
                bovPhase = 0;
                peakLoad = 0;
            }
        }
    }
}
