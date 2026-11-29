package com.tyson.enginesound;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/** Analogue-style rev counter with shift lights, gear and speed readout. */
public final class TachView extends View {
    private static final float START = 135f, SWEEP = 270f;
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint needle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint big = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint led = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final int accent;
    private double shown;   // smoothed rpm for drawing

    public TachView(Context c, int accent) {
        super(c);
        this.accent = accent;
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.BUTT);
        tick.setColor(Color.rgb(200, 200, 205));
        tick.setStrokeCap(Paint.Cap.ROUND);
        label.setColor(Color.rgb(190, 190, 196));
        label.setTextAlign(Paint.Align.CENTER);
        label.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        needle.setColor(accent);
        needle.setStrokeCap(Paint.Cap.ROUND);
        big.setColor(Color.WHITE);
        big.setTextAlign(Paint.Align.CENTER);
        big.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        small.setColor(Color.GRAY);
        small.setTextAlign(Paint.Align.CENTER);
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int size = Math.min(width, (int) (screenH * 0.52));
        setMeasuredDimension(width, size);
    }

    @Override
    protected void onDraw(Canvas c) {
        EngineProfile p = EngineProfile.ALL[Live.profileIndex];
        double red = p.redline;
        double max = Math.ceil(red * 1.08 / 1000.0) * 1000;
        double target = Live.running ? Live.rpm : 0;
        shown += (target - shown) * 0.45;

        float w = getWidth(), h = getHeight();
        float size = Math.min(w, h);
        float cx = w / 2f, cy = h / 2f + size * 0.04f;
        float r = size * 0.42f;
        float stroke = size * 0.035f;
        oval.set(cx - r, cy - r, cx + r, cy + r);

        // background arc + red zone
        arc.setStrokeWidth(stroke);
        arc.setColor(Color.rgb(40, 40, 46));
        c.drawArc(oval, START, SWEEP, false, arc);
        float redStart = (float) (START + SWEEP * red / max);
        arc.setColor(Color.rgb(150, 20, 24));
        c.drawArc(oval, redStart, START + SWEEP - redStart, false, arc);
        // live fill
        float fill = (float) (SWEEP * Math.min(1, shown / max));
        arc.setColor(shown >= red * 0.98 ? accent : Color.rgb(230, 230, 235));
        arc.setAlpha(110);
        c.drawArc(oval, START, fill, false, arc);
        arc.setAlpha(255);

        // ticks: major every 1000 rpm (every 2000 above 12k)
        int step = max > 12000 ? 2000 : 1000;
        label.setTextSize(size * 0.055f);
        for (int v = 0; v <= max; v += step / 2) {
            double a = Math.toRadians(START + SWEEP * v / max);
            boolean major = v % step == 0;
            float r0 = r - stroke * (major ? 1.6f : 1.1f), r1 = r - stroke * 0.6f;
            tick.setStrokeWidth(major ? size * 0.008f : size * 0.004f);
            tick.setColor(v >= red ? Color.rgb(230, 60, 60) : Color.rgb(200, 200, 205));
            c.drawLine(cx + (float) Math.cos(a) * r0, cy + (float) Math.sin(a) * r0,
                    cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1, tick);
            if (major) {
                float rl = r - stroke * 2.6f;
                String t = String.valueOf(v / 1000);
                c.drawText(t, cx + (float) Math.cos(a) * rl, cy + (float) Math.sin(a) * rl + label.getTextSize() * 0.35f, label);
            }
        }

        // needle
        double na = Math.toRadians(START + SWEEP * Math.min(1.02, shown / max));
        needle.setStrokeWidth(size * 0.014f);
        c.drawLine(cx - (float) Math.cos(na) * r * 0.12f, cy - (float) Math.sin(na) * r * 0.12f,
                cx + (float) Math.cos(na) * r * 0.86f, cy + (float) Math.sin(na) * r * 0.86f, needle);
        c.drawCircle(cx, cy, size * 0.03f, needle);

        // gear + speed
        String gear = !Live.running ? "–" : (Live.gear == 0 ? "N" : String.valueOf(Live.gear));
        big.setTextSize(size * 0.2f);
        big.setColor(Live.manualActive ? accent : Color.WHITE);
        c.drawText(gear, cx, cy + size * 0.27f, big);
        small.setTextSize(size * 0.05f);
        c.drawText(Live.manualActive ? "MANUAL" : "AUTO", cx, cy + size * 0.34f, small);
        big.setColor(Color.WHITE);
        big.setTextSize(size * 0.085f);
        c.drawText(String.valueOf(Math.round(Live.running ? Live.speedKmh : 0)), cx, cy - size * 0.14f, big);
        c.drawText("km/h", cx, cy - size * 0.09f, small);
        small.setTextSize(size * 0.042f);
        c.drawText(Math.round(shown / 10) * 10 + " rpm", cx, cy + size * 0.08f, small);

        // shift lights
        int n = 10;
        float lw = size * 0.6f, y = cy - r - stroke * 0.2f - size * 0.01f;
        float dx = lw / n;
        double frac = (shown - red * 0.72) / (red * 0.28);
        boolean flash = Live.limiter || shown >= red * 0.985;
        boolean on = (SystemClock.uptimeMillis() / 70) % 2 == 0;
        for (int i = 0; i < n; i++) {
            float lx = cx - lw / 2 + dx * (i + 0.5f);
            boolean lit = Live.running && (flash ? on : frac * n > i);
            int col = i < 4 ? Color.rgb(40, 210, 90) : (i < 7 ? Color.rgb(250, 200, 40) : Color.rgb(240, 40, 40));
            if (flash) col = Color.rgb(80, 140, 255);
            led.setColor(lit ? col : Color.rgb(36, 36, 40));
            c.drawCircle(lx, y, dx * 0.32f, led);
        }

        if (Live.running) postInvalidateOnAnimation();
    }
}
