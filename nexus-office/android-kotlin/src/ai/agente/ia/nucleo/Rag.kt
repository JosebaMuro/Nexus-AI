package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.ln

/*
 * Biblioteca RAG (nexus/rag): documentos troceados en fragmentos con indice BM25, lectores de formatos de oficina,
 * PDF y comprimidos sin dependencias, URL -> documento, rastreos de sitios por lotes reanudables y grafo de
 * conocimiento del dominio (conceptos, afirmaciones y temas) que se puede dar a un agente.
 */

/** Lectores de documentos: devuelven el texto por paginas (o secciones). */
object Lectores {
    val DOCUMENTOS = setOf("pdf", "docx", "odt", "odp", "ods", "pptx", "xlsx", "epub", "rtf", "html", "htm", "xhtml", "txt", "md",
        "markdown", "csv", "tsv", "json", "xml", "yaml", "yml", "ini", "toml", "log", "py", "kt", "java", "js", "ts", "c", "h", "cpp",
        "hpp", "cs", "go", "rs", "rb", "php", "sh", "bat", "ps1", "sql", "css", "scss", "swift", "dart", "lua", "r", "m", "tex", "srt", "vtt")
    val COMPRIMIDOS = listOf("zip", "tar", "tar.gz", "tgz", "gz")

    fun extension(nombre: String): String {
        val n = nombre.lowercase()
        if (n.endsWith(".tar.gz")) return "tar.gz"
        return n.substringAfterLast('.', "")
    }

    fun admitido(nombre: String): Boolean = extension(nombre).let { it in DOCUMENTOS || it in COMPRIMIDOS }
    fun esComprimido(nombre: String): Boolean = extension(nombre) in COMPRIMIDOS

    fun leer(nombre: String, datos: ByteArray): List<String> = when (extension(nombre)) {
        "pdf" -> Pdf.paginas(datos)
        "docx" -> listOf(xmlATexto(entrada(datos, "word/document.xml") ?: ""))
        "odt", "odp", "ods" -> listOf(xmlATexto(entrada(datos, "content.xml") ?: ""))
        "pptx" -> entradas(datos) { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
            .sortedBy { it.first.filter(Char::isDigit).toIntOrNull() ?: 0 }.map { xmlATexto(String(it.second)) }
        "xlsx" -> {
            val compartidas = Regex("<si>(.*?)</si>", RegexOption.DOT_MATCHES_ALL).findAll(entrada(datos, "xl/sharedStrings.xml") ?: "")
                .map { xmlATexto(it.groupValues[1]) }.toList()
            entradas(datos) { it.startsWith("xl/worksheets/sheet") }.sortedBy { it.first }.map { (_, b) ->
                Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(String(b)).joinToString("\n") { fila ->
                    Regex("<c([^>]*)>(?:<f>.*?</f>)?<v>(.*?)</v>", RegexOption.DOT_MATCHES_ALL).findAll(fila.groupValues[1]).joinToString(" | ") { c ->
                        if ("t=\"s\"" in c.groupValues[1]) compartidas.getOrElse(c.groupValues[2].toIntOrNull() ?: -1) { "" } else c.groupValues[2]
                    }
                }
            }
        }
        "epub" -> entradas(datos) { it.endsWith(".xhtml") || it.endsWith(".html") || it.endsWith(".htm") }.sortedBy { it.first }
            .map { Web.htmlATexto(String(it.second)) }.filter { it.isNotBlank() }
        "rtf" -> listOf(rtfATexto(String(datos, Charsets.ISO_8859_1)))
        "html", "htm", "xhtml" -> listOf(Web.htmlATexto(decodificar(datos)))
        else -> listOf(decodificar(datos))
    }

    fun decodificar(b: ByteArray): String {
        val t = String(b, Charsets.UTF_8)
        return if (t.count { it == '\uFFFD' } > t.length / 50 + 2) String(b, Charsets.ISO_8859_1) else t
    }

    fun xmlATexto(x: String): String = Web.desescapar(x
        .replace(Regex("</(w:p|text:p|text:h|a:p|p|h\\d|li|tr)>"), "\n")
        .replace(Regex("<(w:tab|text:tab)[^>]*/>"), "\t")
        .replace(Regex("<[^>]+>"), ""))
        .replace(Regex("[ \t]+"), " ").replace(Regex("\n\\s*\n+"), "\n\n").trim()

    private fun rtfATexto(r: String): String {
        var t = r.replace(Regex("\\\\'([0-9a-fA-F]{2})")) { it.groupValues[1].toInt(16).toChar().toString() }
        t = t.replace(Regex("\\\\par[d]?\\b"), "\n").replace(Regex("\\{\\\\\\*[^{}]*\\}"), "")
        t = t.replace(Regex("\\\\[a-zA-Z]+-?\\d* ?"), "").replace(Regex("[{}]"), "")
        return t.replace(Regex("\n\\s*\n+"), "\n\n").trim()
    }

    private fun entrada(zip: ByteArray, nombre: String): String? = entradas(zip) { it == nombre }.firstOrNull()?.let { String(it.second) }

    fun entradas(zip: ByteArray, filtro: (String) -> Boolean): List<Pair<String, ByteArray>> {
        val out = ArrayList<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            var e: ZipEntry? = z.nextEntry
            while (e != null) {
                if (!e.isDirectory && filtro(e.name)) out.add(e.name to z.readBytes())
                e = z.nextEntry
            }
        }
        return out
    }

    /** Ficheros de un comprimido (zip, tar, tar.gz): (ruta, bytes). */
    fun desempaquetar(nombre: String, datos: ByteArray, max: Int = 2000): List<Pair<String, ByteArray>> = when (extension(nombre)) {
        "zip" -> entradas(datos) { true }.take(max)
        "tar" -> tar(datos, max)
        "tar.gz", "tgz" -> tar(GZIPInputStream(ByteArrayInputStream(datos)).readBytes(), max)
        "gz" -> listOf(nombre.removeSuffix(".gz") to GZIPInputStream(ByteArrayInputStream(datos)).readBytes())
        else -> throw IllegalArgumentException("formato de comprimido no admitido (usa zip, tar o tar.gz)")
    }

    private fun tar(b: ByteArray, max: Int): List<Pair<String, ByteArray>> {
        val out = ArrayList<Pair<String, ByteArray>>()
        var i = 0
        while (i + 512 <= b.size && out.size < max) {
            val nombre = String(b, i, 100).trimEnd('\u0000')
            if (nombre.isEmpty()) break
            val prefijo = String(b, i + 345, 155).trimEnd('\u0000')
            val tam = String(b, i + 124, 12).trim('\u0000', ' ').toLongOrNull(8)?.toInt() ?: 0
            val tipo = b[i + 156].toInt().toChar()
            if (tipo == '0' || tipo == '\u0000') out.add((if (prefijo.isNotEmpty()) "$prefijo/$nombre" else nombre) to b.copyOfRange(i + 512, minOf(b.size, i + 512 + tam)))
            i += 512 + (tam + 511) / 512 * 512
        }
        return out
    }
}

/** Texto de un PDF sin bibliotecas: objetos (tambien en /ObjStm), paginas en orden, fuentes con su CMap ToUnicode
 *  y operadores de texto Tj, TJ, ' y ". Si la estructura no se entiende, se leen todos los flujos de texto. */
object Pdf {
    private class Obj(val dic: String, val flujo: ByteArray?)
    private class Fuente(val mapa: Map<Int, String>, val bytes: Int)

    fun paginas(b: ByteArray): List<String> {
        val objs = objetos(b)
        val fuentes = HashMap<Int, Fuente?>()
        fun fuente(id: Int): Fuente? = fuentes.getOrPut(id) {
            val f = objs[id] ?: return@getOrPut null
            val tu = Regex("/ToUnicode\\s+(\\d+)\\s+0\\s+R").find(f.dic)?.groupValues?.get(1)?.toInt() ?: return@getOrPut null
            objs[tu]?.flujo?.let { cmap(String(it, Charsets.ISO_8859_1)) }
        }
        fun resolver(t: String, clave: String): String? {   // valor de /Clave: diccionario en linea o referencia
            val i = t.indexOf("/$clave"); if (i < 0) return null
            val resto = t.substring(i + clave.length + 1).trimStart()
            Regex("^(\\d+)\\s+0\\s+R").find(resto)?.let { return objs[it.groupValues[1].toInt()]?.dic }
            if (resto.startsWith("<<")) { var nv = 0; var j = 0
                while (j < resto.length - 1) { if (resto.startsWith("<<", j)) { nv++; j += 2; continue }; if (resto.startsWith(">>", j)) { nv--; j += 2; if (nv == 0) return resto.substring(0, j); continue }; j++ }
            }
            return null
        }
        // paginas en orden: arbol /Pages -> /Kids
        val orden = ArrayList<Int>()
        fun recorrer(id: Int, prof: Int) {
            val o = objs[id] ?: return
            if (prof > 30) return
            if (Regex("/Type\\s*/Page\\b").containsMatchIn(o.dic)) { orden.add(id); return }
            Regex("/Kids\\s*\\[([^]]*)]").find(o.dic)?.groupValues?.get(1)?.let { k -> Regex("(\\d+)\\s+0\\s+R").findAll(k).forEach { recorrer(it.groupValues[1].toInt(), prof + 1) } }
        }
        objs.entries.firstOrNull { Regex("/Type\\s*/Catalog").containsMatchIn(it.value.dic) }?.value?.dic?.let { c ->
            Regex("/Pages\\s+(\\d+)\\s+0\\s+R").find(c)?.groupValues?.get(1)?.toInt()?.let { recorrer(it, 0) } }
        val out = ArrayList<String>()
        for (pid in orden) {
            val pg = objs[pid]!!.dic
            val recursos = resolver(pg, "Resources") ?: ""
            val nombres = HashMap<String, Fuente?>()
            resolver(recursos, "Font")?.let { fd -> Regex("/([\\w.+-]+)\\s+(\\d+)\\s+0\\s+R").findAll(fd).forEach { nombres[it.groupValues[1]] = fuente(it.groupValues[2].toInt()) } }
            val contenidos = Regex("/Contents\\s*(\\[[^]]*]|\\d+\\s+0\\s+R)").find(pg)?.groupValues?.get(1) ?: continue
            val flujo = Regex("(\\d+)\\s+0\\s+R").findAll(contenidos).mapNotNull { objs[it.groupValues[1].toInt()]?.flujo }
                .joinToString("\n") { String(it, Charsets.ISO_8859_1) }
            out.add(texto(flujo, nombres))
        }
        if (out.any { it.isNotBlank() }) return out
        // estructura no reconocida: todos los flujos con texto, con las CMap que haya
        return objs.values.mapNotNull { it.flujo }.map { texto(String(it, Charsets.ISO_8859_1), emptyMap()) }.filter { it.isNotBlank() }
    }

    private fun objetos(b: ByteArray): Map<Int, Obj> {
        val crudo = String(b, Charsets.ISO_8859_1)
        val objs = HashMap<Int, Obj>()
        val re = Regex("(\\d+)\\s+(\\d+)\\s+obj\\b")
        var m = re.find(crudo)
        while (m != null) {
            val id = m.groupValues[1].toInt()
            val ini = m.range.last + 1
            val fin = crudo.indexOf("endobj", ini).takeIf { it >= 0 } ?: crudo.length
            val cuerpo = crudo.substring(ini, fin)
            val s = cuerpo.indexOf("stream")
            if (s >= 0 && cuerpo.substring(0, s).contains("<<")) {
                val dic = cuerpo.substring(0, s)
                var a = ini + s + 6
                if (a < crudo.length && crudo[a] == '\r') a++
                if (a < crudo.length && crudo[a] == '\n') a++
                val largo = Regex("/Length\\s+(\\d+)(?!\\s+0\\s+R)").find(dic)?.groupValues?.get(1)?.toIntOrNull()
                val z = if (largo != null && a + largo <= b.size && crudo.startsWith("endstream", (a + largo).let { e -> var k = e; while (k < crudo.length && crudo[k].isWhitespace()) k++; k })) a + largo
                        else crudo.indexOf("endstream", a).takeIf { it >= 0 } ?: fin
                var datos = b.copyOfRange(a, maxOf(a, z))
                if ("/FlateDecode" in dic) datos = inflar(datos) ?: ByteArray(0)
                objs[id] = Obj(dic, datos)
                if (Regex("/Type\\s*/ObjStm").containsMatchIn(dic)) {   // objetos comprimidos (PDF 1.5+)
                    val txt = String(datos, Charsets.ISO_8859_1)
                    val nObj = Regex("/N\\s+(\\d+)").find(dic)?.groupValues?.get(1)?.toInt() ?: 0
                    val primero = Regex("/First\\s+(\\d+)").find(dic)?.groupValues?.get(1)?.toInt() ?: 0
                    val nums = txt.take(primero).trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
                    for (k in 0 until minOf(nObj, nums.size / 2)) {
                        val o1 = primero + nums[2 * k + 1]; val o2 = if (k + 1 < nums.size / 2) primero + nums[2 * k + 3] else txt.length
                        if (o1 in 0..txt.length && o2 in o1..txt.length) objs.putIfAbsent(nums[2 * k], Obj(txt.substring(o1, o2), null))
                    }
                }
                m = re.find(crudo, maxOf(z, ini))
            } else {
                objs[id] = Obj(cuerpo, null)
                m = re.find(crudo, fin)
            }
        }
        return objs
    }

    /** CMap ToUnicode: codigo -> texto (bfchar y bfrange) y bytes por codigo. */
    private fun cmap(t: String): Fuente {
        val mapa = HashMap<Int, String>()
        fun uni(h: String): String { val sb = StringBuilder(); h.chunked(4).forEach { c -> c.toIntOrNull(16)?.let { sb.appendCodePoint(it) } }; return sb.toString() }
        val bytes = Regex("begincodespacerange\\s*<([0-9A-Fa-f]+)>").find(t)?.groupValues?.get(1)?.length?.div(2) ?: 1
        Regex("beginbfchar(.*?)endbfchar", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach { b ->
            Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]*)>").findAll(b.groupValues[1]).forEach { mapa[it.groupValues[1].toInt(16)] = uni(it.groupValues[2]) } }
        Regex("beginbfrange(.*?)endbfrange", RegexOption.DOT_MATCHES_ALL).findAll(t).forEach { b ->
            Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*(<[0-9A-Fa-f]*>|\\[[^]]*])").findAll(b.groupValues[1]).forEach { r ->
                val a = r.groupValues[1].toInt(16); val z = r.groupValues[2].toInt(16)
                if (z - a > 5000) return@forEach
                val d = r.groupValues[3]
                if (d.startsWith("[")) Regex("<([0-9A-Fa-f]*)>").findAll(d).forEachIndexed { i, x -> mapa[a + i] = uni(x.groupValues[1]) }
                else { val h = d.trim('<', '>'); val base = h.takeLast(4).toIntOrNull(16) ?: return@forEach; val pre = uni(h.dropLast(4))
                    for (c in a..z) mapa[c] = pre + String(Character.toChars(base + c - a)) }
            } }
        return Fuente(mapa, bytes)
    }

    private fun inflar(d: ByteArray): ByteArray? = try {
        val inf = Inflater(); inf.setInput(d)
        val out = ByteArrayOutputStream(); val buf = ByteArray(16384)
        while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; out.write(buf, 0, n) }
        out.toByteArray()
    } catch (_: Exception) { null }

    private fun decodificar(bytes: List<Int>, f: Fuente?): String {
        if (f == null || f.mapa.isEmpty()) {
            // CID de 2 bytes sin CMap: solo se aprovecha si parece Unicode
            return if (bytes.size % 2 == 0 && bytes.size > 1 && bytes.withIndex().all { (k, v) -> k % 2 == 1 || v == 0 })
                bytes.chunked(2).map { (it[0] * 256 + it.getOrElse(1) { 0 }).toChar() }.joinToString("")
            else bytes.map { it.toChar() }.joinToString("")
        }
        val sb = StringBuilder()
        if (f.bytes >= 2) bytes.chunked(2).forEach { c -> val cod = c[0] * 256 + c.getOrElse(1) { 0 }; sb.append(f.mapa[cod] ?: "") }
        else bytes.forEach { sb.append(f.mapa[it] ?: it.toChar().toString()) }
        return sb.toString()
    }

    private fun texto(c: String, fuentes: Map<String, Fuente?>): String {
        if ("BT" !in c) return ""
        val sb = StringBuilder()
        var actual: Fuente? = null
        var i = 0
        while (i < c.length) {
            val ch = c[i]
            when {
                ch == '/' -> {   // nombre: si le sigue "<tam> Tf" cambia la fuente
                    val m = Regex("^/([\\w.+-]+)\\s+[-\\d.]+\\s+Tf").find(c.substring(i, minOf(c.length, i + 80)))
                    if (m != null) { actual = fuentes[m.groupValues[1]]; i += m.value.length; continue }
                }
                ch == '(' -> { val (s, j) = literal(c, i); sb.append(decodificar(s.map { it.code and 0xff }, actual)); i = j; continue }
                ch == '<' && i + 1 < c.length && c[i + 1] != '<' -> {
                    val j = c.indexOf('>', i); if (j < 0) break
                    val hex = c.substring(i + 1, j).filter { it.isLetterOrDigit() }
                    if (hex.length >= 2) sb.append(decodificar(hex.chunked(2).mapNotNull { it.toIntOrNull(16) }, actual))
                    i = j + 1; continue
                }
                ch == '[' -> {}
                ch == ']' -> {}
                c.startsWith("ET", i) && (i + 2 >= c.length || !c[i + 2].isLetter()) && (i == 0 || !c[i - 1].isLetter()) -> sb.append('\n')
                (c.startsWith("Td", i) || c.startsWith("TD", i)) && (i == 0 || !c[i - 1].isLetter()) -> {
                    // un desplazamiento solo horizontal (x 0 Td) sigue en la misma linea: es interletraje, no un salto
                    val ty = Regex("(-?[\\d.]+)\\s+(-?[\\d.]+)\\s*$").find(c.substring(maxOf(0, i - 40), i))?.groupValues?.get(2)?.toDoubleOrNull() ?: 1.0
                    if (ty != 0.0) sb.append('\n')
                }
                c.startsWith("T*", i) && (i == 0 || !c[i - 1].isLetter()) -> sb.append('\n')
                (c.startsWith("TJ", i) || c.startsWith("Tj", i)) && (i == 0 || !c[i - 1].isLetter()) -> {}
            }
            // separacion grande dentro de TJ ([(Hola) -250 (mundo)]): es un espacio
            if (ch == '-' || ch.isDigit()) {
                val m = Regex("^-?\\d+\\.?\\d*").find(c.substring(i, minOf(c.length, i + 12)))
                if (m != null) { if ((m.value.toDoubleOrNull() ?: 0.0) < -180 && sb.isNotEmpty() && sb.last() != ' ') sb.append(' '); i += m.value.length; continue }
            }
            i++
        }
        return sb.toString().replace(Regex("[ \t]+"), " ").replace(Regex("\n\\s*\n+"), "\n").trim()
    }

    private fun literal(c: String, desde: Int): Pair<String, Int> {
        val sb = StringBuilder(); var i = desde + 1; var nivel = 1
        while (i < c.length && nivel > 0) {
            val ch = c[i]
            when (ch) {
                '\\' -> {
                    i++; if (i >= c.length) break
                    when (val e = c[i]) {
                        'n' -> sb.append('\n'); 'r' -> {}; 't' -> sb.append('\t'); 'b', 'f' -> {}
                        in '0'..'7' -> { var o = e.toString(); while (o.length < 3 && i + 1 < c.length && c[i + 1] in '0'..'7') { i++; o += c[i] }; sb.append(o.toInt(8).toChar()) }
                        '\n' -> {}
                        else -> sb.append(e)
                    }
                }
                '(' -> { nivel++; sb.append(ch) }
                ')' -> { nivel--; if (nivel > 0) sb.append(ch) }
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString() to i
    }
}

class Rag(private val n: Nucleo) {
    private val log = Log("rag")
    private val db = n.db
    val dir = File(n.plataforma.datos, "rag").apply { mkdirs() }
    private val ficheros = File(dir, "ficheros").apply { mkdirs() }
    private val conocimiento = File(dir, "conocimiento").apply { mkdirs() }

    init {
        db.ejecutar("CREATE TABLE IF NOT EXISTS rag_docs (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, kind TEXT, source TEXT, path TEXT, pages INTEGER, chunks INTEGER, added REAL, agent TEXT NOT NULL DEFAULT '', meta TEXT)")
        db.ejecutar("CREATE TABLE IF NOT EXISTS rag_chunks (id INTEGER PRIMARY KEY AUTOINCREMENT, doc_id INTEGER, page INTEGER, text TEXT)")
        db.ejecutar("CREATE INDEX IF NOT EXISTS rag_chunks_doc ON rag_chunks(doc_id)")
    }

    // ------------------------------------------------------------ indice BM25 en memoria (se rehace al cambiar)
    private class Indice(val docs: Map<Long, IntArray>, val terminos: Map<String, Map<Long, Int>>, val largos: Map<Long, Int>, val medio: Double)
    @Volatile private var indice: Indice? = null
    private fun invalidar() { indice = null }

    @Synchronized private fun indice(): Indice {
        indice?.let { return it }
        val terminos = HashMap<String, HashMap<Long, Int>>()
        val largos = HashMap<Long, Int>()
        for (f in db.consulta("SELECT id, text FROM rag_chunks")) {
            val id = f.ent("id")
            val tk = Texto.tokens(f.txt("text")).filter { it.length > 1 && it !in Texto.STOP }
            largos[id] = tk.size
            for (t in tk) terminos.getOrPut(raiz(t)) { HashMap() }.merge(id, 1, Int::plus)
        }
        val medio = if (largos.isEmpty()) 1.0 else largos.values.average().coerceAtLeast(1.0)
        return Indice(emptyMap(), terminos, largos, medio).also { indice = it }
    }

    /** Raiz aproximada (plurales y genero en espanol e ingles) para que "facturas" encuentre "factura". */
    private fun raiz(t: String): String = when {
        t.length > 5 && t.endsWith("es") -> t.dropLast(2)
        t.length > 4 && (t.endsWith("s") || t.endsWith("a") || t.endsWith("o")) -> t.dropLast(1)
        else -> t
    }

    // ------------------------------------------------------------ consultas
    private fun docJson(f: Map<String, Any?>): JSONObject = jo("id" to f.ent("id"), "title" to f.txt("title"), "kind" to f.txt("kind"),
        "source" to f.txt("source"), "pages" to f.ent("pages"), "chunks" to f.ent("chunks"), "added" to f.num("added"),
        "agent" to f.txt("agent"), "meta" to (try { JSONObject(f.txt("meta").ifEmpty { "{}" }) } catch (_: Exception) { JSONObject() }))

    fun lista(agente: String? = null): List<JSONObject> =
        (if (agente == null) db.consulta("SELECT * FROM rag_docs ORDER BY id DESC") else db.consulta("SELECT * FROM rag_docs WHERE agent=? ORDER BY id DESC", agente)).map(::docJson)

    fun doc(id: Long): JSONObject? = db.uno("SELECT * FROM rag_docs WHERE id=?", id)?.let(::docJson)

    fun estadisticas(): JSONObject {
        val d = db.uno("SELECT COUNT(*) AS n FROM rag_docs")?.ent("n") ?: 0
        val c = db.uno("SELECT COUNT(*) AS n FROM rag_chunks")?.ent("n") ?: 0
        val por = JSONObject()
        db.consulta("SELECT agent, COUNT(*) AS n FROM rag_docs GROUP BY agent").forEach { por.put(it.txt("agent"), it.ent("n")) }
        return jo("documents" to d, "chunks" to c, "by_scope" to por)
    }

    /** Fragmentos mas relevantes. agente: solo su biblioteca y la general (null = todo). */
    fun buscar(q: String, k: Int = 6, agente: String? = null): List<JSONObject> {
        val ix = indice()
        val qt = Texto.tokens(q).filter { it.length > 1 && it !in Texto.STOP }.map(::raiz).distinct()
        if (qt.isEmpty() && !n.embeddings.activo()) return emptyList()
        val total = ix.largos.size.coerceAtLeast(1)
        val puntos = HashMap<Long, Double>()
        for (t in qt) {
            val post = ix.terminos[t] ?: continue
            val idf = ln(1 + (total - post.size + 0.5) / (post.size + 0.5))
            for ((id, tf) in post) {
                val l = ix.largos[id] ?: 1
                puntos.merge(id, idf * tf * 2.2 / (tf + 1.2 * (0.25 + 0.75 * l / ix.medio)), Double::plus)
            }
        }
        // con modelo de embeddings: busqueda hibrida (BM25 + significado) sobre los vectores ya calculados
        var orden = puntos.entries.sortedByDescending { it.value }.map { it.key to it.value }
        val emb = n.embeddings
        if (emb.activo()) emb.vector(q)?.let { qv ->
            val maxB = orden.firstOrNull()?.second ?: 1.0
            val sem = HashMap<Long, Double>()
            val candidatos = if (orden.size >= k) orden.take(60).map { it.first } else db.consulta("SELECT ref FROM vectores WHERE tipo='chunk'").map { it.ent("ref") }
            for (id in candidatos) emb.guardado("chunk", id)?.let { sem[id] = Embeddings.coseno(qv, it) }
            if (sem.isNotEmpty()) orden = (puntos.keys + sem.keys).toSet().map { id -> id to (0.45 * (puntos[id] ?: 0.0) / maxB + 0.55 * (sem[id] ?: 0.0)) * 10 }
                .sortedByDescending { it.second }
        }
        if (orden.isEmpty()) return emptyList()
        val docs = HashMap<Long, Map<String, Any?>>()
        val out = ArrayList<JSONObject>()
        for ((id, sc) in orden) {
            val c = db.uno("SELECT doc_id, page, text FROM rag_chunks WHERE id=?", id) ?: continue
            val d = docs.getOrPut(c.ent("doc_id")) { db.uno("SELECT id, title, agent, source FROM rag_docs WHERE id=?", c.ent("doc_id")) ?: emptyMap() }
            if (d.isEmpty()) continue
            if (agente != null && d.txt("agent").isNotEmpty() && d.txt("agent") != agente) continue
            out.add(jo("doc_id" to d.ent("id"), "title" to d.txt("title"), "source" to d.txt("source"), "page" to c.ent("page"),
                "text" to c.txt("text"), "score" to redondeo(sc, 3), "agent" to d.txt("agent")))
            if (out.size >= k) break
        }
        return out
    }

    fun borrar(id: Long) {
        val d = db.uno("SELECT path FROM rag_docs WHERE id=?", id)
        d?.txt("path")?.takeIf { it.isNotEmpty() }?.let { File(it).delete() }
        db.ejecutar("DELETE FROM rag_chunks WHERE doc_id=?", id)
        db.ejecutar("DELETE FROM rag_docs WHERE id=?", id)
        invalidar()
    }

    fun mover(id: Long, agente: String) {
        db.ejecutar("UPDATE rag_docs SET agent=? WHERE id=?", agente, id)
        invalidar()
    }

    fun fichero(id: Long): File? = db.uno("SELECT path FROM rag_docs WHERE id=?", id)?.txt("path")?.let { File(it) }?.takeIf { it.isFile }

    // ------------------------------------------------------------ ingesta
    private fun trocear(paginas: List<String>, tam: Int = 1100, solape: Int = 160): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        paginas.forEachIndexed { p, texto0 ->
            val texto = texto0.replace(Regex("[ \t]+"), " ").trim()
            var i = 0
            while (i < texto.length) {
                var fin = minOf(texto.length, i + tam)
                if (fin < texto.length) {   // corta en un final de frase o de linea si lo hay cerca
                    val corte = maxOf(texto.lastIndexOf(". ", fin), texto.lastIndexOf('\n', fin))
                    if (corte > i + tam / 2) fin = corte + 1
                }
                val trozo = texto.substring(i, fin).trim()
                if (trozo.length > 20) out.add((p + 1) to trozo)
                if (fin >= texto.length) break
                i = maxOf(i + 1, fin - solape)
            }
        }
        return out
    }

    /** Guarda un documento ya leido (paginas de texto) y aprende sus conceptos en el grafo de su ambito. */
    fun guardar(titulo: String, tipo: String, fuente: String, paginas: List<String>, agente: String = "", meta: JSONObject = JSONObject(),
                original: Pair<String, ByteArray>? = null): JSONObject {
        val trozos = trocear(paginas)
        if (trozos.isEmpty()) throw IllegalArgumentException("no se ha podido extraer texto del documento")
        val texto = paginas.joinToString("\n")
        if (!meta.has("summary")) meta.put("summary", resumen(texto))
        meta.put("words", Texto.tokens(texto).size)
        val id = db.transaccion {
            val id = db.insertar("INSERT INTO rag_docs(title, kind, source, path, pages, chunks, added, agent, meta) VALUES(?,?,?,?,?,?,?,?,?)",
                titulo, tipo, fuente, "", paginas.size, trozos.size, ahora(), agente, meta.toString())
            for ((p, t) in trozos) db.ejecutar("INSERT INTO rag_chunks(doc_id, page, text) VALUES(?,?,?)", id, p, t)
            id
        }
        if (original != null) {
            val f = File(ficheros, "${id}_${original.first.replace(Regex("[^A-Za-z0-9._-]+"), "_").takeLast(80)}")
            f.writeBytes(original.second)
            db.ejecutar("UPDATE rag_docs SET path=? WHERE id=?", f.path, id)
        }
        invalidar()
        aprender(titulo, texto, agente)
        return doc(id)!!
    }

    private fun resumen(texto: String): String {
        val frases = texto.replace(Regex("\\s+"), " ").split(Regex("(?<=[.!?])\\s+")).filter { it.length in 30..400 }
        return frases.take(3).joinToString(" ").take(400)
    }

    /** Conceptos del documento como nodos del grafo enlazados al documento (aprendizaje de la biblioteca). */
    private fun aprender(titulo: String, texto: String, agente: String): Int {
        val conceptos = Texto.claves(texto, 12).filter { it.length > 4 }
        if (conceptos.isEmpty()) return 0
        val d = n.memoria.entidad(titulo.take(80), "documento", 1.5, "documento", agente)
        var nuevos = 0
        db.transaccion {
            for (c in conceptos) {
                val e = n.memoria.entidad(c, "concepto", 1.0, "concepto", agente)
                if (db.uno("SELECT id FROM relations WHERE src=? AND dst=? AND rel=?", d, e, "trata de") == null) {
                    db.ejecutar("INSERT INTO relations(src, dst, rel, weight, last_seen, scope) VALUES(?,?,?,?,?,?)", d, e, "trata de", 1.0, ahora(), agente)
                    nuevos++
                }
            }
        }
        n.difundir(jo("type" to "graph_update"))
        return nuevos
    }

    /** Un fichero subido: documento o comprimido (sus documentos se indexan y el resto queda en la carpeta de trabajo). */
    fun ingerirFichero(nombre: String, datos: ByteArray, agente: String = ""): JSONObject {
        if (!Lectores.admitido(nombre)) throw IllegalArgumentException("$nombre: formato no admitido")
        if (!Lectores.esComprimido(nombre)) {
            val ext = Lectores.extension(nombre)
            return guardar(nombre.substringBeforeLast('.'), ext, nombre, Lectores.leer(nombre, datos), agente, JSONObject(), nombre to datos)
        }
        val ficherosZip = Lectores.desempaquetar(nombre, datos)
        // la carpeta de trabajo esta dentro de Termux: los agentes la pueden abrir, compilar o ejecutar sin pedir permiso
        val carpeta = File(n.termux.home, "biblioteca/${nombre.substringBefore('.').replace(Regex("[^A-Za-z0-9._-]+"), "_")}-${System.currentTimeMillis() / 1000}")
        val paginas = ArrayList<String>()
        var indexados = 0
        for ((ruta, b) in ficherosZip) {
            val limpia = ruta.replace("\\", "/").split('/').filter { it.isNotEmpty() && it != ".." }.joinToString("/")
            if (limpia.isEmpty()) continue
            File(carpeta, limpia).apply { parentFile?.mkdirs(); writeBytes(b) }
            if (Lectores.extension(limpia) in Lectores.DOCUMENTOS && b.size < 20_000_000) {
                try {
                    Lectores.leer(limpia, b).filter { it.isNotBlank() }.forEach { paginas.add("[$limpia]\n$it") }
                    indexados++
                } catch (e: Exception) { log.aviso("no se pudo leer $limpia del comprimido: ${e.message}") }
            }
        }
        val meta = jo("files" to ficherosZip.size, "indexed" to indexados, "sandbox" to n.termux.vista(carpeta))
        if (paginas.isEmpty()) paginas.add("Comprimido $nombre con ${ficherosZip.size} ficheros en ${meta.getString("sandbox")}: " +
            ficherosZip.take(200).joinToString(", ") { it.first })
        return guardar(nombre, "zip", nombre, paginas, agente, meta, nombre to datos)
    }

    // ------------------------------------------------------------ web
    private val UA = "Mozilla/5.0 (Linux; Android) Agente IA"

    private fun descargar(url: String): Triple<String, String, String> {   // (url final, tipo, cuerpo)
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true; c.connectTimeout = 15000; c.readTimeout = 25000
        c.setRequestProperty("User-Agent", UA)
        if (c.responseCode >= 400) throw IllegalArgumentException("${c.responseCode} al descargar $url")
        val tipo = c.contentType ?: ""
        val b = c.inputStream.use { it.readNBytes(15_000_000) }
        val cs = Regex("charset=([\\w-]+)").find(tipo)?.groupValues?.get(1)
        val txt = if ("pdf" in tipo) String(b, Charsets.ISO_8859_1) else String(b, try { charset(cs ?: "UTF-8") } catch (_: Exception) { Charsets.UTF_8 })
        return Triple(c.url.toString(), tipo, txt)
    }

    private fun titulo(html: String, url: String): String =
        Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.let { Web.desescapar(it).trim().replace(Regex("\\s+"), " ") }
            ?.takeIf { it.isNotEmpty() } ?: url

    /** Peticion de la Biblioteca: una URL se lee, se archiva y se aprende (url_to_pdf de la edicion Python). */
    fun procesarUrl(url: String, agente: String = ""): JSONObject {
        val t0 = ahora()
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true; c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("User-Agent", UA)
        if (c.responseCode >= 400) throw IllegalArgumentException("${c.responseCode} al descargar $url")
        val tipo = c.contentType ?: ""
        val bytes = c.inputStream.use { it.readNBytes(30_000_000) }
        val final = c.url.toString()
        val esPdf = "pdf" in tipo || final.lowercase().endsWith(".pdf")
        val html = if (esPdf) "" else String(bytes, Charsets.UTF_8)
        val tit = if (esPdf) final.substringAfterLast('/').ifEmpty { final } else titulo(html, final)
        val secciones = if (esPdf) 0 else Regex("(?i)<h[1-3][^>]*>").findAll(html).count()
        val imagenes = if (esPdf) 0 else Regex("(?i)<img\\b").findAll(html).count()
        val paginas = if (esPdf) Pdf.paginas(bytes) else listOf(Web.htmlATexto(html))
        val antes = n.db.uno("SELECT COUNT(*) AS n FROM relations")?.ent("n") ?: 0
        val d = guardar(tit, if (esPdf) "pdf" else "web", final, paginas, agente, jo("url" to final), (if (esPdf) "documento.pdf" else "pagina.html") to bytes)
        val despues = n.db.uno("SELECT COUNT(*) AS n FROM relations")?.ent("n") ?: 0
        return jo("title" to tit, "url" to "/api/rag/${d.getLong("id")}/file", "source" to final, "pages" to d.getInt("pages"), "sections" to secciones,
            "words" to d.getJSONObject("meta").optInt("words"), "images_embedded" to imagenes, "rag_chunks" to d.getInt("chunks"),
            "learned" to (despues - antes), "seconds" to redondeo(ahora() - t0, 1), "summary" to d.getJSONObject("meta").optString("summary"), "doc" to d)
    }

    // ------------------------------------------------------------ rastreos por lotes
    private val trabajosF = File(dir, "rastreos.json")
    private val trabajos = ConcurrentHashMap<String, JSONObject>()
    private val enMarcha = ConcurrentHashMap.newKeySet<String>()
    private val pausar = ConcurrentHashMap.newKeySet<String>()

    init {
        leerTexto(trabajosF)?.let { t -> try { JSONObject(t).let { o -> o.keys().forEach { trabajos[it] = o.getJSONObject(it) } } } catch (_: Exception) {} }
        trabajos.values.forEach { if (it.optString("status") == "en curso") it.put("status", "interrumpido").put("reason", "la app se cerro durante el rastreo") }
    }

    @Synchronized private fun guardarTrabajos() = escribirAtomico(trabajosF, JSONObject(trabajos as Map<*, *>).toString())

    fun publico(j: JSONObject): JSONObject = j.copia().apply {
        remove("frontier"); remove("seen")
        put("pending", j.optJSONArray("frontier")?.length() ?: 0)
        put("running", j.optString("id") in enMarcha)
    }

    fun rastreos(): JSONArray = JSONArray(trabajos.values.sortedByDescending { it.optDouble("created") }.map(::publico))
    fun rastreo(id: String): JSONObject? = trabajos[id]

    fun nuevoRastreo(url: String, maxPaginas: Int, maxProf: Int, ambito: String, agente: String, lote: Int): JSONObject {
        val u = URI(url)
        val id = "c" + System.currentTimeMillis().toString(36)
        val completo = ambito == "domain"
        val j = jo("id" to id, "url" to url, "site" to u.host, "title" to u.host, "scope" to ambito, "agent" to agente,
            "max_pages" to if (completo) 100000 else maxPaginas, "max_depth" to maxProf, "batch_pages" to lote.coerceIn(5, 200),
            "complete" to completo, "pages_done" to 0, "batches" to JSONArray(), "status" to "en curso", "created" to ahora(),
            "frontier" to ja(ja(url, 0)), "seen" to ja(url))
        trabajos[id] = j
        guardarTrabajos()
        lanzar(id)
        return publico(j)
    }

    fun lanzar(id: String) {
        val j = trabajos[id] ?: return
        if (!enMarcha.add(id)) return
        pausar.remove(id)
        j.put("status", "en curso").remove("reason")
        Thread({ try { ejecutarRastreo(j) } finally { enMarcha.remove(id); guardarTrabajos(); n.difundir(jo("type" to "crawl", "job" to publico(j))) } }, "rastreo-$id")
            .apply { isDaemon = true }.start()
    }

    fun pausarRastreo(id: String) { pausar.add(id) }

    fun borrarRastreo(id: String, docs: Boolean) {
        pausar.add(id)
        val j = trabajos.remove(id) ?: return
        if (docs) j.optJSONArray("batches")?.objetos()?.forEach { b -> b.optLong("doc").takeIf { it > 0 }?.let(::borrar) }
        File(conocimiento, "$id.zip").delete()
        guardarTrabajos()
    }

    private fun dentro(j: JSONObject, url: String): Boolean = try {
        val base = URI(j.getString("url")); val u = URI(url)
        if (u.scheme !in setOf("http", "https")) false
        else if (j.optString("scope") == "domain") {
            val raizHost = base.host.removePrefix("www.").split('.').takeLast(2).joinToString(".")
            u.host != null && (u.host == raizHost || u.host.endsWith(".$raizHost"))
        } else u.host == base.host && (u.path ?: "/").startsWith((base.path ?: "/").substringBeforeLast('/', ""))
    } catch (_: Exception) { false }

    private fun ejecutarRastreo(j: JSONObject) {
        val id = j.getString("id")
        val frontera = j.getJSONArray("frontier")
        val vistos = HashSet(j.getJSONArray("seen").textos())
        val lote = j.getInt("batch_pages")
        try {
            while (frontera.length() > 0 && j.getInt("pages_done") < j.getInt("max_pages")) {
                if (id in pausar) { j.put("status", "pausado"); return }
                val paginas = ArrayList<String>()
                var tituloLote = ""
                while (frontera.length() > 0 && paginas.size < lote && j.getInt("pages_done") + paginas.size < j.getInt("max_pages")) {
                    if (id in pausar) break
                    val par = frontera.getJSONArray(0); frontera.remove(0)
                    val url = par.getString(0); val prof = par.getInt(1)
                    try {
                        val (final, tipo, cuerpo) = descargar(url)
                        if ("html" !in tipo && "text" !in tipo) continue
                        val tit = titulo(cuerpo, final)
                        if (tituloLote.isEmpty()) tituloLote = tit
                        if (j.getInt("pages_done") == 0 && paginas.isEmpty()) j.put("title", tit)
                        paginas.add("# $tit\n$final\n\n" + Web.htmlATexto(cuerpo))
                        if (prof < j.getInt("max_depth")) for (m in Regex("(?i)href=[\"']([^\"'#]+)").findAll(cuerpo)) {
                            val abs = try { URI(final).resolve(m.groupValues[1].trim()).toString().substringBefore('#') } catch (_: Exception) { continue }
                            if (abs !in vistos && dentro(j, abs) && !Regex("(?i)\\.(png|jpe?g|gif|svg|zip|exe|mp[34]|css|js|woff2?)$").containsMatchIn(abs)) {
                                vistos.add(abs); frontera.put(ja(abs, prof + 1))
                            }
                        }
                    } catch (e: Exception) { log.aviso("rastreo $id: $url: ${e.message}") }
                }
                if (paginas.isNotEmpty()) {
                    val nb = j.getJSONArray("batches").length() + 1
                    val d = guardar("${j.optString("title")} (lote $nb)", "web", j.getString("url"), paginas, j.optString("agent"),
                        jo("job" to id, "batch" to nb))
                    j.getJSONArray("batches").put(jo("title" to tituloLote, "pages" to paginas.size, "doc" to d.getLong("id")))
                    j.put("pages_done", j.getInt("pages_done") + paginas.size)
                }
                j.put("seen", JSONArray(vistos.toList()))
                guardarTrabajos()
                n.difundir(jo("type" to "crawl", "job" to publico(j)))
                if (paginas.isEmpty() && id !in pausar) break
            }
            if (id in pausar) { j.put("status", "pausado"); return }
            j.put("status", "completado")
            if (j.optBoolean("complete") && j.getInt("pages_done") > 0) try { construirConocimiento(j) } catch (e: Exception) { j.put("knowledge_error", e.message) }
        } catch (e: Exception) {
            j.put("status", "error").put("error", e.message ?: e.toString())
        }
    }

    // ------------------------------------------------------------ conocimiento del dominio
    fun rutaConocimiento(id: String) = File(conocimiento, "$id.zip")

    /** Grafo multicapa del dominio: conceptos (terminos frecuentes), afirmaciones (frases con dos conceptos) y temas (lotes). */
    fun construirConocimiento(j: JSONObject): JSONObject {
        val docs = j.optJSONArray("batches")?.objetos()?.mapNotNull { it.optLong("doc").takeIf { d -> d > 0 } } ?: emptyList()
        if (docs.isEmpty()) throw IllegalArgumentException("el rastreo aun no tiene paginas leidas")
        val textos = docs.flatMap { d -> db.consulta("SELECT text FROM rag_chunks WHERE doc_id=?", d).map { it.txt("text") } }
        val todo = textos.joinToString("\n")
        val conceptos = Texto.claves(todo, 60).filter { it.length > 4 }
        val cset = conceptos.toSet()
        val afirmaciones = JSONArray(); val coocurrencias = HashMap<Pair<String, String>, Int>()
        for (frase in todo.split(Regex("(?<=[.!?])\\s+|\n"))) {
            val f = frase.trim(); if (f.length !in 40..320) continue
            val en = Texto.tokens(f).filter { it in cset }.distinct()
            if (en.size >= 2) {
                val apoyos = textos.count { t -> en.all { it in Texto.normalizar(t) } }
                if (afirmaciones.length() < 400) afirmaciones.put(jo("text" to f, "concepts" to en.take(4), "status" to if (apoyos > 1) "contrastada" else "unica"))
                for (a in en) for (b in en) if (a < b) coocurrencias.merge(a to b, 1, Int::plus)
            }
        }
        val temas = j.getJSONArray("batches").objetos().map { it.optString("title") }.filter { it.isNotEmpty() }.distinct()
        val nodos = JSONArray(conceptos.map { jo("id" to it, "name" to it, "type" to "concepto") } + temas.map { jo("id" to "tema:$it", "name" to it, "type" to "tema") })
        val aristas = JSONArray(coocurrencias.entries.sortedByDescending { it.value }.take(300).map { (k, v) -> jo("source" to k.first, "target" to k.second, "rel" to "relacionado con", "weight" to v) })
        val porEstado = JSONObject()
        afirmaciones.objetos().groupingBy { it.optString("status") }.eachCount().forEach { (k, v) -> porEstado.put(k, v) }
        val resumen = jo("nodes" to nodos.length(), "concepts" to conceptos.size, "facts" to afirmaciones.length(), "topics" to temas.size,
            "facts_by_status" to porEstado, "reasoned_topics" to 0)
        val paquete = jo("manifest" to jo("site" to j.optString("site"), "url" to j.optString("url"), "created" to ahora(), "generator" to "Agente IA (Kotlin)"),
            "graph" to jo("nodes" to nodos, "edges" to aristas), "facts" to afirmaciones, "topics" to JSONArray(temas), "summary" to resumen)
        ZipOutputStream(rutaConocimiento(j.getString("id")).outputStream()).use { z ->
            z.putNextEntry(ZipEntry("conocimiento.json")); z.write(paquete.toString(1).toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("LEEME.txt")); z.write("Conocimiento del dominio ${j.optString("site")} creado por Agente IA. Importalo en Nucleo > Biblioteca.".toByteArray()); z.closeEntry()
        }
        j.put("knowledge", resumen).remove("knowledge_error")
        guardarTrabajos()
        return resumen
    }

    fun leerPaquete(b: ByteArray): JSONObject {
        val e = Lectores.entradas(b) { it.endsWith(".json") }
        val principal = e.firstOrNull { it.first.endsWith("conocimiento.json") || it.first.endsWith("knowledge.json") } ?: e.firstOrNull()
            ?: throw IllegalArgumentException("el paquete no tiene conocimiento.json")
        return JSONObject(String(principal.second))
    }

    /** Da el conocimiento de un paquete a un agente (su subgrafo y su biblioteca) o al general. */
    fun importarPaquete(p: JSONObject, agente: String): JSONObject {
        val g = p.optJSONObject("graph") ?: JSONObject()
        val nombres = HashMap<String, Long>()
        var nodos = 0; var aristas = 0
        db.transaccion {
            g.optJSONArray("nodes")?.objetos()?.forEach { nd ->
                nombres[nd.optString("id")] = n.memoria.entidad(nd.optString("name").take(100), nd.optString("type", "concepto"), 1.0, nd.optString("type"), agente); nodos++
            }
            (g.optJSONArray("edges") ?: g.optJSONArray("links"))?.objetos()?.forEach { e ->
                val a = nombres[e.optString("source")] ?: return@forEach; val b = nombres[e.optString("target")] ?: return@forEach
                if (db.uno("SELECT id FROM relations WHERE src=? AND dst=? AND rel=?", a, b, e.optString("rel", "relacionado con")) == null) {
                    db.ejecutar("INSERT INTO relations(src, dst, rel, weight, last_seen, scope) VALUES(?,?,?,?,?,?)", a, b, e.optString("rel", "relacionado con"), e.optDouble("weight", 1.0), ahora(), agente)
                    aristas++
                }
            }
        }
        val hechos = p.optJSONArray("facts")?.objetos()?.map { it.optString("text") }?.filter { it.isNotBlank() } ?: emptyList()
        var trozos = 0
        if (hechos.isNotEmpty()) {
            val sitio = p.optJSONObject("manifest")?.optString("site") ?: "dominio"
            trozos = guardar("Conocimiento de $sitio", "conocimiento", sitio, hechos.chunked(25).map { it.joinToString("\n") }, agente).getInt("chunks")
        }
        n.difundir(jo("type" to "graph_update"))
        return jo("agent" to agente, "graph" to jo("nodes" to nodos, "edges" to aristas), "rag_chunks" to trozos)
    }
}
