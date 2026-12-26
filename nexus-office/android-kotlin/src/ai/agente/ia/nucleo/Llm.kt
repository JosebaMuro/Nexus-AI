package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/*
 * Modelos de lenguaje: protocolo de herramientas en texto, separacion del razonamiento <think> en streaming,
 * cliente de la API compatible con OpenAI (llama-server local, FreeLLMAPI, LM Studio...) y el gestor que elige con
 * que modelo se responde, igual que nexus/llm (backends.py, protocol.py y manager.py).
 */

class HerramientasNoAdmitidas(m: String) : RuntimeException(m)

object Protocolo {
    private val TOOL = Regex("<tool>\\s*(\\{.*?\\})\\s*</tool>", RegexOption.DOT_MATCHES_ALL)
    private val FENCE = Regex("```(?:json|tool)?\\s*(\\{\\s*\"(?:name|tool)\".*?\\})\\s*```", RegexOption.DOT_MATCHES_ALL)

    data class Llamada(val nombre: String, val args: JSONObject, val previo: String)

    fun analizar(texto: String): Llamada? {
        for (rx in listOf(TOOL, FENCE)) {
            val m = rx.find(texto) ?: continue
            val raw = m.groupValues[1]
            val d = try { JSONObject(raw) } catch (_: Exception) {
                try { JSONObject(raw.replace('\'', '"')) } catch (_: Exception) { null }
            } ?: continue
            val nombre = d.optString("name").ifEmpty { d.optString("tool") }
            if (nombre.isEmpty()) continue
            val a = d.opt("args") ?: d.opt("arguments") ?: d.opt("parameters") ?: JSONObject()
            val args = when (a) {
                is JSONObject -> a
                is String -> try { JSONObject(a) } catch (_: Exception) { jo("input" to a) }
                else -> jo("input" to a)
            }
            return Llamada(nombre, args, texto.substring(0, m.range.first).trim())
        }
        return null
    }

    fun resultado(nombre: String, r: Any?): String {
        var cuerpo = if (r is String) r else aJson(r).toString()
        if (cuerpo.length > 6000) cuerpo = cuerpo.take(6000) + "...[recortado]"
        return "<tool_result name=\"$nombre\">$cuerpo</tool_result>"
    }

    fun instrucciones(defs: List<JSONObject>): String {
        if (defs.isEmpty()) return ""
        val l = mutableListOf("Tienes herramientas. Para usar una, responde SOLO con una linea asi:",
            "<tool>{\"name\": \"NOMBRE\", \"args\": {...}}</tool>",
            "Recibiras el resultado en <tool_result>. Despues responde al usuario con normalidad.",
            "Usa herramientas solo cuando aporten algo. Herramientas disponibles:")
        for (t in defs) {
            val props = t.optJSONObject("parameters")?.optJSONObject("properties") ?: JSONObject()
            val args = props.keys().asSequence().joinToString(", ") { "$it: ${props.optJSONObject(it)?.optString("type", "string") ?: "string"}" }
            l.add("- ${t.getString("name")}($args): ${t.optString("description")}")
        }
        return l.joinToString("\n")
    }
}

/** Separa <think>...</think> de la respuesta visible mientras llega (ThinkSplitter de la edicion Python). */
class SeparadorRazonamiento(modo: String = "tags", private val retener: Int = 6000) {
    private var dentro = false
    private var pendiente = modo == "detect"
    private var buf = StringBuilder()
    val pensado = StringBuilder()
    var visibles = 0
    var trozos = 0

    fun servidorSepara() { pendiente = false }

    fun dar(trozo: String): Pair<String, String> {
        trozos++
        buf.append(trozo)
        val vis = StringBuilder(); val th = StringBuilder()
        while (buf.isNotEmpty()) {
            val s = buf.toString()
            if (pendiente) {
                val l = s.trimStart()
                if (l.startsWith("<think>")) { buf = StringBuilder(l.substring(7)); dentro = true; pendiente = false; continue }
                val i = s.indexOf("</think>")
                if (i >= 0) { th.append(s.substring(0, i)); buf = StringBuilder(s.substring(i + 8).trimStart('\n')); pendiente = false; continue }
                if (s.length > retener) { pendiente = false; continue }
                break
            }
            if (dentro) {
                val i = s.indexOf("</think>")
                if (i >= 0) { th.append(s.substring(0, i)); buf = StringBuilder(s.substring(i + 8).trimStart('\n')); dentro = false; continue }
                if (s.length > 7) { th.append(s.substring(0, s.length - 7)); buf = StringBuilder(s.substring(s.length - 7)) }
                break
            }
            val i = s.indexOf("<think>")
            if (i >= 0) { vis.append(s.substring(0, i)); buf = StringBuilder(s.substring(i + 7)); dentro = true; continue }
            val j = s.lastIndexOf('<')
            if (j >= 0 && "<think>".startsWith(s.substring(j)) && s.length - j < 7) {
                vis.append(s.substring(0, j)); buf = StringBuilder(s.substring(j))
            } else { vis.append(s); buf = StringBuilder() }
            break
        }
        return salida(vis.toString(), th.toString())
    }

    fun vaciar(): Pair<String, String> {
        val r = buf.toString(); buf = StringBuilder()
        return if (dentro) salida("", r) else salida(r, "")
    }

    private fun salida(v: String, t: String): Pair<String, String> {
        if (t.isNotEmpty()) pensado.append(t)
        visibles += v.trim().length
        return v to t
    }
}

data class OpcionesLlm(
    var temperatura: Double = 0.7,
    var maxTokens: Int = 1024,
    var razonamiento: String = "auto",      // auto | off
    var modoThink: String = "tags",
    var cuerpoExtra: JSONObject? = null,
    var herramientas: List<JSONObject>? = null,  // llamadas nativas (API tools)
    var alRazonar: ((String) -> Unit)? = null,
)

/** Cliente de /v1/chat/completions en streaming. */
class ClienteOpenAI(var base: String, var clave: String = "", var modeloDefecto: String = "", var timeoutS: Int = 180) {
    var ultimas = jo("tokens" to 0, "seconds" to 0.0, "ttft" to 0.0)

    private fun abrir(ruta: String, metodo: String = "GET", timeout: Int = 3000): HttpURLConnection {
        val c = URL(base.trimEnd('/') + ruta).openConnection() as HttpURLConnection
        c.requestMethod = metodo
        c.connectTimeout = timeout
        c.readTimeout = if (metodo == "GET") timeout else timeoutS * 1000
        if (clave.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $clave")
        return c
    }

    fun disponible(): Boolean = try { abrir("/models", timeout = 1500).responseCode == 200 } catch (_: Exception) { false }

    fun modelos(): List<String> = try {
        val c = abrir("/models")
        JSONObject(c.inputStream.bufferedReader().readText()).optJSONArray("data")?.objetos()?.map { it.optString("id") } ?: emptyList()
    } catch (_: Exception) { emptyList() }

    /** Devuelve el texto visible (con la llamada a herramienta traducida a <tool>...</tool>) y lo va pasando a alTrozo. */
    fun charlar(mensajes: List<JSONObject>, modelo: String, o: OpcionesLlm, alTrozo: (String) -> Unit): String {
        val msgs = JSONArray()
        for (m in unirRoles(mensajes)) {
            val imgs = m.optJSONArray("images")
            if (imgs != null && imgs.length() > 0) {
                val partes = JSONArray().put(jo("type" to "text", "text" to m.optString("content")))
                for (b in imgs.textos()) partes.put(jo("type" to "image_url", "image_url" to jo("url" to "data:image/png;base64,$b")))
                msgs.put(jo("role" to m.optString("role"), "content" to partes))
            } else msgs.put(jo("role" to m.optString("role"), "content" to m.optString("content")))
        }
        val cuerpo = jo("model" to modelo.ifEmpty { modeloDefecto.ifEmpty { modelos().firstOrNull() ?: "default" } },
            "messages" to msgs, "stream" to true, "temperature" to o.temperatura, "max_tokens" to o.maxTokens)
        if (o.razonamiento == "off") cuerpo.put("chat_template_kwargs", jo("enable_thinking" to false))
        o.cuerpoExtra?.let { e -> e.keys().forEach { cuerpo.put(it, e.get(it)) } }
        o.herramientas?.takeIf { it.isNotEmpty() }?.let { hs ->
            cuerpo.put("tools", JSONArray(hs.map { t ->
                jo("type" to "function", "function" to jo("name" to t.getString("name"), "description" to t.optString("description"),
                    "parameters" to (t.optJSONObject("parameters") ?: jo("type" to "object", "properties" to JSONObject()))))
            }))
        }
        val sp = SeparadorRazonamiento(o.modoThink)
        val t0 = System.currentTimeMillis()
        var primero = 0L
        val visible = StringBuilder()
        fun emitir(v: String) { if (v.isNotEmpty()) { if (primero == 0L) primero = System.currentTimeMillis() - t0; visible.append(v); alTrozo(v) } }
        val c = abrir("/chat/completions", "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(cuerpo.toString().toByteArray()) }
        val codigo = c.responseCode
        if (codigo >= 400) {
            val err = (c.errorStream ?: c.inputStream)?.bufferedReader()?.readText()?.take(400) ?: ""
            if (cuerpo.has("tools")) throw HerramientasNoAdmitidas(err)
            throw RuntimeException("El modelo respondio $codigo: $err")
        }
        val llamadas = sortedMapOf<Int, Pair<StringBuilder, StringBuilder>>()
        BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
            while (true) {
                val linea = r.readLine() ?: break
                if (!linea.startsWith("data:")) continue
                val carga = linea.substring(5).trim()
                if (carga == "[DONE]") break
                val delta = try { JSONObject(carga).getJSONArray("choices").getJSONObject(0).optJSONObject("delta") } catch (_: Exception) { null } ?: continue
                val pensado = delta.optString("reasoning_content").ifEmpty { delta.optString("reasoning") }
                if (pensado.isNotEmpty() && pensado != "null") {
                    sp.servidorSepara(); sp.trozos++; sp.pensado.append(pensado); o.alRazonar?.invoke(pensado)
                }
                delta.optJSONArray("tool_calls")?.objetos()?.forEach { tc ->
                    val slot = llamadas.getOrPut(tc.optInt("index", 0)) { StringBuilder() to StringBuilder() }
                    val fn = tc.optJSONObject("function")
                    if (fn != null) {
                        fn.optString("name").takeIf { it.isNotEmpty() && it != "null" }?.let { slot.first.append(it) }
                        fn.optString("arguments").takeIf { it != "null" }?.let { slot.second.append(it) }
                    }
                }
                val contenido = delta.optString("content")
                if (contenido.isNotEmpty() && !delta.isNull("content")) {
                    val (v, th) = sp.dar(contenido)
                    if (th.isNotEmpty()) o.alRazonar?.invoke(th)
                    emitir(v)
                }
            }
        }
        val (v, th) = sp.vaciar()
        if (th.isNotEmpty()) o.alRazonar?.invoke(th)
        emitir(v)
        llamadas.values.firstOrNull()?.let { (nombre, args) ->
            val a = try { JSONObject(args.toString().ifEmpty { "{}" }) } catch (_: Exception) { jo("input" to args.toString()) }
            sp.visibles++
            emitir("<tool>${jo("name" to nombre.toString(), "args" to a)}</tool>")
        }
        if (sp.visibles == 0 && sp.pensado.isNotBlank()) emitir(agotoRazonando(sp.pensado.toString()))
        ultimas = jo("tokens" to sp.trozos, "seconds" to (System.currentTimeMillis() - t0) / 1000.0, "ttft" to primero / 1000.0)
        return visible.toString()
    }

    companion object {
        fun unirRoles(ms: List<JSONObject>): List<JSONObject> {
            val out = ArrayList<JSONObject>()
            for (m in ms) {
                val prev = out.lastOrNull()
                if (prev != null && prev.optString("role") == m.optString("role") && m.optString("role") != "system") {
                    prev.put("content", prev.optString("content") + "\n\n" + m.optString("content"))
                    val im = prev.optJSONArray("images") ?: JSONArray()
                    m.optJSONArray("images")?.textos()?.forEach { im.put(it) }
                    prev.put("images", im)
                } else out.add(m.copia())
            }
            return out
        }

        fun agotoRazonando(r: String): String {
            val cola = r.trim().takeLast(1500)
            return if (cola.isEmpty()) "" else "_(El modelo ha agotado el límite de tokens mientras razonaba y no ha llegado a escribir la respuesta. " +
                "Sube «llm.reasoning_budget» en Ajustes o usa un modelo mayor o la GPU/NPU. Lo último que estaba pensando:)_\n\n> " + cola.replace("\n", "\n> ")
        }
    }
}

/**
 * Elige con que se responde: FreeLLMAPI o un endpoint compatible (si estan configurados y responden), el modelo GGUF
 * local con llama-server (NPU, GPU o CPU) o, sin nada, el modo basico que explica como conseguir un modelo.
 */
class GestorLlm(private val n: Nucleo) {
    private val log = Log("llm")
    private var flFalloHasta = 0.0
    var flUltimoError = ""
    val nativasOff = HashSet<String>()
    private val cacheDisp = HashMap<String, Pair<Double, Boolean>>()

    private fun cfg() = n.config

    private fun disponibleCacheado(clave: String, f: () -> Boolean): Boolean {
        val c = cacheDisp[clave]
        if (c != null && ahora() - c.first < 15) return c.second
        val v = try { f() } catch (_: Exception) { false }
        cacheDisp[clave] = ahora() to v
        return v
    }

    fun clienteFreellm() = ClienteOpenAI(cfg().texto("freellmapi.url", "http://127.0.0.1:3001/v1"), cfg().texto("freellmapi.clave"),
        cfg().texto("freellmapi.modelo", "auto"), cfg().ent("llm.request_timeout", 180))
    fun clienteOpenai() = ClienteOpenAI(cfg().texto("llm.openai_base_url"), cfg().texto("llm.openai_api_key"),
        cfg().texto("llm.openai_model"), cfg().ent("llm.request_timeout", 180))

    private fun freellmOk(): Boolean = ahora() >= flFalloHasta && cfg().texto("freellmapi.url").isNotEmpty() &&
        disponibleCacheado("freellmapi") { clienteFreellm().disponible() }

    fun disponible(b: String): Boolean = when (b) {
        "llamaserver" -> n.motor.disponible()
        "openai" -> cfg().texto("llm.openai_base_url").isNotEmpty() && disponibleCacheado("openai") { clienteOpenai().disponible() }
        "freellmapi" -> freellmOk()
        "builtin" -> true
        else -> false
    }

    fun elegir(spec: String = "default", local: Boolean = false): Pair<String, String> {
        if (spec.isNotEmpty() && spec != "default" && ":" in spec) {
            val (b, m) = spec.split(":", limit = 2)
            if (b == "freellmapi") { if (!local && freellmOk()) return b to m } else if (disponible(b)) return b to m
        }
        var defecto = cfg().texto("llm.default_model")
        if (defecto.startsWith("freellmapi:")) {
            if (!local && freellmOk()) return "freellmapi" to defecto.substringAfter(":").ifEmpty { "auto" }
            defecto = cfg().texto("freellmapi.previo")
        }
        if (":" in defecto) { val (b, m) = defecto.split(":", limit = 2); if (disponible(b)) return b to m }
        if (n.motor.disponible()) return "llamaserver" to (n.modelos.activo("llm")?.optString("id") ?: "")
        if (disponible("openai")) return "openai" to cfg().texto("llm.openai_model")
        return "builtin" to "nexus-core"
    }

    fun estado(): JSONObject {
        val (b, m) = elegir()
        val disp = JSONObject()
        for (x in listOf("llamaserver", "llamacpp", "ollama", "openai", "transformers", "builtin", "nube", "freellmapi",
                "onnx", "openvino", "litert", "executorch", "mlc", "tensorrt", "genie"))
            disp.put(x, if (x in setOf("llamaserver", "openai", "freellmapi", "builtin")) disponible(x) else false)
        return jo("backend" to b, "model" to m, "available" to disp)
    }

    fun nativas(spec: String = "default"): Boolean {
        val b = elegir(spec).first
        return b in setOf("llamaserver", "openai", "freellmapi") && b !in nativasOff
    }

    fun tieneModeloReal(): Boolean = elegir().first != "builtin"

    private fun esRazonador(b: String, m: String): Boolean {
        if (b != "llamaserver") return false
        val e = n.modelos.activo("llm") ?: return false
        if (e.has("reasoning")) return e.optBoolean("reasoning")
        return Regex("think|reason|\\br1\\b|-r1|qwq|magistral|deepseek-r", RegexOption.IGNORE_CASE).containsMatchIn("${e.optString("id")} ${e.optString("name")} $m")
    }

    /** Respuesta en streaming con el modelo elegido; si FreeLLMAPI falla antes de responder, contesta el local. */
    fun charlar(mensajes: List<JSONObject>, spec: String, o: OpcionesLlm, alTrozo: (String) -> Unit): String {
        val (b, m) = elegir(spec)
        if (b != "freellmapi") return charlarCon(b, m, mensajes, o, alTrozo)
        var dio = false
        try {
            return charlarCon(b, m, mensajes, o) { dio = true; alTrozo(it) }
        } catch (e: Exception) {
            if (dio) throw e
            flFalloHasta = ahora() + 60
            flUltimoError = "${e.javaClass.simpleName}: ${e.message}".take(300)
            log.aviso("FreeLLMAPI no ha respondido ($flUltimoError): responde el modelo local")
        }
        val (lb, lm) = elegir(spec, local = true)
        return charlarCon(lb, lm, mensajes, o, alTrozo)
    }

    fun completar(prompt: String, maxTokens: Int = 512): String {
        val o = OpcionesLlm(maxTokens = maxTokens, cuerpoExtra = null)
        val r = charlar(listOf(jo("role" to "user", "content" to prompt)), "default", o) {}
        return if (r.startsWith("_(El modelo ha agotado")) "" else r
    }

    private fun charlarCon(b: String, m: String, mensajes: List<JSONObject>, o: OpcionesLlm, alTrozo: (String) -> Unit): String {
        val t0 = System.currentTimeMillis()
        try {
            val r = when (b) {
                "builtin" -> basico(mensajes, alTrozo)
                "freellmapi" -> clienteFreellm().charlar(mensajes, m, o, alTrozo)
                "openai" -> clienteOpenai().charlar(mensajes, m, o, alTrozo)
                "llamaserver" -> local(mensajes, m, o, alTrozo)
                else -> throw RuntimeException("motor desconocido: $b")
            }
            n.monitor.llamada(b, m, System.currentTimeMillis() - t0, r.length)
            return r
        } catch (e: Exception) {
            n.monitor.error("llm", "$b: ${e.message}")
            throw e
        }
    }

    private fun local(mensajes: List<JSONObject>, m: String, o0: OpcionesLlm, alTrozo: (String) -> Unit): String {
        val o = o0.copy()
        val perfil = n.hardware.perfilLlm()
        val nCtx = perfil.optInt("n_ctx", 4096)
        val presupuesto = cfg().ent("llm.reasoning_budget", 2048)
        val razona = esRazonador("llamaserver", m)
        val apagado = cfg().texto("llm.reasoning", "auto") == "off" || o.razonamiento == "off"
        if (razona && !apagado) {
            o.modoThink = "detect"
            o.maxTokens += presupuesto
            o.cuerpoExtra = jo("reasoning_budget_tokens" to presupuesto,
                "reasoning_budget_message" to "\n\nYa he pensado bastante: respondo ahora con lo que tengo.\n")
        } else if (razona) o.razonamiento = "off"
        o.maxTokens = minOf(o.maxTokens, maxOf(256, if (razona) nCtx / 2 else nCtx / 3))
        val msgs = ajustarContexto(mensajes, nCtx, o.maxTokens)
        val cliente = n.motor.asegurar()
        val sinVision = n.modelos.activo("llm")?.optString("mmproj").isNullOrEmpty()
        val finales = if (sinVision) msgs.map { it.copia().apply { remove("images") } } else msgs
        val t0 = System.nanoTime(); var primero = 0L; var trozos = 0
        val medir: (String) -> Unit = { t -> if (primero == 0L) primero = System.nanoTime(); trozos++; alTrozo(t) }
        val r = try {
            cliente.charlar(finales, "local", o, medir)
        } catch (e: java.io.IOException) {
            if (n.motor.vivo()) throw e
            log.aviso("llama-server se detuvo durante la peticion; se reinicia")
            n.motor.caidaDurante()
            n.motor.asegurar().charlar(finales, "local", o, medir)
        }
        // autoajuste: velocidad real de esta respuesta (cada trozo del stream es ~1 token)
        if (primero > 0 && trozos > 8) try {
            n.hardware.anotarRespuesta(trozos, (System.nanoTime() - t0) / 1e9, (primero - t0) / 1e9)
        } catch (_: Exception) {}
        return r
    }

    /** Sin modelo: lo dice claro y explica como tener uno (el modo basico de la edicion Python). */
    private fun basico(mensajes: List<JSONObject>, alTrozo: (String) -> Unit): String {
        val t = "Todavía no hay ningún modelo de IA activo en este móvil. Ve a **Modelos** y descarga el recomendado " +
            "para tu teléfono (la app elige el adecuado a tu RAM), o configura FreeLLMAPI o un endpoint en **Ajustes**. " +
            "Mientras tanto puedo usar mis herramientas: calcular, decir la hora, buscar en la web o trabajar en Termux."
        alTrozo(t)
        return t
    }

    companion object {
        private fun tokens(m: JSONObject) = m.optString("content").length / 3.5 + 8
        fun ajustarContexto(ms: List<JSONObject>, nCtx: Int, respuesta: Int): List<JSONObject> {
            val presupuesto = nCtx - respuesta - 48
            val l = ms.map { it.copia() }.toMutableList()
            while (l.sumOf { tokens(it) } > presupuesto && l.size > 2) l.removeAt(1)
            val exceso = l.sumOf { tokens(it) } - presupuesto
            if (exceso > 0 && l.isNotEmpty() && l[0].optString("role") == "system") {
                val keep = maxOf(400, ((tokens(l[0]) - exceso) * 3.2).toInt())
                l[0].put("content", l[0].optString("content").take(keep))
            }
            return l
        }
    }
}
