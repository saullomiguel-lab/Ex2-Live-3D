"""Tira do modelo do painel (geely-ipk-ex2-au.glb, a cena Unity do cluster) a "banheira" do frontamalas
e grava os triângulos já no lugar do nosso carro (coordenadas do Blender do car.glb) num JSON.

O IPK é o mesmo carro: capô ±0,716 m (o nosso ±0,717), mesmo entre-eixos (2,62 m). Só está virado
(frente para +y) e deslocado 12,6 cm. Peças escolhidas: as soltas que ficam embaixo do capô (dentro
da abertura, entre 0,50 e 1,02 m de altura), menos o próprio capô (osso Ctrl_Frunk) e as rodas/vidros.

   blender --background --factory-startup --python ipk_tub_blender.py -- geely-ipk-ex2-au.glb tub.json
depois: python fix_frunk.py car.glb tub.json"""
import bmesh
import bpy
import json
import math
import sys
from mathutils import Matrix

src, out = sys.argv[sys.argv.index('--') + 1:][:2]
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=src)
o = bpy.data.objects["Mesh_E245_CarBody_Left"]
gi = {g.index: g.name for g in o.vertex_groups}
dg = bpy.context.evaluated_depsgraph_get()
me = o.evaluated_get(dg).to_mesh()
M = o.matrix_world.copy()
mats = [m.name for m in o.data.materials]
bm = bmesh.new(); bm.from_mesh(me); bm.faces.ensure_lookup_table()
dom = {}
for v in o.data.vertices:
    if v.groups:
        g = max(v.groups, key=lambda x: x.weight); dom[v.index] = gi.get(g.group, "")
# IPK -> nosso carro (Blender): giro de 180° em Z, y -0,126 m, z +0,002 m (casando capô e rodas)
T = Matrix.Translation((0, -0.126, 0.002)) @ Matrix.Rotation(math.pi, 4, 'Z')
seen = set(); keep = []
for f in bm.faces:
    if f.index in seen:
        continue
    stack = [f]; seen.add(f.index); comp = []
    while stack:
        g = stack.pop(); comp.append(g)
        for e in g.edges:
            for h in e.link_faces:
                if h.index not in seen:
                    seen.add(h.index); stack.append(h)
    vs = [M @ v.co for g in comp for v in g.verts]
    lo = [min(v[i] for v in vs) for i in range(3)]; hi = [max(v[i] for v in vs) for i in range(3)]
    mat = mats[comp[0].material_index]
    if "Wheel" in mat or "Glass" in mat:
        continue
    if not (lo[2] >= .50 and hi[2] <= 1.02 and max(abs(lo[0]), abs(hi[0])) <= .82 and lo[1] >= .95 and hi[1] <= 1.99):
        continue
    # pula peças dos faróis do IPK (ficam nas laterais |x| > 0,35 com material externo)
    if mat != "E22h_int" and (lo[0] > 0.35 or hi[0] < -0.35):
        continue
    if sum(1 for g in comp for v in g.verts if dom.get(v.index) == "Ctrl_Frunk") > .3 * sum(len(g.verts) for g in comp):
        continue
    keep.append(comp)
tris = []
for comp in keep:
    for g in comp:
        p = [list(T @ (M @ v.co)) for v in g.verts]
        for k in range(1, len(p) - 1):      # (o glTF já vem em triângulos; leque por garantia)
            tris.append([p[0], p[k], p[k + 1]])
json.dump({"tris": tris}, open(out, "w"))
print("banheira do IPK: %d peças, %d triângulos -> %s" % (len(keep), len(tris), out))
