package co.santiago.senales60s

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

/** V7: pruebas unitarias de los motores (memoria, migración, riesgo, calibración, selector, indicadores, pérdidas). */
class V7Test {

    @Test fun migracionV6Integridad() {
        val v6 = JSONObject()
            .put("impulso|tend_alcista|10|60", JSONObject().put("a", 40.0).put("b", 30.0).put("n", 50).put("w", 30))
            .put("ritmo|todos|10|30", JSONObject().put("a", 12.0).put("b", 18.0).put("n", 10).put("w", 2))
            .put("viejo|rango|medio|10|60", JSONObject().put("a", 1.0).put("b", 1.0))        // formato viejo de 5 partes: se descarta
            .put("ruptura|rango|x|60", JSONObject().put("a", 1.0).put("b", 1.0))             // vela inválida: se descarta
        val m = MemoriaV7()
        val r = m.migrarV6(v6.toString(), 1.0)
        assertEquals(2, r.migradas); assertEquals(2, r.descartadas)
        val c = m.sombra[MemoriaV7.clave("*", "impulso", "tend_alcista", 10, 60)]!!
        assertEquals(30.0, c.w, 1e-9); assertEquals(20.0, c.l, 1e-9)                     // a,b menos la base 10/10
        // ida y vuelta por JSON sin pérdida
        val m2 = MemoriaV7(); val (ok, malas) = m2.fromJson(JSONObject(m.toJson().toString()))
        assertEquals(m.tamano(), ok); assertEquals(0, malas)
        assertEquals(30.0, m2.sombra[MemoriaV7.clave("*", "impulso", "tend_alcista", 10, 60)]!!.w, 1e-6)
    }

    @Test fun memoriaPorActivoYTransferencia() {
        val m = MemoriaV7()
        // la general (otro activo) dice 60 %, el activo A no tiene datos → se transfiere con tope de 40
        repeat(300) { m.registrar(MemoriaV7.Fuente.SOMBRA, "Otro", "impulso", "rango", 10, 60, it % 10 < 6, 1.0, it.toLong()) }
        val eA = m.evaluar("A", "impulso", "rango", 10, 60, 0.9, 20.0)
        assertTrue(eA.transferida in 30.0..40.01); assertEquals(0.0, eA.propia, 1e-9)
        assertTrue(eA.p > 0.55)
        // el activo A muestra con evidencia lo contrario (30 %) → no se transfiere
        repeat(80) { m.registrar(MemoriaV7.Fuente.SOMBRA, "A", "impulso", "rango", 10, 60, it % 10 < 3, 1.0, it.toLong()) }
        val eA2 = m.evaluar("A", "impulso", "rango", 10, 60, 0.9, 20.0)
        assertEquals(0.0, eA2.transferida, 1e-9); assertTrue(eA2.p < 0.42)
        // las fuentes no se mezclan
        m.registrar(MemoriaV7.Fuente.REAL, "A", "impulso", "rango", 10, 60, true, 1.0, 1L)
        assertEquals(1.0, m.real[MemoriaV7.clave("A", "impulso", "rango", 10, 60)]!!.w, 1e-9)
        assertNull(m.sim[MemoriaV7.clave("A", "impulso", "rango", 10, 60)])
    }

    @Test fun riesgoNoSeSalta() {
        val r = RiesgoV7(); val t0 = 1_800_000_000_000L
        r.cfg.perdidaMaxDia = 3.0; r.cfg.separacionS = 0; r.cfg.velasTrasCambio = 0
        assertNull(r.bloqueo(t0, 0.9, "rango", 9))
        r.entrada(t0); assertNotNull(r.bloqueo(t0 + 1000, 0.9, "rango", 9))          // una abierta como máximo
        r.resultado(t0 + 60_000, false, 1.0, 0.9)
        r.entrada(t0 + 70_000); r.resultado(t0 + 130_000, false, 1.0, 0.9)
        r.entrada(t0 + 140_000); r.resultado(t0 + 200_000, false, 1.0, 0.9)
        val b = r.bloqueo(t0 + 201_000, 0.9, "rango", 9)
        assertTrue(b!!.contains("Límite diario"))                                      // −3 u
        assertNotNull(r.bloqueo(t0 + 10 * 3_600_000L, 0.9, "rango", 9))              // sigue parado ese día
        r.cfg.perdidaMaxDia = 10.0; assertNull(r.bloqueo(t0 + 10 * 3_600_000L, 0.9, "rango", 9))   // V7.5: subir el tope lo libera
        r.cfg.perdidaMaxDia = 3.0; r.reiniciarDia(); assertNull(r.bloqueo(t0 + 10 * 3_600_000L, 0.9, "rango", 9))  // Reiniciar lo libera
        assertTrue(r.bloqueo(t0, 0.75, "rango", 9) != null)
        val r2 = RiesgoV7(); r2.cfg.separacionS = 0
        assertTrue(r2.bloqueo(t0, 0.9, "caos", 9)!!.contains("Volatilidad"))
        assertTrue(r2.bloqueo(t0, 0.9, "rango", 0)!!.contains("régimen"))
    }

    @Test fun multiOperacionVariasAbiertas() {
        val r = RiesgoV7(); val t0 = 1_800_000_000_000L
        r.cfg.maxAbiertas = 3; r.cfg.separacionS = 5; r.cfg.velasTrasCambio = 0
        r.entrada(t0, 30); r.entrada(t0 + 10_000, 30)
        assertNull(r.bloqueo(t0 + 20_000, 0.9, "rango", 9))                           // 2 abiertas de 3: puede abrir otra
        r.entrada(t0 + 20_000, 30)
        assertTrue(r.bloqueo(t0 + 30_000, 0.9, "rango", 9)!!.contains("3 operaciones"))
        r.resultado(t0 + 32_000, true, 1.0, 0.9)                                        // cierra una → vuelve a poder
        assertNull(r.bloqueo(t0 + 33_000, 0.9, "rango", 9))
        assertEquals(3, r.ops)
    }

    @Test fun libroCuadraCadaOperacion() {
        // saldo 10.000 (las 2 de 500 ya descontadas); se abre otra de 500 en medio; vencen las 2 y ganan ambas
        val c = LibroMulti.cuadrar(10_000.0, 10_000.0 - 500 + 1_950.0, 500.0, listOf(LibroMulti.Pend(1, 500.0, 0.95), LibroMulti.Pend(2, 500.0, 0.95)), 5.0)
        assertEquals(mapOf(1L to 1, 2L to 1), c.resultados)
        // con b0 tomado DESPUÉS de abrir las dos: crédito 975 → una gana y otra pierde, pero no se sabe cuál → ambiguo
        val amb = LibroMulti.cuadrar(9_000.0, 9_975.0, 0.0, listOf(LibroMulti.Pend(1, 500.0, 0.95), LibroMulti.Pend(2, 500.0, 0.95)), 5.0)
        assertNull(amb.resultados); assertEquals(2, amb.combinaciones)
        // ambas ganan: única
        val g = LibroMulti.cuadrar(9_000.0, 10_950.0, 0.0, listOf(LibroMulti.Pend(1, 500.0, 0.95), LibroMulti.Pend(2, 500.0, 0.95)), 5.0)
        assertEquals(mapOf(1L to 1, 2L to 1), g.resultados)
        // montos o pagos distintos sí se distinguen
        val d = LibroMulti.cuadrar(9_000.0, 9_975.0, 0.0, listOf(LibroMulti.Pend(1, 500.0, 0.95), LibroMulti.Pend(2, 400.0, 0.90)), 5.0)
        assertEquals(mapOf(1L to 1, 2L to 0), d.resultados)
    }

    @Test fun canalMm20SoloAFavor() {
        val m = MotorV7(); m.setActivo("A", 0L); var x = 100.0; var t = 1_800_000_000_000L
        repeat(400) { x -= 0.02; t += 1000; m.tick(t, x + if (it % 2 == 0) 0.01 else -0.01, 10, 30, 0.9) }   // bajada sostenida
        val c = m.canal()!!
        assertTrue(c.first > c.second)
        assertEquals(-1, m.canalDir(x - 0.5))
        val d = m.ultima!!
        assertTrue(d.dir <= 0)                                                          // nunca compra debajo del canal
    }

    @Test fun calibracionCorrigeSobreconfianza() {
        val c = CalibradorV7()
        assertEquals(0.62, c.calibrar(0.62), 1e-9)                                     // sin datos no inventa
        repeat(400) { c.registrar(0.66, it % 2 == 0) }                                 // dijo 66 %, pasó 50 %
        assertTrue(c.calibrar(0.66) < 0.55)
        assertTrue(c.ece() > 0.1)
        assertTrue(c.brierMedio() > 0.24)
    }

    @Test fun selectorExigeEstabilidad() {
        val s = SelectorV7(); s.minOps = 100
        repeat(100) { s.registrar("bayes", it % 2 == 0, 0.9); s.registrar("logistico", it % 10 < 7, 0.9) }   // 70 % en 100: mínimo plausible ≈ 60 %
        assertNull(s.revisar(false)); assertEquals("bayes", s.campeon)                // en real: no cambia solo
        assertTrue(s.ultimoCambio.startsWith("LISTO PARA AUTORIZAR"))
        assertNotNull(s.revisar(true)); assertEquals("logistico", s.campeon)
        // una racha corta no cambia nada
        val s2 = SelectorV7(); s2.minOps = 100
        repeat(30) { s2.registrar("logistico", true, 0.9) }
        assertNull(s2.revisar(true))
    }

    @Test fun indicadoresNormalizados() {
        val ind = IndicadoresV7(); var x = 100.0; val r = java.util.Random(3)
        repeat(80) { val o = x; x += r.nextGaussian() * 0.1 + 0.02; ind.up(o, max(o, x) + 0.03, min(o, x) - 0.03, x) }
        val v = ind.vector(0.5, 0.3, 1.0)!!
        assertEquals(IndicadoresV7.N, v.size)
        assertTrue(v.all { it.isFinite() && abs(it) <= 3.0 })
        assertTrue(ind.rsi in 0.0..100.0); assertTrue(ind.rsi > 50)                    // serie con deriva al alza
    }

    @Test fun logisticoAprendeSenal() {
        val m = ModeloLogistico(2); val r = java.util.Random(1)
        repeat(4000) { val a = r.nextGaussian(); val y = if (r.nextDouble() < 1 / (1 + exp(-2 * a))) 1 else 0; m.aprender(doubleArrayOf(a, r.nextGaussian()), y, 1.0) }
        assertTrue(m.w[0] > 1.0); assertTrue(abs(m.w[1]) < 0.3)
        assertTrue(m.acierto() > 0.6)
    }

    @Test fun analisisDePerdidas() {
        val a = AnalisisPerdidas()
        // entró tarde (+0,5 ATR antes de la entrada), a 60 s perdió pero a 90–120 s habría ganado, el régimen cambió
        val op = AnalisisPerdidas.Op(1, "real", "A", "impulso", "tend_alcista", 1, 60, 0L, 100.0, 2_000L, 100.5, 1.0, 100.2)
        a.perdida(op)
        val precio = { t: Long -> when { t <= 2_000L -> 100.5; t < 62_000L -> 100.45; t < 92_000L -> 100.3; else -> 100.9 } }
        val inf = a.revisar(200_000L, precio, { t: Long -> if (t < 30_000L) "tend_alcista" else "rango" }, { _, h -> if (h == 120) 0.60 to 50.0 else 0.50 to 50.0 }, { null }, 0.526)
        assertEquals(1, inf.size)
        val c = inf[0].causas
        assertTrue("tarde" in c); assertTrue("temprano" in c); assertTrue("cambio" in c)
        assertFalse("sin_causa" in c)
        // sin datos suficientes no inventa causas
        val b = AnalisisPerdidas(); b.perdida(AnalisisPerdidas.Op(2, "sim", "A", "ritmo", "rango", -1, 30, 0L, 10.0, 1_500L, 10.0, 1.0, Double.NaN))
        val i2 = b.revisar(100_000L, { null }, { null }, null, { null }, 0.526)
        // sin evidencia de que otro vencimiento sea mejor, no culpa al vencimiento aunque a 2× hubiera ganado
        val c3 = AnalisisPerdidas(); c3.perdida(AnalisisPerdidas.Op(3, "real", "A", "ritmo", "rango", 1, 60, 0L, 100.0, 2_000L, 100.0, 1.0, Double.NaN))
        val i3 = c3.revisar(200_000L, { t: Long -> if (t < 62_000L) 99.9 else 100.5 }, { null }, { _, _ -> 0.52 to 100.0 }, { null }, 0.526)
        assertFalse("temprano" in i3[0].causas)
        assertEquals(listOf("sin_causa"), i2[0].causas)
    }

    @Test fun importaHistorialPropio() {
        val cab = History.HEADER
        val cols = cab.split(","); fun fila(vals: Map<String, String>) = cols.joinToString(",") { vals[it] ?: "" }
        val csv = StringBuilder(cab).append('\n')
        var t = 1_000L
        repeat(30) { csv.append(fila(mapOf("epoch_ms" to (t++).toString(), "tipo" to "dictamen", "resultado" to if (it < 18) "acierto" else "fallo", "tocada" to "si", "fuente_resultado" to "olymp",
            "activo" to "Compound Index", "vela_s" to "10", "vencimiento_operacion_s" to "30", "motor_usado" to "aprendizaje:v6:ritmo+exploracion", "escenario" to "v6:rango", "version" to "V6.6", "olymp_txt" to "\"a, b\""))).append('\n') }
        csv.append(fila(mapOf("epoch_ms" to (t++).toString(), "tipo" to "dictamen", "resultado" to "acierto", "tocada" to "si", "fuente_resultado" to "olymp", "activo" to "Compound Index", "vela_s" to "10", "motor_usado" to "reversa", "version" to "V6.0"))).append('\n')
        csv.append(fila(mapOf("epoch_ms" to (t++).toString(), "tipo" to "dictamen", "resultado" to "acierto", "tocada" to "si", "fuente_resultado" to "olymp", "activo" to "Compound Index", "vela_s" to "10", "motor_usado" to "v6:ritmo", "version" to "V7.1"))).append('\n')
        val m = MemoriaV7()
        val r = ImportadorHistorial.importar(csv.toString(), m, 0L)
        assertEquals(30, r.reales); assertEquals(2, r.omitidas)
        val c = m.real[MemoriaV7.clave("Compound Index", "ritmo", "todos", 10, 30)]!!
        assertTrue(c.tot > 27.0)                                                          // 30 con olvido suave (0,995 por resultado)
        // no importa dos veces
        val r2 = ImportadorHistorial.importar(csv.toString(), m, r.hasta)
        assertEquals(0, r2.reales)
    }

    @Test fun motorPersisteModelo() {
        val m = MotorV7(); var x = 100.0; var t = 1_800_000_000_000L; val r = java.util.Random(5)
        repeat(3000) { x += r.nextGaussian() * 0.05; t += 2000; m.tick(t, x, 10, 60, 0.9) }
        val js = m.modeloJson()
        val m2 = MotorV7(); val inf = m2.cargarModelo(js)
        assertTrue(inf, inf.startsWith("modelo cargado"))
        assertEquals(m.logitDe(60)!!.n, m2.logitDe(60)!!.n, 1e-6)
        assertTrue(m.memoria.tamano() > 0)
        assertEquals("*", m.activo)
    }
}
