import numpy as np,json,shutil
from PIL import Image
S='ck/';O='../assets/ck_'
m=json.load(open(S+'meta.json')); m['scale']={}
for k in('static','wheel','armR','armL','wiper'):
    a=np.load(S+k+'.npy').astype(np.float32); s=float(np.percentile(a[a>0],99.7)); m['scale'][k]=s
    x=np.clip(a/s,0,1); x=np.where(x<.0031308,x*12.92,1.055*x**(1/2.4)-.055); Image.fromarray((x*255+.5).astype(np.uint8)).save(O+k+'.jpg',quality=90,subsampling=0); shutil.copy(S+k+'.bin',O+k+'.bin'); print(k,a.shape,s)
shutil.copy(S+'screen.bin',O+'screen.bin'); json.dump(m,open(O+'meta.json','w'))
