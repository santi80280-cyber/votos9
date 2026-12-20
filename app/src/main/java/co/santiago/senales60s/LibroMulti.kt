package co.santiago.senales60s

import kotlin.math.abs
import kotlin.math.pow

/**
 * V7.4 · LIBRO DE CUENTAS DE LA MULTI-OPERACIÓN.
 * Cada operación tiene su monto y su pago (rentabilidad) al abrir. Olymp descuenta el monto al abrir y, al vencer,
 * devuelve monto × (1 + pago) si gana, el monto si empata, y nada si pierde.
 *
 * Cuadre: entre dos lecturas estables del saldo (b0 → b1) se sabe qué operaciones se abrieron (montos descontados) y
 * cuáles vencieron. Se prueban todas las combinaciones gana/empata/pierde de las que vencieron (3^k, k ≤ 8) y se busca
 * la que explica exactamente el cambio del saldo. Si UNA sola combinación cuadra, el resultado de cada operación queda
 * verificado por saldo. Si ninguna o varias cuadran, no se adivina: queda el resultado por precio, marcado "sin cuadre".
 */
object LibroMulti {
    class Pend(val id: Long, val monto: Double, val pago: Double)
    class Cuadre(val resultados: Map<Long, Int>?, val combinaciones: Int, val diferencia: Double)

    /** [abiertas] = montos descontados en el intervalo; [vencidas] = operaciones que vencieron en el intervalo. 1 gana, 2 empate, 0 pierde. */
    fun cuadrar(b0: Double, b1: Double, abiertas: Double, vencidas: List<Pend>, tolerancia: Double): Cuadre {
        val objetivo = b1 - b0 + abiertas                    // lo que Olymp acreditó por las que vencieron
        if (vencidas.isEmpty()) return Cuadre(if (abs(objetivo) <= tolerancia) emptyMap() else null, 0, objetivo)
        if (vencidas.size > 8) return Cuadre(null, 0, objetivo)
        val k = vencidas.size; val total = 3.0.pow(k).toInt()
        var unica: IntArray? = null; var n = 0; var mejorDif = Double.MAX_VALUE
        for (c in 0 until total) {
            var x = c; var cred = 0.0; val r = IntArray(k)
            for (i in 0 until k) { r[i] = x % 3; x /= 3
                cred += when (r[i]) { 1 -> vencidas[i].monto * (1 + vencidas[i].pago); 2 -> vencidas[i].monto; else -> 0.0 } }
            val d = abs(cred - objetivo); if (d < mejorDif) mejorDif = d
            if (d <= tolerancia) { n++; unica = r }
        }
        return if (n == 1) Cuadre(vencidas.indices.associate { vencidas[it].id to unica!![it] }, 1, mejorDif) else Cuadre(null, n, mejorDif)
    }
}
