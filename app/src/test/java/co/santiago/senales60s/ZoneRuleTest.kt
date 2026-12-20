package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** v9.11: regla de zona extrema (primera con el motor, inversa tras pérdida sin racha) y lectura del tipo de cuenta. */
class ZoneRuleTest {
    private val OB = ZoneRule.Zone.SOBRECOMPRA

    @Test fun clasificaZonas() {
        assertEquals(OB, ZoneRule.classify(75.0, 50.0, 0.2))
        assertEquals(OB, ZoneRule.classify(60.0, 90.0, 0.2))
        assertEquals(OB, ZoneRule.classify(60.0, 50.0, 1.2))
        assertEquals(ZoneRule.Zone.SOBREVENTA, ZoneRule.classify(25.0, 50.0, 0.0))
        assertEquals(ZoneRule.Zone.NORMAL, ZoneRule.classify(50.0, 50.0, 0.0))
        assertEquals(ZoneRule.Zone.NORMAL, ZoneRule.classify(75.0, 10.0, 0.0))   // señales contradictorias
        assertEquals(ZoneRule.Zone.NORMAL, ZoneRule.classify(Double.NaN, Double.NaN, Double.NaN))
    }

    @Test fun primeraPierdeEntoncesInversaYValida() {
        val z = ZoneRule()
        z.update(OB, 0)
        assertEquals("", ZoneRule().decide(1).role)                    // zona normal: sin regla
        val d1 = z.decide(1)
        assertEquals("primera", d1.role); assertEquals(1, d1.dir)
        z.onTapped("primera", 1, z.episode)
        assertEquals(0, z.decide(1).dir)                                // esperando resultado
        z.onResult("primera", z.episode, win = false, brokeStreak = false)
        val d2 = z.decide(1)
        assertEquals("inversa", d2.role); assertEquals(-1, d2.dir)      // la señal dice SUBE, se opera BAJA
        z.onTapped("inversa", -1, z.episode)
        z.onResult("inversa", z.episode, win = true, brokeStreak = false)
        assertEquals("validada", z.decide(-1).role)
        assertEquals(0, z.decide(1).dir)                                // contra la dirección validada: no opera
        assertEquals(1, z.inverseWins)
    }

    @Test fun inversaPierdeNoOperaHastaSalirDeLaZona() {
        val z = ZoneRule()
        z.update(OB, 0)
        z.onTapped("primera", 1, z.episode); z.onResult("primera", z.episode, false, false)
        z.onTapped("inversa", -1, z.episode); z.onResult("inversa", z.episode, false, false)
        assertEquals("sin_direccion", z.decide(1).role)
        assertEquals(0, z.decide(-1).dir)
        z.update(ZoneRule.Zone.NORMAL, 30_000)                          // aún dentro de los 60 s
        assertEquals("sin_direccion", z.decide(1).role)
        z.update(ZoneRule.Zone.NORMAL, 61_000)                          // salió de la zona
        assertEquals("", z.decide(1).role)
        z.update(OB, 70_000)                                            // episodio nuevo
        assertEquals("primera", z.decide(1).role)
    }

    @Test fun primeraGanaSigueNormalYRachaNoInvierte() {
        val z = ZoneRule()
        z.update(OB, 0)
        z.onTapped("primera", 1, z.episode); z.onResult("primera", z.episode, true, false)
        assertEquals("tras_acierto", z.decide(1).role); assertEquals(1, z.decide(1).dir)
        // Pérdida que corta una racha ganadora: manda el reanálisis, no hay inversa.
        val r = ZoneRule()
        r.update(OB, 0)
        r.onTapped("primera", 1, r.episode); r.onResult("primera", r.episode, false, brokeStreak = true)
        assertEquals("primera", r.decide(1).role)
        // Sin saldo de Olymp: no cuenta, la primera se puede repetir.
        val u = ZoneRule()
        u.update(OB, 0)
        u.onTapped("primera", 1, u.episode); u.onUnverified("primera", u.episode)
        assertEquals("primera", u.decide(1).role)
    }

    @Test fun cambioAlExtremoContrarioAbreEpisodioNuevo() {
        val z = ZoneRule()
        z.update(OB, 0)
        val ep = z.episode
        z.onTapped("primera", 1, ep); z.onResult("primera", ep, false, false)
        z.update(ZoneRule.Zone.SOBREVENTA, 10_000)
        assertEquals("primera", z.decide(-1).role)
        z.onResult("inversa", ep, true, false)                          // resultado de un episodio viejo: se ignora
        assertEquals(0, z.inverseWins)
    }

    @Test fun tipoDeCuenta() {
        val pkg = "com.olymptrade.app"
        assertEquals("demo", Rules.accountType(listOf(A11yText("Cuenta demo", 120, 300, pkg)), 1600))
        assertEquals("real", Rules.accountType(listOf(A11yText("Real account", 120, 300, pkg)), 1600))
        assertNull(Rules.accountType(listOf(A11yText("Ð 7,080.00", 120, 300, pkg)), 1600))
        assertNull(Rules.accountType(listOf(A11yText("Demo", 1400, 300, pkg)), 1600))   // abajo de la pantalla: no cuenta
        assertEquals("Asia Composite Index", Rules.cleanAssetName("Asia Composit.."))
    }
}
