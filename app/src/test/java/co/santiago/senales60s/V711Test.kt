package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

class V711Test {
    private val T0 = 1_800_000_000_000L

    /** Alimenta el motor con velas dadas (o, h, l, c) para que sus indicadores queden al día. */
    private fun velas(lista: List<DoubleArray>): Pair<MotorV7, List<MotorV7.Vela>> {
        val m = MotorV7()
        val vs = lista.mapIndexed { i, a -> MotorV7.Vela(T0 + i * 10_000L, a[0], a[1], a[2], a[3]) }
        for (v in vs) m.ind.up(v.o, v.h, v.l, v.c)
        return m to vs
    }

    @Test fun agotamientoA2Sigma() {
        val l = ArrayList<DoubleArray>(); var x = 100.0; val r = java.util.Random(3)
        repeat(110) { val o = x; x += r.nextGaussian() * 0.05; l.add(doubleArrayOf(o, maxOf(o, x) + 0.02, minOf(o, x) - 0.02, x)) }
        repeat(8) { val o = x; x += 0.25; l.add(doubleArrayOf(o, x + 0.02, o - 0.02, x)) }          // subida fuerte: estira > 2σ
        val o = x; l.add(doubleArrayOf(o, o + 0.01, o - 0.08, o - 0.06))                            // vela roja chica sin máximo nuevo
        val (m, vs) = velas(l)
        val c = m.jugadasVideos(vs)
        assertTrue(c.joinToString { it.s }, c.any { (it.s == "agot2s" || it.s == "agot2s_osc") && it.dir == -1 })
        assertTrue(m.bandaZ >= 2)
    }

    @Test fun barridoYRompe() {
        val l = ArrayList<DoubleArray>(); var x = 100.0
        repeat(50) { i -> val o = x; x += if (i % 2 == 0) 0.03 else -0.03; l.add(doubleArrayOf(o, maxOf(o, x) + 0.02, minOf(o, x) - 0.02, x)) }
        l.add(doubleArrayOf(x, x + 0.01, x - 0.30, x - 0.02))       // barre el mínimo de 10 velas
        l.add(doubleArrayOf(x - 0.02, x + 0.02, x - 0.05, x))
        l.add(doubleArrayOf(x, x + 0.25, x - 0.01, x + 0.22))        // verde que cierra sobre el máximo de las 4 anteriores
        val (m, vs) = velas(l)
        assertTrue(m.jugadasVideos(vs).any { it.s == "barrido" && it.dir == 1 })
    }

    @Test fun dosPromediosYMedia20() {
        val l = ArrayList<DoubleArray>(); var x = 100.0
        repeat(220) { val o = x; x += 0.02; l.add(doubleArrayOf(o, x + 0.01, o - 0.01, x)) }    // tendencia alcista larga
        val (m, vs) = velas(l)
        assertTrue(m.jugadasVideos(vs).any { it.s == "dos_prom" && it.dir == 1 })
        // retroceso que toca la media 20, vela roja y luego verde que cierra sobre la media 20
        val l2 = ArrayList(l); val s20 = l.takeLast(20).map { it[3] }.average()
        l2.add(doubleArrayOf(x, x + 0.01, s20 + 0.01, s20 + 0.05))
        l2.add(doubleArrayOf(s20 + 0.05, s20 + 0.15, s20 - 0.02, s20 + 0.14))
        val (m2, vs2) = velas(l2)
        assertTrue(m2.jugadasVideos(vs2).joinToString { it.s }, m2.jugadasVideos(vs2).any { it.s == "media20" && it.dir == 1 })
    }

    @Test fun pilotoRespetaPermanenciaYPrefiereLoMejor() {
        val p = PilotoTemporalidad(); val r = java.util.Random(1)
        p.observarPantalla(10, 30, T0)
        // historia: 10s/30s va 45 %, 30s/120s va 58 %
        repeat(80) { p.registrarReal(10, 30, r.nextDouble() < 0.45) }
        repeat(80) { p.registrarReal(30, 120, r.nextDouble() < 0.58) }
        // las demás, medidas y normales (50 %): así se ve si elige la mejor y no solo explora las que no conoce
        for (c in listOf(10 to 60, 15 to 60, 30 to 60, 60 to 120, 60 to 180)) repeat(60) { p.registrarReal(c.first, c.second, it % 2 == 0) }
        repeat(60) { p.registrarReal(30, 120, r.nextDouble() < 0.6) }
        assertNull("antes de 5 min no cambia ni siendo mala", p.decidir(T0 + 4 * 60_000L, 0.92, false, r))
        val q0 = PilotoTemporalidad(); q0.observarPantalla(30, 120, T0); repeat(30) { q0.registrarReal(30, 120, it % 2 == 0) }
        assertNull("si va normal, antes de 20 min no cambia", q0.decidir(T0 + 10 * 60_000L, 0.92, false, r))
        // a los 21 min con ≥ 15 operaciones propias: cambia, y casi siempre a 30s/120s
        val cuenta = HashMap<String, Int>()
        repeat(300) { val q = PilotoTemporalidad(); q.fromJson(p.toJson()); q.observarPantalla(10, 30, T0); repeat(15) { q.registrarReal(10, 30, false) }
            q.decidir(T0 + 21 * 60_000L, 0.92, false, java.util.Random(it.toLong()))?.let { c -> cuenta.merge(c.clave(), 1, Int::plus) } }
        val top = cuenta.maxByOrNull { it.value }!!.key
        assertEquals("la más elegida debe ser 30s/120s: $cuenta", "30/120", top)
        assertFalse("nunca vuelve a 10s/30s: $cuenta", cuenta.containsKey("10/30"))
    }

    @Test fun pilotoExploraLoQueNoConoce() {
        val p = PilotoTemporalidad(); p.observarPantalla(10, 30, T0); repeat(30) { p.registrarReal(10, 30, it % 2 == 0) }
        val vistas = HashSet<String>()
        repeat(100) { val q = PilotoTemporalidad(); q.fromJson(p.toJson()); q.observarPantalla(10, 30, T0); repeat(15) { q.registrarReal(10, 30, it % 2 == 0) }
            q.decidir(T0 + 61 * 60_000L, 0.92, false, java.util.Random(it.toLong()))?.let { vistas.add(it.clave()) } }
        assertTrue("prueba varias temporalidades: $vistas", vistas.size >= 4)
    }

    @Test fun pilotoUrgenteYMapeo() {
        val p = PilotoTemporalidad(); p.observarPantalla(10, 60, T0)
        assertEquals(PilotoTemporalidad.Conf(10, 30), p.brazo(10, 26))     // 26 s cuenta como 30 s
        assertNull(p.brazo(10, 300))                                        // 5 min no es un brazo
        // pausa del supervisor: a los 6 min ya puede cambiar y nunca a la misma combinación
        val c = p.decidir(T0 + 6 * 60_000L, 0.92, true, java.util.Random(2))
        assertNotNull(c); assertNotEquals(PilotoTemporalidad.Conf(10, 60), c)
        // cambio manual del usuario: reinicia la permanencia
        p.observarPantalla(30, 60, T0 + 7 * 60_000L)
        assertNull(p.decidir(T0 + 8 * 60_000L, 0.92, false, java.util.Random(3)))
    }

    @Test fun leeEtiquetasDeOlymp() {
        val f = AccionesOlymp.Companion::segs
        assertEquals(25, f("25s")); assertEquals(30, f("30 seg")); assertEquals(60, f("1 m")); assertEquals(60, f("1m"))
        assertEquals(120, f("2 min.")); assertEquals(60, f("01:00")); assertEquals(20, f("20s")); assertNull(f("Finalizar"))
    }

    @Test fun experienciaRealPasaAOtroVencimiento() {
        val mem = MemoriaV7()
        repeat(23) { mem.registrar(MemoriaV7.Fuente.REAL, "Compound Index", "barrido", "rango", 10, 30, true, 1.0, T0) }
        repeat(14) { mem.registrar(MemoriaV7.Fuente.REAL, "Compound Index", "barrido", "rango", 10, 30, false, 1.0, T0) }
        val (w60, l60) = mem.realTransferido("Compound Index", "barrido", "rango", 10, 60)
        val c = mem.real[MemoriaV7.clave("Compound Index", "barrido", "rango", 10, 30)]!!
        assertEquals(c.w * 0.5, w60, 1e-9); assertEquals(c.l * 0.5, l60, 1e-9)       // misma vela, otro vencimiento: ½
        val (w30v, _) = mem.realTransferido("Compound Index", "barrido", "rango", 30, 60)
        assertEquals(c.w * 0.25, w30v, 1e-9)                                         // otra vela: ¼
        assertTrue(w60 > l60)
        assertEquals(0.0, mem.realTransferido("Compound Index", "barrido", "rango", 10, 30).first, 1e-9)   // la celda exacta no se duplica
        assertEquals(0.0, mem.realTransferido("Compound Index", "barrido", "transicion", 10, 60).first, 1e-9) // otro régimen no
    }
}
