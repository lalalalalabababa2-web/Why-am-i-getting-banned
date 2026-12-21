# scanned fir LOD -> phone-size mesh: keep the trunk, thin the twig cards and enlarge the ones that stay; light baked per vertex
import bpy,bmesh,sys,os,numpy as np,random,math
S=os.path.dirname(os.path.abspath(__file__))+'/'; name,f,obj,keepT,grow,keepB=sys.argv[1],sys.argv[2],sys.argv[3],float(sys.argv[4]),float(sys.argv[5]),float(sys.argv[6])
bpy.ops.wm.open_mainfile(filepath=f'{S}ph/{f}/{f}.blend',use_scripts=False); src=bpy.data.objects[obj]; sc=bpy.data.scenes.new('b'); bpy.context.window.scene=sc
o=src.copy(); o.data=src.data.copy(); o.parent=None; o.matrix_world.identity(); sc.collection.objects.link(o); o.hide_render=False; me=o.data
if not me.uv_layers:
    A=me.attributes['UVMap']; q=np.zeros(len(me.loops)*3,np.float32); A.data.foreach_get('vector',q); me.attributes.remove(A); l=me.uv_layers.new(name='UVMap'); l.data.foreach_set('uv',q.reshape(-1,3)[:,:2].copy().reshape(-1))
mats=[m.name if m else '' for m in me.materials]; PR=None; mi=[i for i,m in enumerate(mats) if 'trunk' in m]
if mi: # trunk: centre and radius measured from the scan at each height, rebuilt later as a clean tube
    q=np.zeros(len(me.vertices)*3,np.float32); me.vertices.foreach_get('co',q); q=q.reshape(-1,3); q=q[np.unique([v for p in me.polygons if p.material_index==mi[0] for v in p.vertices])]; PR=[]
    for z in (.5,1,2,3,4.5,6,8,10,12,14,16,18):
        t=q[(abs(q[:,2]-z)<(.15 if z<3 else .6))];
        if len(t)<6: continue
        c=np.median(t[:,:2],0); PR.append((z,c[0],c[1],float(np.median(np.hypot(*(t[:,:2]-c).T)))))
    z,cx,cy,rr=PR[0]; PR=[(-1.6,cx,cy,rr*1.75),(-.05,cx,cy,rr*1.6),(.18,cx,cy,rr*1.25)]+PR; top=q[q[:,2].argmax()]; PR.append((top[2],top[0],top[1],.01)); print('PROFILE',name,[tuple(round(float(v),3) for v in p) for p in PR])
bm=bmesh.new(); bm.from_mesh(me); uv=bm.loops.layers.uv.active; seen=set(); rem=[]; random.seed(3)
isl=[]
for fc in bm.faces:
    if fc in seen: continue
    st=[fc]; seen.add(fc); I=[]
    while st:
        a=st.pop(); I.append(a)
        for e in a.edges:
            for g in e.link_faces:
                if g not in seen: seen.add(g); st.append(g)
    isl.append((mats[I[0].material_index],I))
tw=[i for n,i in isl if 'twig' in n]; ar=[sum(f.calc_area() for f in i) for i in tw]; med=sorted(ar)[len(ar)//2] if ar else 0
for n,i in isl:
    if 'trunk' in n: rem+=i; continue
    if 'twig' in n:
        a=sum(f.calc_area() for f in i)
        if random.random()>keepT*(1.6 if a>med else .4): rem+=i; continue
        vs={v for f in i for v in f.verts}; c=min(vs,key=lambda v:v.co.x**2+v.co.y**2).co.copy()
        for v in vs: v.co=c+(v.co-c)*grow
    elif 'dead' in n or ('trunk' not in n and len(i)<200):
        if random.random()>keepB*(.4 if 'dead' in n else 1): rem+=i
bmesh.ops.delete(bm,geom=rem,context='FACES'); wood=[f for f in bm.faces if 'twig' not in mats[f.material_index]]
bm.to_mesh(me); bm.free()
# decimate wood only
wi={k for k,n in enumerate(mats) if 'twig' not in n}; vg=o.vertex_groups.new(name='w'); vg.add(list({v for p in me.polygons if p.material_index in wi for v in p.vertices}),1,'REPLACE'); nw=sum(1 for p in me.polygons if p.material_index in wi)
d=o.modifiers.new('d','DECIMATE'); d.vertex_group='w'; d.ratio=min(1,(len(me.polygons)-nw+700*1.0)/len(me.polygons)); t=o.modifiers.new('t','TRIANGULATE')
dg=bpy.context.evaluated_depsgraph_get(); dg.update(); o.data=bpy.data.meshes.new_from_object(o.evaluated_get(dg)); o.modifiers.clear(); me=o.data
w=bpy.data.worlds.new('w'); sc.world=w; w.use_nodes=True; nt=w.node_tree; b=nt.nodes.get('Background') or nt.nodes.new('ShaderNodeBackground'); ou=nt.nodes.get('World Output') or nt.nodes.new('ShaderNodeOutputWorld'); nt.links.new(b.outputs[0],ou.inputs[0]); e=nt.nodes.new('ShaderNodeTexEnvironment'); e.image=bpy.data.images.load(S+'ph/hdr/kloofendal_overcast_puresky.hdr'); nt.links.new(e.outputs[0],b.inputs[0])
sc.render.engine='CYCLES'; sc.render.threads_mode='FIXED'; sc.render.threads=1; sc.cycles.samples=24; sc.cycles.max_bounces=3; sc.render.bake.target='VERTEX_COLORS'
a=me.color_attributes.new('bk','FLOAT_COLOR','CORNER'); me.color_attributes.active_color=a; o.select_set(True); bpy.context.view_layer.objects.active=o; bpy.ops.object.bake(type='DIFFUSE',pass_filter={'DIRECT','INDIRECT'})
nl=len(me.loops); L=np.zeros(nl*4,np.float32); a.data.foreach_get('color',L); L=L.reshape(-1,4)[:,:3].mean(1); vi=np.zeros(nl,np.int32); me.loops.foreach_get('vertex_index',vi); s=np.zeros(len(me.vertices));n=s.copy(); np.add.at(s,vi,L);np.add.at(n,vi,1); L=(s/np.maximum(n,1))[vi]
co=np.zeros(len(me.vertices)*3,np.float32); me.vertices.foreach_get('co',co); co=co.reshape(-1,3)[vi]; U=np.zeros(nl*2,np.float32); me.uv_layers[0].data.foreach_get('uv',U); U=U.reshape(-1,2)
pm=np.zeros(len(me.polygons),np.int32); me.polygons.foreach_get('material_index',pm); wood=np.repeat(np.array([0 if 'twig' in m.name else 1 for m in me.materials])[pm],3).astype(bool)
th=np.arctan2(co[:,1],co[:,0])/6.2832; U[:,1]=1-U[:,1]; U[wood,0]=th[wood]*2; U[wood,1]=co[wood,2]*.45
tr=U[:,0].reshape(-1,3); wt=wood.reshape(-1,3)[:,0]; jump=wt&((tr.max(1)-tr.min(1))>1); q=tr[jump]; q[q<0]+=2; tr[jump]=q; U[:,0]=tr.reshape(-1)
Q=np.concatenate([np.round(np.stack([co[:,0],co[:,2],-co[:,1]],1)*500),np.round(U*1000),np.round(np.clip(L,0,2)*60)[:,None]*2,wood[:,None]],1).astype(np.int32); u,inv=np.unique(Q,axis=0,return_inverse=True)
inv=inv.reshape(-1)
if PR:
    n=12; b0=len(u); add=[]; tri=[]; lw=np.interp([p[0] for p in PR],[0,1,6,14],[.10,.17,.17,.45])
    for (z,cx,cy,rr),l in zip(PR,lw):
        for i in range(n+1):
            a=i/n*6.28318; g=rr*(1+.06*math.sin(a*3+z)); add.append([(cx+math.cos(a)*g)*500,z*500,-(cy+math.sin(a)*g)*500,i/n*2000,z*450,l*120,1])
    for j in range(len(PR)-1):
        for i in range(n): p=b0+j*(n+1)+i; tri+=[p,p+1,p+n+1,p+1,p+n+2,p+n+1]
    u=np.vstack([u,np.round(add).astype(np.int32)]); inv=np.r_[inv,np.array(tri)]; nl=len(inv)
with open(S+f'x3/{name}.bin','wb') as fo: fo.write(np.array([len(u),nl],np.uint32).tobytes()); fo.write((u[:,:3]/500).astype(np.float32).tobytes()); fo.write((u[:,3:5]/1000).astype(np.float32).tobytes()); fo.write(np.clip(np.stack([u[:,5],u[:,6]*255,u[:,5]*0,u[:,5]*0],1),0,255).astype(np.uint8).tobytes()); fo.write(inv.reshape(-1).astype(np.uint32).tobytes())
print('OUT',name,len(u),nl//3,'wood',int(wood.sum()//3),co.max(0).round(1),'L',L.mean().round(2))
