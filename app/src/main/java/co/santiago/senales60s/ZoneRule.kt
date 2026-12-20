package co.santiago.senales60s

/**
 * v9.11 · REGLA DE ZONA EXTREMA (sobrecompra / sobreventa), pedida por el usuario. Interruptor "zonaInversa".
 *
 * Zona: sobrecompra si RSI 14 > 70, estocástico %K > 85 o el precio está sobre la banda superior de Bollinger;
 * sobreventa con los extremos contrarios. Si aparecen señales de ambas a la vez, se trata como zona normal.
 * Un "episodio" de zona dura mientras siga el extremo y termina tras 60 s seguidos en zona normal
 * (o al pasar al extremo contrario, que abre un episodio nuevo).
 *
 * Dentro de un episodio:
 *  1. PRIMERA: se opera la dirección que marca el motor (tendencia, indicadores y lo aprendido).
 *  2. Si la primera gana, se sigue operando normal.
 *  3. Si la primera pierde y esa pérdida NO cortó una racha ganadora (si la cortó, manda el reanálisis):
 *     INVERSA, una sola operación en la dirección contraria a la primera para validar la dirección.
 *  4. Si la inversa gana, la dirección queda VALIDADA: solo se operan señales en esa dirección hasta que acabe el episodio.
 *     Si la inversa pierde: no se opera más en ese episodio (sin dirección clara).
 *
 * El monto nunca cambia (no es martingala). Solo cuentan resultados reales verificados por el saldo de Olymp.
 * Evidencia al implementarla (historial hasta el 25-oct): seguir el extremo acertó 46 % en reales y girar en el extremo
 * 46–47 % en fantasmas; la regla queda registrada (rol_zona) para medir si la inversa mejora con datos nuevos.
 */
class ZoneRule {
    enum class Zone(val label: String) { NORMAL("normal"), SOBRECOMPRA("sobrecompra"), SOBREVENTA("sobreventa") }

    data class Decision(val dir: Int, val role: String, val why: String)

    var zone = Zone.NORMAL
        private set
    var episode = 0
        private set
    /** v9.27: cuándo empezó el episodio de zona extrema actual (0 = zona normal). */
    var episodeStartT = 0L
        private set
    fun secondsInZone(now: Long): Long = if (zone == Zone.NORMAL || episodeStartT == 0L) -1L else (now - episodeStartT) / 1000
    private var lastExtremeT = 0L
    private var firstDir = 0
    private var firstResult = -1      // -1 pendiente · 1 ganó · 0 perdió
    private var inverseDir = 0
    private var inverseResult = -1
    var inverseCount = 0
        private set
    var inverseWins = 0
        private set

    companion object {
        const val END_MS = 60_000L

        fun classify(rsi: Double, k: Double, pb: Double): Zone {
            val ob = (!rsi.isNaN() && rsi > 70) || (!k.isNaN() && k > 85) || (!pb.isNaN() && pb > 1)
            val os = (!rsi.isNaN() && rsi < 30) || (!k.isNaN() && k < 15) || (!pb.isNaN() && pb < -1)
            return when {
                ob && !os -> Zone.SOBRECOMPRA
                os && !ob -> Zone.SOBREVENTA
                else -> Zone.NORMAL
            }
        }
    }

    /** Llamar en cada lectura con la zona del momento. */
    fun update(z: Zone, now: Long) {
        if (z != Zone.NORMAL) {
            if (z != zone) { startEpisode(z); episodeStartT = now }
            lastExtremeT = now
        } else if (zone != Zone.NORMAL && now - lastExtremeT > END_MS) {
            zone = Zone.NORMAL
            episodeStartT = 0L
            resetEpisode()
        }
    }

    private fun startEpisode(z: Zone) {
        zone = z
        episode++
        resetEpisode()
    }

    private fun resetEpisode() {
        firstDir = 0
        firstResult = -1
        inverseDir = 0
        inverseResult = -1
    }

    /** Qué hacer con una señal operable en dirección [signalDir]. dir = 0: no operar. */
    fun decide(signalDir: Int): Decision {
        if (zone == Zone.NORMAL) return Decision(signalDir, "", "")
        val z = zone.label
        return when {
            firstDir == 0 -> Decision(signalDir, "primera", "primera operación en $z: sigue al motor")
            firstResult == -1 -> Decision(0, "esperando", "esperando el resultado de la primera en $z")
            firstResult == 1 -> Decision(signalDir, "tras_acierto", "la primera en $z ganó: se opera normal")
            inverseDir == 0 -> Decision(-firstDir, "inversa", "la primera en $z perdió: operación inversa para validar dirección")
            inverseResult == -1 -> Decision(0, "esperando", "esperando el resultado de la inversa en $z")
            inverseResult == 1 && signalDir == inverseDir -> Decision(signalDir, "validada", "dirección validada en $z")
            inverseResult == 1 -> Decision(0, "contra_validada", "la señal va contra la dirección validada en $z")
            else -> Decision(0, "sin_direccion", "primera e inversa perdieron en $z: no opero hasta que salga de la zona")
        }
    }

    /** La operación se tocó de verdad en Olymp. */
    fun onTapped(role: String, dir: Int, ep: Int) {
        if (ep != episode) return
        when (role) {
            "primera" -> { firstDir = dir; firstResult = -1 }
            "inversa" -> { inverseDir = dir; inverseResult = -1; inverseCount++ }
        }
    }

    /**
     * Resultado real verificado de una operación de este episodio. [brokeStreak] = esa pérdida cortó una racha ganadora
     * (activa el reanálisis): entonces no se hace inversa y la próxima operación en la zona vuelve a ser "primera".
     */
    fun onResult(role: String, ep: Int, win: Boolean, brokeStreak: Boolean) {
        if (ep != episode || zone == Zone.NORMAL) return
        when (role) {
            "primera" -> if (!win && brokeStreak) resetEpisode() else firstResult = if (win) 1 else 0
            "inversa" -> { inverseResult = if (win) 1 else 0; if (win) inverseWins++ }
        }
    }

    /** Resultado sin verificar (sin saldo, empate o dudoso): la operación no cuenta y se puede repetir el paso. */
    fun onUnverified(role: String, ep: Int) {
        if (ep != episode) return
        when (role) {
            "primera" -> { firstDir = 0; firstResult = -1 }
            "inversa" -> { inverseDir = 0; inverseResult = -1 }
        }
    }

    fun status(): String = when {
        zone == Zone.NORMAL -> "zona normal"
        else -> "${zone.label} (episodio $episode): " + decide(0).let { if (it.role == "primera") "sin operar aún" else it.why }
    }
}
