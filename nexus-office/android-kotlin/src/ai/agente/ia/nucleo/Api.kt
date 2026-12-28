package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/*
 * Rutas de la API con las mismas formas de respuesta que server/app.py, para que la interfaz web (nexus/web) funcione
 * sin cambios. Lo que aun no se ha portado responde 501 «Aun no disponible en la edicion Kotlin» y las vistas de las
 * fases siguientes las marca kotlin.js en la interfaz.
 */
class Api(private val n: Nucleo) {
    private val log = Log("api")
    @Volatile private var estadoAvatar = jo("estado" to "idle", "nivel" to null, "t" to 0)
    /** Modelos GGUF de texto instalados con su motor y la mejor velocidad medida (vista SISTEMA). */
    private fun modelosMotor(): List<JSONObject> {
        val activo = n.modelos.activo("llm")?.optString("id")
        val tps = n.hardware.estadoAjuste().optJSONObject("state")?.optDouble("best_tps", 0.0) ?: 0.0
        return n.modelos.lista().filter { it.optString("kind") == "llm" && it.optString("format") == "gguf" }
            .sortedByDescending { it.optString("id") == activo }
            .map { e -> jo("id" to e.optString("id"), "nombre" to e.optString("name", e.optString("id")), "motor" to "llamaserver",
                "instalado" to n.motor.disponible(), "motivo" to if (n.motor.disponible()) "" else "llama-server no esta en la APK",
                "caido" to false, "tps" to if (e.optString("id") == activo && tps > 0) tps else null, "acelerador_medido" to n.hardware.perfilLlm().optString("device")) }
    }

    private val locales = setOf("127.0.0.1", "0:0:0:0:0:0:0:1", "::1", "localhost")

    private fun admin(p: Peticion) { if (!p.admin) falla(403, "Requiere modo administrador") }

    fun registrar(s: ServidorHttp) {
        s.antes = antes@{ p ->
            p.admin = n.tokenValido(p.cabeceras["x-admin-token"])
            // puerto de acceso remoto: todo exige un dispositivo emparejado, venga de donde venga
            if (p.remoto) { n.remoto.puerta(p); return@antes }
            // red local: igual que la Python, fuera del propio movil hace falta la clave de red
            if (p.cliente !in locales && p.ruta.startsWith("/api/") && p.ruta != "/api/ping") {
                val clave = p.cabeceras["x-nexus-key"] ?: p.q("key").ifEmpty { Regex("nexus_key=([^;]+)").find(p.cabeceras["cookie"] ?: "")?.groupValues?.get(1) ?: "" }
                if (clave.isEmpty() || clave != claveRed()) falla(401, "Clave de red requerida")
            }
        }
        estaticos(s)
        sistema(s)
        chat(s)
        memoria(s)
        agentes(s)
        modelos(s)
        hardware(s)
        termux(s)
        n.coop.registrar(s)
        n.remoto.registrar(s)
        pendientes(s)
        websocket(s)
    }

    private fun claveRed(): String {
        var k = n.config.texto("server.lan_key")
        if (k.isEmpty()) { k = n.nuevoToken().take(12); n.config.poner("server.lan_key", k) }
        return k
    }

    // ------------------------------------------------------------ interfaz web
    private fun web(ruta: String): Respuesta? {
        val datos = n.plataforma.recurso("web/$ruta") ?: return null
        val etag = "\"${Integer.toHexString(datos.contentHashCode())}-${datos.size}\""
        return Respuesta(200, ServidorHttp.tipoMime(ruta), datos, mapOf("Cache-Control" to "no-cache", "ETag" to etag))
    }

    private fun estaticos(s: ServidorHttp) {
        s.get("/") { _ ->
            val html = n.plataforma.recurso("web/index.html")?.let { String(it, Charsets.UTF_8) } ?: falla(500, "Falta la interfaz web en la APK")
            // la edicion Kotlin anade su script (marca las vistas aun no portadas y habla con la app Android)
            Respuesta.texto(html.replace("</body>", "<script src=\"/static/js/kotlin.js\"></script>\n</body>"), "text/html; charset=utf-8")
        }
        s.get("/sw.js") { _ -> web("sw.js") ?: falla(404, "Not Found") }
        s.get("/manifest.webmanifest") { _ -> web("manifest.webmanifest") ?: falla(404, "Not Found") }
        s.get("/favicon.ico") { _ -> web("icon.svg") ?: falla(404, "Not Found") }
        s.estatico("/static/") { r -> if (".." in r) null else web(r) }
        s.estatico("/outputs/") { r ->
            val f = File(n.plataforma.datos, "outputs/$r")
            if (".." in r || !f.isFile) null else Respuesta(200, ServidorHttp.tipoMime(f.name), fichero = f)
        }
    }

    // ------------------------------------------------------------ estado, administrador, ajustes
    private fun sistema(s: ServidorHttp) {
        s.get("/api/ping") { _ -> jo("nexus" to true, "version" to VERSION, "name" to n.config.texto("user.assistant_name", "Agente IA"), "edicion" to EDICION) }
        s.get("/api/status") { p ->
            val perfil = n.hardware.perfilPublico()
            jo("version" to VERSION, "edicion" to EDICION, "name" to n.config.texto("user.assistant_name", "Agente IA"), "admin" to p.admin,
                "has_pin" to n.config.tienePin(),
                "profile" to jo("id" to perfil.opt("id"), "tier" to perfil.opt("tier"), "accelerator" to perfil.opt("accelerator"),
                    "device_name" to perfil.opt("device_name"), "ram_gb" to perfil.opt("ram_gb"), "vram_gb" to 0.0),
                "npu" to perfil.opt("npu"), "llm" to n.llm.estado(),
                "image" to jo("model" to null, "runtime" to null, "engine" to "escena"),
                "voice" to jo("tts" to ja("browser"), "stt" to ja("browser"), "tts_active" to "browser", "stt_active" to "browser", "stt_model" to "base"),
                "memory" to n.memoria.estadisticas(), "graph" to n.memoria.estadisticasGrafo(),
                "rag" to n.rag.estadisticas(), "tuning" to JSONArray(),
                "assist" to jo("embedder" to "lexico", "semantic" to false, "last" to JSONObject()),
                "coop" to jo("running" to false, "peers" to 0, "vip" to ""),
                "pending_approvals" to n.supervisor.listaPendientes().length(), "pending_proposals" to 0,
                "suggest_smaller_model" to (n.hardware.consejoModelo() != null), "perfil_hw" to "Automático",
                "termux" to n.termux.estado())
        }
        s.post("/api/admin/setup") { p ->
            if (n.config.tienePin()) falla(400, "Ya existe un PIN; inicia sesion")
            n.config.ponerPin(p.texto("pin"))
            jo("token" to n.nuevoToken())
        }
        s.post("/api/admin/login") { p ->
            if (!n.config.comprobarPin(p.texto("pin"))) { Thread.sleep(1000); falla(401, "PIN incorrecto") }
            jo("token" to n.nuevoToken())
        }
        s.post("/api/admin/logout") { p -> n.cerrarToken(p.cabeceras["x-admin-token"]); jo("ok" to true) }
        s.post("/api/admin/pin") { p -> admin(p); n.config.ponerPin(p.texto("pin")); jo("ok" to true) }
        s.post("/api/admin/shutdown") { p -> admin(p); Thread { Thread.sleep(500); n.parar() }.start(); jo("ok" to true) }
        s.get("/api/admin/logs") { p -> admin(p); jo("lines" to Registro.ultimas(p.qEnt("n", 200))) }
        s.get("/api/config") { p -> n.config.vista(p.admin) }
        s.put("/api/config") { p ->
            val aplicados = n.config.actualizar(p.json(), p.admin)
            val claves = aplicados.keys().asSequence().toList()
            if (claves.any { it.startsWith("llm.") || it.startsWith("hardware.") }) n.motor.parar()
            jo("applied" to aplicados)
        }
        s.get("/api/monitor") { _ -> n.monitor.vivo() }
        s.get("/api/lan") { p ->
            if (p.cliente !in locales) falla(403, "Solo desde el propio equipo")
            val enRed = n.config.texto("server.host", "127.0.0.1") !in listOf("127.0.0.1", "localhost")
            jo("key" to claveRed(), "listening_lan" to enRed, "port" to n.servidor.puerto,
                "urls" to JSONArray(Direcciones.overlay().sortedBy { it.optString("kind") != "lan" }.map { it.getString("ip") }.filter { !it.startsWith("169.254.") }
                    .map { "http://$it:${n.servidor.puerto}/?key=${claveRed()}" }))
        }
        s.post("/api/lan/enable") { p ->
            admin(p)
            n.config.poner("server.host", if (p.json().optBoolean("enabled")) "0.0.0.0" else "127.0.0.1"); claveRed()
            jo("host" to n.config.texto("server.host"), "restart_required" to true)
        }
        s.get("/api/service") { _ -> jo("kind" to "android", "registered" to "android", "supported" to true, "admin_os" to false, "port" to n.servidor.puerto) }
        s.get("/api/agentes/actividad") { _ -> jo("eventos" to n.actividades()) }
        s.get("/api/edicion") { _ -> jo("edicion" to EDICION, "version" to VERSION, "pendiente" to PENDIENTE) }
    }

    // ------------------------------------------------------------ chat, sesiones, aprobaciones
    private fun chat(s: ServidorHttp) {
        s.get("/api/sessions") { _ -> n.memoria.sesiones() }
        s.get("/api/sessions/{sid}") { p -> n.memoria.historial(p.p("sid"), 200) }
        s.delete("/api/sessions/{sid}") { p -> n.memoria.borrarSesion(p.p("sid")); jo("ok" to true) }
        s.post("/api/feedback") { p ->
            val mid = p.json().optLong("message_id"); val sc = p.json().optInt("score")
            val r = n.aprendizaje.retroalimentacion(mid, sc, p.texto("comment"))
            n.db.uno("SELECT * FROM messages WHERE id=?", mid)?.let { m ->
                val q = n.db.uno("SELECT content FROM messages WHERE session_id=? AND id<? AND role='user' ORDER BY id DESC LIMIT 1", m.txt("session_id"), mid)
                n.salon.alOpinar(m.txt("agent"), q?.txt("content") ?: "", sc)
            }
            r
        }
        s.post("/api/chat") { p ->
            val sid = n.memoria.asegurarSesion(p.campo("session_id")?.toString(), p.texto("text").take(50))
            n.agentes.ejecutar(p.texto("agent", "auto"), p.texto("text"), sid).put("session_id", sid)
        }
        s.post("/api/approvals/{pid}") { p ->
            val ok = n.supervisor.resolver(p.p("pid"), p.json().optBoolean("approve"), p.admin)
            n.difundir(jo("type" to "approval_resolved", "id" to p.p("pid"), "approved" to p.json().optBoolean("approve")))
            jo("ok" to ok)
        }
        s.get("/api/tools") { _ ->
            jo("tools" to n.supervisor.herramientas.values.map { it.ficha() }, "policy" to n.config.obj("tools.policy"),
                "pending" to n.supervisor.listaPendientes())
        }
        s.post("/api/tools/{name}/enabled") { p ->
            admin(p)
            val h = n.supervisor.herramientas[p.p("name")] ?: falla(404, "Herramienta desconocida")
            h.activa = p.json().optBoolean("enabled", true)
            val off = n.config.lista("tools.disabled").textos().toMutableSet()
            if (h.activa) off.remove(h.nombre) else off.add(h.nombre)
            n.config.poner("tools.disabled", JSONArray(off.toList()))
            jo("ok" to true)
        }
        s.get("/api/tools/audit") { p -> admin(p); n.supervisor.auditoria(p.qEnt("limit", 100)) }
        s.get("/api/proposals") { _ -> JSONArray() }
    }

    // ------------------------------------------------------------ memoria y grafo
    private fun memoria(s: ServidorHttp) {
        s.get("/api/memory") { p -> jo("items" to n.memoria.listar(p.q("kind"), p.qEnt("limit", 100), p.qEnt("offset", 0)), "stats" to n.memoria.estadisticas()) }
        s.get("/api/memory/search") { p -> n.memoria.buscar(p.q("q"), p.qEnt("k", 10), minimo = 0.0) }
        s.post("/api/memory") { p ->
            val id = n.memoria.recordar(p.texto("content"), p.texto("kind", "note"), 0.8, "manual")
            n.aprendizaje.aprenderTexto(p.texto("content"))
            n.difundir(jo("type" to "graph_update"))
            jo("id" to id)
        }
        s.delete("/api/memory/{mid}") { p -> n.memoria.olvidar(p.p("mid").toLong()); jo("ok" to true) }
        s.get("/api/graph") { p ->
            val ambito = p.q("scope", "*")
            if (ambito !in setOf("*", "") && n.agentes.obtener(ambito) == null) falla(404, "Agente desconocido")
            n.memoria.grafo(p.qEnt("limit", 220), ambito)
        }
        s.get("/api/graph/scopes") { _ ->
            val tam = n.db.consulta("SELECT scope, COUNT(*) AS n FROM entities GROUP BY scope").associate { it.txt("scope") to it.ent("n") }
            val rel = n.db.consulta("SELECT scope, COUNT(*) AS n FROM relations GROUP BY scope").associate { it.txt("scope") to it.ent("n") }
                val docs = n.db.consulta("SELECT agent, COUNT(*) AS n FROM rag_docs GROUP BY agent").associate { it.txt("agent") to it.ent("n") }
            val out = JSONArray()
            out.put(jo("id" to "", "name" to "General", "icon" to "◎", "color" to "", "entities" to (tam[""] ?: 0), "relations" to (rel[""] ?: 0), "documents" to (docs[""] ?: 0)))
            n.agentes.lista().forEach { a ->
                val id = a.getString("id")
                out.put(jo("id" to id, "name" to a.optString("name"), "icon" to a.optString("icon"), "color" to a.optString("color"),
                    "entities" to (tam[id] ?: 0), "relations" to (rel[id] ?: 0), "documents" to (docs[id] ?: 0)))
            }
            out
        }
        s.delete("/api/graph/{eid}") { p ->
            admin(p)
            val id = p.p("eid").toLong()
            n.db.ejecutar("DELETE FROM relations WHERE src=? OR dst=?", id, id)
            n.db.ejecutar("DELETE FROM entities WHERE id=?", id)
            jo("ok" to true)
        }
        RutasConocimiento(n).registrar(s)
        n.medios.registrar(s)
        n.oficina.registrar(s)
        n.salon.registrar(s)
        n.mesa.registrar(s)
        n.avatares.registrar(s)
        n.mundo.registrar(s)
        n.terminal.registrar(s)
        n.instaladores.registrar(s)
    }

    // ------------------------------------------------------------ agentes
    private fun agentes(s: ServidorHttp) {
        s.get("/api/agents") { _ -> n.agentes.todos() }
        s.put("/api/agents") { p -> admin(p); n.agentes.guardar(p.json()) }
        s.delete("/api/agents/{aid}") { p -> admin(p); n.agentes.borrar(p.p("aid")); jo("ok" to true) }
    }

    // ------------------------------------------------------------ modelos
    private fun modelos(s: ServidorHttp) {
        s.get("/api/models") { _ ->
            jo("catalog" to n.modelos.lista(), "active" to n.modelos.activos(), "jobs" to n.modelos.trabajos.values.toList(),
                "sources" to ja(jo("id" to "huggingface", "name" to "Hugging Face", "url" to "https://huggingface.co")),
                "stt_models" to JSONObject(), "ollama" to JSONArray())
        }
        s.get("/api/models/recommended") { _ ->
            jo("items" to n.modelos.recomendados(), "profile" to n.hardware.perfilLlm().copia().put("tier", n.hardware.perfilPublico().opt("tier")))
        }
        s.get("/api/models/search") { p ->
            try { n.modelos.buscar(p.q("source", "huggingface"), p.q("q"), p.q("kind")) } catch (e: ErrorApi) { throw e } catch (e: Exception) { falla(502, "${p.q("source")}: ${e.message}") }
        }
        s.get("/api/models/files") { p ->
            try { n.modelos.archivos(p.q("source", "huggingface"), p.q("repo")) } catch (e: ErrorApi) { throw e } catch (e: Exception) { falla(502, "${p.q("source")}: ${e.message}") }
        }
        s.post("/api/models/download") { p -> jo("job" to n.modelos.descargar(p.texto("source", "huggingface"), p.texto("repo"), p.texto("file"), p.texto("kind"))) }
        s.post("/api/models/download-repo") { _ -> noPortado("descargar repositorios completos (elige un fichero GGUF)") }
        s.post("/api/models/recommended/{rid}") { p -> jo("job" to n.modelos.descargarRecomendado(p.p("rid"))) }
        s.post("/api/models/cancel/{jid}") { p -> n.modelos.cancelar(p.p("jid")); jo("ok" to true) }
        s.post("/api/models/import") { p -> admin(p); n.modelos.importar(p.texto("path"), p.json().optBoolean("copy_file"), p.texto("kind")) }
        s.post("/api/models/activate/{mid}") { p -> n.modelos.activar(p.p("mid")) }
        s.post("/api/models/activate-spec") { p -> admin(p); n.config.poner("llm.default_model", p.texto("spec")); n.motor.parar(); n.llm.estado() }
        s.delete("/api/models/{mid}") { p -> admin(p); n.modelos.borrar(p.p("mid"), p.q("files") == "true"); jo("ok" to true) }
    }

    // ------------------------------------------------------------ hardware, aceleradores, autoajuste
    private fun hardware(s: ServidorHttp) {
        s.get("/api/hardware") { _ ->
            val perfil = n.hardware.perfilPublico()
            jo("hardware" to n.hardware.infoHardware(), "profile" to perfil, "tuning" to JSONArray(),
                "deteccion" to jo("origen" to "android", "cambio" to false, "detalle" to ""),
                "tuning_state" to n.hardware.estadoAjuste(), "history" to JSONArray())
        }
        s.post("/api/hardware/redetect") { p -> admin(p); n.hardware.detectar(usarCache = false); jo("hardware" to n.hardware.infoHardware(), "profile" to n.hardware.perfilPublico()) }
        s.get("/api/android/autoajuste") { _ -> n.hardware.estadoAjuste() }
        s.post("/api/android/autoajuste/medir") { _ -> n.hardware.reiniciarAjuste(); n.hardware.estadoAjuste() }
        s.post("/api/android/autoajuste/modelo/{mid}") { p ->
            val id = p.p("mid")
            if (n.modelos.obtener(id) != null) n.modelos.activar(id) else jo("job" to n.modelos.descargarRecomendado(id))
        }
        s.get("/api/accel") { _ -> acel() }
        s.post("/api/accel") { p ->
            n.config.poner("hardware.accel", p.texto("accel", "auto"))
            n.hardware.olvidarCaidas()
            n.motor.parar()
            n.difundir(jo("type" to "status_changed"))
            acel()
        }
        s.post("/api/accel/test") { _ ->
            val t0 = System.currentTimeMillis()
            val texto = try { n.llm.completar("Responde solo: hola", 16) } catch (e: Exception) { falla(500, e.message ?: "fallo") }
            jo("ok" to texto.isNotEmpty(), "text" to texto, "seconds" to redondeo((System.currentTimeMillis() - t0) / 1000.0), "effective" to n.motor.efectivo, "accel" to acel())
        }
        s.get("/api/motores") { _ ->
            jo("chip" to (n.hardware.detectar().optJSONObject("soc")?.optString("name") ?: "cpu"), "plataforma" to "android-arm64",
                "matriz" to jo("orden" to ja(jo("motor" to "llamaserver", "acelerador" to "npu", "motivo" to "llama.cpp con Hexagon (NPU)"),
                    jo("motor" to "llamaserver", "acelerador" to "gpu", "motivo" to "llama.cpp con OpenCL (Adreno) o Vulkan"),
                    jo("motor" to "llamaserver", "acelerador" to "cpu", "motivo" to "llama.cpp en CPU (i8mm/dotprod)"))),
                "motores" to ja(jo("id" to "llamaserver", "nombre" to "llama.cpp (llama-server)", "formato" to "gguf", "instalado" to n.motor.disponible(),
                    "motivo" to "", "aplica" to true, "aceleradores" to ja("npu", "gpu", "cpu"))),
                "pendiente" to "Genie/QNN, LiteRT-LM, ONNX GenAI y ExecuTorch llegan en las siguientes fases de la edicion Kotlin",
                "modelos" to JSONArray(modelosMotor()), "banco_estado" to jo("en_marcha" to false, "paso" to "", "error" to ""),
                "config" to jo("motor" to "auto", "acelerador" to n.config.texto("hardware.android_accel")), "caidas" to JSONObject(),
                "activo" to "llamaserver", "elegido" to "llamaserver", "efectivo" to jo("dispositivo" to n.hardware.perfilLlm().optString("device")))
        }
        s.post("/api/motores/elegir") { p -> admin(p)
            p.texto("modelo").takeIf { it.isNotEmpty() }?.let { n.config.actualizar(jo("llm.default_model" to it), true); n.motor.parar() }
            jo("ok" to true) }
        s.post("/api/motores/banco") { _ -> falla(501, "El banco de motores llega en la fase 2 de la edicion Kotlin: el autoajuste ya mide con cada respuesta") }
        s.post("/api/motores/caidas/olvidar") { p -> admin(p); jo("ok" to true) }
        s.get("/api/runtimes") { _ -> jo("installed" to jo("llama" to ja("android"), "sd" to JSONArray()), "progress" to JSONObject(),
            "bundled" to jo("llama" to ja("android"), "sd" to JSONArray()), "recommended" to jo("llama" to ja("android"), "sd" to JSONArray()),
            "descriptions" to jo("llama" to "LLM (llama-server de la APK)", "sd" to "Generacion de imagen (fase 2)"), "active" to jo("llama" to "android")) }
        s.get("/api/drivers") { _ -> jo("gpus" to JSONArray(), "needs_update" to false, "note" to "En Android los drivers de la GPU y la NPU los pone el fabricante del movil.") }
        s.get("/api/beta/bench") { _ -> jo("pruebas" to JSONArray()) }
        s.get("/api/turnos") { _ -> jo("modo" to "auto", "alternando" to false, "capacidad" to jo("ram_mb" to n.hardware.ramLibreMb(), "vram_mb" to 0),
            "necesidad" to jo("ram_mb" to 0, "vram_mb" to 0, "por_tipo" to JSONObject()), "ram_total_mb" to (n.hardware.ramGb() * 1024).toInt(),
            "ram_disponible_mb" to n.hardware.ramLibreMb(), "gpu_dedicada" to false, "etapas_en_curso" to JSONArray(), "recargas" to 0, "modelos" to JSONArray(), "historial" to JSONArray()) }
        s.get("/api/ubicacion") { _ -> ubicacion() }
        s.get("/api/ubicacion/actual") { _ -> n.plataforma.ubicacion()?.let { u -> jo("lat" to u.lat, "lon" to u.lon, "precision" to u.precision, "fuente" to u.fuente, "ts" to u.ts) } ?: falla(404, "Sin posicion: activa la ubicacion de la app") }
    }

    private fun acel(): JSONObject {
        val d = n.hardware.detectar()
        val g = d.optJSONObject("gpu"); val np = d.optJSONObject("npu")
        val gpuOk = d.optJSONArray("devices")?.objetos()?.any { !Hardware.esNpu(it.optString("name")) } == true
        val npuOk = d.optJSONArray("devices")?.objetos()?.any { Hardware.esNpu(it.optString("name")) } == true
        val perfil = n.hardware.perfilLlm()
        return jo("gpu_llama" to JSONObject(), "gpu_error" to (d.optString("gpu_broken")), "gpus" to (if (g != null) ja(g) else JSONArray()),
            "perfil_hw" to "auto", "engine" to "llamaserver", "accel" to n.config.texto("hardware.accel", "auto"), "ask" to false,
            "engines" to ja(jo("id" to "auto", "label" to "Automático", "available" to true, "note" to "el mejor que haya"),
                jo("id" to "llamaserver", "label" to "llama-server (llama.cpp de la APK)", "available" to (n.motor.ejecutable("") != null), "note" to "")),
            "accels" to ja(jo("id" to "auto", "label" to "Automático", "available" to true, "note" to "NPU, luego GPU, luego CPU"),
                jo("id" to "cpu", "label" to "CPU", "available" to true, "note" to ""),
                jo("id" to "gpu", "label" to "GPU", "available" to gpuOk, "note" to if (gpuOk) (g?.optString("name") ?: "") else "llama.cpp no ve la GPU"),
                jo("id" to "npu", "label" to "NPU", "available" to npuOk, "note" to if (npuOk) (np?.optString("name") ?: "") else (np?.optString("reason") ?: "sin NPU compatible"))),
            "hardware" to jo("cpu" to d.optJSONObject("soc")?.optString("name"), "cores" to Runtime.getRuntime().availableProcessors(), "ram_gb" to n.hardware.ramGb(),
                "gpus" to (if (g != null) ja(g) else JSONArray()), "npus" to (if (np != null) ja(np) else JSONArray()), "android" to n.plataforma.esAndroid),
            "profile" to jo("accelerator" to if (Hardware.esNpu(perfil.optString("device"))) "npu" else if (perfil.optString("device").isNotEmpty()) "gpu" else "cpu",
                "device" to perfil.optString("device"), "gpu_layers" to perfil.optInt("gpu_layers")),
            "effective" to n.motor.efectivo, "selected" to n.llm.elegir().first)
    }

    private fun ubicacion(): JSONObject {
        val u = n.plataforma.ubicacion()
        return jo("activa" to n.config.bool("ubicacion.activa", true), "fuente" to "android",
            "fuentes" to ja(jo("id" to "android", "nombre" to "GPS del móvil", "disponible" to (u != null), "nota" to if (u != null) "" else "concede el permiso de ubicación a la app")),
            "navegador" to false, "manual" to "", "serie" to "", "gpsd" to "", "lugares" to JSONArray(),
            "ultima" to u?.let { jo("lat" to it.lat, "lon" to it.lon, "precision" to it.precision, "fuente" to it.fuente, "ts" to it.ts) },
            "privacidad" to "La posición no sale del móvil. Los agentes solo la ven si apruebas cada consulta (está fuera de Termux).")
    }

    // ------------------------------------------------------------ Termux (el PC de los agentes)
    private fun termux(s: ServidorHttp) {
        s.get("/api/termux") { _ -> n.termux.estado() }
        s.post("/api/termux/instalar") { _ ->
            Thread({ try { n.termux.asegurar(); n.difundir(jo("type" to "termux", "estado" to "instalado")) } catch (e: Exception) {
                log.error("Termux: ${e.message}"); n.difundir(jo("type" to "termux", "estado" to "error", "error" to e.message)) } }, "termux").start()
            jo("ok" to true)
        }
        s.post("/api/termux/ejecutar") { p -> admin(p); n.termux.ejecutar(p.texto("orden"), p.texto("carpeta"), p.json().optDouble("espera", 60.0)) }
        s.get("/api/termux/procesos") { _ -> n.termux.listaProcesos() }
        s.get("/api/termux/procesos/{id}") { p -> n.termux.leerProceso(p.p("id"), p.q("desde", "0").toLongOrNull() ?: 0) }
        s.delete("/api/termux/procesos/{id}") { p -> n.termux.pararProceso(p.p("id")) }
    }

    // ------------------------------------------------------------ vistas de fases siguientes
    private fun pendientes(s: ServidorHttp) {
        // Lo que la interfaz pide sola al arrancar o al abrir las vistas que si estan portadas: respuestas vacias validas
        // estado del avatar para relojes y placas (fase 4): se guarda el ultimo para quien lo pida
        s.post("/api/dispositivos/estado") { p -> estadoAvatar = jo("estado" to p.texto("estado", "idle"), "nivel" to p.campo("nivel"), "t" to ahora()); estadoAvatar }
        s.get("/api/dispositivos/estado") { _ -> estadoAvatar }
        s.get("/api/downloads") { _ -> jo("folder" to File(n.plataforma.datos, "descargas").path, "host" to "android-arm64", "host_label" to "Android", "files" to JSONArray()) }
        s.get("/api/hw/perfiles") { _ -> jo("perfiles" to JSONArray(), "activo" to "auto", "gpu" to "", "gpus" to JSONArray(),
            "modelos" to JSONArray(n.modelos.lista().filter { it.optString("kind") == "llm" }.map { jo("id" to it.optString("id"), "name" to it.optString("name"), "size_gb" to redondeo(it.optDouble("size", 0.0) / 1073741824, 1)) }),
            "modelo_activo" to n.config.texto("llm.default_model"), "llm" to JSONObject(), "campos" to JSONArray()) }
        s.get("/api/nube") { _ -> jo("proveedor" to "", "proveedores" to JSONArray(), "configurado" to false, "pendiente" to true) }
        s.get("/api/freellmapi") { _ ->
            jo("url" to n.config.texto("freellmapi.url"), "modelo" to n.config.texto("freellmapi.modelo", "auto"), "clave" to if (n.config.texto("freellmapi.clave").isNotEmpty()) "********" else "",
                "disponible" to n.llm.disponible("freellmapi"), "incluida" to false, "en_marcha" to false, "error" to n.llm.flUltimoError,
                "nota" to "En el móvil FreeLLMAPI se usa como endpoint: pon la URL del PC o servidor donde corre.")
        }
        s.put("/api/freellmapi") { p ->
            admin(p)
            val b = p.json()
            for (k in listOf("url", "modelo", "clave")) if (b.has(k) && b.optString(k) != "********") n.config.poner("freellmapi.$k", b.optString(k))
            jo("ok" to true)
        }
        s.get("/api/sessions/{sid}/hilo") { _ -> jo("resumen" to "", "notas" to JSONArray(), "mensajes" to 0, "pendiente" to true) }
    }

    // ------------------------------------------------------------ WebSocket del chat
    private fun websocket(s: ServidorHttp) {
        s.alAbrirWs = { ws -> ws.enviar(jo("type" to "hello", "version" to VERSION, "edicion" to EDICION)) }
        s.alMensajeWs = { ws, texto ->
            val d = try { JSONObject(texto) } catch (_: Exception) { JSONObject() }
            when (d.optString("type")) {
                "ping" -> ws.enviar(jo("type" to "pong"))
                "chat" -> Thread({
                    val emitir: (JSONObject) -> Unit = { e -> if (ws.abierta) ws.enviar(e) }
                    try {
                        val sid = n.memoria.asegurarSesion(d.textoONulo("session_id")?.takeIf { it.isNotEmpty() }, d.optString("text").take(50))
                        emitir(jo("type" to "session", "session_id" to sid))
                        val imgs = (d.optJSONArray("images")?.textos() ?: emptyList()).map { it.substringAfter(",") }.take(4)
                        n.agentes.ejecutar(d.optString("agent", "auto"), d.optString("text"), sid, imgs, emitir, vivo = d.optBoolean("live"))
                    } catch (e: Exception) {
                        log.error("Error en el chat: ${e.javaClass.simpleName}: ${e.message}")
                        emitir(jo("type" to "error", "message" to (e.message ?: e.javaClass.simpleName)))
                        emitir(jo("type" to "state", "state" to "idle"))
                    }
                }, "chat").apply { isDaemon = true }.start()
            }
        }
    }

    companion object {
        /** Vistas de la interfaz que llegan en fases siguientes (kotlin.js las marca y no las abre). */
        val PENDIENTE = jo("herrero" to 4, "devices" to 4)
    }
}
