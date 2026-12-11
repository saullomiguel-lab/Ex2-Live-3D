"""Enxuga um .glb depois das cirurgias (fix_frunk, fix_doors, fix_interior): as peças trocadas deixam
os dados antigos no buffer. Aqui saem as malhas que nenhum nó usa e o buffer é refeito só com o que
é lido (cada acessor no seu bloco, vértices alinhados em 4 bytes). Nada muda na cena.

   python pack_glb.py entrada.glb [saida.glb]   (sem saida: regrava no lugar)"""
import sys

import numpy as np

from fix_frunk import load, save

DT = {5126: np.float32, 5125: np.uint32, 5123: np.uint16, 5121: np.uint8, 5122: np.int16, 5120: np.int8}
NC = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4, "MAT2": 4, "MAT3": 9, "MAT4": 16}


def pack(j, b):
    buf = bytes(b)
    # 0) nós órfãos (fora da cena e sem animação/pele) saem: no Filament eles entram no mundo sem a escala do carro
    if j.get("scenes"):
        live = set()

        def walk(i):
            if i not in live:
                live.add(i)
                for c in j["nodes"][i].get("children", []):
                    walk(c)
        for s in j["scenes"]:
            for r in s.get("nodes", []):
                walk(r)
        for s in j.get("skins", []):
            for x in s.get("joints", []):
                walk(x)
            if "skeleton" in s:
                walk(s["skeleton"])
        for a in j.get("animations", []):
            for ch in a.get("channels", []):
                if "node" in ch.get("target", {}):
                    walk(ch["target"]["node"])
        if len(live) < len(j["nodes"]):
            keep = sorted(live)
            nmap = {o: n for n, o in enumerate(keep)}
            j["nodes"] = [j["nodes"][o] for o in keep]
            for n in j["nodes"]:
                if "children" in n:
                    n["children"] = [nmap[c] for c in n["children"] if c in nmap]
            for s in j["scenes"]:
                if "nodes" in s:
                    s["nodes"] = [nmap[r] for r in s["nodes"] if r in nmap]
            for s in j.get("skins", []):
                if "joints" in s:
                    s["joints"] = [nmap[x] for x in s["joints"]]
                if "skeleton" in s:
                    s["skeleton"] = nmap[s["skeleton"]]
            for a in j.get("animations", []):
                for ch in a.get("channels", []):
                    if "node" in ch.get("target", {}):
                        ch["target"]["node"] = nmap[ch["target"]["node"]]
    # 1) malhas sem nó saem
    ref = sorted({n["mesh"] for n in j["nodes"] if "mesh" in n})
    mmap = {o: n for n, o in enumerate(ref)}
    j["meshes"] = [j["meshes"][o] for o in ref]
    for n in j["nodes"]:
        if "mesh" in n:
            n["mesh"] = mmap[n["mesh"]]
    # 2) acessores usados, e quais são de vértice (alinhamento em 4)
    used = {}; vert = set()

    def use(i, v=False):
        used.setdefault(i, len(used))
        if v:
            vert.add(i)
    for m in j["meshes"]:
        for p in m["primitives"]:
            for v in p["attributes"].values():
                use(v, True)
            if "indices" in p:
                use(p["indices"])
            for t in p.get("targets", []):
                for v in t.values():
                    use(v, True)
    for s in j.get("skins", []):
        if "inverseBindMatrices" in s:
            use(s["inverseBindMatrices"])
    for a in j.get("animations", []):
        for s in a["samplers"]:
            use(s["input"]); use(s["output"])
    nb = bytearray(); bvs = []; accs = [None] * len(used)

    def put(raw, extra):
        while len(nb) % 4:
            nb.append(0)
        bv = {"buffer": 0, "byteOffset": len(nb), "byteLength": len(raw)}; bv.update(extra)
        nb.extend(raw); bvs.append(bv)
        return len(bvs) - 1
    for o, n in used.items():
        a = dict(j["accessors"][o])
        if "sparse" in a:
            raise SystemExit("acessor esparso: não suportado")
        if "bufferView" in a:
            bv = j["bufferViews"][a["bufferView"]]
            dt = np.dtype(DT[a["componentType"]]); nc = NC[a["type"]]; es = nc * dt.itemsize
            st = bv.get("byteStride") or es
            data = np.ndarray((a["count"], nc), dt, buf, bv.get("byteOffset", 0) + a.get("byteOffset", 0), (st, dt.itemsize))
            extra = {}
            if o in vert:
                st2 = (es + 3) // 4 * 4
                rows = np.zeros((a["count"], st2), np.uint8)
                rows[:, :es] = np.ascontiguousarray(data).view(np.uint8).reshape(a["count"], es)
                raw = rows.tobytes(); extra["target"] = 34962
                if st2 != es:
                    extra["byteStride"] = st2
            else:
                raw = np.ascontiguousarray(data).tobytes()
                if bv.get("target") == 34963:
                    extra["target"] = 34963
            a["bufferView"] = put(raw, extra); a.pop("byteOffset", None)
        accs[n] = a
    for im in j.get("images", []):
        if "bufferView" in im:
            bv = j["bufferViews"][im["bufferView"]]; off = bv.get("byteOffset", 0)
            im["bufferView"] = put(buf[off:off + bv["byteLength"]], {})
    # 3) referências para os índices novos
    for m in j["meshes"]:
        for p in m["primitives"]:
            p["attributes"] = {k: used[v] for k, v in p["attributes"].items()}
            if "indices" in p:
                p["indices"] = used[p["indices"]]
            if "targets" in p:
                p["targets"] = [{k: used[v] for k, v in t.items()} for t in p["targets"]]
    for s in j.get("skins", []):
        if "inverseBindMatrices" in s:
            s["inverseBindMatrices"] = used[s["inverseBindMatrices"]]
    for a in j.get("animations", []):
        for s in a["samplers"]:
            s["input"] = used[s["input"]]; s["output"] = used[s["output"]]
    j["accessors"] = accs; j["bufferViews"] = bvs
    return j, nb


if __name__ == "__main__":
    src = sys.argv[1]; dst = sys.argv[2] if len(sys.argv) > 2 else src
    j, b = load(src)
    before = len(b)
    j, nb = pack(j, b)
    save(dst, j, nb)
    print("  %s: %.2f -> %.2f MB" % (dst, before / 1e6, len(nb) / 1e6))
