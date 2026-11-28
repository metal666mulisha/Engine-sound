package com.tyson.enginesound;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Random;

/**
 * A real engine recording plus a map of the engine rpm at every 10 ms of it.
 * Holds a monotonic "sweep" (rev-up or rev-down) and optionally a steady idle section.
 */
public final class SampleBank {
    public final float[] data;
    public final int sampleRate;
    private final float[] rpm;              // per 10 ms frame
    private final int sweepStart, sweepEnd;  // frames
    private final int idleStart, idleEnd;    // frames, -1 if none
    private final boolean rising;
    public final float minRpm, maxRpm;
    private final Random rnd = new Random();

    public SampleBank(InputStream audio, InputStream map) throws IOException {
        int sr = 44100, s0 = 0, s1 = 0, i0 = -1, i1 = -1;
        float[] r = new float[0];
        BufferedReader br = new BufferedReader(new InputStreamReader(map));
        String line;
        while ((line = br.readLine()) != null) {
            String[] p = line.trim().split("\\s+");
            if (p.length == 0) continue;
            switch (p[0]) {
                case "sr": sr = Integer.parseInt(p[1]); break;
                case "sweep": s0 = Integer.parseInt(p[1]); s1 = Integer.parseInt(p[2]); break;
                case "idle": i0 = Integer.parseInt(p[1]); i1 = Integer.parseInt(p[2]); break;
                case "rpm":
                    r = new float[p.length - 1];
                    for (int i = 1; i < p.length; i++) r[i - 1] = Float.parseFloat(p[i]);
                    break;
                default: break;
            }
        }
        sampleRate = sr;
        rpm = r;
        sweepStart = Math.max(0, Math.min(s0, r.length - 2));
        sweepEnd = Math.max(sweepStart + 1, Math.min(s1, r.length - 1));
        idleStart = i0;
        idleEnd = Math.min(i1, r.length - 1);
        rising = r[sweepEnd] >= r[sweepStart];
        minRpm = Math.min(r[sweepStart], r[sweepEnd]);
        maxRpm = Math.max(r[sweepStart], r[sweepEnd]);

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = audio.read(buf)) > 0) bos.write(buf, 0, n);
        byte[] b = bos.toByteArray();
        data = new float[b.length / 2];
        for (int i = 0; i < data.length; i++) {
            int v = (b[2 * i] & 0xff) | (b[2 * i + 1] << 8);
            data[i] = v / 32768f;
        }
    }

    public boolean hasIdle() { return idleStart >= 0 && idleEnd > idleStart; }

    /** Picks a frame whose recorded rpm is close to the target. Returns {frame, rpmAtFrame}. */
    public void pick(double target, double[] out) {
        int frame;
        if (target < minRpm && hasIdle()) {
            frame = idleStart + rnd.nextInt(idleEnd - idleStart);
        } else if (target <= minRpm) {
            frame = rising ? sweepStart + rnd.nextInt(8) : sweepEnd - rnd.nextInt(8);
        } else if (target >= maxRpm) {
            frame = rising ? sweepEnd - rnd.nextInt(8) : sweepStart + rnd.nextInt(8);
        } else {
            // binary search on the monotonic sweep
            int lo = sweepStart, hi = sweepEnd;
            while (hi - lo > 1) {
                int mid = (lo + hi) >>> 1;
                boolean below = rising ? rpm[mid] < target : rpm[mid] > target;
                if (below) lo = mid; else hi = mid;
            }
            frame = lo + rnd.nextInt(3) - 1;
        }
        frame = Math.max(0, Math.min(rpm.length - 1, frame));
        out[0] = frame;
        out[1] = rpm[frame];
    }

    public double frameToSample(double frame) { return frame * sampleRate / 100.0; }
}
