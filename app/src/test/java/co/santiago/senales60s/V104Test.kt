package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V104Test {
    @Test fun sesionPorSaldoDeOlymp() {
        val b = BalanceSession()
        b.onBalance(25_885.0, true)
        assertNull("una sola lectura no basta", b.money())
        b.onBalance(25_885.0, true)
        assertEquals(0.0, b.money()!!, 1e-9)
        assertNull("sin monto medido no hay unidades", b.units())
        b.onStake(500.0)
        // con una operación abierta el saldo baja el monto: no cuenta
        b.onBalance(25_385.0, false); b.onBalance(25_385.0, false)
        assertEquals(0.0, b.money()!!, 1e-9)
        // pierde: Olymp no devuelve nada → saldo limpio 25.385
        b.onResolved(25_385.0, othersOpen = false)
        assertEquals(-1.0, b.units()!!, 1e-9)
        assertEquals(-1.0, b.unitsSinceLastResult()!!, 1e-9)
        // gana con payout 93 %: el saldo vuelve a subir 965
        b.onResolved(26_350.0, othersOpen = false)
        assertEquals(0.93, b.units()!!, 1e-9)
        assertEquals(1.93, b.unitsSinceLastResult()!!, 1e-9)
        // lectura absurda del OCR (2.635) se descarta
        b.onBalance(2_635.0, true); b.onBalance(2_635.0, true)
        assertEquals(0.93, b.units()!!, 1e-9)
        // cambio de cuenta: empieza de nuevo
        b.reset(); assertNull(b.money())
    }

    @Test fun frenoUsaElSaldoYNoLosResultadosAnotados() {
        val p = PauseGuard()
        // la app anotó una ganada, pero el saldo dice que la sesión va en −3,1 montos → frena
        val ev = p.onResult(true, 0.93, 1_000L, true, true, 3.0, -3.1)
        assertEquals("freno_sesion", ev?.kind)
        assertTrue(p.stopped)
        // sin saldo (null) sigue sumando resultados como antes
        val q = PauseGuard()
        q.onResult(false, 0.93, 1_000L, false, false, 3.0, null)
        assertEquals(-1.0, q.units, 1e-9)
    }
}
