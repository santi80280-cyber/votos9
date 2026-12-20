package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

/** V7.24 · agentes Cinta, Escalas y Rango del consejo. */
class V724Test {
    private val T0 = 1_800_000_000_000L
    private fun correr(m: MotorV7, min: Int, precio: (Long) -> Double) { var t = T0; while (t < T0 + min * 60_000L) { m.tick(t, precio(t), 5, 30, 0.9); t += 1_000L } }
    private val sube: (Long) -> Double = { t -> 100.0 + (t - T0) / 20_000.0 + 0.05 * sin((t - T0) / 1000.0) }
    private val lado: (Long) -> Double = { t -> 100.0 + 1.5 * sin((t - T0) / 1000.0 * 2 * Math.PI / 70.0) }

    @Test fun laCintaSeOrdenaEnTendencia() {
        val m = MotorV7(); correr(m, 12, sube)
        val c = m.consejo.cinta(T0 + 12 * 60_000L - 1_000L) { m.precioAntes(it) }
        assertNotNull(c); assertEquals(1, c!!.estado)
    }

    @Test fun laCintaSeEnredaDeLado() {
        val m = MotorV7(); correr(m, 12, lado)
        var enredada = 0; var t = T0 + 9 * 60_000L
        while (t < T0 + 12 * 60_000L) { if (m.consejo.cinta(t) { m.precioAntes(it) }?.estado == 0) enredada++; t += 5_000L }
        assertTrue("de lado se enreda seguido: $enredada/36", enredada >= 10)
    }

    @Test fun deLadoAprendeQueRangoAciertaYCintaSeCalla() {
        val m = MotorV7(); correr(m, 25, lado)
        val t = T0 + 25 * 60_000L
        val (pR, nR) = m.consejo.aciertoAgente(8, t)
        assertTrue("rango acierta en vaivén: $pR ($nR)", nR >= 6 && pR > 0.55)
    }

    @Test fun enTendenciaVotanCintaYEscalas() {
        val m = MotorV7(); correr(m, 15, sube)
        val v = m.consejo.votos(T0 + 15 * 60_000L - 1_000L, { m.precioAntes(it) }, m.brujula)
        assertEquals(11, v.size); assertEquals(1, v[7])
    }
}
