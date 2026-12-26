package ai.agente.ia.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Arranque al encender el movil (si el usuario lo activo en Sistema > Arranque automatico). */
class BootReceiver : BroadcastReceiver() {
    companion object {
        const val PREFS = "servicio"
        const val CLAVE = "arrancar_al_encender"
    }

    override fun onReceive(ctx: Context, intent: Intent?) {
        val a = intent?.action
        if (a != Intent.ACTION_BOOT_COMPLETED && a != "android.intent.action.LOCKED_BOOT_COMPLETED" && a != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(CLAVE, false)) return
        try { ctx.startForegroundService(Intent(ctx, ServicioNucleo::class.java)) } catch (_: Exception) {
            // el sistema puede negarlo (ahorro de bateria extremo): arrancara al abrir la app
        }
    }
}
