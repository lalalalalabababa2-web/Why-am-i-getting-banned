import * as THREE from 'three';
import { RoundedBoxGeometry } from 'three/examples/jsm/geometries/RoundedBoxGeometry.js';
import { mergeGeometries } from 'three/examples/jsm/utils/BufferGeometryUtils.js';

export const rng = (s) => () => { s = (s + 0x6D2B79F5) | 0; let t = Math.imul(s ^ (s >>> 15), 1 | s);
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };

// Tiling procedural surface textures: used both as bump and as faint colour mottling.
const TEX = {};
function surface(kind) {
  if (TEX[kind]) return TEX[kind];
  const n = 256, c = document.createElement('canvas'); c.width = c.height = n; const x = c.getContext('2d'), im = x.createImageData(n, n), R = rng(kind.length * 91 + kind.charCodeAt(0));
  const grid = f => { const g = [...Array(f * f)].map(() => R()); return (u, v) => { const X = u * f, Y = v * f, i = Math.floor(X), j = Math.floor(Y), s = a => a * a * (3 - 2 * a), a = s(X - i), b = s(Y - j), q = (p, o) => g[((o % f) + f) % f * f + ((p % f) + f) % f]; return (q(i, j) * (1 - a) + q(i + 1, j) * a) * (1 - b) + (q(i, j + 1) * (1 - a) + q(i + 1, j + 1) * a) * b; }; };
  const o = [4, 8, 16, 32, 64, 128].map(grid), fbm = (u, v, a = 0) => { let t = 0, w = .5, k = 0; for (let i = a; i < 6; i++) { t += o[i](u, v) * w; k += w; w *= .55; } return t / k; };
  const F = { skin: (u, v) => .55 + .45 * fbm(u, v, 3), cloth: (u, v) => .45 + .3 * Math.abs(Math.sin(u * Math.PI * 64)) * Math.abs(Math.sin(v * Math.PI * 64)) + .25 * fbm(u, v, 1),
    knit: (u, v) => { const X = u * 24, Y = v * 32 + Math.abs((X % 1) - .5) * 1.3; return .3 + .55 * Math.abs(Math.sin(Y * Math.PI)) * Math.sin((X % 1) * Math.PI) ** .5 + .15 * fbm(u, v, 3); },
    wood: (u, v) => .35 + .65 * Math.abs(Math.sin((fbm(u, v * .5) * 5 + u * 14) * Math.PI)) * (.6 + .4 * o[5](u, v)), rough: (u, v) => fbm(u, v), leaf: (u, v) => Math.pow(fbm(u, v, 2), 1.6) * 1.5, metal: (u, v) => .7 + .3 * o[5](u * .1, v) };
  for (let j = 0; j < n; j++) for (let i = 0; i < n; i++) { const h = Math.min(255, 255 * F[kind](i / n, j / n)), k = (j * n + i) * 4; im.data[k] = im.data[k + 1] = im.data[k + 2] = h; im.data[k + 3] = 255; }
  x.putImageData(im, 0, 0); return TEX[kind] = c;
}
const KIND = { skin: [3, 1, .35, .10], cloth: [5, 3, 1.3, .3], knit: [3, 2, 2.2, .4], wood: [1, 2, 1.6, .5], rough: [2, 2, 2.2, .4], leaf: [5, 4, 5, .65], metal: [2, 2, .5, .15] };
export function mat(c, r = 0.75, o = {}, kind = null, rep = 1) {
  const m = new THREE.MeshStandardMaterial({ color: c, roughness: r, ...o });
  if (kind) {
    const [u, v, bump, tint] = KIND[kind], t = new THREE.CanvasTexture(surface(kind)); t.wrapS = t.wrapT = THREE.RepeatWrapping; t.repeat.set(u * rep, v * rep); t.anisotropy = 4;
    m.bumpMap = t; m.bumpScale = bump; m.roughnessMap = null;
    m.onBeforeCompile = s => { s.fragmentShader = s.fragmentShader.replace('#include <color_fragment>', `#include <color_fragment>\n diffuseColor.rgb *= mix(1., .55 + .8 * texture2D(bumpMap, vBumpMapUv).g, ${tint.toFixed(2)});`); };
    m.customProgramCacheKey = () => 'k' + tint;
  }
  return m;
}
// Cauliflower lump: a sphere pushed out by overlapping round bumps. Clouds, leaves, stones.
export function lump(r = 1, seed = 1, amp = .2, size = .62, a = 40, b = 28) {
  const g = new THREE.SphereGeometry(1, a, b), R = rng(seed), p = g.attributes.position, v = new THREE.Vector3(), d = [...Array(34)].map(() => new THREE.Vector3(R() - .5, R() - .5, R() - .5).normalize());
  for (let i = 0; i < p.count; i++) { v.fromBufferAttribute(p, i).normalize(); let m = 0; for (const q of d) { const k = 1 - v.angleTo(q) / size; if (k > 0) m = Math.max(m, Math.sqrt(1 - (1 - k) ** 2)); } v.multiplyScalar(r * (1 - amp * .5 + amp * m)); p.setXYZ(i, v.x, v.y, v.z); }
  g.computeVertexNormals(); return g;
}
const G = () => new THREE.Group();
export function add(parent, geo, m, p = [0, 0, 0], s = 1, r = [0, 0, 0]) {
  const k = new THREE.Mesh(geo, m); k.position.set(...p); k.rotation.set(...r);
  Array.isArray(s) ? k.scale.set(...s) : k.scale.setScalar(s);
  k.castShadow = k.receiveShadow = true; parent.add(k); return k;
}
const sph = (r = 1, a = 28, b = 18) => new THREE.SphereGeometry(r, a, b);
const cap = (r, l) => new THREE.CapsuleGeometry(r, l, 6, 16);
const DARK = mat('#1c1626', 0.25), WHITE = mat('#fffaf0', 0.3);

// Eye: iris and lids are caps on concentric spheres, so gaze and blinks are plain rotations.
function eye(parent, pos, r, lidMat, squash = 0.55, irisCol = null) {
  const g = G(); g.position.set(...pos); g.scale.set(1, 1.12, squash); parent.add(g);
  const c = (rad, ang, m) => { const h = G(); g.add(h); add(h, new THREE.SphereGeometry(r * rad, 28, 10, 0, 6.2832, 0, ang), m, [0, 0, 0], 1, [Math.PI / 2, 0, 0]).castShadow = false; return h; };
  add(g, sph(r), WHITE);
  const gaze = G(); g.add(gaze);
  if (irisCol) gaze.add(c(1.012, 0.62, mat(irisCol, 0.2)));
  gaze.add(c(1.022, irisCol ? 0.4 : 0.6, DARK));
  const hi = c(1.034, 0.17, new THREE.MeshBasicMaterial({ color: '#fff' })); hi.rotation.set(-0.27, 0.24, 0); gaze.add(hi);
  const lid = add(g, new THREE.SphereGeometry(r * 1.07, 28, 12, 0, 6.2832, 0, Math.PI / 2), lidMat);
  return { g, gaze, lid };
}
function mouth(parent, pos, w, tilt = 0) {
  const g = G(); g.position.set(...pos); g.rotation.x = tilt; parent.add(g);
  const line = add(g, new THREE.TorusGeometry(w * 0.8, w * 0.1, 8, 24, Math.PI * 0.7), DARK, [0, 0, 0], 1, [0, 0, 0]);
  line.geometry.rotateZ(Math.PI + Math.PI * 0.15); line.geometry.translate(0, w * 0.62, 0);
  const o = G(); g.add(o);
  add(o, sph(w), mat('#4a1230', 0.6), [0, 0, 0], [1, 1, 0.22]);
  add(o, sph(w * 0.6), mat('#ff7a85', 0.5), [0, -w * 0.45, w * 0.09], [1, 0.6, 0.25]);
  add(o, new RoundedBoxGeometry(w * 1.1, w * 0.3, w * 0.2, 3, w * 0.08), WHITE, [0, w * 0.66, w * 0.1]);
  return { g, line, o };
}
function setFace(f, { open = 0, smile = 1, lid = 0, gx = 0, gy = 0, brow = 0, wide = 1 }) {
  const isOpen = open > 0.07;
  f.mouth.o.visible = isOpen; f.mouth.line.visible = !isOpen;
  f.mouth.o.scale.set(wide * (0.75 + open * 0.3), Math.max(0.08, open), 1);
  f.mouth.line.scale.y = smile;
  for (const [i, e] of f.eyes.entries()) {
    e.lid.rotation.x = -0.75 + lid * 2.3; e.gaze.rotation.set(-gy, gx, 0);
    if (f.brows) { f.brows[i].rotation.z = Math.PI / 2 + (i ? 1 : -1) * brow * 0.45; f.brows[i].position.y = f.browY - brow * 0.10 * f.browS; }
  }
}

function limb(parent, pos, r, l, m, endMat, endR, foot) {
  const a = G(); a.position.set(...pos); parent.add(a);
  add(a, cap(r, l), m, [0, -l / 2, 0]);
  const b = G(); b.position.y = -l - r * 0.4; a.add(b);
  add(b, cap(r * 0.92, l * 0.8), m, [0, -l * 0.42, 0]);
  const end = G(); end.position.y = -l * 0.95; b.add(end);
  if (foot) add(end, new RoundedBoxGeometry(endR * 1.9, endR * 1.3, endR * 3, 4, endR * 0.5), endMat, [0, -endR * 0.2, endR * 0.6]);
  else { add(end, sph(endR), endMat, [0, -endR * 0.3, 0], [0.9, 1.05, 1]); add(end, cap(endR * 0.34, endR * 0.6), endMat, [0, -endR * 0.1, endR * 0.95], 1, [1.1, 0, 0]); }
  return { a, b, end, L1: l + r * 0.4, L2: l * 0.95 + (foot ? 0 : endR * 0.3), s: Math.sign(pos[0]) || 1 };
}

// PIM — tiny, unbothered. Mustard poncho, oversized lilac bucket hat.
export function makePim() {
  const root = G(), hips = G(); root.add(hips);
  const skin = mat('#b8704a', 0.5, {}, 'skin'), poncho = mat('#d99a1f', 0.7, {}, 'cloth'), hatM = mat('#8d74c4', 0.95, {}, 'knit', 2), boot = mat('#2a7d73', 0.3), trim = mat('#efe0b4', 0.9, {}, 'cloth', 2);
  hips.position.y = 0.62;
  const pts = [[0.02, 1.0], [0.24, 0.96], [0.33, 0.8], [0.45, 0.45], [0.6, 0.05], [0.63, -0.06], [0.55, -0.09], [0.02, 0]].map(p => new THREE.Vector2(...p));
  add(hips, new THREE.LatheGeometry(pts.reverse(), 36), poncho);
  add(hips, new THREE.TorusGeometry(0.6, 0.045, 10, 40), trim, [0, -0.03, 0], 1, [Math.PI / 2, 0, 0]);
  for (let i = 0; i < 3; i++) add(hips, sph(0.05, 12, 8), trim, [0, 0.68 - i * 0.22, 0.41 + i * 0.075]);
  const head = G(); head.position.y = 1.0; hips.add(head);
  add(head, sph(0.52), skin, [0, 0.42, 0], [1.04, 0.95, 0.96]);
  for (const s of [-1, 1]) { add(head, sph(0.1), mat('#e98a78', 0.8), [s * 0.34, 0.27, 0.36], [1, 0.65, 0.3], [0, s * 0.7, 0]); add(head, sph(0.11), skin, [s * 0.53, 0.38, 0]); }
  add(head, sph(0.075), mat('#b86f4b', 0.6), [0, 0.35, 0.51]);
  const eyes = [-1, 1].map(s => eye(head, [s * 0.19, 0.47, 0.42], 0.115, skin, 0.5));
  const m = mouth(head, [0, 0.19, 0.465], 0.1, 0.35);
  const hat = G(); hat.position.set(0, 0.62, -0.02); hat.rotation.x = -0.1; head.add(hat);
  const hp = [[0.8, -0.13], [0.82, -0.08], [0.55, 0.08], [0.5, 0.2], [0.46, 0.48], [0.36, 0.56], [0.01, 0.58]].map(p => new THREE.Vector2(...p));
  hatM.side = THREE.DoubleSide;
  add(hat, new THREE.LatheGeometry(hp, 40), hatM); add(hat, new THREE.TorusGeometry(0.53, 0.045, 10, 40), trim, [0, 0.13, 0], 1, [Math.PI / 2, 0, 0]);
  add(hat, sph(0.1), mat('#7bc26a'), [0.3, 0.2, 0.45], [0.5, 1.5, 0.4], [0, 0.6, -0.4]); // leek leaf
  const arms = [-1, 1].map(s => limb(hips, [s * 0.32, 0.76, 0.05], 0.12, 0.26, poncho, skin, 0.13));
  const legs = [-1, 1].map(s => limb(hips, [s * 0.2, 0.05, 0], 0.13, 0.2, mat('#4a3d5a', .9, {}, 'cloth'), boot, 0.15, true));
  const ladle = G(); arms[1].end.add(ladle);
  const wood = mat('#8a5a34', .7, {}, 'wood'); add(ladle, cap(0.03, 0.9), wood, [0, -0.45, 0.05]); add(ladle, sph(0.12), wood, [0, -0.95, 0.05], [1, 0.6, 1]);
  const face = { eyes, mouth: m }; return { root, hips, head, arms, legs, ladle, face, setFace: o => setFace(face, o), H: 0.62 };
}

// TONK — all plan, no calm. Coral tracksuit, traffic cone for a helmet, map tubes.
export function makeTonk() {
  const root = G(), hips = G(); root.add(hips); hips.position.y = 0.98;
  const skin = mat('#7d4d34', 0.5, {}, 'skin'), suit = mat('#cf4a3b', 0.75, {}, 'cloth', 2), stripe = mat('#dfe8ea', 0.6), pants = mat('#22394f', 0.85, {}, 'cloth', 2), shoe = mat('#ded8c6', 0.6), cone = mat('#ee7413', 0.5, {}, 'rough');
  add(hips, cap(0.44, 0.5), suit, [0, 0.55, 0], [1.2, 1, 0.8]);
  add(hips, new THREE.CylinderGeometry(0.5, 0.42, 0.3, 28), pants, [0, 0.02, 0], [1, 1, 0.8]);
  for (const s of [-1, 1]) add(hips, sph(0.3), suit, [s * 0.52, 0.92, 0], [1.05, 0.9, 1]);
  add(hips, new RoundedBoxGeometry(0.09, 0.72, 0.06, 2, 0.02), stripe, [0, 0.6, 0.35]);
  const pack = G(); pack.position.set(0, 0.65, -0.5); hips.add(pack);
  add(pack, new RoundedBoxGeometry(0.8, 0.9, 0.42, 5, 0.14), mat('#33685d', .9, {}, 'cloth', 2));
  for (let i = 0; i < 4; i++) { add(pack, new THREE.CylinderGeometry(0.08, 0.08, 0.9, 14), mat('#f3e2b4'), [-0.28 + i * 0.19, 0.6, -0.02], 1, [0, 0, 0.18 - i * 0.12]); }
  const head = G(); head.position.y = 1.22; hips.add(head);
  add(head, cap(0.36, 0.26), skin, [0, 0.38, 0], [1, 1, 0.95]);
  add(head, sph(0.1), mat('#7a4a31'), [0, 0.34, 0.37], [0.9, 1.3, 1]);
  for (const s of [-1, 1]) add(head, sph(0.1), skin, [s * 0.37, 0.36, 0]);
  const eyes = [-1, 1].map(s => eye(head, [s * 0.155, 0.5, 0.27], 0.14, skin, 0.6));
  const brows = [-1, 1].map(s => add(head, cap(0.04, 0.15), DARK, [s * 0.17, 0.72, 0.33]));
  const m = mouth(head, [0, 0.12, 0.33], 0.13, 0.15);
  add(head, cap(0.045, 0.24), DARK, [0, 0.245, 0.37], 1, [0, 0, Math.PI / 2]);
  const hat = G(); hat.position.set(0, 0.8, -0.03); hat.rotation.set(-0.12, 0, 0.09); head.add(hat);
  add(hat, new RoundedBoxGeometry(0.95, 0.09, 0.95, 3, 0.04), cone); add(hat, new THREE.CylinderGeometry(0.09, 0.36, 0.95, 32), cone, [0, 0.5, 0]);
  add(hat, new THREE.CylinderGeometry(0.182, 0.262, 0.28, 32), stripe, [0, 0.55, 0], 1.03);
  const arms = [-1, 1].map(s => limb(hips, [s * 0.6, 0.92, 0], 0.15, 0.4, suit, mat('#ffd35a', 0.5), 0.18));
  const legs = [-1, 1].map(s => limb(hips, [s * 0.23, -0.05, 0], 0.17, 0.36, pants, shoe, 0.19, true));
  const face = { eyes, mouth: m, brows, browY: 0.74, browS: 0.6 };
  return { root, hips, head, hat, arms, legs, face, setFace: o => setFace(face, o), H: 1.18 };
}

// GALE — she is the storm.
export function makeGale() {
  const root = G(), R = rng(7);
  const skin = mat('#6f5bb5', 0.6, {}, 'rough', 1), cloud = mat('#3d3170', 1, {}, 'rough', 1), brow = mat('#251c4a', 0.9), bolt = mat('#ffe45c', 0.3, { emissive: '#ffb800', emissiveIntensity: 1.1 });
  const head = G(); root.add(head);
  add(head, sph(10, 56, 36), skin, [0, 0, 0], [1.08, 0.96, 0.9]);
  const puffs = [];
  const puff = (x, y, z, r) => { const g = lump(r * 1.08, puffs.length + 3, .24, .6, 34, 24); g.translate(x, y, z); puffs.push(g); };
  for (let i = 0; i < 46; i++) { const a = -0.35 + (i / 45) * (Math.PI + 0.7), k = 11 + R() * 2.5; puff(Math.cos(a) * k * 1.05, Math.sin(a) * k * 0.95 + 0.5, -2 + R() * 4 - 1, 2.6 + R() * 2.2); }
  for (let i = 0; i < 26; i++) puff((R() - 0.5) * 20, 5 + R() * 9, -7 - R() * 4, 4 + R() * 2.5);
  for (let i = 0; i < 9; i++) puff(-7 + i * 1.75, 8.4 + Math.sin(i * 1.4) * 0.8, 5.2 - Math.abs(i - 4) * 0.35, 2.1); // fringe
  puff(-3, 17, -1, 3.2); puff(-0.5, 20, -1, 2.5); puff(1.9, 21.5, -0.5, 1.8); puff(3.4, 20.6, 0, 1.2); // curl
  const hair = add(head, mergeGeometries(puffs), cloud);
  const bs = new THREE.Shape([[0, 0], [1.3, 0], [0.7, -1.6], [1.5, -1.6], [-0.5, -4.8], [0.1, -2.5], [-0.8, -2.5]].map(p => new THREE.Vector2(...p)));
  const bg = new THREE.ExtrudeGeometry(bs, { depth: 0.5, bevelSize: 0.12, bevelThickness: 0.12, bevelSegments: 2 });
  const rings = [-1, 1].map(s => add(head, bg, bolt, [s * 10.6 - 0.3, -3, 3]));
  const eyes = [-1, 1].map(s => eye(head, [s * 3.7, 1.3, 7.1], 2.7, skin, 0.7, '#ffc93d'));
  const brows = [-1, 1].map(s => add(head, cap(0.65, 3), brow, [s * 3.8, 5.6, 8.1]));
  const cheeks = [-1, 1].map(s => add(head, sph(1.6), mat('#ff8fa0', 0.9, { transparent: true }), [s * 6.4, -2.6, 6.95], [1, 0.6, 0.3], [0, s * 0.8, 0]));
  add(head, sph(0.9), skin, [0, -1.3, 8.9]);
  const m = mouth(head, [0, -4.7, 7.95], 2.5, 0.38);
  const hands = [-1, 1].map(s => {
    const h = G(); root.add(h); add(h, sph(3, 48, 32), skin, [0, 0, 0], [1, 1.1, 0.6]);
    const f = []; for (let i = 0; i < 4; i++) { const k = G(); k.position.set((i - 1.5) * 1.45, 2.4 - Math.abs(i - 1.5) * 0.35, 0); h.add(k); add(k, cap(0.78, 2.2), skin, [0, 1.4, 0]); const j = G(); j.position.y = 2.9; k.add(j); add(j, cap(0.7, 1.1), skin, [0, 0.5, 0]); f.push({ k, j }); }
    const th = G(); th.position.set(-s * 2.5, -0.4, 0.4); th.rotation.z = s * 0.95; h.add(th); add(th, cap(0.85, 1.9), skin, [0, 1.4, 0]);
    const cuff = []; for (let i = 0; i < 9; i++) { const a = i / 9 * 6.283, g = lump(1.6, i + 40, .24, .6, 30, 20); g.translate(Math.cos(a) * 2.2, -3.4, Math.sin(a) * 1.5); cuff.push(g); }
    add(h, mergeGeometries(cuff), cloud); return { h, f, th };
  });
  const face = { eyes, mouth: m, brows, browY: 6.1, browS: 10 };
  const A = [new THREE.Color('#6f5bb5'), new THREE.Color('#ffb59c')], B = [new THREE.Color('#3d3170'), new THREE.Color('#fff0ea')], C = [new THREE.Color('#251c4a'), new THREE.Color('#d9788f')];
  const mood = k => { skin.color.lerpColors(A[0], A[1], k); cloud.color.lerpColors(B[0], B[1], k); brow.color.lerpColors(C[0], C[1], k); cheeks.forEach(c => { c.visible = k > 0.02; c.material.opacity = k * .75; c.castShadow = false; }); };
  return { root, head, hair, hands, rings, face, setFace: o => setFace(face, o), mood, eyeG: eyes };
}

export function makeCrowd(N) {
  const g = G(), R = rng(21), pal = ['#b8463b', '#2f827d', '#c9912c', '#5a58a8', '#578f42', '#b9668f', '#34659b', '#c4702f', '#d8cfba'], sk = ['#f0c29a', '#c98a5e', '#8b5a3c', '#5f3d2b', '#e6a77c'];
  const defs = { body: cap(0.32, 0.5), head: sph(0.36, 20, 14), arm: cap(0.1, 0.5), leg: cap(0.13, 0.45), eye: sph(0.055, 8, 6), cone: new THREE.ConeGeometry(0.3, 0.7, 20), tub: new THREE.CylinderGeometry(0.36, 0.3, 0.4, 20), pom: sph(0.3, 14, 10), brim: new THREE.CylinderGeometry(0.55, 0.55, 0.06, 24), mouth: sph(0.1, 10, 8), hand: sph(0.125, 12, 8), shoe: new RoundedBoxGeometry(0.24, 0.17, 0.42, 3, 0.07), nose: sph(0.06, 8, 6) };
  defs.hand.translate(0, -0.64, 0); defs.shoe.translate(0, -0.62, 0.07);
  defs.arm.translate(0, -0.28, 0); defs.leg.translate(0, -0.3, 0);
  const cnt = { arm: 2, leg: 2, eye: 2, hand: 2, shoe: 2 }, im = {}, c = new THREE.Color();
  for (const k in defs) { const n = N * (cnt[k] || 1), q = im[k] = new THREE.InstancedMesh(defs[k], mat(k === 'eye' || k === 'mouth' ? '#1c1626' : '#ffffff', 0.7, {}, { body: 'cloth', arm: 'cloth', leg: 'cloth', cone: 'cloth', tub: 'cloth', pom: 'knit', brim: 'cloth', head: 'skin', hand: 'skin' }[k] || null), n); q.castShadow = q.receiveShadow = true; q.frustumCulled = false; g.add(q); }
  const info = [];
  for (let i = 0; i < N; i++) {
    const p = () => pal[(R() * pal.length) | 0], shirt = p(), pant = p(), skin = sk[(R() * 5) | 0], h = p();
    im.body.setColorAt(i, c.set(shirt)); im.head.setColorAt(i, c.set(skin)); im.nose.setColorAt(i, c.set(skin).multiplyScalar(.9)); for (const j of [0, 1]) { im.hand.setColorAt(i * 2 + j, c.set(skin)); im.shoe.setColorAt(i * 2 + j, c.set(j < 2 && i % 3 ? '#3b3340' : '#e6dfd0')); }
    for (const j of [0, 1]) { im.arm.setColorAt(i * 2 + j, c.set(shirt)); im.leg.setColorAt(i * 2 + j, c.set(pant)); }
    for (const k of ['cone', 'tub', 'pom', 'brim']) im[k].setColorAt(i, c.set(h));
    info.push({ hat: ['cone', 'tub', 'pom', 'brim'][(R() * 4) | 0], s: 0.85 + R() * 0.45, ph: R() * 6.28, sp: 0.85 + R() * 0.3, a: R(), b: R() });
  }
  const M = new THREE.Matrix4(), P = new THREE.Matrix4(), T = new THREE.Matrix4(), e = new THREE.Euler(), q = new THREE.Quaternion(), v = new THREE.Vector3(), one = new THREE.Vector3(1, 1, 1), zero = new THREE.Matrix4().makeScale(0, 0, 0);
  const tr = (x, y, z, rx = 0, ry = 0, rz = 0, s = one) => T.compose(v.set(x, y, z), q.setFromEuler(e.set(rx, ry, rz)), s);
  // fn(i, info) -> null | {x,z,ry,run,up,y,t,yell}
  const set = (fn) => {
    for (let i = 0; i < N; i++) {
      const o = fn(i, info[i]), put = (k, n, m) => im[k].setMatrixAt(n, m), f = info[i];
      const has = !!o, run = o?.run || 0, w = has ? Math.sin((o.t || 0) * 15 * f.sp + f.ph) : 0, up = o?.up || 0;
      if (has) M.compose(v.set(o.x, (o.y || 0) + 0.7 * f.s + Math.abs(w) * 0.16 * run, o.z), q.setFromEuler(e.set(run * 0.18, o.ry || 0, 0, 'YXZ')), new THREE.Vector3(f.s, f.s, f.s));
      const loc = (k, n, m) => put(k, n, has ? P.multiplyMatrices(M, m) : zero);
      loc('body', i, tr(0, 0.35, 0)); loc('head', i, tr(0, 1.05, 0));
      for (const j of [0, 1]) { const s = j ? 1 : -1; const A = tr(s * 0.36, 0.66, 0, up ? 0 : s * w * run * 1.1, 0, s * (up ? 2.6 + 0.25 * Math.sin((o?.t || 0) * 9 + f.ph) : 0.25)); loc('arm', i * 2 + j, A); loc('hand', i * 2 + j, A); const G = tr(s * 0.17, 0, 0, -s * w * run * 0.95); loc('leg', i * 2 + j, G); loc('shoe', i * 2 + j, G); loc('eye', i * 2 + j, tr(s * 0.13, 1.1, 0.33)); }
      loc('nose', i, tr(0, 1.02, 0.36)); loc('mouth', i, tr(0, 0.92, 0.31, 0, 0, 0, new THREE.Vector3(1, o?.yell ? 1.2 : 0.25, 0.5)));
      for (const k of ['cone', 'tub', 'pom', 'brim']) put(k, i, zero);
      if (has) { const y = { cone: 1.62, tub: 1.48, pom: 1.45, brim: 1.33 }[f.hat]; loc(f.hat, i, tr(0, y, 0)); if (f.hat === 'brim') loc('tub', i, tr(0, 1.5, 0)); }
    }
    for (const k in im) im[k].instanceMatrix.needsUpdate = true;
  };
  return { g, set, N };
}

export function makeWorld() {
  const g = G(), R = rng(5);
  const lathe = (pts, m) => add(g, new THREE.LatheGeometry(pts.map(p => new THREE.Vector2(...p)), 90), m);
  lathe([[37, -1.6], [35, -0.7], [31, -0.22], [29, -0.12]].reverse().map(p => p).reverse(), mat('#d9bd85', 1, { side: 2 }, 'rough', 12));
  lathe([[30, -0.3], [29.3, 0], [0.01, 0]], mat('#5f8f3d', 1, { side: 2 }, 'rough', 1)).visible = false;
  add(g, new THREE.CircleGeometry(29.35, 90), mat('#587f36', 1, {}, 'leaf', 3), [0, 0.003, 0], 1, [-Math.PI / 2, 0, 0]).castShadow = false;
  add(g, new THREE.CircleGeometry(5.2, 48), mat('#9c7547', 1, {}, 'rough', 3), [0, 0.02, 0], [1, 0.8, 1], [-Math.PI / 2, 0, 0]).castShadow = false;
  const sea = add(g, new THREE.CircleGeometry(400, 64), mat('#1f6f92', 0.18, {}, 'rough', 45), [0, -0.9, 0], 1, [-Math.PI / 2, 0, 0]); sea.castShadow = false;
  const foam = add(g, new THREE.RingGeometry(35.4, 36.6, 90), new THREE.MeshBasicMaterial({ color: '#fff', transparent: true, opacity: 0.6 }), [0, -0.8, 0], 1, [-Math.PI / 2, 0, 0]); foam.castShadow = false;
  const trees = [], trunk = mat('#6f4a2e', .95, {}, 'wood', 2), leaf = ['#3d7434', '#54873a', '#336b42'].map(c => mat(c, 1, {}, 'leaf', 1)), lf = [[0, 2.6, 0, 1.3], [0.8, 2.1, 0.3, 0.9], [-0.8, 2.2, 0.1, 0.95], [0.1, 3.5, -0.1, 0.9], [0, 2.2, -0.8, 0.9]].map(([x, y, z, r]) => { const s = lump(r, 60 + x * 9 + y, .3, .42, 44, 30); s.translate(x, y, z); return s; }), leafG = mergeGeometries(lf);
  for (let i = 0; i < 34; i++) { const a = R() * 6.283, d = 11 + R() * 16; if (Math.abs(Math.sin(a - Math.PI / 2)) < 0.2) continue; const t = G(); t.position.set(Math.cos(a) * d, 0, Math.sin(a) * d); t.scale.setScalar(0.8 + R() * 0.8); t.rotation.y = R() * 6; g.add(t); trees.push(t); add(t, new THREE.CylinderGeometry(0.2, 0.32, 1.8, 12), trunk, [0, 0.9, 0]); add(t, leafG, leaf[i % 3]); }
  const wall = mat('#e8dac2', 1, {}, 'rough', 2), roofs = ['#a94a36', '#3b6f84', '#a9752b'].map(c => mat(c, .9, {}, 'wood', 3));
  [[-13, -8, 0.6], [12, -11, -0.5], [-16, 9, 2], [15, 8, -2], [4, -19, 0.1], [-6, 20, 3]].forEach(([x, z, r], i) => { const h = G(); h.position.set(x, 0, z); h.rotation.y = r; g.add(h); trees.push(h); add(h, new RoundedBoxGeometry(4, 3, 3.4, 3, 0.2), wall, [0, 1.5, 0]); add(h, new THREE.ConeGeometry(3.5, 2.2, 4), roofs[i % 3], [0, 4, 0], 1, [0, Math.PI / 4, 0]); add(h, new RoundedBoxGeometry(0.9, 1.7, 0.2, 3, 0.08), trunk, [0, 0.85, 1.7]); for (const s of [-1, 1]) add(h, new RoundedBoxGeometry(0.7, 0.7, 0.15, 2, 0.06), mat('#7fd0e0', 0.2), [s * 1.25, 1.7, 1.7]); });
  const NB = 26000, blade = new THREE.ConeGeometry(0.03, 0.34, 3, 3); blade.translate(0, 0.17, 0); { const p = blade.attributes.position; for (let i = 0; i < p.count; i++) p.setZ(i, p.getZ(i) + p.getY(i) ** 2 * 1.1); blade.computeVertexNormals(); }
  const im = new THREE.InstancedMesh(blade, mat('#ffffff', .9, { side: 2 }), NB), m = new THREE.Matrix4(), gq = new THREE.Quaternion(), ge = new THREE.Euler(), gc = new THREE.Color(), GA = new THREE.Color('#4c7a2c'), GB = new THREE.Color('#8aa845');
  for (let i = 0; i < NB; i++) { const a = R() * 6.283, d = 4.9 + 24 * Math.pow(R(), .85), k = .7 + R() * .9; m.compose(new THREE.Vector3(Math.cos(a) * d, 0, Math.sin(a) * d * (d < 6 ? .84 : 1)), gq.setFromEuler(ge.set((R() - .5) * .5, R() * 6.283, (R() - .5) * .5)), new THREE.Vector3(k, k, k)); im.setMatrixAt(i, m); im.setColorAt(i, gc.lerpColors(GA, GB, R())); }
  im.receiveShadow = true; g.add(im);
  // camp
  const camp = G(); g.add(camp);
  const log = add(camp, cap(0.32, 1.7), trunk, [-1.45, 0.3, -0.1], 1, [0, 0, Math.PI / 2]);
  for (let i = 0; i < 9; i++) { const a = i / 9 * 6.283; add(camp, lump(0.21, i + 5, .3, .9, 24, 16), mat('#77737a', 1, {}, 'rough'), [0.35 + Math.cos(a) * 0.72, 0.1, 0.2 + Math.sin(a) * 0.72], [1, 0.8, 1]); }
  const fire = new THREE.Mesh(new THREE.PlaneGeometry(1.5, 1.35), new THREE.ShaderMaterial({ transparent: true, depthWrite: false, blending: THREE.AdditiveBlending, uniforms: { t: { value: 0 } },
    vertexShader: 'varying vec2 u;void main(){u=uv;gl_Position=projectionMatrix*modelViewMatrix*vec4(position,1.);}',
    fragmentShader: `varying vec2 u;uniform float t;float h(vec2 p){return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5);}float n(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);return mix(mix(h(i),h(i+vec2(1,0)),f.x),mix(h(i+vec2(0,1)),h(i+1.),f.x),f.y);}
    void main(){vec2 p=vec2(u.x*2.-1.,u.y);float f=n(vec2(p.x*3.,p.y*3.-t*4.))*.6+n(vec2(p.x*7.,p.y*6.-t*7.))*.4;p.x+=(f-.5)*.55*p.y;float w=.62*(1.-p.y*.95)*smoothstep(-.05,.12,p.y);float d=1.-abs(p.x)/max(w,.001);float a=clamp(d*1.7-(1.-f)*(.35+p.y*1.5),0.,1.);gl_FragColor=vec4(mix(vec3(2.2,.35,.03),vec3(3.2,1.9,.55),smoothstep(.25,.9,a))*a,a);}` })); fire.position.set(.35, .66, .2); camp.add(fire);
  const flick = new THREE.PointLight('#ff8a30', 6, 7, 1.6); flick.position.set(.35, .5, .75); camp.add(flick);
  for (let i = 0; i < 5; i++) add(camp, cap(.07, .75), mat('#3a261a', 1, {}, 'wood'), [.35, .12 + (i % 2) * .06, .2], 1, [Math.PI / 2, 0, i * 1.25 + .3], 0);
  const iron = mat('#2c2e36', 0.5, { metalness: 0.6, side: 2 }, 'rough'), pot = G(); pot.position.set(0.35, 0.62, 0.2); camp.add(pot);
  add(pot, new THREE.LatheGeometry([[0.01, 0], [0.4, 0.03], [0.56, 0.25], [0.56, 0.55], [0.5, 0.68], [0.58, 0.72]].map(p => new THREE.Vector2(...p)), 36), iron);
  add(pot, new THREE.TorusGeometry(0.56, 0.05, 10, 36), iron, [0, 0.71, 0], 1, [Math.PI / 2, 0, 0]);
  add(pot, new THREE.CircleGeometry(0.52, 36), mat('#b9b85e', 0.12, {}, 'rough', .5), [0, 0.6, 0], 1, [-Math.PI / 2, 0, 0]);
  const bits = G(); bits.position.y = 0.61; pot.add(bits);
  for (let i = 0; i < 15; i++) { const a = i * 2.4, d = 0.1 + (i / 15) * 0.36; add(bits, new THREE.TorusGeometry(0.055, 0.02, 6, 14), mat(i % 3 ? '#6fb44f' : '#f7f7dc'), [Math.cos(a) * d, 0, Math.sin(a) * d], 1, [Math.PI / 2, 0, 0]); }
  for (const s of [0, 2.09, 4.19]) add(camp, new THREE.CylinderGeometry(0.035, 0.045, 0.75, 8), iron, [0.35 + Math.cos(s) * 0.52, 0.33, 0.2 + Math.sin(s) * 0.52]);
  const sc = document.createElement('canvas'); sc.width = sc.height = 128; { const x = sc.getContext('2d'); for (let i = 0; i < 26; i++) { const a = R() * 6.283, d = R() * 30, q = 14 + R() * 18, gx = 64 + Math.cos(a) * d, gy = 64 + Math.sin(a) * d, gr = x.createRadialGradient(gx, gy, 0, gx, gy, q); gr.addColorStop(0, 'rgba(255,255,255,.13)'); gr.addColorStop(1, 'rgba(255,255,255,0)'); x.fillStyle = gr; x.fillRect(0, 0, 128, 128); } }
  const st = new THREE.CanvasTexture(sc), steam = [...Array(12)].map((_, i) => { const q = new THREE.Sprite(new THREE.SpriteMaterial({ map: st, transparent: true, depthWrite: false, rotation: i * 1.7 })); g.add(q); return q; });
  return { g, camp, pot, bits, fire, flick, steam, foam, log, sea, trees };
}

export function makeBowl() {
  const b = G(); add(b, new THREE.LatheGeometry([[0.01, 0], [0.13, 0], [0.24, 0.12], [0.28, 0.24]].map(p => new THREE.Vector2(...p)), 28), mat('#b5503f', 0.3, { side: 2 }, 'rough'));
  add(b, new THREE.CircleGeometry(0.26, 28), mat('#b9b85e', 0.12, {}, 'rough', .5), [0, 0.2, 0], 1, [-Math.PI / 2, 0, 0]);
  for (let i = 0; i < 4; i++) add(b, new THREE.TorusGeometry(0.045, 0.017, 6, 12), mat('#6fb44f'), [Math.cos(i * 1.6) * 0.12, 0.21, Math.sin(i * 1.6) * 0.12], 1, [Math.PI / 2, 0, 0]);
  return b;
}
export function makeMap() {
  const c = document.createElement('canvas'); c.width = 512; c.height = 360; const x = c.getContext('2d');
  x.fillStyle = '#f6e6ba'; x.fillRect(0, 0, 512, 360); x.fillStyle = '#9cc7c9'; x.fillRect(18, 18, 476, 324); x.fillStyle = '#9ccb74'; x.beginPath(); x.ellipse(256, 180, 180, 130, 0, 0, 7); x.fill();
  x.strokeStyle = '#d8402f'; x.lineWidth = 9; x.lineCap = 'round'; const R = rng(3); x.beginPath(); x.moveTo(120, 180); for (let i = 0; i < 16; i++) x.quadraticCurveTo(90 + R() * 330, 60 + R() * 240, 90 + R() * 330, 60 + R() * 240); x.stroke();
  x.lineWidth = 14; x.beginPath(); x.moveTo(330, 90); x.lineTo(380, 140); x.moveTo(380, 90); x.lineTo(330, 140); x.stroke();
  const t = new THREE.CanvasTexture(c); t.colorSpace = THREE.SRGBColorSpace; const g = G(); add(g, new THREE.PlaneGeometry(1.5, 1.05, 12, 1), new THREE.MeshStandardMaterial({ map: t, side: 2, roughness: 0.9 })); return g;
}
export function makeStormRing(N = 190) {
  const im = new THREE.InstancedMesh(lump(1.08, 9, .26, .55, 44, 30), mat('#ffffff', 1, {}, 'rough', 1.5), N), R = rng(11), d = [...Array(N)].map((_, i) => ({ a: R() * 6.283, h: R(), r: R(), s: 3.2 + R() * 4, k: R() }));
  im.frustumCulled = false; const m = new THREE.Matrix4(), c = new THREE.Color(), A = ['#40327a', '#5a489e', '#2c2358'].map(x => new THREE.Color(x)), W = new THREE.Color('#fff1ec');
  const set = (t, rad, k = 0, height = 26) => { d.forEach((p, i) => { const a = p.a + t * (0.12 + p.k * 0.08), q = rad + p.r * 9 + p.h * 5, s = p.s * (1 + 0.1 * Math.sin(t * 2 + p.k * 9)); m.makeRotationY(p.k * 6.28 + p.a).scale(new THREE.Vector3(s * 1.25, s, s * 1.25)).setPosition(Math.cos(a) * q, -1 + p.h * p.h * height, Math.sin(a) * q); im.setMatrixAt(i, m); im.setColorAt(i, c.copy(A[i % 3]).lerp(W, k)); }); im.instanceMatrix.needsUpdate = true; im.instanceColor.needsUpdate = true; };
  set(0, 40); return { im, set };
}
