package br.com.ex2.live3d

/** Versões e cores do Geely EX2 (as mesmas do configurador web). */
data class Paint(val id: String, val name: String, val hex: Int, val metal: Float, val rough: Float, val coatRough: Float, val bodyMirrors: Boolean = false)

data class Trim(val id: String, val name: String, val twoTone: Boolean, val wheels: String, val cameras: Boolean, val chrome: Boolean)

object CarSpec {
    val paints = listOf(
        Paint("verde-pistachio", "Verde Pistachio", 0xabbca4, .15f, .40f, .06f, bodyMirrors = true),
        Paint("cinza-street", "Cinza Street", 0x7e8085, .35f, .40f, .05f),
        Paint("branco-horizon", "Branco Horizon", 0xe6e7e7, .05f, .34f, .05f),
        Paint("prata-urban", "Prata Urban", 0xb1b6be, .35f, .38f, .05f),
        Paint("rosa-aurora", "Rosa Aurora", 0xe3c3c0, .15f, .40f, .06f, bodyMirrors = true),
        Paint("bege-nebula", "Bege Nebula", 0xd6cbb8, .15f, .40f, .06f, bodyMirrors = true)
    )
    /** cores extras da seção Tuning (fora do catálogo de fábrica) */
    val tuningPaints = listOf(
        Paint("vermelho-racing", "Vermelho Racing", 0xC8102E, .30f, .30f, .04f),
        Paint("azul-eletrico", "Azul Elétrico", 0x1E5BFF, .40f, .30f, .04f),
        Paint("amarelo-solar", "Amarelo Solar", 0xF2C200, .20f, .32f, .04f),
        Paint("laranja-fogo", "Laranja Fogo", 0xF26A1B, .25f, .32f, .04f),
        Paint("verde-neon", "Verde Neon", 0x39D353, .20f, .32f, .04f),
        Paint("roxo-galaxia", "Roxo Galáxia", 0x5B2A86, .50f, .30f, .04f),
        Paint("azul-tiffany", "Azul Tiffany", 0x7FD1C7, .15f, .36f, .05f),
        Paint("branco-perola", "Branco Pérola", 0xF4F1EA, .25f, .30f, .04f),
        Paint("grafite-fosco", "Grafite Fosco", 0x3A3D42, .20f, .75f, .60f),
        Paint("preto-piano", "Preto Piano", 0x0A0A0C, .10f, .20f, .03f)
    )
    val trims = listOf(
        Trim("pro", "Pro", twoTone = false, wheels = "cover15", cameras = false, chrome = false),
        Trim("max", "Max", twoTone = true, wheels = "alloy16", cameras = true, chrome = true)
    )

    fun paint(id: String?) = paints.firstOrNull { it.id == id } ?: tuningPaints.firstOrNull { it.id == id } ?: custom(id) ?: paints[0]

    /** acabamentos da cor livre do Tuning: (id, nome, metálico, aspereza, aspereza do verniz) */
    val finishes = listOf(
        Triple("brilho", "Brilhante", floatArrayOf(.05f, .30f, .04f)),
        Triple("metal", "Metálica", floatArrayOf(.60f, .30f, .04f)),
        Triple("perola", "Perolizada", floatArrayOf(.35f, .26f, .03f)),
        Triple("fosco", "Fosca", floatArrayOf(.15f, .78f, .65f))
    )
    fun customId(hex: Int, finish: String) = "c:%06X:%s".format(hex and 0xFFFFFF, finish)
    /** cor livre: "c:RRGGBB:acabamento" */
    fun custom(id: String?): Paint? {
        if (id == null || !id.startsWith("c:")) return null
        val p = id.split(':'); if (p.size < 3) return null
        val hex = p[1].toIntOrNull(16) ?: return null
        val f = (finishes.firstOrNull { it.first == p[2] } ?: finishes[0]).third
        return Paint(id, "Cor personalizada", hex, f[0], f[1], f[2])
    }
    fun trim(id: String?) = trims.firstOrNull { it.id == id } ?: trims[0]

    /** padrão Mercosul (só para mostrar com hífen no cartão; a placa aceita qualquer texto) */
    val PLATE = Regex("^[A-Z]{3}[0-9][A-Z][0-9]{2}$")

    /** texto livre da placa: maiúsculas, até 7 caracteres (menos = centralizado na placa) */
    fun cleanPlate(s: String) = s.uppercase().filter { !it.isISOControl() }.trim().take(7)

    /** como a placa aparece no cartão do carro */
    fun plateLabel(p: String) = when {
        p.isEmpty() -> "sem placa"
        PLATE.matches(p) -> p.substring(0, 3) + "-" + p.substring(3)
        else -> p
    }
}

/** Portas e tampas: nomes das animações do car.glb (já com o lado certo do carro). */
object Openings {
    const val FL = "doorFL"; const val FR = "doorFR"; const val RL = "doorRL"; const val RR = "doorRR"
    const val TAILGATE = "tailgate"; const val FRUNK = "frunk"
    val all = listOf(FL, FR, RL, RR, TAILGATE, FRUNK)
}

/** Luzes do carro (vindas do VHAL ou dos botões). signal: 0 nada, 1 esquerda, -1 direita, 2 alerta */
/** farol = farol baixo; alta = farol alto (cada um com o seu feixe) */
data class LightState(val farol: Boolean = false, val drl: Boolean = false, val brake: Boolean = false, val signal: Int = 0,
                      val alta: Boolean = false)
