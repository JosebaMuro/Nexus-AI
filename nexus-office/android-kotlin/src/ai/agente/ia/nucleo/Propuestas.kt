package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/*
 * Propuestas de herramientas de los agentes (port de nexus/tools/proposals.py) para la app Kotlin.
 *
 * Mismo formato que el escritorio (TOOL = {...} y def run(args, ctx)), asi que una herramienta se comparte por la LAN
 * virtual entre el PC y el movil. En el movil se ejecutan con el Python de Termux, dentro del sandbox de los agentes:
 * propone el agente, revisa y aprueba el administrador, y desde entonces el agente la usa como cualquier otra.
 */

class Propuestas(private val n: Nucleo) {
    private val log = Log("propuestas")
    private val raiz get() = File(n.plataforma.datos, "proposals").apply { mkdirs() }
    /** Las aprobadas viven dentro de Termux para poder ejecutarlas alli. */
    private val comunidad get() = File(n.termux.home, ".agente/herramientas").apply { mkdirs() }

    companion object {
        val IMPORTS = mapOf("subprocess" to "high", "os" to "medium", "shutil" to "high", "socket" to "medium", "ctypes" to "high",
            "multiprocessing" to "high", "winreg" to "high", "importlib" to "high", "pickle" to "medium", "requests" to "medium", "httpx" to "medium",
            "urllib" to "medium", "sys" to "medium", "pathlib" to "medium", "threading" to "medium", "signal" to "high", "marshal" to "high", "builtins" to "high")
        val LLAMADAS = mapOf("eval" to "high", "exec" to "high", "compile" to "high", "__import__" to "high", "open" to "medium", "globals" to "high",
            "locals" to "medium", "getattr" to "medium", "setattr" to "high", "delattr" to "high", "system" to "high", "popen" to "high",
            "remove" to "high", "rmtree" to "high", "unlink" to "high", "kill" to "high")
        val RIESGOS = listOf("low", "medium", "high")
        private val NOMBRE = Regex("^[a-z][a-z0-9_]{2,40}$")

        /** Analisis estatico ligero (el escritorio usa el AST de Python; aqui basta con patrones). */
        fun analizar(codigo: String, nombre: String = ""): JSONObject {
            val errores = ArrayList<String>(); val avisos = ArrayList<String>()
            val sinComentarios = codigo.lines().joinToString("\n") { it.substringBefore("#") }
            val imports = (Regex("(?m)^\\s*import\\s+([\\w.]+(?:\\s*,\\s*[\\w.]+)*)").findAll(sinComentarios).flatMap { m -> m.groupValues[1].split(",").map { it.trim().substringBefore(".") } } +
                Regex("(?m)^\\s*from\\s+([\\w.]+)\\s+import").findAll(sinComentarios).map { it.groupValues[1].substringBefore(".") }).toSortedSet()
            val llamadas = Regex("\\b(\\w+)\\s*\\(").findAll(sinComentarios).map { it.groupValues[1] }.filter { it in LLAMADAS }.toSortedSet()
            if (!Regex("(?m)^TOOL\\s*=\\s*\\{").containsMatchIn(codigo)) errores.add("Falta TOOL = {...} con name/description/parameters")
            if (!Regex("(?m)^def\\s+run\\s*\\(\\s*\\w+").containsMatchIn(codigo)) errores.add("Falta la funcion run(args, ctx)")
            val nombreManif = Regex("[\"']name[\"']\\s*:\\s*[\"']([^\"']+)[\"']").find(codigo)?.groupValues?.get(1)
            if (nombre.isNotEmpty() && nombreManif != null && nombreManif != nombre) avisos.add("el nombre del manifiesto ($nombreManif) no coincide con '$nombre'")
            if (Regex("\\.__(?!name__|doc__)\\w+__").containsMatchIn(sinComentarios)) avisos.add("acceso a atributos internos")
            val riesgos = imports.mapNotNull { IMPORTS[it] } + llamadas.mapNotNull { LLAMADAS[it] }
            imports.filter { it in IMPORTS }.forEach { avisos.add("importa '$it' (riesgo ${IMPORTS[it]})") }
            llamadas.forEach { avisos.add("llama a '$it' (riesgo ${LLAMADAS[it]})") }
            return jo("ok" to errores.isEmpty(), "errors" to JSONArray(errores), "warnings" to JSONArray(avisos), "imports" to JSONArray(imports.toList()),
                "calls" to JSONArray(llamadas.toList()), "suggested_risk" to (listOf("low") + riesgos).maxByOrNull { RIESGOS.indexOf(it) })
        }
    }

    private fun dir(id: String) = File(raiz, id)
    private fun guardar(p: JSONObject): JSONObject {
        val d = dir(p.getString("id")).apply { mkdirs() }
        File(d, "tool.py").writeText(p.getString("code"))
        escribirAtomico(File(d, "proposal.json"), JSONObject(p.toString()).apply { remove("code") }.toString(1))
        return p
    }

    fun crear(nombre0: String, descripcion: String, codigo0: String, parametros: JSONObject? = null, riesgo: String = "medium", motivo: String = "", autor: String = ""): JSONObject {
        val nombre = nombre0.lowercase().trim().replace(Regex("[^a-z0-9_]"), "_").take(40)
        if (!NOMBRE.matches(nombre)) throw IllegalArgumentException("nombre invalido (minusculas, numeros y _; 3-40 caracteres)")
        var codigo = codigo0
        if ("TOOL" !in codigo) {
            val manif = jo("name" to nombre, "description" to descripcion, "parameters" to (parametros ?: jo("type" to "object", "properties" to JSONObject())),
                "risk" to (if (riesgo in RIESGOS) riesgo else "medium"), "permissions" to JSONArray(), "version" to "1.0", "author" to autor)
            // JSON es casi Python: true/false/null se pasan a True/False/None
            val py = manif.toString(4).replace(Regex(":\\s*true\\b"), ": True").replace(Regex(":\\s*false\\b"), ": False").replace(Regex(":\\s*null\\b"), ": None")
            codigo = "TOOL = $py\n\n\n$codigo"
        }
        val a = analizar(codigo, nombre)
        if (n.supervisor.herramientas[nombre]?.fuente == "builtin") { a.getJSONArray("errors").put("ya existe una herramienta integrada con ese nombre"); a.put("ok", false) }
        val p = jo("id" to SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT).format(Date()) + "-" + UUID.randomUUID().toString().take(4), "name" to nombre,
            "description" to descripcion, "declared_risk" to riesgo, "rationale" to motivo, "author" to autor, "created" to ahora(), "status" to "pendiente",
            "analysis" to a, "code" to codigo, "review" to "")
        log.info("Nueva propuesta de herramienta '$nombre' por $autor (riesgo sugerido ${a.optString("suggested_risk")})")
        return guardar(p)
    }

    fun obtener(id: String): JSONObject? {
        val d = dir(id)
        if (".." in id || !File(d, "proposal.json").isFile) return null
        return try { JSONObject(File(d, "proposal.json").readText()).put("code", File(d, "tool.py").readText()) } catch (_: Exception) { null }
    }

    fun lista(estado: String? = null): List<JSONObject> = (raiz.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name } ?: emptyList())
        .mapNotNull { obtener(it.name) }.filter { estado.isNullOrEmpty() || it.optString("status") == estado }

    fun actualizarCodigo(id: String, codigo: String): JSONObject {
        val p = obtener(id) ?: falla(404, "propuesta desconocida")
        return guardar(p.put("code", codigo).put("analysis", analizar(codigo, p.optString("name"))))
    }

    // ------------------------------------------------------------ ejecucion en Termux
    private fun envoltorio(): File = File(comunidad, "_ejecutar.py").also { f ->
        val txt = """
            |import json, runpy, sys
            |m = runpy.run_path(sys.argv[1])
            |args = json.loads(sys.stdin.read() or "{}")
            |class Ctx:
            |    agent = sys.argv[2] if len(sys.argv) > 2 else "agente"
            |    session_id = ""
            |    remote = False
            |r = m["run"](args, Ctx())
            |sys.stdout.write("\n\u0000RESULTADO" + json.dumps(r, ensure_ascii=False, default=str))
            |""".trimMargin()
        if (!f.isFile || f.readText() != txt) f.writeText(txt)
    }

    /** Ejecuta run(args, ctx) de un fichero de herramienta con el Python de Termux. */
    fun ejecutarFichero(f: File, args: JSONObject, agente: String, esperaS: Long = 120): Any? {
        n.termux.asegurar()
        val e = envoltorio()
        val p = n.termux.iniciar("python3 ${citar(n.termux.rutaOrden(e))} ${citar(n.termux.rutaOrden(f))} ${citar(agente)}")
        p.outputStream.use { it.write(args.toString().toByteArray()) }
        val salida = StringBuilder()
        val lector = Thread({ try { salida.append(String(p.inputStream.readBytes(), Charsets.UTF_8)) } catch (_: Exception) {} }).apply { isDaemon = true; start() }
        if (!p.waitFor(esperaS, TimeUnit.SECONDS)) { p.destroyForcibly(); return jo("error" to "tiempo agotado (${esperaS}s)") }
        lector.join(2000)
        val t = salida.toString()
        val i = t.lastIndexOf("\u0000RESULTADO")
        if (i < 0) return jo("error" to (t.takeLast(2000).trim().ifEmpty { "la herramienta no devolvió nada (¿falta python en Termux? instálalo con pkg install python)" }))
        val v = try { org.json.JSONTokener(t.substring(i + 10)).nextValue() } catch (_: Exception) { t.substring(i + 10) }
        return v
    }

    private fun citar(s: String) = "'" + s.replace("'", "'\\''") + "'"

    fun probar(id: String, args: JSONObject): JSONObject {
        val p = obtener(id) ?: falla(404, "propuesta desconocida")
        if (!p.getJSONObject("analysis").optBoolean("ok")) return jo("error" to "la propuesta tiene errores: " + p.getJSONObject("analysis").getJSONArray("errors").textos().joinToString("; "))
        return jo("result" to ejecutarFichero(File(dir(id), "tool.py"), args, "prueba", 20))
    }

    /** Manifiesto TOOL de un fichero, leido con el Python de Termux (lo mismo que hace el escritorio). */
    private fun manifiesto(f: File): JSONObject {
        val r = n.termux.ejecutar("python3 -c ${citar("import json,runpy,sys; print('\\x00M' + json.dumps(runpy.run_path(sys.argv[1])['TOOL'], default=str))")} ${citar(n.termux.rutaOrden(f))}", esperaS = 30.0)
        val s = r.optString("salida").ifEmpty { r.optString("output") }
        val i = s.lastIndexOf("\u0000M")
        if (i < 0) throw IllegalArgumentException("No se pudo leer TOOL: ${s.takeLast(300)}")
        return JSONObject(s.substring(i + 2).trim())
    }

    fun aprobar(id: String, nota0: String = ""): JSONObject {
        val p = obtener(id) ?: falla(400, "propuesta desconocida: $id")
        val a = analizar(p.getString("code"), p.getString("name"))
        if (!a.optBoolean("ok")) throw IllegalArgumentException("No se puede aprobar: " + a.getJSONArray("errors").textos().joinToString("; "))
        var nota = nota0
        val f = File(comunidad, "${p.getString("name")}.py")
        var codigo = p.getString("code")
        val sugerido = a.getString("suggested_risk")
        val declarado = Regex("[\"']risk[\"']\\s*:\\s*[\"'](\\w+)[\"']").find(codigo)?.groupValues?.get(1) ?: "high"
        if (RIESGOS.indexOf(declarado) < RIESGOS.indexOf(sugerido)) {
            nota = "$nota | riesgo elevado a $sugerido por el analisis".trim(' ', '|')
            codigo = Regex("([\"']risk[\"']\\s*:\\s*)[\"']\\w+[\"']").replaceFirst(codigo, "$1\"$sugerido\"")
        }
        f.writeText(codigo)
        try { cargar(f) } catch (e: Exception) { f.delete(); throw IllegalArgumentException("No se pudo instalar: ${e.message}") }
        p.put("code", codigo).put("status", "aprobada").put("review", nota).put("reviewer", "admin").put("reviewed", ahora())
        guardar(p)
        log.info("Propuesta $id aprobada e instalada como herramienta '${p.getString("name")}'")
        return p
    }

    fun rechazar(id: String, motivo: String): JSONObject {
        val p = obtener(id) ?: falla(404, "propuesta desconocida")
        p.put("status", "rechazada").put("review", motivo).put("reviewer", "admin").put("reviewed", ahora())
        guardar(p)
        try { n.memoria.recordar("La herramienta propuesta '${p.optString("name")}' fue rechazada: $motivo", "lesson", 0.8, "revision-herramientas", p.optString("author").removePrefix("agente:")) } catch (_: Exception) {}
        return p
    }

    fun desinstalar(nombre: String): Boolean {
        val f = File(comunidad, "$nombre.py")
        if (".." in nombre || !f.isFile) return false
        f.delete(); n.supervisor.herramientas.remove(nombre); return true
    }

    /** Registra una herramienta de la comunidad: corre en Termux (sandbox), asi que no pide permiso. */
    private fun cargar(f: File) {
        val m = manifiesto(f)
        val nombre = m.optString("name").ifEmpty { f.nameWithoutExtension }
        val h = Herramienta(nombre, m.optString("description"), m.optJSONObject("parameters") ?: jo("type" to "object", "properties" to JSONObject()),
            m.optString("risk", "medium"), Ambito.TERMUX, m.optJSONArray("permissions")?.textos() ?: emptyList()) { a, c -> ejecutarFichero(f, a, c.agente) }
        h.fuente = "community"; h.autor = m.optString("author", "comunidad")
        h.activa = nombre !in n.config.lista("tools.disabled").textos()
        n.supervisor.registrar(h)
    }

    /** Al arrancar: las herramientas aprobadas (si Termux ya esta instalado; si no, al instalarlo). */
    fun cargarTodas() {
        if (!n.termux.instalado()) return
        for (f in comunidad.listFiles()?.filter { it.name.endsWith(".py") && !it.name.startsWith("_") } ?: emptyList())
            try { cargar(f) } catch (e: Exception) { log.aviso("Herramienta ${f.name}: ${e.message}") }
    }

    fun herramientas(s: Supervisor) {
        s.registrar(Herramienta("propose_tool", "Propone una NUEVA herramienta para el repositorio. 'code' debe definir TOOL = {...} y def run(args, ctx) " +
            "(Python; en el movil se ejecuta en Termux). Queda pendiente de revision humana.",
            props("name" to tipo("string"), "description" to tipo("string"), "code" to tipo("string"), "parameters" to tipo("object"),
                "risk" to jo("type" to "string", "enum" to JSONArray(RIESGOS)), "rationale" to tipo("string"), req = listOf("name", "description", "code")),
            "low", Ambito.INTERNO, listOf("agents")) { a, c ->
            if (!n.config.bool("tools.allow_agent_proposals", true)) jo("error" to "las propuestas de herramientas estan desactivadas")
            else {
                val p = crear(a.getString("name"), a.getString("description"), a.getString("code"), a.optJSONObject("parameters"), a.optString("risk", "medium"),
                    a.optString("rationale"), "agente:${c.agente}")
                jo("proposal_id" to p.getString("id"), "status" to p.getString("status"), "analysis" to p.getJSONObject("analysis"),
                    "note" to "La herramienta quedara disponible cuando un administrador la apruebe.")
            }
        })
    }

    fun registrar(s: ServidorHttp) {
        fun admin(p: Peticion) { if (!p.admin) falla(403, "Requiere modo administrador") }
        s.get("/api/proposals") { p -> JSONArray(lista(p.q("status")).map { if (p.admin) it else JSONObject(it.toString()).apply { remove("code") } }) }
        s.post("/api/proposals") { p ->
            admin(p); val b = p.json()
            if (!b.has("name") || !b.has("code")) falla(400, "faltan name y code")
            crear(b.getString("name"), b.optString("description"), b.getString("code"), null, b.optString("risk", "medium"), b.optString("rationale"), "admin")
        }
        s.put("/api/proposals/{pid}") { p -> admin(p); actualizarCodigo(p.p("pid"), p.texto("code")) }
        s.post("/api/proposals/{pid}/test") { p -> admin(p); probar(p.p("pid"), p.json().optJSONObject("args") ?: JSONObject()) }
        s.post("/api/proposals/{pid}/approve") { p -> admin(p); aprobar(p.p("pid"), p.texto("note")) }
        s.post("/api/proposals/{pid}/reject") { p -> admin(p); rechazar(p.p("pid"), p.texto("reason")) }
        s.delete("/api/tools/community/{name}") { p -> admin(p); jo("ok" to desinstalar(p.p("name"))) }
    }
}
