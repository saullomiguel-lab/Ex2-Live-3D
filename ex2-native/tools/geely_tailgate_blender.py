"""Tampa traseira do EX2 (modelo do showroom da Geely) para o nosso carro: extrai as peças por material.

O nosso car.glb veio da versão E2 do showroom (E22H-H): aerofólio com a caixa da 3ª luz de freio
saltada e selo "E2". O EX2 do showroom usa o E22H.glb (tampa e lanterna da tampa) e o
E22H_Trunk_parts.glb separado (aerofólio liso). Os .glb do site não trazem materiais (o site aplica
em tempo de execução), por isso antes passam por um patch que dá nome de material a cada primitiva
(lista lida do próprio site: ver sitemats.json).

   blender -b --factory-startup --python geely_tailgate_blender.py -- E22H_m.glb Trunk_parts_m.glb car.glb tailgate.json

Saída: {"Trunk_parts": {material: {"P": [...], "N": [...]}}, "houdeng": {...}, "badge": {...}} em
coordenadas do Blender do nosso carro (triângulos soltos, normal por canto)."""
import bpy
import json
import sys

import numpy as np
from mathutils import Matrix, Vector
from mathutils.kdtree import KDTree

site, parts, ours, out = sys.argv[sys.argv.index("--") + 1:][:4]
bpy.ops.wm.read_factory_settings(use_empty=True)


def imp(p):
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=p)
    return [o for o in bpy.data.objects if o not in before and o.type == "MESH"]


S = imp(site); A = imp(parts); O = imp(ours)
bpy.context.view_layer.update()


def get(objs, name):
    return next(o for o in objs if o.name.split(".")[0] == name)


def world_pts(o):
    M = o.matrix_world
    return [M @ v.co for v in o.data.vertices]


# site -> nosso: giro de 90° em z + deslocamento; o sinal do giro sai do melhor encaixe da lataria da tampa
src = world_pts(get(S, "E22H_Trunk_CarPaint"))
dst = world_pts(get(O, "E22H_Trunk_CarPaint"))
kd = KDTree(len(dst))
for i, v in enumerate(dst):
    kd.insert(v, i)
kd.balance()
best = None
for sgn in (1, -1):
    R = Matrix(((0, -sgn, 0), (sgn, 0, 0), (0, 0, 1)))
    if R.determinant() < 0:
        continue
    rs = [R @ v for v in src]
    t = sum(dst, Vector()) / len(dst) - sum(rs, Vector()) / len(rs)
    for _ in range(4):        # acerta o deslocamento pelos vizinhos mais próximos
        d = [kd.find(v + t)[0] - (v + t) for v in rs[::7]]
        t += sum(d, Vector()) / len(d)
    err = sum(kd.find(v + t)[2] for v in rs[::7]) / len(rs[::7])
    print("giro %+d: erro médio %.2f mm" % (sgn, err * 1000))
    if best is None or err < best[0]:
        best = (err, R, t)
err, R, t = best
if err > .004:
    raise SystemExit("a tampa do site não encaixou na nossa (%.1f mm)" % (err * 1000))
T = Matrix.Translation(t) @ R.to_4x4()


def groups(o, only=None):
    """triângulos por material, no quadro do nosso carro"""
    me = o.data
    me.calc_loop_triangles()
    M = T @ o.matrix_world
    Mn = M.to_3x3().inverted().transposed()
    g = {}
    for lt in me.loop_triangles:
        mat = o.material_slots[lt.material_index].material if o.material_slots else None
        name = mat.name.split(".")[0] if mat else "?"
        if only and name not in only:
            continue
        d = g.setdefault(name, {"P": [], "N": []})
        for k in range(3):
            d["P"].append(list(M @ me.vertices[lt.vertices[k]].co))
            d["N"].append(list((Mn @ Vector(lt.split_normals[k])).normalized()))
    return g


res = {"Trunk_parts": groups(get(A, "E22H_Trunk_parts")),
       "houdeng": groups(get(S, "E22H_houdeng"))}
# selo "GEELY EX2": a 7ª primitiva do Trunk_parts embutido no E22H.glb (sem nome de material no site)
emb = groups(get(S, "E22H_Trunk_parts"))
res["badge"] = {k: v for k, v in emb.items() if k.startswith("UNK")}
for part, g in res.items():
    for k, v in g.items():
        P = np.array(v["P"])
        print("%s / %s: %d triângulos, de %s a %s" % (part, k, len(P) // 3, P.min(0).round(3), P.max(0).round(3)))
json.dump(res, open(out, "w"))
print("gravado", out)
