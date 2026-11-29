package com.tyson.enginesound;

/** Describes the character of one engine sound. */
public final class EngineProfile {
    public final String name;
    public final int cylinders;
    public final double[] fireAngles;   // crank degrees in a 720 degree cycle
    public final int[] bank;            // exhaust bank per firing (0 or 1)
    public final double[] pulseFreq;    // exhaust ring frequency per bank (Hz)
    public final double pulseDecay;     // seconds
    public final double[][] formants;   // {freq, Q, gain}
    public final double lpBase, lpLoad, lpRpm;
    public final double drive;
    public final double jitter;         // combustion randomness (lope)
    public final double noise;          // intake / turbulence noise level
    public final double crackle;        // overrun pop strength
    public final boolean turbo;
    public final boolean supercharger;
    public final boolean f1;
    public final double idleRpm, redline;
    public final double gain;           // output normalisation
    public String sampleOn, sampleOff;  // asset folders for recorded engines (null = synth)

    public EngineProfile(String name, int cylinders, double[] fireAngles, int[] bank,
                         double[] pulseFreq, double pulseDecay, double[][] formants,
                         double lpBase, double lpLoad, double lpRpm, double drive,
                         double jitter, double noise, double crackle, boolean turbo,
                         double idleRpm, double redline, double gainIn) {
        this(name, cylinders, fireAngles, bank, pulseFreq, pulseDecay, formants,
                lpBase, lpLoad, lpRpm, drive, jitter, noise, crackle, turbo, false, false,
                idleRpm, redline, gainIn);
    }

    public EngineProfile(String name, int cylinders, double[] fireAngles, int[] bank,
                         double[] pulseFreq, double pulseDecay, double[][] formants,
                         double lpBase, double lpLoad, double lpRpm, double drive,
                         double jitter, double noise, double crackle, boolean turbo,
                         boolean supercharger, boolean f1, double idleRpm, double redline, double gainIn) {
        this.name = name;
        this.cylinders = cylinders;
        this.fireAngles = fireAngles;
        this.bank = bank;
        this.pulseFreq = pulseFreq;
        this.pulseDecay = pulseDecay;
        this.formants = formants;
        this.lpBase = lpBase;
        this.lpLoad = lpLoad;
        this.lpRpm = lpRpm;
        this.drive = drive;
        this.jitter = jitter;
        this.noise = noise;
        this.crackle = crackle;
        this.turbo = turbo;
        this.supercharger = supercharger;
        this.f1 = f1;
        this.idleRpm = idleRpm;
        this.redline = redline;
        this.gain = gainIn * 0.62;
    }

    /** A recorded engine: rpm range for the virtual gearbox plus asset folders. */
    private static EngineProfile recorded(String name, int cylinders, String on, String off, double idle, double redline) {
        EngineProfile p = new EngineProfile(name, cylinders, even(cylinders), new int[cylinders],
            new double[]{200, 200}, 0.003,
            new double[][]{{100, 1, 1}, {400, 2, 0.5}, {1200, 3, 0.2}}, 1000, 2000, 1000, 1.5, 0.1, 0.1, 1.0,
            false, false, false, idle, redline, 1.0);
        p.sampleOn = on;
        p.sampleOff = off;
        return p;
    }

    public boolean isRecorded() { return sampleOn != null; }

    private static double[] even(int n) {
        double[] a = new double[n];
        for (int i = 0; i < n; i++) a[i] = i * 720.0 / n;
        return a;
    }

    private static int[] alternating(int n) {
        int[] b = new int[n];
        for (int i = 0; i < n; i++) b[i] = i % 2;
        return b;
    }

    public static final EngineProfile[] ALL = {
        recorded("Real V8 (Ford GT recording)", 8, "v8_on", null, 800, 5200),
        recorded("Real 5-cyl (Volvo S60 recording)", 5, "i5_on", "i5_off", 850, 6200),
        // 2004-era 3.0L F1 V10: 19,000 RPM banshee scream, Inconel 5-into-1 headers, straight-cut gearbox whine.
        new EngineProfile("F1 V10 (19,000 RPM)", 10, even(10), alternating(10),
            new double[]{760, 810}, 0.00080,
            new double[][]{{680, 1.8, 0.75}, {1650, 2.4, 0.95}, {3450, 2.6, 0.75}},
            2400, 5500, 6500, 2.35, 0.28, 0.28, 1.4, false, false, true, 4200, 19000, 1.05),
        // Supercharged Aussie Muscle V8 (LSA / Hellcat style): cammed crossplane V8 + linear blower whine.
        new EngineProfile("Supercharged V8 (LSA)", 8, even(8), new int[]{0, 1, 1, 0, 1, 0, 0, 1},
            new double[]{182, 218}, 0.0032,
            new double[][]{{82, 1.1, 1.05}, {360, 2.0, 0.48}, {1200, 2.8, 0.24}},
            720, 2800, 1800, 2.0, 0.42, 0.24, 1.15, false, true, false, 700, 6600, 1.0),
        // Crossplane V8: firing order 1-8-4-3-6-5-7-2, uneven bank sequence gives the burble.
        new EngineProfile("Muscle V8", 8, even(8), new int[]{0, 1, 1, 0, 1, 0, 0, 1},
            new double[]{190, 225}, 0.0030,
            new double[][]{{85, 1.1, 1.0}, {380, 2.0, 0.45}, {1250, 3.0, 0.22}},
            700, 2600, 1600, 1.9, 0.38, 0.22, 1.0, false, 720, 6600, 1.0),
        // Flat-plane V8: even alternating banks, high-revving scream.
        new EngineProfile("Supercar V8", 8, even(8), alternating(8),
            new double[]{360, 395}, 0.0016,
            new double[][]{{150, 1.4, 0.8}, {680, 2.4, 0.6}, {2200, 3.0, 0.35}},
            1300, 4200, 3200, 2.2, 0.12, 0.18, 0.8, false, 1000, 9000, 1.0),
        // Inline six: smooth and silky.
        new EngineProfile("Inline-6", 6, even(6), new int[6],
            new double[]{300, 300}, 0.0019,
            new double[][]{{125, 1.3, 0.85}, {540, 2.4, 0.5}, {1750, 3.0, 0.3}},
            1000, 3200, 2400, 1.6, 0.10, 0.16, 0.6, false, 750, 7300, 1.0),
        // Turbo four: rally car, whistle and blow-off valve.
        new EngineProfile("Turbo 4 Rally", 4, even(4), new int[4],
            new double[]{280, 280}, 0.0022,
            new double[][]{{105, 1.2, 1.0}, {470, 2.0, 0.6}, {1500, 3.0, 0.3}},
            900, 3000, 2200, 2.5, 0.22, 0.24, 1.3, true, 900, 7600, 1.0),
        // V12: smooth GT howl.
        new EngineProfile("V12 GT", 12, even(12), alternating(12),
            new double[]{430, 455}, 0.0013,
            new double[][]{{190, 1.5, 0.7}, {880, 2.5, 0.6}, {2700, 3.0, 0.4}},
            1500, 4200, 3400, 1.8, 0.08, 0.14, 0.6, false, 900, 8600, 1.0),
    };
}
