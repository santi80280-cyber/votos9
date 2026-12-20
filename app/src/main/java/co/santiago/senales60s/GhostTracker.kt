package co.santiago.senales60s

import kotlin.math.abs

/**
 * Operación fantasma (sin dinero). kind 0 = muestra silenciosa cada 15 s para calibrar;
 * kind 1 = dictamen mostrado en la burbuja.
 * res: -1 en curso, 1 acierto, 0 fallo, 2 empate, 3 anulada (no se pudo leer el precio al vencer),
 * 4 dudoso (el precio casi no se movió: la diferencia está dentro del margen de lectura y no se cuenta).
 */
class Ghost(
    val t: Long,
    val dir: Int,
    val entry: Double,
    val bucket: Int,
    val prob: Double,
    val kind: Int,
    val xs: DoubleArray = DoubleArray(0),
    val pPriorUp: Double = 0.5,
    val atr: Double = 0.0
) {
    var exit = 0.0
    var res = -1
    var resolvedAt = 0L
    var tapped = false
    /** Momento en que se tocó el botón; si existe, la entrada y el vencimiento se alinean a él. */
    var tapT = 0L
    var entryUsed = entry
    /** Dictamen de confirmación: se muestra pero NO se opera (se emite tras una pérdida real). */
    var confirm = false
    /** Bloqueado por el filtro corto (el modelo no acertó sus fantasmas de 30 s del último minuto): no se opera. */
    var shortBlock = false
    /** Saldo leído justo antes del toque y si el resultado final vino del saldo de Olymp. */
    var balBefore = Double.NaN
    var olymp = ""
    /** Emitido durante la pausa de refresco tras 2 pérdidas reales seguidas: no se opera. */
    var refresh = false

    // ---- v9.5: trazabilidad (solo registro; no cambia decisiones salvo durBlock) ----
    /** Identificador de la predicción dentro de la sesión. */
    var id = 0L
    /** Duración de vela con la que se calculó y su estado. */
    var vela = 0
    var durState = ""
    var durOk = true
    /** Dictamen emitido con la duración de vela sin validar: se muestra pero no se opera (H1). */
    var durBlock = false
    /** Hora de la captura usada para decidir, hora de la decisión, del envío del toque y del toque completado. */
    var frameT = 0L
    var decT = 0L
    var tapSentT = 0L
    var tapDoneT = 0L
    /** Probabilidad de subida del campeón (la que decide) y del candidato en sombra, registradas antes del resultado. */
    var pUpChamp = Double.NaN
    var pUpCand = Double.NaN
    /** Textos de la pantalla de Olymp tras el toque y el número que parece el precio de entrada. */
    var olympTxt = ""
    var olympEntry = Double.NaN
    /** Texto crudo que el OCR leyó como nombre del activo. */
    var assetOcr = ""
    /** Si esta etiqueta se usó para aprender y por qué no, en su caso. */
    var learnTag = ""
    /**
     * Su minuto coincidió con una operación real abierta: con la operación en pantalla la lectura del precio se degrada
     * (v9.5, H1b), así que su resultado por precio no es fiable. No se aprende de ella ni cuenta en las estadísticas.
     */
    var contaminated = false

    // ---- v9.6 ----
    /** Activo con el que se emitió, su estado y si permite operar/aprender. */
    var asset = ""
    var assetState = ""
    var assetOk = true
    /** Dictamen emitido con el activo sin identificar o contradictorio: se muestra pero no se opera. */
    var assetBlock = false
    /** Payout en el momento de la predicción y su estado; payout de la operación según Olymp (ganancia/monto). */
    var payout = Double.NaN
    var payoutState = ""
    var tradePayout = 0
    /** Precio de entrada: segunda lectura (8 s después) y si se verificó que es constante (= entrada, no precio vivo). */
    var olympEntry2 = Double.NaN
    var entryState = ""
    /** La lectura del gráfico tenía la marca de operación de Olymp (y se quitó). */
    var overlay = false
    /** Probabilidad calibrada (informativa), esperanza con ella y clase de decisión: A ventaja demostrada · B dirección sin ventaja · C información insuficiente · D error técnico. */
    var pCal = Double.NaN
    var evCal = Double.NaN
    var decClass = ""
    /** Valor del detector CUSUM tras esta operación (solo reales verificadas). */
    var cusum = Double.NaN
    /** v9.7: vencimiento visto en Olymp al emitir, si no coincide con el esperado no se opera; vencimiento real de la operación. */
    var expirySeen = 0
    var expiryBlock = false
    var tradeExpiry = 0

    // ---- v9.9 ----
    /** Huella técnica (memoria de patrones) y lo que encontró la búsqueda de escenarios parecidos (solo informativo). */
    var fp: FloatArray? = null
    var patternId = ""
    var pPat = Double.NaN
    var nPat = 0
    var simPat = Double.NaN
    /** Emitido durante el reanálisis tras una racha ganadora interrumpida: se muestra pero no se opera. */
    var reanBlock = false
    var reanState = ""
    var winStreakAt = 0

    // ---- v9.11 ----
    /** Zona al emitir (normal/sobrecompra/sobreventa), papel en la regla de zona y episodio; valores crudos de los osciladores. */
    var zone = ""
    var zoneRole = ""
    var zoneEp = 0
    /** La regla de zona pidió no operar esta señal (esperando resultado, contra la dirección validada o sin dirección). */
    var zoneBlock = false
    /** V4.2: operación de PRUEBA del escudo de ganancias (se mide, no se toca). */
    var shieldBlock = false
    /** V4.4: la operación se hizo con la regla de rebote medido. */
    var rebote = false
    /** V5.0: contexto al decidir (texto del rebote), para la lección de la operación. */
    var note = ""
    /** V4.2: señales de las técnicas (envolvente, estructura, valor) al decidir. */
    var tec: IntArray? = null
    var zoneWhy = ""
    var rsi = Double.NaN
    var stochK = Double.NaN
    var bbPos = Double.NaN
    /** Cuenta de Olymp visible al emitir: "demo", "real" o "" si no se pudo saber. */
    var account = ""

    // ---- v9.12 ----
    /** Señal del candidato momentum 5 s al emitir (+1/−1/0), motor que decidió la dirección y diagnóstico si perdió. */
    var momSignal = 0
    var engine = "motor"
    var v6Key = ""
    var lossDiag = ""

    // ---- v9.14 ----
    /** Filtros que habrían frenado esta operación (separados por ";") y si se emitió en modo exploración. */
    var filters = ""
    var explore = false

    // ---- v9.18: niveles fijos ----
    /** Nivel más cercano al emitir: tipo (R/S, con ↺ si cambió de rol), toques, distancia en ATR y si la operación
     *  apostaba al rebote o a la ruptura de ese nivel. */
    var lvKind = ""
    var lvTouches = -1
    var lvDist = Double.NaN
    var lvRel = ""
    // ---- v9.27 ----
    /** Nivel volteado (ya roto una vez), minutos de vida del nivel y segundos que lleva el precio en la zona extrema. */
    var lvFlipped = false
    var lvAgeMin = Double.NaN
    var zoneSec = -1L

    // ---- v9.17: cambio bloque ----
    var blockNo = 0
    var blockPos = 0
    var blockMode = ""
    var strategy = ""
    /**
     * v9.28: vencimiento de esta operación. Las reales siguen el vencimiento de Ajustes (30 o 60 s); las muestras,
     * filtros y aprendizaje siguen en 60 s. Cada operación de 30 s se mide también en sombra a 60 s (por precio).
     */
    var horizonMs = GhostTracker.HORIZON_MS
    var exit60 = 0.0
    var res60 = -1
    /** v9.28: monto que Olymp descontó al abrir (medido con el saldo); NaN si no se pudo. */
    var stake = Double.NaN
    /** v9.31: resultado de las muestras del motor a 30 s (para el termómetro de 30 s); -1 sin resolver. */
    var resS = -1
    var exitS = 0.0
    /** VOTOS V1: votos de cada señal al emitirse (+1 SUBE, −1 BAJA, 0 se abstiene) y resumen para el historial. */
    var votes: IntArray? = null
    var voteText = ""
    /** VOTOS V1.1: dónde se tocó y si Olymp abrió la operación (si / no / vacío = sin revisar). */
    var tapDesc = ""
    var tapOpened = ""
    /** V2.5: dictamen que no se pudo tocar: deja libre el turno al instante y se sigue midiendo como sombra. */
    var released = false
    /** V2.9: operación volteada por la racha protegida (la estrategia proponía la dirección contraria). */
    var flipped = false
    /** V2.0: señales de cada estrategia (sombra), estrategia elegida, escenario y semáforo V·E·R. */
    var arms: IntArray? = null
    var armName = ""
    var regime = ""
    var regimeE: Regime? = null
    var verText = ""
    /** V2.3: operación hecha en modo aprendizaje (demo). */
    var learn = false
}

class GhostTracker {
    companion object {
        const val HORIZON_MS = 60_000L
        val BUCKETS = arrayOf("débil", "media", "fuerte", "muy fuerte")
    }

    val list = ArrayList<Ghost>()
    private var lastPrice = 0.0

    fun reset() {
        list.clear()
    }

    /** Si el precio salta más de 3 %, es otro activo: se reinicia la validación. */
    fun checkAsset(price: Double): Boolean {
        val changed = lastPrice > 0 && abs(price / lastPrice - 1) > 0.03
        if (changed) reset()
        lastPrice = price
        return changed
    }

    fun add(g: Ghost) {
        list.add(g)
        if (list.size > 600) list.subList(0, list.size - 600).clear()
    }

    /**
     * Cierra las fantasmas que cumplieron 60 s usando el precio del segundo exacto del vencimiento
     * (priceAt busca en el historial de lecturas).
     * tol = diferencia mínima para no contar empate. Movimientos menores a 0,25 ATR se marcan dudosos (ruido de lectura medido ≈ 0,28 ATR).
     */
    fun resolve(now: Long, priceAt: (Long) -> Double?, tol: Double): List<Ghost> {
        val done = ArrayList<Ghost>()
        for (g in list) {
            if (g.res != -1) continue
            val start = if (g.tapT > 0) g.tapT else g.t
            val due = start + g.horizonMs
            if (now < due + 1_200L) continue
            if (g.tapT > 0) {
                val e = priceAt(g.tapT)
                if (e != null) g.entryUsed = e
            }
            val price = priceAt(due)
            if (price != null) {
                g.exit = price
                val move = price - g.entryUsed
                val doubt = maxOf(tol * 2, if (g.atr > 0) g.atr * 0.25 else 0.0)
                g.res = when {
                    abs(move) <= tol -> 2
                    abs(move) < doubt -> 4
                    move * g.dir > 0 -> 1
                    else -> 0
                }
                g.resolvedAt = now
                done.add(g)
            } else if (now - due > 6_000L) {
                g.res = 3
                g.resolvedAt = now
                done.add(g)
            }
        }
        return done
    }

    /** v9.28: resultado en sombra a 60 s (por precio) de las operaciones con vencimiento más corto ya cerradas. */
    fun resolve60(now: Long, priceAt: (Long) -> Double?, tol: Double): List<Ghost> {
        val done = ArrayList<Ghost>()
        for (g in list) {
            if (g.kind != 1 || g.horizonMs >= HORIZON_MS || g.res == -1 || g.res60 != -1) continue
            val start = if (g.tapT > 0) g.tapT else g.t
            if (now < start + HORIZON_MS + 1_200L) continue
            val p = priceAt(start + HORIZON_MS)
            if (p == null) { if (now - start > HORIZON_MS + 6_000L) { g.res60 = 3; done.add(g) }; continue }
            g.exit60 = p
            val mv = p - g.entryUsed
            g.res60 = when { abs(mv) <= tol -> 2; mv * g.dir > 0 -> 1; else -> 0 }
            done.add(g)
        }
        return done
    }

    /** v9.31: cierra las muestras del motor (kind 0) a [ms] (30 s) por precio, sin tocar su resultado de 60 s. */
    fun resolveShort(now: Long, priceAt: (Long) -> Double?, tol: Double, ms: Long): List<Ghost> {
        val done = ArrayList<Ghost>()
        for (g in list) {
            if (g.kind != 0 || g.resS != -1) continue
            if (now < g.t + ms + 1_200L) continue
            val p = priceAt(g.t + ms)
            if (p == null) { if (now - g.t > ms + 6_000L) { g.resS = 3; done.add(g) }; continue }
            g.exitS = p
            val mv = p - g.entry
            val doubt = maxOf(tol * 2, if (g.atr > 0) g.atr * 0.25 else 0.0)
            g.resS = when { abs(mv) <= tol -> 2; abs(mv) < doubt -> 4; mv * g.dir > 0 -> 1; else -> 0 }
            done.add(g)
        }
        return done
    }

    private fun decided(filter: (Ghost) -> Boolean) = list.filter { (it.res == 0 || it.res == 1) && !it.contaminated && it.zoneRole != "inversa" && filter(it) }

    private fun count(d: List<Ghost>) = Pair(d.count { it.res == 1 }, d.size)

    /** (aciertos, total) para un nivel de fuerza y una dirección. */
    fun calib(bucket: Int, dir: Int): Pair<Int, Int> = count(decided { it.bucket == bucket && it.dir == dir })

    fun bucketTotals(bucket: Int): Pair<Int, Int> = count(decided { it.bucket == bucket })

    fun dirTotals(dir: Int): Pair<Int, Int> = count(decided { it.dir == dir })

    fun samples(): Pair<Int, Int> = count(decided { true })

    fun verdicts(): Pair<Int, Int> = count(decided { it.kind == 1 })

    fun recent(n: Int): Pair<Int, Int> = count(decided { true }.takeLast(n))

    fun activeVerdict(): Ghost? = list.lastOrNull { it.kind == 1 && it.res == -1 && !it.released }

    fun lastResolvedVerdict(): Ghost? = list.lastOrNull { it.kind == 1 && it.res >= 0 }

    fun lastMarks(n: Int): String {
        val sb = StringBuilder()
        for (g in list.filter { it.kind == 1 && it.res >= 0 }.takeLast(n)) {
            sb.append(if (g.dir > 0) "↑" else "↓")
            sb.append(
                when (g.res) {
                    1 -> "✓"
                    0 -> "✗"
                    2 -> "="
                    4 -> "≈"
                    else -> "·"
                }
            )
            sb.append(' ')
        }
        return sb.toString().trim()
    }
}
