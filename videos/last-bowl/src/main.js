import * as THREE from 'three';
import { RoomEnvironment } from 'three/examples/jsm/environments/RoomEnvironment.js';
import * as M from './models.js';
import CAPS from 'film-captions';

export const DUR = __DUR__, FPS = 24, W = 1080, H = 1920;
const { sin, cos, PI, abs, min, max, floor, pow } = Math;
const cl = (x, a = 0, b = 1) => min(b, max(a, x)), U = (t, a, b) => cl((t - a) / (b - a)), L = (a, b, k) => a + (b - a) * k;
const eio = x => x < .5 ? 4 * x * x * x : 1 - pow(-2 * x + 2, 3) / 2, eo = x => 1 - pow(1 - x, 3), back = x => 1 + 2.7 * pow(x - 1, 3) + 1.7 * pow(x - 1, 2);
const V = (a, b, k) => a.map((x, i) => L(x, b[i], k));

const capture = new URLSearchParams(location.search).has('capture');
const glc = document.getElementById('gl'), ov = document.getElementById('ov'), ctx = ov.getContext('2d');
const renderer = new THREE.WebGLRenderer({ canvas: glc, antialias: true, preserveDrawingBuffer: capture });
const px = capture ? 1 : 0.6, cine = capture; // focus blur + contact shadow pass is for the rendered film only
 renderer.setSize(W * px, H * px, false); ov.width = W; ov.height = H;
renderer.shadowMap.enabled = true; renderer.shadowMap.type = THREE.PCFSoftShadowMap; renderer.toneMapping = THREE.ACESFilmicToneMapping;
const scene = new THREE.Scene(), cam = new THREE.PerspectiveCamera(40, W / H, 0.1, 600);
scene.environment = new THREE.PMREMGenerator(renderer).fromScene(new RoomEnvironment(), 0.04).texture; scene.environmentIntensity = 0.32;
scene.fog = new THREE.Fog('#8a7ac0', 60, 260);
const sun = new THREE.DirectionalLight('#fff', 3); sun.castShadow = true; sun.shadow.mapSize.set(2048, 2048); sun.shadow.bias = -0.0004; sun.shadow.normalBias = 0.04; scene.add(sun, sun.target);
const hemi = new THREE.HemisphereLight('#fff', '#fff', 1); scene.add(hemi);
const flash = new THREE.PointLight('#cfd4ff', 0, 0, 0); flash.position.set(-20, 40, 10); scene.add(flash);
const skyU = { a: { value: new THREE.Color() }, b: { value: new THREE.Color() } };
scene.add(new THREE.Mesh(new THREE.SphereGeometry(450, 32, 16), new THREE.ShaderMaterial({ side: 1, depthWrite: false, uniforms: skyU, vertexShader: 'varying vec3 p;void main(){p=normalize(position);gl_Position=projectionMatrix*modelViewMatrix*vec4(position,1.);}', fragmentShader: 'varying vec3 p;uniform vec3 a,b;float h(vec2 p){return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5);}float n(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);return mix(mix(h(i),h(i+vec2(1,0)),f.x),mix(h(i+vec2(0,1)),h(i+1.),f.x),f.y);}void main(){vec3 c=mix(a,b,smoothstep(-.05,.65,p.y));vec2 q=p.xz/(p.y+.18)*1.3;float f=n(q)*.5+n(q*2.1+3.)*.28+n(q*4.3)*.15+n(q*9.)*.07;c=mix(c,mix(a,vec3(1.),.35),smoothstep(.48,.78,f)*smoothstep(.02,.25,p.y)*.7);gl_FragColor=vec4(c,1.);\n#include <colorspace_fragment>\n}' })));

const world = M.makeWorld(), pim = M.makePim(), tonk = M.makeTonk(), gale = M.makeGale(), crowd = M.makeCrowd(70), bowl = M.makeBowl(), map = M.makeMap(), ring = M.makeStormRing();
scene.add(world.g, pim.root, tonk.root, gale.root, crowd.g, bowl, map, ring.im);
const hearts = [...Array(8)].map(() => { const s = new THREE.Shape(); s.moveTo(0, -.6); s.bezierCurveTo(-1.2, .3, -.6, 1, 0, .45); s.bezierCurveTo(.6, 1, 1.2, .3, 0, -.6); const m = new THREE.Mesh(new THREE.ExtrudeGeometry(s, { depth: .2, bevelSize: .06, bevelThickness: .06 }), M.mat('#ff5d7a', .3)); scene.add(m); return m; });

const C = s => new THREE.Color(s), lights = [
  { a: C('#a58bd0'), b: C('#2b2358'), fog: C('#7866b0'), sun: C('#e2d2ff'), si: 2.5, sky: C('#b9a8ff'), gr: C('#4c5a4a'), hi: 1.1 },
  { a: C('#ffe0b8'), b: C('#58b4de'), fog: C('#ffdcc4'), sun: C('#fff0d0'), si: 3.5, sky: C('#cfeaff'), gr: C('#a08a5a'), hi: 1.1 }];
function setMood(k) { const [p, q] = lights; skyU.a.value.lerpColors(p.a, q.a, k); skyU.b.value.lerpColors(p.b, q.b, k); scene.fog.color.lerpColors(p.fog, q.fog, k); sun.color.lerpColors(p.sun, q.sun, k); sun.intensity = L(p.si, q.si, k); hemi.color.lerpColors(p.sky, q.sky, k); hemi.groundColor.lerpColors(p.gr, q.gr, k); hemi.intensity = L(p.hi, q.hi, k); }
function sunAt(x, z, ext, dir = [8, 16, 11]) { sun.target.position.set(x, 0, z); sun.position.set(x + dir[0] * 3, dir[1] * 3, z + dir[2] * 3); const c = sun.shadow.camera; c.left = c.bottom = -ext; c.right = c.top = ext; c.near = 1; c.far = 150; c.updateProjectionMatrix(); }

const ladle = pim.ladle.clone(); scene.add(ladle);
// Film pass: depth-based contact shadows, lens blur, grain.
const depth = new THREE.DepthTexture(W, H, THREE.UnsignedIntType), rt = cine && new THREE.WebGLRenderTarget(W, H, { type: THREE.HalfFloatType, samples: 4, depthTexture: depth });
const post = new THREE.Mesh(new THREE.PlaneGeometry(2, 2), new THREE.ShaderMaterial({ depthTest: false, depthWrite: false, uniforms: { c: { value: rt?.texture }, d: { value: depth }, foc: { value: 8 }, ap: { value: 1 }, t: { value: 0 }, nf: { value: new THREE.Vector2() }, k: { value: 1 } },
  vertexShader: 'varying vec2 u;void main(){u=uv;gl_Position=vec4(position.xy,0.,1.);}',
  fragmentShader: `varying vec2 u;uniform sampler2D c,d;uniform float foc,ap,t,k;uniform vec2 nf;
  float z(vec2 p){float q=texture2D(d,p).x;return nf.x*nf.y/(nf.y-q*(nf.y-nf.x));}
  float coc(float z){return clamp((1.-foc/z)*ap,-1.,1.)*15.;}
  void main(){vec2 px=vec2(1./${W}.,1./${H}.);float z0=z(u),c0=coc(z0),n=fract(52.98*fract(dot(gl_FragCoord.xy,vec2(.0671,.00584))));vec3 s=texture2D(c,u).rgb;float w=1.;
  float R=max(abs(c0),4.);for(int i=1;i<20;i++){float a=float(i)*2.39996+n*6.283,r=sqrt(float(i)/20.)*R;vec2 p=u+vec2(cos(a),sin(a))*r*px;float zz=z(p),cc=abs(coc(zz));if(zz>z0+.2)cc=min(cc,abs(c0));float q=smoothstep(r-1.5,r+1.5,cc);s+=min(texture2D(c,p).rgb,vec3(4.))*q;w+=q;}s/=w;
  float o=0.;if(z0<200.){for(int i=0;i<10;i++){float a=float(i)*2.39996+n*6.283,r=(float(i)+.6)/10.;vec2 p=u+vec2(cos(a),sin(a)*${W}./${H}.)*r*k*min(.34/z0,.09)*max(1.,z0*.09);float dz=z0-z(p),S=.35*max(1.,z0*.09);o+=smoothstep(.04*S,.5*S,dz)*(1.-smoothstep(S,3.*S,dz));}}
  s*=1.-.62*o/10.*(1.-smoothstep(60.,200.,z0));float l=dot(s,vec3(.3,.59,.11));s=mix(vec3(l),s,.93);gl_FragColor=vec4(s,1.);
  #include <tonemapping_fragment>
  #include <colorspace_fragment>
  gl_FragColor.rgb+=(fract(sin(dot(gl_FragCoord.xy+t*61.,vec2(12.9898,78.233)))*43758.5)-.5)*.022;}` })); post.frustumCulled = false; const postS = new THREE.Scene(); postS.add(post);

// Two-bone arm IK: put this hand exactly there (world space), elbow falling out and down.
const v1 = new THREE.Vector3(), v2 = new THREE.Vector3(), v3 = new THREE.Vector3(), q1 = new THREE.Quaternion(), DN = new THREE.Vector3(0, -1, 0);
function reach(c, i, p) {
  c.root.updateMatrixWorld(true); const l = c.arms[i], d = c.hips.worldToLocal(v1.set(...p)).sub(l.a.position), D = min(d.length(), (l.L1 + l.L2) * .998), b = Math.acos(cl((l.L1 ** 2 + l.L2 ** 2 - D * D) / (2 * l.L1 * l.L2), -1, 1)) - PI;
  d.normalize(); l.b.rotation.x = b; v2.set(0, -l.L1 - cos(b) * l.L2, -sin(b) * l.L2).normalize(); l.a.quaternion.setFromUnitVectors(v2, d);
  const e = v2.copy(DN).applyQuaternion(l.a.quaternion).projectOnPlane(d), g = v3.set(l.s * .8, -.7, -.35).projectOnPlane(d); if (e.lengthSq() > 1e-5) l.a.quaternion.premultiply(q1.setFromAxisAngle(d, e.angleTo(g) * Math.sign(e.cross(g).dot(d))));
}
const stirIn = () => { const a = T * 4, tip = [.35 + .17 * cos(a), 1.16, .2 + .17 * sin(a)], dir = v3.set(-.75 + .05 * cos(a), .66, .05 * sin(a)).normalize().clone(), S = .95; ladle.visible = true; ladle.position.set(...tip).addScaledVector(dir, S); ladle.quaternion.setFromUnitVectors(v2.set(0, -.95, .05).normalize(), dir.clone().negate()); reach(pim, 1, ladle.position.clone().addScaledVector(dir, -.12).toArray()); };
// Seat a bowl between both hands of whoever holds it.
const holdBowl = (c, b, y, d, tilt = 0) => { const r = c.root.rotation.y, p = c.root.position; b.visible = true; b.scale.setScalar(1.15); b.position.set(p.x + sin(r) * d, y, p.z + cos(r) * d); b.rotation.set(tilt, r, 0, 'YXZ'); for (const i of [0, 1]) { const s = (i ? 1 : -1) * .31; reach(c, i, [b.position.x + cos(r) * s, y + .1, b.position.z - sin(r) * s]); } };
// Put the tip of one giant finger exactly at a world point. rz is the way it points; s is hand size.
function fingerAt(i, p, rz, s) { const g = gale.root; g.visible = true; hand(i, [0, 0, 0], [0, 0, rz], 0, s); const h = gale.hands[i]; h.f.forEach((f, j) => { f.k.rotation.x = j === 1 ? 0 : 1.75; f.j.rotation.x = j === 1 ? 0 : 1.7; }); h.th.rotation.x = 1; const x = -.725 * s, y = (2.225 + 2.9 + 1.75) * s; h.h.position.set(p[0] - g.position.x - (cos(rz) * x - sin(rz) * y), p[1] - g.position.y - (sin(rz) * x + cos(rz) * y), p[2] - g.position.z); }
let focus = 0;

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
  pim.head.rotation.set(.05, .1, .03 * sin(T * 2)); pim.ladle.visible = false;
  if (stir) { stirIn(); arm(pim, 0, -.4, -.3, -.7); }
  else { arm(pim, 0, -.35, -.25, -.7); arm(pim, 1, -.35, .25, -.7); }
  pim.setFace({ open: lip('pim', .75), lid: max(.3, blink()), gx: 0, gy: 0, ...face });
}
function pimStand({ x = 0, z = 0, ry = 0, face = {} } = {}) {
  pimSit({ x, z, ry, stir: false, face }); pim.hips.position.y = .515 + .008 * sin(T * 3); leg(pim, 0, 0, 0); leg(pim, 1, 0, 0); pim.legs[0].a.position.z = pim.legs[1].a.position.z = 0;
}
function tonkStand({ x = 1.9, z = .1, ry = -.3, run = 0, panic = 0, face = {} } = {}) {
  tonk.root.visible = true; tonk.root.position.set(x + panic * .03 * sin(T * 60), 0, z); tonk.root.rotation.y = ry; const w = sin(T * 17);
  tonk.hips.position.y = .975 + run * abs(w) * .14 + .006 * sin(T * 4); tonk.hips.rotation.x = run * .25; tonk.head.rotation.set(0, 0, panic * .05 * sin(T * 40));
  for (const i of [0, 1]) { const s = i ? 1 : -1; leg(tonk, i, -s * w * run * 1.1, run * max(0, s * w) * 1.3); arm(tonk, i, s * w * run * 1.3, s * .28, -.35 - run); }
  tonk.setFace({ open: lip('tonk', 1), smile: -1, lid: max(-.1, blink(1)), brow: -.8, ...face });
}
function hand(i, p, r, curl = .3, s = 1) { const h = gale.hands[i]; h.h.visible = true; h.h.position.set(...p); h.th.rotation.x = 0; h.h.rotation.set(...r); h.h.scale.setScalar(s); h.f.forEach((f, j) => { f.k.rotation.x = curl + .06 * sin(T * 3 + j); f.j.rotation.x = curl * 1.2; }); }
function galeAt({ p = [0, 15, -48], r = [.12, 0, 0], s = 1, k = 0, face = {}, hands = true } = {}) {
  gale.root.visible = true; gale.root.position.set(...p); gale.root.rotation.set(0, 0, 0); gale.root.scale.setScalar(s); gale.head.rotation.set(r[0], r[1], r[2] + .025 * sin(T * 1.7)); gale.head.position.y = .4 * sin(T * 2); gale.hair.scale.setScalar(1 + .012 * sin(T * 5)); gale.rings.forEach((b, i) => b.rotation.z = .2 * sin(T * 3 + i)); gale.mood(k);
  gale.hands.forEach(h => h.h.visible = false); if (hands) { hand(0, [-16, -1 + sin(T * 2.4), 5], [.25, .3, .25]); hand(1, [16, -1 + sin(T * 2.4 + 1), 5], [.25, -.3, -.25]); }
  gale.setFace({ open: lip('gale', 1), smile: -1, brow: 1, lid: max(.1, blink(.5)), gy: -.3, ...face });
}
const mapIn = (w) => { map.visible = true; map.position.set(tonk.root.position.x + sin(tonk.root.rotation.y) * .85, 1.72, tonk.root.position.z + cos(tonk.root.rotation.y) * .85); map.rotation.set(-.25, tonk.root.rotation.y + PI, .05 * sin(T * w)); for (const i of [0, 1]) reach(tonk, i, [map.position.x + (i ? .7 : -.7), map.position.y + .1, map.position.z]); };
const bowlIn = (y = 1.2, d = .6, tilt = 0) => holdBowl(pim, bowl, y, d, tilt);
const flee = (lt, dir = 1) => (i, f) => i % 2 ? null : { x: ((f.a * 40 + lt * 8 * f.sp * dir) % 40 + 40) % 40 - 20, z: -2.4 - f.b * 6.5, ry: dir * PI / 2, run: 1, t: lt + 9, yell: 1, up: i % 3 === 0 };

// Every shot is a pure function of time: seek anywhere, render any frame on its own.
let resetExtra = () => {};
/*SHOTS*/
let mood, ringR, ringH, ringK, steamAt, steamOn, bolt;
const fl = (t, at) => { if (t >= at && t < at + .22) bolt = max(bolt, 1 - (t - at) / .22); };
const pimHide = () => { pim.root.visible = false; };

function drawCaps() {
  ctx.clearRect(0, 0, W, H);
  if (capture) { ctx.drawImage(glc, 0, 0, W, H); ctx.save(); ctx.globalCompositeOperation = 'screen'; ctx.globalAlpha = .2; ctx.filter = 'blur(26px) brightness(.9) contrast(1.35)'; ctx.drawImage(glc, 0, 0, W, H); ctx.restore(); }
  const g = ctx.createRadialGradient(W / 2, H / 2, H * .3, W / 2, H / 2, H * .62); g.addColorStop(0, 'rgba(20,8,40,0)'); g.addColorStop(1, 'rgba(20,8,40,.42)'); ctx.fillStyle = g; ctx.fillRect(0, 0, W, H);
  if (bolt > 0) { ctx.fillStyle = `rgba(235,232,255,${bolt * .38})`; ctx.fillRect(0, 0, W, H); }
  for (const c of CAPS) {
    if (T < c.t[0] || T >= c.t[1] || c.hide) continue; const a = T - c.t[0], shout = c.style === 'shout', lines = c.text.split('\n'); let size = shout ? 118 : c.style === 'narr' ? 88 : 96;
    const font = () => ctx.font = shout ? `${size}px "Bowlby One"` : `800 ${size}px "Baloo 2"`; font(); while (max(...lines.map(l => ctx.measureText(l).width)) > 900) { size -= 2; font(); }
    ctx.save(); ctx.translate(W / 2, H * c.y); const s = L(.55, 1, back(cl(a / .16))); ctx.scale(s, s); if (shout) { ctx.rotate(-.035); ctx.translate(sin(T * 70) * 4 * max(0, 1 - a * 1.6), 0); }
    ctx.globalAlpha = cl((c.t[1] - T) / .1); ctx.textAlign = 'center'; ctx.textBaseline = 'middle'; ctx.lineJoin = 'round';
    lines.forEach((l, i) => { const y = (i - (lines.length - 1) / 2) * size * 1.08; ctx.strokeStyle = '#241640'; ctx.lineWidth = size * .24; ctx.strokeText(l, 0, y + size * .07); ctx.strokeText(l, 0, y); ctx.fillStyle = { gale: mood > .5 ? '#ffd9cf' : '#d9ccff', tonk: '#ffb08a', pim: '#ffe28a', crowd: '#bdf3d0', narr: '#ffffff' }[c.who]; ctx.fillText(l, 0, y); }); ctx.restore();
  }
}
export function frame(t) {
  T = cl(t, 0, DUR - .001); mood = 0; ringR = 44; ringH = 26; ringK = 0; steamAt = [.35, 1.45, .2, 1]; steamOn = true; bolt = 0;
  ladle.visible = tonk.root.visible = gale.root.visible = bowl.visible = map.visible = false; gale.head.visible = true; world.camp.visible = true; bowl.rotation.set(0, 0, 0); hearts.forEach(h => h.visible = false); crowd.set(() => null); sunAt(0, 0, 14); focus = 0; world.trees.forEach(o => o.visible = true); resetExtra();
  const s = SHOTS.find(s => T >= s[0] && T < s[1]); s[2](T - s[0], (T - s[0]) / (s[1] - s[0]));
  setMood(mood); ring.set(T, ringR, ringK, ringH); flash.intensity = bolt * 3;
  world.fire.material.uniforms.t.value = T; world.fire.rotation.y = Math.atan2(cam.position.x - .35, cam.position.z - .2); world.flick.intensity = 6 + 1.5 * sin(T * 21) + sin(T * 33); world.log.receiveShadow = true; world.bits.rotation.y = -T * 1.4; world.foam.scale.setScalar(1 + .012 * sin(T * 1.5));
  world.steam.forEach((m, i) => { const a = (T * .4 + i / 12) % 1; m.visible = steamOn; m.position.set(steamAt[0] + (sin(a * 5 + i) * .16 + a * .25) * steamAt[3], steamAt[1] - .1 + a * 1.7 * steamAt[3], steamAt[2] + cos(i * 3) * .1); m.scale.setScalar((.6 + a * 1.7) * steamAt[3]); m.material.rotation = i * 1.7 + T * .4; m.material.opacity = (steamAt[3] < 1 ? .14 : .3) * sin(a * PI) ** .8; });
  if (!focus) { const f = [pim, tonk].filter(c => c.root.visible).map(c => cam.position.distanceTo(v1.copy(c.root.position).setY(1.4))); focus = f.length ? min(...f) : gale.root.visible && gale.head.visible ? cam.position.distanceTo(gale.root.position) - 8 : 60; }
  if (cine) { const U = post.material.uniforms; U.foc.value = focus; U.ap.value = focus > 25 ? .25 : .85; U.nf.value.set(cam.near, cam.far); U.t.value = floor(T * 24); renderer.setRenderTarget(rt); renderer.render(scene, cam); renderer.setRenderTarget(null); renderer.render(postS, cam); drawCaps(); return; }
  renderer.render(scene, cam); drawCaps();
}
window.shotAt = t => { frame(t); return ov.toDataURL('image/jpeg', .94); };
const fonts = Promise.all([document.fonts.load('60px "Bowlby One"'), document.fonts.load('800 60px "Baloo 2"')]).then(() => { frame(.6); window.ready = true; });

if (!capture) {
  const au = document.getElementById('au'), hint = document.getElementById('hint'); au.loop = true;
  document.body.addEventListener('click', () => { if (au.paused) { au.play(); hint.style.display = 'none'; } else { au.pause(); hint.style.display = ''; } });
  fonts.then(function tick() { if (!au.paused) frame(au.currentTime); requestAnimationFrame(tick); });
}
