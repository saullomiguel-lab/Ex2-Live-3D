"""Tampa traseira do EX2 no car.glb: troca a geometria das peças da tampa que o nosso modelo (versão E2)
tem diferentes do EX2 do showroom da Geely.

Diferenças (triângulos, nosso E2 -> EX2): acabamento "Window Black" do aerofólio 2591 -> 953 (o E2 tem
a caixa da 3ª luz de freio saltada sob a lâmina; o EX2 tem a lâmina lisa e a luz de freio no pé do
vidro, que o World.buildBrakeBar desenha), plástico preto 1737 -> 2908, forro interno 648 -> 3352;
na lanterna da tampa (houdeng): plástico 2406 -> 2610, barra vermelha 930 -> 792, preto brilhante
1016 -> 1224; a barra vermelha vira a 3ª luz de freio do EX2 por fora do vidro
(ver brake_decal; o World.kt acende a lâmpada "brake" com o freio); a tampinha da caixa do E2 (X_CONTRAST|body|2) sai. Vidro, logotipo, peças X_LAMP/X_CONTRAST (mesma geometria) e o selo ficam como estão.
O emblema "GEELY EX2" do canto inferior (o nosso E2 tinha um emblema próprio todo quebrado,
E22H_GEELY_E2 + _decal) é trocado pela faixa de baixo do emblema do site (ver badge_lower).

   python fix_tailgate.py car.glb tailgate.json [saída.glb]      (depois: pack_glb.py)

tailgate.json vem do geely_tailgate_blender.py."""
import json
import re
import sys

import numpy as np

from fix_frunk import append, load, node_world, save

PARENTS = ("E22H_Trunk_parts", "E22H_houdeng")
JSON_PART = {"E22H_Trunk_parts": "Trunk_parts", "E22H_houdeng": "houdeng"}
# material do forro tinha textura de relevo (precisa de UV): a peça nova usa uma cópia sem ela
NO_NORMALMAP = "E22H_Interior_Black Plastic"
# nomes diferentes para o mesmo material (nosso -> site)
ALIAS = {"Color #ff0000ff": "E22H_light-R"}
# tampa (37 x 3 cm) da caixa da luz de freio do E2 sob o aerofólio: o EX2 não tem
DROP = ("X_CONTRAST|body|2",)
# 3ª luz de freio: quanto fica por fora do vidro, e o nome que o World.kt reconhece (lâmpada "brake")
BRAKE_OUT = .002
# de onde se olha a luz (de trás e um pouco de cima, como nas vistas do app e do site) e em quantos
# pedaços cada face vermelha cortada pela borda da carcaça é picada para recortar a fenda visível
BRAKE_VIEW = (0.0, 1.0, 0.25)
BRAKE_SUB = 14
BRAKE_TAG = "X_LAMP|brake|1|0|40"
# emblema "GEELY EX2" do canto inferior da tampa. A geometria "badge" extraída tem o "GEELY EX2" de
# baixo E um "GEELY" de cima (que duplicaria o logotipo central): fica só a faixa de baixo (z < corte).
# Entra no lugar do emblema quebrado do E2 (reaproveita o nó) com o mesmo material do logotipo central.
BADGE_NODE = "E22H_GEELY_E2"
BADGE_DECAL = "E22H_GEELY_E2_decal"
BADGE_JSON = ("badge", "UNK_E22H_Trunk_parts")
BADGE_ZCUT = .85
BADGE_LOGO = "E22H_Trunk_parts_6"      # nó do logotipo central (empresta o material E22H_LOGO)
BADGE_TAG = "E22H_GEELY_EX2"


def base(name):
    return re.sub(r"\.\d{3}$", "", name or "")


def weld(P, N):
    """junta cantos iguais (posição e normal) num só vértice"""
    key = np.concatenate([np.round(P * 1e5), np.round(N * 1e3)], axis=1).astype(np.int64)
    _, first, inv = np.unique(key, axis=0, return_index=True, return_inverse=True)
    return P[first].astype(np.float32), N[first].astype(np.float32), inv.reshape(-1)


def ray(o, d, T, tmin=-.05, through=0.0):
    """menor distância (> tmin) de o ao longo de d até os triângulos T (n, 3, 3), ou None; com through,
    a última superfície até essa distância depois da primeira (o vidro tem as duas faces, ~3 mm)"""
    v0 = T[:, 0]; e1 = T[:, 1] - v0; e2 = T[:, 2] - v0
    p = np.cross(d, e2); det = (e1 * p).sum(1); ok = np.abs(det) > 1e-12
    inv = np.where(ok, 1 / np.where(ok, det, 1), 0); s = o - v0
    u = (s * p).sum(1) * inv; q = np.cross(s, e1); v = (q @ d) * inv; t = (e2 * q).sum(1) * inv
    m = ok & (u >= 0) & (v >= 0) & (u + v <= 1) & (t > tmin)
    if not m.any():
        return None
    t = t[m]
    return float(t[t <= t.min() + through].max())


def subdivide(tri, n):
    """triângulo em n x n triângulos iguais"""
    a, b, c = tri
    def pt(i, j):
        return a + (b - a) * (i / n) + (c - a) * (j / n)
    out = []
    for i in range(n):
        for j in range(n - i):
            out.append((pt(i, j), pt(i + 1, j), pt(i, j + 1)))
            if i + j < n - 1:
                out.append((pt(i + 1, j), pt(i + 1, j + 1), pt(i, j + 1)))
    return out


def convex_hull(p):
    """fecho convexo 2D (cadeia monótona), cantos em ordem anti-horária"""
    p = p[np.lexsort((p[:, 1], p[:, 0]))]
    def half(seq):
        h = []
        for q in seq:
            while len(h) > 1 and ((h[-1][0] - h[-2][0]) * (q[1] - h[-2][1]) - (h[-1][1] - h[-2][1]) * (q[0] - h[-2][0])) <= 0:
                h.pop()
            h.append(q)
        return h[:-1]
    return np.array(half(p) + half(p[::-1]))


def brake_decal(site):
    """3ª luz de freio do EX2 (E22H_light-R da lanterna da tampa). No carro a peça vermelha (37 x 4,6 cm)
    fica 1,3 cm atrás do vidro, dentro de uma carcaça preta; no site o vidro é translúcido e de trás só
    aparece uma fenda fina dela. No app o vidro fechado é opaco: aqui entra só o que se vê de trás
    (olhando na direção BRAKE_VIEW): cada face vermelha é picada e fica só o pedaço que nenhuma outra
    peça da tampa encobre antes do vidro; esses pedaços vão até o vidro ao longo da vista e ficam
    BRAKE_OUT por fora dele. Devolve triângulos soltos e normais no quadro do Blender do carro."""
    L = np.array(site["houdeng"]["E22H_light-R"]["P"], dtype=np.float64).reshape(-1, 3, 3)
    G = np.array(site["Trunk_parts"]["E22H_Glass"]["P"], dtype=np.float64).reshape(-1, 3, 3)
    lo, hi = L.reshape(-1, 3).min(0) - .10, L.reshape(-1, 3).max(0) + .10

    def around(T):
        c = T.mean(1)
        return T[np.all((c > lo) & (c < hi), axis=1)]
    G = around(G)
    occ = [np.array(v["P"], dtype=np.float64).reshape(-1, 3, 3) for part in ("Trunk_parts", "houdeng")
           for k, v in site[part].items() if k not in ("E22H_Glass", "E22H_light-R")]
    occ = around(np.concatenate(occ))
    # normal do vidro (as duas faces da chapa têm normais opostas: cada uma virada para fora antes de somar)
    f = np.cross(G[:, 1] - G[:, 0], G[:, 2] - G[:, 0])
    f[f[:, 1] < 0] *= -1
    gn = f.sum(0); gn /= np.linalg.norm(gn)
    view = np.array(BRAKE_VIEW, dtype=np.float64); view /= np.linalg.norm(view)
    fn = np.cross(L[:, 1] - L[:, 0], L[:, 2] - L[:, 0])
    # só a face da lente (paralela ao vidro): as paredes da peça viravam um degrau vistas de lado
    front = (fn @ gn) > .8 * np.linalg.norm(fn, axis=1)
    def seen(p):
        """distância até a face de fora do vidro se p aparece de trás; None se encoberto"""
        tg = ray(p, view, G, 1e-5, through=.01)
        if tg is None:
            return None
        to = ray(p + view * 1e-4, view, occ, 1e-5)
        return None if to is not None and to < tg else tg

    # pontos da lente que aparecem de trás, levados até o vidro ao longo da vista
    pts = []
    for tri in L[front]:
        c = tri.mean(0)
        probe = [seen(c)] + [seen(v + (c - v) * .02) for v in tri]
        if all(t is not None for t in probe):
            pts += [v + view * t for v, t in zip([c] + list(tri), probe)]
            continue
        for st in subdivide(tri, BRAKE_SUB):       # face cortada pela borda da carcaça
            m = (st[0] + st[1] + st[2]) / 3
            t = seen(m)
            if t is not None:
                pts.append(m + view * t)
    pts = np.array(pts)
    # contorno limpo: fecho convexo no plano do vidro (a fenda do site é um trapézio; recortar pedaço
    # por pedaço deixava a borda serrilhada)
    ex = np.array([1.0, 0, 0]); ey = np.cross(gn, ex); ey /= np.linalg.norm(ey)
    o = pts.mean(0)
    hull = convex_hull(np.stack([(pts - o) @ ex, (pts - o) @ ey], 1))
    c2 = hull.mean(0)
    P = []
    for k in range(len(hull)):
        for st in subdivide(np.array([np.r_[c2, 0], np.r_[hull[k], 0], np.r_[hull[(k + 1) % len(hull)], 0]]), 4):
            for q in st:
                v = o + ex * q[0] + ey * q[1] + gn * .02      # 2 cm por fora, desce até a face de fora do vidro
                t = ray(v, -gn, G, 0.0)
                P.append(v - gn * ((t if t is not None else .02) - BRAKE_OUT))
    P = np.array(P)
    print("  3ª luz de freio: contorno de %d cantos (%d pontos à vista, %d faces da lente), %d triângulos, %.1f mm por fora do vidro"
          % (len(hull), len(pts), front.sum(), len(P) // 3, BRAKE_OUT * 1000))
    return {"P": P.tolist(), "N": np.tile(gn, (len(P), 1)).tolist()}


def badge_lower(site):
    """faixa de baixo do emblema do site = só o "GEELY EX2" do canto inferior (a faixa de cima é o
    "GEELY" central, que o logotipo já desenha). Devolve triângulos e normais no quadro do carro."""
    key, mat = BADGE_JSON
    g = site[key][mat]
    P = np.array(g["P"], dtype=np.float64).reshape(-1, 3, 3)
    N = np.array(g["N"], dtype=np.float64).reshape(-1, 3, 3)
    keep = P[:, :, 2].mean(1) < BADGE_ZCUT
    return {"P": P[keep].reshape(-1, 3).tolist(), "N": N[keep].reshape(-1, 3).tolist()}


def put_geo(j, b, ci, prim, g):
    """grava a geometria g (quadro do Blender do carro) na primitiva prim do nó ci; devolve nº de triângulos"""
    P = np.array(g["P"], dtype=np.float64); N = np.array(g["N"], dtype=np.float64)
    # Blender do carro (z p/ cima) -> glTF (y p/ cima) -> espaço local do nó
    P = np.stack([P[:, 0], P[:, 2], -P[:, 1]], 1); N = np.stack([N[:, 0], N[:, 2], -N[:, 1]], 1)
    inv = np.linalg.inv(node_world(j, ci))
    P = (inv[:3, :3] @ P.T).T + inv[:3, 3]
    N = (np.linalg.inv(inv[:3, :3]).T @ N.T).T      # (normais: inversa transposta)
    N /= np.maximum(np.linalg.norm(N, axis=1), 1e-20)[:, None]
    VP, VN, I = weld(P, N)
    prim["attributes"] = {"POSITION": append(j, b, VP, 5126, "VEC3", 34962, minmax=True),
                          "NORMAL": append(j, b, VN, 5126, "VEC3", 34962)}
    prim["indices"] = append(j, b, I, 5123 if len(VP) < 65535 else 5125, "SCALAR", 34963)
    return len(I) // 3


def swap_badge(j, b, site, done):
    """troca o emblema quebrado do E2 (E22H_GEELY_E2) pelo "GEELY EX2" do site e tira o decalque quebrado"""
    bn = next((i for i, n in enumerate(j["nodes"]) if n.get("name") == BADGE_NODE and "mesh" in n), None)
    if bn is None:
        return
    prim = j["meshes"][j["nodes"][bn]["mesh"]]["primitives"][0]
    n = put_geo(j, b, bn, prim, badge_lower(site))
    # mesmo material do logotipo central (E22H_LOGO)
    logo = next(i for i, nd in enumerate(j["nodes"]) if nd.get("name") == BADGE_LOGO)
    prim["material"] = j["meshes"][j["nodes"][logo]["mesh"]]["primitives"][0]["material"]
    j["nodes"][bn]["name"] = BADGE_TAG
    done.append("%s: emblema do site (%d triângulos)" % (BADGE_TAG, n))
    for nd in j["nodes"]:
        if nd.get("name") == BADGE_DECAL and "mesh" in nd:
            nd.pop("mesh"); done.append("%s: fora" % BADGE_DECAL)


def main(path, tj, out):
    j, b = load(path)
    site = json.load(open(tj))
    clones = {}
    done = []
    for pi, pn in enumerate(j["nodes"]):
        if pn.get("name") not in PARENTS:
            continue
        groups = site[JSON_PART[pn["name"]]]
        for ci in pn.get("children", []):
            n = j["nodes"][ci]
            if n.get("name") in DROP and "mesh" in n:
                n.pop("mesh"); done.append("%s: fora" % n["name"]); continue
            if "mesh" not in n or n.get("name", "").startswith("X_"):
                continue
            prims = j["meshes"][n["mesh"]]["primitives"]
            if len(prims) != 1:
                continue
            prim = prims[0]
            mname = base(j["materials"][prim["material"]]["name"])
            g = groups.get(ALIAS.get(mname, mname))
            old = j["accessors"][prim["indices"]]["count"] // 3
            brake = ALIAS.get(mname) == "E22H_light-R"
            if brake:
                g = brake_decal(site)
            elif not g or len(g["P"]) // 3 == old:
                continue
            # Blender do carro (z p/ cima) -> glTF (y p/ cima) -> espaço local do nó
            P = np.array(g["P"], dtype=np.float64); N = np.array(g["N"], dtype=np.float64)
            P = np.stack([P[:, 0], P[:, 2], -P[:, 1]], 1); N = np.stack([N[:, 0], N[:, 2], -N[:, 1]], 1)
            inv = np.linalg.inv(node_world(j, ci))
            P = (inv[:3, :3] @ P.T).T + inv[:3, 3]
            N = (np.linalg.inv(inv[:3, :3]).T @ N.T).T      # (normais: inversa transposta)
            N /= np.maximum(np.linalg.norm(N, axis=1), 1e-20)[:, None]
            VP, VN, I = weld(P, N)
            prim["attributes"] = {"POSITION": append(j, b, VP, 5126, "VEC3", 34962, minmax=True),
                                  "NORMAL": append(j, b, VN, 5126, "VEC3", 34962)}
            prim["indices"] = append(j, b, I, 5123 if len(VP) < 65535 else 5125, "SCALAR", 34963)
            m = j["materials"][prim["material"]]
            if base(m["name"]) == NO_NORMALMAP and "normalTexture" in m:
                if prim["material"] not in clones:
                    c = json.loads(json.dumps(m)); c.pop("normalTexture"); c["name"] = m["name"] + " (EX2)"
                    c["doubleSided"] = True
                    j["materials"].append(c); clones[prim["material"]] = len(j["materials"]) - 1
                prim["material"] = clones[prim["material"]]
            if brake:
                # material da lanterna (tem emissão: o app acende com o freio) com o vermelho do site
                # (difuso 0,675 em sRGB = 0,41 linear, visto através do vidro fumê do site: fica 0,30; o site usa
                # metal, aqui acrílico sem metal)
                red = next(m for m in j["materials"] if base(m["name"]) == "E22H_Red light" and "emissiveFactor" in m)
                c = json.loads(json.dumps(red)); c["name"] = "E22H_light-R (EX2)"
                pbr = c.setdefault("pbrMetallicRoughness", {})
                pbr["baseColorFactor"] = [.30, 0.0, 0.0, 1.0]; pbr["metallicFactor"] = 0.0; pbr["roughnessFactor"] = .35
                j["materials"].append(c); prim["material"] = len(j["materials"]) - 1
                n["name"] = BRAKE_TAG
            done.append("%s (%s): %d -> %d triângulos" % (n["name"], mname, old, len(I) // 3))
    swap_badge(j, b, site, done)
    if not done:
        raise SystemExit("nada trocado (já é a tampa do EX2?)")
    save(out, j, b)
    print("\n".join("  " + d for d in done))
    print("gravado", out, "(rodar pack_glb.py para tirar os dados velhos)")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3] if len(sys.argv) > 3 else sys.argv[1])
