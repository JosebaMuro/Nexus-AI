package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Cliente HTTP sencillo (HttpURLConnection) para las fuentes de datos: bolsa, mundo, noticias, brokers... */
object Red {
    const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36 Agente-IA"

    class Resp(val codigo: Int, val datos: ByteArray, val cabeceras: Map<String, String>, val url: String) {
        val texto: String get() = String(datos, Charsets.UTF_8)
        fun json(): JSONObject = JSONObject(texto)
        fun jsonArray(): JSONArray = JSONArray(texto)
        val ok get() = codigo in 200..299
    }

    fun consulta(params: Map<String, Any?>): String = params.entries.filter { it.value != null }
        .joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value.toString(), "UTF-8")}" }

    fun pedir(url0: String, metodo: String = "GET", params: Map<String, Any?> = emptyMap(), cabeceras: Map<String, String> = emptyMap(),
              cuerpo: ByteArray? = null, tipo: String? = null, timeoutMs: Int = 8000, max: Int = 20_000_000): Resp {
        val url = if (params.isEmpty()) url0 else url0 + (if ("?" in url0) "&" else "?") + consulta(params)
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true; c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs * 2
        c.requestMethod = metodo
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Encoding", "identity")
        cabeceras.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (cuerpo != null) {
            c.doOutput = true
            if (tipo != null) c.setRequestProperty("Content-Type", tipo)
            c.outputStream.use { it.write(cuerpo) }
        }
        val st = c.responseCode
        val bytes = (if (st >= 400) c.errorStream else c.inputStream)?.use { it.readNBytes(max) } ?: ByteArray(0)
        val cab = c.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.joinToString(",") }
        return Resp(st, bytes, cab, c.url.toString())
    }

    fun json(url: String, metodo: String = "GET", cuerpo: JSONObject? = null, cabeceras: Map<String, String> = emptyMap(), timeoutMs: Int = 10000): Resp =
        pedir(url, metodo, cabeceras = cabeceras + ("Accept" to "application/json"), cuerpo = cuerpo?.toString()?.toByteArray(),
            tipo = if (cuerpo != null) "application/json" else null, timeoutMs = timeoutMs)
}

/** Fila de SQLite como JSON (los null se guardan como JSONObject.NULL para que la interfaz los vea). */
fun fila(m: Map<String, Any?>): JSONObject = JSONObject().also { o -> m.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) } }
fun filas(l: List<Map<String, Any?>>): JSONArray = JSONArray(l.map { fila(it) })
