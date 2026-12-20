package co.santiago.senales60s

/**
 * v9.24 · PAUSA POR MOVIMIENTO BRUSCO (pedido por el usuario tras la sesión del 28-oct 20:00).
 *
 * Historial (511 operaciones reales v9.16–v9.23): después de un movimiento de ≥ 2 ATR en 60 s, las operaciones de los
 * 10 minutos siguientes ganaron 37 % (17 de 46) contra 52 % de promedio. El mercado ya no se parece a lo que se venía leyendo.
 * v9.25 (pedido del usuario): el salto por sí solo YA NO frena. La app sigue operando normal; si una operación real
 * PIERDE y hubo un salto en los 10 min previos o durante esa operación (o la propia operación se movió ≥ 2 ATR),
 * entonces sí espera 10 min (sigue aprendiendo y midiendo fantasmas).
 * El ATR de referencia es la mediana de los últimos 5 min, para que el propio salto no lo infle y esconda el siguiente.
 */
class ShockGuard {
    /**
     * v9.27: umbral del salto (en ATR de las velas de 15 s), editable. Antes era 2,0: en 60 s caben 4 velas, así que un
     * movimiento de 2 ATR es ruido normal (pasaba en el 14–19 % de los segundos) y el detector creía que siempre había
     * salto → cualquier pérdida pausaba 10 min. Con 3,0 se activa ~1,5 veces por hora.
     */
    var threshold = SHOCK_ATR

    companion object {
        const val SHOCK_ATR = 3.0
        const val PAUSE_MS = 600_000L
        private const val REF_MS = 300_000L
    }

    private val atrs = ArrayDeque<Pair<Long, Double>>()
    var until = 0L
        private set
    var lastShockT = 0L
        private set
    var lastMoveAtr = 0.0
        private set
    /** v9.27: lo que se muestra al pausar: el salto que hubo (ATR) y cuánto se movió la operación perdida (ATR). */
    var lossShockAtr = 0.0
        private set
    var lossMoveAtr = 0.0
        private set
    var count = 0
        private set
    /** Pausas reales (pérdida con salto). */
    var pauses = 0
        private set

    /** Cada segundo: precio actual, precio de hace 60 s y ATR actual (en precio). Devuelve true si empieza un salto nuevo. */
    fun update(now: Long, price: Double, price60: Double?, atr: Double): Boolean {
        if (atr > 0 && !active(now)) atrs.addLast(Pair(now, atr))
        while (atrs.isNotEmpty() && now - atrs.first().first > REF_MS) atrs.removeFirst()
        if (price60 == null || price <= 0 || atrs.size < 10) return false
        val ref = atrs.map { it.second }.sorted()[atrs.size / 2]
        if (ref <= 0) return false
        val mv = kotlin.math.abs(price - price60) / ref
        if (mv < threshold) return false
        val fresh = lastShockT == 0L || now - lastShockT > PAUSE_MS
        lastShockT = now; lastMoveAtr = mv
        if (fresh) count++
        return fresh
    }

    /** Pausa activa (solo después de perder con un salto de por medio). */
    fun active(now: Long) = now < until

    /** Hubo un salto en los últimos 10 min (la app sigue operando, pero si pierde, espera). */
    fun armed(now: Long) = lastShockT > 0 && now - lastShockT <= PAUSE_MS

    /**
     * Pérdida real verificada. [tradeStart] = cuándo se abrió; [moveAtr] = cuánto se movió el precio en esa operación (ATR).
     * Devuelve true si empieza la pausa de 10 min.
     */
    fun onLoss(now: Long, tradeStart: Long, moveAtr: Double): Boolean {
        val shockNear = lastShockT > 0 && lastShockT >= tradeStart - PAUSE_MS
        if (!shockNear && moveAtr < threshold) return false
        lossMoveAtr = moveAtr
        lossShockAtr = if (shockNear) lastMoveAtr else moveAtr
        until = now + PAUSE_MS; pauses++
        return true
    }

    fun waitText(now: Long): String {
        val s = maxOf(0L, (until - now) / 1000)
        return String.format(java.util.Locale.US, "⚡ perdí con salto de %.1f ATR · espero %d:%02d · aprendiendo", lossShockAtr, s / 60, s % 60)
    }

    fun reset() { atrs.clear(); until = 0L; lastShockT = 0L }
}
