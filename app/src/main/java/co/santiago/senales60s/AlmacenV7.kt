package co.santiago.senales60s

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * V7 · ALMACENAMIENTO, RESPALDOS Y MIGRACIÓN.
 *
 *  - memoria_v7.json   memoria por activo (sombra / simulada / real)
 *  - modelo_v7.json    modelos logísticos, calibración, campeón/candidato, riesgo del día, análisis de pérdidas
 *  - ticks_v7.json     últimos precios del activo (para no empezar de cero al volver a encender)
 * Cada escritura es atómica (archivo temporal + renombrar) y conserva 3 respaldos (.1 .2 .3).
 * Al primer arranque de V7 se migra la memoria V6 (preferencia "v6mem") a la memoria general, guardando antes una
 * copia intacta en respaldo_v6_<fecha>.json. La memoria V6 NO se borra.
 */
object AlmacenV7 {
    private fun f(ctx: Context, n: String) = File(ctx.filesDir, n)

    @Synchronized fun escribir(ctx: Context, nombre: String, txt: String) {
        val dst = f(ctx, nombre)
        if (dst.exists()) {
            for (i in 2 downTo 1) { val a = f(ctx, "$nombre.$i"); if (a.exists()) a.renameTo(f(ctx, "$nombre.${i + 1}")) }
            // respaldo solo si el actual es válido (no se rota un archivo dañado encima de uno bueno)
            if (legible(dst)) dst.copyTo(f(ctx, "$nombre.1"), overwrite = true)
        }
        val tmp = f(ctx, "$nombre.tmp"); tmp.writeText(txt); if (!tmp.renameTo(dst)) { dst.writeText(txt); tmp.delete() }
    }
    private fun legible(x: File) = try { JSONObject(x.readText()); true } catch (e: Exception) { false }

    /** Lee el archivo; si está dañado, usa el respaldo más reciente que se pueda leer. */
    fun leer(ctx: Context, nombre: String): String? {
        for (c in listOf(nombre, "$nombre.1", "$nombre.2", "$nombre.3")) { val x = f(ctx, c); if (x.exists() && legible(x)) return x.readText() }
        return null
    }

    /** Crea el motor V7 con memoria, modelo y precios recientes; migra V6 si hace falta. Devuelve el motor y el informe. */
    fun cargar(ctx: Context, semillaV6: String?): Pair<MotorV7, String> {
        val m = MotorV7(); val inf = StringBuilder()
        val mem = leer(ctx, "memoria_v7.json")
        if (mem != null) {
            val (ok, malas) = try { m.memoria.fromJson(JSONObject(mem)) } catch (e: Exception) { 0 to -1 }
            inf.append("Memoria V7: $ok celdas" + if (malas > 0) " ($malas descartadas por datos inválidos)" else "").append('\n')
        }
        if (m.memoria.tamano() == 0) {
            val v6 = Prefs.getString(ctx, "v6mem").ifEmpty { f(ctx, "senalesvotos_v6memoria.json").takeIf { it.exists() }?.readText() ?: "" }
            if (v6.isNotBlank()) {
                val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(java.util.Date())
                try { f(ctx, "respaldo_v6_$ts.json").writeText(v6) } catch (e: Exception) { }
                val r = m.memoria.migrarV6(v6, 1.0)
                inf.append("MIGRACIÓN V6.6 → V7: ${r.detalle} (copia intacta en respaldo_v6_$ts.json)").append('\n')
                Prefs.setString(ctx, "v7Migracion", r.detalle + " · " + ts)
            }
            if (m.memoria.tamano() == 0) { val r = m.memoria.migrarV6(semillaV6, 0.5); inf.append("Semilla histórica: ${r.detalle}").append('\n') }
        }
        inf.append(m.cargarModelo(leer(ctx, "modelo_v7.json"))).append('\n')
        // V7.2: autoaprendizaje con el historial propio de la app (solo lo que no se ha importado todavía).
        try {
            val desde = Prefs.getString(ctx, "v72ImportHasta").toLongOrNull() ?: 0L
            val f = File(ctx.filesDir, "historial.csv")
            if (f.exists()) { val r = ImportadorHistorial.importar(f.readText(), m.memoria, desde)
                if (r.hasta > desde) Prefs.setString(ctx, "v72ImportHasta", r.hasta.toString())
                if (r.reales + r.simuladas > 0) { inf.append(r.texto()).append('\n'); Prefs.setString(ctx, "v72Importe", r.texto()); guardar(ctx, m) } }
        } catch (e: Exception) { inf.append("Historial propio no leído: ${e.message}").append('\n') }
        val n = m.restaurarTicks(leer(ctx, "ticks_v7.json"), System.currentTimeMillis())
        if (n > 0) inf.append("Precios recientes recuperados: $n").append('\n')
        return m to inf.toString().trim()
    }

    /** Serializa (llamar desde el hilo del motor, para no leer estructuras mientras cambian). */
    fun textos(m: MotorV7): Triple<String, String, String> = Triple(m.memoria.toJson().toString(), m.modeloJson(), m.ticksJson())
    fun escribirTodo(ctx: Context, t: Triple<String, String, String>) {
        escribir(ctx, "memoria_v7.json", t.first); escribir(ctx, "modelo_v7.json", t.second); escribir(ctx, "ticks_v7.json", t.third)
    }
    fun guardar(ctx: Context, m: MotorV7) = escribirTodo(ctx, textos(m))

    /** Copia completa para exportar (memoria + modelo + migración). */
    fun exportar(ctx: Context): String = JSONObject().put("app", "SenalesVOTOS").put("version", 7)
        .put("fecha", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(java.util.Date()))
        .put("memoria", leer(ctx, "memoria_v7.json")?.let { JSONObject(it) } ?: JSONObject())
        .put("modelo", leer(ctx, "modelo_v7.json")?.let { JSONObject(it) } ?: JSONObject())
        .put("v6mem", Prefs.getString(ctx, "v6mem")).toString()

    /** Importa una copia exportada. Valida antes de escribir; devuelve el informe. */
    fun importar(ctx: Context, txt: String): String {
        val o = try { JSONObject(txt) } catch (e: Exception) { return "El archivo no es una copia válida" }
        if (o.optInt("version") != 7) return "La copia no es de V7"
        val prueba = MemoriaV7(); val (ok, malas) = prueba.fromJson(o.optJSONObject("memoria") ?: JSONObject())
        if (ok == 0) return "La copia no trae memoria válida"
        escribir(ctx, "memoria_v7.json", o.getJSONObject("memoria").toString())
        o.optJSONObject("modelo")?.let { escribir(ctx, "modelo_v7.json", it.toString()) }
        Prefs.setString(ctx, "v7RecargarReq", "1")
        return "Copia importada: $ok celdas" + (if (malas > 0) ", $malas descartadas" else "") + ". Se carga al volver a iniciar la lectura."
    }
}
