# Gera os pontos de CarHull.kt: python tools/car_hull.py app/src/main/assets/car.glb saida.txt
import sys,json,struct,numpy as np
fn=sys.argv[1]; d=open(fn,'rb').read()
jl=struct.unpack_from('<I',d,12)[0]; j=json.loads(d[20:20+jl]); bin0=20+jl+8
acc=j['accessors']; bv=j['bufferViews']
CT={5126:np.float32,5123:np.uint16,5121:np.uint8,5122:np.int16,5120:np.int8,5125:np.uint32}
NC={'SCALAR':1,'VEC2':2,'VEC3':3,'VEC4':4}
def read(i):
    a=acc[i]; b=bv[a['bufferView']]; dt=np.dtype(CT[a['componentType']]); n=NC[a['type']]
    off=bin0+b.get('byteOffset',0)+a.get('byteOffset',0); stride=b.get('byteStride',dt.itemsize*n)
    raw=np.frombuffer(d,dtype=np.uint8,count=stride*(a['count']-1)+dt.itemsize*n,offset=off)
    out=np.lib.stride_tricks.as_strided(raw,shape=(a['count'],dt.itemsize*n),strides=(stride,1)).copy().view(dt).reshape(a['count'],n).astype(np.float64)
    if a.get('normalized'):
        out/= {np.int16:32767.,np.uint16:65535.,np.int8:127.,np.uint8:255.}[CT[a['componentType']]]
    return out
def mat(n):
    if 'matrix' in n: return np.array(n['matrix']).reshape(4,4).T
    t=np.array(n.get('translation',[0,0,0])); r=n.get('rotation',[0,0,0,1]); s=np.array(n.get('scale',[1,1,1]))
    x,y,z,w=r
    R=np.array([[1-2*(y*y+z*z),2*(x*y-z*w),2*(x*z+y*w)],[2*(x*y+z*w),1-2*(x*x+z*z),2*(y*z-x*w)],[2*(x*z-y*w),2*(y*z+x*w),1-2*(x*x+y*y)]])
    M=np.eye(4); M[:3,:3]=R*s; M[:3,3]=t; return M
pts=[]; names=[]
def walk(i,P):
    n=j['nodes'][i]; M=P@mat(n)
    if 'mesh' in n:
        for p in j['meshes'][n['mesh']]['primitives']:
            v=read(p['attributes']['POSITION']); v=(M[:3,:3]@v.T).T+M[:3,3]; (pts.append(v), names.append((n.get("name"),len(v)))) if n.get("name")!="Object_4" else None
    for c in n.get('children',[]): walk(c,M)
for r in j['scenes'][j.get('scene',0)]['nodes']: walk(r,np.eye(4))
P=np.concatenate(pts)
print("bbox min",P.min(0).round(3),"max",P.max(0).round(3), "n",len(P))
# support points in many directions
g=(1+5**.5)/2; N=160
i=np.arange(N)+.5; phi=np.arccos(1-2*i/N); th=2*np.pi*i/g
D=np.stack([np.cos(th)*np.sin(phi),np.cos(phi),np.sin(th)*np.sin(phi)],1)
idx=np.unique(np.argmax(P@D.T,axis=0))
S=P[idx]
print("support pts",len(S))
out=sys.argv[2] if len(sys.argv)>2 else None
if out:
    open(out,'w').write(",\n".join("%.3ff, %.3ff, %.3ff"%tuple(p) for p in S))
off=0
for (nm,c),v in zip(names,pts):
    mn=v.min(0); mx=v.max(0)
    if (np.abs(mn)>[1.1,9,2.3]).any() or (np.abs(mx)>[1.1,1.75,2.3]).any() or mn[1]<-0.1: print(nm, mn.round(2), mx.round(2))
