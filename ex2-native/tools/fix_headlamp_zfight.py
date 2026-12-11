"""Elimina z-fighting nos faróis acesos no car.glb:
- Empurra 3,5 mm para trás (para dentro do farol, -Z em glTF) os vértices de E22H_Light_HeadLamp_5
  que encostam (< 3 mm) nas barras de DRL (X_LAMP|drlBar|*).
- Empurra 3,0 mm para trás os vértices de E22H_Light_HeadLamp_3 que encostam (< 2,5 mm) nos
  projetores (X_LAMP|beam|*).

   python fix_headlamp_zfight.py car.glb"""
import struct
import sys

import numpy as np

from fix_frunk import load, node_world, read_vec3, save


def get_world_verts(j, b, node_idx):
    M = node_world(j, node_idx)
    pts = []
    for prim in j["meshes"][j["nodes"][node_idx]["mesh"]]["primitives"]:
        P, _, _ = read_vec3(j, b, prim["attributes"]["POSITION"])
        pts.append(P @ M[:3, :3].T + M[:3, 3])
    return np.concatenate(pts) if pts else np.zeros((0, 3))


def push_behind(j, b, target_name, ref_prefix, dist_lim, push_back_m):
    nodes = j["nodes"]
    ref_pts = []
    for i, n in enumerate(nodes):
        if "mesh" in n and n.get("name", "").startswith(ref_prefix):
            ref_pts.append(get_world_verts(j, b, i))
    if not ref_pts:
        print("  %s: referência %s não achada" % (target_name, ref_prefix))
        return
    Rpts = np.concatenate(ref_pts)

    t_idx = next((i for i, n in enumerate(nodes) if "mesh" in n and n.get("name") == target_name), None)
    if t_idx is None:
        print("  %s: não achado" % target_name)
        return
    M = node_world(j, t_idx)
    Minv = np.linalg.inv(M)
    # Em glTF, a frente do carro é +Z; empurrar para dentro do farol = -Z no mundo
    delta_world = np.array([0.0, 0.0, -push_back_m])
    delta_local = (Minv[:3, :3] @ delta_world)

    moved = 0
    for prim in j["meshes"][nodes[t_idx]["mesh"]]["primitives"]:
        P, off, st = read_vec3(j, b, prim["attributes"]["POSITION"])
        Pw = P @ M[:3, :3].T + M[:3, 3]
        # Filtro rápido por bounding box + margem
        lo = Rpts.min(0) - dist_lim
        hi = Rpts.max(0) + dist_lim
        cand = np.nonzero(np.all((Pw >= lo) & (Pw <= hi), axis=1))[0]
        if len(cand) == 0:
            continue
        # Distância mínima ao vértice mais próximo da referência (em blocos para não gastar RAM)
        lim2 = dist_lim * dist_lim
        hit = []
        for s in range(0, len(cand), 256):
            chunk = cand[s:s + 256]
            d2 = np.sum((Pw[chunk, None, :] - Rpts[None, :, :]) ** 2, axis=2).min(axis=1)
            hit.extend(chunk[d2 < lim2])
        for k in hit:
            nk = P[k] + delta_local
            struct.pack_into("<3f", b, off + int(k) * st, float(nk[0]), float(nk[1]), float(nk[2]))
            moved += 1
        # Atualiza min/max do accessor
        if hit:
            P2, _, _ = read_vec3(j, b, prim["attributes"]["POSITION"])
            acc = j["accessors"][prim["attributes"]["POSITION"]]
            acc["min"] = [float(v) for v in P2.min(0)]
            acc["max"] = [float(v) for v in P2.max(0)]
    print("  %s vs %s: %d vértices recuados %.1f mm" % (target_name, ref_prefix, moved, push_back_m * 1000))


def nudge_nodes(j, b, prefix, delta_world):
    nodes = j["nodes"]
    total = 0
    for i, n in enumerate(nodes):
        if "mesh" not in n or not n.get("name", "").startswith(prefix):
            continue
        M = node_world(j, i)
        Minv = np.linalg.inv(M)
        delta_local = Minv[:3, :3] @ np.array(delta_world, dtype=np.float64)
        for prim in j["meshes"][n["mesh"]]["primitives"]:
            P, off, st = read_vec3(j, b, prim["attributes"]["POSITION"])
            P2 = P + delta_local
            for k in range(len(P2)):
                struct.pack_into("<3f", b, off + k * st, float(P2[k, 0]), float(P2[k, 1]), float(P2[k, 2]))
            acc = j["accessors"][prim["attributes"]["POSITION"]]
            acc["min"] = [float(v) for v in P2.min(0)]
            acc["max"] = [float(v) for v in P2.max(0)]
            total += len(P2)
    print("  %s: %d vértices avançados %.1f mm" % (prefix, total, delta_world[2] * 1000))


def main(path):
    j, b = load(path)
    push_behind(j, b, "E22H_Light_HeadLamp_5", "X_LAMP|drlBar|", 0.006, 0.003)
    nudge_nodes(j, b, "X_LAMP|drlBar|", (0.0, 0.0, 0.0025))
    nudge_nodes(j, b, "X_LAMP|beam|", (0.0, 0.0, 0.0015))
    save(path, j, b)


if __name__ == "__main__":
    main(sys.argv[1])
