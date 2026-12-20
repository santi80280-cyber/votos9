package co.santiago.senales60s

/**
 * v9.13 · CAPA VISUAL (opción A): qué dibuja la app sobre el gráfico de Olymp para mostrar qué está leyendo y pensando.
 *
 * Regla de seguridad: la app lee el gráfico de los píxeles de la pantalla, así que lo que dibuja NUNCA debe parecer una vela.
 *  - Colores fuera de los tonos que el lector acepta (verde 115–185°, rojo 318–12°): ámbar, azul cielo, naranja, gris claro.
 *  - Sin suavizado en líneas (no se mezclan colores con las velas).
 *  - Nada encima de una vela: los recuadros van en el hueco entre velas, la línea de escaneo en el hueco, la proyección y
 *    los niveles solo a la derecha de la última vela, y los textos debajo de la zona de lectura.
 * Todo en coordenadas de la captura; la vista lo escala a la pantalla. Probado en JVM con capturas reales.
 */
object VisionPlan {
    const val AMBER = 0xFFFFC54D.toInt()      // tono ≈ 41°
    const val SKY = 0xFF4FC3F7.toInt()        // tono ≈ 199°
    const val ORANGE = 0xFFFF9F43.toInt()     // tono ≈ 30°
    const val GREY = 0xFFB0BEC5.toInt()       // saturación baja
    const val WHITE = 0xFFFFFFFF.toInt()
    const val PANEL = 0xCC10161F.toInt()

    data class Line(val x0: Int, val y0: Int, val x1: Int, val y1: Int, val color: Int, val dashed: Boolean = false)
    /** panelLine ≥ 0: renglón del panel de texto (la vista lo apila con la altura real de la letra). */
    data class Text(val x: Int, val y: Int, val text: String, val color: Int, val sizeSp: Float = 11f, val panelLine: Int = -1)
    data class Panel(val left: Int, val top: Int, val right: Int, val bottom: Int, val color: Int)
    /** v9.18: nivel fijo ya convertido a la altura de la captura (y), con su etiqueta ("R ×3", "S↺ ×1"). */
    data class LevelMark(val y: Int, val label: String, val flipped: Boolean)
    /** V4.1: proyección del tester a +sec segundos: dyPx = cuánto sube (+) o baja (−) en píxeles de la captura. */
    data class ProjMark(val sec: Int, val dyPx: Int, val dir: Int, val pct: Int)
    /** V4.2: nivel de una técnica en unidades de pantalla de las velas (v), con etiqueta. side 0 = izquierda de la zona libre, 1 = derecha. */
    data class UnitMark(val v: Double, val label: String, val color: Int, val side: Int)
    /** V6: rectángulos rellenos (bandas de zona, franja de régimen, semáforo). Siempre fuera de las velas. */
    data class Plan(val lines: List<Line>, val texts: List<Text>, val panels: List<Panel>, val rects: List<Panel> = emptyList()) {
        companion object { val EMPTY = Plan(emptyList(), emptyList(), emptyList()) }
    }

    /**
     * V6.0 · CAPA DEL CEREBRO DE RÉGIMEN (ya convertida a píxeles de la captura).
     * zonas: (y, toques, "R"/"S") · medias: por vela (índice en cs) la altura de la media rápida y la media (o -1)
     * regimenes: por vela el régimen · decision: "SUBE"/"BAJA"/"ESPERAR" · p: acierto aprendido · er: eficiencia 0–1.
     */
    data class V6Layer(
        val zonas: List<Triple<Int, Int, String>>, val mediaF: IntArray, val mediaM: IntArray, val regimenes: List<String>,
        val decision: String, val dir: Int, val p: Double, val regimen: String, val er: Double, val estrategia: String, val vencS: Int,
        val canalH: IntArray = IntArray(0), val canalL: IntArray = IntArray(0), val canalDir: Int = 0,
        val ema4: IntArray = IntArray(0), val ema8: IntArray = IntArray(0), val ema16: IntArray = IntArray(0),
        /** V7.11: promedio de 120 velas y bandas ±2σ (para ver cuándo el precio está estirado). */
        val bandaM: IntArray = IntArray(0), val bandaA: IntArray = IntArray(0), val bandaB: IntArray = IntArray(0)
    )
    const val BANDA_M = 0xFFB0BEC5.toInt()   // gris azulado: promedio
    const val BANDA = 0xFFFFCC80.toInt()     // durazno: ±2σ
    const val EMA4 = 0xFF64B5F6.toInt()    // azul: rápida
    const val EMA8 = 0xFFFFD54F.toInt()    // amarillo: media
    const val EMA16 = 0xFFCE93D8.toInt()   // lila: lenta
    const val CANAL_H = 0xFF80DEEA.toInt()   // cian claro: MM20 de máximos
    const val CANAL_L = 0xFFB39DDB.toInt()   // lavanda: MM20 de mínimos
    const val PURPLE = 0xFFC9A2FF.toInt()     // tono ≈ 265°: fuera de verde y rojo
    fun colorRegimen(r: String): Int = when (r) {
        "tend_alcista" -> SKY; "tend_bajista" -> ORANGE; "caos" -> AMBER; "rango" -> GREY; "transicion" -> PURPLE; else -> 0xFF5A6A85.toInt()
    }
    private fun alpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

    /**
     * @param region zona de lectura [left, top, right, bottom] (captura)
     * @param dir dirección del motor (+1/−1/0), p = probabilidad mostrada, decision = texto corto de lo que hace
     * @param projPx proyección a 60 s en unidades de pantalla (positivo = sube)
     */
    fun build(
        region: IntArray, cs: List<Candle>, scanIdx: Int, capH: Int,
        dir: Int, p: Double, decision: String, projPx: Double,
        momDir: Int, momRule: String, zone: String, patN: Int, patUp: Double, pattern: String,
        levels: List<LevelMark> = emptyList(), panel: Boolean = false, ta: TechAnalysis.Result? = null,
        trendTxt: String = "", bannerTxt: String = "", bannerDir: Int = 0,
        proj: List<ProjMark> = emptyList(), secPx: Double = 0.0, testerTxt: String = "", testerDir: Int = 0,
        tecMarks: List<UnitMark> = emptyList(), v6: V6Layer? = null
    ): Plan {
        if (cs.size < 4) return Plan.EMPTY
        val lines = ArrayList<Line>()
        val texts = ArrayList<Text>()
        val panels = ArrayList<Panel>()
        val rects = ArrayList<Panel>()
        val (rl, rt, rr, rb) = region.toList()
        val gaps = (1 until cs.size).map { cs[it].x0 - cs[it - 1].x1 - 1 }.sorted()
        val gap = gaps[gaps.size / 2]
        val last = cs.last()
        val recent = cs.takeLast(12)

        // 1. Marco de la zona de lectura: esquinas dibujadas justo FUERA de la zona (arriba y abajo), nunca dentro.
        val k = 14
        for ((x, y, dx, dy) in listOf(listOf(rl, rt - 3, 1, -1), listOf(rr - 1, rt - 3, -1, -1), listOf(rl, rb + 2, 1, 1), listOf(rr - 1, rb + 2, -1, 1))) {
            if (y >= 0) { lines.add(Line(x, y, x + dx * k, y, SKY)); lines.add(Line(x, y, x, y + dy * 6, SKY)) }
        }

        // 2. v9.20 · ESCÁNER: en vez de los recuadros amarillos, una marca por vela FUERA de la zona de lectura (encima):
        //    raya gris = vela leída, raya azul = ya analizada en esta pasada, triángulo blanco = la vela que analiza ahora.
        //    La pasada recorre todas las velas de izquierda a derecha. Debajo de la zona, una raya azul repite la posición.
        val scanAll = Math.floorMod(scanIdx, cs.size)
        val my = rt - 4
        if (my - 7 >= 0) {
            for ((i, c) in cs.withIndex()) {
                val col = if (i < scanAll) SKY else GREY
                lines.add(Line(c.x0, my, c.x1, my, col))
            }
            val c = cs[scanAll]
            val xm = (c.x0 + c.x1) / 2
            for (k in 0..3) lines.add(Line(xm - k, my - 2 - k, xm + k, my - 2 - k, WHITE))
        }
        if (rb + 4 < capH) {
            val c = cs[scanAll]
            lines.add(Line(c.x0, rb + 3, c.x1, rb + 3, SKY))
        }
        // Línea de escaneo en el hueco a la derecha de la vela que se analiza (solo si el hueco deja espacio).
        if (gap >= 3) {
            val c = cs[scanAll]
            val next = cs.firstOrNull { it.x0 > c.x1 }
            val x = if (next != null) (c.x1 + next.x0) / 2 else c.x1 + 2
            if (cs.none { x in it.x0..it.x1 }) lines.add(Line(x, rt + 1, x, rb - 2, SKY, dashed = true))
        }

        // 3. Zona futura (a la derecha de la última vela): soporte/resistencia de 20 velas y flecha de proyección.
        val fx0 = last.x1 + maxOf(6, gap + 3)
        val fx1 = rr - 3
        if (fx1 - fx0 >= 24) {
            // v9.18: niveles FIJOS anclados en el precio (quietos hasta romperse; los que cambiaron de rol, punteados).
            val lv = levels.filter { it.y in (rt + 2)..(rb - 3) }
            // V4.0: resistencias (encima del precio) en naranja, soportes en azul cielo; volteados punteados.
            // Se cuentan rechazos (×) y rupturas (⇡/⇣) de las velas visibles y se marcan fuera de las velas.
            val medR = cs.map { it.lowY - it.highY }.sorted().let { it[it.size / 2] }.coerceAtLeast(2)
            val tol = maxOf(2, medR / 5)
            for (m in lv) {
                val res = m.y < yc0(cs)
                val col = if (res) ORANGE else SKY
                var rej = 0; var brk = 0
                for (i in 1 until cs.size) {
                    val c = cs[i]; val pv = cs[i - 1]
                    val touchedTop = kotlin.math.abs(c.highY - m.y) <= tol && c.closeY > m.y + tol
                    val touchedBot = kotlin.math.abs(c.lowY - m.y) <= tol && c.closeY < m.y - tol
                    val brkUp = pv.closeY > m.y && c.closeY < m.y - tol
                    val brkDn = pv.closeY < m.y && c.closeY > m.y + tol
                    val mk: Triple<String, Int, Boolean>? = when {
                        brkUp -> Triple("⇡", AMBER, true)
                        brkDn -> Triple("⇣", AMBER, false)
                        touchedTop -> Triple("×", ORANGE, true)
                        touchedBot -> Triple("×", SKY, false)
                        else -> null
                    }
                    if (mk == null) continue
                    if (mk.first == "×") rej++ else brk++
                    val near = cs.filter { it !== c && it.x1 >= c.x0 - 2 && it.x0 <= c.x0 + 10 }
                    if (mk.third) { val y = c.highY - 4; if (y - 9 > rt && near.none { it.highY <= c.highY + 2 }) texts.add(Text(c.x0, y, mk.first, mk.second, 9f)) }
                    else { val y = c.lowY + 11; if (y < rb - 1 && near.none { it.lowY >= c.lowY - 2 }) texts.add(Text(c.x0, y, mk.first, mk.second, 9f)) }
                }
                lines.add(Line(fx0, m.y, fx1, m.y, col, dashed = m.flipped))
                val lbl = m.label + (if (rej > 0) " ×$rej" else "") + (if (brk > 0) " ⇅$brk" else "")
                val tx = maxOf(fx0, fx1 - 7 * lbl.length)
                texts.add(Text(tx, m.y - 3, lbl, col, 9f))
            }
            val w20 = cs.takeLast(21).dropLast(1)
            if (lv.isEmpty() && w20.size >= 10 && v6 == null) {
                val res = w20.minOf { it.highY }
                val sup = w20.maxOf { it.lowY }
                lines.add(Line(fx0, res, fx1, res, GREY, dashed = true))
                lines.add(Line(fx0, sup, fx1, sup, GREY, dashed = true))
                texts.add(Text(fx0, res - 3, "R", GREY, 9f))
                texts.add(Text(fx0, sup + 12, "S", GREY, 9f))
            }
            val yc = last.closeY
            // v9.18: patrón del momentum escrito en la zona libre a la derecha de la última vela.
            if (momDir != 0 && momRule.isNotEmpty()) {
                val lbl = momRule.uppercase(java.util.Locale.ROOT).replace("RACHA", "RACHA ") + if (momDir > 0) " ▲" else " ▼"
                val ty0 = if (momDir > 0) maxOf(rt + 12, yc - 14) else minOf(rb - 4, yc + 22)
                texts.add(Text(fx0 + 2, ty0, lbl, AMBER, 10f))
            }
            if (dir != 0) {
                val dy = (-projPx).toInt().coerceIn(-(yc - rt - 4), rb - 4 - yc)
                val ye = yc + if (dy == 0) -dir * 8 else dy
                val xe = minOf(fx1, fx0 + 60)
                val col = if (dir > 0) SKY else ORANGE
                lines.add(Line(fx0, yc, xe, ye, col))
                val ah = if (ye < yc) 1 else -1
                lines.add(Line(xe, ye, xe - 6, ye + ah * 2, col)); lines.add(Line(xe, ye, xe - 2, ye + ah * 6, col))
                // V4.0 · cono de proyección: rango esperado (punteado) y probabilidad al final.
                val spread = maxOf(6, kotlin.math.abs(ye - yc) * 2 / 3)
                val yu = (ye - spread).coerceAtLeast(rt + 2); val yd = (ye + spread).coerceAtMost(rb - 2)
                lines.add(Line(fx0, yc, xe, yu, col, dashed = true)); lines.add(Line(fx0, yc, xe, yd, col, dashed = true))
                if (xe + 30 <= fx1 + 30) texts.add(Text(xe + 3, ye + 4, String.format(java.util.Locale.US, "%.0f%%%s", p * 100, if (dir > 0) "▲" else "▼"), col, 10f))
            }
        }

        // 3v. V6.0 · CEREBRO DE RÉGIMEN (sin tocar ninguna vela):
        //   - zonas S/R como BANDAS en la zona libre a la derecha (más gruesas = más toques; resistencia naranja, soporte azul);
        //   - medias rápida (ámbar) y media (lila) como puntos en el hueco entre velas y como línea en la zona libre;
        //   - franja de régimen DEBAJO de la zona de lectura (una celda por vela);
        //   - semáforo y medidor de eficiencia en la esquina superior de la zona libre.
        if (v6 != null) {
            val fx0v = last.x1 + maxOf(6, gap + 3)
            val fx1v = rr - 3
            if (fx1v - fx0v >= 24) {
                for ((y, f, tipo) in v6.zonas) {
                    if (y < rt + 3 || y > rb - 3) continue
                    val col = if (tipo == "R") ORANGE else SKY
                    val half = (1 + f).coerceAtMost(6)
                    rects.add(Panel(fx0v, (y - half).coerceAtLeast(rt + 1), fx1v, (y + half).coerceAtMost(rb - 1), alpha(col, 0x55 + minOf(f, 5) * 0x18)))
                    lines.add(Line(fx0v, y, fx1v, y, col))
                    val lbl = "$tipo$f"
                    texts.add(Text(fx0v + 2, y - half - 2, lbl, col, 9f))   // V7.27: etiqueta a la izquierda, lejos del eje que lee el OCR
                }
                // V7.5 · canal MM20 máx/mín: banda en la zona libre con la regla del momento
                val chY = v6.canalH.lastOrNull() ?: -1; val clY = v6.canalL.lastOrNull() ?: -1
                if (chY in (rt + 2)..(rb - 2) && clY in (rt + 2)..(rb - 2)) {
                    val x1c = fx0v + (fx1v - fx0v) / 2
                    rects.add(Panel(fx0v, minOf(chY, clY), x1c, maxOf(chY, clY) + 1, alpha(CANAL_L, 0x33)))
                    lines.add(Line(fx0v, chY, x1c, chY, CANAL_H)); lines.add(Line(fx0v, clY, x1c, clY, CANAL_L))
                    val rg = when (v6.canalDir) { -1 -> "CANAL · tend. 3 min ▼ solo ventas"; 1 -> "CANAL · tend. 3 min ▲ solo compras"; else -> "CANAL" }
                    texts.add(Text(fx0v + 2, minOf(chY, clY) - 3, rg, if (v6.canalDir < 0) ORANGE else if (v6.canalDir > 0) SKY else GREY, 8.5f))
                }
                // continuación de las medias en la zona libre, con su etiqueta
                val etq = (if (v6.ema16.any { it >= 0 }) listOf(Triple(v6.ema4, EMA4, "ema4"), Triple(v6.ema8, EMA8, "ema8"), Triple(v6.ema16, EMA16, "ema16")) else listOf(Triple(v6.mediaF, AMBER, "M1"), Triple(v6.mediaM, PURPLE, "M2"))) +
                    listOf(Triple(v6.bandaA, BANDA, "+2σ"), Triple(v6.bandaB, BANDA, "−2σ"))
                for ((arr, col, lbl) in etq) {
                    val y = arr.lastOrNull() ?: -1
                    if (y in (rt + 2)..(rb - 2)) { lines.add(Line(fx0v, y, fx0v + (fx1v - fx0v) / 3, y, col, dashed = true)); texts.add(Text(fx0v + (fx1v - fx0v) / 3 + 2, y + 3, lbl, col, 8.5f)) }
                }
                // semáforo
                if (fx1v - fx0v >= 130) {   // con poca zona libre el semáforo va en el letrero de arriba
                    val head = when (v6.dir) { 1 -> "▲ SUBE"; -1 -> "▼ BAJA"; else -> "ESPERA" }
                    val col = if (v6.dir > 0) SKY else if (v6.dir < 0) ORANGE else WHITE
                    val px0 = fx1v - 96; val py0 = rt + 3
                    rects.add(Panel(maxOf(fx0v, px0), py0, fx1v, py0 + 34, PANEL))
                    rects.add(Panel(maxOf(fx0v, px0), py0, maxOf(fx0v, px0) + 3, py0 + 34, col))
                    texts.add(Text(maxOf(fx0v, px0) + 7, py0 + 14, head + if (v6.dir != 0) String.format(java.util.Locale.US, " %.0f%%", v6.p * 100) else "", col, 12f))
                    val sub = if (v6.dir != 0) "${v6.estrategia} · ${v6.vencS}s" else (MotorV7.REG[v6.regimen] ?: v6.regimen)
                    texts.add(Text(maxOf(fx0v, px0) + 7, py0 + 27, sub.take(18), GREY, 8.5f))
                    // medidor de eficiencia (rango → tendencia)
                    val gy = py0 + 38; val gw = fx1v - maxOf(fx0v, px0)
                    if (gy + 4 < rb) {
                        rects.add(Panel(maxOf(fx0v, px0), gy, fx1v, gy + 4, 0xFF33445C.toInt()))
                        val fill = (gw * (v6.er / 0.4).coerceIn(0.0, 1.0)).toInt()
                        rects.add(Panel(maxOf(fx0v, px0), gy, maxOf(fx0v, px0) + maxOf(1, fill), gy + 4, colorRegimen(v6.regimen)))
                    }
                }
            }
            // medias como puntos en el hueco entre velas (nunca sobre una vela)
            if (gap >= 3) for (i in 0 until cs.size - 1) {
                val xg = (cs[i].x1 + cs[i + 1].x0) / 2
                if (cs.any { xg in (it.x0 - 1)..(it.x1 + 1) }) continue
                // V7.6: si hay EMAs 4/8/16 se dibujan ellas en vez de M1/M2 (para no llenar de puntos el gráfico)
                val medias = if (v6.ema16.any { it >= 0 }) listOf(Pair(v6.ema4, EMA4), Pair(v6.ema8, EMA8), Pair(v6.ema16, EMA16)) else listOf(Pair(v6.mediaF, AMBER), Pair(v6.mediaM, PURPLE))
                for ((arr, col) in medias + listOf(Pair(v6.canalH, CANAL_H), Pair(v6.canalL, CANAL_L), Pair(v6.bandaM, BANDA_M), Pair(v6.bandaA, BANDA), Pair(v6.bandaB, BANDA))) {
                    val y = arr.getOrElse(i) { -1 }
                    if (y < rt + 2 || y > rb - 2) continue
                    lines.add(Line(xg, y - 1, xg, y + 1, col))
                }
            }
            // franja de régimen debajo de la zona de lectura (fuera de las velas)
            val sy = rb + 20
            if (sy + 5 < capH) {
                for ((i, c) in cs.withIndex()) { val r = v6.regimenes.getOrElse(i) { "" }; if (r.isNotEmpty()) rects.add(Panel(c.x0, sy, c.x1 + 1, sy + 5, colorRegimen(r))) }
                // medidor rango → tendencia y nombre del régimen, al final de la franja
                val gx1 = rr - 3; val gx0 = maxOf(rl, gx1 - 70)
                if (sy + 16 < capH) {
                    rects.add(Panel(gx0, sy + 9, gx1, sy + 13, 0xFF33445C.toInt()))
                    rects.add(Panel(gx0, sy + 9, gx0 + maxOf(1, ((gx1 - gx0) * (v6.er / 0.4).coerceIn(0.0, 1.0)).toInt()), sy + 13, colorRegimen(v6.regimen)))
                    val lbl = (MotorV7.REG[v6.regimen] ?: v6.regimen) + String.format(java.util.Locale.US, " %.0f%%", v6.er * 100)
                    if (sy + 30 < capH) texts.add(Text(maxOf(rl, gx1 - 9 * lbl.length), sy + 28, lbl, colorRegimen(v6.regimen), 8.5f))
                    // decisión de V6 (antes iba arriba y chocaba con el nombre del activo de Olymp)
                    val head = when (v6.dir) { 1 -> "▲ SUBE"; -1 -> "▼ BAJA"; else -> "ESPERA" } +
                        (if (v6.dir != 0) String.format(java.util.Locale.US, " %.0f%% · %s · %ds", v6.p * 100, v6.estrategia, v6.vencS) else "")
                    texts.add(Text(rl + 2, sy + 15, head, if (v6.dir > 0) SKY else if (v6.dir < 0) ORANGE else WHITE, 10f))
                }
            }
        }

        // 3c. V4.1 · TESTER: dónde proyecta el precio a +30 s y +60 s (independiente del tamaño de vela).
        //     Línea punteada blanca desde el último cierre hasta una cruz en el punto proyectado, con su etiqueta.
        if (proj.isNotEmpty() && fx1 - fx0 >= 24) {
            val yc = last.closeY
            val pxs = if (secPx > 0) secPx else (fx1 - fx0) / 70.0
            for (pm in proj) {
                val x = (fx0 + pm.sec * pxs).toInt().coerceIn(fx0 + 8, fx1 - 4)
                val y = (yc - pm.dyPx).coerceIn(rt + 4, rb - 4)
                val col = if (pm.dir > 0) SKY else ORANGE
                lines.add(Line(fx0, yc, x, y, WHITE, dashed = true))
                lines.add(Line(x - 3, y, x + 3, y, col)); lines.add(Line(x, y - 3, x, y + 3, col))
                val lbl = "${pm.sec}s ${if (pm.dir > 0) "▲" else "▼"}${pm.pct}%"
                val tx = minOf(x + 4, fx1 - 6 * lbl.length).coerceAtLeast(fx0)
                texts.add(Text(tx, if (pm.dir > 0) y - 4 else y + 11, lbl, col, 9f))
            }
        }

        // 3d. V4.2 · TÉCNICAS: mitad de la envolvente y 50 % de la estructura (izquierda de la zona libre), área de valor
        //     VAH · POC · VAL (derecha). Solo en la zona libre a la derecha de la última vela: nunca sobre una vela.
        if (tecMarks.isNotEmpty() && fx1 - fx0 >= 40) {
            val fit = cs.filter { it.h - it.l > 1e-9 && it.lowY > it.highY }
            if (fit.isNotEmpty()) {
                val ppu = fit.map { (it.lowY - it.highY) / (it.h - it.l) }.sorted()[fit.size / 2]
                val third = (fx1 - fx0) / 3
                for (m in tecMarks) {
                    if (m.v.isNaN()) continue
                    val y = (last.highY + (last.h - m.v) * ppu).toInt()
                    if (y < rt + 3 || y > rb - 3) continue
                    val xa = if (m.side == 0) fx0 else fx1 - third
                    val xb = if (m.side == 0) fx0 + third else fx1
                    lines.add(Line(xa, y, xb, y, m.color, dashed = true))
                    texts.add(Text(if (m.side == 0) xa + 1 else maxOf(xa, xb - 6 * m.label.length), y - 3, m.label, m.color, 8.5f))
                }
            }
        }

        // 3a. V4.0 · cartel de tendencia y decisión ENCIMA de la zona de lectura (nunca sobre las velas).
        if (rt - 32 > 0) {
            if (trendTxt.isNotEmpty()) texts.add(Text(rl + 2, rt - 26, trendTxt, if (trendTxt.contains("▲ ALC")) SKY else if (trendTxt.contains("▼ BAJ")) ORANGE else GREY, 10f))
            if (bannerTxt.isNotEmpty()) texts.add(Text(rl + 2, rt - 8, bannerTxt, if (bannerDir > 0) SKY else if (bannerDir < 0) ORANGE else WHITE, 11f))
        }
        // V4.1: seguimiento de la operación en curso (o del precio), una línea más arriba si hay espacio.
        if (testerTxt.isNotEmpty()) {
            val y = if (rt - 50 > 0) rt - 44 else if (rb + 40 < capH) rb + 36 else -1
            if (y > 0) texts.add(Text(rl + 2, y, testerTxt, if (testerDir > 0) SKY else if (testerDir < 0) ORANGE else AMBER, 10f))
        }

        // 3b. V2.5 · ANÁLISIS TÉCNICO VISIBLE (sin tocar ninguna vela; colores que el lector ignora):
        //   - Parabolic SAR: punto azul cielo debajo de la vela (tendencia SUBE) o naranja encima (BAJA), solo si cae
        //     fuera de la mecha;
        //   - ZigZag: etiqueta HH/LH encima de cada máximo de giro y HL/LL debajo de cada mínimo;
        //   - fuerza de vela: barrita debajo de la zona de lectura, ámbar si el cuerpo es ≥ 1,8 × el medio.
        if (ta != null && ta.sar.size == cs.size) {
            val fit = cs.filter { it.h - it.l > 1e-9 && it.lowY > it.highY }
            if (fit.isNotEmpty()) {
                val pxPerUnit = fit.map { (it.lowY - it.highY) / (it.h - it.l) }.sorted()[fit.size / 2]
                fun yOf(i: Int, v: Double): Int = (cs[i].highY + (cs[i].h - v) * pxPerUnit).toInt()
                for (i in cs.indices) {
                    val c = cs[i]
                    val y = yOf(i, ta.sar[i])
                    val xm = (c.x0 + c.x1) / 2
                    val outside = if (ta.sarUp[i]) y >= c.lowY + 3 else y <= c.highY - 3
                    if (!outside || y - 1 < rt + 1 || y + 1 > rb - 1) continue
                    if (cs.any { it !== c && xm in (it.x0 - 1)..(it.x1 + 1) }) continue
                    val col = if (ta.sarUp[i]) SKY else ORANGE
                    for (dy in -1..1) lines.add(Line(xm - 1, y + dy, xm + 1, y + dy, col))
                }
                for (pv in ta.pivots) {
                    if (pv.idx !in cs.indices) continue
                    val c = cs[pv.idx]
                    val lbl = pv.label
                    // La etiqueta no puede caer sobre la mecha de otra vela (la taparía para el lector).
                    val lx0 = c.x0 - 2; val lx1 = c.x0 + 16
                    val near = cs.filter { it !== c && it.x1 >= lx0 && it.x0 <= lx1 }
                    if (pv.high && near.any { it.highY <= c.highY + 2 }) continue
                    if (!pv.high && near.any { it.lowY >= c.lowY - 2 }) continue
                    if (pv.high) { val y = c.highY - 5; if (y - 9 > rt) texts.add(Text(c.x0 - 2, y, lbl, if (lbl == "HH") SKY else if (lbl == "LH") ORANGE else GREY, 8.5f)) }
                    else { val y = c.lowY + 12; if (y < rb - 1) texts.add(Text(c.x0 - 2, y, lbl, if (lbl == "HL") SKY else if (lbl == "LL") ORANGE else GREY, 8.5f)) }
                }
            }
            if (rb + 18 < capH) {
                for (i in cs.indices) {
                    val r = ta.bodyRatios[i]
                    val hgt = (r * 4).toInt().coerceIn(1, 10)
                    val col = if (r >= 1.8) AMBER else GREY
                    val xm = (cs[i].x0 + cs[i].x1) / 2
                    lines.add(Line(xm, rb + 16, xm, rb + 16 - hgt, col))
                }
            }
        }

        // 4. Textos debajo de la zona de lectura (nunca encima de las velas).
        // v9.20: el panel ya no se dibuja sobre el gráfico (cuando la zona de lectura se achicaba quedaba encima de las
        // velas y la app dejaba de verlas). Sus renglones van en la tarjeta de arriba (ver cardLine).
        val ty = rb + 6
        if (panel && ty + 20 < capH) {
            panels.add(Panel(rl, ty, rr, ty + 1, PANEL))      // la vista ajusta la altura a los renglones
            val head = when (dir) {
                1 -> String.format(java.util.Locale.US, "▲ SUBE %.0f %%", p * 100)
                -1 -> String.format(java.util.Locale.US, "▼ BAJA %.0f %%", p * 100)
                else -> "· sin dirección"
            }
            val z = if (zone.isNotEmpty() && zone != "normal") " · zona $zone" else ""
            texts.add(Text(rl + 4, ty, "${cs.size} velas · $head$z", if (dir > 0) SKY else if (dir < 0) ORANGE else WHITE, 11f, 0))
            texts.add(Text(rl + 4, ty, decision, WHITE, 10f, 1))
            val mom = if (momDir != 0) "mom. ${if (momDir > 0) "▲" else "▼"} $momRule" else "mom. —"
            val pat = if (patN > 0) String.format(java.util.Locale.US, "parecidos %d: %.0f %% ▲", patN, patUp * 100) else "parecidos —"
            val cp = if (pattern.isNotEmpty()) " · $pattern" else ""
            texts.add(Text(rl + 4, ty, "$mom · $pat$cp", AMBER, 10f, 2))
        }
        return Plan(lines, texts, panels, rects)
    }

    private fun yc0(cs: List<Candle>) = cs.last().closeY

    /** v9.20: el resumen que antes iba en el panel del gráfico, en un renglón para la tarjeta. */
    fun cardLine(nCandles: Int, scanIdx: Int, dir: Int, p: Double, zone: String, momDir: Int, momRule: String, patN: Int, patUp: Double): String {
        val head = when (dir) {
            1 -> String.format(java.util.Locale.US, "▲ %.0f %%", p * 100)
            -1 -> String.format(java.util.Locale.US, "▼ %.0f %%", p * 100)
            else -> "sin dirección"
        }
        val z = if (zone.isNotEmpty() && zone != "normal") " · $zone" else ""
        val mom = if (momDir != 0) " · mom. ${if (momDir > 0) "▲" else "▼"} $momRule" else ""
        val pat = if (patN > 0) String.format(java.util.Locale.US, " · parecidos %d: %.0f %% ▲", patN, patUp * 100) else ""
        val sc = if (nCandles > 0) "leyendo ${Math.floorMod(scanIdx, nCandles) + 1}/$nCandles" else "sin velas"
        return "$sc · $head$z$mom$pat"
    }

    /** Para pruebas: pinta las líneas (sin textos) sobre los píxeles de una captura, como lo haría la pantalla. */
    fun rasterize(plan: Plan, px: IntArray, w: Int, h: Int) {
        for (l in plan.lines) {
            val n = maxOf(kotlin.math.abs(l.x1 - l.x0), kotlin.math.abs(l.y1 - l.y0), 1)
            for (s in 0..n) {
                if (l.dashed && (s / 4) % 2 == 1) continue
                val x = l.x0 + (l.x1 - l.x0) * s / n
                val y = l.y0 + (l.y1 - l.y0) * s / n
                if (x in 0 until w && y in 0 until h) px[y * w + x] = l.color
            }
        }
        for (p in plan.panels) for (y in maxOf(0, p.top) until minOf(h, p.bottom)) for (x in maxOf(0, p.left) until minOf(w, p.right)) px[y * w + x] = 0xFF10161F.toInt()
        for (p in plan.rects) for (y in maxOf(0, p.top) until minOf(h, p.bottom)) for (x in maxOf(0, p.left) until minOf(w, p.right)) px[y * w + x] = p.color or 0xFF000000.toInt()
    }
}
