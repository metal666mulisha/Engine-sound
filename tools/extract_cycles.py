"""Builds pitch-synchronous "cycle loop" banks from real engine recordings.

For every recording we track the engine rpm (rpm_track.follow), lock the crank
phase with a demodulating PLL (rpm_track.refine_phase), then cut runs of C whole
engine cycles (720 degrees each) at many rpm points, separately for on-throttle
and off-throttle.  Each run is resampled to the crank-angle domain, made into a
seamless loop and phase-aligned with its neighbours, so the app can crossfade
between adjacent rpm loops with no phasing, no grain clicks and no pitch wobble.

Output: app/src/main/assets/cyc/<name>.bin (see CycleBank.java for the format).

Usage:  python3 tools/extract_cycles.py <raw wav dir> [engine ...]
The raw dir holds mono 44.1 kHz WAVs converted from sounds/raw/*.mp3
(ffmpeg -i in.mp3 -ac 1 -ar 44100 out.wav).
"""
import os
import struct
import sys

import numpy as np
from scipy import signal
from scipy.io import wavfile

sys.path.insert(0, os.path.dirname(__file__))
from rpm_track import follow, refine_phase  # noqa: E402

SR = 44100
ENGINES = {
    'fordgt_v8': dict(cyl=8, C=6, sources=[
        dict(file='19338_ford_gt_v8', track=dict(t0=2.0, rpm=750, t1=13.05),
             use=[('idle', 3.0, 8.0), ('on', 8.4, 13.0)]),
        dict(file='19338_ford_gt_v8', track=dict(t0=18.5, rpm=790, t1=25.8),
             use=[('idle', 18.6, 19.9), ('on', 20.1, 25.75)]),
        dict(file='19338_ford_gt_v8', track=dict(t0=31.0, rpm=780, t1=25.85, reverse=True),
             use=[('off', 25.9, 29.2), ('idle', 29.6, 30.9)]),
    ]),
    'volvo_i5': dict(cyl=5, C=6, sources=[
        dict(file='644878_volvo_s60_i5_ramp', track=dict(t0=0.5, rpm=3504),
             use=[('on', 11.2, 30.3), ('off', 30.9, 45.8)]),
    ]),
    'rover_i4': dict(cyl=4, C=6, sources=[
        dict(file='106553_rover216_i4', track=dict(t0=0.5, rpm=3371),
             use=[('auto', 4.5, 20.6), ('idle', 21.5, 25.0)]),
    ]),
}

BIN_RATIO = 1.055


def lanczos_interp(x, pos, a=4):
    """Band-limited fractional read of x at positions pos."""
    i0 = np.floor(pos).astype(np.int64)
    fr = pos - i0
    out = np.zeros(len(pos))
    for k in range(-a + 1, a + 1):
        idx = np.clip(i0 + k, 0, len(x) - 1)
        d = fr - k
        w = np.sinc(d) * np.sinc(d / a)
        out += x[idx] * w
    return out


def cycles_for_source(x, cyl, src):
    tr = src['track']
    rev = tr.get('reverse', False)
    tc, rpm = follow(x, SR, cyl, tr['t0'], tr['rpm'], end_t=tr.get('t1'), reverse=rev, anti=0.0)
    rpm = signal.savgol_filter(rpm, 9, 2)
    a = int(max(0, tc[0]))
    b = int(min(len(x), tc[-1]))
    seg = x[a:b]
    inst, cyc, amp = refine_phase(seg, SR, cyl, tc - a, rpm)
    # cycle boundaries at integer crossings of the crank-cycle phase
    k0 = int(np.ceil(cyc[0]))
    k1 = int(np.floor(cyc[-1]))
    ks = np.arange(k0, k1 + 1)
    bpos = np.interp(ks, cyc, np.arange(len(cyc)))  # fractional sample index within seg
    amp_n = amp / (np.percentile(amp, 90) + 1e-12)
    out = []
    for i in range(len(ks) - 1):
        s0, s1 = bpos[i], bpos[i + 1]
        r = 120.0 * SR / (s1 - s0)
        t = (a + 0.5 * (s0 + s1)) / SR
        q = float(np.mean(amp_n[int(s0):int(s1) + 1]))
        out.append(dict(s0=s0, s1=s1, rpm=r, t=t, q=q, k=i))
    # slope (rpm/s) from neighbours
    rp = np.array([c['rpm'] for c in out])
    tt = np.array([c['t'] for c in out])
    if len(rp) > 4:
        sl = np.gradient(signal.savgol_filter(rp, 7 if len(rp) > 7 else 3, 1), tt)
    else:
        sl = np.zeros(len(rp))
    for c, s in zip(out, sl):
        c['slope'] = float(s)
    modes = []
    for c in out:
        m = None
        for mode, u0, u1 in src['use']:
            if u0 <= c['t'] <= u1:
                if mode == 'auto':
                    m = 'on' if c['slope'] > 350 else ('off' if c['slope'] < -350 else None)
                else:
                    m = mode
        modes.append(m)
    for c, m in zip(out, modes):
        c['mode'] = m
    return seg, cyc, out


def build_layer(pool, C, want):
    """pool: list of (seg, cyc, cycles) per source.  want: 'on' or 'off'."""
    runs = []
    for si, (seg, cyc, cycles) in enumerate(pool):
        for i in range(len(cycles) - C):
            win = cycles[i:i + C + 1]
            ok = all(c['mode'] in (want, 'idle') for c in win)
            if not ok:
                continue
            r = np.array([c['rpm'] for c in win])
            m = float(np.exp(np.mean(np.log(r[:C]))))
            spread = float((r.max() - r.min()) / m)
            q = min(c['q'] for c in win)
            idle = sum(c['mode'] == 'idle' for c in win) / len(win)
            runs.append(dict(src=si, i=i, rpm=m, spread=spread, q=q, idle=idle))
    if not runs:
        return []
    rr = np.array([r['rpm'] for r in runs])
    lo, hi = np.percentile(rr, 0.5), np.percentile(rr, 99.8)
    centers = []
    c = lo
    while c <= hi * 1.001:
        centers.append(c)
        c *= BIN_RATIO
    chosen = []
    used = set()
    for R in centers:
        best, bs = None, 1e9
        for r in runs:
            key = (r['src'], r['i'])
            d = abs(np.log(r['rpm'] / R))
            if d > 0.035:
                continue
            s = d / 0.02 + r['spread'] / 0.04 + max(0, 0.35 - r['q']) * 10 + (0.5 if key in used else 0)
            if s < bs:
                bs, best = s, r
        if best is None:
            continue
        key = (best['src'], best['i'])
        if key in used:
            continue
        used.add(key)
        chosen.append(best)
    loops = []
    for r in chosen:
        seg, cyc, cycles = pool[r['src']]
        win = cycles[r['i']:r['i'] + C + 1]
        R = r['rpm']
        M = int(round(SR * 120.0 / R))  # points per cycle ~ 1:1 with the source
        ph0 = cyc[int(win[0]['s0'])] if False else None
        # crank phase at the first boundary is an integer by construction
        k_start = np.interp(win[0]['s0'], np.arange(len(cyc)), cyc)
        phases = k_start + np.arange((C + 1) * M) / M
        pos = np.interp(phases, cyc, np.arange(len(cyc)))
        arr = lanczos_interp(seg, pos)
        N = C * M
        X = M
        w = np.arange(X) / X
        loop = arr[:N].copy()
        loop[:X] = arr[:X] * w + arr[N:N + X] * (1 - w)
        loop -= loop.mean()
        loops.append(dict(rpm=R, M=M, data=loop, spread=r['spread']))
    return loops


def consistent(loop, C, cyl):
    """True if the loop's strongest firing-harmonic comb sits where its rpm label says
    (catches loops cut while the phase lock slipped)."""
    X = np.abs(np.fft.rfft(loop['data']))
    k0 = C * cyl
    best, bk = -1, k0
    for k in range(int(k0 * 0.6), int(k0 * 1.5) + 1):
        s = sum(X[k * h] for h in range(1, 4) if k * h < len(X))
        if s > best:
            best, bk = s, k
    return abs(bk / k0 - 1) < 0.03


def mean_cycle(loop, C, P=1024):
    d = signal.resample(loop['data'], C * P)
    return d.reshape(C, P).mean(0)


def align(loops, C, ref=None):
    """Rotate each loop (by a fraction of a cycle) to best match its lower neighbour."""
    P = 1024
    prev = ref
    for lp in loops:
        mc = mean_cycle(lp, C, P)
        if prev is not None:
            xc = np.fft.irfft(np.fft.rfft(mc) * np.conj(np.fft.rfft(prev)), P)
            sh = int(np.argmax(xc))  # mc is delayed by sh relative to prev
            frac = sh / P
            n = len(lp['data'])
            lp['data'] = np.roll(lp['data'], -int(round(frac * lp['M'])))
            mc = np.roll(mc, -sh)
        prev = mc
    return loops


def smooth_gains(loops):
    if len(loops) < 3:
        return
    lr = np.log([l['rpm'] for l in loops])
    db = 20 * np.log10([np.sqrt(np.mean(l['data'] ** 2)) + 1e-9 for l in loops])
    deg = 2 if len(loops) > 6 else 1
    fit = np.polyval(np.polyfit(lr, db, deg), lr)
    for l, d, f in zip(loops, db, fit):
        # keep a little of the natural variation, remove jumps between sources
        g = 10 ** ((f - d) * 0.85 / 20)
        l['data'] = l['data'] * g


def write_bank(path, cyl, C, on, off):
    with open(path, 'wb') as fh:
        fh.write(b'CYC1')
        fh.write(struct.pack('<iiiii', SR, cyl, C, len(on), len(off)))
        for layer in (on, off):
            for l in layer:
                d = np.clip(np.round(l['data'] * 32767), -32768, 32767).astype('<i2')
                fh.write(struct.pack('<fi', float(l['rpm']), len(d)))
                fh.write(d.tobytes())


def build(name, rawdir, outdir):
    cfg = ENGINES[name]
    cyl, C = cfg['cyl'], cfg['C']
    pool = []
    for src in cfg['sources']:
        sr, x = wavfile.read(os.path.join(rawdir, src['file'] + '.wav'))
        assert sr == SR, (src['file'], sr)
        x = x.astype(np.float64) / 32768.0
        if x.ndim == 2:
            x = x.mean(1)
        x = signal.sosfiltfilt(signal.butter(2, 22, 'hp', fs=SR, output='sos'), x)
        pool.append(cycles_for_source(x, cyl, src))
    on = build_layer(pool, C, 'on')
    off = build_layer(pool, C, 'off')
    n_on, n_off = len(on), len(off)
    on = [l for l in on if consistent(l, C, cyl)]
    off = [l for l in off if consistent(l, C, cyl)]
    if len(on) < n_on or len(off) < n_off:
        print(f'{name}: dropped {n_on - len(on)} on / {n_off - len(off)} off loops that failed the pitch check')
    on.sort(key=lambda l: l['rpm'])
    off.sort(key=lambda l: l['rpm'])
    align(on, C)
    # align off-throttle loops to the on-throttle loop of nearest rpm
    for l in off:
        if not on:
            break
        j = int(np.argmin([abs(np.log(o['rpm'] / l['rpm'])) for o in on]))
        align([l], C, ref=mean_cycle(on[j], C))
    smooth_gains(on)
    smooth_gains(off)
    peak = max(np.sqrt(np.mean(l['data'] ** 2)) for l in on)
    scale = 0.22 / peak
    off_scale = scale
    for l in on:
        l['data'] *= scale
    for l in off:
        l['data'] *= off_scale
    mx = max(np.abs(l['data']).max() for l in on + off)
    if mx > 0.98:
        for l in on + off:
            l['data'] *= 0.98 / mx
    os.makedirs(outdir, exist_ok=True)
    path = os.path.join(outdir, name + '.bin')
    write_bank(path, cyl, C, on, off)
    size = os.path.getsize(path)
    print(f'{name}: on {len(on)} loops {on[0]["rpm"]:.0f}-{on[-1]["rpm"]:.0f} rpm, '
          f'off {len(off)} loops {off[0]["rpm"]:.0f}-{off[-1]["rpm"]:.0f} rpm, {size / 1e6:.2f} MB'
          if on and off else f'{name}: on {len(on)} off {len(off)} {size / 1e6:.2f} MB')
    return on, off


if __name__ == '__main__':
    rawdir = sys.argv[1]
    names = sys.argv[2:] or list(ENGINES)
    out = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'assets', 'cyc')
    for n in names:
        build(n, rawdir, out)
