package br.com.ex2.live3d

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Reinício do 3D: apaga tudo o que fica guardado da placa de vídeo (materiais prontos, luz de
 * reflexo, textura do cenário, cache de shaders do sistema) e reinicia o processo do app — o
 * papel de parede volta sozinho e, se o app estava aberto, ele reabre. É o mesmo efeito de
 * apagar e instalar o app de novo, sem perder os ajustes.
 *
 * Usado pelo botão "Reiniciar o 3D do carro" e pelo vigia automático (Viewport3D confere a
 * imagem do carro depois que a cena é montada: carro tomado de branco/ruído = 3D corrompido).
 */
object Recovery3D {
    private const val LAST_AUTO = "recovery3dLast"
    private const val AUTO_COUNT = "recovery3dCount"
    /** reinícios automáticos: no máximo 1 a cada 20 min e 3 por dia (nunca entra em laço) */
    private const val MIN_GAP_MS = 20 * 60_000L

    fun clearGpuCaches(ctx: Context) {
        val c = ctx.applicationContext
        try { c.cacheDir.listFiles()?.filter { it.isDirectory && it.name.startsWith("mat-v") }?.forEach { it.deleteRecursively() } } catch (_: Throwable) { }
        try { IblBake.forget(c) } catch (_: Throwable) { }
        try { c.filesDir.listFiles()?.filter { it.name.startsWith("noise-v") }?.forEach { it.delete() } } catch (_: Throwable) { }
        // cache de shaders que o Android guarda para o app (a placa de vídeo reaproveita os compilados)
        try { c.cacheDir.listFiles()?.filter { it.isFile && it.name.contains("shaders_cache") }?.forEach { it.delete() } } catch (_: Throwable) { }
        try { c.codeCacheDir.listFiles()?.filter { it.isFile && it.name.contains("shaders_cache") }?.forEach { it.delete() } } catch (_: Throwable) { }
        try { Prefs.get(c).edit().remove("carShownVersion").commit() } catch (_: Throwable) { }
    }

    /**
     * @param reopenApp reabre a tela do app depois (o botão; o vigia só quando o app estava na frente)
     */
    fun restart(ctx: Context, reason: String, reopenApp: Boolean) {
        val c = ctx.applicationContext
        Diag.log("Reinício do 3D ($reason)")
        clearGpuCaches(c)
        // o sistema pode voltar ao papel de parede de fábrica quando o processo cai: o 3D é recolocado
        if (Prefs.bool(c, Prefs.ENABLED, false)) RecoveryJob.schedule(c, 3000, true)
        if (reopenApp) try {
            val i = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            val pi = PendingIntent.getActivity(c, 7301, i, PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).set(AlarmManager.RTC, System.currentTimeMillis() + 1500, pi)
        } catch (t: Throwable) { Diag.log("Reinício do 3D: não agendou a reabertura ($t)") }
        // (o registro grava em lotes a cada ~0,4 s: espera um pouco antes de fechar)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            android.os.Process.killProcess(android.os.Process.myPid())
        }, 900)
    }

    /** vigia achou o carro corrompido: reinicia sozinho (com limite para nunca entrar em laço) */
    fun autoRepair(ctx: Context, detail: String, appInFront: Boolean) {
        val c = ctx.applicationContext
        val sp = Prefs.get(c)
        val now = System.currentTimeMillis()
        val last = sp.getLong(LAST_AUTO, 0L)
        val today = now / 86_400_000L
        val count = if (last / 86_400_000L == today) sp.getInt(AUTO_COUNT, 0) else 0
        if (now - last < MIN_GAP_MS || count >= 3) {
            Diag.log("Vigia do 3D: imagem do carro com defeito ($detail), mas já reiniciou há pouco: não repete")
            return
        }
        sp.edit().putLong(LAST_AUTO, now).putInt(AUTO_COUNT, count + 1).commit()
        restart(c, "vigia: $detail", appInFront)
    }
}
