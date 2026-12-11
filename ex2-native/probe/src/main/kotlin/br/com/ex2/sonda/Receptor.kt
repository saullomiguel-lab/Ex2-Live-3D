package br.com.ex2.sonda

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Recebe o vídeo do espelhamento numa SurfaceTexture própria, com contexto GL numa thread só dela
 * (não depende da tela: continua recebendo com a sonda em segundo plano). É o mesmo caminho que o
 * EX2 Live 3D usaria (textura externa).
 *
 * Em quadros escolhidos (1, 2, 3, 5, 10, 30, 100 e depois a cada 10 s) desenha a textura num
 * buffer fora da tela, lê os pixels, mede o brilho e salva um PNG.
 */
class Receptor(
    private val pasta: File,
    private val log: (String) -> Unit,
    private val previa: (Bitmap) -> Unit,
) {
    val w = 1280
    val h = 720
    @Volatile var quadros = 0L; private set
    @Volatile var surface: Surface? = null; private set
    var rotulo = ""

    private val thread = HandlerThread("receptor").apply { start() }
    private val gl = Handler(thread.looper)
    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbuf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var tex = 0
    private var prog = 0
    private var st: SurfaceTexture? = null
    private val mtx = FloatArray(16)
    private var ultimoTs = 0L
    private var ultimaFoto = 0L
    private var inicio = 0L

    init { gl.post { try { montar() } catch (t: Throwable) { log("receptor: falhou ao montar GL: $t") } } }

    /** Zera a contagem (nova entrega de superfície). */
    fun zerar(r: String) = gl.post { quadros = 0; ultimoTs = 0; ultimaFoto = 0; inicio = SystemClock.elapsedRealtime(); rotulo = r }

    private fun montar() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2); EGL14.eglInitialize(dpy, v, 0, v, 1)
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
        ), 0, cfgs, 0, 1, n, 0)
        ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        pbuf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx)

        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); tex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        prog = programa()

        val s = SurfaceTexture(tex)
        s.setDefaultBufferSize(w, h)
        s.setOnFrameAvailableListener({ quadro() }, gl)
        st = s
        surface = Surface(s)
        log("receptor GL pronto (${w}x$h, ${GLES20.glGetString(GLES20.GL_RENDERER)})")
    }

    private fun quadro() {
        val s = st ?: return
        try { s.updateTexImage() } catch (t: Throwable) { log("receptor: updateTexImage falhou: $t"); return }
        quadros++
        val ts = s.timestamp
        val agora = SystemClock.elapsedRealtime()
        if (quadros <= 20) log("quadro $quadros: +${agora - inicio} ms, carimbo ${ts / 1_000_000} ms" +
            if (ultimoTs != 0L) " (Δ ${(ts - ultimoTs) / 1_000_000} ms)" else "")
        ultimoTs = ts
        val marco = quadros in setOf(1L, 2L, 3L, 5L, 10L, 30L, 100L)
        if (marco || agora - ultimaFoto > 10_000) { ultimaFoto = agora; capturar(s, "q$quadros") }
    }

    private fun capturar(s: SurfaceTexture, nome: String) {
        s.getTransformMatrix(mtx)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(1f, 0f, 1f, 1f)   // magenta: se aparecer na foto, a textura não desenhou
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(prog)
        val quad = ByteBuffer.allocateDirect(4 * 16).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)).also { it.position(0) }
        val aPos = GLES20.glGetAttribLocation(prog, "aPos"); val aTex = GLES20.glGetAttribLocation(prog, "aTex")
        quad.position(0); GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2); GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uTx"), 1, false, mtx, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        val px = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px)
        // brilho médio e quanto varia (tela lisa = preto/branco/cor única; mapa = muita variação)
        var soma = 0L; var soma2 = 0L; var n = 0; var magenta = 0
        val a = ByteArray(w * h * 4); px.position(0); px.get(a)
        var i = 0
        while (i < a.size) {
            val r = a[i].toInt() and 255; val g = a[i + 1].toInt() and 255; val b = a[i + 2].toInt() and 255
            if (r > 240 && g < 15 && b > 240) magenta++
            val y = (r * 3 + g * 6 + b) / 10
            soma += y; soma2 += y * y; n++
            i += 4 * 7   // amostra 1 a cada 7 pixels
        }
        val media = soma.toDouble() / n
        val desvio = Math.sqrt(soma2.toDouble() / n - media * media)
        val tipo = when {
            magenta > n * 0.9 -> "SEM IMAGEM (textura não desenhou)"
            desvio < 3 && media < 10 -> "tela PRETA lisa"
            desvio < 3 -> "cor lisa (brilho ${media.toInt()})"
            else -> "TEM CONTEÚDO"
        }
        log("captura $nome: brilho ${"%.0f".format(media)}, variação ${"%.1f".format(desvio)} → $tipo")

        // GL lê de baixo para cima: vira na vertical
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        px.position(0); bmp.copyPixelsFromBuffer(px)
        val m = android.graphics.Matrix().apply { preScale(1f, -1f) }
        val certo = Bitmap.createBitmap(bmp, 0, 0, w, h, m, false)
        val f = File(pasta, "video-$rotulo-$nome.png")
        try { FileOutputStream(f).use { certo.compress(Bitmap.CompressFormat.PNG, 100, it) }; log("foto salva: ${f.name}") }
        catch (t: Throwable) { log("foto falhou: $t") }
        previa(certo)
    }

    private fun programa(): Int {
        fun sh(tipo: Int, src: String) = GLES20.glCreateShader(tipo).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
        val vs = sh(GLES20.GL_VERTEX_SHADER, """
            attribute vec4 aPos; attribute vec4 aTex; uniform mat4 uTx; varying vec2 v;
            void main() { gl_Position = aPos; v = (uTx * aTex).xy; }""")
        val fs = sh(GLES20.GL_FRAGMENT_SHADER, """
            #extension GL_OES_EGL_image_external : require
            precision mediump float; uniform samplerExternalOES s; varying vec2 v;
            void main() { gl_FragColor = texture2D(s, v); }""")
        return GLES20.glCreateProgram().also { GLES20.glAttachShader(it, vs); GLES20.glAttachShader(it, fs); GLES20.glLinkProgram(it) }
    }
}
