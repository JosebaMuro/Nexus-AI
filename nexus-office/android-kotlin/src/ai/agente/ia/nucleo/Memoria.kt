package ai.agente.ia.nucleo

import org.json.JSONObject
import java.text.Normalizer
import java.util.UUID
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/*
 * Memoria a largo plazo, conversaciones, grafo de conocimiento basico y aprendizaje continuo.
 * Mismo esquema SQLite que la edicion Python (nexus/db.py): sesiones, mensajes, recuerdos, entidades y relaciones,
 * para que la fase 2 (RAG completo y grafo por agentes) se apoye en las mismas tablas.
 * Recuperacion: parecido lexico (TF-IDF sobre tokens normalizados) x importancia x recencia.
 */

val ESQUEMA = listOf(
    "CREATE TABLE IF NOT EXISTS sessions (id TEXT PRIMARY KEY, title TEXT, created REAL, updated REAL)",
    "CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT, role TEXT, content TEXT, agent TEXT, ts REAL, meta TEXT)",
    "CREATE INDEX IF NOT EXISTS ix_messages_session ON messages(session_id, id)",
    "CREATE TABLE IF NOT EXISTS memories (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT, content TEXT, importance REAL, embedding BLOB, embedder TEXT, created REAL, last_access REAL, access_count INTEGER DEFAULT 0, source TEXT, agent TEXT)",
    "CREATE TABLE IF NOT EXISTS entities (id INTEGER PRIMARY KEY AUTOINCREMENT, scope TEXT NOT NULL DEFAULT '', key TEXT, name TEXT, type TEXT, weight REAL DEFAULT 1, mentions INTEGER DEFAULT 1, first_seen REAL, last_seen REAL, category TEXT NOT NULL DEFAULT '', note TEXT NOT NULL DEFAULT '', source TEXT NOT NULL DEFAULT '', UNIQUE(scope, key))",
    "CREATE TABLE IF NOT EXISTS relations (id INTEGER PRIMARY KEY AUTOINCREMENT, src INTEGER, dst INTEGER, rel TEXT, weight REAL DEFAULT 1, last_seen REAL, scope TEXT NOT NULL DEFAULT '', UNIQUE(src, dst, rel))",
    "CREATE TABLE IF NOT EXISTS feedback (id INTEGER PRIMARY KEY AUTOINCREMENT, message_id INTEGER, score INTEGER, comment TEXT, ts REAL)",
    "CREATE TABLE IF NOT EXISTS profile (key TEXT PRIMARY KEY, value TEXT, updated REAL)",
    "CREATE TABLE IF NOT EXISTS tool_calls (id INTEGER PRIMARY KEY AUTOINCREMENT, ts REAL, agent TEXT, session_id TEXT, tool TEXT, args TEXT, risk TEXT, decision TEXT, approver TEXT, status TEXT, result TEXT, duration REAL)",
)

object Texto {
    private val palabra = Regex("[\\p{L}\\p{N}_]+")
    val STOP: Set<String> = normalizar("""
        el la los las un una unos unas de del al a en y o u que se por para con sin sobre como mas pero sus su mi mis tu tus
        es son fue era ser estar esta este estos estas eso esto ese esa aqui alli hay muy tambien ya no si le les lo me te nos
        yo tu el ella ellos nosotros vosotros usted ustedes cual cuales quien donde cuando porque puedes puede quiero quieres
        hola gracias favor algo nada todo todos cosa cosas hacer tiene tengo tienes
        hablame dime cuentame explica explicame compon componer calcula crea genera dibuja escribe busca quiero
        necesito ayuda ayudame sabes puedo podrias haz dame muestra
        the a an of to in on and or for with is are was were be been this that these those it its i you he she we they my your
        what which who when where why how can could would should will just about from into than then there here please thanks
    """).split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

    fun normalizar(t: String): String =
        Normalizer.normalize(t.lowercase(), Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "")

    fun tokens(t: String): List<String> = palabra.findAll(normalizar(t)).map { it.value }.toList()

    fun claves(t: String, n: Int): List<String> = tokens(t).filter { it.length > 3 && it !in STOP }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(n).map { it.key }

    /** Parecido coseno entre bolsas de palabras (sin palabras vacias). */
    fun parecido(a: String, b: String): Double {
        val ta = tokens(a).filter { it !in STOP }.groupingBy { it }.eachCount()
        val tb = tokens(b).filter { it !in STOP }.groupingBy { it }.eachCount()
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        var dot = 0.0
        for ((k, v) in ta) dot += v * (tb[k] ?: 0)
        val na = sqrt(ta.values.sumOf { it * it }.toDouble())
        val nb = sqrt(tb.values.sumOf { it * it }.toDouble())
        return dot / (na * nb)
    }
}

class Memoria(val db: Sql, private val diasDecaimiento: Double = 30.0) {
    init { db.transaccion { ESQUEMA.forEach { db.ejecutar(it) } } }

    // ------------------------------------------------------------ conversaciones
    fun nuevaSesion(titulo: String = "Nueva conversacion"): String {
        val sid = UUID.randomUUID().toString().replace("-", "").take(12)
        val t = ahora()
        db.ejecutar("INSERT INTO sessions(id, title, created, updated) VALUES(?,?,?,?)", sid, titulo, t, t)
        return sid
    }

    fun asegurarSesion(sid: String?, titulo: String = ""): String =
        if (!sid.isNullOrEmpty() && db.uno("SELECT id FROM sessions WHERE id=?", sid) != null) sid
        else nuevaSesion(titulo.take(60).ifBlank { "Nueva conversacion" })

    fun anadirMensaje(sid: String, rol: String, contenido: String, agente: String = "", meta: String = ""): Long {
        val t = ahora()
        val id = db.insertar("INSERT INTO messages(session_id, role, content, agent, ts, meta) VALUES(?,?,?,?,?,?)",
            sid, rol, contenido, agente, t, meta)
        db.ejecutar("UPDATE sessions SET updated=? WHERE id=?", t, sid)
        return id
    }

    fun historial(sid: String, limite: Int = 20): List<Map<String, Any?>> =
        db.consulta("SELECT * FROM messages WHERE session_id=? ORDER BY id DESC LIMIT ?", sid, limite).reversed()

    fun sesiones(limite: Int = 50): List<Map<String, Any?>> =
        db.consulta("SELECT s.*, (SELECT COUNT(*) FROM messages m WHERE m.session_id=s.id) AS n FROM sessions s ORDER BY updated DESC LIMIT ?", limite)

    fun borrarSesion(sid: String) {
        db.ejecutar("DELETE FROM messages WHERE session_id=?", sid)
        db.ejecutar("DELETE FROM sessions WHERE id=?", sid)
    }

    // ------------------------------------------------------------ recuerdos
    fun recordar(contenido: String, tipo: String = "note", importancia: Double = 0.5, fuente: String = "", agente: String = ""): Long {
        val c = contenido.trim()
        db.uno("SELECT id FROM memories WHERE content=? AND agent=?", c, agente)?.let { return it.ent("id") }
        val t = ahora()
        return db.insertar("INSERT INTO memories(kind, content, importance, embedder, created, last_access, access_count, source, agent) VALUES(?,?,?,?,?,?,0,?,?)",
            tipo, c, importancia, "lexico", t, t, fuente, agente)
    }

    /** Recuerdos por parecido x importancia x recencia. agente: los comunes y los suyos (null = todos). */
    fun buscar(q: String, k: Int = 6, tipos: List<String>? = null, agente: String? = null, minimo: Double = 0.15): List<JSONObject> {
        val filas = db.consulta("SELECT id, kind, content, importance, created, last_access, access_count, agent FROM memories")
        val t = ahora()
        val qn = Texto.tokens(q).filter { it !in Texto.STOP }.toSet()
        val out = ArrayList<Pair<Double, JSONObject>>()
        for (f in filas) {
            if (tipos != null && f.txt("kind") !in tipos) continue
            if (agente != null && f.txt("agent").isNotEmpty() && f.txt("agent") != agente) continue
            var sim = Texto.parecido(q, f.txt("content"))
            if (sim == 0.0 && qn.isNotEmpty()) {   // prefijos: "ajedrez" ~ "ajedrecista"
                val tc = Texto.tokens(f.txt("content"))
                if (qn.any { w -> w.length >= 5 && tc.any { it.startsWith(w.take(5)) } }) sim = 0.2
            }
            if (sim < minimo) continue
            val dias = (t - f.num("last_access")) / 86400.0
            val recencia = exp(-dias * ln(2.0) / diasDecaimiento)
            val score = sim * (0.6 + 0.4 * f.num("importance")) * (0.7 + 0.3 * recencia)
            out.add(score to jo("id" to f.ent("id"), "kind" to f.txt("kind"), "content" to f.txt("content"),
                "importance" to f.num("importance"), "created" to f.num("created"), "last_access" to f.num("last_access"),
                "access_count" to f.ent("access_count"), "agent" to f.txt("agent"), "similarity" to redondeo(sim, 3),
                "score" to redondeo(score, 3)))
        }
        val elegidos = out.sortedByDescending { it.first }.take(k).map { it.second }
        if (elegidos.isNotEmpty()) db.transaccion {
            elegidos.forEach { db.ejecutar("UPDATE memories SET last_access=?, access_count=access_count+1 WHERE id=?", t, it.getLong("id")) }
        }
        return elegidos
    }

    fun listar(tipo: String?, limite: Int, desde: Int): List<Map<String, Any?>> =
        if (tipo.isNullOrEmpty()) db.consulta("SELECT id, kind, content, importance, created, access_count, source, agent FROM memories ORDER BY id DESC LIMIT ? OFFSET ?", limite, desde)
        else db.consulta("SELECT id, kind, content, importance, created, access_count, source, agent FROM memories WHERE kind=? ORDER BY id DESC LIMIT ? OFFSET ?", tipo, limite, desde)

    fun olvidar(id: Long) = db.ejecutar("DELETE FROM memories WHERE id=?", id)
    fun ajustar(id: Long, delta: Double) = db.ejecutar("UPDATE memories SET importance=MAX(0, MIN(1, importance+?)) WHERE id=?", delta, id)

    fun estadisticas(): JSONObject {
        val porTipo = JSONObject()
        db.consulta("SELECT kind, COUNT(*) AS n FROM memories GROUP BY kind").forEach { porTipo.put(it.txt("kind"), it.ent("n")) }
        val porAmbito = JSONObject()
        db.consulta("SELECT agent, COUNT(*) AS n FROM memories GROUP BY agent").forEach { porAmbito.put(it.txt("agent").ifEmpty { "general" }, it.ent("n")) }
        return jo("by_kind" to porTipo, "messages" to (db.uno("SELECT COUNT(*) AS n FROM messages")?.ent("n") ?: 0),
            "embedder" to "lexico", "by_scope" to porAmbito)
    }

    // ------------------------------------------------------------ perfil
    fun perfil(): Map<String, String> = db.consulta("SELECT key, value FROM profile").associate { it.txt("key") to it.txt("value") }
    fun ponerPerfil(k: String, v: Any) = db.ejecutar("INSERT OR REPLACE INTO profile(key, value, updated) VALUES(?,?,?)", k, v.toString(), ahora())

    // ------------------------------------------------------------ grafo basico (general)
    fun entidad(nombre: String, tipo: String, peso: Double = 1.0, categoria: String = "", ambito: String = ""): Long {
        val clave = Texto.normalizar(nombre).trim()
        val t = ahora()
        db.uno("SELECT id FROM entities WHERE scope=? AND key=?", ambito, clave)?.let {
            db.ejecutar("UPDATE entities SET weight=weight+?, mentions=mentions+1, last_seen=? WHERE id=?", peso * 0.5, t, it.ent("id"))
            return it.ent("id")
        }
        return db.insertar("INSERT INTO entities(scope, key, name, type, weight, mentions, first_seen, last_seen, category) VALUES(?,?,?,?,?,1,?,?,?)",
            ambito, clave, nombre, tipo, peso, t, t, categoria)
    }

    fun relacionar(s: String, rel: String, o: String, ts: String, to: String, peso: Double = 1.0, categoria: String = "", ambito: String = ""): Boolean {
        val a = entidad(s, ts, peso, if (ambito.isNotEmpty()) categoria else "", ambito)
        val b = entidad(o, to, peso, categoria, ambito)
        val existe = db.uno("SELECT id FROM relations WHERE src=? AND dst=? AND rel=?", a, b, rel)
        if (existe != null) {
            db.ejecutar("UPDATE relations SET weight=weight+0.5, last_seen=? WHERE id=?", ahora(), existe.ent("id"))
            return false
        }
        db.ejecutar("INSERT INTO relations(src, dst, rel, weight, last_seen, scope) VALUES(?,?,?,?,?,?)", a, b, rel, peso, ahora(), ambito)
        return true
    }

    fun grafo(limite: Int, ambito: String): JSONObject {
        val filas = if (ambito == "*") db.consulta("SELECT * FROM entities ORDER BY weight DESC LIMIT ?", limite)
                    else db.consulta("SELECT * FROM entities WHERE scope=? ORDER BY weight DESC LIMIT ?", ambito, limite)
        val ids = filas.map { it.ent("id") }.toSet()
        val nodos = filas.map {
            jo("id" to it.ent("id"), "name" to it.txt("name"), "type" to it.txt("type"), "weight" to it.num("weight"),
                "mentions" to it.ent("mentions"), "last_seen" to it.num("last_seen"), "scope" to it.txt("scope"), "category" to it.txt("category"))
        }
        val enlaces = db.consulta("SELECT src, dst, rel, weight FROM relations").filter { it.ent("src") in ids && it.ent("dst") in ids }
            .map { jo("source" to it.ent("src"), "target" to it.ent("dst"), "rel" to it.txt("rel"), "weight" to it.num("weight")) }
        return jo("nodes" to nodos, "links" to enlaces)
    }

    fun estadisticasGrafo(): JSONObject {
        val e = db.uno("SELECT COUNT(*) AS n FROM entities")?.ent("n") ?: 0
        val r = db.uno("SELECT COUNT(*) AS n FROM relations")?.ent("n") ?: 0
        return jo("entities" to e, "relations" to r, "scopes" to jo("general" to jo("entities" to e, "relations" to r)))
    }
}

/** Aprendizaje continuo (nexus/memory/learning.py): hechos del usuario, peticiones de recordar y retroalimentacion. */
class Aprendizaje(private val m: Memoria) {
    private val cap = "[A-ZÁÉÍÓÚÑ][\\wáéíóúñü]+"
    private val patrones = listOf(
        Triple(Regex("\\b(?:me llamo|mi nombre es|my name is|i am called|llamame)\\s+($cap(?:\\s+$cap)?)", RegexOption.IGNORE_CASE), "se_llama", "persona"),
        Triple(Regex("\\b(?:no me gusta(?:n)?|odio|detesto|i hate|i dislike|i don'?t like)\\s+(?:el |la |los |las |the )?([^.,;!?\\n]{2,40})", RegexOption.IGNORE_CASE), "no_le_gusta", "preferencia"),
        Triple(Regex("\\b(?<!no )(?:me gusta(?:n)?|me encanta(?:n)?|adoro|i like|i love|i enjoy)\\s+(?:el |la |los |las |the )?([^.,;!?\\n]{2,40})", RegexOption.IGNORE_CASE), "le_gusta", "preferencia"),
        Triple(Regex("\\b(?:vivo en|soy de|resido en|i live in|i'?m from)\\s+($cap(?:\\s+$cap)*)", RegexOption.IGNORE_CASE), "vive_en", "lugar"),
        Triple(Regex("\\b(?:trabajo (?:en|para)|i work (?:at|for))\\s+([^.,;!?\\n]{2,40})", RegexOption.IGNORE_CASE), "trabaja_en", "organizacion"),
        Triple(Regex("\\b(?:tengo un|tengo una|i have an?)\\s+([^.,;!?\\n]{2,30})", RegexOption.IGNORE_CASE), "tiene", "objeto"),
        Triple(Regex("\\b(?:estoy aprendiendo|aprendo|i'?m learning|i am learning)\\s+([^.,;!?\\n]{2,40})", RegexOption.IGNORE_CASE), "aprende", "concepto"),
    )
    private val textoRel = mapOf("se_llama" to "El usuario se llama %s", "le_gusta" to "Al usuario le gusta %s",
        "no_le_gusta" to "Al usuario no le gusta %s", "vive_en" to "El usuario vive en %s", "trabaja_en" to "El usuario trabaja en %s",
        "tiene" to "El usuario tiene %s", "aprende" to "El usuario esta aprendiendo %s")
    private val explicito = Regex("^\\s*(?:recuerda(?: que)?|apunta(?: que)?|no olvides(?: que)?|remember(?: that)?)\\s*[:,]?\\s*(.+)",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    private fun limpiar(o: String): String =
        o.trim().split(Regex("\\b(?:y|and|pero|but|porque|because|que|that)\\b"), 2)[0].trim(' ', '.', ',', '\'', '"').trim()

    fun alMensaje(texto: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        explicito.find(texto)?.let {
            val c = it.groupValues[1].trim()
            m.recordar(c, "fact", 0.9, "explicito")
            out.add(jo("s" to "Usuario", "r" to "pidio_recordar", "o" to c.take(80), "type" to "nota"))
        }
        return out + aprenderTexto(texto)
    }

    fun aprenderTexto(texto: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        m.db.transaccion {
            for ((rx, rel, tipo) in patrones) for (mt in rx.findAll(texto)) {
                val o = limpiar(mt.groupValues[1])
                if (o.length < 2 || Texto.normalizar(o) in Texto.STOP) continue
                val cat = if ("gusta" in rel) "preferencia" else "perfil"
                if (m.relacionar("Usuario", rel, o, "persona", tipo, 1.5, cat)) {
                    out.add(jo("s" to "Usuario", "r" to rel, "o" to o, "type" to tipo, "category" to cat))
                }
                textoRel[rel]?.let { m.recordar(it.format(o), if ("gusta" in rel) "preference" else "fact", 0.8, "conversacion") }
                if (rel == "se_llama") m.ponerPerfil("user_name", o)
            }
        }
        return out
    }

    fun retroalimentacion(mid: Long, puntos: Int, comentario: String): JSONObject {
        val p = if (puntos > 0) 1 else -1
        m.db.ejecutar("INSERT INTO feedback(message_id, score, comment, ts) VALUES(?,?,?,?)", mid, p, comentario, ahora())
        val msg = m.db.uno("SELECT * FROM messages WHERE id=?", mid) ?: return jo("ok" to false)
        val pregunta = m.db.uno("SELECT content FROM messages WHERE session_id=? AND id<? AND role='user' ORDER BY id DESC LIMIT 1",
            msg.txt("session_id"), mid)?.txt("content") ?: ""
        try {
            val meta = JSONObject(msg.txt("meta").ifEmpty { "{}" })
            meta.optJSONArray("memories")?.let { a -> for (i in 0 until a.length()) m.ajustar(a.getLong(i), 0.1 * p) }
        } catch (_: Exception) {}
        if (p > 0 && pregunta.isNotEmpty()) m.recordar("P: ${pregunta.take(400)}\nR: ${msg.txt("content").take(900)}", "example", 0.8, "feedback+", msg.txt("agent"))
        else if (p < 0) m.recordar("Una respuesta a '${pregunta.take(120)}' no gusto al usuario" + (if (comentario.isNotEmpty()) ": ${comentario.take(200)}" else ""),
            "lesson", 0.85, "feedback-", msg.txt("agent"))
        val larga = msg.txt("content").length > 700
        var sesgo = m.perfil()["length_bias"]?.toDoubleOrNull() ?: 0.0
        sesgo = (sesgo + 0.15 * p * (if (larga) 1 else -1)).coerceIn(-1.0, 1.0)
        m.ponerPerfil("length_bias", redondeo(sesgo))
        return jo("ok" to true, "length_bias" to sesgo)
    }

    fun pautas(): List<String> =
        m.db.consulta("SELECT content FROM memories WHERE kind='behavior' AND agent='' ORDER BY importance DESC, created DESC LIMIT 8").map { it.txt("content") }

    /** Contexto para el prompt del agente (build_context). */
    fun contexto(q: String, agente: String, k: Int): JSONObject {
        val recuerdos = m.buscar(q, k, listOf("fact", "preference", "summary", "note", "episode", "skill"), agente)
        val ejemplos = m.buscar(q, 2, listOf("example"), agente, 0.3)
        val lecciones = m.buscar(q, 2, listOf("lesson"), null, 0.25)
        val hechos = m.db.consulta("SELECT content FROM memories WHERE kind IN ('fact','preference') AND agent='' ORDER BY importance DESC, created DESC LIMIT 10")
            .map { it.txt("content") }
        return jo("memories" to recuerdos, "examples" to ejemplos, "lessons" to lecciones, "facts" to hechos,
            "behaviors" to pautas(), "profile" to m.perfil())
    }
}
