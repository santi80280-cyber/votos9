package co.santiago.senales60s

import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs

/**
 * V8.6 · LIBRETA DE APRENDIZAJE. Una ficha por operación real: qué predijo, por qué, qué pasó, la AUTOPSIA
 * (por qué ganó o perdió) y QUÉ CAMBIÓ en el cerebro después de aprender de ella.
 * El precio leído se congela mientras la operación está abierta, así que la autopsia mira el precio 3 s y 20 s
 * DESPUÉS del cierre (en ATR y en el sentido de la operación).
 */
class Libreta {
    class Ficha(
        val id: String, val t: Long, val dir: Int, val x0: Double, val atr: Double, val ext: Double, val pos: Double,
        val pCerebro: Double, val lectura: String, val ruta: String, val vencS: Int,
        val x: DoubleArray?, val clave: String
    ) {
        var gano: Boolean? = null; var cierreT = 0L; var m3 = Double.NaN; var m20 = Double.NaN
        var autopsia = ""; var cambio = ""; var lista = false
    }

    private val abiertas = HashMap<String, Ficha>()
    private val porCerrar = ArrayList<Ficha>()
    val ultimas = ArrayDeque<Ficha>()
    val logs = ConcurrentLinkedQueue<String>()
    val conteo = HashMap<String, Int>()

    @Synchronized fun abrir(f: Ficha) { abiertas[f.id] = f }

    @Synchronized fun cerrar(id: String, t: Long, gano: Boolean?) {
        val f = abiertas.remove(id) ?: return
        if (gano == null) return
        f.gano = gano; f.cierreT = t; porCerrar.add(f)
    }

    /** Hace la autopsia 20 s después del cierre y deja que el cerebro aprenda de la operación real. */
    @Synchronized fun revisar(now: Long, precioEn: (Long) -> Double?, cerebro: Cerebro?) {
        val it = porCerrar.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (now < f.cierreT + 21_000L) continue
            it.remove()
            val a3 = precioEn(f.cierreT + 3_000L); val a20 = precioEn(f.cierreT + 20_000L)
            if (f.atr > 0 && a3 != null) f.m3 = (a3 - f.x0) * f.dir / f.atr
            if (f.atr > 0 && a20 != null) f.m20 = (a20 - f.x0) * f.dir / f.atr
            f.autopsia = autopsia(f)
            conteo[f.autopsia] = (conteo[f.autopsia] ?: 0) + 1
            if (cerebro != null && f.x != null) {
                val subio = if (f.gano == true) f.dir > 0 else f.dir < 0
                val (antes, despues) = cerebro.aprenderReal(f.clave, f.x, subio)
                fun pd(p: Double) = String.format(Locale.US, "%.0f %% %s", maxOf(p, 1 - p) * 100, if (p >= 0.5) "SUBE" else "BAJA")
                f.cambio = "en este patrón: ${pd(antes)} → ${pd(despues)}"
            }
            f.lista = true
            ultimas.addFirst(f); while (ultimas.size > 30) ultimas.removeLast()
            logs.add(listOf(f.t, f.id, f.ruta, if (f.dir > 0) "SUBE" else "BAJA", f.vencS, n2(f.pCerebro), f.lectura, n2(f.ext), n2(f.pos),
                if (f.gano == true) "ganó" else "perdió", n2(f.m3), n2(f.m20), f.autopsia, f.cambio).joinToString(",") { it.toString().replace(",", ";") })
        }
    }

    fun autopsia(f: Ficha): String {
        val ctxContra = !f.ext.isNaN() && f.ext * f.dir < -1.0
        return if (f.gano == true) when {
            !f.m3.isNaN() && f.m3 < 0.3 -> "ganó por poco"
            !f.m20.isNaN() && f.m20 < 0 -> "ganó y luego se volteó (salió a tiempo)"
            else -> "ganó limpio"
        } else when {
            !f.m3.isNaN() && abs(f.m3) < 0.3 -> "perdió por poco (ruido)"
            !f.m20.isNaN() && f.m20 > 0.2 -> "impulso en contra y volvió a su favor"
            !f.m20.isNaN() && f.m20 < -0.8 -> "cambio de tendencia"
            ctxContra -> "fue contra el contexto"
            else -> "sin ventaja: la lectura no acertó"
        }
    }

    fun lineaUltima(): String = ultimas.firstOrNull()?.let {
        (if (it.gano == true) "✓ " else "✗ ") + (if (it.dir > 0) "SUBE" else "BAJA") + " · " + it.autopsia
    } ?: ""

    fun informe(): String {
        val sb = StringBuilder("# Libreta: últimas operaciones\n")
        if (conteo.isNotEmpty()) sb.append("Autopsias: " + conteo.entries.sortedByDescending { it.value }.joinToString(" · ") { "${it.key} ${it.value}" } + "\n")
        for (f in ultimas.take(12)) sb.append(String.format(Locale.US, "%s %s %s · cerebro %.0f %% · %s · %s%s\n",
            java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(java.util.Date(f.t)), if (f.gano == true) "✓" else "✗", if (f.dir > 0) "SUBE" else "BAJA",
            maxOf(f.pCerebro, 1 - f.pCerebro) * 100, f.lectura, f.autopsia, if (f.cambio.isNotEmpty()) "\n      aprendió: " + f.cambio else ""))
        return sb.toString()
    }

    private fun n2(v: Double) = if (v.isNaN()) "" else String.format(Locale.US, "%.2f", v)

    companion object {
        const val CAB = "epoch_ms,id,ruta,direccion,venc_s,p_cerebro,lectura,ext_atr,pos,resultado,mov_cierre3s_atr,mov_cierre20s_atr,autopsia,cambio_cerebro"
    }
}
