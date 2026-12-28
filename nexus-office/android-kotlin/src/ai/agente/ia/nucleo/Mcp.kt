package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/*
 * MCP (Model Context Protocol) en la app Kotlin, en los dos sentidos: port de nexus/mcp.py.
 *
 * Servidor: POST /mcp (JSON-RPC 2.0) con las herramientas de Agente IA; cada llamada pasa por el supervisor.
 * Cliente: los agentes usan servidores MCP externos (mcp.servidores). Los de orden (stdio) se arrancan DENTRO de
 * Termux, que es el sandbox de los agentes; los de URL van por la red. Entran como mcp_<servidor>_<herramienta>.
 */

object McpProto {
    const val PROTOCOLO = "2025-06-18"
    val VERSIONES = listOf("2025-06-18", "2025-03-26", "2024-11-05")
    fun error(id: Any?, codigo: Int, msg: String) = jo("jsonrpc" to "2.0", "id" to (id ?: JSONObject.NULL), "error" to jo("code" to codigo, "message" to msg))

    fun resultado(r: Any?): JSONObject {
        val esError = r is JSONObject && r.optString("error").isNotEmpty()
        val texto = if (r is String) r else aJson(r).toString()
        val out = jo("content" to JSONArray().put(jo("type" to "text", "text" to texto)), "isError" to esError)
        if (r is JSONObject && !esError) out.put("structuredContent", r)
        return out
    }

    fun nombreHerramienta(servidor: String, h: String): String {
        fun limpio(x: String) = x.lowercase().replace(Regex("[^a-z0-9]"), "_").replace(Regex("_+"), "_").trim('_')
        return "mcp_${limpio(servidor).take(20)}_${limpio(h).take(40)}"
    }

    fun aTextoAgente(r: JSONObject): JSONObject {
        val partes = ArrayList<String>()
        for (c in r.optJSONArray("content")?.objetos() ?: emptyList()) when (c.optString("type")) {
            "text" -> partes.add(c.optString("text"))
            "image", "audio" -> partes.add("[${c.optString("type")} ${c.optString("mimeType")}]")
            "resource" -> { val rr = c.optJSONObject("resource") ?: JSONObject(); partes.add(rr.optString("text").ifEmpty { "[recurso ${rr.optString("uri")}]" }) }
        }
        val texto = partes.filter { it.isNotEmpty() }.joinToString("\n").take(20000)
        if (r.optBoolean("isError")) return jo("error" to texto.ifEmpty { "el servidor MCP devolvió un error" })
        r.optJSONObject("structuredContent")?.let { return jo("resultado" to it).also { o -> if (texto.isNotEmpty()) o.put("texto", texto) } }
        return jo("resultado" to texto)
    }
}

interface CanalMcp { fun pedir(p: JSONObject, timeoutS: Long): JSONObject; fun avisar(n: JSONObject); fun vivo(): Boolean; fun cerrar() }

/** Servidor MCP arrancado dentro de Termux: JSON-RPC por lineas en stdin/stdout. */
class CanalStdio(private val proc: Process) : CanalMcp {
    private val esperas = ConcurrentHashMap<Any, LinkedBlockingQueue<JSONObject>>()
    private val sal = OutputStreamWriter(proc.outputStream, Charsets.UTF_8)
    private val fin = jo("_fin" to true)

    init {
        Thread({
            try {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).forEachLine { l ->
                    val m = try { JSONObject(l) } catch (_: Exception) { return@forEachLine }
                    if (m.has("id") && (m.has("result") || m.has("error"))) esperas.remove(m.get("id").toString())?.put(m)
                }
            } catch (_: Exception) {}
            esperas.values.forEach { it.put(fin) }; esperas.clear()
        }, "mcp-lee").apply { isDaemon = true; start() }
    }

    override fun pedir(p: JSONObject, timeoutS: Long): JSONObject {
        val q = LinkedBlockingQueue<JSONObject>(); val id = p.get("id").toString()
        esperas[id] = q
        avisar(p)
        val m = q.poll(timeoutS, TimeUnit.SECONDS) ?: run { esperas.remove(id); throw RuntimeException("el servidor MCP no respondió en $timeoutS s") }
        if (m === fin) throw RuntimeException("el servidor MCP se cerró")
        return m
    }
    @Synchronized override fun avisar(n: JSONObject) {
        try { sal.write(n.toString() + "\n"); sal.flush() } catch (e: Exception) { throw RuntimeException("no se pudo escribir al servidor MCP: ${e.message}") }
    }
    override fun vivo() = proc.isAlive
    override fun cerrar() { try { proc.destroy() } catch (_: Exception) {} }
}

/** Servidor MCP por HTTP (Streamable HTTP: respuesta JSON o text/event-stream). */
class CanalHttp(private val url: String, private val cabeceras: Map<String, String>) : CanalMcp {
    @Volatile private var sesion = ""
    private fun post(cuerpo: JSONObject, timeoutS: Long): Pair<String, String> {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10000; c.readTimeout = (timeoutS * 1000).toInt()
        c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("Accept", "application/json, text/event-stream")
        cabeceras.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (sesion.isNotEmpty()) c.setRequestProperty("Mcp-Session-Id", sesion)
        c.outputStream.use { it.write(cuerpo.toString().toByteArray()) }
        if (c.responseCode >= 400) throw RuntimeException("HTTP ${c.responseCode} del servidor MCP")
        c.getHeaderField("Mcp-Session-Id")?.let { sesion = it }
        val texto = (if (c.responseCode == 202) null else c.inputStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
        return (c.contentType ?: "") to texto
    }
    override fun pedir(p: JSONObject, timeoutS: Long): JSONObject {
        val (tipo, texto) = try { post(p, timeoutS) } catch (e: RuntimeException) { throw e } catch (e: Exception) { throw RuntimeException("servidor MCP inalcanzable: ${e.message}") }
        val id = p.get("id").toString()
        if ("text/event-stream" in tipo) {
            for (bloque in texto.split("\n\n")) {
                val datos = bloque.split("\n").filter { it.startsWith("data:") }.joinToString("\n") { it.substring(5).trimStart() }
                val m = try { JSONObject(datos) } catch (_: Exception) { continue }
                if (m.opt("id")?.toString() == id) return m
            }
            throw RuntimeException("el servidor MCP no devolvió la respuesta")
        }
        val v = org.json.JSONTokener(texto).nextValue()
        return when (v) { is JSONArray -> v.objetos().firstOrNull { it.opt("id")?.toString() == id } ?: JSONObject(); is JSONObject -> v; else -> JSONObject() }
    }
    override fun avisar(n: JSONObject) { try { post(n, 15) } catch (_: Exception) {} }
    override fun vivo() = true
    override fun cerrar() {}
}

class ClienteMcp(val nombre: String, val canal: CanalMcp) {
    private val ids = AtomicInteger()
    var infoServidor = JSONObject()
    private fun pedir(metodo: String, params: JSONObject? = null, timeoutS: Long = 30): JSONObject {
        val m = canal.pedir(jo("jsonrpc" to "2.0", "id" to ids.incrementAndGet(), "method" to metodo).also { if (params != null) it.put("params", params) }, timeoutS)
        m.optJSONObject("error")?.let { throw RuntimeException(it.optString("message").ifEmpty { it.toString() }) }
        return m.optJSONObject("result") ?: JSONObject()
    }
    fun iniciar() {
        val r = pedir("initialize", jo("protocolVersion" to McpProto.PROTOCOLO, "capabilities" to JSONObject(), "clientInfo" to jo("name" to "agente-ia", "version" to VERSION)))
        infoServidor = r.optJSONObject("serverInfo") ?: JSONObject()
        canal.avisar(jo("jsonrpc" to "2.0", "method" to "notifications/initialized"))
    }
    fun herramientas(): List<JSONObject> {
        val out = ArrayList<JSONObject>(); var cursor: String? = null
        repeat(50) {
            val r = pedir("tools/list", if (cursor != null) jo("cursor" to cursor) else JSONObject())
            out.addAll(r.optJSONArray("tools")?.objetos() ?: emptyList())
            cursor = r.optString("nextCursor").ifEmpty { null } ?: return out
        }
        return out
    }
    fun llamar(h: String, args: JSONObject, timeoutS: Long = 120) = pedir("tools/call", jo("name" to h, "arguments" to args), timeoutS)
}

class Mcp(private val n: Nucleo) {
    private val log = Log("mcp")
    private val clientes = HashMap<String, ClienteMcp>()
    private var estado = JSONObject()

    // ------------------------------------------------------------ servidor
    private fun uno(m: Any?, cliente: String): JSONObject? {
        if (m !is JSONObject || m.optString("jsonrpc") != "2.0" || m.opt("method") !is String) return McpProto.error((m as? JSONObject)?.opt("id"), -32600, "Petición JSON-RPC no válida")
        if (!m.has("id")) return null
        val id = m.get("id"); val params = m.optJSONObject("params") ?: JSONObject()
        val ocultas = n.config.lista("mcp.ocultas").textos().toSet()
        return when (m.getString("method")) {
            "initialize" -> {
                val pedida = params.optString("protocolVersion")
                jo("jsonrpc" to "2.0", "id" to id, "result" to jo("protocolVersion" to (if (pedida in McpProto.VERSIONES) pedida else McpProto.PROTOCOLO),
                    "capabilities" to jo("tools" to jo("listChanged" to false)), "serverInfo" to jo("name" to "agente-ia", "title" to "Agente IA", "version" to VERSION),
                    "instructions" to "Herramientas de Agente IA (móvil). Lo que sale de Termux pide aprobación en la app."))
            }
            "ping" -> jo("jsonrpc" to "2.0", "id" to id, "result" to JSONObject())
            "tools/list" -> jo("jsonrpc" to "2.0", "id" to id, "result" to jo("tools" to JSONArray(n.supervisor.para(listOf("*"))
                .filter { it.nombre !in ocultas && !it.nombre.startsWith("mcp_") }.sortedBy { it.nombre }
                .map { jo("name" to it.nombre, "description" to it.descripcion, "inputSchema" to it.parametros,
                    "annotations" to jo("readOnlyHint" to (it.riesgo == "low"), "destructiveHint" to (it.riesgo == "high"))) })))
            "tools/call" -> {
                val nombre = params.optString("name")
                val h = n.supervisor.herramientas[nombre]
                if (h == null || !h.activa || nombre.startsWith("mcp_") || nombre in ocultas) McpProto.error(id, -32602, "Herramienta desconocida: $nombre")
                else {
                    val args = params.opt("arguments") ?: JSONObject()
                    if (args !is JSONObject) McpProto.error(id, -32602, "arguments debe ser un objeto")
                    else jo("jsonrpc" to "2.0", "id" to id, "result" to McpProto.resultado(n.supervisor.ejecutar(nombre, args, Contexto(n, "mcp:$cliente".take(40), "mcp", {}))))
                }
            }
            "resources/list" -> jo("jsonrpc" to "2.0", "id" to id, "result" to jo("resources" to JSONArray()))
            "prompts/list" -> jo("jsonrpc" to "2.0", "id" to id, "result" to jo("prompts" to JSONArray()))
            "resources/templates/list" -> jo("jsonrpc" to "2.0", "id" to id, "result" to jo("resourceTemplates" to JSONArray()))
            else -> McpProto.error(id, -32601, "Método no admitido: ${m.getString("method")}")
        }
    }

    fun atender(m: Any?, cliente: String): Any? = if (m is JSONArray) {
        if (m.length() == 0) McpProto.error(null, -32600, "Lote vacío")
        else JSONArray((0 until m.length()).mapNotNull { uno(m.get(it), cliente) }).takeIf { it.length() > 0 }
    } else uno(m, cliente)

    // ------------------------------------------------------------ cliente
    fun conectar() { Thread({ try { conectarYa() } catch (e: Exception) { log.aviso("MCP: ${e.message}") } }, "mcp").apply { isDaemon = true; start() } }

    @Synchronized fun conectarYa() {
        clientes.values.forEach { it.canal.cerrar() }; clientes.clear()
        n.supervisor.herramientas.keys.filter { it.startsWith("mcp_") }.forEach { n.supervisor.herramientas.remove(it) }
        val est = JSONObject()
        for (sv in n.config.lista("mcp.servidores").objetos()) {
            val nombre = sv.optString("nombre")
            if (nombre.isEmpty()) continue
            if (sv.has("activo") && !sv.optBoolean("activo", true)) { est.put(nombre, jo("conectado" to false, "error" to "", "herramientas" to JSONArray(), "activo" to false)); continue }
            try {
                val canal: CanalMcp = if (sv.optString("url").isNotEmpty()) {
                    val cab = HashMap<String, String>(); sv.optJSONObject("cabeceras")?.let { c -> c.keys().forEach { cab[it] = c.optString(it) } }
                    CanalHttp(sv.getString("url"), cab)
                } else {
                    val o = sv.opt("orden")
                    val orden = if (o is JSONArray) o.textos().joinToString(" ") { if (Regex("^[\\w./:=@+-]+$").matches(it)) it else "'" + it.replace("'", "'\\''") + "'" } else o?.toString() ?: ""
                    if (orden.isBlank()) throw IllegalArgumentException("falta la orden o la URL")
                    val env = sv.optJSONObject("env")?.let { e -> e.keys().asSequence().joinToString(" ") { k -> "$k='${e.optString(k).replace("'", "'\\''")}'" } } ?: ""
                    n.termux.asegurar()
                    CanalStdio(n.termux.iniciarSeparado((if (env.isNotEmpty()) "env $env " else "") + orden))
                }
                val cli = ClienteMcp(nombre, canal)
                cli.iniciar()
                val riesgo = sv.optString("riesgo").takeIf { it in listOf("low", "medium", "high") } ?: "medium"
                val nombres = ArrayList<String>()
                for (t in cli.herramientas()) {
                    val reg = McpProto.nombreHerramienta(nombre, t.optString("name"))
                    val tn = t.optString("name")
                    n.supervisor.registrar(Herramienta(reg, "[MCP $nombre] ${t.optString("description").ifEmpty { tn }}".take(600),
                        t.optJSONObject("inputSchema") ?: jo("type" to "object", "properties" to JSONObject()), riesgo,
                        if (canal is CanalStdio) Ambito.TERMUX else Ambito.RED, listOf("network")) { a, _ ->
                        McpProto.aTextoAgente(cli.llamar(tn, a, sv.optLong("timeout_s", 120)))
                    })
                    nombres.add(reg)
                }
                clientes[nombre] = cli
                est.put(nombre, jo("conectado" to true, "error" to "", "herramientas" to JSONArray(nombres), "activo" to true, "servidor" to cli.infoServidor))
            } catch (e: Exception) {
                log.aviso("Servidor MCP $nombre: ${e.message}")
                est.put(nombre, jo("conectado" to false, "error" to "${e.javaClass.simpleName}: ${e.message}", "herramientas" to JSONArray(), "activo" to true))
            }
        }
        estado = est
    }

    @Synchronized fun estado(): JSONObject {
        for ((nombre, c) in clientes) if (!c.canal.vivo()) estado.optJSONObject(nombre)?.put("conectado", false)?.put("error", "el servidor se cerró")
        return JSONObject(estado.toString())
    }

    fun parar() = synchronized(this) { clientes.values.forEach { it.canal.cerrar() }; clientes.clear() }

    fun registrar(s: ServidorHttp, locales: Set<String>) {
        fun permitido(p: Peticion) {
            if (!n.config.bool("mcp.servidor", true)) falla(404, "El servidor MCP está desactivado")
            if (p.cliente in locales && !p.remoto) return
            val token = n.config.texto("mcp.token")
            val dado = (p.cabeceras["authorization"] ?: "").removePrefix("Bearer ").trim()
            if (token.isEmpty() || dado.isEmpty() || !java.security.MessageDigest.isEqual(token.toByteArray(), dado.toByteArray()))
                falla(401, "Hace falta el token de MCP (Ajustes > MCP) en la cabecera Authorization")
        }
        s.post("/mcp") { p ->
            permitido(p)
            val m = try { org.json.JSONTokener(String(p.cuerpo, Charsets.UTF_8)).nextValue() } catch (_: Exception) {
                return@post Respuesta.json(McpProto.error(null, -32700, "JSON no válido"), 400)
            }
            atender(m, p.cliente) ?: Respuesta(202)
        }
        s.get("/mcp") { _ -> Respuesta(405, cabeceras = mapOf("Allow" to "POST")) }
        s.delete("/mcp") { _ -> Respuesta(405, cabeceras = mapOf("Allow" to "POST")) }
        s.get("/api/mcp") { p ->
            val servidores = n.config.lista("mcp.servidores").objetos().map { sv -> if (p.admin) sv else JSONObject(sv.toString()).apply { remove("env"); remove("cabeceras") } }
            jo("servidor" to n.config.bool("mcp.servidor", true), "con_token" to n.config.texto("mcp.token").isNotEmpty(),
                "url" to "http://127.0.0.1:${n.servidor.puerto}/mcp", "orden" to "",
                "herramientas" to n.supervisor.para(listOf("*")).count { !it.nombre.startsWith("mcp_") },
                "servidores" to JSONArray(servidores), "clientes" to estado())
        }
        s.put("/api/mcp/servidores") { p ->
            if (!p.admin) falla(403, "Requiere modo administrador")
            val limpios = JSONArray()
            for (sv in (p.json().optJSONArray("servidores")?.objetos() ?: emptyList()).take(30)) {
                val nombre = sv.optString("nombre").lowercase().filter { it.isLetterOrDigit() || it in "-_" }.take(24)
                if (nombre.isEmpty() || (sv.optString("url").isEmpty() && sv.opt("orden").let { it == null || it.toString().isBlank() }))
                    falla(400, "Cada servidor necesita un nombre y una orden o una URL")
                val fila = jo("nombre" to nombre, "activo" to (sv.opt("activo") != false),
                    "riesgo" to (sv.optString("riesgo").takeIf { it in listOf("low", "medium", "high") } ?: "medium"))
                if (sv.optString("url").isNotEmpty()) {
                    if (!sv.optString("url").startsWith("http://") && !sv.optString("url").startsWith("https://")) falla(400, "La URL debe empezar por http:// o https://")
                    fila.put("url", sv.optString("url").take(500)); sv.optJSONObject("cabeceras")?.let { fila.put("cabeceras", it) }
                } else {
                    fila.put("orden", sv.get("orden")); sv.optJSONObject("env")?.let { fila.put("env", it) }
                }
                limpios.put(fila)
            }
            n.config.poner("mcp.servidores", limpios)
            conectar()
            jo("ok" to true, "servidores" to limpios)
        }
        s.put("/api/mcp") { p ->
            if (!p.admin) falla(403, "Requiere modo administrador")
            val c = p.json()
            if (c.has("servidor")) n.config.poner("mcp.servidor", c.optBoolean("servidor"))
            if (c.optBoolean("nuevo_token")) {
                val t = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(24).also { java.security.SecureRandom().nextBytes(it) })
                n.config.poner("mcp.token", t); return@put jo("ok" to true, "token" to t)
            }
            if (c.optBoolean("quitar_token")) n.config.poner("mcp.token", "")
            jo("ok" to true)
        }
        s.post("/api/mcp/reconectar") { p -> if (!p.admin) falla(403, "Requiere modo administrador"); conectarYa(); estado() }
    }
}
