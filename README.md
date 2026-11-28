# Engine Sound

Android app that plays a real-time synthesised engine sound through the car's speakers
(Bluetooth), driven by the phone's GPS speed and accelerometer.

- **Download:** Releases → `latest` → `EngineSound.apk`
- Recorded engines (granular playback of real recordings): Ford GT V8, Volvo S60 5-cylinder
- Synth engines: Muscle V8, Supercar V8, Inline-6, Turbo 4 Rally, V12 GT
- Virtual 6-speed auto with kickdown, launch clutch slip, rev limiter, overrun crackle, turbo whistle / blow-off
- Learns phone orientation automatically by matching accelerometer to GPS speed changes
- HOLD TO REV when stopped; DEMO DRIVE plays a scripted drive for testing at home

Built automatically by GitHub Actions on every push to `main`.

## Sound credits

- Ford GT V8 — "fort_gt_001_mono_full.wav" by djbono, freesound.org/s/19338 — Sampling+ 1.0
- Volvo S60 2.4 5-cyl ramps — by el-bee (Arto Koivisto), freesound.org/s/644878 — CC BY-NC 4.0 (personal, non-commercial use)

Source recordings live in `sounds/raw`; `app/src/main/assets/*` are trimmed banks with a per-10 ms rpm map
(made by tracking the engine harmonics). `tools/sound-ids.txt` + the *Fetch source recordings* workflow downloads more.
