package co.santiago.senales60s

import org.junit.Assert.*
import org.junit.Test

/**
 * V8.7 · PRUEBAS CON SESIONES REALES. Repite precio por precio sesiones grabadas en el teléfono y pasa cada señal por
 * el MISMO decisor de la app (escáner → cerebro → auditor → compuerta). Una versión no se entrega si:
 *  · deja de operar (la idea es que opere),
 *  · compra o vende pegado al techo/piso,
 *  · dispara con rebote o rechazo,
 *  · sigue operando en la dirección que el auditor puso en pausa.
 * Los precios con operación abierta (congelados en Olymp) no están en los archivos.
 */
class ReplayTest {
    class Op(val t: Long, val dir: Int, val x0: Double, val tFin: Long, val clave: String, val pos: Double, val ext: Double) { var gano: Boolean? = null }
    class Res(val ops: List<Op>, val auditor: Auditor, val pausas: List<Triple<Long, Long, Int>>)

    private fun repetir(archivo: String, payout: Double = 0.85, vencS: Int = 23, conRetroceso: Boolean = true, flex: Boolean = true, niv: Boolean = false, lec: Boolean = true): Res {
        val filas = javaClass.classLoader!!.getResourceAsStream(archivo)!!.bufferedReader().readLines().drop(1)
            .map { it.split(",") }.map { it[0].toLong() to it[1].toDouble() }
        val esc = Escaner(); val vida = Vida(); vida.setActivo("Compound Index"); val ciclo = Ciclo()
        val comp = Compuerta(vida, ciclo); comp.techoFlexible = flex; val cer = Cerebro(); val aud = Auditor()
        val nv = if (niv) Niveles().also { n -> java.io.File("src/main/assets/niveles_semilla.json").takeIf { it.exists() }?.let { n.fromJson(org.json.JSONObject(it.readText()), conResumen = false) }; n.forzarFreno() } else null
        val dec = Decisor(esc, vida, comp, ciclo, cer, aud, nv)
        val ops = ArrayList<Op>(); var abierta: Op? = null; val pausas = ArrayList<Triple<Long, Long, Int>>()
        var pid = ""; val retro = EsperaRetroceso(); val claves = HashMap<String, String>(); val ctxs = HashMap<String, Pair<Double, Double>>()
        for ((t, x) in filas) {
            vida.tick(t, x); cer.tick(t, x); aud.precio(t, x); nv?.tick(t, x)
            val vc = ((vencS + 2) / 5) * 5
            cer.observar(t, "Compound Index", vc, emptyMap()); cer.resolver(t)
            vida.evaluar(t, payout); vida.resolver(t, payout); ciclo.revisar(t)
            abierta?.let { o -> if (t >= o.tFin) { val g = (x - o.x0) * o.dir > 0; o.gano = g
                ciclo.cierre(pid, t, g, true); if (lec) dec.resultadoReal(pid, t, o.dir, g, payout); val antes = aud.bloqueoHasta; aud.cerrar(t, g, cer.ultAtr)
                if (aud.bloqueoHasta != antes) pausas.add(Triple(t, aud.bloqueoHasta, aud.bloqueoDir)); abierta = null } }
            fun abrir(id: String, d: Int, clave: String, pos: Double, ext: Double) {
                ciclo.intento(id, t, vencS); ciclo.apertura(id, t + 500); pid = id
                val o = Op(t, d, x, t + 1_500L + vencS * 1000L, clave, pos, ext); ops.add(o); abierta = o; aud.abrir(t, d, x) }
            if (abierta == null) retro.revisar(t, x) { p -> ciclo.rechazar(p.propId, t, "sin retroceso") }?.let { p ->
                val c = ctxs[p.propId]; abrir(p.propId, p.dir, p.clave, c?.first ?: Double.NaN, c?.second ?: Double.NaN) }
            val sen = esc.tick(t, x, "Compound Index", 15, vencS, payout) ?: continue
            if (retro.ocupado() || abierta != null) continue
            val r = dec.decidir(t, sen, payout, vencS, "Compound Index", vc, true, true, null, 0.0) ?: continue
            if (r.veto != null || r.dir == 0) continue
            val cx = vida.ctxActual
            if (conRetroceso && cer.ultAtr > 0 && sen.clave != "estiron") { ctxs[r.propId] = (cx?.pos ?: Double.NaN) to (cx?.ext ?: Double.NaN)
                retro.armar(EsperaRetroceso.Pendiente(t, r.dir, x, cer.ultAtr, r.propId, r.texto, r.motivos, sen.clave, sen.confVenc)) }
            else abrir(r.propId, r.dir, sen.clave, cx?.pos ?: Double.NaN, cx?.ext ?: Double.NaN)
        }
        return Res(ops, aud, pausas)
    }

    private fun revisar(nombre: String, r: Res, minOps: Int) {
        val c = r.ops.filter { it.gano != null }
        val g = c.count { it.gano == true }
        println(String.format("REPLAY %s: %d operaciones (%d SUBE / %d BAJA), %d ganadas (%.1f %%), auditor %d fallas, %d pausas",
            nombre, c.size, c.count { it.dir > 0 }, c.count { it.dir < 0 }, g, if (c.isEmpty()) 0.0 else 100.0 * g / c.size, r.auditor.fallas, r.pausas.size))
        val fx = c.filter { it.dir > 0 && it.pos > 90 && it.ext > Compuerta.EXT_FLEX }
        println("   techo flexible: ${fx.count { it.gano == true }}/${fx.size}")
        for ((k, l) in c.groupBy { it.clave }) println("   $k: ${l.count { it.gano == true }}/${l.size}  SUBE ${l.count { it.dir > 0 }}")
        assertTrue("$nombre: debe operar (hizo ${c.size})", c.size >= minOps)
        assertTrue("$nombre: operó pegado al techo/piso", r.ops.none { it.clave != "estiron" && !(it.dir > 0 && it.ext > Compuerta.EXT_FLEX) && ((it.pos > 90 && it.ext > 1) || (it.pos < 10 && it.ext < -1)) })   // V8.8.4: techo flexible   // el estirón apuesta justo al regreso desde el extremo
        assertTrue("$nombre: disparó con rebote/rechazo", r.ops.none { it.clave == "rebote" || it.clave == "rechazo" })
        for ((ini, fin, d) in r.pausas) assertTrue("$nombre: operó en la dirección en pausa", r.ops.none { it.t in (ini + 1) until fin && it.dir == d })
    }

    @Test fun sesion1DicSubidaConPreCalentamiento() { revisar("1-dic sin retroceso", repetir("replay_1dic.csv", conRetroceso = false), 10); revisar("1-dic con retroceso", repetir("replay_1dic.csv"), 10) }
    @Test fun sesion4DicTarde() { revisar("4-dic sin retroceso", repetir("replay_4dic.csv", payout = 0.94, vencS = 60, conRetroceso = false), 3); revisar("4-dic con retroceso", repetir("replay_4dic.csv", payout = 0.94, vencS = 60), 3) }
    @Test fun compararTechoFlexible() {
        for ((n, a, p, v) in listOf(listOf("1-dic", "replay_1dic.csv", 0.85, 23), listOf("30-nov", "replay_30nov.csv", 0.85, 23), listOf("4-dic", "replay_4dic.csv", 0.94, 60)))
            for (fl in listOf(false, true)) { val c = repetir(a as String, payout = p as Double, vencS = v as Int, flex = fl).ops.filter { it.gano != null }
                println(String.format("FLEX %s techoFlexible=%s: %d ops, %d ganadas (%.1f %%)", n, fl, c.size, c.count { it.gano == true }, if (c.isEmpty()) 0.0 else 100.0 * c.count { it.gano == true } / c.size)) }
    }
    @Test fun compararMotorNiveles() {
        for ((n, a, p, v) in listOf(listOf("1-dic", "replay_1dic.csv", 0.85, 23), listOf("30-nov", "replay_30nov.csv", 0.85, 23), listOf("4-dic", "replay_4dic.csv", 0.94, 60)))
            for (nv in listOf(false, true)) { val c = repetir(a as String, payout = p as Double, vencS = v as Int, niv = nv).ops.filter { it.gano != null }
                println(String.format("NIV %s motorNiveles=%s: %d ops, %d ganadas (%.1f %%)", n, nv, c.size, c.count { it.gano == true }, if (c.isEmpty()) 0.0 else 100.0 * c.count { it.gano == true } / c.size)) }
    }
    @Test fun compararLeccion() {
        for ((n, a, p, v) in listOf(listOf("1-dic", "replay_1dic.csv", 0.95, 60), listOf("30-nov", "replay_30nov.csv", 0.95, 60), listOf("4-dic", "replay_4dic.csv", 0.94, 60)))
            for (lc in listOf(false, true)) { val c = repetir(a as String, payout = p as Double, vencS = v as Int, lec = lc).ops.filter { it.gano != null }
                println(String.format("LEC %s leccion=%s: %d ops, %d ganadas (%.1f %%)", n, lc, c.size, c.count { it.gano == true }, if (c.isEmpty()) 0.0 else 100.0 * c.count { it.gano == true } / c.size)) }
    }
    @Test fun sesion30NovManana() { revisar("30-nov sin retroceso", repetir("replay_30nov.csv", conRetroceso = false), 5); revisar("30-nov con retroceso", repetir("replay_30nov.csv"), 5) }
}
