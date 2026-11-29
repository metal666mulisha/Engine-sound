package com.tyson.enginesound;

/**
 * Virtual petrol drivetrain: turns real speed + acceleration into engine rpm,
 * gear and throttle load, with an automatic 6-speed, kickdown and rev limiter.
 */
public final class Drivetrain {
    private static final double[] RATIOS = {3.5, 2.2, 1.55, 1.2, 0.95, 0.78};
    // 7-speed close-ratio F1 gearbox scaled for road speeds: 1st hits 19k at ~60 km/h, 2nd ~85, 3rd ~115
    private static final double[] F1_RATIOS = {11.0, 7.8, 5.8, 4.5, 3.6, 2.95, 2.45};
    private static final double FINAL = 3.6;
    private static final double WHEEL_R = 0.33;
    private static final double K = FINAL * 60 / (2 * Math.PI * WHEEL_R);

    private EngineProfile p;
    public double rpm;
    public double load;
    public int gear;          // 0 = neutral
    private double shiftTimer, cooldown, limiterTimer;
    private boolean shiftIsDown, limiterCut;
    private double pendingShiftPop;

    public Drivetrain(EngineProfile profile) { setProfile(profile); }

    public void setProfile(EngineProfile profile) {
        p = profile;
        rpm = p.idleRpm;
        gear = 0;
        shiftTimer = 0;
        shiftIsDown = false;
        pendingShiftPop = 0;
    }

    /** Returns >0 once when an upshift ignition-cut pop should fire. */
    public double consumeShiftPop() {
        double v = pendingShiftPop;
        pendingShiftPop = 0;
        return v;
    }

    private double[] ratios() { return p.f1 ? F1_RATIOS : RATIOS; }
    private double wheelRpm(int g, double speed) {
        double[] r = ratios();
        int idx = Math.max(0, Math.min(r.length - 1, g - 1));
        return speed * r[idx] * K;
    }

    /**
     * @param dt         seconds since last update
     * @param speed      vehicle speed m/s
     * @param accel      forward acceleration m/s^2 (negative = slowing)
     * @param fullAccel  acceleration that counts as full throttle (sensitivity)
     * @param rev        0..1 manual rev input (used when stopped)
     */
    public void update(double dt, double speed, double accel, double fullAccel, double rev) {
        double idle = p.idleRpm, red = p.redline;
        boolean f1 = p.f1;
        double[] r = ratios();
        cooldown = Math.max(0, cooldown - dt);
        double throttle = clamp(accel / fullAccel, 0, 1);
        double targetRpm;
        double targetLoad;

        boolean stopped = speed < 0.5 && accel < 0.20;
        if (stopped) {
            gear = 0;
            shiftTimer = 0;
            shiftIsDown = false;
            targetRpm = idle + rev * (red - idle);
            if (rev > 0.02) targetLoad = 0.35 + 0.65 * rev;
            else targetLoad = rpm > idle + (f1 ? 1200 : 500) ? -0.80 : 0.0;   // falling revs crackle
            double up = (f1 ? 58000 : 22000) * dt;
            double down = (f1 ? 36000 : 8000) * dt;
            rpm += clamp(targetRpm - rpm, -down, up);
        } else {
            if (gear == 0) gear = 1;
            if (gear > r.length) gear = r.length;

            if (accel < -0.22) targetLoad = -clamp(-accel / 2.6, 0.18, 1);
            else targetLoad = 0.14 + 0.86 * throttle;

            // Predictive speed lead (+140 ms under acceleration) cancels pipeline/Bluetooth lag
            double predSpeed = Math.max(0, speed + Math.max(0, accel) * 0.14);

            double upRpm = f1 ? lerp(10200, red - 350, throttle) : lerp(2550, red - 200, throttle);
            double downRpm = f1 ? lerp(7600, red * 0.62, throttle) : lerp(1550, red * 0.48, throttle);

            boolean urgentKickdown = throttle > 0.85 && gear > 1 && wheelRpm(gear - 1, predSpeed) < red * 0.88;
            if (shiftTimer <= 0 && (cooldown <= 0 || urgentKickdown)) {
                if (gear < r.length && wheelRpm(gear, predSpeed) > upRpm) {
                    gear++;
                    shiftIsDown = false;
                    shiftTimer = f1 ? 0.038 : (0.10 + 0.07 * (1 - throttle));
                    cooldown = f1 ? 0.28 : 0.50;
                    if (throttle > 0.30) pendingShiftPop = 0.65 + 0.35 * throttle;
                } else if (gear > 1 && wheelRpm(gear, predSpeed) < downRpm) {
                    gear--;
                    shiftIsDown = true;
                    shiftTimer = f1 ? 0.065 : 0.10;
                    cooldown = f1 ? 0.24 : 0.50;
                } else if (gear > 1 && throttle > 0.58 && wheelRpm(gear - 1, predSpeed) < red * 0.88) {
                    gear--;
                    shiftIsDown = true;
                    shiftTimer = f1 ? 0.065 : 0.10;
                    cooldown = f1 ? 0.35 : 0.70;
                }
            }

            targetRpm = wheelRpm(gear, predSpeed);
            // Torque-converter / clutch flash: instant RPM surge the moment you press the pedal
            double converterFlash = throttle * lerp(f1 ? 2200 : 750, f1 ? 650 : 220, clamp(speed / 25.0, 0, 1));
            targetRpm += converterFlash;

            if (gear == 1 && speed < 10) {
                // launch clutch slip for immediate off-the-line roar
                double slip = idle + throttle * (f1 ? 7500 : 3200) * (1 - speed / 10);
                targetRpm = Math.max(targetRpm, slip);
            }
            targetRpm = Math.max(targetRpm, idle);

            if (shiftTimer > 0) {
                shiftTimer -= dt;
                if (shiftIsDown) {
                    // pneumatic rev-match throttle blip on downshift
                    targetLoad = Math.max(targetLoad, f1 ? 0.94 : 0.80);
                    rpm += clamp(targetRpm - rpm, -(f1 ? 35000 : 14000) * dt, (f1 ? 65000 : 26000) * dt);
                } else {
                    // razor-sharp ignition cut on upshift
                    targetLoad = Math.min(targetLoad, f1 ? -0.75 : -0.60);
                    rpm += clamp(targetRpm - rpm, -(f1 ? 65000 : 20000) * dt, (f1 ? 45000 : 16000) * dt);
                }
            } else {
                rpm += clamp(targetRpm - rpm, -(f1 ? 34000 : 11000) * dt, (f1 ? 52000 : 20000) * dt);
            }
        }

        // rev limiter bounce (razor-sharp 22 Hz F1 cut vs classic street bounce)
        if (rpm >= red) {
            limiterTimer += dt;
            double limPeriod = f1 ? 0.022 : 0.055;
            if (limiterTimer > limPeriod) { limiterTimer = 0; limiterCut = !limiterCut; }
            rpm = limiterCut ? red - (f1 ? 420 : 260) : red;
            if (limiterCut) targetLoad = f1 ? -0.75 : -0.5;
        } else {
            limiterCut = false;
        }
        rpm = Math.max(rpm, idle * 0.9);
        load = targetLoad;
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
}
