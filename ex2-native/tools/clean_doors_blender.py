"""Limpa as malhas das portas (E22H_Door_*_Body_2) no car.glb:
- Remove ilhas soltas minúsculas (< 25 faces, exceto peças prateadas de maçaneta) deixadas pelo hole_open;
- Remove camadas duplicadas sobrepostas (ilhas com >= 85% das faces a menos de 10 mm de uma ilha maior
  do mesmo material, abaixo da moldura da janela z < 1,05 m);
- Corrige triângulos brancos perdidos no canto inferior dianteiro das portas da frente.

   blender --background --factory-startup --python clean_doors_blender.py -- car.glb doors_clean.json
depois: python clean_doors.py car.glb doors_clean.json"""
import bmesh
import bpy
import json
import sys
from mathutils import Vector
from mathutils.bvhtree import BVHTree

src, out = sys.argv[sys.argv.index('--') + 1:][:2]
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=src)

result = {}
for k in ("FL", "FR", "RL", "RR"):
    ob = bpy.data.objects.get("E22H_Door_%s_Body_2" % k)
    if not ob:
        continue
    M = ob.matrix_world
    R = M.to_3x3().inverted().transposed()
    scale_est = M.to_scale().x
    weld_d = 0.001 / max(scale_est, 1e-6)
    mats = [m.name if m else "" for m in ob.data.materials]
    black_mi = next((i for i, nm in enumerate(mats) if "Plastic Black" in nm), 0)

    bm = bmesh.new()
    bm.from_mesh(ob.data)
    orig_n = len(bm.faces)
    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=weld_d)
    bm.faces.ensure_lookup_table()

    seen = set()
    islands = []
    for f in bm.faces:
        if f.index in seen:
            continue
        stack = [f]
        seen.add(f.index)
        comp = []
        while stack:
            g = stack.pop()
            comp.append(g)
            for e in g.edges:
                for h in e.link_faces:
                    if h.index not in seen:
                        seen.add(h.index)
                        stack.append(h)
        mc = {}
        zs = []
        xs = []
        for g in comp:
            nm = mats[g.material_index] if g.material_index < len(mats) else ""
            mc[nm] = mc.get(nm, 0) + 1
            for v in g.verts:
                p = M @ v.co
                zs.append(p.z)
                xs.append(abs(p.x))
        top_mat = max(mc, key=mc.get)
        islands.append((comp, top_mat, min(zs) if zs else 0.0, max(zs) if zs else 0.0, max(xs) if xs else 0.0))
    islands.sort(key=lambda x: len(x[0]), reverse=True)

    kept_by_mat = {}
    to_del = []
    dropped_tiny = dropped_dup = 0
    for comp, top_mat, min_z, max_z, max_x in islands:
        # Preserva integralmente o acabamento plástico externo de baixo (z < 0,48) e a face externa (|x| > 0,79)
        is_ext_lower = min_z < 0.48 or max_x > 0.79
        if not is_ext_lower and len(comp) < 25 and "Silver" not in top_mat:
            to_del.extend(comp)
            dropped_tiny += len(comp)
            continue
        # Só descarta duplicadas no interior, abaixo da linha da janela (z <= 1.05) e fora do acabamento externo de baixo
        if not is_ext_lower and max_z <= 1.05 and top_mat in kept_by_mat and kept_by_mat[top_mat][2] is not None:
            kbvh = kept_by_mat[top_mat][2]
            near = sum(1 for f in comp if (h := kbvh.find_nearest(M @ f.calc_center_median()))[0] is not None and h[3] < 0.010)
            if near / len(comp) >= 0.85:
                to_del.extend(comp)
                dropped_dup += len(comp)
                continue
        kv, kp, _ = kept_by_mat.get(top_mat, ([], [], None))
        vmap = {}
        for f in comp:
            fv = []
            for v in f.verts:
                if v.index not in vmap:
                    vmap[v.index] = len(kv)
                    kv.append(M @ v.co)
                fv.append(vmap[v.index])
            kp.append(fv)
        kept_by_mat[top_mat] = (kv, kp, BVHTree.FromPolygons(kv, kp))

    bmesh.ops.delete(bm, geom=to_del, context='FACES')
    bm.faces.ensure_lookup_table()
    bmesh.ops.triangulate(bm, faces=bm.faces)
    bm.normal_update()

    # Corrige triângulos brancos isolados no canto inferior dianteiro das portas da frente
    recolored = 0
    if k in ("FL", "FR"):
        for f in bm.faces:
            nm = mats[f.material_index] if f.material_index < len(mats) else ""
            if "white" in nm.lower():
                cw = M @ f.calc_center_median()
                if cw.z < 0.56:
                    f.material_index = black_mi
                    recolored += 1

    # Exporta em coordenadas glTF de mundo (x, z, -y), agrupado pelo índice de material original da malha
    groups = {}
    for f in bm.faces:
        mi = f.material_index
        g = groups.setdefault(str(mi), {"p": [], "n": []})
        pts = [M @ v.co for v in f.verts]
        nrm = [(R @ v.normal).normalized() for v in f.verts]
        g["p"].append([[q.x, q.z, -q.y] for q in pts])
        g["n"].append([[q.x, q.z, -q.y] for q in nrm])

    result[k] = groups
    print("  porta %s: %d -> %d faces (sucata=%d, duplicadas=%d, recoloridas=%d)" %
          (k, orig_n, len(bm.faces), dropped_tiny, dropped_dup, recolored))
    bm.free()

json.dump(result, open(out, "w"))
print("gravado:", out)
