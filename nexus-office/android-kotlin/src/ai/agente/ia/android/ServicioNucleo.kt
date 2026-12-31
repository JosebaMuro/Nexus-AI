package ai.agente.ia.android

import ai.agente.ia.nucleo.Nucleo
import ai.agente.ia.nucleo.Registro
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Servicio en primer plano que mantiene el nucleo de Agente IA (Kotlin) sirviendo en 127.0.0.1:PUERTO. Ya no hay
 * Python que descomprimir: arranca en segundos. Sigue vivo con la pantalla cerrada (notificacion para detenerlo).
 */
class ServicioNucleo : Service() {
    companion object {
        const val PUERTO = 8781
        const val ACCION_PARAR = "ai.agente.ia.PARAR"
        const val ACCION_REINICIAR = "ai.agente.ia.REINICIAR"
        const val ACCION_GPS = "ai.agente.ia.GPS"
        private const val CANAL = "agente"
        private const val CANAL_AVISOS = "avisos"
        @Volatile var estado = "parado"     // parado | arrancando | listo | error:<motivo>
        @Volatile var nucleo: Nucleo? = null
            private set

        fun avisar(ctx: Context, titulo: String, texto: String) {
            val nm = ctx.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CANAL_AVISOS, "Avisos de los agentes", NotificationManager.IMPORTANCE_DEFAULT))
            val abrir = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.notify((System.currentTimeMillis() % 100000).toInt() + 10, Notification.Builder(ctx, CANAL_AVISOS)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(titulo).setContentText(texto)
                .setStyle(Notification.BigTextStyle().bigText(texto)).setContentIntent(abrir).setAutoCancel(true).build())
        }
    }

    private var bloqueo: PowerManager.WakeLock? = null
    private var gps: GpsMovil? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACCION_PARAR -> { parar(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        }
        primerPlano()
        gpsFondo()
        if (intent?.action == ACCION_REINICIAR) { parar(); arrancar(forzar = true) } else arrancar()
        return START_STICKY
    }

    private fun primerPlano() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CANAL, "Agente IA en segundo plano", NotificationManager.IMPORTANCE_LOW))
        val abrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val detener = PendingIntent.getService(this, 1, Intent(this, ServicioNucleo::class.java).setAction(ACCION_PARAR), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CANAL).setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Agente IA está activo")
            .setContentText("Tu asistente y su Termux funcionan en este móvil")
            .setContentIntent(abrir)
            .addAction(Notification.Action.Builder(null, "Detener", detener).build())
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
    }

    /*
     * Arrancar y parar van en un solo hilo, en orden: antes, «Reintentar» o «Reiniciar» mientras el nucleo aun
     * arrancaba (o tras un fallo al abrir el puerto) dejaba el anterior vivo y creaba otro, y quedaban dos o mas
     * nucleos con su Mundo y su agente de bolsa pidiendo lo mismo a la vez (lineas repetidas en el registro).
     */
    private val cola = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "agente-arranque") }

    private fun arrancar(forzar: Boolean = false) {
        if (!forzar && (nucleo != null || estado == "arrancando")) return
        estado = "arrancando"
        Registro.aSistema = { nivel, m -> if (nivel.startsWith("ERROR")) android.util.Log.e("AgenteIA", m) else android.util.Log.i("AgenteIA", m) }
        cola.execute {
            if (nucleo != null) { estado = "listo"; return@execute }
            var n: Nucleo? = null
            try {
                n = Nucleo(PlataformaAndroid(applicationContext))
                n.arrancar(n.config.texto("server.host", "127.0.0.1"), PUERTO)   // 0.0.0.0 si se abre a la red local
                nucleo = n
                estado = "listo"
                bloqueo = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AgenteIA:nucleo").apply {
                    setReferenceCounted(false); acquire()
                }
            } catch (e: Throwable) {
                android.util.Log.e("AgenteIA", "No arranca el nucleo", e)
                try { n?.parar() } catch (_: Throwable) {}   // que no quede medio nucleo con sus hilos de fondo
                estado = "error:${e.javaClass.simpleName}: ${e.message}"
            }
        }
    }

    /** Se encola detras de un arranque en curso: para el nucleo que este creando, no lo deja huerfano. */
    private fun parar() {
        cola.execute {
            try { nucleo?.parar() } catch (_: Exception) {}
            nucleo = null
            if (estado != "arrancando") estado = "parado"
            if (bloqueo?.isHeld == true) bloqueo?.release()
        }
    }

    /** GPS en segundo plano: solo si el usuario lo activo y dio «Permitir siempre». */
    private fun gpsFondo() {
        val g = gps ?: GpsMovil(this).also { gps = it }
        if (GpsMovil.activa(this) && GpsMovil.permisoFondo(this)) g.iniciar() else g.parar()
    }

    override fun onDestroy() {
        gps?.parar()
        parar()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
