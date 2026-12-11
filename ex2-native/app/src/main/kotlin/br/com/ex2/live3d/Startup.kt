package br.com.ex2.live3d

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * Trabalho pesado da abertura feito FORA da thread da tela: compilar os materiais essenciais e
 * decodificar as fotos (placa). Se a thread da tela trava mais de ~5 s, a central fecha o app.
 */
object Startup {
    private val main = Handler(Looper.getMainLooper())
    private val waiting = ArrayList<() -> Unit>()
    private var running = false
    @Volatile var ready = false
        private set
    @Volatile var error: Throwable? = null
        private set

    private val bitmaps = ConcurrentHashMap<String, Bitmap>()

    /** foto já decodificada em segundo plano (some do cache ao ser usada) */
    fun take(name: String): Bitmap? = bitmaps.remove(name)

    fun prepare(ctx: Context, done: () -> Unit) {
        val app = ctx.applicationContext
        synchronized(waiting) {
            if (ready) {
                main.post(done)
                return
            }
            waiting.add(done)
            if (running) return
            running = true
        }
        Thread({
            // Executa CrashGuard em segundo plano independente para não bloquear os materiais 3D
            Thread({
                try { CrashGuard.collectIfNeeded(app) } catch (t: Throwable) { Diag.log("Relatório falhou: $t") }
            }, "ex2-crashguard").start()

            val t0 = SystemClock.elapsedRealtime()
            try {
                Diag.mark("Abertura: preparando materiais essenciais")
                val tm0 = SystemClock.elapsedRealtime()
                Materials.prepare(app)
                val tm = SystemClock.elapsedRealtime() - tm0
                Diag.mark("Abertura: materiais essenciais ok ($tm ms)")

                val tn0 = SystemClock.elapsedRealtime()
                Scenery.prepareNoise(app)
                val tn = SystemClock.elapsedRealtime() - tn0
                Diag.mark("Abertura: textura do cenário ok ($tn ms)")

                val ti0 = SystemClock.elapsedRealtime()
                IblBake.get(app)
                val ti = SystemClock.elapsedRealtime() - ti0
                Diag.mark("Abertura: luz ambiente ok ($ti ms)")

                val tb0 = SystemClock.elapsedRealtime()
                val names = arrayOf("plate-base.jpg")
                for (n in names) {
                    val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inMutable = n == "plate-base.jpg" }
                    app.assets.open(n).use { s -> BitmapFactory.decodeStream(s, null, o)?.let { bitmaps[n] = it } }
                }
                val tb = SystemClock.elapsedRealtime() - tb0
                val total = SystemClock.elapsedRealtime() - t0
                Diag.mark("Abertura: fotos ok ($tb ms, total Startup $total ms) · ${Diag.mem()}")
            } catch (t: Throwable) {
                error = t
                Diag.log("Abertura falhou: ${Log.trace(t)}")
            }
            main.post {
                val list = synchronized(waiting) {
                    ready = true
                    running = false
                    val copy = ArrayList(waiting)
                    waiting.clear()
                    copy
                }
                list.forEach { it() }
            }
            // materiais secundários (widgets do wallpaper, feixes, LED) aquecem em baixa prioridade sem bloquear a abertura
            Materials.prepareSecondaryAsync(app)
        }, "ex2-startup").start()
    }
}

/** utilitário de texto para erros */
object Log {
    fun trace(t: Throwable): String = android.util.Log.getStackTraceString(t).lines().take(25).joinToString("\n")
}
