const U = f => new URL(f, import.meta.url).href;
export class Sound {
  constructor() { this.q = []; this.busy = 0; this.h = []; }
  async start() {
    if (this.ctx) { this.ctx.resume(); return; }
    const C = this.ctx = new (window.AudioContext || window.webkitAudioContext)({ latencyHint: 'interactive' }); C.resume(); this.out = C.createGain(); this.out.gain.value = .9; this.out.connect(C.destination);
    try { const [wasm] = await Promise.all([fetch(U('pkg/synth.wasm')).then(r => r.arrayBuffer()), C.audioWorklet.addModule(U('worklet.js'))]); this.n = new AudioWorkletNode(C, 'blackwater', { numberOfInputs: 0, outputChannelCount: [2], processorOptions: { wasm } }); this.n.connect(this.out); } catch (e) { console.warn('no engine sound', e); }
    try { const [a, t] = await Promise.all([fetch(U('assets/voice.mp3')).then(r => r.arrayBuffer()), fetch(U('assets/voice.json')).then(r => r.json())]); this.vb = await C.decodeAudioData(a); this.vt = t; } catch (e) { console.warn('no co-driver', e); }
  }
  hit(k, a, d) { if (this.h.length < 24) this.h.push([k, a, d]); }
  // h: numbers from the game, see hud() in app.rs
  frame(h, quiet, slow, gas) {
    if (this.n) { const p = [h[12] ? Math.max(0, (this.r = (this.r ?? h[2]) * .96)) : (this.r = h[2]), Math.max(h[29], gas), h[20], h[21], h[0] / 3.6 * h[16], h[15], h[18] > .05 ? 1 : 0, h[14], h[18], h[19], h[23], h[28], h[24], h[22], h[27] > .3 || h[33] == 4 ? 1 : 0, h[12] ? .1 : .3 + .7 * h[11], h[44] ?? 0]; if (quiet) { p[1] *= .3; } if (slow < 1) { p[0] *= .45 + .55 * slow; p[4] *= slow; } this.n.port.postMessage({ p, h: this.h }); } this.h = [];
    if (this.q.length && this.vb && this.ctx.currentTime >= this.busy) { const k = this.q.shift(), v = this.vt[k]; if (v) { const s = this.ctx.createBufferSource(), g = this.ctx.createGain(); s.buffer = this.vb; g.gain.value = 1.25; s.connect(g).connect(this.ctx.destination); s.start(0, v[0], v[1]); this.busy = this.ctx.currentTime + v[1] * .97; } }
  }
  say(...k) { if (this.vb && this.ctx.state === 'running') this.q.push(...k); }
  shut() { this.q.length = 0; }
  pause(p) { if (this.ctx) p ? this.ctx.suspend() : this.ctx.resume(); }
}
