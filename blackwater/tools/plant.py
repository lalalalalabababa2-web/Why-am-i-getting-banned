# plant.py <out> <blend> <objects,comma> <scale> <leaf tris> <wood tris> <leafmat words> <maxgrow>
import bpy,sys,os,numpy as np
from scipy.sparse import coo_matrix
from scipy.sparse.csgraph import connected_components
S='/tmp/claude-0/s/791583120294/scratchpad/'; name,f,objs,K,LT,WT,LM,MG=sys.argv[1:9]; K=float(K);LT=int(LT);WT=int(WT);MG=float(MG); LM=LM.split('|'); rng=np.random.default_rng(4)
bpy.ops.wm.open_mainfile(filepath=f'{S}ph/{f}/{f}.blend',use_scripts=False); src=[bpy.data.objects[o] for o in objs.split(',')]; sc=bpy.data.scenes.new('b'); bpy.context.window.scene=sc
def arrays(o):
    me=o.data; me.calc_loop_triangles(); nt=len(me.loop_triangles); g=lambda a,k,n,t: (lambda q:(a.foreach_get(k,q),q)[1])(np.zeros(n,t))
    V=g(me.loop_triangles,'vertices',nt*3,np.int32).reshape(-1,3); L=g(me.loop_triangles,'loops',nt*3,np.int32); M=g(me.loop_triangles,'material_index',nt,np.int32); P=g(me.vertices,'co',len(me.vertices)*3,np.float32).reshape(-1,3)
    if me.uv_layers: U=g(me.uv_layers[0].data,'uv',len(me.loops)*2,np.float32).reshape(-1,2)
    else:
        a=next(x for x in me.attributes if x.domain=='CORNER' and x.data_type in('FLOAT_VECTOR','FLOAT2')); d=3 if a.data_type=='FLOAT_VECTOR' else 2; U=g(a.data,'vector',len(me.loops)*d,np.float32).reshape(-1,d)[:,:2]
    leafm=np.array([bool(m) and any(w in m.name for w in LM) for m in me.materials] or [False]); return P,V,U[L].reshape(-1,3,2),leafm[M]
T=[];UV=[];W=[]
for o in src:
    P,V,U,lf=arrays(o); P=P*K; n=len(P)
    if lf.any() and MG>0:
        v=V[lf]; c=connected_components(coo_matrix((np.ones(len(v)*2),(np.r_[v[:,0],v[:,1]],np.r_[v[:,1],v[:,2]])),shape=(n,n)),directed=False)[1]; ci=c[v[:,0]]; ids,inv,cnt=np.unique(ci,return_inverse=True,return_counts=True); frac=min(1,LT/len(v)); w=np.minimum(cnt,40)**.5; pr=w/w.mean()*frac; keep=rng.random(len(ids))<pr; gk=min(MG,(1/frac)**.5*.9)
        A=v[keep[inv]]; iv=inv[keep[inv]]; tp=P[A].copy(); rad=np.hypot(tp[...,0],tp[...,1])+tp[...,2]*.15; base={} ; order=np.argsort(iv,kind='stable'); 
        flat=tp.reshape(-1,3); fr=rad.reshape(-1); fi=np.repeat(iv,3); od=np.lexsort((fr,fi)); first=od[np.r_[True,fi[od][1:]!=fi[od][:-1]]]; anchor=np.zeros((len(ids),3)); anchor[fi[first]]=flat[first]; an=anchor[iv][:,None]; T.append(an+(tp-an)*gk); UV.append(U[lf][keep[inv]]); W.append(np.zeros(len(tp),bool)); print('LEAF',name,len(v),'islands',len(ids),'->',len(tp),'grow',round(gk,2))
    wd=~lf if MG>0 else np.ones(len(V),bool)
    if wd.any():
        me=bpy.data.meshes.new('w'); q=V[wd]; uq=U[wd]
        if MG>0:
            c=connected_components(coo_matrix((np.ones(len(q)*2),(np.r_[q[:,0],q[:,1]],np.r_[q[:,1],q[:,2]])),shape=(n,n)),directed=False)[1][q[:,0]]; ar=np.linalg.norm(np.cross(P[q[:,1]]-P[q[:,0]],P[q[:,2]]-P[q[:,0]]),axis=1); ids,iv0=np.unique(c,return_inverse=True); sa=np.bincount(iv0,ar); od=np.argsort(-sa); big=np.zeros(len(ids),bool); big[od[:60]]=True; k=big[iv0]; print('ISL',name,len(ids),'minz kept',P[q[k]][...,2].min().round(2),'all',P[q][...,2].min().round(2),'area kept',(sa[big].sum()/sa.sum()).round(2)); q=q[k]; uq=uq[k]
        us,iv=np.unique(q,return_inverse=True); me.from_pydata(P[us].tolist(),[],iv.reshape(-1,3).tolist()); l=me.uv_layers.new(name='uv'); l.data.foreach_set('uv',uq.reshape(-1)); ob=bpy.data.objects.new('w',me); sc.collection.objects.link(ob); 
        d=ob.modifiers.new('d','DECIMATE'); d.ratio=min(1,WT/len(q)); dg=bpy.context.evaluated_depsgraph_get(); dg.update(); m2=bpy.data.meshes.new_from_object(ob.evaluated_get(dg)); o2=bpy.data.objects.new('w2',m2); P2,V2,U2,_=arrays(o2); T.append(P2[V2]); UV.append(U2); W.append(np.ones(len(V2),bool)); print('WOOD',name,len(q),'->',len(V2))
T=np.concatenate(T).astype(np.float32);UV=np.concatenate(UV);W=np.concatenate(W); T[...,2]-=0 if MG>0 else T[...,2].min()
# baked light on final mesh
me=bpy.data.meshes.new('f'); me.from_pydata(T.reshape(-1,3).tolist(),[],np.arange(len(T)*3).reshape(-1,3).tolist()); ob=bpy.data.objects.new('f',me); sc.collection.objects.link(ob); w=bpy.data.worlds.new('w'); sc.world=w; w.light_settings.distance=3
sc.render.engine='CYCLES'; sc.render.threads_mode='FIXED'; sc.render.threads=1; sc.cycles.samples=24; sc.render.bake.target='VERTEX_COLORS'; a=me.color_attributes.new('bk','FLOAT_COLOR','CORNER'); me.color_attributes.active_color=a; ob.select_set(True); bpy.context.view_layer.objects.active=ob; bpy.ops.object.bake(type='AO'); L=np.zeros(len(T)*12,np.float32); a.data.foreach_get('color',L); L=L.reshape(-1,4)[:,0]
co=T.reshape(-1,3); uv=UV.reshape(-1,2).copy(); uv[:,1]=1-uv[:,1]; wood=np.repeat(W,3)
Q=np.concatenate([np.round(np.stack([co[:,0],co[:,2],-co[:,1]],1)*1000),np.round(uv*2048),np.round(np.clip(L,0,1)*40)[:,None]*6,wood[:,None]],1).astype(np.int32)
# share light between copies of a vertex
key=np.unique(Q[:,:5],axis=0,return_inverse=True)[1].reshape(-1); s=np.bincount(key,L); c=np.bincount(key); Q[:,5]=np.round(np.clip((s/c)[key],0,1)*40)*6
u,inv=np.unique(Q,axis=0,return_inverse=True); inv=inv.reshape(-1).astype(np.uint32)
with open(f'{S}x5/m_{name}.bin','wb') as o: o.write(np.array([len(u),len(inv)],np.uint32).tobytes()); o.write((u[:,:3]/1000).astype(np.float32).tobytes()); o.write((u[:,3:5]/2048).astype(np.float32).tobytes()); o.write(np.clip(np.stack([u[:,5],u[:,6]*255,u[:,5]*0,u[:,5]*0],1),0,255).astype(np.uint8).tobytes()); o.write(inv.tobytes())
print('OUT',name,len(u),len(inv)//3,co.min(0).round(2),co.max(0).round(2),'ao',L.mean().round(2),[i.name for i in bpy.data.images if 'diff' in i.name or 'alpha' in i.name or 'mask' in i.name])
