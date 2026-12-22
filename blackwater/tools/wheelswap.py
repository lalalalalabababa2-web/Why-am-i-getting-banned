"""wheelswap.py <assets> <to> <from>: give one car another car's wheel, scaled to fit, with the pictures it needs.
Used once: the coupe's own rim did not survive simplification, so it wears the hatch's alloys."""
import json, shutil, struct, sys
import numpy as np
A, to, fr = sys.argv[1:4]
def read(n):
    b = open(f'{A}/car_{n}.bin', 'rb').read(); k = struct.unpack('<I', b[:4])[0]; h = json.loads(b[4:4 + k]); o = 4 + k; P = {}
    def take(t, c, w):
        nonlocal o; a = np.frombuffer(b, t, c * w, o).reshape(c, w).copy(); o += a.nbytes; return a
    for e in h['parts']:
        nm, nv, ni = e[:3]; P[nm] = dict(pos=take('<f4', nv, 3), nk=take('i1', nv, 4), uv=take('<f4', nv, 2), ao=take('u1', nv, 4), col=take('u1', nv, 4), idx=take('<u4', ni, 1))
    assert o == len(b), (o, len(b)); return h, P, k
h, P, k = read(to); g, Q, _ = read(fr); w, q = P['wheel'], Q['wheel']
size = lambda m: (np.ptp(m['pos'][:, 0]), np.hypot(m['pos'][:, 1], m['pos'][:, 2]).max())
print(h['parts'][0], 'was width, radius', size(w), 'layers', np.unique(w['ao'][:, 1]), 'new', size(q), np.unique(q['ao'][:, 1]), 'kinds', np.unique(q['nk'][:, 3]))
(aw, ar), (bw, br) = size(w), size(q); sx, sr = min(aw / bw, 1.05), ar / br; q['pos'] *= np.float32([sx, sr, sr])
mid = lambda m: (m['pos'][:, 0].max() + m['pos'][:, 0].min()) / 2
q['pos'][:, 0] += mid(w) - mid(q)
others = {n for m, p in P.items() if m != 'wheel' for n in np.unique(p['ao'][:, 1])}; L = h['layers']
for old in np.unique(q['ao'][:, 1]):
    if old >= g['layers']: continue
    m = q['ao'][:, 1] == old; q['ao'][m, 1] = 200 + L; shutil.copy(f'{A}/car_{fr}_{old}.webp', f'{A}/car_{to}_{L}.webp'); print('layer', old, '->', L); L += 1
m = q['ao'][:, 1] >= 200; q['ao'][m, 1] -= 200
P['wheel'] = q; h['layers'] = L
for e in h['parts']:
    if e[0] == 'wheel': e[1], e[2] = len(q['pos']), len(q['idx'])
t = json.dumps(h).encode(); t += b' ' * (-(len(t) + 4) % 4)
open(f'{A}/car_{to}.bin', 'wb').write(struct.pack('<I', len(t)) + t + b''.join(P[e[0]][c].tobytes() for e in h['parts'] for c in ('pos', 'nk', 'uv', 'ao', 'col', 'idx')))
