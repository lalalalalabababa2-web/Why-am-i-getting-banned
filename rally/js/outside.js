// Everything seen from outside: the car with its dents, real 3D trees near the camera, snapped trunks, torn-off
// panels, spray, smoke and splinters, and the chase, bonnet and trackside cameras.
(function (root) {
'use strict';
const { clamp, sstep, HW, DS } = Track, V3 = THREE.Vector3, M4 = THREE.Matrix4, { NX, NY, NZ, N, LO, HI, OFF } = LAT, P = View.prototype, rnd = Math.random, C0 = View.COMMON;
const v3 = a => `vec3(${a.map(x => x.toFixed(4)).join()})`, CELLS = [['fir_a', 0], ['fir_b', 0], ['fir_c', 0], ['fir_a', 0], ['fir_a', 0], ['fir_b', 0], ['sap_a', 1], ['sap_b', 1]], KINDS = ['fir_a', 'fir_b', 'fir_c', 'sap_a', 'sap_b'], CAP = 16;
const ENV = `uniform sampler2D uSky; uniform vec3 uSkyT; uniform float uOpen;
vec3 env(vec3 r,float lod){ float a=atan(r.x,-r.z)/6.28318; vec3 s=lin(textureLod(uSky,vec2(a+.5,(.5-asin(clamp(r.y,.004,1.))/3.14159)*1.96),lod).rgb)*1.9*uSkyT;
  float q=N(vec2(a*7.+uCam.x*.004,uCam.z*.004)), h=mix(.62,.20,uOpen)*(.55+.9*q); vec3 t=vec3(.050,.062,.040)*uSun*(.5+N(vec2(a*40.,r.y*9.)));
  s=mix(t,s,smoothstep(h-.14,h+.14,r.y)); return mix(vec3(.055,.056,.050)*uSun,s,smoothstep(-.10,.05,r.y)); }`;
const CRACK = View.CRACK;

P.loadOut = async function (asset, tick) {
  const get = async f => (await fetch(asset(f))).arrayBuffer(), [cb, cj] = await Promise.all([get('car.bin'), fetch(asset('car.json')).then(r => r.json())]); let o = 0; this.cg = {};
  for (const [name, nv, ni] of cj.parts) { const g = new THREE.BufferGeometry(); g.setAttribute('position', new THREE.BufferAttribute(new Float32Array(cb, o, nv * 3), 3)); o += nv * 12; g.setAttribute('nk', new THREE.BufferAttribute(new Int8Array(cb, o, nv * 4), 4)); o += nv * 4; g.setAttribute('ca', new THREE.BufferAttribute(new Uint8Array(cb, o, nv * 4), 4, true)); o += nv * 4; g.setIndex(new THREE.BufferAttribute(new Uint32Array(cb, o, ni), 1)); o += ni * 4; this.cg[name] = g; } tick();
  this.tg = {}; await Promise.all(KINDS.map(async k => { const b = await get('t_' + k + '.bin'), h = new Uint32Array(b, 0, 2), nv = h[0], g = new THREE.InstancedBufferGeometry(); let q = 8; g.setAttribute('position', new THREE.BufferAttribute(new Float32Array(b, q, nv * 3), 3)); q += nv * 12; g.setAttribute('uv', new THREE.BufferAttribute(new Float32Array(b, q, nv * 2), 2)); q += nv * 8; g.setAttribute('aL', new THREE.BufferAttribute(new Uint8Array(b, q, nv * 4), 4, true)); q += nv * 4; g.setIndex(new THREE.BufferAttribute(new Uint32Array(b, q, h[1]), 1)); const a = g.getAttribute('position').array; let H = 0; for (let i = 1; i < a.length; i += 3) H = Math.max(H, a[i]); g.H = H; { const L = g.getAttribute('aL').array, rs = []; for (let i = 0; i < nv; i++) if (L[i * 4 + 1] > 128 && a[i * 3 + 1] > .7 && a[i * 3 + 1] < 2.2) { const d = Math.hypot(a[i * 3], a[i * 3 + 2]); if (d < .8) rs.push(d); } rs.sort((x, y) => x - y); g.R0 = rs[rs.length >> 1] || .2; }
    for (const n of ['i0', 'i1', 'i2', 'iP']) { const t = new THREE.InstancedBufferAttribute(new Float32Array(CAP * 4), 4); t.setUsage(THREE.DynamicDrawUsage); g.setAttribute(n, t); } g.instanceCount = 0; this.tg[k] = g; tick(); }));
};

P.buildOut = function (T) {
  const S = this.scene, u = this.u, add = (g, m, mir) => { const o = new THREE.Mesh(g, m); o.frustumCulled = false; o.matrixAutoUpdate = false; o.matrixWorldAutoUpdate = false; o.layers.set(0); if (mir) o.layers.enable(1); S.add(o); return o; }; this.addOut = add;
  this.latTex = () => { const d = new Uint16Array(N * 4), t = new THREE.Data3DTexture(d, NX, NY, NZ); t.format = THREE.RGBAFormat; t.type = THREE.HalfFloatType; t.minFilter = t.magFilter = THREE.LinearFilter; t.unpackAlignment = 1; t.needsUpdate = true; return t; };
  this.latSet = (t, U) => { const d = t.image.data, h = THREE.DataUtils.toHalfFloat; for (let i = 0; i < N; i++) for (let k = 0; k < 3; k++) d[i * 4 + k] = h(U[i * 3 + k]); t.needsUpdate = true; };
  // door number and name
  const cv = document.createElement('canvas'); cv.width = 512; cv.height = 256; const x = cv.getContext('2d'); x.fillStyle = '#f2f2ee'; x.fillRect(150, 8, 212, 150); x.fillStyle = '#111'; x.font = '800 142px "Roboto Condensed","Arial Narrow",sans-serif'; x.textAlign = 'center'; x.fillText('27', 256, 134); x.fillStyle = '#f4f4f0'; x.font = '700 47px "Roboto Condensed","Arial Narrow",sans-serif'; x.fillText('BLACKWATER', 256, 222); const dt = new THREE.CanvasTexture(cv); dt.flipY = false; dt.anisotropy = 4;
  this.oc = { uDirt: { value: .15 }, uBrake: { value: 0 }, uGl: { value: new THREE.Vector4() }, uLampOn: { value: 1 }, tDec: { value: dt }, uOpen: this.cu.uOpen, uPop: { value: 0 } };
  this.lat = this.latTex(); this.latV = -1;
  this.carMat = (lat, str, spin) => new THREE.ShaderMaterial({ uniforms: { ...u, ...this.oc, uLat: { value: lat }, uStr: { value: str }, uSpin: spin || { value: 0 } }, side: THREE.DoubleSide, vertexShader: `precision highp sampler3D;
      attribute vec4 nk, ca; uniform sampler3D uLat; uniform float uStr; varying vec3 vP,vN,vW; varying vec4 vC; varying float vK,vS;
      vec3 lat(vec3 p){ vec3 g=(p-${v3(LO)})/${v3(HI.map((h, i) => h - LO[i]))}; const vec3 D=vec3(${NX}.,${NY}.,${NZ}.); return texture(uLat,(clamp(g,0.,1.)*(D-1.)+.5)/D).xyz; }
      float h3(vec3 p){ return fract(sin(dot(floor(p),vec3(12.99,78.23,37.72)))*43758.55); }
      void main(){ vec3 p=position, n=normalize(nk.xyz); vP=p; vK=nk.w; vC=ca; vS=0.;
        if(uStr>0.){ vec3 d=lat(p); vec2 e=vec2(.13,0.); vec3 X=(lat(p+e.xyy)-lat(p-e.xyy))/.26, Y=(lat(p+e.yxy)-lat(p-e.yxy))/.26, Z=(lat(p+e.yyx)-lat(p-e.yyx))/.26; vS=length(X)+length(Y)+length(Z);
          float cr=min(vS,1.6)*.034; p+=d+(vec3(h3(position*23.),h3(position*23.+7.),h3(position*23.+13.))-.5)*cr; X.x+=1.; Y.y+=1.; Z.z+=1.; n=normalize(cross(Y,Z)*n.x+cross(Z,X)*n.y+cross(X,Y)*n.z+vec3(1e-5)); }
        vec4 w=modelMatrix*vec4(p,1.); vW=w.xyz; vN=mat3(modelMatrix)*n; gl_Position=projectionMatrix*viewMatrix*w; }`, fragmentShader: C0 + ENV + CRACK + `
      uniform float uDirt,uBrake,uLampOn,uSpin,uRain,uLamp; uniform vec4 uGl; uniform sampler2D tDec; varying vec3 vP,vN,vW; varying vec4 vC; varying float vK,vS;
      void main(){ int k=int(vK+.5); vec3 V=normalize(uCam-vW), n=normalize(vN); float dist=distance(uCam,vW);
        vec3 fn=normalize(cross(dFdx(vW),dFdy(vW))); if(dot(fn,V)<0.) fn=-fn; if(dot(n,V)<0.) n=-n; n=normalize(mix(n,fn,smoothstep(.12,.8,vS)*.85));
        vec3 col=pow(vC.rgb,vec3(2.2)); float ao=vC.a, coat=.0, F0=.04, lod=1.5; vec3 em=vec3(0.);
        float g1=N(vP.zy*1.7+vP.x), g2=N(vP.xz*6.+vP.y*3.);
        if(k==1){ coat=1.; bool low=vC.b>vC.r*1.6; col=low?vec3(.010,.045,.150):vec3(.56,.57,.55); if(vC.r>vC.b*2.) col=vC.rgb*vC.rgb*.6;
          float ax=abs(vP.x); if(ax>.60&&vP.z>-.62&&vP.z<.80&&vP.y>.33&&vP.y<.98){ vec2 q=vec2((vP.z+.55)/1.22,(.965-vP.y)/.60); if(vP.x>0.) q.x=1.-q.x; if(q.x>0.&&q.x<1.&&q.y>0.&&q.y<1.){ vec4 d=texture2D(tDec,q); col=mix(col,lin(d.rgb)*.66,d.a); } }
          col=mix(col,vec3(.72,.20,.015),low?smoothstep(.022,.018,abs(vP.y-(.835-.03*vP.z)))*step(.6,ax):0.); }
        else if(k==0){ col=col*.55+.010; coat=.25; lod=4.; }
        else if(k==2){ float r=length(vP.yz); if(uSpin>0.){ float b=uSpin; ao=mix(ao,.62,b); col=mix(col,vec3(.20),b*.75); n=normalize(mix(n,normalize(vN*vec3(1.)),b)); } F0=.42; coat=.9; lod=3.; col*=.5; }
        else if(k==3){ col=vec3(.020)*(.7+.6*g2); coat=.30; lod=5.; }
        else if(k==4){ float on=uLampOn*step(vS,.55); em=vec3(1.,.93,.78)*on*(1.2+uLamp*4.)*(.5+.5*max(dot(V,normalize(vN)),0.)); col=vec3(.4); coat=1.; }
        else if(k==5){ float on=step(vS,.7); em=vec3(1.,.035,.015)*on*(.16+uBrake*2.6)*step(vC.g,vC.r*.7); coat=1.; }
        else { col=vec3(.012,.015,.016); coat=1.; F0=.10; lod=1.6; vec4 z=uGl; bool side=abs(vP.x)>.60&&vP.z>-.5&&vP.z<1.45; float br=side?(vP.x<0.?z.y:z.z):vP.z>1.?z.w:0.; if(br>.5) discard;
          if(z.x>.5&&vP.z<.1&&!side){ float cr=crack(vec2(vP.x,vP.y*1.35)); col=mix(col,vec3(.30,.33,.34)*uSun,cr*.8); } }
        // mud thrown up from the wheels, then bare metal where the skin has torn and folded
        float mud=smoothstep(1.02,.25,vP.y+.45*(g1-.5))*uDirt*(.4+.9*g2); if(k==6) mud*=.5; if(k>3&&k<6) mud*=.35; if(uSpin>0.) mud*=.6; col=mix(col,vec3(.075,.057,.036),clamp(mud,0.,.92)); coat*=1.-clamp(mud,0.,.9)*.72;
        float sc=k==1?smoothstep(.55,1.0,vS+(g2-.5)*.9+(N(vP.zy*vec2(3.,31.))-.5)*.5):0.; col=mix(col,vec3(.17,.165,.16)*(.6+.6*g2),sc); coat=mix(coat,.45,sc); F0=mix(F0,.30,sc); ao*=1.-.5*smoothstep(.4,1.8,vS);
        vec2 wb=vec2(N(vP.xz*31.+vP.y*17.),N(vP.zy*29.+vP.x*13.))-.5; n=normalize(n+vec3(wb.x,0.,wb.y)*.22*uWet*smoothstep(16.,3.,dist)*coat);
        float up=n.y*.5+.5; vec3 irr=uSun*mix(vec3(.10,.10,.085),vec3(1.05,1.07,1.10),up*up*up)*mix(.72,1.12,uOpen)*ao; float nv=max(dot(n,V),0.), F=F0+(1.-F0)*pow(1.-nv,5.)*.9; vec3 r=reflect(-V,n);
        vec3 c=col*irr*1.45+env(r,lod+vS*1.5)*F*coat*(.35+.65*ao)*(k==1?1.5:1.)+em; if(k==1||k==6) c+=uSun*.05*coat*pow(max(r.y,0.),24.)*uOpen;
        gl_FragColor=vec4(fogIt(c,vW),0.); }` });
  this.ext = {}; this.body = new THREE.Group(); const cm = this.cmat = this.carMat(this.lat, 1); for (const k in this.cg) if (k !== 'wheel') this.ext[k] = add(this.cg[k], cm, 1);
  this.whl = [0, 1, 2, 3].map(() => { const sp = { value: 0 }, o = add(this.cg.wheel, this.carMat(this.lat, 0, sp), 1); o.sp = sp; return o; });
  // 3D trees
  const tm = off => new THREE.ShaderMaterial({ uniforms: { ...u, uOpen: this.cu.uOpen, tT: { value: this.tx.twigs }, tB: { value: this.tx.bark } }, side: THREE.DoubleSide, alphaToCoverage: true, vertexShader: C0 + `attribute vec4 aL,i0,i1,i2,iP; varying vec2 vU; varying vec3 vW; varying vec4 vI; varying float vY,vC;
      float hh(vec2 p){ return fract(sin(dot(floor(p),vec2(12.99,78.23)))*43758.55); }
      void main(){ vec3 p=position; if(aL.g>.5){ if(p.y<.35&&length(p.xz)<.9) p.y-=1.6; float rr=length(p.xz); p.xz*=mix(iP.z*(1.+.5*exp(-max(p.y,0.)*2.6)),1.,smoothstep(.45,1.1,rr)); } vU=uv; vC=0.; float cut=abs(iP.w); if(cut>0.){ float j=cut*(1.+.55*hh(vec2(atan(p.x,p.z)*5.,3.))); if(iP.w>0.){ if(p.y<j){ if(aL.g<.5) p=vec3(0.,cut,0.); p.y=j; p.xz*=.8; vC=1.; } } else { if(aL.g<.5) p=vec3(0.); else if(p.y>j){ if(length(p.xz)>.6) p.xz*=0.; p.y=j; vC=1.; } } }
        vec4 q=vec4(p,1.); vec3 w=vec3(dot(i0,q),dot(i1,q),dot(i2,q)); float y=p.y*.06; if(iP.w==0.){ float ph=w.x*.13+w.z*.17; w.xz+=vec2(.8,.6)*(sin(uTime*1.3+ph)+.5*sin(uTime*3.1+ph*2.3))*y*y*.12*(1.+(1.-aL.g)*.6*sin(uTime*5.+p.x*3.)); }
        vW=w; vY=p.y; vI=vec4(aL.r*2.125,aL.g,iP.x,iP.y); gl_Position=projectionMatrix*viewMatrix*vec4(w,1.); }`, fragmentShader: C0 + View.LAMP + `uniform sampler2D tT,tB; varying vec2 vU; varying vec3 vW; varying vec4 vI; varying float vY,vC;
      void main(){ float dz=fract(52.98*fract(dot(gl_FragCoord.xy,vec2(.0671,.00584)))); if(dz>vI.z) discard; vec3 c; float a=1.; float l=vI.x;
        if(vI.y>.5){ c=lin(texture2D(tB,vU).rgb)*.95; float moss=smoothstep(.45,.75,N(vec2(vU.x*.7,vU.y*.4)))*smoothstep(3.5,0.,vY); c=mix(c,vec3(.045,.065,.018),moss*.7); c*=.55; c=mix(c,vec3(.52,.36,.17)*(.55+.8*N(vU*vec2(37.,2.))),smoothstep(.55,1.,vC)); l=l*1.1+.10; }
        else { vec4 t=texture2D(tT,vec2((clamp(vU.x,.002,.998)+${off}.)*.5,vU.y),-.7); a=clamp((t.a-.38)/max(fwidth(t.a),.0001)+.5,0.,1.); if(a<.15) discard; c=lin(t.rgb)*mix(vec3(.72,.90,.70),vec3(1.02,1.0,.74),vI.w)*1.25; l=l*1.5+.05; }
        c*=l*2.1*uSun; c+=c/max(l,.2)*lamp(vW)*.5; gl_FragColor=vec4(fogIt(c,vW),a); }` });
  const m0 = tm(0), m1 = tm(1); this.t3 = KINDS.map(k => { const o = add(this.tg[k], k[0] === 's' ? m1 : m0); o.renderOrder = -2; return o; }); this.near3d = 13; this.r3 = 26; this.flag = [];
  // particles
  const n = this.pn = 460, g = new THREE.InstancedBufferGeometry(); g.setAttribute('position', new THREE.BufferAttribute(new Float32Array([-1, -1, 0, 1, -1, 0, 1, 1, 0, -1, 1, 0]), 3)); g.setIndex([0, 1, 2, 0, 2, 3]); this.pa = ['iA', 'iB', 'iD'].map(k => { const a = new THREE.InstancedBufferAttribute(new Float32Array(n * 4), 4); a.setUsage(THREE.DynamicDrawUsage); g.setAttribute(k, a); return a; }); g.instanceCount = 0; this.parts = [];
  const pm = add(g, new THREE.ShaderMaterial({ uniforms: u, transparent: true, depthWrite: false, side: THREE.DoubleSide, ...View.KEEPA, vertexShader: `attribute vec4 iA,iB,iD; varying vec2 vQ; varying vec4 vC; varying vec3 vW; varying vec2 vD; void main(){ float c=cos(iD.y),s=sin(iD.y); vec2 q=position.xy; vQ=q; if(iD.x>.5) q.y*=iD.z; q=vec2(q.x*c-q.y*s,q.x*s+q.y*c)*iA.w; vec4 v=viewMatrix*vec4(iA.xyz,1.); vW=iA.xyz; v.xy+=q; vC=iB; vC.a*=smoothstep(.5,2.2,-v.z); vD=iD.xw; gl_Position=projectionMatrix*v; }`, fragmentShader: C0 + `varying vec2 vQ; varying vec4 vC; varying vec3 vW; varying vec2 vD; void main(){ float a=vC.a; if(vD.x<.5){ float r=dot(vQ,vQ); if(r>1.) discard; float k=N(vQ*.05+vD.y)*.6+N(vQ*.16+vD.y*3.)*.4; a*=(1.-r)*(1.-r)*smoothstep(.22,.72,k+.32*(1.-r)); } vec3 c=vD.x>1.5?vC.rgb:vC.rgb*uSun; gl_FragColor=vec4(vD.x>1.5?c:fogIt(c,vW),a); }` })); pm.renderOrder = 1001; pm.layers.set(0); this.pg = g;
  const bx = new THREE.BoxGeometry(.09, 1, .09), nc = bx.getAttribute('position').count; bx.setAttribute('nk', new THREE.BufferAttribute(new Int8Array(nc * 4).map((_, i) => i % 4 < 3 ? bx.getAttribute('normal').array[(i >> 2) * 3 + i % 4] * 120 : 0), 4)); bx.setAttribute('ca', new THREE.BufferAttribute(new Uint8Array(nc * 4).map((_, i) => [150, 128, 100, 220][i % 4]), 4, true)); this.postG = bx; this.lm = new Map();
  this.cp = new V3(); this.cl = new V3(); this.cy = null; this.cv = new V3(); this.tv = null; this.cq = { i: 0 }; this.jolt = 0;
};

const carM = new M4(), t1 = new M4(), t2 = new M4(), q1 = new THREE.Quaternion(), pose = (o, m) => { const { R, U, B } = o, p = o.p; return m.set(R[0], U[0], B[0], p[0], R[1], U[1], B[1], p[1], R[2], U[2], B[2], p[2], 0, 0, 0, 1); }, put = (o, m) => { o.matrixWorld.copy(m); o.matrix.copy(m); };
P.puff = function (o) { if (this.parts.length < this.pn) this.parts.push(o); };

// place the car, its loose bits, the trees around the camera and the particles
P.drawOut = function (dt, car, st) {
  const D = car.C, u = this.u, cam = u.uCam.value; pose(car, carM); if (this.latV !== D.ver) { this.latV = D.ver; this.latSet(this.lat, D.u); }
  const show = st.cam !== 'cockpit', off = t2.makeTranslation(0, OFF, 0).clone(), base = carM.clone().multiply(off); for (const k in this.ext) { const o = this.ext[k]; o.visible = show && D.parts[k] !== 0; put(o, base); }
  if (D.hoodPop && D.parts.hood) { const h = [.965, -.89]; put(this.ext.hood, base.clone().multiply(t1.makeTranslation(0, h[0], h[1])).multiply(t2.makeRotationX(D.hood)).multiply(t1.makeTranslation(0, -h[0], -h[1]))); }
  car.w.forEach((w, i) => { const o = this.whl[i]; o.visible = show && !w.off; if (w.off) return; o.sp.value = sstep(14, 60, Math.abs(w.om)); const y = -.17 - .24 + Math.max(-.02, w.c) - (w.flat ? .035 : 0); const m = carM.clone().multiply(t1.makeTranslation(w.x + w.ux, y + w.uy, w.z + w.uz)).multiply(t2.makeRotationY(-(w.front ? car.steer : 0) - w.toe)).multiply(t1.makeRotationZ(w.camb)).multiply(t2.makeRotationX(-w.spin % 6.28318)); if (i & 1) m.multiply(t1.makeRotationY(Math.PI)); put(o, m); });
  const g = D.glass; this.oc.uGl.value.set(g.wind, g.left, g.right, g.rear); this.crk.value = g.wind; this.oc.uBrake.value = st.brake; this.oc.uLampOn.value = 1; const dirty = car.w.some(w => w.load && w.surf !== 'tar') ? .02 : .0025; this.oc.uDirt.value = Math.min(.95, this.oc.uDirt.value + dirty * dt * car.speed * .2);
  u.uCar.value.set(car.p[0], car.p[2], -car.B[0], -car.B[2]); u.uCarY.value = car.p[1] + OFF; u.uLamp.value = D.front > .45 ? 0 : st.lamp;
  // panels, wheels and posts on the loose
  for (const [o, m] of this.lm) if (!D.loose.includes(o)) { this.scene.remove(m); if (m.lat) m.lat.dispose(); m.material.dispose(); this.lm.delete(o); }
  for (const o of D.loose) { let m = this.lm.get(o); if (!m) { if (o.kind === 'post') m = this.addOut(this.postG, this.carMat(this.lat, 0)); else if (o.kind === 'wheel') m = this.addOut(this.cg.wheel, this.carMat(this.lat, 0), 1); else { const l = this.latTex(); this.latSet(l, o.u); m = this.addOut(this.cg[o.kind], this.carMat(l, 1), 1); m.lat = l; } this.lm.set(o, m); }
    pose(o, t1); if (o.kind === 'post') t1.multiply(t2.makeScale(1, o.len, 1)); else if (o.kind === 'wheel') { if (o.side > 0) t1.multiply(t2.makeRotationY(Math.PI)); } else t1.multiply(t2.makeTranslation(-o.c[0], -o.c[1] + OFF, -o.c[2])); put(m, t1); }
  this.trees3(dt, car, cam); this.fx(dt, car, st);
};
P.trees3 = function (dt, car, cam) {
  const T = this.T, S = T.solid, L = [], W = this.cam.matrixWorld.elements, s0 = car.s - 60; let lo = 0, hi = S.length; while (lo < hi) { const m = lo + hi >> 1; if (S[m].s < s0) lo = m + 1; else hi = m; }
  const cnt = {}; KINDS.forEach(k => cnt[k] = 0);
  const add = (o, m, fade, cut) => { const k = CELLS[o.t.cell][0], g = this.tg[k], i = cnt[k]; if (i >= CAP) return; cnt[k]++; const e = m.elements; for (let r = 0; r < 3; r++) g.getAttribute('i' + r).array.set([e[r], e[r + 4], e[r + 8], e[r + 12]], i * 4); g.getAttribute('iP').array.set([fade, (o.t.tint * 3.7) % 1, clamp(o.r / (g.R0 * o.h / g.H), .3, 1.4), cut], i * 4); };
  for (const o of this.flag) this.setN(o, o.broken ? 2 : 0); this.flag.length = 0; const st = [];
  for (let i = lo; i < S.length && S[i].s < car.s + 75; i++) { const o = S[i]; if (o.rock) continue; const dx = o.x - cam.x, dz = o.z - cam.z, d = Math.hypot(dx, dz); if (o.broken) { this.setN(o, 2); this.flag.push(o); if (d < 40) st.push([d, o]); continue; } const f = -(dx * W[8] + dz * W[10]); if (d < 44 && f > -4) L.push([d, o]); }
  L.sort((a, b) => a[0] - b[0]); const K = Math.max(3, this.near3d - D3(car)), want = clamp(L.length > K ? L[K][0] : 40, 9, 40); this.r3 += (want - this.r3) * Math.min(1, dt * 6); const R = Math.min(this.r3, want + .5);
  const mat = (o, sc) => { const a = (o.t.tint * 97) % 6.283, H = this.tg[CELLS[o.t.cell][0]].H; sc = o.h / H; const sh = o.shake ? o.shake * .035 * Math.sin(this.u.uTime.value * 21) : 0; return new M4().makeTranslation(o.x, o.y - .22, o.z).multiply(t2.makeRotationZ(sh)).multiply(t1.makeRotationY(a)).multiply(t2.makeScale(sc, sc, sc)); };
  for (const [d, o] of L) { if (d > R) break; const f = 1 - sstep(R * .86, R, d); add(o, mat(o), f, 0); this.setN(o, f); this.flag.push(o); }
  st.sort((a, b) => a[0] - b[0]); for (const [, o] of st.slice(0, 5)) add(o, mat(o), 1, -.34 / (o.h / this.tg[CELLS[o.t.cell][0]].H));
  for (const r of car.C.rods) { const d = Math.hypot(r.p[0] - cam.x, r.p[2] - cam.z); if (d > 70) continue; const o = r.o, H = this.tg[CELLS[o.t.cell][0]].H, sc = o.h / H; pose(r, t1); add(o, t1.clone().multiply(t2.makeTranslation(0, -r.h * .34 - .34, 0)).multiply(new M4().makeRotationY((o.t.tint * 97) % 6.283)).multiply(new M4().makeScale(sc, sc, sc)), 1, .34 / sc); }
  KINDS.forEach(k => { const g = this.tg[k]; g.instanceCount = cnt[k]; if (cnt[k]) for (const n of ['i0', 'i1', 'i2', 'iP']) g.getAttribute(n).needsUpdate = true; }); this.t3.forEach((o, i) => o.visible = cnt[KINDS[i]] > 0);
};
const D3 = car => Math.min(6, car.C.rods.length);
P.setN = function (o, v) { const c = this.chunks[o.t.ch], a = c.trees.geometry.getAttribute('iN'); if (a.array[o.t.ix] !== v) { a.array[o.t.ix] = v; a.needsUpdate = true; } };
P.restage = function () { for (const o of this.T.solid) if (!o.rock) this.setN(o, 0); this.flag.length = 0; this.oc.uDirt.value = .15; this.posts.forEach(p => this.dropPost(p, 0)); this.parts.length = 0; };
P.dropPost = function (p, down) { const a = this.chunks[p.c].props.geometry.getAttribute('position'), d = down ? -60 : 60; if (!!p.gone === !!down) return; p.gone = down; for (let i = p.a; i < p.b; i++) a.array[i * 3 + 1] += d; a.needsUpdate = true; };

P.fxEvent = function (e, car) {
  const [k, a, b] = e, p = car.p, v = car.v, j = s => (rnd() - .5) * s, nose = z => [0, 1, 2].map(i => p[i] + car.B[i] * z + car.U[i] * -.1);
  if (k === 'hit') this.jolt = Math.min(1.5, this.jolt + a * .10);
  if (k === 'crunch') { const q = car.C.near0 || nose(-1.7); for (let i = 0; i < Math.min(26, a * 2); i++) this.puff({ x: q[0] + j(1.4), y: q[1] + j(.6), z: q[2] + j(1.4), vx: v[0] * .4 + j(7), vy: 1 + rnd() * 4, vz: v[2] * .4 + j(7), s: .005 + rnd() * rnd() * .016, l: 1 + rnd(), c: rnd() < .3 ? [.42, .43, .42] : rnd() < .5 ? [.02, .05, .15] : [.03, .03, .03], a: 1, k: 1, g: 9.8, str: 1.5 + rnd() * 2 }); }
  if (k === 'snap' || k === 'shed') { for (let i = 0; i < (k === 'snap' ? 46 : 16); i++) this.puff({ x: a.x + j(.5), y: a.y + .3 + rnd() * .5, z: a.z + j(.5), vx: v[0] * .35 + j(6), vy: 1 + rnd() * 4.5, vz: v[2] * .35 + j(6), s: .004 + rnd() * rnd() * .013, l: 1.2 + rnd(), c: rnd() < .7 ? [.50, .34, .16] : [.10, .075, .05], a: 1, k: 1, g: 9.8, str: 3 + rnd() * 7 });
    for (let i = 0; i < 60; i++) { const h = 1.5 + rnd() * a.h * .7; this.puff({ x: a.x + j(3.4), y: a.y + h, z: a.z + j(3.4), vx: j(1.2), vy: -rnd() * 2, vz: j(1.2), s: .005 + rnd() * .010, l: 1.8 + rnd() * 1.5, c: rnd() < .4 ? [.75, .8, .82] : [.07, .10, .035], a: .85, k: 1, g: 4.5, str: 1 + rnd() * 2.4 }); } }
  if (k === 'glass') { const x = a === 'left' ? -.75 : a === 'right' ? .75 : 0, z = a === 'rear' ? 1.6 : a === 'wind' ? -.5 : .3; for (let i = 0; i < (a === 'wind' ? 14 : 46); i++) { const q = [0, 1, 2].map(n => p[n] + car.R[n] * (x + j(.3)) + car.U[n] * (.5 + j(.3)) + car.B[n] * (z + j(.9))); this.puff({ x: q[0], y: q[1], z: q[2], vx: v[0] * .6 + j(4) + car.R[0] * x * 3, vy: rnd() * 2.5, vz: v[2] * .6 + j(4) + car.R[2] * x * 3, s: .008 + rnd() * .012, l: 1.4, c: [.55, .68, .68], a: .9, k: 1, g: 9.8, str: 1 }); } }
  if (k === 'spark') for (let i = 0; i < 3; i++) this.puff({ x: a, y: b + .03, z: e[3], vx: v[0] * .6 + j(3), vy: .5 + rnd() * 2, vz: v[2] * .6 + j(3), s: .008, l: .25 + rnd() * .3, c: [3.2, 1.7, .5], a: 1, k: 2, g: 9.8, str: 5 });
  if (k === 'post') this.dropPost(a, 1);
  if (k === 'thud' && b > 30) this.jolt = Math.min(1, this.jolt + Math.min(.4, a * b * .0004));
};
P.fx = function (dt, car, st) {
  const v = car.v, sp = car.speed, q = this.parts, out = st.cam !== 'cockpit', j = s => (rnd() - .5) * s, F = this.u.uFog.value;
  if (out) for (const w of car.w) if (w.load > 0 && !w.off && sp > 5) { // spray and dirt off each tyre
    const wet = w.surf === 'tar' || w.surf === 'water', rate = (w.surf === 'water' ? 95 : w.surf === 'tar' ? 34 : 30) * Math.min(1.5, sp / 24) * (1 + Math.min(2, w.slip)) * dt; let n = Math.floor(rate + rnd()); while (n-- > 0) { const c = wet ? [.62, .66, .68] : [.20, .16, .115]; this.puff({ x: w.gx + j(.25), y: w.gy + .08, z: w.gz + j(.25), vx: v[0] * .42 + j(1.6), vy: .7 + rnd() * (w.surf === 'water' ? 3.2 : 1.3), vz: v[2] * .42 + j(1.6), s: .10 + rnd() * .12, gr: 1.2 + sp * .035, l: .45 + rnd() * .45, c, a: (wet ? .20 : .26) * Math.min(1, sp / 16), k: 0, g: 1.5 }); }
    if (!wet && rnd() < dt * 26 * Math.min(1.5, .3 + w.slip)) this.puff({ x: w.gx, y: w.gy + .1, z: w.gz, vx: v[0] * .3 + j(3) - v[0] / sp * 3, vy: 2 + rnd() * 3.5, vz: v[2] * .3 + j(3) - v[2] / sp * 3, s: .012 + rnd() * .03, l: 1.1, c: [.06, .045, .03], a: 1, k: 1, g: 9.8, str: 1 + rnd() }); }
  const D = car.C; if (D.smoke > .05 && rnd() < dt * 34 * D.smoke) { const o = [0, 1, 2].map(i => car.p[i] + car.B[i] * -1.35 + car.U[i] * .25 + car.R[i] * j(.7)), d = D.dead ? .10 : .62; this.puff({ x: o[0], y: o[1], z: o[2], vx: v[0] * .5 + j(.5), vy: 1.1 + rnd(), vz: v[2] * .5 + j(.5), s: .16, gr: .75, l: 1.6 + rnd() * 1.2, c: rnd() < .5 ? [d, d, d] : [.55, .57, .58], a: .26 * D.smoke, k: 0, g: -.9 }); }
  const [A, B, E] = this.pa.map(a => a.array); let n = 0; const wx = 1.4, wz = .8, T = this.T, gy = car.w[0].gy || 0;
  for (let i = q.length - 1; i >= 0; i--) { const p = q[i]; p.t = (p.t || 0) + dt; if (p.t > p.l) { q[i] = q[q.length - 1]; q.pop(); continue; } const dr = Math.exp(-dt * (p.k ? .35 : 1.9)); p.vx = p.vx * dr + (p.k ? 0 : wx * dt); p.vz = p.vz * dr + (p.k ? 0 : wz * dt); p.vy = p.vy * dr - p.g * dt; p.x += p.vx * dt; p.y += p.vy * dt; p.z += p.vz * dt; p.r = (p.r == null ? rnd() * 6.28 : p.r) + (p.k === 1 ? 9 : .4) * dt; if (p.k && p.y < gy - 2.5) p.t = 99;
    const f = p.t / p.l, s = p.s + (p.gr || 0) * p.t; A.set([p.x, p.y, p.z, s], n * 4); B.set([p.c[0], p.c[1], p.c[2], p.a * (p.k ? 1 - f * f * f : Math.min(1, f * 7) * (1 - f))], n * 4); E.set([p.k, p.r, p.str || 1, i * .137 + p.l], n * 4); n++; }
  this.pg.instanceCount = n; this.pa.forEach(a => { a.needsUpdate = true; a.clearUpdateRanges(); a.addUpdateRange(0, n * 4); }); void F; void T;
};

// ---------- cameras ----------
P.camera = function (dt, car, mode, time) {
  const p = car.p, v = car.v, B = car.B, T = this.T, sp = Math.hypot(v[0], v[2]), por = this.portrait, up = new V3(0, 1, 0), m = new M4(); this.jolt *= Math.exp(-dt * 5); const J = this.jolt, nz = (f, k) => Track.noise(time * f, k) - .5; let fov = this.fov;
  if (mode === 'bonnet') { pose(car, m); m.multiply(t1.makeTranslation(0, 1.27 + OFF, -.70)).multiply(t2.makeRotationX(-.085 + nz(.2, .3) * .03 * J)).multiply(t1.makeRotationZ(nz(.23, .8) * (.01 + .1 * J))); }
  else {
    const g = (x, z) => { this.cq.i = car.pq.i; T.project(x, z, this.cq); return T.height(x, z, this.cq.s, this.cq.d); };
    if (mode === 'tv') {
      const t = this.tv; if (!t || Math.abs(t.s - car.s) > 75 || car.s > t.s + 34 || this.newCam) { const s = Math.min(T.length - 20, car.s + (sp > 6 ? 42 : 9)), o = T.at(s, {}), i = Math.min(T.N - 1, s / DS | 0), sd = T.kap[i] > 0 ? -1 : 1, d = sd * (HW + 2.0), x = o.x + Math.cos(o.h) * d, z = o.z + Math.sin(o.h) * d; this.tv = { s, p: new V3(x, g(x, z) + 1.0 + rnd() * 1.1, z) }; this.cl.fromArray(p); }
      this.cl.lerp(t1v.fromArray(p).setY(p[1] + .1), Math.min(1, dt * 11)); this.cp.copy(this.tv.p); const d = this.cp.distanceTo(this.cl); fov = clamp(2 * Math.atan(3.4 / Math.max(3, d)) * 57.3, 11, por ? 78 : 58); this.cl.y += nz(.12, .2) * .04;
    } else {
      const hv = Math.atan2(v[0], -v[2]), hc = Math.atan2(-B[0], B[2]), wrap = a => Math.atan2(Math.sin(a), Math.cos(a)), fw = sp > 3 && v[0] * -B[0] + v[2] * -B[2] > -1; let want = fw ? hv + wrap(hc - hv) * .35 : hc; if (this.cy == null || this.newCam) { this.cy = hc; this.cdy = p[1]; } const k = sp > 3 ? 4.2 : car.C.hot || car.U[1] < .6 ? .1 : 1.1; this.cy += clamp(wrap(want - this.cy), -1.6, 1.6) * Math.min(1, dt * k); this.cdy += (p[1] - this.cdy) * Math.min(1, dt * 9);
      this.lag = (this.lag || 0) + (clamp(-(car.gz || 0), -14, 14) * .035 - (this.lag || 0)) * Math.min(1, dt * 4); const D = (por ? 6.6 : 4.9) + sp * .018 + this.lag, dx = Math.sin(this.cy), dz = -Math.cos(this.cy); this.cp.set(p[0] - dx * D, this.cdy + (por ? 1.75 : 1.22), p[2] - dz * D); this.cp.y = Math.max(this.cp.y, g(this.cp.x, this.cp.z) + .55); this.cl.set(p[0] + dx * 2.4, this.cdy + .42, p[2] + dz * 2.4); fov = this.fov * (1 + .10 * sstep(12, 42, sp)) * (por ? .92 : 1);
      const sk = (.012 * sp / 40 + .12 * J); this.cp.x += nz(1.1, .1) * sk; this.cp.y += nz(1.3, .5) * sk; this.cp.z += nz(1.2, .9) * sk;
    }
    m.lookAt(this.cp, this.cl, up).setPosition(this.cp); m.multiply(t1.makeRotationZ(nz(.9, .6) * .05 * J));
  }
  if (this.newCam) { this.first = 2; this.newCam = 0; } if (Math.abs(this.cam.fov - fov) > .02) { this.cam.fov = fov; this.cam.updateProjectionMatrix(); } return m;
};
const t1v = new V3();
})(window);
