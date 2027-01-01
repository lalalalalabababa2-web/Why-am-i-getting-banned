// Geometry builder: bevelled boxes and lathed shapes merged into one buffer, with per-vertex colour and four extra channels.
import * as T from 'three';
import {clamp} from './util.js';
const V=new T.Vector3(),NM=new T.Matrix3(),I=new T.Matrix4();
function cuts(h,b,seg){const n=seg?Math.max(1,Math.round((h-b)*2/seg)):1,a=b>0?[-h]:[];for(let i=0;i<=n;i++)a.push(-h+b+(h-b)*2*i/n);if(b>0)a.push(h);return a}
export class Geo{
  constructor(){this.p=[];this.n=[];this.u=[];this.c=[];this.e=[];this.i=[]}
  box(x,y,z,w,h,d,o={}){ // centre, full size
    const H=[w/2,h/2,d/2],b=Math.min(o.b??.01,H[0]*.9,H[1]*.9,H[2]*.9),L=H.map(k=>cuts(k,b,o.seg)),C=[x,y,z],col=o.c||[1,1,1],e=o.e||[0,0,0,0],us=o.uv??1,m=o.m;
    if(m)NM.getNormalMatrix(m);
    for(let a=0;a<3;a++)for(const s of[1,-1]){if(o.skip?.includes((s>0?'+':'-')+'xyz'[a]))continue;
      const ua=(a+1)%3,va=(a+2)%3,A=L[ua],B=L[va],base=this.p.length/3;
      for(const v of B)for(const u of A){const q=[0,0,0];q[a]=s*H[a];q[ua]=u;q[va]=v;
        const k=q.map((t,i)=>clamp(t,-H[i]+b,H[i]-b));let n=q.map((t,i)=>t-k[i]),l=Math.hypot(...n);if(l<1e-9){n=[0,0,0];n[a]=s;l=1}n=n.map(t=>t/l);
        const P=b>0?k.map((t,i)=>t+n[i]*b+C[i]):q.map((t,i)=>t+C[i]);
        this.u.push(...(a==0?[P[2]*us,P[1]*us]:a==1?[P[0]*us,P[2]*us]:[P[0]*us,P[1]*us]));
        if(m){V.set(...P).applyMatrix4(m);this.p.push(V.x,V.y,V.z);V.set(...n).applyMatrix3(NM).normalize();this.n.push(V.x,V.y,V.z)}else{this.p.push(...P);this.n.push(...n)}
        this.c.push(...col);this.e.push(...e)}
      const W=A.length;for(let j=0;j<B.length-1;j++)for(let i=0;i<W-1;i++){const q=base+j*W+i;s>0?this.i.push(q,q+1,q+W+1,q,q+W+1,q+W):this.i.push(q,q+W+1,q+1,q,q+W,q+W+1)}}
    return this}
  add(g,o={}){const m=o.m||I,base=this.p.length/3,P=g.attributes.position,Nn=g.attributes.normal,U=g.attributes.uv,col=o.c||[1,1,1],e=o.e||[0,0,0,0],su=o.su??1,sv=o.sv??1;NM.getNormalMatrix(m);
    for(let i=0;i<P.count;i++){V.fromBufferAttribute(P,i).applyMatrix4(m);this.p.push(V.x,V.y,V.z);V.fromBufferAttribute(Nn,i).applyMatrix3(NM).normalize();this.n.push(V.x,V.y,V.z);this.u.push(U.getX(i)*su,U.getY(i)*sv);this.c.push(...col);this.e.push(...e)}
    if(g.index)for(let i=0;i<g.index.count;i++)this.i.push(base+g.index.getX(i));else for(let i=0;i<P.count;i++)this.i.push(base+i);return this}
  cyl(x,y,z,r0,r1,h,o={}){ // axis: y by default, or 'x' / 'z'
    const m=new T.Matrix4();if(o.ax=='z')m.makeRotationX(-Math.PI/2);if(o.ax=='x')m.makeRotationZ(Math.PI/2);if(o.rot)m.multiply(o.rot);m.setPosition(x,y,z);if(o.m)m.premultiply(o.m);
    return this.add(new T.CylinderGeometry(r1,r0,h,o.n||14,o.hs||1,!!o.open),{...o,m})}
  ball(x,y,z,r,o={}){const m=new T.Matrix4().makeScale(...(o.s||[1,1,1]));m.setPosition(x,y,z);if(o.m)m.premultiply(o.m);return this.add(new T.SphereGeometry(r,o.n||18,o.n2||12,0,Math.PI*2,0,o.th||Math.PI),{...o,m})}
  ring(x,y,z,R,r,o={}){const m=new T.Matrix4();if(o.ax!='z')m.makeRotationX(Math.PI/2);m.setPosition(x,y,z);if(o.m)m.premultiply(o.m);return this.add(new T.TorusGeometry(R,r,8,o.n||20),{...o,m})}
  build(){const g=new T.BufferGeometry(),f=(n,a,s)=>g.setAttribute(n,new T.Float32BufferAttribute(a,s));f('position',this.p,3);f('normal',this.n,3);f('uv',this.u,2);f('color',this.c,3);f('ext',this.e,4);g.setIndex(this.i);return g}
}
