package co.santiago.senales60s

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * V8.4 · CAPA VISUAL IA: dibuja sobre el gráfico lo que el bot está viendo (velas numeradas, patrones, línea de
 * tendencia con sus toques, soporte, techo y cuánto recorrido le queda). Ventana transparente que no recibe toques.
 * Colores elegidos para que el lector de velas NO los confunda con velas (nada de verde 115–185° ni rojo 318–12°),
 * y nada se dibuja sobre el eje de precios ni debajo de la tarjeta.
 */
class CapaIA(private val ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var added = false
    private val dens = ctx.resources.displayMetrics.scaledDensity

    class Datos(
        val velas: List<Candle>, val a: Double, val b: Double, val res: AnalisisVisual.Resultado?, val region: Rect,
        val capW: Int, val capH: Int, val realW: Int, val realH: Int, val zonaX: Int, val excluir: Rect?, val modo: Int
    )
    @Volatile private var d: Datos? = null

    companion object {
        const val MODO_PLEGADA = 0; const val MODO_VELAS = 1; const val MODO_TENDENCIA = 2; const val MODO_DICTAMEN = 3; const val MODO_TODO = 4
        val CYAN = 0xFF38BDF8.toInt(); val LIMA = 0xFFA3E635.toInt(); val NARANJA = 0xFFFB923C.toInt()
        val AMBAR = 0xFFFBBF24.toInt(); val BLANCO = 0xFFF4F4F5.toInt(); val FONDO = 0xE6090C12.toInt()
    }

    private val linea = Paint().apply { isAntiAlias = true; style = Paint.Style.STROKE; strokeWidth = 2.5f }
    private val punteada = Paint().apply { isAntiAlias = true; style = Paint.Style.STROKE; strokeWidth = 3f; pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f) }
    private val relleno = Paint().apply { isAntiAlias = true; style = Paint.Style.FILL }
    private val texto = Paint().apply { isAntiAlias = true; typeface = android.graphics.Typeface.MONOSPACE }
    private val loc = IntArray(2)

    private val view = object : View(ctx) {
        override fun onDraw(c: Canvas) {
            val dd = d ?: return
            val v = dd.velas; if (v.size < 3) return
            getLocationOnScreen(loc)
            c.translate(-loc[0].toFloat(), -loc[1].toFloat())
            val sx = dd.realW.toFloat() / dd.capW; val sy = dd.realH.toFloat() / dd.capH
            dd.excluir?.let { r -> try { c.clipOutRect(r) } catch (e: Exception) { } }
            if (dd.zonaX > 0) try { c.clipOutRect(dd.zonaX * sx, -10000f, 100000f, 100000f) } catch (e: Exception) { }
            val X = { x: Double -> (x * sx).toFloat() }
            val Y = { p: Double -> (((p - dd.a) / dd.b) * sy).toFloat() }
            val r = dd.res
            val ancho = if (v.size >= 2) (v[v.size - 1].x0 - v[v.size - 2].x0).toDouble() else 10.0
            val xc = { i: Int -> (v[i].x0 + v[i].x1) / 2.0 }
            val ult = v.size - 1
            val reg = dd.region
            val modo = dd.modo
            fun t(s: String, x: Float, y: Float, col: Int, sp: Float, centro: Boolean = false, caja: Boolean = false) {
                texto.textSize = sp * dens * (if (modo == MODO_TODO) 0.72f else 1f); texto.color = col
                val w = texto.measureText(s)
                val x0 = if (centro) x - w / 2 else x
                if (caja) { relleno.color = if (modo == MODO_TODO) 0x99090C12.toInt() else FONDO; c.drawRoundRect(RectF(x0 - 6, y - texto.textSize, x0 + w + 6, y + texto.textSize * 0.35f), 8f, 8f, relleno)
                    linea.color = col; linea.strokeWidth = 1.5f; c.drawRoundRect(RectF(x0 - 6, y - texto.textSize, x0 + w + 6, y + texto.textSize * 0.35f), 8f, 8f, linea) }
                c.drawText(s, x0, y, texto)
            }
            fun esquinas(l: Float, tp: Float, rr: Float, bt: Float, col: Int) {
                val L = 9f; linea.color = col; linea.strokeWidth = 2.5f
                c.drawLine(l, tp, l + L, tp, linea); c.drawLine(l, tp, l, tp + L, linea)
                c.drawLine(rr, tp, rr - L, tp, linea); c.drawLine(rr, tp, rr, tp + L, linea)
                c.drawLine(l, bt, l + L, bt, linea); c.drawLine(l, bt, l, bt - L, linea)
                c.drawLine(rr, bt, rr - L, bt, linea); c.drawLine(rr, bt, rr, bt - L, linea)
            }
            // línea de escaneo (se mueve sola: muestra que está mirando)
            if (modo != MODO_DICTAMEN) {
                val span = max(1, reg.width()); val pos = reg.left + ((System.currentTimeMillis() / 6) % span)
                for (k in 0 until 14) { linea.color = (CYAN and 0x00FFFFFF) or ((90 - k * 6).coerceAtLeast(0) shl 24); linea.strokeWidth = 1.5f
                    c.drawLine(X(pos - k * 1.0), reg.top * sy, X(pos - k * 1.0), reg.bottom * sy, linea) }
                linea.color = CYAN; linea.strokeWidth = 2f; c.drawLine(X(pos.toDouble()), reg.top * sy, X(pos.toDouble()), reg.bottom * sy, linea)
            }
            if (r == null) { postInvalidateDelayed(60); return }
            val off = v.size - 1 - r.velas.last().idx   // por si la lista de velas cambió de largo
            // velas numeradas
            if (modo == MODO_VELAS || modo == MODO_DICTAMEN || modo == MODO_PLEGADA || modo == MODO_TODO) {
                val lista = if (modo == MODO_VELAS || modo == MODO_TODO) r.velas else listOf(r.velas.last())
                for ((k, iv) in lista.withIndex()) {
                    val i = iv.idx + off; if (i !in v.indices) continue
                    val col = if (iv.dir > 0) LIMA else if (iv.dir < 0) NARANJA else BLANCO
                    esquinas(X(v[i].x0 - 3.0), v[i].highY * sy - 5, X(v[i].x1 + 3.0), v[i].lowY * sy + 5, col)
                    if (modo == MODO_VELAS || modo == MODO_TODO) {
                        val num = r.velas.size - lista.size + k + 1
                        val cy = min(reg.bottom * sy - 14 * dens, v[i].lowY * sy + (18 + (k % 2) * 18) * dens)
                        linea.color = col; linea.strokeWidth = 1f; c.drawLine(X(xc(i)), v[i].lowY * sy + 6, X(xc(i)), cy - (if (modo == MODO_TODO) 6 else 9) * dens, linea)
                        relleno.color = FONDO; c.drawCircle(X(xc(i)), cy, (if (modo == MODO_TODO) 6 else 9) * dens, relleno)
                        linea.strokeWidth = 2f; c.drawCircle(X(xc(i)), cy, (if (modo == MODO_TODO) 6 else 9) * dens, linea)
                        t("$num", X(xc(i)), cy + 4 * dens, BLANCO, 10f, centro = true)
                    }
                }
                val u = r.velas.last()
                if (u.patron.isNotEmpty()) { val i = u.idx + off
                    if (i in v.indices) t(u.patron, X(v[i].x1 + ancho * 0.8), v[i].lowY * sy + 22 * dens, AMBAR, 11f, caja = true) }
            }
            // tendencia, canal, toques, soporte, techo y recorrido
            if (modo == MODO_TENDENCIA || modo == MODO_DICTAMEN || modo == MODO_PLEGADA || modo == MODO_TODO) {
                val tenue = modo != MODO_TENDENCIA && modo != MODO_TODO
                if (r.hayLinea) {
                    val i0 = r.lineaIdxA + off; val i1 = ult + 4
                    val x0 = xc(i0.coerceIn(0, ult)); val x1 = xc(ult) + ancho * 4
                    punteada.color = if (tenue) (CYAN and 0x00FFFFFF) or (0x88 shl 24) else CYAN
                    c.drawLine(X(x0), Y(r.lineaEn(i0 - off)), X(x1), Y(r.lineaEn(i1 - off)), punteada)
                    if (!tenue && modo != MODO_TODO) {
                        punteada.color = (CYAN and 0x00FFFFFF) or (0x70 shl 24)
                        c.drawLine(X(x0), Y(r.lineaEn(i0 - off) + r.canalOff), X(x1), Y(r.lineaEn(i1 - off) + r.canalOff), punteada)
                        for (ti in r.toques) { val i = ti + off; if (i !in v.indices) continue
                            val yy = Y(r.lineaEn(ti)); linea.color = LIMA; linea.strokeWidth = 2.5f
                            c.drawCircle(X(xc(i)), yy, 8 * dens, linea); t("✓", X(xc(i)), yy - 12 * dens, LIMA, 12f, centro = true) }
                        val im = ((r.lineaIdxA + off + ult) / 2).coerceIn(0, ult)
                        val lab = "TENDENCIA ${r.tendTxt}"
                        val sub = if (r.respeta) "respetada ${r.toques.size} de ${r.toques.size} toques" else if (r.rota) "ROTA: el precio la cruzó" else "${r.toques.size} toques"
                        val ly = Y(r.lineaEn(im - off)) + (if (r.tendencia < 0) -28 else 34) * dens
                        t(lab, X(xc(im)), ly, CYAN, 12f); t(sub, X(xc(im)), ly + 15 * dens, BLANCO, 10f)
                    }
                }
                // soporte
                val ys = Y(r.soporte); val banda = max(4f, ((0.08 * r.atr / dd.b) * sy).toFloat().let { if (it < 0) -it else it })
                relleno.color = (LIMA and 0x00FFFFFF) or ((if (tenue) 0x22 else 0x38) shl 24)
                c.drawRect(reg.left * sx, ys - banda, dd.zonaX * sx, ys + banda, relleno)
                linea.color = (LIMA and 0x00FFFFFF) or (0xCC shl 24); linea.strokeWidth = 2f
                c.drawLine(reg.left * sx, ys - banda, dd.zonaX * sx, ys - banda, linea)
                if (!tenue && modo != MODO_TODO) t("SOPORTE " + String.format(Locale.US, "%.2f", r.soporte).replace('.', ','), reg.left * sx + 8, ys + banda + 14 * dens, LIMA, 10f)
                if (modo == MODO_TENDENCIA || modo == MODO_TODO) {
                    val ax = X(min(xc(ult) + ancho * 2.2, dd.zonaX - ancho * 1.5))
                    val yp = Y(r.velas.last().let { iv -> v[iv.idx + off].let { dd.a + dd.b * it.closeY } })
                    flecha(c, ax, yp, ys - banda, NARANJA)
                    flecha(c, ax + 14 * dens, yp, Y(r.techo), LIMA)
                    val bx = X(min(xc(ult) - ancho * 9, xc(ult)))
                    val by = min(reg.bottom * sy - 30 * dens, ys + banda + 34 * dens)
                    if (modo != MODO_TODO) t("▼ abajo  " + f2(r.recAbajo) + "  hasta soporte", bx, by, NARANJA, 10f, caja = true)
                    if (modo != MODO_TODO) t("▲ arriba " + f2(r.recArriba) + "  hasta techo", bx, by + 20 * dens, LIMA, 10f, caja = true)
                }
            }
            // V8.5.5 · TODO EN UNO: velas + tendencia + dictamen en el mismo gráfico
            if (modo == MODO_TODO && r.dictTxt.isNotEmpty()) {
                val col = if (r.dictamen > 0) LIMA else if (r.dictamen < 0) NARANJA else BLANCO
                val dx = reg.left * sx + 6; val dy = reg.top * sy + 12 * dens
                t("DICT " + r.dictTxt + " · TEND " + r.tendTxt + " · VELAS " + r.velas.count { it.dir > 0 } + "▲" + r.velas.count { it.dir < 0 } + "▼ · SOP " + f2(r.soporte), dx, dy, col, 10f, caja = true)
                if (r.dictMotivo.isNotEmpty()) t(r.dictMotivo.take(60), dx, dy + 13 * dens, BLANCO, 9f)
                t("RADAR · techo " + f2(r.techo) + " · ATR " + f2(r.atr), dx, dy + 26 * dens, BLANCO, 9f)
                t((if (r.dictamen > 0) r.planSube else if (r.dictamen < 0) r.planBaja else "Esperar confirmación").take(65), dx, dy + 39 * dens, col, 9f, caja = true)
            }
            postInvalidateDelayed(60)
        }
    }

    private fun f2(v: Double) = String.format(Locale.US, "%.2f", v).replace('.', ',')

    private fun flecha(c: Canvas, x: Float, y0: Float, y1: Float, col: Int) {
        linea.color = col; linea.strokeWidth = 3.5f; c.drawLine(x, y0, x, y1, linea)
        val dir = if (y1 > y0) 1 else -1; val s = 9 * dens
        val p = Path(); p.moveTo(x - s * 0.7f, y1 - dir * s); p.lineTo(x + s * 0.7f, y1 - dir * s); p.lineTo(x, y1); p.close()
        relleno.color = col; c.drawPath(p, relleno)
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    fun mostrar() { if (added) return; try { wm.addView(view, params); added = true } catch (e: Exception) { } }
    fun quitar() { if (!added) return; try { wm.removeView(view) } catch (e: Exception) { }; added = false }
    fun actualizar(nuevo: Datos?) { d = nuevo; if (added) view.invalidate() }
    /** Un instante invisible durante un toque automático. */
    fun ocultarParaToque() { if (!added) return; view.alpha = 0f; view.postDelayed({ view.alpha = 1f }, 1_200L) }
}
