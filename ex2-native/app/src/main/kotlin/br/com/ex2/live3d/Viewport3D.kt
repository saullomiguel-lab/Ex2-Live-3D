package br.com.ex2.live3d

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.SurfaceView
import android.view.VelocityTracker
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.EntityManager
import com.google.android.filament.Renderer
import com.google.android.filament.SwapChain
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.DisplayHelper
import com.google.android.filament.android.UiHelper
import kotlin.math.min

/**
 * Uma superfície onde a cena é desenhada (tela do app ou papel de parede), com câmera própria.
 * Só desenha quando algo muda: carro parado e câmera parada = GPU em repouso.
 */
class Viewport3D(private val world: World, private val ctx: Context) :
    UiHelper.RendererCallback, Choreographer.FrameCallback {

    private val engine = world.engine
    private val renderer: Renderer = engine.createRenderer()
    private val view: View = engine.createView()
    private val camEntity = EntityManager.get().create()
    private val camera: Camera = engine.createCamera(camEntity)
    private val colorGrading: ColorGrading = ColorGrading.Builder().toneMapper(ToneMapper.Filmic()).build(engine)
    private val ui = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
    private val display = DisplayHelper(ctx)
    private val main = Handler(Looper.getMainLooper())
    private var swap: SwapChain? = null
    private var width = 1; private var height = 1
    private var scheduled = false
    private var destroyed = false
    private var lastNanos = 0L
    private var drawnVersion = -1L
    private var visible = true
    private val model = FloatArray(16)
    private val modelD = DoubleArray(16)
    private val viewD = DoubleArray(16)
    private val projD = DoubleArray(16)
    /** a cada quadro: matrizes de vista/projeção e olho (pontos de toque presos ao carro) */
    var onCamera: ((DoubleArray, DoubleArray, DoubleArray) -> Unit)? = null
    private val listener: () -> Unit = { requestFrame() }

    /** teste: exposição da câmera (1 = normal) */
    private val exposure: (Float) -> Unit = { k -> camera.setExposure(1f, 1.2f * k, 100f); requestFrame() }

    val orbit = Orbit()

    companion object {
        /** quanto o carro pode ocupar da faixa livre (o carro na vista não enche a tela toda) */
        const val FIT = 1.35f
        /** resolução padrão enquanto gira/anima (ao parar, um quadro nítido em 100%) */
        const val LOW_RES = .72f
        const val NEAR = .25
        const val FAR = 400.0
        /** limites do zoom dos botões do papel de parede (o de aproximar ainda para antes, na faixa livre) */
        /** quadros de refino temporal (TAA) depois que a cena para */
        const val REFINE = 24
        const val ZOOM_MIN = .6f
        const val ZOOM_MAX = 1.8f
        /** folga da trava: em cima/embaixo (fração da altura) e dos lados (fração da largura) */
        const val GUARD_MARGIN = .006f
        const val SIDE_MARGIN = .02f
        /** o horizonte fica pelo menos isso abaixo da barra de status quando o usuário sobe o carro (▲) */
        const val HORIZON_MARGIN = .05f
    }
    /** chamado a cada quadro desenhado (fps no Diagnóstico) */
    var onFrame: ((Long) -> Unit)? = null
    /** chamado quando o usuário toca/arrasta (o papel de parede usa para voltar à vista depois) */
    var onInteract: (() -> Unit)? = null
    /** animação extra desta tela (pontos do papel de parede aparecendo); true = ainda animando */
    var extraStep: ((Float) -> Boolean)? = null

    /** temperatura externa por cima do 3D (só o papel de parede usa) */
    var hud: TempHud? = null
        set(v) { field = v; v?.resize(width, height) }

    /** o texto por cima mudou: desenha de novo */
    fun redraw() { drawnVersion = -1; requestFrame() }

    /**
     * só os textos por cima mudaram (temperatura, widget de carga, saudação): com a imagem do carro
     * guardada, desenha só ela + os textos, sem redesenhar o 3D
     */
    fun redrawHud() { if (cacheFrames && cacheValid) { hudDirty = true; requestFrame() } else redraw() }

    /* ---------------- imagem pronta do carro (chuva e textos sem redesenhar o 3D) ---------------- */

    /** guardar sempre o último quadro do 3D (papel de parede); com chuva, guarda em qualquer tela */
    var cacheFrames = false
    private var cacheValid = false
    private var hudDirty = false
    private var rt: com.google.android.filament.RenderTarget? = null
    private var rtTex: com.google.android.filament.Texture? = null
    private var rtW = 0; private var rtH = 0
    private val compScene = engine.createScene()
    private val compView: View = engine.createView()
    private val compCamEntity = EntityManager.get().create()
    private val compCam: Camera = engine.createCamera(compCamEntity)
    private val quadMesh = Geo.quad(engine)
    private val bgMi = world.mats.backdrop.createInstance()
    private val bgEntity = Geo.renderable(engine, quadMesh, bgMi, priority = 0)
    private val screenMesh = Geo.screen(engine)
    private val rainMi = world.mats.rain.createInstance()
    private val rainEntity = Geo.renderable(engine, screenMesh, rainMi, priority = 7)
    private val rainP = FloatArray(3)
    private val rtSampler = com.google.android.filament.TextureSampler(com.google.android.filament.TextureSampler.MinFilter.LINEAR,
        com.google.android.filament.TextureSampler.MagFilter.LINEAR, com.google.android.filament.TextureSampler.WrapMode.CLAMP_TO_EDGE)

    init {
        compView.scene = compScene
        compView.camera = compCam
        compView.isPostProcessingEnabled = false
        compView.isShadowingEnabled = false
        compView.antiAliasing = View.AntiAliasing.NONE
        compView.dithering = View.Dithering.NONE
        compCam.setProjection(Camera.Projection.ORTHO, 0.0, 1.0, 0.0, 1.0, -1.0, 1.0)
        compCam.setExposure(1f)
        val tm = engine.transformManager; val rm = engine.renderableManager
        tm.create(bgEntity)
        tm.setTransform(tm.getInstance(bgEntity), floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, .5f, .5f, 0f, 1f))
        compScene.addEntity(bgEntity)
        compScene.addEntity(rainEntity)
        // bgEntity só fica visível depois que ensureTarget() liga uma textura válida nele
        rm.setLayerMask(rm.getInstance(bgEntity), 0xff, 0)
        rm.setLayerMask(rm.getInstance(rainEntity), 0xff, 0)
    }

    private fun ensureTarget(): Boolean {
        if (destroyed || width < 2 || height < 2) return false
        if (rt != null && rtW == width && rtH == height) return true
        dropTarget()
        return try {
            val t = com.google.android.filament.Texture.Builder().width(width).height(height).levels(1)
                .usage(com.google.android.filament.Texture.Usage.COLOR_ATTACHMENT or com.google.android.filament.Texture.Usage.SAMPLEABLE)
                .format(com.google.android.filament.Texture.InternalFormat.RGBA8).build(engine)
            rt = com.google.android.filament.RenderTarget.Builder().texture(com.google.android.filament.RenderTarget.AttachmentPoint.COLOR, t).build(engine)
            rtTex = t; rtW = width; rtH = height
            bgMi.setParameter("tex", t, rtSampler)
            val rm = engine.renderableManager
            rm.setLayerMask(rm.getInstance(bgEntity), 0xff, 1)
            compView.viewport = Viewport(0, 0, width, height)
            cacheValid = false
            true
        } catch (e: Throwable) { Diag.log("Tela 3D: sem imagem guardada ($e)"); dropTarget(); false }
    }

    private fun dropTarget() {
        view.renderTarget = null
        cacheValid = false
        if (rt == null && rtTex == null) return
        val rm = engine.renderableManager
        rm.setLayerMask(rm.getInstance(bgEntity), 0xff, 0)
        // garante que nenhum quadro em voo na thread do Filament ainda leia/escreva este RenderTarget
        engine.flushAndWait()
        rt?.let { engine.destroyRenderTarget(it) }; rtTex?.let { engine.destroyTexture(it) }
        rt = null; rtTex = null; rtW = 0; rtH = 0
    }

    /** camadas extras visíveis só nesta tela (bit 2 = pontos do papel de parede) */
    fun showLayers(mask: Int) { view.setVisibleLayers(mask, mask); drawnVersion = -1; requestFrame() }

    init {
        view.scene = world.scene
        view.camera = camera
        view.antiAliasing = View.AntiAliasing.FXAA
        view.setVisibleLayers(0xff, 0x1)   // só a camada normal; o papel de parede liga a dos pontos
        view.colorGrading = colorGrading
        view.dithering = View.Dithering.NONE
        camera.setExposure(1f, 1.2f, 100f)   // exposição = 1: intensidades iguais às do site
        renderer.clearOptions = Renderer.ClearOptions().apply { clear = true; setClearColor(.03, .05, .08, 1.0) }
        ui.renderCallback = this
        world.listeners.add(listener)
        world.exposureListeners.add(exposure)
    }

    /* ---------------- desempenho ---------------- */

    /** suavização de bordas (FXAA + MSAA 2x) e resolução menor enquanto gira */
    private var msaa = true
    private var dynRes = true
    private var lowRes = false
    /** limite de 30 quadros por segundo enquanto anima (a central engasgava tentando 60) */
    var cap30 = true
    private var wasActive = false

    private val prefs = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.T_MSAA || key == Prefs.T_DYNRES || key == Prefs.QUALITY) {
            readPrefs(); setLowRes(lowRes); drawnVersion = -1; requestFrame()
        }
    }

    private fun readPrefs() {
        msaa = Prefs.bool(ctx, Prefs.T_MSAA, true)
        dynRes = Prefs.bool(ctx, Prefs.T_DYNRES, true)
        // FXAA suaviza juntas de painéis, reflexos especulares e silhuetas com custo mínimo na Mali
        // (com o refino temporal ligado o FXAA sai: os dois juntos borram a imagem)
        if (!msaa && taaOn) setTaa(false)
        view.antiAliasing = if (msaa && !taaOn) View.AntiAliasing.FXAA else View.AntiAliasing.NONE
        view.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply { enabled = msaa; sampleCount = 2 }
        if (!dynRes && lowRes) setLowRes(false)
    }

    private fun setLowRes(on: Boolean) {
        lowRes = on
        val base = innerScale * autoScale
        val low = Prefs.movingScale(ctx)
        val s = if (on) minOf(low, base) else base
        view.dynamicResolutionOptions = View.DynamicResolutionOptions().apply {
            enabled = s < .999f; minScale = s; maxScale = s; homogeneousScaling = true
        }
    }

    /** reaplica a escala dinâmica após mudança de qualidade (Alta / Média / Econômica) */
    fun refreshQuality() {
        setLowRes(lowRes)
        drawnVersion = -1
        requestFrame()
    }

    /**
     * Qualidade do papel de parede: no Android 9 da central o papel de parede NÃO pode pedir uma
     * superfície menor ("Wallpapers currently only support sizing from layout": a montagem parava no
     * meio, sem temperatura, pontos nem troca de vista). Então a resolução menor é feita por dentro
     * do 3D, na mesma superfície do tamanho da tela.
     */
    private var innerScale = 1f
    /** degrau da qualidade automática (ver adapt) */
    var autoScale = 1f
        private set
    fun setInnerScale(s: Float) { innerScale = s.coerceIn(.4f, 1f); setLowRes(lowRes); drawnVersion = -1; requestFrame() }

    init {   // (depois das declarações acima: em Kotlin a ordem importa)
        Prefs.get(ctx).registerOnSharedPreferenceChangeListener(prefs)
        readPrefs()
    }

    /* medidor: quadros por segundo e tempo médio entre quadros enquanto anima */
    var measuredFps = 0f
        private set
    var frameMs = 0f
        private set
    val resolutionNow get() = if (lowRes) Prefs.movingScale(ctx) else 1f
    private var statFrames = 0
    private var statStart = 0L
    private var statPrev = 0L
    private var statSum = 0L

    private fun countStat(t: Long, active: Boolean) {
        if (!active) { statStart = 0L; statPrev = 0L; return }
        if (statStart == 0L) { statStart = t; statPrev = t; statFrames = 0; statSum = 0L; return }
        statFrames++; statSum += t - statPrev; statPrev = t
        if (t - statStart >= 1_000_000_000L) {
            measuredFps = statFrames * 1e9f / (t - statStart)
            frameMs = statSum / 1e6f / statFrames
            statStart = t; statFrames = 0; statSum = 0L
            adapt(frameMs)
        }
    }

    /**
     * Qualidade automática (monitor de lentidão): se a central ficar lenta (menos de ~18 quadros por
     * segundo por 3 s seguidos), a resolução interna baixa um degrau (até 60%); com folga por 15 s,
     * volta a subir. Assim o carro não fica "arrastado" quando a central está ocupada com outra coisa.
     */
    private var slowSecs = 0
    private var fastSecs = 0
    private fun adapt(ms: Float) {
        if (ms > 55f) { slowSecs++; fastSecs = 0 } else if (ms < 38f) { fastSecs++; slowSecs = 0 } else { slowSecs = 0; fastSecs = 0 }
        if (slowSecs >= 3 && autoScale > .61f) {
            autoScale = (autoScale - .1f).coerceAtLeast(.6f); slowSecs = 0
            Diag.log("Monitor: central lenta (%.0f ms por quadro); resolução automática %d%%".format(ms, (autoScale * 100).toInt()))
            setLowRes(lowRes)
        } else if (fastSecs >= 15 && autoScale < 1f) {
            autoScale = (autoScale + .1f).coerceAtMost(1f); fastSecs = 0
            Diag.log("Monitor: central com folga; resolução automática %d%%".format((autoScale * 100).toInt()))
            setLowRes(lowRes)
        }
    }

    fun attach(sv: SurfaceView) = ui.attachTo(sv)

    /** true quando a SwapChain está criada sobre uma Surface válida */
    val hasSwapChain: Boolean get() = swap != null && lastSurface?.isValid == true
    val surfaceWidth: Int get() = width
    val surfaceHeight: Int get() = height

    /**
     * Ligação direta à Surface do WallpaperService (sem UiHelper.attachTo(SurfaceHolder)):
     * UiHelper chama holder.setFormat(PixelFormat.OPAQUE), que no WallpaperService agenda um
     * relayout assíncrono trocando a ANativeWindow sem disparar surfaceDestroyed/surfaceCreated —
     * deixando a SwapChain presa à superfície morta (EGL_BAD_SURFACE 0x300d).
     */
    fun attachSurface(surface: Surface, w: Int, h: Int) {
        if (destroyed || !surface.isValid) {
            Diag.log("Tela 3D: superfície inválida ao anexar")
            return
        }
        detachSurfaceInternal()
        try {
            lastSurface = surface
            swap = engine.createSwapChain(surface, ui.swapChainFlags)
            refused = 0
            attachDisplay()
            if (w > 1 && h > 1) {
                width = w; height = h
                view.viewport = Viewport(0, 0, width, height)
                hud?.resize(width, height)
                applyFraming()
            }
            cacheValid = false
            drawnVersion = -1
            resettle()
            Diag.log("Tela 3D: superfície pronta (${width}x$height)")
            requestFrame()
        } catch (t: Throwable) {
            Diag.log("Tela 3D: erro ao criar superfície ($t)")
            detachSurfaceInternal()
        }
    }

    fun resizeSurface(w: Int, h: Int) {
        if (destroyed) return
        width = maxOf(1, w); height = maxOf(1, h)
        view.viewport = Viewport(0, 0, width, height)
        cacheValid = false   // (a imagem guardada é refeita no tamanho novo)
        hud?.resize(width, height)
        applyFraming()   // projeção (30° na vertical), com o enquadramento do papel de parede
        drawnVersion = -1
        resettle()
        requestFrame()
    }

    fun detachSurface() {
        detachSurfaceInternal()
    }

    /** fração da resolução da tela (qualidade); o hardware amplia sem custo */
    fun setScale(scale: Float, screenW: Int, screenH: Int) {
        ui.setDesiredSize((screenW * scale).toInt(), (screenH * scale).toInt())
    }

    fun setShadows(on: Boolean) { view.isShadowingEnabled = on; requestFrame() }

    fun setVisible(v: Boolean) {
        if (destroyed) return
        visible = v
        // escondido: a imagem guardada do carro (uma tela inteira em RGBA) sai da memória; volta no 1º quadro
        if (!v) dropTarget()
        if (v) { lastNanos = 0L; drawnVersion = -1; resettle(); wakeAmbient(); requestFrame() }
    }

    fun requestFrame() {
        if (destroyed || scheduled || !visible) return
        scheduled = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    /** monitor de erros: um quadro que falha não derruba o app; tenta de novo logo depois */
    override fun doFrame(frameTimeNanos: Long) {
        try { frame(frameTimeNanos) } catch (t: Throwable) {
            scheduled = false
            Guard.failed("desenhar o 3D", t)
            drawnVersion = -1
            if (!destroyed) main.postDelayed({ requestFrame() }, 500)
        }
    }

    /* ---------------- vigia: confere a imagem do carro depois que a cena é montada ---------------- */

    /** a tela do app (true) ou o papel de parede (false): o reinício automático reabre o app se ele estava na frente */
    var appInFront = false
    private var watchStart = 0L
    private var watchStep = 0
    private val watchAt = longArrayOf(3_000L, 30_000L)
    private var watchReading = false

    /** teste (adb): confere de novo daqui a 3 s */
    fun rewatch() { watchStart = 0L; watchStep = 0; redraw() }

    /**
     * teste (emulador): troca a suavização ao vivo para comparar recortes —
     * adb shell am broadcast -a br.com.ex2.live3d.DEBUG --es aa "msaa=4,fxaa=1,taa=1,fb=.1,refine=16"
     */
    fun debugAa(spec: String) {
        val kv = spec.split(',').mapNotNull { e -> e.split('=').takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
        // "auto=1" devolve o controle ao refino automático; qualquer outra chave o desliga durante o teste
        if (kv["auto"] == "1") { aaForced = false; setTaa(false); readPrefs(); drawnVersion = -1; requestFrame(); return }
        aaForced = true
        kv["msaa"]?.toIntOrNull()?.let { n -> view.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply { enabled = n > 1; sampleCount = maxOf(n, 1) } }
        kv["fxaa"]?.let { view.antiAliasing = if (it == "1") View.AntiAliasing.FXAA else View.AntiAliasing.NONE }
        kv["taa"]?.let { on ->
            view.temporalAntiAliasingOptions = View.TemporalAntiAliasingOptions().apply {
                enabled = on == "1"
                kv["fb"]?.toFloatOrNull()?.let { feedback = it }
                kv["fw"]?.toFloatOrNull()?.let { filterWidth = it }
            }
        }
        settle = kv["refine"]?.toIntOrNull() ?: 16
        drawnVersion = -1; requestFrame()
        Diag.log("teste AA: $spec")
    }

    private fun watchDue(): Boolean {
        if (destroyed || !visible || !world.carShown || watchReading || watchStep >= watchAt.size || width < 64 || height < 64) return false
        val now = android.os.SystemClock.uptimeMillis()
        if (watchStart == 0L) {
            watchStart = now
            // garante um quadro completo na hora de cada conferência (com a cena parada nada é desenhado)
            for (d in watchAt) main.postDelayed({ if (!destroyed) redraw() }, d + 50)
        }
        return now - watchStart >= watchAt[watchStep]
    }

    /** lê um pedaço da imagem em volta do centro do carro (dentro do quadro, antes de mostrar) */
    private fun readCarPixels() {
        if (destroyed || !visible || swap == null || lastSurface?.isValid != true) return
        watchStep++
        camera.getViewMatrix(viewD); camera.getProjectionMatrix(projD)
        // o carro inteiro na tela (caixa em volta dele): vidros, pneus e grade entram na conta
        var minX = 1.0; var maxX = -1.0; var minY = 1.0; var maxY = -1.0
        for (cx in doubleArrayOf(-.95, .95)) for (cy in doubleArrayOf(0.0, 1.65)) for (cz in doubleArrayOf(-2.15, 2.15)) {
            val p = doubleArrayOf(cx, cy, cz, 1.0)
            val v = DoubleArray(4) { r -> (0 until 4).sumOf { k -> viewD[k * 4 + r] * p[k] } }
            val c = DoubleArray(4) { r -> (0 until 4).sumOf { k -> projD[k * 4 + r] * v[k] } }
            if (c[3] <= .05) return      // câmera dentro/rente ao carro: não confere
            minX = minOf(minX, c[0] / c[3]); maxX = maxOf(maxX, c[0] / c[3]); minY = minOf(minY, c[1] / c[3]); maxY = maxOf(maxY, c[1] / c[3])
        }
        minX = minX.coerceIn(-1.0, 1.0); maxX = maxX.coerceIn(-1.0, 1.0); minY = minY.coerceIn(-1.0, 1.0); maxY = maxY.coerceIn(-1.0, 1.0)
        val x0 = ((minX * .5 + .5) * width).toInt(); val y0 = ((minY * .5 + .5) * height).toInt()   // origem embaixo
        val bw = (((maxX - minX) * .5) * width).toInt().coerceAtMost(width - x0)
        val bh = (((maxY - minY) * .5) * height).toInt().coerceAtMost(height - y0)
        if (bw < 40 || bh < 40) return
        val buf = java.nio.ByteBuffer.allocateDirect(bw * bh * 4)
        watchReading = true
        try {
            renderer.readPixels(x0, y0, bw, bh, com.google.android.filament.Texture.PixelBufferDescriptor(buf,
                com.google.android.filament.Texture.Format.RGBA, com.google.android.filament.Texture.Type.UBYTE, 1, 0, 0, 0, main) {
                watchReading = false
                if (!destroyed) analyzeCar(buf, bw * bh)
            })
        } catch (t: Throwable) { watchReading = false; Diag.log("Vigia do 3D: não leu a imagem ($t)") }
    }

    /**
     * 3D corrompido (Mali): o carro inteiro vira uma mancha quase branca com pontos coloridos, até os
     * vidros e os pneus. Um carro branco de verdade tem vidros, pneus e grade escuros na mesma caixa.
     */
    private fun analyzeCar(buf: java.nio.ByteBuffer, n: Int) {
        var hot = 0; var dark = 0; var speck = 0
        for (i in 0 until n) {
            val r = buf.get(i * 4).toInt() and 255; val g = buf.get(i * 4 + 1).toInt() and 255; val b = buf.get(i * 4 + 2).toInt() and 255
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            if (mn >= 228) hot++
            if (mx <= 60) dark++
            if (mx - mn >= 90 && mx >= 150) speck++
        }
        val hotP = hot * 100 / n; val darkP = dark * 100 / n; val speckP = speck * 100 / n
        // (medido: carro branco ao meio-dia = claro 12% · escuro 11%; 3D estourado = claro 47%+ · escuro ≤4%)
        val bad = hotP >= 30 && darkP < 6
        Diag.log("Vigia do 3D: claro $hotP% · escuro $darkP% · colorido $speckP%" + if (bad) " → DEFEITO" else " (ok)")
        if (bad) Recovery3D.autoRepair(ctx, "claro $hotP%, escuro $darkP%", appInFront)
    }

    private fun frame(frameTimeNanos: Long) {
        scheduled = false
        if (destroyed || !visible) return
        // 30 quadros por segundo enquanto anima: pula um quadro de tela sim, outro não
        if (cap30 && wasActive && lastDraw != 0L && frameTimeNanos - lastDraw < 30_000_000L) { requestFrame(); return }
        val dt = if (lastNanos == 0L) 1f / 60 else ((frameTimeNanos - lastNanos) / 1e9f).coerceIn(0f, .1f)
        lastNanos = frameTimeNanos
        val extra = extraStep?.invoke(dt) ?: false
        // raios: só dentro da janela de animação (papel de parede); cada raio redesenha o carro
        val windowOpen = ambientWindowMs <= 0 || android.os.SystemClock.uptimeMillis() < ambientUntil
        world.flashOk = windowOpen
        val busy = world.tick(frameTimeNanos, dt) || extra
        val moving = orbit.step(dt)
        // nunca envia quadro para SwapChain com Surface destruída/inválida ou dimensão 1x1
        val sc = swap
        if (sc != null) {
            val surf = lastSurface
            if (surf == null || !surf.isValid) {
                Diag.log("Tela 3D: superfície perdida antes do quadro; soltando SwapChain")
                detachSurfaceInternal()
                lastNanos = 0L
                return
            }
        }
        val canRender = sc != null && width >= 2 && height >= 2
        // chuva: SEMPRE animada, no máximo 20 fps, desenhando só os pingos por cima da imagem pronta do carro
        val raining = world.rainParams(rainP)
        val composite = canRender && (cacheFrames || raining) && ensureTarget()
        val stormOn = world.ambient && !raining && windowOpen
        if (world.ambient && !windowOpen) world.calm()
        val rainDue = raining && composite && frameTimeNanos - lastDraw >= 48_000_000L
        val ambientDue = stormOn && frameTimeNanos - lastDraw >= 48_000_000L
        val active = busy || moving || stormOn
        // resolução dinâmica: menor durante o movimento; parou = volta a 100% neste quadro
        val wantLow = dynRes && (moving || busy)
        if (wantLow != lowRes) { setLowRes(wantLow); if (!wantLow) drawnVersion = -1 }
        wasActive = active
        // cena parada: liga o refino temporal (TAA) e desenha REFINE quadros a mais; em movimento volta ao FXAA
        if (!aaForced) {
            val wantTaa = msaa && !active
            if (wantTaa != taaOn) setTaa(wantTaa)
            else if (taaOn && world.version != drawnVersion) settle = maxOf(settle, REFINE)
        }
        var skipped = false
        val full = busy || moving || ambientDue || settle > 0 || world.version != drawnVersion || (composite && !cacheValid)
        val light = !full && composite && cacheValid && (rainDue || hudDirty)
        if (canRender && sc != null && light) {
            // só pingos e textos por cima do último quadro do carro (quase nada para a placa de vídeo)
            lastDraw = frameTimeNanos
            val rmg = engine.renderableManager
            rmg.setLayerMask(rmg.getInstance(rainEntity), 0xff, if (raining) 1 else 0)
            if (raining) rainMi.setParameter("params", rainP[0], rainP[1], width.toFloat() / height, rainP[2])
            if (renderer.beginFrame(sc, frameTimeNanos)) {
                renderer.render(compView)
                hud?.render(renderer)
                renderer.endFrame()
                hudDirty = false
                refused = 0
            } else {
                skipped = true
                if (++refused >= 90) { refused = 0; rebuildSwap() }
            }
        } else if (canRender && sc != null && full) {
            lastDraw = frameTimeNanos
            drawnVersion = world.version
            val e = orbit.eye()
            // "para cima" da câmera perpendicular à direção do olhar (vista de cima não gira)
            val sp = Math.sin(orbit.pitch.toDouble()); val cp = Math.cos(orbit.pitch.toDouble())
            val sy = Math.sin(orbit.yaw.toDouble()); val cy = Math.cos(orbit.yaw.toDouble())
            camera.lookAt(e[0], e[1], e[2], orbit.tx.toDouble(), orbit.ty.toDouble(), orbit.tz.toDouble(), -sp * sy, cp, -sp * cy)
            // papel de parede: o carro inteiro dentro da faixa livre nesta câmera (antes dos pontos usarem a projeção)
            guardFraming()
            onCamera?.let { cb ->
                camera.getViewMatrix(viewD); camera.getProjectionMatrix(projD)
                cb(viewD, projD, e)
            }
            camera.getModelMatrix(modelD)
            for (i in 0 until 16) model[i] = modelD[i].toFloat()
            world.prepare(model, width.toFloat() / height)
            if (renderer.beginFrame(sc, frameTimeNanos)) {
                if (composite) {
                    // o carro vai para a imagem guardada; a tela recebe ela + pingos + textos
                    view.renderTarget = rt
                    renderer.render(view)
                    val rmg = engine.renderableManager
                    rmg.setLayerMask(rmg.getInstance(rainEntity), 0xff, if (raining) 1 else 0)
                    if (raining) rainMi.setParameter("params", rainP[0], rainP[1], width.toFloat() / height, rainP[2])
                    renderer.render(compView)
                    cacheValid = true
                } else {
                    if (view.renderTarget != null) view.renderTarget = null
                    cacheValid = false
                    renderer.render(view)
                }
                if (watchDue()) readCarPixels()
                hud?.render(renderer)
                renderer.endFrame()
                hudDirty = false
                refused = 0
                onFrame?.invoke(frameTimeNanos)
                countStat(frameTimeNanos, active)
                if (settle > 0) settle--
            } else {
                // a biblioteca pulou o quadro (placa de vídeo ocupada): tenta de novo no próximo,
                // senão a tela ficava preta/velha até alguém tocar
                drawnVersion = -1
                skipped = true
                // vigia: muitos quadros recusados seguidos = superfície "presa" (tela preta até reativar o
                // papel de parede); refaz a ligação com a superfície
                if (++refused >= 90) { refused = 0; rebuildSwap() }
            }
        }
        if (busy || moving || stormOn || (raining && composite) || skipped || settle > 0) requestFrame() else lastNanos = 0L
    }

    /** quadros extras depois de a superfície surgir/voltar: o primeiro às vezes não chega à tela */
    private var settle = 0
    private fun resettle() { settle = maxOf(settle, if (taaOn) REFINE else 8) }

    /**
     * Refino das bordas com a cena parada: o TAA desloca a câmera menos de um pixel a cada quadro e
     * mistura com os anteriores. Acaba com o "pontilhado" das costuras da tampa, o contorno da lanterna
     * e o brilho serrilhado das maçanetas (aliasing de reflexo, que MSAA e FXAA não pegam). Só liga
     * parado: em movimento o TAA deixaria rastro. Custo: REFINE quadros a mais depois de cada parada.
     */
    private var taaOn = false
    /** teste (debugAa): suavização fixa, sem o refino automático */
    private var aaForced = false
    private fun setTaa(on: Boolean) {
        taaOn = on
        view.temporalAntiAliasingOptions = View.TemporalAntiAliasingOptions().apply { enabled = on }
        view.antiAliasing = if (msaa && !on) View.AntiAliasing.FXAA else View.AntiAliasing.NONE
        if (on) settle = maxOf(settle, REFINE)
    }

    /* ---------------- papel de parede: área livre dos botões do launcher ---------------- */

    /** faixa vertical da tela (frações da altura REAL da tela) onde o carro deve caber; 0..1 = tela toda */
    private var safeTop = 0f
    private var safeBottom = 1f
    private var realHeight = 0

    fun setSafeArea(top: Float, bottom: Float, screenRealHeight: Int) {
        safeTop = top; safeBottom = bottom; realHeight = screenRealHeight
        applyFraming(); drawnVersion = -1; requestFrame()
    }

    private val banded get() = (safeTop > 0f || safeBottom < 1f) && height > 1
    /** enquadramento pedido (antes da trava da faixa livre): meia altura do quadro e centro (fração da altura, de cima) */
    private var baseHh = NEAR * Math.tan(Math.toRadians(15.0))
    private var baseCenter = .5

    /** encolhe e sobe a imagem para o carro ficar inteiro dentro da faixa livre */
    private fun applyFraming() {
        var hh = NEAR * Math.tan(Math.toRadians(15.0))   // metade da altura do quadro (30° na vertical)
        var center = .5
        if (banded) {
            // o papel de parede cobre a tela inteira (o buffer pode ser menor pela qualidade: não importa)
            val top = safeTop
            val bottom = safeBottom
            val free = (bottom - top).coerceIn(.2f, 1f)
            val k = min(1f, free * FIT)               // < 1 = afasta (carro menor)
            hh /= k
            // zoom e altura escolhidos nos botões do papel de parede (a trava abaixo garante a faixa livre)
            hh /= zoom.coerceIn(ZOOM_MIN, ZOOM_MAX)
            // quadro descido = imagem sobe: o centro da cena vai para o meio da faixa livre (+ ajuste ▲▼)
            center = (top + bottom) / 2.0 - shiftY
            Diag.log("Papel de parede: faixa livre ${"%.2f".format(top)}..${"%.2f".format(bottom)} · escala ${"%.2f".format(k)} · zoom ${"%.2f".format(zoom)} · altura ${"%+.2f".format(shiftY)}")
        }
        baseHh = hh; baseCenter = center
        val aspect = width.toDouble() / height
        // carro deslocado para o lado (botões ◀ ● ▶ do papel de parede): fração da largura da tela
        setFrustum(hh, -(1 - 2 * center) * hh, -shiftX * 2 * hh * aspect)
        fitOk = false
    }

    private fun setFrustum(hh: Double, yc: Double, xc: Double) {
        val hw = hh * width.toDouble() / height
        camera.setProjection(Camera.Projection.PERSPECTIVE, xc - hw, xc + hw, yc - hh, yc + hh, NEAR, FAR)
    }

    /* trava da faixa livre: resultado da última conferência (os botões usam para não passar do limite) */
    private var fitOk = false
    private var fitHh = 0.0
    private var hhNow = 0.0
    private var ycLo = 0.0
    private var ycHi = 0.0

    /**
     * Papel de parede: projeta o contorno do carro (CarHull + acessórios) com a câmera deste quadro e ajusta
     * o quadro para o carro inteiro caber na faixa livre do launcher (entre a barra de status e os cartões)
     * e na largura da tela. Vale para tudo: vista de descanso, zoom/altura dos botões, câmera Dinâmica,
     * Cinema, portas abrindo e arrasto. Só afasta/desloca o necessário; nunca aproxima além do pedido.
     */
    private fun guardFraming() {
        if (!banded) return
        val pts = world.hull()
        camera.getViewMatrix(viewD)
        val v = viewD
        var xMin = Double.MAX_VALUE; var xMax = -Double.MAX_VALUE
        var yMin = Double.MAX_VALUE; var yMax = -Double.MAX_VALUE
        var i = 0
        while (i < pts.size) {
            val x = pts[i].toDouble(); val y = pts[i + 1].toDouble(); val z = pts[i + 2].toDouble()
            i += 3
            val depth = -(v[2] * x + v[6] * y + v[10] * z + v[14])
            // câmera dentro/rente ao carro: não dá para medir; fica o enquadramento pedido
            if (depth < .05) { applyBaseFrustum(); return }
            val s = NEAR / depth
            val xs = (v[0] * x + v[4] * y + v[8] * z + v[12]) * s
            val ys = (v[1] * x + v[5] * y + v[9] * z + v[13]) * s
            if (xs < xMin) xMin = xs; if (xs > xMax) xMax = xs
            if (ys < yMin) yMin = ys; if (ys > yMax) yMax = ys
        }
        val aspect = width.toDouble() / height
        // limites em coordenadas da tela (−1 embaixo … +1 em cima); a faixa livre já tem folga dos cartões
        val nt = 1.0 - 2.0 * (safeTop + GUARD_MARGIN)
        val nb = 1.0 - 2.0 * (safeBottom - GUARD_MARGIN)
        val side = 1.0 - 2.0 * SIDE_MARGIN
        fitHh = maxOf((yMax - yMin) / (nt - nb), (xMax - xMin) / (2 * side * aspect))
        val hh = maxOf(baseHh, fitHh)
        var lo = yMax - nt * hh; var hi = yMin - nb * hh
        if (lo > hi) { val m = (lo + hi) / 2; lo = m; hi = m }
        // ▲ não empurra o horizonte para fora da tela (sem ele, no alto aparecia só o lago com as montanhas
        // refletidas de cabeça para baixo). Só limita o ajuste do usuário: a câmera olhando de cima (drone,
        // vista de topo) continua como era.
        val fx = -v[2]; val fz = -v[10]
        val fl = Math.sqrt(fx * fx + fz * fz)
        if (fl > 1e-3) {
            val hx = fx / fl; val hz = fz / fl
            val hvz = v[2] * hx + v[10] * hz
            if (hvz < -1e-3) {
                val ysH = NEAR * (v[1] * hx + v[9] * hz) / -hvz
                val nh = 1.0 - 2.0 * (safeTop + HORIZON_MARGIN)
                val ycNoShift = (-(1 - 2 * (baseCenter + shiftY)) * hh).coerceIn(lo, hi)
                val hLo = minOf(ycNoShift, ysH - nh * hh)
                if (hLo > lo && hLo <= hi) lo = hLo
            }
        }
        val yc = (-(1 - 2 * baseCenter) * hh).coerceIn(lo, hi)
        val hw = hh * aspect
        var xlo = xMax - side * hw; var xhi = xMin + side * hw
        if (xlo > xhi) { val m = (xlo + xhi) / 2; xlo = m; xhi = m }
        val xc = (-shiftX * 2 * hw).coerceIn(xlo, xhi)
        setFrustum(hh, yc, xc)
        hhNow = hh; ycLo = lo; ycHi = hi; fitOk = true
    }

    private fun applyBaseFrustum() {
        setFrustum(baseHh, -(1 - 2 * baseCenter) * baseHh, -shiftX * 2 * baseHh * width.toDouble() / height)
        fitOk = false
    }

    /** maior zoom em que o carro ainda cabe inteiro na faixa livre (com a câmera de agora) */
    fun zoomLimit(): Float = if (fitOk && fitHh > 0) (zoom * baseHh / fitHh).toFloat().coerceAtMost(ZOOM_MAX) else ZOOM_MAX

    /**
     * faixa do ajuste ▲▼ (fração da altura da tela; + = sobe) em que o carro ainda cabe inteiro, com o zoom
     * e a câmera de agora; null = ainda sem medida
     */
    fun shiftYRange(): FloatArray? {
        if (!fitOk || hhNow <= 0) return null
        val c0 = baseCenter + shiftY           // centro da faixa livre, sem o ajuste
        val k = -(1 - 2 * c0) * hhNow
        // yc = k − 2·sy·hh  →  sy = (k − yc) / (2·hh)
        val a = ((k - ycHi) / (2 * hhNow)).toFloat(); val b = ((k - ycLo) / (2 * hhNow)).toFloat()
        return floatArrayOf(minOf(a, b), maxOf(a, b))
    }

    /** posição do carro na tela: 0 = no meio, + = para a direita (fração da largura da tela) */
    var shiftX = 0f
        set(v) { if (field != v) { field = v; applyFraming(); cacheValid = false; drawnVersion = -1; requestFrame() } }

    /** zoom do papel de parede (1 = padrão; > 1 = carro maior); a trava da faixa livre limita */
    var zoom = 1f
        set(v) { val c = v.coerceIn(ZOOM_MIN, ZOOM_MAX); if (field != c) { field = c; applyFraming(); cacheValid = false; drawnVersion = -1; requestFrame() } }

    /** altura do carro na tela (fração da altura da tela; + = sobe); a trava da faixa livre limita */
    var shiftY = 0f
        set(v) { if (field != v) { field = v; applyFraming(); cacheValid = false; drawnVersion = -1; requestFrame() } }

    private var lastDraw = 0L
    private var ambientUntil = 0L
    /** papel de parede: anima chuva/raios só por esse tempo após aparecer ou ser tocado (0 = sempre) */
    var ambientWindowMs = 0L

    private fun wakeAmbient() { ambientUntil = android.os.SystemClock.uptimeMillis() + ambientWindowMs }

    /* ---------------- superfície ---------------- */

    private var refused = 0
    private var lastSurface: Surface? = null

    private fun attachDisplay() {
        display.detach()
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
        val d = dm.getDisplay(0) ?: dm.displays.firstOrNull() ?: return
        display.attach(renderer, d)
    }

    private fun detachSurfaceInternal() {
        lastSurface = null
        display.detach()
        dropTarget()
        val sc = swap
        if (sc != null) {
            swap = null
            engine.destroySwapChain(sc)
            // espera a thread do Filament soltar a EGLSurface/ANativeWindow antes de recriar ou retornar
            engine.flushAndWait()
        }
    }

    private fun rebuildSwap() {
        if (destroyed) return
        val s = lastSurface?.takeIf { it.isValid } ?: run { detachSurfaceInternal(); return }
        Diag.log("Tela 3D: superfície presa; refazendo")
        try {
            detachSurfaceInternal()
            lastSurface = s
            swap = engine.createSwapChain(s, ui.swapChainFlags)
            attachDisplay()
            cacheValid = false; drawnVersion = -1; resettle(); requestFrame()
        } catch (t: Throwable) {
            Diag.log("Tela 3D: não deu para refazer: $t")
            detachSurfaceInternal()
        }
    }

    override fun onNativeWindowChanged(surface: Surface) {
        if (destroyed || !surface.isValid) {
            Diag.log("Tela 3D: superfície inválida em onNativeWindowChanged")
            return
        }
        // destrói a SwapChain anterior COM flushAndWait() antes de criar a nova (evita EGL_BAD_ALLOC / EGL_BAD_SURFACE)
        detachSurfaceInternal()
        try {
            lastSurface = surface
            swap = engine.createSwapChain(surface, ui.swapChainFlags)
            refused = 0
            Diag.log("Tela 3D: superfície pronta")
            attachDisplay()
            cacheValid = false
            drawnVersion = -1
            resettle()
            requestFrame()
        } catch (t: Throwable) {
            Diag.log("Tela 3D: erro ao criar superfície: $t")
            detachSurfaceInternal()
        }
    }

    override fun onDetachedFromSurface() {
        detachSurfaceInternal()
    }

    override fun onResized(w: Int, h: Int) {
        resizeSurface(w, h)
    }

    /* ---------------- toque ---------------- */

    private var vt: VelocityTracker? = null
    private var lastX = 0f; private var lastY = 0f
    private var pinching = false
    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { orbit.zoom(d.scaleFactor); requestFrame(); return true }
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { pinching = true; return true }
    })

    fun onTouch(e: MotionEvent, viewWidth: Int): Boolean {
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                vt?.recycle(); vt = VelocityTracker.obtain(); vt?.addMovement(e)
                lastX = e.x; lastY = e.y; pinching = false
                orbit.stop(); wakeAmbient(); onInteract?.invoke()
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                if (!pinching && e.pointerCount == 1) {
                    orbit.drag(e.x - lastX, e.y - lastY, viewWidth)
                    requestFrame()
                }
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_POINTER_UP -> pinching = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt?.let {
                    it.addMovement(e); it.computeCurrentVelocity(1000)
                    if (!pinching) orbit.fling(it.xVelocity * .35f, it.yVelocity * .2f, viewWidth)
                    it.recycle()
                }
                vt = null
                onInteract?.invoke()
                requestFrame()
            }
        }
        return true
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        visible = false
        main.removeCallbacksAndMessages(null)
        Prefs.get(ctx).unregisterOnSharedPreferenceChangeListener(prefs)
        world.listeners.remove(listener)
        world.exposureListeners.remove(exposure)
        Choreographer.getInstance().removeFrameCallback(this)
        ui.detach()
        detachSurfaceInternal()
        // garante que nenhum comando pendente use hud/views/materiais antes de destruir
        engine.flushAndWait()
        hud?.destroy(); hud = null
        view.colorGrading = null
        engine.destroyColorGrading(colorGrading)
        compScene.remove(bgEntity); compScene.remove(rainEntity)
        engine.destroyEntity(bgEntity); EntityManager.get().destroy(bgEntity)
        engine.destroyEntity(rainEntity); EntityManager.get().destroy(rainEntity)
        engine.destroyMaterialInstance(bgMi); engine.destroyMaterialInstance(rainMi)
        quadMesh.destroy(engine); screenMesh.destroy(engine)
        engine.destroyView(compView); engine.destroyScene(compScene)
        engine.destroyCameraComponent(compCamEntity); EntityManager.get().destroy(compCamEntity)
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyCameraComponent(camEntity)
        EntityManager.get().destroy(camEntity)
    }
}
