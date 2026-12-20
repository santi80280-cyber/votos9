package co.santiago.senales60s

/**
 * v9.17 · CAMBIO BLOQUE (pedido por el usuario). Máquina de estados pura, probada en JVM.
 *
 * Se opera en bloques de 5 operaciones reales verificadas por Olymp. Meta: ≥ 3 ganadas (60 %).
 *  - Bloque cumplido → modo NORMAL (una operación cuando haya señal, como siempre).
 *  - Bloque no cumplido → se reinicia la lectura reciente (sin perder lo aprendido) y se pasa a modo LENTO:
 *    como máximo una operación cada 2 minutos, hasta que un bloque vuelva a cumplir.
 *  - 2 bloques seguidos sin cumplir → REINICIO de 5 minutos: no se opera; se analizan los errores de esos 10
 *    resultados y se lanzan operaciones fantasma de 1 minuto con tres estrategias en paralelo
 *    (mixta = momentum y, si no hay señal, el motor · solo motor · contraria a la mixta). Al terminar, el siguiente
 *    bloque arranca en NORMAL con la estrategia que más acertó en las fantasmas (v9.19: solo si gana ≥ 12 de 18 fantasmas;
 *    si ninguna lo logra, vuelve a mixta).
 * El monto nunca cambia.
 */
class BlockManager(val size: Int = 5, val minWins: Int = 3) {
    enum class Mode(val label: String) { NORMAL("normal"), LENTO("cada 2 min"), REINICIO("reinicio 5 min") }

    data class Event(val kind: String, val text: String)

    companion object {
        const val SLOW_MS = 120_000L
        const val RESET_MS = 300_000L
        val STRATEGIES = listOf("mixta", "motor", "contraria")
        const val MIN_GHOSTS = 8
        /** v9.19: para cambiar de estrategia en el reinicio, la nueva tiene que ganar con claridad: ≥ 12 de 18 (2/3). */
        const val SWITCH_RATE = 2.0 / 3.0
        const val SWITCH_MIN_N = 18
        /** v9.19: el estado guardado solo se recupera si la app se cerró hace menos de 1 hora. */
        const val RESTORE_MS = 3_600_000L
    }

    var mode = Mode.NORMAL
        private set
    var strategy = "mixta"
        private set
    var blockNo = 1
        private set
    private val current = ArrayList<Boolean>()
    private val lastBlocks = ArrayList<List<Boolean>>()
    private val lastDiags = ArrayList<String>()
    var failStreak = 0
        private set
    private var lastTapT = 0L
    private var resetUntil = 0L
    var lastAnalysis = ""
        private set
    var blocksPassed = 0
        private set
    var blocksFailed = 0
        private set

    val position: Int get() = current.size
    val wins: Int get() = current.count { it }
    /** v9.18: resultados del bloque en curso, en orden (para los puntos de la tarjeta). */
    val marks: List<Boolean> get() = current.toList()

    // ---- fantasmas del reinicio ----
    private class G(val t: Long, val price: Double, val dirs: Map<String, Int>)
    private val ghosts = ArrayList<G>()
    private val ghostWins = HashMap<String, Int>()
    private val ghostN = HashMap<String, Int>()

    /** ¿Se puede abrir una operación ahora? */
    fun canTrade(now: Long): Boolean = when (mode) {
        Mode.NORMAL -> true
        Mode.LENTO -> now - lastTapT >= SLOW_MS
        Mode.REINICIO -> false
    }

    fun waitText(now: Long): String = when (mode) {
        Mode.NORMAL -> ""
        Mode.LENTO -> if (now - lastTapT >= SLOW_MS) "" else "modo lento: próxima en ${(SLOW_MS - (now - lastTapT)) / 1000} s"
        Mode.REINICIO -> "reinicio: analizando ${maxOf(0L, (resetUntil - now) / 1000)} s"
    }

    fun onTapped(now: Long) { lastTapT = now }

    /**
     * Resultado real verificado. [diag] = diagnóstico de la pérdida (para el análisis de errores). Devuelve un evento
     * cuando termina un bloque (cumplido o no) o empieza un reinicio.
     */
    fun onResult(win: Boolean, diag: String, now: Long): Event? {
        if (mode == Mode.REINICIO) return null
        current.add(win)
        if (!win) lastDiags.add(diag.ifEmpty { "sin_diagnostico" })
        if (current.size < size) return null
        val w = current.count { it }
        val done = current.toList()
        lastBlocks.add(done)
        while (lastBlocks.size > 2) lastBlocks.removeAt(0)
        current.clear()
        val n = blockNo
        blockNo++
        if (w >= minWins) {
            blocksPassed++
            failStreak = 0
            lastDiags.clear()
            mode = Mode.NORMAL
            return Event("bloque_cumplido", "Bloque $n: $w/$size ✓ · sigue normal")
        }
        blocksFailed++
        failStreak++
        if (failStreak >= 2) {
            failStreak = 0
            mode = Mode.REINICIO
            resetUntil = now + RESET_MS
            ghosts.clear(); ghostWins.clear(); ghostN.clear()
            lastAnalysis = analyze()
            lastDiags.clear()
            return Event("reinicio", "Bloque $n: $w/$size ✗ · 2 bloques sin la meta → reinicio de 5 min. $lastAnalysis")
        }
        mode = Mode.LENTO
        return Event("bloque_fallido", "Bloque $n: $w/$size ✗ · reinicio la lectura y opero cada 2 min hasta cumplir")
    }

    /** Errores de los últimos 2 bloques, por tipo de pérdida. */
    private fun analyze(): String {
        if (lastDiags.isEmpty()) return "Sin pérdidas registradas."
        val kinds = lastDiags.groupingBy { it.substringBefore("(") }.eachCount()
        val margins = lastDiags.groupingBy { if (it.contains("(")) it.substringAfter("(").substringBefore(")") else "?" }.eachCount()
        val k = kinds.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key.replace('_', ' ')} ${it.value}" }
        val tiny = margins["minimo"] ?: 0
        return "Errores: $k · por centavos (ruido) $tiny de ${lastDiags.size}."
    }

    /** Fantasma de 1 min con la dirección de cada estrategia (solo durante el reinicio). */
    fun addGhost(now: Long, price: Double, dirs: Map<String, Int>) {
        if (mode != Mode.REINICIO || price <= 0) return
        if (ghosts.isNotEmpty() && now - ghosts.last().t < 10_000L) return
        ghosts.add(G(now, price, dirs))
    }

    fun resolveGhosts(now: Long, priceAt: (Long) -> Double?, tol: Double) {
        val it = ghosts.iterator()
        while (it.hasNext()) {
            val g = it.next()
            if (now < g.t + 61_200L) continue
            it.remove()
            val px = priceAt(g.t + 60_000L) ?: continue
            if (kotlin.math.abs(px - g.price) <= tol) continue
            val up = px > g.price
            for ((s, d) in g.dirs) {
                if (d == 0) continue
                ghostN[s] = (ghostN[s] ?: 0) + 1
                if ((d > 0) == up) ghostWins[s] = (ghostWins[s] ?: 0) + 1
            }
        }
    }

    fun ghostStats(): String = STRATEGIES.joinToString(" · ") { s ->
        val n = ghostN[s] ?: 0
        "$s ${ghostWins[s] ?: 0}/$n"
    }

    /** Llamar en cada ciclo: termina el reinicio cuando corresponde y elige la estrategia. */
    fun step(now: Long): Event? {
        if (mode != Mode.REINICIO || now < resetUntil) return null
        // v9.19: solo cambia si una estrategia gana con claridad (≥ 2/3 con ≥ 18 fantasmas); si ninguna, vuelve a mixta.
        val best = STRATEGIES
            .filter { (ghostN[it] ?: 0) >= SWITCH_MIN_N && (ghostWins[it] ?: 0).toDouble() / (ghostN[it] ?: 1) >= SWITCH_RATE - 1e-9 }
            .maxByOrNull { (ghostWins[it] ?: 0).toDouble() / (ghostN[it] ?: 1) }
        val stats = ghostStats()
        val prev = strategy
        strategy = best ?: "mixta"
        mode = Mode.NORMAL
        ghosts.clear()
        return Event("fin_reinicio", "Fin del reinicio · fantasmas: $stats · estrategia: " +
            (if (strategy != prev) "$prev → $strategy" else "se mantiene $strategy"))
    }

    /** v9.19: estado para guardar (sobrevive a cerrar la app). */
    fun save(now: Long): String = listOf(now, mode.name, strategy, blockNo, current.joinToString("") { if (it) "1" else "0" },
        failStreak, lastTapT, resetUntil, blocksPassed, blocksFailed).joinToString("|")

    /** Recupera el estado guardado si es de hace menos de 1 hora. Devuelve true si lo recuperó. */
    fun restore(s: String, now: Long): Boolean {
        val c = s.split("|")
        if (c.size < 10) return false
        val t = c[0].toLongOrNull() ?: return false
        if (now - t > RESTORE_MS || now < t) return false
        try {
            mode = Mode.valueOf(c[1])
            strategy = c[2].takeIf { it in STRATEGIES } ?: "mixta"
            blockNo = c[3].toInt()
            current.clear(); c[4].forEach { current.add(it == '1') }
            failStreak = c[5].toInt(); lastTapT = c[6].toLong(); resetUntil = c[7].toLong()
            blocksPassed = c[8].toInt(); blocksFailed = c[9].toInt()
            // Un reinicio a medias no tiene sus fantasmas: se termina ya y arranca normal con la estrategia guardada.
            if (mode == Mode.REINICIO) { mode = Mode.NORMAL; resetUntil = 0L }
            return true
        } catch (e: Exception) {
            mode = Mode.NORMAL; strategy = "mixta"; blockNo = 1; current.clear(); failStreak = 0
            return false
        }
    }

    fun status(now: Long): String {
        val base = "Bloque $blockNo · ${wins}/${position} de $size (meta $minWins) · modo ${mode.label} · estrategia $strategy"
        val extra = when (mode) {
            Mode.REINICIO -> " · ${waitText(now)} · fantasmas: ${ghostStats()}"
            Mode.LENTO -> waitText(now).let { if (it.isEmpty()) "" else " · $it" }
            else -> ""
        }
        return base + extra + " · cumplidos $blocksPassed, fallidos $blocksFailed"
    }
}
