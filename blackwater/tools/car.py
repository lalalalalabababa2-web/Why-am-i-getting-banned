# carx.py <car>: normalises a CC-BY car into parts + texture layers + baked AO.  frame: x right, y up, -z forward, ground at y=0
import bpy,bmesh,sys,os,json,math,numpy as np,random
from mathutils import Matrix,Vector
S='/tmp/claude-0/s/791583120294/scratchpad/'; name=sys.argv[1]
CFG={
 'hatch':dict(f='gb',K=.0305,rot=0,door=(-.52,.62),doorh=.30,hood=(.80,1.86,.62),wheels=['wheel_01','wheel_02','wheel_03','wheel_04']),
 'sedan':dict(f='c1',K=1.0,rot=0,wheels=['Wheel_FL','Wheel_RL','Wheel_RR','Wheel_FR']),
 'pickup':dict(f='c2',K=.01,rot=0,wheels=['WHEELFL','WHEELRL','WHEELRR','WHEELFR']),
 'coupe':dict(f='c5',K=.0262,rot=1,hood=(.78,1.95,.60),wheels=['wheel_1_','wheel_2_','wheel_3_','wheel_4_']),
}
C=CFG[name]
bpy.ops.wm.read_factory_settings(use_empty=True); bpy.ops.import_scene.gltf(filepath=S+'ob/'+C['f']+'.glb'); sc=bpy.context.scene
ms=[o for o in sc.objects if o.type=='MESH']
R=Matrix(((0,1,0,0),(-1,0,0,0),(0,0,1,0),(0,0,0,1))) if not C['rot'] else Matrix(((-1,0,0,0),(0,-1,0,0),(0,0,1,0),(0,0,0,1)))
T0=R@Matrix.Scale(C['K'],4)
def bb(os_):
    P=[T0@o.matrix_world@Vector(c) for o in os_ for c in o.bound_box]; return Vector([min(p[i] for p in P) for i in range(3)]),Vector([max(p[i] for p in P) for i in range(3)])
wh=[[o for o in ms if o.name.startswith(w)] for w in C['wheels']]; wb=[bb(w) for w in wh]; ctr=[(a+b)/2 for a,b in wb]
axm=sum((c.y for c in ctr),0)/4; xm=sum((c.x for c in ctr),0)/4; zm=min(a.z for a,b in wb); T=Matrix.Translation((-xm,-axm,-zm))@T0
ctr=[T@R.inverted()@Vector((0,0,0)) if 0 else c-Vector((xm,axm,zm)) for c in ctr]; rad=[(b.z-a.z)/2 for a,b in wb]
print('WHEELS',[tuple(round(v,3) for v in c) for c in ctr],'r',[round(r,3) for r in rad])
lay=[]; laykey={}
def img(sock):
    if not sock.links: return None
    st=[sock.links[0].from_node]; seen=0
    while st and seen<12:
        n=st.pop(); seen+=1
        if n.type=='TEX_IMAGE': return n.image
        st+=[l.from_node for i in n.inputs for l in i.links]
def layer(m):
    if m.name in laykey: return laykey[m.name]
    b=next((n for n in m.node_tree.nodes if n.type=='BSDF_PRINCIPLED'),None); px=lambda im,s:np.asarray(im.pixels[:],np.float32).reshape(im.size[1],im.size[0],4)[::-1] if im else None
    from PIL import Image
    def rs(a): return np.asarray(Image.fromarray((np.clip(a,0,1)*255).astype(np.uint8)).resize((1024,1024),Image.LANCZOS),np.float32)/255
    bc=img(b.inputs['Base Color']); fac=np.array(b.inputs['Base Color'].default_value[:3]); mr=img(b.inputs['Roughness']); 
    c=rs(px(bc,0)[...,:3]) if bc else np.ones((1024,1024,3),np.float32)*(np.clip(fac,0,1)**(1/2.2))
    if mr: q=rs(px(mr,0)[...,:3]); ro,me=q[...,1],q[...,2]
    else: ro=np.full((1024,1024),b.inputs['Roughness'].default_value,np.float32); me=np.full((1024,1024),b.inputs['Metallic'].default_value,np.float32)
    a=np.where(me>.5,.55+.45*ro,.02+.43*ro) # roughness and metal share alpha
    i=len(lay); lay.append(m.name); laykey[m.name]=i; Image.fromarray((np.clip(np.dstack([c,a]),0,1)*255).astype(np.uint8)).save(S+f'x4/{name}_{i}.webp',quality=86,alpha_quality=90,exact=True); print('LAYER',i,m.name,'img',bool(bc),'mr',bool(mr),'mean',c.mean((0,1)).round(2),'rough',ro.mean().round(2),'metal',me.mean().round(2)); return i
def part(n):
    l=n.lower()
    if any(l.startswith(w.lower()) for w in C['wheels']): return 'wheel' if l.startswith(C['wheels'][0].lower()) else None
    if l.startswith('suspension') or l.startswith('brake'): return None
    if l.startswith('steering_wheel'): return 'body'
    if name=='sedan':
        for a,b in (('door_fl','door_FL'),('door_glass_fl','door_FL'),('doorcard_fl','door_FL'),('sidemirror_left','door_FL'),('door_fr','door_FR'),('door_glass_fr','door_FR'),('doorcard_fr','door_FR'),('sidemirror_right','door_FR'),('door_rl','door_RL'),('door_glass_rl','door_RL'),('doorcard_rl','door_RL'),('door_rr','door_RR'),('door_glass_rr','door_RR'),('doorcard_rr','door_RR'),('hood','hood'),('trunk','trunk'),('numberplate_rear','trunk'),('bumper_front','bumper_F'),('numberplate_front','bumper_F'),('bumper_rear','bumper_R')):
            if l.startswith(a): return b
    if name=='pickup':
        for a,b in (('door_front_right','door_FR'),('door_front_left','door_FL'),('door_trunk','trunk'),('hood','hood'),('bumper_front','bumper_F'),('bumper_rear','bumper_R'),('fender_left','fender_L'),('fender_right','fender_R')):
            if l.startswith(a): return b
    if name=='coupe':
        if l.startswith('doors') : return 'doors'
        if l.startswith('sidemirrors'): return 'doors'
        if l.startswith('bumper_front') or l.startswith('grill'): return 'bumper_F'
        if l.startswith('rear_splitter'): return 'bumper_R'
        if l.startswith('spoiler'): return 'wing'
    if name=='hatch':
        if l.startswith('front_bumper'): return 'bumper_F'
    return 'body'
def kind(o,m):
    n=o.name.lower(); m=m.lower()
    if any(s in n for s in('stoplight','turnsignal_rear','reverselight')) and 'glass' in n+m or (name=='hatch' and n.startswith('stoplights')) or (name=='pickup' and n.startswith('stoplights')): return 5
    if (n.startswith('headlight') and ('glass' in n or name=='hatch')) or n.startswith('healdight') or n.startswith('glass_light'): return 4
    if 'glass' in m and 'rim' not in m: return 6
    if m.startswith('body') : return 1
    if 'interior' in m or 'void' in m or 'net' in n: return 7
    if '691' in m: return 2
    if '679' in m: return 3
    if 'chrome' in m: return 2
    return 0
G={}
for o in ms:
    p=part(o.name)
    if p is None: continue
    me=o.data.copy(); me.transform(T@o.matrix_world); q=bpy.data.objects.new(o.name,me); sc.collection.objects.link(q); me.validate()
    if me.uv_layers and me.uv_layers[0].name!='uv': me.uv_layers[0].name='uv'
    if not me.uv_layers: me.uv_layers.new(name='uv')
    while len(me.uv_layers)>1: me.uv_layers.remove(me.uv_layers[1])
    k=me.attributes.new('kind','INT','FACE'); L=me.attributes.new('lay','INT','FACE')
    for f in me.polygons: m=me.materials[f.material_index]; k.data[f.index].value=kind(o,m.name); L.data[f.index].value=layer(m)
    G.setdefault(p,[]).append(q)
for o in ms: bpy.data.objects.remove(o)
def join(obs):
    bpy.ops.object.select_all(action='DESELECT'); [o.select_set(True) for o in obs]; bpy.context.view_layer.objects.active=obs[0]
    if len(obs)>1: bpy.ops.object.join()
    return obs[0]
O={p:join(v) for p,v in G.items()}
def split(src,new,fn,planes): # cut clean lines, then move the faces that fn picks
    o=O[src]; bm=bmesh.new(); bm.from_mesh(o.data)
    for co,no,near in planes:
        g=[f for f in bm.faces if near(f.calc_center_median())]; g=list({e for f in g for e in f.edges}|{v for f in g for v in f.verts}|set(g)); bmesh.ops.bisect_plane(bm,geom=g,plane_co=co,plane_no=no,dist=1e-4)
    kl=bm.faces.layers.int['kind']; pick=[f.index for f in bm.faces]; bm.faces.ensure_lookup_table(); bm.faces.index_update(); sel={f.index for f in bm.faces if fn(f.calc_center_median(),f.normal,f[kl])}
    b2=bm.copy(); b2.faces.ensure_lookup_table(); bm.faces.ensure_lookup_table()
    bmesh.ops.delete(bm,geom=[f for f in bm.faces if f.index in sel],context='FACES'); bmesh.ops.delete(b2,geom=[f for f in b2.faces if f.index not in sel],context='FACES')
    bm.to_mesh(o.data); me=o.data.copy(); b2.to_mesh(me); q=bpy.data.objects.new(new,me); sc.collection.objects.link(q); O[new]=q; print('SPLIT',new,len(sel))
if 'doors' in O:
    split('doors','door_FL',lambda c,n,k:c.x<0,[]); O['door_FR']=O.pop('doors')
if name=='hatch':
    a,b=C['door']; h=C['doorh']
    for s,p in ((-1,'door_FL'),(1,'door_FR')):
        near=lambda c,s=s:c.x*s>.50 and c.z>h-.2 and -.9<c.y<1.0
        split('body',p,lambda c,n,k,s=s:c.x*s>.52 and a<c.y<b and c.z>h and c.z<1.50 and (k!=7) and not(c.z>1.36),[((0,a,0),(0,1,0),near),((0,b,0),(0,1,0),near),((0,0,h),(0,0,1),near)])
if name in('hatch','coupe') and 'hood' not in O:
    y0,y1,w=C['hood']; near=lambda c:c.z>.6 and y0-.4<c.y<y1+.4
    split('body','hood',lambda c,n,k:abs(c.x)<w and y0<c.y<y1 and n.z>.72 and c.z>.62 and k in(0,1),[((w,0,0),(1,0,0),near),((-w,0,0),(1,0,0),near),((0,y0,0),(0,1,0),near)])
if name=='hatch':
    near=lambda c:c.y<-1.2; split('body','wing',lambda c,n,k:c.y<-1.30 and c.z>1.47 and k==1,[])
    split('body','bumper_R',lambda c,n,k:c.y<-1.72 and c.z<.66 and k in(0,1,2),[((0,0,.66),(0,0,1),lambda c:c.y<-1.6)])
if name=='coupe':
    split('body','bumper_R',lambda c,n,k:c.y<-1.80 and c.z<.72 and k in(0,1,2),[((0,0,.72),(0,0,1),lambda c:c.y<-1.6)])
    split('body','trunk',lambda c,n,k:c.y<-1.42 and c.z>.72 and abs(c.x)<.60 and k in(0,1,2,6),[((.60,0,0),(1,0,0),lambda c:c.y<-1.3 and c.z>.6),((-.60,0,0),(1,0,0),lambda c:c.y<-1.3 and c.z>.6),((0,-1.42,0),(0,1,0),lambda c:c.y<-1.2 and c.z>.7)])
# something under the bonnet
def prim(f,loc,scale,col,k,rot=(0,0,0)):
    f(location=loc,rotation=rot); o=bpy.context.object; o.scale=scale; bpy.ops.object.transform_apply(location=True,rotation=True,scale=True); m=bpy.data.materials.new('prim%s'%(str(col))); m.use_nodes=True; b=m.node_tree.nodes['Principled BSDF']; b.inputs['Base Color'].default_value=(*col,1); b.inputs['Roughness'].default_value=.45; b.inputs['Metallic'].default_value=1. if k==2 else 0.; o.data.materials.append(m); me=o.data; me.uv_layers[0].name='uv'; a=me.attributes.new('kind','INT','FACE'); [setattr(d,'value',k) for d in a.data]; L=me.attributes.new('lay','INT','FACE'); i=layer(m); [setattr(d,'value',i) for d in L.data]; O['body']=join([O['body'],o])
if name in('hatch','coupe'):
    cu,cy=bpy.ops.mesh.primitive_cube_add,bpy.ops.mesh.primitive_cylinder_add; d=.02 if name=='hatch' else .10
    prim(cu,(0,1.30,.50+d),(.24,.27,.13),(.12,.12,.12),2); prim(cu,(0,1.30,.66+d),(.10,.22,.045),(.35,.02,.015),0); prim(cu,(0,1.62,.52),(.36,.025,.18),(.05,.05,.05),0); prim(cy,(-.40,1.36,.58),(.10,.10,.12),(.30,.30,.30),2,(0,math.pi/2,0)); prim(cu,(0,1.30,.38),(.60,.45,.02),(.01,.01,.01),0)
for p,o in O.items():
    bm=bmesh.new(); bm.from_mesh(o.data); kl=bm.faces.layers.int['kind']; bmesh.ops.triangulate(bm,faces=bm.faces[:])
    if p!='wheel':
        for lim in(.45,.26,.17):
            es=[e for e in bm.edges if e.calc_length()>lim and any(f[kl] in(1,6) or lim>.2 for f in e.link_faces)]
            if es: bmesh.ops.subdivide_edges(bm,edges=es,cuts=1); bmesh.ops.triangulate(bm,faces=bm.faces[:])
    bm.to_mesh(o.data); bm.free()
w=bpy.data.worlds.new('w'); sc.world=w; w.use_nodes=True; w.light_settings.distance=1.0
sc.render.engine='CYCLES'; sc.render.threads_mode='FIXED'; sc.render.threads=1; sc.render.bake.target='VERTEX_COLORS'; sc.cycles.samples=32
out=open(S+f'x4/{name}.bin','wb'); hd=[]; wc=ctr[0]
for p,o in sorted(O.items()):
    me=o.data; a=me.color_attributes.new('bk','FLOAT_COLOR','CORNER'); me.color_attributes.active_color=a; bpy.ops.object.select_all(action='DESELECT'); o.select_set(True); bpy.context.view_layer.objects.active=o; bpy.ops.object.bake(type='AO')
    nl=len(me.loops); r=np.zeros(nl*4,np.float32); a.data.foreach_get('color',r); ao=r.reshape(-1,4)[:,0]; vi=np.zeros(nl,np.int32); me.loops.foreach_get('vertex_index',vi); co=np.zeros(len(me.vertices)*3,np.float32); me.vertices.foreach_get('co',co); co=co.reshape(-1,3); s=np.zeros(len(co));n=np.zeros(len(co)); np.add.at(s,vi,ao);np.add.at(n,vi,1); ao=(s/np.maximum(n,1))[vi]; co=co[vi]
    if p=='wheel': co=co-np.array(wc)
    no=np.zeros(nl*3,np.float32); me.corner_normals.foreach_get('vector',no); no=no.reshape(-1,3); uv=np.zeros(nl*2,np.float32); me.uv_layers['uv'].data.foreach_get('uv',uv); uv=uv.reshape(-1,2); uv[:,1]=1-uv[:,1]
    g=lambda k:np.repeat(np.array([d.value for d in me.attributes[k].data],np.int32),3); kd,ly=g('kind'),g('lay')
    if p=='wheel' and not (kd==3).any(): # tyre and rim share a texture: split them by radius
        rr=np.hypot(co[:,1],co[:,2]); tr=rr.reshape(-1,3).mean(1); kd=np.repeat(np.where(tr>rad[0]*.735,3,2),3)
    sw=lambda a:np.stack([a[:,0],a[:,2],-a[:,1]],1); co,no=sw(co),sw(no)
    Q=np.concatenate([np.round(co*4000),np.round(no*30)*4,np.round(uv*2048),np.round(ao*63)[:,None]*4,kd[:,None],ly[:,None]],1).astype(np.int32); u,inv=np.unique(Q,axis=0,return_inverse=True); f=inv.reshape(-1,3); f=f[(f[:,0]!=f[:,1])&(f[:,1]!=f[:,2])&(f[:,0]!=f[:,2])]
    nv=len(u); out.write((u[:,:3]/4000).astype(np.float32).tobytes()); q=np.zeros((nv,4),np.int8); q[:,:3]=np.clip(u[:,3:6],-127,127); q[:,3]=u[:,9]; out.write(q.tobytes()); out.write((u[:,6:8]/2048).astype(np.float32).tobytes()); q=np.zeros((nv,4),np.uint8); q[:,0]=np.clip(u[:,8],0,255); q[:,1]=u[:,10]; out.write(q.tobytes()); out.write(f.astype(np.uint32).tobytes()); hd.append([p,nv,int(f.size)]); print('PART',p,nv,len(f),co.min(0).round(2).tolist(),co.max(0).round(2).tolist())
sw=lambda c:[round(c.x,4),round(c.z,4),round(-c.y,4)]
json.dump({'parts':hd,'wheels':[sw(c) for c in ctr],'r':[round(r,4) for r in rad],'layers':len(lay)},open(S+f'x4/{name}.json','w')); print('DONE',name)
