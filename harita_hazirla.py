#!/usr/bin/env python3
"""OSM -> yol.bin (Araç Paneli offline harita).
Kurulum:  pip install osmium
Kullanım: python harita_hazirla.py turkey-latest.osm.pbf yol.bin minLon minLat maxLon maxLat
Örnek (İzmir): python harita_hazirla.py turkey-latest.osm.pbf yol.bin 26.0 37.7 28.6 39.5
"""
import sys, re, struct, array, osmium

CLS = {'motorway':0,'motorway_link':0,'trunk':1,'trunk_link':1,'primary':2,'primary_link':2,
       'secondary':3,'secondary_link':3,'tertiary':4,'tertiary_link':4,
       'unclassified':5,'residential':5,'living_street':6,'service':6}
DEF = {'motorway':120,'trunk':110,'primary':90,'secondary':70,'tertiary':50,
       'unclassified':50,'residential':50,'living_street':20,'service':30}

def parse_speed(s):
    if not s: return None
    s = s.strip().lower()
    m = re.match(r'^(\d+)\s*(mph)?$', s)
    if m:
        v = int(m.group(1)); return min(140, round(v*1.609) if m.group(2) else v)
    if s.endswith(':urban'): return 50
    if s.endswith(':rural'): return 90
    if s.endswith(':motorway'): return 120
    return None

class H(osmium.SimpleHandler):
    def __init__(s, bb):
        super().__init__()
        s.bb = bb; s.idx = {}
        s.lat = array.array('i'); s.lon = array.array('i')
        s.ea = array.array('i'); s.eb = array.array('i'); s.en = array.array('i')
        s.sp = bytearray(); s.fl = bytearray(); s.names = {}; s.nl = []
    def nid(s, ref, la, lo):
        i = s.idx.get(ref)
        if i is None:
            i = len(s.lat); s.idx[ref] = i
            s.lat.append(int(round(la*1e6))); s.lon.append(int(round(lo*1e6)))
        return i
    def way(s, w):
        hw = w.tags.get('highway')
        if hw not in CLS or w.tags.get('access') in ('no', 'private'): return
        try: pts = [(n.ref, n.lat, n.lon) for n in w.nodes]
        except osmium.InvalidLocationError: return
        if len(pts) < 2: return
        x0, y0, x1, y1 = s.bb
        if not any(x0 <= p[2] <= x1 and y0 <= p[1] <= y1 for p in pts): return
        ow = w.tags.get('oneway', ''); oneway = False; rev = False
        if ow in ('yes', 'true', '1'): oneway = True
        elif ow == '-1': oneway = True; rev = True
        elif w.tags.get('junction') == 'roundabout' or (hw in ('motorway', 'motorway_link') and ow != 'no'): oneway = True
        ids = [s.nid(*p) for p in pts]
        if rev: ids.reverse()
        ms = parse_speed(w.tags.get('maxspeed')); explicit = ms is not None
        if ms is None: ms = 50 if hw.endswith('_link') else DEF[hw]
        nm = w.tags.get('name') or w.tags.get('ref') or ''
        ni = -1
        if nm:
            ni = s.names.get(nm)
            if ni is None: ni = len(s.nl); s.names[nm] = ni; s.nl.append(nm)
        flag = (1 if oneway else 0) | (2 if explicit else 0) | (CLS[hw] << 2)
        for a, b in zip(ids, ids[1:]):
            if a == b: continue
            s.ea.append(a); s.eb.append(b); s.en.append(ni); s.sp.append(ms); s.fl.append(flag)

def put(arr, f):
    if sys.byteorder == 'big':
        arr = array.array('i', arr); arr.byteswap()
    arr.tofile(f)

def main():
    if len(sys.argv) != 7: print(__doc__); sys.exit(1)
    src, dst = sys.argv[1], sys.argv[2]
    bb = tuple(float(x) for x in sys.argv[3:7])
    h = H(bb); h.apply_file(src, locations=True)
    print("düğüm:", len(h.lat), "kenar:", len(h.ea), "isim:", len(h.nl))
    with open(dst, 'wb') as f:
        f.write(struct.pack('<4siii', b'YOL1', len(h.lat), len(h.ea), len(h.nl)))
        for a in (h.lat, h.lon, h.ea, h.eb, h.en): put(a, f)
        f.write(bytes(h.sp)); f.write(bytes(h.fl))
        for nm in h.nl:
            b = nm.encode('utf-8')[:65535]; f.write(struct.pack('<H', len(b)) + b)
    print("yazıldı:", dst)

main()
