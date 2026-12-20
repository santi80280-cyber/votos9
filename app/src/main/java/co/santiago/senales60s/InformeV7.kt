package co.santiago.senales60s

import java.util.Locale
import kotlin.math.*

/** V7 · Informe legible del estado del motor: solo números medidos (nunca porcentajes inventados). */
object InformeV7 {
    fun texto(m: MotorV7?, lat: Latencias?, migracion: String, carga: String, payout: Double = 0.85): String {
        if (m == null) return "La lectura no está encendida: inicia la lectura para ver el estado de V7.\n\n$migracion"
        val sb = StringBuilder(); val now = System.currentTimeMillis(); val be = 1 / (1 + payout)
        fun l(s: String) { sb.append(s).append('\n') }
        l("ESTADO"); l("Activo: ${m.activo} · velas ${m.velaActual()} s · régimen ${MotorV7.REG[m.regimen] ?: m.regimen} · volatilidad ${m.vol}")
        l(m.riesgo.estado(now))
        if (carga.isNotEmpty()) l(carga)
        if (migracion.isNotEmpty()) l("Migración: $migracion")
        l(""); l("CAMPEÓN Y CANDIDATO (operaciones simuladas, prequenciales)")
        for ((k, h) in m.selector.total) l(String.format(Locale.US, "%s%s: %d/%d%s · %+.3f u por operación", if (k == m.selector.campeon) "🏆 " else "   ", m.selector.nombre(k), h.w, h.ops,
            if (h.ops > 0) String.format(Locale.US, " = %.1f %%", 100.0 * h.w / h.ops) else "", h.evOp))
        if (m.selector.ultimoCambio.isNotEmpty()) l("Último: " + m.selector.ultimoCambio)
        l(""); l("CALIBRACIÓN (lo que dijo el modelo vs lo que pasó)")
        for ((n, c) in listOf("Bayes" to m.calB, "Logístico" to m.calL)) {
            l(if (c.tot > 0) String.format(Locale.US, "%s: %.0f resultados · Brier %.4f · log loss %.4f · error de calibración %.1f puntos", n, c.tot, c.brierMedio(), c.loglossMedio(), c.ece() * 100) else "$n: sin resultados aún")
            val t = c.tabla(); if (t.isNotEmpty()) sb.append(t)
        }
        for (h in MotorV7.HS) m.logitDe(h)?.takeIf { it.nEval > 0 }?.let { ml -> l(String.format(Locale.US, "Logístico %d s: %.0f etiquetas · acierto prequencial %.1f %% · Brier %.4f · log loss %.4f", h, ml.nEval, ml.acierto() * 100, ml.brierMedio(), ml.loglossMedio())) }
        l(""); l("RESULTADOS POR ESTRATEGIA en ${m.activo} (real verificado · simulado)")
        val r = m.memoria.resumen(m.activo, MemoriaV7.Fuente.REAL); val s = m.memoria.resumen(m.activo, MemoriaV7.Fuente.SIM)
        val ks = (r.keys + s.keys).toSortedSet()
        if (ks.isEmpty()) l("Sin resultados aún")
        for (k in ks) { val a = r[k]; val b = s[k]
            fun f(c: MemoriaV7.Celda?): String { if (c == null || c.tot < 1) return "0/0"; val w = m.memoria.wilson(c)!!
                return String.format(Locale.US, "%.0f/%.0f = %.1f %% (IC95 %.0f–%.0f %%)", c.w, c.tot, 100 * c.w / c.tot, w.first * 100, w.second * 100) }
            l("${MotorV7.nombre(k)}: real ${f(a)} · simulado ${f(b)}") }
        l(""); l("RESULTADOS POR RÉGIMEN en ${m.activo} (simulado)")
        for ((k, c) in m.memoria.resumenRegimen(m.activo, MemoriaV7.Fuente.SIM)) if (c.tot >= 1) l(String.format(Locale.US, "%s: %.0f/%.0f = %.1f %%", MotorV7.REG[k] ?: k, c.w, c.tot, 100 * c.w / c.tot))
        l(String.format(Locale.US, "Equilibrio con pago %.0f %%: %.1f %%", payout * 100, be * 100))
        l(""); l("MEMORIA"); l("Celdas: ${m.memoria.tamano()} · activos con memoria propia: ${m.memoria.activos().filter { it != MemoriaV7.GENERAL }.joinToString().ifEmpty { "ninguno aún" }}")
        l(""); l(m.sar.informe().trim())
        l(""); l("PÉRDIDAS ANALIZADAS"); l(m.perdidas.resumen())
        for (i in m.perdidas.informes.toList().takeLast(8).reversed()) l("· ${java.text.SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(java.util.Date(i.t))} ${i.fuente} ${MotorV7.nombre(i.estr)} ${i.h} s: ${i.texto}")
        if (lat != null) { l(""); l("LATENCIAS (P50 · P95 · P99)"); l(lat.texto()) }
        return sb.toString()
    }
}
