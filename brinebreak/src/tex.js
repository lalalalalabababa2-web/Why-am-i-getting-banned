// Every surface is painted here at load: a height field, a colour and a roughness per pixel.
import * as T from 'three';
import {clamp,lerp,smooth,rng} from './util.js';
const N=512,M=N-1;
function noise(freq,oct,seed){ // tileable fractal value noise
  const out=new Float32Array(N*N);let amp=1,tot=0;
  for(let o=0;o<oct;o++,freq*=2,amp*=.5){
    const r=rng(seed+o*77),g=new Float32Array(freq*freq).map(()=>r()),s=freq/N;tot+=amp;
    for(let y=0;y<N;y++){const fy=y*s,y0=fy|0,y1=(y0+1)%freq;let ty=fy-y0;ty=ty*ty*(3-2*ty);
      for(let x=0;x<N;x++){const fx=x*s,x0=fx|0,x1=(x0+1)%freq;let tx=fx-x0;tx=tx*tx*(3-2*tx);
        const a=g[y0*freq+x0],b=g[y0*freq+x1],c=g[y1*freq+x0],d=g[y1*freq+x1];
        out[y*N+x]+=amp*(a+(b-a)*tx+(c-a)*ty+(a-b-c+d)*tx*ty)}}}
  for(let i=0;i<out.length;i++)out[i]/=tot;return out}
function cells(n,seed){ // distance to the nearest cell border, tileable
  const r=rng(seed),px=[],py=[];for(let i=0;i<n*n;i++){px.push(r());py.push(r())}
  const out=new Float32Array(N*N),s=n/N;
  for(let y=0;y<N;y++)for(let x=0;x<N;x++){const fx=x*s,fy=y*s,cx=fx|0,cy=fy|0;let a=9,b=9;
    for(let j=-1;j<2;j++)for(let i=-1;i<2;i++){const k=((cy+j+n)%n)*n+(cx+i+n)%n,dx=cx+i+px[k]-fx,dy=cy+j+py[k]-fy,d=Math.sqrt(dx*dx+dy*dy);if(d<a){b=a;a=d}else if(d<b)b=d}
    out[y*N+x]=b-a}
  return out}
let big,mid,fine,crack,crackS;
const mix3=(a,b,t)=>[lerp(a[0],b[0],t),lerp(a[1],b[1],t),lerp(a[2],b[2],t)];
const seam=(v,p,w)=>{const m=v%p,d=Math.min(m,p-m);return smooth(0,w,d)};
function make(fn,strength){
  const h=new Float32Array(N*N),col=new Uint8ClampedArray(N*N*4),orm=new Uint8ClampedArray(N*N*4),nor=new Uint8ClampedArray(N*N*4);
  for(let y=0;y<N;y++)for(let x=0;x<N;x++){const i=y*N+x,r=fn(x,y,big[i],mid[i],fine[i],i);h[i]=r.h;
    const cav=.8+.2*smooth(.1,.6,r.h);
    col[i*4]=r.c[0]*cav;col[i*4+1]=r.c[1]*cav;col[i*4+2]=r.c[2]*cav;col[i*4+3]=255;
    orm[i*4+1]=clamp(r.r,.04,1)*255;orm[i*4+2]=(r.m||0)*255;orm[i*4+3]=255}
  for(let y=0;y<N;y++)for(let x=0;x<N;x++){const i=y*N+x;
    const dx=(h[y*N+((x+1)&M)]-h[y*N+((x-1)&M)])*strength,dy=(h[((y+1)&M)*N+x]-h[((y-1)&M)*N+x])*strength,l=1/Math.hypot(dx,dy,1);
    nor[i*4]=(-dx*l*.5+.5)*255;nor[i*4+1]=(-dy*l*.5+.5)*255;nor[i*4+2]=(l*.5+.5)*255;nor[i*4+3]=255}
  const t=(d,srgb)=>{const q=new T.DataTexture(new Uint8Array(d.buffer),N,N);q.wrapS=q.wrapT=T.RepeatWrapping;q.magFilter=T.LinearFilter;q.minFilter=T.LinearMipmapLinearFilter;q.generateMipmaps=true;q.anisotropy=8;if(srgb)q.colorSpace=T.SRGBColorSpace;q.needsUpdate=true;return q};
  return{map:t(col,1),normalMap:t(nor),orm:t(orm)}}
export const SCALE={concrete:.25,block:.25,sheet:.33,plate:.33,salt:.2,asphalt:.2,wood:.5,grit:2};
export function* textures(){
  big=noise(4,5,11);mid=noise(16,4,23);fine=noise(64,3,37);yield'noise';
  crack=cells(7,5);crackS=cells(18,9);yield'cracks';
  const o={};
  const rust=(b,m)=>mix3([92,44,24],[158,86,42],m);
  o.concrete=make((x,y,b,m,f)=>{const s=Math.min(seam(x,256,5),seam(y,256,5)),hole=Math.min(1,Math.hypot((x%256)-128,(y%256)-40)/9),pit=smooth(.3,.42,f*.6+m*.4);
    const stain=smooth(.5,.75,b*.7+noiseCol(x)*.35),c=mix3([150,146,136],[92,88,80],stain);const v=.8+f*.35;
    return{h:.25+.5*s*(.3+.7*hole)+.12*m+.12*pit,c:c.map(k=>k*v*(.55+.45*s)*(.6+.4*hole)),r:.95-.25*stain}},3.2);yield'concrete';
  o.block=make((x,y,b,m,f,i)=>{const row=y/128|0,bx=(x+(row&1)*128)&M,wob=(m-.5)*14,s=Math.min(seam(bx+wob+512,256,9),seam(y+wob+512,128,9)),id=((bx/256|0)*3+row*5)%7/7;
    const chip=smooth(.02,.09,crackS[i]+(b-.35)*.5);const c=mix3([138,122,104],[176,164,146],id*.6+f*.4);
    return{h:.1+.6*s*(.75+.25*chip)+.2*m,c:c.map(k=>k*(.62+.38*s)*(.82+.18*chip)*(.8+b*.5)),r:.92}},5);yield'stone';
  o.sheet=make((x,y,b,m,f)=>{const rib=.5+.5*Math.sin(x/N*Math.PI*2*16),r=smooth(.5,.6,b*.72+m*.33+(y%256<14?.12:0)),edge=smooth(.44,.5,b*.72+m*.33)*(1-r),sm=seam(y,256,4);
    const c=mix3(mix3([186,182,172],[120,112,104],edge),rust(b,m),r);
    return{h:.1+.55*Math.pow(rib,.6)*sm+.05*f-.05*r,c:c.map(k=>k*(.7+.3*sm)*(.82+.3*f)*(.7+.3*rib)),r:lerp(.45,.95,r),m:lerp(.35,.1,r)}},6);yield'sheet';
  o.plate=make((x,y,b,m,f)=>{const s=Math.min(seam(x,256,7),seam(y,256,7)),rx=(x+16)%64-16,ry=y%256,edgeR=Math.min((ry+1)%256,(256-ry)%256),riv=edgeR<30&&edgeR>6?clamp(1-Math.hypot(rx-16,edgeR-18)/7):0,r=smooth(.52,.66,b*.6+m*.42+(1-s)*.1);
    const scr=smooth(.66,.7,noiseRow(y)*.6+m*.4)*.2,c=mix3([104,106,106],rust(b,m),r);
    return{h:.2+.45*s+.35*Math.sqrt(riv)+.06*f,c:c.map(k=>k*(.5+.5*s)*(.8+.3*f+scr)),r:lerp(.38+.2*f,.92,r),m:lerp(.85,.15,r)}},5);yield'plate';
  o.salt=make((x,y,b,m,f,i)=>{const e=smooth(0,.1,crack[i]),e2=smooth(0,.07,crackS[i]),wet=1-smooth(.36,.46,b),ridge=Math.exp(-Math.pow((crack[i]-.06)/.05,2));
    const c=mix3([222,214,202],[128,114,100],wet*.85+(1-e)*.2);
    return{h:.25+.2*e+.08*e2*(1-wet)+.35*ridge*(1-wet*.7)+.14*m*(1-wet*.8),c:c.map(k=>k*(.8+.2*e)*(.8+.3*f)),r:lerp(.9,.16,wet)}},5);yield'salt';
  o.asphalt=make((x,y,b,m,f,i)=>{const wet=1-smooth(.43,.52,b),e=smooth(0,.05,crack[i]+(b-.42)*.4);const c=mix3([88,88,90],[40,42,46],wet);
    return{h:.3+.2*e+(.2*f+.12*m)*(1-wet*.92),c:c.map(k=>k*(.6+.4*e)*(.65+.6*f)),r:lerp(.8,.05,wet)}},4);yield'asphalt';
  o.wood=make((x,y,b,m,f)=>{const pl=y/85.34|0,s=seam(y,85.34,5),g=noiseRow((y*3+Math.sin(x/N*6.283+pl)*9+512)&M)*.6+f*.4,ends=x%512<46||x%512>466?1:0;const c=mix3([122,92,62],[168,136,98],g+pl%3*.1);
    return{h:.15+.4*s+.2*g+ends*.25,c:c.map(k=>k*(.4+.6*s)*(.75+.4*b)*(ends?.8:1)),r:.85}},5);yield'wood';
  o.grit=make((x,y,b,m,f)=>{const s=smooth(.58,.72,b*.5+m*.5);return{h:.4+.35*m+.25*f,c:[200+30*f-60*s,200+30*f-64*s,200+30*f-70*s],r:.6+.5*f+.2*s}},2);yield'grit';
  return o}
const noiseCol=x=>mid[(200*N)+(x&M)]*.6+fine[(90*N)+(x&M)]*.4;
const noiseRow=y=>fine[(y&M)*N+40]*.5+fine[(y&M)*N+300]*.5;
