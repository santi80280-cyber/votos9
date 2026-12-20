package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V44Test {
    private val C = ReboteGate.Cls.REBOTE

    @Test fun clasificaLaEntradaSegunElMovimientoPrevio() {
        // atr = 0.2. El precio cayó 0.3 (1.5 velas) en 60 s y 0.2 en 30 s.
        assertEquals(C, ReboteGate.classify(1, -0.3, -0.2, 0.2))                       // SUBE contra la caída → rebote
        assertEquals(ReboteGate.Cls.FAVOR, ReboteGate.classify(-1, -0.3, -0.2, 0.2))   // BAJA a favor de la caída
        assertEquals(ReboteGate.Cls.PLANO, ReboteGate.classify(1, -0.1, -0.05, 0.2))   // casi no se movió
        assertEquals(ReboteGate.Cls.PLANO, ReboteGate.classify(-1, -0.1, -0.05, 0.2))
        // El caso de la foto: cayó 3,3 velas en 30 s → no se opera en contra.
        assertEquals(ReboteGate.Cls.FUERTE, ReboteGate.classify(1, -0.45, -0.66, 0.2))
        assertEquals(ReboteGate.Cls.FAVOR, ReboteGate.classify(-1, -0.45, -0.66, 0.2))
        // Espejo: subió 2 velas, BAJA es rebote.
        assertEquals(C, ReboteGate.classify(-1, 0.4, 0.3, 0.2))
        assertEquals(ReboteGate.Cls.SIN_DATOS, ReboteGate.classify(1, null, -0.2, 0.2))
        assertEquals(ReboteGate.Cls.SIN_DATOS, ReboteGate.classify(1, -0.3, -0.2, 0.0))
        // Tamaños ajustables.
        assertEquals(C, ReboteGate.classify(1, -0.1, -0.05, 0.2, minMove = 0.5))
        assertEquals(C, ReboteGate.classify(1, -0.45, -0.66, 0.2, maxMove = 4.0))
    }

    @Test fun marcadorRealYSombra() {
        val r = ReboteGate()
        r.real(true); r.real(true); r.real(false)
        assertEquals(3.0, r.stat(0).second, 1e-9); assertEquals(2.0 / 3, r.stat(0).first, 1e-9)
        r.shadow(0, 1, 100.0, 17_000L, ReboteGate.Cls.PLANO)
        r.shadow(5_000L, 1, 100.0, 17_000L, ReboteGate.Cls.PLANO)                     // antes de 10 s: no se repite
        r.shadow(12_000L, -1, 100.5, 17_000L, ReboteGate.Cls.FAVOR)
        r.shadow(30_000L, 1, 100.0, 17_000L, ReboteGate.Cls.REBOTE)                   // lo operado no va a la sombra
        r.feed(16_000L, 100.2); assertEquals(0.0, r.stat(1).second, 1e-9)             // aún no vence
        r.feed(17_500L, 100.2); assertEquals(1.0, r.stat(1).second, 1e-9); assertEquals(1.0, r.stat(1).first, 1e-9)
        r.feed(29_500L, 100.7); assertEquals(1.0, r.stat(2).second, 1e-9); assertEquals(0.0, r.stat(2).first, 1e-9)
        assertTrue(r.text().contains("reales 67% de 3")); assertTrue(r.text().contains("plano 100% de 1"))
        val t = ReboteGate(); assertTrue(t.load(r.save())); assertEquals(r.save(), t.save())
    }

    @Test fun movimientoDelPrecioEnElTester() {
        val t = LiveTester()
        assertNull(t.move(0, 60))
        for (s in 0..70) t.feed(s * 1000L, 100.0 + s * 0.01, 0.2, "A")
        assertEquals(0.60, t.move(70_000L, 60)!!, 1e-6)
        assertEquals(0.30, t.move(70_000L, 30)!!, 1e-6)
        assertNull(t.move(80_000L, 60))                                               // sin precio reciente
    }
}
