# sprites -> atlases (colour bled under the alpha so mips have no halos), textures and sky -> game sizes
import numpy as np,bpy
from PIL import Image
from scipy import ndimage as nd
O='../assets/'
def cell(n,w,h,pad=6):
    a=np.array(Image.open(f'bake/{n}.png').convert('RGBA').resize((w,h),Image.LANCZOS)).astype(np.float32)
    al=a[...,3]; al[:pad]=0; al[:,:pad]=0; al[:,-pad:]=0
    idx=nd.distance_transform_edt(al<150,return_distances=False,return_indices=True); c=a[...,:3][idx[0],idx[1]]
    print(n,'alpha cover %.2f'%(al>127).mean(),'mean',c[al>127].mean(0).round()); return np.dstack([c,al]).clip(0,255).astype(np.uint8)
def atlas(names,w,h,f,q):
    A=np.zeros((h*2,w*4,4),np.uint8)
    for i,n in enumerate(names): A[(i//4)*h:(i//4+1)*h,(i%4)*w:(i%4+1)*w]=cell(n,w,h)
    Image.fromarray(A).save(O+f,quality=q,alpha_quality=88,exact=True,method=5); return A
A=atlas(['fir_a','fir_b','fir_c','fir_a2','pine_a','pine_b','sap_a','sap_b'],512,1024,'trees.webp',84)
B=atlas(['grass_a','grass_b','fern','weed','leaf_a','leaf_b','bush','rock'],512,512,'low.webp',84)
P=Image.new('RGB',(2048,1500),(170,176,180)); a=Image.fromarray(A).resize((1024,1024)); b=Image.fromarray(B).resize((1024,512)); P.paste(a,(0,0),a); P.paste(b,(1024,0),b); P.crop((0,0,2048,1024)).save('atl.jpg')
T='ph/tex/'
for s,d in(('asphalt_02','tar'),('forest_ground_04','gravel'),('leafy_grass','grass'),('forest_leaves_02','floor')):
    Image.open(T+s+'_d.jpg').convert('RGB').save(O+d+'_d.jpg',quality=82)
    if d in('tar','gravel'): Image.open(T+s+'_n.jpg').convert('RGB').save(O+d+'_n.jpg',quality=84)
i=bpy.data.images.load(''+__import__('os').getcwd()+'/ph/hdr/kloofendal_overcast_puresky.hdr'); h=np.array(i.pixels[:],np.float32).reshape(1024,2048,4)[::-1][:522,:,:3]; print('sky',h.shape,h.min(),np.median(h),h.max())
h=h/np.median(h)*.42; Image.fromarray((np.clip(h/(1+h*.35)*1.15,0,1)**(1/2.2)*255).astype(np.uint8)).save(O+'sky.jpg',quality=88)
