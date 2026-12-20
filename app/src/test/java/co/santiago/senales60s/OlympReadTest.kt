package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v9.6: lecturas directas de Olymp por accesibilidad y estados de payout/activo. */
class OlympReadTest {
    private val H = 1600
    private val pkg = "com.olymptrade.app"

    // Textos como los que registró la v9.5 en olymp_txt (posiciones según la captura de 720×1600).
    private fun screen(payout: String = "95%", asset: String = "Compound Index", dur: String = "5s") = listOf(
        A11yText("Ð 7,080.00", 123, 312, pkg),
        A11yText("Fixed Time", 204, 56, pkg),
        A11yText("InZone", 204, 310, pkg),
        A11yText(asset, 300, 124, pkg),
        A11yText(payout, 300, 394, pkg),
        A11yText(dur, 300, 646, pkg),
        A11yText("7487.2000", 372, 573, pkg),
        A11yText("Compound Index · 95%", 1146, 128, pkg),   // lista de operaciones abajo: se ignora
        A11yText("1m", 1145, 560, pkg)
    )

    @Test fun leeDuracionPayoutYActivo() {
        val t = Rules.parseOlympTop(screen(), H)
        assertEquals(5, t.duration)
        assertEquals(95, t.payout)
        assertEquals("Compound Index", t.asset)
    }

    @Test fun activoEnLaMismaLineaQueElPayout() {
        val items = listOf(A11yText("Compound Index • 85%", 300, 124, pkg), A11yText("5s", 300, 646, pkg))
        val t = Rules.parseOlympTop(items, H)
        assertEquals(85, t.payout)
        assertEquals("Compound Index", t.asset)
        assertEquals(5, t.duration)
    }

    @Test fun ignoraTextosDeAbajoYDeOtrasApps() {
        val bottomOnly = listOf(A11yText("1m", 1145, 560, pkg), A11yText("Compound Index · 95%", 1146, 128, pkg))
        assertEquals(OlympTop(null, null, null), Rules.parseOlympTop(bottomOnly, H))
        val other = listOf(A11yText("5s", 300, 646, "com.otra.app"))
        assertNull(Rules.parseOlympTop(other, H).duration)
    }

    @Test fun nombresQueNoSonActivo() {
        assertNull(Rules.cleanAssetName("Fixed Time"))
        assertNull(Rules.cleanAssetName("InZone"))
        assertNull(Rules.cleanAssetName("Operación"))
        assertNull(Rules.cleanAssetName("7487.2000"))
        assertEquals("EUR/USD", Rules.cleanAssetName("EUR/USD • 82%"))
        assertEquals("Compound Index", Rules.cleanAssetName("Compound Index• 85%"))
    }

    @Test fun payoutDeLaOperacion() {
        val dump = listOf("1", "13", "Ð 5;023.00", "85%", "5s", "01:00", "Ð 2;000.00", "+Ð 1;700.00", "7;503.6047")
        assertEquals(85, Rules.tradePayout(dump))
        val losing = listOf("Ð 1;000.00", "–Ð 1;000.00")
        assertNull(Rules.tradePayout(losing))   // perdiendo no muestra la ganancia: no se inventa
    }

    @Test fun estadosDelPayout() {
        val s = PayoutState()
        assertEquals(DataState.DESCONOCIDO, s.status(null, 85.0).state)
        assertEquals(DataState.ESTIMADO, s.status(93, 85.0).state)
        s.onA11y(95)
        assertEquals(DataState.ESTIMADO, s.status(93, 85.0).state) // una sola lectura directa no confirma
        s.onA11y(95)
        assertEquals(DataState.CONFIRMADO, s.status(95, 85.0).state)
        assertEquals(95.0, s.status(null, 85.0).value, 0.0)
        s.status(93, 85.0); s.status(93, 85.0)
        assertEquals(DataState.CONTRADICTORIO, s.status(93, 85.0).state)
    }

    @Test fun estadosDelActivo() {
        val a = AssetState()
        assertEquals(DataState.DESCONOCIDO, a.status(null, "").state)
        assertEquals(DataState.MANUAL, a.status(null, "Compound Index").state)
        assertEquals(DataState.ESTIMADO, a.status("Compound Index", "").state)
        a.onA11y("Compound Index"); a.onA11y("Compound Index")
        assertEquals(DataState.CONFIRMADO, a.status(null, "").state)
        assertEquals(DataState.CONFIRMADO, a.status(null, "compound index").state)
        assertEquals(DataState.CONTRADICTORIO, a.status(null, "EUR/USD").state)
    }

    @Test fun duracionPorAccesibilidadConfirmaYDetectaCambio() {
        val d = CandleDuration(configured = 15, remembered = 0)
        d.onA11y(5)
        assertTrue(d.evaluate().state != DurState.CONFIRMADA || d.evaluate().source != "accesibilidad")
        d.onA11y(5)
        val s = d.evaluate()
        assertEquals(DurState.CONFIRMADA, s.state)
        assertEquals(5, s.active)
        assertEquals("accesibilidad", s.source)
        assertEquals(5, s.toRemember)
        // Lectura OCR ruidosa no cambia lo leído directo de Olymp.
        d.onOcr(15); d.onOcr(15); d.onOcr(15)
        assertEquals(5, d.evaluate().active)
        // Cambio real en Olymp (dos lecturas directas).
        d.onA11y(15); d.onA11y(15)
        assertEquals(15, d.evaluate().active)
    }

    @Test fun calibradorAplanaYEsperanza() {
        val p = Calibrator.pUp(0.80)
        assertTrue("calibrada cerca de 50 %: $p", p in 0.45..0.60)
        assertEquals(Calibrator.pUp(0.30), 1 - Calibrator.pUp(0.70), 1e-9)   // v9.10: simétrico
        assertEquals(0.0, Calibrator.ev(1 / 1.95, 95.0), 1e-9)   // en el punto de equilibrio la esperanza es 0
        assertTrue(Calibrator.ev(0.52, 85.0) < 0)
    }

    @Test fun cusumNoSaltaConRachaCortaYSiConDeterioro() {
        val c = Cusum()
        repeat(4) { assertTrue(!c.add(false)) }            // 4 pérdidas seguidas: no es alarma
        val d = Cusum()
        var alarm = false
        val rnd = java.util.Random(1)
        repeat(300) { if (d.add(rnd.nextDouble() < 0.40)) alarm = true }   // acierto 40 % sostenido
        assertTrue(alarm)
    }

    // ---------- v9.7
    @Test fun vencimientoDelPanel() {
        val panel = screen() + listOf(A11yText("Ð 2,000", 1145, 130, pkg), A11yText("30s", 1145, 500, pkg))
        assertEquals(30, Rules.parseOlympTop(panel.filter { it.text != "1m" }, H).expiry)
        assertEquals(60, Rules.parseExpiry(listOf(A11yText("1m", 1145, 500, pkg)), H))
        assertNull(Rules.parseExpiry(listOf(A11yText("5s", 300, 646, pkg)), H))   // la duración de vela de arriba no es el vencimiento
        assertEquals(30, Rules.tradeExpiryFromDump(listOf("13", "95%", "00:30", "Ð 2;000.00")))
        assertEquals(60, Rules.tradeExpiryFromDump(listOf("95%", "00:59")))
        assertEquals(60, Rules.tradeExpiryFromDump(listOf("01:00")))
    }

    @Test fun payoutDeLaOperacionCuandoLaBarraDiceCero() {
        val items = listOf(A11yText("Compound Index • 0%", 300, 124, pkg), A11yText("5s", 300, 646, pkg))
        val t = Rules.parseOlympTop(items, H)
        assertNull(t.payout)
        assertTrue(t.payoutZero)
        val s = PayoutState()
        s.onA11y(t.payout); s.zeroShown = t.payoutZero
        assertEquals(DataState.DESCONOCIDO, s.status(null, 85.0).state)
        s.onTrade(95)
        val st = s.status(null, 85.0)
        assertEquals(DataState.CONFIRMADO, st.state)
        assertEquals(95.0, st.value, 0.0)
        assertEquals("operación", st.source)
    }

    // ---------- v9.8
    @Test fun payoutAlternativoCuandoLaBarraDiceCero() {
        val items = listOf(A11yText("Compound Index • 0%", 300, 124, pkg), A11yText("5s", 300, 646, pkg), A11yText("95%", 1146, 400, pkg))
        val t = Rules.parseOlympTop(items, H)
        assertNull(t.payout)
        assertEquals(95, t.payoutAlt)
        val s = PayoutState()
        s.onAlt(t.payoutAlt)
        assertEquals(DataState.DESCONOCIDO, s.status(null, 85.0).state)   // una lectura no basta
        s.onAlt(t.payoutAlt)
        val st = s.status(null, 85.0)
        assertEquals(DataState.ESTIMADO, st.state)
        assertEquals(95.0, st.value, 0.0)
        val r = PayoutState().also { it.remembered = 93 }
        assertEquals(93.0, r.status(null, 85.0).value, 0.0)
    }

    @Test fun guardiaCusumNoSaltaConRuidoNormal() {
        // 1 h de muestras (240) con acierto 51 %: la guardia nueva casi nunca debe saltar.
        var alarms = 0
        val rnd = java.util.Random(5)
        repeat(200) {
            val c = Cusum(0.51, 5.0, 0.11)
            var a = false
            repeat(240) { if (c.add(rnd.nextDouble() < 0.51)) a = true }
            if (a) alarms++
        }
        assertTrue("falsas alarmas: $alarms de 200", alarms <= 30)
    }
}
