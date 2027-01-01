// Collision, ray casting, baked light, navigation and the static meshes of one arena.
import * as T from 'three';
import {Geo} from './geo.js';
import {SCALE} from './tex.js';
import {clamp,rng} from './util.js';
const CS=2;
export class World{
  constructor(def){this.def=def;const S=this.solids=def.B.filter(b=>b.solid).map(b=>({x0:b.x-b.w/2,x1:b.x+b.w/2,y0:b.y-b.h/2,y1:b.y+b.h/2,z0:b.z-b.d/2,z1:b.z+b.d/2,mat:b.mat,nav:b.nav,see:!b.hide||b.h>1.2,q:0}));
    this.ox=-36;this.oz=-34;this.nx=36;this.nz=34;this.g=Array.from({length:this.nx*this.nz},()=>[]);this.stamp=0;this.hit={t:0,nx:0,ny:0,nz:0,mat:''};
    for(const b of S)for(let z=this.cz(b.z0);z<=this.cz(b.z1);z++)for(let x=this.cx(b.x0);x<=this.cx(b.x1);x++)this.g[z*this.nx+x].push(b)}
  cx(x){return clamp((x-this.ox)/CS|0,0,this.nx-1)}cz(z){return clamp((z-this.oz)/CS|0,0,this.nz-1)}
  ray(ox,oy,oz,dx,dy,dz,max){ // nearest solid along a ray, or null
    const ix=1/(dx||1e-9),iy=1/(dy||1e-9),iz=1/(dz||1e-9),st=++this.stamp,H=this.hit;let best=max,bx=0,hitB=null,ax=0;
    let cx=this.cx(ox),cz=this.cz(oz);const sx=dx>0?1:-1,sz=dz>0?1:-1;let tx=((cx+(dx>0))*CS+this.ox-ox)*ix,tz=((cz+(dz>0))*CS+this.oz-oz)*iz;const ddx=Math.abs(CS*ix),ddz=Math.abs(CS*iz);
    for(let n=0;n<80;n++){
      for(const b of this.g[cz*this.nx+cx]){if(b.q===st)continue;b.q=st;
        let a=(b.x0-ox)*ix,c=(b.x1-ox)*ix,t0=a<c?a:c,t1=a<c?c:a,k=0;
        a=(b.y0-oy)*iy;c=(b.y1-oy)*iy;let lo=a<c?a:c,hi=a<c?c:a;if(lo>t0){t0=lo;k=1}if(hi<t1)t1=hi;
        a=(b.z0-oz)*iz;c=(b.z1-oz)*iz;lo=a<c?a:c;hi=a<c?c:a;if(lo>t0){t0=lo;k=2}if(hi<t1)t1=hi;
        if(t0<=t1&&t0>1e-4&&t0<best){best=t0;hitB=b;ax=k}}
      const t=Math.min(tx,tz);if(t>best)break;if(tx<tz){cx+=sx;tx+=ddx}else{cz+=sz;tz+=ddz}if(cx<0||cz<0||cx>=this.nx||cz>=this.nz)break}
    if(!hitB)return null;H.t=best;H.nx=ax==0?-sx:0;H.ny=ax==1?(dy>0?-1:1):0;H.nz=ax==2?-sz:0;H.mat=hitB.mat;return H}
  clear(a,b){const dx=b.x-a.x,dy=b.y-a.y,dz=b.z-a.z,l=Math.hypot(dx,dy,dz)||1;return!this.ray(a.x,a.y,a.z,dx/l,dy/l,dz/l,l-.05)}
  over(x,y,z,r,h){const x0=this.cx(x-r),x1=this.cx(x+r),z0=this.cz(z-r),z1=this.cz(z+r);
    for(let j=z0;j<=z1;j++)for(let i=x0;i<=x1;i++)for(const b of this.g[j*this.nx+i])if(x+r>b.x0&&x-r<b.x1&&z+r>b.z0&&z-r<b.z1&&y+h>b.y0&&y<b.y1)return b;return null}
  top(x,y,z,r,h){let t=null;for(let j=this.cz(z-r);j<=this.cz(z+r);j++)for(let i=this.cx(x-r);i<=this.cx(x+r);i++)for(const b of this.g[j*this.nx+i])if(x+r>b.x0&&x-r<b.x1&&z+r>b.z0&&z-r<b.z1&&y+h>b.y0&&y<b.y1&&(!t||b.y1>t.y1))t=b;return t}
  // slide a body through the boxes, stepping up small ledges
  move(e,dx,dy,dz,r,h){const p=e.pos,STEP=.5;e.hitWall=false;
    const n=Math.ceil(Math.max(Math.abs(dx),Math.abs(dz))/.25)||1;
    for(let i=0;i<n;i++)for(const a of['x','z']){const d=(a=='x'?dx:dz)/n;if(!d)continue;const o=p[a];p[a]+=d;const b=this.top(p.x,p.y+.01,p.z,r,h-.01);
      if(b){const up=b.y1-p.y;if(up<=STEP&&(e.ground||e.vel.y<=0)&&!this.over(p.x,b.y1+.01,p.z,r,h-.01)){e.stepY=(e.stepY||0)-up;p.y=b.y1}else{p[a]=o;e.hitWall=true}}}
    p.y+=dy;let b=dy<=0?this.top(p.x,p.y,p.z,r,.5)||this.over(p.x,p.y,p.z,r,h):this.over(p.x,p.y,p.z,r,h);const was=e.ground;e.ground=false;
    if(b){if(dy<=0){p.y=b.y1;e.ground=true}else p.y=b.y0-h-.001;e.landV=e.vel.y;e.vel.y=0}
    else if(was&&dy<=0){ // stay glued to stairs going down
      const q=this.top(p.x,p.y-.34,p.z,r,.33);if(q&&q.y1<=p.y){e.stepY=(e.stepY||0)+(p.y-q.y1);p.y=q.y1;e.ground=true;e.vel.y=0}}}
  buildNav(){const[bx0,bz0,bx1,bz1]=this.def.bounds;this.nw=Math.floor(bx1-bx0);this.nh=Math.floor(bz1-bz0);this.n0=[bx0+.5,bz0+.5];const cols=this.cols=Array.from({length:this.nw*this.nh},()=>[]),all=[];
    for(let j=0;j<this.nh;j++)for(let i=0;i<this.nw;i++){const x=this.n0[0]+i,z=this.n0[1]+j,ys=new Set;for(const b of this.g[this.cz(z)*this.nx+this.cx(x)])if(b.nav&&x>=b.x0-.01&&x<=b.x1+.01&&z>=b.z0-.01&&z<=b.z1+.01)ys.add(b.y1);
      for(const y of ys){if(this.over(x,y+.01,z,.05,1.75)||this.over(x,y+.56,z,.34,1.2))continue;const n={x,y,z,i,j,l:[],id:all.length,g:0,f:0,s:0,p:null,ok:false};all.push(n);cols[j*this.nw+i].push(n)}}
    const at=(i,j)=>i<0||j<0||i>=this.nw||j>=this.nh?[]:cols[j*this.nw+i],w={pos:{x:0,y:0,z:0},vel:{y:0}},
      // a link only counts if the real movement code can walk it
      can=(a,b)=>{if(b.y-a.y>.8||a.y-b.y>3.4)return false;const p=w.pos;p.x=a.x;p.y=a.y+.002;p.z=a.z;w.vel.y=0;for(let i=0;i<10;i++){w.ground=true;this.move(w,(b.x-a.x)/10,0,(b.z-a.z)/10,.34,1.77)}return Math.hypot(p.x-b.x,p.z-b.z)<.08&&b.y-p.y<.3&&(p.y-b.y<.6||!this.over(b.x,b.y+.55,b.z,.33,p.y-b.y))};
    for(const n of all)for(const[dx,dz]of[[1,0],[-1,0],[0,1],[0,-1]])for(const m of at(n.i+dx,n.j+dz))if(can(n,m))n.l.push([m,1+Math.abs(m.y-n.y)*.5]);
    for(const n of all)for(const[dx,dz]of[[1,1],[-1,1],[1,-1],[-1,-1]])for(const m of at(n.i+dx,n.j+dz))if(Math.abs(m.y-n.y)<.1&&can(n,m)&&at(n.i+dx,n.j).some(q=>Math.abs(q.y-n.y)<.1)&&at(n.i,n.j+dz).some(q=>Math.abs(q.y-n.y)<.1))n.l.push([m,1.42]);
    this.nodes=all;const flood=s=>{const seen=new Set([s]),q=[s];while(q.length)for(const[m]of q.pop().l)if(!seen.has(m)){seen.add(m);q.push(m)}return seen};
    const a=this.def.spawns[0][0],s0=this.node(a[0],0,a[1],true);const reach=flood(s0);for(const n of reach)n.ok=true;this.good=all.filter(n=>n.ok)}
  node(x,y,z,any){const i=Math.round(x-this.n0[0]),j=Math.round(z-this.n0[1]);let b=null,bd=1e9;for(let r=0;r<4&&bd>r;r++)for(let q=-r;q<=r;q++)for(let p=-r;p<=r;p++){const a=i+p,c=j+q;if(a<0||c<0||a>=this.nw||c>=this.nh)continue;
      for(const n of this.cols[c*this.nw+a]){if(!any&&!n.ok)continue;const d=Math.hypot(n.x-x,(n.y-y)*3,n.z-z);if(d<bd){bd=d;b=n}}}return b}
  path(a,b){const s=this.node(a.x,a.y,a.z),e=this.node(b.x,b.y,b.z);if(!s||!e)return null;const run=this.run=(this.run||0)+1,heap=[s],push=n=>{let i=heap.push(n)-1;while(i){const p=i-1>>1;if(heap[p].f<=n.f)break;heap[i]=heap[p];i=p}heap[i]=n},
      pop=()=>{const t=heap[0],n=heap.pop();if(heap.length){let i=0;for(;;){let c=i*2+1;if(c>=heap.length)break;if(c+1<heap.length&&heap[c+1].f<heap[c].f)c++;if(heap[c].f>=n.f)break;heap[i]=heap[c];i=c}heap[i]=n}return t};
    s.s=run;s.g=0;s.p=null;s.f=0;s.done=0;let n;while(heap.length){n=pop();if(n===e)break;if(n.done===run)continue;n.done=run;
      for(const[m,c]of n.l){const g=n.g+c+(m.cost||0);if(m.s!==run||g<m.g){m.s=run;m.g=g;m.p=n;m.f=g+Math.hypot(m.x-e.x,m.z-e.z);push(m)}}}
    if(n!==e)return null;const out=[];while(n){out.push(n);n=n.p}return out.reverse()}
  // ambient openness plus lamp light arriving at a point
  probe(x,y,z,nx,ny,nz,rays,out){const r=this.rnd;let o=0,w=0;
    for(let i=0;i<rays;i++){const k=(i+.5)/rays,ph=i*2.39996+r()*.9,ct=Math.sqrt(1-k*.94),sn=Math.sqrt(1-ct*ct);let tx=ny,ty=nz,tz=nx;const dt=tx*nx+ty*ny+tz*nz;tx-=nx*dt;ty-=ny*dt;tz-=nz*dt;const l=1/Math.hypot(tx,ty,tz);tx*=l;ty*=l;tz*=l;const bx=ny*tz-nz*ty,by=nz*tx-nx*tz,bz=nx*ty-ny*tx,c=Math.cos(ph)*sn,s=Math.sin(ph)*sn;
      const dx=nx*ct+tx*c+bx*s,dy=ny*ct+ty*c+by*s,dz=nz*ct+tz*c+bz*s,h=this.ray(x,y,z,dx,dy,dz,9),sk=.55+.45*Math.max(0,dy);w+=sk;o+=h?sk*.55*Math.pow(h.t/9,.8):sk}
    let R=0,G=0,B=0;for(const q of this.def.lamps){if(!q.p)continue;const dx=q.x-x,dy=q.y-y,dz=q.z-z,d=Math.hypot(dx,dy,dz);if(d>q.r)continue;const nd=(dx*nx+dy*ny+dz*nz)/d;if(nd<-.15)continue;const h=this.ray(x,y,z,dx/d,dy/d,dz/d,d-.15);const f=q.p*Math.pow(1-d/q.r,2)/(1+d*d*.18)*(h?.06:.18+.82*Math.max(0,nd))*.55;R+=q.c[0]*f;G+=q.c[1]*f;B+=q.c[2]*f}
    out[0]=R;out[1]=G;out[2]=B;out[3]=o/w;return out}
  *build(scene,mats){this.rnd=rng(4);const geos={},G=m=>geos[m]||=new Geo();
    for(const b of this.def.B){if(b.hide)continue;const s=SCALE[b.mat];G(b.mat).box(b.x,b.y,b.z,b.w,b.h,b.d,{b:b.b,c:b.c,uv:s,seg:b.w*b.h*b.d>200?1:1.15,skip:b.y-b.h/2<=.001&&b.y-b.h/2>-4?'-y':''})}
    for(const c of this.def.D)G(c.mat).cyl(c.x,c.y,c.z,c.r,c.r1,c.h,{ax:c.ax,c:c.c,n:c.n,hs:Math.max(1,Math.round(c.h/1.5)),su:Math.max(1,Math.round(c.r*6.28*SCALE[c.mat]*1.4)),sv:c.h*SCALE[c.mat]});
    this.group=new T.Group();const out=[0,0,0,1];let done=0,tot=Object.values(geos).reduce((a,g)=>a+g.p.length/3,0);this.verts=tot;
    for(const[m,g]of Object.entries(geos)){const n=g.p.length/3;for(let i=0;i<n;i++){const a=i*3,N=g.n;this.probe(g.p[a]+N[a]*.07,g.p[a+1]+N[a+1]*.07,g.p[a+2]+N[a+2]*.07,N[a],N[a+1],N[a+2],10,out);
        const gr=.8+.2*clamp(g.p[a+1]/1.3+.2);if(g.p[a+1]>0){g.c[a]*=gr;g.c[a+1]*=gr*.99;g.c[a+2]*=gr*.96}
        g.e[i*4]=out[0];g.e[i*4+1]=out[1];g.e[i*4+2]=out[2];g.e[i*4+3]=out[3];if(++done%1500==0)yield done/tot}
      const me=new T.Mesh(g.build(),mats[m]);me.castShadow=me.receiveShadow=true;me.matrixAutoUpdate=false;this.group.add(me)}
    const gg=new Geo();for(const q of this.def.glow)gg.box(q.x,q.y,q.z,q.w,q.h,q.d,{b:.02,c:q.c.map(c=>c*q.k)});if(gg.p.length)this.group.add(new T.Mesh(gg.build(),new T.MeshBasicMaterial({vertexColors:true})));
    for(const n of this.nodes){n.pr=this.probe(n.x,n.y+1,n.z,0,1,0,12,[0,0,0,1]).slice()}
    scene.add(this.group)}
  light(p,out){const n=this.node(p.x,p.y,p.z,true);if(n)for(let i=0;i<4;i++)out[i]+=(n.pr[i]-out[i])*.12;return out}
  dispose(){this.group.parent?.remove(this.group);this.group.traverse(o=>o.geometry?.dispose())}
}
