// three.js r160 renderer. Passes each frame:
//   1 mirrored trees + sky (low res)      -> what the wet road reflects
//   2 world, 4x MSAA, linear half float   -> scene
//   3 motion blur from depth reprojection -> blur (with mips, for refraction and haze)
//   4 water on the windscreen             -> two small targets, wiped by the real blade position
//   5 screen: graded world, glass, cockpit
(function (root) {
'use strict';
const { clamp, sstep, HW, DS } = Track, V3 = THREE.Vector3, CH = 60;     // centreline samples per chunk (120 m)

const COMMON = `
precision highp float;
uniform vec3 uCam, uFog, uSun; uniform float uFogD, uTime, uWet; uniform sampler2D uNoise; uniform vec2 uRes;
float N(vec2 p){ return texture2D(uNoise, p + .5/256.).r; }
vec3 lin(vec3 c){ return c*c*(c*.305306+.682171)+c*.012523; }
vec3 fogIt(vec3 c, vec3 wp){ vec3 d=wp-uCam; float l=length(d); float dens=uFogD*(.55+.9*N(wp.xz/310.+uTime*.0012))*exp(-max(0.,wp.y-uCam.y)*.022); return mix(c,uFog,1.-exp(-pow(l*dens,1.2))); }
`;
const GRADE = `
uniform float uExp, uGrain;
vec3 grade(vec3 c, vec2 uv, float t){
  c*=uExp; vec2 q=uv-.5; c*=1.-dot(q,q)*.62;
  c=max(vec3(0.),c-.004); c=pow(c*1.04,vec3(1.13)); c=(c*(c*2.4+.045))/(c*(c*2.1+.60)+.095);
  float l=dot(c,vec3(.25,.65,.10)); c=mix(vec3(l),c,.86); c=mix(c*vec3(.95,1.0,1.045),c*vec3(1.02,1.0,.975),smoothstep(.1,.7,l));
  c=pow(clamp(c,0.,1.),vec3(1./2.2)); float g=fract(sin(dot(floor(gl_FragCoord.xy*.75)+fract(t)*61.7,vec2(12.9898,78.233)))*43758.5453)-.5;
  return c+g*uGrain*(1.-l*.6);
}`;

// headlamps of the car, as light falling on whatever stands in front of it
const LAMP = `
uniform vec4 uCar; uniform float uCarY,uLamp;
vec2 carL(vec3 w){ vec2 d=w.xz-uCar.xy; return vec2(dot(d,vec2(-uCar.w,uCar.z)),dot(d,uCar.zw)); }
vec3 lamp(vec3 w){ vec2 l=carL(w); float f=l.y-1.7; if(f<0.) return vec3(0.); float k=abs(l.x)/(1.1+f*.34); return vec3(1.,.92,.76)*uLamp*smoothstep(.2,3.5,f)*exp(-f/24.)*exp(-k*k)*exp(-max(0.,w.y-uCarY-.9)*.55); }
`;
const CRACK = `
uniform float uCrk;
float crack(vec2 p){ vec2 c=vec2(.22,.0); vec2 q=p-c; q.y-=1.55; float r=length(q)+.02, a=atan(q.y,q.x); vec2 g=vec2(a*3.2+N(vec2(r*.1,.4))*1.2,log(r)*3.1), i=floor(g), f=fract(g); float m1=9., m2=9.; for(int y=-1;y<2;y++) for(int x=-1;x<2;x++){ vec2 o=vec2(x,y), h=fract(sin(vec2(dot(i+o,vec2(127.1,311.7)),dot(i+o,vec2(269.5,183.3))))*43758.5); float d=length(o+h-f); if(d<m1){ m2=m1; m1=d; } else if(d<m2) m2=d; }
  float w=.022+.0009/r; return clamp(smoothstep(w*2.2,w*.6,m2-m1)*(.55+.3/(1.+r*3.))+.5*smoothstep(.12,.02,r),0.,1.); }
`;
const KEEPA = { blending: THREE.CustomBlending, blendEquation: THREE.AddEquation, blendSrc: THREE.SrcAlphaFactor, blendDst: THREE.OneMinusSrcAlphaFactor, blendSrcAlpha: THREE.ZeroFactor, blendDstAlpha: THREE.OneFactor }; // alpha 0 marks the car, so the motion blur leaves it sharp
function loadTex(R, url, o = {}) {
  return new Promise((ok, no) => { const im = new Image(); im.onload = () => { const t = new THREE.Texture(im); t.flipY = o.flipY || false; if (o.rep) t.wrapS = t.wrapT = THREE.RepeatWrapping; if (o.repS) t.wrapS = THREE.RepeatWrapping; t.anisotropy = Math.min(o.an || 1, R.capabilities.getMaxAnisotropy()); t.premultiplyAlpha = false; t.minFilter = THREE.LinearMipmapLinearFilter; t.needsUpdate = true; ok(t); }; im.onerror = () => no(new Error('image ' + url.slice(0, 80))); im.src = url; });
}
function binGeo(buf) {
  const h = new Uint32Array(buf, 0, 2), nv = h[0], ni = h[1]; let o = 8; const g = new THREE.BufferGeometry(), at = (n, A, k, norm) => { const a = new A(buf, o, nv * k); o += a.byteLength; g.setAttribute(n, new THREE.BufferAttribute(a, k, norm)); };
  at('position', Float32Array, 3); at('uv', Float32Array, 2); g.setIndex(new THREE.BufferAttribute(new Uint32Array(buf, o, ni), 1)); o += ni * 4; at('normal', Int8Array, 4, true); at('spec', Uint8Array, 4, true); return g;
}

class View {
  constructor(canvas) {
    const R = this.R = new THREE.WebGLRenderer({ canvas, antialias: true, powerPreference: 'high-performance', alpha: false, stencil: false });
    R.outputColorSpace = THREE.LinearSRGBColorSpace; R.autoClear = false; R.info.autoReset = true; R.sortObjects = true;
    this.scale = .8; this.prevVP = new THREE.Matrix4(); this.first = 2;
    this.cam = new THREE.PerspectiveCamera(50, 2, .3, 1400); this.cam.matrixAutoUpdate = false; this.cam.matrixWorldAutoUpdate = false;
    this.mir = new THREE.PerspectiveCamera(); this.mir.matrixAutoUpdate = false; this.mir.matrixWorldAutoUpdate = false;
    this.ck = new THREE.PerspectiveCamera(50, 2, .03, 12); this.ortho = new THREE.OrthographicCamera(-1, 1, 1, -1, 0, 1);
    this.u = { uCam: { value: new V3() }, uFog: { value: new V3(.5, .54, .57) }, uSun: { value: new V3(1, 1, 1) }, uFogD: { value: .0035 }, uTime: { value: 0 }, uWet: { value: 1 }, uNoise: { value: null }, uRes: { value: new THREE.Vector2(1, 1) }, uRefl: { value: null }, uRain: { value: .6 }, uExp: { value: 1.5 }, uGrain: { value: .045 }, uSky: { value: null }, uSkyT: { value: new V3(1, 1, 1) }, uCar: { value: new THREE.Vector4(0, 0, 0, 1) }, uCarY: { value: 0 }, uLamp: { value: 0 }, uMir: { value: 0 } }; this.crk = { value: 0 };
  }
  async load(asset, tick) {
    const R = this.R, names = [['trees', 'trees.webp', { an: 2 }], ['low', 'low.webp', { an: 2 }], ['tar', 'tar_d.jpg', { rep: 1, an: 8 }], ['tarN', 'tar_n.jpg', { rep: 1, an: 4 }], ['gravel', 'gravel_d.jpg', { rep: 1, an: 4 }], ['gravelN', 'gravel_n.jpg', { rep: 1, an: 2 }], ['grass', 'grass_d.jpg', { rep: 1, an: 4 }], ['floor', 'floor_d.jpg', { rep: 1, an: 4 }], ['sky', 'sky.jpg', { repS: 1 }], ['twigs', 'twigs.webp', { an: 2 }], ['bark', 'bark.jpg', { rep: 1, an: 4 }], ['ck_static', 'ck_static.jpg', { an: 4 }], ['ck_wheel', 'ck_wheel.jpg', { an: 4 }], ['ck_armR', 'ck_armR.jpg', {}], ['ck_armL', 'ck_armL.jpg', {}], ['ck_wiper', 'ck_wiper.jpg', {}]];
    this.tx = {}; this.geo = {};
    const bins = ['static', 'wheel', 'armR', 'armL', 'wiper', 'screen'];
    await Promise.all([...names.map(async ([k, f, o]) => { this.tx[k] = await loadTex(R, asset(f), o); tick(); }),
      ...bins.map(async b => { this.geo[b] = binGeo(await (await fetch(asset('ck_' + b + '.bin'))).arrayBuffer()); tick(); }),
      this.loadOut(asset, tick), (async () => { this.meta = await (await fetch(asset('ck_meta.json'))).json(); tick(); })()]);
    this.u.uSky.value = this.tx.sky;
  }

  // ---------- world ----------
  buildWorld(T) {
    this.T = T; const u = this.u, S = this.scene = new THREE.Scene(); S.matrixWorldAutoUpdate = false;
    const nt = new THREE.DataTexture(T.TAB, T.NN, T.NN, THREE.RedFormat); nt.wrapS = nt.wrapT = THREE.RepeatWrapping; nt.minFilter = THREE.LinearMipmapLinearFilter; nt.magFilter = THREE.LinearFilter; nt.generateMipmaps = true; nt.unpackAlignment = 1; nt.needsUpdate = true; u.uNoise.value = nt;
    this.chunks = []; this.posts = []; const nC = Math.ceil((T.N - 1) / CH); this.nC = nC;
    const tm = this.terrainMat(), trm = this.plantMat(this.tx.trees, T.TREES, 1), lwm = this.plantMat(this.tx.low, T.LOW, 0), pm = this.propMat();
    const split = list => { const a = Array.from({ length: nC }, () => []); list.forEach(o => a[clamp(o.s / (CH * DS) | 0, 0, nC - 1)].push(o)); return a; }, tr = split(T.trees), lo = split(T.low); tr.forEach((a, c) => a.forEach((o, i) => { o.ch = c; o.ix = i; }));
    for (let c = 0; c < nC; c++) {
      const add = (g, m, l) => { const o = new THREE.Mesh(g, m); o.frustumCulled = false; o.matrixAutoUpdate = false; o.layers.set(0); if (l) o.layers.enable(1); S.add(o); return o; };
      const mid = T.at((c + .5) * CH * DS, {});
      this.chunks.push({ x: mid.x, z: mid.z, terrain: add(this.terrainGeo(c), tm), trees: add(this.plantGeo(tr[c]), trm, 1), low: add(this.plantGeo(lo[c]), lwm), props: add(this.propGeo(c), pm) });
    }
    const sky = new THREE.Mesh(new THREE.SphereGeometry(10, 48, 24), new THREE.ShaderMaterial({ uniforms: u, side: THREE.BackSide, depthWrite: false, depthTest: true, vertexShader: `varying vec3 vD; void main(){ vD=position; vec4 p=projectionMatrix*vec4(mat3(viewMatrix)*position,1.); gl_Position=p.xyww; }`, fragmentShader: COMMON + `uniform sampler2D uSky; uniform vec3 uSkyT; varying vec3 vD;
      float ridge(float a,float k,float b,float h){ return b+h*N(vec2(a*k,.13*k))+.0065*N(vec2(a*k*17.,.7))+.004*N(vec2(a*k*53.,.3)); }
      void main(){ vec3 d=normalize(vD); float a=atan(d.x,-d.z)/6.28318, e=max(d.y,.004);
        vec3 c=lin(texture2D(uSky,vec2(a+.5,(.5-asin(clamp(e,0.,1.))/3.14159)*2.*.98)).rgb)*1.75*uSkyT;
        c=mix(uFog,c,smoothstep(.0,.34,e)*.92);
        float s=d.y/max(.2,length(d.xz)), mist=N(vec2(a*5.+uTime*.0006,d.y*3.)), far=clamp(uFogD*90.,.25,1.);
        float r1=ridge(a,3.,.015,.15); c=mix(c,mix(vec3(.105,.135,.145),uFog,clamp(.62*far+.55+mist*.35-s*1.2,0.,1.)),smoothstep(.0025,-.0025,s-r1));
        float r2=ridge(a+.31,5.,-.012,.098); c=mix(c,mix(vec3(.05,.07,.065),uFog,clamp(.45*far+.38+mist*.42-s*2.2,0.,1.)),smoothstep(.002,-.002,s-r2));
        if(d.y<0.) c=mix(c,uFog,.55); gl_FragColor=vec4(c,1.); }` }));
    sky.frustumCulled = false; sky.layers.set(0); sky.layers.enable(1); sky.renderOrder = 900; this.sky = sky; S.add(sky);
    S.add(this.rain = this.rainMesh()); S.updateMatrixWorld(true);
    // openness of the canopy over the road, drives cabin light and engine echo
    this.open = s => 1 - .5 * (T.forest(s, 1) + T.forest(s, -1));
  }
  terrainGeo(c) {
    const T = this.T, D = [-110, -72, -48, -33, -23, -16, -11.5, -8.4, -6.6, -5.5, -4.6, -3.9, -HW - .3, -HW, -2.1, -1.15, -.55, 0, .55, 1.15, 2.1, HW, HW + .3, 3.9, 4.6, 5.5, 6.6, 8.4, 11.5, 16, 23, 33, 48, 72, 110], nd = D.length, a = c * CH, b = Math.min(T.N - 1, a + CH), n = b - a + 1;
    const P = new Float32Array(n * nd * 3), Q = new Float32Array(n * nd * 4), No = new Float32Array(n * nd * 3), I = new Uint16Array((n - 1) * (nd - 1) * 6), q = { i: 0 }; let k = 0;
    for (let i = 0; i < n; i++) {
      const g = a + i, s = g * DS, ch = Math.cos(T.H[g]), sh = Math.sin(T.H[g]), kp = T.kap[g], fr = T.forest(s, 1), fl = T.forest(s, -1);
      for (let j = 0; j < nd; j++, k++) {
        let d = D[j]; if (kp * d > .85) d = .85 / kp; const x = T.X[g] + ch * d, z = T.Z[g] + sh * d; q.i = g; T.project(x, z, q);
        const pd = Math.abs(q.d) < Math.abs(d) - 1 ? q.d : d, ps = pd === d ? s : q.s, h = T.height(x, z, ps, pd), e = .5;
        const hx = T.height(x + ch * e, z + sh * e, ps, pd + e) - h, hz = T.height(x + sh * e, z - ch * e, ps + e, pd) - h;
        let gx = (hx * ch + hz * sh) / e, gz = (hx * sh - hz * ch) / e; const l = 1 / Math.hypot(gx, 1, gz);
        P[k * 3] = x; P[k * 3 + 1] = h; P[k * 3 + 2] = z; No[k * 3] = -gx * l; No[k * 3 + 1] = l; No[k * 3 + 2] = -gz * l;
        const F = d > 0 ? fr : fl, ae = Math.abs(d); Q[k * 4] = s; Q[k * 4 + 1] = pd; Q[k * 4 + 2] = F * sstep(3, 11, ae) + (fr + fl) * .22 * (1 - sstep(2, 9, ae)); Q[k * 4 + 3] = F;
      }
    }
    k = 0; for (let i = 0; i < n - 1; i++) for (let j = 0; j < nd - 1; j++) { const p = i * nd + j; I[k++] = p; I[k++] = p + 1; I[k++] = p + nd; I[k++] = p + 1; I[k++] = p + nd + 1; I[k++] = p + nd; }
    const g = new THREE.BufferGeometry(); g.setAttribute('position', new THREE.BufferAttribute(P, 3)); g.setAttribute('normal', new THREE.BufferAttribute(No, 3)); g.setAttribute('aS', new THREE.BufferAttribute(Q, 4)); g.setIndex(new THREE.BufferAttribute(I, 1)); return g;
  }
  terrainMat() {
    const u = { ...this.u, tTar: { value: this.tx.tar }, tTarN: { value: this.tx.tarN }, tGra: { value: this.tx.gravel }, tGraN: { value: this.tx.gravelN }, tGrs: { value: this.tx.grass }, tFlr: { value: this.tx.floor } };
    return new THREE.ShaderMaterial({ uniforms: u, side: THREE.DoubleSide, vertexShader: `attribute vec4 aS; varying vec4 vS; varying vec3 vW, vN; void main(){ vS=aS; vW=position; vN=normal; gl_Position=projectionMatrix*viewMatrix*vec4(position,1.); }`, fragmentShader: COMMON + `
      ` + LAMP + `uniform sampler2D tTar,tTarN,tGra,tGraN,tGrs,tFlr,uRefl; uniform float uRain; varying vec4 vS; varying vec3 vW, vN;
      float h1(vec2 p){ return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5453); }
      vec2 rings(vec2 p,float t){ vec2 r=vec2(0.); for(int i=0;i<2;i++){ vec2 q=p+float(i)*vec2(3.7,1.9), c=floor(q), f=fract(q)-.5; float h=h1(c+float(i)*7.), k=fract(t*1.25+h); vec2 o=(vec2(h1(c+3.3),h1(c+8.8))-.5)*.55, v=f-o; float l=length(v)+1e-4, w=l-k*.42; r+=v/l*sin(w*85.)*exp(-w*w*900.)*(1.-k)*step(h1(c+floor(t*1.25+h)),uRain); } return r; }
      void main(){
        float s=vS.x,d=vS.y,ad=abs(d); vec3 V=uCam-vW; float dist=length(V); V/=dist; vec3 n=normalize(vN);
        float big=N(vW.xz/57.), med=N(vW.xz/11.), fine=N(vW.xz/2.3);
        vec2 ru=vec2(d,s)/2.7; float px=smoothstep(60.,8.,dist);
        // tarmac: two offset copies so the repeat never shows, patched and stained
        vec3 t1=lin(texture2D(tTar,ru).rgb), t2=lin(texture2D(tTar,ru.yx*vec2(.71,.63)+.37).rgb); vec3 tar=mix(t1,t2,smoothstep(.42,.58,med));
        tar*=.62+.62*big; tar=mix(tar,tar*vec3(1.35,1.2,1.0)+.012,smoothstep(.5,.75,N(vW.xz/31.+.4))*.6); tar*=1.-.22*exp(-pow((ad-.85)/.42,2.));
        // ragged edge: gravel washed onto the tar, then verge
        float er=ad-${HW.toFixed(2)}+(med-.5)*.95+(fine-.5)*.42; float kG=smoothstep(-.42,.06,er), kV=smoothstep(.30,.95,er+(fine-.5)*.5);
        vec3 gra=lin(texture2D(tGra,vW.xz/1.9).rgb)*1.15; vec3 grs=lin(texture2D(tGrs,vW.xz/2.6).rgb); vec3 flo=lin(texture2D(tFlr,vW.xz/3.1).rgb);
        grs=mix(grs*vec3(.33,.40,.21),grs*vec3(.46,.42,.26),smoothstep(.4,.75,big))*(.45+1.1*mix(med,fine,.45)); flo*=vec3(.34,.33,.28);
        vec3 ver=mix(grs,flo,smoothstep(.3,.75,vS.w+(med-.5)*.7));
        vec3 alb=mix(mix(tar,gra,kG),ver,kV);
        float n1=N(vW.xz/23.), pud=smoothstep(.60,.70,n1+exp(-pow((ad-.85)/.55,2.))*.07-max(0.,ad-2.3)*.1)*(1.-kV)*uWet; pud*=smoothstep(.15,.6,pud+(fine-.5)*.5);
        pud=max(pud,smoothstep(.62,.8,n1+.2*(1.-smoothstep(.0,.9,abs(ad-${(HW + 2.1).toFixed(2)}))))*.8*kV*uWet);          // standing water in the ditch
        // everything is soaked: darker, more saturated
        alb*=mix(1.,mix(.50,.58,kG),uWet*(1.-kV*.55)); alb=mix(alb,vec3(.018,.017,.014),pud*.75);
        vec3 nm=mix(texture2D(tTarN,ru).xyz,texture2D(tGraN,vW.xz/1.9).xyz,kG)*2.-1.; float rough=(1.-pud)*mix(1.,1.7,kG);
        vec3 nn=normalize(n+vec3(nm.x,0.,nm.y)*.42*rough*px);
        vec2 rg=dist<26.?rings(vW.xz*3.2,uTime)*smoothstep(26.,9.,dist):vec2(0.);
        float ao=1.-vS.z*.72; vec2 cq=abs(carL(vW))-vec2(.62,1.62); float csd=length(max(cq,0.))+min(max(cq.x,cq.y),0.); float csh=smoothstep(.62,-.42,csd)*smoothstep(1.6,.1,abs(uCarY-vW.y)); ao*=1.-.86*csh; float irr=(.42+.58*nn.y)*ao; vec3 c=alb*(uSun*irr*1.55+lamp(vW)*(1.1+.5*rough));
        // reflection of the mirrored pass, stretched by roughness
        float nv=clamp(dot(nn,V),0.,1.), F=.03+.97*pow(1.-nv,4.); vec2 uv=gl_FragCoord.xy/uRes, off=(nn.xz-n.xz)*vec2(.10,.16)+rg*(.018+.05*pud);
        float gl=mix(mix(.86,.36,kG),1.,pud)*(1.-kV*(1.-pud))*uWet; float st=(1.-pud)*.075+.004; float jit=fract(52.98*fract(dot(gl_FragCoord.xy,vec2(.0671,.00584))));
        vec3 rf=vec3(0.); float lod=mix(3.4,.6,pud); for(int i=0;i<4;i++){ float k=(float(i)+jit)/4.-.35; rf+=min(textureLod(uRefl,uv+off+vec2(0.,k*st),lod).rgb,vec3(1.6)); } rf*=.25;
        c=mix(c,rf,clamp(F*gl,0.,1.)); c+=uSun*.05*pud*max(0.,rg.x+rg.y);
        // splashes of rain on the tar
        if(dist<30.){ vec2 cp=vW.xz*9.; vec2 cc=floor(cp); float ph=uTime*7.+h1(cc)*50.; float on=step(1.-uRain*.10,h1(cc+floor(ph)*1.37)); c+=uSun*on*smoothstep(.24,.05,length(fract(cp)-.5))*(1.-fract(ph))*.16*smoothstep(30.,6.,dist)*(1.-kV); }
        gl_FragColor=vec4(fogIt(c,vW),1.); }` });
  }
  plantGeo(list) {
    const g = new THREE.InstancedBufferGeometry(), n = list.length; g.instanceCount = n;
    g.setAttribute('position', new THREE.BufferAttribute(new Float32Array([-.5, 0, 0, .5, 0, 0, .5, 1, 0, -.5, 1, 0]), 3)); g.setIndex([0, 1, 2, 0, 2, 3]);
    const A = new Float32Array(n * 4), B = new Float32Array(n * 4); list.forEach((o, i) => { A.set([o.x, o.y - .06 - o.h * .012, o.z, o.w], i * 4); B.set([o.h, o.cell, o.tint, o.shade], i * 4); });
    g.setAttribute('iA', new THREE.InstancedBufferAttribute(A, 4)); g.setAttribute('iB', new THREE.InstancedBufferAttribute(B, 4)); const nn = new THREE.InstancedBufferAttribute(new Float32Array(n), 1); nn.setUsage(THREE.DynamicDrawUsage); g.setAttribute('iN', nn); return g;
  }
  plantMat(tex, cells, tree) {
    return new THREE.ShaderMaterial({ uniforms: { ...this.u, tA: { value: tex } }, side: THREE.DoubleSide, alphaToCoverage: true, defines: { TREE: tree }, vertexShader: COMMON + `
      attribute vec4 iA,iB; attribute float iN; uniform float uMir; varying float vF; varying vec2 vU; varying vec3 vW; varying vec4 vT; ` + LAMP + `
      void main(){ vec3 b=iA.xyz; vec2 to=uCam.xz-b.xz; float l=length(to); to/=max(l,.01); vec2 r=vec2(to.y,-to.x); float f=iB.z>.5?-1.:1.;
        vec3 p=b+vec3(r.x,0.,r.y)*position.x*iA.w; float y=position.y; p.y+=y*iB.x;
        float ph=b.x*.13+b.z*.17; float sw=(sin(uTime*1.3+ph)+.5*sin(uTime*3.1+ph*2.3))*y*y; p.xz+=vec2(.8,.6)*sw*(TREE==1?iB.x*.006:.05);
        #if TREE==0
        if(l<1.3) p.y-=9.; vec2 cl=abs(carL(b)); if(abs(b.y-uCarY)<2.) p.y-=y*iB.x*.86*smoothstep(1.35,.75,cl.x)*smoothstep(2.6,1.7,cl.y);
        #endif
        vec2 c=vec2(mod(iB.y,4.),floor(iB.y/4.)); vU=(c+vec2(position.x*f+.5,1.-y)*vec2(.992,.994)+vec2(.004,.003))/vec2(4.,2.); vW=p; vT=vec4(y,iB.yzw); vF=uMir>.5?0.:iN; if(iN>1.5) p.y-=900.; gl_Position=projectionMatrix*viewMatrix*vec4(p,1.); }`, fragmentShader: COMMON + `
      ` + LAMP + `uniform sampler2D tA; varying float vF; varying vec2 vU; varying vec3 vW; varying vec4 vT;
      void main(){ if(vF>0.&&1.-fract(52.98*fract(dot(gl_FragCoord.xy,vec2(.0671,.00584))))<vF) discard; vec4 t=texture2D(tA,vU,-.5); float a=t.a*1.12; a=clamp((a-.46)/max(fwidth(a),.0001)+.5,0.,1.); if(a<.12) discard;
        vec3 c=lin(t.rgb); float l=dot(c,vec3(.3,.6,.1)); float ti=vT.z;
        #if TREE==1
        c*=mix(vec3(.80,.96,.80),vec3(1.14,1.08,.80),ti)*1.55; c*=mix(1.,smoothstep(-.15,.95,vT.x)*.9+.12,vT.w); 
        #else
        if(vT.y>3.5&&vT.y<6.5){ vec3 au=mix(vec3(1.9,1.25,.28),vec3(2.1,.75,.22),fract(ti*7.3)); c=mix(c*vec3(.98,1.08,.72),l*au*1.2,step(.62,ti)*.8*step(.05,t.g-.02)); c*=1.6; }
        else if(vT.y>6.5) c*=vec3(.42,.45,.40);
        else if(vT.y>2.5) c*=vec3(.75,.62,.42);
        else if(vT.y>1.5) c=mix(c,l*vec3(1.75,.86,.36),smoothstep(.35,.8,ti))*1.9;
        else c=mix(c*vec3(1.25,1.22,.66),l*vec3(1.55,1.20,.70),smoothstep(.15,.9,ti))*1.75;
        c*=mix(1.,.45,vT.w)*(.40+.75*vT.x);
        #endif
        c=c*uSun+c*lamp(vW)*.8; gl_FragColor=vec4(fogIt(c,vW),a); }` });
  }
  propGeo(c) { // fences, marker tape, start and finish boards as coloured triangles
    const T = this.T, P = [], C = [], o = {}, q = { i: 0 }, s0 = c * CH * DS, s1 = s0 + CH * DS;
    const pt = (s, d, y) => { T.at(clamp(s, 0, T.length - 5), o); const x = o.x + Math.cos(o.h) * d, z = o.z + Math.sin(o.h) * d; q.i = s / DS; T.project(x, z, q); return [x, T.height(x, z, q.s, q.d) + y, z]; };
    const quad = (a, b, e, f, col) => { for (const v of [a, b, e, a, e, f]) { P.push(...v); C.push(...col); } };
    const box = (p, w, h, col, w2) => { const [x, y, z] = p, k = w / 2, m = (w2 || w) / 2; this.posts.push({ x, y, z, h, c, a: P.length / 3, b: P.length / 3 + 24, w }); for (const [dx, dz, ex, ez, g] of [[-k, -m, k, -m, 1], [k, -m, k, m, .7], [k, m, -k, m, 1], [-k, m, -k, -m, .7]]) quad([x + dx, y - .1, z + dz], [x + ex, y - .1, z + ez], [x + ex, y + h, z + ez], [x + dx, y + h, z + dz], [col[0] * g, col[1] * g, col[2] * g, 1]); };
    const ribbon = (a, b, h, col) => quad([a[0], a[1], a[2]], [b[0], b[1], b[2]], [b[0], b[1] + h, b[2]], [a[0], a[1] + h, a[2]], col);
    for (const side of [-1, 1]) for (let s = Math.ceil(s0 / 4) * 4; s < s1; s += 4) {
      const f = Track.noise(s / 700 + side * .21, .33 + side * .1); if (f < .49 || s < 60 || s > T.length - 60) continue;
      const d = side * (HW + 3.7 + Track.noise(s / 60, .5) * .8), d2 = side * (HW + 3.7 + Track.noise((s + 4) / 60, .5) * .8), a = pt(s, d, 0), b = pt(s + 4, d2, 0), g = .055 + .03 * Track.noise(s / 9, .1);
      box(a, .09, 1.15 + .12 * Track.noise(s / 7, .9), [g * 1.15, g, g * .82]); if (f > .497) for (const y of [.35, .68, 1.02]) ribbon([a[0], a[1] + y, a[2]], [b[0], b[1] + y, b[2]], .012, [.10, .10, .10, .3]);
    }
    for (const n of T.corners) if (n.sev <= 3 && n.s + n.len / 2 >= s0 && n.s + n.len / 2 < s1) { // tape on the outside of the tight ones
      const sd = -n.dir * (HW + 1.9); let pa = null; for (let s = n.s - 6; s <= n.s + n.len + 4; s += 3) { const a = pt(s, sd, 0); box(a, .045, 1.0, [.16, .12, .07]); if (pa) for (let k = 0; k < 6; k++) { const m = t => [0, 1, 2].map(i => pa[i] + (a[i] - pa[i]) * t + (i === 1 ? .82 - .16 * Math.sin(t * Math.PI) : 0)); ribbon(m(k / 6), m((k + 1) / 6), .075, k & 1 ? [.62, .62, .60, 1] : [.52, .035, .025, 1]); } pa = a; }
    }
    const disc = (s, d, col, kind) => { const b = pt(s, d, 0); box(b, .06, 1.9, [.2, .2, .2]); T.at(s, o); const rx = Math.cos(o.h), rz = Math.sin(o.h), bx = Math.sin(o.h) * -.05, bz = Math.cos(o.h) * .05, at = (x, y, f) => [b[0] + rx * x + bx * f, b[1] + 1.95 + y, b[2] + rz * x + bz * f]; quad(at(-.42, -.42, 1), at(.42, -.42, 1), at(.42, .42, 1), at(-.42, .42, 1), [.65, .65, .63, 1]); for (let k = 0; k < 24; k++) { const a = k / 24 * 6.2832, e = (k + 1) / 24 * 6.2832; quad(at(0, 0, 2), at(Math.cos(a) * .38, Math.sin(a) * .38, 2), at(Math.cos(e) * .38, Math.sin(e) * .38, 2), at(0, 0, 2), col); } for (let i = 0; i < 4; i++) for (let j = 0; j < 3; j++) quad(at(-.2 + i * .1, -.12 + j * .09, 3), at(-.1 + i * .1, -.12 + j * .09, 3), at(-.1 + i * .1, -.03 + j * .09, 3), at(-.2 + i * .1, -.03 + j * .09, 3), (i + j) & 1 ? [.02, .02, .02, 1] : [.7, .7, .7, 1]); };
    const E = T.finish; for (const sd of [-1, 1]) for (const [s, col] of [[16, [.6, .03, .02, 1]], [E - 100, [.7, .45, .02, 1]], [E, [.6, .03, .02, 1]]]) if (s >= s0 && s < s1) disc(s, sd * (HW + 1.1), col);
    for (const p of this.posts) if (p.c === c) { q.i = (c + .5) * CH; T.project(p.x, p.z, q); p.s = q.s; }
    const g = new THREE.BufferGeometry(); g.setAttribute('position', new THREE.BufferAttribute(new Float32Array(P), 3)); g.setAttribute('aC', new THREE.BufferAttribute(new Float32Array(C), 4)); return g;
  }
  propMat() { return new THREE.ShaderMaterial({ uniforms: this.u, side: THREE.DoubleSide, alphaToCoverage: true, vertexShader: `attribute vec4 aC; varying vec4 vC; varying vec3 vW; void main(){ vC=aC; vW=position; gl_Position=projectionMatrix*viewMatrix*vec4(position,1.); }`, fragmentShader: COMMON + `varying vec4 vC; varying vec3 vW; void main(){ float a=vC.a<.5?clamp(9./distance(uCam,vW),0.,1.):1.; vec3 c=vC.rgb*(.75+.5*N(vec2(vW.x+vW.z,vW.y)*1.3))*.85; gl_FragColor=vec4(fogIt(c*uSun,vW),a); }` }); }
  rainMesh() {
    const n = 1500, g = new THREE.InstancedBufferGeometry(); g.setAttribute('position', new THREE.BufferAttribute(new Float32Array([-1, 0, 0, 1, 0, 0, 1, 1, 0, -1, 1, 0]), 3)); g.setIndex([0, 1, 2, 0, 2, 3]); g.instanceCount = n;
    g.setAttribute('iP', new THREE.InstancedBufferAttribute(new Float32Array(n * 3).map(() => Math.random()), 3));
    const m = new THREE.ShaderMaterial({ uniforms: this.ru = { ...this.u, uVel: { value: new V3() } }, transparent: true, depthWrite: false, side: THREE.DoubleSide, ...KEEPA, vertexShader: COMMON + `attribute vec3 iP; uniform vec3 uVel; uniform float uRain; varying float vA; void main(){ vec3 B=vec3(26.,13.,26.), rv=vec3(1.6,-9.5,.9); vec3 p=mod(iP*B+rv*uTime-uCam,B)-B*.5; vec3 st=(rv-uVel)*.016; vec3 a=p, b=p-st; vec3 w=normalize(cross(p+vec3(.001),st)); float l=length(p); vec3 q=mix(a,b,position.y)+w*position.x*(.0016+l*.00055); vA=smoothstep(2.0,3.6,l)*smoothstep(13.,8.,l)*step(iP.x*.999,uRain*1.1)*(.10+.10*iP.y); gl_Position=projectionMatrix*viewMatrix*vec4(q+uCam,1.); }`, fragmentShader: COMMON + `varying float vA; void main(){ gl_FragColor=vec4(uFog*1.25,vA); }` });
    const o = new THREE.Mesh(g, m); o.frustumCulled = false; o.renderOrder = 1000; return o;
  }

  // ---------- cockpit and glass ----------
  buildCockpit() {
    const K = this.cs = new THREE.Scene(), m = this.meta, tm = a => { const M = new THREE.Matrix4().set(...a), S = new THREE.Matrix4().set(1, 0, 0, 0, 0, 0, 1, 0, 0, -1, 0, 0, 0, 0, 0, 1); return S.clone().multiply(M).multiply(S.clone().invert()); }, tv = a => new V3(a[0], a[2], -a[1]);
    this.cu = { uL: { value: new V3(1, 1, 1) }, uTr: { value: 0 }, uOpen: { value: 1 } };
    const mat = k => new THREE.ShaderMaterial({ uniforms: { ...this.u, ...this.cu, tB: { value: this.tx['ck_' + k] }, uG: { value: m.scale[k] * .80 } }, side: THREE.DoubleSide, vertexShader: `attribute vec4 spec; varying vec2 vU; varying vec3 vP,vN; varying vec2 vS; void main(){ vU=uv; vS=spec.xy; vec4 p=modelMatrix*vec4(position,1.); vP=p.xyz; vN=mat3(modelMatrix)*normal; gl_Position=projectionMatrix*viewMatrix*p; }`, fragmentShader: COMMON + GRADE + `uniform sampler2D tB; uniform vec3 uL; uniform float uG,uTr,uOpen; varying vec2 vU,vS; varying vec3 vP,vN;
      void main(){ vec3 n=normalize(vN), V=normalize(cameraPosition-vP); if(dot(n,V)<0.) n=-n; vec3 c=lin(texture2D(tB,vU).rgb)*uG*uL;
        // passing trees: light slides across the cabin
        float sl=N(vec2(uTr/46.+vP.x*.05,.3+vP.z*.03)); c*=mix(.62+.76*sl,1.,uOpen*.6);
        vec3 r=reflect(-V,n); float w=smoothstep(-.05,.55,r.y+.12)*smoothstep(-.25,.65,-r.z)+.35*smoothstep(.45,.95,abs(r.x))*smoothstep(-.1,.3,r.y); w*=.35+.9*N(vec2(uTr/60.+r.x*.35,r.y*.2))*mix(.6,1.,uOpen);
        float f=.04+.96*pow(1.-max(dot(n,V),0.),5.); float g=vS.x; c+=uL*w*(mix(f*g*g*1.1,.34*g,vS.y));
        vec2 s=gl_FragCoord.xy/uRes; gl_FragColor=vec4(grade(c,s,uTime),1.); }` });
    const add = (k, M) => { const o = new THREE.Mesh(this.geo[k], mat(k)); o.frustumCulled = false; K.add(o); if (M) { o.matrixAutoUpdate = false; o.matrix.copy(M); } return o; };
    add('static'); this.MW = tm(m.MW); this.MWp = tm(m.MWp); this.wheel = add('wheel', this.MW); this.wiper = add('wiper', this.MWp);
    this.arm = ['R', 'L'].map(s => ({ o: add('arm' + s), a: tv(m['A' + s]), e: tv(m['E' + s]), L: m['L' + s], up: new V3() }));
    // dash display
    const cv = this.dc = document.createElement('canvas'); cv.width = 320; cv.height = 208; this.dt = new THREE.CanvasTexture(cv); this.dt.flipY = false;
    const sc = new THREE.Mesh(this.geo.screen, new THREE.ShaderMaterial({ uniforms: { ...this.u, tB: { value: this.dt } }, vertexShader: `varying vec2 vU; void main(){ vU=uv; gl_Position=projectionMatrix*viewMatrix*vec4(position,1.); }`, fragmentShader: COMMON + GRADE + `uniform sampler2D tB; varying vec2 vU; void main(){ vec3 c=lin(texture2D(tB,vU).rgb)*.62+.012; gl_FragColor=vec4(grade(c,gl_FragCoord.xy/uRes,uTime),1.); }`, side: THREE.DoubleSide })); sc.frustumCulled = false; K.add(sc);
    // closes the cabin above the header rail and below the dash (seen when the phone is upright)
    const dark = new THREE.ShaderMaterial({ side: THREE.DoubleSide, vertexShader: `void main(){ gl_Position=projectionMatrix*viewMatrix*vec4(position,1.); }`, fragmentShader: `void main(){ gl_FragColor=vec4(.022,.025,.029,1.); }` }), shell = (...v) => { const g = new THREE.BufferGeometry(); g.setAttribute('position', new THREE.BufferAttribute(new Float32Array(v), 3)); g.setIndex([0, 1, 2, 0, 2, 3]); const o = new THREE.Mesh(g, dark); o.frustumCulled = false; K.add(o); };
    shell(-.66, .322, -.71, .66, .322, -.71, .68, .345, .6, -.68, .345, .6); shell(-.84, -.62, -1.2, .84, -.62, -1.2, .84, -.62, .4, -.84, -.62, .4); shell(-.84, -.30, -1.02, .84, -.30, -1.02, .84, -1.1, -1.02, -.84, -1.1, -1.02);
    // windscreen: local x across, y up the glass
    this.GH = m.GH; this.GX = 1.6; this.GY = m.GH + .1; const MG = tm(m.MG);
    const W = 1408, H = Math.round(W * this.GY / this.GX), rt = () => new THREE.WebGLRenderTarget(W, H, { depthBuffer: false, minFilter: THREE.LinearFilter, magFilter: THREE.LinearFilter }); this.wS = rt(); this.wD = rt();
    const gp = new THREE.PlaneGeometry(this.GX, this.GY); gp.translate(0, this.GY / 2 - .05, 0); 
    const mg = new THREE.Matrix4().makeRotationX(0); this.glass = new THREE.Mesh(gp, new THREE.ShaderMaterial({ uniforms: { ...this.u, ...this.cu, tD: { value: this.wD.texture }, tW: this.uBlur = { value: null }, uGH: { value: this.GH }, uCrk: this.crk }, side: THREE.DoubleSide, depthWrite: false, depthTest: false, vertexShader: `varying vec2 vG,vU; void main(){ vG=position.xy; vU=uv; gl_Position=projectionMatrix*viewMatrix*modelMatrix*vec4(position,1.); }`, fragmentShader: COMMON + GRADE + CRACK + `uniform sampler2D tD,tW; uniform float uGH,uOpen; varying vec2 vG,vU;
      void main(){ if(abs(vG.x)>mix(.75,.61,vG.y/uGH)) discard; vec2 s=gl_FragCoord.xy/uRes; vec4 d=texture2D(tD,vU); float a=smoothstep(.12,.55,d.a);
        vec2 n=(d.rg/max(d.a,.02)*2.-1.)*a; float gr=N(vG*2.3)*.6+N(vG*vec2(9.,2.))*.4;
        vec3 c=textureLod(tW,s,.35+gr*.5).rgb;                                      // thin greasy film
        vec3 q=textureLod(tW,clamp(s-n*vec2(.13,.22)-vec2(0.,-.02)*a,.002,.998),2.2).rgb; float e=dot(n,n);
        q*=mix(1.12,.42,smoothstep(.35,1.,e)); q+=uFog*.30*smoothstep(.30,.05,length(n-vec2(-.35,.50)))*a; c=mix(c,q,a);
        c+=uFog*(.010+.014*gr); if(uCrk>.5){ float k=crack(vG*vec2(1.,1.)+vec2(0.,1.2)); c=mix(c,uFog*.62,k*.8); } gl_FragColor=vec4(grade(c,s,uTime),1.); }` }));
    this.glass.frustumCulled = false; this.glass.matrixAutoUpdate = false; this.glass.matrix.copy(MG).multiply(new THREE.Matrix4().set(1, 0, 0, 0, 0, 0, -1, 0, 0, 1, 0, 0, 0, 0, 0, 1).invert()); this.glass.renderOrder = -5; K.add(this.glass);
    this.MG = MG; const bg = new THREE.Mesh(new THREE.PlaneGeometry(2, 2), new THREE.ShaderMaterial({ uniforms: { ...this.u, tW: this.uBlur }, depthTest: false, depthWrite: false, vertexShader: `void main(){ gl_Position=vec4(position.xy,0.,1.); }`, fragmentShader: COMMON + GRADE + `uniform sampler2D tW; void main(){ vec2 s=gl_FragCoord.xy/uRes; gl_FragColor=vec4(grade(textureLod(tW,s,.6).rgb,s,uTime),1.); }` })); bg.frustumCulled = false; bg.renderOrder = -10; K.add(bg);
    const fg = new THREE.Mesh(bg.geometry, new THREE.ShaderMaterial({ uniforms: { ...this.u, tW: this.uBlur }, depthTest: false, depthWrite: false, vertexShader: `void main(){ gl_Position=vec4(position.xy,0.,1.); }`, fragmentShader: COMMON + GRADE + `uniform sampler2D tW; void main(){ vec2 s=gl_FragCoord.xy/uRes, p=1./vec2(textureSize(tW,0)); vec3 c=textureLod(tW,s,0.).rgb, b=(textureLod(tW,s+p*vec2(1.,0.),0.).rgb+textureLod(tW,s-p*vec2(1.,0.),0.).rgb+textureLod(tW,s+p*vec2(0.,1.),0.).rgb+textureLod(tW,s-p*vec2(0.,1.),0.).rgb)*.25; c=max(c+(c-b)*.35,0.); vec3 g=textureLod(tW,s,3.5).rgb*.5+textureLod(tW,s,5.).rgb*.5; c+=max(g-.55,0.)*.35; gl_FragColor=vec4(grade(c*.92,s,uTime),1.); }` })); fg.frustumCulled = false; this.fs = new THREE.Scene(); this.fs.add(fg);
    this.buildWater();
  }
  buildWater() {
    const max = 900, mk = () => { const g = new THREE.InstancedBufferGeometry(); g.setAttribute('position', new THREE.BufferAttribute(new Float32Array([-1, -1, 0, 1, -1, 0, 1, 1, 0, -1, 1, 0]), 3)); g.setIndex([0, 1, 2, 0, 2, 3]); const a = new THREE.InstancedBufferAttribute(new Float32Array(max * 4), 4), b = new THREE.InstancedBufferAttribute(new Float32Array(max * 2), 2); a.setUsage(THREE.DynamicDrawUsage); b.setUsage(THREE.DynamicDrawUsage); g.setAttribute('iA', a); g.setAttribute('iB', b); g.instanceCount = 0; return { g, a: a.array, b: b.array, n: 0, A: a, B: b }; };
    const ox = (this.GX / 2).toFixed(3), sx = (2 / this.GX).toFixed(5), sy = (2 / this.GY).toFixed(5);
    const vs = `attribute vec4 iA; attribute vec2 iB; varying vec2 vP; varying float vK; void main(){ vP=position.xy; vK=iB.y; float c=cos(iB.x),s=sin(iB.x); vec2 q=position.xy*iA.zw; q=vec2(q.x*c-q.y*s,q.x*s+q.y*c)+iA.xy; gl_Position=vec4(q.x*${sx},(q.y+.05)*${sy}-1.,0.,1.); }`;
    const bl = (o, add) => Object.assign(o, { blending: THREE.CustomBlending, blendEquation: THREE.AddEquation, blendSrc: add ? THREE.SrcAlphaFactor : THREE.ZeroFactor, blendDst: THREE.OneMinusSrcAlphaFactor, blendSrcAlpha: add ? THREE.OneFactor : THREE.ZeroFactor, blendDstAlpha: THREE.OneMinusSrcAlphaFactor, depthTest: false, depthWrite: false, transparent: true, side: THREE.DoubleSide });
    // rg = premultiplied lens normal, a = coverage
    const dropM = new THREE.ShaderMaterial(bl({ vertexShader: vs, fragmentShader: `precision highp float; varying vec2 vP; varying float vK; void main(){ vec2 p=vP; p*=1.+.16*sin(atan(p.y,p.x)*3.+vK*40.)+.08*sin(atan(p.y,p.x)*5.+vK*90.); float r=dot(p,p); if(r>1.) discard; gl_FragColor=vec4(p*.5+.5,1.-r,smoothstep(1.,.62,r)); }` }, 1));
    const eraM = new THREE.ShaderMaterial(bl({ vertexShader: vs, fragmentShader: `precision highp float; varying vec2 vP; varying float vK; void main(){ float r=dot(vP,vP); gl_FragColor=vec4(0.,0.,0.,smoothstep(1.,.5,r)*vK); }` }, 0));
    this.D = mk(); this.E = mk(); this.F = mk(); const M = (g, m) => { const o = new THREE.Mesh(g, m); o.frustumCulled = false; const s = new THREE.Scene(); s.add(o); return s; };
    this.sD = M(this.D.g, dropM); this.sE = M(this.E.g, eraM); this.sF = M(this.F.g, dropM);
    const wg = new THREE.BufferGeometry(); this.wp = new THREE.BufferAttribute(new Float32Array(12), 3); wg.setAttribute('position', this.wp); wg.setAttribute('uv', new THREE.BufferAttribute(new Float32Array([0, 0, 1, 0, 1, 1, 0, 1]), 2)); wg.setIndex([0, 1, 2, 0, 2, 3]);
    this.sW = M(wg, new THREE.ShaderMaterial(bl({ vertexShader: `varying vec2 vU; void main(){ vU=uv; gl_Position=vec4(position.x*${sx},(position.y+.05)*${sy}-1.,0.,1.); }`, fragmentShader: `precision highp float; varying vec2 vU; void main(){ float r=vU.x; float st=sin(r*190.)*sin(r*67.+1.); gl_FragColor=vec4(0.,0.,0.,.985-.35*smoothstep(.86,1.,st)); }` }, 0)));
    this.sC = M(new THREE.PlaneGeometry(2, 2), new THREE.ShaderMaterial({ uniforms: { t: { value: this.wS.texture } }, depthTest: false, depthWrite: false, vertexShader: `varying vec2 vU; void main(){ vU=uv; gl_Position=vec4(position.xy,0.,1.); }`, fragmentShader: `precision highp float; uniform sampler2D t; varying vec2 vU; void main(){ gl_FragColor=texture2D(t,vU); }` }));
    this.run = []; this.wa = this.waP = -1.36; this.wt = 0; this.wdir = 1; this.wetN = 0; this.fresh = 1;
  }
  push(L, x, y, sx, sy, a, k) { if (L.n >= 900) return; const i = L.n++; L.a.set([x, y, sx, sy], i * 4); L.b.set([a, k], i * 2); }
  // rain 0..1, speed m/s, returns how many drops landed and what the wiper did (for the sound)
  water(dt, rain, speed, wiperOn) {
    const R = this.R, { D, E, F } = this; D.n = E.n = F.n = 0; const ev = { drops: 0, big: 0, turn: 0 }, GH = this.GH, rnd = Math.random;
    const flow = sstep(9, 34, speed), rate = rain * (150 + speed * 34) * dt + this.wetN; let n = this.fresh ? 700 : Math.floor(rate); this.wetN = this.fresh ? 0 : rate - n;
    for (let i = 0; i < Math.min(n, 800); i++) {
      const x = (rnd() - .5) * 1.5, y = rnd() * (GH + .04) - .02, q = rnd(), r = q > .975 ? .0056 + rnd() * .0036 : q > .80 ? .0028 + rnd() * .0026 : .0011 + rnd() * .0016, st = 1 + flow * (1 + rnd() * 3.2) * (r > .0016 ? 1 : .5), a = -x * .55 * flow + (rnd() - .5) * .25;
      this.push(D, x, y, r * (1 - flow * .15), r * st, a, rnd()); ev.drops++; if (r > .0045) { ev.big++; if (this.run.length < 120 && rnd() < .75) this.run.push({ x, y, r, vx: 0, vy: 0, t: 0, p: rnd() * 9, w: rnd() * .25 }); }
    }
    this.fresh = 0;
    // beads that run: down when slow, up and outwards in the airflow
    for (let i = this.run.length - 1; i >= 0; i--) {
      const d = this.run[i]; d.t += dt; if (d.t < d.w) { this.push(F, d.x, d.y, d.r, d.r * 1.1, 0, d.p); continue; }
      const gy = -.07 * (1 - flow) + .62 * flow, gx = d.x * .55 * flow + Math.sin(d.y * 60 + d.p) * .04; d.vx += (gx - d.vx) * dt * 5; d.vy += (gy * (.6 + d.r * 90) - d.vy) * dt * 4; const ox = d.x, oy = d.y; d.x += d.vx * dt; d.y += d.vy * dt;
      const L = Math.hypot(d.x - ox, d.y - oy), a = Math.atan2(-(d.x - ox), d.y - oy); this.push(E, (d.x + ox) / 2, (d.y + oy) / 2, d.r * .95, L / 2 + d.r, a, .95); if (rnd() < L * 95) this.push(D, ox + (rnd() - .5) * d.r * .6, oy, d.r * (.25 + rnd() * .22), d.r * (.3 + rnd() * .5), a, rnd());
      d.r -= L * .0042; this.push(F, d.x, d.y, d.r * .92, d.r * (1.15 + Math.min(1.6, Math.hypot(d.vx, d.vy) * 3)), a, d.p); if (d.r < .0018 || d.y > GH + .04 || d.y < -.05 || Math.abs(d.x) > .8) this.run.splice(i, 1);
    }
    // wiper: parked right, sweeps to the left pillar and back
    const A0 = -1.36, A1 = .98, period = rain > .75 ? .62 : rain > .4 ? .82 : 1.05, wait = rain > .75 ? 0 : rain > .4 ? .12 : 1.7; this.waP = this.wa;
    if (wiperOn || this.wt > 0) { this.wt += dt; const T = period * 2 + wait; if (this.wt > T) { this.wt = wiperOn ? this.wt - T : 0; ev.turn = 1; } const k = Math.min(1, this.wt / (period * 2)); const was = this.wdir; this.wdir = k < .5 ? 1 : -1; if (was !== this.wdir && this.wdir < 0) ev.turn = 1; this.wa = A0 + (A1 - A0) * (.5 - .5 * Math.cos(k * 2 * Math.PI)); }
    ev.rate = Math.abs(this.wa - this.waP) / Math.max(dt, .001);
    const pv = this.meta.PV, at = (a, r) => [pv[0] + .011 * Math.cos(a) - r * Math.sin(a), pv[1] + .011 * Math.sin(a) + r * Math.cos(a)], lo = Math.min(this.wa, this.waP) - .012, hi = Math.max(this.wa, this.waP) + .012, moved = hi - lo > .026; if (moved) [at(lo, .095), at(lo, .597), at(hi, .597), at(hi, .095)].forEach((p, i) => this.wp.setXYZ(i, p[0], p[1], 0)), this.wp.needsUpdate = true;
    if (moved) { for (let i = this.run.length - 1; i >= 0; i--) { const d = this.run[i], x = d.x - pv[0], y = d.y - pv[1], r = Math.hypot(x, y), a = Math.atan2(-x, y); if (r < .6 && a > lo && a < hi) this.run.splice(i, 1); }
      if (ev.turn || rnd() < .5) { const a = this.wa + (this.wa > this.waP ? .02 : -.02), r = .1 + rnd() * .49, p = at(a, r); this.push(F, p[0], p[1], .0022, .008, a, rnd()); } if (ev.turn && this.wdir < 0) for (let i = 0; i < 26; i++) { const p = at(this.wa + .018, .1 + rnd() * .5); this.push(D, p[0], p[1], .0014 + rnd() * .002, .004 + rnd() * .012, this.wa + .1, rnd()); } }
    const go = (t, s) => { R.setRenderTarget(t); R.render(s, this.ortho); }, up = L => { L.g.instanceCount = L.n; L.A.needsUpdate = L.B.needsUpdate = true; };[D, E, F].forEach(up);
    if (E.n) go(this.wS, this.sE); if (moved) go(this.wS, this.sW); if (D.n) go(this.wS, this.sD); go(this.wD, this.sC); if (F.n) go(this.wD, this.sF);
    this.wiper.matrix.copy(this.MWp).multiply(this.tmpM = (this.tmpM || new THREE.Matrix4()).makeRotationAxis(this.zax = this.zax || new V3(0, 1, 0), 0).makeRotationFromQuaternion(new THREE.Quaternion().setFromAxisAngle(new V3(0, 1, 0), this.wa)));
    return ev;
  }

  // ---------- targets ----------
  resize(w, h, dpr) {
    this.w = w; this.h = h; const R = this.R; R.setPixelRatio(dpr); R.setSize(w, h, false); this.out = new THREE.Vector2(); R.getDrawingBufferSize(this.out); this.targets();
    const a = w / h, wide = a >= 1; this.fov = wide ? 2 * Math.atan(Math.max(Math.tan(25.5 * Math.PI / 180), Math.tan(37 * Math.PI / 180) / a)) * 180 / Math.PI : 80; for (const c of [this.cam, this.ck]) { c.fov = this.fov; c.aspect = a; c.updateProjectionMatrix(); } this.portrait = !wide;
  }
  targets() {
    const W = Math.max(320, Math.round(this.out.x * this.scale / 2) * 2), H = Math.max(160, Math.round(this.out.y * this.scale / 2) * 2); if (this.rs && this.rs.width === W && this.rs.height === H) return;
    [this.rs, this.rb, this.rr].forEach(t => { if (t) { if (t.depthTexture) t.depthTexture.dispose(); t.dispose(); } }); const hf = { type: THREE.HalfFloatType };
    this.rs = new THREE.WebGLRenderTarget(W, H, { ...hf, samples: this.msaa || 4, minFilter: THREE.LinearFilter }); this.rs.depthTexture = new THREE.DepthTexture(W, H, THREE.UnsignedIntType);
    this.rb = new THREE.WebGLRenderTarget(W, H, { ...hf, depthBuffer: false, generateMipmaps: true, minFilter: THREE.LinearMipmapLinearFilter });
    this.rr = new THREE.WebGLRenderTarget(W >> 2, H >> 2, { ...hf, generateMipmaps: true, minFilter: THREE.LinearMipmapLinearFilter }); this.u.uRefl.value = this.rr.texture; if (this.uBlur) this.uBlur.value = this.rb.texture;
    if (!this.sM) { this.mu = { ...this.u, tC: { value: null }, tZ: { value: null }, uI: { value: new THREE.Matrix4() }, uP: { value: new THREE.Matrix4() }, uSh: { value: .6 } }; const o = new THREE.Mesh(new THREE.PlaneGeometry(2, 2), new THREE.ShaderMaterial({ uniforms: this.mu, depthTest: false, depthWrite: false, vertexShader: `varying vec2 vU; void main(){ vU=uv; gl_Position=vec4(position.xy,0.,1.); }`, fragmentShader: `precision highp float; uniform sampler2D tC; uniform highp sampler2D tZ; uniform mat4 uI,uP; uniform float uSh; varying vec2 vU; void main(){ float z=texture2D(tZ,vU).r; vec4 w=uI*vec4(vec3(vU,z)*2.-1.,1.); w/=w.w; vec4 q=uP*w; vec4 c0=texture2D(tC,vU); float own=smoothstep(.10,.02,c0.a); vec2 v=(vU-(q.xy/q.w*.5+.5))*uSh*(1.-own); float l=length(v); if(l>.055) v*=.055/l; float j=fract(52.9829189*fract(dot(gl_FragCoord.xy,vec2(.06711056,.00583715)))); vec3 c=min(c0.rgb,vec3(4.))*.02; float W=.02; for(int i=0;i<9;i++){ vec4 t=texture2D(tC,vU+v*((float(i)+j)/9.-.5)); float k=max(own,smoothstep(.0,.10,t.a)); c+=min(t.rgb,vec3(4.))*k; W+=k; } gl_FragColor=vec4(c/W,1.); }` })); o.frustumCulled = false; this.sM = new THREE.Scene(); this.sM.add(o); }
    this.mu.tC.value = this.rs.texture; this.mu.tZ.value = this.rs.depthTexture; this.first = 2;
  }
  setScale(s) { this.scale = s; this.targets(); }

  // camM: car mount in the world, head: small offset matrix inside the cabin
  frame(dt, st) {
    const R = this.R, u = this.u, cam = this.cam; if (!this.T) return;
    u.uTime.value = st.time % 1000; if (st.out) cam.matrixWorld.copy(st.out); else { cam.matrixWorld.multiplyMatrices(st.mount, st.head); if (cam.fov !== this.fov) { cam.fov = this.fov; cam.updateProjectionMatrix(); } } cam.matrixWorldInverse.copy(cam.matrixWorld).invert(); u.uCam.value.setFromMatrixPosition(cam.matrixWorld);
    this.ru.uVel.value.fromArray(st.vel);
    // chunks: near ones only, drawn front to back
    const c0 = clamp(st.s / (CH * DS) | 0, 0, this.nC - 1), e = cam.matrixWorld.elements, fx = -e[8], fz = -e[10], far = this.far || 4;
    this.chunks.forEach((c, i) => { const k = i - c0, d = Math.hypot(c.x - e[12], c.z - e[14]), ahead = (c.x - e[12]) * fx + (c.z - e[14]) * fz, vis = d < 120 || (ahead > -70 && Math.abs(k) <= far + 1); c.terrain.visible = c.props.visible = vis; c.trees.visible = vis; c.low.visible = vis && d < 235; const o = Math.max(0, Math.abs(k)) * 4; c.props.renderOrder = o; c.low.renderOrder = o + 1; c.trees.renderOrder = o + 1; c.terrain.renderOrder = o + 2; });
    this.drawOut(dt, st.car, st);
    // 1 mirror in the road plane just ahead of the car
    const T = this.T, a = T.at(st.s + 6, {}), b = T.at(st.s + 34, {}), nx = -(b.x - a.x), nz = -(b.z - a.z), L = Math.hypot(nx, nz) || 1, sl = clamp((b.y - a.y) / L, -.08, .08), n = new V3(nx / L * sl, 1, nz / L * sl).normalize(), D = -(n.x * a.x + n.y * a.y + n.z * a.z);
    const M = new THREE.Matrix4().set(1 - 2 * n.x * n.x, -2 * n.x * n.y, -2 * n.x * n.z, -2 * n.x * D, -2 * n.y * n.x, 1 - 2 * n.y * n.y, -2 * n.y * n.z, -2 * n.y * D, -2 * n.z * n.x, -2 * n.z * n.y, 1 - 2 * n.z * n.z, -2 * n.z * D, 0, 0, 0, 1);
    const m = this.mir; m.matrixWorldInverse.multiplyMatrices(cam.matrixWorldInverse, M); m.matrixWorld.copy(m.matrixWorldInverse).invert(); m.projectionMatrix.copy(cam.projectionMatrix); m.projectionMatrixInverse.copy(cam.projectionMatrixInverse); m.layers.set(1);
    u.uRes.value.set(this.rr.width, this.rr.height); u.uMir.value = 1; this.sky.material.side = THREE.DoubleSide; R.setRenderTarget(this.rr); R.clear(); R.render(this.scene, m);
    // 2 world
    u.uRes.value.set(this.rs.width, this.rs.height); u.uMir.value = 0; R.setRenderTarget(this.rs); R.clear(); R.render(this.scene, cam);
    // 3 motion blur, half shutter whatever the frame rate
    const VP = new THREE.Matrix4().multiplyMatrices(cam.projectionMatrix, cam.matrixWorldInverse); if (this.first) { this.first--; this.prevVP.copy(VP); } this.mu.uI.value.copy(VP).invert(); this.mu.uP.value.copy(this.prevVP); this.mu.uSh.value = Math.min(1.2, .0125 / Math.max(dt, .004)); this.prevVP.copy(VP); R.setRenderTarget(this.rb); R.render(this.sM, this.ortho);
    // 5 cockpit
    const k = this.ck; k.matrixAutoUpdate = false; k.matrixWorldAutoUpdate = false; k.matrixWorld.copy(st.head); k.matrixWorldInverse.copy(st.head).invert();
    const wa = clamp(st.wheel, -2.2, 2.2); this.wheel.matrix.copy(this.MW).multiply(new THREE.Matrix4().makeRotationZ(-wa));
    this.arm.forEach((A, i) => { const w = A.a.clone().applyMatrix4(this.wheel.matrix), e2 = A.e.clone(); e2.y += (w.y - -.33) * .22; e2.x += (w.x - (i ? -.56 : -.13)) * .25; const d = e2.clone().sub(w), l = d.length(), q = new THREE.Quaternion().setFromUnitVectors(new V3(0, 1, 0), d.normalize()); A.o.matrixAutoUpdate = false; A.o.matrix.compose(w, q, new V3(1, l / A.L, 1)); });
    const op = this.open(st.s); this.op = this.op == null ? op : this.op + (op - this.op) * Math.min(1, dt * 4); this.cu.uOpen.value = this.op; this.cu.uTr.value = st.s; const li = (.55 + .6 * this.op); this.cu.uL.value.copy(u.uSun.value).multiplyScalar(li); this.expT = 1.12 / (.72 + .42 * this.op); u.uExp.value += (this.expT * (st.exp || 1) - u.uExp.value) * Math.min(1, dt * 1.6);
    u.uRes.value.copy(this.out); this.uBlur.value = this.rb.texture; R.setRenderTarget(null); R.clear(); if (st.out) R.render(this.fs, this.ortho); else R.render(this.cs, k);
  }
  display(o) {
    const c = this.dc, x = c.getContext('2d'), F = '"Roboto Condensed","Arial Narrow",sans-serif'; x.fillStyle = '#0b1117'; x.fillRect(0, 0, 320, 208);
    const n = 12, on = Math.round(clamp((o.rpm - 4200) / 3000, 0, 1) * n); for (let i = 0; i < n; i++) { x.fillStyle = i < on ? (o.rpm > 7150 ? '#5af' : i < 5 ? '#3f4' : i < 9 ? '#fb2' : '#f33') : '#1b242c'; x.fillRect(12 + i * 25, 8, 19, 13); }
    x.fillStyle = '#eef4f7'; x.font = '700 150px ' + F; x.textAlign = 'center'; x.textBaseline = 'alphabetic'; x.fillText(o.gear, 82, 164);
    x.fillStyle = '#2b3a46'; x.fillRect(158, 34, 150, 78); x.fillStyle = '#eef4f7'; x.font = '700 70px ' + F; x.fillText(o.kmh, 233, 97); x.font = '600 28px ' + F; x.fillStyle = '#9db0bd'; x.textAlign = 'left'; x.fillText('OIL 103', 160, 146); x.fillText('H2O ' + o.temp, 160, 178); x.fillStyle = '#3f86c8'; x.fillRect(12, 190, 296 * clamp(o.prog, 0, 1), 8); this.dt.needsUpdate = true;
  }
}
Object.assign(View, { COMMON, LAMP, CRACK, KEEPA }); root.View = View;
})(window);
