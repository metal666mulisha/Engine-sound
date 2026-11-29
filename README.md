# Engine Sound

Android app that plays a real-time engine sound through the car's speakers (Bluetooth),
driven by the phone's GPS + accelerometer — or, for zero-lag response, by the Tesla's own
accelerator pedal read off the CAN bus with a Bluetooth OBD adapter.

- **Download:** Releases → `latest` → `EngineSound.apk`  (branch builds go to the `preview` pre-release)

## Engines

**Real recordings** (played from pitch-synchronous cycle loops — see below):
Ford GT 5.4 V8, Blown Ford GT V8 (+ supercharger whine), Volvo 2.4 5-cyl, Turbo 5-cyl,
Rover 1.6 4-cyl, Turbo 4 Rally (real 4-cyl + turbo whistle, BOV and anti-lag pops).

**Synthesised:** F1 V10 (19,000 rpm), Supercharged LSA V8, Muscle V8, flat-plane Supercar V8,
Rotary 13B, Flat-6 GT3, Boxer 4 rumble (turbo), Inline-6, 2JZ turbo I6, Turbo 4 Rally,
Twin-turbo V6, V12 GT.

Every engine is loudness-matched (-14 LUFS on the demo drive) so switching never jumps in volume.

## Driving features

- Automatic gearbox with kickdown, or **manual**: shift with the on-screen − / +, the notification,
  or the **Tesla steering-wheel scroll button** (tilt left/right = previous/next track).
  In automatic, a shift holds manual for 8 s like real paddles.
- The car screen shows the engine and current gear as "now playing".
- Launch clutch slip, rev-matched downshift blips, ignition-cut upshift pops, rev limiter, overrun crackle.
- Sound perspective: **Exhaust** or **In the cabin**; bass and treble controls; look-ahead limiter.
- **Bluetooth delay compensation**: measures the real output delay (Bluetooth included) and
  predicts ahead by that much.
- **Tesla OBD (optional):** reads `DI_accelPedalPos` (0x118), `DI_vehicleSpeed` (0x257) and
  `DIR_torqueActual` (0x108) from the Model 3/Y vehicle CAN through an OBDLink MX+ or ELM327
  (Bluetooth Classic) on a Model 3/Y diagnostic cable. Read-only, silent monitor mode. Revs follow
  the pedal in Park; regen gives engine-braking crackle.
- "Play alongside music" lets Spotify keep playing (turns off the steering-wheel shifting).

Built automatically by GitHub Actions on every push.

## How the recorded engines work

`tools/rpm_track.py` tracks the engine rpm in a raw recording (harmonic-comb follower from a known
idle rpm, then a demodulating phase lock on the firing harmonic). `tools/extract_cycles.py` cuts
runs of 6 whole engine cycles (6 × 720°) at ~5% rpm steps, separately for on-throttle and
off-throttle, resamples them to the crank-angle domain, makes them seamless loops, phase-aligns
neighbours, and drops any loop whose pitch doesn't match its label. The app (`CycleEngine`) reads
all loops at one shared crank phase, so neighbouring rpm loops and the on/off layers crossfade
with no grain clicks, no phasing and continuous pitch.

```
ffmpeg -i sounds/raw/<file>.mp3 -ac 1 -ar 44100 /tmp/raw/<file>.wav
python3 tools/extract_cycles.py /tmp/raw            # writes app/src/main/assets/cyc/*.bin
```

## Sound credits

- Ford GT V8 — "fort_gt_001_mono_full.wav" by djbono, freesound.org/s/19338 — Sampling+ 1.0
- Volvo S60 2.4 5-cyl ramp — by el-bee (Arto Koivisto), freesound.org/s/644878 — CC BY-NC 4.0 (personal, non-commercial use)
- Rover 216 GSi — "car engine revving up to 7000 rpm" by Tomlija, freesound.org/s/106553

Source recordings live in `sounds/raw`; `tools/sound-ids.txt` + the *Fetch source recordings* workflow downloads more.
Tesla CAN signal definitions from the community Model 3 DBC (github.com/joshwardell/model3dbc).
