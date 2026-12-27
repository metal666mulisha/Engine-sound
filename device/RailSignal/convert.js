// ---- copied from the Rail Map app (tools/make_device_page.py) ----
const R = 6371000, rad = d => d * Math.PI / 180, deg = r => r * 180 / Math.PI;
const COL = { up: '', down: '', unk: '', shunt: '' };
let tracks = [], points = [], gradeFeats = [];
function hav(a, b) {
  const dl = rad(b[0] - a[0]), dn = rad(b[1] - a[1]);
  const h = Math.sin(dl / 2) ** 2 + Math.cos(rad(a[0])) * Math.cos(rad(b[0])) * Math.sin(dn / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(h));
}
function project(t, p) {
  const mx = 111320 * Math.cos(rad(p[0])), my = 110540;
  let best = { d: Infinity, along: 0, seg: 0 };
  const P = t.pts, C = t.cum, px = p[1] * mx, py = p[0] * my;
  for (let i = 0; i < P.length - 1; i++) {
    const ax = P[i][1] * mx, ay = P[i][0] * my, dx = P[i + 1][1] * mx - ax, dy = P[i + 1][0] * my - ay;
    const L2 = dx * dx + dy * dy;
    let u = L2 ? ((px - ax) * dx + (py - ay) * dy) / L2 : 0; u = u < 0 ? 0 : u > 1 ? 1 : u;
    const d = Math.hypot(px - ax - u * dx, py - ay - u * dy);
    if (d < best.d) best = { d, along: C[i] + u * (C[i + 1] - C[i]), seg: i };
  }
  return best;
}
function pointAt(t, along) {
  along = Math.max(0, Math.min(t.cum[t.cum.length - 1], along));
  let i = 0; while (i < t.cum.length - 2 && t.cum[i + 1] < along) i++;
  const s = t.cum[i + 1] - t.cum[i], u = s ? (along - t.cum[i]) / s : 0;
  return [t.pts[i][0] + u * (t.pts[i + 1][0] - t.pts[i][0]), t.pts[i][1] + u * (t.pts[i + 1][1] - t.pts[i][1])];
}
function mergeLines(raw) {
  const SAME = 25, MINLEN = 120, STEP = 30, CELL = 0.002;
  const lenOf = pts => { let L = 0; for (let i = 1; i < pts.length; i++) L += hav(pts[i - 1], pts[i]); return L; };
  const dens = pts => { // extra vertices every STEP m so coverage is checked along straights too
    const out = [pts[0]];
    for (let i = 1; i < pts.length; i++) {
      const a = pts[i - 1], b = pts[i], n = Math.ceil(hav(a, b) / STEP);
      for (let k = 1; k <= n; k++) out.push([a[0] + (b[0] - a[0]) * k / n, a[1] + (b[1] - a[1]) * k / n]);
    }
    return out;
  };
  const grid = new Map(), key = (la, lo) => Math.floor(la / CELL) + "," + Math.floor(lo / CELL);
  const addSegs = pts => { for (let i = 0; i < pts.length - 1; i++) {
    const a = pts[i], b = pts[i + 1];
    const k1 = key(Math.min(a[0], b[0]), Math.min(a[1], b[1])), k2 = key(Math.max(a[0], b[0]), Math.max(a[1], b[1]));
    const [r1, c1] = k1.split(",").map(Number), [r2, c2] = k2.split(",").map(Number);
    for (let r = r1; r <= r2; r++) for (let c = c1; c <= c2; c++) {
      const kk = r + "," + c; if (!grid.has(kk)) grid.set(kk, []); grid.get(kk).push([a, b]);
    }
  } };
  const near = p => {
    const r0 = Math.floor(p[0] / CELL), c0 = Math.floor(p[1] / CELL);
    const mx = 111320 * Math.cos(rad(p[0])), my = 110540, px = p[1] * mx, py = p[0] * my;
    for (let r = r0 - 1; r <= r0 + 1; r++) for (let c = c0 - 1; c <= c0 + 1; c++) {
      for (const [a, b] of grid.get(r + "," + c) || []) {
        const ax = a[1] * mx, ay = a[0] * my, dx = b[1] * mx - ax, dy = b[0] * my - ay, L2 = dx * dx + dy * dy;
        let u = L2 ? ((px - ax) * dx + (py - ay) * dy) / L2 : 0; u = u < 0 ? 0 : u > 1 ? 1 : u;
        if (Math.hypot(px - ax - u * dx, py - ay - u * dy) < SAME) return true;
      }
    }
    return false;
  };
  const out = [];
  raw.map(r => ({ ...r, len: lenOf(r.pts) })).sort((a, b) => b.len - a.len).forEach(r => {
    const pts = dens(r.pts), cov = pts.map(near);
    let i = 0;
    while (i < pts.length) {
      if (cov[i]) { i++; continue; }
      let j = i; while (j + 1 < pts.length && !cov[j + 1]) j++;
      const run = pts.slice(Math.max(0, i - 1), Math.min(pts.length, j + 2)); // reach back onto the line it branches from
      if (lenOf(run) >= MINLEN) { out.push({ route: r.route, pts: run }); addSegs(run); }
      i = j + 1;
    }
  });
  return out;
}
const DUAL = new Set("HP DL PS JB JN YN BM HD BO BK WO WA BR MI TH SW BY CA MR BL CD MA IP WT ME IN".split(" "));
const ROLE_OF = { RE15: "main line", RE17: "loop", MJ23: "balloon exit", SI17: "balloon", SI22: "balloon exit", SI24: "main line", SI26: "loop", WT55: "Angle", WT56: "main line", LT26: "balloon exit", LT24: "loop", BA23: "balloon exit" };
const FLIP = new Set(["EC", "SC", "BW", "LR"]);
const DIR30 = {"RE39":"D","RE41":"D","NG36":"D","GA38":"D","MN38":"D","BA36":"U","BA52":"D","BD44":"D","BK31":"U","CA32":"U","CA42":"D","CA51":"U","CA52":"D","CA53":"U","CA54":"D","CA62":"D","CA63":"D","CA64":"U","CA65":"U","CA66":"D","CA67":"D","CA71":"D","CA72":"D","CA73":"D","CA74":"U","CA75":"U","CA76":"U","DL35":"D","DL37":"U","DL38":"U","DL39":"U","DL42":"D","DL51":"U","DL52":"U","DL53":"U","DL54":"D","DS86":"D","ER40":"D","GC36":"D","HD43":"D","HD44":"D","HP30":"U","HP35":"D","HP36":"D","HP37":"D","IP35":"D","JB31":"U","JB32":"U","JB33":"U","JB34":"U","JB37":"D","JB38":"D","JB41":"D","JB42":"D","JB51":"D","JB52":"D","JB53":"D","JB54":"D","JB55":"D","JB56":"D","JB59":"D","JB60":"D","JB63":"U","JB64":"U","JB67":"D","JB68":"D","JB71":"U","JB72":"U","JB73":"U","JB74":"U","JB75":"U","JB76":"U","JB77":"U","LT39":"D","LT51":"D","MI42":"D","MO55":"D","MO56":"D","NP38":"D","PD44":"D","SI34":"U","SI38":"D","WA39":"D","WA54":"D","WA55":"U","WT51":"D","WT55":"U","WT56":"U","YN31":"U","YN33":"U","YN34":"U","YN37":"U","YN38":"U","YN39":"D","YN40":"D","YN41":"U","YN42":"D","YN51":"U","YN52":"D","YN54":"D","YN55":"D","YN56":"U","YN57":"U","YN59":"D","YN61":"U","YN65":"U","YN66":"D","YN78":"D","YN90":"U","YN91":"D","YN92":"D"};
function sigInfo(p) {
  const m = /^([A-Za-z]{2})(\d+)/.exec(p.name || ""); if (!m) return { dir: "", role: "", col: COL.unk };
  const loc = m[1].toUpperCase(), n = +m[2];
  let dir = n >= 13 && n <= 20 ? "U" : n >= 21 && n <= 29 ? "D" : (DIR30[loc + n] || "");
  // Newlands line (Abbot Point - North Goonyella maps): numbering runs the other way, 13-20 are Down
  if ((FLIP.has(loc) || (loc === "NG" && ((n >= 15 && n <= 20) || n === 27))) && n <= 29) dir = dir === "U" ? "D" : dir === "D" ? "U" : dir;
  // dual-line sections (route maps label an Up line and a Down line): no main/loop, say which line instead
  let role = p.line === "up" ? "Up line" : p.line === "down" ? "Down line" : p.line === "angle" ? "Angle" : ROLE_OF[loc + n] ? ROLE_OF[loc + n] : DUAL.has(loc) ? "" :
    ({ 14: "home", 16: "main line", 18: "loop", 27: "home", 25: "main line", 23: "loop" }[n] || "");
  if (p.shunt && !role) role = "shunt";
  const col = p.shunt ? (COL.shunt || COL.unk) : dir === "U" ? COL.up : dir === "D" ? COL.down : COL.unk;
  const words = [dir === "U" ? "Up" : dir === "D" ? "Down" : "Direction unknown", p.approach ? (role ? "approach to " + role : "approach") : role].filter(Boolean);
  return { dir, role, col, tag: (dir === "U" ? "UP" : dir === "D" ? "DOWN" : "?") + (role ? " · " + (p.approach ? "appr " : "") + role.replace(" line", role.startsWith("Up") || role.startsWith("Down") ? " line" : "") : p.approach ? " · appr" : ""), text: words.join(" · ") };
}
function linkAt(t, atEnd) {
  const key = atEnd ? "_linkE" : "_linkS";
  if (t[key] !== undefined) return t[key];
  const L = t.cum[t.cum.length - 1], p = atEnd ? t.pts[t.pts.length - 1] : t.pts[0], back = pointAt(t, atEnd ? L - 150 : 150);
  let best = null;
  for (const o of tracks) { if (o === t) continue;
    const pr = project(o, p); if (pr.d > 40 || (best && pr.d >= best.d)) continue;
    // carry on in whichever direction along o moves away from the section we're leaving
    const fwdP = pointAt(o, pr.along + 60), bwdP = pointAt(o, pr.along - 60);
    const dirN = hav(fwdP, back) > hav(bwdP, back) + 5 ? 1 : hav(bwdP, back) > hav(fwdP, back) + 5 ? -1 : 0;
    if (!dirN) continue;
    best = { t: o, along: pr.along, dir: dirN, d: pr.d };
  }
  return (t[key] = best);
}
function fwdAt(t, along, hopped) {
  const near = (t.facing || []).slice().sort((a, b) => Math.abs(a.along - along) - Math.abs(b.along - along)).slice(0, 3);
  if (!near.length) {
    if (hopped) return "";
    const L = t.cum[t.cum.length - 1];
    for (const atEnd of (along > L / 2 ? [true, false] : [false, true])) {
      const ln = linkAt(t, atEnd);
      if (!ln) continue;
      const f = fwdAt(ln.t, ln.along, true);
      if (f) { const s = atEnd ? ln.dir : -ln.dir; return s > 0 ? f : f === "U" ? "D" : "U"; }
    }
    return "";
  }
  if (near[0] && Math.abs(near[0].along - along) < 60) return sigInfo(near[0]).dir; // right at a signal you logged
  const v = near.reduce((s, q) => s + (sigInfo(q).dir === "U" ? 1 : -1), 0);
  return v > 0 ? "U" : v < 0 ? "D" : "";
}
function attachGrades(t) {
  const STEP = 30, MAXD = 40, PAD = 0.001, out = [];
  let minLa = 90, maxLa = -90, minLo = 180, maxLo = -180;
  for (const p of t.pts) {
    if (p[0] < minLa) minLa = p[0]; if (p[0] > maxLa) maxLa = p[0];
    if (p[1] < minLo) minLo = p[1]; if (p[1] > maxLo) maxLo = p[1];
  }
  minLa -= PAD; maxLa += PAD; minLo -= PAD; maxLo += PAD;
  const ordered = gradeFeats.slice().sort((a, b) => (b.route === t.route) - (a.route === t.route));
  const addSpan = (a0, a1, grade, rise, checked) => {
    let segs = [[a0, a1]];
    for (const o of out) {
      const next = [];
      for (const [s0, s1] of segs) {
        if (s1 <= o.a0 || s0 >= o.a1) { next.push([s0, s1]); continue; }
        if (s0 < o.a0) next.push([s0, o.a0]);
        if (s1 > o.a1) next.push([o.a1, s1]);
      }
      segs = next;
    }
    for (const [s0, s1] of segs) {
      if (s1 - s0 >= 35) out.push({ a0: s0, a1: s1, grade, rise, checked });
    }
  };
  for (const g of ordered) {
    if (g.pts.length < 2) continue;
    let gMinLa = 90, gMaxLa = -90, gMinLo = 180, gMaxLo = -180;
    for (const p of g.pts) {
      if (p[0] < gMinLa) gMinLa = p[0]; if (p[0] > gMaxLa) gMaxLa = p[0];
      if (p[1] < gMinLo) gMinLo = p[1]; if (p[1] > gMaxLo) gMaxLo = p[1];
    }
    if (gMaxLa < minLa || gMinLa > maxLa || gMaxLo < minLo || gMinLo > maxLo) continue;
    const samples = [g.pts[0]];
    for (let i = 1; i < g.pts.length; i++) {
      const a = g.pts[i - 1], b = g.pts[i], n = Math.max(1, Math.ceil(hav(a, b) / STEP));
      for (let k = 1; k <= n; k++) samples.push([a[0] + (b[0] - a[0]) * k / n, a[1] + (b[1] - a[1]) * k / n]);
    }
    const pr = samples.map(pt => (pt[0] < minLa || pt[0] > maxLa || pt[1] < minLo || pt[1] > maxLo) ? { d: 999, along: 0 } : project(t, pt));
    let i = 0;
    while (i < pr.length) {
      if (pr[i].d > MAXD) { i++; continue; }
      let j = i;
      while (j + 1 < pr.length && pr[j + 1].d <= MAXD) j++;
      if (j > i) {
        let runLen = 0;
        for (let k = i + 1; k <= j; k++) runLen += hav(samples[k - 1], samples[k]);
        const da = pr[j].along - pr[i].along;
        if (Math.abs(da) >= 35 && Math.abs(da) >= 0.55 * runLen) {
          addSpan(Math.min(pr[i].along, pr[j].along), Math.max(pr[i].along, pr[j].along),
                  g.grade || "", (g.rise || 0) * Math.sign(da), !!g.checked);
        }
      }
      i = j + 1;
    }
  }
  return out.sort((a, b) => a.a0 - b.a0);
}
// ---- network.geojson -> rail.bin for the T-Display-S3 (same rules as the phone app) ----
// Layout (little-endian, every field 4 bytes):
//   header : "RSG1", version(3), nT, nP, nS, nK, nF, lat0, lon0, nG
//   track  : p0, pn, len, linkE, linkEAlong, linkEDir, linkS, linkSAlong, linkSDir, s0, sn, k0, kn, f0, fn, g0  (16 fields)
//   point  : dlat, dlon, cum            (dlat/dlon relative to lat0/lon0)
//   signal : name[8], along, facing, dirc, role, flags (1 approach, 2 adjacent, 16 branch + owner section+1 in bits 8+), pair (next mate in pair/triple ring), dlat, dlon
//   peg    : along, km
//   feat   : along, kind, name[20]
//   grade  : track, a0, a1, n, rise   (n: 1 in n, 0 = no figure, -1 = level; rise +1/-1 along the section)
const ROLE_CODE = { "home": 1, "main line": 2, "loop": 3, "Up line": 4, "Down line": 5, "balloon exit": 6, "Angle": 7, "shunt": 8, "balloon": 9 };
const ROLE_RANK = { "Up line": 1, "main line": 2, "balloon exit": 2, "home": 3, "Angle": 4, "Down line": 5, "loop": 6, "balloon": 7, "shunt": 8 };
const FEAT_CODE = { speed: 1, neutral: 2, crossing: 3, other: 4 };

function buildNetwork(gj) {
  tracks = []; points = []; gradeFeats = [];
  const raw = [];
  for (const f of gj.features) {
    if (!f.geometry || f.geometry.type !== "LineString") continue;
    const p = f.properties || {}, pts = f.geometry.coordinates.map(c => [c[1], c[0]]);
    if (p.kind === "grade") { gradeFeats.push({ ...p, pts }); continue; }
    if (pts.length > 1) raw.push({ route: p.route || "Track", pts });
  }
  for (const m of mergeLines(raw)) {
    const cum = [0];
    for (let i = 1; i < m.pts.length; i++) cum.push(cum[i - 1] + hav(m.pts[i - 1], m.pts[i]));
    tracks.push({ route: m.route, pts: m.pts, cum });
  }
  for (const f of gj.features) {
    if (!f.geometry || f.geometry.type !== "Point") continue;
    const p = f.properties || {}, ll = [f.geometry.coordinates[1], f.geometry.coordinates[0]];
    let bt = null, bp = null;
    for (const t of tracks) {
      const pr = project(t, ll), score = pr.d - (t.route === p.route ? 40 : 0);
      if (!bp || score < bp.score) { bt = t; bp = { ...pr, score }; }
    }
    points.push({ ...p, ll, track: bt, along: bp ? bp.along : 0 });
  }
  const NEAR = 35;
  const onTrack = (t, kinds) => {
    const out = [];
    for (const q of points) {
      if (!kinds.includes(q.kind)) continue;
      let along, d;
      if (q.track === t) { along = q.along; d = 0; } else { const pr = project(t, q.ll); along = pr.along; d = pr.d; }
      if (d <= NEAR) out.push(q.track === t ? q : { ...q, along, track: t });
    }
    out.sort((a, b) => a.along - b.along);
    return out.filter((q, i) => !out.slice(Math.max(0, i - 6), i).some(r =>
      r.kind === q.kind && String(r.name) === String(q.name) && Math.abs(r.along - q.along) < 150));
  };
  for (const t of tracks) {
    t.sig = onTrack(t, ["signal"]);
    t.km = onTrack(t, ["km"]);
    t.feat = onTrack(t, ["speed", "neutral", "crossing", "other"]);
    t.grades = attachGrades(t);
    t.facing = t.sig.filter(q => q.route === t.route && !q.flag && !q.adjacent && !q.filled && sigInfo(q).dir);
  }
}

// branch signal: the section carrying the recording it was logged on (nearest one with that route name)
function ownerOf(s) {
  let best = -1, bd = 1e9;
  for (const t of tracks) if (t.route === s.route) { const d = project(t, s.ll).d; if (d < bd) { bd = d; best = t.idx; } }
  return best;
}
function convert(gj) {
  buildNetwork(gj);
  if (!tracks.length) throw new Error("No track lines in this file");
  let la = 0, lo = 0, n = 0;
  for (const t of tracks) for (const p of t.pts) { la += p[0]; lo += p[1]; n++; }
  const lat0 = Math.fround(la / n), lon0 = Math.fround(lo / n);
  const T = [], P = [], S = [], K = [], Fe = [], G = [];
  for (const t of tracks) { t.idx = T.length; T.push(t); }
  for (const t of tracks) {
    t.p0 = P.length; for (let i = 0; i < t.pts.length; i++) P.push([t.pts[i][0] - lat0, t.pts[i][1] - lon0, t.cum[i]]);
    t.s0 = S.length;
    const sortedSig = t.sig.slice().sort((a, b) => Math.abs(a.along - b.along) > 1 ? a.along - b.along : (ROLE_RANK[sigInfo(a).role] || 9) - (ROLE_RANK[sigInfo(b).role] || 9));
    for (const s of sortedSig) {
      let facing;
      if (s.route === t.route && typeof s.flag === "boolean") facing = s.flag ? -1 : 1;
      else { const sd = sigInfo(s).dir, f = fwdAt(t, s.along); facing = !sd || !f ? 0 : sd === f ? 1 : -1; }
      const si = sigInfo(s);
      S.push({ s, t, along: s.along, facing, dirc: si.dir === "U" ? 1 : si.dir === "D" ? 2 : 0, role: ROLE_CODE[si.role] || 0,
        flags: (s.approach ? 1 : 0) | (s.adjacent ? 2 : 0) | (s.shunt ? 4 : 0) | (s.branch ? 16 | ((ownerOf(s) + 1) << 8) : 0), pair: -1 });
    }
    // pairs (2 signals on one spot) and triples (3 signals with 3 distinct roles, e.g. Angle / Up / Down)
    // linked as a circular ring via `pair`
    const mine = S.slice(t.s0);
    for (const a of mine) {
      if (a.pair >= 0) continue;
      const mates = mine.filter(b => b !== a && b.pair < 0 && Math.abs(b.along - a.along) < 60 && a.facing === b.facing && hav(b.s.ll, a.s.ll) < 15 && (!a.dirc || !b.dirc || a.dirc === b.dirc));
      if (mates.length === 1) { a.pair = S.indexOf(mates[0]); mates[0].pair = S.indexOf(a); }
      else if (mates.length === 2 && hav(mates[0].s.ll, mates[1].s.ll) < 15) {
        const grp = [a, mates[0], mates[1]], roles = grp.map(x => x.role);
        if (roles.every(Boolean) && new Set(roles).size === 3) {
          const idx = grp.map(x => S.indexOf(x));
          grp[0].pair = idx[1]; grp[1].pair = idx[2]; grp[2].pair = idx[0];
        }
      }
    }
    t.k0 = K.length;
    for (const k of t.km) { const v = typeof k.km === "number" ? k.km : parseFloat(k.name); if (isFinite(v)) K.push([k.along, v]); }
    t.f0 = Fe.length;
    for (const f of t.feat) Fe.push([f.along, FEAT_CODE[f.kind] || 4, f.kind === "other" && f.name ? String(f.name).slice(0, 19) : ""]);
    t.g0 = G.length;
    for (const g of t.grades) G.push([t.idx, g.a0, g.a1, g.grade === "LEVEL" ? -1 : g.grade ? parseInt(g.grade.slice(3)) || 0 : 0, g.rise]);
    t.sn = S.length - t.s0; t.kn = K.length - t.k0; t.fn = Fe.length - t.f0;
  }
  const HDR = 10 * 4, GR = 20, TR = 16 * 4, PT = 12, SG = 8 + 8 * 4, PG = 8, FT = 28;
  const size = HDR + T.length * TR + P.length * PT + S.length * SG + K.length * PG + Fe.length * FT + G.length * GR;
  const buf = new ArrayBuffer(size), dv = new DataView(buf);
  let o = 0;
  const i32 = v => { dv.setInt32(o, v, true); o += 4; }, f32 = v => { dv.setFloat32(o, v, true); o += 4; };
  "RSG1".split("").forEach(c => { dv.setUint8(o++, c.charCodeAt(0)); });
  i32(3); i32(T.length); i32(P.length); i32(S.length); i32(K.length); i32(Fe.length); f32(lat0); f32(lon0); i32(G.length);
  for (const t of T) {
    const lE = linkAt(t, true), lS = linkAt(t, false);
    i32(t.p0); i32(t.pts.length); f32(t.cum[t.cum.length - 1]);
    i32(lE ? lE.t.idx : -1); f32(lE ? lE.along : 0); i32(lE ? lE.dir : 0);
    i32(lS ? lS.t.idx : -1); f32(lS ? lS.along : 0); i32(lS ? lS.dir : 0);
    i32(t.s0); i32(t.sn); i32(t.k0); i32(t.kn); i32(t.f0); i32(t.fn); i32(t.g0);
  }
  for (const p of P) { f32(p[0]); f32(p[1]); f32(p[2]); }
  for (const s of S) {
    const nm = String(s.s.name || "").slice(0, 7);
    for (let i = 0; i < 8; i++) dv.setUint8(o + i, i < nm.length ? nm.charCodeAt(i) & 0x7f : 0);
    o += 8;
    f32(s.along); i32(s.facing); i32(s.dirc); i32(s.role); i32(s.flags); i32(s.pair); f32(s.s.ll[0] - lat0); f32(s.s.ll[1] - lon0);
  }
  for (const k of K) { f32(k[0]); f32(k[1]); }
  for (const f of Fe) {
    f32(f[0]); i32(f[1]);
    const nm = f[2] || "";
    for (let i = 0; i < 20; i++) dv.setUint8(o + i, i < nm.length ? nm.charCodeAt(i) & 0x7f : 0);
    o += 20;
  }
  for (const g of G) { i32(g[0]); f32(g[1]); f32(g[2]); i32(g[3]); i32(g[4]); }
  const len = T.reduce((a, t) => a + t.cum[t.cum.length - 1], 0);
  return { buf, stats: `${T.length} line sections · ${(len / 1000).toFixed(0)} km · ${S.length} signals · ${K.length} km pegs · ${G.length} gradient sections` };
}
if (typeof module !== "undefined") module.exports = { convert };
