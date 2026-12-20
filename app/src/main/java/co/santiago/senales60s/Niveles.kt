package co.santiago.senales60s

import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * V8.9 · MOTOR DE SOPORTES Y RESISTENCIAS DINÁMICOS (pedido de Santiago, documento «Prompt_Claude_Soportes_Dinamicos»).
 *
 * La línea verde SOP de la pantalla es el mínimo de las últimas 20 velas de 10 s (y la línea de mínimos ascendentes en
 * alcista, solo para dibujar). Este motor la reproduce con sus propias velas de 10 s (del precio, no de la pantalla),
 * añade la resistencia (máximo de 20 velas) y, con cada vela cerrada:
 *  - mide distancia del precio a ambos niveles en ATR, pendiente, edad del nivel, contactos, ancho del canal, impulso y
 *    rechazo; ventanas 6/12/20/30/60 velas; distingue «el nivel bajó porque el precio hizo un mínimo nuevo» de «el nivel
 *    se movió porque el mínimo viejo salió de la ventana»;
 *  - clasifica el estado del nivel más cercano: FORMACION, ESTABLE, ACERCAMIENTO, CONTACTO, RECHAZO, RUPTURA,
 *    FALSA_RUPTURA, DESPLAZAMIENTO; y el régimen (BAJISTA / ALCISTA / LATERAL);
 *  - APRENDE DE CADA VELA (no solo de las operaciones): guarda la situación y, a los 30/60/120 s, anota si el precio
 *    subió y si tocó el nivel CONGELADO en ese momento (no el que se actualiza después). Así mide P(contacto),
 *    P(ruptura), P(rebote) y P(dirección al vencimiento) por régimen × estado × zona.
 *
 * Participa en la decisión SIN inventar porcentajes: solo con evidencia suficiente (≥ [N_MIN] casos en esa situación)
 * y solo para frenar cuando la historia dice claramente que la dirección propuesta pierde (cota superior de Wilson al
 * 95 % por debajo del 50 %). Un contacto nunca se convierte en orden. Sin evidencia → neutral (lo demás decide).
 * El freno arranca OBSERVANDO y se activa solo si lo que habría frenado en vivo gana ≤ 45 % (≥ 25 casos); ya activo,
 * se suspende si lo que frena habría ganado ≥ 55 % (≥ 25 casos).
 */
class Niveles {
    companion object {
        const val VELA_MS = 10_000L
        const val VENT = 20
        const val N_MIN = 120
        const val HUECO_MAX_MS = 75_000L
        val HS = intArrayOf(30, 60, 120)
        val VENTANAS = intArrayOf(6, 12, 20, 30, 60)
        const val CAB = "epoch_ms,id,regimen,estado,zona,dir,venc_s,sop_congelado,res_congelado,sop_dinamico_final,res_dinamico_final,dist_sop_atr,dist_res_atr,canal_atr,contactos,edad_velas,p_dir,n_hist,aporte,entrada,cierre,resultado_hipotetico,toco_nivel_congelado,decision_final"
        fun estadoTxt(e: String) = when (e) {
            "FORMACION" -> "formándose"; "ESTABLE" -> "estable"; "ACERCAMIENTO" -> "acercándose"; "CONTACTO" -> "tocando"
            "RECHAZO" -> "rechazo"; "RUPTURA" -> "ruptura"; "FALSA_RUPTURA" -> "falsa ruptura"; "DESPLAZAMIENTO" -> "nivel moviéndose"; else -> e }
    }

    class Vela(val t: Long, var o: Double, var h: Double, var l: Double, var c: Double)
    /** Foto del nivel en el instante de decisión (se congela con cada señal). */
    data class Foto(
        val t: Long, val x: Double, val atr: Double, val regimen: String, val lado: Char, val estado: String, val zona: Int,
        val sop: Double, val res: Double, val dSop: Double, val dRes: Double, val canal: Double, val contactos: Int,
        val edad: Int, val pendiente: Double, val causa: String, val sop60: Double, val res60: Double
    ) {
        val clave get() = "$regimen|$lado:$estado|$zona"
        fun texto() = String.format(Locale.US, "%s · %s %s a %.1f ATR (%s)", regimen.lowercase(), if (lado == 'S') "soporte" else "resistencia",
            estadoTxt(estado), if (lado == 'S') dSop else dRes, if (causa.isNotEmpty()) causa else "sin cambio")
    }
    /** Conteos por situación: n y subidas a 30/60/120 s, y si tocó el nivel congelado (c) y si lo rompió (r) a 60 s. */
    class Celda { val n = IntArray(3); val up = IntArray(3); var n60 = 0; var toca = 0; var rompe = 0
        fun json() = JSONObject().put("n", n.joinToString(",")).put("u", up.joinToString(",")).put("m", n60).put("c", toca).put("r", rompe)
        companion object { fun de(o: JSONObject) = Celda().also { c ->
            o.optString("n").split(',').mapNotNull { it.toIntOrNull() }.forEachIndexed { i, v -> if (i < 3) c.n[i] = v }
            o.optString("u").split(',').mapNotNull { it.toIntOrNull() }.forEachIndexed { i, v -> if (i < 3) c.up[i] = v }
            c.n60 = o.optInt("m"); c.toca = o.optInt("c"); c.rompe = o.optInt("r") } } }
    class Aporte(val foto: Foto?, val pDir: Double, val n: Int, val veto: String?, val tipo: String)

    private val velas = ArrayList<Vela>()
    private var cur: Vela? = null
    private var ultT = 0L
    val tabla = HashMap<String, Celda>()
    private class Muestra(val t: Long, val x: Double, val clave: String, val lado: Char, val nivel: Double, val atr: Double) { val hecho = BooleanArray(3); var tocó = false; var rompió = false }
    private val muestras = ArrayDeque<Muestra>()
    private val ticks = ArrayDeque<Pair<Long, Double>>()
    var ultFoto: Foto? = null; private set
    // vigilancia y resumen de las señales evaluadas
    class Senal(val id: String, val t: Long, val dir: Int, val vencS: Int, val foto: Foto?, val pDir: Double, val n: Int, val aporte: String, val payout: Double, val dirOrig: Int = dir) {
        var cierre = Double.NaN; var gano: Boolean? = null; var tocó = false; var decision = ""; var resuelta = false; var escrita = false; var x0: Double? = null; var invSombra = false }

    // ───────────── V8.9.1 · INVERSIÓN APRENDIDA ─────────────
    // Para cada relación de la señal con la pendiente del canal (a favor / contra / lateral) y plazo (≤ 40 s / más) guarda
    // los últimos resultados de la dirección ORIGINAL de las señales (operadas o no). Si esa clase pierde de forma clara
    // —tanto que operar al revés gana por encima del punto de equilibrio con 95 % de confianza (≥ 40 casos)—, el bot opera
    // al revés en esa clase. Si deja de perder, vuelve a la dirección original. Nada fijo: lo decide lo medido en vivo.
    val relHist = HashMap<String, ArrayDeque<Boolean>>()
    /** La inversión también arranca OBSERVANDO: en el historial (30-nov → 5-dic) invertir así habría ganado 51,4 % a 60 s
     *  (equilibrio 51,3 %) y 47,5 % a 30 s. Se activa sola cuando sus inversiones en sombra ganan por encima del equilibrio
     *  con 95 % de confianza (≥ 30 casos); ya activa, si sus últimas 30 inversiones reales quedan bajo el equilibrio, vuelve a observar. */
    var inversionGanada = false; private set
    var invSombraN = 0; private set
    var invSombraG = 0; private set
    private val invReales = ArrayDeque<Boolean>()
    var invertidas = 0; private set
    var invertidasG = 0; private set
    private val REL_MAX = 80
    private val REL_MIN = 40
    fun relClase(f: Foto, dir: Int, vencS: Int): String {
        val rel = when { f.regimen == "LATERAL" -> "lateral"; (f.regimen == "BAJISTA") == (dir < 0) -> "a favor"; else -> "contra" }
        return rel + "|" + (if (vencS <= 40) "corto" else "largo") }
    /** ¿Hay que invertir esta señal? Devuelve el motivo, o null. */
    fun invertir(t: Long, dir: Int, vencS: Int, payout: Double): String? {
        if (!activo) return null
        val x = precioEn(t) ?: return null; val f = foto(t, x) ?: return null
        val k = relClase(f, dir, vencS); val h = relHist[k] ?: return null
        if (h.size < REL_MIN) return null
        val g = h.count { it }; val p = g.toDouble() / h.size
        val (_, hi) = wilson(p, h.size)
        val be = 1.0 / (1.0 + payout)
        return if (1 - hi > be) String.format(Locale.US, "↺ invertida: señales %s de la pendiente ganaron solo %d de %d (%.0f %%); al revés ≈ %.0f %%", k.substringBefore('|'), g, h.size, p * 100, (1 - p) * 100) else null
    }
    fun relLinea(): String = relHist.entries.sortedBy { it.key }.joinToString(" · ") { (k, h) -> "${k.replace("|", " ")} ${h.count { it }}/${h.size}" }
    private val senales = ArrayDeque<Senal>()
    val logs = java.util.concurrent.ConcurrentLinkedQueue<String>()
    var activo = true
    /** Estado final de la señal en el ciclo (ejecutada, rechazada y por qué); lo pone el servicio. */
    var estadoDe: ((String) -> String)? = null
    var vetoSuspendido = false; private set
    /** El freno arranca OBSERVANDO: en la prueba con las sesiones guardadas frenar desde el inicio quitó 9 operaciones
     *  de 100 sin mejorar el acierto. Se activa solo cuando lo que habría frenado EN VIVO pierde de verdad. */
    var frenoGanado = false; private set
    var sombra = 0; private set
    var sombraGanarian = 0; private set
    var vetadas = 0; private set
    var vetadasGanarian = 0; private set
    val resumen = HashMap<String, IntArray>()   // clave régimen|estado → [casos, aciertos, racha, rachaMax, netoCent, picoCent, ddMaxCent]
    var aprendidas = 0L; private set

    fun velasListas() = velas.size

    // ───────────── precio ─────────────
    fun tick(t: Long, x: Double) {
        if (!x.isFinite() || x <= 0) return
        if (ultT > 0 && t - ultT > HUECO_MAX_MS) { velas.clear(); cur = null; muestras.clear() }
        if (t < ultT) return
        ultT = t
        ticks.addLast(t to x); while (ticks.isNotEmpty() && t - ticks.first().first > 200_000L) ticks.removeFirst()
        val b = t / VELA_MS * VELA_MS
        val v = cur
        if (v == null || v.t != b) { if (v != null) cerrarVela(v); cur = Vela(b, x, x, x, x) }
        else { v.h = max(v.h, x); v.l = min(v.l, x); v.c = x }
        resolverMuestras(t, x); resolverSenales(t, x)
    }
    /** Siembra con velas de la pantalla ya convertidas a 10–15 s (o,h,l,c) si el motor arranca vacío. */
    fun sembrar(t: Long, hlc: List<DoubleArray>, segVela: Int) {
        if (velas.size >= VENT + 1 || hlc.size < VENT + 1) return
        velas.clear(); val n = hlc.size
        for ((i, a) in hlc.withIndex()) { val c = a[2]; velas.add(Vela(t - (n - i).toLong() * segVela * 1000L, c, a[0], a[1], c)) }
    }
    fun precioEn(t: Long): Double? { var best: Pair<Long, Double>? = null
        for (p in ticks) { if (abs(p.first - t) <= 3_000L && (best == null || abs(p.first - t) < abs(best.first - t))) best = p }
        return best?.second }

    private fun cerrarVela(v: Vela) {
        velas.add(v); while (velas.size > 120) velas.removeAt(0)
        val f = foto(v.t + VELA_MS, v.c) ?: return
        ultFoto = f
        val nivel = if (f.lado == 'S') f.sop else f.res
        muestras.addLast(Muestra(v.t + VELA_MS, v.c, f.clave, f.lado, nivel, f.atr))
        while (muestras.size > 40) muestras.removeFirst()
    }

    private fun atr(n: Int = 14): Double { val k = velas.size; if (k < n + 1) return Double.NaN
        var s = 0.0; for (i in k - n until k) { val a = velas[i]; val p = velas[i - 1].c; s += max(a.h - a.l, max(abs(a.h - p), abs(a.l - p))) }
        return s / n }
    private fun minL(desde: Int, hasta: Int) = (desde until hasta).minOf { velas[it].l }
    private fun maxH(desde: Int, hasta: Int) = (desde until hasta).maxOf { velas[it].h }

    /** Estado del nivel en el instante [t] con precio [x], usando solo velas YA cerradas (nada del futuro). */
    fun foto(t: Long, x: Double): Foto? {
        val k = velas.size; if (k < VENT + 4) return null
        val a = atr(); if (!a.isFinite() || a <= 0) return null
        val sop = minL(k - VENT, k); val res = maxH(k - VENT, k)
        val sopP = minL(k - 1 - VENT, k - 1); val resP = maxH(k - 1 - VENT, k - 1)     // nivel de la vela anterior
        val sop3 = minL(k - 3 - VENT, k - 3); val res3 = maxH(k - 3 - VENT, k - 3)
        val dS = (x - sop) / a; val dR = (res - x) / a; val canal = (res - sop) / a
        // causa del último cambio del soporte/resistencia
        val ult = velas[k - 1]
        val causaS = when { sop < sopP - 1e-9 && ult.l <= sop + 1e-9 -> "mínimo nuevo"; sop > sopP + 1e-9 -> "salió un mínimo viejo"; else -> "" }
        val causaR = when { res > resP + 1e-9 && ult.h >= res - 1e-9 -> "máximo nuevo"; res < resP - 1e-9 -> "salió un máximo viejo"; else -> "" }
        // régimen: pendiente del centro del canal de 20 en las últimas 12 velas, en ATR por vela
        val m20 = (sop + res) / 2
        val mAnt = if (k >= VENT + 12) (minL(k - 12 - VENT, k - 12) + maxH(k - 12 - VENT, k - 12)) / 2 else m20
        val pend = (m20 - mAnt) / a / 12.0
        val regimen = when { pend > 0.06 -> "ALCISTA"; pend < -0.06 -> "BAJISTA"; else -> "LATERAL" }
        val lado = if (dS <= dR) 'S' else 'R'
        val nivel = if (lado == 'S') sop else res; val nivP = if (lado == 'S') sopP else resP; val niv3 = if (lado == 'S') sop3 else res3
        val d = if (lado == 'S') dS else dR
        // edad del nivel (velas sin cambiar) y contactos dentro de la ventana
        var edad = 0; run { for (j in 1..min(30, k - VENT - 1)) { val nj = if (lado == 'S') minL(k - j - VENT, k - j) else maxH(k - j - VENT, k - j); if (abs(nj - nivel) <= 1e-9) edad++ else break } }
        var contactos = 0; for (i in k - VENT until k) { val e = if (lado == 'S') velas[i].l else velas[i].h; if (abs(e - nivel) <= 0.15 * a) contactos++ }
        // distancia de hace 3 velas al mismo nivel
        val x3 = velas[k - 4].c; val d3 = if (lado == 'S') (x3 - nivel) / a else (nivel - x3) / a
        val cierreUlt = ult.c
        val rompioAhora = if (lado == 'S') cierreUlt < nivP - 0.3 * a else cierreUlt > nivP + 0.3 * a
        val rompioAntes = (2..4).any { j -> val idx = k - j; idx > VENT && run { val nb = if (lado == 'S') minL(idx - VENT, idx) else maxH(idx - VENT, idx)
            if (lado == 'S') velas[idx].c < nb - 0.3 * a else velas[idx].c > nb + 0.3 * a } }
        val tocaAhora = if (lado == 'S') ult.l <= nivel + 0.15 * a else ult.h >= nivel - 0.15 * a
        val tocoAntes = (2..4).any { j -> val v = velas[k - j]; if (lado == 'S') v.l <= niv3 + 0.15 * a else v.h >= niv3 - 0.15 * a }
        val estado = when {
            rompioAhora -> "RUPTURA"
            rompioAntes && (if (lado == 'S') x >= niv3 else x <= niv3) -> "FALSA_RUPTURA"
            tocoAntes && d >= 0.5 -> "RECHAZO"
            tocaAhora -> "CONTACTO"
            abs(nivel - niv3) >= 0.3 * a -> "DESPLAZAMIENTO"
            edad < 3 -> "FORMACION"
            d <= 1.5 && d3 - d >= 0.3 -> "ACERCAMIENTO"
            else -> "ESTABLE"
        }
        val zona = when { d <= 0.3 -> 0; d <= 1.0 -> 1; d <= 2.0 -> 2; else -> 3 }
        val k60 = min(60, k); val sop60 = minL(k - k60, k); val res60 = maxH(k - k60, k)
        return Foto(t, x, a, regimen, lado, estado, zona, sop, res, dS, dR, canal, contactos, edad, pend,
            if (lado == 'S') causaS else causaR, sop60, res60)
    }

    // ───────────── aprendizaje de cada vela ─────────────
    private fun resolverMuestras(t: Long, x: Double) {
        for (m in muestras) {
            if (t - m.t <= 60_000L) { if (m.lado == 'S') { if (x <= m.nivel + 0.1 * m.atr) m.tocó = true; if (x < m.nivel - 0.3 * m.atr) m.rompió = true }
                else { if (x >= m.nivel - 0.1 * m.atr) m.tocó = true; if (x > m.nivel + 0.3 * m.atr) m.rompió = true } }
            for ((i, h) in HS.withIndex()) {
                if (m.hecho[i] || t - m.t < h * 1000L) continue
                m.hecho[i] = true
                if (t - m.t > h * 1000L + 4_000L || x == m.x) continue
                val c = tabla.getOrPut(m.clave) { Celda() }
                c.n[i]++; if (x > m.x) c.up[i]++
                if (h == 60) { c.n60++; if (m.tocó) c.toca++; if (m.rompió) c.rompe++ }
                aprendidas++
            }
        }
        while (muestras.isNotEmpty() && muestras.first().hecho.all { it }) muestras.removeFirst()
    }

    /** Probabilidad medida de que la dirección [dir] gane a [vencS] en la situación [f], con su n. */
    fun prob(f: Foto, dir: Int, vencS: Int): Pair<Double, Int> {
        val i = when { vencS <= 40 -> 0; vencS <= 90 -> 1; else -> 2 }
        val c = tabla[f.clave] ?: return 0.5 to 0
        val n = c.n[i]; if (n == 0) return 0.5 to 0
        val pUp = c.up[i].toDouble() / n
        return (if (dir > 0) pUp else 1 - pUp) to n
    }
    private fun wilson(p: Double, n: Int, z: Double = 1.96): Pair<Double, Double> {
        if (n == 0) return 0.0 to 1.0
        val d = 1 + z * z / n; val c = p + z * z / (2 * n); val s = z * sqrt(p * (1 - p) / n + z * z / (4.0 * n * n))
        return (c - s) / d to (c + s) / d
    }

    /** Opinión del motor sobre una señal: se congela el nivel y se registra todo. */
    fun evaluar(id: String, t: Long, x: Double?, dir: Int, vencS: Int, payout: Double, dirOrig: Int = dir, invSombra: Boolean = false): Aporte {
        val f = if (x != null) foto(t, x) else null
        if (f == null) { registrar(id, t, dir, vencS, null, 0.5, 0, "sin datos", payout, dirOrig); return Aporte(null, 0.5, 0, null, "sin datos") }
        val (p, n) = prob(f, dir, vencS)
        val be = 1.0 / (1.0 + payout)
        val (lo, hi) = wilson(p, n)
        val tipo: String; var veto: String? = null
        when {
            n < N_MIN -> tipo = "aprendiendo"
            hi < 0.50 -> { tipo = if (activo && !vetoSuspendido && frenoGanado) "veto" else "en contra (observando)"
                if (tipo == "veto") veto = String.format(Locale.US, "niveles: %s → %s gana %.0f %% en %d casos", f.texto(), if (dir > 0) "SUBE" else "BAJA", p * 100, n) }
            lo > be -> tipo = "a favor"
            else -> tipo = "neutral"
        }
        registrar(id, t, dir, vencS, f, p, n, tipo, payout, dirOrig); if (invSombra) senales.lastOrNull()?.invSombra = true
        return Aporte(f, p, n, veto, tipo)
    }

    private fun registrar(id: String, t: Long, dir: Int, vencS: Int, f: Foto?, p: Double, n: Int, tipo: String, payout: Double, dirOrig: Int = dir) {
        senales.addLast(Senal(id, t, dir, vencS, f, p, n, tipo, payout, dirOrig)); while (senales.size > 60) senales.removeFirst()
    }
    fun decisionFinal(id: String, d: String) { senales.lastOrNull { it.id == id }?.let { if (it.decision.isEmpty() || d.startsWith("ejecutada")) it.decision = d } }

    private fun resolverSenales(t: Long, x: Double) {
        for (s in senales) {
            if (s.resuelta) continue
            val f = s.foto
            if (f != null && t - s.t <= s.vencS * 1000L) { val niv = if (f.lado == 'S') f.sop else f.res
                if ((f.lado == 'S' && x <= niv + 0.1 * f.atr) || (f.lado == 'R' && x >= niv - 0.1 * f.atr)) s.tocó = true }
            if (t - s.t < s.vencS * 1000L) continue
            s.resuelta = true
            val x0 = precioEn(s.t) ?: f?.x
            if (t - s.t > s.vencS * 1000L + 5_000L || x0 == null || x == x0) continue
            s.cierre = x; s.gano = (x - x0) * s.dir > 0; s.x0 = x0
            if (f != null) { val k = relClase(f, s.dirOrig, s.vencS); val h = relHist.getOrPut(k) { ArrayDeque() }
                h.addLast((x - x0) * s.dirOrig > 0); while (h.size > REL_MAX) h.removeFirst() }
            val be = 1.0 / (1.0 + s.payout)
            if (s.invSombra) { invSombraN++; if ((x - x0) * s.dirOrig < 0) invSombraG++
                if (!inversionGanada && invSombraN >= 30 && wilson(invSombraG.toDouble() / invSombraN, invSombraN).first > be) { inversionGanada = true; invReales.clear()
                    logs.add("${t},INVERSION_ACTIVADA,,,,,,,,,,,,,,,,,,,,,,las inversiones en sombra ganaron $invSombraG de $invSombraN: desde ahora opera al revés cuando la clase pierde") } }
            if (s.dir != s.dirOrig) { invertidas++; if (s.gano == true) invertidasG++
                invReales.addLast(s.gano == true); while (invReales.size > 30) invReales.removeFirst()
                if (inversionGanada && invReales.size >= 30 && invReales.count { it } < be * 30) { inversionGanada = false; invSombraN = 0; invSombraG = 0
                    logs.add("${t},INVERSION_SUSPENDIDA,,,,,,,,,,,,,,,,,,,,,,las últimas 30 inversiones reales ganaron ${invReales.count { it }}: vuelve a observar") } }
            if (s.aporte == "en contra (observando)") { sombra++; if (s.gano == true) sombraGanarian++
                if (!frenoGanado && !vetoSuspendido && sombra >= 25 && sombraGanarian * 100 <= sombra * 45) { frenoGanado = true
                    logs.add("${t},FRENO_ACTIVADO,,,,,,,,,,,,,,,,,,,,,,lo que el motor habría frenado perdió: ganaron $sombraGanarian de $sombra; desde ahora frena") } }
            if (s.aporte == "veto") { vetadas++; if (s.gano == true) vetadasGanarian++
                if (!vetoSuspendido && vetadas >= 25 && vetadasGanarian * 100 >= vetadas * 55) { vetoSuspendido = true
                    logs.add("${t},SUSPENDIDO,,,,,,,,,,,,,,,,,,,,,,las señales frenadas por niveles habrían ganado $vetadasGanarian de $vetadas: el motor deja de frenar") } }
            if (f != null) acumular(f.regimen + "|" + f.estado, s.gano == true, s.payout)
        }
        // V8.9.1: la fila se escribe cuando ya terminó la espera del retroceso (≥ 70 s), para que diga si se ejecutó o por qué no
        for (s in senales) if (s.resuelta && !s.escrita && t - s.t >= max(70_000L, s.vencS * 1000L + 5_000L)) { s.escrita = true; escribir(s, s.x0) }
        while (senales.size > 40 && senales.first().resuelta && senales.first().escrita) senales.removeFirst()
    }
    private fun acumular(k: String, gano: Boolean, payout: Double) {
        val r = resumen.getOrPut(k) { IntArray(7) }
        r[0]++; if (gano) { r[1]++; r[2] = 0 } else { r[2]++; r[3] = max(r[3], r[2]) }
        r[4] += if (gano) Math.round(payout * 100).toInt() else -100
        r[5] = max(r[5], r[4]); r[6] = max(r[6], r[5] - r[4])
    }
    private fun escribir(s: Senal, x0: Double?) {
        val f = s.foto; val fin = ultFoto
        fun d(v: Double?) = if (v == null || !v.isFinite()) "" else String.format(Locale.US, "%.4f", v)
        fun d2(v: Double?) = if (v == null || !v.isFinite()) "" else String.format(Locale.US, "%.2f", v)
        logs.add(listOf(s.t, s.id, f?.regimen ?: "", f?.estado ?: "", f?.zona ?: "", s.dir, s.vencS, d(f?.sop), d(f?.res), d(fin?.sop), d(fin?.res),
            d2(f?.dSop), d2(f?.dRes), d2(f?.canal), f?.contactos ?: "", f?.edad ?: "", d2(s.pDir), s.n, s.aporte, d(x0), d(s.cierre),
            when (s.gano) { true -> "ganaría"; false -> "perdería"; null -> "" }, if (s.tocó) 1 else 0, ((try { estadoDe?.invoke(s.id) } catch (e: Exception) { null }) ?: s.decision).replace(',', ';').replace('\n', ' ').take(160)).joinToString(","))
    }

    // ───────────── informe y memoria ─────────────
    fun linea(): String { val f = ultFoto ?: return "📏 Niveles: calentando ${velas.size}/${VENT + 4} velas"
        val (p, n) = prob(f, 1, 60)
        return String.format(Locale.US, "📏 %s · SOP %.2f · RES %.2f · %s", f.regimen.lowercase(), f.sop, f.res,
            if (n >= N_MIN) String.format(Locale.US, "sube %.0f %% (%d)", p * 100, n) else "aprendiendo ($n)") + (if (vetoSuspendido) " · freno suspendido" else if (!frenoGanado) " · observando" else " · freno activo") }

    fun informe(): String {
        val sb = StringBuilder("# Motor de soportes y resistencias (V8.9)\n")
        sb.append("Aprendió de $aprendidas resultados de velas · situaciones medidas: ${tabla.size} · con ≥ $N_MIN casos: ${tabla.count { it.value.n[1] >= N_MIN }}\n")
        ultFoto?.let { sb.append("Ahora: ").append(it.texto()).append(String.format(Locale.US, " · SOP %.2f · RES %.2f · canal %.1f ATR · contactos %d\n", it.sop, it.res, it.canal, it.contactos)) }
        sb.append(if (!activo) "Freno: apagado en Ajustes\n" else if (!frenoGanado && !vetoSuspendido) "Freno: observando · señales que habría frenado $sombra (habrían ganado $sombraGanarian); se activa si tras 25 ganan ≤ 45 %\n" else if (vetoSuspendido) "Freno: SUSPENDIDO (lo que frenaba habría ganado $vetadasGanarian de $vetadas)\n" else "Freno: activo · señales frenadas $vetadas (habrían ganado $vetadasGanarian)\n")
        sb.append("Inversión aprendida (dirección original de las señales, últimas $REL_MAX por clase; se invierte si al revés gana con 95 % de confianza, ≥ $REL_MIN casos): ")
            .append(if (relHist.isEmpty()) "aún sin datos" else relLinea()).append(" · invertidas $invertidas (ganaron $invertidasG)\n")
            .append(if (inversionGanada) "Inversión: ACTIVA\n" else "Inversión: observando · en sombra $invSombraG/$invSombraN ganarían al revés; se activa si gana sobre el equilibrio con 95 % de confianza (≥ 30)\n")
        sb.append("Lo más claro que ha medido (60 s, ≥ $N_MIN casos):\n")
        tabla.entries.filter { it.value.n[1] >= N_MIN }.map { (k, c) -> Triple(k, c.up[1].toDouble() / c.n[1], c) }
            .sortedByDescending { abs(it.second - 0.5) }.take(8).forEach { (k, p, c) ->
                sb.append(String.format(Locale.US, "- %s: sube %.0f %% de %d · toca el nivel %.0f %% · lo rompe %.0f %%\n", k.replace("|", " · "), p * 100, c.n[1],
                    if (c.n60 > 0) 100.0 * c.toca / c.n60 else 0.0, if (c.n60 > 0) 100.0 * c.rompe / c.n60 else 0.0)) }
        if (resumen.isNotEmpty()) { sb.append("Señales evaluadas (resultado al vencimiento, operadas o no) por régimen y estado:\n")
            for ((k, r) in resumen.entries.sortedByDescending { it.value[0] }.take(10))
                sb.append(String.format(Locale.US, "- %s: %d/%d (%.0f %%) · neto %+.2f u · racha máx. de pérdidas %d · caída máx. %.2f u\n",
                    k.replace("|", " · "), r[1], r[0], 100.0 * r[1] / max(1, r[0]), r[4] / 100.0, r[3], r[6] / 100.0)) }
        return sb.toString()
    }

    fun toJson(): JSONObject { val t = JSONObject(); for ((k, c) in tabla) t.put(k, c.json())
        val r = JSONObject(); for ((k, v) in resumen) r.put(k, v.joinToString(","))
        return JSONObject().put("v", 1).put("tabla", t).put("resumen", r).put("vetadas", vetadas).put("vetadasG", vetadasGanarian)
            .put("susp", vetoSuspendido).put("ganado", frenoGanado).put("rel", JSONObject().also { r -> for ((k, h) in relHist) r.put(k, h.joinToString("") { if (it) "1" else "0" }) }).put("invOn", inversionGanada).put("invSN", invSombraN).put("invSG", invSombraG).put("inv", invertidas).put("invG", invertidasG).put("sombra", sombra).put("sombraG", sombraGanarian).put("aprendidas", aprendidas) }
    fun fromJson(o: JSONObject, conResumen: Boolean = true) { try {
        tabla.clear(); val t = o.optJSONObject("tabla") ?: return
        for (k in t.keys()) tabla[k] = Celda.de(t.getJSONObject(k))
        aprendidas = o.optLong("aprendidas")
        if (conResumen) { o.optJSONObject("resumen")?.let { r -> for (k in r.keys()) resumen[k] = r.getString(k).split(',').mapNotNull { it.toIntOrNull() }.toIntArray().let { a -> if (a.size == 7) a else IntArray(7) } }
            vetadas = o.optInt("vetadas"); vetadasGanarian = o.optInt("vetadasG"); vetoSuspendido = o.optBoolean("susp"); frenoGanado = o.optBoolean("ganado"); invertidas = o.optInt("inv"); inversionGanada = o.optBoolean("invOn"); invSombraN = o.optInt("invSN"); invSombraG = o.optInt("invSG"); invertidasG = o.optInt("invG")
            o.optJSONObject("rel")?.let { r -> for (k in r.keys()) relHist[k] = ArrayDeque(r.getString(k).map { it == '1' }) }; sombra = o.optInt("sombra"); sombraGanarian = o.optInt("sombraG") }
    } catch (e: Exception) { } }
    fun reiniciarFreno() { vetadas = 0; vetadasGanarian = 0; vetoSuspendido = false; frenoGanado = false; sombra = 0; sombraGanarian = 0 }
    /** Solo para pruebas: arrancar con el freno ya activo. */
    fun forzarFreno() { frenoGanado = true }
    fun forzarInversion() { inversionGanada = true }
}
