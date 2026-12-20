package co.santiago.senales60s

/**
 * V8.7 · DECISOR ÚNICO. Toda la decisión de operar sale de aquí (antes estaba repartida dentro de CaptureService y
 * no se podía probar). Así cada versión se prueba repitiendo sesiones reales completas antes de entregarse.
 *
 * Orden: 1) señal del escáner (con ventaja, o práctica demo si no es peor que una moneda)
 *        2) dirección: la del cerebro si ya maduró en ese mercado y vencimiento; si no, la de la lectura
 *        3) auditor: disparador con acierto < 50 %, o dirección en pausa por ir contra el movimiento
 *        4) compuerta de seguridad: una operación a la vez, techo/piso (ambos lados), pausas de volatilidad
 * Los frenos por racha los reemplaza el gestor de sesión; el control de «acuerdo» queda solo de laboratorio.
 */
class Decisor(
    private val escaner: Escaner, private val vida: Vida, private val compuerta: Compuerta,
    private val ciclo: Ciclo, private val cerebro: Cerebro, private val auditor: Auditor,
    private val niveles: Niveles? = null
) {
    // ───────────── V8.9.2 · lección inmediata ─────────────
    companion object { const val LECCION_MS = 300_000L }
    @Volatile var ultPerdT = 0L; private set
    @Volatile var ultPerdDir = 0; private set
    var leccionActiva = true
    private val leccionIds = HashSet<String>()
    var leccionN = 0; private set
    var leccionG = 0; private set
    var leccionSusp = false; private set
    private val leccionUlt = ArrayDeque<Boolean>()
    /** Resultado verificado de una operación (lo llama el servicio). */
    fun resultadoReal(id: String, t: Long, dir: Int, gano: Boolean, payout: Double): String? {
        if (!gano) { ultPerdT = t; ultPerdDir = dir } else if (dir == ultPerdDir) ultPerdDir = 0
        val esLec = synchronized(leccionIds) { leccionIds.remove(id) }
        if (!esLec) return null
        leccionN++; if (gano) leccionG++
        leccionUlt.addLast(gano); while (leccionUlt.size > 20) leccionUlt.removeFirst()
        val be = 1.0 / (1.0 + payout)
        if (!leccionSusp && leccionUlt.size >= 20 && leccionUlt.count { it } < be * 20) { leccionSusp = true; leccionActiva = false
            return "lección inmediata suspendida: sus últimas 20 operaciones al revés ganaron ${leccionUlt.count { it }} (bajo el equilibrio)" }
        return null
    }
    fun leccionLinea(): String = if (leccionSusp) "Lección inmediata: SUSPENDIDA (${leccionG}/${leccionN})" else "Lección inmediata: ${leccionG}/${leccionN}" + (if (leccionN > 0) " (${leccionG * 100 / leccionN} %)" else "")
    fun leccionJson(): org.json.JSONObject = org.json.JSONObject().put("n", leccionN).put("g", leccionG).put("s", leccionSusp).put("u", leccionUlt.joinToString("") { if (it) "1" else "0" })
    fun leccionDe(o: org.json.JSONObject?) { if (o == null) return; leccionN = o.optInt("n"); leccionG = o.optInt("g"); leccionSusp = o.optBoolean("s"); if (leccionSusp) leccionActiva = false
        leccionUlt.clear(); o.optString("u").forEach { leccionUlt.addLast(it == '1') } }
    fun leccionReiniciar() { leccionN = 0; leccionG = 0; leccionSusp = false; leccionUlt.clear() }

    class Resultado(val dir: Int, val propId: String, val practica: Boolean, val texto: String, val motivos: List<String>, val veto: String?)
    /** V8.8 · MESA (idea del video de la mesa de trading): Scout = escáner, Charts = cerebro, Escéptico = valor esperado,
     *  Seguridad = auditor + compuerta, Jefe = gestor de sesión. Cada propuesta deja su acta en una línea. */
    @Volatile var ultMesa = ""; private set
    val rechazos = java.util.concurrent.ConcurrentHashMap<String, Int>()
    fun anotarRechazo(m: String) = contar(m)
    private fun contar(m: String) { val k = m.substringBefore(":").substringAfter("auditor").trim().ifEmpty { "auditor" }.take(24); rechazos[k] = (rechazos[k] ?: 0) + 1 }

    fun decidir(
        t: Long, sen: Escaner.Senal?, payout: Double, vencS: Int, activo: String, vencClave: Int,
        practicaPermitida: Boolean, cerebroOn: Boolean, bloqueoRiesgo: String?, piso: Double, vidaOn: Boolean = true
    ): Resultado? {
        if (sen == null || sen.dir == 0 || sen.t != t) return null
        val be = 1.0 / (1.0 + payout)
        val conVentaja = sen.hayVentaja && sen.confVenc >= piso && sen.confVenc > be
        // V8.9.2: la práctica solo con lo que ha demostrado ganar: la lectura debe medir por encima del punto de equilibrio con
        // el pago real (85 % → 54 %; 95 % → 51,3 %) y el plazo debe ser ≥ 45 s (a 20–30 s las operaciones reales acertaron 45–48 %)
        val practica = !conVentaja && practicaPermitida && vencS >= 45 && sen.confVenc + escaner.descuento() >= maxOf(0.50, be) && sen.nVenc >= 30
        if (!conVentaja && !practica) return null
        val votos = try { escaner.leer().mapValues { it.value.first } } catch (e: Exception) { emptyMap<String, Int>() }
        val cer = if (cerebroOn) try { cerebro.leer(t, activo, vencClave, votos) } catch (e: Exception) { null } else null
        val usaCerebro = cer != null && cer.maduro && cer.x != null
        val dir0 = if (usaCerebro) cer!!.dir else sen.dir
        // V8.9.1: inversión aprendida — si las señales en esta relación con la pendiente vienen perdiendo de forma clara, al revés
        val inv = try { niveles?.invertir(t, dir0, vencS, payout) } catch (e: Exception) { null }
        val invAct = inv != null && niveles?.inversionGanada == true
        val dir1 = if (invAct) -dir0 else dir0
        // V8.9.2 · LECCIÓN INMEDIATA: si hace menos de 5 min perdió una operación en esta misma dirección, opera AL REVÉS.
        // Historial 30-nov → 6-dic: señales en la dirección de la pérdida ganaron 43–45 % (441); al revés ≈ 55–57 %.
        val lec = leccionActiva && ultPerdDir != 0 && t - ultPerdT in 0..LECCION_MS && dir1 == ultPerdDir
        val dir = if (lec) -dir1 else dir1
        val dirTxt = (if (usaCerebro) "🧠 cerebro ${Math.round(cer!!.p * 100)} % " + (if (dir0 > 0) "SUBE" else "BAJA") else "") + (if (invAct) " $inv → " + (if (dir1 > 0) "SUBE" else "BAJA") else "") +
            (if (lec) " ↺ lección: hace ${(t - ultPerdT) / 1000} s perdió una ${if (ultPerdDir > 0) "SUBE" else "BAJA"} → ${if (dir > 0) "SUBE" else "BAJA"}" else "")
        val propId = "e$t"
        ciclo.proponer(propId, t, if (practica) "practica" else "escaner", dir, vencS)
        if (lec) synchronized(leccionIds) { leccionIds.add(propId) }
        val atr = cerebro.ultAtr.takeIf { it.isFinite() } ?: 0.0
        val scout = "Scout ${if (sen.dir > 0) "▲" else "▼"} ${sen.nombre} ${Math.round((sen.confVenc + escaner.descuento()) * 100)}%"
        // V8.9: motor de soportes y resistencias — congela el nivel, da su probabilidad medida y solo frena con evidencia
        val niv = try { niveles?.evaluar(propId, t, niveles.precioEn(t), dir, vencS, payout, dir0, inv != null && !invAct) } catch (e: Exception) { null }
        val nivTxt = when { niv == null -> ""; niv.foto == null -> "Niveles —"; niv.n < Niveles.N_MIN -> "Niveles ${niv.foto.estado.lowercase()} (aprendiendo)"
            else -> "Niveles ${niv.foto.estado.lowercase()} ${Math.round(niv.pDir * 100)}% ${niv.tipo}" }
        val charts = (if (nivTxt.isNotEmpty()) "$nivTxt · " else "") + if (cer?.x != null) "Cerebro ${if (cer.dir > 0) "▲" else "▼"} ${Math.round(cer.p * 100)}%" + (if (usaCerebro) "" else " (aprendiendo)") else "Cerebro —"
        fun rechazar(m: String): Resultado { ciclo.rechazar(propId, t, m); auditor.propuesta(t, dir, false, atr); contar(m)
            ultMesa = "$scout · $charts · ⛔ ${m.take(40)}"; return Resultado(0, propId, practica, "", emptyList(), m) }
        // auditor
        if (!usaCerebro) { val (ac, n) = escaner.estimar(sen.clave, vencS); auditor.disparador(sen.clave, ac, n)?.let { return rechazar(it) } }
        auditor.permite(t, dir)?.let { return rechazar(it) }
        niv?.veto?.let { return rechazar(it) }
        // compuerta de seguridad
        val ver = if (!vidaOn) null else try {
            compuerta.evaluar(t, propId, "escaner", dir, vencS, payout, bloqueoRiesgo, null,
                if (usaCerebro) cer!!.p else sen.confVenc + (if (practica) escaner.descuento() else 0.0), if (usaCerebro) Cerebro.MADURO else sen.nVenc, practica || usaCerebro,
                exentoTechoPiso = sen.clave == "estiron" && dir == sen.dir)
        } catch (e: Exception) { Compuerta.Veredicto(false, listOf("compuerta: error interno (no opero ante la duda)"), null) }
        if (ver != null && !ver.ok) return rechazar(ver.vetos.joinToString(" | "))
        if (ver?.permiso?.tipo == "EXPLORACION" && !practica && !usaCerebro) vida.consumirExploracion(t)
        // ESCÉPTICO: con la mejor probabilidad medida (cerebro calibrado o acierto de la lectura), ¿la operación vale la pena?
        val pEst = if (usaCerebro) cer!!.p else (sen.confVenc + escaner.descuento())
        val ev = pEst * payout - (1 - pEst)
        val esc = String.format(java.util.Locale.US, "Escéptico %s EV %+.2f", if (ev >= 0) "✓" else if (practica) "⚠ práctica" else "PASA", ev)
        if (ev < 0 && !practica) return rechazar(String.format(java.util.Locale.US, "escéptico: valor esperado negativo (acierto %.0f %%, pago %.0f %%: %+.2f por unidad)", pEst * 100, payout * 100, ev))
        auditor.propuesta(t, dir, true, atr)
        ultMesa = "$scout · $charts · $esc"
        val etiqueta = if (practica) " · 🎓 práctica demo" else if (ver?.permiso?.tipo == "EXPLORACION") " · 🧪 exploración demo" else if (ver != null) " · ✅ validada" else ""
        val texto = "📡 Escáner: ${sen.nombre} · " + (if (dirTxt.isNotEmpty()) "$dirTxt · " else "") + (sen.razones.firstOrNull() ?: "") + etiqueta
        return Resultado(dir, propId, practica, texto, listOf(dirTxt, esc) + (niv?.foto?.let { listOf("📏 " + it.texto() + " · " + niv.tipo) } ?: emptyList()) + sen.razones, null)
    }
}

/**
 * V8.7.1 · ENTRADA CON RETROCESO (idea de Santiago: «si dice BAJA, espero el rebote hacia arriba y ahí vendo»).
 * La señal no se ejecuta de inmediato: se espera hasta [ESPERA_MS] a que el precio retroceda [K_ATR] ATR EN CONTRA
 * de la señal y entonces se entra a favor de ella. Si no retrocede, no se opera.
 * Medido en 2.963 señales (29-nov → 2-dic): entrada inmediata 50,8 %; con retroceso de 0,8 ATR en ≤ 60 s 52,3 %
 * (52,3 % y 52,2 % por mitades), se da en el 53 % de las señales.
 */
class EsperaRetroceso {
    class Pendiente(val t: Long, val dir: Int, val xRef: Double, val atr: Double, val propId: String, val texto: String,
                    val motivos: List<String>, val clave: String, val conf: Double)
    var pendiente: Pendiente? = null; private set
    var kAtr = K_ATR; var esperaMs = ESPERA_MS
    var armadas = 0; private set
    var disparadas = 0; private set
    var vencidas = 0; private set

    fun ocupado() = pendiente != null
    fun armar(p: Pendiente) { pendiente = p; armadas++ }

    /** Devuelve la pendiente si el precio ya retrocedió (hay que entrar ahora); "" en [cancelada] si venció. */
    fun revisar(t: Long, x: Double, cancelada: (Pendiente) -> Unit): Pendiente? {
        val p = pendiente ?: return null
        if (p.atr > 0 && (x - p.xRef) * p.dir <= -kAtr * p.atr) { pendiente = null; disparadas++; return p }
        if (t - p.t > esperaMs) { pendiente = null; vencidas++; cancelada(p) }
        return null
    }

    fun linea(t: Long): String? = pendiente?.let { String.format(java.util.Locale.US, "⏳ %s: espero retroceso de %.1f ATR (%d s)",
        if (it.dir > 0) "SUBE" else "BAJA", kAtr, ((esperaMs - (t - it.t)) / 1000).coerceAtLeast(0)) }

    companion object { const val K_ATR = 0.8; const val ESPERA_MS = 60_000L }
}

