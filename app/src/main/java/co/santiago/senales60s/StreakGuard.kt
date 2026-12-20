package co.santiago.senales60s

/**
 * V2.9 · RACHA PROTEGIDA (idea del usuario): tras ≥ 2 ganadas seguidas, si pierde una, la siguiente va volteada;
 * si la volteada también pierde, pausa (3 min por defecto) y vuelve a empezar. Más de 5 min sin resultados reinicia.
 * Simulada sobre 1.400 operaciones reales del 2 y 3-nov: −32,6 → −2,1 montos (nunca peor en ninguna sesión).
 */
class StreakGuard {
    var streak = 0; private set
    var flipNext = false; private set
    var pauseUntil = 0L; private set
    /** V2.9.1: pérdidas reales seguidas (volteadas o no). */
    var lossRun = 0; private set
    private var lastT = 0L

    fun paused(now: Long) = now < pauseUntil

    /** ¿La próxima operación va volteada? (la consume). */
    fun takeFlip(): Boolean { val f = flipNext; flipNext = false; return f }

    /**
     * Resultado real. Devuelve true si empezó una pausa.
     * V2.9.1: con pause2Ms > 0, dos pérdidas reales seguidas (volteadas o no) también pausan ese tiempo
     * (si la segunda es la volteada, se usa la pausa más larga de las dos).
     */
    fun onResult(win: Boolean, flipped: Boolean, now: Long, pauseMs: Long, pause2Ms: Long = 0L): Boolean {
        if (now - lastT > 300_000L) { streak = 0; flipNext = false; lossRun = 0 }
        lastT = now
        lossRun = if (win) 0 else lossRun + 1
        val two = pause2Ms > 0 && lossRun >= 2
        if (flipped) {
            if (!win) { streak = 0; lossRun = 0; pauseUntil = now + maxOf(pauseMs, if (two) pause2Ms else 0L); return true }
            streak = 1; return false
        }
        if (win) { streak++; return false }
        if (streak >= 2) flipNext = true
        streak = 0
        if (two) { lossRun = 0; flipNext = false; pauseUntil = now + pause2Ms; return true }
        return false
    }
}
