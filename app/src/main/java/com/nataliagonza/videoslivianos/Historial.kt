package com.nataliagonza.videoslivianos

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Guarda los videos en la galería y recuerda los últimos, cada uno con su imagen. */
class Historial(private val app: Context) {

    private val prefs = app.getSharedPreferences("historial", Context.MODE_PRIVATE)
    private val imagenes = File(app.filesDir, "imagenes").apply { mkdirs() }

    fun imagen(v: Guardado): Bitmap? = BitmapFactory.decodeFile(File(imagenes, "${v.id}.jpg").path)

    fun guardar(archivo: File, previa: Previa, destino: Destino, pesoOriginal: Long): Guardado {
        val nombre = previa.titulo.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().take(60).ifBlank { "Video" }
        val ficha = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$nombre.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Videos Livianos")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val galeria = app.contentResolver
        val uri = galeria.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ficha)
            ?: throw Falla("No pude guardarlo")
        try {
            galeria.openOutputStream(uri)!!.use { salida -> archivo.inputStream().use { it.copyTo(salida) } }
            galeria.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            galeria.delete(uri, null, null)
            throw Falla("No pude guardarlo", e.toString())
        }
        val v = Guardado(System.currentTimeMillis(), previa.titulo, uri, destino, pesoOriginal, archivo.length())
        (if (previa.recorte != null) cuadro(archivo) ?: previa.imagen else previa.imagen ?: cuadro(archivo))?.let { original ->
            val ancho = minOf(720, original.width)
            val chica = Bitmap.createScaledBitmap(original, ancho,
                (original.height * ancho / original.width).coerceAtLeast(1), true)
            File(imagenes, "${v.id}.jpg").outputStream().use { chica.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        }
        val lista = lista()
        // Al llenarse salen los más viejos, pero nunca los favoritos
        val salen = lista.filter { !it.favorito }.drop(MAXIMO - 1).toSet()
        salen.forEach { File(imagenes, "${it.id}.jpg").delete() }
        escribir(listOf(v) + (lista - salen))
        return v
    }

    /** Para páginas que no dan imagen: usa un cuadro del propio video. */
    private fun cuadro(archivo: File): Bitmap? {
        val lector = MediaMetadataRetriever()
        return try {
            lector.setDataSource(archivo.path)
            lector.getFrameAtTime(500_000)
        } catch (_: Exception) {
            null
        } finally {
            lector.release()
        }
    }

    fun lista(): List<Guardado> {
        val json = JSONArray(prefs.getString("videos", "[]"))
        return (0 until json.length()).map { i ->
            val o = json.getJSONObject(i)
            Guardado(o.getLong("id"), o.getString("titulo"), Uri.parse(o.getString("uri")),
                Destino.valueOf(o.getString("destino")), o.getLong("original"), o.getLong("peso"),
                o.optBoolean("favorito"))
        }
    }

    /** Saca del historial los videos que se borraron desde la galería. */
    fun depurar() {
        val todos = lista()
        val quedan = todos.filter { existe(it.uri) }
        if (quedan.size == todos.size) return
        (todos - quedan.toSet()).forEach { File(imagenes, "${it.id}.jpg").delete() }
        escribir(quedan)
    }

    private fun existe(uri: Uri): Boolean = try {
        app.contentResolver.query(uri, arrayOf(MediaStore.Video.Media._ID), null, null, null)
            ?.use { it.moveToFirst() } ?: true
    } catch (_: Exception) {
        true
    }

    fun marcar(v: Guardado, favorito: Boolean) {
        v.favorito = favorito
        escribir(lista().onEach { if (it.id == v.id) it.favorito = favorito })
    }

    fun borrar(v: Guardado) {
        try {
            app.contentResolver.delete(v.uri, null, null)
        } catch (_: Exception) {
        }
        File(imagenes, "${v.id}.jpg").delete()
        escribir(lista().filter { it.id != v.id })
    }

    private fun escribir(videos: List<Guardado>) {
        val json = JSONArray()
        videos.forEach { v ->
            json.put(JSONObject().put("id", v.id).put("titulo", v.titulo).put("uri", v.uri.toString())
                .put("destino", v.destino.name).put("original", v.pesoOriginal).put("peso", v.peso)
                .put("favorito", v.favorito))
        }
        prefs.edit().putString("videos", json.toString()).apply()
    }

    companion object {
        private const val MAXIMO = 60
    }
}
