package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.GZIPOutputStream

/*
 * Servidor HTTP/1.1 y WebSocket (RFC 6455) propio, sin dependencias: sustituye a FastAPI + uvicorn de la edicion
 * Python. Sirve la interfaz web tal cual (nexus/web) y la API /api/... con las mismas rutas y respuestas.
 * Un hilo por conexion (las del navegador son pocas y largas); conexiones persistentes (keep-alive).
 */

class Peticion(
    val metodo: String,
    val ruta: String,
    val query: Map<String, String>,
    val cabeceras: Map<String, String>,
    val cuerpo: ByteArray,
    val cliente: String,
) {
    val params = HashMap<String, String>()
    var admin = false
    var remoto = false          // llego por el puerto de acceso remoto (HTTPS, solo dispositivos emparejados)
    var dispositivo = ""        // dispositivo emparejado que hace la peticion (acceso remoto)

    fun q(k: String, def: String = ""): String = query[k] ?: def
    fun qEnt(k: String, def: Int): Int = query[k]?.toIntOrNull() ?: def
    fun p(k: String): String = params[k] ?: ""

    private var jsonCache: Any? = null
    fun json(): JSONObject {
        if (cuerpo.isEmpty()) return JSONObject()
        val v = jsonCache ?: try { org.json.JSONTokener(String(cuerpo, Charsets.UTF_8)).nextValue() } catch (e: Exception) {
            falla(422, "JSON no valido: ${e.message}")
        }
        jsonCache = v
        return v as? JSONObject ?: jo("_" to v)
    }

    /** Campo de un cuerpo {"campo": ...} (Body(..., embed=True) en FastAPI). */
    fun campo(k: String): Any? = json().opt(k).takeIf { it != JSONObject.NULL }
    fun texto(k: String, def: String = ""): String = (campo(k) ?: def).toString()

    /** multipart/form-data: campos de texto y ficheros (nombre -> (fichero, bytes)). */
    fun formulario(): Map<String, Parte> {
        val tipo = cabeceras["content-type"] ?: return emptyMap()
        val limite = Regex("boundary=\"?([^\";]+)").find(tipo)?.groupValues?.get(1) ?: return emptyMap()
        return Multipart.partes(cuerpo, limite)
    }
}

class Parte(val nombre: String, val fichero: String?, val tipo: String, val datos: ByteArray) {
    val texto: String get() = String(datos, Charsets.UTF_8)
}

open class Respuesta(
    val codigo: Int = 200,
    val tipo: String = "application/json",
    val datos: ByteArray = ByteArray(0),
    val cabeceras: Map<String, String> = emptyMap(),
    val fichero: File? = null,
    val flujo: ((Flujo) -> Unit)? = null,   // respuesta que se va enviando por trozos (chunked), p. ej. NDJSON
) {
    companion object {
        fun json(v: Any?, codigo: Int = 200) = Respuesta(codigo, "application/json",
            (when (v) { is JSONObject, is JSONArray -> v.toString(); else -> aJson(v).toString() }).toByteArray())

        fun texto(t: String, tipo: String = "text/plain; charset=utf-8", codigo: Int = 200) =
            Respuesta(codigo, tipo, t.toByteArray())
    }
}

/** Salida de una respuesta por trozos: cada linea se envia en cuanto se escribe. */
class Flujo(private val sal: OutputStream) {
    @Synchronized fun escribir(texto: String) {
        val b = texto.toByteArray()
        if (b.isEmpty()) return
        sal.write((Integer.toHexString(b.size) + "\r\n").toByteArray()); sal.write(b); sal.write("\r\n".toByteArray()); sal.flush()
    }
    fun linea(o: JSONObject) = escribir(o.toString() + "\n")
    internal fun cerrar() { sal.write("0\r\n\r\n".toByteArray()); sal.flush() }
}

typealias Manejador = (Peticion) -> Any?

class ConexionWs(private val socket: Socket, private val salida: OutputStream) {
    @Volatile var abierta = true
    val id = Integer.toHexString(System.identityHashCode(this))
    var dispositivo = ""          // dispositivo emparejado (acceso remoto)
    @Volatile var datos: Any? = null   // estado de quien usa la conexion (p. ej. el vecino de la red cooperativa)

    @Synchronized
    fun enviar(texto: String) {
        if (!abierta) return
        try {
            val datos = texto.toByteArray(Charsets.UTF_8)
            salida.write(0x81)
            when {
                datos.size < 126 -> salida.write(datos.size)
                datos.size < 65536 -> { salida.write(126); salida.write(datos.size shr 8); salida.write(datos.size and 0xff) }
                else -> { salida.write(127); for (i in 7 downTo 0) salida.write(((datos.size.toLong() shr (8 * i)) and 0xff).toInt()) }
            }
            salida.write(datos)
            salida.flush()
        } catch (_: Exception) { cerrar() }
    }

    fun enviar(evento: JSONObject) = enviar(evento.toString())

    fun cerrar() {
        abierta = false
        try { socket.close() } catch (_: Exception) {}
    }
}

class ServidorHttp(private val log: Log = Log("http")) {
    private data class Ruta(val metodo: String, val patron: Regex, val nombres: List<String>, val f: Manejador)

    private val rutas = ArrayList<Ruta>()
    private val estaticos = ArrayList<Pair<String, (String) -> Respuesta?>>()
    private val gzipCache = ConcurrentHashMap<String, ByteArray>()
    val sockets: MutableSet<ConexionWs> = ConcurrentHashMap.newKeySet()
    var alAbrirWs: (ConexionWs) -> Unit = {}
    var alMensajeWs: (ConexionWs, String) -> Unit = { _, _ -> }
    var alCerrarWs: (ConexionWs) -> Unit = {}
    var antes: (Peticion) -> Unit = {}          // autenticacion (token de administrador, clave de la red local)
    private var servidor: ServerSocket? = null
    private val hilos = Executors.newCachedThreadPool { r -> Thread(r, "http").apply { isDaemon = true } }
    var puerto = 0
        private set

    fun get(ruta: String, f: Manejador) = registrar("GET", ruta, f)
    fun post(ruta: String, f: Manejador) = registrar("POST", ruta, f)
    fun put(ruta: String, f: Manejador) = registrar("PUT", ruta, f)
    fun delete(ruta: String, f: Manejador) = registrar("DELETE", ruta, f)

    fun registrar(metodo: String, ruta: String, f: Manejador) {
        val nombres = ArrayList<String>()
        val patron = Regex("^" + Regex("\\{([a-zA-Z_]+)(:path)?}").replace(Regex.escape(ruta).replace("\\Q", "").replace("\\E", "")) { m ->
            nombres.add(m.groupValues[1]); if (m.groupValues[2].isNotEmpty()) "(.+)" else "([^/]+)"
        } + "$")
        rutas.add(Ruta(metodo, patron, nombres, f))
    }

    /** Prefijo de ficheros estaticos: la funcion recibe el resto de la ruta y devuelve la respuesta o null (404). */
    fun estatico(prefijo: String, f: (String) -> Respuesta?) { estaticos.add(prefijo to f) }

    fun existe(metodo: String, ruta: String): Boolean = rutas.any { it.metodo == metodo && it.patron.matches(ruta) }

    fun arrancar(host: String, puertoPedido: Int) {
        val s = ServerSocket(puertoPedido, 64, InetAddress.getByName(host))
        s.reuseAddress = true
        servidor = s
        puerto = s.localPort
        Thread({
            while (!s.isClosed) {
                try {
                    val c = s.accept()
                    hilos.execute { atender(c) }
                } catch (_: SocketException) { break } catch (e: Exception) { log.aviso("accept: ${e.message}") }
            }
        }, "http-accept").apply { isDaemon = true }.start()
        log.info("Servidor en http://$host:$puerto")
    }

    /** Segundo puerto con TLS (acceso remoto): mismas rutas, peticiones marcadas como remotas. */
    fun arrancarTls(host: String, puertoPedido: Int, ctx: javax.net.ssl.SSLContext): ServerSocket {
        val s = ctx.serverSocketFactory.createServerSocket(puertoPedido, 64, InetAddress.getByName(host)) as javax.net.ssl.SSLServerSocket
        s.reuseAddress = true
        try { s.enabledProtocols = s.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray() } catch (_: Exception) {}
        Thread({
            while (!s.isClosed) {
                try {
                    val c = s.accept()
                    hilos.execute { atender(c, true) }
                } catch (_: SocketException) { break } catch (e: Exception) { log.aviso("accept TLS: ${e.message}") }
            }
        }, "https-accept").apply { isDaemon = true }.start()
        log.info("Acceso remoto HTTPS en el puerto ${s.localPort}")
        return s
    }

    fun parar() {
        try { servidor?.close() } catch (_: Exception) {}
        sockets.forEach { it.cerrar() }
    }

    fun difundir(evento: JSONObject) { val t = evento.toString(); sockets.forEach { it.enviar(t) } }

    // ---------------------------------------------------------------- una conexion
    private fun atender(c: Socket, remoto: Boolean = false) {
        try {
            c.tcpNoDelay = true
            c.soTimeout = 120_000
            val ent = BufferedInputStream(c.getInputStream(), 16384)
            val sal = c.getOutputStream()
            while (true) {
                val linea = leerLinea(ent) ?: break
                if (linea.isEmpty()) continue
                val partes = linea.split(" ")
                if (partes.size < 2) break
                val cab = HashMap<String, String>()
                while (true) {
                    val l = leerLinea(ent) ?: return
                    if (l.isEmpty()) break
                    val i = l.indexOf(':')
                    if (i > 0) cab[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                }
                val (ruta, query) = separarQuery(partes[1])
                if (cab["upgrade"]?.lowercase() == "websocket") {
                    websocket(c, ent, sal, Peticion("GET", ruta, query, cab, ByteArray(0), c.inetAddress.hostAddress ?: "").also { it.remoto = remoto })
                    return
                }
                val cuerpo = leerCuerpo(ent, cab)
                val pet = Peticion(partes[0].uppercase(), ruta, query, cab, cuerpo, c.inetAddress.hostAddress ?: "").also { it.remoto = remoto }
                val r = responder(pet)
                escribir(sal, pet, r)
                if (cab["connection"]?.lowercase() == "close") break
            }
        } catch (_: Exception) {
        } finally {
            try { c.close() } catch (_: Exception) {}
        }
    }

    fun responder(pet: Peticion): Respuesta {
        return try {
            antes(pet)
            if (pet.metodo == "GET" || pet.metodo == "HEAD") {
                for ((pre, f) in estaticos) if (pet.ruta.startsWith(pre)) {
                    return f(pet.ruta.removePrefix(pre)) ?: Respuesta.json(jo("detail" to "Not Found"), 404)
                }
            }
            val metodo = if (pet.metodo == "HEAD") "GET" else pet.metodo
            var algunMetodo = false
            for (r in rutas) {
                val m = r.patron.matchEntire(pet.ruta) ?: continue
                algunMetodo = true
                if (r.metodo != metodo) continue
                r.nombres.forEachIndexed { i, n -> pet.params[n] = URLDecoder.decode(m.groupValues[i + 1], "UTF-8") }
                return convertir(r.f(pet))
            }
            if (algunMetodo) Respuesta.json(jo("detail" to "Method Not Allowed"), 405)
            else if (pet.ruta.startsWith("/api/")) Respuesta.json(jo("detail" to "Aún no disponible en la edición Kotlin"), 404)
            else Respuesta.json(jo("detail" to "Not Found"), 404)
        } catch (e: RespuestaError) {
            e.respuesta
        } catch (e: ErrorApi) {
            Respuesta.json(jo("detail" to e.message), e.codigo)
        } catch (e: IllegalArgumentException) {
            Respuesta.json(jo("detail" to (e.message ?: "datos no validos")), 400)
        } catch (e: Exception) {
            log.error("${pet.metodo} ${pet.ruta}: ${e.javaClass.simpleName}: ${e.message}")
            Respuesta.json(jo("detail" to (e.message ?: e.javaClass.simpleName)), 500)
        }
    }

    private fun convertir(v: Any?): Respuesta = when (v) {
        is Respuesta -> v
        null -> Respuesta(204, datos = ByteArray(0))
        else -> Respuesta.json(v)
    }

    private fun escribir(sal: OutputStream, pet: Peticion, r: Respuesta) {
        var datos = r.datos
        val cab = LinkedHashMap<String, String>()
        cab["Content-Type"] = r.tipo
        cab.putAll(r.cabeceras)
        if (pet.remoto) { cab["X-Content-Type-Options"] = "nosniff"; cab["Referrer-Policy"] = "no-referrer"; cab["X-Frame-Options"] = "DENY"
            if (!pet.ruta.startsWith("/static/")) cab["Cache-Control"] = "no-store" }
        if (r.fichero != null) {
            escribirFichero(sal, pet, r, cab)
            return
        }
        if (r.flujo != null) {
            val st = StringBuilder("HTTP/1.1 ${r.codigo} ${razon(r.codigo)}\r\n")
            cab.forEach { (k, v) -> st.append("$k: $v\r\n") }
            st.append("Cache-Control: no-cache\r\nTransfer-Encoding: chunked\r\n\r\n")
            sal.write(st.toString().toByteArray()); sal.flush()
            val f = Flujo(sal)
            try { r.flujo.invoke(f) } catch (e: Exception) { try { f.linea(jo("t" to "fin", "error" to (e.message ?: e.javaClass.simpleName))) } catch (_: Exception) {} }
            f.cerrar()
            return
        }
        val comprimible = r.tipo.startsWith("text/") || r.tipo.contains("javascript") || r.tipo.contains("json") || r.tipo.contains("svg")
        if (comprimible && datos.size > 1024 && (pet.cabeceras["accept-encoding"] ?: "").contains("gzip")) {
            datos = gzip(datos, if (r.cabeceras.containsKey("ETag")) r.cabeceras["ETag"] else null)
            cab["Content-Encoding"] = "gzip"
            cab["Vary"] = "Accept-Encoding"
        }
        val st = StringBuilder("HTTP/1.1 ${r.codigo} ${razon(r.codigo)}\r\n")
        cab.forEach { (k, v) -> st.append("$k: $v\r\n") }
        st.append("Content-Length: ${if (r.codigo == 204) 0 else datos.size}\r\n\r\n")
        sal.write(st.toString().toByteArray())
        if (pet.metodo != "HEAD" && r.codigo != 204) sal.write(datos)
        sal.flush()
    }

    private fun escribirFichero(sal: OutputStream, pet: Peticion, r: Respuesta, cab: MutableMap<String, String>) {
        val f = r.fichero!!
        val total = f.length()
        var desde = 0L
        var hasta = total - 1
        var codigo = 200
        Regex("bytes=(\\d*)-(\\d*)").find(pet.cabeceras["range"] ?: "")?.let { m ->
            if (m.groupValues[1].isNotEmpty()) desde = m.groupValues[1].toLong()
            if (m.groupValues[2].isNotEmpty()) hasta = minOf(total - 1, m.groupValues[2].toLong())
            codigo = 206
            cab["Content-Range"] = "bytes $desde-$hasta/$total"
        }
        cab["Accept-Ranges"] = "bytes"
        val st = StringBuilder("HTTP/1.1 $codigo ${razon(codigo)}\r\n")
        cab.forEach { (k, v) -> st.append("$k: $v\r\n") }
        st.append("Content-Length: ${hasta - desde + 1}\r\n\r\n")
        sal.write(st.toString().toByteArray())
        if (pet.metodo != "HEAD") f.inputStream().use { ins ->
            ins.skip(desde)
            var quedan = hasta - desde + 1
            val buf = ByteArray(65536)
            while (quedan > 0) {
                val n = ins.read(buf, 0, minOf(buf.size.toLong(), quedan).toInt())
                if (n <= 0) break
                sal.write(buf, 0, n); quedan -= n
            }
        }
        sal.flush()
    }

    private fun gzip(d: ByteArray, clave: String?): ByteArray {
        val k = clave ?: return comprimir(d)
        return gzipCache.getOrPut(k) { comprimir(d) }
    }

    private fun comprimir(d: ByteArray): ByteArray {
        val b = ByteArrayOutputStream()
        GZIPOutputStream(b).use { it.write(d) }
        return b.toByteArray()
    }

    // ---------------------------------------------------------------- WebSocket
    private fun websocket(c: Socket, ent: InputStream, sal: OutputStream, pet: Peticion) {
        val clave = pet.cabeceras["sec-websocket-key"] ?: return
        try { antes(pet) } catch (e: Exception) {
            sal.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray()); return
        }
        val acepta = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
            .digest((clave + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        sal.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $acepta\r\n\r\n").toByteArray())
        sal.flush()
        c.soTimeout = 0
        val ws = ConexionWs(c, sal)
        ws.dispositivo = pet.dispositivo
        sockets.add(ws)
        try {
            alAbrirWs(ws)
            val mensaje = ByteArrayOutputStream()
            while (ws.abierta) {
                val b0 = ent.read(); if (b0 < 0) break
                val b1 = ent.read(); if (b1 < 0) break
                val op = b0 and 0x0f
                var largo = (b1 and 0x7f).toLong()
                if (largo == 126L) largo = ((ent.read() shl 8) or ent.read()).toLong()
                else if (largo == 127L) { largo = 0; repeat(8) { largo = (largo shl 8) or ent.read().toLong() } }
                val mascara = if (b1 and 0x80 != 0) ByteArray(4).also { leerExacto(ent, it) } else null
                val datos = ByteArray(largo.toInt()).also { leerExacto(ent, it) }
                if (mascara != null) for (i in datos.indices) datos[i] = (datos[i].toInt() xor mascara[i % 4].toInt()).toByte()
                when (op) {
                    0x8 -> break
                    0x9 -> synchronized(ws) { sal.write(0x8A); sal.write(datos.size); sal.write(datos); sal.flush() }
                    0x1, 0x0 -> {
                        mensaje.write(datos)
                        if (b0 and 0x80 != 0) {
                            val t = mensaje.toString("UTF-8"); mensaje.reset()
                            try { alMensajeWs(ws, t) } catch (e: Exception) { log.aviso("ws: ${e.message}") }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            sockets.remove(ws)
            ws.cerrar()
            try { alCerrarWs(ws) } catch (_: Exception) {}
        }
    }

    companion object {
        fun leerLinea(ent: InputStream): String? {
            val b = ByteArrayOutputStream()
            while (true) {
                val c = ent.read()
                if (c < 0) return if (b.size() == 0) null else b.toString("ISO-8859-1")
                if (c == '\n'.code) break
                if (c != '\r'.code) b.write(c)
                if (b.size() > 65536) return null
            }
            return b.toString("ISO-8859-1")
        }

        fun leerExacto(ent: InputStream, buf: ByteArray) {
            var n = 0
            while (n < buf.size) { val r = ent.read(buf, n, buf.size - n); if (r < 0) throw SocketException("cerrado"); n += r }
        }

        private fun leerCuerpo(ent: InputStream, cab: Map<String, String>): ByteArray {
            cab["content-length"]?.toLongOrNull()?.let { n ->
                if (n > 4L * 1024 * 1024 * 1024) throw SocketException("cuerpo demasiado grande")
                return ByteArray(n.toInt()).also { leerExacto(ent, it) }
            }
            if (cab["transfer-encoding"]?.lowercase() == "chunked") {
                val out = ByteArrayOutputStream()
                while (true) {
                    val n = (leerLinea(ent) ?: break).substringBefore(';').trim().toInt(16)
                    if (n == 0) { leerLinea(ent); break }
                    out.write(ByteArray(n).also { leerExacto(ent, it) }); leerLinea(ent)
                }
                return out.toByteArray()
            }
            return ByteArray(0)
        }

        fun separarQuery(url: String): Pair<String, Map<String, String>> {
            val i = url.indexOf('?')
            val ruta = URLDecoder.decode(if (i < 0) url else url.substring(0, i), "UTF-8")
            val q = LinkedHashMap<String, String>()
            if (i >= 0) for (par in url.substring(i + 1).split("&")) {
                if (par.isEmpty()) continue
                val j = par.indexOf('=')
                val k = URLDecoder.decode(if (j < 0) par else par.substring(0, j), "UTF-8")
                q[k] = if (j < 0) "" else URLDecoder.decode(par.substring(j + 1), "UTF-8")
            }
            return ruta to q
        }

        fun razon(c: Int) = when (c) {
            200 -> "OK"; 204 -> "No Content"; 206 -> "Partial Content"; 304 -> "Not Modified"; 400 -> "Bad Request"
            401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 409 -> "Conflict"
            422 -> "Unprocessable Entity"; 429 -> "Too Many Requests"; 501 -> "Not Implemented"; else -> if (c >= 500) "Error" else "OK"
        }

        fun tipoMime(nombre: String): String = when (nombre.substringAfterLast('.', "").lowercase()) {
            "html" -> "text/html; charset=utf-8"; "js", "mjs" -> "text/javascript; charset=utf-8"; "css" -> "text/css; charset=utf-8"
            "json" -> "application/json"; "webmanifest" -> "application/manifest+json"; "svg" -> "image/svg+xml"
            "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "webp" -> "image/webp"; "gif" -> "image/gif"; "ico" -> "image/x-icon"
            "wav" -> "audio/wav"; "mp3" -> "audio/mpeg"; "ogg" -> "audio/ogg"; "mp4" -> "video/mp4"; "pdf" -> "application/pdf"
            "glb" -> "model/gltf-binary"; "gltf" -> "model/gltf+json"; "vrm" -> "model/gltf-binary"; "woff2" -> "font/woff2"
            "txt", "md", "log", "py", "kt", "sh" -> "text/plain; charset=utf-8"; "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"; else -> "application/octet-stream"
        }
    }
}

object Multipart {
    fun partes(cuerpo: ByteArray, limite: String): Map<String, Parte> {
        val sep = ("--$limite").toByteArray()
        val out = LinkedHashMap<String, Parte>()
        var i = indice(cuerpo, sep, 0)
        while (i >= 0) {
            var ini = i + sep.size
            if (ini + 1 < cuerpo.size && cuerpo[ini] == '-'.code.toByte() && cuerpo[ini + 1] == '-'.code.toByte()) break
            ini += 2 // \r\n
            val finCab = indice(cuerpo, "\r\n\r\n".toByteArray(), ini)
            if (finCab < 0) break
            val cab = String(cuerpo, ini, finCab - ini, Charsets.UTF_8)
            val sig = indice(cuerpo, sep, finCab + 4)
            if (sig < 0) break
            val datos = cuerpo.copyOfRange(finCab + 4, sig - 2)
            val nombre = Regex("name=\"([^\"]*)\"").find(cab)?.groupValues?.get(1) ?: ""
            val fichero = Regex("filename=\"([^\"]*)\"").find(cab)?.groupValues?.get(1)
            val tipo = Regex("(?i)content-type:\\s*(\\S+)").find(cab)?.groupValues?.get(1) ?: ""
            val clave = if (out.containsKey(nombre)) "$nombre#${out.size}" else nombre
            out[clave] = Parte(nombre, fichero, tipo, datos)
            i = sig
        }
        return out
    }

    private fun indice(d: ByteArray, p: ByteArray, desde: Int): Int {
        var i = desde
        val ultimo = d.size - p.size
        while (i <= ultimo) {
            var j = 0
            while (j < p.size && d[i + j] == p[j]) j++
            if (j == p.size) return i
            i++
        }
        return -1
    }
}
