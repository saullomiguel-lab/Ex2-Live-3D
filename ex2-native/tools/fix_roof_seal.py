"""Recua suavemente para baixo (para dentro da cabine, -Y em glTF) os vértices altos do forro do teto
no interior.glb (IPK_cabin) que encostavam ou atravessavam a emenda do teto/lataria (y > 1,28 m).
Assim o forro do teto fica 100% dentro da cabine sem vazar na emenda do teto em nenhum dos lados.

   python fix_roof_seal.py interior.glb"""
import struct
import sys

import numpy as np

from fix_frunk import load, node_world, read_vec3, save


def main(path):
    j, b = load(path)
    idx = next(i for i, n in enumerate(j["nodes"]) if n.get("name") == "IPK_cabin" and "mesh" in n)
    M = node_world(j, idx)
    Minv = np.linalg.inv(M)

    moved = 0
    for prim in j["meshes"][j["nodes"][idx]["mesh"]]["primitives"]:
        P, off, st = read_vec3(j, b, prim["attributes"]["POSITION"])
        Pw = P @ M[:3, :3].T + M[:3, 3]
        # Rampa suave: de y=1.25 (0 mm) até y>=1.38 (-15 mm em Y, e -6 mm para dentro em X quando |x|>0.50)
        mask = Pw[:, 1] > 1.25
        ks = np.nonzero(mask)[0]
        if len(ks) == 0:
            continue
        for k in ks:
            p = Pw[k].copy()
            t = min((p[1] - 1.25) / 0.13, 1.0)
            p[1] -= 0.015 * t
            if abs(p[0]) > 0.50:
                sgn = 1.0 if p[0] >= 0 else -1.0
                p[0] -= sgn * 0.008 * t
            pl = Minv[:3, :3] @ p + Minv[:3, 3]
            struct.pack_into("<3f", b, off + int(k) * st, float(pl[0]), float(pl[1]), float(pl[2]))
            moved += 1
        P2, _, _ = read_vec3(j, b, prim["attributes"]["POSITION"])
        acc = j["accessors"][prim["attributes"]["POSITION"]]
        acc["min"] = [float(v) for v in P2.min(0)]
        acc["max"] = [float(v) for v in P2.max(0)]

    save(path, j, b)
    print("  IPK_cabin: %d vértices do teto recuados suavemente para dentro da cabine" % moved)


if __name__ == "__main__":
    main(sys.argv[1])
