package co.santiago.senales60s

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EscanerTest {
    /** Mercado que siempre rebota del techo y del piso de un rango: la lectura "rebote" debe aprender que acierta. */
    @Test fun aprendeQueElReboteFunciona() {
        val e = Escaner()
        var t = 1_000_000L
        var ultima: Escaner.Senal? = null
        for (i in 0 until 20_000) {   // ~1 lectura cada 200 ms durante 66 min
            t += 200L
            val fase = (t / 1000L) % 240L            // ciclo de 4 min: sube 2 min y baja 2 min
            val x = 100.0 + (if (fase < 120) fase else 240 - fase) * 0.01 + Math.sin(i * 0.7) * 0.003
            ultima = e.tick(t, x, "Compound Index", 15, 30, 0.95) ?: ultima
        }
        assertNotNull(ultima)
        val (p, n) = e.estimar("rebote", 120)
        assertTrue("debe haber medido rebotes (n=$n)", n > 10)
        assertTrue("el rebote a 120 s debe acertar más de la mitad (p=$p)", p > 0.5)
        assertTrue(e.informe().contains("Rebote en extremo"))
    }

    @Test fun sinVelasSuficientesNoHaySenal() {
        val e = Escaner()
        var t = 0L; var s: Escaner.Senal? = null
        for (i in 0 until 50) { t += 1000L; s = e.tick(t, 100.0 + i * 0.01, "A", 15, 30, 0.95) ?: s }
        assertTrue(s == null || s.dir == 0)
    }

    @Test fun juezDescuentaCuandoOlympPagaMenos() {
        val e = Escaner()
        repeat(30) { e.resultadoReal(0.60, it % 2 == 0) }   // esperaba 60 %, ganó 50 %
        assertTrue(e.descuento() > 0.02)
        assertEquals(0.0, Escaner().descuento(), 1e-9)
    }
}

class EscanerSembrarTest {
    @Test fun arrancaConLasVelasDelGrafico() {
        val e = Escaner()
        var t = 1_000_000L
        e.tick(t, 100.0, "Compound Index", 15, 30, 0.95)
        val pantalla = (0 until 40).map { i -> val c = 100.0 + Math.sin(i / 3.0) * 0.5; Escaner.Vela(0L, c - 0.05, c + 0.1, c - 0.1, c) }
        e.sembrar(t, "Compound Index", 15, pantalla)
        assertTrue(e.velasListas() >= Escaner.MIN_VELAS)
        assertTrue(e.medidasHistoricas > 0)
        t += 200L
        val s = e.tick(t, 100.1, "Compound Index", 15, 30, 0.95)
        assertNotNull(s)
    }
}

class AnalisisVisualTest {
    private fun v(o: Double, h: Double, l: Double, c: Double) = Escaner.Vela(0L, o, h, l, c)

    @Test fun detectaTendenciaBajistaYMartilloEnSoporte() {
        val velas = ArrayList<Escaner.Vela>()
        var p = 100.0
        for (i in 0 until 30) {   // bajada en escalera con rebotes pequeños
            val baja = i % 3 != 2
            val o = p; val c = if (baja) p - 0.3 else p + 0.12
            velas.add(v(o, maxOf(o, c) + 0.05, minOf(o, c) - 0.05, c)); p = c
        }
        val piso = velas.minOf { it.l }
        // martillo: cuerpo chico arriba, mecha larga abajo hasta el piso
        velas.add(v(p, p + 0.03, piso - 0.02, p + 0.02))
        val r = AnalisisVisual.analizar(velas, p + 0.02)!!
        assertEquals(-1, r.tendencia)
        assertEquals("MARTILLO", r.velas.last().patron)
        assertTrue(r.giro.contains("soporte"))
        assertTrue(r.recAbajo >= 0.0)
    }

    @Test fun clasificaTamanos() {
        val velas = (0 until 25).map { v(100.0, 100.3, 99.7, 100.2) }.toMutableList()
        velas.add(v(100.0, 101.2, 99.9, 101.1))
        val r = AnalisisVisual.analizar(velas, 101.1)!!
        assertEquals("GRANDE", r.velas.last().tam)
    }
}
