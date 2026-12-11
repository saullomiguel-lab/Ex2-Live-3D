package br.com.ex2.live3d

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/** Tela do app: a cena 3D em tela cheia com janelas flutuantes em volta do carro. */
class MainActivity : Activity() {
    private lateinit var world: World
    private lateinit var driver: SceneDriver
    private lateinit var vp: Viewport3D
    private val main = Handler(Looper.getMainLooper())
    private val ctx: Context get() = this

    private lateinit var root: FrameLayout
    private lateinit var carTitle: TextView
    private lateinit var carSummary: TextView
    private lateinit var topView: CarTopView
    private lateinit var hourText: TextView
    private lateinit var hourMode: TextView
    private lateinit var dayTrack: DayTrack
    private lateinit var nowBtn: IconButton
    private lateinit var tempView: TempView
    private val viewBtns = LinkedHashMap<String, IconButton>()
    private val lightBtns = LinkedHashMap<String, IconButton>()
    /** tudo o que buildUi() pôs na tela (sai e volta quando o tema claro/escuro troca) */
    private val uiViews = ArrayList<View>()
    /** pontos de toque das portas (somem com o painel do Tuning aberto) */
    private var hotspotsView: View? = null
    private var currentView: String? = "front-34"
    private var frames = 0
    private var fps = 0f
    private var fpsAt = 0L

    private fun bgColor() = if (Ui.dark) 0xFF0B1118.toInt() else 0xFFE6EAF0.toInt()

    /* ======================= abertura sem tela vazia ======================= */

    /** fundo do primeiro quadro: degradê no tom do app (dia ou noite) — nunca uma tela vazia */
    private fun buildBackdrop() {
        val bd = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(bgColor(), shade(bgColor(), .86f), shade(bgColor(), .68f))
            )
        }
        root.addView(bd, 0, FrameLayout.LayoutParams(-1, -1))
        backdrop = bd
    }

    private fun shade(c: Int, f: Float) =
        Color.rgb((Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt()) or (c and 0xFF000000.toInt())

    /** barra de carregamento com a logo Geely no meio (só nesta abertura, some quando o carro entra) */
    private fun buildBootBar() {
        val w = Ui.dpi(ctx, 300); val h = Ui.dpi(ctx, 56)
        // segue o tema: no modo escuro a trilha e a logo invertem junto com a interface
        val light = Ui.dark
        val track = FrameLayout(this).apply {
            background = Ui.rounded(if (light) 0x38FFFFFF else 0x14000000, h / 2f)
            clipToOutline = true
        }
        val fill = View(this).apply { background = Ui.rounded(0x8C1557E6.toInt(), h / 2f) }
        track.addView(fill, FrameLayout.LayoutParams(1, -1, Gravity.START))
        track.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo_geely)
            imageTintList = ColorStateList.valueOf(if (light) 0xFFF4F7FB.toInt() else Ui.TEXT)
        }, FrameLayout.LayoutParams(Ui.dpi(ctx, 150), -2, Gravity.CENTER))
        track.alpha = 0f
        root.addView(track, FrameLayout.LayoutParams(w, h, Gravity.CENTER))
        bootBar = track; bootFill = fill
        track.animate().alpha(1f).setDuration(250).start()
        track.post { bootProgressTo(0.08f) }
    }

    /** progresso suave (0..1): sobe para o marco real seguinte, sem pulos */
    private fun bootProgressTo(target: Float) {
        bootTarget = maxOf(bootTarget, target.coerceIn(0f, 1f))
        val fill = bootFill ?: return
        if (bootAnimating) return
        bootAnimating = true
        fill.postOnAnimation(object : Runnable {
            override fun run() {
                val bar = bootBar
                val f = bootFill
                if (bar == null || f == null) { bootAnimating = false; return }
                if (bar.width <= 0) { f.postOnAnimation(this); return }
                bootProgress += (bootTarget - bootProgress) * 0.16f
                if (bootTarget - bootProgress < 0.004f) bootProgress = bootTarget
                (f.layoutParams as FrameLayout.LayoutParams).width = maxOf(1, (bar.width * bootProgress).toInt())
                f.requestLayout()
                if (bootProgress < bootTarget) f.postOnAnimation(this) else bootAnimating = false
            }
        })
    }

    /**
     * Termina a barra: o preenchimento vai até o fim (sem sumir no meio) e só então ela sai num fade.
     * `instant` = abertura já pronta (cena e carro na tela): some sem nem passar pelo meio.
     */
    private fun hideBootBar(instant: Boolean = false) {
        val bar = bootBar ?: return
        if (instant) { bootBar = null; bootFill = null; root.removeView(bar); return }
        bootProgressTo(1f)
        val check = object : Runnable {
            override fun run() {
                if (bootProgress < 0.995f && bootBar != null) { bar.postOnAnimation(this); return }
                if (bootBar !== bar) return
                bootBar = null; bootFill = null
                bar.animate().alpha(0f).setDuration(300).setStartDelay(120)
                    .withEndAction { root.removeView(bar) }.start()
            }
        }
        bar.postOnAnimation(check)
    }

    /** valores já conhecidos (prefs, relógio, clima do cache) para a interface que entra antes do 3D */
    private fun refreshPreview() {
        val trim = CarSpec.trim(Prefs.str(ctx, Prefs.TRIM, "pro"))
        val paint = CarSpec.paint(Customize.effectivePaint(ctx))
        val plate = Prefs.str(ctx, Prefs.PLATE, "")
        carTitle.put("Geely EX2 ${trim.name}")
        carSummary.put(L.t(paint.name) + " · " + L.t(CarSpec.plateLabel(plate)))
        refreshWallChip()
        val fixed = Prefs.int(ctx, Prefs.HOUR, -1)
        val minute = if (fixed >= 0) fixed else {
            val c = java.util.Calendar.getInstance()
            c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
        }
        hourText.put(SkyClock.hhmm(minute))
        hourMode.put(L.t(if (fixed >= 0) "hora de teste" else "relógio"))
        dayTrack.minute = minute
        nowBtn.on = fixed < 0
        selectView("front-34")
        tempView.text = TempArt.label(WeatherSync.get(ctx).tempC())
        tempView.city = if (Prefs.bool(ctx, Prefs.CITY_ON, true)) WeatherSync.get(ctx).city() else null
        tempView.light = Ui.dark
        closeAll.visibility = View.GONE
    }

    private var lastLayoutW = 0
    private var lastLayoutH = 0

    private fun realScreenSize(): Pair<Int, Int> {
        val (w, h) = try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val b = windowManager.maximumWindowMetrics.bounds
                b.width() to b.height()
            } else {
                val dm = android.util.DisplayMetrics()
                @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(dm)
                dm.widthPixels to dm.heightPixels
            }
        } catch (_: Throwable) {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
        return maxOf(w, h) to minOf(w, h)
    }

    /** modo jogo em tela cheia (só fora da central multimídia: celulares e tablets) */
    private fun enableGameFullscreen() {
        try {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false)
                window.insetsController?.let { ic ->
                    ic.hide(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.navigationBars())
                    ic.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        or View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    )
            }
        } catch (t: Throwable) {
            Diag.log("Fullscreen falhou: ${t.message}")
        }
    }

    private fun applyResponsiveRelayout() {
        if (isFinishing || isDestroyed) return
        when {
            started -> rebuildUi()
            onboardingOverlay != null -> renderOnboardingStep()
            uiViews.isNotEmpty() -> {
                uiViews.forEach { root.removeView(it) }
                uiViews.clear(); viewBtns.clear(); lightBtns.clear(); wallChipActive = null
                buildUi(preview = true)
                refreshPreview()
                uiShield?.bringToFront()
                bootBar?.bringToFront()
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && Ui.compact) enableGameFullscreen()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val tCreate0 = android.os.SystemClock.elapsedRealtime()
        Diag.mark("MainActivity.onCreate início")
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        Ui.insetLeft = 0; Ui.insetRight = 0
        val initDm = resources.displayMetrics
        Ui.updateScale(this, maxOf(initDm.widthPixels, initDm.heightPixels), minOf(initDm.widthPixels, initDm.heightPixels))
        if (Ui.compact) {
            val (rw, rh) = realScreenSize()
            if (rw > 0 && rh > 0) Ui.updateScale(this, rw, rh)
        }
        // até o carro informar, o tema segue o do sistema
        Ui.dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        root = FrameLayout(this)
        root.setBackgroundColor(bgColor())
        if (Ui.compact) {
            root.setOnApplyWindowInsetsListener { v, insets ->
                val cut = insets.displayCutout
                val l = cut?.safeInsetLeft ?: 0
                val r = cut?.safeInsetRight ?: 0
                if (l != Ui.insetLeft || r != Ui.insetRight) {
                    Ui.insetLeft = l; Ui.insetRight = r
                    val w = if (v.width > 0) v.width else realScreenSize().first
                    val h = if (v.height > 0) v.height else realScreenSize().second
                    Ui.updateScale(this, w, h)
                    v.post { applyResponsiveRelayout() }
                }
                insets
            }
            root.addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
                val w = right - left; val h = bottom - top
                if (w > 0 && h > 0 && (w != lastLayoutW || h != lastLayoutH)) {
                    lastLayoutW = w; lastLayoutH = h
                    if (started) vp.setScale(Prefs.scale(this), w, h)
                    if (Ui.updateScale(this, w, h)) v.post { applyResponsiveRelayout() }
                }
            }
        }
        setContentView(root)
        if (Ui.compact) {
            enableGameFullscreen()
            root.post { enableGameFullscreen() }
        }
        // Nada de tela vazia: a última cena do 3D entra já no primeiro quadro (desfocada); sem foto ainda,
        // um degradê no tom do app. Na 1ª abertura, a configuração abre na hora por cima disso tudo.
        buildBackdrop()
        val firstRun = !Prefs.bool(this, Prefs.SETUP_DONE, false)
        if (firstRun) {
            showOnboarding()
        } else {
            // a interface entra na hora, com os valores que já existem; o 3D (cenário e depois o carro) compila atrás
            buildUi(preview = true)
            refreshPreview()
            uiShield = View(this).apply { isClickable = true; isFocusable = true }
            root.addView(uiShield, FrameLayout.LayoutParams(-1, -1))
            buildBootBar()
        }
        Diag.mark("MainActivity.onCreate UI pronta (${android.os.SystemClock.elapsedRealtime() - tCreate0} ms, firstRun=$firstRun)")
        // garante que o 1º frame real da UI seja desenhado e entregue à tela antes de qualquer trabalho 3D
        // na Main Thread (evita corrida que travava a central na Starting Window cinza)
        root.post {
            android.view.Choreographer.getInstance().postFrameCallback {
                if (isFinishing || isDestroyed) return@postFrameCallback
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    Diag.mark("MainActivity: 1º frame da UI desenhado")
                    beginStartup()
                }
            }
        }
    }

    private fun beginStartup() {
        // trabalho pesado em segundo plano; a tela nunca trava
        Startup.prepare(this) {
            if (isFinishing || isDestroyed) return@prepare
            val report = CrashGuard.report(ctx)
            val err = Startup.error
            when {
                err != null -> showReport("Falha ao preparar os efeitos:\n" + Log.trace(err) + "\n\n" + (report ?: Diag.dump()), retry = false)
                report != null -> {
                    // monitor de erros: a abertura anterior falhou. 1ª vez: tenta de novo sozinho; 2ª vez seguida:
                    // tenta com a qualidade Econômica (mais leve); só depois mostra o relatório
                    val streak = Prefs.int(ctx, CrashGuard.STREAK, 0) + 1
                    Prefs.get(ctx).edit().putInt(CrashGuard.STREAK, streak).apply()
                    when (streak) {
                        1 -> { Diag.log("Monitor: a abertura anterior falhou; tentando de novo sozinho"); CrashGuard.keep(ctx); start3D() }
                        2 -> {
                            Diag.log("Monitor: falhou de novo; abrindo com a qualidade Econômica")
                            Prefs.get(ctx).edit().putString(Prefs.QUALITY, "economica").apply()
                            CrashGuard.keep(ctx); start3D()
                        }
                        else -> showReport(report, retry = true)
                    }
                }
                else -> start3D()
            }
        }
    }

    private var started = false

    /** relatório do erro da vez anterior (foto desta tela ajuda a corrigir) */
    private fun showReport(text: String, retry: Boolean) {
        onboardingOverlay?.let { root.removeView(it); onboardingOverlay = null }
        onboardingActive = false
        val box = Ui.panel(ctx).apply {
            addView(Ui.text(ctx, "O 3D não abriu da última vez", 22f, Ui.TEXT, true))
            addView(Ui.text(ctx, "Tire uma foto desta tela e me envie. Arquivo: " + CrashGuard.path(ctx), 14f, Ui.MUTED))
            val body = Ui.text(ctx, text, 12f, Ui.TEXT).apply { typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true) }
            addView(ScrollView(ctx).apply { addView(body) }, Ui.lp(-1, Ui.dpi(ctx, 420)).apply { topMargin = Ui.dpi(ctx, 10) })
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            if (retry) row.addView(pill(ctx, "Tentar abrir o 3D", primary = true) {
                CrashGuard.clear(ctx); root.removeView(this@apply.parent as View)
                start3D()
            })
            row.addView(pill(ctx, "Fechar") { finish() }, Ui.lp().apply { leftMargin = Ui.dpi(ctx, 12) })
            addView(row, Ui.lp().apply { topMargin = Ui.dpi(ctx, 12) })
        }
        val holder = FrameLayout(ctx)
        holder.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { setMargins(Ui.dpi(ctx, 60), 0, Ui.dpi(ctx, 60), 0) })
        root.addView(holder, FrameLayout.LayoutParams(-1, -1))
    }

    private lateinit var surface: SurfaceView

    private fun requestLocationIfNeeded() {
        // localização do carro (cidade, clima, nascer/pôr do sol): sem pedir, o sistema negava e o app ficava em São Paulo
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 7) } catch (_: Throwable) { }
        }
    }

    private fun start3D() {
        CrashGuard.begin(ctx)
        if (!onboardingActive) requestLocationIfNeeded()
        val tAcq0 = android.os.SystemClock.elapsedRealtime()
        Diag.mark("Tela: criando a cena")
        world = World.acquire(this)
        Diag.mark("Tela: cena criada (${android.os.SystemClock.elapsedRealtime() - tAcq0} ms)")
        driver = SceneDriver(this, world)
        val sv = SurfaceView(this)
        surface = sv
        root.addView(sv, 0, FrameLayout.LayoutParams(-1, -1))
        vp = Viewport3D(world, this)
        vp.appInFront = true
        vp.orbit.set(Orbit.VIEWS.getValue("front-34"), animate = false)
        vp.attach(sv)
        vp.onFrame = { t ->
            CrashGuard.ok(ctx); countFrame(t)
            // a cor da temperatura acompanha o fundo (muda no meio da transição paisagem ↔ estrada)
            if (::tempView.isInitialized) { val l = !world.backdropLight(); if (tempView.light != l) tempView.light = l }
        }
        vp.onInteract = { selectView(null) }
        sv.setOnTouchListener { v, e -> vp.onTouch(e, v.width) }
        // pontos de toque sobre portas, porta-malas e capô (acima do 3D, abaixo das janelas)
        val spots = Hotspots(this, { world.isOpen(it) }) { name -> world.setOpening(name, !world.isOpen(name)); refresh() }
        root.addView(spots, 1, FrameLayout.LayoutParams(-1, -1))
        hotspotsView = spots
        vp.onCamera = { v, p, e -> spots.update(v, p, e) }
        world.openListeners.add(openListener)
        ChargeMonitor.get(this).listeners.add(chargeListener)
        registerReceiver(debugReceiver, android.content.IntentFilter("br.com.ex2.live3d.DEBUG"))
        val dm = resources.displayMetrics
        val surfW = if (root.width > 0) root.width else dm.widthPixels
        val surfH = if (root.height > 0) root.height else dm.heightPixels
        vp.setScale(Prefs.scale(this), surfW, surfH)
        vp.setShadows(Prefs.shadows(this))

        Ui.dark = driver.isNight()
        root.setBackgroundColor(bgColor())
        // a interface do preview sai; entra a ligada ao 3D (mesmo desenho, valores ao vivo)
        uiShield?.let { root.removeView(it); uiShield = null }
        if (uiViews.isNotEmpty()) {
            uiViews.forEach { root.removeView(it) }
            uiViews.clear(); viewBtns.clear(); lightBtns.clear()
        }
        buildUi()
        bootBar?.bringToFront()
        driver.onChange = { refresh() }
        // câmera automática: andando, o carro aparece por trás; 30 s parado, volta para a frente
        driver.onDriving = { moving ->
            if (Prefs.bool(ctx, Prefs.AUTO_CAM, true)) {
                val id = if (moving) "rear-34" else "front-34"
                selectView(id); vp.orbit.set(Orbit.VIEWS.getValue(id), animate = true); vp.requestFrame()
            }
        }
        driver.start()
        selectView("front-34")
        refresh()

        // ordem de aparição (só na 1ª abertura depois de instalar, para aliviar a central):
        // 1) cenário + chão + botões, 2) carro, 3) pontos de toque.
        // Com a cena já aberta (papel de parede rodando) ou com cache, entra tudo junto sem aviso.
        alreadyOpen = world.sceneryReady
        // Na 1ª abertura com onboarding, o carro já carrega silenciosamente em segundo plano atrás do overlay opaco
        if (alreadyOpen || world.warmStart || onboardingActive) world.requestCar()
        // o degradê da abertura é a "tampa": sai num fade quando o cenário fica pronto
        cover = backdrop ?: View(this).apply { setBackgroundColor(bgColor()) }.also {
            root.addView(it, 1, FrameLayout.LayoutParams(-1, -1))
        }
        if (alreadyOpen) {
            revealed = true
            cover?.visibility = View.GONE
            spots.alpha = 1f
            hideBootBar(instant = true)
        } else {
            spots.alpha = 0f
            bootBar?.bringToFront()
            bootProgressTo(if (world.sceneryReady) 0.7f else 0.35f)
        }
        onboardingOverlay?.bringToFront()
        Diag.log("Tela: abertura " + when { alreadyOpen -> "imediata (cena já aberta)"; world.warmStart -> "rápida (cache)"; else -> "em etapas (1ª vez)" })
        hotspots = spots
        world.sceneryListeners.add(sceneryListener)
        world.carListeners.add(carListener)
        started = true
        // aberto pelo botão Editar do widget de carga no papel de parede
        if (intent?.getBooleanExtra(EXTRA_PRICE, false) == true) main.postDelayed({ pickPrice() }, 700)
        vp.setVisible(true)
        if (world.sceneryReady) sceneryListener()
        if (world.carShown) carListener()
        updateHud()
        // idioma do carro ou lado do motorista mudou: monta os painéis de novo
        L.listeners.add(uiListener); DriveSide.listeners.add(uiListener)
        // versão nova no GitHub? (pergunta antes de baixar; adiada durante o onboarding)
        if (!onboardingActive) main.postDelayed({ autoUpdateCheck() }, 4000)
    }

    private val uiListener: () -> Unit = { main.post { if (started && !isFinishing) { rebuildUi(); refresh() } } }

    private var alreadyOpen = false
    private var cover: View? = null
    private var hotspots: View? = null

    /* ---- abertura: degradê, UI na hora e barra com a logo ---- */
    private var backdrop: FrameLayout? = null
    private var uiShield: View? = null
    private var bootBar: View? = null
    private var bootFill: View? = null
    private var bootProgress = 0f
    private var bootTarget = 0f
    private var bootAnimating = false

    /**
     * 1) cenário pronto: o degradê sai num fade e a cena de verdade aparece — com a interface já
     * na tela desde o clique. O carro vem depois, inteiro.
     */
    private val sceneryListener: () -> Unit = {
        world.requestCar()
        bootProgressTo(0.7f)
        if (cover != null && !onboardingActive) {
            main.removeCallbacks(revealAll)
            main.postDelayed(revealAll, 300)     // deixa o primeiro quadro do cenário sair antes de abrir
        }
    }

    /** a cena aparece; o carro entra quando estiver todo pronto (a barra vai a 100% com ele) */
    private var revealed = false
    private val revealAll = Runnable {
        if (revealed || onboardingActive) return@Runnable
        revealed = true
        cover?.animate()?.alpha(0f)?.setDuration(550)?.withEndAction { cover?.visibility = View.GONE }?.start()
        // se o carro já estava pronto atrás da tampa, ele aparece junto com o cenário: os pontos vêm depois
        if (world.carShown) main.postDelayed({ carListener0() }, 900)
        refresh()
    }

    /** carro na tela: os pontos de toque (portas/capô/porta-malas) por último; a barra termina aqui */
    private val carListener: () -> Unit = { carListener0(); bootProgressTo(1f); hideBootBar() }
    private fun carListener0() {
        if (!revealed) return    // carro chegou antes da cena aparecer: os pontos entram junto com ela
        hotspots?.animate()?.alpha(1f)?.setStartDelay(0)?.setDuration(if (alreadyOpen) 200 else 450)?.start()
    }

    /** ajustes ao vivo para testes no emulador (adb shell am broadcast -a br.com.ex2.live3d.DEBUG --es sun 3) */
    private val debugReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) {
            i.extras?.keySet()?.forEach { k -> world.debug(k, i.getStringExtra(k) ?: "") }
            if (i.hasExtra("view")) Orbit.VIEWS[i.getStringExtra("view")]?.let { vp.orbit.set(it, false); vp.requestFrame() }
            if (i.hasExtra("watch")) vp.rewatch()
            i.getStringExtra("aa")?.let { vp.debugAa(it) }   // teste: suavização (ver Viewport3D.debugAa)
            if (i.hasExtra("settings")) showSettings(i.getStringExtra("settings") ?: "carro")
            // câmera num ponto exato (teste): --es pos "x,y,z" (olha para o centro do carro)
            i.getStringExtra("pos")?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 3 }?.let { p ->
                vp.orbit.set(Orbit.Pose.from(p.toFloatArray(), floatArrayOf(0f, .72f, .05f)), false); selectView(null); vp.requestFrame()
            }
            if (i.hasExtra("gear")) driver.debugGear = i.getStringExtra("gear")?.takeIf { it.isNotEmpty() && it != "-" }
            if (i.hasExtra("time")) pickTime(Prefs.DUSK, driver.dusk())
            // teste: liga/desliga uma luz como o botão (--es light farol|brake|drl|left|right|hazard|alta)
            i.getStringExtra("light")?.let { toggleLight(it) }
            if (i.hasExtra("charge")) ChargeMonitor.get(ctx).simulate()   // teste: carga simulada
            // teste: grava uma preferência (--es pref demoDrive=true | bgFree=60 | driveCam=cinema)
            i.getStringExtra("pref")?.split('=', limit = 2)?.takeIf { it.size == 2 }?.let { (k, v) ->
                val ed = Prefs.get(ctx).edit()
                when { v == "true" || v == "false" -> ed.putBoolean(k, v == "true"); v.toIntOrNull() != null -> ed.putInt(k, v.toInt()); else -> ed.putString(k, v) }
                ed.apply()
            }
            // teste: idioma (--es lang en|ar|th|auto…), lado do motorista (--es side right|left|auto), pergunta da chuva (--es rainask 1)
            i.getStringExtra("lang")?.let { Prefs.get(ctx).edit().putString(Prefs.LANG, it).apply(); L.init(ctx) }
            i.getStringExtra("side")?.let { Prefs.get(ctx).edit().putString(Prefs.DRIVE_SIDE, it).apply(); rebuildUi(); refresh() }
            if (i.hasExtra("rainask")) {
                Prefs.get(ctx).edit().putBoolean(Prefs.AUTO_WEATHER, true).putBoolean(Prefs.RAIN_OK, false).remove(Prefs.RAIN_SNOOZE).apply()
                driver.debugForecast = if (i.getStringExtra("rainask") == "0") null else "chuva"; driver.applyEnv()
            }
            if (i.hasExtra("update")) autoUpdateCheckNow()
            i.getStringExtra("installfile")?.let { Updater.installLocal(ctx, it); showSettings("atualizacoes") }
        }
    }

    /** porta/tampa abriu: a câmera vai até ela */
    private val openListener: (String) -> Unit = { name ->
        Orbit.forOpening(name)?.let { vp.orbit.set(it, animate = true); selectView(null); vp.requestFrame() }
        main.post { refresh() }
    }

    override fun onNewIntent(i: android.content.Intent?) {
        super.onNewIntent(i)
        if (started && i?.getBooleanExtra(EXTRA_PRICE, false) == true) pickPrice()
    }

    companion object { const val EXTRA_PRICE = "editChargePrice" }

    /** permitiu a localização: busca clima e cidade de novo já com a posição certa */
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == 7 && res.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) {
            Diag.log("Localização permitida")
            Prefs.get(ctx).edit().remove(Prefs.CITY_AT).apply()
            WeatherSync.get(ctx).refresh()
        }
    }

    override fun onResume() { super.onResume(); App.activityForeground = true; if (started) { vp.setVisible(true); driver.applyScene(); driver.applyEnv(); refreshWallChip() } }
    override fun onPause() { App.activityForeground = false; if (started) vp.setVisible(false); super.onPause() }

    /** escondido (CarPlay, outro app) pelo tempo de "Liberar memória": o app fecha e solta o 3D */
    private val closeIdle = Runnable { if (!isFinishing) { Diag.log("App: em segundo plano há muito tempo, fechado para liberar memória"); finish() } }
    override fun onStart() { super.onStart(); main.removeCallbacks(closeIdle) }
    override fun onStop() {
        super.onStop()
        val secs = Prefs.int(ctx, Prefs.BG_FREE, Live3DService.BG_FREE_SECS)
        if (secs > 0 && !isChangingConfigurations) main.postDelayed(closeIdle, secs * 1000L)
    }

    /** o sistema trocou claro/escuro (a tela não é recriada: o 3D continua) */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (started) driver.applyEnv()
    }

    /** voltar fecha primeiro a janela aberta (ajustes), depois o app */
    @Deprecated("Android 9 da central")
    override fun onBackPressed() {
        if (onboardingOverlay != null) {
            if (onbStep == 3 && !onbPlateAsk) { onbPlateAsk = true; renderOnboardingStep(); return }
            if (onbStep > 1) { onbStep--; if (onbStep == 3) onbPlateAsk = true; renderOnboardingStep(); return }
            @Suppress("DEPRECATION") super.onBackPressed()
            return
        }
        pickerClose?.let { it(); return }
        if (sheet != null) { closeSheet(); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        if (started) {
            world.openListeners.remove(openListener)
            ChargeMonitor.get(this).listeners.remove(chargeListener)
            L.listeners.remove(uiListener); DriveSide.listeners.remove(uiListener)
            world.sceneryListeners.remove(sceneryListener)
            world.carListeners.remove(carListener)
            try { unregisterReceiver(debugReceiver) } catch (_: Exception) { }
            driver.stop(); vp.destroy(); World.release()
        }
        super.onDestroy()
    }

    private fun countFrame(t: Long) {
        frames++
        if (fpsAt == 0L) fpsAt = t
        if (t - fpsAt > 1_000_000_000L) { fps = frames * 1e9f / (t - fpsAt); frames = 0; fpsAt = t }
    }

    /* ======================= montagem ======================= */

    /**
     * põe um painel na tela. Volante à direita: os painéis trocam de lado (o que fica à esquerda no Brasil
     * vai para a direita). Em árabe a tela toda já é espelhada pelo Android (direita para a esquerda).
     */
    private fun place(v: View, gravity: Int, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) {
        val swap = DriveSide.rhd(ctx)
        var g = gravity
        if (swap) {
            val h = g and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK
            g = (g and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK.inv()) or when (h) { Gravity.START -> Gravity.END; Gravity.END -> Gravity.START; else -> h }
        }
        val hGrav = g and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK
        val startInset = if (Ui.compact && hGrav == Gravity.START) (if (L.rtl) Ui.insetRight else Ui.insetLeft) else 0
        val endInset = if (Ui.compact && hGrav == Gravity.END) (if (L.rtl) Ui.insetLeft else Ui.insetRight) else 0
        root.addView(v, FrameLayout.LayoutParams(-2, -2, g).apply {
            topMargin = Ui.dpi(ctx, t); bottomMargin = Ui.dpi(ctx, b)
            marginStart = Ui.dpi(ctx, if (swap) r else l) + startInset
            marginEnd = Ui.dpi(ctx, if (swap) l else r) + endInset
        })
        uiViews.add(v)
    }

    /** a temperatura e o widget de carga vão para o canto oposto ao do cartão do carro */
    private fun widgetsMirrored() = DriveSide.mirrored(ctx)

    /** botão pequeno de ícone + texto em linha (cartão do carro) */
    private fun chip(icon: Int, label: String, primary: Boolean = false, onClick: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = Ui.rounded(if (primary) Ui.CHIP_ON else Ui.CHIP, Ui.dp(ctx, 14f))
        setPadding(Ui.dpi(ctx, 14), 0, Ui.dpi(ctx, 16), 0)
        minimumHeight = Ui.dpi(ctx, 48)
        val fg = if (primary) Color.WHITE else Ui.ICON
        addView(ImageView(ctx).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(fg) }, Ui.lp(Ui.dpi(ctx, 22), Ui.dpi(ctx, 22)))
        addView(Ui.text(ctx, label, 15.5f, if (primary) Color.WHITE else Ui.TEXT, true), Ui.lp().apply { leftMargin = Ui.dpi(ctx, 8) })
        setOnClickListener { onClick() }
    }

    private fun buildUi(preview: Boolean = false) {
        val m = 18
        // árabe: a tela inteira da direita para a esquerda (textos, ajustes, ordem dos botões)
        root.layoutDirection = if (L.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        // temperatura externa: canto de cima à direita, como na tela inicial do carro (não recebe toques)
        tempView = TempView(ctx).apply { mirror = widgetsMirrored() }
        root.addView(tempView, FrameLayout.LayoutParams(-1, -1))
        uiViews.add(tempView)
        // carregando: o widget de carga entra no lugar da temperatura
        chargeView = ChargeView(ctx, onEdit = { pickPrice() }, onClose = { ChargeMonitor.get(ctx).close() }).apply { mirror = widgetsMirrored() }
        root.addView(chargeView, FrameLayout.LayoutParams(-1, -1))
        uiViews.add(chargeView)

        // --- cartão do carro (topo esquerdo): nome, cor/placa e ações
        val card = Ui.panel(ctx).apply {
            setPadding(Ui.dpi(ctx, 20), Ui.dpi(ctx, 16), Ui.dpi(ctx, 16), Ui.dpi(ctx, 16))
            carTitle = Ui.text(ctx, "Geely EX2", 24f, Ui.TEXT, true)
            carSummary = Ui.text(ctx, "", 15f, Ui.MUTED)
            addView(carTitle); addView(carSummary, Ui.lp().apply { topMargin = Ui.dpi(ctx, 2) })
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(chip(R.drawable.ic_edit, "Editar carro", primary = true) { showSetup(first = false) })
            // um toque: ativa o papel de parede 3D; ativo, o mesmo botão desativa (volta ao da central)
            wallChip = chip(R.drawable.ic_wallpaper, "Ativar papel de parede") { toggleWallpaper() }
            row.addView(wallChip, Ui.lp().apply { leftMargin = Ui.dpi(ctx, 8) })
            row.addView(chip(R.drawable.ic_gear, "Ajustes") { showSettings("carro") }, Ui.lp().apply { leftMargin = Ui.dpi(ctx, 8) })
            row.addView(chip(R.drawable.ic_view_34, "Personalizar") { showCustomizeSheet() }, Ui.lp().apply { leftMargin = Ui.dpi(ctx, 8) })
            addView(row, Ui.lp().apply { topMargin = Ui.dpi(ctx, 14) })
        }
        place(card, Gravity.TOP or Gravity.START, m, m)

        // --- vistas (coluna esquerda)
        val views = Ui.panel(ctx).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dpi(ctx, 10), Ui.dpi(ctx, 10), Ui.dpi(ctx, 10), Ui.dpi(ctx, 2))
            listOf("front-34" to (R.drawable.ic_view_34 to "3/4 frente"), "front" to (R.drawable.ic_view_front to "Frente"),
                "side" to (R.drawable.ic_view_side to "Lateral"), "rear-34" to (R.drawable.ic_view_rear to "Traseira"),
                "top" to (R.drawable.ic_view_top to "Topo")).forEach { (id, v) ->
                val b = IconButton(ctx, v.first, v.second, 62)
                b.setOnClickListener {
                    if (preview) return@setOnClickListener
                    selectView(id); vp.orbit.set(Orbit.VIEWS.getValue(id), animate = true); vp.requestFrame()
                }
                viewBtns[id] = b
                addView(b, Ui.lp(Ui.dpi(ctx, 84)).apply { bottomMargin = Ui.dpi(ctx, 8) })
            }
        }
        place(views, Gravity.BOTTOM or Gravity.START, m, 0, 0, m)

        // --- portas e tampas (direita, meio)
        val doors = Ui.panel(ctx).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dpi(ctx, 16), Ui.dpi(ctx, 14), Ui.dpi(ctx, 16), Ui.dpi(ctx, 16))
            addView(Ui.text(ctx, "Portas", 16f, Ui.TEXT, true))
            topView = CarTopView(ctx, { if (preview) false else world.isOpen(it) }) { name ->
                if (!preview) { world.setOpening(name, !world.isOpen(name)); refresh() }
            }
            addView(topView, Ui.lp().apply { topMargin = Ui.dpi(ctx, 6) })
            // fecha portas, porta-malas e capô de uma vez (só aparece com 2 ou mais abertas)
            closeAll = pill(ctx, "Fechar tudo") {
                if (!preview) {
                    Openings.all.forEach { world.setOpening(it, false) }
                    topView.invalidate(); refresh()
                }
            }.apply {
                Ui.setTextSp(this, 15f); minHeight = Ui.dpi(ctx, 44); setPadding(Ui.dpi(ctx, 16), Ui.dpi(ctx, 8), Ui.dpi(ctx, 16), Ui.dpi(ctx, 8))
                visibility = View.GONE
            }
            addView(closeAll, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 10) })
        }
        place(doors, Gravity.CENTER_VERTICAL or Gravity.END, 0, 40, m)
        doorsPanel = doors

        // --- luzes (direita, embaixo)
        val lights = Ui.panel(ctx, vertical = false).apply {
            setPadding(Ui.dpi(ctx, 10), Ui.dpi(ctx, 10), Ui.dpi(ctx, 10), Ui.dpi(ctx, 10))
            fun add(id: String, icon: Int, label: String, amber: Boolean = false) {
                val b = IconButton(ctx, icon, label, 62)
                if (amber) b.activeColor = Ui.AMBER
                b.setOnClickListener { toggleLight(id) }
                lightBtns[id] = b
                addView(b, Ui.lp().apply { leftMargin = if (childCount > 0) Ui.dpi(ctx, 8) else 0 })
            }
            add("left", R.drawable.ic_left, "Seta esq.", true)
            add("hazard", R.drawable.ic_hazard, "Alerta", true)
            add("right", R.drawable.ic_right, "Seta dir.", true)
            add("farol", R.drawable.ic_headlight, "Farol")
            add("alta", R.drawable.ic_headlight, "Alto")
            add("drl", R.drawable.ic_drl, "DRL")
            add("brake", R.drawable.ic_brake, "Freio")
        }
        place(lights, Gravity.BOTTOM or Gravity.END, 0, 0, m, m)
        lightsPanel = lights

        // --- linha do dia (embaixo, ao lado das vistas): ver as transições do cenário
        //     (amanhecer, anoitecer, clima e os automáticos ficam em Ajustes → Horário e clima)
        val bar = Ui.panel(ctx, vertical = false).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dpi(ctx, 20), Ui.dpi(ctx, 8), Ui.dpi(ctx, 10), Ui.dpi(ctx, 8))
            val hourBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                hourText = Ui.text(ctx, "", 26f, Ui.TEXT, true)
                hourMode = Ui.text(ctx, "", 13f, Ui.MUTED)
                addView(hourText); addView(hourMode)
            }
            addView(hourBox, Ui.lp(Ui.dpi(ctx, 96)))
            dayTrack = DayTrack(ctx) { m -> Prefs.get(ctx).edit().putInt(Prefs.HOUR, m).apply() }
            addView(dayTrack, Ui.lp(Ui.dpi(ctx, 420), -2).apply { leftMargin = Ui.dpi(ctx, 6) })
            nowBtn = IconButton(ctx, R.drawable.ic_clock, "Agora", 62).apply {
                setOnClickListener { Prefs.get(ctx).edit().putInt(Prefs.HOUR, -1).apply() }
            }
            addView(nowBtn, Ui.lp().apply { leftMargin = Ui.dpi(ctx, 12) })
            // só chovendo: tira a chuva (1 h no clima automático; nublado no clima escolhido à mão)
            rainBtn = IconButton(ctx, R.drawable.ic_rain, "Suspender chuva", 62).apply {
                activeColor = Ui.BLUE; on = true
                setOnClickListener { val auto = Prefs.autoWeather(ctx); RainGate.suspend(ctx); toast(if (auto) "Chuva suspensa por 1 hora" else "Chuva suspensa") }
                visibility = if (!preview && world.raining) View.VISIBLE else View.GONE
            }
            addView(rainBtn, Ui.lp().apply { leftMargin = Ui.dpi(ctx, 8) })
        }
        place(bar, Gravity.BOTTOM or Gravity.START, m + 104 + 12, 0, 0, m)
    }

    /** tema claro/escuro trocou: monta os painéis de novo com a outra paleta (o 3D continua) */
    private fun rebuildUi() {
        uiViews.forEach { root.removeView(it) }
        uiViews.clear(); viewBtns.clear(); lightBtns.clear(); wallChipActive = null
        rainAsk?.let { root.removeView(it); rainAsk = null }
        doorsFitCharging = null
        root.setBackgroundColor(bgColor())
        val sheetOpen = sheetSection
        closeSheet()
        buildUi()
        selectView(currentView)
        hud?.let { root.removeView(it); hud = null; updateHud() }
        sheetOpen?.let { showSettings(it) }
        if (onboardingOverlay != null) {
            renderOnboardingStep()
            onboardingOverlay?.bringToFront()
        }
        Diag.log("Tela: tema " + if (Ui.dark) "escuro" else "claro")
    }


    /* ======================= estado → tela ======================= */

    /** troca o texto só se mudou (trocar pelo mesmo texto refazia o layout da tela inteira) */
    private fun TextView.put(s: CharSequence) { if (text.toString() != s.toString()) text = s }

    private fun refresh() { Guard.run("atualizar a tela") { refreshNow() } }

    private fun refreshNow() {
        // segue o carro: modo noturno da central → interface escura
        val night = driver.isNight()
        if (night != Ui.dark) { Ui.dark = night; rebuildUi() }
        val trim = CarSpec.trim(Prefs.str(ctx, Prefs.TRIM, "pro"))
        val paint = CarSpec.paint(Customize.effectivePaint(ctx))
        val plate = Prefs.str(ctx, Prefs.PLATE, "")
        carTitle.put("Geely EX2 ${trim.name}")
        carSummary.put(L.t(paint.name) + " · " + L.t(CarSpec.plateLabel(plate)))
        refreshWallChip()
        val minute = driver.minute().toInt()
        val fixed = Prefs.int(ctx, Prefs.HOUR, -1) >= 0
        hourText.put(SkyClock.hhmm(minute))
        hourMode.put(L.t(if (fixed) "hora de teste" else "relógio"))
        dayTrack.dawn = driver.dawn(); dayTrack.dusk = driver.dusk(); dayTrack.minute = minute
        nowBtn.on = !fixed
        sheetRefresh?.invoke()
        val ls = world.lightState
        lightBtns["left"]?.on = ls.signal == 1
        lightBtns["right"]?.on = ls.signal == -1
        lightBtns["hazard"]?.on = ls.signal == 2
        lightBtns["farol"]?.on = ls.farol
        lightBtns["alta"]?.on = ls.alta
        lightBtns["drl"]?.on = ls.drl
        lightBtns["brake"]?.on = ls.brake
        topView.invalidate()
        closeAll.visibility = if (Openings.all.count { world.isOpen(it) } >= 2) View.VISIBLE else View.GONE
        // carregamento (no lugar da temperatura) e temperatura externa
        val cm = ChargeMonitor.get(ctx).model()
        val charging = cm.mode != ChargeModel.HIDDEN
        chargeView.model = cm; chargeView.dark = Ui.dark
        chargeView.visibility = if (charging) View.VISIBLE else View.GONE
        fitDoors(charging)
        rainBtn?.let { val v = if (world.raining) View.VISIBLE else View.GONE; if (it.visibility != v) it.visibility = v }
        tempView.visibility = if (Prefs.bool(ctx, Prefs.OUT_TEMP, true) && !charging) View.VISIBLE else View.GONE
        tempView.text = TempArt.label(driver.outsideTemp())
        tempView.city = if (Prefs.bool(ctx, Prefs.CITY_ON, true)) WeatherSync.get(ctx).city() else null
        tempView.light = !world.backdropLight()
        tempStatus?.put(tempSourceText())
        // a previsão diz chuva: pergunta antes de chover
        if (!onboardingActive && RainGate.pending(ctx)) showRainAsk() else rainAsk?.let { root.removeView(it); rainAsk = null }
    }

    /* ======================= "Está chovendo aí?" ======================= */

    private var rainAsk: View? = null

    private fun showRainAsk() {
        if (rainAsk != null) return
        val overlay = FrameLayout(ctx).apply { setBackgroundColor(Ui.SCRIM); isClickable = true; translationZ = Ui.dp(ctx, 55f) }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.rounded(if (Ui.dark) 0xFF1B2028.toInt() else 0xFFF2F4F8.toInt(), Ui.dp(ctx, 28f))
            setPadding(Ui.dpi(ctx, 30), Ui.dpi(ctx, 24), Ui.dpi(ctx, 30), Ui.dpi(ctx, 24)); isClickable = true
        }
        box.addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_rain); imageTintList = ColorStateList.valueOf(Ui.BLUE) }, Ui.lp(Ui.dpi(ctx, 52), Ui.dpi(ctx, 52)))
        box.addView(Ui.text(ctx, "Está chovendo aí?", 24f, Ui.TEXT, true).apply { gravity = Gravity.CENTER }, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 8) })
        box.addView(Ui.text(ctx, "A previsão do tempo diz que está chovendo agora", 16f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 4); bottomMargin = Ui.dpi(ctx, 20) })
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun answer(rain: Boolean) { RainGate.answer(ctx, rain); root.removeView(overlay); rainAsk = null }
        buttons.addView(pill(ctx, "Adiar chuva") { answer(false) }, Ui.lp(0, -2, 1f).apply { marginEnd = Ui.dpi(ctx, 12) })
        buttons.addView(pill(ctx, "Chover agora", primary = true) { answer(true) }, Ui.lp(0, -2, 1f))
        box.addView(buttons, Ui.lp(-1))
        box.addView(Ui.text(ctx, "Adiar: sem chuva por 1 hora; depois, se a previsão ainda disser chuva, pergunto de novo", 13.5f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 14) })
        overlay.addView(box, FrameLayout.LayoutParams(Ui.dpi(ctx, 540), -2, Gravity.CENTER))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        rainAsk = overlay
    }

    /* ======================= atualizações ======================= */

    /** ao abrir: com a busca automática ligada e internet, pergunta se quer baixar a versão nova */
    private fun autoUpdateCheck() {
        if (!Updater.autoOn(ctx) || !Updater.online(ctx)) return
        Updater.check(ctx, quiet = true) { r ->
            if (r == null || isFinishing || isDestroyed) return@check
            if (Prefs.str(ctx, Prefs.UPD_SKIP, "") == r.version) return@check
            askUpdate(r)
        }
    }

    /** teste: consulta já e mostra a pergunta mesmo que a versão seja a mesma */
    private fun autoUpdateCheckNow() {
        Updater.check(ctx) { r -> (r ?: Updater.latest)?.let { askUpdate(it) } }
    }

    private fun askUpdate(r: Updater.Release) {
        val overlay = FrameLayout(ctx).apply { setBackgroundColor(Ui.SCRIM); isClickable = true; translationZ = Ui.dp(ctx, 58f) }
        fun close() { root.removeView(overlay); pickerClose = null }
        pickerClose = { close() }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(if (Ui.dark) 0xFF1B2028.toInt() else 0xFFF2F4F8.toInt(), Ui.dp(ctx, 28f))
            setPadding(Ui.dpi(ctx, 30), Ui.dpi(ctx, 24), Ui.dpi(ctx, 30), Ui.dpi(ctx, 24)); isClickable = true
        }
        box.addView(Ui.text(ctx, "Nova versão disponível", 24f, Ui.TEXT, true))
        box.addView(Ui.text(ctx, L.f("EX2 Live 3D %s (você tem a %s). Quer baixar e instalar agora?", r.version, BuildConfig.VERSION_NAME), 16f, Ui.MUTED),
            Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 6) })
        if (r.notes.isNotBlank()) {
            val notes = Ui.text(ctx, r.notes.take(1500), 14.5f, Ui.TEXT).apply { setLineSpacing(Ui.dp(ctx, 2f), 1f) }
            box.addView(ScrollView(ctx).apply { addView(notes) }, Ui.lp(-1, Ui.dpi(ctx, 220)).apply { topMargin = Ui.dpi(ctx, 12) })
        }
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(pill(ctx, "Agora não") { Prefs.get(ctx).edit().putString(Prefs.UPD_SKIP, r.version).apply(); close() },
            Ui.lp(0, -2, 1f).apply { marginEnd = Ui.dpi(ctx, 12) })
        buttons.addView(pill(ctx, "Baixar e instalar", primary = true) { close(); Updater.install(ctx, r); showSettings("atualizacoes") }, Ui.lp(0, -2, 1f))
        box.addView(buttons, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 18) })
        overlay.addView(box, FrameLayout.LayoutParams(Ui.dpi(ctx, 640), -2, Gravity.CENTER))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun fillUpdates(c: LinearLayout) {
        val status = Ui.text(ctx, "", 14f, Ui.MUTED)
        val bar = android.widget.ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; visibility = View.GONE }
        lateinit var action: TextView
        val notes = Ui.text(ctx, "", 14.5f, Ui.TEXT).apply { setLineSpacing(Ui.dp(ctx, 2f), 1f) }
        fun refreshTab() {
            val r = Updater.latest ?: Updater.cached(ctx)
            val newer = r != null && Updater.newer(r.version, BuildConfig.VERSION_NAME)
            status.text = Updater.status.ifEmpty { L.f("Versão instalada: %s", BuildConfig.VERSION_NAME) }
            bar.visibility = if (Updater.progress >= 0f) View.VISIBLE else View.GONE
            bar.progress = (Updater.progress.coerceIn(0f, 1f) * 1000).toInt()
            action.text = L.t(if (newer) "Baixar e instalar" else "Verificar agora")
            action.alpha = if (Updater.busy) .5f else 1f
            notes.text = if (r != null) L.f("Versão %s no GitHub", r.version) + (if (r.notes.isNotBlank()) "\n\n" + r.notes.take(2500) else "") else ""
        }
        val row = actionRow(L.f("Versão %s", BuildConfig.VERSION_NAME), null, "Verificar agora", primary = true) {
            if (Updater.busy) return@actionRow
            val r = Updater.latest
            if (r != null && Updater.newer(r.version, BuildConfig.VERSION_NAME)) Updater.install(ctx, r) else Updater.check(ctx)
        }
        action = row.getChildAt(1) as TextView
        (row.getChildAt(0) as LinearLayout).addView(status, Ui.lp().apply { topMargin = Ui.dpi(ctx, 2) })
        (row.getChildAt(0) as LinearLayout).addView(bar, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 8) })
        group(c, null,
            toggleRow("Buscar atualizações automaticamente", "Ao abrir o app com internet, avisa se houver versão nova e pergunta se quer baixar", Prefs.UPD_AUTO, true),
            row)
        group(c, "Novidades", LinearLayout(ctx).apply { setPadding(0, Ui.dpi(ctx, 12), 0, Ui.dpi(ctx, 12)); addView(notes) })
        c.addView(Ui.text(ctx, "As versões vêm de github.com/saullomiguel-lab/Ex2-Live-3D. O app baixa e instala sozinho, sem precisar de outro programa.", 13.5f, Ui.MUTED),
            Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 12); leftMargin = Ui.dpi(ctx, 6) })
        val l: () -> Unit = { refreshTab() }
        Updater.listeners.add(l)
        sheetRefresh = { refreshTab() }
        sheetClose = { Updater.listeners.remove(l) }
        refreshTab()
        if (Updater.latest == null && !Updater.busy) Updater.check(ctx, quiet = true) { refreshTab() }
    }

    private var rainBtn: IconButton? = null
    private var doorsPanel: View? = null
    private var lightsPanel: View? = null
    private var doorsFitCharging: Boolean? = null

    /**
     * Widget de carga no tamanho dele (não mais encolhido) e o painel de Portas se ajusta: desce para
     * logo abaixo do widget e, se não couber até as luzes, diminui por igual (como uma foto). Sem carga,
     * volta ao lugar e tamanho normais.
     */
    private fun fitDoors(charging: Boolean) {
        val d = doorsPanel ?: return
        val l = lightsPanel ?: return
        if (d.height == 0 || l.height == 0 || root.height == 0) { if (doorsFitCharging != charging) d.post { fitDoors(charging) }; return }
        doorsFitCharging = charging
        if (!charging) { d.translationY = 0f; d.scaleX = 1f; d.scaleY = 1f; return }
        val gap = Ui.dp(ctx, 12f)
        val widgetBottom = chargeView.widgetBottom()
        val avail = l.top - gap - (widgetBottom + gap)
        val s = (avail / d.height).coerceIn(.55f, 1f)
        // encolhe a partir do canto de cima do lado da tela (direita; espelhado, esquerda)
        d.pivotX = if (widgetsMirrored()) 0f else d.width.toFloat(); d.pivotY = 0f
        d.scaleX = s; d.scaleY = s
        d.translationY = widgetBottom + gap - d.top
    }

    private lateinit var closeAll: TextView
    private lateinit var chargeView: ChargeView
    private val chargeListener: () -> Unit = { main.post { refresh(); sheetRefresh?.invoke() } }

    /** valor do kWh: colunas de reais e centavos que rolam (como o horário), de R$ 0,00 a R$ 9,99 */
    private fun pickPrice(after: (() -> Unit)? = null) {
        val overlay = FrameLayout(ctx).apply { setBackgroundColor(Ui.SCRIM); isClickable = true; translationZ = Ui.dp(ctx, 60f) }
        fun close() { root.removeView(overlay); pickerClose = null }
        pickerClose = { close() }
        overlay.setOnClickListener { close() }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.rounded(if (Ui.dark) 0xFF1B2028.toInt() else 0xFFF2F4F8.toInt(), Ui.dp(ctx, 28f))
            setPadding(Ui.dpi(ctx, 28), Ui.dpi(ctx, 22), Ui.dpi(ctx, 28), Ui.dpi(ctx, 24)); isClickable = true
        }
        box.addView(Ui.text(ctx, "Valor do kWh", 22f, Ui.TEXT, true).apply { gravity = Gravity.CENTER }, Ui.lp(-1))
        box.addView(Ui.text(ctx, "Base para calcular quanto custa cada carga", 15f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 2); bottomMargin = Ui.dpi(ctx, 14) })
        val cents = Math.round(ChargeMonitor.get(ctx).price() * 100).coerceIn(0, 999)
        val reais = Wheel(ctx, 10, cents / 100) { "$it" }
        val cent = Wheel(ctx, 100, cents % 100) { "%02d".format(it) }
        fun col(w: Wheel, unit: String) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(w); addView(Ui.text(ctx, unit, 15f, Ui.MUTED, true).apply { gravity = Gravity.CENTER }, Ui.lp(-1))
        }
        val wheels = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(Ui.text(ctx, L.currency(), 30f, Ui.TEXT, true), Ui.lp().apply { rightMargin = Ui.dpi(ctx, 10); bottomMargin = Ui.dpi(ctx, 24) })
            addView(col(reais, "reais"))
            addView(Ui.text(ctx, ",", 36f, Ui.TEXT, true), Ui.lp().apply { leftMargin = Ui.dpi(ctx, 6); rightMargin = Ui.dpi(ctx, 6); bottomMargin = Ui.dpi(ctx, 24) })
            addView(col(cent, "centavos"))
            addView(Ui.text(ctx, "/ kWh", 20f, Ui.MUTED, true), Ui.lp().apply { leftMargin = Ui.dpi(ctx, 10); bottomMargin = Ui.dpi(ctx, 24) })
        }
        box.addView(wheels, Ui.lp(-1))
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(pill(ctx, "Cancelar") { close() }, Ui.lp(0, -2, 1f).apply { rightMargin = Ui.dpi(ctx, 12) })
        buttons.addView(pill(ctx, "Salvar", primary = true) {
            Prefs.get(ctx).edit().putFloat(Prefs.CHARGE_PRICE, (reais.value * 100 + cent.value) / 100f).apply(); close(); refresh(); after?.invoke()
        }, Ui.lp(0, -2, 1f))
        box.addView(buttons, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 20) })
        overlay.addView(box, FrameLayout.LayoutParams(Ui.dpi(ctx, 560), -2, Gravity.CENTER))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun priceLabel() = L.money(ChargeMonitor.get(ctx).price()) + " / kWh"

    private fun selectView(id: String?) { currentView = id; viewBtns.forEach { (k, b) -> b.on = k == id } }

    private fun toggleLight(id: String) {
        val s = world.lightState
        world.setLights(when (id) {
            "left" -> s.copy(signal = if (s.signal == 1) 0 else 1)
            "right" -> s.copy(signal = if (s.signal == -1) 0 else -1)
            "hazard" -> s.copy(signal = if (s.signal == 2) 0 else 2)
            "farol" -> s.copy(farol = !s.farol)
            "alta" -> s.copy(alta = !s.alta)
            "drl" -> s.copy(drl = !s.drl)
            else -> s.copy(brake = !s.brake)
        })
        refresh()
    }

    private val dialogTheme get() = if (Ui.dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert

    private var pickerClose: (() -> Unit)? = null

    /** escolher horário: janela no estilo da central, com colunas de hora e minuto que rolam */
    private fun pickTime(key: String, current: Int) {
        val overlay = FrameLayout(ctx).apply { setBackgroundColor(Ui.SCRIM); isClickable = true; translationZ = Ui.dp(ctx, 60f) }
        fun close() { root.removeView(overlay); pickerClose = null }
        pickerClose = { close() }
        overlay.setOnClickListener { close() }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.rounded(if (Ui.dark) 0xFF1B2028.toInt() else 0xFFF2F4F8.toInt(), Ui.dp(ctx, 28f))
            setPadding(Ui.dpi(ctx, 28), Ui.dpi(ctx, 22), Ui.dpi(ctx, 28), Ui.dpi(ctx, 24))
            isClickable = true
        }
        box.addView(Ui.text(ctx, if (key == Prefs.DAWN) "Amanhecer" else "Anoitecer", 22f, Ui.TEXT, true).apply { gravity = Gravity.CENTER }, Ui.lp(-1))
        box.addView(Ui.text(ctx, if (key == Prefs.DAWN) "Horário em que já é dia" else "Horário em que já é noite", 15f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 2); bottomMargin = Ui.dpi(ctx, 14) })
        val hours = Wheel(ctx, 24, current / 60 % 24) { "%02d".format(it) }
        val mins = Wheel(ctx, 60, current % 60) { "%02d".format(it) }
        val wheels = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(hours)
            addView(Ui.text(ctx, ":", 36f, Ui.TEXT, true), Ui.lp().apply { leftMargin = Ui.dpi(ctx, 6); rightMargin = Ui.dpi(ctx, 6) })
            addView(mins)
        }
        box.addView(wheels)
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(pill(ctx, "Cancelar") { close() }, Ui.lp(0, -2, 1f).apply { rightMargin = Ui.dpi(ctx, 12) })
        buttons.addView(pill(ctx, "Salvar", primary = true) {
            Prefs.get(ctx).edit().putBoolean(Prefs.AUTO_SUN, false)
                .putInt(Prefs.DAWN, driver.dawn()).putInt(Prefs.DUSK, driver.dusk())
                .putInt(key, hours.value * 60 + mins.value).apply()
            close()
        }, Ui.lp(0, -2, 1f))
        box.addView(buttons, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 20) })
        overlay.addView(box, FrameLayout.LayoutParams(Ui.dpi(ctx, 420), -2, Gravity.CENTER))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    /**
     * Escolher um tempo arrastando as colunas de minutos e segundos (como o horário).
     * [always] = mostra o botão "Sempre" (grava 0). [minSecs] = menor tempo aceito.
     */
    private fun pickDuration(title: String, sub: String, current: Int, always: Boolean, minSecs: Int = 1, onSave: (Int) -> Unit) {
        val overlay = FrameLayout(ctx).apply { setBackgroundColor(Ui.SCRIM); isClickable = true; translationZ = Ui.dp(ctx, 60f) }
        fun close() { root.removeView(overlay); pickerClose = null }
        pickerClose = { close() }
        overlay.setOnClickListener { close() }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.rounded(if (Ui.dark) 0xFF1B2028.toInt() else 0xFFF2F4F8.toInt(), Ui.dp(ctx, 28f))
            setPadding(Ui.dpi(ctx, 28), Ui.dpi(ctx, 22), Ui.dpi(ctx, 28), Ui.dpi(ctx, 24))
            isClickable = true
        }
        box.addView(Ui.text(ctx, title, 22f, Ui.TEXT, true).apply { gravity = Gravity.CENTER }, Ui.lp(-1))
        box.addView(Ui.text(ctx, sub, 15f, Ui.MUTED).apply { gravity = Gravity.CENTER },
            Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 2); bottomMargin = Ui.dpi(ctx, 14) })
        val cur = if (current > 0) current else 30
        val mins = Wheel(ctx, 60, (cur / 60).coerceAtMost(59)) { "%02d".format(it) }
        val secs = Wheel(ctx, 60, cur % 60) { "%02d".format(it) }
        fun col(w: Wheel, unit: String) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(w); addView(Ui.text(ctx, unit, 15f, Ui.MUTED, true).apply { gravity = Gravity.CENTER }, Ui.lp(-1))
        }
        val wheels = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(col(mins, "minutos"))
            addView(Ui.text(ctx, ":", 36f, Ui.TEXT, true), Ui.lp().apply { leftMargin = Ui.dpi(ctx, 6); rightMargin = Ui.dpi(ctx, 6); bottomMargin = Ui.dpi(ctx, 24) })
            addView(col(secs, "segundos"))
        }
        box.addView(wheels, Ui.lp(-1))
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(pill(ctx, "Cancelar") { close() }, Ui.lp(0, -2, 1f).apply { rightMargin = Ui.dpi(ctx, 12) })
        if (always) buttons.addView(pill(ctx, "Sempre") { onSave(0); close() }, Ui.lp(0, -2, 1f).apply { rightMargin = Ui.dpi(ctx, 12) })
        buttons.addView(pill(ctx, "Salvar", primary = true) {
            onSave((mins.value * 60 + secs.value).coerceAtLeast(minSecs)); close()
        }, Ui.lp(0, -2, 1f))
        box.addView(buttons, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 20) })
        overlay.addView(box, FrameLayout.LayoutParams(Ui.dpi(ctx, if (always) 520 else 440), -2, Gravity.CENTER))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    /** linha de ajuste de tempo: mostra o valor atual e abre as colunas de minutos e segundos */
    private fun durationRow(title: String, hint: String, key: String, def: Int, always: Boolean, minSecs: Int = 1, read: () -> Int = { Prefs.int(ctx, key, def) }): LinearLayout {
        lateinit var row: LinearLayout
        fun label() = Greetings.durationLabel(read()) + " · " + hint
        row = actionRow(title, label(), "Alterar") {
            pickDuration(title, hint, read(), always, minSecs) { v ->
                Prefs.get(ctx).edit().putInt(key, v).apply()
                ((row.getChildAt(0) as LinearLayout).getChildAt(1) as TextView).text = label()
            }
        }
        return row
    }

    private fun toast(s: String) = Toast.makeText(ctx, L.t(s), Toast.LENGTH_LONG).show()

    /* ======================= papel de parede ======================= */

    private fun enableWallpaper() {
        val msg = WallpaperSwitch.enable(ctx)
        if (msg == null) {
            try { startActivity(WallpaperSwitch.pickerIntent(ctx)) } catch (e: Exception) { toast("Seletor de papel de parede indisponível") }
        } else toast(msg)
        refreshWallChip()
    }

    /** botão do cartão do carro: "Ativar papel de parede" ↔ "Desativar papel de parede" */
    private var wallChip: LinearLayout? = null
    private var wallChipActive: Boolean? = null

    private fun toggleWallpaper() {
        if (WallpaperSwitch.isActive(ctx)) toast(WallpaperSwitch.restore(ctx).replace("original restaurado", "da central de volta"))
        else enableWallpaper()
        // o sistema confirma a troca um instante depois
        refreshWallChip(); main.postDelayed({ refreshWallChip() }, 800)
    }

    private fun refreshWallChip() {
        val chip = wallChip ?: return
        val active = WallpaperSwitch.isActive(ctx)
        if (active == wallChipActive) return
        wallChipActive = active
        (chip.getChildAt(1) as? TextView)?.text = L.t(if (active) "Desativar papel de parede" else "Ativar papel de parede")
    }

    private fun useViewForWallpaper() {
        Prefs.get(ctx).edit().putString(Prefs.WALL_VIEW, vp.orbit.pose().encode()).apply()
        toast("Esta vista agora é a do papel de parede.")
    }

    /* ======================= ajustes (no estilo da tela de ajustes da central) ======================= */

    private var sheet: View? = null
    private var sheetSection: String? = null
    private var tempStatus: TextView? = null

    private fun closeSheet() {
        sheet?.let { root.removeView(it) }
        sheetClose?.invoke()
        sheet = null; sheetSection = null; tempStatus = null; sheetRefresh = null; sheetClose = null
    }

    /** a seção aberta parou de aparecer (troca de seção ou fechou os ajustes) */
    private var sheetClose: (() -> Unit)? = null

    /** a seção aberta dos ajustes se atualiza junto com a tela (horários, clima) */
    private var sheetRefresh: (() -> Unit)? = null

    private fun tempSourceText(): String {
        val t = driver.outsideTemp()
        return when {
            t == null -> L.t("Sem leitura agora: aparece \"- -\" até o carro (ou a internet) informar")
            driver.outsideFromCar() -> L.f("Sensor do carro: %s°", TempArt.label(t))
            else -> L.f("O carro ainda não informou; usando a internet: %s°", TempArt.label(t))
        }
    }

    private val sections = listOf("carro" to "Carro", "papel" to "Papel de parede", "saudacao" to "Saudações", "carga" to "Carregamento", "cena" to "Cenário",
        "horario" to "Horário e clima", "qualidade" to "Qualidade", "idioma" to "Idioma e região", "atualizacoes" to "Atualizações", "sobre" to "Sobre")

    private fun showSettings(section: String) {
        closeSheet()
        val overlay = FrameLayout(ctx).apply { setBackgroundColor(Ui.SCRIM); isClickable = true; setOnClickListener { closeSheet() }; translationZ = Ui.dp(ctx, 40f) }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(if (Ui.dark) 0xFF1B2028.toInt() else 0xFFF2F4F8.toInt(), Ui.dp(ctx, 28f))
            setPadding(Ui.dpi(ctx, 22), Ui.dpi(ctx, 18), Ui.dpi(ctx, 22), Ui.dpi(ctx, 22))
            isClickable = true   // toque dentro não fecha
            elevation = Ui.dp(ctx, 12f)
        }
        // cabeçalho: fechar (círculo) à esquerda, título no meio
        val head = FrameLayout(ctx)
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_close); imageTintList = ColorStateList.valueOf(Ui.ICON)
            background = Ui.rounded(Ui.CHIP, Ui.dp(ctx, 24f))
            val p = Ui.dpi(ctx, 12); setPadding(p, p, p, p)
            setOnClickListener { closeSheet() }
        }, FrameLayout.LayoutParams(Ui.dpi(ctx, 48), Ui.dpi(ctx, 48), Gravity.START or Gravity.CENTER_VERTICAL))
        head.addView(Ui.text(ctx, "Ajustes", 22f, Ui.TEXT, true), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        box.addView(head, Ui.lp(-1, Ui.dpi(ctx, 52)))
        // corpo: menu à esquerda, conteúdo à direita
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val nav = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(ctx).apply { addView(content); isVerticalScrollBarEnabled = false }
        val navItems = ArrayList<TextView>()
        fun open(id: String) {
            sheetSection = id
            navItems.forEachIndexed { i, t ->
                val on = sections[i].first == id
                t.background = if (on) Ui.rounded(Ui.CARD, Ui.dp(ctx, 14f)) else null
                t.setTextColor(if (on) Ui.TEXT else Ui.MUTED)
            }
            content.removeAllViews(); tempStatus = null
            sheetClose?.invoke(); sheetClose = null; sheetRefresh = null
            fillSection(id, content)
            scroll.scrollTo(0, 0)
        }
        sections.forEach { (id, label) ->
            val t = Ui.text(ctx, label, 17f, Ui.MUTED, true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dpi(ctx, 18), 0, Ui.dpi(ctx, 12), 0)
                setOnClickListener { open(id) }
            }
            navItems.add(t)
            nav.addView(t, Ui.lp(-1, Ui.dpi(ctx, 56)).apply { bottomMargin = Ui.dpi(ctx, 4) })
        }
        body.addView(nav, Ui.lp(Ui.dpi(ctx, 230), -1))
        body.addView(scroll, Ui.lp(0, -1, 1f).apply { leftMargin = Ui.dpi(ctx, 20) })
        box.addView(body, Ui.lp(-1, 0, 1f).apply { topMargin = Ui.dpi(ctx, 12) })
        overlay.addView(box, FrameLayout.LayoutParams(Ui.dpi(ctx, 1180), Ui.dpi(ctx, 780), Gravity.CENTER))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        sheet = overlay
        open(section)
    }

    /* peças das telas de ajuste */

    /** carro com defeito na imagem (branco, preto, com quadrados): refaz o 3D do zero sem perder ajustes */
    private fun repairGroup(c: LinearLayout) {
        group(c, "Problema na imagem do carro",
            actionRow("Reiniciar o 3D do carro", "Use se o carro aparecer branco, preto ou com quadrados. O app fecha e reabre sozinho em alguns segundos, sem perder seus ajustes",
                "Reiniciar") {
                toast("Reiniciando o 3D…")
                Recovery3D.restart(this, "botão", reopenApp = true)
            })
    }

    private fun group(parent: LinearLayout, title: String?, vararg rows: View) {
        if (title != null) parent.addView(Ui.text(ctx, title, 15f, Ui.MUTED).apply { setPadding(Ui.dpi(ctx, 6), Ui.dpi(ctx, 14), 0, Ui.dpi(ctx, 8)) })
        val card = Ui.card(ctx)
        rows.forEachIndexed { i, r ->
            if (i > 0) card.addView(View(ctx).apply { setBackgroundColor(Ui.LINE) }, Ui.lp(-1, Ui.dpi(ctx, 1)))
            card.addView(r, Ui.lp(-1))
        }
        parent.addView(card, Ui.lp(-1))
    }

    private fun titleCol(title: String, sub: String?) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(Ui.text(ctx, title, 17.5f, Ui.TEXT, true))
        if (sub != null) addView(Ui.text(ctx, sub, 14f, Ui.MUTED), Ui.lp().apply { topMargin = Ui.dpi(ctx, 2) })
    }

    /** linha com chave (à esquerda, como na central) e texto */
    private fun toggleRow(title: String, sub: String?, key: String, def: Boolean, after: ((Boolean) -> Unit)? = null) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = Ui.dpi(ctx, 74)
        val tg = Toggle(ctx, Prefs.bool(ctx, key, def)) { v -> Prefs.get(ctx).edit().putBoolean(key, v).apply(); after?.invoke(v) }
        addView(tg)
        addView(titleCol(title, sub), Ui.lp(0, -2, 1f).apply { leftMargin = Ui.dpi(ctx, 16) })
        setOnClickListener { tg.set(!tg.checked, true) }
    }

    /** linha com texto e um botão à direita */
    private fun actionRow(title: String, sub: String?, button: String, primary: Boolean = false, onClick: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = Ui.dpi(ctx, 78)
        addView(titleCol(title, sub), Ui.lp(0, -2, 1f))
        addView(pill(ctx, button, primary) { onClick() }.apply { minHeight = Ui.dpi(ctx, 46); setPadding(Ui.dpi(ctx, 20), 0, Ui.dpi(ctx, 20), 0) },
            Ui.lp(-2, Ui.dpi(ctx, 46)).apply { leftMargin = Ui.dpi(ctx, 16) })
    }

    /** linha com escolha entre opções */
    private fun chooserRow(title: String, sub: String?, seg: Segmented) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, Ui.dpi(ctx, 14), 0, Ui.dpi(ctx, 16))
        addView(titleCol(title, sub))
        addView(seg, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 12) })
    }

    private fun fillSection(id: String, c: LinearLayout) {
        when (id) {
            "carro" -> {
                group(c, "Sincronização",
                    toggleRow("Sincronizar com o carro", "Portas, setas e luzes do 3D seguem o carro de verdade", Prefs.CAR_SYNC, true))
                val temp = toggleRow("Temperatura externa", tempSourceText(), Prefs.OUT_TEMP, true) { refresh() }
                tempStatus = ((temp.getChildAt(1) as LinearLayout).getChildAt(1) as TextView)
                group(c, "Widget (canto de cima à direita, no app e no papel de parede)", temp, cityRow())
            }
            "papel" -> {
                group(c, null,
                    actionRow("Usar como papel de parede", "Coloca o EX2 3D na tela inicial da central", "Ativar", true) { enableWallpaper() },
                    actionRow("Papel de parede anterior", "Volta ao papel de parede de antes do EX2 3D", "Restaurar") { toast(WallpaperSwitch.restore(ctx)) })
                group(c, "Vista",
                    actionRow("Usar esta vista", "O papel de parede passa a mostrar o carro do ângulo que está na tela agora", "Usar esta vista") { useViewForWallpaper() },
                    actionRow("Vista padrão", "Volta ao ângulo original do papel de parede", "Voltar ao padrão") {
                        Prefs.get(ctx).edit().remove(Prefs.WALL_VIEW).apply(); toast("O papel de parede voltou à vista padrão.")
                    },
                    toggleRow("Girar o carro com toque", "Arraste no papel de parede para girar o carro", Prefs.TOUCH, true),
                    durationRow("Voltar sozinho depois de girar", "a vista volta ao normal (e a câmera automática continua)",
                        Prefs.WALL_BACK_SECS, Live3DService.HOME_AFTER_SECS, always = false, minSecs = 5))
                group(c, "Câmera enquanto dirige",
                    chooserRow("Câmera", "Fixa: por trás. Dinâmica: segue o carro como nos jogos. Cinema: troca de tomada sozinha",
                        Segmented(ctx, listOf("fixa" to "Fixa", "dinamica" to "Dinâmica", "cinema" to "Cinema"), Prefs.str(ctx, Prefs.DRIVE_CAM, "fixa")) {
                            Prefs.get(ctx).edit().putString(Prefs.DRIVE_CAM, it).apply()
                        }),
                    chooserRow("Movimento", "Suave: desliza devagar. Divertido: cortes secos e movimentos fortes",
                        Segmented(ctx, listOf("suave" to "Suave", "divertida" to "Divertido"), Prefs.str(ctx, Prefs.CAM_STYLE, "suave")) {
                            Prefs.get(ctx).edit().putString(Prefs.CAM_STYLE, it).apply()
                        }))
                repairGroup(c)
                group(c, "Segundo plano",
                    chooserRow("Liberar memória", "Com o CarPlay ou outro app na frente por esse tempo, o 3D sai da memória e volta sozinho na tela inicial",
                        Segmented(ctx, listOf("0" to "Nunca", "60" to "1 min", "180" to "3 min", "600" to "10 min"),
                            Prefs.int(ctx, Prefs.BG_FREE, Live3DService.BG_FREE_SECS).toString()) {
                            Prefs.get(ctx).edit().putInt(Prefs.BG_FREE, it.toInt()).apply()
                        }))
                val temp = toggleRow("Temperatura externa", tempSourceText(), Prefs.OUT_TEMP, true) { refresh() }
                tempStatus = ((temp.getChildAt(1) as LinearLayout).getChildAt(1) as TextView)
                group(c, "Widget", temp, cityRow())
            }
            "saudacao" -> fillGreetings(c)
            "carga" -> fillCharge(c)
            "horario" -> {
                val dawnRow = actionRow("Amanhecer", null, "Alterar") { pickTime(Prefs.DAWN, driver.dawn()) }
                val duskRow = actionRow("Anoitecer", null, "Alterar") { pickTime(Prefs.DUSK, driver.dusk()) }
                fun sub(row: LinearLayout): TextView = (row.getChildAt(0) as LinearLayout).getChildAt(0) as TextView
                val autoSun = toggleRow("Nascer e pôr do sol automáticos", "Calculados pela localização do carro, todo dia", Prefs.AUTO_SUN, true) { auto ->
                    // ao desligar, parte dos horários que estavam valendo
                    if (!auto) Prefs.get(ctx).edit().putInt(Prefs.DAWN, driver.dawn()).putInt(Prefs.DUSK, driver.dusk()).apply()
                }
                group(c, "Sol", autoSun, dawnRow, duskRow)
                val weatherSeg = Segmented(ctx, listOf("sol" to "Sol", "nublado" to "Nublado", "chuva" to "Chuva", "tempestade" to "Tempestade"),
                    Prefs.str(ctx, Prefs.MANUAL_WEATHER, "sol")) {
                    Prefs.get(ctx).edit().putBoolean(Prefs.AUTO_WEATHER, false).putString(Prefs.MANUAL_WEATHER, it).apply()
                }
                val autoWx = toggleRow("Clima automático", "O céu segue a previsão do tempo de onde o carro está (internet)", Prefs.AUTO_WEATHER, true)
                group(c, "Clima", autoWx, chooserRow("Clima escolhido", "Tocar num clima desliga o automático", weatherSeg))
                group(c, "Previsão da semana (clima automático)", *forecastRows())
                sheetRefresh = {
                    sub(dawnRow).text = L.t("Amanhecer") + " · " + SkyClock.hhmm(driver.dawn())
                    sub(duskRow).text = L.t("Anoitecer") + " · " + SkyClock.hhmm(driver.dusk())
                    (autoSun.getChildAt(0) as Toggle).set(driver.autoSun)
                    (autoWx.getChildAt(0) as Toggle).set(Prefs.autoWeather(ctx))
                    weatherSeg.selected = if (Prefs.autoWeather(ctx)) "" else driver.weatherId()
                }
                sheetRefresh?.invoke()
            }
            "cena" -> {
                group(c, null,
                    chooserRow("Cenário", "Automático: paisagem com o carro parado, estrada quando ele anda",
                        Segmented(ctx, listOf("auto" to "Automático", "lago" to "Lago e montanhas", "estrada" to "Estrada"), Prefs.str(ctx, Prefs.SCENE, "auto")) {
                            Prefs.get(ctx).edit().putString(Prefs.SCENE, it).apply()
                        }),
                    durationRow("Voltar à paisagem parado há", "no automático; volta também na hora em que o carro vai para P",
                        Prefs.IDLE_SECS, 180, always = false, minSecs = 5) { Prefs.idleSecs(ctx) },
                    toggleRow("Câmera automática", "Andando, mostra o carro por trás; depois de 30 s parado, volta para a frente", Prefs.AUTO_CAM, true),
                    toggleRow("Reflexo das montanhas no lago", "O carro tem uma sombra suave no lago (sem desenhar o carro duas vezes)", Prefs.REFLECT, true),
                    toggleRow("Modo demonstração", "O carro anda sozinho: rodas girando, curvas e faixas passando", Prefs.DEMO, false))
            }
            "qualidade" -> {
                repairGroup(c)
                group(c, null,
                    chooserRow("Qualidade da imagem", "Econômica alivia a central (sem reflexo e sem sombras)",
                        Segmented(ctx, listOf("alta" to "Alta", "media" to "Média", "economica" to "Econômica"), Prefs.str(ctx, Prefs.QUALITY, "media")) {
                            Prefs.get(ctx).edit().putString(Prefs.QUALITY, it).apply()
                            val dm = resources.displayMetrics
                            vp.setScale(Prefs.scale(ctx), dm.widthPixels, dm.heightPixels)
                            vp.setShadows(Prefs.shadows(ctx))
                            vp.refreshQuality()
                        }))
                group(c, "Teste de desempenho (liga e desliga cada parte para medir no carro)",
                    toggleRow("Medidor de quadros por segundo", null, Prefs.PERF_HUD, false) { updateHud() },
                    toggleRow("Montanhas", null, Prefs.T_MOUNTAINS, true),
                    toggleRow("Reflexo das montanhas no lago", null, Prefs.T_MOUNT_MIRROR, true),
                    toggleRow("Nuvens", null, Prefs.T_CLOUDS, true),
                    toggleRow("Resolução menor enquanto gira", null, Prefs.T_DYNRES, true),
                    toggleRow("Suavização de bordas", null, Prefs.T_MSAA, true))
            }
            "sobre" -> fillAbout(c)
            "atualizacoes" -> fillUpdates(c)
            "idioma" -> {
                val langs = listOf("auto" to L.t("Do carro")) + L.SUPPORTED.map { it to (L.NAMES[it] ?: it) }
                // 11 opções não cabem numa faixa: duas linhas
                val cur = Prefs.str(ctx, Prefs.LANG, "auto")
                lateinit var segA: Segmented; lateinit var segB: Segmented
                fun pick(id: String) {
                    segA.selected = id; segB.selected = id
                    Prefs.get(ctx).edit().putString(Prefs.LANG, id).apply()
                    L.init(ctx)
                }
                segA = Segmented(ctx, langs.take(6), cur) { pick(it) }
                segB = Segmented(ctx, langs.drop(6), cur) { pick(it) }
                val langRow = chooserRow("Idioma", L.f("Do carro: segue o idioma da central (agora %s)", L.NAMES[L.code] ?: L.code), segA)
                langRow.addView(segB, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 8) })
                val sideNow = if (DriveSide.rhd(ctx)) L.t("direita") else L.t("esquerda")
                group(c, null, langRow,
                    chooserRow("Lado do motorista", L.f("Com o volante à direita, os painéis do app trocam de lado (agora: %s)", sideNow),
                        Segmented(ctx, listOf("auto" to "Automático", "left" to "Volante à esquerda", "right" to "Volante à direita"), Prefs.str(ctx, Prefs.DRIVE_SIDE, "auto")) {
                            Prefs.get(ctx).edit().putString(Prefs.DRIVE_SIDE, it).apply()
                            main.post { rebuildUi() }
                        }))
            }
            "diag" -> {   // escondido: 3 toques na versão, na aba Sobre
                group(c, "Diagnóstico",
                    actionRow("Encontrar sinais das luzes", "Modo guiado (só se algum sinal do carro mudar)", "Começar") { closeSheet(); SignalWizard(ctx, root).show() },
                    toggleRow("Gravar todos os sinais do carro", "Arquivo vhal-log.txt para descobrir sinais novos", Prefs.DIAG_RECORD, false) { CarBridge.get(ctx).reloadManualMap() },
                    actionRow("Mapeamento manual de sinais", "Para quem já sabe o número do sinal", "Editar") { showMap() })
                val text = Ui.text(ctx, "", 12.5f, Ui.TEXT).apply { setTextIsSelectable(true); typeface = android.graphics.Typeface.MONOSPACE }
                fun fill() { text.text = diagText() }
                fill()
                val card = Ui.card(ctx).apply { setPadding(Ui.dpi(ctx, 18), Ui.dpi(ctx, 14), Ui.dpi(ctx, 18), Ui.dpi(ctx, 14)); addView(text) }
                c.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(Ui.text(ctx, "Relatório", 15f, Ui.MUTED), Ui.lp(0, -2, 1f).apply { leftMargin = Ui.dpi(ctx, 6) })
                    addView(pill(ctx, "Atualizar") { fill() }.apply { minHeight = Ui.dpi(ctx, 40); setPadding(Ui.dpi(ctx, 18), 0, Ui.dpi(ctx, 18), 0) }, Ui.lp(-2, Ui.dpi(ctx, 40)))
                }, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 14); bottomMargin = Ui.dpi(ctx, 8) })
                c.addView(card, Ui.lp(-1))
            }
        }
    }

    /* aba Carregamento: liga/desliga, valor do kWh (slider), comportamento ao terminar, última carga, teste */
    private fun fillCharge(c: LinearLayout) {
        val cm = ChargeMonitor.get(ctx)
        group(c, null,
            toggleRow("Widget de carregamento", "Ao começar a carregar, aparece no lugar da temperatura (no app e no papel de parede)", Prefs.CHARGE_ON, true) { refresh() },
            toggleRow("Mostrar a última carga ao terminar", "Resumo com energia, custo e duração até você tocar em Fechar", Prefs.CHARGE_SHOW_END, true),
            toggleRow("Fechar o resumo ao sair dirigindo", "Desligado: o resumo só sai quando você toca em Fechar", Prefs.CHARGE_AUTO_CLOSE, false))
        lateinit var priceRow: LinearLayout
        priceRow = actionRow("Valor do kWh · " + priceLabel(), "Base do custo de cada carga (tarifa da sua casa ou do carregador)", "Alterar") {
            pickPrice { ((priceRow.getChildAt(0) as LinearLayout).getChildAt(0) as TextView).text = L.t("Valor do kWh") + " · " + priceLabel() }
        }
        group(c, "Custo", priceRow)
        // última carga
        val last = cm.lastJson()
        val lastText = if (last == null) "Nenhuma carga registrada ainda" else {
            val fmtd = java.text.SimpleDateFormat(L.t("dd/MM 'às' HH:mm"), L.locale).format(java.util.Date(last.optLong("end")))
            val kwh = last.optDouble("kwh"); val price = last.optDouble("price", cm.price().toDouble())
            fmtd + " · " + L.num(kwh.toFloat()) + " kWh · " + L.money((kwh * price).toFloat()) + " · " + L.f("%d min", last.optDouble("min").toInt()) + " · " + L.t("pico") + " " + L.num(last.optDouble("peak").toFloat()) + " kW"
        }
        val km = cm.kmSinceLast()?.let { L.f("%s km rodados desde então", L.num(it, 0)) }
        group(c, "Última carga",
            actionRow("Resumo", lastText + (km?.let { "\n$it" } ?: ""), "Mostrar") { cm.showLast(); closeSheet() },
            actionRow("Apagar histórico", "Esquece a última carga e a contagem de km", "Apagar") { cm.clearHistory(); showSettings("carga") })
        val raw = Ui.text(ctx, cm.rawText(), 13f, Ui.MUTED)
        group(c, "Teste e diagnóstico",
            actionRow("Testar o widget", "Simula uma carga completa em uns 45 segundos (não mexe no carro)", "Testar") { cm.simulate(); closeSheet() },
            LinearLayout(ctx).apply { setPadding(0, Ui.dpi(ctx, 12), 0, Ui.dpi(ctx, 12)); addView(titleCol("Sinais de carga agora", null)); addView(raw) }.also { it.orientation = LinearLayout.VERTICAL })
        sheetRefresh = { raw.text = cm.rawText() }
    }

    private fun cityRow() = toggleRow("Nome da cidade embaixo da temperatura",
        WeatherSync.get(ctx).city()?.let { L.f("Agora: %s (sem internet, fica a última cidade conhecida)", it) } ?: "Aparece quando houver internet; depois fica a última conhecida",
        Prefs.CITY_ON, true) { refresh() }

    /** prévia da previsão da semana guardada (Ajustes → Horário e clima) */
    private fun forecastRows(): Array<View> {
        val wx = WeatherSync.get(ctx)
        val days = wx.week()
        if (days.isEmpty()) return arrayOf(titleCol("Ainda sem previsão guardada",
            "Com o clima automático e internet, a previsão de 7 dias é baixada e o céu segue ela mesmo sem conexão. Sem dados, o céu volta ao padrão (sol)."
        ).apply { setPadding(0, Ui.dpi(ctx, 14), 0, Ui.dpi(ctx, 14)) })
        val names = L.weekdays()
        fun label(code: Int) = when (WeatherSync.map(code)) { "tempestade" -> "Tempestade"; "chuva" -> "Chuva"; "nublado" -> "Nublado"; else -> "Sol" }
        fun icon(code: Int) = when (WeatherSync.map(code)) { "tempestade" -> R.drawable.ic_storm; "chuva" -> R.drawable.ic_rain; "nublado" -> R.drawable.ic_cloud; else -> R.drawable.ic_sun }
        val today = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR)
        val rows = days.map { d ->
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = d.start }
            val name = if (cal.get(java.util.Calendar.DAY_OF_YEAR) == today) "Hoje" else names[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1] + " " + cal.get(java.util.Calendar.DAY_OF_MONTH)
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = Ui.dpi(ctx, 52)
                addView(Ui.text(ctx, name, 17f, Ui.TEXT, true), Ui.lp(Ui.dpi(ctx, 110)))
                addView(ImageView(ctx).apply { setImageResource(icon(d.code)); imageTintList = ColorStateList.valueOf(Ui.ICON) }, Ui.lp(Ui.dpi(ctx, 26), Ui.dpi(ctx, 26)))
                addView(Ui.text(ctx, label(d.code), 16f, Ui.TEXT), Ui.lp(0, -2, 1f).apply { leftMargin = Ui.dpi(ctx, 12) })
                addView(Ui.text(ctx, "%d° / %d°".format(Math.round(d.min), Math.round(d.max)), 16f, Ui.MUTED, true))
            }
        }
        val at = wx.weekAt()
        val head = titleCol("Previsão baixada", if (at > 0) L.t("Atualizada em") + " " + java.text.SimpleDateFormat(L.t("dd/MM 'às' HH:mm"), L.locale).format(java.util.Date(at)) +
            " · sem internet, o céu segue esta previsão" else null).apply { setPadding(0, Ui.dpi(ctx, 12), 0, Ui.dpi(ctx, 8)) }
        return (listOf<View>(head) + rows).toTypedArray()
    }

    /* saudações: liga/desliga, tempo na tela e motoristas (nome + dias da semana) */
    private fun fillGreetings(c: LinearLayout) {
        val example = Ui.text(ctx, "", 15f, Ui.MUTED)
        fun refreshExample() {
            val n = Greetings.todaysName(ctx)
            example.text = if (n == null) L.t("Sem nome cadastrado: as frases aparecem sem nome") else L.f("Hoje o motorista é %s", n)
        }
        group(c, null,
            toggleRow("Saudação na tela inicial", "Frase curta com o nome do motorista no canto de cima à esquerda; uma nova cada vez que a central liga", Prefs.GREET_ON, true),
            durationRow("Tempo na tela", "depois disso ela some devagar", Prefs.GREET_SECS, 30, always = true),
            actionRow("Ver uma saudação agora", "Mostra uma frase nova no papel de parede", "Mostrar") {
                Prefs.get(ctx).edit().putLong(Prefs.GREET_NOW, System.currentTimeMillis()).apply()
                toast("Saudação nova no papel de parede.")
            })
        group(c, "Segunda saudação (a data de hoje, logo depois da primeira)",
            toggleRow("Mostrar a data", L.f("Ex.: \"%s\". Com a primeira fixa na tela, a data aparece embaixo dela", Greetings.dateLine()), Prefs.GREET2_ON, true),
            durationRow("Tempo na tela da data", "conta a partir de quando ela aparece", Prefs.GREET2_SECS, 15, always = true))
        // motoristas
        val list = Greetings.drivers(ctx).toMutableList()
        if (list.isEmpty()) list.add(Greetings.Driver("", (1..7).toSet()))
        val rows = ArrayList<View>()
        val dayIds = listOf(2, 3, 4, 5, 6, 7, 1)
        val dayNames = L.weekdays().let { it.drop(1) + it.first() }
        fun save() { Greetings.save(ctx, list); refreshExample() }
        list.forEachIndexed { i, d ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, Ui.dpi(ctx, 12), 0, Ui.dpi(ctx, 14)) }
            val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val name = EditText(ctx).apply {
                setText(d.name); Ui.setTextSp(this, 18f); setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); hint = L.t("Nome do motorista")
                typeface = Ui.MEDIUM; maxLines = 1; isSingleLine = true
                filters = arrayOf(InputFilter.LengthFilter(16))
                background = Ui.rounded(Ui.CHIP, Ui.dp(ctx, 14f))
                setPadding(Ui.dpi(ctx, 16), Ui.dpi(ctx, 8), Ui.dpi(ctx, 16), Ui.dpi(ctx, 8))
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable?) { list[i] = Greetings.Driver(s.toString(), list[i].days); save() }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
                })
            }
            top.addView(name, Ui.lp(0, Ui.dpi(ctx, 50), 1f))
            if (list.size > 1) top.addView(pill(ctx, "Remover") { list.removeAt(i); save(); showSettings("saudacao") }.apply {
                minHeight = Ui.dpi(ctx, 46); setPadding(Ui.dpi(ctx, 18), 0, Ui.dpi(ctx, 18), 0)
            }, Ui.lp(-2, Ui.dpi(ctx, 46)).apply { leftMargin = Ui.dpi(ctx, 12) })
            row.addView(top, Ui.lp(-1))
            // dias da semana em que este motorista dirige
            val days = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            dayIds.forEachIndexed { j, id ->
                val chip = Ui.text(ctx, dayNames[j], 15f, Ui.TEXT, true).apply { gravity = Gravity.CENTER }
                fun mark() {
                    val on = id in list[i].days
                    chip.background = Ui.rounded(if (on) Ui.CHIP_ON else Ui.CHIP, Ui.dp(ctx, 12f))
                    chip.setTextColor(if (on) android.graphics.Color.WHITE else Ui.TEXT)
                }
                chip.setOnClickListener {
                    val cur = list[i].days.toMutableSet()
                    if (id in cur) cur.remove(id) else cur.add(id)
                    list[i] = Greetings.Driver(list[i].name, cur); save(); mark()
                }
                mark()
                days.addView(chip, Ui.lp(0, Ui.dpi(ctx, 42), 1f).apply { if (j > 0) leftMargin = Ui.dpi(ctx, 6) })
            }
            row.addView(days, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 10) })
            rows.add(row)
        }
        rows.add(actionRow("Outro motorista", "Para os dias em que outra pessoa dirige o carro", "Adicionar") {
            list.add(Greetings.Driver("", emptySet())); save(); showSettings("saudacao")
        })
        group(c, "Motoristas (o nome entra nas frases; cada um nos seus dias da semana)", *rows.toTypedArray())
        refreshExample()
        c.addView(example, Ui.lp().apply { topMargin = Ui.dpi(ctx, 10); leftMargin = Ui.dpi(ctx, 6) })
    }

    /* aba Sobre (3 toques na versão abrem o diagnóstico, que saiu do menu) */
    private fun fillAbout(c: LinearLayout) {
        fun para(s: String, sp: Float = 16f, color: Int = Ui.TEXT, bold: Boolean = false, top: Int = 0) =
            Ui.text(ctx, s, sp, color, bold).apply { setPadding(0, Ui.dpi(ctx, top), 0, 0); setLineSpacing(Ui.dp(ctx, 3f), 1f) }
        fun head(s: String) = para(s, 14f, Ui.MUTED, true, 18)
        val card = Ui.card(ctx).apply { setPadding(Ui.dpi(ctx, 22), Ui.dpi(ctx, 18), Ui.dpi(ctx, 22), Ui.dpi(ctx, 20)) }
        card.addView(para("EX2 Live 3D", 24f, Ui.TEXT, true))
        var taps = 0
        card.addView(para(L.f("versão %s", BuildConfig.VERSION_NAME), 14f, Ui.MUTED, false, 2).apply {
            setOnClickListener { if (++taps >= 3) { taps = 0; showSettings("diag") } }
        })
        card.addView(para("Desenvolvido por Saullo Miguel.", 17f, Ui.TEXT, true, 14))
        card.addView(para("Aplicativo de distribuição gratuita, feito para os donos do Geely EX2. Se você pagou por ele, foi enganado.", top = 6))
        card.addView(head("CONTATO"))
        card.addView(para("Encontrou um bug ou tem alguma pergunta? Escreva para saullomigueldev@gmail.com.", top = 4).apply { setTextIsSelectable(true) })
        card.addView(head("AGRADECIMENTOS"))
        card.addView(para("Aos desenvolvedores Bruno, Ravi e Pedro, pela ajuda no caminho.", top = 4))
        card.addView(head("COMO FOI FEITO"))
        card.addView(para("Aplicativo desenvolvido com o Claude, com apoio de prompts do Google AI Studio e do ChatGPT.", top = 4))
        card.addView(para("Lembre-se: IA é uma ferramenta, como uma furadeira. Sem você, ela não fura parede nenhuma.", top = 6))
        card.addView(para("Este é um projeto independente, sem vínculo com a Geely.", 13.5f, Ui.MUTED, false, 18))
        c.addView(card, Ui.lp(-1))
    }

    private fun diagText() = buildString {
        append("Versão ${BuildConfig.VERSION_NAME} · ${"%.1f".format(fps)} fps na última animação\n")
        append("Papel de parede ativo: ${WallpaperSwitch.isActive(ctx)} · permissão de plataforma: ${WallpaperSwitch.hasPermission(ctx)}\n")
        append("Clima/sol: ${WeatherSync.get(ctx).status()}\n")
        append("Temperatura externa: ${tempSourceText()}\n")
        append("Cidade: ${WeatherSync.get(ctx).city() ?: "—"} · previsão guardada: ${WeatherSync.get(ctx).week().size} dias\n")
        append("Monitor de erros: ${Guard.total} erro(s) corrigido(s) nesta sessão · qualidade automática ${"%.0f".format(vp.autoScale * 100)}%\n")
        // serviço local de outros apps EX2 (velocidade, volante, farol baixo, freio)
        append("Serviço 8888: ${LocalTelemetry.status}")
        LocalTelemetry.last?.let { d -> append(" · ${d.speedKmh ?: "-"} km/h · rodas ${d.wheelDeg ?: "-"}° · marcha ${d.gear ?: "-"} · freio ${d.brake ?: "-"} · farol baixo ${d.dipped ?: "-"}") }
        append("\n\n")
        append(CarBridge.get(ctx).report()).append('\n')
        append("Arquivo VHAL: ${Diag.vhalFile(ctx)}\n\n")
        append(Diag.dump().lines().takeLast(80).joinToString("\n"))
    }

    /* medidor de desempenho (canto de cima, no meio) */
    private var hud: TextView? = null
    private val hudTick = object : Runnable {
        override fun run() {
            val h = hud ?: return
            val idle = vp.measuredFps <= 0f
            h.text = if (idle) L.t("medidor: gire o carro para medir")
                else "%.0f quadros/s · %.0f ms por quadro · resolução %d%%".format(vp.measuredFps, vp.frameMs, (vp.resolutionNow * 100).toInt())
            main.postDelayed(this, 500)
        }
    }

    private fun updateHud() {
        val on = Prefs.bool(ctx, Prefs.PERF_HUD, false)
        if (on && hud == null) {
            hud = Ui.text(ctx, "", 15f, Ui.TEXT, true).apply {
                background = Ui.rounded(Ui.PANEL, Ui.dp(ctx, 12f))
                setPadding(Ui.dpi(ctx, 14), Ui.dpi(ctx, 6), Ui.dpi(ctx, 14), Ui.dpi(ctx, 6))
            }
            root.addView(hud, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = Ui.dpi(ctx, 18) })
            main.post(hudTick)
        } else if (!on && hud != null) {
            main.removeCallbacks(hudTick)
            root.removeView(hud); hud = null
        }
    }

    private fun showMap() {
        val edit = EditText(ctx).apply {
            setText(Prefs.str(ctx, Prefs.MAP, "")); setTextColor(Ui.TEXT); minLines = 4
            hint = "farol=0x2140abcd\nfreio=0x2140abcd:1\ndrl=0x2140abcd"
        }
        AlertDialog.Builder(ctx, dialogTheme)
            .setTitle(L.t("Mapeamento manual")).setView(edit)
            .setPositiveButton(L.t("Salvar")) { _, _ -> Prefs.get(ctx).edit().putString(Prefs.MAP, edit.text.toString()).apply(); CarBridge.get(ctx).reloadManualMap() }
            .setNegativeButton(L.t("Cancelar"), null).show()
    }

    /* ======================= Oficina Maluca (Personalizar) ======================= */

    private fun showCustomizeSheet() {
        closeSheet()
        // painel do lado do motorista, sem escurecer: a cor escolhida aparece no carro na hora
        val sideW = Ui.dpi(ctx, 600); val sideM = Ui.dpi(ctx, 16)
        val unfocus = focusCar(sideW + 2 * sideM)
        val overlay = FrameLayout(ctx).apply { translationZ = Ui.dp(ctx, 45f) }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(if (Ui.dark) 0xF21B2028.toInt() else 0xF2F2F4F8.toInt(), Ui.dp(ctx, 28f))
            setPadding(Ui.dpi(ctx, 22), Ui.dpi(ctx, 16), Ui.dpi(ctx, 22), Ui.dpi(ctx, 20))
            isClickable = true
            elevation = Ui.dp(ctx, 14f)
        }

        // Cabeçalho
        val head = FrameLayout(ctx)
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_close); imageTintList = ColorStateList.valueOf(Ui.ICON)
            background = Ui.rounded(Ui.CHIP, Ui.dp(ctx, 24f))
            val p = Ui.dpi(ctx, 12); setPadding(p, p, p, p)
            setOnClickListener { closeSheet() }
        }, FrameLayout.LayoutParams(Ui.dpi(ctx, 48), Ui.dpi(ctx, 48), Gravity.START or Gravity.CENTER_VERTICAL))

        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(Ui.text(ctx, "Personalizar o Carro", 22f, Ui.TEXT, true))
            addView(Ui.text(ctx, "Oficina Maluca · Acessórios", 14f, Ui.MUTED))
        }
        head.addView(titleCol, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        box.addView(head, Ui.lp(-1, Ui.dpi(ctx, 52)))

        val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(ctx).apply { addView(content); isVerticalScrollBarEnabled = false }

        /** cores do acessório ligado: Original (a dele), Cor do carro ou uma das prontas; muda no carro na hora */
        fun colorStrip(key: String, allowOrig: Boolean, refreshUi: () -> Unit): View {
            val v = Customize.accColor(ctx, key)
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dpi(ctx, 62), 0, Ui.dpi(ctx, 16), Ui.dpi(ctx, 16))
            }
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val sw = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            col.addView(row); col.addView(sw, Ui.lp().apply { topMargin = Ui.dpi(ctx, 10) })
            fun pick(nv: String) { world.setAccColor(key, nv); refreshUi() }
            fun chip(t: String, id: String) = Ui.text(ctx, t, 14f, if (v == id) android.graphics.Color.WHITE else Ui.TEXT, v == id).apply {
                gravity = Gravity.CENTER; setPadding(Ui.dpi(ctx, 14), 0, Ui.dpi(ctx, 14), 0)
                background = Ui.rounded(if (v == id) Ui.CHIP_ON else Ui.CHIP, Ui.dp(ctx, 18f))
                setOnClickListener { pick(id) }
            }
            if (allowOrig) row.addView(chip("Original", "orig"), Ui.lp(-2, Ui.dpi(ctx, 40)).apply { rightMargin = Ui.dpi(ctx, 8) })
            row.addView(chip("Cor do carro", "car"), Ui.lp(-2, Ui.dpi(ctx, 40)).apply { rightMargin = Ui.dpi(ctx, 10) })
            Customize.accColors.forEach { c ->
                val id = "#%06X".format(c); val sel = v == id
                sw.addView(View(ctx).apply {
                    background = Ui.rounded(0xFF000000.toInt() or c, Ui.dp(ctx, 18f), Ui.dpi(ctx, if (sel) 4 else 1), if (sel) Ui.CHIP_ON else Ui.LINE or 0x22000000)
                    setOnClickListener { pick(id) }
                }, Ui.lp(Ui.dpi(ctx, 38), Ui.dpi(ctx, 38)).apply { rightMargin = Ui.dpi(ctx, 10) })
            }
            return col
        }

        fun refreshCustomUi() {
            content.removeAllViews()
            val hasLadder = Customize.hasLadder(ctx)
            val hasSurf = Customize.hasSurf(ctx)
            val hasBike = Customize.hasBike(ctx)

            // --- TUNING (abre um painel lateral: o carro continua à vista)
            val tuneCard = Ui.card(ctx)
            tuneCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dpi(ctx, 20), Ui.dpi(ctx, 16), Ui.dpi(ctx, 20), Ui.dpi(ctx, 16))
                addView(ImageView(ctx).apply { setImageResource(R.drawable.ic_view_34); imageTintList = ColorStateList.valueOf(Ui.AMBER) },
                    Ui.lp(Ui.dpi(ctx, 28), Ui.dpi(ctx, 28)))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(Ui.text(ctx, "Tuning", 17f, Ui.TEXT, true))
                    addView(Ui.text(ctx, "Rodas, cor da roda, LED embaixo do carro, rebaixamento e mais cores.", 13.5f, Ui.MUTED),
                        Ui.lp().apply { topMargin = Ui.dpi(ctx, 2) })
                }, Ui.lp(0, -2, 1f).apply { leftMargin = Ui.dpi(ctx, 14) })
                addView(Ui.text(ctx, "›", 28f, Ui.MUTED, true))
                setOnClickListener { closeSheet(); showTuningPanel() }
            }, Ui.lp(-1))
            content.addView(tuneCard, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 10) })

            // --- ACESSÓRIOS & TETO
            content.addView(Ui.text(ctx, "Acessórios de Teto e Exterior", 15f, Ui.MUTED).apply {
                setPadding(Ui.dpi(ctx, 6), Ui.dpi(ctx, 14), 0, Ui.dpi(ctx, 8))
            })

            val accCard = Ui.card(ctx)
            val ladderRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dpi(ctx, 20), Ui.dpi(ctx, 16), Ui.dpi(ctx, 20), Ui.dpi(ctx, 16))
                isClickable = true
                val ladderIcon = ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_view_top)
                    imageTintList = ColorStateList.valueOf(if (hasLadder) Ui.AMBER else Ui.ICON)
                }
                addView(ladderIcon, Ui.lp(Ui.dpi(ctx, 28), Ui.dpi(ctx, 28)))
                val tc = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(Ui.text(ctx, "Escada no teto (Firma Telecom +500cv)", 17f, Ui.TEXT, true))
                    addView(Ui.text(ctx, "A clássica escada de fibra presa no rack de teto, na cor que você quiser. Desbloqueia potência infinita!", 13.5f, Ui.MUTED),
                        Ui.lp().apply { topMargin = Ui.dpi(ctx, 2) })
                }
                addView(tc, Ui.lp(0, -2, 1f).apply { leftMargin = Ui.dpi(ctx, 14) })
                val toggle = Toggle(ctx, hasLadder) { on ->
                    world.setLadder(on)
                    refreshCustomUi()
                    refresh()
                }
                setOnClickListener { toggle.set(!toggle.checked, true) }
                addView(toggle)
            }
            accCard.addView(ladderRow, Ui.lp(-1))
            if (hasLadder) accCard.addView(colorStrip(Customize.PREF_LADDER_COLOR, true) { refreshCustomUi() }, Ui.lp(-1))
            accCard.addView(View(ctx).apply { setBackgroundColor(Ui.LINE) }, Ui.lp(-1, Ui.dpi(ctx, 1)))
            val surfRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dpi(ctx, 20), Ui.dpi(ctx, 16), Ui.dpi(ctx, 20), Ui.dpi(ctx, 16))
                isClickable = true
                val surfIcon = ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_view_top)
                    imageTintList = ColorStateList.valueOf(if (hasSurf) Ui.AMBER else Ui.ICON)
                }
                addView(surfIcon, Ui.lp(Ui.dpi(ctx, 28), Ui.dpi(ctx, 28)))
                val tc = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(Ui.text(ctx, "Prancha de surf no teto", 17f, Ui.TEXT, true))
                    addView(Ui.text(ctx, "Prancha de três quilhas com a logo Geely (sempre legível em qualquer cor), presa nas barras de ventosa. Ondas garantidas!", 13.5f, Ui.MUTED),
                        Ui.lp().apply { topMargin = Ui.dpi(ctx, 2) })
                }
                addView(tc, Ui.lp(0, -2, 1f).apply { leftMargin = Ui.dpi(ctx, 14) })
                val toggle = Toggle(ctx, hasSurf) { on ->
                    world.setSurf(on)
                    refreshCustomUi()
                    refresh()
                }
                setOnClickListener { toggle.set(!toggle.checked, true) }
                addView(toggle)
            }
            accCard.addView(surfRow, Ui.lp(-1))
            if (hasSurf) accCard.addView(colorStrip(Customize.PREF_SURF_COLOR, true) { refreshCustomUi() }, Ui.lp(-1))
            accCard.addView(View(ctx).apply { setBackgroundColor(Ui.LINE) }, Ui.lp(-1, Ui.dpi(ctx, 1)))
            val bikeRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dpi(ctx, 20), Ui.dpi(ctx, 16), Ui.dpi(ctx, 20), Ui.dpi(ctx, 16))
                isClickable = true
                val bikeIcon = ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_view_top)
                    imageTintList = ColorStateList.valueOf(if (hasBike) Ui.AMBER else Ui.ICON)
                }
                addView(bikeIcon, Ui.lp(Ui.dpi(ctx, 28), Ui.dpi(ctx, 28)))
                val tc = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(Ui.text(ctx, "Bicicleta no teto", 17f, Ui.TEXT, true))
                    addView(Ui.text(ctx, "BMX presa no rack de calha, com o quadro na cor do carro ou na que você escolher. Bora pedalar!", 13.5f, Ui.MUTED),
                        Ui.lp().apply { topMargin = Ui.dpi(ctx, 2) })
                }
                addView(tc, Ui.lp(0, -2, 1f).apply { leftMargin = Ui.dpi(ctx, 14) })
                val toggle = Toggle(ctx, hasBike) { on ->
                    world.setBike(on)
                    refreshCustomUi()
                    refresh()
                }
                setOnClickListener { toggle.set(!toggle.checked, true) }
                addView(toggle)
            }
            accCard.addView(bikeRow, Ui.lp(-1))
            if (hasBike) accCard.addView(colorStrip(Customize.PREF_BIKE_COLOR, false) { refreshCustomUi() }, Ui.lp(-1))
            content.addView(accCard, Ui.lp(-1))

            content.addView(Ui.text(ctx, "💡 Dica: só cabe um acessório no teto por vez (ligar um desliga os outros).", 13.5f, Ui.MUTED).apply {
                setPadding(Ui.dpi(ctx, 8), Ui.dpi(ctx, 14), 0, Ui.dpi(ctx, 8))
            })
        }

        refreshCustomUi()
        box.addView(scroll, Ui.lp(-1, 0, 1f).apply { topMargin = Ui.dpi(ctx, 12) })
        val rhdSide = DriveSide.rhd(ctx)
        overlay.addView(box, FrameLayout.LayoutParams(sideW, -1, if (rhdSide) Gravity.RIGHT else Gravity.LEFT).apply {
            setMargins(sideM + if (!rhdSide) Ui.insetLeft else 0, sideM, sideM + if (rhdSide) Ui.insetRight else 0, sideM)
        })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        sheet = overlay
        sheetClose = unfocus
    }

    /* ======================= Tuning (painel lateral, muda o carro na hora) ======================= */

    /**
     * Só o carro e um painel: o resto da tela some, o painel fica do lado do motorista e o carro
     * desliza para o meio do espaço livre. [used] = largura ocupada pelo painel (com margens). Devolve o que desfaz.
     */
    private fun focusCar(used: Int): () -> Unit {
        val rhd = DriveSide.rhd(ctx)
        val hidden = uiViews.toList() + listOfNotNull(hotspotsView)
        var open = true
        hidden.forEach { it.animate().alpha(0f).setDuration(220).withEndAction { if (open) it.visibility = View.INVISIBLE }.start() }
        val shiftTo = (if (rhd) -1f else 1f) * used / 2f / root.width.coerceAtLeast(1)
        val anim = android.animation.ValueAnimator.ofFloat(vp.shiftX, shiftTo).apply {
            duration = 420; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { vp.shiftX = it.animatedValue as Float }; start()
        }
        return {
            open = false; anim.cancel()
            android.animation.ValueAnimator.ofFloat(vp.shiftX, 0f).apply {
                duration = 380; interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { vp.shiftX = it.animatedValue as Float }; start()
            }
            hidden.forEach { v -> v.animate().cancel(); v.visibility = View.VISIBLE; v.animate().alpha(1f).setDuration(220).start() }
        }
    }

    private fun showTuningPanel() {
        closeSheet()
        // só o carro e o painel: o resto da tela some; o painel fica do lado do motorista e o carro vai para o meio do espaço livre
        val rhd = DriveSide.rhd(ctx)
        val panelW = Ui.dpi(ctx, 470); val m = Ui.dpi(ctx, 16)
        val unfocus = focusCar(panelW + 2 * m)

        val overlay = FrameLayout(ctx).apply { translationZ = Ui.dp(ctx, 45f); tag = "tuning" }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(if (Ui.dark) 0xF21B2028.toInt() else 0xF2F2F4F8.toInt(), Ui.dp(ctx, 28f))
            setPadding(Ui.dpi(ctx, 22), Ui.dpi(ctx, 16), Ui.dpi(ctx, 22), Ui.dpi(ctx, 18))
            isClickable = true
            elevation = Ui.dp(ctx, 14f)
        }
        val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        lateinit var build: () -> Unit

        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.text(ctx, "Tuning", 22f, Ui.TEXT, true))
            addView(Ui.text(ctx, "Toque e veja no carro na hora", 14f, Ui.MUTED))
        }, Ui.lp(0, -2, 1f))
        // chave geral: liga/desliga TUDO de uma vez (as escolhas ficam guardadas)
        head.addView(Toggle(ctx, Customize.tuneOn(ctx)) { on -> world.setTuneOn(on); refresh(); build() },
            Ui.lp().apply { rightMargin = Ui.dpi(ctx, 12) })
        head.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_close); imageTintList = ColorStateList.valueOf(Ui.ICON)
            background = Ui.rounded(Ui.CHIP, Ui.dp(ctx, 24f))
            val p = Ui.dpi(ctx, 12); setPadding(p, p, p, p)
            setOnClickListener { closeSheet() }
        }, Ui.lp(Ui.dpi(ctx, 48), Ui.dpi(ctx, 48)))
        box.addView(head, Ui.lp(-1, Ui.dpi(ctx, 52)))

        val scroll = ScrollView(ctx).apply { addView(content); isVerticalScrollBarEnabled = false }
        fun label(s: String) = Ui.text(ctx, s, 15f, Ui.MUTED).apply { setPadding(Ui.dpi(ctx, 6), Ui.dpi(ctx, 18), 0, Ui.dpi(ctx, 8)) }
        fun swatch(color: Int, sel: Boolean, size: Int) = View(ctx).apply {
            background = Ui.rounded(0xFF000000.toInt() or color, Ui.dp(ctx, size / 2f), Ui.dpi(ctx, if (sel) 4 else 1), if (sel) Ui.CHIP_ON else Ui.LINE or 0x22000000)
        }
        fun grid(cols: Int) = android.widget.GridLayout(ctx).apply { columnCount = cols }
        fun cell(size: Int, mg: Int = 4) = android.widget.GridLayout.LayoutParams().apply {
            width = Ui.dpi(ctx, size); height = Ui.dpi(ctx, size); setMargins(Ui.dpi(ctx, mg), Ui.dpi(ctx, mg), Ui.dpi(ctx, mg), Ui.dpi(ctx, mg))
        }
        fun wideCell() = android.widget.GridLayout.LayoutParams().apply {
            width = 0; columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
            setMargins(Ui.dpi(ctx, 4), Ui.dpi(ctx, 4), Ui.dpi(ctx, 4), Ui.dpi(ctx, 4))
        }
        fun chip(text: String, sel: Boolean, onClick: () -> Unit) = Ui.text(ctx, text, 15f, if (sel) android.graphics.Color.WHITE else Ui.TEXT, sel).apply {
            gravity = Gravity.CENTER; minHeight = Ui.dpi(ctx, 50)
            background = Ui.rounded(if (sel) Ui.CHIP_ON else Ui.CHIP, Ui.dp(ctx, 14f))
            setOnClickListener { onClick() }
        }
        // cor livre: aplica no máximo a cada 90 ms enquanto o dedo arrasta
        var pendingPaint: String? = null
        val paintNow = Runnable { pendingPaint?.let { Customize.setTunePaint(ctx, it); refresh() }; pendingPaint = null }
        fun livePaint(id: String) { val first = pendingPaint == null; pendingPaint = id; if (first) main.postDelayed(paintNow, 90) }

        build = {
            content.removeAllViews()
            if (!Customize.tuneOn(ctx)) {
                content.addView(Ui.card(ctx).apply {
                    setPadding(Ui.dpi(ctx, 20), Ui.dpi(ctx, 18), Ui.dpi(ctx, 20), Ui.dpi(ctx, 18))
                    addView(Ui.text(ctx, "Tuning desligado", 17f, Ui.TEXT, true))
                    addView(Ui.text(ctx, "O carro está como saiu de fábrica. Suas escolhas ficam guardadas: ligue a chave acima para voltar com tudo.", 14f, Ui.MUTED),
                        Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 4) })
                }, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 10) })
            } else {
            // --- rodas
            content.addView(label("Rodas"))
            val rim = Customize.rim(ctx)
            val rims = grid(2)
            Customize.rims.forEach { r -> rims.addView(chip(r.name, r.id == rim) { world.setRim(r.id); build() }, wideCell()) }
            content.addView(rims, Ui.lp(-1))
            content.addView(Ui.text(ctx, "Todas com o mesmo pneu e freio esportivo (disco e pinça vermelha).", 13.5f, Ui.MUTED).apply {
                setPadding(Ui.dpi(ctx, 6), Ui.dpi(ctx, 6), 0, 0)
            })
            // --- cor da roda
            if (rim != Customize.RIM_STOCK) {
                content.addView(label("Cor da roda"))
                val rcNow = Customize.rimColor(ctx)
                val rcs = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                Customize.rimColors.forEach { c ->
                    rcs.addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                        addView(swatch(c.hex, c.id == rcNow, 44), Ui.lp(Ui.dpi(ctx, 44), Ui.dpi(ctx, 44)))
                        addView(Ui.text(ctx, c.name, 13f, if (c.id == rcNow) Ui.TEXT else Ui.MUTED, c.id == rcNow), Ui.lp().apply { topMargin = Ui.dpi(ctx, 4) })
                        setOnClickListener { world.setRimColor(c.id); build() }
                    }, Ui.lp(0, -2, 1f))
                }
                content.addView(rcs, Ui.lp(-1))
            }
            // --- LED
            content.addView(label("LED embaixo do carro"))
            val ledCard = Ui.card(ctx)
            ledCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dpi(ctx, 18), Ui.dpi(ctx, 12), Ui.dpi(ctx, 18), Ui.dpi(ctx, 12))
                addView(Ui.text(ctx, "Ligar LED", 17f, Ui.TEXT, true), Ui.lp(0, -2, 1f))
                val tg = Toggle(ctx, Customize.hasLed(ctx)) { on -> world.setLed(on) }
                setOnClickListener { tg.set(!tg.checked, true) }
                addView(tg)
            }, Ui.lp(-1))
            val leds = grid(9).apply { setPadding(Ui.dpi(ctx, 6), 0, Ui.dpi(ctx, 6), Ui.dpi(ctx, 14)) }
            val ledNow = Customize.ledColor(ctx)
            Customize.ledColors.forEach { c ->
                leds.addView(swatch(c, c == ledNow, 36).apply {
                    setOnClickListener { if (!Customize.hasLed(ctx)) world.setLed(true); world.setLedColor(c); build() }
                }, cell(36, 3))
            }
            ledCard.addView(leds, Ui.lp(-1))
            val ledPct = Ui.text(ctx, "", 14f, Ui.MUTED, true)
            fun ledPctText(f: Float) = "${Math.round(f * 100)}%"
            ledPct.text = ledPctText(Customize.ledPower(ctx))
            ledCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dpi(ctx, 18), 0, Ui.dpi(ctx, 18), 0)
                addView(Ui.text(ctx, "Brilho", 14f, Ui.MUTED), Ui.lp(0, -2, 1f))
                addView(ledPct)
            }, Ui.lp(-1))
            val ledBar = SeekBar(ctx).apply {
                max = 90; progress = Math.round((Customize.ledPower(ctx) - .10f) * 100f).coerceIn(0, 90)
                progressTintList = ColorStateList.valueOf(Ui.CHIP_ON); progressBackgroundTintList = ColorStateList.valueOf(Ui.TRACK_OFF); thumbTintList = ColorStateList.valueOf(Ui.CHIP_ON)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                        if (!user) return
                        val f = .10f + p / 100f
                        if (!Customize.hasLed(ctx)) world.setLed(true)
                        world.setLedPower(f); ledPct.text = ledPctText(f)
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            ledCard.addView(ledBar, Ui.lp(-1, Ui.dpi(ctx, 44)).apply {
                leftMargin = Ui.dpi(ctx, 10); rightMargin = Ui.dpi(ctx, 10); bottomMargin = Ui.dpi(ctx, 8)
            })
            content.addView(ledCard, Ui.lp(-1))
            // --- rebaixamento
            content.addView(label("Rebaixamento"))
            val dropCard = Ui.card(ctx).apply { setPadding(Ui.dpi(ctx, 16), Ui.dpi(ctx, 12), Ui.dpi(ctx, 16), Ui.dpi(ctx, 14)) }
            val cm = Ui.text(ctx, "", 16f, Ui.TEXT, true)
            fun cmText(f: Float) = if (f <= 0f) L.t("Altura original") else
                if (f >= 1f) L.t("No chão!") else "−" + Math.round(f * World.MAX_DROP * 100) + " cm"
            cm.text = cmText(Customize.drop(ctx))
            dropCard.addView(cm)
            val bar = SeekBar(ctx).apply {
                max = 100; progress = Math.round(Customize.drop(ctx) * 100)
                progressTintList = ColorStateList.valueOf(Ui.CHIP_ON); progressBackgroundTintList = ColorStateList.valueOf(Ui.TRACK_OFF); thumbTintList = ColorStateList.valueOf(Ui.CHIP_ON)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                        if (!user) return
                        world.setDrop(p / 100f); cm.text = cmText(p / 100f)
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            dropCard.addView(bar, Ui.lp(-1, Ui.dpi(ctx, 48)))
            fun nudge(d: Float) {
                val f = (Customize.drop(ctx) + d).coerceIn(0f, 1f)
                world.setDrop(f); bar.progress = Math.round(f * 100); cm.text = cmText(f)
            }
            dropCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                fun dropBtn(label: String, d: Float) = pill(ctx, label) { nudge(d) }.apply {
                    Ui.setTextSp(this, 15.5f)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    val h = Ui.dpi(ctx, 8); val v = Ui.dpi(ctx, 12)
                    setPadding(h, v, h, v)
                }
                addView(dropBtn("▲ Subir", -.1f), Ui.lp(0, -1, 1f).apply { rightMargin = Ui.dpi(ctx, 8) })
                addView(dropBtn("▼ Abaixar", .1f), Ui.lp(0, -1, 1f).apply { rightMargin = Ui.dpi(ctx, 8) })
                addView(dropBtn("Padrão", -1f), Ui.lp(0, -1, 1f))
            }, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 6) })
            content.addView(dropCard, Ui.lp(-1))

            // --- cor do carro: de fábrica, prontas do Tuning ou cor livre (matiz, intensidade, brilho e acabamento)
            content.addView(label("Cor do carro"))
            val tp = Customize.tunePaint(ctx)
            val factory = CarSpec.paint(Prefs.str(ctx, Prefs.PAINT, CarSpec.paints[0].id))
            val colors = grid(6)
            colors.addView(swatch(factory.hex, tp.isEmpty(), 52).apply {
                setOnClickListener { Customize.setTunePaint(ctx, ""); refresh(); build() }
            }, cell(52, 5))
            CarSpec.tuningPaints.forEach { p ->
                colors.addView(swatch(p.hex, p.id == tp, 52).apply {
                    setOnClickListener { Customize.setTunePaint(ctx, p.id); refresh(); build() }
                }, cell(52, 5))
            }
            content.addView(colors)
            // minhas cores: as livres que o usuário memorizou
            val saved = Customize.savedPaints(ctx)
            if (saved.isNotEmpty()) {
                content.addView(Ui.text(ctx, "Minhas cores", 13.5f, Ui.MUTED).apply { setPadding(Ui.dpi(ctx, 6), Ui.dpi(ctx, 8), 0, Ui.dpi(ctx, 2)) })
                val mine = grid(6)
                saved.forEach { id ->
                    val p = CarSpec.custom(id) ?: return@forEach
                    mine.addView(swatch(p.hex, id == tp, 52).apply {
                        setOnClickListener { Customize.setTunePaint(ctx, id); refresh(); build() }
                    }, cell(52, 5))
                }
                content.addView(mine)
            }
            val shown = CarSpec.paint(Customize.effectivePaint(ctx))
            content.addView(Ui.text(ctx, if (tp.isEmpty()) L.t("De fábrica") + " · " + L.t(factory.name) else L.t(shown.name), 15f, Ui.TEXT, true).apply {
                setPadding(Ui.dpi(ctx, 6), Ui.dpi(ctx, 6), 0, Ui.dpi(ctx, 4))
            })
            // cor livre
            val custom = CarSpec.custom(tp)
            val baseHex = custom?.hex ?: shown.hex
            var finish = tp.takeIf { it.startsWith("c:") }?.split(':')?.getOrNull(2) ?: "brilho"
            val hsv = FloatArray(3); android.graphics.Color.colorToHSV(0xFF000000.toInt() or baseHex, hsv)
            val freeCard = Ui.card(ctx).apply { setPadding(Ui.dpi(ctx, 16), Ui.dpi(ctx, 12), Ui.dpi(ctx, 16), Ui.dpi(ctx, 14)) }
            val preview = View(ctx)
            fun hexNow() = android.graphics.Color.HSVToColor(hsv) and 0xFFFFFF
            fun paintPreview() { preview.background = Ui.rounded(0xFF000000.toInt() or hexNow(), Ui.dp(ctx, 14f)) }
            freeCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(Ui.text(ctx, "Cor livre", 17f, Ui.TEXT, true), Ui.lp(0, -2, 1f))
                addView(preview, Ui.lp(Ui.dpi(ctx, 64), Ui.dpi(ctx, 32)))
            }, Ui.lp(-1))
            paintPreview()
            fun slider(title: String, max: Int, value: Int, track: android.graphics.drawable.Drawable?, onMove: (Int) -> Unit): View {
                val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                col.addView(Ui.text(ctx, title, 13.5f, Ui.MUTED), Ui.lp().apply { topMargin = Ui.dpi(ctx, 10) })
                col.addView(SeekBar(ctx).apply {
                    this.max = max; progress = value
                    if (track != null) { progressDrawable = track; splitTrack = false }
                    else { progressTintList = ColorStateList.valueOf(Ui.CHIP_ON); progressBackgroundTintList = ColorStateList.valueOf(Ui.TRACK_OFF) }
                    thumbTintList = ColorStateList.valueOf(if (track != null) android.graphics.Color.WHITE else Ui.CHIP_ON)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) onMove(p) }
                        override fun onStartTrackingTouch(s: SeekBar) {}
                        override fun onStopTrackingTouch(s: SeekBar) { build() }
                    })
                }, Ui.lp(-1, Ui.dpi(ctx, 40)))
                return col
            }
            val rainbow = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFFFF0000.toInt(), 0xFFFFFF00.toInt(), 0xFF00FF00.toInt(), 0xFF00FFFF.toInt(), 0xFF0000FF.toInt(), 0xFFFF00FF.toInt(), 0xFFFF0000.toInt()))
                .apply { cornerRadius = Ui.dp(ctx, 8f); setSize(1, Ui.dpi(ctx, 14)) }
            fun apply() { paintPreview(); livePaint(CarSpec.customId(hexNow(), finish)) }
            freeCard.addView(slider("Tom", 360, hsv[0].toInt(), rainbow) { hsv[0] = it.toFloat(); apply() })
            freeCard.addView(slider("Intensidade", 100, (hsv[1] * 100).toInt(), null) { hsv[1] = it / 100f; apply() })
            freeCard.addView(slider("Brilho", 100, (hsv[2] * 100).toInt(), null) { hsv[2] = it / 100f; apply() })
            freeCard.addView(Ui.text(ctx, "Acabamento", 13.5f, Ui.MUTED), Ui.lp().apply { topMargin = Ui.dpi(ctx, 10); bottomMargin = Ui.dpi(ctx, 6) })
            val fin = grid(2)
            CarSpec.finishes.forEach { (id, name, _) ->
                fin.addView(chip(name, custom != null && id == finish) {
                    finish = id; Customize.setTunePaint(ctx, CarSpec.customId(hexNow(), finish)); refresh(); build()
                }, wideCell())
            }
            freeCard.addView(fin, Ui.lp(-1))
            // memorizar a cor livre atual / apagar a memorizada
            if (custom != null) {
                val isSaved = tp in saved
                freeCard.addView(pill(ctx, if (isSaved) "Apagar cor memorizada" else "Memorizar esta cor", primary = !isSaved) {
                    if (isSaved) Customize.forgetPaint(ctx, tp) else Customize.savePaint(ctx, tp)
                    build()
                }, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 12) })
                if (!isSaved && saved.size >= Customize.MAX_SAVED) freeCard.addView(Ui.text(ctx, "Cabem 12 cores: a mais antiga sai para dar lugar à nova.", 12.5f, Ui.MUTED),
                    Ui.lp().apply { topMargin = Ui.dpi(ctx, 6) })
            }
            content.addView(freeCard, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 6); bottomMargin = Ui.dpi(ctx, 10) })
            }
        }
        build()
        box.addView(scroll, Ui.lp(-1, 0, 1f).apply { topMargin = Ui.dpi(ctx, 8) })
        overlay.addView(box, FrameLayout.LayoutParams(panelW, -1, if (rhd) Gravity.RIGHT else Gravity.LEFT).apply {
            setMargins(m + if (!rhd) Ui.insetLeft else 0, m, m + if (rhd) Ui.insetRight else 0, m)
        })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        sheet = overlay
        // fechou: a tela volta como estava
        sheetClose = {
            main.removeCallbacks(paintNow); paintNow.run()
            unfocus()
        }
    }

    /* ======================= onboarding (1ª abertura em 4 etapas) ======================= */

    private var onboardingOverlay: FrameLayout? = null
    private var onboardingActive = false
    private var onbStep = 1
    private var onbTrim = "pro"
    private var onbPaint = CarSpec.paints[0].id
    private var onbPlateAsk = true
    private var onbPlate = ""
    private var onbName = ""

    private fun hideKeyboard(v: View? = currentFocus ?: onboardingOverlay) {
        val tok = v?.windowToken ?: return
        try { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(tok, 0) } catch (_: Throwable) { }
    }

    private fun showOnboarding() {
        if (onboardingOverlay != null) return
        onboardingActive = true
        onbStep = 1
        onbTrim = Prefs.str(ctx, Prefs.TRIM, "pro")
        onbPaint = Prefs.str(ctx, Prefs.PAINT, CarSpec.paints[0].id)
        onbPlateAsk = true
        onbPlate = Prefs.str(ctx, Prefs.PLATE, "")
        onbName = Greetings.drivers(ctx).firstOrNull()?.name ?: ""
        val overlay = FrameLayout(ctx).apply {
            setBackgroundColor(bgColor())
            isClickable = true
            isFocusable = true
            translationZ = Ui.dp(ctx, 70f)
        }
        onboardingOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        renderOnboardingStep()
    }

    private fun finishOnboardingReveal() {
        val overlay = onboardingOverlay ?: run {
            onboardingActive = false
            return
        }
        onboardingActive = false
        if (started) {
            driver.applyConfig()
            refresh()
            // cenário e botões entram já (sem texto nenhum); o carro aparece inteiro quando ficar pronto
            main.removeCallbacks(revealAll)
            if (world.sceneryReady) main.postDelayed(revealAll, 150)
            else main.postDelayed(revealAll, 15_000)     // segurança: nunca fica presa no fundo
        }
        overlay.animate().alpha(0f).setDuration(450).withEndAction {
            root.removeView(overlay)
            if (onboardingOverlay === overlay) onboardingOverlay = null
            if (started) refresh()
            requestLocationIfNeeded()
            main.postDelayed({ autoUpdateCheck() }, 4000)
        }.start()
    }

    private fun completeOnboarding() {
        hideKeyboard()
        val code = CarSpec.cleanPlate(onbPlate)
        Prefs.get(ctx).edit()
            .putString(Prefs.TRIM, onbTrim)
            .putString(Prefs.PAINT, onbPaint)
            .putString(Prefs.PLATE, code)
            .putBoolean(Prefs.SETUP_DONE, true)
            .apply()
        val drivers = Greetings.drivers(ctx)
        val name = onbName.trim()
        if (name.isNotEmpty() || drivers.isNotEmpty()) {
            val list = drivers.toMutableList()
            if (list.isEmpty()) list.add(Greetings.Driver(name, (1..7).toSet()))
            else list[0] = Greetings.Driver(name, list[0].days)
            Greetings.save(ctx, list)
        }
        if (started) {
            driver.applyConfig()
            refresh()
        }
        // sem tela de carregando: a configuração já deu tempo ao 3D, que carrega atrás dela.
        // Se o carro ainda não desenhou, o fundo sólido (cover) sai sozinho quando ele aparecer.
        finishOnboardingReveal()
    }

    private fun renderOnboardingStep() {
        val overlay = onboardingOverlay ?: return
        overlay.setBackgroundColor(bgColor())
        overlay.setPadding(Ui.insetLeft, 0, Ui.insetRight, 0)
        overlay.removeAllViews()

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dpi(ctx, 48), Ui.dpi(ctx, 36), Ui.dpi(ctx, 48), Ui.dpi(ctx, 36))
        }

        // indicador de progresso (4 etapas)
        val indicator = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dots = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (i in 1..4) {
            val active = i == onbStep
            val done = i < onbStep
            val dot = View(ctx).apply {
                val col = when {
                    active -> Ui.BLUE
                    done -> (Ui.BLUE and 0x00FFFFFF) or 0x80000000.toInt()
                    else -> Ui.TRACK_OFF
                }
                background = Ui.rounded(col, Ui.dp(ctx, 4f))
            }
            dots.addView(dot, Ui.lp(Ui.dpi(ctx, if (active) 36 else 12), Ui.dpi(ctx, 8)).apply {
                if (i < 4) rightMargin = Ui.dpi(ctx, 8)
            })
        }
        indicator.addView(dots)
        indicator.addView(Ui.text(ctx, "$onbStep / 4", 15f, Ui.MUTED, true),
            Ui.lp().apply { leftMargin = Ui.dpi(ctx, 16) })
        container.addView(indicator, Ui.lp().apply { bottomMargin = Ui.dpi(ctx, 28) })

        fun addTitle(s: String) {
            container.addView(Ui.text(ctx, s, 30f, Ui.TEXT, true).apply {
                gravity = Gravity.CENTER
                maxWidth = Ui.dpi(ctx, 900)
                setLineSpacing(Ui.dp(ctx, 4f), 1f)
            }, Ui.lp(-2).apply { bottomMargin = Ui.dpi(ctx, 30) })
        }

        fun navRow(backAction: (() -> Unit)?, nextLabel: String? = null, nextAction: (() -> Unit)? = null) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            if (backAction != null) {
                row.addView(pill(ctx, "Voltar") { hideKeyboard(); backAction() }.apply {
                    minimumWidth = Ui.dpi(ctx, 180)
                    minHeight = Ui.dpi(ctx, 56)
                }, Ui.lp().apply { if (nextLabel != null) rightMargin = Ui.dpi(ctx, 18) })
            }
            if (nextLabel != null && nextAction != null) {
                row.addView(pill(ctx, nextLabel, primary = true) { hideKeyboard(); nextAction() }.apply {
                    minimumWidth = Ui.dpi(ctx, 220)
                    minHeight = Ui.dpi(ctx, 56)
                })
            }
            container.addView(row, Ui.lp().apply { topMargin = Ui.dpi(ctx, 36) })
        }

        when (onbStep) {
            1 -> {
                addTitle("Qual é o seu modelo?")
                val cardsRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                }
                val cardViews = ArrayList<Triple<String, LinearLayout, Pair<TextView, TextView>>>()
                fun markTrims() {
                    for ((id, card, texts) in cardViews) {
                        val sel = id == onbTrim
                        card.background = Ui.rounded(
                            if (sel) Ui.BLUE else Ui.CARD,
                            Ui.dp(ctx, 22f),
                            Ui.dpi(ctx, if (sel) 0 else 2),
                            if (sel) 0 else Ui.LINE
                        )
                        card.elevation = Ui.dp(ctx, if (sel) 8f else 2f)
                        texts.first.setTextColor(if (sel) Color.WHITE else Ui.TEXT)
                        texts.second.setTextColor(if (sel) 0xCCFFFFFF.toInt() else Ui.MUTED)
                    }
                }
                for ((idx, t) in CarSpec.trims.withIndex()) {
                    val sub = if (t.id == "max") "Rodas aro 16 · teto bitom · câmeras 360°"
                              else "Calotas aro 15 · teto na cor do carro"
                    val titleTv = Ui.text(ctx, "EX2 " + t.name, 26f, Ui.TEXT, true).apply { gravity = Gravity.CENTER }
                    val subTv = Ui.text(ctx, sub, 15f, Ui.MUTED).apply { gravity = Gravity.CENTER }
                    val card = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        minimumHeight = Ui.dpi(ctx, 148)
                        setPadding(Ui.dpi(ctx, 28), Ui.dpi(ctx, 24), Ui.dpi(ctx, 28), Ui.dpi(ctx, 24))
                        addView(titleTv)
                        addView(subTv, Ui.lp().apply { topMargin = Ui.dpi(ctx, 10) })
                        setOnClickListener {
                            onbTrim = t.id
                            markTrims()
                            if (started) preview(onbTrim, onbPaint)
                        }
                    }
                    cardViews.add(Triple(t.id, card, titleTv to subTv))
                    cardsRow.addView(card, Ui.lp(0, -2, 1f).apply {
                        if (idx > 0) leftMargin = Ui.dpi(ctx, 20)
                    })
                }
                markTrims()
                container.addView(cardsRow, Ui.lp(Ui.dpi(ctx, 680), -2))
                navRow(backAction = null, nextLabel = "Avançar") {
                    onbStep = 2
                    renderOnboardingStep()
                }
            }
            2 -> {
                addTitle("Qual a cor do seu EX2?")
                val colorsRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                }
                val swatchItems = ArrayList<Triple<Paint, FrameLayout, Pair<View, TextView>>>()
                fun markPaints() {
                    for ((p, ring, pair) in swatchItems) {
                        val sel = p.id == onbPaint
                        ring.background = if (sel) Ui.rounded(Color.TRANSPARENT, Ui.dp(ctx, 42f), Ui.dpi(ctx, 4), Ui.BLUE) else null
                        pair.first.background = Ui.rounded(
                            0xFF000000.toInt() or p.hex,
                            Ui.dp(ctx, 34f),
                            Ui.dpi(ctx, if (sel) 2 else 1),
                            if (sel) (if (Ui.dark) 0x55FFFFFF else 0x33000000) else (if (Ui.dark) 0x44FFFFFF else 0x26000000)
                        )
                        pair.first.scaleX = if (sel) 1.05f else 1f
                        pair.first.scaleY = if (sel) 1.05f else 1f
                        pair.second.setTextColor(if (sel) Ui.BLUE else Ui.MUTED)
                        pair.second.typeface = if (sel) Ui.MEDIUM else android.graphics.Typeface.DEFAULT
                    }
                }
                for (p in CarSpec.paints) {
                    val dot = View(ctx)
                    val ring = FrameLayout(ctx).apply {
                        addView(dot, FrameLayout.LayoutParams(Ui.dpi(ctx, 64), Ui.dpi(ctx, 64), Gravity.CENTER))
                    }
                    val lbl = Ui.text(ctx, p.name, 14f, Ui.MUTED).apply {
                        gravity = Gravity.CENTER
                        maxLines = 2
                    }
                    val item = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(Ui.dpi(ctx, 6), Ui.dpi(ctx, 6), Ui.dpi(ctx, 6), Ui.dpi(ctx, 6))
                        addView(ring, Ui.lp(Ui.dpi(ctx, 80), Ui.dpi(ctx, 80)))
                        addView(lbl, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 10) })
                        setOnClickListener {
                            onbPaint = p.id
                            markPaints()
                            if (started) preview(onbTrim, onbPaint)
                        }
                    }
                    swatchItems.add(Triple(p, ring, dot to lbl))
                    colorsRow.addView(item, Ui.lp(0, -2, 1f))
                }
                markPaints()
                container.addView(colorsRow, Ui.lp(Ui.dpi(ctx, 780), -2))
                navRow(
                    backAction = { onbStep = 1; renderOnboardingStep() },
                    nextLabel = "Avançar",
                    nextAction = { onbStep = 3; onbPlateAsk = true; renderOnboardingStep() }
                )
            }
            3 -> {
                if (onbPlateAsk) {
                    addTitle("Deseja colocar a placa no seu carro?")
                    val choiceRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                    }
                    choiceRow.addView(pill(ctx, "Sim", primary = true) {
                        onbPlateAsk = false
                        renderOnboardingStep()
                    }.apply {
                        Ui.setTextSp(this, 20f)
                        minimumWidth = Ui.dpi(ctx, 210)
                        minHeight = Ui.dpi(ctx, 68)
                    }, Ui.lp().apply { rightMargin = Ui.dpi(ctx, 20) })
                    choiceRow.addView(pill(ctx, "Não", primary = false) {
                        onbPlate = ""
                        onbStep = 4
                        renderOnboardingStep()
                    }.apply {
                        Ui.setTextSp(this, 20f)
                        minimumWidth = Ui.dpi(ctx, 210)
                        minHeight = Ui.dpi(ctx, 68)
                    })
                    container.addView(choiceRow, Ui.lp())
                    navRow(backAction = { onbStep = 2; renderOnboardingStep() })
                } else {
                    addTitle("Qual é a placa do seu EX2?")
                    val plateField = EditText(ctx).apply {
                        setText(onbPlate)
                        setSelection(text.length)
                        Ui.setTextSp(this, 26f)
                        gravity = Gravity.CENTER
                        setTextColor(Ui.TEXT)
                        setHintTextColor(Ui.MUTED)
                        hint = "ABC1D23"
                        typeface = Ui.MEDIUM
                        letterSpacing = .10f
                        background = Ui.rounded(Ui.CARD, Ui.dp(ctx, 16f), Ui.dpi(ctx, 2), Ui.BLUE)
                        setPadding(Ui.dpi(ctx, 22), Ui.dpi(ctx, 12), Ui.dpi(ctx, 22), Ui.dpi(ctx, 12))
                        filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(7))
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                        addTextChangedListener(object : android.text.TextWatcher {
                            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                            override fun afterTextChanged(e: android.text.Editable?) { onbPlate = e?.toString() ?: "" }
                        })
                    }
                    container.addView(plateField, Ui.lp(Ui.dpi(ctx, 320), Ui.dpi(ctx, 64)))
                    container.addView(Ui.text(ctx, "Até 7 caracteres: letras, números ou o que quiser.", 15f, Ui.MUTED).apply {
                        gravity = Gravity.CENTER
                    }, Ui.lp().apply { topMargin = Ui.dpi(ctx, 12) })
                    navRow(
                        backAction = { onbPlateAsk = true; renderOnboardingStep() },
                        nextLabel = "Avançar",
                        nextAction = { onbPlate = plateField.text.toString(); onbStep = 4; renderOnboardingStep() }
                    )
                }
            }
            4 -> {
                addTitle("Como gostaria de ser chamado para saudações?")
                val previewTv = Ui.text(ctx, "", 19f, Ui.BLUE, true).apply {
                    gravity = Gravity.CENTER
                    background = Ui.rounded(Ui.CARD, Ui.dp(ctx, 16f), Ui.dpi(ctx, 1), Ui.LINE)
                    setPadding(Ui.dpi(ctx, 24), Ui.dpi(ctx, 12), Ui.dpi(ctx, 24), Ui.dpi(ctx, 12))
                }
                fun updatePreview(raw: String) {
                    val sample = raw.trim().ifEmpty { L.t("Maria") }
                    previewTv.text = L.f("Exemplo: \"Bom dia, %s!\"", sample)
                }
                updatePreview(onbName)
                container.addView(previewTv, Ui.lp().apply { bottomMargin = Ui.dpi(ctx, 22) })

                val nameField = EditText(ctx).apply {
                    setText(onbName)
                    setSelection(text.length)
                    Ui.setTextSp(this, 22f)
                    gravity = Gravity.CENTER
                    setTextColor(Ui.TEXT)
                    setHintTextColor(Ui.MUTED)
                    hint = L.t("Como quer ser chamado")
                    typeface = Ui.MEDIUM
                    maxLines = 1
                    isSingleLine = true
                    background = Ui.rounded(Ui.CARD, Ui.dp(ctx, 16f), Ui.dpi(ctx, 2), Ui.BLUE)
                    setPadding(Ui.dpi(ctx, 22), Ui.dpi(ctx, 12), Ui.dpi(ctx, 22), Ui.dpi(ctx, 12))
                    filters = arrayOf(InputFilter.LengthFilter(16))
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    addTextChangedListener(object : android.text.TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        override fun afterTextChanged(e: android.text.Editable?) {
                            onbName = e?.toString() ?: ""
                            updatePreview(onbName)
                        }
                    })
                }
                container.addView(nameField, Ui.lp(Ui.dpi(ctx, 380), Ui.dpi(ctx, 64)))
                navRow(
                    backAction = { onbStep = 3; onbPlateAsk = true; renderOnboardingStep() },
                    nextLabel = "Ver meu EX2",
                    nextAction = { onbName = nameField.text.toString(); completeOnboarding() }
                )
            }
        }

        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            val wrap = FrameLayout(ctx)
            wrap.addView(container, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            addView(wrap, ViewGroup.LayoutParams(-1, -1))
        }
        overlay.addView(scroll, FrameLayout.LayoutParams(-1, -1))
    }

    /* ======================= monte o seu EX2 (Editar carro) ======================= */

    /** tela "Monte o seu EX2" aberta (nunca abre uma segunda por cima) */
    private var setupOverlay: View? = null

    private fun showSetup(first: Boolean) {
        if (first) { showOnboarding(); return }
        if (setupOverlay != null) return
        var trim = Prefs.str(ctx, Prefs.TRIM, "pro")
        var paint = Prefs.str(ctx, Prefs.PAINT, CarSpec.paints[0].id)
        val overlay = FrameLayout(ctx).apply { setBackgroundColor(Ui.SCRIM); isClickable = true; translationZ = Ui.dp(ctx, 40f) }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(if (Ui.dark) 0xFF1B2028.toInt() else 0xFFF2F4F8.toInt(), Ui.dp(ctx, 28f))
            elevation = Ui.dp(ctx, 12f)
            setPadding(Ui.dpi(ctx, 32), Ui.dpi(ctx, 26), Ui.dpi(ctx, 32), Ui.dpi(ctx, 26))
            addView(Ui.text(ctx, "Monte o seu EX2", 26f, Ui.TEXT, true))
            addView(Ui.text(ctx, "Escolha a versão, a cor e a placa. Dá para mudar depois em Editar carro.", 15f, Ui.MUTED), Ui.lp().apply { topMargin = Ui.dpi(ctx, 4); bottomMargin = Ui.dpi(ctx, 18) })
        }
        fun label(s: String) = Ui.text(ctx, s, 15f, Ui.MUTED).apply { setPadding(Ui.dpi(ctx, 4), 0, 0, Ui.dpi(ctx, 8)) }
        // versão
        box.addView(label("Versão"))
        box.addView(Segmented(ctx, CarSpec.trims.map { it.id to "EX2 " + it.name }, trim) { trim = it; preview(trim, paint) },
            Ui.lp(-1).apply { bottomMargin = Ui.dpi(ctx, 18) })
        // cor (bolinhas com o nome de cada cor logo abaixo, como no onboarding)
        val colors = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val swatches = ArrayList<Pair<View, TextView>>()
        fun markColors() {
            swatches.forEachIndexed { i, (dot, lbl) ->
                val p = CarSpec.paints[i]
                val sel = p.id == paint
                dot.background = Ui.rounded(0xFF000000.toInt() or p.hex, Ui.dp(ctx, 28f), Ui.dpi(ctx, if (sel) 4 else 1), if (sel) Ui.CHIP_ON else Ui.LINE or 0x22000000)
                lbl.setTextColor(if (sel) Ui.BLUE else Ui.MUTED)
                lbl.typeface = if (sel) Ui.MEDIUM else android.graphics.Typeface.DEFAULT
            }
        }
        CarSpec.paints.forEach { p ->
            val dot = View(ctx)
            val lbl = Ui.text(ctx, p.name, 12.5f, Ui.MUTED).apply { gravity = Gravity.CENTER; maxLines = 2 }
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(Ui.dpi(ctx, 3), 0, Ui.dpi(ctx, 3), 0)
                addView(dot, Ui.lp(Ui.dpi(ctx, 54), Ui.dpi(ctx, 54)))
                addView(lbl, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 6) })
                setOnClickListener { paint = p.id; markColors(); preview(trim, paint) }
            }
            swatches.add(dot to lbl)
            colors.addView(col, Ui.lp(0, -2, 1f))
        }
        markColors()
        box.addView(label("Cor"))
        box.addView(colors, Ui.lp(-1).apply { bottomMargin = Ui.dpi(ctx, 18) })
        // placa
        val plate = EditText(ctx).apply {
            setText(Prefs.str(ctx, Prefs.PLATE, "")); Ui.setTextSp(this, 22f); setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); hint = "ABC1D23"
            typeface = Ui.MEDIUM; letterSpacing = .08f
            background = Ui.rounded(Ui.CHIP, Ui.dp(ctx, 14f))
            setPadding(Ui.dpi(ctx, 18), Ui.dpi(ctx, 10), Ui.dpi(ctx, 18), Ui.dpi(ctx, 10))
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(7))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        box.addView(label("Placa")); box.addView(plate, Ui.lp(Ui.dpi(ctx, 280), Ui.dpi(ctx, 56)))
        box.addView(Ui.text(ctx, "Até 7 caracteres: letras, números ou o que quiser.", 14f, Ui.MUTED), Ui.lp().apply { topMargin = Ui.dpi(ctx, 6); leftMargin = Ui.dpi(ctx, 4) })
        // nome do motorista: as saudações já começam prontas (mais motoristas em Ajustes → Saudações)
        val drivers = Greetings.drivers(ctx)
        val who = EditText(ctx).apply {
            setText(drivers.firstOrNull()?.name ?: ""); Ui.setTextSp(this, 20f); setTextColor(Ui.TEXT); setHintTextColor(Ui.MUTED); hint = L.t("Como quer ser chamado")
            typeface = Ui.MEDIUM; maxLines = 1; isSingleLine = true
            background = Ui.rounded(Ui.CHIP, Ui.dp(ctx, 14f))
            setPadding(Ui.dpi(ctx, 18), Ui.dpi(ctx, 10), Ui.dpi(ctx, 18), Ui.dpi(ctx, 10))
            filters = arrayOf(InputFilter.LengthFilter(16))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        box.addView(label("Seu nome (para as saudações)").apply { setPadding(Ui.dpi(ctx, 4), Ui.dpi(ctx, 18), 0, Ui.dpi(ctx, 8)) })
        box.addView(who, Ui.lp(Ui.dpi(ctx, 280), Ui.dpi(ctx, 56)))
        fun close() { root.removeView(overlay); setupOverlay = null }
        val buttons = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(pill(ctx, "Cancelar") { close(); driver.applyConfig() }, Ui.lp(0, -2, 1f).apply { rightMargin = Ui.dpi(ctx, 12) })
        buttons.addView(pill(ctx, "Ver meu EX2", primary = true) {
            val code = CarSpec.cleanPlate(plate.text.toString())
            // placa livre: qualquer texto de até 7 caracteres (sem exigir o padrão Mercosul)
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(plate.windowToken, 0)
            Prefs.get(ctx).edit().putString(Prefs.TRIM, trim).putString(Prefs.PAINT, paint).putString(Prefs.PLATE, code)
                .putBoolean(Prefs.SETUP_DONE, true).apply()
            val name = who.text.toString().trim()
            if (name.isNotEmpty() || drivers.isNotEmpty()) {
                val list = drivers.toMutableList()
                if (list.isEmpty()) list.add(Greetings.Driver(name, (1..7).toSet())) else list[0] = Greetings.Driver(name, list[0].days)
                Greetings.save(ctx, list)
            }
            close()
            refresh()
        }, Ui.lp(0, -2, 1f))
        box.addView(buttons, Ui.lp(-1).apply { topMargin = Ui.dpi(ctx, 24) })
        // sempre no meio da tela (no botão "Editar carro")
        overlay.addView(ScrollView(ctx).apply { addView(box) },
            FrameLayout.LayoutParams(Ui.dpi(ctx, 640), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        setupOverlay = overlay
    }

    /** mostra a escolha no carro na hora (antes de salvar) */
    private fun preview(trim: String, paint: String) = world.setConfig(trim, paint, Prefs.str(ctx, Prefs.PLATE, ""))
}