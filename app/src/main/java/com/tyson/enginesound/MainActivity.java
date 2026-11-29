package com.tyson.enginesound;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int BG = Color.rgb(14, 14, 16);
    private static final int CARD = Color.rgb(28, 28, 32);
    private static final int ACCENT = Color.rgb(232, 33, 39);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private TextView speedText, rpmText, gearText, statusText;
    private ProgressBar rpmBar;
    private Button startBtn, demoBtn;
    private boolean pendingDemo;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        Live.profileIndex = Math.min(prefs.getInt("profile", 0), EngineProfile.ALL.length - 1);
        Live.volume = prefs.getFloat("volume", 0.8f);
        Live.fullAccel = prefs.getFloat("fullAccel", 3.5f);
        setContentView(buildUi());
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView title = text("ENGINE SOUND", 22, Color.WHITE, true);
        title.setLetterSpacing(0.15f);
        root.addView(title);

        // gauges
        LinearLayout gauges = card(root);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        speedText = text("0", 56, Color.WHITE, true);
        gearText = text("N", 56, ACCENT, true);
        gearText.setGravity(Gravity.END);
        row.addView(speedText, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(gearText, new LinearLayout.LayoutParams(0, -2, 1));
        gauges.addView(row);
        LinearLayout labels = new LinearLayout(this);
        TextView kmh = text("km/h", 13, Color.GRAY, false);
        TextView gearLbl = text("gear", 13, Color.GRAY, false);
        gearLbl.setGravity(Gravity.END);
        labels.addView(kmh, new LinearLayout.LayoutParams(0, -2, 1));
        labels.addView(gearLbl, new LinearLayout.LayoutParams(0, -2, 1));
        gauges.addView(labels);

        rpmBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        rpmBar.setMax(1000);
        rpmBar.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, dp(14));
        barLp.topMargin = dp(14);
        gauges.addView(rpmBar, barLp);
        rpmText = text("0 rpm", 15, Color.LTGRAY, false);
        gauges.addView(rpmText);
        statusText = text("Stopped", 13, Color.GRAY, false);
        statusText.setPadding(0, dp(8), 0, 0);
        gauges.addView(statusText);

        // engine picker
        LinearLayout engineCard = card(root);
        engineCard.addView(text("Engine", 14, Color.GRAY, false));
        Spinner spinner = new Spinner(this);
        List<String> names = new ArrayList<>();
        for (EngineProfile p : EngineProfile.ALL) names.add(p.name);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, names) {
            @Override
            public View getView(int pos, View v, android.view.ViewGroup parent) {
                TextView tv = (TextView) super.getView(pos, v, parent);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(20);
                return tv;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(Live.profileIndex);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                Live.profileIndex = pos;
                prefs.edit().putInt("profile", pos).apply();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        engineCard.addView(spinner);

        // sliders
        LinearLayout sliders = card(root);
        final TextView volLbl = text("", 14, Color.GRAY, false);
        sliders.addView(volLbl);
        SeekBar vol = seek(100, (int) Math.round(Live.volume * 100));
        volLbl.setText("Volume " + Math.round(Live.volume * 100) + "%");
        vol.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                Live.volume = v / 100.0;
                volLbl.setText("Volume " + v + "%");
                prefs.edit().putFloat("volume", (float) Live.volume).apply();
            }
        });
        sliders.addView(vol);

        final TextView sensLbl = text("", 14, Color.GRAY, false);
        sensLbl.setPadding(0, dp(12), 0, 0);
        sliders.addView(sensLbl);
        // slider 0..100 maps to full throttle at 8.0 .. 1.0 m/s^2 (right = more sensitive)
        int sensPos = (int) Math.round((8.0 - Live.fullAccel) / 7.0 * 100);
        SeekBar sens = seek(100, sensPos);
        sensLbl.setText(sensText(sensPos));
        sens.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                Live.fullAccel = 8.0 - v / 100.0 * 7.0;
                sensLbl.setText(sensText(v));
                prefs.edit().putFloat("fullAccel", (float) Live.fullAccel).apply();
            }
        });
        sliders.addView(sens);

        // buttons
        startBtn = button("START", ACCENT);
        startBtn.setOnClickListener(v -> {
            if (Live.running) stopEngine(); else startEngine();
        });
        root.addView(startBtn, buttonLp(72));

        Button revBtn = button("HOLD TO REV", Color.rgb(60, 60, 68));
        revBtn.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                if (!Live.running) startEngine();
                Live.rev = 1;
                v.setPressed(true);
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                Live.rev = 0;
                v.setPressed(false);
                v.performClick();
            }
            return true;
        });
        root.addView(revBtn, buttonLp(72));

        demoBtn = button("DEMO DRIVE", Color.rgb(60, 60, 68));
        demoBtn.setOnClickListener(v -> {
            if (Live.demoStartMs != 0) { Live.demoStartMs = 0; return; }
            if (!Live.running) { pendingDemo = true; startEngine(); }
            else Live.demoStartMs = SystemClock.elapsedRealtime();
        });
        root.addView(demoBtn, buttonLp(56));

        TextView help = text("Connect your phone to the car by Bluetooth, mount it so it can't slide around, "
                + "then press START. Drive normally for a minute and the app learns which way the phone is facing "
                + "(status shows \"Motion locked\"). Until then it uses GPS only, so it reacts a little slower.",
                13, Color.GRAY, false);
        help.setPadding(0, dp(14), 0, 0);
        root.addView(help);
        TextView credits = text("Recorded engines: Ford GT V8 by djbono (Sampling+ 1.0), "
                + "Volvo S60 5-cyl by Arto Koivisto / el-bee (CC BY-NC 4.0), via freesound.org.",
                11, Color.DKGRAY, false);
        credits.setPadding(0, dp(12), 0, 0);
        root.addView(credits);
        return scroll;
    }

    private String sensText(int v) {
        double a = 8.0 - v / 100.0 * 7.0;
        return String.format("Throttle sensitivity: full throttle at %.1f m/s² (%.2f g)", a, a / 9.81);
    }

    private void startEngine() {
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), 1);
            return;
        }
        launchService();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        launchService();   // runs without GPS if refused (REV and Demo still work)
    }

    private void launchService() {
        startForegroundService(new Intent(this, EngineService.class));
        if (pendingDemo) {
            pendingDemo = false;
            ui.postDelayed(() -> Live.demoStartMs = SystemClock.elapsedRealtime(), 300);
        }
    }

    private void stopEngine() {
        startService(new Intent(this, EngineService.class).setAction(EngineService.ACTION_STOP));
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            ui.postDelayed(this, 40);
        }
    };

    private void refresh() {
        EngineProfile p = EngineProfile.ALL[Live.profileIndex];
        if (Live.running) {
            speedText.setText(String.valueOf(Math.round(Live.speedKmh)));
            gearText.setText(Live.gear == 0 ? "N" : String.valueOf(Live.gear));
            rpmText.setText(Math.round(Live.rpm / 10) * 10 + " rpm   ·   redline " + (int) p.redline);
            rpmBar.setProgress((int) (1000 * Math.min(1, Live.rpm / p.redline)));
            String s;
            if (Live.demoStartMs != 0) s = "Demo drive playing";
            else if (!Live.gps) s = "Waiting for GPS…";
            else if (!Live.calibrated) s = "GPS OK · learning phone direction…";
            else s = "GPS OK · Motion locked";
            if (Live.audioLatencyMs > 0) s += " · " + Live.audioLatencyMs + " ms audio";
            if (Live.muted) s = "Paused (phone call / other audio)";
            statusText.setText(s);
            startBtn.setText("STOP");
            demoBtn.setText(Live.demoStartMs != 0 ? "STOP DEMO" : "DEMO DRIVE");
        } else {
            speedText.setText("0");
            gearText.setText("N");
            rpmText.setText("0 rpm");
            rpmBar.setProgress(0);
            statusText.setText("Stopped");
            startBtn.setText("START");
            demoBtn.setText("DEMO DRIVE");
        }
    }

    @Override protected void onResume() { super.onResume(); ui.post(tick); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }

    // ---- small UI helpers ----
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(16));
        c.setBackground(bg);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        parent.addView(c, lp);
        return c;
    }

    private SeekBar seek(int max, int value) {
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setProgress(Math.max(0, Math.min(max, value)));
        s.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        s.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        return s;
    }

    private Button button(String label, int color) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(18);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(16));
        btn.setBackground(bg);
        return btn;
    }

    private LinearLayout.LayoutParams buttonLp(int heightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(heightDp));
        lp.topMargin = dp(14);
        return lp;
    }

    private abstract static class SimpleSeek implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar s) { }
        @Override public void onStopTrackingTouch(SeekBar s) { }
    }
}
