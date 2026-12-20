package co.santiago.senales60s

import android.content.Context
import java.io.File

/**
 * VOTOS V2.0 · SESIÓN PROTEGIDA Y BOLETA.
 * Lleva la cuenta de la sesión (operaciones por estrategia y escenario, motivos de no operar) y la guarda: si la app se
 * reinicia antes de 1 hora, la sesión continúa (con sus frenos, pausa y ciclo). Al detener escribe una boleta.
 */
class SessionBook {
    companion object { const val RESUME_MS = 3_600_000L }

    var start = System.currentTimeMillis()
    private val trades = ArrayList<Triple<String, String, Int>>() // estrategia, escenario, 1 ganada / 0 perdida
    private val blocked = HashMap<String, Int>()
    var units = 0.0

    @Synchronized
    fun onTrade(arm: String, regime: String, win: Boolean, payout: Double) {
        trades.add(Triple(arm.ifEmpty { "votos" }, regime.ifEmpty { "—" }, if (win) 1 else 0))
        units += if (win) payout else -1.0
    }

    /** V2.1: la boleta solo se escribe si la sesión tuvo algo (así un arranque fallido no borra la boleta anterior). */
    @Synchronized
    fun hasActivity(): Boolean = trades.isNotEmpty() || blocked.isNotEmpty() || System.currentTimeMillis() - start > 120_000L

    @Synchronized
    fun onBlocked(reason: String) { for (r in reason.split("+")) if (r.isNotEmpty()) blocked[r] = (blocked[r] ?: 0) + 1 }

    @Synchronized
    fun save(): String {
        val t = trades.joinToString("|") { "${it.first}:${it.second}:${it.third}" }
        val b = blocked.entries.joinToString("|") { "${it.key}:${it.value}" }
        return "${System.currentTimeMillis()}#$start#${units}#$t#$b"
    }

    /** true si recuperó una sesión de hace menos de 1 hora. */
    @Synchronized
    fun restore(s: String): Boolean {
        try {
            val p = s.split("#")
            if (p.size < 5) return false
            if (System.currentTimeMillis() - p[0].toLong() > RESUME_MS) return false
            start = p[1].toLong(); units = p[2].toDouble()
            trades.clear(); blocked.clear()
            for (x in p[3].split("|")) { val q = x.split(":"); if (q.size == 3) trades.add(Triple(q[0], q[1], q[2].toInt())) }
            for (x in p[4].split("|")) { val q = x.split(":"); if (q.size == 2) blocked[q[0]] = q[1].toInt() }
            return true
        } catch (e: Exception) { return false }
    }

    @Synchronized
    fun text(extra: String): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        val n = trades.size; val w = trades.count { it.third == 1 }
        val sb = StringBuilder()
        sb.append("BOLETA DE SESIÓN · Señales VOTOS\n")
        sb.append("Inicio ${fmt.format(java.util.Date(start))} · fin ${fmt.format(java.util.Date())}\n")
        sb.append(if (n == 0) "Sin operaciones reales.\n" else String.format(java.util.Locale.US, "Operaciones: %d · ganadas %d (%.0f %%) · resultado %+.2f montos\n", n, w, 100.0 * w / n, units))
        // V2.4: totales separados de modo normal y modo aprendizaje.
        val nl = trades.filter { it.first.startsWith("🧪") }; val nn = trades.filter { !it.first.startsWith("🧪") }
        if (nl.isNotEmpty()) {
            fun pct(l: List<Triple<String, String, Int>>) = if (l.isEmpty()) "—" else "${l.count { it.third == 1 }}/${l.size} (${l.count { it.third == 1 } * 100 / l.size} %)"
            sb.append("  Normal: ${pct(nn)} · 🧪 Aprendizaje: ${pct(nl)}\n")
        }
        fun group(sel: (Triple<String, String, Int>) -> String, title: String) {
            val g = trades.groupBy(sel)
            if (g.isEmpty()) return
            sb.append(title).append(": ").append(g.entries.joinToString(" · ") { e -> "${e.key} ${e.value.count { it.third == 1 }}/${e.value.size}" }).append("\n")
        }
        group({ it.first }, "Por estrategia")
        group({ it.second }, "Por escenario")
        if (blocked.isNotEmpty()) sb.append("Lo que más frenó: ").append(blocked.entries.sortedByDescending { it.value }.take(6).joinToString(" · ") { "${it.key} ${it.value}" }).append("\n")
        sb.append(extra)
        return sb.toString()
    }

    fun writeBoleta(ctx: Context, extra: String) {
        try { File(ctx.filesDir, "boleta.txt").writeText(text(extra) + "\n") } catch (e: Exception) { }
    }
}
