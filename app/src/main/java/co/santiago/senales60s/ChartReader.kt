package co.santiago.senales60s

import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Una vela leída de la imagen. Las coordenadas Y son píxeles de la captura;
 * o, h, l, c están en "unidades de pantalla" (más alto = precio más alto).
 */
data class Candle(
    val x0: Int, val x1: Int,
    val highY: Int, val lowY: Int,
    val bodyTopY: Int, val bodyBotY: Int,
    val up: Boolean,
    val o: Double, val h: Double, val l: Double, val c: Double
) {
    /** Y en pantalla del cierre de la vela. */
    val closeY: Int get() = if (up) bodyTopY else bodyBotY
}

/**
 * overlay: se detectó y se quitó la marca de una operación abierta de Olymp (etiqueta "Đ monto ↑/↓",
 * línea de entrada y rombo). overlayDropped: velas tapadas por la etiqueta que se descartaron.
 */
data class Reading(
    val candles: List<Candle>,
    val region: Rect,
    val overlay: Boolean = false,
    val overlayDropped: Int = 0,
    val tradeLineY: Int = -1
)

/** Resultado puro (sin clases de Android) para poder probarlo con capturas reales. */
data class CoreReading(
    val candles: List<Candle>,
    val overlay: Boolean,
    val overlayDropped: Int,
    val pill: IntArray?,       // x0, y0, x1, y1 de la etiqueta de la operación (coordenadas de la captura)
    val tradeLineY: Int,
    val marker: IntArray?      // caja borrada alrededor del rombo de entrada
)

/**
 * Lee velas verdes y rojas dentro de la zona del gráfico.
 * Solo cuenta píxeles que forman tramos verticales largos, así ignora las líneas
 * de indicadores (EMA, Bollinger) que cruzan el gráfico casi en horizontal.
 *
 * v9.6: con una operación abierta, Olymp dibuja sobre el gráfico una etiqueta rellena del color de la operación,
 * una línea gruesa de entrada que llega hasta el eje y un rombo hueco en el punto de entrada. La v9.5 los leía
 * como velas: la etiqueta tapaba (y anulaba) las últimas velas y el rombo pasaba por "última vela", así que
 * el precio quedaba pegado al de entrada. Ahora se detectan por su forma y se quitan antes de leer las velas.
 */
object ChartReader {
    private const val NONE = 0
    private const val GREEN = 1
    private const val RED = 2

    /** Ancho típico de vela del cuadro anterior (para los umbrales de la detección de la marca). */
    @Volatile private var lastMedW = 0

    /** Interruptor (Ajustes): quitar la marca de operación de Olymp. */
    @Volatile var overlayFilter = true

    /** Clasifica por tono: verde 115–185°, rojo/rosado 318–12°. Excluye naranja, magenta, azul y grises. */
    private fun colorOf(p: Int): Int {
        val r = (p shr 16) and 0xff
        val g = (p shr 8) and 0xff
        val b = p and 0xff
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        if (mx < 100 || mx - mn < 45) return NONE
        val d = (mx - mn).toDouble()
        var hue = when (mx) {
            r -> 60.0 * ((g - b) / d)
            g -> 60.0 * (2.0 + (b - r) / d)
            else -> 60.0 * (4.0 + (r - g) / d)
        }
        if (hue < 0) hue += 360.0
        if (hue >= 318.0 || hue <= 12.0) return RED
        if (hue in 115.0..185.0) return GREEN
        return NONE
    }

    fun read(px: IntArray, w: Int, h: Int, region: Rect, mask: Rect?, minRun: Int): Reading {
        if (region.width() < 20 || region.height() < 20) return Reading(emptyList(), region)
        val m = if (mask == null) null else intArrayOf(mask.left, mask.top, mask.right, mask.bottom)
        val core = readCore(px, w, h, region.left, region.top, region.right, region.bottom, m, minRun, overlayFilter)
        return Reading(core.candles, region, core.overlay, core.overlayDropped, core.tradeLineY)
    }

    /** Lectura pura. Con filter = false el resultado es idéntico al de la v9.5. */
    fun readCore(
        px: IntArray, w: Int, h: Int, left: Int, top: Int, right: Int, bottom: Int,
        mask: IntArray?, minRun: Int, filter: Boolean
    ): CoreReading {
        val rw = right - left
        val rh = bottom - top
        if (rw < 20 || rh < 20) return CoreReading(emptyList(), false, 0, null, -1, null)

        // 1. Mapa de color crudo.
        val raw = ByteArray(rw * rh)
        for (j in 0 until rh) {
            val y = top + j
            for (i in 0 until rw) {
                val x = left + i
                if (mask != null && x >= mask[0] && x < mask[2] && y >= mask[1] && y < mask[3]) continue
                raw[j * rw + i] = colorOf(px[y * w + x]).toByte()
            }
        }

        // 2. v9.6: quitar la marca de una operación abierta.
        var pill: IntArray? = null
        var marker: IntArray? = null
        var lineY = -1
        if (filter) {
            val medW = if (lastMedW > 0) lastMedW else max(6, (w * 0.014).roundToInt())
            val lmin = max(5 * medW, (w * 0.08).roundToInt())
            val found = removeTradeOverlay(raw, rw, rh, lmin, medW)
            pill = found.first?.let { intArrayOf(it[0] + left, it[1] + top, it[2] + left, it[3] + top) }
            lineY = if (found.second >= 0) found.second + top else -1
            marker = found.third?.let { intArrayOf(it[0] + left, it[1] + top, it[2] + left, it[3] + top) }
        }

        // 3. Píxeles de vela: color solo si pertenece a un tramo vertical >= minRun.
        val typ = ByteArray(rw * rh)
        for (i in 0 until rw) {
            var runStart = 0
            var runColor = NONE
            for (j in 0..rh) {
                val col = if (j == rh) NONE else raw[j * rw + i].toInt()
                if (col != runColor) {
                    if (runColor != NONE && j - runStart >= minRun) {
                        for (k in runStart until j) typ[k * rw + i] = runColor.toByte()
                    }
                    runColor = col
                    runStart = j
                }
            }
        }

        val colType = IntArray(rw)
        for (i in 0 until rw) {
            var g = 0
            var r = 0
            for (j in 0 until rh) {
                when (typ[j * rw + i].toInt()) {
                    GREEN -> g++
                    RED -> r++
                }
            }
            colType[i] = when {
                g > 0 && g >= r -> GREEN
                r > 0 -> RED
                else -> NONE
            }
        }

        val groups = ArrayList<IntArray>()
        var i = 0
        while (i < rw) {
            val t = colType[i]
            if (t == NONE) { i++; continue }
            var j = i
            while (j + 1 < rw && colType[j + 1] == t) j++
            groups.add(intArrayOf(i, j, t))
            i = j + 1
        }
        if (groups.isEmpty()) return CoreReading(emptyList(), pill != null || marker != null, 0, pill, lineY, marker)

        val widths = groups.map { it[1] - it[0] + 1 }.filter { it >= 2 }.sorted()
        if (widths.isEmpty()) return CoreReading(emptyList(), pill != null || marker != null, 0, pill, lineY, marker)
        val medW = widths[widths.size / 2]
        if (filter) lastMedW = medW
        val maxW = max(6, (w * 0.06).toInt())

        val candles = ArrayList<Candle>()
        for (gr in groups) {
            val width = gr[1] - gr[0] + 1
            if (width > maxW * 3) continue
            val parts = if (medW >= 2 && width > medW * 1.8) max(1, (width.toDouble() / medW).roundToInt()) else 1
            val pw = width.toDouble() / parts
            for (p in 0 until parts) {
                val a = gr[0] + (p * pw).roundToInt()
                val b = minOf(gr[1], gr[0] + ((p + 1) * pw).roundToInt() - 1)
                val cw = b - a + 1
                if (cw < 2 || cw > maxW) continue
                val candle = buildCandle(typ, rw, rh, h, left, top, a, b, gr[2])
                if (candle != null) candles.add(candle)
            }
        }
        candles.sortBy { it.x0 }
        // Velas parcialmente tapadas por la etiqueta: su forma no es fiable, se descartan.
        var dropped = 0
        val visible = if (pill == null) candles else candles.filter { k ->
            val hit = k.x1 >= pill[0] - 1 && k.x0 <= pill[2] + 1
            if (hit) dropped++
            !hit
        }
        // v9.7: lo que queda aislado a la derecha de la última vela (p. ej. el círculo de vencimiento de Olymp, que se dibuja
        // en el futuro) no es una vela: se descarta si está separado más de 3 pasos de vela de la anterior.
        var trimmed = visible
        if (filter && visible.size >= 6) {
            val steps = (1 until visible.size).map { visible[it].x0 - visible[it - 1].x0 }.sorted()
            val pitch = max(2, steps[steps.size / 2])
            var end = visible.size
            while (end >= 6 && visible[end - 1].x0 - visible[end - 2].x0 > 3 * pitch) { end--; dropped++ }
            if (end < visible.size) trimmed = visible.subList(0, end).toList()
        }
        // v9.13: fragmentos angostos (≤ media vela) que no son velas: pegado al borde izquierdo de la zona (barra de
        // porcentajes de Olymp) o justo antes de la vela actual (rombo de "Operación inicio").
        if (filter && trimmed.size >= 6 && medW >= 4) {
            val narrow = { k: Candle -> k.x1 - k.x0 + 1 <= medW / 2 }
            val out = trimmed.toMutableList()
            if (narrow(out.first()) && out.first().x0 - left <= 3) { out.removeAt(0); dropped++ }
            if (out.size >= 2) {
                val a = out[out.size - 2]
                val b = out[out.size - 1]
                if (narrow(a) && b.x0 - a.x1 <= medW) { out.removeAt(out.size - 2); dropped++ }
            }
            trimmed = out
        }
        val kept = if (trimmed.size > 80) trimmed.subList(trimmed.size - 80, trimmed.size).toList() else trimmed
        return CoreReading(kept, pill != null || marker != null, dropped, pill, lineY, marker)
    }

    /**
     * Detecta y borra (en raw) la marca de operación. Devuelve (caja de la etiqueta, y de la línea de entrada, caja del rombo),
     * en coordenadas de la zona. Reglas:
     *  - Etiqueta: bloque de filas consecutivas (≥ 10) con tramos horizontales largos (≥ lmin) del mismo color,
     *    donde al menos el 40 % de las filas cubre ≥ 80 % del ancho del bloque (relleno; las velas tienen huecos entre sí).
     *  - Línea de entrada: tramo horizontal de 3–8 filas de grosor que llega al borde derecho de la zona (hasta el eje);
     *    las líneas de indicadores terminan en la última vela.
     *  - Rombo: se borra el color de la operación en una caja pegada al inicio izquierdo de la línea.
     */
    private fun removeTradeOverlay(raw: ByteArray, rw: Int, rh: Int, lmin: Int, medW: Int): Triple<IntArray?, Int, IntArray?> {
        // Tramos largos por fila (sin tolerar huecos: las velas vecinas siempre quedan separadas).
        class Seg(val y: Int, val x0: Int, val x1: Int, val c: Int)
        val segs = ArrayList<Seg>()
        for (j in 0 until rh) {
            var i = 0
            while (i < rw) {
                val c = raw[j * rw + i].toInt()
                if (c == NONE) { i++; continue }
                var k = i
                while (k + 1 < rw && raw[j * rw + k + 1].toInt() == c) k++
                if (k - i + 1 >= lmin) segs.add(Seg(j, i, k, c))
                i = k + 1
            }
        }
        if (segs.isEmpty()) return Triple(null, -1, null)

        // Agrupar tramos de filas cercanas que se solapan en x.
        val used = BooleanArray(segs.size)
        val pills = ArrayList<IntArray>()   // x0, y0, x1, y1, color
        val lines = ArrayList<IntArray>()   // y0, y1, x0, x1, color
        for (s0 in segs.indices) {
            if (used[s0]) continue
            used[s0] = true
            val members = arrayListOf(segs[s0])
            var x0 = segs[s0].x0; var x1 = segs[s0].x1; var y0 = segs[s0].y; var y1 = segs[s0].y
            val c = segs[s0].c
            var changed = true
            while (changed) {
                changed = false
                for (k in segs.indices) {
                    if (used[k]) continue
                    val s = segs[k]
                    if (s.c != c || s.y < y0 - 3 || s.y > y1 + 3 || s.x1 < x0 || s.x0 > x1) continue
                    used[k] = true
                    members.add(s)
                    x0 = min(x0, s.x0); x1 = max(x1, s.x1); y0 = min(y0, s.y); y1 = max(y1, s.y)
                    changed = true
                }
            }
            val height = y1 - y0 + 1
            val width = x1 - x0 + 1
            if (height >= 10) {
                val fullRows = members.groupBy { it.y }.count { (_, ss) -> ss.sumOf { it.x1 - it.x0 + 1 } >= 0.8 * width }
                if (fullRows >= 0.4 * height) pills.add(intArrayOf(x0, y0, x1, y1, c))
            } else if (height in 3..8) {
                val mid = (y0 + y1) / 2
                val main = members.filter { it.y == mid }.maxByOrNull { it.x1 - it.x0 } ?: members[0]
                lines.add(intArrayOf(y0, y1, main.x0, main.x1, c))
            }
        }
        // La etiqueta suele quedar partida en dos bloques (arriba y abajo del texto "Đ 2,000"): se unen.
        var pill: IntArray? = null
        if (pills.isNotEmpty()) {
            pills.sortByDescending { (it[2] - it[0]) * (it[3] - it[1]) }
            val p = pills[0].copyOf()
            for (q in pills.drop(1)) {
                if (q[4] != p[4]) continue
                val ov = min(p[2], q[2]) - max(p[0], q[0])
                val gapY = max(q[1] - p[3], p[1] - q[3])
                if (ov >= 0.5 * min(p[2] - p[0], q[2] - q[0]) && gapY <= 30) {
                    p[0] = min(p[0], q[0]); p[1] = min(p[1], q[1]); p[2] = max(p[2], q[2]); p[3] = max(p[3], q[3])
                }
            }
            pill = p
        }
        // Línea de entrada: del color de la etiqueta y empezando justo a su derecha (antes del rombo o círculo de entrada);
        // sin etiqueta visible, solo si es gruesa (≥ 4 filas) y llega hasta el eje.
        val line = lines.firstOrNull { l ->
            (pill != null && l[4] == pill[4] && l[2] - pill[2] in -10..(8 * medW)) ||
                (pill == null && l[1] - l[0] + 1 >= 4 && l[3] >= rw - 6)
        }
        if (pill != null) {
            val c = pill[4].toByte()
            for (j in max(0, pill[1] - 3)..min(rh - 1, pill[3] + 3)) {
                for (i in max(0, pill[0] - 3)..min(rw - 1, pill[2] + 3)) {
                    if (raw[j * rw + i] == c) raw[j * rw + i] = NONE.toByte()
                }
            }
        }
        var marker: IntArray? = null
        var lineY = -1
        if (line != null) {
            val th = line[1] - line[0] + 1
            lineY = (line[0] + line[1]) / 2
            val c = line[4].toByte()
            val by0 = max(0, lineY - 2 * th - 2)
            val by1 = min(rh - 1, lineY + 2 * th + 2)
            // Marca de entrada (rombo o círculo) al inicio de la línea.
            val bx0 = max(0, line[2] - 4 * th)
            val bx1 = min(rw - 1, line[2] + 1)
            for (j in by0..by1) for (i in bx0..bx1) if (raw[j * rw + i] == c) raw[j * rw + i] = NONE.toByte()
            marker = intArrayOf(bx0, by0, bx1, by1)
            // Marca de vencimiento (círculo) al final, si la línea no llega al eje.
            if (line[3] < rw - 6) {
                val ex0 = max(0, line[3] - 1)
                val ex1 = min(rw - 1, line[3] + 4 * th)
                for (j in by0..by1) for (i in ex0..ex1) if (raw[j * rw + i] == c) raw[j * rw + i] = NONE.toByte()
            }
        }
        return Triple(pill?.copyOf(4), lineY, marker)
    }

    private fun buildCandle(typ: ByteArray, rw: Int, rh: Int, h: Int, left: Int, top: Int, a: Int, b: Int, type: Int): Candle? {
        val width = b - a + 1
        val need = if (width <= 2) width else max(2, (width * 0.6).roundToInt())
        val cnt = IntArray(rh)
        for (j in 0 until rh) {
            var n = 0
            for (i in a..b) if (typ[j * rw + i].toInt() == type) n++
            cnt[j] = n
        }
        // Tramos verticales continuos (huecos de hasta 2 px). La vela es el tramo con más cuerpo;
        // así no se le pegan líneas de indicadores que crucen la misma columna.
        var bestS = -1
        var bestE = -1
        var bestScore = -1
        var s0 = -1
        var e0 = -1
        var gap = 0
        var j = 0
        while (j <= rh) {
            val on = j < rh && cnt[j] > 0
            if (on) {
                if (s0 < 0) s0 = j
                e0 = j
                gap = 0
            } else if (s0 >= 0) {
                gap++
                if (gap > 2 || j == rh) {
                    var body = 0
                    for (k in s0..e0) if (cnt[k] >= need) body++
                    val score = body * 1000 + (e0 - s0)
                    if (score > bestScore) {
                        bestScore = score
                        bestS = s0
                        bestE = e0
                    }
                    s0 = -1
                    gap = 0
                }
            }
            j++
        }
        if (bestS < 0 || bestE - bestS < 1) return null
        var bt = -1
        var bb = -1
        if (width >= 2) {
            for (k in bestS..bestE) {
                if (cnt[k] >= need) {
                    if (bt < 0) bt = k
                    bb = k
                }
            }
        }
        if (bt < 0) {
            bt = (bestS + bestE) / 2
            bb = bt
        }
        val up = type == GREEN
        val hh = h.toDouble()
        val yHi = top + bestS
        val yLo = top + bestE
        val yBt = top + bt
        val yBb = top + bb
        val o = if (up) hh - yBb else hh - yBt
        val c = if (up) hh - yBt else hh - yBb
        return Candle(left + a, left + b, yHi, yLo, yBt, yBb, up, o, hh - yHi, hh - yLo, c)
    }
}
