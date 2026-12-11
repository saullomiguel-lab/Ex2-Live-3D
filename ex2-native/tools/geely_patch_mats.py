# (usado antes do geely_tailgate_blender.py) python geely_patch_mats.py E22H.glb E22H_m.glb geely_site_mats.json
# adiciona materiais com nome a cada primitiva (o site aplica os materiais em tempo de execução)
import json, struct, sys
src, dst, mapf = sys.argv[1:4]
M = json.load(open(mapf))
b = open(src, 'rb').read(); n = struct.unpack_from('<I', b, 12)[0]; j = json.loads(b[20:20+n]); rest = b[20+n:]
mats = []; idx = {}
def mid(name):
    if name not in idx: idx[name] = len(mats); mats.append({'name': name})
    return idx[name]
for nd in j['nodes']:
    if 'mesh' not in nd: continue
    prims = j['meshes'][nd['mesh']]['primitives']
    names = M.get(nd.get('name'))
    for k, p in enumerate(prims):
        p['material'] = mid(names[k] if names and k < len(names) else 'UNK_' + nd.get('name', ''))
    if names and len(names) != len(prims): print('AVISO', nd['name'], len(names), len(prims))
j['materials'] = mats
js = json.dumps(j).encode(); js += b' ' * ((4 - len(js) % 4) % 4)
out = struct.pack('<III', 0x46546C67, 2, 12 + 8 + len(js) + len(rest)) + struct.pack('<II', len(js), 0x4E4F534A) + js + rest
open(dst, 'wb').write(out); print('ok', dst, len(mats))
