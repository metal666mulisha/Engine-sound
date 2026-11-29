package com.tyson.enginesound;

/**
 * Plays a real engine from pitch-synchronous cycle loops (CycleBank).  All loops are
 * read at one shared crank phase, so neighbouring rpm loops and the on/off-throttle
 * layers crossfade coherently: no grain clicks, no phasing, continuous pitch at any rpm.
 */
public final class CycleEngine implements EngineVoice {
    private static final int RING = 1024;
    private final double sr;
    private final CycleBank bank;
    private final Extras extras;
    private final double idleRpm, redline;
    private final double[] w = new double[1];

    private double phase;                       // 0..1 across one C-cycle loop
    private double rpm, load, targetRpm, targetLoad;
    private double volume = 0.8;
    private double onMix = 1;
    private final Biquad tone = new Biquad();   // throttle-dependent brightness
    private final Biquad body = new Biquad();
    private int ctrl;

    // stereo: mid/side cabin reflections (mono-compatible: L+R has no comb filtering,
    // which matters because the car's centre speaker plays L+R)
    private final double[] ring = new double[RING];
    private int ringIdx;
    private final int dL, dR;
    private double rl, rr, dcX, dcY;
    private final Biquad sideHp = new Biquad();

    public CycleEngine(double sampleRate, CycleBank bank, EngineProfile p) {
        this.sr = sampleRate;
        this.bank = bank;
        this.idleRpm = p.idleRpm;
        this.redline = p.redline;
        extras = new Extras(sampleRate);
        extras.turbo = p.turbo;
        extras.supercharger = p.supercharger;
        extras.crackle = p.crackle;
        extras.intake = p.noise;
        rpm = targetRpm = idleRpm;
        sideHp.highpass(sr, 180, 0.7);
        dL = Math.max(16, Math.min(RING - 1, (int) (0.0051 * sr)));
        dR = Math.max(16, Math.min(RING - 1, (int) (0.0074 * sr)));
        tone.lowpass(sr, 9000, 0.7);
        body.lowShelf(sr, 110, 1.5);
    }

    @Override public void setTarget(double r, double l) { targetRpm = r; targetLoad = Math.max(-1, Math.min(1, l)); }
    @Override public void setVolume(double v) { volume = Math.max(0, Math.min(1, v)); }
    @Override public void triggerPop(double s) { extras.pop(s); }

    /** How well a layer covers this rpm: 1 inside its recorded range, falling off smoothly outside. */
    private static double coverage(CycleBank.Layer l, double r) {
        if (l.isEmpty()) return 0;
        double lo = l.minRpm * 0.97, hi = l.maxRpm * 1.08;
        double d = r < lo ? Math.log(lo / r) : (r > hi ? Math.log(r / hi) : 0);
        return Math.exp(-d / 0.12);
    }

    private double read(CycleBank.Layer l, double r) {
        int i = l.find(r, w);
        double wt = w[0];
        double a = sampleLoop(l.loops[i], phase);
        if (wt <= 0.0001 || i + 1 >= l.loops.length) return a;
        double b = sampleLoop(l.loops[i + 1], phase);
        return a + (b - a) * wt;
    }

    private static double sampleLoop(float[] d, double ph) {
        int n = d.length;
        double pos = ph * n;
        int i1 = (int) pos;
        double fr = pos - i1;
        if (i1 >= n) i1 -= n;
        int i0 = i1 == 0 ? n - 1 : i1 - 1;
        int i2 = i1 + 1 >= n ? i1 + 1 - n : i1 + 1;
        int i3 = i2 + 1 >= n ? i2 + 1 - n : i2 + 1;
        double y0 = d[i0], y1 = d[i1], y2 = d[i2], y3 = d[i3];
        double c1 = 0.5 * (y2 - y0);
        double c2 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3;
        double c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2);
        return ((c3 * fr + c2) * fr + c1) * fr + y1;
    }

    @Override
    public void renderStereo(float[] out, int frames) {
        final double rc = 1 - Math.exp(-1 / (0.003 * sr));
        final double lc = 1 - Math.exp(-1 / (0.012 * sr));
        final double mixC = 1 - Math.exp(-1 / (0.03 * sr));
        final double cyclesPerLoop = bank.cycles;
        for (int s = 0; s < frames; s++) {
            rpm += (targetRpm - rpm) * rc;
            load += (targetLoad - load) * lc;
            double pos = Math.max(0, load), over = Math.max(0, -load);
            double rpmFrac = Math.max(0, Math.min(1, (rpm - idleRpm) / Math.max(500, redline - idleRpm)));
            if ((ctrl++ & 31) == 0) {
                tone.lowpass(sr, 2600 + 15000 * Math.pow(pos, 0.7) + 2500 * rpmFrac, 0.6);
                body.lowShelf(sr, 110, 0.5 + 4.0 * pos);
            }

            phase += rpm / (120.0 * cyclesPerLoop * sr);
            if (phase >= 1) phase -= 1;

            // on/off throttle layer mix, corrected for where each layer has real data
            double t = (load + 0.12) / 0.45;
            t = t < 0 ? 0 : (t > 1 ? 1 : t);
            double want = t * t * (3 - 2 * t);
            double cOn = coverage(bank.on, rpm), cOff = coverage(bank.off, rpm);
            // each layer stands in for the other where the other has no recordings
            double a = want * cOn + (1 - want) * cOn * (1 - cOff);
            double b = (1 - want) * cOff + want * cOff * (1 - cOn);
            double target = (a + b) > 1e-9 ? a / (a + b) : (cOn >= cOff ? 1 : 0);
            onMix += (target - onMix) * mixC;

            double y = 0;
            if (onMix > 0.001) {
                double on = tone.process(read(bank.on, rpm));
                y += on * onMix * (0.62 + 0.55 * pos);
            } else {
                tone.process(0);
            }
            if (onMix < 0.999) y += read(bank.off, rpm) * (1 - onMix) * (0.95 - 0.1 * over);
            y = body.process(y);
            y += extras.next(rpm, load, rpmFrac);

            double dc = y - dcX + 0.997 * dcY;
            dcX = y;
            dcY = dc;
            double mono = dc * 2.2 * volume;

            int idx = ringIdx;
            ring[idx] = mono;
            double refL = ring[(idx - dL) & (RING - 1)];
            double refR = ring[(idx - dR) & (RING - 1)];
            rl += (refL - rl) * 0.3;
            rr += (refR - rr) * 0.28;
            ringIdx = (idx + 1) & (RING - 1);
            double side = sideHp.process(rl - rr) * 0.22;
            out[2 * s] = (float) (mono + side);
            out[2 * s + 1] = (float) (mono - side);
        }
    }
}
