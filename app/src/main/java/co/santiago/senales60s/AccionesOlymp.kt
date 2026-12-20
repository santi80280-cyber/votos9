package co.santiago.senales60s

import android.os.Handler
import java.util.Locale
import kotlin.math.abs

/**
 * V7.12 · TOQUES DEL PILOTO EN OLYMP, ajustados a cómo se ve Olymp (capturas del 21/11):
 *
 *  VELA: el botón "▯ 20s" arriba a la derecha abre el panel "PERÍODO DE TIEMPO" con una fila que se desliza
 *        (5s 10s 15s 20s 30s 1m 2m 5m). Se toca la opción, se cierra el panel (atrás) y se verifica el botón de arriba.
 *  VENCIMIENTO: la caja "Duración 25s" abre un panel con una fila que se desliza (5 seg 15 seg 30 seg 45 seg 1 m …),
 *        una rueda h/min/seg y el botón "Finalizar". Se toca la opción, luego "Finalizar", y se verifica la caja.
 * Si la opción no está a la vista se desliza la fila (hasta 4 veces, hacia el lado que corresponde).
 * Si un control no aparece por su texto se usa la posición donde el usuario lo tocó la última vez.
 * Si algo falla, cierra el panel, deja todo como estaba y anota en piloto_diagnostico.txt lo que vio.
 */
class AccionesOlymp(private val h: Handler, private val altoPantalla: () -> Int, private val anchoPantalla: () -> Int, private val anotar: (String) -> Unit) {
    companion object {
        val reEtq = Regex("^(\\d{1,3})\\s?(s|seg\\.?|segundos|m|min\\.?|minutos?)$", RegexOption.IGNORE_CASE)
        /** "25s", "30 seg", "1 m", "2 min.", "01:00" → segundos. */
        fun segs(t0: String): Int? { val t = t0.trim()
            Regex("^(\\d{1,2}):(\\d{2})$").find(t)?.let { return it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
            val m = reEtq.find(t) ?: return null
            val v = m.groupValues[1].toInt(); return if (m.groupValues[2].lowercase().startsWith("m")) v * 60 else v }
    }

    /** Botón de la vela: texto de duración en la barra de arriba (el más a la derecha). */
    private fun controlVela(ns: List<TapService.Nodo>): TapService.Nodo? { val H = altoPantalla()
        return ns.filter { it.cy < H * 0.30 && segs(it.texto)?.let { s -> s in Rules.DURATIONS || s == 20 } == true }.maxByOrNull { it.cx } }
    /** Caja del vencimiento: el valor debajo de la etiqueta "Duración" (o, si no está, en el 55–85 % de la altura). */
    private fun controlVenc(ns: List<TapService.Nodo>): TapService.Nodo? {
        val et = ns.firstOrNull { it.texto.trim().equals("Duración", true) || it.texto.trim().equals("Duration", true) }
        if (et != null) ns.filter { segs(it.texto) != null && abs(it.cx - et.cx) < 160 && it.cy > et.cy && it.cy - et.cy < 140 }.minByOrNull { it.cy - et.cy }?.let { return it }
        val H = altoPantalla(); return ns.firstOrNull { it.cy >= H * 0.55 && it.cy <= H * 0.85 && reEtq.matches(it.texto.trim()) }
    }
    private fun recordado(pred: (String) -> Boolean): TapService.Clic? = TapService.instance?.clicsUsuario?.toList()?.lastOrNull { pred(it.texto) }

    fun leerVela(): Int? = TapService.instance?.nodos()?.let { controlVela(it) }?.let { segs(it.texto) }
    fun leerVenc(): Int? = TapService.instance?.nodos()?.let { controlVenc(it) }?.let { segs(it.texto) }

    fun cambiarVela(destino: Int, fin: (Boolean, String) -> Unit) =
        cambiar("vela", destino, { controlVela(it) }, { leerVela() }, cierre = { ns -> ns.any { it.texto.contains("PERÍODO", true) || it.texto.contains("PERIODO", true) || it.texto.trim().equals("Cerrar hoja", true) } }, finalizar = false, fin = fin)
    fun cambiarVenc(destino: Int, fin: (Boolean, String) -> Unit) =
        cambiar("vencimiento", destino, { controlVenc(it) }, { leerVenc() }, cierre = { ns -> ns.any { it.texto.trim().equals("Finalizar", true) } }, finalizar = true, fin = fin)

    private fun cambiar(que: String, destino: Int, control: (List<TapService.Nodo>) -> TapService.Nodo?, leer: () -> Int?,
                        cierre: (List<TapService.Nodo>) -> Boolean, finalizar: Boolean, fin: (Boolean, String) -> Unit) {
        val ts = TapService.instance ?: return fin(false, "accesibilidad apagada")
        val ns = ts.nodos(); val c = control(ns)
        if (c != null && segs(c.texto) == destino) return fin(true, "$que ya estaba en ${PilotoTemporalidad.Conf.etq(destino)}")
        val pos = c?.let { it.cx to it.cy } ?: recordado { reEtq.matches(it.trim()) || it.contains("Duración", true) }?.let { it.cx to it.cy }
            ?: run { diagnostico(que, "no encontré el botón", ns); return fin(false, "no encontré el botón de $que") }
        ts.tocarPiloto(pos.first.toFloat(), pos.second.toFloat()) { ok ->
            if (!ok) return@tocarPiloto fin(false, "el toque de $que no se ejecutó")
            h.postDelayed({ elegir(que, destino, pos, leer, cierre, finalizar, fin, 0) }, 900)
        }
    }

    private fun etiquetas(s: Int) = (if (s < 60) listOf("${s}s", "$s s", "$s seg", "$s seg.", "$s segundos", String.format(Locale.US, "00:%02d", s))
        else listOf("${s / 60}m", "${s / 60} m", "${s / 60} min", "${s / 60} min.", "${s / 60} minuto", "${s / 60} minutos", String.format(Locale.US, "%02d:00", s / 60))).map { it.lowercase() }

    private fun elegir(que: String, destino: Int, abrir: Pair<Int, Int>, leer: () -> Int?, cierre: (List<TapService.Nodo>) -> Boolean,
                       finalizar: Boolean, fin: (Boolean, String) -> Unit, desliz: Int) {
        val ts = TapService.instance ?: return fin(false, "accesibilidad apagada")
        val ns = ts.nodos(); val et = etiquetas(destino)
        // opciones del panel: textos de duración que NO son el botón que se tocó
        val opciones = ns.filter { segs(it.texto) != null && (abs(it.cy - abrir.second) > 40 || abs(it.cx - abrir.first) > 40) }
        val op = opciones.filter { it.texto.trim().lowercase() in et }.minByOrNull { abs(it.cy - abrir.second) }
        if (op != null) {
            ts.tocarPiloto(op.cx.toFloat(), op.cy.toFloat()) { _ -> h.postDelayed({ cerrar(que, destino, leer, cierre, finalizar, fin) }, 800) }
            return
        }
        // no está a la vista: deslizar la fila de opciones hacia donde debería estar
        val fila = opciones.filter { segs(it.texto) != null && it.cy > altoPantalla() * 0.35 }
        if (fila.isNotEmpty() && desliz < 4) {
            val y = fila.groupBy { it.cy / 30 }.maxByOrNull { it.value.size }!!.value.first().cy.toFloat()
            val maxV = fila.mapNotNull { segs(it.texto) }.maxOrNull() ?: 0
            val W = anchoPantalla().toFloat().coerceAtLeast((fila.maxOf { it.cx } + 60).toFloat())
            val haciaMayores = destino > maxV
            val (x1, x2) = if (haciaMayores) W * 0.80f to W * 0.25f else W * 0.25f to W * 0.80f
            ts.deslizar(x1, y, x2, y, 350) { _ -> h.postDelayed({ elegir(que, destino, abrir, leer, cierre, finalizar, fin, desliz + 1) }, 700) }
            return
        }
        diagnostico(que, "no encontré la opción ${PilotoTemporalidad.Conf.etq(destino)}", ns)
        salir(ns, cierre, finalizar) { fin(false, "no encontré la opción ${PilotoTemporalidad.Conf.etq(destino)} de $que (cerré el panel)") }
    }

    /** Cierra el panel: "Finalizar" si existe; si sigue abierto, atrás. */
    private fun salir(ns: List<TapService.Nodo>, cierre: (List<TapService.Nodo>) -> Boolean, finalizar: Boolean, despues: () -> Unit) {
        val ts = TapService.instance ?: return despues()
        val fz = if (finalizar) ns.firstOrNull { it.texto.trim().equals("Finalizar", true) } else null
        if (fz != null) { ts.tocarPiloto(fz.cx.toFloat(), fz.cy.toFloat()) { _ -> h.postDelayed({ if (cierre(ts.nodos())) ts.atras(); h.postDelayed(despues, 600) }, 700) }; return }
        if (cierre(ns)) ts.atras()   // el panel de Olymp ("Cerrar hoja") se cierra con atrás
        h.postDelayed(despues, 700)
    }

    private fun cerrar(que: String, destino: Int, leer: () -> Int?, cierre: (List<TapService.Nodo>) -> Boolean, finalizar: Boolean, fin: (Boolean, String) -> Unit) {
        val ns = TapService.instance?.nodos() ?: emptyList()
        salir(ns, cierre, finalizar) {
            val v = leer()
            if (v == destino) fin(true, "$que en ${PilotoTemporalidad.Conf.etq(destino)}")
            else { diagnostico(que, "después de elegir se lee ${v ?: "nada"}", TapService.instance?.nodos() ?: emptyList())
                fin(false, "$que no quedó en ${PilotoTemporalidad.Conf.etq(destino)} (se lee ${v?.let { PilotoTemporalidad.Conf.etq(it) } ?: "nada"})") }
        }
    }

    private fun diagnostico(que: String, motivo: String, ns: List<TapService.Nodo>) =
        anotar("${System.currentTimeMillis()} · $que · $motivo · altura ${altoPantalla()}\n" + ns.joinToString("\n") { "  '${it.texto}' (${it.cx},${it.cy}) ${it.ancho}x${it.alto}" } + "\n")
}
