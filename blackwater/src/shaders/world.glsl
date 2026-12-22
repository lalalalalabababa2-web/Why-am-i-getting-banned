//@terrain.v
precision highp sampler2DArray; uniform sampler2DArray tA,tB,tK; uniform ivec4 uR; out vec3 vP,vN; out vec4 vB; out vec3 vK;
void main(){ int l=uR.z; ivec2 c=uR.xy+ivec2(gl_VertexID>>1,gl_InstanceID+(gl_VertexID&1)); ivec2 o=ivec2(cl[l].xy); ivec2 t=(c+o)&255; vec4 a=texelFetch(tA,ivec3(t,l),0); vB=texelFetch(tB,ivec3(t,l),0); vK=texelFetch(tK,ivec3(t,l),0).rgb;
  ivec2 e=min(c,252-c); float m=l<3?1.-sat(float(min(e.x,e.y)-1)/14.):0.; vec2 w=vec2(c+o)*cl[l].z; vP=vec3(w.x,mix(a.x,a.y,m),w.y)-cam.xyz; vN=vec3(a.z,sqrt(max(0.,1.-a.z*a.z-a.w*a.w)),a.w); gl_Position=VP*vec4(vP,1.); }
//@terrain.f
uniform sampler2DArray tT,tTn; uniform float uS[6]; uniform vec4 uG; in vec3 vP,vN; in vec4 vB; in vec3 vK; layout(location=0) out vec4 o;
vec4 gT(vec2 u,float l,vec2 dx,vec2 dy){ return textureGrad(tT,vec3(u,l),dx,dy); } vec3 gN(vec2 u,float l,vec2 dx,vec2 dy){ return textureGrad(tTn,vec3(u,l),dx,dy).rgb; }
void main(){ vec3 W=vP+cam.xyz; vec3 n0=normalize(vN); vec3 v=normalize(-vP); float dist=length(vP); int env=int(misc.x+.5); float w[6]; float d=vB.x, ad=abs(d);
  float fine=texture(tN,W.xz/3.1).b, mid=texture(tN,W.xz/23.).b, big=texture(tN,W.xz/170.+.3).b;
  float road=vK.g, verge=vK.b*(1.-road), rock=smoothstep(env==2?.80:.84,env==2?.66:.70,n0.y+(fine-.5)*.12); if(env==1) rock=smoothstep(.88,.76,n0.y+(mid-.5)*.1); float pt=smoothstep(.25,.75,vK.r+(fine-.5)*.5);
  float rut=max(vB.z,0.); w[0]=road; w[1]=verge; float r=(1.-road)*(1.-verge); w[4]=r*rock; w[2]=r*(1.-rock)*(1.-pt); w[3]=r*(1.-rock)*pt; w[5]=(env==2||env==1||env==4)?0.:rut*(1.-road)*.9+road*rut*(env==3?.55:.0); if(env==4&&max(abs(W.x),abs(W.z))<76.){ float k=smoothstep(76.,75.6,max(abs(W.x),abs(W.z))); for(int i=0;i<5;i++) w[i]*=1.-k; w[5]=k; }
  vec2 dX=dFdx(W.xz),dY=dFdy(W.xz); vec3 al=vec3(0.); vec3 nn=vec3(0.); float rg=0.,ht=0.,ws=0.; vec4 cs[6]; float mx=0.;
  for(int i=0;i<6;i++){ cs[i]=vec4(0.); if(w[i]<.012) continue; float s=uS[i]; if(i==4){ vec3 b=pow(abs(n0),vec3(4.)); vec2 q=b.x>b.z?W.zy:W.xy; vec2 qx=dFdx(q),qy=dFdy(q); if(length(qx)+length(qy)>length(dX)+length(dY)+1.){qx=dX;qy=dY;} cs[i]=gT(-q/s,4.,qx/s,qy/s); vec4 c2=gT(-q/s*.23+.4,4.,qx/s*.23,qy/s*.23); cs[i]=mix(cs[i],c2,.45); }
    else { cs[i]=gT(W.xz/s,float(i),dX/s,dY/s); if(i>1){ vec2 q=mat2(.8,.6,-.6,.8)*W.xz/s*.41+.37; vec4 c2=gT(q,float(i),dX/s*.41,dY/s*.41); cs[i]=mix(cs[i],c2,smoothstep(.35,.65,mid)*.75+smoothstep(12.,60.,dist)*.2); } } mx=max(mx,w[i]+cs[i].a*.55); }
  for(int i=0;i<6;i++){ if(w[i]<.012) continue; float k=max(w[i]+cs[i].a*.55-mx+.22,0.)*step(.012,w[i]); float s=uS[i]; vec3 t; if(i==4){ vec3 b=abs(n0); vec2 q=b.x>b.z?W.zy:W.xy; t=texture(tTn,vec3(-q/s,4.)).rgb; vec2 e=t.xy*2.-1.; nn+=k*(b.x>b.z?vec3(0.,e.y,-e.x):vec3(-e.x,e.y,0.))*1.3; } else { t=gN(W.xz/s,float(i),dX/s,dY/s); nn+=k*vec3(t.x*2.-1.,0.,1.-2.*t.y)*(i==0?uG.x:1.15); } al+=k*cs[i].rgb*cs[i].rgb; rg+=k*t.b; ht+=k*cs[i].a; ws+=k; }
  al/=ws; rg/=ws; ht/=ws; vec3 n=normalize(n0+nn/ws*mix(1.,.45,smoothstep(20.,120.,dist)));
  al*=mix(vec3(1.),vec3(.72,.80,.62)+big*.7,.55*(1.-road)*float(env!=2)); al*=.78+.44*mid; 
  if(env==0){ al*=mix(vec3(1.),vec3(1.05,.92,.72),(1.-road)*.35); } if(env==4&&w[5]<.5) al=mix(al,dot(al,vec3(.4,.5,.1))*vec3(.60,.86,.26),(1.-road)*(1.-rock)*(.45+.4*mid)); if(env==4) al*=mix(1.,.62,w[5]); if(env==1) al*=mix(vec3(1.12,1.,.88),vec3(1.10,.88,.66),road);
  // the road itself: worn wheel tracks, dirt creeping in from the edges, paint
  float hw=cl[0].w; if(road>.02){ float tr=exp(-pow((ad-.92)/.42,2.)); if(env==0||env==4){ al*=mix(1.,.82,tr*.6); rg=mix(rg,rg*.86,tr); float e=smoothstep(hw-1.1,hw-.05,ad+(fine-.5)*.9); al=mix(al,vec3(.085,.066,.042)*(.6+fine),e*.7*float(env==0)*road); float ln=0.; float wear=smoothstep(.30,.62,fine*.55+ht*.55); if(env==4){ ln=smoothstep(.075,.055,abs(ad-(hw-.35)))+smoothstep(.06,.045,ad)*step(.5,fract(vB.y/9.)); } else ln=smoothstep(.06,.045,ad)*step(.62,fract(vB.y/10.))*.8; al=mix(al,vec3(.62,.61,.56),sat(ln)*wear*road*step(dist,140.)); }
    else { al*=mix(1.,.86,tr*(env==2?.35:.5)); float cr=smoothstep(.55,.15,ad)*(env==3?1.:0.); al=mix(al,al*vec3(.55,.72,.35),cr*.6*smoothstep(.4,.6,mid)); } }
  if(vB.z<0.) { al*=1.-.72*sat(-vB.z)*(.6+.4*ht); rg=mix(rg,.55,sat(-vB.z)*.6); }
  if(rut>0.&&env!=2) al*=1.-.35*sat(rut);
  float ice=0.;
  if(env==2){ al=mix(al,vec3(.70,.74,.80),.25*(1.-rock)); al*=1.-.10*sat(rut);  ice=smoothstep(.88,.95,vK.r+(fine-.5)*.06)*smoothstep(.9984,.9992,n0.y)*road; al=mix(al,vec3(.20,.29,.36)*(.7+.6*mid),ice*.75); rg=mix(rg,.07,ice); }
  float ao=1.; float porous=mix(.52,.80,float(env==2)); float wt=wet.x*mix(1.,.55,float(env==2)); float sn=env==2?0.:snowk(n0,W)*(1.-road*.35*smoothstep(.2,.9,exp(-pow((ad-.92)/.35,2.)))); 
  float film=0.; if(wt>.02){ float low=1.-ht; float bowl=texture(tN,W.xz/7.7+.13).b; film=smoothstep(1.05,1.40,low*.42+bowl*.75+wt*.62-.25*ad/hw*road+.10*road)*smoothstep(.93,.985,n0.y)*(1.-rock); film*=road>.5||env!=2?1.:.0; film*=env==0||env==3?mix(.22,1.,road):1.; al*=mix(1.,porous,wt); rg=mix(rg,rg*.52+.06,wt*.85); al*=mix(1.,.72,film); rg=mix(rg,.045,film); n=normalize(mix(n,n0,film*.93)); if(wet.y>.01&&dist<34.){ vec2 k=ripple(W.xz,wet.y)*smoothstep(34.,14.,dist); n=normalize(n+vec3(k.x,0.,k.y)*(.05+.30*film)); } }
  if(sn>0.){ float s=smoothstep(.25,.6,sn+(ht-.5)*.35+(fine-.5)*.3); al=mix(al,vec3(.80,.84,.90)*(1.-.3*sat(rut)),s); rg=mix(rg,.75,s); n=normalize(mix(n,n0,s*.6)); }
  float depth=vB.w-W.y; if(depth>0.&&vB.w>-900.) { al*=mix(vec3(1.),vec3(.42,.48,.42),sat(depth*4.)); } else if(depth>-.25&&vB.w>-900.){ al*=mix(1.,.62,sat(depth*4.+1.)); rg*=mix(1.,.6,sat(depth*4.+1.)); }
  ao*=mix(1.,.72+.28*smoothstep(.0,.45,ht),smoothstep(60.,10.,dist)); ao*=carao(vP); if((env==0||env==3)&&road<.5) ao*=mix(1.,.80,uG.y);
  Mat m; m.a=al; m.r=clamp(rg,.04,1.); m.m=0.; m.n=n; m.ao=ao; m.tr=0.; m.coat=0.; float sh=shade(vP,n0); vec3 c=lit(vP,v,m,sh); if(env==2||sn>.4){ float sp=step(.9965,h12(floor(W.xz*90.)))*smoothstep(12.,2.,dist)*(1.-road*.6); c+=sunc.rgb*sh*sp*pow(max(dot(reflect(-v,normalize(n0+h32(floor(W.xz*90.))-.5)),sun.xyz),0.),12.)*2.; }
  o=vec4(fogit(c,vP),1.); }
//@plant.v
layout(location=0) in vec3 aP; layout(location=1) in vec3 aN; layout(location=2) in vec2 aU; layout(location=3) in vec4 aL; layout(location=4) in vec4 iP; layout(location=5) in vec4 iQ;
#ifdef ROD
uniform vec4 uN[18]; uniform vec4 uD; uniform vec4 uE;
#endif
uniform vec4 uM; out vec3 vP,vN,vO; out vec2 vU; out vec3 vL; out float vT;
void main(){ float s=iP.w; float sy=sin(iQ.x),cy=cos(iQ.x); vec3 p=vec3(aP.x*cy+aP.z*sy,aP.y,-aP.x*sy+aP.z*cy)*s, n=vec3(aN.x*cy+aN.z*sy,aN.y,-aN.x*sy+aN.z*cy); vT=0.;
#ifdef ROD
  float hh=aL.b>0.?aL.b*uM.x*s:p.y; float t=(hh-uD.w)/uD.z+1.-uD.x; float k=clamp(t,uD.x>0.?-.0:0.,uD.y-1.0001); int i=int(k); vec3 a=uN[i].xyz,b=uN[i+1].xyz; vec3 y=normalize(b-a); vec3 y2=y; if(i+2<int(uD.y)) y2=normalize(uN[i+2].xyz-b); y=normalize(mix(y,y2,fract(k)*.5)); vec3 ax=vec3(y.z,0.,-y.x); float c=y.y, kk=1./(1.+max(c,-.98)); 
  #define TW(q) ((q)*c+cross(ax,(q))+ax*dot(ax,(q))*kk)
  vec3 off=vec3(p.x,p.y-hh,p.z); vT=max(uD.x>0.?-t:-1.,(t-(uD.y-1.))*uE.x); if(aL.g>.5&&uD.x>0.&&t<0.) off*=.6; vP=mix(a,b,fract(k))+TW(off)+(t<0.&&uD.x<.5?vec3(0.,(t)*uD.z,0.):vec3(0.)); if(t>uD.y-1.) vP+=y*(t-(uD.y-1.))*uD.z; n=TW(n);
#else
  float g=TIME*1.3+iP.x*.21+iP.z*.17; float am=length(wind.xz)*.0011*(1.+.6*sin(g*.37)); float h=p.y; vec2 wd=normalize(wind.xz+1e-3); p.xz+=wd*am*h*h*(.55+.45*sin(g))*.6/max(uM.x*.1,1.); if(aL.g<.5){ float f=length(wind.xz)*.005; p+=vec3(sin(g*3.1+p.y*2.3+p.x*3.),sin(g*2.7+p.x*4.)*.6,cos(g*2.9+p.y*2.1+p.z*3.))*f; } p.x+=iQ.z*p.y; p.z+=iQ.w*p.y; vP=p+iP.xyz-cam.xyz;
#endif
  vN=n; vU=aU; vL=vec3(aL.r,aL.g,iQ.y); vO=p; gl_Position=VP*vec4(vP,1.); 
#ifdef DEPTHONLY
  gl_Position.z=max(gl_Position.z,-gl_Position.w);
#endif
}
//@plant.f
uniform sampler2DArray tT; uniform vec4 uM; uniform vec4 uK; uniform vec4 uF; in vec3 vP,vN,vO; in vec2 vU; in vec3 vL; in float vT; layout(location=0) out vec4 o;
#ifdef BAKE
layout(location=1) out vec4 o1;
#endif
void main(){ float wood=step(.5,vL.g); vec4 t=texture(tT,vec3(vU,mix(uK.x,uK.y,wood))); if(vT>0.03) discard; float al=t.a; if(uK.z<.5) wood=1.;
#ifndef DEPTHONLY
  if(wood<.5){ float lod=.5*log2(max(dot(dFdx(vU),dFdx(vU)),dot(dFdy(vU),dFdy(vU)))*1048576.); al*=1.+clamp(lod,0.,4.)*.28; al=(al-.45)/max(fwidth(al),.02)+.5; } else al=1.;
  if(uF.x>0.){ float d=length(vP); float f=sat((uF.x-d)/uF.y); if(f<=0.) discard; al*=smoothstep(0.,.8,f+(.5-h12(floor(vU*64.)+vL.b*9.))*.6); }
  if(al<.12) discard;
#else
  if(wood<.5&&al<.42) discard; if(uF.x>0.&&length(vP)>uF.x) discard;
#endif
#ifndef DEPTHONLY
  vec3 n=normalize(vN); if(wood<.5&&!gl_FrontFacing) n=n; vec3 a=t.rgb*t.rgb; 
#ifdef BAKE
  o=vec4(sqrt(a),1.); o1=vec4(n*.5+.5,vL.r*mix(.5,1.,1.-wood)); if(al<.5) discard; return;
#else
  vec3 W=vP+cam.xyz; int env=int(misc.x+.5); if(wood<.5){ if(env==3){ float q=vL.b+.35*(texture(tN,vO.xz/9.+vL.b).b-.5); vec3 au=q<.35?vec3(1.9,1.05,.20):q<.62?vec3(2.1,.62,.14):q<.80?vec3(1.7,.34,.10):vec3(1.1,1.0,.45); a=dot(a,vec3(.45,.5,.2))*au; } else { float g=dot(a,vec3(.35,.55,.1)); a=mix(a,g*(env==2?vec3(.62,1.02,.62):vec3(.66,1.12,.36)),env==1?0.:.72); a*=mix(vec3(.80,.92,.76),vec3(1.12,1.04,.86),vL.b); } a*=uM.y; } else { float h=dot(t.rgb,vec3(.33)); vec2 ux=dFdx(vU),uy=dFdy(vU); float ly=mix(uK.x,uK.y,wood); float hx=dot(texture(tT,vec3(vU+ux,ly)).rgb,vec3(.33))-h,hy=dot(texture(tT,vec3(vU+uy,ly)).rgb,vec3(.33))-h; vec3 px=dFdx(vP),py=dFdy(vP),r1=cross(py,n),r2=cross(n,px); float dt=dot(px,r1); n=normalize(abs(dt)*n-sign(dt)*uM.z*smoothstep(30.,4.,length(vP))*(hx*r1+hy*r2)); a*=mix(.8,1.1,vL.b); }
  Mat m; m.a=a; m.r=wood>.5?.85:.52; m.m=0.; m.n=n; m.ao=mix(.25,1.,vL.r); m.tr=wood>.5?0.:.75; m.coat=0.; float w=wet.x; m.a*=mix(1.,wood>.5?.55:.85,w); m.r=mix(m.r,wood>.5?.42:.26,w*.8);
  if(uK.z<.5&&(env==0||env==3)){ float mo=smoothstep(.45,.75,n.y*.7+texture(tN,W.xz/2.3).b*.6); m.a=mix(m.a,vec3(.045,.065,.018)*(.6+t.g),mo*.75); }
  float sn=max(snowk(n,W),env==2?smoothstep(wood>.5?.35:.10,.75,n.y+.5*(texture(tN,(vO.xz+vO.y)/2.1).b-.5)):0.); m.a=mix(m.a,vec3(.78,.82,.88),sn*(wood>.5?.95:.85)); m.r=mix(m.r,.8,sn); m.tr*=1.-sn*.7;
  if(uK.z<.5) m.ao*=smoothstep(-.1,.5,vO.y)*.5+.5;
  float sh=shade(vP,wood>.5?normalize(vN):vec3(0.)); o=vec4(fogit(lit(vP,normalize(-vP),m,sh),vP),al); 
#endif
#else
  o=vec4(1.);
#endif
}
//@card.v
layout(location=4) in vec4 iP; layout(location=5) in vec4 iQ; uniform vec4 uM; out vec3 vP; out vec4 vU; out vec3 vL; flat out vec4 vR; out float vH;
void main(){ vec2 q=vec2(gl_VertexID&1,gl_VertexID>>1); vec3 c=iP.xyz-cam.xyz; vec3 e=
#ifdef DEPTHONLY
  sun.xyz;
#else
  -c;
#endif
  vec2 f=normalize(e.xz+1e-4); vec3 r=vec3(f.y,0.,-f.x); float s=iP.w; vec3 p=r*(q.x-.5)*uM.x*2.*s; float h=q.y*uM.w*s; p.y+=h; float g=TIME*1.3+iP.x*.21+iP.z*.17; p.xz+=normalize(wind.xz+1e-3)*length(wind.xz)*.0011*h*h*(.55+.45*sin(g))*.6/max(uM.w*.1,1.); p.x+=iQ.z*h; p.z+=iQ.w*h; vP=c+p; 
  float a=(atan(f.x,f.y)-iQ.x)/(2.*PI)*8.; float k=floor(a); float x=a-k; vU=vec4((mod(k,8.)+q.x)/8.,(mod(k+1.,8.)+q.x)/8.,q.y,x); vL=vec3(iQ.y,h,0.); vR=vec4(cos(iQ.x),sin(iQ.x),f); vH=q.y; gl_Position=VP*vec4(vP,1.); }
//@card.f
uniform sampler2DArray tI1,tI2; uniform vec4 uM,uK,uF; in vec3 vP; in vec4 vU; in vec3 vL; flat in vec4 vR; in float vH; layout(location=0) out vec4 o;
void main(){ float k=smoothstep(.25,.75,vU.w); vec4 a=mix(texture(tI1,vec3(vU.xz,uK.w)),texture(tI1,vec3(vU.yz,uK.w)),k);
#ifdef DEPTHONLY
  if(a.a<.45||length(vP)<uF.x-2.) discard; o=vec4(1.);
#else
  float a0=max(a.a,.04); vec2 du=vec2(dFdx(vU.z),dFdy(vU.z))*512.; float ld=max(.5*log2(dot(du,du)+1e-6),0.); a.a=min(a.a*(1.+ld*.22),1.); float al=(a.a-.42)/max(fwidth(a.a),.03)+.5; float d=length(vP); if(uF.x>0.) al*=smoothstep(uF.x-uF.y,uF.x-uF.y*.45,d); al=min(al,1.); if(al<.12) discard; vec4 b=mix(texture(tI2,vec3(vU.xz,uK.w)),texture(tI2,vec3(vU.yz,uK.w)),k); b/=a0; vec3 n=b.rgb*2.-1.; n=normalize(vec3(n.x*vR.x+n.z*vR.y,n.y,-n.x*vR.y+n.z*vR.x)); vec3 c=a.rgb*a.rgb/(a0*a0); int env=int(misc.x+.5); vec3 W=vP+cam.xyz; float leaf=smoothstep(-.02,.05,c.g-max(c.r,c.b)*.98)*uK.z; float q0=vL.x+.35*(texture(tN,vec2(vU.x*7.+vL.x,vH*2.)).b-.5);
  if(env==3){ vec3 au=q0<.35?vec3(1.9,1.05,.20):q0<.62?vec3(2.1,.62,.14):q0<.80?vec3(1.7,.34,.10):vec3(1.1,1.0,.45); c=mix(c,dot(c,vec3(.45,.5,.2))*au*uM.y,leaf); } else { float g=dot(c,vec3(.35,.55,.1)); vec3 l=mix(c,g*(env==2?vec3(.62,1.02,.62):vec3(.66,1.12,.36)),env==1?0.:.72)*mix(vec3(.80,.92,.76),vec3(1.12,1.04,.86),vL.x)*uM.y; c=mix(c,l,leaf); }
  Mat m; m.a=c; m.r=.6; m.m=0.; m.n=n; m.ao=mix(.25,1.,b.a); m.tr=.6; m.coat=0.; m.a*=mix(1.,.8,wet.x); float sn=max(snowk(n,W),env==2?smoothstep(.10,.75,n.y+.5*(texture(tN,vec2(vU.x*9.+vL.x,vH*3.)).b-.5)):0.); m.a=mix(m.a,vec3(.78,.82,.88),sn*.85); m.tr*=1.-sn*.7; float sh=shade(vP,vec3(0.)); o=vec4(fogit(lit(vP,normalize(-vP),m,sh),vP),al);
#endif
}
//@grass.v
precision highp sampler2DArray; uniform sampler2DArray tA,tB,tK; uniform vec4 uC; uniform vec4 uH,uW; uniform ivec4 uB; out vec3 vP,vN; out vec4 vA;
void main(){ int id=gl_InstanceID; int n=int(uC.z); vec2 g=floor((cam.xz+uW.xy*uW.z*.6)/uC.x)+vec2(uB.x+id%uB.z,uB.y+id/uB.z)-floor(uC.z*.5); vec2 e0=(g+.5)*uC.x-cam.xz; if(dot(e0,uW.xy)<-1.2||dot(e0,e0)>uW.z*uW.z*1.05){ gl_Position=vec4(2.,2.,2.,1.); vA=vec4(0.); vP=vN=vec3(0.); return; } vec3 r=h32(g+uC.w*17.); vec2 w=(g+r.xy)*uC.x; int l=int(uC.y); for(int q=0;q<3;q++){ vec2 e=w/cl[l].z-cl[l].xy; if(l<3&&(min(e.x,e.y)<3.||max(e.x,e.y)>250.)) l++; } float cs=cl[l].z; vec2 q=w/cs; ivec2 i=ivec2(floor(q)); vec2 f=q-vec2(i);
  #define A(x,y) texelFetch(tA,ivec3((i+ivec2(x,y))&255,l),0)
  vec4 b=texelFetch(tB,ivec3(ivec2(round(q))&255,l),0), k=texelFetch(tK,ivec3(ivec2(round(q))&255,l),0); vec4 a00=A(0,0); float h=f.x+f.y<1.?a00.x+(A(1,0).x-a00.x)*f.x+(A(0,1).x-a00.x)*f.y:A(1,1).x+(A(0,1).x-A(1,1).x)*(1.-f.x)+(A(1,0).x-A(1,1).x)*(1.-f.y);
  vec3 c=vec3(w.x,h,w.y)-cam.xyz; float ds=length(c.xz); float R=uW.z; float patchy=textureLod(tN,w/31.,0.).b*.65+textureLod(tN,w/7.,0.).b*.35; float den=uH.w; int env=int(misc.x+.5); float ok=step(k.g,.35+r.z*.2)*step(k.b,.55+.5*r.x)*step(1.-den,r.z*.6+patchy*.7)*step(.72,sqrt(1.-a00.z*a00.z-a00.w*a00.w))*step(b.w,h-.01); if(env==4&&max(abs(w.x),abs(w.y))<76.) ok=0.;
  float tall=uH.x*(.45+patchy*1.1)*(.6+.8*r.x)*smoothstep(R,R*.72,ds)*(1.-.45*k.b); if(uC.y>.5) tall*=smoothstep(uC.w-3.,uC.w+1.,ds); float flat_=sat(b.z*2.); vec3 lc=(CI*vec4(c,1.)).xyz; float under=carr.w*(1.-smoothstep(-.1,.25,max(abs(lc.x)-carr.x,abs(lc.z)-carr.z)))*step(abs(lc.y),1.); flat_=max(flat_,under); tall*=1.-.80*flat_; if(ok<.5||tall<.02){ gl_Position=vec4(2.,2.,2.,1.); vA=vec4(0.); vP=vN=vec3(0.); return; }
  int bl=gl_VertexID/9, vi=gl_VertexID%9; vec3 q3=h32(g*3.1+float(bl)*7.7); float an=q3.x*6.283; vec2 dir=vec2(cos(an),sin(an)), sd=vec2(-dir.y,dir.x); float t=vi<3?(vi==2?.5:0.):vi<6?(vi==3?0.:.5):(vi==8?1.:.5); float sx=vi==0?-1.:vi==1?1.:vi==2?-1.:vi==3?1.:vi==4?1.:vi==5?-1.:vi==6?-1.:vi==7?1.:0.; tall*=.6+.7*q3.y; float wd=uH.y*(1.-t*.72)*(.7+.6*q3.z)*(1.+ds*.045); float gu=sin(TIME*2.1+w.x*.35+w.y*.22)*.5+sin(TIME*5.3+w.x*1.7+q3.x*6.)*.25; vec2 lean=dir*(.22+.5*q3.z+flat_*1.6)+wind.xz*.022*(1.+gu); lean*=t*t*tall; vec3 p=vec3(dir*q3.y*uC.x*.62+sd*sx*wd*.5+lean,0.).xzy; p.y=t*tall*(1.-.22*dot(lean,lean)/(tall*tall+1e-4)); 
  vP=c+p; vN=normalize(vec3(-dir.x*.55+sd.x*sx*.5,1.,-dir.y*.55+sd.y*sx*.5)); vA=vec4(t,r.z,patchy,q3.y); gl_Position=VP*vec4(vP,1.); }
//@grass.f
uniform vec4 uC1,uC2; in vec3 vP,vN; in vec4 vA; layout(location=0) out vec4 o;
void main(){ vec3 c=mix(uC1.rgb,uC2.rgb,vA.x*.75+vA.w*.25); c*=.7+.6*vA.y; c=mix(c,vec3(.30,.235,.115),smoothstep(.45,.9,vA.w*.6+vA.z*.6)*uC1.w); Mat m; m.a=c*mix(1.,.8,wet.x); m.r=mix(.6,.35,wet.x); m.m=0.; m.n=normalize(vN); m.ao=mix(.28,1.,vA.x)*mix(1.,carao(vP),.8); m.tr=.8; m.coat=0.; float sn=max(wet.z,uC2.w)*smoothstep(.45,1.,vA.x); m.a=mix(m.a,vec3(.8,.84,.9),sn*.8); float sh=shade(vP,vec3(0.,1.,0.)); o=vec4(fogit(lit(vP,normalize(-vP),m,sh),vP),1.); }
//@box.v
layout(location=0) in vec3 aP; layout(location=1) in vec3 aN; uniform vec4 uP,uB,uQ; out vec3 vP,vN,vL; void main(){ vec3 b=aP*uB.xyz; float s=sin(uQ.y),c=cos(uQ.y); 
  #define TB(b) vec3(b.x,b.y*c+b.z*s,-b.y*s+b.z*c)
  float sy=sin(uQ.x),cy=cos(uQ.x);
  #define TY(a) vec3(a.x*cy+a.z*sy,a.y,-a.x*sy+a.z*cy)
  vec3 a=TB(b); vec3 n=TB(aN); vP=TY(a)+uP.xyz-cam.xyz; vN=TY(n); vL=b; gl_Position=VP*vec4(vP,1.); }
//@box.f
uniform sampler2DArray tT,tTn; uniform vec4 uQ; in vec3 vP,vN,vL; layout(location=0) out vec4 o; void main(){
#ifdef DEPTHONLY
  o=vec4(1.);
#else
  vec3 n=normalize(vN); vec3 a=abs(normalize(cross(dFdx(vL),dFdy(vL)))); vec2 u=a.x>a.y&&a.x>a.z?vL.zy:a.y>a.z?vL.xz:vL.xy; vec4 t=texture(tT,vec3(u/2.4,5.)); Mat m; m.a=t.rgb*t.rgb*1.5; m.r=.8; m.m=0.; m.ao=1.; m.tr=0.; m.coat=0.; m.n=bump(n,vP,t.a*.006); if(uQ.z>.5){ float s=step(.5,fract((uQ.z>1.5?u.x*.8+u.y*.8:u.x*.5))); if(uQ.z>1.5&&a.y<.5) m.a=mix(vec3(.62,.61,.57),vec3(.50,.03,.02),s)*(.6+.5*t.g); } m.a*=mix(1.,.55,wet.x); m.r=mix(m.r,.3,wet.x); float sn=snowk(n,vP+cam.xyz); m.a=mix(m.a,vec3(.8,.84,.9),sn); o=vec4(fogit(lit(vP,normalize(-vP),m,shade(vP,n)),vP),1.);
#endif
}
//@post.v
uniform vec4 uN[18]; uniform vec4 uD; out vec3 vP,vN; out vec2 vU; void main(){ int s=gl_VertexID/6, r=gl_InstanceID, k=gl_VertexID%6; vec2 e=vec2(k==1||k==2||k==4,k==2||k==4||k==5); float a=(float(s)+e.x)/8.*2.*PI; int n=int(uD.y); float t=(float(r)+e.y); int i=min(int(t),n-2); vec3 A=uN[i].xyz,B=uN[i+1].xyz; vec3 y=normalize(B-A); vec3 x=normalize(cross(y,vec3(.1,.02,1.))),z=cross(x,y); vec3 d=x*cos(a)+z*sin(a); vN=d; vP=mix(A,B,t-float(i))+d*.045; vU=vec2(a,(t+uD.x)/uD.w); gl_Position=VP*vec4(vP,1.); }
//@post.f
in vec3 vP,vN; in vec2 vU; layout(location=0) out vec4 o; void main(){
#ifdef DEPTHONLY
  o=vec4(1.);
#else
  vec3 n=normalize(vN); vec3 a=vec3(.70,.69,.65); vec3 v=normalize(-vP); if(misc.x==2.) a=fract(vU.y*2.5)<.5?vec3(.75,.12,.04):vec3(.8,.75,.12); else if(vU.y>.72&&vU.y<.88) a=vec3(.60,.05,.03); else if(vU.y>.9) a=vec3(.05); Mat m; m.a=a*(.75+.35*texture(tN,vU*vec2(.2,.7)).b); m.r=.5; m.m=0.; m.n=n; m.ao=1.; m.tr=0.; m.coat=0.; vec3 c=lit(vP,v,m,shade(vP,n)); if(vU.y>.72&&vU.y<.88&&lp.w>0.){ vec3 l=normalize(vP-lp.xyz); c+=vec3(1.4,.08,.04)*lp.w*pow(max(dot(-l,v),0.),30.)*sat(dot(l,ld.xyz)*4.-3.)*.12; } o=vec4(fogit(c,vP),1.);
#endif
}
//@water.v
precision highp sampler2DArray; uniform sampler2DArray tA,tB; uniform sampler2D tW; uniform ivec4 uR; uniform vec4 uW; out vec3 vP; out vec4 vD; out vec2 vG;
void main(){ int l=uR.z; ivec2 c=uR.xy+ivec2(gl_VertexID>>1,gl_InstanceID+(gl_VertexID&1)); vec2 w; float y=-1e4,gd,fo=0.,fl=0.; vG=vec2(0.);
  if(uW.x>.5){ ivec2 g=c+ivec2(uW.yz); ivec2 t=ivec2(((g%192)+192)%192); vec4 a=texelFetch(tW,t,0); w=vec2(g)*cl[0].z; gd=a.x-a.y; float s=0.,k=0.;
    #define WT(x,z) texelFetch(tW,ivec2(((g+ivec2(x,z))%192+192)%192),0)
    vec4 e=WT(1,0),f=WT(-1,0),h=WT(0,1),i=WT(0,-1); if(a.y>.0015){ y=a.x; fo=a.z; fl=a.w; vG=vec2((e.y>.0015?e.x:a.x)-(f.y>.0015?f.x:a.x),(h.y>.0015?h.x:a.x)-(i.y>.0015?i.x:a.x))/(2.*cl[0].z); } else { vec4 j=WT(1,1),m=WT(-1,1),n=WT(1,-1),o2=WT(-1,-1);
      #define AC(q) if(q.y>.0015){ s+=q.x; k+=1.; fo=max(fo,q.z); }
      AC(e) AC(f) AC(h) AC(i) AC(j) AC(m) AC(n) AC(o2) if(k>0.) y=min(s/k,gd+.02); } }
  else { ivec2 g=c+ivec2(cl[l].xy); w=vec2(g)*cl[l].z; gd=texelFetch(tA,ivec3(g&255,l),0).x; y=texelFetch(tB,ivec3(g&255,l),0).w; if(y<-900.||y<gd-.4) for(int j=-1;j<=1;j++) for(int i=-1;i<=1;i++) y=max(y,texelFetch(tB,ivec3((g+ivec2(i,j))&255,l),0).w); }
  float dry=y<-900.?1.:0.; if(dry>.5) y=gd-1.; vP=vec3(w.x,y,w.y)-cam.xyz; vD=vec4(y-gd,fo,fl,dry); gl_Position=VP*vec4(vP,1.); }
//@water.f
uniform sampler2D tC,tD; uniform vec4 uMud; in vec3 vP; in vec4 vD; in vec2 vG; layout(location=0) out vec4 o;
vec3 posAt(vec2 u){ float z=textureLod(tD,u,0.).r; vec4 q=IVP*vec4(u*2.-1.,z*2.-1.,1.); return q.xyz/q.w; }
void main(){ if(vD.w>.02) discard; float dep=vD.x; vec3 W=vP+cam.xyz; vec3 v=normalize(-vP); float dist=length(vP); vec2 g=-vG*1.15; float wv=length(wind.xz); vec2 fw=wind.xz*TIME*.12; float big=smoothstep(.05,.8,dep);
  g+=((texture(tN,W.xz/1.9+fw*.31).ba-.5)*.055+(texture(tN,W.zx/.63-fw*.55).ba-.5)*.04)*(.12+wv*.11)*mix(.25,1.,big)*smoothstep(220.,8.,dist); if(wet.y>.01&&dist<26.) g+=ripple(W.xz,wet.y)*.22*smoothstep(24.,5.,dist); vec3 n=normalize(vec3(g.x,1.,g.y)); float nv=max(dot(n,v),.02); float F=.02+.98*pow(1.-nv,5.); vec2 u=gl_FragCoord.xy*res.zw;
  // bed through the water
  vec2 ru=u-n.xz*sat(dep*3.)*.06/(1.+dist*.08)*vec2(1.,-1.); vec3 bp=posAt(ru); if(bp.y>vP.y+.02) { ru=u; bp=posAt(u); } float th=max(length(bp)-dist,0.); th=min(th,8.); vec3 bed=textureLod(tC,ru,0.).rgb; vec3 ab=uMud.a*(vec3(2.6,2.2,3.0)-uMud.rgb*2.); vec3 T=exp(-ab*th); float sh=shade(vP,vec3(0.,1.,0.)); vec3 inl=textureLod(tI,vec3(0.,1.,0.),0.).rgb+sunc.rgb*sh*max(sun.y,0.); vec3 body=uMud.rgb*inl*.16; vec3 c=bed*T+body*(1.-T);
  // what is above, marched through the picture, sky where it leaves it
  vec3 r=reflect(-v,n); r.y=abs(r.y); vec3 sk=textureLod(tE,r,.5+min(dist*.01,1.)).rgb; float hit=0.; vec3 rc=sk; if(dist<140.&&misc.w<.5){ float st=.10+dist*.018; vec3 p=vP+r*st*(.6+.4*h12(gl_FragCoord.xy)); vec2 pu=u; for(int i=0;i<36;i++){ vec4 q=VP*vec4(p,1.); if(q.w<.1) break; vec2 s=q.xy/q.w*.5+.5; if(s.x<0.||s.x>1.||s.y<0.||s.y>1.) break; vec3 b=posAt(s); float d=length(p)-length(b); if(d>0.&&d<st*2.6+.25){ vec3 a=p-r*st,e=p; for(int k=0;k<5;k++){ vec3 m=(a+e)*.5; vec4 z=VP*vec4(m,1.); s=z.xy/z.w*.5+.5; if(length(m)>length(posAt(s))) e=m; else a=m; } vec2 ed=smoothstep(vec2(0.),vec2(.09),s)*smoothstep(vec2(1.),vec2(.91),s); hit=ed.x*ed.y; rc=textureLod(tC,s,0.).rgb; break; } st*=1.13; p+=r*st; } } vec3 rf=mix(sk,rc,hit); 
  vec3 h=normalize(sun.xyz+v); float sp=min(ggx(max(dot(n,h),0.),.012),700.)*.25; rf+=sunc.rgb*sh*sp*.9*max(sun.y+.1,0.); c=mix(c,rf,F); Mat m; m.a=vec3(.35); m.r=.2; m.m=0.; m.n=n; c+=lamps(vP,n,v,m)*.10;
  float fm=vD.y*smoothstep(.25,.75,texture(tN,W.xz/.55+vG*.3+TIME*.02).b+vD.y*.4); fm=max(fm,smoothstep(.02,.0,dep)*0.); c=mix(c,inl*.32*vec3(.92,.90,.84),sat(fm)*.75); float e=smoothstep(.0,.012,dep); o=vec4(fogit(c,vP),e); }
