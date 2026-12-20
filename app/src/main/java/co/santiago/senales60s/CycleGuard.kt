package co.santiago.senales60s

/**
 * v9.26 · CICLOS DE OPERACIÓN (pedido por el usuario).
 *
 * Historial: el acierto cae a lo largo de la sesión (operaciones 1–10: 62 %; 11–30: 47 %) y después de una pausa la
 * app vuelve a arrancar bien. Regla del usuario:
 *  - Después de [size] operaciones reales (8), pausa de [pauseMs] (5 min) y vuelve a operar.
 *  - Si esa operación de prueba PIERDE → otra pausa de 5 min y vuelve a probar (las veces que haga falta).
 *  - Si GANA → sigue operando normal y empieza un ciclo nuevo de 8.
 * Durante las pausas sigue aprendiendo y midiendo fantasmas. El monto nunca cambia.
 */
class CycleGuard {
    data class Event(val kind: String, val text: String)

    var count = 0
    var probing = false
    var until = 0L
    var cycles = 0
    var probeFails = 0

    fun paused(now: Long) = now < until

    /** Resultado real verificado. Devuelve un evento cuando empieza una pausa o termina la prueba. */
    fun onResult(win: Boolean, now: Long, size: Int, pauseMs: Long): Event? {
        if (probing) {
            return if (win) {
                probing = false; count = 0
                Event("ciclo_reanuda", "Prueba tras la pausa: ganada → sigo operando normal (ciclo nuevo de $size)")
            } else {
                probeFails++; until = now + pauseMs
                Event("ciclo_prueba_fallida", "Prueba tras la pausa: perdida → otra pausa de ${pauseMs / 60_000} min y vuelvo a probar")
            }
        }
        count++
        if (size > 0 && count >= size) {
            cycles++; probing = true; count = 0; until = now + pauseMs
            return Event("ciclo_fin", "Fin del ciclo de $size operaciones → pausa de ${pauseMs / 60_000} min y vuelvo con una operación de prueba")
        }
        return null
    }

    fun waitText(now: Long): String {
        val s = maxOf(0L, (until - now) / 1000)
        return String.format(java.util.Locale.US, "🔄 %s · vuelvo en %d:%02d · aprendiendo",
            if (probeFails > 0 && probing) "prueba fallida" else "fin de ciclo", s / 60, s % 60)
    }

    fun cardText(size: Int): String = if (probing) "🔄 prueba" else "ciclo ${count}/$size"

    fun reset() { count = 0; probing = false; until = 0L }
}
