package co.santiago.senales60s

import java.util.Locale

/**
 * V8.6 · GESTOR DE SESIÓN. Reemplaza los frenos por racha («perdió 2 → paro», «cuidando la ganancia», «cambió el
 * mercado»), que en 4.180 operaciones de noviembre no protegían nada (tras 2 pérdidas la siguiente ganó 51 %).
 * Administra la SESIÓN, no cada operación:
 *  1. Arranque libre: siempre acepta al menos [minPerdidas] pérdidas antes de considerar parar.
 *  2. Cosecha: ≥ [lockPct] de acierto con ≥ [lockN] operaciones, o ≥ [meta] unidades → para con alarma.
 *  3. Protector: si llegó a ≥ 2,5 u, ya perdió al menos [minPerdidas] y devuelve [devuelvePct] de lo ganado → para.
 *  4. Tope: ≤ −[tope] unidades → para con alarma.
 *  0. Racha (V8.7.2): al juntar [rachaCosecha] ganadas seguidas → para con alarma (72 sesiones de noviembre:
 *     sesiones en verde 38 % → 51 %, pérdida del mes −52 u → −33 u).
 *  5. Sin ventaja: tras [churnN] operaciones con acierto < [churnPct] → para (evita las 100 operaciones al 50/50).
 * Simulado con las 67 sesiones reales de noviembre: la peor sesión pasa de −22 u a −4 u.
 * Una sesión nueva empieza al reanudar (botón ▶ o AUTO apagar/encender) o tras 30 min sin operar.
 */
class GestorSesion {
    var meta = 3.0; var tope = 3.0; var lockPct = 0.70; var lockN = 8; var minPerdidas = 2
    var devuelvePct = 0.5; var churnN = 20; var churnPct = 0.55
    var rachaCosecha = 3   // V8.7.2: cosecha al juntar estas ganadas seguidas (0 = apagado)
    var racha = 0; private set

    var n = 0; private set
    var ganadas = 0; private set
    var pnl = 0.0; private set
    var pico = 0.0; private set
    var inicioT = 0L; private set
    var ultOpT = 0L; private set
    var parado = ""; private set
    var paradoT = 0L; private set
    var alarmaPendiente = false
    val historial = ArrayList<String>()   // sesiones cerradas (resumen)

    fun perdidas() = n - ganadas
    fun acierto() = if (n == 0) Double.NaN else ganadas.toDouble() / n

    @Synchronized fun registrar(t: Long, gano: Boolean, payout: Double) {
        if (ultOpT > 0 && t - ultOpT > 30 * 60_000L) nueva(t, "30 min sin operar")
        if (inicioT == 0L) inicioT = t
        ultOpT = t; n++; if (gano) { ganadas++; pnl += payout; racha++ } else { pnl -= 1.0; racha = 0 }
        if (pnl > pico) pico = pnl
        if (parado.isNotEmpty()) return
        val motivo = evaluar()
        if (motivo != null) { parado = motivo; paradoT = t; alarmaPendiente = true }
    }

    fun evaluar(): String? {
        val ac = acierto()
        if (rachaCosecha > 0 && racha >= rachaCosecha) return String.format(Locale.US, "🎯 RACHA: %d ganadas seguidas · %+.2f u (%d de %d)", racha, pnl, ganadas, n)
        if (n >= lockN && ac >= lockPct) return String.format(Locale.US, "🎯 COSECHA: %d de %d (%.0f %%) · %+.2f u", ganadas, n, ac * 100, pnl)
        if (pnl >= meta) return String.format(Locale.US, "🎯 META: %+.2f u (%d de %d)", pnl, ganadas, n)
        if (pico >= 2.5 && perdidas() >= minPerdidas && pnl <= pico * (1 - devuelvePct)) return String.format(Locale.US, "🛡 PROTEGE: llegó a %+.2f u y devolvió la mitad (%+.2f u)", pico, pnl)
        if (perdidas() >= minPerdidas && pnl <= -tope) return String.format(Locale.US, "⛔ TOPE: %+.2f u (%d de %d)", pnl, ganadas, n)
        if (n >= churnN && ac < churnPct) return String.format(Locale.US, "⚖ SIN VENTAJA HOY: %d de %d (%.0f %%) tras %d operaciones", ganadas, n, ac * 100, n)
        return null
    }

    @Synchronized fun bloqueo(): String? = parado.ifEmpty { null }

    @Synchronized fun nueva(t: Long, por: String) {
        if (n > 0) { historial.add(resumen() + " · cerró: " + (parado.ifEmpty { por })); while (historial.size > 30) historial.removeAt(0) }
        n = 0; ganadas = 0; pnl = 0.0; pico = 0.0; racha = 0; inicioT = t; ultOpT = 0L; parado = ""; paradoT = 0L; alarmaPendiente = false
    }

    fun resumen(): String = if (n == 0) "sesión sin operaciones" else
        String.format(Locale.US, "%d/%d (%.0f %%) %+.2f u", ganadas, n, acierto() * 100, pnl)

    /** Línea mínima para la tarjeta. */
    fun linea(): String = (if (n == 0) "🎯 0 ops" else String.format(Locale.US, "🎯 %d/%d %+.1fu", ganadas, n, pnl)) +
        (if (parado.isNotEmpty()) " · ⏸ " + parado.substringBefore(":") else String.format(Locale.US, " · meta +%.0f tope −%.0f", meta, tope))
}
