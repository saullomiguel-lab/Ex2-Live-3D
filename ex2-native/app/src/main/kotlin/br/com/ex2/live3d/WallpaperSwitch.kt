package br.com.ex2.live3d

import android.app.WallpaperManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import java.io.File
import java.io.FileOutputStream

/**
 * Troca o papel de parede sem o seletor do sistema: setWallpaperComponent é @hide e exige
 * SET_WALLPAPER_COMPONENT, que a central concede a apps assinados com a chave de plataforma.
 */
object WallpaperSwitch {
    fun ours(c: Context) = ComponentName(c, Live3DService::class.java)
    fun current(c: Context): String = WallpaperManager.getInstance(c).wallpaperInfo?.component?.flattenToString() ?: ""
    fun isActive(c: Context) = ours(c).flattenToString() == current(c)
    fun hasPermission(c: Context) = c.checkSelfPermission("android.permission.SET_WALLPAPER_COMPONENT") == PackageManager.PERMISSION_GRANTED
    private fun backupFile(c: Context) = File(c.applicationContext.filesDir, "orig_wallpaper.jpg")

    private fun set(c: Context, cn: ComponentName) {
        val r = WallpaperManager::class.java.getMethod("setWallpaperComponent", ComponentName::class.java).invoke(WallpaperManager.getInstance(c), cn)
        if (r == false) throw IllegalStateException("o sistema recusou a troca")
    }

    /** tenta salvar uma cópia do papel de parede estático anterior (para não perder foto personalizada) */
    private fun backupStaticWallpaper(c: Context) {
        try {
            val d = WallpaperManager.getInstance(c).drawable ?: return
            val bmp = if (d is BitmapDrawable && d.bitmap != null && !d.bitmap.isRecycled) {
                d.bitmap
            } else {
                val w = d.intrinsicWidth.coerceIn(64, 1920)
                val h = d.intrinsicHeight.coerceIn(64, 1080)
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
                    val cv = Canvas(b); d.setBounds(0, 0, w, h); d.draw(cv)
                }
            }
            val tmp = File(c.applicationContext.filesDir, "orig_wallpaper.tmp")
            FileOutputStream(tmp).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 92, out) }
            if (d !is BitmapDrawable || d.bitmap !== bmp) bmp.recycle()
            tmp.renameTo(backupFile(c))
        } catch (_: Throwable) { }
    }

    /** restaura o papel de parede de antes do EX2 3D (Live Wallpaper anterior, backup estático ou padrão) */
    private fun restoreOriginalWallpaper(c: Context) {
        val orig = Prefs.str(c, Prefs.ORIGINAL, "")
        val cn = ComponentName.unflattenFromString(orig)
        if (cn != null && cn != ours(c) && hasPermission(c)) {
            set(c, cn)
            return
        }
        val bak = backupFile(c)
        if (orig.isEmpty() && bak.isFile) {
            val bmp = try { BitmapFactory.decodeFile(bak.path) } catch (_: Throwable) { null }
            if (bmp != null) {
                try {
                    WallpaperManager.getInstance(c).setBitmap(bmp)
                    return
                } catch (_: Throwable) {
                } finally {
                    bmp.recycle()
                }
            }
        }
        WallpaperManager.getInstance(c).clear()
    }

    /** @return mensagem; null = falta permissão (quem chama abre o seletor do sistema) */
    fun enable(c: Context): String? {
        val mine = ours(c).flattenToString()
        val cur = current(c)
        val ed = Prefs.get(c).edit()
        if (mine != cur) {
            ed.putString(Prefs.ORIGINAL, cur)
            if (cur.isEmpty()) backupStaticWallpaper(c)
        }
        ed.putBoolean(Prefs.ENABLED, true)
            .putBoolean(Prefs.WALL_SUSPENDED, false)
            .commit()
        WallToggleService.stop(c)
        if (!hasPermission(c)) return null
        return try {
            if (mine != cur) set(c, ours(c))
            Diag.log("Papel de parede ativado (antes: ${cur.ifEmpty { "estático" }})")
            if (isActive(c)) "Papel de parede 3D ativado." else "O sistema não confirmou a troca."
        } catch (e: Exception) {
            Diag.log("Ativação falhou: $e"); "Não foi possível ativar: ${e.javaClass.simpleName}"
        }
    }

    fun restore(c: Context): String {
        Prefs.get(c).edit()
            .putBoolean(Prefs.ENABLED, false)
            .putBoolean(Prefs.WALL_SUSPENDED, false)
            .commit()
        RecoveryJob.cancel(c)
        WallToggleService.stop(c)
        val orig = Prefs.str(c, Prefs.ORIGINAL, "")
        return try {
            restoreOriginalWallpaper(c)
            Diag.log("Papel de parede original restaurado: ${orig.ifEmpty { "padrão do sistema" }}")
            "Papel de parede original restaurado."
        } catch (e: Exception) {
            Diag.log("Restauração falhou: $e"); "Não foi possível restaurar: ${e.javaClass.simpleName}"
        }
    }

    /** Botão "3D" no canto da tela inicial: desliga o botão flutuante e volta ao Live Wallpaper 3D. */
    fun resume3d(c: Context): String? {
        Prefs.get(c).edit().putBoolean(Prefs.WALL_SUSPENDED, false).commit()
        WallToggleService.stop(c)
        return enable(c)
    }

    /**
     * Antes de instalar uma atualização: tira o papel de parede 3D da tela (volta o original), para o
     * sistema não trocar o app por baixo do papel de parede aberto (ficava com a cena quebrada / carro
     * preto onde estava o papel de parede). A escolha do usuário (ENABLED) continua: depois da
     * atualização o BootReceiver recoloca. @return true se tirou
     */
    fun parkForUpdate(c: Context): Boolean {
        if (!isActive(c) || !hasPermission(c)) return false
        return try {
            restoreOriginalWallpaper(c)
            Prefs.get(c).edit().putBoolean(Prefs.UPD_PARKED, true).commit()
            Diag.log("Atualização: papel de parede 3D desligado antes de instalar")
            true
        } catch (e: Exception) { Diag.log("Atualização: não deu para desligar o papel de parede: $e"); false }
    }

    /** atualização terminou (ou falhou): recoloca o papel de parede 3D se ele foi tirado para ela */
    fun unpark(c: Context) {
        if (!Prefs.bool(c, Prefs.UPD_PARKED, false)) return
        Prefs.get(c).edit().putBoolean(Prefs.UPD_PARKED, false).apply()
        if (!Prefs.bool(c, Prefs.ENABLED, false) || Prefs.bool(c, Prefs.WALL_SUSPENDED, false) || !hasPermission(c) || isActive(c)) return
        try { set(c, ours(c)); Diag.log("Atualização: papel de parede 3D recolocado") } catch (e: Exception) { Diag.log("Atualização: recolocar falhou: $e") }
    }

    fun pickerIntent(c: Context) = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
        .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, ours(c))

    /** reaplica depois do boot ou quando a central voltou sozinha ao anterior; respeita escolha do usuário */
    fun ensure(c: Context): Boolean {
        if (!Prefs.bool(c, Prefs.ENABLED, false)) return true
        if (Prefs.bool(c, Prefs.WALL_SUSPENDED, false)) {
            WallToggleService.start(c)
            return true
        }
        if (!hasPermission(c)) return true
        val cur = current(c)
        if (ours(c).flattenToString() == cur) return true
        if (Prefs.bool(c, Prefs.UPD_PARKED, false)) { unpark(c); return isActive(c) }
        if (cur.isNotEmpty() && cur != Prefs.str(c, Prefs.ORIGINAL, "")) {
            Diag.log("Recuperação: usuário escolheu $cur, não reaplica"); return true
        }
        try { set(c, ours(c)); Diag.log("Recuperação: papel de parede 3D reaplicado") } catch (e: Exception) { Diag.log("Recuperação falhou: $e") }
        return isActive(c)
    }
}

/** Depois do boot a central pode voltar ao papel de parede de fábrica: tenta reaplicar algumas vezes. */
class RecoveryJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val n = Prefs.int(this, Prefs.ATTEMPTS, 0) + 1
        Prefs.get(this).edit().putInt(Prefs.ATTEMPTS, n).apply()
        val ok = WallpaperSwitch.ensure(this)
        Diag.log("Recuperação tentativa $n: ${if (ok) "ok" else "ainda não"}")
        if (!ok && n < 8) schedule(this, 10000, false)
        return false
    }

    override fun onStopJob(params: JobParameters?) = false

    companion object {
        private const val JOB_ID = 3401
        fun schedule(c: Context, delayMs: Long, reset: Boolean) {
            if (reset) Prefs.get(c).edit().putInt(Prefs.ATTEMPTS, 0).apply()
            (c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler)?.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(c, RecoveryJob::class.java))
                    .setMinimumLatency(delayMs).setOverrideDeadline(delayMs + 5000).build()
            )
        }
        fun cancel(c: Context) { (c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler)?.cancel(JOB_ID) }
    }
}

/** BOOT_COMPLETED e atualização do app: reabre após atualizar e agenda a reaplicação do papel de parede. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val reopen = Prefs.bool(c, Prefs.UPD_REOPEN, false)
            if (reopen) {
                Prefs.get(c).edit().putBoolean(Prefs.UPD_REOPEN, false).commit()
                Diag.log("Atualização concluída: reabrindo EX2 Live 3D automaticamente")
                try {
                    c.startActivity(
                        Intent(c, MainActivity::class.java).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                    )
                } catch (t: Throwable) {
                    Diag.log("Reabrir app após atualização falhou: $t")
                }
            } else {
                // atualização instalada fora do fluxo interno: deixa os materiais prontos em segundo plano
                val pending = goAsync()
                Thread({
                    try { Materials.prepareAll(c.applicationContext) }
                    catch (t: Throwable) { Diag.log("Pré-compilação falhou: $t") }
                    finally { pending.finish() }
                }, "ex2-prewarm").start()
            }
        }
        if (!Prefs.bool(c, Prefs.ENABLED, false)) return
        Diag.log("Boot/atualização: ${intent.action}")
        if (Prefs.bool(c, Prefs.WALL_SUSPENDED, false)) {
            Diag.log("Boot/atualização: 3D suspenso pelo usuário, exibindo botão 3D")
            WallToggleService.start(c)
            return
        }
        // atualização com o papel de parede tirado antes: volta logo (a versão nova já está instalada)
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && Prefs.bool(c, Prefs.UPD_PARKED, false)) {
            RecoveryJob.schedule(c, 1500, true); return
        }
        RecoveryJob.schedule(c, 4000, true)
    }
}
