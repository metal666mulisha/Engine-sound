// Rail Signal - track logic (plain C++, no Arduino calls, so it can be tested on a PC too)
// Mirrors the Rail Map phone app: km between pegs, signals facing you, Up/Down, road pairs,
// carrying on into the next line section.
#pragma once
#include <stdint.h>
#include <string.h>
#include <math.h>
#include <stdio.h>

namespace rail {

#pragma pack(push, 1)
struct Header { char magic[4]; int32_t version, nT, nP, nS, nK, nF; float lat0, lon0; int32_t nG; };
struct Track  { int32_t p0, pn; float len; int32_t lE; float lEAlong; int32_t lEDir; int32_t lS; float lSAlong; int32_t lSDir;
                int32_t s0, sn, k0, kn, f0, fn, g0; };
struct Pt     { float dlat, dlon, cum; };
struct Sig    { char name[8]; float along; int32_t facing, dirc, role, flags, pair; float dlat, dlon; };
struct Peg    { float along, km; };
struct Feat   { float along; int32_t kind; char name[20]; };
struct Grade  { int32_t t; float a0, a1; int32_t n, rise; };   // n: 1 in n, 0 = no figure, -1 = level
#pragma pack(pop)

enum Role { R_NONE = 0, R_HOME, R_MAIN, R_LOOP, R_UPLINE, R_DOWNLINE, R_EXIT, R_ANGLE, R_SHUNT, R_BALLOON };
static const char* roleText(int r) {
  switch (r) { case R_HOME: return "home"; case R_MAIN: return "main"; case R_LOOP: return "loop";
               case R_UPLINE: return "Up line"; case R_DOWNLINE: return "Down line"; case R_EXIT: return "balloon exit";
               case R_ANGLE: return "Angle"; case R_SHUNT: return "shunt"; case R_BALLOON: return "balloon"; default: return ""; }
}
inline const char* roleShort(int r) {
  switch (r) { case R_HOME: return "home"; case R_MAIN: return "main"; case R_LOOP: return "loop";
               case R_UPLINE: return "Up"; case R_DOWNLINE: return "Dn"; case R_EXIT: return "exit";
               case R_ANGLE: return "Ang"; case R_SHUNT: return "shnt"; case R_BALLOON: return "bln"; default: return ""; }
}
inline int roleRank(int r) {
  switch (r) { case R_UPLINE: return 1; case R_MAIN: case R_EXIT: return 2; case R_HOME: return 3;
               case R_ANGLE: return 4; case R_DOWNLINE: return 5; case R_LOOP: return 6; case R_BALLOON: return 7; case R_SHUNT: return 8; default: return 9; }
}
// Crossing-loop ends where the loop sits on the driver's LEFT (looking out the cab in the signal's facing direction)
inline bool isLoopLeft(const char* name, char sDir) {
  const char a = name[0] >= 'a' ? name[0] - 32 : name[0];
  const char b = name[1] >= 'a' ? name[1] - 32 : name[1];
  #define LL(c1, c2, d) (a == (c1) && b == (c2) && sDir == (d))
  return LL('E','C','D') || LL('S','C','D') || LL('L','R','D') || LL('M','O','U') ||
         LL('V','A','U') || LL('M','M','D') || LL('B','G','U') || LL('R','M','D') ||
         LL('W','R','U') || LL('P','D','U') || LL('H','W','U') || LL('L','T','D');
  #undef LL
}
inline int cabSideRank(const Sig* s, char travel) {
  const char a = s->name[0] >= 'a' ? s->name[0] - 32 : s->name[0];
  const char b = s->name[1] >= 'a' ? s->name[1] - 32 : s->name[1];
  const char sDir = s->dirc == 1 ? 'U' : s->dirc == 2 ? 'D' : 0;
  const char vDir = travel ? travel : (sDir ? sDir : 'U');
  const int r = s->role;
  if (r == R_BALLOON) return vDir == 'U' ? 0 : 3;
  if (r == R_EXIT && a == 'S' && b == 'I') return vDir == 'D' ? 3 : 0;
  if (r == R_UPLINE || r == R_DOWNLINE || r == R_ANGLE || (a == 'W' && b == 'T' && r == R_MAIN)) {
    if (vDir == 'D') return r == R_DOWNLINE ? 1 : (r == R_UPLINE || r == R_MAIN) ? 2 : (a == 'C' && b == 'A' ? 3 : 0);
    return r == R_ANGLE ? (a == 'C' && b == 'A' ? 0 : 3) : (r == R_UPLINE || r == R_MAIN) ? 1 : 2;
  }
  if (r == R_LOOP || r == R_MAIN || r == R_EXIT) {
    bool ll = isLoopLeft(s->name, sDir ? sDir : vDir);
    if (travel && sDir && travel != sDir) ll = !ll;
    return r == R_LOOP ? (ll ? 1 : 2) : (ll ? 2 : 1);
  }
  return roleRank(r) + 3;
}
static const char* featText(int k) {
  switch (k) { case 1: return "Station prot. magnet"; case 2: return "Neutral section"; case 3: return "Protected LX"; default: return "Marker"; }
}
static const char* featText(const Feat* f) {
  return (f && f->kind == 4 && f->name[0]) ? f->name : featText(f ? f->kind : 0);
}

struct Item { const Sig* s = nullptr; const Feat* f = nullptr; float dist = 0; const Grade* g = nullptr; int gs = 0; };
// gradient as seen going your way: sign +1 rising, -1 falling, 0 level/unknown
static int gradeSign(const Grade* g, int dir) { return g->n == -1 ? 0 : g->rise * dir; }
static void gradeText(const Grade* g, int sign, char* out, int len) {
  if (g->n == -1 || (!sign && g->n <= 0)) { snprintf(out, len, "Level"); return; }
  if (g->n > 0) snprintf(out, len, "1 in %d %s", (int)g->n, sign > 0 ? "rising" : sign < 0 ? "falling" : "");
  else snprintf(out, len, "%s", sign > 0 ? "Rising" : "Falling");
}

struct View {
  bool fix = false, onTrack = false;
  float offBy = 0;            // metres to nearest line when off track
  int t = -1; float along = 0; int dir = 0;   // dir: +1/-1 along the section, 0 = not known yet
  bool kmOk = false, kmApprox = false; float km = 0; int kmSlope = 0;
  char travel = 0;            // 'U' / 'D' / 0
  Item next; Item list[5]; int nList = 0;
  const Sig* passed = nullptr; float passedDist = 0;
  const Sig* roadGrp[3] = {}; int nRoad = 0; const Sig* pick = nullptr; bool pickManual = false;
  float speed = 0;            // m/s
  const Grade* grade = nullptr; int gradeSign = 0;
};

class Engine {
 public:
  bool allSigs = false;

  bool load(const uint8_t* data, size_t size) {
    ok = false;
    if (size < sizeof(Header)) return false;
    h = (const Header*)data;
    if (memcmp(h->magic, "RSG1", 4) != 0 || h->version != 3) return false;
    size_t need = sizeof(Header) + h->nT * sizeof(Track) + h->nP * sizeof(Pt) + h->nS * sizeof(Sig) + h->nK * sizeof(Peg) + h->nF * sizeof(Feat) + h->nG * sizeof(Grade);
    if (need != size) return false;
    const uint8_t* p = data + sizeof(Header);
    T = (const Track*)p; p += h->nT * sizeof(Track);
    P = (const Pt*)p;    p += h->nP * sizeof(Pt);
    S = (const Sig*)p;   p += h->nS * sizeof(Sig);
    K = (const Peg*)p;   p += h->nK * sizeof(Peg);
    F = (const Feat*)p;  p += h->nF * sizeof(Feat);
    G = (const Grade*)p;
    curT = -1; viaT = -1; viaOdo = 0; lastAlong = 0; dir = 0; odo = 0; manualRole = 0; manualName[0] = 0;
    ok = true; return true;
  }
  bool loaded() const { return ok; }
  const Header* header() const { return h; }
  const Track* track(int i) const { return &T[i]; }
  const Pt* pt(int i) const { return &P[i]; }
  const Sig* sig(int i) const { return &S[i]; }

  // one GPS fix -> everything on screen
  void update(double lat, double lon, float speedMs, float courseDeg, bool courseOk, View& v) {
    v = View(); v.fix = true; v.speed = speedMs;
    if (!ok) return;
    const float dlat = (float)(lat - h->lat0), dlon = (float)(lon - h->lon0);
    const float mx = 111320.0f * cosf((float)lat * (float)M_PI / 180.0f), my = 110540.0f;
    // nearest line section (stick with the current one unless another is clearly closer)
    int bt = -1; float bd = 1e18f, ba = 0; int bseg = 0;
    for (int ti = 0; ti < h->nT; ti++) {
      float d, a; int seg; project(ti, dlat, dlon, mx, my, d, a, seg);
      const float score = d - (ti == curT ? 15.0f : 0.0f);
      if (score < bd) { bd = score; bt = ti; ba = a; bseg = seg; }
    }
    float realD = bd + (bt == curT ? 15.0f : 0.0f);
    if (bt < 0 || realD > 400) { v.onTrack = false; v.offBy = realD; curT = -1; dir = 0; return; }
    v.onTrack = true;
    if (bt != curT) { viaT = curT; viaOdo = odo; curT = bt; lastAlong = ba; dir = 0; }
    const float moved = ba - lastAlong;
    if (fabsf(moved) > 4) { dir = moved > 0 ? 1 : -1; odo += fabsf(moved); lastAlong = ba; }
    if (!dir && courseOk && speedMs > 1.5f) {            // not moved far enough yet: use GPS heading
      const Pt& a = P[T[bt].p0 + bseg]; const Pt& b = P[T[bt].p0 + bseg + 1];
      float brg = atan2f((b.dlon - a.dlon) * mx, (b.dlat - a.dlat) * my) * 180.0f / (float)M_PI;
      float diff = fmodf(fabsf(courseDeg - brg) + 360.0f, 360.0f); if (diff > 180) diff = 360 - diff;
      if (diff < 70) dir = 1; else if (diff > 110) dir = -1;
    }
    v.t = bt; v.along = ba; v.dir = dir;
    kmAt(bt, ba, v);
    const Grade* gNow = gradeAt(bt, ba);
    if (manualRole || manualName[0]) { if (odo - manualOdo > 5000) { manualRole = 0; manualName[0] = 0; } }
    if (!dir) return;

    const Track& t = T[bt];
    // road pairs & triples near you (including across upcoming section seams within 2.5 km)
    hiddenN = 0;
    char travel = travelLabel(bt, ba, dir);
    float bestPairX = 1e9f;
    auto evalPairsOn = [&](int ti, float baseAlong, int dT, float xOff, float loLim, float hiLim) {
      const Track& tr = T[ti];
      for (int i = 0; i < tr.sn; i++) {
        const Sig* a = &S[tr.s0 + i]; if (a->pair < 0) continue;
        const Sig* grp[3] = { a, nullptr, nullptr }; int ng = 1;
        int curIdx = a->pair; bool smallest = true;
        while (curIdx >= 0 && curIdx < h->nS && &S[curIdx] != a && ng < 3) {
          const Sig* m = &S[curIdx];
          if (m < a) { smallest = false; break; }
          grp[ng++] = m; curIdx = m->pair;
        }
        if (!smallest || ng < 2) continue;
        const Sig* vis[3]; int nv = 0;
        for (int k = 0; k < ng; k++) if (visibleOn(grp[k], dT)) vis[nv++] = grp[k];
        if (nv < 2) continue;
        const float x = xOff + (vis[0]->along - baseAlong) * dT;
        if (x < loLim || x > hiLim) continue;
        for (int p = 0; p < nv - 1; p++) for (int q = p + 1; q < nv; q++) {
          if (cabSideRank(vis[q], travel) < cabSideRank(vis[p], travel)) { const Sig* tmp = vis[p]; vis[p] = vis[q]; vis[q] = tmp; }
        }
        bool distinct = true;
        for (int p = 0; p < nv; p++) {
          if (!vis[p]->role) distinct = false;
          for (int q = p + 1; q < nv; q++) if (vis[p]->role == vis[q]->role) distinct = false;
        }
        const Sig* pick = nullptr; bool manual = false;
        if (manualRole && distinct) { for (int k = 0; k < nv; k++) if (vis[k]->role == manualRole) { pick = vis[k]; manual = true; break; } }
        if (!pick && manualName[0]) { for (int k = 0; k < nv; k++) if (!strcmp(vis[k]->name, manualName)) { pick = vis[k]; manual = true; break; } }
        if (!pick) { for (int k = 0; k < nv; k++) if (vis[k]->flags & 16) { pick = vis[k]; break; } }
        if (!pick && travel && distinct) {
          const int want = travel == 'U' ? R_UPLINE : R_DOWNLINE;
          for (int k = 0; k < nv; k++) if (vis[k]->role == want) { pick = vis[k]; break; }
        }
        if (pick) { for (int k = 0; k < nv; k++) if (vis[k] != pick && hiddenN < 32) hidden[hiddenN++] = vis[k]; }
        if (x > 3 && x < bestPairX) {
          bestPairX = x; v.nRoad = nv;
          for (int k = 0; k < nv; k++) v.roadGrp[k] = vis[k];
          v.pick = pick; v.pickManual = manual;
        }
      }
    };
    evalPairsOn(bt, ba, dir, 0, -4000, 2500);
    {
      int cur = bt, cd = dir; float pos = ba, acc = 0;
      for (int hop = 0; hop < 2 && acc < 2500; hop++) {
        const Track& c = T[cur];
        acc += fabsf((cd > 0 ? c.len : 0) - pos);
        if (acc >= 2500) break;
        const int nt = cd > 0 ? c.lE : c.lS; if (nt < 0 || nt == bt) break;
        const float na0 = cd > 0 ? c.lEAlong : c.lSAlong; const int nd = cd > 0 ? c.lEDir : c.lSDir;
        evalPairsOn(nt, na0, nd, acc, acc, 2500);
        cur = nt; cd = nd; pos = na0;
      }
    }

    // signals ahead: this section, then on into the section that carries on (up to 2 more, 20 km)
    Item ahead[24]; int na = 0; Item feats[12]; int nf = 0;
    for (int i = 0; i < t.sn; i++) {
      const Sig* s = &S[t.s0 + i]; const float x = (s->along - ba) * dir;
      if (x > 3 && visible(s) && !isHidden(s)) addItem(ahead, na, 24, s, nullptr, x);
    }
    for (int i = 0; i < t.fn; i++) {
      const Feat* f = &F[t.f0 + i]; const float x = (f->along - ba) * dir;
      if (x > 3 && x < 5000) addItem(feats, nf, 12, nullptr, f, x);
    }
    int cur = bt, cd = dir; float pos = ba, acc = 0;
    for (int hop = 0; hop < 2 && acc < 20000; hop++) {
      const Track& c = T[cur];
      acc += fabsf((cd > 0 ? c.len : 0) - pos);
      const int nt = cd > 0 ? c.lE : c.lS; if (nt < 0 || nt == bt) break;
      const float na0 = cd > 0 ? c.lEAlong : c.lSAlong; const int nd = cd > 0 ? c.lEDir : c.lSDir;
      const Track& n = T[nt];
      for (int i = 0; i < n.sn; i++) {
        const Sig* s = &S[n.s0 + i]; const float x = (s->along - na0) * nd;
        if (x <= 0 || !visibleOn(s, nd) || isHidden(s)) continue;
        bool dup = false; for (int k = 0; k < na; k++) if (ahead[k].s && !strcmp(ahead[k].s->name, s->name) && fabsf(ahead[k].dist - (acc + x)) < 300) dup = true;
        if (!dup) addItem(ahead, na, 24, s, nullptr, acc + x);
      }
      for (int i = 0; i < n.fn; i++) { const Feat* f = &F[n.f0 + i]; const float x = (f->along - na0) * nd; if (x > 0 && acc + x < 5000) addItem(feats, nf, 12, nullptr, f, acc + x); }
      cur = nt; cd = nd; pos = na0;
    }
    // gradient: now, and next change in the next 3 km (across connected sections too)
    if (gNow) { v.grade = gNow; v.gradeSign = gradeSign(gNow, dir); }
    {
      bool addedGrade = false;
      const Grade* prev = gNow; int prevSign = gNow ? gradeSign(gNow, dir) : 0;
      auto scanGradesOn = [&](int ti, float baseAlong, int dT, float xOff, float minX) {
        float floorX = minX;
        for (int k = 0; k < 64 && !addedGrade; k++) {
          const Grade* best = nullptr; float bx = 3000;
          for (int i = T[ti].g0; i < h->nG && G[i].t == ti; i++) {
            const float x = xOff + ((dT > 0 ? G[i].a0 : G[i].a1) - baseAlong) * dT;
            if (x > floorX && x < bx) { bx = x; best = &G[i]; }
          }
          if (!best) break;
          floorX = bx;
          const int bs = gradeSign(best, dT);
          const bool same = prev && prev->n == best->n && prevSign == bs;
          if (!same) { addItem(feats, nf, 12, nullptr, nullptr, bx, best, bs); addedGrade = true; break; }
          prev = best; prevSign = bs;
        }
      };
      scanGradesOn(bt, ba, dir, 0, 3);
      int gc = bt, gd = dir; float gp = ba, ga = 0;
      for (int hop = 0; hop < 2 && !addedGrade && ga < 3000; hop++) {
        const Track& c = T[gc];
        ga += fabsf((gd > 0 ? c.len : 0) - gp);
        if (ga >= 3000) break;
        const int nt = gd > 0 ? c.lE : c.lS; if (nt < 0 || nt == bt) break;
        const float na0 = gd > 0 ? c.lEAlong : c.lSAlong; const int nd = gd > 0 ? c.lEDir : c.lSDir;
        scanGradesOn(nt, na0, nd, ga, ga);
        gc = nt; gd = nd; gp = na0;
      }
    }
    sortItems(ahead, na); sortItems(feats, nf);
    if (na) v.next = ahead[0];
    // list: next few signals + nearby features, nearest first
    Item mix[36]; int nm = 0;
    for (int i = 1; i < na && nm < 36; i++) mix[nm++] = ahead[i];
    for (int i = 0; i < nf && nm < 36; i++) mix[nm++] = feats[i];
    sortItems(mix, nm);
    for (int i = 0; i < nm && i < 5; i++) v.list[v.nList++] = mix[i];
    // last one passed
    float bestB = 1e9f;
    for (int i = 0; i < t.sn; i++) {
      const Sig* s = &S[t.s0 + i]; const float x = (s->along - ba) * dir;
      if (x <= 3 && visible(s) && !isHidden(s) && -x < bestB) { bestB = -x; v.passed = s; v.passedDist = -x; }
    }
    v.travel = travel;
  }

  // left button: auto -> road 1 -> road 2 (-> road 3) -> auto
  void cycleRoad(const View& v) {
    if (v.nRoad < 2) return;
    const Sig* now = v.pickManual ? v.pick : nullptr;
    int curIdx = -1;
    for (int i = 0; i < v.nRoad; i++) if (v.roadGrp[i] == now) curIdx = i;
    const Sig* nextPick = (curIdx + 1 < v.nRoad) ? v.roadGrp[curIdx + 1] : nullptr;
    manualRole = 0; manualName[0] = 0;
    if (nextPick) {
      bool distinct = true;
      for (int p = 0; p < v.nRoad; p++) {
        if (!v.roadGrp[p]->role) distinct = false;
        for (int q = p + 1; q < v.nRoad; q++) if (v.roadGrp[p]->role == v.roadGrp[q]->role) distinct = false;
      }
      if (distinct && nextPick->role) manualRole = nextPick->role;
      else { strncpy(manualName, nextPick->name, 7); manualName[7] = 0; }
      manualOdo = odo;
    }
  }

  // for the track drawing: which signals to show
  bool visibleOn(const Sig* s, int dT) const { return branchOk(s) && (allSigs || dT == 0 || s->facing == 0 || s->facing == dT); }
  bool hiddenByRoad(const Sig* s) const { return isHidden(s); }
  int curDir() const { return dir; }

 private:
  const Header* h = nullptr; const Track* T = nullptr; const Pt* P = nullptr; const Sig* S = nullptr; const Peg* K = nullptr; const Feat* F = nullptr; const Grade* G = nullptr;
  bool ok = false;
  int curT = -1, dir = 0; float lastAlong = 0, odo = 0; int viaT = -1; float viaOdo = 0;
  int manualRole = 0; char manualName[8] = {}; float manualOdo = 0;
  const Sig* hidden[32]; int hiddenN = 0;

  bool visible(const Sig* s) const { return branchOk(s) && (allSigs || s->facing == 0 || s->facing == dir); }
  // branch signal (e.g. a balloon exit beside the main line): on its own section, approaching it from a connected balloon section, or just after leaving it
  bool branchOk(const Sig* s) const {
    if (!(s->flags & 16)) return true;
    const int owner = (s->flags >> 8) - 1;
    if (owner < 0 || curT < 0 || curT == owner) return true;
    if (viaT == owner && odo - viaOdo < 1500) return true;
    if (dir) { const int nt = dir > 0 ? T[curT].lE : T[curT].lS; if (nt == owner) return true; }
    return false;
  }
  bool isHidden(const Sig* s) const { for (int i = 0; i < hiddenN; i++) if (hidden[i] == s) return true; return false; }

  void project(int ti, float dlat, float dlon, float mx, float my, float& bestD, float& bestA, int& seg) const {
    const Track& t = T[ti]; bestD = 1e18f; bestA = 0; seg = 0;
    const float px = dlon * mx, py = dlat * my;
    for (int i = 0; i < t.pn - 1; i++) {
      const Pt& A = P[t.p0 + i]; const Pt& B = P[t.p0 + i + 1];
      const float ax = A.dlon * mx, ay = A.dlat * my, dx = B.dlon * mx - ax, dy = B.dlat * my - ay;
      const float L2 = dx * dx + dy * dy;
      float u = L2 > 0 ? ((px - ax) * dx + (py - ay) * dy) / L2 : 0; u = u < 0 ? 0 : u > 1 ? 1 : u;
      const float ex = px - ax - u * dx, ey = py - ay - u * dy, d = sqrtf(ex * ex + ey * ey);
      if (d < bestD) { bestD = d; bestA = A.cum + u * (B.cum - A.cum); seg = i; }
    }
  }

  // Up/Down for the way you're going: the nearest signal on this (or adjacent linked) section says which
  char travelLabel(int ti, float ba, int curDir, bool hopped = false) const {
    const Track& t = T[ti];
    float best = 1e9f; char lab = 0;
    for (int i = 0; i < t.sn; i++) {
      const Sig* s = &S[t.s0 + i]; if (!s->dirc || !s->facing) continue;
      if (s->facing == curDir) {
        const float d = fabsf(s->along - ba) + ((s->along - ba) * curDir < 0 ? 300.0f : 0.0f);
        if (d < best) { best = d; lab = s->dirc == 1 ? 'U' : 'D'; }
      } else if (s->facing == -curDir) {
        const float d = fabsf(s->along - ba) + 800.0f;
        if (d < best) { best = d; lab = s->dirc == 1 ? 'D' : 'U'; }
      }
    }
    if (lab || hopped) return lab;
    const int order[2] = { ba > t.len * 0.5f ? 1 : 0, ba > t.len * 0.5f ? 0 : 1 };
    for (int k = 0; k < 2; k++) {
      const bool atEnd = order[k] == 1;
      const int nt = atEnd ? t.lE : t.lS;
      if (nt < 0) continue;
      const float na = atEnd ? t.lEAlong : t.lSAlong;
      const int ldir = atEnd ? t.lEDir : t.lSDir;
      const int nd = (atEnd ? ldir : -ldir) * curDir;
      char c = travelLabel(nt, na, nd, true);
      if (c) return c;
    }
    return 0;
  }

  void kmAt(int ti, float along, View& v, bool hopped = false) const {
    const Track& t = T[ti];
    if (!t.kn) {
      if (hopped) return;
      int bestNt = -1, bestS = 0; float bestPos = 0, bestDEnd = 1e18f;
      for (int k = 0; k < 2; k++) {
        const bool atEnd = k == 1;
        const int nt = atEnd ? t.lE : t.lS;
        if (nt < 0 || !T[nt].kn) continue;
        const float endA = atEnd ? t.len : 0.0f, dEnd = fabsf(along - endA);
        const float na = atEnd ? t.lEAlong : t.lSAlong;
        const int ldir = atEnd ? t.lEDir : t.lSDir, s = atEnd ? ldir : -ldir;
        if (dEnd < bestDEnd) { bestDEnd = dEnd; bestNt = nt; bestPos = na + s * (along - endA); bestS = s; }
      }
      if (bestNt >= 0) {
        kmAt(bestNt, bestPos, v, true);
        if (v.kmOk) { v.kmApprox = true; v.kmSlope *= bestS; }
      }
      return;
    }
    const Peg* ks = &K[t.k0]; const int n = t.kn;
    int i = 0; while (i < n && ks[i].along <= along) i++;
    if (i > 0 && i < n) {
      const Peg& a = ks[i - 1]; const Peg& b = ks[i];
      const float dk = b.km - a.km, da = b.along - a.along, per = da / fabsf(dk);
      if (dk != 0 && fabsf(dk) <= 3 && per > 500 && per < 1600) {
        v.kmOk = true; v.km = a.km + dk * (along - a.along) / da; v.kmApprox = false; v.kmSlope = dk > 0 ? 1 : -1; return;
      }
    }
    int nn = 0; float nd = 1e18f;
    for (int j = 0; j < n; j++) { const float d = fabsf(ks[j].along - along); if (d < nd) { nd = d; nn = j; } }
    int slope = 0;
    for (int j : { nn, nn - 1 }) {
      if (j < 0 || j + 1 >= n) continue;
      const Peg& p = ks[j]; const Peg& q = ks[j + 1];
      if (p.km != q.km && fabsf(q.km - p.km) <= 3) { slope = q.km > p.km ? 1 : -1; break; }
    }
    v.kmOk = true;
    if (!slope) { v.km = ks[nn].km; v.kmApprox = true; v.kmSlope = 0; return; }
    v.km = ks[nn].km + slope * (along - ks[nn].along) / 1000.0f; v.kmApprox = nd > 1500; v.kmSlope = slope;
  }

  static void addItem(Item* arr, int& n, int cap, const Sig* s, const Feat* f, float d, const Grade* g = nullptr, int gs = 0) {
    Item it; it.s = s; it.f = f; it.dist = d; it.g = g; it.gs = gs;
    if (n < cap) { arr[n++] = it; return; }
    int w = 0; for (int i = 1; i < n; i++) if (arr[i].dist > arr[w].dist) w = i;   // keep the nearest
    if (d < arr[w].dist) arr[w] = it;
  }
  const Grade* gradeAt(int t, float along) const {
    if (!h->nG) return nullptr;
    for (int i = T[t].g0; i < h->nG && G[i].t == t; i++) if (G[i].a0 <= along && along <= G[i].a1) return &G[i];
    return nullptr;
  }
  static bool itemBefore(const Item& a, const Item& b) {
    if (a.s && b.s && fabsf(a.dist - b.dist) <= 15.0f) return roleRank(a.s->role) < roleRank(b.s->role);
    return a.dist < b.dist;
  }
  static void sortItems(Item* a, int n) {
    for (int i = 1; i < n; i++) { Item x = a[i]; int j = i - 1; while (j >= 0 && itemBefore(x, a[j])) { a[j + 1] = a[j]; j--; } a[j + 1] = x; }
  }
};

}  // namespace rail
