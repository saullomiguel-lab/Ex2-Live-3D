"""Monta o interior.glb novo com a cabine do modelo do painel (interior.json do ipk_interior_blender.py).

Saem todas as malhas antigas; entram:
  - "IPK_cabin": uma parte por material nosso (cor/acabamento da peça nossa que estava ali), com a
    sombra pronta do IPK como cor de vértice (o material do gltfio multiplica a cor por ela);
  - "kept": as telas e os símbolos acesos da cabine antiga, como eram.
Materiais e texturas ficam os mesmos; o buffer é refeito só com o que é usado.

   python fix_interior.py interior.glb interior.json [saida.glb]   (sem saida: regrava no lugar)"""
import json
import sys

import numpy as np

from fix_frunk import append, load, save


def compact(j, b):
    """refaz o buffer só com o que ainda é usado (malhas, imagens, animações, peles)"""
    used_acc = []

    def use(i):
        if i not in used_acc:
            used_acc.append(i)
    for m in j.get("meshes", []):
        for p in m["primitives"]:
            for v in p["attributes"].values():
                use(v)
            if "indices" in p:
                use(p["indices"])
            for t in p.get("targets", []):
                for v in t.values():
                    use(v)
    for s in j.get("skins", []):
        if "inverseBindMatrices" in s:
            use(s["inverseBindMatrices"])
    for a in j.get("animations", []):
        for s in a["samplers"]:
            use(s["input"]); use(s["output"])
    amap = {o: n for n, o in enumerate(used_acc)}
    accs = [j["accessors"][o] for o in used_acc]
    used_bv = []
    for a in accs:
        if "bufferView" in a and a["bufferView"] not in used_bv:
            used_bv.append(a["bufferView"])
    for im in j.get("images", []):
        if "bufferView" in im and im["bufferView"] not in used_bv:
            used_bv.append(im["bufferView"])
    nb = bytearray(); bvs = []; bmap = {}
    for o in used_bv:
        bv = dict(j["bufferViews"][o]); off = bv.get("byteOffset", 0)
        while len(nb) % 4:
            nb.append(0)
        bv["byteOffset"] = len(nb); nb += b[off:off + bv["byteLength"]]
        bmap[o] = len(bvs); bvs.append(bv)
    for a in accs:
        if "bufferView" in a:
            a["bufferView"] = bmap[a["bufferView"]]
    for im in j.get("images", []):
        if "bufferView" in im:
            im["bufferView"] = bmap[im["bufferView"]]
    for m in j.get("meshes", []):
        for p in m["primitives"]:
            p["attributes"] = {k: amap[v] for k, v in p["attributes"].items()}
            if "indices" in p:
                p["indices"] = amap[p["indices"]]
            if "targets" in p:
                p["targets"] = [{k: amap[v] for k, v in t.items()} for t in p["targets"]]
    for s in j.get("skins", []):
        if "inverseBindMatrices" in s:
            s["inverseBindMatrices"] = amap[s["inverseBindMatrices"]]
    for a in j.get("animations", []):
        for s in a["samplers"]:
            s["input"] = amap[s["input"]]; s["output"] = amap[s["output"]]
    j["accessors"] = accs; j["bufferViews"] = bvs
    return j, nb


DT = {5126: np.float32, 5125: np.uint32, 5123: np.uint16, 5121: np.uint8, 5122: np.int16, 5120: np.int8}
NC = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4}


def read_acc(j, b, i):
    a = j["accessors"][i]; bv = j["bufferViews"][a["bufferView"]]
    dt = np.dtype(DT[a["componentType"]]); n = NC[a["type"]]
    st = bv.get("byteStride") or n * dt.itemsize
    return np.ndarray((a["count"], n), dt, bytes(b), bv.get("byteOffset", 0) + a.get("byteOffset", 0), (st, dt.itemsize)).copy()


def own_copy(j, b, p):
    """peça que dividia o buffer de vértices com outras: leva só os vértices dela"""
    I = read_acc(j, b, p["indices"]).reshape(-1).astype(np.int64)
    used, I2 = np.unique(I, return_inverse=True)
    attrs = {}
    for k, ai in p["attributes"].items():
        a = j["accessors"][ai]; v = read_acc(j, b, ai)[used]
        if a["componentType"] == 5126:
            attrs[k] = append(j, b, v, 5126, a["type"], 34962, minmax=(k == "POSITION"))
        else:   # (normal/uv quantizados: guarda como float, são poucos vértices)
            lim = {5120: 127, 5121: 255, 5122: 32767, 5123: 65535}[a["componentType"]]
            vf = v.astype(np.float64) / lim if a.get("normalized") else v.astype(np.float64)
            attrs[k] = append(j, b, vf, 5126, a["type"], 34962)
    q = dict(p); q["attributes"] = attrs
    q["indices"] = append(j, b, I2.reshape(-1), 5123, "SCALAR", 34963)
    return q


def texture_mean(j, b, ti):
    """cor média (linear) de uma textura embutida"""
    import io
    from PIL import Image
    im = j["images"][j["textures"][ti]["source"]]; bv = j["bufferViews"][im["bufferView"]]
    off = bv.get("byteOffset", 0)
    px = np.asarray(Image.open(io.BytesIO(bytes(b[off:off + bv["byteLength"]]))).convert("RGB"), dtype=np.float64) / 255
    return list((px ** 2.2).reshape(-1, 3).mean(0))


def prune_textures(j):
    """texturas e imagens que nenhum material usa saem"""
    refs = []

    def walk(o):
        if isinstance(o, dict):
            for k, v in o.items():
                if k.endswith("Texture") and isinstance(v, dict) and "index" in v:
                    refs.append(v)
                walk(v)
        elif isinstance(o, list):
            for v in o:
                walk(v)
    walk(j["materials"])
    used_t = sorted({r["index"] for r in refs})
    tmap = {o: n for n, o in enumerate(used_t)}
    j["textures"] = [j["textures"][o] for o in used_t]
    for r in refs:
        r["index"] = tmap[r["index"]]
    used_i = sorted({t["source"] for t in j["textures"] if "source" in t})
    imap = {o: n for n, o in enumerate(used_i)}
    j["images"] = [j["images"][o] for o in used_i]
    for t in j["textures"]:
        if "source" in t:
            t["source"] = imap[t["source"]]
    if not j["textures"]:
        for k in ("textures", "images", "samplers"):
            j.pop(k, None)


def run(path, src, dst):
    j, b = load(path)
    data = json.load(open(src))
    clones = {}

    def flat(mi):
        """material com textura/relevo pede as UVs da peça antiga: na peça do IPK fica a cor sem elas"""
        m = j["materials"][mi]
        pbr = m.get("pbrMetallicRoughness", {})
        tex = [k for k in ("normalTexture", "occlusionTexture") if k in m] + \
              [k for k in ("baseColorTexture", "metallicRoughnessTexture") if k in pbr]
        if not tex:
            return mi
        if mi not in clones:
            c = json.loads(json.dumps(m)); c["name"] = m.get("name", "") + " (IPK)"
            for k in ("normalTexture", "occlusionTexture"):
                c.pop(k, None)
            cp = c.get("pbrMetallicRoughness", {})
            if "baseColorTexture" in cp:        # a cor da textura (média) passa para o fator
                avg = texture_mean(j, b, cp["baseColorTexture"]["index"])
                f = cp.get("baseColorFactor", [1, 1, 1, 1])
                cp["baseColorFactor"] = [f[0] * avg[0], f[1] * avg[1], f[2] * avg[2], f[3]]
            for k in ("baseColorTexture", "metallicRoughnessTexture"):
                cp.pop(k, None)
            cc = c.get("extensions", {}).get("KHR_materials_clearcoat", {})
            for k in [k for k in cc if k.endswith("Texture")]:
                cc.pop(k)
            j["materials"].append(c); clones[mi] = len(j["materials"]) - 1
        return clones[mi]
    black = next(i for i, m in enumerate(j["materials"]) if m.get("name") == "E22H_Interior_Black Plastic")
    prims = []; total = 0
    for key, g in sorted(data["groups"].items()):
        if key == "black":
            mat = flat(black)
        else:
            mi, pi = map(int, key.split("|"))
            mat = flat(j["meshes"][mi]["primitives"][pi]["material"])
        P = np.array(g["p"], dtype=np.float64).reshape(-1, 3)
        N = np.array(g["n"], dtype=np.float64).reshape(-1, 3)
        C = np.array(g["c"], dtype=np.float64).reshape(-1, 1)
        N /= np.maximum(np.linalg.norm(N, axis=1), 1e-20)[:, None]
        # junta cantos iguais (posição + normal + sombra)
        k2 = np.round(np.hstack([P * 1e5, N * 1000, C * 255])).astype(np.int64)
        _, first, idx = np.unique(k2, axis=0, return_index=True, return_inverse=True)
        VP = P[first].astype(np.float32); VN = N[first].astype(np.float32); I = idx.reshape(-1)
        col = np.hstack([np.repeat(C[first], 3, axis=1), np.ones((len(first), 1))])
        # normal em byte (KHR_mesh_quantization, já usado no arquivo) e sombra em byte: 20 bytes por vértice
        n4 = np.hstack([VN, np.zeros((len(VN), 1))])
        attrs = {"POSITION": append(j, b, VP, 5126, "VEC3", 34962, minmax=True),
                 "NORMAL": append(j, b, n4, 5120, "VEC3", 34962, normalized=True),
                 "COLOR_0": append(j, b, col, 5121, "VEC4", 34962, normalized=True)}
        j["bufferViews"][j["accessors"][attrs["NORMAL"]]["bufferView"]]["byteStride"] = 4   # (alinhado em 4)
        prims.append({"attributes": attrs, "material": mat,
                      "indices": append(j, b, I.astype(np.uint16 if len(VP) < 65535 else np.uint32),
                                        5123 if len(VP) < 65535 else 5125, "SCALAR", 34963)})
        total += len(I) // 3
    # a cabine do IPK foi feita para ser vista de um lado só: com a porta aberta aparecia o verso das
    # peças (buracos). Os materiais dela ganham dois lados (só é desenhada com algo aberto).
    for p in prims:
        if not j["materials"][p["material"]].get("doubleSided"):
            c = json.loads(json.dumps(j["materials"][p["material"]]))
            c["doubleSided"] = True
            j["materials"].append(c); p["material"] = len(j["materials"]) - 1
    kept = []
    for key in data["keep"]:
        mi, pi = map(int, key.split("|"))
        kept.append(own_copy(j, b, j["meshes"][mi]["primitives"][pi]))
    old = sum(j["accessors"][p["indices"]]["count"] // 3 for m in j["meshes"] for p in m["primitives"])
    j["meshes"] = [{"name": "IPK_cabin", "primitives": prims}, {"name": "kept", "primitives": kept}]
    j["nodes"] = [{"name": "IPK_cabin", "mesh": 0}, {"name": "kept", "mesh": 1}]
    j["scenes"] = [{"nodes": [0, 1]}]; j["scene"] = 0
    for k in ("animations", "skins"):
        j.pop(k, None)
    # materiais que ninguém usa mais saem (e as texturas deles)
    used = sorted({p["material"] for m in j["meshes"] for p in m["primitives"]})
    mmap = {o: n for n, o in enumerate(used)}
    j["materials"] = [j["materials"][o] for o in used]
    for m in j["meshes"]:
        for p in m["primitives"]:
            p["material"] = mmap[p["material"]]
    prune_textures(j)
    j, b = compact(j, b)
    save(dst, j, b)
    print("  interior: %d -> %d triângulos (cabine IPK %d + telas/símbolos %d), %d materiais"
          % (old, total + sum(j["accessors"][p["indices"]]["count"] // 3 for p in kept), total,
             sum(j["accessors"][p["indices"]]["count"] // 3 for p in kept), len(j["materials"])))


if __name__ == "__main__":
    run(sys.argv[1], sys.argv[2], sys.argv[3] if len(sys.argv) > 3 else sys.argv[1])
