package co.santiago.senales60s

import java.util.Locale
import kotlin.math.abs

/**
 * V8.5 · CICLO DE VIDA DE UNA OPERACIÓN (máquina de estados por identificador único).
 *
 *   PROPUESTA → (RECHAZADA) | INTENTO → ABIERTA → CERRADA
 *                              └→ FALLIDA (el toque no abrió nada en Olymp)
 *                              └→ INCIERTA (no se pudo confirmar la apertura o el cierre a tiempo)
 *
 * Reglas (las del prompt de auditoría):
 *  · Solo una operación CERRADA que antes estuvo ABIERTA (apertura confirmada en Olymp) cuenta como ejecutada,
 *    modifica el saldo ejecutado y puede entrenar como resultado verificado.
 *  · Un intento sin apertura confirmada (FALLIDA o INCIERTA) NO es ganancia ni pérdida ejecutada.
 *  · No se abre otra operación mientras exista una INTENTO, ABIERTA o INCIERTA vigente (evita duplicados).
 *  · Cada transición queda en ciclo.csv con su hora (señal, toque, confirmación, liquidación).
 * Lógica pura (sin Android).
 */
class Ciclo {

    enum class E { PROPUESTA, RECHAZADA, INTENTO, ABIERTA, CERRADA, FALLIDA, INCIERTA }

    class Reg(val id: String, val ruta: String, val dir: Int, val tProp: Long) {
        var estado = E.PROPUESTA
        var tIntento = 0L; var tApertura = 0L; var tCierre = 0L
        var vencS = 0
        var gano: Boolean? = null
        var verificado = false
        var aperturaConfirmada = false
        var detalle = ""
        /** Solo esto cuenta como operación ejecutada. */
        val ejecutada get() = estado == E.CERRADA && aperturaConfirmada
    }

    companion object {
        const val CAB = "epoch_ms,id,ruta,direccion,estado,detalle"
        const val TOPE_INTENTO_S = 60L          // un toque sin apertura confirmada en 60 s pasa a INCIERTA
        const val HOLGURA_CIERRE_S = 120L       // abierta que no cierra a vencimiento + 120 s pasa a INCIERTA
        const val BLOQUEO_INCIERTA_S = 180L     // una INCIERTA bloquea nuevas aperturas este tiempo
    }

    private val regs = LinkedHashMap<String, Reg>()
    val logs = java.util.concurrent.ConcurrentLinkedQueue<String>()

    var propuestas = 0; private set
    var rechazadas = 0; private set
    var intentos = 0; private set
    var aperturas = 0; private set
    var cierres = 0; private set
    var fallidas = 0; private set
    var inciertas = 0; private set
    var ganadas = 0; private set
    var perdidas = 0; private set
    var empates = 0; private set
    var bloqueoMs = 0L; private set
    private var bloqueadoDesde = 0L

    private fun log(t: Long, r: Reg, det: String) { r.detalle = det
        logs.add("$t,${r.id},${r.ruta},${r.dir},${r.estado},${det.replace(',', ';')}") }

    fun reg(id: String): Reg? = regs[id]
    fun todos(): List<Reg> = regs.values.toList()

    fun proponer(id: String, t: Long, ruta: String, dir: Int, vencS: Int = 0): Reg? {
        if (regs.containsKey(id)) return null                      // sin duplicados
        val r = Reg(id, ruta, dir, t); r.vencS = vencS; regs[id] = r; propuestas++
        if (regs.size > 400) regs.remove(regs.keys.first())
        log(t, r, "propuesta"); return r
    }
    fun rechazar(id: String, t: Long, motivo: String) { val r = regs[id] ?: return; if (r.estado != E.PROPUESTA) return
        r.estado = E.RECHAZADA; rechazadas++; log(t, r, "rechazo: $motivo") }

    fun intento(id: String, t: Long, vencS: Int = 0) { val r = regs[id] ?: return
        if (r.estado != E.PROPUESTA) return
        r.estado = E.INTENTO; r.tIntento = t; if (vencS > 0) r.vencS = vencS; intentos++; log(t, r, "toque enviado") }

    fun apertura(id: String, t: Long) { val r = regs[id] ?: return
        if (r.estado != E.INTENTO && r.estado != E.INCIERTA) return
        if (r.estado == E.INCIERTA) inciertas = (inciertas - 1).coerceAtLeast(0)
        r.estado = E.ABIERTA; r.aperturaConfirmada = true; r.tApertura = t; aperturas++; log(t, r, "apertura confirmada en Olymp") }

    /** El toque no abrió nada (Olymp no mostró la operación). No es ganancia ni pérdida. */
    fun fallida(id: String, t: Long, motivo: String) { val r = regs[id] ?: return
        if (r.estado != E.INTENTO && r.estado != E.INCIERTA) return
        if (r.estado == E.INCIERTA) inciertas = (inciertas - 1).coerceAtLeast(0)
        r.estado = E.FALLIDA; fallidas++; r.tCierre = t; log(t, r, "intento sin apertura: $motivo") }

    /**
     * Liquidación. Devuelve true solo si cuenta como operación ejecutada (hubo apertura confirmada).
     * Si no la hubo, el intento queda INCIERTA (si aún no se sabe) y no toca saldo ni entrenamiento.
     */
    fun cierre(id: String, t: Long, gano: Boolean?, verificado: Boolean): Boolean { val r = regs[id] ?: return false
        if (r.estado == E.CERRADA) return r.ejecutada                         // ya liquidada: sin duplicar
        if (!r.aperturaConfirmada) { if (r.estado == E.INTENTO) { r.estado = E.INCIERTA; inciertas++; bloqueadoDesde = t }
            log(t, r, "cierre SIN apertura confirmada: no cuenta"); return false }
        r.estado = E.CERRADA; r.tCierre = t; r.gano = gano; r.verificado = verificado; cierres++
        if (verificado && gano != null) { if (gano) ganadas++ else perdidas++ } else empates++
        log(t, r, "cierre ${if (gano == true) "ganada" else if (gano == false) "perdida" else "sin resultado"} ${if (verificado) "verificada con saldo" else "NO verificada"}")
        return true
    }

    /** Pasa a INCIERTA lo que lleva demasiado sin confirmarse. Llamar cada pocos segundos. */
    fun revisar(t: Long) {
        for (r in regs.values) {
            if (r.estado == E.INTENTO && t - r.tIntento > TOPE_INTENTO_S * 1000L) { r.estado = E.INCIERTA; inciertas++; bloqueadoDesde = t; log(t, r, "sin apertura en ${TOPE_INTENTO_S}s: INCIERTA") }
            else if (r.estado == E.ABIERTA && t - r.tApertura > (r.vencS.coerceAtLeast(30) + HOLGURA_CIERRE_S) * 1000L) { r.estado = E.INCIERTA; inciertas++; bloqueadoDesde = t; log(t, r, "abierta sin cierre: INCIERTA") }
        }
    }

    /** ¿Se puede abrir otra? No mientras haya INTENTO / ABIERTA vigentes ni una INCIERTA reciente. */
    fun puedeAbrir(t: Long): String? {
        revisar(t)   // una operación vencida sin confirmar pasa a INCIERTA antes de decidir
        for (r in regs.values) {
            when (r.estado) {
                E.INTENTO -> if (t - r.tIntento <= TOPE_INTENTO_S * 1000L) return "operación ${r.id} con toque enviado y sin confirmar"
                E.ABIERTA -> if (t - r.tApertura <= (r.vencS.coerceAtLeast(30) + HOLGURA_CIERRE_S) * 1000L) return "operación ${r.id} abierta"
                E.INCIERTA -> if (t - bloqueadoDesde <= BLOQUEO_INCIERTA_S * 1000L) { return "operación ${r.id} incierta (se espera su resolución)" }
                else -> {}
            }
        }
        return null
    }

    /** Resumen con denominadores explícitos. */
    fun resumen(): String = String.format(Locale.US,
        "propuestas %d · rechazadas %d · intentos %d · aperturas confirmadas %d · cierres %d (ganadas %d, perdidas %d, sin resultado %d) · fallidas %d · inciertas %d",
        propuestas, rechazadas, intentos, aperturas, cierres, ganadas, perdidas, empates, fallidas, inciertas)

    /** Acierto con denominador explícito: solo operaciones ejecutadas y verificadas. */
    fun acierto(): Pair<Int, Int> = ganadas to (ganadas + perdidas)

    fun sinConfirmarDesde(t: Long) = abs(t - bloqueadoDesde)
}

/** V8.5 · VALIDACIÓN DE LECTURAS: escala, saltos anómalos y antigüedad. */
object ValidadorLectura {
    /** El precio de entrada que Olymp muestra debe estar cerca del precio visto: más de maxAtr ATR de diferencia es una lectura errónea (p. ej. 7575,0000 frente a 7562,58 = 34 ATR). */
    fun entradaCreible(olymp: Double, visto: Double, atr: Double, maxAtr: Double = 8.0): Boolean {
        if (olymp.isNaN()) return true
        if (!olymp.isFinite() || !visto.isFinite() || visto <= 0.0) return false
        val ref = if (atr > 0.0) atr else abs(visto) * 0.0005
        return abs(olymp - visto) <= maxAtr * ref
    }
    /** Salto de precio entre dos lecturas consecutivas demasiado grande para ser real. */
    fun saltoAnomalo(previo: Double, ahora: Double, atr: Double, maxAtr: Double = 12.0): Boolean =
        atr > 0.0 && previo.isFinite() && ahora.isFinite() && abs(ahora - previo) > maxAtr * atr
    fun lecturaVieja(ahoraMs: Long, tLecturaMs: Long, maxMs: Long = 3_000L) = ahoraMs - tLecturaMs > maxMs
}
