package co.santiago.senales60s

import java.util.Locale

/**
 * V8.5 · COMPUERTA CENTRAL. Todas las rutas de entrada (también el Escáner) pasan por aquí.
 *
 * Cada control anota APRUEBA / VETA en controles.csv. Los vetos duros:
 *   1. ciclo        — nada se abre mientras haya una operación con toque sin confirmar, abierta o incierta.
 *   2. pausas       — las pausas del motor de riesgo (tras racha, cambio de mercado, límites, separación…).
 *   3. techo/piso   — NO comprar con el precio pegado al techo de su rango de 3,5 min (más de 1 ATR sobre su promedio)
 *                     ni vender pegado al piso: validado fuera de muestra en 22 días (compras en techo: 47–48 %,
 *                     equilibrio 54 %). El piso-BAJA es provisional (51 % en entrenamiento, 47 % en prueba).
 *   4. vida         — debe existir un agente aprobado (o exploración demo con cupo) y presupuesto de vida.
 * Control en laboratorio (solo sombra, no veta hasta ganarse su ascenso con datos):
 *   5. acuerdo      — al menos 2 lecturas del escáner de acuerdo y «Rebote» sin contradecir.
 *
 * Cada veto abre además una apuesta contrafactual en sombra: así se mide si el control realmente ahorra dinero
 * (si lo vetado acertara más que el equilibrio, el control sobra). Lógica pura (sin Android).
 */
class Compuerta(private val vida: Vida, private val ciclo: Ciclo) {

    class Veredicto(val ok: Boolean, val vetos: List<String>, val permiso: Vida.Permiso?)

    companion object {
        const val EXT_SIGUE = 0.5; const val EXT_CANSADO = 2.5
        const val REGLA_P = 0.546; const val REGLA_N = 778
        fun direccion(dirLectura: Int, ext: Double?): Direccion {
            if (ext == null || ext.isNaN()) return Direccion(dirLectura, "sin contexto: decide la lectura", false)
            val a = kotlin.math.abs(ext); val s = if (ext > 0) 1 else -1
            val txt = String.format(java.util.Locale.US, "%.1f", ext)
            return when {
                a > EXT_CANSADO -> Direccion(0, "precio cansado: $txt ATR de su promedio, no persigo (el giro se mide en sombra)", false)
                a > EXT_SIGUE -> if (s == dirLectura) Direccion(s, "a favor del movimiento ($txt ATR)", false)
                                 else Direccion(s, "corregida: el precio va ${if (s > 0) "arriba" else "abajo"} ($txt ATR) y la lectura decía lo contrario", true)
                else -> Direccion(dirLectura, "sin tendencia ($txt ATR): decide la lectura", false)
            }
        }
        const val CAB = "epoch_ms,id,ruta,control,resultado,detalle"
        const val TECHO_POS = 90.0
        const val PISO_POS = 10.0
        const val EXT_MIN = 1.0
        // V8.8.4 · TECHO FLEXIBLE: compras con el precio MUY estirado (> 3 ATR sobre su promedio) se dejan pasar.
        // Datos 30-nov → 4-dic: compras frenadas en el techo con ext > 3 ATR habrían ganado 68 % (93 casos, 42 minutos
        // distintos: 57,5 %); entre 1 y 3 ATR solo 47–52 % → ahí el freno se queda.
        const val EXT_FLEX = 3.0
        const val FLEX_MIN_N = 12   // si tras 12 excepciones aciertan < 50 %, se suspende sola
        // ascenso del control de acuerdo: lo vetado debe acertar < equilibrio con límite superior de confianza
        const val ASCENSO_MIN_N = 120.0
    }

    var techoActivo = true
    var techoFlexible = true
    private val flexIds = HashSet<String>()
    var flexN = 0; var flexG = 0; var flexSuspendido = false
    @Synchronized fun flexResultado(id: String, gano: Boolean): String? {
        if (!flexIds.remove(id)) return null
        flexN++; if (gano) flexG++
        if (!flexSuspendido && flexN >= FLEX_MIN_N && flexG * 2 < flexN) { flexSuspendido = true
            return "techo flexible suspendido: las compras en techo muy estirado acertaron $flexG de $flexN (< 50 %); el freno vuelve a ser completo" }
        return null
    }
    fun flexLinea(): String = if (!techoFlexible) "Techo flexible: apagado" else
        "Techo flexible (compras > ${EXT_FLEX.toInt()} ATR): $flexG/$flexN" + (if (flexN > 0) " (${flexG * 100 / flexN} %)" else "") + (if (flexSuspendido) " · SUSPENDIDO por bajo acierto" else " · activo")
    fun flexToJson(): org.json.JSONObject = org.json.JSONObject().put("n", flexN).put("g", flexG).put("s", flexSuspendido)
    fun flexFromJson(o: org.json.JSONObject?) { if (o == null) return; flexN = o.optInt("n"); flexG = o.optInt("g"); flexSuspendido = o.optBoolean("s") }
    @Synchronized fun flexReiniciar() { flexN = 0; flexG = 0; flexSuspendido = false }
    var acuerdoActivo = false
    val logs = java.util.concurrent.ConcurrentLinkedQueue<String>()
    val vetosPorControl = HashMap<String, Int>()
    var evaluadas = 0; private set
    var aprobadas = 0; private set

    private fun anotar(t: Long, id: String, ruta: String, control: String, res: String, det: String) {
        logs.add("$t,$id,$ruta,$control,$res,${det.replace(',', ';')}")
    }

    /**
     * @param bloqueoRiesgo texto de RiesgoV7.bloqueo(...) (null = sin pausa)
     * @param acuerdo true/false si el escáner pudo calcularlo; null = no aplica
     */
    fun evaluar(t: Long, id: String, ruta: String, dir: Int, vencS: Int, payout: Double, bloqueoRiesgo: String?, acuerdo: Boolean?, senalP: Double = Double.NaN, senalN: Int = 0, practica: Boolean = false, exentoTechoPiso: Boolean = false): Veredicto {
        evaluadas++
        val vetos = ArrayList<String>()
        val ctx = vida.ctxActual
        fun veto(ctl: String, det: String, duro: Boolean = true) { if (duro) { vetos.add("$ctl: $det"); vetosPorControl[ctl] = (vetosPorControl[ctl] ?: 0) + 1 }
            anotar(t, id, ruta, ctl, if (duro) "VETA" else "SOMBRA", det) }
        fun ok(ctl: String, det: String = "") = anotar(t, id, ruta, ctl, "APRUEBA", det)

        // 1 · ciclo
        val c = ciclo.puedeAbrir(t); if (c != null) veto("ciclo", c) else ok("ciclo")
        // 2 · pausas del motor de riesgo
        if (bloqueoRiesgo != null) veto("pausas", bloqueoRiesgo) else ok("pausas")
        // 3 · techo / piso
        if (techoActivo && exentoTechoPiso && ctx != null) ok("techo_piso", "estirón: la lectura apuesta justamente al regreso desde el extremo")
        else if (techoActivo) {
            if (ctx == null) veto("rango", "sin contexto del rango: no hay datos fiables")
            else if (dir > 0 && ctx.pos > TECHO_POS && ctx.ext > EXT_FLEX && techoFlexible && !flexSuspendido) {
                synchronized(this) { flexIds.add(id) }
                ok("techo_flex", String.format(Locale.US, "compra con impulso fuerte (%.0f %%, %.1f ATR sobre su promedio > %.0f): techo flexible", ctx.pos, ctx.ext, EXT_FLEX)) }
            else if (dir > 0 && ctx.pos > TECHO_POS && ctx.ext > EXT_MIN) veto("techo", String.format(Locale.US, "compra pegada al techo del rango (%.0f %%, %.1f ATR sobre su promedio): histórico 47–48 %%", ctx.pos, ctx.ext))
            else if (dir < 0 && ctx.pos > TECHO_POS && ctx.ext > EXT_MIN) veto("techo", String.format(Locale.US, "venta contra una subida pegada al techo (%.0f %%, %.1f ATR): zona de giro incierto, no se adivina (1-dic: 5 de 5 perdidas)", ctx.pos, ctx.ext))
            else if (dir > 0 && ctx.pos < PISO_POS && ctx.ext < -EXT_MIN) veto("piso", String.format(Locale.US, "compra contra una caída pegada al piso (%.0f %%, %.1f ATR): zona de giro incierto, no se adivina", ctx.pos, ctx.ext))
            else if (dir < 0 && ctx.pos < PISO_POS && ctx.ext < -EXT_MIN) veto("piso", String.format(Locale.US, "venta pegada al piso del rango (%.0f %%, %.1f ATR bajo su promedio) · provisional", ctx.pos, ctx.ext))
            else ok("techo_piso", if (ctx != null) String.format(Locale.US, "pos %.0f %% ext %.1f", ctx.pos, ctx.ext) else "")
        }
        // 4 · vida (agentes aprobados + presupuesto)
        val permiso = vida.permiso(t, dir, vencS, payout, senalP, senalN, practica)
        if (!permiso.ok) veto("vida", permiso.motivo) else ok("vida", "${permiso.tipo}: ${permiso.motivo}")
        // 5 · acuerdo (laboratorio)
        if (acuerdo != null) {
            if (!acuerdo) { if (acuerdoActivo) veto("acuerdo", "menos de 2 lecturas de acuerdo o «Rebote» en contra") else { veto("acuerdo", "menos de 2 lecturas de acuerdo o «Rebote» en contra (solo laboratorio)", false)
                vida.sombra("acuerdo_falla", dir, Vida.bucket(vencS), t) } }
            else ok("acuerdo")
        }
        // contrafactual de cada veto duro: ¿qué habría pasado?
        if (vetos.isNotEmpty()) for (v in vetos) vida.sombra("veto:" + v.substringBefore(":"), dir, Vida.bucket(vencS), t)
        val oka = vetos.isEmpty()
        if (oka) aprobadas++
        return Veredicto(oka, vetos, permiso)
    }

    /**
     * Ascenso automático del control de laboratorio: pasa a vetar solo si lo que habría vetado acierta menos que el equilibrio
     * con evidencia suficiente (límite superior de Wilson por debajo del equilibrio). Se evalúa con datos propios, no por una sesión.
     */
    fun revisarAscensos(payout: Double): String? {
        val ct = vida.contador("acuerdo_falla"); val n = ct[1]; if (n < ASCENSO_MIN_N) return null
        val lo = Vida.wilsonLo(ct[0], n); val hi = 1.0 - Vida.wilsonLo(n - ct[0], n)
        if (!acuerdoActivo && hi < Vida.be(payout)) { acuerdoActivo = true
            return String.format(Locale.US, "control «acuerdo» ascendido a veto duro: lo que vetaría acierta %.1f %% (máx. creíble %.1f %% < equilibrio %.1f %%, n=%d)", ct[0] / n * 100, hi * 100, Vida.be(payout) * 100, n.toInt()) }
        if (acuerdoActivo && lo > Vida.be(payout)) { acuerdoActivo = false
            return String.format(Locale.US, "control «acuerdo» degradado a laboratorio: lo vetado acierta %.1f %% (mín. creíble %.1f %% > equilibrio)", ct[0] / n * 100, lo * 100) }
        return null
    }

    /** Valor de cada veto: acierto de lo que se habría operado. Si supera el equilibrio, el veto cuesta dinero. */
    fun valorVetos(payout: Double): List<String> {
        val out = ArrayList<String>()
        for (tag in listOf("veto:techo", "veto:piso", "veto:pausas", "veto:vida", "veto:ciclo", "veto:rango", "acuerdo_falla")) {
            val c = vida.contador(tag); if (c[1] < 1.0) continue
            out.add(String.format(Locale.US, "%s: lo vetado habría acertado %.0f %% de %d (equilibrio %.1f %%)", tag, c[0] / c[1] * 100, c[1].toInt(), Vida.be(payout) * 100))
        }
        return out
    }

    /** V8.5.6 · DIRECCIÓN POR CONTEXTO. La lectura suelta elegía mal el lado; medido en 4.496 fantasmas (29-30 nov):
     *  · precio 0,5–2,5 ATR sobre/bajo su promedio de 5 min → seguir ese lado acertó 54,6 % (778; 57 % y 52 % por mitades)
     *  · más de 2,5 ATR estirado → perseguirlo acertó 45 % (261): precio cansado, no se entra (se mide el giro en sombra)
     *  · menos de 0,5 ATR → sin tendencia: decide la lectura. */
    class Direccion(val dir: Int, val motivo: String, val corregida: Boolean)
}
