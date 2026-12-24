package com.nataliagonza.videoslivianos

import android.annotation.SuppressLint
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Graba la pantalla en un MP4 liviano.
 * La imagen sale de una "pantalla virtual" que copia la real y entra directo al compresor de video.
 * Tu voz y el sonido del celular se leen por separado y se suman en una sola pista de audio.
 */
class Grabadora(
    private val proyeccion: MediaProjection,
    private val destino: File,
    private val ancho: Int,
    private val alto: Int,
    private val dpi: Int,
    private val conVoz: Boolean,
    private val conSonido: Boolean,
    private val alTerminarSolo: () -> Unit,
) {
    private lateinit var video: MediaCodec
    private lateinit var superficie: Surface
    private var pantalla: VirtualDisplay? = null
    private var audio: MediaCodec? = null
    private val microfono = mutableListOf<AudioRecord>()
    private val muxer = Mezclador(destino, if (conVoz || conSonido) 2 else 1)
    private val hilos = mutableListOf<Thread>()

    @Volatile private var terminando = false
    @Volatile var pausada = false
        private set

    /** Momento de inicio y pausas, en microsegundos del reloj del sistema. */
    private val inicio = System.nanoTime() / 1000
    private val pausas = mutableListOf<LongArray>()

    val bytes get() = muxer.bytes

    /** Segundos grabados, sin contar las pausas. */
    fun segundos(): Long {
        val ahora = System.nanoTime() / 1000
        return (ahora - inicio - pausado(ahora)) / 1_000_000
    }

    private fun pausado(hasta: Long): Long = synchronized(pausas) {
        pausas.sumOf { (a, b) -> if (a >= hasta) 0 else minOf(if (b == 0L) hasta else b, hasta) - a }
    }

    private fun enPausa(t: Long): Boolean = synchronized(pausas) {
        pausas.any { (a, b) -> t >= a && (b == 0L || t < b) }
    }

    fun empezar() {
        // Android pide registrar esto antes de crear la pantalla virtual
        proyeccion.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // Se cortó desde Android (por ejemplo, desde la barra de estado)
                if (!terminando) Handler(Looper.getMainLooper()).post(alTerminarSolo)
            }
        }, Handler(Looper.getMainLooper()))

        val formato = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, ancho, alto).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            // Unos 2 Mbps: la pantalla tiene mucho color plano y se comprime bien
            setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            // Si la pantalla no cambia, igual manda cuadros: así el video no se congela
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 30f)
        }
        video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            video.configure(formato, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (_: Exception) {
            // Algunos celulares no aceptan el límite de cuadros: se prueba sin él
            formato.removeKey(MediaFormat.KEY_MAX_FPS_TO_ENCODER)
            video.configure(formato, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        superficie = video.createInputSurface()
        video.start()
        pantalla = proyeccion.createVirtualDisplay("Videos Livianos", ancho, alto, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, superficie, null, null)
        hilos += thread(name = "video") { vaciar(video, true) }

        if (conVoz || conSonido) {
            prepararAudio()
            val a = audio!!
            hilos += thread(name = "audio") { leerAudio(a) }
            hilos += thread(name = "audio-salida") { vaciar(a, false) }
        }
    }

    @SuppressLint("MissingPermission") // La pantalla pide el permiso del micrófono antes de llegar acá
    private fun prepararAudio() {
        val formato = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(MUESTRAS)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val buffer = maxOf(AudioRecord.getMinBufferSize(MUESTRAS, AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT), BLOQUE * 4) * 2
        if (conVoz) {
            // Fuente de "llamada": el celular ya le aplica su filtro de ruido y de eco
            val mono = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(MUESTRAS).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            val voz = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(mono).setBufferSizeInBytes(buffer).build()
            // Y por si acaso, los filtros de Android encendidos a mano
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(voz.audioSessionId)?.enabled = true
            if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(voz.audioSessionId)?.enabled = true
            microfono += voz
        }
        if (conSonido) {
            val config = AudioPlaybackCaptureConfiguration.Builder(proyeccion)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            microfono += AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(formato).setBufferSizeInBytes(buffer).build()
        }
        microfono.forEach { it.startRecording() }
        audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, MUESTRAS, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, BLOQUE * 4 * 2)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
    }

    /** Lee las fuentes de sonido, las suma y se las pasa al compresor de audio. */
    private fun leerAudio(codec: MediaCodec) {
        val muestras = BLOQUE * 2 // estéreo: izquierda y derecha intercaladas
        val canales = microfono.map { it.channelCount }
        val partes = microfono.mapIndexed { i, _ -> ShortArray(BLOQUE * canales[i]) }
        val suma = ShortArray(muestras)
        var escritas = 0L
        while (!terminando) {
            // Cada fuente entrega la misma cantidad de "cuadros" de sonido
            val cuadros = microfono.mapIndexed { i, r ->
                r.read(partes[i], 0, BLOQUE * canales[i], AudioRecord.READ_BLOCKING) / canales[i]
            }
            if (pausada) continue
            val c = cuadros.filter { it > 0 }.minOrNull() ?: continue
            val n = c * 2
            for (k in 0 until c) {
                var izq = 0
                var der = 0
                partes.forEachIndexed { i, p ->
                    // La voz viene en mono: va igual a los dos lados
                    if (canales[i] == 1) { izq += p[k]; der += p[k] } else { izq += p[2 * k]; der += p[2 * k + 1] }
                }
                suma[2 * k] = izq.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                suma[2 * k + 1] = der.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            val tiempo = escritas * 1_000_000 / MUESTRAS
            escribir(codec, suma, n, tiempo, false)
            escritas += n / 2
        }
        escribir(codec, suma, 0, escritas * 1_000_000 / MUESTRAS, true)
    }

    private fun escribir(codec: MediaCodec, datos: ShortArray, n: Int, tiempo: Long, fin: Boolean) {
        val i = codec.dequeueInputBuffer(20_000)
        if (i < 0) return
        val b = codec.getInputBuffer(i)!!
        b.clear()
        b.order(ByteOrder.nativeOrder()).asShortBuffer().put(datos, 0, n)
        codec.queueInputBuffer(i, 0, n * 2, tiempo, if (fin) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
    }

    /** Saca lo comprimido y lo guarda en el MP4, corrigiendo los tiempos de las pausas. */
    private fun vaciar(codec: MediaCodec, esVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        var pista = -1
        var ultimo = -1L
        var base = inicio
        var primero = true
        while (true) {
            val i = codec.dequeueOutputBuffer(info, 20_000)
            when {
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> pista = muxer.agregar(codec.outputFormat)
                i >= 0 -> {
                    val fin = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!config && info.size > 0 && pista >= 0) {
                        var t = info.presentationTimeUs
                        var sirve = true
                        if (esVideo) {
                            // Por si el reloj de la pantalla no coincide con el de la app
                            if (primero && kotlin.math.abs(t - inicio) > 5_000_000) base = t - (System.nanoTime() / 1000 - inicio)
                            primero = false
                            sirve = !enPausa(t)
                            t = t - base - pausado(t)
                        }
                        if (sirve && t >= 0 && t > ultimo) {
                            muxer.escribir(pista, codec.getOutputBuffer(i)!!, info, t)
                            ultimo = t
                        }
                    }
                    codec.releaseOutputBuffer(i, false)
                    if (fin) return
                }
                terminando && finPedido && i == MediaCodec.INFO_TRY_AGAIN_LATER -> return
            }
        }
    }

    @Volatile private var finPedido = false

    fun pausar() {
        if (pausada) return
        synchronized(pausas) { pausas += longArrayOf(System.nanoTime() / 1000, 0) }
        pausada = true
        pantalla?.surface = null
    }

    fun seguir() {
        if (!pausada) return
        synchronized(pausas) { pausas.last()[1] = System.nanoTime() / 1000 }
        pausada = false
        pantalla?.surface = superficie
    }

    /** Cierra todo y deja el MP4 listo. Tarda un momento: llamarla fuera de la pantalla. */
    fun terminar() {
        if (terminando) return
        if (pausada) seguir()
        terminando = true
        try { video.signalEndOfInputStream() } catch (_: Exception) {}
        hilos.forEach { it.join(4000) }
        finPedido = true
        hilos.forEach { it.join(1000) }
        listOfNotNull(video, audio).forEach { c ->
            try { c.stop() } catch (_: Exception) {}
            c.release()
        }
        microfono.forEach { try { it.stop() } catch (_: Exception) {}; it.release() }
        pantalla?.release()
        superficie.release()
        muxer.cerrar()
        try { proyeccion.stop() } catch (_: Exception) {}
    }

    companion object {
        private const val MUESTRAS = 44_100
        private const val BLOQUE = 1024
    }
}

/** Arma el MP4. Espera a tener la pista de video y la de audio antes de empezar a escribir. */
private class Mezclador(archivo: File, private val pistas: Int) {
    private val muxer = MediaMuxer(archivo.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var agregadas = 0
    private var empezado = false
    private val espera = mutableListOf<Triple<Int, ByteArray, MediaCodec.BufferInfo>>()

    @Volatile var bytes = 0L
        private set

    @Synchronized
    fun agregar(formato: MediaFormat): Int {
        val pista = muxer.addTrack(formato)
        if (++agregadas == pistas) {
            muxer.start()
            empezado = true
            espera.forEach { (p, d, i) -> muxer.writeSampleData(p, ByteBuffer.wrap(d), i) }
            espera.clear()
        }
        return pista
    }

    @Synchronized
    fun escribir(pista: Int, datos: ByteBuffer, info: MediaCodec.BufferInfo, tiempo: Long) {
        val copia = MediaCodec.BufferInfo().apply { set(0, info.size, tiempo, info.flags) }
        datos.position(info.offset).limit(info.offset + info.size)
        bytes += info.size
        if (empezado) muxer.writeSampleData(pista, datos, copia)
        else espera += Triple(pista, ByteArray(info.size).also { datos.get(it) }, copia)
    }

    @Synchronized
    fun cerrar() {
        try {
            if (empezado) muxer.stop()
        } catch (_: Exception) {
        }
        muxer.release()
    }
}
