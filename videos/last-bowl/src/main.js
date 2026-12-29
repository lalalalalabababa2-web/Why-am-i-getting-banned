import * as THREE from 'three';
import { RoomEnvironment } from 'three/examples/jsm/environments/RoomEnvironment.js';
import * as M from './models.js';
import CAPS from './captions.json';

export const DUR = 44, FPS = 24, W = 1080, H = 1920;
const { sin, cos, PI, abs, min, max, floor, pow } = Math;
const cl = (x, a = 0, b = 1) => min(b, max(a, x)), U = (t, a, b) => cl((t - a) / (b - a)), L = (a, b, k) => a + (b - a) * k;
const eio = x => x < .5 ? 4 * x * x * x : 1 - pow(-2 * x + 2, 3) / 2, eo = x => 1 - pow(1 - x, 3), back = x => 1 + 2.7 * pow(x - 1, 3) + 1.7 * pow(x - 1, 2);
const V = (a, b, k) => a.map((x, i) => L(x, b[i], k));

const capture = new URLSearchParams(location.search).has('capture');
const glc = document.getElementById('gl'), ov = document.getElementById('ov'), ctx = ov.getContext('2d');
const renderer = new THREE.WebGLRenderer({ canvas: glc, antialias: true, preserveDrawingBuffer: capture });
const px = capture ? 1 : 0.6; renderer.setSize(W * px, H * px, false); ov.width = W; ov.height = H;
renderer.shadowMap.enabled = true; renderer.shadowMap.type = THREE.PCFSoftShadowMap; renderer.toneMapping = THREE.ACESFilmicToneMapping;
const scene = new THREE.Scene(), cam = new THREE.PerspectiveCamera(40, W / H, 0.1, 600);
scene.environment = new THREE.PMREMGenerator(renderer).fromScene(new RoomEnvironment(), 0.04).texture; scene.environmentIntensity = 0.32;
scene.fog = new THREE.Fog('#8a7ac0', 60, 260);
const sun = new THREE.DirectionalLight('#fff', 3); sun.castShadow = true; sun.shadow.mapSize.set(2048, 2048); sun.shadow.bias = -0.0004; sun.shadow.normalBias = 0.04; scene.add(sun, sun.target);
const hemi = new THREE.HemisphereLight('#fff', '#fff', 1); scene.add(hemi);
const flash = new THREE.PointLight('#cfd4ff', 0, 0, 0); flash.position.set(-20, 40, 10); scene.add(flash);
const skyU = { a: { value: new THREE.Color() }, b: { value: new THREE.Color() } };
scene.add(new THREE.Mesh(new THREE.SphereGeometry(450, 32, 16), new THREE.ShaderMaterial({ side: 1, depthWrite: false, uniforms: skyU, vertexShader: 'varying vec3 p;void main(){p=normalize(position);gl_Position=projectionMatrix*modelViewMatrix*vec4(position,1.);}', fragmentShader: 'varying vec3 p;uniform vec3 a,b;void main(){gl_FragColor=vec4(mix(a,b,smoothstep(-.05,.65,p.y)),1.);\n#include <colorspace_fragment>\n}' })));

const world = M.makeWorld(), pim = M.makePim(), tonk = M.makeTonk(), gale = M.makeGale(), crowd = M.makeCrowd(70), bowl = M.makeBowl(), map = M.makeMap(), ring = M.makeStormRing();
scene.add(world.g, pim.root, tonk.root, gale.root, crowd.g, bowl, map, ring.im);
const hearts = [...Array(8)].map(() => { const s = new THREE.Shape(); s.moveTo(0, -.6); s.bezierCurveTo(-1.2, .3, -.6, 1, 0, .45); s.bezierCurveTo(.6, 1, 1.2, .3, 0, -.6); const m = new THREE.Mesh(new THREE.ExtrudeGeometry(s, { depth: .2, bevelSize: .06, bevelThickness: .06 }), M.mat('#ff5d7a', .3)); scene.add(m); return m; });

const C = s => new THREE.Color(s), lights = [
  { a: C('#a58bd0'), b: C('#2b2358'), fog: C('#7866b0'), sun: C('#e2d2ff'), si: 2.5, sky: C('#b9a8ff'), gr: C('#4c5a4a'), hi: 1.1 },
  { a: C('#ffe0b8'), b: C('#58b4de'), fog: C('#ffdcc4'), sun: C('#fff0d0'), si: 3.5, sky: C('#cfeaff'), gr: C('#a08a5a'), hi: 1.1 }];
function setMood(k) { const [p, q] = lights; skyU.a.value.lerpColors(p.a, q.a, k); skyU.b.value.lerpColors(p.b, q.b, k); scene.fog.color.lerpColors(p.fog, q.fog, k); sun.color.lerpColors(p.sun, q.sun, k); sun.intensity = L(p.si, q.si, k); hemi.color.lerpColors(p.sky, q.sky, k); hemi.groundColor.lerpColors(p.gr, q.gr, k); hemi.intensity = L(p.hi, q.hi, k); }
function sunAt(x, z, ext, dir = [8, 16, 11]) { sun.target.position.set(x, 0, z); sun.position.set(x + dir[0] * 3, dir[1] * 3, z + dir[2] * 3); const c = sun.shadow.camera; c.left = c.bottom = -ext; c.right = c.top = ext; c.near = 1; c.far = 150; c.updateProjectionMatrix(); }

let T = 0;
const talking = who => CAPS.find(c => c.who === who && T >= c.t[0] && T < c.t[0] + min(c.t[1] - c.t[0], .35 + c.text.length * .065));
const lip = (who, amp = .8) => talking(who) ? amp * (.35 + .65 * abs(sin(T * 17) * cos(T * 6.3))) : 0;
const blink = (o = 0) => { const p = (T + o) % 2.7; return p < .16 ? sin(p / .16 * PI) : 0; };
function camera(p, l, fov = 40, shake = 0, roll = 0) {
  cam.position.set(p[0] + shake * sin(T * 71) * .5, p[1] + shake * sin(T * 93 + 1) * .5, p[2]); cam.fov = fov; cam.up.set(sin(roll), cos(roll), 0); cam.lookAt(l[0] + shake * sin(T * 83), l[1] + shake * cos(T * 67), l[2]); cam.updateProjectionMatrix();
}
const arm = (c, i, x, z, e, y = 0) => { c.arms[i].a.rotation.set(x, y, z); c.arms[i].b.rotation.x = e; };
const leg = (c, i, x, k) => { c.legs[i].a.rotation.x = x; c.legs[i].b.rotation.x = k; c.legs[i].end.rotation.x = -x - k; };
function pimSit({ x = -1.0, z = -.05, ry = 0, stir = true, face = {} } = {}) {
  pim.root.visible = true; pim.root.position.set(x, 0, z); pim.root.rotation.y = ry; pim.hips.position.y = .68 + .012 * sin(T * 3);
  leg(pim, 0, -1.35, 1.1); leg(pim, 1, -1.35, 1.1); pim.legs[0].a.position.z = pim.legs[1].a.position.z = .28;
  pim.head.rotation.set(.05, .1, .03 * sin(T * 2)); pim.ladle.visible = stir;
  if (stir) { arm(pim, 1, -1.25 + .12 * sin(T * 4), .55 + .12 * cos(T * 4), -.35); pim.ladle.rotation.set(1.1, 0, .35 + .1 * cos(T * 4)); arm(pim, 0, -.4, -.3, -.7); }
  else { arm(pim, 0, -.35, -.25, -.7); arm(pim, 1, -.35, .25, -.7); }
  pim.setFace({ open: lip('pim', .75), lid: max(.3, blink()), gx: 0, gy: 0, ...face });
}
function pimStand({ x = 0, z = 0, ry = 0, face = {} } = {}) {
  pimSit({ x, z, ry, stir: false, face }); pim.hips.position.y = .72 + .012 * sin(T * 3); leg(pim, 0, 0, 0); leg(pim, 1, 0, 0); pim.legs[0].a.position.z = pim.legs[1].a.position.z = 0;
}
function tonkStand({ x = 1.9, z = .1, ry = -.3, run = 0, panic = 0, face = {} } = {}) {
  tonk.root.visible = true; tonk.root.position.set(x + panic * .03 * sin(T * 60), 0, z); tonk.root.rotation.y = ry; const w = sin(T * 17);
  tonk.hips.position.y = 1.18 + run * abs(w) * .14 + .012 * sin(T * 4); tonk.hips.rotation.x = run * .25; tonk.head.rotation.set(0, 0, panic * .05 * sin(T * 40));
  for (const i of [0, 1]) { const s = i ? 1 : -1; leg(tonk, i, -s * w * run * 1.1, run * max(0, s * w) * 1.3); arm(tonk, i, s * w * run * 1.3, s * .28, -.35 - run); }
  tonk.setFace({ open: lip('tonk', 1), smile: -1, lid: max(-.1, blink(1)), brow: -.8, ...face });
}
function hand(i, p, r, curl = .3, s = 1) { const h = gale.hands[i]; h.h.visible = true; h.h.position.set(...p); h.h.rotation.set(...r); h.h.scale.setScalar(s); h.f.forEach((f, j) => { f.k.rotation.x = curl + .06 * sin(T * 3 + j); f.j.rotation.x = curl * 1.2; }); }
function galeAt({ p = [0, 15, -48], r = [.12, 0, 0], s = 1, k = 0, face = {}, hands = true } = {}) {
  gale.root.visible = true; gale.root.position.set(...p); gale.root.rotation.set(0, 0, 0); gale.root.scale.setScalar(s); gale.head.rotation.set(r[0], r[1], r[2] + .025 * sin(T * 1.7)); gale.head.position.y = .4 * sin(T * 2); gale.hair.scale.setScalar(1 + .012 * sin(T * 5)); gale.rings.forEach((b, i) => b.rotation.z = .2 * sin(T * 3 + i)); gale.mood(k);
  gale.hands.forEach(h => h.h.visible = false); if (hands) { hand(0, [-16, -1 + sin(T * 2.4), 5], [.25, .3, .25]); hand(1, [16, -1 + sin(T * 2.4 + 1), 5], [.25, -.3, -.25]); }
  gale.setFace({ open: lip('gale', 1), smile: -1, brow: 1, lid: max(.1, blink(.5)), gy: -.3, ...face });
}
const mapIn = (w) => { map.visible = true; map.position.set(tonk.root.position.x + sin(tonk.root.rotation.y) * .85, 1.72, tonk.root.position.z + cos(tonk.root.rotation.y) * .85); map.rotation.set(-.25, tonk.root.rotation.y + PI, .05 * sin(T * w)); };
const bowlIn = (y = 1.3, d = .72) => { bowl.visible = true; bowl.scale.setScalar(1.15); const r = pim.root.rotation.y; bowl.position.set(pim.root.position.x + sin(r) * d, y, pim.root.position.z + cos(r) * d); };
const handsUp = (a) => { arm(pim, 0, -1.55 - a, -.05, -.35, .35); arm(pim, 1, -1.55 - a, .05, -.35, -.35); };
const flee = (lt, dir = 1) => (i, f) => i % 2 ? null : { x: ((f.a * 40 + lt * 8 * f.sp * dir) % 40 + 40) % 40 - 20, z: -2.4 - f.b * 6.5, ry: dir * PI / 2, run: 1, t: lt + 9, yell: 1, up: i % 3 === 0 };

// Every shot is a pure function of time: seek anywhere, render any frame on its own.
const SHOTS = [
  [0, 1.9, (t, u) => { galeAt({ p: [0, 15, L(-52, -42, eo(u))], r: [.22, 0, 0], face: { open: .55 + .45 * abs(sin(t * 14)) * (u < .85), lid: -.1 } }); hand(0, [-13.5, 5, 8], [.5, .2, .3], .5); hand(1, [13.5, 5, 8], [.5, -.2, -.3], .5); pimSit(); crowd.set((i, f) => ({ x: (f.a - .5) * 15 + (f.a > .5 ? 2.4 : -2.8), z: -24 + f.b * 24 + t * 9, ry: 0, run: 1, up: i % 2, t: t + 3, yell: 1 })); camera([.1, 1.9, L(9.6, 8.7, u)], [-.1, 5.4, -12], 62, .10 * (1 - u) + .03); fl(t, .1); }],
  [1.9, 4.2, (t, u) => { pimSit({ face: { gx: t > .5 ? .25 : 0 } }); crowd.set(flee(t)); camera([-.3, 1.7, L(8.8, 7.6, u)], [-.35, 1.25, 0], 38, .015); }],
  [4.2, 6, (t, u) => { pimSit({ face: { gx: .35, gy: -.3 } }); pim.head.rotation.x = .16; crowd.set((i, f) => { const o = flee(t)(i, f); return o && o.z < 0 ? { ...o, z: o.z - 3 } : null; }); camera([-.1, 2.0, L(4.6, 4.0, u)], [-.7, 1.62, 0], 36); }],
  [6, 8.2, (t, u) => { pimSit({ face: { gx: .5, gy: .2 } }); const k = eo(U(t, 0, .55)); tonkStand({ x: L(9, 1.75, k), z: -.6, ry: L(-PI / 2, -.75, U(t, .4, .6)), run: k < .97 ? 1 : 0, panic: t > .55, face: { lid: -.1 } }); if (t > .6) { arm(tonk, 0, -2.7 + .3 * sin(t * 22), -.35, -.4); arm(tonk, 1, -2.7 - .3 * sin(t * 22), .35, -.4); } camera([.35, 2.1, L(10.8, 9.9, u)], [.35, 1.95, 0], 38, t > .55 && t < .8 ? .06 : 0); fl(t, .8); }],
  [8.2, 10.4, (t, u) => { ringR = L(46, 21, eio(u)); ringH = 13; pimSit(); crowd.set((i, f) => { const a = f.a * 6.283, d = L(26, 6, u) * (.55 + f.b * .5) + 2; return { x: cos(a) * d, z: sin(a) * d, ry: -a - PI / 2, run: 1, t, up: i % 2 }; }); camera([sin(u * .5) * 30, 92, 52], [0, 0, 2], 46); sunAt(0, 0, 45); fl(t, .5); fl(t, 1.6); }],
  [10.4, 12.2, (t, u) => { pimSit(); camera([L(.9, .5, u), 3.9, 2.7], [.1, 1.15, .15], 38); }],
  [12.2, 14.6, (t, u) => { const k = eio(U(t, .95, 1.25)), a = k * PI; ringR = 17; tonkStand({ x: 0, z: 5, ry: a, panic: 1, face: { lid: -.1, gx: t > 1.8 ? .4 * sin(t * 9) : 0 } }); if (t < 1.8) { const s = t < 1.1 ? 1 : 0; arm(tonk, s, -2.9 + .15 * sin(t * 20), s ? .5 : -.5, 0); arm(tonk, 1 - s, -1.1, 0, -.6); map.visible = false; } else { arm(tonk, 0, -1.2, .1, -.75); arm(tonk, 1, -1.2, -.1, -.75); } pimHide(); world.camp.visible = false; steamOn = false; camera([sin(a) * 6.8, 2.2, 5 + cos(a) * 6.8], [0, 2.55, 5], 42, .02, .06 * sin(t * 2)); sunAt(0, 5, 10, k > .5 ? [8, 16, -11] : [8, 16, 11]); fl(t, 1.85); }],
  [14.6, 17, (t, u) => { galeAt({ p: [0, 14, -40], face: { lid: .05, open: lip('gale', 1.1), gy: -.35 } }); hand(0, [-12, -9, 12], [.9, .4, .2], 1); hand(1, [12, -9, 12], [.9, -.4, -.2], 1); pimHide(); camera([0, L(8, 11, u), L(12, 0, eio(u))], [0, 13.4, -40], 44, .22, .05 * sin(t * 3)); fl(t, .15); fl(t, 1.3); }],
  [17, 19.2, (t, u) => { pimStand({ x: -.8, z: 2, ry: 0, face: { gy: .45, lid: max(.28, blink()) } }); pim.head.rotation.x = -.3; tonkStand({ x: .95, z: 1.3, ry: -.1, panic: 1, face: { lid: -.1, gy: .4, open: .25 } }); tonk.hips.position.y = 1.02; leg(tonk, 0, -.45, .8); leg(tonk, 1, -.45, .8); arm(tonk, 0, -1.9, .35, -1.6); arm(tonk, 1, -1.9, -.35, -1.6); camera([.1, L(5.2, 4.6, u), 9], [.05, 1.75, 1.6], 37); }],
  [19.2, 21.6, (t, u) => { const b = [.35, .75].some(x => abs(t - x) < .09) ? 1 : 0; galeAt({ p: [0, 14, -40], r: [.1, 0, .16 * eo(U(t, .9, 1.3))], face: { brow: -.7, lid: b || -.1, gy: -.3, open: t < 1.2 ? .12 : lip('gale', .5), smile: -1 }, hands: false }); pimHide(); camera([0, 12.4, L(0, -2, u)], [0, 13.8, -40], 42); }],
  [21.6, 23.8, (t, u) => { pimStand({ x: 0, z: 2, face: { gy: .4, lid: .2, smile: 1 } }); pim.head.rotation.x = -.18; const k = back(U(t, .1, .5)); handsUp(.15 * k); bowlIn(L(1.0, 1.62, k)); steamAt = [bowl.position.x, bowl.position.y + .3, bowl.position.z, .5]; camera([.5, 2.5, L(7.2, 6.3, u)], [0, 1.65, 2], 35); }],
  [23.8, 26, (t, u) => { pimStand({ x: 0, z: 2, face: { gy: .6, lid: .15 } }); pim.head.rotation.x = -.35; handsUp(.15); const go = eio(U(t, 1.1, 2.1)), dn = eo(U(t, 0, .8)); bowlIn(1.62); bowl.position.y += go * 9; bowl.position.z -= go * 1; steamAt = [bowl.position.x, bowl.position.y + .3, bowl.position.z, .5]; galeAt({ p: [0, 0, 0], hands: false }); gale.head.visible = false; hand(1, [bowl.position.x + 1.02, L(13, bowl.position.y + 1.75, dn) + (t > 1.1 ? 0 : .06 * sin(t * 40) * (1 - dn)), bowl.position.z - .05], [PI, 0, -.75], .22, .36); if (go > .1) arm(pim, 1, -2.6, .3 + .3 * sin(t * 14), -.2); camera([.6, 2.4, 10.8], [.35, L(2.6, 3.3, go), 2], 42); }],
  [26, 29.2, (t, u) => { const k = eio(U(t, .9, 1.7)), sip = t < .95; galeAt({ p: [0, 14, -40], k, r: [sip ? -.08 : .06, 0, .08 * sin(t * 5) * k], face: { brow: L(-.4, -.9, k), lid: sip ? .62 : t < 1.4 ? -.1 : max(.05, blink()), gy: sip ? -.5 : 0, smile: 1, open: sip ? .16 : lip('gale', .8), wide: sip ? .4 : 1 }, hands: false }); hand(1, [L(7.5, 12, k), L(-6.2, -9, k), 11.5], [.1, -.5, .9], .55, .8); hand(0, [-12, -9, 9], [.4, .4, .5], .6, .8); bowl.visible = true; bowl.scale.setScalar(5); bowl.position.set(L(1.4, 7, k), L(7.6, 4.6, k), -28.6); bowl.rotation.set(sip ? -.35 : 0, 0, 0); mood = k; ringK = k; pimHide(); hearts.forEach((h, i) => { const a = U(t, 1.5 + i * .12, 3.2 + i * .12); h.visible = a > 0; h.scale.setScalar(1.5 * sin(PI * min(1, a + .15))); h.position.set((i % 2 ? 1 : -1) * (6.5 + (i % 3) * 1.2), 11 + a * 15 + i % 4, -29); h.rotation.set(0, sin(t * 4 + i) * .5, 0); }); camera([0, 12.2, L(4, 1, u)], [0, 13.2, -40], 45); }],
  [29.2, 32, (t, u) => { const k = eio(U(t, .1, 1.6)); mood = L(.25, 1, k); ringK = L(.3, 1, k); ringR = L(24, 78, k); ringH = L(16, 7, k); pimSit(); tonkStand(); galeAt({ p: [0, L(4, 11, k), L(-56, -47, k)], k: 1, face: { smile: 1, brow: -.6, gy: -.5 } }); camera([sin(-.25 + u * .3) * 60, 40, 78], [0, 7, -12], 48); sunAt(0, 0, 45); }],
  [32, 34.6, (t, u) => { mood = 1; ringK = 1; ringR = 75; ringH = 9; pimSit({ x: -1.0 }); tonkStand({ x: 1.75, z: -.8, ry: -.5, face: { smile: 1, brow: -.2, lid: max(.25, blink(1)) } }); arm(tonk, 1, -1.3, -.1, -1.2); galeAt({ p: [0, 9.2, -31], k: 1, r: [.1, 0, .06 * sin(t * 1.5)], face: { smile: 1, brow: -.5, lid: .4, gy: -.55 }, hands: false }); hand(0, [-10.5, -6.5, 9], [-.9, 0, .2], .7, .8); hand(1, [10.5, -6.5, 9], [-.9, 0, -.2], .7, .8); camera([.3, 2.3, L(13, 11.5, u)], [.2, 4.2, -5], 52); }],
  [34.6, 36.8, (t, u) => { mood = 1; ringK = 1; ringR = 78; ringH = 7; pimSit({ face: { gx: -.2, gy: .1, lid: .1 } }); crowd.set((i, f) => ({ x: (f.a - .5) * 13, z: L(-32, -5, U(t, 0, 2.1)) - f.b * 13, ry: 0, run: 1, up: i % 3 > 0, t: t + 2, yell: 1 })); camera([-.1, 2.4, L(8.6, 9.4, u)], [-.2, 2.2, -4], 44, .05 * u); }],
  [36.8, 38.8, (t, u) => { mood = L(1, 0, eo(U(t, 0, .2))); ringK = 1 - mood < .5 ? 1 : 0; galeAt({ p: [0, 14, -40], k: mood, face: { brow: 1.1, lid: .25, open: lip('gale', .8) }, hands: false }); hand(1, [11, 0, 12], [.1, -.2, -.15], 0, .8); gale.hands[1].f.forEach((f, j) => { if (j !== 1) { f.k.rotation.x = 1.5; f.j.rotation.x = 1.6; } }); pimHide(); camera([0, 10, L(3, -3, eo(u))], [0, 13.4, -40], 45, .18 * (1 - u)); fl(t, .1); }],
  [38.8, 41.2, (t, u) => { mood = 1; ringK = 1; ringR = 78; ringH = 7; pimSit({ x: -1.0 }); crowd.set((i, f) => i < 34 ? { x: 2.0 + i * .42 + (i > 11 ? sin((i - 11) * .35) * 2 : 0), z: -1.6 - i * 1.02, ry: -.35, t, run: 0 } : null); tonkStand({ x: .45, z: -2.1, ry: .05, face: { smile: 1, brow: .1, gx: .2 } }); arm(tonk, 0, -1.15, .1, -.8); arm(tonk, 1, -1.15, -.1, -.8); mapIn(3); map.position.y = 1.55; steamOn = false; galeAt({ p: [-5, 14, -50], k: 1, face: { smile: 1, brow: -.4, gy: -.3 }, hands: false }); camera([L(-.6, .1, u), 3.5, 11.5], [.55, 2.9, -2], 44); }],
  [41.2, 44, (t, u) => { mood = 1; ringK = 1; ringR = 75; ringH = 8; const up = t > 1.35, h = back(U(t, 1.35, 1.7)); pimSit({ stir: false, x: -.35, z: .9, face: { lid: up && t < 1.9 ? .1 : max(.3, blink()), smile: 1 } }); world.camp.visible = true; arm(pim, 1, -1.9, .35, -.5); pim.ladle.visible = true; pim.ladle.rotation.set(PI, 0, 0); crowd.set((i, f) => i < 30 ? { x: (i % 10 - 4.5) * 1.15 + (f.a - .5) * .4, z: -3 - floor(i / 10) * 1.5, ry: 0, up, t, y: up ? .25 * abs(sin(t * 8 + f.ph)) : 0, yell: up } : null); tonkStand({ x: 1.65, z: -.9, ry: -.2, face: { open: up ? .6 : 0, smile: 1 } }); if (up) arm(tonk, 1, -3, .25, 0); galeAt({ p: [0, 13, -36], k: 1, face: { smile: 1, brow: -.8, open: up ? .6 : 0, gy: -.45, lid: -.05 }, hands: false }); hand(1, [13.5, L(-16, 4.5, h), 3], [0, -.1, -.1 + .1 * sin(t * 7)], .05, .85); camera([.15, 2.1, L(10.2, 11.2, eio(u))], [.1, 4.3, -5], 52); }],
];
let mood, ringR, ringH, ringK, steamAt, steamOn, bolt;
const fl = (t, at) => { if (t >= at && t < at + .22) bolt = max(bolt, 1 - (t - at) / .22); };
const pimHide = () => { pim.root.visible = false; };

function drawCaps() {
  ctx.clearRect(0, 0, W, H);
  if (capture) { ctx.drawImage(glc, 0, 0, W, H); ctx.save(); ctx.globalCompositeOperation = 'screen'; ctx.globalAlpha = .2; ctx.filter = 'blur(26px) brightness(.9) contrast(1.35)'; ctx.drawImage(glc, 0, 0, W, H); ctx.restore(); }
  const g = ctx.createRadialGradient(W / 2, H / 2, H * .3, W / 2, H / 2, H * .62); g.addColorStop(0, 'rgba(20,8,40,0)'); g.addColorStop(1, 'rgba(20,8,40,.42)'); ctx.fillStyle = g; ctx.fillRect(0, 0, W, H);
  if (bolt > 0) { ctx.fillStyle = `rgba(235,232,255,${bolt * .38})`; ctx.fillRect(0, 0, W, H); }
  for (const c of CAPS) {
    if (T < c.t[0] || T >= c.t[1]) continue; const a = T - c.t[0], shout = c.style === 'shout', lines = c.text.split('\n'); let size = shout ? 118 : c.style === 'narr' ? 88 : 96;
    const font = () => ctx.font = shout ? `${size}px "Bowlby One"` : `800 ${size}px "Baloo 2"`; font(); while (max(...lines.map(l => ctx.measureText(l).width)) > 900) { size -= 2; font(); }
    ctx.save(); ctx.translate(W / 2, H * c.y); const s = L(.55, 1, back(cl(a / .16))); ctx.scale(s, s); if (shout) { ctx.rotate(-.035); ctx.translate(sin(T * 70) * 4 * max(0, 1 - a * 1.6), 0); }
    ctx.globalAlpha = cl((c.t[1] - T) / .1); ctx.textAlign = 'center'; ctx.textBaseline = 'middle'; ctx.lineJoin = 'round';
    lines.forEach((l, i) => { const y = (i - (lines.length - 1) / 2) * size * 1.08; ctx.strokeStyle = '#241640'; ctx.lineWidth = size * .24; ctx.strokeText(l, 0, y + size * .07); ctx.strokeText(l, 0, y); ctx.fillStyle = { gale: mood > .5 ? '#ffd9cf' : '#d9ccff', tonk: '#ffb08a', pim: '#ffe28a', crowd: '#bdf3d0', narr: '#ffffff' }[c.who]; ctx.fillText(l, 0, y); }); ctx.restore();
  }
}
export function frame(t) {
  T = cl(t, 0, DUR - .001); mood = 0; ringR = 44; ringH = 26; ringK = 0; steamAt = [.35, 1.45, .2, 1]; steamOn = true; bolt = 0;
  tonk.root.visible = gale.root.visible = bowl.visible = map.visible = false; gale.head.visible = true; world.camp.visible = true; bowl.rotation.set(0, 0, 0); hearts.forEach(h => h.visible = false); crowd.set(() => null); sunAt(0, 0, 14);
  const s = SHOTS.find(s => T >= s[0] && T < s[1]); s[2](T - s[0], (T - s[0]) / (s[1] - s[0]));
  setMood(mood); ring.set(T, ringR, ringK, ringH); flash.intensity = bolt * 3;
  world.fl.forEach((f, i) => { f.scale.set(1 + .12 * sin(T * 19 + i), 1 + .22 * sin(T * 23 + i * 2), 1); }); world.bits.rotation.y = -T * 1.4; world.foam.scale.setScalar(1 + .012 * sin(T * 1.5));
  world.steam.forEach((m, i) => { const a = (T * .45 + i / 9) % 1; m.visible = steamOn; m.position.set(steamAt[0] + sin(a * 5 + i) * .18 * steamAt[3], steamAt[1] + a * 1.7 * steamAt[3], steamAt[2] + cos(i * 3) * .1); m.scale.setScalar((.4 + a * 1.4) * steamAt[3]); m.material.opacity = .34 * sin(a * PI); });
  renderer.render(scene, cam); drawCaps();
}
window.shotAt = t => { frame(t); return ov.toDataURL('image/jpeg', .94); };
const fonts = Promise.all([document.fonts.load('60px "Bowlby One"'), document.fonts.load('800 60px "Baloo 2"')]).then(() => { frame(.6); window.ready = true; });

if (!capture) {
  const au = document.getElementById('au'), hint = document.getElementById('hint'); au.loop = true;
  document.body.addEventListener('click', () => { if (au.paused) { au.play(); hint.style.display = 'none'; } else { au.pause(); hint.style.display = ''; } });
  fonts.then(function tick() { if (!au.paused) frame(au.currentTime); requestAnimationFrame(tick); });
}
