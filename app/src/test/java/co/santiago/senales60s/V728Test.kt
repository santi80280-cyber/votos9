package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** V7.28 · los registros que crecen se recortan dejando cabecera + las últimas líneas completas. */
class V728Test {
    @Test fun recortaDejandoCabeceraYLineasCompletas() {
        val f = File.createTempFile("reg", ".csv")
        f.bufferedWriter().use { w -> w.write("epoch_ms,dato\n"); for (i in 0 until 100_000) w.write("$i,linea número $i\n") }
        val antes = f.length()
        AutoSave.recortar(f, max = 500_000L, deja = 200_000L)
        val ls = f.readLines()
        assertTrue(f.length() < antes && f.length() <= 200_100L)
        assertEquals("epoch_ms,dato", ls[0])
        assertTrue(ls.drop(1).all { it.matches(Regex("\\d+,linea número \\d+")) })
        assertEquals("99999,linea número 99999", ls.last())
        f.delete()
    }

    @Test fun noTocaArchivosChicos() {
        val f = File.createTempFile("reg", ".csv"); f.writeText("a,b\n1,2\n")
        AutoSave.recortar(f); assertEquals("a,b\n1,2\n", f.readText()); f.delete()
    }

    @Test fun copiaEnFlujoSinCambiarNada() {
        val f = File.createTempFile("big", ".csv"); f.bufferedWriter().use { w -> for (i in 0 until 50_000) w.write("$i,ñandú\n") }
        val o = java.io.ByteArrayOutputStream(); AutoSave.Item("x", f).copiar(o)
        assertArrayEquals(f.readBytes(), o.toByteArray())
        val o2 = java.io.ByteArrayOutputStream(); AutoSave.Item("y", File("/no/existe"), vacio = "vacío\n").copiar(o2)
        assertEquals("vacío\n", o2.toString("UTF-8")); f.delete()
    }
}
