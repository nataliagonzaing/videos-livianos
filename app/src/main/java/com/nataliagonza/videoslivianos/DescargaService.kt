package com.nataliagonza.videoslivianos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlin.concurrent.thread

/** Trabaja en segundo plano, con una notificación, para que se pueda usar el celular mientras tanto. */
class DescargaService : Service() {

    private var ultimoAviso = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, aviso(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        val (previa, destino) = pendiente ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        pendiente = null
        val motor = Motor(applicationContext)
        actual = motor
        thread {
            try {
                mostrar(previa, Paso.BAJAR, 0f, true)
                val original = motor.descargar(previa.url) { mostrar(previa, Paso.BAJAR, it * 0.5f) }
                val peso = original.length()
                mostrar(previa, Paso.COMPRIMIR, 0.5f, true)
                val liviano = motor.alivianar(original, destino.limite) {
                    mostrar(previa, Paso.COMPRIMIR, 0.5f + it * 0.48f)
                }
                mostrar(previa, Paso.GUARDAR, 1f, true)
                val video = Historial(applicationContext).guardar(liviano, previa, destino, peso)
                Tablero.poner(Estado.Listo(video))
            } catch (_: InterruptedException) {
                Tablero.poner(Estado.Inicio)
            } catch (e: Falla) {
                Tablero.poner(Estado.Error(e.message!!, e.detalle, previa.url))
            } catch (e: Exception) {
                Tablero.poner(Estado.Error("Algo falló", e.stackTraceToString(), previa.url))
            } finally {
                motor.limpiar()
                if (actual === motor) actual = null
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
        private var pendiente: Pair<Previa, Destino>? = null
        @Volatile private var actual: Motor? = null

        fun empezar(contexto: Context, previa: Previa, destino: Destino) {
            if (actual != null) return
            pendiente = previa to destino
            contexto.startForegroundService(Intent(contexto, DescargaService::class.java))
        }

        fun cancelar() {
            actual?.cancelar()
        }
    }
}
