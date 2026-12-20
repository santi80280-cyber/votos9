package co.santiago.senales60s

import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * V8.5.7 · OPERACIONES MANUALES DE SANTIAGO. Cada toque suyo en Arriba/Abajo de Olymp se anota con lo que el bot
 * decía en ese mismo instante (dirección, lectura, contexto del precio). Al vencer se resuelve por el SALDO de Olymp
 * (el precio leído se congela con la operación abierta) y, si no hay saldo, por el precio (marcado como dudoso).
 * Sirve para comparar: ¿acierta más Santiago o el bot? ¿en qué contextos acierta él y el bot no?
 */
class Manuales {
    class Op(
        val t: Long, val dir: Int, val x0: Double, val vencS: Int, val saldo0: Double,
        val botDir: Int, val botLectura: String, val ext: Double, val pos: Double
    ) {
        var gano: Boolean? = null; var metodo = ""; var x1 = Double.NaN; var botGano: Boolean? = null
    }

    val pendientes = ArrayList<Op>()
    val logs = ConcurrentLinkedQueue<String>()
    var n = 0; private set
    var ganadas = 0; private set
    var coincidio = 0; private set          // el bot decía lo mismo
    var botN = 0; private set
    var botGanadas = 0; private set         // lo que el bot decía en ese instante, medido con el mismo precio

    @Synchronized fun abierta(now: Long): Boolean = pendientes.any { now < it.t + it.vencS * 1000L + 2_000L }

    @Synchronized fun registrar(op: Op) { if (pendientes.none { kotlin.math.abs(it.t - op.t) < 1_500L }) pendientes.add(op) }

    /** [saldo] = último saldo limpio de Olymp; [precioEn] = precio leído en un instante (null si no hay). */
    @Synchronized fun resolver(now: Long, saldo: Double, precioEn: (Long) -> Double?) {
        val it = pendientes.iterator()
        while (it.hasNext()) {
            val o = it.next()
            val fin = o.t + o.vencS * 1000L
            if (now < fin + 4_000L) continue
            val xFin = precioEn(fin)
            o.x1 = xFin ?: Double.NaN
            if (!o.saldo0.isNaN() && !saldo.isNaN() && saldo > o.saldo0 + 0.01) { o.gano = true; o.metodo = "saldo" }
            else if (!o.saldo0.isNaN() && !saldo.isNaN() && saldo < o.saldo0 - 0.01 && now >= fin + 12_000L) { o.gano = false; o.metodo = "saldo" }
            else if (now >= fin + 30_000L) {
                if (xFin != null && xFin != o.x0) { o.gano = (xFin - o.x0) * o.dir > 0; o.metodo = "precio (dudoso)" } else o.metodo = "sin resultado"
            } else continue
            if (xFin != null && xFin != o.x0 && o.botDir != 0) o.botGano = (xFin - o.x0) * o.botDir > 0
            it.remove()
            if (o.gano != null) { n++; if (o.gano == true) ganadas++ }
            if (o.botDir == o.dir) coincidio++
            o.botGano?.let { botN++; if (it) botGanadas++ }
            logs.add(listOf(o.t, if (o.dir > 0) "SUBE" else "BAJA", f(o.x0), o.vencS, f(o.x1),
                o.gano?.let { if (it) "ganó" else "perdió" } ?: "", o.metodo,
                when (o.botDir) { 1 -> "SUBE"; -1 -> "BAJA"; else -> "nada" }, o.botLectura,
                o.botGano?.let { if (it) "ganaba" else "perdía" } ?: "", f(o.ext), f(o.pos),
                if (o.botDir == o.dir) "sí" else "no").joinToString(","))
        }
    }

    fun resumen(): String = if (n == 0) "" else String.format(Locale.US,
        "Tus manuales: %d/%d (%.0f %%) · el bot decía lo mismo en %d · lo que decía el bot en esos instantes: %d/%d",
        ganadas, n, 100.0 * ganadas / n, coincidio, botGanadas, botN)

    private fun f(v: Double) = if (v.isNaN()) "" else String.format(Locale.US, "%.4f", v)

    companion object {
        const val CAB = "epoch_ms,tu_direccion,precio_entrada,venc_s,precio_salida,resultado,metodo,bot_decia,bot_lectura,bot_habria,ext_atr,pos_rango,coincide"
        fun direccionDe(texto: String): Int {
            val t = texto.trim().lowercase(Locale.ROOT)
            return when {
                TapService.UP_LABELS.any { t.startsWith(it.lowercase(Locale.ROOT)) } -> 1
                TapService.DOWN_LABELS.any { t.startsWith(it.lowercase(Locale.ROOT)) } -> -1
                else -> 0
            }
        }
    }
}
