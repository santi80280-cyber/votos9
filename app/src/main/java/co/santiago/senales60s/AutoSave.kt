package co.santiago.senales60s

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * VOTOS V1.1 · GUARDADO AUTOMÁTICO DE REPORTES.
 * Copia cada reporte a Descargas/SenalesVOTOS/auto/ con un nombre fijo (se sobrescribe y queda siempre al día):
 *  - los reportes livianos cada 2 min y al detener;
 *  - la grabación y los patrones (pesados) cada 30 min y al detener.
 * Así, aunque la app se cierre, se detenga o se desinstale, los registros quedan en el teléfono.
 * Lo aprendido (pesos de los votos, modelo, niveles, patrones) ya se guarda dentro de la app a medida que aprende.
 */
object AutoSave {
    /** V4.2: carpeta propia de la app nueva (la anterior queda intacta en SenalesVOTOS/auto para restaurar). */
    const val FOLDER = "SenalesVOTOS/auto2"
    @Volatile var lastSaveT = 0L; private set
    @Volatile var lastBigT = 0L; private set
    @Volatile var lastMsg = "Guardado automático: aún no"

    /**
     * V7.28 · Un reporte: o un archivo en disco (se copia EN FLUJO, de a 64 KB, sin cargarlo a memoria) o un texto corto.
     * Antes cada reporte se leía entero a memoria: la grabación ya pasa de 50 MB y al guardarla (cada 30 min, y al pedir
     * el TODO o el recorrido) la app necesitaba más de 150 MB de golpe → Android la cerraba ("se cierra sola") y, mientras
     * tanto, el teléfono se ponía lento y la lectura del precio se caía.
     */
    class Item(val nombre: String, val archivo: File? = null, val texto: String? = null, val vacio: String = "") {
        val kb: Long get() = (archivo?.takeIf { it.exists() }?.length() ?: (texto ?: vacio).length.toLong()) / 1024
        fun copiar(out: java.io.OutputStream) {
            val f = archivo
            if (f != null && f.exists()) f.inputStream().use { it.copyTo(out, 1 shl 16) }
            else out.write((texto ?: vacio).toByteArray(Charsets.UTF_8))
        }
    }
    private fun arch(ctx: Context, nombre: String, file: String, vacio: String) = Item(nombre, File(ctx.filesDir, file), vacio = vacio)

    /** Reportes livianos. */
    private fun light(ctx: Context): List<Item> {
        val a = File(ctx.filesDir, "niveles.csv")
        val b = File(ctx.filesDir, "niveles_operaciones.csv")
        val chico = { f: File, v: String -> if (f.exists() && f.length() < 2_000_000L) f.readText() else if (f.exists()) "(archivo grande: ver aparte)\n" else v }
        val niveles = chico(a, "sin toques medidos aún\n") + "\n# operaciones reales cerca de un nivel\n" + chico(b, "sin operaciones aún\n")
        return listOf(
            Item("senalesvotos_historial.csv", History.archivo(ctx), vacio = History.HEADER + "\n"),
            arch(ctx, "senalesvotos_vencimientos.csv", "vencimientos.csv", "sin operaciones de 30 s aún\n"),
            arch(ctx, "senalesvotos_filtradas.csv", FilteredGhosts.FILE, "sin registros aún\n"),
            Item("senalesvotos_niveles.csv", texto = niveles),
            arch(ctx, "senalesvotos_bloques.csv", "bloques.csv", "sin registros\n"),
            arch(ctx, "senalesvotos_reanalisis.csv", "reanalisis.csv", "sin registros\n"),
            Item("senalesvotos_momentum.csv", MomentumCandidate.archivo(ctx.filesDir), vacio = "sin registros\n"),
            arch(ctx, "senalesvotos_lecciones.csv", Lessons.FILE, "sin lecciones aún\n"),
            arch(ctx, "senalesvotos_seguimiento.csv", LiveTester.FILE, "sin operaciones seguidas aún\n"),
            arch(ctx, "senalesvotos_presesion.txt", "presesion.txt", "pre-sesión aún no corre\n"),
            arch(ctx, "senalesvotos_boleta.txt", "boleta.txt", "aún no hay boleta (se escribe al detener)\n"),
            arch(ctx, "senalesvotos_sar_decisiones.csv", "sar_decisiones.csv", "sin decisiones del SAR aún\n"),
            arch(ctx, "senalesvotos_sar_virtuales.csv", "sar_virtuales.csv", "sin oportunidades virtuales aún\n"),
            arch(ctx, "senalesvotos_sar_eventos.csv", "sar_eventos.csv", "sin eventos del SAR aún\n"),
            arch(ctx, "senalesvotos_piloto_cambios.csv", "piloto_cambios.csv", "el piloto aún no ha cambiado nada\n"),
            arch(ctx, "senalesvotos_piloto_diagnostico.txt", "piloto_diagnostico.txt", "sin diagnósticos del piloto\n"),
            arch(ctx, "senalesvotos_fallos.txt", "fallos.txt", "sin fallos registrados\n"),
            arch(ctx, "senalesvotos_eventos_sesion.csv", EventosSesion.FILE, EventosSesion.HEADER + "\n"),
            arch(ctx, "senalesvotos_brujula.csv", "brujula.csv", BrujulaV7.CAB + "\n"),
            arch(ctx, "senalesvotos_consejo.csv", "consejo.csv", ConsejoV7.CAB + "\n"),
            arch(ctx, "senalesvotos_escaner_informe.txt", "escaner_informe.txt", "el escáner aún no ha escrito su informe\n"),
            arch(ctx, "senalesvotos_escaner_fantasmas.csv", "escaner_fantasmas.csv", Escaner.CAB + "\n"),
            arch(ctx, "senalesvotos_controles.csv", "controles.csv", Compuerta.CAB + "\n"),
            arch(ctx, "senalesvotos_ciclo.csv", "ciclo.csv", Ciclo.CAB + "\n"),
            arch(ctx, "senalesvotos_sombra_controles.csv", "sombra_controles.csv", Vida.CAB_SOMBRA + "\n"),
            arch(ctx, "senalesvotos_vida_eventos.csv", "vida_eventos.csv", "epoch_ms,evento,agente,detalle\n"),
            arch(ctx, "senalesvotos_manuales.csv", "manuales.csv", Manuales.CAB + "\n"),
            arch(ctx, "senalesvotos_libreta.csv", "libreta.csv", Libreta.CAB + "\n"),
            arch(ctx, "senalesvotos_auditor.csv", "auditor.csv", Auditor.CAB + "\n"),
            arch(ctx, "senalesvotos_informe_aprendizaje.txt", "informe_aprendizaje.txt", "(sin datos aún)\n"),
            arch(ctx, "RESUMEN_para_Claude.md", "informe_aprendizaje.txt", "(sin datos aún)\n"),
            arch(ctx, "senalesvotos_cerebro.json", "cerebro.json", "{}\n"),
            arch(ctx, "senalesvotos_niveles_motor.csv", "niveles_motor.csv", Niveles.CAB + "\n"),
            arch(ctx, "senalesvotos_niveles_motor.json", "niveles.json", "{}\n"),
            arch(ctx, "senalesvotos_alma.md", "alma.md", "el bot aún no ha escrito su alma\n"),
            arch(ctx, "senalesvotos_vida.json", "vida.json", "{}\n"),
            arch(ctx, "senalesvotos_lectura.csv", "lectura.csv", "sin mediciones de lectura aún\n"),
            arch(ctx, "senalesvotos_esperas.csv", "esperas.csv", MotorV7.ESPERAS_CAB + "\n"),
            arch(ctx, "senalesvotos_vencimientos_fantasma.csv", "vencimientos_fantasma.csv", "sin mediciones aún\n"),
            arch(ctx, "senalesvotos_vencimientos_reales.csv", "vencimientos_reales.csv", "sin mediciones aún\n"),
            arch(ctx, "senalesvotos_entradas_v81.csv", "entradas_v81.csv", EntradasV81.CAB + "\n")
        )
    }

    private fun heavy(ctx: Context): List<Item> = listOf(
        Item("senalesvotos_grabacion.csv", Recorder.archivo(ctx), vacio = Recorder.HEADER + "\n"),
        Item("senalesvotos_patrones.csv", PatternMemory.archivo(ctx.filesDir), vacio = "sin patrones\n")
    )

    /**
     * V7.29 · Registros que crecen sin fin (SAR, brújula, consejo, filtradas…): si pasan de 4 MB, la parte vieja se ARCHIVA
     * comprimida (gzip, ~10 veces más chica) en archivo/ y el archivo activo se queda con los últimos 1,5 MB. No se borra
     * nada: los archivados van en el TODO. El historial de operaciones y la grabación de precios no se tocan.
     */
    private val RECORTABLES = listOf("sar_decisiones.csv", "sar_virtuales.csv", "sar_eventos.csv", "brujula.csv", "consejo.csv",
        "piloto_diagnostico.txt", "piloto_cambios.csv", "bloques.csv", "reanalisis.csv", "seguimiento_vivo.csv", "lectura.csv",
        "eventos_sesion.csv", "vencimientos.csv", "fantasmas_filtradas.csv", "esperas.csv")
    fun recortarRegistros(ctx: Context) {
        for (n in RECORTABLES + listOf(FilteredGhosts.FILE, LiveTester.FILE)) try { recortar(File(ctx.filesDir, n)) } catch (e: Exception) { }
    }
    internal fun recortar(f: File, max: Long = 4_000_000L, deja: Long = 1_500_000L) {
        if (!f.exists() || f.length() <= max) return
        val cab = f.bufferedReader().use { it.readLine() } ?: return
        val tmp = File(f.parentFile, f.name + ".tmp")
        val dirA = File(f.parentFile, "archivo").apply { mkdirs() }
        val sello = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        java.io.RandomAccessFile(f, "r").use { r ->
            r.seek(f.length() - deja)
            while (true) { val b = r.read(); if (b < 0 || b == '\n'.code) break }
            val corte = r.filePointer
            // la parte vieja (0..corte) se guarda comprimida antes de quitarla del archivo activo
            val gz = File(dirA, f.name + "." + sello + ".gz")
            java.util.zip.GZIPOutputStream(gz.outputStream().buffered(1 shl 16)).use { z ->
                f.inputStream().use { inp -> val buf = ByteArray(1 shl 16); var falta = corte
                    while (falta > 0) { val n = inp.read(buf, 0, minOf(buf.size.toLong(), falta).toInt()); if (n <= 0) break; z.write(buf, 0, n); falta -= n } }
            }
            r.seek(corte)
            tmp.outputStream().buffered(1 shl 16).use { o ->
                o.write((cab + "\n").toByteArray(Charsets.UTF_8))
                val buf = ByteArray(1 shl 16); while (true) { val n = r.read(buf); if (n <= 0) break; o.write(buf, 0, n) }
            }
        }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    /** V7.16: último recorrido y último archivo consolidado (para abrirlos o compartirlos desde la app). */
    @Volatile var lastRecorrido: Uri? = null; private set
    @Volatile var lastTodo: Uri? = null; private set
    @Volatile var lastTodoNombre = ""; private set
    @Volatile var version = ""

    /** Llamar desde un hilo de fondo. full = también los pesados + recorrido + archivo consolidado único. */
    @Synchronized
    fun save(ctx: Context, full: Boolean) {
        var ok = 0; var bad = 0
        recortarRegistros(ctx)
        val items = light(ctx) + (if (full) heavy(ctx) else emptyList())
        for (it in items) if (writeUri(ctx, it.nombre, null, "text/csv") { o -> it.copiar(o) } != null) ok++ else bad++
        val now = System.currentTimeMillis()
        lastSaveT = now
        if (full) lastBigT = now
        var extra = ""
        if (full) try { extra = consolidar(ctx, items) } catch (e: Throwable) { extra = " · consolidado con error: ${e.message}" }
        lastMsg = "Guardado automático " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(now)) +
            " en Descargas/$FOLDER ($ok archivos" + (if (bad > 0) ", $bad con error" else "") + ")" + extra
    }

    /**
     * V7.16 · UN SOLO ARCHIVO PARA ENVIAR: senalesvotos_TODO_<sesión>.zip con TODOS los reportes (nada se pierde),
     * el recorrido visual de la sesión, el chequeo de integridad y un índice. Además deja el recorrido como .html
     * suelto para abrirlo directo en el teléfono. El nombre lleva la sesión: no se crean copias "(1)", "(2)"…
     */
    private fun consolidar(ctx: Context, items: List<Item>): String {
        val ses = History.session
        val tag = ses.ifEmpty { java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) }
        val rec = try { Recorrido.generar(ctx, ses, version) } catch (e: Throwable) { null }
        val nRec = "senalesvotos_recorrido_$tag.html"
        if (rec != null) lastRecorrido = writeUri(ctx, nRec, rec.first.toByteArray(), "text/html") ?: lastRecorrido
        val todos = ArrayList(items)
        if (rec != null) { todos.add(Item(nRec, texto = rec.first)); todos.add(Item("senalesvotos_integridad.txt", texto = rec.second)) }
        // V7.29: registros archivados (comprimidos) para que no se pierda nada
        File(ctx.filesDir, "archivo").listFiles()?.sortedBy { it.name }?.forEach { todos.add(Item("archivo/" + it.name, it)) }
        val indice = StringBuilder("SEÑALES VOTOS · ARCHIVO CONSOLIDADO\nSesión: $tag · versión $version · ")
            .append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())).append("\n\nContenido:\n")
        for (t in todos) indice.append(String.format(java.util.Locale.US, "  %-48s %8d KB\n", t.nombre, t.kb))
        indice.append("\nAbre ").append(nRec).append(" en el navegador para ver el recorrido de la sesión.\n")
        val nZip = "senalesvotos_TODO_$tag.zip"
        // Se escribe en flujo (sin copiar todo a memoria): los reportes pesados pueden pasar de 50 MB
        val u = writeUri(ctx, nZip, null, "application/zip") { out ->
            val z = java.util.zip.ZipOutputStream(java.io.BufferedOutputStream(out, 1 shl 16))
            val w = java.io.OutputStreamWriter(z, Charsets.UTF_8)
            z.putNextEntry(java.util.zip.ZipEntry("LEEME_indice.txt")); w.write(indice.toString()); w.flush(); z.closeEntry()
            for (t in todos) { z.putNextEntry(java.util.zip.ZipEntry(t.nombre)); t.copiar(z); z.closeEntry() }
            z.finish(); z.flush()
        }
        if (u != null) { lastTodo = u; lastTodoNombre = nZip }
        return if (u != null) " · 📦 todo en un solo archivo: $nZip" + (if (rec != null) " · 📊 recorrido listo" else "") else " · no se pudo escribir el consolidado"
    }

    /** Cada 2 min los livianos; cada 30 min todo. */
    fun tick(ctx: Context, now: Long) {
        // V7.28: livianos cada 5 min; los pesados (grabación, patrones, recorrido y TODO) ya no se copian solos durante
        // la sesión: se guardan al detener o con los botones "Enviar TODO" / "Ver el recorrido".
        if (now - lastSaveT < 300_000L) return
        save(ctx, false)
    }


    /** Escribe en Descargas/[FOLDER] (sobrescribe si ya existe) y devuelve la dirección del archivo. */
    fun writeUri(ctx: Context, name: String, bytes: ByteArray?, mime: String, escribir: ((java.io.OutputStream) -> Unit)? = null): Uri? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = ctx.contentResolver
            val rel = Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/"
            var uri: Uri? = null
            cr.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
                MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                arrayOf(name, rel), null)?.use { c ->
                if (c.moveToFirst()) uri = android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0))
            }
            if (uri == null) {
                val v = ContentValues()
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime)
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
            }
            val u = uri
            if (u == null) null else { cr.openOutputStream(u, "wt")?.use { if (escribir != null) escribir(it) else it.write(bytes ?: ByteArray(0)) }; u }
        } else {
            val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "auto")
            dir.mkdirs()
            val f = File(dir, name); f.outputStream().use { if (escribir != null) escribir(it) else it.write(bytes ?: ByteArray(0)) }
            Uri.fromFile(f)
        }
    } catch (e: Exception) { null }
}
