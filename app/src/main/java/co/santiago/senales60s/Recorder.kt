package co.santiago.senales60s

import android.content.Context
import java.io.File
import java.util.Locale

/**
 * Grabación de precios segundo a segundo, para entrenar y probar la estrategia fuera del teléfono
 * (miles de operaciones de 60 s simuladas sobre el precio real de cada activo).
 */
object Recorder {
    private const val FILE = "grabacion.csv"
    /** Columnas de la v9.4 + (v9.5) op_abierta (1 si había una operación real abierta: precio poco fiable), vela_estado y version. */
    const val HEADER = "epoch_ms,activo,precio,fuente,payout,vela_s,atr,p_sube,estado,p_base,vol_ratio,proy,f0,f1,f2,f3,f4,f5,f6,f7,f8,v_env,v_pin,v_3,v_grande,v_doji,op_abierta,vela_estado,version"
    private val buffer = StringBuilder()
    private var pending = 0
    private var lastSec = -1L

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    /** Guarda como máximo una lectura por segundo. */
    @Synchronized
    fun record(
        ctx: Context, t: Long, asset: String, price: Double, fromLabel: Boolean,
        payout: Double, candleSec: Double, atr: Double, pUp: Double, state: String,
        pPrior: Double = 0.5, volRatio: Double = 0.0, proj: Double = 0.0, xs: DoubleArray = DoubleArray(0),
        tradeOpen: Boolean = false, durState: String = "", version: String = ""
    ) {
        val sec = t / 1000
        if (sec == lastSec) return
        lastSec = sec
        buffer.append(t).append(',')
            .append(asset.replace(",", " ")).append(',')
            .append(String.format(Locale.US, "%.6f", price)).append(',')
            .append(if (fromLabel) "etiqueta" else "vela").append(',')
            .append(String.format(Locale.US, "%.0f", payout)).append(',')
            .append(String.format(Locale.US, "%.0f", candleSec)).append(',')
            .append(String.format(Locale.US, "%.6f", atr)).append(',')
            .append(String.format(Locale.US, "%.4f", pUp)).append(',')
            .append(state).append(',')
            .append(String.format(Locale.US, "%.4f", pPrior)).append(',')
            .append(String.format(Locale.US, "%.3f", volRatio)).append(',')
            .append(String.format(Locale.US, "%.6f", proj))
        for (k in 0 until 14) buffer.append(',').append(String.format(Locale.US, "%.4f", xs.getOrElse(k) { 0.0 }))
        buffer.append(',').append(if (tradeOpen) "1" else "0").append(',').append(durState).append(',').append(version)
        buffer.append('\n')
        pending++
        if (pending >= 30) flush(ctx)
    }

    @Synchronized
    fun flush(ctx: Context) {
        if (pending == 0) return
        try {
            val f = file(ctx)
            if (f.exists()) {
                // Una grabación con el formato anterior se guarda aparte y se empieza una nueva.
                val first = f.bufferedReader().use { it.readLine() } ?: ""
                if (first != HEADER) {
                    // Se conserva con fecha para no sobrescribir grabaciones anteriores.
                    val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date())
                    f.renameTo(File(ctx.filesDir, "grabacion_anterior_$ts.csv"))
                }
            }
            if (!f.exists()) f.writeText(HEADER + "\n")
            f.appendText(buffer.toString())
        } catch (e: Exception) {
        }
        buffer.setLength(0)
        pending = 0
    }

    @Synchronized
    /** V7.28: el archivo en disco (para copiarlo en flujo, sin cargarlo a memoria). */
    fun archivo(ctx: Context): File { flush(ctx); return file(ctx) }
    fun text(ctx: Context): String {
        flush(ctx)
        val f = file(ctx)
        return if (f.exists()) f.readText() else HEADER + "\n"
    }

    @Synchronized
    fun summary(ctx: Context): String {
        flush(ctx)
        val f = file(ctx)
        if (!f.exists()) return "Grabación: vacía"
        var rows = 0
        val assets = HashMap<String, Int>()
        f.forEachLine { line ->
            if (line.startsWith("epoch")) return@forEachLine
            rows++
            val a = line.split(",").getOrNull(1) ?: ""
            assets[a] = (assets[a] ?: 0) + 1
        }
        val hours = rows / 3600.0
        val per = assets.entries.sortedByDescending { it.value }
            .joinToString(" · ") { "${it.key.ifEmpty { "sin nombre" }} ${String.format(Locale.US, "%.1f", it.value / 3600.0)} h" }
        return "Grabación: $rows segundos (${String.format(Locale.US, "%.1f", hours)} h)" +
            (if (per.isNotEmpty()) "\n$per" else "") +
            "\nTamaño: ${f.length() / 1024} KB"
    }

    @Synchronized
    fun clear(ctx: Context) {
        buffer.setLength(0)
        pending = 0
        try { file(ctx).delete() } catch (e: Exception) { }
    }
}
