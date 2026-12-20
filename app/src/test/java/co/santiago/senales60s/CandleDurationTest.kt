package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandleDurationTest {

    /** Simula un gráfico con velas de `realSec` segundos visto cada `frameMs` ms, durante `secs` segundos. */
    private fun feedChart(d: CandleDuration, realSec: Int, secs: Int, frameMs: Long = 1000L, startT: Long = 1_000_000L) {
        var t = startT
        val end = startT + secs * 1000L
        while (t <= end) {
            val idx = ((t - startT) / (realSec * 1000L)).toInt()
            // Apertura de la vela idx: patrón que cambia siempre (sin velas planas).
            val lastOpen = 100.0 + (idx % 7) * 0.5 + idx * 0.01
            val prevIdx = idx - 1
            val prevOpen = 100.0 + (prevIdx % 7) * 0.5 + prevIdx * 0.01
            d.clock.feed(t, lastOpen, prevOpen, 0.05)
            t += frameMs
        }
    }

    @Test fun duracionDesconocidaSinNingunaEvidencia() {
        val d = CandleDuration(configured = 5, remembered = 0)
        val s = d.evaluate()
        assertEquals(DurState.DESCONOCIDA, s.state)
        assertEquals(5, s.active)
        assertFalse(s.ok)
    }

    @Test fun duracionRecordadaQuedaComoConfiguradaNoConfirmada() {
        val d = CandleDuration(configured = 5, remembered = 5)
        val s = d.evaluate()
        assertEquals(DurState.CONFIGURADA, s.state)
        assertFalse(s.ok)
    }

    @Test fun lecturaFallidaNoCambiaNada() {
        val d = CandleDuration(configured = 5, remembered = 0)
        d.onOcr(null); d.onOcr(null); d.onOcr(null)
        assertEquals(DurState.DESCONOCIDA, d.evaluate().state)
    }

    @Test fun dosLecturasIgualesDePantallaConfirman() {
        val d = CandleDuration(configured = 15, remembered = 0)
        d.onOcr(5)
        assertEquals(DurState.CONFIGURADA, d.evaluate().state)
        d.onOcr(5)
        val s = d.evaluate()
        assertEquals(DurState.CONFIRMADA, s.state)
        assertEquals(5, s.active)
        assertEquals("pantalla", s.source)
        assertEquals(5, s.toRemember)
    }

    @Test fun unaLecturaIgualALaRecordadaConfirma() {
        val d = CandleDuration(configured = 5, remembered = 5)
        d.onOcr(5)
        assertEquals(DurState.CONFIRMADA, d.evaluate().state)
    }

    @Test fun cadenciaConsistenteConfirmaSinOcr() {
        val d = CandleDuration(configured = 5, remembered = 0)
        feedChart(d, realSec = 5, secs = 80)
        val s = d.evaluate()
        assertEquals(DurState.CONFIRMADA, s.state)
        assertEquals("cadencia", s.source)
        assertEquals(0, s.toRemember) // la cadencia sola no se recuerda como lectura de pantalla
    }

    @Test fun respaldoDe15ConVelasDe5EsContradictorio() {
        // El caso que dañó la sesión de la v9.4: gráfico de 5 s, respaldo de 15 s, OCR sin leer.
        val d = CandleDuration(configured = 15, remembered = 0)
        feedChart(d, realSec = 5, secs = 80)
        val s = d.evaluate()
        assertEquals(DurState.CONTRADICTORIA, s.state)
        assertFalse(s.ok)
    }

    @Test fun declarado5ConVelasDe15EsContradictorio() {
        val d = CandleDuration(configured = 5, remembered = 0)
        feedChart(d, realSec = 15, secs = 240)
        assertEquals(DurState.CONTRADICTORIA, d.evaluate().state)
    }

    @Test fun cambioRealExigeTresLecturasYMientrasTantoEsContradictorio() {
        val d = CandleDuration(configured = 5, remembered = 5)
        d.onOcr(5)
        assertEquals(DurState.CONFIRMADA, d.evaluate().state)
        d.onOcr(15)
        assertEquals(DurState.CONTRADICTORIA, d.evaluate().state)
        assertEquals(5, d.evaluate().active)
        d.onOcr(15)
        assertEquals(DurState.CONTRADICTORIA, d.evaluate().state)
        d.onOcr(15)
        val s = d.evaluate()
        assertEquals(DurState.CONFIRMADA, s.state)
        assertEquals(15, s.active)
    }

    @Test fun ocrQueContradiceLaCadenciaNoConfirma() {
        val d = CandleDuration(configured = 5, remembered = 0)
        feedChart(d, realSec = 5, secs = 80) // queda confirmada 5 por cadencia
        d.onOcr(30); d.onOcr(30); d.onOcr(30)
        // La pantalla insiste en 30 pero las velas salen cada 5 s: no se cambia a ciegas.
        assertTrue(d.evaluate().state == DurState.CONTRADICTORIA || d.evaluate().active == 5)
    }

    @Test fun relojIgnoraSaltosDeVariasVelas() {
        val c = CandleClock()
        c.feed(0, 100.0, 99.0, 0.05)
        c.feed(5_000, 101.0, 100.0, 0.05)  // una vela nueva: evento (sin intervalo aún)
        c.feed(10_000, 102.0, 101.0, 0.05) // otra: intervalo 5 s
        c.feed(25_000, 105.0, 104.0, 0.05) // saltó varias velas: no se cuenta y reinicia
        c.feed(30_000, 106.0, 105.0, 0.05) // evento sin intervalo previo válido
        assertEquals(listOf(5.0), c.intervals())
    }

    /** Cuadros irregulares (0,8–2,2 s) y 25 % de velas nuevas detectadas 1–3 s tarde, como en un teléfono real. */
    private fun feedRealistic(d: CandleDuration, realSec: Int, secs: Int, seed: Long) {
        val rnd = java.util.Random(seed)
        val start = 5_000_000L
        val delays = HashMap<Int, Long>()
        var t = start
        while (t <= start + secs * 1000L) {
            val idx = ((t - start) / (realSec * 1000L)).toInt()
            val delay = delays.getOrPut(idx) { if (rnd.nextDouble() < 0.25) 1000L + rnd.nextInt(2000) else 0L }
            val sinceStart = (t - start) - idx * realSec * 1000L
            val vis = if (sinceStart < delay) idx - 1 else idx
            fun open(i: Int) = 100.0 + (i % 7) * 0.5 + i * 0.01 + rnd.nextGaussian() * 0.005
            d.clock.feed(t, open(vis), open(vis - 1), 0.05)
            t += 800L + rnd.nextInt(1400)
        }
    }

    @Test fun cadenciaRealistaConfirma5YDetecta15() {
        for (seed in 1L..20L) {
            val ok = CandleDuration(configured = 5, remembered = 0)
            feedRealistic(ok, 5, 120, seed)
            assertEquals("seed $seed", DurState.CONFIRMADA, ok.evaluate().state)
            val bad = CandleDuration(configured = 15, remembered = 0)
            feedRealistic(bad, 5, 120, seed)
            assertEquals("seed $seed", DurState.CONTRADICTORIA, bad.evaluate().state)
        }
    }

    // ---------- v9.5.1: lectura del "5s" de Olymp y confirmación del usuario
    @Test fun leeDuracionEnVariasFormas() {
        assertEquals(5, Rules.parseDuration(listOf("Compound Index • 85%", "5s"), 5))
        assertEquals(5, Rules.parseDuration(listOf("5 s"), 0))
        assertEquals(5, Rules.parseDuration(listOf("D5s"), 0))        // icono leído como letra pegada
        assertEquals(5, Rules.parseDuration(listOf("05s"), 0))        // icono leído como 0
        assertEquals(5, Rules.parseDuration(listOf("015s"), 5))       // ambiguo: vale la configurada
        assertEquals(null, Rules.parseDuration(listOf("015s"), 30))   // ambiguo sin preferencia: no inventa
        assertEquals(15, Rules.parseDuration(listOf("15s"), 5))       // limpio: se respeta aunque difiera
        assertEquals(60, Rules.parseDuration(listOf("1m"), 0))
        assertEquals(null, Rules.parseDuration(listOf("85%", "00:01", "Fixed Time", "Ð 7,023.00"), 5))
        assertEquals(null, Rules.parseDuration(listOf("7s"), 0))      // 7 s no existe en Olymp
    }

    @Test fun confirmacionDelUsuarioConfirmaPeroLaCadenciaManda() {
        val ok = CandleDuration(configured = 5, remembered = 0).also { it.userConfirmed = true }
        val s = ok.evaluate()
        assertEquals(DurState.CONFIRMADA, s.state)
        assertEquals("usuario", s.source)
        assertEquals(0, s.toRemember)
        // Si el gráfico en realidad está en 15 s, la cadencia lo contradice.
        val bad = CandleDuration(configured = 5, remembered = 0).also { it.userConfirmed = true }
        feedChart(bad, realSec = 15, secs = 240)
        assertEquals(DurState.CONTRADICTORIA, bad.evaluate().state)
        // Y si la pantalla insiste en otra duración, no se confirma la del usuario.
        val scr = CandleDuration(configured = 5, remembered = 0).also { it.userConfirmed = true }
        scr.onOcr(15); scr.onOcr(15)
        assertEquals(15, scr.evaluate().active)
    }
}
