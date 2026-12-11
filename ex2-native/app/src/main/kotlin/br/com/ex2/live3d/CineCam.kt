package br.com.ex2.live3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sin

/**
 * Câmeras do papel de parede com o carro andando (o carro fica parado no meio da cena; quem anda é a estrada):
 *  - Dinâmica: por trás, como nos jogos de corrida; se afasta com a velocidade, gira na curva,
 *    aproxima na freada, vai para o lado da seta e para a frente na ré;
 *  - Cinema: troca de tomada sozinha (lateral, roda, rasante, traseira, drone, órbita, de frente);
 *    freada, seta e curva fechada chamam a tomada que mostra aquilo.
 * Estilo suave: deslizes longos e tomadas compridas; divertido: cortes secos, tomadas curtas, tremida na velocidade.
 * Esquerda do carro = +x, frente = +z.
 */
class CineCam {
    class Out { var pose: Orbit.Pose = Orbit.WALLPAPER_DRIVE; var ease = 2f; var snap = false }
    private val out = Out()

    // sinais filtrados
    private var spd = 0f; private var lastAbs = 0f; private var decel = 0f; private var brakeK = 0f
    private var lastSignal = 0; private var lastBrake = false
    private var clock = 0f

    // cinema
    private var shot = -1; private var side = 1f; private var age = 0f; private var len = 10f
    private var eventCool = 0f
    private var cutNext = false
    private val rnd = java.util.Random()

    /** carro começou a andar (ou trocou o modo): tomada nova */
    fun reset() { shot = -1; age = 0f; eventCool = 0f; decel = 0f; brakeK = 0f }

    fun step(mode: String, lively: Boolean, dt: Float, speedMs: Float, steerDeg: Float, signal: Int, brakeLight: Boolean): Out {
        clock += dt
        val a = 1f - exp(-dt * 4f)
        spd += (speedMs - spd) * a
        val absNow = abs(spd)
        if (dt > 0f) decel += (((lastAbs - absNow) / dt).coerceIn(-10f, 10f) - decel) * (1f - exp(-dt * 3f))
        lastAbs = absNow
        val braking = brakeLight || decel > 1.6f
        brakeK += ((if (braking) 1f else 0f) - brakeK) * (1f - exp(-dt * 2.5f))
        out.snap = false
        if (mode == "cinema") cinema(lively, dt, steerDeg, signal, braking) else dynamic(lively, steerDeg, signal)
        lastSignal = signal; lastBrake = braking
        return out
    }

    /* ---------------- Dinâmica ---------------- */

    private val yaw0 = Orbit.WALLPAPER_DRIVE.yaw     // por trás na diagonal, lado esquerdo

    private fun dynamic(lively: Boolean, steerDeg: Float, signal: Int) {
        val amp = if (lively) 1.45f else 1f
        val kmh = abs(spd) * 3.6f
        val sp = (kmh / 100f).coerceIn(0f, 1f)
        if (spd < -.4f) {   // ré: pela frente, vendo o carro vir para trás
            out.pose = Orbit.WALLPAPER; out.ease = if (lively) 2.2f else 1.2f; return
        }
        // seta: vai para o lado dela (direita = a diagonal espelhada)
        var yaw = when (signal) { 1 -> yaw0 - .28f; -1 -> (2 * PI).toFloat() - yaw0 + .10f; else -> yaw0 }
        // curva: a câmera fica um pouco para trás do giro do carro (vê o lado de fora)
        yaw -= (steerDeg * .022f * (.4f + .6f * sp) * amp).coerceIn(-.55f, .55f)
        val dist = 7.4f + 1.3f * sp * amp - 1.2f * brakeK * amp
        val pitch = .055f + .06f * (1f - sp) + .05f * brakeK
        var ty = 1.05f - .12f * brakeK
        // divertida: tremida leve na velocidade (sensação de asfalto)
        if (lively && sp > .3f) ty += (sin(clock * 21f) * .006f + sin(clock * 13.3f) * .005f) * sp
        out.pose = Orbit.Pose(yaw, pitch, dist.coerceIn(5.4f, 10.8f), 0f, ty, -.05f - .25f * brakeK)
        out.ease = if (lively) 2.8f else 1.5f
    }

    /* ---------------- Cinema ---------------- */

    private class Shot(val name: String, val eyeA: FloatArray, val tgtA: FloatArray, val eyeB: FloatArray, val tgtB: FloatArray)

    private fun S(n: String, ea: FloatArray, ta: FloatArray, eb: FloatArray, tb: FloatArray) = Shot(n, ea, ta, eb, tb)
    private fun f(vararg v: Float) = v

    private val shots = listOf(
        // lateral baixa acompanhando o carro (travelling de trás para a frente do carro)
        S("lateral", f(6.0f, .80f, -2.6f), f(0f, .62f, -.5f), f(6.0f, .80f, 2.8f), f(0f, .62f, .7f)),
        // close na roda dianteira girando
        S("roda", f(2.9f, .50f, 3.1f), f(.80f, .40f, 1.35f), f(2.5f, .46f, 2.3f), f(.80f, .38f, 1.30f)),
        // 3/4 de frente rasante, aproximando
        S("rasante", f(4.2f, .55f, 5.6f), f(0f, .50f, .4f), f(2.6f, .48f, 5.0f), f(0f, .46f, .5f)),
        // traseira baixa cruzando (luz de freio)
        S("traseira", f(2.6f, .62f, -5.8f), f(0f, .55f, -.5f), f(-2.6f, .62f, -5.6f), f(0f, .55f, -.5f)),
        // drone: sobe de trás até quase em cima
        S("drone", f(1.6f, 4.2f, -5.6f), f(0f, .45f, -.2f), f(.8f, 8.2f, -1.8f), f(0f, .40f, .3f)),
        // de frente: o carro "vem" na direção da câmera
        S("frente", f(.6f, .70f, 8.6f), f(0f, .58f, .3f), f(.3f, .62f, 6.0f), f(0f, .55f, .3f)),
        // órbita lenta da diagonal de trás até a lateral (feita em ângulo, não em linha reta)
        S("orbita", f(0f), f(0f), f(0f), f(0f))
    )
    private val ORBITA = shots.indexOfFirst { it.name == "orbita" }
    private fun idx(n: String) = shots.indexOfFirst { it.name == n }

    private fun cinema(lively: Boolean, dt: Float, steerDeg: Float, signal: Int, braking: Boolean) {
        // parado no semáforo: a tomada congela (nada é redesenhado à toa)
        val rolling = abs(spd) > .8f
        if (rolling) { age += dt; eventCool -= dt }
        // eventos do carro chamam a tomada que mostra aquilo
        var want = -1; var wantSide = side
        if (shot >= 0 && eventCool <= 0f && age > 1.5f) {
            if (braking && !lastBrake && shots[shot].name != "traseira") want = idx("traseira")
            else if (signal != lastSignal && (signal == 1 || signal == -1)) { want = idx("lateral"); wantSide = signal.toFloat() }
            else if (abs(steerDeg) > 12f && rolling && shots[shot].name != "roda") { want = idx("roda"); wantSide = sign(steerDeg) }
        }
        if (want >= 0) start(want, wantSide, lively, event = true)
        else if (shot < 0 || age >= len) {
            var n: Int
            do { n = rnd.nextInt(shots.size) } while (n == shot)
            start(n, if (rnd.nextBoolean()) 1f else -1f, lively, event = false)
        }
        val u = (age / len).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
        val s = shots[shot]
        out.pose = if (shot == ORBITA) {
            val yA = Orbit.WALLPAPER_DRIVE.yaw; val yB = (PI / 2).toFloat() - .1f
            val y = yA + (yB - yA) * u
            Orbit.Pose(if (side > 0) y else (2 * PI).toFloat() - y, .10f + .08f * u, 7.4f - .8f * u, 0f, .80f, .1f)
        } else {
            val e = FloatArray(3) { s.eyeA[it] + (s.eyeB[it] - s.eyeA[it]) * u }
            val t = FloatArray(3) { s.tgtA[it] + (s.tgtB[it] - s.tgtA[it]) * u }
            e[0] *= side; t[0] *= side
            Orbit.Pose.from(e, t)
        }
        if (cutNext) { out.snap = true; cutNext = false; out.ease = 5f }
        else out.ease = if (lively) 4f else if (age < 3f) 1.1f else 2.2f   // suave: desliza ~3 s até a tomada nova
    }

    private fun start(n: Int, s: Float, lively: Boolean, event: Boolean) {
        val first = shot < 0
        shot = n; side = s; age = 0f
        len = if (lively) 5f + rnd.nextFloat() * 3f else 9f + rnd.nextFloat() * 4f
        if (shots[n].name == "drone" || shots[n].name == "orbita") len += 2f
        eventCool = if (event) 4f else 0f
        // divertida: quase sempre corte seco (como TV); suave: sempre deslizando
        cutNext = lively && !first && rnd.nextFloat() < .75f
    }
}
