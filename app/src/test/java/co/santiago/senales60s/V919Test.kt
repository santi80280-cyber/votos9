package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class V919Test {
    private fun fail2(b: BlockManager, t0: Long) {
        for ((i, c) in "PPPPPPPPPP".withIndex()) b.onResult(c == 'G', "ruido(minimo)", t0 + i * 70_000L)
    }

    /** Reinicio con fantasmas: [wins] de 18 para "contraria" (precio sube; contraria dice SUBE en las primeras wins). */
    private fun resetWith(b: BlockManager, t0: Long, wins: Int) {
        fail2(b, t0)
        var t = t0 + 1_000_000L
        for (i in 0 until 18) {
            val up = if (i < wins) 1 else -1
            b.addGhost(t, 100.0, mapOf("mixta" to -up, "motor" to -up, "contraria" to up))
            t += 10_000
        }
        b.resolveGhosts(t + 70_000, { 101.0 }, 0.0001)
        b.step(t + 10_000_000L)
    }

    @Test fun cambiaSoloConDosTercios() {
        val b = BlockManager()
        resetWith(b, 0, 12)                      // 12/18 → cambia
        assertEquals("contraria", b.strategy)
        resetWith(b, 50_000_000L, 11)            // contraria 11/18, mixta 7/18 → nadie llega a 12: vuelve a mixta
        assertEquals("mixta", b.strategy)
    }

    @Test fun guardaYRecuperaElBloque() {
        val b = BlockManager()
        resetWith(b, 0, 13)
        b.onResult(true, "", 20_000_000L); b.onResult(false, "ruido", 20_070_000L)
        val saved = b.save(20_100_000L)
        val r = BlockManager()
        assertTrue(r.restore(saved, 20_100_000L + 30 * 60_000L))
        assertEquals("contraria", r.strategy)
        assertEquals(b.blockNo, r.blockNo)
        assertEquals(listOf(true, false), r.marks)
        assertEquals(b.blocksFailed, r.blocksFailed)
        // Más de 1 hora después no se recupera.
        assertFalse(BlockManager().restore(saved, 20_100_000L + 2 * 3_600_000L))
    }

    @Test fun fantasmasFiltradasSeMidenYSeGuardan() {
        val dir = Files.createTempDirectory("fg").toFile()
        val f = FilteredGhosts()
        assertTrue(f.add(1_000_000L, 1, 100.0, "zona_normal", "normal", -1, Double.NaN, "mixta:motor", "Compound Index"))
        assertFalse("máx. una cada 30 s", f.add(1_010_000L, -1, 100.0, "zona_normal", "normal", -1, Double.NaN, "m", "C"))
        assertTrue(f.add(1_040_000L, -1, 100.0, "zona_normal+sin_nivel_tocado", "normal", 0, 0.4, "m", "C"))
        f.resolve(dir, 1_200_000L, { 101.0 }, 0.0001)      // sube: la 1.ª gana, la 2.ª pierde
        assertEquals(Pair(1, 2), f.stats("zona_normal", true))
        assertEquals(Pair(0, 1), f.stats("sin_nivel_tocado", true))
        val g = FilteredGhosts(); g.load(dir)
        assertEquals(Pair(1, 2), g.stats("todas"))
        assertTrue(g.text().contains("histórico"))
    }
}
