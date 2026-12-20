package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

/** V7.25 · agentes Bordes y Persigue; Persigue opera solo si se lo gana en fantasma (≥ 55 %, ≥ 20 lecturas). */
class V725Test {
    private val T0 = 1_800_000_000_000L
    private val sube: (Long) -> Double = { t -> 100.0 + (t - T0) / 15_000.0 + 0.25 * sin((t - T0) / 1000.0 * 2 * Math.PI / 37.0) }
    private val lado: (Long) -> Double = { t -> 100.0 + 1.5 * sin((t - T0) / 1000.0 * 2 * Math.PI / 90.0) }

    private fun correr(m: MotorV7, min: Int, precio: (Long) -> Double): List<MotorV7.Decision> {
        val out = ArrayList<MotorV7.Decision>(); var t = T0
        while (t < T0 + min * 60_000L) { m.tick(t, precio(t), 5, 30, 0.95)?.let { if (it.dir != 0) out.add(it) }; t += 1_000L }
        return out
    }

    @Test fun bordesVotaYSeMideEnFantasma() {
        val m = MotorV7(); correr(m, 25, lado)
        val (_, n) = m.consejo.aciertoAgente(ConsejoV7.BORDES, T0 + 25 * 60_000L)
        assertTrue("bordes se mide: $n", n >= 6)
        assertNotNull(m.consejo.ultimoRango)
    }

    @Test fun persigueSeHabilitaSoloConAciertoEnFantasma() {
        val m = MotorV7(); m.consejo.persigueNMin = 2.0
        assertFalse(m.consejo.persigueListo(T0))
        correr(m, 30, sube)
        val (p, n) = m.consejo.persigueAcierto(T0 + 30 * 60_000L)
        assertTrue("persigue en tendencia: $p ($n)", n >= 2 && p >= 0.55)
        assertTrue(m.consejo.persigueListo(T0 + 30 * 60_000L))
        m.consejo.persigueOperable = false
        assertFalse(m.consejo.persigueListo(T0 + 30 * 60_000L))
    }

    @Test fun deLadoPersigueNoSeHabilita() {
        val m = MotorV7(); correr(m, 30, lado)
        assertFalse(m.consejo.persigueListo(T0 + 30 * 60_000L))
    }

    @Test fun persigueGuardaSuMemoria() {
        val m = MotorV7(); correr(m, 20, sube)
        val m2 = MotorV7(); m2.consejo.fromJson(m.consejo.toJson())
        val t = T0 + 20 * 60_000L
        assertEquals(m.consejo.persigueAcierto(t).second, m2.consejo.persigueAcierto(t).second, 1e-9)
    }
}
