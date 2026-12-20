package co.santiago.senales60s

import java.io.File

/**
 * v9.19 · OPERACIONES FANTASMA DE LO QUE LOS FILTROS NO DEJAN OPERAR (pedido por el usuario).
 *
 * Cuando el filtro "nivel tocado" o "solo zona extrema" frena una operación, la app no se queda quieta: anota la
 * operación que habría hecho (dirección, precio, zona, nivel) y a los 60 s mira si habría ganado. No ocupa el lugar de
 * la operación real (si a los pocos segundos aparece una oportunidad válida, se opera igual) y no cuenta para los bloques.
 * Sirve para saber, con datos, si los filtros ayudan o estorban, y cómo se comporta el activo en la zona normal.
 * Guarda todo en fantasmas_filtradas.csv y acumula la estadística entre sesiones.
 */
class FilteredGhosts {
    private class P(val t: Long, val dir: Int, val price: Double, val why: String, val zone: String,
                    val touches: Int, val dist: Double, val engine: String, val asset: String)

    companion object {
        const val FILE = "fantasmas_filtradas.csv"
        private const val HEADER = "epoch_ms,motivo,direccion,precio_entrada,precio_60s,resultado,zona,toques_nivel,dist_nivel_atr,motor,activo"
        /** Una fantasma filtrada cada 30 s como máximo (cada una dura 60 s). */
        const val GAP_MS = 30_000L
    }

    private val pend = ArrayList<P>()
    private var lastT = 0L
    private val all = HashMap<String, IntArray>()
    private val today = HashMap<String, IntArray>()
    private var loaded = false

    /** Anota la operación que el filtro frenó. Devuelve true si se registró (máx. una cada 30 s). */
    @Synchronized
    fun add(now: Long, dir: Int, price: Double, why: String, zone: String, touches: Int, dist: Double, engine: String, asset: String): Boolean {
        if (dir == 0 || price <= 0 || why.isEmpty() || now - lastT < GAP_MS) return false
        lastT = now
        pend.add(P(now, dir, price, why, zone, touches, dist, engine, asset))
        return true
    }

    @Synchronized
    fun resolve(dir: File?, now: Long, priceAt: (Long) -> Double?, tol: Double) {
        val it = pend.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (now < p.t + 61_200L) continue
            it.remove()
            val px = priceAt(p.t + 60_000L)
            val r = when {
                px == null -> ""
                kotlin.math.abs(px - p.price) <= tol -> "empate"
                (px - p.price) * p.dir > 0 -> "1"
                else -> "0"
            }
            if (r == "1" || r == "0") for (k in keys(p.why)) {
                for (m in listOf(all, today)) { val a = m.getOrPut(k) { IntArray(2) }; a[0]++; if (r == "1") a[1]++ }
            }
            if (dir != null) try {
                val f = File(dir, FILE)
                if (!f.exists()) f.writeText(HEADER + "\n")
                f.appendText(listOf(p.t, p.why, if (p.dir > 0) "SUBE" else "BAJA", p.price, px ?: "", r, p.zone,
                    if (p.touches >= 0) p.touches else "", if (p.dist.isNaN()) "" else String.format(java.util.Locale.US, "%.3f", p.dist),
                    p.engine, p.asset.replace(",", " ")).joinToString(",") + "\n")
            } catch (e: Exception) {
            }
        }
    }

    /** "zona_normal+sin_nivel_tocado" cuenta en cada motivo por separado y en "todas". */
    private fun keys(why: String) = why.split("+").filter { it.isNotEmpty() } + "todas"

    @Synchronized
    fun load(dir: File) {
        if (loaded) return
        loaded = true
        val f = File(dir, FILE)
        if (!f.exists()) return
        try {
            f.forEachLine { line ->
                val c = line.split(",")
                if (c.size < 6 || c[0] == "epoch_ms" || (c[5] != "1" && c[5] != "0")) return@forEachLine
                for (k in keys(c[1])) { val a = all.getOrPut(k) { IntArray(2) }; a[0]++; if (c[5] == "1") a[1]++ }
            }
        } catch (e: Exception) {
        }
    }

    fun stats(key: String, session: Boolean = false): Pair<Int, Int> =
        (if (session) today else all)[key]?.let { Pair(it[1], it[0]) } ?: Pair(0, 0)

    /** v9.21: el "espejo" (operar al revés en los momentos fríos) se mide en sombra: es lo contrario de la fantasma. */
    fun mirror(session: Boolean): String { val (w, n) = stats("termometro_frio", session); return if (n == 0) "—" else "${n - w}/$n ${(n - w) * 100 / n} %" }

    fun text(): String {
        fun f(k: String, s: Boolean): String { val (w, n) = stats(k, s); return if (n == 0) "—" else "$w/$n ${w * 100 / n} %" }
        return "Fantasmas filtradas (habrían ganado) · hoy: zona normal ${f("zona_normal", true)} · sin nivel tocado ${f("sin_nivel_tocado", true)}" +
            " · en pausa ${f("pausa_dos_perdidas", true)} · protección ${f("pausa_proteccion", true)}" +
            " · termómetro frío ${f("termometro_frio", true)} (espejo ${mirror(true)})" +
            " · histórico: zona normal ${f("zona_normal", false)} · sin nivel tocado ${f("sin_nivel_tocado", false)} · en pausa ${f("pausa_dos_perdidas", false)}"
    }
}
