package co.santiago.senales60s

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas del motor con velas sintéticas. El motor de la v9.5 es el mismo de la v9.4:
 * estas pruebas fijan su comportamiento para detectar regresiones en cambios futuros.
 */
class SignalEngineTest {

    private fun candles(n: Int, step: Double, noise: Long = 3): List<Candle> {
        val rnd = java.util.Random(noise)
        val out = ArrayList<Candle>()
        var price = 500.0
        for (i in 0 until n) {
            val o = price
            val c = price + step + rnd.nextGaussian() * 2
            val h = maxOf(o, c) + 1.5
            val l = minOf(o, c) - 1.5
            out.add(Candle(i * 10, i * 10 + 6, (1000 - h).toInt(), (1000 - l).toInt(), (1000 - maxOf(o, c)).toInt(), (1000 - minOf(o, c)).toInt(), c >= o, o, h, l, c))
            price = c
        }
        return out
    }

    private fun run(cs: List<Candle>, candleSec: Double) = SignalEngine().analyze(
        Reading(cs, Rect()), 95.0, 0.0, System.currentTimeMillis(), candleSec,
        { _, _ -> Pair(0, 0) }, Pair(0, 0), 0.0
    )

    @Test fun pocasVelasBloquea() {
        val r = run(candles(10, 1.0), 5.0)
        assertFalse(r.ready)
        assertEquals("block", r.state)
    }

    @Test fun horizonteSegunDuracion() {
        val cs = candles(60, 1.0)
        assertEquals(12, run(cs, 5.0).horizon)  // 12 velas de 5 s = 1 min
        assertEquals(4, run(cs, 15.0).horizon)  // el error de la v9.4: 4 velas
    }

    @Test fun duracionEquivocadaCambiaElAnalisis() {
        val cs = candles(60, 0.8)
        val a = run(cs, 5.0)
        val b = run(cs, 15.0)
        assertTrue(a.projPx != b.projPx)
    }

    @Test fun tendenciaAlcistaInclinaSube() {
        val r = run(candles(60, 3.0), 5.0)
        assertTrue(r.ready)
        assertEquals(1, r.dir)
        assertTrue(r.pPriorUp > 0.5)
    }

    @Test fun mismoInsumoMismoResultado() {
        val cs = candles(60, 0.5, noise = 11)
        val a = run(cs, 5.0)
        val b = run(cs, 5.0)
        assertEquals(a.state, b.state)
        assertEquals(a.pEst, b.pEst, 1e-12)
        assertEquals(a.hold, b.hold)
    }

    @Test fun umbralUsaElPayoutReal() {
        val r = run(candles(60, 1.0), 5.0)
        assertEquals(1 / 1.95, r.be, 1e-9)
        assertEquals(1 / 1.95 + 0.015, r.thr, 1e-9)
    }
}
