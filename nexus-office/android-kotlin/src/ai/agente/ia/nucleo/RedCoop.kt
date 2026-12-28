package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Red cooperativa (LAN virtual) de la app Kotlin: port de nexus/coop (node.py y crypto.py).
 *
 * Malla de WebSockets entre instancias de Agente IA (escritorio Python o movil Kotlin, compatibles entre si): cada
 * trama va cifrada con AES-256-GCM y clave derivada con scrypt de la frase de la red; los mensajes se reenvian por
 * inundacion con TTL y deduplicacion. Servicios: presencia, chat, ping, inferencia y agentes remotos, memoria y
 * herramientas compartidas (las herramientas entran como propuestas a revisar).
 */

// ------------------------------------------------------------------ criptografia (compatible con coop/crypto.py)
object Scrypt {
    private fun pbkdf2(pass: ByteArray, salt: ByteArray, iter: Int, largo: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256"); mac.init(SecretKeySpec(pass, "HmacSHA256"))
        val out = ByteArray(largo); var pos = 0; var bloque = 1
        while (pos < largo) {
            mac.update(salt); mac.update(byteArrayOf((bloque ushr 24).toByte(), (bloque ushr 16).toByte(), (bloque ushr 8).toByte(), bloque.toByte()))
            var u = mac.doFinal(); val t = u.copyOf()
            for (i in 1 until iter) { u = mac.doFinal(u); for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte() }
            val k = minOf(t.size, largo - pos); System.arraycopy(t, 0, out, pos, k); pos += k; bloque++
        }
        return out
    }

    private fun salsa(b: IntArray) {
        val x = b.copyOf()
        fun r(a: Int, n: Int) = (a shl n) or (a ushr (32 - n))
        repeat(4) {
            x[4] = x[4] xor r(x[0] + x[12], 7); x[8] = x[8] xor r(x[4] + x[0], 9); x[12] = x[12] xor r(x[8] + x[4], 13); x[0] = x[0] xor r(x[12] + x[8], 18)
            x[9] = x[9] xor r(x[5] + x[1], 7); x[13] = x[13] xor r(x[9] + x[5], 9); x[1] = x[1] xor r(x[13] + x[9], 13); x[5] = x[5] xor r(x[1] + x[13], 18)
            x[14] = x[14] xor r(x[10] + x[6], 7); x[2] = x[2] xor r(x[14] + x[10], 9); x[6] = x[6] xor r(x[2] + x[14], 13); x[10] = x[10] xor r(x[6] + x[2], 18)
            x[3] = x[3] xor r(x[15] + x[11], 7); x[7] = x[7] xor r(x[3] + x[15], 9); x[11] = x[11] xor r(x[7] + x[3], 13); x[15] = x[15] xor r(x[11] + x[7], 18)
            x[1] = x[1] xor r(x[0] + x[3], 7); x[2] = x[2] xor r(x[1] + x[0], 9); x[3] = x[3] xor r(x[2] + x[1], 13); x[0] = x[0] xor r(x[3] + x[2], 18)
            x[6] = x[6] xor r(x[5] + x[4], 7); x[7] = x[7] xor r(x[6] + x[5], 9); x[4] = x[4] xor r(x[7] + x[6], 13); x[5] = x[5] xor r(x[4] + x[7], 18)
            x[11] = x[11] xor r(x[10] + x[9], 7); x[8] = x[8] xor r(x[11] + x[10], 9); x[9] = x[9] xor r(x[8] + x[11], 13); x[10] = x[10] xor r(x[9] + x[8], 18)
            x[12] = x[12] xor r(x[15] + x[14], 7); x[13] = x[13] xor r(x[12] + x[15], 9); x[14] = x[14] xor r(x[13] + x[12], 13); x[15] = x[15] xor r(x[14] + x[13], 18)
        }
        for (i in 0 until 16) b[i] += x[i]
    }

    private fun blockMix(b: IntArray, r: Int): IntArray {
        val x = b.copyOfRange((2 * r - 1) * 16, 2 * r * 16); val y = IntArray(b.size)
        for (i in 0 until 2 * r) {
            for (j in 0 until 16) x[j] = x[j] xor b[i * 16 + j]
            salsa(x)
            val dest = if (i % 2 == 0) (i / 2) * 16 else (r + i / 2) * 16
            System.arraycopy(x, 0, y, dest, 16)
        }
        return y
    }

    fun derivar(pass: ByteArray, salt: ByteArray, n: Int = 1 shl 14, r: Int = 8, p: Int = 1, largo: Int = 32): ByteArray {
        val b = pbkdf2(pass, salt, 1, p * 128 * r)
        for (i in 0 until p) {
            var x = IntArray(32 * r) { k -> val o = i * 128 * r + k * 4; (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24) }
            val v = arrayOfNulls<IntArray>(n)
            for (k in 0 until n) { v[k] = x; x = blockMix(x, r) }
            for (k in 0 until n) {
                val j = (x[(2 * r - 1) * 16].toLong() and 0xffffffffL).toInt() and (n - 1)
                val vj = v[j]!!; val t = IntArray(x.size) { q -> x[q] xor vj[q] }
                x = blockMix(t, r)
            }
            for (k in x.indices) { val o = i * 128 * r + k * 4; b[o] = x[k].toByte(); b[o + 1] = (x[k] ushr 8).toByte(); b[o + 2] = (x[k] ushr 16).toByte(); b[o + 3] = (x[k] ushr 24).toByte() }
        }
        return pbkdf2(pass, b, 1, largo)
    }
}

class CifradoCoop(red: String, frase: String) {
    val clave: ByteArray = Scrypt.derivar(frase.toByteArray(), ("nexus-lan:$red").toByteArray())
    val tag: String = MessageDigest.getInstance("SHA-256").digest("tag".toByteArray() + clave).joinToString("") { "%02x".format(it) }.take(16)
    private val azar = SecureRandom()

    fun sellar(msg: JSONObject): String {
        val nonce = ByteArray(12).also { azar.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(clave, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(tag.toByteArray())
        val ct = c.doFinal(msg.toString().toByteArray())
        return jo("v" to 1, "net" to tag, "n" to Base64.getEncoder().encodeToString(nonce), "c" to Base64.getEncoder().encodeToString(ct)).toString()
    }

    fun abrir(trama: String): JSONObject {
        val env = JSONObject(trama)
        if (env.optInt("v") != 1 || env.optString("net") != tag) throw IllegalArgumentException("trama de otra red")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(clave, "AES"), GCMParameterSpec(128, Base64.getDecoder().decode(env.getString("n"))))
        c.updateAAD(tag.toByteArray())
        return JSONObject(String(c.doFinal(Base64.getDecoder().decode(env.getString("c"))), Charsets.UTF_8))
    }

    companion object {
        fun invitacion(red: String, frase: String, nodos: List<String>): String {
            val raw = jo("net" to red, "key" to frase, "peers" to JSONArray(nodos)).toString().toByteArray()
            return "NEXUS1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        }
        fun leerInvitacion(codigo: String): JSONObject {
            val c = codigo.trim()
            require(c.startsWith("NEXUS1:")) { "codigo de invitacion no valido" }
            return try { JSONObject(String(Base64.getUrlDecoder().decode(c.substring(7).trimEnd('=')), Charsets.UTF_8)) } catch (e: Exception) { throw IllegalArgumentException("codigo de invitacion no valido") }
        }
    }
}

// ------------------------------------------------------------------ cliente WebSocket minimo (ws:// y wss://)
class ClienteWs(url: String, timeoutMs: Int = 10000, private val alMensaje: (String) -> Unit) {
    private val socket: Socket
    private val ent: InputStream
    private val sal: OutputStream
    private val azar = SecureRandom()
    @Volatile var abierto = true
        private set

    init {
        val u = URI(url)
        val tls = u.scheme == "wss"
        val puerto = if (u.port > 0) u.port else if (tls) 443 else 80
        val crudo = Socket(); crudo.connect(InetSocketAddress(u.host, puerto), timeoutMs)
        socket = if (tls) (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory).createSocket(crudo, u.host, puerto, true) else crudo
        socket.soTimeout = timeoutMs
        ent = BufferedInputStream(socket.getInputStream()); sal = socket.getOutputStream()
        val clave = Base64.getEncoder().encodeToString(ByteArray(16).also { azar.nextBytes(it) })
        val ruta = (u.rawPath ?: "").ifEmpty { "/" } + (u.rawQuery?.let { "?$it" } ?: "")
        sal.write(("GET $ruta HTTP/1.1\r\nHost: ${u.host}:$puerto\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $clave\r\nSec-WebSocket-Version: 13\r\nUser-Agent: AgenteIA/$VERSION\r\n\r\n").toByteArray()); sal.flush()
        val estado = ServidorHttp.leerLinea(ent) ?: throw RuntimeException("sin respuesta")
        if (!estado.contains(" 101")) throw RuntimeException("el nodo no acepto el WebSocket: $estado")
        while (true) { val l = ServidorHttp.leerLinea(ent) ?: break; if (l.isEmpty()) break }
        socket.soTimeout = 0
    }

    @Synchronized fun enviar(texto: String, op: Int = 0x1) {
        if (!abierto) throw java.io.IOException("conexion cerrada")
        val datos = texto.toByteArray(Charsets.UTF_8); val m = ByteArray(4).also { azar.nextBytes(it) }
        sal.write(0x80 or op)
        when {
            datos.size < 126 -> sal.write(0x80 or datos.size)
            datos.size < 65536 -> { sal.write(0x80 or 126); sal.write(datos.size shr 8); sal.write(datos.size and 0xff) }
            else -> { sal.write(0x80 or 127); for (i in 7 downTo 0) sal.write(((datos.size.toLong() shr (8 * i)) and 0xff).toInt()) }
        }
        sal.write(m); for (i in datos.indices) sal.write(datos[i].toInt() xor m[i % 4].toInt()); sal.flush()
    }

    private fun leerExacto(b: ByteArray) { var p = 0; while (p < b.size) { val k = ent.read(b, p, b.size - p); if (k < 0) throw java.io.EOFException(); p += k } }

    /** Bucle de lectura (bloquea hasta que se cierra). */
    fun leer() {
        val mensaje = ByteArrayOutputStream()
        try {
            while (abierto) {
                val b0 = ent.read(); if (b0 < 0) break
                val b1 = ent.read(); if (b1 < 0) break
                var largo = (b1 and 0x7f).toLong()
                if (largo == 126L) largo = ((ent.read() shl 8) or ent.read()).toLong()
                else if (largo == 127L) { largo = 0; repeat(8) { largo = (largo shl 8) or ent.read().toLong() } }
                if (largo > 16L * 1024 * 1024) break
                val mascara = if (b1 and 0x80 != 0) ByteArray(4).also { leerExacto(it) } else null
                val datos = ByteArray(largo.toInt()).also { leerExacto(it) }
                if (mascara != null) for (i in datos.indices) datos[i] = (datos[i].toInt() xor mascara[i % 4].toInt()).toByte()
                when (b0 and 0x0f) {
                    0x8 -> break
                    0x9 -> try { enviar(String(datos, Charsets.UTF_8), 0xA) } catch (_: Exception) {}
                    0x1, 0x0 -> { mensaje.write(datos); if (b0 and 0x80 != 0) { val t = mensaje.toString("UTF-8"); mensaje.reset(); try { alMensaje(t) } catch (_: Exception) {} } }
                }
            }
        } catch (_: Exception) {
        } finally { cerrar() }
    }

    fun cerrar() { abierto = false; try { socket.close() } catch (_: Exception) {} }
}

// ------------------------------------------------------------------ direcciones
object Direcciones {
    /** Direcciones locales utiles para que otros conecten (Tailscale y ZeroTier incluidas). */
    fun overlay(): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp) continue
                for (a in ni.inetAddresses) {
                    if (a !is Inet4Address || a.isLoopbackAddress) continue
                    val ip = a.hostAddress ?: continue
                    val partes = ip.split(".").map { it.toIntOrNull() ?: 0 }
                    val tipo = when {
                        partes[0] == 100 && partes[1] in 64..127 -> "tailscale"
                        ni.name.lowercase().contains("zerotier") || ni.name.lowercase().startsWith("zt") -> "zerotier"
                        !(ip.startsWith("10.") || ip.startsWith("192.168.") || ip.startsWith("172.") || ip.startsWith("169.254.")) -> "publica"
                        else -> "lan"
                    }
                    out.add(jo("iface" to ni.name, "ip" to ip, "kind" to tipo))
                }
            }
        } catch (_: Exception) {}
        return out
    }

    fun privadaOCgnat(ip: String): Boolean {
        val p = ip.split(".").mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return true
        return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) || (p[0] == 100 && p[1] in 64..127) || p[0] == 127 || (p[0] == 169 && p[1] == 254)
    }

    fun ipHacia(host: String): String = try { DatagramSocket().use { s -> s.connect(InetAddress.getByName(host), 80); s.localAddress.hostAddress ?: "" } } catch (_: Exception) { "" }
}

// ------------------------------------------------------------------ nodo cooperativo
class Coop(private val n: Nucleo) {
    private val log = Log("coop")
    val nodeId: String = run {
        val f = File(n.plataforma.datos, "coop_node.json")
        try { JSONObject(f.readText()).getString("node_id") } catch (_: Exception) {
            val id = UUID.randomUUID().toString().replace("-", "").take(16); escribirAtomico(f, jo("node_id" to id).toString()); id
        }
    }
    private var cifrado: CifradoCoop? = null
    private interface Enlace { fun enviar(t: String); fun cerrar() }
    private val enlaces = ConcurrentHashMap<String, Enlace>()          // vecino -> enlace
    private val urlsSalida = ConcurrentHashMap<String, String>()        // url -> estado
    private val pares = ConcurrentHashMap<String, JSONObject>()         // node_id -> presencia
    private val vistos = object : LinkedHashMap<String, Double>() { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Double>?) = size > 5000 }
    private val pendientes = ConcurrentHashMap<String, LinkedBlockingQueue<JSONObject>>()
    private val chat = ArrayDeque<JSONObject>()
    @Volatile var activo = false
        private set
    private var servidor: ServidorHttp? = null
    private val hilos = ArrayList<Thread>()
    private val clientes = ConcurrentHashMap<String, ClienteWs>()

    val red get() = n.config.texto("coop.network_id")
    val nombre get() = n.config.texto("coop.node_name").ifEmpty { n.config.texto("user.assistant_name", "Agente IA") + "-" + nodeId.take(4) }
    val vip get() = if (red.isNotEmpty()) ipVirtual(red, nodeId) else ""
    private fun maxSaltos() = n.config.ent("coop.max_hops", 6).toInt()

    companion object {
        fun ipVirtual(red: String, nodo: String): String {
            val h = MessageDigest.getInstance("SHA-256").digest("$red:$nodo".toByteArray())
            return "10.77.${h[0].toInt() and 0xff}.${1 + (h[1].toInt() and 0xff) % 254}"
        }
    }

    // ------------------------------------------------------------ configuracion
    fun crearRed(nombre0: String = ""): JSONObject {
        val nombre = nombre0.ifEmpty { "red-" + UUID.randomUUID().toString().replace("-", "").take(6) }
        n.config.poner("coop.network_id", nombre, false)
        n.config.poner("coop.passphrase", UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""))
        return jo("network_id" to nombre)
    }

    fun invitacion(): String = CifradoCoop.invitacion(red, n.config.texto("coop.passphrase"), n.config.lista("coop.public_urls").textos())

    fun unirse(codigo: String): JSONObject {
        val d = CifradoCoop.leerInvitacion(codigo)
        n.config.poner("coop.network_id", d.getString("net"), false)
        n.config.poner("coop.passphrase", d.getString("key"), false)
        val peers = (n.config.lista("coop.peers").textos() + (d.optJSONArray("peers")?.textos() ?: emptyList())).distinct()
        n.config.poner("coop.peers", JSONArray(peers))
        return jo("network_id" to d.getString("net"), "peers" to JSONArray(peers))
    }

    // ------------------------------------------------------------ ciclo de vida
    @Synchronized fun arrancar() {
        if (activo) return
        val frase = n.config.texto("coop.passphrase")
        if (red.isEmpty() || frase.isEmpty()) throw IllegalStateException("Crea una red o únete con un código de invitación primero")
        cifrado = CifradoCoop(red, frase)
        activo = true
        if (n.config.bool("coop.listen", false)) {
            val s = ServidorHttp(Log("coop-ws"))
            s.alAbrirWs = { ws -> ws.enviar(cifrado!!.sellar(sobre("hello", presencia(), ttl = 1))) }
            s.alMensajeWs = { ws, t -> recibirTrama(t, object : Enlace { override fun enviar(t: String) = ws.enviar(t); override fun cerrar() = ws.cerrar() }, ws) }
            s.alCerrarWs = { ws -> (ws.datos as? String)?.let { vecinoFuera(it, ws) } }
            s.arrancar(n.config.texto("coop.listen_host", "0.0.0.0"), n.config.ent("coop.listen_port", 8766).toInt())
            servidor = s
            log.info("LAN virtual escuchando en el puerto ${s.puerto} (IP virtual $vip)")
        }
        for (url in n.config.lista("coop.peers").textos()) hilos.add(Thread({ salida(url) }, "coop-salida").apply { isDaemon = true; start() })
        hilos.add(Thread({ anunciar() }, "coop-anuncio").apply { isDaemon = true; start() })
    }

    @Synchronized fun parar() {
        activo = false
        hilos.forEach { it.interrupt() }; hilos.clear()
        clientes.values.forEach { it.cerrar() }; clientes.clear()
        enlaces.values.forEach { try { it.cerrar() } catch (_: Exception) {} }
        servidor?.parar(); servidor = null
        enlaces.clear(); pares.clear(); urlsSalida.clear()
    }

    private fun salida(url: String) {
        var espera = 2000L
        while (activo) {
            try {
                urlsSalida[url] = "conectando"
                val estado = arrayOfNulls<String>(1)
                lateinit var c: ClienteWs
                val enlace = object : Enlace { override fun enviar(t: String) = c.enviar(t); override fun cerrar() = c.cerrar() }
                c = ClienteWs(url) { t -> recibirTrama(t, enlace, estado) }
                clientes[url] = c
                urlsSalida[url] = "conectado"; espera = 2000
                c.enviar(cifrado!!.sellar(sobre("hello", presencia(), ttl = 1)))
                // ping cada 20 s como el cliente de websockets de la edicion Python
                val latido = Thread({ try { while (c.abierto) { Thread.sleep(20000); c.enviar("", 0x9) } } catch (_: Exception) {} }, "coop-latido").apply { isDaemon = true; start() }
                c.leer()
                latido.interrupt()
                estado[0]?.let { vecinoFuera(it, estado) }
                clientes.remove(url)
            } catch (_: InterruptedException) { return } catch (e: Exception) {
                urlsSalida[url] = "error: ${(e.message ?: e.javaClass.simpleName).take(80)}"
            }
            try { Thread.sleep(espera) } catch (_: InterruptedException) { return }
            espera = minOf(60000, espera * 2)
        }
    }

    /** Trama recibida por un enlace; «dueno» guarda el vecino del enlace (ConexionWs.datos o un array de 1). */
    private fun recibirTrama(trama: String, enlace: Enlace, dueno: Any) {
        val cif = cifrado ?: return
        val msg = try { cif.abrir(trama) } catch (_: Exception) {
            log.aviso("Trama no autenticada descartada"); enlace.cerrar(); return
        }
        val vecinoActual = when (dueno) { is ConexionWs -> dueno.datos as? String; is Array<*> -> dueno[0] as? String; else -> null }
        if (msg.optString("type") == "hello" && vecinoActual == null) {
            val v = msg.getString("src")
            when (dueno) { is ConexionWs -> dueno.datos = v; is Array<*> -> { @Suppress("UNCHECKED_CAST") val arr = dueno as Array<String?>; arr[0] = v } }
            enlaces[v] = enlace
            actualizarPar(msg, 1, v)
            avisar(jo("type" to "peer_join", "peer" to pares[v]))
            return
        }
        recibir(msg, enlace)
    }

    private fun vecinoFuera(v: String, dueno: Any) {
        enlaces.remove(v)
        pares[v]?.put("direct", false)
        avisar(jo("type" to "peer_leave", "node" to v))
    }

    // ------------------------------------------------------------ mensajeria
    private fun sobre(tipo: String, cuerpo: JSONObject, dst: String = "*", ttl: Int? = null, rid: String = "") = jo("id" to UUID.randomUUID().toString().replace("-", ""),
        "src" to nodeId, "dst" to dst, "ttl" to (ttl ?: maxSaltos()), "ts" to ahora(), "type" to tipo, "body" to cuerpo, "rid" to rid)

    private fun marcarVisto(id: String): Boolean = synchronized(vistos) { if (vistos.containsKey(id)) false else { vistos[id] = ahora(); true } }

    private fun enviar(msg: JSONObject, excepto: Enlace? = null) {
        val cif = cifrado ?: throw IllegalStateException("El modo cooperativo no está activo")
        marcarVisto(msg.getString("id"))
        val trama = cif.sellar(msg)
        val destinos = enlaces[msg.optString("dst")]?.let { listOf(it) } ?: enlaces.values.toList()
        for (e in destinos) if (e !== excepto) try { e.enviar(trama) } catch (_: Exception) {}
    }

    private fun recibir(msg: JSONObject, enlace: Enlace) {
        if (Math.abs(ahora() - msg.optDouble("ts", 0.0)) > 300 || !marcarVisto(msg.optString("id"))) return   // repetido o fuera de tiempo
        val dst = msg.optString("dst")
        if (dst != nodeId && msg.optInt("ttl") > 1) {   // reenvio en la malla
            val fwd = JSONObject(msg.toString()).put("ttl", msg.optInt("ttl") - 1)
            val trama = cifrado!!.sellar(fwd)
            val destinos = enlaces[dst]?.let { listOf(it) } ?: enlaces.values.filter { it !== enlace }
            for (e in destinos) try { e.enviar(trama) } catch (_: Exception) {}
        }
        if (dst != "*" && dst != nodeId) return
        try {
            when (msg.optString("type")) {
                "announce" -> {
                    val nuevo = !pares.containsKey(msg.getString("src"))
                    actualizarPar(msg, maxSaltos() - msg.optInt("ttl") + 1, "")
                    if (nuevo) avisar(jo("type" to "peer_join", "peer" to pares[msg.getString("src")]))
                }
                "chat" -> {
                    val b = msg.getJSONObject("body")
                    val item = jo("from" to b.optString("name"), "node" to msg.getString("src"), "text" to b.optString("text").take(2000), "ts" to msg.optDouble("ts"))
                    synchronized(chat) { chat.addLast(item); while (chat.size > 200) chat.removeFirst() }
                    avisar(jo("type" to "lan_chat", "message" to item))
                }
                "req.ping" -> enviar(sobre("res", jo("pong" to true, "final" to true, "name" to nombre), msg.getString("src"), rid = msg.optString("rid")))
                "req.llm" -> Thread({ servicio(msg, llmRemoto(msg)) }, "coop-llm").apply { isDaemon = true; start() }
                "req.agent" -> Thread({ servicio(msg, agenteRemoto(msg)) }, "coop-agente").apply { isDaemon = true; start() }
                "share.memory" -> if (n.config.bool("coop.share_memory", false)) {
                    val quien = pares[msg.getString("src")]?.optString("name") ?: msg.getString("src")
                    val hechos = msg.getJSONObject("body").optJSONArray("facts")?.textos()?.take(50) ?: emptyList()
                    for (h in hechos) n.memoria.recordar(h.take(500), "note", 0.4, "peer:$quien")
                    avisar(jo("type" to "memory_shared", "from" to quien, "count" to hechos.size))
                }
                "share.tool" -> if (n.config.bool("coop.share_tools", true)) {
                    // entra como propuesta a revisar (se ejecutara en Termux si el administrador la aprueba)
                    val b = msg.getJSONObject("body"); val quien = pares[msg.getString("src")]?.optString("name") ?: msg.getString("src")
                    val prop = n.propuestas.crear(b.getString("name"), b.optString("description"), b.getString("code"), null, b.optString("risk", "medium"),
                        "Compartida por el nodo $quien. ${b.optString("rationale")}", "peer:$quien")
                    avisar(jo("type" to "tool_shared", "from" to quien, "proposal" to prop.opt("id")))
                }
                "res" -> pendientes[msg.optString("rid")]?.put(msg.getJSONObject("body"))
            }
        } catch (e: Exception) {
            log.aviso("Error procesando ${msg.optString("type")}: ${e.message}")
            if (msg.optString("rid").isNotEmpty() && msg.optString("type").startsWith("req"))
                enviar(sobre("res", jo("error" to (e.message ?: "error"), "final" to true), msg.getString("src"), rid = msg.optString("rid")))
        }
    }

    /** Ejecuta un servicio que va dando trozos de texto y los devuelve al solicitante (agrupados cada 150 ms). */
    private fun servicio(msg: JSONObject, generar: ((String) -> Unit) -> Unit) {
        val src = msg.getString("src"); val rid = msg.optString("rid")
        val buf = StringBuilder(); var ultimo = ahora()
        try {
            generar { trozo ->
                synchronized(buf) {
                    buf.append(trozo)
                    if (ahora() - ultimo > 0.15) { enviar(sobre("res", jo("chunk" to buf.toString()), src, rid = rid)); buf.setLength(0); ultimo = ahora() }
                }
            }
            synchronized(buf) { if (buf.isNotEmpty()) enviar(sobre("res", jo("chunk" to buf.toString()), src, rid = rid)) }
            enviar(sobre("res", jo("final" to true), src, rid = rid))
        } catch (e: Exception) {
            synchronized(buf) { if (buf.isNotEmpty()) try { enviar(sobre("res", jo("chunk" to buf.toString()), src, rid = rid)) } catch (_: Exception) {} }
            enviar(sobre("res", jo("final" to true, "error" to (e.message ?: e.javaClass.simpleName)), src, rid = rid))
        }
    }

    private fun llmRemoto(msg: JSONObject): ((String) -> Unit) -> Unit = { trozo ->
        if (!n.config.bool("coop.allow_remote_inference", true)) throw SecurityException("este nodo no ofrece inferencia remota")
        val b = msg.getJSONObject("body")
        avisar(jo("type" to "remote_use", "from" to (pares[msg.getString("src")]?.optString("name") ?: msg.getString("src")), "what" to "LLM"))
        val opts = b.optJSONObject("opts") ?: JSONObject()
        n.llm.charlar(b.getJSONArray("messages").objetos(), "default", OpcionesLlm(opts.optDouble("temperature", 0.7), opts.optInt("max_tokens", 1024))) { trozo(it) }
    }

    private fun agenteRemoto(msg: JSONObject): ((String) -> Unit) -> Unit = { trozo ->
        if (!n.config.bool("coop.allow_remote_agents", false)) throw SecurityException("este nodo no ofrece agentes remotos")
        val b = msg.getJSONObject("body"); val quien = pares[msg.getString("src")]?.optString("name") ?: msg.getString("src")
        avisar(jo("type" to "remote_use", "from" to quien, "what" to "agente ${b.optString("agent")}"))
        val sid = n.memoria.nuevaSesion("[LAN] $quien")
        trozo(n.agentes.ejecutar(b.optString("agent", "auto"), b.getString("text"), sid).optString("answer"))
    }

    // ------------------------------------------------------------ presencia
    private fun presencia(): JSONObject {
        val perfil = try { n.hardware.perfilPublico() } catch (_: Exception) { JSONObject() }
        return jo("name" to nombre, "vip" to vip, "version" to VERSION,
            "hardware" to jo("tier" to perfil.opt("tier"), "accelerator" to perfil.opt("accelerator"), "device" to perfil.opt("device_name"),
                "ram_gb" to perfil.opt("ram_gb"), "vram_gb" to perfil.opt("vram_gb")),
            "llm" to jo("backend" to "kotlin", "model" to n.config.texto("llm.default_model")),
            "agents" to JSONArray(n.agentes.lista().map { it.optString("id") }),
            "offers" to jo("inference" to n.config.bool("coop.allow_remote_inference", true), "agents" to n.config.bool("coop.allow_remote_agents", false),
                "memory" to n.config.bool("coop.share_memory", false), "tools" to n.config.bool("coop.share_tools", true)))
    }

    private fun actualizarPar(msg: JSONObject, saltos: Int, via: String) {
        val info = JSONObject(msg.getJSONObject("body").toString())
        val src = msg.getString("src")
        pares[src] = info.put("node_id", src).put("last_seen", ahora()).put("hops", saltos).put("via", via).put("direct", enlaces.containsKey(src))
    }

    private fun anunciar() {
        try {
            while (activo) {
                try { enviar(sobre("announce", presencia())) } catch (_: Exception) {}
                for ((id, p) in pares) if (ahora() - p.optDouble("last_seen") > 90) { pares.remove(id); avisar(jo("type" to "peer_leave", "node" to id)) }
                Thread.sleep(15000)
            }
        } catch (_: InterruptedException) {}
    }

    // ------------------------------------------------------------ API sincrona
    fun resolver(ref: String): String = pares.entries.firstOrNull { (id, p) -> ref == id || ref == p.optString("name") || ref == p.optString("vip") }?.key
        ?: throw NoSuchElementException("nodo no encontrado en la LAN virtual: $ref")

    fun pedir(ref: String, tipo: String, cuerpo: JSONObject, timeoutS: Long = 300, alTrozo: (String) -> Unit = {}) {
        if (!activo) throw IllegalStateException("El modo cooperativo no está activo")
        val nid = resolver(ref); val rid = UUID.randomUUID().toString().replace("-", "")
        val q = LinkedBlockingQueue<JSONObject>(); pendientes[rid] = q
        try {
            enviar(sobre(tipo, cuerpo, nid, rid = rid))
            while (true) {
                val item = q.poll(timeoutS, TimeUnit.SECONDS) ?: throw RuntimeException("nodo remoto: tiempo agotado")
                if (item.optString("error").isNotEmpty()) throw RuntimeException("nodo remoto: ${item.optString("error")}")
                item.optString("chunk").takeIf { it.isNotEmpty() }?.let(alTrozo)
                if (item.optBoolean("final")) return
            }
        } finally { pendientes.remove(rid) }
    }

    fun agenteRemoto(ref: String, agente: String, texto: String): String = StringBuilder().also { sb -> pedir(ref, "req.agent", jo("agent" to agente, "text" to texto), 600) { sb.append(it) } }.toString()
    fun llmRemoto(ref: String, mensajes: List<JSONObject>, opts: JSONObject, alTrozo: (String) -> Unit) = pedir(ref, "req.llm", jo("messages" to JSONArray(mensajes), "opts" to opts), 300, alTrozo)
    fun ping(ref: String): Double { val t0 = System.nanoTime(); pedir(ref, "req.ping", JSONObject(), 10); return redondeo((System.nanoTime() - t0) / 1e6, 1) }

    fun enviarChat(texto: String): JSONObject {
        if (!activo) throw IllegalStateException("El modo cooperativo no está activo")
        val item = jo("from" to nombre, "node" to nodeId, "text" to texto.take(2000), "ts" to ahora(), "own" to true)
        synchronized(chat) { chat.addLast(item); while (chat.size > 200) chat.removeFirst() }
        enviar(sobre("chat", jo("name" to nombre, "text" to texto.take(2000))))
        return item
    }

    fun compartirHechos(hechos: List<String>) { if (!activo) throw IllegalStateException("El modo cooperativo no está activo"); enviar(sobre("share.memory", jo("facts" to JSONArray(hechos.take(50))))) }
    fun compartirPropuesta(p: JSONObject) {
        if (!activo) throw IllegalStateException("El modo cooperativo no está activo")
        enviar(sobre("share.tool", jo("name" to p.opt("name"), "description" to p.opt("description"), "code" to p.opt("code"), "rationale" to p.opt("rationale"),
            "risk" to p.optString("declared_risk", "medium"))))
    }

    private fun avisar(e: JSONObject) { try { n.difundir(jo("type" to "coop", "event" to e)) } catch (_: Exception) {} }

    fun estado(): JSONObject {
        val puerto = n.config.ent("coop.listen_port", 8766)
        return jo("running" to activo, "node_id" to nodeId, "name" to nombre, "vip" to vip, "network_id" to red,
            "configured" to (red.isNotEmpty() && n.config.texto("coop.passphrase").isNotEmpty()), "listen" to n.config.bool("coop.listen", false), "port" to puerto,
            "links" to JSONArray(enlaces.keys.toList()), "outbound" to JSONObject(urlsSalida as Map<*, *>),
            "peers" to JSONArray(pares.values.sortedBy { it.optString("name") }), "chat" to JSONArray(synchronized(chat) { chat.toList().takeLast(50) }),
            "addresses" to JSONArray(Direcciones.overlay().map { it.put("url", "ws://${it.getString("ip")}:$puerto") }))
    }

    fun registrar(s: ServidorHttp) {
        fun admin(p: Peticion) { if (!p.admin) falla(403, "Requiere modo administrador") }
        s.get("/api/coop") { _ -> estado() }
        s.post("/api/coop/create") { p -> admin(p); crearRed(p.json().optString("name")) }
        s.post("/api/coop/join") { p -> unirse(p.json().optString("code")) }
        s.get("/api/coop/invite") { p -> admin(p); jo("code" to invitacion()) }
        s.post("/api/coop/start") { _ ->
            try { arrancar() } catch (e: IllegalStateException) { falla(400, e.message ?: "") }
            n.config.poner("coop.enabled", true); estado()
        }
        s.post("/api/coop/stop") { _ -> parar(); n.config.poner("coop.enabled", false); estado() }
        s.post("/api/coop/chat") { p -> try { enviarChat(p.json().optString("text")) } catch (e: IllegalStateException) { falla(400, e.message ?: "") } }
        s.post("/api/coop/ping/{node}") { p -> try { jo("ms" to ping(p.p("node"))) } catch (e: Exception) { falla(400, e.message ?: "") } }
        s.post("/api/coop/agent") { p ->
            val b = p.json()
            try { jo("answer" to agenteRemoto(b.optString("node"), b.optString("agent", "auto"), b.optString("text"))) } catch (e: Exception) { falla(400, e.message ?: "") }
        }
        s.post("/api/coop/share-proposal/{pid}") { p -> admin(p); compartirPropuesta(n.propuestas.obtener(p.p("pid")) ?: falla(404, "propuesta desconocida")); jo("ok" to true) }
        s.post("/api/coop/share-facts") { p ->
            admin(p)
            val hechos = n.memoria.listar("fact", 30, 0).map { it.txt("content") }
            compartirHechos(hechos); jo("shared" to hechos.size)
        }
    }
}
