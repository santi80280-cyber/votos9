package co.santiago.senales60s

import java.io.File

/**
 * V2.1 · COPIA DE SEGURIDAD DE LO APRENDIDO (pesos de los votos y selector de estrategias) en un archivo propio,
 * además de los ajustes. Guarda la copia actual y la anterior; si la actual falta o está dañada, usa la anterior.
 */
object LearnBackup {
    private const val FILE = "aprendizaje.txt"
    private const val PREV = "aprendizaje_anterior.txt"

    fun write(dir: File, votes: String, bandit: String) {
        try {
            val f = File(dir, FILE)
            val prev = File(dir, PREV)
            if (f.exists() && System.currentTimeMillis() - f.lastModified() > 3_600_000L) f.copyTo(prev, overwrite = true)
            f.writeText("votos=$votes\nselector=$bandit\n")
        } catch (e: Exception) { }
    }

    /** (votos, selector) o null. */
    fun read(dir: File): Pair<String, String>? {
        for (name in listOf(FILE, PREV)) {
            try {
                val f = File(dir, name)
                if (!f.exists()) continue
                val m = f.readLines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
                val v = m["votos"] ?: continue; val b = m["selector"] ?: continue
                if (v.isNotBlank() && b.isNotBlank()) return Pair(v, b)
            } catch (e: Exception) { }
        }
        return null
    }
}
