package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class LevelTrackerTest {
    /** Alimenta una vela de 5 s por cada precio (un precio por segundo, 5 por vela, con un pequeño rango). */
    private fun feed(lt: LevelTracker, closes: List<Double>, t0: Long = 1_000_000_000L): Long {
        var t = t0
        for (c in closes) {
            for (k in 0 until 5) {
                val p = c + (if (k % 2 == 0) 0.02 else -0.02)
                lt.addPrice(t, p, 5)
                t += 1000
            }
        }
        return t
    }

    @Test
    fun resistenciaFijaCuentaToquesYCambiaDeRolAlRomperse() {
        val lt = LevelTracker()
        // Sube a 10, baja, vuelve a 10 dos veces (toques) y luego rompe con fuerza a 11.
        val up = (0..10).map { 9.0 + it * 0.1 }                  // 9.0 → 10.0
        val down = (1..6).map { 10.0 - it * 0.1 }               // → 9.4
        val back = (1..6).map { 9.4 + it * 0.1 }                // → 10.0 (toque)
        val down2 = (1..6).map { 10.0 - it * 0.1 }
        val back2 = (1..6).map { 9.4 + it * 0.1 }               // → 10.0 (toque)
        val down3 = (1..5).map { 10.0 - it * 0.1 }
        feed(lt, up + down + back + down2 + back2 + down3)
        val r = lt.levels.filter { it.kind == 'R' }.minByOrNull { kotlin.math.abs(it.price - 10.0) }
        assertNotNull("debe existir una resistencia cerca de 10", r)
        assertTrue("la resistencia queda fija cerca de 10: ${r!!.price}", kotlin.math.abs(r.price - 10.02) < 0.06)
        assertTrue("debe contar al menos 2 toques: ${r.touches}", r.touches >= 2)
        // Ruptura: cierres claramente por encima.
        feed(lt, (1..12).map { 9.6 + it * 0.12 }, 1_000_000_000L + 200_000L)
        val flipped = lt.levels.firstOrNull { it.id == r.id }
        assertNotNull(flipped)
        assertEquals("rota, pasa a soporte", 'S', flipped!!.kind)
        assertTrue(flipped.flipped)
    }

    @Test
    fun relacionReboteORupturaSegunPosicionYDireccion() {
        val lt = LevelTracker()
        val up = (0..10).map { 9.0 + it * 0.1 }
        val down = (1..8).map { 10.0 - it * 0.05 }              // → 9.6, cerca del techo en 10
        feed(lt, up + down)
        val near = lt.relation(9.97, -1)
        assertNotNull(near)
        assertEquals("R", near!!.kind.take(1))
        assertEquals("rebote", near.rel)
        assertEquals("ruptura", lt.relation(9.97, 1)!!.rel)
    }

    @Test
    fun aprendeDeLosToquesYLoGuardaEntreSesiones() {
        val dir = Files.createTempDirectory("lv").toFile()
        val lt = LevelTracker()
        val up = (0..10).map { 9.0 + it * 0.1 }
        val down = (1..6).map { 10.0 - it * 0.1 }
        val back = (1..6).map { 9.4 + it * 0.1 }
        val down2 = (1..14).map { 10.0 - it * 0.05 }
        val tEnd = feed(lt, up + down + back + down2)
        // precio "a 60 s" de cualquier evento: el precio más bajo (rebotó en la resistencia)
        lt.resolve(dir, tEnd + 120_000L) { 9.0 }
        val f = java.io.File(dir, "niveles.csv")
        assertTrue("debe guardar niveles.csv", f.exists() && f.readLines().size >= 2)
        assertTrue(f.readText().contains("rebote"))
        lt.recordTrade(dir, LevelTracker.Rel("R", 2, 0.3, "rebote"), true, tEnd)
        val lt2 = LevelTracker()
        lt2.load(dir)
        assertEquals(Pair(1, 1), lt2.tradeStats("rebote"))
        assertTrue(lt2.statsText(), lt2.statsText().contains("operando al rebote 1/1"))
    }
}
