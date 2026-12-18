package com.nataliagonza.videoslivianos

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** Barra con dos manijas para elegir desde dónde hasta dónde. Los tiempos van en milisegundos. */
class BarraRecorte(
    contexto: Context,
    private val duracion: Int,
    inicial: Recorte,
    private val alCambiar: (Recorte, Int) -> Unit,
) : View(contexto) {

    var recorte = inicial
        private set

    private val pincel = Paint(Paint.ANTI_ALIAS_FLAG)
    private var moviendoInicio = true
    private val densidad = resources.displayMetrics.density
    private val margen = 14 * densidad
    private val minimo = minOf(MINIMO, duracion)

    private fun x(ms: Int) = margen + (width - 2 * margen) * ms / duracion

    fun moverInicio(ms: Int) {
        recorte = recorte.copy(inicio = ms.coerceIn(0, recorte.fin - minimo))
        avisar(recorte.inicio)
    }

    fun moverFin(ms: Int) {
        recorte = recorte.copy(fin = ms.coerceIn(recorte.inicio + minimo, duracion))
        avisar(recorte.fin)
    }

    private fun avisar(ms: Int) {
        invalidate()
        alCambiar(recorte, ms)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val ms = ((e.x - margen) / (width - 2 * margen) * duracion).toInt()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                moviendoInicio = abs(e.x - x(recorte.inicio)) <= abs(e.x - x(recorte.fin))
            }
            MotionEvent.ACTION_UP -> performClick()
        }
        if (moviendoInicio) moverInicio(ms) else moverFin(ms)
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(c: Canvas) {
        val medio = height / 2f
        val a = x(recorte.inicio)
        val b = x(recorte.fin)
        pincel.color = LINEA
        c.drawRect(margen, medio - 5 * densidad, width - margen, medio + 5 * densidad, pincel)
        pincel.color = ROSA
        c.drawRect(a, medio - 5 * densidad, b, medio + 5 * densidad, pincel)
        pincel.color = CLARO
        manija(c, a, -1)
        manija(c, b, 1)
    }

    /** Manija inclinada como los trazos de la V: apunta hacia afuera del pedazo elegido. */
    private fun manija(c: Canvas, x: Float, lado: Int) {
        val alto = 18 * densidad
        val medio = height / 2f
        c.drawPath(Path().apply {
            moveTo(x, medio - alto)
            lineTo(x + lado * 14 * densidad, medio - alto)
            lineTo(x + lado * 8 * densidad, medio + alto)
            lineTo(x, medio + alto)
            close()
        }, pincel)
    }

    companion object {
        /** Un pedazo dura al menos un segundo. */
        private const val MINIMO = 1000
    }
}
