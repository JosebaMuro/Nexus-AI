package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.*

/*
 * Herramientas de los agentes y su supervisor (nexus/tools). Mismos nombres y parametros que la edicion Python para
 * que los agentes (agents/defaults, yaml) sirvan igual.
 *
 * Sandbox (norma de Joseba para la app Kotlin): Termux es el PC de los agentes. Todo lo que ocurre dentro de Termux
 * (ordenes, paquetes, ficheros bajo /data/data/com.termux/files, internet) se ejecuta sin preguntar. Lo que sale de
 * Termux (ficheros de otras carpetas del movil, la ubicacion...) necesita la aprobacion del usuario en la interfaz.
 */

enum class Ambito { INTERNO, TERMUX, RED, RUTA, FUERA }

class Contexto(val n: Nucleo, val agente: String, val sesion: String, val emitir: (JSONObject) -> Unit, val profundidad: Int = 0)

class Herramienta(
    val nombre: String,
    val descripcion: String,
    val parametros: JSONObject,
    val riesgo: String,
    val ambito: Ambito,
    val permisos: List<String> = emptyList(),
    val f: (JSONObject, Contexto) -> Any?,
) {
    var activa = true
    var fuente = "builtin"          // builtin | community (aprobada por el administrador) | mcp
    var autor = "nexus"
    fun publica(): JSONObject = jo("name" to nombre, "description" to descripcion, "parameters" to parametros)
    fun ficha(): JSONObject = jo("name" to nombre, "description" to descripcion, "parameters" to parametros, "risk" to riesgo,
        "permissions" to permisos, "version" to "1.0", "author" to autor, "source" to (if (nombre.startsWith("mcp_")) "mcp" else fuente), "enabled" to activa,
        "sandbox" to when (ambito) { Ambito.FUERA -> "fuera de Termux: pide permiso"; Ambito.RUTA -> "libre dentro de Termux; fuera pide permiso"; else -> "libre" })
}

fun props(vararg p: Pair<String, JSONObject>, req: List<String> = emptyList()): JSONObject =
    jo("type" to "object", "properties" to jo(*p.map { it.first to it.second }.toTypedArray()), "required" to req)
fun tipo(t: String, desc: String = "", def: Any? = null): JSONObject = jo("type" to t).also {
    if (desc.isNotEmpty()) it.put("description", desc); if (def != null) it.put("default", def)
}

class Supervisor(private val n: Nucleo) {
    private val log = Log("tools")
    val herramientas = LinkedHashMap<String, Herramienta>()
    private val pendientes = ConcurrentHashMap<String, Pendiente>()

    class Pendiente(val datos: JSONObject, val hecho: CountDownLatch = CountDownLatch(1)) { @Volatile var aprobado: Boolean? = null; var quien = "" }

    fun registrar(h: Herramienta) { herramientas[h.nombre] = h }
    fun para(lista: List<String>): List<Herramienta> =
        if (lista.isEmpty() || "*" in lista) herramientas.values.filter { it.activa }
        else lista.mapNotNull { herramientas[it] }.filter { it.activa }

    fun listaPendientes(): JSONArray = JSONArray(pendientes.values.map { it.datos })

    fun resolver(id: String, aprobar: Boolean, admin: Boolean): Boolean {
        val p = pendientes[id] ?: return false
        if (p.datos.optString("level") == "admin" && !admin) falla(403, "Esta accion requiere aprobacion de un administrador")
        p.aprobado = aprobar; p.quien = if (admin) "admin" else "usuario"
        p.hecho.countDown()
        n.difundir(jo("type" to "approval_resolved", "id" to id))
        return true
    }

    /** ¿La llamada se queda dentro del sandbox (Termux) o del propio nucleo? */
    private fun dentroSandbox(h: Herramienta, args: JSONObject): Pair<Boolean, String> = when (h.ambito) {
        Ambito.INTERNO, Ambito.TERMUX, Ambito.RED -> true to ""
        Ambito.FUERA -> false to "usa datos del movil fuera de Termux"
        Ambito.RUTA -> {
            val ruta = args.optString("ruta").ifEmpty { args.optString("path") }.ifEmpty { args.optString("carpeta") }
            val f = n.termux.real(ruta)
            if (n.termux.dentro(f)) true to "" else false to "fuera de Termux: ${f.path}"
        }
    }

    fun ejecutar(nombre: String, args0: JSONObject, ctx: Contexto): Any? {
        val h = herramientas[nombre]?.takeIf { it.activa } ?: herramientas[alias(nombre)]?.takeIf { it.activa }
            ?: return jo("error" to "herramienta desconocida o desactivada: $nombre")
        val args = validar(h.parametros, args0) ?: return jo("error" to "faltan argumentos obligatorios: ${requeridos(h.parametros, args0)}")
        val t0 = System.currentTimeMillis()
        val (dentro, motivo) = dentroSandbox(h, args)
        var decision = "auto"; var aprobador = "sandbox"
        if (!dentro && !(n.config.bool("tools.termux_fuera_libre", false))) {
            decision = "ask"
            val (ok, quien) = esperarAprobacion(h, args, ctx, motivo)
            aprobador = quien
            if (!ok) { auditar(ctx, h, args, decision, aprobador, "denegada", "", 0.0); return jo("error" to "el usuario no ha dado permiso para salir de Termux ($motivo)") }
        }
        return try {
            val r = h.f(args, ctx)
            auditar(ctx, h, args, decision, aprobador, "ok", aJson(r).toString().take(500), (System.currentTimeMillis() - t0) / 1000.0)
            r
        } catch (e: ErrorApi) {
            jo("error" to e.message)
        } catch (e: Exception) {
            log.aviso("$nombre: ${e.javaClass.simpleName}: ${e.message}")
            auditar(ctx, h, args, decision, aprobador, "error", e.message ?: "", (System.currentTimeMillis() - t0) / 1000.0)
            jo("error" to (e.message ?: e.javaClass.simpleName))
        }
    }

    private fun alias(n: String) = mapOf("search_web" to "web_search", "fetch_url" to "web_fetch", "calc" to "calculator",
        "bash" to "terminal_ejecutar", "shell" to "terminal_ejecutar", "run_command" to "terminal_ejecutar", "python" to "python_exec")[n] ?: n

    private fun esperarAprobacion(h: Herramienta, args: JSONObject, ctx: Contexto, motivo: String): Pair<Boolean, String> {
        val id = UUID.randomUUID().toString().replace("-", "").take(10)
        val datos = jo("id" to id, "tool" to h.nombre, "args" to args, "risk" to h.riesgo, "agent" to ctx.agente, "session_id" to ctx.sesion,
            "level" to "user", "remote" to false, "created" to ahora(), "approved" to null, "approver" to "", "motivo" to motivo)
        val p = Pendiente(datos)
        pendientes[id] = p
        val ev = jo("type" to "approval_required", "approval" to datos)
        n.difundir(ev)   // llega a todas las pantallas abiertas, tambien a la del chat que la pide
        p.hecho.await(180, TimeUnit.SECONDS)
        pendientes.remove(id)
        return (p.aprobado == true) to (if (p.aprobado == null) "sin respuesta" else p.quien)
    }

    private fun auditar(ctx: Contexto, h: Herramienta, args: JSONObject, decision: String, aprobador: String, estado: String, res: String, dur: Double) {
        try {
            n.db.ejecutar("INSERT INTO tool_calls(ts, agent, session_id, tool, args, risk, decision, approver, status, result, duration) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                ahora(), ctx.agente, ctx.sesion, h.nombre, args.toString().take(2000), h.riesgo, decision, aprobador, estado, res, dur)
        } catch (_: Exception) {}
    }

    private fun requeridos(p: JSONObject, a: JSONObject) = (p.optJSONArray("required")?.textos() ?: emptyList()).filter { !a.has(it) }

    /** Comprueba los obligatorios y convierte tipos sencillos (numeros en texto, booleanos...). */
    private fun validar(p: JSONObject, a: JSONObject): JSONObject? {
        if (requeridos(p, a).isNotEmpty()) return null
        val out = a.copia()
        val pr = p.optJSONObject("properties") ?: return out
        for (k in pr.keys()) {
            val d = pr.getJSONObject(k)
            if (!out.has(k)) { if (d.has("default")) out.put(k, d.get("default")); continue }
            val v = out.get(k)
            when (d.optString("type")) {
                "number" -> if (v is String) v.replace(",", ".").toDoubleOrNull()?.let { out.put(k, it) }
                "integer" -> if (v is String) v.toDoubleOrNull()?.let { out.put(k, it.toLong()) } else if (v is Double) out.put(k, v.toLong())
                "boolean" -> if (v is String) out.put(k, v.lowercase() in setOf("true", "si", "sí", "1", "yes"))
                "string" -> if (v !is String) out.put(k, v.toString())
            }
        }
        return out
    }

    fun auditoria(limite: Int): List<Map<String, Any?>> = n.db.consulta("SELECT * FROM tool_calls ORDER BY id DESC LIMIT ?", limite)
}

// ====================================================================== herramientas incluidas
object Incluidas {
    fun registrar(s: Supervisor, n: Nucleo) {
        val t = n.termux
        fun plan(a: JSONObject, c: Contexto): JSONObject? =
            n.terminal.soloLectura(a.optString("sesion").ifEmpty { c.sesion.ifEmpty { "agente" } }).takeIf { it.isNotEmpty() }?.let { jo("error" to it) }
        // ---------------------------------------------------------------- basicas
        s.registrar(Herramienta("calculator", "Calculadora segura: aritmetica y funciones matematicas (sqrt, sin, log, pi...)",
            props("expression" to tipo("string"), req = listOf("expression")), "low", Ambito.INTERNO) { a, _ ->
            var r = Calculadora.evaluar(a.getString("expression"))
            jo("expression" to a.getString("expression"), "result" to if (r == floor(r) && abs(r) < 1e15) r.toLong() else redondeo(r, 10))
        })
        s.registrar(Herramienta("datetime_now", "Fecha y hora actuales", props(), "low", Ambito.INTERNO) { _, _ ->
            val c = Calendar.getInstance()
            val dias = listOf("domingo", "lunes", "martes", "miercoles", "jueves", "viernes", "sabado")
            jo("date" to SimpleDateFormat("dd/MM/yyyy", Locale.ROOT).format(c.time), "time" to SimpleDateFormat("HH:mm", Locale.ROOT).format(c.time),
                "weekday" to dias[c.get(Calendar.DAY_OF_WEEK) - 1], "iso" to SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).format(c.time))
        })
        s.registrar(Herramienta("memory_search", "Busca en la memoria a largo plazo (datos del usuario, conversaciones, notas)",
            props("query" to tipo("string"), "k" to tipo("integer", def = 6), req = listOf("query")), "low", Ambito.INTERNO) { a, c ->
            jo("results" to n.memoria.buscar(a.getString("query"), a.optInt("k", 6), agente = c.agente.ifEmpty { null })
                .map { jo("content" to it.getString("content"), "kind" to it.getString("kind"), "score" to it.getDouble("score")) })
        })
        s.registrar(Herramienta("memory_save", "Guarda un dato importante en la memoria a largo plazo",
            props("content" to tipo("string"), "kind" to tipo("string", "fact | preference | note | behavior", "note"),
                "importance" to tipo("number", def = 0.7), req = listOf("content")), "low", Ambito.INTERNO) { a, c ->
            val id = n.memoria.recordar(a.getString("content"), a.optString("kind", "note"), a.optDouble("importance", 0.7), "agente:${c.agente}")
            n.aprendizaje.aprenderTexto(a.getString("content"))
            jo("saved" to true, "id" to id)
        })
        s.registrar(Herramienta("knowledge_graph", "Consulta el grafo de conocimiento: hechos sobre una entidad o estadisticas",
            props("entity" to tipo("string")), "low", Ambito.INTERNO) { a, _ ->
            val e = a.optString("entity")
            if (e.isEmpty()) n.memoria.estadisticasGrafo()
            else jo("facts" to n.memoria.buscar(e, 12, minimo = 0.1).map { it.getString("content") })
        })
        s.registrar(Herramienta("system_info", "Informacion del sistema: perfil de hardware, acelerador (NPU/GPU/CPU), modelo y estado",
            props(), "low", Ambito.INTERNO) { _, _ ->
            jo("profile" to n.hardware.perfilPublico(), "live" to n.monitor.actual(), "llm" to n.llm.estado(),
                "termux" to n.termux.estado(), "edicion" to "Agente IA $VERSION para Android (Kotlin)")
        })
        s.registrar(Herramienta("list_agents", "Lista los agentes disponibles y su especialidad", props(), "low", Ambito.INTERNO) { _, _ ->
            jo("agents" to n.agentes.lista().map { jo("id" to it.optString("id"), "name" to it.optString("name"), "description" to it.optString("description")) })
        })
        s.registrar(Herramienta("delegate", "Encarga una subtarea a otro agente especialista y devuelve su respuesta",
            props("agent" to tipo("string"), "task" to tipo("string"), req = listOf("agent", "task")), "low", Ambito.INTERNO) { a, c ->
            if (c.profundidad >= 3) jo("error" to "demasiados niveles de delegacion")
            else jo("agent" to a.getString("agent"), "answer" to n.agentes.subtarea(a.getString("agent"), a.getString("task"), c))
        })
        // ---------------------------------------------------------------- internet (sin datos del movil)
        s.registrar(Herramienta("web_search", "Busca en internet (DuckDuckGo) y devuelve titulos, enlaces y resumenes",
            props("query" to tipo("string"), "max_results" to tipo("integer", def = 6), req = listOf("query")), "medium", Ambito.RED, listOf("network")) { a, _ ->
            Web.buscar(a.getString("query"), a.optInt("max_results", 6))
        })
        s.registrar(Herramienta("web_fetch", "Lee el texto de una pagina web. Las largas por partes: offset + max_chars y next_offset",
            props("url" to tipo("string"), "max_chars" to tipo("integer", def = 4000), "offset" to tipo("integer", def = 0), req = listOf("url")),
            "medium", Ambito.RED, listOf("network")) { a, _ ->
            Web.leer(a.getString("url"), a.optInt("max_chars", 4000), a.optInt("offset", 0), n.config.bool("rag.allow_private_urls"))
        })
        // ---------------------------------------------------------------- ubicacion (fuera de Termux: pide permiso)
        s.registrar(Herramienta("ubicacion_actual", "Posicion actual del movil (GPS) con su precision. Necesita el permiso del usuario",
            props(), "medium", Ambito.FUERA, listOf("location")) { _, _ ->
            val u = n.plataforma.ubicacion() ?: n.config.texto("ubicacion.manual").takeIf { it.contains(",") }?.split(",")?.let {
                Ubicacion(it[0].trim().toDouble(), it[1].trim().toDouble(), 0.0, "manual", ahora())
            }
            if (u == null) jo("error" to "sin posicion: activa la ubicacion en Ajustes > Ubicacion o pon una posicion fija")
            else jo("lat" to u.lat, "lon" to u.lon, "precision_m" to u.precision, "fuente" to u.fuente, "hace_s" to redondeo(ahora() - u.ts, 0),
                "mapa" to "https://www.openstreetmap.org/?mlat=${u.lat}&mlon=${u.lon}#map=16/${u.lat}/${u.lon}")
        })
        // ---------------------------------------------------------------- Termux: el PC de los agentes
        val ses = tipo("string", "sesion del terminal (opcional)")
        s.registrar(Herramienta("terminal_ejecutar", "Ejecuta una orden de bash en Termux, el PC Linux de los agentes dentro del movil " +
            "(apt/pkg, git, python, node, clang, curl...). Devuelve la salida y el codigo. Con fondo=true la deja en marcha (servidores, compilaciones largas)",
            props("orden" to tipo("string"), "carpeta" to tipo("string", "cambiar antes a esta carpeta"),
                "espera_s" to tipo("number", "segundos antes de cortarla (por defecto 120)"), "fondo" to tipo("boolean", def = false),
                "nombre" to tipo("string"), "sesion" to ses, req = listOf("orden")), "high", Ambito.TERMUX, listOf("code_exec")) { a, c ->
            val ti = n.terminal; val sid = a.optString("sesion").ifEmpty { c.sesion.ifEmpty { "agente" } }
            ti.soloLectura(sid).takeIf { it.isNotEmpty() }?.let { return@Herramienta jo("error" to it) }
            if (a.optString("carpeta").isNotEmpty()) ti.cambiarCarpeta(sid, a.optString("carpeta"))
            if (a.optBoolean("fondo")) jo("proceso" to ti.lanzar(a.getString("orden"), sid, a.optString("nombre")), "nota" to "Proceso de fondo en marcha: lee su salida con terminal_proceso")
            else ti.ejecutar(a.getString("orden"), sid, a.optDouble("espera_s", 120.0).coerceIn(1.0, 1800.0)) { x ->
                c.emitir(jo("type" to "terminal", "evento" to "salida", "sesion" to sid, "texto" to x.takeLast(4000)))
            }
        })
        s.registrar(Herramienta("terminal_codigo", "Ejecuta codigo en Termux: python, javascript (Node) o consola (bash). " +
            "Si falta el interprete lo instala con pkg",
            props("codigo" to tipo("string"), "lenguaje" to jo("type" to "string", "enum" to ja("python", "javascript", "consola"), "default" to "python"),
                "espera_s" to tipo("number"), "sesion" to ses, req = listOf("codigo")), "high", Ambito.TERMUX, listOf("code_exec")) { a, c ->
            val sid = a.optString("sesion").ifEmpty { c.sesion.ifEmpty { "agente" } }
            n.terminal.soloLectura(sid).takeIf { it.isNotEmpty() }?.let { return@Herramienta jo("error" to it) }
            n.terminal.codigo(a.optString("lenguaje", "python"), a.getString("codigo"), sid, a.optDouble("espera_s", 120.0))
        })
        s.registrar(Herramienta("python_exec", "Ejecuta codigo Python en Termux (instala python si falta) y devuelve la salida",
            props("code" to tipo("string"), req = listOf("code")), "high", Ambito.TERMUX, listOf("code_exec")) { a, _ ->
            Codigo.ejecutar(t, a.getString("code"), "python", 120.0)
        })
        s.registrar(Herramienta("terminal_proceso", "Procesos de fondo de Termux: lista, lanzar, leer su salida (desde = lo ya leido), escribir en su entrada o parar",
            props("accion" to jo("type" to "string", "enum" to ja("lista", "lanzar", "leer", "escribir", "parar")), "id" to tipo("string"),
                "orden" to tipo("string"), "texto" to tipo("string"), "desde" to tipo("integer"), "nombre" to tipo("string"), "sesion" to ses,
                req = listOf("accion")), "high", Ambito.TERMUX, listOf("code_exec")) { a, _ ->
            when (a.getString("accion")) {
                "lista" -> jo("procesos" to t.listaProcesos())
                "lanzar" -> t.lanzar(a.optString("orden").ifEmpty { falla(400, "falta orden") }, nombre = a.optString("nombre"))
                "leer" -> t.leerProceso(a.optString("id"), a.optLong("desde", 0))
                "escribir" -> t.escribirProceso(a.optString("id"), a.optString("texto"))
                "parar" -> t.pararProceso(a.optString("id"))
                else -> jo("error" to "accion desconocida")
            }
        })
        s.registrar(Herramienta("terminal_paquetes", "Paquetes de Termux (pkg/apt): instalar, buscar, lista de instalados o actualizar. " +
            "Asi se instalan entornos de desarrollo: python, nodejs, git, clang, rust, golang, openjdk-17...",
            props("accion" to jo("type" to "string", "enum" to ja("instalar", "buscar", "lista", "actualizar", "quitar")),
                "nombres" to tipo("string", "paquetes separados por espacios"), req = listOf("accion")), "high", Ambito.TERMUX) { a, _ ->
            val nombres = a.optString("nombres").replace(Regex("[^\\w.+\\- ]"), "")
            val orden = when (a.getString("accion")) {
                "instalar" -> "pkg install -y $nombres"; "buscar" -> "pkg search $nombres"; "lista" -> "pkg list-installed"
                "actualizar" -> "pkg update -y && pkg upgrade -y"; "quitar" -> "pkg uninstall -y $nombres"; else -> "true"
            }
            t.ejecutar("DEBIAN_FRONTEND=noninteractive $orden", esperaS = 1500.0, maxSalida = 6000)
        })
        val ruta = tipo("string", "ruta en Termux (relativa = desde ~) o absoluta")
        s.registrar(Herramienta("terminal_leer", "Lee un fichero de texto con numeros de linea, por tramos (desde, lineas). De una carpeta devuelve su contenido",
            props("ruta" to ruta, "desde" to tipo("integer", def = 1), "lineas" to tipo("integer", def = 400), "sesion" to ses, req = listOf("ruta")),
            "low", Ambito.RUTA, listOf("filesystem")) { a, _ -> Ficheros.leer(t, a.getString("ruta"), a.optInt("desde", 1), a.optInt("lineas", 400)) })
        s.registrar(Herramienta("terminal_escribir", "Crea o sustituye un fichero entero (guarda copia para deshacer). Para cambiar parte usa terminal_editar",
            props("ruta" to ruta, "contenido" to tipo("string"), "sesion" to ses, req = listOf("ruta", "contenido")),
            "medium", Ambito.RUTA, listOf("filesystem")) { a, c -> plan(a, c) ?: Ficheros.escribir(t, a.getString("ruta"), a.getString("contenido")) })
        s.registrar(Herramienta("terminal_editar", "Cambia en un fichero un texto exacto por otro («buscar» debe aparecer una vez, o todas=true); deshacer=true vuelve atras el ultimo cambio",
            props("ruta" to ruta, "buscar" to tipo("string"), "reemplazar" to tipo("string"), "todas" to tipo("boolean", def = false),
                "cambios" to jo("type" to "array", "items" to jo("type" to "object"), "description" to "[{buscar, reemplazar, todas}]"),
                "deshacer" to tipo("boolean", def = false), "sesion" to ses, req = listOf("ruta")),
            "medium", Ambito.RUTA, listOf("filesystem")) { a, c -> plan(a, c) ?: Ficheros.editar(t, a) })
        s.registrar(Herramienta("terminal_buscar", "Busca en una carpeta: con «patron» (expresion regular) en el contenido como grep; sin el lista la carpeta o los ficheros que casan con «ficheros» (src/**/*.py); arbol=true dibuja el arbol",
            props("patron" to tipo("string"), "ruta" to ruta, "ficheros" to tipo("string"), "limite" to tipo("integer", def = 120),
                "arbol" to tipo("boolean", def = false), "profundidad" to tipo("integer", def = 3), "sesion" to ses),
            "low", Ambito.RUTA, listOf("filesystem")) { a, _ -> Ficheros.buscar(t, a) })
        s.registrar(Herramienta("terminal_tareas", "Lista de tareas de un trabajo largo: pasala entera cada vez con el estado de cada una (pendiente, en_curso, hecha)",
            props("tareas" to jo("type" to "array", "items" to jo("type" to "object")), "sesion" to ses), "low", Ambito.INTERNO) { a, c ->
            jo("tareas" to n.terminal.tareas(a.optString("sesion").ifEmpty { c.sesion.ifEmpty { "agente" } }, a.optJSONArray("tareas")))
        })
        s.registrar(Herramienta("file_list", "Lista los ficheros de una carpeta: por defecto el home de Termux; acepta rutas absolutas (fuera de Termux pide permiso)",
            props("path" to tipo("string", def = "")), "low", Ambito.RUTA, listOf("filesystem")) { a, _ -> Ficheros.listar(t, a.optString("path")) })
        s.registrar(Herramienta("file_read", "Lee un fichero de texto (de Termux; fuera de Termux pide permiso)",
            props("path" to tipo("string"), "max_chars" to tipo("integer", def = 20000), req = listOf("path")), "low", Ambito.RUTA, listOf("filesystem")) { a, _ ->
            val f = t.real(a.getString("path"))
            if (!f.isFile) jo("error" to "no existe ${a.getString("path")}")
            else jo("path" to t.vista(f), "content" to f.readText().take(a.optInt("max_chars", 20000)), "size" to f.length())
        })
        s.registrar(Herramienta("file_write", "Escribe un fichero de texto (en Termux; fuera de Termux pide permiso)",
            props("path" to tipo("string"), "content" to tipo("string"), req = listOf("path", "content")), "medium", Ambito.RUTA, listOf("filesystem")) { a, _ ->
            Ficheros.escribir(t, a.getString("path"), a.getString("content"))
        })
    }
}

object Calculadora {
    fun evaluar(expr0: String): Double {
        val e = expr0.replace("^", "**").replace(",", ".").replace("×", "*").replace("÷", "/").replace(" ", "").lowercase()
        val p = Analizador(e)
        val v = p.expresion()
        if (p.i < e.length) throw IllegalArgumentException("expresion no permitida")
        return v
    }

    private class Analizador(val s: String) {
        var i = 0
        fun ver(t: String) = s.startsWith(t, i)
        fun expresion(): Double {
            var v = termino()
            while (i < s.length) when {
                ver("+") -> { i++; v += termino() }
                ver("-") -> { i++; v -= termino() }
                else -> return v
            }
            return v
        }
        fun termino(): Double {
            var v = potencia()
            while (i < s.length) when {
                ver("**") -> return v
                ver("//") -> { i += 2; v = floor(v / potencia()) }
                ver("*") -> { i++; v *= potencia() }
                ver("/") -> { i++; v /= potencia() }
                ver("%") -> { i++; v %= potencia() }
                else -> return v
            }
            return v
        }
        fun potencia(): Double {
            val b = unario()
            if (ver("**")) { i += 2; val ex = potencia(); if (abs(ex) > 1000) throw IllegalArgumentException("exponente demasiado grande"); return b.pow(ex) }
            return b
        }
        fun unario(): Double = when { ver("-") -> { i++; -unario() }; ver("+") -> { i++; unario() }; else -> atomo() }
        fun atomo(): Double {
            if (ver("(")) { i++; val v = expresion(); if (!ver(")")) throw IllegalArgumentException("falta )"); i++; return v }
            val m = Regex("^[a-z_][a-z0-9_]*").find(s.substring(i))
            if (m != null) {
                val nombre = m.value; i += nombre.length
                when (nombre) { "pi" -> return PI; "e" -> return E; "tau" -> return 2 * PI }
                if (!ver("(")) throw IllegalArgumentException("expresion no permitida: $nombre")
                i++
                val args = mutableListOf(expresion())
                while (ver(";") || ver("|")) { i++; args.add(expresion()) }
                if (!ver(")")) throw IllegalArgumentException("falta )"); i++
                val x = args[0]
                return when (nombre) {
                    "sqrt" -> sqrt(x); "sin" -> sin(x); "cos" -> cos(x); "tan" -> tan(x); "log" -> ln(x); "ln" -> ln(x)
                    "log10" -> log10(x); "log2" -> log2(x); "exp" -> exp(x); "floor" -> floor(x); "ceil" -> ceil(x); "abs" -> abs(x)
                    "asin" -> asin(x); "acos" -> acos(x); "atan" -> atan(x); "radians" -> Math.toRadians(x); "degrees" -> Math.toDegrees(x)
                    "round" -> Math.round(x).toDouble()
                    "factorial" -> { if (x < 0 || x > 170) throw IllegalArgumentException("factorial fuera de rango"); (1..x.toInt()).fold(1.0) { a, b -> a * b } }
                    else -> throw IllegalArgumentException("funcion no permitida: $nombre")
                }
            }
            val num = Regex("^\\d+(\\.\\d*)?(e[+-]?\\d+)?|^\\.\\d+").find(s.substring(i)) ?: throw IllegalArgumentException("expresion no permitida")
            i += num.value.length
            return num.value.toDouble()
        }
    }
}

object Web {
    private const val UA = "Mozilla/5.0 (Agente IA agent)"

    fun htmlATexto(raw0: String): String {
        var raw = Regex("(?is)<(script|style|noscript|svg|head).*?</\\1>").replace(raw0, " ")
        raw = Regex("(?i)<br\\s*/?>|</p>|</h\\d>|</li>|</div>").replace(raw, "\n")
        raw = Regex("<[^>]+>").replace(raw, " ")
        raw = desescapar(raw)
        return Regex("\\n\\s*\\n+").replace(Regex("[ \\t]+").replace(raw, " "), "\n\n").trim()
    }

    fun desescapar(t: String): String = t.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&#x27;", "'").replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
        .replace("&amp;", "&")

    private fun publica(url: String, privadas: Boolean) {
        val u = URL(url)
        if (u.protocol !in setOf("http", "https")) throw IllegalArgumentException("solo se permiten URLs http(s)")
        if (privadas) return
        for (ip in InetAddress.getAllByName(u.host)) if (ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress || ip.isAnyLocalAddress)
            throw IllegalArgumentException("no se permite acceder a direcciones de red locales")
    }

    fun leer(url: String, max: Int, desde: Int, privadas: Boolean): JSONObject {
        publica(url, privadas)
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true; c.connectTimeout = 15000; c.readTimeout = 20000
        c.setRequestProperty("User-Agent", UA)
        val st = c.responseCode
        publica(c.url.toString(), privadas)
        val bytes = (if (st >= 400) c.errorStream else c.inputStream)?.use { ins -> ins.readNBytes(5_000_000) } ?: ByteArray(0)
        val tipo = c.contentType ?: ""
        val cs = Regex("charset=([\\w-]+)").find(tipo)?.groupValues?.get(1) ?: "UTF-8"
        val raw = String(bytes, try { charset(cs) } catch (_: Exception) { Charsets.UTF_8 })
        val texto = if ("html" in tipo || raw.trimStart().take(15).lowercase().let { it.startsWith("<!doctype") || it.startsWith("<html") }) htmlATexto(raw) else raw
        val lim = maxOf(200, max); val off = maxOf(0, desde)
        val titulo = Regex("(?is)<title>(.*?)</title>").find(raw)?.groupValues?.get(1)?.trim()?.let { desescapar(it) } ?: ""
        val out = jo("url" to c.url.toString(), "status" to st, "title" to titulo, "text" to texto.drop(off).take(lim), "offset" to off, "total_chars" to texto.length)
        if (off + lim < texto.length) out.put("next_offset", off + lim)
        return out
    }

    fun buscar(q: String, max: Int): JSONObject {
        val c = URL("https://html.duckduckgo.com/html/").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 20000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write("q=${URLEncoder.encode(q, "UTF-8")}".toByteArray()) }
        val html = c.inputStream.bufferedReader().readText()
        val res = JSONArray()
        for (m in Regex("(?s)<a rel=\"nofollow\" class=\"result__a\" href=\"([^\"]+)\">(.*?)</a>.*?class=\"result__snippet\"[^>]*>(.*?)</a>").findAll(html)) {
            var href = m.groupValues[1]
            if ("uddg=" in href) href = URLDecoder.decode(href.substringAfter("uddg=").substringBefore("&"), "UTF-8")
            res.put(jo("title" to htmlATexto(m.groupValues[2]), "url" to href, "snippet" to htmlATexto(m.groupValues[3])))
            if (res.length() >= max) break
        }
        return jo("query" to q, "results" to res)
    }
}

object Codigo {
    fun ejecutar(t: Termux, codigo: String, lenguaje: String, espera: Double): JSONObject {
        val dir = File(t.home, ".agente-ia/codigo").apply { mkdirs() }
        val (ext, interp, paquete) = when (lenguaje) {
            "javascript" -> Triple("js", "node", "nodejs"); "consola" -> Triple("sh", "bash", "bash"); else -> Triple("py", "python3", "python")
        }
        val f = File(dir, "celda-${System.currentTimeMillis()}.$ext")
        f.writeText(codigo)
        val rutaVista = t.rutaOrden(f)
        val orden = "command -v $interp >/dev/null 2>&1 || (DEBIAN_FRONTEND=noninteractive pkg install -y $paquete >/dev/null 2>&1); $interp \"$rutaVista\""
        val r = t.ejecutar(orden, esperaS = espera.coerceIn(1.0, 1800.0))
        f.delete()
        return r.put("lenguaje", lenguaje)
    }
}

object Ficheros {
    fun leer(t: Termux, ruta: String, desde: Int, lineas: Int): JSONObject {
        val f = t.real(ruta)
        if (f.isDirectory) return listar(t, ruta)
        if (!f.isFile) return jo("error" to "no existe ${t.vista(f)}")
        if (f.length() > 20_000_000) return jo("error" to "fichero demasiado grande (${f.length()} bytes)")
        val todas = f.readLines()
        val ini = maxOf(1, desde)
        val trozo = todas.drop(ini - 1).take(maxOf(1, lineas))
        return jo("ruta" to t.vista(f), "lineas_totales" to todas.size, "desde" to ini,
            "contenido" to trozo.mapIndexed { i, l -> "${(ini + i).toString().padStart(5)}│$l" }.joinToString("\n"),
            "sigue" to (ini - 1 + trozo.size < todas.size))
    }

    fun escribir(t: Termux, ruta: String, contenido: String): JSONObject {
        val f = t.real(ruta)
        f.parentFile?.mkdirs()
        if (f.isFile) f.copyTo(File(f.path + ".deshacer"), true)
        f.writeText(contenido)
        return jo("ruta" to t.vista(f), "bytes" to f.length(), "lineas" to contenido.count { it == '\n' } + 1)
    }

    fun editar(t: Termux, a: JSONObject): JSONObject {
        val f = t.real(a.getString("ruta"))
        val copia = File(f.path + ".deshacer")
        if (a.optBoolean("deshacer")) {
            if (!copia.isFile) return jo("error" to "no hay cambio que deshacer")
            copia.copyTo(f, true); return jo("ruta" to t.vista(f), "deshecho" to true)
        }
        if (!f.isFile) return jo("error" to "no existe ${t.vista(f)}")
        var texto = f.readText()
        val cambios = a.optJSONArray("cambios")?.objetos() ?: listOf(jo("buscar" to a.optString("buscar"), "reemplazar" to a.optString("reemplazar"), "todas" to a.optBoolean("todas")))
        var hechos = 0
        for (c in cambios) {
            val b = c.optString("buscar"); val r = c.optString("reemplazar")
            if (b.isEmpty()) return jo("error" to "falta «buscar»")
            val veces = texto.windowed(b.length, 1).count { it == b }
            if (veces == 0) return jo("error" to "no se encuentra el texto a buscar en ${t.vista(f)}")
            if (veces > 1 && !c.optBoolean("todas")) return jo("error" to "«buscar» aparece $veces veces: añade contexto o usa todas=true")
            texto = if (c.optBoolean("todas")) texto.replace(b, r) else texto.replaceFirst(b, r)
            hechos += if (c.optBoolean("todas")) veces else 1
        }
        f.copyTo(copia, true)
        f.writeText(texto)
        return jo("ruta" to t.vista(f), "cambios" to hechos)
    }

    fun listar(t: Termux, ruta: String): JSONObject {
        val d = t.real(ruta)
        if (!d.isDirectory) return jo("error" to "no es una carpeta: ${t.vista(d)}")
        val items = (d.listFiles() ?: emptyArray()).sortedWith(compareBy({ !it.isDirectory }, { it.name })).take(500).map {
            jo("name" to it.name, "dir" to it.isDirectory, "size" to if (it.isFile) it.length() else 0)
        }
        return jo("path" to t.vista(d), "items" to items)
    }

    fun buscar(t: Termux, a: JSONObject): JSONObject {
        val raiz = t.real(a.optString("ruta"))
        val lim = a.optInt("limite", 120)
        val prof = a.optInt("profundidad", 3)
        val saltar = setOf(".git", "node_modules", "__pycache__", ".venv", "venv", "build", "dist", ".gradle")
        fun recorrer() = raiz.walkTopDown().onEnter { it == raiz || it.name !in saltar }
        if (a.optBoolean("arbol")) {
            val l = ArrayList<String>()
            raiz.walkTopDown().maxDepth(prof).onEnter { it == raiz || it.name !in saltar }.forEach {
                if (l.size < lim) l.add("  ".repeat(it.relativeTo(raiz).path.count { c -> c == '/' } + if (it == raiz) 0 else 1) + it.name + if (it.isDirectory) "/" else "")
            }
            return jo("ruta" to t.vista(raiz), "arbol" to l.joinToString("\n"))
        }
        val patronF = a.optString("ficheros").takeIf { it.isNotEmpty() }?.let { glob ->
            Regex("^" + glob.replace(".", "\\.").replace("**/", "(.*/)?").replace("*", "[^/]*").replace("?", ".") + "$")
        }
        val pat = a.optString("patron")
        if (pat.isEmpty()) {
            val fs = recorrer().filter { it.isFile && (patronF == null || patronF.matches(it.relativeTo(raiz).path)) }.take(lim).map { t.vista(it) }.toList()
            return jo("ruta" to t.vista(raiz), "ficheros" to fs)
        }
        val rx = Regex(pat)
        val hits = ArrayList<String>()
        for (f in recorrer().filter { it.isFile && it.length() < 5_000_000 && (patronF == null || patronF.matches(it.relativeTo(raiz).path)) }) {
            try {
                f.useLines { ls -> ls.forEachIndexed { i, l -> if (hits.size < lim && rx.containsMatchIn(l)) hits.add("${t.vista(f)}:${i + 1}: ${l.take(300)}") } }
            } catch (_: Exception) {}
            if (hits.size >= lim) break
        }
        return jo("ruta" to t.vista(raiz), "coincidencias" to hits, "total" to hits.size)
    }
}
