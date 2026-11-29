"""Engine rpm tracker for raw recordings.

Comb salience on the firing harmonics (with an anti-comb between them to stop
octave errors) + banded Viterbi smoothing from a known starting rpm, then phase
refinement by demodulating the firing harmonic.  The result is the crank-cycle
phase (cycles, 720 degrees each) at every sample, which the cycle extractor uses
to cut pitch-synchronous loops.
"""
import numpy as np
from scipy import signal

GRID_N = 900


def salience(x, sr, cyl, rpm_lo, rpm_hi, hop=0.005, nfft=8192, H=6, anti_w=0.5):
    """Comb over the firing-frequency harmonics (F = cyl * rpm / 120) minus an
    anti-comb halfway between them.  Whitened log spectrum."""
    hop_n = int(round(hop * sr))
    xp = np.concatenate([np.zeros(nfft // 2), x, np.zeros(nfft // 2)])
    f, t, Z = signal.stft(xp, sr, nperseg=nfft, noverlap=nfft - hop_n, boundary=None, padded=False, nfft=nfft * 2)
    fire_hi = rpm_hi / 120.0 * cyl
    keep = f < fire_hi * (H + 1) + 100
    f = f[keep]
    mag = np.log(np.abs(Z[keep]) + 1e-7)
    k = max(3, int(120 / (f[1] - f[0])) | 1)
    env = signal.fftconvolve(mag, np.ones((k, 1)) / k, mode='same')
    L = np.clip(mag - env, -3, 6)
    grid = np.exp(np.linspace(np.log(rpm_lo), np.log(rpm_hi), GRID_N))
    df = f[1] - f[0]

    def sample(freqs):
        b = freqs / df
        b0 = np.clip(np.floor(b).astype(int), 0, len(f) - 2)
        fr = (b - b0)[:, None]
        return L[b0] * (1 - fr) + L[b0 + 1] * fr

    S = np.zeros((GRID_N, L.shape[1]), dtype=np.float32)
    hs = np.arange(1, H + 1)
    hw = 1.0 / np.sqrt(hs)
    for gi, r in enumerate(grid):
        F = r / 120.0 * cyl
        comb = (sample(hs * F) * hw[:, None]).sum(0) / hw.sum()
        anti = (sample((hs - 0.5) * F) * hw[:, None]).sum(0) / hw.sum()
        S[gi] = comb - anti_w * anti
    return grid, t * 1.0 - (nfft // 2) / sr, S


def viterbi(grid, S, start_rpm=None, max_step=0.035, penalty=0.6):
    lg = np.log(grid)
    step = lg[1] - lg[0]
    band = int(np.ceil(2 * max_step / step))
    n, T = S.shape
    offs = np.arange(-band, band + 1)
    cost = -penalty * (offs * step / max_step) ** 2
    score = S[:, 0].astype(np.float64).copy()
    if start_rpm is not None:
        score -= 50.0 * ((lg - np.log(start_rpm)) / 0.08) ** 2
    back = np.zeros((n, T), dtype=np.int16)
    neg = -1e18
    for t in range(1, T):
        best = np.full(n, neg)
        arg = np.zeros(n, dtype=np.int16)
        for o, c in zip(offs, cost):
            # state i comes from i - o
            if o >= 0:
                cand = np.full(n, neg); cand[o:] = score[:n - o] + c
            else:
                cand = np.full(n, neg); cand[:o] = score[-o:] + c
            better = cand > best
            best[better] = cand[better]
            arg[better] = o
        back[:, t] = arg
        score = best + S[:, t]
    path = np.zeros(T, dtype=np.int64)
    path[-1] = int(np.argmax(score))
    for t in range(T - 1, 0, -1):
        path[t - 1] = path[t] - back[path[t], t]
    return grid[path]


def track(x, sr, cyl, rpm_lo=450, rpm_hi=8500, start_rpm=None):
    # long window resolves the closely spaced half-orders at idle, short window follows fast revs
    grid, t, S_long = salience(x, sr, cyl, rpm_lo, rpm_hi, nfft=16384)
    _, _, S_short = salience(x, sr, cyl, rpm_lo, rpm_hi, nfft=4096)
    n = min(S_long.shape[1], S_short.shape[1])
    t = t[:n]
    S = np.maximum(S_long[:, :n], S_short[:, :n])
    rpm = viterbi(grid, S, start_rpm)
    idx = np.searchsorted(grid, rpm).clip(0, len(grid) - 1)
    conf = S[idx, np.arange(S.shape[1])]
    return t * sr, rpm, conf


def refine_phase(x, sr, cyl, tc, rpm, bw=10.0):
    """Returns per-sample rpm and crank-cycle phase (in cycles, monotonic)."""
    n = len(x)
    rs = signal.savgol_filter(rpm, 15, 2) if len(rpm) > 15 else rpm
    rpm_s = np.interp(np.arange(n), tc, rs)
    fire = rpm_s / 120.0 * cyl
    psi = 2 * np.pi * np.cumsum(fire) / sr
    sos = signal.butter(2, bw, 'low', fs=sr, output='sos')
    z = signal.sosfiltfilt(sos, x * np.exp(-1j * psi))
    corr = np.unwrap(np.angle(z))
    amp = np.abs(z)
    wgt = amp / (np.percentile(amp, 95) + 1e-12)
    k = int(0.03 * sr)
    ker = np.ones(k) / k
    corr_s = signal.fftconvolve(corr * wgt, ker, 'same') / (signal.fftconvolve(wgt, ker, 'same') + 1e-9)
    psi2 = psi + corr_s
    cyc = psi2 / (2 * np.pi * cyl)
    inst_rpm = np.gradient(cyc) * sr * 120.0
    return inst_rpm, cyc, amp


def follow(x, sr, cyl, start_t, start_rpm, end_t=None, hop=0.005, nfft=4096, H=4, win=0.06, anti=0.5, reverse=False):
    """Greedy harmonic-comb follower: starting from a known rpm (e.g. idle), at
    each 5 ms frame pick the rpm within +-win of the previous one whose firing
    harmonics are strongest.  Far more robust than a global search because an
    engine can't jump octaves."""
    a = int(start_t * sr)
    b = len(x) if end_t is None else int(end_t * sr)
    seg = x[a:b]
    if reverse:
        # track backwards in time from an anchor at the END of the segment
        a, b = int(end_t * sr), int(start_t * sr)
        seg = x[a:b][::-1]
    hop_n = int(round(hop * sr))
    f, t, Z = signal.stft(seg, sr, nperseg=nfft, noverlap=nfft - hop_n, nfft=nfft * 4, boundary='zeros')
    L = np.log(np.abs(Z) + 1e-7)
    df = f[1] - f[0]
    hs = np.arange(1, H + 1)
    hw = 1.0 / np.sqrt(hs)
    rel = np.linspace(1 - win, 1 + win, 61)
    cur = start_rpm
    out = np.zeros(L.shape[1])
    for j in range(L.shape[1]):
        cand = cur * rel
        F = cand / 120.0 * cyl
        bins = np.clip(np.round(np.outer(F, hs) / df).astype(int), 0, len(f) - 1)
        sc = (L[bins, j] * hw).sum(1)
        abins = np.clip(np.round(np.outer(F, hs - 0.5) / df).astype(int), 0, len(f) - 1)
        sc -= anti * (L[abins, j] * hw).sum(1)
        # mild preference for staying put
        sc -= 0.6 * ((rel - 1) / win) ** 2
        cur = cand[np.argmax(sc)]
        out[j] = cur
    if reverse:
        tc = b - t * sr
        return tc[::-1], out[::-1]
    tc = a + t * sr
    return tc, out
