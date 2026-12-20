package co.santiago.senales60s

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * V7.16 · EVENTOS DE LA SESIÓN: pausas que cuidan la ganancia, espera de 2 min, parada y reanudación.
 * Se guardan en eventos_sesion.csv para dibujarlos en el recorrido y para el análisis.
 */
object EventosSesion {
    const val FILE = "eventos_sesion.csv"
    const val HEADER = "epoch_ms,tipo,hasta_ms,detalle"
    @Synchronized
    fun anotar(ctx: Context, t: Long, tipo: String, hasta: Long, detalle: String) {
        try {
            val f = File(ctx.filesDir, FILE)
            if (!f.exists()) f.writeText(HEADER + "\n")
            f.appendText("$t,$tipo,$hasta,\"" + detalle.replace("\"", "'").replace("\n", " ") + "\"\n")
        } catch (e: Exception) { }
    }
    fun texto(ctx: Context): String { val f = File(ctx.filesDir, FILE); return if (f.exists()) f.readText() else HEADER + "\n" }
}

/**
 * V7.16 · RECORRIDO DE LA SESIÓN. Arma un HTML autocontenido (se abre en el navegador del teléfono, sin internet) con:
 * el precio de la sesión en velas, cada operación (entrada → vencimiento, ganó/perdió, por qué entró, SAR), los frenos
 * del SAR con lo que habría pasado, las pausas y paradas, cómo se movió el activo y el chequeo de integridad.
 * Usa los mismos registros que ya escribe el bot (no cambia nada de la operación).
 */
object Recorrido {
    const val ASSET = "recorrido.html"
    private val COLS_HIST = listOf("epoch_ms", "fecha", "hora", "tipo", "direccion", "probabilidad", "entrada", "salida", "resultado", "atr",
        "payout", "activo", "vela_s", "vencimiento_operacion_s", "t_toque_ok", "t_vencimiento", "olymp_precio_entrada",
        "precio_senal", "motor_usado", "estrategia", "modo", "racha_ganadora", "resultado_verificado",
        "fuente_resultado", "cuenta", "sesion", "version", "ver", "toque", "olymp_abrio")

    /** Separa una línea CSV respetando comillas. */
    fun campos(line: String): List<String> {
        val out = ArrayList<String>(); val sb = StringBuilder(); var q = false; var i = 0
        while (i < line.length) {
            val c = line[i]
            if (q) { if (c == '"') { if (i + 1 < line.length && line[i + 1] == '"') { sb.append('"'); i++ } else q = false } else sb.append(c) }
            else when (c) { '"' -> q = true; ',' -> { out.add(sb.toString()); sb.setLength(0) }; '\r' -> {}; else -> sb.append(c) }
            i++
        }
        out.add(sb.toString()); return out
    }
    private fun csvCampo(s: String) = if (s.contains(',') || s.contains('"') || s.contains('\n')) "\"" + s.replace("\"", "\"\"").replace("\n", " ") + "\"" else s

    class Op(val t: Long, val tv: Long, val dir: Int, val pOlymp: Double, val pBot: Double, val res: Int?, val atr: Double, val verif: Boolean)
    class Datos(val sesion: String, val desde: Long, val hasta: Long, val histCsv: String, val ops: List<Op>)

    /** Filas del historial de la sesión (columnas útiles para el recorrido). Sesión vacía = la última del historial. */
    fun datosSesion(ctx: Context, sesionPedida: String): Datos? {
        // V7.28: se lee línea a línea (el historial ya es grande; antes se cargaba entero a memoria)
        val f = History.archivo(ctx); if (!f.exists()) return null
        val cab = try { f.bufferedReader().use { it.readLine() } } catch (e: Exception) { null } ?: return null
        val h = campos(cab); val idx = h.withIndex().associate { it.value to it.index }
        val iSes = idx["sesion"] ?: return null
        var sesion = sesionPedida
        if (sesion.isEmpty()) f.bufferedReader().useLines { seq -> seq.drop(1).forEach { ln -> if (ln.isNotBlank()) { val c = campos(ln); val v = c.getOrNull(iSes) ?: ""; if (v.isNotEmpty()) sesion = v } } }
        if (sesion.isEmpty()) return null
        val lines = ArrayList<String>(); lines.add(cab)
        f.bufferedReader().useLines { seq -> seq.drop(1).forEach { ln -> if (ln.contains(sesion)) lines.add(ln) } }
        val sb = StringBuilder(COLS_HIST.joinToString(",")).append('\n')
        val ops = ArrayList<Op>()
        var desde = Long.MAX_VALUE; var hasta = 0L
        fun g(c: List<String>, k: String) = idx[k]?.let { c.getOrNull(it) } ?: ""
        for (k in 1 until lines.size) {
            val ln = lines[k]; if (ln.isBlank() || !ln.contains(sesion)) continue
            val c = campos(ln); if (c.getOrNull(iSes) != sesion) continue
            sb.append(COLS_HIST.joinToString(",") { csvCampo(g(c, it)) }).append('\n')
            val t = g(c, "epoch_ms").toLongOrNull() ?: continue
            val tv = g(c, "t_vencimiento").toLongOrNull() ?: 0L
            desde = minOf(desde, t); hasta = maxOf(hasta, t, tv)
            if (g(c, "tipo") == "dictamen") {
                val tok = g(c, "t_toque_ok").toLongOrNull() ?: t
                val res = when (g(c, "resultado")) { "acierto" -> 1; "fallo" -> 0; else -> null }
                ops.add(Op(tok, if (tv > 0) tv else tok + 60_000L, if (g(c, "direccion") == "SUBE") 1 else -1,
                    g(c, "olymp_precio_entrada").toDoubleOrNull() ?: Double.NaN, g(c, "entrada").toDoubleOrNull() ?: Double.NaN, res,
                    g(c, "atr").toDoubleOrNull() ?: Double.NaN, g(c, "resultado_verificado") == "si"))
            }
        }
        if (desde == Long.MAX_VALUE) return null
        return Datos(sesion, desde - 120_000L, maxOf(hasta, System.currentTimeMillis().coerceAtMost(hasta + 600_000L)) + 150_000L, sb.toString(), ops)
    }

    /** Precio segundo a segundo de la ventana (de la grabación). */
    fun ticks(ctx: Context, desde: Long, hasta: Long): Pair<LongArray, DoubleArray> {
        try { Recorder.flush(ctx) } catch (e: Exception) { }
        val ts = ArrayList<Long>(); val ps = ArrayList<Double>()
        val f = File(ctx.filesDir, "grabacion.csv")
        if (f.exists()) f.bufferedReader().useLines { seq -> seq.forEach { ln ->
            val a = ln.indexOf(','); if (a <= 0) return@forEach
            val t = ln.substring(0, a).toLongOrNull() ?: return@forEach
            if (t < desde || t > hasta) return@forEach
            val b = ln.indexOf(',', a + 1); val c = ln.indexOf(',', b + 1); if (b < 0 || c < 0) return@forEach
            val p = ln.substring(b + 1, c).toDoubleOrNull() ?: return@forEach
            ts.add(t); ps.add(p)
        } }
        return ts.toLongArray() to ps.toDoubleArray()
    }

    private fun recorte(ctx: Context, file: String, desde: Long, hasta: Long, cabecera: String): String {
        val f = File(ctx.filesDir, file)
        if (!f.exists()) return cabecera + "\n"
        val sb = StringBuilder()
        var first = true
        f.bufferedReader().useLines { seq -> seq.forEach { ln ->
            if (first) { sb.append(ln).append('\n'); first = false; return@forEach }
            val a = ln.indexOf(','); val t = if (a > 0) ln.substring(0, a).toLongOrNull() else null
            if (t != null && t in desde..hasta) sb.append(ln).append('\n')
        } }
        return sb.toString()
    }

    /**
     * Chequeo de integridad: el resultado que dio Olymp, ¿coincide con el precio que vio el bot? (entrada de Olymp →
     * precio 1,5 s después del vencimiento). Si las diferencias se reparten a favor y en contra, no hay sesgo.
     */
    fun integridad(d: Datos, tk: Pair<LongArray, DoubleArray>): String {
        val (ts, ps) = tk
        fun precio(t: Long): Double { var lo = 0; var hi = ts.size - 1; var i = -1
            while (lo <= hi) { val m = (lo + hi) ushr 1; if (ts[m] <= t) { i = m; lo = m + 1 } else hi = m - 1 }
            return if (i >= 0) ps[i] else Double.NaN }
        var n = 0; var ok = 0; var aFavor = 0; var enContra = 0; var cerca = 0
        val desl = ArrayList<Double>()
        for (o in d.ops) {
            if (o.res == null || o.pOlymp.isNaN()) continue
            val px = precio(o.tv + 1500L); if (px.isNaN()) continue
            val m = (px - o.pOlymp) * o.dir
            n++
            if ((m > 0) == (o.res == 1)) ok++ else { if (o.res == 1) aFavor++ else enContra++; if (o.atr > 0 && abs(m) < 0.15 * o.atr) cerca++ }
            if (!o.pBot.isNaN() && o.atr > 0) desl.add((o.pOlymp - o.pBot) * o.dir / o.atr)
        }
        val sb = StringBuilder("CHEQUEO DE INTEGRIDAD · sesión ${d.sesion}\n")
        if (n == 0) return sb.append("Sin operaciones con precio de entrada de Olymp para comparar.\n").toString()
        val dif = aFavor + enContra
        val sesgo = dif >= 8 && abs(aFavor - enContra) > 2 * Math.sqrt(dif.toDouble())
        sb.append(String.format(Locale.US, "Resultados de Olymp que coinciden con el precio visto: %d/%d (%.0f %%)\n", ok, n, ok * 100.0 / n))
        sb.append("Diferencias: $aFavor a favor del bot · $enContra en contra · $cerca de ellas por centavos\n")
        if (desl.isNotEmpty()) { desl.sort(); sb.append(String.format(Locale.US, "Deslizamiento típico de la entrada: %+.2f ATR (+ = en contra)\n", desl[desl.size / 2])) }
        sb.append("Verificadas con el saldo: ${d.ops.count { it.verif }}/${d.ops.size}\n")
        sb.append(if (sesgo) "🔎 Las diferencias se cargan hacia un lado: revisar en las próximas sesiones.\n"
                  else "✅ Las diferencias se reparten a favor y en contra: sin señal de sesgo contra el bot.\n")
        return sb.toString()
    }

    /** HTML del recorrido de la sesión (null si aún no hay datos). También devuelve el texto de integridad. */
    fun generar(ctx: Context, sesion: String, version: String): Pair<String, String>? {
        val d = datosSesion(ctx, sesion) ?: return null
        val tk = ticks(ctx, d.desde, d.hasta)
        val sbT = StringBuilder("epoch_ms,precio\n")
        for (i in tk.first.indices) sbT.append(tk.first[i]).append(',').append(String.format(Locale.US, "%.6f", tk.second[i])).append('\n')
        val s = JSONObject()
            .put("id", d.sesion)
            .put("ticks", sbT.toString())
            .put("hist", d.histCsv)
            .put("sar", recorte(ctx, "sar_decisiones.csv", d.desde, d.hasta, "epoch_ms"))
            .put("virt", recorte(ctx, "sar_virtuales.csv", d.desde, d.hasta, "epoch_ms"))
            .put("sarev", recorte(ctx, "sar_eventos.csv", d.desde, d.hasta, "epoch_ms"))
            .put("piloto", recorte(ctx, "piloto_cambios.csv", d.desde, d.hasta, "epoch_ms"))
            .put("ev", recorte(ctx, EventosSesion.FILE, d.desde, d.hasta, EventosSesion.HEADER))
            .put("bruj", recorte(ctx, "brujula.csv", d.desde, d.hasta, BrujulaV7.CAB))
            .put("cons", recorte(ctx, "consejo.csv", d.desde, d.hasta, ConsejoV7.CAB))
        val fecha = java.text.SimpleDateFormat("d MMM yyyy HH:mm", Locale("es")).format(java.util.Date())
        val datos = JSONObject().put("generado", "generado por el bot el $fecha").put("version", version).put("sesiones", JSONArray().put(s))
        val tpl = ctx.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val html = tpl.replace("/*__RECORRIDO__*/", "window.RECORRIDO=" + datos.toString() + ";")
        return html to integridad(d, tk)
    }
}
