package co.santiago.senales60s

import android.app.Activity
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** Pantalla principal: permisos, inicio/parada, ajustes y vista de lo que la app detecta. */
class MainActivity : Activity() {

    private val reqCapture = 7
    private val reqRestore = 8
    private val reqImportV7 = 9
    private lateinit var col: LinearLayout
    private lateinit var status: TextView
    private lateinit var info: TextView
    private lateinit var a11yStatus: TextView
    private lateinit var reportText: TextView
    private var lastCsvUri: Uri? = null
    private lateinit var preview: ImageView
    private val fields = LinkedHashMap<String, EditText>()
    private val handler = Handler(Looper.getMainLooper())
    private var dp = 1f
    private var assetFieldRef: EditText? = null

    private val refresher = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dp = resources.displayMetrics.density
        Prefs.migrate(this)
        // V4.2.1: en una instalación nueva se aplica sola la configuración recomendada (antes había que tocar ⭐ y,
        // si no, la app quedaba esperando 1 min de vencimiento y sin el núcleo PRO: no operaba).
        // V5.1: el rebote medido (la mejor regla de dirección medida) vuelve a encenderse una vez; después mandas tú.
        // V6.0: el cerebro de régimen arranca encendido una vez; después mandas tú.
        if (!Prefs.getBool(this, "perfil60", false)) { Prefs.setBool(this, "perfil60", true); Prefs.setBool(this, "motorV6", true) }
        if (!Prefs.getBool(this, "perfil51", false)) { Prefs.setBool(this, "perfil51", true); Prefs.setBool(this, "reboteMedido", true); Prefs.setBool(this, "votosReales", true) }
        // V5.0: los dibujos de las técnicas (envolvente, estructura, área de valor) vuelven a mostrarse.
        if (!Prefs.getBool(this, "perfil50", false)) { Prefs.setBool(this, "perfil50", true); Prefs.setBool(this, "tecnicasVisible", true) }
        // V4.3: la app se comporta como la V4.1 de fábrica. Si la V4.2.1 dejó encendido el núcleo PRO (por eso casi no
        // operaba), el escudo o los dibujos de técnicas, se apagan una sola vez; después mandan tus interruptores.
        if (!Prefs.getBool(this, "perfil43", false)) {
            Prefs.setBool(this, "perfil43", true); Prefs.setBool(this, "primerArranque421", true)
            Prefs.setBool(this, "modoActivo", false); Prefs.setBool(this, "escudoGanancias", false); Prefs.setBool(this, "tecnicasVisible", true)
            Prefs.setBool(this, "vencimientoAuto", true)
            if (Prefs.get(this, "velaMax30").roundToInt() == 10) Prefs.set(this, "velaMax30", 15f)
        }

        val scroll = ScrollView(this)
        // V5.2: fondo tipo tablero digital (azul profundo a negro).
        scroll.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#0B1628"), Color.parseColor("#070C16"), Color.parseColor("#04070D")))
        col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val p = px(16)
        col.setPadding(p, p + px(16), p, p + px(24))
        scroll.addView(col)
        setContentView(scroll)

        text("Señales VOTOS AI", 28f, "#E6ECF5", true)
        text("Versión instalada: " + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }), 15f, "#38BDF8", true)
        text("Lee el gráfico de Olymp Trade en tu pantalla y te muestra una burbuja flotante con SUBE, BAJA, ESPERAR o NO OPERAR.", 14f, "#8796AD")
        status = text("", 15f, "#F2B84B", true)

        button("1. Permitir la burbuja sobre otras apps", "#6EA8FF") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                toast("La burbuja ya tiene permiso")
            }
        }
        button("2. Iniciar lectura de pantalla", "#2FBF8F") { startCapture() }
        button("3. Activar toques automáticos (accesibilidad)", "#F2B84B") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            toast("Busca \"Señales VOTOS · toques automáticos\" y actívalo")
        }
        // V7.14: Xiaomi/MIUI apaga los servicios de accesibilidad para ahorrar batería; esto evita que lo haga
        button("3b. Que Android no apague los toques (batería sin restricciones + inicio automático)", "#F2B84B") {
            try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (e: Exception) {
                try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e2: Exception) { } }
            try { startActivity(Intent().setComponent(android.content.ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))) } catch (e: Exception) { }
            toast("Permite \"Sin restricciones\" de batería y activa el Inicio automático de Señales VOTOS")
        }
        button("Si sale \"configuración restringida\": abrir información de la app", "#C9D3E3") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            toast("Toca el menú ⋮ arriba a la derecha → Permitir configuración restringida")
        }
        a11yStatus = text("", 14f, "#F2B84B", true)
        switch("Operar automáticamente: tocar Arriba/Abajo con cada dictamen", "autoTrade", false)
        text("📡 Escáner de señales (V8.3)", 18f, "#A3E635", true)
        text("Analiza las velas (presión, mechas, estructura, tendencia, rebote), mide cada lectura en fantasma a 30, 60 y 120 s y muestra la señal con su acierto MEDIDO. En MANUAL solo avisa y tú tocas; en AUTO opera solo las señales que superan el piso al vencimiento de Olymp. El modo se cambia también desde la tarjeta.", 13f, "#A1A1AA")
        switch("📡 Escáner manda: se operan solo sus señales (apagado = vuelve el motor V7 de antes)", "escanerOn", true)
        button("📈 Ver qué aprendió (curva a ciegas, semáforo de mercados, sesiones y autopsias)", "#38BDF8") { verAprendizaje() }
        switch("↩ ENTRADA CON RETROCESO: espera hasta 60 s a que el precio retroceda 0,8 ATR en contra de la señal y entra a favor (medido: 52,3 % frente a 50,8 % entrando de inmediato)", "retrocesoOn", true)
        switch("🔼 TECHO FLEXIBLE: deja pasar compras con impulso muy fuerte (más de 3 ATR sobre su promedio; histórico 68 % de 93). Entre 1 y 3 ATR el freno sigue. Se suspende solo si tras 12 aciertan menos del 50 %. Apagar y encender reinicia la cuenta", "techoFlexible", true)
        switch("📏 MOTOR DE SOPORTES Y RESISTENCIAS: mide la línea SOP/RES en cada vela, aprende qué pasa a 30/60/120 s y frena una señal solo si la historia dice claramente que esa dirección pierde (≥ 120 casos). Se suspende solo si lo que frena habría ganado ≥ 55 %", "nivelesOn", true)
        switch("↺ LECCIÓN INMEDIATA: si hace menos de 5 min perdió una operación en una dirección y la nueva señal va igual, opera al revés (historial: al revés ≈ 55–57 %). Se suspende sola si sus últimas 20 quedan bajo el equilibrio", "leccionOn", true)
        switch("🧠 CEREBRO ÚNICO: junta velas, tendencia, dictamen y las 7 lecturas en una probabilidad; aprende solo cada 5 s con el precio y, cuando madura (300 predicciones a ciegas en ese mercado y vencimiento), decide la dirección", "cerebroOn", true)
        switch("🎯 GESTOR DE SESIÓN: cosecha (70 % tras 8 o +3 u), protege lo ganado, tope −3 u (acepta 2 pérdidas), para si tras 20 no hay ventaja; reemplaza los frenos por racha", "gestorOn", true)
        switch("▫ Tarjeta mínima: 3 líneas pequeñas para no tapar las velas", "tarjetaCompacta", true)
        switch("🧭 DIRECCIÓN POR CONTEXTO (desactivada: en todo noviembre acertó 50,1 %)", "dirContexto", false)
        switch("🧪 PRÁCTICA EN DEMO: hace clic en cada señal SUBE/BAJA (lectura ≥ 50 % medido), una a la vez: la siguiente solo cuando venció la anterior. Sin cupo por hora ni límite de vida. Respeta techo/piso, precio cansado y pausas. Nunca en cuenta real", "practicaDemo", true)
        switch("🪪 Tarjeta VOTOS·IA en vez de la burbuja grande (arrástrala; tócala para abrir VELAS · TENDENCIA · DICTAMEN; la esquina ◢ cambia el tamaño)", "tarjetaSenal", true)
        switch("✏️ Capa IA sobre el gráfico: numera las velas, dibuja la tendencia con sus toques, el soporte y el recorrido", "capaIA", true)
        button("Detener", "#F0596B") {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
        }

        // V7.16 · RECORRIDO VISUAL + UN SOLO ARCHIVO CON TODO
        text("📊 Recorrido y archivo único", 18f, "#E6ECF5", true)
        text("Al detener (y cada 30 min) el bot guarda en Descargas/SenalesVOTOS/auto2: el recorrido visual de la sesión (.html: velas, dónde entró, dónde cerró, por qué, frenos, pausas e integridad) y senalesvotos_TODO_<sesión>.zip con TODOS los reportes. Envíame solo ese .zip.", 13f, "#9FB0C7")
        button("📊 Ver el recorrido de la sesión (lo genera ahora)", "#2BD9A0") {
            val ctx = applicationContext; toast("Armando el recorrido…")
            Thread { AutoSave.save(ctx, true)
                runOnUiThread { val u = AutoSave.lastRecorrido
                    if (u == null) toast("Aún no hay operaciones en el historial para dibujar") else try {
                        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "text/html").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) { toast("Ábrelo desde Descargas/SenalesVOTOS/auto2 con el navegador") } } }.start()
        }
        button("📦 Enviar TODO en un solo archivo (zip)", "#22E3FF") {
            val ctx = applicationContext; toast("Juntando todos los reportes…")
            Thread { AutoSave.save(ctx, true)
                runOnUiThread { val u = AutoSave.lastTodo
                    if (u == null) toast(AutoSave.lastMsg) else try {
                        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, u)
                            .putExtra(Intent.EXTRA_SUBJECT, AutoSave.lastTodoNombre).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Enviar ${AutoSave.lastTodoNombre}"))
                    } catch (e: Exception) { toast("Quedó en Descargas/SenalesVOTOS/auto2/${AutoSave.lastTodoNombre}") } } }.start()
        }

        text("Cómo usarla", 18f, "#E6ECF5", true)
        text(
            "• En Olymp Trade usa gráfico de velas japonesas (velas de 5 s, como en tu uso habitual) con 30 a 60 velas visibles. La app confirma la duración leyendo la pantalla o midiendo cada cuánto se forma una vela; mientras no esté confirmada, el modo Auto no toca.\n" +
            "• Al iniciar, elige capturar la pantalla completa.\n" +
            "• La app lee el eje de precios y el payout con reconocimiento de texto y ubica el gráfico sola.\n" +
            "• Cada 15 s abre una operación fantasma (sin dinero) y la revisa a los 60 s. Con esos resultados calibra la probabilidad.\n" +
            "• SUBE/BAJA · OPERAR = la probabilidad supera el mínimo rentable del payout. \"Inclina a\" = dirección probable pero sin ventaja suficiente.\n" +
            "• Toca la burbuja para ver precio, volatilidad, indicadores y el acierto de las fantasmas. Marca Gané o Perdí en tus operaciones reales.\n" +
            "• Abajo ves lo que detecta: amarillo = zona del gráfico, celeste = velas, verde = etiquetas del eje leídas, blanco = precio actual. Las cruces marcan dónde tocaría: verde = Arriba, roja = Abajo.\n" +
            "• Toques automáticos: activa el paso 3 y el interruptor. Si Android dice que es una configuración restringida, ve a Ajustes → Apps → Señales VOTOS → menú ⋮ → Permitir configuración restringida, y vuelve a intentarlo.\n" +
            "• El monto y el tiempo de expiración los defines tú en Olymp Trade; la app solo toca Arriba o Abajo. También puedes encender o apagar el modo automático desde la burbuja.",
            14f, "#C9D3E3"
        )

        text("Lo que ve la app", 18f, "#E6ECF5", true)
        info = text("", 13f, "#8796AD")
        preview = ImageView(this)
        preview.adjustViewBounds = true
        preview.scaleType = ImageView.ScaleType.FIT_CENTER
        preview.setBackgroundColor(Color.parseColor("#151D2B"))
        col.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(420)))

        text("Reporte de acierto", 18f, "#E6ECF5", true)
        reportText = text(History.report(this), 13f, "#C9D3E3")
        button("Actualizar reporte", "#6EA8FF") { reportText.text = History.report(this) }
        button("Exportar historial (CSV a Descargas)", "#2FBF8F") { exportCsv() }
        button("Compartir reporte (WhatsApp, correo…)", "#C9D3E3") { shareReport() }
        button("Borrar historial", "#8796AD") {
            History.clear(this)
            reportText.text = History.report(this)
            toast("Historial borrado")
        }

        text("Grabación para entrenamiento", 18f, "#E6ECF5", true)
        text(
            "Mientras la lectura esté activa, la app guarda el precio de cada segundo del activo en pantalla. " +
            "Déjala corriendo sobre el gráfico de Olymp Trade (conectada al cargador; la burbuja mantiene la pantalla encendida) " +
            "y luego exporta el archivo para el entrenamiento.",
            13f, "#9FB0C7"
        )
        switch("Grabar precios segundo a segundo", "record", true)
        val recInfo = text(Recorder.summary(this), 13f, "#C9D3E3")
        button("Actualizar estado de la grabación", "#6EA8FF") { recInfo.text = Recorder.summary(this) }
        text("💾 Los reportes se guardan solos cada 2 minutos y al detener en Descargas/SenalesVOTOS/auto2 (siempre al día). Lo aprendido se guarda dentro de la app mientras aprende.", 13f, "#9FB0C7")
        button("Guardar todos los reportes ahora (Descargas/SenalesVOTOS/auto2)", "#C9A2FF") {
            val ctx = applicationContext
            Thread { AutoSave.save(ctx, true); runOnUiThread { toast(AutoSave.lastMsg) } }.start()
        }
        button("Exportar grabación (CSV a Descargas)", "#2FBF8F") {
            exportFile("senalesvotos_grabacion_", Recorder.text(this), "Enviar grabación")
        }
        button("Exportar memoria de patrones (CSV a Descargas)", "#2FBF8F") {
            exportFile("senalesvotos_patrones_", PatternMemory.text(filesDir), "Enviar patrones")
        }
        button("Exportar candidato momentum 5 s (CSV a Descargas)", "#2FBF8F") {
            exportFile("senalesvotos_momentum_", MomentumCandidate.text(filesDir), "Enviar candidato momentum")
        }
        button("Exportar imágenes del gráfico (ZIP a Descargas)", "#2FBF8F") { exportImages() }
        button("Reiniciar el conteo de la meta (ganancia y metas alcanzadas a 0)", "#8796AD") {
            Prefs.setString(this, "metaEstado", "0|0|0")
            Prefs.setString(this, "metaResetReq", "1")
            toast("Conteo de la meta en 0")
        }
        button("Exportar vencimientos: 30 s real (saldo) vs 60 s en sombra (precio) (CSV a Descargas)", "#2FBF8F") {
            val f = java.io.File(filesDir, "vencimientos.csv")
            exportFile("senalesvotos_vencimientos_", if (f.exists()) f.readText() else "sin operaciones de 30 s aún\n", "Enviar vencimientos")
        }
        button("Exportar fantasmas filtradas (CSV a Descargas)", "#2FBF8F") {
            val f = java.io.File(filesDir, FilteredGhosts.FILE)
            exportFile("senalesvotos_filtradas_", if (f.exists()) f.readText() else "sin registros aún\n", "Enviar fantasmas filtradas")
        }
        button("Exportar niveles fijos: toques y rupturas (CSV a Descargas)", "#2FBF8F") {
            val a = java.io.File(filesDir, "niveles.csv")
            val b = java.io.File(filesDir, "niveles_operaciones.csv")
            val txt = (if (a.exists()) a.readText() else "sin toques medidos aún\n") +
                "\n# operaciones reales cerca de un nivel\n" + (if (b.exists()) b.readText() else "sin operaciones aún\n")
            exportFile("senalesvotos_niveles_", txt, "Enviar niveles")
        }
        button("Exportar registro de bloques (CSV a Descargas)", "#2FBF8F") {
            val f = java.io.File(filesDir, "bloques.csv")
            exportFile("senalesvotos_bloques_", if (f.exists()) f.readText() else "sin registros\n", "Enviar bloques")
        }
        button("Exportar registro de reanálisis (CSV a Descargas)", "#2FBF8F") {
            val f = java.io.File(filesDir, "reanalisis.csv")
            exportFile("senalesvotos_reanalisis_", if (f.exists()) f.readText() else "sin registros\n", "Enviar reanálisis")
        }
        button("Borrar grabación", "#8796AD") {
            Recorder.clear(this)
            recInfo.text = Recorder.summary(this)
            toast("Grabación borrada")
        }

        text("Ajustes", 18f, "#E6ECF5", true)
        switch("Leer el payout de la pantalla", "autoPayout")
        switch("Ubicar el gráfico automáticamente con el eje de precios", "autoZone")
        switch("Proteger la duración de vela: el modo Auto no opera ni aprende si la duración no está confirmada (recomendado)", "durGate", true)
        switch("Confirmo que en Olymp uso la duración de vela de Ajustes (la app igual la revisa con la pantalla y el ritmo de las velas)", "durUserConfirm", true)
        switch("Comprobar la duración midiendo cada cuánto se forma una vela", "durCadence", true)
        switch("No aprender de lecturas tomadas con una operación real abierta ni de resultados sin saldo de Olymp (recomendado)", "cleanLabels", true)
        switch("Quitar del gráfico la marca de la operación abierta de Olymp (etiqueta, línea y rombo) antes de leer las velas", "overlayFilter", true)
        switch("Proteger el activo: el modo Auto no opera ni aprende si no sé qué activo es o no coincide con el elegido", "assetGate", true)
        switch("⏱ VENCIMIENTO AUTOMÁTICO (recomendado): opera con el vencimiento que muestre Olymp (19 s, 26 s, el que pongas) sin tener que escribirlo en Ajustes. Apagado: solo opera si coincide con el de Ajustes", "vencimientoAuto", true)
        switch("Proteger el vencimiento: el modo Auto no opera si Olymp muestra un vencimiento distinto del de Ajustes", "expiryGate", true)
        switch("Guardia de régimen con CUSUM (menos falsas pausas). Apagado = guardia antigua del 35 % en 20 muestras", "guardCusum", true)
        switch("Tras el reanálisis, esperar una oportunidad con ventaja calibrada positiva (más estricto; puede operar muy poco)", "requireEdge", false)
        switch("PAUSA INTELIGENTE: tras 2 pérdidas reales seguidas, pausa de 6 min (sigue aprendiendo y midiendo fantasmas)", "pausaInteligente", true)
        switch("PROTEGER GANANCIA: si la sesión ganó ≥ 3 montos y devuelve la mitad, pausa de 6 min", "protegerGanancia", true)
        switch("CICLOS: después de 8 operaciones, pausa de 5 min y una operación de prueba; si pierde, otros 5 min; si gana, sigue normal (valores en los campos de abajo)", "ciclos", true)
        text("🎯 V2.0 · SELECTOR DE ESTRATEGIAS Y SESIÓN PROTEGIDA", 16f, "#C9A2FF", true)
        switch("🎯 SELECTOR DE ESTRATEGIAS: Votos 55, Votos 58, Reversa, Filtros 60s y Máquina corren siempre en sombra; cada operación la toma la que mejor está funcionando hoy en el escenario actual (tranquilo, tendencia, vaivén, brusco). Si una entra en deriva, se aparta sola hasta recuperarse", "selectorEstrategias", true)
        switch("  Estrategia VOTOS 55", "estr_votos55", true)
        switch("  Estrategia VOTOS 58", "estr_votos58", true)
        switch("  Estrategia REVERSA (zona extrema)", "estr_reversa", true)
        switch("  Estrategia FILTROS 60s (zona + nivel tocado + sin momentum en contra + sin tirón)", "estr_filtros", true)
        switch("  Estrategia MÁQUINA DEL TIEMPO (≥ 58 % en sus parecidos)", "estr_maquina", true)
        switch("  Estrategia RACHA FANTASMA: si una estrategia acertó en sombra 4 de sus últimas 5 (mismo activo y escenario, 15 min), propone operar en su dirección; el selector la mide y la aparta sola si no funciona", "estr_racha", true)
        switch("  Estrategia RITMO: tras perder repite la dirección, tras ganar la cambia (a 30 s el precio tiende a devolverse); el selector la mide y solo la usa si le funciona", "estr_ritmo", true)
        switch("🧪 MODO APRENDIZAJE (solo para cuenta DEMO): opera en cada oportunidad, una operación a la vez, sin filtros, pausas, ciclos ni freno de sesión, para aprender de operaciones reales. Cada resultado enseña al selector y a los votos, y queda marcado 🧪 en el historial y la boleta. Se apaga solo al tocar Detener", "modoAprendizaje", false)
        text("📟 V5.2 · PANEL DE CÁLCULOS EN VIVO", 16f, "#22E3FF", true)
        switch("📟 Mostrar en la burbuja el panel de cálculos: precio leído (EXACTO o VELA), movimiento del último minuto en velas con su zona de rebote, lo que aporta cada voto y el veredicto. Al abrir la burbuja: qué dice cada estrategia con su acierto real y la proyección a 30 y 60 s", "panelCalculos", true)
        text("🧭 V5.1 · DIRECCIÓN CON RESULTADOS REALES", 16f, "#7CE0C3", true)
        text("En 1.477 operaciones reales el veredicto de los votos acertó la dirección 49 %, y seguir el impulso (Momentum) 41 %: convenía ir al revés. Ir contra un movimiento de 1 a 3 velas acertó 56 % en 536 operaciones. Ahora los votos pesan según su acierto REAL (si un voto acierta menos de la mitad, pesa al revés) y, con el rebote encendido, solo cuentan las estrategias que apuntan en la dirección del rebote.", 12f, "#C9D3E3")
        switch("🧭 VOTOS CON RESULTADOS REALES: el peso de cada voto sale de si acertó la dirección en operaciones reales (saldo de Olymp), no del precio leído. Se aplica al iniciar la lectura", "votosReales", true)
        text("🎯 V5.0 · PRECIO EXACTO Y LECCIONES", 16f, "#FFD166", true)
        text("Hasta V4.4 solo 8 de cada 100 lecturas de precio salían de la etiqueta exacta (el resto, de los píxeles de la vela) y había una lectura cada 2 s. Ahora la app lee aparte la etiqueta del precio actual y lee más seguido. La burbuja muestra cuántas lecturas son exactas y cada cuánto.", 12f, "#C9D3E3")
        switch("🎯 PRECIO EXACTO: lee en cada pasada la etiqueta del precio actual (el número resaltado junto al eje) y la usa para medir movimientos, rebotes y resultados", "precioExacto", true)
        button("📒 Ver las últimas lecciones (qué aprendió de cada operación)", "#FFD166") {
            val f = java.io.File(filesDir, Lessons.FILE)
            val txt = try { if (f.exists()) f.readLines().drop(1).takeLast(25).reversed().joinToString("\n\n") { ln ->
                val q = ln.split(","); if (q.size < 8) ln else "${q[1]} · ${if (q[2] == "acierto") "✓" else "✗"} ${q[3]} · ${q[4]} · vela ${q[5]} s · vence ${q[6]} s\n" + q.drop(7).joinToString(",").replace(" | ", "\n")
            } else "" } catch (e: Exception) { "" }
            android.app.AlertDialog.Builder(this).setTitle("📒 Lecciones").setMessage(txt.ifEmpty { "Aún no hay lecciones: aparecen después de cada operación real." }).setPositiveButton("OK", null).show()
        }
        text("↩ V4.4 · REBOTE MEDIDO", 16f, "#7CE0C3", true)
        text("En 1.382 operaciones reales: entrar CONTRA un movimiento de 1 a 3 velas en el último minuto acertó 57,7 % en 456 operaciones (+49 montos); a favor del movimiento 49 %; con mercado plano 47 % (−42 montos); contra un movimiento muy fuerte (más de 3 velas en 30 s) 44 %. La regla salió del historial: compruébala en DEMO; la burbuja lleva el marcador de las operaciones nuevas.", 12f, "#C9D3E3")
        switch("↩ REBOTE MEDIDO: solo opera cuando la señal va contra un movimiento de 1 a 3 velas en el último minuto. No opera en mercado plano, ni a favor del movimiento, ni contra movimientos muy fuertes; eso lo mide en sombra. Opera cerca de un tercio de las señales. Vale también en modo aprendizaje; con esto encendido no se voltea la dirección por racha. Los tamaños se cambian en Ajustes (REBOTE MEDIDO)", "reboteMedido", true)
        text("🕯 V4.3 · REFUERZO POR VELA", 16f, "#FFD166", true)
        text("Con resultados reales de Olymp: velas de 15 s 59 % en 51 operaciones (+6 montos); velas de 5 s 51 % en 1.174; velas de 10 s 49 % en 370. Recomendado: velas de 15 s con vencimiento de 17 a 19 s. Son pocas operaciones todavía: compruébalo en demo hasta llegar a 200.", 12f, "#C9D3E3")
        switch("🕯 REFUERZO POR VELA: en modo aprendizaje, si en la vela que estás usando hay estrategias con buen resultado REAL (≥ 8 operaciones y acierto ajustado ≥ 58 %), opera con ellas primero; las que vienen fallando en esa vela salen menos. Todo se lleva aparte para velas de 5, 10 y 15 s", "refuerzoVela", true)
        text("🛡 V4.2 · ESCUDO DE GANANCIAS (opcional, apagado de fábrica)", 16f, "#2FBF8F", true)
        switch("🛡 ESCUDO DE GANANCIAS: cuida lo ganado sin detener la app. Tras una pérdida real, la siguiente señal va de PRUEBA (no toca Olymp); si la prueba gana, vuelve a real de inmediato. Si ya había ganancia y empieza a devolverla, o la sesión va en contra, o hay 3 pérdidas seguidas, sigue de prueba hasta acertar 2 de 3 y vuelve solo, dejando lo ganado como piso. Con 3 regresos fallidos respira unos minutos y retoma. No cambia el monto ni dobla. Con el SUPERVISOR SAR encendido, el escudo ya no frena las señales del motor V7 (el SAR hace ese trabajo con contexto). Los números se ajustan abajo en Ajustes (ESCUDO)", "escudoGanancias", false)
        button("Reiniciar el escudo (empieza la cuenta de la sesión en cero)", "#8796AD") {
            Prefs.setString(this, "escudoResetReq", "1"); Prefs.setString(this, "escudoEstado", ""); toast("Escudo reiniciado")
        }
        text("📚 V4.2 · TÉCNICAS DE LOS VIDEOS", 16f, "#C9A2FF", true)
        switch("📚 Mostrar en el gráfico: mitad de la envolvente (entrada solo si la vela siguiente la confirma), ruptura BOS/CHoCH con su retroceso al 50 % y el área de valor (VAH · POC · VAL)", "tecnicasVisible", true)
        switch("📚 Freno de las técnicas: una técnica solo frena operaciones cuando ya demostró con 80 operaciones REALES que acierta ≥ 57 % (o que conviene ir en su contra). Mientras tanto vota en observación y no frena nada", "tecnicasFreno", true)
        text("♻ V4.2 · RESTAURAR REGISTROS Y APRENDIZAJE", 16f, "#FFD166", true)
        text("Si instalaste esta versión como app nueva: toca el botón, entra a Descargas → SenalesVOTOS → auto y toca «Usar esta carpeta». La app copia el historial, la grabación, los patrones y demás, y reconstruye lo aprendido al iniciar la lectura. Nunca reemplaza un archivo más completo por uno más corto.", 12f, "#C9D3E3")
        button("♻ Restaurar desde Descargas/SenalesVOTOS/auto", "#FFD166") {
            if (CaptureService.running) { toast("Detén la lectura para restaurar"); return@button }
            try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), reqRestore) } catch (e: Exception) { toast("No pude abrir el selector de carpetas: ${e.message}") }
        }
        text("🔭 V4.1 · TESTER EN VIVO", 16f, "#4FC3F7", true)
        switch("🔭 Mostrar el tester: sigue el precio cada segundo, proyecta a 30 s y 1 min (cruces en la zona libre del gráfico, con el % y cuánto acierta) y sigue cada operación hasta 30 s después del vencimiento (máximo a favor/en contra, margen, si siguió, se devolvió o fue lateral). Queda en senalesvotos_seguimiento.csv", "testerVisible", true)
        switch("🔭 Freno del tester: no opera si el tester proyecta fuerte en contra (≥ 58 %), SOLO cuando ya demostró acertar ≥ 54 % en ≥ 300 proyecciones que no se pisan (unas 2,5 h leyendo). Mientras no lo demuestre, no frena nada", "testerFreno", true)
        text("🛡 V4.0 · NÚCLEO PRO Y TOPE DIARIO", 16f, "#C9A2FF", true)
        switch("🛡 TOPE DIARIO: si el saldo que se ve en Olymp cae el % de Ajustes (5 por defecto) frente al primer saldo del día, la app deja de operar hasta mañana (sigue leyendo y aprendiendo)", "topeDiario", true)
        button("Reiniciar el tope de hoy (toma el saldo actual como inicial)", "#8796AD") {
            Prefs.setString(this, "topeFecha", ""); Prefs.set(this, "topeSaldoInicio", 0f); toast("Tope reiniciado: se fija con el próximo saldo leído")
        }
        text("⭐ V3.0 · CONFIGURACIÓN RECOMENDADA", 16f, "#C9A2FF", true)
        text("V4.0 · según 1.142 operaciones reales: Compound Index, velas de 5 s, operaciones de 20 s (mejor zona medida: 18–23 s), núcleo PRO (solo estrategias con resultado real comprobado en el escenario), racha protegida, sin vaivén, brusco solo la líder y tope diario en % del saldo. Úsalo en DEMO hasta comprobar 300 operaciones ≥ 55 %.", 12f, "#C9D3E3")
        button("⭐ Aplicar la configuración recomendada", "#FFD166") {
            if (locked()) { toast("🔒 Detén la lectura para aplicar la configuración"); return@button }
            applyRecommended()
            android.app.AlertDialog.Builder(this).setTitle("⭐ Configuración recomendada aplicada")
                .setMessage("En Olymp pon: Compound Index · velas de 5 s · vencimiento 20 s · monto fijo (en DEMO hasta comprobar).\nHorario: madrugada o noche (evita la mañana).\nSesiones de 15–30 min.")
                .setPositiveButton("OK") { _, _ -> recreate() }.show()
        }
        switch("〰 NO OPERAR EN VAIVÉN: al detectar vaivén espera 4 min (Ajustes) leyendo el mercado y midiendo fantasmas, y retoma sola", "bloquearVaiven", true)
        switch("🌪 BRUSCO → SOLO LA LÍDER también en modo aprendizaje (la mejor estrategia del brusco por resultados reales)", "liderBruscoAprendizaje", true)
        switch("⬇ BAJA PRIORIDAD a las estrategias con menos de 50 % real en el escenario (hoy Reversa y Votos 55): salen menos en aprendizaje, sin apagarlas", "bajaPrioridadDebiles", true)
        text("🔁 V2.9 · RACHA PROTEGIDA", 16f, "#C9A2FF", true)
        switch("🔁 RACHA PROTEGIDA: después de 2 o más ganadas seguidas, si pierde una, la siguiente va volteada; si la volteada también pierde, espera 3 min leyendo (Ajustes) y vuelve a empezar. Funciona en aprendizaje, activo y normal. Simulado en 1.400 operaciones reales: −32,6 → −2,1 montos", "rachaProtegida", true)
        switch("⏸ PAUSA TRAS 2 PÉRDIDAS SEGUIDAS (volteadas o no): espera 2 min leyendo y aprendiendo (tiempo en Ajustes) y vuelve a empezar", "pausaDosSeguidas", true)
        switch("👻 FANTASMA DE VOLTEO: cuando toca voltear (perdió tras una racha), primero hace una operación fantasma en la dirección volteada (10 s, Ajustes). Si el precio va hacia allá, la real va volteada; si no (fue un rebote), la real va normal. Funciona junto con la racha protegida", "fantasmaVolteo", true)
        switch("⏱ ESPERA TRAS RESULTADO: después de cada operación real, cuando ya sabe si ganó o perdió, espera unos segundos (Ajustes, 5 por defecto) leyendo velas y precio, y decide con la lectura fresca. Funciona con o sin modo aprendizaje. En la simulación con 933 operaciones, esperar bajó el acierto (de 52 % a 38–47 %): úsalo para comparar en demo", "esperaTrasResultado", false)
        text("⚡ V2.7 · MODO ACTIVO Y CONTROL DE PÉRDIDAS", 16f, "#C9A2FF", true)
        switch("⚡ NÚCLEO PRO (antes modo activo): opera seguido como el modo aprendizaje, pero solo con lo que ya demostró funcionar en el escenario actual (tranquilo: estrategias ≥ 53 %; brusco: solo la líder ≥ 55 %). No usa los filtros lentos ni los ciclos. Tras 4 pérdidas reales seguidas hace 5 min de lectura en sombra y retoma solo. Si el modo aprendizaje está encendido, manda el aprendizaje", "modoActivo", false)
        switch("🌪 BRUSCO → SOLO LÍDER (modo normal): en escenario brusco solo opera la mejor estrategia de ese escenario con ≥ 55 %", "soloLiderBrusco", true)
        text("✨ V2.5 · TOQUE SEGURO, FRANJAS Y ANÁLISIS TÉCNICO", 16f, "#C9A2FF", true)
        switch("⚖ FRANJA DÉBIL → SOLO LÍDER: si en la franja horaria actual todas las estrategias juntas aciertan menos de 52 % (con ≥ 60 resultados), solo opera la estrategia líder y con semáforo V en verde (≥ 55 %). Las demás se siguen midiendo en sombra. Si la franja mejora, vuelve sola a lo normal", "soloLiderDebil", true)
        switch("🎚 FRANJA DE PROBABILIDAD: mide el acierto de las señales por probabilidad (<55 %, 55–65 %, ≥65 %) y solo frena una franja si con ≥ 25 resultados acierta menos de 48 % mientras otra acierta 52 % o más. Se valida sola con cada resultado", "franjaProb", true)
        switch("⛔ NO OPERAR CON VENCIMIENTO MENOR A 16 s (ni en modo aprendizaje): a 13 s acertó 48 % y a 15 s 32 % en real; desde 17 s sí opera", "bloquear15s", true)
        switch("📐 CAPA TÉCNICA sobre el gráfico: puntos del Parabolic SAR, giros ZigZag (HH/HL/LH/LL) y barritas de fuerza de vela, sin tapar ninguna vela", "capaTecnica", true)
        switch("🔒 SESIÓN PROTEGIDA: mientras la lectura está encendida no se pueden cambiar ajustes ni interruptores; si la app se reinicia antes de 1 hora, la sesión sigue con sus frenos, pausa, ciclo y cuenta; al detener deja una boleta", "sesionProtegida", true)
        button("Ver la última boleta de sesión", "#C9A2FF") {
            val f = java.io.File(filesDir, "boleta.txt")
            android.app.AlertDialog.Builder(this).setTitle("Boleta de sesión").setMessage(if (f.exists()) f.readText() else "Aún no hay boleta: se escribe al tocar Detener.").setPositiveButton("OK", null).show()
        }
        button("Reiniciar lo aprendido por el selector de estrategias", "#8796AD") {
            Prefs.setString(this, "banditStats", ""); toast("Se aplicará al volver a iniciar la lectura")
        }
        text("🛰 SEÑALES VOTOS AI · V7", 18f, "#22E3FF", true)
        text("Observa siempre, aprende siempre y solo opera con expectativa positiva y evidencia suficiente. La app SOLO toca Olymp en modo Demo o Real con \"Operar automático\" encendido; en los demás modos solo muestra y simula.", 12f, "#C9D3E3")
        run {
            val modos = listOf("observacion" to "👁 Observación: lee y aprende, no opera", "simulacion" to "🧪 Simulación: opera solo en virtual",
                "demo" to "🎓 Demo: opera en la cuenta demo (recomendado para aprender)", "real" to "💰 Real: solo con autorización expresa del día")
            val rg = android.widget.RadioGroup(this)
            val actual = Prefs.getString(this, "modoV7").ifEmpty { "demo" }
            for ((k, label) in modos) {
                val rb = android.widget.RadioButton(this); rb.text = label; rb.setTextColor(android.graphics.Color.parseColor("#DCE6F5")); rb.id = android.view.View.generateViewId()
                rb.isChecked = k == actual
                rb.setOnCheckedChangeListener { _, on -> if (on) {
                    if (k == "real" && Prefs.getString(this, "autorizacionReal") != java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date()))
                        toast("Modo real elegido: no tocará Olymp hasta que autorices la cuenta real hoy")
                    Prefs.setString(this, "modoV7", k) } }
                rg.addView(rb)
            }
            col.addView(rg)
        }
        switch("⛔ INTERRUPTOR DE EMERGENCIA: mientras esté encendido, la app no toca Olymp en ningún modo (sigue leyendo y aprendiendo)", "emergenciaV7", false)
        switch("🎓 APRENDER OPERANDO EN DEMO (recomendado): opera en cada vela con la jugada que mejor va (memoria + resultados de HOY), repite lo que gana, deja lo que pierde y nunca pasa más de 2 min sin operar. Solo cuenta demo; en real solo opera lo ya probado", "v7Explorar", true)
        switch("🔀 MULTI-OPERACIÓN: abre una operación por cada señal de V7 sin esperar a que cierre la anterior (hasta el máximo de Ajustes, separadas al menos una vela). Tras cada toque da un toque en el centro de la pantalla para cerrar el recuadro de la operación. Cada operación se sigue por separado (su precio, su vencimiento y su resultado) y enseña a V7. Apágalo para volver a una operación a la vez", "multiOperacion", false)
        switch("👆 Toque en el centro para cerrar el recuadro de la operación (solo multi-operación)", "multiToqueCentro", true)
        switch("🎛 PILOTO DE TEMPORALIDAD (solo en demo): cada 30 s revisa los resultados por vela y vencimiento y, cuando conviene, cambia SOLO la vela del gráfico y el vencimiento en Olymp con toques (como tú). Se queda al menos 20 min y 15 operaciones en cada una (5 min si el supervisor pausa o va claramente mal) y a los 60 min prueba otra para seguir midiendo. Nunca toca con una operación abierta. Si no encuentra los botones 3 veces, se detiene y lo anota en piloto_diagnostico.txt", "v711Piloto", true)
        switch("🛡 CUIDAR LA GANANCIA DE UNA RACHA (demo y real): si lleva 3 o más ganadas seguidas, sigue operando; cuando pierde una, para 2 minutos las entradas (sigue leyendo, aprendiendo y midiendo en fantasma) y la racha vuelve a contar desde cero", "v715CuidarRacha", true)
        switch("🧪 EXPLORACIÓN CON PRESUPUESTO (V8): tras 2,5 min de reconocimiento opera la jugada con mayor estimación si llega al equilibrio, o si lleva 3 min sin operar y pasa de 50 %; nunca contra la cinta; si la exploración pierde 3 u en la última hora, sigue solo en fantasma. Reemplaza la exploración con criterio", "v80Exploracion", true)
        switch("🎓 EXPLORACIÓN CON CRITERIO: \"aprender operando\" solo opera de verdad jugadas que vienen ganando en los últimos minutos y que no van contra la cinta; lo que no convence se prueba en fantasma", "v730Criterio", true)
        switch("🚫 SIN EXPLORACIÓN (V8.2): el bot ya no abre operaciones \"para probar\" cuando lleva rato sin operar (en 1.753 reales acertaron 48,7 %). Opera solo sus señales y el giro tras extremo", "v82SinExploracion", true)
        switch("🎯 ENTRADAS V8.1 (operan de verdad en demo y se miden): las señales se alternan entre entrar YA y entrar en RETROCESO (espera hasta 45 s a que el precio vuelva 0,3 ATR en contra; si se va a favor no entra); NO PERSIGUE si el precio ya corrió 2 ATR a favor en 30 s; GIRO TRAS EXTREMO: tras 2 ATR en 30 s entra al rebote. La confianza que muestra sale de lo que de verdad han ganado", "v81Entradas", true)
        switch("🛑 FRENO DE SESIÓN: al perder 4 u, 5 min en fantasma aprendiendo y retoma solo", "v730Freno", true)
        switch("🧩 CONTEXTO DE ENTRADA DECIDE: deja en fantasma las entradas en un contexto que viene perdiendo en la sesión. Apagado = solo mide y lo muestra en la burbuja", "v730Contexto", false)
        switch("🎯 SEGUIR EL EJE SIN OCR: entre una lectura del eje y la siguiente, mide por píxeles cuánto se corrió el gráfico y ajusta la escala (menos huecos de precio)", "v729SeguirEje", true)
        switch("📵 PROTECCIÓN DE LECTURA: tras un hueco de precio de más de 3 s espera 5 s de precio continuo antes de operar; \"aprender operando\" pide 20 precios/min y no entra contra una tendencia clara", "v729Proteccion", true)
        switch("🧼 CAPA LIMPIA: en pantalla solo EMA 4/8/16, el soporte y la resistencia más cercanos y la operación (canal y bandas se siguen calculando por dentro)", "v729CapaLimpia", true)
        switch("🎛 EL PILOTO PUEDE CAMBIAR VELA Y VENCIMIENTO (demo). Apagado = se quedan los que pongas tú", "v729PilotoCambia", false)
        switch("📏 NIVELES FIJOS en pantalla: soporte y resistencia quietos hasta que el precio los rompa de verdad (al romperse cambian de papel, ↺). Apagado = las zonas que se recalculan con cada vela", "v725NivelesFijos", true)
        switch("🏃 PERSIGUE PUEDE OPERAR: el agente Persigue se mide siempre en fantasma; cuando acierta 55 % o más con al menos 20 lecturas recientes, el bot puede operarlo. Apagado = solo fantasma", "v80Persigue", false)
        switch("🏛 CONSEJO DE AGENTES: 11 agentes miran el mismo gráfico (tendencia, extremos, impulso, retroceso, mapa, marcador, cinta de medias, escalas 15 s·1 min·4 min, rango, bordes y persigue) y un juez los pesa por cómo vienen acertando en fantasma. Encendido = opina y registra todo en la burbuja y en consejo.csv", "v723Consejo", true)
        switch("🏛 EL CONSEJO DECIDE (modo activo): si el juez está claramente en contra de una entrada, queda en fantasma. Apagado = solo observa, sin tocar ninguna operación", "v723ConsejoActivo", false)
        switch("🔄 DETECTOR DE CAMBIO DE MERCADO (demo y real): después de una buena racha, si los resultados se apagan (de las últimas 4 solo 2 ganadas y ya devolvió 1 u) y el mercado lo confirma, pasa 5 min a fantasma, vuelve a medir la personalidad desde cero y retoma cuando el estilo esté claro (máx. 10 min), cuidando el capital", "v722Cambio", true)
        switch("🛫 ARRANQUE CUIDADOSO (demo y real): mientras la sesión no tenga 1,5 u de ganancia, solo entra con señales que las fantasmas confirmen (el estilo que manda con buen acierto, o el mapa en vivo). Con colchón opera normal; si lo pierde, vuelve a cuidarse. La exigencia se ajusta sola", "v80Arranque", false)
        switch("▶ REANUDAR SOLO TRAS UNA PARADA: si lleva 10 min parado y las fantasmas muestran un estilo claro con 60 % o más, vuelve a operar (con arranque cuidadoso) y te avisa. Apagado = sigue parado hasta que tú lo reanudes", "v721Reanudar", false)
        switch("🎭 SELECTOR DE PERSONALIDAD (demo y real): cada 10 s juegan en fantasma un SEGUIDOR (va con el movimiento) y un CONTRARIO (va contra el extremo). El bot opera con el estilo que va ganando ahora y deja en fantasma el otro. Elige solo qué tan rápido cambiar (memoria de 3, 6 o 12 min) según lo que mejor viene acertando", "v720Personalidad", true)
        switch("🔎 SONDEO ANTES DE OPERAR (demo y real): al empezar, al cambiar de activo o tras más de 5 min sin precio, observa el mercado 90 s sin operar (sigue aprendiendo) y la brújula y el mapa ya opinan desde ahí", "v719Sondeo", true)
        switch("🧭 BRÚJULA DE TENDENCIA (demo y real): mira cuántas ganó SUBE y cuántas BAJA en los últimos 20 min y hacia dónde viene el precio en 5 min. Lo que va claramente EN CONTRA queda en fantasma (se sigue midiendo); a favor o sin tendencia, todo igual. Aprende sola: si las frenadas empiezan a ganar, frena menos", "v717Brujula", true)
        switch("⛔ REGLA DE PARADA TRAS LA RACHA (demo y real): después de la pausa de 2 min, si pierde 2 seguidas espera otros 2 min y hace UNA operación más; si también la pierde, el bot SE DETIENE y te avisa con alarma. Sigue leyendo y aprendiendo; para reanudar toca Reiniciar en la burbuja (o apaga este interruptor). Si gana en cualquier momento, vuelve a lo normal", "v716Parada", true)
        switch("⏸ ESPERAR 1 VELA TRAS UN IMPULSO ESTIRADO: si una jugada que sigue el movimiento aparece con el precio ya estirado (lejos de su promedio o RSI extremo), espera la vela siguiente: si confirma entra, si gira opera el giro. Medido: entrar de una 49,9 %; esperar y confirmar 51,4 %; esperar y girar 53,8 %", "v714Espera", true)
        switch("📏 PROMEDIO ±2σ en el gráfico (puntos durazno): muestra cuándo el precio está estirado (jugada \"Agotamiento a 2σ\")", "v711Bandas", true)
        switch("🛑 SUPERVISOR SAR: revisa cada entrada con la probabilidad calibrada, el deterioro reciente, el contexto del mercado y los modelos de 30/60/120 s. 🟢 opera normal · 🟡 vigilancia (solo entradas con respaldo) · 🔴 pausa de 60–120 s sin dejar de analizar ni de aprender en virtual. Reemplaza la pausa fija por 3 pérdidas", "v77Sar", true)
        switch("✖ CRUCE EMA 4/8/16: jugada que entra cuando la EMA rápida (4) cruza a la media (8) y la lenta (16) y quedan alineadas (▲ compra, ▼ venta). Dibuja las tres medias sobre el gráfico (azul 4, amarillo 8, lila 16). La memoria aprende cuándo sirve", "v76Cruce", true)
        switch("📐 NO OPERAR CONTRA LA TENDENCIA DE 3 MIN: si el precio se movió ≥ 0,5 ATR en 3 minutos solo opera a ese lado; con tendencia débil solo le da más peso a las jugadas a favor. Reemplaza al filtro del canal MM20 (iba retrasado). El canal sigue como jugada \"Canal\" y dibujado en el gráfico", "v75Canal", true)
        switch("🔄 MEMORIA RÁPIDA (experimental): suma a la elección lo que cada jugada hizo en los últimos 8 min y, tras 2 pérdidas seguidas, cambia a la jugada que va ganando ahora. En la grabación de prueba NO mejoró el resultado; enciéndelo en demo para medirlo en vivo", "v74Rapida", false)
        button("📤 Exportar operaciones multi (una fila por operación)", "#22E3FF") {
            val f = java.io.File(filesDir, "multi_operaciones.csv")
            if (!f.exists()) toast("Aún no hay operaciones multi") else exportFile("senalesvotos_multi_", f.readText(), "Operaciones multi")
        }
        button("Autorizar cuenta REAL por hoy", "#F0596B") {
            val et = android.widget.EditText(this); et.hint = "Escribe AUTORIZO"
            android.app.AlertDialog.Builder(this).setTitle("Autorización de cuenta real")
                .setMessage("En modo Real la app tocará Olymp con dinero real cuando encuentre ventaja según lo aprendido, dentro de los límites de riesgo. La autorización vence a medianoche.")
                .setView(et).setPositiveButton("Autorizar") { _, _ ->
                    if (et.text.toString().trim().uppercase() == "AUTORIZO") { Prefs.setString(this, "autorizacionReal", java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())); toast("Cuenta real autorizada hasta medianoche") }
                    else toast("No se autorizó")
                }.setNegativeButton("Cancelar", null).show()
        }
        button("Retirar la autorización real", "#8796AD") { Prefs.setString(this, "autorizacionReal", ""); toast("Autorización retirada") }
        button("📊 Informe V7 (calibración, estrategias, pérdidas, latencias)", "#22E3FF") {
            val txt = try { InformeV7.texto(CaptureService.v7Ref, CaptureService.latRef, Prefs.getString(this, "v7Migracion"), Prefs.getString(this, "v7Informe")) +
                (try { "\n\n" + PilotoTemporalidad().also { p -> Prefs.getString(this, "pilotoV711").takeIf { it.isNotEmpty() }?.let { p.fromJson(org.json.JSONObject(it)) } }.resumen(0.92) } catch (e: Exception) { "" }) } catch (e: Exception) { "El informe se está actualizando, vuelve a tocar en un momento (${e.javaClass.simpleName})" }
            val tv = TextView(this); tv.text = txt; tv.setTextIsSelectable(true); tv.setPadding(px(16), px(8), px(16), px(8)); tv.setTextColor(android.graphics.Color.parseColor("#1B2333"))
            val sv = android.widget.ScrollView(this); sv.addView(tv)
            android.app.AlertDialog.Builder(this).setTitle("Informe V7").setView(sv).setPositiveButton("OK", null)
                .setNeutralButton("Compartir") { _, _ -> val sh = Intent(Intent.ACTION_SEND); sh.type = "text/plain"; sh.putExtra(Intent.EXTRA_TEXT, txt); startActivity(Intent.createChooser(sh, "Compartir informe V7")) }.show()
        }
        button("💾 Exportar copia de la memoria V7", "#22E3FF") {
            Thread { val txt = AlmacenV7.exportar(applicationContext); runOnUiThread { exportFile("senalesvotos_memoria_v7_", txt, "Copia de la memoria V7", "application/json", ".json") } }.start()
        }
        button("📥 Importar copia de la memoria V7", "#8796AD") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT); i.addCategory(Intent.CATEGORY_OPENABLE); i.type = "*/*"; startActivityForResult(i, reqImportV7)
        }
        text("Ajustes del cerebro", 14f, "#22E3FF", true)
        switch("🧠 MOTOR V7 (recomendado): reemplaza a votos y selector. Apagarlo vuelve al motor antiguo de votos", "motorV6", true)
        switch("📍 BURBUJA DEBAJO DEL GRÁFICO: cerrada o abierta se ubica bajo las velas para no taparlas (la app lee las velas de la pantalla: lo que tape la burbuja no lo ve). Abierta, desliza el texto. Apágalo si prefieres moverla a mano", "burbujaBajoGrafico", true)
        switch("🎨 CAPA VISUAL sobre el gráfico de Olymp: zonas de soporte y resistencia, medias, franja de régimen y semáforo. Nunca dibuja sobre una vela ni en verde o rojo", "capaV6", true)
        button("Reiniciar la memoria (vuelve a la semilla histórica)", "#8796AD") { Prefs.setString(this, "v6ResetReq", "1"); toast("Se reinicia al volver a leer el mercado. Exporta una copia antes si la quieres conservar") }
        text("🗳 MOTOR DE VOTOS (Señales VOTOS)", 16f, "#C9A2FF", true)
        switch("🗳 MOTOR DE VOTOS: cada señal (motor, zona, nivel, momentum, tendencia, patrones) vota SUBE o BAJA con un peso que la app aprende en vivo; opera solo si el puntaje supera el umbral (Ajustes). Reemplaza a los filtros de zona, nivel, momentum y termómetro; las pausas por pérdidas siguen igual", "motorVotos", true)
        switch("⏱ ESPERA TRAS SALTO: después de un movimiento brusco del precio espera unos segundos (Ajustes, 120 por defecto) antes de entrar; lo frenado se mide con fantasmas", "esperaSalto", true)
        switch("🧪 PRE-SESIÓN AUTOMÁTICA: al encender, simula 10.000 días con lo aprendido y elige el umbral de votos con más probabilidad de terminar el día en ganancia (solo cambia el umbral)", "presesionAuto", true)
        preInfo = text(presesionText(), 12f, "#C9D3E3")
        button("Correr la pre-sesión ahora", "#C9A2FF") {
            val ctx = applicationContext
            Thread { PreSession.run(ctx, Prefs.getBool(ctx, "presesionAuto", true)); runOnUiThread { preInfo?.text = PreSession.report; toast("Pre-sesión lista") } }.start()
        }
        switch("  Voto MÁQUINA DEL TIEMPO (momentos parecidos, 10.000 repeticiones)", "votoMáq", true)
        switch("  Voto MOTOR", "votoMotor", true)
        switch("  Voto ZONA (reversa en zona extrema)", "votoZona", true)
        switch("  Voto NIVEL (rebote en nivel tocado)", "votoNivel", true)
        switch("  Voto MOMENTUM", "votoMom", true)
        switch("  Voto TENDENCIA (últimos 30 s)", "votoTend", true)
        switch("  Voto PATRONES parecidos", "votoPatr", true)
        switch("  Voto RSI (≤ 40 SUBE · ≥ 60 BAJA) · en observación hasta 100 resultados", "votoRSI", true)
        switch("  Voto PARABOLIC SAR (tendencia de la vela) · en observación hasta 100 resultados", "votoSAR", true)
        switch("  Voto ZIGZAG (estructura HH/HL o LH/LL) · en observación hasta 100 resultados", "votoZZ", true)
        button("Reiniciar lo aprendido por los votos", "#C9A2FF") {
            Prefs.setString(this, "votosResetReq", "1"); toast("Los votos vuelven a la experiencia inicial")
        }
        switch("🚦 SIN FILTROS (v9.28): opera sin zona extrema, nivel tocado, momentum, horario nocturno ni termómetro; se siguen calculando y quedan anotados en cada operación. Las pausas por pérdidas, el salto, los ciclos y el freno de sesión siguen con su propio interruptor", "sinFiltros", false)
        switch("🏃 MOVIMIENTO RÁPIDO: no entra si el precio ya se movió fuerte en los últimos 30 s (más de 1 ATR); lo frenado se mide con fantasmas", "movRapido", true)
        switch("🔁 A 30 S NO SEGUIR EL EXTREMO: cuando operas a menos de 60 s, en sobrecompra solo BAJA y en sobreventa solo SUBE (funciona aunque SIN FILTROS esté activo); lo frenado se mide con fantasmas", "reversa30", true)
        switch("🕙 A 30 S SOLO VELAS DE 10 S: si operas a 30 s y Olymp está en velas de 5 o 15 s, no opera y te avisa que cambies la vela (funciona aunque SIN FILTROS esté activo); lo frenado se mide con fantasmas", "vela10a30", true)
        switch("MOMENTUM EN CONTRA: no opera si la señal de momentum apunta al lado contrario (se mide con fantasmas)", "momentumContra", true)
        switch("HORARIO NOCTURNO: en las horas fijadas abajo (23:00–01:59) solo opera si el nivel tiene los toques mínimos fijados (2); lo demás se mide con fantasmas", "horarioNoche", true)
        switch("PAUSA POR MOVIMIENTO BRUSCO: si hay un salto (3 ATR o el valor de abajo) en 60 s sigue operando, pero si pierde una operación con ese salto de por medio, espera 10 min (sigue aprendiendo)", "pausaBrusco", true)
        switch("MODO META (para cuenta real): al llegar a la meta para (1 h); si el ciclo pierde lo fijado para (30 min); si tras una meta pierde lo fijado, para hasta que lo reinicies. Valores en los campos de abajo", "modoMeta", false)
        switch("TERMÓMETRO DEL MERCADO: solo opera si el motor acertó más del 50 % de sus muestras en los últimos 15 min (si no, espera, aprende y mide el espejo)", "termometro", true)
        switch("Tarjeta fija arriba (apagado = se puede arrastrar)", "fijarTarjeta", false)
        switch("NIVEL TOCADO: solo opera si hay un soporte/resistencia con al menos 1 toque a menos de 0,7 ATR (lo demás se mide con fantasmas)", "nivelTocado", true)
        switch("SOLO ZONA EXTREMA: no opera en zona normal (sigue aprendiendo y midiendo fantasmas)", "soloZonaExtrema", true)
        switch("Zona extrema (sobrecompra/sobreventa): 1.ª operación con el motor; si pierde (sin racha), una inversa para validar dirección", "zonaInversa", true)
        switch("Operar con el candidato MOMENTUM (ruptura de 20 velas o racha de 4) en vez del motor, con cualquier tamaño de vela. Apagado = solo se evalúa en sombra", "momentumTrade", false)
        switch("CAMBIO BLOQUE: bloques de 5 con meta de 3 ganadas; si no cumple, cada 2 min; 2 bloques fallidos → reinicio de 5 min con fantasmas y elección de estrategia (mixta = momentum y si no, el motor)", "cambioBloque", true)
        switch("MODO EXPLORACIÓN: ningún filtro detiene las operaciones (todos se registran para medir cuáles sirven). Apagado = los filtros vuelven a frenar", "modoExploracion", true)
        switch("Capa visual sobre el gráfico: recuadros de las velas leídas, escaneo, soporte/resistencia, proyección y lo que piensa la app", "capaVisual", true)
        switch("Guardar imágenes del gráfico cada 5 s (sin operación abierta) para entrenar una red con este celular", "guardarImagenes", true)
        text("Activo (opcional). Solo se usa si no lo puedo leer en pantalla; si lo escribes y en pantalla veo otro, aviso y no opero. Ej.: Compound Index", 13f, "#8796AD")
        val assetField = EditText(this)
        assetField.setTextColor(Color.parseColor("#E6ECF5"))
        assetField.setBackgroundColor(Color.parseColor("#1B2536"))
        assetField.setPadding(px(10), px(8), px(10), px(8))
        assetField.setText(Prefs.getString(this, "assetManual"))
        assetField.hint = "vacío = automático"
        col.addView(assetField, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        assetFieldRef = assetField
        for ((key, def) in Prefs.DEFAULTS) {
            text(Prefs.LABELS[key] ?: key, 13f, "#8796AD")
            val e = EditText(this)
            e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            e.setTextColor(Color.parseColor("#E6ECF5"))
            e.setBackgroundColor(Color.parseColor("#1B2536"))
            e.setPadding(px(10), px(8), px(10), px(8))
            val v = Prefs.get(this, key)
            e.setText(if (v == v.roundToInt().toFloat()) v.roundToInt().toString() else v.toString())
            e.hint = def.toString()
            col.addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            fields[key] = e
        }
        button("Guardar ajustes", "#6EA8FF") { if (locked()) toast("🔒 Sesión protegida: detén la lectura para cambiar ajustes") else saveSettings() }
        button("Borrar lo aprendido (empezar de cero)", "#F0596B") {
            Learner.reset(this)
            toast("Aprendizaje reiniciado")
        }
        button("Restaurar valores por defecto", "#8796AD") {
            for ((key, def) in Prefs.DEFAULTS) {
                Prefs.set(this, key, def)
                fields[key]?.setText(def.roundToInt().toString())
            }
            toast("Valores restaurados")
        }

        text(
            "Aviso: en operaciones de 1 minuto el precio se mueve casi al azar. Con payout de 93 % necesitas acertar más del 52 % solo para no perder; con 82 %, más del 55 %. " +
            "Antes de usar dinero real, deja que las fantasmas acumulen al menos 50 resultados y revisa que las señales OPERAR superen el mínimo. Nunca dupliques el monto después de perder.",
            13f, "#F2B84B"
        )

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 3)
        }
        if (intent?.getBooleanExtra("verAprendizaje", false) == true) handler.postDelayed({ try { verAprendizaje() } catch (e: Exception) { } }, 400)
    }

    /** V2.1: muestra la última pre-sesión guardada (corre sola al iniciar la lectura). */
    private var preInfo: android.widget.TextView? = null
    private fun presesionText(): String {
        val f = java.io.File(filesDir, "presesion.txt")
        return if (PreSession.lastRunT > 0) PreSession.report
            else if (f.exists()) "Última pre-sesión (corre sola cada vez que inicias la lectura):\n" + f.readText().trim()
            else "La pre-sesión corre sola al tocar \"Iniciar lectura de pantalla\"; aquí verás el resultado."
    }

    override fun onResume() {
        preInfo?.text = presesionText()
        super.onResume()
        CaptureService.debugWanted = true
        handler.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        CaptureService.debugWanted = false
        handler.removeCallbacks(refresher)
    }

    private fun refresh() {
        val overlayOk = Settings.canDrawOverlays(this)
        status.text = when {
            !overlayOk -> "Paso 1 pendiente: permite la burbuja."
            CaptureService.running -> "Activo. Abre Olymp Trade y mira la burbuja."
            else -> "Listo para iniciar (paso 2)."
        }
        status.setTextColor(Color.parseColor(if (CaptureService.running) "#2FBF8F" else "#F2B84B"))
        info.text = CaptureService.lastInfo
        val enabledList = try {
            Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        } catch (e: Exception) {
            ""
        }
        val enabled = enabledList.contains("$packageName/", ignoreCase = true)
        val connected = TapService.instance != null
        a11yStatus.text = when {
            connected -> "Toques automáticos: funcionando ✓" + if (Prefs.autoTrade(this)) " · modo AUTO encendido" else " · enciende el interruptor de abajo"
            enabled -> "Toques automáticos: activado en Ajustes, pero Android no lo está ejecutando. Apágalo y vuelve a encenderlo en Accesibilidad."
            else -> "Toques automáticos: NO activado en Accesibilidad (paso 3)."
        }
        a11yStatus.setTextColor(Color.parseColor(if (connected) "#2FBF8F" else "#F2B84B"))
        val bmp = CaptureService.debugBitmap
        if (bmp != null && CaptureService.running) preview.setImageBitmap(bmp)
    }

    private fun startCapture() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Primero permite la burbuja (paso 1)")
            return
        }
        if (CaptureService.running) {
            toast("Ya está activo")
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    @Deprecated("Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqImportV7) {
            val u = data?.data
            if (resultCode != RESULT_OK || u == null) { toast("No elegiste archivo"); return }
            Thread {
                val msg = try { AlmacenV7.importar(applicationContext, contentResolver.openInputStream(u)!!.bufferedReader().readText()) } catch (e: Exception) { "No pude leer el archivo: ${e.message}" }
                runOnUiThread { android.app.AlertDialog.Builder(this).setTitle("Importar memoria V7").setMessage(msg).setPositiveButton("OK", null).show() }
            }.start()
            return
        }
        if (requestCode == reqRestore) {
            val tree = data?.data
            if (resultCode != RESULT_OK || tree == null) { toast("No elegiste carpeta"); return }
            toast("Restaurando…")
            Thread {
                val msg = Restore.fromTree(applicationContext, tree)
                runOnUiThread {
                    try { android.app.AlertDialog.Builder(this).setTitle("Restauración").setMessage(msg).setPositiveButton("OK", null).show() } catch (e: Exception) { toast(msg.take(200)) }
                }
            }.start()
            return
        }
        if (requestCode != reqCapture) return
        if (resultCode != RESULT_OK || data == null) {
            toast("Sin permiso de captura no puedo leer el gráfico")
            return
        }
        val i = Intent(this, CaptureService::class.java)
            .putExtra(CaptureService.EXTRA_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_DATA, data)
        startForegroundService(i)
        toast("Listo. Abre Olymp Trade.")
    }

    private fun applyRecommended() {
        for ((k, v) in listOf("modoAprendizaje" to false, "topeDiario" to true, "rachaProtegida" to true, "fantasmaVolteo" to true, "pausaDosSeguidas" to true,
            "esperaTrasResultado" to false, "modoActivo" to true, "bloquear15s" to true, "bloquearVaiven" to true, "vencimientoAuto" to true,
            "liderBruscoAprendizaje" to true, "bajaPrioridadDebiles" to true, "selectorEstrategias" to true, "motorVotos" to true)) Prefs.setBool(this, k, v)
        Prefs.set(this, "expirySec", 20f); Prefs.set(this, "vaivenPausaSeg", 240f); Prefs.set(this, "activoMinTranquilo", 53f); Prefs.set(this, "activoMinBrusco", 55f); Prefs.set(this, "pausaDosSeg", 120f)
        Prefs.set(this, "rachaPausaSeg", 180f); Prefs.set(this, "fantasmaVolteoSeg", 10f)
    }

    private fun saveSettings() {
        assetFieldRef?.let { Prefs.setString(this, "assetManual", it.text.toString().trim()) }
        val oldCandle = Prefs.get(this, "candleSec")
        for ((key, e) in fields) {
            val v = e.text.toString().replace(',', '.').toFloatOrNull()
            if (v != null && v >= 0f) Prefs.set(this, key, v)
        }
        // Si el usuario cambia la duración de vela, se olvida la duración confirmada antes (él decide).
        if (Prefs.get(this, "candleSec") != oldCandle) Prefs.set(this, "candleConfirmed", 0f)
        val c = Prefs.config(this)
        if (!c.autoZone && (c.top >= c.bottom || c.left >= c.right)) {
            toast("Revisa la zona: el borde superior debe ser menor que el inferior, y el izquierdo menor que el derecho")
        } else {
            toast("Ajustes guardados")
        }
    }

    /** V2.0: con la sesión protegida y la lectura encendida, los ajustes quedan bloqueados. */
    private fun locked() = Prefs.getBool(this, "sesionProtegida", true) && CaptureService.running

    private fun switchRefresh(b: android.widget.CompoundButton, key: String) {
        b.setOnCheckedChangeListener { bb, checked ->
            if (locked() && key != "sesionProtegida" && key != "autoTrade" && key != "emergenciaV7" && key != "v7Explorar" && key != "multiOperacion" && key != "multiToqueCentro" && key != "v74Rapida" && key != "v75Canal" && key != "v76Cruce" && key != "v77Sar" && key != "v711Piloto" && key != "v711Bandas" && key != "v714Espera" && key != "v715CuidarRacha" && key != "v716Parada" && key != "v717Brujula" && key != "v719Sondeo" && key != "v720Personalidad" && key != "v721Arranque" && key != "v80Arranque" && key != "v721Reanudar" && key != "v722Cambio" && key != "v723Consejo" && key != "v723ConsejoActivo" && key != "v725NivelesFijos" && key != "v725Persigue" && key != "v80Persigue" && key != "v729SeguirEje" && key != "v729Proteccion" && key != "v729CapaLimpia" && key != "v729PilotoCambia" && key != "v730Criterio" && key != "v730Freno" && key != "v81Entradas" && key != "v82SinExploracion" && key != "v730Contexto" && key != "v80Exploracion" && key != "modoAprendizaje" && key != "modoActivo" && key != "rachaProtegida" && key != "pausaDosSeguidas" && key != "esperaTrasResultado" && key != "fantasmaVolteo" && key != "bloquearVaiven") { bb.setOnCheckedChangeListener(null); bb.isChecked = !checked; toast("🔒 Sesión protegida: detén la lectura para cambiar esto"); switchRefresh(bb, key); return@setOnCheckedChangeListener }
            Prefs.setBool(this, key, checked)
        }
    }

    private fun switch(label: String, key: String, def: Boolean = true) {
        val sw = Switch(this)
        sw.text = label
        sw.textSize = 14f
        sw.setTextColor(Color.parseColor("#DCE6F5"))
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        sw.thumbTintList = android.content.res.ColorStateList(states, intArrayOf(Color.parseColor("#22E3FF"), Color.parseColor("#5A6A85")))
        sw.trackTintList = android.content.res.ColorStateList(states, intArrayOf(Color.parseColor("#6622E3FF"), Color.parseColor("#33445C")))
        sw.isChecked = Prefs.getBool(this, key, def)
        sw.setPadding(0, px(8), 0, px(8))
        sw.setOnCheckedChangeListener { b, checked ->
            if (locked() && key != "sesionProtegida" && key != "autoTrade" && key != "emergenciaV7" && key != "v7Explorar" && key != "multiOperacion" && key != "multiToqueCentro" && key != "v74Rapida" && key != "v75Canal" && key != "v76Cruce" && key != "v77Sar" && key != "v711Piloto" && key != "v711Bandas" && key != "v714Espera" && key != "v715CuidarRacha" && key != "v716Parada" && key != "v717Brujula" && key != "v719Sondeo" && key != "v720Personalidad" && key != "v721Arranque" && key != "v80Arranque" && key != "v721Reanudar" && key != "v722Cambio" && key != "v723Consejo" && key != "v723ConsejoActivo" && key != "v725NivelesFijos" && key != "v725Persigue" && key != "v80Persigue" && key != "v729SeguirEje" && key != "v729Proteccion" && key != "v729CapaLimpia" && key != "v729PilotoCambia" && key != "v730Criterio" && key != "v730Freno" && key != "v81Entradas" && key != "v82SinExploracion" && key != "v730Contexto" && key != "v80Exploracion" && key != "modoAprendizaje" && key != "modoActivo" && key != "rachaProtegida" && key != "pausaDosSeguidas" && key != "esperaTrasResultado" && key != "fantasmaVolteo" && key != "bloquearVaiven") {
                b.setOnCheckedChangeListener(null); b.isChecked = !checked
                toast("🔒 Sesión protegida: detén la lectura para cambiar esto"); switchRefresh(b, key)
                return@setOnCheckedChangeListener
            }
            Prefs.setBool(this, key, checked)
        }
        col.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun exportCsv() {
        exportFile("senalesvotos_historial_", History.csvText(this), "Enviar historial")
    }

    /** v9.12: ZIP con las últimas imágenes etiquetadas del gráfico (en segundo plano). */
    private fun exportImages() {
        val n = ChartImages.count(filesDir)
        if (n == 0) {
            toast("Aún no hay imágenes etiquetadas")
            return
        }
        toast("Preparando ZIP con hasta 8.000 de $n imágenes…")
        Thread {
            val name = "senalesvotos_imagenes_" + java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.US).format(java.util.Date()) + ".zip"
            try {
                var count = 0
                var uri: android.net.Uri? = null
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues()
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    values.put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SenalesVOTOS")
                    uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) contentResolver.openOutputStream(uri)?.use { count = ChartImages.zipTo(filesDir, it) }
                } else {
                    val f = java.io.File(getExternalFilesDir(null) ?: filesDir, name)
                    f.outputStream().use { count = ChartImages.zipTo(filesDir, it) }
                }
                runOnUiThread {
                    toast("Guardado en Descargas/SenalesVOTOS/$name ($count imágenes)")
                    if (uri != null) {
                        val share = Intent(Intent.ACTION_SEND)
                        share.type = "application/zip"
                        share.putExtra(Intent.EXTRA_STREAM, uri)
                        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        startActivity(Intent.createChooser(share, "Enviar imágenes"))
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { toast("No pude exportar las imágenes: ${e.message}") }
            }
        }.start()
    }

    private fun exportFile(prefix: String, text: String, title: String, mime: String = "text/csv", ext: String = ".csv") {
        val name = prefix + java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.US).format(java.util.Date()) + ext
        val bytes = text.toByteArray()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues()
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                values.put(MediaStore.MediaColumns.MIME_TYPE, mime)
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SenalesVOTOS")
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri == null) {
                    toast("No pude crear el archivo en Descargas")
                    return
                }
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                lastCsvUri = uri
                toast("Guardado en Descargas/SenalesVOTOS/$name")
                val share = Intent(Intent.ACTION_SEND)
                share.type = mime
                share.putExtra(Intent.EXTRA_STREAM, uri)
                share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(share, title))
            } else {
                val dir = getExternalFilesDir(null) ?: filesDir
                val f = java.io.File(dir, name)
                f.writeBytes(bytes)
                toast("Guardado en ${f.absolutePath}")
            }
        } catch (e: Exception) {
            toast("No pude exportar: ${e.message}")
        }
    }

    private fun shareReport() {
        val share = Intent(Intent.ACTION_SEND)
        share.type = "text/plain"
        share.putExtra(Intent.EXTRA_SUBJECT, "Reporte Señales VOTOS")
        share.putExtra(Intent.EXTRA_TEXT, "Reporte Señales VOTOS\n\n" + History.report(this))
        startActivity(Intent.createChooser(share, "Compartir reporte"))
    }

    private fun px(v: Int): Int = (v * dp).roundToInt()

    private fun text(s: String, size: Float, color: String, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setTextColor(Color.parseColor(color))
        if (bold) t.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD))
        t.setPadding(0, px(8), 0, px(4))
        // V5.2: títulos de sección con aire arriba, letras espaciadas y un brillo suave del color de la sección.
        if (bold && size >= 15f) {
            t.setPadding(0, px(22), 0, px(6)); t.letterSpacing = 0.05f
            t.setShadowLayer(px(8).toFloat(), 0f, 0f, (Color.parseColor(color) and 0x00FFFFFF) or 0x66000000)
        }
        col.addView(t)
        return t
    }

    /** V8.6: muestra el informe que el bot escribe solo cada minuto (no hace falta mandar la sesión a nadie). */
    private fun verAprendizaje() {
        val f = java.io.File(filesDir, "informe_aprendizaje.txt")
        val txt = if (f.exists()) f.readText() else "Todavía no hay informe: el bot lo escribe cada minuto mientras lee la pantalla."
        val tv = android.widget.TextView(this); tv.text = txt; tv.textSize = 11f; tv.typeface = android.graphics.Typeface.MONOSPACE
        tv.setTextColor(android.graphics.Color.parseColor("#E5E7EB")); tv.setPadding(30, 24, 30, 24); tv.setTextIsSelectable(true)
        val sv = android.widget.ScrollView(this); sv.addView(tv); sv.setBackgroundColor(android.graphics.Color.parseColor("#0F1419"))
        android.app.AlertDialog.Builder(this).setTitle("📈 Lo que aprendió").setView(sv).setPositiveButton("Cerrar", null).show()
    }

    private fun button(label: String, color: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.textSize = 15f
        // V5.2: botón de contorno neón con relleno translúcido.
        val bc = Color.parseColor(color)
        b.setTextColor(bc)
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD))
        b.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = px(14).toFloat(); setColor((bc and 0x00FFFFFF) or 0x22000000); setStroke(px(1) + 1, bc)
        }
        b.setPadding(px(12), px(12), px(12), px(12))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = px(10)
        col.addView(b, lp)
        b.setOnClickListener { onClick() }
        return b
    }

    private fun toast(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    }
}
