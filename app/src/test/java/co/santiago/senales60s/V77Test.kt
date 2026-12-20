package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.*

/** V7.7 · Validaciones obligatorias del Supervisor Adaptativo de Rachas. */
class V77Test {
    private val T0 = 1_800_000_000_000L
    init { SupervisorSAR.calentar() }
    private fun ctx(t: Long, estr: String = "impulso", reg: String = "transicion", dir: Int = 1, p: Double = 0.56, pago: Double = 0.92,
                    hs: List<SupervisorSAR.Hz> = emptyList(), vol: String = "medio", alin: Int = 0, mem: Boolean = false) =
        SupervisorSAR.Ctx(t, "Compound Index", estr, reg, vol, dir, 30, p, 0.7, pago, 100.0, if (mem) 36.0 else 0.0, if (mem) 60.0 else 0.0, alin = alin, horizontes = hs)

    /** Una operación completa: decisión, ejecución (si se autoriza) y resultado al vencer. */
    private fun op(s: SupervisorSAR, t: Long, gano: Boolean, estr: String = "impulso", reg: String = "transicion", p: Double = 0.56, mem: Boolean = false): SupervisorSAR.Veredicto {
        if (!mem) s.observar(t, reg, 1.0)
        val v = s.autorizar(ctx(t, estr, reg, p = p, mem = mem))
        if (v.autoriza) s.resultadoReal(v.id, t + 31_500L, gano, true, 0.92) else s.resultadoVirtual(v.id, t + 31_500L, gano, 0.92)
        return v
    }

    @Test fun senalesNormalesSiguenProcesandose() {
        val s = SupervisorSAR(); SupervisorSAR().autorizar(ctx(T0 - 1))   // calentamiento de la JVM
        val v = s.autorizar(ctx(T0))
        assertTrue(v.autoriza); assertEquals(SupervisorSAR.Estado.VERDE, v.estado); assertTrue(v.pCal in 0.4..0.6)
    }

    @Test fun puedeBloquearConEvidenciaCalibradaNegativa() {
        val s = SupervisorSAR(); var t = T0
        // 120 resultados de "ritmo_inv" con 35 % de acierto, repartidos en el tiempo (sin deterioro de ventana: cada 10 min)
        val r = java.util.Random(3)
        repeat(120) { op(s, t, r.nextDouble() < 0.35, "ritmo_inv"); t += 600_000L; s.reiniciarSesion() }
        val v = s.autorizar(ctx(t, "ritmo_inv"))
        assertFalse("con n grande y acierto 35 % debe bloquear", v.autoriza)
        assertTrue(v.pAlta < 1 / 1.92)
        // otra estrategia sin esa evidencia sigue autorizada
        assertTrue(s.autorizar(ctx(t + 1, "impulso")).autoriza)
    }

    @Test fun rachaNormalNoPausaMecanicamente() {
        val s = SupervisorSAR(); var t = T0
        // 10 ganadas y 10 perdidas alternadas, luego 4 pérdidas seguidas con acierto esperado ~50 %
        repeat(10) { op(s, t, it % 2 == 0, p = 0.5); t += 40_000L }
        repeat(4) { op(s, t, false, p = 0.5); t += 40_000L }
        val v = s.autorizar(ctx(t, p = 0.5))
        assertNotEquals("4 pérdidas seguidas por sí solas no pausan", SupervisorSAR.Estado.ROJO, s.estado)
        assertTrue("sigue autorizando con contexto normal", v.autoriza || v.estado == SupervisorSAR.Estado.AMARILLO)
    }

    /** Deterioro fuerte: muchas pérdidas con probabilidad alta + régimen cambiando + volatilidad que se dispara. */
    private fun deteriorar(s: SupervisorSAR, t0: Long): Long {
        var t = t0
        for (i in 0 until 30) { s.observar(t, if (i % 2 == 0) "tend_alcista" else "rango", if (i > 8) 3.0 else 1.0); op(s, t, i % 5 == 0, p = 0.62, mem = true); t += 35_000L
            if (s.estado == SupervisorSAR.Estado.ROJO) return t }
        return t
    }

    @Test fun estadoRojoImpideOperarYPausaControlada() {
        val s = SupervisorSAR(); var t = T0
        repeat(30) { s.observar(t, "transicion", 1.0); t += 10_000L }
        t = deteriorar(s, t)
        var v = s.autorizar(ctx(t, p = 0.62))
        println("ROJO: " + s.ultimoMotivo)
        assertEquals("deterioro significativo + mercado cambiante → rojo", SupervisorSAR.Estado.ROJO, s.estado)
        assertFalse(v.autoriza)
        val ini = s.pausaInicio
        // durante la pausa nada se autoriza
        for (k in 1..5) { v = s.autorizar(ctx(t + k * 5_000L, p = 0.9)); assertFalse(v.autoriza) }
        // la pausa nunca pasa de 120 s aunque el deterioro siga
        var tt = t; while (s.estado == SupervisorSAR.Estado.ROJO && tt < ini + 300_000L) { tt += 1_000L; s.observar(tt, "caos", 3.0) }
        assertNotEquals(SupervisorSAR.Estado.ROJO, s.estado)
        assertTrue("duración ${(tt - ini) / 1000} s", tt - ini in 60_000L..121_000L)
        // enfriamiento: sin resultados reales nuevos no vuelve a rojo enseguida (no hay ciclos infinitos)
        s.autorizar(ctx(tt + 2_000L, p = 0.62)); assertNotEquals(SupervisorSAR.Estado.ROJO, s.estado)
    }

    @Test fun recuperacionReactivaEntradas() {
        val s = SupervisorSAR(); var t = T0
        repeat(30) { s.observar(t, "transicion", 1.0); t += 10_000L }
        t = deteriorar(s, t); s.autorizar(ctx(t, p = 0.62)); assertEquals(SupervisorSAR.Estado.ROJO, s.estado)
        // durante la pausa el mercado se calma y las oportunidades virtuales ganan (4 de 5)
        for (i in 0 until 5) { val tv = t + 5_000L + i * 8_000L; s.observar(tv, "transicion", 1.0)
            val v = s.autorizar(ctx(tv, p = 0.6)); assertFalse(v.autoriza); s.resultadoVirtual(v.id, tv + 31_500L, i != 2, 0.92) }
        // una sola ganancia virtual no basta: se exigen ≥ 3 virtuales y otra señal (deterioro bajando / régimen / volatilidad)
        var tt = t; while (s.estado == SupervisorSAR.Estado.ROJO && tt < t + 200_000L) { tt += 1_000L; s.observar(tt, "transicion", 1.0) }
        assertEquals(SupervisorSAR.Estado.AMARILLO, s.estado)
        assertTrue("salió en ${(tt - t) / 1000} s", tt - t <= 121_000L)
        // en amarillo vuelve a autorizar entradas con respaldo
        val va = s.autorizar(ctx(tt + 1_000L, "canal", p = 0.6, mem = true)); assertTrue(va.motivo, va.autoriza)
    }

    @Test fun recuperacionRapidaNoBloqueaDeMas() {
        val s = SupervisorSAR(); var t = T0
        // racha mala corta seguida de buena: nunca debe llegar a rojo y debe volver a verde
        repeat(8) { op(s, t, it >= 5, p = 0.55); t += 40_000L }
        repeat(12) { op(s, t, it % 3 != 0, p = 0.55); t += 40_000L }
        repeat(10) { s.observar(t, "transicion", 1.0); t += 20_000L }
        assertNotEquals(SupervisorSAR.Estado.ROJO, s.estado)
        assertTrue(s.autorizar(ctx(t, p = 0.55)).autoriza)
    }

    @Test fun virtualesDiferenciadasDeReales() {
        val s = SupervisorSAR(); val t = T0
        s.forzarPausa(t, "rango", "prueba")
        val v = s.autorizar(ctx(t + 1_000L)); assertFalse(v.autoriza)
        val antes = s.realesEnVentana()
        s.tick(t + 1_000L, 100.0); s.tick(t + 3_000L, 100.0); s.tick(t + 34_000L, 101.0)   // resuelve con precio: gana (SUBE)
        assertEquals(1, s.virtG); assertEquals("una virtual no entra a la ventana de resultados reales", antes, s.realesEnVentana())
        assertTrue(s.logs.any { it.first == "virtual" && it.second().contains(",gana,") })
        assertFalse(s.logs.any { it.first == "real" })
    }

    @Test fun calibracionIncrementalSinFuga() {
        val s = SupervisorSAR(); var t = T0
        val v1 = s.autorizar(ctx(t, "canal")); val p1 = v1.pCal
        s.resultadoReal(v1.id, t + 31_500L, false, true, 0.92)
        assertEquals("el veredicto guardado no cambia con su propio resultado", p1, v1.pCal, 0.0)
        t += 60_000L; val v2 = s.autorizar(ctx(t, "canal"))
        assertTrue("aprende de forma incremental: tras una pérdida baja", v2.pCal < p1)
        // muchas ganadas: sube, pero acotada por el suavizado (no extremos con muestras chicas)
        repeat(5) { t += 60_000L; val v = s.autorizar(ctx(t, "canal")); s.resultadoReal(v.id, t + 31_500L, true, true, 0.92) }
        val v3 = s.autorizar(ctx(t + 60_000L, "canal")); assertTrue(v3.pCal > v2.pCal); assertTrue("suavizado: ${v3.pCal}", v3.pCal < 0.70)
        // un resultado NO verificado no entra a la calibración (solo al detector)
        val v4 = s.autorizar(ctx(t + 120_000L, "canal")); s.resultadoReal(v4.id, t + 151_500L, false, false, 0.92)
        assertEquals(s.autorizar(ctx(t + 180_000L, "canal")).pCal, v4.pCal, 1e-9)
    }

    @Test fun multihorizontePonderaPorFiabilidad() {
        val s = SupervisorSAR()
        val buenos = listOf(SupervisorSAR.Hz(30, 0.40, 0.52, 3000.0, 0.249), SupervisorSAR.Hz(60, 0.35, 0.56, 1500.0, 0.247), SupervisorSAR.Hz(120, 0.38, 0.55, 1000.0, 0.246))
        assertTrue(s.multihorizonte(1, buenos).first <= -0.06)
        // un modelo peor que el azar o con poca evidencia no domina
        val malos = listOf(SupervisorSAR.Hz(60, 0.10, 0.48, 5000.0, 0.26), SupervisorSAR.Hz(120, 0.10, 0.60, 50.0, 0.24))
        assertEquals(0.0, s.multihorizonte(1, malos).first, 1e-12)
        // una contradicción sola no bloquea en verde
        val v = s.autorizar(ctx(T0, hs = buenos)); assertTrue(v.motivo, v.autoriza)
    }

    @Test fun motorNoCambiaVencimientoYSigueAnalizandoEnPausa() {
        val m = MotorV7(); m.cfg.aprenderOperando = true; m.setActivo("Compound Index", T0)
        val r = java.util.Random(7); var x = 7500.0; var t = T0
        val decs = ArrayList<MotorV7.Decision>()
        for (i in 0 until 4000) { x += r.nextGaussian() * 0.2 + (if ((i / 400) % 2 == 0) 0.02 else -0.02); t += 1_000L
            m.tick(t, x, 10, 30, 0.92)?.let { decs.add(it) }
            if (i == 2000) m.sar.forzarPausa(t, m.regimen, "prueba") }
        val conDir = decs.filter { it.dir != 0 }
        assertTrue("propone operaciones", conDir.isNotEmpty())
        assertTrue("el vencimiento nunca cambia", decs.filter { it.vencS != 0 }.all { it.vencS == 30 })
        assertTrue("toda propuesta autorizada lleva su veredicto", conDir.filter { it.estrategia != "giro_extremo" }.all { it.sarId > 0 && !it.pSar.isNaN() })
        val enPausa = decs.filter { it.t in (T0 + 2_001_000L)..(T0 + 2_060_000L) }
        assertTrue("en pausa no hay entradas", enPausa.none { it.dir != 0 })
        assertTrue("en pausa sigue analizando (decisiones por vela)", enPausa.size >= 4)
        assertTrue("en pausa registra oportunidades virtuales", enPausa.any { it.razon.contains("SAR") })
        assertTrue(m.totalSombras() > 0 && m.memoria.tamano() > 0)
    }

    @Test fun riesgoTienePrioridad() {
        val m = MotorV7(); m.cfg.aprenderOperando = true; m.setActivo("Compound Index", T0)
        m.riesgo.cfg.perdidaMaxDia = 1.0
        m.riesgo.entrada(T0, 30); m.riesgo.resultado(T0 + 31_000L, false, 1.0, 0.92)   // ya perdió 1 u: límite
        val r = java.util.Random(9); var x = 7500.0; var t = T0 + 40_000L; val decs = ArrayList<MotorV7.Decision>()
        for (i in 0 until 1500) { x += r.nextGaussian() * 0.2; t += 1_000L; m.tick(t, x, 10, 30, 0.92)?.let { decs.add(it) } }
        assertTrue(decs.none { it.dir != 0 })
        assertTrue(decs.any { it.razon.contains("Límite diario") })
        assertEquals("con el límite activo el SAR ni se consulta", 0, m.sar.autorizadas + m.sar.bloqueadas)
    }

    @Test fun sinOrdenesDuplicadas() {
        val s = SupervisorSAR(); val c = ctx(T0)
        val a = s.autorizar(c); val b = s.autorizar(c)
        assertSame(a, b); assertEquals(1, s.autorizadas)
    }

    @Test fun latenciaAceptable() {
        val s = SupervisorSAR(); var t = T0; val r = java.util.Random(1)
        repeat(300) { op(s, t, r.nextBoolean(), listOf("impulso", "ritmo", "canal")[it % 3]); t += 35_000L }
        val n0 = s.nsN; val ns0 = s.nsTot
        repeat(5000) { s.observar(t, "transicion", 1.0); s.autorizar(ctx(t, listOf("impulso", "ritmo", "canal")[it % 3])); t += 10_000L }
        val media = (s.nsTot - ns0) / (s.nsN - n0) / 1000.0
        println("LATENCIA SAR: media %.1f µs · máx %.1f µs".format(media, s.nsMax / 1000.0))
        assertTrue("media $media µs", media < 500.0)
    }

    @Test fun estadoSobreviveAlReinicio() {
        val s = SupervisorSAR(); var t = T0
        repeat(40) { op(s, t, it % 3 == 0, "ritmo"); t += 35_000L }
        s.forzarPausa(t, "rango", "prueba")
        val js = s.toJson().toString()
        val s2 = SupervisorSAR(); s2.fromJson(org.json.JSONObject(js))
        assertEquals(SupervisorSAR.Estado.ROJO, s2.estado); assertEquals(s.pausaHasta, s2.pausaHasta)
        assertEquals(s.autorizar(ctx(t + 200_000L, "ritmo")).pCal, s2.autorizar(ctx(t + 200_000L, "ritmo")).pCal, 1e-9)
        // tras el reinicio la pausa termina sola
        var tt = t; while (s2.estado == SupervisorSAR.Estado.ROJO && tt < t + 300_000L) { tt += 1_000L; s2.observar(tt, "rango", 1.0) }
        assertTrue(tt - t <= 121_000L)
        // el motor guarda el SAR dentro de modelo_v7.json sin tocar la memoria
        val m = MotorV7(); m.memoria.registrar(MemoriaV7.Fuente.REAL, "A", "ritmo", "rango", 10, 30, true, 1.0, T0)
        val tam = m.memoria.tamano(); val mj = m.modeloJson()
        val m2 = MotorV7(); m2.cargarModelo(mj); assertTrue(mj.contains("\"sar\"")); assertEquals(tam, m.memoria.tamano())
    }

    @Test fun senalesContradictoriasEnAmarillo() {
        val s = SupervisorSAR(); var t = T0
        repeat(12) { op(s, t, it % 4 == 0, p = 0.55, mem = true); t += 35_000L }        // 3/12 con 55 % esperado → vigilancia
        s.observar(t, "transicion", 1.0)
        assertEquals(SupervisorSAR.Estado.AMARILLO, s.estado)
        val contra = listOf(SupervisorSAR.Hz(30, 0.35, 0.56, 3000.0, 0.245), SupervisorSAR.Hz(60, 0.35, 0.56, 1500.0, 0.245), SupervisorSAR.Hz(120, 0.35, 0.56, 1000.0, 0.245))
        val v = s.autorizar(ctx(t, p = 0.55, hs = contra, mem = true))
        assertTrue("en amarillo, contradicción fuerte sin calibrada que compense → bloquea: ${v.motivo}", !v.autoriza || v.pCal >= 1 / 1.92)
        val v2 = s.autorizar(ctx(t + 10_000L, "canal", p = 0.55, mem = true))
        assertTrue("amarillo no bloquea todo: ${v2.motivo}", v2.autoriza)
    }

    @Test fun backtestCronologicoHistorial() {
        val f = File("src/test/resources/reales_historial.csv"); if (!f.exists()) return
        val todas = BacktestSAR.leer(f.readText()); val v7 = BacktestSAR.leer(f.readText(), soloV7 = true)
        val rA = BacktestSAR.correr(todas); val r7 = BacktestSAR.correr(v7)
        println("BACKTEST SAR · TODO EL HISTORIAL REAL\n" + rA.texto())
        println("BACKTEST SAR · SOLO V7\n" + r7.texto())
        // sin pausa mecánica ni parálisis: el SAR ejecuta la gran mayoría
        assertTrue(rA.ejec >= rA.n * 0.6); assertTrue(r7.ejec >= r7.n * 0.6)
        File("build/backtest_sar.txt").writeText("TODO EL HISTORIAL REAL\n" + rA.texto() + "\n\nSOLO V7\n" + r7.texto() + "\n")
    }

    // ===================== V7.8 =====================
    @Test fun episodioZonaDireccionSeAprende() {
        val s = SupervisorSAR(); var t = T0; val r = java.util.Random(5)
        // vender con el RSI abajo pierde (35 %); comprar con el RSI arriba es neutro: solo la combinación mala se marca
        repeat(160) { i -> val dir = if (i % 2 == 0) -1 else 1; val gano = if (dir < 0) r.nextDouble() < 0.35 else r.nextDouble() < 0.52
            s.observar(t, "transicion", 1.0)
            val v = s.autorizar(SupervisorSAR.Ctx(t, "A", "cruce_ema", "transicion", "medio", dir, 30, 0.55, 0.6, 0.92, 1.0, 36.0, 60.0, zona = dir, alin = (i % 3) - 1))
            if (v.autoriza) s.resultadoReal(v.id, t + 31_500L, gano, true, 0.92) else s.resultadoVirtual(v.id, t + 31_500L, gano, 0.92)
            t += 40_000L; if (i % 20 == 19) { t += 3_600_000L; s.reiniciarSesion() } }
        val be = 1 / 1.92
        assertEquals("desfavorable", s.clasificarEpisodio(s.claveZona(-1, -1), be, t).first)
        assertNotEquals("desfavorable", s.clasificarEpisodio(s.claveZona(1, 1), be, t).first)
        val v = s.autorizar(SupervisorSAR.Ctx(t, "A", "cruce_ema", "transicion", "medio", -1, 30, 0.55, 0.6, 0.92, 1.0, 36.0, 60.0, zona = -1))
        assertTrue(v.episodio, v.episodio.contains("z-1|d-1:desfavorable"))
        val v2 = s.autorizar(SupervisorSAR.Ctx(t + 1, "A", "cruce_ema", "transicion", "medio", 1, 30, 0.55, 0.6, 0.92, 1.0, 36.0, 60.0, zona = 1))
        assertTrue(v2.motivo, v2.autoriza)
    }

    @Test fun textosRapidosCorrectos() {
        val s = SupervisorSAR(); var t = T0
        repeat(12) { op(s, t, it % 4 == 0, p = 0.55, mem = true); t += 35_000L }
        s.observar(t, "transicion", 1.0)
        assertTrue(s.detalleDeterioro, Regex("acierto \\d+/\\d+ .*\\(z -\\d\\.\\d\\)").containsMatchIn(s.detalleDeterioro))
        val v = s.autorizar(ctx(t, "canal", p = 0.55, mem = true))
        assertTrue(v.motivo, !v.motivo.contains("%") || v.motivo.contains(" %"))
        // los registros se arman fuera del camino de decisión y salen bien
        val d = s.logs.filter { it.first == "decision" }.map { it.second() }
        assertTrue(d.isNotEmpty() && d.all { it.split(',').size >= 20 })
    }
}
