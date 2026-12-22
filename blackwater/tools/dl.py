import json,urllib.request as u,os
from concurrent.futures import ThreadPoolExecutor as T
H={'User-Agent':'curl/8'}
def j(n): return json.load(u.urlopen(u.Request('https://api.polyhaven.com/files/'+n,headers=H),timeout=30))
jobs=[]
def add(url,p,size=0):
    if os.path.exists(p) and os.path.getsize(p)==size: return
    jobs.append((url,p))
def get(a):
    url,p=a; os.makedirs(os.path.dirname(p),exist_ok=True)
    for _ in range(3):
        try: open(p,'wb').write(u.urlopen(u.Request(url,headers=H),timeout=60).read()); return
        except Exception as e: err=e
    print('FAIL',p,err)
M='quiver_tree_01 quiver_tree_02 island_tree_01 island_tree_03 jacaranda_tree searsia_burchellii searsia_lucida pine_sapling_medium namaqualand_boulder_02 namaqualand_boulder_03 namaqualand_boulder_04 namaqualand_boulder_05 namaqualand_boulder_06 boulder_01 rock_07 rock_09 dead_tree_trunk_02 shrub_01 shrub_02 dry_branches_medium_01 bark_debris_01 wild_rooibos_bush'.split()
def model(n):
    try:
        b=j(n)['blend']['1k']['blend']; d=f'ph/{n}/'; add(b['url'],d+n+'.blend',b['size'])
        for k,v in b['include'].items(): add(v['url'],d+k,v['size'])
    except Exception as e: print('ERR',n,e)
X='red_sand rocky_terrain_02 rock_face_03 rock_face cliff_side snow_02 snow_field_aerial asphalt_snow snow_03 mossy_rock forest_leaves_02 withered_grass dirt_aerial_03 rocky_trail asphalt_02 worn_asphalt gravel_ground_01 sandy_gravel aerial_rocks_02 leafy_grass sparse_grass forest_ground_04 forrest_ground_01 red_laterite_soil_stones brown_mud_leaves_01 brown_mud asphalt_track dry_ground_rocks coast_sand_01 aerial_beach_01 large_sandstone_blocks rock_wall_08 grass_path_2 gravel_road'.split()
def tex(n):
    try:
        g=j(n)
        for m,o in (('Diffuse','d'),('nor_gl','n'),('Rough','r'),('Displacement','h')):
            if m in g: v=g[m]['1k']['jpg']; add(v['url'],f'ph/tex/{n}_{o}.jpg',v['size'])
    except Exception as e: print('ERR',n,e)
with T(12) as p: list(p.map(model,M)); list(p.map(tex,X))
print('jobs',len(jobs))
with T(16) as p: list(p.map(get,jobs))
