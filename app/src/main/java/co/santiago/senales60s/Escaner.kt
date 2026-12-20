package co.santiago.senales60s

import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * V8.3 · ESCÁNER DE SEÑALES (estilo "chart scanner").
 *
 * En cada cierre de vela lee las últimas velas como lo haría un trader y arma 6 lecturas:
 *   presión (cuerpos), rechazo (mechas), estructura (máximos/mínimos), tendencia (vs promedio),
 *   rebote (precio en un extremo del rango) y consenso (3 o más de acuerdo).
 * Cada lectura propone una dirección. NO se le cree a ojo: cada propuesta se mide en fantasma
 * a 30, 60 y 120 s (y al vencimiento que tenga Olymp), con la demora real del toque.
 * La señal que se muestra es la lectura activa con mejor acierto MEDIDO, en el vencimiento donde
 * más acierta, con sus razones en palabras. La confianza que se ve es ese acierto medido
 * (corregido por lo que pagó Olymp en las operaciones reales), no un número inventado.
 */
class Escaner {

    class Vela(val t: Long, val o: Double, var h: Double, var l: Double, var c: Double)

    class Senal(
        val t: Long, val activo: String, val dir: Int, val clave: String, val nombre: String,
        val conf: Double, val n: Int, val hS: Int, val confVenc: Double, val nVenc: Int, val vencS: Int,
        val calidad: String, val razones: List<String>, val velas: Int, val x: Double, val validaHasta: Long
    ) {
        val hayVentaja get() = calidad != "BAJA" && dir != 0
    }

    private class Fantasma(val t0: Long, val tEntrada: Long, val tSalida: Long, val dir: Int, val clave: String, val h: Int, var xEnt: Double = Double.NaN)

    /** Estadística de una lectura en un vencimiento (con olvido lento para adaptarse al mercado). */
    private class Est(var w: Double = 0.0, var n: Double = 0.0)

    // ── configuración ──
    var latenciaMs = 1_500L
    var olvido = 0.998
    val HS = intArrayOf(30, 60, 120)

    // ── estado ──
    private val velas = ArrayList<Vela>()
    private var cur: Vela? = null
    private var segVela = 15
    private var activo = ""
    private val fantasmas = ArrayList<Fantasma>()
    private val est = HashMap<String, Est>()          // "activo|clave|h" y "*|clave|h"
    private val hist = ArrayDeque<Pair<Long, Double>>()
    var ultima: Senal? = null; private set
    var lecturasHoy = 0; private set

    // contador de señales mostradas (medidas por precio al vencimiento que indicaban)
    var senalesW = 0; private set
    var senalesL = 0; private set
    private class Mostrada(val t: Long, val tFin: Long, val dir: Int, val x: Double)
    private val mostradas = ArrayList<Mostrada>()
    private var ultMostradaT = 0L

    // juez: real (lo que pagó Olymp) frente a lo que el escáner esperaba
    var juezEsperado = 0.0; private set
    var juezGanadas = 0.0; private set
    var juezN = 0.0; private set
    var excluidas: Set<String> = setOf("rebote", "rechazo")
    fun descuento(): Double = if (juezN < 1) 0.0 else ((juezEsperado - juezGanadas) / (juezN + 15.0)).coerceIn(0.0, DESC_MAX)
    /** V8.5.3: el castigo del juez se olvida con el tiempo (vida media 45 min). Antes era permanente: tras unas pérdidas
     *  bajaba todas las señales a calidad BAJA, el bot dejaba de operar y, sin operar, el castigo nunca se corregía. */
    var juezT = 0L; private set
    @Synchronized fun decaerJuez(t: Long) {
        if (juezT == 0L || t <= juezT) { if (juezT == 0L) juezT = t; return }
        val f = Math.pow(0.5, (t - juezT) / JUEZ_VIDA_MEDIA_MS.toDouble())
        juezEsperado *= f; juezGanadas *= f; juezN *= f; juezT = t
    }

    val logs = java.util.concurrent.ConcurrentLinkedQueue<String>()

    companion object {
        const val DESC_MAX = 0.06; const val JUEZ_VIDA_MEDIA_MS = 45L * 60_000L
        /** Junta velas [alto, bajo, cierre] de [vv] s (la última es la más reciente) en bloques de 15 s alineados al reloj. */
        fun a15s(hlc: List<DoubleArray>, vv: Int): List<DoubleArray> {
            if (vv == 15) return hlc
            if (vv !in 5..14) return emptyList()
            val n = hlc.size; val res = java.util.TreeMap<Long, DoubleArray>()
            for (i in 0 until n) { val b = Math.floorDiv(-(n - i).toLong() * vv, 15L); val v = hlc[i]
                val r = res[b]; if (r == null) res[b] = v.copyOf() else { r[0] = maxOf(r[0], v[0]); r[1] = minOf(r[1], v[1]); r[2] = v[2] } }
            return res.values.toList()
        }
        const val CAB = "epoch_ms,activo,vela_s,lectura,direccion,vencimiento_s,precio_entrada,precio_salida,gano"
        val NOMBRES = mapOf("presion" to "Presión de velas", "rechazo" to "Rechazo de mechas", "estructura" to "Estructura",
            "tendencia" to "Tendencia", "rebote" to "Rebote en extremo", "consenso" to "Consenso de lecturas", "dictamen" to "Dictamen visual",
            "estiron" to "Reversión de estirón")
        const val PRIOR_N = 20.0
        const val MIN_VELAS = 22
    }

    private fun atrDe(velas: List<Vela>, n: Int = 14): Double {
        if (velas.size < 3) return 0.0
        var s = 0.0; var k = 0
        for (i in max(1, velas.size - n) until velas.size) { s += maxOf(velas[i].h - velas[i].l, abs(velas[i].h - velas[i - 1].c), abs(velas[i].l - velas[i - 1].c)); k++ }
        return if (k == 0) 0.0 else s / k
    }

    fun precioEn(t: Long): Double? {
        if (hist.isEmpty() || t < hist.first().first || t > hist.last().first) return null
        var prev: Pair<Long, Double>? = null
        for (p in hist) { if (p.first >= t) { val a = prev ?: return p.second; val sp = (p.first - a.first).toDouble()
            return if (sp <= 0) p.second else a.second + (p.second - a.second) * (t - a.first) / sp }; prev = p }
        return null
    }

    /** Estimación (acierto, n) de una lectura en un vencimiento: lo de este activo, apoyado en lo general. */
    fun estimar(clave: String, h: Int): Pair<Double, Int> {
        val a = est["$activo|$clave|$h"]; val g = est["*|$clave|$h"]
        val pg = if (g != null && g.n > 0) (g.w + 0.5 * PRIOR_N) / (g.n + PRIOR_N) else 0.5
        val wA = a?.w ?: 0.0; val nA = a?.n ?: 0.0
        val p = (wA + pg * PRIOR_N) / (nA + PRIOR_N)
        return p to ((g?.n ?: 0.0) + nA).toInt()
    }

    private fun aprender(clave: String, h: Int, gano: Boolean) {
        for (k in listOf("$activo|$clave|$h", "*|$clave|$h")) {
            val e = est.getOrPut(k) { Est() }
            e.w = e.w * olvido + (if (gano) 1.0 else 0.0); e.n = e.n * olvido + 1.0
        }
    }

    /** Lecturas de las velas cerradas: clave → (dirección, razón en palabras). */
    fun leer(): LinkedHashMap<String, Pair<Int, String>> = leer(velas)

    fun leer(velas: List<Vela>): LinkedHashMap<String, Pair<Int, String>> {
        val r = LinkedHashMap<String, Pair<Int, String>>()
        val n = velas.size
        if (n < MIN_VELAS) return r
        val atr = atrDe(velas); if (atr <= 0) return r
        val ult = velas.subList(n - 5, n)
        // presión: cuerpos de las últimas 5 velas
        var cuerpos = 0.0; var rangos = 0.0
        for (v in ult) { cuerpos += v.c - v.o; rangos += max(1e-9, v.h - v.l) }
        val pres = cuerpos / rangos
        if (abs(pres) >= 0.35) r["presion"] = (if (pres > 0) 1 else -1) to
            (if (pres > 0) "Las velas recientes muestran presión compradora" else "Las velas recientes muestran presión vendedora")
        // rechazo: mechas de las últimas 3 velas
        var mInf = 0.0; var mSup = 0.0; var rg = 0.0
        for (v in velas.subList(n - 3, n)) { mInf += min(v.o, v.c) - v.l; mSup += v.h - max(v.o, v.c); rg += max(1e-9, v.h - v.l) }
        val rech = (mInf - mSup) / rg
        if (abs(rech) >= 0.25) r["rechazo"] = (if (rech > 0) 1 else -1) to
            (if (rech > 0) "Los intentos de bajar son rechazados rápido (mechas inferiores)" else "Los intentos de subir son rechazados rápido (mechas superiores)")
        // estructura: máximos y mínimos de las 3 últimas frente a las 3 anteriores
        val a3 = velas.subList(n - 3, n); val b3 = velas.subList(n - 6, n - 3)
        val hh = a3.maxOf { it.h } > b3.maxOf { it.h }; val hl = a3.minOf { it.l } > b3.minOf { it.l }
        if (hh && hl) r["estructura"] = 1 to "La estructura marca máximos y mínimos más altos"
        else if (!hh && !hl) r["estructura"] = -1 to "La estructura marca máximos y mínimos más bajos"
        // tendencia: precio frente al promedio de 20 velas, en ATR
        var ema = velas[n - 20].c
        for (i in n - 19 until n) ema += (2.0 / 21.0) * (velas[i].c - ema)
        val dist = (velas[n - 1].c - ema) / atr
        if (abs(dist) >= 0.8) r["tendencia"] = (if (dist > 0) 1 else -1) to
            String.format(Locale.US, "El precio va %.1f ATR %s del promedio de 20 velas", abs(dist), if (dist > 0) "por encima" else "por debajo")
        // rebote: precio en un extremo del rango de 20 velas
        val v20 = velas.subList(n - 20, n); val hi = v20.maxOf { it.h }; val lo = v20.minOf { it.l }
        if (hi - lo > 0) { val pos = (velas[n - 1].c - lo) / (hi - lo)
            if (pos >= 0.9) r["rebote"] = -1 to "El precio está en el techo de las últimas 20 velas: posible rebote abajo"
            else if (pos <= 0.1) r["rebote"] = 1 to "El precio está en el piso de las últimas 20 velas: posible rebote arriba" }
        // V8.8 · ESTIRÓN (de la arena: 70 estrategias compitiendo en todo noviembre): si en ~30 s el precio se movió más
        // de 2 ATR (en velas de 15 s), se apuesta al regreso. Única estable: 54,5 % y 54,5 % por mitades (506 casos, 23 s),
        // 54,0 % a 60 s; 70 % de los días sobre 50 %. Entra como una lectura más: el escáner la usa solo si su propio
        // acierto medido en vivo la pone por encima de las demás.
        val seg = segVela.coerceIn(5, 60); val kk = maxOf(1, Math.round(30.0 / seg).toInt())
        if (n > kk) { val mv = velas[n - 1].c - velas[n - 1 - kk].c; val umbral = 2.0 * atr * Math.sqrt(15.0 / seg)
            if (abs(mv) > umbral) r["estiron"] = (if (mv > 0) -1 else 1) to String.format(Locale.US, "Estirón de %.1f ATR en ~30 s: apuesta al regreso", abs(mv) / (atr * Math.sqrt(15.0 / seg))) }
        // consenso: 3 o más lecturas de acuerdo (sin contar el estirón, que va en contra del movimiento)
        val suma = r.filterKeys { it != "estiron" }.values.sumOf { it.first }
        if (abs(suma) >= 3) r["consenso"] = (if (suma > 0) 1 else -1) to "${abs(suma)} lecturas apuntan al mismo lado"
        // V8.4 · el dictamen visual (tendencia + línea + soporte/techo + patrón + recorrido) también se mide
        try { val av = AnalisisVisual.analizar(velas, velas[n - 1].c)
            if (av != null && av.dictamen != 0) r["dictamen"] = av.dictamen to ("Dictamen visual: " + av.dictMotivo) } catch (e: Exception) { }
        return r
    }

    @Synchronized
    fun tick(t: Long, x: Double, act: String, velaSeg: Int, vencS: Int, payout: Double): Senal? {
        decaerJuez(t)
        if (!x.isFinite() || x <= 0) return ultima
        lecturasHoy++
        if (act.isNotEmpty() && act != activo) { activo = act; velas.clear(); cur = null; fantasmas.clear(); mostradas.clear(); ultima = null }
        val seg = velaSeg.coerceIn(5, 300)
        if (seg != segVela) { segVela = seg; velas.clear(); cur = null; ultima = null }
        hist.addLast(t to x); while (hist.isNotEmpty() && t - hist.first().first > 400_000L) hist.removeFirst()
        // fantasmas: fijar entrada y resolver
        val it = fantasmas.iterator()
        while (it.hasNext()) { val f = it.next()
            if (f.xEnt.isNaN() && t >= f.tEntrada) f.xEnt = precioEn(f.tEntrada) ?: x
            if (t >= f.tSalida) { it.remove()
                val xs = precioEn(f.tSalida) ?: x
                if (!f.xEnt.isNaN() && xs != f.xEnt) { val g = if (f.dir > 0) xs > f.xEnt else xs < f.xEnt; aprender(f.clave, f.h, g)
                    logs.add(String.format(Locale.US, "%d,%s,%d,%s,%s,%d,%.6f,%.6f,%d", f.t0, activo, segVela, f.clave, if (f.dir > 0) "SUBE" else "BAJA", f.h, f.xEnt, xs, if (g) 1 else 0)) } } }
        // señales mostradas: contador por precio
        val im = mostradas.iterator()
        while (im.hasNext()) { val m = im.next(); if (t >= m.tFin) { im.remove(); val xs = precioEn(m.tFin) ?: x
            if (xs != m.x) { if ((xs > m.x) == (m.dir > 0)) senalesW++ else senalesL++ } } }
        // velas
        val b = t / (segVela * 1000L) * segVela * 1000L
        val c0 = cur
        var cerro = false
        if (c0 == null || c0.t != b) { if (c0 != null) { velas.add(c0); if (velas.size > 200) velas.removeAt(0); cerro = true }; cur = Vela(b, c0?.c ?: x, x, x, x) }
        val c = cur!!; c.h = max(c.h, x); c.l = min(c.l, x); c.c = x
        if (!cerro && !forzar) return ultima?.takeIf { t < it.validaHasta + segVela * 1000L }
        forzar = false
        // ── análisis al cierre de vela ──
        val lect = leer()
        val hVenc = vencS.coerceIn(5, 300)
        val hs = (HS.toList() + hVenc).distinct()
        for ((k, v) in lect) for (h in hs) fantasmas.add(Fantasma(t, t + latenciaMs, t + latenciaMs + h * 1000L, v.first, k, h))
        while (fantasmas.size > 3000) fantasmas.removeAt(0)
        if (lect.isEmpty()) { ultima = Senal(t, activo, 0, "", "", 0.5, 0, 0, 0.5, 0, hVenc, "BAJA", listOf("Sin lectura clara en las últimas velas"), velas.size, x, t + 5_000L); return ultima }
        val desc = descuento()
        // V8.6.2: se elige la lectura por su acierto EN EL VENCIMIENTO QUE SE VA A OPERAR (antes se elegía la mejor en
        // cualquier plazo, p. ej. rebote a 30 s, y se operaba a 20 s). Rebote y rechazo no disparan operaciones:
        // en todas las sesiones quedaron bajo 50 % (1-dic: rebote 45 %, rechazo 47 %); siguen votando y midiéndose.
        var mejor: Triple<String, Int, Pair<Double, Int>>? = null
        for (k in lect.keys) { if (k in excluidas) continue; val e = estimar(k, hVenc); val p = e.first - desc
            if (mejor == null || p > mejor.third.first - desc) mejor = Triple(k, hVenc, e) }
        if (mejor == null) { ultima = Senal(t, activo, 0, "", "", 0.5, 0, 0, 0.5, 0, hVenc, "BAJA", listOf("Solo leen rebote/rechazo (excluidas por bajo acierto)"), velas.size, x, t + 5_000L); return ultima }
        val (kM, hM, eM) = mejor
        val dir = lect[kM]!!.first
        val (pv, nv) = estimar(kM, hVenc)
        val conf = eM.first - desc
        val calidad = when { conf >= 0.58 && eM.second >= 40 -> "ALTA"; conf >= 0.545 && eM.second >= 25 -> "MEDIA"; else -> "BAJA" }
        val razones = ArrayList<String>()
        razones.add(lect[kM]!!.second)
        for ((k, v) in lect) if (k != kM && v.first == dir && razones.size < 3) razones.add(v.second)
        for ((k, v) in lect) if (v.first != dir && razones.size < 4) { razones.add("En contra: " + v.second.replaceFirstChar { it.lowercase() }); break }
        ultima = Senal(t, activo, dir, kM, NOMBRES[kM] ?: kM, conf, eM.second, hM, pv - desc, nv, hVenc, calidad, razones, velas.size, x, t + 5_000L)
        if (calidad != "BAJA" && t - ultMostradaT >= hM * 1000L) { ultMostradaT = t; mostradas.add(Mostrada(t, t + latenciaMs + hM * 1000L, dir, precioEn(t + latenciaMs) ?: x)) }
        return ultima
    }

    fun velasListas() = velas.size
    fun segundosParaCierre(t: Long): Int { val fin = (t / (segVela * 1000L) + 1) * segVela * 1000L; return ((fin - t + 999) / 1000).toInt() }
    var medidasHistoricas = 0; private set
    private var forzar = false
    private val sembrados = HashSet<String>()

    /**
     * V8.3.1 · Arranque inmediato: toma las velas que se ven en el gráfico de Olymp (ya convertidas a precio) como historia,
     * y las usa también para medir cada lectura en el pasado (qué hizo el precio 30/60/120 s después).
     * Así no hay que esperar 5 minutos juntando velas: analiza desde el primer segundo.
     */
    @Synchronized fun sembrar(t: Long, act: String, seg: Int, pantalla: List<Vela>) {
        if (act.isEmpty() || seg != segVela || act != activo || pantalla.size < MIN_VELAS + 4) return
        if (velas.size >= MIN_VELAS) return
        val cerradas = pantalla.dropLast(1)                      // la última se está formando
        val b = t / (segVela * 1000L) * segVela * 1000L
        val conT = cerradas.mapIndexed { i, v -> Vela(b - (cerradas.size - i) * segVela * 1000L, v.o, v.h, v.l, v.c) }
        velas.clear(); velas.addAll(conT.takeLast(200)); forzar = true
        val clave = "$act|$seg"
        if (!sembrados.add(clave)) return
        // medir en el pasado: lectura en la vela i, resultado con el cierre de la vela i + h/seg
        for (i in MIN_VELAS until conT.size) {
            val lect = leer(conT.subList(0, i))
            for ((k, v) in lect) for (h in HS) {
                if (h % segVela != 0) continue
                val j = i - 1 + h / segVela
                if (j >= conT.size) continue
                val x0 = conT[i - 1].c; val x1 = conT[j].c
                if (x1 == x0) continue
                aprender(k, h, if (v.first > 0) x1 > x0 else x1 < x0); medidasHistoricas++
            }
        }
    }

    /** Resultado real (verificado por saldo) de una operación que salió del escáner. */
    @Synchronized fun resultadoReal(pEsperado: Double, gano: Boolean, t: Long = 0L) { if (t > 0L) decaerJuez(t)
        juezEsperado = juezEsperado * 0.985 + (pEsperado + descuento()); juezGanadas = juezGanadas * 0.985 + (if (gano) 1.0 else 0.0); juezN = juezN * 0.985 + 1.0
    }

    @Synchronized fun toJson(): JSONObject {
        val o = JSONObject(); val e = JSONObject()
        for ((k, v) in est) e.put(k, org.json.JSONArray(listOf(v.w, v.n)))
        o.put("est", e); o.put("juez", org.json.JSONArray(listOf(juezEsperado, juezGanadas, juezN, juezT.toDouble())))
        return o
    }

    @Synchronized fun fromJson(o: JSONObject?) {
        if (o == null) return
        try {
            val e = o.optJSONObject("est"); if (e != null) for (k in e.keys()) { val a = e.getJSONArray(k); est[k] = Est(a.getDouble(0), a.getDouble(1)) }
            o.optJSONArray("juez")?.let { if (it.length() >= 3) { juezEsperado = it.getDouble(0); juezGanadas = it.getDouble(1); juezN = it.getDouble(2); juezT = if (it.length() >= 4) it.getDouble(3).toLong() else 0L } }
        } catch (ex: Exception) { }
    }

    fun informe(): String {
        val sb = StringBuilder("ESCÁNER DE SEÑALES · acierto medido por lectura y vencimiento\n\n")
        val claves = NOMBRES.keys
        synchronized(this) {
            for (k in claves) { sb.append(NOMBRES[k]).append(":\n")
                for (h in HS) { val g = est["*|$k|$h"]
                    if (g == null || g.n < 1) { sb.append("   $h s: sin medidas\n"); continue }
                    val p = g.w / g.n; val z = (p - 0.5) / (0.5 / sqrt(g.n))
                    sb.append(String.format(Locale.US, "   %d s: %.1f %% de %.0f (z %.1f)\n", h, 100 * p, g.n, z)) } }
            sb.append(String.format(Locale.US, "\nSeñales mostradas hoy (medidas por precio): %d ganadas · %d perdidas\n", senalesW, senalesL))
            if (juezN >= 1) sb.append(String.format(Locale.US, "Juez Olymp: esperaba %.0f %%, pagó %.0f %% → descuento %.1f puntos\n", 100 * juezEsperado / juezN, 100 * juezGanadas / juezN, 100 * descuento()))
        }
        return sb.toString()
    }

    fun tasaSenales(): Double = if (senalesW + senalesL == 0) Double.NaN else senalesW.toDouble() / (senalesW + senalesL)
    @Suppress("unused") private fun e(x: Double) = exp(x)
}
