package com.tyson.enginesound;

/** Shared state between the screen and the background service. */
public final class Live {
    // settings (written by the screen)
    public static volatile int profileIndex = 0;
    public static volatile double volume = 0.8;
    public static volatile double fullAccel = 3.5;   // m/s^2 that counts as full throttle
    public static volatile double rev = 0;           // REV button 0..1
    public static volatile long demoStartMs = 0;     // 0 = demo off

    // status (written by the service)
    public static volatile boolean running = false;
    public static volatile double speedKmh = 0;
    public static volatile double accel = 0;
    public static volatile double rpm = 0;
    public static volatile int gear = 0;
    public static volatile double load = 0;
    public static volatile boolean gps = false;
    public static volatile boolean calibrated = false;
    public static volatile boolean muted = false;
    public static volatile int audioLatencyMs = 0;
}
