"""Tira do forro do frontamalas (E22H_EXT_12) os triângulos que ficam por cima dos faróis.

O forro é de plástico de dois lados e passa bem na altura da faixa de LED (DRL) do farol. Onde as duas
superfícies quase coincidem, o Filament alterna qual aparece (z-fighting) e a faixa de LED fica em tracinhos.
No Blender (cena sem os órfãos do glTF) isso aparece igual: com o forro escondido o LED vira uma faixa contínua.

Aqui o forro perde só as faces dentro das duas caixas dos faróis (lado -1 e lado 1). O resto do forro,
a geometria do farol e os materiais não mudam. Os índices são reescritos num accessor novo.

   python cut_lamp_lining.py entrada.glb saida.glb
"""
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fix_frunk import load, save, node_world, read_vec3, read_index, append  # noqa: E402

NODE = "E22H_EXT_12"
# caixas em coordenadas glTF do mundo (metros). Vêm da caixa medida no Blender (Blender = x, -z, y)
BOXES = [
    ((-0.80, -0.45), (0.70, 0.95), (1.55, 2.10)),   # farol esquerdo
    ((0.45, 0.80), (0.70, 0.95), (1.55, 2.10)),     # farol direito
]
EXPECT = {"left": 895, "total": 1789}               # contagem medida no Blender (conferência)


def main(src, dst):
    j, b = load(src)
    idx = next(i for i, n in enumerate(j["nodes"]) if n.get("name") == NODE and "mesh" in n)
    prim = j["meshes"][j["nodes"][idx]["mesh"]]["primitives"][0]
    P, _, _ = read_vec3(j, b, prim["attributes"]["POSITION"])
    T = read_index(j, b, prim["indices"])
    ctype = j["accessors"][prim["indices"]]["componentType"]

    M = node_world(j, idx)
    Pw = P @ M[:3, :3].T + M[:3, 3]
    C = Pw[T].mean(axis=1)

    masks = []
    for (x0, x1), (y0, y1), (z0, z1) in BOXES:
        masks.append((C[:, 0] >= x0) & (C[:, 0] <= x1) & (C[:, 1] >= y0) & (C[:, 1] <= y1) & (C[:, 2] >= z0) & (C[:, 2] <= z1))
    kill = masks[0] | masks[1]
    print("triangulos:", len(T), "| esquerdo:", int(masks[0].sum()), "| total a tirar:", int(kill.sum()))
    if int(masks[0].sum()) != EXPECT["left"] or int(kill.sum()) != EXPECT["total"]:
        raise SystemExit("contagem diferente da medida no Blender: nada foi gravado")

    keep = T[~kill].reshape(-1)
    new_acc = append(j, b, keep, ctype, "SCALAR", 34963)
    prim["indices"] = new_acc
    save(dst, j, b)
    print("gravado:", dst, "| triangulos restantes:", len(T[~kill]))


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    main(sys.argv[1], sys.argv[2])
