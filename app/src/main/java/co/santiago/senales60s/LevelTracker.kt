package co.santiago.senales60s

import java.io.File

/**
 * v9.18 · NIVELES FIJOS DE SOPORTE Y RESISTENCIA (pedido por el usuario) + aprendizaje de los toques.
 *
 * Construye sus propias velas con el precio leído cada segundo (no con la pantalla, que se reescala), detecta giros
 * (máximo o mínimo con 3 velas a cada lado) y crea un nivel QUIETO en ese precio:
 *  - TOQUE: el precio llega al nivel (±0,25 ATR) y cierra sin cruzarlo → se cuenta (1.º, 2.º, 3.º…).
 *  - RUPTURA: una vela cierra más de 0,25 ATR al otro lado → el nivel cambia de rol (resistencia rota pasa a soporte
 *    y al revés, "↺") y vuelve a contar toques desde cero.
 *  - Un nivel vive 20 minutos sin tocarse; se muestran como máximo los 4 más cercanos al precio.
 * Aprendizaje: 60 s después de cada toque/ruptura anota qué pasó (rebotó o atravesó; siguió o se devolvió),
 * por número de toque y tipo, en niveles.csv, y acumula la estadística entre sesiones.
 * Laboratorio (25 h grabadas, 26-oct): el rebote en niveles fijos dio 50,7 % (búsqueda) y 46,0 % (días sellados);
 * la ruptura 51,8 % / 50,2 %. Por eso se mide y se muestra, pero NO decide operaciones.
 */
class LevelTracker {
    data class Level(val id: Int, var price: Double, var kind: Char, var touches: Int, var bornIdx: Int,
                     var lastTouchIdx: Int, var flipped: Boolean)

    private class Ev(val t: Long, val kind: String, val levelKind: Char, val touchNo: Int, val flipped: Boolean,
                     val price: Double, val level: Double)

    companion object {
        const val K = 3
        const val FROZEN_MS = 30_000L
        const val RESET_AFTER_FROZEN_MS = 120_000L
        const val LIFE = 240          // velas sin tocarse (20 min con velas de 5 s)
        private const val FILE = "niveles.csv"
        private const val HEADER = "epoch_ms,evento,tipo_nivel,toque_n,cambio_rol,precio,nivel,precio_60s,resultado"
        private const val OPS = "niveles_operaciones.csv"
        private const val OPS_HEADER = "epoch_ms,relacion,tipo_nivel,toques,dist_atr,resultado"
        /** Más lejos que esto (en ATR) la operación no tiene un nivel "cerca". */
        const val NEAR_ATR = 1.5
    }

    /** Relación de una operación con el nivel más cercano: kind "R"/"S" (+"↺" si cambió de rol), rel "rebote"/"ruptura". */
    /** v9.27: [flipped] = el nivel ya se rompió una vez y cambió de papel (S↺/R↺); [ageMin] = minutos desde que nació o se volteó. */
    data class Rel(val kind: String, val touches: Int, val dist: Double, val rel: String,
                   val flipped: Boolean = kind.contains("↺"), val ageMin: Double = Double.NaN)

    private var curSlot = -1L
    private var o = 0.0; private var h = 0.0; private var l = 0.0; private var c = 0.0
    private val hi = ArrayList<Double>(); private val lo = ArrayList<Double>(); private val cl = ArrayList<Double>()
    private var atr = 0.0
    private var idx = -1
    private var nextId = 1
    val levels = ArrayList<Level>()
    private val pending = ArrayList<Ev>()
    /** Estadística acumulada: clave "toque|R|2" o "ruptura|S|1" → (casos, rebotes o continuaciones). */
    private val stats = HashMap<String, IntArray>()
    private var loaded = false

    private var lastPrice = -1.0
    private var velaSecLast = 0
    private var lastMoveT = 0L
    private var rejects = 0

    fun reset() {
        rejects = 0
        curSlot = -1L; hi.clear(); lo.clear(); cl.clear(); atr = 0.0; idx = -1; levels.clear(); pending.clear()
    }

    /** Precio leído (una vez por segundo basta). Devuelve true si cerró una vela. */
    @Synchronized
    fun addPrice(now: Long, price: Double, velaSec: Int): Boolean {
        if (price <= 0 || velaSec <= 0) return false
        velaSecLast = velaSec
        // v9.22: pantalla congelada (el mismo precio exacto más de 30 s: Olymp en otra pantalla o gráfico quieto).
        // No se arman velas planas: antes contaban "toques" falsos y llevaban el ATR a cero, y al volver el movimiento
        // todos los precios parecían saltos absurdos y se descartaban → nunca había nivel tocado y no operaba.
        if (price == lastPrice) {
            if (now - lastMoveT > FROZEN_MS) return false
        } else {
            if (lastMoveT > 0 && now - lastMoveT > RESET_AFTER_FROZEN_MS) reset()
            lastPrice = price; lastMoveT = now
        }
        // Lectura absurda (más de 6 ATR de salto): se ignora para no crear giros falsos; si se repite 5 veces seguidas
        // el que está mal es el ATR (no el precio) → se reinicia.
        if (atr > 0 && cl.isNotEmpty() && kotlin.math.abs(price - cl.last()) > 6 * atr) {
            if (++rejects < 5) return false
            reset(); lastPrice = price; lastMoveT = now
        }
        rejects = 0
        val slot = now / (velaSec * 1000L)
        if (curSlot < 0) { curSlot = slot; o = price; h = price; l = price; c = price; return false }
        if (slot == curSlot) { h = maxOf(h, price); l = minOf(l, price); c = price; return false }
        closeCandle(now)
        curSlot = slot; o = price; h = price; l = price; c = price
        return true
    }

    private fun closeCandle(now: Long) {
        val prevC = if (cl.isEmpty()) c else cl.last()
        hi.add(h); lo.add(l); cl.add(c); idx++
        val tr = maxOf(h - l, kotlin.math.abs(h - prevC), kotlin.math.abs(l - prevC))
        atr = if (atr <= 0) tr else (atr * 13 + tr) / 14
        if (hi.size > 400) { hi.removeAt(0); lo.removeAt(0); cl.removeAt(0) }
        val n = hi.size
        // Nuevo giro confirmado en la vela n-1-K
        if (n >= 2 * K + 1) {
            val j = n - 1 - K
            val hj = hi[j]; val lj = lo[j]
            if ((j - K until j + K + 1).all { hi[it] <= hj }) addLevel(hj, 'R')
            if ((j - K until j + K + 1).all { lo[it] >= lj }) addLevel(lj, 'S')
        }
        if (atr <= 0) return
        val tol = 0.25 * atr
        for (lv in levels) {
            if (lv.kind == 'R') {
                if (c > lv.price + tol) brk(lv, now)
                else if (h >= lv.price - tol && idx - lv.lastTouchIdx > 2) touch(lv, now)
            } else {
                if (c < lv.price - tol) brk(lv, now)
                else if (l <= lv.price + tol && idx - lv.lastTouchIdx > 2) touch(lv, now)
            }
        }
        levels.removeAll { idx - maxOf(it.bornIdx, it.lastTouchIdx) > LIFE }
        // Fusionar niveles casi iguales (dentro de 0,25 ATR): se queda el de más toques.
        val merged = ArrayList<Level>()
        for (lv in levels.sortedByDescending { it.touches }) {
            if (merged.none { kotlin.math.abs(it.price - lv.price) < tol && it.kind == lv.kind }) merged.add(lv)
        }
        levels.retainAll(merged.toSet())
    }

    private fun addLevel(p: Double, kind: Char) {
        if (levels.any { it.kind == kind && atr > 0 && kotlin.math.abs(it.price - p) < 0.25 * atr }) return
        levels.add(Level(nextId++, p, kind, 1, idx, idx, false))
    }

    private fun touch(lv: Level, now: Long) {
        lv.touches++; lv.lastTouchIdx = idx
        pending.add(Ev(now, "toque", lv.kind, lv.touches, lv.flipped, c, lv.price))
    }

    private fun brk(lv: Level, now: Long) {
        pending.add(Ev(now, "ruptura", lv.kind, lv.touches, lv.flipped, c, lv.price))
        lv.kind = if (lv.kind == 'R') 'S' else 'R'
        lv.flipped = true; lv.touches = 0; lv.bornIdx = idx; lv.lastTouchIdx = idx
    }

    /** 60 s después de cada evento anota qué pasó y lo acumula. */
    @Synchronized
    fun resolve(dir: File?, now: Long, priceAt: (Long) -> Double?) {
        val it = pending.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now < e.t + 61_200L) continue
            it.remove()
            val px = priceAt(e.t + 60_000L) ?: continue
            if (px == e.price) continue
            // toque: ¿rebotó? (R: bajó · S: subió) · ruptura: ¿siguió? (R rota: subió · S rota: bajó)
            val good = when (e.kind) {
                "toque" -> if (e.levelKind == 'R') px < e.price else px > e.price
                else -> if (e.levelKind == 'R') px > e.price else px < e.price
            }
            val key = "${e.kind}|${e.levelKind}|${minOf(e.touchNo, 4)}"
            val a = stats.getOrPut(key) { IntArray(2) }
            a[0]++; if (good) a[1]++
            if (dir != null) try {
                val f = File(dir, FILE)
                if (!f.exists()) f.writeText(HEADER + "\n")
                f.appendText(listOf(e.t, e.kind, e.levelKind, e.touchNo, if (e.flipped) 1 else 0, e.price, e.level, px,
                    if (e.kind == "toque") (if (good) "rebote" else "atraviesa") else (if (good) "sigue" else "se_devuelve")).joinToString(",") + "\n")
            } catch (ex: Exception) {
            }
        }
    }

    @Synchronized
    fun load(dir: File) {
        if (loaded) return
        loaded = true
        val f = File(dir, FILE)
        if (f.exists()) try {
            f.forEachLine { line ->
                val c = line.split(",")
                if (c.size < 9 || c[0] == "epoch_ms") return@forEachLine
                val key = "${c[1]}|${c[2]}|${minOf(c[3].toIntOrNull() ?: 0, 4)}"
                val a = stats.getOrPut(key) { IntArray(2) }
                a[0]++; if (c[8] == "rebote" || c[8] == "sigue") a[1]++
            }
        } catch (e: Exception) {
        }
        try {
            val fo = File(dir, OPS)
            if (fo.exists()) fo.forEachLine { line ->
                val c = line.split(",")
                if (c.size < 6 || c[0] == "epoch_ms") return@forEachLine
                val a = stats.getOrPut("op|${c[1]}|${minOf(c[3].toIntOrNull() ?: 0, 4)}") { IntArray(2) }
                a[0]++; if (c[5] == "1") a[1]++
                val b = stats.getOrPut(if (c[2].contains("↺")) "tipo|volt" else "tipo|orig") { IntArray(2) }
                b[0]++; if (c[5] == "1") b[1]++
            }
        } catch (e: Exception) {
        }
    }

    /** Nivel más cercano al precio: (nivel, distancia en ATR) o null. */
    @Synchronized
    fun nearest(price: Double): Pair<Level, Double>? {
        if (atr <= 0) return null
        val lv = levels.minByOrNull { kotlin.math.abs(it.price - price) } ?: return null
        return Pair(lv.copy(), kotlin.math.abs(lv.price - price) / atr)
    }

    /** ¿La operación apuesta al rebote o a la ruptura del nivel más cercano? (null si no hay nivel a ≤ 1,5 ATR). */
    @Synchronized
    fun relation(price: Double, dir: Int): Rel? {
        if (dir == 0) return null
        val (lv, d) = nearest(price) ?: return null
        if (d > NEAR_ATR) return null
        // Por posición: nivel por encima del precio actúa como techo; por debajo, como piso.
        val above = lv.price >= price
        val rel = if (above) (if (dir < 0) "rebote" else "ruptura") else (if (dir > 0) "rebote" else "ruptura")
        val age = if (velaSecLast > 0) (idx - lv.bornIdx) * velaSecLast / 60.0 else Double.NaN
        return Rel((if (above) "R" else "S") + (if (lv.flipped) "↺" else ""), lv.touches, d, rel, lv.flipped, age)
    }

    /** Resultado real de una operación hecha cerca de un nivel: aprende qué pasa al operar rebote vs ruptura. */
    @Synchronized
    fun recordTrade(dir: File?, r: Rel, win: Boolean, now: Long) {
        val key = "op|${r.rel}|${minOf(r.touches, 4)}"
        val a = stats.getOrPut(key) { IntArray(2) }
        a[0]++; if (win) a[1]++
        val b = stats.getOrPut(if (r.flipped) "tipo|volt" else "tipo|orig") { IntArray(2) }
        b[0]++; if (win) b[1]++
        if (dir != null) try {
            val f = File(dir, OPS)
            if (!f.exists()) f.writeText(OPS_HEADER + "\n")
            f.appendText(listOf(now, r.rel, r.kind, r.touches, String.format(java.util.Locale.US, "%.3f", r.dist), if (win) 1 else 0).joinToString(",") + "\n")
        } catch (e: Exception) {
        }
    }

    /** (ganadas, total) de operaciones reales al rebote o a la ruptura, todos los toques juntos. */
    fun tradeStats(rel: String): Pair<Int, Int> {
        var n = 0; var g = 0
        for (t in 0..4) stats["op|$rel|$t"]?.let { n += it[0]; g += it[1] }
        return Pair(g, n)
    }

    @Synchronized
    fun visible(price: Double, max: Int = 4): List<Level> = levels.sortedBy { kotlin.math.abs(it.price - price) }.take(max).map { it.copy() }

    fun statsFor(kind: String, touchNo: Int): Pair<Int, Int> {
        var n = 0; var g = 0
        for (k in listOf('R', 'S')) stats["$kind|$k|${minOf(touchNo, 4)}"]?.let { n += it[0]; g += it[1] }
        return Pair(g, n)
    }

    /** v9.27: (ganadas, total) de operaciones reales en niveles originales (false) o volteados (true). */
    @Synchronized
    fun typeStats(flipped: Boolean): Pair<Int, Int> = stats[if (flipped) "tipo|volt" else "tipo|orig"]?.let { Pair(it[1], it[0]) } ?: Pair(0, 0)

    /** v9.27: texto corto para la tarjeta, p. ej. "orig 12/16 · volt 9/17". */
    fun typeText(): String {
        val (go, no) = typeStats(false); val (gv, nv) = typeStats(true)
        return "orig $go/$no · volt $gv/$nv"
    }

    /** Texto para el diagnóstico: qué pasó tras cada número de toque y tras las rupturas. */
    @Synchronized
    fun statsText(): String {
        val parts = ArrayList<String>()
        for (t in 2..4) {
            val (g, n) = statsFor("toque", t)
            if (n > 0) parts.add("${if (t == 4) "4.º+" else "$t.º"} toque rebota ${g * 100 / n} % (n $n)")
        }
        var bn = 0; var bg = 0
        for (t in 0..4) statsFor("ruptura", t).let { bg += it.first; bn += it.second }
        if (bn > 0) parts.add("ruptura sigue ${bg * 100 / bn} % (n $bn)")
        for (r in listOf("rebote", "ruptura")) {
            val (g, n) = tradeStats(r)
            if (n > 0) parts.add("operando al $r $g/$n")
        }
        typeStats(false).let { (g, n) -> if (n > 0) parts.add("nivel original $g/$n (${g * 100 / n} %)") }
        typeStats(true).let { (g, n) -> if (n > 0) parts.add("nivel volteado $g/$n (${g * 100 / n} %)") }
        return if (parts.isEmpty()) "Niveles: aprendiendo (aún sin toques medidos)" else "Niveles aprendidos: " + parts.joinToString(" · ")
    }
}
