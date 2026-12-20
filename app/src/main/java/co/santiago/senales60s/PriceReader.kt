package co.santiago.senales60s

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Lectura de la franja superior. assetRaw = texto crudo candidato a nombre del activo (aunque no pase el filtro). */
data class TopRead(val payout: Int?, val candle: Int?, val asset: String?, val assetRaw: String?, val topText: String = "")

data class AxisLabel(val box: Rect, val text: String, val value: Double, var inlier: Boolean, val highlight: Boolean)

/** Relación lineal entre la altura en pantalla (y) y el precio: precio = a + b·y. */
data class PriceScale(
    val a: Double,
    val b: Double,
    val labels: List<AxisLabel>,
    val decimals: Int,
    val axisLeft: Int,
    val labelTop: Int,
    val labelBottom: Int,
    val time: Long
) {
    fun price(y: Double): Double = a + b * y
    val inliers: Int get() = labels.count { it.inlier }
}

/** V5.0: elige, entre los textos leídos junto al eje, el número que es el precio actual. */
object PriceTag {
    private val numRe = Regex("^-?\\d{1,7}(\\.\\d{1,6})?$")
    fun pick(texts: List<String>, calc: Double, tol: Double, decimals: Int): Pair<Double, String>? {
        var best: Pair<Double, String>? = null
        for (raw in texts) for (tok in raw.replace(',', '.').split(' ', '\t')) {
            val t = tok.trim()
            if (!numRe.matches(t)) continue
            val d = t.indexOf('.'); val dec = if (d < 0) 0 else t.length - d - 1
            if (decimals > 0 && dec < decimals - 1) continue          // "00:05", "05" o un número cortado no sirven
            val v = t.toDoubleOrNull() ?: continue
            if (abs(v - calc) > tol) continue
            if (best == null || abs(v - calc) < abs(best.first - calc)) best = Pair(v, t)
        }
        return best
    }
}

/** Lee con OCR los números del eje de precios y el payout de la parte superior. */
class PriceReader {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val numRe = Regex("^-?\\d{1,7}(\\.\\d{1,6})?$")
    private val pctRe = Regex("(\\d{2,3})\\s?%")
    private val balRe = Regex("(\\d{1,3}(?:[.,]\\d{3})+(?:[.,]\\d{2})?)")
    private val assetRe = Regex("^[A-Za-zÁÉÍÓÚáéíóúÑñ][A-Za-zÁÉÍÓÚáéíóúÑñ .&/()-]{2,30}$")

    fun close() {
        try { recognizer.close() } catch (e: Exception) { }
    }

    private fun ocr(px: IntArray, w: Int, crop: Rect, scale: Int = 1, elements: Boolean = false): List<Pair<String, Rect>> =
        ocrAll(px, w, crop, scale, elements).map { Pair(it.first, it.second) }

    /** OCR con marca de tipo: third = true para líneas completas, false para palabras sueltas. */
    private fun ocrAll(px: IntArray, w: Int, crop: Rect, scale: Int = 1, elements: Boolean = false): List<Triple<String, Rect, Boolean>> {
        if (crop.width() < 10 || crop.height() < 10) return emptyList()
        val bmp0 = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
        bmp0.setPixels(px, crop.top * w + crop.left, w, 0, 0, crop.width(), crop.height())
        // Texto pequeño (p. ej. "5s" junto al icono de velas): se amplía para que el OCR lo separe mejor.
        val bmp = if (scale > 1) Bitmap.createScaledBitmap(bmp0, crop.width() * scale, crop.height() * scale, true) else bmp0
        val result = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)), 3, TimeUnit.SECONDS)
        if (bmp !== bmp0) bmp.recycle()
        bmp0.recycle()
        val out = ArrayList<Triple<String, Rect, Boolean>>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                out.add(Triple(line.text, toCapture(box, crop, scale), true))
                if (elements) {
                    for (el in line.elements) {
                        val eb = el.boundingBox ?: continue
                        out.add(Triple(el.text, toCapture(eb, crop, scale), false))
                    }
                }
            }
        }
        return out
    }

    private fun toCapture(b: Rect, crop: Rect, scale: Int): Rect =
        Rect(crop.left + b.left / scale, crop.top + b.top / scale, crop.left + b.right / scale, crop.top + b.bottom / scale)

    /**
     * Duración de vela (v9.5.1). Lee líneas y palabras de la franja superior y, si no la encuentra,
     * vuelve a leer ampliado el lado derecho de la fila del activo, donde Olymp muestra el icono de velas y "5s".
     */
    fun readCandleDuration(px: IntArray, w: Int, h: Int, prefer: Int, lines: List<String>): Int? {
        Rules.parseDuration(lines, prefer)?.let { return it }
        val crop = Rect((w * 0.62).toInt(), (h * 0.14).toInt(), w, (h * 0.235).toInt())
        val zoom = ocr(px, w, crop, scale = 2, elements = true).map { it.first }
        return Rules.parseDuration(zoom, prefer)
    }

    /** Lee las etiquetas del eje derecho y ajusta la escala de precios. */
    fun readAxis(px: IntArray, w: Int, h: Int, now: Long): PriceScale? {
        val crop = Rect((w * 0.70).toInt(), (h * 0.12).toInt(), w, (h * 0.72).toInt())
        val lines = ocr(px, w, crop)
        val labels = ArrayList<AxisLabel>()
        for ((raw, box) in lines) {
            val t = raw.replace(" ", "").replace(',', '.')
            if (!numRe.matches(t)) continue
            val v = t.toDoubleOrNull() ?: continue
            labels.add(AxisLabel(box, t, v, false, isHighlighted(px, w, h, box)))
        }
        if (labels.size < 3) return null

        // Pendiente robusta: mediana de las pendientes entre pares de etiquetas.
        val slopes = ArrayList<Double>()
        for (i in labels.indices) for (j in i + 1 until labels.size) {
            val dy = (labels[j].box.exactCenterY() - labels[i].box.exactCenterY()).toDouble()
            if (abs(dy) < 4) continue
            slopes.add((labels[j].value - labels[i].value) / dy)
        }
        if (slopes.size < 2) return null
        var b = median(slopes)
        if (b >= 0) return null
        var a = median(labels.map { it.value - b * it.box.exactCenterY() })
        val tol = abs(b) * 10
        for (l in labels) l.inlier = abs(l.value - (a + b * l.box.exactCenterY())) <= tol
        val inl = labels.filter { it.inlier }
        if (inl.size < 3) return null

        // Ajuste por mínimos cuadrados con las etiquetas válidas.
        val ys = inl.map { it.box.exactCenterY().toDouble() }
        val vs = inl.map { it.value }
        val my = ys.average()
        val mv = vs.average()
        var sxy = 0.0
        var sxx = 0.0
        for (k in ys.indices) {
            sxy += (ys[k] - my) * (vs[k] - mv)
            sxx += (ys[k] - my) * (ys[k] - my)
        }
        if (sxx <= 0) return null
        b = sxy / sxx
        if (b >= 0) return null
        a = mv - b * my

        val decimals = inl.maxOf { l -> val d = l.text.indexOf('.'); if (d < 0) 0 else l.text.length - d - 1 }
        val axisLeft = inl.minOf { it.box.left }
        val top = inl.minOf { it.box.top }
        val bottom = inl.maxOf { it.box.bottom }
        return PriceScale(a, b, labels, decimals, axisLeft, top, bottom, now)
    }

    /**
     * V5.0 · PRECIO EXACTO: lee SOLO la etiqueta del precio actual (la pastilla clara pegada al eje, a la altura del
     * último cierre). Recorta una franja pequeña (rápida de leer), la amplía ×2 y toma PALABRAS sueltas, no líneas, para
     * que el reloj de la operación ("00:05") que Olymp pone al lado no se pegue al número (por eso antes solo 8 de cada
     * 100 lecturas salían de la etiqueta). Acepta el número más cercano al cierre calculado, dentro de tolPx píxeles.
     */
    fun readPriceTag(px: IntArray, w: Int, h: Int, scale: PriceScale, closeY: Int, tolPx: Double = 12.0): Pair<Double, String>? {
        val half = max(14, (h * 0.022).toInt())
        val crop = Rect(max(0, min(scale.axisLeft - (w * 0.03).toInt(), (w * 0.72).toInt())), max(0, closeY - half), w, min(h, closeY + half))
        val calc = scale.price(closeY.toDouble())
        return PriceTag.pick(ocrAll(px, w, crop, scale = 2, elements = true).map { it.first }, calc, abs(scale.b) * tolPx, scale.decimals)
    }

    /** La etiqueta del precio actual tiene fondo claro; las del eje, fondo oscuro. */
    private fun isHighlighted(px: IntArray, w: Int, h: Int, box: Rect): Boolean {
        var sum = 0L
        var n = 0
        val x0 = max(0, box.left)
        val x1 = min(w - 1, box.right)
        val y0 = max(0, box.top)
        val y1 = min(h - 1, box.bottom)
        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val p = px[y * w + x]
                sum += ((p shr 16) and 0xff) * 3L + ((p shr 8) and 0xff) * 6L + (p and 0xff).toLong()
                n++
                x += 2
            }
            y += 2
        }
        return n > 0 && sum / (n * 10L) > 150
    }

    /** Lee el payout (p. ej. "93%"), la duración de vela (p. ej. "15s") y el nombre del activo de la franja superior. */
    fun readTop(px: IntArray, w: Int, h: Int, prefer: Int = 0): TopRead {
        val crop = Rect((w * 0.08).toInt(), (h * 0.08).toInt(), w, (h * 0.27).toInt())
        var payout: Int? = null
        var payoutY = -1f
        var candle: Int? = null
        val all = ocrAll(px, w, crop, elements = true)
        val lines = all.filter { it.third }.map { Pair(it.first, it.second) }
        val withEls = all
        for ((raw, box) in lines) {
            val t = raw.trim()
            if (payout == null) {
                val m = pctRe.find(t)
                val v = m?.groupValues?.get(1)?.toIntOrNull()
                if (v != null && v in 50..100) {
                    payout = v
                    payoutY = box.exactCenterY()
                }
            }
        }
        candle = try { readCandleDuration(px, w, h, prefer, withEls.map { it.first }) } catch (e: Exception) { null }
        // El nombre del activo está en la misma fila que el payout, a su izquierda.
        var asset: String? = null
        var assetRaw: String? = null
        if (payoutY > 0) {
            // v9.6: Olymp muestra "Compound Index • 95%" en una sola línea; antes se descartaba por el "%".
            val row = lines.filter { (_, box) -> abs(box.exactCenterY() - payoutY) < h * 0.025 }
            assetRaw = row.map { it.first.trim() }.filter { it.count { c -> c.isLetter() } >= 4 }.maxByOrNull { it.length }
            asset = row.mapNotNull { Rules.cleanAssetName(it.first) }.maxByOrNull { it.count { c -> c.isLetter() } }
        }
        val topText = lines.joinToString(" | ") { it.first.trim() }.take(160)
        return TopRead(payout, candle, asset, assetRaw, topText)
    }

    /**
     * Lee el saldo de la cuenta (p. ej. "COP 415,200.00") en la franja superior.
     * Sirve para saber el resultado REAL que dio Olymp a cada operación tocada.
     */
    fun readBalance(px: IntArray, w: Int, h: Int): Double? {
        val crop = Rect((w * 0.15).toInt(), (h * 0.035).toInt(), (w * 0.85).toInt(), (h * 0.11).toInt())
        var best: Double? = null
        for ((raw, _) in ocr(px, w, crop)) {
            val t = raw.replace(" ", "")
            val m = balRe.find(t) ?: continue
            var num = m.groupValues[1]
            // Formato 415,200.00 o 415.200,00
            val lastSep = num.lastIndexOfAny(charArrayOf('.', ','))
            val decimals = if (lastSep >= 0 && num.length - lastSep - 1 == 2) num.substring(lastSep + 1) else ""
            val intPart = if (decimals.isNotEmpty()) num.substring(0, lastSep) else num
            num = intPart.replace(",", "").replace(".", "") + if (decimals.isNotEmpty()) ".$decimals" else ""
            val v = num.toDoubleOrNull() ?: continue
            if (v >= 1.0 && (best == null || v > best)) best = v
        }
        return best
    }

    /** Busca los botones Arriba/Abajo con OCR en la parte inferior. Devuelve sus rectángulos (coordenadas de captura). */
    fun readButtons(px: IntArray, w: Int, h: Int): Pair<Rect?, Rect?> {
        val crop = Rect(0, (h * 0.60).toInt(), w, (h * 0.95).toInt())
        var up: Rect? = null
        var down: Rect? = null
        for ((raw, box) in ocr(px, w, crop)) {
            val t = raw.trim().lowercase()
            if (up == null && TapService.UP_LABELS.any { it.lowercase() == t }) up = Rect(box)
            if (down == null && TapService.DOWN_LABELS.any { it.lowercase() == t }) down = Rect(box)
        }
        return Pair(up, down)
    }

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[max(0, m - 1)] + s[min(s.size - 1, m)]) / 2
    }
}
