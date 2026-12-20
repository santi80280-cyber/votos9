package co.santiago.senales60s

/**
 * v9.21 · TERMÓMETRO DEL MERCADO (pedido por el usuario: decidir según el comportamiento que ve).
 *
 * La app mide su motor todo el tiempo con muestras de 60 s que no se operan. Con 468 operaciones reales (v9.16–v9.20):
 *  - si en los últimos 15 min el motor acertó MÁS del 50 % de sus muestras, las operaciones reales ganaron 58,2 %;
 *  - si acertó 50 % o menos, ganaron 41,5 %. Mejoró 6 de 7 sesiones largas.
 * Operar al revés en los momentos fríos ("espejo") NO se sostuvo (4 de 9 sesiones; en frío extremo pierde) y leer si el
 * precio continúa o se devuelve dio 47,5 %. Por eso el termómetro solo decide SI se opera; el espejo se mide en sombra.
 * Se lleva por activo: así puede decir cuándo un activo está frío hace rato y sugerir otro.
 */
/** v9.31: lagMs = cuánto tarda en resolverse una muestra (61 s para 60 s; 31 s para el termómetro de 30 s). */
class MarketThermo(private val lagMs: Long = 61_000L, private val label: String = "Mercado") {
    companion object {
        const val WINDOW_MS = 900_000L
        const val MIN_SAMPLES = 8
        const val THRESHOLD = 0.5
        /** Frío durante este tiempo → sugiere cambiar de activo. */
        const val SUGGEST_MS = 900_000L
        val KNOWN = listOf("Compound Index", "Asia Composite Index")
    }

    private class S(val t: Long, val win: Boolean)
    private val byAsset = HashMap<String, ArrayDeque<S>>()
    private val coldSince = HashMap<String, Long>()
    /** v9.24: tras un movimiento brusco, el termómetro solo cuenta las muestras emitidas después del salto. */
    private val since = HashMap<String, Long>()

    @Synchronized
    fun markShock(asset: String, t: Long) { if (asset.isNotEmpty()) { since[asset] = t; coldSince.remove(asset) } }
    private val lastSeen = HashMap<String, Long>()

    /** Resultado de una muestra del motor (t = cuando se emitió la muestra). */
    @Synchronized
    fun add(asset: String, t: Long, win: Boolean) {
        if (asset.isEmpty()) return
        val q = byAsset.getOrPut(asset) { ArrayDeque() }
        q.addLast(S(t, win))
        while (q.isNotEmpty() && t - q.first().t > 3 * WINDOW_MS) q.removeFirst()
    }

    /** (aciertos, muestras) del motor en los últimos 15 min de muestras ya resueltas. */
    @Synchronized
    fun window(asset: String, now: Long): Pair<Int, Int> {
        val q = byAsset[asset] ?: return Pair(0, 0)
        val to = now - lagMs
        val from = maxOf(to - WINDOW_MS, since[asset] ?: 0L)
        var w = 0; var n = 0
        for (s in q) if (s.t <= to && s.t > from) { n++; if (s.win) w++ }
        return Pair(w, n)
    }

    /** null = sin datos suficientes (no frena); true = frío (no operar); false = favorable. */
    @Synchronized
    fun cold(asset: String, now: Long): Boolean? {
        lastSeen[asset] = now
        val (w, n) = window(asset, now)
        if (n < MIN_SAMPLES) { coldSince.remove(asset); return null }
        val c = w.toDouble() / n <= THRESHOLD
        if (c) { if (!coldSince.containsKey(asset)) coldSince[asset] = now } else coldSince.remove(asset)
        return c
    }

    @Synchronized
    fun coldFor(asset: String, now: Long): Long = coldSince[asset]?.let { now - it } ?: 0L

    /** Otro activo para probar: el de mejor termómetro medido en la última hora o, si no hay, el otro conocido. */
    @Synchronized
    fun suggestion(current: String, now: Long): String {
        val best = byAsset.keys.filter { it != current && now - (lastSeen[it] ?: 0L) < 3_600_000L }
            .map { Pair(it, window(it, lastSeen[it] ?: now)) }
            .filter { it.second.second >= MIN_SAMPLES && it.second.first.toDouble() / it.second.second > THRESHOLD }
            .maxByOrNull { it.second.first.toDouble() / it.second.second }
        if (best != null) return best.first
        return KNOWN.firstOrNull { !current.contains(it.substringBefore(" ")) } ?: KNOWN[0]
    }

    fun text(asset: String, now: Long): String {
        val (w, n) = window(asset, now)
        if (n < MIN_SAMPLES) return "$label: midiendo el motor ($n de $MIN_SAMPLES muestras)"
        val pct = w * 100 / n
        val c = w.toDouble() / n <= THRESHOLD
        val cf = coldFor(asset, now)
        return "$label: motor $pct % (15 min) · " + if (!c) "favorable" else {
            "frío, espero" + (if (cf >= SUGGEST_MS) " · frío hace ${cf / 60_000} min · prueba ${suggestion(asset, now)}" else "")
        }
    }
}
