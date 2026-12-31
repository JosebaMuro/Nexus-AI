package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/*
 * El nucleo de Agente IA en Kotlin: une los servicios (lo que hace core.Services en la edicion Python) y arranca
 * el servidor HTTP/WebSocket que sirve la misma interfaz web. Corre igual en el movil (PlataformaAndroid) que en
 * el PC para las pruebas (PlataformaJvm).
 */
class Nucleo(val plataforma: Plataforma) {
    private val log = Log("nucleo")
    val inicio = ahora()

    val config: Config
    val db: Sql
    val memoria: Memoria
    val aprendizaje: Aprendizaje
    val monitor = Monitor()
    val hardware: Hardware
    val modelos: Modelos
    val motor: MotorLlama
    val llm: GestorLlm
    val termux: Termux
    val supervisor: Supervisor
    val agentes: Agentes
    val rag: Rag
    val embeddings: Embeddings
    val grafo: GestorGrafo
    val medios: Medios
    val oficina: Oficina
    val salon: Salon
    val mesa: Mesa
    val avatares by lazy { Avatares(this) }
    val mundo by lazy { Mundo(this) }
    val terminal by lazy { TerminalIA(this) }
    val instaladores by lazy { Instaladores(this) }
    val coop by lazy { Coop(this) }
    val remoto by lazy { AccesoRemoto(this) }
    val dispositivos by lazy { HubDispositivos(this) }
    val mcp by lazy { Mcp(this) }
    val propuestas by lazy { Propuestas(this) }
    val efesto = Efesto(this)   // motor de Efesto (proyecto Herrero) para la pestana HERRERO
    val servidor = ServidorHttp()

    private val tokens = ConcurrentHashMap<String, Double>()   // token de administrador -> caducidad
    private val actividades = ArrayDeque<JSONObject>()

    init {
        plataforma.datos.mkdirs()
        Registro.fichero = File(plataforma.datos, "logs/agente-ia.log").also { it.parentFile?.mkdirs() }
        val defectos = recursoJson("datos/config.json") as? JSONObject ?: JSONObject()
        config = Config(File(plataforma.datos, "config.json"), defectos)
        Paises.nucleo = this
        db = plataforma.abrirSql(File(plataforma.datos, "nexus.db"))
        memoria = Memoria(db, config.num("memory.decay_days", 30.0))
        aprendizaje = Aprendizaje(memoria)
        hardware = Hardware(this)
        modelos = Modelos(this)
        motor = MotorLlama(this)
        llm = GestorLlm(this)
        termux = Termux(this)
        supervisor = Supervisor(this)
        Incluidas.registrar(supervisor, this)
        config.lista("tools.disabled").textos().forEach { supervisor.herramientas[it]?.activa = false }
        salon = Salon(this)
        agentes = Agentes(this)
        rag = Rag(this)
        embeddings = Embeddings(this)
        grafo = GestorGrafo(this)
        RutasConocimiento(this).herramientas(supervisor)
        medios = Medios(this)
        oficina = Oficina(this)
        Thread({ oficina.asegurar() }, "oficina").apply { isDaemon = true }.start()
        medios.herramientas(supervisor)
        mesa = Mesa(this)
        mesa.herramientas(supervisor)
        efesto.herramientas(supervisor)
        Thread({ try { mesa.arrancar() } catch (e: Exception) { log.aviso("Bolsa: ${e.message}") } }, "bolsa").apply { isDaemon = true }.start()
        mundo.herramientas(supervisor)
        propuestas.herramientas(supervisor)
        if (plataforma.javaClass.simpleName != "PlataformaPc" || System.getenv("NEXUS_SIN_MUNDO") == null) mundo.iniciar()
        config.lista("tools.disabled").textos().forEach { supervisor.herramientas[it]?.activa = false }
        monitor.arrancar()
        log.info("Agente IA $VERSION (edicion $EDICION) listo en ${plataforma.datos}")
    }

    // ------------------------------------------------------------ recursos de la APK
    fun abrirRecurso(ruta: String): InputStream? = plataforma.recurso(ruta)?.inputStream()

    fun recursoJson(ruta: String): Any? = try {
        plataforma.recurso(ruta)?.let { org.json.JSONTokener(String(it, Charsets.UTF_8)).nextValue() }
    } catch (e: Exception) { log.error("Recurso $ruta invalido: ${e.message}"); null }

    // ------------------------------------------------------------ eventos
    fun difundir(evento: JSONObject) = servidor.difundir(evento)

    /** Actividad reciente de cada agente (para la vista de agentes y el salon). */
    fun actividad(agente: String, e: JSONObject, texto: String) {
        val tipo = e.optString("type")
        if (tipo !in setOf("agent", "tool_call", "done", "error")) return
        synchronized(actividades) {
            actividades.addLast(jo("t" to ahora(), "agent" to agente, "type" to tipo, "tool" to e.optString("name"),
                "text" to (if (tipo == "done") e.optString("text") else texto).take(160)))
            while (actividades.size > 200) actividades.removeFirst()
        }
    }
    fun actividades(): JSONArray = synchronized(actividades) { JSONArray(actividades.toList().reversed()) }

    // ------------------------------------------------------------ administrador
    fun nuevoToken(): String {
        val b = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val t = b.joinToString("") { "%02x".format(it) }
        tokens[t] = ahora() + 8 * 3600
        return t
    }
    fun tokenValido(t: String?): Boolean {
        if (t.isNullOrEmpty()) return false
        val c = tokens[t] ?: return false
        if (c < ahora()) { tokens.remove(t); return false }
        return true
    }
    fun cerrarToken(t: String?) { if (t != null) tokens.remove(t) }

    // ------------------------------------------------------------ ciclo de vida
    fun arrancar(host: String = "127.0.0.1", puerto: Int = config.ent("server.port", 8775)) {
        Api(this).registrar(servidor)
        servidor.arrancar(host, puerto)
        log.info("Servidor en http://$host:${servidor.puerto}")
        Thread({
            try { remoto.aplicar() } catch (e: Exception) { log.aviso("Acceso remoto: ${e.message}") }
            if (config.bool("coop.enabled", false)) try { coop.arrancar() } catch (e: Exception) { log.aviso("LAN virtual: ${e.message}") }
            if (config.lista("mcp.servidores").length() > 0) mcp.conectar()
            try { propuestas.cargarTodas() } catch (e: Exception) { log.aviso("Herramientas de la comunidad: ${e.message}") }
        }, "red").apply { isDaemon = true }.start()
        Thread({ try { hardware.detectar() } catch (e: Exception) { log.aviso("Deteccion de hardware: ${e.message}") } }, "hardware").apply { isDaemon = true }.start()
    }

    fun parar() {
        try { remoto.parar() } catch (_: Exception) {}
        try { coop.parar() } catch (_: Exception) {}
        try { mcp.parar() } catch (_: Exception) {}
        try { servidor.parar() } catch (_: Exception) {}
        try { motor.parar() } catch (_: Exception) {}
        try { termux.pararTodo() } catch (_: Exception) {}
        try { efesto.parar() } catch (_: Exception) {}
        // los hilos de fondo tambien: si no, al reiniciar quedan dos Mundos y dos agentes de bolsa pidiendo a la vez
        try { mundo.parar() } catch (_: Exception) {}
        try { mesa.agente.detener() } catch (_: Exception) {}
        monitor.parar()
    }
}

/** Monitor de recursos (hardware/monitor.py): muestras de CPU y RAM cada 2 s, llamadas al LLM y errores. */
class Monitor {
    val sesion = java.util.UUID.randomUUID().toString().replace("-", "").take(10)
    private val inicio = ahora()
    private val muestras = ArrayDeque<JSONObject>()
    private val llamadas = ArrayList<JSONObject>()
    private val errores = ArrayList<JSONObject>()
    private var picoRam = 0.0
    private var cpuAcum = 0.0
    private var n = 0
    @Volatile private var activo = false
    private var previo: LongArray? = null

    fun arrancar() {
        if (activo) return
        activo = true
        Thread({
            while (activo) {
                try { muestra() } catch (_: Exception) {}
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
        }, "monitor").apply { isDaemon = true }.start()
    }
    fun parar() { activo = false }

    private fun cpu(): Double {
        // /proc/stat no se puede leer en Android 8+ desde apps: entonces se usa el tiempo de CPU del propio proceso
        val l = leerTexto(File("/proc/stat"))?.lineSequence()?.firstOrNull()
        val v = if (l != null && l.startsWith("cpu ")) l.split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }.toLongArray() else null
        if (v == null || v.size < 4) {
            val s = leerTexto(File("/proc/self/stat"))?.substringAfterLast(')')?.trim()?.split(" ") ?: return 0.0
            val t = (s.getOrNull(11)?.toLongOrNull() ?: 0) + (s.getOrNull(12)?.toLongOrNull() ?: 0)
            val ahora = longArrayOf(t, System.nanoTime())
            val p = previo; previo = ahora
            if (p == null || p.size != 2) return 0.0
            val nucleos = Runtime.getRuntime().availableProcessors()
            return redondeo(((t - p[0]) * 10.0 * 1e6 / (ahora[1] - p[1])) * 100 / nucleos, 1).coerceIn(0.0, 100.0)
        }
        val p = previo; previo = v
        if (p == null || p.size != v.size) return 0.0
        val total = v.sum() - p.sum()
        val ocioso = (v[3] + v.getOrElse(4) { 0 }) - (p[3] + p.getOrElse(4) { 0 })
        return if (total > 0) redondeo(100.0 * (total - ocioso) / total, 1) else 0.0
    }

    private fun muestra() {
        val mem = (leerTexto(File("/proc/meminfo")) ?: "").lines().associate { l ->
            val p = l.split(Regex(":\\s+")); p[0] to (p.getOrNull(1)?.split(" ")?.firstOrNull()?.toLongOrNull() ?: 0L)
        }
        val total = (mem["MemTotal"] ?: 0L).toDouble()
        val libre = (mem["MemAvailable"] ?: 0L).toDouble()
        val rss = (leerTexto(File("/proc/self/status")) ?: "").lines().firstOrNull { it.startsWith("VmRSS:") }
            ?.split(Regex("\\s+"))?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val c = cpu()
        val pct = if (total > 0) redondeo(100 * (total - libre) / total, 1) else 0.0
        val s = jo("t" to redondeo(ahora(), 1), "cpu" to c, "ram_pct" to pct, "ram_used_gb" to redondeo((total - libre) / 1048576, 2),
            "proc_rss_gb" to redondeo(rss / 1048576, 3))
        synchronized(this) {
            muestras.addLast(s); while (muestras.size > 300) muestras.removeFirst()
            picoRam = maxOf(picoRam, pct); cpuAcum += c; n++
        }
    }

    @Synchronized
    fun llamada(backend: String, modelo: String, ms: Long, caracteres: Int) {
        val tokens = maxOf(1, caracteres / 4)
        val s = ms / 1000.0
        llamadas.add(jo("backend" to backend, "model" to modelo, "tokens" to tokens, "seconds" to redondeo(s, 3),
            "tps" to if (s > 0) redondeo(tokens / s, 2) else 0.0, "ttft" to 0.0, "t" to ahora()))
        while (llamadas.size > 500) llamadas.removeAt(0)
    }

    @Synchronized
    fun error(tipo: String, mensaje: String) {
        errores.add(jo("kind" to tipo, "message" to mensaje.take(300), "t" to ahora()))
        while (errores.size > 200) errores.removeAt(0)
    }

    @Synchronized
    fun actual(): JSONObject = muestras.lastOrNull()?.copia() ?: JSONObject()

    @Synchronized
    fun resumen(): JSONObject {
        val c = llamadas.filter { it.optString("backend") != "builtin" }
        val tok = c.sumOf { it.optDouble("tokens") }; val secs = c.sumOf { it.optDouble("seconds") }
        return jo("session" to sesion, "started" to inicio, "duration_s" to (ahora() - inicio).toLong(), "clean_exit" to false,
            "llm_calls" to c.size, "avg_tps" to if (secs > 0) redondeo(tok / secs, 2) else 0.0,
            "avg_ttft" to 0.0, "peak_ram_pct" to picoRam, "peak_vram_pct" to 0.0,
            "avg_cpu" to if (n > 0) redondeo(cpuAcum / n, 1) else 0.0, "oom_errors" to errores.count { it.optString("kind") == "oom" },
            "errors" to errores.size, "settings" to JSONObject(), "recargas_modelos" to 0, "recargas_llm" to 0)
    }

    @Synchronized
    fun vivo(): JSONObject = jo("session" to sesion, "uptime_s" to (ahora() - inicio).toLong(), "current" to actual(),
        "samples" to JSONArray(muestras.toList().takeLast(90)), "llm_calls" to JSONArray(llamadas.takeLast(20)),
        "errors" to JSONArray(errores.takeLast(20)), "summary" to resumen())
}
