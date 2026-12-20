package co.santiago.senales60s

import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

/**
 * V7 · PROTECCIÓN DEL CAPITAL. Está FUERA del modelo predictivo: ninguna probabilidad, modo de aprendizaje ni
 * exploración puede saltarse estos límites. El monto nunca se sube para recuperar pérdidas (la app no cambia el monto).
 *
 * Límites (por día, se reinician a medianoche):
 *  - pérdida máxima del día (en unidades de monto),
 *  - número máximo de operaciones,
 *  - protección de ganancia: tras ganar [protegerDesde] unidades, se detiene si devuelve la mitad,
 *  - racha: tras [rachaMax] pérdidas seguidas, pausa de [pausaMin] minutos,
 *  - volatilidad extrema (régimen caos) y cambio de régimen reciente (espera [velasTrasCambio] velas),
 *  - pago mínimo, una sola operación abierta y separación mínima entre entradas (evita duplicados).
 */
class RiesgoV7 {
    class Cfg {
        var perdidaMaxDia = 8.0; var opsMaxDia = 40; var protegerDesde = 5.0; var devolverMax = 0.5
        /** V7.15 · CUIDAR LA GANANCIA DE UNA RACHA: con [rachaGanadoraMin] o más ganadas seguidas, la primera pérdida
         *  pausa las entradas [pausaRachaS] s (el análisis, la sombra y lo simulado siguen). La racha vuelve a contar
         *  desde cero después. 0 = apagado. */
        var rachaGanadoraMin = 3; var pausaRachaS = 120
        /** V7.16 · REGLA DE PARADA tras la pausa de la racha: al volver, si pierde 2 seguidas espera [esperaUltimaS] s,
         *  hace UNA operación más y, si también la pierde, el bot SE DETIENE (no opera hasta que tú lo reanudes). */
        var paradaTrasRacha = true; var esperaUltimaS = 120
        /** V7.22 · fantasma mínima tras detectar cambio de mercado (s) y máxima antes de retomar igual (s). */
        var cambioMinS = 180; var cambioMaxS = 300   // V8.0.1: 3–5 min (antes 5–10)
        var rachaMax = 3; var pausaMin = 15; var velasTrasCambio = 2; var payoutMin = 0.80; var separacionS = 20
        /** Operaciones abiertas a la vez (1 normal; más en el modo multi-operación). */
        var maxAbiertas = 1
    }
    val cfg = Cfg()
    var dia = ""; private set
    var pnl = 0.0; private set
    var pico = 0.0; private set
    var ops = 0; private set
    var ganadas = 0; private set
    var racha = 0; private set
    /** V7.15: ganadas seguidas y fin de la pausa que cuida la ganancia de la racha. */
    var rachaGanadas = 0; private set
    var pausaRachaHasta = 0L; private set
    var pausaRachaMotivo = ""; private set
    var pausaHasta = 0L; private set
    /** V7.16: 0 normal · 1 vigilando tras la pausa de la racha · 2 última oportunidad (tras esperar 2 min). */
    var fasePost = 0; private set
    var perdidasPost = 0; private set
    /** V7.16: motivo de la parada ("" = no está parado). Solo se quita con Reiniciar (o apagando el interruptor). */
    var parado = ""; private set
    var paradoT = 0L; private set
    /** V7.16: cuenta las paradas para que el servicio avise una sola vez con alarma. */
    var paradasN = 0; private set
    /** V7.22: inicio de la fantasma por cambio de mercado (0 = no está) y su motivo. */
    var cambioDesde = 0L; private set
    var cambioMotivo = ""; private set
    var cambiosN = 0; private set
    fun iniciarCambio(t: Long, motivo: String) { if (cambioDesde > 0L) return
        cambioDesde = t; cambioMotivo = motivo; cambiosN++; evento(t, "cambio_mercado", t + cfg.cambioMinS * 1000L, motivo) }
    fun terminarCambio(t: Long, motivo: String) { if (cambioDesde == 0L) return
        evento(t, "retoma", 0L, motivo); cambioDesde = 0L; cambioMotivo = "" }
    /** V7.16: aviso de eventos (pausas, espera, parada) para el registro del recorrido: (t, tipo, hasta, detalle). */
    @Transient var alEvento: ((Long, String, Long, String) -> Unit)? = null
    fun eventoExterno(t: Long, tipo: String, hasta: Long, det: String) = evento(t, tipo, hasta, det)
    private fun evento(t: Long, tipo: String, hasta: Long, det: String) { try { alEvento?.invoke(t, tipo, hasta, det) } catch (e: Exception) { } }
    var ultimaEntrada = 0L; private set
    /** Vencimiento (+2 min de margen) de cada operación abierta: si el resultado nunca llega, el turno se libera solo. */
    private val abiertasHasta = ArrayList<Long>()
    fun abiertasEn(t: Long): Int = synchronized(abiertasHasta) { abiertasHasta.removeAll { it <= t }; abiertasHasta.size }
    val abierta: Boolean get() = abiertasEn(System.currentTimeMillis()) > 0
    val abiertaHasta: Long get() = synchronized(abiertasHasta) { abiertasHasta.maxOrNull() ?: 0L }
    var paradaDia = ""; private set

    private fun hoy(t: Long) = java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(java.util.Date(t))
    private fun rodar(t: Long) { val d = hoy(t); if (d != dia) { dia = d; pnl = 0.0; pico = 0.0; ops = 0; ganadas = 0; racha = 0; pausaHasta = 0L; paradaDia = ""; rachaGanadas = 0; pausaRachaHasta = 0L; fasePost = 0; perdidasPost = 0 } }  // V7.16: "parado" NO se borra al cambiar de día: se reanuda a mano

    /** Motivo por el que NO se puede operar ahora, o null si se puede. */
    fun bloqueo(t: Long, payout: Double, regimen: String, velasDesdeCambio: Int): String? {
        rodar(t); paradaDia = ""
        return when {
            // V7.5: los límites se evalúan SIEMPRE con la configuración actual (antes quedaban "pegados" todo el día y
            // sobrevivían al reinicio aunque se cambiaran los topes). 0 = sin límite.
            cfg.paradaTrasRacha && parado.isNotEmpty() -> "⛔ PARADO para proteger el saldo: $parado. Para seguir: botón Reiniciar (o apaga el interruptor de la regla de parada)".also { paradaDia = it }
            cfg.perdidaMaxDia > 0 && -pnl >= cfg.perdidaMaxDia -> "Límite diario de pérdida alcanzado (${fmt(pnl)} u de −${fmt(cfg.perdidaMaxDia)})".also { paradaDia = it }
            cfg.opsMaxDia > 0 && ops >= cfg.opsMaxDia -> "Límite de ${cfg.opsMaxDia} operaciones del día".also { paradaDia = it }
            pico >= cfg.protegerDesde && pnl <= pico * (1 - cfg.devolverMax) -> "Protección de ganancia: llegó a +${fmt(pico)} u y devolvió la mitad".also { paradaDia = it }
            t < pausaHasta -> "Pausa tras ${cfg.rachaMax} pérdidas seguidas: ${(pausaHasta - t) / 60_000 + 1} min"
            cambioDesde > 0L -> "🔄 Cambió el mercado: ${cambioMotivo} · en fantasma ${(t - cambioDesde) / 1000} s para redefinir la personalidad (mín. ${cfg.cambioMinS / 60} min)"
            t < pausaRachaHasta -> "🛡 Cuidando la ganancia: $pausaRachaMotivo · vuelvo a operar en ${(pausaRachaHasta - t + 999) / 1000} s (sigo leyendo y aprendiendo)"
            abiertasEn(t) >= cfg.maxAbiertas -> if (cfg.maxAbiertas <= 1) "Ya hay una operación abierta" else "Ya hay ${cfg.maxAbiertas} operaciones abiertas"
            t - ultimaEntrada < cfg.separacionS * 1000L -> "Separación mínima entre operaciones (${cfg.separacionS} s)"
            payout < cfg.payoutMin -> "Pago ${(payout * 100).roundToInt()} % bajo el mínimo de ${(cfg.payoutMin * 100).roundToInt()} %"
            regimen == "caos" -> "Volatilidad extrema: fuera del mercado"
            velasDesdeCambio < cfg.velasTrasCambio -> "El régimen acaba de cambiar: espero ${cfg.velasTrasCambio} velas"
            else -> null
        }
    }

    /** V7.5: "Reiniciar" del día: contadores en cero (no borra memoria ni aprendizaje). */
    /** V7.21 · reanudar después de una parada (lo decide el motor si las fantasmas lo justifican y el interruptor lo permite). */
    fun reanudarAuto(t: Long, motivo: String) { if (parado.isEmpty()) return
        evento(t, "reanuda", 0L, motivo); parado = ""; paradaDia = ""; fasePost = 0; perdidasPost = 0 }
    fun reiniciarDia() { pnl = 0.0; pico = 0.0; ops = 0; ganadas = 0; racha = 0; pausaHasta = 0L; paradaDia = ""; rachaGanadas = 0; pausaRachaHasta = 0L
        if (parado.isNotEmpty()) evento(System.currentTimeMillis(), "reanuda", 0L, "reanudado con Reiniciar")
        fasePost = 0; perdidasPost = 0; parado = ""; synchronized(abiertasHasta) { abiertasHasta.clear() } }
    fun limpiarParada() { paradaDia = "" }
    fun entrada(t: Long, vencS: Int = 300) { rodar(t); ultimaEntrada = t; synchronized(abiertasHasta) { abiertasHasta.add(t + vencS * 1000L + 120_000L) }; ops++ }
    private fun cerrarUna() { synchronized(abiertasHasta) { if (abiertasHasta.isNotEmpty()) abiertasHasta.removeAt(abiertasHasta.indices.minByOrNull { abiertasHasta[it] }!!) } }
    /** Resultado de una operación (monto en unidades; pago en fracción). Empate: no cuenta en la racha. */
    fun resultado(t: Long, gano: Boolean?, monto: Double, payout: Double) {
        rodar(t); cerrarUna()
        if (gano == null) return
        if (gano) { pnl += monto * payout; ganadas++; racha = 0; rachaGanadas++
            // V7.16: ganó al volver de la pausa (o en la última oportunidad) → vuelve a lo normal
            if (fasePost != 0) { evento(t, "recupera", 0L, if (fasePost == 2) "ganó la operación tras la espera: sigue normal" else "ganó al volver de la pausa: sigue normal"); fasePost = 0; perdidasPost = 0 }
        } else {
            pnl -= monto; racha++; if (cfg.rachaMax > 0 && racha >= cfg.rachaMax) { pausaHasta = t + cfg.pausaMin * 60_000L; racha = 0 }
            when {
                // V7.16: última oportunidad perdida → SE DETIENE (prefiere parar a cualquier otra cosa)
                cfg.paradaTrasRacha && fasePost == 2 -> {
                    parado = "perdió 2 seguidas al volver de la pausa y también la operación tras esperar ${cfg.esperaUltimaS / 60} min"
                    paradoT = t; paradasN++; fasePost = 0; perdidasPost = 0
                    evento(t, "parada", 0L, parado)
                }
                cfg.paradaTrasRacha && fasePost == 1 -> {
                    perdidasPost++
                    if (perdidasPost >= 2) {
                        pausaRachaHasta = t + cfg.esperaUltimaS * 1000L
                        pausaRachaMotivo = "perdió 2 seguidas al volver de la pausa: espero ${cfg.esperaUltimaS / 60} min y hago una más (si la pierde, me detengo)"
                        fasePost = 2
                        evento(t, "espera_ultima", pausaRachaHasta, pausaRachaMotivo)
                    }
                }
                // V7.15: venía de 3 o más ganadas seguidas y esta se perdió → pausa corta para no devolver la ganancia
                cfg.rachaGanadoraMin > 0 && rachaGanadas >= cfg.rachaGanadoraMin -> {
                    pausaRachaHasta = t + cfg.pausaRachaS * 1000L
                    pausaRachaMotivo = "perdió después de $rachaGanadas ganadas seguidas"
                    evento(t, "pausa_racha", pausaRachaHasta, pausaRachaMotivo)
                    if (cfg.paradaTrasRacha) { fasePost = 1; perdidasPost = 0 }
                }
            }
            rachaGanadas = 0
        }
        pico = max(pico, pnl)
    }
    fun liberar() { cerrarUna() }
    fun estado(t: Long): String { rodar(t)
        return String.format(Locale.US, "Hoy: %d ops · %d ganadas · %+.2f u (máx −%.0f u, %d ops)%s", ops, ganadas, pnl, cfg.perdidaMaxDia, cfg.opsMaxDia,
            if (paradaDia.isNotEmpty()) " · ⛔ $paradaDia" else if (t < pausaHasta) " · ⏸ pausa"
            else if (t < pausaRachaHasta) (if (fasePost == 2) " · ⏳ espera ${(pausaRachaHasta - t + 999) / 1000} s y hace una más" else " · 🛡 pausa ${(pausaRachaHasta - t + 999) / 1000} s tras cortar racha")
            else if (fasePost == 2) " · ⚠ última oportunidad: si pierde, se detiene"
            else if (fasePost == 1) " · 👀 vigilando tras la pausa ($perdidasPost/2 pérdidas)"
            else if (cfg.rachaGanadoraMin > 0 && rachaGanadas > 0) " · racha $rachaGanadas ganada${if (rachaGanadas > 1) "s" else ""}" else "") }
    private fun fmt(x: Double) = String.format(Locale.US, "%.2f", x)

    fun toJson(): JSONObject = JSONObject().put("dia", dia).put("pnl", pnl).put("pico", pico).put("ops", ops).put("ganadas", ganadas)
        .put("racha", racha).put("pausaHasta", pausaHasta).put("parada", paradaDia)
        .put("rachaG", rachaGanadas).put("pausaRacha", pausaRachaHasta).put("pausaRachaM", pausaRachaMotivo)
        .put("cambioDesde", cambioDesde).put("cambioM", cambioMotivo).put("fasePost", fasePost).put("perdPost", perdidasPost).put("parado", parado).put("paradoT", paradoT).put("paradasN", paradasN)
    fun fromJson(o: JSONObject) { dia = o.optString("dia"); pnl = o.optDouble("pnl", 0.0).takeIf { it.isFinite() } ?: 0.0; pico = o.optDouble("pico", 0.0).takeIf { it.isFinite() } ?: 0.0
        ops = o.optInt("ops"); ganadas = o.optInt("ganadas"); racha = o.optInt("racha"); pausaHasta = o.optLong("pausaHasta"); paradaDia = ""
        rachaGanadas = o.optInt("rachaG"); pausaRachaHasta = o.optLong("pausaRacha"); pausaRachaMotivo = o.optString("pausaRachaM")
        cambioDesde = o.optLong("cambioDesde"); cambioMotivo = o.optString("cambioM"); if (cambioDesde > 0 && System.currentTimeMillis() - cambioDesde > 3_600_000L) cambioDesde = 0L
        fasePost = o.optInt("fasePost"); perdidasPost = o.optInt("perdPost"); parado = o.optString("parado"); paradoT = o.optLong("paradoT"); paradasN = o.optInt("paradasN") }
}
