package com.tyson.enginesound;

/**
 * Virtual petrol drivetrain: turns real speed + acceleration into engine rpm,
 * gear and throttle load, with an automatic 6-speed, kickdown and rev limiter.
 */
public final class Drivetrain {
    private static final double[] RATIOS = {3.5, 2.2, 1.55, 1.2, 0.95, 0.78};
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

    private double wheelRpm(int g, double speed) { return speed * RATIOS[g - 1] * K; }

    /**
     * @param dt         seconds since last update
     * @param speed      vehicle speed m/s
     * @param accel      forward acceleration m/s^2 (negative = slowing)
     * @param fullAccel  acceleration that counts as full throttle (sensitivity)
     * @param rev        0..1 manual rev input (used when stopped)
     */
    public void update(double dt, double speed, double accel, double fullAccel, double rev) {
        double idle = p.idleRpm, red = p.redline;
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
            else targetLoad = rpm > idle + 500 ? -0.80 : 0.0;   // falling revs crackle
            double up = 22000 * dt, down = 8000 * dt;
            rpm += clamp(targetRpm - rpm, -down, up);
        } else {
            if (gear == 0) gear = 1;

            if (accel < -0.22) targetLoad = -clamp(-accel / 2.6, 0.18, 1);
            else targetLoad = 0.14 + 0.86 * throttle;

            // Predictive speed lead (+140 ms under acceleration) cancels pipeline/Bluetooth lag
            double predSpeed = Math.max(0, speed + Math.max(0, accel) * 0.14);

            double upRpm = lerp(2550, red - 200, throttle);
            double downRpm = lerp(1550, red * 0.48, throttle);

            boolean urgentKickdown = throttle > 0.85 && gear > 1 && wheelRpm(gear - 1, predSpeed) < red * 0.86;
            if (shiftTimer <= 0 && (cooldown <= 0 || urgentKickdown)) {
                if (gear < RATIOS.length && wheelRpm(gear, predSpeed) > upRpm) {
                    gear++;
                    shiftIsDown = false;
                    shiftTimer = 0.10 + 0.07 * (1 - throttle);
                    cooldown = 0.50;
                    if (throttle > 0.35) pendingShiftPop = 0.60 + 0.40 * throttle;
                } else if (gear > 1 && wheelRpm(gear, predSpeed) < downRpm) {
                    gear--;
                    shiftIsDown = true;
                    shiftTimer = 0.10;
                    cooldown = 0.50;
                } else if (gear > 1 && throttle > 0.58 && wheelRpm(gear - 1, predSpeed) < red * 0.86) {
                    gear--;
                    shiftIsDown = true;
                    shiftTimer = 0.10;
                    cooldown = 0.70;   // snappy kickdown
                }
            }

            targetRpm = wheelRpm(gear, predSpeed);
            // Torque-converter flash: instant RPM surge the moment you press the pedal at any speed
            double converterFlash = throttle * lerp(750, 220, clamp(speed / 25.0, 0, 1));
            targetRpm += converterFlash;

            if (gear == 1 && speed < 10) {
                // launch converter stall for immediate off-the-line roar
                double slip = idle + throttle * 3200 * (1 - speed / 10);
                targetRpm = Math.max(targetRpm, slip);
            }
            targetRpm = Math.max(targetRpm, idle);

            if (shiftTimer > 0) {
                shiftTimer -= dt;
                if (shiftIsDown) {
                    // crisp rev-match throttle blip on downshift
                    targetLoad = Math.max(targetLoad, 0.80);
                    rpm += clamp(targetRpm - rpm, -14000 * dt, 26000 * dt);
                } else {
                    // crisp ignition cut on upshift
                    targetLoad = Math.min(targetLoad, -0.60);
                    rpm += clamp(targetRpm - rpm, -20000 * dt, 16000 * dt);
                }
            } else {
                rpm += clamp(targetRpm - rpm, -11000 * dt, 20000 * dt);
            }
        }

        // rev limiter bounce
        if (rpm >= red) {
            limiterTimer += dt;
            if (limiterTimer > 0.055) { limiterTimer = 0; limiterCut = !limiterCut; }
            rpm = limiterCut ? red - 260 : red;
            if (limiterCut) targetLoad = -0.5;
        } else {
            limiterCut = false;
        }
        rpm = Math.max(rpm, idle * 0.9);
        load = targetLoad;
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
}
