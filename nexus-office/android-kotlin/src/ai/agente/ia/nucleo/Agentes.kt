package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Sistema de agentes (nexus/agents/manager.py): cada agente es un JSON en datos/agents (se siembran los de la
 * edicion Python, convertidos de agents/defaults (yaml) al construir la APK). Enrutado por palabras clave, prompt
 * de sistema con memoria y herramientas, y el bucle de herramientas con streaming por WebSocket.
 */
class Agentes(private val n: Nucleo) {
    private val log = Log("agents")
    private val dir = File(n.plataforma.datos, "agents").apply { mkdirs() }
    private val agentes = LinkedHashMap<String, JSONObject>()

    companion object {
        val ESTILO = mapOf("breve" to "Responde de forma breve y directa (1-3 frases salvo que se pida mas).",
            "equilibrado" to "Responde con claridad y la extension justa.", "detallado" to "Responde de forma detallada, con ejemplos y estructura.")
        val IDIOMA = mapOf("es" to "espanol", "en" to "ingles", "ca" to "catalan", "eu" to "euskera", "gl" to "gallego", "fr" to "frances",
            "pt" to "portugues", "de" to "aleman", "it" to "italiano")
        val CAMPOS = jo("id" to "", "name" to "", "description" to "", "system_prompt" to "Eres un asistente util.", "model" to "default",
            "temperature" to null, "max_tokens" to null, "tools" to ja("*"), "memory" to true, "can_delegate_to" to JSONArray(),
            "keywords" to JSONArray(), "specialty" to "", "color" to "#00f0ff", "icon" to "◆", "enabled" to true, "sexo" to "", "voz" to "",
            "voz_ritmo" to 0.0, "max_steps" to 0, "avatar" to "")
        private val MATH = Regex("^[\\d\\s.,+\\-*/^()%a-z_]*\\d[\\d\\s.,+\\-*/^()%a-z_]*$", RegexOption.IGNORE_CASE)

        /** Intenciones inequivocas que se resuelven sin esperar al modelo (via rapida de la edicion Python). */
        fun intencion(texto: String, hs: Set<String>): Pair<String, JSONObject>? {
            val low = texto.lowercase().trim()
            val expr = low.replace(Regex("^(cu[aá]nto es|cu[aá]nto da|calcula|calculate|what is|resuelve)\\s*"), "").trim(' ', '?', '¿', '=')
            if ("calculator" in hs && expr.isNotEmpty() && MATH.matches(expr) && Regex("[+\\-*/^%]|sqrt|sin|cos|log").containsMatchIn(expr))
                return "calculator" to jo("expression" to expr)
            if ("datetime_now" in hs && Regex("\\b(qu[eé] hora es|qu[eé] d[ií]a es hoy|qu[eé] fecha es|what time is it)\\b").containsMatchIn(low))
                return "datetime_now" to JSONObject()
            if ("terminal_ejecutar" in hs) {
                val t = texto.trim()
                val m = Regex("^\\$\\s+(.+)", RegexOption.DOT_MATCHES_ALL).find(t)
                    ?: Regex("^(?:ejecuta|corre|lanza|run)(?: en (?:la )?(?:terminal|consola|termux))?\\s*:\\s*(.+)", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(t)
                    ?: Regex("^(?:ejecuta|corre|lanza|run)\\b[^`]*`([^`]+)`\\s*$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(t)
                if (m != null) return "terminal_ejecutar" to jo("orden" to m.groupValues[1].trim())
            }
            return null
        }

        fun trasHerramienta(nombre: String, r: Any?): String {
            val d = r as? JSONObject
            if (d != null && d.has("error")) return "La herramienta **$nombre** no pudo completarse: ${d.optString("error")}"
            return when (nombre) {
                "calculator" -> "El resultado es **${d?.opt("result")}**."
                "datetime_now" -> "Ahora son las **${d?.optString("time")}** del ${d?.optString("weekday")} ${d?.optString("date")}."
                "terminal_ejecutar" -> "```console\n$ ${d?.optString("carpeta")}\n${d?.optString("salida")?.trimEnd()}\n```\n" +
                    (if (d?.optBoolean("cortada") == true) "_(cortada por tiempo)_" else "Código de salida: ${d?.opt("codigo")}")
                else -> "```json\n${aJson(r).toString().take(3000)}\n```"
            }
        }
    }

    init { sembrar(); recargar() }

    private fun sembrar() {
        val lista = n.recursoJson("datos/agentes.json") as? JSONArray ?: return
        for (a in lista.objetos()) {
            val f = File(dir, "${a.optString("id")}.json")
            if (!f.exists()) { escribirAtomico(f, a.toString(1)); continue }
            // agente que estaba apagado a la espera de su fase y que esta version ya trae: se enciende
            if (!a.has("pendiente_fase")) try {
                val viejo = JSONObject(f.readText())
                if (viejo.has("pendiente_fase")) { viejo.remove("pendiente_fase"); viejo.put("enabled", true); escribirAtomico(f, viejo.toString(1)) }
            } catch (_: Exception) {}
        }
    }

    @Synchronized
    fun recargar() {
        agentes.clear()
        dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }?.forEach { f ->
            try { val a = Config.mezclar(CAMPOS, JSONObject(f.readText())); agentes[a.getString("id")] = a } catch (e: Exception) { log.error("Agente invalido ${f.name}: ${e.message}") }
        }
    }

    fun obtener(id: String): JSONObject? = synchronized(this) { agentes[id] }
    fun lista(): List<JSONObject> = synchronized(this) { agentes.values.filter { it.optBoolean("enabled", true) } }
    fun todos(): List<JSONObject> = synchronized(this) { agentes.values.toList() }

    fun guardar(d: JSONObject): JSONObject {
        val id = d.optString("id").lowercase().replace(Regex("[^a-z0-9_\\-]"), "").take(30)
        if (id.isEmpty()) falla(400, "id invalido")
        val a = Config.mezclar(CAMPOS, d).put("id", id)
        escribirAtomico(File(dir, "$id.json"), a.toString(1))
        synchronized(this) { agentes[id] = a }
        return a
    }

    fun borrar(id: String) {
        if (id == "nexus") falla(400, "El agente principal no se puede borrar")
        File(dir, "$id.json").delete()
        synchronized(this) { agentes.remove(id) }
    }

    // ------------------------------------------------------------ enrutado
    fun puntosClave(a: JSONObject, texto: String) = puntos(a, texto)
    fun defectos(): List<JSONObject> = (n.recursoJson("datos/agentes.json") as? JSONArray)?.objetos() ?: emptyList()
    fun defecto(id: String) = defectos().firstOrNull { it.optString("id") == id }

    private fun puntos(a: JSONObject, texto: String): Double {
        val palabras = Texto.tokens(texto).toSet()
        val low = Texto.tokens(texto).joinToString(" ")
        var s = 0.0
        for (k in listaTextos(a.opt("keywords"))) {
            val kt = Texto.tokens(k).joinToString(" ")
            if (" " in kt && kt in low) s += 2 else if (kt in palabras) s += 1
        }
        return s
    }

    fun enrutar(texto: String, imagenes: Boolean): String {
        if (imagenes) return "nexus"
        var mejor = "nexus"; var p = 0.5
        for (a in lista()) { val s = puntos(a, texto); if (s > p) { mejor = a.getString("id"); p = s } }
        return mejor
    }

    // ------------------------------------------------------------ prompt
    private fun sistema(a: JSONObject, info: JSONObject, hs: List<Herramienta>, textoHs: Boolean): String {
        val cfg = n.config
        val lang = IDIOMA[cfg.texto("user.language", "es")] ?: cfg.texto("user.language", "es")
        var estilo = ESTILO[cfg.texto("user.response_style", "equilibrado")] ?: ""
        val sesgo = info.optJSONObject("profile")?.optString("length_bias")?.toDoubleOrNull() ?: 0.0
        if (sesgo <= -0.3) estilo += " El usuario prefiere respuestas cortas." else if (sesgo >= 0.3) estilo += " El usuario valora respuestas completas."
        val partes = mutableListOf(a.optString("system_prompt").replace("{assistant_name}", cfg.texto("user.assistant_name", "Agente IA")),
            "Responde siempre en $lang. $estilo Usa Markdown sencillo (sin LaTeX).")
        val pautas = info.optJSONArray("behaviors")?.textos() ?: emptyList()
        if (pautas.isNotEmpty()) partes.add("Pautas de comportamiento que el usuario te ha pedido (respetalas siempre):\n" + pautas.joinToString("\n") { "- ${it.take(200)}" })
        val dinamico = mutableListOf<String>()
        if (hs.isNotEmpty()) {
            partes.add(if (textoHs) Protocolo.instrucciones(hs.map { it.publica() }) else
                "Dispones de herramientas: usalas cuando aporten algo (calcular, buscar, recordar, trabajar en Termux...). Nunca inventes resultados, enlaces ni imagenes: usa la herramienta.")
            if (hs.any { it.nombre.startsWith("terminal_") || it.nombre.startsWith("file_") || it.nombre == "python_exec" })
                partes.add("Tu PC es Termux: un Linux (bash, pkg/apt) dentro de este movil Android, con internet. Ahi puedes instalar entornos " +
                    "(pkg install python nodejs git clang...), crear proyectos, compilar, lanzar servidores y gestionar ficheros sin pedir permiso. " +
                    "Tu carpeta es ${Termux.HOME} (relativas desde ahi). Salir de Termux (ficheros de otras carpetas del movil, la ubicacion) " +
                    "requiere que el usuario lo apruebe: hazlo solo si hace falta.")
            if (hs.any { it.nombre == "delegate" }) {
                val dele = listaTextos(a.opt("can_delegate_to"))
                val otros = lista().filter { it.getString("id") != a.getString("id") && (dele.isEmpty() || "*" in dele || it.getString("id") in dele) }
                if (otros.isNotEmpty()) partes.add("Agentes en los que puedes delegar: " + otros.joinToString("; ") { "${it.getString("id")} (${it.optString("description")})" })
            }
        }
        val hechos = info.optJSONArray("facts")?.textos() ?: emptyList()
        if (hechos.isNotEmpty()) dinamico.add("Datos que has aprendido (\"Usuario\" es la persona con la que hablas, no tu):\n" + hechos.take(12).joinToString("\n") { "- $it" })
        info.optJSONArray("memories")?.objetos()?.takeIf { it.isNotEmpty() }?.let { m -> dinamico.add("Recuerdos relevantes:\n" + m.joinToString("\n") { "- ${it.optString("content").take(300)}" }) }
        info.optJSONArray("lessons")?.objetos()?.takeIf { it.isNotEmpty() }?.let { m -> dinamico.add("Lecciones aprendidas (evita repetir estos errores):\n" + m.joinToString("\n") { "- ${it.optString("content").take(250)}" }) }
        info.optJSONArray("library")?.objetos()?.takeIf { it.isNotEmpty() }?.let { m -> dinamico.add("De la biblioteca de documentos (cita el documento y la pagina si lo usas):\n" +
            m.joinToString("\n") { "- [${it.optString("title").take(60)}, p. ${it.optInt("page")}] ${it.optString("text").take(500)}" }) }
        info.optJSONArray("examples")?.objetos()?.takeIf { it.isNotEmpty() }?.let { m -> dinamico.add("Ejemplos de respuestas que el usuario valoro:\n" + m.joinToString("\n---\n") { it.optString("content").take(600) }) }
        dinamico.add("Fecha y hora actuales: ${SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.ROOT).format(Date())}.")
        return (partes + dinamico).joinToString("\n\n")
    }

    // ------------------------------------------------------------ ejecucion
    fun ejecutar(idPedido: String, texto: String, sesion: String, imagenes: List<String> = emptyList(), emitir0: (JSONObject) -> Unit = {},
                 profundidad: Int = 0, guardar: Boolean = true, vivo: Boolean = false): JSONObject {
        val id = if (idPedido.isEmpty() || idPedido == "auto") enrutar(texto, imagenes.isNotEmpty()) else idPedido
        val a = obtener(id) ?: obtener("nexus") ?: agentes.values.first()
        val aid = a.getString("id")
        val emitir: (JSONObject) -> Unit = { e -> if (profundidad == 0) n.actividad(aid, e, texto); emitir0(e) }
        emitir(jo("type" to "agent", "agent" to aid, "name" to a.optString("name"), "color" to a.optString("color"), "icon" to a.optString("icon")))
        val usaMemoria = a.optBoolean("memory", true) && n.config.bool("user.memory_enabled", true)
        if (guardar && usaMemoria) {
            val aprendido = n.aprendizaje.alMensaje(texto)
            if (aprendido.isNotEmpty()) emitir(jo("type" to "learned", "items" to aprendido.take(8)))
        }
        val info = if (usaMemoria) n.aprendizaje.contexto(texto, aid, n.config.ent("memory.top_k", 6))
                   else jo("memories" to JSONArray(), "examples" to JSONArray(), "lessons" to JSONArray(), "facts" to JSONArray(), "profile" to JSONObject())
        if (a.optBoolean("rag", true) && n.rag.estadisticas().optInt("chunks") > 0)
            info.put("library", JSONArray(n.rag.buscar(texto, n.config.ent("rag.top_k", 3), aid).filter { it.optDouble("score") > 1.0 }))
        val todas = n.supervisor.para(listaTextos(a.opt("tools")))
        val hs = todas
        var nativas = hs.isNotEmpty() && n.llm.nativas(a.optString("model", "default"))
        val msgs = mutableListOf(jo("role" to "system", "content" to sistema(a, info, hs, !nativas)))
        if (vivo) msgs[0].put("content", msgs[0].getString("content") + "\n\nConversacion EN VIVO por voz: lo que digas se leera en voz alta. Responde como al " +
            "hablar: 1-3 frases cortas y naturales, sin Markdown, listas, tablas, enlaces ni emojis. Si hace falta mas detalle, ofrece ampliarlo.")
        if (hs.any { it.nombre.startsWith("terminal_") } && listaTextos(a.opt("tools")) != listOf("*"))
            try { msgs[0].put("content", msgs[0].getString("content") + "\n\n" + n.terminal.contexto(sesion.ifEmpty { "agente" })) } catch (_: Exception) {}
        try { n.mundo.contextoPara(texto).takeIf { it.isNotEmpty() }?.let { msgs[0].put("content", msgs[0].getString("content") + "\n\n" + it) } } catch (_: Exception) {}
        if (guardar) {
            for (m in n.memoria.historial(sesion, 12)) if (m.txt("role") in setOf("user", "assistant") && m.txt("content").isNotEmpty())
                msgs.add(jo("role" to m.txt("role"), "content" to m.txt("content").take(3000)))
            n.memoria.anadirMensaje(sesion, "user", texto + if (imagenes.isNotEmpty()) "\n[${imagenes.size} imagen(es) adjunta(s)]" else "", aid)
        }
        msgs.add(jo("role" to "user", "content" to texto, "images" to imagenes))
        val ctx = Contexto(n, aid, sesion, emitir, profundidad)
        val maxPasos = a.optInt("max_steps", 0).takeIf { it > 0 } ?: n.config.ent("llm.max_tool_steps", 5)
        val respuesta = mutableListOf<String>()
        val registroHs = JSONArray()
        val intento = if (todas.isNotEmpty() && imagenes.isEmpty()) intencion(texto, todas.map { it.nombre }.toSet()) else null
        for (paso in 0..maxPasos) {
            emitir(jo("type" to "state", "state" to "thinking"))
            var buf: String
            if (paso == 0 && intento != null) buf = "<tool>${jo("name" to intento.first, "args" to intento.second)}</tool>"
            else {
                val o = OpcionesLlm(temperatura = if (a.isNull("temperature")) n.config.num("llm.temperature", 0.7) else a.optDouble("temperature", 0.7),
                    maxTokens = if (a.isNull("max_tokens")) n.config.ent("llm.max_tokens", 1024) else a.optInt("max_tokens", 1024),
                    alRazonar = { t -> emitir(jo("type" to "reasoning", "text" to t, "agent" to aid)) })
                if (vivo) { o.maxTokens = minOf(o.maxTokens, n.config.ent("live.max_tokens", 400)); o.razonamiento = "off" }
                if (nativas) o.herramientas = hs.map { it.publica() }
                val trozo: (String) -> Unit = { t -> emitir(jo("type" to "token", "text" to t, "agent" to aid)) }
                buf = try {
                    n.llm.charlar(msgs, a.optString("model", "default"), o, trozo)
                } catch (e: HerramientasNoAdmitidas) {
                    nativas = false
                    n.llm.nativasOff.add(n.llm.elegir(a.optString("model", "default")).first)
                    msgs[0].put("content", sistema(a, info, hs, true))
                    o.herramientas = null
                    n.llm.charlar(msgs, a.optString("model", "default"), o, trozo)
                }
            }
            val llamada = if (hs.isNotEmpty()) Protocolo.analizar(buf) else null
            if (llamada == null || paso == maxPasos) {
                respuesta.add(Regex("<tool>.*?</tool>", RegexOption.DOT_MATCHES_ALL).replace(buf, "").trim())
                break
            }
            if (llamada.previo.isNotEmpty()) respuesta.add(llamada.previo)
            emitir(jo("type" to "tool_call", "name" to llamada.nombre, "args" to llamada.args))
            emitir(jo("type" to "state", "state" to "tool"))
            val r = n.supervisor.ejecutar(llamada.nombre, llamada.args, ctx)
            val err = (r as? JSONObject)?.has("error") == true
            registroHs.put(jo("tool" to llamada.nombre, "ok" to !err))
            emitir(jo("type" to "tool_result", "name" to llamada.nombre, "result" to aJson(r).toString().take(1500)))
            if (paso == 0 && intento != null && !err) {
                val fin = trasHerramienta(llamada.nombre, r)
                emitir(jo("type" to "token", "text" to fin, "agent" to aid))
                respuesta.add(fin)
                break
            }
            msgs.add(jo("role" to "assistant", "content" to buf))
            msgs.add(jo("role" to "user", "content" to Protocolo.resultado(llamada.nombre, r)))
        }
        var texto2 = respuesta.filter { it.isNotEmpty() }.joinToString("\n\n").trim().ifEmpty { "(sin respuesta)" }
        texto2 = Regex("!\\[[^\\]]*]\\(([^)\\s]+)\\)").replace(texto2) { m -> if (m.groupValues[1].startsWith("/outputs/")) m.value else "" }.trim().ifEmpty { "(sin respuesta)" }
        var mid: Long? = null
        if (guardar) {
            mid = n.memoria.anadirMensaje(sesion, "assistant", texto2, aid,
                jo("memories" to (info.optJSONArray("memories")?.objetos()?.map { it.optLong("id") } ?: emptyList<Long>()), "tools" to registroHs).toString())
            if (usaMemoria) emitir(jo("type" to "graph_update"))
        }
        if (profundidad == 0 && guardar) n.salon.registrarTarea(aid, texto, registroHs)
        emitir(jo("type" to "done", "message_id" to mid, "agent" to aid, "text" to texto2, "session_id" to sesion,
            "voz" to a.optString("voz"), "voz_ritmo" to a.optDouble("voz_ritmo", 0.0)))
        emitir(jo("type" to "state", "state" to "idle"))
        return jo("answer" to texto2, "message_id" to mid, "agent" to aid)
    }

    fun subtarea(destino: String, tarea: String, ctx: Contexto): String {
        val sub: (JSONObject) -> Unit = { e -> if (e.optString("type") in setOf("tool_call", "tool_result", "approval_required", "media", "agent")) ctx.emitir(e.copia().put("sub", destino)) }
        return ejecutar(destino, tarea, ctx.sesion, emptyList(), sub, ctx.profundidad + 1, guardar = false).optString("answer")
    }
}
