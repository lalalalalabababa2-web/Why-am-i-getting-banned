# Splits the CC-BY hatchback into panels, subdivides them so they can crumple, bakes colour + AO per vertex.
import bpy,bmesh,sys,os,numpy as np,math
from mathutils import Matrix,Vector
S=os.path.dirname(os.path.abspath(__file__))+'/'; K=.0305
bpy.ops.wm.read_factory_settings(use_empty=True); bpy.ops.import_scene.gltf(filepath=S+'ob/gb.glb'); sc=bpy.context.scene
ms=[o for o in sc.objects if o.type=='MESH']
# car frame: x right, y forward, z up. source forward is -x
T=Matrix(((0,1,0,0),(-1,0,0,0),(0,0,1,0),(0,0,0,1)))@Matrix.Scale(K,4)@Matrix.Translation((-2.57,.0,0))
G={}
def kind(o,m):
    n=o.name; m=m.lower()
    if n.startswith('stoplights'): return 5
    if n.startswith('headlights'): return 4
    if 'glass' in m: return 6
    if m.startswith('body'): return 1
    if '691' in m or n.startswith('brake') or n.startswith('exhaust'): return 2
    if '679' in m: return 3
    return 0
def part(n):
    if n.startswith('wheel_01'): return 'wheel'
    if n.startswith(('wheel','brake','suspension')): return None
    if n.startswith('front_bumper'): return 'bumper'
    if n.startswith('exhaust'): return 'exhaust'
    if n.startswith(('grill','headlights')): return 'grille'
    if n.startswith('body_body'): return 'body*'
    if n.startswith(('plastic_plastic','plastic_glass')): return 'plastic*'
    return 'body'
for o in ms:
    p=part(o.name)
    if p is None: continue
    me=o.data.copy(); me.transform(T@o.matrix_world); q=bpy.data.objects.new(o.name,me); sc.collection.objects.link(q)
    a=me.attributes.new('kind','INT','FACE'); 
    for f in me.polygons: a.data[f.index].value=kind(o,me.materials[f.material_index].name)
    if p.endswith('*'):
        bm=bmesh.new(); bm.from_mesh(me); seen=set(); lab={}
        for f in bm.faces:
            if f in seen: continue
            st=[f];seen.add(f);isl=[]
            while st:
                c=st.pop(); isl.append(c)
                for v in c.verts:
                    for g in v.link_faces:
                        if g not in seen: seen.add(g); st.append(g)
            P=[v.co for c in isl for v in c.verts]; lo=[min(a[i] for a in P) for i in range(3)]; hi=[max(a[i] for a in P) for i in range(3)]
            w='body'
            if p=='body*' and hi[1]<-1.35 and lo[2]>1.3: w='wing'
            if p=='plastic*' and lo[1]>.2 and hi[1]<.75 and (hi[0]<-.70 or lo[0]>.70) and lo[2]>.9: w='mirrorL' if hi[0]<0 else 'mirrorR'
            for c in isl: lab[c.index]=w
        if p=='body*':
            for f in bm.faces:
                c=f.calc_center_median(); 
                if lab[f.index]=='body' and c.y>.90 and c.y<1.80 and f.normal.z>.80 and abs(c.x)<.62: lab[f.index]='hood'
        bm.free(); names=sorted(set(lab.values()))
        for w in names:
            m2=me.copy(); b2=bmesh.new(); b2.from_mesh(m2); b2.faces.ensure_lookup_table(); bmesh.ops.delete(b2,geom=[b2.faces[i] for i in lab if lab[i]!=w],context='FACES'); b2.to_mesh(m2); b2.free(); r=bpy.data.objects.new(w,m2); sc.collection.objects.link(r); G.setdefault(w,[]).append(r)
        sc.collection.objects.unlink(q)
    else: G.setdefault(p,[]).append(q)
for o in ms: bpy.data.objects.remove(o)
# something under the bonnet
def prim(f,loc,scale,col,k,rot=(0,0,0)):
    f(location=loc,rotation=rot); o=bpy.context.object; o.scale=scale; bpy.ops.object.transform_apply(location=True,rotation=True,scale=True); m=bpy.data.materials.new('p'); m.use_nodes=True; m.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value=(*col,1); o.data.materials.append(m); a=o.data.attributes.new('kind','INT','FACE'); [setattr(d,'value',k) for d in a.data]; G['body'].append(o)
cu,cy=bpy.ops.mesh.primitive_cube_add,bpy.ops.mesh.primitive_cylinder_add
prim(cu,(0,1.30,.50),(.24,.27,.13),(.10,.10,.10),2); prim(cu,(0,1.30,.66),(.10,.22,.045),(.35,.02,.015),1); prim(cu,(0,1.62,.52),(.36,.025,.18),(.05,.05,.05),0); prim(cu,(.42,1.05,.60),(.10,.14,.09),(.03,.03,.03),0); prim(cy,(-.40,1.36,.58),(.10,.10,.12),(.30,.30,.30),2,(0,math.pi/2,0)); prim(cu,(0,1.30,.40),(.62,.45,.02),(.01,.01,.01),0)
E_=1e9; tot=0; O={}
for p,obs in G.items():
    bpy.ops.object.select_all(action='DESELECT'); [o.select_set(True) for o in obs]; bpy.context.view_layer.objects.active=obs[0]
    if len(obs)>1: bpy.ops.object.join()
    o=obs[0]; O[p]=o; bm=bmesh.new(); bm.from_mesh(o.data); kl=bm.faces.layers.int['kind']; bmesh.ops.triangulate(bm,faces=bm.faces[:])
    if p!='wheel':
        for lim in(.42,.24,.155):
            es=[e for e in bm.edges if e.calc_length()>lim and any(f[kl] in(1,6) or (f[kl]==0 and lim>.3) for f in e.link_faces)]
            if es: bmesh.ops.subdivide_edges(bm,edges=es,cuts=1); bmesh.ops.triangulate(bm,faces=bm.faces[:])
    bm.to_mesh(o.data); bm.free()
wheel=O['wheel']; P=np.array([v.co for v in wheel.data.vertices]); wc=(P.min(0)+P.max(0))/2; print('wheel c',wc.round(3),'r',(P.max(0)-P.min(0))[2]/2)
for m in bpy.data.materials:
    if m.use_nodes and 'Principled BSDF' in m.node_tree.nodes: m.node_tree.nodes['Principled BSDF'].inputs['Metallic'].default_value=0; [m.node_tree.links.remove(l) for l in list(m.node_tree.nodes['Principled BSDF'].inputs['Metallic'].links)]; [m.node_tree.links.remove(l) for l in list(m.node_tree.nodes['Principled BSDF'].inputs['Alpha'].links)]; m.node_tree.nodes['Principled BSDF'].inputs['Alpha'].default_value=1
w=bpy.data.worlds.new('w'); sc.world=w; w.use_nodes=True; w.light_settings.distance=1.2
sc.render.engine='CYCLES'; sc.render.threads_mode='FIXED'; sc.render.threads=4; sc.render.bake.target='VERTEX_COLORS'
def bake(o,t,spp,**k):
    a=o.data.color_attributes.get('bk') or o.data.color_attributes.new('bk','FLOAT_COLOR','CORNER'); o.data.color_attributes.active_color=a; bpy.ops.object.select_all(action='DESELECT'); o.select_set(True); bpy.context.view_layer.objects.active=o; sc.cycles.samples=spp; bpy.ops.object.bake(type=t,**k)
    r=np.zeros(len(a.data)*4,np.float32); a.data.foreach_get('color',r); return r.reshape(-1,4)[:,:3]
out=open(S+'x3/car.bin','wb'); hd=[]
for p,o in O.items():
    for q in O.values(): q.hide_render=(p=='hood' and False)
    col=bake(o,'DIFFUSE',1,pass_filter={'COLOR'}); ao=bake(o,'AO',48).mean(1); me=o.data; nl=len(me.loops)
    vi=np.zeros(nl,np.int32); me.loops.foreach_get('vertex_index',vi); co=np.zeros(len(me.vertices)*3,np.float32); me.vertices.foreach_get('co',co); co=co.reshape(-1,3)
    s=np.zeros(len(co));n=np.zeros(len(co)); np.add.at(s,vi,ao);np.add.at(n,vi,1); ao=(s/n)[vi]; co=co[vi]
    if p=='wheel': co=co-wc
    no=np.zeros(nl*3,np.float32); me.corner_normals.foreach_get('vector',no); no=no.reshape(-1,3)
    kd=np.zeros(len(me.polygons),np.int32); me.attributes['kind'].data.foreach_get('value',kd); kd=np.repeat(kd,3)
    s2=np.zeros((len(me.vertices),3));np.add.at(s2,vi,col)
    sw=lambda a:np.stack([a[:,0],a[:,2],-a[:,1]],1); co,no=sw(co),sw(no)
    Q=np.concatenate([np.round(co*5000),np.round(no*24)*5,np.round(np.clip(col,0,1)**(1/2.2)*63)*4,np.round(ao*63)[:,None]*4,kd[:,None]],1).astype(np.int32)
    u,inv=np.unique(Q,axis=0,return_inverse=True); ix=inv.reshape(-1).astype(np.uint32); f=ix.reshape(-1,3); f=f[(f[:,0]!=f[:,1])&(f[:,1]!=f[:,2])&(f[:,0]!=f[:,2])]
    nv=len(u); out.write((u[:,:3]/5000).astype(np.float32).tobytes()); a=np.zeros((nv,4),np.int8);a[:,:3]=np.clip(u[:,3:6],-127,127);a[:,3]=u[:,10]; out.write(a.tobytes()); out.write(np.clip(u[:,6:10],0,255).astype(np.uint8).tobytes()); out.write(f.astype(np.uint32).tobytes())
    hd.append([p,nv,f.size]); print(p,nv,f.size//3,co.min(0).round(2),co.max(0).round(2))
import json; json.dump({'parts':hd},open(S+'x3/car.json','w'))
