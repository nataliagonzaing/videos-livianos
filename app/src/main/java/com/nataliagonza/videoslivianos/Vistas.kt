package com.nataliagonza.videoslivianos

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.LinearInterpolator
import android.animation.ValueAnimator

const val FONDO = 0xFF06010F.toInt()
const val ROSA = 0xFFFB0783.toInt()
const val PANEL = 0xFF170E25.toInt()
const val LINEA = 0xFF43345A.toInt()
const val SUAVE = 0xFFBBAFCB.toInt()
const val CLARO = 0xFFFFF6FB.toInt()
const val VACIO = 0xFF2B1A40.toInt()

/** La V del ícono. Se llena de arriba hacia abajo según [avance] (0 a 1). */
class VistaV(contexto: Context) : View(contexto) {

    private val pincel = Paint(Paint.ANTI_ALIAS_FLAG)
    private var animacion: ValueAnimator? = null
    private var mostrado = 1f

    /** Mientras busca el video, la V se llena y se vacía sola. */
    var latiendo = false
        set(valor) {
            if (field == valor) return
            field = valor
            animacion?.cancel()
            if (valor) animacion = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = LinearInterpolator()
                addUpdateListener { mostrado = it.animatedValue as Float; invalidate() }
                start()
            }
        }

    fun poner(avance: Float, suave: Boolean = true) {
        latiendo = false
        animacion?.cancel()
        if (!suave || avance < mostrado) {
            mostrado = avance
            invalidate()
            return
        }
        animacion = ValueAnimator.ofFloat(mostrado, avance).apply {
            duration = 400
            addUpdateListener { mostrado = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animacion?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val escala = minOf(width / ANCHO, height / ALTO)
        c.translate((width - ANCHO * escala) / 2, (height - ALTO * escala) / 2)
        c.scale(escala, escala)
        c.translate(-IZQUIERDA, -ARRIBA)
        pincel.color = VACIO
        c.drawPath(FORMA, pincel)
        c.clipRect(0f, 0f, 1300f, ARRIBA + ALTO * mostrado)
        pincel.color = ROSA
        c.drawPath(FORMA, pincel)
    }

    companion object {
        private const val IZQUIERDA = 228f
        private const val ARRIBA = 205f
        private const val ANCHO = 844f
        private const val ALTO = 861f
        private val FORMA = Path().apply {
            moveTo(228f, 314f); lineTo(441f, 314f); lineTo(604f, 656f); lineTo(832f, 222f); lineTo(1072f, 205f)
            cubicTo(950f, 370f, 850f, 560f, 730f, 773f)
            lineTo(834f, 773f); lineTo(602f, 990f); lineTo(369f, 773f); lineTo(461f, 773f); close()
            addRect(368f, 1001f, 835f, 1066f, Path.Direction.CW)
        }
    }
}

/** Fondo con los lados inclinados, como los trazos de la V. */
class Trapecio(private val inclinacion: Float) : Drawable() {
    private val pincel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ROSA }

    override fun draw(c: Canvas) {
        val b = bounds
        c.drawPath(Path().apply {
            moveTo(b.left.toFloat(), b.top.toFloat()); lineTo(b.right.toFloat(), b.top.toFloat())
            lineTo(b.right - inclinacion, b.bottom.toFloat()); lineTo(b.left + inclinacion, b.bottom.toFloat()); close()
        }, pincel)
    }

    override fun setAlpha(alpha: Int) { pincel.alpha = alpha }
    override fun setColorFilter(filtro: ColorFilter?) { pincel.colorFilter = filtro }
    @Deprecated("Android lo pide igual")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
