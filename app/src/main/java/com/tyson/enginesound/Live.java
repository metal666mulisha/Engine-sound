package com.tyson.enginesound;

import java.util.concurrent.atomic.AtomicInteger;

/** Shared state between the screen and the background service. */
public final class Live {
    // settings (written by the screen, persisted in SharedPreferences by MainActivity)
    public static volatile int profileIndex = 0;
    public static volatile double volume = 0.8;
    public static volatile double fullAccel = 3.5;   // m/s^2 that counts as full throttle
    public static volatile double rev = 0;           // REV button 0..1
    public static volatile long demoStartMs = 0;     // 0 = demo off
    public static volatile boolean manual = false;   // manual gearbox (paddles / steering wheel)
    public static volatile int perspective = MasterBus.PERSPECTIVE_EXHAUST;
    public static volatile double bassDb = 3.0;
    public static volatile double trebleDb = 0.0;
    public static volatile boolean mixWithMusic = false;
    public static volatile boolean latencyComp = true;
    public static volatile boolean useObd = false;
    public static volatile String obdAddress = null;
    public static volatile String obdName = null;
    public static final AtomicInteger shiftRequests = new AtomicInteger();

    // status (written by the service)
    public static volatile boolean running = false;
    public static volatile double speedKmh = 0;
    public static volatile double accel = 0;
    public static volatile double rpm = 0;
    public static volatile int gear = 0;
    public static volatile boolean manualActive = false;
    public static volatile double load = 0;
    public static volatile double throttle = 0;
    public static volatile boolean limiter = false;
    public static volatile boolean gps = false;
    public static volatile boolean calibrated = false;
    public static volatile boolean muted = false;
    public static volatile boolean paused = false;     // paused from the car's play/pause button
    public static volatile int audioLatencyMs = 0;     // measured, includes Bluetooth
    public static volatile boolean bluetoothOut = false;
    public static volatile boolean wiredOut = false;   // speaker plugged into the phone
    public static volatile String obdStatus = "";
    public static volatile boolean obdLive = false;

    /** Paddle / steering-wheel shift.  +1 up, -1 down. */
    public static void shift(int dir) { shiftRequests.addAndGet(dir); }
}
