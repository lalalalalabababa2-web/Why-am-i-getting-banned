precision highp float; precision highp int; precision highp sampler2D; precision highp sampler2DArray; precision highp samplerCube; precision highp sampler2DArrayShadow;
layout(std140) uniform F{ mat4 VP; mat4 IVP; mat4 PVP; mat4 SM[3]; mat4 CI; vec4 cam,sun,sunc,fog,wet,wind,lp,ld,lr,res,cl[4],misc,carr,amb,fl; };
uniform samplerCube tE,tI; uniform sampler2DArrayShadow tS; uniform sampler2D tN,tP,tP2;
#define PI 3.14159265
#define sat(x) clamp(x,0.,1.)
#define TIME cam.w
float h11(float p){ p=fract(p*.1031); p*=p+33.33; p*=p+p; return fract(p); }
float h12(vec2 p){ vec3 q=fract(vec3(p.xyx)*.1031); q+=dot(q,q.yzx+33.33); return fract((q.x+q.y)*q.z); }
vec2 h22(vec2 p){ vec3 q=fract(vec3(p.xyx)*vec3(.1031,.1030,.0973)); q+=dot(q,q.yzx+33.33); return fract((q.xx+q.yz)*q.zy); }
vec3 h32(vec2 p){ vec3 q=fract(vec3(p.xyx)*vec3(.1031,.1030,.0973)); q+=dot(q,q.yxz+33.33); return fract((q.xxy+q.yzz)*q.zyx); }
float n2(vec2 p){ return textureLod(tN,p/256.,0.).r; }
float n3(vec3 x){ vec3 i=floor(x),f=fract(x); f=f*f*(3.-2.*f); vec2 u=(i.xy+vec2(37.,17.)*i.z)+f.xy; vec2 r=textureLod(tN,(u+.5)/256.,0.).rg; return mix(r.x,r.y,f.z); }
vec2 panouv(vec3 d){ return vec2(atan(d.x,d.z)/(2.*PI)+.5, sqrt(sat((asin(clamp(d.y,-1.,1.))+.035)/(PI*.5+.035)))); }
vec3 pano(vec3 d,float l){ vec2 u=panouv(d); u.y=clamp(u.y,.004,.996); return mix(textureLod(tP,u,l).rgb,textureLod(tP2,u,l).rgb,misc.y); }
vec3 envl(vec3 d,float r){ return textureLod(tE,d,r*5.5).rgb; }
// air between eye and point: thins with height, glows toward the sun
vec4 fogf(vec3 p){ float l=length(p); vec3 d=p/max(l,1e-3); float k=fog.y; float x=d.y*k*l; float od=fog.x*exp(-clamp(cam.y-fog.z,-60.,900.)*k)*l*(abs(x)>1e-3?(1.-exp(-clamp(x,-9.,60.)))/x:1.); float a=1.-exp(-od);
  vec3 c=pano(normalize(vec3(d.x,.10,d.z)),4.5); float m=max(dot(d,sun.xyz),0.); c+=sunc.rgb*(.012*pow(m,6.)+.05*pow(m,60.))*fog.w; c=mix(c,vec3(.62,.40,.22)*(sunc.rgb*.05+c*.9),wet.w); return vec4(c,a); }
vec3 fogit(vec3 c,vec3 p){ vec4 f=fogf(p); return mix(c,f.rgb,f.a); }
float shadowAt(vec3 p,vec3 n,float spread){ float r=1.; for(int i=0;i<3;i++){ float tx=(i==0?.0095:i==1?.040:.16); vec3 q=(SM[i]*vec4(p+n*tx*1.7,1.)).xyz; vec3 e=abs(q-.5); if(max(e.x,max(e.y,e.z))<.488){ float s=0.; float o=spread/2048.; q.z-=.00035;
   for(int y=-1;y<=1;y++) for(int x=-1;x<=1;x++) s+=texture(tS,vec4(q.xy+vec2(x,y)*o,float(i),q.z)); s/=9.; if(i==2) s=mix(1.,s,smoothstep(.488,.42,max(e.x,e.y))); return s; } } return r; }
float cloudsh(vec3 p){ vec2 w=(p.xz+cam.xz)+(p.y+cam.y)*-sun.xz/max(sun.y,.2); float c=textureLod(tN,(w-wind.xz*TIME*1.5)/2600.,1.).b; return mix(1.,smoothstep(.36,.60,c)*.85+.15,sun.w); }
float shade(vec3 p,vec3 n){ if(sunc.r+sunc.g<1e-4) return 0.; float s=misc.w>.5?1.:shadowAt(p,n,1.25); return s*cloudsh(p); }
float ggx(float nh,float a){ float a2=a*a; float d=nh*nh*(a2-1.)+1.; return a2/(PI*d*d); }
float smithv(float nl,float nv,float a){ float k=a*.5; return .25/((nl*(1.-k)+k)*(nv*(1.-k)+k)+1e-4); }
vec3 envbrdf(vec3 f0,float r,float nv){ vec4 c=r*vec4(-1.,-.0275,-.572,.022)+vec4(1.,.0425,1.04,-.04); float a=min(c.x*c.x,exp2(-9.28*nv))*c.x+c.y; vec2 b=vec2(-1.04,1.04)*a+c.zw; return f0*b.x+b.y; }
struct Mat{ vec3 a; float r; float m; vec3 n; float ao; float tr; float coat; };
// two headlamps with a dipped cut-off, plus what brake lamps throw on the ground
vec3 lamps(vec3 p,vec3 n,vec3 v,Mat s){ vec3 o=vec3(0.); if(lp.w>0.) for(int i=0;i<2;i++){ vec3 q=lp.xyz+lr.xyz*lr.w*(i==0?-1.:1.); vec3 l=p-q; float d=length(l); l/=d; float x=dot(l,lr.xyz), z=dot(l,ld.xyz); if(z<.2) continue; vec3 up=cross(lr.xyz,ld.xyz); float y=dot(l,up)/z; x/=z; float b=exp(-x*x*3.2)*smoothstep(.075,-.02,y-.03*x)*exp(-max(-y,0.)*3.6)+.05*exp(-x*x*1.2-y*y*6.); b+=1.7*exp(-x*x*24.-(y+.035)*(y+.035)*420.); float at=lp.w*b/(1.+d*d*.012)*smoothstep(.2,1.4,d); float nl=max(dot(n,-l),0.); vec3 h=normalize(v-l); o+=vec3(1.,.93,.80)*at*(nl*s.a*(1.-s.m)+max(dot(n,h),0.)*ggx(max(dot(n,h),0.),max(s.r*s.r,.02))*.05*nl); }
  if(ld.w>0.){ vec3 q=lp.xyz-ld.xyz*carr.z*1.98; vec3 l=q-p; float d=dot(l,l); l/=sqrt(d); o+=vec3(1.,.05,.02)*ld.w*max(dot(n,l),0.)*max(dot(-l,-ld.xyz)*.5+.5,0.)*.42*smoothstep(.02,.9,d)/(1.+d*1.6)*s.a; } return o; }
#ifdef FRAG
float nvar(vec3 n){ vec3 a=dFdx(n),b=dFdy(n); return min(.6*(dot(a,a)+dot(b,b)),.12); }
#else
float nvar(vec3 n){ return 0.; }
#endif
vec3 lit(vec3 p,vec3 v,Mat s,float sh){ float nv=max(dot(s.n,v),1e-3); vec3 l=sun.xyz; float nl=dot(s.n,l); vec3 h=normalize(l+v); float nh=max(dot(s.n,h),0.),vh=max(dot(v,h),0.); vec3 f0=mix(vec3(.04),s.a,s.m); vec3 F=f0+(1.-f0)*pow(1.-vh,5.); float va=nvar(s.n); float a=sqrt(max(s.r*s.r*s.r*s.r,1e-5)+va); vec3 dif=s.a*(1.-s.m); float leafy=s.tr>0.?.22:1.; vec3 d=max(nl,0.)*(dif/PI*(1.-F)+F*leafy*min(ggx(nh,a)*smithv(max(nl,0.),nv,a),60.));
  if(s.tr>0.) { float mx=max(dif.r,max(dif.g,dif.b))+1e-4; d+=s.tr*dif*mix(vec3(1.),dif/mx,.8)/PI*(sat(-nl*.7+.3)*.75+.55*pow(max(dot(-v,l),0.),5.)); } vec3 c=d*sunc.rgb*PI*sh; vec3 ir=textureLod(tI,s.n,0.).rgb; if(s.tr>0.) ir=mix(ir,textureLod(tI,-s.n,0.).rgb,.35); c+=dif*ir*s.ao+dif*amb.rgb*s.ao; vec3 r=reflect(-v,s.n); float so=sat(pow(nv+s.ao,exp2(-16.*s.r-1.))-1.+s.ao); c+=envl(r,s.r)*envbrdf(f0,s.r,nv)*so*(s.tr>0.?.35:1.);
  if(s.coat>0.){ float fc=.04+.96*pow(1.-nv,5.); c=c*(1.-fc*s.coat)+s.coat*(envl(r,.02)*fc*so+max(nl,0.)*sunc.rgb*PI*sh*min(ggx(nh,sqrt(1.6e-5+va))*smithv(max(nl,0.),nv,sqrt(1.6e-5+va)),900.)*(.04+.96*pow(1.-vh,5.))); } if(fl.w>0.){ vec3 q=fl.xyz-p; float d=dot(q,q); q/=sqrt(d); float k=fl.w/(.12+d); c+=vec3(1.,.40,.10)*k*(dif*(max(dot(s.n,q),0.)*.85+.10)/PI+.05*min(ggx(max(dot(s.n,normalize(q+v)),0.),max(s.r*s.r,.03)),20.)*max(dot(s.n,q),0.)*(1.-s.tr)); } return c+lamps(p,s.n,v,s)*PI; }
#ifdef FRAG
vec3 bump(vec3 n,vec3 p,float h){ vec3 a=dFdx(p),b=dFdy(p); vec3 x=cross(b,n),y=cross(n,a); float d=dot(a,x); vec3 g=sign(d)*(dFdx(h)*x+dFdy(h)*y); return normalize(max(abs(d),1e-9)*n-g); }
#endif
// rings where drops land
vec2 ripple(vec2 p,float k){ vec2 o=vec2(0.); for(int j=0;j<3;j++){ vec2 q=p*(4.2+float(j)*1.9)+float(j)*7.3; vec2 c=floor(q); for(int y=0;y<=1;y++) for(int x=0;x<=1;x++){ vec2 g=c+vec2(x,y); vec2 r=h22(g+float(j)*31.); float t=fract(TIME*(1.1+r.x*.5)+r.y); vec2 e=q-g-(r-.5)*.5; float d=length(e); float f=d-t*.95; float a=step(h12(g+floor(TIME*(1.1+r.x*.5)+r.y)*3.7),k); o+=a*e/max(d,.02)*sin(f*26.)*exp(-f*f*90.)*(1.-t)*(1.-t); } } return o; }
float carao(vec3 p){ if(carr.w<.5) return 1.; vec3 q=(CI*vec4(p,1.)).xyz; vec2 d=abs(q.xz-vec2(0.,.0))-carr.xz; float e=length(max(d,0.))+min(max(d.x,d.y),0.); return 1.-.88*(1.-smoothstep(-.42,.38,e))*(1.-smoothstep(.25,1.5,abs(q.y))); }
float snowk(vec3 n,vec3 w){ return wet.z*smoothstep(.45,.80,n.y+.35*(texture(tN,w.xz/11.).b-.5)); }
