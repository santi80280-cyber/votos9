package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

/** V7.23 · consejo de agentes + juez. */
class V723Test {
    private val T0 = 1_800_000_000_000L
    private val sube: (Long) -> Double = { t -> 100.0 + (t - T0) / 20_000.0 + 0.3 * sin((t - T0) / 1000.0 * 2 * Math.PI / 47.0) }

    private fun correr(m: MotorV7, hasta: Long, precio: (Long) -> Double) {
        var t = T0; while (t < hasta) { m.tick(t, precio(t), 5, 30, 0.9); t += 1_000L }
    }

    @Test fun elJuezAprendeQueAgenteAciertaEnTendencia() {
        val m = MotorV7(); correr(m, T0 + 20 * 60_000L, sube)
        val t = T0 + 20 * 60_000L
        val (pT, nT) = m.consejo.aciertoAgente(0, t)
        assertTrue("tendencia acierta: $pT ($nT)", pT > 0.6 && nT >= 6)
        val (pJ, nJ) = m.consejo.aciertoJuez(t)
        assertTrue("el juez también: $pJ ($nJ)", pJ > 0.55)
        val vSube = m.consejo.veredicto(t, 1, { m.precioAntes(it) }, m.brujula)
        val vBaja = m.consejo.veredicto(t, -1, { m.precioAntes(it) }, m.brujula)
        assertTrue(vSube.apoyo > 0); assertTrue(vBaja.apoyo < 0)
    }

    @Test fun enObservadorNuncaVetaYEnActivoSi() {
        val m = MotorV7(); correr(m, T0 + 20 * 60_000L, sube)
        val t = T0 + 20 * 60_000L
        val v = m.consejo.veredicto(t, -1, { m.precioAntes(it) }, m.brujula)
        m.consejo.modo = ConsejoV7.OBSERVADOR; assertFalse(m.consejo.veta(v)); assertTrue(m.consejo.vetaria(v))
        m.consejo.modo = ConsejoV7.ACTIVO; assertTrue("va contra una subida clara", m.consejo.veta(v))
        assertFalse(m.consejo.veta(m.consejo.veredicto(t, 1, { m.precioAntes(it) }, m.brujula)))
    }

    @Test fun apagadoNoMideNada() {
        val m = MotorV7(); m.consejo.modo = ConsejoV7.APAGADO; correr(m, T0 + 10 * 60_000L, sube)
        assertEquals(0.0, m.consejo.aciertoJuez(T0 + 10 * 60_000L).second, 1e-9)
    }

    @Test fun guardaYRecuperaLoAprendido() {
        val m = MotorV7(); correr(m, T0 + 15 * 60_000L, sube)
        val m2 = MotorV7(); m2.consejo.fromJson(m.consejo.toJson())
        val t = T0 + 15 * 60_000L
        assertEquals(m.consejo.aciertoJuez(t).first, m2.consejo.aciertoJuez(t).first, 1e-9)
    }
}
