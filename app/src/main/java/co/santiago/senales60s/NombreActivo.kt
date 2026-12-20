package co.santiago.senales60s

/**
 * V8.8.3 · NOMBRE ESTABLE DEL ACTIVO.
 * El OCR leía el mismo activo cortado de distintas formas ("Compound Index", "Compound I", "Compound") y lo alternaba
 * cada minuto. Cada cambio se tomaba como "activo nuevo": se borraba el contexto del rango, el escáner y el precio
 * exacto, y el cerebro abría un modelo aparte. Resultado (4-dic): 30 de 40 señales frenadas por "sin contexto del rango".
 * Aquí un nombre que es la versión cortada de uno conocido se trata como el mismo activo.
 */
object NombreActivo {
    private val conocidos = LinkedHashSet<String>()
    private const val MIN = 6

    fun norm(s: String): String = s.lowercase().replace(Regex("[^a-z0-9/]"), "")

    /** Devuelve el nombre estable para [nombre] leído en pantalla; [actual] es el activo con el que se viene operando. */
    @Synchronized fun canon(nombre: String, actual: String = ""): String {
        val limpio = nombre.trim(); val n = norm(limpio)
        if (n.length < 3 || limpio.startsWith("precio ")) return limpio
        conocidos.firstOrNull { norm(it) == n }?.let { return it }
        val cands = (conocidos.toList() + listOf(actual).filter { it.isNotEmpty() && !it.startsWith("precio ") }).distinct()
        // 1) lo leído es una versión cortada de un nombre conocido → el conocido
        if (n.length >= MIN) {
            val largos = cands.filter { val k = norm(it); k.length > n.length && k.startsWith(n) }
            if (largos.isNotEmpty()) return if (actual in largos) actual else largos.maxByOrNull { it.length }!!
        }
        // 2) un nombre conocido era la versión cortada de este → se reemplaza por el completo
        val cortos = cands.filter { val k = norm(it); k.length >= MIN && k.length < n.length && n.startsWith(k) }
        conocidos.removeAll(cortos.toSet())
        conocidos.add(limpio)
        while (conocidos.size > 40) conocidos.remove(conocidos.first())
        return limpio
    }

    /** ¿[a] y [b] son el mismo activo (uno es la versión cortada del otro)? */
    fun mismo(a: String, b: String): Boolean {
        val x = norm(a); val y = norm(b); if (x.isEmpty() || y.isEmpty()) return false
        if (x == y) return true
        val (c, l) = if (x.length < y.length) x to y else y to x
        return c.length >= MIN && l.startsWith(c)
    }

    @Synchronized fun exportar(): String = conocidos.joinToString("\n")
    @Synchronized fun importar(s: String?) { s?.split('\n')?.map { it.trim() }?.filter { it.isNotEmpty() }?.forEach { canon(it) } }
    @Synchronized fun reiniciar() = conocidos.clear()
}
