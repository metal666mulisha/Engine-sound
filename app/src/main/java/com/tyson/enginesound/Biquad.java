package com.tyson.enginesound;

/** RBJ biquad filter (bandpass / lowpass / highpass / shelves / peaking). */
public final class Biquad {
    private double b0, b1, b2, a1, a2;
    private double x1, x2, y1, y2;

    public void bandpass(double sr, double freq, double q) {
        freq = clampFreq(sr, freq);
        double w = 2 * Math.PI * freq / sr;
        double alpha = Math.sin(w) / (2 * q);
        double cos = Math.cos(w);
        double a0 = 1 + alpha;
        b0 = alpha / a0;
        b1 = 0;
        b2 = -alpha / a0;
        a1 = -2 * cos / a0;
        a2 = (1 - alpha) / a0;
    }

    public void lowpass(double sr, double freq, double q) {
        freq = clampFreq(sr, freq);
        double w = 2 * Math.PI * freq / sr;
        double alpha = Math.sin(w) / (2 * q);
        double cos = Math.cos(w);
        double a0 = 1 + alpha;
        b0 = (1 - cos) / 2 / a0;
        b1 = (1 - cos) / a0;
        b2 = (1 - cos) / 2 / a0;
        a1 = -2 * cos / a0;
        a2 = (1 - alpha) / a0;
    }

    public void highpass(double sr, double freq, double q) {
        freq = clampFreq(sr, freq);
        double w = 2 * Math.PI * freq / sr;
        double alpha = Math.sin(w) / (2 * q);
        double cos = Math.cos(w);
        double a0 = 1 + alpha;
        b0 = (1 + cos) / 2 / a0;
        b1 = -(1 + cos) / a0;
        b2 = (1 + cos) / 2 / a0;
        a1 = -2 * cos / a0;
        a2 = (1 - alpha) / a0;
    }

    public void lowShelf(double sr, double freq, double gainDb) {
        freq = clampFreq(sr, freq);
        double a = Math.pow(10, gainDb / 40.0);
        double w = 2 * Math.PI * freq / sr;
        double cos = Math.cos(w);
        double sin = Math.sin(w);
        double s = Math.sqrt(a) * sin; // Q = 0.7071 shelf slope
        double a0 = (a + 1) + (a - 1) * cos + 2 * s;
        b0 = a * ((a + 1) - (a - 1) * cos + 2 * s) / a0;
        b1 = 2 * a * ((a - 1) - (a + 1) * cos) / a0;
        b2 = a * ((a + 1) - (a - 1) * cos - 2 * s) / a0;
        a1 = -2 * ((a - 1) + (a + 1) * cos) / a0;
        a2 = ((a + 1) + (a - 1) * cos - 2 * s) / a0;
    }

    public void highShelf(double sr, double freq, double gainDb) {
        freq = clampFreq(sr, freq);
        double a = Math.pow(10, gainDb / 40.0);
        double w = 2 * Math.PI * freq / sr;
        double cos = Math.cos(w);
        double sin = Math.sin(w);
        double s = Math.sqrt(a) * sin; // Q = 0.7071 shelf slope
        double a0 = (a + 1) - (a - 1) * cos + 2 * s;
        b0 = a * ((a + 1) + (a - 1) * cos + 2 * s) / a0;
        b1 = -2 * a * ((a - 1) + (a + 1) * cos) / a0;
        b2 = a * ((a + 1) + (a - 1) * cos - 2 * s) / a0;
        a1 = 2 * ((a - 1) - (a + 1) * cos) / a0;
        a2 = ((a + 1) - (a - 1) * cos - 2 * s) / a0;
    }

    public void peaking(double sr, double freq, double q, double gainDb) {
        freq = clampFreq(sr, freq);
        double a = Math.pow(10, gainDb / 40.0);
        double w = 2 * Math.PI * freq / sr;
        double cos = Math.cos(w);
        double alpha = Math.sin(w) / (2 * q);
        double a0 = 1 + alpha / a;
        b0 = (1 + alpha * a) / a0;
        b1 = -2 * cos / a0;
        b2 = (1 - alpha * a) / a0;
        a1 = -2 * cos / a0;
        a2 = (1 - alpha / a) / a0;
    }

    private static double clampFreq(double sr, double f) {
        return Math.max(10, Math.min(f, sr * 0.45));
    }

    public double process(double x) {
        double y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
        x2 = x1; x1 = x;
        y2 = y1; y1 = y;
        if (Double.isNaN(y) || Double.isInfinite(y)) { reset(); return 0; }
        return y;
    }

    public void reset() { x1 = x2 = y1 = y2 = 0; }
}
