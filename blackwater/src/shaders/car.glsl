//@car.v
layout(location=0) in vec3 aP; layout(location=1) in vec4 aK; layout(location=2) in vec2 aU; layout(location=3) in vec4 aA; layout(location=4) in vec4 aC; uniform sampler2D tQ; uniform ivec4 uL; uniform vec4 uO,uZ; uniform float uDy; uniform vec3 uOrg; out vec3 vP,vN,vM; out vec2 vU; flat out vec4 vA; out vec4 vC; flat out float vKd; out vec4 vX; out float vAo;
vec4 nd(int k,int r){ k+=uL.x; return texelFetch(tQ,ivec2(k&63,(k>>6)+r*32),0); }
void main(){ vec3 q=max((aP-uO.xyz)/uZ.xyz,0.); ivec3 n=uL.yzw; ivec3 c=min(ivec3(q),n-2); vec3 f=clamp(q-vec3(c),0.,1.); vec3 P=vec3(0.),dx=vec3(0.),dy=dx,dz=dx; vec4 X=vec4(0.); float ws=0.; vec3 av=vec3(0.); float ac=0.; vec4 N[8]; 
  for(int k=0;k<8;k++){ ivec3 e=ivec3(k&1,k>>1&1,k>>2); int id=c.x+e.x+n.x*(c.y+e.y+n.y*(c.z+e.z)); N[k]=nd(id,0); if(N[k].w>.5){ av+=N[k].xyz; ac+=1.; } }
  bool full=ac>7.5; vec3 mean=av/max(ac,1.); for(int k=0;k<8;k++){ vec3 e=vec3(k&1,k>>1&1,k>>2); vec3 w3=mix(1.-f,f,e); vec3 g=e*2.-1.; int id=c.x+(k&1)+n.x*(c.y+(k>>1&1)+n.y*(c.z+(k>>2))); if(N[k].w<.5) continue; float w=w3.x*w3.y*w3.z; P+=N[k].xyz*w; ws+=w; X+=nd(id,1)*w; dx+=N[k].xyz*g.x*w3.y*w3.z; dy+=N[k].xyz*g.y*w3.x*w3.z; dz+=N[k].xyz*g.z*w3.x*w3.y; }
  if(ws>1e-4){ P/=ws; X/=ws; } else P=mean; vec3 nn=aK.xyz; dx/=uZ.x; dy/=uZ.y; dz/=uZ.z; float ex=length(dx),ey=length(dy),ez=length(dz); vec3 m; if(full) m=normalize(nn.x*cross(dy,dz)+nn.y*cross(dz,dx)+nn.z*cross(dx,dy)); else m=normalize(transpose(mat3(CI))*nn);
  vX=vec4(X.x,X.y,full?max(max(1.-ex,1.-ey),max(1.-ez,abs(dot(dx,dy)/(ex*ey+1e-4))*.6)):0.,X.w); vP=P-uOrg; vN=m; vM=aP; vU=aU; vKd=aK.w*127.; vA=aA; vAo=aA.x; vC=aC; gl_Position=VP*vec4(vP,1.); }
//@wheel.v
layout(location=0) in vec3 aP; layout(location=1) in vec4 aK; layout(location=2) in vec2 aU; layout(location=3) in vec4 aA; layout(location=4) in vec4 aC; uniform mat4 uM; uniform vec4 uGnd; uniform vec4 uFl; out vec3 vP,vN,vM; out vec2 vU; flat out vec4 vA; out vec4 vC; flat out float vKd; out vec4 vX; out float vAo;
void main(){ vP=(uM*vec4(aP,1.)).xyz; vN=normalize(mat3(uM)*aK.xyz); float d=dot(vP,uGnd.xyz)-uGnd.w; float k=aK.w*127.; if(k>2.5&&k<3.5){ if(d<.004){ vP+=uGnd.xyz*(.004-d); vec3 ax=normalize(uM[0].xyz); vP+=ax*sign(dot(vP-uM[3].xyz,ax))*(.004-d)*uFl.x; } else if(uFl.y>.5&&d<.16){ vP+=uGnd.xyz*-.0; } } vM=aP; vU=aU; vKd=k; vA=aA; vAo=aA.x; vC=aC; vX=vec4(uFl.z,0.,0.,uFl.w); gl_Position=VP*vec4(vP,1.); }
//@car.f
uniform sampler2DArray tL; uniform sampler2D tC; uniform vec4 uPt; uniform float uPane[8]; uniform vec4 uCk; uniform vec4 uGl; in vec3 vP,vN,vM; in vec2 vU; flat in vec4 vA; in vec4 vC; flat in float vKd; in vec4 vX; in float vAo; layout(location=0) out vec4 o;
float drops(vec2 u,float sz,out vec2 g){ vec2 q=u/sz; vec2 c=floor(q); g=vec2(0.); float b=0.; for(int y=-1;y<=1;y++) for(int x=-1;x<=1;x++){ vec2 k=c+vec2(x,y); vec3 r=h32(k); if(r.z>uCk.w*.62) continue; vec2 e=q-k-r.xy; float ra=.16+.34*fract(r.z*7.3); float l=length(e); if(l<ra){ float h=sqrt(1.-l*l/(ra*ra)); if(h>b){ b=h; g=e/ra; } } } return b; }
float crack(vec2 p,vec2 c,float k){ vec2 d=p-c; float r=length(d),a=atan(d.y,d.x); float n=9.+4.*h11(k); float s=a/(2.*PI)*n; float i=floor(s+.5); float ja=(h11(i+k*3.)-.5)*.6; float w=abs(s-i-ja*.4-(texture(tN,vec2(r*.35,i*.13+k)).b-.5)*.9)*r*6.28/n; float l=smoothstep(.0045,.001,w)*step(.02,r); float rr=log(r+.03)*3.6+(texture(tN,vec2(a*.3,k)).b-.5)*.8; l+=smoothstep(.10,.02,abs(fract(rr)-.5)*r*1.2)*smoothstep(.55,.12,r)*step(.35,h11(floor(rr)*7.+i)); return l+smoothstep(.05,.0,r)*.7; }
float fold(vec3 p){ return abs(n3(p*7.+3.)-.5)*1.5+abs(n3(p*15.+9.)-.5)*.5; }
void main(){ int kd=int(vKd+.5); int pn=int(vA.z*255.+.5); vec3 n=normalize(vN); vec3 v=normalize(-vP); 
#ifdef GLASS
  if(kd!=6) discard; float br=pn<8?uPane[pn]:0.; if(br>0.&&pn!=0) discard;
#else
  if(kd==6) discard;
#endif
#ifdef DEPTHONLY
  o=vec4(1.); return;
#else
  if(!gl_FrontFacing&&kd!=1&&kd!=0) n=-n; else if(dot(n,v)<0.) n=normalize(n-v*dot(n,v)*1.02);
  vec4 t=vec4(1.); int ly=int(vA.y*255.+.5); if(ly<255) t=texture(tL,vec3(vU,float(ly))); vec4 cc=vC; vec3 al=t.rgb*t.rgb*cc.rgb*cc.rgb; float en=t.a*cc.a; float me=smoothstep(.485,.52,en); float ro=me>.5?(en-.55)/.45:(en-.02)/.43; ro=clamp(ro,.05,1.); vec3 W=vP+cam.xyz;
  vec2 g; vec3 an=abs(n); vec2 mu=abs(normalize(cross(dFdx(vM),dFdy(vM))).y)>.55?vM.xz:vM.zy; bool top=abs(normalize(cross(dFdx(vM),dFdy(vM))).y)>.55;
  float dist=length(vP); float near=smoothstep(5.6,1.6,dist); float dr=0.; vec3 dn=vec3(0.); if(uCk.w>.02&&kd!=7&&near>0.){ vec2 q=mu; if(!top) q.y+=0.; float a=drops(q,.014,g); vec2 g2; vec2 q2=mu*vec2(1.,1.)+vec2(0.,top?0.:TIME*.05*(.5+h11(floor(mu.x/.045)))); float b=drops(q2,.034,g2); if(b>a){ a=b; g=g2; } dr=a*near; dn=top?vec3(g.x,0.,g.y):vec3(0.,g.y,g.x); dn=transpose(mat3(CI))*dn; }
#ifdef GLASS
  float F=.04+.96*pow(1.-max(dot(n,v),0.),5.); float k=0.; if(br>0.){ vec2 q=vM.xy; k=crack(q,vec2(uGl.x,uGl.y),3.)+crack(q,vec2(uGl.x*-.6+.2,uGl.y+.12),8.)*.8; if(br>uGl.z&&length(q-uGl.xy)<.16+.1*texture(tN,q*1.3).b*2.) discard; n=normalize(n+(h32(floor(q*30.+k))-.5)*k*.5); }
  vec2 u=gl_FragCoord.xy*res.zw; float wipe=0.; vec3 rf=envl(reflect(-v,normalize(n+dn*dr*.6)),.03); float sh=shade(vP,n); vec3 h=normalize(sun.xyz+v); rf+=sunc.rgb*sh*min(ggx(max(dot(n,h),0.),sqrt(1.6e-5+nvar(n))),900.)*.2; vec3 tint=vec3(.035,.045,.042); float A=mix(uGl.w,1.,F); vec3 c=rf*F+tint*textureLod(tI,n,0.).rgb*.25; float inside=step(dot(n,v),0.);
  if(dr>.05){ vec2 off=g*vec2(.05,.07); vec3 b=textureLod(tC,clamp(u-off,0.,1.),1.).rgb; float e=smoothstep(.05,.35,dr); c=mix(c,b*(.75+.5*dr)+rf*F*.6,e); A=max(A,e*.92); } float dt=smoothstep(.35,.9,vX.x*1.3+texture(tN,mu*1.1).b*.5-.2); vec3 mud=uCk.rgb*(textureLod(tI,n,0.).rgb+sunc.rgb*sh*max(dot(n,sun.xyz),0.)); c=mix(c,mud,dt*.8); A=max(A,dt*.85); c=mix(c,(textureLod(tI,n,0.).rgb+sunc.rgb*sh*.25)*.75,sat(k)*.75); A=max(A,sat(k)*.8); vec4 f=fogf(vP); o=vec4(mix(c,f.rgb,f.a)*1.,A); 
#else
  float comp=vX.z; float scr=0.; if(kd<=1){ if(comp>.015){ float a=smoothstep(.012,.20,comp); const vec2 E=vec2(.012,0.); float h0=fold(vM); vec3 gr=vec3(fold(vM+E.xyy),fold(vM+E.yxy),fold(vM+E.yyx))-h0; gr=transpose(mat3(CI))*gr/E.x*.030; n=normalize(n-(gr-n*dot(gr,n))*a); } float hs=sat(vX.y); scr=smoothstep(1.-hs*.75,1.-hs*.75+.12,texture(tN,mu*vec2(1.1,3.7)).b*.5+texture(tN,mu*vec2(7.,.9)).b*.5+comp*.7); }
  Mat m; m.a=al; m.r=ro; m.m=me; m.n=n; m.ao=vAo*.92+.08; m.tr=0.; m.coat=0.; vec3 em=vec3(0.);
  if(kd==1){ if(uPt.w>.5) m.a=uPt.rgb*mix(1.,dot(sqrt(al),vec3(.33))*1.4,.25); m.coat=1.-scr; m.r=max(m.r,.34); float fl=h12(floor(vM.xz*900.+vM.y*700.)); m.a*=.94+.12*fl*near; if(scr>0.){ m.a=mix(m.a,vec3(.33,.33,.34),scr*.85); m.m=mix(m.m,.85,scr); m.r=mix(m.r,.42,scr); } }
  else if(kd==2){ m.m=1.; m.a=vec3(.72,.73,.74); m.r=min(m.r,.12); } else if(kd==3){ m.m=0.; m.r=max(m.r,.75); m.a=min(m.a,vec3(.035))+.004; } 
  else if(kd==4){ m.r=.12; m.m=.6; m.a=vec3(.8); m.coat=1.; float f=max(dot(v,ld.xyz),0.); em=vec3(1.,.95,.84)*lp.w*(.35+6.*pow(f,18.)); } else if(kd==5){ m.a=al*vec3(1.,.7,.7); m.r=.15; m.coat=.8; em=vec3(1.,.035,.015)*(ld.w*2.6+lp.w*.18)*(.35+dot(al,vec3(.8))); } else if(kd==7){ m.r=max(m.r,.6); m.ao*=.55; m.a=min(m.a*.40,vec3(.10)); }
  // road dirt thrown up by its own wheels, thicker low down, washed by rain
  float gr=vX.x; float dirt=smoothstep(.95-gr*1.0,1.30-gr*.8,texture(tN,mu*vec2(.9,1.2)).b*.62+texture(tN,mu*5.1).b*.38+.18*(1.-vM.y)); dirt=max(dirt,step(1.02-gr*.35,texture(tN,mu*9.7).a)*gr); if(kd==3) dirt=max(dirt,gr*.8*texture(tN,vU*3.).b); m.a=mix(m.a,uCk.rgb*(.75+.5*texture(tN,mu*13.).b),dirt); m.r=mix(m.r,mix(.92,.35,uCk.w),dirt); m.m*=1.-dirt; m.coat*=1.-dirt;
  float sn=kd==7?0.:snowk(n,vM)*.8; if(wet.z>0.&&kd!=3){ sn*=smoothstep(.6,.95,n.y); m.a=mix(m.a,vec3(.8,.84,.9),sn); m.r=mix(m.r,.8,sn); m.m*=1.-sn; m.coat*=1.-sn; }
  if(kd!=7){ m.a*=mix(1.,kd==3?.7:.9,uCk.w); m.r=mix(m.r,m.r*.6,uCk.w*(1.-m.coat)); if(dr>.02){ m.n=normalize(m.n+dn*.38*smoothstep(.0,.4,dr)); m.coat=max(m.coat,.35*smoothstep(0.,.3,dr)); } }
  float sh=shade(vP,normalize(vN)); vec3 c=lit(vP,v,m,sh)+em; o=vec4(fogit(c,vP),0.);
#endif
#endif
}
//@chip.v
layout(location=4) in vec4 iP; layout(location=5) in vec4 iQ; layout(location=6) in vec4 iR; out vec3 vP; flat out vec4 vT; out vec3 vO;
const int IX[24]=int[24](0,2,4, 2,1,4, 1,3,4, 3,0,4, 2,0,5, 1,2,5, 3,1,5, 0,3,5);
void main(){ int c=IX[gl_VertexID]; vec3 p=c==0?vec3(1,0,0):c==1?vec3(-1,0,0):c==2?vec3(0,0,1):c==3?vec3(0,0,-1):c==4?vec3(0,1,0):vec3(0,-1,0); int k=int(iR.x+.5); vec3 r=h32(vec2(iR.y*913.,float(c)*7.)); p*=.65+.6*r.x; vec3 s=k==0?vec3(1.,.14,.8):k==1?vec3(1.,.05,.7):k==4?vec3(.07,.07,3.2):k==5?vec3(1.,.05,1.4):k==6?vec3(.5,.22,1.8):k==10?vec3(1.,.18,.8):vec3(1.,.8,1.); p*=s*iP.w; if(k==5&&c>3) p.y+=iP.w*.18; vO=p/iP.w; vec3 a=iQ.xyz; float sn=sin(iQ.w),cs=cos(iQ.w); p=p*cs+cross(a,p)*sn+a*dot(a,p)*(1.-cs); if(k==9){ vec3 d=vec3(iR.z,iR.w,iQ.x); } vP=iP.xyz-cam.xyz+p; vT=vec4(float(k),iR.yzw); gl_Position=VP*vec4(vP,1.); }
//@chip.f
uniform vec4 uCk,uPt; in vec3 vP; flat in vec4 vT; in vec3 vO; layout(location=0) out vec4 o; void main(){
#ifdef DEPTHONLY
  o=vec4(1.);
#else
  int k=int(vT.x+.5); vec3 n=normalize(cross(dFdx(vP),dFdy(vP))); vec3 v=normalize(-vP); if(dot(n,v)<0.) n=-n; Mat m; m.r=.7; m.m=0.; m.n=n; m.ao=.85; m.tr=0.; m.coat=0.; float t=vT.y; m.a=vec3(.2); vec3 em=vec3(0.); if(k==0){ m.a=vec3(.10,.16,.15); m.r=.06; m.coat=1.; } else if(k==1){ m.a=t<.6?uPt.rgb:vec3(.05); m.r=.3; m.coat=.8; } else if(k==2){ m.a=uCk.rgb*(1.+t); } else if(k==3){ m.a=uCk.rgb*.55; m.r=.35; } else if(k==4){ m.a=mix(vec3(.05,.09,.02),vec3(.22,.13,.05),step(.7,t)); m.tr=.4; } else if(k==5){ m.a=misc.x==3.?(t<.35?vec3(.62,.34,.06):t<.65?vec3(.70,.20,.05):vec3(.42,.09,.03)):vec3(.10,.17,.03); m.tr=.7; } else if(k==6) m.a=mix(vec3(.13,.09,.06),vec3(.55,.40,.22),step(.5,t)); else if(k==7) m.a=vec3(.8,.84,.9); else if(k==8) m.a=vec3(.50,.36,.22); else if(k==9){ em=mix(vec3(9.,2.4,.4),vec3(14.,8.,3.),t)*vT.z; m.a=vec3(0.); } else { m.a=vec3(.03); m.r=.5; }
  if(k!=0&&k!=9){ m.a*=mix(1.,.75,wet.x); m.r=mix(m.r,.3,wet.x*.7); } float sh=k==9?0.:shade(vP,n); o=vec4(fogit(lit(vP,v,m,sh)+em,vP),1.);
#endif
}
//@puff.v
layout(location=4) in vec4 iP; layout(location=5) in vec4 iQ; layout(location=6) in vec4 iR; out vec3 vP; out vec2 vU; flat out vec4 vC,vD; out vec3 vL;
void main(){ vec2 q=vec2(gl_VertexID&1,gl_VertexID>>1)*2.-1.; vec3 c=iP.xyz-cam.xyz; vec3 f=normalize(-c); vec3 r=normalize(cross(vec3(0.,1.,0.),f)),u=cross(f,r); if(iQ.w>.5&&iQ.w<1.5){ vec3 vv=vec3(iR.x,iR.y,iR.z); vec3 a=vv-f*dot(vv,f); float s=length(a); if(s>.3){ u=a/s; r=normalize(cross(u,f)); u*=1.+min(s*.10,1.1); } } float an=iQ.w>.5&&iQ.w<1.5?0.:iR.w*6.28; q=mat2(cos(an),sin(an),-sin(an),cos(an))*q; vP=c+(r*q.x+u*q.y)*iP.w; vU=vec2(gl_VertexID&1,gl_VertexID>>1)*2.-1.; vC=iQ; vD=iR; float sh=misc.w>.5?1.:shadowAt(c,vec3(0.,1.,0.),6.)*cloudsh(c); float m=max(dot(normalize(c),sun.xyz),0.); vL=textureLod(tI,vec3(0.,1.,0.),0.).rgb*.75+textureLod(tI,vec3(0.,-1.,0.),0.).rgb*.25+sunc.rgb*sh*(.30+1.3*pow(m,5.)); vec3 l=c-lp.xyz; float d=length(l); if(lp.w>0.) vL+=vec3(1.,.93,.8)*lp.w*.35*pow(max(dot(l/d,ld.xyz),0.),14.)/(1.+d*d*.02); if(ld.w>0.){ vec3 b=c-lp.xyz+ld.xyz*carr.z*2.; vL+=vec3(1.,.05,.02)*ld.w*.12/(1.+dot(b,b)*2.); } gl_Position=VP*vec4(vP,1.); }
//@puff.f
uniform sampler2D tD; uniform vec4 uCk; in vec3 vP; in vec2 vU; flat in vec4 vC,vD; in vec3 vL; layout(location=0) out vec4 o;
void main(){ float r=length(vU); if(r>1.) discard; int k=int(vC.w+.5); vec2 s=gl_FragCoord.xy*res.zw; float z=textureLod(tD,s,0.).r; vec4 q=IVP*vec4(s*2.-1.,z*2.-1.,1.); float sc=length(q.xyz/q.w)-length(vP); vec2 nu=vU*.09+vD.w*vec2(7.3,3.1); float n=texture(tN,nu).b*.6+texture(tN,nu*2.7).b*.4; float a; if(k==1){ float m=texture(tN,vU*vec2(.10,.055)+vD.w*vec2(9.1,4.7)).a; a=smoothstep(1.,.2,r)*smoothstep(.40,.80,m*.72+n*.55); } else a=smoothstep(1.,.1,r)*smoothstep(.18+.22*r,.85,n+.12*(1.-r)); a*=vD.w>=0.?1.:1.; a*=fract(vC.z)*0.+1.; float al=a*vC.x*sat(sc/(.05+.35*float(k!=1))); vec3 base=k==1?vec3(.80,.84,.86):k==2?vec3(vC.y):uCk.rgb*1.6; vec3 c=base*vL*(.75+.5*n); vec4 f=fogf(vP); o=vec4(mix(c,f.rgb,f.a),sat(al)); }
//@rain.v
uniform vec4 uV; uniform vec4 uB; out float vA; out vec2 vU; out vec3 vP;
void main(){ vec3 r=h32(vec2(float(gl_InstanceID),3.7)); float B=uB.x; vec3 f=uV.w>.5?vec3(wind.x,-1.4-r.z*.7,wind.z):vec3(wind.x*.9,-8.2-r.z*2.6,wind.z*.9); vec3 p=(r-.5)*2.*B+f*TIME; if(uV.w>.5) p.xz+=vec2(sin(TIME*1.3+r.y*40.),cos(TIME*1.1+r.x*40.))*.35; vec3 a=cam.xyz; p=mod(p-a+B,2.*B)-B; vec3 lc=(CI*vec4(p,1.)).xyz; vec3 rel=f-uV.xyz; vec2 q=vec2(gl_VertexID&1,gl_VertexID>>1); vec3 d; vec3 vd=normalize(p); if(uV.w>.5){ vec3 x=normalize(cross(vd,vec3(0.,1.,0.))),y=cross(x,vd); vec3 st=rel*.012; p+=(x*(q.x-.5)+y*(q.y-.5))*(.018+.018*r.x)*(1.+length(p)*.05)+st*(q.y-.5); } else { vec3 st=rel*.017; vec3 x=normalize(cross(st,vd)); float w=.0026*(1.+length(p)*.30); p+=st*(q.y-.5)+x*(q.x-.5)*w; } vP=p; vU=q; vA=smoothstep(B,B*.6,length(p))*smoothstep(.25,1.1,length(p)); if(all(lessThan(abs(lc-vec3(0.,.75,.15)),vec3(carr.x*.95,.72,carr.z*.62)))&&carr.w>.5) vA=0.; gl_Position=VP*vec4(p,1.); }
//@rain.f
uniform vec4 uV; uniform vec4 uB; in float vA; in vec2 vU; in vec3 vP; layout(location=0) out vec4 o; void main(){ vec2 q=vU*2.-1.; float a; vec3 v=normalize(vP); vec3 c=pano(normalize(vec3(v.x,.35,v.z)),4.)*1.15+sunc.rgb*(.02+.35*pow(max(dot(v,sun.xyz),0.),16.)); vec3 l=vP-lp.xyz; float d=length(l); if(lp.w>0.) c+=vec3(1.,.93,.8)*lp.w*.5*pow(max(dot(l/d,ld.xyz),0.),10.)/(1.+d*d*.03); if(uV.w>.5){ a=smoothstep(1.,.35,length(q)); c=textureLod(tI,vec3(0.,1.,0.),0.).rgb*.85+sunc.rgb*.2; } else a=(1.-q.x*q.x)*(1.-q.y*q.y)*uB.y; vec4 f=fogf(vP); a*=vA*(1.-f.a*.7); if(a<.004) discard; o=vec4(c,a); }
