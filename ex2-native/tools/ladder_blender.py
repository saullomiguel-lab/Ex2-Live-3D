import bpy, bmesh, mathutils, math, sys, numpy as np
from mathutils import Vector
A="C:/Users/Saullo Miguel/Desktop/Ex2 Live 3D/ex2-native/app/src/main/assets/"
OUT=sys.argv[sys.argv.index("--")+1]
EXPORT = "--export" in sys.argv
RACK = "--norack" not in sys.argv
BLEND = sys.argv[sys.argv.index("--blend")+1] if "--blend" in sys.argv else None
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=A+"car.glb")
car=[o for o in bpy.context.scene.objects]
for o in car:
    if o.type=='MESH' and max(o.dimensions)>5: o.hide_render=True
bpy.context.view_layer.update()
dg=bpy.context.evaluated_depsgraph_get(); sc=bpy.context.scene
def roof(x,y):
    h,l,*_=sc.ray_cast(dg,(x,y,5),(0,0,-1)); return l.z if h else 0
ys=[i*0.05 for i in range(-30,33)]
prof=[(y,roof(0,y)) for y in ys]
top=[y for y,z in prof if z>1.42]
r0,r1=min(top),max(top)
print("ROOF y",round(r0,2),round(r1,2),"zmax",round(max(z for y,z in prof),3))

# ---------- materiais ----------
def mat(n,c,met=0,rough=.5):
    m=bpy.data.materials.new(n); m.use_nodes=True
    b=m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value=(*c,1); b.inputs["Metallic"].default_value=met; b.inputs["Roughness"].default_value=rough
    m.diffuse_color=(*c,1); m.metallic=met; m.roughness=rough; return m
ORANGE=mat("LadderOrange",(0.80,0.17,0.03),0,.45)
ALU=mat("LadderAlu",(0.80,0.80,0.82),1,.3)
BLACK=mat("RackBlack",(0.02,0.02,0.02),.3,.55)
YEL=mat("LadderLabel",(0.95,0.75,0.02),0,.5)
STRAP=mat("Strap",(0.55,0.04,0.03),0,.8)
parts=[]
def box(c,s,m,rot=None):
    bpy.ops.mesh.primitive_cube_add(size=1,location=c); o=bpy.context.object
    o.scale=s
    if rot: o.rotation_euler=rot
    o.data.materials.append(m); parts.append(o); return o
def cyl(c,r,d,m,axis='X',v=10):
    bpy.ops.mesh.primitive_cylinder_add(vertices=v,radius=r,depth=d,location=c); o=bpy.context.object
    if axis=='X': o.rotation_euler=(0,math.pi/2,0)
    elif axis=='Y': o.rotation_euler=(math.pi/2,0,0)
    o.data.materials.append(m); parts.append(o); return o

# ---------- rack ----------
FX=0.27                      # pés sobre o teto
bars=[r0+0.22, r1-0.22]
RZ={(s,y):roof(s*FX,y) for y in bars for s in (-1,1)}
H=max(max(RZ.values()),max(roof(0,y) for y in bars))+0.05   # topo da travessa
T=0.026
if RACK:
    for y in bars:
        box((0,y,H-T/2),(0.64,T,T),BLACK)                  # travessa
        for s in (-1,1):
            z=RZ[(s,y)]
            box((s*FX,y,(z+H-T)/2),(0.028,0.04,H-T-z+0.004),BLACK)   # pé
            box((s*FX,y,z+0.004),(0.06,0.07,0.010),BLACK)          # sapata de borracha
            # batente inclinado (como na foto)
            up=box((s*0.31,y,H+0.03),(0.022,0.022,0.08),BLACK); up.rotation_euler=(0,-s*0.18,0)
    # longarinas laterais no alto dos batentes
    L=bars[1]-bars[0]
    for s in (-1,1):
        box((s*0.31,(bars[0]+bars[1])/2,H-T/2),(0.022,L+0.02,0.022),BLACK)
    
# ---------- escada (2 seções) ----------
LEN=2.45; yc=(r0+r1)/2-0.08
def section(w,z0,yoff,length,rail_h=0.075,rail_w=0.028,label=False):
    ya,yb=yc+yoff-length/2,yc+yoff+length/2
    for s in (-1,1):
        x=s*(w/2-rail_w/2)
        box((x,(ya+yb)/2,z0+rail_h/2),(rail_w,length,rail_h),ORANGE)
        for yy in (ya+0.03,yb-0.03):
            box((x,yy,z0+rail_h/2),(rail_w+0.008,0.06,rail_h+0.008),BLACK)   # ponteiras
        if label: box((x+s*(rail_w/2+0.001),ya+0.75,z0+rail_h/2),(0.002,0.16,0.035),YEL)
    n=int((length-0.2)/0.30)+1; st=(length-0.2)/(n-1)
    for i in range(n):
        y=ya+0.1+i*st
        cyl((0,y,z0+rail_h/2),0.016,w-rail_w,ALU,'X')
        for s in (-1,1):   # rebites
            cyl((s*(w/2+0.001),y,z0+rail_h/2),0.022,0.006,ALU,'X',8)
    return ya,yb
zb=H+0.002
ya,yb=section(0.46,zb,0,LEN,label=True)            # base
yfa,yfb=section(0.40,zb+0.075,-0.25,LEN-0.15)      # seção de cima, deslocada p/ trás
# trava e polia da extensão
for s in (-1,1):
    box((s*0.17,yfa+0.6,zb+0.155),(0.05,0.07,0.03),ALU)
cyl((0,yfb-0.08,zb+0.17),0.03,0.06,BLACK,'X')
# corda
cyl((0.12,(yfa+yfb)/2,zb+0.153),0.004,LEN-0.6,ALU,'Y',6)
# cintas amarrando a escada em cada travessa
if RACK:
    for y in bars:
        zt=zb+0.152
        box((0,y,zt+0.002),(0.50,0.035,0.004),STRAP)
        for s in (-1,1):
            box((s*0.252,y,(H+zt)/2),(0.004,0.035,zt-H+0.01),STRAP)
    
# junta tudo
bpy.ops.object.select_all(action='DESELECT')
for o in parts: o.select_set(True)
bpy.context.view_layer.objects.active=parts[0]
bpy.ops.object.join(); lad=bpy.context.object; lad.name="RoofLadder"
bpy.ops.object.transform_apply(location=False,rotation=True,scale=True)
bpy.ops.object.shade_flat()
print("LADDER tris",sum(len(p.vertices)-2 for p in lad.data.polygons),"bbox",[tuple(round(v,3) for v in lad.matrix_world@Vector(c)) for c in (lad.bound_box[0],lad.bound_box[6])])

if BLEND:
    lad.name="Ladder"; bpy.ops.wm.save_as_mainfile(filepath=BLEND); print("BLEND ok"); sys.exit(0)

if EXPORT:
    bpy.ops.object.select_all(action='DESELECT'); lad.select_set(True)
    bpy.ops.export_scene.gltf(filepath=A+"ladder.glb",use_selection=True,export_format='GLB',export_apply=True)
    print("EXPORTED")

# ---------- prévias ----------
sc.render.engine='BLENDER_WORKBENCH'
sh=sc.display.shading; sh.light='STUDIO'; sh.color_type='MATERIAL'; sh.show_shadows=True; sh.show_cavity=True
sc.display.shading.background_type='VIEWPORT' if hasattr(sh,'background_type') else None
sc.world=bpy.data.worlds.new("w"); sc.world.color=(0.85,0.87,0.9)
sc.render.resolution_x=800; sc.render.resolution_y=520
sc.render.film_transparent=False
tgt=bpy.data.objects.new("t",None); sc.collection.objects.link(tgt); tgt.location=(0,yc,1.2)
cam=bpy.data.objects.new("c",bpy.data.cameras.new("c")); sc.collection.objects.link(cam); sc.camera=cam
cam.data.lens=40
c=cam.constraints.new('TRACK_TO'); c.target=tgt; c.track_axis='TRACK_NEGATIVE_Z'; c.up_axis='UP_Y'
views=[(-4.2,-4.6,2.6),(5.2,0.3,1.4),(3.6,3.8,3.2),(0.6,0.2,7.5)]
imgs=[]
for i,v in enumerate(views):
    cam.location=v; tgt.location=(0,yc,1.4 if i<3 else 1.2)
    if i==3: cam.location=(0.01,yc+0.01,6.5); cam.data.lens=50
    p=f"{OUT}/v{i}.png"; sc.render.filepath=p; bpy.ops.render.render(write_still=True)
    im=bpy.data.images.load(p); a=np.array(im.pixels[:]).reshape(520,800,4); imgs.append(a)
sheet=np.vstack([np.hstack([imgs[2],imgs[3]]),np.hstack([imgs[0],imgs[1]])])
out=bpy.data.images.new("sheet",1600,1040); out.pixels=sheet.ravel()
out.filepath_raw=f"{OUT}/sheet.png"; out.file_format='PNG'; out.save()
print("SHEET ok")
