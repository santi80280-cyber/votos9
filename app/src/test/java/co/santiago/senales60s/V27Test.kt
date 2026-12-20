package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** V2.7: modo activo (selectividad por escenario) y "brusco → solo líder". */
class V27Test {
    private fun teach(b: StrategyBandit, arm: Int, reg: Regime, winsOf10: Int, n: Int = 40) =
        repeat(n) { b.learn(30, arm, reg, it % 10 < winsOf10, 1) }

    @Test fun enBruscoSoloLaLiderConAlMenos55() {
        val b = StrategyBandit()
        teach(b, 0, Regime.BRUSCO, 6)   // votos55 60 %
        teach(b, 2, Regime.BRUSCO, 4)   // reversa 40 %
        val all = BooleanArray(7) { true }
        assertNull("reversa no es la líder del brusco", b.chooseActive(30, Regime.BRUSCO, intArrayOf(0, 0, 1, 0, 0, 0, 0), all))
        val p = b.chooseActive(30, Regime.BRUSCO, intArrayOf(-1, 0, 1, 0, 0, 0, 0), all)!!
        assertEquals(0, p.arm); assertEquals(-1, p.dir)
        assertEquals(0, b.regimeBest(30, Regime.BRUSCO, all).first)
    }

    @Test fun enTranquiloCualquieraConVentajaEnElEscenario() {
        val b = StrategyBandit()
        teach(b, 6, Regime.TRANQUILO, 6)  // ritmo 60 %
        teach(b, 4, Regime.TRANQUILO, 7)  // máquina 70 %
        teach(b, 2, Regime.TRANQUILO, 4)  // reversa 40 %
        val all = BooleanArray(7) { true }
        assertEquals(6, b.chooseActive(30, Regime.TRANQUILO, intArrayOf(0, 0, 0, 0, 0, 0, 1), all)!!.arm)
        assertNull(b.chooseActive(30, Regime.TRANQUILO, intArrayOf(0, 0, 1, 0, 0, 0, 0), all))
        var maq = 0
        repeat(200) { if (b.chooseActive(30, Regime.TRANQUILO, intArrayOf(0, 0, 0, 0, 1, 0, 1), all, 0.2)!!.arm == 4) maq++ }
        assertTrue("la mejor (máquina) la mayoría de las veces: $maq", maq > 140)
    }

    @Test fun sinDatosDelEscenarioNoOpera() {
        val b = StrategyBandit()
        assertNull(b.chooseActive(30, Regime.TRANQUILO, intArrayOf(1, 1, 1, 1, 1, 1, 1), BooleanArray(7) { true }))
    }
}

class V27LiderSolaTest {
    @Test fun siLaLiderEsLaUnicaConSenalSiempreOpera() {
        val b = StrategyBandit()
        repeat(300) { assertEquals(2, b.choose(30, Regime.TRANQUILO, intArrayOf(0, 0, 1, 0, 0, 0, 0), BooleanArray(7) { true }, 0.2)!!.arm) }
    }
}
