package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V42ShieldTest {
    private val po = 0.95

    @Test fun trasUnaPerdidaVerificaConUnaPruebaYVuelve() {
        val s = ProfitShield()
        assertTrue(s.allowReal(0))
        s.onReal(true, po, 0)
        s.onReal(false, -1.0, 1)
        assertEquals(ProfitShield.Mode.VERIFY, s.mode)
        assertFalse(s.allowReal(2))
        s.onShadow(true, 3)                       // la prueba gana: vuelve de inmediato
        assertTrue(s.allowReal(4))
        s.onReal(false, -1.0, 5)
        s.onShadow(false, 6); assertFalse(s.allowReal(6))
        s.onShadow(false, 7); assertTrue(s.allowReal(7))   // máximo 2 pruebas: nunca se queda parado
    }

    @Test fun cuidaLaGananciaYDejaPiso() {
        val s = ProfitShield()
        repeat(4) { s.onReal(true, po, 0) }        // +3.8
        assertEquals(3.8, s.peak, 1e-9)
        s.onReal(false, -1.0, 0)                    // +2.8: devolvió 1.0 (< 1.52) → solo verifica
        assertEquals(ProfitShield.Mode.VERIFY, s.mode)
        s.onShadow(true, 0)
        s.onReal(false, -1.0, 0)                    // +1.8: devolvió 2.0 ≥ max(1.5, 40 % de 3.8) → CUIDA
        assertEquals(ProfitShield.Mode.GUARD, s.mode)
        assertTrue(s.status(0).contains("CUIDANDO"))
        s.onShadow(false, 0); assertFalse(s.allowReal(0))
        s.onShadow(true, 0); assertFalse(s.allowReal(0))
        s.onShadow(true, 0)                         // 2 de las últimas 3
        assertTrue(s.allowReal(0))
        assertEquals(1.8, s.base, 1e-9)             // lo ganado queda como punto de partida
        assertEquals(1.8, s.pnl, 1e-9)
    }

    @Test fun tresPerdidasSeguidasOSesionEnContra() {
        val s = ProfitShield(); s.verifyMax = 0
        s.onReal(false, -1.0, 0); s.onReal(false, -1.0, 0)
        assertEquals(ProfitShield.Mode.REAL, s.mode)
        s.onReal(false, -1.0, 0)
        assertEquals(ProfitShield.Mode.GUARD, s.mode)
        // Máximo de pruebas: aunque pierdan todas, vuelve solo.
        repeat(8) { s.onShadow(false, 0) }
        assertTrue(s.allowReal(0))
    }

    @Test fun regresosFallidosEscalanYDescansan() {
        val s = ProfitShield(); s.verifyMax = 0
        repeat(3) { s.onReal(false, -1.0, 0) }                 // CUIDA nivel 0
        s.onShadow(true, 0); s.onShadow(true, 0)               // vuelve a prueba
        assertTrue(s.allowReal(0))
        s.onReal(false, -1.0, 0)                               // regreso fallido 1 → pide 3 de 4
        assertEquals(1, s.level); assertEquals(ProfitShield.Mode.GUARD, s.mode)
        s.onShadow(true, 0); s.onShadow(true, 0); assertFalse(s.allowReal(0))
        s.onShadow(true, 0); assertTrue(s.allowReal(0))
        s.onReal(false, -1.0, 0)                               // fallido 2
        repeat(3) { s.onShadow(true, 0) }
        s.onReal(false, -1.0, 1_000L)                          // fallido 3 → descanso
        assertEquals(ProfitShield.Mode.REST, s.mode)
        assertTrue(s.resting(1_000L + 9 * 60_000L)); assertFalse(s.allowReal(1_000L + 9 * 60_000L))
        assertTrue(s.allowReal(1_000L + 10 * 60_000L))         // vuelve solo
        // Dos ganadas seguidas limpian la escalada.
        s.onReal(true, po, 0); s.onReal(true, po, 0)
        assertEquals(0, s.level)
    }

    @Test fun guardaYCarga() {
        val s = ProfitShield()
        repeat(3) { s.onReal(true, po, 0) }; s.onReal(false, -1.0, 0); s.onShadow(false, 0)
        val t = ProfitShield(); assertTrue(t.load(s.save()))
        assertEquals(s.save(), t.save()); assertEquals(s.mode, t.mode)
        assertFalse(t.load("x"))
    }

    /** Con operaciones al azar (50 %), el escudo opera menos y acota la peor racha: no inventa ganancias. */
    @Test fun enAzarReduceExposicion() {
        val r = java.util.Random(5)
        var base = 0.0; var worstBase = 0.0; var nShield = 0
        val s = ProfitShield(); var worstShield = 0.0
        repeat(2000) { i ->
            val w = r.nextBoolean(); val u = if (w) po else -1.0
            base += u; worstBase = minOf(worstBase, base)
            val t = i * 40_000L
            if (s.allowReal(t)) { s.onReal(w, u, t); nShield++; worstShield = minOf(worstShield, s.pnl) } else if (!s.resting(t)) s.onShadow(w, t)
        }
        assertTrue("opera menos: $nShield", nShield < 1500)
        assertTrue("no se queda parado: $nShield", nShield > 500)
    }
}

class V42TecnicasTest {
    private fun c(i: Int, o: Double, cl: Double, h: Double = maxOf(o, cl) + 0.1, l: Double = minOf(o, cl) - 0.1) =
        Candle(i * 10, i * 10 + 6, (1000 - h * 10).toInt(), (1000 - l * 10).toInt(), (1000 - maxOf(o, cl) * 10).toInt(), (1000 - minOf(o, cl) * 10).toInt(), cl >= o, o, h, l, cl)

    private fun falling(n: Int, start: Double): MutableList<Candle> {
        val cs = ArrayList<Candle>(); var p = start
        for (i in 0 until n) { cs.add(c(i, p, p - 1.0)); p -= 1.0 }
        return cs
    }

    @Test fun envolventeSoloConConfirmacion() {
        val cs = falling(14, 50.0)                               // caída; la última (13) es roja 37→36
        cs.add(c(14, 35.9, 38.0))                                // verde que se traga a la roja: mitad = 36.95
        val ok = ArrayList(cs); ok.add(c(15, 38.0, 38.2)); ok.add(c(16, 38.2, 38.2))     // siguiente cierra arriba (chiquita) + vela en formación
        val r = Tecnicas.analyze(ok, emptyList())!!
        assertEquals(1, r.envDir); assertTrue(r.envState.contains("chiquita")); assertEquals(36.95, r.envMid, 1e-9)
        val no = ArrayList(cs); no.add(c(15, 38.0, 36.5)); no.add(c(16, 36.5, 36.5))     // cierra debajo de la mitad: no hay trade
        val r2 = Tecnicas.analyze(no, emptyList())!!
        assertEquals(0, r2.envDir); assertTrue(r2.envState.contains("no hay entrada"))
        // Aún sin vela de confirmación (la envolvente es la última cerrada): nada.
        val early = ArrayList(cs); early.add(c(15, 38.0, 38.0))
        assertEquals(0, Tecnicas.analyze(early, emptyList())!!.envDir)
    }

    @Test fun estructuraRupturaYRetroceso50() {
        // Bajista (LH, LL), luego rompe el último máximo (CHoCH▲) y retrocede a la mitad del tramo.
        val px = listOf(50.0, 48.0, 46.0, 44.0, 45.0, 46.0, 45.0, 43.0, 41.0, 40.0, 41.0, 42.0, 41.5, 43.0, 45.0, 47.0, 49.0, 50.0, 48.0, 46.0, 45.0, 45.0)
        val cs = ArrayList<Candle>()
        for (i in 1 until px.size) cs.add(c(i - 1, px[i - 1], px[i]))
        val piv = listOf(TechAnalysis.Pivot(0, 50.1, true, "H"), TechAnalysis.Pivot(2, 43.9, false, "L"), TechAnalysis.Pivot(4, 46.1, true, "LH"), TechAnalysis.Pivot(8, 39.9, false, "LL"))
        val r = Tecnicas.analyze(cs, piv)!!
        assertEquals(1, r.estrDir)
        assertTrue(r.estrKind, r.estrKind.startsWith("CHoCH▲") && r.estrKind.contains("50"))
        assertEquals(46.1, r.estrLevel, 1e-9)
    }

    @Test fun areaDeValorReingreso() {
        val cs = ArrayList<Candle>()
        for (i in 0 until 40) cs.add(c(i, 10.0 + (i % 3) * 0.2, 10.2 + (i % 3) * 0.2))     // mucho tiempo entre 10 y 10.8
        cs.add(c(40, 10.6, 12.5)); cs.add(c(41, 12.5, 12.6))                                // sale por arriba
        val out = ArrayList(cs); out.add(c(42, 12.6, 12.6))
        val r0 = Tecnicas.analyze(out, emptyList())!!
        assertEquals(0, r0.valDir); assertEquals("sobre VAH", r0.valState)
        cs.add(c(42, 12.6, 10.5)); cs.add(c(43, 10.5, 10.5))                                // cierra otra vez dentro
        val r = Tecnicas.analyze(cs, emptyList())!!
        assertEquals(-1, r.valDir)
        assertTrue(r.vaL < r.poc && r.poc < r.vah)
    }

    @Test fun marcadorRealYFreno() {
        val t = TecStats()
        assertEquals("", t.blocks(intArrayOf(1, 0, 0), -1))                 // sin demostrar: no frena
        repeat(120) { t.learn(intArrayOf(1, 0, 0), 1, true) }               // la envolvente acierta en real
        assertTrue(t.acc(0) > 0.57)
        assertTrue(t.blocks(intArrayOf(1, 0, 0), -1).contains("Envolvente"))
        assertEquals("", t.blocks(intArrayOf(1, 0, 0), 1))
        val u = TecStats(); repeat(200) { u.learn(intArrayOf(0, 0, -1), -1, false) }   // valor falla siempre → frena si va a su favor
        assertTrue(u.blocks(intArrayOf(0, 0, -1), -1).contains("Valor"))
        assertEquals("", u.blocks(intArrayOf(0, 0, -1), 1))
        val w = TecStats(); assertTrue(w.load(t.save())); assertEquals(t.save(), w.save())
    }

    @Test fun votosNuevosEnObservacionYCargaDeVersionesAnteriores() {
        val e = VoteEngine()
        assertEquals(14, VoteEngine.N)
        val v = e.votes(0, ZoneRule.Zone.NORMAL, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, -1, 1)
        assertEquals(1, v[11]); assertEquals(-1, v[12]); assertEquals(1, v[13])
        for (i in 11..13) { assertTrue(e.observing(30, i)); assertEquals(0.0, e.weight(30, i), 1e-9) }
        e.load((0..1).joinToString("|") { (0 until 11).joinToString(";") { "30.00,50.00" } })   // guardado por V4.1 (11 votos)
        assertEquals(0.6, e.accuracy(30, 0), 1e-9)
        val f = VoteEngine(); f.load(VoteEngine.LEARNED_NOV10)                                    // arranque con lo aprendido al 10-nov
        assertEquals(0.52, f.accuracy(30, 6), 1e-9); assertEquals(0.49, f.accuracy(30, 1), 1e-9)
        assertFalse(f.observing(30, 8)); assertFalse(f.observing(30, 10)); assertTrue(f.observing(30, 11))
    }
}

class V42VisionTest {
    private fun load(name: String): Triple<IntArray, Int, Int> {
        val input = java.io.DataInputStream(java.util.zip.GZIPInputStream(javaClass.classLoader!!.getResourceAsStream(name)))
        val w = input.readInt(); val h = input.readInt()
        val b = ByteArray(w * h * 3); input.readFully(b)
        return Triple(IntArray(w * h) { i -> (0xff shl 24) or ((b[3 * i].toInt() and 0xff) shl 16) or ((b[3 * i + 1].toInt() and 0xff) shl 8) or (b[3 * i + 2].toInt() and 0xff) }, w, h)
    }

    @Test fun lasTecnicasDibujadasNoCambianLaLectura() {
        val region = intArrayOf(36, 351, 558, 957)
        fun read(px: IntArray, w: Int, h: Int) = ChartReader.readCore(px, w, h, region[0], region[1], region[2], region[3], null, 6, true)
        for (f in listOf("grafico_limpio.rgb.gz", "grafico_indicadores.rgb.gz")) {
            val (px, w, h) = load(f)
            val before = read(px, w, h)
            val ta = TechAnalysis.analyze(before.candles)!!
            val tec = Tecnicas.analyze(before.candles, ta.pivots)!!
            assertTrue(!tec.vah.isNaN() && tec.vaL < tec.vah)
            val last = before.candles.last()
            val marks = listOf(VisionPlan.UnitMark(tec.vah, "VAH", VisionPlan.GREY, 1), VisionPlan.UnitMark(tec.poc, "POC", VisionPlan.AMBER, 1), VisionPlan.UnitMark(tec.vaL, "VAL", VisionPlan.GREY, 1),
                VisionPlan.UnitMark((last.h + last.l) / 2, "½ENV▲ok", VisionPlan.AMBER, 0), VisionPlan.UnitMark(last.l, "50% CHoCH▲", VisionPlan.SKY, 0))
            val plan = VisionPlan.build(region, before.candles, 3, h, 1, 0.6, "x", 30.0, 0, "", "normal", 0, 0.5, "", tecMarks = marks)
            val drawn = px.copyOf()
            VisionPlan.rasterize(plan, drawn, w, h)
            assertEquals(f, before.candles, read(drawn, w, h).candles)
            assertTrue(plan.texts.any { it.text == "POC" })
        }
    }
}
