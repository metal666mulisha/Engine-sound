package com.tyson.enginesound;

/**
 * Fuses GPS speed (accurate but ~1 Hz) with the accelerometer (fast but drifts).
 * The phone can sit in any orientation: the forward direction of the car is
 * learnt automatically by matching accelerometer readings to GPS speed changes.
 */
public final class MotionEstimator {
    private final double[] gravity = {0, 0, 9.81};
    private final double[] fwdAcc = new double[3];   // learnt forward direction (unnormalised)
    private final double[] hSum = new double[3];     // horizontal accel summed since last fix
    private int hCount;
    private double confidence;

    private double speed;          // m/s, fused
    private double accel;          // m/s^2 forward, smoothed
    private double gpsDvdt;        // fallback acceleration from GPS
    private long lastSensorNs, lastGpsNs;
    private double lastGpsSpeed = -1;
    private boolean gpsOk;

    public synchronized void onGravity(float[] g) {
        gravity[0] = g[0]; gravity[1] = g[1]; gravity[2] = g[2];
    }

    /** Linear acceleration (gravity removed) in phone coordinates. */
    public synchronized void onLinearAccel(float[] a, long timeNs) {
        double g2 = dot(gravity, gravity);
        if (g2 < 1) return;
        double up = (a[0] * gravity[0] + a[1] * gravity[1] + a[2] * gravity[2]) / g2;
        double hx = a[0] - up * gravity[0];
        double hy = a[1] - up * gravity[1];
        double hz = a[2] - up * gravity[2];
        hSum[0] += hx; hSum[1] += hy; hSum[2] += hz; hCount++;

        double dt = lastSensorNs == 0 ? 0 : (timeNs - lastSensorNs) / 1e9;
        lastSensorNs = timeNs;
        if (dt <= 0 || dt > 0.2) return;

        double raw;
        if (isCalibrated()) {
            double n = Math.sqrt(dot(fwdAcc, fwdAcc));
            raw = (hx * fwdAcc[0] + hy * fwdAcc[1] + hz * fwdAcc[2]) / n;
            // clamp road-bump spikes without slowing down real acceleration
            if (raw > 14.0) raw = 14.0;
            else if (raw < -14.0) raw = -14.0;
        } else {
            raw = gpsDvdt;
        }
        // Fast attack (25 ms) so throttle push responds immediately, smooth release (55 ms) to damp road chatter
        double tau = Math.abs(raw) > Math.abs(accel) ? 0.025 : 0.055;
        double k = 1 - Math.exp(-dt / tau);
        accel += (raw - accel) * k;

        if (isCalibrated() && gpsOk) {
            speed += accel * dt;
            if (speed < 0) speed = 0;
        }
        // GPS lost for a while: don't let the integration run away
        if (lastGpsNs != 0 && (timeNs - lastGpsNs) / 1e9 > 4) {
            gpsOk = false;
        }
    }

    public synchronized void onGps(double gpsSpeed, long timeNs) {
        double dt = lastGpsNs == 0 ? 0 : (timeNs - lastGpsNs) / 1e9;
        if (lastGpsSpeed >= 0 && dt > 0.3 && dt < 3.0) {
            double dvdt = (gpsSpeed - lastGpsSpeed) / dt;
            gpsDvdt = dvdt;
            if (Math.abs(dvdt) > 0.45 && hCount > 5) {
                double sign = Math.signum(dvdt);
                double w = Math.min(3.5, Math.abs(dvdt));
                double decay = isCalibrated() ? 0.94 : 0.90;
                for (int i = 0; i < 3; i++) {
                    fwdAcc[i] = fwdAcc[i] * decay + sign * w * hSum[i] / hCount;
                }
                confidence = Math.min(50, confidence * decay + w);
            }
        }
        hSum[0] = hSum[1] = hSum[2] = 0; hCount = 0;
        lastGpsSpeed = gpsSpeed;
        lastGpsNs = timeNs;
        gpsOk = true;

        if (!isCalibrated()) {
            speed = gpsSpeed;
        } else {
            // GPS speed lags reality by ~0.3 s; project forward with live accel so speed never jumps backward
            double leadSpeed = Math.max(0, gpsSpeed + accel * 0.30);
            double blend = Math.abs(accel) > 0.6 ? 0.25 : 0.55;
            speed += (leadSpeed - speed) * blend;
            if (gpsSpeed < 0.4 && Math.abs(accel) < 0.35) speed = 0;
        }
    }

    public synchronized boolean isCalibrated() { return confidence > 2.2; }
    public synchronized boolean hasGps() { return gpsOk; }
    public synchronized double getSpeed() { return speed; }
    public synchronized double getAccel() { return accel; }

    public synchronized void reset() {
        speed = accel = gpsDvdt = confidence = 0;
        fwdAcc[0] = fwdAcc[1] = fwdAcc[2] = 0;
        hSum[0] = hSum[1] = hSum[2] = 0; hCount = 0;
        lastSensorNs = lastGpsNs = 0; lastGpsSpeed = -1; gpsOk = false;
    }

    private static double dot(double[] a, double[] b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
}
