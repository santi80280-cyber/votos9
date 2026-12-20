package co.santiago.senales60s

import java.util.Locale

/**
 * V8.5 · ALMA (el «SOUL.md» del video, sin autoescritura de código).
 * El bot redacta cada pocos minutos quién es, para qué existe y qué ha aprendido, SOLO con lo que midió:
 * cada creencia lleva su n y su intervalo. No modifica su propio código ni sus reglas: las reglas que
 * cambian solas (ascensos) quedan escritas aquí con la evidencia que las justificó.
 */
object Alma {
    fun texto(version: String, vida: Vida, comp: Compuerta, ciclo: Ciclo, payout: Double, now: Long): String {
        val sb = StringBuilder()
        val be = Vida.be(payout) * 100
        sb.append("# Quién soy\n")
        sb.append("Soy el bot de Señales VOTOS ($version). Opero en demo sobre ${vida.activo.ifEmpty { "(activo sin identificar)" }}.\n\n")
        sb.append("# Objetivo\n")
        sb.append("Sobrevivir: solo arriesgo donde la evidencia (límite inferior de confianza) supera el equilibrio del pago (${String.format(Locale.US, "%.1f", be)} % con pago ${(payout * 100).toInt()} %). ")
        sb.append("No prometo rentabilidad; si no hay evidencia sigo en sombra y sigo aprendiendo.\n\n")
        sb.append("# Mi vida hoy\n")
        sb.append("- Presupuesto: ${String.format(Locale.US, "%.2f", vida.saldo)} de ${String.format(Locale.US, "%.1f", vida.presupuestoInicio)} u → ${vida.nivelVida()}\n")
        sb.append("- Operaciones reales hoy: ${vida.realesHoy} (ganadas ${vida.realesGanadas})\n")
        sb.append("- ${vida.resumen(payout, now)} · nacimientos ${vida.nacimientos} · muertes ${vida.muertes}\n\n")
        sb.append("# Ciclo de operaciones (denominadores explícitos)\n- ${ciclo.resumen()}\n\n")
        sb.append("# Lo que he aprendido (con evidencia)\n")
        val vv = comp.valorVetos(payout)
        if (vv.isEmpty()) sb.append("- Aún no tengo veredictos de mis controles.\n") else vv.forEach { sb.append("- $it\n") }
        val tops = vida.top(payout, now, 6)
        if (tops.isEmpty()) sb.append("- Todavía no hay agentes con evidencia suficiente.\n")
        for (a in tops) sb.append(String.format(Locale.US, "- %s · %s · acierto %.1f %% de %d (mín. creíble %.1f %%) · cartera %.1f\n",
            a.estado(payout, now), a.id, a.wTot() / Math.max(1.0, a.nTot()) * 100, a.nTot().toInt(), a.lcb() * 100, a.cartera))
        sb.append("\n# Reglas que sigo\n")
        sb.append("- Nada se abre con una operación sin confirmar, abierta o incierta.\n- Respeto las pausas del motor de riesgo en todas las rutas.\n")
        sb.append("- Techo del rango (>90 %, >1 ATR sobre el promedio): no compro. Piso (<10 %, >1 ATR bajo): no vendo (provisional).\n")
        sb.append("- Control «acuerdo»: ${if (comp.acuerdoActivo) "VETO DURO (ascendido por evidencia)" else "en laboratorio (solo mido)"}.\n")
        sb.append("- Un intento sin apertura confirmada no cuenta como ganancia ni pérdida ni entrena.\n")
        sb.append("\n# Límites que conozco\n")
        sb.append("- Mi ventaja de reversión en el techo (56 % con 0 s de retraso) desaparece con 1–2 s de retraso de entrada; mido todo con demora real.\n")
        sb.append("- Con pocos días de datos ninguna hipótesis se promueve por una sola sesión.\n")
        return sb.toString()
    }
}
