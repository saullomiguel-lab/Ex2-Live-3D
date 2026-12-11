package br.com.ex2.live3d

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Luz de reflexo da pintura (ambiente de estúdio) pré-assada no processador e empacotada em
 * assets/ibl-studio.bin (variant 0). Antes ela era filtrada pela placa de vídeo (IBLPrefilterContext)
 * ou assada em tempo de execução no ARM da central (40–90 s). Agora carrega direto do asset em poucos
 * milissegundos, mantendo o cálculo em CPU como fallback (variant != 0 ou asset ausente).
 *
 * Mesmo resultado do filtro da biblioteca: cubo de 128 px, 5 níveis de aspereza
 * (aspereza do nível = 1 − √(1 − nível/4), como o Filament lê), GGX com amostragem por importância.
 */
object IblBake {
    const val FACE = 128
    const val LEVELS = 5
    private const val EW = 512
    private const val EH = 256
    private const val ASSET_NAME = "ibl-studio.bin"

    class Baked(val sh: FloatArray, val levels: Array<ShortArray>)

    @Volatile private var baked: Baked? = null

    /** teste (emulador): bit 0 espelha x, bit 1 inverte as linhas das faces */
    @Volatile var variant = 0

    private fun cacheFile(ctx: Context) = File(ctx.filesDir, "ibl-v${BuildConfig.VERSION_CODE}-$variant.bin")

    /** pronto em memória, do asset pré-assado (variant 0), do cache ou calculado no CPU (fallback) */
    @Synchronized fun get(ctx: Context): Baked {
        baked?.let { return it }
        if (variant == 0) {
            val t0 = System.currentTimeMillis()
            loadAsset(ctx)?.let {
                baked = it
                Diag.mark("Luz ambiente carregada do asset ($ASSET_NAME) em ${System.currentTimeMillis() - t0} ms")
                return it
            }
        }
        val f = cacheFile(ctx)
        load(f)?.let { baked = it; return it }
        val t0 = System.currentTimeMillis()
        val sky = ctx.assets.open("sky-${World.FIXED_IBL}.jpg").use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4; inPreferredConfig = Bitmap.Config.ARGB_8888 })!!
        }
        val (px, sh) = studio(sky)
        sky.recycle()
        val b = Baked(sh, bake(px))
        save(f, b)
        ctx.filesDir.listFiles()?.filter { it.name.startsWith("ibl-v") && it != f }?.forEach { it.delete() }
        Diag.mark("Luz ambiente calculada no processador em ${System.currentTimeMillis() - t0} ms")
        baked = b
        return b
    }

    /** esquece (o botão "Reiniciar o 3D" apaga o cache e recarrega) */
    @Synchronized fun forget(ctx: Context) {
        baked = null
        ctx.filesDir.listFiles()?.filter { it.name.startsWith("ibl-v") }?.forEach { it.delete() }
    }

    /* ---------------- ambiente de estúdio (foto do céu escurecida + painéis de luz) ---------------- */

    private fun norm(x: Float, y: Float, z: Float): FloatArray { val l = sqrt(x * x + y * y + z * z); return floatArrayOf(x / l, y / l, z / l) }

    /**
     * Ambiente HDR para os reflexos: a foto do céu (devolvida à intensidade "real") escurecida,
     * mais três painéis de luz — um grande em cima e dois laterais nas direções das luzes de
     * preenchimento do site (5, 3.5, 6) e (-6, 2.5, -3). É isso que dá o brilho de verniz.
     * @return RGB linear (EW×EH×3) e a luz difusa em harmônicos esféricos (formato do Filament)
     */
    fun studio(sky: Bitmap): Pair<FloatArray, FloatArray> {
        val w = EW; val h = EH
        val src = Bitmap.createScaledBitmap(sky, w, h, true)
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        if (src !== sky) src.recycle()
        fun lin(c: Int) = ((c / 255f + .055f) / 1.055f).pow(2.4f)
        fun inv(y0: Float): Float { val y = min(y0, .97f); val A = 2.43f * y - 2.51f; val B = .59f * y - .03f; val C = .14f * y
            return (-B - sqrt(max(B * B - 4 * A * C, 0f))) / (2 * A) }
        val fill1 = norm(5f, 3.5f, 6f); val fill2 = norm(-6f, 2.5f, -3f)
        fun panel(d: FloatArray, c: FloatArray, wide: Float, tall: Float): Float {
            val horiz = sqrt(d[0] * d[0] + d[2] * d[2]).coerceAtLeast(1e-4f)
            val ch = sqrt(c[0] * c[0] + c[2] * c[2])
            val dot = ((d[0] * c[0] + d[2] * c[2]) / (horiz * ch)).coerceIn(-1f, 1f)
            val dAz = acos(dot)
            val dEl = kotlin.math.abs(kotlin.math.asin(d[1].coerceIn(-1f, 1f)) - kotlin.math.asin(c[1]))
            val ea = 1f - ((dAz / wide - .8f) / .2f).coerceIn(0f, 1f)
            val ee = 1f - ((dEl / tall - .8f) / .2f).coerceIn(0f, 1f)
            return ea * ee
        }
        val out = FloatArray(w * h * 3)
        val shAcc = FloatArray(27)
        val d = FloatArray(3)
        for (j in 0 until h) {
            val th = PI * (j + .5) / h
            val dw = (sin(th) * (PI / h) * (2 * PI / w)).toFloat()
            for (i in 0 until w) {
                dirOf((i + .5f) / w, (j + .5f) / h, d)
                val p = px[j * w + i]
                val add = ((d[1] - .80f) / .08f).coerceIn(0f, 1f) * 5f + panel(d, fill1, .55f, .10f) * 6f + panel(d, fill2, .45f, .08f) * 3.5f
                val r = inv(lin(p shr 16 and 255)) * .45f + add
                val g = inv(lin(p shr 8 and 255)) * .45f + add
                val b = inv(lin(p and 255)) * .45f + add
                val k = (j * w + i) * 3
                out[k] = r; out[k + 1] = g; out[k + 2] = b
                val x = d[0]; val y = d[1]; val z = d[2]
                val basis = floatArrayOf(.282095f, .488603f * y, .488603f * z, .488603f * x,
                    1.092548f * x * y, 1.092548f * y * z, .315392f * (3 * z * z - 1), 1.092548f * x * z, .546274f * (x * x - y * y))
                for (q in 0 until 9) { val f = basis[q] * dw; shAcc[q * 3] += r * f; shAcc[q * 3 + 1] += g * f; shAcc[q * 3 + 2] += b * f }
            }
        }
        // formato do Filament: convoluído com o cosseno (π, 2π/3, π/4), dividido por π, constantes da base embutidas
        val kBase = floatArrayOf(.282095f, .488603f, .488603f, .488603f, 1.092548f, 1.092548f, .315392f, 1.092548f, .546274f)
        val band = floatArrayOf(1f, 2f / 3f, 2f / 3f, 2f / 3f, .25f, .25f, .25f, .25f, .25f)
        return out to FloatArray(27) { shAcc[it] * band[it / 3] * kBase[it / 3] }
    }

    /** direção de um ponto da imagem panorâmica (u,v em 0..1, v = 0 em cima) */
    private fun dirOf(u: Float, v: Float, out: FloatArray) {
        val th = PI * v; val ph = (u - .5) * 2 * PI
        out[0] = (sin(ph) * sin(th)).toFloat(); out[1] = cos(th).toFloat(); out[2] = (-cos(ph) * sin(th)).toFloat()
    }

    /* ---------------- filtro (GGX) ---------------- */

    private class Level(val w: Int, val h: Int, val px: FloatArray)

    private fun pyramid(px: FloatArray): List<Level> {
        val l = arrayListOf(Level(EW, EH, px))
        while (l.last().h > 2) {
            val a = l.last(); val w = a.w / 2; val h = a.h / 2
            val o = FloatArray(w * h * 3)
            for (y in 0 until h) for (x in 0 until w) for (c in 0 until 3) {
                fun at(xx: Int, yy: Int) = a.px[(yy * a.w + xx) * 3 + c]
                o[(y * w + x) * 3 + c] = (at(2 * x, 2 * y) + at(2 * x + 1, 2 * y) + at(2 * x, 2 * y + 1) + at(2 * x + 1, 2 * y + 1)) * .25f
            }
            l.add(Level(w, h, o))
        }
        return l
    }

    private fun sampleLevel(lv: Level, dx: Float, dy: Float, dz: Float, out: FloatArray, wgt: Float) {
        val th = acos(dy.coerceIn(-1f, 1f)); val ph = atan2(dx, -dz)
        val fu = ((ph / (2 * PI.toFloat()) + .5f) * lv.w - .5f)
        val fv = (th / PI.toFloat() * lv.h - .5f).coerceIn(0f, lv.h - 1f)
        val x0f = floor(fu); val y0 = floor(fv).toInt().coerceIn(0, lv.h - 1); val y1 = min(y0 + 1, lv.h - 1)
        val tx = fu - x0f; val ty = fv - floor(fv)
        val x0 = ((x0f.toInt() % lv.w) + lv.w) % lv.w; val x1 = (x0 + 1) % lv.w
        val p = lv.px
        for (c in 0 until 3) {
            val a = p[(y0 * lv.w + x0) * 3 + c] * (1 - tx) + p[(y0 * lv.w + x1) * 3 + c] * tx
            val b = p[(y1 * lv.w + x0) * 3 + c] * (1 - tx) + p[(y1 * lv.w + x1) * 3 + c] * tx
            out[c] += (a * (1 - ty) + b * ty) * wgt
        }
    }

    private fun sample(pyr: List<Level>, dx: Float, dy: Float, dz: Float, lod: Float, out: FloatArray, wgt: Float) {
        val l = lod.coerceIn(0f, pyr.size - 1f)
        val l0 = floor(l).toInt(); val l1 = min(l0 + 1, pyr.size - 1); val t = l - l0
        sampleLevel(pyr[l0], dx, dy, dz, out, wgt * (1 - t))
        if (t > 0f) sampleLevel(pyr[l1], dx, dy, dz, out, wgt * t)
    }

    /** direção do texel (s,t em −1..1) da face f, convenção de cubo do OpenGL (+X −X +Y −Y +Z −Z) */
    private fun faceDir(f: Int, s: Float, t: Float, o: FloatArray) {
        when (f) {
            0 -> { o[0] = 1f; o[1] = -t; o[2] = -s }
            1 -> { o[0] = -1f; o[1] = -t; o[2] = s }
            2 -> { o[0] = s; o[1] = 1f; o[2] = t }
            3 -> { o[0] = s; o[1] = -1f; o[2] = -t }
            4 -> { o[0] = s; o[1] = -t; o[2] = 1f }
            else -> { o[0] = -s; o[1] = -t; o[2] = -1f }
        }
        if (variant and 1 != 0) o[0] = -o[0]
        val l = sqrt(o[0] * o[0] + o[1] * o[1] + o[2] * o[2]); o[0] /= l; o[1] /= l; o[2] /= l
    }

    private fun bake(px: FloatArray): Array<ShortArray> {
        val pyr = pyramid(px)
        val texelOmega0 = (4 * PI / (EW * EH)).toFloat()
        // pontos de Hammersley (iguais para todos os texels)
        val n = 96
        val hx = FloatArray(n) { (it + .5f) / n }
        val hy = FloatArray(n) { i -> var b = i; var r = 0f; var f = .5f; while (b > 0) { if (b and 1 != 0) r += f; b = b shr 1; f *= .5f }; r }
        val dir = FloatArray(3); val acc = FloatArray(3)
        return Array(LEVELS) { lvl ->
            val size = FACE shr lvl
            val data = ShortArray(6 * size * size * 4)
            val rough = if (lvl == 0) 0f else (1f - sqrt(1f - lvl / (LEVELS - 1f)))
            val a = rough * rough; val a2 = a * a
            for (f in 0 until 6) for (y in 0 until size) for (x in 0 until size) {
                val s = 2f * (x + .5f) / size - 1f
                val ty = if (variant and 2 != 0) size - 1 - y else y
                val t = 2f * (ty + .5f) / size - 1f
                faceDir(f, s, t, dir)
                acc[0] = 0f; acc[1] = 0f; acc[2] = 0f
                if (lvl == 0) {
                    sample(pyr, dir[0], dir[1], dir[2], 0f, acc, 1f)
                } else {
                    // base ortonormal em volta da normal (N = V = R, como o filtro da biblioteca)
                    val nx = dir[0]; val ny = dir[1]; val nz = dir[2]
                    val upx = if (kotlin.math.abs(nz) < .999f) 0f else 1f; val upz = if (kotlin.math.abs(nz) < .999f) 1f else 0f
                    // t = up × n
                    var tx = -upz * ny; var tyy = upz * nx - upx * nz; var tz = upx * ny
                    val tl = sqrt(tx * tx + tyy * tyy + tz * tz); tx /= tl; tyy /= tl; tz /= tl
                    val bx = ny * tz - nz * tyy; val by = nz * tx - nx * tz; val bz = nx * tyy - ny * tx
                    var wsum = 0f
                    for (i in 0 until n) {
                        val phi = 2f * PI.toFloat() * hx[i]
                        val cosT = sqrt((1f - hy[i]) / (1f + (a2 - 1f) * hy[i]))
                        val sinT = sqrt(max(0f, 1f - cosT * cosT))
                        val hxl = sinT * cos(phi); val hyl = sinT * sin(phi)
                        val hX = tx * hxl + bx * hyl + nx * cosT
                        val hY = tyy * hxl + by * hyl + ny * cosT
                        val hZ = tz * hxl + bz * hyl + nz * cosT
                        val noh = cosT
                        // L = 2(N·H)H − N
                        val lx = 2f * noh * hX - nx; val ly = 2f * noh * hY - ny; val lz = 2f * noh * hZ - nz
                        val nol = nx * lx + ny * ly + nz * lz
                        if (nol <= 0f) continue
                        // amostragem filtrada: nível da pirâmide pelo ângulo sólido da amostra
                        val dd = noh * noh * (a2 - 1f) + 1f
                        val D = a2 / (PI.toFloat() * dd * dd)
                        val pdf = D / 4f
                        val omegaS = 1f / (n * pdf + 1e-6f)
                        val lod = (.5f * (ln(omegaS / texelOmega0) / ln(2f)) + 1f).coerceAtLeast(0f)
                        sample(pyr, lx, ly, lz, lod, acc, nol)
                        wsum += nol
                    }
                    if (wsum > 0f) { acc[0] /= wsum; acc[1] /= wsum; acc[2] /= wsum }
                }
                val k = ((f * size + y) * size + x) * 4
                data[k] = android.util.Half.toHalf(acc[0]); data[k + 1] = android.util.Half.toHalf(acc[1])
                data[k + 2] = android.util.Half.toHalf(acc[2]); data[k + 3] = android.util.Half.toHalf(1f)
            }
            data
        }
    }

    /* ---------------- arquivo / asset ---------------- */

    private fun save(f: File, b: Baked) {
        try {
            val total = 27 * 4 + b.levels.sumOf { it.size * 2 }
            val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
            b.sh.forEach { buf.putFloat(it) }
            b.levels.forEach { l -> l.forEach { buf.putShort(it) } }
            val tmp = File(f.path + ".tmp")
            tmp.writeBytes(buf.array()); tmp.renameTo(f)
        } catch (t: Throwable) { Diag.log("Luz ambiente: não gravou ($t)") }
    }

    private fun loadAsset(ctx: Context): Baked? {
        try {
            val buf = try {
                ctx.assets.openFd(ASSET_NAME).use { fd ->
                    fd.createInputStream().channel.use { ch ->
                        ch.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                    }
                }
            } catch (_: Throwable) {
                ByteBuffer.wrap(ctx.assets.open(ASSET_NAME).use { it.readBytes() })
            }
            return loadBuffer(buf)
        } catch (_: Throwable) { return null }
    }

    private fun load(f: File): Baked? {
        try {
            if (!f.isFile) return null
            return loadBuffer(ByteBuffer.wrap(f.readBytes()))
        } catch (_: Throwable) { return null }
    }

    private fun loadBuffer(raw: ByteBuffer): Baked? {
        val sizes = IntArray(LEVELS) { 6 * (FACE shr it) * (FACE shr it) * 4 }
        val total = 27 * 4 + sizes.sum() * 2
        if (raw.remaining() != total) return null
        val buf = raw.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val sh = FloatArray(27) { buf.float }
        if (sh.any { it.isNaN() || it.isInfinite() || kotlin.math.abs(it) > 100f }) return null
        val levels = Array(LEVELS) { i ->
            val a = ShortArray(sizes[i])
            buf.asShortBuffer().get(a)
            buf.position(buf.position() + sizes[i] * 2)
            a
        }
        return Baked(sh, levels)
    }
}
