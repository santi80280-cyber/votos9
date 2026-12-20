package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V2Test {
    @Test fun elSelectorPrefiereLaEstrategiaQueGana() {
        val b = StrategyBandit()
        repeat(300) { i -> b.learn(30, 2, Regime.TRANQUILO, i % 10 < 7); b.learn(30, 0, Regime.TRANQUILO, i % 10 < 4) }
        val all = BooleanArray(StrategyBandit.N) { true }
        var reversa = 0
        repeat(200) { if (b.choose(30, Regime.TRANQUILO, intArrayOf(1, 0, -1, 0, 0, 0), all)?.arm == 2) reversa++ }
        assertTrue(reversa in 140..200)   // V2.7: si la otra está en pausa por franja, la líder opera siempre
    }

    @Test fun usaElEscenarioSoloConDatosSuficientes() {
        val b = StrategyBandit()
        repeat(5) { b.learn(30, 1, Regime.VAIVEN, false) }
        assertFalse(b.stat(30, 1, Regime.VAIVEN).regimeData)
        repeat(20) { b.learn(30, 1, Regime.VAIVEN, false) }
        assertTrue(b.stat(30, 1, Regime.VAIVEN).regimeData)
    }

    @Test fun detectaDerivaYApartaLaEstrategia() {
        val b = StrategyBandit()
        repeat(300) { i -> b.learn(30, 3, Regime.TRANQUILO, i % 10 < 7) }
        repeat(25) { b.learn(30, 3, Regime.TRANQUILO, false) }
        assertTrue(b.stat(30, 3, Regime.TRANQUILO).drift)
        assertNull(b.choose(30, Regime.TRANQUILO, intArrayOf(0, 0, 0, 1, 0, 0), BooleanArray(6) { true }))
    }

    @Test fun guardaYRecuperaElSelector() {
        val b = StrategyBandit()
        repeat(50) { b.learn(60, 4, Regime.TENDENCIA, true) }
        val c = StrategyBandit(); c.load(b.save())
        assertEquals(b.stat(60, 4, Regime.TENDENCIA).acc, c.stat(60, 4, Regime.TENDENCIA).acc, 0.01)
    }

    @Test fun votoEnDerivaUsaLaMemoriaCorta() {
        val e = VoteEngine()
        val v = intArrayOf(0, 1, 0, 0, 0, 0, 0)
        repeat(200) { i -> e.learn(30, v, if (i % 10 < 7) 1 else -1) }
        val before = e.weight(30, 1)
        repeat(30) { e.learn(30, v, -1) }
        assertTrue(e.drift(30, 1))
        assertTrue(e.weight(30, 1) < before)
    }

    @Test fun boletaYSesionRecuperada() {
        val s = SessionBook()
        s.onTrade("reversa", "tranquilo", true, 0.9); s.onTrade("votos58", "vaivén", false, 0.9); s.onBlocked("espera_salto+ciclo")
        val r = SessionBook()
        assertTrue(r.restore(s.save()))
        val t = r.text("")
        assertTrue(t.contains("ganadas 1"))
        assertTrue(t.contains("reversa 1/1"))
        assertNotNull(t)
    }
}

class V21Test {
    @Test fun copiaDeSeguridadDeLoAprendido() {
        val d = java.nio.file.Files.createTempDirectory("v21").toFile()
        LearnBackup.write(d, "votos-x", "selector-y")
        val r = LearnBackup.read(d)!!
        assertEquals("votos-x", r.first); assertEquals("selector-y", r.second)
    }

    @Test fun detectaSelectorSinAprender() {
        val b = StrategyBandit()
        assertTrue(b.isPrior())
        b.learn(30, 0, Regime.TRANQUILO, true)
        assertFalse(b.isPrior())
    }
}

class V22Test {
    @Test fun cargaElFormatoAnteriorSinPerderlo() {
        val old = (0 until 50).joinToString("") { "1.000,2.000,0.500,1.000;" }
        val b = StrategyBandit(); b.load(old)
        assertEquals(0.5, b.stat(30, 0, Regime.VAIVEN).acc, 0.01)
        val c = StrategyBandit(); c.load(b.save())
        assertEquals(b.stat(30, 2, Regime.VAIVEN).acc, c.stat(30, 2, Regime.VAIVEN).acc, 0.001)
    }

    @Test fun franjaSinVentajaPausaLaEstrategia() {
        val b = StrategyBandit()
        repeat(30) { b.learn(30, 2, Regime.TRANQUILO, false, 1) }
        assertTrue(b.slotBlocked(30, 2, 1))
        assertFalse(b.slotBlocked(30, 2, 0))
    }

    @Test fun memoriaLargaNoOlvidaEnUnaHora() {
        val b = StrategyBandit()
        repeat(2000) { i -> b.learn(30, 1, Regime.TRANQUILO, i % 10 < 7, 0) }
        repeat(400) { b.learn(30, 1, Regime.TRANQUILO, false, 1) }
        assertTrue(b.stat(30, 1, Regime.TRANQUILO).acc > 0.5)
    }
}

class V23Test {
    @Test fun aprendizajeEligeAunqueHayaDeriva() {
        val b = StrategyBandit()
        repeat(300) { i -> b.learn(30, 3, Regime.TRANQUILO, i % 10 < 7, 0) }
        repeat(25) { b.learn(30, 3, Regime.TRANQUILO, false, 0) }
        val sig = intArrayOf(0, 0, 0, 1, 0, 0)
        val all = BooleanArray(6) { true }
        assertNull(b.choose(30, Regime.TRANQUILO, sig, all))
        assertEquals(3, b.chooseAny(30, Regime.TRANQUILO, sig, all)!!.arm)
    }
}

class V24Test {
    @Test fun laLiderSeAplicaMasSinDescartarALasDemas() {
        val b = StrategyBandit()
        repeat(300) { i -> b.learn(30, 3, Regime.TRANQUILO, i % 10 < 7); b.learn(30, 2, Regime.TRANQUILO, i % 10 < 6) }
        val all = BooleanArray(6) { true }
        assertEquals(3, b.leader(30, Regime.TRANQUILO, all))
        var lead = 0; var other = 0
        repeat(1000) {
            val p = b.choose(30, Regime.TRANQUILO, intArrayOf(0, 0, 1, 1, 0, 0), all, 0.2)!!
            if (p.arm == 3) lead++ else other++
        }
        assertTrue(lead in 740..860)
        assertTrue(other in 140..260)
    }
}
