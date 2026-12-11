"""Cabine do modelo do painel (IPK) no lugar da nossa (interior.glb): bem mais leve e sem os amassados
da simplificação. As cores vêm da nossa cabine: cada face do IPK ganha o MATERIAL da nossa peça mais
perto (banco de couro, painel, carpete, volante...). A sombra pronta (AO) do IPK vira cor de vértice.

Fica o nosso: as telas (textura da central e do painel) e os pequenos símbolos acesos.
Sai do IPK: o forro das portas (já está no car.glb, ver ipk_doors_blender.py), a banheira do
frontamalas (fix_frunk.py) e o que repete uma peça do car.glb.

   blender --background --factory-startup --python ipk_interior_blender.py -- geely-ipk-ex2-au.glb interior.glb car.glb interior.json [car_antigo_aberto.glb car_aberto.glb]
depois: python fix_interior.py interior.glb interior.json"""
import bmesh
import bpy
import json
import math
import os
import re
import sys

import numpy as np
from mathutils import Matrix, Vector
from mathutils.bvhtree import BVHTree

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fix_frunk import load, node_world   # noqa: E402

args = sys.argv[sys.argv.index('--') + 1:]
ipk, ours, car, out = args[:4]
# (opcional) carro antigo e carro novo com as portas abertas (pose_open.py): para tapar buracos
open_old, open_new = (args[4], args[5]) if len(args) > 5 else (None, None)
T = Matrix.Translation((0, -0.126, 0.002)) @ Matrix.Rotation(math.pi, 4, 'Z')
KEEP = re.compile(r"^(E22H_Screen Tex_0\d|E22H_Transparent Tex|E22H_Luminous symbol|Color #.*|Switch label)$")
FAR = 0.06           # sem peça nossa por perto: plástico preto
DUP = 0.006          # a menos disso de uma peça do car.glb: repetida (sai)
KEEP_DUP = 0.006     # a menos disso de uma tela/símbolo nosso: repetida (sai)
AO_MIN = 0.30        # sombra pronta: o mais escuro que ela deixa (1 = sem sombra)


def tris_of(path, want=None):
    """triângulos (glTF, y p/ cima) de todos os nós com malha: (P[n,3,3], tag por triângulo)"""
    j, b = load(path)
    buf = bytes(b)

    def acc(i):
        a = j["accessors"][i]; bv = j["bufferViews"][a["bufferView"]]
        off = bv.get("byteOffset", 0) + a.get("byteOffset", 0)
        n = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4}[a["type"]]
        dt = {5126: np.float32, 5125: np.uint32, 5123: np.uint16, 5121: np.uint8}[a["componentType"]]
        st = bv.get("byteStride") or n * np.dtype(dt).itemsize
        if st == n * np.dtype(dt).itemsize:
            return np.frombuffer(buf, dt, a["count"] * n, off).reshape(-1, n)
        return np.ndarray((a["count"], n), dt, buf, off, (st, np.dtype(dt).itemsize)).copy()
    P = []; tag = []
    for ni, nd in enumerate(j["nodes"]):
        if "mesh" not in nd or (want and not want(nd.get("name", ""))):
            continue
        W = node_world(j, ni)
        for pi, pr in enumerate(j["meshes"][nd["mesh"]]["primitives"]):
            if pr.get("mode", 4) != 4 or "indices" not in pr:
                continue
            v = acc(pr["attributes"]["POSITION"]).astype(np.float64)
            v = v @ W[:3, :3].T + W[:3, 3]
            ix = acc(pr["indices"]).reshape(-1, 3).astype(np.int64)
            P.append(v[ix]); tag += [(nd["mesh"], pi, j["materials"][pr["material"]].get("name", ""))] * len(ix)
    return np.concatenate(P), tag


def bvh(P):
    n = len(P)
    return BVHTree.FromPolygons([Vector(p) for p in P.reshape(-1, 3)], [(3 * i, 3 * i + 1, 3 * i + 2) for i in range(n)])


# ---------------- cabine do IPK ----------------
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=ipk)
o = bpy.data.objects["Mesh_E245_CarBody_Left"]
gi = {g.index: g.name for g in o.vertex_groups}
dom = {}
for v in o.data.vertices:
    if v.groups:
        dom[v.index] = gi.get(max(v.groups, key=lambda x: x.weight).group, "")
me = o.evaluated_get(bpy.context.evaluated_depsgraph_get()).to_mesh()
M = o.matrix_world.copy(); R = (T @ M).to_3x3().inverted().transposed()
mats = list(o.data.materials)


def ao_image(m):
    """a imagem de sombra pronta do material (a que não vai para relevo)"""
    if not m or not m.use_nodes:
        return None
    for n in m.node_tree.nodes:
        if n.type == 'TEX_IMAGE' and n.image and not any(l.to_node.type == 'NORMAL_MAP' for l in n.outputs[0].links):
            return n.image
    return None


ao_px = {}
for i, m in enumerate(mats):
    img = ao_image(m)
    if img and "int" in m.name.lower():
        w, h = img.size
        px = np.array(img.pixels[:], dtype=np.float32).reshape(h, w, -1)
        ao_px[i] = px[..., 0]
        print("sombra pronta: %s <- %s (%dx%d, média %.2f)" % (m.name, img.name, w, h, ao_px[i].mean()))

bm = bmesh.new(); bm.from_mesh(me); bm.faces.ensure_lookup_table()
uvl = bm.loops.layers.uv.active
seen = set(); faces = []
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
    mn = mats[comp[0].material_index].name if mats[comp[0].material_index] else ""
    if "int" not in mn.lower():
        continue
    vs = [M @ v.co for g in comp for v in g.verts]
    lo = [min(v[i] for v in vs) for i in range(3)]; hi = [max(v[i] for v in vs) for i in range(3)]
    if lo[1] >= .95 and hi[2] <= 1.02:
        continue                                          # banheira do frontamalas
    nv = sum(len(g.verts) for g in comp)
    if sum(1 for g in comp for v in g.verts if dom.get(v.index, "").startswith(("Ctrl_Door", "Ctrl_Frunk", "Ctrl_Trunk"))) > .5 * nv:
        continue                                          # portas, capô, tampa: têm as deles
    faces.extend(comp)

print("cabine do IPK: %d faces" % len(faces))
ipk_t = []
for g in faces:
    pts = [T @ (M @ l.vert.co) for l in g.loops]
    nrm = [(R @ me.corner_normals[l.index].vector).normalized() for l in g.loops]
    px = ao_px.get(g.material_index)
    if px is not None:
        h, w = px.shape
        ao = [float(px[min(h - 1, max(0, int((l[uvl].uv.y % 1) * h))), min(w - 1, max(0, int((l[uvl].uv.x % 1) * w)))]) for l in g.loops]
    else:
        ao = [1.0] * len(pts)
    for k in range(1, len(pts) - 1):
        ipk_t.append(([pts[0], pts[k], pts[k + 1]], [nrm[0], nrm[k], nrm[k + 1]], [ao[0], ao[k], ao[k + 1]]))

# ---------------- a nossa cabine e o carro (glTF) ----------------
OP, otag = tris_of(ours)
keep = np.array([bool(KEEP.match(t[2])) for t in otag])
our_t = bvh(OP[~keep]); our_tag = [t for t, k in zip(otag, keep) if not k]
keep_t = bvh(OP[keep]) if keep.any() else None
CP, _ = tris_of(car, lambda n: not n.startswith("Object_4"))
car_t = bvh(CP)
print("nossa cabine: %d triângulos (%d ficam); carro: %d" % (len(OP), keep.sum(), len(CP)))

groups = {}; st = {"dup_carro": 0, "dup_tela": 0, "longe": 0}
for tri, nrm, ao in ipk_t:
    g3 = [Vector((v.x, v.z, -v.y)) for v in tri]          # Blender (z p/ cima) -> glTF (y p/ cima)
    n3 = [Vector((v.x, v.z, -v.y)) for v in nrm]
    cc = (g3[0] + g3[1] + g3[2]) / 3
    if keep_t:
        hit = keep_t.find_nearest(cc)
        if hit[0] is not None and hit[3] < KEEP_DUP:
            st["dup_tela"] += 1; continue
    hit = car_t.find_nearest(cc)
    if hit[0] is not None and hit[3] < DUP:
        st["dup_carro"] += 1; continue
    hit = our_t.find_nearest(cc)
    if hit[0] is None or hit[3] > FAR:
        key = "black"; st["longe"] += 1
    else:
        m, p, _ = our_tag[hit[2]]; key = "%d|%d" % (m, p)
    g = groups.setdefault(key, {"p": [], "n": [], "c": []})
    g["p"].append([list(v) for v in g3]); g["n"].append([list(v) for v in n3])
    g["c"].append([AO_MIN + (1 - AO_MIN) * max(0.0, min(1.0, a)) for a in ao])
# buracos: com a porta aberta, onde a cabine antiga cobria a lataria por dentro (ponta do painel na
# coluna A, coluna B) e a do IPK não chega, aparecia a pintura por trás (a central não desenha esse
# lado). Volta da cabine antiga só o que, visto de onde aparecia, dá na pintura por trás ou no vazio.
if open_old:
    RAY = 0.03; DEEP = 0.02; NEAR_PAINT = 0.30
    VP, _ = tris_of(open_old, lambda n: not n.startswith("Object_4"))
    vis_t = bvh(np.concatenate([VP, OP]))                 # o que se via antes (carro aberto + cabine antiga)
    NP, ntag = tris_of(open_new, lambda n: not n.startswith("Object_4"))
    paint = np.array(["CarPaint" in t[2] for t in ntag])
    paint_t = bvh(NP[paint])
    cab = np.array([[v for v in t] for g in groups.values() for t in g["p"]], dtype=np.float64)
    new_t = bvh(np.concatenate([NP, cab]))               # carro novo aberto + cabine nova
    one_side = len(NP)                                    # (índices abaixo disso: peças do carro)

    def rings(n):
        t = n.orthogonal().normalized(); b = n.cross(t)
        for ang, steps in ((0, 1), (30, 6), (55, 8)):
            for i in range(steps):
                a = 2 * math.pi * i / steps; r = math.radians(ang)
                yield (n * math.cos(r) + (t * math.cos(a) + b * math.sin(a)) * math.sin(r)).normalized()

    back = 0
    for i, (tri, kp) in enumerate(zip(OP, keep)):
        if kp:
            continue
        q = [Vector(v) for v in tri]
        cc = (q[0] + q[1] + q[2]) / 3
        h = paint_t.find_nearest(cc)
        if h[0] is None or h[3] > NEAR_PAINT:
            continue                                      # longe da lataria: a cabine nova cobre
        fn = (q[1] - q[0]).cross(q[2] - q[0])
        if fn.length < 1e-12:
            continue
        fn.normalize()
        gap = False
        for c in [cc] + [cc.lerp(v, 0.7) for v in q]:
            for d in rings(fn):
                if vis_t.ray_cast(c + fn * 0.0005, d, 20)[0] is not None:
                    continue                              # daqui ela nem aparecia
                hit = new_t.ray_cast(c + d * RAY, -d, RAY + DEEP)
                # vazio, ou peça do carro (uma face só) vista por trás: buraco
                if hit[0] is None or (hit[2] < one_side and hit[1].dot(d) <= 0):
                    gap = True; break
            if gap:
                break
        if not gap:
            continue
        m, p, _ = otag[i]
        g = groups.setdefault("%d|%d" % (m, p), {"p": [], "n": [], "c": []})
        g["p"].append([list(v) for v in q]); g["n"].append([list(fn)] * 3); g["c"].append([1.0, 1.0, 1.0])
        back += 1
    print("buracos com a porta aberta: %d faces da cabine antiga de volta" % back)
json.dump({"groups": groups, "keep": sorted({"%d|%d" % t[:2] for t, k in zip(otag, keep) if k})}, open(out, "w"))
print("interior novo: %d faces do IPK em %d materiais; fora: %s" % (sum(len(g["p"]) for g in groups.values()), len(groups), st))
for k, g in sorted(groups.items(), key=lambda x: -len(x[1]["p"])):
    name = next((t[2] for t in our_tag if "%d|%d" % t[:2] == k), k)
    print("  %-8s %5d  %s" % (k, len(g["p"]), name))
