package co.santiago.senales60s

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

/**
 * V2.5 · MEDIDOR DE CONFIANZA de la burbuja: barra redondeada con la confianza de la decisión (acierto medido de la
 * estrategia elegida o puntaje de votos), una marca blanca en el mínimo para operar y el texto a la derecha.
 * Verde si apunta a SUBE, rojo si apunta a BAJA, gris sin dirección. Se dibuja solo cuando cambia (sin costo en el toque).
 */
class MeterView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#26324A") }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 2f * ctx.resources.displayMetrics.density }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E6ECF5"); textSize = 10.5f * ctx.resources.displayMetrics.scaledDensity; isFakeBoldText = true }
    private val rf = RectF()
    private var dir = 0; private var p = 0.5f; private var thr = 0.55f; private var label = ""

    /** p y thr en 0–1. La escala va de 40 % a 80 % para que las diferencias chicas se vean. */
    fun set(dir: Int, p: Float, thr: Float, label: String) {
        if (dir == this.dir && kotlin.math.abs(p - this.p) < 0.002f && thr == this.thr && label == this.label) return
        this.dir = dir; this.p = p; this.thr = thr; this.label = label
        invalidate()
    }

    private fun xOf(v: Float, w: Float) = ((v - 0.40f) / 0.40f).coerceIn(0f, 1f) * w

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (16 * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        val tw = txt.measureText(label) + 8 * d
        val bw = (width - tw).coerceAtLeast(40 * d)
        val h = 7 * d; val top = (height - h) / 2f; val r = h / 2
        rf.set(0f, top, bw, top + h); c.drawRoundRect(rf, r, r, track)
        val (c0, c1) = when { dir > 0 -> Pair("#1E8F6A", "#3BE0A5"); dir < 0 -> Pair("#A93246", "#FF7083"); else -> Pair("#4A566B", "#8796AD") }
        fill.shader = LinearGradient(0f, 0f, bw, 0f, Color.parseColor(c0), Color.parseColor(c1), Shader.TileMode.CLAMP)
        rf.set(0f, top, xOf(p, bw).coerceAtLeast(h), top + h); c.drawRoundRect(rf, r, r, fill)
        val tx = xOf(thr, bw); c.drawLine(tx, top - 2 * d, tx, top + h + 2 * d, tick)
        c.drawText(label, bw + 6 * d, height / 2f - (txt.ascent() + txt.descent()) / 2, txt)
    }
}
