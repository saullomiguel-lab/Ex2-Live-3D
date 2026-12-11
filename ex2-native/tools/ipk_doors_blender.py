"""Portas do modelo do painel (IPK) para o nosso carro: tudo de DENTRO e as vedações vêm do IPK
(bem mais leve e sem os amassados da simplificação); o que aparece de fora e já é bom fica o nosso.

Para cada porta:
  - fica o nosso: pintura de fora, maçaneta, vidro, LED, retrovisor (X_*, Body_12, FR Body_15) e frisos;
    (vidro e espelho do IPK nem entram)
  - sai o nosso: Body_2 (vedações, moldura da janela, acabamento de baixo) e o forro (Body_1, 4..17);
  - entra o IPK: as faces da porta (pelo osso Ctrl_Door*) menos as que repetem as peças que ficam;
    cada face ganha o MATERIAL da peça nossa mais próxima (vedação preta, forro, pintura da borda...);
  - onde estava a moldura preta da janela e o aplique da coluna B (Body_2, lado de fora, acima da
    linha da janela) a face do IPK fica preta e 3 mm para fora: senão aparecia a pintura da porta.
Os dois modelos são o mesmo carro: IPK girado 180° em Z, y -0,126 m, z +0,002 m.

   python pose_open.py car.glb car_aberto.glb doorFL,doorFR,doorRL,doorRR
   blender --background --factory-startup --python ipk_doors_blender.py -- geely-ipk-ex2-au.glb car.glb doors.json car_aberto.glb
depois: python fix_doors.py car.glb doors.json"""
import bmesh
import bpy
import json
import math
import re
import sys
from mathutils import Matrix, Vector
from mathutils.bvhtree import BVHTree

args = sys.argv[sys.argv.index('--') + 1:]
ipk, car, out = args[:3]
car_open = args[3] if len(args) > 3 else None      # o mesmo carro com as portas abertas (pose_open.py)
DUP = 0.008          # face do IPK a menos disso de uma peça nossa que fica = repetida (sai)
FAR = 0.05           # sem peça nossa por perto: vira vedação preta
FRAME = 0.015        # perto da moldura preta antiga (Body_2, lado de fora, acima da linha da janela)
FRAME_V = 0.025      # (os cantos da face: folga um pouco maior que o meio)
BELT = 0.95          # linha da janela (altura, m)
BEHIND = 0.001       # (face nova atrás da antiga: só isso ainda cobre)
BEHIND_OPEN = 0.02   # (porta aberta: o mesmo, mas só vazio de verdade conta)
OPEN_RINGS = ((0, 1), (30, 6), (55, 8))
RAY = 0.03           # (de onde o raio sai, para fora da face antiga)
LIFT = 0.003         # moldura nova um pouco para fora da pintura que ela cobre
SKIP_MAT = re.compile(r"Glass|Mirror", re.I)    # vidro e espelho ficam os nossos
T = Matrix.Translation((0, -0.126, 0.002)) @ Matrix.Rotation(math.pi, 4, 'Z')

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=ipk)
o = bpy.data.objects["Mesh_E245_CarBody_Left"]
gi = {g.index: g.name for g in o.vertex_groups}
dom = {}
for v in o.data.vertices:
    if v.groups:
        dom[v.index] = gi.get(max(v.groups, key=lambda x: x.weight).group, "")
dg = bpy.context.evaluated_depsgraph_get()
me = o.evaluated_get(dg).to_mesh()
M = o.matrix_world.copy(); R = (T @ M).to_3x3().inverted().transposed()
mats = [m.name if m else "" for m in o.data.materials]
ipk_doors = {}
for p in me.polygons:
    bones = [dom.get(v, "") for v in p.vertices]
    b = max(set(bones), key=bones.count)
    if not b.startswith("Ctrl_Door") or SKIP_MAT.search(mats[p.material_index]):
        continue
    pts = [T @ (M @ me.vertices[v].co) for v in p.vertices]
    nrm = [(R @ me.corner_normals[li].vector).normalized() for li in p.loop_indices]
    for k in range(1, len(pts) - 1):
        ipk_doors.setdefault(b, []).append(([pts[0], pts[k], pts[k + 1]], [nrm[0], nrm[k], nrm[k + 1]]))
for ob in list(bpy.data.objects):
    bpy.data.objects.remove(ob)

bpy.ops.import_scene.gltf(filepath=car)
sc = bpy.context.scene


def door_of(ob):
    p = ob
    while p:
        m = re.search(r"Door_(FL|FR|RL|RR)", p.name)
        if m:
            return m.group(1)
        p = p.parent
    return None


KEEP = re.compile(r"^(E22H_Door_(FL|FR|RL|RR)_(CarPaint|Handle|Glass|Body_12)|E22H_Door_FR_Body_15|E22H_G_Door_.*_LED|X_.*)")
ours = {}
for ob in sc.objects:
    if ob.type == 'MESH':
        k = door_of(ob)
        if k:
            ours.setdefault(k, []).append(ob)


def outside(c, n):
    """face de fora acima da linha da janela (de lado ou, em cima, virada para o teto)"""
    return c.z > BELT and n.dot(Vector((c.x, 0, c.z - 0.9)).normalized()) > 0.2


def bvh(objs, only=None):
    verts = []; polys = []; tag = []
    for ob in objs:
        W = ob.matrix_world; Rn = W.to_3x3().inverted().transposed()
        base = len(verts)
        verts.extend(W @ v.co for v in ob.data.vertices)
        for p in ob.data.polygons:
            if only and not only(W @ p.center, (Rn @ p.normal).normalized()):
                continue
            polys.append([base + i for i in p.vertices]); tag.append((ob.name.split(".")[0], p.material_index))
    return (BVHTree.FromPolygons(verts, polys), tag) if polys else (None, [])


def center(objs):
    c = Vector(); n = 0
    for ob in objs:
        for b in ob.bound_box:
            c += ob.matrix_world @ Vector(b); n += 1
    return c / n


ipk_center = {}
for b, tris in ipk_doors.items():
    s = Vector(); n = 0
    for tri, _ in tris:
        for v in tri:
            s += v; n += 1
    ipk_center[b] = s / n
# carro inteiro fechado (o antigo): uma face aparece de fora se algum raio que sai dela escapa
everything, _ = bvh([ob for ob in sc.objects if ob.type == 'MESH' and not ob.name.startswith("Object_4")])


def views(n, rings=((0, 1), (35, 6), (60, 8), (80, 10))):
    t = n.orthogonal().normalized(); b = n.cross(t)
    for ang, steps in rings:
        for i in range(steps):
            a = 2 * math.pi * i / steps; r = math.radians(ang)
            yield (n * math.cos(r) + (t * math.cos(a) + b * math.sin(a)) * math.sin(r)).normalized()


def escapes(c, n):
    """algum raio saindo de c (lado n) sai do carro fechado antigo: c aparece de fora por esse lado"""
    return any(everything.ray_cast(c + n * 0.0005, d, 20)[0] is None for d in views(n))


# portas abertas: o forro e o batente aparecem por outros lados (por dentro da cabine, por trás do
# forro...). D[k] leva a porta k da pose fechada para a aberta.
everything_open = None; D = {}
if car_open:
    before = set(bpy.data.objects)
    bpy.ops.import_scene.gltf(filepath=car_open)
    added = [ob for ob in bpy.data.objects if ob not in before]
    everything_open, _ = bvh([ob for ob in added if ob.type == 'MESH' and not ob.name.startswith("Object_4")])
    for k, objs in ours.items():
        a = next(ob for ob in objs if ob.name.split(".")[0] == "E22H_Door_%s_Body_2" % k)
        o = next(ob for ob in added if ob.name.split(".")[0] == "E22H_Door_%s_Body_2" % k)
        D[k] = o.matrix_world @ a.matrix_world.inverted()
    for ob in added:
        bpy.data.objects.remove(ob)


def hole_open(tri, n, k):
    """buraco com a porta k aberta: de onde a face antiga aparecia (carro antigo aberto), a porta nova
    não mostra no mesmo lugar uma face virada para fora (os raios voltam para a pose fechada)"""
    M = D[k]; Mi = M.inverted(); R = M.to_3x3(); Ri = Mi.to_3x3()
    t = [M @ v for v in tri]; no = (R @ n).normalized()
    cc = (t[0] + t[1] + t[2]) / 3
    for c in [cc] + [cc.lerp(v, 0.7) for v in t]:
        for d in views(no, OPEN_RINGS):      # (sem os rasantes: erram a borda arredondada da peça nova)
            if everything_open.ray_cast(c + no * 0.0005, d, 20)[0] is not None:
                continue
            dc = (Ri @ -d).normalized()
            hit = new_t.ray_cast(Mi @ (c + d * RAY), dc, RAY + 0.05)
            # (por dentro, peça nova um pouco mais funda não é buraco, nem o verso dela: a porta nova
            # tem dois lados, ver fix_doors.py; só o vazio conta)
            if hit[0] is None or hit[3] - RAY > BEHIND_OPEN:
                return True
    return False


def hole(tri, n):
    cc = (tri[0] + tri[1] + tri[2]) / 3
    for c in [cc] + [cc.lerp(v, 0.7) for v in tri]:      # o meio e perto de cada canto
        for d in views(n):
            if everything.ray_cast(c + n * 0.0005, d, 20)[0] is not None:
                continue                   # daqui ela nem aparecia
            hit = new_t.ray_cast(c + d * RAY, -d, RAY + 0.05)
            if hit[0] is None or hit[1].dot(d) <= 0 or hit[3] - RAY > BEHIND:
                return True
    return False


result = {}
for k, objs in ours.items():
    c = center(objs)
    # porta do IPK do mesmo lugar (lado e frente/trás)
    best = min(ipk_doors, key=lambda b: (ipk_center[b] - c).length)
    keep_t, _ = bvh([ob for ob in objs if KEEP.match(ob.name)])
    trim_t, _ = bvh([ob for ob in objs if KEEP.match(ob.name) and not re.search(r"_(CarPaint|Glass)", ob.name)])
    all_t, tags = bvh(objs)
    # a moldura da janela e o aplique da coluna eram pretos (Body_2 por cima da pintura): onde ela
    # estava, a face do IPK vira preta e sobe um pouco, senão aparece a pintura da porta por baixo
    frame_t, _ = bvh([ob for ob in objs if ob.name.split(".")[0] == "E22H_Door_%s_Body_2" % k], outside)
    groups = {}; dup = far = frame = 0
    for tri, nrm in ipk_doors[best]:
        cc = (tri[0] + tri[1] + tri[2]) / 3
        fn = (nrm[0] + nrm[1] + nrm[2]).normalized()
        if trim_t:
            hit = trim_t.find_nearest(cc)     # friso cromado, espelho, LED: ficam os nossos
            if hit[0] is not None and hit[3] < DUP:
                dup += 1; continue
        if frame_t and outside(cc, fn):
            # a face inteira (cantos e meio) em cima da moldura antiga: as compridas que descem
            # para a pintura da porta ficam de fora
            if all(h[0] is not None and h[3] < lim for h, lim in zip(map(frame_t.find_nearest, [cc] + tri), (FRAME, FRAME_V, FRAME_V, FRAME_V))):
                g = groups.setdefault("E22H_Door_%s_Body_2|0" % k, {"p": [], "n": []}); frame += 1
                g["p"].append([[q.x, q.z, -q.y] for q in (v + m * LIFT for v, m in zip(tri, nrm))])
                g["n"].append([[v.x, v.z, -v.y] for v in nrm])
                continue
        if keep_t:
            hit = keep_t.find_nearest(cc)
            if hit[0] is not None and hit[3] < DUP:
                dup += 1; continue
        hit = all_t.find_nearest(cc)
        if hit[0] is None or hit[3] > FAR:
            key = ("E22H_Door_%s_Body_2" % k, 0); far += 1
        else:
            key = tags[hit[2]]
            if KEEP.match(key[0]):      # vizinho mais perto é peça que fica (espelho, lente, pintura): repetida
                dup += 1; continue
        # Blender (z p/ cima) -> glTF (y p/ cima)
        g = groups.setdefault("%s|%d" % key, {"p": [], "n": []})
        g["p"].append([[v.x, v.z, -v.y] for v in tri]); g["n"].append([[v.x, v.z, -v.y] for v in nrm])
    # buracos: o acabamento preto de baixo, o vinco dele com a pintura e a base do retrovisor eram da
    # Body_2 antiga, e as faces do IPK ali saíam (coladas na pintura). Volta da Body_2 antiga só o que
    # a porta nova (peças que ficam + IPK) não cobre.
    # face do IPK com as COSTAS para fora (embaixo do retrovisor): na central ela não é desenhada por
    # esse lado e vira buraco; sai, e o teste abaixo devolve a peça antiga do lugar
    turned = 0
    for g in groups.values():
        kp = []
        for i, t in enumerate(g["p"]):
            q = [Vector((p[0], -p[2], p[1])) for p in t]
            fn2 = (q[1] - q[0]).cross(q[2] - q[0])
            if fn2.length > 1e-12 and escapes((q[0] + q[1] + q[2]) / 3, -fn2.normalized()):
                turned += 1; continue
            kp.append(i)
        g["p"] = [g["p"][i] for i in kp]; g["n"] = [g["n"][i] for i in kp]
    verts = []; polys = []
    for ob in objs:
        # (a pintura não conta: no vinco de baixo ela fica colada atrás do acabamento preto)
        if KEEP.match(ob.name) and "_CarPaint" not in ob.name:
            W = ob.matrix_world; base = len(verts)
            verts.extend(W @ v.co for v in ob.data.vertices)
            polys.extend([base + i for i in p.vertices] for p in ob.data.polygons)
    for g in groups.values():
        for t in g["p"]:
            polys.append([len(verts), len(verts) + 1, len(verts) + 2])
            verts.extend(Vector((p[0], -p[2], p[1])) for p in t)
    new_t = BVHTree.FromPolygons(verts, polys)
    n_back = 0
    for ob in objs:
        nm = ob.name.split(".")[0]
        # Body_2 (vedações, acabamento de fora) e, com a porta aberta, também o forro antigo
        lining = re.match(r"^E22H_Door_%s_Body_\d+$" % k, nm) and not KEEP.match(nm) and nm != "E22H_Door_%s_Body_2" % k
        if nm != "E22H_Door_%s_Body_2" % k and not (lining and everything_open):
            continue
        me2 = ob.data; me2.calc_loop_triangles()
        W = ob.matrix_world; Rn = W.to_3x3().inverted().transposed()
        for lt in me2.loop_triangles:
            tri = [W @ me2.vertices[v].co for v in lt.vertices]
            cc = (tri[0] + tri[1] + tri[2]) / 3
            fn = (tri[1] - tri[0]).cross(tri[2] - tri[0])
            if fn.length < 1e-12:
                continue
            fn.normalize()
            # buraco = de alguma direção de onde ela aparecia (carro fechado), a porta nova não mostra
            # no mesmo lugar uma face virada para fora (até BEHIND mais funda): mostra a pintura por
            # trás, uma peça funda ou nada. Era assim que o vinco do acabamento de baixo virava buraco.
            if not ((not lining and hole(tri, fn)) or (everything_open and hole_open(tri, fn, k))):
                continue
            n_back += 1
            g = groups.setdefault("%s|%d" % (nm, lt.material_index), {"p": [], "n": []})
            g["p"].append([[v.x, v.z, -v.y] for v in tri])
            g["n"].append([[v.x, v.z, -v.y] for v in ((Rn @ me2.corner_normals[li].vector).normalized() for li in lt.loops)])
    result[k] = {"ipk": best, "groups": groups}
    print("porta %s <- %s: %d faces (moldura preta %d, repetidas fora %d, sem vizinho %d) em %d materiais"
          % (k, best, sum(len(g["p"]) for g in groups.values()), frame, dup, far, len(groups)))
    print("   faces do IPK de costas para fora: %d; faces da Body_2 antiga de volta (buracos): %d" % (turned, n_back))
json.dump(result, open(out, "w"))
