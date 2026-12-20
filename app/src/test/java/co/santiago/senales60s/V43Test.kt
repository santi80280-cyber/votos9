package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V43Test {
    private val v58 = StrategyBandit.ARMS.indexOf("votos58")
    private val maq = StrategyBandit.ARMS.indexOf("maquina")

    @Test fun cubetasDeVela() {
        assertEquals(0, CandleStats.bucket(5)); assertEquals(1, CandleStats.bucket(10)); assertEquals(2, CandleStats.bucket(15)); assertEquals(3, CandleStats.bucket(30))
    }

    @Test fun refuerzaLoQueFuncionaEnLaVelaActualYNoMezclaVelas() {
        val s = CandleStats()
        repeat(7) { s.learn(15, v58, true) }; repeat(3) { s.learn(15, v58, false) }      // 7/10 en velas de 15 s
        repeat(50) { s.learn(5, v58, it % 2 == 0) }                                        // 50 % en velas de 5 s
        assertTrue(s.boosted(15)[v58]); assertFalse(s.boosted(5)[v58])
        assertEquals(0.7, s.total(15).first, 1e-9); assertEquals(10.0, s.total(15).second, 1e-9)
        // Pocas operaciones no bastan: 3/3 no refuerza, 0/3 no castiga.
        repeat(3) { s.learn(15, maq, false) }
        assertFalse(s.weak(15)[maq])
        repeat(7) { s.learn(15, maq, false) }                                              // 0/10 → baja prioridad
        assertTrue(s.weak(15)[maq]); assertFalse(s.boosted(15)[maq])
        assertTrue(s.text(15).contains("▶15 s")); assertTrue(s.text(15).contains("refuerzo: votos58"))
        val t = CandleStats(); assertTrue(t.load(s.save())); assertEquals(s.save(), t.save())
        assertFalse(CandleStats().load("x"))
    }

    @Test fun seReconstruyeConElHistorialSoloConOperacionesReales() {
        val head = "tipo,resultado,tocada,vela_s,fuente_resultado,estrategia_v2"
        val rows = listOf("dictamen,acierto,si,15,olymp,votos58", "dictamen,fallo,si,15,olymp,votos58", "dictamen,acierto,no,15,precio,votos58",
            "muestra,acierto,no,15,precio,", "dictamen,acierto,si,5,olymp,ritmo", "dictamen,pendiente,si,15,olymp,votos58")
        val s = CandleStats()
        assertEquals(3, s.warm((listOf(head) + rows).joinToString("\n")))
        assertEquals(2.0, s.total(15).second, 1e-9); assertEquals(1.0, s.total(5).second, 1e-9); assertEquals(2.0, s.count(15, v58), 1e-9)
    }

    @Test fun elEscudoSigueFuncionandoCuandoSeEnciende() {
        val s = ProfitShield()
        s.onReal(false, -1.0, 0); assertFalse(s.allowReal(0)); s.onShadow(true, 0); assertTrue(s.allowReal(0))
    }
}
