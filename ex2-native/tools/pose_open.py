"""Cópia do .glb com as animações paradas no ponto mais aberto (portas abertas): para procurar
buracos que só aparecem com a porta aberta (ipk_doors_blender.py usa) e para renders de teste.

   python pose_open.py car.glb car_aberto.glb doorFL,doorFR,doorRL,doorRR"""
import sys, numpy as np
from fix_frunk import load, save
from fix_interior import read_acc as _ra


def read_acc(j, b, i):
    v = _ra(j, b, i).astype(np.float64); a = j["accessors"][i]
    if a.get("normalized") or (a["componentType"] in (5120, 5122) and a["type"] == "VEC4"):
        v /= {5120: 127, 5121: 255, 5122: 32767, 5123: 65535}[a["componentType"]]
    return v
src, dst, names = sys.argv[1], sys.argv[2], sys.argv[3].split(",")   # noqa
j, b = load(src)
for a in j["animations"]:
    if a["name"] not in names: continue
    # instante de abertura máxima: onde a rotação mais se afasta do início
    best_t = None; best = -1
    for c in a["channels"]:
        s = a["samplers"][c["sampler"]]
        if c["target"]["path"] != "rotation": continue
        T = read_acc(j, b, s["input"]).reshape(-1); V = read_acc(j, b, s["output"]).astype(np.float64)
        dev = 1 - np.abs((V * V[0]).sum(1))
        i = int(dev.argmax())
        if dev[i] > best: best, best_t = dev[i], T[i]
    for c in a["channels"]:
        s = a["samplers"][c["sampler"]]; T = read_acc(j, b, s["input"]).reshape(-1); V = read_acc(j, b, s["output"]).astype(np.float64)
        i = int(np.abs(T - best_t).argmin()); n = j["nodes"][c["target"]["node"]]
        if s.get("interpolation") == "CUBICSPLINE": V = V[1::3]
        n.pop("matrix", None); n[c["target"]["path"]] = [float(x) for x in V[i]]
    print(a["name"], "aberto em t=%.2f" % best_t)
j.pop("animations", None)
save(dst, j, b)
