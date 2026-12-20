package co.santiago.senales60s

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Modelo CANDIDATO (v9.5). Corre en sombra: calcula su probabilidad para cada observación y se registra
 * en el historial, pero NUNCA decide ni toca. El campeón (Learner) sigue mandando.
 *
 * Hipótesis que evalúa: aprender solo de etiquetas fiables (sin dudosos, con duración de vela confirmada y,
 * en operaciones reales, con el resultado del saldo de Olymp), sin término de sesgo, con tasa de aprendizaje
 * baja (0,02) y sin ponderar por tamaño del movimiento, predice mejor fuera de muestra que el campeón.
 *
 * Arranca con una copia de los pesos del campeón para esa clave (activo · vela): las diferencias que
 * aparezcan vienen solo de la política de aprendizaje.
 *
 * La promoción a campeón NO es automática: se decide fuera del teléfono con la evaluación cronológica
 * (tools/analisis_senales60s.py, sección 5) y se publica en una versión nueva.
 */
class ShadowModel(val nFeatures: Int = Learner.N_FEATURES) {
    companion object {
        const val VERSION = "cand-1"
        const val LR = 0.02
        const val L2 = 0.01
    }

    val w = DoubleArray(nFeatures)
    var n = 0
        private set
    var initialized = false
        private set

    fun initFrom(weights: DoubleArray, samples: Int = 0) {
        for (i in 0 until nFeatures) w[i] = weights.getOrElse(i) { 0.0 }
        n = samples
        initialized = true
    }

    private fun sigmoid(z: Double) = 1.0 / (1.0 + exp(-z))
    private fun logit(p: Double): Double {
        val q = min(0.98, max(0.02, p))
        return ln(q / (1 - q))
    }

    fun predictUp(pPriorUp: Double, x: DoubleArray): Double {
        var z = logit(pPriorUp)
        for (i in 0 until min(nFeatures, x.size)) z += w[i] * x[i]
        return sigmoid(z)
    }

    /** up = true si el precio terminó arriba de la entrada. */
    fun learn(pPriorUp: Double, x: DoubleArray, up: Boolean) {
        if (x.isEmpty()) return
        val y = if (up) 1.0 else 0.0
        val err = y - predictUp(pPriorUp, x)
        for (i in 0 until min(nFeatures, x.size)) {
            w[i] += LR * (err * x[i] - L2 * w[i])
            w[i] = min(3.0, max(-3.0, w[i]))
        }
        n++
    }

    fun maxAbsDiff(other: DoubleArray): Double {
        var m = 0.0
        for (i in 0 until nFeatures) m = max(m, abs(w[i] - other.getOrElse(i) { 0.0 }))
        return m
    }
}

/**
 * v9.6 · Calibrador de Platt ajustado FUERA del teléfono (tools/experimentos_v96.py, E1) con 663 observaciones limpias
 * del 17–18 oct. Solo informativo: NO decide. Pendiente 0,17 = la probabilidad actual casi no contiene información direccional.
 */
/**
 * v9.10 · Calibrador simétrico (sin término independiente): ya no puede favorecer una dirección.
 * El "platt-1" (A = −0,0892) mandaba el 91 % de las BAJA a clase A y el 89 % de las SUBE a clase B: medía la tendencia
 * bajista del periodo, no ventaja. Ajustado sobre 2.923 resultados limpios, la pendiente sale ≈ 0 (−0,008; fuera de
 * muestra igual que una moneda): la probabilidad del campeón no trae información, así que se fija en 0 (neutral).
 * Se reajustará cuando los datos muestren una pendiente positiva fuera de muestra.
 */
object Calibrator {
    const val VERSION = "platt-2-sim"
    const val A = 0.0
    const val B = 0.0

    fun pUp(pUpChamp: Double): Double {
        val q = kotlin.math.min(0.98, kotlin.math.max(0.02, pUpChamp))
        return 1.0 / (1.0 + kotlin.math.exp(-(A + B * kotlin.math.ln(q / (1 - q)))))
    }

    /** Esperanza por unidad con payout P (en %, p. ej. 95) y probabilidad de acierto p. */
    fun ev(p: Double, payoutPct: Double): Double = p * payoutPct / 100.0 - (1 - p)
}

/**
 * v9.6 · Detector de deterioro CUSUM (E3: 3 % de falsas alarmas en 200 operaciones sin cambio).
 * Sobre operaciones reales verificadas; detecta una caída del acierto de p0 a p0 − 0,08. Solo registra y avisa.
 */
class Cusum(private val p0: Double = 0.51, private val h: Double = 5.0, drop: Double = 0.08) {
    private val p1 = p0 - drop
    var value = 0.0
        private set
    var alarms = 0
        private set

    fun add(win: Boolean): Boolean {
        value = kotlin.math.max(0.0, value + if (win) kotlin.math.ln(p1 / p0) else kotlin.math.ln((1 - p1) / (1 - p0)))
        if (value > h) {
            alarms++
            value = 0.0
            return true
        }
        return false
    }
}

/** Texto visible por accesibilidad: centro vertical y borde izquierdo en pantalla, y app a la que pertenece. */
data class A11yText(val text: String, val cy: Int, val left: Int, val pkg: String = "")

/** Lo que se pudo leer de la barra superior de Olymp por accesibilidad. */
data class OlympTop(val duration: Int?, val payout: Int?, val asset: String?, val expiry: Int? = null, val payoutZero: Boolean = false, val payoutAlt: Int? = null)

/** Reglas puras extraídas de CaptureService para poder probarlas (mismo comportamiento que la v9.4). */
object Rules {
    /** Resultado real por saldo: 1 ganada, 0 perdida, 2 empate (devolución). */
    fun olympResult(balBefore: Double, balAfter: Double): Int {
        val delta = balAfter - balBefore
        val tiny = maxOf(1.0, abs(balBefore) * 0.00001)
        return when {
            delta > tiny -> 1
            delta < -tiny -> 0
            else -> 2
        }
    }

    /** ¿Pérdida real grande? movimiento en contra ≥ k ATR (en cualquier dirección). */
    fun bigLoss(res: Int, dir: Int, entry: Double, exit: Double, atr: Double, k: Double): Boolean {
        if (res != 0 || k <= 0 || atr <= 0 || exit == 0.0) return false
        val moveAgainst = -(exit - entry) * dir
        return moveAgainst >= k * atr
    }

    /** ¿Activar la pausa de refresco? */
    fun shouldRefresh(lossStreak: Int, bigLoss: Boolean, minutes: Double): Boolean =
        (lossStreak >= 2 || bigLoss) && minutes > 0

    /** IC 95 % de Wilson para w aciertos en n. */
    fun wilson(w: Int, n: Int, z: Double = 1.96): Pair<Double, Double> {
        if (n <= 0) return Pair(Double.NaN, Double.NaN)
        val p = w.toDouble() / n
        val den = 1 + z * z / n
        val c = (p + z * z / (2 * n)) / den
        val h = z * kotlin.math.sqrt(p * (1 - p) / n + z * z / (4.0 * n * n)) / den
        return Pair(c - h, c + h)
    }

    /** Busca en textos de la pantalla de Olymp un número cercano al precio de la señal (posible precio de entrada). */
    fun entryCandidate(texts: List<String>, ref: Double, maxRel: Double = 0.01): Double? {
        if (ref <= 0) return null
        val re = Regex("\\d{1,3}(?:[.,]\\d{3})*(?:[.,]\\d{1,6})|\\d+(?:[.,]\\d{1,6})?")
        var best: Double? = null
        for (t in texts) {
            for (m in re.findAll(t)) {
                val raw = m.value
                val v = parseNumber(raw) ?: continue
                val rel = abs(v / ref - 1)
                if (rel <= maxRel && (best == null || rel < abs(best / ref - 1))) best = v
            }
        }
        return best
    }

    private val SKIP_ASSET = listOf("fixed time", "inzone", "forex", "stocks", "operación", "operacion", "inicio", "demo",
        "real", "terminal", "mercado", "ayuda", "inicio", "operaciones", "arriba", "abajo", "cómo operar", "como operar")

    /** Nombre de activo limpio: quita "• 85%" y similares. null si no parece un nombre. */
    /**
     * v9.10: nombres completos conocidos. Olymp a veces corta el nombre ("Compound Ind.."); el corte se resuelve contra
     * esta lista para que no parezca otro activo (antes partía la racha, la memoria de patrones y el estado del activo).
     * Se amplía sola con cada nombre completo que se lee.
     */
    val knownAssets: MutableSet<String> = java.util.Collections.synchronizedSet(linkedSetOf(
        "Compound Index", "Asia Composite Index", "Crypto Composite Index", "Europe Composite Index",
        "Commodity Composite Index", "Altcoin Index", "Halal Market Axis"))

    /**
     * v9.12: diagnóstico de una operación perdida (idea del diario del bot de Python). Margen en ATR del movimiento en contra:
     * < 0,25 mínimo (ruido de lectura/tick) · < 1 ajustado · ≥ 1 amplio. En zona extrema siguiendo el extremo = agotamiento/rebote.
     */
    fun lossDiagnosis(res: Int, dir: Int, entry: Double, exit: Double, atr: Double, zone: String): String {
        if (res != 0) return ""
        val against = (entry - exit) * dir
        val m = if (atr > 0) against / atr else Double.NaN
        val margin = when {
            m.isNaN() -> "sin_atr"
            m < 0.25 -> "minimo"
            m < 1.0 -> "ajustado"
            else -> "amplio"
        }
        val followedExtreme = (zone == "sobrecompra" && dir > 0) || (zone == "sobreventa" && dir < 0)
        return when {
            followedExtreme -> "agotamiento_en_zona($margin)"
            margin == "amplio" -> "reaccion_del_mercado(amplio)"
            else -> "ruido($margin)"
        }
    }

    /** v9.11: tipo de cuenta visible en la parte superior de Olymp ("demo"/"real"), o null si no aparece. */
    fun accountType(items: List<A11yText>, screenH: Int): String? {
        val top = items.filter { it.cy in 1 until (screenH * 0.30).toInt() && (it.pkg.isEmpty() || it.pkg.lowercase().contains("olymp")) }
        val demo = Regex("(?i)\\b(demo|práctica|practica)\\b")
        val real = Regex("(?i)(cuenta real|real account|\\breal\\b)")
        return when {
            top.any { demo.containsMatchIn(it.text) } -> "demo"
            top.any { real.containsMatchIn(it.text) } -> "real"
            else -> null
        }
    }

    fun cleanAssetName(raw: String): String? {
        var t = raw.trim()
        val cut = t.indexOfAny(charArrayOf('•', '·'))
        if (cut >= 0) t = t.substring(0, cut).trim()
        t = t.replace(Regex("\\s*\\d{2,3}\\s?%.*$"), "").trim()
        val truncated = t.endsWith(".") || t.endsWith("…")
        t = t.trimEnd('.', '…', ' ')
        if (t.count { it.isLetter() } < 4 || t.any { it.isDigit() } || t.length > 40) return null
        if (SKIP_ASSET.any { t.lowercase() == it || t.lowercase().startsWith("$it ") }) return null
        if (!Regex("^[A-Za-zÁÉÍÓÚáéíóúÑñ][A-Za-zÁÉÍÓÚáéíóúÑñ .&/()-]{2,39}$").matches(t)) return null
        if (truncated) {
            val low = t.lowercase()
            val full = synchronized(knownAssets) { knownAssets.filter { it.lowercase().startsWith(low) } }
            // Un único nombre conocido que empieza igual: es ese. Si no, se deja el prefijo (estable, no inventa).
            return if (full.size == 1) full[0] else t
        }
        if (t.length >= 6) knownAssets.add(t)
        return t
    }

    /**
     * v9.6: duración, payout y activo desde los textos de accesibilidad de Olymp.
     * Solo se miran textos de la parte superior (30 % de la pantalla). El payout y el activo se buscan en la misma fila
     * que la duración ("Compound Index • 95%  …  5s"); si la duración no aparece, en la fila del primer porcentaje.
     */
    fun parseOlympTop(items: List<A11yText>, screenH: Int): OlympTop {
        val top = items.filter { it.cy in 1 until (screenH * 0.30).toInt() && (it.pkg.isEmpty() || it.pkg.lowercase().contains("olymp")) }
        if (top.isEmpty()) return OlympTop(null, null, null)
        val durRe = Regex("^(\\d{1,3})\\s?([sm])$")
        val pctRe = Regex("(\\d{2,3})\\s?%")
        var dur: Int? = null
        var durY = -1
        for (t in top) {
            val m = durRe.find(t.text.trim()) ?: continue
            val v = m.groupValues[1].toInt() * (if (m.groupValues[2] == "m") 60 else 1)
            if (v in DURATIONS) { dur = v; durY = t.cy; break }
        }
        val rowTol = (screenH * 0.03).toInt()
        val pcts = top.mapNotNull { t -> pctRe.find(t.text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 50..100 }?.let { Pair(it, t) } }
        val pay = (if (durY > 0) pcts.firstOrNull { kotlin.math.abs(it.second.cy - durY) <= rowTol } else null) ?: pcts.minByOrNull { it.second.cy }
        val rowY = if (durY > 0) durY else pay?.second?.cy ?: -1
        var asset: String? = null
        if (rowY > 0) {
            val payLeft = pay?.second?.left ?: Int.MAX_VALUE
            asset = top.filter { kotlin.math.abs(it.cy - rowY) <= rowTol && it.left <= payLeft }
                .mapNotNull { cleanAssetName(it.text) }
                .maxByOrNull { it.count { c -> c.isLetter() } }
        }
        val zero = top.any { kotlin.math.abs(it.cy - rowY) <= rowTol && Regex("(^|\\D)0\\s?%").containsMatchIn(it.text) }
        // v9.8: si la barra de arriba no da un payout válido (p. ej. "0%"), otro porcentaje 50–100 % visible en Olymp
        // (la tarjeta del activo o de la operación) sirve como estimado.
        val alt = if (pay == null) items.filter { it.pkg.isEmpty() || it.pkg.lowercase().contains("olymp") }
            .mapNotNull { t -> pctRe.find(t.text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 50..100 } }.firstOrNull() else null
        return OlympTop(dur, pay?.first, asset, parseExpiry(items, screenH), zero, alt)
    }

    /**
     * v9.7: vencimiento elegido en el panel de abajo de Olymp ("1m", "30s", "2m"), entre el 55 % y el 85 % de la altura.
     * Con una operación abierta el panel muestra la operación y no el selector: devuelve null (no cambia nada).
     */
    fun parseExpiry(items: List<A11yText>, screenH: Int): Int? {
        val re = Regex("^(\\d{1,3})\\s?(s|m|min)$")
        for (t in items) {
            if (t.cy < screenH * 0.55 || t.cy > screenH * 0.85) continue
            if (t.pkg.isNotEmpty() && !t.pkg.lowercase().contains("olymp")) continue
            val m = re.find(t.text.trim()) ?: continue
            val v = m.groupValues[1].toInt() * (if (m.groupValues[2].startsWith("m")) 60 else 1)
            if (v in 5..14_400) return v
        }
        return null
    }

    /** Vencimiento de la operación recién abierta según el tiempo restante que muestra Olymp ("00:59" → 60 s, "00:30" → 30 s). */
    fun tradeExpiryFromDump(texts: List<String>): Int? {
        val re = Regex("^(\\d{2}):(\\d{2})$")
        for (t in texts) {
            val m = re.find(t.trim()) ?: continue
            val secs = m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
            if (secs <= 0 || secs > 14_400) continue
            // Se lee 1,5 s después de abrir: se redondea al vencimiento estándar más cercano por arriba.
            val std = listOf(5, 10, 15, 30, 60, 120, 180, 300, 600, 900, 1800, 3600)
            return std.firstOrNull { it >= secs } ?: secs
        }
        return null
    }

    /** Payout de la operación abierta: ganancia potencial "+Đ 1,700.00" / monto "Đ 2,000.00" (solo si Olymp la muestra). */
    fun tradePayout(texts: List<String>): Int? {
        val money = Regex("(\\d{1,3}(?:[.,;]\\d{3})*(?:[.,;]\\d{2}))")
        for (i in 1 until texts.size) {
            val t = texts[i].trim()
            if (!t.startsWith("+")) continue
            val profit = money.find(t)?.value?.let { parseNumber(it.replace(';', ',')) } ?: continue
            val amount = money.find(texts[i - 1])?.value?.let { parseNumber(it.replace(';', ',')) } ?: continue
            if (amount <= 0) continue
            val pct = (profit / amount * 100).roundToIntSafe()
            if (pct in 50..100) return pct
        }
        return null
    }

    private fun Double.roundToIntSafe(): Int = kotlin.math.round(this).toInt()

    /** Duraciones de vela que ofrece Olymp (s). */
    val DURATIONS = setOf(5, 10, 15, 30, 60, 120, 180, 300, 600, 900)

    /**
     * Duración de vela a partir de textos OCR ("5s", "5 s", "1m", "0 5s"…).
     * Si el número viene pegado a otro carácter (p. ej. el icono de velas leído como "0": "015s"),
     * es ambiguo (15 o 5): se acepta solo si una de las opciones es la duración preferida (la configurada);
     * si no, se devuelve null (lectura fallida, que no cambia nada).
     */
    fun parseDuration(texts: List<String>, prefer: Int): Int? {
        val re = Regex("(\\d{1,4})\\s?(seg|min|s|S|m|M)(?![A-Za-z])")
        var ambiguousHit: Int? = null
        for (raw in texts) {
            val t = raw.trim()
            for (m in re.findAll(t)) {
                val digits = m.groupValues[1]
                val unit = m.groupValues[2].lowercase()
                val mult = if (unit.startsWith("m")) 60 else 1
                val start = m.range.first
                val clean = start == 0 || t[start - 1].isWhitespace() || t[start - 1] in "•·|([{"
                val full = digits.toIntOrNull()?.times(mult)
                if (clean && !digits.startsWith("0") && full != null && full in DURATIONS) return full
                // Pegado a otro carácter o con cero inicial: opciones = sufijos del número.
                val opts = (0 until digits.length).mapNotNull { digits.substring(it).toIntOrNull()?.times(mult) }
                    .filter { it in DURATIONS }.distinct()
                if (opts.size == 1 && !(digits.length > 1 && digits.first() != '0')) return opts[0]
                if (prefer > 0 && prefer in opts) ambiguousHit = prefer
            }
        }
        return ambiguousHit
    }

    /** "1,234.56" / "1.234,56" / "1234.5" → número. */
    fun parseNumber(raw: String): Double? {
        val lastSep = raw.lastIndexOfAny(charArrayOf('.', ','))
        if (lastSep < 0) return raw.toDoubleOrNull()
        // El último separador se toma como decimal; los demás, de miles. La comparación con el precio
        // de referencia (±1 %) descarta las interpretaciones equivocadas.
        val dec = raw.substring(lastSep + 1)
        val intPart = raw.substring(0, lastSep).replace(",", "").replace(".", "")
        return "$intPart.$dec".toDoubleOrNull()
    }
}
