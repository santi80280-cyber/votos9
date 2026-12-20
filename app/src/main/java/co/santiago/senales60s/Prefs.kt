package co.santiago.senales60s

import android.content.Context

/** Ajustes guardados en el teléfono. Las zonas del gráfico van en % de la pantalla. */
data class Config(
    val payout: Double,
    val autoPayout: Boolean,
    val minConf: Double,
    val candleSec: Double,
    val autoZone: Boolean,
    val top: Double,
    val bottom: Double,
    val left: Double,
    val right: Double
)

object Prefs {
    private const val NAME = "cfg2"

    /** Campos numéricos editables. */
    val DEFAULTS = linkedMapOf(
        "payout" to 85f,
        "minConf" to 0f,
        "candleSec" to 5f,
        "confirmK" to 0f,
        "shortMinV2" to 0f,
        "refreshMin" to 2f,
        "bigLossAtr" to 2f,
        "frenoSesion" to 0f,
        "montoOperacion" to 50000f,
        "frenoSesionPesos" to 150000f,
        "cicloOperaciones" to 8f,
        "cicloPausaMin" to 5f,
        "saltoAtr" to 3f,
        "movRapidoAtr" to 1f,
        "velaMin30" to 10f,
        "velaMax30" to 15f,
        "umbralVotos" to 55f,
        "aciertoMinimo" to 53f,
        "escanerPiso" to 56f,
        "vidaPresupuesto" to 6f,
        "gsMeta" to 3f, "gsTope" to 3f, "gsLockPct" to 70f, "gsLockN" to 8f, "gsMinPerd" to 2f, "gsRacha" to 3f, "gsChurnN" to 20f, "gsChurnPct" to 55f, "cerebroUmbral" to 55f,
        "vidaExplora" to 10f,
        "vidaLatMs" to 2000f,
        "exploracionPct" to 20f,
        "activoMinTranquilo" to 53f,
        "activoMinBrusco" to 55f,
        "activoEsperaMax" to 180f,
        "rachaPausaSeg" to 180f,
        "pausaDosSeg" to 120f,
        "esperaResultadoSeg" to 5f,
        "fantasmaVolteoSeg" to 10f,
        "vaivenPausaSeg" to 240f,
        "topeDiarioPct" to 5f,
        "reboteMin" to 1f,
        "reboteMax" to 3f,
        "escudoPico" to 2f,
        "escudoDevuelve" to 1.5f,
        "escudoPerdida" to 3f,
        "escudoDescansoMin" to 10f,
        "rachaMuestras" to 5f,
        "rachaAciertos" to 4f,
        "esperaSaltoSeg" to 120f,
        "nocheDesde" to 23f,
        "nocheHasta" to 1f,
        "nocheToques" to 2f,
        "metaGanancia" to 600000f,
        "metaPerdidaCiclo" to 150000f,
        "metaPausaMin" to 60f,
        "perdidaPausaMin" to 30f,
        "perdidaTrasMeta" to 150000f,
        "v6Confianza" to 70f,
        "v6Muestras" to 20f,
        "v7PerdidaDia" to 8f,
        "v7OpsDia" to 40f,
        "v7PerdidaDiaDemo" to 60f,
        "v7OpsDiaDemo" to 300f,
        "multiMax" to 3f,
        "multiCentroX" to 50f,
        "multiCentroY" to 45f,
        "expirySec" to 60f,
        "reanalysisWins" to 2f,
        "top" to 21f,
        "bottom" to 50f,
        "left" to 5f,
        "right" to 79f
    )

    val LABELS = mapOf(
        "v6Confianza" to "V6 · confianza mínima (%) para operar en cuenta real: probabilidad de que el acierto aprendido supere el equilibrio del pago (recomendado 70)",
        "v6Muestras" to "V6 · muestras mínimas por contexto antes de operar en cuenta real (recomendado 20)",
        "v7PerdidaDia" to "V7 · pérdida máxima del día en montos (unidades): al llegar, deja de operar hasta mañana (recomendado 8)",
        "v7OpsDia" to "V7 · operaciones máximas por día (recomendado 40)",
        "v7PerdidaDiaDemo" to "V7 · DEMO · pérdida máxima del día en montos (0 = sin límite; recomendado 60)",
        "v7OpsDiaDemo" to "V7 · DEMO · operaciones máximas por día (0 = sin límite; recomendado 300)",
        "multiMax" to "MULTI-OPERACIÓN · operaciones abiertas a la vez (1 a 10; recomendado 3)",
        "multiCentroX" to "MULTI-OPERACIÓN · toque para cerrar el recuadro: posición horizontal en % del ancho (50 = centro)",
        "multiCentroY" to "MULTI-OPERACIÓN · toque para cerrar el recuadro: posición vertical en % del alto (45 = un poco arriba del centro)",
        "payout" to "Payout de respaldo (%), si no se puede leer en pantalla",
        "minConf" to "Confianza mínima (%). 0 = automática según el payout",
        "candleSec" to "Duración de cada vela (s) que usas en Olymp. Se usa si la pantalla no la muestra; sin confirmarla (pantalla o ritmo de las velas) el modo Auto no opera",
        "confirmK" to "Tras una pérdida real: dictámenes fantasma ganadores antes de volver a operar (0 = desactivado, 1 o 2)",
        "refreshMin" to "Tras 2 pérdidas reales seguidas: minutos de pausa para refrescar la lectura del mercado (0 = desactivado)",
        "frenoSesionPesos" to "FRENO DE SESIÓN (COP): deja de operar si la sesión pierde esta cantidad (0 = apagado). Sigue aprendiendo",
        "cicloOperaciones" to "CICLOS: operaciones reales por ciclo antes de la pausa",
        "cicloPausaMin" to "CICLOS: minutos de pausa al terminar el ciclo y tras cada prueba perdida",
        "esperaSaltoSeg" to "ESPERA TRAS SALTO (VOTOS): segundos sin entrar después de un movimiento brusco del precio (120 = recomendado; 0 = no espera)",
        "rachaMuestras" to "RACHA FANTASMA: cuántos resultados recientes en sombra mira por estrategia (5 = recomendado)",
        "rachaAciertos" to "RACHA FANTASMA: cuántos de esos tienen que haber acertado para proponer operar (4 = recomendado)",
        "activoMinTranquilo" to "MODO ACTIVO · acierto mínimo de una estrategia en tranquilo/vaivén/tendencia (%) (53 = recomendado; más bajo = opera más)",
        "activoMinBrusco" to "MODO ACTIVO · acierto mínimo de la líder en escenario brusco (%) (55 = recomendado)",
        "reboteMin" to "REBOTE MEDIDO · movimiento mínimo en el último minuto, en velas (1 = recomendado): opera contra movimientos de al menos este tamaño; menos que eso es mercado plano",
        "reboteMax" to "REBOTE MEDIDO · movimiento máximo en 30 s, en velas (3 = recomendado): no opera contra caídas o subidas más fuertes que esto",
        "escudoPico" to "ESCUDO · ganancia que activa el cuidado (montos): con este pico de ganancia en la sesión, el escudo empieza a proteger lo ganado (2 = recomendado)",
        "escudoDevuelve" to "ESCUDO · cuánto deja devolver del pico (montos) antes de pasar a operaciones de prueba (1.5 = recomendado; usa el mayor entre esto y el 40 % del pico)",
        "escudoPerdida" to "ESCUDO · pérdida de sesión (montos) que lo pone a cuidar aunque no haya ganancia previa (3 = recomendado)",
        "escudoDescansoMin" to "ESCUDO · minutos de respiro tras 3 regresos fallidos seguidos (10 = recomendado; sigue leyendo y vuelve solo)",
        "topeDiarioPct" to "TOPE DIARIO (% del saldo en pantalla): si el saldo cae este % frente al primer saldo del día, deja de operar hasta mañana (5 = recomendado)",
        "vaivenPausaSeg" to "PAUSA DE VAIVÉN (s): tiempo leyendo el mercado y midiendo fantasmas cuando detecta vaivén, antes de volver a operar (240 = 4 min)",
        "fantasmaVolteoSeg" to "FANTASMA DE VOLTEO (s): cuánto dura la operación fantasma antes de decidir si la real va volteada o normal (10 por defecto; 30 = igual a una operación)",
        "esperaResultadoSeg" to "ESPERA TRAS RESULTADO (s): segundos leyendo velas y precio después de conocer si ganó o perdió, antes de la siguiente decisión (5 por defecto)",
        "pausaDosSeg" to "PAUSA TRAS 2 PÉRDIDAS SEGUIDAS (s), volteadas o no, en aprendizaje y normal (120 = 2 min)",
        "rachaPausaSeg" to "RACHA PROTEGIDA · espera si la operación volteada también pierde (s) (180 = recomendado; simulado: 120–180 lo mejor)",
        "activoEsperaMax" to "MODO ACTIVO · espera máxima sin operar (s): pasado este tiempo el mínimo baja 2 puntos y al doble 4, nunca por debajo del equilibrio del pago + 1 punto (180 = recomendado)",
        "exploracionPct" to "EXPLORACIÓN DEL SELECTOR (%): cuando la estrategia líder quiere operar, este porcentaje de veces prueba otra para seguir comprobándolas (20 = recomendado; 0 = siempre la líder)",
        "gsMeta" to "GESTOR · META de la sesión en unidades: al llegar, para con alarma para asegurar la ganancia (3 = recomendado)",
        "gsTope" to "GESTOR · TOPE de pérdida de la sesión en unidades: al llegar (y con al menos 2 pérdidas), para con alarma (3 = recomendado)",
        "gsLockPct" to "GESTOR · COSECHA: si el acierto de la sesión llega a este % ... (70 = recomendado)",
        "gsLockN" to "GESTOR · ... con al menos estas operaciones, para y suena la alarma (8 = recomendado)",
        "gsMinPerd" to "GESTOR · pérdidas que siempre acepta antes de pensar en parar (2 = recomendado)",
        "gsRacha" to "GESTOR · RACHA: al juntar estas ganadas seguidas, cosecha y para con alarma (3 = recomendado, 0 = apagado)",
        "gsChurnN" to "GESTOR · SIN VENTAJA: tras estas operaciones... (20 = recomendado)",
        "gsChurnPct" to "GESTOR · ...si el acierto va por debajo de este %, para: evita el 50/50 eterno (55 = recomendado)",
        "cerebroUmbral" to "CEREBRO · confianza mínima (%) con la que se mide el semáforo de cada mercado (55 = recomendado)",
        "vidaPresupuesto" to "VIDA · presupuesto diario en unidades de apuesta. Cada pérdida real lo gasta (saldo normal → bajo → crítico → cero); en cero no se ejecuta nada hasta el día siguiente (6 = recomendado)",
        "vidaExplora" to "VIDA · exploraciones demo por hora: entradas SIN agente aprobado, solo con agentes que aún no están refutados (su acierto máximo creíble supera el equilibrio). 0 = estricto (solo operaciones validadas); 10 = recomendado en demo",
        "vidaLatMs" to "VIDA · demora (ms) con la que se mide cada apuesta en sombra, para no medir con un precio que el bot no alcanzaría (2000 = recomendado)",
        "escanerPiso" to "ESCÁNER · AUTO opera solo si la señal tiene al menos este acierto MEDIDO (%) al vencimiento que tenga Olymp (56 = recomendado; 54 = más operaciones; 60 = más selectivo)",
        "aciertoMinimo" to "ACIERTO MÍNIMO DEL SELECTOR (%): la estrategia elegida opera solo si su acierto sorteado supera este valor (53 = recomendado; más alto = más cuidadoso)",
        "umbralVotos" to "UMBRAL DE VOTOS: puntaje mínimo (50–90) para operar con el motor de votos. 55 = equilibrado; más alto = más cuidadoso y menos operaciones",
        "velaMax30" to "VELA MÁXIMA A 30 S: vela más larga permitida a 30 s (15 = recomendado desde V4.3: con velas de 15 s y vencimiento de 17–19 s el acierto real fue 59 % en 51 operaciones)",
        "velaMin30" to "VELA MÍNIMA A 30 S: cuando operas a 30 s, solo opera si la vela de Olymp es de al menos estos segundos (10 = recomendado)",
        "movRapidoAtr" to "MOVIMIENTO RÁPIDO: no entra si en los últimos 30 s el precio se movió más de estos ATR (1 = recomendado)",
        "saltoAtr" to "MOVIMIENTO BRUSCO: tamaño del salto en 60 s (en ATR) que cuenta como brusco. Antes 2 (demasiado sensible); recomendado 3",
        "nocheDesde" to "HORARIO NOCTURNO: hora de inicio (0–23)",
        "nocheHasta" to "HORARIO NOCTURNO: última hora incluida (0–23). Con 23 y 1 cubre de 23:00 a 01:59",
        "nocheToques" to "HORARIO NOCTURNO: toques mínimos del nivel para operar en ese horario",
        "montoOperacion" to "Monto interno por operación (COP) para el conteo de ganancia. No cambia lo que se opera ni la lectura",
        "metaGanancia" to "Meta de ganancia del ciclo (COP). Al llegar cuenta una meta alcanzada",
        "metaPerdidaCiclo" to "MODO META: pérdida del ciclo (COP) que hace parar",
        "metaPausaMin" to "MODO META: minutos de pausa al alcanzar la meta",
        "perdidaPausaMin" to "MODO META: minutos de pausa tras la pérdida del ciclo",
        "perdidaTrasMeta" to "MODO META: pérdida (COP) después de una meta que para DEFINITIVAMENTE hasta reiniciar",
        "frenoSesion" to "Freno de sesión en montos (solo se usa si el freno en COP está en 0)",
        "bigLossAtr" to "Pausa de refresco también tras UNA pérdida real grande: tamaño mínimo en ATR (0 = desactivado)",
        "expirySec" to "Vencimiento que usas en Olymp (s): 20 recomendado (18–30 permitido). Las operaciones reales usan este vencimiento (resultado por saldo); con 30 s cada una se mide también a 60 s por precio. Filtros y aprendizaje siguen a 60 s. Si Olymp muestra otro, avisa y no opera",
        "reanalysisWins" to "Reanálisis: ganadas verificadas seguidas que, si las corta una pérdida, activan la revisión del mercado (0 = desactivado)",
        "shortMinV2" to "Filtro corto: acierto mínimo (%) de las fantasmas de 30 s del último minuto para operar (0 = desactivado)",
        "top" to "Zona manual: borde superior (% de la pantalla)",
        "bottom" to "Zona manual: borde inferior (%)",
        "left" to "Zona manual: borde izquierdo (%)",
        "right" to "Zona manual: borde derecho (%)"
    )

    /**
     * Migración única a la v9.5: la v9.4 tenía 15 s como respaldo y "Guardar ajustes" lo dejaba guardado aunque
     * el usuario no lo hubiera elegido. El uso habitual es con velas de 5 s, así que un 15 heredado pasa a 5.
     * Si el usuario usa otra duración, puede cambiarla en Ajustes y se respeta.
     */
    fun migrate(ctx: Context) {
        val sp = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        if (sp.getBoolean("mig95", false)) return
        val e = sp.edit()
        if (sp.contains("candleSec") && sp.getFloat("candleSec", 5f) == 15f) e.putFloat("candleSec", 5f)
        e.putBoolean("mig95", true).apply()
    }

    fun get(ctx: Context, key: String): Float =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getFloat(key, DEFAULTS[key] ?: 0f)

    fun set(ctx: Context, key: String, value: Float) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putFloat(key, value).apply()
    }

    fun getString(ctx: Context, key: String, def: String = ""): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString(key, def) ?: def

    fun setString(ctx: Context, key: String, value: String) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString(key, value).apply()
    }

    fun getBool(ctx: Context, key: String, def: Boolean = true): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getBoolean(key, def)

    /** El modo automático arranca apagado; el usuario lo enciende. */
    fun autoTrade(ctx: Context): Boolean = getBool(ctx, "autoTrade", false)

    fun setBool(ctx: Context, key: String, value: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putBoolean(key, value).apply()
    }

    fun config(ctx: Context): Config = Config(
        payout = get(ctx, "payout").toDouble(),
        autoPayout = getBool(ctx, "autoPayout"),
        minConf = get(ctx, "minConf").toDouble(),
        candleSec = get(ctx, "candleSec").toDouble(),
        autoZone = getBool(ctx, "autoZone"),
        top = get(ctx, "top").toDouble(),
        bottom = get(ctx, "bottom").toDouble(),
        left = get(ctx, "left").toDouble(),
        right = get(ctx, "right").toDouble()
    )
}
