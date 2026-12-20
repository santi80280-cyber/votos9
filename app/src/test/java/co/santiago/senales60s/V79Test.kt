package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/** V7.9 · la operación en seguimiento queda alineada con Olymp (entrada y vencimiento) y un dato suelto del OCR no la deforma. */
class V79Test {
    private val T0 = 1_800_000_000_000L

    @Test fun alineaEntradaYVencimientoConOlymp() {
        val lt = LiveTester()
        // el bot registró la entrada con un precio desfasado (7483.20) y el reloj desde el toque
        lt.startTrade(1L, T0, -1, 7483.20, 60_000L, 0.26, "canal", true)
        lt.feed(T0 + 1_000L, 7483.10, 0.26, "A")
        // Olymp muestra entrada 7482.62 y "00:58" leídos 1,5 s después → vence en T0 + 1,5 + 58,5 s
        lt.alinearOlymp(1L, 7482.62, T0 + 1_500L + 58_500L)
        lt.feed(T0 + 30_000L, 7483.16, 0.26, "A"); lt.feed(T0 + 31_000L, 7483.16, 0.26, "A"); lt.feed(T0 + 32_000L, 7483.16, 0.26, "A")
        val txt = lt.openText(T0 + 32_000L, 7483.16)
        assertTrue(txt, txt.contains("va -2.08 ATR"))         // vendió en 7482.62 y el precio subió 0,54 → pierde 2,1 ATR
        assertTrue(txt, txt.endsWith("· 28s"))                 // misma cuenta que Olymp (00:28)
    }

    @Test fun lecturaSueltaNoQuedaComoExtremo() {
        val lt = LiveTester()
        lt.startTrade(2L, T0, 1, 7483.25, 60_000L, 0.25, "ritmo", true)
        val precios = listOf(7483.20, 7483.10, 7482.00 /* OCR malo */, 7483.00, 7482.90, 7482.80)
        precios.forEachIndexed { i, p -> lt.feed(T0 + (i + 1) * 1_000L, p, 0.25, "A") }
        val tr = lt.openTrace()!!
        assertTrue("mín ${tr.mae}", tr.mae > -2.5)            // sin filtro habría quedado −5,0 ATR
    }
}
