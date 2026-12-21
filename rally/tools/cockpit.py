# Models the cockpit, bakes overcast light into one atlas per part, exports compact binary meshes.
# Blender frame: x right, y forward, z up, origin = camera mount.  arg: preview | bake <part>
import bpy,sys,math,json,os,random
import numpy as np
from mathutils import Vector as Vc, Matrix, Quaternion, noise
from skimage import measure
S=os.path.dirname(os.path.abspath(__file__))+'/'
bpy.ops.wm.read_factory_settings(use_empty=True); D=bpy.data; sc=bpy.context.scene
PART={}
def link(o,part): sc.collection.objects.link(o); PART.setdefault(part,[]).append(o); return o
MAT={}
def mat(n,col,rough=.7,metal=0,nscale=0,namt=0,bump=0,bscale=200,emit=0,weave=0):
    if n in MAT: return MAT[n]
    m=D.materials.new(n); m.use_nodes=True; t=m.node_tree; b=t.nodes['Principled BSDF']
    b.inputs['Base Color'].default_value=(*col,1); b.inputs['Roughness'].default_value=rough
    m['spec']=[1-rough,metal]
    tc=t.nodes.new('ShaderNodeTexCoord')
    if namt:
        z=t.nodes.new('ShaderNodeTexNoise'); z.inputs['Scale'].default_value=nscale; z.inputs['Detail'].default_value=6; t.links.new(tc.outputs['Object'],z.inputs['Vector'])
        r=t.nodes.new('ShaderNodeValToRGB'); r.color_ramp.elements[0].position=.3; r.color_ramp.elements[1].position=.72
        r.color_ramp.elements[0].color=(*[c*(1-namt) for c in col],1); r.color_ramp.elements[1].color=(*[min(1,c*(1+namt)+namt*.012) for c in col],1)
        t.links.new(z.outputs['Fac'] if 'Fac' in z.outputs else z.outputs[0],r.inputs[0]); t.links.new(r.outputs[0],b.inputs['Base Color'])
    if bump:
        z=t.nodes.new('ShaderNodeTexNoise'); z.inputs['Scale'].default_value=bscale; z.inputs['Detail'].default_value=4; t.links.new(tc.outputs['Object'],z.inputs['Vector'])
        bp=t.nodes.new('ShaderNodeBump'); bp.inputs['Strength'].default_value=bump; bp.inputs['Distance'].default_value=.002; t.links.new(z.outputs[0],bp.inputs['Height']); t.links.new(bp.outputs[0],b.inputs['Normal'])
    if emit: b.inputs['Emission Color'].default_value=(*col,1); b.inputs['Emission Strength'].default_value=emit
    MAT[n]=m; return m
dashM=mat('dash',(.030,.031,.033),.72,0,9,.35,.55,420)
trim=mat('trim',(.022,.022,.023),.8,0,14,.3,.4,300)
cage=mat('cage',(.045,.047,.05),.45,0,30,.25)
plate=mat('plate',(.055,.056,.058),.5,.3,60,.35,.2,500)
black=mat('black',(.012,.012,.013),.45)
steel=mat('steel',(.32,.32,.33),.3,1,80,.25)
brass=mat('brass',(.42,.25,.07),.35,1,40,.3)
red=mat('red',(.5,.02,.02),.35); green=mat('green',(.15,.9,.1),.4,emit=2.2); yellow=mat('yellow',(.72,.42,.01),.7,0,60,.3)
white=mat('white',(.42,.42,.42),.7); suede=mat('suede',(.030,.028,.027),.95,0,45,.5,.8,700)
glove=mat('glove',(.095,.095,.092),.92,0,60,.55,1.0,1500); gpan=mat('gpan',(.045,.046,.048),.9,0,80,.5,1.0,1500); gseam=mat('gseam',(.012,.012,.012),.9); gdark=mat('gdark',(.10,.10,.10),.9,0,60,.4,.9,900)
suit=mat('suit',(.035,.037,.042),.95,0,35,.4,.8,900); blue=mat('blue',(.01,.13,.22),.3); skin=mat('floor',(.02,.02,.02),.9)
door=mat('door',(.04,.042,.045),.6,0,6,.3,.3,200)
def mesh(n,v,f,m,part,smooth=True):
    me=D.meshes.new(n); me.from_pydata([tuple(x) for x in v],[],[tuple(x) for x in f]); me.materials.append(m)
    if smooth: me.shade_smooth()
    return link(D.objects.new(n,me),part)
def ap(o):  # apply modifiers
    dg=bpy.context.evaluated_depsgraph_get(); dg.update(); me=D.meshes.new_from_object(o.evaluated_get(dg)); o.modifiers.clear(); o.data=me; return o
def box(c,s,m,part,rot=(0,0,0),bev=.004,seg=2,M=None):
    x,y,z=[k/2 for k in s]; v=[(a*x,b*y,g*z) for a in(-1,1) for b in(-1,1) for g in(-1,1)]
    f=[(0,1,3,2),(4,6,7,5),(0,4,5,1),(2,3,7,6),(0,2,6,4),(1,5,7,3)]
    o=mesh('b',v,f,m,part); from_=Matrix.Translation(c)@__import__('mathutils').Euler(rot).to_matrix().to_4x4()
    o.matrix_world=(M@from_) if M else from_
    if bev: b=o.modifiers.new('b','BEVEL'); b.width=min(bev,min(s)*.45); b.segments=seg; ap(o)
    return o
def tube(pts,r,m,part,n=14,M=None,cyc=False,cap=True):
    P=[Vc(p) for p in pts]; v=[];f=[]; k=len(P); R=r if hasattr(r,'__len__') else [r]*k; up=None
    for i,p in enumerate(P):
        a=P[(i-1)%k] if cyc or i else p; b=P[(i+1)%k] if cyc or i<k-1 else p; t=(b-a).normalized()
        if up is None: up=t.orthogonal().normalized()
        up=(up-t*up.dot(t)).normalized(); s=t.cross(up)
        for j in range(n): q=2*math.pi*j/n; v.append(p+(up*math.cos(q)+s*math.sin(q))*R[i])
    for i in range(k if cyc else k-1):
        for j in range(n): i2=(i+1)%k; f.append((i*n+j,i*n+(j+1)%n,i2*n+(j+1)%n,i2*n+j))
    if not cyc and cap: f.append(tuple(range(n))[::-1]); f.append(tuple((k-1)*n+j for j in range(n)))
    o=mesh('t',v,f,m,part)
    if M: o.matrix_world=M
    o.data.set_sharp_from_angle(angle=.7); return o
def cyl(c,ax,r,h,m,part,n=20,M=None,r2=None,bev=0):
    a=Vc(ax).normalized(); c=Vc(c)
    if bev: return tube([c,c+a*0.0001,c+a*(h-bev),c+a*h],[r,r,r,r-bev],m,part,n,M)
    return tube([c,c+a*h],[r,r if r2 is None else r2],m,part,n,M)
def text(s,M,size,m,part):
    c=D.curves.new('x','FONT'); c.body=s; c.size=size; c.align_x='CENTER'; c.extrude=.0002; o=D.objects.new('x',c); sc.collection.objects.link(o)
    dg=bpy.context.evaluated_depsgraph_get(); me=D.meshes.new_from_object(o.evaluated_get(dg)); D.objects.remove(o); me.materials.clear(); me.materials.append(m)
    o=link(D.objects.new('x',me),part); o.matrix_world=M; return o
ST='static'
# --- dash: cross-section swept across x, crowned towards the middle
prof=[(1.33,-.215),(1.24,-.206),(1.10,-.200),(.96,-.203),(.865,-.213),(.825,-.232),(.808,-.262),(.812,-.30),(.835,-.345),(.85,-.40),(.86,-.50),(.88,-.68)]
def smooth(p,k=5):
    p=[Vc((*q,)) for q in p]; out=[]
    for i in range(len(p)-1):
        a,b,c,d=p[max(0,i-1)],p[i],p[i+1],p[min(len(p)-1,i+2)]
        for j in range(k): t=j/k; out.append(.5*((2*b)+(c-a)*t+(2*a-5*b+4*c-d)*t*t+(3*b-a-3*c+d)*t**3))
    return out+[p[-1]]
pr=smooth(prof); nx=48; v=[];f=[]
for i in range(nx+1):
    x=-.78+1.56*i/nx
    for q in pr:
        e=max(0,abs(x)-.55)*.25; bul=.016*math.exp(-((x+.36)/.17)**2)*(1 if q[0]<1.2 else .4)
        w=.0016*math.sin(x*17+q[0]*9)
        v.append((x,q[0]+(x*x*-.16)*(q[0]>1.0)*((q[0]-1.0)/.33)+w,q[1]-e*.1+bul+w))
n=len(pr)
for i in range(nx):
    for j in range(n-1): f.append((i*n+j,i*n+j+1,(i+1)*n+j+1,(i+1)*n+j))
mesh('dash',v,f,dashM,ST)
seam=[(x,.905+.0*x,-.2035+.016*math.exp(-((x+.36)/.17)**2)) for x in np.linspace(-.7,.7,40)]; tube(seam,.0018,black,ST,6)
for cx in(-.42,-.02,.4):   # demister slots
    for dy in(0,.022): box((cx,1.17+dy-cx*cx*.08,-.2015),(.30,.007,.006),black,ST,bev=.002)
    for k in range(13): box((cx-.14+k*.0233,1.181-cx*cx*.08,-.2008),(.0022,.03,.004),trim,ST,bev=0)
# windscreen frame, roof, pillars
BL,BR=Vc((-.74,1.24,-.20)),Vc((.74,1.24,-.20)); TL,TR=Vc((-.60,.70,.305)),Vc((.60,.70,.305))
def pl(a,b,w,off,m,part): # padded pillar
    d=(b-a).normalized(); pts=[a+(b-a)*t+Vc((off[0],off[1],off[2])) for t in np.linspace(-.05,1.05,10)]; return tube(pts,w,m,part,16)
for s,b,t in((-1,BL,TL),(1,BR,TR)):
    pl(b,t,.030,(s*.012,0,0),trim,ST); pl(b,t,.0215,(s*.03,-.075,-.02),cage,ST)
    tube([t+Vc((s*.03,-.075,-.02)),t+Vc((s*.03,-.35,-.0)),t+Vc((s*.03,-1.1,.0))],.0215,cage,ST,16)      # roof rail
    tube([b+Vc((s*.03,-.085,-.03)),(s*.77,1.0,-.4),(s*.78,.92,-.8)],.0215,cage,ST,16)
    tube([(s*.77,1.13,-.215),(s*.79,.6,-.225),(s*.80,-.6,-.235)],.022,trim,ST,10)                        # door top
    tube([(s*.63,.68,.31),(s*.645,.2,.325),(s*.65,-.6,.32)],.028,trim,ST,10)
    box((s*.83,.3,-.52),(.03,1.9,.58),door,ST,bev=.01)
    tube([(s*.785,.98,-.62),(s*.775,.35,-.42),(s*.775,-.4,-.30)],.019,cage,ST,14)
    for q in(.25,.7): 
        c=b.lerp(t,q)+Vc((s*.03,-.075,-.02)); tube([c-(t-b).normalized()*.012,c+(t-b).normalized()*.012],.024,black,ST,16)
hdr=[(x,.70+.03*(1-(x/.62)**2)+.0,.300+.012*(1-(x/.62)**2)) for x in np.linspace(-.64,.64,24)]
tube(hdr,.026,trim,ST,12); tube([(x,y-.085,z-.005) for x,y,z in hdr],.021,cage,ST,14)
box((0,.0,.345),(1.36,1.5,.02),trim,'shell',bev=0); box((0,-.75,-.1),(1.7,.03,.55),trim,'shell',bev=0); box((0,.2,-.95),(1.8,2.2,.04),skin,'shell',bev=0)
box((0,1.35,-.55),(1.7,.03,.66),trim,'shell',bev=0)
# centre switch panel
Mp=Matrix.Translation((.10,.715,-.372))@__import__('mathutils').Euler((math.radians(62),0,math.radians(-7))).to_matrix().to_4x4()   # local z faces camera
box((0,0,-.03),(.215,.165,.06),plate,ST,M=Mp,bev=.006); box((0,0,.001),(.205,.155,.004),plate,ST,M=Mp,bev=.0015)
def sw(x,y): cyl((x,y,.002),(0,0,1),.0085,.004,steel,ST,12,Mp); cyl((x,y,.005),(.12,.45,1),.0032,.02,steel,ST,10,Mp,r2=.0045)
sw(-.075,.045); cyl((-.015,.045,.002),(0,0,1),.0165,.006,steel,ST,24,Mp); cyl((-.015,.045,.006),(0,0,1),.0135,.008,black,ST,24,Mp,bev=.002)
cyl((.055,.045,.002),(0,0,1),.0205,.005,black,ST,28,Mp); cyl((.055,.045,.006),(0,0,1),.0165,.013,red,ST,28,Mp,bev=.004)
for i in range(5):
    box((-.078+i*.039,-.018,.004),(.030,.026,.008),black,ST,M=Mp,bev=.003); cyl((-.078+i*.039,.004,.002),(0,0,1),.0028,.003,green if i in(0,1,3) else trim,ST,10,Mp)
    text(['PUMP','FAN','WIPE','DEMIST','ICOM'][i],Mp@Matrix.Translation((-.078+i*.039,-.0205,.0082)),.0068,white,ST)
for i in range(4): sw(-.066+i*.044,-.055)
for x,y,t in((-.075,.018,'IGN'),(-.015,.018,'START'),(.055,.016,'EXT'),(-.022,-.074,'HEAD   FOG   SPOT   MAP')): text(t,Mp@Matrix.Translation((x,y,.0032)),.008,white,ST)
for x in(-.095,.095):
    for y in(-.07,.07): cyl((x,y,.002),(0,0,1),.0042,.0025,steel,ST,6,Mp)
# co-driver side: trip meter, grab loop, label plates
Mt=Matrix.Translation((.42,.765,-.285))@__import__('mathutils').Euler((math.radians(74),0,math.radians(-16))).to_matrix().to_4x4()
box((0,0,-.02),(.17,.075,.045),plate,ST,M=Mt,bev=.005); box((-.01,.008,.003),(.12,.036,.003),black,ST,M=Mt,bev=.001)
text('12.48   0.86',Mt@Matrix.Translation((-.01,.001,.005)),.020,mat('lcd',(.9,.35,.05),.5,emit=.9),ST)
for i in range(4): cyl((-.055+i*.03,-.024,.002),(0,0,1),.006,.005,black,ST,12,Mt)
cyl((.066,.0,.002),(0,0,1),.011,.012,steel,ST,18,Mt,bev=.002)
tube([(.30+.0,.80,-.385)]+[(.36+.06*math.cos(a),.79-.02*math.sin(a),-.40-.055*math.sin(a)) for a in np.linspace(math.pi,0,14)]+[(.42,.80,-.385)],.006,steel,ST,10)
Ml=Matrix.Translation((.245,.800,-.300))@__import__('mathutils').Euler((math.radians(80),0,0)).to_matrix().to_4x4()
box((0,0,0),(.07,.022,.002),plate,ST,M=Ml,bev=.0005); text('SS 07 WET',Ml@Matrix.Translation((0,-.003,.0014)),.0105,white,ST)
# steering column + display (fixed, the wheel turns around them)
WC=Vc((-.345,.60,-.215)); TILT=math.radians(20)
MW=Matrix.Translation(WC)@Matrix.Rotation(TILT,4,'X')       # wheel local: x right, z up in plane, -y to the driver
tube([MW@Vc((0,.05,0)),MW@Vc((0,.16,-.03)),MW@Vc((0,.26,-.10))],.034,trim,ST,20); cyl((0,.018,0),(0,1,0),.03,.02,brass,ST,24,MW); cyl((0,.036,0),(0,1,0),.036,.02,black,ST,24,MW)
Md=MW@Matrix.Translation((.022,.030,.082))
box((0,.012,0),(.116,.022,.076),black,ST,M=Md,bev=.006,seg=3); tube([Md@Vc((0,.02,-.03)),MW@Vc((0,.09,-.005))],.011,black,ST,12)
scr=mesh('scr',[(-.05,-.0005,-.031),(.05,-.0005,-.031),(.05,-.0005,.033),(-.05,-.0005,.033)],[(0,1,2,3)],black,'screen',False); scr.matrix_world=Md
# --- wheel
W='wheel'; R=.166
tube([(R*math.cos(a),0,R*math.sin(a)) for a in np.linspace(0,2*math.pi,72,endpoint=False)],.0165,suede,W,16,MW,cyc=True)
tube([((R)*math.cos(a),0,(R)*math.sin(a)) for a in np.linspace(math.pi/2-.07,math.pi/2+.07,8)],.0172,yellow,W,16,MW)
for a0 in(math.radians(5),math.radians(175),math.radians(270)):
    d=Vc((math.cos(a0),0,math.sin(a0))); s=Vc((-d.z,0,d.x))
    v=[];f=[]
    for i,(r,w) in enumerate([(.03,.034),(.055,.026),(.09,.019),(.125,.018),(.158,.024)]):
        for y in(-.003,.003):
            for q in(-1,1): v.append(d*r+s*w*q*.8+Vc((0,y+.012*(1-r/.158),0)))
    for i in range(4):
        a=i*4;b=a+4; f+=[(a,a+1,b+1,b),(a+2,b+2,b+3,a+3),(a,b,b+2,a+2),(a+1,a+3,b+3,b+1)]
    o=mesh('sp',v,f,plate,W,False); o.matrix_world=MW; b=o.modifiers.new('b','BEVEL'); b.width=.0015; b.segments=2; ap(o)
    for r in(.075,.105): cyl(d*r+Vc((0,.0+.012*(1-r/.158)-.0036,0)),(0,-1,0),.0075,.0006,black,W,18,MW)
    for q in(-1,1): cyl(d*.145+s*.011*q+Vc((0,-.002,0)),(0,-1,0),.0042,.0028,steel,W,8,MW)
cyl((0,.018,0),(0,-1,0),.042,.012,plate,W,32,MW,bev=.002); cyl((0,.004,0),(0,-1,0),.022,.010,black,W,24,MW,bev=.003)
for k in range(6): a=k*math.pi/3+.3; cyl((.033*math.cos(a),.006,.033*math.sin(a)),(0,-1,0),.004,.003,steel,W,8,MW)
for s,c in((-1,red),(1,blue)): cyl((s*.066,.002,.024),(0,-1,0),.0095,.007,black,W,18,MW); cyl((s*.066,-.005,.024),(0,-1,0),.0068,.004,c,W,18,MW,bev=.0015); cyl((s*.066,.002,-.016),(0,-1,0),.0085,.006,black,W,18,MW); cyl((s*.066,-.004,-.016),(0,-1,0),.006,.003,green if s<0 else yellow,W,18,MW,bev=.0015)
for s in(-1,1): box((s*.095,.038,.03),(.06,.003,.05),plate,W,M=MW,bev=.0014)     # paddles
text('NYX',MW@Matrix.Translation((0,.0,-.098))@Matrix.Rotation(math.pi/2,4,'X'),.017,white,W)
# --- gloved hands: smooth-union capsules in the rim's polar frame, marching cubes
def sdf_hand(sgn,ang):
    h=.0021; X=np.arange(.055,.275,h); Yy=np.arange(-.185,.055,h); Z=np.arange(-.165,.10,h)
    gx,gy,gz=np.meshgrid(X,Yy,Z,indexing='ij'); r=np.hypot(gx,gz); U=r-R; V=np.arctan2(gz,gx)*R; N=-gy
    far=np.clip((N-.05)/.04,0,1); U=U*(1-far)+(gx-R)*far; V=V*(1-far)+gz*far        # straighten away from the rim
    P=np.stack([U,V,N],-1)
    def cap(a,b,ra,rb): 
        a=np.array(a);b=np.array(b); ba=b-a; t=np.clip(((P-a)@ba)/(ba@ba),0,1); return np.linalg.norm(P-a-t[...,None]*ba,axis=-1)-(ra+(rb-ra)*t)
    def sm(a,b,k): q=np.clip(.5+.5*(b-a)/k,0,1); return b*(1-q)+a*q-k*q*(1-q)
    d=None
    for i,vv in enumerate((.033,.011,-.0105,-.0315)):
        ln=(1,1.06,1,.86)[i]; rr=(.0118,.0122,.0118,.0108)[i]; kn=(.037,vv,.026)
        g=cap(kn,(.0385,vv*1.02,-.014),rr*1.08,rr); g=sm(g,cap((.0385,vv*1.02,-.014),(.012,vv,-.0365*ln),rr,rr*.98),.006); g=sm(g,cap((.012,vv,-.0365*ln),(-.022*ln,vv*.96,-.026),rr*.97,rr*.9),.006); g=sm(g,cap((-.022*ln,vv*.96,-.026),(-.0285*ln,vv*.95,-.006),rr*.9,rr*.84),.006)
        d=g if d is None else sm(d,g,.0035)
    wr=(.040,-.040,.098); pal=None
    for vv in(.030,.010,-.0105,-.029):
        g=cap((.036,vv,.024),(wr[0],wr[1]+vv*.55,wr[2]),.0125,.0160); pal=g if pal is None else sm(pal,g,.016)
    pal=sm(pal,cap((.016,-.012,.034),(.030,-.036,.085),.017,.019),.018)
    th=sm(cap((.022,-.004,.060),(-.004,.026,.036),.0165,.0135),cap((-.004,.026,.036),(-.012,.060,.0225),.0132,.0108),.008)
    pal=sm(pal,th,.014); d=sm(d,pal,.009)
    # gauntlet cuff, open and flared
    c0=np.array(wr);c1=np.array((.052,-.098,.165)); cf=np.maximum(cap(c0,c1,.0275,.047),((P-c1)@((c1-c0)/np.linalg.norm(c1-c0))))
    d=sm(d,cf,.010); ax_=(c1-c0)/np.linalg.norm(c1-c0); d=np.maximum(d,-cap(c0+(c1-c0)*.45,c1+ax_*.03,.021,.0465)); band=np.abs(((P-c0)@((c1-c0)/np.linalg.norm(c1-c0)))-.012); d=d-.0024*np.exp(-(band/.005)**2)*(np.linalg.norm(P-c0,axis=-1)<.06)
    # cloth folds across knuckles and wrist
    d=d+.0011*np.sin(N*420+V*60+np.sin(V*110)*1.5)*np.clip((N-.03)/.03,0,1)+.0007*np.sin(U*500+N*380+V*140)
    v,f,_,_=measure.marching_cubes(d.astype(np.float32),0,spacing=(h,h,h)); v+=np.array((X[0],Yy[0],Z[0]))
    if sgn<0: v[:,0]*=-1; f=f[:,::-1]
    f=f[:,::-1]
    o=mesh('hand',v,f[:,::-1],glove,W); [o.data.materials.append(m_) for m_ in(gpan,gseam,yellow)]
    m=o.modifiers.new('s','SMOOTH'); m.factor=.5; m.iterations=3; m=o.modifiers.new('d','DECIMATE'); m.ratio=16000/len(f); ap(o); o.data.shade_smooth()
    o.matrix_world=MW@Matrix.Rotation(-ang*sgn,4,'Y'); return o
sdf_hand(1,math.radians(8)); sdf_hand(-1,math.radians(12))
# wrist anchors in wheel-local coordinates (runtime needs them for the sleeves)
def anchor(sgn,ang): return Matrix.Rotation(-ang*sgn,4,'Y')@Vc((sgn*(R+.049),-.142,-.082))
AR,AL=anchor(1,math.radians(8)),anchor(-1,math.radians(12)); ER,EL=Vc((-.075,.24,-.50)),Vc((-.66,.27,-.50))
def sleeve(part,a,e,seed):
    d=(e-a); L=d.length; q=d.to_track_quat('Z','X').to_matrix().to_4x4(); v=[];f=[];n=40;k=64
    for i in range(k+1):
        t=i/k*1.12-.02
        for j in range(n):
            A=2*math.pi*j/n; wk=min(1,max(0,(t-.06)/.2)); r=.027+.039*min(1,t*1.9)+wk*.0065*math.sin(t*46+2.2*math.sin(A+seed)+noise.noise(Vc((math.cos(A)*1.5,math.sin(A)*1.5,t*5+seed)))*5)*(.35+.65*min(1,abs(t-.15)*2.5))
            r+=wk*.011*noise.noise(Vc((math.cos(A)*2,math.sin(A)*2,t*9+seed*3)))
            if t<.02: r*=.90
            if t>1: r*=math.sqrt(max(0,1-((t-1)/.105)**2))
            v.append((r*math.cos(A),r*math.sin(A)*1.08,t*L))
    for i in range(k):
        for j in range(n): f.append((i*n+j,i*n+(j+1)%n,(i+1)*n+(j+1)%n,(i+1)*n+j))
    o=mesh('sl',v,f,suit,part); o.matrix_world=Matrix.Translation(a)@q; o['L']=L; return o
aR,aL=MW@AR,MW@AL; sR=sleeve('armR',aR,ER,1.0); sL=sleeve('armL',aL,EL,5.0)
# --- wiper, modelled in the glass plane: local x across, y up the glass, z towards the driver
g0=(BL+BR)/2; up=((TL+TR)/2-g0); GH=up.length; up.normalize(); nrm=Vc((1,0,0)).cross(up); 
MG=Matrix.Translation(g0)@Matrix(((1,up.x,nrm.x),(0,up.y,nrm.y),(0,up.z,nrm.z))).to_4x4()
PV=Vc((.06,-.035,0)); MWp=MG@Matrix.Translation(PV)
o_=-.022
cyl((0,0,o_-.03),(0,0,1),.016,.034,black,'wiper',18,MWp,bev=.004); tube([(0,0,o_),(0,.10,o_),(0,.30,o_-.004)],[.0085,.0065,.0045],black,'wiper',10,MWp)
box((.011,.345,-.012),(.007,.50,.009),black,'wiper',M=MWp,bev=.002); box((.011,.345,-.005),(.0022,.51,.008),trim,'wiper',M=MWp,bev=0)
for y in(.17,.27,.42,.52): box((.011,y,-.016),(.010,.05,.006),black,'wiper',M=MWp,bev=.002)
box((.006,.31,-.018),(.02,.03,.008),black,'wiper',M=MWp,bev=.002)
# light
w=D.worlds.new('w'); sc.world=w; w.use_nodes=True; nt=w.node_tree; bg=nt.nodes.get('Background') or nt.nodes.new('ShaderNodeBackground'); ou=nt.nodes.get('World Output') or nt.nodes.new('ShaderNodeOutputWorld'); nt.links.new(bg.outputs[0],ou.inputs[0])
e=nt.nodes.new('ShaderNodeTexEnvironment'); e.image=D.images.load(S+'ph/hdr/kloofendal_overcast_puresky.hdr'); nt.links.new(e.outputs[0],bg.inputs[0]); bg.inputs[1].default_value=2.6
gp=mesh('ground',[(-60,-60,-1.3),(60,-60,-1.3),(60,60,-1.3),(-60,60,-1.3)],[(0,1,2,3)],mat('gr',(.09,.10,.08),.9),'x')
c=D.cameras.new('c'); co=D.objects.new('c',c); sc.collection.objects.link(co); sc.camera=co; c.sensor_fit='VERTICAL'; c.angle=math.radians(50); c.clip_start=.02; co.rotation_euler=(math.radians(90-6),0,0)
sc.render.engine='CYCLES'; cy=sc.cycles; cy.max_bounces=5; sc.view_settings.view_transform='Standard'
sc.render.threads_mode='FIXED'; sc.render.threads=int(os.environ.get('T','3'))
if sys.argv[1]=='preview':
    sc.render.resolution_x=1200; sc.render.resolution_y=560; cy.samples=20; cy.use_denoising=True; sc.view_settings.exposure=1.0
    sc.render.filepath=S+'ck/prev.png'; bpy.ops.render.render(write_still=True); sys.exit()
part=sys.argv[2]; px={'static':2048,'wheel':1536,'armR':512,'armL':512,'wiper':256}.get(part,64)
def mat4(M): return [M[r][c] for r in range(4) for c in range(4)]
if part=='meta':
    json.dump({'MW':mat4(MW),'MG':mat4(MG),'MWp':mat4(MWp),'GH':GH,'PV':list(PV),'AR':list(AR),'AL':list(AL),'ER':list(ER),'EL':list(EL),'LR':sR['L'],'LL':sL['L'],'glass':{'wb':.74,'wt':.60}},open(S+'ck/meta.json','w')); 
# join, unwrap, bake
bpy.ops.object.select_all(action='DESELECT')
key={'meta':'screen'}.get(part,part)
for o in PART[key]:
    if part!='screen': o.select_set(True)
bpy.context.view_layer.objects.active=PART[key][0]
if len(PART[key])>1: bpy.ops.object.join()
o=bpy.context.view_layer.objects.active; o.select_set(True)
piv={'static':Matrix.Identity(4),'wheel':MW,'armR':sR.matrix_world.copy() if part!='armR' else o.matrix_world.copy(),'armL':sL.matrix_world.copy() if part!='armL' else o.matrix_world.copy(),'wiper':MWp,'screen':Matrix.Identity(4)}[key]
o.data.transform(piv.inverted()@o.matrix_world); o.matrix_world=piv
bpy.ops.object.mode_set(mode='EDIT'); bpy.ops.mesh.select_all(action='SELECT')
if key!='screen':
    if key in('armR','armL'): bpy.ops.uv.smart_project(angle_limit=1.4,island_margin=.006)
    else: bpy.ops.uv.smart_project(angle_limit=1.15,island_margin=.0015 if px>1000 else .008,area_weight=.0)
bpy.ops.object.mode_set(mode='OBJECT')
if key!='screen':
    im=D.images.new('bk',px,px,float_buffer=True)
    for s in o.material_slots:
        t=s.material.node_tree; nd=t.nodes.new('ShaderNodeTexImage'); nd.image=im; t.nodes.active=nd; b=t.nodes['Principled BSDF']; b.inputs['Metallic'].default_value=0
    sc.render.bake.margin=0; cy.use_adaptive_sampling=False
    def bk(flt,spp):
        cy.samples=spp; im.pixels.foreach_set(np.zeros(px*px*4,np.float32)); bpy.ops.object.bake(type='DIFFUSE',pass_filter=flt)
        a=np.zeros(px*px*4,np.float32); im.pixels.foreach_get(a); return a.reshape(px,px,4)[::-1].copy()
    A=bk({'COLOR'},4)
    if part=='wheel':   # glove panels, stitching, strap and tag, painted per texel from a position bake
        PP=np.zeros(px*px*4,np.float32); im.pixels.foreach_set(PP); cy.samples=1; bpy.ops.object.bake(type='POSITION'); im.pixels.foreach_get(PP); PP=PP.reshape(px,px,4)[::-1][...,:3].copy()
        gt=MAT['glove'].node_tree; gb=gt.nodes['Principled BSDF']; lk=gb.inputs['Base Color'].links[0]; src=lk.from_socket; gt.links.remove(lk); gb.inputs['Base Color'].default_value=(1,0,1,1)
        gm=bk({'COLOR'},1); gm=(gm[...,0]>.8)&(gm[...,1]<.1)&(gm[...,2]>.8); gt.links.new(src,gb.inputs['Base Color'])
        Mi=np.array(MW.inverted()); q=PP@Mi[:3,:3].T+Mi[:3,3]
        sg_=np.where(q[...,0]>0,1.,-1.); an=np.where(q[...,0]>0,math.radians(8),math.radians(12)); x=q[...,0]*sg_; z=q[...,2]; N=-q[...,1]   # undo the grip angle
        x,z=x*np.cos(an)+z*np.sin(an),-x*np.sin(an)+z*np.cos(an)
        rr=np.hypot(x,z); fr_=np.clip((N-.05)/.04,0,1); U=(rr-R)*(1-fr_)+(x-R)*fr_; V=np.arctan2(z,x)*R*(1-fr_)+z*fr_
        c0=np.array((.040,-.040,.098)); ax_=np.array((.052,-.098,.165))-c0; LN=np.linalg.norm(ax_); ax_/=LN; ca=(U-c0[0])*ax_[0]+(V-c0[1])*ax_[1]+(N-c0[2])*ax_[2]
        ed=lambda d,w:np.clip(1.4-np.abs(d)/w,0,1); mul=np.ones((px,px),np.float32); dash=(np.sin(N*2300)>-.5)
        pal_=np.clip((.008-N)/.004,0,1)*np.clip((.03-U)/.004+1,0,1); mul*=1-.5*pal_
        for sv in(.0205,0,-.0205):
            c_=sv*(1-.45*np.clip((N-.024)/.074,0,1))-.040*np.clip((N-.024)/.074,0,1); on=(N>.026)&(N<.090)&(U>.028)&(ca<-.014)
            mul=np.where(on,mul*(1-.75*ed(V-c_,.0007)),mul); mul=np.where(on&(np.abs(np.abs(V-c_)-.0022)<.0004)&dash,mul*1.9,mul)
        mul=np.where((U>.024)&(ca<-.014),mul*(1-.7*ed(N-.041,.0007)),mul)
        strap=(ca>0)&(ca<.019); mul=np.where(strap,.34,mul); mul=np.where(strap&((np.abs(ca-.0022)<.0004)|(np.abs(ca-.0168)<.0004)),.9,mul); mul*=1-.8*np.maximum(ed(ca,.0009),ed(ca-.019,.0009)); mul=np.where(ca>LN-.006,mul*.4,mul)
        A[...,:3]=np.where(gm[...,None],A[...,:3]*mul[...,None],A[...,:3])
        tag=gm&(ca>.004)&(ca<.015)&(np.abs(V+.046)<.009)&(U>.05); A[tag,:3]=(.55,.33,.02)
    L=bk({'DIRECT','INDIRECT'},int(os.environ.get('SPP','16'))); mk=(A[...,:3].sum(-1)>1e-5); L=L[...,:3]
    for it in range(3):   # edge-aware smoothing of the light only, albedo stays sharp
        g=np.log(L.mean(-1)+.12*np.median(L.mean(-1)[mk])+1e-3); num=np.zeros_like(L); den=np.zeros((px,px,1),np.float32); sg=(3.,1.2,.7)[it]
        for dy in range(-2,3):
            for dx in range(-2,3):
                R_=lambda q:np.roll(q,(dy,dx),(0,1)); w_=(R_(mk)*np.exp(-((R_(g)-g)/sg)**2)*math.exp(-(dx*dx+dy*dy)/5))[...,None].astype(np.float32); num+=R_(L)*w_; den+=w_
        L=num/np.maximum(den,1e-6)
    C=A[...,:3]*L
    for it in range(5):
        num=np.zeros_like(C); den=np.zeros((px,px),np.float32)
        for dy,dx in((0,1),(0,-1),(1,0),(-1,0),(1,1),(-1,-1),(1,-1),(-1,1)): num+=np.roll(C*mk[...,None],(dy,dx),(0,1)); den+=np.roll(mk,(dy,dx),(0,1))
        new=(~mk)&(den>0); C[new]=(num/np.maximum(den,1)[...,None])[new]; mk=mk|new
    np.save(S+f'ck/{part}.npy',C.astype(np.float16))
# export
me=o.data; me.calc_loop_triangles(); nl=len(me.loops)
if key=='screen': 
    uv=np.array([(0,1),(1,1),(1,0),(0,0)],np.float32)
else:
    uv=np.zeros(nl*2,np.float32); me.uv_layers.active.data.foreach_get('uv',uv); uv=uv.reshape(-1,2); uv[:,1]=1-uv[:,1]
vi=np.zeros(nl,np.int32); me.loops.foreach_get('vertex_index',vi); co_=np.zeros(len(me.vertices)*3,np.float32); me.vertices.foreach_get('co',co_); co_=co_.reshape(-1,3)[vi]
no=np.zeros(nl*3,np.float32); me.corner_normals.foreach_get('vector',no); no=no.reshape(-1,3)
tri=np.zeros(len(me.loop_triangles)*3,np.int32); me.loop_triangles.foreach_get('loops',tri)
pm=np.zeros(len(me.polygons),np.int32); me.polygons.foreach_get('material_index',pm); lt=np.zeros(len(me.polygons),np.int32); me.polygons.foreach_get('loop_total',lt)
sp=np.array([[*(s.material.get('spec',[.3,0]))] for s in o.material_slots],np.float32); lm=np.repeat(pm,lt); spec=sp[lm]
sw_=lambda a:np.stack([a[:,0],a[:,2],-a[:,1]],1)       # to three.js axes
co_,no=sw_(co_),sw_(no)
q=np.concatenate([np.round(co_*20000),np.round(no*127),np.round(uv*4096),np.round(spec*100)],1).astype(np.int32)
u,inv=np.unique(q,axis=0,return_inverse=True); idx=inv.reshape(-1)[tri]
# lay the verts out in index order
ord_=np.full(len(u),-1);k=0;first=np.unique(idx,return_index=True); perm=first[0][np.argsort(first[1])]; ord_[perm]=np.arange(len(perm)); idx=ord_[idx]; u=u[perm]; assert len(u)<65536*2
hd=np.array([len(u),len(idx)],np.uint32)
with open(S+f'ck/{key}.bin','wb') as fo:
    fo.write(hd.tobytes()); fo.write((u[:,:3]/20000).astype(np.float32).tobytes()); fo.write((u[:,6:8]/4096).astype(np.float32).tobytes())
    fo.write(idx.astype(np.uint32).tobytes()); nn=np.zeros((len(u),4),np.int8); nn[:,:3]=u[:,3:6]; fo.write(nn.tobytes()); ss=np.zeros((len(u),4),np.uint8); ss[:,:2]=u[:,8:10]*2.55; fo.write(ss.tobytes())
print('EXPORT',key,len(u),len(idx)//3)
