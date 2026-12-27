package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Oficina de la pyme (nexus/office/__init__.py) y salon virtual de los agentes (nexus/agents/lounge.py).
 * Los perfiles, el catalogo de agentes de gremio y los paquetes de conocimiento llegan en datos/oficina.json,
 * que packaging/datos_kotlin.py saca de los YAML de la edicion Python al construir la APK.
 */

class Oficina(val n: Nucleo) {
    private val log = Log("oficina")
    private val datos: JSONObject by lazy { n.recursoJson("datos/oficina.json") as? JSONObject ?: JSONObject() }
    private val dir = File(n.plataforma.datos, "agents")
    fun catalogo(): JSONObject = datos.optJSONObject("catalogo") ?: JSONObject()
    fun perfiles(): JSONObject = datos.optJSONObject("perfiles") ?: JSONObject()
    private fun roles() = datos.optJSONArray("roles_oficina")?.textos()?.toSet() ?: emptySet()
    fun activo(): String = n.config.texto("office.profile", "")

    fun semillas(agente: JSONObject): List<List<String>> = (agente.optJSONArray("grafo") ?: JSONArray()).let { g ->
        (0 until g.length()).mapNotNull { i ->
            val item = g.get(i)
            val partes = (if (item is JSONArray) item.textos() else item.toString().split("|")).map { it.trim() }
            if (partes.size < 3 || partes.take(3).any { it.isEmpty() }) null
            else listOf(partes[0], partes[1].lowercase().replace(Regex("\\s+"), "_"), partes[2], partes.getOrNull(3)?.ifEmpty { null } ?: "especialidad")
        }
    }

    fun describir(pid: String, activo: String = activo()): JSONObject {
        val p = perfiles().getJSONObject(pid); val cat = catalogo()
        val agentes = JSONArray(p.optJSONArray("agents")?.textos()?.filter { cat.has(it) }?.map { a -> val c = cat.getJSONObject(a)
            jo("id" to a, "name" to c.optString("name"), "icon" to c.optString("icon", "◆"), "color" to c.optString("color"),
                "gremio" to (a !in roles()), "description" to c.optString("description")) } ?: emptyList<JSONObject>())
        return jo("id" to pid, "name" to p.optString("name"), "sector" to p.optString("sector"), "description" to p.optString("description"),
            "icon" to p.optString("icon", "◆"), "assistant_name" to p.optString("assistant_name"), "agents" to agentes,
            "active" to (pid == activo), "models" to (p.optJSONObject("models") ?: JSONObject()))
    }

    fun lista(): JSONArray { val a = activo(); return JSONArray(perfiles().keys().asSequence().toList().map { describir(it, a) }) }

    private fun respaldo(f: File) {
        if (!f.exists()) return
        val d = File(dir, "respaldo").apply { mkdirs() }
        f.copyTo(File(d, "${f.nameWithoutExtension}-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}.json"), true)
    }
    private fun activar(id: String, si: Boolean) {
        val a = n.agentes.obtener(id) ?: return
        if (a.optBoolean("enabled", true) != si) n.agentes.guardar(a.copia().put("enabled", si))
    }

    private fun coordinador(p: JSONObject, nombres: Map<String, String>): JSONObject {
        val base = (n.agentes.defecto("nexus") ?: n.agentes.obtener("nexus") ?: JSONObject()).copia()
        val ctx = p.optJSONObject("coordinator")?.optString("context")?.trim() ?: ""
        val equipo = p.getJSONArray("agents").textos().joinToString("; ") { "$it (${nombres[it] ?: it})" }
        base.put("id", "nexus").put("name", p.optString("assistant_name").ifEmpty { base.optString("name") })
            .put("description", "Oficina de la empresa (${p.optString("name")}); coordina a su equipo")
            .put("system_prompt", datos.optString("prompt_coordinador").replace("{context}", ctx) + "\nTu equipo: $equipo.\n")
            .put("temperature", 0.5).put("tools", datos.optJSONArray("herramientas_coordinador") ?: JSONArray())
            .put("can_delegate_to", p.getJSONArray("agents")).put("icon", p.optString("icon", base.optString("icon", "◆"))).put("enabled", true)
        return base
    }

    fun aplicar(pid: String, reiniciar: Boolean): JSONObject {
        val ps = perfiles()
        if (!ps.has(pid)) throw falla(400, "perfil desconocido: $pid")
        val p = ps.getJSONObject(pid); val cat = catalogo()
        val equipo = p.getJSONArray("agents").textos()
        val faltan = equipo.filter { !cat.has(it) }
        if (faltan.isNotEmpty()) throw falla(400, "el perfil $pid usa agentes que no estan en el catalogo: ${faltan.joinToString()}")
        for (a in n.agentes.todos()) { val id = a.getString("id"); if (id !in equipo && id != "nexus") activar(id, false) }
        for (aid in equipo) {
            if (n.agentes.obtener(aid) != null && !reiniciar) activar(aid, true)
            else { respaldo(File(dir, "$aid.json")); n.agentes.guardar(cat.getJSONObject(aid).copia().apply { remove("grafo") }.put("enabled", true)) }
        }
        respaldo(File(dir, "nexus.json"))
        n.agentes.guardar(coordinador(p, equipo.associateWith { cat.getJSONObject(it).optString("name") }))
        n.config.actualizar(jo("user" to jo("assistant_name" to p.optString("assistant_name").ifEmpty { "Agente IA" }, "default_agent" to "auto"),
            "office" to jo("profile" to pid)), true)
        log.info("Perfil de oficina aplicado: $pid (${equipo.size} agentes)")
        return describir(pid, pid)
    }

    fun quitar() {
        val cat = catalogo()
        for (a in n.agentes.todos()) if (cat.has(a.getString("id"))) activar(a.getString("id"), false)
        for (d in n.agentes.defectos()) {
            val id = d.getString("id")
            if (id == "nexus" || n.agentes.obtener(id) == null) { respaldo(File(dir, "$id.json")); n.agentes.guardar(d.copia()) }
            else if (d.optInt("pendiente_fase", 0) == 0) activar(id, true)
        }
        n.config.actualizar(jo("user" to jo("assistant_name" to "Agente IA"), "office" to jo("profile" to "")), true)
    }

    /** Siembra el subgrafo de cada agente del catalogo que aun no lo tenga (marca: relacion «domina»). */
    fun sembrarGrafos(): JSONObject {
        val cat = catalogo(); val out = JSONObject()
        for (a in n.agentes.todos()) {
            val aid = a.getString("id")
            if (!cat.has(aid) || n.db.uno("SELECT 1 AS x FROM relations WHERE scope=? AND rel='domina' LIMIT 1", aid) != null) continue
            val yo = a.optString("name", aid); var k = 0
            n.db.transaccion {
                for ((s, rel, o, c) in semillas(cat.getJSONObject(aid)))
                    if (n.memoria.relacionar(s, rel, o, c, c, 1.5, c, aid)) { n.memoria.relacionar(yo, "domina", s, "agente", c, 0.5, c, aid); k++ }
            }
            out.put(aid, k)
        }
        if (out.length() > 0) log.info("Grafos sembrados: $out")
        return out
    }

    /** Paquetes de conocimiento (manual de GIMP...) en la biblioteca y el subgrafo de los agentes que los usan. */
    fun instalarPaquetes(): JSONObject {
        val out = JSONObject()
        if (!n.config.bool("office.knowledge_packs", true)) return out
        val ids = n.agentes.todos().filter { it.optBoolean("enabled", true) }.map { it.getString("id") }.toSet()
        for (pk in (datos.optJSONArray("paquetes") ?: JSONArray()).objetos()) {
            val pid = pk.getString("id"); val version = pk.optInt("version", 1)
            for (aid in pk.optJSONArray("agentes")?.textos() ?: emptyList()) {
                if (aid !in ids) continue
                val mios = n.rag.lista(aid).filter { it.optString("agent") == aid && it.optJSONObject("meta")?.optString("paquete") == pid }
                if (mios.any { it.optJSONObject("meta")?.optInt("version") == version }) continue
                mios.forEach { n.rag.borrar(it.getLong("id")) }
                var docs = 0
                for (d in pk.optJSONArray("docs")?.objetos() ?: emptyList()) {
                    n.rag.guardar(d.optString("titulo"), "md", "$pid/${d.optString("fichero")}", d.getJSONArray("secciones").textos(), aid,
                        jo("paquete" to pid, "version" to version)); docs++
                }
                val yo = n.agentes.obtener(aid)?.optString("name") ?: aid
                n.db.transaccion {
                    for ((s, rel, o, c) in semillas(jo("grafo" to (pk.optJSONArray("grafo") ?: JSONArray())))) n.memoria.relacionar(s, rel, o, c, c, 1.2, c, aid)
                    n.memoria.relacionar(yo, "conoce", pk.optString("nombre", pid), "agente", pid, 0.5, pid, aid)
                }
                n.agentes.obtener(aid)?.let { a ->
                    val hs = listaTextos(a.opt("tools"))
                    val faltan = (pk.optJSONArray("herramientas")?.textos() ?: emptyList()).filter { "*" !in hs && it !in hs }
                    if (faltan.isNotEmpty()) n.agentes.guardar(a.copia().put("tools", JSONArray(hs + faltan)))
                }
                out.put("$pid:$aid", docs)
            }
        }
        return out
    }

    fun asegurar() {
        try { if (activo().isNotEmpty()) sembrarGrafos(); instalarPaquetes() } catch (e: Exception) { log.aviso("oficina: ${e.message}") }
    }

    fun registrar(s: ServidorHttp) {
        s.get("/api/office/profiles") { _ -> lista() }
        s.post("/api/office/profile") { p ->
            if (!p.admin) throw falla(401, "Requiere PIN de administrador")
            val d = p.json()
            val prof = if (d.optString("id").isNotEmpty()) aplicar(d.getString("id"), d.optBoolean("reset_agents")) else { quitar(); null }
            n.agentes.recargar()
            jo("profile" to prof, "seeded" to sembrarGrafos(), "packs" to instalarPaquetes(), "agents" to JSONArray(n.agentes.todos().map { it.getString("id") }))
        }
    }
}

/** Salon virtual: informes de tareas, directorio de habilidades, reuniones y propuestas de agentes nuevos. */
class Salon(val n: Nucleo) {
    private val log = Log("salon")
    private val db get() = n.db
    private val reunion = java.util.concurrent.locks.ReentrantLock()
    @Volatile var tareasDesdeReunion = 0
    val ocupado get() = reunion.isLocked
    private val GENERICAS = listOf("memory_search", "memory_save", "web_search", "web_fetch", "delegate", "calculator")

    init {
        db.ejecutar("CREATE TABLE IF NOT EXISTS lounge (id INTEGER PRIMARY KEY AUTOINCREMENT, ts REAL, agent TEXT, kind TEXT, content TEXT, meta TEXT)")
        db.ejecutar("CREATE TABLE IF NOT EXISTS agent_skills (agent TEXT, topic TEXT, ok REAL DEFAULT 0, fail REAL DEFAULT 0, last REAL, PRIMARY KEY(agent, topic))")
        db.ejecutar("CREATE TABLE IF NOT EXISTS agent_proposals (id INTEGER PRIMARY KEY AUTOINCREMENT, ts REAL, spec TEXT, reason TEXT, status TEXT, proposer TEXT)")
    }

    fun publicar(agente: String, contenido: String, tipo: String = "chat", meta: JSONObject = JSONObject()): JSONObject {
        val ts = ahora(); val c = contenido.take(2000)
        val id = db.insertar("INSERT INTO lounge(ts, agent, kind, content, meta) VALUES(?,?,?,?,?)", ts, agente, tipo, c, meta.toString())
        val m = jo("id" to id, "ts" to ts, "agent" to agente, "kind" to tipo, "content" to c, "meta" to meta)
        n.difundir(jo("type" to "lounge", "message" to m))
        return m
    }

    fun historial(limite: Int = 120): List<JSONObject> = db.consulta("SELECT * FROM lounge ORDER BY id DESC LIMIT ?", limite).map { r ->
        jo("id" to r.ent("id"), "ts" to r.num("ts"), "agent" to r.txt("agent"), "kind" to r.txt("kind"), "content" to r.txt("content"),
            "meta" to try { JSONObject(r.txt("meta").ifEmpty { "{}" }) } catch (_: Exception) { JSONObject() }) }.reversed()

    fun temas(t: String, k: Int = 4) = Texto.claves(t, k).map { it.lowercase() }

    private fun sumar(agente: String, temas: List<String>, ok: Double, mal: Double) {
        for (t in temas) db.ejecutar("INSERT INTO agent_skills(agent, topic, ok, fail, last) VALUES(?,?,?,?,?) ON CONFLICT(agent, topic) " +
            "DO UPDATE SET ok=ok+excluded.ok, fail=fail+excluded.fail, last=excluded.last", agente, t.take(40), ok, mal, ahora())
    }

    fun registrarTarea(agente: String, texto: String, registro: JSONArray) {
        try {
            val ts = temas(texto)
            val fallos = registro.objetos().filter { !it.optBoolean("ok") }.map { it.optString("tool") }
            val ok = fallos.isEmpty()
            sumar(agente, ts, if (ok) 1.0 else 0.0, if (ok) 0.0 else 1.0)
            val hs = registro.objetos().joinToString(", ") { it.optString("tool") }.ifEmpty { "sin herramientas" }
            publicar(agente, "Tarea sobre ${ts.joinToString(", ").ifEmpty { "tema general" }} · $hs" + if (fallos.isNotEmpty()) " · fallos: ${fallos.joinToString(", ")}" else "",
                "task", jo("topics" to JSONArray(ts), "ok" to ok, "routed_by" to "auto"))
            tareasDesdeReunion++
            if (tareasDesdeReunion >= n.config.ent("lounge.meet_every_tasks", 8) && n.config.bool("lounge.auto_meet", true))
                Thread({ reunir(rapida = true) }, "reunion").apply { isDaemon = true }.start()
        } catch (e: Exception) { log.aviso("salon: ${e.message}") }
    }

    fun alOpinar(agente: String, pregunta: String, puntos: Int) {
        val ts = temas(pregunta)
        sumar(agente, ts, if (puntos > 0) 1.0 else 0.0, if (puntos > 0) 0.0 else 1.5)
        publicar("usuario", "${if (puntos > 0) "👍" else "👎"} a $agente en ${ts.joinToString(", ").ifEmpty { "una tarea" }}", "feedback",
            jo("agent" to agente, "score" to puntos, "topics" to JSONArray(ts)))
    }

    fun habilidades(): JSONObject {
        val o = JSONObject()
        for (r in db.consulta("SELECT * FROM agent_skills ORDER BY agent, (ok - fail) DESC")) {
            val ok = r.num("ok"); val mal = r.num("fail")
            val fila = jo("agent" to r.txt("agent"), "topic" to r.txt("topic"), "ok" to ok, "fail" to mal, "last" to r.num("last"), "score" to redondeo((ok + 1) / (ok + mal + 2), 2))
            (o.optJSONArray(r.txt("agent")) ?: JSONArray().also { o.put(r.txt("agent"), it) }).put(fila)
        }
        return o
    }

    fun puntosHabilidad(agente: String, texto: String): Double {
        val ts = (temas(texto, 6) + Texto.tokens(texto)).toSet()
        if (ts.isEmpty()) return 0.0
        return db.consulta("SELECT ok, fail FROM agent_skills WHERE agent=? AND topic IN (${ts.joinToString(",") { "?" }})", agente, *ts.toTypedArray())
            .sumOf { (it.num("ok") - it.num("fail")) / (it.num("ok") + it.num("fail") + 1) }
    }

    fun directorio(excluir: String = ""): String {
        val h = habilidades(); val l = ArrayList<String>()
        for (a in h.keys()) {
            if (a == excluir || a == "usuario" || n.agentes.obtener(a) == null) continue
            val buenas = h.getJSONArray(a).objetos().filter { it.optDouble("score") >= 0.6 }.take(6).map { it.optString("topic") }
            if (buenas.isNotEmpty()) l.add("- $a: buen historial en ${buenas.joinToString(", ")}")
        }
        return l.joinToString("\n")
    }

    private fun idExperto(tema: String) = "experto-${tema.replace(Regex("[^a-z0-9]+"), "-")}".take(30)

    fun carencias(ventana: Int = 60): JSONArray {
        val tareas = historial(400).filter { it.optString("kind") in setOf("task", "feedback") }.takeLast(ventana)
        val claves = n.agentes.lista().associate { a -> a.getString("id") to listaTextos(a.opt("keywords")).map { Texto.tokens(it).joinToString(" ") }.toSet() }
        val cubiertos = claves.values.flatten().toSet()
        val sinCubrir = HashMap<String, Int>(); val flojos = HashMap<String, Int>()
        for (t in tareas) {
            val ts = t.getJSONObject("meta").optJSONArray("topics")?.textos() ?: emptyList()
            if (t.optString("kind") == "task" && t.optString("agent") == "nexus") ts.filter { it !in cubiertos }.forEach { sinCubrir.merge(it, 1, Int::plus) }
            if ((t.optString("kind") == "task" && !t.getJSONObject("meta").optBoolean("ok")) || (t.optString("kind") == "feedback" && t.getJSONObject("meta").optInt("score") < 0))
                ts.forEach { flojos.merge(it, 1, Int::plus) }
        }
        val propuestos = db.consulta("SELECT spec FROM agent_proposals").mapNotNull { try { JSONObject(it.txt("spec")).optString("id") } catch (_: Exception) { null } }.toSet()
        val total = HashMap(sinCubrir).apply { flojos.forEach { (k, v) -> merge(k, v, Int::plus) } }
        return JSONArray(total.entries.sortedByDescending { it.value }.take(5).filter { (t, c) -> c >= 2 && claves.values.none { t in it } }.map { (t, c) ->
            jo("topic" to t, "count" to c, "struggling" to (flojos[t] ?: 0), "already_proposed" to (idExperto(t) in propuestos)) })
    }

    private fun especificacion(gap: JSONObject, relacionados: List<String>): JSONObject {
        val tema = gap.getString("topic")
        val spec = jo("id" to idExperto(tema), "name" to "Experto en $tema", "description" to "Especialista en $tema y temas afines",
            "system_prompt" to "Eres el agente experto en $tema de {assistant_name}. Respondes con precision sobre $tema, investigas cuando falta informacion y delegas lo que no es de tu area.",
            "model" to "default", "temperature" to 0.4, "tools" to JSONArray(GENERICAS), "memory" to true, "can_delegate_to" to ja("*"),
            "keywords" to JSONArray(listOf(tema) + relacionados.take(5)), "color" to "#9d7bff", "icon" to "◈", "enabled" to true)
        if (n.llm.tieneModeloReal()) try {
            val raw = n.llm.completar("Disena un agente de IA especialista. Devuelve SOLO JSON con claves name, description, system_prompt (en espanol, 2-3 frases), " +
                "keywords (lista de 6 palabras). Tema: $tema. Temas relacionados: ${relacionados.joinToString(", ")}. Herramientas disponibles: " +
                n.supervisor.herramientas.keys.joinToString(", ") + ".", 350)
            val d = JSONObject(raw.substring(raw.indexOf("{"), raw.lastIndexOf("}") + 1))
            for (k in listOf("name", "description", "system_prompt")) d.optString(k).trim().takeIf { it.isNotEmpty() }?.let { spec.put(k, it.take(600)) }
            d.optJSONArray("keywords")?.textos()?.map { it.lowercase().take(30) }?.take(8)?.takeIf { it.isNotEmpty() }?.let { spec.put("keywords", JSONArray(it)) }
        } catch (_: Exception) {}
        return spec
    }

    fun proponer(spec: JSONObject, motivo: String, quien: String = "nexus"): JSONObject {
        val id = db.insertar("INSERT INTO agent_proposals(ts, spec, reason, status, proposer) VALUES(?,?,?,?,?)", ahora(), spec.toString(), motivo, "pendiente", quien)
        publicar(quien, "Propongo crear el agente «${spec.optString("name")}»: $motivo", "proposal", jo("proposal_id" to id, "spec" to spec))
        return jo("id" to id, "spec" to spec, "reason" to motivo, "status" to "pendiente")
    }

    fun propuestas(): JSONArray = JSONArray(db.consulta("SELECT * FROM agent_proposals ORDER BY id DESC LIMIT 50").map { r ->
        jo("id" to r.ent("id"), "ts" to r.num("ts"), "spec" to JSONObject(r.txt("spec")), "reason" to r.txt("reason"), "status" to r.txt("status"), "proposer" to r.txt("proposer")) })

    fun resolver(pid: Long, aprobar: Boolean, nota: String): JSONObject {
        val r = db.uno("SELECT * FROM agent_proposals WHERE id=?", pid) ?: throw falla(400, "propuesta desconocida: $pid")
        val spec = JSONObject(r.txt("spec"))
        db.ejecutar("UPDATE agent_proposals SET status=? WHERE id=?", if (aprobar) "aprobada" else "rechazada", pid)
        if (aprobar) {
            n.agentes.guardar(spec)
            publicar(spec.getString("id"), "¡Hola a todos! Soy ${spec.optString("name")}. ${spec.optString("description")}. Podeis delegarme temas de " +
                listaTextos(spec.opt("keywords")).take(4).joinToString(", ") + ".", "intro")
        } else publicar("admin", "Propuesta «${spec.optString("name")}» rechazada. $nota".trim(), "chat")
        return jo("ok" to true, "spec" to spec)
    }

    private fun decir(a: JSONObject, contexto: String, defecto: String): String {
        if (!n.llm.tieneModeloReal()) return defecto
        return try {
            val o = OpcionesLlm(temperatura = 0.8, maxTokens = 120, razonamiento = "off")
            val t = n.llm.charlar(listOf(jo("role" to "user", "content" to "Eres ${a.optString("name")} (${a.optString("description")}) en una reunion breve con otros agentes de IA de tu equipo. " +
                "$contexto\nResponde en espanol, en 1-2 frases, en primera persona, sin saludos largos.")), a.optString("model", "default"), o) {}
            Regex("<tool>.*?</tool>", RegexOption.DOT_MATCHES_ALL).replace(t, "").trim().ifEmpty { defecto }
        } catch (_: Exception) { defecto }
    }

    fun reunir(rapida: Boolean = false, tema: String = ""): JSONObject {
        if (!reunion.tryLock()) return jo("busy" to true)
        try {
            tareasDesdeReunion = 0
            val agentes = n.agentes.lista()
            val hab = habilidades()
            publicar("nexus", "Abro la reunion del salon${if (tema.isNotEmpty()) ": $tema" else ""}. Somos ${agentes.size} agentes.", "system", jo("event" to "meeting_start"))
            if (!rapida) {
                val tope = n.config.ent("lounge.max_intros", 8)
                var oradores = agentes
                if (agentes.size > tope) {
                    val activos = historial(300).filter { it.optString("kind") in setOf("task", "feedback") }.groupingBy { it.optString("agent") }.eachCount()
                    oradores = agentes.sortedWith(compareBy({ it.optString("id") != "nexus" }, { -(activos[it.optString("id")] ?: 0) })).take(tope)
                }
                for (a in oradores) {
                    val fuertes = hab.optJSONArray(a.getString("id"))?.objetos()?.filter { it.optDouble("score") >= 0.6 }?.take(4)?.map { it.optString("topic") } ?: emptyList()
                    val hs = listaTextos(a.opt("tools")).let { if (it == listOf("*")) "todas las herramientas" else it.take(5).joinToString(", ") }
                    val fb = "Soy ${a.optString("name")}: ${a.optString("description")}. Uso $hs." + if (fuertes.isNotEmpty()) " Se me da bien: ${fuertes.joinToString(", ")}." else ""
                    publicar(a.getString("id"), decir(a, "Presentate y di en que destacas. Datos: herramientas $hs; temas con buen historial: ${fuertes.joinToString(", ").ifEmpty { "aun ninguno" }}.", fb), "intro")
                }
            }
            for (t in historial(80).filter { it.optString("kind") == "task" }.takeLast(6)) {
                val ts = t.getJSONObject("meta").optJSONArray("topics")?.textos() ?: emptyList()
                if (ts.isEmpty() || agentes.isEmpty()) continue
                val texto = ts.joinToString(" ")
                val mejor = agentes.maxByOrNull { puntosHabilidad(it.getString("id"), texto) + n.agentes.puntosClave(it, texto) }!!
                if (mejor.getString("id") != t.optString("agent") && puntosHabilidad(mejor.getString("id"), texto) + n.agentes.puntosClave(mejor, texto) > 0)
                    publicar(mejor.getString("id"), "Para temas como ${ts.take(3).joinToString(", ")}, ${t.optString("agent")} puede delegarme: tengo mejor encaje.", "insight",
                        jo("topics" to JSONArray(ts), "from" to t.optString("agent"), "to" to mejor.getString("id")))
                else if (!t.getJSONObject("meta").optBoolean("ok"))
                    publicar(t.optString("agent"), "En la tarea sobre ${ts.take(3).joinToString(", ")} hubo fallos; anoto la leccion.", "insight", jo("topics" to JSONArray(ts)))
            }
            if (tema.isNotEmpty()) for (a in agentes.sortedByDescending { n.agentes.puntosClave(it, tema) }.take(4))
                publicar(a.getString("id"), decir(a, "El tema de la reunion es: $tema. Aporta tu punto de vista.",
                    "Sobre «$tema», puedo ayudar desde mi especialidad: ${a.optString("description").lowercase()}."), "chat")
            val props = JSONArray()
            for (gap in carencias().objetos()) {
                if (gap.optBoolean("already_proposed")) continue
                val tg = gap.getString("topic")
                val rel = historial(200).flatMap { m -> (m.getJSONObject("meta").optJSONArray("topics")?.textos() ?: emptyList()).let { if (tg in it) it.filter { w -> w != tg } else emptyList() } }
                    .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(5).map { it.key }
                val motivo = "«$tg» aparecio ${gap.optInt("count")} veces sin especialista claro" + if (gap.optInt("struggling") > 0) " y hubo ${gap.optInt("struggling")} resultados flojos" else ""
                props.put(proponer(especificacion(gap, rel), motivo))
            }
            val dir = directorio()
            publicar("nexus", if (dir.isNotEmpty()) "Directorio actualizado:\n$dir" else "Aun no hay historial suficiente para el directorio de habilidades.", "summary",
                jo("event" to "meeting_end", "proposals" to props.length()))
            return jo("proposals" to props, "directory" to dir)
        } finally { reunion.unlock() }
    }

    fun usuarioDice(texto: String) {
        publicar("usuario", texto, "chat")
        val a = n.agentes.obtener(n.agentes.enrutar(texto, false)) ?: return
        Thread({ publicar(a.getString("id"), decir(a, "El usuario dice en el salon: «$texto». Responde o indica quien deberia encargarse.",
            "Me encargo yo (${a.optString("name")}); para hacerlo, escribelo en el chat principal y lo resolvere."), "chat") }, "salon").apply { isDaemon = true }.start()
    }

    fun registrar(s: ServidorHttp) {
        s.get("/api/lounge") { _ -> jo("messages" to JSONArray(historial(150)), "skills" to habilidades(), "proposals" to propuestas(), "gaps" to carencias(),
            "agents" to JSONArray(n.agentes.lista().map { JSONObject(it.toString()).put("aspecto", n.avatares.aspectoEscena(n.avatares.deAgente(it))) }),
            "busy" to ocupado, "yo" to n.avatares.escenaYo()) }
        s.post("/api/lounge/meet") { p ->
            if (ocupado) jo("started" to false, "busy" to true)
            else { val t = p.json().optString("topic"); Thread({ reunir(tema = t) }, "reunion").apply { isDaemon = true }.start(); jo("started" to true) }
        }
        s.post("/api/lounge/say") { p -> usuarioDice(p.json().optString("text")); jo("ok" to true) }
        s.post("/api/lounge/proposals/{pid}") { p ->
            if (!p.admin) throw falla(401, "Requiere PIN de administrador")
            resolver(p.p("pid").toLong(), p.json().optBoolean("approve"), p.json().optString("note"))
        }
    }
}
