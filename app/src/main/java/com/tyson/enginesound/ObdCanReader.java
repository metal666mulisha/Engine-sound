package com.tyson.enginesound;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Listens (read-only) to the Tesla Model 3 / Y vehicle CAN bus through a Bluetooth
 * ELM327 / OBDLink adapter plugged into the car's diagnostic port, and pulls out the
 * accelerator pedal position, speed, gear and motor torque.  The pedal is what makes
 * the engine respond instantly: it moves before the car has even started to accelerate.
 *
 * Nothing is ever sent onto the car's bus: the adapter is put in silent monitor mode.
 * Signals (VehicleBus, from the community Model 3 DBC):
 *   0x118 DI_accelPedalPos 32|8 x0.4 %, DI_gear 21|3 (1 P, 2 R, 3 N, 4 D), DI_brakePedalState 19|2
 *   0x257 DI_vehicleSpeed 12|12 x0.08 -40 km/h
 *   0x108 DIR_torqueActual 27|13 signed x2 Nm
 */
public final class ObdCanReader implements Runnable {
    private static final String TAG = "ObdCan";
    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    public static final int GEAR_P = 1, GEAR_R = 2, GEAR_N = 3, GEAR_D = 4;

    private final String address;
    private volatile boolean running = true;
    private Thread thread;
    private BluetoothSocket socket;
    private InputStream in;
    private OutputStream out;

    // latest values
    private volatile double pedal = 0;          // 0..1
    private volatile double speedKph = -1;      // -1 = never seen
    private volatile double torqueNm = 0;
    private volatile int gear = 0;
    private volatile boolean brake = false;
    private volatile long lastPedalMs = 0, lastSpeedMs = 0, lastTorqueMs = 0;
    private volatile int frames;

    public ObdCanReader(String address) { this.address = address; }

    public void start() {
        thread = new Thread(this, "obd-can");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    public void stop() {
        running = false;
        closeQuietly();
        if (thread != null) thread.interrupt();
    }

    public boolean pedalFresh() { return SystemClock.elapsedRealtime() - lastPedalMs < 400; }
    public boolean speedFresh() { return SystemClock.elapsedRealtime() - lastSpeedMs < 500; }
    public boolean torqueFresh() { return SystemClock.elapsedRealtime() - lastTorqueMs < 400; }
    public double pedal() { return pedal; }
    public double speedMs() { return Math.max(0, speedKph) / 3.6; }
    public double torqueNm() { return torqueNm; }
    public int gear() { return gear; }
    public boolean brake() { return brake; }

    @Override
    public void run() {
        int attempt = 0;
        while (running) {
            try {
                Live.obdStatus = attempt == 0 ? "OBD: connecting…" : "OBD: reconnecting…";
                connect();
                boolean stn = setup();
                Live.obdStatus = "OBD: listening" + (stn ? " (OBDLink)" : " (ELM327)");
                attempt = 0;
                monitor(stn);
            } catch (Exception e) {
                Log.w(TAG, "obd", e);
                Live.obdLive = false;
                Live.obdStatus = "OBD: " + friendly(e);
            }
            closeQuietly();
            if (!running) break;
            attempt++;
            SystemClock.sleep(Math.min(10000, 1500L * attempt));
        }
        Live.obdLive = false;
    }

    private static String friendly(Exception e) {
        String m = e.getMessage();
        if (e instanceof SecurityException) return "Bluetooth permission needed";
        if (m == null) return e.getClass().getSimpleName();
        if (m.contains("read failed") || m.contains("timeout")) return "adapter not responding";
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    @SuppressLint("MissingPermission")
    private void connect() throws IOException {
        BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
        if (bt == null) throw new IOException("no Bluetooth");
        if (!bt.isEnabled()) throw new IOException("Bluetooth is off");
        BluetoothDevice dev = bt.getRemoteDevice(address);
        try { bt.cancelDiscovery(); } catch (Exception ignored) { }
        BluetoothSocket s;
        try {
            s = dev.createRfcommSocketToServiceRecord(SPP);
            s.connect();
        } catch (IOException first) {
            // many cheap adapters only answer on RFCOMM channel 1
            try {
                Method m = dev.getClass().getMethod("createRfcommSocket", int.class);
                s = (BluetoothSocket) m.invoke(dev, 1);
                s.connect();
            } catch (Exception second) {
                throw first;
            }
        }
        socket = s;
        in = s.getInputStream();
        out = s.getOutputStream();
    }

    /** Configures the adapter. Returns true for an STN chip (OBDLink) which can filter several IDs. */
    private boolean setup() throws IOException {
        send("ATZ", 2500);
        send("ATE0", 800);
        send("ATL0", 500);
        send("ATS0", 500);
        send("ATH1", 500);
        send("ATD0", 500);
        send("ATSP6", 800);        // ISO 15765-4 CAN, 11 bit, 500 kbit/s
        send("ATCAF0", 500);       // raw frames
        send("ATCSM1", 500);       // silent monitoring (no ACKs on the bus)
        String sti = send("STI", 800);
        boolean stn = sti != null && sti.toUpperCase().contains("STN");
        if (stn) {
            send("STFCP", 500);
            send("STFAP 118,7FF", 500);
            send("STFAP 257,7FF", 500);
            send("STFAP 108,7FF", 500);
        } else {
            // a plain ELM327 can't keep up with everything: pedal / gear only, speed from GPS
            send("ATCF 118", 500);
            send("ATCM 7FF", 500);
        }
        return stn;
    }

    private void monitor(boolean stn) throws IOException {
        write(stn ? "STMA" : "ATMA");
        StringBuilder line = new StringBuilder(64);
        byte[] buf = new byte[512];
        long lastData = SystemClock.elapsedRealtime();
        while (running) {
            int n = in.read(buf);
            if (n < 0) throw new IOException("adapter disconnected");
            for (int i = 0; i < n; i++) {
                char c = (char) (buf[i] & 0xFF);
                if (c == '\r' || c == '\n' || c == '>') {
                    if (line.length() > 0) {
                        String l = line.toString().trim();
                        line.setLength(0);
                        if (parse(l)) {
                            lastData = SystemClock.elapsedRealtime();
                        } else if (l.contains("CAN ERROR") || l.contains("NO DATA")) {
                            Live.obdStatus = "OBD: no CAN data — check the cable / car awake";
                        }
                    }
                    // the prompt means monitoring stopped (buffer full, error, our nudge): restart it
                    if (c == '>') write(stn ? "STMA" : "ATMA");
                } else if (line.length() < 120) {
                    line.append(c);
                }
            }
            long now = SystemClock.elapsedRealtime();
            Live.obdLive = now - lastData < 600;
            if (now - lastData > 4000) {
                Live.obdStatus = "OBD: connected, waiting for car data…";
                lastData = now;
                write("");   // a bare CR stops monitoring; the prompt that follows restarts it
            }
        }
    }

    /** Parses "118" + 16 hex digits (headers on, spaces off).  Returns true if it was a frame we use. */
    boolean parse(String l) {
        String s = l.replace(" ", "");
        if (s.length() < 5) return false;
        int id;
        try { id = Integer.parseInt(s.substring(0, 3), 16); } catch (NumberFormatException e) { return false; }
        int nb = (s.length() - 3) / 2;
        if (nb < 1 || nb > 8) return false;
        long v = 0;
        for (int i = 0; i < nb; i++) {
            int hi = Character.digit(s.charAt(3 + 2 * i), 16);
            int lo = Character.digit(s.charAt(4 + 2 * i), 16);
            if (hi < 0 || lo < 0) return false;
            v |= ((long) ((hi << 4) | lo)) << (8 * i);
        }
        long now = SystemClock.elapsedRealtime();
        switch (id) {
            case 0x118:
                if (nb < 5) return false;
                pedal = Math.min(1, bits(v, 32, 8) * 0.004);
                gear = (int) bits(v, 21, 3);
                brake = bits(v, 19, 2) == 1;
                lastPedalMs = now;
                break;
            case 0x257:
                if (nb < 3) return false;
                speedKph = bits(v, 12, 12) * 0.08 - 40;
                lastSpeedMs = now;
                break;
            case 0x108:
                if (nb < 5) return false;
                torqueNm = signed(bits(v, 27, 13), 13) * 2.0;
                lastTorqueMs = now;
                break;
            default:
                return false;
        }
        frames++;
        return true;
    }

    static long bits(long v, int start, int len) { return (v >>> start) & ((1L << len) - 1); }

    static long signed(long raw, int len) { return (raw & (1L << (len - 1))) != 0 ? raw - (1L << len) : raw; }

    private void write(String cmd) throws IOException {
        out.write((cmd + "\r").getBytes());
        out.flush();
    }

    /** Sends a command and waits for the '>' prompt.  Returns the response text. */
    private String send(String cmd, long timeoutMs) throws IOException {
        write(cmd);
        StringBuilder sb = new StringBuilder();
        long end = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < end) {
            if (in.available() > 0) {
                int c = in.read();
                if (c < 0) throw new IOException("adapter disconnected");
                if (c == '>') return sb.toString();
                sb.append((char) c);
            } else {
                SystemClock.sleep(5);
            }
        }
        return sb.toString();
    }

    private void closeQuietly() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
        socket = null;
    }
}
