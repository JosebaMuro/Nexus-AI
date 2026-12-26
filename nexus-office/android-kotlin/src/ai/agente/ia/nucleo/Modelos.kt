package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/*
 * Gestor de modelos (nexus/models): catalogo de lo instalado, recomendados por hardware (el catalogo de la edicion
 * Python, copiado a assets/datos/recomendados.json al construir), descargas con reanudacion desde Hugging Face y
 * activacion. Los GGUF van en datos/models/huggingface/<repo>/.
 */
class Modelos(private val n: Nucleo) {
    private val log = Log("models")
    private val dir = File(n.plataforma.datos, "models").apply { mkdirs() }
    private val catFile = File(dir, "catalog.json")
    private val catalogo = LinkedHashMap<String, JSONObject>()
    val trabajos = ConcurrentHashMap<String, JSONObject>()
    private val cancelados = ConcurrentHashMap.newKeySet<String>()
    private val recs: List<JSONObject> by lazy {
        n.recursoJson("datos/recomendados.json")?.let { (it as? JSONArray)?.objetos() } ?: emptyList()
    }

    init {
        leerTexto(catFile)?.let { t -> try { JSONObject(t).let { o -> o.keys().forEach { catalogo[it] = o.getJSONObject(it) } } } catch (_: Exception) {} }
        autorregistrar()
    }

    @Synchronized private fun guardar() = escribirAtomico(catFile, JSONObject(catalogo as Map<*, *>).toString(1))

    fun lista(): List<JSONObject> = synchronized(this) { catalogo.values.toList() }
    fun obtener(id: String): JSONObject? = synchronized(this) { catalogo[id] }

    fun activos(): JSONObject = jo("llm" to n.config.texto("llm.default_model"), "image" to n.config.texto("media.image_model"),
        "tts" to n.config.texto("media.tts_model"), "embed" to n.config.texto("memory.embed_model"))

    /** Entrada del catalogo activa de ese tipo (llm: la de llm.default_model si es un GGUF local). */
    fun activo(tipo: String): JSONObject? {
        val id = when (tipo) { "llm" -> n.config.texto("llm.default_model"); "embed" -> n.config.texto("memory.embed_model"); else -> "" }
        obtener(id)?.let { return it }
        if (tipo == "llm") {
            val previo = n.config.texto("freellmapi.previo")
            obtener(previo)?.let { return it }
            return lista().firstOrNull { it.optString("kind") == "llm" && it.optString("format") == "gguf" }
        }
        return null
    }

    fun rutaLocal(e: JSONObject): File? = File(e.optString("path")).takeIf { it.isFile }
    fun rutaMmproj(e: JSONObject): File? = e.optString("mmproj").takeIf { it.isNotEmpty() && it != "null" }?.let { File(it) }?.takeIf { it.isFile }

    // ------------------------------------------------------------ recomendados
    /** Los que sirven en esta edicion (GGUF de texto y de embeddings), con su encaje en este movil. */
    fun recomendados(): List<JSONObject> {
        val ram = n.hardware.ramGb()
        val instalados = lista().map { it.optString("id") }.toSet()
        val inicial = n.hardware.modeloInicial()
        return recs.filter { it.optString("file").endsWith(".gguf") && it.optString("kind") in setOf("llm", "embed") && it.optString("carpeta").isEmpty() }
            .map { r ->
                val o = r.copia()
                val min = r.optDouble("min_ram_gb", 0.0)
                o.put("fit", if (ram < min) "no_cabe" else if (r.optString("id") == inicial) "ideal" else "ok")
                o.put("installed", r.optString("id") in instalados)
                if (r.optString("id") == inicial) o.put("best", true)
                o
            }
    }

    // ------------------------------------------------------------ descargas
    private fun trabajo(titulo: String): String {
        val id = UUID.randomUUID().toString().take(8)
        trabajos[id] = jo("id" to id, "title" to titulo, "status" to "en cola", "done" to 0, "total" to 0, "started" to ahora())
        return id
    }

    fun cancelar(id: String) { cancelados.add(id) }

    fun urlHf(repo: String, fichero: String) = "https://huggingface.co/$repo/resolve/main/${fichero.split("/").joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }}"
    private fun destino(repo: String, fichero: String) = File(dir, "huggingface/${repo.replace("/", "__")}/${File(fichero).name}")

    fun descargarRecomendado(id: String): String {
        val r = recs.firstOrNull { it.optString("id") == id } ?: falla(404, "Modelo recomendado desconocido: $id")
        val jid = trabajo(r.optString("name"))
        Thread({
            val ficheros = mutableListOf(r.optString("file"))
            r.optString("mmproj").takeIf { it.isNotEmpty() }?.let { ficheros.add(it) }
            val dests = ficheros.map { urlHf(r.optString("repo"), it) to destino(r.optString("repo"), it) }
            ejecutar(jid, dests, (r.optDouble("size_mb") * 1024 * 1024).toLong()) {
                registrar(dests[0].second, "huggingface", r.optString("repo"), r.optString("kind"),
                    if (dests.size > 1) dests[1].second.path else null, r.optString("id"), r.optString("name"),
                    jo("vision" to r.optBoolean("vision"), "reasoning" to r.optBoolean("reasoning")))
            }
        }, "dl-$jid").apply { isDaemon = true }.start()
        return jid
    }

    fun descargar(fuente: String, repo: String, fichero: String, tipo: String): String {
        if (fuente != "huggingface") noPortado("descargas desde $fuente (por ahora solo Hugging Face)")
        val jid = trabajo("$repo/$fichero")
        Thread({
            val dests = mutableListOf(urlHf(repo, fichero) to destino(repo, fichero))
            var mm: File? = null
            try {
                archivos(fuente, repo).firstOrNull { "mmproj" in it.optString("path").lowercase() && it.optString("path").endsWith(".gguf") }?.let {
                    dests.add(urlHf(repo, it.optString("path")) to destino(repo, it.optString("path"))); mm = dests.last().second
                    trabajos[jid]?.put("title", "$repo/$fichero + proyector de vision")
                }
            } catch (_: Exception) {}
            ejecutar(jid, dests, 0) { registrar(dests[0].second, fuente, repo, tipo, mm?.path) }
        }, "dl-$jid").apply { isDaemon = true }.start()
        return jid
    }

    private fun ejecutar(jid: String, ficheros: List<Pair<String, File>>, estimado: Long, alTerminar: () -> JSONObject) {
        val t = trabajos[jid]!!
        try {
            t.put("total", estimado)
            var base = 0L
            for ((url, dest) in ficheros) {
                t.put("status", "descargando ${dest.name}")
                if (!dest.exists()) bajar(url, dest, jid) { hecho, total -> t.put("done", base + hecho); if (base + total > t.optLong("total")) t.put("total", base + total) }
                base += dest.length(); t.put("done", base)
            }
            val e = alTerminar()
            autoactivar(e)
            t.put("status", "completado"); t.put("entry", e)
            log.info("Descarga completada: ${t.optString("title")}")
        } catch (e: InterruptedException) {
            t.put("status", "cancelado")
        } catch (e: Exception) {
            t.put("status", "error"); t.put("error", e.message ?: e.javaClass.simpleName)
            log.error("Descarga ${t.optString("title")} fallida: ${e.message}")
        }
    }

    /** Descarga con reanudacion (.part + Range) y avance. */
    private fun bajar(url: String, dest: File, jid: String, avance: (Long, Long) -> Unit) {
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        var intentos = 0
        while (true) {
            try {
                val ya = if (part.exists()) part.length() else 0L
                val c = URL(url).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true
                c.connectTimeout = 20000; c.readTimeout = 60000
                c.setRequestProperty("User-Agent", "AgenteIA/$VERSION")
                n.config.texto("models.huggingface_token").takeIf { it.isNotEmpty() && "huggingface.co" in url }?.let { c.setRequestProperty("Authorization", "Bearer $it") }
                if (ya > 0) c.setRequestProperty("Range", "bytes=$ya-")
                val cod = c.responseCode
                if (cod == 416) { part.renameTo(dest); return }
                if (cod >= 400) throw RuntimeException("HTTP $cod en $url")
                val reanuda = cod == 206
                val total = (if (reanuda) ya else 0L) + c.contentLengthLong.coerceAtLeast(0)
                RandomAccessFile(part, "rw").use { raf ->
                    if (reanuda) raf.seek(ya) else raf.setLength(0)
                    var hecho = if (reanuda) ya else 0L
                    val buf = ByteArray(1 shl 16)
                    c.inputStream.use { ins ->
                        while (true) {
                            if (jid in cancelados) throw InterruptedException()
                            val k = ins.read(buf); if (k < 0) break
                            raf.write(buf, 0, k); hecho += k
                            avance(hecho, total)
                        }
                    }
                }
                if (!part.renameTo(dest)) throw RuntimeException("no se pudo mover ${part.name}")
                return
            } catch (e: InterruptedException) { throw e } catch (e: Exception) {
                if (++intentos >= 5) throw e
                Thread.sleep(2000L * intentos)
            }
        }
    }

    // ------------------------------------------------------------ catalogo
    fun registrar(f: File, fuente: String = "local", repo: String = "", tipo: String = "", mmproj: String? = null,
                  id: String = "", nombre: String = "", extra: JSONObject? = null): JSONObject {
        val lower = f.name.lowercase()
        val kind = tipo.ifEmpty { if ("embed" in lower) "embed" else if ("mmproj" in lower) "projector" else "llm" }
        var mm = mmproj
        if (mm == null && kind == "llm") mm = f.parentFile?.listFiles()?.firstOrNull { it != f && it.name.lowercase().endsWith(".gguf") && "mmproj" in it.name.lowercase() }?.path
        val e = jo("id" to id.ifEmpty { slug(f.nameWithoutExtension) }, "name" to nombre.ifEmpty { f.nameWithoutExtension }, "kind" to kind,
            "format" to if (lower.endsWith(".gguf")) "gguf" else f.extension, "path" to f.path, "mmproj" to mm, "vision" to (mm != null),
            "size" to f.length(), "source" to fuente, "repo" to repo, "added" to ahora(), "meta" to JSONObject())
        extra?.keys()?.forEach { e.put(it, extra.get(it)) }
        if (mm != null) e.put("vision", true)
        synchronized(this) { catalogo[e.getString("id")] = e; guardar() }
        return e
    }

    private fun slug(s: String) = Texto.normalizar(s).replace(Regex("[^a-z0-9.]+"), "-").trim('-').take(60)

    /** El primer modelo de texto que se descarga pasa a ser el activo (y el primer embeddings, el de embeddings). */
    private fun autoactivar(e: JSONObject) {
        if (e.optString("kind") == "llm" && obtener(n.config.texto("llm.default_model")) == null && !n.config.texto("llm.default_model").startsWith("freellmapi:")) {
            n.config.poner("llm.default_model", e.optString("id"))
        }
        if (e.optString("kind") == "llm" && n.config.texto("llm.default_model").startsWith("freellmapi:") && obtener(n.config.texto("freellmapi.previo")) == null) {
            n.config.poner("freellmapi.previo", e.optString("id"))
        }
    }

    fun activar(id: String): JSONObject {
        val e = obtener(id) ?: falla(400, "Modelo desconocido: $id")
        when (e.optString("kind")) {
            "llm" -> n.config.poner("llm.default_model", id)
            "embed" -> n.config.poner("memory.embed_model", id)
            else -> falla(400, "Tipo '${e.optString("kind")}' no activable")
        }
        n.motor.parar()
        return e
    }

    fun borrar(id: String, ficheros: Boolean) {
        val e = synchronized(this) { catalogo.remove(id).also { guardar() } } ?: return
        if (n.config.texto("llm.default_model") == id) { n.motor.parar(); n.config.poner("llm.default_model", "") }
        if (ficheros && e.optString("path").startsWith(dir.path)) {
            File(e.optString("path")).delete()
            e.optString("mmproj").takeIf { it.isNotEmpty() && it != "null" && lista().none { o -> o.optString("mmproj") == it } }?.let { File(it).delete() }
        }
    }

    fun importar(ruta: String, copiar: Boolean, tipo: String): JSONObject {
        var f = File(ruta)
        if (!f.exists()) falla(404, "No existe: $ruta")
        if (copiar) { val d = File(dir, "local/${f.name}"); d.parentFile?.mkdirs(); f.copyTo(d, true); f = d }
        return registrar(f, "local", tipo = tipo)
    }

    /** Registra los GGUF que esten en datos/models y no figuren en el catalogo (copiados a mano o descargas viejas). */
    private fun autorregistrar() {
        val conocidos = catalogo.values.flatMap { listOf(it.optString("path"), it.optString("mmproj")) }.toSet()
        dir.walkTopDown().filter { it.isFile && it.name.lowercase().endsWith(".gguf") && it.path !in conocidos && "mmproj" !in it.name.lowercase() }.forEach { f ->
            val r = recs.firstOrNull { it.optString("repo").replace("/", "__") == f.parentFile?.name && File(it.optString("file")).name == f.name }
            try {
                if (r != null) autoactivar(registrar(f, "huggingface", r.optString("repo"), r.optString("kind"), null, r.optString("id"), r.optString("name"),
                    jo("vision" to r.optBoolean("vision"), "reasoning" to r.optBoolean("reasoning"))))
                else registrar(f)
            } catch (e: Exception) { log.aviso("No se pudo registrar ${f.name}: ${e.message}") }
        }
    }

    // ------------------------------------------------------------ busqueda en Hugging Face
    private fun getJson(url: String): Any {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "AgenteIA/$VERSION")
        if (c.responseCode >= 400) throw RuntimeException("HTTP ${c.responseCode}")
        return org.json.JSONTokener(c.inputStream.bufferedReader().readText()).nextValue()
    }

    fun buscar(fuente: String, q: String, tipo: String): List<JSONObject> {
        if (fuente != "huggingface") noPortado("búsqueda en $fuente")
        val filtro = if (tipo == "embed") "&filter=sentence-similarity" else ""
        val a = getJson("https://huggingface.co/api/models?search=${URLEncoder.encode(q + " gguf", "UTF-8")}&limit=30&sort=downloads$filtro") as JSONArray
        return a.objetos().map { jo("id" to it.optString("id"), "repo" to it.optString("id"), "name" to it.optString("id"),
            "downloads" to it.optInt("downloads"), "likes" to it.optInt("likes"), "source" to "huggingface", "tags" to it.optJSONArray("tags")) }
    }

    fun archivos(fuente: String, repo: String): List<JSONObject> {
        if (fuente != "huggingface") noPortado("ficheros de $fuente")
        val a = getJson("https://huggingface.co/api/models/$repo/tree/main?recursive=true") as JSONArray
        return a.objetos().filter { it.optString("type") == "file" }.map { jo("path" to it.optString("path"), "size" to it.optLong("size"),
            "url" to urlHf(repo, it.optString("path"))) }
    }
}
