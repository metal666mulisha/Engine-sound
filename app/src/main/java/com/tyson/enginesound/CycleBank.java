package com.tyson.enginesound;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Pitch-synchronous loops cut from a real engine recording (see tools/extract_cycles.py).
 * Every loop is exactly C engine cycles (C x 720 crank degrees) long, phase-aligned with
 * its neighbours, so two loops can be read at the same crank phase and crossfaded cleanly.
 *
 * File: "CYC1", int sampleRate, int cylinders, int cyclesPerLoop, int nOn, int nOff,
 * then per loop: float rpm, int n, n x int16.  On-throttle loops first, then off-throttle.
 */
public final class CycleBank {
    public final int sampleRate, cylinders, cycles;
    public final Layer on, off;

    public static final class Layer {
        public final float[][] loops;
        public final double[] rpm;
        public final double[] logRpm;
        public final double minRpm, maxRpm;

        Layer(float[][] loops, double[] rpm) {
            this.loops = loops;
            this.rpm = rpm;
            logRpm = new double[rpm.length];
            for (int i = 0; i < rpm.length; i++) logRpm[i] = Math.log(rpm[i]);
            minRpm = rpm.length > 0 ? rpm[0] : 0;
            maxRpm = rpm.length > 0 ? rpm[rpm.length - 1] : 0;
        }

        public boolean isEmpty() { return loops.length == 0; }

        /** Index i and weight w so the result is loops[i]*(1-w) + loops[i+1]*w. */
        public int find(double r, double[] wOut) {
            int n = rpm.length;
            if (n == 1 || r <= rpm[0]) { wOut[0] = 0; return 0; }
            if (r >= rpm[n - 1]) { wOut[0] = 0; return n - 1; }
            int lo = 0, hi = n - 1;
            while (hi - lo > 1) {
                int mid = (lo + hi) >>> 1;
                if (rpm[mid] <= r) lo = mid; else hi = mid;
            }
            double w = (Math.log(r) - logRpm[lo]) / (logRpm[hi] - logRpm[lo]);
            // short equal-ish crossfade: mostly one loop, blend near the midpoint
            wOut[0] = w;
            return lo;
        }
    }

    public CycleBank(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        ByteBuffer b = ByteBuffer.wrap(bos.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        if (b.get() != 'C' || b.get() != 'Y' || b.get() != 'C' || b.get() != '1') {
            throw new IOException("not a cycle bank");
        }
        sampleRate = b.getInt();
        cylinders = b.getInt();
        cycles = b.getInt();
        int nOn = b.getInt();
        int nOff = b.getInt();
        on = readLayer(b, nOn);
        off = readLayer(b, nOff);
    }

    private static Layer readLayer(ByteBuffer b, int count) {
        float[][] loops = new float[count][];
        double[] rpm = new double[count];
        for (int i = 0; i < count; i++) {
            rpm[i] = b.getFloat();
            int len = b.getInt();
            float[] d = new float[len];
            for (int k = 0; k < len; k++) d[k] = b.getShort() / 32768f;
            loops[i] = d;
        }
        return new Layer(loops, rpm);
    }
}
