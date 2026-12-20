package co.santiago.senales60s

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Burbuja flotante encima de Olymp Trade. Toca para expandir; arrastra para moverla. */
class Overlay(
    private val ctx: Context,
    private val onStop: () -> Unit,
    private val onMark: (Boolean) -> Unit,
    private val onResetGhosts: () -> Unit,
    private val onToggleAuto: () -> Boolean
) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dp = ctx.resources.displayMetrics.density
    private val root = LinearLayout(ctx)
    private val header = LinearLayout(ctx)
    private val title = TextView(ctx)
    private val sub = TextView(ctx)
    private val ghostLine = TextView(ctx)
    /** v9.18: tarjeta compacta tipo escáner: etiqueta del motor, punto de Auto, bloque + sesión y aciertos de hoy. */
    private val tag = TextView(ctx)
    private val autoDot = TextView(ctx)
    private val line2 = TextView(ctx)
    private val line3 = TextView(ctx)
    private val line4 = TextView(ctx)
    /** VOTOS V1: tarjeta de votos (cada señal en verde si empuja a SUBE, rojo si empuja a BAJA). */
    private val line5 = TextView(ctx)
    private val hint = TextView(ctx)
    /** V2.5: medidor de confianza y separador fino antes de la tarjeta de votos. */
    private val meter = MeterView(ctx)
    /** V5.2: panel de cálculos en vivo (tablero digital). */
    private val calc = CalcView(ctx)
    private val divider = View(ctx)
    private var fullSub = ""
    private var fullGhost = ""
    private val details = LinearLayout(ctx)
    private val detailText = TextView(ctx)
    private val statsText = TextView(ctx)
    private val bg = GradientDrawable()
    private var expanded = false
    private var autoChip: TextView? = null
    private var added = false

    @Volatile
    var rect: Rect? = null

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
        PixelFormat.TRANSLUCENT
    )

    private fun px(v: Int): Int = (v * dp).roundToInt()

    /** v9.20: tarjeta fija arriba (no se arrastra) para que nunca quede encima del gráfico. */
    private fun fixed() = Prefs.getBool(ctx, "fijarTarjeta", false)

    /** V6.4: BURBUJA DEBAJO DEL GRÁFICO: cerrada o abierta se ubica bajo la zona de velas, sin taparlas
     *  (la app lee las velas de la pantalla: lo que tape la burbuja no lo puede ver). Abierta, el contenido se desplaza. */
    private fun docked() = Prefs.getBool(ctx, "burbujaBajoGrafico", true)
    private var dockY = 0
    private var outerMax = Int.MAX_VALUE / 4
    private val content = LinearLayout(ctx)
    private val outer = object : ScrollView(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val lim = if (docked()) outerMax else Int.MAX_VALUE / 4
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(lim, View.MeasureSpec.AT_MOST))
        }
    }

    /** Borde inferior del gráfico en píxeles de pantalla (lo envía el servicio en cada lectura). */
    fun setChartBottom(y: Int) {
        if (y <= 0 || abs(y - dockY) < px(10)) return
        dockY = y
        place()
    }

    private fun place() {
        if (!added || !docked()) return
        val hScr = ctx.resources.displayMetrics.heightPixels
        val y = (if (dockY > 0) dockY else (hScr * 0.62).roundToInt()).coerceAtMost(hScr - px(140))
        outerMax = maxOf(px(110), hScr - y - px(50))
        if (params.y != y || params.x != px(6)) { params.x = px(6); params.y = y }
        try { wm.updateViewLayout(root, params) } catch (e: Exception) { }
        outer.requestLayout()
        root.post { updateRect() }
    }

    init {
        root.orientation = LinearLayout.VERTICAL
        // V2.5: tarjeta con degradado oscuro, esquinas más suaves y borde fino del color de la decisión.
        // V5.2: estilo tablero digital: vidrio oscuro azul profundo, esquinas amplias y borde neón del color de la decisión.
        bg.cornerRadius = px(22).toFloat()
        bg.orientation = GradientDrawable.Orientation.TL_BR
        bg.colors = intArrayOf(Color.parseColor("#F00D1B2E"), Color.parseColor("#F2070D18"), Color.parseColor("#F00A1424"))
        bg.setStroke(px(2), Color.parseColor("#22E3FF"))
        root.background = bg
        root.setPadding(px(12), px(8), px(12), px(8))

        // v9.18: tarjeta compacta (≈ 62 % del ancho, arriba): no tapa los botones Arriba/Abajo ni el monto/tiempo.
        val maxW = (ctx.resources.displayMetrics.widthPixels * 0.64).roundToInt()
        header.orientation = LinearLayout.VERTICAL
        val row1 = LinearLayout(ctx)
        row1.orientation = LinearLayout.HORIZONTAL
        row1.gravity = Gravity.CENTER_VERTICAL
        title.textSize = 20f
        title.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD))
        title.letterSpacing = 0.06f
        title.setShadowLayer(px(6).toFloat(), 0f, 0f, Color.parseColor("#6622E3FF"))
        title.setTextColor(Color.WHITE)
        title.text = "Señales VOTOS"
        title.maxLines = 1
        tag.textSize = 10.5f
        tag.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        tag.setTextColor(Color.parseColor("#22E3FF"))
        tag.letterSpacing = 0.08f
        tag.setPadding(px(8), px(1), px(8), px(1))
        tag.background = GradientDrawable().apply { cornerRadius = px(9).toFloat(); setColor(Color.parseColor("#1A22E3FF")); setStroke(px(1), Color.parseColor("#8822E3FF")) }
        tag.maxLines = 1
        tag.ellipsize = android.text.TextUtils.TruncateAt.END
        autoDot.textSize = 10f
        autoDot.text = "●"
        autoDot.setTextColor(Color.parseColor("#8796AD"))
        row1.addView(title)
        row1.addView(tag, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row1.addView(autoDot)
        sub.textSize = 11f
        sub.setTextColor(Color.parseColor("#E6ECF5"))
        sub.text = "Buscando el gráfico…"
        sub.maxLines = 2
        sub.ellipsize = android.text.TextUtils.TruncateAt.END
        line2.textSize = 11f
        line2.setTextColor(Color.parseColor("#4FC3F7"))
        line2.maxLines = 1
        line2.ellipsize = android.text.TextUtils.TruncateAt.END
        line3.textSize = 10.5f
        line3.setTextColor(Color.parseColor("#C9D3E3"))
        line3.maxLines = 1
        line3.ellipsize = android.text.TextUtils.TruncateAt.END
        line4.textSize = 10f
        line4.setTextColor(Color.parseColor("#FFC54D"))
        line4.maxLines = 1
        line4.ellipsize = android.text.TextUtils.TruncateAt.END
        line5.textSize = 11f
        line5.setTextColor(Color.parseColor("#E6ECF5"))
        line5.maxLines = 2
        line5.ellipsize = android.text.TextUtils.TruncateAt.END
        line5.setLineSpacing(px(1).toFloat(), 1f)
        hint.textSize = 9f
        hint.setTextColor(Color.parseColor("#7F8EA3"))
        hint.text = if (docked()) "toca para ver el detalle · va debajo del gráfico para no tapar las velas" else if (fixed()) "toca para ver el detalle · fija arriba" else "toca para ver el detalle · arrástrala para moverla"
        for (v in listOf(sub, line2, line3, line4, line5, hint)) v.maxWidth = maxW
        header.addView(row1, LinearLayout.LayoutParams(maxW, ViewGroup.LayoutParams.WRAP_CONTENT))
        val mlp = LinearLayout.LayoutParams(maxW, ViewGroup.LayoutParams.WRAP_CONTENT); mlp.topMargin = px(3); mlp.bottomMargin = px(2)
        header.addView(meter, mlp)
        meter.visibility = View.GONE
        val clp = LinearLayout.LayoutParams(maxW, ViewGroup.LayoutParams.WRAP_CONTENT); clp.topMargin = px(4); clp.bottomMargin = px(4)
        header.addView(calc, clp)
        calc.visibility = View.GONE
        header.addView(sub)
        header.addView(line2)
        header.addView(line3)
        header.addView(line4)
        divider.setBackgroundColor(Color.parseColor("#3322E3FF"))
        val dlp = LinearLayout.LayoutParams(maxW, maxOf(1, px(1) / 2 + 1)); dlp.topMargin = px(4); dlp.bottomMargin = px(4)
        header.addView(divider, dlp)
        header.addView(line5)
        header.addView(hint)
        ghostLine.textSize = 12f
        ghostLine.setTextColor(Color.parseColor("#9FB0C7"))
        content.orientation = LinearLayout.VERTICAL
        content.addView(header)

        details.orientation = LinearLayout.VERTICAL
        details.visibility = View.GONE
        detailText.textSize = 12f
        detailText.setTextColor(Color.parseColor("#E6ECF5"))
        detailText.setPadding(0, px(6), 0, px(6))
        statsText.textSize = 12f
        statsText.setTextColor(Color.parseColor("#9FB0C7"))

        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, px(8), 0, 0)
        row.addView(chip("Gané", "#2FBF8F") { onMark(true) })
        row.addView(chip("Perdí", "#F0596B") { onMark(false) })
        row.addView(chip("Reiniciar", "#6EA8FF") { onResetGhosts() })
        row.addView(chip("Apagar", "#8796AD") { onStop() })
        details.addView(row)
        val row2 = LinearLayout(ctx)
        row2.orientation = LinearLayout.HORIZONTAL
        row2.setPadding(0, px(6), 0, 0)
        val ac = chip("Auto: APAGADO", "#C9D3E3") { setAutoState(onToggleAuto()) }
        autoChip = ac
        row2.addView(ac)
        details.addView(row2)
        // v9.15: los botones (Apagar, Auto…) van ARRIBA y el texto largo en una caja con desplazamiento y altura máxima
        // (35 % de la pantalla). Antes el panel crecía más que la pantalla: tapaba el gráfico y los botones de Olymp
        // y "Apagar" quedaba fuera de la pantalla.
        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.35).roundToInt()
        val scroll = object : ScrollView(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(if (docked()) Int.MAX_VALUE / 4 else maxH, View.MeasureSpec.AT_MOST))
            }
        }
        val texts = LinearLayout(ctx)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(ghostLine)
        texts.addView(detailText)
        texts.addView(statsText)
        scroll.addView(texts)
        scroll.setOnTouchListener { _, _ -> tocando(); scheduleCollapse(); false }
        details.addView(scroll)
        content.addView(details)
        outer.isVerticalScrollBarEnabled = false
        outer.setOnTouchListener { _, _ -> tocando(); scheduleCollapse(); false }
        outer.addView(content)
        root.addView(outer)

        params.gravity = Gravity.TOP or Gravity.START
        params.x = px(8)
        params.y = (ctx.resources.displayMetrics.heightPixels * 0.09).roundToInt()
        setupDrag()
    }

    private fun chip(label: String, color: String, action: () -> Unit): TextView {
        val t = TextView(ctx)
        t.text = label
        t.textSize = 13f
        t.setTextColor(Color.parseColor(color))
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        val d = GradientDrawable()
        d.cornerRadius = px(14).toFloat()
        d.setColor((Color.parseColor(color) and 0x00FFFFFF) or 0x24000000)
        d.setStroke(px(1), Color.parseColor(color))
        t.background = d
        t.setPadding(px(10), px(7), px(10), px(7))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginEnd = px(6)
        t.layoutParams = lp
        t.setOnClickListener { scheduleCollapse(); action() }
        return t
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDrag() {
        var sx = 0f
        var sy = 0f
        var startX = 0
        var startY = 0
        var moved = false
        val slop = px(6).toFloat()
        header.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX
                    sy = e.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx
                    val dy = e.rawY - sy
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved && added && !fixed() && !docked()) {
                        params.x = startX + dx.roundToInt()
                        params.y = startY + dy.roundToInt()
                        wm.updateViewLayout(root, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved || fixed()) toggle()
                    root.post { updateRect() }
                    true
                }
                else -> false
            }
        }
    }

    private val collapseRunnable = Runnable { if (expanded) toggle() }

    /** v9.15: el panel abierto se cierra solo a los 20 s sin tocarlo, para no tapar el gráfico mientras opera. */
    private fun scheduleCollapse() {
        root.removeCallbacks(collapseRunnable)
        if (expanded) root.postDelayed(collapseRunnable, 20_000L)
    }

    private var ultDetalle = ""
    private var ultStats = ""
    private fun toggle() {
        expanded = !expanded
        if (expanded) { detailText.poner(corto(ultDetalle, 5_000)); statsText.poner(corto(ultStats, 5_000)) }
        details.visibility = if (expanded) View.VISIBLE else View.GONE
        hint.visibility = View.GONE
        applyTexts()
        scheduleCollapse()
        root.post {
            if (docked()) { place(); outer.scrollTo(0, 0); return@post }
            // Que la burbuja abierta no se salga por abajo de la pantalla.
            if (added && !expanded && fixed()) {
                val y0 = (ctx.resources.displayMetrics.heightPixels * 0.09).roundToInt()
                if (params.y != y0 || params.x != px(8)) {
                    params.y = y0; params.x = px(8)
                    try { wm.updateViewLayout(root, params) } catch (e: Exception) { }
                }
            }
            if (added && expanded) {
                val screenH = ctx.resources.displayMetrics.heightPixels
                val bottom = params.y + root.height
                if (bottom > screenH - px(8)) {
                    params.y = maxOf(px(8), screenH - px(8) - root.height)
                    try { wm.updateViewLayout(root, params) } catch (e: Exception) { }
                }
            }
            updateRect()
        }
    }

    private fun updateRect() {
        if (!added) return
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        rect = Rect(loc[0], loc[1], loc[0] + root.width, loc[1] + root.height)
    }

    fun setAutoState(on: Boolean) {
        val c = autoChip ?: return
        c.text = if (on) "Auto: ENCENDIDO (toca para apagar)" else "Auto: APAGADO (toca para encender)"
        val col = Color.parseColor(if (on) "#2BFFA8" else "#8796AD")
        val d = GradientDrawable()
        d.cornerRadius = px(14).toFloat()
        d.setColor((col and 0x00FFFFFF) or 0x24000000)
        d.setStroke(px(1), col)
        c.background = d
        c.setTextColor(col)
        autoDot.setTextColor(Color.parseColor(if (on) "#2FBF8F" else "#8796AD"))
    }

    /** Mientras la app toca un botón, la burbuja deja pasar los toques. */
    fun setPassThrough(on: Boolean) {
        if (!added) return
        params.flags = if (on) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        try {
            wm.updateViewLayout(root, params)
        } catch (e: Exception) {
        }
    }

    fun show() {
        try {
            wm.addView(root, params)
            added = true
            root.post { place(); updateRect() }
        } catch (e: Exception) {
            added = false
        }
    }

    fun hide() {
        if (!added) return
        try {
            wm.removeView(root)
        } catch (e: Exception) {
        }
        added = false
        rect = null
    }

    // ---- V7.27 · FLUIDEZ: la tarjeta no se repinta mientras se toca o desplaza (eso causaba "la aplicación no responde")
    // y solo cambia los textos que cambiaron.
    @Volatile private var ultimoToque = 0L
    private var ultimoRender = 0L
    private var pendiente: (() -> Unit)? = null
    private val flush = Runnable { val p = pendiente; pendiente = null; p?.invoke() }
    fun tocando() { ultimoToque = android.os.SystemClock.uptimeMillis() }
    private fun TextView.poner(s: CharSequence) { if (text.toString() != s.toString()) text = s }
    private fun corto(s: String, max: Int) = if (s.length <= max) s else s.substring(0, max) + "\n…"

    fun render(titleText: String, color: String, subText: String, ghostText: String, detail: String, stats: String,
               tagText: String = "", card2: String = "", card3: String = "", card4: String = "", votes: CharSequence = "",
               meterVals: FloatArray? = null, meterLabel: String = "") {
        // V7.27: se pinta de inmediato como antes; solo se aplaza mientras se está tocando o desplazando la tarjeta.
        val hacer = { renderAhora(titleText, color, subText, ghostText, detail, stats, tagText, card2, card3, card4, votes, meterVals, meterLabel) }
        if (android.os.SystemClock.uptimeMillis() - ultimoToque >= 1_500L) { root.removeCallbacks(flush); pendiente = null; hacer() }
        else { pendiente = hacer; root.removeCallbacks(flush); root.postDelayed(flush, 500L) }
    }

    private var ultColor = ""
    private fun renderAhora(titleText: String, color: String, subText: String, ghostText: String, detail: String, stats: String,
               tagText: String, card2: String, card3: String, card4: String, votes: CharSequence,
               meterVals: FloatArray?, meterLabel: String) {
        if (android.os.SystemClock.uptimeMillis() - ultimoToque < 1_500L) { pendiente = { renderAhora(titleText, color, subText, ghostText, detail, stats, tagText, card2, card3, card4, votes, meterVals, meterLabel) }; root.removeCallbacks(flush); root.postDelayed(flush, 500L); return }
        ultimoRender = android.os.SystemClock.uptimeMillis()
        if (meterVals != null && meterVals.size == 3) {
            meter.visibility = View.VISIBLE
            meter.set(meterVals[0].toInt(), meterVals[1], meterVals[2], meterLabel)
        } else meter.visibility = View.GONE
        title.poner(titleText)
        if (color != ultColor) { ultColor = color; title.setTextColor(Color.parseColor(color)); bg.setStroke(px(1) + px(1) / 2, Color.parseColor(color)) }
        fullSub = subText
        fullGhost = ghostText
        tag.poner(tagText)
        line2.poner(card2)
        line3.poner(card3)
        line4.poner(card4)
        line5.poner(votes)
        line5.visibility = if (votes.isEmpty()) View.GONE else View.VISIBLE
        divider.visibility = line5.visibility
        // el detalle y las estadísticas solo se pintan con la tarjeta abierta (cerrada no se ven) y con un tope de largo
        ultDetalle = detail; ultStats = stats
        if (expanded) { detailText.poner(corto(detail, 5_000)); statsText.poner(corto(stats, 5_000)) }
        applyTexts()
        updateRect()
    }


    /** V5.2: actualiza el panel de cálculos en vivo. */
    private var ultCalc = 0L
    fun setCalc(st: CalcView.State) {
        val ahora = android.os.SystemClock.uptimeMillis()
        if (ahora - ultimoToque < 1_500L || ahora - ultCalc < 0L) return
        ultCalc = ahora
        calc.visibility = View.VISIBLE
        calc.set(st)
    }

    /** Cerrada: el texto corto (2 renglones). Abierta: el texto completo y las fantasmas arriba del detalle. */
    private fun applyTexts() {
        // V4.0: cerrada = título + medidor + 1 renglón de estado + 2 de decisión; el resto solo abierta (no tapa el gráfico).
        sub.maxLines = 1
        calc.full = expanded
        line5.maxLines = if (expanded) 16 else 2
        val vis = if (expanded) View.VISIBLE else View.GONE
        line2.visibility = if (line2.text.isEmpty()) View.GONE else vis
        line3.visibility = if (line3.text.isEmpty()) View.GONE else vis
        line4.visibility = if (line4.text.isEmpty()) View.GONE else vis
        sub.poner(if (expanded) fullSub.substringBefore("\n") else fullSub)
        ghostLine.poner(if (expanded) (fullSub + "\n" + fullGhost) else fullGhost)
    }
}
