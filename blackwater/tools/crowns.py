# clus.py <name> <blend> <leafobj> <woodobj> <scale> <clusters> <wood tris> <leaf tex base> : full crowns from baked leaf clusters
import bpy,sys,os,math,numpy as np
S='/tmp/claude-0/s/791583120294/scratchpad/'; exec(open(S+'plant.py').read().split("T=[];UV=[];W=[]")[0].split("name,f,objs")[0]); name,f,lo,wo,K,NC,WT,tb=sys.argv[1:9]; K=float(K);NC=int(NC);WT=int(WT); LM=['leaves']; rng=np.random.default_rng(7)
bpy.ops.wm.open_mainfile(filepath=f'{S}ph/{f}/{f}.blend',use_scripts=False); src=bpy.data.objects[lo]; wsrc=bpy.data.objects[wo]; sc=bpy.data.scenes.new('b'); bpy.context.window.scene=sc
exec("def arrays(o):"+open(S+'plant.py').read().split("def arrays(o):")[1].split("T=[];UV=[]")[0])
P,V,U,lf=arrays(src); V=V[lf];U=U[lf]; C=P[V].mean(1); pick=C[rng.choice(len(C),6000)]; ce=pick[rng.choice(6000,NC,replace=False)].copy()
for _ in range(14):
    a=np.argmin(((pick[:,None]-ce[None])**2).sum(-1),1)
    for k in range(NC):
        if (a==k).any(): ce[k]=pick[a==k].mean(0)
lab=np.concatenate([np.argmin(((c[:,None]-ce[None])**2).sum(-1),1) for c in np.array_split(C,40)]); cnt=np.bincount(lab,minlength=NC); rad=np.array([np.percentile(np.linalg.norm(C[lab==k]-ce[k],axis=1),88) if cnt[k]>5 else 0 for k in range(NC)]); mr=np.median(rad); print('CL',name,'med r',mr.round(2),'cnt',np.median(cnt))
# four typical clusters photographed square on
T=S+f'ph/{f}/textures/{tb}'; m=bpy.data.materials.new('m'); m.use_nodes=True; nt=m.node_tree; nt.nodes.clear(); ou=nt.nodes.new('ShaderNodeOutputMaterial'); mx=nt.nodes.new('ShaderNodeMixShader'); em=nt.nodes.new('ShaderNodeEmission'); tr=nt.nodes.new('ShaderNodeBsdfTransparent'); t1=nt.nodes.new('ShaderNodeTexImage'); t1.image=bpy.data.images.load(T+'_diff_1k.png'); t2=nt.nodes.new('ShaderNodeTexImage'); t2.image=bpy.data.images.load(T+'_alpha_1k.png'); t2.image.colorspace_settings.name='Non-Color'; nt.links.new(t1.outputs[0],em.inputs[0]); nt.links.new(t2.outputs[0],mx.inputs[0]); nt.links.new(tr.outputs[0],mx.inputs[1]); nt.links.new(em.outputs[0],mx.inputs[2]); nt.links.new(mx.outputs[0],ou.inputs[0])
sc.render.engine='CYCLES'; sc.cycles.samples=24; sc.cycles.transparent_max_bounces=24; sc.render.threads_mode='FIXED'; sc.render.threads=2; sc.render.film_transparent=True; sc.render.resolution_x=sc.render.resolution_y=512; sc.view_settings.view_transform='Standard'; w=bpy.data.worlds.new('w'); sc.world=w; cam=bpy.data.objects.new('c',bpy.data.cameras.new('c')); cam.data.type='ORTHO'; cam.data.ortho_scale=2.3; sc.collection.objects.link(cam); sc.camera=cam
good=np.argsort(np.abs(rad-mr)-cnt*1e-6)[:24]; good=good[np.argsort(-cnt[good])][:4]
for i,k in enumerate(good):
    q=V[lab==k]; uq=U[lab==k]
    if len(q)>30000: s=rng.random(len(q))<30000/len(q); q=q[s];uq=uq[s]
    X=(P[q].reshape(-1,3)-ce[k])/rad[k]; me=bpy.data.meshes.new('q'); me.from_pydata(X.tolist(),[],np.arange(len(X)).reshape(-1,3).tolist()); l=me.uv_layers.new(name='uv'); l.data.foreach_set('uv',uq.reshape(-1)); me.materials.append(m); ob=bpy.data.objects.new('q',me); sc.collection.objects.link(ob); d=[(0,-6,0),(6,0,0),(0,-6,0),(6,0,0)][i]; cam.location=d; cam.rotation_euler=(math.pi/2,0,0 if d[1] else math.pi/2); sc.render.filepath=S+f'x5/_c_{name}{i}.png'; bpy.ops.render.render(write_still=True); bpy.data.objects.remove(ob)
from PIL import Image,ImageFilter
A=Image.new('RGBA',(1024,1024))
for i in range(4): A.paste(Image.open(S+f'x5/_c_{name}{i}.png').convert('RGBA'),(i%2*512,i//2*512))
a=np.asarray(A,np.float32)/255; al=a[...,3:]; col=a[...,:3]*(al>.05); wg=(al>.05).astype(np.float32); out=col.copy(); g=wg.copy() # bleed colour under the transparent parts
for r in (2,4,8,16,32):
    b=np.asarray(Image.fromarray((col*255).astype(np.uint8)).filter(ImageFilter.BoxBlur(r)),np.float32)/255; bw=np.asarray(Image.fromarray((wg[...,0]*255).astype(np.uint8)).filter(ImageFilter.BoxBlur(r)),np.float32)[...,None]/255; h=(g<.5)&(bw>.01); out=np.where(h,b/np.maximum(bw,.01),out); g=np.where(h,1,g)
Image.fromarray((np.clip(np.dstack([out,al]),0,1)*255).astype(np.uint8)).save(S+f'x5/lf_{name}.webp',quality=86,alpha_quality=92,exact=True)
P=P*K;ce=ce*K;rad=rad*K; TT=[];UV=[];W=[];LL=[]; mid=ce.mean(0); ext=np.abs(ce-mid).max(0)+.1
for k in range(NC):
    if cnt[k]<cnt.max()*.03: continue
    for j in range(3):
        z=rng.normal(size=3); z[2]*=.7; z/=np.linalg.norm(z); x=np.cross([0,0,1.],z); x/=np.linalg.norm(x)+1e-6; y=np.cross(z,x); r=rad[k]*1.28; c=ce[k]+rng.normal(size=3)*rad[k]*.16; t=rng.integers(4); fx=rng.integers(2); q=[c-x*r-y*r,c+x*r-y*r,c+x*r+y*r,c-x*r+y*r]; u=[(0,0),(1,0),(1,1),(0,1)]; u=[((1-a if fx else a)*.5+(t%2)*.5,(b*.5)+(.5 if t<2 else 0)) for a,b in u]
        for tri in ((0,1,2),(0,2,3)): TT.append([q[i] for i in tri]); UV.append([u[i] for i in tri]); W.append(False); LL.append([np.clip(.30+.75*np.linalg.norm((q[i]-mid)/ext)*.8+.22*(q[i][2]-mid[2])/ext[2],.15,1) for i in tri])
Pw,Vw,Uw,lw=arrays(wsrc); Vw=Vw[~lw];Uw=Uw[~lw]; me=bpy.data.meshes.new('w'); me.from_pydata((Pw*K).tolist(),[],Vw.tolist()); l=me.uv_layers.new(name='uv'); l.data.foreach_set('uv',Uw.reshape(-1)); ob=bpy.data.objects.new('w',me); sc.collection.objects.link(ob); d=ob.modifiers.new('d','DECIMATE'); d.ratio=min(1,WT/len(Vw)); dg=bpy.context.evaluated_depsgraph_get(); dg.update(); m2=bpy.data.meshes.new_from_object(ob.evaluated_get(dg)); o2=bpy.data.objects.new('w2',m2); P2,V2,U2,_=arrays(o2)
T=np.concatenate([np.array(TT),P2[V2]]).astype(np.float32); UV=np.concatenate([np.array(UV),U2]); W=np.r_[np.array(W),np.ones(len(V2),bool)]; L=np.concatenate([np.array(LL),np.clip(.85-.5*P2[V2][...,2]/T[...,2].max(),.2,1)]).reshape(-1)
co=T.reshape(-1,3); uv=UV.reshape(-1,2).copy(); uv[:,1]=1-uv[:,1]; wood=np.repeat(W,3); Q=np.concatenate([np.round(np.stack([co[:,0],co[:,2],-co[:,1]],1)*1000),np.round(uv*2048),np.round(L*40)[:,None]*6,wood[:,None]],1).astype(np.int32); u,inv=np.unique(Q,axis=0,return_inverse=True); inv=inv.reshape(-1).astype(np.uint32)
with open(f'{S}x5/m_{name}.bin','wb') as o: o.write(np.array([len(u),len(inv)],np.uint32).tobytes()); o.write((u[:,:3]/1000).astype(np.float32).tobytes()); o.write((u[:,3:5]/2048).astype(np.float32).tobytes()); o.write(np.clip(np.stack([u[:,5],u[:,6]*255,u[:,5]*0,u[:,5]*0],1),0,255).astype(np.uint8).tobytes()); o.write(inv.tobytes())
print('OUT',name,len(u),len(inv)//3,'wood',int(W.sum()),co.min(0).round(2),co.max(0).round(2))
