# pack.py <scratch> <rally assets> <out>: textures to webp layers, plants and rocks with the trunk and crown measured from their own mesh
import sys,os,numpy as np
from concurrent.futures import ProcessPoolExecutor as X
from PIL import Image
S,O,D=sys.argv[1:4]
G={'forest':['tarred_gravel','rocky_trail','rocky_terrain_02','brown_mud_leaves_01','mossy_rock','brown_mud'],'autumn':['gravel_ground_01','grass_path_2','leafy_grass','forest_leaves_02','mossy_rock','brown_mud'],'alpine':['asphalt_snow','snow_02','snow_02','snow_field_aerial','rock_face_03','brown_mud'],'desert':['rocky_trail','dry_ground_rocks','red_sand','dirt_aerial_03','cliff_side','red_laterite_soil_stones'],'arena':['asphalt_02','grass_path_2','forrest_ground_01','leafy_grass','mossy_rock','asphalt_04']}
def im(p,m='RGB',s=1024): return Image.open(p).convert(m).resize((s,s),Image.LANCZOS)
def ground(n):
    p=f'{S}/ph/tex/{n}_'; a=np.asarray(im(p+'d.jpg')); h=np.asarray(im(p+'h.jpg','L')) if os.path.exists(p+'h.jpg') else a.mean(2).astype(np.uint8); h=h.astype(np.float32); lo,hi=np.percentile(h,[1,99]); h=np.clip((h-lo)/max(hi-lo,1)*255,1,255).astype(np.uint8)
    Image.fromarray(np.dstack([a,h])).save(f'{D}/g_{n}.webp',quality=80,alpha_quality=80,exact=True); q=np.asarray(im(p+'n.jpg')).copy(); q[...,2]=np.asarray(im(p+'r.jpg','L')) if os.path.exists(p+'r.jpg') else 200; Image.fromarray(q).save(f'{D}/g_{n}_n.webp',quality=82); return n
def tex(a):
    out,d,al=a; c=np.asarray(im(d)); A=np.asarray(im(al,'L')) if al else np.full((1024,1024),255,np.uint8); c=c.astype(np.float32)
    if al: # colour bleeds outwards so mip levels keep no dark rim
        from PIL import ImageFilter
        w=(A>60).astype(np.float32); o=c.copy(); g=w.copy()
        for r in (2,5,12,30,70):
            b=np.asarray(Image.fromarray((c*w[...,None]).astype(np.uint8)).filter(ImageFilter.BoxBlur(r)),np.float32); bw=np.asarray(Image.fromarray((w*255).astype(np.uint8)).filter(ImageFilter.BoxBlur(r)),np.float32)/255; h=(g<.5)&(bw>.02); o[h]=(b/np.maximum(bw,.02)[...,None])[h]; g[h]=1
        c=o
    Image.fromarray(np.dstack([np.clip(c,0,255).astype(np.uint8),A])).save(f'{D}/t_{out}.webp',quality=84,alpha_quality=92,exact=True); return out
def mesh(a):
    out,src,rock=a; b=open(src,'rb').read(); nv,ni=np.frombuffer(b,np.uint32,2); P=np.frombuffer(b,np.float32,nv*3,8).reshape(-1,3); L=np.frombuffer(b,np.uint8,nv*4,8+nv*20).reshape(-1,4); h=P[:,1].max(); tr=[];cr=[]
    if not rock:
        w=P[L[:,1]>128]; f=P[L[:,1]<128]; f=f if len(f) else P; mid=np.median(w[(w[:,1]>.1)&(w[:,1]<max(.8,h*.12))][:,[0,2]],0)
        for t in (0,.03,.07,.12,.2,.3,.42,.55,.7,.85,1):
            y=t*h; q=w[abs(w[:,1]-y)<max(.12,h*.05)]; r=np.hypot(*(q[:,[0,2]]-mid).T) if len(q) else np.array([.02]); lim=tr[-1][1]*1.15 if tr else .8; r=r[r<lim]; rr=float(np.percentile(r,70)) if len(r)>3 else (tr[-1][1]*.8 if tr else .1); tr.append((t,max(rr,.012)))
            q=f[abs(f[:,1]-y)<h*.06]; cr.append((t,float(np.percentile(np.hypot(q[:,0],q[:,2]),80)) if len(q)>8 else 0.))
    e=[h,len(tr)]+[x for p in tr for x in p]+[len(cr)]+[x for p in cr for x in p]; open(f'{D}/m_{out}.bin','wb').write(b+np.array(e,np.float32).tobytes()); return out,int(ni//3),round(float(h),2),[round(r,3) for t,r in tr[:6]],[round(r,1) for t,r in cr]
def rock(a):
    out,d,n,ro=a; Image.fromarray(np.asarray(im(d))).save(f'{D}/t_{out}.webp',quality=84); return out
H=S+'/ph/'; t=lambda m,x:f'{H}{m}/textures/{m}_{x}'
if __name__=='__main__':
    with X(4) as p:
        J=[p.submit(ground,n) for n in sorted({x for v in G.values() for x in v})]+[p.submit(tex,a) for a in (('twigs',O+'/twigs.webp',None),('bark',O+'/bark.jpg',None),('jbark',t('jacaranda_tree','trunk_diff_1k.png'),None),('ibark',t('island_tree_01','diff_1k.jpg'),None),('sear',t('searsia_burchellii','diff_1k.jpg'),t('searsia_burchellii','alpha_1k.png')),('q1l',t('quiver_tree_01','leaf_diff_1k.png'),None),('q1t',t('quiver_tree_01','trunk_diff_1k.png'),None),('q2',t('quiver_tree_02','diff_1k.jpg'),None),('shrub',t('shrub_02','diff_1k.jpg'),t('shrub_02','alpha_1k.png')),('moss',t('rock_moss_set_01','diff_1k.jpg'),None),('bould',t('boulder_01','diff_1k.jpg'),None),('rock2',t('namaqualand_boulder_02','diff_1k.jpg'),None),('rock3',t('namaqualand_boulder_03','diff_1k.jpg'),None),('rock4',t('namaqualand_boulder_04','diff_1k.jpg'),None))]
        J+=[p.submit(mesh,a) for a in [(o,f'{O}/t_{s}.bin',0) for o,s in (('fira','fir_a'),('firb','fir_b'),('firc','fir_c'),('sap','sap_a'))]+[(o,f'{S}/x5/m_{o}.bin',0) for o in ('jaca','isla','sear','quiv1','quiv2','shrub')]+[(o,f'{S}/x5/m_{o}.bin',1) for o in ('moss1','moss4','bould','rock2','rock3','rock4')]]
        for j in J:
            r=j.result()
            if isinstance(r,tuple): print(*r)
    a=Image.open(O+'/twigs.webp'); print('twigs',a.mode,a.size)
    if a.mode=='RGBA': a.resize((1024,1024),Image.LANCZOS).save(D+'/t_twigs.webp',quality=86,alpha_quality=92,exact=True)
    Image.open(S+'/x5/lf_isla.png').save(D+'/t_lfisla.webp',quality=84,alpha_quality=92,exact=True)
