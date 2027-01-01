// Two original arenas, laid out from boxes. y is up; a box is (centre x, base y, centre z, width, height, depth, material, tint).
const W=[1,1,1];
function kit(){
  const B=[],D=[],lamps=[],glow=[];
  const k={B,D,lamps,glow,
    box(x,y,z,w,h,d,mat='concrete',c=W,o={}){B.push({x,y:y+h/2,z,w,h,d,mat,c,solid:o.solid!==false,b:o.b??.04,nav:o.nav!==false,hide:o.hide});return k},
    deco(x,y,z,w,h,d,mat,c=W){return k.box(x,y,z,w,h,d,mat,c,{solid:false})},
    cyl(x,y,z,r,h,mat,c=W,o={}){D.push({x,y:y+h/2,z,r,r1:o.r1??r,h,mat,c,ax:o.ax,n:o.n||20});if(o.solid!==false&&!o.ax)B.push({x,y:y+h/2,z,w:r*1.75,h,d:r*1.75,mat,c,solid:true,hide:true,nav:false});return k},
    // wall along x or z with openings [centre, width, height, sill]
    wall(ax,a,b,at,h,th,mat,c,open=[],y=0){const put=(s,e,y0,y1)=>{if(e-s<.05||y1-y0<.05)return;ax=='x'?k.box((s+e)/2,y+y0,at,e-s,y1-y0,th,mat,c,{nav:false}):k.box(at,y+y0,(s+e)/2,th,y1-y0,e-s,mat,c,{nav:false})};
      let p=a;for(const[o,w,oh,sill=0]of[...open].sort((m,n)=>m[0]-n[0])){put(p,o-w/2,0,h);put(o-w/2,o+w/2,sill+oh,h);if(sill)put(o-w/2,o+w/2,0,sill);p=o+w/2;
        const fr=(u,y0,ww,hh)=>ax=='x'?k.deco(u,y+y0,at,ww,hh,th+.16,'plate',[.6,.55,.5]):k.deco(at,y+y0,u,th+.16,hh,ww,'plate',[.6,.55,.5]);
        fr(o-w/2,sill,.16,oh);fr(o+w/2,sill,.16,oh);fr(o,sill+oh-.08,w+.3,.2)}
      put(p,b,0,h);
      const L=b-a,cap=(hh,y0,ex)=>ax=='x'?k.deco((a+b)/2,y+y0,at,L+ex,hh,th+ex,'concrete',[.72,.7,.68]):k.deco(at,y+y0,(a+b)/2,th+ex,hh,L+ex,'concrete',[.72,.7,.68]);cap(.28,h-.06,.24);return k},
    stairs(x,z,dx,dz,y0,n,wid,mat='concrete',c=W,run=.42,rise=.25){for(let i=0;i<n;i++)k.box(x+dx*run*(i+.5),y0,z+dz*run*(i+.5),dx?run+.01:wid,rise*(i+1),dz?run+.01:wid,mat,c,{b:.02});return k},
    crate(x,y,z,s=1.1,c=W){k.box(x,y,z,s,s,s,'wood',c);for(const q of[-1,1])k.deco(x+q*(s/2-.06),y+.005,z,.1,s+.02,s+.05,'plate',[.45,.42,.4]);return k},
    can(x,y,z,c,rot,len=6){const w=rot?2.5:len,d=rot?len:2.5;k.box(x,y,z,w,2.6,d,'sheet',c,{b:.05});
      for(const a of[-1,1])for(const b of[-1,1])k.deco(x+a*(w/2-.08),y,z+b*(d/2-.08),.24,2.66,.24,'plate',c.map(t=>t*.75));
      for(const a of[-1,1])for(const yy of[0,2.44])rot?k.deco(x+a*(w/2-.03),y+yy,z,.16,.2,d,'plate',c.map(t=>t*.75)):k.deco(x,y+yy,z+a*(d/2-.03),w,.2,.16,'plate',c.map(t=>t*.75));return k},
    sacks(x,z,len,rot,y=0){for(let r=0;r<3;r++)for(let i=0;i<Math.round(len/.62)-(r&1);i++){const o=(i+.5+(r&1)*.5)*.62-len/2;k.deco(x+(rot?0:o),y+r*.3,z+(rot?o:0),rot?.5:.6,.31,rot?.6:.5,'concrete',[.95,.84,.66])}
      B.push({x,y:y+.46,z,w:rot?.5:len,h:.92,d:rot?len:.5,mat:'concrete',c:W,solid:true,hide:true,nav:false});return k},
    lamp(x,y,z,c,p=6,r=12,o={}){lamps.push({x,y:y-.2,z,c,p,r});glow.push({x,y,z,w:o.w||.5,h:.1,d:o.d||.22,c,k:o.k||9});k.deco(x,y+.05,z,(o.w||.5)+.14,.12,(o.d||.22)+.14,'plate',[.4,.4,.4]);return k},
    pipe(ax,x,y,z,len,r=.16,c=[.7,.62,.55]){D.push({x,y,z,r,r1:r,h:len,mat:'plate',c,ax,n:12});for(let i=-len/2+1;i<len/2;i+=2.6)D.push({x:x+(ax=='x'?i:0),y,z:z+(ax=='z'?i:0),r:r*1.35,r1:r*1.35,h:.14,mat:'plate',c:c.map(t=>t*.7),ax,n:12});return k}};
  return k}

function saltworks(){const k=kit(),st=[.92,.86,.78],ir=[.8,.66,.52],gr=[.62,.66,.62],wh=[1.1,1.06,1];
  // ground, canal
  k.box(0,-3,-6,66,3,36,'salt',W,{b:0});k.box(0,-3,21.5,66,3,7,'salt',W,{b:0});k.box(0,-3.2,15,66,1,6,'salt',[.55,.55,.5],{b:0});
  for(const z of[12.1,17.9])k.deco(0,-.12,z,64,.2,.5,'concrete',[.8,.78,.74]);
  for(const x of[-16,0,16]){k.box(x,-.3,15,4,.34,6.3,'plate',ir);for(const s of[-1,1]){k.deco(x+s*1.95,.04,15,.08,.95,6.3,'plate',[.5,.4,.32]);k.box(x+s*1.95,.04,15,.1,1,6.3,'plate',W,{hide:true,nav:false})}}
  k.stairs(-11.6,12.8,1,0,-2.2,8,1.5,'concrete',st,.45,.275);k.stairs(11.6,17.2,-1,0,-2.2,8,1.5,'concrete',st,.45,.275);
  k.stairs(-29,17.2,1,0,-2.2,8,1.5,'concrete',st,.45,.275);k.stairs(29,12.8,-1,0,-2.2,8,1.5,'concrete',st,.45,.275);
  // outer walls with buttresses
  k.wall('x',-33,33,-24.5,6.5,1,'block',st);k.wall('x',-33,33,24.8,5.5,1,'block',st);k.wall('z',-25,25,-32.5,6.5,1,'block',st,[],0);k.wall('z',-25,25,32.5,6.5,1,'block',st);
  k.box(-32.5,-3,15,1,3,6,'block',st);k.box(32.5,-3,15,1,3,6,'block',st);
  for(let x=-28;x<=28;x+=8){k.box(x,0,-23.7,1.1,5.6,.9,'block',[.8,.74,.66],{nav:false});k.box(x+4,0,24.1,1.1,4.6,.7,'block',[.8,.74,.66],{nav:false})}
  for(let z=-20;z<=8;z+=7)for(const s of[-1,1])k.box(s*31.8,0,z,.8,5.6,1.1,'block',[.8,.74,.66],{nav:false});
  // evaporation hall
  const H=[.95,.9,.82];
  k.wall('x',-10.3,10.3,-8,6.6,.6,'block',H,[[-5,3,2.7],[0,1.8,1.5,4.2],[4.5,1.8,1.5,4.2],[-8,1.4,1.5,4.2]]);
  k.wall('x',-10.3,10.3,8,6.6,.6,'block',H,[[5,3.4,2.9],[-1,2.2,1.6,1.3],[-6,2.2,1.6,1.3]]);
  k.wall('z',-8,8,-10,6.6,.6,'block',H,[[2.5,3.6,2.9],[-5.5,1.8,1.5,4.2]]);k.wall('z',-8,8,10,6.6,.6,'block',H,[[5,3,2.9],[-5.5,1.8,1.5,4.2]]);
  k.box(0,3,-5.7,19.4,.25,4,'plate',gr);for(const x of[-9.2,-4.6,0,4.6])k.box(x,0,-3.9,.34,3,.34,'plate',ir,{nav:false});
  k.deco(-1.3,3.25,-3.75,16.8,1,.07,'plate',[.5,.42,.35]);k.box(-1.3,3.25,-3.75,16.8,1,.1,'plate',W,{hide:true,nav:false});
  k.stairs(8.55,1.76,0,-1,0,13,2.1,'plate',gr,.42,.25);
  for(const x of[-10,-5,0,5,10])k.deco(x,6.5,0,.35,.55,16,'plate',ir);
  for(const[a,b]of[[-8.9,2.6],[-4.7,1.9],[-.6,2.2],[3.9,2.1],[8.6,3.2]])k.box(a,7,0,b,.14,16.6,'sheet',[.7,.62,.55],{nav:false});
  k.cyl(-2,0,2.2,2,2.4,'plate',ir);k.cyl(-2,2.4,2.2,1.5,.5,'plate',gr,{r1:.5,solid:false});k.cyl(-2,2.8,2.2,.35,4.2,'plate',gr,{solid:false});
  for(const y of[.5,1.9])k.cyl(-2,y,2.2,2.08,.14,'plate',[.45,.38,.32],{solid:false});
  k.pipe('x',3.4,2.9,2.2,9,.14);k.crate(4,0,-1);k.crate(5.2,0,-.8,.9);k.crate(-7.5,0,6,1.2);k.crate(-7.4,1.2,6.1,.8);k.crate(-6,3.25,-6.6,.9);k.crate(3,3.25,-6.8,1);k.sacks(2.5,5.2,2.4,1);
  k.lamp(-5,2.9,-5.8,[1,.62,.28],7,9);k.lamp(3,2.9,-5.8,[1,.62,.28],7,9);k.lamp(-7,6.3,3,[1,.7,.4],8,10);k.lamp(6,6.3,2,[1,.7,.4],8,10);
  // pump house and weigh office
  for(const s of[-1,1]){const x=s*20.5,c=s<0?[.72,.78,.74]:[.96,.8,.64];
    k.wall('x',x-4.2,x+4.2,-20,3.6,.4,'block',c,[[x+s*1.5,1.4,1.1,1.3]]);k.wall('x',x-4.2,x+4.2,-12,3.6,.4,'block',c,[[x-s*2,2,2.5]]);
    k.wall('z',-20,-12,x-s*4,3.6,.4,'block',c,[[-17.5,2,2.5]]);k.wall('z',-20,-12,x+s*4,3.6,.4,'block',c,[[-14,2,2.5],[-17.8,1.5,1.1,1.3]]);
    k.box(x,3.6,-16,9,.25,9,'sheet',[.6,.55,.5],{nav:false});k.crate(x+s*1,0,-18.9,1.1);k.box(x-s*.5,0,-15.6,2.2,1.05,.9,'plate',gr);
    k.cyl(x+s*2.8,0,-18.6,.5,2.2,'plate',ir);k.pipe('z',x+s*3.4,3.1,-16,7.4,.12);k.lamp(x,3.35,-16,s<0?[.5,.9,1]:[1,.62,.28],7,9)}
  // north yard
  k.can(-9,0,-15.5,[.55,.72,.72]);k.can(-3.4,0,-19.5,[.9,.5,.3],1);k.can(4.5,0,-13.4,[.88,.78,.5]);k.can(5.2,2.6,-13.6,[.5,.62,.66]);k.can(10,0,-19,[.6,.34,.27],1);
  k.crate(-12.8,0,-15,1.2);k.crate(.8,0,-17,1.1);k.crate(1,0,-18.3,1.3);k.sacks(-1,-11.5,3);k.sacks(12,-10.5,3.1,1);k.sacks(-13,-10,3.1,1);
  for(const[x,z,r]of[[-28,-21,2.6],[28,-21,2.6]]){k.cyl(x,0,z,r,5,'plate',[.85,.76,.66]);k.cyl(x,5,z,r,.9,'plate',gr,{r1:.5,solid:false});for(const y of[1.2,2.6,4])k.cyl(x,y,z,r+.05,.12,'plate',ir,{solid:false})}
  // west and east yards
  for(const s of[-1,1]){k.can(s*15.5,0,-2.5,s<0?[.5,.66,.68]:[.86,.48,.3],1);k.crate(s*15.4,0,2.2,1.2);k.crate(s*16.7,0,2.4,.9);k.sacks(s*22,-4,3.1,1);k.sacks(s*20,7.6,3.7);k.can(s*25.5,0,4.5,[.8,.76,.66],0);
    k.box(s*27,0,-6.5,1,2.2,4,'concrete',st);k.crate(s*23.4,0,9.8,1.1);k.cyl(s*13.2,0,10,.42,1.15,'plate',s<0?[.4,.66,.66]:[1,.5,.28]);k.cyl(s*12.3,0,10.5,.42,1.15,'plate',ir);
    k.lamp(s*31.2,3.6,-9,[1,.62,.28],9,12);;
    k.can(s*9,0,21.5,s<0?[.9,.82,.66]:[.5,.66,.68]);k.crate(s*20,0,21,1.2);k.crate(s*20.2,1.2,21,.9);k.sacks(s*25,20,3.1,1);k.crate(s*3.6,0,22.6,1.2)}
  k.sacks(0,20,3.1);k.crate(-5,-2.2,16.4,1.1);k.crate(6,-2.2,13.6,1.1);k.crate(20,-2.2,15.4,1.2);k.crate(-21,-2.2,14.4,1.2);
  // overhead gantry pipes
  for(const x of[-24,-8,8,24]){k.box(x,0,11.2,.36,4.6,.36,'plate',ir,{nav:false});k.box(x,0,18.8,.36,4.6,.36,'plate',ir,{nav:false});k.deco(x,4.4,15,.3,.3,8,'plate',ir)}
  k.pipe('x',0,4.9,14,62,.3,[.85,.72,.58]);k.pipe('x',0,4.85,15.3,62,.2,[.55,.66,.64]);
  return{name:'Saltworks',sub:'Evaporation plant, low white sun',bounds:[-32,-24,32,24.3],...k,water:{x:0,z:15,w:64,d:6,y:-1.95,c:0x3a4a42},
    spawns:[[[-29,-16],[-29,-10],[-29,0],[-28,8],[-25,-10],[-27,22]],[[29,-16],[29,-10],[29,0],[28,8],[25,-10],[27,22]]],
    hot:[[0,0],[0,-14],[0,21],[-20,-16],[20,-16],[-16,5],[16,5],[6,5],[-5,-6,3.3],[0,15,-2.2]],
    sky:{top:[.19,.27,.33],hor:[1.25,1.06,.82],sun:[1.5,1.15,.78],cloud:.75,glow:1},sun:{dir:[-.62,.52,.5],c:0xffe2b4,i:5.2},env:1.5,fog:{c:[.72,.64,.53],d:.0125},
    grade:{expo:.74,sat:.74,lift:[.012,.02,.024],gain:[1.05,1,.9],bloom:.12,ray:.8},decor:'salt',amb:'wind'}}

function ferry(){const k=kit(),R=[.78,.26,.2],Bl=[.3,.48,.56],Y=[.86,.66,.28],G=[.42,.5,.42],P=[.66,.66,.64],ir=[.6,.52,.46],na=[1,.55,.2],cy=[.35,.85,1];
  k.box(0,-2,3.5,60,2,37,'asphalt',W,{b:0});
  k.wall('x',-29.5,29.5,22.5,6,1,'concrete',P);k.wall('z',-16,23,-29.5,6,1,'concrete',P);k.wall('z',-16,23,29.5,6,1,'concrete',P);
  // the ferry
  const wh=[.86,.84,.78],dk=[.5,.56,.54];
  k.box(0,-1,-17.5,46,2.5,9,'plate',dk);k.box(0,1.5,-22.2,46,1.1,.4,'plate',wh,{nav:false});for(const s of[-1,1])k.box(s*23.2,-1,-17.5,.5,3.6,9,'plate',wh,{nav:false});
  for(const[a,b]of[[-23,-14.6],[-11.4,-1.6],[1.6,11.4],[14.6,23]])k.box((a+b)/2,1.5,-13.1,b-a,1.05,.25,'plate',wh,{nav:false});
  for(const x of[-13,0,13])k.stairs(x,-10.46,0,-1,0,6,3,'plate',ir,.42,.25);
  k.box(-26.5,-1,-17,5.5,3.2,11,'plate',dk,{nav:false});k.box(26.5,-1,-17,5.5,3.2,11,'plate',dk,{nav:false});k.box(0,0,-27,60,7,8,'plate',[.2,.24,.26],{nav:false,hide:true});
  for(const s of[-1,1]){const x=s*6.5;k.wall('x',x-3.5,x+3.5,-20.5,3,.3,'plate',wh,[[x,1.6,.9,1.3]],1.5);k.wall('x',x-3.5,x+3.5,-15.6,3,.3,'plate',wh,[[x-s*1.5,1.8,2.3],[x+s*1.6,1.3,.9,1.3]],1.5);k.wall('z',-20.5,-15.6,x+s*3.5,3,.3,'plate',wh,[[-18,1.9,2.3]],1.5);k.wall('z',-20.5,-15.6,x-s*3.5,3,.3,'plate',wh,[[-18,1.5,.9,1.3]],1.5);k.box(x,4.5,-18,7.6,.2,5.6,'plate',wh,{nav:false});k.lamp(x,4.3,-18,na,8,9);
    k.cyl(x,4.7,-18.4,.9,3.2,'plate',R);k.cyl(x,6.9,-18.4,.94,.5,'plate',wh,{solid:false})}
  for(const[x,z]of[[-17,-18.5],[17,-18.5],[-20,-15],[20,-15],[0,-20]])k.crate(x,1.5,z,1.2);k.sacks(0,-16.4,2.5,0,1.5);
  // container yard
  k.can(-20,0,-6,R);k.can(-20,2.6,-6.1,Bl);k.can(-13,0,-3.4,Y,1);k.can(-5.5,0,-6.4,Bl);k.can(3,0,-3.6,G,1);k.can(3,2.6,-3.5,R,1);k.can(9.5,0,-7,Y);k.can(17.5,0,-3.5,R,1);k.can(17.6,2.6,-3.6,P,1);k.can(24,0,-6.5,Bl,1);
  k.can(-24,0,2.5,G,1);k.can(-7.5,0,2.2,R);k.can(-7.5,2.6,2.2,Y);k.can(10.5,0,1.8,Bl);k.can(24,0,4,Y,1);
  k.crate(-16.3,0,-8.6,1.2);k.crate(-10.4,0,-6,1.1);k.crate(-1,0,-1.2,1.2);k.crate(-.9,0,-.05,.9);k.crate(5.6,0,2,1.1);k.crate(14,0,-7.4,1.2);k.crate(20.8,0,-.4,1.1);k.crate(-20,0,.2,1.1);
  // warehouse
  const wc=[.6,.62,.6];
  k.wall('z',7,22,-14,6,.5,'sheet',wc,[[12,3.4,3]]);k.wall('z',7,22,14,6,.5,'sheet',wc,[[12,3.4,3]]);k.wall('x',-14,14,7,6,.5,'sheet',wc,[[-8,4,3.2],[0,2.4,1.4,1.3],[8,4,3.2]]);
  for(const[x,w]of[[-11,6.5],[-3.6,6.6],[3.9,6.4],[11,6.4]])k.box(x,6,14.6,w,.16,15.8,'sheet',[.5,.5,.5],{nav:false});for(const x of[-14,-7,0,7,14])k.deco(x,5.5,14.6,.3,.5,15.6,'plate',ir);
  k.box(0,2.75,19.6,27.4,.25,4.8,'plate',dk);for(const x of[-9,-3,3,9])k.box(x,0,17.5,.3,2.75,.3,'plate',ir,{nav:false});
  k.stairs(-12.4,12.2,0,1,0,12,2,'plate',ir,.42,.25);k.stairs(12.4,12.2,0,1,0,12,2,'plate',ir,.42,.25);
  k.deco(0,3,17.25,22.4,1,.07,'plate',Y);k.box(0,3,17.25,22.4,1,.1,'plate',W,{hide:true,nav:false});
  k.can(0,0,11.8,Y);k.crate(-6,0,14.6,1.3);k.crate(-5,0,15.7,1);k.crate(6.4,0,14,1.3);k.crate(6.4,1.3,14,.9);k.crate(-3,3,20.6,1);k.crate(5,3,20.4,1.1);k.sacks(0,16,3.1);
  for(const x of[-9,0,9]){k.lamp(x,5.4,12.5,na,11,12,{w:1.1});k.lamp(x,2.6,20,cy,5,7)}
  // side lanes
  for(const s of[-1,1]){k.can(s*20.5,0,12,s<0?Bl:R,1);k.crate(s*17.2,0,9,1.2);k.crate(s*17.4,0,18.2,1.2);k.sacks(s*25,10.5,3.1);k.cyl(s*26.8,0,16.5,.42,1.15,'plate',R);k.cyl(s*27,0,15.5,.42,1.15,'plate',Y)
    k.box(s*15.5,0,4.6,.3,7,.3,'plate',ir,{nav:false});k.deco(s*14.9,6.8,4.6,1.6,.16,.2,'plate',ir);k.lamp(s*14.4,6.7,4.6,na,20,16,{w:.9,k:14});
    k.box(s*9.5,0,-10.2,.24,6,.24,'plate',ir,{nav:false});k.lamp(s*9.5,6,-9.9,cy,15,14,{w:.8,k:10});k.lamp(s*28.8,3.8,8,na,14,13);k.lamp(s*28.8,3.8,-8,R.map(c=>c*1.4),9,10);k.lamp(s*19,3.9,-22,cy,9,10)}
  return{name:'Night Ferry',sub:'Container dock, hard rain',bounds:[-29,-22,29,22],...k,
    spawns:[[[-27,-10],[-27,-2],[-27,7],[-27,13],[-26,19],[-20,19.5]],[[27,-10],[27,-1],[27,8],[27,13],[26,19],[20,19.5]]],
    hot:[[0,-18.5,1.5],[-17,-16.5,1.5],[17,-16.5,1.5],[0,2],[0,9],[-9,11],[9,11],[0,18.4,3],[-16,2],[16,2],[-17,14],[17,14]],
    sky:{top:[.008,.014,.022],hor:[.05,.075,.09],sun:[.1,.14,.17],cloud:.9,glow:.25},sun:{dir:[.45,.75,.35],c:0x8fb4cf,i:2.6},env:5.5,fog:{c:[.05,.07,.08],d:.016},
    grade:{expo:1.75,sat:.9,lift:[.0,.012,.02],gain:[1.02,1,.95],bloom:.13,ray:0},decor:'dock',amb:'rain',rain:true}}
export const MAPS={saltworks,ferry};
