// runs the Rust synth on the audio thread, 128 samples at a time
class S extends AudioWorkletProcessor {
  constructor(o) { super(); this.ok = false; const m = new WebAssembly.Instance(new WebAssembly.Module(o.processorOptions.wasm), {}); this.x = m.exports; this.x.init(sampleRate); this.ok = true;
    this.port.onmessage = e => { const d = e.data; if (d.p) for (let i = 0; i < d.p.length; i++) this.x.set(i, d.p[i]); if (d.h) for (const [k, a, r] of d.h) this.x.hit(k, a, r); }; }
  process(_, out) { if (!this.ok) return true; this.x.render(); const o = out[0], f = new Float32Array(this.x.memory.buffer, this.x.ptr(), 256), n = Math.min(128, o[0].length); o[0].set(f.subarray(0, n)); if (o[1]) o[1].set(f.subarray(128, 128 + n)); return true; }
}
registerProcessor('blackwater', S);
