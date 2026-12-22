# weed.py <assets>: simplifying the firs flattened some twigs into wide sheets that show the bark strip of the twig picture. Take those out.
import numpy as np,struct,sys
for f in('fira','firb','firc','sap'):
    n=f'{sys.argv[1]}/m_{f}.bin'; b=open(n,'rb').read(); nv,ni=struct.unpack('<2I',b[:8]); o=8; P=np.frombuffer(b,'<f4',nv*3,o).reshape(-1,3); o+=nv*12; U=np.frombuffer(b,'<f4',nv*2,o).reshape(-1,2); o+=nv*8; L=np.frombuffer(b,'u1',nv*4,o).reshape(-1,4); o+=nv*4; I=np.frombuffer(b,'<u4',ni,o).reshape(-1,3); tail=b[o+ni*4:]
    w=np.random.default_rng(0).dirichlet([1,1,1],80); u=np.einsum('sk,tk->ts',w,U[I][...,0])*2%1; bark=(u<.17).mean(1); a,c,d=P[I[:,0]],P[I[:,1]],P[I[:,2]]; ar=np.linalg.norm(np.cross(c-a,d-a),axis=1)/2; e=np.maximum.reduce([np.linalg.norm(c-a,axis=1),np.linalg.norm(d-c,axis=1),np.linalg.norm(a-d,axis=1)]); wide=2*ar/np.maximum(e,1e-6)
    bad=(L[I[:,0],1]<128)&(bark>.12)&(wide>.035); print(f,len(I),'dropped',bad.sum(),'area',round(float(ar[bad].sum()/ar[L[I[:,0],1]<128].sum()),3))
    I=I[~bad]; open(n,'wb').write(struct.pack('<2I',nv,I.size)+b[8:o]+I.astype('<u4').tobytes()+tail)
