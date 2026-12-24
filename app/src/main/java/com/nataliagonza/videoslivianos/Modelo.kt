package com.nataliagonza.videoslivianos

import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/** A dónde va el video: define el peso máximo y las apps que lo reciben. */
enum class Destino(val nombre: String, val megas: Int, val icono: Int, val paquetes: List<String>) {
    DISCORD("Discord", 19, R.drawable.ic_juego, listOf("com.discord")),
    WHATSAPP("WhatsApp", 60, R.drawable.ic_chat, listOf("com.whatsapp", "com.whatsapp.w4b"));

    val limite get() = megas * 1_000_000L
}

/** Lo que sabemos del video antes de bajarlo. */
class Previa(val url: String, val titulo: String, val segundos: Int, val imagen: Bitmap?) {
    /** Pedazo elegido; null es el video entero. */
    var recorte: Recorte? = null

    /** El video ya bajado pero sin guardar, mientras se elige qué pedazo usar. */
    var archivo: File? = null
}

/** Pedazo de un video, en milisegundos. */
data class Recorte(val inicio: Int, val fin: Int) {
    val segundos get() = (fin - inicio) / 1000.0
}

/** Un video ya guardado en la galería. */
class Guardado(
    val id: Long,
    val titulo: String,
    val uri: Uri,
    val destino: Destino,
    val pesoOriginal: Long,
    val peso: Long,
    var favorito: Boolean = false,
)

/** Error con un mensaje corto para mostrar y el detalle técnico aparte. */
class Falla(mensaje: String, val detalle: String = "") : Exception(mensaje)

enum class Paso { BAJAR, COMPRIMIR, GUARDAR }

sealed class Estado {
    object Inicio : Estado()
    class Buscando(val url: String) : Estado()
    class Elegir(val previa: Previa) : Estado()
    class Trabajando(val previa: Previa, val paso: Paso, val avance: Float) : Estado()
    class Listo(val video: Guardado) : Estado()
    class Recortar(val video: Guardado, var recorte: Recorte? = null) : Estado()
    class Cortar(val previa: Previa, val archivo: File) : Estado()
    /** La página no deja bajarlo desde acá: hay que guardarlo desde su propia app. */
    class Afuera(val url: String, val pagina: String, val mensaje: String, val consejo: String) : Estado()
    object Grabar : Estado()
    object Grabando : Estado()
    object Guardando : Estado()
    class Error(val mensaje: String, val detalle: String, val url: String?) : Estado()
}

/** Único lugar donde vive el estado: el servicio lo cambia y la pantalla lo dibuja. */
object Tablero {
    private val principal = Handler(Looper.getMainLooper())
    var oyente: ((Estado) -> Unit)? = null

    @Volatile
    var estado: Estado = Estado.Inicio
        private set

    fun poner(nuevo: Estado) {
        if (nuevo is Estado.Error) Log.w("Videos", "${nuevo.mensaje}: ${nuevo.detalle.take(1500)}")
        principal.post {
            estado = nuevo
            oyente?.invoke(nuevo)
        }
    }
}
