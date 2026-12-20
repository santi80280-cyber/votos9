package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.sign

/**
 * V7.17 · BRÚJULA DE TENDENCIA. Antes de cada entrada mira dos cosas:
 *  1. MARCADOR POR DIRECCIÓN: cuántas ganó SUBE y cuántas ganó BAJA en los últimos [Cfg.ventanaMin] minutos
 *     (operaciones reales + lecturas en fantasma ya vencidas; solo resultados conocidos, sin mirar el futuro).
 *  2. PROYECCIÓN DEL PRECIO: qué parte del recorrido de los últimos 5 minutos fue en una sola dirección
 *     (eficiencia de −1 a +1: +1 = subió limpio, −1 = bajó limpio, 0 = de lado).
 * Puntaje de una entrada = (acierto de su dirección − acierto de la contraria) + eficiencia × dirección.
 * Si el puntaje es ≤ [umbral] (va claramente EN CONTRA de lo que el mercado viene haciendo), la entrada queda en
 * FANTASMA: no arriesga dinero, pero se sigue midiendo. A favor o sin tendencia clara: todo igual que antes.
 *
 * APRENDE SOLA: cada entrada frenada se resuelve por precio. Si las frenadas empiezan a ganar (el mercado cambió),
 * el umbral se relaja y frena menos; si siguen perdiendo, se afina un poco. Nunca se apaga sola ni frena todo.
 *
 * Evidencia (419 operaciones reales 19–22/11): con umbral −0,3 opera 289 (54,0 %, +12,1 u) y frena 130 que iban
 * 43,8 % (−20 u); sin brújula 51 % (−7,9 u). Mejora en los dos grupos de sesiones por separado.
 */
class BrujulaV7 {
    class Cfg {
        var activo = true
        var ventanaMin = 20
        var minPorLado = 3
        var umbralMin = -0.8      // lo más permisivo (frena muy poco)
        var umbralMax = -0.2      // lo más estricto
    }
    val cfg = Cfg()
    var umbral = -0.3; private set

    class Lectura(val puntaje: Double, val sesgo: Double, val gS: Int, val nS: Int, val gB: Int, val nB: Int, val eff: Double,
                  val pMapa: Double = 0.5, val nMapa: Double = 0.0, val escenario: String = "", val dir: Int = 1,
                  val lider: Int = 0, val fam: Int = 0, val wS: Double = 0.5, val wC: Double = 0.5)

    /** V7.20 · selector de personalidad (seguidor / contrario), se ajusta solo. */
    val pers = PersonalidadV7()
    var usarPersonalidad = true

    // ===================== V7.18 · MAPA DEL MERCADO EN VIVO =====================
    /**
     * Aprende DURANTE la sesión, cada 10 s, qué hace el precio en cada escenario: después de subir fuerte, de bajar
     * fuerte o de ir de lado (5 min), y según la última vela de 20 s. Cada 10 s lanza una lectura virtual a 30 y 60 s
     * y, al vencer, anota si subió. Lo viejo pierde peso (vida media [vidaMediaMin] min), así se adapta a mercados que
     * siguen la tendencia o que van y vienen (como el de velas grandes del 22/11 08:15). No espera a cerrar la sesión.
     */
    var vidaMediaMin = 15.0
    var nMinMapa = 15.0
    var pMalo = 0.47; var pBueno = 0.53
    private class Celda(var up: Double = 0.0, var tot: Double = 0.0, var t: Long = 0L)
    private val mapa = HashMap<String, Celda>()
    private class Lect(val t: Long, val hz: Int, val esc: String, var ent: Double? = null)
    private val lecturas = ArrayList<Lect>()
    private var mapaT = 0L

    /** Escenario actual: U/D/F = subió/bajó/de lado en 5 min · u/d/f = la última vela de 20 s. */
    fun escenario(t: Long, precio: (Long) -> Double?): String? {
        val (eff, movMin) = recorrido(t, precio) ?: return null
        val p0 = precio(t) ?: return null
        val p1 = precio(t - 20_000L); val m1 = if (p1 != null && movMin > 1e-9) (p0 - p1) / movMin else 0.0
        return (if (eff > 0.35) "U" else if (eff < -0.35) "D" else "F") + (if (m1 > 0.5) "u" else if (m1 < -0.5) "d" else "f")
    }

    /**
     * Eficiencia direccional y movimiento típico por minuto. Normal: 5 min con pasos de 1 min.
     * V7.19: si aún no hay 5 min de precio (inicio de sesión), usa lo que haya desde 90 s con pasos de 30 s,
     * así la brújula y el mapa ya opinan al terminar el sondeo en vez de esperar 5 minutos.
     */
    fun recorrido(t: Long, precio: (Long) -> Double?): Pair<Double, Double>? {
        val largo = precio(t - 300_000L) != null
        val paso = if (largo) 60_000L else 30_000L
        val pts = ArrayList<Double>()
        for (k in 0..(if (largo) 5 else 9)) { val p = precio(t - k * paso) ?: break; pts.add(p) }
        if (pts.size < 4) return null                    // menos de 90 s de precio
        var r = 0.0; for (k in 0 until pts.size - 1) r += abs(pts[k] - pts[k + 1]); if (r <= 1e-9) r = 1e-9
        val eff = ((pts[0] - pts.last()) / r).coerceIn(-1.0, 1.0)
        val porPaso = r / (pts.size - 1)
        val movMin = if (largo) porPaso else porPaso * Math.sqrt(2.0)
        return eff to movMin
    }

    /** Texto del sondeo: lo que va viendo del mercado mientras espera. */
    fun sondeoTxt(t: Long, precio: (Long) -> Double?): String {
        val r = recorrido(t, precio) ?: return "leyendo el precio"
        val e = escenario(t, precio)
        val dir = if (r.first > 0.35) "subiendo ▲" else if (r.first < -0.35) "bajando ▼" else "de lado ↔"
        return "precio $dir" + (if (e != null) " (${escTxt(e)})" else "") + String.format(Locale.US, " · mueve %.2f por minuto", r.second)
    }
    private fun hzDe(vencS: Int) = if (vencS < 45) 30 else 60
    private fun decaer(c: Celda, t: Long) { if (c.t > 0 && t > c.t) { val d = Math.pow(0.5, (t - c.t) / 60_000.0 / vidaMediaMin); c.up *= d; c.tot *= d }; c.t = maxOf(c.t, t) }
    /** Probabilidad de que el precio SUBA en [vencS] desde el escenario [esc], y evidencia efectiva. */
    @Synchronized fun pSube(t: Long, esc: String, vencS: Int): Pair<Double, Double> {
        val c = mapa["${hzDe(vencS)}|$esc"] ?: return 0.5 to 0.0
        val d = if (c.t > 0 && t > c.t) Math.pow(0.5, (t - c.t) / 60_000.0 / vidaMediaMin) else 1.0
        val up = c.up * d; val tot = c.tot * d
        return (up + 5) / (tot + 10) to tot
    }
    /** Anota una lectura vencida del mapa (también usado en pruebas). */
    @Synchronized fun aprenderMapa(t: Long, esc: String, hz: Int, subio: Boolean) {
        val c = mapa.getOrPut("$hz|$esc") { Celda() }; decaer(c, t); c.up += if (subio) 1.0 else 0.0; c.tot += 1.0 }
    @Synchronized private fun mapaTick(t: Long, x: Double, latMs: Long, precio: (Long) -> Double?) {
        val it = lecturas.iterator()
        while (it.hasNext()) { val l = it.next()
            if (l.ent == null && t >= l.t + latMs) l.ent = x
            val e = l.ent ?: continue
            if (t < l.t + latMs + l.hz * 1000L) continue
            it.remove(); if (x == e) continue
            aprenderMapa(t, l.esc, l.hz, x > e) }
        if (t - mapaT >= 10_000L) { mapaT = t
            val esc = escenario(t, precio)
            if (esc != null) { lecturas.add(Lect(t, 30, esc)); lecturas.add(Lect(t, 60, esc)) }
            if (lecturas.size > 400) lecturas.subList(0, lecturas.size - 400).clear() }
    }
    private val NOMBRE_ESC = mapOf('U' to "tras subir", 'D' to "tras bajar", 'F' to "de lado")
    fun escTxt(e: String) = (NOMBRE_ESC[e[0]] ?: e) + when (e.getOrNull(1)) { 'u' -> " + vela arriba"; 'd' -> " + vela abajo"; else -> "" }
    /** Resumen del mapa (60 s): en qué escenarios conviene comprar o vender ahora. */
    @Synchronized fun mapaTxt(t: Long): String {
        val l = ArrayList<String>()
        for ((k, _) in mapa) { if (!k.startsWith("60|")) continue; val e = k.substring(3); val (p, n) = pSube(t, e, 60)
            if (n >= nMinMapa && (p <= pMalo || p >= pBueno)) l.add(String.format(Locale.US, "%s: sube %.0f %%", escTxt(e), p * 100)) }
        return l.joinToString(" · ")
    }

    private class Res(val t: Long, val dir: Int, val gano: Boolean)
    private class Pend(val t: Long, val dir: Int, val vencS: Int, val puntaje: Double, var ent: Double? = null, val arranque: Boolean = false)

    // ===================== V7.21 · ARRANQUE CUIDADOSO =====================
    /** Exigencia del arranque (acierto en fantasma del estilo que manda). Se ajusta sola con las frenadas del arranque. */
    var umbralArranque = 0.58; private set
    private val frenArr = ArrayDeque<Boolean>()
    private var arrDesde = 0
    var arrTot = 0; private set
    var arrPerdian = 0; private set
    private fun adaptarArranque(t: Long) {
        arrDesde++
        if (frenArr.size < 8 || arrDesde < 6) return
        val wr = frenArr.count { it }.toDouble() / frenArr.size
        val antes = umbralArranque
        if (wr >= 0.62) umbralArranque = maxOf(0.54, umbralArranque - 0.02)       // frenaba ganadoras: más flexible
        else if (wr <= 0.45) umbralArranque = minOf(0.64, umbralArranque + 0.02)  // frenaba perdedoras: más exigente
        if (umbralArranque != antes) { arrDesde = 0
            logs.add("$t,ajuste_arranque,,,${f2(umbralArranque)},,,,,,,\"arranque: las frenadas ganaban ${(wr * 100).toInt()} %\"") }
    }
    /** ¿La entrada tiene una señal que las fantasmas confirman? (para operar sin colchón de ganancia) */
    fun confirmadaParaArranque(l: Lectura, forzada: Boolean): Boolean {
        val estilo = l.lider != 0 && l.fam == l.lider && maxOf(l.wS, l.wC) >= umbralArranque
        val mapa = !forzada && l.fam == 0 && l.nMapa >= nMinMapa && l.pMapa >= umbralArranque
        return estilo || mapa
    }
    private val res = ArrayDeque<Res>()
    private val pend = ArrayList<Pend>()
    private val frenadas = ArrayDeque<Boolean>()      // true = la frenada habría ganado
    private var desdeAjuste = 0
    var frenadasTot = 0; private set
    var frenadasPerdian = 0; private set
    val logs = ConcurrentLinkedQueue<String>()
    private var estadoT = 0L
    @Volatile var ultima: Lectura? = null; private set

    companion object {
        const val CAB = "epoch_ms,evento,direccion,puntaje,umbral,sube_g,sube_n,baja_g,baja_n,eficiencia_5m,resultado,detalle"
        private fun f2(x: Double) = String.format(Locale.US, "%.3f", x)
    }

    /** Resultado conocido de una lectura (fantasma o real): t = hora de entrada, dir = ±1. */
    @Synchronized fun registrar(t: Long, dir: Int, gano: Boolean) {
        if (dir == 0) return
        res.addLast(Res(t, dir, gano))
        val lim = t - 90 * 60_000L
        while (res.isNotEmpty() && res.first().t < lim) res.removeFirst()
        while (res.size > 4000) res.removeFirst()
    }

    @Synchronized private fun marcador(t: Long): IntArray {
        val desde = t - cfg.ventanaMin * 60_000L; val hasta = t - 65_000L
        val m = IntArray(4)
        for (r in res) { if (r.t < desde || r.t > hasta) continue
            if (r.dir > 0) { m[1]++; if (r.gano) m[0]++ } else { m[3]++; if (r.gano) m[2]++ } }
        return m
    }

    /** Eficiencia direccional de los últimos 5 min (muestreo por minuto). null si no hay precio suficiente. */
    fun eficiencia(t: Long, precio: (Long) -> Double?): Double? = recorrido(t, precio)?.first

    /** Lectura de la brújula para una entrada en dirección [dir] (±1) con vencimiento [vencS]. */
    fun leer(t: Long, dir: Int, precio: (Long) -> Double?, vencS: Int = 60): Lectura {
        val m = marcador(t)
        val eff = eficiencia(t, precio) ?: 0.0
        val hay = m[1] >= cfg.minPorLado && m[3] >= cfg.minPorLado
        val difSube = if (hay) m[0].toDouble() / m[1] - m[2].toDouble() / m[3] else 0.0
        val sesgo = difSube + eff
        val esc = escenario(t, precio) ?: ""
        val (pu, n) = if (esc.isNotEmpty()) pSube(t, esc, vencS) else 0.5 to 0.0
        val pl = pers.leer(t)
        val fam = if (abs(eff) > 0.35) (if (dir * eff > 0) 1 else -1) else 0
        val l = Lectura(sesgo * dir, sesgo, m[0], m[1], m[2], m[3], eff, if (dir > 0) pu else 1 - pu, n, esc, dir,
            if (usarPersonalidad) pl.lider else 0, fam, pl.wS, pl.wC)
        ultima = l
        return l
    }

    /**
     * Frena (fantasma) si: (a) el MAPA EN VIVO dice que en este escenario esa dirección viene perdiendo (p < 47 % con
     * evidencia ≥ 15), o (b) va contra la tendencia (puntaje ≤ umbral) y el mapa NO dice que en este escenario gana.
     * Evidencia 420 operaciones 19–22/11: opera 268 (55,2 %, +17,6 u); las 152 frenadas iban 42 %.
     */
    fun frena(l: Lectura): Boolean {
        if (!cfg.activo) return false
        val mapaMalo = l.nMapa >= nMinMapa && l.pMapa < pMalo
        val mapaBueno = l.nMapa >= nMinMapa && l.pMapa > pBueno
        // V7.20: la personalidad que va perdiendo en este momento queda en fantasma
        if (l.lider != 0 && l.fam != 0 && l.fam != l.lider) return true
        if (mapaMalo) return true
        // en modo CONTRARIO (vaivén) ir contra la tendencia es justamente lo que funciona: no se frena por eso
        if (l.lider == -1) return false
        return l.puntaje <= umbral && !mapaBueno
    }
    fun motivo(l: Lectura): String =
        if (l.lider != 0 && l.fam != 0 && l.fam != l.lider) String.format(Locale.US, "personalidad %s: ahora gana el %s (Seguidor %.0f %% · Contrario %.0f %%) y esta entrada es del otro estilo",
            pers.nombre(l.lider), if (l.lider == 1) "seguidor" else "contrario", l.wS * 100, l.wC * 100)
        else if (l.nMapa >= nMinMapa && l.pMapa < pMalo) String.format(Locale.US, "mapa en vivo: %s esa dirección gana solo %.0f %% (%.0f lecturas)", escTxt(l.escenario), l.pMapa * 100, l.nMapa)
        else "va contra la tendencia: " + corto(l)

    /** Registra una entrada frenada para medirla en fantasma. */
    @Synchronized fun frenar(t: Long, dir: Int, vencS: Int, l: Lectura, arranque: Boolean = false, motivoTxt: String? = null) {
        pend.add(Pend(t, dir, vencS, l.puntaje, arranque = arranque))
        if (pend.size > 200) pend.removeAt(0)
        logs.add("$t,frena,${if (dir > 0) "SUBE" else "BAJA"},${f2(l.puntaje)},${f2(umbral)},${l.gS},${l.nS},${l.gB},${l.nB},${f2(l.eff)},,\"" + (motivoTxt ?: motivo(l)).replace("\"", "'") + "\"")
    }

    /** Cada precio: resuelve las frenadas y deja un estado por minuto para el recorrido. */
    @Synchronized fun tick(t: Long, x: Double, latMs: Long, precio: (Long) -> Double?) {
        mapaTick(t, x, latMs, precio)
        try { pers.tick(t, x, latMs, precio) { recorrido(it, precio) } } catch (e: Exception) { }
        while (true) { logs.add(pers.logs.poll() ?: break) }
        val it = pend.iterator()
        while (it.hasNext()) { val p = it.next()
            if (p.ent == null && t >= p.t + latMs) p.ent = x
            val e = p.ent ?: continue
            if (t < p.t + latMs + p.vencS * 1000L) continue
            it.remove()
            if (x == e) continue
            val gano = sign(x - e).toInt() == p.dir
            if (p.arranque) { arrTot++; if (!gano) arrPerdian++
                frenArr.addLast(gano); while (frenArr.size > 20) frenArr.removeFirst(); adaptarArranque(t) }
            frenadasTot++; if (!gano) frenadasPerdian++
            frenadas.addLast(gano); while (frenadas.size > 30) frenadas.removeFirst()
            logs.add("$t,frena_res,${if (p.dir > 0) "SUBE" else "BAJA"},${f2(p.puntaje)},${f2(umbral)},,,,,,${if (gano) "gana" else "pierde"},")
            adaptar(t)
        }
        if (t - estadoT >= 60_000L) { estadoT = t
            val l = leer(t, 1, precio)
            logs.add("$t,estado,${if (l.sesgo > 0.3) "SUBE" else if (l.sesgo < -0.3) "BAJA" else "NEUTRO"},${f2(l.sesgo)},${f2(umbral)},${l.gS},${l.nS},${l.gB},${l.nB},${f2(l.eff)},,\"" +
                (if (l.escenario.isNotEmpty()) "ahora ${escTxt(l.escenario)}" else "") + " · " + pers.texto(t) + mapaTxt(t).let { if (it.isNotEmpty()) " · mapa: $it" else "" } + "\"") }
    }

    /** Aprende del resultado de las frenadas: si empiezan a ganar, frena menos; si siguen perdiendo, afina. */
    private fun adaptar(t: Long) {
        desdeAjuste++
        if (frenadas.size < 15 || desdeAjuste < 10) return
        val wr = frenadas.count { it }.toDouble() / frenadas.size
        val antes = umbral
        if (wr >= 0.56) umbral = maxOf(cfg.umbralMin, umbral - 0.1)
        else if (wr <= 0.46) umbral = minOf(cfg.umbralMax, umbral + 0.05)
        if (umbral != antes) { desdeAjuste = 0
            logs.add("$t,ajuste,,,${f2(umbral)},,,,,,," + (if (umbral < antes) "\"las frenadas ganaban ${(wr * 100).toInt()} %: frena menos\"" else "\"las frenadas perdían ${(100 - wr * 100).toInt()} %: afina\"")) }
    }

    fun texto(): String {
        val l = ultima ?: return "🧭 Brújula: midiendo"
        val dir = if (l.sesgo > 0.3) "SUBE ▲" else if (l.sesgo < -0.3) "BAJA ▼" else "sin tendencia clara"
        return pers.texto(System.currentTimeMillis()) + "\n🧭 Tendencia $dir · SUBE ${l.gS}/${l.nS} · BAJA ${l.gB}/${l.nB} · precio " + (if (l.eff > 0.3) "▲" else if (l.eff < -0.3) "▼" else "→") +
            (if (frenadasTot > 0) " · frenos acertados $frenadasPerdian/$frenadasTot" else "") +
            (if (l.escenario.isNotEmpty() && l.nMapa >= nMinMapa) String.format(Locale.US, "\n📈 Mapa en vivo (%s): sube %.0f %%", escTxt(l.escenario), (if (l.dir > 0) l.pMapa else 1 - l.pMapa) * 100) else "")
    }
    fun corto(l: Lectura) = String.format(Locale.US, "🧭 SUBE %d/%d · BAJA %d/%d · precio %s", l.gS, l.nS, l.gB, l.nB, if (l.eff > 0.3) "▲" else if (l.eff < -0.3) "▼" else "→")

    @Synchronized fun toJson(): JSONObject {
        val a = JSONArray(); for (r in res) a.put(JSONArray().put(r.t).put(r.dir).put(if (r.gano) 1 else 0))
        val f = JSONArray(); for (g in frenadas) f.put(if (g) 1 else 0)
        val mp = JSONObject(); for ((k, c) in mapa) mp.put(k, JSONArray().put(c.up).put(c.tot).put(c.t))
        return JSONObject().put("pers", pers.toJson()).put("umbral", umbral).put("res", a).put("fren", f).put("fTot", frenadasTot).put("fPerd", frenadasPerdian).put("uArr", umbralArranque).put("mapa", mp)
    }
    @Synchronized fun fromJson(o: JSONObject) {
        umbral = o.optDouble("umbral", -0.3).coerceIn(cfg.umbralMin, cfg.umbralMax)
        frenadasTot = o.optInt("fTot"); frenadasPerdian = o.optInt("fPerd"); umbralArranque = o.optDouble("uArr", 0.58).coerceIn(0.54, 0.64)
        res.clear(); o.optJSONArray("res")?.let { for (i in 0 until it.length()) { val r = it.getJSONArray(i); res.addLast(Res(r.getLong(0), r.getInt(1), r.getInt(2) == 1)) } }
        frenadas.clear(); o.optJSONArray("fren")?.let { for (i in 0 until it.length()) frenadas.addLast(it.getInt(i) == 1) }
        o.optJSONObject("pers")?.let { try { pers.fromJson(it) } catch (e: Exception) { } }
        mapa.clear(); o.optJSONObject("mapa")?.let { m -> for (k in m.keys()) { val c = m.getJSONArray(k); mapa[k] = Celda(c.getDouble(0), c.getDouble(1), c.getLong(2)) } }
    }
}
