package co.santiago.senales60s

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * V8.4 · TARJETA "VOTOS·IA" (estilo IA robótica).
 * Plegada: una franja (dirección, confianza, tiempo, AUTO). Al tocarla se abre con 3 pestañas:
 *   VELAS (cada una de las últimas 6), TENDENCIA (línea, toques, soporte, techo, recorrido) y DICTAMEN (barras + plan).
 * Se arrastra a cualquier lado; la esquina ◢ se arrastra para hacerla más grande o más pequeña (se recuerda).
 */
class TarjetaSenal(
    private val ctx: Context,
    private val onAuto: () -> Boolean,
    private val onStop: () -> Unit,
    private val onSeguir: () -> Unit = {},
    private val onAbrirApp: () -> Unit
) {
    class Estado(
        val senal: Escaner.Senal?, val auto: Boolean, val activo: String, val payout: Int, val vela: Int,
        val vencOlymp: Int, val senW: Int, val senL: Int, val aviso: String, val piso: Double, val apagado: Boolean,
        val velasN: Int = 0, val proxCierreS: Int = 0, val precio: Double = Double.NaN, val historicas: Int = 0, val precioVivo: Boolean = true,
        val visual: AnalisisVisual.Resultado? = null, val aciertoDictamen: Double = Double.NaN, val nDictamen: Int = 0,
        val lineas: List<String> = emptyList()
    )

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Float) = (v * dp * escala).roundToInt()

    private val CYAN = Color.parseColor("#38BDF8"); private val LIMA = Color.parseColor("#A3E635"); private val NAR = Color.parseColor("#FB923C")
    private val VERDE = Color.parseColor("#22C55E"); private val ROJO = Color.parseColor("#F43F5E"); private val AMBAR = Color.parseColor("#FBBF24")
    private val TXT = Color.parseColor("#F4F4F5"); private val MUT = Color.parseColor("#A1A1AA"); private val GRIS = Color.parseColor("#3F3F46")
    private val MONO = Typeface.MONOSPACE; private val MONOB = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    var escala = Prefs.get(ctx, "tarjetaEscala").let { if (it in 0.6f..1.4f) it else 0.85f }; private set
    /** Pestaña abierta: 0 plegada · 1 velas · 2 tendencia · 3 dictamen (la usa la capa del gráfico). */
    @Volatile var modo = 0; private set
    /** V8.4.1: lo que se dibuja en el gráfico sigue la última pestaña elegida, aunque la tarjeta esté plegada. */
    val modoDibujo: Int get() = pestana
    private var pestana = Prefs.get(ctx, "tarjetaPestana").toInt().coerceIn(1, 3).let { if (it == 0) 3 else it }
    @Volatile var rect: Rect? = null; private set

    private val root = LinearLayout(ctx)
    private val bg = GradientDrawable()
    private var agregada = false
    private val params: WindowManager.LayoutParams
    private var ultimo: Estado? = null

    init {
        root.orientation = LinearLayout.VERTICAL; root.background = bg
        bg.setColor(Color.parseColor("#E6090C12"))
        val tipo = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, tipo,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
        params.gravity = Gravity.TOP or Gravity.START
        val h = ctx.resources.displayMetrics.heightPixels
        val x0 = Prefs.get(ctx, "tarjetaX"); val y0 = Prefs.get(ctx, "tarjetaY")
        params.x = if (x0 > 0f) x0.roundToInt() else (10 * dp).roundToInt()
        params.y = if (y0 > 0f) y0.roundToInt() else (h * 0.095).roundToInt()
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> val l = IntArray(2); v.getLocationOnScreen(l); rect = Rect(l[0], l[1], l[0] + v.width, l[1] + v.height) }
        arrastre()
        construir()
    }

    // ───────────────────────── piezas ─────────────────────────
    private fun tv(s: String, sp: Float, col: Int, tf: Typeface = MONO): TextView = TextView(ctx).apply {
        text = s; textSize = sp * escala; setTextColor(col); typeface = tf; setSingleLine(false); includeFontPadding = false }

    private fun chip(s: String, fondo: Int, col: Int, sp: Float, borde: Int = 0): TextView = tv(s, sp, col, MONOB).apply {
        setSingleLine(true); setPadding(px(8f), px(3f), px(8f), px(3f))
        background = GradientDrawable().apply { cornerRadius = px(10f).toFloat(); setColor(fondo); if (borde != 0) setStroke(px(1f), borde) } }

    private fun fila(izq: View, der: View? = null, arriba: Float = 3f): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(izq, LinearLayout.LayoutParams(0, -2, 1f)); if (der != null) addView(der)
        setPadding(0, px(arriba), 0, 0) }

    private fun barra(frac: Double, col: Int, anchoDp: Float = 70f): View = LinearLayout(ctx).apply {
        background = GradientDrawable().apply { cornerRadius = px(3f).toFloat(); setColor(Color.parseColor("#27272A")) }
        val b = View(ctx); b.background = GradientDrawable().apply { cornerRadius = px(3f).toFloat(); setColor(col) }
        addView(b, LinearLayout.LayoutParams((px(anchoDp) * frac.coerceIn(0.03, 1.0)).roundToInt(), px(5f)))
        layoutParams = LinearLayout.LayoutParams(px(anchoDp), px(5f)) }

    private fun f2(v: Double) = String.format(Locale.US, "%.2f", v).replace('.', ',')
    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v).replace('.', ',')

    // ───────────────────────── construcción ─────────────────────────
    private fun construir() {
        val e = ultimo
        root.removeAllViews()
        root.setPadding(px(10f), px(6f), px(10f), px(7f))
        bg.cornerRadius = px(16f).toFloat()
        val s = e?.senal; val vis = e?.visual
        // cabecera (siempre)
        val cab = LinearLayout(ctx); cab.orientation = LinearLayout.HORIZONTAL; cab.gravity = Gravity.CENTER_VERTICAL
        cab.addView(tv("◈IA ", 11f, CYAN, MONOB))
        val (dirTxt, dirCol) = when {
            e == null || e.apagado -> "APAGADO" to GRIS
            e.velasN < Escaner.MIN_VELAS && vis == null -> "LEYENDO ${e.velasN}/${Escaner.MIN_VELAS}" to GRIS
            s != null && s.hayVentaja -> (if (s.dir > 0) "▲ SUBE" else "▼ BAJA") to (if (s.dir > 0) VERDE else ROJO)
            vis != null && vis.dictamen != 0 -> (if (vis.dictamen > 0) "▲ SUBE?" else "▼ BAJA?") to AMBAR
            else -> "◌ ESPERAR" to AMBAR
        }
        cab.addView(chip(dirTxt, if (dirCol == GRIS || dirCol == AMBAR) Color.parseColor("#27272A") else dirCol, if (dirCol == VERDE) Color.parseColor("#052E16") else if (dirCol == ROJO) Color.parseColor("#4C0519") else dirCol, 12f))
        val conf = when { s != null && s.hayVentaja -> s.conf; e != null && !e.aciertoDictamen.isNaN() -> e.aciertoDictamen; else -> Double.NaN }
        cab.addView(tv(if (conf.isNaN()) "  —" else "  ${(conf * 100).roundToInt()}%", 15f, TXT, MONOB))
        val fresca = s != null && s.hayVentaja && System.currentTimeMillis() - s.t < 6_000L
        cab.addView(tv(if (e == null) "" else (if (s != null && s.hayVentaja) " ${s.hS}s" else "") + (if (fresca) " ¡ya!" else " ·${e.proxCierreS}s") + (if (e.precioVivo) "" else " ⚠"), 11f, if (fresca) LIMA else MUT))
        val esp = View(ctx); cab.addView(esp, LinearLayout.LayoutParams(px(8f), 1))
        val auto = e?.auto ?: Prefs.autoTrade(ctx)
        val autoChip = chip(if (auto) "● AUTO" else "MANUAL", if (auto) LIMA else GRIS, if (auto) Color.parseColor("#1A2E05") else TXT, 10f)
        autoChip.setOnClickListener { onAuto(); }
        cab.addView(autoChip)
        root.addView(cab)
        bg.setStroke(px(1.5f), if (fresca) dirCol else Color.argb(150, 56, 189, 248))
        if (modo == 0) return
        // V8.6 · TARJETA MÍNIMA: 3 líneas pequeñas y botones chicos; el gráfico muestra velas + tendencia + dictamen juntos
        if (Prefs.getBool(ctx, "tarjetaCompacta", true)) {
            for (l in e?.lineas ?: emptyList()) root.addView(tv(l, 8.5f, if (l.startsWith("✗")) NAR else if (l.startsWith("✓")) LIMA else TXT).apply { setSingleLine(true); setPadding(0, px(2f), 0, 0) })
            if (e != null && e.aviso.isNotEmpty()) root.addView(tv(e.aviso.take(70), 8f, AMBAR).apply { setSingleLine(true); setPadding(0, px(1f), 0, 0) })
            val bt = LinearLayout(ctx); bt.orientation = LinearLayout.HORIZONTAL; bt.setPadding(0, px(3f), 0, 0); bt.gravity = Gravity.CENTER_VERTICAL
            bt.addView(chip("▶", Color.parseColor("#14532D"), LIMA, 8.5f).apply { setOnClickListener { onSeguir() } }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = px(4f) })
            bt.addView(chip("📈", GRIS, TXT, 8.5f).apply { setOnClickListener { onAbrirApp() } }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = px(4f) })
            bt.addView(chip("■", Color.parseColor("#3B1219"), ROJO, 8.5f).apply { setOnClickListener { onStop() } })
            bt.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            val asa = tv("◢", 13f, CYAN, MONOB); asa.setPadding(px(8f), 0, 0, 0); asa.setOnTouchListener(asaTouch); bt.addView(asa)
            root.addView(bt)
            return
        }

        // pestañas + asa de tamaño
        val tabs = LinearLayout(ctx); tabs.orientation = LinearLayout.HORIZONTAL; tabs.gravity = Gravity.CENTER_VERTICAL
        tabs.setPadding(0, px(6f), 0, px(2f))
        for ((i, nom) in listOf("VELAS", "TENDENCIA", "DICTAMEN").withIndex()) {
            val sel = pestana == i + 1
            val c = chip(nom, if (sel) Color.parseColor("#0C4A6E") else Color.parseColor("#18181B"), if (sel) CYAN else MUT, 10f, if (sel) CYAN else 0)
            c.setOnClickListener { pestana = i + 1; modo = pestana; Prefs.set(ctx, "tarjetaPestana", pestana.toFloat()); construir() }
            tabs.addView(c, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = px(5f) })
        }
        tabs.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        val asa = tv("◢", 18f, CYAN, MONOB); asa.setPadding(px(10f), 0, 0, 0)
        asa.setOnTouchListener(asaTouch)
        tabs.addView(asa)
        root.addView(tabs)
        val linea = View(ctx); linea.setBackgroundColor(Color.argb(60, 56, 189, 248)); root.addView(linea, LinearLayout.LayoutParams(-1, 1).apply { bottomMargin = px(3f) })

        if (e == null || vis == null) { root.addView(tv("Esperando ver al menos 22 velas en el gráfico…", 11f, MUT)); return }
        when (pestana) {
            1 -> {   // VELAS
                for ((k, iv) in vis.velas.withIndex()) {
                    val col = if (iv.dir > 0) LIMA else if (iv.dir < 0) NAR else TXT
                    val f = LinearLayout(ctx); f.orientation = LinearLayout.HORIZONTAL; f.gravity = Gravity.CENTER_VERTICAL; f.setPadding(0, px(2f), 0, 0)
                    f.addView(chip("${k + 1}", Color.parseColor("#18181B"), col, 9f, col))
                    f.addView(tv(" " + (if (iv.dir > 0) "▲" else if (iv.dir < 0) "▼" else "■") + " " + iv.tam.padEnd(9), 11f, col, MONOB))
                    f.addView(tv(f1(iv.atrR) + " ATR ", 10f, TXT))
                    f.addView(barra(iv.atrR / 1.5, col, 46f))
                    f.addView(tv("  " + iv.nota, 10f, MUT))
                    root.addView(f)
                }
                root.addView(tv(vis.balance, 10.5f, TXT).apply { setPadding(0, px(4f), 0, 0) })
                root.addView(tv(vis.conclusion, 10.5f, if (vis.velas.last().dir >= 0) LIMA else NAR))
            }
            2 -> {   // TENDENCIA
                fun par(a: String, b: String, c: Int) = root.addView(fila(tv(a, 10.5f, MUT), tv(b, 10.5f, c, MONOB)))
                par("Tendencia 20 velas", vis.tendTxt, if (vis.tendencia < 0) NAR else if (vis.tendencia > 0) LIMA else TXT)
                par("¿La respeta?", if (!vis.hayLinea) "sin línea clara" else if (vis.respeta) "SÍ · ${vis.toques.size} de ${vis.toques.size} toques" else if (vis.rota) "NO · la rompió" else "${vis.toques.size} toques", if (vis.respeta) LIMA else AMBAR)
                par("Canal", vis.canalTxt, TXT)
                par("Soporte cercano", f2(vis.soporte), LIMA)
                par("Techo", f2(vis.techo), CYAN)
                par("Le queda recorrido ▼", f2(vis.recAbajo) + " · " + f1(vis.recAbajo / vis.atr) + " ATR", if (vis.recAbajo < 0.8 * vis.atr) AMBAR else NAR)
                par("Le queda recorrido ▲", f2(vis.recArriba) + " · " + f1(vis.recArriba / vis.atr) + " ATR", if (vis.recArriba < 0.8 * vis.atr) AMBAR else LIMA)
                root.addView(tv(vis.espacio, 10.5f, AMBAR).apply { setPadding(0, px(4f), 0, 0) })
            }
            else -> {   // DICTAMEN
                fun b(a: String, f: Double, c: Int, v: String) { val r = LinearLayout(ctx); r.orientation = LinearLayout.HORIZONTAL; r.gravity = Gravity.CENTER_VERTICAL; r.setPadding(0, px(2f), 0, 0)
                    r.addView(tv(a, 10.5f, TXT), LinearLayout.LayoutParams(0, -2, 1f)); r.addView(barra(f, c, 80f)); r.addView(tv(" " + v.padStart(5), 10.5f, c, MONOB)); root.addView(r) }
                b("Fuerza vendedora", vis.fuerzaVend, NAR, "${(vis.fuerzaVend * 100).roundToInt()} %")
                b("Tendencia respetada", if (vis.respeta) 1.0 else if (vis.hayLinea) 0.4 else 0.1, CYAN, if (vis.hayLinea) "${vis.toques.size}/${vis.toques.size}" else "—")
                b("Señal de giro", kotlin.math.abs(vis.giroFuerza), if (vis.giroFuerza >= 0) LIMA else NAR, if (vis.giroFuerza == 0.0) "no" else "media")
                val espF = (maxOf(vis.recAbajo, vis.recArriba) / (1.5 * vis.atr)).coerceIn(0.0, 1.0)
                b("Espacio para moverse", espF, AMBAR, if (espF < 0.5) "poco" else "sí")
                b("Acierto MEDIDO de esto", if (e.aciertoDictamen.isNaN()) 0.0 else e.aciertoDictamen, MUT, if (e.aciertoDictamen.isNaN()) "—" else "${(e.aciertoDictamen * 100).roundToInt()} %")
                val col = if (vis.dictamen > 0) VERDE else if (vis.dictamen < 0) ROJO else AMBAR
                val caja = LinearLayout(ctx); caja.orientation = LinearLayout.VERTICAL; caja.setPadding(px(8f), px(4f), px(8f), px(5f))
                caja.background = GradientDrawable().apply { cornerRadius = px(10f).toFloat(); setColor(Color.argb(160, 63, 63, 70)); setStroke(px(1.5f), col) }
                caja.addView(tv(vis.dictTxt, 15f, col, MONOB)); caja.addView(tv(vis.dictMotivo, 10f, TXT))
                root.addView(caja, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(5f) })
                root.addView(tv(vis.planBaja + " · 60 s", 10f, NAR).apply { setPadding(0, px(4f), 0, 0) })
                root.addView(tv(vis.planSube + " · 60 s", 10f, LIMA))
                val tot = e.senW + e.senL
                root.addView(tv("Señales hoy ✓${e.senW} ✗${e.senL}" + (if (tot > 0) " · ${(100 * e.senW / tot)} %" else "") + " · AUTO ≥ ${(e.piso * 100).roundToInt()} %", 9.5f, MUT).apply { setPadding(0, px(3f), 0, 0) })
                if (e.aviso.isNotEmpty()) root.addView(tv(e.aviso, 9.5f, AMBAR))
                val bt = LinearLayout(ctx); bt.orientation = LinearLayout.HORIZONTAL; bt.setPadding(0, px(5f), 0, 0)
                bt.addView(chip("■ Detener", Color.parseColor("#3B1219"), ROJO, 10f).apply { setOnClickListener { onStop() } }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = px(6f) })
                bt.addView(chip("Abrir app", GRIS, TXT, 10f).apply { setOnClickListener { onAbrirApp() } })
                root.addView(bt)
            }
        }
    }

    // ───────────────────────── tamaño con el dedo ─────────────────────────
    @SuppressLint("ClickableViewAccessibility")
    private val asaTouch = View.OnTouchListener { _, ev ->
        when (ev.action) {
            MotionEvent.ACTION_DOWN -> { asaN = escala; asaX = ev.rawX; asaY = ev.rawY; asaE = escala; ajustando = true; root.pivotX = 0f; root.pivotY = 0f; true }
            MotionEvent.ACTION_MOVE -> { val d = ((ev.rawX - asaX) + (ev.rawY - asaY)) / (220f * dp)
                asaN = (asaE + d).coerceIn(0.6f, 1.4f); root.scaleX = asaN / asaE; root.scaleY = asaN / asaE; true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { ajustando = false; root.scaleX = 1f; root.scaleY = 1f
                escala = asaN; Prefs.set(ctx, "tarjetaEscala", escala); construir(); true }
            else -> false
        }
    }
    private var asaX = 0f; private var asaY = 0f; private var asaE = 0.85f; private var asaN = 0.85f
    @Volatile private var ajustando = false

    @SuppressLint("ClickableViewAccessibility")
    private fun arrastre() {
        var sx = 0; var sy = 0; var rx = 0f; var ry = 0f; var movio = false
        root.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = params.x; sy = params.y; rx = e.rawX; ry = e.rawY; movio = false; true }
                MotionEvent.ACTION_MOVE -> { val dx = e.rawX - rx; val dy = e.rawY - ry
                    if (abs(dx) > 6 * dp || abs(dy) > 6 * dp) movio = true
                    if (movio && agregada) { params.x = sx + dx.roundToInt(); params.y = sy + dy.roundToInt(); try { wm.updateViewLayout(root, params) } catch (ex: Exception) { } }
                    true }
                MotionEvent.ACTION_UP -> {
                    if (!movio) { modo = if (modo == 0) pestana else 0; construir() }
                    else { Prefs.set(ctx, "tarjetaX", params.x.toFloat().coerceAtLeast(1f)); Prefs.set(ctx, "tarjetaY", params.y.toFloat().coerceAtLeast(1f)) }
                    true }
                else -> false
            }
        }
    }

    fun mostrar() { if (agregada) return; try { wm.addView(root, params); agregada = true } catch (e: Exception) { agregada = false } }
    fun quitar() { if (!agregada) return; try { wm.removeView(root) } catch (e: Exception) { }; agregada = false; rect = null }

    fun ocultarParaToque() {
        if (!agregada) return
        params.alpha = 0f; params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm.updateViewLayout(root, params) } catch (e: Exception) { }
        root.postDelayed({ if (agregada) { params.alpha = 1f; params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            try { wm.updateViewLayout(root, params) } catch (e: Exception) { } } }, 1_200L)
    }

    fun actualizar(e: Estado) { ultimo = e; if (!ajustando) construir() }
}
