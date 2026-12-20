package co.santiago.senales60s

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import java.util.Locale
import kotlin.math.abs

/**
 * V5.2 · PANEL DE CÁLCULOS EN VIVO (estilo tablero digital).
 *
 * Muestra lo que la app está calculando en cada lectura, sin texto largo:
 *  1. PRECIO actual (dígitos), de dónde salió (EXACTO = etiqueta de Olymp / VELA = píxeles), ATR, vela, vencimiento, payout.
 *  2. MOVIMIENTO del último minuto en velas: regla de −4 a +4 con la zona plana, las zonas de rebote y las de movimiento muy
 *     fuerte; dos marcas (● 60 s, ◆ 30 s) y a la derecha lo que concluye (REBOTE ▲/▼, PLANO, FUERTE).
 *  3. VOTOS: una barra por voto con lo que aporta (verde empuja a SUBE, roja a BAJA, altura = peso real) y el veredicto.
 *  4. (Abierto) ESTRATEGIAS: qué dice cada una ahora, su acierto real en esta vela y cuál eligió.
 *  5. (Abierto) TESTER: proyección a 30 y 60 s con su acierto medido.
 */
class CalcView(ctx: Context) : View(ctx) {
    class State(
        val price: Double?, val exact: Boolean, val exactPct: Int, val decimals: Int,
        val atr: Double, val vela: Int, val venc: Int, val payout: Int,
        val m60: Double?, val m30: Double?, val rebOn: Boolean, val rebMin: Double, val rebMax: Double,
        val voteNames: Array<String>, val contrib: DoubleArray, val voteDir: Int, val voteConf: Double, val thr: Double,
        val armNames: Array<String>, val armSig: IntArray, val armAcc: DoubleArray, val armN: DoubleArray, val chosen: Int,
        val p30: Double?, val p60: Double?, val tAcc: Double, val tN: Double
    )

    private val d = ctx.resources.displayMetrics.density
    private val sd = ctx.resources.displayMetrics.scaledDensity
    var full = false
        set(v) { if (field != v) { field = v; requestLayout(); invalidate() } }
    private var s: State? = null

    private val CYAN = Color.parseColor("#22E3FF")
    private val GREEN = Color.parseColor("#2BFFA8")
    private val RED = Color.parseColor("#FF4D6D")
    private val AMBER = Color.parseColor("#FFC54D")
    private val MUTED = Color.parseColor("#6F83A3")
    private val TEXT = Color.parseColor("#E8F1FF")
    private val GRID = Color.parseColor("#1E2C45")

    private val mono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rf = RectF()
    private val path = Path()

    fun set(st: State) { s = st; invalidate() }

    private fun dp(v: Float) = v * d

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (full) 214f else 112f
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(h).toInt())
    }

    private fun text(c: Canvas, str: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false, monoFont: Boolean = false, align: Paint.Align = Paint.Align.LEFT) {
        t.textSize = size * sd; t.color = color; t.textAlign = align
        t.typeface = if (monoFont) mono else if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        c.drawText(str, x, y, t)
    }

    private fun chip(c: Canvas, str: String, x: Float, yMid: Float, color: Int, filled: Boolean = false): Float {
        t.textSize = 8.5f * sd; t.typeface = Typeface.DEFAULT_BOLD; t.textAlign = Paint.Align.LEFT
        val w = t.measureText(str) + dp(10f); val h = dp(13f)
        rf.set(x, yMid - h / 2, x + w, yMid + h / 2)
        p.style = Paint.Style.FILL; p.shader = null
        p.color = if (filled) color else (color and 0x00FFFFFF) or 0x2E000000
        c.drawRoundRect(rf, h / 2, h / 2, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1f); p.color = color
        if (!filled) c.drawRoundRect(rf, h / 2, h / 2, p)
        t.color = if (filled) Color.parseColor("#0A0F18") else color
        c.drawText(str, x + dp(5f), yMid + dp(3.2f), t)
        return w
    }

    override fun onDraw(c: Canvas) {
        val st = s ?: run { text(c, "Calculando…", 0f, dp(14f), 11f, MUTED); return }
        val w = width.toFloat()
        var y = 0f

        // ---------- 1. PRECIO ----------
        val priceTxt = st.price?.let { String.format(Locale.US, "%.${st.decimals.coerceIn(0, 6)}f", it) } ?: "—"
        text(c, priceTxt, 0f, y + dp(17f), 17f, TEXT, monoFont = true)
        t.textSize = 17f * sd; t.typeface = mono
        var x = t.measureText(priceTxt) + dp(6f)
        x += chip(c, if (st.exact) "EXACTO" else "VELA", x, y + dp(11f), if (st.exact) GREEN else MUTED) + dp(4f)
        text(c, "${st.exactPct}% exactas", x, y + dp(14f), 8.5f, MUTED)
        text(c, String.format(Locale.US, "ATR %.4f · vela %ds · vence %ds · %d%%", st.atr, st.vela, st.venc, st.payout), w, y + dp(27f), 8.5f, CYAN, align = Paint.Align.RIGHT)
        y += dp(32f)

        // ---------- 2. MOVIMIENTO (regla en velas) ----------
        val labelW = dp(78f)
        val rx0 = 0f; val rx1 = w - labelW; val rmid = y + dp(12f)
        fun xv(v: Double) = rx0 + ((v.coerceIn(-4.0, 4.0) + 4.0) / 8.0).toFloat() * (rx1 - rx0)
        p.shader = null; p.style = Paint.Style.FILL
        // zonas: fuerte (ámbar), rebote (cian), plano (gris)
        p.color = (AMBER and 0x00FFFFFF) or 0x30000000
        rf.set(xv(-4.0), rmid - dp(5f), xv(-st.rebMax), rmid + dp(5f)); c.drawRect(rf, p)
        rf.set(xv(st.rebMax), rmid - dp(5f), xv(4.0), rmid + dp(5f)); c.drawRect(rf, p)
        p.color = (CYAN and 0x00FFFFFF) or 0x26000000
        rf.set(xv(-st.rebMax), rmid - dp(5f), xv(-st.rebMin), rmid + dp(5f)); c.drawRect(rf, p)
        rf.set(xv(st.rebMin), rmid - dp(5f), xv(st.rebMax), rmid + dp(5f)); c.drawRect(rf, p)
        p.color = GRID
        rf.set(xv(-st.rebMin), rmid - dp(5f), xv(st.rebMin), rmid + dp(5f)); c.drawRect(rf, p)
        p.color = MUTED; p.strokeWidth = dp(1f)
        for (k in -4..4) c.drawLine(xv(k.toDouble()), rmid + dp(5f), xv(k.toDouble()), rmid + dp(if (k == 0) 9f else 7f), p)
        text(c, "−4", xv(-4.0), rmid + dp(17f), 7f, MUTED); text(c, "0", xv(0.0), rmid + dp(17f), 7f, MUTED, align = Paint.Align.CENTER)
        text(c, "+4 velas", xv(4.0), rmid + dp(17f), 7f, MUTED, align = Paint.Align.RIGHT)
        st.m60?.let { v -> p.color = CYAN; c.drawCircle(xv(v), rmid, dp(4.5f), p) }
        st.m30?.let { v ->
            val cx = xv(v); val r = dp(4f)
            path.reset(); path.moveTo(cx, rmid - r); path.lineTo(cx + r, rmid); path.lineTo(cx, rmid + r); path.lineTo(cx - r, rmid); path.close()
            p.color = Color.parseColor("#FF5CF0"); c.drawPath(path, p)
        }
        val (cls, ccol) = when {
            st.m60 == null || st.m30 == null -> Pair("60 s…", MUTED)
            abs(st.m30) >= st.rebMax -> Pair("FUERTE", AMBER)
            st.m60 <= -st.rebMin -> Pair("REBOTE ▲", GREEN)
            st.m60 >= st.rebMin -> Pair("REBOTE ▼", RED)
            else -> Pair("PLANO", MUTED)
        }
        chip(c, cls, rx1 + dp(6f), rmid, ccol, filled = cls.startsWith("REBOTE"))
        text(c, "● 60 s  ◆ 30 s" + (if (!st.rebOn) " · rebote apagado" else ""), rx1 + dp(6f), rmid + dp(17f), 7f, MUTED)
        y += dp(32f)

        // ---------- 3. VOTOS ----------
        val gaugeW = dp(78f)
        val n = st.contrib.size
        val bw = (w - gaugeW - dp(4f)) / n.coerceAtLeast(1)
        val base = y + dp(19f); val hMax = dp(16f)
        p.color = GRID; p.strokeWidth = dp(1f); c.drawLine(0f, base, w - gaugeW - dp(4f), base, p)
        for (i in 0 until n) {
            val v = st.contrib[i]
            val hh = (abs(v) / 1.0).coerceAtMost(1.0).toFloat() * hMax
            val cx0 = i * bw + bw * 0.18f; val cx1 = (i + 1) * bw - bw * 0.18f
            p.style = Paint.Style.FILL
            if (hh < dp(1f)) { p.color = GRID; rf.set(cx0, base - dp(1f), cx1, base + dp(1f)) }
            else if (v > 0) { p.color = GREEN; rf.set(cx0, base - hh, cx1, base) } else { p.color = RED; rf.set(cx0, base, cx1, base + hh) }
            c.drawRoundRect(rf, dp(1.5f), dp(1.5f), p)
            text(c, st.voteNames[i].take(3), (cx0 + cx1) / 2, base + hMax + dp(9f), 6.5f, MUTED, align = Paint.Align.CENTER)
        }
        // veredicto
        val gx = w - gaugeW
        val vcol = if (st.voteDir > 0) GREEN else if (st.voteDir < 0) RED else MUTED
        text(c, (if (st.voteDir > 0) "SUBE " else if (st.voteDir < 0) "BAJA " else "— ") + "${(st.voteConf * 100).toInt()}%", gx, y + dp(12f), 11f, vcol, monoFont = true)
        val gy = y + dp(20f); val gh = dp(6f)
        rf.set(gx, gy, w, gy + gh); p.color = GRID; c.drawRoundRect(rf, gh / 2, gh / 2, p)
        val frac = ((st.voteConf - 0.40) / 0.40).coerceIn(0.0, 1.0).toFloat()
        p.shader = LinearGradient(gx, 0f, w, 0f, (vcol and 0x00FFFFFF) or 0x66000000, vcol, Shader.TileMode.CLAMP)
        rf.set(gx, gy, gx + (w - gx) * frac, gy + gh); c.drawRoundRect(rf, gh / 2, gh / 2, p); p.shader = null
        val tx = gx + (w - gx) * ((st.thr - 0.40) / 0.40).coerceIn(0.0, 1.0).toFloat()
        p.color = Color.WHITE; p.strokeWidth = dp(1.5f); c.drawLine(tx, gy - dp(2f), tx, gy + gh + dp(2f), p)
        text(c, "mín ${(st.thr * 100).toInt()}%", gx, gy + gh + dp(10f), 7f, MUTED)
        y += dp(48f)
        if (!full) return

        // ---------- 4. ESTRATEGIAS ----------
        text(c, "ESTRATEGIAS AHORA · acierto real en esta vela", 0f, y + dp(10f), 7.5f, CYAN, bold = true)
        y += dp(14f)
        var cx = 0f; var row = 0
        for (i in st.armNames.indices) {
            val sig = st.armSig.getOrElse(i) { 0 }
            val col = if (sig > 0) GREEN else if (sig < 0) RED else MUTED
            val lbl = st.armNames[i] + (if (sig > 0) " ▲" else if (sig < 0) " ▼" else "") +
                (if (st.armN.getOrElse(i) { 0.0 } >= 1) String.format(Locale.US, " %.0f%%", st.armAcc[i] * 100) else "")
            t.textSize = 8.5f * sd; t.typeface = Typeface.DEFAULT_BOLD
            val cw = t.measureText(lbl) + dp(14f)
            if (cx + cw > w) { cx = 0f; row++ }
            val yy = y + dp(8f) + row * dp(17f)
            chip(c, lbl, cx, yy, col, filled = i == st.chosen)
            cx += cw
        }
        y += dp(8f) + (row + 1) * dp(17f)

        // ---------- 5. TESTER ----------
        fun pr(pv: Double?, h: Int): String = if (pv == null) "${h}s —" else String.format(Locale.US, "%ds %s%.0f%%", h, if (pv >= 0.5) "▲" else "▼", maxOf(pv, 1 - pv) * 100)
        text(c, "PROYECCIÓN", 0f, y + dp(12f), 7.5f, CYAN, bold = true)
        text(c, pr(st.p30, 30) + "   " + pr(st.p60, 60), dp(64f), y + dp(12f), 10f, TEXT, monoFont = true)
        text(c, if (st.tN < 30) "aprendiendo" else String.format(Locale.US, "acierta %.0f%% de %.0f", st.tAcc * 100, st.tN), w, y + dp(12f), 8f, MUTED, align = Paint.Align.RIGHT)
    }
}
