package co.santiago.senales60s

import java.util.Locale

/**
 * V5.0 · 📒 LECCIÓN DE CADA OPERACIÓN: qué pasó, qué número cambió por ese resultado y qué hará distinto la próxima vez.
 * Sirve para VER el aprendizaje operación por operación (antes ocurría por dentro y no se notaba).
 */
object Lessons {
    const val FILE = "lecciones.csv"
    const val HEADER = "epoch_ms,fecha_hora,resultado,direccion,estrategia,vela_s,vencimiento_s,leccion"

    class Input(
        val win: Boolean, val dir: Int, val arm: String, val candleSec: Int, val expirySec: Int, val context: String,
        val armW0: Double, val armN0: Double, val armW1: Double, val armN1: Double, val adj1: Double,
        val wasBoost: Boolean, val isBoost: Boolean, val wasWeak: Boolean, val isWeak: Boolean,
        val rebW: Double, val rebN: Double, val tecLine: String, val nextArm: String, val nextAdj: Double, val margin: String
    )

    fun build(i: Input): List<String> {
        val out = ArrayList<String>()
        out.add((if (i.win) "✓ GANÓ " else "✗ PERDIÓ ") + (if (i.dir > 0) "SUBE" else "BAJA") + " · " + i.arm + " · vela ${i.candleSec} s · vence ${i.expirySec} s" +
            (if (i.margin.isNotEmpty()) " · ${i.margin}" else "") + (if (i.context.isNotEmpty()) " · ${i.context}" else ""))
        val estado = when {
            i.isBoost && !i.wasBoost -> " → desde ahora REFORZADA: sale primero en esta vela"
            !i.isBoost && i.wasBoost -> " → pierde el refuerzo"
            i.isWeak && !i.wasWeak -> " → desde ahora BAJA prioridad: sale menos en esta vela"
            !i.isWeak && i.wasWeak -> " → recupera prioridad normal"
            i.isBoost -> " (sigue reforzada)"
            i.isWeak -> " (sigue en baja prioridad)"
            else -> ""
        }
        out.add(String.format(Locale.US, "Aprendí: %s en velas de %d s pasó de %.0f/%.0f a %.0f/%.0f reales (%.0f %% ajustado)%s",
            i.arm, CandleStats.BUCKETS[CandleStats.bucket(i.candleSec)], i.armW0, i.armN0, i.armW1, i.armN1, i.adj1 * 100, estado))
        if (i.rebN > 0) out.add(String.format(Locale.US, "Rebote medido en real: %.0f/%.0f (%.0f %%)", i.rebW, i.rebN, i.rebW / i.rebN * 100))
        if (i.tecLine.isNotEmpty()) out.add(i.tecLine)
        if (i.nextArm.isNotEmpty()) out.add(String.format(Locale.US, "Próxima en esta vela: prefiero %s (%.0f %% real ajustado)", i.nextArm, i.nextAdj * 100))
        return out
    }

    /** Técnicas activas al decidir: si iban a favor o en contra y si esa lectura acertó. */
    fun tecLine(tec: IntArray?, dir: Int, win: Boolean): String {
        if (tec == null) return ""
        val parts = ArrayList<String>()
        for (k in 0 until minOf(3, tec.size)) {
            if (tec[k] == 0) continue
            val favor = tec[k] == dir
            parts.add(Tecnicas.NAMES[k] + (if (favor) " a favor" else " en contra") + (if (favor == win) " (acertó)" else " (falló)"))
        }
        return if (parts.isEmpty()) "" else "Técnicas: " + parts.joinToString(" · ")
    }

    fun csvLine(t: Long, i: Input, lines: List<String>): String = String.format(Locale.US, "%d,%s,%s,%s,%s,%d,%d,%s", t,
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date(t)), if (i.win) "acierto" else "fallo",
        if (i.dir > 0) "SUBE" else "BAJA", i.arm, i.candleSec, i.expirySec, lines.drop(1).joinToString(" | ").replace(',', ';'))
}
