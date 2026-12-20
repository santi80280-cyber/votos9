package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * V8.5 · VIDA — la dinámica de «supervivencia» del bot.
 *
 * Idea (tomada del video de la IA que se paga la vida): nadie tiene permiso de gastar si no se lo ha ganado.
 *  · Una POBLACIÓN de agentes. Cada agente es un contexto concreto del mercado (dirección + posición del precio
 *    en su rango de 3,5 min + distancia a su promedio en ATR + vencimiento) con su CARTERA propia.
 *  · Cada agente apuesta SIEMPRE en sombra (sin dinero), con la demora real de entrada, y su cartera sube con lo que
 *    pagaría Olymp y baja con lo que perdería. Un agente sin cartera muere (los hijos se borran; los raíz descansan).
 *  · Solo un agente APROBADO (evidencia estadística real, no una buena racha) autoriza una operación de verdad.
 *    Sin agente aprobado el bot sigue aprendiendo en sombra: NO se fuerza ninguna entrada.
 *  · Un agente aprobado con mucha evidencia se «reproduce»: crea hijos que refinan su contexto y nacen con una parte
 *    de su cartera; los hijos tienen que ganarse el permiso solos.
 *  · El bot tiene además un PRESUPUESTO DE VIDA diario (saldo normal → bajo → crítico → cero). Cada pérdida real lo
 *    gasta; en cero no se ejecuta nada hasta el día siguiente.
 *
 * No promete rentabilidad: garantiza que solo se arriesga donde la evidencia (con límite inferior de confianza) supera
 * el punto de equilibrio del pago. Es lógica pura (sin Android) para poder probarla.
 */
class Vida {

    companion object {
        val HS = intArrayOf(20, 30, 60, 120)   // V8.5.4: + 20 s (Olymp a veces ofrece 20 s y no había agentes para ese plazo)
        fun bucket(s: Int): Int = HS.minByOrNull { kotlin.math.abs(it - s) } ?: 30
        val POS = doubleArrayOf(0.0, 10.0, 30.0, 70.0, 90.0, 100.001)
        val EXT = doubleArrayOf(-99.0, -2.0, -1.0, 1.0, 2.0, 99.0)
        const val CARTERA0 = 5.0
        const val MAX_AGENTES = 420
        const val MIN_REC_APROBAR = 30
        const val MIN_TOT_APROBAR = 60.0
        const val MARGEN = 0.005
        const val CAB_SOMBRA = "epoch_ms,control,direccion,vencimiento_s,precio_entrada,precio_salida,gano"
        fun be(payout: Double) = 1.0 / (1.0 + payout)
        fun wilsonLo(w: Double, n: Double, z: Double = 1.96): Double {
            if (n <= 0.0) return 0.0
            val p = (w / n).coerceIn(0.0, 1.0); val d = 1.0 + z * z / n
            val c = p + z * z / (2.0 * n); val r = z * sqrt(p * (1.0 - p) / n + z * z / (4.0 * n * n))
            return (c - r) / d
        }
        fun dia(t: Long): String = java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(java.util.Date(t))
    }

    // ─────────── contexto de mercado ───────────
    class Ctx(val t: Long, val pos: Double, val ext: Double, val atr: Double, val x: Double)

    private class V(val b: Long, val o: Double, var h: Double, var l: Double, var c: Double)

    // ─────────── agentes ───────────
    class Agente(val dir: Int, val posLo: Double, val posHi: Double, val extLo: Double, val extHi: Double, val h: Int,
                 val nivel: Int = 0, val padre: String = "", val nacio: Long = 0L) {
        val id: String get() = "d$dir|p${f(posLo)}-${f(posHi)}|e${f(extLo)}-${f(extHi)}|h$h"
        var cartera = CARTERA0
        var wHist = 0.0; var nHist = 0.0; var diasPosHist = 0
        var wRec = 0.0; var nRec = 0.0
        val dias = HashMap<String, DoubleArray>()          // día → [ganadas, total]
        var ultT = 0L
        var vivo = true
        var reposoHasta = 0L
        var hijos = 0
        private fun f(v: Double) = if (v <= -90) "-inf" else if (v >= 98.9 && v < 100) "inf" else String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
        fun contiene(pos: Double, ext: Double): Boolean { val e = if (ext.isNaN()) 0.0 else ext.coerceIn(-98.999, 98.999); val p = pos.coerceIn(0.0, 100.0); return p >= posLo && p < posHi && e >= extLo && e < extHi }
        fun wTot() = wRec + 0.5 * wHist
        fun nTot() = nRec + 0.5 * nHist
        fun lcb() = wilsonLo(wTot(), nTot())
        fun diasPosRec(be: Double) = dias.values.count { it[1] >= 8 && it[0] / it[1] > be }
        fun aprobado(payout: Double, ahora: Long): Boolean {
            val b = be(payout)
            return vivo && ahora >= reposoHasta && nRec >= MIN_REC_APROBAR && nTot() >= MIN_TOT_APROBAR &&
                lcb() > b + MARGEN && diasPosRec(b) >= 1 && diasPosRec(b) + diasPosHist >= 3 && cartera >= CARTERA0
        }
        /** V8.5.3: se explora solo donde el acierto ESTIMADO (histórico + reciente) ya alcanza el equilibrio, no donde
         *  «aún no está refutado» (eso dejaba entrar celdas de 49–50 %, como las 4 ventas perdidas del 29-nov). */
        fun candidataExploracion(payout: Double, ahora: Long): Boolean =
            vivo && ahora >= reposoHasta && nTot() >= 20 && wTot() / nTot() >= be(payout) && cartera >= CARTERA0 * 0.6 &&
                (nRec < 30 || 1.0 - wilsonLo(nRec - wRec, nRec) >= be(payout))   // con 30+ datos recientes, el reciente tampoco puede estar refutado
        /** Cota superior de Wilson 95 % (informativa). */
        fun techoAcierto(): Double = if (nTot() <= 0.0) 1.0 else 1.0 - wilsonLo(nTot() - wTot(), nTot())
        fun estado(payout: Double, ahora: Long): String = when {
            !vivo -> "MUERTO"
            ahora < reposoHasta -> "REPOSO"
            aprobado(payout, ahora) -> "A_TOPE"
            cartera < CARTERA0 * 0.5 -> "SUPERVIVENCIA"
            candidataExploracion(payout, ahora) -> "AHORRA"
            else -> "OBSERVA"
        }
    }

    class Permiso(val tipo: String, val motivo: String, val agente: String = "") {
        val ok get() = tipo == "VALIDADA" || tipo == "EXPLORACION"
    }

    private class Poblacion { val agentes = LinkedHashMap<String, Agente>(); val contadores = HashMap<String, DoubleArray>() }

    private class Apuesta(val tEnt: Long, val tOut: Long, val dir: Int, val h: Int, val agente: String?, val tag: String?)

    // ─────────── presupuesto de vida ───────────
    var presupuestoInicio = 6.0
    var saldo = 6.0; private set
    private var diaSaldo = ""
    fun nivelVida(): String { val r = saldo / presupuestoInicio; return when { r >= 0.7 -> "A_TOPE"; r >= 0.35 -> "AHORRA"; r > 0.0 -> "SUPERVIVENCIA"; else -> "CERO" } }
    private fun rodar(t: Long) { val d = dia(t); if (d != diaSaldo) { diaSaldo = d; saldo = presupuestoInicio; realesHoy = 0; realesGanadas = 0 } }

    /** Resultado REAL verificado de una operación abierta: gasta o repone el presupuesto. */
    fun registrarReal(t: Long, gano: Boolean?, payout: Double) {
        rodar(t); if (gano == null) return
        saldo = if (gano) min(presupuestoInicio * 1.5, saldo + payout) else saldo - 1.0
        realesHoy++; if (gano) realesGanadas++
    }
    var realesHoy = 0; private set
    var realesGanadas = 0; private set

    // ─────────── estado ───────────
    var activo = ""; private set
    private val poblaciones = HashMap<String, Poblacion>()
    private var pob = Poblacion()
    private val cierres = ArrayList<V>()
    private var cur: V? = null
    private val ring = ArrayDeque<Pair<Long, Double>>()
    private var ultTickT = 0L
    private var ultEvalT = 0L
    private val apuestas = ArrayList<Apuesta>()
    var latenciaMs = 2_000L
    var exploraPorHora = 10
    private val exploraciones = ArrayList<Long>()
    var ctxActual: Ctx? = null; private set
    var nacimientos = 0; private set
    var muertes = 0; private set
    val logs = java.util.concurrent.ConcurrentLinkedQueue<String>()
    val eventos = java.util.concurrent.ConcurrentLinkedQueue<String>()

    init { rodar(System.currentTimeMillis()) }

    fun setActivo(a: String) {
        if (a == activo) return
        activo = a; pob = poblaciones.getOrPut(a) { Poblacion() }; sembrarRaiz(pob)   // completa raíces que falten (p. ej. el nuevo plazo de 20 s)
        cierres.clear(); cur = null; ring.clear(); apuestas.clear(); ctxActual = null; ultTickT = 0L
    }

    private fun sembrarRaiz(p: Poblacion) {
        for (d in intArrayOf(1, -1)) for (i in 0 until POS.size - 1) for (j in 0 until EXT.size - 1) for (h in HS) {
            val a = Agente(d, POS[i], POS[i + 1], EXT[j], EXT[j + 1], h); p.agentes.putIfAbsent(a.id, a)
        }
    }

    fun agentes(): List<Agente> = pob.agentes.values.toList()
    fun agente(id: String): Agente? = pob.agentes[id]

    // ─────────── lectura del contexto ───────────
    /** Alimenta con cada precio. Devuelve el contexto (posición en el rango, distancia al promedio en ATR) cuando ya hay datos. */
    fun tick(t: Long, x: Double): Ctx? {
        if (!x.isFinite() || x <= 0.0) return ctxActual
        rodar(t)
        if (ultTickT > 0L && t - ultTickT > 30_000L) { cierres.clear(); cur = null; ring.clear(); apuestas.clear(); ctxActual = null }  // hueco de lectura: se descarta la continuidad
        ultTickT = t
        if (ring.isEmpty() || t - ring.last().first >= 400L) ring.addLast(t to x)
        while (ring.isNotEmpty() && t - ring.first().first > 400_000L) ring.removeFirst()
        val b = t / 15_000L; val c = cur
        if (c == null) cur = V(b, x, x, x, x)
        else if (c.b != b) { cierres.add(c); if (cierres.size > 60) cierres.removeAt(0); cur = V(b, x, x, x, x) }
        else { c.h = max(c.h, x); c.l = min(c.l, x); c.c = x }
        ctxActual = contexto(t, x)
        return ctxActual
    }

    /** Arranque rápido: velas de 15 s que se ven en el gráfico (cada una: máximo, mínimo, cierre), de la más vieja a la más nueva. */
    fun sembrar(t: Long, velas: List<DoubleArray>) {
        if (cierres.size >= 20 || velas.size < 16 || velas.size <= cierres.size) return   // V8.8.3: con 16 velas de 15 s ya hay contexto
        val b0 = t / 15_000L; val n = velas.size
        val nuevas = ArrayList<V>()
        for (i in 0 until n) { val v = velas[i]; val c = v[2]; nuevas.add(V(b0 - (n - i), c, v[0], v[1], c)) }
        cierres.clear(); cierres.addAll(nuevas.takeLast(40))
    }
    fun velasListas() = cierres.size

    private fun contexto(t: Long, x: Double): Ctx? {
        val n = cierres.size; if (n < 15) return null   // V8.8.3: 15 velas (antes 20) — el promedio usa las que haya, hasta 20
        var s = 0.0; var k = 0
        for (i in max(1, n - 14) until n) { val v = cierres[i]; val pc = cierres[i - 1].c; s += maxOf(v.h - v.l, abs(v.h - pc), abs(v.l - pc)); k++ }
        val atr = if (k == 0) 0.0 else s / k; if (atr <= 0.0) return null
        val nm = min(20, n); var sm = 0.0; for (i in n - nm until n) sm += cierres[i].c; sm /= nm.toDouble()
        var hi = Double.NEGATIVE_INFINITY; var lo = Double.POSITIVE_INFINITY
        for (i in max(0, n - 14) until n) { hi = max(hi, cierres[i].h); lo = min(lo, cierres[i].l) }
        cur?.let { hi = max(hi, it.h); lo = min(lo, it.l) }
        if (hi <= lo) return null
        return Ctx(t, (x - lo) / (hi - lo) * 100.0, (x - sm) / atr, atr, x)
    }

    fun precioEn(t: Long): Double? {
        if (ring.isEmpty() || t < ring.first().first || t > ring.last().first) return null
        var prev: Pair<Long, Double>? = null
        for (p in ring) { if (p.first >= t) { val a = prev ?: return p.second; val sp = (p.first - a.first).toDouble()
            return if (sp <= 0) p.second else a.second + (p.second - a.second) * (t - a.first) / sp }; prev = p }
        return null
    }

    // ─────────── apuestas en sombra ───────────
    /** Cada ≥5 s: todos los agentes cuyo contexto coincide apuestan en sombra (sin solaparse consigo mismos). */
    fun evaluar(now: Long, payout: Double) {
        val c = ctxActual ?: return
        if (now - ultEvalT < 5_000L) return
        ultEvalT = now
        if (apuestas.size > 6_000) return
        for (a in pob.agentes.values) {
            if (!a.vivo || now < a.reposoHasta || !a.contiene(c.pos, c.ext)) continue
            if (now - a.ultT < a.h * 1000L) continue
            a.ultT = now
            apuestas.add(Apuesta(now + latenciaMs, now + latenciaMs + a.h * 1000L, a.dir, a.h, a.id, null))
        }
    }

    /** Apuesta de comprobación (contrafactual): mide qué habría pasado con una señal que un control frenó. */
    fun sombra(tag: String, dir: Int, h: Int, now: Long) { if (dir == 0 || apuestas.size > 6_000) return
        apuestas.add(Apuesta(now + latenciaMs, now + latenciaMs + h * 1000L, dir, h, null, tag)) }

    fun contador(tag: String): DoubleArray = pob.contadores[tag] ?: doubleArrayOf(0.0, 0.0)

    /** Cierra las apuestas vencidas, actualiza carteras, muertes y reproducción. */
    // V8.5.3 · CEGUERA: mientras hay una operación real abierta, la lectura de Olymp se congela (29-nov: 4 de 4 operaciones,
    // 15–42 s con el mismo precio). Esos tramos no alimentan velas ni resuelven apuestas en sombra.
    private val ciegos = ArrayList<LongArray>()
    fun ciego(t: Long) { if (ultTickT > 0L) ultTickT = t   // no es un hueco: no se borran velas ni contexto
        val u = ciegos.lastOrNull(); if (u != null && t - u[1] <= 3_000L) u[1] = t else { ciegos.add(longArrayOf(t, t)); while (ciegos.size > 200) ciegos.removeAt(0) } }
    fun tocaCiego(t0: Long, t1: Long): Boolean = ciegos.any { t0 <= it[1] + 3_000L && t1 >= it[0] - 1_000L }
    var descartadasCiego = 0; private set

    fun resolver(now: Long, payout: Double) {
        if (apuestas.isEmpty()) return
        val it = apuestas.iterator()
        while (it.hasNext()) {
            val a = it.next()
            if (now < a.tOut + 600L) continue
            it.remove()
            if (tocaCiego(a.tEnt, a.tOut)) { descartadasCiego++; continue }   // precio congelado: no se cuenta
            val xe = precioEn(a.tEnt); val xs = precioEn(a.tOut)
            if (xe == null || xs == null) continue   // hueco de lectura: no se cuenta
            val mov = (xs - xe) * a.dir
            val gano = mov > 0.0; val empate = mov == 0.0
            if (a.agente != null) pob.agentes[a.agente]?.let { ag -> aplicar(ag, gano, empate, payout, now) }
            if (a.tag != null) { val ct = pob.contadores.getOrPut(a.tag) { DoubleArray(2) }; if (gano) ct[0] += 1.0; ct[1] += 1.0
                logs.add("$now,${a.tag},${a.dir},${a.h},${fmt(xe)},${fmt(xs)},${if (gano) 1 else 0}") }
        }
        reproducirYLimpiar(now, payout)
    }
    private fun fmt(v: Double) = String.format(Locale.US, "%.4f", v)

    private fun aplicar(a: Agente, gano: Boolean, empate: Boolean, payout: Double, now: Long) {
        if (empate) { a.nRec += 1.0; a.dias.getOrPut(dia(now)) { DoubleArray(2) }[1] += 1.0; return }
        a.nRec += 1.0; if (gano) a.wRec += 1.0
        val d = a.dias.getOrPut(dia(now)) { DoubleArray(2) }; d[1] += 1.0; if (gano) d[0] += 1.0
        a.cartera += if (gano) payout else -1.0
    }

    private fun reproducirYLimpiar(now: Long, payout: Double) {
        val nuevos = ArrayList<Agente>(); val borrar = ArrayList<String>()
        for (a in pob.agentes.values) {
            if (a.vivo && a.cartera <= 0.0 && now >= a.reposoHasta) {
                if (a.nivel > 0) { a.vivo = false; borrar.add(a.id); muertes++; eventos.add("$now,muerte,${a.id},cartera agotada") }
                else { a.reposoHasta = now + 3_600_000L; a.cartera = CARTERA0 * 0.5; a.wRec *= 0.5; a.nRec *= 0.5; a.dias.clear(); eventos.add("$now,reposo,${a.id},cartera agotada: descansa 1 h") }
            }
            if (a.vivo && a.hijos == 0 && a.nivel < 2 && a.nRec >= 80 && a.cartera >= CARTERA0 * 1.5 && a.aprobado(payout, now) && pob.agentes.size + nuevos.size + 2 <= MAX_AGENTES) {
                val partePos = a.nivel % 2 == 0
                val hijosA = if (partePos) { val m = (a.posLo + min(a.posHi, 100.0)) / 2.0
                    listOf(Agente(a.dir, a.posLo, m, a.extLo, a.extHi, a.h, a.nivel + 1, a.id, now), Agente(a.dir, m, a.posHi, a.extLo, a.extHi, a.h, a.nivel + 1, a.id, now)) }
                else { val lo = max(a.extLo, -4.0); val hi = min(a.extHi, 4.0); val m = (lo + hi) / 2.0
                    listOf(Agente(a.dir, a.posLo, a.posHi, a.extLo, m, a.h, a.nivel + 1, a.id, now), Agente(a.dir, a.posLo, a.posHi, m, a.extHi, a.h, a.nivel + 1, a.id, now)) }
                for (h in hijosA) { if (pob.agentes.containsKey(h.id)) continue; h.cartera = a.cartera * 0.125; a.cartera *= 0.875; nuevos.add(h) }
                a.hijos = hijosA.size; nacimientos += hijosA.size
                eventos.add("$now,reproduccion,${a.id},${hijosA.joinToString("+") { it.id }}")
            }
        }
        for (id in borrar) pob.agentes.remove(id)
        for (h in nuevos) pob.agentes[h.id] = h
    }

    // ─────────── permiso para operar ───────────
    /** ¿Algún agente autoriza esta dirección en el contexto actual, al vencimiento dado? Nada se fuerza: sin aprobación, sombra. */
    fun permiso(now: Long, dir: Int, vencS: Int, payout: Double, senalP: Double = Double.NaN, senalN: Int = 0, practica: Boolean = false): Permiso {
        rodar(now)
        val c = ctxActual ?: return Permiso("NO", "sin contexto del rango (menos de 15 velas de 15 s o hueco de lectura): sombra")
        val h = bucket(vencS)
        val nivel = nivelVida()
        if (nivel == "CERO" && !practica) return Permiso("NO", "vida en cero por hoy: solo sombra")
        val lista = pob.agentes.values.filter { it.vivo && it.dir == dir && it.h == h && it.contiene(c.pos, c.ext) }
        val apr = lista.filter { it.aprobado(payout, now) }.maxByOrNull { it.lcb() }
        if (apr != null) return Permiso("VALIDADA", "agente ${apr.id}: acierto mínimo creíble ${String.format(Locale.US, "%.1f", apr.lcb() * 100)} % > equilibrio ${String.format(Locale.US, "%.1f", be(payout) * 100)} %", apr.id)
        if (nivel == "SUPERVIVENCIA" && !practica) return Permiso("NO", "vida en nivel crítico: solo agentes aprobados")
        val cupo = if (nivel == "AHORRA") (exploraPorHora + 1) / 2 else exploraPorHora
        exploraciones.removeAll { now - it > 3_600_000L }
        val cand = lista.filter { it.candidataExploracion(payout, now) }.maxByOrNull { it.lcb() }
        if (!practica && exploraciones.size >= cupo) return Permiso("NO", "cupo de exploración lleno (${exploraciones.size}/$cupo por hora): sombra")
        if (cand != null) return Permiso("EXPLORACION", "exploración demo (${exploraciones.size + 1}/$cupo por hora): ${cand.id} acierta ${String.format(Locale.US, "%.0f", cand.wTot() / max(1.0, cand.nTot()) * 100)} % estimado, sin aprobar", cand.id)
        // V8.5.4 · LA SEÑAL TRAE SU PROPIA EVIDENCIA: el agente de contexto mide «subir/bajar al azar en este contexto»
        // (≈50 % casi siempre), no la lectura. Si la lectura del escáner tiene acierto medido ≥ equilibrio con ≥30 casos,
        // se explora en demo salvo que el contexto juegue claramente EN CONTRA (su acierto máximo creíble < 50 %).
        if (!senalP.isNaN() && senalP >= (if (practica) 0.50 else be(payout)) && senalN >= 30) {
            val ctxAg = lista.filter { it.nTot() >= 30 }.ifEmpty {
                HS.sortedBy { kotlin.math.abs(it - h) }.asSequence().map { hh -> pob.agentes.values.filter { it.vivo && it.dir == dir && it.h == hh && it.contiene(c.pos, c.ext) && it.nTot() >= 30 } }.firstOrNull { it.isNotEmpty() } ?: emptyList() }
            val contra = ctxAg.firstOrNull { 1.0 - wilsonLo(it.nTot() - it.wTot(), it.nTot()) < 0.5 }
            if (contra != null) return Permiso("NO", "el contexto juega en contra: ${contra.id} acierta ${String.format(Locale.US, "%.1f", contra.wTot() / contra.nTot() * 100)} % en ${contra.nTot().toInt()}: sombra")
            val ref = ctxAg.firstOrNull()
            return Permiso("EXPLORACION", (if (practica) "práctica demo (sin cupo, una a la vez)" else "exploración demo (${exploraciones.size + 1}/$cupo por hora)") + ": la lectura acierta ${String.format(Locale.US, "%.0f", senalP * 100)} % en $senalN; contexto " +
                (ref?.let { "${it.id} ${String.format(Locale.US, "%.0f", it.wTot() / it.nTot() * 100)} % (no en contra)" } ?: "sin datos"), ref?.id ?: "")
        }
        return Permiso("NO", if (lista.isEmpty()) "ningún agente cubre este contexto" else "ni agente aprobado ni lectura con evidencia ≥ equilibrio (${lista.size} observando): sombra")
    }

    fun consumirExploracion(now: Long) { exploraciones.add(now) }

    // ─────────── resumen para pantalla y alma ───────────
    fun resumen(payout: Double, now: Long): String {
        val ag = pob.agentes.values
        val tope = ag.count { it.estado(payout, now) == "A_TOPE" }
        return "vida ${(saldo / presupuestoInicio * 100).toInt().coerceAtLeast(0)} % (${nivelVida()}) · agentes ${ag.size} · aprobados $tope"
    }

    fun top(payout: Double, now: Long, n: Int = 8): List<Agente> = pob.agentes.values.filter { it.nTot() >= 20 }.sortedByDescending { it.lcb() }.take(n)

    // ─────────── persistencia ───────────
    fun toJson(): JSONObject {
        val o = JSONObject().put("saldo", saldo).put("dia", diaSaldo).put("reales", realesHoy).put("realesG", realesGanadas)
        val ps = JSONObject()
        for ((k, p) in poblaciones) {
            val arr = JSONArray()
            for (a in p.agentes.values) arr.put(JSONObject().put("d", a.dir).put("pl", a.posLo).put("ph", a.posHi).put("el", a.extLo).put("eh", a.extHi).put("h", a.h)
                .put("n", a.nivel).put("pa", a.padre).put("nc", a.nacio).put("c", a.cartera).put("wH", a.wHist).put("nH", a.nHist).put("dpH", a.diasPosHist)
                .put("w", a.wRec).put("nr", a.nRec).put("v", a.vivo).put("rp", a.reposoHasta).put("hj", a.hijos)
                .put("ds", JSONObject().also { j -> for ((d, v) in a.dias) j.put(d, JSONArray().put(v[0]).put(v[1])) }))
            val ct = JSONObject(); for ((t, v) in p.contadores) ct.put(t, JSONArray().put(v[0]).put(v[1]))
            ps.put(k, JSONObject().put("agentes", arr).put("cont", ct))
        }
        return o.put("pobs", ps).put("expl", JSONArray(exploraciones))
    }

    fun fromJson(o: JSONObject) {
        try {
            diaSaldo = o.optString("dia"); saldo = o.optDouble("saldo", presupuestoInicio).takeIf { it.isFinite() } ?: presupuestoInicio
            realesHoy = o.optInt("reales"); realesGanadas = o.optInt("realesG")
            val ps = o.optJSONObject("pobs") ?: return
            for (k in ps.keys()) {
                val po = Poblacion(); val j = ps.getJSONObject(k); val arr = j.optJSONArray("agentes") ?: JSONArray()
                for (i in 0 until arr.length()) { val q = arr.getJSONObject(i)
                    val a = Agente(q.getInt("d"), q.getDouble("pl"), q.getDouble("ph"), q.getDouble("el"), q.getDouble("eh"), q.getInt("h"), q.optInt("n"), q.optString("pa"), q.optLong("nc"))
                    a.cartera = q.optDouble("c", CARTERA0); a.wHist = q.optDouble("wH"); a.nHist = q.optDouble("nH"); a.diasPosHist = q.optInt("dpH")
                    a.wRec = q.optDouble("w"); a.nRec = q.optDouble("nr"); a.vivo = q.optBoolean("v", true); a.reposoHasta = q.optLong("rp"); a.hijos = q.optInt("hj")
                    q.optJSONObject("ds")?.let { ds -> for (d in ds.keys()) { val v = ds.getJSONArray(d); a.dias[d] = doubleArrayOf(v.getDouble(0), v.getDouble(1)) } }
                    if (a.vivo) po.agentes[a.id] = a }
                j.optJSONObject("cont")?.let { c -> for (t in c.keys()) { val v = c.getJSONArray(t); po.contadores[t] = doubleArrayOf(v.getDouble(0), v.getDouble(1)) } }
                poblaciones[k] = po
            }
            val ex = o.optJSONArray("expl"); exploraciones.clear(); if (ex != null) for (i in 0 until ex.length()) exploraciones.add(ex.getLong(i))
            val a = activo; activo = ""; if (a.isNotEmpty()) setActivo(a)
        } catch (e: Exception) { }
    }

    /** Memoria histórica (laboratorio fuera de línea): cuenta aparte de lo vivido; no autoriza por sí sola. Solo siembra agentes que aún no tienen historia. */
    fun sembrarHistoria(activoNombre: String, semilla: JSONArray) {
        val po = poblaciones.getOrPut(activoNombre) { Poblacion().also { sembrarRaiz(it) } }
        for (i in 0 until semilla.length()) { val q = semilla.getJSONObject(i)
            val a = po.agentes.values.firstOrNull { it.dir == q.getInt("d") && it.h == q.getInt("h") && it.posLo == q.getDouble("pl") && it.extLo == q.getDouble("el") } ?: continue
            if (a.nHist > 0.0) continue
            a.nHist = q.getDouble("n"); a.wHist = q.getDouble("w"); a.diasPosHist = q.optInt("dp") }
        if (activo == activoNombre) pob = po
    }
}
