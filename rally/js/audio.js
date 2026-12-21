// Every sound except the co-driver is synthesised here at load: engine loops, gear whine, rain, wiper, tyres.
(function (root) {
'use strict';
const { clamp, sstep } = Track;
class Sound {
  constructor() { this.on = false; this.q = []; this.busy = 0; this.vol = 1; }
  async start(voiceUrl, tabUrl) {
    if (this.ctx) { this.ctx.resume(); return; }
    const C = this.ctx = new (window.AudioContext || window.webkitAudioContext)({ latencyHint: 'interactive' }); C.resume();
    const out = this.out = C.createDynamicsCompressor(); out.threshold.value = -14; out.ratio.value = 5; out.attack.value = .004; out.release.value = .16; this.master = C.createGain(); this.master.gain.value = 0; out.connect(this.master).connect(C.destination); this.master.gain.linearRampToValueAtTime(this.vol, C.currentTime + .8);
    // small metal cabin
    const ir = C.createBuffer(2, C.sampleRate * .16, C.sampleRate); for (let c = 0; c < 2; c++) { const d = ir.getChannelData(c); for (let i = 0; i < d.length; i++) d[i] = (Math.random() * 2 - 1) * Math.exp(-i / d.length * 7); } const rv = this.rv = C.createConvolver(); rv.buffer = ir; const rg = C.createGain(); rg.gain.value = .28; rv.connect(rg).connect(out);
    const bus = this.bus = C.createGain(); bus.connect(out); bus.connect(rv);
    // engine: unequal-header flat four, one loop per rev band, on and off throttle
    this.eng = [1300, 2300, 3400, 4600, 5900, 7200].map(r => { const b = this.engineLoop(r), s = C.createBufferSource(); s.buffer = b; s.loop = true; const g = C.createGain(); g.gain.value = 0; s.connect(g); s.start(); return { r, s, g }; });
    this.elp = C.createBiquadFilter(); this.elp.type = 'lowpass'; this.elp.frequency.value = 900; this.elp.Q.value = .5; const sh = C.createWaveShaper(), cv = new Float32Array(1024); for (let i = 0; i < 1024; i++) cv[i] = Math.tanh((i / 511.5 - 1) * 2.1); sh.curve = cv; this.eg = C.createGain(); this.eg.gain.value = 0; this.eng.forEach(e => e.g.connect(this.elp)); this.elp.connect(sh).connect(this.eg).connect(bus);
    // straight-cut gears
    this.wh = [1, 2.02, 3.01].map((k, i) => { const o = C.createOscillator(), g = C.createGain(); o.type = i ? 'sine' : 'triangle'; g.gain.value = 0; o.connect(g).connect(bus); o.start(); return { o, g, k }; });
    const nb = this.nb = this.noiseBuf(3), loop = (type, f, Q, pan) => { const s = C.createBufferSource(); s.buffer = nb; s.loop = true; const l = C.createBiquadFilter(); l.type = type; l.frequency.value = f; l.Q.value = Q; const g = C.createGain(); g.gain.value = 0; s.connect(l).connect(g); if (pan != null && C.createStereoPanner) { const p = C.createStereoPanner(); p.pan.value = pan; g.connect(p).connect(bus); } else g.connect(bus); s.start(0, Math.random() * 2); return { f: l, g }; };
    this.L = { rainL: loop('bandpass', 2600, .4, -.5), rainR: loop('bandpass', 3100, .4, .5), roof: loop('lowpass', 420, .3), road: loop('lowpass', 180, .5), wet: loop('bandpass', 1900, .5), wind: loop('bandpass', 620, .6), skid: loop('bandpass', 1150, 1.6), grit: loop('bandpass', 3600, .8), wipe: loop('bandpass', 1500, 2.2, .1), turbo: loop('bandpass', 7000, 9) };
    // droplet ticks on glass
    this.ticks = Array.from({ length: 8 }, (_, k) => { const n = C.sampleRate * .03 | 0, b = C.createBuffer(1, n, C.sampleRate), d = b.getChannelData(0), f = 1500 + k * 420; for (let i = 0; i < n; i++) { const t = i / C.sampleRate; d[i] = (Math.sin(6.283 * f * t * (1 + t * 6)) * .6 + (Math.random() * 2 - 1) * .5) * Math.exp(-t * (240 + k * 30)); } return b; });
    this.on = true;
    try { const [a, t] = await Promise.all([fetch(voiceUrl).then(r => r.arrayBuffer()), fetch(tabUrl).then(r => r.json())]); this.vb = await C.decodeAudioData(a); this.vt = t; } catch (e) { console.warn('no co-driver voice', e); }
  }
  noiseBuf(sec) { const C = this.ctx, b = C.createBuffer(1, C.sampleRate * sec, C.sampleRate), d = b.getChannelData(0); for (let i = 0; i < d.length; i++) d[i] = Math.random() * 2 - 1; return b; }
  engineLoop(rpm) {
    const sr = this.ctx.sampleRate, cyc = 120 / rpm, nc = Math.max(6, Math.round(.55 / cyc)), n = Math.round(cyc * nc * sr), d = new Float32Array(n), amp = [1, .74, .93, .68], ph = [0, .262, .5, .738];
    const modes = [[74, 30, 1], [148, 42, .8], [262, 70, .55], [510, 130, .34], [940, 230, .2], [1900, 420, .11]].map(([f, dc, a]) => [f * (1 + rpm / 30000), dc * (.6 + rpm / 6000), a]);
    for (let c = 0; c < nc; c++) for (let k = 0; k < 4; k++) { const t0 = (c + ph[k] + (Math.random() - .5) * .008) * cyc, A = amp[k] * (.88 + Math.random() * .24), i0 = Math.round(t0 * sr), len = Math.min(n, sr * .07 | 0); const r = Math.random; for (let i = 0; i < len; i++) { const t = i / sr; let v = 0; for (const m of modes) v += Math.sin(6.2832 * m[0] * t) * Math.exp(-t * m[1]) * m[2]; v += (r() * 2 - 1) * .32 * Math.exp(-t * 260); d[((i0 + i) % n + n) % n] += v * A * Math.min(1, i / 14); } }
    let m = 0; for (const v of d) m = Math.max(m, Math.abs(v)); const b = this.ctx.createBuffer(1, n, sr), o = b.getChannelData(0); for (let i = 0; i < n; i++) o[i] = d[i] / m * .8; return b;
  }
  burst(type, f, Q, vol, dur, pan, f2) { if (!this.on) return; const C = this.ctx, t = C.currentTime, s = C.createBufferSource(); s.buffer = this.nb; const l = C.createBiquadFilter(); l.type = type; l.frequency.setValueAtTime(f, t); if (f2) l.frequency.exponentialRampToValueAtTime(f2, t + dur); l.Q.value = Q; const g = C.createGain(); g.gain.setValueAtTime(0, t); g.gain.linearRampToValueAtTime(vol, t + .004); g.gain.exponentialRampToValueAtTime(.0004, t + dur); s.connect(l).connect(g); let e = g; if (pan && C.createStereoPanner) { e = C.createStereoPanner(); e.pan.value = clamp(pan, -1, 1); g.connect(e); } e.connect(this.bus); s.start(t, Math.random() * 2, dur + .05); }
  thud(f, vol, dur) { if (!this.on) return; const C = this.ctx, t = C.currentTime, o = C.createOscillator(), g = C.createGain(); o.frequency.setValueAtTime(f, t); o.frequency.exponentialRampToValueAtTime(f * .45, t + dur); g.gain.setValueAtTime(vol, t); g.gain.exponentialRampToValueAtTime(.0005, t + dur); o.connect(g).connect(this.bus); o.start(t); o.stop(t + dur); }
  event(e) {
    this.crash(e); const [k, a, b] = e; if (k === 'up') { this.thud(150, .28, .07); this.burst('bandpass', 1900, 2, .16, .05); if (Math.random() < .5) this.pop(); } else if (k === 'down') { this.thud(170, .2, .06); if (Math.random() < .7) this.pop(); }
    else if (k === 'splash') { const v = clamp(b / 32, .15, 1); this.burst('lowpass', 1500, .4, .55 * v, .42, a * .7, 380); this.burst('highpass', 2400, .4, .3 * v, .5, a * .7); }
    else if (k === 'hit') { const v = clamp(a / 7, .08, 1); this.thud(88, .95 * v, .22); this.burst('lowpass', 900, .6, .8 * v, .16); if (a > 3) this.burst('bandpass', 2700, 1, .4 * v, .45); }
  }
  crash(e) {
    const [k, a, b] = e, R = Math.random, later = (t, f) => setTimeout(f, t);
    if (k === 'crunch') { const v = clamp(a / 9, .12, 1); this.thud(46, 1.1 * v, .5); this.burst('lowpass', 420, .8, 1.1 * v, .5, 0, 120); for (let i = 0; i < 3 + v * 7; i++) later(i * 22 + R() * 60, () => { this.burst('bandpass', 500 + R() * 2600, 5 + R() * 9, .5 * v, .10 + R() * .22, (R() - .5)); if (R() < .4) this.thud(110 + R() * 160, .35 * v, .12); }); }
    else if (k === 'glass') { this.burst('highpass', 3800, .6, .5, .20); for (let i = 0; i < 16; i++) later(20 + i * 26 + R() * 70, () => this.burst('bandpass', 3800 + R() * 5200, 16, .30 * (1 - i / 20), .09, (R() - .5) * 1.4)); }
    else if (k === 'snap') { this.burst('highpass', 1500, .7, .9, .07); this.thud(140, .9, .10); for (let i = 0; i < 7; i++) later(R() * 420, () => { this.burst('bandpass', 900 + R() * 1800, 3, .45, .05); }); later(500, () => this.burst('bandpass', 1300, .5, .22, 1.3, 0, 500)); }
    else if (k === 'thud') { const v = clamp(a * b / 1600, .05, .9); this.thud(38, v, .4); this.burst('lowpass', 700, .5, v * .7, .4, 0, 200); }
    else if (k === 'part') { this.burst('bandpass', 1900, 7, .4, .3, 0, 700); this.thud(190, .4, .12); }
    else if (k === 'burst') { this.burst('lowpass', 2600, .5, 1, .18, 0, 200); this.thud(70, .8, .2); }
    else if (k === 'post') { this.thud(150, .7, .09); this.burst('bandpass', 1400, 2, .5, .08); }
    else if (k === 'spark' && R() < .3) this.burst('bandpass', 2600 + R() * 2200, 6, .10, .09);
    else if (k === 'dead') { this.thud(60, .8, .5); this.burst('highpass', 5200, .7, .22, 2.4, 0, 2500); }
  }
  pop() { for (let i = 0; i < 1 + Math.random() * 3; i++) setTimeout(() => { this.burst('lowpass', 1300, .8, .34, .055); this.thud(120, .22, .05); }, i * 55 + Math.random() * 40); }
  update(dt, st) { // st: rpm gas boost speed omega rain water(ev) slip grit wet jolt
    if (!this.on) return; const t = this.ctx.currentTime, set = (p, v, k = .04) => p.setTargetAtTime(v, t, k), L = this.L, r = st.rpm, sp = st.speed, E = this.eng;
    E.forEach((e, i) => { const lo = i ? E[i - 1].r : 0, hi = i < E.length - 1 ? E[i + 1].r : 1e5; let g = r < e.r ? clamp((r - lo) / (e.r - lo), 0, 1) : clamp((hi - r) / (hi - e.r), 0, 1); if (!i && r < e.r) g = 1; set(e.g.gain, Math.sqrt(g) * (st.cut ? .25 : 1), .015); set(e.s.playbackRate, clamp(r / e.r, .4, 1.9), .012); });
    set(this.elp.frequency, 380 + st.gas * 2600 + r * .34, .05); set(this.eg.gain, (.20 + .26 * st.gas) * (.7 + r / 16000), .04);
    this.wh.forEach((w, i) => { set(w.o.frequency, clamp(st.omega * 5.9 * w.k, 20, 9000), .02); set(w.g.gain, (i ? .006 : .016) * sstep(3, 22, sp) * (.45 + .55 * st.gas), .06); });
    set(L.turbo.f.frequency, 4200 + st.boost * 5200, .08); set(L.turbo.g.gain, st.boost * .030, .08); if (this.pb > .55 && st.gas < .1 && !this.bov) { this.bov = 1; this.burst('bandpass', 3600, 1.2, .20, .30, 0, 1300); } if (st.gas > .3) { this.bov = 0; } this.pb = st.boost;
    const rn = st.rain * (1 + sp * .022); set(L.rainL.g.gain, .075 * rn, .2); set(L.rainR.g.gain, .075 * rn, .2); set(L.roof.g.gain, .20 * rn, .2);
    set(L.road.g.gain, .75 * sstep(1, 34, sp), .08); set(L.road.f.frequency, 110 + sp * 7, .1); set(L.wet.g.gain, .15 * sstep(4, 36, sp) * st.wet, .1); set(L.wind.g.gain, .11 * (sp / 45) ** 2, .1); set(L.wind.f.frequency, 420 + sp * 13, .1);
    set(L.skid.g.gain, clamp(st.slip, 0, 1) * .20 * sstep(2, 9, sp), .05); set(L.skid.f.frequency, 800 + sp * 14, .1); set(L.grit.g.gain, st.grit * .30 * sstep(1, 18, sp), .04);
    const w = st.water; if (w) { set(L.wipe.g.gain, clamp(w.rate / 5, 0, 1) * .045, .02); set(L.wipe.f.frequency, 900 + w.rate * 170, .03); if (w.turn) { this.thud(62, .16, .09); this.burst('bandpass', 500, 1.5, .10, .05, .2); }
      // the ticks you hear are drops that just landed on the glass
      const n = Math.min(4, (w.big > 3 ? 3 : w.big) + (Math.random() < w.drops * .05 ? 1 : 0)); for (let i = 0; i < n; i++) { const s = this.ctx.createBufferSource(); s.buffer = this.ticks[Math.random() * 8 | 0]; s.playbackRate.value = .55 + Math.random() * .8; const g = this.ctx.createGain(); g.gain.value = .03 + Math.random() * .07; s.connect(g).connect(this.bus); s.start(t + Math.random() * .016); } }
    if (st.jolt > 5 && Math.random() < .5) { this.burst('bandpass', 700 + Math.random() * 1500, 3, Math.min(.16, st.jolt * .008), .05); if (st.jolt > 11) this.thud(75, .3, .1); }
    if (this.q.length && t >= this.busy && this.vb) { const k = this.q.shift(); if (typeof k === 'number') this.busy = t + k; else { const [o, d] = this.vt[k], s = this.ctx.createBufferSource(), g = this.ctx.createGain(); s.buffer = this.vb; g.gain.value = 1.15; s.connect(g).connect(this.out); s.start(t, o, d); this.busy = t + d * .97; } }
  }
  say(...k) { if (this.on && this.vb) this.q.push(...k); }
  shut() { this.q.length = 0; }
  pause(p) { if (this.ctx) p ? this.ctx.suspend() : this.ctx.resume(); }
}
root.Sound = Sound;
})(window);
