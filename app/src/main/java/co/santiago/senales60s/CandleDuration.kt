package co.santiago.senales60s

import kotlin.math.abs
import kotlin.math.max

/**
 * Estado de la duración de vela (v9.5, hipótesis H1).
 * Solo CONFIRMADA permite operar en automático y aprender.
 */
enum class DurState(val label: String, val short: String) {
    CONFIRMADA("DURACIÓN CONFIRMADA", "confirmada"),
    CONFIGURADA("DURACIÓN CONFIGURADA, NO CONFIRMADA", "configurada_no_confirmada"),
    DESCONOCIDA("DURACIÓN DESCONOCIDA", "desconocida"),
    CONTRADICTORIA("DURACIÓN CONTRADICTORIA", "contradictoria")
}

data class DurStatus(
    val state: DurState,
    /** Duración que usa el motor ahora (s). */
    val active: Int,
    /** De dónde sale: pantalla, cadencia, recordada, ajuste. */
    val source: String,
    /** 0–1: qué tan respaldada está. */
    val confidence: Double,
    /** Explicación para el diagnóstico. */
    val detail: String,
    /** Duración confirmada que debe recordarse para próximas sesiones (0 = nada que recordar). */
    val toRemember: Int
) {
    val ok: Boolean get() = state == DurState.CONFIRMADA
}

/**
 * Mide cada cuánto se forma una vela nueva mirando el gráfico, sin depender del OCR.
 * Hay vela nueva cuando la vela que era la última pasa a ser la penúltima: la apertura de la penúltima
 * actual coincide con la apertura que tenía la última en el cuadro anterior, y la última tiene otra apertura.
 * Los intervalos entre esos eventos deben ser compatibles con la duración declarada.
 */
class CandleClock(private val windowMs: Long = 240_000L, private val maxIntervals: Int = 40) {
    private var prevLastOpen = Double.NaN
    private var lastEventT = 0L
    private val events = ArrayDeque<Pair<Long, Double>>() // (hora del evento, intervalo en s)

    enum class Verdict { INSUFICIENTE, CONSISTENTE, INCIERTO, CONTRADICE }

    fun reset() {
        prevLastOpen = Double.NaN
        lastEventT = 0L
        events.clear()
    }

    /**
     * lastOpen / prevOpen: apertura (en precio) de la última y la penúltima vela de este cuadro.
     * tol: diferencia mínima de precio para considerar que dos aperturas son distintas (≈ 2–3 px).
     */
    fun feed(t: Long, lastOpen: Double, prevOpen: Double, tol: Double) {
        if (lastOpen.isNaN() || prevOpen.isNaN() || tol <= 0) return
        val ref = prevLastOpen
        if (ref.isNaN()) {
            prevLastOpen = lastOpen
            return
        }
        if (abs(lastOpen - ref) > tol) {
            if (abs(prevOpen - ref) <= tol) {
                // La que era la última ahora es la penúltima: se formó exactamente una vela nueva.
                if (lastEventT > 0) {
                    val iv = (t - lastEventT) / 1000.0
                    if (iv in 0.5..400.0) events.addLast(Pair(t, iv))
                }
                lastEventT = t
            } else {
                // Saltaron varias velas, cambió el activo o el usuario movió el gráfico: no se cuenta.
                lastEventT = 0L
            }
            prevLastOpen = lastOpen
        }
        while (events.isNotEmpty() && (t - events.first().first > windowMs || events.size > maxIntervals)) events.removeFirst()
    }

    fun intervals(): List<Double> = events.map { it.second }

    /** Intervalo mediano (s) o NaN. */
    fun median(): Double {
        val s = intervals().sorted()
        if (s.isEmpty()) return Double.NaN
        return s[s.size / 2]
    }

    fun check(declared: Int, minN: Int = 8): Verdict {
        val iv = intervals()
        if (iv.size < minN || declared <= 0) return Verdict.INSUFICIENTE
        val d = declared.toDouble()
        // Margen amplio: los cuadros llegan cada 1–2 s y una vela nueva muy pequeña puede detectarse tarde.
        val shortLim = d - max(2.5, 0.5 * d)
        val nearTol = max(2.0, 0.3 * d)
        val shortFrac = iv.count { it < shortLim }.toDouble() / iv.size
        val nearFrac = iv.count { abs(it - d) <= nearTol }.toDouble() / iv.size
        return when {
            shortFrac >= 0.3 -> Verdict.CONTRADICE          // velas más cortas que lo declarado
            nearFrac >= 0.25 -> Verdict.CONSISTENTE
            nearFrac < 0.1 && iv.size >= minN + 2 -> Verdict.CONTRADICE // velas más largas
            else -> Verdict.INCIERTO
        }
    }
}

/**
 * Decide la duración de vela activa y su estado a partir de:
 *  - lecturas OCR de la franja superior (una lectura fallida NO es evidencia de cambio);
 *  - la cadencia observada de formación de velas (CandleClock);
 *  - la última duración confirmada en sesiones anteriores (remembered) y el ajuste del usuario (configured).
 */
class CandleDuration(private var configured: Int, private var remembered: Int) {
    /** El usuario confirmó en Ajustes que usa la duración configurada (v9.5.1). Sigue sujeto a la pantalla y la cadencia. */
    var userConfirmed = false
    val clock = CandleClock()
    private var ocrValue = 0
    private var ocrCount = 0
    private var ocrMisses = 0
    private var sessionConfirmed = 0
    private var sessionSource = ""

    fun setConfigured(v: Int) { configured = v }
    fun setRemembered(v: Int) { remembered = v }

    /** Resultado de un intento de OCR (null = no se pudo leer). */
    fun onOcr(v: Int?) {
        if (v == null) {
            ocrMisses++
            return
        }
        if (v == ocrValue) ocrCount++ else {
            ocrValue = v
            ocrCount = 1
        }
    }

    private var a11yValue = 0
    private var a11yCount = 0

    /** v9.6: duración leída directo de Olymp por accesibilidad (null = no disponible; no cambia nada). */
    fun onA11y(v: Int?) {
        if (v == null) return
        if (v == a11yValue) a11yCount++ else { a11yValue = v; a11yCount = 1 }
    }

    fun evaluate(): DurStatus {
        val base = if (remembered > 0) remembered else configured
        // 0. Lectura directa de Olymp (2 lecturas iguales seguidas): la fuente más fiable.
        if (a11yValue > 0 && a11yCount >= 2 && sessionConfirmed != a11yValue && clock.check(a11yValue) != CandleClock.Verdict.CONTRADICE) {
            if (sessionConfirmed > 0) clock.reset()
            sessionConfirmed = a11yValue
            sessionSource = "accesibilidad"
        }
        // 1. ¿Hay una lectura de pantalla firme?
        val ocrFirm = ocrValue > 0 && (ocrCount >= 2 || (ocrCount >= 1 && ocrValue == remembered))
        // 2. Cambio de duración: la pantalla insiste en un valor distinto del confirmado.
        if (sessionConfirmed > 0 && ocrValue > 0 && ocrValue != sessionConfirmed && sessionSource != "accesibilidad") {
            if (ocrCount >= 3 && clock.check(ocrValue) != CandleClock.Verdict.CONTRADICE) {
                sessionConfirmed = ocrValue
                sessionSource = "pantalla"
                clock.reset()
            } else {
                return DurStatus(
                    DurState.CONTRADICTORIA, sessionConfirmed, sessionSource, 0.3,
                    "La pantalla muestra ${ocrValue} s pero lo confirmado era ${sessionConfirmed} s; esperando más lecturas",
                    0
                )
            }
        }
        if (sessionConfirmed == 0 && ocrFirm) {
            sessionConfirmed = ocrValue
            sessionSource = "pantalla"
        }
        if (sessionConfirmed == 0 && clock.check(base) == CandleClock.Verdict.CONSISTENTE) {
            sessionConfirmed = base
            sessionSource = "cadencia"
        }
        if (sessionConfirmed == 0 && userConfirmed && configured > 0 && clock.check(configured) != CandleClock.Verdict.CONTRADICE &&
            !(ocrValue > 0 && ocrValue != configured && ocrCount >= 2)
        ) {
            sessionConfirmed = configured
            sessionSource = "usuario"
        }
        val med = clock.median()
        val medTxt = if (med.isNaN()) "" else String.format(java.util.Locale.US, " · cadencia observada ≈ %.1f s (%d velas)", med, clock.intervals().size)
        if (sessionConfirmed > 0) {
            val v = clock.check(sessionConfirmed)
            if (v == CandleClock.Verdict.CONTRADICE) {
                return DurStatus(
                    DurState.CONTRADICTORIA, sessionConfirmed, sessionSource, 0.2,
                    "Se declaró ${sessionConfirmed} s pero las velas se forman a otro ritmo$medTxt. Revisa la duración en Olymp y en Ajustes",
                    0
                )
            }
            val conf = when {
                sessionSource == "accesibilidad" -> 1.0
                sessionSource == "pantalla" && v == CandleClock.Verdict.CONSISTENTE -> 1.0
                sessionSource == "pantalla" -> 0.85
                sessionSource == "usuario" && v == CandleClock.Verdict.CONSISTENTE -> 0.9
                sessionSource == "usuario" -> 0.7
                else -> 0.75
            }
            val by = when (sessionSource) {
                "accesibilidad" -> "Olymp (lectura directa)"
                "pantalla" -> "la pantalla"
                "usuario" -> "ti en Ajustes" + if (v == CandleClock.Verdict.CONSISTENTE) " y el ritmo de las velas" else ""
                else -> "la cadencia de las velas"
            }
            return DurStatus(
                DurState.CONFIRMADA, sessionConfirmed, sessionSource, conf,
                "Velas de ${sessionConfirmed} s confirmadas por $by$medTxt",
                if (sessionSource == "pantalla" || sessionSource == "accesibilidad") sessionConfirmed else 0
            )
        }
        val ocrPending = ocrValue > 0
        if (ocrPending && clock.check(ocrValue) == CandleClock.Verdict.CONTRADICE) {
            return DurStatus(DurState.CONTRADICTORIA, ocrValue, "pantalla", 0.2,
                "La pantalla dice ${ocrValue} s pero las velas se forman a otro ritmo$medTxt", 0)
        }
        if (clock.check(base) == CandleClock.Verdict.CONTRADICE) {
            return DurStatus(DurState.CONTRADICTORIA, if (ocrPending) ocrValue else base, if (ocrPending) "pantalla" else if (remembered > 0) "recordada" else "ajuste", 0.2,
                "La duración ${base} s no coincide con el ritmo de las velas$medTxt. Revisa la duración en Olymp y en Ajustes", 0)
        }
        return if (ocrPending || remembered > 0) {
            val act = if (ocrPending) ocrValue else remembered
            DurStatus(DurState.CONFIGURADA, act, if (ocrPending) "pantalla" else "recordada", 0.5,
                "Velas de ${act} s " + (if (ocrPending) "leídas una vez en pantalla" else "confirmadas en una sesión anterior") + ", aún sin confirmar en esta sesión$medTxt", 0)
        } else {
            DurStatus(DurState.DESCONOCIDA, configured, "ajuste", 0.1,
                "No he podido leer la duración ni confirmarla con el ritmo de las velas; uso el ajuste (${configured} s)$medTxt", 0)
        }
    }
}
