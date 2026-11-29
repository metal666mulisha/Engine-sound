package com.tyson.enginesound;

/** Describes the character of one engine sound. */
public final class EngineProfile {
    public static final String GROUP_REAL = "Real recordings";
    public static final String GROUP_SYNTH = "Synthesised";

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

    // optional extras
    public String cycleBank;            // asset name under assets/cyc for recorded engines (null = synth)
    public String group = GROUP_SYNTH;
    public String blurb = "";
    public double[] ratios;             // gearbox, null = default 6-speed
    public double loudness = 1.0;       // calibrated so every engine plays at the same level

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

    /** A real recorded engine played from pitch-synchronous cycle loops. */
    private static EngineProfile recorded(String name, String blurb, int cylinders, String bankName,
                                          double idle, double redline, boolean turbo, boolean sc,
                                          double crackle, double intake) {
        EngineProfile p = new EngineProfile(name, cylinders, even(cylinders), new int[cylinders],
                new double[]{200, 200}, 0.003,
                new double[][]{{100, 1, 1}, {400, 2, 0.5}, {1200, 3, 0.2}}, 1000, 2000, 1000, 1.5, 0.1,
                intake, crackle, turbo, sc, false, idle, redline, 1.0);
        p.cycleBank = bankName;
        p.group = GROUP_REAL;
        p.blurb = blurb;
        return p;
    }

    private EngineProfile with(String blurb, double loud) {
        this.blurb = blurb;
        this.loudness = loud;
        return this;
    }

    private EngineProfile gears(double... r) { ratios = r; return this; }

    public boolean isRecorded() { return cycleBank != null; }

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
        // ---- real recordings (cycle loops) ----
        recorded("Ford GT 5.4 V8 (real)", "Recorded supercharged quad-cam V8, deep crossplane burble",
                8, "fordgt_v8", 760, 4900, false, false, 1.0, 0.45),
        recorded("Blown Ford GT V8 (real + blower)", "Same real V8 with a loud supercharger whine on boost",
                8, "fordgt_v8", 760, 4900, false, true, 1.1, 0.55),
        recorded("Volvo 2.4 5-cyl (real)", "Recorded inline-5 — the Audi-quattro style warble",
                5, "volvo_i5", 1200, 6500, false, false, 0.6, 0.45),
        recorded("Turbo 5-cyl (real + turbo)", "Real inline-5 with turbo spool and blow-off flutter",
                5, "volvo_i5", 1200, 6500, true, false, 1.0, 0.6),
        recorded("Rover 1.6 4-cyl (real)", "Recorded twin-cam four, free revving to 6,800",
                4, "rover_i4", 860, 7000, false, false, 0.5, 0.4),
        recorded("Turbo 4 Rally (real + turbo)", "Real four-cylinder with big turbo whistle, BOV and anti-lag pops",
                4, "rover_i4", 900, 7000, true, false, 1.6, 0.7),

        // ---- synthesised ----
        // 2004-era 3.0L F1 V10: 19,000 RPM scream, Inconel 5-into-1 headers, straight-cut gearbox whine.
        new EngineProfile("F1 V10 (19,000 RPM)", 10, even(10), alternating(10),
            new double[]{760, 810}, 0.00080,
            new double[][]{{680, 1.8, 0.75}, {1650, 2.4, 0.95}, {3450, 2.6, 0.75}},
            2400, 5500, 6500, 2.35, 0.28, 0.28, 1.4, false, false, true, 4200, 19000, 1.05)
            .with("2004 F1 screamer with 7-speed seamless shift", 1.0)
            .gears(11.0, 7.8, 5.8, 4.5, 3.6, 2.95, 2.45),
        // Supercharged Aussie Muscle V8 (LSA / Hellcat style): cammed crossplane V8 + linear blower whine.
        new EngineProfile("Supercharged V8 (LSA)", 8, even(8), new int[]{0, 1, 1, 0, 1, 0, 0, 1},
            new double[]{182, 218}, 0.0032,
            new double[][]{{82, 1.1, 1.05}, {360, 2.0, 0.48}, {1200, 2.8, 0.24}},
            720, 2800, 1800, 2.0, 0.42, 0.24, 1.15, false, true, false, 700, 6600, 1.0)
            .with("Cammed LSA with blower whine", 1.0),
        // Crossplane V8: firing order 1-8-4-3-6-5-7-2, uneven bank sequence gives the burble.
        new EngineProfile("Muscle V8", 8, even(8), new int[]{0, 1, 1, 0, 1, 0, 0, 1},
            new double[]{190, 225}, 0.0030,
            new double[][]{{85, 1.1, 1.0}, {380, 2.0, 0.45}, {1250, 3.0, 0.22}},
            700, 2600, 1600, 1.9, 0.38, 0.22, 1.0, false, 720, 6600, 1.0)
            .with("Lumpy-cam crossplane V8", 1.0),
        // Flat-plane V8: even alternating banks, high-revving scream.
        new EngineProfile("Supercar V8 (flat-plane)", 8, even(8), alternating(8),
            new double[]{360, 395}, 0.0016,
            new double[][]{{150, 1.4, 0.8}, {680, 2.4, 0.6}, {2200, 3.0, 0.35}},
            1300, 4200, 3200, 2.2, 0.12, 0.18, 0.8, false, 1000, 9000, 1.0)
            .with("Ferrari-style flat-plane howl to 9,000", 1.0)
            .gears(3.1, 2.2, 1.7, 1.35, 1.1, 0.92, 0.78),
        // Rotary 13B two-rotor: 2 power pulses per eccentric-shaft rev, peripheral-port rasp, brap idle.
        new EngineProfile("Rotary 13B (2-rotor)", 4, new double[]{0, 180, 360, 540}, new int[]{0, 1, 0, 1},
            new double[]{520, 560}, 0.0026,
            new double[][]{{160, 1.2, 0.9}, {900, 1.6, 0.9}, {2600, 2.2, 0.6}},
            1500, 4800, 3500, 2.9, 0.55, 0.34, 1.8, false, 1000, 9000, 1.0)
            .with("Bridgeport brap-brap rotary, screams to 9,000", 1.0)
            .gears(3.48, 2.02, 1.39, 1.0, 0.72),
        // Flat-six: boxer, alternating banks, metallic induction howl.
        new EngineProfile("Flat-6 GT3", 6, even(6), alternating(6),
            new double[]{330, 350}, 0.0017,
            new double[][]{{135, 1.4, 0.8}, {620, 2.4, 0.7}, {2400, 2.6, 0.5}},
            1400, 4800, 3800, 1.9, 0.10, 0.30, 0.7, false, 900, 9000, 1.0)
            .with("Naturally aspirated boxer six, 9,000 rpm wail", 1.0)
            .gears(3.75, 2.38, 1.72, 1.34, 1.11, 0.96, 0.84),
        // Boxer four with unequal-length headers: uneven pulse arrival = the rumble.
        new EngineProfile("Boxer 4 Rumble (WRX)", 4, new double[]{0, 205, 360, 565}, new int[]{0, 1, 0, 1},
            new double[]{250, 290}, 0.0026,
            new double[][]{{95, 1.2, 1.0}, {430, 2.0, 0.6}, {1400, 3.0, 0.3}},
            850, 2800, 2200, 2.4, 0.26, 0.26, 1.3, true, 850, 7200, 1.0)
            .with("Unequal-length header burble + turbo", 1.0),
        // Inline six: smooth and silky.
        new EngineProfile("Inline-6", 6, even(6), new int[6],
            new double[]{300, 300}, 0.0019,
            new double[][]{{125, 1.3, 0.85}, {540, 2.4, 0.5}, {1750, 3.0, 0.3}},
            1000, 3200, 2400, 1.6, 0.10, 0.16, 0.6, false, 750, 7300, 1.0)
            .with("Silky straight-six", 1.0),
        // 2JZ-style turbo straight six.
        new EngineProfile("2JZ Turbo I6", 6, even(6), new int[6],
            new double[]{290, 290}, 0.0021,
            new double[][]{{120, 1.3, 0.9}, {520, 2.2, 0.6}, {1650, 2.8, 0.4}},
            1000, 3600, 2600, 2.2, 0.14, 0.24, 1.2, true, 850, 7400, 1.0)
            .with("Big single turbo straight-six with BOV", 1.0),
        // Turbo four: rally car, whistle and blow-off valve.
        new EngineProfile("Turbo 4 Rally", 4, even(4), new int[4],
            new double[]{280, 280}, 0.0022,
            new double[][]{{105, 1.2, 1.0}, {470, 2.0, 0.6}, {1500, 3.0, 0.3}},
            900, 3000, 2200, 2.5, 0.22, 0.24, 1.3, true, 900, 7600, 1.0)
            .with("Synth rally four with anti-lag crackle", 1.0),
        // Twin-turbo V6.
        new EngineProfile("Twin-Turbo V6", 6, even(6), alternating(6),
            new double[]{300, 330}, 0.0020,
            new double[][]{{115, 1.3, 0.9}, {560, 2.2, 0.55}, {1900, 2.8, 0.35}},
            1000, 3400, 2600, 2.1, 0.12, 0.22, 1.0, true, 800, 7100, 1.0)
            .with("GT-R style twin-turbo V6", 1.0),
        // V12: smooth GT howl.
        new EngineProfile("V12 GT", 12, even(12), alternating(12),
            new double[]{430, 455}, 0.0013,
            new double[][]{{190, 1.5, 0.7}, {880, 2.5, 0.6}, {2700, 3.0, 0.4}},
            1500, 4200, 3400, 1.8, 0.08, 0.14, 0.6, false, 900, 8600, 1.0)
            .with("Smooth V12 grand tourer", 1.0),
    };


    /** Per-engine loudness so every engine plays at the same perceived level (-14 LUFS on the demo drive,
     *  measured offline with tools/ harness renders).  Same order as ALL. */
    private static final double[] LOUDNESS = {
        0.56,
        0.532,
        0.516,
        0.499,
        0.519,
        0.506,
        0.621,
        2.038,
        2.213,
        1.616,
        1.034,
        1.512,
        1.097,
        1.455,
        1.364,
        0.907,
        1.434,
        1.904
    };

    static {
        for (int i = 0; i < ALL.length && i < LOUDNESS.length; i++) ALL[i].loudness = LOUDNESS[i];
    }

    public static int indexOf(String name) {
        for (int i = 0; i < ALL.length; i++) if (ALL[i].name.equals(name)) return i;
        return -1;
    }
}
