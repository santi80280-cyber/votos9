package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

/** V7.20 · selector de personalidad: seguidor vs contrario, se ajusta solo y rápido. */
class V720Test {
    private val T0 = 1_800_000_000_000L

    /** Corre la brújula sobre un precio sintético y devuelve la personalidad final. */
    private fun correr(b: BrujulaV7, desde: Long, hasta: Long, precio: (Long) -> Double) {
        var t = desde
        while (t < hasta) { b.tick(t, precio(t), 1_500L) { x -> if (x < T0) null else precio(x) }; t += 1_000L }
    }

    /** Vaivén: onda de ~3 min (sube y vuelve) → el contrario gana. */
    private val vaiven: (Long) -> Double = { t -> 100.0 + 2.0 * sin((t - T0) / 1000.0 * 2 * Math.PI / 400.0) }
    /** Tendencia limpia que no se devuelve → el seguidor gana. */
    private val sube: (Long) -> Double = { t -> 100.0 + (t - T0) / 30_000.0 }

    @Test fun enVaivenElijeContrario() {
        val b = BrujulaV7(); correr(b, T0, T0 + 25 * 60_000L, vaiven)
        val l = b.pers.leer(T0 + 25 * 60_000L)
        assertTrue("contrario ${l.wC} > seguidor ${l.wS}", l.wC > l.wS)
        assertEquals(-1, l.lider)
    }

    @Test fun enTendenciaElijeSeguidor() {
        val b = BrujulaV7(); correr(b, T0, T0 + 15 * 60_000L, sube)
        assertEquals(1, b.pers.leer(T0 + 15 * 60_000L).lider)
    }

    @Test fun cambiaRapidoCuandoCambiaElMercado() {
        val b = BrujulaV7()
        correr(b, T0, T0 + 20 * 60_000L, vaiven)
        assertEquals(-1, b.pers.leer(T0 + 20 * 60_000L).lider)
        // a partir del minuto 20 el precio sube limpio
        val luego: (Long) -> Double = { t -> if (t < T0 + 20 * 60_000L) vaiven(t) else vaiven(T0 + 20 * 60_000L) + (t - T0 - 20 * 60_000L) / 30_000.0 }
        var cambio = -1L; var t = T0 + 20 * 60_000L
        while (t < T0 + 40 * 60_000L) { b.tick(t, luego(t), 1_500L) { x -> if (x < T0) null else luego(x) }
            if (cambio < 0 && b.pers.leer(t).lider == 1) cambio = t; t += 1_000L }
        assertTrue("debe pasar a SEGUIDOR", cambio > 0)
        assertTrue("en menos de 8 min (tardó ${(cambio - T0 - 20 * 60_000L) / 1000} s)", cambio - (T0 + 20 * 60_000L) < 8 * 60_000L)
        assertTrue(b.logs.any { it.contains(",personalidad,") })
    }

    @Test fun enVaivenNoFrenaIrContraLaTendenciaYSiFrenaSeguirla() {
        val b = BrujulaV7(); val t = T0 + 25 * 60_000L
        correr(b, T0, t, vaiven)
        // momento en que viene subiendo
        var tt = t; var best = -9.0
        for (k in 0 until 400) { val e = b.recorrido(t + k * 1_000L) { x -> vaiven(x) }!!.first; if (e > best) { best = e; tt = t + k * 1_000L } }
        assertTrue("hay un momento subiendo ($best)", best > 0.35)
        val compra = b.leer(tt, 1, { x -> vaiven(x) }, 60); val venta = b.leer(tt, -1, { x -> vaiven(x) }, 60)
        assertEquals(1, compra.fam); assertEquals(-1, venta.fam)
        assertTrue("seguir la subida en vaivén queda en fantasma", b.frena(compra))
        assertTrue(b.motivo(compra).contains("personalidad CONTRARIO"))
        assertFalse("ir contra la subida en vaivén se permite", b.frena(venta))
    }

    @Test fun lasRealesEnsenanConDoblePesoYSePersiste() {
        val b = BrujulaV7(); correr(b, T0, T0 + 6 * 60_000L, sube)
        val antes = b.pers.leer(T0 + 6 * 60_000L)
        repeat(5) { b.pers.registrarReal(T0 + 6 * 60_000L - 1_000L, 1, false) }   // compras a favor que perdieron
        val despues = b.pers.leer(T0 + 6 * 60_000L)
        assertTrue(despues.wS < antes.wS)
        val c = BrujulaV7(); c.fromJson(b.toJson())
        assertEquals(despues.wS, c.pers.leer(T0 + 6 * 60_000L).wS, 1e-9)
    }

    @Test fun apagadoNoUsaLaPersonalidad() {
        val b = BrujulaV7(); b.usarPersonalidad = false; correr(b, T0, T0 + 25 * 60_000L, vaiven)
        assertEquals(0, b.leer(T0 + 25 * 60_000L, 1, { x -> vaiven(x) }, 60).lider)
    }
}
