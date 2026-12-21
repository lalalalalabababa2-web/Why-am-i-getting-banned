import json,urllib.request as u,os,sys
from concurrent.futures import ThreadPoolExecutor as T
H={'User-Agent':'curl/8'}
def j(n): return json.load(u.urlopen(u.Request('https://api.polyhaven.com/files/'+n,headers=H)))
jobs=[]
def add(url,p,size=0):
    if os.path.exists(p) and os.path.getsize(p)==size: return
    jobs.append((url,p))
def get(a):
    url,p=a; os.makedirs(os.path.dirname(p),exist_ok=True)
    open(p,'wb').write(u.urlopen(u.Request(url,headers=H)).read())
for n in 'fir_tree_01 pine_tree_01 tree_small_02 fir_sapling_medium island_tree_02 fern_02 grass_medium_01 grass_medium_02 shrub_03 shrub_04 nettle_plant rock_moss_set_01 weed_plant_02'.split():
    b=j(n)['blend']['1k']['blend']; d=f'ph/{n}/'
    add(b['url'],d+n+'.blend',b['size'])
    for k,v in b['include'].items(): add(v['url'],d+k,v['size'])
for n in 'asphalt_02 asphalt_04 worn_asphalt tarred_gravel forest_ground_04 forest_leaves_02 leafy_grass sparse_grass gravel_road aerial_grass_rock'.split():
    g=j(n)
    for m,o in (('Diffuse','d'),('nor_gl','n'),('Rough','r')):
        if m in g: v=g[m]['1k']['jpg']; add(v['url'],f'ph/tex/{n}_{o}.jpg',v['size'])
for n in 'kloofendal_overcast_puresky overcast_soil_puresky kloppenheim_07_puresky misty_pines niederwihl_forest'.split():
    v=j(n)['hdri']['2k']['hdr']; add(v['url'],f'ph/hdr/{n}.hdr',v['size'])
list(T(12).map(get,jobs)); print(len(jobs))
