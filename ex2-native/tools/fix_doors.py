"""Põe no car.glb o interior das portas vindo do modelo do painel (doors.json do ipk_doors_blender.py).

Em cada porta a malha do Body_2 (vedações, moldura da janela, acabamento de baixo; sempre visível e
presa à porta, então abre junto) passa a ser a porta do IPK, com uma parte por material nosso; o forro
antigo (Body_1, 3..17, menos o espelho Body_12 e o fundo do retrovisor FR Body_15) sai.

Na moldura da janela e no aplique da coluna B as faces do IPK ficam com o preto da Body_2 antiga
(ipk_doors_blender.py já separa). Depois: python pack_glb.py car.glb (tira os dados antigos).

   python fix_doors.py car.glb doors.json   (regrava no lugar)"""
import json
import re
import sys

import numpy as np

from fix_frunk import append, load, node_world, save

KEEP_BODY = re.compile(r"^E22H_Door_(FL|FR|RL|RR)_Body_(2|12)$|^E22H_Door_FR_Body_15$")


def run(path, src):
    j, b = load(path)
    data = json.load(open(src))
    byname = {}
    for i, n in enumerate(j["nodes"]):
        byname.setdefault(n.get("name", ""), i)
    total_old = total_new = 0
    clones = {}

    def flat(mi):
        """cópia do material para a porta nova: sem relevo (normalTexture pede UV e tangentes que a
        peça do IPK não tem) e com DOIS LADOS (com a porta aberta o forro do IPK aparecia de costas
        em vários pontos, e a central não desenha esse lado: virava buraco)"""
        m = j["materials"][mi]
        if mi not in clones:
            c = json.loads(json.dumps(m)); c.pop("normalTexture", None)
            c["name"] = m.get("name", "") + " (IPK)"; c["doubleSided"] = True
            j["materials"].append(c); clones[mi] = len(j["materials"]) - 1
        return clones[mi]
    for k, d in data.items():
        tgt = byname["E22H_Door_%s_Body_2" % k]
        inv = np.linalg.inv(node_world(j, tgt))
        R = inv[:3, :3]
        Rn = np.linalg.inv(R).T
        prims = []
        for key, g in d["groups"].items():
            name, slot = key.rsplit("|", 1)
            ni = byname.get(name)
            if ni is None or "mesh" not in j["nodes"][ni]:
                ni = tgt; slot = 0
            mat = flat(j["meshes"][j["nodes"][ni]["mesh"]]["primitives"][int(slot)]["material"])
            P = np.array(g["p"], dtype=np.float64).reshape(-1, 3)
            N = np.array(g["n"], dtype=np.float64).reshape(-1, 3)
            L = (R @ P.T).T + inv[:3, 3]
            Nl = (Rn @ N.T).T; Nl /= np.maximum(np.linalg.norm(Nl, axis=1), 1e-20)[:, None]
            # junta cantos iguais (posição + normal)
            key2 = np.round(np.hstack([L / (np.abs(L).max() * 1e-6), Nl * 1000])).astype(np.int64)
            _, first, idx = np.unique(key2, axis=0, return_index=True, return_inverse=True)
            VP = L[first].astype(np.float32); VN = Nl[first].astype(np.float32); I = idx.reshape(-1)
            uv = np.full((len(VP), 2), .5, dtype=np.float32)       # (materiais com textura: cor do meio)
            attrs = {"POSITION": append(j, b, VP, 5126, "VEC3", 34962, minmax=True),
                     "NORMAL": append(j, b, VN, 5126, "VEC3", 34962),
                     "TEXCOORD_0": append(j, b, uv, 5126, "VEC2", 34962),
                     "TEXCOORD_1": append(j, b, uv, 5126, "VEC2", 34962)}
            prims.append({"attributes": attrs, "indices": append(j, b, I, 5123 if len(VP) < 65535 else 5125, "SCALAR", 34963),
                          "material": mat})
            total_new += len(I) // 3
        # malha nova só para o Body_2 desta porta (não mexe em malhas usadas por outros nós)
        old_mesh = j["meshes"][j["nodes"][tgt]["mesh"]]
        total_old += sum(j["accessors"][p["indices"]]["count"] // 3 for p in old_mesh["primitives"])
        j["meshes"].append({"name": "IPK_door_%s" % k, "primitives": prims})
        j["nodes"][tgt]["mesh"] = len(j["meshes"]) - 1
        gone = 0
        for n in j["nodes"]:
            nm = n.get("name", "")
            if re.match(r"^E22H_Door_%s_Body_\d+$" % k, nm) and not KEEP_BODY.match(nm) and "mesh" in n:
                total_old += sum(j["accessors"][p["indices"]]["count"] // 3 for p in j["meshes"][n["mesh"]]["primitives"])
                n.pop("mesh"); gone += 1
        print("  porta %s: IPK %s, %d partes; forro antigo fora: %d peças" % (k, d["ipk"], len(prims), gone))
    save(path, j, b)
    print("  triângulos das portas (dentro + vedações): %d -> %d" % (total_old, total_new))


if __name__ == "__main__":
    run(sys.argv[1], sys.argv[2])
