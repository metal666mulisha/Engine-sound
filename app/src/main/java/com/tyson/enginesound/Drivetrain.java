package com.tyson.enginesound;

/**
 * Virtual petrol drivetrain: turns real speed + throttle into engine rpm, gear and
 * load.  Automatic (with kickdown) or manual/paddle-shift, launch clutch slip,
 * rev-matched downshift blips, ignition-cut upshifts and a rev limiter.
 */
public final class Drivetrain {
    private static final double[] DEFAULT_RATIOS = {3.5, 2.2, 1.55, 1.2, 0.95, 0.78};
    private static final double FINAL = 3.6;
    private static final double WHEEL_R = 0.33;
    private static final double K = FINAL * 60 / (2 * Math.PI * WHEEL_R);

    private EngineProfile p;
    private double[] r = DEFAULT_RATIOS;
    public double rpm;
    public double load;
    public int gear;          // 0 = neutral
    public boolean manual;
    public double leadSec = 0.14;   // predictive speed lead to hide output latency
    private double shiftTimer, cooldown, limiterTimer;
    private boolean shiftIsDown, limiterCut;
    private double pendingShiftPop;
    private int pendingShift;
    public boolean limiterHit;     // true while bouncing off the limiter (for the shift light)

    public Drivetrain(EngineProfile profile) { setProfile(profile); }

    public void setProfile(EngineProfile profile) {
        p = profile;
        r = p.ratios != null ? p.ratios : DEFAULT_RATIOS;
        rpm = p.idleRpm;
        gear = 0;
        shiftTimer = 0;
        shiftIsDown = false;
        pendingShiftPop = 0;
        pendingShift = 0;
    }

    public int gearCount() { return r.length; }

    /** Manual mode: +1 = upshift, -1 = downshift.  Applied on the next update. */
    public void requestShift(int dir) { pendingShift += dir; }

    /** Returns >0 once when an upshift ignition-cut pop should fire. */
    public double consumeShiftPop() {
        double v = pendingShiftPop;
        pendingShiftPop = 0;
        return v;
    }

    private double wheelRpm(int g, double speed) {
        int idx = Math.max(0, Math.min(r.length - 1, g - 1));
        return speed * r[idx] * K;
    }

    /**
     * @param dt         seconds since last update
     * @param speed      vehicle speed m/s
     * @param accel      forward acceleration m/s^2 (negative = slowing)
     * @param throttle   0..1 pedal (from the accelerometer or the car's pedal sensor)
     * @param regen      0..1 deceleration / regen amount when off the pedal (0 = cruising)
     * @param rev        0..1 manual rev input (used when stopped)
     */
    public void update(double dt, double speed, double accel, double throttle, double regen, double rev) {
        double idle = p.idleRpm, red = p.redline;
        boolean f1 = p.f1;
        double span = red - idle;
        cooldown = Math.max(0, cooldown - dt);
        throttle = clamp(throttle, 0, 1);
        double targetRpm;
        double targetLoad;

        boolean stopped = speed < 0.5 && throttle < 0.06 || speed < 0.3;
        if (stopped) {
            gear = manual && gear > 0 ? 1 : 0;
            pendingShift = 0;
            shiftTimer = 0;
            shiftIsDown = false;
            double revIn = Math.max(rev, speed < 0.3 ? throttle : 0);
            targetRpm = idle + revIn * span;
            if (revIn > 0.02) targetLoad = 0.35 + 0.65 * revIn;
            else targetLoad = rpm > idle + span * 0.08 ? -0.80 : 0.0;   // falling revs crackle
            double up = span * (f1 ? 3.2 : 4.2) * dt;
            double down = span * (f1 ? 2.0 : 1.5) * dt;
            rpm += clamp(targetRpm - rpm, -down, up);
        } else {
            if (gear == 0) gear = 1;
            if (gear > r.length) gear = r.length;

            if (throttle < 0.04 && regen > 0.05) targetLoad = -clamp(regen, 0.18, 1);  // overrun
            else targetLoad = 0.14 + 0.86 * throttle;                                 // cruise .. full

            // predict the speed a moment ahead so the sound lines up after Bluetooth delay
            double predSpeed = Math.max(0, speed + Math.max(0, accel) * leadSec);

            if (manual) {
                if (pendingShift != 0 && shiftTimer <= 0) {
                    int dir = pendingShift > 0 ? 1 : -1;
                    pendingShift -= dir;
                    int ng = gear + dir;
                    if (ng >= 1 && ng <= r.length && (dir > 0 || wheelRpm(ng, predSpeed) < red * 1.02)) {
                        gear = ng;
                        shiftIsDown = dir < 0;
                        shiftTimer = dir > 0 ? (f1 ? 0.038 : 0.09) : (f1 ? 0.065 : 0.12);
                        if (dir > 0 && throttle > 0.25) pendingShiftPop = 0.65 + 0.35 * throttle;
                    }
                }
                // stall protection: drop a gear automatically when lugging
                if (shiftTimer <= 0 && gear > 1 && wheelRpm(gear, predSpeed) < idle * 1.05
                        && wheelRpm(gear - 1, predSpeed) < red * 0.9) {
                    gear--;
                    shiftIsDown = true;
                    shiftTimer = 0.12;
                }
            } else {
                double upRpm = f1 ? lerp(idle + span * 0.40, red - 350, throttle) : lerp(idle + span * 0.30, red - 200, throttle);
                double downRpm = f1 ? lerp(idle + span * 0.22, red * 0.62, throttle) : lerp(idle + span * 0.13, red * 0.48, throttle);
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
            }

            targetRpm = wheelRpm(gear, predSpeed);
            // torque-converter / clutch flash: rpm surge the moment you press the pedal
            double flash = throttle * lerp(span * (f1 ? 0.15 : 0.13), span * (f1 ? 0.045 : 0.04), clamp(speed / 25.0, 0, 1));
            targetRpm += flash;

            if (gear == 1 && speed < 10) {
                // launch clutch slip for an immediate off-the-line roar
                double slip = idle + throttle * span * (f1 ? 0.5 : 0.55) * (1 - speed / 10);
                targetRpm = Math.max(targetRpm, slip);
            }
            targetRpm = Math.max(targetRpm, idle);

            double rate = span * (f1 ? 3.0 : 3.4);
            if (shiftTimer > 0) {
                shiftTimer -= dt;
                if (shiftIsDown) {
                    targetLoad = Math.max(targetLoad, f1 ? 0.94 : 0.80);   // rev-match blip
                    rpm += clamp(targetRpm - rpm, -rate * 0.6 * dt, rate * 1.3 * dt);
                } else {
                    targetLoad = Math.min(targetLoad, f1 ? -0.75 : -0.60); // ignition cut
                    rpm += clamp(targetRpm - rpm, -rate * 1.0 * dt, rate * 0.8 * dt);
                }
            } else {
                rpm += clamp(targetRpm - rpm, -rate * 0.55 * dt, rate * dt);
            }
        }

        // rev limiter bounce
        limiterHit = false;
        if (rpm >= red) {
            limiterHit = true;
            limiterTimer += dt;
            double limPeriod = f1 ? 0.022 : 0.055;
            if (limiterTimer > limPeriod) { limiterTimer = 0; limiterCut = !limiterCut; }
            rpm = limiterCut ? red - span * (f1 ? 0.025 : 0.05) : red;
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
