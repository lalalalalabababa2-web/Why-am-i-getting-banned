# flat-colour layers become vertex colour, textured ones a texture array; everything of one car goes in one file
import json,os,sys,numpy as np
from PIL import Image
src,dst=sys.argv[1],sys.argv[2]
for c in sys.argv[3:]:
    h=json.load(open(f'{src}/{c}.json')); b=open(f'{src}/{c}.bin','rb').read(); o=0; flat={}; keep=[]
    for i in range(h['layers']):
        f=f'{src}/{c}_{i}.webp'; im=np.asarray(Image.open(f).convert('RGBA'))
        if im.reshape(-1,4).std(0).max()<1.5: flat[i]=im.reshape(-1,4).mean(0).round().astype(np.uint8)
        else: keep.append(i)
    out=[]; 
    for p,nv,ni in h['parts']:
        a=nv*12; P=b[o:o+a]; o+=a; K=b[o:o+nv*4]; o+=nv*4; U=b[o:o+nv*8]; o+=nv*8; A=np.frombuffer(b,np.uint8,nv*4,o).reshape(-1,4).copy(); o+=nv*4; I=b[o:o+ni*4]; o+=ni*4
        C=np.full((nv,4),255,np.uint8); L=A[:,1].copy()
        for i,v in flat.items(): C[L==i]=v; A[L==i,1]=255
        for n,i in enumerate(keep): A[L==i,1]=n
        out+=[P,K,U,A.tobytes(),C.tobytes(),I]
    for n,i in enumerate(keep): Image.open(f'{src}/{c}_{i}.webp').save(f'{dst}/car_{c}_{n}.webp',quality=84,alpha_quality=88,exact=True)
    h['layers']=len(keep); j=json.dumps(h).encode(); j+=b' '*(-len(j)%4); open(f'{dst}/car_{c}.bin','wb').write(len(j).to_bytes(4,'little')+j+b''.join(out)); print(c,h['layers'],h['wheels'],h['r'])
