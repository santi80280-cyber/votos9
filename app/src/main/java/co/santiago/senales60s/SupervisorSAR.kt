package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.*

/**
 * V7.7 · SUPERVISOR ADAPTATIVO DE RACHAS (SAR).
 *
 * Se sitúa entre la propuesta del motor V7 y la autorización final de entrada:
 *
 *   MOTOR V7 (estrategias, memoria, bayes, logísticos) → propuesta
 *     → 1. CALIBRACIÓN (probabilidad calibrada de ÉXITO con resultados comparables, jerárquica y suavizada)
 *     → 2. DETECCIÓN DE DETERIORO (z de resultados vs lo esperado, CUSUM, concentración, régimen, volatilidad,
 *          estrategia, falsas rupturas / entradas tardías, movimientos bruscos)
 *     → 5. EPISODIOS DE MERCADO (contexto régimen · volatilidad · alineación EMA 4/8/16 favorable / desfavorable / recuperación)
 *     → 9. CONTEXTO MULTIHORIZONTE (logísticos a 30, 60 y 120 s, ponderados por su fiabilidad comprobada)
 *     → 3. PUNTUACIÓN DE RIESGO Y ESTADO (VERDE / AMARILLO / ROJO con histéresis)
 *     → AUTORIZA o BLOQUEA. Si bloquea, la oportunidad se sigue como VIRTUAL (6) y su resultado alimenta el
 *       aprendizaje y el evaluador de recuperación (7), siempre marcado como virtual.
 *
 * Magnitudes (no se mezclan):
 *  - pMotor  = probabilidad estimada de ÉXITO de la operación según el motor (Decision.p, ya en la dirección elegida).
 *  - conf    = confianza bayesiana del motor de que la jugada supera el equilibrio (Decision.conf).
 *  - pSube   = probabilidad DIRECCIONAL de que el precio suba (logísticos por horizonte).
 *  - pCal    = probabilidad CALIBRADA de éxito que estima este supervisor con resultados comparables.
 *  - evCal   = rentabilidad esperada por unidad = pCal · pago − (1 − pCal).
 *  (La "probabilidad" del historial.csv es la del sistema de votos anterior y su "p_calibrada" la del calibrador
 *   antiguo, fijo en 50 %: no describen las decisiones V7. El SAR registra las suyas en sar_decisiones.csv.)
 *
 * Nunca cambia el vencimiento, la dirección, la estrategia ni el monto; nunca crea operaciones (no puede duplicar):
 * solo puede NEGAR una entrada. Los límites independientes de RiesgoV7 se evalúan antes y tienen prioridad.
 * Todo es incremental y en memoria (O(1) por señal); el disco lo escribe otro hilo.
 */
class SupervisorSAR {

    class Cfg {
        var activo = true
        /** Pausa roja: 60 s iniciales, ampliable una vez hasta 120 s en total y nunca más (sin ciclos). */
        var pausaMinS = 60; var pausaMaxS = 120
        /** Tras salir de una pausa roja no se vuelve a rojo durante este tiempo salvo que lleguen ≥ 2 resultados reales nuevos. */
        var enfriamientoS = 60
        /** Prior jerárquico: observaciones equivalentes con que cada nivel se apoya en su nivel superior. */
        var kPrior = 20.0
        /** Peso de un resultado virtual frente a uno real en la calibración y los episodios. */
        var pesoVirtual = 0.5
        /** Ventana del detector: últimos 20 resultados reales dentro de 15 min. */
        var ventana = 20; var ventanaMs = 15 * 60_000L
        /** z unilateral: 1,0 (moderado) y 1,645 (significativo, 5 %). */
        var zModerado = -1.0; var zSignificativo = -1.645
        /** CUSUM (k = 0,10; h = 3,0): con acierto igual al esperado la falsa alarma llega en promedio cada ~150 operaciones;
         *  con 40 % de acierto se detecta en ~40 (simulación de Monte Carlo documentada en DOCUMENTACION_V7 §19). */
        var cusumK = 0.10; var cusumH = 3.0
        /** V7.8: presupuesto 50 ms (< 8 % del ciclo lectura→orden de ~650 ms; el teléfono midió P99 7,9 ms y máx 17,6 ms con 20 ms de tope).
         *  Se mide SOLO el cálculo (los textos y registros se arman después, fuera del presupuesto). Si se supera: no entra en esa vela. */
        var presupuestoNs = 50_000_000L
        /** Evidencia mínima para que la calibración sola pueda bloquear. */
        var nBloqueoCal = 30.0
        /** Episodios: evidencia mínima para clasificar un contexto. */
        var nEpisodio = 30.0
    }
    val cfg = Cfg()

    enum class Estado { VERDE, AMARILLO, ROJO }

    class Hz(val h: Int, val pSube: Double, val acierto: Double, val nEval: Double, val brier: Double)
    class Ctx(
        val t: Long, val activo: String, val estr: String, val reg: String, val vol: String, val dir: Int, val vencS: Int,
        val pMotor: Double, val conf: Double, val payout: Double, val x: Double,
        /** Evidencia de la memoria V7 (real + simulada) de esta jugada en este régimen: base de la calibración. */
        val wMem: Double = 0.0, val nMem: Double = 0.0,
        val alin: Int = 0, val regRecienCambiado: Boolean = false,
        /** V7.8: lado del RSI (+1 ≥ 50 "sobrecompra", −1 < 50 "sobreventa"): con la dirección forma el episodio zona·dirección. */
        val zona: Int = 0,
        val horizontes: List<Hz> = emptyList(), val exploracion: Boolean = false
    )
    class Veredicto(
        val id: Long, val autoriza: Boolean, val estado: Estado, val riesgo: Double, val deterioro: Double,
        val pCal: Double, val pAlta: Double, val evCal: Double, val nCal: Double, val episodio: String, val multi: Double,
        val motivo: String, val componentes: String, val ns: Long
    ) {
        fun texto(): String = String.format(Locale.US, "SAR %s · riesgo %.1f · calibrada %.1f %% (n %.0f) · esperanza %+.3f u%s",
            estado.name, riesgo, pCal * 100, nCal, evCal, if (componentes.isNotEmpty()) " · $componentes" else "")
    }

    // ===================== 1. CALIBRACIÓN =====================
    class Celda(var w: Double = 0.0, var n: Double = 0.0)
    /** Contadores con olvido suave (factor por actualización): se adaptan sin perder la historia de golpe. */
    private val cal = HashMap<String, Celda>()
    private val olvidoCal = 0.997
    private fun banda(p: Double) = when { p < 0.55 -> "<55"; p < 0.60 -> "55-60"; p < 0.65 -> "60-65"; else -> "65+" }
    private fun clavesCal(estr: String, reg: String, vol: String, pMotor: Double, h: Int): List<String> {
        val e = estr.ifEmpty { "?" }
        return listOf("*", "e|$e", "er|$e|$reg", "erv|$e|$reg|$vol|${banda(pMotor)}|$h")
    }
    /** Probabilidad calibrada (media posterior jerárquica), límite superior 95 % unilateral y evidencia propia. */
    fun calibrar(c: Ctx): Triple<Double, Double, Double> {
        val ks = clavesCal(c.estr, c.reg, c.vol, c.pMotor, c.vencS); val k = cfg.kPrior
        // Cada nivel contiene los datos de sus hijos: para no contarlos dos veces, cada nivel usa solo su RESIDUO
        // (sus datos menos los del hijo) como prior del siguiente. Prior raíz neutral 50 %.
        val cs = ks.map { cal[it] ?: Celda() }
        fun res(i: Int): Pair<Double, Double> = if (i == cs.size - 1) cs[i].w to cs[i].n
            else max(0.0, cs[i].w - cs[i + 1].w) to max(0.0, cs[i].n - cs[i + 1].n)
        var p = 0.5
        for (i in cs.indices) {
            if (i == 2) { val nm = min(60.0, c.nMem)   // la memoria V7 (real + simulada, tope 60) entra antes del nivel estrategia·régimen
                if (nm > 0) { val wm = c.wMem / c.nMem * nm; p = (wm + k * p) / (nm + k) } }
            val (w, n) = res(i); p = (min(w, n) + k * p) / (n + k)
        }
        val nm = min(60.0, c.nMem)
        val nEv = cs[3].n + 0.5 * max(0.0, cs[2].n - cs[3].n) + 0.25 * nm
        val p2 = p.coerceIn(0.05, 0.95)
        val se = sqrt(p2 * (1 - p2) / (nEv + k))
        return Triple(p2, (p2 + 1.645 * se).coerceAtMost(0.99), nEv)
    }
    private fun aprenderCal(keys: List<String>, gano: Boolean, peso: Double) {
        for (kk in keys) { val c = cal.getOrPut(kk) { Celda() }; c.w *= olvidoCal; c.n *= olvidoCal; c.n += peso; if (gano) c.w += peso }
        if (cal.size > 2000) recortar(cal, 1500)
    }
    /** Calidad prequencial (cada predicción se evalúa con un resultado que NO se usó para producirla). */
    var brierSar = 0.0; var brierMotor = 0.0; var nBrier = 0.0; private set

    // ===================== 5. EPISODIOS =====================
    private val epi = HashMap<String, Celda>()
    private val olvidoEpi = 0.99
    fun claveEpisodio(reg: String, vol: String, alin: Int) = "$reg|$vol|$alin"
    /** V7.8: episodio zona·dirección (p. ej. vender con el RSI abajo = "z-1|d-1"). Lo aprende solo; no es un filtro fijo. */
    fun claveZona(zona: Int, dir: Int) = "z$zona|d$dir"
    /** "favorable" / "desfavorable" / "neutro" con su evidencia; "recuperacion" si se salió hace poco de uno desfavorable. */
    fun clasificarEpisodio(k: String, be: Double, t: Long): Pair<String, Double> {
        val c = epi[k] ?: return "sin_datos" to 0.0
        if (c.n < cfg.nEpisodio) return "sin_datos" to c.n
        val p = (c.w + 1) / (c.n + 2); val se = sqrt(p * (1 - p) / (c.n + 2))
        val cls = when { p + 1.645 * se < be -> "desfavorable"; p - 1.645 * se > be -> "favorable"; else -> "neutro" }
        if (cls != "desfavorable" && ultDesfavorable > 0 && t - ultDesfavorable < 5 * 60_000L && k != ultEpiDesf) return "recuperacion" to c.n
        return cls to c.n
    }
    private var ultDesfavorable = 0L; private var ultEpiDesf = ""
    private fun aprenderEpi(k: String, gano: Boolean, peso: Double) {
        val c = epi.getOrPut(k) { Celda() }; c.w *= olvidoEpi; c.n *= olvidoEpi; c.n += peso; if (gano) c.w += peso
        if (epi.size > 400) recortar(epi, 300)
    }
    private fun recortar(m: HashMap<String, Celda>, a: Int) { val quitar = m.entries.sortedBy { it.value.n }.take(m.size - a).map { it.key }; for (k in quitar) m.remove(k) }

    // ===================== 9. MULTIHORIZONTE =====================
    /** Acuerdo ponderado con la dirección (−0,5…+0,5) y el peso total. Peso = fiabilidad comprobada × evidencia; un modelo
     *  peor que el azar (acierto ≤ 50 % o Brier ≥ 0,25) pesa cero. */
    fun multihorizonte(dir: Int, hs: List<Hz>): Pair<Double, Double> {
        var s = 0.0; var wt = 0.0
        for (z in hs) {
            if (z.h !in intArrayOf(30, 60, 120) || z.pSube.isNaN() || z.acierto.isNaN()) continue
            val fiab = ((z.acierto - 0.5) / 0.06).coerceIn(0.0, 1.0) * min(1.0, z.nEval / 1000.0) * (if (z.brier.isNaN() || z.brier >= 0.25) 0.0 else 1.0)
            if (fiab <= 0) continue
            s += fiab * (z.pSube - 0.5) * dir; wt += fiab
        }
        return if (wt < 0.3) 0.0 to wt else s / wt to wt
    }

    // ===================== 2. DETECTOR DE DETERIORO =====================
    private class Res(val t: Long, val gano: Boolean, val p: Double, val estr: String, val virtual: Boolean)
    private val reales = ArrayDeque<Res>()
    private val virtuales = ArrayDeque<Res>()
    private var cusum = 0.0
    private val causas = ArrayDeque<Pair<Long, List<String>>>()
    private val regs = ArrayDeque<Pair<Long, String>>()
    private var atrLargo = Double.NaN; private var atrRel = 1.0
    private var ultCaos = 0L
    var detalleDeterioro = ""; private set

    private fun fam(r: String) = when (r) { "tend_alcista" -> "up"; "tend_bajista" -> "down"; "caos" -> "caos"; "calentando" -> ""; else -> "lat" }

    /** Puntuación de deterioro D y su detalle (componentes interpretables). */
    /** Familias de evidencia del último cálculo: resultados · mercado · estrategia. */
    var familias: Set<String> = emptySet(); private set
    fun deterioro(t: Long, estrActual: String = ""): Pair<Double, String> {
        val fams = HashSet<String>()
        while (reales.isNotEmpty() && (t - reales.first().t > cfg.ventanaMs || reales.size > cfg.ventana)) reales.removeFirst()
        val comp = ArrayList<String>(); var d = 0.0
        val n = reales.size
        if (n >= 6) {
            val w = reales.count { it.gano }.toDouble(); val ep = reales.sumOf { it.p }; val v = reales.sumOf { it.p * (1 - it.p) }
            val z = (w - ep) / sqrt(max(v, 1e-9))
            if (z <= cfg.zSignificativo && n >= 10) { d += 2.0; fams.add("resultados"); comp.add(fm("acierto %d/%d muy bajo lo esperado (z %.1f)", w.toInt(), n, z)) }
            else if (z <= cfg.zModerado) { d += 1.0; fams.add("resultados"); comp.add(fm("acierto %d/%d bajo lo esperado (z %.1f)", w.toInt(), n, z)) }
        }
        if (cusum > cfg.cusumH) { d += 1.0; fams.add("resultados"); comp.add(fm("CUSUM %.1f > %.1f", cusum, cfg.cusumH)) }
        val ult = reales.toList().takeLast(6); if (ult.size >= 6 && ult.count { !it.gano } >= 5) { d += 0.5; fams.add("resultados"); comp.add("${ult.count { !it.gano }} de las últimas 6 perdidas") }
        while (regs.isNotEmpty() && t - regs.first().first > 5 * 60_000L) regs.removeFirst()
        var cambios = 0; var prev = ""; for ((_, r) in regs) { val f = fam(r); if (f.isEmpty()) continue; if (prev.isNotEmpty() && f != prev) cambios++; prev = f }
        if (cambios >= 2) { d += 0.5; fams.add("mercado"); comp.add("$cambios cambios de régimen en 5 min") }
        if (atrRel > 1.6) { d += 0.5; fams.add("mercado"); comp.add(fm("volatilidad ×%.1f", atrRel)) }
        if (estrActual.isNotEmpty()) {
            val re = (reales + virtuales).filter { it.estr == estrActual && t - it.t < cfg.ventanaMs }.takeLast(10)
            if (re.size >= 6) { val w = re.count { it.gano }.toDouble(); val ep = re.sumOf { it.p }; val z = (w - ep) / sqrt(max(re.sumOf { it.p * (1 - it.p) }, 1e-9))
                if (z <= -1.28) { d += 0.5; fams.add("estrategia"); comp.add(fm("%s %d/%d reciente", MotorV7.nombre(estrActual), w.toInt(), re.size)) } }
        }
        while (causas.isNotEmpty() && t - causas.first().first > 10 * 60_000L) causas.removeFirst()
        if (causas.size >= 4) { val k = causas.count { it.second.contains("falsa") || it.second.contains("tarde") }
            if (k * 10 >= causas.size * 6) { d += 0.5; fams.add("estrategia"); comp.add("$k de ${causas.size} pérdidas por falsa ruptura o entrada tardía") } }
        if (ultCaos > 0 && t - ultCaos < 120_000L) { d += 0.5; fams.add("mercado"); comp.add("movimiento brusco reciente") }
        detalleDeterioro = comp.joinToString(" · "); familias = fams
        return d to detalleDeterioro
    }
    fun nivelDeterioro(d: Double) = when { d >= 2.5 -> 2; d >= 1.25 -> 1; else -> 0 }

    // ===================== 3. ESTADO (máquina con histéresis) =====================
    @Volatile var estado = Estado.VERDE; private set
    var pausaInicio = 0L; private set
    var pausaHasta = 0L; private set
    private var extendida = false
    private var enfriamientoHasta = 0L
    private var realesTrasPausa = 0
    private var amarilloDesde = 0L
    private var resultadosEnAmarillo = ArrayList<Boolean>()
    private var famPausa = ""
    private var dPausa = 0.0
    var ultimoMotivo = ""; private set

    /** Cada vela cerrada (con o sin señal): régimen, volatilidad y reloj de la pausa. El análisis nunca se detiene. */
    fun observar(t: Long, reg: String, atr: Double, be: Double = 0.52) {
        if (regs.isEmpty() || regs.last().second != reg) regs.addLast(t to reg)
        if (reg == "caos") ultCaos = t
        if (atr > 0 && atr.isFinite()) { atrLargo = if (atrLargo.isNaN()) atr else atrLargo + 0.02 * (atr - atrLargo); atrRel = atr / max(1e-12, atrLargo) }
        avanzar(t, reg, be)
    }

    private fun avanzar(t: Long, reg: String, be: Double) {
        val (d, _) = deterioro(t)
        when (estado) {
            Estado.ROJO -> if (t >= pausaHasta) {
                val rec = recuperacion(t, reg, be, d)
                when {
                    rec.first -> aAmarillo(t, "recuperación: ${rec.second}")
                    !extendida && nivelDeterioro(d) >= 1 && t - pausaInicio < cfg.pausaMaxS * 1000L -> {
                        extendida = true; pausaHasta = pausaInicio + cfg.pausaMaxS * 1000L
                        ultimoMotivo = "pausa ampliada a ${cfg.pausaMaxS} s: el deterioro sigue (${detalleDeterioro})"; log("ampliacion", t, ultimoMotivo)
                    }
                    else -> aAmarillo(t, "fin de la pausa máxima (${(t - pausaInicio) / 1000} s): vuelvo con vigilancia (${rec.second})")
                }
            }
            Estado.AMARILLO -> {
                val ultimos = resultadosEnAmarillo.takeLast(3)
                val listo = nivelDeterioro(d) == 0 && ((resultadosEnAmarillo.size >= 3 && ultimos.count { it } >= 2) || t - amarilloDesde >= 180_000L)
                if (listo) { estado = Estado.VERDE; ultimoMotivo = "condiciones normales otra vez"; log("verde", t, ultimoMotivo) }
            }
            Estado.VERDE -> if (nivelDeterioro(d) >= 1) aAmarilloDesdeVerde(t, "deterioro: $detalleDeterioro")
        }
    }
    private fun aAmarillo(t: Long, m: String) { estado = Estado.AMARILLO; amarilloDesde = t; resultadosEnAmarillo.clear(); enfriamientoHasta = t + cfg.enfriamientoS * 1000L; realesTrasPausa = 0
        tiempoPausaMs += t - pausaInicio; ultimoMotivo = m; log("amarillo", t, m) }
    private fun aAmarilloDesdeVerde(t: Long, m: String) { estado = Estado.AMARILLO; amarilloDesde = t; resultadosEnAmarillo.clear(); ultimoMotivo = m; log("amarillo", t, m) }
    private fun aRojo(t: Long, reg: String, d: Double, m: String) {
        estado = Estado.ROJO; pausaInicio = t; pausaHasta = t + cfg.pausaMinS * 1000L; extendida = false; famPausa = fam(reg); dPausa = d
        virtualesPausa = 0; virtualesPausaG = 0.0; pausas++; ultimoMotivo = m; log("rojo", t, m)
    }

    /** Solo para pruebas: abre una pausa roja como si el riesgo lo hubiera pedido. */
    fun forzarPausa(t: Long, reg: String, motivo: String) = aRojo(t, reg, deterioro(t).first, motivo)
    fun cusumActual() = cusum
    fun realesEnVentana() = reales.size

    // ===================== 7. RECUPERACIÓN =====================
    private var virtualesPausa = 0; private var virtualesPausaG = 0.0
    /** ¿Desaparecieron las condiciones de la pausa? Necesita 2 puntos (nunca basta una sola ganancia virtual). */
    fun recuperacion(t: Long, reg: String, be: Double, d: Double): Pair<Boolean, String> {
        var pts = 0.0; val r = ArrayList<String>()
        if (virtualesPausa >= 3) { val pm = (virtualesPausaG + 1) / (virtualesPausa + 2)
            if (pm >= be) { pts += 1.0; r.add(fm("virtuales %.0f/%d", virtualesPausaG, virtualesPausa)) } }
        if (nivelDeterioro(d) == 0) { pts += 1.0; r.add("deterioro disipado") } else if (d < dPausa) { pts += 0.5; r.add("deterioro bajando") }
        if (fam(reg).isNotEmpty() && fam(reg) != famPausa && fam(reg) != "caos") { pts += 0.5; r.add("el régimen cambió") }
        if (atrRel in 0.6..1.4) { pts += 0.5; r.add("volatilidad normal") }
        return (pts >= 2.0) to (if (r.isEmpty()) "sin señales de recuperación" else r.joinToString(" · "))
    }

    // ===================== AUTORIZACIÓN =====================
    private var sigId = 1L
    private class Pend(val id: Long, val c: Ctx, val v: Veredicto, val keysCal: List<String>, val epi: List<String>, var ejecutada: Boolean = false)
    private val pendientes = HashMap<Long, Pend>()
    private var ultKey = ""; private var ultVer: Veredicto? = null
    var ultimoNs = 0L; private set
    @Volatile var nuevaMedida = false
    var autorizadas = 0; var bloqueadas = 0; var bloqueadasRojo = 0; var pausas = 0; var tiempoPausaMs = 0L; private set
    var ultimoVeredicto: Veredicto? = null; private set

    fun autorizar(c: Ctx): Veredicto {
        val t0 = System.nanoTime()
        // idempotente: la misma decisión evaluada dos veces no crea dos registros (no hay órdenes duplicadas)
        val key = "${c.t}|${c.estr}|${c.dir}"
        if (key == ultKey) ultVer?.let { return it }
        val be = 1 / (1 + c.payout)
        avanzar(c.t, c.reg, be)
        val (pCal, pAlta, nCal) = calibrar(c)
        val ev = pCal * c.payout - (1 - pCal)
        val (d, detD) = deterioro(c.t, c.estr)
        val ek = claveEpisodio(c.reg, c.vol, c.alin); val (cls1, _) = clasificarEpisodio(ek, be, c.t)
        val zk = claveZona(c.zona, c.dir); val (cls2, _) = clasificarEpisodio(zk, be, c.t)
        // combinado: desfavorable si cualquiera lo es; favorable solo si alguno lo es y ninguno es desfavorable
        val epiCls = when { cls1 == "desfavorable" || cls2 == "desfavorable" -> "desfavorable"
            cls1 == "favorable" || cls2 == "favorable" -> "favorable"; cls1 == "recuperacion" || cls2 == "recuperacion" -> "recuperacion"; else -> cls1 }
        val epiMalo = if (cls2 == "desfavorable") zk else ek
        if (epiCls == "desfavorable") { ultDesfavorable = c.t; ultEpiDesf = epiMalo }
        val (acuerdo, wMulti) = multihorizonte(c.dir, c.horizontes)

        // ---- puntuación de riesgo interpretable ----
        var r = min(d, 4.0); val comp = ArrayList<String>(); var fuentes = 0
        if (d >= 1.25) { comp.add("deterioro ${fm("%.1f", d)} ($detD)"); fuentes += familias.size }
        val calMala = nCal >= cfg.nBloqueoCal && pAlta < be
        if (calMala) { r += 1.5; comp.add(fm("calibrada %.1f %% ≤ %.1f %% con n %.0f", pCal * 100, pAlta * 100, nCal)); fuentes++ }
        else if (nCal >= 15 && pCal < be - 0.01) { r += 0.5; comp.add(fm("calibrada %.1f %% bajo el equilibrio", pCal * 100)) }
        if (ev < 0) r += 0.5
        when (epiCls) {
            "desfavorable" -> { r += 1.5; comp.add("episodio desfavorable ($epiMalo)"); fuentes++ }
            "favorable" -> r -= 0.5
            "recuperacion" -> r -= 0.25
        }
        if (acuerdo <= -0.06) { r += 0.75; comp.add(fm("30/60/120 s en contra (%.0f %%)", (0.5 - acuerdo) * 100)); fuentes++ }
        else if (acuerdo <= -0.03) r += 0.25
        if (c.regRecienCambiado) r += 0.5
        r = max(0.0, r)

        // ---- decisión ----
        var autoriza: Boolean; var motivo: String
        val puedeRojo = c.t >= enfriamientoHasta || realesTrasPausa >= 2
        if (estado != Estado.ROJO && r >= 4.0 && d >= 1.25 && fuentes >= 2 && puedeRojo) aRojo(c.t, c.reg, d, "riesgo ${fm("%.1f", r)}: " + comp.joinToString(" · "))
        when (estado) {
            Estado.ROJO -> { autoriza = false; motivo = fm("🔴 pausa de entradas reales %d s (%s)", max(0L, (pausaHasta - c.t + 999) / 1000), ultimoMotivo) }
            Estado.AMARILLO -> {
                val bloq = when {
                    calMala -> "calibrada ${pct(pCal)} sin ventaja comprobada"
                    pCal < be - 0.02 -> "calibrada ${pct(pCal)} bajo el equilibrio ${pct(be)}"
                    epiCls == "desfavorable" -> "contexto históricamente desfavorable"
                    acuerdo <= -0.06 && pCal < be -> "los horizontes 30/60/120 s contradicen y la calibrada no compensa"
                    else -> null }
                autoriza = bloq == null; motivo = if (bloq == null) "🟡 vigilancia: autorizada" else "🟡 vigilancia: $bloq"
            }
            Estado.VERDE -> {
                autoriza = !calMala
                motivo = if (autoriza) "🟢 autorizada" else "🟢 bloqueo puntual: calibrada ${pct(pCal)} sin ventaja comprobada (n ${nCal.roundToInt()})"
            }
        }
        var ns = System.nanoTime() - t0
        if (ns > cfg.presupuestoNs) { autoriza = false; motivo = "evaluación fuera de presupuesto (${ns / 1000} µs): política segura, no entro en esta vela" }
        val v = Veredicto(sigId++, autoriza, estado, r, d, pCal, pAlta, ev, nCal, "$ek·$zk:$epiCls", acuerdo, motivo, comp.joinToString(" · "), ns)
        if (autoriza) autorizadas++ else { bloqueadas++; if (estado == Estado.ROJO) bloqueadasRojo++ }
        val p = Pend(v.id, c, v, clavesCal(c.estr, c.reg, c.vol, c.pMotor, c.vencS), listOf(ek, zk))
        pendientes[v.id] = p
        if (!autoriza) virtualizar(p)
        if (pendientes.size > 300) { val viejos = pendientes.values.filter { c.t - it.c.t > 15 * 60_000L }.map { it.id }; for (i in viejos) pendientes.remove(i) }
        ultKey = key; ultVer = v; ultimoVeredicto = v
        ns = System.nanoTime() - t0; ultimoNs = ns; nuevaMedida = true; nsTot += ns; nsN++; nsMax = max(nsMax, ns)
        logL("decision", c.t) { logDecision(p) }
        return v
    }
    var nsTot = 0L; var nsN = 0L; var nsMax = 0L; private set

    // ===================== 6. OPORTUNIDADES VIRTUALES =====================
    private class Virt(val p: Pend, var ent: Double = Double.NaN, var tEnt: Long = 0L)
    private val virt = ArrayList<Virt>()
    var virtG = 0; var virtP = 0; private set
    private fun virtualizar(p: Pend) { if (virt.size < 60) virt.add(Virt(p)) }
    /** Cada precio: resuelve las oportunidades virtuales con el precio leído (misma latencia que las simuladas). */
    fun tick(t: Long, x: Double, latMs: Long = 1_500L, payout: Double = 0.85) {
        if (virt.isEmpty() || !x.isFinite()) return
        val it = virt.iterator()
        while (it.hasNext()) { val v = it.next()
            if (v.ent.isNaN()) { if (t >= v.p.c.t + latMs) { v.ent = x; v.tEnt = t }; continue }
            if (t < v.tEnt + v.p.c.vencS * 1000L) continue
            it.remove(); if (x == v.ent) continue
            cerrarVirtual(v, sign(x - v.ent).toInt() == v.p.c.dir, x, t, payout)
        }
    }
    private fun cerrarVirtual(v: Virt, gano: Boolean, x: Double, t: Long, payout: Double) {
        pendientes.remove(v.p.id)
        aprender(v.p, gano, virtual = true, payout = payout, t = t)
        if (gano) virtG++ else virtP++
        if (estado == Estado.ROJO) { virtualesPausa++; if (gano) virtualesPausaG++ }
        logL("virtual", t) { logVirtual(v, x, gano) }
    }
    /** Pruebas retrospectivas: resultado de una oportunidad virtual conocido por otra vía (sin precios). */
    fun resultadoVirtual(id: Long, t: Long, gano: Boolean, payout: Double) {
        val i = virt.indexOfFirst { it.p.id == id }; if (i < 0) return
        val v = virt.removeAt(i); cerrarVirtual(v, gano, Double.NaN, t, payout)
    }
    fun virtualesPendientes() = virt.size

    // ===================== resultados reales =====================
    fun confirmada(id: Long) { pendientes[id]?.ejecutada = true }
    fun descartar(id: Long) { pendientes.remove(id) }
    /** Resultado de una operación real. Verificado → calibración y episodios; cualquiera con resultado → detector (prudente). */
    fun resultadoReal(id: Long, t: Long, gano: Boolean?, verificado: Boolean, payout: Double) {
        val p = pendientes.remove(id) ?: return
        if (gano == null) return
        reales.addLast(Res(t, gano, p.v.pCal, p.c.estr, false))
        cusum = max(0.0, cusum + (p.v.pCal - (if (gano) 1.0 else 0.0)) - cfg.cusumK)
        if (estado == Estado.AMARILLO) resultadosEnAmarillo.add(gano)
        realesTrasPausa++
        if (verificado) aprender(p, gano, virtual = false, payout = payout, t = t)
        logL("real", t) { String.format(Locale.US, "%d,%s,%s,%s,%.4f,%.4f", id, p.c.estr, if (gano) "gana" else "pierde", if (verificado) "si" else "no", p.v.pCal, p.c.pMotor) }
        avanzar(t, regs.lastOrNull()?.second ?: "", 1 / (1 + payout))
    }
    private fun aprender(p: Pend, gano: Boolean, virtual: Boolean, payout: Double, t: Long) {
        val w = if (virtual) cfg.pesoVirtual else 1.0
        val y = if (gano) 1.0 else 0.0
        // prequencial: la predicción p.v.pCal se hizo ANTES de conocer este resultado
        if (!virtual) { brierSar += (p.v.pCal - y).pow(2); brierMotor += (p.c.pMotor - y).pow(2); nBrier++ }
        aprenderCal(p.keysCal, gano, w)
        for (k in p.epi) aprenderEpi(k, gano, w)
        if (virtual) { virtuales.addLast(Res(t, gano, p.v.pCal, p.c.estr, true)); while (virtuales.size > 40) virtuales.removeFirst()
            if (estado == Estado.AMARILLO) resultadosEnAmarillo.add(gano) }
    }
    /** Pérdidas analizadas (AnalisisPerdidas): falsas rupturas y entradas tardías alimentan el detector. */
    fun causas(t: Long, l: List<String>) { causas.addLast(t to l); while (causas.size > 30) causas.removeFirst() }


    /** V7.8: formateo rápido (String.format con Locale es lento en el teléfono): %d %s %.0f %.1f %.3f %+.3f %%. */
    private fun fm(f: String, vararg a: Any?): String {
        val sb = StringBuilder(f.length + 16); var i = 0; var k = 0
        while (i < f.length) { val ch = f[i]
            if (ch != '%' || i + 1 >= f.length) { sb.append(ch); i++; continue }
            if (f[i + 1] == '%') { sb.append('%'); i += 2; continue }
            var j = i + 1; var mas = false; if (f[j] == '+') { mas = true; j++ }
            var dec = -1; if (f[j] == '.') { dec = f[j + 1] - '0'; j += 2 }
            val tipo = f[j]; val v = a.getOrNull(k++)
            when (tipo) {
                'd', 's' -> sb.append(v.toString())
                'f' -> { val x = (v as Number).toDouble(); if (mas && x >= 0) sb.append('+'); sb.append(fdec(x, max(0, dec))) }
                else -> sb.append(v.toString())
            }
            i = j + 1 }
        return sb.toString()
    }
    private fun fdec(x: Double, d: Int): String {
        if (!x.isFinite()) return x.toString()
        val m = 10.0.pow(d); val r = Math.round(abs(x) * m); val ent = r / m.toLong(); val fr = r % m.toLong()
        val sb = StringBuilder(); if (x < 0 && r != 0L) sb.append('-'); sb.append(ent)
        if (d > 0) { sb.append('.'); val fs = fr.toString(); repeat(d - fs.length) { sb.append('0') }; sb.append(fs) }
        return sb.toString()
    }

    // ===================== textos =====================
    private fun pct(x: Double) = fm("%.1f %%", x * 100)
    fun burbuja(t: Long): String {
        val ic = when (estado) { Estado.VERDE -> "🟢"; Estado.AMARILLO -> "🟡"; Estado.ROJO -> "🔴" }
        val pausa = if (estado == Estado.ROJO) " · pausa ${max(0L, (pausaHasta - t + 999) / 1000)} s (aprendiendo en virtual ${virtualesPausaG.toInt()}/$virtualesPausa)" else ""
        val ult = ultimoVeredicto?.let { String.format(Locale.US, " · última: %s %.0f %% calibrada", if (it.autoriza) "autorizada" else "bloqueada", it.pCal * 100) } ?: ""
        return "SAR $ic ${estado.name.lowercase()}$pausa$ult" + (if (detalleDeterioro.isNotEmpty() && estado != Estado.VERDE) "\n   $detalleDeterioro" else "")
    }
    fun informe(): String {
        val sb = StringBuilder()
        sb.append("SUPERVISOR ADAPTATIVO DE RACHAS (SAR)\n")
        sb.append("Estado: ${estado.name}${if (ultimoMotivo.isNotEmpty()) " · $ultimoMotivo" else ""}\n")
        sb.append(String.format(Locale.US, "Señales: %d autorizadas · %d bloqueadas (%d en pausa roja) · %d pausas · %.0f s en pausa\n", autorizadas, bloqueadas, bloqueadasRojo, pausas, tiempoPausaMs / 1000.0))
        sb.append(String.format(Locale.US, "Virtuales resueltas: %d ganadas / %d (no son operaciones reales)\n", virtG, virtG + virtP))
        if (nBrier > 0) sb.append(String.format(Locale.US, "Calibración prequencial en %.0f reales: Brier SAR %.4f vs motor %.4f (menor es mejor)\n", nBrier, brierSar / nBrier, brierMotor / nBrier))
        if (nsN > 0) sb.append(String.format(Locale.US, "Latencia del SAR: media %.0f µs · máx %.0f µs\n", nsTot / nsN / 1000.0, nsMax / 1000.0))
        val est = cal.filterKeys { it.startsWith("er|") }.entries.sortedByDescending { it.value.n }.take(8)
        if (est.isNotEmpty()) { sb.append("Calibrada por estrategia y régimen (con olvido):\n")
            for ((k, c) in est) sb.append(String.format(Locale.US, "  %s · %s: %.0f/%.0f = %.1f %%\n", MotorV7.nombre(k.split('|')[1]), MotorV7.REG[k.split('|')[2]] ?: k.split('|')[2], c.w, c.n, 100 * c.w / max(1e-9, c.n))) }
        val ep = epi.entries.filter { it.value.n >= 10 }.sortedByDescending { it.value.n }.take(6)
        if (ep.isNotEmpty()) { sb.append("Episodios (régimen · volatilidad · EMA 4/8/16):\n")
            for ((k, c) in ep) sb.append(String.format(Locale.US, "  %s: %.0f/%.0f = %.1f %%\n", k, c.w, c.n, 100 * c.w / c.n)) }
        return sb.toString()
    }

    // ===================== registro (lo escribe otro hilo) =====================
    /** V7.8: el texto de cada registro se arma en el hilo de guardado (fuera del camino de decisión). */
    val logs = ConcurrentLinkedQueue<Pair<String, () -> String>>()
    private fun log(tipo: String, t: Long, s: String) { if (logs.size < 2000) logs.add(tipo to { "$t,$tipo,$s" }) }
    private fun logL(tipo: String, t: Long, s: () -> String) { if (logs.size < 2000) logs.add(tipo to { "$t,$tipo," + s() }) }
    private fun q(s: String) = "\"" + s.replace("\"", "'") + "\""
    private fun logDecision(p: Pend) = String.format(Locale.US, "%d,%s,%s,%d,%d,%.4f,%.3f,%.4f,%.4f,%.4f,%.0f,%s,%s,%s,%.2f,%.2f,%.3f,%s,%s",
        p.id, p.c.activo, p.c.estr, p.c.dir, p.c.vencS, p.c.pMotor, p.c.conf, p.v.pCal, p.v.pAlta, p.v.evCal, p.v.nCal, p.c.reg, p.c.vol, p.v.estado.name,
        p.v.riesgo, p.v.deterioro, p.v.multi, if (p.v.autoriza) "autoriza" else "bloquea", q(p.v.motivo + if (p.v.componentes.isNotEmpty()) " | " + p.v.componentes else ""))
    private fun logVirtual(v: Virt, x: Double, gano: Boolean) = String.format(Locale.US, "%d,%s,%s,%d,%d,%.5f,%.5f,%.5f,%.4f,%.4f,%s,%s,%s,%s",
        v.p.id, v.p.c.activo, v.p.c.estr, v.p.c.dir, v.p.c.vencS, v.p.c.x, v.ent, x, v.p.c.pMotor, v.p.v.pCal, v.p.c.reg, v.p.v.estado.name, if (gano) "gana" else "pierde", q(v.p.v.motivo))

    // ===================== persistencia =====================
    fun toJson(): JSONObject {
        fun mapa(m: Map<String, Celda>) = JSONObject().also { o -> for ((k, c) in m) o.put(k, JSONArray().put(c.w).put(c.n)) }
        val rr = JSONArray(); for (r in reales) rr.put(JSONArray().put(r.t).put(if (r.gano) 1 else 0).put(r.p).put(r.estr))
        return JSONObject().put("v", 1).put("cal", mapa(cal)).put("epi", mapa(epi)).put("reales", rr).put("cusum", cusum)
            .put("estado", estado.name).put("pausaInicio", pausaInicio).put("pausaHasta", pausaHasta).put("extendida", extendida)
            .put("enfriamiento", enfriamientoHasta).put("amarilloDesde", amarilloDesde).put("famPausa", famPausa).put("dPausa", dPausa)
            .put("atrLargo", if (atrLargo.isNaN()) JSONObject.NULL else atrLargo)
            .put("aut", autorizadas).put("bloq", bloqueadas).put("bloqR", bloqueadasRojo).put("pausas", pausas).put("tPausa", tiempoPausaMs)
            .put("vg", virtG).put("vp", virtP).put("bS", brierSar).put("bM", brierMotor).put("nB", nBrier)
    }
    fun fromJson(o: JSONObject) {
        fun leer(m: HashMap<String, Celda>, j: JSONObject?) { if (j == null) return; val it = j.keys(); while (it.hasNext()) { val k = it.next(); val a = j.optJSONArray(k) ?: continue
            val w = a.optDouble(0, 0.0); val n = a.optDouble(1, 0.0); if (w.isFinite() && n.isFinite() && n >= w && w >= 0) m[k] = Celda(w, n) } }
        leer(cal, o.optJSONObject("cal")); leer(epi, o.optJSONObject("epi"))
        o.optJSONArray("reales")?.let { a -> for (i in 0 until a.length()) { val r = a.optJSONArray(i) ?: continue
            reales.addLast(Res(r.optLong(0), r.optInt(1) == 1, r.optDouble(2, 0.5), r.optString(3), false)) } }
        cusum = o.optDouble("cusum", 0.0).takeIf { it.isFinite() } ?: 0.0
        estado = try { Estado.valueOf(o.optString("estado", "VERDE")) } catch (e: Exception) { Estado.VERDE }
        pausaInicio = o.optLong("pausaInicio"); pausaHasta = o.optLong("pausaHasta"); extendida = o.optBoolean("extendida")
        enfriamientoHasta = o.optLong("enfriamiento"); amarilloDesde = o.optLong("amarilloDesde"); famPausa = o.optString("famPausa"); dPausa = o.optDouble("dPausa", 0.0)
        atrLargo = o.optDouble("atrLargo", Double.NaN)
        autorizadas = o.optInt("aut"); bloqueadas = o.optInt("bloq"); bloqueadasRojo = o.optInt("bloqR"); pausas = o.optInt("pausas"); tiempoPausaMs = o.optLong("tPausa")
        virtG = o.optInt("vg"); virtP = o.optInt("vp"); brierSar = o.optDouble("bS", 0.0); brierMotor = o.optDouble("bM", 0.0); nBrier = o.optDouble("nB", 0.0)
    }

    /** Reinicio de sesión ("Reiniciar"): el estado y el detector vuelven a cero; lo APRENDIDO (calibración, episodios) se conserva. */
    fun reiniciarSesion() { estado = Estado.VERDE; pausaHasta = 0L; extendida = false; enfriamientoHasta = 0L; reales.clear(); virtuales.clear(); cusum = 0.0; causas.clear(); virt.clear(); pendientes.clear(); ultimoMotivo = "" }

    companion object {
        /** Primera evaluación (carga de clases / compilación JIT) fuera del camino crítico, para que no gaste el presupuesto. */
        @Volatile private var caliente = false
        fun calentar() { if (caliente) return; caliente = true
            try { val s = SupervisorSAR(); repeat(3) { s.autorizar(Ctx(it.toLong(), "x", "ritmo", "rango", "medio", 1, 30, 0.55, 0.6, 0.9, 1.0, horizontes = listOf(Hz(60, 0.5, 0.55, 2000.0, 0.24)))) }
                s.burbuja(0L); s.informe() } catch (e: Exception) { } }
        const val CAB_DECISIONES = "epoch_ms,evento,id,activo,estrategia,direccion,vencimiento_s,p_motor,confianza_motor,p_calibrada_sar,p_alta_95,esperanza_u,evidencia_n,regimen,volatilidad,estado_sar,riesgo,deterioro,acuerdo_30_60_120,decision,motivo"
        const val CAB_VIRTUALES = "epoch_ms,evento,id,activo,estrategia,direccion,vencimiento_s,precio_senal,precio_entrada_virtual,precio_salida,p_motor,p_calibrada_sar,regimen,estado_sar,resultado_virtual,motivo_bloqueo"
    }
}
