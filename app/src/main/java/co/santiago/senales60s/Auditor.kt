package co.santiago.senales60s

import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs

/**
 * V8.7 · AUDITOR. Vigila en vivo que el bot no se contradiga (los errores del 1-dic: 7 ventas seguidas en una subida,
 * compras frenadas y ventas pasando, el informe que no se actualizaba). No decide la dirección: detecta fallas y,
 * solo ante la falla grave, frena ESA dirección un rato.
 *  1. Contra el movimiento: 3 pérdidas seguidas en el MISMO sentido mientras el precio iba claramente al otro
 *     → 5 min sin operar en ese sentido (el otro sigue libre).
 *  2. Disparador malo: la lectura que dispara acierta < 50 % (≥ 60 casos) en ese vencimiento → esa propuesta no sale.
 *  3. Sesgo de vetos: en 20 min, un lado frenado ≥ 80 % y el otro pasando, con el precio yendo hacia el lado frenado → aviso.
 *  4. Salud: el cerebro dejó de predecir o el informe no se escribe → aviso.
 */
class Auditor {
    class Op(val t: Long, val dir: Int, val x0: Double) { var gano: Boolean? = null; var tFin = 0L }
    private val ops = ArrayList<Op>()
    private val props = ArrayDeque<Triple<Long, Int, Boolean>>()   // t, dir, pasó
    private val precios = ArrayDeque<Pair<Long, Double>>()
    var bloqueoDir = 0; private set
    var bloqueoHasta = 0L; private set
    var aviso = ""; private set
    var avisoT = 0L; private set
    val logs = ConcurrentLinkedQueue<String>()
    var fallas = 0; private set

    @Synchronized fun precio(t: Long, x: Double) { precios.addLast(t to x); while (precios.isNotEmpty() && t - precios.first().first > 30 * 60_000L) precios.removeFirst() }
    private fun precioEn(t: Long): Double? = precios.lastOrNull { it.first <= t }?.second

    @Synchronized fun abrir(t: Long, dir: Int, x0: Double) { ops.add(Op(t, dir, x0)); while (ops.size > 20) ops.removeAt(0) }

    @Synchronized fun cerrar(t: Long, gano: Boolean, atr: Double) {
        val o = ops.lastOrNull { it.gano == null } ?: return
        o.gano = gano; o.tFin = t
        val ult = ops.filter { it.gano != null }.takeLast(3)
        if (ult.size == 3 && ult.all { it.gano == false } && ult.all { it.dir == ult[0].dir }) {
            val a = precioEn(ult[0].t) ?: ult[0].x0; val b = precioEn(t) ?: return
            val mov = (b - a) * ult[0].dir
            if (atr > 0 && mov < -1.0 * atr) {
                bloqueoDir = ult[0].dir; bloqueoHasta = t + 5 * 60_000L
                falla(t, "contra_movimiento", String.format(Locale.US, "3 %s seguidas perdidas con el precio yendo al otro lado (%.1f ATR): 5 min sin %s",
                    if (bloqueoDir > 0) "compras" else "ventas", -mov / atr, if (bloqueoDir > 0) "comprar" else "vender"))
            }
        }
    }

    /** ¿Se puede operar en esta dirección? null = sí. */
    @Synchronized fun permite(t: Long, dir: Int): String? =
        if (t < bloqueoHasta && dir == bloqueoDir) "auditor: " + (if (dir > 0) "compras" else "ventas") + " en pausa ${(bloqueoHasta - t) / 1000} s (iban contra el movimiento)" else null

    /** Revisa la lectura que dispara: si en su propia medición está bajo 50 %, no sale. */
    fun disparador(clave: String, acierto: Double, n: Int): String? =
        if (n >= 60 && acierto < 0.50) String.format(Locale.US, "auditor: la lectura «%s» acierta %.0f %% en %d a este vencimiento", clave, acierto * 100, n) else null

    @Synchronized fun propuesta(t: Long, dir: Int, paso: Boolean, atr: Double) {
        props.addLast(Triple(t, dir, paso)); while (props.isNotEmpty() && t - props.first().first > 20 * 60_000L) props.removeFirst()
        if (props.size < 30 || t - avisoT < 5 * 60_000L) return
        for (d in intArrayOf(1, -1)) {
            val lado = props.filter { it.second == d }; val otro = props.filter { it.second == -d }
            if (lado.size < 15 || otro.size < 5) continue
            val frenado = lado.count { !it.third }.toDouble() / lado.size; val pasaOtro = otro.count { it.third }.toDouble() / otro.size
            val a = precioEn(props.first().first) ?: continue; val b = precioEn(t) ?: continue
            if (frenado >= 0.8 && pasaOtro >= 0.3 && atr > 0 && (b - a) * d > 2 * atr)
                falla(t, "sesgo_vetos", String.format(Locale.US, "frena %.0f %% de las %s mientras el precio va hacia ese lado (%.1f ATR) y deja pasar las %s",
                    frenado * 100, if (d > 0) "compras" else "ventas", (b - a) * d / atr, if (d > 0) "ventas" else "compras"))
        }
    }

    fun salud(t: Long, ultPrediccionT: Long, hayPrecio: Boolean) {
        if (hayPrecio && ultPrediccionT > 0 && t - ultPrediccionT > 3 * 60_000L && t - avisoT > 5 * 60_000L)
            falla(t, "salud", "el cerebro no predice hace ${(t - ultPrediccionT) / 60_000} min")
    }

    private fun falla(t: Long, tipo: String, txt: String) { fallas++; aviso = "🔎 $txt"; avisoT = t; logs.add("$t,$tipo,${txt.replace(",", ";")}") }

    fun avisoVigente(t: Long): String? = aviso.takeIf { it.isNotEmpty() && t - avisoT < 3 * 60_000L }

    companion object { const val CAB = "epoch_ms,tipo,detalle" }
}
