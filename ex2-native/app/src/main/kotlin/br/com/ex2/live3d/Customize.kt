package br.com.ex2.live3d

import android.content.Context

/**
 * Gerenciador das opções de personalização da Oficina Maluca:
 * - Plotagens da lataria (hoje só a pintura original)
 * - Acessórios de teto e exterior: Escada no teto, Giroflex, etc.
 */
object Customize {
    const val PREF_WRAP = "custom_wrap"
    const val PREF_LADDER = "custom_ladder"
    const val PREF_SURF = "custom_surf"
    const val PREF_BIKE = "custom_bike"

    // Temas de plotagem disponíveis
    const val WRAP_NONE = "none"

    data class WrapInfo(val id: String, val name: String, val desc: String, val colorHex: Int)

    val wraps = listOf(
        WrapInfo(WRAP_NONE, "Original de Fábrica", "Cores e verniz padrão do Geely EX2", 0xabbca4)
    )

    fun currentWrap(ctx: Context): String =
        Prefs.str(ctx, PREF_WRAP, WRAP_NONE).takeIf { id -> wraps.any { it.id == id } } ?: WRAP_NONE

    fun setWrap(ctx: Context, wrapId: String) {
        Prefs.get(ctx).edit().putString(PREF_WRAP, wrapId).apply()
    }

    /** acessórios de teto: só cabe um por vez (ligar um desliga os outros) */
    private val ROOF = listOf(PREF_LADDER, PREF_SURF, PREF_BIKE)

    private fun setRoof(ctx: Context, key: String, on: Boolean) {
        val ed = Prefs.get(ctx).edit().putBoolean(key, on)
        if (on) for (k in ROOF) if (k != key) ed.putBoolean(k, false)
        ed.apply()
    }

    fun hasLadder(ctx: Context): Boolean =
        Prefs.bool(ctx, PREF_LADDER, false)

    fun setLadder(ctx: Context, on: Boolean) = setRoof(ctx, PREF_LADDER, on)

    fun hasSurf(ctx: Context): Boolean =
        Prefs.bool(ctx, PREF_SURF, false)

    fun setSurf(ctx: Context, on: Boolean) = setRoof(ctx, PREF_SURF, on)

    /** bicicleta BMX com rack de calha próprio */
    fun hasBike(ctx: Context): Boolean =
        Prefs.bool(ctx, PREF_BIKE, false)

    fun setBike(ctx: Context, on: Boolean) = setRoof(ctx, PREF_BIKE, on)

    /* ---------------- Tuning ---------------- */
    const val PREF_RIM = "tune_rim"
    const val PREF_RIM_BLACK = "tune_rim_black"
    const val PREF_LED = "tune_led"
    const val PREF_LED_COLOR = "tune_led_color"
    const val PREF_LED_POWER = "tune_led_power"
    const val PREF_DROP = "tune_drop"
    const val RIM_STOCK = "stock"

    /** aros do wheels.glb (Rim_<id>); todos com o mesmo pneu, disco e pinça */
    data class RimInfo(val id: String, val name: String)
    val rims = listOf(
        RimInfo(RIM_STOCK, "Original"),
        RimInfo("TE37", "6 raios forjada"),
        RimInfo("WRX", "5 raios racing"),
        RimInfo("RX7", "Estrela 5 raios"),
        RimInfo("Golf", "6 raios esportiva"),
        RimInfo("S15", "7 raios clássica"),
        RimInfo("R34", "Colmeia"),
        RimInfo("R32", "16 raios turbo"),
        RimInfo("GTI", "Turbina"),
        RimInfo("Ioniq", "Aero split"),
        RimInfo("GolfR", "Raios cruzados")
    )
    val ledColors = listOf(0x00E5FF, 0x2962FF, 0xAA00FF, 0xFF2D95, 0xFF1744, 0xFF9100, 0xFFEA00, 0x00E676, 0xFFFFFF)

    fun rim(ctx: Context): String = Prefs.str(ctx, PREF_RIM, RIM_STOCK).takeIf { id -> rims.any { it.id == id } } ?: RIM_STOCK
    fun setRim(ctx: Context, id: String) { Prefs.get(ctx).edit().putString(PREF_RIM, id).apply() }
    fun rimBlack(ctx: Context): Boolean = Prefs.bool(ctx, PREF_RIM_BLACK, false)
    fun setRimBlack(ctx: Context, on: Boolean) { Prefs.get(ctx).edit().putBoolean(PREF_RIM_BLACK, on).apply() }
    fun hasLed(ctx: Context): Boolean = Prefs.bool(ctx, PREF_LED, false)
    fun setLed(ctx: Context, on: Boolean) { Prefs.get(ctx).edit().putBoolean(PREF_LED, on).apply() }
    fun ledColor(ctx: Context): Int = Prefs.get(ctx).getInt(PREF_LED_COLOR, ledColors[0])
    fun setLedColor(ctx: Context, c: Int) { Prefs.get(ctx).edit().putInt(PREF_LED_COLOR, c).apply() }
    /** intensidade do LED embaixo do carro: 0.10 (suave) .. 1.0 (máximo); padrão 0.60 */
    fun ledPower(ctx: Context): Float = Prefs.get(ctx).getFloat(PREF_LED_POWER, .60f).coerceIn(.10f, 1f)
    fun setLedPower(ctx: Context, f: Float) { Prefs.get(ctx).edit().putFloat(PREF_LED_POWER, f.coerceIn(.10f, 1f)).apply() }
    /** 0 = altura de fábrica … 1 = carro no chão */
    fun drop(ctx: Context): Float = Prefs.get(ctx).getFloat(PREF_DROP, 0f).coerceIn(0f, 1f)
    fun setDrop(ctx: Context, f: Float) { Prefs.get(ctx).edit().putFloat(PREF_DROP, f.coerceIn(0f, 1f)).apply() }

    /** chave geral: desligado, o carro volta ao de fábrica (rodas, LED, altura e cor), mas as escolhas ficam guardadas */
    const val PREF_TUNE_ON = "tune_on"
    fun tuneOn(ctx: Context): Boolean = Prefs.bool(ctx, PREF_TUNE_ON, true)
    fun setTuneOn(ctx: Context, on: Boolean) { Prefs.get(ctx).edit().putBoolean(PREF_TUNE_ON, on).apply() }

    /** cor do aro */
    const val PREF_RIM_COLOR = "tune_rim_color"
    data class RimColor(val id: String, val name: String, val hex: Int)
    val rimColors = listOf(
        RimColor("preto", "Preto", 0x111214), RimColor("grafite", "Grafite", 0x45484D),
        RimColor("prata", "Prata", 0xC9CDD2), RimColor("bronze", "Bronze", 0x8A6A3B), RimColor("branco", "Branco", 0xEDEDED)
    )
    fun rimColor(ctx: Context): String = Prefs.str(ctx, PREF_RIM_COLOR, "").takeIf { id -> rimColors.any { it.id == id } }
        ?: if (rimBlack(ctx)) "preto" else "prata"
    fun setRimColor(ctx: Context, id: String) { Prefs.get(ctx).edit().putString(PREF_RIM_COLOR, id).apply() }

    /**
     * cor do carro escolhida no Tuning (vale por cima da cor de fábrica enquanto o Tuning está ligado).
     * "" = cor de fábrica; id de CarSpec.tuningPaints; ou "c:RRGGBB:acabamento" (cor livre).
     */
    const val PREF_TUNE_PAINT = "tune_paint"
    fun tunePaint(ctx: Context): String = Prefs.str(ctx, PREF_TUNE_PAINT, "")
    fun setTunePaint(ctx: Context, id: String) { Prefs.get(ctx).edit().putString(PREF_TUNE_PAINT, id).apply() }
    /** a cor que o carro mostra de verdade */
    fun effectivePaint(ctx: Context): String {
        // versão anterior gravava a cor do Tuning no lugar da de fábrica: passa para o Tuning
        val raw = Prefs.str(ctx, Prefs.PAINT, "")
        if (CarSpec.tuningPaints.any { it.id == raw }) {
            Prefs.get(ctx).edit().putString(PREF_TUNE_PAINT, raw).putString(Prefs.PAINT, CarSpec.paints[0].id).commit()
        }
        val t = tunePaint(ctx)
        return if (tuneOn(ctx) && t.isNotEmpty()) t else Prefs.str(ctx, Prefs.PAINT, CarSpec.paints[0].id)
    }

    /** cores livres memorizadas pelo usuário ("c:RRGGBB:acabamento"), a mais nova primeiro */
    const val PREF_SAVED_PAINTS = "tune_saved_paints"
    const val MAX_SAVED = 12
    fun savedPaints(ctx: Context): List<String> = Prefs.str(ctx, PREF_SAVED_PAINTS, "").split(';').filter { it.startsWith("c:") }
    fun savePaint(ctx: Context, id: String) {
        val l = (listOf(id) + savedPaints(ctx).filter { it != id }).take(MAX_SAVED)
        Prefs.get(ctx).edit().putString(PREF_SAVED_PAINTS, l.joinToString(";")).apply()
    }
    fun forgetPaint(ctx: Context, id: String) {
        Prefs.get(ctx).edit().putString(PREF_SAVED_PAINTS, savedPaints(ctx).filter { it != id }.joinToString(";")).apply()
    }

    /* ---- cores dos acessórios de teto: "orig" (a de fábrica do acessório), "car" (a do carro) ou "#RRGGBB" ---- */
    const val PREF_LADDER_COLOR = "ladder_color"
    const val PREF_SURF_COLOR = "surf_color"
    const val PREF_BIKE_COLOR = "bike_color"
    val accColors = listOf(0x111214, 0xF2F2F2, 0xB8BCC2, 0xD7261E, 0x1E5BFF, 0xF2C200, 0xF26A1B, 0x39D353, 0xFF2D95)
    fun accColor(ctx: Context, key: String): String =
        Prefs.str(ctx, key, if (key == PREF_BIKE_COLOR) "car" else "orig")
    fun setAccColor(ctx: Context, key: String, v: String) { Prefs.get(ctx).edit().putString(key, v).apply() }
}
