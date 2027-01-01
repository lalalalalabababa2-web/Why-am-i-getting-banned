// HDR frame -> bright pass -> wide bloom -> sun shafts -> film grade.
import * as T from 'three';
const vs='varying vec2 v;void main(){v=uv;gl_Position=vec4(position.xy,0.,1.);}';
const mat=(fs,u)=>new T.ShaderMaterial({vertexShader:vs,fragmentShader:'varying vec2 v;\n'+fs,uniforms:u,depthTest:false,depthWrite:false});
const U=v=>({value:v});
export class Post{
  constructor(r){this.r=r;this.cam=new T.OrthographicCamera(-1,1,1,-1,0,1);this.q=new T.Mesh(new T.PlaneGeometry(2,2));this.q.frustumCulled=false;this.s=new T.Scene();this.s.add(this.q);this.levels=5;
    this.bright=mat('uniform sampler2D t;uniform vec2 px;void main(){vec3 c=vec3(0.);float w=0.;for(int i=0;i<4;i++){vec2 o=vec2(i%2,i/2)*2.-1.;vec3 s=min(texture2D(t,v+o*px).rgb,vec3(30.));float k=1./(1.+max(s.r,max(s.g,s.b)));c+=s*k;w+=k;}c/=w;float l=max(c.r,max(c.g,c.b));gl_FragColor=vec4(c*smoothstep(.75,2.2,l),1.);}',{t:U(null),px:U(new T.Vector2)});
    this.down=mat('uniform sampler2D t;uniform vec2 px;void main(){vec3 c=texture2D(t,v).rgb*4.;c+=texture2D(t,v+px).rgb+texture2D(t,v-px).rgb+texture2D(t,v+vec2(px.x,-px.y)).rgb+texture2D(t,v+vec2(-px.x,px.y)).rgb;gl_FragColor=vec4(c/8.,1.);}',{t:U(null),px:U(new T.Vector2)});
    this.up=mat('uniform sampler2D t,b;uniform vec2 px;void main(){vec3 c=vec3(0.);for(int y=-1;y<2;y++)for(int x=-1;x<2;x++){float w=(x==0?2.:1.)*(y==0?2.:1.);c+=texture2D(t,v+vec2(x,y)*px).rgb*w;}gl_FragColor=vec4(c/16.+texture2D(b,v).rgb,1.);}',{t:U(null),b:U(null),px:U(new T.Vector2)});
    this.rays=mat('uniform sampler2D t;uniform vec2 sun;uniform float k;void main(){vec2 d=(sun-v)/26.;vec2 p=v;vec3 c=vec3(0.);float w=1.;for(int i=0;i<26;i++){p+=d*.92;c+=min(texture2D(t,clamp(p,0.,1.)).rgb,vec3(3.))*w;w*=.95;}gl_FragColor=vec4(c/26.*k,1.);}',{t:U(null),sun:U(new T.Vector2),k:U(1)});
    this.final=mat(`uniform sampler2D t,bl,ry;uniform float time,hurt,expo,sat,flash,bloom;uniform vec3 lift,gain,rayC;uniform vec2 px;
    float h(vec2 p){p=fract(p*vec2(123.34,456.21));p+=dot(p,p+45.32);return fract(p.x*p.y);}
    vec3 film(vec3 x){return clamp((x*(2.51*x+.03))/(x*(2.43*x+.59)+.14),0.,1.);}
    void main(){vec2 d=v-.5;float r2=dot(d,d);vec2 ca=d*r2*(.006+hurt*.02);
      vec3 c=vec3(texture2D(t,v+ca).r,texture2D(t,v).g,texture2D(t,v-ca).b);
      vec3 n=texture2D(t,v+vec2(px.x,0.)).rgb+texture2D(t,v-vec2(px.x,0.)).rgb+texture2D(t,v+vec2(0.,px.y)).rgb+texture2D(t,v-vec2(0.,px.y)).rgb;
      c=max(c+clamp(c-n*.25,-.12,.12)*.55,0.);
      c+=texture2D(bl,v).rgb*bloom+texture2D(ry,v).rgb*rayC;c*=expo;c=film(c);
      float l=dot(c,vec3(.3,.59,.11));c=mix(vec3(l),c,sat*(1.-hurt*.75));c=c*gain+lift*(1.-l)*(1.-l);
      c=mix(c,c*c*(3.-2.*c),.55);
      c*=1.-smoothstep(.12,.62,r2)*.75;
      c=mix(c,vec3(.32,.03,.015)*(.4+l),hurt*smoothstep(.06,.42,r2)*.85);c+=flash;
      c=pow(max(c,0.),vec3(1./2.2));c+=(h(v*917.+fract(time)*7.)-.5)*.045*(1.-l*.6);
      gl_FragColor=vec4(c,1.);}`,{t:U(null),bl:U(null),ry:U(null),time:U(0),hurt:U(0),expo:U(1),sat:U(.8),flash:U(0),bloom:U(.1),lift:U(new T.Color(0,0,0)),gain:U(new T.Color(1,1,1)),rayC:U(new T.Color(1,1,1)),px:U(new T.Vector2)});
  }
  size(w,h,samples){this.dispose();const o={type:T.HalfFloatType,depthBuffer:false};this.w=w;this.h=h;
    this.hdr=new T.WebGLRenderTarget(w,h,{type:T.HalfFloatType,samples});this.d=[];this.u=[];
    for(let i=0;i<this.levels;i++){const a=Math.max(2,w>>i+1),b=Math.max(2,h>>i+1);this.d.push(new T.WebGLRenderTarget(a,b,o));this.u.push(new T.WebGLRenderTarget(a,b,o))}
    this.ray=new T.WebGLRenderTarget(w>>2,h>>2,o);this.final.uniforms.px.value.set(1/w,1/h)}
  dispose(){if(this.hdr)[this.hdr,this.ray,...this.d,...this.u].forEach(t=>t.dispose())}
  pass(m,to){this.q.material=m;this.r.setRenderTarget(to);this.r.render(this.s,this.cam)}
  render(sunUv,sunK){const{bright:B,down:D,up:P,rays:R,final:F}=this,n=this.levels;
    B.uniforms.t.value=this.hdr.texture;B.uniforms.px.value.set(.5/this.w,.5/this.h);this.pass(B,this.d[0]);
    for(let i=1;i<n;i++){D.uniforms.t.value=this.d[i-1].texture;D.uniforms.px.value.set(1/this.d[i-1].width,1/this.d[i-1].height);this.pass(D,this.d[i])}
    let t=this.d[n-1];for(let i=n-2;i>=0;i--){P.uniforms.t.value=t.texture;P.uniforms.b.value=this.d[i].texture;P.uniforms.px.value.set(1/t.width,1/t.height);this.pass(P,this.u[i]);t=this.u[i]}
    R.uniforms.t.value=this.d[1].texture;R.uniforms.sun.value.copy(sunUv);R.uniforms.k.value=sunK;this.pass(R,this.ray);
    F.uniforms.t.value=this.hdr.texture;F.uniforms.bl.value=t.texture;F.uniforms.ry.value=this.ray.texture;this.pass(F,null)}
}
