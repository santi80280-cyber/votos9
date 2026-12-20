package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Test

class V52Test {
    @Test fun estadoDelPanelSeArmaConTodosLosDatos() {
        val st = CalcView.State(7511.0522, true, 53, 4, 0.37, 10, 19, 93, -1.6, -0.8, true, 1.0, 3.0,
            VoteEngine.NAMES, DoubleArray(VoteEngine.N) { if (it == 3) -0.36 else 0.0 }, -1, 0.54, 0.55,
            StrategyBandit.ARMS, IntArray(StrategyBandit.N) { if (it == 2) 1 else 0 }, DoubleArray(StrategyBandit.N) { 0.55 },
            DoubleArray(StrategyBandit.N) { 10.0 }, 2, 0.53, 0.48, 0.47, 192.0)
        assertEquals(VoteEngine.N, st.contrib.size)
        assertEquals(StrategyBandit.N, st.armSig.size)
        assertEquals(2, st.chosen)
    }
}
