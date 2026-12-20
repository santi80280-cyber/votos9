package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** v9.12: candidato momentum 5 s (ruptura / racha), su evaluación en sombra y el diagnóstico de pérdidas. */
class MomentumTest {
    private fun k(o: Double, c: Double, h: Double = maxOf(o, c) + 0.1, l: Double = minOf(o, c) - 0.1) =
        Candle(0, 6, 0, 0, 0, 0, c > o, o, h, l, c)

    /** 22 velas planas alternadas (sin racha ni ruptura) + las indicadas + una en formación. */
    private fun series(vararg tail: Candle): List<Candle> {
        val base = List(22) { i -> if (i % 2 == 1) k(100.0, 100.2) else k(100.2, 100.0) }   // la última es verde
        return base + tail.toList() + k(100.0, 100.0)
    }

    @Test fun rupturaYRacha() {
        assertEquals(1, MomentumCandidate.signal(series(k(100.0, 101.0))).dir)          // rompe el máximo de 20
        assertEquals("ruptura", MomentumCandidate.signal(series(k(100.0, 101.0))).rule)
        assertEquals(-1, MomentumCandidate.signal(series(k(100.0, 99.0))).dir)
        // 4 velas rojas seguidas dentro del rango: racha → BAJA
        val r = MomentumCandidate.signal(series(k(100.2, 100.15), k(100.15, 100.1), k(100.1, 100.05), k(100.05, 100.01)))
        assertEquals(-1, r.dir); assertTrue(r.rule.startsWith("racha"))
        // 3 seguidas no bastan
        assertEquals(0, MomentumCandidate.signal(series(k(100.2, 100.15), k(100.15, 100.1), k(100.1, 100.05))).dir)
        assertEquals(0, MomentumCandidate.signal(List(10) { k(100.0, 100.1) }).dir)        // pocas velas
    }

    @Test fun sombraUnaALaVezYCriterio() {
        MomentumCandidate.resetForTest()
        val dir = Files.createTempDirectory("mom").toFile()
        val s = MomentumCandidate.Signal(1, "ruptura")
        assertTrue(MomentumCandidate.observe(0, s, 100.0, "Compound Index", 5, false))
        assertFalse(MomentumCandidate.observe(5_000, s, 100.0, "Compound Index", 5, false))   // hay una en curso
        MomentumCandidate.resolve(dir, 62_000, { 101.0 }, { false }, 0.0001)
        assertEquals(1, MomentumCandidate.n); assertEquals(1, MomentumCandidate.wins)
        // v9.13: cualquier tamaño de vela, medido aparte.
        assertTrue(MomentumCandidate.observe(70_000, s, 100.0, "Compound Index", 15, false))
        MomentumCandidate.resolve(dir, 132_000, { 99.0 }, { false }, 0.0001)
        assertEquals(Pair(1, 1), MomentumCandidate.statsFor(5))
        assertEquals(Pair(0, 1), MomentumCandidate.statsFor(15))
        assertTrue(MomentumCandidate.status(93.0, 15).contains("velas de 15 s"))
        // 400 resultados al 60 %: cumple con payout 93 %; al 52 % no.
        MomentumCandidate.resetForTest()
        var t = 0L
        repeat(400) { i ->
            MomentumCandidate.observe(t, s, 100.0, "X", 5, false)
            MomentumCandidate.resolve(dir, t + 62_000, { if (i % 10 < 6) 101.0 else 99.0 }, { false }, 0.0001)
            t += 70_000
        }
        assertTrue(MomentumCandidate.meetsCriteria(93.0))
        assertTrue(MomentumCandidate.status(93.0).contains("CUMPLE"))
        MomentumCandidate.resetForTest()
        assertFalse(MomentumCandidate.meetsCriteria(93.0))
    }

    @Test fun diagnosticoDePerdidas() {
        assertEquals("", Rules.lossDiagnosis(1, 1, 100.0, 101.0, 1.0, "normal"))
        assertEquals("reaccion_del_mercado(amplio)", Rules.lossDiagnosis(0, 1, 100.0, 98.5, 1.0, "normal"))
        assertEquals("ruido(minimo)", Rules.lossDiagnosis(0, -1, 100.0, 100.1, 1.0, "normal"))
        assertEquals("agotamiento_en_zona(ajustado)", Rules.lossDiagnosis(0, 1, 100.0, 99.5, 1.0, "sobrecompra"))
    }
}
