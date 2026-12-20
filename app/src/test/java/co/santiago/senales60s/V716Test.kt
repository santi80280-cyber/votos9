package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/**
 * V7.16 · regla de parada tras la racha: 3 ganadas → pierde → pausa 2 min → al volver pierde 2 seguidas → espera 2 min →
 * hace UNA más → si la pierde, el bot se DETIENE hasta que lo reanuden. Si gana en cualquier momento, vuelve a lo normal.
 */
class V716Test {
    private val T0 = 1_800_000_000_000L
    private fun r() = RiesgoV7().also { it.cfg.perdidaMaxDia = 0.0; it.cfg.opsMaxDia = 0; it.cfg.protegerDesde = 1e9; it.cfg.rachaMax = 0; it.cfg.velasTrasCambio = 0; it.cfg.separacionS = 0 }
    private fun op(rg: RiesgoV7, t: Long, gano: Boolean): Long { rg.entrada(t, 60); rg.resultado(t + 61_000L, gano, 1.0, 0.93); return t + 61_000L }
    private fun libre(rg: RiesgoV7, t: Long) = rg.bloqueo(t, 0.93, "rango", 9)

    /** Lleva el riesgo hasta justo después de la pausa de la racha; devuelve la hora en que puede volver a operar. */
    private fun hastaVolver(rg: RiesgoV7): Long {
        var t = T0
        repeat(3) { op(rg, t, true); t += 70_000L }
        val fin = op(rg, t, false)
        assertNotNull(libre(rg, fin + 1_000L))
        return fin + 121_000L
    }

    @Test fun cadenaCompletaTerminaEnParada() {
        val rg = r(); val ev = ArrayList<String>(); rg.alEvento = { _, tipo, _, _ -> ev.add(tipo) }
        var t = hastaVolver(rg)
        assertNull("vuelve a operar tras la pausa", libre(rg, t))
        t = op(rg, t, false) + 5_000L
        assertNull("una pérdida al volver: sigue", libre(rg, t))
        assertEquals(1, rg.perdidasPost)
        val fin2 = op(rg, t, false)
        val b = libre(rg, fin2 + 1_000L)
        assertNotNull("2 pérdidas seguidas al volver: espera 2 min", b); assertTrue(b!!, b.contains("espero 2 min"))
        assertNotNull(libre(rg, fin2 + 119_000L))
        t = fin2 + 121_000L
        assertNull("tras la espera hace una más", libre(rg, t))
        val fin3 = op(rg, t, false)
        val p = libre(rg, fin3 + 1_000L)
        assertNotNull(p); assertTrue(p!!, p.contains("PARADO"))
        assertNotNull("sigue parado horas después", libre(rg, fin3 + 5 * 3_600_000L))
        assertNotNull("y también al día siguiente (solo se reanuda a mano)", libre(rg, fin3 + 30 * 3_600_000L))
        assertEquals(1, rg.paradasN)
        assertEquals(listOf("pausa_racha", "espera_ultima", "parada"), ev)
        rg.reiniciarDia()
        assertNull("Reiniciar lo reanuda", libre(rg, fin3 + 30 * 3_600_000L + 1_000L))
        assertEquals("reanuda", ev.last())
    }

    @Test fun ganarEnLaUltimaOportunidadVuelveALoNormal() {
        val rg = r(); var t = hastaVolver(rg)
        t = op(rg, t, false) + 5_000L; val fin2 = op(rg, t, false)
        t = fin2 + 121_000L
        val fin3 = op(rg, t, true)
        assertNull(libre(rg, fin3 + 1_000L)); assertEquals(0, rg.fasePost)
        // y una pérdida después ya no detiene
        val fin4 = op(rg, fin3 + 5_000L, false)
        assertNull(libre(rg, fin4 + 1_000L)); assertEquals("", rg.parado)
    }

    @Test fun ganarAlVolverCortaLaVigilancia() {
        val rg = r(); var t = hastaVolver(rg)
        t = op(rg, t, false) + 5_000L
        t = op(rg, t, true) + 5_000L
        assertEquals(0, rg.fasePost)
        val f = op(rg, t, false)
        assertNull("la pérdida suelta después de ganar no activa la espera", libre(rg, f + 1_000L))
    }

    @Test fun interruptorApagadoSoloQuedaLaPausaV715() {
        val rg = r(); rg.cfg.paradaTrasRacha = false
        var t = hastaVolver(rg)
        repeat(4) { t = op(rg, t, false) + 5_000L; assertNull(libre(rg, t)) }
        assertEquals("", rg.parado)
    }

    @Test fun laParadaSobreviveAlReinicioDeLaApp() {
        val rg = r(); var t = hastaVolver(rg)
        t = op(rg, t, false) + 5_000L; val fin2 = op(rg, t, false)
        val fin3 = op(rg, fin2 + 121_000L, false)
        val copia = RiesgoV7().also { it.cfg.perdidaMaxDia = 0.0; it.cfg.opsMaxDia = 0 }
        copia.fromJson(rg.toJson())
        assertTrue(copia.parado.isNotEmpty()); assertEquals(1, copia.paradasN)
        assertTrue(copia.bloqueo(fin3 + 10_000L, 0.93, "rango", 9)!!.contains("PARADO"))
    }

    @Test fun csvConComillas() {
        val c = Recorrido.campos("1,\"hola, mundo\",\"dice \"\"sí\"\"\",x")
        assertEquals(listOf("1", "hola, mundo", "dice \"sí\"", "x"), c)
    }

    @Test fun integridadDetectaCoincidenciasYReparto() {
        // precio sube de 100 a 110 en 10 s
        val ts = LongArray(20) { T0 + it * 1000L }; val ps = DoubleArray(20) { 100.0 + it }
        val ops = listOf(
            Recorrido.Op(T0, T0 + 5_000L, 1, 100.0, 100.0, 1, 1.0, true),   // sube y ganó: coincide
            Recorrido.Op(T0, T0 + 5_000L, -1, 100.0, 100.0, 0, 1.0, true),  // baja y perdió: coincide
            Recorrido.Op(T0, T0 + 5_000L, -1, 100.0, 100.0, 1, 1.0, true))  // baja y Olymp dio ganada: diferencia a favor
        val txt = Recorrido.integridad(Recorrido.Datos("s", T0, T0 + 20_000L, "", ops), ts to ps)
        assertTrue(txt, txt.contains("2/3"))
        assertTrue(txt, txt.contains("1 a favor del bot · 0 en contra"))
    }
}
