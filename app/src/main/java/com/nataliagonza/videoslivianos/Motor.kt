package com.nataliagonza.videoslivianos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Descarga con yt-dlp y comprime con ffmpeg. Sus funciones tardan: nunca llamarlas desde la pantalla. */
class Motor(private val app: Context) {

    private val carpeta = File(app.cacheDir, "trabajo")
    private val datos = File(app.cacheDir, "previa.json")

    @Volatile private var cancelado = false
    @Volatile private var ffmpeg: Process? = null

    fun cancelar() {
        cancelado = true
        ffmpeg?.destroy()
        YoutubeDL.getInstance().destroyProcessById(PROCESO)
    }

    private fun revisar() {
        if (cancelado) throw InterruptedException()
    }

    private fun preparar() = synchronized(candado) {
        try {
            YoutubeDL.getInstance().init(app)
            FFmpeg.getInstance().init(app)
        } catch (e: Exception) {
            throw Falla("No pude iniciar", e.toString())
        }
        // Las páginas cambian seguido: yt-dlp se actualiza una vez por día
        val prefs = app.getSharedPreferences("motor", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("actualizado", 0) > UN_DIA) actualizar()
    }

    private fun actualizar() {
        try {
            YoutubeDL.getInstance().updateYoutubeDL(app)
            app.getSharedPreferences("motor", Context.MODE_PRIVATE).edit()
                .putLong("actualizado", System.currentTimeMillis()).apply()
        } catch (_: Exception) {
            // Sin actualización se sigue con la versión que ya está
        }
    }

    // ---------- 1. Previsualizar ----------

    fun previsualizar(url: String): Previa {
        preparar()
        revisar()
        val texto = conReintento {
            YoutubeDL.getInstance()
                .execute(pedido(url).addOption("--dump-json"), PROCESO, null).out
        }
        val json = try {
            JSONObject(texto.lineSequence().first { it.startsWith("{") })
        } catch (e: Exception) {
            throw Falla("No encontré un video", texto.take(2000))
        }
        datos.writeText(json.toString())
        val titulo = json.optString("title").ifBlank { "Video" }
        return Previa(url, titulo, json.optDouble("duration", 0.0).let { if (it.isNaN()) 0 else it.toInt() },
            bajarImagen(json.optString("thumbnail")))
    }

    private fun pedido(url: String?) =
        (if (url == null) YoutubeDLRequest(emptyList()) else YoutubeDLRequest(url))
            .addOption("--no-playlist")
            .addOption("-I", "1")
            .addOption("-S", "res:720,vcodec:h264,acodec:aac")

    private fun bajarImagen(direccion: String): Bitmap? = try {
        val conexion = URL(direccion).openConnection() as HttpURLConnection
        conexion.connectTimeout = 8000
        conexion.readTimeout = 8000
        conexion.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
        val bytes = conexion.inputStream.use { it.readBytes() }
        val medida = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, medida)
        var divisor = 1
        while (medida.outWidth / divisor > 1400) divisor *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = divisor })
    } catch (_: Exception) {
        null
    }

    /** Si falla, actualiza yt-dlp y prueba una vez más. */
    private fun <T> conReintento(accion: () -> T): T {
        try {
            return accion()
        } catch (e: Exception) {
            revisar()
            if (explicar(e.message) != GENERICO) throw Falla(explicar(e.message), e.message.orEmpty())
        }
        synchronized(candado) { actualizar() }
        revisar()
        try {
            return accion()
        } catch (e: Exception) {
            revisar()
            throw Falla(explicar(e.message), e.message.orEmpty())
        }
    }

    private fun explicar(error: String?): String {
        val e = error.orEmpty().lowercase()
        return when {
            "unsupported url" in e || "is not a valid url" in e -> "Ese enlace no sirve"
            "unable to resolve" in e || "no address associated" in e ||
                "network is unreachable" in e || "name resolution" in e -> "Sin conexión"
            "not a bot" in e || "too many requests" in e || "429" in e -> "La página pide esperar un rato"
            "private" in e || "log in" in e || "login" in e || "sign in" in e ||
                "cookies" in e -> "Es privado o pide iniciar sesión"
            "no space left" in e -> "No hay espacio en el celular"
            else -> GENERICO
        }
    }

    // ---------- 2. Descargar ----------

    /** [avance] va de 0 a 1. */
    fun descargar(url: String, avance: (Float) -> Unit): File {
        preparar()
        carpeta.deleteRecursively()
        carpeta.mkdirs()
        revisar()
        var maximo = 0f
        // Video y audio bajan por separado: el avance nunca retrocede
        val alAvanzar = { porciento: Float, _: Long, _: String ->
            if (porciento / 100 > maximo) {
                maximo = porciento / 100
                avance(maximo.coerceAtMost(1f))
            }
        }
        fun bajar(p: YoutubeDLRequest) {
            YoutubeDL.getInstance().execute(
                p.addOption("--merge-output-format", "mp4").addOption("-o", "${carpeta.path}/video.%(ext)s"),
                PROCESO, alAvanzar)
        }
        try {
            // Reusa lo averiguado en la previsualización: arranca mucho más rápido
            if (!datos.exists()) throw IllegalStateException()
            bajar(pedido(null).addOption("--load-info-json", datos.path))
        } catch (_: Exception) {
            revisar()
            carpeta.listFiles()?.forEach { it.delete() }
            conReintento { bajar(pedido(url)) }
        }
        revisar()
        return carpeta.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.maxByOrNull { it.length() } ?: throw Falla("No encontré un video")
    }

    // ---------- 3. Comprimir ----------

    /** Devuelve un MP4 que pesa menos que el límite. Si ya entraba, no toca la calidad. */
    fun alivianar(origen: File, limite: Long, avance: (Float) -> Unit): File {
        val duracion = dato(origen, "-show_entries", "format=duration").toDoubleOrNull() ?: 0.0
        val video = dato(origen, "-select_streams", "v:0", "-show_entries", "stream=codec_name")
        val audio = dato(origen, "-select_streams", "a:0", "-show_entries", "stream=codec_name")
        if (video.isBlank()) throw Falla("Ese enlace no tiene video")
        if (duracion <= 0) throw Falla("No pude leer el video")

        val salida = File(carpeta, "listo.mp4")
        if (origen.length() <= limite && video == "h264" && (audio.isBlank() || audio == "aac")) {
            correr(listOf("-i", origen.path, "-map", "0:v:0", "-map", "0:a:0?",
                "-c", "copy", "-movflags", "+faststart", salida.path), duracion, avance)
            if (salida.length() <= limite) return salida
        }

        val plan = Plan.calcular(limite, duracion)
            ?: throw Falla("Es muy largo para ${limite / 1_000_000} MB")
        comprimir(origen, salida, plan, duracion, avance)
        if (salida.length() > limite) {
            comprimir(origen, salida, plan.copy(video = plan.video * 85 / 100), duracion) {}
        }
        if (salida.length() > limite) throw Falla("No entra en ${limite / 1_000_000} MB")
        return salida
    }

    private fun comprimir(origen: File, salida: File, plan: Plan, duracion: Double, avance: (Float) -> Unit) {
        val comun = listOf("-i", origen.path, "-map", "0:v:0", "-vf", plan.filtro(),
            "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p",
            "-b:v", "${plan.video}k", "-passlogfile", File(carpeta, "pasada").path)
        // Primera pasada: mira el video. Segunda: reparte los bits donde más hacen falta.
        correr(comun + listOf("-pass", "1", "-an", "-f", "null", "/dev/null"), duracion) { avance(it * 0.4f) }
        correr(comun + listOf("-pass", "2", "-map", "0:a:0?", "-c:a", "aac", "-b:a", "${plan.audio}k",
            "-ac", "2", "-movflags", "+faststart", salida.path), duracion) { avance(0.4f + it * 0.6f) }
    }

    private fun proceso(programa: String, argumentos: List<String>, mezclar: Boolean): Process {
        val binarios = app.applicationInfo.nativeLibraryDir
        val paquetes = File(app.noBackupFilesDir, "youtubedl-android/packages").path
        return ProcessBuilder(listOf("$binarios/$programa") + argumentos)
            .directory(carpeta)
            .redirectErrorStream(mezclar)
            .apply {
                environment()["LD_LIBRARY_PATH"] = "$paquetes/python/usr/lib:$paquetes/ffmpeg/usr/lib"
                environment()["TMPDIR"] = app.cacheDir.path
            }.start()
    }

    private fun dato(archivo: File, vararg consulta: String): String {
        val p = proceso("libffprobe.so", listOf("-v", "error") + consulta +
            listOf("-of", "default=nw=1:nk=1", archivo.path), true)
        val texto = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return texto.lineSequence().firstOrNull().orEmpty().trim()
    }

    private fun correr(argumentos: List<String>, duracion: Double, avance: (Float) -> Unit) {
        revisar()
        val p = proceso("libffmpeg.so", listOf("-hide_banner", "-loglevel", "error", "-nostdin", "-y",
            "-progress", "pipe:1", "-nostats") + argumentos, false)
        ffmpeg = p
        val errores = StringBuffer()
        val lector = thread {
            try {
                p.errorStream.bufferedReader().forEachLine { if (errores.length < 4000) errores.append(it).append('\n') }
            } catch (_: Exception) {
            }
        }
        try {
            p.inputStream.bufferedReader().forEachLine { linea ->
                if (linea.startsWith("out_time_us=")) {
                    val segundos = (linea.substringAfter('=').toLongOrNull() ?: 0L) / 1e6
                    avance((segundos / duracion).toFloat().coerceIn(0f, 1f))
                }
            }
        } catch (e: Exception) {
            revisar()
            throw Falla("No pude comprimirlo", e.toString())
        }
        val codigo = p.waitFor()
        lector.join(1000)
        ffmpeg = null
        revisar()
        if (codigo != 0) throw Falla("No pude comprimirlo", "ffmpeg $codigo\n$errores")
    }

    fun limpiar() {
        carpeta.deleteRecursively()
    }

    companion object {
        private val candado = Any()
        private const val PROCESO = "video"
        private const val UN_DIA = 24 * 60 * 60 * 1000L
        private const val GENERICO = "No se pudo bajar"
    }
}
