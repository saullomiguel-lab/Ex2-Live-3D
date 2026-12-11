"""Aplica o doors_clean.json (gerado por clean_doors_blender.py) direto no car.glb,
mantendo os mesmos materiais, nós, animações e extensões.

   python clean_doors.py car.glb doors_clean.json"""
import json
import sys

import numpy as np

from fix_frunk import append, load, node_world, save


def run(path, src):
    j, b = load(path)
    data = json.load(open(src))
    byname = {n.get("name", ""): i for i, n in enumerate(j["nodes"]) if "mesh" in n}

    for k, groups in data.items():
        tgt = byname["E22H_Door_%s_Body_2" % k]
        old_prims = j["meshes"][j["nodes"][tgt]["mesh"]]["primitives"]
        old_mats = [p["material"] for p in old_prims]
        inv = np.linalg.inv(node_world(j, tgt))
        R = inv[:3, :3]
        Rn = np.linalg.inv(R).T

        prims = []
        total = 0
        for mi_str, g in sorted(groups.items(), key=lambda x: int(x[0])):
            mi = int(mi_str)
            if not g["p"]:
                continue
            mat = old_mats[mi] if mi < len(old_mats) else old_mats[0]
            P = np.array(g["p"], dtype=np.float64).reshape(-1, 3)
            N = np.array(g["n"], dtype=np.float64).reshape(-1, 3)
            L = (R @ P.T).T + inv[:3, 3]
            Nl = (Rn @ N.T).T
            Nl /= np.maximum(np.linalg.norm(Nl, axis=1), 1e-20)[:, None]
            key2 = np.round(np.hstack([L / max(np.abs(L).max() * 1e-6, 1e-9), Nl * 1000])).astype(np.int64)
            _, first, idx = np.unique(key2, axis=0, return_index=True, return_inverse=True)
            VP = L[first].astype(np.float32)
            VN = Nl[first].astype(np.float32)
            I = idx.reshape(-1)
            uv = np.full((len(VP), 2), .5, dtype=np.float32)
            attrs = {
                "POSITION": append(j, b, VP, 5126, "VEC3", 34962, minmax=True),
                "NORMAL": append(j, b, VN, 5126, "VEC3", 34962),
                "TEXCOORD_0": append(j, b, uv, 5126, "VEC2", 34962),
                "TEXCOORD_1": append(j, b, uv, 5126, "VEC2", 34962),
            }
            prims.append({
                "attributes": attrs,
                "indices": append(j, b, I, 5123 if len(VP) < 65535 else 5125, "SCALAR", 34963),
                "material": mat,
            })
            total += len(I) // 3

        j["meshes"][j["nodes"][tgt]["mesh"]]["primitives"] = prims
        print("  porta %s: %d primitivas, %d triângulos" % (k, len(prims), total))

    save(path, j, b)


if __name__ == "__main__":
    run(sys.argv[1], sys.argv[2])
