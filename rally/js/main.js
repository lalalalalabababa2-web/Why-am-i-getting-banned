(function () {
'use strict';
const { clamp, sstep } = Track, $ = id => document.getElementById(id), V3 = THREE.Vector3;
const asset = n => (window.PACK && window.PACK[n]) || 'assets/' + n;
const WX = {
  drizzle: { lamp: .25, rain: .22, fog: .0021, sun: [1.08, 1.07, 1.04], fc: [.60, .64, .67], exp: 1 },
  rain: { lamp: .5, rain: .60, fog: .0030, sun: [.92, .95, .97], fc: [.50, .54, .57], exp: 1 },
  storm: { lamp: 1.7, rain: 1, fog: .0062, sun: [.62, .66, .72], fc: [.30, .335, .37], exp: 1.12 },
  fog: { lamp: 1.1, rain: .12, fog: .0125, sun: [.92, .94, .95], fc: [.57, .60, .615], exp: 1 },
};
const store = { get(k, d) { try { return JSON.parse(localStorage.getItem('blackwater.' + k)) ?? d; } catch (e) { return d; } }, set(k, v) { try { localStorage.setItem('blackwater.' + k, JSON.stringify(v)); } catch (e) {} } };
const fmt = t => `${Math.floor(t / 60)}:${(t % 60).toFixed(2).padStart(5, '0')}`;
const S = { mode: 'load', time: 0, clock: 0, pen: 0, wx: store.get('wx', 'rain'), cam: store.get('cam', 'chase'), slo: 0, slowT: 0, lastHit: -9, note: -1, said: -1, stuck: 0, count: 0 };
if (!WX[S.wx]) S.wx = 'rain';
const inp = { steer: 0, gas: 0, brake: 0, hand: 0, hold: 0 }, touch = { steer: null, sx: 0, x: 0, ped: new Map() }, keys = {};
let view, T, car, snd, last = 0, tilt = null, tiltOn = store.get('tilt', false);
const head = { p: new V3(), v: new V3(), r: new V3(), rv: new V3(), yaw: 0, wheel: 0 };

const CAMS = ['chase', 'cockpit', 'bonnet', 'tv'], CNAME = { chase: 'Chase', cockpit: 'Cockpit', bonnet: 'Bonnet', tv: 'Trackside' }; if (!CNAME[S.cam]) S.cam = 'chase';
function setCam(k) { S.cam = k; store.set('cam', k); view.newCam = 1; view.first = 2; view.fresh = 1; if (S.mode === 'run' || S.mode === 'count') flash(CNAME[k], 1); }
async function boot() {
  const bar = $('bar'); let n = 0; const total = 29, tick = () => { bar.style.width = (++n / total * 100) + '%'; };
  view = window.view = new View($('c')); snd = window.snd = new Sound();
  await view.load(asset, tick); await new Promise(r => setTimeout(r, 20));
  T = window.T = Track.build(3, 3900); view.buildWorld(T); view.buildCockpit(); view.buildOut(T); size(); addEventListener('resize', size); setWx(S.wx, true);
  car = window.car = new Car(T); car.C.posts = view.posts; car.place(180); S.mode = 'menu'; show('menu'); best(); last = performance.now(); requestAnimationFrame(loop);
}
function size() { const w = innerWidth, h = innerHeight, dpr = Math.min(devicePixelRatio || 1, 2, Math.sqrt(1.75e6 / (w * h))); view.resize(w, h, dpr); document.body.classList.toggle('tall', h > w); }
function show(id) { for (const k of ['load', 'menu', 'pause', 'done']) $(k).hidden = k !== id; $('hud').hidden = !(S.mode === 'run' || S.mode === 'count'); }
function best() { const b = store.get('best.' + S.wx, null); $('best').textContent = b ? 'Your best here: ' + fmt(b) : 'No time set in this weather yet'; }
function setWx(k, now) { S.wx = k; store.set('wx', k); const w = WX[k]; S.target = w; if (now) apply(w, 1); document.querySelectorAll('[data-wx]').forEach(b => b.setAttribute('aria-pressed', b.dataset.wx === k)); if (S.mode !== 'load') best(); }
function apply(w, a) { const u = view.u, L = (o, v) => { o.x += (v[0] - o.x) * a; o.y += (v[1] - o.y) * a; o.z += (v[2] - o.z) * a; }; u.uRain.value += (w.rain - u.uRain.value) * a; u.uFogD.value += (w.fog - u.uFogD.value) * a; L(u.uSun.value, w.sun); L(u.uFog.value, w.fc); L(u.uSkyT.value, w.sun.map((v, i) => v * (S.wx === 'fog' ? .9 : 1))); S.lamp = (S.lamp || 0) + (w.lamp - (S.lamp || 0)) * a; S.exp = (S.exp || 1) + (w.exp - (S.exp || 1)) * a; }

function begin() {
  snd.start(asset('voice.mp3'), asset('voice.json')); snd.shut();
  const el = document.documentElement; try { const p = el.requestFullscreen && el.requestFullscreen({ navigationUI: 'hide' }); p && p.then(() => screen.orientation && screen.orientation.lock && screen.orientation.lock('landscape').catch(() => {})).catch(() => {}); } catch (e) {}
  car.C.restage(); view.restage(); S.slo = 0; view.newCam = 1; car.place(10); view.first = 2; view.fresh = 1; S.mode = 'count'; S.count = 5.2; S.step = 9; S.clock = 0; S.pen = 0; S.note = 0; S.said = -1; S.stuck = 0; S.hits = 0; S.top = 0; S.ended = 0; Object.assign(inp, { steer: 0, gas: 0, brake: 0, hand: 0 }); show(''); $('hud').hidden = false; note(); setTimeout(() => S.mode === 'count' && snd.say('ready'), 350);
}
function finish() {
  S.mode = 'finish'; S.ended = 0; snd.shut(); snd.say('finish'); const t = S.clock + S.pen, k = 'best.' + S.wx, b = store.get(k, null), nb = !b || t < b; if (nb) store.set(k, t);
  $('dt').textContent = fmt(t); $('dn').textContent = nb ? (b ? `New best, ${(b - t).toFixed(2)} s faster` : 'First time on the board') : `${(t - b).toFixed(2)} s off your best`; $('ds').textContent = `Top speed ${Math.round(S.top * 3.6)} km/h, ${S.hits} ${S.hits === 1 ? 'hit' : 'hits'}${S.pen ? `, ${S.pen} s of penalties` : ''}`;
}
function reset() { if (S.mode !== 'run') return; car.place(clamp(car.s - 4, 8, T.finish - 40)); view.first = 2; view.newCam = 1; S.slo = 0; S.pen += 5; S.stuck = 0; snd.shut(); snd.say('off'); flash('+5 s'); let i = T.notes.findIndex(n => n.end > car.s); S.note = i < 0 ? T.notes.length : i; S.said = S.note - 1; }
function flash(t, small) { const f = $('flash'); f.textContent = t; f.classList.toggle('sm', !!small); f.classList.remove('go'); void f.offsetWidth; f.classList.add('go'); }

// pace notes: the arrow bends as much as the road does
const NOTE = {};
function arrow(n) { const k = n.dir + '' + n.sev; if (NOTE[k]) return NOTE[k]; const a = [0, 2.5, 2.0, 1.5, 1.08, .72, .42][n.sev]; let x = 32, y = 46, h = 0, d = `M32 58L32 46`; for (let i = 0; i < 12; i++) { h += a / 12; x += Math.sin(h) * 3.1; y -= Math.cos(h) * 3.1; d += `L${x.toFixed(1)} ${y.toFixed(1)}`; } const p = (r, s) => `${(x + Math.sin(h + r) * s).toFixed(1)} ${(y - Math.cos(h + r) * s).toFixed(1)}`; return NOTE[k] = `<svg viewBox="0 0 64 64" style="transform:scaleX(${n.dir})"><path d="${d}" fill="none" stroke="currentColor" stroke-width="7"/><path d="M${p(0, 11)}L${p(1.9, 10)}L${p(-1.9, 10)}Z" fill="currentColor"/></svg>`; }
function note() {
  const a = T.notes[S.note], b = T.notes[S.note + 1], c = $('note'); if (!a) { c.innerHTML = ''; c.className = ''; return; }
  c.className = a.sev <= 2 ? 'hot' : ''; c.innerHTML = `${arrow(a)}<b>${a.sev}</b><span id="nd"></span><i>${a.tight ? 'tightens' : a.long ? 'long' : ''}</i>` + (b ? `<em>${a.gap < 38 ? 'into' : 'then'}${arrow(b)}${b.sev}</em>` : '');
}
function codriver() {
  while (T.notes[S.note] && car.s > T.notes[S.note].end - 6) { S.note++; note(); }
  const i = S.said + 1, n = T.notes[i]; if (n && n.s - car.s < car.speed * 2.7 + 42) { S.said = i; if (snd.q.length > 5) snd.q.length = 0; snd.say(...n.voice); if (n.s - car.s > 0) { const w = n.s - car.s; void w; } }
  const a = T.notes[S.note], e = $('nd'); if (a && e) { const d = a.s - car.s; e.textContent = d > 8 ? Math.round(d / 10) * 10 + ' m' : ''; }
}

function controls(dt) {
  let st = 0, on = false; if (touch.steer != null) { const r = clamp(innerWidth * .115, 62, 120); st = clamp((touch.x - touch.sx) / r, -1, 1); on = true; $('knob').style.transform = `translateX(${st * 46}px)`; } else $('knob').style.transform = '';
  st = Math.sign(st) * Math.pow(Math.abs(st), 1.35);
  if (!on && tiltOn && tilt != null) { st = clamp(tilt / 26, -1, 1); st = Math.sign(st) * Math.pow(Math.abs(st), 1.2); on = true; }
  if (keys.ArrowLeft || keys.ArrowRight) { st = (keys.ArrowRight ? 1 : 0) - (keys.ArrowLeft ? 1 : 0); }
  const k = (keys.ArrowLeft || keys.ArrowRight) ? 5 : on ? 16 : 9; inp.steer += (st - inp.steer) * Math.min(1, dt * k);
  const P = [...touch.ped.values()]; const g = P.includes('gas') || keys.ArrowUp ? 1 : 0, b = P.includes('brake') || keys.ArrowDown ? 1 : 0; inp.gas += clamp(g - inp.gas, -dt * 9, dt * 5); inp.brake += clamp(b - inp.brake, -dt * 10, dt * 5.5); inp.hand = P.includes('hand') || keys[' '] ? 1 : 0;
  $('gas').classList.toggle('on', !!g); $('brake').classList.toggle('on', !!b); $('hand').classList.toggle('on', !!inp.hand);
}

const mount = new THREE.Matrix4(), hm = new THREE.Matrix4(), eu = new THREE.Euler(), qh = new THREE.Quaternion(), OFF = new THREE.Matrix4().makeTranslation(0, .60, .22);
let slow = 0, acc = 0, cnt = 0, holdUp = 0;
function quality(ms) { if (document.hidden || ms > 1500) return; acc += Math.min(ms, 120); if (++cnt < 45) return; const a = acc / cnt; acc = cnt = 0; holdUp--; if (a > 21.5) { const s = Math.max(.42, view.scale - (a > 32 ? .16 : .08)); if (s < view.scale) { holdUp = 14; view.far = s < .6 ? 3 : 4; view.near3d = s < .5 ? 5 : s < .65 ? 8 : 13; view.setScale(s); } } else if (a < 17.6 && holdUp <= 0 && view.scale < 1) { holdUp = 6; view.setScale(Math.min(1, view.scale + .06)); } }
function loop(now) {
  requestAnimationFrame(loop); const ms = now - last; last = now; if (S.mode === 'pause' || S.mode === 'load') return; if (!window.NOQ) quality(ms); tickFrame(clamp(ms / 1000, .001, .05));
}
function tickFrame(dt) {
  // the biggest hits play out in slow motion when watched from outside
  if (S.slo > 0) { S.slo -= dt; dt *= .22 + .78 * (1 - sstep(0, .35, S.slo)); }
  S.time += dt; let I = inp;
  if (S.mode === 'menu') { I = bot(car, .62); if (car.s > T.finish) { car.C.restage(); view.restage(); car.place(180); view.newCam = 1; view.first = 2; } }
  else if (S.mode === 'count') { controls(dt); S.count -= dt; inp.hold = 1; const c = Math.ceil(S.count); if (c !== S.step && c <= 3) { S.step = c; if (c > 0) { flash(c); snd.shut(); snd.say('c' + c); } } if (S.count <= 0) { S.mode = 'run'; inp.hold = 0; flash('Go'); snd.shut(); snd.say('go'); } }
  else if (S.mode === 'run') { controls(dt); S.clock += dt; codriver(); if (car.s >= T.finish) finish(); const lost = ((car.U[1] < .45 || car.C.dead || car.w.some(w => w.off)) && car.speed < 1.5) || Math.abs(car.d) > 34; S.stuck = lost ? S.stuck + dt : 0; S.idle = car.speed < 1.2 && S.clock > 4 ? (S.idle || 0) + dt : 0; if (S.idle > 2.5 && S.idle - dt <= 2.5) flash('Hold brake to back out, or tap the round arrow', 1); if (S.stuck > 3) reset(); }
  else if (S.mode === 'finish') { I = bot(car, .7); I.gas = 0; I.brake = clamp((car.speed - 6) * .05, 0, .42); S.ended += dt; if (S.ended > 2.4 && $('done').hidden) { show('done'); } if (car.s > T.finish + 160) I.brake = 1; }
  apply(S.target, Math.min(1, dt * 1.2)); car.update(dt, I);
  for (const e of car.events) { snd.event(e); view.fxEvent(e, car); if (e[0] === 'hit' && e[1] > 6.5 && S.cam !== 'cockpit' && S.mode === 'run' && S.time - S.slowT > 5) { S.slowT = S.time; S.slo = 1.7; } if (e[0] === 'hit' && e[1] > 1.5) { if (S.time - S.lastHit > 1) S.hits = (S.hits || 0) + 1; S.lastHit = S.time; if (e[1] > 5 && !snd.q.length && S.mode === 'run' && Math.random() < .6) snd.say('easy'); if (navigator.vibrate) try { navigator.vibrate(Math.min(80, e[1] * 10)); } catch (_) {} head.v.x += (Math.random() - .5) * e[1] * .06; head.rv.z += (Math.random() - .5) * e[1] * .16; } } car.events.length = 0; S.top = Math.max(S.top || 0, car.speed);
  // head on a neck: lags the car, then settles
  const H = head, gx = clamp(car.gx || 0, -25, 25), gy = clamp(car.gy || 0, -30, 30), gz = clamp(car.gz || 0, -25, 25), ns = Math.max(1, Math.ceil(dt / .008)), h = dt / ns;
  for (let i = 0; i < ns; i++) { H.v.x += (-gx * .55 - H.p.x * 240 - H.v.x * 21) * h; H.v.y += (-gy * .42 - H.p.y * 300 - H.v.y * 20) * h; H.v.z += (-gz * .5 - H.p.z * 230 - H.v.z * 21) * h; H.p.addScaledVector(H.v, h); H.rv.x += (gz * .55 - gy * .16 - H.r.x * 200 - H.rv.x * 17) * h; H.rv.z += (gx * .62 - H.r.z * 190 - H.rv.z * 17) * h; H.r.addScaledVector(H.rv, h); }
  H.p.clampScalar(-.06, .06); const rough = car.w.reduce((a, w) => a + (w.load > 0 ? (w.surf === 'tar' ? .25 : w.surf === 'water' ? .3 : 1) : 0), 0) / 4, vb = car.speed / 45 * (.35 + rough), t = S.time; H.yaw += (car.steer * .20 - car.om[1] * .055 - H.yaw) * Math.min(1, dt * 4);
  const nz = (f, k) => Track.noise(t * f, k) - .5; eu.set(-.072 + H.r.x * .5 + nz(.13, .1) * .012 * vb + nz(.031, .4) * .01, -H.yaw + (view.portrait ? .19 : .02) + nz(.027, .7) * .016, H.r.z * .5 + nz(.11, .3) * .010 * vb, 'YXZ'); qh.setFromEuler(eu);
  hm.compose(new V3(H.p.x + nz(.12, .5) * .004 * vb, H.p.y + nz(.15, .9) * .006 * vb, H.p.z), qh, new V3(1, 1, 1));
  const p = car.p, R = car.R, U = car.U, B = car.B; mount.set(R[0], U[0], B[0], p[0], R[1], U[1], B[1], p[1], R[2], U[2], B[2], p[2], 0, 0, 0, 1).multiply(OFF);
  H.wheel += (clamp(car.steer * 3.9, -1.9, 1.9) - H.wheel) * Math.min(1, dt * 14);
  const rain = view.u.uRain.value, out = S.cam === 'cockpit' && S.mode !== 'menu' ? null : S.mode === 'menu' ? 'tv' : S.cam, ev = out ? null : view.water(dt, rain, car.speed, rain > .05);
  const g = car.gear < 0 ? 'R' : S.mode === 'count' ? 'N' : car.gear; view.display({ rpm: car.rpm, gear: g, kmh: Math.round(car.speed * 3.6), temp: 86 + Math.round(Math.min(6, S.clock / 20)), prog: car.s / T.finish });
  const slip = car.w.reduce((a, w) => a + w.slip, 0) / 4, grit = car.w.reduce((a, w) => a + (w.load > 0 && (w.surf === 'gravel' || w.surf === 'grass') ? .25 : 0), 0);
  snd.update(dt, { rpm: car.rpm, gas: I.gas, boost: car.boost, speed: car.speed, omega: car.speed / WR, rain, water: ev, slip, grit, wet: 1, out: !!out, jolt: Math.abs(gy), cut: car.shiftT > 0 || car.lim });
  if (S.mode === 'run' || S.mode === 'count') { $('time').textContent = fmt(S.clock + S.pen); $('prog').style.transform = `scaleX(${clamp(car.s / T.finish, 0, 1)})`; }
  view.frame(dt, { time: S.time, mount, head: hm, vel: car.v, s: car.s, wheel: H.wheel, exp: S.exp, car, cam: out || 'cockpit', out: out && view.camera(dt, car, out, S.time), brake: I.brake > .1 || inp.hold ? 1 : 0, lamp: S.lamp });
}
window.G = { S, setCam, inp, tickFrame, begin, reset, finish, setWx, show };

// ---------- touch ----------
const pedal = e => { const el = document.elementFromPoint(e.clientX, e.clientY), b = el && el.closest('[data-ped]'); if (b) return b.dataset.ped; const g = $('gas').getBoundingClientRect(), k = $('brake').getBoundingClientRect(); if (e.clientY < Math.min(g.top, k.top) - 30) return null; return e.clientX > (k.right + g.left) / 2 ? 'gas' : 'brake'; };
addEventListener('pointerdown', e => { if (S.mode !== 'run' && S.mode !== 'count') return; if (e.target.closest('button')) return; e.preventDefault(); if (e.clientX < innerWidth * .5) { if (touch.steer == null) { touch.steer = e.pointerId; touch.sx = touch.x = e.clientX; const k = $('steer'); k.style.left = e.clientX + 'px'; k.style.top = clamp(e.clientY, 60, innerHeight - 40) + 'px'; k.classList.add('on'); } } else { const p = pedal(e); if (p) touch.ped.set(e.pointerId, p); } }, { passive: false });
addEventListener('pointermove', e => { if (e.pointerId === touch.steer) { touch.x = e.clientX; const r = clamp(innerWidth * .115, 62, 120); if (touch.x - touch.sx > r) touch.sx = touch.x - r; if (touch.sx - touch.x > r) touch.sx = touch.x + r; } else if (touch.ped.has(e.pointerId)) { const p = pedal(e); if (p) touch.ped.set(e.pointerId, p); } });
const up = e => { if (e.pointerId === touch.steer) { touch.steer = null; $('steer').classList.remove('on'); $('steer').style.left = $('steer').style.top = ''; } touch.ped.delete(e.pointerId); }; addEventListener('pointerup', up); addEventListener('pointercancel', up);
for (const k of ['contextmenu', 'gesturestart', 'dblclick']) addEventListener(k, e => e.preventDefault()); addEventListener('touchmove', e => { if (S.mode === 'run') e.preventDefault(); }, { passive: false });
addEventListener('keydown', e => { keys[e.key] = 1; if (e.key === 'r') reset(); if (e.key === 'c') $('cam').click(); }); addEventListener('keyup', e => { keys[e.key] = 0; });
addEventListener('deviceorientation', e => { if (e.beta == null) return; const a = (screen.orientation && screen.orientation.angle) || 0; tilt = a === 90 ? e.beta : a === 270 ? -e.beta : e.gamma; if ($('tilt').hidden) $('tilt').hidden = false; });
$('tilt').onclick = () => { tiltOn = !tiltOn; store.set('tilt', tiltOn); $('tilt').setAttribute('aria-pressed', tiltOn); }; $('tilt').setAttribute('aria-pressed', tiltOn);
document.querySelectorAll('[data-wx]').forEach(b => b.onclick = () => setWx(b.dataset.wx));
$('go').onclick = begin; $('again').onclick = begin; $('retry').onclick = begin; $('rst').onclick = reset; $('cam').onclick = () => setCam(CAMS[(CAMS.indexOf(S.cam) + 1) % CAMS.length]);
const menu = () => { S.mode = 'menu'; snd.shut(); snd.pause(false); car.C.restage(); view.restage(); car.place(180); view.newCam = 1; view.first = 2; show('menu'); best(); }; $('tomenu').onclick = menu; $('tomenu2').onclick = menu;
const pause = () => { if (S.mode !== 'run' && S.mode !== 'count') return; S.was = S.mode; S.mode = 'pause'; show('pause'); snd.pause(true); touch.ped.clear(); touch.steer = null; }; $('ps').onclick = pause; window.onNativeBack = () => { if (S.mode === 'run' || S.mode === 'count') { pause(); return true; } if (S.mode === 'pause') { menu(); return true; } return false; };
$('res').onclick = () => { S.mode = S.was; show(''); snd.pause(false); last = performance.now(); }; 
document.addEventListener('visibilitychange', () => { if (document.hidden) { pause(); snd.pause(true); } else if (S.mode !== 'pause') { snd.pause(false); last = performance.now(); } });
boot().catch(e => { console.error(e); $('lt').textContent = 'This phone could not start the 3D view. ' + (e && e.message || ''); });
})();
