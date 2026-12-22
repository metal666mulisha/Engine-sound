#include "driver/gpio.h"
#include "driver/rtc_io.h"
#include "esp_sleep.h"
// Rail Signal for the LILYGO T-Display-S3 (ESP32-S3, 1.9" 170x320)
// Shows km, next signal and what's ahead from your Rail Map network, using a GPS module.
//
// GPS module wiring (3.3 V UART, e.g. u-blox M10 / BE-220 / BN-220):
//   GPS VCC -> 3V   GPS GND -> G   GPS TX -> 44   GPS RX -> 43
// Buttons: BOOT (left / GPIO0) and KEY (right / GPIO14)
//   right short = next page        right hold (2 s) = Wi-Fi upload on/off
//   left short  = pick road (on a pair: auto -> one road -> other road -> auto)
//   left hold   = all signals on/off      (on the status page: left short = brightness)
#include <Arduino.h>
#include <LovyanGFX.hpp>
#include <LittleFS.h>
#include <WiFi.h>
#include <WebServer.h>
#include <Preferences.h>
#include "RailLogic.h"
#include "Board.h"
#include "webpage.h"

#define FW_VERSION "1.4"

// ---------------- pins (T-Display-S3) ----------------
static const int PIN_POWER_ON = 15, PIN_LCD_BL = 38, PIN_BAT = 4, PIN_BTN_L = 0, PIN_BTN_R = 14;
static const int PIN_GPS_RX = 44, PIN_GPS_TX = 43;   // board RX <- GPS TX

// ---------------- display ----------------
class LGFX : public lgfx::LGFX_Device {
  lgfx::Panel_ST7789 _panel; lgfx::Bus_Parallel8 _bus; lgfx::Light_PWM _light;
 public:
  LGFX() {
    { auto c = _bus.config();
      c.freq_write = 20000000; c.pin_wr = 8; c.pin_rd = 9; c.pin_rs = 7;
      c.pin_d0 = 39; c.pin_d1 = 40; c.pin_d2 = 41; c.pin_d3 = 42; c.pin_d4 = 45; c.pin_d5 = 46; c.pin_d6 = 47; c.pin_d7 = 48;
      _bus.config(c); _panel.setBus(&_bus); }
    { auto c = _panel.config();
      c.pin_cs = 6; c.pin_rst = 5; c.pin_busy = -1;
      c.panel_width = 170; c.panel_height = 320; c.offset_x = 35; c.offset_y = 0; c.offset_rotation = 0;
      c.readable = false; c.invert = true; c.rgb_order = false; c.dlen_16bit = false; c.bus_shared = false;
      _panel.config(c); }
    { auto c = _light.config(); c.pin_bl = PIN_LCD_BL; c.invert = false; c.freq = 22000; c.pwm_channel = 7; _light.config(c); _panel.setLight(&_light); }
    setPanel(&_panel);
  }
};
static LGFX lcd;
static LGFX_Sprite spr(&lcd);
static const int W = 320, H = 170;

static uint16_t C(uint8_t r, uint8_t g, uint8_t b) { return lcd.color565(r, g, b); }
static uint16_t COL_BG, COL_PANEL, COL_INK, COL_DIM, COL_UP, COL_DOWN, COL_UNK, COL_KM, COL_TRACK, COL_SP, COL_N, COL_LX, COL_OK, COL_BAD;

// ---------------- data ----------------
static rail::Engine eng;
static uint8_t* railBuf = nullptr; static size_t railSize = 0;
static rail::View view;
static Preferences prefs;

static bool loadRail() {
  if (railBuf) { free(railBuf); railBuf = nullptr; railSize = 0; }
  File f = LittleFS.open("/rail.bin", "r");
  if (!f) return false;
  railSize = f.size();
  railBuf = (uint8_t*)(psramFound() ? ps_malloc(railSize) : malloc(railSize));
  if (!railBuf) { f.close(); return false; }
  f.read(railBuf, railSize); f.close();
  return eng.load(railBuf, railSize);
}

// ---------------- GPS (NMEA RMC + GGA) ----------------
struct Gps { bool valid = false; double lat = 0, lon = 0; float speed = 0, course = 0; bool courseOk = false; int sats = 0; float hdop = 99; uint32_t lastFix = 0, lastSentence = 0; } gps;
static char nmea[100]; static int nlen = 0;
static const long BAUDS[] = { 9600, 38400, 115200 }; static int baudIdx = 0; static uint32_t baudSince = 0; static bool baudLocked = false;

static double nmeaDeg(const char* s, const char* hemi) {
  if (!*s) return NAN;
  double v = atof(s); int d = (int)(v / 100); double m = v - d * 100; double deg = d + m / 60.0;
  if (*hemi == 'S' || *hemi == 'W') deg = -deg;
  return deg;
}
static bool nmeaChecksum(const char* s) {
  const char* star = strchr(s, '*'); if (!star) return false;
  uint8_t c = 0; for (const char* p = s + 1; p < star; p++) c ^= *p;
  return strtol(star + 1, nullptr, 16) == c;
}
static int splitFields(char* s, char** f, int maxf) {
  int n = 0; f[n++] = s;
  for (char* p = s; *p && n < maxf; p++) { if (*p == ',' || *p == '*') { *p = 0; f[n++] = p + 1; } }
  return n;
}
static bool newFix = false;
static void handleSentence(char* s) {
  if (!nmeaChecksum(s)) return;
  gps.lastSentence = millis();
  if (!baudLocked) { baudLocked = true; if (prefs.getInt("baud", -1) != baudIdx) prefs.putInt("baud", baudIdx); }
  char* f[20]; int n = splitFields(s, f, 20);
  if (strlen(f[0]) < 6 || f[0][0] != '$') return;
  const char* id = f[0] + 3;
  if (!strncmp(id, "RMC", 3) && n > 9) {
    if (f[2][0] != 'A') return;   // let the 5 s timeout in loop() clear view cleanly if fix stays lost
    double la = nmeaDeg(f[3], f[4]), lo = nmeaDeg(f[5], f[6]);
    if (isnan(la) || isnan(lo)) return;
    gps.lat = la; gps.lon = lo; gps.speed = atof(f[7]) * 0.514444f;
    gps.courseOk = f[8][0] != 0; gps.course = atof(f[8]);
    gps.valid = true; gps.lastFix = millis(); newFix = true;
  } else if (!strncmp(id, "GGA", 3) && n > 8) {
    gps.sats = atoi(f[7]); gps.hdop = f[8][0] ? atof(f[8]) : 99;
  }
}
static void pollGps() {
  while (Serial1.available()) {
    char c = Serial1.read();
    if (c == '$') nlen = 0;
    if (c == '\n' || c == '\r') { if (nlen > 6) { nmea[nlen] = 0; handleSentence(nmea); } nlen = 0; continue; }
    if (nlen < (int)sizeof(nmea) - 1) nmea[nlen++] = c;
  }
  // no valid sentences? try the next common baud rate
  if (millis() - gps.lastSentence > 4000 && millis() - baudSince > 4000) {
    baudLocked = false;
    baudIdx = (baudIdx + 1) % 3; Serial1.updateBaudRate(BAUDS[baudIdx]); baudSince = millis();
  }
}

// ---------------- Wi-Fi upload ----------------
static WebServer server(80);
static bool wifiOn = false; static File upFile; static String upMsg;
static String dataInfo() {
  if (!eng.loaded()) return "no network loaded";
  auto h = eng.header();
  return String(h->nT) + " sections, " + h->nS + " signals, " + h->nK + " km pegs";
}
static void startWifi() {
  WiFi.mode(WIFI_AP); WiFi.softAP("RailSignal", "railsignal");
  server.on("/", HTTP_GET, [] { server.send_P(200, "text/html", PAGE_HTML); });
  server.on("/info", HTTP_GET, [] { server.send(200, "application/json", "{\"data\":\"" + dataInfo() + "\",\"fw\":\"" FW_VERSION "\"}"); });
  server.on("/upload", HTTP_POST,
    [] {
      if (upMsg.length()) { server.send(400, "text/plain", upMsg); return; }
      LittleFS.remove("/rail.bin"); LittleFS.rename("/rail.tmp", "/rail.bin");
      bool ok = loadRail();
      server.send(ok ? 200 : 400, "text/plain", ok ? "Device loaded: " + dataInfo() : String("File saved but the device couldn't read it"));
    },
    [] {
      HTTPUpload& u = server.upload();
      if (u.status == UPLOAD_FILE_START) { upMsg = ""; upFile = LittleFS.open("/rail.tmp", "w"); if (!upFile) upMsg = "Couldn't open storage"; }
      else if (u.status == UPLOAD_FILE_WRITE) { if (upFile && upFile.write(u.buf, u.currentSize) != u.currentSize) upMsg = "Storage full"; }
      else if (u.status == UPLOAD_FILE_END || u.status == UPLOAD_FILE_ABORTED) { if (upFile) upFile.close(); if (u.status == UPLOAD_FILE_ABORTED) upMsg = "Upload stopped"; }
    });
  server.begin(); wifiOn = true;
}
static void stopWifi() { server.stop(); WiFi.softAPdisconnect(true); WiFi.mode(WIFI_OFF); wifiOn = false; }

// ---------------- buttons ----------------
static Btn bL{ PIN_BTN_L }, bR{ PIN_BTN_R };
enum { EV_NONE, EV_SHORT, EV_LONG };
static int pollBtn(Btn& b, uint32_t longMs) {
  bool d = digitalRead(b.pin) == LOW; uint32_t now = millis();
  if (d && !b.down) { b.down = true; b.t0 = now; b.held = false; }
  else if (d && b.down && !b.held && now - b.t0 > longMs) { b.held = true; return EV_LONG; }
  else if (!d && b.down) { b.down = false; if (!b.held && now - b.t0 > 40) return EV_SHORT; }
  return EV_NONE;
}

// ---------------- screens ----------------
static int page = 0; static const int PAGES = 3;
static int brightIdx = 2; static const uint8_t BRIGHT[] = { 20, 60, 140, 255 };
static String toastMsg; static uint32_t toastUntil = 0;
static void toast(const String& s, uint32_t ms = 1800) { toastMsg = s; toastUntil = millis() + ms; }

static String fmtD(float m) {
  char b[16];
  if (m >= 10000) snprintf(b, 16, "%.0f km", m / 1000); else if (m >= 1000) snprintf(b, 16, "%.2f km", m / 1000); else snprintf(b, 16, "%d m", (int)(roundf(m / 5) * 5));
  return b;
}
static String fmtT(float m) {
  if (view.speed < 1.5f) return "";
  float s = m / view.speed; if (s > 5999) return "";
  char b[12]; snprintf(b, 12, "%d:%02d", (int)s / 60, (int)s % 60); return b;
}
static uint16_t sigCol(const rail::Sig* s) {
  if ((s->flags & 4) || s->role == rail::R_SHUNT) return COL_N;
  return s->dirc == 1 ? COL_UP : s->dirc == 2 ? COL_DOWN : COL_UNK;
}
static String sigTag(const rail::Sig* s, bool compact = false) {
  String t = s->dirc == 1 ? "UP" : s->dirc == 2 ? "DOWN" : "?";
  const char* r = compact ? rail::roleShort(s->role) : rail::roleText(s->role);
  if (s->flags & 1) t += *r ? String(" appr ") + r : String(" appr"); else if (*r) t += String(" ") + r;
  return t;
}
static void dirArrow(int x, int y, char trav, uint16_t col) {   // up/down triangle
  if (trav == 'U') spr.fillTriangle(x, y + 12, x + 7, y, x + 14, y + 12, col);
  else if (trav == 'D') spr.fillTriangle(x, y, x + 14, y, x + 7, y + 12, col);
}

// ---------------- battery: smoothed voltage -> state of charge ----------------
static float battV = 0; static uint32_t battT = 0;
static void readBatt() {
  if (battV > 0 && millis() - battT < 1000) return;
  battT = millis();
  uint32_t sum = 0; for (int i = 0; i < 16; i++) sum += analogReadMilliVolts(PIN_BAT);
  const float v = sum / 16.0f * 2.0f / 1000.0f;            // board has a 1:2 divider on GPIO4
  battV = (battV <= 0 || fabsf(v - battV) > 0.5f) ? v : battV * 0.85f + v * 0.15f;
}
static bool onUsbOnly() { return battV > 4.5f; }          // no battery plugged in, running from USB
static int battPct() {                                     // single-cell LiPo under ~120 mA load
  static const float V[] = { 3.40f, 3.55f, 3.68f, 3.73f, 3.76f, 3.79f, 3.82f, 3.86f, 3.91f, 3.97f, 4.05f, 4.15f };
  static const int   P[] = { 0,     5,     10,    20,    30,    40,    50,    60,    70,    80,    90,    100 };
  if (battV <= V[0]) return 0;
  for (int i = 1; i < 12; i++) if (battV < V[i]) return P[i - 1] + (int)((battV - V[i - 1]) / (V[i] - V[i - 1]) * (P[i] - P[i - 1]));
  return 100;
}
static void drawBattery(int x, int y) {
  readBatt();
  spr.setFont(&fonts::Font2); spr.setTextDatum(textdatum_t::top_left);
  if (onUsbOnly()) { spr.setTextColor(COL_DIM); spr.drawString("USB", x, y - 1); return; }
  const int p = battPct();
  const uint16_t c = p > 40 ? COL_OK : p > 15 ? C(255, 214, 10) : COL_BAD;
  spr.drawRoundRect(x, y, 24, 12, 2, COL_INK); spr.fillRect(x + 24, y + 3, 2, 6, COL_INK);
  spr.fillRect(x + 2, y + 2, (20 * p + 50) / 100, 8, c);
  spr.setTextColor(c); spr.drawString(String(p) + "%", x + 30, y - 1);
}

static void drawHeader() {
  // km (big), speed, GPS dot
  spr.setTextColor(COL_KM);
  spr.setFont(&fonts::Font7); spr.setTextDatum(textdatum_t::top_left);
  char kb[16];
  if (gps.valid && view.onTrack && view.kmOk) snprintf(kb, 16, "%.3f", view.km); else strcpy(kb, "---.---");
  spr.setTextSize(0.75f); spr.drawString(kb, 6, 4); spr.setTextSize(1);
  int kw = (int)(spr.textWidth(kb) * 0.75f);
  spr.setFont(&fonts::FreeSansBold9pt7b); spr.drawString(view.kmApprox ? "km~" : "km", 12 + kw, 24);
  spr.setTextDatum(textdatum_t::top_right); spr.setTextColor(COL_INK);
  spr.setFont(&fonts::FreeSansBold18pt7b);
  spr.drawString(gps.valid ? String((int)roundf(view.speed * 3.6f)) : String("--"), W - 6, 2);
  drawBattery(196, 6);
  spr.setTextDatum(textdatum_t::top_right);
  spr.setFont(&fonts::Font2); spr.setTextColor(COL_DIM); spr.drawString("km/h", W - 6, 30);
  uint16_t gc = !gps.valid ? COL_BAD : gps.hdop > 2.5f ? C(255, 214, 10) : COL_OK;
  spr.fillCircle(W - 60, 37, 4, gc);
  // second line: direction + status
  spr.setTextDatum(textdatum_t::top_left); spr.setFont(&fonts::Font2);
  String line;
  if (!eng.loaded()) line = "No network loaded - hold right button for Wi-Fi";
  else if (!gps.valid) line = gps.lastSentence ? "Waiting for GPS fix..." : "No GPS data - check wiring";
  else if (!view.onTrack) line = "Off mapped track - " + fmtD(view.offBy) + " away";
  else if (!view.dir) line = "Move to see what's ahead";
  else line = String(view.travel == 'U' ? "UP" : view.travel == 'D' ? "DOWN" : "") + (eng.allSigs ? "  all signals" : "");
  uint16_t lc = (gps.valid && view.onTrack && view.dir) ? (view.travel == 'U' ? COL_UP : view.travel == 'D' ? COL_DOWN : COL_DIM) : COL_DIM;
  int x = 8;
  if (gps.valid && view.travel && view.onTrack && view.dir) { dirArrow(x, 51, view.travel, lc); x += 20; }
  spr.setTextColor(lc); spr.drawString(line, x, 50);
  // gradient you're on, right-hand side
  if (eng.loaded() && gps.valid && view.onTrack && view.dir && view.grade) {
    char gb[28]; rail::gradeText(view.grade, view.gradeSign, gb, sizeof gb);
    const uint16_t gcol = view.gradeSign > 0 ? C(255, 159, 10) : view.gradeSign < 0 ? C(48, 209, 88) : COL_DIM;
    spr.setTextDatum(textdatum_t::top_right); spr.setTextColor(gcol);
    spr.drawString(String(view.gradeSign > 0 ? "^ " : view.gradeSign < 0 ? "v " : "- ") + gb, W - 6, 50);
    spr.setTextDatum(textdatum_t::top_left);
  }
}

static void drawMain() {
  drawHeader();
  spr.drawFastHLine(0, 70, W, COL_PANEL);
  const rail::Item& n = view.next;
  if (gps.valid && view.onTrack && view.dir && n.s) {
    uint16_t c = sigCol(n.s);
    if (n.s->flags & 1) { spr.fillCircle(20, 96, 13, c); spr.fillCircle(20, 96, 8, COL_BG); } else spr.fillCircle(20, 96, 13, c);
    spr.setTextColor(COL_INK); spr.setTextDatum(textdatum_t::top_left);
    spr.setFont(&fonts::FreeSansBold18pt7b); spr.drawString(n.s->name, 42, 76);
    spr.setFont(&fonts::Font2); spr.setTextColor(c); spr.drawString(sigTag(n.s, false), 44, 108);
    spr.setTextDatum(textdatum_t::top_right); spr.setTextColor(COL_INK);
    spr.setFont(&fonts::FreeSansBold18pt7b); spr.drawString(fmtD(n.dist), W - 6, 76);
    spr.setFont(&fonts::Font2); spr.setTextColor(COL_DIM); spr.drawString(fmtT(n.dist), W - 6, 108);
    // progress since the last signal
    float gap = view.passed ? n.dist + view.passedDist : max(n.dist, 2000.0f);
    int pw = (int)((W - 12) * max(0.0f, min(1.0f, 1 - n.dist / gap)));
    spr.fillRoundRect(6, 127, W - 12, 4, 2, COL_PANEL); spr.fillRoundRect(6, 127, pw, 4, 2, c);
  } else {
    spr.setTextColor(COL_DIM); spr.setTextDatum(textdatum_t::top_left); spr.setFont(&fonts::FreeSansBold12pt7b);
    spr.drawString(gps.valid && view.onTrack && view.dir ? "None mapped ahead" : "Next signal", 10, 84);
  }
  // road pair / triple or the next two items
  spr.setTextDatum(textdatum_t::top_left); spr.setFont(&fonts::Font2);
  if (gps.valid && view.nRoad >= 2 && view.onTrack) {
    spr.setTextColor(COL_DIM); spr.drawString("ROAD", 6, 140);
    const int n = view.nRoad > 3 ? 3 : view.nRoad;
    const int bw = n == 3 ? 86 : 128, step = n == 3 ? 90 : 134;
    for (int i = 0; i < n; i++) {
      const rail::Sig* s = view.roadGrp[i]; int x = 48 + i * step;
      bool on = view.pick == s;
      spr.fillRoundRect(x, 136, bw, 28, 6, on ? C(70, 60, 0) : COL_PANEL);
      if (on) spr.drawRoundRect(x, 136, bw, 28, 6, view.pickManual ? C(255, 214, 10) : C(160, 140, 40));
      spr.setTextColor(on ? COL_INK : COL_DIM);
      const char* rl = n == 3 ? rail::roleShort(s->role) : rail::roleText(s->role);
      String lab = *rl ? String(s->name) + " " + rl : String(s->name);
      spr.drawString(lab, x + 5, 142);
    }
  } else if (gps.valid && view.onTrack) {
    for (int i = 0; i < 2 && i < view.nList; i++) {
      const rail::Item& it = view.list[i]; int y = 137 + i * 16;
      uint16_t c = it.g ? (it.gs > 0 ? C(255, 159, 10) : it.gs < 0 ? C(48, 209, 88) : COL_DIM) : it.s ? sigCol(it.s) : it.f->kind == 1 ? COL_SP : it.f->kind == 2 ? COL_N : it.f->kind == 3 ? COL_LX : COL_DIM;
      spr.fillCircle(11, y + 7, 4, c);
      spr.setTextColor(COL_INK); char gb[32] = ""; if (it.g) { strcpy(gb, "Grade "); rail::gradeText(it.g, it.gs, gb + 6, sizeof(gb) - 6); }
      spr.drawString(it.g ? String(gb) : it.s ? String(it.s->name) : String(rail::featText(it.f)), 22, y);
      if (it.s) { spr.setTextColor(c); spr.drawString(sigTag(it.s, true), 80, y); }
      spr.setTextDatum(textdatum_t::top_right); spr.setTextColor(COL_INK); spr.drawString(fmtD(it.dist), W - 6, y);
      spr.setTextColor(COL_DIM); spr.drawString(fmtT(it.dist), W - 80, y); spr.setTextDatum(textdatum_t::top_left);
    }
    if (!view.nList && view.passed) { spr.setTextColor(COL_DIM); spr.drawString("Passed " + String(view.passed->name) + "  " + fmtD(view.passedDist) + " behind", 8, 145); }
  }
}

// track drawing: your line straightened out ahead to the right, signals for your direction/road on it
static void drawTrackPage() {
  drawHeader();
  spr.drawFastHLine(0, 70, W, COL_PANEL);
  if (!gps.valid || !view.onTrack || !eng.loaded()) return;
  const rail::Header* h = eng.header();
  const float mx0 = 111320.0f * cosf((float)gps.lat * (float)M_PI / 180.0f), my0 = 110540.0f;
  const float px = (float)(gps.lon - h->lon0) * mx0, py = (float)(gps.lat - h->lat0) * my0;
  // heading of the line at your spot, in the direction you're going
  const rail::Track* t = eng.track(view.t); int dirv = view.dir ? view.dir : 1;
  float hx = 1, hy = 0;
  for (int i = 0; i < t->pn - 1; i++) {
    const rail::Pt* A = eng.pt(t->p0 + i); const rail::Pt* B = eng.pt(t->p0 + i + 1);
    if (B->cum > A->cum && B->cum >= view.along) { hx = (B->dlon - A->dlon) * mx0 * dirv; hy = (B->dlat - A->dlat) * my0 * dirv; break; }
  }
  float hl = sqrtf(hx * hx + hy * hy); if (hl < 1e-3f) { hx = 1; hy = 0; hl = 1; } hx /= hl; hy /= hl;
  const float scale = 300.0f / 3000.0f;           // 3 km across the screen
  const int ox = 40, oy = 120;
  auto toScr = [&](float x, float y, int& sx, int& sy) {
    float dx = x - px, dy = y - py; float fwd = dx * hx + dy * hy, left = -dx * hy + dy * hx;
    sx = ox + (int)(fwd * scale); sy = oy - (int)(left * scale);
  };
  for (int ti = 0; ti < h->nT; ti++) {
    const rail::Track* tt = eng.track(ti); int lx = 0, ly = 0; bool lin = false;
    for (int i = 0; i < tt->pn; i++) {
      const rail::Pt* P = eng.pt(tt->p0 + i); int sx, sy; toScr(P->dlon * mx0, P->dlat * my0, sx, sy);
      bool in = sx > -400 && sx < W + 400 && sy > -300 && sy < H + 300;
      if (in && lin) spr.drawLine(lx, ly, sx, sy, ti == view.t ? COL_TRACK : C(70, 90, 120));
      lx = sx; ly = sy; lin = in;
    }
  }
  // signals (filtered by direction, active branch, and road choice, deduplicated on screen)
  spr.setFont(&fonts::Font2);
  int drawnX[32], drawnY[32], nDrawn = 0;
  const int nextT = dirv > 0 ? t->lE : t->lS, nextDir = dirv > 0 ? t->lEDir : t->lSDir;
  const int prevT = dirv > 0 ? t->lS : t->lE, prevDir = -(dirv > 0 ? t->lSDir : t->lEDir);
  const int wantDirc = view.travel == 'U' ? 1 : view.travel == 'D' ? 2 : 0;
  for (int pass = 0; pass < 2; pass++) {
    for (int ti = 0; ti < h->nT; ti++) {
      if ((ti == view.t) != (pass == 0)) continue;
      const rail::Track* tt = eng.track(ti);
      const int td = ti == view.t ? (view.dir ? view.dir : 0) : ti == nextT ? nextDir : ti == prevT ? prevDir : 0;
      for (int si = 0; si < tt->sn; si++) {
        const rail::Sig* s = eng.sig(tt->s0 + si);
        if (eng.hiddenByRoad(s) || !eng.visibleOn(s, td)) continue;
        if (!td && !eng.allSigs && wantDirc && s->dirc && s->dirc != wantDirc) continue;
        int sx, sy; toScr(s->dlon * mx0, s->dlat * my0, sx, sy);
        if (sx < 0 || sx > W || sy < 74 || sy > H) continue;
        bool clash = false;
        for (int k = 0; k < nDrawn; k++) if (abs(drawnX[k] - sx) < 8 && abs(drawnY[k] - sy) < 8) { clash = true; break; }
        if (clash) continue;
        if (nDrawn < 32) { drawnX[nDrawn] = sx; drawnY[nDrawn] = sy; nDrawn++; }
        uint16_t c = sigCol(s);
        spr.fillCircle(sx, sy, 4, c);
        spr.setTextColor(c); spr.setTextDatum(textdatum_t::bottom_center); spr.drawString(s->name, sx, sy - 5);
      }
    }
  }
  spr.fillTriangle(ox - 7, oy - 6, ox - 7, oy + 6, ox + 6, oy, COL_INK);   // you
  spr.setTextDatum(textdatum_t::bottom_right); spr.setTextColor(COL_DIM); spr.drawString("3 km", W - 4, H - 2);
}

static void drawStatus() {
  spr.setTextDatum(textdatum_t::top_left); spr.setFont(&fonts::FreeSansBold12pt7b); spr.setTextColor(COL_INK);
  spr.drawString("Rail Signal " FW_VERSION, 8, 6);
  spr.setFont(&fonts::Font2);
  int y = 36; auto line = [&](const String& k, const String& v) { spr.setTextColor(COL_DIM); spr.drawString(k, 8, y); spr.setTextColor(COL_INK); spr.drawString(v, 96, y); y += 18; };
  line("GPS", gps.valid ? String("fix  ") + gps.sats + " sats  HDOP " + String(gps.hdop, 1) : gps.lastSentence ? "no fix yet" : "no data (" + String(BAUDS[baudIdx]) + " baud)");
  if (gps.valid) line("Position", String(gps.lat, 6) + ", " + String(gps.lon, 6));
  if (eng.loaded()) { auto h = eng.header(); line("Network", String(h->nT) + " sect, " + h->nS + " sig, " + h->nK + " km"); }
  else line("Network", "none loaded");
  readBatt();
  line("Battery", onUsbOnly() ? String("USB power (no battery)") : String(battPct()) + "%   " + String(battV, 2) + " V");
  line("Brightness", String(brightIdx + 1) + " of 4   (left button)");
  if (wifiOn) { spr.setTextColor(COL_OK); spr.drawString("Wi-Fi ON: join RailSignal / railsignal", 8, y); y += 18; spr.drawString("then open 192.168.4.1", 8, y); }
  else { spr.setTextColor(COL_DIM); spr.drawString("Hold right button 2 s for Wi-Fi upload", 8, y); }
}

static void render() {
  spr.fillScreen(COL_BG);
  if (page == 0) drawMain(); else if (page == 1) drawTrackPage(); else drawStatus();
  if (wifiOn && page != 2) { spr.setFont(&fonts::Font2); spr.setTextDatum(textdatum_t::top_right); spr.setTextColor(COL_OK); spr.drawString("WiFi", W - 70, 30); }
  if (millis() < toastUntil) {
    spr.setFont(&fonts::FreeSansBold12pt7b); int tw = spr.textWidth(toastMsg) + 24;
    spr.fillRoundRect((W - tw) / 2, 60, tw, 40, 10, C(40, 46, 56)); spr.setTextColor(COL_INK);
    spr.setTextDatum(textdatum_t::middle_center); spr.drawString(toastMsg, W / 2, 80);
  }
  spr.pushSprite(0, 0);
}

// ---------------- low-battery cut-off ----------------
// Below CUT_V (under load) for 30 s: GPS into backup mode, screen off, ESP32 deep sleep.
// Wakes every 10 min to look: it only starts again once the battery is charging/charged (above WAKE_V),
// or when you press KEY and the battery has enough left.
static const float CUT_V = 3.20f, WARN_V = 3.35f, WAKE_V = 3.70f;
static uint32_t lowSince = 0; static bool warned = false;
static float quickBattV() { uint32_t s = 0; for (int i = 0; i < 16; i++) s += analogReadMilliVolts(PIN_BAT); return s / 16.0f * 2.0f / 1000.0f; }
static void gpsBackupMode() {
  // u-blox UBX-RXM-PMREQ (16-byte form, M8/M10): backup mode, no timeout, force, wake on UART RX activity.
  // Send across all common bauds so the GPS enters ~15 uA backup mode even if Serial1 was mid-scan.
  uint8_t m[24] = { 0xB5, 0x62, 0x02, 0x41, 0x10, 0x00,
                    0x00, 0, 0, 0,             // version 0, reserved
                    0, 0, 0, 0,                // duration 0 = until woken
                    0x06, 0, 0, 0,             // flags: backup | force
                    0x08, 0, 0, 0 };           // wakeupSources: UART RX
  uint8_t a = 0, c = 0; for (int i = 2; i < 22; i++) { a += m[i]; c += a; } m[22] = a; m[23] = c;
  for (int k = 0; k < 3; k++) {
    int bi = (baudIdx + k) % 3;
    Serial1.updateBaudRate(BAUDS[bi]);
    Serial1.write(m, sizeof m); Serial1.flush(); delay(30);
    if (baudLocked) break;
  }
  delay(50);
}
static void armDeepSleep() {
  rtc_gpio_pullup_en((gpio_num_t)PIN_BTN_R);
  rtc_gpio_pulldown_dis((gpio_num_t)PIN_BTN_R);
  esp_sleep_enable_ext0_wakeup((gpio_num_t)PIN_BTN_R, 0);          // KEY button
  esp_sleep_enable_timer_wakeup(10ULL * 60 * 1000000);              // look again in 10 min
  esp_deep_sleep_start();
}
static void sleepNow(bool gpsAwake) {
  if (gpsAwake) gpsBackupMode();
  Serial1.end();
  // Hold GPS RX idle HIGH so 10-min voltage checks don't glitch the line and wake the MAX-M10S
  pinMode(PIN_GPS_TX, OUTPUT); digitalWrite(PIN_GPS_TX, HIGH); gpio_hold_en((gpio_num_t)PIN_GPS_TX);
  lcd.setBrightness(0); lcd.sleep();
  pinMode(PIN_LCD_BL, OUTPUT); digitalWrite(PIN_LCD_BL, LOW);
  digitalWrite(PIN_POWER_ON, LOW); gpio_hold_en((gpio_num_t)PIN_POWER_ON);
  gpio_deep_sleep_hold_en();
  armDeepSleep();
}
static void lowBatteryCheck() {
  readBatt();
  if (onUsbOnly() || battV < 2.5f) { lowSince = 0; return; }       // no battery / reading not valid
  if (battV < WARN_V && !warned) { warned = true; toast("Battery low", 4000); }
  if (battV > WARN_V + 0.1f) warned = false;
  if (battV >= CUT_V) { lowSince = 0; return; }
  if (!lowSince) lowSince = millis();
  if (millis() - lowSince > 30000) {
    spr.fillScreen(COL_BG); spr.setFont(&fonts::FreeSansBold12pt7b); spr.setTextColor(COL_BAD);
    spr.setTextDatum(textdatum_t::middle_center); spr.drawString("Battery flat", W / 2, H / 2 - 14);
    spr.setFont(&fonts::Font2); spr.setTextColor(COL_DIM); spr.drawString("Switching off - charge to restart", W / 2, H / 2 + 16);
    spr.pushSprite(0, 0); delay(4000);
    sleepNow(true);
  }
}

void setup() {
  {   // woken from the low-battery sleep: stay asleep unless it's been charged (or KEY pressed with charge left)
    const esp_sleep_wakeup_cause_t why = esp_sleep_get_wakeup_cause();
    if (why == ESP_SLEEP_WAKEUP_TIMER || why == ESP_SLEEP_WAKEUP_EXT0) {
      const float v = quickBattV();
      if (v < 4.5f && v < (why == ESP_SLEEP_WAKEUP_TIMER ? WAKE_V : CUT_V + 0.1f)) {
        armDeepSleep();                                               // PIN_POWER_ON & PIN_GPS_TX remain held
      }
    }
  }
  gpio_hold_dis((gpio_num_t)PIN_POWER_ON);
  gpio_hold_dis((gpio_num_t)PIN_GPS_TX);
  rtc_gpio_deinit((gpio_num_t)PIN_BTN_R);
  pinMode(PIN_POWER_ON, OUTPUT); digitalWrite(PIN_POWER_ON, HIGH);   // keeps the screen powered on battery
  pinMode(PIN_BTN_L, INPUT_PULLUP); pinMode(PIN_BTN_R, INPUT_PULLUP);
  Serial.begin(115200);
  lcd.init(); lcd.setRotation(1);
  COL_BG = C(11, 14, 18); COL_PANEL = C(36, 42, 52); COL_INK = C(242, 242, 247); COL_DIM = C(142, 147, 155);
  COL_UP = C(255, 69, 58); COL_DOWN = C(47, 211, 255); COL_UNK = C(229, 229, 234); COL_KM = C(255, 214, 10);
  COL_TRACK = C(61, 139, 255); COL_SP = C(48, 209, 88); COL_N = C(191, 90, 242); COL_LX = C(255, 159, 10); COL_OK = C(48, 209, 88); COL_BAD = C(255, 69, 58);
  spr.setColorDepth(16); spr.setPsram(true); spr.createSprite(W, H);
  prefs.begin("rail", false);
  brightIdx = prefs.getInt("bright", 2) % 4; page = prefs.getInt("page", 0) % PAGES; eng.allSigs = prefs.getBool("all", false);
  baudIdx = prefs.getInt("baud", 0) % 3; if (baudIdx < 0) baudIdx = 0;
  lcd.setBrightness(BRIGHT[brightIdx]);
  if (!LittleFS.begin(true, "/littlefs", 10, "ffat")) toast("Storage error");
  if (!loadRail()) toast(LittleFS.exists("/rail.bin") ? "Re-upload network via Wi-Fi" : "No network loaded", 3000);
  Serial1.begin(BAUDS[baudIdx], SERIAL_8N1, PIN_GPS_RX, PIN_GPS_TX); baudSince = millis();
  for (int i = 0; i < 8; i++) Serial1.write(0xFF);                 // any bytes wake the GPS from backup mode
}

void loop() {
  pollGps();
  lowBatteryCheck();
  if (wifiOn) server.handleClient();
  if (newFix) { newFix = false; eng.update(gps.lat, gps.lon, gps.speed, gps.course, gps.courseOk, view); }
  if (gps.valid && millis() - gps.lastFix > 5000) { gps.valid = false; view = rail::View(); }

  int r = pollBtn(bR, 2000), l = pollBtn(bL, 1200);
  if (r == EV_SHORT) { page = (page + 1) % PAGES; prefs.putInt("page", page); }
  if (r == EV_LONG) { if (wifiOn) { stopWifi(); toast("Wi-Fi off"); } else { startWifi(); toast("Wi-Fi on - see status page", 2500); page = 2; } }
  if (l == EV_SHORT) {
    if (page == 2) { brightIdx = (brightIdx + 1) % 4; lcd.setBrightness(BRIGHT[brightIdx]); prefs.putInt("bright", brightIdx); }
    else if (view.nRoad >= 2) { eng.cycleRoad(view); if (gps.valid) eng.update(gps.lat, gps.lon, gps.speed, gps.course, gps.courseOk, view);
                                toast(view.pick ? String("Road: ") + view.pick->name + (view.pickManual ? "" : " (auto)") : String("Road: auto")); }
  }
  if (l == EV_LONG) { eng.allSigs = !eng.allSigs; prefs.putBool("all", eng.allSigs); toast(eng.allSigs ? "All signals" : "Signals for my direction");
                      if (gps.valid) eng.update(gps.lat, gps.lon, gps.speed, gps.course, gps.courseOk, view); }

  static uint32_t lastDraw = 0;
  if (millis() - lastDraw > 200) { lastDraw = millis(); render(); }
  delay(5);
}
