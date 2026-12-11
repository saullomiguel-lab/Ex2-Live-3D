package br.com.ex2.sonda

import android.content.ComponentName
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.view.Surface

/**
 * Contratos dos serviços "exfeature" do espelhamento da central (fabricante njda), tirados do dump
 * da IHU629G (system/app/AppleCarplay, AndroidAuto e ConnAdaptor, 11/2026). Não há AIDL público:
 * as chamadas são montadas à mão no Parcel, na mesma ordem que o AIDL gerado usa.
 *
 * Os números de transação vieram das constantes TRANSACTION_* do ConnAdaptor (o cliente oficial);
 * as listas de métodos batem com as dos próprios apps de CarPlay e Android Auto.
 */
class Projection(
    val nome: String,
    val pacote: String,
    val acao: String,
    val classeServico: String,
    val descManager: String,
    val descRota: String,
    val codRegistrarRota: Int,
    val codPrincipalLiga: Int,
    val codPrincipalSolta: Int,
    val codClusterLiga: Int,
    val codClusterSolta: Int,
    val codAuxLiga: Int,
    val codAuxSolta: Int,
    /** código da transação → nome e assinatura dos parâmetros (ver [Leitor]) */
    val chamadasRota: Map<Int, Pair<String, String>>,
) {
    fun intent(): Intent = Intent(acao).setComponent(ComponentName(pacote, classeServico))

    companion object {
        val CARPLAY = Projection(
            nome = "CarPlay",
            pacote = "com.njda.carplay",
            acao = "carplay.exfeature.service",
            classeServico = "com.njda.carplay.platform.adapter.exfeature.ExFeatureService",
            descManager = "com.njda.carplay.exfeature.IExFeatureManager",
            descRota = "com.njda.carplay.exfeature.IExRouteGuidance",
            codRegistrarRota = 3, codPrincipalLiga = 16, codPrincipalSolta = 17, codClusterLiga = 18, codClusterSolta = 19, codAuxLiga = 20, codAuxSolta = 21,
            chamadasRota = mapOf(
                1 to ("onRouteGuidanceUpdate" to "IISSJJISIISIAIZIIZSZ"),
                2 to ("onManeuverInformationUpdate" to "ISISISIIIIIIS"),
                3 to ("onLaneInformationUpdate" to "IILS"),
            ),
        )
        val AAUTO = Projection(
            nome = "Android Auto",
            pacote = "com.njda.aauto",
            acao = "aauto.exfeature.service",
            classeServico = "com.njda.aauto.platform.adapter.exfeature.ExFeatureService",
            descManager = "com.njda.aauto.exfeature.IExFeatureManager",
            descRota = "com.njda.aauto.exfeature.IExRouteGuidance",
            codRegistrarRota = 2, codPrincipalLiga = 3, codPrincipalSolta = 4, codClusterLiga = 5, codClusterSolta = 6, codAuxLiga = 7, codAuxSolta = 8,
            chamadasRota = mapOf(
                1 to ("notifyStartClusterNavigation" to ""),
                2 to ("notifyClusterActivityNewIntent" to "N"),
                3 to ("notifyNavigationStatus" to "B"),
                4 to ("notifyNavigationDestination" to "S"),
                5 to ("notifyNavigationStep" to "SSBII"),
                6 to ("notifyLaneInformation" to "IIBZ"),
                7 to ("notifyManeuverDistance" to "SSBJ"),
                8 to ("notifyDestinationDistance" to "SBJS"),
            ),
        )
    }
}

/**
 * Os três vídeos que o app de espelhamento decodifica. PRINCIPAL é a tela do CarPlay/AA na central:
 * enquanto a sonda está com ela, a tela do carro fica sem imagem.
 */
enum class Canal(val nome: String) { PRINCIPAL("principal"), CLUSTER("cluster"), AUXILIAR("auxiliar") }

/** Chamadas ao IExFeatureManager do app de espelhamento (o lado "servidor"). */
class Manager(val p: Projection, val binder: IBinder) {

    fun registrarRota(ouvinte: IBinder) = chamar(p.codRegistrarRota) { it.writeStrongBinder(ouvinte) }

    fun ligarSurface(c: Canal, s: Surface, w: Int, h: Int) = chamar(when (c) {
        Canal.PRINCIPAL -> p.codPrincipalLiga; Canal.CLUSTER -> p.codClusterLiga; Canal.AUXILIAR -> p.codAuxLiga
    }) { it.writeInt(1); s.writeToParcel(it, 0); it.writeInt(w); it.writeInt(h) }

    fun soltarSurface(c: Canal) = chamar(when (c) {
        Canal.PRINCIPAL -> p.codPrincipalSolta; Canal.CLUSTER -> p.codClusterSolta; Canal.AUXILIAR -> p.codAuxSolta
    }) {}

    /** Devolve null se deu certo, ou a descrição do erro (SecurityException etc.). */
    private fun chamar(codigo: Int, escrever: (Parcel) -> Unit): String? {
        val d = Parcel.obtain(); val r = Parcel.obtain()
        return try {
            d.writeInterfaceToken(p.descManager)
            escrever(d)
            if (!binder.transact(codigo, d, r, 0)) "transação $codigo recusada (código desconhecido)"
            else { r.readException(); null }
        } catch (t: Throwable) {
            "${t.javaClass.simpleName}: ${t.message}"
        } finally { d.recycle(); r.recycle() }
    }
}

/**
 * Ouvinte de manobras (implementa IExRouteGuidance à mão). Cada chamada vira uma linha legível;
 * se a leitura falhar (assinatura diferente do esperado), guarda os bytes crus.
 */
class OuvinteRota(val p: Projection, val saida: (String, ByteArray?) -> Unit) : Binder() {

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == INTERFACE_TRANSACTION) { reply?.writeString(p.descRota); return true }
        val inicio = data.dataPosition()
        val (nome, sig) = p.chamadasRota[code] ?: ("transação $code (desconhecida)" to "")
        var imagem: ByteArray? = null
        val texto = try {
            data.enforceInterface(p.descRota)
            val vals = Leitor.ler(data, sig) { imagem = it }
            "$nome(${vals.joinToString(", ")})" +
                (if (data.dataAvail() > 0) "  [+${data.dataAvail()} bytes não lidos]" else "")
        } catch (t: Throwable) {
            data.setDataPosition(inicio)
            "$nome: erro ao ler (${t.javaClass.simpleName}: ${t.message}); bytes: ${Leitor.hex(data)}"
        }
        saida("${p.nome} ▸ $texto", imagem)
        reply?.writeNoException()
        return true
    }
}

object Leitor {
    /**
     * Assinatura: I int, J long, B byte, Z boolean, S String, A byte[], L List (writeList),
     * N Intent (com o int de "não nulo" antes, como o AIDL escreve).
     */
    fun ler(d: Parcel, sig: String, imagem: (ByteArray) -> Unit): List<String> = sig.map { c ->
        when (c) {
            'I' -> d.readInt().toString()
            'J' -> d.readLong().toString()
            'B' -> d.readByte().toString()
            'Z' -> (d.readInt() != 0).toString()
            'S' -> d.readString()?.let { "\"$it\"" } ?: "null"
            'A' -> d.createByteArray()?.let { if (it.isNotEmpty()) imagem(it); "byte[${it.size}]" } ?: "null"
            'L' -> d.readArrayList(Leitor::class.java.classLoader)?.toString() ?: "null"
            'N' -> if (d.readInt() != 0) Intent.CREATOR.createFromParcel(d).let { i ->
                "$i extras=" + (i.extras?.let { b -> b.keySet().joinToString { k -> "$k=${b.get(k)}" } } ?: "{}")
            } else "null"
            else -> "?"
        }
    }

    fun hex(d: Parcel): String = try {
        val b = d.marshall()
        b.take(512).joinToString("") { "%02x".format(it) } + if (b.size > 512) "… (${b.size} bytes)" else ""
    } catch (t: Throwable) { "(não deu para copiar: ${t.message})" }
}
