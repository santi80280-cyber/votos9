package co.santiago.senales60s

/** Estados de un dato leído de Olymp (v9.6). */
enum class DataState(val short: String, val label: String) {
    CONFIRMADO("confirmado", "confirmado"),
    ESTIMADO("estimado", "estimado (solo imagen)"),
    MANUAL("manual", "elegido en Ajustes"),
    DESCONOCIDO("desconocido", "desconocido"),
    CONTRADICTORIO("contradictorio", "contradictorio")
}

data class PayoutStatus(val value: Double, val state: DataState, val source: String, val detail: String)
data class AssetStatus(val name: String?, val state: DataState, val source: String, val detail: String)

/**
 * Payout: accesibilidad (lectura directa de Olymp, confirmada con 2 lecturas iguales seguidas) > OCR de la imagen > ajuste.
 * Si la accesibilidad y la imagen discrepan 3 veces seguidas, el estado es CONTRADICTORIO (se usa el de accesibilidad).
 */
class PayoutState {
    private var a11yLast: Int? = null
    private var a11yCount = 0
    private var confirmed: Int? = null
    private var disagree = 0
    private var trade: Int? = null
    var zeroShown = false
    private var altLast: Int? = null
    private var altCount = 0
    /** Payout de la última operación de una sesión anterior (recordado), usado solo como estimado. */
    var remembered: Int? = null

    /** v9.8: otro porcentaje visible en Olymp cuando la barra no da uno válido (2 lecturas iguales = estimado). */
    fun onAlt(v: Int?) {
        if (v == null) return
        if (v == altLast) altCount++ else { altLast = v; altCount = 1 }
    }

    /** Payout de una operación abierta según Olymp (ganancia ÷ monto): la referencia más directa. */
    fun onTrade(v: Int?) {
        if (v != null && v in 50..100) trade = v
    }

    fun onA11y(v: Int?) {
        if (v == null) return
        if (v == a11yLast) a11yCount++ else { a11yLast = v; a11yCount = 1 }
        if (a11yCount >= 2) confirmed = v
    }

    fun status(ocr: Int?, fallback: Double): PayoutStatus {
        val c = confirmed
        val t = trade
        if (c == null && t != null) {
            return PayoutStatus(t.toDouble(), DataState.CONFIRMADO, "operación",
                "Payout $t % de la última operación según Olymp" + if (zeroShown) " (la barra de arriba muestra 0 %)" else "")
        }
        if (c != null) {
            disagree = if (ocr != null && ocr != c) disagree + 1 else 0
            return if (disagree >= 3) PayoutStatus(c.toDouble(), DataState.CONTRADICTORIO, "accesibilidad",
                "Olymp dice $c % pero la imagen dice $ocr %")
            else PayoutStatus(c.toDouble(), DataState.CONFIRMADO, "accesibilidad", "Payout $c % leído directo de Olymp")
        }
        if (ocr != null) return PayoutStatus(ocr.toDouble(), DataState.ESTIMADO, "imagen", "Payout $ocr % leído de la imagen (sin confirmar)")
        val a = altLast
        if (a != null && altCount >= 2) return PayoutStatus(a.toDouble(), DataState.ESTIMADO, "Olymp (otra parte de la pantalla)",
            "Payout $a % visto en otra parte de Olymp" + if (zeroShown) " (la barra de arriba muestra 0 %)" else "")
        val r = remembered
        if (r != null) return PayoutStatus(r.toDouble(), DataState.ESTIMADO, "última operación anterior", "Payout $r % de la última operación (sesión anterior)")
        return PayoutStatus(fallback, DataState.DESCONOCIDO, "ajuste", "Payout desconocido: uso el de Ajustes (${fallback.toInt()} %)")
    }
}

/**
 * Activo: accesibilidad (2 lecturas iguales seguidas) > imagen (3 lecturas iguales) > elegido en Ajustes.
 * Si el detectado no coincide con el elegido en Ajustes, CONTRADICTORIO. Sin ninguno, DESCONOCIDO.
 * Nunca se deduce el activo por la magnitud del precio.
 */
class AssetState {
    private var a11yLast: String? = null
    private var a11yCount = 0
    private var confirmed: String? = null

    fun onA11y(name: String?) {
        if (name.isNullOrBlank()) return
        if (name.equals(a11yLast, ignoreCase = true)) a11yCount++ else { a11yLast = name; a11yCount = 1 }
        if (a11yCount >= 2) confirmed = name
    }

    fun status(ocrStable: String?, manual: String): AssetStatus {
        val man = manual.trim()
        val det = confirmed
        val (name, src) = when {
            det != null -> Pair(det, "accesibilidad")
            !ocrStable.isNullOrBlank() -> Pair(ocrStable, "imagen")
            else -> Pair(null, "")
        }
        if (name != null) {
            if (man.isNotEmpty() && !name.equals(man, ignoreCase = true) && !NombreActivo.mismo(name, man)) {
                return AssetStatus(name, DataState.CONTRADICTORIO, src, "En pantalla veo \"$name\" pero en Ajustes elegiste \"$man\"")
            }
            val st = if (src == "accesibilidad") DataState.CONFIRMADO else DataState.ESTIMADO
            return AssetStatus(name, st, src, "Activo \"$name\" (" + (if (src == "accesibilidad") "leído directo de Olymp" else "leído de la imagen") + ")")
        }
        if (man.isNotEmpty()) return AssetStatus(man, DataState.MANUAL, "ajustes", "Activo \"$man\" elegido en Ajustes (no lo pude leer en pantalla)")
        return AssetStatus(null, DataState.DESCONOCIDO, "", "No pude identificar el activo: escríbelo en Ajustes")
    }
}
