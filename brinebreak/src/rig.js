// Instanced character renderer: every limb is placed by two-bone IK each frame.
import * as T from 'three';
import {diver,limpet,gun,GUNS} from './models.js';
import {clamp,lerp,smooth} from './util.js';
const MAXP=14,MAXL=18;
const v=()=>new T.Vector3(),X=v(),Y=v(),Z=v(),K=v(),D=v(),A=v(),B=v(),C=v(),E=v(),P=v(),Mx=new T.Matrix4(),My=new T.Matrix4(),Rt=new T.Matrix4(),Q=new T.Quaternion();
export function patch(mat,probeUniform){ // shared shading for divers, machines and guns
  mat.onBeforeCompile=s=>{Object.assign(s.uniforms,mat.userData.u||{});
    s.vertexShader=s.vertexShader.replace('#include <common>','#include <common>\nattribute vec4 ext;varying vec4 vE;varying vec3 vT,vL;varying vec4 vP;\n#ifdef USE_INSTANCING\nattribute vec3 iTeam;attribute vec4 iProbe;\n#else\nuniform vec3 uTeam;uniform vec4 uProbe;\n#endif').replace('#include <begin_vertex>','#include <begin_vertex>\nvE=ext;vL=position;\n#ifdef USE_INSTANCING\nvT=iTeam;vP=iProbe;\n#else\nvT=uTeam;vP=uProbe;\n#endif');
    s.fragmentShader=s.fragmentShader.replace('#include <common>','#include <common>\nvarying vec4 vE;varying vec3 vT,vL;varying vec4 vP;uniform vec3 uRim;'+(probeUniform?'uniform vec3 c0,c1,c2;':''))
      .replace('#include <color_fragment>','#include <color_fragment>\nif(vE.y<.5)diffuseColor.rgb=mix(diffuseColor.rgb,diffuseColor.rgb*vT,vE.x);'+(probeUniform?'if(vE.z>.5){float q=sin(vL.z*46.+sin(vL.y*60.+vL.z*19.)*2.)+sin(vL.y*52.-vL.z*31.+1.7)+sin(vL.x*70.+vL.z*23.);diffuseColor.rgb*=q>.7?c0:q>-.6?c1:c2;}':'if(vE.z>.5)diffuseColor.rgb*=vec3(.2,.21,.2);'))
      .replace('#include <roughnessmap_fragment>','#include <roughnessmap_fragment>\nroughnessFactor=clamp(roughnessFactor*mix(1.05,.58,vE.w),.16,1.);')
      .replace('#include <metalnessmap_fragment>','float metalnessFactor=vE.w;')
      .replace('#include <emissivemap_fragment>','if(vE.y>.5)totalEmissiveRadiance+=vE.x>.5?vT*7.:diffuseColor.rgb*3.;float rim=pow(1.-clamp(dot(normalize(vViewPosition),normal),0.,1.),3.);totalEmissiveRadiance+=(uRim*vP.a+vP.rgb*.5)*rim*'+(probeUniform?'.12':'1.')+';')
      .replace('#include <aomap_fragment>','reflectedLight.indirectDiffuse*=vP.a;reflectedLight.indirectSpecular*=vP.a;reflectedLight.indirectDiffuse+=vP.rgb*diffuseColor.rgb*(1.-.5*metalnessFactor)*(.7+.5*normal.y);')};
  return mat}
export class Rig{
  constructor(scene,grit,rim){this.m={};this.n={};
    const mat=patch(new T.MeshStandardMaterial({vertexColors:true,map:grit.map,normalMap:grit.normalMap,roughnessMap:grit.orm,normalScale:new T.Vector2(.6,.6)}),false);mat.userData.u={uRim:{value:rim}};
    const mk=(k,g,n)=>{const i=new T.InstancedMesh(g,mat,n);i.instanceMatrix.setUsage(T.DynamicDrawUsage);g.setAttribute('iTeam',new T.InstancedBufferAttribute(new Float32Array(n*3),3).setUsage(T.DynamicDrawUsage));g.setAttribute('iProbe',new T.InstancedBufferAttribute(new Float32Array(n*4),4).setUsage(T.DynamicDrawUsage));i.frustumCulled=false;i.castShadow=i.receiveShadow=true;i.count=0;scene.add(i);this.m[k]=i};
    const d=diver();for(const k in d)mk(k,d[k],MAXP*(['hips','chest','head'].includes(k)?1:2));const l=limpet();mk('shell',l.shell,MAXL);mk('legA',l.legA,MAXL*6);mk('legB',l.legB,MAXL*6);
    this.guns={};for(const k in GUNS){const g=this.guns[k]=gun(k);mk('g_'+k,g.stow(),MAXP)}
    const bt=document.createElement('canvas');bt.width=bt.height=64;const c=bt.getContext('2d'),gr=c.createRadialGradient(32,32,2,32,32,31);gr.addColorStop(0,'rgba(0,0,0,.8)');gr.addColorStop(1,'rgba(0,0,0,0)');c.fillStyle=gr;c.fillRect(0,0,64,64);
    this.blob=new T.InstancedMesh(new T.PlaneGeometry(1,1).rotateX(-Math.PI/2),new T.MeshBasicMaterial({map:new T.CanvasTexture(bt),transparent:true,depthWrite:false,polygonOffset:true,polygonOffsetFactor:-2}),MAXP+MAXL);this.blob.frustumCulled=false;this.blob.renderOrder=1;scene.add(this.blob)}
  begin(){for(const k in this.m)this.m[k].count=0;this.blob.count=0}
  put(k,M){const i=this.m[k],n=i.count;if(n>=i.instanceMatrix.count)return;i.setMatrixAt(n,M);const t=i.geometry.attributes.iTeam.array,p=i.geometry.attributes.iProbe.array;t[n*3]=this.tc[0];t[n*3+1]=this.tc[1];t[n*3+2]=this.tc[2];for(let j=0;j<4;j++)p[n*4+j]=this.pr[j];i.count++}
  end(){for(const k in this.m){const i=this.m[k];i.visible=i.count>0;i.instanceMatrix.needsUpdate=true;i.geometry.attributes.iTeam.needsUpdate=true;i.geometry.attributes.iProbe.needsUpdate=true}this.blob.instanceMatrix.needsUpdate=true}
  seg(k,a,b,pole){Y.subVectors(a,b).normalize();Z.copy(pole).multiplyScalar(-1).addScaledVector(Y,Y.dot(pole)).normalize();X.crossVectors(Y,Z);Mx.makeBasis(X,Y,Z).setPosition(a);this.put(k,My.multiplyMatrices(this.root,Mx))}
  ik(ka,kb,a,t,l1,l2,pole){D.subVectors(t,a);let d=D.length();const mx=(l1+l2)*.999;if(d>mx){D.multiplyScalar(mx/d);d=mx}const c=(l1*l1+d*d-l2*l2)/(2*d),h=Math.sqrt(Math.max(0,l1*l1-c*c));D.normalize();K.copy(pole).addScaledVector(D,-D.dot(pole)).normalize();
    const kx=a.x+D.x*c+K.x*h,ky=a.y+D.y*c+K.y*h,kz=a.z+D.z*c+K.z*h,ex=a.x+D.x*d,ey=a.y+D.y*d,ez=a.z+D.z*d;E.set(kx,ky,kz);const e2=C.set(ex,ey,ez),pl=K.clone();this.seg(ka,a,E,pl);this.seg(kb,E,e2,pl)}
  shadow(x,y,z,s){const b=this.blob;b.setMatrixAt(b.count++,Mx.makeScale(s,1,s).setPosition(x,y+.02,z))}
  // e: pos yaw pitch crouch walk(phase) spd mvF mvS gun recoil dead(0..) deadA(dir) reload probe team colour
  diver(e,col,dt){this.tc=col;this.pr=e.probe;const dead=e.dead||0,f=dead?smooth(0,.55,dead):0,bounce=dead>.5&&dead<.8?Math.sin((dead-.5)/.3*Math.PI)*.05:0,sink=dead>7?(dead-7)*.25:0;
    this.root=Rt.makeRotationY(e.yaw).setPosition(e.pos.x,e.pos.y-sink,e.pos.z);
    if(dead){const a=e.deadA-e.yaw;P.set(Math.cos(a),0,-Math.sin(a));Q.setFromAxisAngle(P,f*1.5-bounce);const q=new T.Matrix4().makeRotationFromQuaternion(Q);q.setPosition(0,.13*f,0);this.root.multiply(q)}
    const cr=e.crouchK||0,sp=dead?0:clamp(e.spd/5),ph=e.walk,run=clamp((e.spd-4.6)/2),bob=Math.abs(Math.sin(ph))*.045*sp,air=e.ground||dead?0:1;
    const hy=lerp(.94,.58,cr)-.02+bob-run*.04-(dead?.28*f:0),lean=.12*sp*e.mvF+run*.22+cr*.2+(dead?-.1*f:0),sway=Math.sin(ph)*.05*sp;
    Mx.makeRotationY(sway*1.6).setPosition(0,hy+.02,0);this.put('hips',My.multiplyMatrices(this.root,Mx));
    const pt=dead?0:e.pitch;const cm=new T.Matrix4().makeRotationFromEuler(new T.Euler(-lean+pt*.35,-sway+(dead?0:-.28),sway*.5)).setPosition(0,hy+.11,0);this.put('chest',My.multiplyMatrices(this.root,cm));
    const nk=A.set(0,.47,0).applyMatrix4(cm).clone();Mx.makeRotationFromEuler(new T.Euler(dead?-.5*f:pt*.8,0,dead?.3*f:0)).setPosition(nk);this.put('head',My.multiplyMatrices(this.root,Mx));
    // gun sits against the right shoulder
    const gz=run*.9*(1-(e.fire||0)),rl=e.reload||0,gm=new T.Matrix4().makeRotationFromEuler(new T.Euler(pt-gz*.45-rl*.35+(e.kick||0)*.12-(dead?f*.9:0),gz*.75,rl*.5+(dead?f:0),'YXZ')).setPosition(.13-gz*.05,nk.y-.1-gz*.12-rl*.06-(dead?f*.2:0),nk.z-.3+(e.kick||0)*.05);
    const G=this.guns[e.gun];this.put('g_'+e.gun,My.multiplyMatrices(this.root,gm));
    const pole=P.set(.75,-1,.35).normalize().clone(),sh=new T.Vector3(.235,.37,0).applyMatrix4(cm),hd=new T.Vector3(0,-.05,.05).applyMatrix4(gm);this.ik('uarm','farm',sh,hd,.28,.29,pole);
    sh.set(-.235,.37,0).applyMatrix4(cm);hd.set(G.fore[0]-.01,G.fore[1]-.03-rl*.12,G.fore[2]+rl*.12).applyMatrix4(gm);if(dead)hd.set(-.5*f-.1,nk.y-.25,-.3);pole.set(-.6,-1,.2).normalize();this.ik('uarm','farm',sh,hd,.28,.29,pole);
    for(const s of[-1,1]){const p=ph+(s>0?0:Math.PI),st=Math.sin(p),lift=Math.max(0,Math.cos(p)),L=lerp(.3,.46,run)*sp;const ft=new T.Vector3(s*(.12+cr*.05)+e.mvS*st*L*.8,.07+lift*(.13+run*.16)*sp+air*.22*(s>0?1:.5),-e.mvF*st*L+(cr*(s>0?.22:-.2))+air*.1-(1-sp)*(s>0?-.08:.1)*(1-cr));
      if(dead)ft.set(s*(.14+.1*f),.07,s*.12*f);A.set(s*.1,hy-.03,0);pole.set(s*.18,.1,-1).normalize();this.ik('thigh','shin',A.clone(),ft,.45,.42,pole)}
    if(!sink)this.shadow(e.pos.x,e.floorY??e.pos.y,e.pos.z,.95+f*.7)}
  limpet(e,col){this.tc=col;this.pr=e.probe;const s=e.scale,d=e.dead||0,f=smooth(0,.4,d),sink=d>3?(d-3)*.3:0,bob=Math.sin(e.walk*2)*.03*s;
    this.root=Rt.makeRotationY(e.yaw).setPosition(e.pos.x,e.pos.y-sink,e.pos.z);if(d){this.root.multiply(Mx.makeRotationZ(f*2.9).setPosition(0,.42*f*s,0))}
    Mx.makeRotationFromEuler(new T.Euler(-(e.lunge||0)*.5,0,Math.sin(e.walk)*.06)).scale(A.set(s,s,s)).setPosition(0,(.34+(e.lunge||0)*.25)*s+bob,0);this.put('shell',My.multiplyMatrices(this.root,Mx));const keep=this.root.clone();
    this.root.scale(A.set(s,s,s));for(let i=0;i<6;i++){const sd=i<3?1:-1,a=(i%3-1)*.75,p=e.walk*1.6+(i%2?Math.PI:0)+(i<3?0:Math.PI),ca=Math.cos(a)*sd,sa=Math.sin(a);const h=new T.Vector3(ca*.34,.34,sa*.34),t=new T.Vector3(ca*.78,d?.5:Math.max(0,Math.cos(p))*.16,sa*.72+Math.sin(p)*.16);this.ik('legA','legB',h,t,.31,.4,P.set(ca*.3,1,sa*.3).normalize().clone())}
    this.root=keep;if(!sink)this.shadow(e.pos.x,e.pos.y,e.pos.z,1.5*s)}
}
