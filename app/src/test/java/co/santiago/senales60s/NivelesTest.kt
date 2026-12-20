package co.santiago.senales60s

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NivelesTest {
    private fun ticks(): List<Pair<Long, Double>> = javaClass.classLoader!!.getResourceAsStream("niveles_ticks.csv")!!.bufferedReader().readLines()
        .mapNotNull { l -> val p = l.split(','); val t = p[0].toLongOrNull(); val x = p.getOrNull(1)?.toDoubleOrNull(); if (t != null && x != null) t to x else null }

    @Test fun nivelesBasicos() {
        val n = Niveles(); val t0 = 1_796_400_000_000L
        // bajada en escalera: el soporte debe bajar y los estados deben aparecer
        var x = 100.0
        for (i in 0 until 600) { x += if (i % 20 < 12) -0.02 else 0.015; n.tick(t0 + i * 1000L, x + (if (i % 3 == 0) 0.01 else 0.0)) }
        val f = n.ultFoto; assertTrue(f != null)
        assertTrue(f!!.sop <= f.res); assertTrue(f.atr > 0)
        assertTrue(n.aprendidas > 0)
        val a = n.evaluar("e1", t0 + 600_000L, x, -1, 60, 0.95)
        assertTrue(a.foto != null)
        // nada del futuro: la foto usa solo velas cerradas
        assertTrue(a.foto!!.t >= f.t)
    }

    /** Genera la semilla con el historial real (1-nov → 4-dic) y la valida con la mitad que no vio. */
    @Test fun generarSemillaYValidarConLaOtraMitad() {
        val tk = ticks(); if (tk.size < 10_000) return
        val mitad = tk.size / 2
        val a = Niveles(); for ((t, x) in tk.subList(0, mitad)) a.tick(t, x)
        // en la segunda mitad: cada vela, la situación con lo aprendido en la primera; ¿la dirección frenada pierde de verdad?
        val b = Niveles(); b.fromJson(a.toJson(), conResumen = false)
        val prueba = Niveles()
        var frenos = 0; var frenosGanan = 0; var favor = 0; var favorGana = 0; var ultVela = 0L
        val pend = ArrayDeque<Triple<Long, Double, Int>>()   // t, x, dir que el motor frenaría
        val pendF = ArrayDeque<Triple<Long, Double, Int>>()
        for ((t, x) in tk.subList(mitad, tk.size)) {
            prueba.tick(t, x)
            while (pend.isNotEmpty() && t - pend.first().first >= 60_000L) { val (t0, x0, d) = pend.removeFirst(); if (t - t0 <= 64_000L && x != x0) { frenos++; if ((x - x0) * d > 0) frenosGanan++ } }
            while (pendF.isNotEmpty() && t - pendF.first().first >= 60_000L) { val (t0, x0, d) = pendF.removeFirst(); if (t - t0 <= 64_000L && x != x0) { favor++; if ((x - x0) * d > 0) favorGana++ } }
            val v = t / 60_000L; if (v == ultVela) continue; ultVela = v   // una muestra por minuto (independientes)
            val f = prueba.foto(t, x) ?: continue
            for (d in intArrayOf(1, -1)) { val (p, n) = b.prob(f, d, 60); if (n < Niveles.N_MIN) continue
                val z = 1.96; val den = 1 + z * z / n; val c = p + z * z / (2 * n); val s = z * Math.sqrt(p * (1 - p) / n + z * z / (4.0 * n * n))
                if ((c + s) / den < 0.50) pend.addLast(Triple(t, x, d)); if ((c - s) / den > 1 / 1.95) pendF.addLast(Triple(t, x, d)) }
        }
        println(String.format("NIVELES mitad 2 (no vista): direcciones que el motor frenaría: %d, habrían ganado %.1f %% · 'a favor': %d, ganan %.1f %%",
            frenos, if (frenos > 0) 100.0 * frenosGanan / frenos else 0.0, favor, if (favor > 0) 100.0 * favorGana / favor else 0.0))
        // semilla final con TODO el historial
        val full = Niveles(); for ((t, x) in tk) full.tick(t, x)
        println("NIVELES semilla: aprendidas ${full.aprendidas}, situaciones ${full.tabla.size}, con ≥${Niveles.N_MIN}: ${full.tabla.count { it.value.n[1] >= Niveles.N_MIN }}")
        println(full.informe())
        val out = File("src/main/assets/niveles_semilla.json"); if (out.parentFile?.exists() == true) out.writeText(full.toJson().toString())
    }
}

class InversionTest {
    @Test fun inviertesoloConEvidenciaClara() {
        val n = Niveles(); val t0 = 1_796_400_000_000L; var x = 100.0
        for (i in 0 until 600) { x += if (i % 20 < 12) -0.02 else 0.015; n.tick(t0 + i * 1000L, x) }
        val t = t0 + 599_000L
        org.junit.Assert.assertNull(n.invertir(t, 1, 60, 0.95))                 // sin historia: nunca invierte
        for (k in listOf("a favor|largo", "contra|largo", "lateral|largo")) n.relHist[k] = ArrayDeque(List(50) { it < 25 })
        org.junit.Assert.assertNull(n.invertir(t, 1, 60, 0.95))                 // 50 %: no invierte
        for (k in listOf("a favor|largo", "contra|largo", "lateral|largo")) n.relHist[k] = ArrayDeque(List(60) { it < 15 })
        org.junit.Assert.assertNotNull(n.invertir(t, 1, 60, 0.95))              // 25 %: al revés ≈ 75 % → invierte
        n.activo = false; org.junit.Assert.assertNull(n.invertir(t, 1, 60, 0.95))
    }
}

class LeccionTest {
    @Test fun leccionSeSuspendeSolaSiPierde() {
        val d = Decisor(Escaner(), Vida(), Compuerta(Vida(), Ciclo()), Ciclo(), Cerebro(), Auditor())
        d.resultadoReal("a", 1000L, 1, false, 0.85)
        org.junit.Assert.assertEquals(1, d.ultPerdDir)
        d.resultadoReal("b", 2000L, 1, true, 0.85); org.junit.Assert.assertEquals(0, d.ultPerdDir)   // ganó en esa dirección: se olvida la lección
        d.leccionDe(org.json.JSONObject().put("n", 19).put("g", 5).put("s", false).put("u", "0000000000000011111"))
        assertTrue(d.leccionActiva)
    }
}
