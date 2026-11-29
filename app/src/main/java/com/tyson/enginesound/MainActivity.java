package com.tyson.enginesound;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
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
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class MainActivity extends Activity {
    private static final int BG = Color.rgb(12, 12, 14);
    private static final int CARD = Color.rgb(26, 26, 30);
    private static final int ACCENT = Color.rgb(232, 33, 39);
    private static final int DIM = Color.rgb(58, 58, 66);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private TachView tach;
    private TextView statusText, blurbText, obdText, latencyText;
    private Button startBtn, demoBtn, autoBtn, manualBtn, exhaustBtn, cabinBtn, phoneBtn, obdBtn, pickBtn;
    private boolean pendingDemo;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        loadSettings();
        setContentView(buildUi());
    }

    private void loadSettings() {
        String name = prefs.getString("profileName", null);
        int idx = name != null ? EngineProfile.indexOf(name) : -1;
        Live.profileIndex = idx >= 0 ? idx : 0;
        Live.volume = prefs.getFloat("volume", 0.8f);
        Live.fullAccel = prefs.getFloat("fullAccel", 3.5f);
        Live.manual = prefs.getBoolean("manual", false);
        Live.perspective = prefs.getInt("perspective", MasterBus.PERSPECTIVE_EXHAUST);
        Live.bassDb = prefs.getFloat("bassDb", 3f);
        Live.trebleDb = prefs.getFloat("trebleDb", 0f);
        Live.mixWithMusic = prefs.getBoolean("mix", false);
        Live.latencyComp = prefs.getBoolean("latencyComp", true);
        Live.useObd = prefs.getBoolean("useObd", false);
        Live.obdAddress = prefs.getString("obdAddress", null);
        Live.obdName = prefs.getString("obdName", null);
    }

    // ------------------------------------------------------------------ layout

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        // Android 15 draws apps edge-to-edge: keep content clear of the status / nav bars
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        TextView title = text("ENGINE SOUND", 20, Color.WHITE, true);
        title.setLetterSpacing(0.18f);
        root.addView(title);
        statusText = text("Stopped", 13, Color.GRAY, false);
        root.addView(statusText);

        tach = new TachView(this, ACCENT);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = dp(6);
        root.addView(tach, tlp);

        // paddles + rev
        LinearLayout pedals = new LinearLayout(this);
        pedals.setOrientation(LinearLayout.HORIZONTAL);
        Button down = button("−", DIM, 30);
        Button up = button("+", DIM, 30);
        Button rev = button("HOLD TO REV", DIM, 17);
        down.setOnClickListener(v -> Live.shift(-1));
        up.setOnClickListener(v -> Live.shift(1));
        rev.setOnTouchListener((v, e) -> {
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
        pedals.addView(down, weighted(1, 72, 0));
        pedals.addView(rev, weighted(2.2f, 72, dp(10)));
        pedals.addView(up, weighted(1, 72, dp(10)));
        root.addView(pedals, topMargin(-1, -2, 10));

        LinearLayout row = new LinearLayout(this);
        startBtn = button("START", ACCENT, 20);
        startBtn.setOnClickListener(v -> { if (Live.running) stopEngine(); else startEngine(); });
        demoBtn = button("DEMO", DIM, 16);
        demoBtn.setOnClickListener(v -> {
            if (Live.demoStartMs != 0) { Live.demoStartMs = 0; return; }
            if (!Live.running) { pendingDemo = true; startEngine(); }
            else Live.demoStartMs = SystemClock.elapsedRealtime();
        });
        row.addView(startBtn, weighted(2.2f, 72, 0));
        row.addView(demoBtn, weighted(1, 72, dp(10)));
        root.addView(row, topMargin(-1, -2, 10));

        // ---- engine
        LinearLayout engineCard = card(root, "ENGINE");
        Spinner spinner = new Spinner(this);
        List<String> names = new ArrayList<>();
        for (EngineProfile p : EngineProfile.ALL) names.add((p.isRecorded() ? "● " : "◇ ") + p.name);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, names) {
            @Override
            public View getView(int pos, View v, ViewGroup parent) {
                TextView tv = (TextView) super.getView(pos, v, parent);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(19);
                return tv;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(Live.profileIndex);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                Live.profileIndex = pos;
                prefs.edit().putString("profileName", EngineProfile.ALL[pos].name).apply();
                updateBlurb();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        engineCard.addView(spinner);
        blurbText = text("", 13, Color.LTGRAY, false);
        engineCard.addView(blurbText);
        TextView legend = text("● real recording   ◇ synthesised", 11, Color.GRAY, false);
        legend.setPadding(0, dp(4), 0, 0);
        engineCard.addView(legend);
        updateBlurb();

        // ---- sound
        LinearLayout sound = card(root, "SOUND");
        addSlider(sound, "Volume", 0, 100, (int) Math.round(Live.volume * 100), v -> {
            Live.volume = v / 100.0;
            prefs.edit().putFloat("volume", (float) Live.volume).apply();
            return v + "%";
        });
        LinearLayout persp = new LinearLayout(this);
        exhaustBtn = button("EXHAUST", DIM, 14);
        cabinBtn = button("IN THE CABIN", DIM, 14);
        exhaustBtn.setOnClickListener(v -> setPerspective(MasterBus.PERSPECTIVE_EXHAUST));
        cabinBtn.setOnClickListener(v -> setPerspective(MasterBus.PERSPECTIVE_CABIN));
        persp.addView(exhaustBtn, weighted(1, 48, 0));
        persp.addView(cabinBtn, weighted(1, 48, dp(8)));
        sound.addView(persp, topMargin(-1, -2, 12));
        setPerspective(Live.perspective);
        addSlider(sound, "Bass", 0, 18, (int) Math.round(Live.bassDb + 6), v -> {
            Live.bassDb = v - 6;
            prefs.edit().putFloat("bassDb", (float) Live.bassDb).apply();
            return (Live.bassDb > 0 ? "+" : "") + (int) Live.bassDb + " dB";
        });
        addSlider(sound, "Treble", 0, 18, (int) Math.round(Live.trebleDb + 12), v -> {
            Live.trebleDb = v - 12;
            prefs.edit().putFloat("trebleDb", (float) Live.trebleDb).apply();
            return (Live.trebleDb > 0 ? "+" : "") + (int) Live.trebleDb + " dB";
        });
        Switch mix = toggle("Play alongside music (Spotify etc.)", Live.mixWithMusic);
        mix.setOnCheckedChangeListener((s, on) -> {
            Live.mixWithMusic = on;
            prefs.edit().putBoolean("mix", on).apply();
            if (Live.running) { stopEngine(); ui.postDelayed(this::startEngine, 400); }
        });
        sound.addView(mix, topMargin(-1, -2, 10));
        sound.addView(small("Off = the engine is the car's Bluetooth media, so the steering-wheel "
                + "next/previous buttons shift gears and the car screen shows engine and gear."));

        // ---- driving
        LinearLayout driving = card(root, "DRIVING");
        LinearLayout box = new LinearLayout(this);
        autoBtn = button("AUTOMATIC", DIM, 14);
        manualBtn = button("MANUAL", DIM, 14);
        autoBtn.setOnClickListener(v -> setManual(false));
        manualBtn.setOnClickListener(v -> setManual(true));
        box.addView(autoBtn, weighted(1, 48, 0));
        box.addView(manualBtn, weighted(1, 48, dp(8)));
        driving.addView(box);
        setManual(Live.manual);
        driving.addView(small("Shift with − / + here, the notification, or the steering-wheel scroll button "
                + "(tilt left / right = previous / next track). In automatic a shift holds manual for 8 s."));
        int sensPos = (int) Math.round((8.0 - Live.fullAccel) / 7.0 * 100);
        addSlider(driving, "Throttle sensitivity", 0, 100, sensPos, v -> {
            Live.fullAccel = 8.0 - v / 100.0 * 7.0;
            prefs.edit().putFloat("fullAccel", (float) Live.fullAccel).apply();
            double fp = 35 + 65 * (Live.fullAccel - 1) / 7.0;
            return String.format("full at %.1f m/s² · %.0f%% pedal", Live.fullAccel, fp);
        });
        Switch lat = toggle("Bluetooth delay compensation", Live.latencyComp);
        lat.setOnCheckedChangeListener((s, on) -> {
            Live.latencyComp = on;
            prefs.edit().putBoolean("latencyComp", on).apply();
        });
        driving.addView(lat, topMargin(-1, -2, 10));
        latencyText = small("");
        driving.addView(latencyText);

        // ---- car data
        LinearLayout car = card(root, "CAR DATA");
        LinearLayout src = new LinearLayout(this);
        phoneBtn = button("PHONE SENSORS", DIM, 13);
        obdBtn = button("TESLA OBD", DIM, 13);
        phoneBtn.setOnClickListener(v -> setObd(false));
        obdBtn.setOnClickListener(v -> setObd(true));
        src.addView(phoneBtn, weighted(1, 48, 0));
        src.addView(obdBtn, weighted(1, 48, dp(8)));
        car.addView(src);
        pickBtn = button("", DIM, 14);
        pickBtn.setOnClickListener(v -> pickAdapter());
        car.addView(pickBtn, topMargin(-1, dp(48), 10));
        obdText = small("");
        car.addView(obdText);
        car.addView(small("Tesla OBD reads the accelerator pedal straight off the car's CAN bus (read-only) "
                + "so the engine reacts the instant you press — and you can rev it in Park. Needs a Bluetooth "
                + "OBDLink MX+ / ELM327 adapter on a Model 3/Y diagnostic cable (the Scan My Tesla setup). "
                + "Pair it in Android Bluetooth settings first."));
        applyObdUi();

        TextView help = text("Connect the phone to the car by Bluetooth, mount it so it can't slide, press START. "
                + "With phone sensors, drive normally for a minute and it learns which way the phone faces "
                + "(\"Motion locked\"). Tip: Bluetooth adds most of the delay — in Android Developer options, "
                + "setting Bluetooth audio codec to SBC usually cuts it. For near-zero delay, plug a speaker "
                + "into the phone (USB-C to 3.5 mm adapter → AUX): the engine switches to it automatically while "
                + "calls and steering-wheel shifting stay on the car.", 12, Color.GRAY, false);
        help.setPadding(0, dp(16), 0, 0);
        root.addView(help);
        TextView credits = text("Recordings via freesound.org: Ford GT V8 by djbono (Sampling+), Volvo S60 5-cyl "
                + "by el-bee / Arto Koivisto (CC BY-NC 4.0), Rover 216 GSi by Tomlija.", 11, Color.DKGRAY, false);
        credits.setPadding(0, dp(10), 0, dp(20));
        root.addView(credits);
        return scroll;
    }

    private void updateBlurb() {
        if (blurbText == null) return;
        EngineProfile p = EngineProfile.ALL[Live.profileIndex];
        blurbText.setText(p.blurb + "  ·  redline " + (int) p.redline);
    }

    private void setPerspective(int p) {
        Live.perspective = p;
        prefs.edit().putInt("perspective", p).apply();
        tint(exhaustBtn, p == MasterBus.PERSPECTIVE_EXHAUST);
        tint(cabinBtn, p == MasterBus.PERSPECTIVE_CABIN);
    }

    private void setManual(boolean m) {
        Live.manual = m;
        prefs.edit().putBoolean("manual", m).apply();
        tint(autoBtn, !m);
        tint(manualBtn, m);
    }

    private void setObd(boolean on) {
        boolean changed = on != Live.useObd;
        Live.useObd = on;
        prefs.edit().putBoolean("useObd", on).apply();
        applyObdUi();
        if (on && Live.obdAddress == null) pickAdapter();
        else if (on && Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 2);
        }
        if (changed && Live.running) { stopEngine(); ui.postDelayed(this::startEngine, 400); }
    }

    private void applyObdUi() {
        boolean on = Live.useObd;
        tint(phoneBtn, !on);
        tint(obdBtn, on);
        pickBtn.setVisibility(on ? View.VISIBLE : View.GONE);
        pickBtn.setText(Live.obdName != null ? "Adapter: " + Live.obdName : "CHOOSE OBD ADAPTER");
    }

    @SuppressLint("MissingPermission")
    private void pickAdapter() {
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 3);
            return;
        }
        BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
        if (bt == null) return;
        Set<BluetoothDevice> bonded = bt.getBondedDevices();
        final List<BluetoothDevice> devs = new ArrayList<>(bonded);
        String[] labels = new String[devs.size()];
        for (int i = 0; i < devs.size(); i++) {
            String n = devs.get(i).getName();
            labels[i] = (n != null ? n : "Unknown") + "\n" + devs.get(i).getAddress();
        }
        if (labels.length == 0) {
            new AlertDialog.Builder(this).setMessage("No paired Bluetooth devices. Pair the OBD adapter in "
                    + "Android Bluetooth settings first (PIN is usually 1234 or 0000).").setPositiveButton("OK", null).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Choose the OBD adapter")
                .setItems(labels, (d, which) -> {
                    BluetoothDevice dev = devs.get(which);
                    Live.obdAddress = dev.getAddress();
                    Live.obdName = dev.getName() != null ? dev.getName() : dev.getAddress();
                    prefs.edit().putString("obdAddress", Live.obdAddress).putString("obdName", Live.obdName).apply();
                    pickBtn.setText("Adapter: " + Live.obdName);
                    if (Live.running) { stopEngine(); ui.postDelayed(this::startEngine, 400); }
                })
                .show();
    }

    // ------------------------------------------------------------------ engine control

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
        if (Live.useObd && Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), 1);
            return;
        }
        launchService();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == 1) launchService();   // runs without GPS if refused (REV, Demo and OBD still work)
        else if (code == 3) pickAdapter();
    }

    private void launchService() {
        Intent svc = new Intent(this, EngineService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc); else startService(svc);
        if (pendingDemo) {
            pendingDemo = false;
            ui.postDelayed(() -> Live.demoStartMs = SystemClock.elapsedRealtime(), 300);
        }
        tach.invalidate();
    }

    private void stopEngine() {
        startService(new Intent(this, EngineService.class).setAction(EngineService.ACTION_STOP));
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refresh();
            ui.postDelayed(this, 100);
        }
    };

    private void refresh() {
        if (Live.running) {
            String s;
            if (Live.demoStartMs != 0) s = "Demo drive";
            else if (Live.useObd && Live.obdLive) s = "Tesla CAN live · pedal " + Math.round(Live.throttle * 100) + "%";
            else if (!Live.gps) s = "Waiting for GPS…";
            else if (!Live.calibrated) s = "GPS OK · learning phone direction…";
            else s = "GPS OK · Motion locked";
            if (Live.paused) s = "Paused from the car";
            if (Live.muted) s = "Paused (phone call / other audio)";
            statusText.setText(s);
            startBtn.setText("STOP");
            demoBtn.setText(Live.demoStartMs != 0 ? "STOP DEMO" : "DEMO");
            tach.invalidate();
        } else {
            statusText.setText("Stopped");
            startBtn.setText("START");
            demoBtn.setText("DEMO");
        }
        latencyText.setText(Live.running && Live.audioLatencyMs > 0
                ? "Measured output delay: " + Live.audioLatencyMs + " ms"
                    + (Live.bluetoothOut ? " via Bluetooth" : Live.wiredOut ? " via plugged-in speaker" : "")
                    + (Live.latencyComp ? " (compensated)" : "")
                : "Predicts ahead by the measured Bluetooth delay so revs line up with the car.");
        if (Live.useObd) {
            String o = !Live.running ? "Starts with the engine." : (Live.obdLive ? "OBD: live car data" : Live.obdStatus);
            obdText.setText(o);
        } else {
            obdText.setText("");
        }
    }

    @Override protected void onResume() { super.onResume(); ui.post(tick); tach.invalidate(); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }

    // ------------------------------------------------------------------ small UI helpers

    private interface SliderFmt { String apply(int v); }

    private void addSlider(LinearLayout parent, String name, int min, int max, int value, SliderFmt fmt) {
        final TextView lbl = text("", 14, Color.LTGRAY, false);
        lbl.setPadding(0, dp(12), 0, 0);
        parent.addView(lbl);
        SeekBar s = new SeekBar(this);
        s.setMax(max - min);
        s.setProgress(Math.max(0, Math.min(max - min, value - min)));
        s.setProgressTintList(ColorStateList.valueOf(ACCENT));
        s.setThumbTintList(ColorStateList.valueOf(ACCENT));
        lbl.setText(name + ": " + fmt.apply(value));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int v, boolean user) { lbl.setText(name + ": " + fmt.apply(v + min)); }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        parent.addView(s);
    }

    private Switch toggle(String label, boolean on) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(Color.LTGRAY);
        sw.setTextSize(14);
        sw.setChecked(on);
        sw.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{ACCENT, Color.GRAY}));
        return sw;
    }

    private void tint(Button b, boolean selected) {
        if (b == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? ACCENT : DIM);
        bg.setCornerRadius(dp(12));
        b.setBackground(bg);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private TextView small(String s) {
        TextView t = text(s, 12, Color.GRAY, false);
        t.setPadding(0, dp(6), 0, 0);
        return t;
    }

    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(16));
        c.setBackground(bg);
        c.setPadding(dp(16), dp(12), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        parent.addView(c, lp);
        TextView t = text(title, 12, Color.GRAY, true);
        t.setLetterSpacing(0.15f);
        t.setPadding(0, 0, 0, dp(6));
        c.addView(t);
        return c;
    }

    private Button button(String label, int color, int sp) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(sp);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setAllCaps(false);
        btn.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(14));
        btn.setBackground(bg);
        return btn;
    }

    private LinearLayout.LayoutParams weighted(float w, int heightDp, int leftMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(heightDp), w);
        lp.leftMargin = leftMargin;
        return lp;
    }

    private LinearLayout.LayoutParams topMargin(int w, int h, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.topMargin = dp(topDp);
        return lp;
    }
}
