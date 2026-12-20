package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

class V76Test {
    private fun feed(ind: IndicadoresV7, xs: List<Double>): List<Int> = xs.map { ind.up(it, it + 0.1, it - 0.1, it); ind.cruce }

    @Test fun cruceAlAlzaTrasBajada() {
        val ind = IndicadoresV7()
        val baja = (0 until 30).map { 100.0 - it * 0.5 }
        val sube = (1..15).map { 85.5 + it * 1.0 }
        val cr = feed(ind, baja + sube)
        assertEquals(-1, ind.dirCruce.let { if (cr.take(30).contains(-1)) -1 else 0 })
        assertTrue("debe haber cruce alcista", cr.drop(30).contains(1))
        assertEquals(1, ind.alineacion())
        assertEquals(1, cr.drop(30).count { it == 1 })   // un solo cruce, no repite en cada vela
    }

    @Test fun cruceALaBajaTrasSubida() {
        val ind = IndicadoresV7()
        val cr = feed(ind, (0 until 30).map { 100.0 + it * 0.5 } + (1..15).map { 114.5 - it * 1.0 })
        assertTrue(cr.drop(30).contains(-1)); assertEquals(-1, ind.alineacion())
        assertTrue(ind.ema4 < ind.ema8 && ind.ema8 < ind.ema16)
    }

    @Test fun sinDatosNoHayCruce() {
        val ind = IndicadoresV7()
        val cr = feed(ind, (0 until 10).map { 100.0 + it })
        assertTrue(cr.all { it == 0 })
    }
}
