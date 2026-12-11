"""Peças finas de uma face só que aparecem pelo lado de trás (buracos no carro): o material delas
ganha "dois lados" (doubleSided), numa cópia só para essas peças, para não mexer no resto do carro
que usa o mesmo material.

Achadas pelo render com o verso em magenta (faces de trás visíveis de fora, carro fechado e aberto):
  EXT_14 (peça de baixo perto das rodas), EXT_1 (fundo), limpadores, Roof_3 (moldura preta do teto),
  EXT_12 (banheira do frontamalas, vista de dentro da cabine).

   python fix_sided.py car.glb   (regrava no lugar; depois pack_glb.py)"""
import json
import re
import sys

from fix_frunk import load, save

NODES = re.compile(r"^E22H_(EXT_14|EXT_1|EXT_12|Windshield_wiper_\d+|Roof_3)$")


def run(path):
    j, b = load(path)
    clones = {}; parts = 0
    for n in j["nodes"]:
        if "mesh" not in n or not NODES.match(n.get("name", "")):
            continue
        me = j["meshes"][n["mesh"]]
        for p in me["primitives"]:
            mi = p["material"]
            if j["materials"][mi].get("doubleSided"):
                continue
            if mi not in clones:
                c = json.loads(json.dumps(j["materials"][mi]))
                c["doubleSided"] = True; c["name"] = c.get("name", "") + " (2 lados)"
                j["materials"].append(c); clones[mi] = len(j["materials"]) - 1
            p["material"] = clones[mi]; parts += 1
    save(path, j, b)
    print("  dois lados: %d partes, %d materiais copiados" % (parts, len(clones)))


if __name__ == "__main__":
    run(sys.argv[1])
