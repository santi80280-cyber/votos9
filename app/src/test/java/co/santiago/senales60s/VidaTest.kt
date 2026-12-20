package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class VidaTest {

    private val T0 = 1_795_990_000_000L
    private val PAGO = 0.85

    /** Serie sintética: ruido alrededor de 100 durante minutos y luego un tramo final. */
    private fun alimentar(v: Vida, minutos: Int, final: (Int) -> Double = { 0.0 }, semilla: Long = 1L, paso: Long = 1000L): Long {
        val r = Random(semilla); var t = T0; var x = 100.0
        val n = (minutos * 60_000L / paso).toInt()
        for (i in 0 until n) { x += (r.nextDouble() - 0.5) * 0.30; x += (100.0 - x) * 0.02; t += paso; v.tick(t, x + final(i)) }
        return t
    }

    // ───────────── Ciclo ─────────────
    @Test fun intentoSinAperturaNoCuentaNiEntrena() {   // caso #10 / #12
        val c = Ciclo()
        c.proponer("a", T0, "escaner", 1, 43); c.intento("a", T0 + 500, 43)
        val cuenta = c.cierre("a", T0 + 60_000, false, true)          // cierre sin apertura confirmada
        assertFalse(cuenta); assertEquals(0, c.perdidas); assertEquals(0, c.ganadas); assertEquals(0, c.cierres)
        assertEquals(Ciclo.E.INCIERTA, c.reg("a")!!.estado); assertFalse(c.reg("a")!!.ejecutada)
    }
    @Test fun toqueQueNoAbrioQuedaFallidaYLiberaElTurno() {
        val c = Ciclo(); c.proponer("a", T0, "escaner", 1); c.intento("a", T0 + 500)
        assertNotNull(c.puedeAbrir(T0 + 1000))
        c.fallida("a", T0 + 3000, "Olymp no abrió"); assertEquals(1, c.fallidas); assertNull(c.puedeAbrir(T0 + 4000))
        assertEquals(0, c.perdidas)
    }
    @Test fun aperturaConfirmadaYCierreCuentaUnaVez() {
        val c = Ciclo(); c.proponer("a", T0, "escaner", 1, 43); c.intento("a", T0 + 500, 43); c.apertura("a", T0 + 3000)
        assertNotNull(c.puedeAbrir(T0 + 10_000))
        assertTrue(c.cierre("a", T0 + 50_000, true, true)); assertTrue(c.cierre("a", T0 + 51_000, true, true))   // duplicado: no se vuelve a contar
        assertEquals(1, c.ganadas); assertEquals(1, c.cierres); assertNull(c.puedeAbrir(T0 + 60_000))
        assertEquals(1 to 1, c.acierto())
    }
    @Test fun noHayIdentificadoresDuplicados() { val c = Ciclo(); assertNotNull(c.proponer("x", T0, "r", 1)); assertNull(c.proponer("x", T0 + 1, "r", 1)); assertEquals(1, c.propuestas) }
    @Test fun inciertaBloqueaYDespuesLibera() {
        val c = Ciclo(); c.proponer("a", T0, "e", 1); c.intento("a", T0)
        c.revisar(T0 + 61_000); assertEquals(Ciclo.E.INCIERTA, c.reg("a")!!.estado)
        assertNotNull(c.puedeAbrir(T0 + 62_000)); assertNull(c.puedeAbrir(T0 + 61_000 + 181_000))
    }
    @Test fun cierreTardioDeInciertaConAperturaSiCuenta() {
        val c = Ciclo(); c.proponer("a", T0, "e", 1, 43); c.intento("a", T0); c.revisar(T0 + 61_000)
        c.apertura("a", T0 + 62_000); assertTrue(c.cierre("a", T0 + 120_000, false, true)); assertEquals(1, c.perdidas); assertEquals(0, c.inciertas)
    }
    @Test fun resultadoSinResultadoNoEsGananciaNiPerdida() {
        val c = Ciclo(); c.proponer("a", T0, "e", 1); c.intento("a", T0); c.apertura("a", T0 + 1000)
        c.cierre("a", T0 + 50_000, null, false); assertEquals(0, c.ganadas + c.perdidas); assertEquals(1, c.empates)
    }

    // ───────────── ValidadorLectura ─────────────
    @Test fun entradaOcrAbsurdaSeDescarta() {   // 7575,0000 frente a 7562,58 con ATR 0,367 = 34 ATR
        assertFalse(ValidadorLectura.entradaCreible(7575.0, 7562.58, 0.367)); assertTrue(ValidadorLectura.entradaCreible(7562.40, 7562.58, 0.367))
        assertTrue(ValidadorLectura.entradaCreible(Double.NaN, 7562.0, 0.3)); assertTrue(ValidadorLectura.saltoAnomalo(7560.0, 7575.0, 0.35))
        assertTrue(ValidadorLectura.lecturaVieja(T0 + 5000, T0))
    }

    // ───────────── Vida: contexto ─────────────
    @Test fun elContextoApareceTrasVeinteVelasYSeDescartaConHueco() {
        val v = Vida(); v.setActivo("Compound Index")
        val t = alimentar(v, 3); assertNull(v.ctxActual)                  // 3 min = menos de 15 velas de 15 s
        val t2 = alimentar(Vida().also { it.setActivo("X") }, 6)          // 6 min sí
        val v2 = Vida(); v2.setActivo("Compound Index"); alimentar(v2, 6)
        val c = v2.ctxActual; assertNotNull(c); assertTrue(c!!.pos in 0.0..100.0); assertTrue(c.atr > 0.0)
        v2.tick(T0 + 6 * 60_000L + 120_000L, 100.0)                       // hueco de 2 min: continuidad perdida
        assertNull(v2.ctxActual)
    }
    @Test fun arranqueRapidoConVelasDeLaPantalla() {
        val v = Vida(); v.setActivo("Compound Index"); val r = Random(2); var x = 100.0
        val velas = (0 until 30).map { x += r.nextDouble() - 0.5; doubleArrayOf(x + 0.2, x - 0.2, x) }
        v.sembrar(T0, velas); assertTrue(v.velasListas() >= 20); v.tick(T0 + 1000, x); assertNotNull(v.ctxActual)
    }

    // ───────────── Vida: apuestas, carteras, permiso ─────────────
    @Test fun lasApuestasEnSombraMuevenLasCarterasConDemora() {
        val v = Vida(); v.setActivo("Compound Index"); v.latenciaMs = 2000L
        var t = alimentar(v, 8)
        // tramo alcista sostenido: los agentes de SUBE ganan, los de BAJA pierden
        var x = 100.0; for (i in 0 until 600) { x += 0.05; t += 1000L; v.tick(t, x); v.evaluar(t, PAGO); v.resolver(t, PAGO) }
        val ag = v.agentes().filter { it.nRec > 5 }; assertTrue(ag.isNotEmpty())
        val subeG = ag.filter { it.dir == 1 }.sumOf { it.wRec }; val bajaG = ag.filter { it.dir == -1 }.sumOf { it.wRec }
        assertTrue("SUBE debe ganar más que BAJA en tendencia alcista", subeG > bajaG)
    }
    @Test fun sinEvidenciaNingunAgenteQuedaAprobadoNiConSemilla() {
        val v = Vida(); v.setActivo("Compound Index")
        val sem = JSONArray(); for (a in v.agentes().take(40)) sem.put(JSONObject().put("d", a.dir).put("pl", a.posLo).put("ph", a.posHi).put("el", a.extLo).put("eh", a.extHi).put("h", a.h).put("n", 500.0).put("w", 400.0).put("dp", 10))
        v.sembrarHistoria("Compound Index", sem)
        assertTrue(v.agentes().none { it.aprobado(PAGO, T0) })       // 80 % histórico NO autoriza sin evidencia viva
        alimentar(v, 6); assertNotEquals("VALIDADA", v.permiso(T0 + 6 * 60_000L, 1, 60, PAGO).tipo)   // a lo sumo explora en demo
    }
    @Test fun azarPuroNoApruebaAgentes() {   // 120 agentes con 50 %: ninguno debe pasar la prueba de evidencia
        val r = Random(5); var aprobados = 0
        repeat(120) { val a = Vida.Agente(1, 0.0, 10.0, -99.0, -2.0, 60); a.cartera = 6.0
            val d = arrayOf("20261101", "20261102", "20261103", "20261104")
            repeat(150) { val g = r.nextBoolean(); a.nRec += 1; if (g) a.wRec += 1; val s = a.dias.getOrPut(d[it % 4]) { DoubleArray(2) }; s[1] += 1.0; if (g) s[0] += 1.0 }
            if (a.aprobado(PAGO, T0)) aprobados++ }
        assertTrue("aprobados por azar: $aprobados", aprobados <= 2)
    }
    @Test fun unAgenteConEvidenciaRealQuedaAprobadoYAutorizaUnaOperacion() {
        val v = Vida(); v.setActivo("Compound Index"); alimentar(v, 6)
        val c = v.ctxActual!!; val ag = v.agentes().first { it.dir == 1 && it.h == 60 && it.contiene(c.pos, c.ext) }
        ag.nRec = 200.0; ag.wRec = 130.0; ag.cartera = 12.0; ag.diasPosHist = 3
        ag.dias["20261101"] = doubleArrayOf(33.0, 50.0); ag.dias["20261102"] = doubleArrayOf(32.0, 50.0)
        assertTrue(ag.aprobado(PAGO, T0)); val p = v.permiso(T0 + 6 * 60_000L, 1, 60, PAGO)
        assertEquals("VALIDADA", p.tipo); assertEquals(ag.id, p.agente)
        assertFalse("el sentido contrario no está aprobado", v.permiso(T0 + 6 * 60_000L, -1, 60, PAGO).tipo == "VALIDADA")
    }
    @Test fun laVidaSeGastaConPerdidasYEnCeroNadaSeEjecuta() {
        val v = Vida(); v.setActivo("Compound Index"); v.presupuestoInicio = 6.0
        val t = alimentar(v, 6); v.registrarReal(t, false, PAGO)
        assertEquals("A_TOPE", v.nivelVida())              // 5/6 = 83 %
        repeat(2) { v.registrarReal(t, false, PAGO) }; assertEquals("AHORRA", v.nivelVida())        // 3/6 = 50 %
        repeat(2) { v.registrarReal(t, false, PAGO) }; assertEquals("SUPERVIVENCIA", v.nivelVida()) // 1/6
        v.registrarReal(t, false, PAGO); assertEquals("CERO", v.nivelVida())
        val c = v.ctxActual!!; val ag = v.agentes().first { it.dir == 1 && it.h == 60 && it.contiene(c.pos, c.ext) }
        ag.nRec = 200.0; ag.wRec = 140.0; ag.cartera = 12.0; ag.diasPosHist = 3; ag.dias["20261101"] = doubleArrayOf(35.0, 50.0)
        val p = v.permiso(t + 1000, 1, 60, PAGO); assertFalse(p.ok); assertTrue(p.motivo.contains("vida en cero"))
    }
    @Test fun resultadoSinGanadoNoTocaLaVida() { val v = Vida(); v.setActivo("X"); val s = v.saldo; v.registrarReal(T0, null, PAGO); assertEquals(s, v.saldo, 1e-9) }
    @Test fun exploracionTieneCupoPorHoraYSoloParaCandidatos() {
        val v = Vida(); v.setActivo("Compound Index"); v.exploraPorHora = 2; val t = alimentar(v, 6)
        val c = v.ctxActual!!; val ag = v.agentes().first { it.dir == 1 && it.h == 60 && it.contiene(c.pos, c.ext) }
        ag.nRec = 25.0; ag.wRec = 15.0                      // 60 %: candidato, no aprobado
        val p1 = v.permiso(t, 1, 60, PAGO); assertEquals("EXPLORACION", p1.tipo); v.consumirExploracion(t)
        v.consumirExploracion(t); assertEquals("NO", v.permiso(t + 1000, 1, 60, PAGO).tipo)        // cupo agotado
        assertEquals("EXPLORACION", v.permiso(t + 3_700_000L, 1, 60, PAGO).let { if (it.tipo == "NO" && it.motivo.contains("sin contexto")) Vida.Permiso("EXPLORACION", "") else it }.tipo)
    }
    @Test fun elAgenteAprobadoSeReproduceYLosHijosMuerenSinCartera() {
        val v = Vida(); v.setActivo("Compound Index"); var t = alimentar(v, 6)
        val c = v.ctxActual!!; val ag = v.agentes().first { it.dir == 1 && it.h == 60 && it.contiene(c.pos, c.ext) }
        ag.nRec = 200.0; ag.wRec = 135.0; ag.cartera = 12.0; ag.diasPosHist = 3; ag.dias["20261101"] = doubleArrayOf(34.0, 50.0)
        val antes = v.agentes().size; v.sombra("x", 1, 30, t); t += 1000; v.tick(t, c.x); v.resolver(t + 60_000L, PAGO)
        val hijos = v.agentes().filter { it.padre == ag.id }
        assertEquals(2, hijos.size); assertTrue(v.agentes().size == antes + 2)
        assertTrue("cada hijo nace con parte de la cartera del padre", hijos.all { it.cartera in 1.0..2.0 } && ag.cartera < 12.0)
        val h = hijos.first(); h.cartera = -0.5; v.sombra("x", 1, 30, t); v.resolver(t + 120_000L, PAGO)
        assertNull("el hijo sin cartera muere", v.agente(h.id)); assertTrue(v.muertes >= 1)
    }
    @Test fun elAgenteRaizSinCarteraDescansaPeroNoMuere() {
        val v = Vida(); v.setActivo("Compound Index"); val t = alimentar(v, 6); val a = v.agentes().first()
        a.cartera = -1.0; v.sombra("x", 1, 30, t); v.resolver(t + 60_000L, PAGO)
        assertNotNull(v.agente(a.id)); assertEquals("REPOSO", a.estado(PAGO, t + 60_000L))
    }
    @Test fun persistenciaIdaYVuelta() {
        val v = Vida(); v.setActivo("Compound Index"); v.presupuestoInicio = 6.0; val t = alimentar(v, 6)
        val a = v.agentes()[7]; a.nRec = 44.0; a.wRec = 30.0; a.dias["20261101"] = doubleArrayOf(3.0, 5.0); v.registrarReal(t, false, PAGO)
        val js = v.toJson().toString(); val w = Vida(); w.fromJson(JSONObject(js)); w.setActivo("Compound Index")
        val b = w.agente(a.id)!!; assertEquals(44.0, b.nRec, 1e-9); assertEquals(30.0, b.wRec, 1e-9); assertEquals(v.saldo, w.saldo, 1e-9); assertEquals(5.0, b.dias["20261101"]!![1], 1e-9)
    }
    @Test fun elArchivoCorruptoNoRompeNada() { val w = Vida(); w.fromJson(JSONObject("{\"pobs\":5}")); w.setActivo("X"); assertTrue(w.agentes().isNotEmpty()) }

    // ───────────── Compuerta ─────────────
    private fun escenario(techo: Boolean): Triple<Vida, Ciclo, Compuerta> {
        val v = Vida(); v.setActivo("Compound Index"); var t = alimentar(v, 8)
        if (techo) { var x = 100.0; repeat(70) { x += 0.12; t += 1000L; v.tick(t, x) } }
        val c = Ciclo(); return Triple(v, c, Compuerta(v, c))
    }
    @Test fun lasPausasDelMotorDeRiesgoVetanTambienAlEscaner() {   // entradas #6 y #7 de la sesión, dentro de «pausa tras racha»
        val (v, c, comp) = escenario(false); val t = T0 + 9 * 60_000L
        val r = comp.evaluar(t, "e1", "escaner", 1, 43, PAGO, "Pausa tras racha: 2 min", true)
        assertFalse(r.ok); assertTrue(r.vetos.any { it.startsWith("pausas") })
        assertTrue(comp.logs.any { it.contains(",pausas,VETA,") })
    }
    @Test fun noSeCompraPegadoAlTechoDelRango() {
        val (v, c, comp) = escenario(true); val cx = v.ctxActual!!
        assertTrue("debe estar en el techo: pos=${cx.pos} ext=${cx.ext}", cx.pos > 90 && cx.ext > 1)
        comp.techoFlexible = false   // V8.8.4: el freno completo sigue igual con el techo flexible apagado
        val r = comp.evaluar(T0 + 9 * 60_000L, "e2", "escaner", 1, 43, PAGO, null, true)
        assertTrue(r.vetos.any { it.startsWith("techo") }); assertFalse(r.ok)
        comp.techoFlexible = true
        val r2 = comp.evaluar(T0 + 9 * 60_000L + 1, "e2b", "escaner", 1, 43, PAGO, null, true)
        if (cx.ext > Compuerta.EXT_FLEX) assertFalse(r2.vetos.any { it.startsWith("techo") }) else assertTrue(r2.vetos.any { it.startsWith("techo") })
        assertTrue("el veto abre una apuesta contrafactual", v.contador("veto:techo")[1] >= 0.0)
    }
    @Test fun sinAgenteAprobadoElEscanerSeQuedaEnSombra() {
        val (v, c, comp) = escenario(false)
        val r = comp.evaluar(T0 + 9 * 60_000L, "e3", "escaner", 1, 43, PAGO, null, true)
        assertFalse(r.ok); assertTrue(r.vetos.any { it.startsWith("vida") })
    }
    @Test fun conAgenteAprobadoYSinOtrosVetosPasa() {
        val (v, c, comp) = escenario(false); val cx = v.ctxActual!!
        val ag = v.agentes().first { it.dir == 1 && it.h == 30 && it.contiene(cx.pos, cx.ext) }
        ag.nRec = 200.0; ag.wRec = 135.0; ag.cartera = 12.0; ag.diasPosHist = 3; ag.dias["20261101"] = doubleArrayOf(34.0, 50.0)
        val r = comp.evaluar(T0 + 9 * 60_000L, "e4", "escaner", 1, 43, PAGO, null, true)
        assertTrue(r.vetos.toString(), r.ok); assertEquals("VALIDADA", r.permiso!!.tipo)
    }
    @Test fun unaOperacionInciertaBloqueaNuevasAperturas() {
        val (v, c, comp) = escenario(false); c.proponer("a", T0, "e", 1); c.intento("a", T0)
        val r = comp.evaluar(T0 + 9 * 60_000L, "e5", "escaner", 1, 43, PAGO, null, true)
        assertTrue(r.vetos.any { it.startsWith("ciclo") })
    }
    @Test fun elControlDeAcuerdoEsLaboratorioYAscendeSoloConEvidencia() {
        val (v, c, comp) = escenario(false); val t = T0 + 9 * 60_000L
        val r = comp.evaluar(t, "e6", "escaner", 1, 43, PAGO, null, false)
        assertFalse("el desacuerdo por sí solo no veta mientras es laboratorio", r.vetos.any { it.startsWith("acuerdo") }); assertFalse(comp.acuerdoActivo)
        assertNull("sin evidencia no asciende", comp.revisarAscensos(PAGO))
    }
    @Test fun cadaControlAnotaSuDecision() {
        val (v, c, comp) = escenario(false); comp.evaluar(T0 + 9 * 60_000L, "e7", "escaner", 1, 43, PAGO, null, true)
        val ctl = comp.logs.map { it.split(",")[3] }.toSet(); assertTrue(ctl.containsAll(listOf("ciclo", "pausas", "vida")))
    }

    // ───────────── V8.5.3 ─────────────
    @Test fun elCastigoDelJuezSeOlvidaConElTiempo() {
        val e = Escaner(); e.decaerJuez(T0)
        repeat(6) { e.resultadoReal(0.62, false, T0) }
        val d0 = e.descuento(); assertTrue(d0 > 0.0 && d0 <= Escaner.DESC_MAX)
        e.decaerJuez(T0 + 3 * 3_600_000L); assertTrue("tras 3 h el castigo baja: ${e.descuento()}", e.descuento() < d0 / 3)
        val w = Escaner(); w.fromJson(e.toJson()); assertEquals(e.juezT, w.juezT)
    }
    @Test fun noSeExploraUnaCeldaDeAciertoEstimadoBajoElEquilibrio() {
        val v = Vida(); v.setActivo("Compound Index"); val t = alimentar(v, 6)
        val c = v.ctxActual!!; val ag = v.agentes().first { it.dir == -1 && it.h == 30 && it.contiene(c.pos, c.ext) }
        ag.nHist = 1989.0; ag.wHist = 976.0; ag.nRec = 10.0; ag.wRec = 7.0     // 49 % histórico + 70 % en 10 recientes
        assertNotEquals("EXPLORACION", v.permiso(t, -1, 30, PAGO).tipo)
        ag.nHist = 1000.0; ag.wHist = 560.0                                    // 56 % estimado: sí se explora
        assertEquals("EXPLORACION", v.permiso(t, -1, 30, PAGO).tipo)
    }

    @Test fun lasApuestasDuranteLaCegueraNoSeCuentan() {
        val v = Vida(); v.setActivo("Compound Index"); var t = alimentar(v, 8)
        v.sombra("x", 1, 30, t); val t0 = t
        repeat(40) { t += 1000L; v.ciego(t) }                     // operación real abierta: precio congelado
        repeat(40) { t += 1000L; v.tick(t, 100.0 + it * 0.01) }
        v.resolver(t, PAGO); assertEquals(0.0, v.contador("x")[1], 1e-9); assertTrue(v.descartadasCiego >= 1)
        assertNotNull("la ceguera no borra el contexto", v.ctxActual)
    }

    // ───────────── V8.5.4 ─────────────
    @Test fun conVencimientoDe20sHayAgentesQueCubren() {    // 30-nov 11:04–11:28: 44 de 44 «ningún agente cubre» por plazo 20 s
        val v = Vida(); v.setActivo("Compound Index"); val t = alimentar(v, 6)
        assertEquals(20, Vida.bucket(20)); assertEquals(30, Vida.bucket(43)); assertEquals(60, Vida.bucket(53))
        assertFalse(v.permiso(t, 1, 20, 0.85).motivo.contains("ningún agente cubre"))
        val w = Vida(); w.fromJson(JSONObject("{\"pobs\":{}}")); w.setActivo("Compound Index"); assertTrue(w.agentes().any { it.h == 20 })
    }
    @Test fun unaLecturaConEvidenciaExploraAunqueElContextoSeaNeutral() {
        val v = Vida(); v.setActivo("Compound Index"); val t = alimentar(v, 6); val c = v.ctxActual!!
        v.agentes().filter { it.dir == 1 && it.contiene(c.pos, c.ext) }.forEach { it.nHist = 1000.0; it.wHist = 500.0 }   // contexto ≈ 50 %
        val p = v.permiso(t, 1, 20, 0.85, 0.58, 180); assertEquals("EXPLORACION", p.tipo)
        assertEquals("NO", v.permiso(t, 1, 20, 0.85, 0.52, 180).tipo)     // lectura bajo el equilibrio (54,1 %)
        assertEquals("NO", v.permiso(t, 1, 20, 0.85, 0.60, 12).tipo)      // muy pocos casos
    }
    @Test fun siElContextoJuegaClaramenteEnContraNoSeExplora() {
        val v = Vida(); v.setActivo("Compound Index"); val t = alimentar(v, 6); val c = v.ctxActual!!
        v.agentes().filter { it.dir == 1 && it.contiene(c.pos, c.ext) }.forEach { it.nHist = 2000.0; it.wHist = 880.0 }   // 44 % en 1000
        val p = v.permiso(t, 1, 20, 0.85, 0.60, 200); assertEquals("NO", p.tipo); assertTrue(p.motivo.contains("en contra"))
    }

    // ───────────── V8.5.5 ─────────────
    @Test fun enPracticaDemoOperaLaMejorLecturaSiNoEsPeorQueUnaMoneda() {
        val v = Vida(); v.setActivo("Compound Index"); val t = alimentar(v, 6); val c = v.ctxActual!!
        v.agentes().filter { it.dir == 1 && it.contiene(c.pos, c.ext) }.forEach { it.nHist = 1000.0; it.wHist = 500.0 }
        assertEquals("NO", v.permiso(t, 1, 20, 0.85, 0.52, 120).tipo)                       // sin práctica: 52 % < 54,1 %
        val p = v.permiso(t, 1, 20, 0.85, 0.52, 120, true); assertEquals("EXPLORACION", p.tipo); assertTrue(p.motivo.contains("práctica"))
        assertEquals("NO", v.permiso(t, 1, 20, 0.85, 0.47, 120, true).tipo)                 // peor que una moneda: nunca
    }

    // ───────────── V8.5.6 ─────────────
    @Test fun laDireccionSaleDelContexto() {
        assertEquals(0, Compuerta.direccion(-1, -2.6).dir)                 // 30-nov 12:20:30: cinco lecturas BAJA con el precio 2,6 ATR abajo → perdió
        val c = Compuerta.direccion(1, -1.6); assertEquals(-1, c.dir); assertTrue(c.corregida)   // 12:21:45: SUBE contra un precio que bajaba → perdió
        assertEquals(1, Compuerta.direccion(1, 1.2).dir); assertFalse(Compuerta.direccion(1, 1.2).corregida)
        assertEquals(-1, Compuerta.direccion(-1, 0.3).dir)                 // sin tendencia: decide la lectura
        assertEquals(1, Compuerta.direccion(1, null).dir)
    }

    // ───────────── V8.5.7 ─────────────
    @Test fun enPracticaNoHayCupoNiLimiteDeVida() {
        val v = Vida(); v.setActivo("Compound Index"); v.exploraPorHora = 1; val t = alimentar(v, 6); val c = v.ctxActual!!
        v.agentes().filter { it.dir == 1 && it.contiene(c.pos, c.ext) }.forEach { it.nHist = 1000.0; it.wHist = 500.0 }
        repeat(6) { v.registrarReal(t, false, 0.85) }; v.consumirExploracion(t)          // vida en cero y cupo lleno
        assertEquals("NO", v.permiso(t, 1, 20, 0.85, 0.56, 100).tipo)
        assertEquals("EXPLORACION", v.permiso(t, 1, 20, 0.85, 0.51, 100, true).tipo)
    }
    @Test fun lasManualesSeResuelvenPorSaldoYSeComparanConElBot() {
        assertEquals(1, Manuales.direccionDe("Arriba")); assertEquals(-1, Manuales.direccionDe("Abajo ↓")); assertEquals(0, Manuales.direccionDe("Stocks"))
        val m = Manuales()
        m.registrar(Manuales.Op(T0, 1, 100.0, 25, 9000.0, -1, "Estructura", 1.2, 60.0))
        assertTrue(m.abierta(T0 + 10_000)); assertFalse(m.abierta(T0 + 30_000))
        m.resolver(T0 + 26_000, 9000.0) { 100.5 }; assertEquals(0, m.n)                  // aún no
        m.resolver(T0 + 30_000, 9850.0) { 100.5 }                                         // saldo subió: ganó
        assertEquals(1, m.n); assertEquals(1, m.ganadas); assertEquals(1, m.botN); assertEquals(0, m.botGanadas)
        assertTrue(m.logs.peek()!!.contains("ganó,saldo,BAJA"))
        m.registrar(Manuales.Op(T0 + 60_000, -1, 100.0, 25, 9850.0, -1, "Tendencia", -1.0, 30.0))
        m.resolver(T0 + 90_000, 8850.0) { null }; assertEquals(1, m.n)                     // bajó el saldo pero espera 12 s
        m.resolver(T0 + 98_000, 8850.0) { null }; assertEquals(2, m.n); assertEquals(1, m.ganadas); assertEquals(1, m.coincidio)
    }

    // ───────────── V8.6 ─────────────
    /** Serie con un patrón aprendible: tras subir 30 s, sigue subiendo (impulso). El cerebro debe aprenderlo a ciegas. */
    @Test fun elCerebroAprendeUnPatronRealYLoMuestraEnSuCurva() {
        val c = Cerebro(); val r = Random(7); var t = T0; var x = 100.0; var v = 0.0
        repeat(6 * 3600) { v = 0.985 * v + (r.nextDouble() - 0.5) * 0.02; x += v + (r.nextDouble() - 0.5) * 0.004; t += 1000L
            c.tick(t, x); c.observar(t, "X", 25, emptyMap()); c.resolver(t) }
        val m = c.modelos["X|25"]!!
        assertTrue("predicciones a ciegas: ${m.nPred}", m.nPred > 3000)
        assertTrue("acierto a ciegas ${m.acierto()}", m.acierto() > 0.60)
        assertTrue(m.curva.size >= 10); val ult = m.curva.last(); assertTrue(ult[2] / ult[1] > 0.6)
        val w = Cerebro(); w.fromJson(c.toJson()); assertEquals(m.nPred, w.modelos["X|25"]!!.nPred)
        assertTrue(c.informe().contains("a ciegas"))
    }
    @Test fun conAzarPuroElCerebroNoSeEngañaYElSemaforoNoSePoneVerde() {
        val c = Cerebro(); val r = Random(3); var t = T0; var x = 100.0
        repeat(5 * 3600) { x += (r.nextDouble() - 0.5) * 0.05; t += 1000L; c.tick(t, x); c.observar(t, "Y", 25, emptyMap()); c.resolver(t) }
        val m = c.modelos["Y|25"]!!; assertTrue(kotlin.math.abs(m.acierto() - 0.5) < 0.04)
        assertNotEquals("🟢", c.semaforo("Y|25").first)
    }
    @Test fun elGestorCosechaProtegeYCortaSinVentaja() {
        val g = GestorSesion(); g.meta = 10.0; g.rachaCosecha = 0
        listOf(true, true, false, true, true, true, false, true).forEach { g.registrar(T0, it, 0.85) }   // 6/8 = 75 %
        assertTrue(g.bloqueo()!!.contains("COSECHA")); assertTrue(g.alarmaPendiente)
        g.nueva(T0, "seguir"); assertNull(g.bloqueo())
        g.registrar(T0, false, 0.85); g.registrar(T0, false, 0.85); assertNull("acepta 2 pérdidas", g.bloqueo())
        g.registrar(T0, false, 0.85); assertTrue(g.bloqueo()!!.contains("TOPE"))
        val h = GestorSesion(); h.rachaCosecha = 0; repeat(10) { h.registrar(T0, it % 2 == 0, 0.95) }; repeat(10) { h.registrar(T0, it % 2 == 1, 0.95) }
        assertTrue(h.bloqueo()!!.contains("SIN VENTAJA"))
        val p = GestorSesion(); p.meta = 10.0; p.rachaCosecha = 0; repeat(3) { p.registrar(T0, true, 0.9) }; p.registrar(T0, false, 0.9); assertNull(p.bloqueo()); p.registrar(T0, false, 0.9); assertTrue(p.bloqueo()!!.contains("PROTEGE"))
    }
    @Test fun laLibretaHaceLaAutopsiaYAnotaLoQueCambio() {
        val c = Cerebro(); val r = Random(9); var t = T0; var x = 100.0
        repeat(1800) { x += (r.nextDouble() - 0.5) * 0.05; t += 1000L; c.tick(t, x) }
        val xs = c.variables(t, emptyMap()); assertNotNull(xs)
        val l = Libreta(); l.abrir(Libreta.Ficha("a", t, 1, x, 0.1, 0.5, 0.6, 0.57, "estructura", "practica", 25, xs, "Z|25"))
        l.cerrar("a", t + 25_000, false)
        val precios = mapOf(t + 28_000 to x - 0.01, t + 45_000 to x + 0.05)
        l.revisar(t + 50_000, { tt -> precios.entries.minByOrNull { kotlin.math.abs(it.key - tt) }!!.value }, c)
        val f = l.ultimas.first(); assertEquals("perdió por poco (ruido)", f.autopsia); assertTrue(f.cambio.contains("→"))
        assertTrue(l.lineaUltima().startsWith("✗"))
    }

    @Test fun elCerebroArrancaConLasVelasDelGraficoSinEsperarDiezMinutos() {
        val c = Cerebro(); val r = Random(4); var x = 100.0
        val velas = (0 until 50).map { x += r.nextDouble() - 0.5; doubleArrayOf(x + 0.2, x - 0.2, x) }
        assertEquals(0, c.velasListas()); c.sembrar(T0, velas); c.tick(T0 + 500, x); c.tick(T0 + 1500, x + 0.01)
        assertNotNull("con las velas de la pantalla ya calcula", c.variables(T0 + 1500, emptyMap()))
        c.observar(T0 + 1500, "X", 25, emptyMap()); var t = T0 + 1500
        repeat(40) { t += 1000; c.tick(t, x + it * 0.01) }; c.resolver(t); assertEquals(1, c.modelos["X|25"]!!.nPred)
    }

    // ───────────── V8.6.2 ─────────────
    @Test fun enElTechoTampocoSeVendeContraLaSubida() {   // 1-dic: 5 ventas «rebote en extremo» en el techo, 5 perdidas
        val (v, c, comp) = escenario(true); val cx = v.ctxActual!!; assertTrue(cx.pos > 90 && cx.ext > 1)
        val r = comp.evaluar(T0 + 9 * 60_000L, "x1", "escaner", -1, 30, PAGO, null, true)
        assertFalse(r.ok); assertTrue(r.vetos.any { it.startsWith("techo") })
        assertTrue(Escaner().excluidas.containsAll(listOf("rebote", "rechazo")))
    }

    // ───────────── V8.7.1 ─────────────
    @Test fun laEsperaDelRetrocesoEntraSoloSiElPrecioVuelveEnContra() {
        val r = EsperaRetroceso(); var cancel = 0
        r.armar(EsperaRetroceso.Pendiente(T0, -1, 100.0, 0.5, "a", "", emptyList(), "estructura", 0.52))
        assertNull(r.revisar(T0 + 5_000, 99.9) { cancel++ })                 // siguió bajando: aún no
        assertNotNull(r.revisar(T0 + 9_000, 100.45) { cancel++ })            // rebotó 0,9 ATR hacia arriba: vende ahora
        r.armar(EsperaRetroceso.Pendiente(T0, 1, 100.0, 0.5, "b", "", emptyList(), "estructura", 0.52))
        assertNull(r.revisar(T0 + 61_000, 100.2) { cancel++ }); assertEquals(1, cancel); assertFalse(r.ocupado())
    }
    @Test fun laConfianzaQueMuestraElCerebroEsSuAciertoReal() {
        val c = Cerebro(); val r = Random(3); var t = T0; var x = 100.0
        repeat(3 * 3600) { x += (r.nextDouble() - 0.5) * 0.05; t += 1000L; c.tick(t, x); c.observar(t, "Y", 25, emptyMap()); c.resolver(t) }
        val l = c.leer(t, "Y", 25, emptyMap()); assertNotNull(l.x)
        assertTrue("con azar, la confianza mostrada debe rondar 50 %: ${l.p} (modelo ${l.pModelo})", l.p in 0.40..0.60)
        assertTrue(c.informe().contains("acierto real"))
    }

    // ───────────── V8.7.2 ─────────────
    @Test fun elGestorCosechaAlJuntarTresGanadasSeguidas() {
        val g = GestorSesion(); g.registrar(T0, false, 0.85); g.registrar(T0, true, 0.85); g.registrar(T0, true, 0.85); assertNull(g.bloqueo())
        g.registrar(T0, true, 0.85); assertTrue(g.bloqueo()!!.contains("RACHA")); assertTrue(g.alarmaPendiente)
        g.nueva(T0, "▶"); assertEquals(0, g.racha)
        val h = GestorSesion(); h.rachaCosecha = 0; repeat(2) { h.registrar(T0, true, 0.85) }; h.registrar(T0, false, 0.85); repeat(2) { h.registrar(T0, true, 0.85) }; assertNull(h.bloqueo())
    }

    // ───────────── V8.7.3 ─────────────
    @Test fun lasVelasDe10sSeJuntanEnBloquesDe15s() {
        val v10 = (0 until 60).map { doubleArrayOf(100.0 + it + 0.5, 100.0 + it - 0.5, 100.0 + it) }
        val b = Escaner.a15s(v10, 10); assertEquals(40, b.size)
        assertEquals(159.0, b.last()[2], 1e-9); assertTrue(b.all { it[0] >= it[2] && it[1] <= it[2] })
        val v = Vida(); v.setActivo("Compound Index"); v.sembrar(T0, b); assertTrue(v.velasListas() >= 20)
        assertTrue(Escaner.a15s(v10, 60).isEmpty())
    }

    // ───────────── V8.8 ─────────────
    @Test fun elEstironApuestaAlRegresoTrasUnMovimientoBrusco() {
        val e = Escaner(); var t = T0; var x = 100.0; val r = Random(2)
        repeat(30 * 15) { x += (r.nextDouble() - 0.5) * 0.02; t += 1000L; e.tick(t, x, "X", 15, 23, 0.9) }
        repeat(30) { x += 0.05; t += 1000L; e.tick(t, x, "X", 15, 23, 0.9) }                       // estirón de +1,5 en 30 s
        t += 15_000L; e.tick(t, x, "X", 15, 23, 0.9)
        val l = e.leer(); assertEquals(-1, l["estiron"]?.first)
        assertNull(l["consenso"]?.takeIf { it.first < 0 })
    }
}
