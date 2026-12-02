import json, math
d = json.load(open('network.geojson'))
def hav(a,b):
    R=6371000; la1,lo1,la2,lo2=map(math.radians,(a[1],a[0],b[1],b[0]))
    h=math.sin((la2-la1)/2)**2+math.cos(la1)*math.cos(la2)*math.sin((lo2-lo1)/2)**2
    return 2*R*math.asin(math.sqrt(h))
def proj(line,cum,p):
    k=math.cos(math.radians(p[1])); best=(1e18,0)
    for i in range(len(line)-1):
        ax,ay=line[i][0]*111320*k,line[i][1]*110540; bx,by=line[i+1][0]*111320*k,line[i+1][1]*110540
        px,py=p[0]*111320*k,p[1]*110540; dx,dy=bx-ax,by-ay; L=dx*dx+dy*dy
        t=max(0,min(1,((px-ax)*dx+(py-ay)*dy)/L)) if L else 0
        dd=math.hypot(px-ax-t*dx,py-ay-t*dy)
        if dd<best[0]: best=(dd,cum[i]+t*(cum[i+1]-cum[i]))
    return best
def at(line,cum,a):
    for i in range(len(cum)-1):
        if cum[i+1]>=a:
            t=(a-cum[i])/(cum[i+1]-cum[i]) if cum[i+1]>cum[i] else 0
            return [round(line[i][0]+t*(line[i+1][0]-line[i][0]),7), round(line[i][1]+t*(line[i+1][1]-line[i][1]),7)]
    return line[-1]
feats=[f for f in d['features'] if not f['properties'].get('estimated')]
tracks=[f for f in feats if f['properties']['kind']=='track']
real=[f for f in feats if f['properties']['kind']=='km']
added=[]; skipped=[]
for t in tracks:
    line=t['geometry']['coordinates']; cum=[0]
    for i in range(1,len(line)): cum.append(cum[-1]+hav(line[i-1],line[i]))
    route=t['properties']['route']
    pegs=[]
    for f in real:
        if f['properties']['route']!=route: continue
        dd,a=proj(line,cum,f['geometry']['coordinates'])
        if dd<80: pegs.append((a,f['properties']['km']))
    pegs.sort()
    for (a1,k1),(a2,k2) in zip(pegs,pegs[1:]):
        dk=k2-k1
        if abs(dk)<2: continue
        per=(a2-a1)/abs(dk)
        if abs(dk)>25 or not (700<per<1350):
            if abs(dk)<=25: skipped.append((route,k1,k2,round(per)))
            continue
        step=1 if dk>0 else -1
        for j,k in enumerate(range(k1+step,k2,step),1):
            pos=at(line,cum,a1+per*j)
            # skip if a real peg with this number already exists nearby on another recording
            if any(r['properties']['km']==k and hav(r['geometry']['coordinates'],pos)<400 for r in real): continue
            if any(x['properties']['km']==k and hav(x['geometry']['coordinates'],pos)<400 for x in added): continue
            added.append({"type":"Feature","properties":{"kind":"km","name":str(k),"km":k,"flag":False,"estimated":True,
                "raw":f"estimated between {k1} and {k2}","route":route,"time":""},"geometry":{"type":"Point","coordinates":pos}})
d['features']=feats+added
json.dump(d,open('network.geojson','w'),separators=(',',':'))
print('added',len(added))
from collections import defaultdict
g=defaultdict(list)
for x in added: g[x['properties']['route']].append(x['properties']['km'])
for r,v in g.items(): print(r, sorted(v))
print('skipped odd gaps',skipped)
