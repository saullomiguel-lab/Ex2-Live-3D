"""Monta tools/mcqueen.blend: o EX2 com a plotagem McQueen projetada igual ao app (Materials.kt, mcqueen()).
As imagens apontam para app/src/main/assets/mcqueen_*.jpg: pinte no Image Editor e salve (Alt+S).
Uso: blender -b --factory-startup --python tools/make_mcqueen_blend.py"""
import bpy, os
here=os.path.dirname(os.path.abspath(__file__))
A=os.path.join(here,"..","app","src","main","assets")
for _o in list(bpy.data.objects): bpy.data.objects.remove(_o)
bpy.ops.import_scene.gltf(filepath=os.path.join(A,"car.glb"))
for o in bpy.context.scene.objects:
    if o.type=='MESH' and max(o.dimensions)>5: o.hide_set(True); o.hide_render=True
m=bpy.data.materials.new("McQueen_Plotagem"); m.use_nodes=True
nt=m.node_tree; N=nt.nodes; L=nt.links; N.clear()
X0=[0]
def node(t,**kw):
    n=N.new(t); n.location=(X0[0],0); X0[0]+=40
    for k,v in kw.items(): setattr(n,k,v)
    return n
def math(op,a,b=None,clamp=False):
    n=node("ShaderNodeMath",operation=op,use_clamp=clamp)
    for i,x in enumerate((a,b)):
        if x is None: continue
        if isinstance(x,(int,float)): n.inputs[i].default_value=x
        else: L.new(x,n.inputs[i])
    return n.outputs[0]
geo=node("ShaderNodeNewGeometry")
sp=node("ShaderNodeSeparateXYZ"); L.new(geo.outputs["Position"],sp.inputs[0])
sn=node("ShaderNodeSeparateXYZ"); L.new(geo.outputs["Normal"],sn.inputs[0])
X,Y,Z=sp.outputs; NX,NY,NZ=sn.outputs
def img(name,u,v):
    path=os.path.join(A,name)
    im=bpy.data.images.load(path); im.name=name
    t=node("ShaderNodeTexImage",extension='CLIP',interpolation='Linear'); t.image=im; t.label=name
    c=node("ShaderNodeCombineXYZ"); L.new(u,c.inputs[0]); L.new(v,c.inputs[1]); L.new(c.outputs[0],t.inputs[0])
    return t
# laterais (app: u esq = (z+0.92)/1.84 com z = -Y do Blender; v = (y-0.44)/0.58)
v=math('DIVIDE',math('SUBTRACT',Z,0.44),0.58)
uL=math('DIVIDE',math('ADD',math('MULTIPLY',Y,-1.0),0.92),1.84)
uR=math('DIVIDE',math('ADD',Y,0.92),1.84)
tL=img("mcqueen_side_l.jpg",uL,v); tR=img("mcqueen_side_r.jpg",uR,v)
side=math('MULTIPLY',math('MULTIPLY',math('GREATER_THAN',math('ABSOLUTE',X),0.5),math('GREATER_THAN',math('ABSOLUTE',NX),0.35)),
          math('MULTIPLY',math('GREATER_THAN',Z,0.30),math('LESS_THAN',Z,1.10)))
left=math('LESS_THAN',X,0.0); right=math('GREATER_THAN',X,0.0)
skirt=math('MULTIPLY',side,math('LESS_THAN',Z,0.38))
art=math('MULTIPLY',side,math('GREATER_THAN',Z,0.38))
# capô (app: uv.x=(0.36-x)/0.72, uv.y=(z-z0)/len, linha 0 = topo da imagem)
LEN=0.72*410.0/580.0; Z0=1.50-LEN*0.5
hu=math('DIVIDE',math('SUBTRACT',0.36,X),0.72)
hv=math('SUBTRACT',1.0,math('DIVIDE',math('SUBTRACT',math('MULTIPLY',Y,-1.0),Z0),LEN))
tH=img("mcqueen_hood.jpg",hu,hv)
hood=math('MULTIPLY',math('MULTIPLY',math('GREATER_THAN',math('MULTIPLY',Y,-1.0),1.0),math('GREATER_THAN',NZ,0.55)),math('LESS_THAN',math('ABSOLUTE',X),0.6))
def mix(a,b,f):
    n=node("ShaderNodeMix",data_type='RGBA')
    L.new(f,n.inputs[0])
    for s,x in ((6,a),(7,b)):
        if isinstance(x,tuple): n.inputs[s].default_value=x
        else: L.new(x,n.inputs[s])
    return n.outputs[2]
RED=(0.723,0.015,0.014,1)
c=mix(RED,tL.outputs[0],math('MULTIPLY',math('MULTIPLY',art,left),tL.outputs[1]))
c=mix(c,tR.outputs[0],math('MULTIPLY',math('MULTIPLY',art,right),tR.outputs[1]))
c=mix(c,(0.012,0.012,0.014,1),skirt)
c=mix(c,tH.outputs[0],math('MULTIPLY',hood,tH.outputs[1]))
bs=node("ShaderNodeBsdfPrincipled"); L.new(c,bs.inputs["Base Color"]); bs.inputs["Roughness"].default_value=0.24; bs.inputs["Metallic"].default_value=0.15
out=node("ShaderNodeOutputMaterial"); L.new(bs.outputs[0],out.inputs[0])
n=0
for o in bpy.context.scene.objects:
    if o.type!='MESH': continue
    for s in o.material_slots:
        if s.material and "CarPaint" in s.material.name: s.material=m; n+=1
print("pintura trocada em",n,"slots")
bpy.ops.wm.save_as_mainfile(filepath=os.path.join(here,"mcqueen.blend"))
