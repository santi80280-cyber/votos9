package co.santiago.senales60s

import android.content.Context
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Aprendizaje en línea (regresión logística) sobre los indicadores.
 * Parte del modelo base y aprende ajustes con cada resultado real a 60 s:
 * - Un error con mucha distancia de precio pesa más que uno por un tick.
 * - El término de sesgo corrige si el modelo tiende a fallar hacia arriba o hacia abajo.
 * Se guarda en el teléfono y sobrevive a reinicios.
 */
object Learner {
    private const val PREFS = "learner"
    private const val LR = 0.08
    private const val L2 = 0.01
    const val N_FEATURES = 14
    /** El sesgo solo puede inclinar un poco; no puede decidir solo la dirección. */
    private const val BIAS_CAP = 0.4
    private const val BIAS_LR = 0.04
    /** Cada resultado nuevo desvanece el sesgo anterior (vida media ≈ 23 resultados ≈ 6 min). */
    private const val BIAS_DECAY = 0.97

    val NAMES = arrayOf(
        "Tendencia", "Proyección 1 min", "Impulso 1 min", "RSI 14", "Bollinger",
        "Racha", "Mechas", "Estocástico", "MACD",
        "Envolvente", "Pin bar", "3 velas iguales", "Vela grande", "Doji"
    )

    private val adj = DoubleArray(N_FEATURES)
    private var bias = 0.0
    @Volatile var samples = 0
        private set
    private var loaded = false

    /** Penalización de exigencia tras dictámenes fallidos (en probabilidad). */
    @Volatile var penalty = 0.0
        private set

    /** Activo actual: cada activo tiene su propio aprendizaje. */
    @Volatile var asset = ""
        private set

    private fun prefsName(key: String): String {
        val clean = key.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(40)
        return if (clean.isEmpty()) PREFS else "${PREFS}_$clean"
    }

    @Synchronized
    fun load(ctx: Context) {
        if (loaded) return
        readFrom(ctx, prefsName(asset))
        loaded = true
    }

    private fun readFrom(ctx: Context, name: String) {
        val sp = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
        for (i in 0 until N_FEATURES) adj[i] = sp.getFloat("a$i", 0f).toDouble()
        bias = min(BIAS_CAP, max(-BIAS_CAP, sp.getFloat("bias", 0f).toDouble()))
        samples = sp.getInt("n", 0)
    }

    /**
     * Cambia de activo. Si el activo ya tiene aprendizaje, lo carga.
     * Si es nuevo, arranca con la mitad de los ajustes generales (lo que ya funcionaba) y sin sesgo.
     */
    @Synchronized
    fun switchAsset(ctx: Context, key: String) {
        if (loaded && key == asset) return
        asset = key
        val name = prefsName(key)
        val sp = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
        if (sp.contains("n")) {
            readFrom(ctx, name)
        } else {
            readFrom(ctx, PREFS)
            for (i in 0 until N_FEATURES) adj[i] *= 0.5
            bias = 0.0
            samples = 0
        }
        penalty = 0.0
        loaded = true
    }

    /**
     * v9.6: copia lo aprendido de una clave a otra si la de destino todavía no existe
     * (p. ej. "precio 3 · 5s" → "Compound Index · 5s", mismo instrumento). No borra la de origen.
     */
    @Synchronized
    fun migrateKey(ctx: Context, from: String, to: String) {
        val src = ctx.getSharedPreferences(prefsName(from), Context.MODE_PRIVATE)
        val dst = ctx.getSharedPreferences(prefsName(to), Context.MODE_PRIVATE)
        if (dst.contains("n") || !src.contains("n")) return
        val e = dst.edit()
        for (i in 0 until N_FEATURES) e.putFloat("a$i", src.getFloat("a$i", 0f))
        e.putFloat("bias", src.getFloat("bias", 0f))
        e.putInt("n", src.getInt("n", 0))
        e.putString("migrado_de", from)
        e.commit()
    }

    @Synchronized
    private fun save(ctx: Context) {
        val e = ctx.getSharedPreferences(prefsName(asset), Context.MODE_PRIVATE).edit()
        for (i in 0 until N_FEATURES) e.putFloat("a$i", adj[i].toFloat())
        e.putFloat("bias", bias.toFloat())
        e.putInt("n", samples)
        e.apply()
        // El general guarda también lo último aprendido para arrancar activos nuevos.
        if (prefsName(asset) != PREFS) {
            val g = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            for (i in 0 until N_FEATURES) g.putFloat("a$i", adj[i].toFloat())
            g.putInt("n", samples)
            g.apply()
        }
    }

    /** Refresco: olvida el sesgo y la exigencia recientes, pero conserva lo aprendido de cada indicador. */
    @Synchronized
    fun refresh() {
        bias = 0.0
        penalty = 0.0
    }

    @Synchronized
    fun reset(ctx: Context) {
        for (i in 0 until N_FEATURES) adj[i] = 0.0
        bias = 0.0
        samples = 0
        penalty = 0.0
        loaded = true
        save(ctx)
    }

    private fun sigmoid(z: Double) = 1.0 / (1.0 + exp(-z))
    private fun logit(p: Double): Double {
        val q = min(0.98, max(0.02, p))
        return ln(q / (1 - q))
    }

    /** Probabilidad de que suba en 1 minuto, combinando el modelo base con lo aprendido. */
    @Synchronized
    fun predictUp(pPriorUp: Double, x: DoubleArray): Double {
        var z = logit(pPriorUp) + bias
        for (i in 0 until min(N_FEATURES, x.size)) z += adj[i] * x[i]
        return sigmoid(z)
    }

    /** Igual que predictUp pero sin el sesgo: lo que dicen los indicadores por sí solos. */
    @Synchronized
    fun predictUpNoBias(pPriorUp: Double, x: DoubleArray): Double {
        var z = logit(pPriorUp)
        for (i in 0 until min(N_FEATURES, x.size)) z += adj[i] * x[i]
        return sigmoid(z)
    }

    @Synchronized
    fun biasValue(): Double = bias

    /** Copia de los pesos actuales (para iniciar el modelo candidato en sombra). */
    @Synchronized
    fun weights(): DoubleArray = adj.copyOf()

    /** Aprende de un resultado. move = precio final − precio de entrada; atr = volatilidad en precio. */
    @Synchronized
    fun learn(ctx: Context, pPriorUp: Double, x: DoubleArray, move: Double, atr: Double) {
        if (move == 0.0 || x.isEmpty()) return
        val y = if (move > 0) 1.0 else 0.0
        val p = predictUp(pPriorUp, x)
        val err = y - p
        // Peso por distancia: un movimiento grande en contra enseña más.
        val w = if (atr > 0) min(3.0, max(0.5, abs(move) / atr)) else 1.0
        for (i in 0 until min(N_FEATURES, x.size)) {
            adj[i] += LR * (err * w * x[i] - L2 * adj[i])
            adj[i] = min(3.0, max(-3.0, adj[i]))
        }
        bias = bias * BIAS_DECAY + BIAS_LR * err * w
        bias = min(BIAS_CAP, max(-BIAS_CAP, bias))
        samples++
        save(ctx)
    }

    /** Ajusta la exigencia tras cada dictamen: los fallos grandes la suben, los aciertos la bajan. */
    @Synchronized
    fun onVerdict(won: Boolean, move: Double, atr: Double) {
        penalty = if (won) {
            penalty * 0.5
        } else {
            val size = if (atr > 0) min(3.0, max(1.0, abs(move) / atr)) else 1.0
            min(0.06, penalty + 0.01 * size)
        }
    }

    /** Resumen legible de lo aprendido. */
    @Synchronized
    fun summary(): String {
        val who = if (asset.isNotEmpty()) " en $asset" else ""
        if (samples == 0) return "Aprendizaje$who: aún sin resultados propios"
        val sb = StringBuilder("Aprendizaje$who: $samples resultados")
        if (abs(bias) > 0.05) sb.append(" · corrige sesgo hacia ").append(if (bias > 0) "SUBE" else "BAJA")
        val top = (0 until N_FEATURES).sortedByDescending { abs(adj[it]) }.take(3).filter { abs(adj[it]) > 0.05 }
        if (top.isNotEmpty()) {
            sb.append("\nAjustes: ")
            sb.append(top.joinToString(" · ") { i ->
                val v = adj[i]
                NAMES[i] + if (v > 0) " más confiable" else " menos confiable"
            })
        }
        return sb.toString()
    }
}
