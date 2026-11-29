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
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;

public class EngineService extends Service implements SensorEventListener, LocationListener {
    public static final String ACTION_STOP = "com.tyson.enginesound.STOP";
    private static final String CHANNEL = "engine";
    private static final int NOTIF_ID = 1;

    private final MotionEstimator motion = new MotionEstimator();
    private SensorManager sensors;
    private LocationManager locations;
    private HandlerThread sensorThread;
    private PowerManager.WakeLock wakeLock;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private Thread audioThread;
    private volatile boolean audioRunning;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (Live.running) return START_STICKY;

        startInForeground();
        Live.running = true;
        motion.reset();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EngineSound:run");
        wakeLock.acquire(6 * 60 * 60 * 1000L);

        startSensors();
        startLocation();
        requestAudioFocus();
        startAudio();
        return START_STICKY;
    }

    private void startInForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Engine sound", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, EngineService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);

        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Engine Sound running")
                .setContentText(EngineProfile.ALL[Live.profileIndex].name)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= 29) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
            if (hasLocationPermission()) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
            startForeground(NOTIF_ID, n, type);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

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
        // SENSOR_DELAY_FASTEST with maxReportLatencyUs=0 disables FIFO batching for minimal sensor lag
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

    private void requestAudioFocus() {
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(change -> {
                    // phone calls etc. mute us; we come back when they finish
                    Live.muted = change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                            || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK;
                })
                .build();
        audioManager.requestAudioFocus(focusRequest);
    }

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

        // Match hardware burst size (typically 192 or 240 frames = 4-5 ms) + STEREO to unlock Android's FastMixer
        int nativeBurst = getNativeIntProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER, 192);
        final int block = Math.max(128, Math.min(512, nativeBurst));
        int minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT);
        int bufBytes = Math.max(minBuf, block * 2 * 4 * 4);

        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build())
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build();

        // Clamp active buffer to 2 native bursts (~8-10 ms) with automatic underrun protection
        int activeBursts = 2;
        int capFrames = track.getBufferCapacityInFrames();
        if (capFrames > 0) {
            track.setBufferSizeInFrames(Math.min(capFrames, block * activeBursts));
        }
        Live.audioLatencyMs = (int) Math.round(track.getBufferSizeInFrames() * 1000.0 / sr);
        int lastUnderruns = track.getUnderrunCount();

        // Pre-warm recorded banks on a background thread so profile switches never glitch
        new Thread(() -> {
            for (EngineProfile ep : EngineProfile.ALL) {
                if (ep.isRecorded()) {
                    try {
                        loadBank(ep.sampleOn);
                        if (ep.sampleOff != null) loadBank(ep.sampleOff);
                    } catch (Exception ignored) { }
                }
            }
        }, "bank-preload").start();

        int profileIdx = Live.profileIndex;
        EngineProfile profile = EngineProfile.ALL[profileIdx];
        EngineVoice synth = makeVoice(sr, profile);
        Drivetrain drive = new Drivetrain(profile);
        float[] buf = new float[block * 2];
        double dt = block / (double) sr;
        double fade = 0;

        track.play();
        while (audioRunning) {
            if (Live.profileIndex != profileIdx) {
                profileIdx = Live.profileIndex;
                profile = EngineProfile.ALL[profileIdx];
                synth = makeVoice(sr, profile);
                drive.setProfile(profile);
            }

            double speed, accel, rev;
            long demoStart = Live.demoStartMs;
            if (demoStart != 0) {
                double t = (SystemClock.elapsedRealtime() - demoStart) / 1000.0;
                if (t > DemoDrive.LENGTH) { Live.demoStartMs = 0; t = DemoDrive.LENGTH; }
                double[] d = DemoDrive.at(t);
                speed = d[0]; accel = d[1]; rev = Math.max(d[2], Live.rev);
            } else {
                speed = motion.getSpeed();
                accel = motion.getAccel();
                rev = Live.rev;
            }

            drive.update(dt, speed, accel, Live.fullAccel, rev);
            double shiftPop = drive.consumeShiftPop();
            if (shiftPop > 0) synth.triggerPop(shiftPop);
            synth.setTarget(drive.rpm, drive.load);

            // fast fade in on start, smooth mute on phone calls
            double targetFade = Live.muted ? 0 : 1;
            fade += (targetFade - fade) * 0.20;
            synth.setVolume(Live.volume * fade);
            synth.renderStereo(buf, block);
            track.write(buf, 0, block * 2, AudioTrack.WRITE_BLOCKING);

            // Auto-grow buffer by 1 burst (max 4) only if an underrun ever occurs
            if (activeBursts < 4) {
                int underruns = track.getUnderrunCount();
                if (underruns > lastUnderruns) {
                    lastUnderruns = underruns;
                    activeBursts++;
                    if (capFrames > 0) {
                        track.setBufferSizeInFrames(Math.min(capFrames, block * activeBursts));
                        Live.audioLatencyMs = (int) Math.round(track.getBufferSizeInFrames() * 1000.0 / sr);
                    }
                }
            }

            Live.speedKmh = speed * 3.6;
            Live.accel = accel;
            Live.rpm = drive.rpm;
            Live.gear = drive.gear;
            Live.load = drive.load;
            Live.gps = motion.hasGps();
            Live.calibrated = motion.isCalibrated();
        }
        track.stop();
        track.release();
    }

    private EngineVoice makeVoice(int sr, EngineProfile p) {
        if (p.isRecorded()) {
            try {
                SampleBank on = loadBank(p.sampleOn);
                SampleBank off = p.sampleOff != null ? loadBank(p.sampleOff) : null;
                return new SampleEngine(sr, on, off, p.cylinders);
            } catch (Exception e) {
                android.util.Log.e("EngineSound", "could not load samples", e);
                return new EngineSynth(sr, EngineProfile.ALL[2]);
            }
        }
        return new EngineSynth(sr, p);
    }

    private final java.util.HashMap<String, SampleBank> bankCache = new java.util.HashMap<>();

    private synchronized SampleBank loadBank(String dir) throws java.io.IOException {
        SampleBank b = bankCache.get(dir);
        if (b == null) {
            try (java.io.InputStream a = getAssets().open(dir + "/audio.raw");
                 java.io.InputStream m = getAssets().open(dir + "/rpm.txt")) {
                b = new SampleBank(a, m);
            }
            bankCache.put(dir, b);
        }
        return b;
    }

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
        if (sensors != null) sensors.unregisterListener(this);
        if (locations != null) locations.removeUpdates(this);
        if (sensorThread != null) sensorThread.quitSafely();
        if (audioManager != null && focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        Live.running = false;
        Live.demoStartMs = 0;
        Live.muted = false;
        super.onDestroy();
    }
}
