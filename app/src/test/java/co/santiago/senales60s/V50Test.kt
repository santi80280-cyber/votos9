package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V50Test {
    @Test fun etiquetaDelPrecioNoSeConfundeConElReloj() {
        // Olymp pone el reloj de la operación pegado a la etiqueta: "00:05 7509.3877".
        val p = PriceTag.pick(listOf("00:05 7509.3877", "00:05", "7509.3877"), 7509.39, 0.02, 4)!!
        assertEquals(7509.3877, p.first, 1e-9); assertEquals("7509.3877", p.second)
        // Etiquetas del eje cercanas pero fuera de tolerancia, números cortados y basura: nada.
        assertNull(PriceTag.pick(listOf("7509.2000", "7509.6000", "05", "7509", "abc"), 7509.39, 0.02, 4))
        // Coma decimal y varios candidatos: el más cercano al cierre calculado.
        assertEquals(7509.3901, PriceTag.pick(listOf("7509,3950", "7509,3901"), 7509.39, 0.02, 4)!!.first, 1e-9)
    }

    @Test fun leccionDeUnaOperacion() {
        val i = Lessons.Input(false, 1, "reversa", 5, 17, "Rebote: SUBE contra 1.8 velas en 60 s", 6.0, 14.0, 6.0, 15.0, 8.0 / 19.0,
            false, false, false, true, 12.0, 22.0, Lessons.tecLine(intArrayOf(1, 0, -1), 1, false), "racha", 0.55, "")
        val ls = Lessons.build(i)
        assertTrue(ls[0].startsWith("✗ PERDIÓ SUBE · reversa · vela 5 s · vence 17 s"))
        assertTrue(ls[1], ls[1].contains("pasó de 6/14 a 6/15") && ls[1].contains("BAJA prioridad"))
        assertTrue(ls.any { it.contains("Rebote medido en real: 12/22 (55 %)") })
        assertTrue(ls.any { it.contains("Envolvente a favor (falló)") && it.contains("Valor en contra (acertó)") })
        assertTrue(ls.last().contains("prefiero racha (55 %"))
        assertEquals(Lessons.HEADER.split(",").size, Lessons.csvLine(0, i, ls).split(",").size)
    }

    @Test fun leccionCuandoUnaEstrategiaQuedaReforzada() {
        val i = Lessons.Input(true, -1, "votos58", 15, 19, "", 5.0, 7.0, 6.0, 8.0, 0.667, false, true, false, false, 0.0, 0.0, "", "votos58", 0.667, "")
        val ls = Lessons.build(i)
        assertTrue(ls[0].startsWith("✓ GANÓ BAJA")); assertTrue(ls[1].contains("REFORZADA"))
        assertEquals("", Lessons.tecLine(intArrayOf(0, 0, 0), 1, true))
    }
}
