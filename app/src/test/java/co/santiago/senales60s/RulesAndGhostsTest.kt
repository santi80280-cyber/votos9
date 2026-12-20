package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ln

class RulesAndGhostsTest {

    // ---------- resultado real por saldo
    @Test fun saldoGanadaPerdidaEmpate() {
        assertEquals(1, Rules.olympResult(415_200.0, 417_100.0))  // ganó 1.900 (payout 95 %)
        assertEquals(1, Rules.olympResult(415_200.0, 417_060.0))  // ganó con payout 93 %
        assertEquals(0, Rules.olympResult(415_200.0, 413_200.0))  // perdió 2.000
        assertEquals(2, Rules.olympResult(415_200.0, 415_200.0))  // devolución
        assertEquals(2, Rules.olympResult(415_200.0, 415_202.0))  // diferencia mínima de lectura
    }

    // ---------- pausas
    @Test fun pausaPorDosPerdidasYPorPerdidaGrande() {
        assertTrue(Rules.shouldRefresh(2, false, 2.0))
        assertFalse(Rules.shouldRefresh(1, false, 2.0))
        assertTrue(Rules.shouldRefresh(1, true, 2.0))
        assertFalse(Rules.shouldRefresh(3, true, 0.0)) // 0 minutos = desactivada
    }

    @Test fun perdidaGrandeEnAmbasDirecciones() {
        // SUBE que cae 2,4 ATR
        assertTrue(Rules.bigLoss(0, 1, 100.0, 97.6, 1.0, 2.0))
        // BAJA que sube 2,4 ATR (sobreventa)
        assertTrue(Rules.bigLoss(0, -1, 100.0, 102.4, 1.0, 2.0))
        // pérdida pequeña
        assertFalse(Rules.bigLoss(0, 1, 100.0, 99.5, 1.0, 2.0))
        // ganada nunca es pérdida grande
        assertFalse(Rules.bigLoss(1, 1, 100.0, 97.0, 1.0, 2.0))
        // sin precio de salida
        assertFalse(Rules.bigLoss(0, 1, 100.0, 0.0, 1.0, 2.0))
    }

    // ---------- intervalos
    @Test fun wilsonValoresConocidos() {
        val (lo, hi) = Rules.wilson(13, 22)
        assertEquals(0.387, lo, 0.002)
        assertEquals(0.767, hi, 0.002)
        val (lo2, hi2) = Rules.wilson(1800, 3000)
        assertTrue(hi2 - lo2 < 0.04) // 60 % en 3.000 es mucho más preciso que en 30
        assertTrue(Rules.wilson(0, 0).first.isNaN())
    }

    // ---------- precio de entrada en textos de Olymp
    @Test fun candidatoDePrecioDeEntrada() {
        val texts = listOf("COP 415,200.00", "95%", "1 min", "Entrada 2,345.67", "00:58")
        assertEquals(2345.67, Rules.entryCandidate(texts, 2345.10)!!, 1e-9)
        assertNull(Rules.entryCandidate(listOf("95%", "00:58"), 2345.10))
    }

    // ---------- fantasmas
    private fun tracker(vararg gs: Ghost) = GhostTracker().also { t -> gs.forEach { t.add(it) } }

    @Test fun fantasmaGanadaPerdidaDudosaEmpateYSinLectura() {
        val atr = 1.0
        val win = Ghost(0, 1, 100.0, 1, 0.6, 1, atr = atr)
        val loss = Ghost(0, 1, 100.0, 1, 0.6, 0, atr = atr)
        val doubt = Ghost(0, -1, 100.0, 1, 0.6, 0, atr = atr)
        val tie = Ghost(0, -1, 100.0, 1, 0.6, 0, atr = atr)
        val noRead = Ghost(0, 1, 100.0, 1, 0.6, 0, atr = atr)
        val prices = mapOf(win to 100.5, loss to 99.5, doubt to 100.1, tie to 100.0)
        for ((g, px) in prices) {
            val t = tracker(g)
            t.resolve(61_300, { px }, 0.001)
        }
        assertEquals(1, win.res)
        assertEquals(0, loss.res)
        assertEquals(4, doubt.res) // movimiento < 0,25 ATR: dudoso, no se cuenta
        assertEquals(2, tie.res)
        val t = tracker(noRead)
        t.resolve(61_300, { null }, 0.001)
        assertEquals(-1, noRead.res)       // todavía espera
        t.resolve(66_100, { null }, 0.001)
        assertEquals(3, noRead.res)        // sin lectura al vencer: no se inventa resultado
    }

    @Test fun fantasmaNoSeResuelveAntesDeTiempo() {
        val g = Ghost(0, 1, 100.0, 1, 0.6, 1, atr = 1.0)
        tracker(g).resolve(60_500, { 101.0 }, 0.001)
        assertEquals(-1, g.res)
    }

    @Test fun operacionTocadaSeAlineaAlToque() {
        val g = Ghost(0, 1, 100.0, 1, 0.6, 1, atr = 1.0)
        g.tapT = 2_000
        val asked = ArrayList<Long>()
        tracker(g).resolve(63_300, { t -> asked.add(t); if (t == 2_000L) 100.4 else 100.9 }, 0.001)
        assertEquals(listOf(2_000L, 62_000L), asked) // entrada al toque, vencimiento 60 s después del toque
        assertEquals(100.4, g.entryUsed, 1e-9)
        assertEquals(1, g.res)
    }

    // ---------- candidato en sombra
    @Test fun candidatoArrancaIgualAlCampeonYAprendeAcotado() {
        val champ = DoubleArray(Learner.N_FEATURES) { if (it == 0) 0.4 else 0.0 }
        val sm = ShadowModel()
        sm.initFrom(champ)
        assertEquals(0.0, sm.maxAbsDiff(champ), 0.0)
        // Datos sintéticos: sube cuando x0 > 0.
        val rnd = java.util.Random(7)
        var llFirst = 0.0
        var llLast = 0.0
        for (i in 0 until 4000) {
            val x = DoubleArray(Learner.N_FEATURES) { if (it == 0 || it == 3) rnd.nextGaussian() else 0.0 }
            val up = x[0] + 0.5 * rnd.nextGaussian() > 0
            val p = sm.predictUp(0.5, x)
            val ll = -ln(if (up) p else 1 - p)
            if (i < 500) llFirst += ll / 500 else if (i >= 3500) llLast += ll / 500
            sm.learn(0.5, x, up)
        }
        assertTrue("debe mejorar: $llFirst → $llLast", llLast < llFirst)
        assertTrue(sm.w.all { abs(it) <= 3.0 })
        val n = sm.n
        sm.learn(0.5, DoubleArray(0), true) // sin variables no aprende
        assertEquals(n, sm.n)
    }

    @Test fun fantasmasContaminadasNoCuentanEnEstadisticas() {
        val t = GhostTracker()
        val a = Ghost(0, 1, 100.0, 1, 0.6, 0, atr = 1.0).also { it.res = 1 }
        val b = Ghost(0, 1, 100.0, 1, 0.6, 0, atr = 1.0).also { it.res = 0; it.contaminated = true }
        t.add(a); t.add(b)
        assertEquals(Pair(1, 1), t.recent(20))   // la contaminada no entra en la guardia de régimen
        assertEquals(Pair(1, 1), t.samples())
    }
}
