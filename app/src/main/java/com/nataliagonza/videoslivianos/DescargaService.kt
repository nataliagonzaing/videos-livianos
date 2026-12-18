package com.nataliagonza.videoslivianos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import kotlin.concurrent.thread

/** Trabaja en segundo plano, con una notificación, para que se pueda usar el celular mientras tanto. */
class DescargaService : Service() {

    private var ultimoAviso = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, aviso(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        val (previa, destino, origen) = pendiente ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        pendiente = null
        val motor = Motor(applicationContext)
        actual = motor
        thread {
            try {
                if (destino == null) {
                    // Solo bajar: después se elige el pedazo viendo el video
                    mostrar(previa, Paso.BAJAR, 0f, true)
                    val bajado = motor.apartar(motor.descargar(previa.url) { mostrar(previa, Paso.BAJAR, it) })
                    previa.archivo = bajado
                    motor.limpiar()
                    actual = null
                    Tablero.poner(Estado.Cortar(previa, bajado))
                    return@thread
                }
                val recorte = previa.recorte
                // Si el video ya está en el celular no hay que bajarlo: la V arranca desde cero al comprimir
                val mitad = if (origen == null) 0.5f else 0f
                mostrar(previa, if (origen == null) Paso.BAJAR else Paso.COMPRIMIR, 0f, true)
                val original = if (origen != null) motor.copiar(origen)
                    else motor.descargar(previa.url) { mostrar(previa, Paso.BAJAR, it * mitad) }
                val peso = original.length()
                mostrar(previa, Paso.COMPRIMIR, mitad, true)
                val liviano = motor.alivianar(original, destino.limite, recorte) {
                    mostrar(previa, Paso.COMPRIMIR, mitad + it * (0.98f - mitad))
                }
                mostrar(previa, Paso.GUARDAR, 1f, true)
                val video = Historial(applicationContext).guardar(liviano, previa, destino,
                    if (recorte == null) peso else liviano.length())
                Tablero.poner(Estado.Listo(video))
            } catch (_: InterruptedException) {
                Tablero.poner(Estado.Inicio)
            } catch (e: Falla) {
                Tablero.poner(Estado.Error(e.message!!, e.detalle, previa.url.ifEmpty { null }))
            } catch (e: Exception) {
                Tablero.poner(Estado.Error("Algo falló", e.stackTraceToString(), previa.url.ifEmpty { null }))
            } finally {
                if (actual === motor) {
                    motor.limpiar()
                    actual = null
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun mostrar(previa: Previa, paso: Paso, avance: Float, ya: Boolean = false) {
        val ahora = System.currentTimeMillis()
        if (!ya && ahora - ultimoAviso < 250) return
        ultimoAviso = ahora
        Tablero.poner(Estado.Trabajando(previa, paso, avance))
        getSystemService(NotificationManager::class.java).notify(1, aviso((avance * 100).toInt()))
    }

    private fun aviso(porciento: Int): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("descargas", "Descargas", NotificationManager.IMPORTANCE_LOW))
        val abrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "descargas")
            .setSmallIcon(R.drawable.ic_bajar)
            .setColor(getColor(R.color.rosa))
            .setContentTitle("$porciento%")
            .setProgress(100, porciento, porciento == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(abrir)
            .build()
    }

    companion object {
        private var pendiente: Triple<Previa, Destino?, Uri?>? = null
        @Volatile private var actual: Motor? = null

        /** Con [origen] usa un video que ya está en el celular; sin él, lo baja. Sin [destino], solo lo baja. */
        fun empezar(contexto: Context, previa: Previa, destino: Destino?, origen: Uri? = null) {
            if (actual != null) return
            pendiente = Triple(previa, destino, origen)
            contexto.startForegroundService(Intent(contexto, DescargaService::class.java))
        }

        fun cancelar() {
            actual?.cancelar()
        }
    }
}
