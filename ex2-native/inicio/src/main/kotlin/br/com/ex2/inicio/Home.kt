package br.com.ex2.inicio

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager

/**
 * Tela inicial de teste no emulador: só os 4 cartões do launcher da central (Flyme Auto), nas mesmas
 * posições e medidas (print 1920×1080: y 792…936, x 56/514/972/1430, 432 px de largura), com o papel de
 * parede por trás. As barras são as do Android (sem modo imersivo); a espessura delas (70 px em cima,
 * 112 px embaixo) vem do overlay EX2 Barras. Cada cartão abre um app: toque abre, segurar troca o app.
 * Os toques também chegam ao papel de parede, como no carro (dá para girar o carro 3D).
 */
class Home : Activity() {
    private lateinit var view: CardsView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // desenha por baixo da barra de status (transparente, como na central); a barra de baixo fica
        // com o cinza escuro da central
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = 0
        window.navigationBarColor = DOCK
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        view = CardsView(this)
        setContentView(view)
    }

    override fun onResume() { super.onResume(); view.reload() }

    @Deprecated("tela inicial: voltar não sai dela")
    override fun onBackPressed() { }

    /* ---------------- apps dos cartões ---------------- */

    private val prefs get() = getSharedPreferences("cartoes", Context.MODE_PRIVATE)

    /** app do cartão i: "pacote/atividade", ALL_APPS ou nada */
    fun slot(i: Int): String? = prefs.getString("c$i", null) ?: DEFAULTS[i].firstOrNull { it == ALL_APPS || resolves(it) }

    private fun resolves(s: String) = try {
        packageManager.getActivityInfo(ComponentName.unflattenFromString(s)!!, 0); true
    } catch (_: Throwable) { false }

    fun label(s: String?): String = when {
        s == null -> "Vazio"
        s == ALL_APPS -> "Todos os apps"
        else -> try { packageManager.getActivityInfo(ComponentName.unflattenFromString(s)!!, 0).loadLabel(packageManager).toString() } catch (_: Throwable) { "App removido" }
    }

    fun icon(s: String?): Drawable? = if (s == null || s == ALL_APPS) null else try {
        packageManager.getActivityIcon(ComponentName.unflattenFromString(s)!!)
    } catch (_: Throwable) { null }

    fun open(i: Int) {
        val s = slot(i) ?: return choose(i)
        if (s == ALL_APPS) return showApps()
        try {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName.unflattenFromString(s)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) { choose(i) }
    }

    private fun launchables() = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .filter { it.activityInfo.packageName != packageName }
        .sortedBy { it.loadLabel(packageManager).toString().lowercase() }

    fun showApps() {
        val list = launchables()
        AlertDialog.Builder(this)
            .setTitle("Apps")
            .setItems(list.map { it.loadLabel(packageManager) }.toTypedArray()) { _, k ->
                val a = list[k].activityInfo
                try { startActivity(Intent().setComponent(ComponentName(a.packageName, a.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Throwable) { }
            }
            .show()
    }

    fun choose(i: Int) {
        val list = launchables()
        val names = arrayOf("Todos os apps") + list.map { it.loadLabel(packageManager).toString() }
        AlertDialog.Builder(this)
            .setTitle("App do cartão ${i + 1}")
            .setItems(names) { _, k ->
                val v = if (k == 0) ALL_APPS else list[k - 1].activityInfo.let { ComponentName(it.packageName, it.name).flattenToString() }
                prefs.edit().putString("c$i", v).apply()
                view.reload()
            }
            .show()
    }

    companion object {
        const val ALL_APPS = "*"
        const val DOCK = 0xFF1A1C20.toInt()
        /** apps padrão de cada cartão (o primeiro que existir no emulador) */
        val DEFAULTS = listOf(
            listOf("br.com.ex2.live3d/br.com.ex2.live3d.MainActivity"),
            listOf("com.android.settings/com.android.settings.Settings"),
            listOf("com.android.chrome/com.google.android.apps.chrome.Main", ALL_APPS),
            listOf(ALL_APPS)
        )
    }
}

private class CardsView(private val home: Home) : View(home) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val r = RectF()
    private val r2 = RectF()
    private val loc = IntArray(2)
    private val real = Point()

    private class Card(val s: String?, val label: String, val icon: Drawable?)
    private var cards = emptyList<Card>()

    fun reload() {
        cards = (0 until 4).map { i -> home.slot(i).let { Card(it, home.label(it), home.icon(it)) } }
        invalidate()
    }

    /* escala: medidas do print da central (1920×1080, tela inteira) → coordenadas desta tela */
    private var sx = 1f; private var sy = 1f; private var oy = 0f
    private fun x(v: Float) = v * sx
    private fun y(v: Float) = v * sy - oy
    private fun s(v: Float) = v * minOf(sx, sy)

    private fun measureScreen() {
        @Suppress("DEPRECATION")
        val d = display
        if (d != null) d.getRealSize(real) else real.set(width, height)
        getLocationOnScreen(loc)
        sx = real.x / 1920f; sy = real.y / 1080f; oy = loc[1].toFloat()
    }

    private fun cardRect(i: Int, out: RectF) {
        val left = CARD_X[i]
        out.set(x(left), y(792f), x(left + 432f), y(936f))
    }

    override fun onDraw(cv: Canvas) {
        measureScreen()
        for (i in 0 until 4) {
            val c = cards.getOrNull(i) ?: continue
            cardRect(i, r)
            fill.color = if (i == pressed) CARD_DOWN else CARD
            cv.drawRoundRect(r, s(4f), s(4f), fill)
            // ícone 80×80 a 40 px da borda (como Android Auto / CarPlay na central)
            val il = r.left + s(40f); val itop = r.top + s(32f); val sz = s(80f)
            val ic = c.icon
            if (ic != null) {
                ic.setBounds(il.toInt(), itop.toInt(), (il + sz).toInt(), (itop + sz).toInt()); ic.draw(cv)
            } else allAppsGlyph(cv, il + sz / 2, itop + sz / 2, c.s == Home.ALL_APPS)
            val tx = il + s(101f)
            text.typeface = regular; text.textAlign = Paint.Align.LEFT
            text.textSize = s(27f); text.color = WHITE
            cv.drawText(ellipsize(c.label, r.right - tx - s(20f)), tx, r.top + s(64f), text)
            text.textSize = s(22f); text.color = GRAY_TEXT
            cv.drawText("Segure para trocar", tx, r.top + s(101f), text)
        }
    }

    private fun ellipsize(t: String, max: Float): String {
        if (text.measureText(t) <= max) return t
        var n = t.length
        while (n > 1 && text.measureText(t.substring(0, n) + "…") > max) n--
        return t.substring(0, n) + "…"
    }

    /** quadradinhos (todos os apps) ou "+" (cartão vazio) */
    private fun allAppsGlyph(cv: Canvas, cx: Float, cy: Float, grid: Boolean) {
        fill.color = 0xFF2C2F34.toInt()
        r2.set(cx - s(40f), cy - s(40f), cx + s(40f), cy + s(40f)); cv.drawRoundRect(r2, s(6f), s(6f), fill)
        line.color = WHITE; line.strokeWidth = s(3.4f)
        if (grid) for (gx in 0..1) for (gy in 0..1) {
            val l = cx - s(17f) + gx * s(20f); val t = cy - s(17f) + gy * s(20f)
            r2.set(l, t, l + s(13f), t + s(13f)); cv.drawRoundRect(r2, s(2f), s(2f), line)
        } else { cv.drawLine(cx - s(14f), cy, cx + s(14f), cy, line); cv.drawLine(cx, cy - s(14f), cx, cy + s(14f), line) }
    }

    /* ---------------- toques (também chegam ao papel de parede, como no carro) ---------------- */

    private var pressed = -1
    private var downX = 0f; private var downY = 0f
    private var longDone = false
    private val longPress = Runnable {
        if (pressed >= 0) { longDone = true; performHapticFeedback(0); home.choose(pressed); pressed = -1; invalidate() }
    }

    private fun hit(px: Float, py: Float): Int {
        for (i in 0 until 4) { cardRect(i, r); if (r.contains(px, py)) return i }
        return -1
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; longDone = false
                pressed = hit(e.x, e.y)
                if (pressed >= 0) { postDelayed(longPress, 600); invalidate() }
            }
            MotionEvent.ACTION_MOVE -> if (pressed >= 0 && (Math.abs(e.x - downX) > s(20f) || Math.abs(e.y - downY) > s(20f))) {
                removeCallbacks(longPress); pressed = -1; invalidate()
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                if (pressed >= 0 && !longDone) home.open(pressed)
                pressed = -1; invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(longPress); pressed = -1; invalidate() }
        }
        return true
    }

    companion object {
        val CARD_X = floatArrayOf(56f, 514f, 972f, 1430f)
        const val WHITE = 0xFFFFFFFF.toInt()
        const val GRAY_TEXT = 0xFF8E949B.toInt()
        const val CARD = 0xF21C1E22.toInt()
        const val CARD_DOWN = 0xF22A2D32.toInt()
    }
}
