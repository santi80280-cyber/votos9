package co.santiago.senales60s

/**
 * v9.23 · CONTEO DE GANANCIA HACIA LA META (pedido por el usuario).
 *
 * Lleva en pesos lo que se habría ganado o perdido con un monto interno por operación (por defecto 50.000 COP).
 * Ese monto es SOLO para el conteo: no cambia lo que la app lee ni lo que toca en Olymp.
 *  - Ganada: + monto × payout de esa operación. Perdida: − monto.
 *  - Cuando el ciclo llega a la meta (600.000) suma una "meta alcanzada" y el ciclo vuelve a 0.
 *
 * MODO META (interruptor, APAGADO por defecto; es para cuenta real). Con el interruptor encendido:
 *  1. Meta alcanzada → deja de operar [goalPauseMs] (1 h) y luego sigue con las mismas políticas, sin perder lo aprendido.
 *  2. Si el ciclo pierde [cycleLoss] (150.000) desde su punto de partida → para [lossPauseMs] (30 min); al volver,
 *     la pérdida se vuelve a medir desde ese punto.
 *  3. Si después de una meta (al volver de la pausa de 1 h) pierde [postGoalLoss] (150.000) → para DEFINITIVAMENTE
 *     hasta que el usuario la vuelva a iniciar.
 * Mientras está parada sigue leyendo, aprendiendo y midiendo fantasmas. Todos los valores se editan en Ajustes.
 */
class GoalTracker {
    data class Cfg(
        val enabled: Boolean, val amount: Double, val goal: Double, val cycleLoss: Double,
        val lossPauseMs: Long, val goalPauseMs: Long, val postGoalLoss: Double
    )

    data class Event(val kind: String, val text: String)

    enum class State { OPERANDO, PAUSA_META, PAUSA_PERDIDA, FRENO_DEFINITIVO }

    var cycle = 0.0
        private set
    var total = 0.0
        private set
    var goals = 0
        private set
    var state = State.OPERANDO
        private set
    var pauseUntil = 0L
        private set
    /** Punto de partida para medir la pérdida (sube con cada meta, se mueve al volver de una pausa por pérdida). */
    private var lossBase = 0.0
    /** true después de alcanzar una meta: la siguiente pérdida grande es el freno definitivo. */
    var afterGoal = false
        private set

    private fun fmt(v: Double): String {
        val s = String.format(java.util.Locale.US, "%,.0f", kotlin.math.abs(v)).replace(',', '.')
        return (if (v < 0) "−" else "+") + s
    }

    private fun plain(v: Double) = String.format(java.util.Locale.US, "%,.0f", v).replace(',', '.')

    /** Resultado real verificado. [payout] en fracción (0,93). */
    fun onResult(win: Boolean, payout: Double, now: Long, c: Cfg, plOverride: Double? = null): Event? {
        // v9.28: si se conoce, la ganancia o pérdida sale del saldo de Olymp (plOverride, en COP de referencia).
        val pl = plOverride ?: (if (win) c.amount * payout else -c.amount)
        cycle += pl; total += pl
        if (c.goal > 0 && cycle >= c.goal) {
            goals++
            val reached = cycle
            cycle = 0.0; lossBase = 0.0
            if (c.enabled) {
                state = State.PAUSA_META; pauseUntil = now + c.goalPauseMs; afterGoal = true
                return Event("meta_alcanzada", "¡Meta alcanzada! (${fmt(reached)}) · metas: $goals · paro ${c.goalPauseMs / 60_000} min y sigo con lo aprendido")
            }
            return Event("meta_alcanzada", "¡Meta alcanzada! (${fmt(reached)}) · metas: $goals · modo meta apagado: sigo operando")
        }
        if (!c.enabled) return null
        val drop = lossBase - cycle
        if (afterGoal && c.postGoalLoss > 0 && drop >= c.postGoalLoss) {
            state = State.FRENO_DEFINITIVO
            return Event("freno_definitivo", "Después de la meta perdí ${plain(drop)} → paro DEFINITIVAMENTE hasta que lo vuelvas a iniciar")
        }
        if (!afterGoal && c.cycleLoss > 0 && drop >= c.cycleLoss) {
            state = State.PAUSA_PERDIDA; pauseUntil = now + c.lossPauseMs; lossBase = cycle
            return Event("pausa_perdida", "Perdí ${plain(drop)} en el ciclo → paro ${c.lossPauseMs / 60_000} min y retomo con lo aprendido")
        }
        return null
    }

    /** ¿Frena la operación ahora? (solo con el modo meta encendido). Libera las pausas vencidas. */
    fun blocked(now: Long, enabled: Boolean): Boolean {
        // Apagar el modo meta libera cualquier pausa o freno (volver a encenderlo = "lo vuelvo a iniciar").
        if (!enabled) { if (state != State.OPERANDO) { state = State.OPERANDO; afterGoal = false; lossBase = cycle }; return false }
        if (state == State.FRENO_DEFINITIVO) return true
        if (state != State.OPERANDO && now >= pauseUntil) state = State.OPERANDO
        return state != State.OPERANDO
    }

    fun waitText(now: Long): String = when (state) {
        State.OPERANDO -> ""
        State.FRENO_DEFINITIVO -> "⏹ freno definitivo tras la meta · inicia de nuevo para seguir"
        else -> {
            val s = maxOf(0L, (pauseUntil - now) / 1000)
            String.format(java.util.Locale.US, "%s %d:%02d · aprendiendo", if (state == State.PAUSA_META) "🏁 meta: pausa" else "⏸ pérdida del ciclo: pausa", s / 60, s % 60)
        }
    }

    /** Renglón corto para la tarjeta: "$ +120.000 / 600.000 · metas 2". */
    fun cardText(goal: Double): String = "$ ${fmt(cycle)} / ${plain(goal)}" + (if (goals > 0) " · metas $goals" else "")

    fun status(now: Long, c: Cfg): String =
        "Meta (monto interno ${plain(c.amount)}): ciclo ${fmt(cycle)} de ${plain(c.goal)} · metas alcanzadas $goals · acumulado ${fmt(total)} · " +
            (if (c.enabled) "MODO META encendido (meta → ${c.goalPauseMs / 60_000} min; pérdida ${plain(c.cycleLoss)} → ${c.lossPauseMs / 60_000} min; tras meta pérdida ${plain(c.postGoalLoss)} → freno definitivo)" +
                (if (state != State.OPERANDO) " · " + waitText(now) else "")
            else "modo meta apagado (solo cuenta)")

    fun save(): String = "$cycle|$total|$goals"

    fun restore(s: String) {
        val p = s.split("|")
        if (p.size < 3) return
        cycle = p[0].toDoubleOrNull() ?: 0.0
        total = p[1].toDoubleOrNull() ?: 0.0
        goals = p[2].toIntOrNull() ?: 0
        lossBase = cycle
    }

    fun resetCount() { cycle = 0.0; total = 0.0; goals = 0; lossBase = 0.0; afterGoal = false; state = State.OPERANDO; pauseUntil = 0L }
}
