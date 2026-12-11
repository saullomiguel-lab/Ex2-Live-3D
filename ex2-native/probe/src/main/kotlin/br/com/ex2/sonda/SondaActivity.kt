package br.com.ex2.sonda

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sonda do espelhamento. Responde três perguntas no carro, com CarPlay ou Android Auto conectado
 * e uma rota ativa:
 *  1. os serviços "exfeature" aceitam um app de fora? (0.1: sim, sem trava)
 *  2. as manobras chegam como dados (registerRouteGuidanceListener)?
 *  3. o vídeo do cluster chega numa Surface nossa (notifyClusterSurfaceAttached)? (0.1: 1 quadro)
 * Tudo vai para a tela e para um arquivo em Android/data/br.com.ex2.sonda/files/ (um por execução).
 * Textos fixos em português: é ferramenta de teste, não entra no app.
 */
class SondaActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val hora = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private lateinit var pasta: File
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var previa: ImageView
    private lateinit var status: TextView
    private lateinit var receptor: Receptor

    private val managers = HashMap<String, Manager>()
    private val conexoes = HashMap<String, ServiceConnection>()
    private val ouvintes = HashMap<String, OuvinteRota>()   // guardados: o binder não pode ser coletado
    private var donoSurface: Pair<Projection, Canal>? = null
    /** devolve a tela principal sozinha: sem ela a central fica sem imagem do CarPlay/AA */
    private val devolverPrincipal = Runnable {
        if (donoSurface?.second == Canal.PRINCIPAL) { log("60 s com a tela principal: devolvendo sozinho"); soltarVideo() }
    }
    @Volatile private var manobras = 0
    private var quadrosAntes = 0L
    private var imagens = 0

    companion object {
        /** um relatório por execução do processo (a 0.1 abria um arquivo a cada reabertura da tela) */
        private var arquivo: File? = null
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        pasta = getExternalFilesDir(null) ?: filesDir
        val novo = arquivo == null
        if (novo) arquivo = File(pasta, "sonda-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt")
        montarTela()
        log("EX2 Sonda 0.3 — relatório em ${arquivo!!.absolutePath}" + if (novo) "" else " (tela recriada)")
        ambiente()
        receptor = Receptor(pasta, ::log) { bmp -> ui.post { previa.setImageBitmap(bmp) } }
        listOf(Projection.CARPLAY, Projection.AAUTO).forEach { conectar(it) }
        ui.postDelayed(object : Runnable {
            override fun run() {
                val q = receptor.quadros
                val n = q - quadrosAntes; quadrosAntes = q
                val dono = donoSurface
                status.text = (if (dono == null) "vídeo: nenhum" else "vídeo: ${dono.first.nome} ${dono.second.nome} — $q quadros (${n / 5}/s)") +
                    "   •   manobras recebidas: $manobras"
                if (dono != null && n > 0) log("vídeo: $n quadros nos últimos 5 s (total $q)")
                ui.postDelayed(this, 5000)
            }
        }, 5000)
    }

    override fun onStart() { super.onStart(); if (::receptor.isInitialized) log("sonda na frente") }
    override fun onStop() { log("sonda em segundo plano (continua recebendo)"); super.onStop() }

    // ---------- tela ----------

    private fun montarTela() {
        val raiz = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(16, 18, 24)) }
        val botoes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(8, 8, 8, 8) }
        fun botao(t: String, f: () -> Unit) = botoes.addView(Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } })
        for (p in listOf(Projection.CARPLAY, Projection.AAUTO)) {
            botao("Manobras ${p.nome}") { escutarRota(p) }
            botao("Principal ${p.nome}") { pedirVideo(p, Canal.PRINCIPAL) }
            botao("Cluster ${p.nome}") { pedirVideo(p, Canal.CLUSTER) }
            botao("Auxiliar ${p.nome}") { pedirVideo(p, Canal.AUXILIAR) }
        }
        botao("Soltar vídeo") { soltarVideo() }
        botao("Reconectar") { listOf(Projection.CARPLAY, Projection.AAUTO).forEach { conectar(it) } }
        botao("Autoteste") { autoteste() }
        raiz.addView(HorizontalScrollView(this).apply { addView(botoes) })

        status = TextView(this).apply { setTextColor(Color.YELLOW); textSize = 15f; setPadding(16, 4, 16, 4); text = "vídeo: nenhum" }
        raiz.addView(status)

        val corpo = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val ladoVideo = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previa = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        ladoVideo.addView(previa, FrameLayout.LayoutParams(-1, -1))
        ladoVideo.addView(TextView(this).apply { setTextColor(Color.GRAY); textSize = 12f; setPadding(12, 8, 12, 8); text = "última captura do vídeo" },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        corpo.addView(ladoVideo, LinearLayout.LayoutParams(0, -1, 1f))

        logView = TextView(this).apply { setTextColor(Color.rgb(210, 220, 230)); textSize = 12f; setPadding(12, 8, 12, 8); setTextIsSelectable(true) }
        logScroll = ScrollView(this).apply { addView(logView) }
        corpo.addView(logScroll, LinearLayout.LayoutParams(0, -1, 1f))
        raiz.addView(corpo, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(raiz)
    }

    // ---------- registro ----------

    private fun log(msg: String) {
        val linha = hora.format(Date()) + "  " + msg
        synchronized(SondaActivity::class.java) {
            try { FileOutputStream(arquivo, true).use { it.write((linha + "\n").toByteArray()) } } catch (_: Throwable) {}
        }
        val mostrar = Runnable {
            logView.append(linha + "\n")
            if (logView.length() > 60000) logView.text = logView.text.subSequence(logView.length() - 40000, logView.length())
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) mostrar.run() else ui.post(mostrar)
    }

    private fun ambiente() {
        log("aparelho: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) / ${Build.DISPLAY}")
        for (pk in listOf("com.njda.carplay", "com.njda.aauto", "com.njda.adapter", "ecarx.automotive.openapi")) {
            val info = try { packageManager.getPackageInfo(pk, 0).let { "versão ${it.versionName} (${it.longVersionCode})" } } catch (_: Throwable) { "NÃO INSTALADO" }
            log("pacote $pk: $info")
        }
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        for (d in dm.displays) {
            val m = DisplayMetrics(); d.getRealMetrics(m)
            log("tela ${d.displayId} \"${d.name}\": ${m.widthPixels}x${m.heightPixels} ${m.densityDpi}dpi flags=${d.flags} estado=${d.state}")
        }
        for (p in listOf(Projection.CARPLAY, Projection.AAUTO)) {
            val r = packageManager.resolveService(p.intent(), 0)
            log("serviço ${p.nome} (${p.acao}): " + (r?.serviceInfo?.let { "encontrado, exportado=${it.exported}, permissão=${it.permission ?: "nenhuma"}" } ?: "não encontrado"))
        }
    }

    // ---------- serviços ----------

    private fun conectar(p: Projection) {
        conexoes.remove(p.nome)?.let { try { unbindService(it) } catch (_: Throwable) {} }
        managers.remove(p.nome)
        val c = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName, b: IBinder) {
                val desc = try { b.interfaceDescriptor } catch (t: Throwable) { "erro: ${t.message}" }
                log("${p.nome}: CONECTADO. interface do serviço = $desc" + if (desc != p.descManager) "  (ESPERADO ${p.descManager})" else "")
                managers[p.nome] = Manager(p, b)
                try { b.linkToDeath({ log("${p.nome}: o serviço morreu (app de espelhamento reiniciou?)") }, 0) } catch (_: Throwable) {}
            }
            override fun onServiceDisconnected(n: ComponentName) { log("${p.nome}: desconectado"); managers.remove(p.nome) }
            override fun onBindingDied(n: ComponentName) { log("${p.nome}: ligação morta") }
            override fun onNullBinding(n: ComponentName) { log("${p.nome}: o serviço recusou a ligação (onBind devolveu nulo)") }
        }
        val ok = try { bindService(p.intent(), c, Context.BIND_AUTO_CREATE) } catch (t: Throwable) { log("${p.nome}: bindService falhou: $t"); false }
        log("${p.nome}: pedindo ligação… ${if (ok) "aceito pelo sistema" else "RECUSADO pelo sistema"}")
        if (ok) conexoes[p.nome] = c
    }

    private fun mgr(p: Projection): Manager? = managers[p.nome] ?: null.also { log("${p.nome}: não está conectado") }

    private fun escutarRota(p: Projection) {
        val m = mgr(p) ?: return
        val o = OuvinteRota(p) { linha, img -> manobras++; log(linha); if (img != null) salvarImagem(p, img) }
        ouvintes[p.nome] = o
        val erro = m.registrarRota(o)
        log("${p.nome}: registrar ouvinte de manobras → ${erro ?: "OK (agora inicie/siga uma rota no celular)"}")
    }

    private fun pedirVideo(p: Projection, c: Canal) {
        val m = mgr(p) ?: return
        val s = receptor.surface ?: return log("receptor de vídeo ainda não está pronto")
        if (donoSurface != null) soltarVideo()
        receptor.zerar("${p.pacote.substringAfterLast('.')}-${c.nome}")
        quadrosAntes = 0
        val erro = m.ligarSurface(c, s, receptor.w, receptor.h)
        log("${p.nome}: entregar superfície ${c.nome} ${receptor.w}x${receptor.h} → ${erro ?: "OK (aguardando quadros…)"}")
        if (erro == null) {
            donoSurface = p to c
            if (c == Canal.PRINCIPAL) {
                log("ATENÇÃO: a tela do ${p.nome} na central fica sem imagem enquanto a sonda estiver com ela (devolve sozinha em 60 s)")
                ui.removeCallbacks(devolverPrincipal); ui.postDelayed(devolverPrincipal, 60_000)
            }
        }
    }

    private fun soltarVideo() {
        val (p, c) = donoSurface ?: return
        donoSurface = null
        ui.removeCallbacks(devolverPrincipal)
        val erro = managers[p.nome]?.soltarSurface(c)
        log("${p.nome}: soltar superfície ${c.nome} → ${erro ?: "OK"} (recebidos ${receptor.quadros} quadros)")
        if (c == Canal.PRINCIPAL) log("se a tela do ${p.nome} não voltar sozinha: abra o ${p.nome} de novo ou reconecte o celular")
    }

    /** Confere a captura sem o carro: desenha um padrão numa receptora à parte (a do vídeo fica livre). */
    private var teste: Receptor? = null
    private fun autoteste() {
        val r = teste ?: Receptor(pasta, ::log) { bmp -> ui.post { previa.setImageBitmap(bmp) } }.also { teste = it; it.zerar("autoteste") }
        ui.postDelayed({
            val s = r.surface ?: return@postDelayed log("autoteste: receptora não ficou pronta")
            val c = s.lockCanvas(null)
            c.drawColor(Color.rgb(20, 40, 70))
            val p = android.graphics.Paint().apply { color = Color.WHITE; textSize = 90f; isAntiAlias = true }
            c.drawText("AUTOTESTE ↑ topo", 60f, 140f, p)
            p.color = Color.rgb(0, 160, 255); c.drawRect(60f, 300f, 700f, 600f, p)
            s.unlockCanvasAndPost(c)
            log("autoteste: padrão desenhado (texto deve aparecer no topo, retângulo azul embaixo à esquerda)")
        }, 500)
    }

    // ---------- arquivos ----------

    private fun salvarImagem(p: Projection, b: ByteArray) {
        val png = b.size > 8 && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()
        val f = File(pasta, "manobra-${p.pacote.substringAfterLast('.')}-${++imagens}." + if (png) "png" else "bin")
        try { f.writeBytes(b); log("imagem da manobra salva: ${f.name} (${b.size} bytes)") } catch (_: Throwable) {}
    }

    override fun onDestroy() {
        if (isFinishing) {
            soltarVideo()
            conexoes.values.forEach { try { unbindService(it) } catch (_: Throwable) {} }
            log("sonda encerrada")
        }
        super.onDestroy()
    }
}
