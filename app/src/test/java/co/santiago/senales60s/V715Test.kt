package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.15 · cuidar la ganancia de una racha: ≥ 3 ganadas seguidas y luego una pérdida → 2 min sin entradas. */
class V715Test {
    private val T0 = 1_800_000_000_000L
    private fun r() = RiesgoV7().also { it.cfg.perdidaMaxDia = 0.0; it.cfg.opsMaxDia = 0; it.cfg.protegerDesde = 1e9; it.cfg.rachaMax = 0; it.cfg.velasTrasCambio = 0; it.cfg.separacionS = 0 }
    private fun op(rg: RiesgoV7, t: Long, gano: Boolean) { rg.entrada(t, 60); rg.resultado(t + 61_000L, gano, 1.0, 0.93) }

    @Test fun tresGanadasYPerdidaPausaDosMinutos() {
        val rg = r(); var t = T0
        repeat(3) { op(rg, t, true); t += 70_000L }
        assertNull("con 3 ganadas sigue operando la cuarta", rg.bloqueo(t, 0.93, "rango", 9))
        op(rg, t, false); val tp = t + 61_000L
        val b = rg.bloqueo(tp + 1_000L, 0.93, "rango", 9)
        assertNotNull(b); assertTrue(b!!, b.contains("Cuidando la ganancia"))
        assertNotNull(rg.bloqueo(tp + 119_000L, 0.93, "rango", 9))
        assertNull("a los 2 minutos vuelve", rg.bloqueo(tp + 121_000L, 0.93, "rango", 9))
    }

    @Test fun rachaLargaSigueYSoloPausaAlPerder() {
        val rg = r(); var t = T0
        repeat(5) { op(rg, t, true); t += 70_000L; assertNull(rg.bloqueo(t, 0.93, "rango", 9)) }
        op(rg, t, false); assertNotNull(rg.bloqueo(t + 62_000L, 0.93, "rango", 9))
    }

    @Test fun sinRachaPreviaNoPausaYSePuedeApagar() {
        val rg = r(); var t = T0
        repeat(2) { op(rg, t, true); t += 70_000L }
        op(rg, t, false); assertNull("con solo 2 ganadas no pausa", rg.bloqueo(t + 62_000L, 0.93, "rango", 9))
        val off = r(); off.cfg.rachaGanadoraMin = 0; t = T0
        repeat(4) { op(off, t, true); t += 70_000L }
        op(off, t, false); assertNull("apagado no pausa", off.bloqueo(t + 62_000L, 0.93, "rango", 9))
        // después de la pausa la racha vuelve a contar desde cero
        val rg2 = r(); t = T0
        repeat(3) { op(rg2, t, true); t += 70_000L }; op(rg2, t, false); t += 200_000L
        op(rg2, t, true); t += 70_000L; op(rg2, t, false)
        assertNull("1 ganada después de la pausa no basta", rg2.bloqueo(t + 62_000L, 0.93, "rango", 9))
    }
}
