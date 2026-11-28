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
    private boolean limiterCut;

    public Drivetrain(EngineProfile profile) { setProfile(profile); }

    public void setProfile(EngineProfile profile) {
        p = profile;
        rpm = p.idleRpm;
        gear = 0;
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

        boolean stopped = speed < 0.8 && accel < 0.5;
        if (stopped) {
            gear = 0;
            shiftTimer = 0;
            targetRpm = idle + rev * (red - idle);
            if (rev > 0.02) targetLoad = 0.2 + 0.8 * rev;
            else targetLoad = rpm > idle + 600 ? -0.7 : 0.0;   // falling revs crackle
            double up = 9000 * dt, down = 5500 * dt;
            rpm += clamp(targetRpm - rpm, -down, up);
        } else {
            if (gear == 0) gear = 1;

            if (accel < -0.3) targetLoad = -clamp(-accel / 3.0, 0.15, 1);
            else targetLoad = 0.12 + 0.88 * throttle;

            double upRpm = lerp(2600, red - 250, throttle);
            double downRpm = lerp(1550, red * 0.45, throttle);

            if (shiftTimer <= 0 && cooldown <= 0) {
                if (gear < RATIOS.length && wheelRpm(gear, speed) > upRpm) {
                    gear++; shiftTimer = 0.16 + 0.1 * (1 - throttle); cooldown = 0.7;
                } else if (gear > 1 && wheelRpm(gear, speed) < downRpm) {
                    gear--; shiftTimer = 0.12; cooldown = 0.7;
                } else if (gear > 1 && throttle > 0.75 && wheelRpm(gear - 1, speed) < red * 0.82) {
                    gear--; shiftTimer = 0.12; cooldown = 1.0;   // kickdown
                }
            }

            targetRpm = wheelRpm(gear, speed);
            if (gear == 1 && speed < 9) {
                // clutch slip on launch
                double slip = idle + throttle * 2800 * (1 - speed / 9);
                targetRpm = Math.max(targetRpm, slip);
            }
            targetRpm = Math.max(targetRpm, idle);

            if (shiftTimer > 0) {
                shiftTimer -= dt;
                targetLoad = Math.min(targetLoad, -0.25);   // ignition cut during shift
                rpm += clamp(targetRpm - rpm, -14000 * dt, 14000 * dt);
            } else {
                rpm += clamp(targetRpm - rpm, -8000 * dt, 12000 * dt);
            }
        }

        // rev limiter bounce
        if (rpm >= red) {
            limiterTimer += dt;
            if (limiterTimer > 0.06) { limiterTimer = 0; limiterCut = !limiterCut; }
            rpm = limiterCut ? red - 250 : red;
            if (limiterCut) targetLoad = -0.4;
        } else {
            limiterCut = false;
        }
        rpm = Math.max(rpm, idle * 0.9);
        load = targetLoad;
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
}
