package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NombreActivoTest {
    @Test fun nombresCortadosSonElMismoActivo() {
        NombreActivo.reiniciar()
        // secuencia real del 4-dic: el OCR alternaba cada minuto
        val lecturas = listOf("Compound Index", "Compound I", "Compound", "Compound I", "Compound", "Compound Index", "Compound I")
        var actual = ""
        val claves = lecturas.map { actual = NombreActivo.canon(it, actual); actual }
        assertTrue(claves.all { it == "Compound Index" })
    }
    @Test fun empiezaCortadoYLuegoSeCompleta() {
        NombreActivo.reiniciar()
        var a = NombreActivo.canon("Compound I", "")
        assertEquals("Compound I", a)
        a = NombreActivo.canon("Compound Index", a); assertEquals("Compound Index", a)
        a = NombreActivo.canon("Compound", a); assertEquals("Compound Index", a)
        a = NombreActivo.canon("Compound I", a); assertEquals("Compound Index", a)
    }
    @Test fun activosDistintosNoSeMezclan() {
        NombreActivo.reiniciar()
        NombreActivo.canon("Compound Index"); NombreActivo.canon("Asia Composite Index")
        assertEquals("Asia Composite Index", NombreActivo.canon("Asia Composite", "Compound Index"))
        assertEquals("EUR/USD", NombreActivo.canon("EUR/USD", "Compound Index"))
        assertTrue(!NombreActivo.mismo("EUR/USD", "EUR/JPY"))
    }
}

class ContextoRapidoTest {
    @Test fun conDieciseisVelasDePantallaYaHayContexto() {
        val v = Vida(); v.setActivo("Compound Index")
        val t0 = 1_796_400_000_000L
        val velas = (0 until 17).map { i -> val c = 100.0 + kotlin.math.sin(i / 3.0) * 0.3; doubleArrayOf(c + 0.1, c - 0.1, c) }
        v.sembrar(t0, velas); v.tick(t0 + 1000, 100.05)
        org.junit.Assert.assertNotNull(v.ctxActual)
    }
}

class TechoFlexibleTest {
    @Test fun seSuspendeSoloConBajoAcierto() {
        val c = Compuerta(Vida(), Ciclo())
        // sin ids registrados no cuenta
        org.junit.Assert.assertNull(c.flexResultado("x", true)); assertEquals(0, c.flexN)
        c.flexFromJson(org.json.JSONObject().put("n", 11).put("g", 5).put("s", false))
        assertEquals(11, c.flexN); assertTrue(!c.flexSuspendido)
        c.flexReiniciar(); assertEquals(0, c.flexN)
    }
}
