package co.santiago.senales60s

import java.util.Locale
import kotlin.math.max

/**
 * V4.2 · 🛡 ESCUDO DE GANANCIAS (activable con un interruptor).
 *
 * Cuida lo ganado SIN detener la app: cuando hay que cuidar, las señales siguientes se toman como "operación de prueba"
 * (no se toca Olymp; se mide con el precio) y la app vuelve sola a operar real cuando las pruebas salen bien.
 *
 * Estados:
 *  - REAL      → opera normal.
 *  - VERIFICA  → tras UNA pérdida real: la siguiente señal va de prueba. Si la prueba gana, vuelve a real de inmediato;
 *                si pierde, hace una prueba más y vuelve (máximo [verifyMax] pruebas).
 *  - CUIDA     → se activa cuando (a) ya había ganancia (pico ≥ [peakA] montos) y se devolvió max([giveB], [frac] × pico),
 *                (b) la sesión va ≤ −[lossL] montos desde el último punto de partida, o (c) [streak] pérdidas reales seguidas.
 *                Sigue de prueba hasta acertar 2 de las últimas 3 (3 de 4 si ya falló un regreso), máximo [maxShadow] pruebas.
 *                Al volver, el punto de partida se fija en el saldo actual: lo ganado queda como piso.
 *  - DESCANSO  → si al volver pierde la primera real 3 veces seguidas (3 regresos fallidos), respira [restMin] minutos
 *                (sigue leyendo y aprendiendo) y vuelve solo.
 *
 * Todo en "montos" (1 pérdida = −1; 1 ganancia = +payout). No cambia el monto ni usa martingala.
 */
class ProfitShield {
    enum class Mode(val label: String) { REAL("operando"), VERIFY("verificando"), GUARD("cuidando"), REST("descanso") }

    var peakA = 2.0; var giveB = 1.5; var frac = 0.4; var lossL = 3.0
    var streak = 3; var verifyMax = 2; var maxShadow = 8; var restMin = 10

    var pnl = 0.0; private set
    var base = 0.0; private set
    var peak = 0.0; private set
    var mode = Mode.REAL; private set
    var level = 0; private set
    var reason = ""; private set
    var realN = 0; private set
    var shadowN = 0; private set
    private var probation = false
    private var lossRun = 0
    private var winRun = 0
    private var verifyLeft = 0
    private val shadows = ArrayList<Boolean>()
    private var restUntil = 0L

    @Synchronized
    fun reset() {
        pnl = 0.0; base = 0.0; peak = 0.0; mode = Mode.REAL; level = 0; reason = ""; realN = 0; shadowN = 0
        probation = false; lossRun = 0; winRun = 0; verifyLeft = 0; shadows.clear(); restUntil = 0L
    }

    /** ¿La próxima señal se opera en real? (false = va de prueba o está en descanso). */
    @Synchronized
    fun allowReal(now: Long): Boolean {
        if (mode == Mode.REST && now >= restUntil) {
            mode = Mode.REAL; base = pnl; peak = pnl; level = 1; probation = true; lossRun = 0
            reason = "vuelvo tras el descanso"
        }
        return mode == Mode.REAL
    }

    /** En descanso no se toman ni pruebas. */
    @Synchronized
    fun resting(now: Long): Boolean = mode == Mode.REST && now < restUntil

    private fun guard(why: String) { mode = Mode.GUARD; shadows.clear(); reason = why }

    /** Resultado de una operación REAL. units = +payout si ganó, −1 si perdió. */
    @Synchronized
    fun onReal(win: Boolean, units: Double, now: Long) {
        pnl += units; realN++
        if (pnl > peak) peak = pnl
        if (win) {
            lossRun = 0; winRun++; probation = false
            if (winRun >= 2) level = 0
            reason = ""
            return
        }
        lossRun++; winRun = 0
        if (probation) {
            level++
            if (level >= 3) { mode = Mode.REST; restUntil = now + restMin * 60_000L; reason = "3 regresos fallidos: respiro $restMin min"; return }
            guard("el regreso falló: pido más pruebas"); return
        }
        val gain = peak - base
        when {
            gain >= peakA && peak - pnl >= max(giveB, frac * gain) -> guard(String.format(Locale.US, "cuido la ganancia (pico %+.1f, voy %+.1f)", peak, pnl))
            pnl - base <= -lossL -> guard(String.format(Locale.US, "la sesión va %+.1f: bajo el ritmo", pnl - base))
            lossRun >= streak -> guard("$lossRun pérdidas seguidas")
            verifyMax > 0 -> { mode = Mode.VERIFY; verifyLeft = verifyMax; reason = "perdí una: verifico con una prueba" }
        }
    }

    /** Resultado de una operación de PRUEBA (no tocada). */
    @Synchronized
    fun onShadow(win: Boolean, now: Long) {
        shadowN++
        when (mode) {
            Mode.VERIFY -> {
                verifyLeft--
                if (win || verifyLeft <= 0) { mode = Mode.REAL; reason = if (win) "la prueba ganó: vuelvo a real" else "vuelvo a real" }
            }
            Mode.GUARD -> {
                shadows.add(win)
                val (need, of) = needOf()
                if (shadows.takeLast(of).count { it } >= need || shadows.size >= maxShadow) {
                    mode = Mode.REAL; base = pnl; peak = pnl; probation = true; lossRun = 0
                    reason = "pruebas bien: vuelvo a real con el piso en ${fmt(pnl)}"
                }
            }
            else -> {}
        }
    }

    private fun needOf(): Pair<Int, Int> = if (level == 0) Pair(2, 3) else Pair(3, 4)
    private fun fmt(v: Double) = String.format(Locale.US, "%+.1f", v)

    @Synchronized
    fun status(now: Long): String {
        val head = "🛡 Escudo · sesión ${fmt(pnl)} (pico ${fmt(peak)}) · "
        return head + when (mode) {
            Mode.REAL -> "operando real" + (if (probation) " · a prueba: si pierdo esta, vuelvo a cuidar" else "") +
                (if (peak - base >= peakA) String.format(Locale.US, " · piso %+.1f", peak - max(giveB, frac * (peak - base))) else "")
            Mode.VERIFY -> "perdí una → próxima señal de PRUEBA (sin tocar)"
            Mode.GUARD -> { val (need, of) = needOf(); "CUIDANDO: $reason · pruebas ${shadows.takeLast(of).count { it }}/$need (de $of) · ${shadows.size}/$maxShadow" }
            Mode.REST -> "DESCANSO ${((restUntil - now + 59_999L) / 60_000L).coerceAtLeast(0)} min · sigo leyendo y vuelvo solo"
        }
    }

    @Synchronized
    fun save(): String = listOf(pnl, base, peak, mode.ordinal, level, if (probation) 1 else 0, lossRun, winRun, verifyLeft, restUntil, realN, shadowN,
        shadows.joinToString("") { if (it) "1" else "0" }).joinToString(";")

    @Synchronized
    fun load(s: String): Boolean = try {
        val q = s.split(";")
        if (q.size < 13) false else {
            pnl = q[0].toDouble(); base = q[1].toDouble(); peak = q[2].toDouble(); mode = Mode.values()[q[3].toInt()]; level = q[4].toInt()
            probation = q[5] == "1"; lossRun = q[6].toInt(); winRun = q[7].toInt(); verifyLeft = q[8].toInt(); restUntil = q[9].toLong()
            realN = q[10].toInt(); shadowN = q[11].toInt(); shadows.clear(); q[12].forEach { shadows.add(it == '1') }
            true
        }
    } catch (e: Exception) { false }
}
