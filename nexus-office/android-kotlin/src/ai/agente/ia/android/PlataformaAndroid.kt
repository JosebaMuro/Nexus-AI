package ai.agente.ia.android

import ai.agente.ia.nucleo.Lienzo
import ai.agente.ia.nucleo.Plataforma
import ai.agente.ia.nucleo.Sql
import ai.agente.ia.nucleo.Ubicacion
import ai.agente.ia.nucleo.jo
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.net.ConnectivityManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import org.json.JSONObject
import java.io.File

/** SQLite del sistema (android.database.sqlite) con la interfaz Sql del nucleo. */
class SqlAndroid(f: File) : Sql {
    private val db: SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(f, null).apply { enableWriteAheadLogging() }
    private fun argumentos(args: Array<out Any?>): Array<Any?> = args.map { if (it is Boolean) (if (it) 1 else 0) else it }.toTypedArray()

    @Synchronized override fun ejecutar(sql: String, vararg args: Any?) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, argumentos(args))
    }

    @Synchronized override fun insertar(sql: String, vararg args: Any?): Long {
        val st = db.compileStatement(sql)
        argumentos(args).forEachIndexed { i, a ->
            when (a) {
                null -> st.bindNull(i + 1)
                is Long -> st.bindLong(i + 1, a)
                is Int -> st.bindLong(i + 1, a.toLong())
                is Double -> st.bindDouble(i + 1, a)
                is Float -> st.bindDouble(i + 1, a.toDouble())
                is ByteArray -> st.bindBlob(i + 1, a)
                else -> st.bindString(i + 1, a.toString())
            }
        }
        return st.use { it.executeInsert() }
    }

    @Synchronized override fun consulta(sql: String, vararg args: Any?): List<Map<String, Any?>> {
        val c = db.rawQuery(sql, args.map { if (it is Boolean) (if (it) "1" else "0") else it?.toString() }.toTypedArray())
        val out = ArrayList<Map<String, Any?>>()
        c.use {
            while (it.moveToNext()) {
                val fila = LinkedHashMap<String, Any?>()
                for (i in 0 until it.columnCount) fila[it.getColumnName(i)] = when (it.getType(i)) {
                    android.database.Cursor.FIELD_TYPE_NULL -> null
                    android.database.Cursor.FIELD_TYPE_INTEGER -> it.getLong(i)
                    android.database.Cursor.FIELD_TYPE_FLOAT -> it.getDouble(i)
                    android.database.Cursor.FIELD_TYPE_BLOB -> it.getBlob(i)
                    else -> it.getString(i)
                }
                out.add(fila)
            }
        }
        return out
    }

    @Synchronized override fun <T> transaccion(bloque: () -> T): T {
        db.beginTransaction()
        try { val v = bloque(); db.setTransactionSuccessful(); return v } finally { db.endTransaction() }
    }
}

/** El nucleo en el movil: datos de la app, assets de la APK, bibliotecas nativas, GPU (EGL), bateria, GPS y DNS. */
class PlataformaAndroid(private val ctx: Context) : Plataforma {
    override val datos: File = File(ctx.filesDir, "agente-ia").apply { mkdirs() }
    override val bibliotecasNativas: String = ctx.applicationInfo.nativeLibraryDir
    override fun apkPropia(): File? = File(ctx.applicationInfo.sourceDir)
    override val esAndroid = true
    private val info: JSONObject by lazy { leerInfo() }
    private val props: Map<String, String> by lazy { leerProps() }

    override fun abrirSql(fichero: File): Sql = SqlAndroid(fichero)

    override fun recurso(ruta: String): ByteArray? = try { ctx.assets.open(ruta).use { it.readBytes() } } catch (_: Exception) { null }

    override fun infoDispositivo(): JSONObject = info
    override fun propiedades(): Map<String, String> = props

    override fun bateria(): JSONObject {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val b: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val nivel = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val escala = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val enchufado = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return jo("t" to System.currentTimeMillis(), "thermal" to (if (Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else 0),
            "battery" to (if (nivel < 0) null else nivel * 100 / maxOf(1, escala)), "charging" to enchufado, "power_save" to pm.isPowerSaveMode)
    }

    override fun ubicacion(): Ubicacion? = if (GpsMovil.activa(ctx)) GpsMovil.ultima() else null

    override fun dnsActivos(): List<String> = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.getLinkProperties(cm.activeNetwork)?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()
    } catch (_: Exception) { emptyList() }

    override fun notificar(titulo: String, texto: String) = ServicioNucleo.avisar(ctx, titulo, texto)

    override fun decodificarImagen(datos: ByteArray): Lienzo? = try {
        android.graphics.BitmapFactory.decodeByteArray(datos, 0, datos.size)?.let { b ->
            Lienzo(b.width, b.height).also { l -> b.getPixels(l.px, 0, b.width, 0, 0, b.width, b.height); for (i in l.px.indices) l.px[i] = l.px[i] and 0xFFFFFF; b.recycle() }
        }
    } catch (_: Throwable) { null }

    override fun jpeg(img: Lienzo, calidad: Int): ByteArray? = try {
        val b = android.graphics.Bitmap.createBitmap(IntArray(img.px.size) { img.px[it] or (0xFF shl 24) }, img.w, img.h, android.graphics.Bitmap.Config.ARGB_8888)
        val out = java.io.ByteArrayOutputStream(); b.compress(android.graphics.Bitmap.CompressFormat.JPEG, calidad, out); b.recycle(); out.toByteArray()
    } catch (_: Throwable) { null }

    private fun leerProps(): Map<String, String> = try {
        val p = ProcessBuilder("/system/bin/getprop").redirectErrorStream(true).start()
        val t = p.inputStream.bufferedReader().readText(); p.waitFor()
        Regex("^\\[([^]]+)]: \\[([^]]*)]$", RegexOption.MULTILINE).findAll(t).associate { it.groupValues[1] to it.groupValues[2] }
    } catch (_: Exception) { emptyMap() }

    /** SoC y GPU para elegir CPU/GPU/NPU: la GPU se nombra con un contexto EGL de 1x1 fuera de pantalla. */
    private fun leerInfo(): JSONObject {
        val j = JSONObject()
        try {
            j.put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL).put("hardware", Build.HARDWARE)
                .put("board", Build.BOARD).put("sdk", Build.VERSION.SDK_INT)
            if (Build.VERSION.SDK_INT >= 31) j.put("soc_manufacturer", Build.SOC_MANUFACTURER).put("soc_model", Build.SOC_MODEL)
            for (f in ctx.packageManager.systemAvailableFeatures) {
                if (f.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION) j.put("vulkan_version", "${f.version shr 22}.${(f.version shr 12) and 0x3ff}")
                if (f.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL) j.put("vulkan_level", f.version)
            }
        } catch (_: Exception) {}
        var dpy = EGL14.EGL_NO_DISPLAY
        try {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val ver = IntArray(2)
            if (EGL14.eglInitialize(dpy, ver, 0, ver, 1)) {
                val cfg = arrayOfNulls<EGLConfig>(1); val nCfg = IntArray(1)
                val attrs = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
                if (EGL14.eglChooseConfig(dpy, attrs, 0, cfg, 0, 1, nCfg, 0) && nCfg[0] > 0) {
                    val c = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
                    val s = EGL14.eglCreatePbufferSurface(dpy, cfg[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
                    if (EGL14.eglMakeCurrent(dpy, s, s, c)) {
                        j.put("gl_renderer", GLES20.glGetString(GLES20.GL_RENDERER)).put("gl_vendor", GLES20.glGetString(GLES20.GL_VENDOR))
                            .put("gl_version", GLES20.glGetString(GLES20.GL_VERSION))
                        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    }
                    EGL14.eglDestroySurface(dpy, s); EGL14.eglDestroyContext(dpy, c)
                }
            }
        } catch (_: Exception) {
        } finally {
            if (dpy != EGL14.EGL_NO_DISPLAY) EGL14.eglTerminate(dpy)
        }
        return j
    }
}
