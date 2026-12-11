#!/usr/bin/env python3
"""
Gera e valida os dois arquivos binários 100% constantes pré-assados em assets/:
  - assets/ibl-studio.bin (1.047.660 bytes): cubo de reflexos de estúdio (FACE=128, LEVELS=5, variant=0)
    + 27 floats de harmônicos esféricos (formato exato de IblBake.kt).
  - assets/noise-512.bin  (1.048.576 bytes): textura RGBA8 512x512 de ruído/Voronoi/estrelas
    (formato exato de Scenery.computeNoise(512)).

Uso: python ex2-native/tools/prebake_assets.py
"""

from __future__ import annotations

import math
import pathlib
import struct
import time
import numpy as np
from PIL import Image

ROOT = pathlib.Path(__file__).resolve().parent.parent
ASSETS = ROOT / "app" / "src" / "main" / "assets"

FACE = 128
LEVELS = 5
EW = 512
EH = 256
NOISE = 512


# ==============================================================================
# 1) Scenery.computeNoise(512) -> assets/noise-512.bin
# ==============================================================================

def _hp_vec(x: np.ndarray, y: np.ndarray, p: int, s: int) -> np.ndarray:
    """Port vetorizado exato (aritmética int32/uint32 idêntica à JVM/Kotlin) de Scenery.hp."""
    xx = np.mod(x, p).astype(np.uint32)
    yy = np.mod(y, p).astype(np.uint32)
    s_u = np.uint32(s & 0xFFFFFFFF)
    h = (xx * np.uint32(374761393) + yy * np.uint32(668265263) + s_u * np.uint32(1442695041)).astype(np.uint32)
    h = ((h ^ (h >> np.uint32(13))) * np.uint32(1274126177)).astype(np.uint32)
    h = (h ^ (h >> np.uint32(16))) & np.uint32(0xFFFFFF)
    return h.astype(np.float32) / np.float32(16777215.0)


def _hp_scalar(x: int, y: int, p: int, s: int) -> float:
    xx = ((x % p) + p) % p
    yy = ((y % p) + p) % p
    h = (xx * 374761393 + yy * 668265263 + s * 1442695041) & 0xFFFFFFFF
    h = ((h ^ (h >> 13)) * 1274126177) & 0xFFFFFFFF
    return ((h ^ (h >> 16)) & 0xFFFFFF) / 16777215.0


def _vn_vec(u: np.ndarray, v: np.ndarray, p: int, s: int) -> np.ndarray:
    x = u * np.float32(p)
    y = v * np.float32(p)
    ix = np.floor(x).astype(np.int32)
    iy = np.floor(y).astype(np.int32)
    fx = (x - ix.astype(np.float32)).astype(np.float32)
    fy = (y - iy.astype(np.float32)).astype(np.float32)
    fx = (fx * fx * (np.float32(3.0) - np.float32(2.0) * fx)).astype(np.float32)
    fy = (fy * fy * (np.float32(3.0) - np.float32(2.0) * fy)).astype(np.float32)
    v00 = _hp_vec(ix, iy, p, s)
    v10 = _hp_vec(ix + 1, iy, p, s)
    v01 = _hp_vec(ix, iy + 1, p, s)
    v11 = _hp_vec(ix + 1, iy + 1, p, s)
    a = v00 + (v10 - v00) * fx
    b = v01 + (v11 - v01) * fx
    return (a + (b - a) * fy).astype(np.float32)


def _smooth_vec(a: float, b: float, x: np.ndarray) -> np.ndarray:
    t = np.clip((x - np.float32(a)) / np.float32(b - a), np.float32(0.0), np.float32(1.0))
    return (t * t * (np.float32(3.0) - np.float32(2.0) * t)).astype(np.float32)


def generate_noise(n: int = NOISE) -> bytes:
    ys, xs = np.mgrid[0:n, 0:n]
    xs_i = xs.astype(np.int32)
    ys_i = ys.astype(np.int32)
    u = ((xs.astype(np.float32) + np.float32(0.5)) / np.float32(n)).astype(np.float32)
    v = ((ys.astype(np.float32) + np.float32(0.5)) / np.float32(n)).astype(np.float32)

    # R: fbm de 5 oitavas
    f = np.zeros((n, n), dtype=np.float32)
    amp = np.float32(0.5)
    per = 8
    for o in range(5):
        f = (f + amp * _vn_vec(u, v, per, 3 + o)).astype(np.float32)
        amp = np.float32(amp * 0.5)
        per *= 2
    f = (f / np.float32(0.96875)).astype(np.float32)

    # G: grão fino
    g = (_vn_vec(u, v, 128, 11) * np.float32(0.6) + _vn_vec(u, v, 256, 13) * np.float32(0.4)).astype(np.float32)

    # B: rachaduras Voronoi (cells = 8)
    cells = 8
    cx = np.zeros((cells, cells), dtype=np.float32)
    cy = np.zeros((cells, cells), dtype=np.float32)
    for j in range(cells):
        for i in range(cells):
            cx[j, i] = np.float32((i + 0.075 + 0.85 * _hp_scalar(i, j, cells, 7)) / cells)
            cy[j, i] = np.float32((j + 0.075 + 0.85 * _hp_scalar(i, j, cells, 19)) / cells)
    gi = np.floor(u * np.float32(cells)).astype(np.int32)
    gj = np.floor(v * np.float32(cells)).astype(np.int32)
    d1 = np.full((n, n), np.float32(9.0), dtype=np.float32)
    d2 = np.full((n, n), np.float32(9.0), dtype=np.float32)
    for dj in (-1, 0, 1):
        for di in (-1, 0, 1):
            ii = gi + di
            jj = gj + dj
            wi = np.mod(ii, cells)
            wj = np.mod(jj, cells)
            px = cx[wj, wi] + np.floor(ii.astype(np.float32) / np.float32(cells))
            py = cy[wj, wi] + np.floor(jj.astype(np.float32) / np.float32(cells))
            dx = (px - u) * np.float32(cells)
            dy = (py - v) * np.float32(cells)
            d = np.sqrt(dx * dx + dy * dy).astype(np.float32)
            less1 = d < d1
            less2 = (~less1) & (d < d2)
            d2 = np.where(less1, d1, np.where(less2, d, d2))
            d1 = np.where(less1, d, d1)
    crack = (np.float32(1.0) - _smooth_vec(0.0, 0.06, d2 - d1)).astype(np.float32)

    # A: estrelas
    sx = xs_i // 4
    sy = ys_i // 4
    sr = _hp_vec(sx, sy, n // 4, 29)
    ox = sx * 4 + 1 + (_hp_vec(sx, sy, n // 4, 31) * np.float32(2.0)).astype(np.int32)
    oy = sy * 4 + 1 + (_hp_vec(sx, sy, n // 4, 37) * np.float32(2.0)).astype(np.int32)
    dd = np.abs(xs_i - ox) + np.abs(ys_i - oy)
    b = (np.float32(0.35) + np.float32(0.65) * ((sr - np.float32(0.955)) / np.float32(0.045))).astype(np.float32)
    star = np.where(
        sr > np.float32(0.955),
        np.where(dd == 0, b, np.where(dd == 1, b * np.float32(0.22), np.float32(0.0))),
        np.float32(0.0),
    )

    out = np.empty((n, n, 4), dtype=np.uint8)
    out[..., 0] = (np.clip(f, 0.0, 1.0) * np.float32(255.0)).astype(np.uint8)
    out[..., 1] = (np.clip(g, 0.0, 1.0) * np.float32(255.0)).astype(np.uint8)
    out[..., 2] = (crack * np.float32(255.0)).astype(np.uint8)
    out[..., 3] = (star * np.float32(255.0)).astype(np.uint8)
    return out.tobytes()


def verify_noise(data: bytes, n: int = NOISE) -> None:
    assert len(data) == n * n * 4, f"Tamanho inválido: {len(data)}"
    # Confere 20 pixels espalhados contra port escalar literal de Scenery.computeNoise
    cells = 8
    cx = [(i + 0.075 + 0.85 * _hp_scalar(i, j, cells, 7)) / cells for j in range(cells) for i in range(cells)]
    cy = [(j + 0.075 + 0.85 * _hp_scalar(i, j, cells, 19)) / cells for j in range(cells) for i in range(cells)]

    def smooth(a: float, b: float, x: float) -> float:
        t = max(0.0, min(1.0, (x - a) / (b - a)))
        return t * t * (3.0 - 2.0 * t)

    def vn_s(u: float, v: float, p: int, s: int) -> float:
        x = u * p
        y = v * p
        ix = math.floor(x)
        iy = math.floor(y)
        fx = x - ix
        fy = y - iy
        fx = fx * fx * (3.0 - 2.0 * fx)
        fy = fy * fy * (3.0 - 2.0 * fy)
        a = _hp_scalar(ix, iy, p, s) + (_hp_scalar(ix + 1, iy, p, s) - _hp_scalar(ix, iy, p, s)) * fx
        b = _hp_scalar(ix, iy + 1, p, s) + (_hp_scalar(ix + 1, iy + 1, p, s) - _hp_scalar(ix, iy + 1, p, s)) * fx
        return a + (b - a) * fy

    max_diff = 0
    for y, x in [(0, 0), (1, 2), (17, 93), (64, 128), (255, 255), (300, 411), (511, 511), (123, 456), (400, 12)]:
        u = (x + 0.5) / n
        v = (y + 0.5) / n
        f = 0.0
        a = 0.5
        p = 8
        for o in range(5):
            f += a * vn_s(u, v, p, 3 + o)
            a *= 0.5
            p *= 2
        f /= 0.96875
        g = vn_s(u, v, 128, 11) * 0.6 + vn_s(u, v, 256, 13) * 0.4
        gi = math.floor(u * cells)
        gj = math.floor(v * cells)
        d1 = 9.0
        d2 = 9.0
        for dj in (-1, 0, 1):
            for di in (-1, 0, 1):
                ii = gi + di
                jj = gj + dj
                wi = ((ii % cells) + cells) % cells
                wj = ((jj % cells) + cells) % cells
                px = cx[wj * cells + wi] + math.floor(ii / cells)
                py = cy[wj * cells + wi] + math.floor(jj / cells)
                dx = (px - u) * cells
                dy = (py - v) * cells
                d = math.sqrt(dx * dx + dy * dy)
                if d < d1:
                    d2 = d1
                    d1 = d
                elif d < d2:
                    d2 = d
        crack = 1.0 - smooth(0.0, 0.06, d2 - d1)
        sx = x // 4
        sy = y // 4
        sr = _hp_scalar(sx, sy, n // 4, 29)
        star = 0.0
        if sr > 0.955:
            ox = sx * 4 + 1 + int(_hp_scalar(sx, sy, n // 4, 31) * 2.0)
            oy = sy * 4 + 1 + int(_hp_scalar(sx, sy, n // 4, 37) * 2.0)
            dd = abs(x - ox) + abs(y - oy)
            b = 0.35 + 0.65 * ((sr - 0.955) / 0.045)
            star = b if dd == 0 else (b * 0.22 if dd == 1 else 0.0)
        exp = [int(max(0.0, min(1.0, f)) * 255), int(max(0.0, min(1.0, g)) * 255), int(crack * 255), int(star * 255)]
        idx = (y * n + x) * 4
        got = list(data[idx : idx + 4])
        for c in range(4):
            max_diff = max(max_diff, abs(got[c] - exp[c]))
    assert max_diff <= 1, f"Divergência excessiva em noise-512.bin: max_diff={max_diff}"
    print(f"[OK] noise-512.bin validado ({len(data):,} bytes, max_diff vs escalar = {max_diff} LSB)")


# ==============================================================================
# 2) IblBake.studio() + IblBake.bake() -> assets/ibl-studio.bin
# ==============================================================================

def _norm3(x: float, y: float, z: float) -> np.ndarray:
    l = math.sqrt(x * x + y * y + z * z)
    return np.array([x / l, y / l, z / l], dtype=np.float32)


def _studio(sky_path: pathlib.Path) -> tuple[np.ndarray, np.ndarray]:
    """Port exato de IblBake.studio(sky) com sky-day.jpg reduzido para 512x256."""
    im = Image.open(sky_path).convert("RGB")
    if im.size != (EW, EH):
        im = im.resize((EW, EH), Image.Resampling.BILINEAR)
    rgb = np.asarray(im, dtype=np.float32)  # (EH, EW, 3), 0..255

    lin = np.power((rgb / np.float32(255.0) + np.float32(0.055)) / np.float32(1.055), np.float32(2.4)).astype(np.float32)
    y0 = np.minimum(lin, np.float32(0.97))
    A = np.float32(2.43) * y0 - np.float32(2.51)
    B = np.float32(0.59) * y0 - np.float32(0.03)
    C = np.float32(0.14) * y0
    inv = ((-B - np.sqrt(np.maximum(B * B - np.float32(4.0) * A * C, np.float32(0.0)))) / (np.float32(2.0) * A)).astype(np.float32)

    jj, ii = np.mgrid[0:EH, 0:EW]
    u = (ii.astype(np.float64) + 0.5) / EW
    v = (jj.astype(np.float64) + 0.5) / EH
    th = math.pi * v
    ph = (u - 0.5) * 2.0 * math.pi
    dx = (np.sin(ph) * np.sin(th)).astype(np.float32)
    dy = np.cos(th).astype(np.float32)
    dz = (-np.cos(ph) * np.sin(th)).astype(np.float32)

    fill1 = _norm3(5.0, 3.5, 6.0)
    fill2 = _norm3(-6.0, 2.5, -3.0)

    def panel(c: np.ndarray, wide: float, tall: float) -> np.ndarray:
        horiz = np.maximum(np.sqrt(dx * dx + dz * dz), np.float32(1e-4))
        ch = np.float32(math.sqrt(float(c[0] * c[0] + c[2] * c[2])))
        dot = np.clip((dx * c[0] + dz * c[2]) / (horiz * ch), np.float32(-1.0), np.float32(1.0))
        d_az = np.arccos(dot)
        d_el = np.abs(np.arcsin(np.clip(dy, np.float32(-1.0), np.float32(1.0))) - np.float32(math.asin(float(c[1]))))
        ea = np.float32(1.0) - np.clip((d_az / np.float32(wide) - np.float32(0.8)) / np.float32(0.2), np.float32(0.0), np.float32(1.0))
        ee = np.float32(1.0) - np.clip((d_el / np.float32(tall) - np.float32(0.8)) / np.float32(0.2), np.float32(0.0), np.float32(1.0))
        return (ea * ee).astype(np.float32)

    add = (
        np.clip((dy - np.float32(0.80)) / np.float32(0.08), np.float32(0.0), np.float32(1.0)) * np.float32(5.0)
        + panel(fill1, 0.55, 0.10) * np.float32(6.0)
        + panel(fill2, 0.45, 0.08) * np.float32(3.5)
    ).astype(np.float32)

    px = (inv * np.float32(0.45) + add[..., None]).astype(np.float32)  # (EH, EW, 3)

    # Harmônicos esféricos (27 floats)
    dw = (np.sin(th) * (math.pi / EH) * (2.0 * math.pi / EW)).astype(np.float32)
    basis = [
        np.full_like(dx, np.float32(0.282095)),
        np.float32(0.488603) * dy,
        np.float32(0.488603) * dz,
        np.float32(0.488603) * dx,
        np.float32(1.092548) * dx * dy,
        np.float32(1.092548) * dy * dz,
        np.float32(0.315392) * (np.float32(3.0) * dz * dz - np.float32(1.0)),
        np.float32(1.092548) * dx * dz,
        np.float32(0.546274) * (dx * dx - dy * dy),
    ]
    k_base = [0.282095, 0.488603, 0.488603, 0.488603, 1.092548, 1.092548, 0.315392, 1.092548, 0.546274]
    band = [1.0, 2.0 / 3.0, 2.0 / 3.0, 2.0 / 3.0, 0.25, 0.25, 0.25, 0.25, 0.25]
    sh = np.zeros(27, dtype=np.float32)
    for q in range(9):
        w_q = (basis[q] * dw)[..., None]  # (EH, EW, 1)
        acc = (px * w_q).sum(axis=(0, 1), dtype=np.float64)
        scale = band[q] * k_base[q]
        sh[q * 3 : q * 3 + 3] = (acc * scale).astype(np.float32)
    return px, sh


def _build_pyramid(px: np.ndarray) -> list[np.ndarray]:
    pyr = [px]
    while pyr[-1].shape[0] > 2:
        a = pyr[-1]
        h2, w2 = a.shape[0] // 2, a.shape[1] // 2
        o = ((a[0::2, 0::2] + a[0::2, 1::2] + a[1::2, 0::2] + a[1::2, 1::2]) * np.float32(0.25)).astype(np.float32)
        assert o.shape == (h2, w2, 3)
        pyr.append(o)
    return pyr


def _sample_level_vec(lv: np.ndarray, dx: np.ndarray, dy: np.ndarray, dz: np.ndarray) -> np.ndarray:
    h, w, _ = lv.shape
    th = np.arccos(np.clip(dy, np.float32(-1.0), np.float32(1.0)))
    ph = np.arctan2(dx, -dz)
    fu = (ph / np.float32(2.0 * math.pi) + np.float32(0.5)) * np.float32(w) - np.float32(0.5)
    fv = np.clip(th / np.float32(math.pi) * np.float32(h) - np.float32(0.5), np.float32(0.0), np.float32(h - 1))
    x0f = np.floor(fu)
    y0f = np.floor(fv)
    y0 = np.clip(y0f.astype(np.int32), 0, h - 1)
    y1 = np.minimum(y0 + 1, h - 1)
    tx = (fu - x0f).astype(np.float32)[..., None]
    ty = (fv - y0f).astype(np.float32)[..., None]
    x0 = np.mod(x0f.astype(np.int32), w)
    x1 = np.mod(x0 + 1, w)
    a = lv[y0, x0] * (np.float32(1.0) - tx) + lv[y0, x1] * tx
    b = lv[y1, x0] * (np.float32(1.0) - tx) + lv[y1, x1] * tx
    return (a * (np.float32(1.0) - ty) + b * ty).astype(np.float32)


def _sample_pyr_vec(pyr: list[np.ndarray], dx: np.ndarray, dy: np.ndarray, dz: np.ndarray, lod: np.ndarray) -> np.ndarray:
    max_l = len(pyr) - 1
    l = np.clip(lod, np.float32(0.0), np.float32(max_l))
    l0 = np.floor(l).astype(np.int32)
    l1 = np.minimum(l0 + 1, max_l)
    t = (l - l0.astype(np.float32)).astype(np.float32)
    out = np.zeros(dx.shape + (3,), dtype=np.float32)
    for idx in range(len(pyr)):
        m0 = l0 == idx
        if np.any(m0):
            s0 = _sample_level_vec(pyr[idx], dx[m0], dy[m0], dz[m0])
            out[m0] += s0 * (np.float32(1.0) - t[m0])[..., None]
        m1 = (l1 == idx) & (t > np.float32(0.0))
        if np.any(m1):
            s1 = _sample_level_vec(pyr[idx], dx[m1], dy[m1], dz[m1])
            out[m1] += s1 * t[m1][..., None]
    return out


def _face_dirs(size: int) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Direções (6, size, size) com variant = 0 (OpenGL +X -X +Y -Y +Z -Z)."""
    yy, xx = np.mgrid[0:size, 0:size]
    s = (np.float32(2.0) * (xx.astype(np.float32) + np.float32(0.5)) / np.float32(size) - np.float32(1.0)).astype(np.float32)
    t = (np.float32(2.0) * (yy.astype(np.float32) + np.float32(0.5)) / np.float32(size) - np.float32(1.0)).astype(np.float32)
    ones = np.ones_like(s)
    dx = np.stack([ones, -ones, s, s, s, -s], axis=0)
    dy = np.stack([-t, -t, ones, -ones, -t, -t], axis=0)
    dz = np.stack([-s, s, t, -t, ones, -ones], axis=0)
    inv_l = np.float32(1.0) / np.sqrt(dx * dx + dy * dy + dz * dz)
    return (dx * inv_l).astype(np.float32), (dy * inv_l).astype(np.float32), (dz * inv_l).astype(np.float32)


def generate_ibl(sky_path: pathlib.Path) -> tuple[bytes, np.ndarray, list[np.ndarray]]:
    px, sh = _studio(sky_path)
    pyr = _build_pyramid(px)
    texel_omega0 = np.float32(4.0 * math.pi / (EW * EH))
    n = 96
    hx = np.array([(i + 0.5) / n for i in range(n)], dtype=np.float32)
    hy_list = []
    for i in range(n):
        b = i
        r = 0.0
        f = 0.5
        while b > 0:
            if b & 1:
                r += f
            b >>= 1
            f *= 0.5
        hy_list.append(r)
    hy = np.array(hy_list, dtype=np.float32)

    levels_half: list[np.ndarray] = []
    for lvl in range(LEVELS):
        size = FACE >> lvl
        nx, ny, nz = _face_dirs(size)
        if lvl == 0:
            acc = _sample_level_vec(pyr[0], nx, ny, nz)
        else:
            rough = np.float32(1.0 - math.sqrt(1.0 - lvl / (LEVELS - 1.0)))
            a = np.float32(rough * rough)
            a2 = np.float32(a * a)
            use_z = np.abs(nz) < np.float32(0.999)
            upx = np.where(use_z, np.float32(0.0), np.float32(1.0))
            upz = np.where(use_z, np.float32(1.0), np.float32(0.0))
            tx = (-upz * ny).astype(np.float32)
            tyy = (upz * nx - upx * nz).astype(np.float32)
            tz = (upx * ny).astype(np.float32)
            inv_tl = np.float32(1.0) / np.sqrt(tx * tx + tyy * tyy + tz * tz)
            tx *= inv_tl
            tyy *= inv_tl
            tz *= inv_tl
            bx = (ny * tz - nz * tyy).astype(np.float32)
            by = (nz * tx - nx * tz).astype(np.float32)
            bz = (nx * tyy - ny * tx).astype(np.float32)

            acc = np.zeros((6, size, size, 3), dtype=np.float32)
            wsum = np.zeros((6, size, size), dtype=np.float32)
            pi_f = np.float32(math.pi)
            ln2_f = np.float32(math.log(2.0))
            for i in range(n):
                phi = np.float32(2.0 * math.pi * float(hx[i]))
                cos_t = np.float32(math.sqrt((1.0 - float(hy[i])) / (1.0 + (float(a2) - 1.0) * float(hy[i]))))
                sin_t = np.float32(math.sqrt(max(0.0, 1.0 - float(cos_t) * float(cos_t))))
                hxl = np.float32(float(sin_t) * math.cos(float(phi)))
                hyl = np.float32(float(sin_t) * math.sin(float(phi)))
                hX = tx * hxl + bx * hyl + nx * cos_t
                hY = tyy * hxl + by * hyl + ny * cos_t
                hZ = tz * hxl + bz * hyl + nz * cos_t
                noh = cos_t
                lx = np.float32(2.0) * noh * hX - nx
                ly = np.float32(2.0) * noh * hY - ny
                lz = np.float32(2.0) * noh * hZ - nz
                nol = nx * lx + ny * ly + nz * lz
                pos = nol > np.float32(0.0)
                if not np.any(pos):
                    continue
                dd = float(noh) * float(noh) * (float(a2) - 1.0) + 1.0
                D = float(a2) / (math.pi * dd * dd)
                pdf = D / 4.0
                omega_s = 1.0 / (n * pdf + 1e-6)
                lod_val = np.float32(max(0.0, 0.5 * (math.log(omega_s / float(texel_omega0)) / math.log(2.0)) + 1.0))
                lod_arr = np.full(int(pos.sum()), lod_val, dtype=np.float32)
                sampled = _sample_pyr_vec(pyr, lx[pos], ly[pos], lz[pos], lod_arr)
                acc[pos] += sampled * nol[pos][..., None]
                wsum[pos] += nol[pos]
            mask = wsum > np.float32(0.0)
            acc[mask] /= wsum[mask][..., None]

        rgba = np.empty((6, size, size, 4), dtype=np.float16)
        rgba[..., :3] = acc.astype(np.float16)
        rgba[..., 3] = np.float16(1.0)
        levels_half.append(rgba)

    chunks = [sh.astype("<f4").tobytes()]
    for rgba in levels_half:
        chunks.append(rgba.astype("<f2").tobytes())
    return b"".join(chunks), sh, pyr


def verify_ibl(data: bytes, sh: np.ndarray, pyr: list[np.ndarray]) -> None:
    sizes = [6 * (FACE >> i) * (FACE >> i) * 4 for i in range(LEVELS)]
    expected_len = 27 * 4 + sum(sizes) * 2
    assert len(data) == expected_len, f"Tamanho inválido: {len(data)} != {expected_len}"
    sh_read = struct.unpack("<27f", data[:108])
    assert all(math.isfinite(x) and abs(x) <= 100.0 for x in sh_read), f"SH inválido: {sh_read}"

    # Verifica amostra de texels em todos os níveis (0..4) contra port escalar literal de IblBake.kt
    texel_omega0 = 4.0 * math.pi / (EW * EH)
    n = 96
    hx = [(i + 0.5) / n for i in range(n)]
    hy = []
    for i in range(n):
        b, r, f = i, 0.0, 0.5
        while b > 0:
            if b & 1:
                r += f
            b >>= 1
            f *= 0.5
        hy.append(r)

    def sample_lv_s(lv: np.ndarray, dx: float, dy: float, dz: float, out: list[float], wgt: float) -> None:
        h, w, _ = lv.shape
        th = math.acos(max(-1.0, min(1.0, dy)))
        ph = math.atan2(dx, -dz)
        fu = (ph / (2.0 * math.pi) + 0.5) * w - 0.5
        fv = max(0.0, min(h - 1.0, th / math.pi * h - 0.5))
        x0f = math.floor(fu)
        y0 = max(0, min(h - 1, math.floor(fv)))
        y1 = min(y0 + 1, h - 1)
        tx = fu - x0f
        ty = fv - math.floor(fv)
        x0 = ((int(x0f) % w) + w) % w
        x1 = (x0 + 1) % w
        for c in range(3):
            a = float(lv[y0, x0, c]) * (1.0 - tx) + float(lv[y0, x1, c]) * tx
            b = float(lv[y1, x0, c]) * (1.0 - tx) + float(lv[y1, x1, c]) * tx
            out[c] += (a * (1.0 - ty) + b * ty) * wgt

    def sample_s(dx: float, dy: float, dz: float, lod: float, out: list[float], wgt: float) -> None:
        l = max(0.0, min(len(pyr) - 1.0, lod))
        l0 = math.floor(l)
        l1 = min(l0 + 1, len(pyr) - 1)
        t = l - l0
        sample_lv_s(pyr[l0], dx, dy, dz, out, wgt * (1.0 - t))
        if t > 0.0:
            sample_lv_s(pyr[l1], dx, dy, dz, out, wgt * t)

    def face_dir_s(f: int, s: float, t: float) -> tuple[float, float, float]:
        if f == 0:
            ox, oy, oz = 1.0, -t, -s
        elif f == 1:
            ox, oy, oz = -1.0, -t, s
        elif f == 2:
            ox, oy, oz = s, 1.0, t
        elif f == 3:
            ox, oy, oz = s, -1.0, -t
        elif f == 4:
            ox, oy, oz = s, -t, 1.0
        else:
            ox, oy, oz = -s, -t, -1.0
        l = math.sqrt(ox * ox + oy * oy + oz * oz)
        return ox / l, oy / l, oz / l

    offset = 108
    max_err = 0.0
    for lvl in range(LEVELS):
        size = FACE >> lvl
        lv_arr = np.frombuffer(data, dtype="<f2", count=sizes[lvl], offset=offset).reshape(6, size, size, 4)
        offset += sizes[lvl] * 2
        assert np.all(np.isfinite(lv_arr)), f"NaN/Inf no nível {lvl}"
        assert np.all(lv_arr[..., 3] == np.float16(1.0)), f"Alpha != 1 no nível {lvl}"
        rough = 0.0 if lvl == 0 else (1.0 - math.sqrt(1.0 - lvl / (LEVELS - 1.0)))
        a = rough * rough
        a2 = a * a
        for f, y, x in [(0, 0, 0), (2, size // 2, size // 2), (4, size - 1, size // 3), (5, size // 3, size - 1)]:
            s = 2.0 * (x + 0.5) / size - 1.0
            t = 2.0 * (y + 0.5) / size - 1.0
            nx, ny, nz = face_dir_s(f, s, t)
            acc = [0.0, 0.0, 0.0]
            if lvl == 0:
                sample_s(nx, ny, nz, 0.0, acc, 1.0)
            else:
                upx, upz = (0.0, 1.0) if abs(nz) < 0.999 else (1.0, 0.0)
                tx, tyy, tz = -upz * ny, upz * nx - upx * nz, upx * ny
                tl = math.sqrt(tx * tx + tyy * tyy + tz * tz)
                tx, tyy, tz = tx / tl, tyy / tl, tz / tl
                bx, by, bz = ny * tz - nz * tyy, nz * tx - nx * tz, nx * tyy - ny * tx
                wsum = 0.0
                for i in range(n):
                    phi = 2.0 * math.pi * hx[i]
                    cos_t = math.sqrt((1.0 - hy[i]) / (1.0 + (a2 - 1.0) * hy[i]))
                    sin_t = math.sqrt(max(0.0, 1.0 - cos_t * cos_t))
                    hxl, hyl = sin_t * math.cos(phi), sin_t * math.sin(phi)
                    hX = tx * hxl + bx * hyl + nx * cos_t
                    hY = tyy * hxl + by * hyl + ny * cos_t
                    hZ = tz * hxl + bz * hyl + nz * cos_t
                    lx = 2.0 * cos_t * hX - nx
                    ly = 2.0 * cos_t * hY - ny
                    lz = 2.0 * cos_t * hZ - nz
                    nol = nx * lx + ny * ly + nz * lz
                    if nol <= 0.0:
                        continue
                    dd = cos_t * cos_t * (a2 - 1.0) + 1.0
                    D = a2 / (math.pi * dd * dd)
                    pdf = D / 4.0
                    omega_s = 1.0 / (n * pdf + 1e-6)
                    lod = max(0.0, 0.5 * (math.log(omega_s / texel_omega0) / math.log(2.0)) + 1.0)
                    sample_s(lx, ly, lz, lod, acc, nol)
                    wsum += nol
                if wsum > 0.0:
                    acc = [c / wsum for c in acc]
            got = [float(lv_arr[f, y, x, c]) for c in range(3)]
            exp_h = [float(np.float16(acc[c])) for c in range(3)]
            for c in range(3):
                max_err = max(max_err, abs(got[c] - exp_h[c]))
    assert max_err < 1e-2, f"Erro excessivo em ibl-studio.bin: {max_err}"
    print(f"[OK] ibl-studio.bin validado ({len(data):,} bytes, SH0=({sh[0]:.4f}, {sh[1]:.4f}, {sh[2]:.4f}), max_err vs escalar = {max_err:.6f})")


def main() -> None:
    t0 = time.perf_counter()
    noise_data = generate_noise(NOISE)
    verify_noise(noise_data, NOISE)
    noise_out = ASSETS / "noise-512.bin"
    noise_out.write_bytes(noise_data)
    print(f"Gravado: {noise_out} ({time.perf_counter() - t0:.2f} s)")

    t1 = time.perf_counter()
    sky_path = ASSETS / "sky-day.jpg"
    ibl_data, sh, pyr = generate_ibl(sky_path)
    verify_ibl(ibl_data, sh, pyr)
    ibl_out = ASSETS / "ibl-studio.bin"
    ibl_out.write_bytes(ibl_data)
    print(f"Gravado: {ibl_out} ({time.perf_counter() - t1:.2f} s)")


if __name__ == "__main__":
    main()
