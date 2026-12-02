"""Stitch BasicAirData GPS Logger GPX recordings into one rail network file.

Outputs:
  network.geojson  - loaded by the phone app
  network.kml      - for Google Earth / Google My Maps
"""
import glob, json, math, re, sys, os
import xml.etree.ElementTree as ET

SRC = sys.argv[1] if len(sys.argv) > 1 else "/mnt/user-data/uploads"
OUT = sys.argv[2] if len(sys.argv) > 2 else "/home/claude/rail/out"
os.makedirs(OUT, exist_ok=True)
NS = {"g": "http://www.topografix.com/GPX/1/0"}

SIGNAL_RE = re.compile(r"^([A-Z][a-z])(\d+)(p?)(\$?)\??$")
KM_RE = re.compile(r"^(\d{1,3})(\$?)$")


def hav(a, b):
    R = 6371000.0
    la1, lo1, la2, lo2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    d = math.sin((la2 - la1) / 2) ** 2 + math.cos(la1) * math.cos(la2) * math.sin((lo2 - lo1) / 2) ** 2
    return 2 * R * math.asin(math.sqrt(d))


def perp(p, a, b):
    # perpendicular distance in metres using local equirectangular projection
    k = math.cos(math.radians(a[0]))
    ax, ay = a[1] * k * 111320, a[0] * 110540
    bx, by = b[1] * k * 111320, b[0] * 110540
    px, py = p[1] * k * 111320, p[0] * 110540
    dx, dy = bx - ax, by - ay
    if dx == dy == 0:
        return math.hypot(px - ax, py - ay)
    t = max(0, min(1, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)))
    return math.hypot(px - (ax + t * dx), py - (ay + t * dy))


def simplify(pts, tol=2.5):
    # iterative Douglas-Peucker
    if len(pts) < 3:
        return pts
    keep = [False] * len(pts)
    keep[0] = keep[-1] = True
    stack = [(0, len(pts) - 1)]
    while stack:
        s, e = stack.pop()
        dmax, idx = 0, None
        for i in range(s + 1, e):
            d = perp(pts[i], pts[s], pts[e])
            if d > dmax:
                dmax, idx = d, i
        if idx is not None and dmax > tol:
            keep[idx] = True
            stack += [(s, idx), (idx, e)]
    return [p for p, k in zip(pts, keep) if k]


def classify(raw):
    """Split a waypoint name into one or more typed features."""
    out = []
    name = raw.strip()
    if not name:
        return out
    parts = [x.strip() for x in re.split(r"[,]", name) if x.strip()]
    # "Re15 200km" -> two parts
    expanded = []
    for p in parts:
        m = re.match(r"^(\S+)\s+(\d{1,3})\s*km$", p, re.I)
        expanded += [m.group(1), m.group(2)] if m else [p]
    for p in expanded:
        pl = p.lower()
        m = SIGNAL_RE.match(p)
        if m:
            out.append({"type": "signal", "name": m.group(1) + m.group(2) + m.group(3),
                        "approach": bool(m.group(3)), "flag": bool(m.group(4)), "raw": raw})
            continue
        m = KM_RE.match(p)
        if m:
            out.append({"type": "km", "name": m.group(1), "km": int(m.group(1)),
                        "flag": bool(m.group(2)), "raw": raw})
            continue
        if p == "$":
            out.append({"type": "marker", "name": "$", "raw": raw})
        elif pl == "sp":
            out.append({"type": "speed", "name": "Sp", "raw": raw})
        elif pl.startswith("neutral"):
            out.append({"type": "neutral", "name": "Neutral section", "raw": raw})
        elif "level crossing" in pl:
            out.append({"type": "crossing", "name": "Level crossing", "raw": raw})
        elif "shunt" in pl:
            sm = re.match(r"^([A-Z][a-z]\d+)", p)
            out.append({"type": "signal", "name": (sm.group(1) if sm else p), "shunt": True,
                        "approach": False, "flag": False, "raw": raw})
        else:
            out.append({"type": "other", "name": p, "raw": raw})
    return out


features, summary = [], []
for f in sorted(glob.glob(os.path.join(SRC, "*.gpx"))):
    root = ET.parse(f).getroot()
    desc = (root.findtext("g:desc", default="", namespaces=NS) or "").strip()
    route = desc or os.path.basename(f)
    rec = (root.findtext("g:name", default="", namespaces=NS) or "").replace("GPS Logger ", "")
    pts = []
    for tp in root.iter("{%s}trkpt" % NS["g"]):
        pts.append((float(tp.get("lat")), float(tp.get("lon"))))
    # drop GPS jumps (>150 m between consecutive 1 s fixes)
    clean = [pts[0]] if pts else []
    for p in pts[1:]:
        if hav(clean[-1], p) < 150:
            clean.append(p)
    simp = simplify(clean)
    length = sum(hav(simp[i], simp[i + 1]) for i in range(len(simp) - 1))
    features.append({"type": "Feature",
                     "properties": {"kind": "track", "route": route, "recorded": rec,
                                    "length_m": round(length)},
                     "geometry": {"type": "LineString",
                                  "coordinates": [[round(lo, 7), round(la, 7)] for la, lo in simp]}})
    counts = {}
    for w in root.findall("g:wpt", NS):
        nm = w.findtext("g:name", default="", namespaces=NS)
        lat, lon = float(w.get("lat")), float(w.get("lon"))
        for c in classify(nm):
            c.update({"kind": c.pop("type"), "route": route, "time": w.findtext("g:time", default="", namespaces=NS)})
            counts[c["kind"]] = counts.get(c["kind"], 0) + 1
            features.append({"type": "Feature", "properties": c,
                             "geometry": {"type": "Point", "coordinates": [round(lon, 7), round(lat, 7)]}})
    summary.append((route, len(pts), len(simp), round(length / 1000, 1), counts))

net = {"type": "FeatureCollection",
       "name": "Goonyella network (Tyson's recordings)",
       "features": features}
with open(os.path.join(OUT, "network.geojson"), "w") as fh:
    json.dump(net, fh, separators=(",", ":"))

# ---- KML for Google Earth / My Maps ----
def esc(s):
    return (s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))

styles = {
    "signal": "ff0000ff", "km": "ff00ffff", "speed": "ffff8800", "neutral": "ffff00ff",
    "crossing": "ff00aaff", "marker": "ff888888", "other": "ffffffff",
}
icon = "http://maps.google.com/mapfiles/kml/shapes/placemark_circle.png"
k = ['<?xml version="1.0" encoding="UTF-8"?>', '<kml xmlns="http://www.opengis.net/kml/2.2"><Document>',
     "<name>Goonyella network - stitched</name>",
     '<Style id="track"><LineStyle><color>ff2266ff</color><width>4</width></LineStyle></Style>']
for kind, col in styles.items():
    k.append(f'<Style id="{kind}"><IconStyle><color>{col}</color><scale>0.8</scale><Icon><href>{icon}</href></Icon></IconStyle></Style>')
folders = {}
for ft in features:
    p = ft["properties"]
    if p["kind"] == "track":
        folders.setdefault("Tracks", []).append(
            f'<Placemark><name>{esc(p["route"])}</name><styleUrl>#track</styleUrl><LineString><tessellate>1</tessellate><coordinates>'
            + " ".join(f"{c[0]},{c[1]}" for c in ft["geometry"]["coordinates"]) + "</coordinates></LineString></Placemark>")
    else:
        label = p["name"] + (" km" if p["kind"] == "km" else "")
        c = ft["geometry"]["coordinates"]
        folders.setdefault({"signal": "Signals", "km": "Km pegs"}.get(p["kind"], "Other markers"), []).append(
            f'<Placemark><name>{esc(label)}</name><description>{esc(p["route"])} | logged as "{esc(p["raw"])}"</description>'
            f'<styleUrl>#{p["kind"]}</styleUrl><Point><coordinates>{c[0]},{c[1]}</coordinates></Point></Placemark>')
for name in ["Tracks", "Km pegs", "Signals", "Other markers"]:
    k.append(f"<Folder><name>{name}</name>" + "".join(folders.get(name, [])) + "</Folder>")
k.append("</Document></kml>")
with open(os.path.join(OUT, "network.kml"), "w") as fh:
    fh.write("\n".join(k))

for s in summary:
    print(s)
print("features", len(features), "geojson KB", os.path.getsize(os.path.join(OUT, "network.geojson")) // 1024)
