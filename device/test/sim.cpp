// PC test: feed simulated GPS fixes into the board's logic and verify output.
// With no arguments (CI): runs a self-contained synthetic RSG1 test suite (no private data needed).
// With a rail.bin file path: runs full Goonyella network checks + assertions.
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>
#include <string>
#include "../RailSignal/RailLogic.h"
using namespace rail;

static std::vector<uint8_t> buf;
static Engine E;

static void check(bool cond, const char* msg) {
  if (!cond) { fprintf(stderr, "FAIL: %s\n", msg); exit(1); }
}

static int runSyntheticTests() {
  // Build a 3-track synthetic network:
  //   T0 = main line (0..4000 m, pegs 100..104 km, 3-road triple Ca53/Ca16/Ca18 at 1500 m, Mj23 branch exit at 3000 m owned by T1, main/loop pair Mo18/Mo16 at 3500 m)
  //   T1 = balloon exit stub (0..480 m, NO pegs, Mj24 Down signal at 100 m, links start<-T2, end->T0 at 3000 m)
  //   T2 = balloon loop (0..2000 m, pegs 1..3 km, NO signals, links start->T1 at 0 m)
  std::vector<Track> T(3);
  std::vector<Pt> P;
  std::vector<Sig> S;
  std::vector<Peg> K;
  std::vector<Feat> F;
  std::vector<Grade> G;

  const float my = 110540.0f;
  auto addStraight = [&](int ti, float latStartD, float lonOffM, float lenM, int steps) {
    T[ti].p0 = (int)P.size(); T[ti].pn = steps + 1; T[ti].len = lenM;
    T[ti].lE = T[ti].lS = -1; T[ti].lEAlong = T[ti].lSAlong = 0; T[ti].lEDir = T[ti].lSDir = 0;
    const float mx = 111320.0f * cosf(-22.0f * (float)M_PI / 180.0f);
    for (int i = 0; i <= steps; i++) {
      float a = lenM * i / steps;
      P.push_back({ latStartD + a / my, lonOffM / mx, a });
    }
  };
  addStraight(0, 0.0f, 0.0f, 4000.0f, 8);
  addStraight(1, 2520.0f / my, 120.0f, 480.0f, 4);
  addStraight(2, 4520.0f / my, 300.0f, 2000.0f, 4);
  // Reverse T2 geometry so along=2000 -> 0 approaches T1's start (like Millennium balloon 4->3->2->1->0)
  for (int i = 0; i < T[2].pn; i++) {
    float a = 2000.0f * i / (T[2].pn - 1);
    P[T[2].p0 + i].dlat = (2520.0f + a) / my;
    P[T[2].p0 + i].cum = a;
  }
  T[2].lS = 1; T[2].lSAlong = 0; T[2].lSDir = 1;
  T[1].lS = 2; T[1].lSAlong = 0; T[1].lSDir = 1;
  T[1].lE = 0; T[1].lEAlong = 3000.0f; T[1].lEDir = 1;

  auto mkSig = [&](const char* nm, float along, int facing, int dirc, int role, int flags, int pair, float dlat, float dlon) {
    Sig s{}; strncpy(s.name, nm, 7); s.along = along; s.facing = facing; s.dirc = dirc;
    s.role = role; s.flags = flags; s.pair = pair; s.dlat = dlat; s.dlon = dlon;
    S.push_back(s);
  };
  // T0 signals
  T[0].s0 = 0;
  mkSig("Ca14", 300,  1, 1, R_HOME,     0, -1, 300/my, 0);
  // 3-road circular ring: indices 1 -> 2 -> 3 -> 1
  mkSig("Ca18", 1500, 1, 1, R_DOWNLINE, 0,  2, 1500/my, 0);
  mkSig("Ca16", 1500, 1, 1, R_UPLINE,   0,  3, 1500/my, 0);
  mkSig("Ca53", 1500, 1, 1, R_ANGLE,    0,  1, 1500/my, 0);
  // Mj23 branch signal owned by T1 ((1 + 1) << 8 | 16)
  mkSig("Mj23", 3050, 1, 1, R_EXIT, 16 | (2 << 8), -1, 3050/my, 0);
  // Main/loop pair at 3500 (intentionally loop first to test main-first sorting: indices 5 <-> 6)
  mkSig("Mo18", 3500, 1, 1, R_LOOP,     0,  6, 3500/my, 0);
  mkSig("Mo16", 3500, 1, 1, R_MAIN,     0,  5, 3500/my, 0);
  T[0].sn = 7;

  // T1 signals
  T[1].s0 = (int)S.size();
  mkSig("Mj24", 100, 1, 1, R_HOME, 0, -1, 2620/my, 0);
  T[1].sn = 1;
  // T2 has 0 signals
  T[2].s0 = (int)S.size(); T[2].sn = 0;

  // Pegs: T0 has 100..104, T1 has NONE, T2 has 1..3
  T[0].k0 = 0; for (int k = 0; k <= 4; k++) K.push_back({ k * 1000.0f, 100.0f + k }); T[0].kn = 5;
  T[1].k0 = (int)K.size(); T[1].kn = 0;
  T[2].k0 = (int)K.size(); K.push_back({ 200.0f, 1.0f }); K.push_back({ 1200.0f, 2.0f }); T[2].kn = 2;

  // Features & Grades
  T[0].f0 = 0; F.push_back({ 1800.0f, 4, "Load out" }); T[0].fn = 1;
  T[1].f0 = 1; T[1].fn = 0; T[2].f0 = 1; T[2].fn = 0;

  T[0].g0 = 0; G.push_back({ 0, 0.0f, 2000.0f, 100, 1 }); G.push_back({ 0, 2000.0f, 4000.0f, 55, -1 });
  T[1].g0 = 2; T[2].g0 = 2;

  Header hdr{}; memcpy(hdr.magic, "RSG1", 4); hdr.version = 3;
  hdr.nT = (int)T.size(); hdr.nP = (int)P.size(); hdr.nS = (int)S.size();
  hdr.nK = (int)K.size(); hdr.nF = (int)F.size(); hdr.nG = (int)G.size();
  hdr.lat0 = -22.0f; hdr.lon0 = 148.0f;

  std::vector<uint8_t> bin;
  auto app = [&](const void* p, size_t n) { const uint8_t* b = (const uint8_t*)p; bin.insert(bin.end(), b, b + n); };
  app(&hdr, sizeof hdr);
  app(T.data(), T.size() * sizeof(Track));
  app(P.data(), P.size() * sizeof(Pt));
  app(S.data(), S.size() * sizeof(Sig));
  app(K.data(), K.size() * sizeof(Peg));
  app(F.data(), F.size() * sizeof(Feat));
  app(G.data(), G.size() * sizeof(Grade));

  Engine eng;
  check(eng.load(bin.data(), bin.size()), "synthetic RSG1 load");

  // 1. 3-road choice on T0 approaching 1500 m
  View v;
  for (int k = 0; k < 4; k++) eng.update(-22.0 + (500 + k * 50) / my, 148.0, 15, 0, false, v);
  check(v.onTrack && v.nRoad == 3, "3-road detected");
  check(v.pick && !strcmp(v.pick->name, "Ca16"), "Up train auto-picks Ca16 (Up line)");
  eng.cycleRoad(v); eng.update(-22.0 + 700 / my, 148.0, 15, 0, false, v);
  check(v.pick && !strcmp(v.pick->name, "Ca53") && v.pickManual, "cycleRoad x1 picks Ca53 (Angle)");

  // 2. Main line past 3000 m must HIDE Mj23, and default unpicked Mo16/Mo18 to Mo16 (main) ahead of Mo18 (loop)
  eng.load(bin.data(), bin.size());
  for (int k = 0; k < 4; k++) eng.update(-22.0 + (2600 + k * 50) / my, 148.0, 15, 0, false, v);
  check(v.next.s && !strcmp(v.next.s->name, "Mo16"), "Mj23 hidden on main line & Mo16 (main) sorted ahead of Mo18 (loop)");

  // 3. Balloon loop T2 -> T1 -> T0: while on T2 (no signals), travel direction is inherited & Mj23 IS shown across T1!
  eng.load(bin.data(), bin.size());
  const float mx = 111320.0f * cosf(-22.0f * (float)M_PI / 180.0f);
  for (int k = 0; k < 4; k++) eng.update(-22.0 + (3200 - k * 80) / my, 148.0 + 300.0 / mx, 12, 0, false, v);
  check(v.t == 2 && v.travel == 'U', "T2 inherits travel direction from T1");
  bool sawMj23OnT2 = (v.next.s && !strcmp(v.next.s->name, "Mj23"));
  for (int i = 0; i < v.nList; i++) if (v.list[i].s && !strcmp(v.list[i].s->name, "Mj23")) sawMj23OnT2 = true;
  check(sawMj23OnT2, "Mj23 visible while still on pre-stub balloon loop T2");

  // 4. Empty-peg stub T1: kmAt falls back across linked pegs instead of blanking out
  for (int k = 0; k < 3; k++) eng.update(-22.0 + (2600 + k * 50) / my, 148.0 + 120.0 / mx, 12, 0, false, v);
  check(v.t == 1 && v.kmOk && v.kmApprox, "T1 empty-peg stub extrapolates approximate km from linked track");

  printf("Synthetic RSG1 self-tests: ALL PASSED\n");
  return 0;
}

static int findTrackWith(const char* a, const char* b) {
  const Header* h = E.header();
  for (int t = 0; t < h->nT; t++) { const Track* T = E.track(t); bool fa = false, fb = false;
    for (int i = 0; i < T->sn; i++) { const Sig* s = E.sig(T->s0 + i); if (!strcmp(s->name, a)) fa = true; if (!strcmp(s->name, b)) fb = true; }
    if (fa && fb) return t; }
  return -1;
}
static float alongOf(int t, const char* n) { const Track* T = E.track(t); for (int i = 0; i < T->sn; i++) if (!strcmp(E.sig(T->s0 + i)->name, n)) return E.sig(T->s0 + i)->along; return 0; }
static void pointAt(int t, float along, double& lat, double& lon) {
  const Track* T = E.track(t); if (along < 0) along = 0; if (along > T->len) along = T->len;
  int i = 0; while (i < T->pn - 2 && E.pt(T->p0 + i + 1)->cum < along) i++;
  const Pt* A = E.pt(T->p0 + i); const Pt* B = E.pt(T->p0 + i + 1); float s = B->cum - A->cum, u = s > 0 ? (along - A->cum) / s : 0;
  lat = E.header()->lat0 + A->dlat + u * (B->dlat - A->dlat); lon = E.header()->lon0 + A->dlon + u * (B->dlon - A->dlon);
}
static const char* nm(const Item& it) { static char b[64]; if (it.s) snprintf(b, 64, "%s(%s%s%s)", it.s->name, it.s->dirc==1?"U":it.s->dirc==2?"D":"?", it.s->role?" ":"", roleText(it.s->role)); else if (it.g) { char g[28]; gradeText(it.g, it.gs, g, sizeof g); snprintf(b, 64, "Grade %s", g); } else if (it.f) snprintf(b, 64, "%s", featText(it.f)); else return "-"; return b; }
static View drive(const char* from, const char* to, float off, const char* label, int tapRoad = 0) {
  E = Engine(); E.load(buf.data(), buf.size());
  int t = findTrackWith(from, to); if (t < 0) { printf("%s: no track\n", label); return View(); }
  float a = alongOf(t, from), b = alongOf(t, to), s = b > a ? 1 : -1; View v;
  for (int k = 0; k < 3; k++) { double la, lo; pointAt(t, a + s * (off + k * 40), la, lo); E.update(la, lo, 16, 0, false, v); }
  for (int k = 0; k < tapRoad; k++) { E.cycleRoad(v); double la, lo; pointAt(t, a + s * (off + 120), la, lo); E.update(la, lo, 16, 0, false, v); }
  char gb[28] = "-"; if (v.grade) gradeText(v.grade, v.gradeSign, gb, sizeof gb);
  printf("%-22s km %s%.3f %c [%s] | next %s %.0f m | ", label, v.kmApprox ? "~" : "", v.km, v.travel ? v.travel : '?', gb, nm(v.next), v.next.dist);
  for (int i = 0; i < v.nList; i++) printf("%s %.0f, ", nm(v.list[i]), v.list[i].dist);
  if (v.nRoad >= 2) {
    printf("| ROAD ");
    for (int i = 0; i < v.nRoad; i++) printf("%s%s", i ? "/" : "", v.roadGrp[i]->name);
    printf(" pick=%s%s", v.pick ? v.pick->name : "-", v.pickManual ? "(tap)" : "");
  }
  if (v.passed) printf("| passed %s", v.passed->name);
  printf("\n");
  return v;
}

int main(int argc, char** argv) {
  if (argc < 2) return runSyntheticTests();
  FILE* f = fopen(argv[1], "rb");
  if (!f) { fprintf(stderr, "Cannot open %s\n", argv[1]); return 1; }
  fseek(f, 0, SEEK_END); long n = ftell(f); fseek(f, 0, SEEK_SET);
  if (n <= 0) { fclose(f); fprintf(stderr, "Empty file\n"); return 1; }
  buf.resize(n); if ((long)fread(buf.data(), 1, n, f) != n) { fclose(f); return 1; } fclose(f);
  if (!E.load(buf.data(), n)) { printf("LOAD FAILED\n"); return 1; }
  const Header* h = E.header(); printf("loaded: %d sections, %d pts, %d signals, %d pegs, %d features, %d grades\n", h->nT, h->nP, h->nS, h->nK, h->nF, h->nG);
  drive("Mn14p", "Mn25", 2000, "192.4 heading Up");
  drive("Wt27p", "Mn14p", -1200, "177 heading Up");
  drive("Ma13", "Ma18", 900, "Mallawa Up line");
  drive("Bl18", "Cd16p", 400, "Broadlea Up");
  drive("Bl18", "Cd16p", 400, "  + tap road x1", 1);
  drive("Oj14", "Wr14", 300, "Kingston Up");
  drive("Oj14", "Wr14", 1100, "Kingston Up 28.6");
  drive("Wr14", "Oj14", -200, "Winchester Down 31");
  drive("Re14", "Re15", 1500, "Riverside Up");
  drive("Ng13", "Ng16", 300, "N Goonyella -> Ec");
  drive("Sc14", "Sc16", 100, "Suttor Ck Down");
  drive("Bw14p", "Bw14", -1200, "Suttor-Leichhardt grd");
  drive("Ca27", "Ca18", 800, "Coppabella Up 3-road");
  drive("Ca27", "Ca18", 800, "  + tap x1 (Angle)", 1);
  drive("Ca27", "Ca18", 800, "  + tap x2 (Up)", 2);
  drive("Ca27", "Ca18", 800, "  + tap x3 (Down)", 3);
  drive("Ca27", "Ca18", 800, "  + tap x4 (auto)", 4);
  drive("Me13p", "Me13", 100, "Moorvale Up (Me/In)");
  drive("In25", "Me25", 100, "Moorvale Down (Me25)");
  View vLt = drive("Lt17", "Lt39", 100, "Lake Vermont named");
  check(vLt.next.s && !strcmp(vLt.next.s->name, "Lt39") && vLt.next.s->dirc == 2, "Lt39 has Down direction");
  View vMoUp = drive("Mo18", "Va18", -1500, "Moranbah -> Mo16/18");
  check(vMoUp.next.s && !strcmp(vMoUp.next.s->name, "Mo16"), "Mo16 main line sorted ahead of Mo18 loop");
  { // Mj23 (balloon exit) must not show on the main line, and MUST show both on the 3.8 km balloon loop AND the 480 m exit stub
    int tm = -1, tb = -1, tloop = -1;
    for (int t = 0; t < h->nT; t++) {
      const Track* T = E.track(t);
      for (int i = 0; i < T->sn; i++) {
        if (!strcmp(E.sig(T->s0 + i)->name, "Mj23")) tm = t;
        if (!strcmp(E.sig(T->s0 + i)->name, "Mj24")) tb = t;
      }
    }
    if (tb >= 0) tloop = E.track(tb)->lS;
    auto run = [&](int t, float a0, float a1, const char* lab) {
      View v; E = Engine(); E.load(buf.data(), buf.size());
      for (int k = 0; k <= 10; k++) { double la, lo; pointAt(t, a0 + (a1 - a0) * k / 10, la, lo); E.update(la, lo, 12, 0, false, v); }
      printf("%-26s km %s%.3f %c | next %s %.0f m | ", lab, v.kmApprox ? "~" : "", v.km, v.travel ? v.travel : '?', nm(v.next), v.next.dist);
      for (int i = 0; i < v.nList; i++) printf("%s %.0f, ", nm(v.list[i]), v.list[i].dist);
      printf("\n");
      return v;
    };
    const float am = alongOf(tm, "Mj23");
    View vm1 = run(tm, am - 600, am - 100, "Main line, one way");
    View vm2 = run(tm, am + 600, am + 100, "Main line, other way");
    check(!vm1.next.s || strcmp(vm1.next.s->name, "Mj23") != 0, "Mj23 hidden on main line way 1");
    check(!vm2.next.s || strcmp(vm2.next.s->name, "Mj23") != 0, "Mj23 hidden on main line way 2");
    if (tloop >= 0) {
      View vbl = run(tloop, 800, 100, "Millennium loop -> exit");
      bool sawMj23 = (vbl.next.s && !strcmp(vbl.next.s->name, "Mj23"));
      for (int i = 0; i < vbl.nList; i++) if (vbl.list[i].s && !strcmp(vbl.list[i].s->name, "Mj23")) sawMj23 = true;
      check(sawMj23 && vbl.travel == 'D', "Mj23 visible & travel=D on 3.8 km Millennium balloon loop");
    }
    View vbs = run(tb, 50, E.track(tb)->len - 100, "Balloon stub -> exit");
    check(vbs.kmOk && vbs.next.s && !strcmp(vbs.next.s->name, "Mj23"), "Balloon stub shows km and Mj23");
  }
  { // Saraji Balloon checks: Up 3-road cab order (Si17/Si16p/Si18p), Down main hides Si38 & Si22, Balloon exit auto-picks Si22
    View vSiUp = drive("Si14", "Si16", 1500, "Saraji Up 3-road");
    check(vSiUp.nRoad == 3 && !strcmp(vSiUp.roadGrp[0]->name, "Si17") && !strcmp(vSiUp.roadGrp[1]->name, "Si16p") && !strcmp(vSiUp.roadGrp[2]->name, "Si18p"),
          "Saraji Up 3-road cab order Si17/Si16p/Si18p");
    check(vSiUp.next.s && !strcmp(vSiUp.next.s->name, "Si16p"), "Saraji Up defaults to Si16p main line");
    View vSiUpTap = drive("Si14", "Si16", 1500, "  + tap x1 (Si17)", 1);
    check(vSiUpTap.pick && !strcmp(vSiUpTap.pick->name, "Si17") && !strcmp(vSiUpTap.next.s->name, "Si17"), "Saraji Up tap x1 picks Si17 balloon");
    View vSiDn = drive("Si27", "Si25", 100, "Saraji Down main");
    check(vSiDn.next.s && strcmp(vSiDn.next.s->name, "Si38") != 0, "Si38 shunt hidden on Saraji Down main line");
    View vSiDn2 = drive("Si24", "Si25", 50, "Saraji Down throat");
    check(vSiDn2.nRoad == 2 && !strcmp(vSiDn2.roadGrp[0]->name, "Si25") && !strcmp(vSiDn2.roadGrp[1]->name, "Si23"), "Si22 hidden on Saraji Down main throat");
    // Find Saraji balloon section (contains "Load out" near lat -22.4165)
    int tSar = -1;
    for (int t = 0; t < h->nT; t++) {
      const Track* T = E.track(t);
      if (T->len > 2500 && T->len < 3600 && T->lS >= 0 && T->lE == T->lS) tSar = t;
    }
    check(tSar >= 0, "Saraji balloon section present");
    View vSarIn, vSarOut;
    E = Engine(); E.load(buf.data(), buf.size());
    for (int k = 0; k <= 5; k++) { double la, lo; pointAt(tSar, 100 + k * 80, la, lo); E.update(la, lo, 8, 0, false, vSarIn); }
    printf("%-26s km %s%.3f %c | next %s %.0f m | ", "Saraji balloon -> loader", vSarIn.kmApprox ? "~" : "", vSarIn.km, vSarIn.travel ? vSarIn.travel : '?', nm(vSarIn.next), vSarIn.next.dist);
    for (int i = 0; i < vSarIn.nList; i++) printf("%s %.0f, ", nm(vSarIn.list[i]), vSarIn.list[i].dist);
    printf("\n");
    check(vSarIn.travel == 'U', "Saraji balloon entry shows UP");
    for (int k = 0; k <= 5; k++) { double la, lo; pointAt(tSar, 2200 + k * 120, la, lo); E.update(la, lo, 8, 0, false, vSarOut); }
    printf("%-26s km %s%.3f %c | next %s %.0f m | ROAD n=%d pick=%s\n", "Saraji balloon -> exit", vSarOut.kmApprox ? "~" : "", vSarOut.km, vSarOut.travel ? vSarOut.travel : '?', nm(vSarOut.next), vSarOut.next.dist, vSarOut.nRoad, vSarOut.pick ? vSarOut.pick->name : "-");
    check(vSarOut.travel == 'D' && vSarOut.next.s && !strcmp(vSarOut.next.s->name, "Si22") && vSarOut.pick && !strcmp(vSarOut.pick->name, "Si22"),
          "Saraji balloon exit shows DOWN and auto-picks Si22");
  }
  return 0;
}
