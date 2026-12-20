package co.santiago.senales60s

import android.content.Context
import java.io.File

/**
 * V7.14 · Si algo de la app falla de golpe, Android cierra todo el proceso y con él el permiso de toques
 * (queda "activado pero sin ejecutarse"). Aquí se anota cada fallo en fallos.txt (se exporta con los demás
 * archivos) para encontrarlo y corregirlo; después se deja actuar al manejador normal de Android.
 */
object Fallos {
    @Volatile private var instalado = false
    fun instalar(ctx: Context) {
        if (instalado) return; instalado = true
        val previo = Thread.getDefaultUncaughtExceptionHandler()
        val dir = ctx.filesDir
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { File(dir, "fallos.txt").appendText("${System.currentTimeMillis()} · hilo ${t.name} · ${android.util.Log.getStackTraceString(e).take(4000)}\n\n") } catch (x: Throwable) { }
            previo?.uncaughtException(t, e)
        }
    }
}
