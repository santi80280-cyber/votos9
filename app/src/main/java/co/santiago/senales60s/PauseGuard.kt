package co.santiago.senales60s

/**
 * v9.20 · PAUSA INTELIGENTE Y PROTECCIÓN DE LA GANANCIA (pedido por el usuario).
 *
 * Simulación con 542 operaciones reales verificadas (v9.14–v9.19, payout 85 %):
 *  - tras 2 pérdidas seguidas la siguiente gana solo el 47 %; pausar 6 min en ese caso subió el acierto de 53,1 % a
 *    57,4 % (v9.18–v9.19: de 57,4 % a 62,0 %) y bajó la peor caída a menos de la mitad; mejoró 6 de 8 sesiones.
 *    3 min dio 53,9 % y 10 min 56,1 %: 6 min fue lo mejor.
 *  - pausar tras CUALQUIER pérdida empeora (46,8 %) y la regla "pérdida tras racha ≥ 3" no aportó: se mide sin frenar.
 * Reglas:
 *  1. 2 pérdidas reales seguidas → pausa de 6 min.
 *  2. Protección: si la sesión llegó a ganar ≥ 3 unidades (1 unidad = el monto de una operación) y devuelve la mitad
 *     de lo ganado → pausa de 6 min. Tras la pausa el pico se reinicia en el saldo actual (hay que volver a ganar para
 *     que se dispare otra vez).
 * Durante la pausa la app sigue leyendo, aprendiendo y midiendo fantasmas. El monto nunca cambia.
 */
class PauseGuard {
    data class Event(val kind: String, val text: String)

    companion object {
        const val PAUSE_MS = 120_000L
        /** v9.21: si al volver de una pausa pierde 2 seguidas sin ganar ninguna, la siguiente pausa dura 12 min. */
        const val LONG_PAUSE_MS = 180_000L
        const val PROTECT_MIN_PEAK = 3.0
        const val PROTECT_GIVEBACK = 0.5
        /** V6.4: el freno de sesión dura 30 min; después empieza una sesión nueva (antes quedaba frenado hasta reiniciar la app,
         *  y como el estado se guarda, seguía frenado incluso al volver a abrirla). */
        const val FRENO_MS = 30 * 60_000L
    }

    var lossStreak = 0
    var winStreak = 0
    var units = 0.0
    var peak = 0.0
    var pauseUntil = 0L
    var pauseKind = ""
    var pauses2 = 0
        private set
    var pausesProtect = 0
        private set
    /** Regla del usuario (pérdida tras racha ≥ 3): solo se cuenta, no frena. */
    var streakBreaks = 0
        private set
    /** v9.21: freno de sesión (montos perdidos; 0 = apagado). Al llegar, deja de operar hasta reiniciar la app. */
    var stopped = false
    var stoppedAt = 0L
    private var winsSincePause = -1
    var pauseMs = PAUSE_MS
        private set

    fun paused(now: Long): Boolean {
        if (stopped && (stoppedAt <= 0L || now - stoppedAt >= FRENO_MS)) resetFreno()
        return stopped || now < pauseUntil
    }

    /** V6.4: sesión nueva (al cumplirse los 30 min del freno o con el botón Reiniciar de la burbuja). */
    fun resetFreno() { stopped = false; stoppedAt = 0L; units = 0.0; peak = 0.0; lossStreak = 0; winStreak = 0; pauseUntil = 0L }

    fun frenoRestanteMin(now: Long): Long = if (!stopped || stoppedAt <= 0L) 0L else ((FRENO_MS - (now - stoppedAt)) / 60_000L + 1).coerceAtLeast(0L)

    fun waitText(now: Long): String = if (stopped) String.format(java.util.Locale.US, "⏹ freno de sesión (%+.2f u) · vuelvo en %d min o toca Reiniciar", units, frenoRestanteMin(now))
    else if (!paused(now)) "" else {
        val s = (pauseUntil - now) / 1000
        String.format(java.util.Locale.US, "⏸ pausa %d:%02d · %s · aprendiendo", s / 60, s % 60,
            if (pauseKind == "proteccion") "protejo la ganancia" else "2 pérdidas seguidas")
    }

    /**
     * Resultado real verificado. [payout] en fracción (0,85). [pause2] y [protect] = interruptores del usuario.
     * Devuelve un evento cuando empieza una pausa (o cuando se rompe una racha ≥ 3, solo para registro).
     */
    fun onResult(win: Boolean, payout: Double, now: Long, pause2: Boolean = true, protect: Boolean = true, stopLoss: Double = 0.0,
                 /** v9.28: resultado de la sesión según el saldo de Olymp (en montos); null = sumar los resultados como antes. */
                 sessionUnits: Double? = null): Event? {
        units = sessionUnits ?: (units + if (win) payout else -1.0)
        if (units > peak) peak = units
        var info: Event? = null
        if (win && winsSincePause >= 0) winsSincePause++
        if (stopLoss > 0 && !stopped && units <= -stopLoss) {
            stopped = true
            stoppedAt = now
            return Event("freno_sesion", String.format(java.util.Locale.US, "Freno de sesión: %+.2f u (límite −%.0f) · paro 30 min y sigo aprendiendo", units, stopLoss))
        }
        if (win) {
            winStreak++; lossStreak = 0
        } else {
            if (winStreak >= 3) { streakBreaks++; info = Event("racha_rota", "Racha de $winStreak ganadas rota (se mide, no frena)") }
            lossStreak++; winStreak = 0
        }
        if (paused(now)) return info
        if (pause2 && !win && lossStreak >= 2) {
            pauseMs = if (winsSincePause == 0) LONG_PAUSE_MS else PAUSE_MS
            pauseUntil = now + pauseMs; pauseKind = "dos_perdidas"; pauses2++; lossStreak = 0; winsSincePause = 0
            return Event("pausa", String.format(java.util.Locale.US, "2 pérdidas seguidas → pausa de %d min (sigo aprendiendo) · sesión %+.2f u", pauseMs / 60_000, units))
        }
        if (protect && peak >= PROTECT_MIN_PEAK && units <= peak * PROTECT_GIVEBACK) {
            val p = peak
            pauseMs = PAUSE_MS
            pauseUntil = now + PAUSE_MS; pauseKind = "proteccion"; pausesProtect++; peak = units; winsSincePause = 0
            return Event("pausa_proteccion", String.format(java.util.Locale.US, "La sesión llegó a %+.2f u y bajó a %+.2f u → pausa de 6 min para proteger la ganancia", p, units))
        }
        return info
    }

    fun status(now: Long): String = String.format(java.util.Locale.US,
        "Pausa inteligente: sesión %+.2f u (pico %+.2f) · pérdidas seguidas %d · pausas por 2 pérdidas %d · por protección %d · rachas ≥3 rotas %d",
        units, peak, lossStreak, pauses2, pausesProtect, streakBreaks) + (if (paused(now)) " · " + waitText(now) else "")
}
