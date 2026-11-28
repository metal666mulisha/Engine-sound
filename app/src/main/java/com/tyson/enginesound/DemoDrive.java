package com.tyson.enginesound;

/** Scripted drive used by the Demo button so the sound can be tried at home. */
public final class DemoDrive {
    public static final double LENGTH = 34.0;

    /** Returns {speed m/s, accel m/s^2, rev 0..1} at time t seconds. */
    public static double[] at(double t) {
        if (t < 4.0) {
            // idle with two revs in neutral
            double rev = 0;
            if (t > 1.0 && t < 1.5) rev = 0.6;
            if (t > 2.4 && t < 3.0) rev = 1.0;
            return new double[]{0, 0, rev};
        }
        double tt = t - 4.0;
        // full-throttle launch for 9 s
        if (tt < 9.0) {
            double a = 4.2 - tt * 0.18;
            double v = 4.2 * tt - 0.09 * tt * tt;
            return new double[]{v, a, 0};
        }
        double v1 = 4.2 * 9 - 0.09 * 81;          // ~30.5 m/s (110 km/h)
        tt -= 9.0;
        if (tt < 5.0) return new double[]{v1, 0.0, 0};                 // cruise
        tt -= 5.0;
        if (tt < 5.0) return new double[]{v1 - 2.5 * tt, -2.5, 0};     // lift off / brake
        double v2 = v1 - 12.5;
        tt -= 5.0;
        if (tt < 4.0) return new double[]{v2 + 2.0 * tt, 2.0, 0};      // half-throttle overtake
        double v3 = v2 + 8.0;
        tt -= 4.0;
        double dec = 3.5;
        double v = v3 - dec * tt;
        if (v > 0) return new double[]{v, -dec, 0};                   // brake to a stop
        return new double[]{0, 0, 0};
    }
}
