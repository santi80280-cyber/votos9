package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** V2.8: el modo activo decide con la tabla de dictámenes (como la simulación) y no con las lecturas en sombra. */
class V28Test {
    @Test fun usaLaTablaDeDictamenesYNoLaSombra() {
        val b = StrategyBandit()
        // En sombra el selector ve a Máquina en 48 %…
        repeat(300) { b.learn(30, 4, Regime.TRANQUILO, it % 100 < 48, 1) }
        // …pero en dictámenes acierta 62 %.
        val ds = DictStats()
        repeat(50) { ds.learn(4, Regime.TRANQUILO, it % 50 < 31) }
        val sig = intArrayOf(0, 0, 0, 0, 1, 0, 0)
        val all = BooleanArray(7) { true }
        assertNull(b.chooseActive(30, Regime.TRANQUILO, sig, all))
        val p = b.chooseActive(30, Regime.TRANQUILO, sig, all, 0.2, 0.53, 0.55, ds)
        assertNotNull(p); assertEquals(4, p!!.arm)
    }

    @Test fun vaivenCuentaComoTranquiloYSeGuarda() {
        val ds = DictStats()
        repeat(30) { ds.learn(6, Regime.VAIVEN, it % 10 < 6) }
        val (acc, n) = ds.stat(6, Regime.TRANQUILO)
        assertTrue(n > 25); assertEquals(0.6, acc, 0.05)
        val c = DictStats(); assertTrue(c.load(ds.save())); assertEquals(acc, c.stat(6, Regime.TRANQUILO).first, 1e-3)
    }

    @Test fun mínimoRelajadoDejaOperarALaLiderDelBrusco() {
        val b = StrategyBandit(); val ds = DictStats()
        repeat(200) { ds.learn(0, Regime.BRUSCO, (it * 27) % 50 < 27) }  // votos55 ≈ 54 % repartido
        val sig = intArrayOf(1, 0, 0, 0, 0, 0, 0); val all = BooleanArray(7) { true }
        val acc = ds.stat(0, Regime.BRUSCO).first; assertTrue("acc $acc", acc in 0.53..0.549)
        assertNull(b.chooseActive(30, Regime.BRUSCO, sig, all, 0.2, 0.53, 0.55, ds))
        assertEquals(0, b.chooseActive(30, Regime.BRUSCO, sig, all, 0.2, 0.51, 0.53, ds)!!.arm)
    }
}
