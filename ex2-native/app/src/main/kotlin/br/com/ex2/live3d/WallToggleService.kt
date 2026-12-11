package br.com.ex2.live3d

import android.app.ActivityManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.io.File

/**
 * Desenho e geometria compartilhados do botão no canto da tela inicial:
 *  - No Live Wallpaper 3D: "Plano de Fundo" (ícone de paisagem) → suspende o 3D e volta ao fundo do carro.
 *  - No Plano de Fundo do carro: "3D" (miniatura recortada do EX2 sem fundo) → retoma o Live Wallpaper 3D na hora.
 */
object WallToggleArt {
    /** tamanho em referência 1920×1080 */
    const val REF_W = 148f
    const val REF_H = 122f
    const val MARGIN_L = 44f
    const val MARGIN_B = 22f

    fun thumbFile(c: Context) = File(c.applicationContext.filesDir, "car_thumb.png")

    /** retângulo [left, top, width, height] em pixels da superfície/tela (canto inferior esquerdo da faixa livre) */
    fun rect(surfW: Float, surfH: Float, visLeft: Float, visW: Float): FloatArray {
        val k = surfH / TempArt.REF_H
        val w = REF_W * k
        val h = REF_H * k
        val left = visLeft + MARGIN_L * visW / TempArt.REF_W
        val top = Live3DService.SAFE_BOTTOM * surfH - MARGIN_B * k - h
        return floatArrayOf(left, top, w, h)
    }

    /** cartão escuro translúcido arredondado comum aos dois estados */
    private fun drawCardBase(cv: Canvas, w: Float, h: Float, k: Float, pressed: Boolean = false) {
        val r = 20f * k
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (pressed) 0xE6343C4A.toInt() else 0xCC222731.toInt()
        cv.drawRoundRect(0f, 0f, w, h, r, r, p)
        // leve destaque superior para acabamento de vidro fosco
        p.shader = LinearGradient(0f, 0f, 0f, h * .45f, 0x1EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        cv.drawRoundRect(0f, 0f, w, h, r, r, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = maxOf(1.5f, 1.8f * k)
        p.color = 0x52FFFFFF
        val inset = p.strokeWidth / 2f
        cv.drawRoundRect(inset, inset, w - inset, h - inset, r - inset, r - inset, p)
    }

    /** legenda branca centralizada na base do cartão */
    private fun drawLabel(cv: Canvas, text: String, w: Float, h: Float, k: Float, big: Boolean = false) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = (if (big) 22f else 17.5f) * k
            setShadowLayer(4f * k, 0f, 1.5f * k, 0xAA000000.toInt())
        }
        val maxW = w - 14f * k
        val measured = p.measureText(text)
        if (measured > maxW && measured > 1f) p.textSize *= (maxW / measured)
        cv.drawText(text, w / 2f, h - 14f * k, p)
    }

    /** Estado 3D ativo: ícone de paisagem azul + "Plano de Fundo" */
    fun drawBgCard(cv: Canvas, w: Float, h: Float, k: Float, label: String, pressed: Boolean = false) {
        drawCardBase(cv, w, h, k, pressed)
        val iw = 62f * k
        val ih = 48f * k
        val ix = (w - iw) / 2f
        val iy = 18f * k
        val ir = 11f * k
        val iconRect = RectF(ix, iy, ix + iw, iy + ih)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // fundo azul celeste com degradê suave
        p.shader = LinearGradient(ix, iy, ix, iy + ih, 0xFF39A3F8.toInt(), 0xFF7FD5FF.toInt(), Shader.TileMode.CLAMP)
        cv.drawRoundRect(iconRect, ir, ir, p)
        p.shader = null

        // recorta dentro do ícone para montanhas e sol
        cv.save()
        val clip = Path().apply { addRoundRect(iconRect, ir, ir, Path.Direction.CW) }
        cv.clipPath(clip)
        // sol
        p.color = 0xEEFFFFFF.toInt()
        cv.drawCircle(ix + iw * .72f, iy + ih * .30f, ih * .125f, p)
        // montanha esquerda (mais alta)
        val m1 = Path().apply {
            moveTo(ix - iw * .05f, iy + ih + 2f)
            lineTo(ix + iw * .30f, iy + ih * .36f)
            quadTo(ix + iw * .36f, iy + ih * .28f, ix + iw * .43f, iy + ih * .38f)
            lineTo(ix + iw * .76f, iy + ih + 2f)
            close()
        }
        p.color = 0xF5FFFFFF.toInt()
        cv.drawPath(m1, p)
        // montanha direita (menor, mais suave)
        val m2 = Path().apply {
            moveTo(ix + iw * .46f, iy + ih + 2f)
            lineTo(ix + iw * .70f, iy + ih * .52f)
            quadTo(ix + iw * .76f, iy + ih * .46f, ix + iw * .82f, iy + ih * .53f)
            lineTo(ix + iw * 1.08f, iy + ih + 2f)
            close()
        }
        p.color = 0xD4EBF8FF.toInt()
        cv.drawPath(m2, p)
        cv.restore()

        // borda luminosa do ícone
        p.style = Paint.Style.STROKE
        p.strokeWidth = maxOf(1.2f, 1.5f * k)
        p.color = 0x99FFFFFF.toInt()
        cv.drawRoundRect(iconRect, ir, ir, p)

        drawLabel(cv, label, w, h, k, big = false)
    }

    /** Estado Plano de Fundo: somente o carro recortado sem fundo + sombra suave + "3D" */
    fun draw3dCard(cv: Canvas, w: Float, h: Float, k: Float, thumb: Bitmap?, paintRgb: FloatArray, pressed: Boolean = false) {
        drawCardBase(cv, w, h, k, pressed)
        val padX = 8f * k
        val padTop = 8f * k
        val area = RectF(padX, padTop, w - padX, h - 34f * k)
        if (thumb != null && !thumb.isRecycled && thumb.width > 4 && thumb.height > 4) {
            // fitCenter: mostra o carro inteiro recortado, sem fundo e sem borda retangular
            val srcAspect = thumb.width.toFloat() / thumb.height
            val dstAspect = area.width() / area.height()
            val drawW: Float
            val drawH: Float
            if (srcAspect > dstAspect) {
                drawW = area.width()
                drawH = drawW / srcAspect
            } else {
                drawH = area.height()
                drawW = drawH * srcAspect
            }
            val dx = area.centerX() - drawW / 2f
            val dy = area.centerY() - drawH / 2f + 2f * k
            val dst = RectF(dx, dy, dx + drawW, dy + drawH)
            // sombra suave sob os pneus para assentar o carro no cartão escuro
            val shCx = dst.centerX()
            val shCy = dst.bottom - drawH * .08f
            val shRx = drawW * .44f
            val shRy = maxOf(3f * k, drawH * .14f)
            val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(shCx, shCy, maxOf(shRx, 1f), 0x88000000.toInt(), 0x00000000, Shader.TileMode.CLAMP)
            }
            cv.save()
            cv.scale(1f, shRy / maxOf(shRx, 1f), shCx, shCy)
            cv.drawCircle(shCx, shCy, shRx, sp)
            cv.restore()

            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            cv.drawBitmap(thumb, Rect(0, 0, thumb.width, thumb.height), dst, p)
        } else {
            drawCarFallback(cv, area, k, paintRgb)
        }
        drawLabel(cv, "3D", w, h, k, big = true)
    }

    /** fallback vetorial limpo do hatch EX2 na cor do usuário (caso ainda não haja miniatura capturada) */
    private fun drawCarFallback(cv: Canvas, dst: RectF, k: Float, rgb: FloatArray) {
        val cx = dst.centerX(); val cy = dst.centerY() + 4f * k
        val cw = dst.width() * .86f; val ch = dst.height() * .66f
        val x0 = cx - cw / 2f; val y0 = cy - ch / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // sombra suave sob o carro
        p.color = 0x77000000
        cv.drawOval(RectF(x0 + cw * .06f, y0 + ch * .76f, x0 + cw * .94f, y0 + ch * .98f), p)
        // cor da carroceria (clareada se muito escura para destacar no cartão)
        val r = ((rgb[0].coerceIn(0f, 1f) * .85f + .15f) * 255).toInt()
        val g = ((rgb[1].coerceIn(0f, 1f) * .85f + .15f) * 255).toInt()
        val b = ((rgb[2].coerceIn(0f, 1f) * .85f + .15f) * 255).toInt()
        val body = Path().apply {
            moveTo(x0 + cw * .07f, y0 + ch * .68f)
            quadTo(x0 + cw * .05f, y0 + ch * .44f, x0 + cw * .22f, y0 + ch * .36f)
            lineTo(x0 + cw * .38f, y0 + ch * .14f)
            quadTo(x0 + cw * .56f, y0 + ch * .06f, x0 + cw * .78f, y0 + ch * .14f)
            lineTo(x0 + cw * .92f, y0 + ch * .38f)
            quadTo(x0 + cw * .96f, y0 + ch * .52f, x0 + cw * .94f, y0 + ch * .68f)
            close()
        }
        p.color = Color.rgb(r, g, b)
        cv.drawPath(body, p)
        // vidros escuros
        val glass = Path().apply {
            moveTo(x0 + cw * .28f, y0 + ch * .36f)
            lineTo(x0 + cw * .41f, y0 + ch * .18f)
            quadTo(x0 + cw * .56f, y0 + ch * .13f, x0 + cw * .73f, y0 + ch * .19f)
            lineTo(x0 + cw * .82f, y0 + ch * .36f)
            close()
        }
        p.color = 0xFF1A222C.toInt()
        cv.drawPath(glass, p)
        // farol dianteiro
        p.color = 0xEEFFFFFF.toInt()
        cv.drawOval(RectF(x0 + cw * .09f, y0 + ch * .46f, x0 + cw * .20f, y0 + ch * .54f), p)
        // rodas
        val wr = ch * .19f
        for (wx in floatArrayOf(x0 + cw * .26f, x0 + cw * .76f)) {
            p.color = 0xFF15181E.toInt(); cv.drawCircle(wx, y0 + ch * .73f, wr, p)
            p.color = 0xFFC8CFD8.toInt(); cv.drawCircle(wx, y0 + ch * .73f, wr * .54f, p)
        }
    }
}

/**
 * Serviço ultraleve (sem 3D/Filament) que exibe apenas o botão "3D" no canto da tela inicial
 * enquanto o papel de parede 3D está suspenso (mostrando o plano de fundo real do carro).
 * Esconde-se automaticamente quando qualquer outro app (Waze, CarPlay, YouTube, Ajustes, etc.)
 * está na frente, aparecendo somente na Home da central.
 */
class WallToggleService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var btnView: ToggleBtnView? = null
    private var thumbBmp: Bitmap? = null
    private var homePackages: Set<String> = emptySet()
    private var screenOn = true
    private var screenReceiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> { screenOn = false; main.removeCallbacks(pollHome) }
                Intent.ACTION_SCREEN_ON -> { screenOn = true; main.removeCallbacks(pollHome); main.post(pollHome) }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        homePackages = queryHomePackages()
        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        @Suppress("DEPRECATION")
        screenOn = pm?.isInteractive ?: true
        try {
            registerReceiver(screenReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            })
            screenReceiverRegistered = true
        } catch (_: Throwable) { }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Prefs.bool(this, Prefs.WALL_SUSPENDED, false) || WallpaperSwitch.isActive(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!canDraw(this)) {
            Diag.log("Botão 3D: sem permissão SYSTEM_ALERT_WINDOW")
            stopSelf()
            return START_NOT_STICKY
        }
        showOverlay()
        main.removeCallbacks(pollHome)
        main.post(pollHome)
        return START_STICKY
    }

    private fun showOverlay() {
        if (btnView != null) return
        val wMgr = getSystemService(WINDOW_SERVICE) as? WindowManager ?: return
        wm = wMgr
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wMgr.defaultDisplay.getRealMetrics(dm)
        val sw = dm.widthPixels.toFloat().coerceAtLeast(320f)
        val sh = dm.heightPixels.toFloat().coerceAtLeast(240f)
        val r = WallToggleArt.rect(sw, sh, 0f, sw)
        val bw = r[2].toInt().coerceAtLeast(48)
        val bh = r[3].toInt().coerceAtLeast(40)

        thumbBmp?.recycle()
        thumbBmp = try {
            WallToggleArt.thumbFile(this).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }
        } catch (_: Throwable) { null }
        val hex = CarSpec.paint(Customize.effectivePaint(this)).hex
        val paintRgb = floatArrayOf(((hex shr 16) and 255) / 255f, ((hex shr 8) and 255) / 255f, (hex and 255) / 255f)

        val view = ToggleBtnView(this, sh / TempArt.REF_H, thumbBmp, paintRgb) { onTap3d() }
        val lp = WindowManager.LayoutParams(
            bw, bh,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = r[0].toInt()
            y = r[1].toInt()
        }
        try {
            wMgr.addView(view, lp)
            btnView = view
            Diag.log("Botão 3D na tela inicial exibido (${bw}x${bh} em ${lp.x},${lp.y})")
        } catch (t: Throwable) {
            Diag.log("Botão 3D: erro ao exibir overlay ($t)")
            stopSelf()
        }
    }

    private fun onTap3d() {
        Diag.log("Botão 3D tocado: retomando Live Wallpaper 3D")
        btnView?.visibility = View.GONE
        val msg = WallpaperSwitch.resume3d(this)
        if (msg == null) {
            // sem permissão de plataforma (ex.: emulador): abre seletor do sistema
            try {
                startActivity(WallpaperSwitch.pickerIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (t: Throwable) { Diag.log("Botão 3D: seletor indisponível ($t)") }
        }
        stopSelf()
    }

    private val pollHome: Runnable = object : Runnable {
        override fun run() {
            if (!Prefs.bool(this@WallToggleService, Prefs.WALL_SUSPENDED, false) || WallpaperSwitch.isActive(this@WallToggleService)) {
                stopSelf(); return
            }
            val onHome = isOnHomeScreen()
            btnView?.let { v ->
                val target = if (onHome) View.VISIBLE else View.GONE
                if (v.visibility != target) v.visibility = target
            }
            if (screenOn) main.postDelayed(this, 450L)
        }
    }

    private fun isOnHomeScreen(): Boolean {
        if (App.activityForeground) return false
        val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager ?: return true
        @Suppress("DEPRECATION")
        val topPkg = try { am.getRunningTasks(1)?.firstOrNull()?.topActivity?.packageName } catch (_: Throwable) { null }
        if (topPkg.isNullOrEmpty()) return true
        if (topPkg == packageName) return false
        if (homePackages.isEmpty()) homePackages = queryHomePackages()
        return topPkg in homePackages
    }

    private fun queryHomePackages(): Set<String> = try {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.queryIntentActivities(i, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .filter { it.isNotEmpty() && it != "android" }
            .toSet()
    } catch (_: Throwable) { emptySet() }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        if (screenReceiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Throwable) { }
            screenReceiverRegistered = false
        }
        btnView?.let { v -> try { wm?.removeViewImmediate(v) } catch (_: Throwable) { } }
        btnView = null
        thumbBmp?.recycle()
        thumbBmp = null
        super.onDestroy()
    }

    private class ToggleBtnView(
        ctx: Context,
        private val k: Float,
        private val thumb: Bitmap?,
        private val paintRgb: FloatArray,
        private val onClick: () -> Unit
    ) : View(ctx) {
        private var down = false

        override fun onDraw(canvas: Canvas) {
            WallToggleArt.draw3dCard(canvas, width.toFloat(), height.toFloat(), k, thumb, paintRgb, down)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { down = true; invalidate(); return true }
                MotionEvent.ACTION_UP -> {
                    val inside = event.x in 0f..width.toFloat() && event.y in 0f..height.toFloat()
                    down = false; invalidate()
                    if (inside) onClick()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> { down = false; invalidate(); return true }
            }
            return super.onTouchEvent(event)
        }
    }

    companion object {
        fun canDraw(c: Context): Boolean = try {
            Settings.canDrawOverlays(c)
        } catch (_: Throwable) { false }

        fun permissionIntent(c: Context) = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${c.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun start(c: Context) {
            try { c.applicationContext.startService(Intent(c.applicationContext, WallToggleService::class.java)) }
            catch (t: Throwable) { Diag.log("Botão 3D: não iniciou serviço ($t)") }
        }

        fun stop(c: Context) {
            try { c.applicationContext.stopService(Intent(c.applicationContext, WallToggleService::class.java)) }
            catch (t: Throwable) { }
        }
    }
}
