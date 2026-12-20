package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

/** V2.5: toque seguro, franja débil, franja de probabilidad, activo por franja y análisis técnico (SAR, ZigZag, vela). */
class V25Test {
    private fun candle(i: Int, o: Double, c: Double, wick: Double = 0.3): Candle {
        val h = maxOf(o, c) + wick; val l = minOf(o, c) - wick
        val k = 10.0
        return Candle(i * 10, i * 10 + 6, (500 - h * k).toInt(), (500 - l * k).toInt(), (500 - maxOf(o, c) * k).toInt(), (500 - minOf(o, c) * k).toInt(), c >= o, o, h, l, c)
    }

    /** Sube en zigzag: impulsos de 4 velas arriba, retrocesos de 2 abajo. */
    private fun upTrend(): List<Candle> {
        val cs = ArrayList<Candle>(); var p = 10.0; var i = 0
        repeat(5) {
            repeat(4) { cs.add(candle(i++, p, p + 1.0)); p += 1.0 }
            repeat(2) { cs.add(candle(i++, p, p - 1.0)); p -= 1.0 }
        }
        repeat(4) { cs.add(candle(i++, p, p + 1.0)); p += 1.0 }
        return cs
    }

    private fun mirror(cs: List<Candle>) = cs.mapIndexed { i, c -> candle(i, 40 - c.o, 40 - c.c) }

    @Test fun sarYZigZagEnTendenciaAlcista() {
        val ta = TechAnalysis.analyze(upTrend())!!
        assertEquals(1, ta.sarDir)
        assertEquals("estructura ${ta.zzText}", 1, ta.zzDir)
        assertTrue(ta.pivots.any { it.label == "HH" } && ta.pivots.any { it.label == "HL" })
    }

    @Test fun sarYZigZagEnTendenciaBajista() {
        val ta = TechAnalysis.analyze(mirror(upTrend()))!!
        assertEquals(-1, ta.sarDir)
        assertEquals("estructura ${ta.zzText}", -1, ta.zzDir)
    }

    @Test fun fuerzaDeVela() {
        val cs = ArrayList<Candle>()
        for (i in 0 until 20) cs.add(candle(i, 10.0, if (i % 2 == 0) 10.5 else 10.0 - 0.5))
        cs.add(candle(20, 10.0, 12.0))
        val ta = TechAnalysis.analyze(cs)!!
        assertTrue("ratio ${ta.bodyRatio}", ta.bodyRatio >= 1.8)
        assertTrue(ta.candleText.startsWith("vela grande"))
        assertNull(TechAnalysis.analyze(cs.take(4)))
    }

    @Test fun votoRsi() {
        assertEquals(1, TechAnalysis.rsiVote(35.0)); assertEquals(-1, TechAnalysis.rsiVote(65.0))
        assertEquals(0, TechAnalysis.rsiVote(50.0)); assertEquals(0, TechAnalysis.rsiVote(Double.NaN))
    }

    @Test fun votosNuevosEnObservacionHastaDemostrar() {
        val e = VoteEngine()
        assertEquals(14, VoteEngine.N)
        val v = e.votes(0, ZoneRule.Zone.NORMAL, 0, 0, 0, 0, 0, 1, 1, 1)
        repeat(60) { e.learn(30, v, 1) }
        assertTrue(e.observing(30, 8))
        assertEquals(0.0, e.weight(30, 8), 1e-9)
        assertEquals(0, e.decide(v, 30).dir)
        repeat(60) { e.learn(30, v, 1) }
        assertFalse(e.observing(30, 8))
        assertTrue(e.weight(30, 8) > 0.5)
        assertEquals(1, e.decide(v, 30).dir)
    }

    @Test fun cargaLoGuardadoConSieteVotos() {
        val old = VoteEngine()
        val seven = old.save().split("|").joinToString("|") { it.split(";").take(7).joinToString(";") }
        val e = VoteEngine(); e.load(seven)
        assertEquals(old.accuracy(30, 1), e.accuracy(30, 1), 1e-9)
        assertEquals(0.5, e.accuracy(30, 9), 1e-9)
    }

    @Test fun franjaDeProbabilidadSeValidaSola() {
        val b = ProbBand()
        assertFalse(b.blocked(0.70))
        repeat(40) { b.learn(0.70, it % 10 < 4) }   // ≥65 %: 40 %
        assertFalse("sin otra franja mejor no frena", b.blocked(0.70))
        repeat(40) { b.learn(0.60, it % 10 < 6) }   // 55–65 %: 60 %
        assertTrue(b.blocked(0.70))
        assertFalse(b.blocked(0.60))
        assertFalse(b.blocked(0.52))
        val c = ProbBand(); assertTrue(c.load(b.save())); assertTrue(c.blocked(0.72))
        repeat(80) { b.learn(0.70, true) }          // se recupera
        assertFalse(b.blocked(0.70))
    }

    @Test fun franjaDebilYAciertoDeLaLider() {
        val b = StrategyBandit()
        assertFalse(b.weakSlot(30, 1))
        repeat(40) { b.learn(30, 3, Regime.BRUSCO, it % 10 < 6, 1) }   // filtros 60 %
        repeat(60) { b.learn(30, 2, Regime.BRUSCO, it % 10 < 4, 1) }   // reversa 40 %
        assertTrue(b.weakSlot(30, 1))
        assertFalse(b.weakSlot(30, 0))
        val (a, n) = b.slotPooled(30, 1)
        assertTrue(a < 0.52 && n >= 60)
    }

    @Test fun dictamenLiberadoNoOcupaElTurno() {
        val t = GhostTracker()
        val g = Ghost(System.currentTimeMillis(), 1, 100.0, 1, 0.6, 1)
        t.add(g)
        assertNotNull(t.activeVerdict())
        g.released = true
        assertNull(t.activeVerdict())
    }

    @Test fun activoQueMasRindePorFranja() {
        val a = AssetStats()
        repeat(20) { a.learn("Compound Index", 1, it % 10 < 6) }
        repeat(20) { a.learn("Asia Composite Index", 1, it % 10 < 4) }
        val r = a.ranking(1)
        assertEquals("Compound", r[0].first)
        assertTrue(a.text(1).contains("mañana"))
        assertTrue(a.ranking(0).isEmpty())
        val b = AssetStats(); assertTrue(b.load(a.save())); assertEquals("Compound", b.ranking(1)[0].first)
    }

    private fun load(name: String): Triple<IntArray, Int, Int> {
        val input = DataInputStream(GZIPInputStream(javaClass.classLoader!!.getResourceAsStream(name)))
        val w = input.readInt(); val h = input.readInt()
        val b = ByteArray(w * h * 3); input.readFully(b)
        return Triple(IntArray(w * h) { i -> (0xff shl 24) or ((b[3 * i].toInt() and 0xff) shl 16) or ((b[3 * i + 1].toInt() and 0xff) shl 8) or (b[3 * i + 2].toInt() and 0xff) }, w, h)
    }

    @Test fun laCapaTecnicaNoCambiaLaLectura() {
        val region = intArrayOf(36, 351, 558, 957)
        fun read(px: IntArray, w: Int, h: Int) = ChartReader.readCore(px, w, h, region[0], region[1], region[2], region[3], null, 6, true)
        for (f in listOf("grafico_limpio.rgb.gz", "grafico_indicadores.rgb.gz")) {
            val (px, w, h) = load(f)
            val before = read(px, w, h)
            val ta = TechAnalysis.analyze(before.candles)!!
            val plan = VisionPlan.build(region, before.candles, 3, h, 1, 0.6, "evaluando", 30.0, 1, "racha4", "normal", 20, 0.55, "", ta = ta)
            val drawn = px.copyOf()
            VisionPlan.rasterize(plan, drawn, w, h)
            assertEquals(f, before.candles, read(drawn, w, h).candles)
            val sarDots = plan.lines.count { it.color == VisionPlan.SKY || it.color == VisionPlan.ORANGE }
            assertTrue("dibuja algo del SAR o la proyección: $sarDots", sarDots > 0)
        }
    }
}

class V40VisionTest {
    private fun load(name: String): Triple<IntArray, Int, Int> {
        val input = java.io.DataInputStream(java.util.zip.GZIPInputStream(javaClass.classLoader!!.getResourceAsStream(name)))
        val w = input.readInt(); val h = input.readInt()
        val b = ByteArray(w * h * 3); input.readFully(b)
        return Triple(IntArray(w * h) { i -> (0xff shl 24) or ((b[3 * i].toInt() and 0xff) shl 16) or ((b[3 * i + 1].toInt() and 0xff) shl 8) or (b[3 * i + 2].toInt() and 0xff) }, w, h)
    }
    @org.junit.Test fun laCapaV4NoCambiaLaLectura() {
        val region = intArrayOf(36, 351, 558, 957)
        fun read(px: IntArray, w: Int, h: Int) = ChartReader.readCore(px, w, h, region[0], region[1], region[2], region[3], null, 6, true)
        for (f in listOf("grafico_limpio.rgb.gz", "grafico_indicadores.rgb.gz")) {
            val (px, w, h) = load(f)
            val before = read(px, w, h)
            val ta = TechAnalysis.analyze(before.candles)!!
            val ys = (0 until 5).map { region[1] + 20 + it * (region[3] - region[1] - 40) / 4 }
            val marks = ys.mapIndexed { i, y -> VisionPlan.LevelMark(y, if (i % 2 == 0) "R ×${i + 1}" else "S ×$i", i == 3) }
            for (dir in listOf(1, -1)) {
                val plan = VisionPlan.build(region, before.candles, 3, h, dir, 0.62, "evaluando", dir * 40.0, dir, "racha4", "normal", 20, 0.55, "", marks,
                    ta = ta, trendTxt = "TENDENCIA ▲ ALCISTA · ZZ HH·HL · SAR ▲", bannerTxt = "DECIDE ▲ SUBE · Ritmo 58% · tranquilo", bannerDir = dir)
                val drawn = px.copyOf()
                VisionPlan.rasterize(plan, drawn, w, h)
                org.junit.Assert.assertEquals("$f dir=$dir", before.candles, read(drawn, w, h).candles)
                org.junit.Assert.assertTrue(plan.texts.any { it.text.startsWith("DECIDE") })
                org.junit.Assert.assertTrue("cono", plan.lines.count { it.dashed && (it.color == VisionPlan.SKY || it.color == VisionPlan.ORANGE) } >= 2)
            }
        }
    }
}
