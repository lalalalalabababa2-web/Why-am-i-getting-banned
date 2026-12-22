# gives the cars parts that move: a round steering wheel (tag 1), two wipers (tags 2 and 3), and exhaust tips where the model has none.
# run once per car file: python3 tools/rig.py web/assets hatch sedan pickup coupe
import sys, json, struct, numpy as np
D = sys.argv[1]
def load(n):
    b = open(f'{D}/car_{n}.bin', 'rb').read(); k = struct.unpack('<I', b[:4])[0]; h = json.loads(b[4:4 + k]); o = 4 + k; P = []
    for nm, nv, ni in [p[:3] for p in h['parts']]:
        def g(t, c, w):
            nonlocal o; a = np.frombuffer(b, t, nv * c, o).reshape(-1, c).copy(); o += nv * w; return a
        pos, nk, uv, ao, col = g('<f4', 3, 12), g('i1', 4, 4), g('<f4', 2, 8), g('u1', 4, 4), g('u1', 4, 4); idx = np.frombuffer(b, '<u4', ni, o).reshape(-1, 3).copy(); o += ni * 4; P.append([nm, pos, nk, uv, ao, col, idx])
    return h, P
def save(n, h, P):
    h = {'rig': 1, **h, 'parts': [[p[0], len(p[1]), p[6].size] for p in P]}; j = json.dumps(h).encode(); j += b' ' * (-len(j) % 4)
    open(f'{D}/car_{n}.bin', 'wb').write(struct.pack('<I', len(j)) + j + b''.join(b''.join(a.tobytes() for a in p[1:]) for p in P))
def comps(pos, idx):
    _, inv = np.unique(np.round(pos * 2000).astype(int), axis=0, return_inverse=True); inv = inv.ravel(); par = list(range(inv.max() + 1))
    def f(x):
        while par[x] != x: par[x] = par[par[x]]; x = par[x]
        return x
    for t in idx:
        a = f(inv[t[0]]); par[f(inv[t[1]])] = a; par[f(inv[t[2]])] = f(a)
    return np.array([f(x) for x in inv])
class Mesh:
    def __init__(s): s.p, s.n, s.c, s.k, s.t, s.i, s.uv = [], [], [], [], [], [], {}
    def grid(s, P, N, col, kd, tag):  # P, N: (a, b, 3), closed or open as given
        a, b, _ = P.shape; o = len(s.p); s.p += list(P.reshape(-1, 3)); s.n += list(N.reshape(-1, 3)); m = a * b; s.c += [col] * m; s.k += [kd] * m; s.t += [tag] * m
        for i in range(a - 1):
            for j in range(b - 1): q = o + i * b + j; s.i += [(q, q + b, q + 1), (q + 1, q + b, q + b + 1)]
    def tube(s, line, r, up, col, kd, tag, seg=8):
        line = np.array(line, float); ts = np.gradient(line, axis=0); ts /= np.linalg.norm(ts, axis=1)[:, None]; r = np.broadcast_to(r, len(line)); a = np.linspace(0, 2 * np.pi, seg + 1); P, N = [], []
        for q, t, rr in zip(line, ts, r): x = np.cross(up, t); x /= np.linalg.norm(x); y = np.cross(t, x); n = np.cos(a)[:, None] * x + np.sin(a)[:, None] * y; P.append(q + n * rr); N.append(n)
        s.grid(np.array(P), np.array(N), col, kd, tag)
    def box(s, c, ax, half, col, kd, tag):
        ax = np.array(ax); c = np.array(c)
        for d in range(3):
            for sg in (-1, 1):
                u, v = ax[(d + 1) % 3] * half[(d + 1) % 3], ax[(d + 2) % 3] * half[(d + 2) % 3]; f = c + ax[d] * half[d] * sg; P = np.array([[f + u * i + v * j for j in (-sg, sg)] for i in (-1, 1)]); s.grid(P, np.broadcast_to(ax[d] * sg, P.shape), col, kd, tag)
    def into(s, part):
        o = len(part[1]); n = len(s.p); nn = np.array(s.n); nn /= np.linalg.norm(nn, axis=1)[:, None]; tx = np.zeros((n, 2), '<f4')
        for q, w in s.uv.items(): tx[q:q + 4] = [(-1.2, -.5), (1.2, -.5), (-1.2, .5), (1.2, .5)] if w == 1 else [(-1, -1), (1, -1), (-1, 1), (1, 1)]
        add = [np.array(s.p, '<f4'), np.c_[np.round(nn * 127), s.k].astype('i1'), tx, np.c_[np.full(n, 215), np.full(n, 255), np.full(n, 255), s.t].astype('u1'), np.array(s.c, 'u1')]
        for k in range(5): part[k + 1] = np.concatenate([part[k + 1], add[k]])
        part[6] = np.concatenate([part[6], (np.array(s.i) + o).astype('<u4')])
RUB, STEEL, RED = (28, 28, 29, 100), (138, 138, 140, 206), (150, 24, 18, 90)  # colour and material as in the paint shop: alpha over 140 is metal
CAR = {  # wheel centre, lean; wiper pivots, reach; pipes (x, y, z start, z end, radius)
 'hatch':  dict(dash=(-.350, 1.078, -.68), eye=(-.35, 1.30, .06), c=(-.349, 1.02, -.45), n=(0, .30, .954), r=.172, wp=(-.52, .02), wl=.50, pipes=[]),
 'sedan':  dict(dash=(-.340, .885, -.452), eye=(-.35, 1.12, .06), c=(-.340, .838, -.275), n=(0, .47, .883), r=.188, wp=(-.52, .06), wl=.44, pipes=[]),
 'pickup': dict(dash=(-.338, .912, -.548), eye=(-.33, 1.08, .02), c=(-.338, .800, -.422), n=(0, .42, .907), r=.190, wp=(-.50, .06), wl=.46, pipes=[(-.52, .235, 1.75, 2.30, .036)]),
 'coupe':  dict(dash=(-.339, .972, -.84), eye=(-.35, 1.16, -.10), c=(-.339, .915, -.595), n=(0, .34, .940), r=.180, wp=(-.52, .04), wl=.54, pipes=[(-.52, .235, 1.75, 2.20, .042), (.52, .235, 1.75, 2.20, .042)])}
def two(x, y, z, hw, hh): return [('door_FL', (-x, y, z), hw, hh, 0), ('door_FR', (x, y, z), hw, hh, 0)]
MIR = {'hatch': two(.811, 1.1075, -.446, .054, .037) + [('body', (.003, 1.430, -.094), .125, .028, 0)], 'sedan': two(.829, .935, -.383, .074, .043) + [('body', (-.010, 1.221, -.190), .098, .024, 0)],
 'pickup': [('body', (.03, 1.095, -.30), .105, .027, 1)], 'coupe': two(.839, .948, -.742, .062, .052) + [('body', (-.005, 1.255, -.262), .110, .028, 0)]}
for n in sys.argv[2:]:
    h, P = load(n)
    if h.get('rig'): print(n, 'already done'); continue
    K = CAR[n]; body = next(p for p in P if p[0] == 'body'); pos, nk, uv, ao, col, idx = body[1:]; r = comps(pos, idx); gone = set()
    gl = (nk[:, 3] == 6) & (ao[:, 2] == 0); g = pos[gl & (np.abs(nk[:, 0]) < 90) & (pos[:, 2] < .3) & (np.abs(pos[:, 0]) < .62)]; lo, hi = g[g[:, 1] < g[:, 1].min() + .05], g[g[:, 1] > g[:, 1].max() - .05]; a, b = lo[np.abs(lo[:, 0]) < .3], hi[np.abs(hi[:, 0]) < .3]; a = (a if len(a) else lo).mean(0); b = (b if len(b) else hi).mean(0)
    O = np.array([0, a[1], a[2]]); U = np.array([0, b[1] - a[1], b[2] - a[2]]); H = np.linalg.norm(U); U /= H; N = np.array([0, U[2], -U[1]]); x, u, d = g[:, 0], (g - O) @ U, (g - O) @ N; fit = np.linalg.lstsq(np.c_[np.ones_like(x), x * x, u, u * u], d, rcond=None)[0]; dep = lambda x, u: fit[0] + fit[1] * x * x + fit[2] * u + fit[3] * u * u
    for c in np.unique(r):
        v = np.where(r == c)[0]; q = pos[v]; l, t = q.min(0), q.max(0); s = t - l; m = (l + t) / 2; near = np.abs(m - np.array(K['c'])); e = (q - O); 
        if near[0] < .06 and near[1] < .10 and near[2] < .09 and s.max() < .45 and .12 < s[0] and len(v) < 200: gone.add(c)
        if s[1] < .09 and .2 < s[0] < .55 and s[2] < .17 and np.abs(e @ U).max() < .16 and np.abs(e @ N).max() < .14 and not gl[v].any(): gone.add(c)
    body[6] = idx[~np.isin(r[idx[:, 0]], list(gone))]
    if n == 'pickup': t = body[6]; body[6] = t[~((nk[t[:, 0], 3] == 7) & (pos[t].max(1)[:, 0] < -.45))]  # the net over the driver's window, a solid black sheet from the seat
    M = Mesh(); C, ax = np.array(K['c']), np.array(K['n']) / np.linalg.norm(K['n']); X = np.array([1., 0, 0]); Y = np.cross(ax, X); R = K['r']; A = np.linspace(0, 2 * np.pi, 41); ring = C + R * (np.cos(A)[:, None] * X + np.sin(A)[:, None] * Y)
    B = np.linspace(0, 2 * np.pi, 9); Pn = np.array([[C + (R + .0135 * np.cos(q)) * (np.cos(t) * X + np.sin(t) * Y) + ax * .0135 * np.sin(q) for q in B] for t in A]); Nn = np.array([[np.cos(q) * (np.cos(t) * X + np.sin(t) * Y) + ax * np.sin(q) for q in B] for t in A]); M.grid(Pn, Nn, RUB, 0, 1)
    top = np.linspace(np.pi / 2 - .09, np.pi / 2 + .09, 5); M.grid(np.array([[C + (R + .0142 * np.cos(q)) * (np.cos(t) * X + np.sin(t) * Y) + ax * .0142 * np.sin(q) for q in B] for t in top]), np.array([[np.cos(q) * (np.cos(t) * X + np.sin(t) * Y) + ax * np.sin(q) for q in B] for t in top]), RED, 0, 1)
    for t in (np.pi * .02, np.pi * .98, -np.pi / 2): e = np.cos(t) * X + np.sin(t) * Y; M.box(C - ax * .022 + e * R * .52, [e, np.cross(ax, e), ax], [R * .47, .014, .003], STEEL if n in ('hatch', 'coupe') else RUB, 0, 1)
    M.tube([C - ax * .05, C - ax * .012, C - ax * .008], [.045, .045, .001], X, RUB, 0, 1, 16); M.tube([C - ax * .30, C - ax * .05], .024, X, RUB, 0, 0, 10)
    pu = .035
    for k, px in enumerate(K['wp']):
        at = lambda rr, w, hh: O + X * (px + rr) + U * (pu + w) + N * (dep(px + rr, pu + w) + hh); L = K['wl']; rr = np.linspace(.02, L * .62, 6); M.tube([at(q, 0, .022 - .008 * i / 5) for i, q in enumerate(rr)], np.linspace(.008, .0045, 6), N, RUB, 0, 2 + k, 6)
        rr = np.linspace(L * .16, L, 10); M.tube([at(q, 0, .010) for q in rr], .0055, N, RUB, 0, 2 + k, 6); M.tube([at(-.012, 0, .012), at(.03, 0, .020)], .012, N, RUB, 0, 2 + k, 8)
    # instrument panel facing the driver, drawn by the shader from the car's real numbers (tag 4), in a hooded box
    C2, E = np.array(K['dash']), np.array(K['eye']); f = E - C2; f /= np.linalg.norm(f); u2 = np.cross(f, X); u2 /= np.linalg.norm(u2); w2, h2 = .150, .0625; o = len(M.p); M.p += [C2 + X * w2 * i + u2 * h2 * j for j in (-1, 1) for i in (-1, 1)]; M.n += [f] * 4; M.c += [(255, 255, 255, 60)] * 4; M.k += [0] * 4; M.t += [4] * 4; M.i += [(o, o + 1, o + 2), (o + 2, o + 1, o + 3)]; M.uv[o] = 1
    ax_ = [X, u2, f]; M.box(C2 - f * .022, ax_, [w2 + .010, h2 + .010, .020], RUB, 0, 0); M.box(C2 + u2 * (h2 + .007) + f * .016, ax_, [w2 + .010, .004, .022], RUB, 0, 0)
    for q in (-1, 1): M.box(C2 + X * q * (w2 + .007) + f * .010, ax_, [.004, h2 + .008, .014], RUB, 0, 0)
    # working mirrors: a pane in front of each housing, its normal turned so that the driver looks straight back in it (tag 5)
    for (part, (mx, my, mz), hw, hh, box) in MIR[n]:
        T = Mesh(); m = np.array([mx, my, mz]); e = E - m; e /= np.linalg.norm(e); aim = e + np.array([0, .035, 1.]); aim /= np.linalg.norm(aim); fc = np.array([-.18 * np.sign(mx) if abs(mx) > .5 else -.10, -.02, 1.]); fc /= np.linalg.norm(fc); a1 = np.cross([0, 1., 0], fc); a1 /= np.linalg.norm(a1); a2 = np.cross(fc, a1)
        if box: T.box(m - fc * .014, [a1, a2, fc], [hw + .006, hh + .006, .012], RUB, 0, 0); T.box(m - fc * .02 + np.array([0, .045, -.01]), np.eye(3), [.008, .035, .008], RUB, 0, 0)
        o = len(T.p); T.p += [m + a1 * hw * i + a2 * hh * j for j in (-1, 1) for i in (-1, 1)]; T.n += [aim] * 4; T.c += [(255, 255, 255, 150)] * 4; T.k += [0] * 4; T.t += [5] * 4; T.i += [(o, o + 1, o + 2), (o + 2, o + 1, o + 3)]; T.uv[o] = (hw, hh); T.into(next(p for p in P if p[0] == part))
    for x0, y0, za, zb, rad in K['pipes']:
        a_ = np.array([x0, y0, za]); b_ = np.array([x0, y0, zb]); M.tube([a_, b_], rad, X * 0 + np.array([0, 1., 0]), STEEL, 0, 0, 18); inner = Mesh(); M.tube([b_, b_ - [0, 0, .002], b_ - [0, 0, .16]], [rad, rad * .88, rad * .86], np.array([0, 1., 0]), (20, 18, 17, 120), 0, 0, 18)
    M.into(body); save(n, h, P); print(n, 'removed', len(gone), 'added', len(M.p), 'O', O.round(4).tolist(), 'U', U.round(4).tolist(), 'H', round(H, 3), 'fit', fit.round(4).tolist(), 'err', np.abs(dep(x, u) - d).max().round(3), 'body lo/hi', body[1].min(0).round(2), body[1].max(0).round(2))
