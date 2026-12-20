package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * V7.23 · CONSEJO DE AGENTES + JUEZ.
 *
 * Nueve agentes (seis desde V7.23, tres más en V7.24) miran el MISMO gráfico, cada uno una cosa distinta, y votan SUBE (+1), BAJA (−1) o se abstienen (0):
 *  1. TENDENCIA   · hacia dónde fue el precio en 5 min (eficiencia del recorrido).
 *  2. EXTREMOS    · si el precio está estirado frente a sus últimos 3 min (espera el rebote).
 *  3. IMPULSO     · el empuje de los últimos 20 s comparado con lo que se mueve normalmente.
 *  4. RETROCESO   · en tendencia, un retroceso corto suele retomar la tendencia.
 *  5. MAPA        · lo que viene haciendo el precio en este mismo escenario (mapa en vivo de la brújula).
 *  6. MARCADOR    · qué dirección viene ganando en los resultados de los últimos 20 min.
 *  7. CINTA       · (V7.24) 6 medias de 15 s a 3 min: ordenadas y abriéndose = tendencia fuerte; enredadas = de lado.
 *  8. ESCALAS     · (V7.24) el precio a 15 s, 1 min y 4 min: vota solo si las tres escalas van para el mismo lado.
 *  9. RANGO       · (V7.24) con la cinta enredada (mercado de lado), apuesta a que el último empujón se devuelve.
 * 10. BORDES      · (V7.25) piso y techo del rango de 4 min: de lado apuesta al rebote; con la cinta ordenada y
 *                   abriéndose, a que lo rompe a favor de la tendencia.
 * 11. PERSIGUE    · (V7.25) empujón fuerte de 20 s a favor de la cinta → lo sigue. Tiene además su propia memoria
 *                   larga (vida media 30 min): si en fantasma acierta ≥ 55 % con ≥ 20 lecturas, el bot puede operarlo.
 *
 * Cada 10 s cada agente deja una lectura en FANTASMA a [hz] segundos (el vencimiento en uso) y se anota si acertó.
 * El JUEZ pesa a cada agente por su acierto reciente (vida media [vidaMin] min): el que acierta más del 50 % suma
 * a favor de lo que vota; el que acierta menos no cuenta. Así aprende EN LA SESIÓN qué mirada entiende mejor el
 * mercado de ese momento, sin esperar a otra versión.
 *
 * Modos: OBSERVADOR = vota y registra qué habría pasado, sin tocar ninguna operación. ACTIVO = si el juez está
 * claramente EN CONTRA de una entrada, la deja en fantasma. El umbral de veto se ajusta solo con lo que hacen las
 * entradas vetadas (si empiezan a ganar, veta menos; si siguen perdiendo, afina).
 */
class ConsejoV7 {
    companion object {
        const val APAGADO = 0; const val OBSERVADOR = 1; const val ACTIVO = 2
        val NOMBRES = arrayOf("Tendencia", "Extremos", "Impulso", "Retroceso", "Mapa", "Marcador", "Cinta", "Escalas", "Rango", "Bordes", "Persigue")
        const val BORDES = 9; const val PERSIGUE = 10
        /** Periodos de la cinta en muestras de 5 s (≈ 15 s … 3 min). */
        val PERIODOS = intArrayOf(3, 5, 8, 13, 21, 34)
        const val CAB = "epoch_ms,evento,direccion,apoyo,umbral,votos,acierto_juez,juez_n,resultado,detalle"
        private fun f2(x: Double) = String.format(Locale.US, "%.3f", x)
    }

    @Volatile var modo = OBSERVADOR
    var vidaMin = 6.0
    var nMin = 6.0
    /** Apoyo (−∞..+∞) por debajo del cual el juez veta en modo activo. Se ajusta solo entre [umbralMin, umbralMax]. */
    var umbral = -0.06; private set
    var umbralMin = -0.20; var umbralMax = -0.02
    @Volatile var hz = 30

    private class Marc(var g: Double = 0.0, var n: Double = 0.0, var t: Long = 0L)
    private val marc = Array(NOMBRES.size) { Marc() }
    private val juez = Marc()
    private class Lect(val t: Long, val hz: Int, val votos: IntArray, val juezDir: Int, var ent: Double? = null)
    private val lect = ArrayList<Lect>()
    private class Pend(val t: Long, val dir: Int, val vencS: Int, val apoyo: Double, val veto: Boolean, val real: Boolean, var ent: Double? = null)
    private val pend = ArrayList<Pend>()
    private var lectT = 0L
    private var estadoT = 0L
    val logs = ConcurrentLinkedQueue<String>()

    // estadísticas de la sesión (lo que el usuario ve)
    var aFavorG = 0; private set; var aFavorN = 0; private set
    var enContraG = 0; private set; var enContraN = 0; private set
    var vetos = 0; private set; var vetosPerdian = 0; private set
    private val vetoRes = ArrayDeque<Boolean>()
    private var desdeAjuste = 0

    class Veredicto(val apoyo: Double, val votos: IntArray, val pesos: DoubleArray, val aFavor: Int, val enContra: Int, val juezP: Double, val juezN: Double)

    /** Estado de la cinta: +1 ordenada al alza, −1 a la baja, 0 enredada; abre = la cinta se está abriendo. */
    class Cinta(val estado: Int, val abre: Boolean, val ancho: Double, val emas: DoubleArray) {
        val texto get() = when { estado > 0 && abre -> "cinta ▲ abriéndose"; estado > 0 -> "cinta ▲"; estado < 0 && abre -> "cinta ▼ abriéndose"; estado < 0 -> "cinta ▼"; else -> "cinta enredada (de lado)" }
    }
    private fun emasEn(t: Long, precio: (Long) -> Double?): DoubleArray? {
        val n = 120; val xs = DoubleArray(n); var k = 0
        for (i in n - 1 downTo 0) { val p = precio(t - i * 5_000L) ?: continue; xs[k++] = p }
        if (k < 40) return null
        val e = DoubleArray(PERIODOS.size) { xs[0] }
        for (i in 0 until k) for (j in PERIODOS.indices) { val a = 2.0 / (PERIODOS[j] + 1); e[j] += a * (xs[i] - e[j]) }
        return e
    }
    fun cinta(t: Long, precio: (Long) -> Double?): Cinta? {
        val e = emasEn(t, precio) ?: return null
        val sube = (0 until e.size - 1).all { e[it] > e[it + 1] }; val baja = (0 until e.size - 1).all { e[it] < e[it + 1] }
        val ancho = e[0] - e[e.size - 1]
        val antes = emasEn(t - 20_000L, precio)
        val abre = antes != null && abs(ancho) > abs(antes[0] - antes[antes.size - 1]) * 1.05
        return Cinta(if (sube) 1 else if (baja) -1 else 0, abre, ancho, e)
    }
    @Volatile var ultimaCinta: Cinta? = null; private set
    @Volatile var ultimoRango: Triple<Double, Double, Double>? = null; private set

    // ---- V7.25 · memoria larga de PERSIGUE (decide si el bot puede operarlo) ----
    var persigueVidaMin = 30.0; var persigueUmbral = 0.55; var persigueNMin = 20.0
    @Volatile var persigueOperable = true
    private val persLargo = Marc()
    private fun decL(m: Marc, t: Long) { if (m.t > 0 && t > m.t) { val d = Math.pow(0.5, (t - m.t) / 60_000.0 / persigueVidaMin); m.g *= d; m.n *= d }; if (t > m.t) m.t = t }
    @Synchronized fun persigueAcierto(t: Long): Pair<Double, Double> {
        val d = if (persLargo.t > 0 && t > persLargo.t) Math.pow(0.5, (t - persLargo.t) / 60_000.0 / persigueVidaMin) else 1.0
        val n = persLargo.n * d; return (if (n > 0) persLargo.g * d / n else 0.0) to n
    }
    /** ¿Persigue ya se ganó el derecho a operar? (≥ 55 % en fantasma con ≥ 20 lecturas recientes) */
    fun persigueListo(t: Long): Boolean { if (modo == APAGADO || !persigueOperable) return false; val (p, n) = persigueAcierto(t); return n >= persigueNMin && p >= persigueUmbral }
    private var persigueEstado = false

    /** Votos de los agentes ahora. +1 = SUBE, −1 = BAJA, 0 = no opina. */
    fun votos(t: Long, precio: (Long) -> Double?, b: BrujulaV7): IntArray {
        val v = IntArray(NOMBRES.size)
        val r = b.recorrido(t, precio) ?: return v
        val (eff, movMin) = r
        val p0 = precio(t) ?: return v
        // 1 · tendencia
        v[0] = if (eff > 0.35) 1 else if (eff < -0.35) -1 else 0
        // 2 · extremos: z del precio frente a los últimos 3 min (cada 10 s)
        val xs = ArrayList<Double>(); for (k in 1..18) { val p = precio(t - k * 10_000L) ?: break; xs.add(p) }
        if (xs.size >= 9) {
            val m = xs.average(); val sd = sqrt(xs.sumOf { (it - m) * (it - m) } / xs.size)
            if (sd > 1e-9) { val z = (p0 - m) / sd; v[1] = if (z > 1.6) -1 else if (z < -1.6) 1 else 0 }
        }
        // 3 · impulso de 20 s
        val p20 = precio(t - 20_000L)
        val m1 = if (p20 != null && movMin > 1e-9) (p0 - p20) / movMin else 0.0
        v[2] = if (m1 > 0.5) 1 else if (m1 < -0.5) -1 else 0
        // 4 · retroceso: tendencia de 5 min y los últimos 20 s en contra → apuesta a que retoma
        v[3] = if (v[0] != 0 && m1 * v[0] < -0.3) v[0] else 0
        // 5 · mapa en vivo
        val esc = b.escenario(t, precio)
        if (esc != null) { val (pu, n) = b.pSube(t, esc, hz); if (n >= b.nMinMapa) v[4] = if (pu >= 0.54) 1 else if (pu <= 0.46) -1 else 0 }
        // 6 · marcador de resultados
        val l = b.ultima
        if (l != null && l.nS >= 3 && l.nB >= 3) { val d = l.gS.toDouble() / l.nS - l.gB.toDouble() / l.nB; v[5] = if (d > 0.15) 1 else if (d < -0.15) -1 else 0 }
        // 7 · cinta: solo opina con las medias ordenadas y abriéndose
        val c = cinta(t, precio); ultimaCinta = c
        if (c != null && c.estado != 0 && c.abre) v[6] = c.estado
        // 8 · escalas 15 s / 1 min / 4 min, todas para el mismo lado y con movimiento real
        val d15 = precio(t - 15_000L)?.let { p0 - it }; val d60 = precio(t - 60_000L)?.let { p0 - it }; val d240 = precio(t - 240_000L)?.let { p0 - it }
        if (d15 != null && d60 != null && d240 != null && movMin > 1e-9) {
            val s1 = sign(d15); val s2 = sign(d60); val s3 = sign(d240)
            if (s1 != 0.0 && s1 == s2 && s2 == s3 && abs(d60) > 0.3 * movMin) v[7] = s1.toInt()
        }
        // 9 · rango: con la cinta enredada, el último empujón tiende a devolverse
        if (c != null && c.estado == 0 && abs(m1) > 0.4) v[8] = if (m1 > 0) -1 else 1
        // 10 · bordes del rango de 4 min (sin los últimos 15 s)
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE; var k = 0
        var tt = t - 240_000L; while (tt <= t - 15_000L) { precio(tt)?.let { lo = minOf(lo, it); hi = maxOf(hi, it); k++ }; tt += 5_000L }
        if (k >= 25 && hi > lo && c != null) {
            val pos = (p0 - lo) / (hi - lo)
            if (c.estado == 0) { if (pos < 0.12) v[BORDES] = 1 else if (pos > 0.88) v[BORDES] = -1 }
            else if (c.abre && ((c.estado > 0 && pos > 0.88) || (c.estado < 0 && pos < 0.12))) v[BORDES] = c.estado
            ultimoRango = Triple(lo, hi, pos)
        }
        // 11 · persigue: empujón fuerte a favor de la cinta ordenada
        if (c != null && c.estado != 0 && sign(m1).toInt() == c.estado && abs(m1) > 0.5) v[PERSIGUE] = c.estado
        return v
    }

    private fun dec(m: Marc, t: Long) { if (m.t > 0 && t > m.t) { val d = Math.pow(0.5, (t - m.t) / 60_000.0 / vidaMin); m.g *= d; m.n *= d }; if (t > m.t) m.t = t }
    private fun leerM(m: Marc, t: Long): Pair<Double, Double> {
        val d = if (m.t > 0 && t > m.t) Math.pow(0.5, (t - m.t) / 60_000.0 / vidaMin) else 1.0
        return (m.g * d + 2) / (m.n * d + 4) to m.n * d
    }
    /** Peso de cada agente: ventaja sobre el 50 % (0 si no tiene evidencia o acierta menos de la mitad). */
    @Synchronized fun pesos(t: Long): DoubleArray = DoubleArray(NOMBRES.size) { k -> val (p, n) = leerM(marc[k], t); if (n >= nMin && p > 0.5) p - 0.5 else 0.0 }
    @Synchronized fun aciertoAgente(k: Int, t: Long) = leerM(marc[k], t)
    @Synchronized fun aciertoJuez(t: Long) = leerM(juez, t)

    /** Opinión del juez sobre una entrada en dirección [dir] (±1). Apoyo > 0 = a favor; < 0 = en contra. */
    @Synchronized fun veredicto(t: Long, dir: Int, precio: (Long) -> Double?, b: BrujulaV7): Veredicto {
        val v = votos(t, precio, b); val w = pesos(t)
        var apoyo = 0.0; var af = 0; var ec = 0
        for (k in v.indices) { if (v[k] == 0 || w[k] <= 0) continue; apoyo += w[k] * v[k] * dir; if (v[k] == dir) af++ else ec++ }
        val (jp, jn) = leerM(juez, t)
        return Veredicto(apoyo, v, w, af, ec, jp, jn)
    }
    private fun direccionJuez(t: Long, v: IntArray): Int {
        val w = pesos(t); var s = 0.0; for (k in v.indices) s += w[k] * v[k]
        return if (s > 0.04) 1 else if (s < -0.04) -1 else 0
    }

    /** ¿Veta esta entrada? Solo en modo ACTIVO, con apoyo bajo el umbral y un juez que viene acertando. */
    fun vetaria(ver: Veredicto): Boolean = ver.apoyo <= umbral && ver.enContra > ver.aFavor && ver.juezN >= 8 && ver.juezP >= 0.52
    fun veta(ver: Veredicto): Boolean = modo == ACTIVO && vetaria(ver)

    /** Registra una entrada candidata (real o vetada) para medir después si el juez tenía razón. */
    @Synchronized fun anotar(t: Long, dir: Int, vencS: Int, ver: Veredicto, vetada: Boolean) {
        pend.add(Pend(t, dir, vencS, ver.apoyo, vetada || vetaria(ver), !vetada))
        if (pend.size > 200) pend.removeAt(0)
        logs.add("$t,${if (vetada) "veta" else "opina"},${if (dir > 0) "SUBE" else "BAJA"},${f2(ver.apoyo)},${f2(umbral)},${votosTxt(ver.votos)},${f2(ver.juezP)},${f2(ver.juezN)},,\"" +
            texto(ver, dir).replace("\"", "'") + (if (modo == OBSERVADOR) " (observador)" else "") + "\"")
    }

    fun texto(ver: Veredicto, dir: Int): String {
        val total = ver.aFavor + ver.enContra
        val dice = if (ver.apoyo > 0.02) "a favor" else if (ver.apoyo < -0.02) "en contra" else "dividido"
        return String.format(Locale.US, "🏛 Consejo %s (%d de %d a favor · juez %.0f %%)", dice, ver.aFavor, total, ver.juezP * 100)
    }
    private fun votosTxt(v: IntArray) = v.joinToString("") { when (it) { 1 -> "+"; -1 -> "-"; else -> "0" } }

    /** Cada precio: lecturas en fantasma de cada agente y del juez, y resolución de las entradas anotadas. */
    @Synchronized fun tick(t: Long, x: Double, latMs: Long, precio: (Long) -> Double?, b: BrujulaV7) {
        if (modo == APAGADO) return
        val it = lect.iterator()
        while (it.hasNext()) { val l = it.next()
            if (l.ent == null && t >= l.t + latMs) l.ent = x
            val e = l.ent ?: continue
            if (t < l.t + latMs + l.hz * 1000L) continue
            it.remove(); if (x == e) continue
            val s = sign(x - e).toInt()
            for (k in l.votos.indices) if (l.votos[k] != 0) { dec(marc[k], t); marc[k].n += 1.0; if (l.votos[k] == s) marc[k].g += 1.0 }
            if (l.votos.size > PERSIGUE && l.votos[PERSIGUE] != 0) { decL(persLargo, t); persLargo.n += 1.0; if (l.votos[PERSIGUE] == s) persLargo.g += 1.0 }
            if (l.juezDir != 0) { dec(juez, t); juez.n += 1.0; if (l.juezDir == s) juez.g += 1.0 }
        }
        val ip = pend.iterator()
        while (ip.hasNext()) { val p = ip.next()
            if (p.ent == null && t >= p.t + latMs) p.ent = x
            val e = p.ent ?: continue
            if (t < p.t + latMs + p.vencS * 1000L) continue
            ip.remove(); if (x == e) continue
            val gano = sign(x - e).toInt() == p.dir
            if (p.apoyo > 0.02) { aFavorN++; if (gano) aFavorG++ } else if (p.veto) { enContraN++; if (gano) enContraG++ }
            if (!p.real) { vetos++; if (!gano) vetosPerdian++ }
            if (p.veto) { vetoRes.addLast(gano); while (vetoRes.size > 20) vetoRes.removeFirst(); adaptar(t) }
            logs.add("$t,resultado,${if (p.dir > 0) "SUBE" else "BAJA"},${f2(p.apoyo)},${f2(umbral)},,,,${if (gano) "gana" else "pierde"},\"" +
                (if (!p.real) "vetada" else if (p.veto) "el juez la habría vetado" else if (p.apoyo > 0.02) "el juez estaba a favor" else "juez dividido") + "\"")
        }
        if (t - lectT >= 10_000L) { lectT = t
            val v = votos(t, precio, b)
            if (v.any { it != 0 }) lect.add(Lect(t, hz, v, direccionJuez(t, v)))
            if (lect.size > 400) lect.subList(0, lect.size - 400).clear()
        }
        val listo = persigueListo(t)
        if (listo != persigueEstado) { persigueEstado = listo; val (pp, nn) = persigueAcierto(t)
            logs.add("$t,persigue_${if (listo) "habilitado" else "en_espera"},,,,,${f2(pp)},${f2(nn)},,\"" +
                (if (listo) String.format(Locale.US, "Persigue acierta %.0f %% en fantasma (%.0f lecturas): el bot ya puede operarlo", pp * 100, nn)
                 else String.format(Locale.US, "Persigue bajó a %.0f %% (%.0f lecturas): vuelve a solo fantasma", pp * 100, nn)) + "\"") }
        if (t - estadoT >= 60_000L) { estadoT = t
            val (jp, jn) = leerM(juez, t)
            logs.add("$t,estado,,,${f2(umbral)},${votosTxt(votos(t, precio, b))},${f2(jp)},${f2(jn)},,\"" + resumen(t) + "\"") }
    }

    /** Si las entradas que el juez veta empiezan a ganar, veta menos; si siguen perdiendo, afina un poco. */
    private fun adaptar(t: Long) {
        desdeAjuste++
        if (vetoRes.size < 10 || desdeAjuste < 6) return
        val wr = vetoRes.count { it }.toDouble() / vetoRes.size
        val antes = umbral
        if (wr >= 0.56) umbral = maxOf(umbralMin, umbral - 0.03) else if (wr <= 0.44) umbral = minOf(umbralMax, umbral + 0.02)
        if (umbral != antes) { desdeAjuste = 0
            logs.add("$t,ajuste,,,${f2(umbral)},,,,,\"" + (if (umbral < antes) "lo que vetaba ganaba ${(wr * 100).toInt()} %: veta menos" else "lo que vetaba perdía ${(100 - wr * 100).toInt()} %: afina") + "\"") }
    }

    /** Agentes ordenados por acierto reciente, para la burbuja y el registro. */
    @Synchronized fun resumen(t: Long): String {
        val l = NOMBRES.indices.map { k -> Triple(NOMBRES[k], leerM(marc[k], t).first, leerM(marc[k], t).second) }.filter { it.third >= nMin }.sortedByDescending { it.second }
        if (l.isEmpty()) return "midiendo a los agentes" + (ultimaCinta?.let { " · " + it.texto } ?: "")
        return l.take(3).joinToString(" · ") { String.format(Locale.US, "%s %.0f %%", it.first, it.second * 100) } + (ultimaCinta?.let { " · " + it.texto } ?: "")
    }
    fun textoBurbuja(t: Long): String {
        if (modo == APAGADO) return ""
        val (jp, jn) = aciertoJuez(t)
        val m = if (modo == ACTIVO) "decide" else "observa"
        val s = StringBuilder(String.format(Locale.US, "🏛 Consejo (%s): juez %s · mejores: %s", m, if (jn >= nMin) String.format(Locale.US, "%.0f %%", jp * 100) else "midiendo", resumen(t)))
        if (aFavorN > 0) s.append(String.format(Locale.US, "\n   a favor ganaron %d/%d", aFavorG, aFavorN))
        if (enContraN > 0) s.append(String.format(Locale.US, " · en contra ganaron %d/%d", enContraG, enContraN))
        if (vetos > 0) s.append(String.format(Locale.US, " · vetos acertados %d/%d", vetosPerdian, vetos))
        val (pp, nn) = persigueAcierto(t)
        s.append(if (nn < 1) "\n   🏃 Persigue: midiendo en fantasma" else String.format(Locale.US, "\n   🏃 Persigue %.0f %% (%.0f) · %s", pp * 100, nn,
            if (persigueListo(t)) "OPERA" else if (!persigueOperable) "solo fantasma (apagado)" else "fantasma hasta 55 %"))
        return s.toString()
    }

    @Synchronized fun toJson(): JSONObject {
        val a = JSONArray(); for (m in marc) a.put(JSONArray().put(m.g).put(m.n).put(m.t))
        return JSONObject().put("m", a).put("j", JSONArray().put(juez.g).put(juez.n).put(juez.t)).put("umbral", umbral).put("pl", JSONArray().put(persLargo.g).put(persLargo.n).put(persLargo.t))
    }
    @Synchronized fun fromJson(o: JSONObject) {
        o.optJSONArray("m")?.let { a -> for (k in 0 until minOf(a.length(), marc.size)) { val r = a.getJSONArray(k); marc[k].g = r.getDouble(0); marc[k].n = r.getDouble(1); marc[k].t = r.getLong(2) } }
        o.optJSONArray("j")?.let { juez.g = it.getDouble(0); juez.n = it.getDouble(1); juez.t = it.getLong(2) }
        umbral = o.optDouble("umbral", -0.06).coerceIn(umbralMin, umbralMax)
        o.optJSONArray("pl")?.let { persLargo.g = it.getDouble(0); persLargo.n = it.getDouble(1); persLargo.t = it.getLong(2) }
    }
}
