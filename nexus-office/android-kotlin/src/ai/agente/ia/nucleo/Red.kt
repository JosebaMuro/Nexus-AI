package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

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
        // gzip como la edicion Python (httpx): algunos servidores (Nasdaq, FRED) se quedan colgados sin el
        c.setRequestProperty("Accept-Encoding", "gzip")
        cabeceras.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (cuerpo != null) {
            c.doOutput = true
            if (tipo != null) c.setRequestProperty("Content-Type", tipo)
            c.outputStream.use { it.write(cuerpo) }
        }
        val st = c.responseCode
        val gz = c.contentEncoding.equals("gzip", ignoreCase = true)
        val crudo = (if (st >= 400) c.errorStream else c.inputStream)?.use { it.readNBytes(max) } ?: ByteArray(0)
        val bytes = if (gz && crudo.isNotEmpty()) try { GZIPInputStream(crudo.inputStream()).use { it.readNBytes(max) } } catch (_: java.io.IOException) { crudo } else crudo
        val cab = c.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.joinToString(",") }
        return Resp(st, bytes, cab, c.url.toString())
    }

    /**
     * Freno por servidor para las fuentes de datos publicas (mundo y mercados): si un servidor contesta 429 o 503
     * (demasiadas peticiones) o no responde, no se le vuelve a pedir hasta que pase la pausa (la que diga
     * Retry-After o una creciente). Asi un boton pulsado varias veces o varias fuentes del mismo servidor no lo
     * saturan ni dejan el registro lleno de lineas iguales.
     */
    object Freno {
        private class Estado(var hasta: Double = 0.0, var seguidos: Int = 0, var motivo: String = "")
        private val hosts = java.util.concurrent.ConcurrentHashMap<String, Estado>()
        private fun ahora() = System.currentTimeMillis() / 1000.0
        fun host(url: String): String = try { URL(url).host.lowercase() } catch (_: Exception) { url }

        /** Segundos que faltan de pausa para ese servidor (0 si se le puede pedir). */
        fun espera(host: String): Double = hosts[host]?.let { max(0.0, it.hasta - ahora()) } ?: 0.0
        fun motivo(host: String): String = hosts[host]?.motivo ?: ""

        /** Lanza [EnPausa] si el servidor esta en pausa. */
        fun comprobar(url: String) {
            val h = host(url); val e = espera(h)
            if (e > 0) throw EnPausa(h, e, motivo(h))
        }

        /** Anota la respuesta: 429/503 abren una pausa (Retry-After o 60 s, 2 min, 4 min... hasta 1 h). */
        fun anotar(url: String, r: Resp) {
            val h = host(url)
            if (r.codigo == 429 || r.codigo == 503) {
                val dice = r.cabeceras["retry-after"]?.trim()?.let { ra -> ra.toDoubleOrNull() ?: try {
                    java.time.ZonedDateTime.parse(ra, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - ahora()
                } catch (_: Exception) { null } }
                pausa(h, "HTTP ${r.codigo}", dice)
            } else if (r.codigo < 400) hosts.remove(h)
        }

        /** Sin respuesta (tiempo agotado): pausa corta creciente (2, 4, 8... hasta 30 min). */
        fun sinRespuesta(url: String, motivo: String) = pausa(host(url), motivo, null, base = 120.0, tope = 1800.0)

        private fun pausa(h: String, motivo: String, dice: Double?, base: Double = 60.0, tope: Double = 3600.0) {
            val e = hosts.getOrPut(h) { Estado() }
            synchronized(e) {
                e.seguidos++
                val s = (dice?.takeIf { it > 0 } ?: (base * 2.0.pow(min(6, e.seguidos - 1).toDouble()))).coerceIn(5.0, tope)
                e.hasta = max(e.hasta, ahora() + s); e.motivo = motivo
            }
        }
        fun limpiar() = hosts.clear()
    }

    class EnPausa(val host: String, val segundos: Double, motivo: String) :
        RuntimeException("$host en pausa ${if (segundos >= 90) "${(segundos / 60).roundToInt()} min" else "${segundos.roundToInt()} s"} más" +
            (if (motivo.isNotEmpty()) " (antes respondió $motivo)" else ""))

    fun json(url: String, metodo: String = "GET", cuerpo: JSONObject? = null, cabeceras: Map<String, String> = emptyMap(), timeoutMs: Int = 10000): Resp =
        pedir(url, metodo, cabeceras = cabeceras + ("Accept" to "application/json"), cuerpo = cuerpo?.toString()?.toByteArray(),
            tipo = if (cuerpo != null) "application/json" else null, timeoutMs = timeoutMs)
}

/** Fila de SQLite como JSON (los null se guardan como JSONObject.NULL para que la interfaz los vea). */
fun fila(m: Map<String, Any?>): JSONObject = JSONObject().also { o -> m.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) } }
fun filas(l: List<Map<String, Any?>>): JSONArray = JSONArray(l.map { fila(it) })
