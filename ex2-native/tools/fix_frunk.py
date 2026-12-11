"""Frontamalas (porta-malas dianteiro) direto no car.glb, sem mudar a geometria nem o tamanho:

O forro do frontamalas (E22H_EXT_12) e o fundo dele (E22H_EXT_13) entraram na lista de peças
"escondidas" do make_light_car.py e foram simplificados no modo forte. As normais ficaram
bagunçadas (metade apontando para o lado errado, 1/4 invertidas): com o capô aberto o forro
parecia um pano amassado. Aqui as normais são refeitas a partir das próprias faces (suaves dentro
de um ângulo, quebradas nas dobras) e o plástico perde o metal (refletia o céu em listras).

2.9.6: com o tub.json (ipk_tub_blender.py) o forro inteiro é TROCADO pela banheira do modelo do painel
(IPK): peça moldada limpa, com metade dos triângulos; o fundo antigo (EXT_13) sai. Sem o tub.json só
as normais do forro antigo são refeitas.

   python fix_frunk.py arquivo.glb [tub.json]   (regrava no lugar; partir do car.glb original)"""
import json
import math
import struct
import sys

import numpy as np

NODES = ("E22H_EXT_12", "E22H_EXT_13")
ANGLE = 60.0          # dobras mais fechadas que isso ficam com quina
SOFT_PASSES = 4       # passadas de alisamento da luz
SOFT_LIMIT = 55.0     # vizinho mais torto que isso não entra na média
WELD = 1e-4           # vértices a menos disso contam como o mesmo ponto
PLASTIC = "E22H_qianbeixiang_suliao"


def load(p):
    d = open(p, "rb").read()
    jl = struct.unpack("<I", d[12:16])[0]
    j = json.loads(d[20:20 + jl])
    bl = struct.unpack("<I", d[20 + jl:24 + jl])[0]
    return j, bytearray(d[28 + jl:28 + jl + bl])


def save(p, j, b):
    while len(b) % 4:
        b.append(0)
    j["buffers"][0]["byteLength"] = len(b)      # (o bloco cresce quando a peça nova entra no fim)
    js = json.dumps(j, separators=(",", ":")).encode("utf-8")
    js += b" " * ((4 - len(js) % 4) % 4)
    while len(b) % 4:
        b.append(0)
    with open(p, "wb") as f:
        f.write(struct.pack("<III", 0x46546C67, 2, 12 + 8 + len(js) + 8 + len(b)))
        f.write(struct.pack("<II", len(js), 0x4E4F534A)); f.write(js)
        f.write(struct.pack("<II", len(b), 0x004E4942)); f.write(b)


def span(j, i):
    a = j["accessors"][i]; bv = j["bufferViews"][a["bufferView"]]
    return bv.get("byteOffset", 0) + a.get("byteOffset", 0), bv.get("byteStride"), a


def read_vec3(j, b, i):
    off, st, a = span(j, i)
    if a["componentType"] != 5126:
        raise SystemExit("posições/normais não são float (gerar com -vpf -vnf)")
    st = st or 12
    return np.array([struct.unpack_from("<3f", b, off + k * st) for k in range(a["count"])], dtype=np.float64), off, st


def read_index(j, b, i):
    off, _, a = span(j, i)
    fmt = {5121: "B", 5123: "H", 5125: "I"}[a["componentType"]]
    return np.array(struct.unpack_from("<%d%s" % (a["count"], fmt), b, off), dtype=np.int64).reshape(-1, 3)


def renormal(P, T, angle=ANGLE, passes=SOFT_PASSES):
    """normais por vértice: média (pela área) das faces em volta do mesmo ponto, só as que estão
    dentro de ANGLE da face de cada canto"""
    fn = np.cross(P[T[:, 1]] - P[T[:, 0]], P[T[:, 2]] - P[T[:, 0]])        # comprimento = 2 x área
    area = np.linalg.norm(fn, axis=1)
    fu = fn / np.maximum(area, 1e-20)[:, None]
    key = np.round(P / WELD).astype(np.int64)
    _, weld = np.unique(key, axis=0, return_inverse=True)
    weld = weld.reshape(-1)
    around = {}
    for f, tri in enumerate(T):
        for v in tri:
            around.setdefault(weld[v], []).append(f)
    cos = math.cos(math.radians(angle))
    acc = np.zeros_like(P); used = np.zeros(len(P), dtype=bool)
    for f, tri in enumerate(T):
        for v in tri:
            # cada vértice do arquivo é um canto de várias faces; soma as vizinhas parecidas
            s = np.zeros(3)
            for g in around[weld[v]]:
                if fu[g] @ fu[f] >= cos:
                    s += fn[g]
            acc[v] += s / max(np.linalg.norm(s), 1e-20)
            used[v] = True
    out = acc / np.maximum(np.linalg.norm(acc, axis=1), 1e-20)[:, None]
    # a simplificação deixou "rugas" na própria forma: alisa a luz (só as normais) trocando médias com
    # os vizinhos parecidos algumas vezes; quinas de verdade (mais de SOFT_LIMIT) continuam quinas
    groups = {}
    for v in range(len(P)):
        groups.setdefault(weld[v], []).append(v)
    nb = {}
    for tri in T:
        for a in tri:
            for c in tri:
                if weld[a] != weld[c]:
                    nb.setdefault(weld[a], set()).add(weld[c])
    lim = math.cos(math.radians(SOFT_LIMIT))
    for _ in range(passes):
        nxt = out.copy()
        for v in np.nonzero(used)[0]:
            s = out[v].copy()
            for wv in nb.get(weld[v], ()):
                for u in groups[wv]:
                    if used[u] and out[u] @ out[v] >= lim:
                        s += out[u]
            nxt[v] = s / max(np.linalg.norm(s), 1e-20)
        out = nxt
    return out, used, fu, area


def fix(path):
    j, b = load(path)
    for name in NODES:
        nodes = [n for n in j["nodes"] if n.get("name") == name and "mesh" in n]
        if not nodes:
            print("  %s: não achei" % name); continue
        for prim in j["meshes"][nodes[0]["mesh"]]["primitives"]:
            P, _, _ = read_vec3(j, b, prim["attributes"]["POSITION"])
            N0, no, ns = read_vec3(j, b, prim["attributes"]["NORMAL"])
            T = read_index(j, b, prim["indices"])
            N, used, fu, _ = renormal(P, T)
            # quanto estava errado: canto cuja normal antiga discorda da face
            bad = sum(1 for f, tri in enumerate(T) for v in tri if N0[v] @ fu[f] < .7)
            for k in np.nonzero(used)[0]:
                struct.pack_into("<3f", b, no + int(k) * ns, *N[k])
            print("  %s: %d vértices, %d faces; cantos fora da face antes %.0f%%" % (name, len(P), len(T), 100 * bad / (3 * len(T))))
    for m in j["materials"]:
        if m.get("name") == PLASTIC:
            pbr = m.setdefault("pbrMetallicRoughness", {})
            pbr["metallicFactor"] = 0.0      # era 0.6: plástico preto "cromado" refletindo o céu
            pbr["roughnessFactor"] = .85
            pbr["baseColorFactor"] = [.022, .022, .023, 1.0]   # forro preto (fosco ficava cinza-claro)
            print("  material %s: plástico fosco" % PLASTIC)
    save(path, j, b)


def node_world(j, idx):
    """matriz de mundo (glTF, coluna principal como numpy 4x4) do nó"""
    parent = {}
    for i, n in enumerate(j["nodes"]):
        for c in n.get("children", []):
            parent[c] = i

    def local(n):
        if "matrix" in n:
            return np.array(n["matrix"], dtype=np.float64).reshape(4, 4).T
        t = n.get("translation", [0, 0, 0]); x, y, z, w = n.get("rotation", [0, 0, 0, 1]); s = n.get("scale", [1, 1, 1])
        R = np.array([[1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
                      [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
                      [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)]])
        m = np.eye(4); m[:3, :3] = R * np.array(s); m[:3, 3] = t
        return m
    m = local(j["nodes"][idx])
    while idx in parent:
        idx = parent[idx]; m = local(j["nodes"][idx]) @ m
    return m


def append(j, b, data, ctype, atype, target, minmax=False, normalized=False):
    while len(b) % 4:
        b.append(0)
    if normalized:      # (KHR_mesh_quantization: -1..1 em byte/short, 0..1 em byte sem sinal)
        lim = {5120: 127, 5121: 255, 5122: 32767}[ctype]
        data = np.round(np.clip(data, -1 if ctype != 5121 else 0, 1) * lim)
    raw = data.astype({5126: "<f4", 5123: "<u2", 5125: "<u4", 5120: "i1", 5121: "u1", 5122: "<i2"}[ctype]).tobytes()
    j["bufferViews"].append({"buffer": 0, "byteOffset": len(b), "byteLength": len(raw), "target": target})
    b.extend(raw)
    a = {"bufferView": len(j["bufferViews"]) - 1, "componentType": ctype, "count": int(data.shape[0]) if atype != "SCALAR" else int(data.size), "type": atype}
    if normalized:
        a["normalized"] = True
    if minmax:
        a["min"] = [float(v) for v in data.min(0)]; a["max"] = [float(v) for v in data.max(0)]
    j["accessors"].append(a)
    return len(j["accessors"]) - 1


def transplant(path, tub):
    """troca a malha do forro (EXT_12) pela banheira do IPK e tira o fundo antigo (EXT_13)"""
    j, b = load(path)
    tris = np.array(json.load(open(tub))["tris"], dtype=np.float64)          # (n, 3, 3) Blender do carro
    G = np.stack([tris[..., 0], tris[..., 2], -tris[..., 1]], axis=-1)        # Blender (z p/ cima) -> glTF (y p/ cima)
    idx = next(i for i, n in enumerate(j["nodes"]) if n.get("name") == NODES[0] and "mesh" in n)
    inv = np.linalg.inv(node_world(j, idx))
    pts = G.reshape(-1, 3)
    loc = (inv[:3, :3] @ pts.T).T + inv[:3, 3]
    # junta cantos iguais e refaz as normais (peça limpa: quinas acima de 40°, sem alisar)
    key = np.round(loc / (np.abs(loc).max() * 1e-6)).astype(np.int64)
    _, first, inv_idx = np.unique(key, axis=0, return_index=True, return_inverse=True)
    P = loc[first]; T = inv_idx.reshape(-1, 3)
    N, used, _, _ = renormal(P, T, angle=40.0, passes=0)
    # renormal devolve uma normal por vértice; cantos de quina precisam de vértices separados
    # (normal por canto: média das faces parecidas em volta do mesmo ponto)
    fn = np.cross(P[T[:, 1]] - P[T[:, 0]], P[T[:, 2]] - P[T[:, 0]])
    fu = fn / np.maximum(np.linalg.norm(fn, axis=1), 1e-20)[:, None]
    around = {}
    for f, tri in enumerate(T):
        for v in tri:
            around.setdefault(int(v), []).append(f)
    cos = math.cos(math.radians(40.0))
    VP = []; VN = []; I = []; seen = {}
    for f, tri in enumerate(T):
        for v in tri:
            s = np.zeros(3)
            for g in around[int(v)]:
                if fu[g] @ fu[f] >= cos:
                    s += fn[g]
            n = s / max(np.linalg.norm(s), 1e-20)
            k = (int(v), tuple(np.round(n, 3)))
            if k not in seen:
                seen[k] = len(VP); VP.append(P[v]); VN.append(n)
            I.append(seen[k])
    VP = np.array(VP, dtype=np.float32); VN = np.array(VN, dtype=np.float32); I = np.array(I)
    prim = j["meshes"][j["nodes"][idx]["mesh"]]["primitives"][0]
    prim["attributes"] = {"POSITION": append(j, b, VP, 5126, "VEC3", 34962, minmax=True),
                          "NORMAL": append(j, b, VN, 5126, "VEC3", 34962)}
    prim["indices"] = append(j, b, I, 5123 if len(VP) < 65535 else 5125, "SCALAR", 34963)
    for n in j["nodes"]:
        if n.get("name") == NODES[1]:
            n.pop("mesh", None)
    for m in j["materials"]:
        if m.get("name") == PLASTIC:
            pbr = m.setdefault("pbrMetallicRoughness", {})
            pbr["metallicFactor"] = 0.0; pbr["roughnessFactor"] = .85; pbr["baseColorFactor"] = [.022, .022, .023, 1.0]
    save(path, j, b)
    print("  forro trocado pela banheira do IPK: %d triângulos, %d vértices; fundo antigo (EXT_13) fora" % (len(T), len(VP)))


if __name__ == "__main__":
    if len(sys.argv) > 2 and sys.argv[2].endswith(".json"):
        print(sys.argv[1]); transplant(sys.argv[1], sys.argv[2])
    else:
        for p in sys.argv[1:]:
            print(p)
            fix(p)
