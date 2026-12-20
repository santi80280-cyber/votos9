package co.santiago.senales60s

/**
 * v9.9 · REANÁLISIS DESPUÉS DE UNA RACHA GANADORA INTERRUMPIDA (máquina de estados pura, probada en JVM).
 *
 * Disparo: una operación REAL con resultado VERIFICADO por Olymp termina en pérdida justo después de ≥ N ganadas
 * verificadas seguidas (N configurable, 2 por defecto) en el mismo contexto (activo · vela · vencimiento).
 * Mientras dura: el modo Auto no opera. No se borra nada: historial, huellas, probabilidades originales, campeón,
 * candidato, calibrador y memoria de patrones se conservan. Lo que se "reinicia" es el contexto operativo:
 * se exigen 2 min de lectura fresca y limpia del mercado antes de volver a evaluar oportunidades.
 *
 * Estados finales posibles (registrados con explicación): REANALISIS_COMPLETADO, DATOS_INSUFICIENTES,
 * CAMBIO_DE_REGIMEN_POSIBLE, MODELO_DEGRADADO, ERROR_DE_DATOS, SIN_VENTAJA_DEMOSTRADA,
 * LISTO_PARA_EVALUAR_NUEVA_OPORTUNIDAD. Terminar no obliga a operar: después se aplican las reglas normales.
 *
 * Control de ciclos: solo se dispara con una racha NUEVA de N ganadas; espera mínima de 3 min entre reanálisis;
 * a lo sumo 2 extensiones por cambio de régimen; suspensión máxima 10 min (luego se registra y se libera).
 */
class Reanalysis(var winsToArm: Int = 2) {
    companion object {
        /** v9.10: segundos de lectura limpia y fresca exigidos antes de cerrar el reanálisis (antes 60). */
        const val FRESH_S = 120
    }
    enum class State { NORMAL, REANALIZANDO }

    data class Snapshot(val dataOk: Boolean, val freshSeconds: Int, val atrNow: Double, val guardAlarm: Boolean,
                        val realCusumAlarm: Boolean, val evCal: Double, val patternN: Int, val patternPUp: Double)

    data class Event(val id: Int, val startT: Long, val endT: Long, val context: String, val streak: Int,
                     val result: String, val explanation: String)

    var state = State.NORMAL
        private set
    var winStreak = 0
        private set
    var lossStreak = 0
        private set
    var maxWinStreak = 0
        private set
    var maxLossStreak = 0
        private set
    var activations = 0
        private set
    var lastResult = ""
        private set
    var lastExplanation = ""
        private set
    private var context = ""
    private var startT = 0L
    private var lastEndT = -10_000_000L
    private var extensions = 0
    private var holdUntil = 0L
    private var streakAtTrigger = 0
    private var atrStreak = 0.0
    private var atrN = 0
    val events = ArrayList<Event>()

    val suspended: Boolean get() = state == State.REANALIZANDO

    /** Resultado de una operación real verificada. Devuelve true si se activa el reanálisis. */
    fun onVerified(win: Boolean, ctx: String, atrAtEntry: Double, now: Long): Boolean {
        if (ctx != context) {
            // Otro contexto operativo: las rachas no se mezclan.
            context = ctx
            winStreak = 0
            lossStreak = 0
            atrStreak = 0.0
            atrN = 0
        }
        if (win) {
            winStreak++
            lossStreak = 0
            maxWinStreak = maxOf(maxWinStreak, winStreak)
            if (atrAtEntry > 0) { atrStreak += atrAtEntry; atrN++ }
            return false
        }
        lossStreak++
        maxLossStreak = maxOf(maxLossStreak, lossStreak)
        val streak = winStreak
        winStreak = 0
        val armed = winsToArm > 0 && streak >= winsToArm && state == State.NORMAL && now - lastEndT >= 180_000L
        val atrRef = if (atrN > 0) atrStreak / atrN else 0.0
        atrStreak = 0.0
        atrN = 0
        if (!armed) return false
        state = State.REANALIZANDO
        startT = now
        extensions = 0
        holdUntil = 0L
        streakAtTrigger = streak
        atrRefForCheck = atrRef
        activations++
        lastResult = ""
        lastExplanation = "Racha de $streak ganadas interrumpida: reviso el mercado con datos frescos antes de seguir"
        return true
    }

    private var atrRefForCheck = 0.0

    /**
     * Llamar en cada ciclo mientras está REANALIZANDO. Devuelve el estado final cuando termina, o null si sigue.
     * requireEdge = true: con esperanza calibrada ≤ 0 no se libera (por defecto falso: la decisión normal ya no exige ventaja).
     */
    fun step(s: Snapshot, now: Long, requireEdge: Boolean = false): String? {
        if (state != State.REANALIZANDO) return null
        if (now < holdUntil) return null
        val elapsed = now - startT
        if (elapsed > 600_000L) return finish(now, "LISTO_PARA_EVALUAR_NUEVA_OPORTUNIDAD",
            "Se alcanzó la suspensión máxima (10 min); se vuelve a evaluar con las reglas normales")
        if (!s.dataOk) {
            lastResult = "ERROR_DE_DATOS"
            lastExplanation = "Datos no válidos (duración, activo o precio): espero a que se recuperen"
            return null
        }
        if (s.freshSeconds < FRESH_S) {
            if (elapsed > 300_000L) {
                lastResult = "DATOS_INSUFICIENTES"
                lastExplanation = "Todavía no hay ${FRESH_S / 60} min de lectura limpia del mercado después de la pérdida"
            }
            return null
        }
        if (s.realCusumAlarm) {
            holdUntil = now + 300_000L
            lastResult = "MODELO_DEGRADADO"
            lastExplanation = "El detector de deterioro de las operaciones reales está en alarma: espero 5 min"
            if (extensions++ >= 2) return finish(now, "MODELO_DEGRADADO", lastExplanation + " (se libera tras el máximo de extensiones)")
            return null
        }
        val ratio = if (atrRefForCheck > 0 && s.atrNow > 0) s.atrNow / atrRefForCheck else 1.0
        if (s.guardAlarm || ratio < 0.6 || ratio > 1.6) {
            if (extensions < 2) {
                extensions++
                holdUntil = now + 120_000L
                lastResult = "CAMBIO_DE_REGIMEN_POSIBLE"
                lastExplanation = String.format(java.util.Locale.US,
                    "La volatilidad cambió (%.2f× la de la racha) o la guardia de régimen está activa: espero 2 min más", ratio)
                return null
            }
            return finish(now, "CAMBIO_DE_REGIMEN_POSIBLE", "Se mantiene el posible cambio de régimen; se vuelve a las reglas normales con aviso")
        }
        val pat = if (s.patternN >= 10) String.format(java.util.Locale.US, " · patrones parecidos: %d, subieron %.0f %%", s.patternN, s.patternPUp * 100) else " · pocos patrones parecidos"
        // v9.10: el cierre depende de datos, volatilidad y deterioro, no de la esperanza calibrada (antes dependía de si la
        // señal del momento era SUBE o BAJA). La esperanza solo se muestra; solo frena si se pidió "exigir ventaja".
        if (requireEdge && s.evCal <= 0.0) {
            lastResult = "SIN_VENTAJA_DEMOSTRADA"
            lastExplanation = "Esperanza calibrada ≤ 0: espero una oportunidad con ventaja$pat"
            return null
        }
        return finish(now, "LISTO_PARA_EVALUAR_NUEVA_OPORTUNIDAD",
            String.format(java.util.Locale.US, "Mercado sin cambios medibles (volatilidad %.2f× la de la racha; %d s de lectura limpia)%s",
                ratio, s.freshSeconds, pat))
    }

    private fun finish(now: Long, result: String, why: String): String {
        state = State.NORMAL
        lastEndT = now
        lastResult = result
        lastExplanation = why
        events.add(Event(activations, startT, now, context, streakAtTrigger, result, why))
        return result
    }
}
