package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Centro de dispositivos de la app Kotlin: port de nexus/devices (hub.py y leds.py).
 *
 * Reparte el estado de Agente IA a las luces NexusLED (UDP 4210), al reloj y al avatar Pico W, y aplica los modos.
 * Grabar firmware por USB es cosa del escritorio: en el movil el panel lo explica. Las imagenes del Pico se dibujan
 * como SVG (la vista las muestra); el buffer de la pantalla de tinta lo sirve el Agente IA de escritorio.
 */

object Luces {
    const val PUERTO_UDP = 4210
    val ESTADOS = listOf("none", "idle", "listening", "thinking", "tool", "speaking", "success", "error", "alert")
    val NOMBRES = mapOf("none" to "Sin estado", "idle" to "En línea", "listening" to "Escuchando", "thinking" to "Pensando",
        "tool" to "Usando herramienta", "speaking" to "Hablando", "success" to "Hecho", "error" to "Error", "alert" to "Aviso")
}

class LucesLed(private val fichero: File) {
    private val log = Log("leds")
    var dispositivos: MutableList<JSONObject> = try { JSONObject(fichero.readText()).optJSONArray("devices")?.objetos()?.toMutableList() } catch (_: Exception) { null } ?: ArrayList()
        private set
    private var udp: DatagramSocket? = null

    private fun guardar() { fichero.parentFile?.mkdirs(); escribirAtomico(fichero, jo("devices" to JSONArray(dispositivos)).toString(1)) }
    private fun publico(d: JSONObject) = JSONObject(d.toString()).apply { remove("token"); put("auth", d.optString("token").isNotEmpty()) }
    fun lista(): JSONArray = synchronized(this) { JSONArray(dispositivos.map { publico(it) }) }
    fun obtener(id: String): JSONObject = synchronized(this) { dispositivos.firstOrNull { it.optString("id") == id } } ?: throw NoSuchElementException("dispositivo LED desconocido: $id")

    fun anadir(host0: String, puerto0: Int = 80, nombre: String = "", token: String = "", id0: String = ""): JSONObject {
        var host = host0.trim(); var puerto = puerto0
        if (host.count { it == ':' } == 1) { puerto = host.substringAfter(":").toIntOrNull() ?: puerto; host = host.substringBefore(":") }
        val info = try { http(jo("host" to host, "port" to puerto, "token" to token), "GET", "/api/info", null, 4000) } catch (e: Exception) {
            log.info("NexusLED $host:$puerto no responde al añadirlo: ${e.message}"); JSONObject()
        }
        val id = id0.ifEmpty { info.optString("id").ifEmpty { "$host:$puerto" } }
        val d = jo("id" to id, "name" to nombre.ifEmpty { info.optString("name").ifEmpty { "NexusLED $host" } }, "host" to host, "port" to puerto,
            "token" to token, "enabled" to true, "leds" to info.optInt("leds", 0), "version" to info.optString("version"), "follow_state" to true)
        synchronized(this) { dispositivos.removeAll { it.optString("id") == id }; dispositivos.add(d); guardar() }
        return publico(d).apply { remove("auth") }
    }

    fun actualizar(id: String, cambios: JSONObject): JSONObject = synchronized(this) {
        val d = obtener(id)
        for (k in listOf("name", "enabled", "follow_state", "token", "host", "port")) if (cambios.has(k) && !cambios.isNull(k)) d.put(k, cambios.get(k))
        guardar(); publico(d).apply { remove("auth") }
    }

    fun quitar(id: String) = synchronized(this) { dispositivos.removeAll { it.optString("id") == id }; guardar() }

    /** Busca NexusLED en la red local por difusion UDP (y en las IP indicadas). */
    fun buscar(hosts: List<String>, timeoutMs: Int = 1500): List<JSONObject> {
        val hallados = LinkedHashMap<String, JSONObject>()
        DatagramSocket().use { s ->
            s.broadcast = true; s.soTimeout = 250
            val q = "NEXUSLED?".toByteArray()
            repeat(2) {
                for (t in listOf("255.255.255.255") + hosts) try {
                    val h = t.substringBefore(":"); val p = t.substringAfter(":", "").toIntOrNull() ?: Luces.PUERTO_UDP
                    s.send(DatagramPacket(q, q.size, InetSocketAddress(InetAddress.getByName(h), p)))
                } catch (_: Exception) {}
                val fin = System.currentTimeMillis() + timeoutMs / 2
                val b = ByteArray(2048)
                while (System.currentTimeMillis() < fin) {
                    val pk = DatagramPacket(b, b.size)
                    try { s.receive(pk) } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
                    val info = try { JSONObject(String(b, 0, pk.length, Charsets.UTF_8)) } catch (_: Exception) { continue }
                    if (!info.has("nexusled")) continue
                    info.put("host", pk.address.hostAddress).put("udp_port", pk.port)
                    info.put("added", synchronized(this) { dispositivos.any { it.optString("id") == info.optString("id") } })
                    hallados[info.optString("id").ifEmpty { pk.address.hostAddress ?: "" }] = info
                }
            }
        }
        return hallados.values.toList()
    }

    private fun http(d: JSONObject, metodo: String, ruta: String, cuerpo: JSONObject?, timeoutMs: Int = 3000): JSONObject {
        val cab = if (d.optString("token").isNotEmpty()) mapOf("X-Nexus-Token" to d.optString("token")) else emptyMap()
        val r = Red.pedir("http://${d.optString("host")}:${d.optInt("port", 80)}$ruta", metodo, cabeceras = cab,
            cuerpo = cuerpo?.toString()?.toByteArray(), tipo = if (cuerpo != null) "application/json" else null, timeoutMs = timeoutMs)
        if (r.codigo >= 400) throw IllegalArgumentException("NexusLED ${d.optString("host")}: ${try { r.json().optString("error") } catch (_: Exception) { "" }.ifEmpty { r.texto }}")
        return if (r.texto.isBlank()) JSONObject() else try { JSONObject(r.texto) } catch (_: Exception) { jo("respuesta" to r.texto) }
    }

    fun llamar(id: String, metodo: String, ruta: String, cuerpo: JSONObject?): JSONObject {
        if (!ruta.startsWith("/api/")) throw IllegalArgumentException("ruta no permitida")
        return http(obtener(id), metodo, ruta, cuerpo)
    }

    /** Estado a todas las tiras que lo siguen (UDP, sin esperar respuesta). */
    fun enviarEstado(estado: String, nivel: Double?): Int {
        val idx = Luces.ESTADOS.indexOf(estado).takeIf { it >= 0 } ?: 1
        val lv = if (nivel == null) 255 else (nivel * 254).toInt().coerceIn(0, 254)
        val pkt = byteArrayOf('N'.code.toByte(), 'X'.code.toByte(), 'L'.code.toByte(), 2, idx.toByte(), lv.toByte(), 0, 0, 0, 0)
        var n = 0
        synchronized(this) {
            val s = udp ?: DatagramSocket().also { udp = it }
            for (d in dispositivos) {
                if (!d.optBoolean("enabled", true) || !d.optBoolean("follow_state", true)) continue
                try { s.send(DatagramPacket(pkt, pkt.size, InetSocketAddress(d.optString("host"), d.optInt("udp_port", Luces.PUERTO_UDP)))); n++ } catch (_: Exception) {}
            }
        }
        return n
    }
}

class HubDispositivos(private val n: Nucleo) {
    private val log = Log("dispositivos")
    val luces = LucesLed(File(n.plataforma.datos, "dispositivos/leds.json"))
    private var estado = "idle"; private var nivel = 0.0; private var desde = ahora(); private var seq = 0; private var texto = ""
    val clientes = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()

    companion object {
        val COLORES = mapOf("none" to "#000000", "idle" to "#00f0ff", "listening" to "#7cff6b", "thinking" to "#a66bff", "tool" to "#ffb020",
            "speaking" to "#ff3df2", "success" to "#28ff5a", "error" to "#ff1414", "alert" to "#ffb020")
        val CARAS = mapOf("idle" to "(◕‿‿◕)", "listening" to "(⊙‿‿⊙)", "thinking" to "(◔_◔ )", "tool" to "(•̀ᴗ•́ )و", "speaking" to "(ᵔ◡◡ᵔ)",
            "success" to "(★‿‿★)", "error" to "(╥☁╥ )", "alert" to "(⚆_⚆)", "none" to "(-__-)")
        val MODOS = listOf(
            jo("id" to "normal", "nombre" to "Normal", "icono" to "◆", "descripcion" to "Voz y luces como siempre",
                "config" to jo("user.voice_enabled" to true, "user.auto_speak" to false, "lounge.auto_meet" to true), "leds" to jo("bri" to 160)),
            jo("id" to "voz", "nombre" to "Manos libres", "icono" to "🎙", "descripcion" to "Responde siempre en voz alta",
                "config" to jo("user.voice_enabled" to true, "user.auto_speak" to true), "leds" to jo("bri" to 200)),
            jo("id" to "silencio", "nombre" to "Silencio", "icono" to "🔇", "descripcion" to "Sin voz y luces tenues",
                "config" to jo("user.voice_enabled" to false, "user.auto_speak" to false), "leds" to jo("bri" to 25)),
            jo("id" to "concentracion", "nombre" to "Concentración", "icono" to "🎯", "descripcion" to "Sin reuniones automáticas ni voz; respuestas breves",
                "config" to jo("user.auto_speak" to false, "lounge.auto_meet" to false, "user.response_style" to "breve"), "leds" to jo("bri" to 60)),
            jo("id" to "rendimiento", "nombre" to "Rendimiento", "icono" to "⚡", "descripcion" to "Perfil de hardware más potente",
                "config" to JSONObject(), "perfil_hw" to "rendimiento", "leds" to jo("bri" to 200)),
            jo("id" to "ahorro", "nombre" to "Ahorro", "icono" to "🔋", "descripcion" to "Perfil ligero: menos RAM y batería",
                "config" to JSONObject(), "perfil_hw" to "ahorro", "leds" to jo("bri" to 40)),
            jo("id" to "noche", "nombre" to "Noche", "icono" to "🌙", "descripcion" to "Luces apagadas y sin voz",
                "config" to jo("user.voice_enabled" to false, "user.auto_speak" to false), "leds" to jo("on" to false)))
    }

    @Synchronized fun ponerEstado(e0: String, niv: Double?, txt: String?): JSONObject {
        val e = if (e0 in COLORES) e0 else "idle"
        if (e != estado) { desde = ahora(); seq++ }
        estado = e
        if (niv != null) nivel = niv.coerceIn(0.0, 1.0)
        if (txt != null) texto = txt.take(120)
        luces.enviarEstado(e, niv)
        return instantanea()
    }

    fun instantanea(): JSONObject = jo("estado" to estado, "nombre" to (Luces.NOMBRES[estado] ?: estado), "color" to COLORES[estado], "nivel" to redondeo(nivel, 2),
        "desde" to desde, "seq" to seq, "texto" to texto, "modo" to modoActual(), "pico_version" to picoVersion())

    fun visto(id: String, tipo: String, ip: String) { if (id.isNotEmpty()) clientes[id] = jo("id" to id, "tipo" to tipo, "visto" to ahora(), "ip" to ip) }

    fun modos(): List<JSONObject> {
        val extra = n.config.lista("dispositivos.modos").objetos()
        val ids = extra.map { it.optString("id") }.toSet()
        return MODOS.filter { it.optString("id") !in ids } + extra
    }
    fun modoActual() = n.config.texto("dispositivos.modo", "normal").ifEmpty { "normal" }

    fun aplicarModo(id: String, origen: String): JSONObject {
        val m = modos().firstOrNull { it.optString("id") == id } ?: throw IllegalArgumentException("modo desconocido: $id")
        val cfg = m.optJSONObject("config") ?: JSONObject()
        for (k in cfg.keys()) if (listOf("admin.", "nube.", "server.", "remote.", "vpn.").none { k.startsWith(it) }) n.config.poner(k, cfg.get(k), false)
        n.config.poner("dispositivos.modo", id)
        m.optJSONObject("leds")?.let { l -> for (d in luces.dispositivos.toList()) if (d.optBoolean("enabled", true)) try { luces.llamar(d.optString("id"), "POST", "/api/state", l) } catch (_: Exception) {} }
        log.info("Modo $id activado${if (origen.isNotEmpty()) " desde $origen" else ""}")
        synchronized(this) { seq++ }
        return jo("modo" to id, "aplicado" to m)
    }

    fun resumenReloj(): JSONObject {
        val recientes = HashMap<String, JSONObject>()
        for (a in n.actividades().objetos()) recientes.putIfAbsent(a.optString("agent"), a)
        val agentes = n.agentes.lista().map { a ->
            val r = recientes[a.optString("id")]
            val activo = r != null && ahora() - r.optDouble("t") < 60 && r.optString("type") != "done"
            val est = if (!activo) "idle" else if (r!!.optString("type") == "tool_call") "tool" else "thinking"
            jo("id" to a.optString("id"), "nombre" to a.optString("name").take(22), "color" to a.optString("color"), "icono" to a.optString("icon"),
                "estado" to est, "escena" to est, "tarea" to (if (activo) r!!.optString("text").take(60) else ""), "segundos" to 0, "tareas" to 0)
        }.sortedWith(compareBy({ mapOf("tool" to 0, "thinking" to 1)[it.optString("estado")] ?: 9 }, { it.optString("nombre") }))
        return instantanea().put("agentes", JSONArray(agentes.take(24)))
            .put("modos", JSONArray(modos().map { jo("id" to it.optString("id"), "nombre" to it.optString("nombre"), "icono" to it.optString("icono")) }))
            .put("hora", SimpleDateFormat("HH:mm", Locale.ROOT).format(Date()))
    }

    fun picoVersion(): String {
        val nombre = n.config.texto("user.assistant_name", "Agente IA").ifEmpty { "Agente IA" }
        val estilo = n.config.texto("dispositivos.pico.estilo", "avatar")
        return MessageDigest.getInstance("SHA-1").digest("$nombre|$estilo|4".toByteArray()).joinToString("") { "%02x".format(it) }.take(10)
    }

    /** Vista previa del estado para la pantalla de tinta (250x122, blanco y negro) en SVG. */
    fun picoSvg(e0: String): String {
        val e = if (e0 in COLORES) e0 else "idle"
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val nombre = esc(n.config.texto("user.assistant_name", "Agente IA").take(16))
        val etiqueta = esc((Luces.NOMBRES[e] ?: e).uppercase())
        val extra = when (e) {
            "listening" -> (1..3).joinToString("") { i -> "<path d='M ${14 + 6 * i} ${98 - 6 * i} a ${6 * i} ${6 * i} 0 0 1 0 ${12 * i}' fill='none' stroke='#000' stroke-width='2'/>" }
            "thinking" -> (0..2).joinToString("") { i -> "<circle cx='${8 + i * 14}' cy='98' r='4'/>" }
            "speaking" -> listOf(6, 14, 20, 12, 8, 16).mapIndexed { i, h -> "<rect x='${4 + i * 8}' y='${98 - h / 2}' width='5' height='$h'/>" }.joinToString("")
            "tool" -> "<rect x='4' y='90' width='26' height='16' fill='none' stroke='#000' stroke-width='2'/><line x1='30' y1='98' x2='44' y2='98' stroke='#000' stroke-width='3'/>"
            else -> ""
        }
        return "<svg xmlns='http://www.w3.org/2000/svg' width='250' height='122' viewBox='0 0 250 122' font-family='DejaVu Sans, sans-serif' font-weight='bold'>" +
            "<rect width='250' height='122' fill='#fff'/><text x='4' y='16' font-size='13'>$nombre</text><line x1='4' y1='21' x2='246' y2='21' stroke='#000'/>" +
            "<text x='4' y='50' font-size='20'>${esc(CARAS[e] ?: "")}</text><text x='4' y='78' font-size='16'>$etiqueta</text>$extra</svg>"
    }

    private fun nexusParaDispositivos(): JSONObject {
        val puerto = n.servidor.puerto
        val ips = Direcciones.overlay().sortedBy { it.optString("kind") != "lan" }.map { it.getString("ip") }.filter { !it.startsWith("169.254.") && !it.startsWith("127.") }
        return jo("host" to (ips.firstOrNull()?.let { "$it:$puerto" } ?: ""), "key" to n.config.texto("server.lan_key"),
            "escucha_red" to (n.config.texto("server.host", "127.0.0.1") !in listOf("127.0.0.1", "localhost")))
    }

    fun registrar(s: ServidorHttp) {
        s.get("/api/dispositivos") { _ ->
            jo("estado" to instantanea(), "leds" to luces.lista(), "modos" to JSONArray(modos()), "modo" to modoActual(),
                "clientes" to JSONArray(clientes.values.filter { ahora() - it.optDouble("visto") < 120 }))
        }
        s.get("/api/dispositivos/estado") { p -> visto(p.q("cliente"), p.q("tipo", "web").ifEmpty { "web" }, p.cliente); instantanea() }
        s.post("/api/dispositivos/estado") { p ->
            val b = p.json()
            ponerEstado(b.optString("estado").ifEmpty { b.optString("state").ifEmpty { "idle" } }, if (b.has("nivel") && !b.isNull("nivel")) b.optDouble("nivel") else null,
                if (b.has("texto") && !b.isNull("texto")) b.optString("texto") else null)
        }
        s.get("/api/dispositivos/reloj") { p -> visto(p.q("cliente").ifEmpty { p.cliente }, "reloj", p.cliente); resumenReloj() }
        s.post("/api/dispositivos/modo") { p -> aplicarModo(p.texto("modo"), p.texto("origen")) }
        s.get("/api/dispositivos/pico/manifiesto") { _ ->
            jo("version" to picoVersion(), "ancho" to 250, "alto" to 122, "formato" to "MONO_HLSB 122x250 vertical",
                "estados" to JSONArray(Luces.ESTADOS.filter { it != "none" }), "buffer" to false,
                "nota" to "El buffer de la pantalla de tinta lo sirve Agente IA de escritorio; apunta el Pico W a tu PC.")
        }
        s.get("/api/dispositivos/pico/{estado}.png") { p -> Respuesta.texto(picoSvg(p.p("estado")), "image/svg+xml") }
        s.get("/api/dispositivos/pico/{estado}.bin") { _ -> falla(404, "El buffer del Pico W lo sirve Agente IA de escritorio: apunta el Pico a tu PC") }
        val sinUsb = "El firmware se graba por USB desde Agente IA de escritorio (Windows, Linux o macOS) con la placa conectada."
        s.get("/api/firmware") { _ -> falla(403, sinUsb) }
        s.post("/api/firmware/grabar") { _ -> falla(403, sinUsb) }
        s.post("/api/firmware/drivers") { _ -> falla(403, sinUsb) }
        s.get("/api/firmware/trabajo/{tid}") { _ -> falla(404, "trabajo desconocido") }
        s.get("/api/dispositivos/nexus") { _ -> nexusParaDispositivos() }
        s.get("/api/dispositivos/leds/buscar") { p -> jo("encontrados" to JSONArray(luces.buscar(p.q("ip").split(",").map { it.trim() }.filter { it.isNotEmpty() }))) }
        s.post("/api/dispositivos/leds") { p ->
            val b = p.json()
            if (b.optString("host").isBlank()) falla(400, "falta la IP del dispositivo")
            luces.anadir(b.optString("host"), b.optInt("port", 80).takeIf { it > 0 } ?: 80, b.optString("name"), b.optString("token"), b.optString("id"))
        }
        s.put("/api/dispositivos/leds/{did}") { p -> try { luces.actualizar(p.p("did"), p.json()) } catch (e: NoSuchElementException) { falla(404, e.message ?: "") } }
        s.delete("/api/dispositivos/leds/{did}") { p -> luces.quitar(p.p("did")); jo("ok" to true) }
        for (m in listOf("GET", "POST", "DELETE")) s.registrar(m, "/api/dispositivos/leds/{did}/api/{ruta:path}") { p ->
            val cuerpo = if (m == "GET") null else try { p.json() } catch (_: Exception) { null }
            try { luces.llamar(p.p("did"), m, "/api/" + p.p("ruta"), cuerpo) }
            catch (e: NoSuchElementException) { falla(404, e.message ?: "") } catch (e: IllegalArgumentException) { falla(502, e.message ?: "") }
            catch (e: Exception) { falla(502, "NexusLED: ${e.message}") }
        }
    }
}
