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
    private var arrastrando = false
    private val reloj = object : Runnable {
        override fun run() {
            if (!arrastrando && video.isPlaying) barra.progress = video.currentPosition
            postDelayed(this, 200)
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
            barra.visibility = VISIBLE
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

    private fun alternar() {
        if (video.isPlaying) {
            video.pause()
            boton.visibility = VISIBLE
            contentDescription = "Reproducir"
            return
        }
        if (!cargado) {
            cargado = true
            video.visibility = VISIBLE
            video.setVideoURI(uri)
        }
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
        video.stopPlayback()
        super.onDetachedFromWindow()
    }
}
