package co.santiago.senales60s

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.sign

/**
 * V8.0 · VENCIMIENTOS EN FANTASMA. Cada 15 s, la mejor dirección que propone el motor (opere o no) se mide a la vez a
 * 30, 60, 90, 120, 180 y 300 s. No cambia nada en Olymp: solo informa qué vencimiento le habría ido mejor al motor.
 * Se lleva la sesión y el acumulado (persistido).
 */
class HorizontesV8 {
    companion object { val HS = intArrayOf(30, 60, 90, 120, 180, 300) }
    private class P(val t: Long, val dir: Int, var ent: Double = Double.NaN, var hecho: Int = 0)
    private val pend = ArrayList<P>()
    val gS = IntArray(HS.size); val nS = IntArray(HS.size)
    val gT = IntArray(HS.size); val nT = IntArray(HS.size)
    private var ultT = 0L
    /** V8.0.1 · las operaciones REALES (las que Olymp abrió), medidas por precio desde su entrada a cada vencimiento:
     *  dice si esas mismas entradas habrían ganado más con otro vencimiento. */
    private val pendR = ArrayList<P>()
    val gR = IntArray(HS.size); val nR = IntArray(HS.size)
    val gRT = IntArray(HS.size); val nRT = IntArray(HS.size)

    @Synchronized fun anotarReal(t: Long, dir: Int, ent: Double) {
        if (dir == 0) return
        pendR.add(P(t, dir, if (ent.isFinite()) ent else Double.NaN)); if (pendR.size > 100) pendR.removeAt(0)
    }
    private fun medir(lista: ArrayList<P>, t: Long, x: Double, latMs: Long, g1: IntArray, n1: IntArray, g2: IntArray, n2: IntArray) {
        val it = lista.iterator()
        while (it.hasNext()) { val p = it.next()
            if (p.ent.isNaN()) { if (t >= p.t + latMs) p.ent = x; continue }
            for (k in HS.indices) { val bit = 1 shl k
                if (p.hecho and bit != 0 || t < p.t + latMs + HS[k] * 1000L) continue
                p.hecho = p.hecho or bit
                if (x == p.ent) continue
                val g = sign(x - p.ent).toInt() == p.dir
                n1[k]++; n2[k]++; if (g) { g1[k]++; g2[k]++ }
            }
            if (p.hecho == (1 shl HS.size) - 1) it.remove()
        }
    }

    @Synchronized fun anotar(t: Long, dir: Int) {
        if (dir == 0 || t - ultT < 15_000L) return
        ultT = t; pend.add(P(t, dir)); if (pend.size > 200) pend.removeAt(0)
    }
    @Synchronized fun tick(t: Long, x: Double, latMs: Long) {
        medir(pend, t, x, latMs, gS, nS, gT, nT)
        medir(pendR, t, x, 0L, gR, nR, gRT, nRT)
    }
    @Synchronized fun texto(): String {
        if (nS.sum() == 0) return "📏 Vencimientos en fantasma: midiendo"
        return "📏 Fantasma por vencimiento (sesión): " + HS.indices.filter { nS[it] >= 5 }.joinToString(" · ") {
            String.format(Locale.US, "%d s %.0f %%", HS[it], 100.0 * gS[it] / nS[it]) }
    }
    @Synchronized fun textoReal(): String {
        if (nR.sum() == 0) return ""
        return "📏 Tus operaciones reales medidas a (sesión): " + HS.indices.filter { nR[it] >= 1 }.joinToString(" · ") {
            String.format(Locale.US, "%d s %d/%d", HS[it], gR[it], nR[it]) }
    }
    @Synchronized fun resumenRealCsv(t: Long): String = "$t," + HS.indices.joinToString(",") { "${gR[it]}/${nR[it]}" } + "," + HS.indices.joinToString(",") { "${gRT[it]}/${nRT[it]}" }
    @Synchronized fun resumenCsv(t: Long): String = "$t," + HS.indices.joinToString(",") { "${gS[it]}/${nS[it]}" } + "," + HS.indices.joinToString(",") { "${gT[it]}/${nT[it]}" }
    @Synchronized fun toJson(): JSONObject = JSONObject().put("g", JSONArray(gT.toList())).put("n", JSONArray(nT.toList()))
        .put("gr", JSONArray(gRT.toList())).put("nr", JSONArray(nRT.toList()))
    @Synchronized fun fromJson(o: JSONObject) {
        o.optJSONArray("g")?.let { for (k in 0 until minOf(it.length(), HS.size)) gT[k] = it.getInt(k) }
        o.optJSONArray("n")?.let { for (k in 0 until minOf(it.length(), HS.size)) nT[k] = it.getInt(k) }
        o.optJSONArray("gr")?.let { for (k in 0 until minOf(it.length(), HS.size)) gRT[k] = it.getInt(k) }
        o.optJSONArray("nr")?.let { for (k in 0 until minOf(it.length(), HS.size)) nRT[k] = it.getInt(k) }
    }
}
