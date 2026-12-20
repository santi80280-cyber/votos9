package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** v9.9: memoria de patrones y reanálisis tras racha ganadora interrumpida. */
class MemoryAndReanalysisTest {
    private val ctx = "Compound Index|5|60"
    private fun ok(fresh: Int = 150, atr: Double = 1.0, ev: Double = 0.01, guard: Boolean = false, cusum: Boolean = false, data: Boolean = true) =
        Reanalysis.Snapshot(data, fresh, atr, guard, cusum, ev, 0, 0.5)

    @Test fun seActivaConDosGanadasYUnaPerdida() {
        val r = Reanalysis(2)
        assertFalse(r.onVerified(true, ctx, 1.0, 0))
        assertFalse(r.onVerified(true, ctx, 1.0, 60_000))
        assertTrue(r.onVerified(false, ctx, 1.0, 120_000))
        assertTrue(r.suspended)
        assertEquals(1, r.activations)
        assertEquals(2, r.maxWinStreak)
    }

    @Test fun noSeActivaSinRachaNiConOtroContexto() {
        val r = Reanalysis(2)
        r.onVerified(true, ctx, 1.0, 0)
        assertFalse(r.onVerified(false, ctx, 1.0, 60_000))        // solo 1 ganada
        r.onVerified(true, ctx, 1.0, 120_000)
        r.onVerified(true, "EUR/USD|5|60", 1.0, 180_000)          // otro activo: la racha no se mezcla
        assertFalse(r.onVerified(false, "EUR/USD|5|60", 1.0, 240_000))
        assertFalse(r.suspended)
        val off = Reanalysis(0)
        repeat(3) { off.onVerified(true, ctx, 1.0, it * 60_000L) }
        assertFalse(off.onVerified(false, ctx, 1.0, 300_000))     // N = 0 desactiva
    }

    @Test fun esperaDatosFrescosYLuegoTermina() {
        val r = Reanalysis(2)
        r.onVerified(true, ctx, 1.0, 0); r.onVerified(true, ctx, 1.0, 60_000); r.onVerified(false, ctx, 1.0, 120_000)
        assertNull(r.step(ok(fresh = 20), 130_000))
        assertNull(r.step(ok(data = false), 140_000))
        assertEquals("ERROR_DE_DATOS", r.lastResult)
        assertEquals("LISTO_PARA_EVALUAR_NUEVA_OPORTUNIDAD", r.step(ok(), 200_000))
        assertFalse(r.suspended)
        assertEquals(1, r.events.size)
        // v9.10: la esperanza calibrada no decide el cierre (solo frena si se pide exigir ventaja).
        val s = Reanalysis(2)
        s.onVerified(true, ctx, 1.0, 0); s.onVerified(true, ctx, 1.0, 60_000); s.onVerified(false, ctx, 1.0, 120_000)
        assertNull(s.step(ok(fresh = 90), 200_000))                 // 90 s no bastan: se exigen 120 s
        assertEquals("LISTO_PARA_EVALUAR_NUEVA_OPORTUNIDAD", s.step(ok(ev = -0.02), 260_000))
        val e = Reanalysis(2)
        e.onVerified(true, ctx, 1.0, 0); e.onVerified(true, ctx, 1.0, 60_000); e.onVerified(false, ctx, 1.0, 120_000)
        assertNull(e.step(ok(ev = -0.02), 260_000, requireEdge = true))
        assertEquals("SIN_VENTAJA_DEMOSTRADA", e.lastResult)
    }

    @Test fun cambioDeRegimenYMaximoDeSuspension() {
        val r = Reanalysis(2)
        r.onVerified(true, ctx, 1.0, 0); r.onVerified(true, ctx, 1.0, 60_000); r.onVerified(false, ctx, 1.0, 120_000)
        assertNull(r.step(ok(atr = 2.5), 200_000))
        assertEquals("CAMBIO_DE_REGIMEN_POSIBLE", r.lastResult)
        assertNull(r.step(ok(atr = 2.5), 250_000))                 // en espera (2 min)
        assertNull(r.step(ok(atr = 2.5), 330_000))                 // 2ª extensión
        assertEquals("CAMBIO_DE_REGIMEN_POSIBLE", r.step(ok(atr = 2.5), 460_000))
        // Suspensión máxima de 10 min aunque los datos nunca se recuperen.
        val m = Reanalysis(2)
        m.onVerified(true, ctx, 1.0, 0); m.onVerified(true, ctx, 1.0, 60_000); m.onVerified(false, ctx, 1.0, 120_000)
        assertNull(m.step(ok(data = false), 300_000))
        assertEquals("LISTO_PARA_EVALUAR_NUEVA_OPORTUNIDAD", m.step(ok(data = false), 730_000))
    }

    @Test fun esperaMinimaEntreReanalisis() {
        val r = Reanalysis(2)
        r.onVerified(true, ctx, 1.0, 0); r.onVerified(true, ctx, 1.0, 60_000); r.onVerified(false, ctx, 1.0, 120_000)
        r.step(ok(), 190_000)
        r.onVerified(true, ctx, 1.0, 200_000); r.onVerified(true, ctx, 1.0, 260_000)
        assertFalse(r.onVerified(false, ctx, 1.0, 300_000))        // < 3 min desde el anterior
        r.onVerified(true, ctx, 1.0, 400_000); r.onVerified(true, ctx, 1.0, 460_000)
        assertTrue(r.onVerified(false, ctx, 1.0, 520_000))
    }

    @Test fun nombreCortadoEsElMismoActivo() {
        assertEquals("Compound Index", Rules.cleanAssetName("Compound Ind.."))
        assertEquals("Compound Index", Rules.cleanAssetName("Compound Ind… • 93%"))
        assertEquals("Crypto Composite Index", Rules.cleanAssetName("Crypto Composite Ind.."))
        assertEquals("Mystery Asset", Rules.cleanAssetName("Mystery Asset"))
        assertEquals("Mystery Asset", Rules.cleanAssetName("Mystery As.."))   // aprendido de la lectura completa
        assertEquals("Zeta Unknown", Rules.cleanAssetName("Zeta Unknown.."))  // corte sin nombre conocido: prefijo estable
    }

    @Test fun calibradorNoFavoreceUnaDireccion() {
        for (p in listOf(0.3, 0.5, 0.62, 0.8)) assertEquals(1.0, Calibrator.pUp(p) + Calibrator.pUp(1 - p), 1e-9)
    }

    private fun candles(n: Int, seed: Int): List<Candle> {
        val rnd = java.util.Random(seed.toLong())
        var p = 100.0
        return List(n) {
            val o = p; val c = o + rnd.nextGaussian(); p = c
            Candle(it * 10, it * 10 + 6, 0, 0, 0, 0, c > o, o, maxOf(o, c) + rnd.nextDouble(), minOf(o, c) - rnd.nextDouble(), c)
        }
    }

    @Test fun huellaTieneLaDimensionYNoUsaFuturo() {
        val xs = DoubleArray(14) { it * 0.1 }
        val v = PatternMemory.fingerprint(xs, candles(30, 1), 1.0, 1.0, 0.5)
        assertNotNull(v)
        assertEquals(PatternMemory.DIM, v!!.size)
        assertNull(PatternMemory.fingerprint(xs, candles(5, 1), 1.0, 1.0, 0.5))
        // La vela en formación (la última) no entra en la huella.
        val cs = candles(30, 2)
        val alt = cs.dropLast(1) + Candle(999, 1005, 0, 0, 0, 0, true, 0.0, 500.0, -500.0, 300.0)
        assertTrue(PatternMemory.fingerprint(xs, cs, 1.0, 1.0, 0.5)!!.contentEquals(PatternMemory.fingerprint(xs, alt, 1.0, 1.0, 0.5)!!))
    }

    @Test fun busquedaSoloResueltosYUnoPorMinuto() {
        val dir: File = Files.createTempDirectory("pm").toFile()
        val v = FloatArray(PatternMemory.DIM) { 0.1f }
        val base = 1_000_000_000L
        // 50 patrones en 50 minutos distintos + 20 copias en el mismo minuto.
        for (i in 0 until 50) PatternMemory.store(dir, "a$i", base + i * 60_000L, "TestAsset", 5, 1, i % 2, "precio", "ok", v)
        for (i in 0 until 20) PatternMemory.store(dir, "b$i", base + 10 * 60_000L + i * 1000L, "TestAsset", 5, 1, 1, "precio", "ok", v)
        val now = base + 49 * 60_000L
        val m = PatternMemory.search(v, "TestAsset", 5, now)!!
        assertEquals(m.n, m.episodes)                               // nunca dos del mismo minuto
        assertTrue(m.nearestT + 61_000L <= now)                     // nada sin resultado conocido
        assertNull(PatternMemory.search(v, "TestAsset", 5, base + 20 * 60_000L))   // < 40 resueltos
        assertNull(PatternMemory.search(v, "OtroActivo", 5, now))
        assertTrue(File(dir, "patrones.csv").readLines().size == 71)
    }
}
