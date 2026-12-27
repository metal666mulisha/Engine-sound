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
