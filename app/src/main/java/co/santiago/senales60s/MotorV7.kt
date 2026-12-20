package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

/**
 * SEÑALES VOTOS AI · V7 — MOTOR CENTRAL.
 *
 * Observa siempre, aprende siempre y solo propone operar con expectativa positiva y evidencia suficiente.
 *
 *  1. LECTURA: velas del gráfico (5/10/15/30/60 s) + dos marcos mayores (×4 y ×16), EMAs de tiempo, eficiencia del
 *     movimiento (ER), zonas de soporte/resistencia y 18 indicadores normalizados ([IndicadoresV7]).
 *  2. RÉGIMEN: tendencia ▲/▼, rango, consolidación, transición, caos (+ volatilidad baja/media/alta), con varios marcos.
 *  3. JUGADAS: continuación (retroceso terminado), ruptura, retesteo, rebote, falsa ruptura, impulso, agotamiento y
 *     ritmo; cada una también AL REVÉS (_inv).
 *  4. APRENDIZAJE (tres sistemas):
 *     A · inmediato: indicadores, zonas y régimen con cada precio;
 *     B · supervisado: cada jugada y cada vela se registran EN SOMBRA y se etiquetan al vencer (7 vencimientos), con
 *         peso reducido cuando se solapan (no se cuentan como experiencias independientes);
 *     C · estratégico: memoria por ACTIVO, estrategia, régimen, vela y vencimiento ([MemoriaV7]) + resultados
 *         simulados y reales por separado.
 *  5. DOS MODELOS: campeón (memoria bayesiana de estrategias) y candidato (regresión logística de indicadores). Ambos
 *     operan en simulación con la misma latencia; el candidato solo reemplaza al campeón si lo supera de forma
 *     estable ([SelectorV7]).
 *  6. CALIBRACIÓN: la probabilidad del modelo se corrige con lo que realmente pasó ([CalibradorV7]).
 *  7. DECISIÓN: SUBE / BAJA / ESPERAR / NO OPERAR con probabilidad calibrada, confianza, valor esperado, estrategia,
 *     contexto, motivos y riesgos. El riesgo ([RiesgoV7]) está fuera del modelo y no se puede saltar.
 *  8. PÉRDIDAS: cada pérdida se revisa con el precio grabado ([AnalisisPerdidas]).
 */
class MotorV7 {

    class Cfg {
        var confMin = 0.70; var nMin = 20.0; var margen = 0.01
        var erTend = 0.16; var erRango = 0.07
        /** Simulación: los dos modelos hacen operaciones virtuales (siempre activo salvo en modo Observación). */
        var simular = true
        /** Exploración (solo modo Demo, apagada por defecto): si el campeón no propone, prueba por Thompson. Respeta el riesgo. */
        var explorar = false
        /** El cambio de campeón es automático en Observación/Simulación/Demo; en Real solo con autorización. */
        var campeonAuto = true
        /** APRENDER OPERANDO (solo cuenta demo): si el campeón no propone, opera la jugada elegida por Thompson con la
         *  memoria + lo que va pasando EN ESTA SESIÓN. Nunca pasa más de [maxSinOperarS] sin operar. Respeta el riesgo. */
        var aprenderOperando = false
        /** V8.2: sin exploración forzada (en 1.753 operaciones reales acertó 48,7 %: la que más pierde y la que deja al bot quieto al agotar su tope). */
        var sinExploracion = false
        var maxSinOperarS = 120
        /** V7.4 · MEMORIA RÁPIDA: lo que pasó en los últimos minutos (vida media [rapidaMin]) con cada jugada en sombra. */
        var rapida = true
        var rapidaMin = 8.0
        /** Tras [revisarTras] pérdidas seguidas, la siguiente operación se elige por lo que está funcionando AHORA. */
        var revisarTras = 2
        /** V7.10 · DIRECCIÓN POR TENDENCIA DE 3 MIN (reemplaza al canal MM20 como filtro de dirección, que va retrasado y
         *  llegó a pedir "solo ventas" con el precio subiendo). Con la tendencia clara (≥ 0,5 ATR en 3 min) no se opera en
         *  contra; con tendencia débil (0,15–0,5 ATR) solo pesa a favor en "aprender operando". Grabaciones del 18–20/11
         *  (≈ 14.600 velas de 10 s): seguir la tendencia de 3 min acierta 51,6 % a 60 s y 52,8 % a 120 s; seguir la última
         *  vela 49,9 % / 50,2 %. El canal sigue como jugada y dibujo. */
        var canalFiltro = true
        /** V7.6 · jugada "Cruce EMA 4/8/16": entra en la vela en que las tres medias se alinean (choque de dirección). */
        var cruceEma = true
        /** V7.14: esperar una vela tras un impulso estirado (ver esperaTrasEstirado). */
        var esperaConfirmacion = true
        /** Mínimo de observaciones aprendidas del modelo logístico antes de proponer. */
        var nMinLogit = 300.0
        /** V7.17 · brújula de tendencia: lo que va en contra de lo que el mercado viene haciendo queda en fantasma. */
        var brujula = true
        /** V7.19 · SONDEO: al empezar (o tras > 5 min sin precio, o al cambiar de activo) observa [sondeoS] s sin operar. */
        var sondeo = true
        var sondeoS = 90
        /** V7.21 · ARRANQUE CUIDADOSO: mientras la sesión no tenga [colchonU] u de ganancia, solo entra con señal que las
         *  fantasmas confirmen (estilo que manda o mapa en vivo). Con colchón opera normal; si lo pierde, vuelve a cuidarse. */
        var arranque = true
        var colchonU = 1.5
        /** V7.21: sin estilo definido (MIXTA) no se fuerza la entrada de "2 min sin operar". */
        var noForzarEnMixta = true
        /** V7.29 · PROTECCIÓN DE LECTURA: con un hueco de precio > [huecoMaxMs] no opera en ese momento (espera
         *  [reposoTrasHuecoMs] con precio continuo); "aprender operando" exige ≥ [preciosMinExplorar] precios en el último
         *  minuto y no entra contra una tendencia clara (eficiencia 5 min ≤ −[effContraExplorar]). */
        var proteccionLectura = true
        /** V7.30 · EXPLORACIÓN CON CRITERIO: "aprender operando" solo hace operaciones reales con jugadas que vienen ganando
         *  en los últimos minutos (memoria rápida ≥ 8 obs. y sobre el equilibrio) y que no van contra la cinta abriéndose;
         *  lo forzado por "2 min sin operar" que no convence queda en fantasma. */
        var exploracionCriterio = true
        /** V7.30 · CONTEXTO DE ENTRADA: las entradas en un contexto que viene perdiendo en la sesión van a fantasma. */
        var contextoFiltro = false   // simulación 85 h: como filtro empeoró (+17,6 → −2,1 u); queda midiendo
        /** V7.30 · FRENO DE SESIÓN: al perder [frenoSesionU] u desde el último punto de referencia, [frenoPausaS] s en fantasma
         *  y retoma (la nueva referencia es el saldo de ese momento). 0 = apagado. */
        var frenoSesionU = 4.0; var frenoPausaS = 300
        /** V8.0.1 · DETECTOR DE CAMBIO menos sensible: exige devolver ≥ [cambioDevolU] u desde el máximo, como mucho
         *  [cambioUlt4Max] ganadas de las últimas 4 y ≥ [cambioSepS] s desde el cambio anterior. */
        var cambioDevolU = 2.0; var cambioUlt4Max = 1; var cambioSepS = 1200
        /** V8.0 · EXPLORACIÓN CON PRESUPUESTO (reemplaza el sorteo, las entradas forzadas y la exploración con criterio):
         *  toma la jugada con mayor estimación combinada (memoria + sesión + últimos minutos + real + tendencia) y la opera
         *  si su estimación ≥ equilibrio − 1 punto, o si lleva [explorarTrasS] s sin operar y la estimación ≥ 50 %.
         *  Nunca contra la cinta abriéndose; separación ≥ [explorarSepS] s; si la exploración pierde [presupuestoExplorU] u
         *  en la última hora, explora solo en fantasma hasta recuperar. */
        var exploracionV8 = false
        var explorarTrasS = 180; var explorarSepS = 45; var presupuestoExplorU = 3.0; var explorarMinOcioso = 0.50
        var huecoMaxMs = 3_000L; var reposoTrasHuecoMs = 5_000L
        var preciosMinExplorar = 20; var effContraExplorar = 0.5
        /** V7.21 · reanudar solo tras una parada: ≥ 10 min parado, estilo definido y su acierto en fantasma ≥ 60 %. */
        var reanudarSolo = false
        /** V7.22 · DETECTOR DE CAMBIO DE MERCADO: tras una buena racha, si los resultados se apagan (de las últimas 4
         *  solo 2 ganadas y ya devolvió ≥ 1 u desde el máximo) y el mercado lo confirma (la ventaja del estilo se cerró
         *  20 puntos o el precio pasó a ir de lado), pasa 5 min a fantasma y redefine la personalidad antes de retomar. */
        var detectorCambio = true
    }
    val cfg = Cfg()
    val memoria = MemoriaV7()
    val riesgo = RiesgoV7()
    val calB = CalibradorV7()
    val calL = CalibradorV7()
    val selector = SelectorV7()
    val perdidas = AnalisisPerdidas()
    /** V7.7 · Supervisor Adaptativo de Rachas: autoriza o niega cada entrada propuesta (nunca crea ni cambia operaciones). */
    val sar = SupervisorSAR()
    init { SupervisorSAR.calentar() }
    /** V7.17 · brújula de tendencia (marcador por dirección + proyección del precio de 5 min). */
    val brujula = BrujulaV7()
    /** V7.23 · consejo de agentes + juez (observador o activo). */
    val consejo = ConsejoV7()
    /** V7.30 · contexto de entrada aprendido en la sesión. */
    val contexto = ContextoV7()
    private val ctxDe = LinkedHashMap<Long, String>()
    @Volatile var frenoHasta = 0L; private set
    /** V8.0.1 · el freno lleva SU PROPIA cuenta, igual que Olymp: cada operación real se cuenta una sola vez (por su id),
     *  con el resultado verificado por saldo cuando lo hay. No depende del P&L diario (que se reinicia a medianoche:
     *  esa fue la causa del falso "perdió 4 u" del 28 nov, cuando Olymp iba −2,2 u). */
    @Volatile var frenoAcum = 0.0; private set
    private var frenoN = 0; private var frenoNV = 0
    private val frenoIds = LinkedHashSet<Long>()
    private var ultCambioT = 0L
    /** Empieza una cuenta nueva del freno (al iniciar sesión). */
    fun reiniciarFreno() { frenoAcum = 0.0; frenoN = 0; frenoNV = 0; frenoIds.clear(); frenoHasta = 0L }
    private var ultPayout = 0.9
    /** V8.0 · vencimientos medidos en fantasma, resultados de la exploración y registro de esperas. */
    val horizontes = HorizontesV8()
    private val explorRes = ArrayDeque<Pair<Long, Double>>()
    @Volatile var ultimoPickDir = 0; private set
    @Volatile private var ultimoPickT = 0L
    fun exploracionNeta(t: Long): Double = synchronized(explorRes) { while (explorRes.isNotEmpty() && explorRes.first().first < t - 3_600_000L) explorRes.removeFirst(); explorRes.sumOf { it.second } }
    // ---- ESPERAR (sin ventaja) vs BLOQUEADO (riesgo, lectura, freno) con motivo y duración ----
    val esperasLog = java.util.concurrent.ConcurrentLinkedQueue<String>()
    @Volatile var estadoCat = ""; private set
    @Volatile var estadoDesde = 0L; private set
    @Volatile var estadoMotivo = ""; private set
    val estadoSeg = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun esBloqueo(r: String) = r.startsWith("🛡") || r.startsWith("📵") || r.startsWith("🛑") || r.startsWith("⛔") || r.startsWith("Lectura") || r.startsWith("🔎") || r.contains("PARADO")
    fun anotarEstado(t: Long, d: Decision?) {
        if (d == null) return
        val cat = if (d.dir != 0) "OPERA" else if (esBloqueo(d.razon)) "BLOQUEADO" else "ESPERA"
        if (cat != estadoCat) {
            if (estadoCat.isNotEmpty()) { val s = (t - estadoDesde) / 1000; estadoSeg[estadoCat] = (estadoSeg[estadoCat] ?: 0L) + s
                esperasLog.add("$estadoDesde,$t,$estadoCat,$s,\"" + estadoMotivo.replace("\"", "'") + "\"") }
            estadoCat = cat; estadoDesde = t
        }
        estadoMotivo = d.razon.take(140)
    }

    private var ultFrenoBz = 0L
    /** V7.19: hasta cuándo dura el sondeo inicial (no se abren operaciones; todo lo demás aprende). */
    var sondeoHasta = 0L; private set
    private var sondeoPendiente = true
    fun iniciarSondeo(t: Long) { if (cfg.sondeo) sondeoHasta = t + cfg.sondeoS * 1000L; pnlBase = riesgo.pnl }
    /** V7.21: ganancia de la sesión (desde el último sondeo). */
    var pnlBase = 0.0; private set
    fun gananciaSesion() = riesgo.pnl - pnlBase
    fun enArranque() = cfg.arranque && gananciaSesion() < cfg.colchonU
    /** Último precio leído en ≤ t (sin límite de antigüedad, para muestrear la proyección de 5 min). */
    fun precioAntes(t: Long): Double? {
        if (ticks.isEmpty()) return null
        var lo = 0; var hi = ticks.size - 1; var r = -1
        while (lo <= hi) { val m = (lo + hi) / 2; if (ticks[m].first <= t) { r = m; lo = m + 1 } else hi = m - 1 }
        return if (r >= 0) ticks[r].second else null
    }
    val ind = IndicadoresV7()
    internal var rnd = java.util.Random()

    data class Decision(
        val tipo: String, val dir: Int, val razon: String, val regimen: String,
        val estrategia: String = "", val key: String = "", val p: Double = 0.0, val conf: Double = 0.0, val vencS: Int = 0, val t: Long = 0L,
        val pModelo: Double = 0.0, val ev: Double = 0.0, val modelo: String = "", val motivos: List<String> = emptyList(),
        val riesgos: List<String> = emptyList(), val x: Double = 0.0, val atr: Double = 0.0, val nivel: Double = Double.NaN,
        val activo: String = "", val vela: Int = 0, val nEff: Double = 0.0, val exploracion: Boolean = false,
        /** V7.7: id del veredicto del SAR y su probabilidad calibrada de éxito (NaN si no pasó por el SAR). */
        val sarId: Long = 0L, val pSar: Double = Double.NaN, val sarEstado: String = "",
        /** V8.1: tipo de entrada (inmediata / retroceso / giro), movimiento de los 30 s previos a favor (ATR) y espera (ms). */
        val entrada: String = "", val m30: Double = Double.NaN, val esperaMs: Long = 0L
    )

    class Vela(val t: Long, val o: Double, var h: Double, var l: Double, var c: Double, var act: Int = 0)

    private class Serie(val seg: Int) {
        val v = ArrayList<Vela>(); var cur: Vela? = null
        fun up(t: Long, x: Double): Vela? {
            val b = t / (seg * 1000L) * seg * 1000L; var cerrada: Vela? = null; val c0 = cur
            if (c0 == null || c0.t != b) {
                if (c0 != null) { v.add(c0); cerrada = c0; if (v.size > 400) v.removeAt(0) }
                cur = Vela(b, c0?.c ?: x, x, x, x)
            }
            val c = cur!!; if (x != c.c) c.act++; c.h = max(c.h, x); c.l = min(c.l, x); c.c = x; return cerrada
        }
        fun atr(n: Int = 14): Double? {
            if (v.size < 3) return null; var s = 0.0; var k = 0
            for (i in max(1, v.size - n) until v.size) { s += maxOf(v[i].h - v[i].l, abs(v[i].h - v[i - 1].c), abs(v[i].l - v[i - 1].c)); k++ }
            return s / k
        }
    }
    private class Ema(var tau: Double) { var v: Double? = null; var t = 0L
        fun up(tt: Long, x: Double) { val cur = v; if (cur == null) { v = x; t = tt; return }
            val a = 1 - exp(-(tt - t) / 1000.0 / tau); v = cur + a * (x - cur); t = tt } }

    class Zona(var p: Double, var f: Int, var t: Long, val tipo: String)
    private class Sombra(val t: Long, val activo: String, val estr: String, val reg: String, val vela: Int, val dir: Int, val h: Int, val peso: Double,
                         var ent: Double? = null, var done: Boolean = false)
    private class Muestra(val t: Long, val x: DoubleArray, val h: Int, val peso: Double, var ent: Double? = null, var done: Boolean = false)
    /** Operación simulada de un modelo. */
    private class Sim(val id: Long, val modelo: String, val d: Decision, val tEnt: Long, var ent: Double? = null, var done: Boolean = false)

    companion object {
        const val ESPERAS_CAB = "inicio_ms,fin_ms,estado,segundos,motivo"
        val HS = intArrayOf(10, 15, 20, 30, 60, 120, 300)
        val NOMBRE = mapOf("continuacion" to "Continuación en tendencia", "ruptura" to "Ruptura de zona", "retesteo" to "Retesteo de zona rota",
            "rebote" to "Rebote en zona", "falsa" to "Falsa ruptura", "impulso" to "Impulso (máximo/mínimo de 20 velas)",
            "agotamiento" to "Agotamiento de tendencia", "canal" to "Canal MM20 máx/mín", "cruce_ema" to "Cruce EMA 4/8/16", "persigue" to "Persigue (empujón a favor de la cinta)", "agot2s" to "Agotamiento a 2σ", "agot2s_osc" to "Agotamiento a 2σ + RSI/estocástico",
            "barrido" to "Barrido + rompe con cuerpo", "giro_impulso" to "Giro tras impulso estirado", "dos_prom" to "Encima/debajo de 2 promedios", "media20" to "Retroceso a la media 20", "ritmo" to "Ritmo (sigue la última vela)", "logistico" to "Modelo logístico de indicadores")
        fun bucketH(s: Int): Int = HS.minByOrNull { abs(it - s) } ?: s
        val REG = mapOf("tend_alcista" to "Tendencia ▲", "tend_bajista" to "Tendencia ▼", "rango" to "Rango", "consolidacion" to "Consolidación",
            "transicion" to "Transición", "caos" to "Caos", "calentando" to "Leyendo", "todos" to "Todos")
        fun nombre(s: String) = (NOMBRE[s.removeSuffix("_inv")] ?: s) + if (s.endsWith("_inv")) " (al revés)" else ""
        val REGS_ONEHOT = arrayOf("tend_alcista", "tend_bajista", "rango", "consolidacion")
        val DIM = IndicadoresV7.N + REGS_ONEHOT.size
    }

    // ---------------- estado de lectura ----------------
    var activo = MemoriaV7.GENERAL; private set
    private var vela = 15
    private var micro = Serie(15); private var medio = Serie(60); private var macro = Serie(300)
    private val eF = Ema(60.0); private val eM = Ema(300.0); private val eS = Ema(900.0)
    private val ticks = ArrayDeque<Pair<Long, Double>>()
    var zonas: List<Zona> = emptyList(); private set
    private val sombras = ArrayList<Sombra>()
    private val muestras = ArrayList<Muestra>()
    private val sims = ArrayList<Sim>()
    private val ultSombra = HashMap<String, Long>()
    private val ultMuestra = HashMap<Int, Long>()
    private val logit = HashMap<Int, ModeloLogistico>()
    @Volatile var ultima: Decision? = null; private set
    @Volatile var regimen = "calentando"; private set
    @Volatile var er = 0.0; private set
    @Volatile var vol = "medio"; private set
    @Volatile var mtf = intArrayOf(0, 0, 0); private set
    @Volatile var atrMedio = 0.0; private set
    private var regAnterior = ""; var velasDesdeCambio = 99; private set
    /** V8.5: lo que diría el motor de riesgo (pausas, límites, separación) para una entrada ahora; lo consulta la compuerta central para TODAS las rutas. */
    fun bloqueoRiesgoAhora(t: Long, payout: Double): String? = riesgo.bloqueo(t, payout, regimen, velasDesdeCambio)
    private var velaCand = 0; private var velaCandT = 0L
    var reinicios = 0; private set
    private var simId = 1L
    /** MEMORIA DE SESIÓN: resultados de las operaciones de este encendido (activo|estrategia|vencimiento).
     *  V7.2: pesa ×1 (no ×2): en 1.926 operaciones reales "después de ganar se gana más" no se cumplió (49,6 % vs 51,1 %). */
    val sesion = HashMap<String, MemoriaV7.Celda>()
    var sesionW = 0; var sesionN = 0; var rachaSesion = 0
    private var ultEntradaT = 0L
    private fun skey(a: String, e: String, h: Int) = "$a|$e|$h"
    fun aprenderSesion(d: Decision, gano: Boolean) {
        if (d.estrategia.isEmpty()) return
        val c = sesion.getOrPut(skey(d.activo, d.estrategia, d.vencS)) { MemoriaV7.Celda() }
        if (gano) c.w++ else c.l++; c.n++
        sesionN++; if (gano) { sesionW++; rachaSesion = if (rachaSesion >= 0) rachaSesion + 1 else 1 } else rachaSesion = if (rachaSesion <= 0) rachaSesion - 1 else -1
    }
    private var ultExploracion = 0L
    // ---------------- V7.4 · memoria rápida ----------------
    private val rap = HashMap<String, DoubleArray>()          // activo|estr|vela|h → [ganadas, perdidas, t]
    private fun rkey(a: String, e: String, v: Int, h: Int) = "$a|$e|$v|$h"
    private fun rapDecae(c: DoubleArray, t: Long) { val f = exp(-(t - c[2]) / (cfg.rapidaMin * 60_000.0 / ln(2.0))); c[0] *= f; c[1] *= f; c[2] = t.toDouble() }
    private fun rapAprender(a: String, e: String, v: Int, h: Int, gano: Boolean, peso: Double, t: Long) {
        val c = rap.getOrPut(rkey(a, e, v, h)) { doubleArrayOf(0.0, 0.0, t.toDouble()) }; rapDecae(c, t); if (gano) c[0] += peso else c[1] += peso }
    /** (acierto, observaciones) de los últimos minutos para esa jugada. */
    fun rapida(e: String, h: Int, t: Long): Pair<Double, Double> { val c = rap[rkey(activo, e, vela, h)] ?: return 0.5 to 0.0
        val k = c.copyOf(); rapDecae(k, t); val n = k[0] + k[1]; return (if (n > 0) k[0] / n else 0.5) to n }
    @Volatile var cambioTxt = ""; private set
    /** Cache de precios por activo (vuelve a un activo sin empezar de cero). */
    private val cache = HashMap<String, List<Pair<Long, Double>>>()

    class Punto(val t: Long, val reg: String, val eF: Double, val eM: Double, val cH: Double = Double.NaN, val cL: Double = Double.NaN,
                val e4: Double = Double.NaN, val e8: Double = Double.NaN, val e16: Double = Double.NaN,
                val bm: Double = Double.NaN, val bs: Double = Double.NaN)
    /**
     * V7.14 · ESPERAR UNA VELA TRAS UN IMPULSO ESTIRADO. Una jugada que SIGUE el movimiento (impulso, ruptura, ritmo,
     * dos promedios, cruce EMA, canal) no entra en la misma vela si el precio ya está estirado a su favor (≥ 1,5σ del
     * promedio o RSI ≥ 68 / ≤ 32): queda pendiente. En la vela siguiente:
     *  - si la vela confirma (mismo color) → entra la jugada, "confirmada tras esperar 1 vela";
     *  - si la vela gira → jugada "giro_impulso" al lado contrario.
     * Grabaciones del 18–21/11 (velas de 10 s, 1.414 casos): entrar en la vela estirada 49,9 % a 60 s; esperando,
     * si confirma 51,4 % (731) y si gira, ir en contra 53,8 % (675). Caso del 21/11 07:55: venta por impulso con RSI 31
     * bajo la banda inferior; la vela siguiente fue verde y el precio subió.
     */
    private class Pendiente(val c: Cand, val t: Long)
    private var pendientes = ArrayList<Pendiente>()
    private val SIGUE = setOf("impulso", "ruptura", "ritmo", "dos_prom", "cruce_ema", "canal")
    private fun esperaTrasEstirado(cands: MutableList<Cand>, t: Long) {
        val v0 = micro.v.lastOrNull()
        val previas = pendientes; pendientes = ArrayList()
        if (v0 != null) for (p in previas) {
            if (t - p.t > 3 * max(10, vela) * 1000L) continue
            val color = sign(v0.c - v0.o).toInt()
            if (color == p.c.dir) cands.add(Cand(p.c.s, p.c.dir, p.c.razon + " · confirmado tras esperar 1 vela", p.c.nivel))
            else if (color == -p.c.dir) cands.add(Cand("giro_impulso", -p.c.dir, "${nombre(p.c.s)} estirado que la vela siguiente no confirmó: giro", p.c.nivel))
        }
        val z = bandaZ; val rsi = ind.rsi
        val it = cands.iterator()
        while (it.hasNext()) { val c = it.next()
            if (c.s !in SIGUE || c.razon.contains("confirmado tras esperar")) continue
            val estirado = (c.dir > 0 && ((z.isFinite() && z >= 1.5) || rsi >= 68)) || (c.dir < 0 && ((z.isFinite() && z <= -1.5) || rsi <= 32))
            if (estirado) { it.remove(); pendientes.add(Pendiente(c, t)) }
        }
        esperandoTxt = pendientes.joinToString(" · ") { "${nombre(it.c.s)} ${if (it.c.dir > 0) "▲" else "▼"}" }
    }
    @Volatile var esperandoTxt = ""; private set

    /** V7.11: promedio de 120 velas y su desviación (bandas ±2σ) de la última vela cerrada. */
    @Volatile var bandaMedia = Double.NaN; private set
    @Volatile var bandaSd = Double.NaN; private set
    @Volatile var bandaZ = Double.NaN; private set

    /**
     * V7.11 · cuatro jugadas tomadas de los videos del 20/11 (acierto medido en las grabaciones de Compound Index):
     *  agot2s / agot2s_osc (video 2): estirado ≥ 2σ del promedio de 120 velas, vela más chica que la anterior, sin
     *     máximo (mínimo) nuevo frente a las 3 anteriores y la vela gira → en contra. Velas de 10 s: 55–61 % a 1–5 velas
     *     (178); con RSI > 65 / estocástico > 80 (o < 35 / < 20) 57–63 % (131).
     *  barrido (video 5): en las 3 velas anteriores barrió el mínimo (máximo) de 10 velas y ahora cierra con cuerpo
     *     sobre el máximo (bajo el mínimo) de las 4 anteriores. Velas de 60 s: 54–55 % a 2–5 velas (89).
     *  dos_prom (video 1): cierre encima de los promedios de 120 y 30 velas y vela verde (o debajo y roja). Velas de 30 s:
     *     52–53 % a 3–5 velas (1.596).
     *  media20 (video 3): tendencia (SMA20 y precio del mismo lado de la SMA200), retroceso que toca la SMA20 y vela que
     *     cambia de color. En 10 s funciona AL REVÉS (55 % a 1 vela): la memoria lo aprende con "media20_inv".
     */
    internal fun jugadasVideos(v: List<Vela>): List<Cand> {
        val out = ArrayList<Cand>(4); val n = v.size; val av = ind.atrV
        if (n < 41 || !(av > 0)) return out
        val k = min(n, 200); val base = n - k
        fun media(m: Int): Double { var s = 0.0; for (i in n - m until n) s += v[i].c; return s / m }
        val c0 = v[n - 1]; val p1 = v[n - 2]
        val verde = c0.c > c0.o; val rojo = c0.c < c0.o; val cuerpo = abs(c0.c - c0.o)
        val k120 = min(120, k); val m120 = media(k120)
        var sq = 0.0; for (i in n - k120 until n) sq += (v[i].c - m120).pow(2); val sd = sqrt(sq / k120)
        bandaMedia = m120; bandaSd = sd; bandaZ = if (sd > 0) (c0.c - m120) / sd else 0.0
        if (sd > 0) {
            val z = bandaZ; val encoge = cuerpo < abs(p1.c - p1.o)
            val maxPrev = maxOf(v[n - 2].h, v[n - 3].h, v[n - 4].h); val minPrev = minOf(v[n - 2].l, v[n - 3].l, v[n - 4].l)
            val zt = String.format(Locale.US, "%.1f", abs(z))
            if (z >= 2 && encoge && c0.h < maxPrev && rojo) {
                val osc = ind.rsi > 65 || ind.stoch > 80
                out.add(Cand(if (osc) "agot2s_osc" else "agot2s", -1, "estirado $zt σ sobre su promedio, se agota (vela más chica, sin máximo nuevo) y gira" + if (osc) " · RSI/estocástico en extremo" else "", m120))
            } else if (z <= -2 && encoge && c0.l > minPrev && verde) {
                val osc = ind.rsi < 35 || ind.stoch < 20
                out.add(Cand(if (osc) "agot2s_osc" else "agot2s", 1, "estirado $zt σ bajo su promedio, se agota (vela más chica, sin mínimo nuevo) y gira" + if (osc) " · RSI/estocástico en extremo" else "", m120))
            }
        }
        // barrido + rompe
        if (n >= 16) {
            fun barrioBajo(j: Int): Boolean { var m = Double.MAX_VALUE; for (i in j - 10 until j) m = min(m, v[i].l); return v[j].l < m }
            fun barrioAlto(j: Int): Boolean { var m = -Double.MAX_VALUE; for (i in j - 10 until j) m = max(m, v[i].h); return v[j].h > m }
            val rl = (2..4).any { barrioBajo(n - it) }; val rh = (2..4).any { barrioAlto(n - it) }
            var max4 = -Double.MAX_VALUE; var min4 = Double.MAX_VALUE; for (i in n - 5 until n - 1) { max4 = max(max4, v[i].h); min4 = min(min4, v[i].l) }
            if (rl && verde && c0.c > max4) out.add(Cand("barrido", 1, "barrió el mínimo de 10 velas y ahora rompe con cuerpo el máximo de las 4 anteriores", max4))
            else if (rh && rojo && c0.c < min4) out.add(Cand("barrido", -1, "barrió el máximo de 10 velas y ahora rompe con cuerpo el mínimo de las 4 anteriores", min4))
        }
        // dos promedios
        val m30 = media(min(30, k))
        if (c0.c > m120 && c0.c > m30 && verde) out.add(Cand("dos_prom", 1, "encima de los promedios de 120 y 30 velas", m120))
        else if (c0.c < m120 && c0.c < m30 && rojo) out.add(Cand("dos_prom", -1, "debajo de los promedios de 120 y 30 velas", m120))
        // retroceso a la media 20 en tendencia de 200
        if (k >= 200) {
            val s20 = media(20); val s200 = media(200); val prevRojo = p1.c < p1.o; val prevVerde = p1.c > p1.o
            if (c0.c > s200 && s20 > s200 && c0.l <= s20 + 0.3 * av && prevRojo && verde && c0.c > s20)
                out.add(Cand("media20", 1, "tendencia alcista (sobre la media 200), retroceso a la media 20 y cambio de color", s20))
            else if (c0.c < s200 && s20 < s200 && c0.h >= s20 - 0.3 * av && prevVerde && rojo && c0.c < s20)
                out.add(Cand("media20", -1, "tendencia bajista (bajo la media 200), retroceso a la media 20 y cambio de color", s20))
        }
        return out
    }
    fun emas4816(): DoubleArray? = if (ind.ema16.isNaN()) null else doubleArrayOf(ind.ema4, ind.ema8, ind.ema16)
    /** +1 encima del canal (solo compras), −1 debajo (solo ventas), 0 dentro o sin canal aún. */
    fun canalDir(x: Double): Int { val h = ind.canalH; val l = ind.canalL; if (h.isNaN() || l.isNaN()) return 0
        return if (x > h) 1 else if (x < l) -1 else 0 }
    fun canal(): Pair<Double, Double>? = if (ind.canalH.isNaN()) null else ind.canalH to ind.canalL
    /** Cierres de vela de los últimos 10 min (tiempo, precio) para la tendencia de 3 min. */
    private val cierres = ArrayDeque<Pair<Long, Double>>()
    @Volatile var tendDir = 0; private set
    @Volatile var tendFuerza = 0.0; private set
    /** Dirección (+1/−1/0) y fuerza (movimiento de 3 min en ATR) de la tendencia de 3 minutos. */
    private fun tendencia3m(t: Long, x: Double, atr: Double?): Pair<Int, Double> {
        cierres.addLast(t to x); while (cierres.isNotEmpty() && t - cierres.first().first > 600_000L) cierres.removeFirst()
        val ref = cierres.lastOrNull { t - it.first >= 180_000L } ?: return 0 to 0.0
        if (t - ref.first > 240_000L || atr == null || atr <= 0) return 0 to 0.0   // hueco en los datos: sin opinión
        val f = (x - ref.second) / atr
        return (if (abs(f) >= 0.15) kotlin.math.sign(f).toInt() else 0) to abs(f)
    }
    /** Pseudo-observaciones que agrega la tendencia de 3 min a una jugada en "aprender operando" (a favor / en contra). */
    private fun tendPeso(d: Int): Pair<Double, Double> { if (tendDir == 0) return 0.0 to 0.0
        val k = 4.0 * min(1.0, tendFuerza / 0.5); return if (d == tendDir) k to 0.0 else 0.0 to k }
    val hist = ArrayDeque<Punto>()
    fun histEn(t: Long): Punto? { var best: Punto? = null; var bd = Long.MAX_VALUE
        synchronized(hist) { for (p in hist) { val d = abs(p.t - t); if (d < bd) { bd = d; best = p } } }
        return if (bd <= max(10_000L, vela * 1500L)) best else null }
    fun emaRapida() = eF.v
    fun emaMedia() = eM.v
    fun velaActual() = vela
    fun marcoMedio() = medio.seg
    fun logitDe(h: Int) = logit[h]

    init { setVela(15) }

    // ---------------- vela y activo ----------------
    /** La vela solo cambia si el valor nuevo se mantiene 20 s; las velas nuevas se rearman con los precios ya leídos. */
    fun setVela(seg: Int, t: Long = 0L) {
        val s = when { seg <= 5 -> 5; seg <= 10 -> 10; seg <= 15 -> 15; seg <= 30 -> 30; else -> 60 }
        if (s == vela && micro.seg == s) { velaCand = 0; return }
        if (t > 0L && micro.v.isNotEmpty()) {
            if (s != velaCand) { velaCand = s; velaCandT = t; return }
            if (t - velaCandT < 20_000L) return
            reinicios++
        }
        velaCand = 0; vela = s
        reconstruir()
    }
    private fun reconstruir() {
        val s = vela
        micro = Serie(s); medio = Serie(max(30, s * 4)); macro = Serie(max(120, s * 16))
        eF.tau = max(20.0, s * 4.0); eM.tau = max(100.0, s * 20.0); eS.tau = min(900.0, max(300.0, s * 60.0))
        eF.v = null; eM.v = null; eS.v = null; zonas = emptyList(); ind.reset()
        for ((tt, xx) in ticks) { eF.up(tt, xx); eM.up(tt, xx); eS.up(tt, xx); micro.up(tt, xx)?.let { ind.up(it.o, it.h, it.l, it.c) }
            if (medio.up(tt, xx) != null) actualizarZonas(); macro.up(tt, xx) }
    }

    /** Cambia de activo: la memoria se conserva; las velas del activo anterior quedan en cache 10 min. */
    fun setActivo(a: String, t: Long) {
        cierres.clear(); tendDir = 0; tendFuerza = 0.0
        val n = MemoriaV7.limpio(a)
        if (n == activo) return
        if (activo != MemoriaV7.GENERAL && ticks.isNotEmpty()) { cache[activo] = ticks.toList(); while (cache.size > 6) cache.remove(cache.keys.first()) }
        activo = n
        sondeoPendiente = true
        ticks.clear(); sombras.clear(); muestras.clear(); sims.clear(); synchronized(hist) { hist.clear() }
        regimen = "calentando"; regAnterior = ""; velasDesdeCambio = 99
        val c = cache[n]
        if (c != null && c.isNotEmpty() && t - c.last().first < 600_000L) ticks.addAll(c)
        reconstruir()
    }

    fun reset() { val a = activo; activo = "\u0000"; cache.remove(a); setActivo(a, 0L) }

    // ---------------- persistencia ----------------
    fun ticksJson(): String { val a = JSONArray(); for ((t, x) in ticks.toList().takeLast(1500)) a.put(JSONArray().put(t).put(x)); return JSONObject().put("activo", activo).put("vela", vela).put("ticks", a).toString() }
    fun restaurarTicks(js: String?, now: Long): Int {
        if (js.isNullOrBlank()) return 0
        return try { val o = JSONObject(js); val a = o.getJSONArray("ticks"); val l = ArrayList<Pair<Long, Double>>()
            for (i in 0 until a.length()) { val p = a.getJSONArray(i); val x = p.getDouble(1); if (x.isFinite()) l.add(p.getLong(0) to x) }
            if (l.isEmpty() || now - l.last().first > 600_000L) return 0
            cache[MemoriaV7.limpio(o.optString("activo"))] = l; l.size } catch (e: Exception) { 0 }
    }

    fun modeloJson(): String {
        val o = JSONObject().put("version", 7).put("calB", calB.toJson()).put("calL", calL.toJson()).put("selector", selector.toJson())
            .put("riesgo", riesgo.toJson()).put("perdidas", perdidas.toJson()).put("sar", sar.toJson()).put("brujula", brujula.toJson()).put("consejo", consejo.toJson()).put("contexto", contexto.toJson()).put("horizontes", horizontes.toJson()).put("v81", v81.toJson())
        val lg = JSONObject(); for ((h, m) in logit) lg.put(h.toString(), m.toJson()); o.put("logit", lg)
        return o.toString()
    }
    fun cargarModelo(js: String?): String {
        if (js.isNullOrBlank()) return "modelo nuevo"
        return try { val o = JSONObject(js)
            o.optJSONObject("calB")?.let { calB.fromJson(it) }; o.optJSONObject("calL")?.let { calL.fromJson(it) }
            o.optJSONObject("selector")?.let { selector.fromJson(it) }; o.optJSONObject("riesgo")?.let { riesgo.fromJson(it) }
            o.optJSONObject("perdidas")?.let { perdidas.fromJson(it) }
            o.optJSONObject("sar")?.let { try { sar.fromJson(it) } catch (e: Exception) { } }
            o.optJSONObject("brujula")?.let { try { brujula.fromJson(it) } catch (e: Exception) { } }
            o.optJSONObject("consejo")?.let { try { consejo.fromJson(it) } catch (e: Exception) { } }
            o.optJSONObject("contexto")?.let { try { contexto.fromJson(it) } catch (e: Exception) { } }
            o.optJSONObject("v81")?.let { try { v81.fromJson(it) } catch (e: Exception) { } }
            o.optJSONObject("horizontes")?.let { try { horizontes.fromJson(it) } catch (e: Exception) { } }
            val lg = o.optJSONObject("logit"); var k = 0
            if (lg != null) { val it = lg.keys(); while (it.hasNext()) { val h = it.next(); val m = ModeloLogistico(DIM); m.fromJson(lg.getJSONObject(h)); if (m.n > 0) { logit[h.toInt()] = m; k++ } } }
            "modelo cargado ($k modelos logísticos, ${selector.nombre(selector.campeon)} campeón)" } catch (e: Exception) { "modelo ilegible, se empieza de cero: ${e.message}" }
    }

    // ---------------- lectura ----------------
    private fun erVentana(): Int = (vela * 20).coerceIn(100, 300)
    private fun erDe(seg: Int): Double {
        if (ticks.size < 3) return 0.0
        val last = ticks.last(); val t0 = last.first - seg * 1000L
        var i = ticks.size - 1; while (i > 0 && ticks[i - 1].first >= t0) i--
        if (last.first - ticks[i].first < seg * 800L) return 0.0
        var path = 0.0; for (j in i + 1 until ticks.size) path += abs(ticks[j].second - ticks[j - 1].second)
        return if (path > 0) abs(last.second - ticks[i].second) / path else 0.0
    }
    private fun rangoUltimos(seg: Int): Double {
        val t0 = ticks.last().first - seg * 1000L; var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        for (k in ticks.indices.reversed()) { val p = ticks[k]; if (p.first < t0) break; lo = min(lo, p.second); hi = max(hi, p.second) }
        return hi - lo
    }
    private fun actualizarZonas() {
        val v = medio.v; val atr = medio.atr() ?: return; if (v.size < 6) return
        val z = ArrayList<Zona>(); val tmin = v.last().t - max(30, medio.seg * 90) * 1000L
        for (i in 2 until v.size - 2) {
            if (v[i].t < tmin) continue
            val esR = v[i].h >= v[i - 1].h && v[i].h >= v[i - 2].h && v[i].h >= v[i + 1].h && v[i].h >= v[i + 2].h
            val esS = v[i].l <= v[i - 1].l && v[i].l <= v[i - 2].l && v[i].l <= v[i + 1].l && v[i].l <= v[i + 2].l
            for ((ok, p, tipo) in listOf(Triple(esR, v[i].h, "R"), Triple(esS, v[i].l, "S"))) {
                if (!ok) continue
                val f = z.find { abs(it.p - p) < 0.4 * atr }
                if (f != null) { f.p = (f.p * f.f + p) / (f.f + 1); f.f++; f.t = max(f.t, v[i].t) } else z.add(Zona(p, 1, v[i].t, tipo))
            }
        }
        zonas = z.sortedWith(compareByDescending<Zona> { it.f }.thenByDescending { it.t }).take(8)
    }
    fun zonaCercana(x: Double): Pair<Zona, Double>? { val atr = medio.atr() ?: return null; val z = zonas.minByOrNull { abs(x - it.p) } ?: return null; return z to (x - z.p) / atr }

    /** Precio en el instante t (último precio leído en ≤ t, con hasta 3 s de antigüedad). */
    fun precioEn(t: Long): Double? {
        if (ticks.isEmpty() || t > ticks.last().first + 3_000L) return null
        var lo = 0; var hi = ticks.size - 1; var r = -1
        while (lo <= hi) { val m = (lo + hi) / 2; if (ticks[m].first <= t) { r = m; lo = m + 1 } else hi = m - 1 }
        if (r < 0) return null
        return if (t - ticks[r].first <= 3_000L) ticks[r].second else null
    }
    fun regimenEn(t: Long): String? = histEn(t)?.reg

    // ---------------- etiquetado al vencer ----------------
    private fun resolver(t: Long, x: Double, latMs: Long, payout: Double) {
        for (s in sombras) {
            if (s.done) continue
            if (s.ent == null && t >= s.t + latMs) s.ent = x
            val e = s.ent
            if (e != null && t >= s.t + latMs + s.h * 1000L) { s.done = true
                if (x != e) { val g = sign(x - e).toInt() == s.dir
                    memoria.registrar(MemoriaV7.Fuente.SOMBRA, s.activo, s.estr, s.reg, s.vela, s.h, g, s.peso, t)
                    rapAprender(s.activo, s.estr, s.vela, s.h, g, s.peso, t) } }
        }
        sombras.removeAll { it.done }
        if (sombras.size > 12000) sombras.subList(0, sombras.size - 12000).clear()
        for (m in muestras) {
            if (m.done) continue
            if (m.ent == null && t >= m.t + latMs) m.ent = x
            val e = m.ent
            if (e != null && t >= m.t + latMs + m.h * 1000L) { m.done = true
                if (x != e) logit.getOrPut(m.h) { ModeloLogistico(DIM) }.aprender(m.x, if (x > e) 1 else 0, m.peso) }
        }
        muestras.removeAll { it.done }
        if (muestras.size > 3000) muestras.subList(0, muestras.size - 3000).clear()
        for (s in sims) {
            if (s.done) continue
            if (s.ent == null && t >= s.tEnt) s.ent = x
            val e = s.ent
            if (e != null && t >= s.tEnt + s.d.vencS * 1000L) { s.done = true
                if (x == e) continue                                           // empate: no cuenta
                val gano = sign(x - e).toInt() == s.d.dir
                selector.registrar(s.modelo, gano, payout)
                (if (s.modelo == "bayes") calB else calL).registrar(s.d.pModelo, gano)
                if (s.d.estrategia.isNotEmpty()) memoria.registrar(MemoriaV7.Fuente.SIM, s.d.activo, s.d.estrategia, s.d.regimen, s.d.vela, s.d.vencS, gano, 1.0, t)
                if (!gano && s.modelo == selector.campeon) perdidas.perdida(AnalisisPerdidas.Op(s.id, "simulada", s.d.activo, s.d.estrategia, s.d.regimen, s.d.dir, s.d.vencS,
                    s.d.t, s.d.x, s.tEnt, e, s.d.atr, s.d.nivel))
            }
        }
        sims.removeAll { it.done }
        selector.revisar(cfg.campeonAuto, 1 / (1 + payout))
    }

    /** Cada precio leído (solo con lectura de calidad suficiente). Devuelve una decisión al cerrar la vela del gráfico. */
    fun tick(t: Long, x: Double, velaSeg: Int, vencS: Int, payout: Double, latMs: Long = 1_500L, calidad: Double = 1.0): Decision? {
        if (velaSeg > 0) setVela(velaSeg, t)
        if (ticks.isNotEmpty() && t <= ticks.last().first) return null
        if (ticks.isNotEmpty() && t - ticks.last().first > cfg.huecoMaxMs) ultimoHueco = t
        // V7.19: primer precio de la sesión, o más de 5 min sin leer precio → sondeo antes de operar
        if (sondeoPendiente || (ticks.isNotEmpty() && t - ticks.last().first > 300_000L)) { sondeoPendiente = false; iniciarSondeo(t) }
        ticks.addLast(t to x); while (ticks.isNotEmpty() && ticks.first().first < t - 1_000_000L) ticks.removeFirst()
        eF.up(t, x); eM.up(t, x); eS.up(t, x)
        val c = micro.up(t, x); val cm = medio.up(t, x); macro.up(t, x)
        if (cm != null) actualizarZonas()
        if (c != null) ind.up(c.o, c.h, c.l, c.c)
        resolver(t, x, latMs, payout)
        try { sar.tick(t, x, latMs, payout) } catch (e: Exception) { }
        try { brujula.tick(t, x, latMs) { precioAntes(it) } } catch (e: Exception) { }
        try { vigilarCambio(t) } catch (e: Exception) { }
        try { consejo.tick(t, x, latMs, { precioAntes(it) }, brujula) } catch (e: Exception) { }
        try { contexto.hz = vencS; contexto.tick(t, x, latMs) { precioAntes(it) } } catch (e: Exception) { }
        try { if (t - ultimoPickT < 15_000L) horizontes.anotar(t, ultimoPickDir); horizontes.tick(t, x, latMs) } catch (e: Exception) { }
        ultPayout = payout
        if (cfg.reanudarSolo && riesgo.parado.isNotEmpty() && t - riesgo.paradoT >= 10 * 60_000L) try {
            val pl = brujula.pers.leer(t)
            if (pl.lider != 0 && maxOf(pl.wS, pl.wC) >= 0.60 && pl.n >= brujula.pers.nMin) {
                riesgo.reanudarAuto(t, String.format(Locale.US, "reanudó solo: %s acierta %.0f %% en fantasma", brujula.pers.nombre(pl.lider), maxOf(pl.wS, pl.wC) * 100))
                pnlBase = riesgo.pnl   // vuelve con arranque cuidadoso
            }
        } catch (e: Exception) { }
        if (c == null) { val dp = try { pendienteV81(t, x, calidad) ?: giroEntreVelas(t, x, vencS, calidad) } catch (e: Exception) { null }; if (dp != null) ultima = dp; return dp }
        val d0 = evaluarVela(t, x, c, vencS, payout, latMs, calidad)
        val d = try { entradaV81(t, x, d0, calidad) } catch (e: Exception) { d0 }
        ultima = d
        return d
    }

    // ---------------- V8.1 · dirección y momento de entrada ----------------
    val v81 = EntradasV81()
    /** ¿Se puede abrir una operación ahora? (las mismas puertas de seguridad que usa la decisión normal) */
    private fun puedeEntrar(t: Long, calidad: Double): Boolean =
        regimen != "calentando" && !(cfg.sondeo && t < sondeoHasta) && calidad >= 0.8 && t >= frenoHasta &&
            !(cfg.proteccionLectura && t - ultimoHueco < cfg.reposoTrasHuecoMs) && vivas.isEmpty() &&
            riesgo.bloqueo(t, ultPayout, regimen, velasDesdeCambio) == null
    private fun flecha(d: Int) = if (d > 0) "▲ SUBE" else "▼ BAJA"
    private fun textoEspera(p: Decision, t: Long, x: Double): String {
        val mv = if (v81.pendAtr > 0) (x - v81.pendX) * p.dir / v81.pendAtr else 0.0
        return String.format(Locale.US, "⏳ Retroceso: %s %s espera que el precio vuelva %.1f ATR en contra (va %+.1f) · quedan %d s",
            nombre(p.estrategia), flecha(p.dir), v81.retrocesoATR, mv, max(0L, (v81.pendT + v81.retrocesoMaxS * 1000L - t) / 1000))
    }
    /** V8.2.1 · ATR del giro: el de la vela del gráfico (15 s, el que muestra la burbuja), como en la prueba de 88 h
     *  (≈ 0,38). Antes usaba el de 1 min (≈ 0,85) y el extremo pedía más del doble de movimiento: casi nunca entraba. */
    private fun atrGiro(): Double = micro.atr()?.takeIf { it > 0 } ?: (atrMedio * sqrt(vela / medio.seg.toDouble()))
    private fun giroV81(t: Long, x: Double, vencS: Int, atrIgnorado: Double, b30: Double?, calidad: Double): Decision? {
        if (b30 == null) return null
        val atr = atrGiro(); if (atr <= 0) return null
        if (sar.estado == SupervisorSAR.Estado.ROJO) return null   // respeta la pausa roja del supervisor (deterioro)
        val raw = (x - b30) / atr
        if (abs(raw) < v81.giroATR || t - v81.ultGiroT < v81.giroSepS * 1000L || !puedeEntrar(t, calidad)) return null
        val dir = if (raw > 0) -1 else 1; val m = raw * dir
        // V8.2 · el giro es la excepción a "nunca contra la tendencia de 3 min": un extremo de 2 ATR en 30 s casi siempre
        // deja esa tendencia "clara" y la regla lo bloqueaba. En 88 h de precios el rebote con 3 min de 2–4 ATR a favor
        // del extremo acertó 56,1 % (n 383) y sin tendencia 51,9 % (n 472).
        v81.ultGiroT = t
        return Decision(if (dir > 0) "SUBE" else "BAJA", dir,
            String.format(Locale.US, "🔁 Giro tras extremo: el precio corrió %.1f ATR en 30 s · entro al rebote %s · ", abs(raw), flecha(dir)) + v81.confTexto("giro", m),
            regimen, estrategia = "giro_extremo", p = 0.5, vencS = vencS, t = t, x = x, atr = atr, activo = activo, vela = vela, entrada = "giro", m30 = m)
    }
    /** En cada vela: B (no perseguir), C (giro tras extremo) y A (alterna inmediata / retroceso). */
    private fun entradaV81(t: Long, x: Double, d: Decision, calidad: Double): Decision {
        if (!v81.activo) return d
        val atr = if (d.atr > 0) d.atr else atrMedio
        if (atr <= 0) return d
        val b30 = precioAntes(t - 30_000L)
        // V8.2 · el giro tras extremo es la jugada principal: si hay extremo y se puede entrar, va primero
        if (!esBloqueo(d.razon)) giroV81(t, x, d.vencS, atr, b30, calidad)?.let { if (v81.pendiente != null) v81.cancelar(); if (d.dir != 0 && d.dir != it.dir) v81.noPersegui++; return it }
        v81.pendiente?.let { p ->
            if (esBloqueo(d.razon)) { v81.cancelar(); return d }
            if (t - v81.pendT <= v81.retrocesoMaxS * 1000L) return d.copy(tipo = "ESPERAR", dir = 0, razon = textoEspera(p, t, x))
            v81.cancelar(); v81.sinRetrocesoTiempo++
        }
        if (d.dir != 0 && d.entrada.isEmpty()) {
            val m = if (b30 != null) (x - b30) * d.dir / atr else Double.NaN
            if (!m.isNaN() && m >= v81.noPersigoATR) {
                v81.noPersegui++
                return d.copy(tipo = "ESPERAR", dir = 0, razon = String.format(Locale.US, "🚫 No persigo: el precio ya corrió %.1f ATR a favor de %s en 30 s · %s queda en fantasma",
                    m, flecha(d.dir), nombre(d.estrategia)))
            }
            if (v81.turnoRetroceso()) { v81.esperar(d, t, x, atr); return d.copy(tipo = "ESPERAR", dir = 0, razon = textoEspera(d, t, x)) }
            return d.copy(entrada = "inmediata", m30 = m, razon = d.razon + " · " + v81.confTexto("inmediata", m))
        }
        return d
    }
    /** V8.2 · el extremo también se vigila entre velas (no solo al cierre de la vela de 15 s). */
    private fun giroEntreVelas(t: Long, x: Double, vencS: Int, calidad: Double): Decision? {
        if (!v81.activo || v81.pendiente != null || atrMedio <= 0) return null
        if (ultima?.let { esBloqueo(it.razon) } == true) return null
        if (vencS !in 5..600) return null
        return giroV81(t, x, bucketH(vencS), atrMedio, precioAntes(t - 30_000L), calidad)
    }
    /** Entre velas: si la señal en espera logra su retroceso, entra; si el precio se va o pasa el tiempo, la suelta. */
    private fun pendienteV81(t: Long, x: Double, calidad: Double): Decision? {
        val p = v81.pendiente ?: return null
        val atr = v81.pendAtr; if (atr <= 0) { v81.cancelar(); return null }
        val mv = (x - v81.pendX) * p.dir / atr
        if (t - v81.pendT > v81.retrocesoMaxS * 1000L) { v81.cancelar(); v81.sinRetrocesoTiempo++
            return p.copy(tipo = "ESPERAR", dir = 0, t = t, x = x, razon = "↩️ Pasaron ${v81.retrocesoMaxS} s sin retroceso: ${nombre(p.estrategia)} ${flecha(p.dir)} no entra") }
        if (mv >= v81.huyeATR) { v81.cancelar(); v81.seFueron++
            return p.copy(tipo = "ESPERAR", dir = 0, t = t, x = x, razon = String.format(Locale.US, "↩️ El precio se fue %.1f ATR a favor sin retroceder: %s %s no entra", mv, nombre(p.estrategia), flecha(p.dir))) }
        if (mv > -v81.retrocesoATR) return null
        v81.cancelar()
        if (!puedeEntrar(t, calidad)) return null
        if (tendFuerza >= 0.5 && tendDir != p.dir) return p.copy(tipo = "ESPERAR", dir = 0, t = t, x = x,
            razon = "↩️ Hubo retroceso pero la tendencia de 3 min ya está clara en contra: ${nombre(p.estrategia)} ${flecha(p.dir)} no entra")
        val b30 = precioAntes(t - 30_000L); val m = if (b30 != null) (x - b30) * p.dir / atr else Double.NaN
        return p.copy(t = t, x = x, entrada = "retroceso", m30 = m, esperaMs = t - v81.pendT,
            razon = String.format(Locale.US, "↩️ Entré en el retroceso (%.1f ATR en contra, a los %d s de la señal) · ", -mv, (t - v81.pendT) / 1000) + v81.confTexto("retroceso", m) + " · " + p.razon)
    }

    /** Revisión periódica de pérdidas (se llama desde fuera con el reloj). */
    /** V7.2: acierto aprendido (sombra) de la misma jugada a otro vencimiento, para no culpar al vencimiento sin evidencia. */
    fun aciertoEn(op: AnalisisPerdidas.Op, h: Int): Pair<Double, Double> { val e = memoria.evaluar(op.activo, op.estr, op.reg, vela, bucketH(h), 0.9, cfg.nMin); return e.p to e.nEff }
    fun revisarPerdidas(now: Long, payout: Double): List<AnalisisPerdidas.Informe> = revisarPerdidas0(now, payout).also { l -> for (i in l) if (i.fuente == "real") sar.causas(now, i.causas) }
    private fun revisarPerdidas0(now: Long, payout: Double) = perdidas.revisar(now, { precioEn(it) }, { regimenEn(it) }, { op, h -> aciertoEn(op, h) }, { op ->
        val c = memoria.real[MemoriaV7.clave(op.activo, op.estr, op.reg, vela, op.h)]; val s = memoria.sim[MemoriaV7.clave(op.activo, op.estr, op.reg, vela, op.h)]
        val w = (c?.w ?: 0.0) + (s?.w ?: 0.0); val n = (c?.tot ?: 0.0) + (s?.tot ?: 0.0); if (n > 0) w to n else null }, 1 / (1 + payout))

    internal class Cand(val s: String, val dir: Int, val razon: String, val nivel: Double = Double.NaN)

    private fun evaluarVela(t: Long, x: Double, c15: Vela, vencS: Int, payout: Double, latMs: Long, calidad: Double): Decision {
        val atr = medio.atr() ?: micro.atr()?.let { it * sqrt(medio.seg / vela.toDouble()) }; atrMedio = atr ?: 0.0
        val erN = erDe(erVentana()); val erC = erDe((erVentana() * 0.4).roundToInt())
        er = erN
        val a = eF.v ?: x; val b = eM.v ?: x; val cS = eS.v ?: x
        val dir = if (x > a && a > b) 1 else if (x < a && a < b) -1 else 0
        mtf = intArrayOf(sign(x - a).toInt(), sign(a - b).toInt(), sign(b - cS).toInt())
        vol = "medio"
        if (atr != null && medio.v.size > 20) { val med = medio.v.takeLast(60).map { it.h - it.l }.average()
            vol = if (atr < 0.8 * med) "bajo" else if (atr > 1.25 * med) "alto" else "medio" }
        var reg = "transicion"
        if (atr == null || micro.v.size < 3) reg = "calentando"
        else if (rangoUltimos(max(30, medio.seg)) > 3 * atr) reg = "caos"
        else if (erN >= cfg.erTend && dir != 0 && mtf[2] == dir) reg = if (dir > 0) "tend_alcista" else "tend_bajista"
        else if (erN <= cfg.erRango) reg = if (vol == "bajo") "consolidacion" else "rango"
        // Protección por cambio de régimen: cuenta solo los cambios de FAMILIA (tendencia ▲, tendencia ▼, lateral, caos);
        // pasar de rango a transición o consolidación es el mismo mercado lateral y no frena.
        fun fam(r: String) = when (r) { "tend_alcista" -> "up"; "tend_bajista" -> "down"; "caos" -> "caos"; "calentando" -> ""; else -> "lat" }
        if (fam(reg) != fam(regAnterior) && fam(regAnterior).isNotEmpty() && fam(reg).isNotEmpty()) velasDesdeCambio = 0 else velasDesdeCambio++
        if (reg != "calentando") regAnterior = reg
        regimen = reg
        synchronized(hist) { hist.addLast(Punto(t, reg, a, b, ind.canalH, ind.canalL, ind.ema4, ind.ema8, ind.ema16, bandaMedia, bandaSd)); while (hist.size > 600) hist.removeFirst() }
        // V7.7: el supervisor sigue el mercado en CADA vela (también en pausa): régimen, volatilidad y reloj de la pausa
        try { sar.observar(t, reg, atr ?: 0.0, 1 / (1 + payout)) } catch (e: Exception) { }

        // ---- jugadas en la vela del gráfico ----
        val cands = ArrayList<Cand>(); val v = micro.v
        if (v.size >= 4 && atr != null && reg != "calentando") {
            val prev = v[v.size - 2]; val trend = reg.startsWith("tend")
            if (trend) {
                val pull = sign(prev.c - prev.o).toInt() == -dir; val vuelve = sign(c15.c - c15.o).toInt() == dir
                if (pull && vuelve && abs(x - a) < atr) cands.add(Cand("continuacion", dir, "tendencia con retroceso terminado y vela de ${vela}s a favor"))
                // AGOTAMIENTO: RSI extremo a favor de la tendencia + mecha larga en contra (≥ 50 % del rango de la vela)
                val rango = c15.h - c15.l
                val mechaContra = if (dir > 0) c15.h - max(c15.o, c15.c) else min(c15.o, c15.c) - c15.l
                if (rango > 0 && mechaContra >= 0.5 * rango && ((dir > 0 && ind.rsi >= 72) || (dir < 0 && ind.rsi <= 28)))
                    cands.add(Cand("agotamiento", -dir, "RSI ${ind.rsi.roundToInt()} y mecha de rechazo contra la tendencia"))
            }
            val zc = zonas.minByOrNull { abs(x - it.p) }
            if (zc != null && zc.f >= 2) {
                val dz = (x - zc.p) / atr
                val cruce = (prev.c - zc.p) * (c15.c - zc.p) < 0; val dirR = sign(c15.c - zc.p).toInt()
                val actMed = v.takeLast(20).sumOf { it.act } / min(20, v.size).toDouble()
                if (cruce && c15.act >= actMed && (dir == dirR || erC > 0.3) && reg != "rango" && reg != "consolidacion")
                    cands.add(Cand("ruptura", dirR, "rompe zona ${zc.tipo}${zc.f} con actividad ${c15.act}", zc.p))
                if ((reg == "rango" || reg == "consolidacion") && abs(dz) < 0.25) {
                    val arriba = zc.p >= x
                    val mecha = if (arriba) c15.h - max(c15.o, c15.c) else min(c15.o, c15.c) - c15.l
                    if (mecha > 0.5 * abs(c15.c - c15.o) && mecha > 0.1 * atr) cands.add(Cand("rebote", if (arriba) -1 else 1, "rechazo en ${if (arriba) "resistencia" else "soporte"} ${zc.tipo}${zc.f}", zc.p))
                }
                val pp = v[v.size - 3]
                if ((pp.c - zc.p) * (prev.c - zc.p) < 0 && (prev.c - zc.p) * (c15.c - zc.p) < 0 && abs(prev.c - zc.p) < 0.6 * atr && !trend)
                    cands.add(Cand("falsa", sign(c15.c - zc.p).toInt(), "falsa ruptura de zona ${zc.tipo}${zc.f}", zc.p))
                // RETESTEO: la zona se rompió en las últimas 6 velas, el precio volvió a tocarla y cerró alejándose a favor de la ruptura
                if (v.size >= 8) {
                    val ant = v.subList(v.size - 8, v.size - 2)
                    val rotaArriba = ant.first().c < zc.p && ant.any { it.c > zc.p + 0.2 * atr }
                    val rotaAbajo = ant.first().c > zc.p && ant.any { it.c < zc.p - 0.2 * atr }
                    if (rotaArriba && c15.l <= zc.p + 0.2 * atr && c15.c > zc.p && c15.c > c15.o) cands.add(Cand("retesteo", 1, "retesteo de zona rota ${zc.tipo}${zc.f} y rebote al alza", zc.p))
                    if (rotaAbajo && c15.h >= zc.p - 0.2 * atr && c15.c < zc.p && c15.c < c15.o) cands.add(Cand("retesteo", -1, "retesteo de zona rota ${zc.tipo}${zc.f} y rebote a la baja", zc.p))
                }
            }
            // V7.6 · CRUCE EMA 4/8/16: la rápida (4) cruza a la media (8) y a la lenta (16) y las tres quedan alineadas.
            if (cfg.cruceEma && ind.cruce != 0 && reg != "caos")
                cands.add(Cand("cruce_ema", ind.cruce, if (ind.cruce > 0) "cruce de EMAs 4/8/16 al alza (4 > 8 > 16)" else "cruce de EMAs 4/8/16 a la baja (4 < 8 < 16)", ind.ema16))
            // V7.5 · CANAL MM20 (máximos/mínimos): con el precio fuera del canal y el canal inclinado a favor,
            // VENTA si rompe el mínimo reciente o si retesteó el canal por debajo y cerró bajista; COMPRA al revés.
            val cd = canalDir(c15.c); val ca = ind.canalAtras(3); val ex = ind.extremosPrevios(10)
            if (cd != 0 && ca != null && ex != null) {
                val inclinado = if (cd < 0) ind.canalH < ca.first && ind.canalL < ca.second else ind.canalH > ca.first && ind.canalL > ca.second
                if (inclinado) {
                    if (cd < 0 && c15.c < ex.first) cands.add(Cand("canal", -1, "debajo del canal MM20 y rompe el mínimo de 10 velas", ind.canalL))
                    else if (cd > 0 && c15.c > ex.second) cands.add(Cand("canal", 1, "encima del canal MM20 y rompe el máximo de 10 velas", ind.canalH))
                    else if (cd < 0 && c15.h >= ind.canalL - 0.1 * atr && c15.c < c15.o) cands.add(Cand("canal", -1, "retesteo del canal MM20 por debajo y rechazo bajista", ind.canalL))
                    else if (cd > 0 && c15.l <= ind.canalH + 0.1 * atr && c15.c > c15.o) cands.add(Cand("canal", 1, "retesteo del canal MM20 por encima y rechazo alcista", ind.canalH))
                }
            }
            if (c15.c != c15.o && (cfg.aprenderOperando || abs(c15.c - c15.o) >= 0.25 * atr * vela / medio.seg.toDouble()) && reg != "caos")
                cands.add(Cand("ritmo", sign(c15.c - c15.o).toInt(), "vela de ${vela}s con cuerpo a favor"))
            if (v.size >= 21) {
                val ant = v.subList(v.size - 21, v.size - 1)
                val hh = ant.maxOf { it.c }; val ll = ant.minOf { it.c }
                if (c15.c > hh) cands.add(Cand("impulso", 1, "cierra sobre el máximo de 20 velas de ${vela}s", hh))
                else if (c15.c < ll) cands.add(Cand("impulso", -1, "cierra bajo el mínimo de 20 velas de ${vela}s", ll))
            }
            // V7.11 · jugadas de los videos (probadas en las grabaciones del 18–20/11; cada una con su versión al revés)
            if (reg != "caos") cands.addAll(jugadasVideos(v))
        }
        if (cfg.esperaConfirmacion) esperaTrasEstirado(cands, t)

        // ---- aprendizaje en sombra (con peso por solapamiento) y muestra para el modelo logístico ----
        val hOlymp = bucketH(vencS)
        val hsAll = HS.toList().filter { it >= vela || it == hOlymp }
        if (reg != "calentando") for (c0 in cands) for (inv in listOf(false, true)) {
            val s = if (inv) c0.s + "_inv" else c0.s; val d = if (inv) -c0.dir else c0.dir
            for (h in hsAll) {
                val k = "$activo|$s|$h"; val last = ultSombra[k]
                val peso = if (last == null) 1.0 else ((t - last) / (h * 1000.0)).coerceIn(0.05, 1.0)
                ultSombra[k] = t
                sombras.add(Sombra(t, activo, s, reg, vela, d, h, peso))
            }
        }
        val zd = zonaCercana(x)?.second ?: 0.0
        val volRel = if (atr != null && medio.v.size > 20) atr / max(1e-12, medio.v.takeLast(60).map { it.h - it.l }.average()) else 1.0
        val feat = if (atr != null) ind.vector(zd.coerceIn(-3.0, 3.0), erN * (if (dir == 0) sign(x - b) else dir.toDouble()), volRel)?.let { f ->
            DoubleArray(DIM) { i -> if (i < f.size) f[i] else if (REGS_ONEHOT[i - f.size] == reg) 1.0 else 0.0 } } else null
        if (feat != null && reg != "calentando") for (h in hsAll) {
            val last = ultMuestra[h]; val peso = if (last == null) 1.0 else ((t - last) / (h * 1000.0)).coerceIn(0.05, 1.0)
            ultMuestra[h] = t; muestras.add(Muestra(t, feat, h, peso))
        }

        // ---- propuestas de los dos modelos ----
        val be = 1 / (1 + payout)
        val motivosBase = ArrayList<String>()
        val riesgos = ArrayList<String>()
        if (vol == "alto") riesgos.add("volatilidad alta")
        if (velasDesdeCambio < 3) riesgos.add("régimen recién cambiado")
        if (calidad < 0.9) riesgos.add(String.format(Locale.US, "lectura %.0f %%", calidad * 100))
        class Ev(val c: Cand, val s: String, val dir: Int, val e: MemoriaV7.Eval, val pc: Double)
        val evs = ArrayList<Ev>()
        val (td, tf) = tendencia3m(t, x, atr); tendDir = td; tendFuerza = tf
        val canalD = if (cfg.canalFiltro && tf >= 0.5) td else 0
        if (canalD != 0) motivosBase.add(String.format(Locale.US, "tendencia de 3 min %s (%.1f ATR): solo %s", if (canalD > 0) "al alza" else "a la baja", tf, if (canalD > 0) "compras" else "ventas"))
        if (reg != "calentando") for (c0 in cands) for (inv in listOf(false, true)) {
            val s = if (inv) c0.s + "_inv" else c0.s; val d = if (inv) -c0.dir else c0.dir
            val e = memoria.evaluar(activo, s, reg, vela, hOlymp, payout, cfg.nMin)
            if (canalD != 0 && d != canalD) continue      // V7.10: nunca contra la tendencia clara de 3 min (sí se aprende en sombra)
            evs.add(Ev(c0, s, d, e, calB.calibrar(e.p)))
        }
        fun pasaBayes(it: Ev): Boolean {
            if (it.e.nEff < cfg.nMin || it.e.conf < cfg.confMin || it.pc < be + cfg.margen || it.pc * payout - (1 - it.pc) <= 0) return false
            if (it.s.endsWith("_inv") && (it.e.propia + it.e.transferida < 100 || it.e.conf < max(cfg.confMin, 0.85))) return false
            // evidencia de resultados (simulados + reales): si con ≥ 20 el máximo plausible (Wilson) queda bajo el equilibrio, no
            val res = MemoriaV7.Celda((it.e.sim?.w ?: 0.0) + (it.e.real?.w ?: 0.0), (it.e.sim?.l ?: 0.0) + (it.e.real?.l ?: 0.0))
            if (res.tot >= 20) { val wi = memoria.wilson(res); if (wi != null && wi.second < be) return false }
            return true
        }
        val okB = evs.filter { pasaBayes(it) }.sortedByDescending { it.pc }
        fun decB(it: Ev, tipo: String, exp: Boolean = false): Decision {
            val pc = it.pc; val ev = pc * payout - (1 - pc)
            val mot = ArrayList(motivosBase); mot.add(it.c.razon)
            mot.add(String.format(Locale.US, "%s en %s: %.1f %% aprendido (%.0f propias + %.0f de otros activos)", nombre(it.s), REG[reg] ?: reg, it.e.p * 100, it.e.propia, it.e.transferida))
            it.e.real?.takeIf { it.tot > 0 }?.let { r -> mot.add(String.format(Locale.US, "real verificado: %.0f/%.0f", r.w, r.tot)) }
            return Decision(tipo, it.dir, String.format(Locale.US, "%s%s · %s · %.1f %% calibrado vs equilibrio %.1f %%", if (exp) "🎓 Explorando: " else "", nombre(it.s), it.c.razon, pc * 100, be * 100),
                reg, it.s, MemoriaV7.clave(activo, it.s, reg, vela, hOlymp), pc, it.e.conf, hOlymp, t, it.e.p, ev, "bayes", mot, riesgos, x, atr ?: 0.0, it.c.nivel, activo, vela, it.e.nEff, exp)
        }
        // Logístico
        var decL: Decision? = null
        val ml = logit[hOlymp]
        if (feat != null && ml != null && ml.n >= cfg.nMinLogit && reg != "caos" && reg != "calentando") {
            val pu = ml.p(feat); val d = if (pu >= 0.5) 1 else -1; val pm = max(pu, 1 - pu); val pc = calL.calibrar(pm)
            if (pc >= be + cfg.margen && pc * payout - (1 - pc) > 0) {
                val top = IndicadoresV7.NOMBRES.indices.sortedByDescending { abs(ml.w[it] * feat[it]) }.take(3).joinToString { IndicadoresV7.NOMBRES[it] }
                decL = Decision(if (d > 0) "SUBE" else "BAJA", d, String.format(Locale.US, "Modelo logístico · %.1f %% calibrado vs equilibrio %.1f %% · pesan: %s", pc * 100, be * 100, top),
                    reg, "logistico", MemoriaV7.clave(activo, "logistico", reg, vela, hOlymp), pc, 0.0, hOlymp, t, pm, pc * payout - (1 - pc), "logistico",
                    listOf("indicadores que más pesan: $top", String.format(Locale.US, "acierto prequencial del modelo %.1f %% en %.0f", ml.acierto() * 100, ml.nEval)), riesgos, x, atr ?: 0.0, Double.NaN, activo, vela, ml.n)
            }
        }
        val decBay = okB.firstOrNull()?.let { decB(it, if (it.dir > 0) "SUBE" else "BAJA") }

        // ---- simulación: cada modelo opera virtualmente (una a la vez por modelo, separación de 1 vela) ----
        if (cfg.simular && reg != "caos" && payout >= riesgo.cfg.payoutMin) {
            for ((mod, dd) in listOf("bayes" to decBay, "logistico" to decL)) {
                if (dd == null || sims.any { it.modelo == mod }) continue
                sims.add(Sim(simId++, mod, dd, t + latMs))
            }
        }

        fun esperar(r: String, tipo: String = "ESPERAR") = Decision(tipo, 0, r, reg, t = t, vencS = hOlymp, riesgos = riesgos, x = x, atr = atr ?: 0.0, activo = activo, vela = vela)
        val propuesta = if (selector.campeon == "logistico") decL else decBay
        val bloqueo = riesgo.bloqueo(t, payout, reg, velasDesdeCambio)
        val base0 = when {
            reg == "calentando" -> esperar("Leyendo las primeras velas de ${vela}s: ${min(micro.v.size, 3)}/3")
            cfg.sondeo && t < sondeoHasta -> esperar("🔎 Sondeando el mercado antes de operar: ${(sondeoHasta - t + 999) / 1000} s · " + brujula.sondeoTxt(t) { precioAntes(it) }, "NO OPERAR")
            calidad < 0.8 -> esperar(String.format(Locale.US, "Lectura dudosa (%.0f %%): no opero", calidad * 100), "NO OPERAR")
            t < frenoHasta -> esperar(String.format(Locale.US, "🛑 Freno de sesión: perdí %.1f u desde la última referencia · sigo aprendiendo en fantasma y retomo en %d s", cfg.frenoSesionU, (frenoHasta - t + 999) / 1000), "NO OPERAR")
            cfg.proteccionLectura && t - ultimoHueco < cfg.reposoTrasHuecoMs -> esperar("📵 Hubo un hueco en la lectura del precio: espero unos segundos de precio continuo antes de operar", "NO OPERAR")
            vencS !in 5..600 -> esperar("No leo el vencimiento de Olymp", "NO OPERAR")
            bloqueo != null -> esperar("🛡 $bloqueo", "NO OPERAR")
            propuesta != null -> propuesta
            !cfg.sinExploracion && (cfg.explorar || cfg.aprenderOperando) && evs.isNotEmpty() -> {
                // Thompson con memoria (tope de 60 observaciones) + sesión ×1. La memoria incluye lo REAL de todo el historial.
                // Descarta lo que ya demostró perder: en memoria (≥ 30, 2 puntos bajo el equilibrio) o en la sesión (≥ 4 con < 35 %).
                val forzar = cfg.aprenderOperando && t - max(ultEntradaT, ultExploracion) > cfg.maxSinOperarS * 1000L
                fun ses(it: Ev) = sesion[skey(activo, it.s, hOlymp)]
                val viables0 = evs.filter { e -> val sc = ses(e)
                    !(e.e.propia >= 30 && e.e.p < be - 0.02) && !(sc != null && sc.tot >= 4 && sc.w / sc.tot < 0.35) }
                // V7.17/V7.18 · BRÚJULA + MAPA EN VIVO: entre las jugadas posibles se eligen las que van con el mercado; las que van claramente
                // en contra quedan en fantasma (se mide la mejor de ellas, como mucho una por minuto, para que la brújula aprenda).
                val viables = if (!cfg.brujula) viables0 else {
                    val lec = mapOf(1 to brujula.leer(t, 1, { precioAntes(it) }, hOlymp), -1 to brujula.leer(t, -1, { precioAntes(it) }, hOlymp))
                    val contra = viables0.filter { e -> lec[e.dir]?.let { brujula.frena(it) } == true }
                    if (contra.isNotEmpty() && t - ultFrenoBz >= 60_000L) { ultFrenoBz = t
                        val m = contra.maxByOrNull { it.e.p }!!; brujula.frenar(t, m.dir, hOlymp, lec[m.dir]!!) }
                    viables0 - contra.toSet() }
                // V7.2: sin endurecer tras pérdidas seguidas (las rachas no predicen el siguiente resultado en el historial)
                val exige = be - 0.02
                // V7.4: a la memoria se suma lo de los ÚLTIMOS MINUTOS (memoria rápida, en sombra: aprende en cada vela sin operar).
                fun rp(e: Ev) = if (cfg.rapida) rapida(e.s, hOlymp, t) else 0.5 to 0.0
                // V7.8: lo REAL verificado pesa aparte (×1,5, tope 40 operaciones), porque la memoria en sombra (cientos de
                // observaciones) lo diluía: Canal decía 54 % con 2/10 reales; Cruce EMA 52 % con 18/30 reales.
                // V7.13: + experiencia real de la misma jugada con otro vencimiento (½) u otra vela (¼)
                fun rv(e: Ev): Pair<Double, Double> { val c = e.e.real; val (tw, tl) = memoria.realTransferido(activo, e.s, reg, vela, hOlymp)
                    val w0 = (c?.w ?: 0.0) + tw; val l0 = (c?.l ?: 0.0) + tl; val tot = w0 + l0; if (tot <= 0) return 0.0 to 0.0
                    val k = if (tot > 40) 40.0 / tot else 1.0; return w0 * k * 1.5 to l0 * k * 1.5 }
                val muestras = viables.map { e -> val sc = ses(e); val n0 = min(60.0, max(4.0, e.e.nEff)); val r = rp(e); val (rw, rl) = rv(e); val (tw, tl) = tendPeso(e.dir)
                    val a = e.e.p * n0 + (sc?.w ?: 0.0) + r.first * r.second + rw + tw + 1; val b = (1 - e.e.p) * n0 + (sc?.l ?: 0.0) + (1 - r.first) * r.second + rl + tl + 1
                    e to betaMuestra(a, b) }
                // V7.4 · REVISIÓN TRAS PÉRDIDAS: tras 2 seguidas ya no se elige por sorteo sino por lo que está ganando AHORA
                // (memoria rápida con ≥ 8 observaciones y sobre el equilibrio); si lo que venía usando cayó, cambia de jugada.
                val revisar = cfg.rapida && rachaSesion <= -cfg.revisarTras
                val enRevision = if (revisar) viables.map { it to rp(it) }.filter { it.second.second >= 8 && it.second.first >= be }.maxByOrNull { it.second.first } else null
                if (revisar) cambioTxt = if (enRevision != null) String.format(Locale.US, "🔄 %d pérdidas seguidas: reviso el mercado → ahora gana %s (%.0f %% en los últimos minutos)", -rachaSesion, nombre(enRevision.first.s), enRevision.second.first * 100)
                    else String.format(Locale.US, "🔄 %d pérdidas seguidas: ninguna jugada va ganando en los últimos minutos, espero una que sí", -rachaSesion)
                val pick = if (revisar) enRevision?.let { it.first to it.second.first } ?: (if (forzar) viables.maxByOrNull { rp(it).first }?.let { it to 1.0 } else null)
                    else if (forzar) viables.maxByOrNull { e -> val sc = ses(e); val r = rp(e); val (rw, rl) = rv(e); val (tw, tl) = tendPeso(e.dir); (e.e.p * 60 + (sc?.w ?: 0.0) + r.first * r.second + rw + tw + 1) / (62 + (sc?.tot ?: 0.0) + r.second + rw + rl + tw + tl) }?.let { it to 1.0 }
                    else muestras.maxByOrNull { it.second }
                val separ = if (cfg.aprenderOperando) 0L else 60_000L
                if (pick != null) { ultimoPickDir = pick.first.dir; ultimoPickT = t }
                when {
                    cfg.exploracionV8 -> run {
                        // V8.0 · exploración con presupuesto: la mejor estimación combinada, sin sorteo ni entradas forzadas
                        val est = viables.map { e -> val sc = ses(e); val r = rp(e); val (rw, rl) = rv(e); val (tw, tl) = tendPeso(e.dir)
                            val a = e.e.p * 60 + (sc?.w ?: 0.0) + r.first * r.second + rw + tw + 1
                            val b = (1 - e.e.p) * 60 + ((sc?.tot ?: 0.0) - (sc?.w ?: 0.0)) + (1 - r.first) * r.second + rl + tl + 1
                            e to a / (a + b) }
                        val mejor = est.maxByOrNull { it.second }
                        val ocioso = t - max(ultEntradaT, ultExploracion)
                        val neta = exploracionNeta(t)
                        if (mejor != null) { ultimoPickDir = mejor.first.dir; ultimoPickT = t }
                        when {
                            mejor == null -> esperar(mejorEspera(evs.map { Triple(it.s, it.e, it.pc) }, be) + " · ninguna jugada viable ahora")
                            neta <= -cfg.presupuestoExplorU -> esperar(String.format(Locale.US, "🧪 Presupuesto de exploración agotado (%.1f u en la última hora): exploro en fantasma hasta recuperar", neta))
                            t - ultExploracion < cfg.explorarSepS * 1000L -> esperar(mejorEspera(evs.map { Triple(it.s, it.e, it.pc) }, be))
                            consejo.ultimaCinta?.let { it.estado == -mejor.first.dir && it.abre } == true ->
                                esperar(String.format(Locale.US, "🧪 %s %s iría contra la cinta que se está abriendo: espero", nombre(mejor.first.s), if (mejor.first.dir > 0) "▲" else "▼"))
                            mejor.second >= be - 0.01 || (ocioso >= cfg.explorarTrasS * 1000L && mejor.second >= cfg.explorarMinOcioso) -> {
                                ultExploracion = t
                                val dd = decB(mejor.first, if (mejor.first.dir > 0) "SUBE" else "BAJA", exp = true)
                                dd.copy(razon = String.format(Locale.US, "🧪 Exploración: %s · estimación %.1f %% (equilibrio %.1f %%)%s · presupuesto %.1f/%.1f u · ",
                                    nombre(mejor.first.s), mejor.second * 100, be * 100, if (mejor.second < be - 0.01) " · llevaba ${ocioso / 60_000} min sin operar" else "",
                                    -neta, cfg.presupuestoExplorU) + mejor.first.c.razon)
                            }
                            else -> esperar(String.format(Locale.US, "Sin ventaja todavía: lo mejor es %s %s con %.1f %% (equilibrio %.1f %%) · a los %d min sin operar pruebo lo mejor si pasa de 50 %%",
                                nombre(mejor.first.s), if (mejor.first.dir > 0) "▲" else "▼", mejor.second * 100, be * 100, cfg.explorarTrasS / 60))
                        }
                    }
                    pick == null -> esperar(mejorEspera(evs.map { Triple(it.s, it.e, it.pc) }, be) + " · todas descartadas por perder")
                    t - ultExploracion < separ -> esperar(mejorEspera(evs.map { Triple(it.s, it.e, it.pc) }, be))
                    !forzar && pick.second < exige -> esperar(String.format(Locale.US, "Aprendiendo: %s no convence ahora (%.0f %% vs %.0f %% pedido)", nombre(pick.first.s), pick.second * 100, exige * 100))
                    cfg.exploracionCriterio && rp(pick.first).let { it.second < 8 || it.first < be } -> rp(pick.first).let { r ->
                        esperar(if (r.second < 8) String.format(Locale.US, "🎓 %s: aún sin suficientes lecturas recientes (%.0f de 8); la pruebo en fantasma", nombre(pick.first.s), r.second)
                                else String.format(Locale.US, "🎓 %s no viene ganando en los últimos minutos (%.0f %% de %.0f, pido %.0f %%): la pruebo en fantasma", nombre(pick.first.s), r.first * 100, r.second, be * 100)) }
                    cfg.exploracionCriterio && consejo.ultimaCinta?.let { it.estado == -pick.first.dir && it.abre } == true ->
                        esperar(String.format(Locale.US, "🎓 %s %s iría contra la cinta que se está abriendo: la pruebo en fantasma", nombre(pick.first.s), if (pick.first.dir > 0) "▲" else "▼"))
                    else -> { ultExploracion = t
                        val dd = decB(pick.first, if (pick.first.dir > 0) "SUBE" else "BAJA", exp = true)
                        val sc = ses(pick.first)
                        dd.copy(razon = (if (forzar) "🎓 Aprender operando (2 min sin operar → la mejor jugada): " else "🎓 Aprender operando: ") + nombre(pick.first.s) + " · " + pick.first.c.razon +
                            String.format(Locale.US, " · memoria %.1f %%%s", pick.first.e.p * 100, if (sc != null && sc.tot > 0) String.format(Locale.US, " · hoy %.0f/%.0f", sc.w, sc.tot) else "") +
                            rp(pick.first).let { r -> if (r.second >= 3) String.format(Locale.US, " · últimos min %.0f %% (%.0f)", r.first * 100, r.second) else "" } +
                            (if (revisar) " · 🔄 revisión tras pérdidas" else "")) }
                }
            }
            evs.isEmpty() -> esperar("Sin jugada válida en esta vela (${REG[reg] ?: reg})")
            else -> esperar(mejorEspera(evs.map { Triple(it.s, it.e, it.pc) }, be))
        }
        // ---- V7.7 · SUPERVISOR ADAPTATIVO DE RACHAS: los límites de RiesgoV7 ya se evaluaron (tienen prioridad);
        // el SAR solo puede NEGAR la propuesta. El vencimiento, la dirección y la estrategia no se tocan. ----
        // ---- V7.25 · PERSIGUE: si se ganó el derecho en fantasma (≥ 55 %), puede proponer la entrada cuando nadie más lo hace ----
        if (base0.dir != 0) { ultimoPickDir = base0.dir; ultimoPickT = t }
        val base = if (base0.dir == 0) { if (bloqueo == null) (try { persigueEntrada(base0, t, x, atr ?: 0.0, reg) } catch (e: Exception) { null } ?: return base0) else return base0 } else base0
        // ---- V7.17 · BRÚJULA: si la entrada va claramente en contra de lo que el mercado viene haciendo, queda en fantasma ----
        val bz0 = if (cfg.brujula) try { brujulaFiltro(base) } catch (e: Exception) { base } else base
        val bz = if (bz0.dir != 0 && cfg.brujula) try { arranqueFiltro(bz0) } catch (e: Exception) { bz0 } else bz0
        // ---- V7.23 · CONSEJO DE AGENTES: en observador solo opina y registra; en activo puede dejarla en fantasma ----
        val cz = if (bz.dir != 0 && consejo.modo != ConsejoV7.APAGADO) try { consejoFiltro(bz) } catch (e: Exception) { bz } else bz
        // ---- V7.30 · CONTEXTO DE ENTRADA: si este contexto viene perdiendo en la sesión, la entrada va a fantasma ----
        val kz = if (cz.dir != 0) try { contextoFiltro(cz, payout) } catch (e: Exception) { cz } else cz
        if (kz.dir == 0 || !sar.cfg.activo) return kz
        return supervisar(kz, feat, payout, reg)
    }

    private fun contextoFiltro(d: Decision, payout: Double): Decision {
        val k = contexto.clave(d.t, d.dir) { precioAntes(it) } ?: return d
        val be = 1.0 / (1.0 + payout)
        if (cfg.contextoFiltro && contexto.malo(k, d.t, be)) { val (p, n) = contexto.acierto(k, d.t)
            return d.copy(tipo = "NO OPERAR", dir = 0, razon = String.format(Locale.US, "🧩 Contexto %s viene perdiendo en la sesión (%.0f %% de %.0f; equilibrio %.0f %%): %s %s queda en fantasma",
                ContextoV7.nombre(k), p * 100, n, be * 100, nombre(d.estrategia), if (d.dir > 0) "▲" else "▼")) }
        synchronized(ctxDe) { ctxDe[d.t] = k; while (ctxDe.size > 50) ctxDe.remove(ctxDe.keys.first()) }
        val (p, n) = contexto.acierto(k, d.t)
        return d.copy(razon = d.razon + (if (n >= 4) String.format(Locale.US, " · 🧩 %s %.0f %%", ContextoV7.nombre(k), p * 100) else ""))
    }

    private var ultPersigue = 0L
    @Volatile private var ultimoHueco = 0L
    fun preciosUltimoMinuto(t: Long): Int { var n = 0; for (i in ticks.indices.reversed()) { if (ticks[i].first < t - 60_000L) break; n++ }; return n }
    private fun persigueEntrada(b: Decision, t: Long, x: Double, atr: Double, reg: String): Decision? {
        if (t < frenoHasta || !consejo.persigueListo(t) || t - ultPersigue < 40_000L) return null
        val v = consejo.votos(t, { precioAntes(it) }, brujula)
        val dir = v.getOrNull(ConsejoV7.PERSIGUE) ?: 0
        if (dir == 0) return null
        ultPersigue = t
        val (pp, nn) = consejo.persigueAcierto(t)
        return Decision(if (dir > 0) "SUBE" else "BAJA", dir, String.format(Locale.US, "🏃 Persigue %s: empujón a favor de la cinta · acierta %.0f %% en fantasma (%.0f lecturas)", if (dir > 0) "▲ SUBE" else "▼ BAJA", pp * 100, nn),
            reg, "persigue", "", pp, 0.0, b.vencS, t, pp, 0.0, "persigue", listOf("Persigue habilitado por su acierto en fantasma"), b.riesgos, x, atr, Double.NaN, b.activo, b.vela, nn, false)
    }

    // ===================== V7.22 · DETECTOR DE CAMBIO DE MERCADO =====================
    private val ultRes = ArrayDeque<Boolean>()
    private var pnlCambio = 0.0; private var picoCambio = 0.0; private var huboRacha = false
    internal fun detectarCambio(t: Long, gano: Boolean, u: Double) {
        pnlCambio += u; picoCambio = max(picoCambio, pnlCambio)
        ultRes.addLast(gano); while (ultRes.size > 8) ultRes.removeFirst()
        if (ultRes.size >= 5 && ultRes.toList().takeLast(5).count { it } >= 4) huboRacha = true
        if (!cfg.detectorCambio || riesgo.cambioDesde > 0L) return
        val buena = huboRacha || picoCambio >= cfg.colchonU
        val ult4 = ultRes.toList().takeLast(4)
        if (ultCambioT > 0L && t - ultCambioT < cfg.cambioSepS * 1000L) return
        val resultados = buena && picoCambio - pnlCambio >= cfg.cambioDevolU - 0.01 && ult4.size == 4 && ult4.count { it } <= cfg.cambioUlt4Max && ultRes.toList().takeLast(6).count { it } <= 3
        if (!resultados) return
        val pico = brujula.pers.brechaPico(t); val ahora = brujula.pers.brechaVida3(t)
        val ef = brujula.recorrido(t) { precioAntes(it) }?.first ?: 0.0
        val efMax = efRec.filter { it.first >= t - 6 * 60_000L }.maxOfOrNull { abs(it.second) } ?: 0.0
        val seApaga = pico - ahora >= 0.20
        val deLado = efMax >= 0.5 && abs(ef) < 0.25
        val muyMal = ultRes.toList().takeLast(6).let { it.size == 6 && it.count { g -> g } <= 2 }
        if (!(seApaga || deLado || muyMal)) return
        val motivo = String.format(Locale.US, "se agotó la racha (de las últimas 4 ganó %d, devolvió %.2f u desde el máximo)", ult4.count { it }, picoCambio - pnlCambio) +
            (if (seApaga) String.format(Locale.US, " y la ventaja del estilo se cerró de %.0f a %.0f puntos", pico * 100, ahora * 100) else if (deLado) " y el precio pasó a ir de lado" else "")
        riesgo.iniciarCambio(t, motivo); ultCambioT = t
        brujula.pers.reaprender(t)
        picoCambio = pnlCambio; huboRacha = false; ultRes.clear()
    }
    private val efRec = ArrayDeque<Pair<Long, Double>>()
    private var efT = 0L
    /** Cada precio: guarda la eficiencia por minuto y decide cuándo retomar tras un cambio de mercado. */
    internal fun vigilarCambio(t: Long) {
        if (t - efT >= 30_000L) { efT = t; brujula.recorrido(t) { precioAntes(it) }?.let { efRec.addLast(t to it.first); while (efRec.size > 40) efRec.removeFirst() } }
        val d = riesgo.cambioDesde; if (d == 0L) return
        if (!cfg.detectorCambio) { riesgo.terminarCambio(t, "detector apagado"); return }
        val pl = brujula.pers.leer(t)
        val listo = t - d >= riesgo.cfg.cambioMinS * 1000L && pl.lider != 0 && max(pl.wS, pl.wC) >= brujula.umbralArranque
        val tope = t - d >= riesgo.cfg.cambioMaxS * 1000L
        if (listo || tope) {
            riesgo.terminarCambio(t, if (listo) String.format(Locale.US, "personalidad redefinida: %s (Seguidor %.0f %% · Contrario %.0f %%)", brujula.pers.nombre(pl.lider), pl.wS * 100, pl.wC * 100)
                else "pasaron ${riesgo.cfg.cambioMaxS / 60} min sin estilo claro: retoma con arranque cuidadoso")
            pnlBase = riesgo.pnl   // retoma cuidando el capital: hay que volver a armar colchón
        }
    }

    private fun consejoFiltro(d: Decision): Decision {
        consejo.hz = d.vencS
        val ver = consejo.veredicto(d.t, d.dir, { precioAntes(it) }, brujula)
        val v = consejo.veta(ver)
        consejo.anotar(d.t, d.dir, d.vencS, ver, v)
        return if (v) d.copy(tipo = "NO OPERAR", dir = 0, razon = "🏛 El consejo la deja en fantasma: ${nombre(d.estrategia)} ${if (d.dir > 0) "▲ SUBE" else "▼ BAJA"} · " + consejo.texto(ver, d.dir) + " · la sigo midiendo")
        else d.copy(razon = d.razon + " · " + consejo.texto(ver, d.dir))
    }

    /** V7.21 · arranque cuidadoso y "no forzar en MIXTA". */
    private fun arranqueFiltro(d: Decision): Decision {
        val forzada = d.razon.contains("2 min sin operar")
        if (cfg.proteccionLectura && d.razon.contains("Aprender operando")) {
            val n1 = preciosUltimoMinuto(d.t)
            val ef = brujula.recorrido(d.t) { precioAntes(it) }?.first ?: 0.0
            val mot = when {
                n1 < cfg.preciosMinExplorar -> "📵 Aprender operando en pausa: leí solo $n1 precios en el último minuto (pido ${cfg.preciosMinExplorar}); sigo en fantasma"
                ef * d.dir <= -cfg.effContraExplorar -> String.format(Locale.US, "📉 Aprender operando: no %s contra una tendencia clara (eficiencia 5 min %+.2f); sigo en fantasma", if (d.dir > 0) "compro" else "vendo", ef)
                else -> null
            }
            if (mot != null) return d.copy(tipo = "NO OPERAR", dir = 0, razon = mot)
        }
        val l = brujula.leer(d.t, d.dir, { precioAntes(it) }, d.vencS)
        val ok = brujula.confirmadaParaArranque(l, forzada)
        val g = gananciaSesion()
        val motivo = when {
            enArranque() && !ok -> String.format(Locale.US, "🛫 Arranque cuidadoso (sesión %+.2f u, colchón %.1f u): espero una señal que las fantasmas confirmen · %s · exijo %.0f %%",
                g, cfg.colchonU, brujula.pers.texto(d.t).removePrefix("🎭 "), brujula.umbralArranque * 100)
            cfg.noForzarEnMixta && forzada && l.lider == 0 && !ok -> "🎭 Sin estilo definido (MIXTA): no fuerzo la entrada de los 2 min; sigo midiendo en fantasma"
            else -> null
        } ?: return d
        brujula.frenar(d.t, d.dir, d.vencS, l, arranque = true, motivoTxt = motivo)
        return d.copy(tipo = "NO OPERAR", dir = 0, razon = motivo)
    }

    private fun brujulaFiltro(d: Decision): Decision {
        val l = brujula.leer(d.t, d.dir, { precioAntes(it) }, d.vencS)
        if (!brujula.frena(l)) return if (l.puntaje >= 0.3) d.copy(razon = d.razon + " · " + brujula.corto(l) + " a favor") else d
        brujula.frenar(d.t, d.dir, d.vencS, l)
        return d.copy(tipo = "NO OPERAR", dir = 0, razon = "🧭 Brújula: ${nombre(d.estrategia)} ${if (d.dir > 0) "▲ SUBE" else "▼ BAJA"} queda en fantasma (" + brujula.motivo(l) + ") y la sigo midiendo")
    }

    /** Horizontes que consulta el SAR como contexto (no cambian el vencimiento). */
    private val HZ_SAR = intArrayOf(30, 60, 120)
    private fun supervisar(d: Decision, feat: DoubleArray?, payout: Double, reg: String): Decision {
        val e = if (d.estrategia.isNotEmpty() && d.estrategia != "logistico") memoria.evaluar(d.activo, d.estrategia, reg, vela, d.vencS, payout, cfg.nMin) else null
        val wMem = (e?.real?.w ?: 0.0) + (e?.sim?.w ?: 0.0); val nMem = (e?.real?.tot ?: 0.0) + (e?.sim?.tot ?: 0.0)
        val hs = ArrayList<SupervisorSAR.Hz>()
        if (feat != null) for (h in HZ_SAR) { val ml = logit[h] ?: continue
            if (ml.n < cfg.nMinLogit) continue          // evidencia insuficiente: ese horizonte no opina
            hs.add(SupervisorSAR.Hz(h, ml.p(feat), ml.acierto(), ml.nEval, ml.brierMedio())) }
        val v = sar.autorizar(SupervisorSAR.Ctx(d.t, d.activo, d.estrategia, reg, vol, d.dir, d.vencS, d.p, d.conf, payout, d.x,
            wMem, nMem, ind.alineacion(), velasDesdeCambio < 3, if (ind.rsi >= 50) 1 else -1, hs, d.exploracion))
        if (!v.autoriza) return Decision("NO OPERAR", 0, "🛑 SAR: ${v.motivo} · ${nombre(d.estrategia)} ${if (d.dir > 0) "▲" else "▼"} queda como virtual",
            reg, d.estrategia, d.key, d.p, d.conf, d.vencS, d.t, d.pModelo, d.ev, d.modelo, d.motivos + v.texto(), d.riesgos, d.x, d.atr, d.nivel, d.activo, d.vela, d.nEff, d.exploracion,
            v.id, v.pCal, v.estado.name)
        return d.copy(motivos = d.motivos + v.texto(), sarId = v.id, pSar = v.pCal, sarEstado = v.estado.name)
    }

    private fun gammaR(k: Double): Double {
        if (k < 1.0) return gammaR(k + 1.0) * rnd.nextDouble().pow(1.0 / k)
        val d = k - 1.0 / 3.0; val c = 1.0 / sqrt(9.0 * d)
        while (true) { var x: Double; var v: Double
            do { x = rnd.nextGaussian(); v = 1.0 + c * x } while (v <= 0.0)
            v = v * v * v; val u = rnd.nextDouble()
            if (u < 1.0 - 0.0331 * x * x * x * x || ln(u) < 0.5 * x * x + d * (1.0 - v + ln(v))) return d * v }
    }
    private fun betaMuestra(a: Double, b: Double): Double { val x = gammaR(max(0.5, a)); val y = gammaR(max(0.5, b)); return x / (x + y) }

    private fun mejorEspera(l: List<Triple<String, MemoriaV7.Eval, Double>>, be: Double): String {
        val m = l.maxByOrNull { it.third } ?: return "Sin jugada"
        val falta = when { m.second.nEff < cfg.nMin -> String.format(Locale.US, "faltan muestras (%.0f de %.0f)", m.second.nEff, cfg.nMin)
            m.third < be + cfg.margen -> String.format(Locale.US, "%.1f %% no supera el equilibrio %.1f %%", m.third * 100, be * 100)
            else -> String.format(Locale.US, "confianza %.0f %% (mínimo %.0f %%)", m.second.conf * 100, cfg.confMin * 100) }
        return "${nombre(m.first)}: $falta"
    }

    // ---------------- operaciones reales ----------------
    private val vivas = HashMap<Long, Decision>()
    private val vivasEnt = HashMap<Long, Pair<Long, Double>>()
    /** Olymp confirmó que abrió la operación [id]. */
    fun entradaConfirmada(id: Long, t: Long, d: Decision, xEntrada: Double) { riesgo.entrada(t, d.vencS); ultEntradaT = t; vivas[id] = d; vivasEnt[id] = t to xEntrada
        try { v81.confirmada(id, d) } catch (e: Exception) { }
        try { horizontes.anotarReal(t, d.dir, xEntrada) } catch (e: Exception) { }
        if (d.sarId > 0) sar.confirmada(d.sarId) }
    /** V7.3: precio y hora reales de entrada de una operación (después del toque). */
    fun actualizarEntrada(id: Long, t: Long, x: Double) { if (vivas.containsKey(id) && x.isFinite()) vivasEnt[id] = t to x }
    /** El toque no abrió operación: se libera el turno sin contarla. */
    fun operacionFallida(id: Long) { val d = vivas.remove(id); if (d != null) { vivasEnt.remove(id); riesgo.liberar(); if (d.sarId > 0) sar.descartar(d.sarId) } }
    /**
     * Resultado de una operación real. Solo si [verificado] (saldo de Olymp) entra a la memoria REAL y a la calibración;
     * si no se pudo verificar, solo libera el turno y cuenta para el riesgo como pérdida prudente NO (se ignora).
     */
    fun resultadoReal(id: Long, t: Long, gano: Boolean?, verificado: Boolean, xReal: Double, payout: Double, monto: Double = 1.0) {
        val d = vivas.remove(id); val en = vivasEnt.remove(id)
        // El riesgo cuenta también el resultado por precio (si el saldo no se pudo leer): es más prudente que ignorarlo.
        riesgo.resultado(t, gano, monto, payout)
        try { if (gano != null) detectarCambio(t, gano, monto * (if (gano) payout else -1.0)) } catch (e: Exception) { }
        if (d != null && gano != null && d.exploracion) synchronized(explorRes) { explorRes.addLast(t to monto * (if (gano) payout else -1.0)) }
        if (d != null && gano != null) try { contexto.registrarReal(synchronized(ctxDe) { ctxDe.remove(d.t) }, t, gano) } catch (e: Exception) { }
        // V8.0.1 · freno de sesión con cuenta propia (igual que Olymp, sin contar dos veces la misma operación)
        if (cfg.frenoSesionU > 0 && gano != null && frenoIds.add(id)) {
            while (frenoIds.size > 500) frenoIds.remove(frenoIds.first())
            frenoAcum += monto * (if (gano) payout else -1.0); frenoN++; if (verificado) frenoNV++
            if (frenoAcum <= -cfg.frenoSesionU + 1e-9) { frenoHasta = t + cfg.frenoPausaS * 1000L
                riesgo.eventoExterno(t, "freno_sesion", frenoHasta, String.format(Locale.US, "perdió %.2f u en %d operaciones (%d verificadas por saldo): %d min en fantasma aprendiendo y retoma",
                    -frenoAcum, frenoN, frenoNV, cfg.frenoPausaS / 60))
                frenoAcum = 0.0; frenoN = 0; frenoNV = 0 }
        }
        // La memoria de SESIÓN aprende al instante de cada resultado (verificado o por precio); la memoria REAL solo de los verificados.
        if (d != null && gano != null) aprenderSesion(d, gano)
        if (gano != null) try { v81.resultado(id, t, d, gano, verificado, monto * (if (gano) payout else -1.0)) } catch (e: Exception) { }
        if (d != null && d.sarId > 0) try { sar.resultadoReal(d.sarId, t, gano, verificado, payout) } catch (e: Exception) { }
        if (d != null && verificado && gano != null && d.regimen == "escaner") try { alRealEscaner?.invoke(d, gano) } catch (e: Exception) { }
        if (d == null || !verificado || gano == null) return
        if (d.estrategia.isNotEmpty()) memoria.registrar(MemoriaV7.Fuente.REAL, d.activo, d.estrategia, d.regimen, d.vela, d.vencS, gano, 1.0, t)
        (if (d.modelo == "logistico") calL else calB).registrar(d.pModelo, gano)
        if (!gano && en != null) perdidas.perdida(AnalisisPerdidas.Op(id, "real", d.activo, d.estrategia, d.regimen, d.dir, d.vencS, d.t, d.x, en.first, en.second, d.atr, d.nivel).also { it.xReal = xReal })
    }

    /** Mejor vencimiento para el régimen y la vela actuales (por lo aprendido en este activo + general). */
    fun mejorVencimiento(payout: Double): Triple<Int, Double, Int>? {
        var best: Triple<Int, Double, Int>? = null; var bestEv = 0.0
        val estrs = synchronized(memoria) { memoria.sombra.keys.map { MemoriaV7.partes(it)[1] }.toSet() }
        for (h in HS) for (s in estrs) {
            val e = memoria.evaluar(activo, s, regimen, vela, h, payout, cfg.nMin)
            if (e.nEff < cfg.nMin || e.conf < 0.6) continue
            if (e.ev > bestEv) { bestEv = e.ev; best = Triple(h, e.p, e.nEff.roundToInt()) }
        }
        return best
    }
    /**
     * V7.2 · Mejor combinación vela/vencimiento de este activo según lo REAL verificado (todas las estrategias), por el
     * mínimo plausible del acierto (Wilson 95 %). La app lo calcula sola con cada resultado: no hay que cambiar código.
     */
    fun mejorCombinacion(): Triple<String, Double, Int>? {
        val acc = HashMap<String, MemoriaV7.Celda>(); val pref = activo + "|"
        synchronized(memoria) { for ((k, c) in memoria.real) { if (!k.startsWith(pref)) continue; val q = MemoriaV7.partes(k); if (q[2] != MemoriaV7.TODOS) continue
            val s = acc.getOrPut("${q[3]}|${q[4]}") { MemoriaV7.Celda() }; s.w += c.w; s.l += c.l } }
        val best = acc.filter { it.value.tot >= 20 }.maxByOrNull { memoria.wilson(it.value)!!.first } ?: return null
        val q = best.key.split('|'); return Triple("vela ${q[0]} s · vence ${q[1]} s", best.value.w / best.value.tot, best.value.tot.roundToInt())
    }
    /** V8.3: el escáner de señales recibe el resultado real (verificado por saldo) de sus operaciones. */
    @Volatile var alRealEscaner: ((Decision, Boolean) -> Unit)? = null
    fun pendientesSim() = sims.size
    fun totalSombras() = sombras.size
}
