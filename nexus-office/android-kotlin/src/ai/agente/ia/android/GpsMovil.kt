package ai.agente.ia.android

import ai.agente.ia.nucleo.Ubicacion
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper

/**
 * GPS del movil para la herramienta ubicacion_actual (sin internet). La posicion se queda en memoria del proceso y
 * solo la ve un agente si el usuario aprueba cada consulta (esta fuera de Termux). La usa la pantalla mientras esta
 * abierta y el servicio en segundo plano si Android lo permite («Permitir siempre»).
 */
class GpsMovil(ctx: Context) {
    private val ctx = ctx.applicationContext
    private var mgr: LocationManager? = null
    private var oyente: LocationListener? = null

    companion object {
        @Volatile private var ultima: Location? = null
        fun ultima(): Ubicacion? = ultima?.let { Ubicacion(it.latitude, it.longitude, if (it.hasAccuracy()) it.accuracy.toDouble() else 0.0, it.provider ?: "gps", it.time / 1000.0) }
        fun permiso(c: Context) = Build.VERSION.SDK_INT < 23 ||
            c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        fun permisoFondo(c: Context) = permiso(c) && (Build.VERSION.SDK_INT < 29 ||
            c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED)
        fun activa(c: Context) = c.getSharedPreferences("agente", Context.MODE_PRIVATE).getBoolean("gps_movil", false)
        fun recordar(c: Context, on: Boolean) = c.getSharedPreferences("agente", Context.MODE_PRIVATE).edit().putBoolean("gps_movil", on).apply()
    }

    fun iniciar() {
        if (oyente != null || !permiso(ctx)) return
        val m = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        mgr = m
        val o = object : LocationListener {
            override fun onLocationChanged(l: Location) = guardar(l)
            @Deprecated("API antigua") override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
        }
        oyente = o
        try {
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER))
                if (p in m.allProviders) m.requestLocationUpdates(p, 3000L, 2f, o, Looper.getMainLooper())
            for (p in m.allProviders) m.getLastKnownLocation(p)?.let { guardar(it) }
        } catch (_: SecurityException) { parar() } catch (_: IllegalArgumentException) { parar() }
    }

    fun parar() {
        try { oyente?.let { mgr?.removeUpdates(it) } } catch (_: SecurityException) {}
        oyente = null
    }

    private fun guardar(l: Location) {
        synchronized(GpsMovil::class.java) {
            // una posicion vieja o mucho peor que la que ya hay no sustituye a la buena
            val u = ultima
            if (u != null) {
                val dt = l.time - u.time
                if (dt < 0) return
                if (dt < 30000 && l.hasAccuracy() && u.hasAccuracy() && l.accuracy > u.accuracy * 3) return
            }
            ultima = l
        }
    }
}
