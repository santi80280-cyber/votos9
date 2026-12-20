package co.santiago.senales60s

import android.graphics.Bitmap
import android.graphics.Rect
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v9.12 · BANCO DE IMÁGENES DEL GRÁFICO (idea rescatada del bot de Python, adaptada al celular).
 *
 * Cada 5 s, si no hay una operación abierta (las marcas de Olymp sobre el gráfico sesgaban a la CNN vieja), guarda el
 * área del gráfico reducida a 128×128 (JPEG, ~8 KB). A los 60 s la etiqueta con lo que hizo el precio y la mueve a
 * imagenes/<activo>_<vela>s/sube|baja/. Movimientos dudosos (< 0,25 ATR) o con operación abierta se descartan.
 * Sirve para entrenar más adelante una red con imágenes de ESTE celular y validarla fuera de muestra antes de usarla.
 * Máximo 15.000 imágenes (≈ 120 MB): se borran las más viejas.
 */
object ChartImages {
    const val SIZE = 128
    private const val MAX_FILES = 15_000

    private class Pend(val t: Long, val file: File, val price: Double, val atr: Double, val folder: String)

    private val pend = ArrayDeque<Pend>()
    @Volatile var saved = 0
        private set
    @Volatile var labeled = 0
        private set
    private var sinceCleanup = 0

    private fun root(dir: File) = File(dir, "imagenes")

    /** Guarda la captura del gráfico (px = pantalla completa ARGB, w×h). */
    @Synchronized
    fun capture(dir: File, now: Long, px: IntArray, w: Int, h: Int, region: Rect, price: Double, atr: Double, asset: String, vela: Int) {
        if (region.width() < 40 || region.height() < 40 || region.right > w || region.bottom > h || region.left < 0 || region.top < 0) return
        try {
            val crop = Bitmap.createBitmap(px, region.top * w + region.left, w, region.width(), region.height(), Bitmap.Config.ARGB_8888)
            val small = Bitmap.createScaledBitmap(crop, SIZE, SIZE, true)
            crop.recycle()
            val pd = File(root(dir), "pendientes").apply { mkdirs() }
            val f = File(pd, "$now.jpg")
            FileOutputStream(f).use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            small.recycle()
            pend.addLast(Pend(now, f, price, atr, "${asset.replace(Regex("[^A-Za-z0-9]+"), "_")}_${vela}s"))
            while (pend.size > 30) pend.removeFirst().file.delete()
            saved++
        } catch (e: Throwable) {
        }
    }

    /** Etiqueta las capturas que cumplieron 60 s. */
    @Synchronized
    fun resolve(dir: File, now: Long, priceAt: (Long) -> Double?, tradeOpenAt: (Long) -> Boolean) {
        while (pend.isNotEmpty() && now >= pend.first().t + 61_200L) {
            val p = pend.removeFirst()
            val px = priceAt(p.t + 60_000L)
            val mv = if (px != null) px - p.price else 0.0
            if (px == null || tradeOpenAt(p.t) || tradeOpenAt(p.t + 60_000L) || kotlin.math.abs(mv) < 0.25 * p.atr) {
                p.file.delete()
                continue
            }
            val d = File(File(root(dir), p.folder), if (mv > 0) "sube" else "baja").apply { mkdirs() }
            if (p.file.renameTo(File(d, p.file.name))) labeled++ else p.file.delete()
            if (++sinceCleanup >= 500) { sinceCleanup = 0; cleanup(dir) }
        }
    }

    private fun allLabeled(dir: File): List<File> =
        root(dir).walkTopDown().filter { it.isFile && it.name.endsWith(".jpg") && it.parentFile?.name != "pendientes" }.toList()

    private fun cleanup(dir: File) {
        val files = allLabeled(dir)
        if (files.size > MAX_FILES) files.sortedBy { it.name }.take(files.size - MAX_FILES).forEach { it.delete() }
    }

    fun count(dir: File): Int = try { allLabeled(dir).size } catch (e: Exception) { 0 }

    /** Escribe en [out] un ZIP con las últimas [max] imágenes etiquetadas (ruta: activo_vela/sube|baja/epoch.jpg). */
    fun zipTo(dir: File, out: java.io.OutputStream, max: Int = 8000): Int {
        val files = allLabeled(dir).sortedBy { it.name }.takeLast(max)
        val base = root(dir)
        ZipOutputStream(out).use { z ->
            for (f in files) {
                z.putNextEntry(ZipEntry(f.relativeTo(base).path))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        return files.size
    }
}
