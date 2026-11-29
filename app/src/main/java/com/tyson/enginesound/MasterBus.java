package com.tyson.enginesound;

/**
 * Final stereo stage shared by every engine: bass / treble tone controls, listening
 * perspective (exhaust vs inside the cabin) and a look-ahead peak limiter so the
 * car speakers get a loud, clean signal instead of harsh digital clipping.
 */
public final class MasterBus {
    public static final int PERSPECTIVE_EXHAUST = 0;
    public static final int PERSPECTIVE_CABIN = 1;

    private final double sr;
    private final Biquad bassL = new Biquad(), bassR = new Biquad();
    private final Biquad trebL = new Biquad(), trebR = new Biquad();
    private final Biquad cabLpL = new Biquad(), cabLpR = new Biquad();
    private final Biquad cabBoomL = new Biquad(), cabBoomR = new Biquad();
    private final Biquad cabMidL = new Biquad(), cabMidR = new Biquad();
    private final Biquad subL = new Biquad(), subR = new Biquad();

    private double bassDb = Double.NaN, trebleDb = Double.NaN;
    private int perspective = -1;

    // limiter
    private static final double THRESH = 0.89;   // -1 dBFS
    private final int look;
    private final float[] dl, dr;
    private int di;
    private double env, gain = 1;
    private final double rel, att;

    public MasterBus(double sampleRate) {
        sr = sampleRate;
        look = Math.max(16, (int) (0.0015 * sr));
        dl = new float[look];
        dr = new float[look];
        rel = Math.exp(-1 / (0.15 * sr));
        att = 1 - Math.exp(-1 / (0.0006 * sr));
        subL.highpass(sr, 28, 0.7);
        subR.highpass(sr, 28, 0.7);
        setTone(0, 0);
        setPerspective(PERSPECTIVE_EXHAUST);
    }

    public void setTone(double bass, double treble) {
        if (bass != bassDb) {
            bassDb = bass;
            bassL.lowShelf(sr, 110, bass);
            bassR.lowShelf(sr, 110, bass);
        }
        if (treble != trebleDb) {
            trebleDb = treble;
            trebL.highShelf(sr, 3500, treble);
            trebR.highShelf(sr, 3500, treble);
        }
    }

    public void setPerspective(int p) {
        if (p == perspective) return;
        perspective = p;
        // cabin: glass + firewall soak up the treble, the body resonates around 60-80 Hz
        cabLpL.lowpass(sr, 3200, 0.6);
        cabLpR.lowpass(sr, 3200, 0.6);
        cabBoomL.peaking(sr, 72, 1.1, 4.5);
        cabBoomR.peaking(sr, 72, 1.1, 4.5);
        cabMidL.peaking(sr, 450, 0.8, -2.5);
        cabMidR.peaking(sr, 450, 0.8, -2.5);
    }

    /** Processes interleaved stereo in place.  preGain = per-engine loudness calibration. */
    public void process(float[] buf, int frames, double preGain) {
        boolean cabin = perspective == PERSPECTIVE_CABIN;
        for (int i = 0; i < frames; i++) {
            double l = buf[2 * i] * preGain, r = buf[2 * i + 1] * preGain;
            if (cabin) {
                l = cabMidL.process(cabBoomL.process(cabLpL.process(l))) * 1.25;
                r = cabMidR.process(cabBoomR.process(cabLpR.process(r))) * 1.25;
            }
            l = trebL.process(bassL.process(l));
            r = trebR.process(bassR.process(r));
            // strip inaudible sub-bass rumble that only eats speaker headroom
            l = subL.process(l);
            r = subR.process(r);

            // look-ahead limiter: detect on the incoming sample, apply to the delayed one
            double pk = Math.max(Math.abs(l), Math.abs(r));
            env = pk > env ? pk : env * rel + pk * (1 - rel);
            double target = env > THRESH ? THRESH / env : 1.0;
            gain += (target - gain) * (target < gain ? att : 1 - rel);
            double ol = dl[di] * gain, or = dr[di] * gain;
            dl[di] = (float) l;
            dr[di] = (float) r;
            di = di + 1 == look ? 0 : di + 1;
            if (ol > 0.97 || ol < -0.97) ol = Math.tanh(ol);
            if (or > 0.97 || or < -0.97) or = Math.tanh(or);
            buf[2 * i] = (float) ol;
            buf[2 * i + 1] = (float) or;
        }
    }
}
