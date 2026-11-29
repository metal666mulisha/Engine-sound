package com.tyson.enginesound;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRouting;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;

public class EngineService extends Service implements SensorEventListener, LocationListener {
    public static final String ACTION_STOP = "com.tyson.enginesound.STOP";
    public static final String ACTION_UP = "com.tyson.enginesound.UP";
    public static final String ACTION_DOWN = "com.tyson.enginesound.DOWN";
    public static final String ACTION_PAUSE = "com.tyson.enginesound.PAUSE";
    private static final String CHANNEL = "engine";
    private static final int NOTIF_ID = 1;
    private static final long PADDLE_HOLD_MS = 8000;   // auto box: paddle press = manual for a while

    private final MotionEstimator motion = new MotionEstimator();
    private SensorManager sensors;
    private LocationManager locations;
    private HandlerThread sensorThread;
    private PowerManager.WakeLock wakeLock;
    private AudioManager audioManager;
    private Object focusRequest;   // AudioFocusRequest on Android 8+
    private AudioManager.OnAudioFocusChangeListener focusListener;
    private MediaSession session;
    private Thread audioThread;
    private volatile boolean audioRunning;
    private ObdCanReader obd;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile long paddleUntil;
    private boolean mixMode;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(a)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_UP.equals(a)) { paddle(1); return START_STICKY; }
        if (ACTION_DOWN.equals(a)) { paddle(-1); return START_STICKY; }
        if (ACTION_PAUSE.equals(a)) { Live.paused = !Live.paused; updateSession(true); return START_STICKY; }
        if (Live.running) return START_STICKY;

        mixMode = Live.mixWithMusic;
        startInForeground();
        Live.running = true;
        Live.paused = false;
        motion.reset();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EngineSound:run");
        wakeLock.acquire(6 * 60 * 60 * 1000L);

        startSensors();
        startLocation();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (!mixMode) {
            requestAudioFocus();
            startMediaSession();
        }
        startObd();
        startAudio();
        return START_STICKY;
    }

    // ---------------------------------------------------------------- notification

    private Notification buildNotification() {
        EngineProfile p = EngineProfile.ALL[Live.profileIndex];
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(p.name)
                .setContentText(Live.paused ? "Paused" : (Live.manual ? "Manual · steering wheel shifts" : "Automatic"))
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(action(R.drawable.ic_down, "Down", ACTION_DOWN, 2))
                .addAction(action(R.drawable.ic_pause, Live.paused ? "Play" : "Pause", ACTION_PAUSE, 3))
                .addAction(action(R.drawable.ic_up, "Up", ACTION_UP, 4))
                .addAction(action(R.drawable.ic_stop, "Stop", ACTION_STOP, 1));
        Notification.MediaStyle style = new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2);
        if (session != null) style.setMediaSession(session.getSessionToken());
        b.setStyle(style);
        return b.build();
    }

    private Notification.Action action(int icon, String title, String act, int code) {
        PendingIntent pi = PendingIntent.getService(this, code,
                new Intent(this, EngineService.class).setAction(act), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), title, pi).build();
    }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Engine sound", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
            if (hasLocationPermission()) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
            startForeground(NOTIF_ID, n, type);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void refreshNotification() {
        if (!Live.running) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(NOTIF_ID, buildNotification());
    }

    // ---------------------------------------------------------------- media session (steering wheel)

    private void paddle(int dir) {
        Live.shift(dir);
        paddleUntil = SystemClock.elapsedRealtime() + PADDLE_HOLD_MS;
    }

    private void startMediaSession() {
        session = new MediaSession(this, "EngineSound");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onSkipToNext() { paddle(1); }
            @Override public void onSkipToPrevious() { paddle(-1); }
            @Override public void onFastForward() { paddle(1); }
            @Override public void onRewind() { paddle(-1); }
            @Override public void onPlay() { Live.paused = false; updateSession(true); }
            @Override public void onPause() { Live.paused = true; updateSession(true); }
            @Override public void onStop() { stopSelf(); }
        }, main);
        session.setActive(true);
        updateSession(true);
    }

    private int shownGear = -1;
    private boolean shownManual, shownPaused;

    /** Pushes engine / gear to the car's screen (Bluetooth now-playing). */
    private void updateSession(boolean force) {
        if (session == null) return;
        int g = Live.gear;
        boolean man = Live.manualActive;
        if (!force && g == shownGear && man == shownManual && Live.paused == shownPaused) return;
        shownGear = g;
        shownManual = man;
        shownPaused = Live.paused;
        EngineProfile p = EngineProfile.ALL[Live.profileIndex];
        String gearTxt = g == 0 ? "N" : String.valueOf(g);
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, p.name)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Gear " + gearTxt + (man ? " · manual" : " · auto"))
                .putString(MediaMetadata.METADATA_KEY_ALBUM, "Engine Sound")
                .build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackState.ACTION_STOP)
                .setState(Live.paused ? PlaybackState.STATE_PAUSED : PlaybackState.STATE_PLAYING,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build());
        if (force) refreshNotification();
    }

    // ---------------------------------------------------------------- inputs

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void startSensors() {
        sensors = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        sensorThread = new HandlerThread("sensors", Process.THREAD_PRIORITY_URGENT_DISPLAY);
        sensorThread.start();
        Handler h = new Handler(sensorThread.getLooper());
        Sensor lin = sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
        Sensor grav = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        // fastest rate with no FIFO batching for minimal sensor lag
        if (grav != null) sensors.registerListener(this, grav, SensorManager.SENSOR_DELAY_FASTEST, 0, h);
        if (lin != null) sensors.registerListener(this, lin, SensorManager.SENSOR_DELAY_FASTEST, 0, h);
    }

    @SuppressWarnings("MissingPermission")
    private void startLocation() {
        if (!hasLocationPermission()) return;
        locations = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        try {
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, this, sensorThread.getLooper());
        } catch (Exception ignored) { }
    }

    private void startObd() {
        Live.obdLive = false;
        Live.obdStatus = "";
        if (!Live.useObd || Live.obdAddress == null) return;
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            Live.obdStatus = "OBD: Bluetooth permission needed";
            return;
        }
        obd = new ObdCanReader(Live.obdAddress);
        obd.start();
    }

    private void requestAudioFocus() {
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        // phone calls / navigation prompts mute us; we come back when they finish
        focusListener = change -> Live.muted = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK;
        if (Build.VERSION.SDK_INT >= 26) {
            AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build();
            focusRequest = req;
            audioManager.requestAudioFocus(req);
        } else {
            audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
    }

    // ---------------------------------------------------------------- audio

    private void startAudio() {
        audioRunning = true;
        audioThread = new Thread(this::audioLoop, "engine-audio");
        audioThread.start();
    }

    private int getNativeIntProperty(String key, int fallback) {
        if (audioManager == null) return fallback;
        try {
            String v = audioManager.getProperty(key);
            if (v != null) {
                int parsed = Integer.parseInt(v);
                if (parsed > 0) return parsed;
            }
        } catch (Exception ignored) { }
        return fallback;
    }

    private void audioLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        int sr = getNativeIntProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE,
                AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC));
        if (sr <= 0) sr = 48000;

        // match the hardware burst size (typically 192 or 240 frames) for the fast mixer path
        int nativeBurst = getNativeIntProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER, 192);
        final int block = Math.max(96, Math.min(512, nativeBurst));
        int minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
        // room for up to ~250 ms; how much of it is actually used depends on the output (below)
        int bufBytes = Math.max(minBuf, (int) (sr * 0.25) * 2 * 4);

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(mixMode ? AudioAttributes.USAGE_GAME : AudioAttributes.USAGE_MEDIA)
                .setContentType(mixMode ? AudioAttributes.CONTENT_TYPE_SONIFICATION : AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
        AudioTrack.Builder tb = new AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM);
        if (Build.VERSION.SDK_INT >= 26) tb.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
        AudioTrack track = tb.build();

        // Phone speaker: keep only 2 bursts queued for minimum delay.  Bluetooth: Android pulls
        // audio for A2DP in ~20 ms+ chunks, so a tiny queue runs dry every cycle = crackling.
        // Bluetooth already adds ~150-250 ms, so a 60 ms queue costs little and the delay
        // compensation measures and hides it.  Any underrun grows the queue further.
        final int capFrames = Math.max(block * 2, track.getBufferCapacityInFrames());
        routeChanged = true;
        track.addOnRoutingChangedListener((AudioRouting.OnRoutingChangedListener) r -> routeChanged = true, main);
        // plugging a speaker into the USB-C port (adapter -> AUX) moves the engine onto it
        AudioDeviceCallback deviceCb = new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { routeChanged = true; }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { routeChanged = true; }
        };
        audioManager.registerAudioDeviceCallback(deviceCb, main);
        AudioDeviceInfo preferred = null;
        int activeFrames = block * 2;
        long nextRouteCheck = 0;
        int lastUnderruns = track.getUnderrunCount();

        new Thread(() -> {   // pre-load recorded banks so switching engines never glitches
            for (EngineProfile ep : EngineProfile.ALL) {
                if (ep.isRecorded()) {
                    try { loadBank(ep.cycleBank); } catch (Exception ignored) { }
                }
            }
        }, "bank-preload").start();

        int profileIdx = Live.profileIndex;
        EngineProfile profile = EngineProfile.ALL[profileIdx];
        EngineVoice voice = makeVoice(sr, profile);
        Drivetrain drive = new Drivetrain(profile);
        MasterBus bus = new MasterBus(sr);
        float[] buf = new float[block * 2];
        double dt = block / (double) sr;
        double fade = 0;
        long framesWritten = 0;
        AudioTimestamp ts = new AudioTimestamp();
        long nextLatencyCheck = 0;
        double latencySec = 0.15;
        double obdSpeedPrev = -1, obdAccel = 0;
        long lastSessionUpdate = 0;

        track.play();
        while (audioRunning) {
            if (Live.profileIndex != profileIdx) {
                profileIdx = Live.profileIndex;
                profile = EngineProfile.ALL[profileIdx];
                voice = makeVoice(sr, profile);
                drive.setProfile(profile);
                main.post(() -> updateSession(true));
            }

            // ---- inputs: demo, Tesla CAN (OBD) or phone sensors
            double speed, accel, throttle, regen, rev = Live.rev;
            long demoStart = Live.demoStartMs;
            ObdCanReader o = obd;
            if (demoStart != 0) {
                double t = (SystemClock.elapsedRealtime() - demoStart) / 1000.0;
                if (t > DemoDrive.LENGTH) { Live.demoStartMs = 0; t = DemoDrive.LENGTH; }
                double[] d = DemoDrive.at(t);
                speed = d[0];
                accel = d[1];
                rev = Math.max(d[2], rev);
                throttle = Math.max(0, accel) / 3.5;
                regen = accel < -0.22 ? Math.min(1, -accel / 2.6) : 0;
            } else if (o != null && o.pedalFresh()) {
                boolean canSpeed = o.speedFresh();
                speed = canSpeed ? o.speedMs() : motion.getSpeed();
                if (canSpeed) {
                    if (obdSpeedPrev >= 0) {
                        double a = (speed - obdSpeedPrev) / dt;
                        obdAccel += (a - obdAccel) * 0.04;
                    }
                    obdSpeedPrev = speed;
                    accel = obdAccel;
                } else {
                    accel = motion.getAccel();
                }
                double fullPedal = 0.35 + 0.65 * Math.max(0, Math.min(1, (Live.fullAccel - 1.0) / 7.0));
                throttle = Math.min(1, o.pedal() / fullPedal);
                int g = o.gear();
                if (g == ObdCanReader.GEAR_P || g == ObdCanReader.GEAR_N) {
                    speed = 0;                      // revving in Park: pedal = rev
                    rev = Math.max(rev, throttle);
                }
                if (o.torqueFresh() && o.torqueNm() < 0) regen = Math.min(1, -o.torqueNm() / 160.0);
                else regen = accel < -0.22 ? Math.min(1, -accel / 2.6) : 0;
                if (o.brake()) regen = Math.max(regen, 0.6);
            } else {
                speed = motion.getSpeed();
                accel = motion.getAccel();
                throttle = Math.max(0, accel) / Live.fullAccel;
                regen = accel < -0.22 ? Math.min(1, -accel / 2.6) : 0;
            }

            // ---- gearbox
            long now = SystemClock.elapsedRealtime();
            drive.manual = Live.manual || now < paddleUntil;
            int req = Live.shiftRequests.getAndSet(0);
            if (req != 0) {
                if (!Live.manual) paddleUntil = now + PADDLE_HOLD_MS;
                drive.manual = true;
                drive.requestShift(req);
            }
            drive.leadSec = Live.latencyComp ? Math.max(0.06, Math.min(0.32, latencySec)) : 0.06;
            drive.update(dt, speed, accel, throttle, regen, rev);
            double shiftPop = drive.consumeShiftPop();
            if (shiftPop > 0) voice.triggerPop(shiftPop);
            voice.setTarget(drive.rpm, drive.load);

            // ---- render
            double targetFade = (Live.muted || Live.paused) ? 0 : 1;
            fade += (targetFade - fade) * 0.20;
            voice.setVolume(Live.volume * fade);
            voice.renderStereo(buf, block);
            bus.setTone(Live.bassDb, Live.trebleDb);
            bus.setPerspective(Live.perspective);
            bus.process(buf, block, profile.loudness);
            track.write(buf, 0, block * 2, AudioTrack.WRITE_BLOCKING);
            framesWritten += block;

            if (routeChanged && now >= nextRouteCheck) {
                routeChanged = false;
                AudioDeviceInfo wired = findWiredOutput();
                if ((wired == null) != (preferred == null) || (wired != null && wired.getId() != preferred.getId())) {
                    preferred = wired;
                    track.setPreferredDevice(wired);   // null = back to the system default (car Bluetooth)
                    routeChanged = true;               // re-check once the new route is live
                    nextRouteCheck = now + 300;
                }
                AudioDeviceInfo dev = track.getRoutedDevice();
                if (dev == null) {              // not routed yet: play safe, look again shortly
                    routeChanged = true;
                    nextRouteCheck = now + 500;
                }
                boolean bt = dev == null || isBluetooth(dev);
                boolean usb = dev != null && isUsb(dev);
                Live.bluetoothOut = bt;
                Live.wiredOut = dev != null && !bt && dev.getType() != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
                // USB audio runs its own output with bigger periods than the phone speaker
                activeFrames = Math.min(capFrames, bt ? roundUp((int) (sr * 0.060), block)
                        : usb ? roundUp((int) (sr * 0.020), block) : block * 2);
                track.setBufferSizeInFrames(activeFrames);
                lastUnderruns = track.getUnderrunCount();
            }
            // any underrun (= a click) grows the queue: 1 burst on the speaker, 20 ms on Bluetooth
            int underruns = track.getUnderrunCount();
            if (underruns > lastUnderruns) {
                lastUnderruns = underruns;
                if (activeFrames < capFrames) {
                    int step = Live.bluetoothOut ? roundUp((int) (sr * 0.020), block) : block;
                    activeFrames = Math.min(capFrames, activeFrames + step);
                    track.setBufferSizeInFrames(activeFrames);
                }
            }

            // measure the real output latency (includes Bluetooth on Android 9+)
            if (now >= nextLatencyCheck) {
                nextLatencyCheck = now + 500;
                if (track.getTimestamp(ts)) {
                    double ahead = (framesWritten - ts.framePosition) / (double) sr;
                    double since = (System.nanoTime() - ts.nanoTime) / 1e9;
                    double lat = ahead - since;
                    if (lat > 0.005 && lat < 1.0) {
                        latencySec += (lat - latencySec) * 0.3;
                        Live.audioLatencyMs = (int) Math.round(latencySec * 1000);
                    }
                }
            }

            Live.speedKmh = speed * 3.6;
            Live.accel = accel;
            Live.throttle = throttle;
            Live.rpm = drive.rpm;
            Live.gear = drive.gear;
            Live.manualActive = drive.manual;
            Live.load = drive.load;
            Live.limiter = drive.limiterHit;
            Live.gps = motion.hasGps();
            Live.calibrated = motion.isCalibrated();

            if (session != null && now - lastSessionUpdate > 250) {
                lastSessionUpdate = now;
                main.post(() -> updateSession(false));
            }
        }
        audioManager.unregisterAudioDeviceCallback(deviceCb);
        track.stop();
        track.release();
    }

    private volatile boolean routeChanged;

    private static boolean isBluetooth(AudioDeviceInfo d) {
        if (d == null) return false;
        int t = d.getType();
        if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true;
        return Build.VERSION.SDK_INT >= 31
                && (t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_BLE_SPEAKER);
    }

    private static boolean isUsb(AudioDeviceInfo d) {
        int t = d.getType();
        return t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_DEVICE
                || t == AudioDeviceInfo.TYPE_USB_ACCESSORY;
    }

    /** A speaker plugged into the phone: USB-C audio adapter / USB DAC, or a headphone jack. */
    private AudioDeviceInfo findWiredOutput() {
        for (AudioDeviceInfo d : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (isUsb(d) || t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    || t == AudioDeviceInfo.TYPE_LINE_ANALOG || t == AudioDeviceInfo.TYPE_AUX_LINE) return d;
        }
        return null;
    }

    private static int roundUp(int frames, int block) { return ((frames + block - 1) / block) * block; }

    private EngineVoice makeVoice(int sr, EngineProfile p) {
        if (p.isRecorded()) {
            try {
                return new CycleEngine(sr, loadBank(p.cycleBank), p);
            } catch (Exception e) {
                android.util.Log.e("EngineSound", "could not load " + p.cycleBank, e);
                return new EngineSynth(sr, EngineProfile.ALL[EngineProfile.indexOf("Muscle V8")]);
            }
        }
        return new EngineSynth(sr, p);
    }

    private final HashMap<String, CycleBank> bankCache = new HashMap<>();

    private synchronized CycleBank loadBank(String name) throws IOException {
        CycleBank b = bankCache.get(name);
        if (b == null) {
            try (InputStream in = getAssets().open("cyc/" + name + ".bin")) {
                b = new CycleBank(in);
            }
            bankCache.put(name, b);
        }
        return b;
    }

    // ---------------------------------------------------------------- sensor callbacks

    @Override
    public void onSensorChanged(SensorEvent e) {
        int type = e.sensor.getType();
        if (type == Sensor.TYPE_GRAVITY) motion.onGravity(e.values);
        else if (type == Sensor.TYPE_LINEAR_ACCELERATION) motion.onLinearAccel(e.values, e.timestamp);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    @Override
    public void onLocationChanged(Location loc) {
        if (loc.hasSpeed()) motion.onGps(loc.getSpeed(), loc.getElapsedRealtimeNanos());
    }

    @Override public void onProviderEnabled(String provider) { }
    @Override public void onProviderDisabled(String provider) { }
    @Override public void onStatusChanged(String provider, int status, Bundle extras) { }

    @Override
    public void onDestroy() {
        audioRunning = false;
        if (audioThread != null) {
            try { audioThread.join(500); } catch (InterruptedException ignored) { }
        }
        if (obd != null) obd.stop();
        obd = null;
        if (sensors != null) sensors.unregisterListener(this);
        if (locations != null) locations.removeUpdates(this);
        if (sensorThread != null) sensorThread.quitSafely();
        if (audioManager != null && focusListener != null) {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
                audioManager.abandonAudioFocusRequest((AudioFocusRequest) focusRequest);
            } else {
                audioManager.abandonAudioFocus(focusListener);
            }
        }
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        Live.running = false;
        Live.demoStartMs = 0;
        Live.muted = false;
        Live.paused = false;
        Live.obdLive = false;
        super.onDestroy();
    }
}
