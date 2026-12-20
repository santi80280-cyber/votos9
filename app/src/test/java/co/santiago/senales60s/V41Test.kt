package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class V41Test {
    /** Serie con inercia: el tester debe aprender que el precio sigue la dirección reciente. */
    private fun trending(t: LiveTester, secs: Int, seed: Int = 1) {
        val r = Random(seed)
        var p = 100.0; var drift = 0.0
        for (s in 0 until secs) {
            if (s % 90 == 0) drift = if (r.nextBoolean()) 0.02 else -0.02
            p += drift + r.nextDouble(-0.02, 0.02)
            t.feed(s * 1000L, p, 0.1, "A")
        }
    }

    @Test fun aprendeTendenciaYMideSuAcierto() {
        val t = LiveTester()
        trending(t, 9000)
        val (acc, n) = t.acc(30)
        assertTrue("n=$n", n > 200)
        assertTrue("acierto 30 s = $acc", acc > 0.6)
        assertEquals(3, t.last.size)
    }

    @Test fun enAzarNoAprendeNadaNiFrena() {
        val t = LiveTester()
        val r = Random(7)
        var p = 100.0
        for (s in 0 until 9000) { p += r.nextDouble(-0.03, 0.03); t.feed(s * 1000L, p, 0.1, "A") }
        val (acc, _) = t.acc(30)
        assertTrue("acierto azar = $acc", acc in 0.40..0.60)
        // Con acierto no demostrado, el freno nunca actúa aunque la proyección sea fuerte.
        assertFalse(LiveTester.gate(LiveTester.Proj(30, 0.9, 0.1, acc.coerceAtMost(0.53), 5000.0), -1))
    }

    @Test fun frenoSoloConAciertoDemostrado() {
        assertTrue(LiveTester.gate(LiveTester.Proj(30, 0.30, -0.1, 0.56, 400.0), 1))     // proyecta ▼ 70 % y voy ▲
        assertFalse(LiveTester.gate(LiveTester.Proj(30, 0.30, -0.1, 0.56, 400.0), -1))   // va a favor
        assertFalse(LiveTester.gate(LiveTester.Proj(30, 0.45, -0.1, 0.56, 400.0), 1))    // en contra pero débil
        assertFalse(LiveTester.gate(LiveTester.Proj(30, 0.30, -0.1, 0.56, 100.0), 1))    // pocas proyecciones
    }

    @Test fun seguimientoDeOperacion() {
        val t = LiveTester()
        val done = ArrayList<LiveTester.Trace>()
        t.onTraceDone = { done.add(it) }
        for (s in 0..40) t.feed(s * 1000L, 100.0, 1.0, "A")
        t.startTrade(9, 41_000L, 1, 100.0, 20_000L, 1.0, "ritmo", true)
        // Durante la operación: llega a +1.0, cierra en +0.8 al vencer (amplio).
        val path = listOf(100.2, 100.5, 101.0, 100.9, 100.8)
        for ((i, pr) in path.withIndex()) t.feed(41_000L + (i + 1) * 4_000L, pr, 1.0, "A")
        assertTrue(t.openText(61_000L, 100.8).startsWith("VENCIÓ"))
        // Después del vencimiento cae a 100.3: se devolvió.
        for (s in 1..31) t.feed(61_000L + s * 1000L, if (s < 10) 100.6 else 100.3, 1.0, "A")
        t.setOlymp(9, true)
        assertEquals(1, done.size)
        val tr = done[0]
        assertEquals(1.0, tr.mfe, 1e-9)
        assertEquals(0.8, tr.atExp, 1e-9)
        assertEquals("amplio", tr.margin)
        assertEquals("se devolvió", tr.after)
        assertEquals(1, tr.olympWin)
        assertTrue(LiveTester.traceText(tr).contains("se devolvió"))
        assertTrue(t.csvLine(tr).split(",").size == LiveTester.CSV_HEADER.split(",").size)
    }

    @Test fun clasificaciones() {
        assertEquals("por centavos", LiveTester.marginClass(-0.05))
        assertEquals("medio", LiveTester.marginClass(0.3))
        assertEquals("lateral", LiveTester.postClass(0.1))
        assertEquals("siguió a favor", LiveTester.postClass(0.5))
    }

    @Test fun diagnosticoVencimientoCorto() {
        val t = LiveTester()
        for (s in 0..40) t.feed(s * 1000L, 100.0, 1.0, "A")
        var now = 41_000L
        repeat(8) { k ->
            t.startTrade(k.toLong(), now, 1, 100.0, 20_000L, 1.0, "x", true)
            for (s in 1..20) t.feed(now + s * 1000L, 99.95, 1.0, "A")      // pierde por centavos
            for (s in 21..51) t.feed(now + s * 1000L, 100.6, 1.0, "A")     // y después sigue a favor
            for (s in 52..60) t.feed(now + s * 1000L, 100.0, 1.0, "A")
            now += 60_000L
        }
        val d = t.diagnosis()
        assertTrue(d, d.contains("vencimiento algo corto"))
    }

    @Test fun guardaYCargaLoAprendido() {
        val t = LiveTester(); trending(t, 3000)
        val s = t.save()
        val u = LiveTester()
        assertTrue(u.load(s))
        assertEquals(s, u.save())
        assertFalse(u.load("basura"))
    }

    @Test fun votoProyEnObservacion() {
        val e = VoteEngine()
        val v = e.votes(0, ZoneRule.Zone.NORMAL, 0, 0, 0, 0, 0, 0, 0, 0, 1)
        assertEquals(1, v[10])
        assertTrue(e.observing(30, 10))
        assertEquals(0.0, e.weight(30, 10), 1e-9)
        // Lo guardado por V4.0 (10 votos) se sigue cargando.
        val old = (0..1).joinToString("|") { (0 until 10).joinToString(";") { "30.00,50.00" } }
        e.load(old)
        assertEquals(0.6, e.accuracy(30, 0), 1e-9)
    }
}

class V41VisionTest {
    private fun load(name: String): Triple<IntArray, Int, Int> {
        val input = java.io.DataInputStream(java.util.zip.GZIPInputStream(javaClass.classLoader!!.getResourceAsStream(name)))
        val w = input.readInt(); val h = input.readInt()
        val b = ByteArray(w * h * 3); input.readFully(b)
        return Triple(IntArray(w * h) { i -> (0xff shl 24) or ((b[3 * i].toInt() and 0xff) shl 16) or ((b[3 * i + 1].toInt() and 0xff) shl 8) or (b[3 * i + 2].toInt() and 0xff) }, w, h)
    }

    @Test fun lasCrucesDelTesterNoCambianLaLectura() {
        val region = intArrayOf(36, 351, 558, 957)
        fun read(px: IntArray, w: Int, h: Int) = ChartReader.readCore(px, w, h, region[0], region[1], region[2], region[3], null, 6, true)
        for (f in listOf("grafico_limpio.rgb.gz", "grafico_indicadores.rgb.gz")) {
            val (px, w, h) = load(f)
            val before = read(px, w, h)
            for (dir in listOf(1, -1)) {
                val proj = listOf(VisionPlan.ProjMark(30, dir * 25, dir, 57), VisionPlan.ProjMark(60, dir * 300, -dir, 52))
                val plan = VisionPlan.build(region, before.candles, 3, h, dir, 0.6, "x", dir * 30.0, 0, "", "normal", 0, 0.5, "",
                    proj = proj, secPx = 1.5, testerTxt = "EN OPERACIÓN ▲ va +0.40 ATR · máx +0.60 / mín -0.20 · 12s", testerDir = dir)
                val drawn = px.copyOf()
                VisionPlan.rasterize(plan, drawn, w, h)
                assertEquals("$f dir=$dir", before.candles, read(drawn, w, h).candles)
                assertTrue(plan.texts.any { it.text.startsWith("30s") })
                assertTrue(plan.texts.any { it.text.startsWith("60s") })
            }
        }
    }
}
