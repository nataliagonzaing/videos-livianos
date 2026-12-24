package com.nataliagonza.videoslivianos

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

/** Mantiene la grabación andando aunque uses otras apps. Muestra la solapa y la notificación. */
class GrabacionService : Service() {

    private val principal = Handler(Looper.getMainLooper())
    private var solapa: Solapa? = null

    private val reloj = object : Runnable {
        override fun run() {
            val g = grabadora ?: return
            solapa?.actualizar(g.segundos(), g.pausada)
            if (g.segundos() != ultimoAviso) {
                ultimoAviso = g.segundos()
                getSystemService(NotificationManager::class.java).notify(AVISO, aviso())
            }
            principal.postDelayed(this, 500)
        }
    }
    private var ultimoAviso = -1L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PAUSAR -> grabadora?.let { if (it.pausada) it.seguir() else it.pausar() }
            DETENER -> detener()
            EMPEZAR -> empezar(intent)
        }
        return START_NOT_STICKY
    }

    private fun empezar(intent: Intent) {
        if (grabadora != null) return
        val voz = intent.getBooleanExtra("voz", false)
        val sonido = intent.getBooleanExtra("sonido", false)
        limite = intent.getLongExtra("limite", Destino.DISCORD.limite)
        // Android pide mostrar la notificación antes de tocar la pantalla o el micrófono
        val tipo = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
            (if (voz) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        startForeground(AVISO, aviso(), tipo)
        @Suppress("DEPRECATION")
        val permiso = intent.getParcelableExtra<Intent>("permiso")
        val proyeccion = permiso?.let {
            getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(intent.getIntExtra("resultado", Activity.RESULT_CANCELED), it)
        }
        if (proyeccion == null) {
            fallar("No pude empezar a grabar", "Sin permiso de captura")
            return
        }
        // Tamaño: el lado corto en 720, como los videos livianos
        val m = resources.displayMetrics
        val escala = minOf(1f, 720f / minOf(m.widthPixels, m.heightPixels))
        val ancho = (m.widthPixels * escala).toInt() / 2 * 2
        val alto = (m.heightPixels * escala).toInt() / 2 * 2
        val carpeta = File(cacheDir, "grabacion").apply { deleteRecursively(); mkdirs() }
        archivo = File(carpeta, "grabacion.mp4")
        try {
            grabadora = Grabadora(proyeccion, archivo!!, ancho, alto, m.densityDpi, voz, sonido) { detener() }
                .also { it.empezar() }
        } catch (e: Exception) {
            grabadora = null
            fallar("No pude empezar a grabar", e.stackTraceToString())
            return
        }
        Tablero.poner(Estado.Grabando)
        if (Settings.canDrawOverlays(this)) solapa = Solapa(this).also { it.mostrar() }
        principal.post(reloj)
    }

    private fun detener() {
        val g = grabadora ?: return
        grabadora = null
        principal.removeCallbacks(reloj)
        solapa?.sacar()
        solapa = null
        val video = archivo!!
        Tablero.poner(Estado.Guardando)
        abrirApp()
        thread {
            g.terminar()
            val previa = describir(video)
            if (previa == null) fallar("La grabación quedó vacía", "")
            else {
                Tablero.poner(Estado.Cortar(previa, video))
                abrirApp()
            }
            principal.post {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun describir(video: File): Previa? {
        if (!video.exists() || video.length() < 1000) return null
        val lector = MediaMetadataRetriever()
        return try {
            lector.setDataSource(video.path)
            val ms = lector.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
            if (ms < 500) return null
            val nombre = "Grabación " + SimpleDateFormat("d/M HH:mm", Locale("es", "AR")).format(Date())
            Previa("", nombre, ms / 1000, lector.getFrameAtTime(0)).apply { archivo = video }
        } catch (_: Exception) {
            null
        } finally {
            lector.release()
        }
    }

    private fun fallar(mensaje: String, detalle: String) {
        Tablero.poner(Estado.Error(mensaje, detalle, null))
        abrirApp()
        principal.post {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun abrirApp() {
        try {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            // Si Android no deja abrirla, el video igual queda esperando al abrir la app
        }
    }

    private fun aviso(): Notification {
        val avisos = getSystemService(NotificationManager::class.java)
        avisos.createNotificationChannel(NotificationChannel("grabacion", "Grabación", NotificationManager.IMPORTANCE_LOW))
        val g = grabadora
        val abrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pausa = PendingIntent.getService(this, 1, Intent(this, GrabacionService::class.java).setAction(PAUSAR),
            PendingIntent.FLAG_IMMUTABLE)
        // Detener pasa por la app, así Android la deja abrirse con el video
        val fin = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).setAction(DETENER),
            PendingIntent.FLAG_IMMUTABLE)
        val tiempo = g?.let { reloj(it.segundos()) } ?: "0:00"
        return Notification.Builder(this, "grabacion")
            .setSmallIcon(R.drawable.ic_grabar)
            .setColor(getColor(R.color.rosa))
            .setContentTitle(if (g?.pausada == true) "En pausa · $tiempo" else "Grabando · $tiempo")
            .setContentText(g?.let { "%.1f MB".format(Locale("es", "AR"), it.bytes / 1e6) } ?: "")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(abrir)
            .addAction(Notification.Action.Builder(null, if (g?.pausada == true) "Seguir" else "Pausar", pausa).build())
            .addAction(Notification.Action.Builder(null, "Detener", fin).build())
            .build()
    }

    override fun onDestroy() {
        principal.removeCallbacks(reloj)
        solapa?.sacar()
        super.onDestroy()
    }

    /** Solapa traslúcida al costado: se mueve arrastrando las rayitas y se esconde con un toque en ellas. */
    private inner class Solapa(private val c: Context) {
        private val ventanas = c.getSystemService(WindowManager::class.java)
        private fun dp(n: Int) = (n * c.resources.displayMetrics.density).toInt()
        private val tiempo = TextView(c).apply {
            textSize = 14f
            setTextColor(CLARO)
            typeface = c.resources.getFont(R.font.archivo)
            fontVariationSettings = "'wght' 800, 'wdth' 110"
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
        }
        private val punto = View(c).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ROSA) }
        }
        private val pausa = icono(R.drawable.ic_pausa, CLARO, "Pausar") {
            grabadora?.let { if (it.pausada) it.seguir() else it.pausar() }
        }
        private val parar = icono(R.drawable.ic_detener, FONDO, "Detener") { detener() }.apply {
            setBackgroundColor(0xCCFB0783.toInt())
        }
        private val contenido = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(punto, LinearLayout.LayoutParams(dp(11), dp(11)).apply { topMargin = dp(4) })
            addView(tiempo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            addView(pausa, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(parar, LinearLayout.LayoutParams(dp(42), dp(42)).apply { bottomMargin = dp(8) })
        }
        private val rayitas = ImageView(c).apply {
            setImageResource(R.drawable.ic_rayitas)
            setColorFilter(SUAVE)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Mover o esconder"
        }
        /** Achicada: solo una rayita finita y transparente, para que casi no salga en el video. */
        // Se ve una línea finita, pero se puede tocar en una franja mucho más ancha
        private val barrita = LinearLayout(c).apply {
            gravity = Gravity.END
            visibility = View.GONE
            contentDescription = "Mostrar controles"
            addView(View(c).apply { setBackgroundColor(ROSA); alpha = 0.4f }, LinearLayout.LayoutParams(dp(5), dp(96)))
        }
        private val raiz = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(rayitas, LinearLayout.LayoutParams(dp(56), dp(36)))
            addView(contenido)
            addView(barrita, LinearLayout.LayoutParams(dp(40), dp(96)))
        }
        private val fondo = GradientDrawable().apply {
            setColor(0x80170E25.toInt())
            setStroke(dp(2), 0x73FB0783)
        }
        private val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            y = dp(250)
        }
        private val achicar = Runnable { achicada(true) }

        private fun icono(recurso: Int, color: Int, nombre: String, accion: () -> Unit) = ImageView(c).apply {
            setImageResource(recurso)
            setColorFilter(color)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = nombre
            setOnClickListener { accion(); despertar() }
        }

        private fun achicada(si: Boolean) {
            rayitas.visibility = if (si) View.GONE else View.VISIBLE
            contenido.visibility = rayitas.visibility
            barrita.visibility = if (si) View.VISIBLE else View.GONE
            raiz.background = if (si) null else fondo
            if (!si) despertar()
        }

        /** Cada vez que la tocás, se queda visible unos segundos y después se achica sola. */
        private fun despertar() {
            principal.removeCallbacks(achicar)
            principal.postDelayed(achicar, 4000)
        }

        init {
            raiz.background = fondo
            var inicioY = 0f
            var posicion = 0
            var movida = false
            val arrastrar = View.OnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { inicioY = e.rawY; posicion = params.y; movida = false; principal.removeCallbacks(achicar) }
                    MotionEvent.ACTION_MOVE -> {
                        val d = e.rawY - inicioY
                        if (abs(d) > dp(6)) movida = true
                        if (movida) {
                            params.y = (posicion + d.toInt()).coerceIn(0, c.resources.displayMetrics.heightPixels - dp(80))
                            ventanas.updateViewLayout(raiz, params)
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!movida) v.performClick()
                        // Un toque en la rayita la agranda; un toque en las rayitas de arriba la achica
                        if (!movida) achicada(v === rayitas) else despertar()
                    }
                }
                true
            }
            rayitas.setOnTouchListener(arrastrar)
            barrita.setOnTouchListener(arrastrar)
        }

        fun mostrar() {
            ventanas.addView(raiz, params)
            despertar()
        }

        fun sacar() {
            try { ventanas.removeView(raiz) } catch (_: Exception) {}
        }

        fun actualizar(segundos: Long, pausada: Boolean) {
            tiempo.text = reloj(segundos)
            punto.alpha = if (pausada) 0.3f else 1f
            pausa.setImageResource(if (pausada) R.drawable.ic_grabar else R.drawable.ic_pausa)
            pausa.contentDescription = if (pausada) "Seguir" else "Pausar"
        }
    }

    companion object {
        private const val AVISO = 7
        const val EMPEZAR = "empezar"
        const val PAUSAR = "pausar"
        const val DETENER = "detener"

        @Volatile var grabadora: Grabadora? = null
            private set
        @Volatile var limite = Destino.DISCORD.limite
            private set
        private var archivo: File? = null

        fun reloj(s: Long) = "%d:%02d".format(s / 60, s % 60)

        fun empezar(c: Context, resultado: Int, permiso: Intent, voz: Boolean, sonido: Boolean, destino: Destino) {
            c.startForegroundService(Intent(c, GrabacionService::class.java).setAction(EMPEZAR)
                .putExtra("resultado", resultado).putExtra("permiso", permiso)
                .putExtra("voz", voz).putExtra("sonido", sonido).putExtra("limite", destino.limite))
        }

        fun mandar(c: Context, accion: String) {
            if (grabadora == null) return
            c.startService(Intent(c, GrabacionService::class.java).setAction(accion))
        }
    }
}
