package co.santiago.senales60s

import java.util.Locale

/**
 * V7.2 · AUTOAPRENDIZAJE DESDE EL HISTORIAL DE LA PROPIA APP.
 * La app lee su propio historial (historial.csv) y pasa a la memoria V7 los resultados de las versiones anteriores,
 * por activo, estrategia, régimen, vela y vencimiento. Así no hay que enviar archivos ni compilar otra versión para que
 * aproveche lo vivido: lo hace sola al encender (una vez por cada operación, nunca dos veces).
 *  - operación tocada y con resultado del saldo de Olymp → memoria REAL (verificada);
 *  - lo demás con resultado por precio → memoria SIM (no cuenta como efectividad real).
 * Las filas de V7 no se importan: V7 ya aprendió de ellas en vivo.
 * Solo entran las estrategias que V7 conoce (ritmo, impulso, ruptura, rebote, falsa, retesteo, continuación, agotamiento y sus "al revés").
 */
object ImportadorHistorial {
    private val CONOCIDAS = setOf("continuacion", "ruptura", "retesteo", "rebote", "falsa", "impulso", "agotamiento", "ritmo", "canal", "cruce_ema", "agot2s", "agot2s_osc", "barrido", "dos_prom", "media20", "giro_impulso")

    class Resultado(val reales: Int, val simuladas: Int, val omitidas: Int, val hasta: Long, val porEstrategia: Map<String, IntArray>) {
        fun texto() = String.format(Locale.US, "Historial propio: %d reales verificadas + %d por precio pasaron a la memoria (%d filas no aplican)", reales, simuladas, omitidas) +
            if (porEstrategia.isEmpty()) "" else " · " + porEstrategia.entries.sortedByDescending { it.value[1] }.take(4).joinToString(" · ") {
                String.format(Locale.US, "%s %d/%d", MotorV7.nombre(it.key), it.value[0], it.value[1]) }
    }

    /** Separa una línea CSV respetando comillas. */
    fun campos(l: String): List<String> {
        val out = ArrayList<String>(); val sb = StringBuilder(); var q = false; var i = 0
        while (i < l.length) { val c = l[i]
            if (q) { if (c == '"') { if (i + 1 < l.length && l[i + 1] == '"') { sb.append('"'); i++ } else q = false } else sb.append(c) }
            else when (c) { '"' -> q = true; ',' -> { out.add(sb.toString()); sb.setLength(0) } else -> sb.append(c) }
            i++ }
        out.add(sb.toString()); return out
    }

    /** Estrategia V7 a partir de la columna motor_usado ("aprendizaje:v6:ritmo+exploracion+espera5" → "ritmo"). */
    fun estrategia(motor: String): String? {
        val s = motor.replace("aprendizaje:", "").replace("v6:", "").replace("v2:", "").substringBefore('+').trim()
        return s.takeIf { it.removeSuffix("_inv") in CONOCIDAS }
    }

    /** Importa las filas con epoch > [desde]. */
    fun importar(csv: String, m: MemoriaV7, desde: Long): Resultado {
        val lineas = csv.lineSequence().iterator()
        if (!lineas.hasNext()) return Resultado(0, 0, 0, desde, emptyMap())
        val cab = campos(lineas.next()); fun ix(n: String) = cab.indexOf(n)
        val iE = ix("epoch_ms"); val iT = ix("tipo"); val iR = ix("resultado"); val iTo = ix("tocada"); val iA = ix("activo"); val iV = ix("vela_s")
        val iF = ix("fuente_resultado"); val iVer = ix("version"); val iVo = ix("vencimiento_operacion_s"); val iVol = ix("vencimiento_olymp_s")
        val iM = ix("motor_usado"); val iEs = ix("escenario")
        if (listOf(iE, iT, iR, iA, iV, iM).any { it < 0 }) return Resultado(0, 0, 0, desde, emptyMap())
        var re = 0; var si = 0; var om = 0; var hasta = desde
        val por = HashMap<String, IntArray>()
        while (lineas.hasNext()) {
            val l = lineas.next(); if (l.isBlank()) continue
            val c = campos(l); fun g(i: Int) = if (i in c.indices) c[i] else ""
            val t = g(iE).toLongOrNull() ?: continue
            if (t <= desde) continue
            hasta = maxOf(hasta, t)
            if (g(iT) != "dictamen" || g(iVer).startsWith("V7")) { om++; continue }
            val res = g(iR); if (res != "acierto" && res != "fallo") { om++; continue }
            val est = estrategia(g(iM)) ?: run { om++; null } ?: continue
            val act = g(iA); if (act.isBlank() || act.startsWith("precio ")) { om++; continue }
            val vela = g(iV).toDoubleOrNull()?.toInt()?.let { when { it <= 5 -> 5; it <= 10 -> 10; it <= 15 -> 15; it <= 30 -> 30; else -> 60 } } ?: run { om++; null } ?: continue
            val venc = (g(iVo).toDoubleOrNull() ?: g(iVol).toDoubleOrNull() ?: 30.0).toInt()
            val reg = g(iEs).removePrefix("v6:").takeIf { it in MotorV7.REG.keys && it != "calentando" && it != "todos" } ?: MemoriaV7.TODOS
            val gano = res == "acierto"
            val real = g(iTo) == "si" && g(iF) == "olymp"
            m.registrar(if (real) MemoriaV7.Fuente.REAL else MemoriaV7.Fuente.SIM, act, est, reg, vela, MotorV7.bucketH(venc), gano, 1.0, t)
            if (real) { re++; val p = por.getOrPut(est) { IntArray(2) }; if (gano) p[0]++; p[1]++ } else si++
        }
        return Resultado(re, si, om, hasta, por)
    }
}
