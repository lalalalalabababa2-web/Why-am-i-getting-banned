// Bit: runs the transformers from tiny_qa.py in plain JavaScript, either size.
// Works in a browser (window.Bit) and in Node (module.exports) for testing.
(function (root) {
  const CHARS = "\n |abcdefghijklmnopqrstuvwxyz0123456789'.,!?+-*=";
  const V = 48;
  // Same numbers as SIZES in tiny_qa.py.
  const SIZES = {
    '100k': { params: 100000, D: 48, L: 4, H: 136, HEADS: 4, CTX: 130, MAX_Q: 64, MAX_A: 64, untied: false },
    '1m': { params: 1000000, D: 96, L: 8, H: 428, HEADS: 3, CTX: 291, MAX_Q: 128, MAX_A: 160, untied: true },
  };
  const STOI = Object.create(null);
  for (let i = 0; i < V; i++) STOI[CHARS[i]] = i;

  // Same clean-up as clean() in tiny_qa.py.
  function clean(q, maxQ = 64) {
    q = String(q).toLowerCase().replace(/’/g, "'").replace(/×/g, '*');
    q = Array.from(q, c => (c in STOI && c !== '|' && c !== '\n') ? c : ' ').join('');
    q = q.replace(/(\d)\s*([+\-*x=])\s*(?=\d)/g, '$1 $2 ');
    q = q.trim().split(/\s+/).join(' ');
    q = q.replace(/[\s?.!=]+$/, '');
    return q.slice(0, maxQ);
  }

  // Same order as export() in tiny_qa.py. Linear weights are [out][in], row-major.
  function unpack(buf, C) {
    const f = new Float32Array(buf);
    if (f.length !== C.params) throw new Error('expected ' + C.params + ' weights, got ' + f.length);
    const { D, H } = C;
    let o = 0;
    const take = n => { const a = f.subarray(o, o + n); o += n; return a; };
    const w = { tok: take(V * D), pos: take(C.CTX * D), blocks: [] };
    for (let l = 0; l < C.L; l++) {
      w.blocks.push({
        ln1w: take(D), ln1b: take(D), qkvW: take(3 * D * D), qkvB: take(3 * D),
        projW: take(D * D), projB: take(D), ln2w: take(D), ln2b: take(D),
        fcW: take(H * D), fcB: take(H), outW: take(D * H), outB: take(D),
      });
    }
    w.lnfw = take(D); w.lnfb = take(D);
    w.head = C.untied ? take(V * D) : w.tok;   // the 100k model reuses its letter table as output
    return w;
  }

  const gelu = x => 0.5 * x * (1 + Math.tanh(0.7978845608028654 * (x + 0.044715 * x * x * x)));

  function create(buf, size = '100k') {
    const C = SIZES[size];
    const { D, L, H, HEADS, CTX, MAX_Q, MAX_A } = C, HD = D / HEADS;
    const w = unpack(buf, C);

    function layerNorm(x, g, b) {
      let m = 0, v = 0;
      for (let i = 0; i < D; i++) m += x[i];
      m /= D;
      for (let i = 0; i < D; i++) v += (x[i] - m) ** 2;
      const s = 1 / Math.sqrt(v / D + 1e-5), y = new Float64Array(D);
      for (let i = 0; i < D; i++) y[i] = (x[i] - m) * s * g[i] + b[i];
      return y;
    }

    function linear(x, W, B, nin, nout) {
      const y = new Float64Array(nout);
      for (let o = 0; o < nout; o++) {
        let s = B ? B[o] : 0;
        const r = o * nin;
        for (let i = 0; i < nin; i++) s += W[r + i] * x[i];
        y[o] = s;
      }
      return y;
    }

    // Feed one character at position t, keeping each layer's keys and values for later ones.
    function feed(cache, id, t) {
      const x = new Float64Array(D);
      for (let i = 0; i < D; i++) x[i] = w.tok[id * D + i] + w.pos[t * D + i];
      const acts = [];
      for (let l = 0; l < L; l++) {
        const b = w.blocks[l], c = cache[l];
        const qkv = linear(layerNorm(x, b.ln1w, b.ln1b), b.qkvW, b.qkvB, D, 3 * D);
        c.k.push(qkv.slice(D, 2 * D));
        c.v.push(qkv.slice(2 * D));
        const y = new Float64Array(D), n = c.k.length, sc = new Float64Array(n);
        for (let h = 0; h < HEADS; h++) {
          const off = h * HD;
          let mx = -Infinity;
          for (let s = 0; s < n; s++) {
            let d = 0;
            for (let j = 0; j < HD; j++) d += qkv[off + j] * c.k[s][off + j];
            sc[s] = d / Math.sqrt(HD);
            if (sc[s] > mx) mx = sc[s];
          }
          let z = 0;
          for (let s = 0; s < n; s++) { sc[s] = Math.exp(sc[s] - mx); z += sc[s]; }
          for (let s = 0; s < n; s++) {
            const p = sc[s] / z;
            for (let j = 0; j < HD; j++) y[off + j] += p * c.v[s][off + j];
          }
        }
        const a = linear(y, b.projW, b.projB, D, D);
        for (let i = 0; i < D; i++) x[i] += a[i];
        const hid = linear(layerNorm(x, b.ln2w, b.ln2b), b.fcW, b.fcB, D, H);
        for (let i = 0; i < H; i++) hid[i] = gelu(hid[i]);
        const m = linear(hid, b.outW, b.outB, H, D);
        for (let i = 0; i < D; i++) x[i] += m[i];
        acts.push(hid);
      }
      return { x, acts };
    }

    function probs(x) {
      const lg = linear(layerNorm(x, w.lnfw, w.lnfb), w.head, null, D, V);
      let mx = -Infinity, z = 0;
      for (let v = 0; v < V; v++) if (lg[v] > mx) mx = lg[v];
      for (let v = 0; v < V; v++) { lg[v] = Math.exp(lg[v] - mx); z += lg[v]; }
      for (let v = 0; v < V; v++) lg[v] /= z;
      return lg;
    }

    // Greedy answer, plus how sure it was of each character and what its neurons did.
    function answer(question) {
      const q = clean(question, MAX_Q);
      const cache = Array.from({ length: L }, () => ({ k: [], v: [] }));
      const ids = Array.from(q + '|', c => STOI[c]);
      let out = null, t = 0;
      for (const id of ids) out = feed(cache, id, t++);
      let text = '';
      const sure = [], trace = [];
      for (let n = 0; n < MAX_A && t < CTX; n++) {
        const p = probs(out.x);
        let best = 0;
        for (let v = 1; v < V; v++) if (p[v] > p[best]) best = v;
        trace.push(out.acts);
        if (CHARS[best] === '\n') break;
        text += CHARS[best];
        sure.push(p[best]);
        out = feed(cache, best, t++);
      }
      return { question: q, text, sure, confidence: sure.length ? Math.min(...sure) : 0, trace };
    }

    return { answer, clean: q => clean(q, MAX_Q), config: C };
  }

  const api = { create, clean, CHARS, SIZES };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.Bit = api;
})(typeof window !== 'undefined' ? window : globalThis);
