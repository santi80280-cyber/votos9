package co.santiago.senales60s

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Servicio de accesibilidad que toca los botones Arriba/Abajo de Olymp Trade. */
class TapService : AccessibilityService() {

    companion object {
        @Volatile var instance: TapService? = null

        val UP_LABELS = listOf("Arriba", "Subir", "Sube", "Higher", "Up")
        val DOWN_LABELS = listOf("Abajo", "Bajar", "Lower", "Down")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Fallos.instalar(applicationContext)
    }

    /** V7.11: clics que HACE EL USUARIO en Olymp (texto y centro): el piloto aprende dónde están los controles si no los
     *  encuentra por su texto. Solo se guardan los últimos 60 y solo de Olymp. */
    data class Clic(val texto: String, val cx: Int, val cy: Int, val t: Long)
    val clicsUsuario = java.util.concurrent.ConcurrentLinkedDeque<Clic>()
    @Volatile var tocandoPiloto = false

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            if (event == null || event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED || tocandoPiloto) return
            if (event.packageName?.toString()?.lowercase()?.contains("olymp") != true) return
            val src = event.source ?: return
            val r = Rect(); src.getBoundsInScreen(r)
            val txt = (src.text ?: src.contentDescription ?: event.text?.joinToString(" "))?.toString()?.trim() ?: ""
            clicsUsuario.addLast(Clic(txt.take(40), r.centerX(), r.centerY(), System.currentTimeMillis()))
            while (clicsUsuario.size > 60) clicsUsuario.pollFirst()
        } catch (e: Exception) { }
    }

    /** V7.11: nodo visible de Olymp con su texto y centro en pantalla. */
    data class Nodo(val texto: String, val cx: Int, val cy: Int, val ancho: Int, val alto: Int)
    fun nodos(limit: Int = 800): List<Nodo> {
        val root = try { appRoot() } catch (e: Exception) { null } ?: return emptyList()
        val out = ArrayList<Nodo>(); val q = ArrayDeque<AccessibilityNodeInfo>(); q.addLast(root); var seen = 0; val r = Rect()
        while (q.isNotEmpty() && seen < limit) {
            val n = q.removeFirst(); seen++
            val t = (n.text ?: n.contentDescription)?.toString()?.trim()
            if (!t.isNullOrEmpty() && t.length <= 40 && n.isVisibleToUser) { try { n.getBoundsInScreen(r) } catch (e: Exception) { r.setEmpty() }
                if (!r.isEmpty) out.add(Nodo(t, r.centerX(), r.centerY(), r.width(), r.height())) }
            for (i in 0 until n.childCount) { val c = try { n.getChild(i) } catch (e: Exception) { null }; if (c != null) q.addLast(c) }
        }
        return out
    }
    /** Toque del piloto (no se registra como clic del usuario). */
    fun tocarPiloto(x: Float, y: Float, done: (Boolean) -> Unit) {
        tocandoPiloto = true
        tap(x, y) { ok -> android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ tocandoPiloto = false }, 400); done(ok) }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /**
     * v9.15: raíz de la ventana de Olymp aunque la ventana "activa" sea la burbuja (al tocar la burbuja, Android la
     * marca como activa y antes la app buscaba los botones dentro de su propia burbuja: "no encontré el botón").
     */
    private fun appRoot(): android.view.accessibility.AccessibilityNodeInfo? {
        val own = packageName
        try {
            for (w in windows) {
                if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val r = w.root ?: continue
                if (r.packageName?.toString()?.lowercase()?.contains("olymp") == true) return r
            }
        } catch (e: Exception) {
        }
        try {
            val a = rootInActiveWindow
            if (a != null && a.packageName?.toString() != own) return a
            for (w in windows) {
                if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val r = w.root ?: continue
                if (r.packageName?.toString() != own) return r
            }
        } catch (e: Exception) {
        }
        return null
    }

    /** Paquete de la app que está en pantalla, sin contar la burbuja (null si no se puede saber). */
    fun foregroundPackage(): String? = try {
        appRoot()?.packageName?.toString()
    } catch (e: Exception) {
        null
    }

    /**
     * VOTOS V1.1: otra app (por ejemplo Señales 60s) con una ventana flotante encima del punto que se va a tocar.
     * Desde Android 12 un toque automático NO atraviesa la ventana flotante de otra app: Android lo da por hecho,
     * pero Olymp no lo recibe. Devuelve el nombre del paquete que tapa o null.
     */
    fun blockingOverlay(x: Float, y: Float): String? {
        val own = packageName
        try {
            val r = Rect()
            for (w in windows) {
                if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION ||
                    w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
                    w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                w.getBoundsInScreen(r)
                if (!r.contains(x.toInt(), y.toInt())) continue
                val pkg = try { w.root?.packageName?.toString() } catch (e: Exception) { null } ?: continue
                if (pkg == own || pkg.contains("olymp", true) || pkg == "com.android.systemui") continue
                if (pkg.startsWith("co.santiago.")) return pkg
            }
        } catch (e: Exception) { }
        return null
    }

    /** VOTOS V1.1: descripción del último botón encontrado (para el diagnóstico de toques). */
    @Volatile var lastFind = ""

    /** Busca el botón por su texto en la mitad inferior de la pantalla. Devuelve su rectángulo en pantalla. */
    fun findButton(up: Boolean, screenH: Int): Rect? {
        val root = try { appRoot() } catch (e: Exception) { null } ?: return null
        val other = labelRect(root, !up, screenH)
        val labels = if (up) UP_LABELS else DOWN_LABELS
        for (label in labels) {
            val nodes: List<AccessibilityNodeInfo> = try {
                root.findAccessibilityNodeInfosByText(label) ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
            for (n in nodes) {
                val text = (n.text ?: n.contentDescription ?: "").toString().trim()
                if (!text.equals(label, ignoreCase = true)) continue
                if (!up && text.equals("baja", ignoreCase = true)) continue
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.isEmpty || r.centerY() < screenH * 0.45) continue
                // Si hay un contenedor tocable alrededor, usar su área.
                var p: AccessibilityNodeInfo? = n
                var depth = 0
                while (p != null && depth < 4) {
                    if (p.isClickable) {
                        val pr = Rect()
                        p.getBoundsInScreen(pr)
                        // VOTOS V1.1: si el contenedor tocable también abarca el otro botón, su centro caería entre los dos:
                        // se toca el texto del botón.
                        if (other != null && pr.contains(other.centerX(), other.centerY())) break
                        if (!pr.isEmpty && pr.width() < screenH) { lastFind = "$label contenedor $pr"; return pr }
                    }
                    p = p.parent
                    depth++
                }
                lastFind = "$label texto $r"
                return r
            }
        }
        lastFind = "sin botón"
        return null
    }

    private fun labelRect(root: AccessibilityNodeInfo, up: Boolean, screenH: Int): Rect? {
        for (label in if (up) UP_LABELS else DOWN_LABELS) {
            val nodes = try { root.findAccessibilityNodeInfosByText(label) ?: emptyList() } catch (e: Exception) { emptyList<AccessibilityNodeInfo>() }
            for (n in nodes) {
                val text = (n.text ?: n.contentDescription ?: "").toString().trim()
                if (!text.equals(label, ignoreCase = true)) continue
                val r = Rect(); n.getBoundsInScreen(r)
                if (!r.isEmpty && r.centerY() >= screenH * 0.45) return r
            }
        }
        return null
    }

    /**
     * Textos visibles de la app en primer plano que contienen números (v9.5, investigación del precio de entrada).
     * Recorre como máximo 400 nodos. Solo lectura: no toca nada.
     */
    fun visibleNumberTexts(limit: Int = 400): List<String> {
        val root = try { appRoot() } catch (e: Exception) { null } ?: return emptyList()
        val out = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < limit) {
            val n = queue.removeFirst()
            seen++
            val t = (n.text ?: n.contentDescription)?.toString()?.trim()
            if (!t.isNullOrEmpty() && t.any { it.isDigit() } && t.length <= 60) out.add(t)
            for (i in 0 until n.childCount) {
                val c = try { n.getChild(i) } catch (e: Exception) { null }
                if (c != null) queue.addLast(c)
            }
        }
        return out
    }

    /**
     * v9.6: todos los textos visibles de la app en primer plano con su posición en pantalla (centro y, borde izquierdo x).
     * Solo lectura. Se llama desde un hilo propio, no desde el hilo de la pantalla.
     */
    fun visibleTexts(limit: Int = 400): List<A11yText> {
        val root = try { appRoot() } catch (e: Exception) { null } ?: return emptyList()
        val pkg = root.packageName?.toString() ?: ""
        val out = ArrayList<A11yText>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var seen = 0
        val r = Rect()
        while (queue.isNotEmpty() && seen < limit) {
            val n = queue.removeFirst()
            seen++
            val t = (n.text ?: n.contentDescription)?.toString()?.trim()
            if (!t.isNullOrEmpty() && t.length <= 60) {
                try { n.getBoundsInScreen(r) } catch (e: Exception) { r.setEmpty() }
                out.add(A11yText(t, r.centerY(), r.left, pkg))
            }
            for (i in 0 until n.childCount) {
                val c = try { n.getChild(i) } catch (e: Exception) { null }
                if (c != null) queue.addLast(c)
            }
        }
        return out
    }

    /** V7.12: deslizar (para correr la fila de opciones de Olymp) y botón atrás (para cerrar un panel abierto). */
    fun deslizar(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long, done: (Boolean) -> Unit) {
        tocandoPiloto = true
        val path = Path(); path.moveTo(x1, y1); path.lineTo(x2, y2)
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        val fin = { ok: Boolean -> android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ tocandoPiloto = false }, 400); done(ok) }
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { fin(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { fin(false) }
        }, null)
        if (!ok) fin(false)
    }
    fun atras(): Boolean = try { performGlobalAction(GLOBAL_ACTION_BACK) } catch (e: Exception) { false }

    fun tap(x: Float, y: Float, done: (Boolean) -> Unit) {
        val path = Path()
        path.moveTo(x, y)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                done(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                done(false)
            }
        }, null)
        if (!ok) done(false)
    }
}
