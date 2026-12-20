package co.santiago.senales60s

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * v9.13 · Ventana transparente a pantalla completa que dibuja la capa visual (VisionPlan) sobre Olymp.
 * No recibe toques (FLAG_NOT_TOUCHABLE): los dedos y los toques automáticos pasan directo a Olymp.
 * Líneas sin suavizado y en colores que el lector de velas ignora; ver VisionPlan.
 */
class VisionOverlay(private val ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var added = false
    @Volatile private var plan = VisionPlan.Plan.EMPTY
    @Volatile private var capW = 1
    @Volatile private var capH = 1
    @Volatile private var realW = 1
    @Volatile private var realH = 1
    private val loc = IntArray(2)
    private val density = ctx.resources.displayMetrics.scaledDensity

    private val linePaint = Paint().apply { isAntiAlias = false; style = Paint.Style.STROKE; strokeWidth = 0f }
    private val dashPaint = Paint().apply { isAntiAlias = false; style = Paint.Style.STROKE; strokeWidth = 0f; pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f) }
    private val textPaint = Paint().apply { isAntiAlias = true }
    private val panelPaint = Paint().apply { isAntiAlias = false; style = Paint.Style.FILL }

    /** V5.0.1: zona de la burbuja (pantalla real); ahí no se dibuja para no tapar su texto. */
    @Volatile var exclude: android.graphics.Rect? = null
    /** V7.27 · ZONA DE LECTURA: desde esta x (coordenadas de captura) hacia la derecha están el eje y la etiqueta del precio.
     *  Ahí no se dibuja NADA: lo que la capa pinta ahí lo vuelve a leer el OCR y daña el precio y la escala. */
    @Volatile var zonaLecturaX: Int = -1

    private val view = object : View(ctx) {
        override fun onDraw(c: Canvas) {
            val p = plan
            if (p.lines.isEmpty() && p.texts.isEmpty() && p.rects.isEmpty()) return
            // Coordenadas de captura → pantalla real, descontando dónde quedó esta ventana (barra de estado, muesca).
            getLocationOnScreen(loc)
            c.translate(-loc[0].toFloat(), -loc[1].toFloat())
            exclude?.let { r -> if (!r.isEmpty) try { c.clipOutRect(r) } catch (e: Exception) { } }
            val sx = realW.toFloat() / capW
            if (zonaLecturaX > 0) try { c.clipOutRect(zonaLecturaX * sx, -10000f, 100000f, 100000f) } catch (e: Exception) { }
            val sy = realH.toFloat() / capH
            // Panel de texto: renglones apilados con la altura real de la letra, recortados al ancho del panel.
            val panelTexts = p.texts.filter { it.panelLine >= 0 }.sortedBy { it.panelLine }
            val pad = 4f * density
            for (pn in p.panels) {
                var hgt = pad
                for (t in panelTexts) { textPaint.textSize = t.sizeSp * density; hgt += textPaint.fontSpacing }
                panelPaint.color = pn.color
                c.drawRect(pn.left * sx, pn.top * sy, pn.right * sx, pn.top * sy + hgt + pad, panelPaint)
                var y = pn.top * sy + pad
                val maxW = (pn.right - pn.left) * sx - 2 * pad
                for (t in panelTexts) {
                    textPaint.color = t.color
                    textPaint.textSize = t.sizeSp * density
                    y += textPaint.fontSpacing
                    val n = textPaint.breakText(t.text, true, maxW, null)
                    c.drawText(t.text, 0, n, pn.left * sx + pad, y - textPaint.descent(), textPaint)
                }
            }
            for (r in p.rects) { panelPaint.color = r.color; c.drawRect(r.left * sx, r.top * sy, r.right * sx, r.bottom * sy, panelPaint) }
            for (l in p.lines) {
                val paint = if (l.dashed) dashPaint else linePaint
                paint.color = l.color
                c.drawLine(l.x0 * sx, l.y0 * sy, l.x1 * sx, l.y1 * sy, paint)
            }
            for (t in p.texts.filter { it.panelLine < 0 }) {
                textPaint.color = t.color
                textPaint.textSize = t.sizeSp * density
                c.drawText(t.text, t.x * sx, t.y * sy, textPaint)
            }
        }
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    fun show() {
        if (added) return
        try { wm.addView(view, params); added = true } catch (e: Exception) { }
    }

    fun hide() {
        if (!added) return
        try { wm.removeView(view) } catch (e: Exception) { }
        added = false
    }

    val isShown: Boolean get() = added

    /** Llamar desde el hilo principal. */
    fun update(p: VisionPlan.Plan, w: Int, h: Int, rw: Int, rh: Int) {
        plan = p; capW = maxOf(1, w); capH = maxOf(1, h); realW = maxOf(1, rw); realH = maxOf(1, rh)
        if (added) view.invalidate()
    }
}
