package co.santiago.senales60s

import java.util.Locale

/**
 * V2.5 · QUÉ ACTIVO RINDE MÁS EN CADA FRANJA HORARIA.
 * Cuenta el acierto de los dictámenes (operados y en sombra) por activo y franja (madrugada, mañana, tarde, noche),
 * con memoria larga que olvida despacio. Solo informa en la tarjeta: no cambia el activo ni frena nada.
 */
class AssetStats {
    private class M { var c = 0.0; var n = 0.0 }
    private val m = HashMap<String, M>()
    private val decay = 0.998

    private fun short(a: String) = a.replace(" Index", "").replace(" Composite", "").trim()

    @Synchronized
    fun learn(asset: String, slot: Int, win: Boolean) {
        if (asset.isBlank() || asset.startsWith("precio ")) return
        val x = m.getOrPut(short(asset) + "|" + slot) { M() }
        x.c = x.c * decay + (if (win) 1.0 else 0.0); x.n = x.n * decay + 1.0
    }

    /** (activo, acierto, resultados) de la franja, del mejor al peor, con ≥ 10 resultados. */
    @Synchronized
    fun ranking(slot: Int): List<Triple<String, Double, Double>> =
        m.filter { it.key.endsWith("|$slot") && it.value.n >= 10 }
            .map { Triple(it.key.substringBefore("|"), it.value.c / it.value.n, it.value.n) }
            .sortedByDescending { it.second }

    fun text(slot: Int): String {
        val r = ranking(slot)
        if (r.isEmpty()) return ""
        return "📈 " + StrategyBandit.SLOTS[slot.coerceIn(0, 3)] + ": " + r.take(3).joinToString(" · ") { String.format(Locale.US, "%s %.0f%%", it.first, it.second * 100) }
    }

    @Synchronized
    fun save(): String = m.entries.joinToString(";") { String.format(Locale.US, "%s=%.2f,%.2f", it.key, it.value.c, it.value.n) }

    @Synchronized
    fun load(s: String): Boolean {
        if (s.isBlank()) return false
        return try {
            for (e in s.split(";")) { val (k, v) = e.split("="); val (a, b) = v.split(",").map { it.toDouble() }; m[k] = M().also { it.c = a; it.n = b } }
            true
        } catch (e: Exception) { false }
    }

    fun warm(csv: String): Int {
        val lines = csv.split('\n'); if (lines.size < 2) return 0
        val h = lines[0].split(',')
        val iT = h.indexOf("tipo"); val iR = h.indexOf("resultado"); val iA = h.indexOf("activo"); val iH = h.indexOf("hora")
        if (iT < 0 || iR < 0 || iA < 0 || iH < 0) return 0
        var k = 0
        for (ln in lines.drop(1)) {
            val x = ln.split(','); if (x.size <= maxOf(iR, iA, iH) || x[iT] != "dictamen") continue
            val r = x[iR]; if (r != "acierto" && r != "fallo") continue
            learn(x[iA], StrategyBandit.slotOf(x[iH].take(2).toIntOrNull() ?: 0), r == "acierto"); k++
        }
        return k
    }
}
