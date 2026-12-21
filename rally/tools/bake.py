# bake.py <job>: path-traces one scanned plant to an RGBA sprite, overcast light
import bpy,sys,math,random,os
from mathutils import Vector
S=os.path.dirname(os.path.abspath(__file__))+'/'
J={ # file, objects, rotation, W m, H m, px
'fir_a':('fir_tree_01',['fir_tree_01_a_LOD0'],0,9.6,19.2,512,1024),
'fir_b':('fir_tree_01',['fir_tree_01_b_LOD0'],1.2,7.2,14.4,512,1024),
'fir_c':('fir_tree_01',['fir_tree_01_c_LOD0'],2.1,7.4,14.8,512,1024),
'fir_a2':('fir_tree_01',['fir_tree_01_a_LOD0'],2.0,9.6,19.2,512,1024),
'pine_a':('pine_tree_01',['pine_tree_01_a_LOD1'],0.4,10.4,20.8,512,1024),
'pine_b':('pine_tree_01',['pine_tree_01_b_LOD1'],1.0,7.6,15.2,512,1024),
'sap_a':('fir_sapling_medium',['fir_sapling_medium_a_LOD0'],0.3,5.6,9.0,512,1024),
'sap_b':('fir_sapling_medium',['fir_sapling_medium_b_LOD0'],0.9,4.6,8.0,512,1024),
'leaf_a':('tree_small_02',['tree_small_02_LOD0'],0.2,4.8,4.8,512,512),
'leaf_b':('tree_small_02',['tree_small_02_LOD0'],1.9,6,6,512,512),
'bush':('island_tree_02',['island_tree_02_LOD0'],0.7,6,4.5,512,512),
'grass_a':('grass_medium_01',['geonodes_large_a_LOD0','geonodes_large_b_LOD0','geonodes_large_c_LOD0','geonodes_mid_a_LOD0'],90,1.2,.5,512,512),
'grass_b':('grass_medium_02',['_c','_d','_e'],70,1.5,.75,512,512),
'fern':('fern_02',['_a','_b','_c','_d'],7,2.4,.8,512,512),
'weed':('shrub_03',['a_LOD0','b_LOD0','c_LOD0','d_LOD0'],60,1.4,.7,512,512),
'weed2':('shrub_04',['a_LOD0','b_LOD0','c_LOD0','d_LOD0'],80,1.1,.5,512,512),
'rock':('rock_moss_set_01',['rock05'],0.3,3.4,1.5,512,512),
}
name=sys.argv[1]; f,objs,rot,W,H,px,py=J[name]
bpy.ops.wm.open_mainfile(filepath=f'{S}ph/{f}/{f}.blend',use_scripts=False)
D=bpy.data
srcs=[o for o in D.objects if o.type=='MESH' and any(o.name.endswith(k) for k in objs)]
assert srcs,name
sc=D.scenes.new('b'); bpy.context.window.scene=sc
if len(srcs)==1:
    o=srcs[0].copy(); sc.collection.objects.link(o); o.parent=None; o.location=(0,0,0); o.rotation_mode='XYZ'; o.rotation_euler=(0,0,rot); o.scale=(1,1,1); o.hide_render=False
else:
    random.seed(4)
    for i in range(rot):
        o=random.choice(srcs).copy(); sc.collection.objects.link(o); o.parent=None; o.hide_render=False; o.rotation_mode='XYZ'
        r=random.gauss(0,.23)*W; r=max(-.36*W,min(.36*W,r)); s=(1.25-abs(r)/W*1.6)*random.uniform(.8,1.25)*(1.35 if 'grass' in name or 'weed' in name else 1.25)
        o.location=(r,random.uniform(-.3,.3)*W,0 if i%2 else -.01); o.rotation_euler=(random.uniform(-.15,.15),random.uniform(-.15,.15),random.uniform(0,6.28)); o.scale=(s,s,s)
w=D.worlds.new('w'); sc.world=w; w.use_nodes=True; nt=w.node_tree
bg=nt.nodes.get('Background') or nt.nodes.new('ShaderNodeBackground'); out=nt.nodes.get('World Output') or nt.nodes.new('ShaderNodeOutputWorld')
nt.links.new(bg.outputs[0],out.inputs[0])
e=nt.nodes.new('ShaderNodeTexEnvironment'); e.image=D.images.load(S+'ph/hdr/kloofendal_overcast_puresky.hdr'); nt.links.new(e.outputs[0],bg.inputs[0]); bg.inputs[1].default_value=1.0
bpy.ops.mesh.primitive_plane_add(size=80); g=bpy.context.object; g.visible_camera=False
m=D.materials.new('g'); m.use_nodes=True; m.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value=(.035,.045,.02,1); g.data.materials.append(m)
c=D.cameras.new('c'); c.type='ORTHO'; c.ortho_scale=max(W,H); co=D.objects.new('c',c); sc.collection.objects.link(co); sc.camera=co
el=.05 if H>2.6 else .16
co.location=(0,-40*math.cos(el),H/2+40*math.sin(el)); co.rotation_euler=(math.pi/2-el,0,0)
r=sc.render; r.engine='CYCLES'; r.resolution_x=px; r.resolution_y=py; r.resolution_percentage=100; r.film_transparent=True
# non-square metres per cell are stretched back in the game
if W/H!=px/py:
    a=(W/H)/(px/py)
    if a>1: r.pixel_aspect_x=a; r.pixel_aspect_y=1
    else: r.pixel_aspect_y=1/a; r.pixel_aspect_x=1
    c.sensor_fit='HORIZONTAL' if W>=H else 'VERTICAL'
r.image_settings.file_format='PNG'; r.image_settings.color_mode='RGBA'; sc.view_settings.view_transform='Standard'
cy=sc.cycles; cy.samples=int(os.environ.get('SPP','48')); cy.use_adaptive_sampling=True; cy.adaptive_threshold=.04; cy.use_denoising=False; cy.max_bounces=5; cy.transparent_max_bounces=24; cy.pixel_filter_type='BLACKMAN_HARRIS'; cy.filter_width=1.2
r.threads_mode='FIXED'; r.threads=2
r.filepath=f'{S}bake/{name}.png'; bpy.ops.render.render(write_still=True)
