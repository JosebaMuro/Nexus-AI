package ai.agente.ia.android

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import android.view.HapticFeedbackConstants
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/*
 * Agente IA para Android, edicion Kotlin: arranca el nucleo (ServicioNucleo) dentro del movil, sin Python, y muestra
 * la misma interfaz web que el escritorio a pantalla completa. El puente NexusApp es el mismo que el de la app
 * autonoma, asi que la interfaz no distingue entre ediciones salvo en lo que aun no esta portado.
 */
class MainActivity : Activity() {
    companion object {
        val INICIO = "http://127.0.0.1:${ServicioNucleo.PUERTO}/"
        const val ARRANQUE = "file:///android_asset/arranque.html"
        const val REQ_FICHERO = 1; const val REQ_VOZ = 2; const val REQ_GUARDAR = 3; const val REQ_NOTIF = 4
        const val REQ_MIC = 7; const val REQ_UBIC = 8; const val REQ_UBIC_FONDO = 9
    }

    private lateinit var web: WebView
    private val ui = Handler(Looper.getMainLooper())
    private var ficheros: ValueCallback<Array<Uri>>? = null
    private var tts: TextToSpeech? = null
    private var ttsListo = false
    private var reconocedor: SpeechRecognizer? = null
    private var idiomaVivo = ""
    private var ultimoNivel = 0L
    private var gps: GpsMovil? = null
    private var pendiente: ByteArray? = null
    private var pendienteNombre = ""
    private var modeloOfrecido = false

    override fun onCreate(estado: Bundle?) {
        super.onCreate(estado)
        window.statusBarColor = Color.parseColor("#04060c")
        window.navigationBarColor = Color.parseColor("#04060c")
        web = WebView(this).apply { setBackgroundColor(Color.parseColor("#04060c")) }
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            userAgentString = "$userAgentString NexusAndroid/${version()} (${forma()}; sw${resources.configuration.smallestScreenWidthDp}; autonomo; kotlin)"
        }
        web.addJavascriptInterface(Puente(), "NexusApp")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                if (u.host == "127.0.0.1" || u.scheme == "file") return false
                abrirFuera(u.toString())
                return true
            }
            override fun onReceivedError(v: WebView, req: WebResourceRequest, err: WebResourceError) {
                if (req.isForMainFrame && req.url.toString().startsWith(INICIO)) { v.loadUrl(ARRANQUE); esperarServidor() }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                ficheros?.onReceiveValue(null)
                ficheros = cb
                return try {
                    startActivityForResult(p.createIntent().putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.mode == FileChooserParams.MODE_OPEN_MULTIPLE), REQ_FICHERO)
                    true
                } catch (_: ActivityNotFoundException) { ficheros = null; false }
            }
        }
        web.setDownloadListener { url, _, disp, mime, _ -> descargar(url, URLUtil.guessFileName(url, disp, mime), mime) }
        tts = TextToSpeech(this) { st ->
            ttsListo = st == TextToSpeech.SUCCESS
            if (ttsListo) {
                tts?.language = Locale.getDefault()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) = js("window.__nexusSpoken && window.__nexusSpoken()")
                    @Deprecated("API antigua") override fun onError(id: String?) = js("window.__nexusSpoken && window.__nexusSpoken()")
                })
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        arrancarServicio(null)
        web.loadUrl(ARRANQUE)
        esperarServidor()
    }

    private fun arrancarServicio(accion: String?) {
        val i = Intent(this, ServicioNucleo::class.java)
        if (accion != null) i.action = accion
        startForegroundService(i)
    }

    /** Sondea /api/ping hasta que el nucleo responde (unos segundos: ya no hay Python que descomprimir). */
    private fun esperarServidor() {
        val t0 = System.currentTimeMillis()
        Thread({
            while (!isFinishing) {
                val st = ServicioNucleo.estado
                if (st.startsWith("error:")) { estadoArranque("error", st.removePrefix("error:")); return@Thread }
                if (ping()) { ui.post { web.loadUrl(INICIO) }; ofrecerModelo(); return@Thread }
                estadoArranque("starting", ((System.currentTimeMillis() - t0) / 1000).toString())
                try { Thread.sleep(400) } catch (_: InterruptedException) { return@Thread }
            }
        }, "agente-espera").start()
    }

    private fun ping(): Boolean = try {
        (URL(INICIO + "api/ping").openConnection() as HttpURLConnection).run { connectTimeout = 500; readTimeout = 1500; val ok = responseCode == 200; disconnect(); ok }
    } catch (_: Exception) { false }

    private fun estadoArranque(estado: String, detalle: String) =
        js("window.__nexusBoot && window.__nexusBoot(${JSONObject.quote(estado)},${JSONObject.quote(detalle)},'')")

    // ------------------------------------------------------------ el modelo adecuado a este movil
    /** Todo va en la APK salvo el modelo: se baja el recomendado para la RAM de este movil (con datos moviles, pregunta). */
    private fun ofrecerModelo() {
        if (modeloOfrecido) return
        modeloOfrecido = true
        try {
            val items = JSONObject(httpGet(INICIO + "api/models/recommended")).getJSONArray("items")
            var hay = false; var mejor: JSONObject? = null
            for (i in 0 until items.length()) {
                val m = items.getJSONObject(i)
                if (m.optString("kind") != "llm") continue
                if (m.optBoolean("installed")) hay = true
                if (m.optBoolean("best")) mejor = m
            }
            if (hay) { ofrecerAjuste(); return }
            val b = mejor ?: return
            val id = b.getString("id"); val nombre = "${b.optString("name", id)} (${b.optInt("size_mb")} MB)"
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (!cm.isActiveNetworkMetered) { bajarModelo(id, nombre); return }
            ui.post {
                AlertDialog.Builder(this).setTitle("Descargar la IA de Agente IA")
                    .setMessage("El modelo adecuado para este móvil es $nombre. Estás usando datos móviles: ¿lo descargo ahora o esperas a tener Wi-Fi? (también puedes hacerlo en Modelos)")
                    .setPositiveButton("Descargar") { _, _ -> Thread { bajarModelo(id, nombre) }.start() }
                    .setNegativeButton("Con Wi-Fi", null).show()
            }
        } catch (_: Exception) {}
    }

    /** Autoajuste: si el modelo va lento (o sobra velocidad y RAM) aconseja otro; si se rechaza, no se repite en 7 dias. */
    private fun ofrecerAjuste() {
        val t = JSONObject(httpGet(INICIO + "api/android/autoajuste"))
        val c = t.optJSONObject("advice") ?: return
        val id = c.getString("id")
        val clave = "rechazado-${c.optString("from")}-$id"
        val sp = getSharedPreferences("autoajuste", MODE_PRIVATE)
        if (System.currentTimeMillis() - sp.getLong(clave, 0) < 7L * 24 * 3600 * 1000) return
        val instalado = c.optBoolean("installed")
        val msg = "Con ${c.optString("from")} ${c.optString("reason")}. ¿Cambio a ${c.optString("name", id)}" +
            (if (instalado) "" else " (${c.optInt("size_mb")} MB, se descarga y se activa al terminar)") + "?"
        ui.post {
            AlertDialog.Builder(this).setTitle("Agente IA se ha ajustado a tu móvil").setMessage(msg)
                .setPositiveButton("Cambiar") { _, _ ->
                    Thread { post(INICIO + "api/android/autoajuste/modelo/$id") }.start()
                    Toast.makeText(this, if (instalado) "Modelo cambiado" else "Descargando; mira el progreso en Modelos", Toast.LENGTH_LONG).show()
                }
                .setNegativeButton("Ahora no") { _, _ -> sp.edit().putLong(clave, System.currentTimeMillis()).apply() }.show()
        }
    }

    private fun bajarModelo(id: String, nombre: String) {
        if (post(INICIO + "api/models/recommended/$id") == 200)
            ui.post { Toast.makeText(this, "Descargando $nombre. Mira el progreso en Modelos.", Toast.LENGTH_LONG).show() }
    }

    private fun post(url: String): Int = try {
        (URL(url).openConnection() as HttpURLConnection).run {
            requestMethod = "POST"; doOutput = true; setRequestProperty("Content-Type", "application/json")
            outputStream.write("{}".toByteArray()); val c = responseCode; disconnect(); c
        }
    } catch (_: Exception) { -1 }

    private fun httpGet(url: String): String = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 2000; readTimeout = 15000; inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    // ------------------------------------------------------------ descargas y ficheros
    private fun descargar(url: String, nombre: String, tipo: String?) {
        val cookies = CookieManager.getInstance().getCookie(url)
        Thread({
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                if (cookies != null) c.setRequestProperty("Cookie", cookies)
                val datos = c.inputStream.use { it.readBytes() }
                pedirDondeGuardar(nombre, if (tipo.isNullOrEmpty()) "application/octet-stream" else tipo, datos)
            } catch (_: Exception) { js("window.__nexusSaved && window.__nexusSaved(false,${JSONObject.quote(nombre)})") }
        }, "agente-descarga").start()
    }

    private fun pedirDondeGuardar(nombre: String, tipo: String, datos: ByteArray) = runOnUiThread {
        pendiente = datos; pendienteNombre = nombre
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(tipo.split(";")[0].trim()).putExtra(Intent.EXTRA_TITLE, nombre)
        try { startActivityForResult(i, REQ_GUARDAR) } catch (_: ActivityNotFoundException) {
            pendiente = null; js("window.__nexusSaved && window.__nexusSaved(false,${JSONObject.quote(nombre)})")
        }
    }

    @Deprecated("API de Activity")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        when (req) {
            REQ_FICHERO -> {
                val cd = data?.clipData
                val elegidos = if (res == RESULT_OK && cd != null) Array(cd.itemCount) { cd.getItemAt(it).uri }
                               else WebChromeClient.FileChooserParams.parseResult(res, data)
                ficheros?.onReceiveValue(elegidos); ficheros = null
            }
            REQ_VOZ -> {
                val t = if (res == RESULT_OK) data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: "" else ""
                js("window.__nexusVoice && window.__nexusVoice(${JSONObject.quote(t)})")
            }
            REQ_GUARDAR -> {
                var ok = false
                val d = pendiente
                if (res == RESULT_OK && data?.data != null && d != null) ok = try {
                    contentResolver.openOutputStream(data.data!!)?.use { it.write(d) }; true
                } catch (_: Exception) { false }
                pendiente = null
                js("window.__nexusSaved && window.__nexusSaved($ok,${JSONObject.quote(pendienteNombre)})")
            }
        }
    }

    // ------------------------------------------------------------ ventana
    private fun forma() = if (resources.configuration.smallestScreenWidthDp >= 600) "tablet" else "phone"
    private fun version() = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "1" } catch (_: Exception) { "1" }
    private fun dispositivo(): String {
        val c = resources.configuration; val m = resources.displayMetrics
        return JSONObject().put("form", forma()).put("sw", c.smallestScreenWidthDp).put("w", c.screenWidthDp).put("h", c.screenHeightDp)
            .put("density", m.density.toDouble()).put("sdk", android.os.Build.VERSION.SDK_INT).put("version", version()).put("app", "autonomo")
            .put("edicion", "kotlin").put("orientation", if (c.orientation == Configuration.ORIENTATION_LANDSCAPE) "landscape" else "portrait").toString()
    }

    @Suppress("DEPRECATION")
    private fun barras(color: Int, clara: Boolean) {
        window.statusBarColor = color; window.navigationBarColor = color
        val d = window.decorView
        var f = d.systemUiVisibility
        f = if (clara) f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else f and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        f = if (clara) f or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else f and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        d.systemUiVisibility = f
        web.setBackgroundColor(color)
    }

    override fun onConfigurationChanged(cfg: Configuration) {
        super.onConfigurationChanged(cfg)
        js("window.__nexusConfig && window.__nexusConfig(${dispositivo()})")
    }

    private fun abrirFuera(url: String) { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: ActivityNotFoundException) {} }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        if (req == REQ_MIC) {
            if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) vivo()
            else js("window.__nexusLiveError && window.__nexusLiveError('permiso de micrófono denegado')")
        } else if (req == REQ_UBIC || req == REQ_UBIC_FONDO) {
            if (GpsMovil.permiso(this)) { GpsMovil.recordar(this, true); gpsSegunEstado() }
            js("window.__nexusUbicacion && window.__nexusUbicacion(${estadoGps()})")
        }
    }

    /** Conversacion en vivo: reconocimiento continuo sin dialogo y aviso al acabar de hablar. */
    private fun vivo() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { js("window.__nexusLiveError && window.__nexusLiveError('este móvil no tiene reconocimiento de voz')"); return }
        val r = reconocedor ?: SpeechRecognizer.createSpeechRecognizer(this).also { r ->
            reconocedor = r
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(b: Bundle?) = js("window.__nexusLiveState && window.__nexusLiveState('ready')")
                override fun onBeginningOfSpeech() = js("window.__nexusLiveState && window.__nexusLiveState('speech')")
                override fun onRmsChanged(db: Float) {
                    val t = System.currentTimeMillis(); if (t - ultimoNivel < 90) return; ultimoNivel = t
                    js("window.__nexusLiveLevel && window.__nexusLiveLevel(${((db + 2f) / 12f).coerceIn(0f, 1f)})")
                }
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() = js("window.__nexusLiveState && window.__nexusLiveState('end')")
                override fun onError(code: Int) = js("window.__nexusLiveError && window.__nexusLiveError($code)")
                override fun onResults(b: Bundle?) {
                    val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                    js("window.__nexusLiveResult && window.__nexusLiveResult(${JSONObject.quote(t)})")
                }
                override fun onPartialResults(b: Bundle?) {
                    b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { js("window.__nexusLivePartial && window.__nexusLivePartial(${JSONObject.quote(it)})") }
                }
                override fun onEvent(t: Int, b: Bundle?) {}
            })
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        if (idiomaVivo.isNotEmpty()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, idiomaVivo)
        r.startListening(i)
    }

    private fun js(codigo: String) = runOnUiThread { web.evaluateJavascript(codigo, null) }

    @Deprecated("API de Activity")
    override fun onBackPressed() {
        web.evaluateJavascript("window.__nexusBack ? window.__nexusBack() : false") { v ->
            if (v == "true") return@evaluateJavascript
            if (web.canGoBack()) web.goBack() else moveTaskToBack(true)   // sigue en segundo plano (notificacion para detenerlo)
        }
    }

    override fun onResume() { super.onResume(); gpsSegunEstado() }
    override fun onPause() { super.onPause(); CookieManager.getInstance().flush(); gps?.parar() }

    private fun gpsSegunEstado() {
        val g = gps ?: GpsMovil(this).also { gps = it }
        if (GpsMovil.activa(this) && GpsMovil.permiso(this)) g.iniciar() else g.parar()
        if (ServicioNucleo.estado.startsWith("error:")) return
        try { startService(Intent(this, ServicioNucleo::class.java).setAction(ServicioNucleo.ACCION_GPS)) } catch (_: RuntimeException) {}
    }

    private fun estadoGps() = "{\"activa\":${GpsMovil.activa(this)},\"permiso\":${GpsMovil.permiso(this)},\"fondo\":${GpsMovil.permisoFondo(this)}}"

    override fun onDestroy() { reconocedor?.destroy(); tts?.shutdown(); super.onDestroy() }

    private fun rgbaAHex(rgba: String): String {
        val p = rgba.substring(rgba.indexOf('(') + 1, rgba.indexOf(')')).split(",")
        return String.format(Locale.ROOT, "#%02x%02x%02x", p[0].trim().toInt(), p[1].trim().toInt(), p[2].trim().toInt())
    }

    /** Puente JavaScript (arranque.html y la interfaz web): el mismo que el de la app autonoma Python. */
    inner class Puente {
        @JavascriptInterface fun mode() = "autonomo"
        @JavascriptInterface fun edicion() = "kotlin"
        @JavascriptInterface fun ubicacionEstado() = estadoGps()
        @JavascriptInterface fun ubicacion(on: Boolean) {
            GpsMovil.recordar(this@MainActivity, on && GpsMovil.permiso(this@MainActivity))
            if (on && !GpsMovil.permiso(this@MainActivity)) {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_UBIC); return
            }
            runOnUiThread { gpsSegunEstado(); js("window.__nexusUbicacion && window.__nexusUbicacion(${estadoGps()})") }
        }
        @JavascriptInterface fun ubicacionFondo() {
            if (android.os.Build.VERSION.SDK_INT >= 29 && GpsMovil.permiso(this@MainActivity) && !GpsMovil.permisoFondo(this@MainActivity))
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_UBIC_FONDO)
            else js("window.__nexusUbicacion && window.__nexusUbicacion(${estadoGps()})")
        }
        /** Conectar con el ordenador (red local, internet o VPN): llega en la fase 4 de la edicion Kotlin. */
        @JavascriptInterface fun desktop() = runOnUiThread {
            Toast.makeText(this@MainActivity, "Conectar con el ordenador llega en la fase 4 de la edición Kotlin. Mientras, usa la app cliente.", Toast.LENGTH_LONG).show()
        }
        @JavascriptInterface fun reset() = reiniciar()
        @JavascriptInterface fun retry() = reiniciar()
        @JavascriptInterface fun repair() = reiniciar()
        @JavascriptInterface fun log(): String {
            val f = File(File(filesDir, "agente-ia"), "logs/agente-ia.log")
            return try { f.readText().takeLast(8000) } catch (_: Exception) { ai.agente.ia.nucleo.Registro.ultimas(200).joinToString("\n") }
        }
        private fun reiniciar() = ui.post { web.loadUrl(ARRANQUE); arrancarServicio(ServicioNucleo.ACCION_REINICIAR); esperarServidor() }
        @JavascriptInterface fun listen(lang: String?) {
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Habla con Agente IA")
            if (!lang.isNullOrEmpty()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            try { startActivityForResult(i, REQ_VOZ) } catch (_: ActivityNotFoundException) { js("window.__nexusVoice && window.__nexusVoice('')") }
        }
        @JavascriptInterface fun canListenLive() = SpeechRecognizer.isRecognitionAvailable(this@MainActivity)
        @JavascriptInterface fun listenLive(lang: String?) {
            idiomaVivo = lang ?: ""
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC); return
            }
            runOnUiThread { vivo() }
        }
        @JavascriptInterface fun stopListening() = runOnUiThread { reconocedor?.cancel() }
        @JavascriptInterface fun speak(texto: String, ritmo: Float): Boolean {
            if (!ttsListo) return false
            tts?.setSpeechRate(if (ritmo > 0) ritmo else 1f)
            tts?.speak(texto, TextToSpeech.QUEUE_FLUSH, null, "agente")
            return true
        }
        @JavascriptInterface fun stopSpeaking() { if (ttsListo) tts?.stop() }
        @JavascriptInterface fun device() = dispositivo()
        @JavascriptInterface fun haptic() = runOnUiThread { web.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
        @JavascriptInterface fun setBars(color: String, clara: Boolean) {
            try {
                val c = Color.parseColor(if (color.trim().startsWith("rgba")) rgbaAHex(color) else color.trim())
                runOnUiThread { barras(c, clara) }
            } catch (_: Exception) {}
        }
        @JavascriptInterface fun copy(texto: String) =
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Agente IA", texto))
        @JavascriptInterface fun saveFile(nombre: String?, tipo: String?, b64: String) {
            try { pedirDondeGuardar(if (nombre.isNullOrEmpty()) "agente.txt" else nombre, tipo ?: "text/plain", Base64.decode(b64, Base64.DEFAULT)) }
            catch (_: Exception) { js("window.__nexusSaved && window.__nexusSaved(false,${JSONObject.quote(nombre.toString())})") }
        }
        @JavascriptInterface fun bootStart() = getSharedPreferences(BootReceiver.PREFS, MODE_PRIVATE).getBoolean(BootReceiver.CLAVE, false)
        @JavascriptInterface fun setBootStart(on: Boolean) = getSharedPreferences(BootReceiver.PREFS, MODE_PRIVATE).edit().putBoolean(BootReceiver.CLAVE, on).apply()
        @JavascriptInterface fun openUrl(url: String) = abrirFuera(url)
        @JavascriptInterface fun guardarInstalador(ruta: String?, nombre: String?) = js("window.__nexusSaved && window.__nexusSaved(false,${JSONObject.quote(nombre.toString())})")
        @JavascriptInterface fun importarInstaladores() = js("window.__nexusImportados && window.__nexusImportados(0,'llega en la fase 4 de la edición Kotlin')")
    }
}
