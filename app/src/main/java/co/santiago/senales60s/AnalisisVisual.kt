package co.santiago.senales60s

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * V8.4 · ANÁLISIS VISUAL de lo que se ve en el gráfico (para mostrarlo y medirlo).
 * Lee cada vela (tamaño, color, cuerpo, mechas, patrón), la tendencia con su línea y si el precio la respeta,
 * soporte y techo, cuánto recorrido le queda y arma un dictamen con su plan (qué tendría que pasar para entrar).
 * Todo sale de las velas en precio; las mismas posiciones sirven para dibujar sobre el gráfico.
 */
object AnalisisVisual {

    class InfoVela(val idx: Int, val dir: Int, val tam: String, val atrR: Double, val cuerpoPct: Int, val patron: String, val nota: String)

    class Resultado(
        val velas: List<InfoVela>,               // las últimas 6 (la más nueva al final)
        val atr: Double,
        val tendencia: Int,                      // -1 bajista · 0 lateral · 1 alcista
        val tendTxt: String,
        val lineaIdxA: Int, val lineaPA: Double, val lineaPend: Double,   // línea: precio = lineaPA + pend·(i − idxA)
        val canalOff: Double,                    // desplazamiento del canal paralelo (en precio)
        val toques: List<Int>, val respeta: Boolean, val rota: Boolean,
        val soporte: Double, val techo: Double,
        val recAbajo: Double, val recArriba: Double,
        val fuerzaVend: Double,
        val giro: String, val giroFuerza: Double,
        val dictamen: Int, val dictTxt: String, val dictMotivo: String,
        val planBaja: String, val planSube: String,
        val balance: String, val conclusion: String, val espacio: String, val canalTxt: String
    ) {
        fun lineaEn(i: Int) = lineaPA + lineaPend * (i - lineaIdxA)
        val hayLinea get() = lineaPend != 0.0
    }

    private fun f2(v: Double) = String.format(Locale.US, "%.2f", v).replace('.', ',')
    private fun f1(v: Double) = String.format(Locale.US, "%.1f", v).replace('.', ',')

    fun atrDe(v: List<Escaner.Vela>, n: Int = 14): Double {
        if (v.size < 3) return 0.0
        var s = 0.0; var k = 0
        for (i in max(1, v.size - n) until v.size) { s += maxOf(v[i].h - v[i].l, abs(v[i].h - v[i - 1].c), abs(v[i].l - v[i - 1].c)); k++ }
        return if (k == 0) 0.0 else s / k
    }

    fun infoVela(v: List<Escaner.Vela>, i: Int, atr: Double): InfoVela {
        val x = v[i]; val rango = max(1e-9, x.h - x.l); val cuerpo = abs(x.c - x.o)
        val sup = x.h - max(x.o, x.c); val inf = min(x.o, x.c) - x.l
        val dir = if (x.c > x.o) 1 else if (x.c < x.o) -1 else 0
        val r = rango / max(1e-9, atr)
        val pct = (100 * cuerpo / rango).toInt()
        val prev = if (i > 0) v[i - 1] else null
        val patron = when {
            inf >= 2 * cuerpo && inf >= 0.5 * rango && sup <= max(cuerpo, 0.15 * rango) -> "MARTILLO"
            sup >= 2 * cuerpo && sup >= 0.5 * rango && inf <= max(cuerpo, 0.15 * rango) -> "ESTRELLA"
            cuerpo <= 0.1 * rango -> "DOJI"
            prev != null && dir != 0 && ((prev.c - prev.o) * dir < 0) && cuerpo > abs(prev.c - prev.o) * 1.1 &&
                max(x.o, x.c) >= max(prev.o, prev.c) && min(x.o, x.c) <= min(prev.o, prev.c) -> "ENVOLVENTE"
            else -> ""
        }
        val tam = when { patron.isNotEmpty() -> patron; r >= 1.1 -> "GRANDE"; r >= 0.5 -> "MEDIA"; else -> "PEQUEÑA" }
        val nota = when (patron) {
            "DOJI" -> "indecisión"
            "MARTILLO" -> "mecha abajo larga: compran"
            "ESTRELLA" -> "mecha arriba larga: venden"
            "ENVOLVENTE" -> if (dir > 0) "se come la roja: giro ▲" else "se come la verde: giro ▼"
            else -> when {
                sup >= 0.45 * rango -> "mecha arriba: rechazo"
                inf >= 0.45 * rango -> "mecha abajo: compran"
                r >= 1.1 && pct >= 65 -> "cuerpo $pct %: fuerza"
                prev != null && dir != 0 && (prev.c - prev.o) * dir > 0 -> if (dir > 0) "sigue subiendo" else "sigue bajando"
                else -> "cuerpo $pct %"
            }
        }
        return InfoVela(i, dir, tam, r, pct, patron, nota)
    }

    fun analizar(v: List<Escaner.Vela>, precio: Double): Resultado? {
        val n = v.size
        if (n < 22) return null
        val atr = atrDe(v); if (atr <= 0) return null
        val last = n - 1
        val x = if (precio.isFinite() && precio > 0) precio else v[last].c
        val velas = (max(0, n - 6) until n).map { infoVela(v, it, atr) }

        // tendencia: pendiente de los cierres de 20 velas, en ATR por 20 velas
        val m0 = n - 20
        var sx = 0.0; var sy = 0.0; var sxy = 0.0; var sxx = 0.0
        for (i in m0 until n) { val xi = (i - m0).toDouble(); sx += xi; sy += v[i].c; sxy += xi * v[i].c; sxx += xi * xi }
        val pend = (20 * sxy - sx * sy) / (20 * sxx - sx * sx)
        val fuerzaT = pend * 20 / atr
        val tend = when { fuerzaT <= -1.2 -> -1; fuerzaT >= 1.2 -> 1; else -> 0 }

        // línea: bajista por máximos de giro, alcista por mínimos de giro (últimas 30 velas)
        var idxA = last; var pA = x; var lp = 0.0; var canalOff = 0.0
        val toques = ArrayList<Int>(); var respeta = false; var rota = false
        val desde = max(2, n - 30)
        if (tend != 0) {
            val giros = (desde until n - 2).filter { i ->
                if (tend < 0) v[i].h >= v[i - 1].h && v[i].h >= v[i - 2].h && v[i].h >= v[i + 1].h && v[i].h >= v[i + 2].h
                else v[i].l <= v[i - 1].l && v[i].l <= v[i - 2].l && v[i].l <= v[i + 1].l && v[i].l <= v[i + 2].l }
            if (giros.size >= 2) {
                val a = if (tend < 0) giros.maxByOrNull { v[it].h }!! else giros.minByOrNull { v[it].l }!!
                val despues = giros.filter { it > a + 1 }
                if (despues.isNotEmpty()) {
                    val pa = if (tend < 0) v[a].h else v[a].l
                    // la pendiente que deja todas las velas del lado correcto (la línea "toca" sin atravesar)
                    var mejor = if (tend < 0) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
                    for (b in despues) { val pb = if (tend < 0) v[b].h else v[b].l; val s = (pb - pa) / (b - a)
                        if (tend < 0) mejor = max(mejor, s) else mejor = min(mejor, s) }
                    if ((tend < 0 && mejor < 0) || (tend > 0 && mejor > 0)) {
                        idxA = a; pA = pa; lp = mejor
                        val tol = 0.22 * atr
                        var cruces = 0
                        for (i in a until n) {
                            val li = pA + lp * (i - a)
                            val extremo = if (tend < 0) v[i].h else v[i].l
                            if (abs(extremo - li) <= tol) toques.add(i)
                            if (i < last && ((tend < 0 && v[i].c > li + 0.1 * atr) || (tend > 0 && v[i].c < li - 0.1 * atr))) cruces++
                        }
                        val lu = pA + lp * (last - a)
                        rota = (tend < 0 && x > lu + 0.1 * atr) || (tend > 0 && x < lu - 0.1 * atr)
                        respeta = cruces == 0 && toques.size >= 2 && !rota
                        // canal paralelo por el otro lado
                        canalOff = if (tend < 0) (a until n).minOf { v[it].l - (pA + lp * (it - a)) } else (a until n).maxOf { v[it].h - (pA + lp * (it - a)) }
                    }
                }
            }
        }
        val hayLinea = lp != 0.0
        val tendFinal = if (hayLinea) tend else 0

        val v20 = v.subList(n - 20, n)
        val soporte = if (tendFinal > 0) pA + lp * (last + 1 - idxA) else v20.minOf { it.l }
        val techo = if (tendFinal < 0) pA + lp * (last + 1 - idxA) else v20.maxOf { it.h }
        val recAbajo = max(0.0, x - soporte); val recArriba = max(0.0, techo - x)

        var vend = 0.0; var tot = 0.0
        for (i in n - 10 until n) { val b = abs(v[i].c - v[i].o); tot += b; if (v[i].c < v[i].o) vend += b }
        val fv = if (tot > 0) vend / tot else 0.5

        // giro: martillo cerca del soporte o estrella cerca del techo (en la última o penúltima vela)
        var giro = "ninguna"; var giroF = 0.0
        for (iv in velas.takeLast(2)) {
            val vv = v[iv.idx]
            if ((iv.patron == "MARTILLO" || (iv.patron == "ENVOLVENTE" && iv.dir > 0)) && vv.l - soporte <= 0.35 * atr) { giro = "${iv.patron.lowercase()} en soporte"; giroF = 0.65 }
            if ((iv.patron == "ESTRELLA" || (iv.patron == "ENVOLVENTE" && iv.dir < 0)) && techo - vv.h <= 0.35 * atr) { giro = "${iv.patron.lowercase()} en techo"; giroF = -0.65 }
        }

        // dictamen
        var score = 0.0
        if (hayLinea && respeta) score += tendFinal * 1.0 else if (!hayLinea) score += tend * 0.5
        if (hayLinea && rota) score -= tendFinal * 1.0
        score += when { fv >= 0.65 -> -1.0; fv <= 0.35 -> 1.0; else -> 0.0 }
        score += giroF * 2.0
        val conflicto = (giroF > 0 && tendFinal < 0 && respeta) || (giroF < 0 && tendFinal > 0 && respeta)
        val dirTent = if (score > 0) 1 else if (score < 0) -1 else 0
        val espacioDir = if (dirTent > 0) recArriba else recAbajo
        val dict = if (conflicto || abs(score) < 1.5 || espacioDir < 0.5 * atr) 0 else dirTent
        val motivo = when {
            conflicto -> (if (tendFinal < 0) "Bajista con tendencia, pero " else "Alcista con tendencia, pero ") + giro + ": en conflicto"
            dict == 0 && abs(score) >= 1.5 -> "Va hacia " + (if (dirTent > 0) "arriba" else "abajo") + " pero le queda poco recorrido"
            dict == 0 -> "Sin fuerza clara de ningún lado"
            dict > 0 -> listOfNotNull(if (tendFinal > 0 && respeta) "tendencia alcista respetada" else null, if (fv <= 0.35) "compradores mandan" else null, if (giroF > 0) giro else null).joinToString(" · ").ifEmpty { "lecturas alcistas" }
            else -> listOfNotNull(if (tendFinal < 0 && respeta) "tendencia bajista respetada" else null, if (fv >= 0.65) "vendedores mandan" else null, if (giroF < 0) giro else null).joinToString(" · ").ifEmpty { "lecturas bajistas" }
        }
        val bajistas = velas.count { it.dir < 0 }; val grandesB = velas.count { it.dir < 0 && it.atrR >= 1.1 }
        val alcistas = velas.count { it.dir > 0 }; val grandesA = velas.count { it.dir > 0 && it.atrR >= 1.1 }
        val ultima = velas.last()
        val conclusion = when (ultima.patron) {
            "MARTILLO" -> "La última es un martillo: compradores defendiendo el piso"
            "ESTRELLA" -> "La última es una estrella: vendedores defendiendo el techo"
            "DOJI" -> "La última es un doji: el mercado duda"
            "ENVOLVENTE" -> if (ultima.dir > 0) "La última envuelve a la anterior: posible giro arriba" else "La última envuelve a la anterior: posible giro abajo"
            else -> if (ultima.dir < 0) "La última es bajista (${ultima.tam.lowercase()})" else if (ultima.dir > 0) "La última es alcista (${ultima.tam.lowercase()})" else "La última quedó plana"
        }
        val corto = 0.8 * atr
        val espacio = if (recAbajo < corto && recArriba < corto) "Precio encajonado entre soporte y techo: espacio corto"
            else if (recAbajo >= recArriba) "Le queda más camino hacia abajo (${f1(recAbajo / atr)} ATR)" else "Le queda más camino hacia arriba (${f1(recArriba / atr)} ATR)"
        val canalTxt = if (!hayLinea) "sin canal" else {
            val lo = if (tendFinal < 0) pA + lp * (last - idxA) + canalOff else pA + lp * (last - idxA)
            val hi = if (tendFinal < 0) pA + lp * (last - idxA) else pA + lp * (last - idxA) + canalOff
            val pos = if (hi > lo) (x - lo) / (hi - lo) else 0.5
            when { pos < 0.33 -> "precio en la parte baja"; pos > 0.66 -> "precio en la parte alta"; else -> "precio en la mitad" }
        }
        return Resultado(velas, atr, tend,
            when (tend) { -1 -> "BAJISTA"; 1 -> "ALCISTA"; else -> "LATERAL" },
            idxA, pA, lp, canalOff, toques, respeta, rota, soporte, techo, recAbajo, recArriba, fv, giro, giroF,
            dict, when (dict) { 1 -> "▲ SUBE"; -1 -> "▼ BAJA"; else -> "◌ ESPERAR" }, motivo,
            "Si cierra bajo ${f2(soporte)} → ▼ BAJA", "Si rompe ${f2(techo)} → ▲ SUBE",
            "Balance 6 velas: $bajistas bajistas${if (grandesB > 0) " ($grandesB grandes)" else ""} · $alcistas alcistas${if (grandesA > 0) " ($grandesA grandes)" else ""}",
            conclusion, espacio, canalTxt)
    }
}
