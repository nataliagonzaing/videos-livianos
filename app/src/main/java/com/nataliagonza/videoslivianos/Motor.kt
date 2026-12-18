package com.nataliagonza.videoslivianos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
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
    private val espera = File(app.cacheDir, "recorte")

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
        // Al instalar una versión nueva de la app, usa el yt-dlp que viene con ella
        val prefs = app.getSharedPreferences("motor", Context.MODE_PRIVATE)
        val version = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
        if (prefs.getLong("version", 0) != version) {
            File(app.noBackupFilesDir, "youtubedl-android/yt-dlp").deleteRecursively()
        }
        try {
            YoutubeDL.getInstance().init(app)
            FFmpeg.getInstance().init(app)
        } catch (e: Exception) {
            throw Falla("No pude iniciar", e.toString())
        }
        prefs.edit().putLong("version", version).apply()
    }

    // ---------- 1. Previsualizar ----------

    fun previsualizar(url: String): Previa {
        espera.deleteRecursively()
        preparar()
        revisar()
        val texto = explicando {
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

    /** Traduce los errores de yt-dlp a un mensaje corto. */
    private fun <T> explicando(accion: () -> T): T = try {
        accion()
    } catch (e: Exception) {
        revisar()
        throw Falla(explicar(e.message), e.message.orEmpty())
    }

    private fun explicar(error: String?): String {
        val e = error.orEmpty().lowercase()
        return when {
            "unsupported url" in e || "is not a valid url" in e -> "Ese enlace no sirve"
            "unable to resolve" in e || "no address associated" in e ||
                "network is unreachable" in e || "name resolution" in e -> "Sin conexión"
            "not a bot" in e || "too many requests" in e || "429" in e -> "La página pide esperar un rato"
            "private" in e || "log in" in e || "login" in e || "sign in" in e ||
                "cookies" in e -> PIDE_SESION
            "no space left" in e -> "No hay espacio en el celular"
            else -> "No se pudo bajar"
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
            explicando { bajar(pedido(url)) }
        }
        revisar()
        return carpeta.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.maxByOrNull { it.length() } ?: throw Falla("No encontré un video")
    }

    /** Aparta lo recién bajado para poder verlo mientras se elige el recorte. */
    fun apartar(bajado: File): File {
        espera.deleteRecursively()
        espera.mkdirs()
        val destino = File(espera, bajado.name)
        if (!bajado.renameTo(destino)) bajado.copyTo(destino, true)
        return destino
    }

    /** Abre un video del celular. Lo copia, porque el permiso para leerlo es solo por un rato. */
    fun traer(uri: Uri): Previa {
        espera.deleteRecursively()
        espera.mkdirs()
        var nombre = "Video"
        var peso = 0L
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use {
                    if (it.moveToFirst()) {
                        nombre = it.getString(0) ?: nombre
                        peso = it.getLong(1)
                    }
                }
        } catch (_: Exception) {
            // Sin nombre ni peso se puede seguir igual
        }
        // Además de la copia tiene que quedar lugar para el resultado
        if (peso + 150_000_000 > espera.usableSpace) throw Falla("No hay espacio en el celular")
        val copia = File(espera, "video.mp4")
        try {
            app.contentResolver.openInputStream(uri)!!.use { entrada ->
                copia.outputStream().use { salida ->
                    val bloque = ByteArray(1 shl 18)
                    while (true) {
                        revisar()
                        val n = entrada.read(bloque)
                        if (n < 0) break
                        salida.write(bloque, 0, n)
                    }
                }
            }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            throw Falla("No pude abrir el video", e.toString())
        }
        val lector = MediaMetadataRetriever()
        try {
            lector.setDataSource(copia.path)
            val duracion = lector.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
            if (duracion <= 0 || lector.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == null)
                throw Falla("No pude abrir el video", "Duración: $duracion")
            val titulo = nombre.substringBeforeLast('.').ifBlank { "Video" }
            return Previa("", titulo, duracion / 1000, lector.getFrameAtTime(0)).apply { archivo = copia }
        } catch (e: RuntimeException) {
            throw Falla("No pude abrir el video", e.toString())
        } finally {
            lector.release()
        }
    }

    /** Prepara un video que ya está en el celular, para recortarlo o comprimirlo. */
    fun copiar(uri: Uri): File {
        preparar()
        carpeta.deleteRecursively()
        carpeta.mkdirs()
        // Los archivos propios se usan directo, sin duplicarlos
        if (uri.scheme == "file") return File(uri.path!!).takeIf { it.exists() } ?: throw Falla("No encontré el video")
        val copia = File(carpeta, "video.mp4")
        try {
            app.contentResolver.openInputStream(uri)!!.use { entrada -> copia.outputStream().use { entrada.copyTo(it) } }
        } catch (e: Exception) {
            throw Falla("No encontré el video", e.toString())
        }
        return copia
    }

    // ---------- 3. Comprimir ----------

    /** Devuelve un MP4 que pesa menos que el límite. Si ya entraba, no toca la calidad. */
    fun alivianar(origen: File, limite: Long, recorte: Recorte?, avance: (Float) -> Unit): File {
        val entera = dato(origen, "-show_entries", "format=duration").toDoubleOrNull() ?: 0.0
        val video = dato(origen, "-select_streams", "v:0", "-show_entries", "stream=codec_name")
        val audio = dato(origen, "-select_streams", "a:0", "-show_entries", "stream=codec_name")
        if (video.isBlank()) throw Falla("Ese enlace no tiene video")
        if (entera <= 0) throw Falla("No pude leer el video")
        val duracion = recorte?.segundos?.coerceAtMost(entera) ?: entera

        val salida = File(carpeta, "listo.mp4")
        if (recorte == null && origen.length() <= limite && video == "h264" && (audio.isBlank() || audio == "aac")) {
            correr(listOf("-i", origen.path, "-map", "0:v:0", "-map", "0:a:0?",
                "-c", "copy", "-movflags", "+faststart", salida.path), duracion, avance)
            if (salida.length() <= limite) return salida
        }

        var plan = Plan.calcular(limite, duracion)
            ?: throw Falla("Es muy largo para ${limite / 1_000_000} MB")
        if (recorte != null) {
            // Un pedazo no mejora por usar más bits que el original: solo pesaría más
            val original = (origen.length() * 8 / entera / 1000).toInt()
            plan = plan.copy(video = minOf(plan.video, maxOf(300, original * 3 / 2)))
        }
        comprimir(origen, salida, plan, recorte, duracion, avance)
        if (salida.length() > limite) {
            comprimir(origen, salida, plan.copy(video = plan.video * 85 / 100), recorte, duracion) {}
        }
        if (salida.length() > limite) throw Falla("No entra en ${limite / 1_000_000} MB")
        return salida
    }

    private fun comprimir(origen: File, salida: File, plan: Plan, recorte: Recorte?, duracion: Double,
                          avance: (Float) -> Unit) {
        val desde = if (recorte == null) emptyList()
            else listOf("-ss", "${recorte.inicio}ms", "-t", "${recorte.fin - recorte.inicio}ms")
        val comun = desde + listOf("-i", origen.path, "-map", "0:v:0", "-vf", plan.filtro(),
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
        const val PIDE_SESION = "Es privado o pide iniciar sesión"
    }
}
