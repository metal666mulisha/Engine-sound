// PC test: feed simulated GPS fixes into the board's logic and print what the screen would show
#include <cstdio>
#include <vector>
#include <string>
#include "../RailSignal/RailLogic.h"
using namespace rail;
static std::vector<uint8_t> buf; static Engine E;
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
static const char* nm(const Item& it) { static char b[64]; if (it.s) snprintf(b, 64, "%s(%s%s%s)", it.s->name, it.s->dirc==1?"U":it.s->dirc==2?"D":"?", it.s->role?" ":"", roleText(it.s->role)); else if (it.g) { char g[24]; gradeText(it.g, it.gs, g, 24); snprintf(b, 64, "Grade %s", g); } else if (it.f) snprintf(b, 64, "%s", featText(it.f)); else return "-"; return b; }
static void drive(const char* from, const char* to, float off, const char* label, int tapRoad = 0) {
  E = Engine(); E.load(buf.data(), buf.size());
  int t = findTrackWith(from, to); if (t < 0) { printf("%s: no track\n", label); return; }
  float a = alongOf(t, from), b = alongOf(t, to), s = b > a ? 1 : -1; View v;
  for (int k = 0; k < 3; k++) { double la, lo; pointAt(t, a + s * (off + k * 40), la, lo); E.update(la, lo, 16, 0, false, v); }
  for (int k = 0; k < tapRoad; k++) { E.cycleRoad(v); double la, lo; pointAt(t, a + s * (off + 120), la, lo); E.update(la, lo, 16, 0, false, v); }
  char gb[24] = "-"; if (v.grade) gradeText(v.grade, v.gradeSign, gb, 24);
  printf("%-22s km %s%.3f %c [%s] | next %s %.0f m | ", label, v.kmApprox ? "~" : "", v.km, v.travel ? v.travel : '?', gb, nm(v.next), v.next.dist);
  for (int i = 0; i < v.nList; i++) printf("%s %.0f, ", nm(v.list[i]), v.list[i].dist);
  if (v.nRoad >= 2) {
    printf("| ROAD ");
    for (int i = 0; i < v.nRoad; i++) printf("%s%s", i ? "/" : "", v.roadGrp[i]->name);
    printf(" pick=%s%s", v.pick ? v.pick->name : "-", v.pickManual ? "(tap)" : "");
  }
  if (v.passed) printf("| passed %s", v.passed->name);
  printf("\n");
}
int main(int argc, char** argv) {
  FILE* f = fopen(argv[1], "rb"); fseek(f, 0, SEEK_END); long n = ftell(f); fseek(f, 0, SEEK_SET); buf.resize(n); fread(buf.data(), 1, n, f); fclose(f);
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
  drive("Lt17", "Lt39", 100, "Lake Vermont named");
  { // Mj23 (balloon exit) must not show on the main line, but must show coming out of the balloon
    const Header* h = E.header(); int tm = -1, tb = -1;
    for (int t = 0; t < h->nT; t++) { const Track* T = E.track(t); for (int i = 0; i < T->sn; i++) { if (!strcmp(E.sig(T->s0+i)->name, "Mj23")) tm = t; if (!strcmp(E.sig(T->s0+i)->name, "Mj24")) tb = t; } }
    auto run = [&](int t, float a0, float a1, const char* lab) { View v; E = Engine(); E.load(buf.data(), buf.size());
      for (int k = 0; k <= 20; k++) { double la, lo; pointAt(t, a0 + (a1 - a0) * k / 20, la, lo); E.update(la, lo, 12, 0, false, v); }
      printf("%-26s next %s %.0f m | ", lab, nm(v.next), v.next.dist); for (int i = 0; i < v.nList; i++) printf("%s %.0f, ", nm(v.list[i]), v.list[i].dist); printf("\n"); };
    const float am = alongOf(tm, "Mj23");
    run(tm, am - 600, am - 100, "Main line, one way");
    run(tm, am + 600, am + 100, "Main line, other way");
    run(tb, 0, E.track(tb)->len - 150, "Balloon toward exit");
  }
  return 0;
}
