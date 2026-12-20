package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v9.17: cambio bloque (bloques de 5, meta 3; lento cada 2 min; reinicio de 5 min con fantasmas). */
class BlockManagerTest {
    private fun feed(b: BlockManager, res: String, t0: Long = 0): BlockManager.Event? {
        var ev: BlockManager.Event? = null
        res.forEachIndexed { i, c -> ev = b.onResult(c == 'G', if (c == 'G') "" else "ruido(minimo)", t0 + i * 70_000L) ?: ev }
        return ev
    }

    @Test fun bloqueCumplidoSigueNormal() {
        val b = BlockManager()
        assertNull(b.onResult(true, "", 0))
        val ev = feed(b, "GPGG", 70_000)
        assertEquals("bloque_cumplido", ev!!.kind)
        assertEquals(BlockManager.Mode.NORMAL, b.mode)
        assertEquals(2, b.blockNo)
        assertTrue(b.canTrade(1))
    }

    @Test fun bloqueFallidoPasaALentoYVuelveANormal() {
        val b = BlockManager()
        assertEquals("bloque_fallido", feed(b, "GPPGP")!!.kind)
        assertEquals(BlockManager.Mode.LENTO, b.mode)
        b.onTapped(1_000_000)
        assertFalse(b.canTrade(1_000_000 + 60_000))
        assertTrue(b.canTrade(1_000_000 + 121_000))
        assertEquals("bloque_cumplido", feed(b, "GGGPP")!!.kind)
        assertEquals(BlockManager.Mode.NORMAL, b.mode)
    }

    @Test fun dosFallidosReinicioConFantasmasYEleccion() {
        val b = BlockManager()
        feed(b, "PPGPP")
        val ev = feed(b, "PGPPP", 400_000)
        assertEquals("reinicio", ev!!.kind)
        assertEquals(BlockManager.Mode.REINICIO, b.mode)
        assertTrue(ev.text.contains("ruido"))
        assertFalse(b.canTrade(800_000))
        assertNull(b.onResult(true, "", 800_000))          // durante el reinicio no cuenta
        // Fantasmas: el precio sube siempre; "contraria" dice SUBE, las otras BAJA.
        var t = 1_000_000L
        repeat(20) {
            b.addGhost(t, 100.0, mapOf("mixta" to -1, "motor" to -1, "contraria" to 1))
            t += 10_000
        }
        b.resolveGhosts(t + 70_000, { 101.0 }, 0.0001)
        val end = b.step(Long.MAX_VALUE / 2)
        assertEquals("fin_reinicio", end!!.kind)
        assertEquals("contraria", b.strategy)
        assertEquals(BlockManager.Mode.NORMAL, b.mode)
    }

    @Test fun sinFantasmasSuficientesSeMantieneLaEstrategia() {
        val b = BlockManager()
        feed(b, "PPPPP"); feed(b, "PPPPP", 400_000)
        b.addGhost(1_000_000, 100.0, mapOf("mixta" to 1, "motor" to 1, "contraria" to -1))
        b.resolveGhosts(1_100_000, { 99.0 }, 0.0001)
        b.step(Long.MAX_VALUE / 2)
        assertEquals("mixta", b.strategy)
    }
}
