package com.nataliagonza.videoslivianos

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.VideoView

/** Reproduce el video dentro de la app. Un toque reproduce o pausa; la barra sirve para adelantar. */
class Reproductor(
    contexto: Context,
    private val uri: Uri,
    imagen: Bitmap?,
    private val alFallar: () -> Unit,
) : FrameLayout(contexto) {

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private val video = VideoView(contexto).apply { visibility = INVISIBLE }
    private val portada = ImageView(contexto).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageBitmap(imagen)
    }
    private val boton = ImageView(contexto).apply {
        setImageResource(R.drawable.ic_reproducir)
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = Trapecio(dp(9).toFloat())
    }
    private val barra = SeekBar(contexto).apply {
        progressTintList = ColorStateList.valueOf(ROSA)
        thumbTintList = ColorStateList.valueOf(ROSA)
        progressBackgroundTintList = ColorStateList.valueOf(CLARO)
        contentDescription = "Avance del video"
        visibility = INVISIBLE
    }

    private var cargado = false
    private var preparado: MediaPlayer? = null
    private var rango: Recorte? = null
    private var buscando = false
    private var proximo: Int? = null
    private var arrastrando = false
    private val reloj = object : Runnable {
        override fun run() {
            if (video.isPlaying) {
                val ahora = video.currentPosition
                if (!arrastrando) barra.progress = ahora
                // Al recortar repite solo el pedazo elegido
                rango?.let { if (!buscando && (ahora >= it.fin || ahora < it.inicio - 400)) ir(it.inicio) }
            }
            postDelayed(this, 100)
        }
    }

    init {
        addView(video, LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        addView(portada, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(boton, LayoutParams(dp(72), dp(72), Gravity.CENTER))
        addView(barra, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { bottomMargin = dp(4) })
        contentDescription = "Reproducir"
        setOnClickListener { alternar() }

        video.setOnPreparedListener { reproductor ->
            reproductor.isLooping = true
            barra.max = video.duration.coerceAtLeast(1)
            if (rango == null) barra.visibility = VISIBLE
            preparado = reproductor
            reproductor.setOnSeekCompleteListener {
                portada.visibility = GONE
                buscando = false
                proximo?.let { proximo = null; ir(it) }
            }
            proximo?.let { proximo = null; ir(it) }
        }
        // La portada se saca recién cuando ya hay imagen, para que no parpadee en negro
        video.setOnInfoListener { _, aviso, _ ->
            if (aviso == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) portada.visibility = GONE
            false
        }
        video.setOnErrorListener { _, _, _ ->
            video.visibility = INVISIBLE
            portada.visibility = VISIBLE
            boton.visibility = VISIBLE
            barra.visibility = INVISIBLE
            cargado = false
            preparado = null
            buscando = false
            alFallar()
            true
        }
        barra.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, valor: Int, tocado: Boolean) {
                if (tocado) video.seekTo(valor)
            }
            override fun onStartTrackingTouch(b: SeekBar) { arrastrando = true }
            override fun onStopTrackingTouch(b: SeekBar) { arrastrando = false }
        })
    }

    /** Muestra un momento exacto. Si llegan muchos pedidos juntos, atiende solo el último. */
    private fun ir(ms: Int) {
        val reproductor = preparado
        if (reproductor == null || buscando) {
            proximo = ms
            return
        }
        try {
            buscando = true
            reproductor.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST)
        } catch (_: IllegalStateException) {
            buscando = false
        }
    }

    private fun cargar() {
        if (cargado) return
        cargado = true
        video.visibility = VISIBLE
        video.setVideoURI(uri)
    }

    /** Para recortar: limita lo que se reproduce y, si hay [momento], lo muestra en pausa. */
    fun recortar(nuevo: Recorte, momento: Int?) {
        rango = nuevo
        barra.visibility = INVISIBLE
        if (momento == null) return
        if (video.isPlaying) pausar()
        cargar()
        ir(momento)
    }

    private fun pausar() {
        video.pause()
        boton.visibility = VISIBLE
        contentDescription = "Reproducir"
    }

    private fun alternar() {
        if (video.isPlaying) {
            pausar()
            return
        }
        cargar()
        rango?.let { ir(it.inicio) }
        video.start()
        boton.visibility = GONE
        contentDescription = "Pausar"
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(reloj)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(reloj)
        preparado = null
        video.stopPlayback()
        super.onDetachedFromWindow()
    }
}
