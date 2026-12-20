package co.santiago.senales60s

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.DisplayMetrics
import android.view.WindowManager
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Servicio que captura la pantalla, lee el gráfico y los precios, evalúa fantasmas y actualiza la burbuja. */
class CaptureService : Service() {

    companion object {
        /** v9.19: distancia máxima (en ATR) para que un nivel tocado "cuente" como cercano. */
        const val TOUCHED_MAX_ATR = 0.7
        const val ACTION_STOP = "co.santiago.senalesvotos.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "lectura"

        @Volatile var running = false
        /** V7: motor y latencias del servicio en marcha (para el informe de la pantalla principal). */
        @Volatile var v7Ref: MotorV7? = null
        @Volatile var latRef: Latencias? = null
        @Volatile var debugWanted = false
        @Volatile var debugBitmap: Bitmap? = null
        @Volatile var lastInfo = "Detenido"
    }

    private var projection: MediaProjection? = null
    private var vdisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var bg: Handler? = null
    private val main = Handler(Looper.getMainLooper())
    private var overlay: Overlay? = null
    private val engine = SignalEngine()
    private val ghosts = GhostTracker()
    private var prices: PriceReader? = null
    private var scale: PriceScale? = null
    private var payoutRead: Int? = null
    private var candleRead: Int? = null
    private var lastSlot = -1L
    private var upFrames = 0
    private var lastSampleT = 0L
    private var downFrames = 0
    private var lastConsist = 0.0
    @Volatile private var ocrUp: Rect? = null
    @Volatile private var ocrDown: Rect? = null
    @Volatile private var a11yUp: Rect? = null
    @Volatile private var a11yDown: Rect? = null
    @Volatile private var tapInfo = ""
    /** Modo confirmación: tras una pérdida real, los dictámenes son fantasma hasta acertar confirmK seguidos. */
    @Volatile private var confirmLeft = 0
    /**
     * Fantasmas cortas: cada 5 s se anota la dirección del modelo y se revisa a los 30 s.
     * Validado con 2 días grabados: operar solo si el modelo acertó ≥60 % de las del último minuto
     * fue el único filtro positivo ambos días (+5,6 y +4,9 por $1, frente a −3,6 y −5,5 sin filtro).
     */
    private class Short(val t: Long, val dir: Int, val entry: Double, val atr: Double) {
        var hit: Int = -1   // -1 pendiente, 1 acierto, 0 fallo, 2 sin movimiento claro
    }
    private val shorts = ArrayDeque<Short>()
    private var lastShort = 0L
    @Volatile private var shortHits = 0
    @Volatile private var shortN = 0
    @Volatile private var shortOk = true
    /** Lecturas del saldo de Olymp (hora, saldo) y operaciones tocadas esperando su resultado real. */
    private val balHist = ArrayDeque<Pair<Long, Double>>()
    private val awaitingOlymp = ArrayList<Ghost>()
    @Volatile private var olympMatch = 0
    @Volatile private var olympFixed = 0
    /** Refresco tras 2 pérdidas reales seguidas: pausa de operaciones reales, sin perder lo aprendido. */
    private var realLossStreak = 0
    @Volatile private var refreshUntil = 0L
    private var confirmTarget = 0
    /** Historial de lecturas de precio validadas (hora, precio) de los últimos ~2,5 min. */
    private val priceHist = ArrayDeque<Pair<Long, Double>>()
    private var lastGoodPrice: Double? = null
    private var lastGoodT = 0L
    private var lastPayoutUsed = 85.0
    private var lastAtrPrice = 0.0
    /** v9.5 · H1: duración de vela con estados (confirmada / configurada / desconocida / contradictoria). */
    private lateinit var dur: CandleDuration
    @Volatile private var durStatus: DurStatus? = null
    @Volatile private var durGate = true
    /** v9.5 · trazabilidad: versión, sesión, número de predicción, texto OCR de la franja superior. */
    private var appVersion = ""
    private var sessionId = ""
    private var predSeq = 0L
    private var topTextLast = ""
    /** v9.5 · modelo candidato en sombra, uno por clave de aprendizaje (activo · vela). Nunca decide. */
    private val shadows = HashMap<String, ShadowModel>()
    /** v9.5 · H1b: ventanas de operaciones reales abiertas (inicio, fin, id de la predicción). */
    private val tradeWins = ArrayDeque<Triple<Long, Long, Long>>()
    @Volatile private var cleanLabels = true
    /** v9.6: lecturas directas de Olymp por accesibilidad (hilo propio), payout y activo con estado. */
    private var a11yThread: HandlerThread? = null
    private var a11yHandler: Handler? = null
    @Volatile private var a11yTop: OlympTop? = null
    @Volatile private var a11yTopT = 0L
    private var a11yTopUsedT = 0L
    private val payoutState = PayoutState()
    private val assetState = AssetState()
    @Volatile private var payoutStatus: PayoutStatus? = null
    @Volatile private var assetStatus: AssetStatus? = null
    @Volatile private var lastOverlay = false
    private var assetGate = true
    /** v9.7: vencimiento visto en Olymp (panel o última operación) y momento; protección si no coincide con el esperado. */
    @Volatile private var expirySeen = 0
    @Volatile private var expirySeenT = 0L
    private var expiryGate = true
    @Volatile private var ocrBtnT = 0L
    /**
     * v9.8: guardia de régimen con CUSUM sobre muestras limpias (simulación: 10 % de falsas alarmas por hora frente
     * a 94 % de la guardia antigua de "<35 % en 20"). Si salta, pausa 5 min y se reinicia.
     */
    private val guardCusum = Cusum(0.51, 5.0, 0.11)
    @Volatile private var guardUntil = 0L
    /** v9.8: motivos por los que no se operó en cada chequeo de 5 s (últimos 5 min) y última señal operable. */
    private val noTradeReasons = ArrayDeque<Pair<Long, String>>()
    @Volatile private var lastOperableT = 0L
    /** v9.9: reanálisis tras racha ganadora interrumpida, lectura fresca acumulada y última búsqueda de patrones. */
    private val rean = Reanalysis(2)
    private var reanFreshMs = 0L
    private var reanLastFrameT = 0L
    @Volatile private var reanMsgUntil = 0L
    @Volatile private var lastMatch: PatternMemory.Match? = null
    private var lastCandles: List<Candle> = emptyList()
    /** V2.5: SAR, ZigZag y fuerza de vela de este cuadro; RSI del motor. */
    @Volatile private var lastTa: TechAnalysis.Result? = null
    /** V4.1: tester en vivo (proyección 20/30/60 s que aprende sola + seguimiento de cada operación). */
    private val tester = LiveTester()
    /** V4.2: escudo de ganancias, técnicas de los videos y coincidencia app–Olymp. */
    private val shield = ProfitShield()
    /** V4.3: resultados reales por tamaño de vela (refuerzo de lo que funciona en la vela actual). */
    private val candleStats = CandleStats()
    /** V4.4: rebote medido. */
    private val rebote = ReboteGate()
    /** V5.0: lecciones visibles de cada operación y por qué se eligió la estrategia. */
    private val lessons = ArrayDeque<List<String>>()
    @Volatile private var pickWhy = ""
    @Volatile private var reboteText = ""
    @Volatile private var velaSecNow = 0
    private val tecStats = TecStats()
    @Volatile private var lastTec: Tecnicas.Result? = null
    private var agreeC = 0.0
    private var agreeN = 0.0
    @Volatile private var lastTraceText = ""
    @Volatile private var curRsi = Double.NaN
    /** V2.5: tras un toque que no llegó, se libera el turno y se reintenta 3 s después con la señal fresca. */
    private var retryAfterT = 0L
    private var tapFailN = 0
    private val probBand = ProbBand()
    /** V2.6 · RITMO: último dictamen resuelto (cuándo, dirección, si ganó, activo). */
    private class LastRes(val t: Long, val dir: Int, val win: Boolean, val asset: String)
    @Volatile private var lastDictRes: LastRes? = null
    private val assetStats = AssetStats()
    /** v9.11: regla de zona extrema, cuenta visible en Olymp y patrones observados en vivo pendientes de su resultado a 60 s. */
    private val zoneRule = ZoneRule()
    @Volatile private var accountSeen = ""
    private class LivePat(val id: String, val t: Long, val fp: FloatArray, val price: Double, val atr: Double, val asset: String, val vela: Int, val dir: Int, val account: String)
    private val livePats = ArrayDeque<LivePat>()
    private var livePatN = 0
    @Volatile private var liveStored = 0
    /** v9.12: última señal del candidato momentum y diagnósticos de pérdidas de la sesión. */
    @Volatile private var lastMom = MomentumCandidate.Signal(0, "")
    private val lossDiags = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** v9.13: capa visual sobre el gráfico (opción A). */
    private var vision: VisionOverlay? = null
    private var scanIdx = 0
    /** v9.16: calentamiento (60 s de análisis antes de la 1.ª operación) y lectura completa continua desde cuándo. */
    private var warmUntil = 0L
    private var readySince = 0L
    /** v9.17: cambio bloque. */
    private val blocks = BlockManager()
    @Volatile private var blockMsg = ""
    @Volatile private var blockMsgUntil = 0L
    /** v9.18: niveles fijos de soporte/resistencia (se miden, no deciden) y aciertos de la sesión por motor. */
    private val levels = LevelTracker()
    /** v9.19: fantasmas de lo que frenan los filtros "nivel tocado" y "solo zona extrema". */
    private val filtered = FilteredGhosts()
    /** v9.20: pausa de 6 min tras 2 pérdidas seguidas o si la sesión devuelve la mitad de lo ganado. */
    private val pause = PauseGuard()
    /** v9.21: termómetro del mercado (acierto del motor en sus muestras de los últimos 15 min, por activo). */
    /** VOTOS V1: motor de votos con pesos aprendidos en vivo. */
    private val voteEng = VoteEngine()
    /** VOTOS V1.4: máquina del tiempo (momentos parecidos + 10.000 repeticiones). */
    private val tm = TimeMachine()
    /** V2.0: selector de estrategias, escenario, sesión protegida. */
    private val bandit = StrategyBandit()
    private val book = SessionBook()
    @Volatile private var regimeNow = Regime.TRANQUILO
    @Volatile private var lastPick: StrategyBandit.Pick? = null
    @Volatile private var lastSignals: IntArray? = null
    private var lastRegimeT = 0L
    private var noPickSince = 0L
    private var lastBookSaveT = 0L
    private var banditLearnN = 0
    /** V2.1: lo aprendido solo se guarda si antes se cargó (evita pisarlo con valores iniciales si la lectura no arranca). */
    @Volatile private var stateLoaded = false
    /** V2.3 · MODO APRENDIZAJE (demo): opera en cada oportunidad para aprender de operaciones reales. Se apaga solo al detener. */
    private fun learnMode() = Prefs.getBool(this, "modoAprendizaje", false)
    /** V2.7 · MODO ACTIVO: operación normal frecuente con la selectividad aprendida (el aprendizaje manda si está encendido). */
    private fun activeMode() = !learnMode() && Prefs.getBool(this, "modoActivo", false)
    /** V2.7: control de pérdidas del modo activo: tras 4 pérdidas reales seguidas, 5 min de lectura y retoma sola. */
    @Volatile private var activeLossRun = 0
    @Volatile private var activePauseUntil = 0L
    /** V2.8: acierto por estrategia y escenario solo con dictámenes (lo que usa el modo activo). */
    private val dictStats = DictStats()
    /** V2.8: última operación (o arranque) del modo activo, para la espera máxima sin operar. */
    @Volatile private var activeLastT = 0L
    @Volatile private var activeRelax = 0.0
    @Volatile private var activeMinNow = Pair(0.53, 0.55)
    /**
     * V2.9 · RACHA PROTEGIDA (idea del usuario, simulada en 1.400 operaciones reales del 2 y 3-nov: −32,6 → −2,1 montos):
     * tras una racha de ≥ 2 ganadas, si pierde una, la siguiente va VOLTEADA; si la volteada también pierde,
     * espera 3 min (sigue leyendo y aprendiendo) y vuelve a empezar. Funciona en modo aprendizaje, activo y normal.
     */
    private val guard = StreakGuard()
    /** V2.9.2 · ESPERA TRAS RESULTADO: tras conocer el resultado de una operación real, N s leyendo antes de decidir. */
    @Volatile private var resultWaitUntil = 0L
    private fun waitAfterOn() = Prefs.getBool(this, "esperaTrasResultado", false)
    /**
     * V2.9.3 · FANTASMA DE VOLTEO (idea del usuario): cuando toca voltear, primero una operación fantasma en la dirección
     * volteada durante N s (Ajustes, 10). Si el precio va hacia allá, la real va volteada; si no (fue un rebote), va normal.
     * Simulado en 115 situaciones de volteo: 52,2 % (volteo inmediato) → 53,6–54,5 % (con fantasma de 10–30 s).
     */
    private class GhostConf(val t: Long, val dir: Int, val p0: Double) { var result = 0; var p1 = 0.0 }
    @Volatile private var ghostConf: GhostConf? = null
    @Volatile private var lastGhostConfText = ""
    /**
     * V3.0 · PAUSA DE VAIVÉN: en escenario vaivén (44 % en 43 operaciones reales) no opera durante 4 min (Ajustes):
     * sigue leyendo el mercado y midiendo fantasmas; al terminar retoma sola. Una nueva pausa solo empieza si el
     * vaivén vuelve después de haber salido de él, o 4 min después de retomar.
     */
    /**
     * V4.0 · TOPE DIARIO EN % DEL SALDO: con el primer saldo del día leído en pantalla (sin operación abierta) se fija
     * el saldo inicial; si el saldo limpio cae ese % (Ajustes, 5 por defecto), la app deja de operar hasta el día siguiente
     * (o hasta "Reiniciar tope" en Ajustes). Sigue leyendo y aprendiendo en sombra.
     */
    @Volatile private var topeHit = false
    @Volatile private var topeBal = 0.0
    private fun topeOn() = Prefs.getBool(this, "topeDiario", true)
    private fun topePct() = Prefs.get(this, "topeDiarioPct").toDouble().coerceIn(0.5, 100.0)
    private fun topeStart(): Double {
        val today = java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(java.util.Date())
        if (Prefs.getString(this, "topeFecha") != today) return 0.0
        return Prefs.get(this, "topeSaldoInicio").toDouble()
    }
    @Volatile private var vaivenUntil = 0L
    @Volatile private var vaivenLeft = true
    @Volatile private var vaivenGhostN = 0
    @Volatile private var vaivenGhostW = 0
    private fun vaivenOn() = Prefs.getBool(this, "bloquearVaiven", true)
    private fun vaivenMs() = Prefs.get(this, "vaivenPausaSeg").toLong().coerceIn(30L, 1800L) * 1000L
    /** V3.0: en brusco, también en modo aprendizaje, solo la mejor estrategia del escenario (tabla de dictámenes). */
    private fun bruscoLeaderLearn() = Prefs.getBool(this, "liderBruscoAprendizaje", true)
    private fun lowPriorityArms(): BooleanArray? {
        if (!Prefs.getBool(this, "bajaPrioridadDebiles", true)) return null
        val wk = if (Prefs.getBool(this, "refuerzoVela", true) && velaSecNow > 0) candleStats.weak(velaSecNow) else null
        return BooleanArray(StrategyBandit.N) { a -> val (ac, n) = dictStats.stat(a, regimeNow); (n >= 30 && ac < 0.50) || wk?.get(a) == true }
    }
    @Volatile private var lastGhostConfT = 0L
    private fun ghostFlipOn() = Prefs.getBool(this, "fantasmaVolteo", true)
    private fun ghostFlipMs() = Prefs.get(this, "fantasmaVolteoSeg").toLong().coerceIn(3L, 60L) * 1000L
    private fun guardOn() = Prefs.getBool(this, "rachaProtegida", true)
    /** V2.2: últimos resultados en sombra de cada estrategia (para la "Racha fantasma"). */
    private class ShadowRec(val t: Long, val arm: Int, val regime: Regime, val asset: String, val win: Boolean)
    private val shadowRecent = ArrayDeque<ShadowRec>()
    private fun banditOn() = votesOn() && Prefs.getBool(this, "selectorEstrategias", true)
    @Volatile private var preMsgUntil = 0L
    @Volatile private var lastVote: VoteEngine.Decision? = null
    /** VOTOS V1.1: hilo propio para el guardado automático de reportes (no frena la lectura). */
    private val saveExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "guardado").apply { priority = Thread.MIN_PRIORITY } }   // V7.28: el guardado nunca le quita CPU a la lectura
    @Volatile private var saving = false
    @Volatile private var overlayWarn = ""
    @Volatile private var overlayWarnUntil = 0L
    private var voteLearnN = 0
    /** V6.0 · CEREBRO DE RÉGIMEN: régimen → estrategia → memoria por vela y vencimiento. Reemplaza a votos y selector. */
    private var v6: MotorV7? = null
    @Volatile private var v6Dec: MotorV7.Decision? = null
    // ── V8.3 · escáner de señales + tarjeta compacta ──
    private val escaner = Escaner()
    // V8.5 · supervivencia (Vida), ciclo de vida de cada operación y compuerta central de controles
    private val vida = Vida()
    private val ciclo = Ciclo()
    private val manuales = Manuales()
    // V8.6 · cerebro único, gestor de sesión y libreta de aprendizaje
    private val cerebro = Cerebro()
    private val gestor = GestorSesion()
    private val libreta = Libreta()
    private val auditor = Auditor()
    private val retro = EsperaRetroceso()
    /** V8.7.2: volatilidad para el retroceso; si el cerebro aún calienta, usa la de la vida (lista antes, con las velas de la pantalla). */
    private fun atrRetro(): Double = cerebro.ultAtr.takeIf { it.isFinite() && it > 0 } ?: vida.ctxActual?.atr?.takeIf { it.isFinite() && it > 0 } ?: 0.0
    val niveles = Niveles()   // V8.9: motor de soportes y resistencias dinámicos
    private val decisor by lazy { niveles.estadoDe = { id -> ciclo.reg(id)?.let { r -> r.estado.name.lowercase() + (if (r.detalle.isNotEmpty()) " " + r.detalle else "") } ?: "" }
        Decisor(escaner, vida, compuerta, ciclo, cerebro, auditor, niveles) }
    private var cerebroGuardT = 0L; private var informeT = 0L; private var autoAntes = true
    private fun gestorOn() = Prefs.getBool(this, "gestorOn", true)
    private fun cerebroOn() = Prefs.getBool(this, "cerebroOn", true)
    private fun vencClave(): Int = (((effHorizonMs() / 1000).toInt() + 2) / 5) * 5
    private fun activoClave(): String = (v6?.activo ?: assetKey).ifEmpty { "?" }
    private fun ajustarGestor() { gestor.meta = Prefs.get(this, "gsMeta").toDouble(); gestor.tope = Prefs.get(this, "gsTope").toDouble()
        gestor.lockPct = Prefs.get(this, "gsLockPct") / 100.0; gestor.lockN = Prefs.get(this, "gsLockN").toInt(); gestor.minPerdidas = Prefs.get(this, "gsMinPerd").toInt()
        gestor.rachaCosecha = Prefs.get(this, "gsRacha").toInt(); gestor.churnN = Prefs.get(this, "gsChurnN").toInt(); gestor.churnPct = Prefs.get(this, "gsChurnPct") / 100.0
        cerebro.umbral = Prefs.get(this, "cerebroUmbral") / 100.0 }
    /** Lo que se ve en la tarjeta: 3 líneas cortas. */
    private fun lineasTarjeta(now: Long): List<String> {
        val l = ArrayList<String>()
        try { val lec = cerebro.leer(now, activoClave(), vencClave(), emptyMap()); val (s, txt) = cerebro.semaforo(lec.clave)
            l.add("🧠 " + (if (lec.x == null) (if (cerebro.velasListas() >= 41) "esperando precio" else "calentando ${cerebro.velasListas()}/41 velas") else (if (lec.dir > 0) "▲" else "▼") + " ${(lec.p * 100).roundToInt()}%") + " · $s $txt") } catch (e: Exception) { }
        if (gestorOn()) l.add(gestor.linea())
        libreta.lineaUltima().takeIf { it.isNotEmpty() }?.let { l.add(it) }
        retro.linea(now)?.let { l.add(it) } ?: decisor.ultMesa.takeIf { it.isNotEmpty() }?.let { l.add("🗳 " + it) }
        try { l.add(niveles.linea()) } catch (e: Exception) { }
        if (toquesSinApertura >= 3) l.add("⚠ Olymp no abrió $toquesSinApertura toques seguidos: revisa saldo demo/avisos y toca ▶")
        auditor.avisoVigente(now)?.let { l.add(it) }
        return l
    }
    /** V8.9.1: Olymp no abrió la operación tras el toque; a la 3.ª seguida el bot se detiene y suena la alarma. */
    private fun toqueSinAbrir(t: Long) { toquesSinApertura++
        if (toquesSinApertura == 3) { val msg = "⚠ TOQUES SIN ABRIR: 3 toques seguidos y Olymp no abrió ninguna operación. Revisa la pantalla de Olymp (saldo demo suficiente para el monto, avisos o ventanas abiertas)"
            try { EventosSesion.anotar(applicationContext, t, "toques_sin_abrir", 0L, msg) } catch (e: Exception) { }; alarmaGestor(msg) } }
    private fun alarmaGestor(texto: String) {
        try { val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel("gestor", "Gestor de sesión (alarma)", NotificationManager.IMPORTANCE_HIGH)
            ch.enableVibration(true); ch.vibrationPattern = longArrayOf(0, 500, 250, 500)
            nm.createNotificationChannel(ch)
            val pi = PendingIntent.getActivity(this, 79, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(79, Notification.Builder(this, "gestor").setSmallIcon(R.drawable.ic_stat).setContentTitle(texto.substringBefore(":"))
                .setContentText(texto + " · toca ▶ en la tarjeta para otra sesión").setCategory(Notification.CATEGORY_ALARM).setContentIntent(pi).setAutoCancel(true).build())
            (getSystemService(Vibrator::class.java))?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 500, 250, 500), -1))
            alarma?.stop()
            val r = android.media.RingtoneManager.getRingtone(this, android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION))
            r?.play(); alarma = r
            android.os.Handler(Looper.getMainLooper()).postDelayed({ try { r?.stop() } catch (e: Exception) { } }, 5_000L)
        } catch (e: Exception) { }
    }
    /** Cada cuadro: el cerebro observa y aprende solo; la libreta hace autopsias; el gestor avisa. */
    private fun cerebroPaso(now: Long) {
        if (!cerebroOn()) return
        val auto = Prefs.autoTrade(this); if (auto && !autoAntes) { gestor.nueva(now, "AUTO encendido"); toquesSinApertura = 0 }; autoAntes = auto
        if (now - cerebroObsT >= Cerebro.PASO_MS) { cerebroObsT = now
            val votos = try { escaner.leer().mapValues { it.value.first } } catch (e: Exception) { emptyMap() }
            cerebro.observar(now, activoClave(), vencClave(), votos) }
        cerebro.resolver(now)
        auditor.salud(now, cerebroObsT, lastGoodPrice != null)
        libreta.revisar(now, { t -> cerebro.precioEn(t) }, cerebro)
        if (gestor.alarmaPendiente) { gestor.alarmaPendiente = false; alarmaGestor(gestor.parado) }
        if (now - cerebroGuardT > 60_000L) { cerebroGuardT = now; ajustarGestor(); val js = cerebro.toJson().toString(); val dir = filesDir
            val inf = "# Sesión actual: " + gestor.resumen() + (if (gestor.parado.isNotEmpty()) " · " + gestor.parado else "") + "\n" +
                (if (gestor.historial.isNotEmpty()) "Sesiones anteriores:\n" + gestor.historial.takeLast(10).reversed().joinToString("\n") { "- $it" } + "\n" else "") +
                "${compuerta.flexLinea()}\nMesa · última acta: ${decisor.ultMesa}\nPor qué no operó (rechazos de la sesión): " + decisor.rechazos.entries.sortedByDescending { it.value }.take(8).joinToString(" · ") { "${it.key} ${it.value}" } + "\nAuditor: ${auditor.fallas} fallas detectadas" + (auditor.aviso.takeIf { it.isNotEmpty() }?.let { " · última: $it" } ?: "") + "\n\n" + cerebro.informe() + "\n" + decisor.leccionLinea() + "\n" + niveles.informe() + "\n" + libreta.informe()
            val pr = synchronized(anilloPrecios) { anilloPrecios.joinToString("\n") { "${it.first},${it.second}" } }
            val nj = niveles.toJson().toString(); val ln = ArrayList<String>(); while (true) ln.add(niveles.logs.poll() ?: break)
            val lb = ArrayList<String>(); while (true) lb.add(libreta.logs.poll() ?: break)
            val la = ArrayList<String>(); while (true) la.add(auditor.logs.poll() ?: break)
            saveExec.execute { try { val f = java.io.File(dir, "cerebro.json"); if (f.exists()) f.copyTo(java.io.File(dir, "cerebro.json.bak"), true); f.writeText(js)
                java.io.File(dir, "informe_aprendizaje.txt").writeText(inf)
                java.io.File(dir, "niveles.json").writeText(nj)
                if (pr.isNotEmpty()) java.io.File(dir, "precios_recientes.csv").writeText(pr)
                if (ln.isNotEmpty()) { val a = java.io.File(dir, "niveles_motor.csv"); if (!a.exists()) a.writeText(Niveles.CAB + "\n"); a.appendText(ln.joinToString("\n") + "\n") }
                if (la.isNotEmpty()) { val a = java.io.File(dir, "auditor.csv"); if (!a.exists()) a.writeText(Auditor.CAB + "\n"); a.appendText(la.joinToString("\n") + "\n") }
                if (lb.isNotEmpty()) { val l = java.io.File(dir, "libreta.csv"); if (!l.exists()) l.writeText(Libreta.CAB + "\n"); l.appendText(lb.joinToString("\n") + "\n") }
            } catch (e: Exception) { } } }
    }
    private var cerebroObsT = 0L
    private var manualUltT = 0L
    @Volatile private var ultToqueBotT = 0L
    private val compuerta = Compuerta(vida, ciclo)
    private val cicloIds = HashMap<Long, String>()
    private var escPropId = ""
    private val ESC_VIGENCIA_MS = 7_500L   // V8.8.5
    private val anilloPrecios = ArrayDeque<Pair<Long, Double>>()   // V8.9.2: últimos 13 min de precio (1 por segundo) para reanudar
    private var toquesSinApertura = 0   // V8.9.1: toques seguidos en que Olymp no abrió la operación
    private var escMotivo = ""   // V8.8.5: último motivo por el que el ejecutor no pudo tocar (si se vence, se escribe este)
    private fun escUltimaOportunidad(now: Long): Boolean = v6Dec?.let { now - it.t > ESC_VIGENCIA_MS - 5_000L } ?: true
    private var vidaGuardT = 0L; private var almaT = 0L; private var ultVetoTxt = ""; private var ultVetoT = 0L; private var vidaLogT = 0L
    private fun vidaOn() = Prefs.getBool(this, "vidaOn", true)
    private var tarjeta: TarjetaSenal? = null
    @Volatile private var senalActual: Escaner.Senal? = null
    private var escInyectadaT = 0L
    private var escLogT = 0L
    private var escGuardT = 0L
    private var tarjetaT = 0L
    @Volatile private var escanerVela = 15
    private var capa: CapaIA? = null
    @Volatile private var analisisVisual: AnalisisVisual.Resultado? = null
    private fun escanerOn() = Prefs.getBool(this, "escanerOn", true)
    private fun tarjetaOn() = Prefs.getBool(this, "tarjetaSenal", true)
    // ---------------- V7 ----------------
    /** Latencias por componente (P50/P95/P99). */
    val lat = Latencias()
    @Volatile private var v7Informe = ""
    @Volatile var calidadLectura = 0.0; private set
    @Volatile private var calidadMotivo = ""
    /** Decisión de V7 de cada dictamen (id → decisión), para registrar la entrada y el resultado reales. */
    private val v7Dict = java.util.concurrent.ConcurrentHashMap<Long, MotorV7.Decision>()
    private var v7RevT = 0L
    /** Modo de V7: observacion · simulacion · demo · real. */
    private fun modoV7(): String {
        // V7.1: quien venía de V7.0 en Simulación (el modo inicial) pasa a Demo con "Aprender operando".
        if (Prefs.getString(this, "v71Migrado") != "1") { Prefs.setString(this, "v71Migrado", "1")
            if (Prefs.getString(this, "modoV7").let { it.isEmpty() || it == "simulacion" }) Prefs.setString(this, "modoV7", "demo")
            Prefs.setBool(this, "v7Explorar", true) }
        return Prefs.getString(this, "modoV7").ifEmpty { "demo" }
    }
    /** ¿Aprender operando activo? (modo demo, interruptor encendido y la cuenta en pantalla es demo o aún no se leyó). */
    private fun aprendiendoDemo() = modoV7() == "demo" && Prefs.getBool(this, "v7Explorar", true) && (accountSeen.isEmpty() || cuentaDemo())
    private fun emergencia() = Prefs.getBool(this, "emergenciaV7", false)
    private fun cuentaDemo() = accountSeen.contains("demo", ignoreCase = true) || accountSeen.contains("práctica", ignoreCase = true) || accountSeen.contains("practica", ignoreCase = true)
    /** Autorización expresa para cuenta real: vale solo el día en que se dio. */
    private fun realAutorizado(): Boolean { val d = Prefs.getString(this, "autorizacionReal"); val hoy = java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(java.util.Date()); return d == hoy }
    /** ¿El modo actual permite crear dictámenes que se tocan en Olymp? Devuelve el motivo si no. */
    private fun v7BloqueoModo(): String? = when {
        emergencia() -> "⛔ Interruptor de emergencia activado: no se toca Olymp"
        modoV7() == "observacion" -> "Modo observación: solo leo y aprendo"
        modoV7() == "simulacion" -> "Modo simulación: opero solo en virtual"
        modoV7() == "demo" && accountSeen.isNotEmpty() && !cuentaDemo() -> "Modo demo pero la cuenta en pantalla no es demo"
        modoV7() == "real" && cuentaDemo() -> "Modo real pero la cuenta en pantalla es demo"
        // V7.7: la cuenta real queda deshabilitada hasta validar el Supervisor SAR fuera de muestra (pruebas pendientes)
        modoV7() == "real" -> "V7.7: cuenta real deshabilitada hasta validar el supervisor SAR con datos fuera de muestra"
        modoV7() == "real" && !realAutorizado() -> "Modo real sin autorización de hoy (Ajustes → Autorizar cuenta real)"
        else -> null
    }
    private var v6SaveT = 0L
    private var sarLogT = 0L
    // V7.28 · medición de la lectura por minuto (lectura.csv): precios leídos, tiempo por cuadro, memoria y calidad
    private var medOcr0 = 0; private var medSeg0 = 0
    private var horizLogT = 0L
    private var medT = 0L; private var medCuadros = 0; private var medMs = 0L; private var medMax = 0L
    private fun medirLectura(now: Long, ms: Long) {
        medCuadros++; medMs += ms; medMax = max(medMax, ms)
        if (medT == 0L) { medT = now; return }
        if (now - medT < 60_000L) return
        val t1 = now - 60_000L
        val precios = try { priceHist.count { it.first >= t1 } } catch (e: Exception) { -1 }
        val rt = Runtime.getRuntime(); val usada = (rt.totalMemory() - rt.freeMemory()) / 1_048_576; val tope = rt.maxMemory() / 1_048_576
        val ln = String.format(Locale.US, "%d,%d,%d,%d,%d,%d,%d,%d,%d,%.2f,%s", now, precios, medCuadros, medMs / max(1, medCuadros), medMax, ejeOcrN - medOcr0, ejeSeguidoN - medSeg0, usada, tope, calidadLectura, calidadMotivo.replace(',', ';'))
        medT = now; medCuadros = 0; medMs = 0; medMax = 0; medOcr0 = ejeOcrN; medSeg0 = ejeSeguidoN
        val dir = filesDir
        saveExec.execute { try { val f = java.io.File(dir, "lectura.csv"); if (!f.exists()) f.writeText("epoch_ms,precios_min,cuadros_min,ms_cuadro_prom,ms_cuadro_max,eje_ocr_min,eje_seguido_min,memoria_mb,memoria_tope_mb,calidad,motivo\n"); f.appendText(ln + "\n") } catch (e: Exception) { } }
    }

    // ===================== V7.14 · ÚLTIMA OPERACIÓN EN LA BURBUJA =====================
    @Volatile private var ultimaOpTxt = ""
    // V7.14: aviso inmediato si Android apaga el permiso de toques mientras el bot trabaja
    private var toquesVistos = false; private var toquesAvisado = false; private var toquesT = 0L; private var toquesInicioT = 0L
    /** V8.5.7: toques de Santiago en Arriba/Abajo de Olymp → se anotan con lo que el bot decía en ese instante. */
    private fun vigilarManuales(now: Long) {
        val ts = TapService.instance
        if (ts != null) for (c in ts.clicsUsuario) {
            if (c.t <= manualUltT) continue
            manualUltT = c.t
            val d = Manuales.direccionDe(c.texto)
            if (d == 0 || kotlin.math.abs(c.t - ultToqueBotT) < 3_000L) continue      // ese toque fue del bot
            val x = vida.precioEn(c.t) ?: lastGoodPrice ?: continue
            val s = escaner.ultima?.takeIf { c.t - it.t < 20_000L }; val cx = vida.ctxActual
            manuales.registrar(Manuales.Op(c.t, d, x, (effHorizonMs() / 1000).toInt(), balSession.lastClean,
                s?.dir ?: 0, s?.nombre ?: "", cx?.ext ?: Double.NaN, cx?.pos ?: Double.NaN))
        }
        manuales.resolver(now, balSession.lastClean) { t -> vida.precioEn(t) }
    }

    private fun vigilarToques(now: Long) {
        if (now - toquesT < 10_000L) return
        toquesT = now
        val activo = TapService.instance != null
        if (activo) { toquesVistos = true; if (toquesAvisado) { toquesAvisado = false; getSystemService(NotificationManager::class.java).cancel(77) }; return }
        // V7.19: también avisa si el permiso de toques nunca se conectó en esta sesión (pasa a veces tras actualizar la app)
        if (toquesInicioT == 0L) toquesInicioT = now
        if ((!toquesVistos && now - toquesInicioT < 20_000L) || toquesAvisado || !Prefs.autoTrade(this)) return
        toquesAvisado = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("toques", "Permiso de toques", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(this, 77, Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(77, Notification.Builder(this, "toques").setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Android apagó los toques automáticos")
            .setContentText("Toca aquí, apaga y enciende \"Señales VOTOS · toques\". Para que no pase: botón 3b en la app (batería sin restricciones)")
            .setStyle(Notification.BigTextStyle().bigText("Android detuvo el permiso de toques automáticos y el bot no puede operar. Toca aquí, apaga y vuelve a encender \"Señales VOTOS · toques automáticos\". Para que no se repita, usa el botón 3b de la app: batería sin restricciones e inicio automático."))
            .setContentIntent(pi).setAutoCancel(true).build())
        try { (getSystemService(android.os.Vibrator::class.java))?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 300, 200, 300), -1)) } catch (e: Exception) { }
    }
    // ===================== V7.16 · ALARMA CUANDO EL BOT SE DETIENE =====================
    private var paradasAvisadas = -1
    private var alarma: android.media.Ringtone? = null
    /** Si la regla de parada detuvo el bot, avisa UNA vez: notificación de alta prioridad, vibración y sonido de alarma (12 s). */
    private var estabaParado = false
    private fun vigilarParada(m: MotorV7) {
        // V7.21: aviso cuando reanuda solo
        val parado = m.riesgo.parado.isNotEmpty()
        if (estabaParado && !parado && m.cfg.reanudarSolo) try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(79, Notification.Builder(this, "parada").setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("▶ El bot reanudó solo").setContentText("Las fantasmas muestran ventaja otra vez; vuelve con arranque cuidadoso.").setAutoCancel(true).build())
        } catch (e: Exception) { }
        estabaParado = parado
        val n = m.riesgo.paradasN
        if (paradasAvisadas < 0) { paradasAvisadas = n; return }   // al iniciar no repite avisos viejos
        if (n == paradasAvisadas) return
        paradasAvisadas = n
        val motivo = m.riesgo.parado.ifEmpty { "regla de parada" }
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel("parada", "Bot detenido (alarma)", NotificationManager.IMPORTANCE_HIGH)
        ch.enableVibration(true); ch.vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 900)
        ch.setSound(android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM),
            android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build())
        nm.createNotificationChannel(ch)
        val pi = PendingIntent.getActivity(this, 78, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(78, Notification.Builder(this, "parada").setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("⛔ El bot se detuvo para proteger el saldo")
            .setContentText("Motivo: $motivo. No opera hasta que lo reanudes con Reiniciar.")
            .setStyle(Notification.BigTextStyle().bigText("Motivo: $motivo.\n\nSigue leyendo el precio y aprendiendo, pero no abre operaciones. Para reanudar: abre la app y toca Reiniciar (o apaga el interruptor de la regla de parada)."))
            .setCategory(Notification.CATEGORY_ALARM).setContentIntent(pi).setAutoCancel(true).build())
        try { (getSystemService(Vibrator::class.java))?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 300, 600, 300, 900), -1)) } catch (e: Exception) { }
        try {
            alarma?.stop()
            val r = android.media.RingtoneManager.getRingtone(this, android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION))
            r?.audioAttributes = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build()
            r?.play(); alarma = r
            android.os.Handler(Looper.getMainLooper()).postDelayed({ try { r?.stop() } catch (e: Exception) { } }, 12_000L)
        } catch (e: Exception) { }
    }
    @Volatile private var ultimaOpColor = "#C9D3E3"
    /** Resultado de la última operación tocada: lo que dijo el precio leído por la app y lo que dijo el saldo de Olymp. */
    private fun anotarUltimaOp(g: Ghost, appRes: Int, dSaldo: Double) {
        fun f4(v: Double) = String.format(Locale.US, "%.4f", v)
        fun r(x: Int) = when (x) { 1 -> "ganó"; 0 -> "perdió"; 2 -> "empate"; 4 -> "dudoso"; else -> "sin lectura" }
        val dTxt = if (g.dir > 0) "SUBE" else "BAJA"
        val ent = if (!g.olympEntry.isNaN()) g.olympEntry else g.entryUsed
        val porSaldo = g.olymp == "olymp"
        val titulo = when (g.res) { 1 -> "✓ GANÓ"; 0 -> "✗ PERDIÓ"; 2 -> "= EMPATE"; else -> "· SIN RESULTADO" }
        val coincide = if (porSaldo) (if (appRes == g.res) "✓ la lectura del precio coincide con Olymp" else "⚠ el precio leído decía ${r(appRes)}; manda el saldo de Olymp") else "⚠ sin saldo de Olymp: resultado por el precio leído"
        val tot = olympMatch + olympFixed
        ultimaOpTxt = "Última: $titulo · $dTxt desde ${f4(ent)} → cerró ${if (g.exit > 0) f4(g.exit) else "?"}" +
            (if (porSaldo && dSaldo.isFinite()) String.format(Locale.US, " · saldo %+.0f", dSaldo) else "") +
            "\n   $coincide" + (if (tot > 0) String.format(Locale.US, " · coincidencia en la sesión %d/%d", olympMatch, tot) else "")
        ultimaOpColor = when (g.res) { 1 -> "#2FBF8F"; 0 -> "#F0596B"; else -> "#C9D3E3" }
    }
    // ===================== V7.11 · PILOTO DE TEMPORALIDAD =====================
    private val piloto: PilotoTemporalidad by lazy { PilotoTemporalidad().also { p ->
        try { Prefs.getString(this, "pilotoV711").takeIf { it.isNotEmpty() }?.let { p.fromJson(org.json.JSONObject(it)) } } catch (e: Exception) { } } }
    private var pilotoT = 0L
    @Volatile private var pilotoOcupadoHasta = 0L
    private var pilotoSembrado = false
    private var pilotoFallos = 0
    private val acciones: AccionesOlymp? by lazy { a11yHandler?.let { h -> AccionesOlymp(h, { resources.displayMetrics.heightPixels }, { resources.displayMetrics.widthPixels }) { txt ->
        val dir = filesDir; saveExec.execute { try { java.io.File(dir, "piloto_diagnostico.txt").appendText(txt) } catch (e: Exception) { } } } } }
    private fun pilotoOn() = Prefs.getBool(this, "v711Piloto", true)
    /** Cada 30 s: lee qué muestra Olymp, decide si conviene otra vela/vencimiento y, si se puede, lo cambia tocando. */
    private fun pilotoTick(now: Long, m: MotorV7, velaNow: Int) {
        if (!pilotoOn() || now - pilotoT < 30_000L) return
        pilotoT = now
        val venc = if (now - expirySeenT < 120_000L) expirySeen else 0
        piloto.observarPantalla(velaNow, venc, now)
        if (!pilotoSembrado && m.activo.isNotEmpty()) { pilotoSembrado = true
            for ((k, c) in m.memoria.resumenVelaH(m.activo, MemoriaV7.Fuente.REAL)) { val q = k.split('/'); piloto.sembrar(q[0].toInt(), q[1].toInt(), c.w, c.w + c.l) }
            // V7.12: donde no hay operaciones reales, la sombra (todas las jugadas medidas a ese vencimiento) da un punto de partida chico
            for ((k, c) in m.memoria.resumenVelaH(m.activo, MemoriaV7.Fuente.SOMBRA)) { val q = k.split('/'); val n = c.w + c.l
                if (n > 0) piloto.sembrar(q[0].toInt(), q[1].toInt(), c.w / n * 15, 15.0) } }
        if (modoV7() != "demo") return                                   // solo cambia sola en DEMO
        if (!Prefs.getBool(this, "v729PilotoCambia", false)) return      // V7.29: vela y vencimiento fijos (los que pongas tú)
        if (pilotoFallos >= 3 || now < pilotoOcupadoHasta) return
        val abierta = ghosts.activeVerdict() != null || awaitingOlymp.isNotEmpty() || m.riesgo.abierta || multiOps.isNotEmpty()
        if (abierta || now - lastTapT < 20_000L) return
        val c = piloto.decidir(now, v6Payout, m.sar.estado == SupervisorSAR.Estado.ROJO) ?: return
        val acc = acciones ?: return
        pilotoOcupadoHasta = now + 30_000L
        val de = piloto.actual?.texto() ?: "?"; val motivo = piloto.ultimoMotivo
        a11yHandler?.post {
            acc.cambiarVela(c.vela) { ok1, m1 ->
                acc.cambiarVenc(c.venc) { ok2, m2 ->
                    val t = System.currentTimeMillis(); val ok = ok1 && ok2
                    if (ok) { piloto.cambiado(c, t); pilotoFallos = 0 } else pilotoFallos++
                    pilotoOcupadoHasta = t + 3_000L
                    pilotoTxt = (if (ok) "🎛 Piloto: $de → ${c.texto()} ($motivo)" else "🎛 Piloto: no pude cambiar a ${c.texto()}: $m1 · $m2" + if (pilotoFallos >= 3) " · me detengo esta sesión (revisa piloto_diagnostico.txt)" else "")
                    val dir = filesDir; val fila = "$t,\"$de\",\"${c.texto()}\",${if (ok) "si" else "no"},\"$motivo\",\"$m1 | $m2\"\n"
                    saveExec.execute { try { val f = java.io.File(dir, "piloto_cambios.csv"); if (!f.exists()) f.writeText("epoch_ms,de,a,ok,motivo,detalle\n"); f.appendText(fila) } catch (e: Exception) { } }
                    try { Prefs.setString(this, "pilotoV711", piloto.toJson().toString()) } catch (e: Exception) { }
                }
            }
        }
    }
    @Volatile private var pilotoTxt = ""
    /** V7.9: segundos que faltan según la cuenta regresiva de Olymp ("00:38") → vencimiento real; entrada leída en Olymp. */
    private fun alinearConOlymp(g: Ghost, texts: List<String>, tLect: Long, c1: Double) {
        val cuentas = texts.mapNotNull { Regex("^0([0-5]):([0-5]\\d)$").find(it.trim())?.let { m -> m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt() } }
        // con varias operaciones abiertas (multi) no se sabe cuál cuenta es de cuál: solo con una
        val venc = if (cuentas.size == 1 && multiOps.size <= 1) tLect + cuentas[0] * 1000L + 500L else null
        val hNuevo = venc?.let { it - g.tapT }
        val vencOk = hNuevo != null && abs(hNuevo - g.horizonMs) <= 15_000L
        val atr = if (g.atr > 0) g.atr else lastAtrPrice
        val entOk = !c1.isNaN() && c1 > 0 && (atr <= 0 || abs(c1 - (lastGoodPrice ?: c1)) <= 6 * atr)
        tester.alinearOlymp(g.id, if (entOk) c1 else null, if (vencOk) venc else null)
        if (vencOk && g.res == -1) {
            g.horizonMs = hNuevo!!
            for (i in tradeWins.indices) { val w = tradeWins[i]; if (w.third == g.id) tradeWins[i] = Triple(w.first, venc!! + 4_000L, w.third) }
        }
        if (vencOk || entOk) lat.add("desfase reloj Olymp (ms)", abs((hNuevo ?: g.horizonMs) - (g.tradeExpiry.takeIf { it > 0 }?.times(1000L) ?: g.horizonMs)))
    }
    /** V7.7: trazabilidad del SAR (hilo de guardado): decisiones y oportunidades virtuales en archivos separados de los reales. */
    private fun sarCsv(dir: java.io.File, l0: List<Pair<String, () -> String>>) {
        val l = l0.map { it.first to (try { it.second() } catch (e: Exception) { "" }) }.filter { it.second.isNotEmpty() }
        val fd = java.io.File(dir, "sar_decisiones.csv"); val fv = java.io.File(dir, "sar_virtuales.csv"); val fe = java.io.File(dir, "sar_eventos.csv")
        if (!fd.exists()) fd.writeText(SupervisorSAR.CAB_DECISIONES + "\n")
        if (!fv.exists()) fv.writeText(SupervisorSAR.CAB_VIRTUALES + "\n")
        if (!fe.exists()) fe.writeText("epoch_ms,evento,detalle\n")
        val d = StringBuilder(); val v = StringBuilder(); val e = StringBuilder()
        for ((tipo, txt) in l) when (tipo) { "decision" -> d.append(txt).append('\n'); "virtual" -> v.append(txt).append('\n')
            else -> { val i = txt.indexOf(',', txt.indexOf(',') + 1); e.append(txt.substring(0, i + 1)).append('"').append(txt.substring(i + 1).replace("\"", "'")).append("\"\n") } }
        if (d.isNotEmpty()) fd.appendText(d.toString()); if (v.isNotEmpty()) fv.appendText(v.toString()); if (e.isNotEmpty()) fe.appendText(e.toString())
    }
    @Volatile private var v6Payout = 0.85
    private fun v6On() = Prefs.getBool(this, "motorV6", true)
    private fun votesOn() = Prefs.getBool(this, "motorVotos", true)
    private val thermo60 = MarketThermo()
    /** v9.31: termómetro con las muestras del motor a 30 s (se usa cuando las operaciones reales son de menos de 60 s). */
    private val thermo30 = MarketThermo(31_000L, "Mercado 30 s")
    private val thermo: MarketThermo get() = if (effHorizonMs() < GhostTracker.HORIZON_MS) thermo30 else thermo60
    /** v9.31: muestras del motor a 30 s según la zona: [reversa, sigue el extremo, normal] × [aciertos, total]. */
    private val s30 = Array(3) { IntArray(2) }
    /** v9.23: conteo de ganancia en pesos hacia la meta y MODO META (interruptor, apagado por defecto). */
    private val goal = GoalTracker()
    /** v9.24: pausa de 10 min tras un movimiento de ≥ 2 ATR en 60 s. */
    private val shock = ShockGuard()
    /** v9.26: ciclos de 8 operaciones → pausa de 5 min y operación de prueba. */
    private val cycle = CycleGuard()
    // ---- v9.28 ----
    /** Resultado de la sesión medido con el saldo de Olymp (freno, protección y contador). */
    private val balSession = BalanceSession()
    @Volatile private var balAccount = ""
    @Volatile private var lastTapT = 0L
    /** v9.30: suma de los resultados verificados de la sesión (control de cordura del saldo leído). */
    @Volatile private var sessCounted = 0.0
    @Volatile private var balMismatch = 0
    private var lastShockFeedT = 0L
    /** v9.20: resumen de la capa visual para la tarjeta (antes era un panel encima del gráfico). */
    @Volatile private var visionLine = ""
    private var lastLevelFeedT = 0L
    @Volatile private var sessMomW = 0
    @Volatile private var sessMomN = 0
    @Volatile private var sessMotW = 0
    @Volatile private var sessMotN = 0
    @Volatile private var sessUnits = 0.0
    /** v9.6: detector de deterioro (solo aviso) y última clase de decisión. */
    private val cusum = Cusum()
    @Volatile private var cusumAlertUntil = 0L
    @Volatile private var lastDecClass = ""
    @Volatile private var lastPCal = Double.NaN
    @Volatile private var lastEvCal = Double.NaN
    /** v9.5.2: última imagen recibida y último resultado del motor, para actualizar la burbuja sin imagen nueva. */
    private var lastFrameT = 0L
    private var lastIdleT = 0L
    private var framesThisMin = 0
    private var lastRes: SignalResult? = null
    private var lastPayoutAuto = false
    private var lastCandleSec = 5.0
    private var lastDec = 2
    private var lastTickTol = 0.0
    /** Activo: nombre leído en pantalla (estable 3 lecturas) o, si no, la magnitud del precio. */
    private var assetKey = ""
    /** Aprendizaje separado por activo Y duración de vela: un patrón de velas de 30 s no sirve para velas de 10 s. */
    private var learnKey = ""
    private var assetCand = ""
    private var assetCandCount = 0
    /** Volatilidad (ATR en precio) de los últimos 5 min, para detectar cambios bruscos de régimen. */
    private val volHist = ArrayDeque<Pair<Long, Double>>()
    private var volExtra = 0.0
    private var volRegime = 1.0

    /** Lecturas de precio con su fuente: true = etiqueta del eje (exacta), false = cierre de vela calculado. */
    private val priceSrc = ArrayDeque<Triple<Long, Double, Boolean>>()
    /** Desfase medio (etiqueta − vela calculada); corrige las lecturas sin etiqueta. */
    private var srcOffset = 0.0
    private var srcOffsetN = 0

    /**
     * Precio en el instante t. Prefiere las lecturas de la etiqueta (exactas) dentro de ±2 s;
     * si no hay, usa la mediana de las lecturas corregidas dentro de ±1,5 s.
     */
    private fun priceAt(t: Long): Double? {
        val labels = priceSrc.filter { it.third && abs(it.first - t) <= 1_000L }
        if (labels.isNotEmpty()) {
            val before = labels.lastOrNull { it.first <= t }
            val after = labels.firstOrNull { it.first > t }
            return when {
                before != null && after != null -> {
                    val span = (after.first - before.first).toDouble()
                    if (span <= 0) before.second else before.second + (after.second - before.second) * (t - before.first) / span
                }
                before != null -> before.second
                else -> after!!.second
            }
        }
        val near = priceSrc.filter { abs(it.first - t) <= 1_500L }.map { it.second }.sorted()
        if (near.isEmpty()) return null
        return near[near.size / 2]
    }
    private var frame = 0
    /** V6.3: búfer reutilizado para copiar el cuadro de pantalla y tiempos de cada etapa de la lectura (promedio móvil). */
    private var rawBuf: ByteArray? = null
    private var rawIntBuf: IntArray? = null
    private var ocrBalT = 0L; private var ocrTopT = 0L; private var ocrBtnT2 = 0L
    // ---------------- V7 · OCR ASÍNCRONO ----------------
    // El OCR (ML Kit) corre en su propio hilo sobre una copia del cuadro; el análisis nunca espera al OCR.
    // Si el OCR va atrasado, se descartan cuadros (nunca se acumula una cola).
    private val ocrExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var ocrBusy = false
    private var ocrBuf: IntArray? = null
    private var pxBuf: IntArray? = null
    @Volatile private var ocrScale: Pair<PriceScale, List<Pair<Rect, Int>>>? = null
    /** V7.29 · huella del eje (cuántos píxeles claros tiene cada renglón) tomada junto con la última escala leída por OCR. */
    private class PerfilEje(val x0: Int, val y0: Int, val p: IntArray)
    @Volatile private var ocrPerfil: PerfilEje? = null
    @Volatile var ejeSeguidoN = 0; @Volatile var ejeOcrN = 0; @Volatile private var ocrScaleT = 0L
    private fun perfilEje(px: IntArray, w: Int, h: Int, x0: Int, y0: Int, y1: Int): IntArray {
        val a = y0.coerceIn(0, h); val b = y1.coerceIn(a, h); val out = IntArray(b - a)
        for (y in a until b) { val row = y * w; var n = 0
            for (x in x0.coerceIn(0, w) until w) { val c = px[row + x]; val l = (((c shr 16) and 0xff) * 3 + ((c shr 8) and 0xff) * 6 + (c and 0xff)) / 10; if (l > 150) n++ }
            out[y - a] = n }
        return out
    }
    /**
     * V7.29 · SEGUIMIENTO DEL EJE SIN OCR: cuántos píxeles se corrió verticalmente el eje desde la última lectura OCR.
     * Compara la huella renglón a renglón (rápido, sin leer texto). null = no hay un desplazamiento claro (p. ej. zoom).
     */
    private fun desplazamientoEje(px: IntArray, w: Int, h: Int, pe: PerfilEje, maxD: Int = 120): Int? {
        val p0 = pe.p; val n = p0.size
        // renglones con texto del eje; se excluye el rótulo claro del precio actual (no se mueve con el eje)
        val rotulo = max(8, ((w - pe.x0) * 0.4).toInt())
        val texto = (0 until n).filter { p0[it] in 3..rotulo }
        if (texto.size < 15) return null
        val ini = (pe.y0 - maxD).coerceAtLeast(0)
        val p1 = perfilEje(px, w, h, pe.x0, ini, pe.y0 + n + maxD)
        var mejor = 0; var mejorS = -1.0
        for (d in -maxD..maxD) {
            var ok = 0; var tot = 0
            for (k in texto) { val y = pe.y0 + k + d - ini; if (y < 0 || y >= p1.size || p1[y] > rotulo) continue; tot++
                val a = p0[k]; val b = p1[y]; if (abs(a - b) <= max(2, (max(a, b) * 0.25).toInt())) ok++ }
            if (tot < 15) continue
            val s = ok.toDouble() / tot
            if (s > mejorS) { mejorS = s; mejor = d }
        }
        return if (mejorS >= 0.8) mejor else null
    }
    @Volatile private var ocrBalRes: Pair<Long, Double?>? = null; private var ocrBalUsado = 0L
    @Volatile private var ocrTopRes: Pair<Long, TopRead?>? = null; private var ocrTopUsado = 0L
    @Volatile private var ocrBtnRes: Pair<Long, Pair<Rect?, Rect?>?>? = null; private var ocrBtnUsado = 0L
    @Volatile private var ocrTagRes: Pair<Long, Double>? = null; private var ocrTagUsado = 0L
    @Volatile private var lastCloseY = -1
    private var ocrTagT = 0L
    private val exactos = ArrayDeque<Pair<Long, Boolean>>()
    /** Huella del eje: píxeles claros dentro de cada etiqueta. Si las etiquetas se movieron, la escala ya no sirve. */
    private fun firmaEje(px: IntArray, w: Int, h: Int, r: Rect): Int {
        var n = 0
        val x0 = r.left.coerceIn(0, w - 1); val x1 = r.right.coerceIn(0, w); val y0 = r.top.coerceIn(0, h - 1); val y1 = r.bottom.coerceIn(0, h)
        for (y in y0 until y1) { val row = y * w; for (x in x0 until x1) { val c = px[row + x]
            val l = (((c shr 16) and 0xff) * 3 + ((c shr 8) and 0xff) * 6 + (c and 0xff)) / 10; if (l > 150) n++ } }
        return n
    }
    /** Fracción de etiquetas del eje que siguen en su sitio (huella dentro de ±20 %). */
    private fun ejeEstable(px: IntArray, w: Int, h: Int, f: List<Pair<Rect, Int>>): Double {
        if (f.isEmpty()) return 0.0
        var ok = 0
        for ((r, n0) in f) { val n1 = firmaEje(px, w, h, r); if (abs(n1 - n0) <= max(4, (n0 * 0.2).toInt())) ok++ }
        return ok.toDouble() / f.size
    }
    /** Lanza (si el hilo está libre) el OCR de este cuadro: eje siempre; saldo, barra superior, botones y etiqueta de precio cuando toca. */
    private fun lanzarOcr(px: IntArray, w: Int, h: Int, now: Long, bal: Boolean, top: Boolean, btn: Boolean, candleSec: Int) {
        if (ocrBusy) { lat.add("OCR cuadros descartados", 1); return }
        val pr = prices ?: return
        val buf = ocrBuf?.takeIf { it.size == px.size } ?: IntArray(px.size).also { ocrBuf = it }
        System.arraycopy(px, 0, buf, 0, px.size)
        ocrBusy = true
        val prevScale = ocrScale?.first; val cy = lastCloseY
        val tag = Prefs.getBool(this, "precioExacto", true) && now - ocrTagT >= 2_000L && cy >= 0
        if (tag) ocrTagT = now
        ocrExec.execute {
            try {
                val t0 = System.currentTimeMillis()
                val sc = try { pr.readAxis(buf, w, h, now) } catch (e: Exception) { null }
                if (sc != null) {
                    val f = sc.labels.filter { it.inlier && !it.highlight }.map { it.box to firmaEje(buf, w, h, it.box) }
                    val y0 = (h * 0.12).toInt(); val y1 = (h * 0.72).toInt()
                    ocrPerfil = PerfilEje(sc.axisLeft, y0, perfilEje(buf, w, h, sc.axisLeft, y0, y1))
                    ocrScale = sc to f; ejeOcrN++; ocrScaleT = now
                }
                val t1 = System.currentTimeMillis(); lat.add("OCR eje", t1 - t0)
                if (bal) { ocrBalRes = now to (try { pr.readBalance(buf, w, h) } catch (e: Exception) { null }); lat.add("OCR saldo", System.currentTimeMillis() - t1) }
                if (top) { val t2 = System.currentTimeMillis(); ocrTopRes = now to (try { pr.readTop(buf, w, h, candleSec) } catch (e: Exception) { null }); lat.add("OCR barra", System.currentTimeMillis() - t2) }
                if (btn) ocrBtnRes = now to (try { pr.readButtons(buf, w, h) } catch (e: Exception) { null })
                val s2 = sc ?: prevScale
                if (tag && s2 != null) { val tg = try { pr.readPriceTag(buf, w, h, s2, cy) } catch (e: Exception) { null }
                    if (tg != null) { val calc = s2.price(cy.toDouble()); if (abs(tg.first - calc) <= abs(s2.b) * 3) ocrTagRes = now to (tg.first - calc) } }
                lat.add("OCR total", System.currentTimeMillis() - t0)
            } finally { ocrBusy = false }
        }
    }
    private val perf = DoubleArray(6)          // 0 píxeles · 1 OCR · 2 velas · 3 análisis · 4 hasta decidir · 5 cuadro completo
    private var perfMark = 0L
    @Volatile private var v6LatUlt = 0L          // última decisión de V6: cuadro → orden de toque (ms)
    private fun perfAdd(i: Int, ms: Long) { perf[i] = if (perf[i] == 0.0) ms.toDouble() else perf[i] * 0.85 + ms * 0.15 }
    /** V6.3: con V6, las lecturas lentas por OCR (saldo, barra superior, botones) no se hacen en los 1,5 s antes de cerrar la vela. */
    private fun v6CercaDeCierre(now: Long): Boolean {
        if (!v6On()) return false
        val ms = (v6?.velaActual() ?: 0) * 1000L
        if (ms <= 0) return false
        return now % ms > ms - 1_500L
    }
    private var capW = 1
    private var capH = 1
    private var realW = 1
    private var realH = 1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try { Fallos.instalar(applicationContext) } catch (e: Exception) { }
        run { val actx = applicationContext; saveExec.execute { try { AutoSave.recortarRegistros(actx) } catch (e: Exception) { } } }
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        if (projection != null) return START_NOT_STICKY

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data = dataFrom(intent)
        if (data == null) {
            lastInfo = "Falta el permiso de captura"
            stopSelf()
            return START_NOT_STICKY
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = try {
            mpm.getMediaProjection(code, data)
        } catch (e: Exception) {
            null
        }
        if (mp == null) {
            lastInfo = "No se pudo iniciar la captura"
            stopSelf()
            return START_NOT_STICKY
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { stopSelf() }
            }
        }, main)

        val at = HandlerThread("accesibilidad")
        at.start()
        a11yThread = at
        a11yHandler = Handler(at.looper)
        a11yHandler?.postDelayed(a11yLoop, 1_000L)
        val t = HandlerThread("lectura")
        t.start()
        thread = t
        val h = Handler(t.looper)
        bg = h
        setupCapture(mp, h)
        prices = PriceReader()
        Learner.load(this)
        Prefs.migrate(this)
        appVersion = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
        sessionId = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(java.util.Date())
        History.version = appVersion
        History.session = sessionId
        AutoSave.version = appVersion
        // v9.23: conteo de la meta (persiste entre sesiones; las pausas del modo meta empiezan de cero al iniciar).
        goal.restore(Prefs.getString(this, "metaEstado"))
        // v9.19: recuperar el bloque, su modo y la estrategia si la app se cerró hace menos de 1 hora.
        if (blocks.restore(Prefs.getString(this, "blockState"), System.currentTimeMillis())) {
            blockMsg = "Bloque recuperado: ${blocks.status(System.currentTimeMillis())}"
            blockMsgUntil = System.currentTimeMillis() + 15_000L
        }
        Prefs.get(this, "lastTradePayout").roundToInt().takeIf { it in 50..100 }?.let { payoutState.remembered = it }
        // V2.1: lo aprendido se carga de los ajustes y, si no está, de la copia en archivo.
        val backup = LearnBackup.read(filesDir)
        voteEng.load(Prefs.getString(this, "votosStats").ifEmpty { backup?.first ?: VoteEngine.LEARNED_NOV10 })
        try { voteEng.loadReal(Prefs.getString(this, "votosRealesStats")) } catch (e: Exception) { }
        voteEng.useReal = Prefs.getBool(this, "votosReales", true)
        bandit.load(Prefs.getString(this, "banditStats").ifEmpty { backup?.second ?: "" })
        stateLoaded = true
        // V2.1: si el selector está en su experiencia inicial, se recupera con las decisiones reales del historial.
        if (bandit.isPrior()) { val actx2 = applicationContext; Thread { try { PreSession.warmStart(actx2, bandit) } catch (e: Exception) { } }.start() }
        // V2.5: franja de probabilidad y activo por franja: de los ajustes o, la primera vez, del historial.
        run {
            val pbOk = probBand.load(Prefs.getString(this, "franjaProbStats"))
            val asOk = assetStats.load(Prefs.getString(this, "activoStats"))
            val dsOk = dictStats.load(Prefs.getString(this, "dictamenStats"))
            try { tester.load(Prefs.getString(this, "testerModelo")) } catch (e: Exception) { }
            try { tecStats.load(Prefs.getString(this, "tecStats")) } catch (e: Exception) { }
            try { rebote.load(Prefs.getString(this, "reboteStats")) } catch (e: Exception) { }
            val csOk = try { candleStats.load(Prefs.getString(this, "velaStats")) } catch (e: Exception) { false }
            try { Prefs.getString(this, "appOlymp").split(",").let { if (it.size == 2) { agreeC = it[0].toDouble(); agreeN = it[1].toDouble() } } } catch (e: Exception) { }
            tester.onTraceDone = { tr -> onTraceDone(tr) }
            if (!pbOk || !asOk || !dsOk || !csOk) { val actx3 = applicationContext; Thread {
                try { val csv = History.csvText(actx3); if (!pbOk) probBand.warm(csv); if (!asOk) assetStats.warm(csv); if (!dsOk) dictStats.warm(csv); if (!csOk) candleStats.warm(csv) } catch (e: Exception) { }
            }.start() }
        }
        // V2.0 · SESIÓN PROTEGIDA: si la app se reinició hace menos de 1 hora, la sesión sigue (frenos, pausa, ciclo, cuenta).
        if (Prefs.getBool(this, "sesionProtegida", true) && book.restore(Prefs.getString(this, "sesionEstado"))) {
            restoreGuards(Prefs.getString(this, "sesionGuardas"))
            try { shield.load(Prefs.getString(this, "escudoEstado")) } catch (e: Exception) { }
            overlayWarn = "🔒 Sesión recuperada: sigo con los frenos, la pausa y la cuenta de antes"
            overlayWarnUntil = System.currentTimeMillis() + 20_000L
        }
        // VOTOS V1.4: antes de operar, la máquina del tiempo se alimenta con las sesiones anteriores y la pre-sesión
        // simula 10.000 días con lo aprendido para elegir el umbral (segundo plano; tarda unos segundos).
        run {
            val actx = applicationContext
            Thread {
                try { tm.preload(actx.filesDir) } catch (e: Exception) { }
                try { PreSession.run(actx, Prefs.getBool(actx, "presesionAuto", true)); preMsgUntil = System.currentTimeMillis() + 45_000L } catch (e: Exception) { }
            }.start()
        }
        // v9.11: base de patrones de las grabaciones + los del teléfono, en segundo plano (no demora el arranque).
        Thread {
            val base = try { assets.open(PatternMemory.BASE_ASSET) } catch (e: Exception) { null }
            PatternMemory.load(filesDir, base)
            MomentumCandidate.load(filesDir)
            levels.load(filesDir)
            filtered.load(filesDir)
            try { base?.close() } catch (e: Exception) { }
        }.start()
        dur = CandleDuration(
            Prefs.get(this, "candleSec").roundToInt().coerceIn(1, 300),
            Prefs.get(this, "candleConfirmed").roundToInt()
        )

        overlay = Overlay(
            this,
            onStop = { stopSelf() },
            onMark = { win -> bg?.post { engine.mark(win) } },
            onResetGhosts = { bg?.post { ghosts.reset(); pause.resetFreno(); v6?.riesgo?.reiniciarDia(); v6?.sar?.reiniciarSesion(); v6?.let { m -> try { AlmacenV7.guardar(applicationContext, m) } catch (e: Exception) { } }
                lastInfo = "Reinicio: sesión nueva (freno de sesión y límites del día en cero; la memoria se conserva)" } },
            onToggleAuto = {
                val on = !Prefs.autoTrade(this)
                Prefs.setBool(this, "autoTrade", on)
                on
            }
        )
        try { val f = java.io.File(filesDir, "escaner.json"); if (f.exists()) escaner.fromJson(org.json.JSONObject(f.readText())) } catch (e: Exception) { }
        // V8.5: memoria de Vida (respaldo .bak por si el archivo se corrompe) + historia del laboratorio como semilla separada
        try { val f = java.io.File(filesDir, "vida.json"); val b = java.io.File(filesDir, "vida.json.bak")
            val ok = try { if (f.exists()) { vida.fromJson(org.json.JSONObject(f.readText())); true } else false } catch (e: Exception) { false }
            if (!ok && b.exists()) vida.fromJson(org.json.JSONObject(b.readText())) } catch (e: Exception) { }
        try { val e = Prefs.getString(this, "leccionEstado"); if (e.isNotEmpty()) decisor.leccionDe(org.json.JSONObject(e)) } catch (e: Exception) { }   // V8.9.2
        try { val f = java.io.File(filesDir, "precios_recientes.csv")   // V8.9.2: si la app se reinició hace poco, el cerebro no arranca de cero
            if (f.exists() && System.currentTimeMillis() - f.lastModified() < 170_000L) f.readLines().forEach { l -> val p = l.split(','); val t = p[0].toLongOrNull(); val x = p.getOrNull(1)?.toDoubleOrNull()
                if (t != null && x != null) { cerebro.tick(t, x); niveles.tick(t, x) } } } catch (e: Exception) { }
        try { val f = java.io.File(filesDir, "niveles.json")   // V8.9: memoria del motor de niveles; si no hay, la semilla del historial
            if (f.exists()) niveles.fromJson(org.json.JSONObject(f.readText()))
            else assets.open("niveles_semilla.json").bufferedReader().use { niveles.fromJson(org.json.JSONObject(it.readText()), conResumen = false) } } catch (e: Exception) { }
        try { val e = Prefs.getString(this, "techoFlexEstado"); if (e.isNotEmpty()) compuerta.flexFromJson(org.json.JSONObject(e)) } catch (e: Exception) { }   // V8.8.4
        try { val f = java.io.File(filesDir, "cerebro.json"); val b = java.io.File(filesDir, "cerebro.json.bak")
            if (f.exists()) cerebro.fromJson(org.json.JSONObject(f.readText())) else if (b.exists()) cerebro.fromJson(org.json.JSONObject(b.readText())) } catch (e: Exception) { }
        try { ajustarGestor() } catch (e: Exception) { }
        try { vida.sembrarHistoria("Compound Index", org.json.JSONArray(assets.open("vida_semilla.json").bufferedReader().readText())) } catch (e: Exception) { }
        if (tarjetaOn()) {
            tarjeta = TarjetaSenal(this,
                onAuto = { val on = !Prefs.autoTrade(this); Prefs.setBool(this, "autoTrade", on); overlay?.setAutoState(on); on },
                onStop = { stopSelf() },
                onSeguir = { gestor.nueva(System.currentTimeMillis(), "reanudado a mano"); toquesSinApertura = 0 },
                onAbrirApp = { try { startActivity(android.content.Intent(this, MainActivity::class.java).putExtra("verAprendizaje", true).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { } })
            tarjeta?.mostrar()
        } else overlay?.show()
        overlay?.setAutoState(Prefs.autoTrade(this))
        running = true
        lastInfo = "Leyendo pantalla…"
        h.postDelayed(loop, 800)
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun dataFrom(intent: Intent?): Intent? =
        if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else intent?.getParcelableExtra<Intent>(EXTRA_DATA)

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Lectura de pantalla", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openPi = PendingIntent.getActivity(
            this, 2,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_stat), "Detener", stopPi
        ).build()
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Señales VOTOS activo")
            .setContentText("Leyendo el gráfico de tu pantalla")
            .setSmallIcon(R.drawable.ic_stat)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(stopAction)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyRealSize(wm: WindowManager): Pair<Int, Int> {
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        return Pair(dm.widthPixels, dm.heightPixels)
    }

    private fun setupCapture(mp: MediaProjection, h: Handler) {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            realW = b.width()
            realH = b.height()
        } else {
            val s = legacyRealSize(wm)
            realW = s.first
            realH = s.second
        }
        // Resolución completa en pantallas de hasta 1100 px de ancho; mitad en las más grandes.
        val full = realW <= 1100
        capW = if (full) realW else maxOf(1, realW / 2)
        capH = if (full) realH else maxOf(1, realH / 2)
        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        reader = r
        val dpi = if (full) resources.displayMetrics.densityDpi else maxOf(80, resources.displayMetrics.densityDpi / 2)
        vdisplay = mp.createVirtualDisplay(
            "senales60s", capW, capH, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            r.surface, null, h
        )
    }

    private val loop = object : Runnable {
        override fun run() {
            val t0 = System.currentTimeMillis()
            try {
                val f0 = framesThisMin
                process()
                if (framesThisMin != f0) { perfAdd(5, System.currentTimeMillis() - t0); lat.add("cuadro", System.currentTimeMillis() - t0) }
            } catch (e: Throwable) {
                lastInfo = "Error: " + (e.message ?: e.javaClass.simpleName)
            }
            try { medirLectura(System.currentTimeMillis(), System.currentTimeMillis() - t0) } catch (e: Exception) { }
            // V8.3 · tarjeta de señal: se refresca ~3 veces por segundo en el hilo principal
            if (tarjeta != null && System.currentTimeMillis() - tarjetaT > 330L) { tarjetaT = System.currentTimeMillis()
                try {
                    val ahoraT = System.currentTimeMillis()
                    val est = TarjetaSenal.Estado(senalActual, Prefs.autoTrade(this@CaptureService), v6?.activo ?: assetKey, (v6Payout * 100).roundToInt(),
                        escanerVela, (effHorizonMs() / 1000).toInt(), escaner.senalesW, escaner.senalesL,
                        if (ahoraT < overlayWarnUntil) overlayWarn else if (vidaOn() && ahoraT - ultVetoT < 20_000L) ultVetoTxt else if (vidaOn()) vida.resumen(v6Payout, ahoraT) else "", Prefs.get(this@CaptureService, "escanerPiso") / 100.0, !escanerOn(),
                        maxOf(escaner.velasListas(), lastCandles.size), escaner.segundosParaCierre(ahoraT), lastGoodPrice ?: Double.NaN, escaner.medidasHistoricas, ahoraT - lastGoodT < 3_000L,
                        analisisVisual, analisisVisual?.takeIf { it.dictamen != 0 }?.let { escaner.estimar("dictamen", (effHorizonMs() / 1000).toInt()).first } ?: Double.NaN, 0,
                        try { lineasTarjeta(ahoraT) } catch (e: Exception) { emptyList() })
                    main.post { try { tarjeta?.actualizar(est) } catch (e: Exception) { } }
                } catch (e: Exception) { } }
            // V7.28: ritmo de lectura ≈ 5 cuadros/s: se descuenta lo que tardó el cuadro, con un respiro mínimo de 60 ms
            if (running) bg?.postDelayed(this, (200L - (System.currentTimeMillis() - t0)).coerceIn(60L, 200L))   // V6.3: con V6, 120 ms entre lecturas · V5.0: lecturas más seguidas (antes 500 ms de espera entre una y otra)
        }
    }

    /** v9.6: cada 3 s lee por accesibilidad la barra superior de Olymp (duración, payout, activo). No toca nada. */
    private val a11yLoop = object : Runnable {
        override fun run() {
            try {
                val svc = TapService.instance
                if (svc != null) {
                    val texts = svc.visibleTexts()
                    if (texts.isNotEmpty()) {
                        a11yTop = Rules.parseOlympTop(texts, realH)
                        Rules.accountType(texts, realH)?.let { accountSeen = it }
                        a11yTopT = System.currentTimeMillis()
                    }
                }
            } catch (e: Throwable) {
            }
            if (running) a11yHandler?.postDelayed(this, 3_000L)
        }
    }

    private fun process() {
        val img = reader?.acquireLatestImage()
        if (img == null) {
            idleTick()
            return
        }
        val frameT = System.currentTimeMillis()
        lastFrameT = frameT
        framesThisMin++
        val w = capW
        val h = capH
        // V7: con V7 el cuadro se reutiliza (antes se creaban 4–5 MB por cuadro y el recolector de memoria frenaba al celular).
        val px = if (v6On()) (pxBuf?.takeIf { it.size == w * h } ?: IntArray(w * h).also { pxBuf = it }) else IntArray(w * h)
        try {
            val plane = img.planes[0]
            val buf = plane.buffer
            val ps = plane.pixelStride
            val rs = plane.rowStride
            val iw = minOf(w, img.width)
            val ih = minOf(h, img.height)
            // V6.3 · VELOCIDAD: se copia el cuadro de una vez a un arreglo y se convierte desde ahí
            // (antes se leía byte por byte del búfer de la pantalla: era la parte más lenta de cada lectura).
            if (ps == 4 && rs % 4 == 0) {
                // V6.5: lectura en bloque como enteros (4 bytes por píxel de una vez) y reacomodo de canales con operaciones de bits.
                val ib = buf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                val needI = ib.remaining()
                val rawI = rawIntBuf?.takeIf { it.size >= needI } ?: IntArray(needI).also { rawIntBuf = it }
                ib.get(rawI, 0, needI)
                val rowI = rs / 4
                for (y in 0 until ih) {
                    val base = y * rowI
                    val row = y * w
                    for (x in 0 until iw) {
                        val v = rawI[base + x]   // A B G R (little endian de R G B A)
                        px[row + x] = (v and 0x0000FF00) or ((v and 0xFF) shl 16) or ((v ushr 16) and 0xFF) or (0xFF shl 24)
                    }
                }
            } else {
                val need = buf.remaining()
                val raw = rawBuf?.takeIf { it.size >= need } ?: ByteArray(need).also { rawBuf = it }
                buf.get(raw, 0, need)
                for (y in 0 until ih) {
                    var off = y * rs
                    val row = y * w
                    for (x in 0 until iw) {
                        px[row + x] = (0xff shl 24) or ((raw[off].toInt() and 0xff) shl 16) or ((raw[off + 1].toInt() and 0xff) shl 8) or (raw[off + 2].toInt() and 0xff)
                        off += ps
                    }
                }
            }
        } finally {
            img.close()
        }

        val now = System.currentTimeMillis()
        perfAdd(0, now - frameT); perfMark = now
        val cfg = Prefs.config(this)
        val pr = prices
        val ocrLibre = !v6CercaDeCierre(now)

        // 1. Escala de precios del eje (OCR)
        val esperandoRes0 = awaitingOlymp.isNotEmpty() || ghosts.activeVerdict()?.tapped == true || now - lastTapT < 90_000L || multiOps.any { !it.hecho }
        var ejeOk = 1.0
        val sc = if (v6On()) {
            // V7: OCR en segundo plano. Se usa la última escala leída solo si las etiquetas del eje siguen en su sitio.
            // V7.29: el eje y el precio van primero; saldo cada 1,5 s solo mientras hay un resultado por leer (si no, cada 10 s);
            // activo/vela y botones cada 10 s.
            val balDue = now - ocrBalT >= (if (esperandoRes0) 1_500L else 10_000L)
            val topDue = now - ocrTopT >= 10_000L; val btnDue = now - ocrBtnT2 >= 10_000L
            if (!ocrBusy) { if (balDue) ocrBalT = now; if (topDue) ocrTopT = now; if (btnDue) ocrBtnT2 = now }
            lanzarOcr(px, w, h, now, balDue, topDue, btnDue, cfg.candleSec.roundToInt())
            val os = ocrScale
            if (os != null) { ejeOk = ejeEstable(px, w, h, os.second)
                if (ejeOk >= 0.6) os.first
                else if (Prefs.getBool(this, "v729SeguirEje", true) && now - ocrScaleT < 20_000L) {
                    // V7.29: el eje se corrió (el gráfico se desplazó): se sigue el corrimiento por píxeles y se ajusta la escala
                    val pe = ocrPerfil; val d = if (pe != null) try { desplazamientoEje(px, w, h, pe) } catch (e: Exception) { null } else null
                    if (d != null && d != 0) {
                        val f2 = os.second.map { Rect(it.first).apply { offset(0, d) } to it.second }
                        val ok2 = ejeEstable(px, w, h, f2)
                        if (ok2 >= 0.6) { ejeOk = ok2; ejeSeguidoN++
                            val s0 = os.first
                            val s1 = PriceScale(s0.a - s0.b * d, s0.b, s0.labels.map { it.copy(box = Rect(it.box).apply { offset(0, d) }) }, s0.decimals, s0.axisLeft, s0.labelTop + d, s0.labelBottom + d, now)
                            ocrScale = s1 to f2; ocrPerfil = pe?.let { PerfilEje(it.x0, it.y0 + d, it.p) }
                            s1
                        } else null
                    } else null
                } else null
            } else null
        } else try { pr?.readAxis(px, w, h, now) } catch (e: Exception) { null }
        if (sc != null) scale = sc
        val scaleNow = scale?.takeIf { if (v6On()) sc != null && now - it.time < 6_000L else now - it.time < 3000 }

        // 1b. Saldo de la cuenta (OCR cada ~1 s): da el resultado real de cada operación tocada
        // V6.5: OCR por tiempo (no por número de cuadro): el saldo se lee seguido solo mientras hay una operación por cerrar.
        val balNuevo = if (v6On()) ocrBalRes?.takeIf { it.first > ocrBalUsado }?.also { ocrBalUsado = it.first } else null
        if (if (v6On()) balNuevo != null else frame % 2 == 1 && ocrLibre) {
            try {
                val b = if (v6On()) balNuevo?.second else pr?.readBalance(px, w, h)
                if (b != null) {
                    // v9.28: saldo de la sesión (solo lecturas sin operaciones abiertas; si cambia la cuenta, empieza de nuevo).
                    if (accountSeen.isNotEmpty() && accountSeen != balAccount) { if (balAccount.isNotEmpty()) balSession.reset(); balAccount = accountSeen }
                    val cleanBal = awaitingOlymp.isEmpty() && ghosts.activeVerdict()?.tapped != true && now - lastTapT > 4_000L && multiOps.none { !it.hecho }
                    balSession.onBalance(b, cleanBal)
                    if (cleanBal && b > 0) {
                        topeBal = b
                        val today = java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(java.util.Date())
                        if (Prefs.getString(this, "topeFecha") != today || Prefs.get(this, "topeSaldoInicio") <= 0f) {
                            Prefs.setString(this, "topeFecha", today); Prefs.set(this, "topeSaldoInicio", b.toFloat()); topeHit = false
                        }
                        val st0 = topeStart()
                        val hitNow = topeOn() && st0 > 0 && b <= st0 * (1.0 - topePct() / 100.0)
                        if (hitNow && !topeHit) {
                            overlayWarn = String.format(Locale.US, "⛔ Tope diario alcanzado (−%.1f %% del saldo): dejo de operar por hoy", topePct())
                            overlayWarnUntil = now + 60_000L
                        }
                        topeHit = hitNow
                    }
                    synchronized(balHist) { balHist.addLast(Pair(balNuevo?.first ?: now, b))
                        while (balHist.isNotEmpty() && now - balHist.first().first > 600_000L) balHist.removeFirst() }
                }
            } catch (e: Exception) {
            }
        }

        // 2. Payout en pantalla (OCR, cada ~4 s)
        val topNuevo = if (v6On()) ocrTopRes?.takeIf { it.first > ocrTopUsado }?.also { ocrTopUsado = it.first } else null
        if (if (v6On()) topNuevo != null else frame % 8 == 0 && ocrLibre) {
            try {
                val top = if (v6On()) topNuevo?.second else pr?.readTop(px, w, h, cfg.candleSec.roundToInt())
                if (top?.payout != null) payoutRead = top.payout
                if (top?.candle != null) candleRead = top.candle
                // Una lectura fallida (null) no es evidencia de que la duración cambió.
                dur.onOcr(top?.candle)
                if (top != null) topTextLast = top.topText
                val name = top?.asset
                if (!name.isNullOrBlank()) {
                    if (name == assetCand) assetCandCount++ else {
                        assetCand = name
                        assetCandCount = 1
                    }
                }
            } catch (e: Exception) {
            }
        }
        val btnNuevo = if (v6On()) ocrBtnRes?.takeIf { it.first > ocrBtnUsado }?.also { ocrBtnUsado = it.first } else null
        if (if (v6On()) btnNuevo != null else frame % 8 == 4 && ocrLibre) {
            try {
                val btn = if (v6On()) btnNuevo?.second else pr?.readButtons(px, w, h)
                if (btn?.first != null || btn?.second != null) ocrBtnT = System.currentTimeMillis()
                if (btn?.first != null) ocrUp = toScreen(btn.first!!, w, h)
                if (btn?.second != null) ocrDown = toScreen(btn.second!!, w, h)
            } catch (e: Exception) {
            }
            main.post {
                val svc = TapService.instance
                if (svc != null) {
                    a11yUp = svc.findButton(true, realH)
                    a11yDown = svc.findButton(false, realH)
                }
            }
        }
        frame++
        // v9.6: incorporar la última lectura directa de Olymp (una sola vez por lectura).
        val topA = a11yTop
        if (topA != null && a11yTopT != a11yTopUsedT) {
            a11yTopUsedT = a11yTopT
            dur.onA11y(topA.duration)
            payoutState.onA11y(topA.payout)
            payoutState.zeroShown = topA.payoutZero
            payoutState.onAlt(topA.payoutAlt)
            assetState.onA11y(topA.asset)
            if (topA.expiry != null) {
                expirySeen = topA.expiry; expirySeenT = a11yTopT
                // V5.0.1: si la operación abierta quedó con un vencimiento viejo (p. ej. 30 s) y Olymp muestra otro (19 s),
                // se corrige para medirla, seguirla y anotar la lección con el vencimiento real.
                val te = topA.expiry
                ghosts.activeVerdict()?.let { g ->
                    if (g.tapT > 0 && g.tradeExpiry <= 0 && te in 5..300 && g.horizonMs != te * 1000L && now - g.tapT < te * 1000L) {
                        g.horizonMs = te * 1000L; tester.setHorizon(g.id, te * 1000L)
                    }
                }
            }
        }
        val ps = payoutState.status(payoutRead, cfg.payout)
        payoutStatus = ps
        val payoutAuto = if (ps.state == DataState.DESCONOCIDO) null else ps.value.roundToInt()
        val payout = if (cfg.autoPayout && payoutAuto != null) ps.value else cfg.payout

        // 3. Zona del gráfico
        val manual = Rect(
            (w * cfg.left / 100).toInt().coerceIn(0, w - 2),
            (h * cfg.top / 100).toInt().coerceIn(0, h - 2),
            (w * cfg.right / 100).toInt().coerceIn(1, w),
            (h * cfg.bottom / 100).toInt().coerceIn(1, h)
        )
        val region = if (cfg.autoZone && scaleNow != null) {
            val l = (w * 0.05).toInt()
            val r = max(l + 40, scaleNow.axisLeft - (w * 0.01).toInt())
            val t = max(0, scaleNow.labelTop - (h * 0.012).toInt())
            val b = min(h, scaleNow.labelBottom + (h * 0.012).toInt())
            if (b - t > 40) Rect(l, t, r, b) else manual
        } else manual

        // V6.4: la burbuja se acomoda debajo del gráfico (borde inferior de la zona de lectura en la pantalla real).
        if (scaleNow != null) { val yb = (region.bottom.toLong() * realH / h).toInt() + (realH * 0.04).toInt(); main.post { overlay?.setChartBottom(yb) } }
        val ov = overlay?.rect ?: tarjeta?.rect
        val mask = if (ov == null) null else Rect(
            (ov.left.toLong() * w / realW).toInt(),
            (ov.top.toLong() * h / realH).toInt(),
            (ov.right.toLong() * w / realW).toInt() + 1,
            (ov.bottom.toLong() * h / realH).toInt() + 1
        )
        val minRun = if (w == realW) 6 else 4
        run { val t1 = System.currentTimeMillis(); perfAdd(1, t1 - perfMark); perfMark = t1 }
        ChartReader.overlayFilter = Prefs.getBool(this, "overlayFilter", true)
        val reading = ChartReader.read(px, w, h, region, mask, minRun)
        lastOverlay = reading.overlay
        lastCandles = reading.candles
        lastTa = try { TechAnalysis.analyze(reading.candles) } catch (e: Exception) { null }
        lastTec = try { lastTa?.let { Tecnicas.analyze(reading.candles, it.pivots) } } catch (e: Exception) { null }
        run { val t1 = System.currentTimeMillis(); perfAdd(2, t1 - perfMark); perfMark = t1 }

        // 4. Precio actual validado:
        //    - la etiqueta resaltada del eje solo se acepta si coincide con el cierre de la vela;
        //    - si no, se usa el cierre de la vela con una escala de menos de 1,5 s;
        //    - se descartan saltos imposibles respecto a la lectura anterior.
        var priceNow: Double? = null
        var priceLabel: String? = null
        var priceCalc: Double? = null
        if (scaleNow != null && reading.candles.isNotEmpty()) {
            val last = reading.candles[reading.candles.size - 1]
            priceCalc = scaleNow.price(last.closeY.toDouble())
            lastCloseY = last.closeY
            val pxTol = abs(scaleNow.b) * 3
            val hl = scaleNow.labels.filter { it.highlight && it.inlier }
                .minByOrNull { abs(it.box.exactCenterY() - last.closeY) }
            // V5.0 · PRECIO EXACTO: lectura dedicada de la etiqueta del precio actual (pequeña y rápida).
            val tag = if (!v6On() && (hl == null || abs(hl.value - priceCalc) > pxTol) && Prefs.getBool(this, "precioExacto", true))
                try { pr?.readPriceTag(px, w, h, scaleNow, last.closeY) } catch (e: Exception) { null } else null
            if (v6On()) {
                // V7: precio = cierre de la vela en píxeles con la escala vigente (+ el desfase aprendido con la etiqueta exacta).
                priceNow = priceCalc
            } else if (hl != null && abs(hl.value - priceCalc) <= pxTol) {
                priceNow = hl.value
                priceLabel = hl.text
            } else if (tag != null) {
                priceNow = tag.first
                priceLabel = tag.second
            } else if (now - scaleNow.time <= 1_500L) {
                priceNow = priceCalc
            }
            val prev = lastGoodPrice
            if (priceNow != null && prev != null && now - lastGoodT < 2_000L && lastAtrPrice > 0 &&
                abs(priceNow - prev) > 6 * lastAtrPrice
            ) {
                priceNow = null
                priceLabel = null
            }
        }
        // V7: la etiqueta exacta del precio (leída en el hilo de OCR) corrige el desfase entre etiqueta y cierre calculado.
        ocrTagRes?.takeIf { it.first > ocrTagUsado }?.let { ocrTagUsado = it.first
            srcOffset = if (srcOffsetN == 0) it.second else srcOffset * 0.9 + it.second * 0.1; srcOffsetN++
            exactos.addLast(now to true) }
        if (priceLabel != null && priceCalc != null && priceNow != null) {
            // Aprende el desfase entre la etiqueta y el cierre calculado (media móvil).
            val d = priceNow - priceCalc
            srcOffset = if (srcOffsetN == 0) d else srcOffset * 0.9 + d * 0.1
            srcOffsetN++
        } else if (priceLabel == null && priceNow != null && srcOffsetN >= 5) {
            priceNow += srcOffset
        }
        // v9.21: lectura absurda (más de 1 % lejos de la mediana de los últimos 2 min, p. ej. 407 en vez de 7.572) → se descarta.
        if (priceNow != null && priceHist.size >= 5) {
            val med = priceHist.map { it.second }.sorted()[priceHist.size / 2]
            if (med > 0 && (abs(priceNow - med) > med * 0.01 || (lastAtrPrice > 0 && abs(priceNow - med) > 12 * lastAtrPrice))) { priceNow = null; priceLabel = null }
        }
        if (priceNow != null) {
            lastGoodPrice = priceNow
            lastGoodT = now
            priceHist.addLast(Pair(now, priceNow))
            while (priceHist.isNotEmpty() && now - priceHist.first().first > 150_000L) priceHist.removeFirst()
            priceSrc.addLast(Triple(now, priceNow, priceLabel != null))
            while (priceSrc.isNotEmpty() && now - priceSrc.first().first > 150_000L) priceSrc.removeFirst()
        }
        // V7 · CALIDAD DE LECTURA (0–1). < 60 %: no se aprende con ese precio; < 80 %: no se propone operar.
        run {
            var q = 1.0; val mot = ArrayList<String>()
            val sN = scale
            if (priceNow == null || scaleNow == null || sN == null) { q = 0.0; mot.add(if (scaleNow == null && ocrScale != null && ejeOk < 0.6) "el eje cambió de escala" else "sin precio") }
            else {
                if (now - sN.time > 5_000L) { q -= 0.1; mot.add("escala de ${(now - sN.time) / 1000} s") }
                if (ejeOk < 0.75) { q -= 0.05; mot.add(String.format(Locale.US, "eje %.0f %%", ejeOk * 100)) }
                if (sN.inliers < 4) { q -= 0.15; mot.add("pocas etiquetas del eje") }
                if (reading.candles.size < 12) { q -= 0.2; mot.add("pocas velas visibles") }
                if (srcOffsetN < 3 && v6On()) { q -= 0.05; mot.add("sin etiqueta exacta aún") }
                if (assetKey.isEmpty() || assetKey.startsWith("precio ")) { q = min(q, 0.5); mot.add("activo sin identificar") }
            }
            calidadLectura = q.coerceIn(0.0, 1.0); calidadMotivo = mot.joinToString(", ").ifEmpty { "completa" }
        }
        // v9.5 · H1: cadencia de formación de velas, para comprobar la duración sin depender del OCR.
        if (scaleNow != null && reading.candles.size >= 3 && Prefs.getBool(this, "durCadence", true)) {
            val cs = reading.candles
            fun openY(k: Candle) = (if (k.up) k.bodyBotY else k.bodyTopY).toDouble()
            dur.clock.feed(
                now, scaleNow.price(openY(cs[cs.size - 1])), scaleNow.price(openY(cs[cs.size - 2])),
                abs(scaleNow.b) * 2.5
            )
        }
        dur.setConfigured(cfg.candleSec.roundToInt().coerceIn(1, 300))
        dur.userConfirmed = Prefs.getBool(this, "durUserConfirm", true)
        val ds = dur.evaluate()
        durStatus = ds
        if (ds.toRemember > 0 && ds.toRemember != Prefs.get(this, "candleConfirmed").roundToInt()) {
            Prefs.set(this, "candleConfirmed", ds.toRemember.toFloat())
            dur.setRemembered(ds.toRemember)
        }
        durGate = Prefs.getBool(this, "durGate", true)
        cleanLabels = Prefs.getBool(this, "cleanLabels", true)
        val dec = scaleNow?.decimals ?: 2
        val tickTol = if (priceLabel != null) 0.5 * 10.0.pow(-dec) else abs(scaleNow?.b ?: 0.0)
        if (priceNow != null && ghosts.checkAsset(priceNow)) {
            lastInfo = "Cambio de activo detectado: validación reiniciada"
            volHist.clear()
        }
        // v9.6: activo por accesibilidad > imagen > Ajustes. Sin activo identificado se usa una clave provisional
        // ("precio N") solo para no romper la lectura, pero NO se aprende con ella.
        val ast = assetState.status(if (assetCandCount >= 3) assetCand else null, Prefs.getString(this, "assetManual"))
        assetStatus = ast
        assetGate = Prefs.getBool(this, "assetGate", true)
        val newKey = when {
            ast.name != null && ast.state != DataState.CONTRADICTORIO -> NombreActivo.canon(ast.name, assetKey)   // V8.8.3: nombre cortado = mismo activo
            assetKey.isNotEmpty() && !assetKey.startsWith("precio ") -> assetKey
            priceNow != null && priceNow > 0 -> "precio " + kotlin.math.floor(kotlin.math.log10(priceNow)).toInt()
            else -> assetKey
        }
        if (newKey.isNotEmpty() && newKey != assetKey) {
            // Mismo instrumento que antes se guardaba como "precio N": no se reinicia la validación.
            val sameInstrument = assetKey.startsWith("precio ") && !newKey.startsWith("precio ")
            if (assetKey.isNotEmpty() && !sameInstrument) {
                ghosts.reset()
                volHist.clear()
            }
            assetKey = newKey
            warmUntil = 0L      // v9.16: activo nuevo → otro minuto de análisis antes de operar
            srcOffset = 0.0
            srcOffsetN = 0
            priceSrc.clear()
            priceHist.clear()   // v9.21: si no, el filtro de lecturas absurdas rechazaría el precio del activo nuevo
            levels.reset()      // v9.18: otro activo → otros niveles
            shock.reset()
            v6?.reset()   // V6: otro activo → otras velas y zonas (la memoria se conserva)
        }
        val velaNow = ds.active
        if (velaNow > 0) velaSecNow = velaNow
        // V7: el motor lee cada precio con la vela del gráfico y el vencimiento puesto en Olymp. Solo aprende con
        // lecturas de calidad suficiente (≥ 60 %); para proponer operaciones exige ≥ 80 %.
        if (v6On() && v6 == null) {
            val t0 = System.currentTimeMillis()
            val (m7, inf) = AlmacenV7.cargar(applicationContext, v6Semilla()); v6 = m7; v7Informe = inf; v7Ref = m7; latRef = lat
            Prefs.setString(this, "v7Informe", inf); lat.add("carga memoria", System.currentTimeMillis() - t0)
        }
        if (Prefs.getString(this, "v7RecargarReq") == "1") { Prefs.setString(this, "v7RecargarReq", ""); v6 = null; v6Dec = null }
        if (priceNow != null && v6On() && v6 != null) {
            val m6 = v6!!
            val tA = System.currentTimeMillis()
            if (Prefs.getString(this, "v6ResetReq") == "1") { Prefs.setString(this, "v6ResetReq", ""); m6.memoria.sombra.clear(); m6.memoria.sim.clear(); m6.memoria.real.clear()
                m6.memoria.migrarV6(v6Semilla(), 0.5) }
            val modo = modoV7()
            m6.cfg.confMin = Prefs.get(this, "v6Confianza").toDouble().let { if (it in 50.0..95.0) it / 100.0 else 0.70 }
            m6.cfg.nMin = Prefs.get(this, "v6Muestras").toDouble().let { if (it in 5.0..500.0) it else 20.0 }
            m6.cfg.simular = modo != "observacion"
            val apr = aprendiendoDemo()
            m6.cfg.explorar = false; m6.cfg.aprenderOperando = apr
            m6.cfg.rapida = Prefs.getBool(this, "v74Rapida", false)
            m6.cfg.campeonAuto = modo != "real"
            // Riesgo: en cuenta REAL los límites de Ajustes; aprendiendo en DEMO, límites amplios para que opere y aprenda
            // (siguen: una abierta, pago mínimo, caos, pausa corta tras 3 pérdidas seguidas).
            // V7.5: los topes salen SIEMPRE de Ajustes (demo y real por separado; 0 = sin límite)
            val demoCfg = modo != "real"
            m6.riesgo.cfg.perdidaMaxDia = Prefs.get(this, if (demoCfg) "v7PerdidaDiaDemo" else "v7PerdidaDia").toDouble().let { if (it in 0.0..100000.0) it else if (demoCfg) 60.0 else 8.0 }
            m6.riesgo.cfg.opsMaxDia = Prefs.get(this, if (demoCfg) "v7OpsDiaDemo" else "v7OpsDia").toInt().let { if (it in 0..100000) it else if (demoCfg) 300 else 40 }
            m6.cfg.canalFiltro = Prefs.getBool(this, "v75Canal", true)
            m6.cfg.cruceEma = Prefs.getBool(this, "v76Cruce", true)
            m6.cfg.esperaConfirmacion = Prefs.getBool(this, "v714Espera", true)
            // V7.7 · SAR: con el supervisor encendido, la pausa mecánica "3 pérdidas seguidas" se apaga (el SAR decide con contexto)
            val sarOn = Prefs.getBool(this, "v77Sar", true)
            m6.sar.cfg.activo = sarOn
            m6.riesgo.cfg.protegerDesde = if (apr) 1e9 else 5.0
            m6.riesgo.cfg.pausaMin = if (apr) 3 else 15
            m6.riesgo.cfg.rachaMax = if (sarOn) 0 else 3
            // V7.15: cuidar la ganancia de una racha (≥ 3 ganadas y luego pérdida → 2 min sin entradas). Demo y real.
            m6.riesgo.cfg.rachaGanadoraMin = if (Prefs.getBool(this, "v715CuidarRacha", true)) 3 else 0
            // V7.16: regla de parada tras la pausa de la racha (2 pérdidas → espera 2 min → 1 más → si pierde, se detiene)
            m6.riesgo.cfg.paradaTrasRacha = m6.riesgo.cfg.rachaGanadoraMin > 0 && Prefs.getBool(this, "v716Parada", true)
            // V7.17: brújula de tendencia (lo que va en contra del mercado queda en fantasma)
            m6.cfg.brujula = Prefs.getBool(this, "v717Brujula", true); m6.brujula.cfg.activo = m6.cfg.brujula
            m6.cfg.sondeo = Prefs.getBool(this, "v719Sondeo", true)
            m6.brujula.usarPersonalidad = Prefs.getBool(this, "v720Personalidad", true)
            m6.cfg.arranque = Prefs.getBool(this, "v80Arranque", false)
            m6.cfg.reanudarSolo = Prefs.getBool(this, "v721Reanudar", false)
            m6.cfg.detectorCambio = Prefs.getBool(this, "v722Cambio", true)
            m6.consejo.persigueOperable = Prefs.getBool(this, "v80Persigue", false)
            m6.cfg.proteccionLectura = Prefs.getBool(this, "v729Proteccion", true)
            m6.cfg.exploracionCriterio = Prefs.getBool(this, "v730Criterio", true)
            // V8.0: exploración con presupuesto; 2,5 min de reconocimiento; sin arranque cuidadoso ni Persigue operando
            // (ablación de 85 h: el arranque dejaba al bot hasta 2 h sin operar y Persigue restaba acierto)
            m6.cfg.exploracionV8 = Prefs.getBool(this, "v80Exploracion", true)
            m6.cfg.sondeoS = 150
            m6.cfg.contextoFiltro = Prefs.getBool(this, "v730Contexto", false)
            m6.cfg.frenoSesionU = if (Prefs.getBool(this, "v730Freno", true)) 4.0 else 0.0
            m6.v81.activo = Prefs.getBool(this, "v81Entradas", true)
            m6.cfg.sinExploracion = Prefs.getBool(this, "v82SinExploracion", true)
            if (m6.cfg.sinExploracion) m6.cfg.exploracionV8 = false
            m6.consejo.modo = if (!Prefs.getBool(this, "v723Consejo", true)) ConsejoV7.APAGADO else if (Prefs.getBool(this, "v723ConsejoActivo", false)) ConsejoV7.ACTIVO else ConsejoV7.OBSERVADOR
            if (m6.riesgo.alEvento == null) { val actx = applicationContext; m6.riesgo.alEvento = { t, tipo, hasta, det -> EventosSesion.anotar(actx, t, tipo, hasta, det) } }
            m6.riesgo.cfg.velasTrasCambio = if (apr) 1 else 2
            m6.riesgo.cfg.separacionS = if (apr) 10 else 20
            // V7.3 · multi-operación: varias abiertas a la vez, separadas al menos una vela (5 s mínimo)
            val mo = multiOn()
            // V7.7: con el SAR en vigilancia (amarillo) o pausa, control de exposición: una sola abierta
            m6.riesgo.cfg.maxAbiertas = if (mo && (!sarOn || m6.sar.estado == SupervisorSAR.Estado.VERDE)) multiMax() else 1
            if (mo) m6.riesgo.cfg.separacionS = max(5, if (velaNow > 0) velaNow else velaSecNow)
            if (!assetKey.startsWith("precio ") && assetKey.isNotEmpty()) m6.setActivo(assetKey, now)
            v6Payout = (payout / 100.0).coerceIn(0.5, 1.0)
            if (calidadLectura >= 0.6) {
                val d6 = try { m6.tick(now, priceNow, if (velaNow > 0) velaNow else velaSecNow, (effHorizonMs() / 1000).toInt(), v6Payout, 1_500L, if (apr) max(calidadLectura, if (calidadLectura >= 0.65) 0.8 else calidadLectura) else calidadLectura) } catch (e: Exception) { lastInfo = "V7: " + e.message; null }
                if (d6 != null) { if (!(v6Dec?.regimen == "escaner" && escPropId.isNotEmpty())) v6Dec = d6; try { m6.anotarEstado(now, d6) } catch (e: Exception) { } }   // V8.9.1: no pisa una decisión del bot que espera al ejecutor
                // V8.3 · ESCÁNER DE SEÑALES: analiza las velas, mide sus lecturas en fantasma y, si manda, es lo único que se opera
                // V8.5 · VIDA: contexto del rango, apuestas en sombra de todos los agentes, ciclo de operaciones
                if (vidaOn()) try {
                    vida.setActivo(m6.activo)
                    vida.presupuestoInicio = Prefs.get(this, "vidaPresupuesto").toDouble().coerceIn(1.0, 50.0)
                    vida.exploraPorHora = Prefs.get(this, "vidaExplora").roundToInt().coerceIn(0, 30)
                    vida.latenciaMs = Prefs.get(this, "vidaLatMs").toLong().coerceIn(0L, 6_000L)
                    niveles.activo = Prefs.getBool(this, "nivelesOn", true); if (!decisor.leccionSusp) decisor.leccionActiva = Prefs.getBool(this, "leccionOn", true); compuerta.techoActivo = Prefs.getBool(this, "compTecho", true); Prefs.getBool(this, "techoFlexible", true).let { tf -> if (tf && !compuerta.techoFlexible) { compuerta.flexReiniciar(); Prefs.setString(this, "techoFlexEstado", compuerta.flexToJson().toString()) }; compuerta.techoFlexible = tf }
                    if (tradeOpenAt(now)) vida.ciego(now) else { vida.tick(now, priceNow); cerebro.tick(now, priceNow); auditor.precio(now, priceNow); niveles.tick(now, priceNow)
                        synchronized(anilloPrecios) { if (anilloPrecios.isEmpty() || now - anilloPrecios.last().first >= 1_000L) anilloPrecios.addLast(now to priceNow); while (anilloPrecios.isNotEmpty() && now - anilloPrecios.first().first > 780_000L) anilloPrecios.removeFirst() } }
                    val vv = if (velaNow > 0) velaNow else velaSecNow
                    // V8.7.3: arranque rápido con las velas de la pantalla en cualquier temporalidad de 5 a 15 s (antes solo 15 s:
                    // con el gráfico en 10 s el bot tardó 22 min en tener contexto). Las velas se juntan en bloques de 15 s.
                    if ((vida.velasListas() < 20 || cerebro.velasListas() < 41 || niveles.velasListas() < Niveles.VENT + 4) && vv in 5..15) { val sc = scaleNow
                        if (sc != null) { val hlc = lastCandles.map { c -> doubleArrayOf(sc.price(c.highY.toDouble()), sc.price(c.lowY.toDouble()), sc.price(c.closeY.toDouble())) }
                            val v15 = Escaner.a15s(hlc, vv)
                            if (v15.size >= 41) try { cerebro.sembrar(now, v15.takeLast(50)) } catch (e: Exception) { }
                            if (v15.size >= 16) vida.sembrar(now, v15)
                            if (niveles.velasListas() < Niveles.VENT + 4 && vv in 8..12) niveles.sembrar(now, hlc, vv) } }
                    vida.evaluar(now, v6Payout); vida.resolver(now, v6Payout); ciclo.revisar(now)
                } catch (e: Exception) { }
                if (escanerOn()) {
                    val vencNow = (effHorizonMs() / 1000).toInt()
                    escanerVela = if (velaNow > 0) velaNow else velaSecNow
                    val sen = try { escaner.tick(now, priceNow, m6.activo, escanerVela, vencNow, v6Payout) } catch (e: Exception) { null }
                    // V8.3.1: si aún no tiene velas propias, toma las que se ven en el gráfico (arranque inmediato)
                    if (escaner.velasListas() < Escaner.MIN_VELAS) try {
                        val sc = scaleNow
                        if (sc != null && lastCandles.size >= Escaner.MIN_VELAS + 4) escaner.sembrar(now, m6.activo, escanerVela,
                            lastCandles.map { c -> Escaner.Vela(0L, sc.price((if (c.up) c.bodyBotY else c.bodyTopY).toDouble()), sc.price(c.highY.toDouble()), sc.price(c.lowY.toDouble()), sc.price(c.closeY.toDouble())) })
                    } catch (e: Exception) { }
                    senalActual = sen
                    m6.alRealEscaner = { d, g -> escaner.resultadoReal(d.p, g, System.currentTimeMillis()) }
                    val piso = Prefs.get(this, "escanerPiso").toDouble() / 100.0
                    // V8.7 · DECISOR ÚNICO (probado con sesiones reales repetidas): escáner → cerebro → auditor → compuerta
                    // V8.8.5 · LA DECISIÓN APROBADA SE CONSERVA: el ejecutor revisa una vez cada 5 s y la decisión se borraba en la
                    // lectura siguiente (~1 s): solo salía la que caía justo en ese instante (4-dic: 32 aprobadas perdidas, 10 ejecutadas).
                    // Ahora espera hasta 7,5 s a que el ejecutor la tome; si se vence, queda escrito por qué.
                    val pendienteEsc = v6Dec?.takeIf { it.regimen == "escaner" && escPropId.isNotEmpty() && it.dir != 0 }
                    if (pendienteEsc != null && now - pendienteEsc.t >= ESC_VIGENCIA_MS) {
                        val mv = if (escMotivo.isNotEmpty()) escMotivo else "se venció antes de poder tocar (${(now - pendienteEsc.t) / 1000} s)"; ciclo.rechazar(escPropId, now, "ejecución: $mv"); decisor.anotarRechazo("ejecución: " + mv.substringBefore(" (")); escMotivo = ""
                        escPropId = ""; v6Dec = null }
                    val vigenteEsc = v6Dec?.takeIf { it.regimen == "escaner" && escPropId.isNotEmpty() && it.dir != 0 && now - it.t < ESC_VIGENCIA_MS }
                    v6Dec = if (vigenteEsc != null) vigenteEsc
                    else if (sen != null && sen.dir != 0 && sen.t == now && now != escInyectadaT && !retro.ocupado()) {
                        escInyectadaT = now
                        val bloqueo = try { m6.bloqueoRiesgoAhora(now, v6Payout)?.takeUnless { b -> gestorOn() && listOf("PARADO", "Cuidando", "Cambió el mercado", "racha").any { b.contains(it) } } } catch (e: Exception) { null }
                        val r = decisor.decidir(now, sen, v6Payout, vencNow, activoClave(), vencClave(),
                            Prefs.getBool(this, "practicaDemo", true) && aprendiendoDemo(), cerebroOn(), bloqueo, piso, vidaOn())
                        when {
                            r == null -> null
                            r.veto != null -> { ultVetoTxt = "🛡 " + r.veto.take(120); ultVetoT = now; null }
                            Prefs.getBool(this, "retrocesoOn", true) && atrRetro() > 0 && sen.clave != "estiron" -> {   // el estirón ya es la entrada contra el movimiento
                                  // V8.7.1: espera el retroceso en contra y entra a favor
                                retro.armar(EsperaRetroceso.Pendiente(now, r.dir, priceNow, atrRetro(), r.propId, r.texto, r.motivos, sen.clave, sen.confVenc)); null }
                            else -> { escPropId = r.propId; escMotivo = ""
                                MotorV7.Decision(if (r.dir > 0) "SUBE" else "BAJA", r.dir, r.texto, "escaner",
                                    "escaner_" + sen.clave, "escaner|" + sen.clave, sen.confVenc, sen.confVenc, MotorV7.bucketH(vencNow), now,
                                    activo = m6.activo, x = priceNow, motivos = r.motivos) }
                        }
                    } else null
                    if (v6Dec == null && retro.ocupado()) retro.revisar(now, priceNow) { p -> ciclo.rechazar(p.propId, now, "no hubo retroceso de ${retro.kAtr} ATR en ${retro.esperaMs / 1000} s") }?.let { p ->
                        escPropId = p.propId; escMotivo = ""
                        v6Dec = MotorV7.Decision(if (p.dir > 0) "SUBE" else "BAJA", p.dir, p.texto + " · ↩ entró tras retroceso", "escaner",
                            "escaner_" + p.clave, "escaner|" + p.clave, p.conf, p.conf, MotorV7.bucketH(vencNow), now,
                            activo = m6.activo, x = priceNow, motivos = p.motivos) }
                }
                if (mo && d6 != null && d6.dir != 0 && !escanerOn()) multiIntentar(d6, now)
            }
            if (multiOps.isNotEmpty()) try { multiSeguir(now) } catch (e: Exception) { }
            if (m6.sar.nuevaMedida) { m6.sar.nuevaMedida = false; lat.add("supervisor SAR (µs)", m6.sar.ultimoNs / 1000) }
            try { pilotoTick(now, m6, velaNow) } catch (e: Exception) { }
            try { vigilarToques(now) } catch (e: Exception) { }
            try { vigilarManuales(now) } catch (e: Exception) { }
            try { cerebroPaso(now) } catch (e: Exception) { }
            try { vigilarParada(m6) } catch (e: Exception) { }
            if (m6.brujula.logs.isNotEmpty() && now - sarLogT > 5_000L) { val l = ArrayList<String>(); while (true) { l.add(m6.brujula.logs.poll() ?: break) }
                val dir = filesDir; saveExec.execute { try { val f = java.io.File(dir, "brujula.csv"); if (!f.exists()) f.writeText(BrujulaV7.CAB + "\n"); f.appendText(l.joinToString("\n") + "\n") } catch (e: Exception) { } } }
            if (m6.v81.logs.isNotEmpty()) { val l = ArrayList<String>(); while (true) { l.add(m6.v81.logs.poll() ?: break) }
                val dir = filesDir; saveExec.execute { try { val f = java.io.File(dir, "entradas_v81.csv"); if (!f.exists()) f.writeText(EntradasV81.CAB + "\n"); f.appendText(l.joinToString("\n") + "\n") } catch (e: Exception) { } } }
            if (m6.esperasLog.isNotEmpty()) { val l = ArrayList<String>(); while (true) { l.add(m6.esperasLog.poll() ?: break) }
                val dir = filesDir; saveExec.execute { try { val f = java.io.File(dir, "esperas.csv"); if (!f.exists()) f.writeText(MotorV7.ESPERAS_CAB + "\n"); f.appendText(l.joinToString("\n") + "\n") } catch (e: Exception) { } } }
            if (now - horizLogT > 300_000L) { horizLogT = now; val ln = m6.horizontes.resumenCsv(now)
                val dir = filesDir; saveExec.execute { try { val f = java.io.File(dir, "vencimientos_fantasma.csv"); if (!f.exists()) f.writeText("epoch_ms," + HorizontesV8.HS.joinToString(",") { "sesion_${it}s" } + "," + HorizontesV8.HS.joinToString(",") { "acum_${it}s" } + "\n"); f.appendText(ln + "\n") } catch (e: Exception) { } }
                val lr = m6.horizontes.resumenRealCsv(now)
                saveExec.execute { try { val f = java.io.File(dir, "vencimientos_reales.csv"); if (!f.exists()) f.writeText("epoch_ms," + HorizontesV8.HS.joinToString(",") { "sesion_${it}s" } + "," + HorizontesV8.HS.joinToString(",") { "acum_${it}s" } + "\n"); f.appendText(lr + "\n") } catch (e: Exception) { } } }
            if (m6.consejo.logs.isNotEmpty() && now - sarLogT > 5_000L) { val l = ArrayList<String>(); while (true) { l.add(m6.consejo.logs.poll() ?: break) }
                val dir = filesDir; saveExec.execute { try { val f = java.io.File(dir, "consejo.csv"); if (!f.exists()) f.writeText(ConsejoV7.CAB + "\n"); f.appendText(l.joinToString("\n") + "\n") } catch (e: Exception) { } } }
            if (m6.sar.logs.isNotEmpty() && now - sarLogT > 5_000L) { sarLogT = now; val l = ArrayList<Pair<String, () -> String>>(); while (true) { l.add(m6.sar.logs.poll() ?: break) }
                val dir = filesDir; saveExec.execute { try { sarCsv(dir, l) } catch (e: Exception) { } } }
            if (escanerOn() && now - escLogT > 30_000L) { escLogT = now
                val l = ArrayList<String>(); while (true) { l.add(escaner.logs.poll() ?: break) }; val inf = escaner.informe(); val dir = filesDir
                try { saveExec.execute { try { if (l.isNotEmpty()) { val f = java.io.File(dir, "escaner_fantasmas.csv"); if (!f.exists()) f.writeText(Escaner.CAB + "\n"); f.appendText(l.joinToString("\n") + "\n") }
                    java.io.File(dir, "escaner_informe.txt").writeText(inf) } catch (e: Exception) { } } } catch (e: Exception) { } }
            if (escanerOn() && now - escGuardT > 60_000L) { escGuardT = now; val js = escaner.toJson().toString(); val dir = filesDir
                try { saveExec.execute { try { java.io.File(dir, "escaner.json").writeText(js) } catch (e: Exception) { } } } catch (e: Exception) { } }
            if (vidaOn()) { try {
                if (now - vidaLogT > 5_000L) { vidaLogT = now; val dir = filesDir
                    fun vaciar(q: java.util.concurrent.ConcurrentLinkedQueue<String>): List<String> { val l = ArrayList<String>(); while (true) { l.add(q.poll() ?: break) }; return l }
                    val lc = vaciar(compuerta.logs); val lman = vaciar(manuales.logs); val lcy = vaciar(ciclo.logs); val ls = vaciar(vida.logs); val le = vaciar(vida.eventos)
                    compuerta.revisarAscensos(v6Payout)?.let { msg -> try { EventosSesion.anotar(applicationContext, now, "ascenso_control", 0L, msg) } catch (e: Exception) { } }
                    saveExec.execute { try {
                        fun agregar(nombre: String, cab: String, l: List<String>) { if (l.isEmpty()) return; val f = java.io.File(dir, nombre); if (!f.exists()) f.writeText(cab + "\n"); f.appendText(l.joinToString("\n") + "\n") }
                        agregar("controles.csv", Compuerta.CAB, lc); agregar("ciclo.csv", Ciclo.CAB, lcy); agregar("sombra_controles.csv", Vida.CAB_SOMBRA, ls); agregar("vida_eventos.csv", "epoch_ms,evento,agente,detalle", le); agregar("manuales.csv", Manuales.CAB, lman)
                    } catch (e: Exception) { } } }
                if (now - vidaGuardT > 60_000L) { vidaGuardT = now; val js = vida.toJson().toString(); val dir = filesDir
                    saveExec.execute { try { val f = java.io.File(dir, "vida.json"); val b = java.io.File(dir, "vida.json.bak"); if (f.exists()) f.copyTo(b, true); f.writeText(js) } catch (e: Exception) { } } }
                if (now - almaT > 120_000L) { almaT = now; val tx = Alma.texto("V8.5 SUPERVIVENCIA", vida, compuerta, ciclo, v6Payout, now) + manuales.resumen().let { if (it.isEmpty()) "" else "\n# Tú y el bot\n- $it\n" }; val dir = filesDir
                    saveExec.execute { try { java.io.File(dir, "alma.md").writeText(tx) } catch (e: Exception) { } } }
            } catch (e: Exception) { } }
            if (now - v7RevT > 2_000L) { v7RevT = now; try { m6.revisarPerdidas(now, v6Payout) } catch (e: Exception) { } }
            lat.add("motor V7", System.currentTimeMillis() - tA)
            if (now - v6SaveT > 60_000L) { v6SaveT = now; val actx = applicationContext
                // se serializa aquí (mismo hilo que el motor) y se escribe a disco en segundo plano
                val t1 = System.currentTimeMillis(); val tx = try { AlmacenV7.textos(m6) } catch (e: Exception) { null }; lat.add("serializar memoria", System.currentTimeMillis() - t1)
                if (tx != null) saveExec.execute { try { val t2 = System.currentTimeMillis(); AlmacenV7.escribirTodo(actx, tx); lat.add("guardar memoria", System.currentTimeMillis() - t2) } catch (e: Exception) { } } }
        }
        // v9.18: niveles fijos construidos con el precio leído (una vez por segundo).
        if (priceNow != null && now - lastLevelFeedT >= 1_000L) {
            lastLevelFeedT = now
            levels.addPrice(now, priceNow, if (velaNow > 0) velaNow else 5)
        }
        // La clave de aprendizaje solo cambia con una duración confirmada (o confirmada en una sesión anterior),
        // nunca por un valor de respaldo.
        val remembered = Prefs.get(this, "candleConfirmed").roundToInt()
        val keyDur = if (ds.ok) ds.active else remembered
        val lk = if (assetKey.isEmpty() || keyDur <= 0) "" else "$assetKey · ${keyDur}s"
        if (lk.isNotEmpty() && lk != learnKey) {
            if (learnKey.isNotEmpty() && learnKey.substringBefore(" · ") == assetKey) ghosts.reset()
            // v9.6: la primera vez que el activo tiene nombre, hereda lo aprendido con la clave provisional
            // del mismo instrumento ("precio 3 · 5s" → "Compound Index · 5s"): los pesos del campeón no cambian.
            if (learnKey.startsWith("precio ") && !lk.startsWith("precio ") && learnKey.substringAfter(" · ") == lk.substringAfter(" · ")) {
                Learner.migrateKey(this, learnKey, lk)
                migrateShadow(learnKey, lk)
            }
            learnKey = lk
            Learner.switchAsset(this, lk)
        }

        // 5. Cerrar fantasmas vencidas y analizar
        resolvePending(now, payout, velaNow, tickTol)
        val cr = candleRead
        val candleSec = ds.active.toDouble()
        val res = engine.analyze(
            reading, payout, cfg.minConf, now, candleSec,
            { bk, dr -> ghosts.calib(bk, dr) }, ghosts.recent(20), Learner.penalty + volExtra,
            if (Prefs.getBool(this, "guardCusum", true) && now < guardUntil)
                "Varias muestras limpias seguidas fallaron más de lo normal (detector CUSUM). Pausa hasta ${java.text.SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date(guardUntil))}" else null,
            !Prefs.getBool(this, "guardCusum", true)
        )
        curRsi = res.rsi
                if (res.ready && res.strength >= 0.04) {
            if (res.dir > 0) upFrames++ else downFrames++
        }

        val atrPrice = res.atrPx * abs(scaleNow?.b ?: 0.0)
        // v9.24: detector de movimiento brusco (una vez por segundo, con el precio leído).
        if (priceNow != null && now - lastShockFeedT >= 1_000L) {
            lastShockFeedT = now
            shock.threshold = Prefs.get(this, "saltoAtr").toDouble().let { if (it > 0) it else ShockGuard.SHOCK_ATR }
            if (shock.update(now, priceNow, priceAt(now - 60_000L), atrPrice)) {
                thermo60.markShock(assetKey, now); thermo30.markShock(assetKey, now)
                if (Prefs.getBool(this, "pausaBrusco", true))
                    logBlock(BlockManager.Event("movimiento_brusco", String.format(Locale.US, "Movimiento de %.1f ATR en 60 s → sigo operando; si pierdo en los próximos 10 min, espero 10 min · el termómetro cuenta desde aquí", shock.lastMoveAtr)))
            } else if (shock.active(now) && shock.lastShockT == now) { thermo60.markShock(assetKey, now); thermo30.markShock(assetKey, now) }
        }
        // v9.9: avanzar el reanálisis con lectura fresca y limpia del mercado.
        if (rean.suspended) {
            val clean = priceNow != null && res.ready && !tradeOpenAt(now)
            if (clean && reanLastFrameT > 0) reanFreshMs += min(3_000L, now - reanLastFrameT)
            reanLastFrameT = now
            val ast0 = assetStatus
            val dataOk = ds.ok && priceNow != null && (ast0 == null || ast0.state != DataState.CONTRADICTORIO && ast0.state != DataState.DESCONOCIDO)
            val pUpC = Calibrator.pUp(if (res.dir > 0) res.pEst else 1 - res.pEst)
            val pDir = if (res.dir > 0) pUpC else 1 - pUpC
            val m = if (res.xs.isNotEmpty() && !v6On()) PatternMemory.fingerprint(res.xs, reading.candles, res.atrPx, res.volRatio, res.projPx)
                ?.let { PatternMemory.search(it, assetStatus?.name ?: assetKey, ds.active, now) } else null
            val snap = Reanalysis.Snapshot(dataOk, (reanFreshMs / 1000).toInt(), atrPrice, now < guardUntil, now < cusumAlertUntil,
                Calibrator.ev(pDir, payout), m?.n ?: 0, m?.pUp ?: 0.5)
            val end = rean.step(snap, now, Prefs.getBool(this, "requireEdge", false))
            if (end != null) {
                reanMsgUntil = now + 20_000L
                logReanalysis(end, rean.lastExplanation)
            }
        }
        if (priceNow != null && Prefs.getBool(this, "record", true)) {
            Recorder.record(
                this, now, assetKey, priceNow, priceLabel != null, payout, candleSec, atrPrice,
                if (res.dir > 0) res.pEst else 1 - res.pEst, res.state,
                res.pPriorUp, res.volRatio, res.projPx * abs(scaleNow?.b ?: 0.0), res.xs,
                tradeOpenAt(now), ds.state.short, appVersion
            )
        }
        if (priceNow != null) tm.feed(now, priceNow, assetKey)
        if (priceNow != null) try {
            tester.feed(now, priceNow, if (atrPrice > 0) atrPrice else lastAtrPrice, assetKey, lastTa?.sarDir ?: 0, lastTa?.zzDir ?: 0)
            rebote.feed(now, priceNow)
        } catch (e: Exception) { }
        // V2.0: escenario del mercado, una vez por segundo.
        if (now - lastRegimeT >= 1_000L) {
            lastRegimeT = now
            regimeNow = try { tm.regime(now, assetKey, shock.lastShockT > 0 && now - shock.lastShockT < 180_000L) } catch (e: Exception) { Regime.TRANQUILO }
            if (regimeNow != Regime.VAIVEN && now >= vaivenUntil) vaivenLeft = true
            if (vaivenOn() && regimeNow == Regime.VAIVEN && now >= vaivenUntil && (vaivenLeft || now >= vaivenUntil + vaivenMs())) {
                vaivenUntil = now + vaivenMs(); vaivenLeft = false; vaivenGhostN = 0; vaivenGhostW = 0
                overlayWarn = "〰 Vaivén: ${vaivenMs() / 60000} min leyendo el mercado y midiendo fantasmas antes de volver a operar"
                overlayWarnUntil = now + 15_000L
            }
        }
        if (now - lastBookSaveT >= 30_000L) { lastBookSaveT = now; saveSession() }
        // v9.12: cerrar a los 60 s las operaciones en sombra del candidato momentum y etiquetar las imágenes del gráfico.
        MomentumCandidate.resolve(filesDir, now, { priceAt(it) }, { tradeOpenAt(it) }, lastTickTol)
        blocks.resolveGhosts(now, { priceAt(it) }, lastTickTol)
        blocks.step(now)?.let { logBlock(it); saveBlocks() }
        ChartImages.resolve(filesDir, now, { priceAt(it) }, { tradeOpenAt(it) })
        levels.resolve(filesDir, now) { priceAt(it) }
        filtered.resolve(filesDir, now, { priceAt(it) }, lastTickTol)
        // VOTOS V1.1: guardado automático de reportes en Descargas/SenalesVOTOS/auto (cada 2 min; pesados cada 30 min).
        if (!saving && now - AutoSave.lastSaveT >= 300_000L) {
            saving = true
            val ctx = applicationContext
            saveExec.execute { try { AutoSave.tick(ctx, System.currentTimeMillis()) } catch (e: Exception) { } finally { saving = false } }
        }
        // v9.28: sombra a 60 s (por precio) de las operaciones de 30 s.
        for (g in ghosts.resolve60(now, { priceAt(it) }, lastTickTol)) logExpiry(g)
        // v9.31: muestras del motor a 30 s → termómetro de 30 s y conteo reversa / sigue el extremo.
        for (g in ghosts.resolveShort(now, { priceAt(it) }, lastTickTol, 30_000L)) {
            if (g.resS != 0 && g.resS != 1) continue
            thermo30.add(if (g.asset.isNotEmpty()) g.asset else assetKey, g.t, g.resS == 1)
            voteLearn(30, g.votes, g.entry, g.exitS)
            banditLearn(30, g, g.entry, g.exitS)
            val k = when (zoneRel(g.zone, g.dir)) { "reversa" -> 0; "sigue" -> 1; else -> 2 }
            s30[k][1]++; if (g.resS == 1) s30[k][0]++
        }
        // v9.16: lectura completa continua y calentamiento inicial.
        if (res.ready && priceNow != null) {
            if (readySince == 0L) readySince = now
            if (warmUntil == 0L) warmUntil = now + 150_000L
        } else readySince = 0L
        // v9.11: zona extrema del momento (osciladores calculados sobre las velas de la pantalla).
        if (res.ready) zoneRule.update(ZoneRule.classify(res.rsi, res.stochK, res.bbPos), now)
        // v9.11: patrones observados en vivo: a los 60 s se etiquetan con lo que hizo el precio (sin necesidad de operar).
        while (livePats.isNotEmpty() && now >= livePats.first().t + 61_200L) {
            val p = livePats.removeFirst()
            val px = priceAt(p.t + GhostTracker.HORIZON_MS)
            if (px == null && now - p.t < 66_000L) { livePats.addFirst(p); break }
            val mv = if (px != null) px - p.price else 0.0
            val doubt = maxOf(lastTickTol * 2, 0.25 * p.atr)
            val open = tradeOpenAt(p.t) || tradeOpenAt(p.t + GhostTracker.HORIZON_MS)
            val (up, q) = when {
                px == null -> Pair(null, "no:sin_lectura")
                open -> Pair(null, "no:operacion_abierta")
                kotlin.math.abs(mv) < doubt -> Pair(null, "no:movimiento_dudoso")
                else -> Pair(if (mv > 0) 1 else 0, "si")
            }
            PatternMemory.store(filesDir, p.id, p.t, p.asset, p.vela, p.dir, up, "observado", q, p.fp, p.account)
            liveStored++
        }
        if (atrPrice > 0) {
            lastAtrPrice = atrPrice
            volHist.addLast(Pair(now, atrPrice))
            while (volHist.isNotEmpty() && now - volHist.first().first > 300_000L) volHist.removeFirst()
            if (volHist.size >= 40) {
                val avg = volHist.sumOf { it.second } / volHist.size
                volRegime = if (avg > 0) atrPrice / avg else 1.0
                volExtra = when {
                    volRegime > 2.0 -> 0.04
                    volRegime > 1.6 -> 0.02
                    else -> 0.0
                }
            }
        }

        // 5b. Fantasmas cortas de 30 s
        if (res.ready && priceNow != null && atrPrice > 0 && now - lastShort >= 5_000L) {
            shorts.addLast(Short(now, res.dir, priceNow, atrPrice))
            lastShort = now
        }
        for (sg in shorts) {
            if (sg.hit != -1 || now < sg.t + 31_200L) continue
            val px = priceAt(sg.t + 30_000L)
            sg.hit = when {
                px == null -> 2
                abs(px - sg.entry) < 0.25 * sg.atr -> 2
                (px - sg.entry) * sg.dir > 0 -> 1
                else -> 0
            }
        }
        while (shorts.isNotEmpty() && now - shorts.first().t > 120_000L) shorts.removeFirst()
        run {
            val recent = shorts.filter { it.hit == 0 || it.hit == 1 }.filter { now - it.t <= 91_200L }
            shortN = recent.size
            shortHits = recent.count { it.hit == 1 }
        }
        val shortMin = Prefs.get(this, "shortMinV2").toDouble()
        shortOk = shortMin <= 0.0 || (shortN >= 3 && shortHits.toDouble() / shortN * 100.0 >= shortMin)

        // 6. Chequeo cada 15 s: anota una muestra fantasma y, si hay ventaja, emite un dictamen de 1 minuto
        var fresh = false
        // Chequeo cada 5 s (antes 15 s): más oportunidades de operar; las muestras de aprendizaje siguen cada 15 s.
        run { val t1 = System.currentTimeMillis(); perfAdd(3, t1 - perfMark); perfMark = t1 }
        val slot = now / 5_000L
        if (slot != lastSlot) {
            // v9.11: huella de cada vela de 5 s mientras se observa el gráfico, y búsqueda de parecidos en tiempo real.
            val an = assetStatus?.name
            if (res.ready && priceNow != null && atrPrice > 0 && an != null && !an.startsWith("precio ") && ds.ok) {
                PatternMemory.fingerprint(res.xs, reading.candles, res.atrPx, res.volRatio, res.projPx)?.let { fp ->
                    livePats.addLast(LivePat("$sessionId-o${++livePatN}", now, fp, priceNow, atrPrice, an, ds.active, res.dir, accountSeen))
                    while (livePats.size > 40) livePats.removeFirst()
                    // V6.3: con V6 la búsqueda de parecidos (lenta, solo la usa el motor de votos) no frena la decisión.
                    if (!v6On()) lastMatch = PatternMemory.search(fp, an, ds.active, now)
                }
                // v9.12: candidato momentum 5 s en sombra e imagen del gráfico (sin operación abierta).
                val ms = MomentumCandidate.signal(reading.candles)
                lastMom = ms
                // v9.17: durante el reinicio de 5 min, fantasmas de 1 min con las tres estrategias.
                if (blocks.mode == BlockManager.Mode.REINICIO && res.dir != 0) {
                    val mix = if (ms.dir != 0) ms.dir else res.dir
                    blocks.addGhost(now, priceNow, mapOf("mixta" to mix, "motor" to res.dir, "contraria" to -mix))
                }
                MomentumCandidate.observe(now, ms, priceNow, an, ds.active, tradeOpenAt(now))
                if (Prefs.getBool(this, "guardarImagenes", true) && !v6On() && !tradeOpenAt(now)) {   // V6.6: con V6 no se guardan imágenes (ahorra CPU)
                    // V6.3: con V6 la imagen se guarda en segundo plano (escribir a disco ya no retrasa la entrada).
                    if (v6On()) { val pxI = px; val reg = region; val pI = priceNow; val aI = atrPrice; val aN = an; val dA = ds.active; val dir0 = filesDir
                        saveExec.execute { try { ChartImages.capture(dir0, now, pxI, w, h, reg, pI, aI, aN, dA) } catch (e: Exception) { } } }
                    else ChartImages.capture(filesDir, now, px, w, h, region, priceNow, atrPrice, an, ds.active)
                }
            }
            if (lastSlot >= 0) {
                val tot = upFrames + downFrames
                val same = if (res.dir > 0) upFrames else downFrames
                val consist = if (tot == 0) 0.0 else same.toDouble() / tot
                lastConsist = consist
                // v9.8: motivo de este chequeo (para explicar por qué no opera).
                val why = when {
                    !res.ready -> "no veo suficientes velas"
                    priceNow == null -> "precio sin leer"
                    res.state == "block" -> res.risks.firstOrNull { it.level == 2 }?.title ?: "riesgo"
                    res.strength < 0.04 -> "sin dirección clara"
                    res.state.startsWith("lean") && res.hold.isNotEmpty() -> when (res.hold) {
                        "sesgo" -> "filtro: lo aprendido no lo respalda"
                        "contra" -> "filtro: aprendido contra los indicadores"
                        "plano" -> "filtro: mercado plano"
                        else -> "filtro: movimiento esperado chico"
                    }
                    res.state.startsWith("lean") || res.state == "wait" -> "probabilidad bajo el mínimo"
                    consist < 0.5 -> "señal inestable en los últimos 5 s"
                    ghosts.activeVerdict() != null -> "dictamen anterior en curso"
                    awaitingOlymp.isNotEmpty() -> "esperando el saldo de Olymp"
                    else -> ""
                }
                if (why.isNotEmpty()) noTradeReasons.addLast(Pair(now, why))
                while (noTradeReasons.isNotEmpty() && now - noTradeReasons.first().first > 300_000L) noTradeReasons.removeFirst()
                // v9.12: con "Operar con momentum 5 s" la dirección y la oportunidad las da el candidato (solo velas de 5 s).
                val momOn = Prefs.getBool(this, "momentumTrade", false)
                // v9.13: con cualquier tamaño de vela (se mide aparte cada uno).
                val momDir = if (momOn) lastMom.dir else 0
                // v9.14: MODO EXPLORACIÓN: ningún filtro detiene la operación; todos se calculan y se registran
                // (columna filtros_activos) para medir después cuáles sirven. Solo quedan los límites mecánicos:
                // gráfico y precio legibles, una operación a la vez y esperar el saldo de la anterior.
                val explore = Prefs.getBool(this, "modoExploracion", true)
                if (res.ready && priceNow != null && (res.strength >= 0.04 || momDir != 0 || explore)) {
                    // v9.16: antes de operar, 60 s de análisis al encender o cambiar de activo, y 3 s seguidos de lectura
                    // completa (al cerrar una operación la etiqueta de Olymp deja de tapar las últimas velas).
                    // V6.6: con V6 no hay minuto de espera: basta con 1.5 s de lectura completa (V6 ya decide si el mercado se puede leer).
                    val warm = warmUntil > 0L && now >= warmUntil && readySince > 0L && now - readySince >= 3_000L
                    if (!warm) noTradeReasons.addLast(Pair(now, if (warmUntil == 0L || now < warmUntil) "analizando antes de operar" else "esperando lectura completa"))
                    // v9.17: con "cambio bloque" la dirección la da la estrategia activa (mixta = momentum y, si no hay señal,
                    // el motor) y el modo del bloque decide si se puede operar (normal / cada 2 min / reinicio).
                    val blockOn = Prefs.getBool(this, "cambioBloque", true)
                    val mixDir = if (lastMom.dir != 0) lastMom.dir else res.dir
                    val blockDir = when (blocks.strategy) { "motor" -> res.dir; "contraria" -> -mixDir; else -> mixDir }
                    val blockGate = !blockOn || blocks.canTrade(now)
                    if (blockOn && !blockGate) noTradeReasons.addLast(Pair(now, blocks.waitText(now)))
                    // VOTOS V1: con el motor de votos, la dirección la da la suma ponderada de votos.
                    val vOn = votesOn() && !v6On()   // V6.3: con V6 los votos (máquina del tiempo, 10.000 repeticiones) no se calculan antes de decidir
                    val vote = if (vOn) voteEng.decide(currentVotes(now, priceNow, res.dir), (effHorizonMs() / 1000).toInt(), voteEnabled()) else null
                    lastVote = vote
                    // V2.0 · SELECTOR DE ESTRATEGIAS: entre las que quieren operar, elige la de mejor acierto sorteado en este escenario.
                    val pick0 = if (vote != null && banditOn()) {
                        val sig0 = armSignals(now, priceNow, res, vote)
                        // V5.1 · DIRECCIÓN DEL REBOTE: si el último minuto dejó un movimiento de 1 a 3 velas, solo cuentan las
                        // estrategias que apuntan CONTRA ese movimiento (la dirección con mejor resultado real: 56 % en 536).
                        val rebDir = if (reboteOn()) reboteDir(now) else 0
                        val sig = if (rebDir != 0 && sig0.any { it == rebDir }) IntArray(sig0.size) { if (sig0[it] == rebDir) sig0[it] else 0 } else sig0
                        lastSignals = sig
                        val minAcc = Prefs.get(this, "aciertoMinimo").toDouble().let { if (it in 50.0..80.0) it / 100.0 else 0.53 }
                        // V4.3 · REFUERZO POR VELA: si en la vela actual hay estrategias con buen resultado REAL y alguna quiere
                        // operar, se elige entre ellas; las que vienen fallando en esta vela salen menos.
                        // V5.0 · APRENDIZAJE APLICADO: entre las estrategias que quieren operar, 85 de cada 100 veces elige la de
                        // mejor resultado REAL en la vela actual (con ≥ 8 operaciones); el resto explora para seguir midiendo.
                        val boostMask = if (learnMode() && Prefs.getBool(this, "refuerzoVela", true) && velaSecNow > 0) {
                            val en0 = armEnabled()
                            val cand = (0 until StrategyBandit.N).filter { en0.getOrElse(it) { true } && sig.getOrElse(it) { 0 } != 0 }
                            val best = cand.filter { candleStats.count(velaSecNow, it) >= CandleStats.MIN_N }.maxByOrNull { candleStats.adj(velaSecNow, it) }
                            if (best != null && cand.size > 1 && Math.random() < 0.85) {
                                pickWhy = String.format(Locale.US, "🎓 Elijo %s: %.0f %% real en velas de %d s (%.0f ops) · la mejor de: %s", StrategyBandit.ARMS[best],
                                    candleStats.adj(velaSecNow, best) * 100, CandleStats.BUCKETS[CandleStats.bucket(velaSecNow)], candleStats.count(velaSecNow, best), cand.joinToString(", ") { StrategyBandit.ARMS[it] })
                                BooleanArray(StrategyBandit.N) { it == best }
                            } else { if (cand.isNotEmpty()) pickWhy = if (best == null) "🎓 Aún sin 8 operaciones reales de estas estrategias en esta vela: exploro" else "🎓 Exploro (15 de cada 100) para seguir midiendo las demás"; null }
                        } else null
                        if (boostMask != null && boostMask.any { it }) bandit.chooseAny((effHorizonMs() / 1000).toInt(), regimeNow, sig, boostMask, null)
                        else if (learnMode() && regimeNow == Regime.BRUSCO && bruscoLeaderLearn()) {
                            val en = armEnabled()
                            val best = (0 until StrategyBandit.N).filter { en[it] && dictStats.stat(it, Regime.BRUSCO).second >= 20 }
                                .maxByOrNull { dictStats.stat(it, Regime.BRUSCO).first }
                            if (best != null && sig.getOrElse(best) { 0 } != 0) {
                                val (ac, nn) = dictStats.stat(best, Regime.BRUSCO)
                                StrategyBandit.Pick(best, sig[best], ac, StrategyBandit.Stat(ac, nn, ac, 0.0, ac, ac, false, true), true)
                            } else null
                        }
                        else if (learnMode()) bandit.chooseAny((effHorizonMs() / 1000).toInt(), regimeNow, sig, armEnabled(), lowPriorityArms())
                        else if (activeMode()) {
                            // V2.8 · ESPERA MÁXIMA: si pasan N s sin operar (Ajustes, 180), el mínimo baja 2 puntos; al doble, 4.
                            // Nunca por debajo del punto de equilibrio del pago + 1 punto (con 93 %: 52,8 %).
                            if (activeLastT == 0L) activeLastT = now
                            val waitMax = Prefs.get(this, "activoEsperaMax").toLong().coerceIn(30L, 3600L) * 1000L
                            val waited = now - activeLastT
                            activeRelax = if (waited > 2 * waitMax) 0.04 else if (waited > waitMax) 0.02 else 0.0
                            val floor = 1.0 / (1.0 + payout.coerceIn(50.0, 100.0) / 100.0) + 0.01
                            val mc = maxOf(floor, Prefs.get(this, "activoMinTranquilo").toDouble().coerceIn(45.0, 80.0) / 100.0 - activeRelax)
                            val mb = maxOf(floor, Prefs.get(this, "activoMinBrusco").toDouble().coerceIn(45.0, 80.0) / 100.0 - activeRelax)
                            activeMinNow = Pair(mc, mb)
                            bandit.chooseActive((effHorizonMs() / 1000).toInt(), regimeNow, sig, armEnabled(),
                                Prefs.get(this, "exploracionPct").toDouble().coerceIn(0.0, 100.0) / 100.0, mc, mb, dictStats)
                        }
                        else bandit.choose((effHorizonMs() / 1000).toInt(), regimeNow, sig, armEnabled(),
                            Prefs.get(this, "exploracionPct").toDouble().coerceIn(0.0, 100.0) / 100.0)?.takeIf { it.sampled >= minAcc }
                    } else null
                    // V2.5 · FRANJA DÉBIL → SOLO LÍDER y FRANJA DE PROBABILIDAD (ambas se validan con datos y no aplican en aprendizaje).
                    var pick = pick0
                    if (pick != null && activeMode() && now < activePauseUntil) {
                        noTradeReasons.addLast(Pair(now, "⏸ lectura tras 4 pérdidas seguidas: retomo en ${(activePauseUntil - now + 999) / 1000} s (sigo aprendiendo)"))
                        pick = null
                    }
                    if (pick != null && !learnMode() && !activeMode()) {
                        val hs = (effHorizonMs() / 1000).toInt()
                        // V2.7 · BRUSCO → SOLO LÍDER: en escenario brusco solo opera la mejor estrategia de ese escenario con ≥ 55 %.
                        if (Prefs.getBool(this, "soloLiderBrusco", true) && regimeNow == Regime.BRUSCO) {
                            val (ba, bacc) = bandit.regimeBest(hs, Regime.BRUSCO, armEnabled())
                            if (pick.arm != ba || bacc < 0.55) {
                                noTradeReasons.addLast(Pair(now, "escenario brusco: solo opera la líder del brusco con ≥ 55 %"))
                                pick = null
                            }
                        }
                    }
                    if (pick != null && !learnMode() && !activeMode()) {
                        val hs = (effHorizonMs() / 1000).toInt()
                        if (Prefs.getBool(this, "soloLiderDebil", true) && bandit.weakSlot(hs)) {
                            val lead = bandit.leader(hs, regimeNow, armEnabled())
                            if (pick.arm != lead || bandit.leaderAcc(hs, regimeNow, lead) < 0.55) {
                                noTradeReasons.addLast(Pair(now, "franja débil (${StrategyBandit.SLOTS[StrategyBandit.currentSlot()]}): solo opera la líder con V🟢"))
                                pick = null
                            }
                        }
                        if (pick != null && Prefs.getBool(this, "franjaProb", true) && probBand.blocked(res.pEst)) {
                            noTradeReasons.addLast(Pair(now, "probabilidad ${ProbBand.LABEL[ProbBand.bucket(res.pEst)]} sin ventaja medida"))
                            pick = null
                        }
                    }
                    if (v6On() && v6 != null) pick = null
                    lastPick = pick
                    if (banditOn() && warm) {
                        if (pick != null) noPickSince = 0L else if (noPickSince == 0L) noPickSince = now
                        if (!escanerOn() && noPickSince > 0L && now - noPickSince > 600_000L && now > overlayWarnUntil) {   // V8.7: aviso del motor viejo, no aplica con el escáner
                            overlayWarn = "🔄 Ninguna estrategia con ventaja hace 10 min en ${regimeNow.label}: prueba ${thermo.suggestion(assetKey, now)}"
                            overlayWarnUntil = now + 60_000L; noPickSince = now
                        }
                    }
                    // V2.3: en modo aprendizaje, si ninguna estrategia propone, opera con la dirección de los votos.
                    // V3.0: en brusco con "solo la líder", si la líder no propone, no se usa la dirección de los votos.
                    val bruscoOnlyLeader = learnMode() && regimeNow == Regime.BRUSCO && bruscoLeaderLearn()
                    if (bruscoOnlyLeader && pick == null) noTradeReasons.addLast(Pair(now, "brusco: espero a que la líder del escenario proponga"))
                    // V6.0: con el cerebro de régimen, la dirección y la oportunidad las da solo V6 (decisión de la última vela cerrada).
                    val v6Use = v6On() && v6 != null
                    // V7: la decisión debe ser fresca (< 8 s), con dirección, y el modo debe permitir tocar Olymp.
                    val v7Modo = if (v6Use) v7BloqueoModo() else null
                    val v7Exec = if (v6Use && v7Modo == null) v6Dec?.let { v7Ejecucion(it, now) } else null
                    val v6d = v6Dec?.takeIf { v6Use && !multiOn() && it.dir != 0 && now - it.t < 8_000L && v7Modo == null && v7Exec == null }
                    if (v6Use && !multiOn() && v6Dec?.dir != 0 && v6Dec != null) (v7Modo ?: v7Exec)?.let { noTradeReasons.addLast(Pair(now, "🛡 $it")) }
                    // V8.8.1: si la decisión del escáner no se puede ejecutar, queda escrito el porqué (antes quedaba «propuesta» sin explicación)
                    if (v6Use && v6Dec != null && escPropId.isNotEmpty() && v6Dec?.regimen == "escaner") (v7Modo ?: v7Exec)?.also { escMotivo = it }?.takeIf { escUltimaOportunidad(now) }?.let { m -> ciclo.rechazar(escPropId, now, "ejecución: " + m); decisor.anotarRechazo("ejecución: " + m); ultVetoTxt = "🛡 " + m.take(120); ultVetoT = now; escPropId = "" }
                    perfAdd(4, System.currentTimeMillis() - frameT)
                    val decDir = if (v6Use) (v6d?.dir ?: 0) else if (vote == null) 0 else if (learnMode()) (pick?.dir ?: if (bruscoOnlyLeader) 0 else vote.dir) else if (banditOn()) (pick?.dir ?: 0) else vote.dir
                    if (v6Use && decDir == 0) noTradeReasons.addLast(Pair(now, "🧠 " + (v6?.ultima?.razon ?: "V6 leyendo el mercado")))
                    // V2.6: con vencimiento menor a 30 s en Olymp no opera (ni en aprendizaje): a 15 s dio 13/36 (36 %).
                    // V4.0: el sondeo de 1.166 operaciones dio la mejor zona entre 18 y 23 s; se bloquea solo lo menor a 18 s.
                    val shortExpiry = Prefs.getBool(this, "bloquear15s", true) && effHorizonMs() < 16_000L && !v6Use
                    if (shortExpiry) noTradeReasons.addLast(Pair(now, "vencimiento de ${effHorizonMs() / 1000} s en Olymp: usa entre 18 y 30 s (recomendado 20 s)"))
                    val gestorManda = v6Use && gestorOn()   // V8.8.2: con el gestor de sesión, los frenos viejos de dinero no aplican al escáner
                    val resultWait = waitAfterOn() && now < resultWaitUntil && !gestorManda
                    if (resultWait) noTradeReasons.addLast(Pair(now, "⏱ evaluando velas y precio tras el resultado: decido en ${(resultWaitUntil - now + 999) / 1000} s"))
                    val guardPaused = guardOn() && !v6Use && guard.paused(now)
                    if (guardPaused) noTradeReasons.addLast(Pair(now, "⏸ 2 pérdidas seguidas: retomo en ${(guard.pauseUntil - now + 999) / 1000} s"))
                    if (topeOn() && topeHit) noTradeReasons.addLast(Pair(now, "⛔ tope diario alcanzado: no opero más hoy"))
                    val shieldRest = shieldOn() && shield.resting(now) && !gestorManda
                    if (shieldRest) noTradeReasons.addLast(Pair(now, shield.status(now)))
                    val vaivenPaused = (vaivenOn() && !v6Use && now < vaivenUntil) || (topeOn() && topeHit && !gestorManda) || shieldRest
                    if (vaivenPaused) noTradeReasons.addLast(Pair(now, "〰 vaivén: leyendo el mercado, retomo en ${(vaivenUntil - now + 999) / 1000} s"))
                    val operable = warm && !pause.paused(now) && !shortExpiry && !guardPaused && !resultWait && !vaivenPaused && (blockGate || learnMode() || activeMode() || v6Use) && (if (v6Use || vote != null) decDir != 0 else (if (blockOn) blockDir != 0 && (explore || lastMom.dir != 0 || ((res.state == "up" || res.state == "down") && consist >= 0.5))
                        else if (momOn) momDir != 0 else if (explore) res.dir != 0 else (res.state == "up" || res.state == "down") && consist >= 0.5))
                    // v9.19: filtros del usuario "nivel tocado" y "solo zona extrema". Lo que frenan se sigue midiendo
                    // con fantasmas (FilteredGhosts) sin ocupar el lugar de la operación real; las muestras y la memoria
                    // de patrones siguen aprendiendo igual.
                    val preDir = if (v6Use || vote != null) decDir else if (blockOn) blockDir else if (momOn) momDir else res.dir
                    // V2.5: con Auto encendido solo se emite el dictamen (y vibra) si el botón de Olymp está ubicado;
                    // si un toque anterior no llegó, se reintenta unos segundos después con la señal fresca.
                    val tapOk = !Prefs.autoTrade(this) || tapReady(preDir > 0)
                    if (operable && !tapOk) noTradeReasons.addLast(Pair(now, "no ubico el botón de Olymp: espero a verlo para no perder la entrada"))
                    if (operable && now < retryAfterT) noTradeReasons.addLast(Pair(now, "reintento tras toque que no llegó en ${(retryAfterT - now + 999) / 1000} s"))
                    val slotFree = operable && ghosts.activeVerdict() == null && awaitingOlymp.isEmpty() && tapOk && now >= retryAfterT
                    // v9.28: SIN FILTROS: los filtros se calculan y quedan anotados en la operación (filtros_activos), pero no frenan.
                    // Las pausas por dinero (2 pérdidas, protección, freno de sesión, salto, ciclos, modo meta) siguen con su interruptor.
                    val userWhyAll = if (slotFree) userFilter(now, priceNow, preDir, if (blockOn) "${blocks.strategy}:" + (if (lastMom.dir != 0) "momentum" else "motor") else "motor") else ""
                    // V2.7: en modo activo solo frena el freno de sesión (si está configurado); el resto de filtros lentos
                    // (espera tras salto, vela corta, ciclos, nivel tocado…) frenaban señales que en sombra acertaban 48–50 %.
                    val userWhy = if (gestorManda) "" else if (v6Use) userWhyAll.split("+").filter { it == "freno_sesion" }.joinToString("+") else if (learnMode()) "" else if (activeMode()) userWhyAll.split("+").filter { it == "freno_sesion" }.joinToString("+") else if (!free()) userWhyAll else userWhyAll.split("+").filter { r ->
                        r.startsWith("meta_") || r.startsWith("pausa_") || r == "freno_sesion" || r == "movimiento_brusco" || r == "ciclo" || r == "sigue_extremo_30" || r == "vela_corta_30" || r == "votos_bajos" || r == "espera_salto"
                    }.joinToString("+")
                    // No se abre otra operación mientras se verifica la anterior con el saldo (unos 3 s).
                    // V2.9.3 · fantasma de volteo: arranca cuando llega la señal que iba a ir volteada; se resuelve a los N s.
                    var confBlock = false
                    ghostConf?.let { gc ->
                        if (gc.result == 0 && now - gc.t >= ghostFlipMs()) { gc.p1 = priceNow; gc.result = if ((priceNow - gc.p0) * gc.dir > 0) 1 else -1 }
                        if (gc.result != 0 && now - gc.t > ghostFlipMs() + 25_000L) ghostConf = null   // sin señal a tiempo: se descarta
                    }
                    if (slotFree && userWhy.isEmpty() && guardOn() && ghostFlipOn() && !v6Use) {
                        val gc = ghostConf
                        if (gc == null && guard.flipNext && preDir != 0) {
                            guard.takeFlip(); ghostConf = GhostConf(now, -preDir, priceNow); confBlock = true
                        } else if (gc != null && gc.result == 0) confBlock = true
                    }
                    if (confBlock) ghostConf?.let { gc ->
                        noTradeReasons.addLast(Pair(now, "👻 fantasma de volteo hacia ${if (gc.dir > 0) "SUBE" else "BAJA"}: decido en ${(gc.t + ghostFlipMs() - now + 999) / 1000} s"))
                    }
                    // V4.1: freno del tester. Solo actúa si el tester demostró acierto (≥ 54 % en ≥ 300 proyecciones)
                    // y ahora proyecta fuerte en contra (≥ 58 %). Mientras no lo demuestre, solo mira y aprende.
                    val tBlock = slotFree && userWhy.isEmpty() && !confBlock && !learnMode() && !v6Use && testerBlocks(preDir)
                    if (tBlock) noTradeReasons.addLast(Pair(now, "🔭 el tester proyecta fuerte en contra: espero la siguiente señal"))
                    // V4.2: freno de las técnicas (solo las ya demostradas con resultados reales).
                    val tecWhy = if (slotFree && userWhy.isEmpty() && !confBlock && !tBlock && !learnMode() && !v6Use && Prefs.getBool(this, "tecnicasFreno", true)) tecStats.blocks(lastTec?.dirs, preDir) else ""
                    if (tecWhy.isNotEmpty()) noTradeReasons.addLast(Pair(now, "📚 $tecWhy: espero la siguiente señal"))
                    // V4.4 · REBOTE MEDIDO: solo opera contra un movimiento de 1 a 3 velas en el último minuto; plano, a favor o
                    // contra un movimiento muy fuerte se deja pasar y se mide en sombra. Vale también en modo aprendizaje.
                    var rebCls = ReboteGate.Cls.REBOTE
                    if (reboteOn() && !v6Use && slotFree && userWhy.isEmpty() && !confBlock && !tBlock && tecWhy.isEmpty() && preDir != 0) {
                        val a = if (atrPrice > 0) atrPrice else lastAtrPrice
                        val m60 = tester.move(now, 60); val m30 = tester.move(now, 30)
                        rebCls = ReboteGate.classify(preDir, m60, m30, a, Prefs.get(this, "reboteMin").toDouble().coerceIn(0.2, 5.0), Prefs.get(this, "reboteMax").toDouble().coerceIn(1.0, 20.0))
                        if (rebCls != ReboteGate.Cls.REBOTE) {
                            if (priceNow != null) rebote.shadow(now, preDir, priceNow, effHorizonMs(), rebCls)
                            reboteText = when (rebCls) {
                                ReboteGate.Cls.SIN_DATOS -> "↩ Rebote medido: juntando 60 s de precio…"
                                ReboteGate.Cls.PLANO -> String.format(Locale.US, "↩ Espero: mercado plano (se movió %.1f velas en 60 s; pido %.1f)", kotlin.math.abs((m60 ?: 0.0) / a), Prefs.get(this, "reboteMin"))
                                ReboteGate.Cls.FAVOR -> String.format(Locale.US, "↩ Espero: la señal %s va A FAVOR del movimiento (%.1f velas en 60 s); solo opero rebotes", if (preDir > 0) "SUBE" else "BAJA", kotlin.math.abs((m60 ?: 0.0) / a))
                                else -> String.format(Locale.US, "↩ Espero: movimiento MUY FUERTE (%.1f velas en 30 s): no opero en contra", kotlin.math.abs((m30 ?: 0.0) / a))
                            }
                            noTradeReasons.addLast(Pair(now, reboteText))
                        } else reboteText = String.format(Locale.US, "↩ Rebote: %s contra %.1f velas en 60 s", if (preDir > 0) "SUBE" else "BAJA", kotlin.math.abs((m60 ?: 0.0) / a))
                    }
                    // V8.8.2: si el escáner aprobó una operación y el ejecutor viejo no la deja salir, queda escrito por qué
                    if (v6Use && v6d != null && v6d.regimen == "escaner" && escPropId.isNotEmpty() &&
                        !(slotFree && userWhy.isEmpty() && !confBlock && !tBlock && tecWhy.isEmpty() && rebCls == ReboteGate.Cls.REBOTE)) {
                        val why = when {
                            !warm -> "el motor todavía calienta"
                            shortExpiry -> "vencimiento corto bloqueado"
                            guardPaused -> "pausa por 2 pérdidas"
                            resultWait -> "espera tras el resultado"
                            vaivenPaused -> if (topeOn() && topeHit) "tope diario viejo alcanzado" else if (shieldRest) "escudo en descanso" else "vaivén"
                            !operable -> "decisión sin dirección para el ejecutor"
                            ghosts.activeVerdict() != null || awaitingOlymp.isNotEmpty() -> "otra operación esperando resultado de Olymp"
                            !tapOk -> "no ubico el botón Arriba/Abajo de Olymp"
                            now < retryAfterT -> "reintento tras un toque que no llegó"
                            userWhy.isNotEmpty() -> "filtro: $userWhy"
                            confBlock -> "fantasma de volteo"
                            else -> "filtro viejo (tester/técnicas/rebote)"
                        }
                        escMotivo = why
                        if (escUltimaOportunidad(now)) { ciclo.rechazar(escPropId, now, "ejecución: $why"); decisor.anotarRechazo("ejecución: $why"); ultVetoTxt = "🛡 ejecución: $why"; ultVetoT = now; escPropId = ""; escMotivo = "" }
                    }
                    if (slotFree && userWhy.isEmpty() && !confBlock && !tBlock && tecWhy.isEmpty() && rebCls == ReboteGate.Cls.REBOTE) {
                        // v9.11: regla de zona extrema (puede invertir la dirección una vez para validarla, o pedir no operar).
                        val zOn = Prefs.getBool(this, "zonaInversa", true) && vote == null && !v6Use
                        val baseDir = if (v6Use || vote != null) decDir else if (blockOn) blockDir else if (momOn) momDir else res.dir
                        val zdRule = if (zOn) zoneRule.decide(baseDir) else ZoneRule.Decision(baseDir, "", "")
                        // En exploración la regla de zona solo se registra: no invierte ni frena.
                        val zd = if (explore) ZoneRule.Decision(baseDir, if (zdRule.role.isEmpty()) "" else "registro:${zdRule.role}", zdRule.why) else zdRule
                        val gcUse = if (reboteOn() || v6Use) null else ghostConf?.takeIf { it.result != 0 }
                        val flipNow = gcUse == null && !reboteOn() && !v6Use && guardOn() && guard.flipNext && guard.takeFlip()
                        val dir0 = if (zd.dir != 0) zd.dir else baseDir
                        val dirFinal = when { gcUse != null && gcUse.result == 1 -> gcUse.dir; flipNow -> -dir0; else -> dir0 }
                        val g = Ghost(now, dirFinal, priceNow, res.bucket, res.pEst, 1, res.xs, res.pPriorUp, atrPrice)
                        if (dirFinal != dir0) g.flipped = true
                        val ghostTag = if (gcUse == null) "" else if (gcUse.result == 1) "+fantasma_confirmo" else "+fantasma_no"
                        if (gcUse != null) { lastGhostConfText = if (gcUse.result == 1) "👻 El fantasma confirmó: operé VOLTEADA" else "👻 El fantasma no confirmó (rebote): operé NORMAL"; lastGhostConfT = now; ghostConf = null }
                        g.engine = if (vote != null) "votos" else if (blockOn) when (blocks.strategy) {
                            "motor" -> "motor"
                            "contraria" -> "contraria:" + (if (lastMom.dir != 0) "momentum" else "motor")
                            else -> if (lastMom.dir != 0) "mixta:momentum_${lastMom.rule}" else "mixta:motor"
                        } else if (momOn) "momentum5s:${lastMom.rule}" else "motor"
                        if (vote != null) { g.votes = vote.votes; g.voteText = voteSummary(vote) }
                        g.regime = regimeNow.label; g.regimeE = regimeNow
                        if (pick != null) { g.armName = StrategyBandit.ARMS[pick.arm]; g.engine = "v2:" + g.armName; g.verText = verText(pick) }
                        if (g.flipped) g.verText = "🔁 volteada (racha protegida) · " + g.verText
                        g.blockNo = blocks.blockNo; g.blockPos = blocks.position + 1; g.blockMode = blocks.mode.label; g.strategy = blocks.strategy
                        levels.relation(priceNow, g.dir)?.let { r -> g.lvKind = r.kind; g.lvTouches = r.touches; g.lvDist = r.dist; g.lvRel = r.rel; g.lvFlipped = r.flipped; g.lvAgeMin = r.ageMin }
                        g.zoneSec = zoneRule.secondsInZone(now)
                        g.zone = zoneRule.zone.label
                        g.zoneRole = zd.role
                        g.zoneEp = zoneRule.episode
                        g.zoneBlock = zOn && zd.dir == 0
                        g.zoneWhy = zd.why
                        g.confirm = confirmLeft > 0
                        g.refresh = now < refreshUntil
                        g.shortBlock = !g.confirm && !g.refresh && !shortOk
                        // H1: sin duración de vela validada se muestra, pero no se opera.
                        g.durBlock = durGate && !ds.ok
                        stamp(g, ds, res, frameT)
                        g.assetBlock = !g.assetOk
                        // v9.7: vencimiento distinto del esperado (visto en los últimos 2 min): se muestra pero no se opera.
                        expiryGate = Prefs.getBool(this, "expiryGate", true)
                        val expected = Prefs.get(this, "expirySec").roundToInt()
                        g.expirySeen = if (now - expirySeenT < 120_000L) expirySeen else 0
                        g.expiryBlock = expiryGate && !expiryAuto(g.expirySeen) && g.expirySeen > 0 && expected > 0 && g.expirySeen != expected
                        g.reanBlock = rean.suspended
                        // v9.14: todos los filtros que habrían frenado esta operación (se registran siempre).
                        val fl = ArrayList<String>()
                        if (res.state == "block") fl.add("riesgo:" + (res.risks.firstOrNull { it.level == 2 }?.title ?: "riesgo").replace(' ', '_'))
                        if (res.hold.isNotEmpty()) fl.add("filtro_" + res.hold)
                        if (res.state.startsWith("lean") || res.state == "wait") fl.add("bajo_umbral_probabilidad")
                        if (res.strength < 0.04) fl.add("sin_direccion_clara")
                        if (consist < 0.5) fl.add("senal_inestable")
                        if (g.confirm) fl.add("confirmacion")
                        if (g.refresh) fl.add("refresco")
                        if (g.shortBlock) fl.add("filtro_corto")
                        if (g.durBlock) fl.add("vela_no_validada")
                        if (g.assetBlock) fl.add("activo_no_validado")
                        if (g.expiryBlock) fl.add("vencimiento_distinto")
                        if (g.reanBlock) fl.add("reanalisis")
                        if (zdRule.dir == 0 && zOn) fl.add("regla_zona")
                        if (zdRule.dir != 0 && zdRule.dir != baseDir) fl.add("regla_zona_invertiria")
                        when (ZoneRule.classify(res.rsi, res.stochK, res.bbPos)) {
                            ZoneRule.Zone.SOBRECOMPRA -> if (g.dir > 0) fl.add("sigue_extremo") else fl.add("contra_extremo")
                            ZoneRule.Zone.SOBREVENTA -> if (g.dir < 0) fl.add("sigue_extremo") else fl.add("contra_extremo")
                            else -> {}
                        }
                        if (lastMom.dir != 0 && lastMom.dir != g.dir) fl.add("contra_momentum")
                        lastMatch?.let { m -> if (m.n >= 10 && (m.pUp - 0.5) * g.dir < 0) fl.add("contra_patrones") }
                        if (userWhyAll.isNotEmpty()) userWhyAll.split("+").forEach { fl.add("usuario:$it") }
                        g.filters = fl.joinToString(";")
                        g.horizonMs = effHorizonMs()
                        g.explore = explore
                        if (learnMode()) {
                            g.learn = true
                            g.engine = "aprendizaje:" + (if (g.armName.isNotEmpty()) g.armName else "votos")
                            g.confirm = false; g.refresh = false; g.shortBlock = false
                            g.expiryBlock = false; g.reanBlock = false; g.zoneBlock = false
                        }
                        if (v6Use && v6d != null) {
                            g.engine = (if (learnMode()) "aprendizaje:" else "") + "v6:" + v6d.estrategia + (if (v6d.exploracion) "+exploracion" else "")
                            g.v6Key = v6d.key
                            g.armName = ""
                            g.verText = "🧠 " + v6d.razon
                            g.regime = "v6:" + v6d.regimen
                        }
                        if (g.flipped) g.engine += "+volteo"
                        g.engine += ghostTag
                        if (waitAfterOn()) g.engine += "+espera" + Prefs.get(this, "esperaResultadoSeg").roundToInt()
                        // V2.7: el modo activo no usa confirmación, refresco ni reanálisis (su control es el de 4 pérdidas).
                        if (activeMode()) { g.confirm = false; g.refresh = false; g.shortBlock = false; g.reanBlock = false; g.zoneBlock = false }
                        if (explore) {
                            g.confirm = false; g.refresh = false; g.shortBlock = false; g.durBlock = false
                            g.assetBlock = false; g.expiryBlock = false; g.reanBlock = false; g.zoneBlock = false
                        }
                        g.tec = lastTec?.dirs
                        g.rebote = reboteOn()
                        g.note = if (reboteOn()) reboteText.removePrefix("↩ ") else ""
                        // V4.2 · ESCUDO: si toca cuidar, esta señal va de PRUEBA (se mide con el precio, no se toca Olymp).
                        // V7.8: con el supervisor SAR encendido el escudo NO frena las señales del motor V7 (en la sesión del
                        // 19/11 convirtió 83 en "prueba" y esas ganaron 49 %, igual que las operadas: solo quitaba volumen).
                        val sarManda = v6Use && v6d != null && Prefs.getBool(this, "v77Sar", true)
                        if (shieldOn() && !sarManda) { applyShieldCfg(); if (!shield.allowReal(now)) g.shieldBlock = true }
                        ghosts.add(g)
                        fresh = true
                        if (v6Use) { v6d?.let { v7Dict[g.id] = it
                            try { val tN = System.currentTimeMillis(); val pid = if (it.regimen == "escaner" && escPropId.isNotEmpty()) escPropId else "g${g.id}"
                                if (ciclo.reg(pid) == null) ciclo.proponer(pid, tN, if (it.regimen == "escaner") "escaner" else "motor", it.dir, it.vencS)
                                ultToqueBotT = tN; ciclo.intento(pid, tN, it.vencS); auditor.abrir(tN, it.dir, lastGoodPrice ?: Double.NaN); try { val cx = vida.ctxActual; val lec = cerebro.leer(tN, activoClave(), vencClave(), try { escaner.leer().mapValues { v -> v.value.first } } catch (e: Exception) { emptyMap() })
                                    libreta.abrir(Libreta.Ficha(pid, tN, it.dir, lastGoodPrice ?: Double.NaN, cerebro.ultAtr, cx?.ext ?: Double.NaN, cx?.pos ?: Double.NaN, if (lec.x == null) 0.5 else lec.p.let { p -> if (lec.dir == it.dir) p else 1 - p }, it.razon.take(60).replace(",", ";"), it.regimen, it.vencS, lec.x, lec.clave)) } catch (e: Exception) { }
                                 cicloIds[g.id] = pid; if (it.regimen == "escaner") escPropId = "" } catch (e: Exception) { } }; v6Dec = null; v6LatUlt = System.currentTimeMillis() - frameT; lat.add("lectura→orden", v6LatUlt) }
                        if (activeMode()) activeLastT = now
                        val blockWhy = when {
                            g.refresh -> "pausa de refresco tras pérdidas"
                            g.confirm -> "modo confirmación"
                            g.shortBlock -> "filtro corto"
                            g.durBlock -> "duración de vela sin confirmar"
                            g.assetBlock -> "activo sin identificar"
                            g.expiryBlock -> "vencimiento distinto en Olymp"
                            g.reanBlock -> "reanálisis tras racha interrumpida"
                            g.zoneBlock -> "zona extrema: ${g.zoneWhy}"
                            g.shieldBlock -> "🛡 operación de prueba del escudo (sin tocar)"
                            else -> ""
                        }
                        if (blockWhy.isEmpty()) lastOperableT = now else noTradeReasons.addLast(Pair(now, blockWhy))
                    } else if (now - lastSampleT >= 15_000L) {
                        val g = Ghost(now, res.dir, priceNow, res.bucket, res.pEst, 0, res.xs, res.pPriorUp, atrPrice)
                        stamp(g, ds, res, frameT)
                        if (g.zone.isEmpty()) g.zone = zoneRule.zone.label
                        g.votes = currentVotes(now, priceNow, res.dir)
                        g.arms = armSignals(now, priceNow, res, voteEng.decide(g.votes!!, (effHorizonMs() / 1000).toInt(), voteEnabled()))
                        g.regimeE = regimeNow
                        ghosts.add(g)
                        lastSampleT = now
                    }
                }
            }
            lastSlot = slot
            upFrames = 0
            downFrames = 0
        }

        // 7. Textos de la burbuja
        val ui = buildTexts(res, scaleNow, priceNow, priceLabel, priceCalc, payout, payoutAuto != null && cfg.autoPayout, candleSec, cr != null, dec, now)
        lastRes = res
        // v9.13: capa visual: lo que la app lee y piensa, dibujado sobre el gráfico sin tapar ninguna vela.
        // V8.4 · con la tarjeta VOTOS·IA, el gráfico lo dibuja la capa IA (velas, tendencia, soporte, recorrido)
        if (tarjeta != null) try {
            val sc = scaleNow
            val av = if (sc != null && reading.candles.size >= Escaner.MIN_VELAS) AnalisisVisual.analizar(
                reading.candles.map { c -> Escaner.Vela(0L, sc.price((if (c.up) c.bodyBotY else c.bodyTopY).toDouble()), sc.price(c.highY.toDouble()), sc.price(c.lowY.toDouble()), sc.price(c.closeY.toDouble())) },
                priceNow ?: Double.NaN) else null
            analisisVisual = av
            if (Prefs.getBool(this, "capaIA", true) && sc != null) {
                val datos = CapaIA.Datos(reading.candles, sc.a, sc.b, av, Rect(region), capW, capH, realW, realH,
                    (sc.axisLeft - capW * 0.04).toInt().coerceAtMost((capW * 0.80).toInt()), tarjeta?.rect, (tarjeta?.modoDibujo ?: CapaIA.MODO_VELAS).let { if (it == CapaIA.MODO_PLEGADA || !Prefs.getBool(this, "capaTodo", true)) it else CapaIA.MODO_TODO })
                main.post { val c = capa ?: CapaIA(this).also { capa = it }; c.mostrar(); c.actualizar(datos) }
            } else if (capa != null) main.post { capa?.quitar() }
        } catch (e: Exception) { }
        if (tarjeta == null && Prefs.getBool(this, "capaVisual", true) && reading.candles.size >= 4) {
            val act = ghosts.activeVerdict()
            val decision = when {
                act != null && act.tapped && priceNow != null -> {
                    // v9.16: seguimiento en vivo de la operación abierta.
                    val ent = if (act.entryUsed > 0) act.entryUsed else act.entry
                    val mv = (priceNow - ent) * act.dir
                    val left = ((act.tapT + act.horizonMs - now) / 1000).coerceAtLeast(0)
                    val p15 = priceAt(now - 15_000L)
                    val tr = if (p15 == null) "" else if (priceNow > p15) " · precio 15 s ▲" else if (priceNow < p15) " · precio 15 s ▼" else " · precio 15 s ="
                    val atrTxt = if (atrPrice > 0) String.format(Locale.US, " (%+.2f ATR)", mv / atrPrice) else ""
                    "operación ${if (act.dir > 0) "▲" else "▼"} ${if (mv > 0) "va ganando" else if (mv < 0) "va perdiendo" else "empatada"}$atrTxt · quedan ${left}s$tr"
                }
                act != null -> "dictamen: no opera"
                warmUntil == 0L || now < warmUntil -> "analizando antes de operar: ${if (warmUntil == 0L) 150 else ((warmUntil - now) / 1000)} s"
                else -> noTradeReasons.lastOrNull()?.second ?: "evaluando"
            } + (if (!res.ready) " · Olymp tapa velas (veo ${reading.candles.size})" else "")
            val blockTxt = if (Prefs.getBool(this, "cambioBloque", true))
                "B${blocks.blockNo} ${blocks.wins}/${blocks.position} · ${blocks.mode.label} · ${blocks.strategy} · " else ""
            val m = lastMatch
            val sc = scaleNow
            val usaV6 = v6On() && Prefs.getBool(this, "capaV6", true)
            val v6Nueva = if (usaV6 && sc != null && sc.b != 0.0) try { buildV6Layer(sc, reading.candles, now) } catch (e: Exception) { null } else null
            // V7.27: SIN conservar capas viejas (una capa vieja queda corrida sobre velas y eje y estorba la lectura).
            // Lo que sí se mantiene: con la capa V6 elegida no se salta a la capa técnica (H/LH, POC, BOS) en un cuadro malo.
            val v6Layer = v6Nueva
            val tecnicaOk = !usaV6
            val levelMarks = if (sc == null || sc.b == 0.0 || priceNow == null || v6Layer != null) emptyList() else levels.visible(priceNow).map {
                VisionPlan.LevelMark(((it.price - sc.a) / sc.b).roundToInt(), "${it.kind}${if (it.flipped) "↺" else ""} ×${it.touches}", it.flipped)
            }
            val shownDir = if (res.ready && res.strength >= 0.04) res.dir else 0
            visionLine = VisionPlan.cardLine(reading.candles.size, scanIdx, shownDir, res.pEst, zoneRule.zone.label, lastMom.dir, lastMom.rule, m?.n ?: 0, m?.pUp ?: 0.5) +
                (if (!res.ready) " · Olymp tapa velas" else "")
            val plan = VisionPlan.build(intArrayOf(region.left, region.top, region.right, region.bottom), reading.candles, scanIdx++, capH,
                if (v6Layer == null && res.ready && res.strength >= 0.04) res.dir else 0, res.pEst, (blockTxt + decision).take(110), if (res.ready) res.projPx else 0.0,
                lastMom.dir, lastMom.rule, zoneRule.zone.label, m?.n ?: 0, m?.pUp ?: 0.5, res.patterns.take(30), levelMarks,
                ta = if (v6Layer == null && tecnicaOk && Prefs.getBool(this, "capaTecnica", true)) lastTa else null,
                trendTxt = if (v6Layer != null || !tecnicaOk) "" else lastTa?.let { t -> "TENDENCIA " + (when { t.zzDir > 0 && t.sarDir > 0 -> "▲ ALCISTA"; t.zzDir < 0 && t.sarDir < 0 -> "▼ BAJISTA"; else -> "↔ LATERAL" }) + " · ZZ " + t.zzText + " · SAR " + (if (t.sarDir > 0) "▲" else "▼") } ?: "",
                bannerTxt = if (v6Layer != null) "" else if (v6On() && v6 != null) v6Banner() else lastPick?.let { pk -> (if (pk.dir > 0) "DECIDE ▲ SUBE" else "DECIDE ▼ BAJA") + " · " + StrategyBandit.ARM_LABEL[pk.arm] + String.format(Locale.US, " %.0f%%", pk.stat.acc * 100) + " · " + regimeNow.label } ?: ("ESPERA · " + regimeNow.label),
                bannerDir = if (v6On() && v6 != null) (v6?.ultima?.dir ?: 0) else (lastPick?.dir ?: 0),
                proj = if (v6Layer != null) emptyList() else testerMarks(sc, candleSec, reading.candles),
                secPx = reading.candles.let { cs -> if (cs.size < 3 || candleSec <= 0) 0.0 else
                    (1 until cs.size).map { cs[it].x0 - cs[it - 1].x0 }.sorted()[(cs.size - 1) / 2] / candleSec },
                testerTxt = if (Prefs.getBool(this, "testerVisible", true)) (priceNow?.let { tester.openText(now, it) }?.takeIf { it.isNotEmpty() } ?: lastTraceText) else "",
                testerDir = tester.openTrace()?.dir ?: 0,
                tecMarks = if (v6Layer == null && tecnicaOk && Prefs.getBool(this, "tecnicasVisible", true)) tecMarksNow() else emptyList(), v6 = v6Layer)
            val cw = capW; val ch = capH; val rw = realW; val rh = realH
            val zonaPrecio = sc?.let { (it.axisLeft - capW * 0.04).toInt().coerceAtMost((capW * 0.70).toInt()) } ?: (capW * 0.70).toInt()
            main.post {
                val v = vision ?: VisionOverlay(this).also { vision = it }
                v.zonaLecturaX = zonaPrecio
                v.exclude = try { overlay?.rect } catch (e: Exception) { null }   // V5.0.1: no dibujar encima de la burbuja
                v.show()
                v.update(plan, cw, ch, rw, rh)
            }
        } else if (vision?.isShown == true) {
            main.post { vision?.hide() }
        }
        lastPayoutAuto = payoutAuto != null && cfg.autoPayout
        lastCandleSec = candleSec
        lastDec = dec
        lastTickTol = tickTol
        lastInfo = ui[5]
        if (debugWanted) debugBitmap = drawDebug(px, w, h, reading, mask, scaleNow)
        val isUp = ghosts.activeVerdict()?.dir == 1
        val card = cardTexts(now, priceNow)
        val autoOn = Prefs.autoTrade(this) && ghosts.activeVerdict()?.let { !it.confirm && !it.shortBlock && !it.refresh && !it.durBlock && !it.assetBlock && !it.expiryBlock && !it.reanBlock && !it.zoneBlock && !it.shieldBlock } != false
        val shieldShadow = ghosts.activeVerdict()?.shieldBlock == true
        val calcSt = try { if (Prefs.getBool(this, "panelCalculos", true)) calcState(now) else null } catch (e: Exception) { null }
        // V7.26: todo lo pesado se calcula aquí (hilo de lectura); el hilo principal solo pinta.
        val mv = try { meterNow() } catch (e: Exception) { null to "" }
        val tt = try { v6Titulo(ui[0], ui[1]) } catch (e: Exception) { ui[0] to ui[1] }
        val vc = try { voteCard() } catch (e: Exception) { "" }
        val vl = visionLine
        main.post {
            overlay?.render(tt.first, tt.second, ui[2], ui[3], ui[4], ui[6], card.first, card.second, card.third, vl, vc, mv.first, mv.second)
            if (calcSt != null) overlay?.setCalc(calcSt)
            if (fresh) {
                // V2.5: con Auto, vibra solo cuando el toque llegó (dentro de doTap); si no llega, libera el turno.
                if (autoOn) { if (!doTap(isUp)) releaseVerdict(tapInfo.removePrefix("No toqué ").ifEmpty { "toque no enviado" }) }
                else if (!Prefs.autoTrade(this) && !shieldShadow) vibrate(isUp)   // manual: la vibración es el aviso para tocar
            }
        }
    }

    /** Cierra fantasmas vencidas y operaciones que esperan el saldo de Olymp (también sin imagen nueva). */
    private fun resolvePending(now: Long, payout: Double, velaNow: Int, tickTol: Double) {
        val resolved = ghosts.resolve(now, { t -> priceAt(t) }, tickTol)
        lastPayoutUsed = payout
        for (g in resolved) {
            if (g.kind == 1 && g.tapped && g.tapOpened == "si" && !g.balBefore.isNaN()) {
                // Operación real: el resultado definitivo lo da el saldo de Olymp.
                awaitingOlymp.add(g)
            } else {
                finalizeResult(g, payout, velaNow)
            }
        }
        // Resultado real de Olymp: saldo después del vencimiento vs. saldo antes del toque.
        val itAw = awaitingOlymp.iterator()
        while (itAw.hasNext()) {
            val g = itAw.next()
            val due = (if (g.tapT > 0) g.tapT else g.t) + g.horizonMs
            val after = balHist.lastOrNull { it.first >= due + 2_500L }
            if (after != null) {
                val appRes = g.res
                g.res = Rules.olympResult(g.balBefore, after.second)
                if (g.res == 0 || g.res == 1) try { tester.setOlymp(g.id, g.res == 1) } catch (e: Exception) { }
                // v9.28: el saldo después del vencimiento es el nuevo saldo limpio de la sesión.
                balSession.onResolved(after.second, awaitingOlymp.any { it !== g })
                g.olymp = "olymp"
                if (appRes == g.res) olympMatch++ else olympFixed++
                g.resolvedAt = now
                try { anotarUltimaOp(g, appRes, after.second - g.balBefore) } catch (e: Exception) { }
                finalizeResult(g, payout, velaNow)
                itAw.remove()
            } else if (now > due + 20_000L) {
                g.olymp = "app_sin_saldo"
                try { anotarUltimaOp(g, g.res, Double.NaN) } catch (e: Exception) { }
                finalizeResult(g, payout, velaNow)
                itAw.remove()
            }
        }
    }

    /**
     * v9.5.2: si la pantalla no cambia, Android no entrega imágenes nuevas y la burbuja se quedaba congelada
     * (por ejemplo en "✓ ACERTÓ" o en "NO OPERAR") hasta que algo se moviera en pantalla.
     * Cada segundo sin imagen nueva se cierran los resultados pendientes y se actualiza la burbuja con un aviso.
     * No se emiten dictámenes ni se toca nada con datos viejos.
     */
    private fun idleTick() {
        val now = System.currentTimeMillis()
        val res = lastRes ?: return
        if (now - lastFrameT < 1_500L || now - lastIdleT < 1_000L) return
        lastIdleT = now
        try {
            resolvePending(now, lastPayoutUsed, durStatus?.active ?: 5, lastTickTol)
            val ui = buildTexts(res, null, null, null, null, lastPayoutUsed, lastPayoutAuto, lastCandleSec, candleRead != null, lastDec, now)
            val wait = (now - lastFrameT) / 1000
            val sub = "⚠ La pantalla no ha cambiado hace ${wait}s: espero imagen nueva (no opera con datos viejos)\n" + ui[2]
            lastInfo = ui[5]
            val card = cardTexts(now, lastGoodPrice)
            val vc = try { voteCard() } catch (e: Exception) { "" }; val mv = try { meterNow() } catch (e: Exception) { null to "" }; val vl = visionLine
            main.post { overlay?.render(ui[0], ui[1], sub, ui[3], ui[4], ui[6], card.first, card.second, card.third, vl, vc, mv.first, mv.second) }
        } catch (e: Throwable) {
            lastInfo = "Error: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** Registra un resultado: historial, aprendizaje y modo confirmación. */
    private fun finalizeResult(g: Ghost, payout: Double, velaNow: Int) {
        if (g.kind == 1 && (g.tapped || g.tapOpened == "no") && (g.tapOpened != "si" || g.olymp != "olymp")) g.res = -1
        val decided = g.res == 0 || g.res == 1
        if (g.kind == 0 && decided) thermo60.add(if (g.asset.isNotEmpty()) g.asset else assetKey, g.t, g.res == 1)
        if (g.kind == 0 && decided) { voteLearn(60, g.votes, g.entryUsed, g.exit); banditLearn(60, g, g.entryUsed, g.exit) }
        // V2.5: franja de probabilidad (sin modo aprendizaje) y activo por franja horaria.
        // V6.0: resultado real de una operación del cerebro (solo para su pausa por pérdidas; la memoria aprende con el precio).
        if (g.kind == 1 && !decided && g.engine.contains("v6:")) try { cicloIds.remove(g.id)?.let { pid -> val tC = System.currentTimeMillis()
            if (!ciclo.cierre(pid, tC, null, false) && g.tapped) toqueSinAbrir(tC) } } catch (e: Exception) { }
        if (g.kind == 1 && decided && g.engine.contains("v6:")) try {
            // V7: solo es REAL VERIFICADA si Olymp abrió la operación (cuenta regresiva) y el resultado salió del saldo.
            val verif = g.tapped && g.tapOpened == "si" && g.olymp == "olymp"
            // V8.5: solo cuenta como ejecutada la operación con apertura confirmada; solo esa gasta o repone la vida
            cicloIds.remove(g.id)?.let { pid -> val gn = if (g.res == 1) true else if (g.res == 0) false else null
                val tC = System.currentTimeMillis(); val ejec = ciclo.cierre(pid, tC, gn, verif); if (ejec && verif && gn != null) vida.registrarReal(tC, gn, v6Payout)
                if (ejec) toquesSinApertura = 0 else if (g.tapped) toqueSinAbrir(tC)
                if (verif && gn != null) { gestor.registrar(tC, gn, v6Payout); auditor.cerrar(tC, gn, cerebro.ultAtr) }   // V8.6.1: Olymp abrió y el saldo dio el resultado: cuenta para la sesión
                libreta.cerrar(pid, tC, if (verif) gn else null)
                if (verif && gn != null) try { val dRe = ciclo.reg(pid)?.dir ?: 0
                    decisor.resultadoReal(pid, tC, dRe, gn, v6Payout)?.let { msg -> EventosSesion.anotar(applicationContext, tC, "leccion", 0L, msg) }
                    Prefs.setString(applicationContext, "leccionEstado", decisor.leccionJson().toString()) } catch (e: Exception) { }
                if (verif && gn != null) compuerta.flexResultado(pid, gn)?.let { msg -> try { EventosSesion.anotar(applicationContext, tC, "techo_flexible", 0L, msg) } catch (e: Exception) { } }
                if (verif && gn != null) try { Prefs.setString(applicationContext, "techoFlexEstado", compuerta.flexToJson().toString()) } catch (e: Exception) { } }
            val dec7 = v7Dict[g.id]
            if (dec7 != null) {
                val gano = if (g.res == 1) true else if (g.res == 0) false else null
                if (g.tapped && g.tapOpened == "si") v6?.resultadoReal(g.id, System.currentTimeMillis(), gano, verif, if (!g.olympEntry.isNaN()) g.olympEntry else g.entryUsed, v6Payout, 1.0)
                if (verif && gano != null) try { piloto.registrarReal(dec7.vela, if (g.tradeExpiry > 0) g.tradeExpiry else dec7.vencS, gano)
                    Prefs.setString(this, "pilotoV711", piloto.toJson().toString()) } catch (e: Exception) { }
                else if (gano != null) v6?.aprenderSesion(dec7, gano)   // señal sin toque confirmado (manual): la sesión aprende con el precio
            }
            v7Dict.remove(g.id)
        } catch (e: Exception) { }
        if (g.kind == 1 && decided && g.armName.isNotEmpty() && g.regimeE != null)
            dictStats.learn(StrategyBandit.ARMS.indexOf(g.armName), g.regimeE!!, (g.res == 1) != g.flipped)
        // V2.8: si no hubo dictamen en los últimos 45 s, Ritmo toma el último resultado de lectura (muestras cada 15 s),
        // para no quedarse sin señal cuando la app no está operando.
        if (g.kind == 0 && decided && g.t >= vaivenUntil - vaivenMs() && g.t < vaivenUntil) { vaivenGhostN++; if (g.res == 1) vaivenGhostW++ }
        if (g.kind == 0 && decided && g.dir != 0) {
            val lr = lastDictRes
            if (lr == null || System.currentTimeMillis() - lr.t > 45_000L)
                lastDictRes = LastRes(System.currentTimeMillis(), g.dir, g.res == 1, if (g.asset.isNotEmpty()) g.asset else assetKey)
        }
        if (g.kind == 1 && decided) {
            lastDictRes = LastRes(System.currentTimeMillis(), g.dir, g.res == 1, if (g.asset.isNotEmpty()) g.asset else assetKey)
            val win = g.res == 1
            if (!g.learn && !g.flipped) probBand.learn(g.prob, win)
            val hr = java.util.Calendar.getInstance().apply { timeInMillis = g.t }.get(java.util.Calendar.HOUR_OF_DAY)
            assetStats.learn(if (g.asset.isNotEmpty()) g.asset else assetKey, StrategyBandit.slotOf(hr), win)
        }
        // V2.1: los dictámenes (operados o no) enseñan al selector con más peso: son las condiciones reales de operar.
        if (g.kind == 1 && decided && g.armName.isNotEmpty() && g.regimeE != null) {
            val ai = StrategyBandit.ARMS.indexOf(g.armName)
            // V2.9: en una volteada, la estrategia proponía lo contrario: aprende con el resultado invertido.
            if (ai >= 0) repeat(3) { bandit.learn((g.horizonMs / 1000).toInt(), ai, g.regimeE!!, (g.res == 1) != g.flipped) }
        }
        // H1b: una fantasma cuyo minuto coincidió con una operación real abierta tiene el precio contaminado.
        g.contaminated = cleanLabels && !g.tapped && overlapsTrade(g)
        // Una operación real sin resultado de Olymp solo tiene la etiqueta provisional del precio leído.
        val provisional = cleanLabels && g.tapped && g.olymp != "olymp"
        // H1: solo se aprende de resultados obtenidos con la duración de vela confirmada.
        // v9.28: solo se aprende de resultados a 60 s (lo calibrado); las de 30 s se miden aparte.
        val h60 = g.horizonMs >= GhostTracker.HORIZON_MS
        val champLearn = decided && g.durOk && g.assetOk && !g.contaminated && !provisional && h60
        // Candidato: misma política de etiquetas fiables (siempre exige el saldo de Olymp en operaciones reales).
        val candLearn = champLearn && (!g.tapped || g.olymp == "olymp")
        g.learnTag = when {
            !decided -> "no:sin_resultado_definido"
            !g.durOk -> "no:duracion_no_validada"
            !g.assetOk -> "no:activo_no_identificado"
            !h60 -> "no:vencimiento_${g.horizonMs / 1000}s"
            g.contaminated -> "no:operacion_real_abierta"
            provisional -> "no:sin_saldo_olymp"
            !candLearn -> "campeon_si:candidato_no(sin_saldo)"
            else -> "si"
        }
        // V4.2 · ESCUDO, técnicas y coincidencia app–Olymp.
        if (g.kind == 1 && g.shieldBlock && !g.tapped && (g.res == 0 || g.res == 1)) shield.onShadow(g.res == 1, System.currentTimeMillis())
        if (g.kind == 1 && g.tapped && (g.res == 0 || g.res == 1)) {
            val po = (if (g.tradePayout > 0) g.tradePayout.toDouble() else payout) / 100.0
            shield.onReal(g.res == 1, if (g.res == 1) po else -1.0, System.currentTimeMillis())
            if (g.olymp == "olymp") {
                if (g.rebote) rebote.real(g.res == 1)
                voteEng.learnReal(g.votes, if (g.res == 1) g.dir else -g.dir)   // V5.1: los votos aprenden del resultado real
                val vs = if (velaNow > 0) velaNow else velaSecNow; val ai = StrategyBandit.ARMS.indexOf(g.armName)
                val w0 = candleStats.wins(vs, ai); val n0 = candleStats.count(vs, ai)
                val wasB = candleStats.boosted(vs).getOrElse(ai) { false }; val wasW = candleStats.weak(vs).getOrElse(ai) { false }
                candleStats.learn(vs, ai, g.res == 1)
                try {
                    val nx = (0 until StrategyBandit.N).filter { candleStats.count(vs, it) >= CandleStats.MIN_N }.maxByOrNull { candleStats.adj(vs, it) }
                    val rs = rebote.stat(0)
                    val inp = Lessons.Input(g.res == 1, g.dir, if (ai >= 0) g.armName else g.engine, vs, if (g.tradeExpiry > 0) g.tradeExpiry else if (g.expirySeen > 0) g.expirySeen else (g.horizonMs / 1000).toInt(), g.note,
                        w0, n0, candleStats.wins(vs, ai), candleStats.count(vs, ai), candleStats.adj(vs, ai),
                        wasB, candleStats.boosted(vs).getOrElse(ai) { false }, wasW, candleStats.weak(vs).getOrElse(ai) { false },
                        if (g.rebote) rs.first * rs.second else 0.0, if (g.rebote) rs.second else 0.0, Lessons.tecLine(g.tec, g.dir, g.res == 1),
                        if (nx != null) StrategyBandit.ARMS[nx] else "", if (nx != null) candleStats.adj(vs, nx) else 0.5, "")
                    val ls = if (g.engine.contains("v6:")) v6Leccion(g, inp) else Lessons.build(inp)
                    lessons.addLast(ls); while (lessons.size > 5) lessons.removeFirst()
                    val f = java.io.File(filesDir, Lessons.FILE)
                    if (!f.exists()) f.writeText(Lessons.HEADER + "\n")
                    f.appendText(Lessons.csvLine(System.currentTimeMillis(), inp, ls) + "\n")
                } catch (e: Exception) { }
                tecStats.learn(g.tec, g.dir, g.res == 1)
                if (g.exit > 0 && g.entryUsed > 0 && g.exit != g.entryUsed) {
                    agreeC = agreeC * 0.98 + (if (((g.exit - g.entryUsed) * g.dir > 0) == (g.res == 1)) 1.0 else 0.0); agreeN = agreeN * 0.98 + 1.0
                }
            }
        }
        if (g.kind == 1 && g.tapped && (g.res == 0 || g.res == 1)) {
            val nowG = System.currentTimeMillis()
            if (waitAfterOn()) resultWaitUntil = nowG + Prefs.get(this, "esperaResultadoSeg").toLong().coerceIn(1L, 120L) * 1000L
            val pz = Prefs.get(this, "rachaPausaSeg").toLong().coerceIn(30L, 900L) * 1000L
            val pz2 = if (guardOn() && Prefs.getBool(this, "pausaDosSeguidas", true)) Prefs.get(this, "pausaDosSeg").toLong().coerceIn(30L, 900L) * 1000L else 0L
            if (guard.onResult(g.res == 1, g.flipped, nowG, if (guardOn() && !gestorOn()) pz else 0L, if (gestorOn()) 0L else pz2) && guardOn() && !gestorOn()) {
                overlayWarn = "⏸ 2 pérdidas seguidas: espero ${(guard.pauseUntil - nowG) / 1000} s leyendo y vuelvo a empezar"
                overlayWarnUntil = guard.pauseUntil
            }
        }
        if (g.kind == 1 && g.tapped && (g.res == 0 || g.res == 1) && activeMode()) {
            if (g.res == 1) activeLossRun = 0 else if (++activeLossRun >= 4) {
                activeLossRun = 0
                activePauseUntil = System.currentTimeMillis() + 300_000L
                activeLastT = activePauseUntil
                overlayWarn = "⏸ 4 pérdidas seguidas: 5 min de lectura en sombra y retomo solo"
                overlayWarnUntil = activePauseUntil
            }
        }
        if (g.kind == 1 && g.tapped && g.olymp == "olymp" && (g.res == 0 || g.res == 1)) {
            if (cusum.add(g.res == 1)) cusumAlertUntil = System.currentTimeMillis() + 30 * 60_000L
            g.cusum = cusum.value
            // v9.9: rachas con operaciones reales verificadas del mismo contexto (activo · vela · vencimiento).
            rean.winsToArm = Prefs.get(this, "reanalysisWins").roundToInt().coerceIn(0, 20)
            val ctx = "${g.asset}|${g.vela}|${if (g.tradeExpiry > 0) g.tradeExpiry else Prefs.get(this, "expirySec").roundToInt()}"
            val broke = rean.onVerified(g.res == 1, ctx, g.atr, System.currentTimeMillis())
            if (broke) {
                reanFreshMs = 0L
                reanLastFrameT = 0L
                reanMsgUntil = System.currentTimeMillis() + 15_000L
                logReanalysis("INICIO", rean.lastExplanation)
            }
            if (g.zoneRole.isNotEmpty()) zoneRule.onResult(g.zoneRole, g.zoneEp, g.res == 1, broke)
        } else if (g.kind == 1 && g.tapped && g.zoneRole.isNotEmpty()) {
            zoneRule.onUnverified(g.zoneRole, g.zoneEp)
        }
        // v9.9: memoria de patrones. Se guarda siempre (también perdedores, bloqueados y no verificados);
        // solo los resultados limpios entran en las búsquedas.
        // v9.10: sin activo identificado (clave provisional "precio N") el patrón no se guarda.
        // v9.11: lo observado se guarda en vivo cada 5 s; aquí solo las operaciones tocadas (real o demo, aparte).
        if (g.tapped && g.asset.isNotEmpty() && !g.asset.startsWith("precio ")) g.fp?.let { v ->
            val labelOk = decided && g.durOk && g.assetOk && !g.contaminated && !provisional
            var mv = g.exit - g.entryUsed
            if (g.olymp == "olymp" && decided && (mv * g.dir > 0) != (g.res == 1)) mv = g.dir * (if (g.res == 1) 1.0 else -1.0)
            val up = if (labelOk && mv != 0.0) (if (mv > 0) 1 else 0) else null
            val src = if (g.olymp == "olymp") "olymp" else "precio"
            PatternMemory.store(filesDir, g.patternId, g.t, g.asset, g.vela, g.dir, up, src, g.learnTag, v, g.account)
        }
        // v9.12: diagnóstico de pérdidas reales verificadas (rebote/agotamiento, reacción del mercado o ruido).
        if (g.kind == 1 && g.tapped && g.olymp == "olymp" && g.res == 0) {
            g.lossDiag = Rules.lossDiagnosis(g.res, g.dir, g.entryUsed, g.exit, g.atr, g.zone)
            val k = g.lossDiag.substringBefore("(")
            lossDiags[k] = (lossDiags[k] ?: 0) + 1
        }
        // v9.18: aciertos de la sesión por motor (para la tarjeta) y efecto de los niveles en las operaciones reales.
        if (g.kind == 1 && g.tapped && g.olymp == "olymp" && (g.res == 0 || g.res == 1)) {
            val win = g.res == 1
            if (g.engine.contains("momentum")) { sessMomN++; if (win) sessMomW++ } else { sessMotN++; if (win) sessMotW++ }
            val po = if (g.payout.isNaN()) payout else g.payout
            // v9.28: el resultado de la sesión sale del saldo de Olymp (actual − inicio); si aún no se puede medir, se suman resultados.
            // v9.30: el saldo leído solo se usa si cuadra con los resultados verificados (±0,6 montos). El 30-oct una mala
            // lectura del monto dio "+9,16 u" con 4 operaciones y "−3,67 u" con 3 pérdidas, y frenó sin razón.
            val oneRes = if (win) po / 100.0 else -1.0
            sessCounted += oneRes
            book.onTrade((if (g.learn) "🧪" else "") + g.armName.ifEmpty { "votos" }, g.regime, win, po / 100.0)
            val balRaw = balSession.units()
            val balUnits = balRaw?.takeIf { abs(it - sessCounted) <= 0.6 }
            if (balRaw != null && balUnits == null) balMismatch++
            sessUnits = balUnits ?: sessCounted
            recordHour(win)
            // v9.25: perder con un movimiento brusco de por medio → 10 min de espera.
            if (!win && Prefs.getBool(this, "pausaBrusco", true)) {
                val mvAtr = if (g.atr > 0 && g.exit > 0 && g.entryUsed > 0) abs(g.exit - g.entryUsed) / g.atr else 0.0
                if (shock.onLoss(System.currentTimeMillis(), if (g.tapT > 0) g.tapT else g.t, mvAtr))
                    logBlock(BlockManager.Event("pausa_brusco", String.format(Locale.US, "Perdí con salto de %.1f ATR de por medio (la operación se movió %.1f ATR) → espero 10 min y sigo aprendiendo", shock.lossShockAtr, mvAtr)))
            }
            val goalPl = balSession.unitsSinceLastResult()?.takeIf { abs(it - oneRes) <= 0.35 }?.let { it * Prefs.get(this, "montoOperacion").toDouble() }
            goal.onResult(win, po / 100.0, System.currentTimeMillis(), goalCfg(), goalPl)?.let { logBlock(BlockManager.Event(it.kind, it.text)) }
            Prefs.setString(this, "metaEstado", goal.save())
            if (Prefs.getBool(this, "ciclos", true))
                cycle.onResult(win, System.currentTimeMillis(), Prefs.get(this, "cicloOperaciones").toInt(),
                    (Prefs.get(this, "cicloPausaMin") * 60_000).toLong())?.let { logBlock(BlockManager.Event(it.kind, it.text)) }
            // v9.26: freno de sesión en pesos (por defecto 150.000), convertido a montos para el control de pausas.
            val slPesos = Prefs.get(this, "frenoSesionPesos").toDouble()
            val amt = Prefs.get(this, "montoOperacion").toDouble()
            val stopUnits = if (slPesos > 0 && amt > 0) slPesos / amt else Prefs.get(this, "frenoSesion").toDouble()
            pause.onResult(win, po / 100.0, System.currentTimeMillis(), Prefs.getBool(this, "pausaInteligente", true),
                Prefs.getBool(this, "protegerGanancia", true), stopUnits, balUnits)?.let { logBlock(BlockManager.Event(it.kind, it.text)) }
            if (g.lvRel.isNotEmpty()) levels.recordTrade(filesDir, LevelTracker.Rel(g.lvKind, g.lvTouches, g.lvDist, g.lvRel), win, System.currentTimeMillis())
        }
        // v9.17: cambio bloque: cada resultado real verificado cuenta para el bloque.
        if (g.kind == 1 && g.tapped && g.olymp == "olymp" && (g.res == 0 || g.res == 1) && Prefs.getBool(this, "cambioBloque", true)) {
            val evB = blocks.onResult(g.res == 1, g.lossDiag, System.currentTimeMillis())
            saveBlocks()
            evB?.let { ev ->
                logBlock(ev)
                if (ev.kind == "bloque_fallido" || ev.kind == "reinicio") {
                    // Reinicio de la lectura reciente, conservando lo aprendido (pesos, patrones, historial).
                    shorts.clear()
                    volHist.clear()
                    Learner.refresh()
                }
            }
        }
        History.append(this, g, if (g.payout.isNaN()) payout else g.payout, if (g.asset.isNotEmpty()) g.asset else assetKey, if (g.vela > 0) g.vela else velaNow)
        // V7.17: cada resultado conocido (fantasma o real) alimenta el marcador por dirección de la brújula
        if (g.res == 0 || g.res == 1) try { v6?.brujula?.registrar(g.t, g.dir, g.res == 1) } catch (e: Exception) { }
        // V7.20: las operaciones reales enseñan a la personalidad con doble peso
        if (g.kind == 1 && (g.res == 0 || g.res == 1)) try { v6?.brujula?.pers?.registrarReal(g.t, g.dir, g.res == 1) } catch (e: Exception) { }
        if (g.kind == 1 && g.tapped) {
            if (g.res == 0) realLossStreak++ else if (g.res == 1) realLossStreak = 0
            val mins = Prefs.get(this, "refreshMin").toDouble()
            // Pérdida grande: el precio fue ≥ K ATR en contra (golpe fuerte) → refresco inmediato.
            val bigK = Prefs.get(this, "bigLossAtr").toDouble()
            val bigLoss = Rules.bigLoss(g.res, g.dir, g.entryUsed, g.exit, g.atr, bigK)
            if (Rules.shouldRefresh(realLossStreak, bigLoss, mins)) {
                // Refresco: deja de operar en real unos minutos, borra la lectura reciente del mercado
                // (fantasmas cortas, volatilidad, sesgo) y la vuelve a construir con datos frescos.
                refreshUntil = System.currentTimeMillis() + (mins * 60_000).toLong()
                realLossStreak = 0
                shorts.clear()
                volHist.clear()
                Learner.refresh()
            }
        }
        // v9.8: guardia CUSUM con resultados limpios (sin operación abierta, duración y activo válidos, no reales sin saldo).
        if (decided && champLearn && !g.tapped) {
            if (guardCusum.add(g.res == 1)) guardUntil = System.currentTimeMillis() + 5 * 60_000L
        }
        if (decided) {
            var move = g.exit - g.entryUsed
            // Si Olymp dio un resultado distinto al precio leído, se aprende con el de Olymp.
            if (g.olymp == "olymp" && (move * g.dir > 0) != (g.res == 1)) {
                move = g.dir * (if (g.res == 1) 1.0 else -1.0) * maxOf(abs(move), 0.5 * g.atr)
            }
            if (champLearn) Learner.learn(this, g.pPriorUp, g.xs, move, g.atr)
            if (g.kind == 1 && champLearn) Learner.onVerdict(g.res == 1, move, g.atr)
            if (candLearn && move != 0.0) {
                val sm = shadowFor(learnKey)
                sm.learn(g.pPriorUp, g.xs, move > 0)
                saveShadow(learnKey, sm)
            }
        }
        if (g.kind == 1 && !g.shortBlock && !g.refresh && !g.durBlock && !g.assetBlock && !g.expiryBlock && !g.reanBlock && !g.zoneBlock && !g.shieldBlock) {
            val k = Prefs.get(this, "confirmK").roundToInt().coerceIn(0, 3)
            if (g.confirm) {
                if (g.res == 1) confirmLeft = max(0, confirmLeft - 1)
                else if (g.res == 0) confirmLeft = confirmTarget
            } else if (g.res == 0 && k > 0) {
                confirmTarget = k
                confirmLeft = k
            }
        }
    }

    /** ¿El minuto de esta fantasma se cruzó con una operación real abierta (distinta de ella misma)? */
    private fun overlapsTrade(g: Ghost): Boolean {
        val start = g.t
        val end = g.t + GhostTracker.HORIZON_MS + 1_200L
        return tradeWins.any { it.third != g.id && it.first < end && it.second > start }
    }

    private fun tradeOpenAt(t: Long): Boolean = tradeWins.any { t >= it.first && t <= it.second }

    /** v9.17: registro de bloques (bloques.csv, solo se agrega) y aviso en la burbuja. */
    private fun logBlock(ev: BlockManager.Event) {
        blockMsg = ev.text
        blockMsgUntil = System.currentTimeMillis() + 30_000L
        try {
            val f = java.io.File(filesDir, "bloques.csv")
            if (!f.exists()) f.writeText("epoch_ms,fecha_hora,sesion,evento,bloque,modo,estrategia,detalle\n")
            val ts = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date())
            f.appendText(listOf(System.currentTimeMillis().toString(), ts, sessionId, ev.kind, blocks.blockNo.toString(),
                blocks.mode.label, blocks.strategy, ev.text.replace(",", ";")).joinToString(",") + "\n")
        } catch (e: Exception) {
        }
    }

    /** v9.9: registro de auditoría del reanálisis (reanalisis.csv, solo se agrega). */
    private fun logReanalysis(event: String, why: String) {
        try {
            val f = java.io.File(filesDir, "reanalisis.csv")
            if (!f.exists()) f.writeText("epoch_ms,fecha_hora,sesion,evento,activaciones,racha_ganadora_max,detalle\n")
            val ts = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date())
            f.appendText(listOf(System.currentTimeMillis().toString(), ts, sessionId, event, rean.activations.toString(),
                rean.maxWinStreak.toString(), why.replace(",", ";")).joinToString(",") + "\n")
        } catch (e: Exception) {
        }
    }

    /** v9.5: datos de trazabilidad de cada fantasma (solo registro). */
    private fun stamp(g: Ghost, ds: DurStatus, res: SignalResult, frameT: Long) {
        g.id = ++predSeq
        g.vela = ds.active
        g.durState = ds.state.short
        // Con la protección desactivada en Ajustes vuelve el comportamiento de la v9.4 (opera y aprende igual).
        g.durOk = ds.ok || !durGate
        g.frameT = frameT
        g.decT = System.currentTimeMillis()
        g.pUpChamp = if (res.dir > 0) res.pEst else 1 - res.pEst
        g.pUpCand = if (learnKey.isNotEmpty() && res.xs.isNotEmpty()) shadowFor(learnKey).predictUp(res.pPriorUp, res.xs) else Double.NaN
        g.assetOcr = topTextLast
        val ast = assetStatus
        g.asset = ast?.name ?: assetKey
        g.assetState = ast?.state?.short ?: ""
        g.assetOk = !assetGate || (ast != null && (ast.state == DataState.CONFIRMADO || ast.state == DataState.ESTIMADO || ast.state == DataState.MANUAL))
        val ps = payoutStatus
        g.payout = ps?.value ?: Double.NaN
        g.payoutState = ps?.state?.short ?: ""
        g.overlay = lastOverlay
        // Capa de decisión informativa (no cambia qué se opera en la v9.6).
        g.pCal = Calibrator.pUp(g.pUpChamp).let { if (g.dir > 0) it else 1 - it }
        g.momSignal = lastMom.dir
        g.rsi = res.rsi
        g.stochK = res.stochK
        g.bbPos = res.bbPos
        g.account = accountSeen
        g.evCal = Calibrator.ev(g.pCal, if (g.payout.isNaN()) 85.0 else g.payout)
        g.decClass = when {
            !g.durOk || !g.assetOk || res.state == "block" -> "D"
            ps == null || ps.state == DataState.DESCONOCIDO -> "C"
            g.evCal > 0.0 -> "A"
            else -> "B"
        }
        lastDecClass = g.decClass
        lastPCal = g.pCal
        lastEvCal = g.evCal
        // v9.9: huella técnica y escenarios parecidos (informativo, no decide).
        g.fp = PatternMemory.fingerprint(res.xs, lastCandles, res.atrPx, res.volRatio, res.projPx)
        g.patternId = "$sessionId-p${g.id}"
        val fp = g.fp
        if (fp != null && g.asset.isNotEmpty()) {
            val m = PatternMemory.search(fp, g.asset, g.vela, g.t)
            lastMatch = m
            if (m != null) {
                g.pPat = if (g.dir > 0) m.pUp else 1 - m.pUp
                g.nPat = m.n
                g.simPat = m.meanSim
            }
        }
        g.reanState = if (rean.suspended) "REANALIZANDO" else rean.lastResult
        g.winStreakAt = rean.winStreak
    }

    private fun shadowName(key: String): String {
        val clean = key.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(40)
        return "cand_" + clean
    }

    /** Candidato para la clave: se carga del teléfono o, si es nuevo, arranca con los pesos actuales del campeón. */
    private fun shadowFor(key: String): ShadowModel {
        shadows[key]?.let { return it }
        val sm = ShadowModel()
        val sp = getSharedPreferences(shadowName(key), MODE_PRIVATE)
        if (sp.contains("n")) {
            val ws = DoubleArray(Learner.N_FEATURES) { sp.getFloat("w$it", 0f).toDouble() }
            sm.initFrom(ws, sp.getInt("n", 0))
        } else {
            sm.initFrom(Learner.weights(), 0)
        }
        shadows[key] = sm
        return sm
    }

    private fun migrateShadow(from: String, to: String) {
        val src = getSharedPreferences(shadowName(from), MODE_PRIVATE)
        val dst = getSharedPreferences(shadowName(to), MODE_PRIVATE)
        if (dst.contains("n") || !src.contains("n")) return
        val e = dst.edit()
        for (i in 0 until Learner.N_FEATURES) e.putFloat("w$i", src.getFloat("w$i", 0f))
        e.putInt("n", src.getInt("n", 0))
        e.putString("version", src.getString("version", ShadowModel.VERSION))
        e.putString("migrado_de", from)
        e.commit()
        shadows.remove(to)
    }

    private fun saveShadow(key: String, sm: ShadowModel) {
        if (key.isEmpty()) return
        val e = getSharedPreferences(shadowName(key), MODE_PRIVATE).edit()
        for (i in 0 until sm.nFeatures) e.putFloat("w$i", sm.w[i].toFloat())
        e.putInt("n", sm.n)
        e.putString("version", ShadowModel.VERSION)
        e.apply()
    }

    private fun toScreen(r: Rect, w: Int, h: Int): Rect = Rect(
        (r.left.toLong() * realW / w).toInt(),
        (r.top.toLong() * realH / h).toInt(),
        (r.right.toLong() * realW / w).toInt(),
        (r.bottom.toLong() * realH / h).toInt()
    )

    private fun clock(): String = java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(java.util.Date())

    /** Toca Arriba o Abajo en Olymp Trade. Se ejecuta en el hilo principal. */
    private fun doTap(up: Boolean): Boolean {
        val label = if (up) "ARRIBA" else "ABAJO"
        if (pause.paused(System.currentTimeMillis())) { tapInfo = "No toqué $label: pausa de seguridad"; return false }
        // V7 · interruptor de emergencia y modo: punto único por donde pasa todo toque (ningún modelo lo puede saltar).
        if (emergencia()) { tapInfo = "No toqué $label: interruptor de emergencia activado"; return false }
        if (v6On()) v7BloqueoModo()?.let { tapInfo = "No toqué $label: $it"; return false }
        val svc = TapService.instance
        if (svc == null) {
            tapInfo = "No toqué $label: falta activar el permiso de accesibilidad"
            return false
        }
        val pkg = svc.foregroundPackage()
        if (pkg != null && !pkg.lowercase(Locale.US).contains("olymp")) {
            tapInfo = "No toqué $label: Olymp Trade no estaba en pantalla ($pkg)"
            return false
        }
        // v9.7: la posición leída por imagen solo sirve si es reciente (< 6 s): con la tarjeta de la operación anterior
        // en pantalla, un botón viejo puede caer sobre otro control (por ejemplo el selector de tiempo).
        val ocrFresh = System.currentTimeMillis() - ocrBtnT < 6_000L
        // V2.5: si ni la accesibilidad ni la lectura reciente lo ven, se usa el punto donde Olymp SÍ abrió una operación antes.
        var fromMemory = false
        val r = svc.findButton(up, realH) ?: (if (ocrFresh) (if (up) ocrUp else ocrDown) else null) ?: goodRect(up)?.also { fromMemory = true }
        if (r == null) {
            tapInfo = "No toqué $label: no encontré el botón en pantalla"
            return false
        }
        val x = r.exactCenterX()
        val y = r.exactCenterY()
        // VOTOS V1.1: si otra app (Señales 60s) tiene su ventana flotante encima, Android no deja pasar el toque.
        svc.blockingOverlay(x, y)?.let { pk ->
            tapInfo = "⚠ No toqué $label: la app $pk tiene su ventana flotante encima de Olymp. Detén la otra app (botón Detener) y vuelve a intentar"
            overlayWarn = "⚠ Otra app de señales está encendida encima de Olymp: detenla para que los toques lleguen"
            overlayWarnUntil = System.currentTimeMillis() + 60_000L
            return false
        }
        val tapDesc = String.format(Locale.US, "%s en %.0f,%.0f (%s)", label, x, y, if (fromMemory) "punto recordado" else svc.lastFind)
        overlay?.setPassThrough(true); tarjeta?.ocultarParaToque(); capa?.ocultarParaToque()
        main.postDelayed({
            val sentT = System.currentTimeMillis()
            svc.tap(x, y) { ok ->
                val doneT = System.currentTimeMillis()
                main.post {
                    tapInfo = (if (ok) "Toqué $label ✓ " else "Falló el toque en $label ") + clock()
                    if (!ok) releaseVerdict("Android rechazó el toque en $label")
                    if (ok) {
                        vibrate(up)
                        // Olymp Trade abre la operación un instante después del toque:
                        // la entrada y el vencimiento se alinean a ese momento.
                        val tt = System.currentTimeMillis() + 300L
                        bg?.post {
                            val g = ghosts.activeVerdict()
                            if (g != null) {
                                g.tapped = true
                                if (g.zoneRole.isNotEmpty()) zoneRule.onTapped(g.zoneRole, g.dir, g.zoneEp)
                                blocks.onTapped(tt)
                                saveBlocks()
                                g.tapT = tt
                                g.tapSentT = sentT
                                g.tapDoneT = doneT
                                try {
                                    val ep = lastGoodPrice?.takeIf { it > 0 } ?: g.entry
                                    tester.startTrade(g.id, tt, g.dir, ep, g.horizonMs, if (g.atr > 0) g.atr else lastAtrPrice,
                                        if (g.armName.isNotEmpty()) g.armName else g.engine, true)
                                } catch (e: Exception) { }
                                // Operación abierta desde el envío del toque hasta 4 s después del vencimiento.
                                tradeWins.addLast(Triple(sentT - 500L, tt + g.horizonMs + 4_000L, g.id))
                                lastTapT = tt
                                while (tradeWins.size > 30) tradeWins.removeFirst()
                                g.balBefore = balHist.lastOrNull { it.first <= tt - 300L }?.second ?: Double.NaN
                                // v9.28: monto descontado al abrir (saldo antes − saldo 2,5 s después) → unidades de la sesión.
                                bg?.postDelayed({
                                    val b = balHist.lastOrNull()?.second
                                    if (b != null && !g.balBefore.isNaN() && g.balBefore - b > 0) { g.stake = g.balBefore - b; balSession.onStake(g.stake) }
                                }, 2_500L)
                                // v9.5: 1,5 s después, leer los textos de Olymp por accesibilidad para buscar el precio de entrada.
                                // v9.6: en el hilo de accesibilidad (no congela la burbuja) y dos veces (1,5 s y 8 s):
                                // si el número es el mismo en las dos, es el precio de entrada; si cambia, es el precio vivo.
                                a11yHandler?.postDelayed({
                                    val tLect = System.currentTimeMillis()
                                    val texts = try { TapService.instance?.visibleNumberTexts() ?: emptyList() } catch (e: Exception) { emptyList() }
                                    val c1raw = Rules.entryCandidate(texts, g.entry) ?: Double.NaN
                                    // V8.5: el precio de entrada que Olymp muestra debe estar cerca del precio visto; si no, es una lectura errónea (escala, salto)
                                    val c1 = if (ValidadorLectura.entradaCreible(c1raw, g.entry, g.atr)) c1raw else {
                                        try { EventosSesion.anotar(applicationContext, System.currentTimeMillis(), "ocr_entrada_descartada", 0L, "Olymp leyó $c1raw y el precio visto era ${g.entry} (más de 8 ATR): lectura descartada") } catch (e: Exception) { }
                                        Double.NaN }
                                    val tp = Rules.tradePayout(texts)
                                    val te = Rules.tradeExpiryFromDump(texts)
                                    bg?.post {
                                        g.olympTxt = texts.joinToString(" | ").replace(",", ";").replace("\n", " ").take(400)
                                        g.tapDesc = tapDesc
                                        // VOTOS V1.1: ¿Olymp abrió la operación? (aparece la cuenta regresiva 00:xx)
                                        val opened = texts.any { Regex("^0[0-5]:[0-5]\\d$").matches(it.trim()) }
                                        g.tapOpened = if (opened) "si" else "no"
                                        try { cicloIds[g.id]?.let { pid -> if (opened) ciclo.apertura(pid, System.currentTimeMillis()) else { ciclo.fallida(pid, System.currentTimeMillis(), "Olymp no abrió la operación"); cicloIds.remove(g.id) } } } catch (e: Exception) { }
                                        // V7: la operación cuenta como ejecutada solo cuando Olymp la abrió (no basta el toque).
                                        v7Dict[g.id]?.let { d -> if (opened) v6?.entradaConfirmada(g.id, g.tapT, d, if (!c1.isNaN()) c1 else g.entry) else { v7Dict.remove(g.id); lat.add("toque sin abrir", 1) } }
                                        if (opened) lat.add("toque→abierta", System.currentTimeMillis() - g.tapSentT)
                                        if (opened) { rememberGood(up, x, y); tapFailN = 0 }
                                        if (!opened && g.res == -1) {
                                            // V2.5: Olymp no abrió: no es una operación real; se libera el turno al instante.
                                            g.tapped = false; g.released = true
                                            tradeWins.removeAll { it.third == g.id }
                                            tapFailN++; retryAfterT = System.currentTimeMillis() + minOf(60_000L, 3_000L shl minOf(4, tapFailN - 1))
                                        }
                                        if (!opened) {
                                            tapInfo = "⚠ Toqué $label pero Olymp no abrió la operación (" + tapDesc + "). Revisa que no haya otra app flotante encima ni un menú abierto en Olymp"
                                            overlayWarn = "⚠ El toque no abrió la operación en Olymp: revisa que no haya otra app de señales encendida ni un menú abierto"
                                            overlayWarnUntil = System.currentTimeMillis() + 60_000L
                                        }
                                        g.olympEntry = c1
                                        // V7.9 · ALINEAR CON OLYMP: la cuenta regresiva y el precio de entrada salen de la pantalla de
                                        // Olymp (antes: reloj desde el toque y precio leído por OCR → 4–5 s y hasta 0,6 de precio de desfase).
                                        if (opened) try { alinearConOlymp(g, texts, tLect, c1) } catch (e: Exception) { }
                                        if (tp != null) {
                                            g.tradePayout = tp
                                            payoutState.onTrade(tp)
                                            Prefs.set(this@CaptureService, "lastTradePayout", tp.toFloat())
                                        }
                                        if (te != null) {
                                            g.tradeExpiry = te; expirySeen = te; expirySeenT = System.currentTimeMillis()
                                            // v9.28: si Olymp abrió la operación con otro vencimiento, se verifica con el de Olymp.
                                            if (te in 5..300 && g.res == -1) g.horizonMs = te * 1000L
                                        }
                                    }
                                }, 1_500L)
                                a11yHandler?.postDelayed({
                                    val texts = try { TapService.instance?.visibleNumberTexts() ?: emptyList() } catch (e: Exception) { emptyList() }
                                    val c2 = Rules.entryCandidate(texts, g.entry) ?: Double.NaN
                                    val tp = Rules.tradePayout(texts)
                                    bg?.post {
                                        g.olympEntry2 = c2
                                        // si la 1.ª lectura no encontró la entrada y la 2.ª sí, se corrige con la 2.ª
                                        if (g.olympEntry.isNaN() && !c2.isNaN()) try { tester.alinearOlymp(g.id, c2, null) } catch (e: Exception) { }
                                        if (g.tradePayout == 0 && tp != null) g.tradePayout = tp
                                        g.entryState = when {
                                            g.olympEntry.isNaN() && c2.isNaN() -> "no_encontrado"
                                            g.olympEntry.isNaN() || c2.isNaN() -> "una_lectura"
                                            g.olympEntry == c2 -> "verificado"
                                            else -> "cambia_no_es_entrada"
                                        }
                                    }
                                }, 8_000L)
                            }
                        }
                    }
                    main.postDelayed({ overlay?.setPassThrough(false) }, 400)
                }
            }
        }, 80)
        return true
    }

    /**
     * V2.5 · medidor de la burbuja: con el selector, el acierto medido de la estrategia elegida frente al mínimo de
     * Ajustes; sin selector, el puntaje de votos frente al umbral.
     */
    /** V5.2: lo que la app calcula en esta lectura, para el panel de cálculos en vivo. */
    private fun calcState(now: Long): CalcView.State {
        val ps = priceSrc.toList().takeLast(40)
        val last = ps.lastOrNull()?.takeIf { now - it.first < 3_000L }
        val a = lastAtrPrice
        val m60 = if (a > 0) tester.move(now, 60)?.div(a) else null
        val m30 = if (a > 0) tester.move(now, 30)?.div(a) else null
        val d = lastVote
        val names = VoteEngine.NAMES
        val contrib = DoubleArray(names.size) { i -> d?.let { if (i < it.votes.size) it.contribution(i) else 0.0 } ?: 0.0 }
        val umbral = Prefs.get(this, "umbralVotos").roundToInt().let { if (it in 50..90) it else 55 }
        val arms = StrategyBandit.ARMS
        val vs = velaSecNow
        val proj = tester.last
        val (tAcc, tN) = tester.acc(30)
        return CalcView.State(
            last?.second, last?.third == true, if (ps.isEmpty()) 0 else ps.count { it.third } * 100 / ps.size, scale?.decimals ?: 4,
            a, vs, (effHorizonMs() / 1000).toInt(), payoutRead ?: 0,
            m60, m30, reboteOn(), Prefs.get(this, "reboteMin").toDouble().coerceIn(0.2, 5.0), Prefs.get(this, "reboteMax").toDouble().coerceIn(1.0, 20.0),
            names, contrib, d?.dir ?: 0, d?.conf ?: 0.5, umbral / 100.0,
            arms, lastSignals ?: IntArray(arms.size), DoubleArray(arms.size) { if (vs > 0) candleStats.adj(vs, it) else 0.5 },
            DoubleArray(arms.size) { if (vs > 0) candleStats.count(vs, it) else 0.0 }, lastPick?.arm ?: -1,
            proj.firstOrNull { it.h == 30 }?.pUp, proj.firstOrNull { it.h == 60 }?.pUp, tAcc, tN)
    }

    private fun meterNow(): Pair<FloatArray?, String> {
        val p = lastPick
        if (banditOn() && p != null) {
            val minAcc = Prefs.get(this, "aciertoMinimo").toDouble().let { if (it in 50.0..80.0) it / 100.0 else 0.53 }
            return Pair(floatArrayOf(p.dir.toFloat(), p.stat.acc.toFloat(), minAcc.toFloat()),
                String.format(Locale.US, "%s %.0f %% · mín %.0f", if (p.dir > 0) "▲" else "▼", p.stat.acc * 100, minAcc * 100))
        }
        val d = lastVote ?: return Pair(null, "")
        val umbral = Prefs.get(this, "umbralVotos").roundToInt().let { if (it in 50..90) it else 55 }
        return Pair(floatArrayOf(d.dir.toFloat(), d.conf.toFloat(), umbral / 100f),
            "${if (d.dir > 0) "▲" else if (d.dir < 0) "▼" else "·"} ${d.score} · umbral $umbral")
    }

    /** V2.5: ¿hay botón ubicado para tocar en esta dirección? (accesibilidad, lectura reciente o punto que ya abrió). */
    private fun tapReady(up: Boolean): Boolean {
        if (TapService.instance == null) return false
        if ((if (up) a11yUp else a11yDown) != null) return true
        if (System.currentTimeMillis() - ocrBtnT < 6_000L && (if (up) ocrUp else ocrDown) != null) return true
        return goodRect(up) != null
    }

    /** V2.5: punto donde Olymp abrió una operación (misma pantalla), guardado entre sesiones. */
    private fun goodRect(up: Boolean): Rect? {
        val p = Prefs.getString(this, "btnBueno").split(",").mapNotNull { it.toFloatOrNull() }
        if (p.size != 6 || p[0].toInt() != realW || p[1].toInt() != realH) return null
        val x = if (up) p[2] else p[4]; val y = if (up) p[3] else p[5]
        if (x <= 0f || y <= 0f) return null
        val r = (12 * resources.displayMetrics.density).toInt()
        return Rect(x.toInt() - r, y.toInt() - r, x.toInt() + r, y.toInt() + r)
    }

    private fun rememberGood(up: Boolean, x: Float, y: Float) {
        val p = Prefs.getString(this, "btnBueno").split(",").mapNotNull { it.toFloatOrNull() }
            .takeIf { it.size == 6 && it[0].toInt() == realW && it[1].toInt() == realH }?.toMutableList()
            ?: mutableListOf(realW.toFloat(), realH.toFloat(), 0f, 0f, 0f, 0f)
        if (up) { p[2] = x; p[3] = y } else { p[4] = x; p[5] = y }
        Prefs.setString(this, "btnBueno", p.joinToString(",") { String.format(Locale.US, "%.1f", it) })
    }

    /**
     * V2.5: el dictamen no se pudo tocar → deja libre el turno al instante (no bloquea la siguiente entrada), queda
     * anotado el motivo y se sigue midiendo en sombra. Reintento con espera creciente (3, 6, 12… s, máx. 60 s).
     */
    private fun releaseVerdict(why: String) {
        bg?.post {
            val g = ghosts.activeVerdict() ?: return@post
            if (g.tapped) return@post
            g.released = true
            g.tapDesc = "NO TOCÓ: " + why.replace(",", " ").take(120)
            tapFailN++
            retryAfterT = System.currentTimeMillis() + minOf(60_000L, 3_000L shl minOf(4, tapFailN - 1))
            noTradeReasons.addLast(Pair(System.currentTimeMillis(), "no toqué: $why · turno liberado"))
        }
    }

    private fun pct(x: Double) = "${(x * 100).roundToInt()} %"

    private fun fmtExpiry(s: Int): String = if (s >= 60 && s % 60 == 0) "${s / 60} min" else "$s s"

    private fun ratio(p: Pair<Int, Int>): String =
        if (p.second == 0) "–" else "${p.first}/${p.second} (${pct(p.first.toDouble() / p.second)})"

    /** v9.23: valores de la meta desde Ajustes (todos editables). */
    private fun goalCfg() = GoalTracker.Cfg(
        Prefs.getBool(this, "modoMeta", false),
        Prefs.get(this, "montoOperacion").toDouble(),
        Prefs.get(this, "metaGanancia").toDouble(),
        Prefs.get(this, "metaPerdidaCiclo").toDouble(),
        (Prefs.get(this, "perdidaPausaMin") * 60_000).toLong(),
        (Prefs.get(this, "metaPausaMin") * 60_000).toLong(),
        Prefs.get(this, "perdidaTrasMeta").toDouble()
    )

    /** v9.21: acierto real por franja horaria (se guarda entre sesiones; solo informa). */
    private fun hourSlot(h: Int) = when (h) { in 0..5 -> "madrugada"; in 6..11 -> "mañana"; in 12..17 -> "tarde"; in 18..20 -> "18-21h"; else -> "21-24h" }

    private fun recordHour(win: Boolean) {
        try {
            val slot = hourSlot(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY))
            val m = parseHours()
            val a = m.getOrPut(slot) { IntArray(2) }
            a[0]++; if (win) a[1]++
            Prefs.setString(this, "horasAcierto", m.entries.joinToString(";") { "${it.key}:${it.value[1]}:${it.value[0]}" })
        } catch (e: Exception) { }
    }

    private fun parseHours(): LinkedHashMap<String, IntArray> {
        val m = LinkedHashMap<String, IntArray>()
        for (p in Prefs.getString(this, "horasAcierto").split(";")) {
            val c = p.split(":")
            if (c.size == 3) m[c[0]] = intArrayOf(c[2].toIntOrNull() ?: 0, c[1].toIntOrNull() ?: 0)
        }
        return m
    }

    /** v9.28: SIN FILTROS (interruptor del usuario). */
    private fun free() = Prefs.getBool(this, "sinFiltros", false) || votesOn()

    /** v9.28: vencimiento de las operaciones reales (Ajustes → "vencimiento"); 60 s si el valor no es válido. */
    private fun tradeHorizonMs(): Long {
        val s = Prefs.get(this, "expirySec").roundToInt()
        return if (s in 5..300) s * 1000L else GhostTracker.HORIZON_MS
    }

    /** V2.0: qué haría cada estrategia ahora (0 = no operaría). */
    private fun armSignals(now: Long, price: Double, res: SignalResult, vote: VoteEngine.Decision): IntArray {
        val zoneDir = vote.votes.getOrElse(1) { 0 }
        val rel = if (res.dir != 0) levels.relation(price, res.dir) else null
        val p30 = priceAt(now - 30_000L)
        val rapid = p30 != null && lastAtrPrice > 0 && abs(price - p30) > Prefs.get(this, "movRapidoAtr").toDouble().let { if (it > 0) it else 1.0 } * lastAtrPrice
        val filt = if (res.dir != 0 && zoneRule.zone != ZoneRule.Zone.NORMAL && rel != null && rel.touches >= 1 && rel.dist <= TOUCHED_MAX_ATR &&
            !(lastMom.dir != 0 && lastMom.dir != res.dir) && !rapid) res.dir else 0
        val m = tm.lastResult
        val mDir = if (m == null || m.k < TimeMachine.K / 2) 0 else if (m.pUp >= 0.58) 1 else if (m.pUp <= 0.42) -1 else 0
        val base = intArrayOf(
            if (vote.score >= 55) vote.dir else 0,
            if (vote.score >= 58) vote.dir else 0,
            zoneDir, filt, mDir
        )
        return base + intArrayOf(rachaSignal(now, base), ritmoSignal(now))
    }

    /**
     * V2.2 · RACHA FANTASMA: si una estrategia que quiere operar ahora acertó en sombra al menos 4 de sus últimas 5
     * (mismo activo y escenario, últimos 15 min), la Racha propone su dirección. Es una estrategia más: el selector la
     * mide y la elige solo si le está funcionando; si no, la aparta sola (deriva, franja o acierto bajo).
     */
    private fun rachaSignal(now: Long, base: IntArray): Int {
        val need = Prefs.get(this, "rachaAciertos").toInt().coerceIn(2, 10)
        val look = Prefs.get(this, "rachaMuestras").toInt().coerceIn(need, 15)
        var bestDir = 0; var bestW = -1
        synchronized(shadowRecent) {
            for (a in base.indices) {
                if (base[a] == 0) continue
                val r = shadowRecent.filter { it.arm == a && it.asset == assetKey && it.regime == regimeNow && now - it.t <= 900_000L }.takeLast(look)
                if (r.size < need) continue
                val w = r.count { it.win }
                if (w >= need && w > bestW) { bestW = w; bestDir = base[a] }
            }
        }
        return bestDir
    }

    /**
     * V2.6 · RITMO: en las operaciones reales (Olymp) del 1 y 2-nov, tras PERDER la siguiente en la MISMA dirección
     * ganó 59 % (118) y tras GANAR, repetir dirección ganó solo 37 % (94): a 30 s el precio tiende a devolverse.
     * Propone: tras perder, repetir la dirección; tras ganar, la contraria (último dictamen del mismo activo, < 2 min).
     * No fue estable en todos los tramos (64 % en uno, 49 % en otro), por eso es una estrategia más: el selector
     * la mide en sombra y solo la usa cuando le está funcionando.
     */
    private fun ritmoSignal(now: Long): Int {
        val r = lastDictRes ?: return 0
        if (now - r.t > 120_000L || r.dir == 0) return 0
        if (r.asset.isNotEmpty() && assetKey.isNotEmpty() && r.asset != assetKey) return 0
        return if (r.win) -r.dir else r.dir
    }

    private fun rachaText(): String {
        val now = System.currentTimeMillis()
        val look = Prefs.get(this, "rachaMuestras").toInt().coerceIn(2, 15)
        return synchronized(shadowRecent) {
            (0 until 5).joinToString(" · ") { a ->
                val r = shadowRecent.filter { it.arm == a && it.asset == assetKey && it.regime == regimeNow && now - it.t <= 900_000L }.takeLast(look)
                StrategyBandit.ARM_LABEL[a] + " " + r.joinToString("") { if (it.win) "✓" else "✗" }.ifEmpty { "—" }
            }
        }
    }

    private fun armEnabled(): BooleanArray = BooleanArray(StrategyBandit.N) { Prefs.getBool(this, "estr_" + StrategyBandit.ARMS[it], true) }

    private fun banditLearn(sec: Int, g: Ghost, entry: Double, exit: Double) {
        val a = g.arms ?: return
        val r = g.regimeE ?: return
        if (exit == 0.0 || entry == 0.0 || exit == entry) return
        val out = if (exit > entry) 1 else -1
        for (i in a.indices) if (a[i] != 0) bandit.learn(sec, i, r, a[i] == out)
        if (sec == (if (effHorizonMs() < GhostTracker.HORIZON_MS) 30 else 60)) synchronized(shadowRecent) {
            for (i in 0 until minOf(5, a.size)) if (a[i] != 0) shadowRecent.addLast(ShadowRec(System.currentTimeMillis(), i, r, if (g.asset.isNotEmpty()) g.asset else assetKey, a[i] == out))
            while (shadowRecent.size > 400) shadowRecent.removeFirst()
        }
        if (++banditLearnN % 4 == 0) try { Prefs.setString(this, "banditStats", bandit.save()) } catch (e: Exception) { }
    }

    /** V2.0 · Semáforo V·E·R: Ventaja, Escenario, Rango. */
    private fun verText(p: StrategyBandit.Pick): String {
        val s = p.stat
        val v = if (s.acc >= 0.55) "🟢" else if (s.acc >= 0.526) "🟡" else "🔴"
        val e = if (s.regimeData) "🟢" else "🟡"
        val r = if (s.n >= StrategyBandit.CONFIRM_N && s.lo > 0.5) "🟢" else if (s.lo > 0.5) "🟢" else "🟡"
        return String.format(Locale.US, "V%s %.0f%% · E%s %s · R%s %.0f op [%.0f–%.0f]%s", v, s.acc * 100, e, regimeNow.label, r, s.n, s.lo * 100, s.hi * 100,
            if (s.n >= StrategyBandit.CONFIRM_N) " confirmada" else "")
    }

    private fun saveSession() {
        if (!stateLoaded) return
        try { Prefs.setString(this, "banditStats", bandit.save()); LearnBackup.write(filesDir, voteEng.save(), bandit.save()) } catch (e: Exception) { }
        try { Prefs.setString(this, "franjaProbStats", probBand.save()); Prefs.setString(this, "activoStats", assetStats.save()); Prefs.setString(this, "dictamenStats", dictStats.save()); Prefs.setString(this, "testerModelo", tester.save()) } catch (e: Exception) { }
        try { Prefs.setString(this, "tecStats", tecStats.save()); Prefs.setString(this, "velaStats", candleStats.save()); Prefs.setString(this, "votosRealesStats", voteEng.saveReal()); Prefs.setString(this, "reboteStats", rebote.save()); Prefs.setString(this, "escudoEstado", shield.save()); Prefs.setString(this, "appOlymp", String.format(Locale.US, "%.2f,%.2f", agreeC, agreeN)) } catch (e: Exception) { }
        if (!Prefs.getBool(this, "sesionProtegida", true)) return
        try {
            Prefs.setString(this, "sesionEstado", book.save())
            Prefs.setString(this, "sesionGuardas", listOf(pause.lossStreak, pause.winStreak, pause.units, pause.peak, pause.pauseUntil, pause.pauseKind,
                pause.stopped, cycle.count, cycle.probing, cycle.until, cycle.cycles, cycle.probeFails, sessCounted, pause.stoppedAt).joinToString(";"))
            Prefs.setString(this, "banditStats", bandit.save())
        } catch (e: Exception) { }
    }

    private fun restoreGuards(s: String) {
        try {
            val p = s.split(";")
            if (p.size < 13) return
            pause.lossStreak = p[0].toInt(); pause.winStreak = p[1].toInt(); pause.units = p[2].toDouble(); pause.peak = p[3].toDouble()
            pause.pauseUntil = p[4].toLong(); pause.pauseKind = p[5]; pause.stopped = p[6].toBoolean()
            cycle.count = p[7].toInt(); cycle.probing = p[8].toBoolean(); cycle.until = p[9].toLong(); cycle.cycles = p[10].toInt(); cycle.probeFails = p[11].toInt()
            sessCounted = p[12].toDouble()
            pause.stoppedAt = p.getOrNull(13)?.toLongOrNull() ?: 0L   // V6.4: sin hora (versión anterior) → el freno se libera
        } catch (e: Exception) { }
    }

    /** VOTOS V1: votos de cada señal en este instante. */
    private fun currentVotes(now: Long, price: Double, motorDir: Int): IntArray {
        val levelDir = levels.nearest(price)?.let { (lv, d) -> if (d <= TOUCHED_MAX_ATR && lv.touches >= 1) (if (lv.price >= price) -1 else 1) else 0 } ?: 0
        val p30 = priceAt(now - 30_000L)
        val trendDir = if (p30 != null && lastAtrPrice > 0 && abs(price - p30) > 0.3 * lastAtrPrice) (if (price > p30) 1 else -1) else 0
        // VOTOS V1.2: el voto de patrones solo cuenta si su margen de confianza deja fuera el 50 % (tendencia clara),
        // para que un sesgo de la memoria (p. ej. "subieron 41 %") no arrastre todas las decisiones al mismo lado.
        // VOTOS V1.3: punto medio. Vota si el margen de confianza deja fuera el 50 %, o si con ≥ 20 parecidos se inclinan
        // con claridad (≤ 42 % o ≥ 58 % subieron). Cerca del 50 % se abstiene. (31-oct/1-nov: a favor 11/19 vs 8/16.)
        val patDir = lastMatch?.let { m -> when {
            m.n >= 10 && m.ciLo > 0.5 -> 1
            m.n >= 10 && m.ciHi < 0.5 -> -1
            m.n >= 20 && m.pUp >= 0.58 -> 1
            m.n >= 20 && m.pUp <= 0.42 -> -1
            else -> 0
        } } ?: 0
        val tmDir = try { tm.query(now, assetKey, (effHorizonMs() / 1000).toInt())?.dir ?: 0 } catch (e: Exception) { 0 }
        val ta = lastTa
        return voteEng.votes(motorDir, zoneRule.zone, levelDir, lastMom.dir, trendDir, patDir, tmDir,
            TechAnalysis.rsiVote(curRsi), ta?.sarDir ?: 0, ta?.zzDir ?: 0, testerVote(),
            lastTec?.envDir ?: 0, lastTec?.estrDir ?: 0, lastTec?.valDir ?: 0)
    }

    /** V4.2.1: con "vencimiento automático" la app opera con el vencimiento que muestre Olymp (5–300 s) y no se frena por diferencia. */
    /** V5.1: dirección del rebote ahora (+1 SUBE, −1 BAJA) o 0 si el mercado está plano o el movimiento es muy fuerte. */
    private fun reboteDir(now: Long): Int {
        val a = if (lastAtrPrice > 0) lastAtrPrice else return 0
        val m60 = tester.move(now, 60) ?: return 0; val m30 = tester.move(now, 30) ?: return 0
        val mn = Prefs.get(this, "reboteMin").toDouble().coerceIn(0.2, 5.0); val mx = Prefs.get(this, "reboteMax").toDouble().coerceIn(1.0, 20.0)
        for (d in intArrayOf(1, -1)) if (ReboteGate.classify(d, m60, m30, a, mn, mx) == ReboteGate.Cls.REBOTE) return d
        return 0
    }

    private fun reboteOn() = Prefs.getBool(this, "reboteMedido", true)

    private fun expiryAuto(seen: Int) = seen in 5..300 && Prefs.getBool(this, "vencimientoAuto", true)

    /** V4.3: el escudo es opcional (apagado de fábrica) y, si se enciende, cuida también en modo aprendizaje. */
    private fun shieldOn() = Prefs.getBool(this, "escudoGanancias", false)

    private fun applyShieldCfg() {
        shield.peakA = Prefs.get(this, "escudoPico").toDouble().coerceIn(0.5, 50.0)
        shield.giveB = Prefs.get(this, "escudoDevuelve").toDouble().coerceIn(0.5, 20.0)
        shield.lossL = Prefs.get(this, "escudoPerdida").toDouble().coerceIn(1.0, 50.0)
        shield.restMin = Prefs.get(this, "escudoDescansoMin").roundToInt().coerceIn(1, 120)
        if (Prefs.getString(this, "escudoResetReq") == "1") { shield.reset(); Prefs.setString(this, "escudoResetReq", "") }
    }

    /** V4.1: voto "Proy" = proyección del tester al horizonte más cercano al vencimiento (abstiene cerca del 50 %). */
    /** V4.1: cruces de proyección del tester (+30 s y +60 s) en píxeles de la captura. */
    private fun testerMarks(sc: PriceScale?, candleSec: Double, cs: List<Candle>): List<VisionPlan.ProjMark> {
        if (!Prefs.getBool(this, "testerVisible", true) || sc == null || sc.b == 0.0 || cs.size < 3 || candleSec <= 0) return emptyList()
        return tester.last.filter { it.h == 30 || it.h == 60 }.map { p ->
            VisionPlan.ProjMark(p.h, (-p.expMove / sc.b).roundToInt(), p.dir, (kotlin.math.max(p.pUp, 1 - p.pUp) * 100).roundToInt())
        }
    }

    /** V4.2: niveles de las técnicas para la capa visual. */
    private fun tecMarksNow(): List<VisionPlan.UnitMark> {
        val t = lastTec ?: return emptyList()
        val out = ArrayList<VisionPlan.UnitMark>()
        if (!t.envMid.isNaN()) out.add(VisionPlan.UnitMark(t.envMid, "½ENV" + (if (t.envDir > 0) "▲ok" else if (t.envDir < 0) "▼ok" else " no"), if (t.envDir != 0) VisionPlan.AMBER else VisionPlan.GREY, 0))
        if (!t.estrMid.isNaN()) out.add(VisionPlan.UnitMark(t.estrMid, "50% " + t.estrKind.substringBefore(" "), if (t.estrDir > 0) VisionPlan.SKY else if (t.estrDir < 0) VisionPlan.ORANGE else VisionPlan.GREY, 0))
        if (!t.vah.isNaN()) { out.add(VisionPlan.UnitMark(t.vah, "VAH", VisionPlan.GREY, 1)); out.add(VisionPlan.UnitMark(t.poc, "POC", VisionPlan.AMBER, 1)); out.add(VisionPlan.UnitMark(t.vaL, "VAL", VisionPlan.GREY, 1)) }
        return out
    }

    private fun testerVote(): Int = tester.projFor(effHorizonMs())?.let { p -> if (abs(p.pUp - 0.5) >= 0.03) p.dir else 0 } ?: 0

    private fun testerBlocks(dir: Int): Boolean {
        if (dir == 0 || !Prefs.getBool(this, "testerFreno", true)) return false
        val p = tester.projFor(effHorizonMs()) ?: return false
        return LiveTester.gate(p, dir)
    }

    /** V4.1: seguimiento terminado (30 s después del vencimiento): CSV + texto de la última operación. */
    private fun onTraceDone(tr: LiveTester.Trace) {
        try {
            val f = java.io.File(filesDir, LiveTester.FILE)
            if (!f.exists()) f.writeText(LiveTester.CSV_HEADER + "\n")
            f.appendText(tester.csvLine(tr) + "\n")
        } catch (e: Exception) { }
        lastTraceText = LiveTester.traceText(tr)
    }

    private fun voteEnabled(): BooleanArray = BooleanArray(VoteEngine.N) { Prefs.getBool(this, "voto" + VoteEngine.NAMES[it], true) }

    private fun voteLearn(hSec: Int, v: IntArray?, entry: Double, exit: Double) {
        if (v == null || exit == 0.0 || entry == 0.0 || exit == entry) return
        voteEng.learn(hSec, v, if (exit > entry) 1 else -1)
        if (++voteLearnN % 4 == 0) try { Prefs.setString(this, "votosStats", voteEng.save()) } catch (e: Exception) { }
    }

    private fun voteSummary(d: VoteEngine.Decision): String =
        (if (d.dir > 0) "SUBE" else if (d.dir < 0) "BAJA" else "—") + " ${d.score}/100 " +
            (0 until VoteEngine.N).joinToString(" ") { i -> VoteEngine.NAMES[i] + (when { d.votes[i] == 0 -> "·"; d.contribution(i) > 0 -> "▲"; d.contribution(i) < 0 -> "▼"; else -> "=" }) + String.format(Locale.US, "%+.2f", d.contribution(i)) } +
            (tm.lastResult?.let { r -> String.format(Locale.US, " · máquina sube %.0f%% [%.0f-%.0f]", r.pUp * 100, r.lo * 100, r.hi * 100) } ?: "")

    /** Tarjeta de votos en colores para el recuadro flotante. */
    private fun voteCard(): CharSequence {
        if (Prefs.getString(this, "votosResetReq") == "1") {
            voteEng.reset(); Prefs.setString(this, "votosResetReq", ""); Prefs.setString(this, "votosStats", voteEng.save())
        }
        val warn = if (System.currentTimeMillis() < overlayWarnUntil) overlayWarn
            else if (System.currentTimeMillis() < preMsgUntil) "🧪 " + PreSession.report.lines().lastOrNull { it.startsWith("→") }.orEmpty().removePrefix("→ ")
            else ""
        if (v6On()) return v6Card(warn)
        if (!votesOn()) return warn
        val d = lastVote ?: return "🗳 Votos: esperando lectura completa"
        val umbral = Prefs.get(this, "umbralVotos").roundToInt().let { if (it in 50..90) it else 55 }
        val sb = android.text.SpannableStringBuilder()
        if (warn.isNotEmpty()) { val st = sb.length; sb.append(warn + "\n"); sb.setSpan(android.text.style.ForegroundColorSpan(android.graphics.Color.parseColor("#FFC54D")), st, sb.length, 0) }
        fun add(t: String, color: String, bold: Boolean = false) {
            val st = sb.length; sb.append(t)
            sb.setSpan(android.text.style.ForegroundColorSpan(android.graphics.Color.parseColor(color)), st, sb.length, 0)
            if (bold) sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), st, sb.length, 0)
        }
        // V2.5: orden por importancia (la burbuja cerrada muestra los primeros 5 renglones; abierta, todos):
        // 1 decisión · 2 estrategia elegida · 3 líder / franja débil · 4 análisis técnico · 5 votos · luego franja, activo y máquina.
        val hs = (effHorizonMs() / 1000).toInt()
        val dc = if (d.dir > 0) "#2FBF8F" else if (d.dir < 0) "#F0596B" else "#8796AD"
        add("🗳 " + (if (d.dir > 0) "SUBE" else if (d.dir < 0) "BAJA" else "SIN DIRECCIÓN") + " ${d.score}/100", dc, true)
        if (banditOn()) add("  · escenario ${regimeNow.label}", "#C9A2FF")
        else add(if (d.dir != 0 && d.score >= umbral) "  ✓ opera (umbral $umbral)" else "  ✋ espera (umbral $umbral)", if (d.dir != 0 && d.score >= umbral) "#2FBF8F" else "#FFC54D")
        // V4.2: escudo de ganancias (2.º renglón cuando está encendido), técnicas y coincidencia app–Olymp.
        if (shieldOn()) { sb.append("\n"); add(shield.status(System.currentTimeMillis()), if (shield.mode == ProfitShield.Mode.REAL) "#2FBF8F" else "#FFC54D", true) }
        // V4.1: tester en vivo (2.º renglón: se ve con la burbuja cerrada). Abierta: última operación seguida y diagnóstico.
        if (Prefs.getBool(this, "testerVisible", true)) {
            sb.append("\n"); add(LiveTester.projText(tester.last), "#4FC3F7")
            if (lastTraceText.isNotEmpty()) { sb.append("\n"); add(lastTraceText, "#FFC54D") }
            val dg = try { tester.diagnosis() } catch (e: Exception) { "" }
            if (dg.isNotEmpty()) { sb.append("\n"); add("🔎 Seguimiento: $dg", "#B0BEC5") }
        }
        // V5.0: lección de la última operación (qué aprendió y qué cambia) y por qué elige la estrategia.
        lessons.lastOrNull()?.let { ls -> for ((k, ln) in ls.withIndex()) { sb.append("\n"); add((if (k == 0) "📒 " else "   ") + ln, if (k == 0) (if (ln.startsWith("✓")) "#2FBF8F" else "#FF6B6B") else "#FFD166", k == 0) } }
        if (learnMode() && pickWhy.isNotEmpty()) { sb.append("\n"); add(pickWhy, "#FFD166") }
        priceSrc.toList().takeLast(40).let { ps -> if (ps.size >= 10) { sb.append("\n"); add(String.format(Locale.US, "🎯 Precio exacto: %.0f %% de las lecturas · una cada %.1f s",
            ps.count { it.third } * 100.0 / ps.size, (ps.last().first - ps.first().first) / 1000.0 / (ps.size - 1)), "#8796AD") } }
        if (reboteOn()) { sb.append("\n"); add(if (reboteText.isNotEmpty()) reboteText else "↩ Rebote medido: encendido", "#7CE0C3", true); sb.append("\n"); add(rebote.text(), "#7CE0C3") }
        sb.append("\n"); add(candleStats.text(velaSecNow), "#FFD166")
        lastTec?.let { tc -> sb.append("\n"); add(tc.text, "#C9A2FF") }
        sb.append("\n"); add(tecStats.text(), "#8796AD")
        if (agreeN >= 15) { val a = agreeC / agreeN; sb.append("\n"); add(String.format(Locale.US, "🎯 App vs Olymp: coinciden %.0f %%%s", a * 100,
            if (a < 0.72) " ⚠ a este vencimiento la app no alcanza a medir bien el precio: lo que aprende del precio vale poco (usa 19 s o más)" else " (medición confiable)"), if (a < 0.72) "#FF9F43" else "#8796AD") }
        if (learnMode()) { sb.append("\n"); add("🧪 MODO APRENDIZAJE (demo): opero en cada oportunidad, sin filtros ni pausas · se apaga al detener", "#FF9F43", true) }
        if (waitAfterOn()) {
            val wz = resultWaitUntil - System.currentTimeMillis()
            sb.append("\n")
            if (wz > 0) add("⏱ Evaluando el mercado tras el resultado: decido en ${(wz + 999) / 1000} s", "#4FC3F7", true)
            else add("⏱ Espera tras resultado: ${Prefs.get(this, "esperaResultadoSeg").roundToInt()} s antes de cada nueva decisión", "#7F8EA3")
        }
        if (topeOn()) {
            val st0 = topeStart()
            if (topeHit) { sb.append("\n"); add(String.format(Locale.US, "⛔ TOPE DIARIO ALCANZADO (−%.1f %%): no opero más hoy", topePct()), "#F0596B", true) }
            else if (st0 > 0 && topeBal > 0) {
                val pct = (topeBal - st0) / st0 * 100.0
                sb.append("\n"); add(String.format(Locale.US, "🛡 Hoy %+.1f %% · tope −%.1f %%", pct, topePct()), if (pct >= 0) "#2FBF8F" else "#FFC54D")
            }
        }
        if (vaivenOn()) {
            val vz = vaivenUntil - System.currentTimeMillis()
            if (vz > 0) {
                sb.append("\n")
                add("〰 Vaivén: leyendo el mercado · retomo en ${(vz + 999) / 1000} s · fantasmas " +
                    (if (vaivenGhostN == 0) "midiendo…" else "$vaivenGhostW/$vaivenGhostN (${vaivenGhostW * 100 / vaivenGhostN} %)"), "#FFC54D", true)
            }
        }
        ghostConf?.let { gc ->
            sb.append("\n")
            val left = (gc.t + ghostFlipMs() - System.currentTimeMillis() + 999) / 1000
            if (gc.result == 0) add("👻 Fantasma de volteo hacia ${if (gc.dir > 0) "SUBE ▲" else "BAJA ▼"}: decido en ${left.coerceAtLeast(0)} s", "#C9A2FF", true)
            else add(if (gc.result == 1) "👻 Fantasma confirmó → la próxima va VOLTEADA" else "👻 Fantasma no confirmó (rebote) → la próxima va NORMAL", if (gc.result == 1) "#2FBF8F" else "#FFC54D", true)
        } ?: run {
            if (System.currentTimeMillis() - lastGhostConfT < 40_000L && lastGhostConfText.isNotEmpty()) { sb.append("\n"); add(lastGhostConfText, "#9FB0C7") }
        }
        if (guardOn()) {
            val gz = guard.pauseUntil - System.currentTimeMillis()
            sb.append("\n")
            when {
                gz > 0 -> add("⏸ 2 pérdidas seguidas · retomo en ${(gz + 999) / 1000} s (sigo leyendo y aprendiendo)", "#FFC54D", true)
                guard.flipNext -> add("🔁 Racha protegida: perdí tras la racha → la PRÓXIMA va volteada", "#C9A2FF", true)
                guard.streak >= 2 -> add("🔁 Racha de ${guard.streak} ganadas · si pierdo una, volteo la siguiente", "#2FBF8F")
                else -> add("🔁 Racha protegida lista · ganadas seguidas: ${guard.streak}", "#7F8EA3")
            }
        }
        if (activeMode()) {
            sb.append("\n")
            val pz = activePauseUntil - System.currentTimeMillis()
            if (pz > 0) add("⏸ MODO PRO en lectura ${(pz + 999) / 1000} s (4 pérdidas seguidas) · sigo aprendiendo", "#FFC54D", true)
            else {
                val (mc, mb) = activeMinNow
                val min = if (regimeNow == Regime.BRUSCO) mb else mc
                val list = (0 until StrategyBandit.N).mapNotNull { a ->
                    val (ac, nn) = dictStats.stat(a, regimeNow)
                    if (nn >= 20 && ac >= min && armEnabled()[a]) Pair(a, ac) else null
                }.sortedByDescending { it.second }.let { if (regimeNow == Regime.BRUSCO) it.take(1) else it }
                val ready = if (list.isEmpty()) "ninguna estrategia ≥ ${(min * 100).roundToInt()} % aquí: espero" else
                    list.joinToString(", ") { StrategyBandit.ARM_LABEL[it.first] + String.format(Locale.US, " %.0f%%", it.second * 100) } + " listas"
                val wait = ((System.currentTimeMillis() - activeLastT) / 1000).coerceAtLeast(0)
                add("⚡ PRO · ${regimeNow.label}: $ready" + (if (activeRelax > 0) String.format(Locale.US, " · sin operar %d s → mínimo %.0f %%", wait, min * 100) else "") +
                    " · pérdidas $activeLossRun/4", if (list.isEmpty()) "#FFC54D" else "#4FC3F7", true)
            }
        }
        val weak = banditOn() && !learnMode() && Prefs.getBool(this, "soloLiderDebil", true) && bandit.weakSlot(hs)
        if (banditOn()) {
            val p = lastPick
            sb.append("\n")
            if (p != null) add("🎯 " + StrategyBandit.ARM_LABEL[p.arm] + (if (p.leader) " (líder)" else " (comprobando)") + " · " + verText(p), if (p.stat.acc >= 0.55) "#2FBF8F" else "#FFC54D", true)
            else add("🎯 Ninguna estrategia con ventaja ahora en ${regimeNow.label}: espero y las mido todas en sombra", "#8796AD")
            val lead = bandit.leader(hs, regimeNow, armEnabled())
            sb.append("\n")
            if (lead >= 0) add("👑 Líder: " + StrategyBandit.ARM_LABEL[lead] + String.format(Locale.US, " (%.0f %% en %s)", bandit.leaderAcc(hs, regimeNow, lead) * 100, StrategyBandit.SLOTS[StrategyBandit.currentSlot()]), "#FFD166", true)
            else add("👑 Sin líder todavía (ninguna con ≥ 20 resultados y ventaja)", "#8796AD")
            if (weak) add("  ⚖ franja débil: solo la líder", "#FFC54D", true)
        }
        lastTa?.let { ta ->
            sb.append("\n")
            fun arrow(x: Int) = if (x > 0) "▲" else if (x < 0) "▼" else "·"
            fun col(x: Int) = if (x > 0) "#2FBF8F" else if (x < 0) "#F0596B" else "#8796AD"
            add("📐 ", "#C9D3E3")
            add("SAR ${arrow(ta.sarDir)}" + (if (ta.sarFlipAgo <= 2) " giro" else ""), col(ta.sarDir), true)
            add("  ZZ ${ta.zzText} ${arrow(ta.zzDir)}", col(ta.zzDir), true)
            val rv = TechAnalysis.rsiVote(curRsi)
            if (!curRsi.isNaN()) add(String.format(Locale.US, "  RSI %.0f %s", curRsi, arrow(rv)), col(rv), true)
            add("  " + ta.candleText, if (ta.bodyRatio >= 1.8) "#FFC54D" else "#9FB0C7")
        }
        sb.append("\n")
        for (i in 0 until VoteEngine.N) {
            val c = d.contribution(i)
            val obs = i >= 7 && voteEng.observing(hs, i)
            val (sym, col) = when { d.votes[i] == 0 -> Pair("·", "#5B6577"); obs -> Pair(if (d.votes[i] > 0) "△" else "▽", "#7F8EA3"); c > 0 -> Pair("▲", "#2FBF8F"); c < 0 -> Pair("▼", "#F0596B"); else -> Pair("=", "#8796AD") }
            add(VoteEngine.NAMES[i] + sym + (if (d.votes[i] == 0 || obs) "" else String.format(Locale.US, "%.2f", abs(c))) + "  ", col)
        }
        if ((7..9).any { voteEng.observing(hs, it) }) add("(△▽ en observación)", "#7F8EA3")
        if (banditOn()) {
            sb.append("\n")
            val slot = StrategyBandit.currentSlot()
            val hsl = hourSlot(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY))
            val hr = parseHours()[hsl]
            val paused = (0 until StrategyBandit.N).count { bandit.slotBlocked(hs, it, slot) }
            val (pa, pn) = bandit.slotPooled(hs, slot)
            add("🕒 Franja ${StrategyBandit.SLOTS[slot]}: " + (if (hr != null && hr[0] > 0) "reales ${hr[1]}/${hr[0]} (${hr[1] * 100 / hr[0]} %)" else "sin operaciones reales aún") +
                (if (pn >= 20) String.format(Locale.US, " · todas %.0f %%", pa * 100) else "") +
                (if (paused > 0) " · $paused en pausa" else "") + (if (weak) " — solo la líder" else ""),
                if (weak) "#FFC54D" else "#9FB0C7")
        }
        val at = assetStats.text(StrategyBandit.currentSlot())
        if (at.isNotEmpty()) { sb.append("\n"); add(at + (if (assetKey.isNotEmpty() && !assetKey.startsWith("precio ")) " · ahora: " + assetKey.replace(" Index", "").replace(" Composite", "") else ""), "#9FB0C7") }
        tm.lastResult?.let { r ->
            sb.append("\n")
            val pf = if (d.dir < 0) 1 - r.pUp else r.pUp
            add(String.format(Locale.US, "⏳ Máquina: %s %.0f %% [%.0f–%.0f] · 10.000 repeticiones", if (d.dir < 0) "BAJA" else "SUBE", pf * 100,
                (if (d.dir < 0) 1 - r.hi else r.lo) * 100, (if (d.dir < 0) 1 - r.lo else r.hi) * 100), if (pf >= 0.55) "#2FBF8F" else if (pf <= 0.45) "#F0596B" else "#8796AD")
        }
        return sb
    }

    /**
     * v9.31: vencimiento efectivo = el que Olymp muestra en pantalla (si se leyó en los últimos 30 min);
     * si no, el de Ajustes. Así la app sabe que opera a 30 s aunque Ajustes diga 60.
     */
    private var v6SemillaCache: String? = null
    private fun v6Semilla(): String? = v6SemillaCache ?: try { assets.open("v6_semilla.json").bufferedReader().readText().also { v6SemillaCache = it } } catch (e: Exception) { null }

    /** V6.0: capa visual del cerebro en píxeles de la captura (precio → altura con la escala del eje). */
    private fun buildV6Layer(sc: PriceScale, cs: List<Candle>, now: Long): VisionPlan.V6Layer? {
        val m = v6 ?: return null
        fun y(p: Double) = ((p - sc.a) / sc.b).roundToInt()
        val n = cs.size
        val velaMs = (if (velaSecNow > 0) velaSecNow else m.velaActual()) * 1000L
        val pts = (0 until n).map { i -> m.histEn(now - (n - 1 - i) * velaMs) }
        val mf = IntArray(n) { i -> pts[i]?.let { y(it.eF) } ?: -1 }
        val mm = IntArray(n) { i -> pts[i]?.let { y(it.eM) } ?: -1 }
        // la última vela (en formación) usa las medias de este instante
        if (n > 0) { m.emaRapida()?.let { mf[n - 1] = y(it) }; m.emaMedia()?.let { mm[n - 1] = y(it) } }
        val ch = IntArray(n) { i -> pts[i]?.cH?.takeIf { !it.isNaN() }?.let { y(it) } ?: -1 }
        val cl = IntArray(n) { i -> pts[i]?.cL?.takeIf { !it.isNaN() }?.let { y(it) } ?: -1 }
        m.canal()?.let { if (n > 0) { ch[n - 1] = y(it.first); cl[n - 1] = y(it.second) } }
        val cruceOn = Prefs.getBool(this, "v76Cruce", true)
        fun serie(f: (MotorV7.Punto) -> Double) = IntArray(n) { i -> if (!cruceOn) -1 else pts[i]?.let(f)?.takeIf { !it.isNaN() }?.let { y(it) } ?: -1 }
        val s4 = serie { it.e4 }; val s8 = serie { it.e8 }; val s16 = serie { it.e16 }
        if (cruceOn && n > 0) m.emas4816()?.let { s4[n - 1] = y(it[0]); s8[n - 1] = y(it[1]); s16[n - 1] = y(it[2]) }
        val bandOn = Prefs.getBool(this, "v711Bandas", true)
        fun banda(f: (MotorV7.Punto) -> Double) = IntArray(n) { i -> if (!bandOn) -1 else pts[i]?.let(f)?.takeIf { it.isFinite() }?.let { y(it) } ?: -1 }
        val bM = banda { it.bm }; val bA = banda { it.bm + 2 * it.bs }; val bB = banda { it.bm - 2 * it.bs }
        if (bandOn && n > 0 && m.bandaMedia.isFinite() && m.bandaSd.isFinite()) { bM[n - 1] = y(m.bandaMedia); bA[n - 1] = y(m.bandaMedia + 2 * m.bandaSd); bB[n - 1] = y(m.bandaMedia - 2 * m.bandaSd) }
        val d = m.ultima
        // V7.29 · CAPA LIMPIA: en pantalla solo EMA 4/8/16, soporte y resistencia más cercanos (fijos) y la operación.
        // Canal, bandas y medias viejas se siguen calculando por dentro (motor y recorrido), pero no se dibujan.
        val limpia = Prefs.getBool(this, "v729CapaLimpia", true)
        val nada = IntArray(0)
        val niv = lastGoodPrice?.let { pr -> val l = levels.visible(pr, 8)
            if (limpia) listOfNotNull(l.filter { it.price >= pr }.minByOrNull { it.price - pr }, l.filter { it.price < pr }.maxByOrNull { it.price }) else l.take(4) } ?: emptyList()
        return VisionPlan.V6Layer(
            (if (Prefs.getBool(this, "v725NivelesFijos", true)) niv.map { Triple(y(it.price), maxOf(1, it.touches), it.kind.toString()) }
             else m.zonas.map { Triple(y(it.p), it.f, it.tipo) }), mf, mm, pts.map { it?.reg ?: "" },
            d?.tipo ?: "ESPERAR", d?.dir ?: 0, d?.p ?: 0.0, m.regimen, m.er,
            if (d != null && d.estrategia.isNotEmpty()) MotorV7.nombre(d.estrategia).substringBefore(" ") else "", d?.vencS ?: 0,
            if (limpia) nada else ch, if (limpia) nada else cl, if (m.cfg.canalFiltro && m.tendFuerza >= 0.5) m.tendDir else 0, s4, s8, s16,
            if (limpia) nada else bM, if (limpia) nada else bA, if (limpia) nada else bB)
    }

    /** V7: lección de una operación con los números de la memoria por activo (sombra, simulada y real por separado). */
    private fun v6Leccion(g: Ghost, inp: Lessons.Input): List<String> {
        val base = Lessons.build(inp).first()
        val m = v6 ?: return listOf(base)
        val est = g.engine.substringAfter("v6:").substringBefore('+')
        val reg = g.regime.removePrefix("v6:")
        val h = MotorV7.bucketH(inp.expirySec)
        val out = arrayListOf(base)
        if (est.isNotEmpty()) {
            val e = m.memoria.evaluar(m.activo, est, reg, m.velaActual(), h, v6Payout, m.cfg.nMin)
            out.add(String.format(Locale.US, "V7 · %s en %s (%s), velas de %d s, vence %d s → acierto aprendido %.1f %% (%.0f propias + %.0f de otros activos) · real verificado %s · simulado %s · equilibrio %.1f %%",
                MotorV7.nombre(est), MotorV7.REG[reg] ?: reg, m.activo, m.velaActual(), h, e.p * 100, e.propia, e.transferida,
                e.real?.let { String.format(Locale.US, "%.0f/%.0f", it.w, it.tot) } ?: "0/0", e.sim?.let { String.format(Locale.US, "%.0f/%.0f", it.w, it.tot) } ?: "0/0", e.be * 100))
        }
        out.add(m.riesgo.estado(System.currentTimeMillis()))
        if (v6LatUlt > 0) out.add("Entrada: ${v6LatUlt} ms entre la lectura y la orden de toque")
        return out
    }

    /** V7: título de la burbuja. Un dictamen en curso conserva su título. */
    private fun v6Titulo(t: String, c: String): Pair<String, String> {
        if (!v6On() || ghosts.activeVerdict() != null) return t to c
        val now = System.currentTimeMillis()
        if (emergencia()) return "⛔ EMERGENCIA" to "#F0596B"
        if (pause.stopped) return "⏹ FRENO ${pause.frenoRestanteMin(now)} min" to "#FFC54D"
        val m = v6 ?: return "V7 · CARGANDO" to "#8796AD"
        val d = m.ultima
        val modo = when (modoV7()) { "observacion" -> "OBS"; "simulacion" -> "SIM"; "demo" -> "DEMO"; else -> "REAL" }
        return when {
            d != null && d.dir > 0 && now - d.t < 15_000L -> "▲ SUBE · $modo" to "#2FBF8F"
            d != null && d.dir < 0 && now - d.t < 15_000L -> "▼ BAJA · $modo" to "#F0596B"
            d?.tipo == "NO OPERAR" -> "V7 · NO OPERAR · $modo" to "#FFC54D"
            m.regimen == "calentando" -> "V7 · LEYENDO · $modo" to "#8796AD"
            else -> "V7 · ESPERA · $modo" to "#C9A2FF"
        }
    }

    /** V7: texto del banner sobre el gráfico. */
    private fun v6Banner(): String {
        val m = v6 ?: return "V7 · cargando memoria"
        val d = m.ultima
        val reg = MotorV7.REG[m.regimen] ?: m.regimen
        return if (d != null && d.dir != 0) "🧠 ${if (d.dir > 0) "▲ SUBE" else "▼ BAJA"} · ${MotorV7.nombre(d.estrategia)} · ${(d.p * 100).roundToInt()}% · $reg"
        else "🧠 ${d?.tipo ?: "ESPERA"} · $reg · velas ${m.velaActual()}s"
    }

    /** V7: tarjeta de la burbuja (los primeros renglones se ven con la burbuja cerrada). */
    private fun v6Card(warn: String): CharSequence {
        val m = v6 ?: return "🧠 V7: cargando la memoria…"
        val sb = android.text.SpannableStringBuilder()
        fun add(t: String, color: String, bold: Boolean = false) {
            val st = sb.length; sb.append(t)
            sb.setSpan(android.text.style.ForegroundColorSpan(android.graphics.Color.parseColor(color)), st, sb.length, 0)
            if (bold) sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), st, sb.length, 0)
        }
        val now = System.currentTimeMillis()
        val hs = (effHorizonMs() / 1000).toInt()
        val d = m.ultima
        val dd = d?.dir ?: 0
        val dc = if (dd > 0) "#2FBF8F" else if (dd < 0) "#F0596B" else if (d?.tipo == "NO OPERAR") "#FFC54D" else "#8796AD"
        val modoTxt = when (modoV7()) { "observacion" -> "Observación"; "simulacion" -> "Simulación"; "demo" -> "Demo"; else -> "Real" }
        add("🧠 " + (d?.tipo ?: "ESPERAR") + " · $modoTxt · ${m.activo} · velas ${m.velaActual()}s · vence ${fmtExpiry(hs)} · pago ${(v6Payout * 100).roundToInt()} %\n", dc, true)
        add((d?.razon ?: "Leyendo el mercado") + "\n", "#DCE6F5")
        if (ultimaOpTxt.isNotEmpty()) add(ultimaOpTxt + "\n", ultimaOpColor, true)
        v6?.let { m -> if (m.cfg.brujula && v6On()) add(m.brujula.texto() + "\n", "#64B5F6") }
        v6?.let { m -> if (v6On()) { val tn = System.currentTimeMillis()
            if (m.estadoCat.isNotEmpty() && m.estadoCat != "OPERA") { val s = (tn - m.estadoDesde) / 1000
                add((if (m.estadoCat == "BLOQUEADO") "⛔ Bloqueado " else "⏳ Esperando ventaja ") + String.format(Locale.US, "%d:%02d", s / 60, s % 60) + " · " + m.estadoMotivo.take(90) + "\n", if (m.estadoCat == "BLOQUEADO") "#F0596B" else "#B0BEC5") }
            if (m.cfg.exploracionV8) add(String.format(Locale.US, "🧪 Exploración última hora: %+.2f u (presupuesto −%.0f u)\n", m.exploracionNeta(tn), m.cfg.presupuestoExplorU), "#FFCC80")
            if (m.v81.activo) add(m.v81.texto() + "\n", "#FFD54F")
            add(m.horizontes.texto() + "\n", "#90CAF9")
            m.horizontes.textoReal().takeIf { it.isNotEmpty() }?.let { add(it + "\n", "#90CAF9") }
            if (tn < m.frenoHasta) add("🛑 Freno de sesión (−4 u): aprendiendo en fantasma, retomo en ${(m.frenoHasta - tn + 999) / 1000} s\n", "#F0596B", true)
            try { add(m.contexto.texto(tn, 1.0 / 1.95) + (if (m.cfg.contextoFiltro) "" else " · solo mide") + "\n", "#80CBC4") } catch (e: Exception) { } } }
        v6?.let { m -> if (m.consejo.modo != ConsejoV7.APAGADO && v6On()) { val tx = m.consejo.textoBurbuja(System.currentTimeMillis()); if (tx.isNotEmpty()) add(tx + "\n", "#FFD54F") } }
        v6?.let { m -> val cd = m.riesgo.cambioDesde; if (cd > 0L && v6On()) add("🔄 Cambió el mercado: " + m.riesgo.cambioMotivo + " · fantasma " + ((System.currentTimeMillis() - cd) / 1000) + " s\n", "#CE93D8", true) }
        v6?.let { m -> if (m.cfg.arranque && v6On()) add(if (m.enArranque()) String.format(Locale.US, "🛫 Arranque cuidadoso · sesión %+.2f u (colchón %.1f u): solo entra con señal confirmada en fantasma\n", m.gananciaSesion(), m.cfg.colchonU)
            else String.format(Locale.US, "✅ Con colchón de ganancia (sesión %+.2f u): opera normal\n", m.gananciaSesion()), if (m.enArranque()) "#FFB74D" else "#2BD9A0") }
        if (!Prefs.autoTrade(this) && v6On()) add("✋ MODO MANUAL: el bot decide y vibra, pero NO toca Olymp. Enciende AUTO en la burbuja para que opere solo\n", "#FFB74D", true)
        if (Prefs.autoTrade(this) && TapService.instance == null && toquesInicioT > 0L && System.currentTimeMillis() - toquesInicioT > 20_000L)
            add("⚠ SIN PERMISO DE TOQUES: el bot decide pero no puede tocar Olymp. Ajustes → Accesibilidad → Señales VOTOS · toques: apágalo y enciéndelo\n", "#F0596B", true)
        if (m.cfg.esperaConfirmacion && m.esperandoTxt.isNotEmpty()) add("⏸ Esperando 1 vela para confirmar: ${m.esperandoTxt} (precio estirado)\n", "#FFCC80")
        if (d != null && d.dir != 0) add(String.format(Locale.US, "Probabilidad calibrada %.1f %% · confianza %.0f %% · valor esperado %+.3f por unidad · %s\n", d.p * 100, d.conf * 100, d.ev, m.selector.nombre(d.modelo)), dc)
        if (d != null && d.riesgos.isNotEmpty()) add("Riesgos: " + d.riesgos.joinToString(", ") + "\n", "#FFC54D")
        val regC = when (m.regimen) { "tend_alcista" -> "#2FBF8F"; "tend_bajista" -> "#F0596B"; "caos" -> "#FFC54D"; else -> "#C9A2FF" }
        add("Mercado: ${MotorV7.REG[m.regimen] ?: m.regimen} · eficiencia ${(m.er * 100).roundToInt()} % · volatilidad ${m.vol} · RSI ${m.ind.rsi.roundToInt()} · ADX ${m.ind.adxV.roundToInt()}\n", regC)
        fun ar(x: Int) = if (x > 0) "▲" else if (x < 0) "▼" else "·"
        val z = lastGoodPrice?.let { m.zonaCercana(it) }
        add("Marcos ${m.velaActual()}s/${m.marcoMedio()}s/largo: ${ar(m.mtf[0])}${ar(m.mtf[1])}${ar(m.mtf[2])}" +
            (if (z != null) String.format(Locale.US, " · zona %s%d a %+.2f ATR", z.first.tipo, z.first.f, z.second) else " · sin zonas aún") + "\n", "#C9D3E3")
        val qc = if (calidadLectura >= 0.8) "#2FBF8F" else if (calidadLectura >= 0.6) "#FFC54D" else "#F0596B"
        val pm = try { val t1 = System.currentTimeMillis() - 60_000L; priceHist.count { it.first >= t1 } } catch (e: Exception) { 0 }
        val hueco = try { System.currentTimeMillis() - (priceHist.lastOrNull()?.first ?: 0L) } catch (e: Exception) { 0L }
        if (hueco > 3_000L && hueco < 3_600_000L) add("📵 Sin lectura del precio hace ${hueco / 1000} s: no opero hasta volver a ver bien\n", "#F0596B", true)
        add(String.format(Locale.US, "Lectura %.0f %% (%s) · %d precios/min\n", calidadLectura * 100, calidadMotivo, pm), qc)
        if (m.cfg.cruceEma) m.emas4816()?.let { e -> val al = m.ind.alineacion()
            add(String.format(Locale.US, "EMA 4/8/16: %s · último cruce %s hace %d velas\n",
                when (al) { 1 -> "▲ alineadas al alza"; -1 -> "▼ alineadas a la baja"; else -> "entrelazadas (sin dirección)" },
                if (m.ind.dirCruce > 0) "▲" else if (m.ind.dirCruce < 0) "▼" else "–", min(m.ind.velasDesdeCruce, 99)), if (al > 0) "#64B5F6" else if (al < 0) "#FF9F43" else "#C9D3E3") }
        if (pilotoOn()) add((pilotoTxt.ifEmpty { "🎛 Piloto: ${piloto.actual?.texto() ?: "leyendo vela y vencimiento"}" + if (modoV7() != "demo") " (solo cambia en demo)" else "" }) + "\n", "#B39DDB")
        if (m.bandaZ.isFinite()) add(String.format(Locale.US, "Promedio 120 velas ±2σ: el precio está a %+.1f σ%s\n", m.bandaZ,
            if (m.bandaZ >= 2) " → estirado arriba (vigila agotamiento)" else if (m.bandaZ <= -2) " → estirado abajo (vigila agotamiento)" else ""),
            if (abs(m.bandaZ) >= 2) "#FFCC80" else "#C9D3E3")
        run { val td = m.tendDir; val tf = m.tendFuerza; val clara = tf >= 0.5
            add(String.format(Locale.US, "Tendencia 3 min: %s%s\n",
                if (td == 0) "sin dirección (lateral o sin datos)" else String.format(Locale.US, "%s %.1f ATR", if (td > 0) "▲ al alza" else "▼ a la baja", tf),
                if (!m.cfg.canalFiltro || td == 0) "" else if (clara) (if (td > 0) " → solo compras" else " → solo ventas") else " → débil: solo pesa a favor"),
                if (td < 0) "#FF9F43" else if (td > 0) "#4FC3F7" else "#C9D3E3") }
        // efectividad real y simulada (solo números medidos)
        val rr = m.memoria.resumen(m.activo, MemoriaV7.Fuente.REAL).values.fold(MemoriaV7.Celda()) { a, c -> a.w += c.w; a.l += c.l; a }
        val ss = m.selector.total[m.selector.campeon]!!
        add(String.format(Locale.US, "Real verificado en %s: %.0f/%.0f%s · Simulado del campeón: %d/%d%s\n", m.activo, rr.w, rr.tot,
            if (rr.tot > 0) String.format(Locale.US, " (%.1f %%)", 100 * rr.w / rr.tot) else "", ss.w, ss.ops, if (ss.ops > 0) String.format(Locale.US, " (%.1f %%, %+.3f u/op)", 100.0 * ss.w / ss.ops, ss.evOp) else ""), "#22E3FF")
        add(m.riesgo.estado(now) + "\n", if (m.riesgo.paradaDia.isNotEmpty()) "#F0596B" else "#8796AD")
        if (m.sar.cfg.activo) add(m.sar.burbuja(now) + "\n", when (m.sar.estado) { SupervisorSAR.Estado.ROJO -> "#F0596B"; SupervisorSAR.Estado.AMARILLO -> "#FFC54D"; else -> "#7FD1FF" })
        m.mejorCombinacion()?.let { add(String.format(Locale.US, "📈 Lo que mejor le ha ido en %s (real verificado): %s · %.1f %% en %d\n", m.activo, it.first, it.second * 100, it.third), "#2FBF8F") }
        val mv = m.mejorVencimiento(v6Payout)
        if (mv != null) add(String.format(Locale.US, "⏱ Mejor vencimiento aprendido: %s (%.1f %%, %d vistas)%s\n", fmtExpiry(mv.first), mv.second * 100, mv.third, if (mv.first != MotorV7.bucketH(hs)) " → cámbialo en Olymp" else " ✓ es el tuyo"), "#22E3FF")
        add(String.format(Locale.US, "Aprendizaje: %d celdas · %d en sombra · %d simuladas abiertas · campeón %s · pérdidas: %s\n", m.memoria.tamano(), m.totalSombras(), m.pendientesSim(), m.selector.nombre(m.selector.campeon), m.perdidas.resumen()), "#8796AD")
        if (m.selector.ultimoCambio.isNotEmpty()) add("🏆 " + m.selector.ultimoCambio + "\n", "#C9A2FF")
        if (perf[5] > 2000.0) add("🐢 El celular está lento (cada lectura toma ${(perf[5] / 1000).roundToInt()} s): quita el ahorro de batería, conéctalo al cargador o cierra otras apps\n", "#F0596B")
        val latCol = if (perf[4] in 1.0..800.0) "#2FBF8F" else if (perf[4] <= 1200.0) "#FFC54D" else "#F0596B"
        add(String.format(Locale.US, "⚡ Cuadro P50 %s · P95 %s ms · OCR eje P50 %s ms (en paralelo) · lectura→decisión %.0f ms\n",
            lat.pct("cuadro", 0.5) ?: "–", lat.pct("cuadro", 0.95) ?: "–", lat.pct("OCR eje", 0.5) ?: "–", perf[4]), latCol)
        if (multiOn()) {
            val ab = multiOps.filter { !it.hecho && it.tTap > 0 }
            add(String.format(Locale.US, "🔀 Multi-operación: %d abiertas (máx %d) · hoy %d/%d%s\n", ab.size, multiMax(), multiHoyW, multiHoyN,
                if (multiHoyN > 0) String.format(Locale.US, " (%.0f %%)", 100.0 * multiHoyW / multiHoyN) else ""), "#22E3FF", true)
            for (op in ab) { val resta = (op.tTap + op.vencMs - now) / 1000; val px0 = lastGoodPrice
                val va = if (px0 != null && !op.entry.isNaN() && op.d.atr > 0) (px0 - op.entry) * op.d.dir / op.d.atr else 0.0
                add(String.format(Locale.US, "  %s %s · entrada %.4f · %+.2f ATR · %d s\n", if (op.d.dir > 0) "▲" else "▼", MotorV7.nombre(op.d.estrategia).substringBefore(" ("), op.entry, va, max(0, resta)),
                    if (va > 0) "#2FBF8F" else if (va < 0) "#F0596B" else "#C9D3E3") }
            if (multiInfo.isNotEmpty()) add("  $multiInfo\n", "#8796AD")
            if (libroTxt.isNotEmpty()) add("  $libroTxt\n", "#8796AD")
        }
        v7BloqueoModo()?.let { add("🛡 $it\n", "#FFC54D") }
        if ((modoV7() == "demo" || modoV7() == "real") && !Prefs.autoTrade(this)) add("⚠ \"Operar automáticamente\" está APAGADO: enciéndelo en la app para que toque Olymp\n", "#F0596B")
        if (m.cambioTxt.isNotEmpty() && m.rachaSesion <= -2) add(m.cambioTxt + "\n", "#FFC54D")
        if (aprendiendoDemo()) add(String.format(Locale.US, "🎓 Aprender operando · sesión %d/%d%s · racha %+d\n", m.sesionW, m.sesionN,
            if (m.sesionN > 0) String.format(Locale.US, " (%.0f %%)", 100.0 * m.sesionW / m.sesionN) else "", m.rachaSesion), "#2FBF8F")
        run { val porque = synchronized(noTradeReasons) { noTradeReasons.toList() }.filter { now - it.first < 120_000L }.groupingBy { it.second.take(60) }.eachCount()
            if (porque.isNotEmpty() && (m.ultima?.dir ?: 0) == 0) add("¿Por qué no opera? (2 min): " + porque.entries.sortedByDescending { it.value }.take(3).joinToString(" · ") { "${it.key} (${it.value})" } + "\n", "#FFC54D") }
        if (pause.stopped) add("⏹ Freno de sesión (${String.format(Locale.US, "%+.2f", pause.units)} u): no opero; vuelvo en ${pause.frenoRestanteMin(now)} min o toca Reiniciar\n", "#FFC54D")
        if (warn.isNotEmpty()) add(warn + "\n", "#FFC54D")
        return sb
    }

    // ---------------- V7.3 · MULTI-OPERACIÓN ----------------
    /** Una operación del modo multi: se sigue por separado (precio de entrada, vencimiento, resultado por precio y por saldo). */
    private class OpMulti(val id: Long, val d: MotorV7.Decision, val vencMs: Long, val tDec: Long) {
        var tTap = 0L; var entry = Double.NaN; var balAntes = Double.NaN; var stake = Double.NaN
        var abierta = "?"; var exit = Double.NaN; var resPrecio = -1; var resSaldo = -1; var verif = false; var hecho = false; var conc = 0
        var tFin = 0L; var motivoFin = ""
        // V7.4 · libro de cuentas
        var pago = Double.NaN; var finEsperando = false; var cuadre = ""; var saldoEsperado = Double.NaN
    }
    // V7.4 · punto de partida del cuadre (saldo estable y hora)
    private var libroB0 = Double.NaN; private var libroT0 = 0L; private var libroMonto = Double.NaN
    @Volatile private var libroTxt = ""
    private val multiOps = java.util.concurrent.CopyOnWriteArrayList<OpMulti>()
    private var multiId = 9_000_000_000L
    @Volatile private var multiInfo = ""
    private var multiHoyW = 0; private var multiHoyN = 0
    private fun multiOn() = v6On() && Prefs.getBool(this, "multiOperacion", false)
    private fun multiMax() = Prefs.get(this, "multiMax").toInt().let { if (it in 1..10) it else 3 }
    private fun multiAbiertas() = multiOps.count { !it.hecho }

    /** Intenta abrir una operación más con la decisión de V7 (sin cerrar las que ya están abiertas). */
    private fun multiIntentar(d: MotorV7.Decision, now: Long) {
        val motivo = v7BloqueoModo() ?: (if (!Prefs.autoTrade(this)) "\"Operar automáticamente\" está apagado" else null) ?: v7Ejecucion(d, now, multi = true)
            ?: (if (multiAbiertas() >= multiMax()) "ya hay ${multiMax()} operaciones abiertas" else null)
            ?: (if (topeHit) "tope diario alcanzado" else null)
        if (motivo != null) { multiInfo = "No abrí ${if (d.dir > 0) "▲" else "▼"}: $motivo"; noTradeReasons.addLast(Pair(now, "🔀 $motivo")); return }
        val op = OpMulti(multiId++, d, effHorizonMs(), now)
        op.conc = multiAbiertas(); op.balAntes = balHist.lastOrNull()?.second ?: Double.NaN; op.pago = v6Payout
        if (libroB0.isNaN() && !op.balAntes.isNaN() && multiOps.none { !it.hecho }) { libroB0 = op.balAntes; libroT0 = now - 1 }
        multiOps.add(op)
        v6?.entradaConfirmada(op.id, now, d, lastGoodPrice ?: d.x)   // reserva el turno; si Olymp no la abre se libera
        main.post { multiTap(op) }
    }

    private fun multiFalla(op: OpMulti, why: String) {
        op.abierta = "no"; op.hecho = true; op.motivoFin = why; op.tFin = System.currentTimeMillis()
        bg?.post { v6?.operacionFallida(op.id) }
        multiInfo = "No abrí: $why"; overlay?.setPassThrough(false)
    }

    /** Toca Arriba/Abajo y, medio segundo después, un toque en el centro para cerrar el recuadro de la operación. */
    private fun multiTap(op: OpMulti) {
        val up = op.d.dir > 0; val label = if (up) "ARRIBA" else "ABAJO"
        if (pause.paused(System.currentTimeMillis())) { tapInfo = "No toqué $label: pausa de seguridad"; return false }
        if (emergencia()) { multiFalla(op, "interruptor de emergencia"); return }
        val svc = TapService.instance ?: run { multiFalla(op, "falta el permiso de accesibilidad"); return }
        val pkg = svc.foregroundPackage()
        if (pkg != null && !pkg.lowercase(Locale.US).contains("olymp")) { multiFalla(op, "Olymp no estaba en pantalla"); return }
        val ocrFresh = System.currentTimeMillis() - ocrBtnT < 6_000L
        val r = svc.findButton(up, realH) ?: (if (ocrFresh) (if (up) ocrUp else ocrDown) else null) ?: goodRect(up)
            ?: run { multiFalla(op, "no encontré el botón $label (¿lo tapa el recuadro de otra operación?)"); return }
        overlay?.setPassThrough(true); tarjeta?.ocultarParaToque(); capa?.ocultarParaToque()
        val sent = System.currentTimeMillis()
        svc.tap(r.exactCenterX(), r.exactCenterY()) { ok -> main.post {
            if (!ok) { multiFalla(op, "Android rechazó el toque en $label"); return@post }
            vibrate(up)
            val tt = System.currentTimeMillis() + 300L
            op.tTap = tt; lastTapT = sent
            lat.add("multi: decisión→toque", sent - op.tDec)
            bg?.post { op.entry = lastGoodPrice ?: op.d.x; v6?.actualizarEntrada(op.id, tt, op.entry) }
            multiInfo = "Abrí $label (${MotorV7.nombre(op.d.estrategia)}) · ${multiAbiertas()} abiertas"
            if (Prefs.getBool(this, "multiToqueCentro", true)) {
                main.postDelayed({
                    val cx = realW * (Prefs.get(this, "multiCentroX").toDouble().let { if (it in 5.0..95.0) it else 50.0 } / 100.0)
                    val cy = realH * (Prefs.get(this, "multiCentroY").toDouble().let { if (it in 5.0..95.0) it else 45.0 } / 100.0)
                    svc.tap(cx.toFloat(), cy.toFloat()) { _ -> main.postDelayed({ overlay?.setPassThrough(false) }, 250) }
                }, 650)
            } else main.postDelayed({ overlay?.setPassThrough(false) }, 400)
        } }
    }

    /**
     * Seguimiento individual de cada operación multi (se llama en cada cuadro):
     *  - ¿se abrió? el saldo debe bajar dentro de 5 s (y esa bajada es el monto real de la operación);
     *  - resultado por precio: precio al vencer vs precio de entrada de ESA operación;
     *  - resultado por saldo: subida del saldo al vencer, solo si ninguna otra operación vence o se abre en ese instante
     *    (si no, no se puede atribuir y queda el resultado por precio, marcado como no verificado).
     */
    private fun multiSeguir(now: Long) {
        val m = v6 ?: return
        val bals = synchronized(balHist) { balHist.toList() }
        // 1 · apertura y monto de cada operación (el saldo baja dentro de 5 s)
        for (op in multiOps) {
            if (op.hecho || op.tTap <= 0L) continue
            if (op.entry.isNaN()) op.entry = lastGoodPrice ?: op.d.x
            if (op.abierta == "?" && now > op.tTap + 5_000L) {
                val antes = bals.lastOrNull { it.first < op.tTap - 300 }?.second ?: op.balAntes
                val desp = bals.filter { it.first in (op.tTap + 200)..(op.tTap + 5_000L) }
                if (!antes.isNaN() && desp.isNotEmpty()) {
                    val drop = antes - desp.minOf { it.second }
                    val juntas = multiOps.count { it !== op && it.tTap > 0 && abs(it.tTap - op.tTap) < 5_000L }
                    if (drop > 0.0) { op.abierta = "si"; op.stake = if (juntas == 0) drop else (libroMonto.takeIf { !it.isNaN() } ?: drop / (juntas + 1)); if (juntas == 0) libroMonto = drop }
                    else if (desp.size >= 2) { multiFalla(op, "Olymp no abrió la operación (el saldo no bajó)"); continue }
                }
            }
            val fin = op.tTap + op.vencMs
            if (now >= fin + 1_500L && !op.finEsperando) {
                op.finEsperando = true
                op.exit = m.precioEn(fin) ?: lastGoodPrice ?: Double.NaN
                op.resPrecio = if (op.exit.isNaN() || op.entry.isNaN()) -1 else if (op.exit == op.entry) 2 else if (kotlin.math.sign(op.exit - op.entry).toInt() == op.d.dir) 1 else 0
            }
        }
        // 2 · cuadre con el saldo: cuando el saldo lleva 2 lecturas iguales, sin toques en los últimos 3 s
        val ult = bals.takeLast(2)
        val estable = ult.size == 2 && ult[0].second == ult[1].second && now - lastTapT > 3_000L && ult[1].first > libroT0
        if (estable && !libroB0.isNaN()) {
            val tR = ult[1].first; val b1 = ult[1].second
            val vencidas = multiOps.filter { !it.hecho && it.finEsperando && it.tTap + it.vencMs + 300 < tR }
            val abiertasMonto = multiOps.filter { it.tTap in (libroT0 + 1)..tR && it.abierta != "no" }.sumOf { if (!it.stake.isNaN()) it.stake else libroMonto.takeIf { m0 -> !m0.isNaN() } ?: 0.0 }
            val pend = vencidas.map { LibroMulti.Pend(it.id, if (!it.stake.isNaN()) it.stake else libroMonto.takeIf { m0 -> !m0.isNaN() } ?: 0.0, if (!it.pago.isNaN()) it.pago else v6Payout) }
            val tol = max(1.0, 0.01 * (libroMonto.takeIf { !it.isNaN() } ?: 100.0))
            val cu = LibroMulti.cuadrar(libroB0, b1, abiertasMonto, pend, tol)
            if (vencidas.isNotEmpty() || abs(cu.diferencia) <= tol) {
                for (op in vencidas) {
                    val r = cu.resultados?.get(op.id)
                    if (r != null) { op.resSaldo = r; op.verif = true; op.cuadre = "cuadra con el saldo" }
                    else op.cuadre = if (cu.combinaciones > 1) "saldo ambiguo (${cu.combinaciones} combinaciones)" else String.format(Locale.US, "saldo no cuadra (dif %.2f)", cu.diferencia)
                    op.saldoEsperado = b1
                    multiCerrar(op, now)
                }
                libroTxt = if (cu.resultados != null) String.format(Locale.US, "📒 Saldo cuadrado %.2f → %.2f (%d vencidas)", libroB0, b1, vencidas.size)
                    else String.format(Locale.US, "📒 Saldo sin cuadre exacto (dif %.2f): uso el precio en %d", cu.diferencia, vencidas.size)
                libroB0 = b1; libroT0 = tR
            }
        }
        // 3 · si el saldo no se pudo leer estable en 15 s, se cierra con el precio (no verificado)
        for (op in multiOps) if (!op.hecho && op.finEsperando && now > op.tTap + op.vencMs + 15_000L) { op.cuadre = "sin lectura estable del saldo"; multiCerrar(op, now) }
        if (multiOps.none { !it.hecho } && ult.isNotEmpty() && now - lastTapT > 3_000L) { libroB0 = ult.last().second; libroT0 = ult.last().first }
        multiOps.removeAll { it.hecho && now - it.tFin > 600_000L }
    }

    /** Cierra una operación multi: resultado verificado por saldo si cuadró; si no, por precio. Enseña a V7 por separado. */
    private fun multiCerrar(op: OpMulti, now: Long) {
        val m = v6 ?: return
        val r = if (op.verif) op.resSaldo else op.resPrecio
        val gano: Boolean? = when (r) { 1 -> true; 0 -> false; else -> null }
        try { m.resultadoReal(op.id, now, gano, op.verif && op.abierta == "si", op.entry, if (!op.pago.isNaN()) op.pago else v6Payout) } catch (e: Exception) { }
        op.hecho = true; op.tFin = now
        if (gano != null) { multiHoyN++; if (gano) multiHoyW++ }
        multiInfo = String.format(Locale.US, "%s %s %s · entrada %.4f → %.4f · %s", if (gano == true) "✓" else if (gano == false) "✗" else "=", if (op.d.dir > 0) "▲" else "▼",
            MotorV7.nombre(op.d.estrategia), op.entry, op.exit, if (op.verif) "verificada por saldo" else "por precio (${op.cuadre})")
        multiCsv(op, gano)
    }

    private fun multiCsv(op: OpMulti, gano: Boolean?) {
        try {
            val f = java.io.File(filesDir, "multi_operaciones.csv")
            if (f.exists() && !f.bufferedReader().use { it.readLine() ?: "" }.contains("cuadre")) f.renameTo(java.io.File(filesDir, "multi_operaciones_v73.csv"))
            if (!f.exists()) f.writeText("id,fecha,hora_decision,hora_toque,activo,direccion,estrategia,regimen,vela_s,vencimiento_s,p_calibrada,confianza,precio_decision,precio_entrada,precio_salida,mov_atr,abierta,monto_detectado,resultado_precio,resultado_saldo,verificado,resultado,abiertas_a_la_vez,exploracion,razon,pago,ganancia_si_gana,resultado_monto,cuadre,saldo_tras_cuadre\n")
            val df = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US); val hf = java.text.SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
            fun res(x: Int) = when (x) { 1 -> "gana"; 0 -> "pierde"; 2 -> "empate"; else -> "" }
            val mov = if (op.d.atr > 0 && !op.exit.isNaN() && !op.entry.isNaN()) (op.exit - op.entry) * op.d.dir / op.d.atr else Double.NaN
            f.appendText(listOf(op.id, df.format(java.util.Date(op.tDec)), hf.format(java.util.Date(op.tDec)), hf.format(java.util.Date(op.tTap)), op.d.activo, if (op.d.dir > 0) "SUBE" else "BAJA",
                op.d.estrategia, op.d.regimen, op.d.vela, op.vencMs / 1000, String.format(Locale.US, "%.4f", op.d.p), String.format(Locale.US, "%.3f", op.d.conf),
                op.d.x, op.entry, op.exit, if (mov.isNaN()) "" else String.format(Locale.US, "%.3f", mov), op.abierta, if (op.stake.isNaN()) "" else String.format(Locale.US, "%.2f", op.stake),
                res(op.resPrecio), res(op.resSaldo), if (op.verif) "si" else "no", if (gano == true) "acierto" else if (gano == false) "fallo" else "empate", op.conc,
                if (op.d.exploracion) "si" else "no", "\"" + op.d.razon.replace("\"", "'") + "\"",
                if (op.pago.isNaN()) "" else String.format(Locale.US, "%.2f", op.pago),
                if (op.stake.isNaN() || op.pago.isNaN()) "" else String.format(Locale.US, "%.2f", op.stake * op.pago),
                if (op.stake.isNaN() || gano == null) (if (gano == null && !op.stake.isNaN()) "0.00" else "") else String.format(Locale.US, "%+.2f", if (gano) op.stake * (if (op.pago.isNaN()) v6Payout else op.pago) else -op.stake),
                op.cuadre, if (op.saldoEsperado.isNaN()) "" else String.format(Locale.US, "%.2f", op.saldoEsperado)).joinToString(",") + "\n")
        } catch (e: Exception) { }
    }

    /**
     * V7 · comprobaciones de ejecución antes de crear un dictamen que se toca en Olymp. Devuelve el motivo o null.
     * Olymp en primer plano y botón identificado se comprueban dentro de doTap; aquí: activo, vencimiento, frescura,
     * calidad de lectura y que no haya otra operación abierta.
     */
    private fun v7Ejecucion(d: MotorV7.Decision, now: Long, multi: Boolean = false): String? {
        if (d.dir == 0) return null
        val m = v6 ?: return "motor sin cargar"
        return when {
            assetKey.isEmpty() || assetKey.startsWith("precio ") -> "activo sin identificar: no opero"
            MemoriaV7.limpio(assetKey) != d.activo || m.activo != d.activo -> "el activo cambió desde la decisión"
            assetStatus?.state == DataState.CONTRADICTORIO -> "lecturas contradictorias del activo"
            MotorV7.bucketH((effHorizonMs() / 1000).toInt()) != d.vencS -> "el vencimiento de Olymp (${effHorizonMs() / 1000} s) no coincide con el de la decisión (${d.vencS} s)"
            now - lastGoodT > 2_000L -> "precio sin actualizar hace ${(now - lastGoodT) / 1000} s"
            calidadLectura < (if (aprendiendoDemo()) 0.65 else 0.8) -> String.format(Locale.US, "lectura dudosa (%.0f %%: %s)", calidadLectura * 100, calidadMotivo)
            !multi && (ghosts.activeVerdict() != null || awaitingOlymp.isNotEmpty() || m.riesgo.abierta) -> "ya hay una operación abierta"
            !multi && ciclo.puedeAbrir(now) != null -> "ciclo: " + ciclo.puedeAbrir(now)
            manuales.abierta(now) -> "tienes una operación manual abierta: espero a que venza"
            gestorOn() && gestor.bloqueo() != null -> "gestor: " + gestor.bloqueo() + " (▶ en la tarjeta para otra sesión)"
            toquesSinApertura >= 3 -> "Olymp no abrió los últimos $toquesSinApertura toques: revisa la pantalla (saldo demo, avisos) y toca ▶ en la tarjeta"
            m.sar.cfg.activo && m.sar.estado == SupervisorSAR.Estado.ROJO -> "SAR en pausa roja: no se ejecutan entradas reales"
            System.currentTimeMillis() < pilotoOcupadoHasta -> "el piloto está cambiando la vela/vencimiento en Olymp"
            else -> null
        }
    }

    private fun effHorizonMs(): Long {
        val e = expirySeen
        if (e in 5..300 && System.currentTimeMillis() - expirySeenT < 1_800_000L) return e * 1000L
        return tradeHorizonMs()
    }

    /** v9.31: "reversa" = entra contra el extremo; "sigue" = entra a favor del extremo; "normal" = zona normal. */
    private fun zoneRel(zone: String, dir: Int): String = when {
        zone == ZoneRule.Zone.SOBRECOMPRA.label -> if (dir < 0) "reversa" else if (dir > 0) "sigue" else "normal"
        zone == ZoneRule.Zone.SOBREVENTA.label -> if (dir > 0) "reversa" else if (dir < 0) "sigue" else "normal"
        else -> "normal"
    }

    private fun short30Text(): String {
        fun f(a: IntArray) = if (a[1] == 0) "0/0" else "${a[0]}/${a[1]} ${a[0] * 100 / a[1]} %"
        return "Motor a 30 s (muestras): reversa ${f(s30[0])} · sigue el extremo ${f(s30[1])} · zona normal ${f(s30[2])}" +
            " · vencimiento en uso ${effHorizonMs() / 1000} s" + (if (Prefs.getBool(this, "reversa30", true)) " · filtro 30 s: solo reversa en zona extrema" else " · filtro 30 s apagado") +
            (if (Prefs.getBool(this, "vela10a30", true)) " · a 30 s pide velas de ${Prefs.get(this, "velaMin30").roundToInt()}–${Prefs.get(this, "velaMax30").roundToInt()} s (ahora ${durStatus?.active ?: 0} s)" else "")
    }

    private val expW = IntArray(2); private val expN = IntArray(2)

    /** v9.28: cada operación de 30 s con su resultado real (saldo de Olymp) y el que habría tenido a 60 s (precio). */
    private fun logExpiry(g: Ghost) {
        if (g.tapped && g.olymp == "olymp" && (g.res == 0 || g.res == 1) && (g.res60 == 0 || g.res60 == 1)) {
            expN[0]++; if (g.res == 1) expW[0]++
            expN[1]++; if (g.res60 == 1) expW[1]++
        }
        try {
            val f = java.io.File(filesDir, "vencimientos.csv")
            if (!f.exists()) f.writeText("epoch_ms,activo,tocada,vencimiento_s,direccion,entrada,salida_venc,resultado_venc,fuente_resultado,salida_60s,resultado_60s_precio\n")
            fun r(v: Int) = when (v) { 1 -> "1"; 0 -> "0"; 2 -> "empate"; else -> "" }
            f.appendText(listOf(g.t, g.asset.replace(",", " "), if (g.tapped) "si" else "no", g.horizonMs / 1000, if (g.dir > 0) "SUBE" else "BAJA",
                g.entryUsed, g.exit, r(g.res), if (g.olymp == "olymp") "saldo" else "precio", g.exit60, r(g.res60)).joinToString(",") + "\n")
        } catch (e: Exception) { }
    }

    private fun expiryText(): String = if (effHorizonMs() >= GhostTracker.HORIZON_MS && expN[0] == 0) "" else
        "Vencimiento real ${effHorizonMs() / 1000} s · hoy reales ${expW[0]}/${expN[0]} (saldo) · las mismas a 60 s ${expW[1]}/${expN[1]} (precio)"

    private fun balanceText(): String {
        val m = balSession.money() ?: return "Sesión por saldo de Olymp: esperando dos lecturas de saldo sin operaciones abiertas"
        val u = balSession.units()
        val amt = Prefs.get(this, "montoOperacion").toDouble()
        return String.format(Locale.US, "Sesión por saldo de Olymp: inicio %,.2f · ahora %,.2f · %+,.2f", balSession.startBal, balSession.lastClean, m) +
            (if (u != null) String.format(Locale.US, " = %+.2f montos (≈ %s COP de referencia)", u, String.format(Locale("es", "CO"), "%,.0f", u * amt))
            else " · monto aún sin medir (se mide al abrir la primera operación)") +
            String.format(Locale.US, " · resultados verificados %+.2f u", sessCounted) +
            (if (balMismatch > 0) " · el saldo no cuadró $balMismatch vez(es): se usaron los resultados verificados" else "")
    }

    private fun hourText(): String {
        val m = parseHours()
        if (m.isEmpty()) return "Acierto por horario: aún sin operaciones verificadas"
        val order = listOf("madrugada", "mañana", "tarde", "18-21h", "21-24h")
        return "Acierto por horario: " + order.filter { m.containsKey(it) }.joinToString(" · ") { k -> val a = m[k]!!; "$k ${a[1]}/${a[0]} ${if (a[0] > 0) a[1] * 100 / a[0] else 0} %" }
    }

    /** v9.19: guarda el estado del cambio bloque (se recupera al volver a abrir la app si pasó menos de 1 hora). */
    private fun saveBlocks() {
        try { Prefs.setString(this, "blockState", blocks.save(System.currentTimeMillis())) } catch (e: Exception) { }
    }

    /**
     * v9.19: ¿lo frena algún filtro del usuario? Devuelve el motivo ("" = puede operar) y, si lo frena, anota la fantasma.
     *  - nivel tocado: tiene que haber un nivel con ≥ 1 toque a ≤ 0,7 ATR del precio (2 noches: 69 % vs 49 % sin toques).
     *  - solo zona extrema: no opera en zona normal (2 noches: 4 de 21).
     */
    private fun userFilter(now: Long, price: Double, dir: Int, engine: String): String {
        if (dir == 0) return ""
        val why = ArrayList<String>()
        if (goal.blocked(now, Prefs.getBool(this, "modoMeta", false))) why.add("meta_" + goal.state.name.lowercase(Locale.ROOT))
        if (Prefs.getBool(this, "pausaBrusco", true) && shock.active(now)) why.add("movimiento_brusco")
        if (Prefs.getBool(this, "ciclos", true) && cycle.paused(now)) why.add("ciclo")
        if (pause.paused(now)) why.add(if (pause.stopped) "freno_sesion" else "pausa_" + pause.pauseKind)
        if (Prefs.getBool(this, "termometro", true) && thermo.cold(assetKey, now) == true) why.add("termometro_frio")
        val zoneTxt = zoneRule.zone.label
        if (Prefs.getBool(this, "soloZonaExtrema", true) && zoneRule.zone == ZoneRule.Zone.NORMAL) why.add("zona_normal")
        val rel = levels.relation(price, dir)
        if (Prefs.getBool(this, "nivelTocado", true) && (rel == null || rel.touches < 1 || rel.dist > TOUCHED_MAX_ATR)) why.add("sin_nivel_tocado")
        // v9.27: momentum en contra de la dirección (histórico: 44 % en 53 operaciones; dentro del filtro actual 3 de 8).
        if (Prefs.getBool(this, "momentumContra", true) && lastMom.dir != 0 && lastMom.dir != dir) why.add("momentum_contra")
        // v9.29 · MOVIMIENTO RÁPIDO PREVIO: si en los últimos 30 s el precio ya se movió más de 1 ATR (en cualquier sentido),
        // no entra: llegaría tarde a un tirón que suele devolverse. 536 reales: 59 % / 54 % en las dos mitades con llegada
        // tranquila contra 52 % / 47 % tras un tirón; desde el 29-oct, 48 % contra 21 %.
        if (Prefs.getBool(this, "movRapido", true) && lastAtrPrice > 0) {
            val p30 = priceAt(now - 30_000L)
            val lim = Prefs.get(this, "movRapidoAtr").toDouble().let { if (it > 0) it else 1.0 }
            if (p30 != null && abs(price - p30) > lim * lastAtrPrice) why.add("movimiento_rapido")
        }
        // v9.31 · A 30 s NO SEGUIR EL EXTREMO: con vencimiento menor a 60 s, en zona extrema solo entra en reversa
        // (sobrecompra → BAJA, sobreventa → SUBE). 82 operaciones reales a 30 s: reversa 59 % contra seguir el extremo 42 %;
        // el 31-oct con velas de 10 s: 12 de 17 contra 7 de 15. Funciona también con SIN FILTROS (tiene su propio interruptor).
        if (Prefs.getBool(this, "reversa30", true) && effHorizonMs() < GhostTracker.HORIZON_MS && zoneRel(zoneRule.zone.label, dir) == "sigue") why.add("sigue_extremo_30")
        // VOTOS V1.3: tras un salto brusco (≥ umbral de salto, 3 ATR por defecto) espera unos segundos antes de entrar
        // (editable; 120 s por defecto). El 1-nov las pérdidas de la última hora fueron dentro de esos tirones.
        if (votesOn() && Prefs.getBool(this, "esperaSalto", true) && shock.lastShockT > 0L) {
            val waitMs = (Prefs.get(this, "esperaSaltoSeg").toDouble().let { if (it >= 0) it else 120.0 } * 1000).toLong()
            if (now - shock.lastShockT in 0 until waitMs) why.add("espera_salto")
        }
        // VOTOS V1: si la suma de votos no llega al umbral (o no hay dirección), no opera y mide fantasma.
        if (votesOn() && !banditOn()) {
            val d = lastVote
            val umbral = Prefs.get(this, "umbralVotos").roundToInt().let { if (it in 50..90) it else 55 }
            if (d == null || d.dir == 0 || d.score < umbral) why.add("votos_bajos")
        }
        // v9.32 · A 30 S, VELAS DE 10 S: el 31-oct las velas de 10 s a 30 s ganaron 21 de 36; las de 5 s a 30 s, 2 de 7
        // (perdidas por centavos y que a 60 s se habrían ganado). Con velas de 5 s la zona extrema dura muy poco.
        // Funciona también con SIN FILTROS (tiene su propio interruptor); lo frenado se mide con fantasmas.
        if (Prefs.getBool(this, "vela10a30", true) && effHorizonMs() < GhostTracker.HORIZON_MS) {
            val v = durStatus?.active ?: 0
            val min = Prefs.get(this, "velaMin30").roundToInt().let { if (it > 0) it else 10 }
            val max = Prefs.get(this, "velaMax30").roundToInt().let { if (it >= min) it else min }
            if (v > 0 && (v < min || v > max)) why.add("vela_corta_30")
        }
        // v9.27: en el horario nocturno (23:00–01:59 por defecto, editable) exige más toques en el nivel para operar.
        if (Prefs.getBool(this, "horarioNoche", true) && inNightWindow(now)) {
            val need = Prefs.get(this, "nocheToques").toInt().coerceAtLeast(1)
            if (rel != null && rel.dist <= TOUCHED_MAX_ATR && rel.touches in 1 until need) why.add("noche_pocos_toques")
        }
        if (why.isEmpty()) return ""
        val w = why.joinToString("+")
        if ((!free() || why.contains("sigue_extremo_30") || why.contains("vela_corta_30") || why.contains("votos_bajos") || why.contains("espera_salto")) && filtered.add(now, dir, price, w, zoneTxt, rel?.touches ?: -1, rel?.dist ?: Double.NaN, engine, assetKey)) {
            book.onBlocked(w)
            noTradeReasons.addLast(Pair(now, if (w.startsWith("ciclo")) cycle.waitText(now)
                else if (w.startsWith("movimiento")) shock.waitText(now)
                else if (w.startsWith("meta_")) goal.waitText(now)
                else if (w.startsWith("pausa_") || w.startsWith("freno")) pause.waitText(now)
                else if (w.contains("espera_salto")) "salto brusco del precio: espero ${Prefs.get(this, "esperaSaltoSeg").roundToInt()} s antes de entrar · mido fantasma"
                else if (w.contains("votos_bajos")) "votos: " + (lastVote?.let { voteSummary(it) } ?: "sin datos") + " · no llega al umbral, mido fantasma"
                else if (w.contains("vela_corta_30")) "a 30 s opero solo con velas de ${Prefs.get(this, "velaMin30").roundToInt()}–${Prefs.get(this, "velaMax30").roundToInt()} s: cambia la vela en Olymp · mido fantasma"
                else if (w.contains("sigue_extremo_30")) "a 30 s no sigo el extremo: solo entro en reversa · mido fantasma"
                else if (w.startsWith("termometro")) thermo.text(assetKey, now) else when (w) {
                "zona_normal" -> "zona normal: no opero, mido fantasma"
                "sin_nivel_tocado" -> "sin nivel tocado cerca: no opero, mido fantasma"
                "momentum_contra" -> "momentum en contra: no opero, mido fantasma"
                "movimiento_rapido" -> "el precio se movió fuerte en los últimos 30 s: no entro tarde, mido fantasma"
                "noche_pocos_toques" -> "horario nocturno: pido ${Prefs.get(this, "nocheToques").toInt()}+ toques · mido fantasma"
                else -> "no opero (" + w.replace("_", " ").replace("+", ", ") + "): mido fantasma"
            }))
        }
        return w
    }

    /** v9.27: ¿la hora local está dentro del horario nocturno (desde–hasta, puede cruzar la medianoche)? */
    private fun inNightWindow(now: Long): Boolean {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = now }
        val h = c.get(java.util.Calendar.HOUR_OF_DAY)
        val from = Prefs.get(this, "nocheDesde").toInt().coerceIn(0, 23)
        val to = Prefs.get(this, "nocheHasta").toInt().coerceIn(0, 23)
        return if (from <= to) h in from..to else (h >= from || h <= to)
    }

    /** v9.18: renglones de la tarjeta compacta (etiqueta del motor, bloque + sesión, aciertos de hoy por motor). */
    private fun cardTexts(now: Long, priceNow: Double?): Triple<String, String, String> {
        if (Prefs.getString(this, "metaResetReq") == "1") {
            goal.resetCount(); Prefs.setString(this, "metaResetReq", ""); Prefs.setString(this, "metaEstado", goal.save())
        }
        val act = ghosts.activeVerdict()
        val tag = when {
            act != null && act.engine.contains("momentum") -> "MOMENTUM · " + act.engine.substringAfterLast("_").substringAfterLast(":").uppercase(Locale.ROOT).replace("RACHA", "RACHA ").replace("  ", " ")
            act != null -> "MOTOR"
            lastMom.dir != 0 -> "MOMENTUM · " + lastMom.rule.uppercase(Locale.ROOT).replace("RACHA", "RACHA ")
            else -> "MOTOR"
        }
        val sb = StringBuilder()
        if (Prefs.getBool(this, "cambioBloque", true)) {
            val m = blocks.marks
            sb.append("B${blocks.blockNo} ")
            for (i in 0 until blocks.size) sb.append(if (i < m.size) (if (m[i]) "✅" else "❌") else "○")
            sb.append("  ${blocks.mode.label} · ${blocks.strategy}")
        }
        if (goal.blocked(now, Prefs.getBool(this, "modoMeta", false))) { sb.setLength(0); sb.append(goal.waitText(now) + "  " + goal.cardText(Prefs.get(this, "metaGanancia").toDouble())) }
        else if (Prefs.getBool(this, "pausaBrusco", true) && shock.active(now)) { sb.setLength(0); sb.append(shock.waitText(now)) }
        else if (Prefs.getBool(this, "ciclos", true) && cycle.paused(now)) { sb.setLength(0); sb.append(cycle.waitText(now)) }
        else if (Prefs.getBool(this, "pausaBrusco", true) && shock.armed(now)) sb.append("  ⚡ salto: si pierdo, espero 10 min")
        else if (pause.paused(now)) { sb.setLength(0); sb.append(pause.waitText(now)) }
        else if (Prefs.getBool(this, "termometro", true) && thermo.cold(assetKey, now) == true) { sb.setLength(0); sb.append("🌡 " + thermo.text(assetKey, now).substringAfter(": ")) }
        val totN = sessMomN + sessMotN
        if (Prefs.getBool(this, "ciclos", true)) sb.append("  " + cycle.cardText(Prefs.get(this, "cicloOperaciones").toInt()))
        sb.append("  " + goal.cardText(Prefs.get(this, "metaGanancia").toDouble()))
        if (priceNow != null) levels.nearest(priceNow)?.let { (lv, d) ->
            if (d <= LevelTracker.NEAR_ATR) sb.append(String.format(Locale("es", "CO"), "  · %s%s×%d a %.1f ATR %s", if (lv.price >= priceNow) "R" else "S",
                if (lv.flipped) "↺" else "", lv.touches, d, if (lv.flipped) "volteado" else "original"))
        }
        sb.append("  · niveles " + levels.typeText())
        if (Prefs.getBool(this, "horarioNoche", true) && inNightWindow(now)) sb.append("  · 🌙 pido ${Prefs.get(this, "nocheToques").toInt()}+ toques")
        fun f(w: Int, n: Int) = if (n == 0) "—" else "$w/$n ${w * 100 / n}%"
        val l3 = (if (free()) "🚦 sin filtros · " else "") + if (totN == 0) "Hoy: sin operaciones verificadas aún"
            else "Hoy: Mom. ${f(sessMomW, sessMomN)} · Motor ${f(sessMotW, sessMotN)} · Total ${f(sessMomW + sessMotW, totN)}"
        return Triple(tag, sb.toString().trim(), l3)
    }

    private fun buildTexts(
        res: SignalResult, sc: PriceScale?, priceNow: Double?, priceLabel: String?,
        priceCalc: Double?, payout: Double, payoutAuto: Boolean, candleSec: Double, candleAuto: Boolean,
        dec: Int, now: Long
    ): List<String> {
        fun fp(v: Double) = String.format(Locale.US, "%.${dec}f", v)
        val active = ghosts.activeVerdict()
        val lastV = ghosts.lastResolvedVerdict()
        val showResult = active == null && lastV != null && now - lastV.resolvedAt < 8_000L
        val payoutTxt = "payout ${payout.roundToInt()} %" + if (payoutAuto) "" else " (manual)"
        val lean = if (res.dir > 0) "SUBE" else "BAJA"

        val title: String
        val color: String
        val sub: String
        if (active != null) {
            if (active.shieldBlock) {
                title = if (active.dir > 0) "🛡 PRUEBA SUBE (sin tocar)" else "🛡 PRUEBA BAJA (sin tocar)"
                color = "#FFC54D"
            } else if (active.confirm || active.shortBlock || active.refresh || active.durBlock || active.assetBlock || active.expiryBlock || active.reanBlock || active.zoneBlock) {
                title = if (active.dir > 0) "👻 SUBE · NO OPERAR" else "👻 BAJA · NO OPERAR"
                color = "#9FB0C7"
            } else {
                val vtxt = if (active.horizonMs >= 60_000L) "1 MIN" else "${active.horizonMs / 1000} S"
                title = if (active.dir > 0) "SUBE ↑  $vtxt" else "BAJA ↓  $vtxt"
                color = if (active.dir > 0) "#2FBF8F" else "#F0596B"
            }
            val left = max(0L, (active.t + active.horizonMs - now + 999) / 1000)
            val nowTxt = if (priceNow != null) {
                val winning = (priceNow - active.entry) * active.dir > 0
                "Ahora ${fp(priceNow)} → " + if (winning) "va ganando" else "va perdiendo"
            } else "Ahora: precio sin leer"
            val tapTxt = if (active.shieldBlock) {
                "\n" + shield.status(now)
            } else if (active.zoneBlock) {
                "\nZona extrema: ${active.zoneWhy}"
            } else if (active.reanBlock) {
                "\nReanálisis tras racha ganadora interrumpida: ${rean.lastExplanation}"
            } else if (active.expiryBlock) {
                "\nOlymp está en ${fmtExpiry(active.expirySeen)} y la app espera ${fmtExpiry(Prefs.get(this, "expirySec").roundToInt())}: no se opera"
            } else if (active.assetBlock) {
                "\nActivo sin identificar (${assetStatus?.state?.label ?: "—"}): no se opera. Escríbelo en Ajustes si no lo leo"
            } else if (active.durBlock) {
                "\nDuración de vela no validada (${durStatus?.state?.label ?: "—"}): no se opera hasta confirmarla"
            } else if (active.confirm) {
                "\nConfirmación tras pérdida: faltan $confirmLeft acierto(s) fantasma para volver a operar"
            } else if (active.refresh) {
                "\nRefrescando la lectura del mercado tras 2 pérdidas: vuelve a operar en ${max(0L, (refreshUntil - now) / 1000)} s"
            } else if (active.shortBlock) {
                "\nFiltro corto: el modelo acertó $shortHits de $shortN fantasmas de 30 s del último minuto. No opera."
            } else if (tapInfo.isNotEmpty()) "\n$tapInfo" else ""
            sub = "Prob. ${pct(active.prob)} · entrada ${fp(active.entry)} · vence en ${left}s\n$nowTxt$tapTxt"
        } else if (showResult && lastV != null) {
            val (t, c) = when (lastV.res) {
                1 -> "✓ ACERTÓ" to "#2FBF8F"
                0 -> "✗ FALLÓ" to "#F0596B"
                2 -> "= EMPATE" to "#C9D3E3"
                4 -> "≈ DUDOSO" to "#C9D3E3"
                else -> "· SIN LECTURA" to "#C9D3E3"
            }
            title = t
            color = c
            val dTxt = if (lastV.dir > 0) "SUBE" else "BAJA"
            sub = when (lastV.res) {
                3 -> "No pude leer el precio al vencer"
                4 -> "$dTxt desde ${fp(lastV.entryUsed)} → ${fp(lastV.exit)}: movimiento mínimo, no se cuenta"
                else -> "$dTxt desde ${fp(lastV.entryUsed)} → cerró ${fp(lastV.exit)}"
            }
        } else {
            val nextIn = 15 - (now / 1000) % 15
            if (res.state == "block") {
                title = "NO OPERAR"
                color = "#F2B84B"
            } else {
                title = "Analizando…"
                color = "#C9D3E3"
            }
            val ds = durStatus
            val ast = assetStatus
            val assetWarn = if (assetGate && ast != null && ast.state != DataState.CONFIRMADO && ast.state != DataState.ESTIMADO && ast.state != DataState.MANUAL)
                "\n⚠ ${ast.detail} · el modo Auto no opera" else ""
            val expected = Prefs.get(this, "expirySec").roundToInt()
            val expWarn = if (expirySeen > 0 && now - expirySeenT < 120_000L && expirySeen != expected && expiryAuto(expirySeen))
                "\n⏱ Uso el vencimiento que muestra Olymp: ${fmtExpiry(expirySeen)}" + (if (expirySeen < 18) " ⚠ muy corto: por debajo de 18 s la app casi no alcanza a medir" else "")
            else if (expiryGate && expirySeen > 0 && now - expirySeenT < 120_000L && expirySeen != expected)
                "\n⚠ Vencimiento en Olymp: ${fmtExpiry(expirySeen)} (la app espera ${fmtExpiry(expected)}) · el modo Auto no opera" else ""
            val idleTxt = if (lastOperableT > 0 && now - lastOperableT > 180_000L || lastOperableT == 0L && noTradeReasons.size > 36) {
                val top = noTradeReasons.groupingBy { it.second }.eachCount().entries.sortedByDescending { it.value }.take(2)
                val tot = noTradeReasons.size.coerceAtLeast(1)
                "\nSin operar ${if (lastOperableT > 0) "hace ${(now - lastOperableT) / 60_000} min" else "aún"} · " +
                    top.joinToString(" · ") { "${it.key} ${it.value * 100 / tot} %" }
            } else ""
            val blkTxt = if (!Prefs.getBool(this, "cambioBloque", true)) "" else if (now < blockMsgUntil) "\n▣ $blockMsg"
                else if (blocks.mode != BlockManager.Mode.NORMAL) "\n▣ ${blocks.waitText(now)}" else ""
            val reanTxt = if (rean.suspended) "\n⟳ Reanálisis tras racha interrumpida: ${rean.lastExplanation}"
                else if (now < reanMsgUntil && rean.lastResult.isNotEmpty()) "\n✓ Reanálisis: ${rean.lastResult} · ${rean.lastExplanation}" else ""
            val durWarn = (if (ds != null && !ds.ok) "\n⚠ ${ds.state.label}: ${ds.active} s · el modo Auto no opera" else "") + assetWarn + expWarn + reanTxt + blkTxt + idleTxt
            val blockRisk = res.risks.firstOrNull { it.level == 2 }
            sub = if (!res.ready) {
                "No veo el gráfico (${res.candles} velas) · toca para ver"
            } else if (res.state == "block" && blockRisk != null) {
                // v9.5.2: decir por qué no opera, en vez de dejar solo "NO OPERAR".
                "${blockRisk.title}. ${blockRisk.detail}" + durWarn
            } else {
                val priceTxt = if (priceNow != null) "Precio ${fp(priceNow)}" else "Precio sin leer"
                "Próximo chequeo en ${nextIn}s · inclina $lean ${pct(res.pEst)} (mín ${pct(res.thr)})\n$priceTxt · $payoutTxt" + (if (confirmLeft > 0) "\nModo confirmación: $confirmLeft acierto(s) fantasma antes de operar" else "") +
                    (if (res.patterns.isNotEmpty()) "\nVelas: ${res.patterns}" else "") + (if (now < refreshUntil) "\nRefrescando lectura del mercado: ${(refreshUntil - now) / 1000} s" else "") + "\nFantasmas 30 s último minuto: $shortHits/$shortN" + (if (shortOk) " ✓" else " · no opera aún") + durWarn
            }
        }

        val vt = ghosts.verdicts()
        val st0 = ghosts.samples()
        val ghostTxt = if (vt.second == 0 && st0.second == 0) "Calibrando: los primeros resultados llegan en 60 s"
        else "Dictámenes ${if (vt.second == 0) "–" else "${vt.first} ✓ · ${vt.second - vt.first} ✗ (${pct(vt.first.toDouble() / vt.second)})"} · muestras ${ratio(st0)}"

        val d = StringBuilder()
        if (sc != null) {
            d.append("Eje de precios leído ✓ (${sc.inliers} etiquetas)\n")
            if (priceLabel != null && priceCalc != null) {
                d.append("Precio en pantalla $priceLabel · cierre de vela ${fp(priceCalc)}\n")
            } else if (priceCalc != null) {
                d.append("Cierre de vela ${fp(priceCalc)} (no vi la etiqueta del precio actual)\n")
            }
            val k = abs(sc.b)
            if (res.ready) {
                val proj = res.projPx * k
                val from = priceNow ?: priceCalc
                val projTxt = if (from != null) " (de ${fp(from)} a ${fp(from + proj)})" else ""
                d.append("Proyección 1 min: ${if (proj >= 0) "+" else ""}${fp(proj)}$projTxt\n")
                d.append("Volatilidad: ATR ${fp(res.atrPx * k)} · vela actual ${fp(res.lastRangePx * k)} · ${String.format(Locale.US, "%.1f", res.volRatio)}× normal\n")
            }
        } else {
            d.append("⚠ No pude leer el eje de precios: las fantasmas están en pausa.\n")
        }
        assetStatus?.let { d.append("Activo: ${it.name ?: "—"} · ${it.state.label}" + (if (it.source.isNotEmpty()) " (${it.source})" else "") + "\n") }
        payoutStatus?.let { d.append("Payout: ${it.value.roundToInt()} % · ${it.state.label} (${it.source})" + (if (payoutState.zeroShown) " · la barra de Olymp muestra 0 %" else "") + "\n") }
        if (expirySeen > 0) d.append("Vencimiento en Olymp: ${fmtExpiry(expirySeen)}\n")
        d.append("Rachas reales verificadas: ganadas ${rean.winStreak} (máx ${rean.maxWinStreak}) · perdidas ${rean.lossStreak} (máx ${rean.maxLossStreak}) · reanálisis ${rean.activations}" +
            (if (rean.lastResult.isNotEmpty()) " · último: ${rean.lastResult}" else "") + "\n")
        val ma = lastMatch
        if (ma == null) {
            val an = assetStatus?.name
            if (an != null) d.append("Patrones parecidos: poca memoria de este activo (${PatternMemory.count(an, durStatus?.active ?: 5, System.currentTimeMillis())} de ${PatternMemory.MIN_CANDIDATES} necesarios)\n")
        }
        ma?.let { m ->
            d.append(String.format(Locale.US, "Patrón conocido ahora: %d parecidos (%d de operaciones) de %d en memoria · subieron %.0f %% [%.0f–%.0f %%] · similitud media %.0f %% (similitud ≠ probabilidad; en pruebas no predijo mejor que el azar)\n",
                m.n, m.nReal, PatternMemory.size(), m.pUp * 100, m.ciLo * 100, m.ciHi * 100, m.meanSim * 100))
        }
        if (Prefs.getBool(this, "cambioBloque", true)) d.append("CAMBIO BLOQUE: " + blocks.status(System.currentTimeMillis()) + "\n")
        if (blocks.lastAnalysis.isNotEmpty()) d.append("Último análisis de errores: ${blocks.lastAnalysis}\n")
        // v9.18: niveles fijos (solo se miden y se muestran; no deciden operaciones).
        lastGoodPrice?.let { p0 ->
            val vis = levels.visible(p0)
            if (vis.isNotEmpty()) d.append("Niveles fijos: " + vis.joinToString(" · ") { "${it.kind}${if (it.flipped) "↺" else ""} ${fp(it.price)} ×${it.touches}" } + "\n")
        }
        d.append(levels.statsText() + (if (Prefs.getBool(this, "nivelTocado", true)) " · filtro NIVEL TOCADO activo" else " (informativo)") + "\n")
        d.append(filtered.text() + "\n")
        d.append(goal.status(System.currentTimeMillis(), goalCfg()) + "\n")
        d.append(pause.status(System.currentTimeMillis()) + "\n")
        d.append("Ciclos: ${if (Prefs.getBool(this, "ciclos", true)) "encendidos" else "apagados"} · ${cycle.cardText(Prefs.get(this, "cicloOperaciones").toInt())} · ciclos completados ${cycle.cycles} · pruebas perdidas ${cycle.probeFails}\n")
        d.append("Movimientos bruscos (≥ ${String.format(Locale.US, "%.1f", shock.threshold)} ATR en 60 s) hoy: ${shock.count} · pausas por perder con salto: ${shock.pauses}" + (if (shock.active(System.currentTimeMillis())) " · " + shock.waitText(System.currentTimeMillis()) else "") + "\n")
        d.append(thermo.text(assetKey, System.currentTimeMillis()) + (if (Prefs.getBool(this, "termometro", true)) "" else " (termómetro apagado: solo informa)") + "\n")
        d.append(hourText() + "\n")
        // ---- v9.28 ----
        d.append(balanceText() + "\n")
        expiryText().let { if (it.isNotEmpty()) d.append(it + "\n") }
        d.append(short30Text() + "\n")
        d.append(AutoSave.lastMsg + "\n")
        d.append(tm.text() + (if (tm.preloaded > 0) " · alimentada con ${tm.preloaded} s de sesiones anteriores" else "") + "\n")
        d.append(PreSession.report + "\n")
        val hsec = (effHorizonMs() / 1000).toInt()
        d.append("🔥 Racha fantasma (últimos resultados en sombra, este escenario): " + rachaText() + "\n")
        d.append("🎯 Estrategias (${if (banditOn()) "selector encendido" else "selector apagado"}, escenario ${regimeNow.label}, aprendido ${bandit.learned} en esta sesión): " + bandit.text(hsec, regimeNow) + "\n")
        if (votesOn()) {
            val hs = (effHorizonMs() / 1000).toInt()
            d.append("🗳 Motor de votos a ${if (hs < 60) 30 else 60} s · umbral ${Prefs.get(this, "umbralVotos").roundToInt()} · aprendido con ${voteEng.learned30} muestras a 30 s y ${voteEng.learned60} a 60 s en esta sesión\n")
            d.append("Pesos (acierto de cada voto): " + voteEng.text(hs) + "\n")
            lastVote?.let { d.append("Ahora: " + voteSummary(it) + "\n") }
        }
        if (free()) d.append("🚦 SIN FILTROS: zona, nivel tocado, momentum, horario nocturno y termómetro no frenan (se anotan en cada operación)\n")
        if (Prefs.getBool(this, "modoExploracion", true)) d.append("MODO EXPLORACIÓN: ningún filtro detiene las operaciones; se registran para medirlos\n")
        d.append(MomentumCandidate.status(lastPayoutUsed, durStatus?.active ?: 5) + (if (lastMom.dir != 0) " · ahora: ${if (lastMom.dir > 0) "SUBE" else "BAJA"} (${lastMom.rule})" else "") + "\n")
        if (lossDiags.isNotEmpty()) d.append("Pérdidas reales de la sesión: " + lossDiags.entries.joinToString(" · ") { "${it.key.replace('_', ' ')} ${it.value}" } + "\n")
        d.append("Imágenes del gráfico: ${ChartImages.labeled} etiquetadas esta sesión\n")
        d.append("Memoria: ${PatternMemory.size()} patrones (${PatternMemory.baseCount} de tus grabaciones) · observados en vivo esta sesión: $liveStored\n")
        d.append("Zona: ${zoneRule.status()}" + (if (zoneRule.inverseCount > 0) " · inversas ${zoneRule.inverseWins}/${zoneRule.inverseCount}" else "") +
            (if (accountSeen.isNotEmpty()) " · cuenta $accountSeen" else "") + "\n")
        if (lastOverlay) d.append("Marca de operación de Olymp detectada y quitada del gráfico\n")
        if (!lastPCal.isNaN()) {
            val cls = when (lastDecClass) {
                "A" -> "ventaja estimada positiva"
                "B" -> "dirección estimada, ventaja NO demostrada"
                "C" -> "información insuficiente"
                else -> "error técnico o datos no válidos"
            }
            d.append("Última señal · probabilidad calibrada (experimental) ${pct(lastPCal)} · esperanza ${String.format(Locale.US, "%+.1f", lastEvCal * 100)} % · $cls\n")
        }
        if (System.currentTimeMillis() < cusumAlertUntil) d.append("⚠ Detector de deterioro (CUSUM): el acierto real cayó de forma sostenida. Solo es un aviso; no cambia nada solo\n")
        val dsd = durStatus
        d.append("Velas de ${candleSec.roundToInt()} s · ${dsd?.state?.label ?: "—"} (${dsd?.source ?: ""}) · ${res.horizon} velas = 1 min\n")
        if (dsd != null) d.append(dsd.detail).append('\n')
        if (res.ready) {
            d.append("Velas: " + (if (res.patterns.isNotEmpty()) res.patterns else "sin patrón claro") + "\n")
            d.append("Fuerza ${GhostTracker.BUCKETS[res.bucket]} · modelo base ${pct(res.pModel)} · con aprendizaje ${pct(res.pEst)} · constancia ${pct(lastConsist)}\n")
            res.features.sortedByDescending { abs(it.value * it.weight) }.take(4).forEach {
                val arrow = when {
                    it.value > 0.1 -> "↑ "
                    it.value < -0.1 -> "↓ "
                    else -> "· "
                }
                d.append(arrow).append(it.name).append(": ").append(it.detail).append('\n')
            }
        }
        if (res.ready && res.pEst >= res.thr && res.hold.isNotEmpty()) {
            d.append(
                when (res.hold) {
                    "sesgo" -> "⚠ La inclinación viene solo del sesgo aprendido; los indicadores no la respaldan, así que no opera.\n"
                    "plano" -> "⚠ Mercado plano: con velas tan pequeñas el resultado lo decide el ruido. No opera.\n"
                    "contra" -> "⚠ Lo aprendido apunta al lado contrario de los indicadores. No opera hasta que coincidan.\n"
                    "tendencia" -> "⚠ El dictamen iría contra la tendencia del último minuto. No opera.\n"
                    else -> "⚠ El movimiento esperado en 1 min es muy pequeño (menos de 0,2 ATR). No opera.\n"
                }
            )
        }
        if (volExtra > 0) {
            d.append("⚠ Volatilidad ${String.format(Locale.US, "%.1f", volRegime)}× la de los últimos 5 min: exige +${(volExtra * 100).roundToInt()} % más.\n")
        }
        if (assetKey.isNotEmpty() && learnKey.isNotEmpty()) d.append("Aprendizaje: $learnKey\n")
        res.risks.filter { it.level > 0 }.forEach {
            d.append(if (it.level == 2) "⛔ " else "⚠ ").append(it.title).append(". ").append(it.detail).append('\n')
        }

        val st = StringBuilder()
        st.append(Learner.summary()).append('\n')
        if (olympMatch + olympFixed > 0) st.append("Resultados verificados con el saldo de Olymp: ${olympMatch + olympFixed} · la lectura de precio se equivocó en $olympFixed\n")
        else if (balHist.isEmpty()) st.append("⚠ No veo el saldo de la cuenta: deja visible la barra superior de Olymp\n")
        if (Learner.penalty > 0.004) st.append("Exigencia extra +${(Learner.penalty * 100).roundToInt()} % por fallos recientes\n")
        st.append("Acierto por fuerza: ")
        for (b in 0..3) {
            val (w, n) = ghosts.bucketTotals(b)
            st.append(GhostTracker.BUCKETS[b]).append(' ').append(if (n == 0) "–" else "$w/$n")
            if (b < 3) st.append(" · ")
        }
        st.append("\nCuando dice SUBE: ").append(ratio(ghosts.dirTotals(1)))
        st.append(" · cuando dice BAJA: ").append(ratio(ghosts.dirTotals(-1)))
        val marks = ghosts.lastMarks(10)
        if (marks.isNotEmpty()) st.append("\nÚltimos dictámenes: ").append(marks)
        val (mw, ml) = engine.manualStats()
        if (mw + ml > 0) st.append("\nTus operaciones: $mw ganadas · $ml perdidas")

        val info = StringBuilder()
        info.append("Velas leídas: ${res.candles}\n")
        info.append(if (sc != null) "Eje de precios: ✓ ${sc.inliers} etiquetas\n" else "Eje de precios: no leído\n")
        info.append(if (priceNow != null) "Precio actual: ${fp(priceNow)}\n" else "Precio actual: —\n")
        info.append("Payout: ${payout.roundToInt()} %" + (if (payoutAuto) " (leído en pantalla)" else " (manual)") + "\n")
        info.append("Velas de ${candleSec.roundToInt()} s · ${durStatus?.state?.label ?: "—"}" + (if (candleAuto) " · última lectura de pantalla ${candleRead} s" else " · la pantalla no la ha mostrado") + "\n")
        info.append("Versión $appVersion · sesión $sessionId\n")
        info.append(ghostTxt).append('\n')
        val svc = TapService.instance
        info.append("Toques automáticos: " + (if (svc == null) "permiso de accesibilidad sin activar" else "permiso activo") +
            (if (Prefs.autoTrade(this)) " · modo AUTO encendido" else " · modo AUTO apagado") + "\n")
        val upR = a11yUp ?: ocrUp
        val dnR = a11yDown ?: ocrDown
        info.append("Botón Arriba: " + (if (upR == null) "no encontrado" else "(${upR.centerX()}, ${upR.centerY()})" + if (a11yUp != null) " por accesibilidad" else " por OCR") + "\n")
        info.append("Botón Abajo: " + (if (dnR == null) "no encontrado" else "(${dnR.centerX()}, ${dnR.centerY()})" + if (a11yDown != null) " por accesibilidad" else " por OCR"))
        if (tapInfo.isNotEmpty()) info.append("\nÚltimo toque: $tapInfo")

        return listOf(title, color, sub, ghostTxt, d.toString().trim(), info.toString(), st.toString())
    }

    private fun drawDebug(px: IntArray, w: Int, h: Int, r: Reading, mask: Rect?, sc: PriceScale?): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        val c = Canvas(bmp)
        val p = Paint()
        p.style = Paint.Style.STROKE
        p.strokeWidth = 3f
        p.color = Color.YELLOW
        c.drawRect(r.region, p)
        p.strokeWidth = 2f
        p.color = Color.CYAN
        for (k in r.candles) {
            c.drawRect(k.x0 - 1f, k.highY - 1f, k.x1 + 1f, k.lowY + 1f, p)
        }
        if (sc != null) {
            for (l in sc.labels) {
                p.color = when {
                    l.highlight && l.inlier -> Color.WHITE
                    l.inlier -> Color.GREEN
                    else -> Color.RED
                }
                c.drawRect(l.box, p)
            }
        }
        if (mask != null) {
            p.color = Color.MAGENTA
            c.drawRect(mask, p)
        }
        p.strokeWidth = 5f
        for ((rr, col) in listOf(Pair(a11yUp ?: ocrUp, Color.GREEN), Pair(a11yDown ?: ocrDown, Color.RED))) {
            if (rr == null) continue
            val cx = rr.exactCenterX() * w / realW
            val cy = rr.exactCenterY() * h / realH
            p.color = col
            c.drawCircle(cx, cy, 22f, p)
            c.drawLine(cx - 30f, cy, cx + 30f, cy, p)
            c.drawLine(cx, cy - 30f, cx, cy + 30f, p)
        }
        return bmp
    }

    private fun vibrate(up: Boolean) {
        try {
            val v = getSystemService(Vibrator::class.java) ?: return
            val pattern = if (up) longArrayOf(0, 120, 80, 120) else longArrayOf(0, 320)
            v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (e: Exception) {
        }
    }

    override fun onDestroy() {
        try { tarjeta?.quitar(); tarjeta = null; capa?.quitar(); capa = null } catch (e: Exception) { }
        try { java.io.File(filesDir, "escaner.json").writeText(escaner.toJson().toString()) } catch (e: Exception) { }
        try { java.io.File(filesDir, "cerebro.json").writeText(cerebro.toJson().toString()) } catch (e: Exception) { }
        try { java.io.File(filesDir, "vida.json").writeText(vida.toJson().toString())
            java.io.File(filesDir, "alma.md").writeText(Alma.texto("V8.5 SUPERVIVENCIA", vida, compuerta, ciclo, v6Payout, System.currentTimeMillis())) } catch (e: Exception) { }
        running = false
        bg?.removeCallbacksAndMessages(null)
        Recorder.flush(this)
        // VOTOS V1.1: al detener, se guarda lo aprendido y todos los reportes (también la grabación y los patrones).
        if (stateLoaded) try { Prefs.setString(this, "votosStats", voteEng.save()) } catch (e: Exception) { }
        try { v6?.let { AlmacenV7.guardar(applicationContext, it) } } catch (e: Exception) { }
        try { ocrExec.shutdown() } catch (e: Exception) { }
        // V2.3: el modo aprendizaje nunca queda encendido para la siguiente sesión.
        try { Prefs.setBool(this, "modoAprendizaje", false) } catch (e: Exception) { }
        saveSession()
        if (stateLoaded && book.hasActivity()) try {
            val hsec = (effHorizonMs() / 1000).toInt()
            book.writeBoleta(this, "Estrategias: " + bandit.text(hsec, regimeNow) + "\nVotos: " + voteEng.text(hsec) + "\n" + PreSession.report.lines().lastOrNull { it.startsWith("→") }.orEmpty() + "\n")
        } catch (e: Exception) { }
        try { saveBlocks() } catch (e: Exception) { }
        val actx = applicationContext
        saveExec.execute { try { AutoSave.save(actx, true) } catch (e: Exception) { } }
        saveExec.shutdown()
        try { vdisplay?.release() } catch (e: Exception) { }
        try { reader?.close() } catch (e: Exception) { }
        val mp = projection
        projection = null
        try { mp?.stop() } catch (e: Exception) { }
        overlay?.hide()
        vision?.hide()
        overlay = null
        val pr = prices
        prices = null
        bg?.post { pr?.close() }
        thread?.quitSafely()
        a11yHandler?.removeCallbacksAndMessages(null)
        a11yThread?.quitSafely()
        lastInfo = "Detenido"
        super.onDestroy()
    }
}
