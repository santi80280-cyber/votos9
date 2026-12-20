package co.santiago.senales60s

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File

/**
 * V4.2 · RESTAURAR LO APRENDIDO Y LOS REGISTROS desde la carpeta de guardado automático
 * (Descargas/SenalesVOTOS/auto), que sobrevive a desinstalar o cambiar de app.
 *
 * Copia a la app: historial, vencimientos, filtradas, bloques, reanálisis, momentum, seguimiento, grabación y patrones.
 * Solo reemplaza un archivo si el de la carpeta tiene MÁS registros que el que ya hay en la app (nunca pisa lo más nuevo).
 * Con el historial restaurado, al iniciar la lectura la app reconstruye sola el selector de estrategias, el dictamen por
 * escenario, la franja de probabilidad, el activo por franja horaria, la máquina del tiempo y la memoria de patrones.
 */
object Restore {
    private val MAP = linkedMapOf(
        "senalesvotos_historial.csv" to "historial.csv",
        "senalesvotos_vencimientos.csv" to "vencimientos.csv",
        "senalesvotos_filtradas.csv" to FilteredGhosts.FILE,
        "senalesvotos_bloques.csv" to "bloques.csv",
        "senalesvotos_reanalisis.csv" to "reanalisis.csv",
        "senalesvotos_momentum.csv" to "candidato_momentum.csv",
        "senalesvotos_seguimiento.csv" to LiveTester.FILE,
        "senalesvotos_grabacion.csv" to "grabacion.csv",
        "senalesvotos_patrones.csv" to "patrones.csv"
    )

    /** Devuelve el informe para mostrar. Llamar en un hilo de fondo. */
    fun fromTree(ctx: Context, tree: Uri): String {
        val sb = StringBuilder()
        var restored = 0; var historial = false
        try {
            val docId = DocumentsContract.getTreeDocumentId(tree)
            val found = HashMap<String, Uri>()
            scan(ctx, tree, docId, found, 0)
            if (found.isEmpty()) return "No encontré archivos senalesvotos_*.csv en esa carpeta. Elige Descargas → SenalesVOTOS → auto."
            for ((ext, internal) in MAP) {
                val uri = found[ext]
                if (uri == null) { sb.append("· $ext: no está en la carpeta\n"); continue }
                val tmp = File(ctx.cacheDir, "restaurar_$internal")
                ctx.contentResolver.openInputStream(uri)?.use { inp -> tmp.outputStream().use { out -> inp.copyTo(out) } }
                val newLines = countLines(tmp)
                val dst = File(ctx.filesDir, internal)
                val oldLines = if (dst.exists()) countLines(dst) else 0
                if (newLines < 3) { sb.append("· $ext: vacío, lo dejo\n"); tmp.delete(); continue }
                if (newLines <= oldLines) { sb.append("· $ext: la app ya tiene igual o más ($oldLines registros), no lo toco\n"); tmp.delete(); continue }
                if (dst.exists()) dst.copyTo(File(ctx.filesDir, "$internal.antes_de_restaurar"), overwrite = true)
                tmp.copyTo(dst, overwrite = true); tmp.delete()
                restored++
                if (internal == "historial.csv") historial = true
                sb.append("✓ $ext: ${newLines - 1} registros restaurados\n")
            }
            if (historial) {
                // Lo que se reconstruye del historial se vuelve a calcular al iniciar la lectura.
                for (k in listOf("banditStats", "dictamenStats", "franjaProbStats", "activoStats")) Prefs.setString(ctx, k, "")
                for (n in listOf("aprendizaje.txt", "aprendizaje_anterior.txt")) {
                    val f = File(ctx.filesDir, n)
                    if (f.exists() && Prefs.getString(ctx, "votosStats").isNotEmpty()) f.delete()
                }
            }
        } catch (e: Exception) {
            sb.append("Error al restaurar: ${e.message}\n")
        }
        return "Restauración: $restored archivos.\n$sb" + (if (historial) "Al iniciar la lectura, la app reconstruye lo aprendido con el historial (tarda unos segundos)." else "")
    }

    private fun scan(ctx: Context, tree: Uri, docId: String, out: HashMap<String, Uri>, depth: Int) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val dirs = ArrayList<String>()
        ctx.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0); val name = c.getString(1) ?: continue; val mime = c.getString(2) ?: ""
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) { dirs.add(id); continue }
                // "senalesvotos_historial (1).csv" también vale; se queda con el más grande.
                val key = MAP.keys.firstOrNull { k -> name == k || (name.startsWith(k.removeSuffix(".csv")) && name.endsWith(".csv") && !name.removePrefix(k.removeSuffix(".csv")).contains("_20")) } ?: continue
                val size = c.getLong(3)
                val prev = out[key]
                if (prev == null || size > (sizes[key] ?: 0L)) { out[key] = DocumentsContract.buildDocumentUriUsingTree(tree, id); sizes[key] = size }
            }
        }
        if (depth < 2) for (d in dirs) scan(ctx, tree, d, out, depth + 1)
    }
    private val sizes = HashMap<String, Long>()

    private fun countLines(f: File): Int { var n = 0; f.bufferedReader().use { r -> while (r.readLine() != null) n++ }; return n }
}
