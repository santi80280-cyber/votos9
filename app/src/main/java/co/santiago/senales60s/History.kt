package co.santiago.senales60s

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Un resultado guardado en el historial. */
data class Rec(
    val t: Long,
    val kind: Int,
    val dir: Int,
    val prob: Double,
    val entry: Double,
    val exit: Double,
    val res: Int,
    val atr: Double,
    val tapped: Boolean,
    val payout: Double,
    val asset: String,
    val vela: Int = 0,
    val src: String = "app",
    val version: String = "",
    val durState: String = ""
)

/**
 * Historial permanente de fantasmas y dictámenes (archivo CSV dentro de la app).
 * Sirve para el reporte de acierto y para exportar.
 */
object History {
    private const val FILE = "historial.csv"
    /** Columnas 0–16 iguales a la v9.4 (mismo significado). Desde la 17, columnas nuevas de la v9.5. */
    const val HEADER = "epoch_ms,fecha,hora,tipo,direccion,probabilidad,entrada,salida,movimiento,resultado,atr,tocada,payout,activo,mov_en_atr,vela_s,fuente_resultado," +
        "version,sesion,id_pred,vela_estado,p_sube_campeon,p_sube_base,p_sube_candidato,version_candidato,precio_senal," +
        "t_cuadro,t_decision,t_toque_enviado,t_toque_ok,lat_cuadro_senal_ms,lat_senal_toque_ms,mov_hasta_toque_atr," +
        "olymp_precio_entrada,olymp_txt,ocr_franja_superior,aprendizaje," +
        "activo_estado,payout_estado,payout_operacion,olymp_precio_entrada_2,entrada_estado,marca_operacion," +
        "p_calibrada,version_calibrador,esperanza_calibrada,clase_decision,cusum," +
        "vencimiento_olymp_s,vencimiento_operacion_s," +
        "trade_id,pattern_id,p_patron,n_patron,similitud_patron,estado_reanalisis,racha_ganadora,t_vencimiento,resultado_verificado," +
        "zona,rol_zona,episodio_zona,rsi,estoc_k,bollinger_pos,cuenta," +
        "senal_momentum,motor_usado,diagnostico_perdida," +
        "filtros_activos,modo," +
        "bloque,pos_bloque,modo_bloque,estrategia," +
        "nivel_cercano,toques_nivel,dist_nivel_atr,relacion_nivel," +
        "nivel_volteado,edad_nivel_min,seg_en_zona,votos,toque,olymp_abrio,estrategia_v2,escenario,ver"

    /** Versión y sesión actuales (las fija CaptureService al iniciar). */
    @Volatile var version = ""
    @Volatile var session = ""

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    @Synchronized
    fun append(ctx: Context, g: Ghost, payout: Double, asset: String, vela: Int = 0) {
        val f = file(ctx)
        val d = Date(g.t)
        val fecha = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d)
        val hora = SimpleDateFormat("HH:mm:ss", Locale.US).format(d)
        val tipo = when {
            g.kind == 1 && g.confirm -> "confirmacion"
            g.kind == 1 && g.shortBlock -> "filtro_corto"
            g.kind == 1 && g.refresh -> "refresco"
            g.kind == 1 && g.durBlock -> "vela_no_validada"
            g.kind == 1 && g.assetBlock -> "activo_no_validado"
            g.kind == 1 && g.expiryBlock -> "vencimiento_distinto"
            g.kind == 1 && g.reanBlock -> "reanalisis"
            g.kind == 1 && g.zoneBlock -> "zona_extrema"
            g.kind == 1 && g.shieldBlock -> "prueba_escudo"
            g.kind == 1 -> "dictamen"
            else -> "muestra"
        }
        val dir = if (g.dir > 0) "SUBE" else "BAJA"
        val res = when (g.res) {
            1 -> "acierto"
            0 -> "fallo"
            2 -> "empate"
            4 -> "dudoso"
            else -> "sin_lectura"
        }
        val move = if (g.res == 3) 0.0 else g.exit - g.entryUsed
        val inAtr = if (g.atr > 0) abs(move) / g.atr else 0.0
        val line = listOf(
            g.t.toString(), fecha, hora, tipo, dir,
            String.format(Locale.US, "%.4f", g.prob),
            String.format(Locale.US, "%.6f", g.entryUsed),
            String.format(Locale.US, "%.6f", g.exit),
            String.format(Locale.US, "%.6f", move),
            res,
            String.format(Locale.US, "%.6f", g.atr),
            if (g.tapped) "si" else "no",
            String.format(Locale.US, "%.0f", payout),
            asset.replace(",", " "),
            String.format(Locale.US, "%.2f", inAtr),
            vela.toString(),
            if (g.olymp.isNotEmpty()) g.olymp else "app",
            // ---- v9.5 ----
            version, session, g.id.toString(), g.durState,
            f4(g.pUpChamp), f4(g.pPriorUp), f4(g.pUpCand), ShadowModel.VERSION,
            String.format(Locale.US, "%.6f", g.entry),
            t(g.frameT), t(g.decT), t(g.tapSentT), t(g.tapDoneT),
            if (g.frameT > 0 && g.decT > 0) (g.decT - g.frameT).toString() else "",
            if (g.tapDoneT > 0 && g.decT > 0) (g.tapDoneT - g.decT).toString() else "",
            if (g.tapped && g.atr > 0) String.format(Locale.US, "%.3f", (g.entryUsed - g.entry) * g.dir / g.atr) else "",
            if (g.olympEntry.isNaN()) "" else String.format(Locale.US, "%.6f", g.olympEntry),
            clean(g.olympTxt), clean(g.assetOcr), g.learnTag,
            // ---- v9.6 ----
            g.assetState, g.payoutState, if (g.tradePayout > 0) g.tradePayout.toString() else "",
            if (g.olympEntry2.isNaN()) "" else String.format(Locale.US, "%.6f", g.olympEntry2),
            g.entryState, if (g.overlay) "si" else "no",
            f4(g.pCal), Calibrator.VERSION, f4(g.evCal), g.decClass, f4(g.cusum),
            if (g.expirySeen > 0) g.expirySeen.toString() else "", if (g.tradeExpiry > 0) g.tradeExpiry.toString() else "",
            // ---- v9.9 ----
            if (g.tapped) "${session}-${g.id}" else "", g.patternId, f4(g.pPat), if (g.nPat > 0) g.nPat.toString() else "", f4(g.simPat),
            g.reanState, g.winStreakAt.toString(),
            if (g.tapT > 0) (g.tapT + (if (g.tradeExpiry > 0) g.tradeExpiry * 1000L else g.horizonMs)).toString() else "",
            if (g.tapped && g.olymp == "olymp") "si" else "no",
            // ---- v9.11 ----
            g.zone, g.zoneRole, if (g.zoneEp > 0) g.zoneEp.toString() else "", f4(g.rsi), f4(g.stochK), f4(g.bbPos), g.account,
            // ---- v9.12 ----
            g.momSignal.toString(), g.engine, g.lossDiag,
            // ---- v9.14 ----
            g.filters, if (g.kind == 1) (if (g.explore) "exploracion" else "normal") else "",
            // ---- v9.17 ----
            if (g.blockNo > 0) g.blockNo.toString() else "", if (g.blockPos > 0) g.blockPos.toString() else "", g.blockMode, g.strategy,
            // ---- v9.18 ----
            g.lvKind, if (g.lvTouches >= 0) g.lvTouches.toString() else "", f4(g.lvDist), g.lvRel,
            // ---- v9.27 ----
            if (g.lvKind.isEmpty()) "" else (if (g.lvFlipped) "si" else "no"), f4(g.lvAgeMin), if (g.zoneSec >= 0) g.zoneSec.toString() else "", g.voteText.replace(",", " "), g.tapDesc.replace(",", " "), g.tapOpened, g.armName, g.regime, g.verText.replace(",", " ")
        ).joinToString(",")
        try {
            if (!f.exists()) {
                f.writeText(HEADER + "\n")
            } else {
                val first = f.bufferedReader().use { it.readLine() } ?: ""
                if (first != HEADER) {
                    val rest = f.readLines().drop(1)
                    f.writeText(HEADER + "\n" + rest.joinToString("") { it + "\n" })
                }
            }
            f.appendText(line + "\n")
        } catch (e: Exception) {
        }
    }

    private fun f4(v: Double) = if (v.isNaN()) "" else String.format(Locale.US, "%.4f", v)
    private fun t(v: Long) = if (v > 0) v.toString() else ""
    private fun clean(s: String) = s.replace(",", ";").replace("\n", " ").replace("\r", " ")

    @Synchronized
    fun readAll(ctx: Context): List<Rec> {
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        val out = ArrayList<Rec>()
        try {
            f.forEachLine { line ->
                if (line.startsWith("epoch")) return@forEachLine
                val c = line.split(",")
                if (c.size < 13) return@forEachLine
                val res = when (c[9]) {
                    "acierto" -> 1
                    "fallo" -> 0
                    "empate" -> 2
                    "dudoso" -> 4
                    else -> 3
                }
                out.add(
                    Rec(
                        c[0].toLongOrNull() ?: 0L,
                        if (c[3] == "dictamen") 1 else 0,
                        if (c[4] == "SUBE") 1 else -1,
                        c[5].toDoubleOrNull() ?: 0.5,
                        c[6].toDoubleOrNull() ?: 0.0,
                        c[7].toDoubleOrNull() ?: 0.0,
                        res,
                        c[10].toDoubleOrNull() ?: 0.0,
                        c[11] == "si",
                        c[12].toDoubleOrNull() ?: 0.0,
                        c.getOrNull(13) ?: "",
                        c.getOrNull(15)?.toIntOrNull() ?: 0,
                        c.getOrNull(16) ?: "app",
                        c.getOrNull(17) ?: "",
                        c.getOrNull(20) ?: ""
                    )
                )
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun archivo(ctx: Context): File = file(ctx)
    fun csvText(ctx: Context): String {
        val f = file(ctx)
        return if (f.exists()) f.readText() else HEADER + "\n"
    }

    @Synchronized
    fun clear(ctx: Context) {
        try { file(ctx).delete() } catch (e: Exception) { }
    }

    private fun pct(x: Double) = "${(x * 100).roundToInt()} %"

    private fun line(label: String, rs: List<Rec>): String {
        val d = rs.filter { it.res == 0 || it.res == 1 }
        if (d.isEmpty()) return "$label: –"
        val w = d.count { it.res == 1 }
        // Resultado por cada $1 apostado: acierto paga el payout, fallo pierde el $1.
        val units = d.sumOf { if (it.res == 1) it.payout / 100.0 else -1.0 }
        val sign = if (units >= 0) "+" else ""
        return "$label: $w/${d.size} (${pct(w.toDouble() / d.size)}) · resultado por \$1: $sign${String.format(Locale.US, "%.2f", units)}"
    }

    /** Intervalo de confianza 95 % (Wilson) del acierto. Supone independencia: la incertidumbre real es mayor. */
    private fun ci(rs: List<Rec>): String {
        val d = rs.filter { it.res == 0 || it.res == 1 }
        if (d.isEmpty()) return ""
        val (lo, hi) = Rules.wilson(d.count { it.res == 1 }, d.size)
        return "  Intervalo de confianza 95 % del acierto: ${pct(lo)} a ${pct(hi)} (${d.size} operaciones)"
    }

    /** Reporte legible del desempeño. */
    fun report(ctx: Context): String {
        val all = readAll(ctx)
        if (all.isEmpty()) return "Todavía no hay resultados guardados. El historial empieza a llenarse 60 s después de iniciar la lectura."
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val todayRecs = all.filter { fmt.format(Date(it.t)) == today }
        val verdicts = all.filter { it.kind == 1 }
        val vToday = todayRecs.filter { it.kind == 1 }
        val lastPayout = all.last().payout
        val be = 1.0 / (1.0 + max(1.0, lastPayout) / 100.0)

        val sb = StringBuilder()
        sb.append("Mínimo rentable con payout ${lastPayout.roundToInt()} %: ${pct(be)}\n\n")
        val verified = verdicts.filter { it.src == "olymp" }
        if (verified.isNotEmpty()) {
            sb.append("RESULTADO REAL SEGÚN EL SALDO DE OLYMP\n")
            sb.append(line("Operaciones verificadas", verified)).append('\n')
            sb.append(ci(verified)).append('\n')
            val vers = verified.map { it.version }.filter { it.isNotEmpty() }.distinct()
            for (v in vers) sb.append(line("  Versión $v", verified.filter { it.version == v })).append('\n')
            val tiesV = verified.count { it.res == 2 }
            sb.append("Empates reales (Olymp devolvió el monto): $tiesV\n")
            sb.append("Ojo: con pocas operaciones el intervalo es ancho; un porcentaje alto en 20–30 operaciones puede ser suerte.\n\n")
        }
        sb.append("DICTÁMENES (los que se pueden operar)\n")
        sb.append(line("Hoy", vToday)).append('\n')
        sb.append(line("Total", verdicts)).append('\n')
        sb.append(line("Cuando dijo SUBE", verdicts.filter { it.dir > 0 })).append('\n')
        sb.append(line("Cuando dijo BAJA", verdicts.filter { it.dir < 0 })).append('\n')
        sb.append(line("Tocados automáticamente", verdicts.filter { it.tapped })).append('\n')
        val atrKnown = verdicts.filter { it.atr > 0 }
        sb.append(line("Con movimiento claro (≥0,3 ATR)", atrKnown.filter { abs(it.exit - it.entry) >= 0.3 * it.atr })).append('\n')
        sb.append(line("Últimos 20", verdicts.filter { it.res == 0 || it.res == 1 }.takeLast(20))).append('\n')

        val assets = verdicts.map { it.asset }.filter { it.isNotEmpty() }.distinct()
        if (assets.size > 1 || (assets.size == 1 && verdicts.any { it.asset.isEmpty() })) {
            sb.append("\nPOR ACTIVO\n")
            for (a in assets) sb.append(line(a, verdicts.filter { it.asset == a })).append('\n')
        }

        val velas = verdicts.map { it.vela }.filter { it > 0 }.distinct().sorted()
        if (velas.isNotEmpty()) {
            sb.append("\nPOR DURACIÓN DE VELA\n")
            for (vv in velas) sb.append(line("Velas de $vv s", verdicts.filter { it.vela == vv })).append('\n')
        }

        sb.append("\nPOR PROBABILIDAD ANUNCIADA\n")
        val ranges = listOf(0.0 to 0.55, 0.55 to 0.58, 0.58 to 0.62, 0.62 to 1.01)
        for ((lo, hi) in ranges) {
            val label = if (hi > 1) "${(lo * 100).roundToInt()} % o más" else "${(lo * 100).roundToInt()}–${(hi * 100).roundToInt()} %"
            sb.append(line(label, verdicts.filter { it.prob >= lo && it.prob < hi })).append('\n')
        }

        sb.append("\nPOR HORA (dictámenes)\n")
        val hf = SimpleDateFormat("HH", Locale.US)
        verdicts.groupBy { hf.format(Date(it.t)) }.toSortedMap().forEach { (h, rs) ->
            sb.append(line("$h:00", rs)).append('\n')
        }

        // Peor racha de fallos seguidos
        var streak = 0
        var worst = 0
        for (r in verdicts) {
            if (r.res == 0) { streak++; worst = max(worst, streak) } else if (r.res == 1) streak = 0
        }
        sb.append("\nPeor racha de dictámenes fallidos: $worst\n")
        val big = verdicts.filter { it.res == 0 && it.atr > 0 && abs(it.exit - it.entry) > it.atr }.size
        sb.append("Fallos con movimiento grande en contra: $big\n")
        val noRead = all.count { it.res == 3 }
        val ties = all.count { it.res == 2 }
        val doubt = verdicts.count { it.res == 4 }
        sb.append("Empates: $ties · sin lectura al vencer: $noRead\n")
        sb.append("Dictámenes dudosos (el precio casi no se movió, no se cuentan): $doubt\n")

        sb.append("\nMUESTRAS SILENCIOSAS (cada 15 s, para aprender)\n")
        sb.append(line("Hoy", todayRecs.filter { it.kind == 0 })).append('\n')
        sb.append(line("Total", all.filter { it.kind == 0 })).append('\n')
        return sb.toString().trim()
    }
}
