package co.santiago.senales60s

import kotlin.math.abs

/**
 * V10.4 · RESULTADO DE LA SESIÓN MEDIDO CON EL SALDO DE OLYMP (pedido del usuario).
 *
 * El freno de sesión, la protección de ganancia y el contador de la sesión dejan de sumar los resultados que anota la
 * app y pasan a usar el saldo real leído en pantalla: saldo actual − saldo al iniciar la sesión.
 * No cambia ninguna regla de entrada ni la estrategia: solo con qué número se mide.
 *
 * Para no tomar un saldo "a medias":
 *  - el saldo de inicio y los saldos "limpios" solo se toman sin operaciones abiertas (con una abierta, Olymp ya
 *    descontó el monto y el saldo se ve más bajo de lo que es);
 *  - una lectura cuenta solo si se repite igual dos veces seguidas (evita números mal leídos por OCR);
 *  - una lectura que salta más de 20 montos (o más del 30 % del saldo) se descarta;
 *  - al cerrar una operación sin otras abiertas, el saldo de Olymp después del vencimiento es el nuevo saldo limpio.
 * Las unidades son "montos de operación" (1 u = el monto que Olymp descuenta al abrir), así 150.000 COP con montos
 * internos de 50.000 son 3 u, igual en demo (Ð 500) que en real.
 */
class BalanceSession {
    var startBal = Double.NaN
        private set
    var lastClean = Double.NaN
        private set
    private var candidate = Double.NaN
    private var lastResultBal = Double.NaN
    private val stakes = ArrayDeque<Double>()

    /** Lectura de saldo de cada imagen. [clean] = no hay operaciones reales abiertas ni esperando resultado. */
    @Synchronized
    fun onBalance(b: Double, clean: Boolean) {
        if (b.isNaN() || b <= 0) return
        if (!clean) { candidate = Double.NaN; return }
        if (candidate.isNaN() || candidate != b) { candidate = b; return }   // necesita dos lecturas iguales
        if (!plausible(b)) return
        accept(b)
    }

    /** Saldo leído justo después del vencimiento de una operación que no se cruzó con otras. */
    @Synchronized
    fun onResolved(b: Double, othersOpen: Boolean) {
        if (othersOpen || b.isNaN() || b <= 0 || !plausible(b)) return
        accept(b)
    }

    private fun accept(b: Double) {
        if (startBal.isNaN()) { startBal = b; lastResultBal = b }
        lastClean = b
    }

    private fun plausible(b: Double): Boolean {
        if (lastClean.isNaN()) return true
        val s = stake()
        val lim = maxOf(if (s.isNaN()) 0.0 else 20 * s, lastClean * 0.30)
        return abs(b - lastClean) <= lim
    }

    /** Monto descontado por Olymp al abrir una operación (medido con el saldo). */
    @Synchronized
    fun onStake(s: Double) {
        if (s.isNaN() || s <= 0) return
        stakes.addLast(s)
        while (stakes.size > 10) stakes.removeFirst()
    }

    /** Mediana de los últimos montos medidos; NaN si aún no hay. */
    @Synchronized
    fun stake(): Double = if (stakes.isEmpty()) Double.NaN else stakes.sorted()[stakes.size / 2]

    /** Resultado de la sesión en dinero de la cuenta (saldo actual − inicio); null si aún no hay dos saldos. */
    @Synchronized
    fun money(): Double? = if (startBal.isNaN() || lastClean.isNaN()) null else lastClean - startBal

    /** Resultado de la sesión en montos de operación; null si falta el saldo o el monto. */
    @Synchronized
    fun units(): Double? {
        val m = money() ?: return null
        val s = stake()
        return if (s.isNaN() || s <= 0) null else m / s
    }

    /** Montos ganados o perdidos según el saldo desde el último resultado contado (para el contador de la meta). */
    @Synchronized
    fun unitsSinceLastResult(): Double? {
        val s = stake()
        if (lastClean.isNaN() || lastResultBal.isNaN() || s.isNaN() || s <= 0) return null
        val d = (lastClean - lastResultBal) / s
        lastResultBal = lastClean
        return d
    }

    /** Cambio de cuenta (demo ↔ real): la sesión empieza de nuevo con el saldo de la otra cuenta. */
    @Synchronized
    fun reset() {
        startBal = Double.NaN; lastClean = Double.NaN; candidate = Double.NaN; lastResultBal = Double.NaN
    }
}
