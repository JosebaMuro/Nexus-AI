package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

/*
 * Conocimiento: embeddings neuronales (llama-server --embedding con un GGUF de embeddings como Qwen3-Embedding),
 * gestor del grafo (nodos, relaciones, fusiones, duplicados, reorganizar, importar y exportar) y las rutas de la
 * Biblioteca RAG y del gestor de conocimiento.
 */

class Embeddings(private val n: Nucleo) {
    private val log = Log("embeddings")
    private var proc: Process? = null
    private var puerto = 0
    private var rutaActiva = ""
    @Volatile var progreso = jo("running" to false, "done" to 0, "total" to 0)

    init {
        n.db.ejecutar("CREATE TABLE IF NOT EXISTS vectores (tipo TEXT, ref INTEGER, modelo TEXT, v BLOB, PRIMARY KEY(tipo, ref))")
    }

    fun modelo(): JSONObject? = n.config.texto("memory.embed_model").takeIf { it.isNotEmpty() }?.let { n.modelos.obtener(it) }
        ?.takeIf { n.modelos.rutaLocal(it) != null }

    fun activo(): Boolean = modelo() != null

    fun info(): JSONObject {
        val m = modelo()
        return jo("id" to (m?.optString("id") ?: "hashing"), "model" to (m?.optString("name") ?: "lexico (BM25)"), "slow" to (m != null),
            "running" to (proc?.isAlive == true), "dim" to 0)
    }

    @Synchronized fun parar() { proc?.destroy(); proc = null; rutaActiva = "" }

    @Synchronized private fun asegurar(): String? {
        val m = modelo() ?: return null
        val ruta = n.modelos.rutaLocal(m)!!.path
        if (proc?.isAlive == true && rutaActiva == ruta) return "http://127.0.0.1:$puerto"
        parar()
        val exe = n.motor.ejecutable("")?.first ?: return null
        puerto = ServerSocket(0).use { it.localPort }
        val log = File(n.plataforma.datos, "logs/embeddings.log")
        val pb = ProcessBuilder(exe.path, "-m", ruta, "--embedding", "--pooling", "last", "--host", "127.0.0.1", "--port", "$puerto",
            "-c", "2048", "-b", "2048", "-ub", "2048", "-t", "${maxOf(2, n.hardware.perfilLlm().optInt("n_threads", 4) / 2)}", "-ngl", "0", "--no-webui")
            .directory(exe.parentFile).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        pb.environment().remove("LD_PRELOAD")
        proc = pb.start()
        rutaActiva = ruta
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 120_000) {
            if (proc?.isAlive != true) { this.log.aviso("el servidor de embeddings termino al arrancar"); proc = null; return null }
            try {
                val c = URL("http://127.0.0.1:$puerto/health").openConnection() as HttpURLConnection
                c.connectTimeout = 800; c.readTimeout = 800
                if (c.responseCode == 200) return "http://127.0.0.1:$puerto"
            } catch (_: Exception) {}
            Thread.sleep(400)
        }
        parar(); return null
    }

    /** Vectores normalizados de varios textos (null si no hay modelo de embeddings). */
    fun vectores(textos: List<String>): List<FloatArray>? {
        val base = asegurar() ?: return null
        return try {
            val c = URL("$base/v1/embeddings").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5000; c.readTimeout = 120_000
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(jo("input" to textos.map { it.take(6000) }, "model" to "embed").toString().toByteArray()) }
            val r = JSONObject(c.inputStream.bufferedReader().readText())
            r.getJSONArray("data").objetos().sortedBy { it.optInt("index") }.map { d ->
                val a = d.getJSONArray("embedding"); val v = FloatArray(a.length()) { a.getDouble(it).toFloat() }
                val nrm = sqrt(v.sumOf { (it * it).toDouble() }).toFloat().coerceAtLeast(1e-6f)
                for (i in v.indices) v[i] /= nrm
                v
            }
        } catch (e: Exception) { log.aviso("embeddings: ${e.message}"); null }
    }

    fun vector(t: String): FloatArray? = vectores(listOf(t))?.firstOrNull()

    fun guardado(tipo: String, ref: Long): FloatArray? {
        val m = modelo()?.optString("id") ?: return null
        val f = n.db.uno("SELECT v, modelo FROM vectores WHERE tipo=? AND ref=?", tipo, ref) ?: return null
        if (f.txt("modelo") != m) return null
        val b = f["v"] as? ByteArray ?: return null
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(b.size / 4) { bb.float }
    }

    fun guardar(tipo: String, ref: Long, v: FloatArray) {
        val bb = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN); v.forEach { bb.putFloat(it) }
        n.db.ejecutar("INSERT OR REPLACE INTO vectores(tipo, ref, modelo, v) VALUES(?,?,?,?)", tipo, ref, modelo()?.optString("id") ?: "", bb.array())
    }

    fun pendientes(): JSONObject {
        val m = modelo()?.optString("id") ?: return jo("total" to 0, "memories" to 0, "chunks" to 0)
        val ch = n.db.uno("SELECT COUNT(*) AS n FROM rag_chunks WHERE id NOT IN (SELECT ref FROM vectores WHERE tipo='chunk' AND modelo=?)", m)?.ent("n") ?: 0
        val me = n.db.uno("SELECT COUNT(*) AS n FROM memories WHERE id NOT IN (SELECT ref FROM vectores WHERE tipo='memoria' AND modelo=?)", m)?.ent("n") ?: 0
        return jo("total" to ch + me, "memories" to me, "chunks" to ch)
    }

    /** Calcula en segundo plano los vectores que faltan (fragmentos de la biblioteca y recuerdos). */
    fun reindexar() {
        if (progreso.optBoolean("running") || !activo()) return
        Thread({
            val m = modelo()?.optString("id") ?: return@Thread
            val t0 = ahora(); var hechos = 0
            try {
                for ((tipo, sql) in listOf("chunk" to "SELECT id, text AS t FROM rag_chunks WHERE id NOT IN (SELECT ref FROM vectores WHERE tipo='chunk' AND modelo=?)",
                                           "memoria" to "SELECT id, content AS t FROM memories WHERE id NOT IN (SELECT ref FROM vectores WHERE tipo='memoria' AND modelo=?)")) {
                    val filas = n.db.consulta(sql, m)
                    for (lote in filas.chunked(16)) {
                        progreso = jo("running" to true, "done" to hechos, "total" to pendientes().optInt("total"),
                            "rate" to redondeo(hechos / maxOf(1.0, ahora() - t0), 1))
                        val vs = vectores(lote.map { it.txt("t") }) ?: throw RuntimeException("el modelo de embeddings no responde")
                        n.db.transaccion { lote.zip(vs).forEach { (f, v) -> guardar(tipo, f.ent("id"), v) } }
                        hechos += lote.size
                    }
                }
                progreso = jo("running" to false, "done" to hechos, "total" to 0)
            } catch (e: Exception) { progreso = jo("running" to false, "done" to hechos, "total" to pendientes().optInt("total"), "error" to e.message) }
        }, "embeddings").apply { isDaemon = true }.start()
    }

    companion object {
        fun coseno(a: FloatArray, b: FloatArray): Double {
            var s = 0.0; for (i in 0 until minOf(a.size, b.size)) s += a[i] * b[i]; return s
        }
    }
}

/** Gestor del grafo de conocimiento (nexus/memory/kg_admin.py). */
class GestorGrafo(private val n: Nucleo) {
    private val db = n.db
    val trabajos = ConcurrentHashMap<String, JSONObject>()

    val CATEGORIAS_GENERAL = jo("perfil" to "perfil del usuario", "preferencia" to "preferencias", "comportamiento" to "pautas de comportamiento",
        "relacion" to "relaciones", "interaccion" to "interacciones", "comun" to "conocimiento comun", "documento" to "documentos")
    val CATEGORIAS_AGENTE = jo("especialidad" to "especialidad", "procedimiento" to "procedimientos", "experiencia" to "experiencia", "documento" to "documentos")

    private fun ambito(s: String?): String = if (s == null || s == "general" || s == "*") "" else s

    fun nodoJson(f: Map<String, Any?>, grado: Int? = null): JSONObject = jo("id" to f.ent("id"), "name" to f.txt("name"), "type" to f.txt("type"),
        "category" to f.txt("category"), "scope" to f.txt("scope"), "weight" to f.num("weight"), "mentions" to f.ent("mentions"),
        "note" to f.txt("note"), "source" to f.txt("source"), "first_seen" to f.num("first_seen"), "last_seen" to f.num("last_seen")).also { if (grado != null) it.put("degree", grado) }

    fun resumen(): JSONObject {
        val porAmbito = JSONObject()
        db.consulta("SELECT scope, category, COUNT(*) AS n FROM entities GROUP BY scope, category").forEach { f ->
            val k = f.txt("scope").ifEmpty { "general" }
            val o = porAmbito.optJSONObject(k) ?: JSONObject().also { porAmbito.put(k, it) }
            o.put(f.txt("category").ifEmpty { "comun" }, f.ent("n"))
        }
        val memAmbito = JSONObject()
        db.consulta("SELECT agent, COUNT(*) AS n FROM memories GROUP BY agent").forEach { memAmbito.put(it.txt("agent").ifEmpty { "general" }, it.ent("n")) }
        val docs = db.consulta("SELECT agent, COUNT(*) AS n FROM rag_docs GROUP BY agent").associate { it.txt("agent") to it.ent("n") }
        val tam = db.consulta("SELECT scope, COUNT(*) AS n FROM entities GROUP BY scope").associate { it.txt("scope") to it.ent("n") }
        val rel = db.consulta("SELECT scope, COUNT(*) AS n FROM relations GROUP BY scope").associate { it.txt("scope") to it.ent("n") }
        val ambitos = JSONArray().put(jo("id" to "", "name" to "General", "icon" to "◎", "entities" to (tam[""] ?: 0), "relations" to (rel[""] ?: 0), "documents" to (docs[""] ?: 0)))
        n.agentes.lista().forEach { a -> val id = a.optString("id")
            ambitos.put(jo("id" to id, "name" to a.optString("name"), "icon" to a.optString("icon"), "entities" to (tam[id] ?: 0), "relations" to (rel[id] ?: 0), "documents" to (docs[id] ?: 0))) }
        val puentes = db.uno("SELECT COUNT(*) AS n FROM relations r JOIN entities a ON a.id=r.src JOIN entities b ON b.id=r.dst WHERE a.scope<>b.scope")?.ent("n") ?: 0
        val emb = n.embeddings
        val pend = emb.pendientes()
        return jo("scopes" to ambitos, "by_scope" to porAmbito, "memory" to jo("by_scope" to memAmbito),
            "embeddings" to jo("embedder" to emb.info(), "total" to pend.optInt("total"), "running" to emb.progreso.optBoolean("running"), "rate" to emb.progreso.opt("rate")),
            "semantic" to emb.activo(), "embed_active" to n.config.texto("memory.embed_model"),
            "embed_models" to n.modelos.lista().filter { it.optString("kind") == "embed" && n.modelos.rutaLocal(it) != null }
                .map { jo("id" to it.optString("id"), "name" to it.optString("name", it.optString("id")), "size" to it.optLong("size"), "path" to it.optString("path")) },
            "specialists" to n.agentes.lista().filter { it.optString("specialty").isNotEmpty() || it.optString("expertise").isNotEmpty() }
                .map { jo("id" to it.optString("id"), "name" to it.optString("name"), "profile" to it.optString("specialty", it.optString("expertise"))) },
            "bridges" to puentes, "jobs" to JSONArray(trabajos.values.toList()),
            "general_categories" to CATEGORIAS_GENERAL, "agent_categories" to CATEGORIAS_AGENTE)
    }

    fun nodos(q: String, ambitoQ: String?, categoria: String, tipo: String, limite: Int, desde: Int, semantico: Boolean): JSONObject {
        val cond = ArrayList<String>(); val args = ArrayList<Any?>()
        if (ambitoQ != null) { cond += "scope=?"; args += ambito(ambitoQ) }
        if (categoria.isNotEmpty()) { cond += "category=?"; args += categoria }
        if (tipo.isNotEmpty()) { cond += "type=?"; args += tipo }
        val donde = if (cond.isEmpty()) "" else "WHERE " + cond.joinToString(" AND ")
        val grados = db.consulta("SELECT id, (SELECT COUNT(*) FROM relations WHERE src=e.id OR dst=e.id) AS g FROM entities e").associate { it.ent("id") to it.ent("g").toInt() }
        if (q.isNotEmpty() && semantico && n.embeddings.activo()) {
            val qv = n.embeddings.vector(q)
            val filas = db.consulta("SELECT * FROM entities $donde", *args.toTypedArray()).take(1500)
            val vs = n.embeddings.vectores(filas.map { it.txt("name") + ". " + it.txt("note") })
            if (qv != null && vs != null) {
                val items = filas.zip(vs).map { (f, v) -> f to Embeddings.coseno(qv, v) }.sortedByDescending { it.second }.take(limite)
                    .map { (f, s) -> nodoJson(f, grados[f.ent("id")]).put("similarity", redondeo(s, 3)) }
                return jo("items" to items, "total" to items.size, "semantic" to true)
            }
        }
        val todas = db.consulta("SELECT * FROM entities $donde ORDER BY weight DESC", *args.toTypedArray())
        val qn = Texto.normalizar(q)
        val filtradas = if (q.isEmpty()) todas else todas.filter { Texto.normalizar(it.txt("name")).contains(qn) || Texto.normalizar(it.txt("note")).contains(qn) }
        return jo("items" to filtradas.drop(desde).take(limite).map { nodoJson(it, grados[it.ent("id")]) }, "total" to filtradas.size, "semantic" to false)
    }

    fun nodo(id: Long): JSONObject {
        val f = db.uno("SELECT * FROM entities WHERE id=?", id) ?: falla(404, "Nodo no encontrado")
        val rels = db.consulta("SELECT r.*, a.name AS src_name, b.name AS dst_name FROM relations r JOIN entities a ON a.id=r.src JOIN entities b ON b.id=r.dst WHERE r.src=? OR r.dst=? ORDER BY r.weight DESC LIMIT 200", id, id)
            .map { jo("id" to it.ent("id"), "src" to it.ent("src"), "dst" to it.ent("dst"), "rel" to it.txt("rel"), "weight" to it.num("weight"),
                "scope" to it.txt("scope"), "src_name" to it.txt("src_name"), "dst_name" to it.txt("dst_name")) }
        return nodoJson(f).put("relations", JSONArray(rels)).put("protected", f.txt("key") in setOf("usuario", "user", "yo"))
    }

    fun crear(p: JSONObject): JSONObject {
        val nombre = p.optString("name").trim().ifEmpty { falla(400, "Falta el nombre") }
        val sc = ambito(p.optString("scope"))
        val id = n.memoria.entidad(nombre, p.optString("type", "concepto"), 1.0, p.optString("category").ifEmpty { if (sc.isEmpty()) "comun" else "especialidad" }, sc)
        if (p.optString("note").isNotEmpty()) db.ejecutar("UPDATE entities SET note=? WHERE id=?", p.optString("note"), id)
        db.ejecutar("UPDATE entities SET source='manual' WHERE id=? AND source=''", id)
        return nodo(id)
    }

    fun editar(id: Long, p: JSONObject): JSONObject {
        db.uno("SELECT id FROM entities WHERE id=?", id) ?: falla(404, "Nodo no encontrado")
        if (p.has("name")) db.ejecutar("UPDATE entities SET name=?, key=? WHERE id=?", p.getString("name"), Texto.normalizar(p.getString("name")).trim(), id)
        for (c in listOf("type", "category", "note")) if (p.has(c)) db.ejecutar("UPDATE entities SET $c=? WHERE id=?", p.optString(c), id)
        if (p.has("weight")) db.ejecutar("UPDATE entities SET weight=? WHERE id=?", p.optDouble("weight", 1.0), id)
        if (p.has("scope")) {
            val sc = ambito(p.optString("scope"))
            val dup = db.uno("SELECT id FROM entities WHERE scope=? AND key=(SELECT key FROM entities WHERE id=?) AND id<>?", sc, id, id)
            if (dup != null) return fusionar(id, dup.ent("id"))
            db.ejecutar("UPDATE entities SET scope=? WHERE id=?", sc, id)
            db.ejecutar("UPDATE relations SET scope=? WHERE src=?", sc, id)
        }
        return nodo(id)
    }

    fun borrar(id: Long) {
        db.ejecutar("DELETE FROM relations WHERE src=? OR dst=?", id, id)
        db.ejecutar("DELETE FROM entities WHERE id=?", id)
    }

    /** src desaparece: sus relaciones, menciones y peso pasan a dst. */
    fun fusionar(src: Long, dst: Long): JSONObject {
        if (src == dst) falla(400, "Es el mismo nodo")
        val a = db.uno("SELECT * FROM entities WHERE id=?", src) ?: falla(404, "Nodo no encontrado")
        db.transaccion {
            for (r in db.consulta("SELECT * FROM relations WHERE src=? OR dst=?", src, src)) {
                val s = if (r.ent("src") == src) dst else r.ent("src"); val d = if (r.ent("dst") == src) dst else r.ent("dst")
                db.ejecutar("DELETE FROM relations WHERE id=?", r.ent("id"))
                if (s == d) continue
                val ex = db.uno("SELECT id FROM relations WHERE src=? AND dst=? AND rel=?", s, d, r.txt("rel"))
                if (ex != null) db.ejecutar("UPDATE relations SET weight=weight+? WHERE id=?", r.num("weight"), ex.ent("id"))
                else db.ejecutar("INSERT INTO relations(src, dst, rel, weight, last_seen, scope) VALUES(?,?,?,?,?,?)", s, d, r.txt("rel"), r.num("weight"), ahora(), r.txt("scope"))
            }
            db.ejecutar("UPDATE entities SET weight=weight+?, mentions=mentions+? WHERE id=?", a.num("weight"), a.ent("mentions"), dst)
            db.ejecutar("DELETE FROM entities WHERE id=?", src)
        }
        return nodo(dst)
    }

    fun relacionar(src: Long, dst: Long, rel: String): JSONObject {
        val sc = db.uno("SELECT scope FROM entities WHERE id=?", src)?.txt("scope") ?: falla(404, "Nodo no encontrado")
        db.uno("SELECT id FROM entities WHERE id=?", dst) ?: falla(404, "Nodo no encontrado")
        val id = db.insertar("INSERT OR IGNORE INTO relations(src, dst, rel, weight, last_seen, scope) VALUES(?,?,?,?,?,?)", src, dst, rel.ifEmpty { "relacionado_con" }, 1.0, ahora(), sc)
        return jo("id" to id)
    }

    private fun trabajo(tipo: String, titulo: String, resultado: JSONObject): JSONObject {
        val j = jo("id" to "k" + System.nanoTime().toString(36), "kind" to tipo, "title" to titulo, "status" to "completado",
            "started" to ahora(), "done" to 1, "total" to 1, "result" to resultado)
        trabajos[j.getString("id")] = j
        while (trabajos.size > 20) trabajos.remove(trabajos.values.minByOrNull { it.optDouble("started") }!!.getString("id"))
        n.difundir(jo("type" to "graph_update"))
        return j
    }

    /** Nodos del mismo grafo que significan lo mismo: mismo nombre normalizado, contenido o (con embeddings) casi iguales. */
    fun duplicados(ambitoQ: String?): JSONObject {
        val filas = if (ambitoQ == null) db.consulta("SELECT * FROM entities") else db.consulta("SELECT * FROM entities WHERE scope=?", ambito(ambitoQ))
        val pares = JSONArray()
        val porAmbito = filas.groupBy { it.txt("scope") }
        for ((_, fs) in porAmbito) {
            val lista = fs.take(800)
            val vs = if (n.embeddings.activo()) n.embeddings.vectores(lista.map { it.txt("name") }) else null
            for (i in lista.indices) for (j in i + 1 until lista.size) {
                val a = lista[i]; val b = lista[j]
                val na = Texto.normalizar(a.txt("name")).replace(Regex("[^a-z0-9]"), ""); val nb = Texto.normalizar(b.txt("name")).replace(Regex("[^a-z0-9]"), "")
                val sim = when {
                    na == nb -> 1.0
                    na.length > 4 && nb.length > 4 && (na.startsWith(nb) || nb.startsWith(na)) && kotlin.math.abs(na.length - nb.length) <= 2 -> 0.92
                    vs != null -> Embeddings.coseno(vs[i], vs[j])
                    else -> 0.0
                }
                if (sim >= 0.9) {
                    val (keep, drop) = if (a.num("weight") >= b.num("weight")) a to b else b to a
                    pares.put(jo("keep" to nodoJson(keep), "drop" to nodoJson(drop), "similarity" to redondeo(sim, 3)))
                    if (pares.length() >= 200) break
                }
            }
        }
        return trabajo("duplicates", "Buscar duplicados", jo("pairs" to pares))
    }

    /** Lo del usuario y lo comun al general; el saber hacer de una especialidad, a su agente. */
    fun reorganizar(aplicar: Boolean): JSONObject {
        val especialistas = n.agentes.lista().mapNotNull { a ->
            val perfil = (a.optString("specialty") + " " + a.optString("expertise") + " " + a.optString("description")).trim()
            if (perfil.isBlank()) null else a.optString("id") to Texto.claves(perfil, 30).toSet()
        }
        val movs = JSONArray()
        for (f in db.consulta("SELECT * FROM entities")) {
            val cat = f.txt("category")
            val clave = Texto.normalizar(f.txt("name") + " " + f.txt("note"))
            val destino = when {
                cat in setOf("perfil", "preferencia", "comportamiento", "relacion", "interaccion") -> ""
                else -> especialistas.firstOrNull { (_, ks) -> Texto.tokens(clave).count { it in ks } >= 1 && f.txt("type") != "persona" }?.first ?: f.txt("scope")
            }
            if (destino != f.txt("scope")) movs.put(jo("id" to f.ent("id"), "name" to f.txt("name"), "scope" to f.txt("scope"), "to" to destino,
                "to_category" to if (destino.isEmpty()) "comun" else "especialidad", "reason" to if (destino.isEmpty()) "es del usuario o comun" else "encaja con su especialidad"))
        }
        if (!aplicar) return trabajo("reorganize", "Revisar la organizacion", jo("moves" to movs, "total" to movs.length()))
        var movidos = 0
        movs.objetos().forEach { m -> try { editar(m.getLong("id"), jo("scope" to m.getString("to").ifEmpty { "general" }, "category" to m.getString("to_category"))); movidos++ } catch (_: Exception) {} }
        val comunes = db.consulta("SELECT id FROM memories WHERE agent<>'' AND kind IN ('fact','preference','behavior')")
        comunes.forEach { db.ejecutar("UPDATE memories SET agent='' WHERE id=?", it.ent("id")) }
        return trabajo("reorganize", "Reorganizar", jo("moves" to movs, "moved" to movidos, "memories_shared" to comunes.size, "total" to movs.length()))
    }

    // ------------------------------------------------------------ importar y exportar
    val FORMATOS = JSONArray(listOf(
        jo("name" to "JSON de Agente IA", "extensions" to ".json", "description" to "nodos y relaciones (nodes/links, nodes/edges o tripletas)"),
        jo("name" to "CSV", "extensions" to ".csv .tsv", "description" to "tripletas origen,relacion,destino o nodes.csv + edges.csv"),
        jo("name" to "GraphML", "extensions" to ".graphml .xml", "description" to "yEd, Gephi, Cytoscape"),
        jo("name" to "GEXF", "extensions" to ".gexf", "description" to "Gephi"),
        jo("name" to "DOT", "extensions" to ".dot .gv", "description" to "Graphviz"),
        jo("name" to "Mermaid", "extensions" to ".mmd .md", "description" to "graph TD; A-->B"),
        jo("name" to "Notas con enlaces", "extensions" to ".md .txt", "description" to "[[enlaces]] de Obsidian o Logseq"),
        jo("name" to "ZIP", "extensions" to ".zip", "description" to "varios de los anteriores")))

    private data class Grafo(val nodos: MutableMap<String, Pair<String, String>> = LinkedHashMap(), val aristas: MutableList<Triple<String, String, String>> = ArrayList())

    private fun leerGrafo(nombre: String, b: ByteArray, g: Grafo): String {
        val t = Lectores.decodificar(b)
        val ext = Lectores.extension(nombre)
        fun nodo(id: String, nm: String = id, tipo: String = "concepto") { if (id.isNotBlank()) g.nodos.putIfAbsent(id.trim(), nm.trim().ifEmpty { id.trim() } to tipo) }
        when {
            ext == "zip" -> { Lectores.entradas(b) { true }.forEach { (nm, bb) -> try { leerGrafo(nm, bb, g) } catch (_: Exception) {} }; return "zip" }
            t.trimStart().startsWith("{") || t.trimStart().startsWith("[") -> {
                val v = org.json.JSONTokener(t).nextValue()
                val o = if (v is JSONArray) jo("triples" to v) else v as JSONObject
                val raiz = o.optJSONObject("graph")?.takeIf { it.has("nodes") } ?: o
                raiz.optJSONArray("nodes")?.forEach2 { nd -> when (nd) { is JSONObject -> nodo(nd.optString("id", nd.optString("name")), nd.optString("name", nd.optString("label", nd.optString("id"))), nd.optString("type", "concepto")); else -> nodo(nd.toString()) } }
                (raiz.optJSONArray("links") ?: raiz.optJSONArray("edges") ?: raiz.optJSONArray("relations"))?.objetos()?.forEach { e ->
                    val s = e.opt("source").let { if (it is JSONObject) it.optString("id") else it.toString() }; val d = e.opt("target").let { if (it is JSONObject) it.optString("id") else it.toString() }
                    nodo(s); nodo(d); g.aristas.add(Triple(s, e.optString("rel", e.optString("label", e.optString("type", "relacionado_con"))), d))
                }
                (raiz.optJSONArray("triples") ?: raiz.optJSONArray("triplets"))?.forEach2 { tr ->
                    when (tr) {
                        is JSONArray -> if (tr.length() >= 3) { nodo(tr.getString(0)); nodo(tr.getString(2)); g.aristas.add(Triple(tr.getString(0), tr.getString(1), tr.getString(2))) }
                        is JSONObject -> { val s = tr.optString("subject", tr.optString("s")); val o2 = tr.optString("object", tr.optString("o")); nodo(s); nodo(o2); g.aristas.add(Triple(s, tr.optString("predicate", tr.optString("p", "relacionado_con")), o2)) }
                    }
                }
                return "json"
            }
            ext in setOf("graphml", "xml", "gexf") || "<graphml" in t || "<gexf" in t -> {
                Regex("<node\\s+([^>]*?)/?>(.*?)(?:</node>|(?=<node)|(?=<edge))", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach { m ->
                    val id = Regex("id=\"([^\"]+)\"").find(m.groupValues[1])?.groupValues?.get(1) ?: return@forEach
                    val lbl = Regex("label=\"([^\"]+)\"").find(m.groupValues[1])?.groupValues?.get(1)
                        ?: Regex("<data[^>]*>([^<]+)</data>").find(m.groupValues[2])?.groupValues?.get(1) ?: id
                    nodo(id, Web.desescapar(lbl))
                }
                Regex("<edge\\s+([^>]*?)/?>").findAll(t).forEach { m ->
                    val s = Regex("source=\"([^\"]+)\"").find(m.groupValues[1])?.groupValues?.get(1) ?: return@forEach
                    val d = Regex("target=\"([^\"]+)\"").find(m.groupValues[1])?.groupValues?.get(1) ?: return@forEach
                    nodo(s); nodo(d); g.aristas.add(Triple(s, Regex("label=\"([^\"]+)\"").find(m.groupValues[1])?.groupValues?.get(1) ?: "relacionado_con", d))
                }
                return if ("<gexf" in t) "gexf" else "graphml"
            }
            ext in setOf("dot", "gv") || Regex("^\\s*(strict\\s+)?(di)?graph\\b").containsMatchIn(t) -> {
                Regex("\"?([\\w\\- áéíóúñ.]+)\"?\\s*-[->]\\s*\"?([\\w\\- áéíóúñ.]+)\"?(?:\\s*\\[[^]]*label\\s*=\\s*\"?([^\"\\]]+)\"?[^]]*])?").findAll(t).forEach { m ->
                    val s = m.groupValues[1].trim(); val d = m.groupValues[2].trim(); nodo(s); nodo(d); g.aristas.add(Triple(s, m.groupValues[3].ifEmpty { "relacionado_con" }, d))
                }
                return "dot"
            }
            Regex("^\\s*(graph|flowchart)\\s+(TD|TB|LR|RL|BT)", RegexOption.MULTILINE).containsMatchIn(t) -> {
                Regex("(\\w+)(?:\\[([^]]+)])?\\s*-+>(?:\\|([^|]+)\\|)?\\s*(\\w+)(?:\\[([^]]+)])?").findAll(t).forEach { m ->
                    nodo(m.groupValues[1], m.groupValues[2].ifEmpty { m.groupValues[1] }); nodo(m.groupValues[4], m.groupValues[5].ifEmpty { m.groupValues[4] })
                    g.aristas.add(Triple(m.groupValues[1], m.groupValues[3].ifEmpty { "relacionado_con" }, m.groupValues[4]))
                }
                return "mermaid"
            }
            ext in setOf("csv", "tsv") -> {
                val sep = if (ext == "tsv" || '\t' in t.lineSequence().first()) '\t' else if (';' in t.lineSequence().first()) ';' else ','
                val filas = t.lines().filter { it.isNotBlank() }.map { l -> l.split(sep).map { it.trim().trim('"') } }
                val cab = filas.firstOrNull()?.map { it.lowercase() } ?: return "csv"
                val esCab = cab.any { it in setOf("source", "target", "id", "subject", "origen", "destino", "name", "label") }
                val datos = if (esCab) filas.drop(1) else filas
                val iS = cab.indexOfFirst { it in setOf("source", "subject", "origen", "from") }; val iD = cab.indexOfFirst { it in setOf("target", "object", "destino", "to") }
                val iR = cab.indexOfFirst { it in setOf("rel", "relation", "predicate", "label", "type", "relacion") }
                if (esCab && iS < 0 && cab.contains("id")) {   // nodes.csv
                    val iN = cab.indexOfFirst { it in setOf("name", "label") }
                    datos.forEach { f -> nodo(f[cab.indexOf("id")], f.getOrElse(iN) { f[cab.indexOf("id")] }) }
                } else datos.forEach { f ->
                    val s = f.getOrNull(if (iS >= 0) iS else 0) ?: return@forEach
                    val r = f.getOrNull(if (iR >= 0) iR else 1)?.takeIf { iR >= 0 || f.size >= 3 } ?: "relacionado_con"
                    val d = f.getOrNull(if (iD >= 0) iD else if (f.size >= 3) 2 else 1) ?: return@forEach
                    nodo(s); nodo(d); g.aristas.add(Triple(s, r, d))
                }
                return "csv"
            }
            else -> {   // notas con [[enlaces]]
                val origen = nombre.substringAfterLast('/').substringBeforeLast('.')
                nodo(origen, origen, "nota")
                Regex("\\[\\[([^]|#]+)(?:[|#][^]]*)?]]").findAll(t).forEach { m -> nodo(m.groupValues[1]); g.aristas.add(Triple(origen, "enlaza", m.groupValues[1].trim())) }
                return "notas"
            }
        }
    }

    private fun JSONArray.forEach2(f: (Any) -> Unit) { for (i in 0 until length()) f(get(i)) }

    fun importar(ficheros: List<Pair<String, ByteArray>>, destino: String): JSONObject {
        val g = Grafo()
        val formatos = ficheros.map { (nm, b) -> leerGrafo(nm, b, g) }.distinct()
        val sc = if (destino == "auto") "" else ambito(destino)
        var nuevos = 0; var fusionados = 0; var rels = 0
        val ids = HashMap<String, Long>()
        db.transaccion {
            for ((k, v) in g.nodos) {
                val clave = Texto.normalizar(v.first).trim()
                val ex = db.uno("SELECT id FROM entities WHERE scope=? AND key=?", sc, clave)
                ids[k] = n.memoria.entidad(v.first.take(120), v.second, 1.0, if (sc.isEmpty()) "comun" else "especialidad", sc)
                if (ex == null) nuevos++ else fusionados++
            }
            for ((s, r, d) in g.aristas) {
                val a = ids[s.trim()] ?: continue; val b = ids[d.trim()] ?: continue
                val ex = db.uno("SELECT id FROM relations WHERE src=? AND dst=? AND rel=?", a, b, r)
                if (ex != null) db.ejecutar("UPDATE relations SET weight=weight+0.5 WHERE id=?", ex.ent("id"))
                else db.ejecutar("INSERT INTO relations(src, dst, rel, weight, last_seen, scope) VALUES(?,?,?,?,?,?)", a, b, r.take(60), 1.0, ahora(), sc)
                rels++
            }
        }
        return trabajo("import", "Importar ${ficheros.joinToString { it.first }.take(80)}",
            jo("format" to formatos.joinToString("+"), "nodes" to g.nodos.size, "new" to nuevos, "merged" to fusionados, "relations" to rels))
    }

    fun exportar(ambitoQ: String?, formato: String): Respuesta {
        val ents = if (ambitoQ == null) db.consulta("SELECT * FROM entities") else db.consulta("SELECT * FROM entities WHERE scope=?", ambito(ambitoQ))
        val ids = ents.map { it.ent("id") }.toSet()
        val rels = db.consulta("SELECT * FROM relations").filter { it.ent("src") in ids && it.ent("dst") in ids }
        val nombre = ents.associate { it.ent("id") to it.txt("name") }
        val base = "agente-ia-conocimiento-${ambitoQ ?: "todo"}"
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
        val (cuerpo, tipo, ext) = when (formato) {
            "graphml" -> Triple(buildString {
                append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<graphml xmlns=\"http://graphml.graphdrawing.org/xmlns\">\n<key id=\"label\" for=\"all\" attr.name=\"label\" attr.type=\"string\"/>\n<key id=\"type\" for=\"node\" attr.name=\"type\" attr.type=\"string\"/>\n<graph edgedefault=\"directed\">\n")
                ents.forEach { append("<node id=\"n${it.ent("id")}\"><data key=\"label\">${esc(it.txt("name"))}</data><data key=\"type\">${esc(it.txt("type"))}</data></node>\n") }
                rels.forEach { append("<edge source=\"n${it.ent("src")}\" target=\"n${it.ent("dst")}\"><data key=\"label\">${esc(it.txt("rel"))}</data></edge>\n") }
                append("</graph>\n</graphml>\n")
            }, "application/xml", "graphml")
            "csv" -> Triple("source,relation,target\n" + rels.joinToString("\n") { r ->
                listOf(nombre[r.ent("src")]!!, r.txt("rel"), nombre[r.ent("dst")]!!).joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" } }, "text/csv", "csv")
            else -> Triple(jo("format" to "agente-ia-kg", "version" to 1, "nodes" to ents.map { nodoJson(it) },
                "links" to rels.map { jo("source" to it.ent("src"), "target" to it.ent("dst"), "rel" to it.txt("rel"), "weight" to it.num("weight"), "scope" to it.txt("scope")) }).toString(1),
                "application/json", "json")
        }
        return Respuesta(200, tipo, cuerpo.toByteArray(), mapOf("Content-Disposition" to "attachment; filename=$base.$ext"))
    }

    /** Un comprimido: grafos que traiga, documentos a la biblioteca y conceptos por tema. */
    fun archivo(nombre: String, datos: ByteArray, destino: String, rag: Boolean): JSONObject {
        val sc = if (destino == "auto") "" else ambito(destino)
        val ficheros = Lectores.desempaquetar(nombre, datos)
        val grafos = JSONArray()
        for ((nm, b) in ficheros) {
            val ext = Lectores.extension(nm)
            if (ext in setOf("json", "graphml", "gexf", "dot", "gv", "mmd") || (ext == "csv" && "edge" in nm.lowercase())) {
                try { val r = importar(listOf(nm to b), destino).getJSONObject("result"); grafos.put(jo("file" to nm, "nodes" to r.optInt("nodes"), "relations" to r.optInt("relations"))) }
                catch (e: Exception) { grafos.put(jo("file" to nm, "error" to (e.message ?: "no se pudo leer"))) }
            }
        }
        val doc = if (rag) try { n.rag.ingerirFichero(nombre, datos, sc) } catch (_: Exception) { null } else null
        val temas = ficheros.filter { Lectores.extension(it.first) in Lectores.DOCUMENTOS }.groupBy { it.first.substringBeforeLast('/', "(raiz)") }
            .map { (t, fs) -> jo("theme" to t, "documents" to fs.size, "examples" to fs.take(5).map { it.first }) }
        return trabajo("zip", "Leer $nombre", jo("archive" to nombre, "scope" to (sc.ifEmpty { "general" }), "files" to ficheros.size, "reasoned" to 0, "llm" to false,
            "facts" to 0, "skills" to 0, "rag_doc" to doc, "graphs" to grafos, "themes" to JSONArray(temas), "reasoning" to JSONArray(),
            "summary" to "${ficheros.size} ficheros: ${grafos.length()} grafos importados${if (doc != null) " y ${doc.optInt("chunks")} fragmentos en la biblioteca" else ""}."))
    }
}

/** Rutas de la Biblioteca RAG y del gestor de conocimiento, y sus herramientas para los agentes. */
class RutasConocimiento(private val n: Nucleo) {
    private fun admin(p: Peticion) { if (!p.admin) falla(403, "Requiere modo administrador") }
    private fun objetivo(a: String): String {
        if (a.isEmpty() || a == "general") return ""
        if (n.agentes.obtener(a) == null) falla(404, "Agente desconocido: $a")
        return a
    }

    fun registrar(s: ServidorHttp) {
        val rag = n.rag
        s.get("/api/rag") { p -> jo("documents" to rag.lista(if (p.query.containsKey("agent")) objetivo(p.q("agent")) else null), "stats" to rag.estadisticas()) }
        s.get("/api/rag/search") { p -> rag.buscar(p.q("q"), p.qEnt("k", 6), if (p.query.containsKey("agent")) objetivo(p.q("agent")) else null) }
        s.get("/api/rag/formats") { _ -> jo("documents" to Lectores.DOCUMENTOS.sorted(), "archives" to Lectores.COMPRIMIDOS, "extractors" to jo("rar" to null, "7z" to null)) }
        s.post("/api/rag/upload") { p ->
            val f = p.formulario(); val parte = f["file"] ?: falla(400, "Falta el fichero")
            try { rag.ingerirFichero(parte.fichero ?: "documento.txt", parte.datos, objetivo(f["agent"]?.texto ?: "")) }
            catch (e: IllegalArgumentException) { falla(400, e.message ?: "no se pudo leer") }
        }
        s.post("/api/rag/import") { p ->
            val t0 = ahora()
            val partes = p.formulario().values.toList()
            val agente = objetivo(partes.firstOrNull { it.nombre == "agent" }?.texto ?: "")
            val ficheros = partes.filter { it.nombre == "files" && it.fichero != null }.take(200)
            val hilos = java.util.concurrent.Executors.newFixedThreadPool(maxOf(1, minOf(4, Runtime.getRuntime().availableProcessors())))
            val res = ficheros.map { f -> hilos.submit<JSONObject> {
                try { val d = rag.ingerirFichero(f.fichero!!, f.datos, agente); n.difundir(jo("type" to "rag_progress", "name" to f.fichero)); jo("name" to f.fichero, "doc" to d) }
                catch (e: Exception) { jo("name" to f.fichero, "error" to (e.message ?: e.toString())) }
            } }.map { it.get() }
            hilos.shutdown()
            n.difundir(jo("type" to "graph_update"))
            jo("results" to res, "seconds" to redondeo(ahora() - t0, 1))
        }
        s.post("/api/rag/url") { p ->
            val url = p.campo("url")?.toString() ?: p.json().optString("_")
            try { rag.procesarUrl(url, objetivo(p.texto("agent"))) } catch (e: ErrorApi) { throw e } catch (e: Exception) { falla(400, e.message ?: "no se pudo leer la URL") }
        }
        s.post("/api/rag/crawl") { p ->
            val ambito = p.texto("scope", "path")
            if (ambito !in setOf("path", "domain")) falla(400, "scope debe ser 'path' o 'domain'")
            val urls = listaTextos(p.campo("urls")).flatMap { it.lines() }.map { it.trim() }.filter { it.startsWith("http") }
            val lote = p.json().optInt("batch_pages", 0).takeIf { it > 0 } ?: n.config.ent("rag.crawl_batch", 25)
            val agente = objetivo(p.texto("agent"))
            if (urls.isNotEmpty()) jo("jobs" to urls.map { rag.nuevoRastreo(it, p.json().optInt("max_pages", 40), p.json().optInt("max_depth", 3), ambito, agente, lote) }, "queued" to urls.size)
            else {
                val url = p.texto("url"); if (!url.startsWith("http")) falla(400, "Introduce una URL http(s)")
                jo("job" to rag.nuevoRastreo(url, p.json().optInt("max_pages", 40), p.json().optInt("max_depth", 3), ambito, agente, lote))
            }
        }
        s.get("/api/rag/crawls") { _ -> rag.rastreos() }
        s.post("/api/rag/crawls/{jid}/resume") { p -> val j = rag.rastreo(p.p("jid")) ?: falla(404, "Rastreo no encontrado"); if (j.optString("status") != "completado") rag.lanzar(p.p("jid")); rag.publico(j) }
        s.post("/api/rag/crawls/{jid}/pause") { p -> rag.rastreo(p.p("jid")) ?: falla(404, "Rastreo no encontrado"); rag.pausarRastreo(p.p("jid")); jo("ok" to true) }
        s.delete("/api/rag/crawls/{jid}") { p -> rag.borrarRastreo(p.p("jid"), p.q("docs") == "true"); jo("ok" to true) }
        s.post("/api/rag/crawls/{jid}/knowledge") { p ->
            val j = rag.rastreo(p.p("jid")) ?: falla(404, "Rastreo no encontrado")
            try { rag.construirConocimiento(j) } catch (e: IllegalArgumentException) { falla(400, e.message ?: "") }
        }
        s.get("/api/rag/crawls/{jid}/knowledge") { p ->
            val j = rag.rastreo(p.p("jid")) ?: falla(404, "Rastreo no encontrado")
            val f = rag.rutaConocimiento(p.p("jid")).takeIf { it.isFile } ?: falla(404, "El grafo del dominio aun no esta construido")
            Respuesta(200, "application/zip", f.readBytes(), mapOf("Content-Disposition" to "attachment; filename=${j.optString("site").replace(Regex("[^A-Za-z0-9._-]+"), "-")}-conocimiento.zip"))
        }
        s.post("/api/rag/crawls/{jid}/knowledge/import") { p ->
            rag.rastreo(p.p("jid")) ?: falla(404, "Rastreo no encontrado")
            val f = rag.rutaConocimiento(p.p("jid")).takeIf { it.isFile } ?: falla(404, "El grafo del dominio aun no esta construido")
            rag.importarPaquete(rag.leerPaquete(f.readBytes()), objetivo(p.texto("agent")))
        }
        s.post("/api/rag/domain-knowledge/import") { p ->
            val f = p.formulario(); val parte = f["file"] ?: falla(400, "Falta el fichero")
            try { rag.importarPaquete(rag.leerPaquete(parte.datos), objetivo(f["agent"]?.texto ?: "")) } catch (e: IllegalArgumentException) { falla(400, e.message ?: "") }
        }
        s.get("/api/rag/navegador") { _ -> jo("modo" to "nunca", "disponible" to false, "navegador" to "", "nota" to "En el movil las webs se leen con la descarga normal") }
        s.get("/api/rag/{did}/file") { p ->
            val id = p.p("did").toLongOrNull() ?: falla(404, "Documento no encontrado")
            val f = rag.fichero(id)
            if (f != null) Respuesta(200, ServidorHttp.tipoMime(f.name), fichero = f)
            else {
                val d = rag.doc(id) ?: falla(404, "Documento no encontrado")
                val texto = n.db.consulta("SELECT page, text FROM rag_chunks WHERE doc_id=? ORDER BY id", id).joinToString("\n\n") { "[p. ${it.ent("page")}] ${it.txt("text")}" }
                Respuesta.texto("${d.optString("title")}\n${d.optString("source")}\n\n$texto")
            }
        }
        s.registrar("PATCH", "/api/rag/{did}") { p -> val id = p.p("did").toLong(); rag.mover(id, objetivo(p.texto("agent"))); rag.doc(id) ?: falla(404, "Documento no encontrado") }
        s.delete("/api/rag/{did}") { p -> rag.borrar(p.p("did").toLong()); jo("ok" to true) }

        // ---------------------------------------------------------------- gestor de conocimiento
        val g = n.grafo
        s.get("/api/kg/overview") { _ -> g.resumen() }
        s.get("/api/kg/formats") { _ -> jo("formats" to g.FORMATOS) }
        s.get("/api/kg/nodes") { p -> g.nodos(p.q("q"), p.query["scope"], p.q("category"), p.q("type"), p.qEnt("limit", 60), p.qEnt("offset", 0), p.q("semantic") == "true") }
        s.post("/api/kg/nodes") { p -> admin(p); g.crear(p.json()) }
        s.get("/api/kg/nodes/{id}") { p -> g.nodo(p.p("id").toLong()) }
        s.registrar("PATCH", "/api/kg/nodes/{id}") { p -> admin(p); g.editar(p.p("id").toLong(), p.json()) }
        s.delete("/api/kg/nodes/{id}") { p -> admin(p); g.borrar(p.p("id").toLong()); jo("ok" to true) }
        s.post("/api/kg/relations") { p -> admin(p); g.relacionar(p.json().optLong("src"), p.json().optLong("dst"), p.texto("rel")) }
        s.delete("/api/kg/relations/{id}") { p -> admin(p); n.db.ejecutar("DELETE FROM relations WHERE id=?", p.p("id").toLong()); jo("ok" to true) }
        s.post("/api/kg/merge") { p -> admin(p); g.fusionar(p.json().optLong("src"), p.json().optLong("dst")) }
        s.post("/api/kg/duplicates") { p -> admin(p); g.duplicados(p.json().optString("scope").takeIf { it.isNotEmpty() && it != "null" }) }
        s.post("/api/kg/reorganize") { p -> admin(p); g.reorganizar(p.json().optBoolean("apply")) }
        s.get("/api/kg/memories") { p ->
            val sc = p.q("scope", "general").let { if (it == "general") "" else it }
            JSONArray(n.db.consulta("SELECT id, kind, content, agent, importance FROM memories WHERE agent=? ORDER BY importance DESC LIMIT ?", sc, p.qEnt("limit", 150))
                .map { jo("id" to it.ent("id"), "kind" to it.txt("kind"), "content" to it.txt("content"), "agent" to it.txt("agent"), "importance" to it.num("importance")) })
        }
        s.registrar("PATCH", "/api/kg/memories/{id}") { p -> admin(p)
            n.db.ejecutar("UPDATE memories SET agent=? WHERE id=?", p.texto("scope").let { if (it == "general") "" else it }, p.p("id").toLong()); jo("ok" to true) }
        s.post("/api/kg/import") { p -> admin(p)
            val partes = p.formulario().values.toList()
            val fs = partes.filter { it.fichero != null }.map { it.fichero!! to it.datos }
            if (fs.isEmpty()) falla(400, "Faltan ficheros")
            g.importar(fs, partes.firstOrNull { it.nombre == "target" }?.texto ?: "auto")
        }
        s.get("/api/kg/export") { p -> g.exportar(p.query["scope"], p.q("format", "json")) }
        s.post("/api/kg/archive") { p -> admin(p)
            val f = p.formulario(); val parte = f["file"] ?: falla(400, "Falta el fichero")
            try { g.archivo(parte.fichero ?: "archivo.zip", parte.datos, f["target"]?.texto ?: "auto", f["rag"]?.texto != "false") }
            catch (e: IllegalArgumentException) { falla(400, e.message ?: "") }
        }
        s.get("/api/kg/embeddings") { _ -> n.embeddings.pendientes().put("embedder", n.embeddings.info()).put("running", n.embeddings.progreso.optBoolean("running"))
            .put("done", n.embeddings.progreso.optInt("done")).put("rate", n.embeddings.progreso.opt("rate")).put("error", n.embeddings.progreso.opt("error")) }
        s.post("/api/kg/embeddings/model") { p -> admin(p)
            val m = p.texto("model")
            if (m.isNotEmpty() && n.modelos.obtener(m) == null) falla(404, "Modelo no encontrado")
            n.config.actualizar(jo("memory.embed_model" to m), true)
            n.embeddings.parar()
            if (m.isNotEmpty()) n.embeddings.reindexar()
            jo("ok" to true, "model" to m)
        }
        s.post("/api/kg/embeddings/reindex") { p -> admin(p); n.embeddings.reindexar(); jo("ok" to true) }
    }

    /** Herramientas de la biblioteca para los agentes (rag_tools de la edicion Python). */
    fun herramientas(sup: Supervisor) {
        sup.registrar(Herramienta("rag_search", "Busca en la biblioteca de documentos (RAG): devuelve fragmentos con su documento y pagina",
            props("query" to tipo("string"), "k" to tipo("integer", def = 6), req = listOf("query")), "low", Ambito.INTERNO) { a, c ->
            jo("results" to n.rag.buscar(a.getString("query"), a.optInt("k", 6), c.agente.ifEmpty { null }))
        })
        sup.registrar(Herramienta("rag_list", "Lista los documentos de la biblioteca", props(), "low", Ambito.INTERNO) { _, c ->
            jo("documents" to n.rag.lista().filter { it.optString("agent").let { a -> a.isEmpty() || a == c.agente } }
                .map { jo("id" to it.optLong("id"), "title" to it.optString("title"), "kind" to it.optString("kind"), "pages" to it.optInt("pages")) })
        })
        sup.registrar(Herramienta("url_to_pdf", "Lee una pagina web o un PDF de internet, lo archiva en la biblioteca y aprende su contenido",
            props("url" to tipo("string"), req = listOf("url")), "medium", Ambito.RED, listOf("network")) { a, c ->
            n.rag.procesarUrl(a.getString("url"), c.agente).apply { remove("doc") }
        })
        sup.registrar(Herramienta("crawl_docs", "Rastrea un sitio de documentacion por lotes (en segundo plano) y lo anade a la biblioteca",
            props("url" to tipo("string"), "max_pages" to tipo("integer", def = 40), "scope" to tipo("string", "path | domain", "path"), req = listOf("url")),
            "medium", Ambito.RED, listOf("network")) { a, c ->
            jo("job" to n.rag.nuevoRastreo(a.getString("url"), a.optInt("max_pages", 40), 3, a.optString("scope", "path"), c.agente, n.config.ent("rag.crawl_batch", 25)))
        })
    }
}
