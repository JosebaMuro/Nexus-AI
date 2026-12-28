package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/*
 * Acceso remoto de la app Kotlin: port de nexus/remote (devices.py, tlscert.py, upnp.py, router.py y __init__.py).
 *
 * Puerto HTTPS propio (8443 por defecto) con certificado ECDSA P-256 autofirmado que la app cliente ancla por su
 * huella; todo lo que entra por el exige la llave de un dispositivo emparejado. El puerto local no cambia.
 * La VPN WireGuard del escritorio no existe en el movil (necesita el tunel del sistema): se explica en su panel.
 */

// ------------------------------------------------------------------ certificado autofirmado (DER a mano)
object Der {
    private fun largo(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
    }
    fun tlv(tag: Int, v: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + largo(v.size) + v
    fun seq(vararg p: ByteArray) = tlv(0x30, p.fold(ByteArray(0)) { a, b -> a + b })
    fun set(vararg p: ByteArray) = tlv(0x31, p.fold(ByteArray(0)) { a, b -> a + b })
    fun entero(v: BigInteger) = tlv(0x02, v.toByteArray())
    fun oid(s: String): ByteArray {
        val p = s.split(".").map { it.toLong() }
        val out = ByteArrayOutputStream(); out.write((p[0] * 40 + p[1]).toInt())
        for (x in p.drop(2)) {
            val pila = ArrayList<Int>(); var v = x
            do { pila.add((v and 0x7f).toInt()); v = v shr 7 } while (v > 0)
            for (i in pila.indices.reversed()) out.write(pila[i] or if (i > 0) 0x80 else 0)
        }
        return tlv(0x06, out.toByteArray())
    }
    fun utf8(s: String) = tlv(0x0c, s.toByteArray())
    fun hora(d: Date): ByteArray {
        val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return tlv(0x17, f.format(d).toByteArray())
    }
    fun bits(v: ByteArray) = tlv(0x03, byteArrayOf(0) + v)
    fun octetos(v: ByteArray) = tlv(0x04, v)
}

object CertificadoTls {
    private const val ECDSA_SHA256 = "1.2.840.10045.4.3.2"

    fun crear(nombres: List<String>): Pair<ByteArray, ByteArray> {
        val g = KeyPairGenerator.getInstance("EC"); g.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        val par = g.generateKeyPair()
        val nombre = Der.seq(Der.set(Der.seq(Der.oid("2.5.4.3"), Der.utf8("Agente IA"))))
        val alt = ArrayList<ByteArray>()
        alt.add(Der.tlv(0x82, "localhost".toByteArray()))
        for (n in (listOf("127.0.0.1") + nombres).distinct()) {
            val ip = try { if (Regex("^[0-9.]+$").matches(n) || n.contains(":")) InetAddress.getByName(n).address else null } catch (_: Exception) { null }
            if (ip != null) alt.add(Der.tlv(0x87, ip)) else if (n.isNotBlank()) alt.add(Der.tlv(0x82, n.toByteArray()))
        }
        val san = Der.seq(Der.oid("2.5.29.17"), Der.octetos(Der.seq(*alt.toTypedArray())))
        val ahora = System.currentTimeMillis()
        val alg = Der.seq(Der.oid(ECDSA_SHA256))
        val tbs = Der.seq(
            Der.tlv(0xa0, Der.entero(BigInteger.valueOf(2))),
            Der.entero(BigInteger(64, SecureRandom()).add(BigInteger.ONE)),
            alg, nombre,
            Der.seq(Der.hora(Date(ahora - 86400000L)), Der.hora(Date(ahora + 3650L * 86400000L))),
            nombre, par.public.encoded,
            Der.tlv(0xa3, Der.seq(san)))
        val firma = Signature.getInstance("SHA256withECDSA").apply { initSign(par.private); update(tbs) }.sign()
        return Der.seq(tbs, alg, Der.bits(firma)) to par.private.encoded
    }

    fun huella(der: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02X".format(it) }
    fun bonita(fp: String) = fp.chunked(2).joinToString(":")

    fun contexto(certDer: ByteArray, claveDer: ByteArray): SSLContext {
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        val clave: PrivateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(claveDer))
        val pass = CharArray(0)
        val ks = KeyStore.getInstance("PKCS12"); ks.load(null, null)
        ks.setKeyEntry("agente-ia", clave, pass, arrayOf(cert))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()); kmf.init(ks, pass)
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
    }
}

// ------------------------------------------------------------------ dispositivos emparejados
class Limitador(private val maximo: Int = 8, private val ventana: Int = 900) {
    private val fallos = HashMap<String, MutableList<Double>>()
    private fun recientes(k: String): MutableList<Double> { val l = (fallos[k] ?: ArrayList()).filter { ahora() - it < ventana }.toMutableList(); fallos[k] = l; return l }
    @Synchronized fun bloqueado(k: String) = recientes(k).size >= maximo
    @Synchronized fun fallo(k: String) { recientes(k).add(ahora()) }
    @Synchronized fun limpiar(k: String) { fallos.remove(k) }
}

class Dispositivos(carpeta: File) {
    private val fichero = File(carpeta, "devices.json")
    private val pendientes = HashMap<String, JSONObject>()
    private var datos: JSONObject = try { JSONObject(fichero.readText()) } catch (_: Exception) { jo("devices" to JSONObject()) }
    private val porHuella = HashMap<String, String>()
    private var ultimaEscritura = 0.0
    private val azar = SecureRandom()

    companion object {
        const val ALFABETO = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
        const val TTL = 600
        fun sha(t: String) = MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
        fun normalizar(c: String) = c.uppercase().filter { it.isLetterOrDigit() }
    }

    init { val d = devs(); for (k in d.keys()) porHuella[d.getJSONObject(k).optString("token_hash")] = k }
    private fun devs(): JSONObject = datos.optJSONObject("devices") ?: JSONObject().also { datos.put("devices", it) }
    private fun guardar() { escribirAtomico(fichero, datos.toString(1)); ultimaEscritura = ahora() }

    @Synchronized fun nuevoEmparejamiento(nombre: String = ""): JSONObject {
        val raw = (1..12).map { ALFABETO[azar.nextInt(ALFABETO.length)] }.joinToString("")
        val codigo = "${raw.substring(0, 4)}-${raw.substring(4, 8)}-${raw.substring(8)}"
        val t = ahora()
        pendientes.entries.removeIf { it.value.optDouble("expires") <= t }
        pendientes[normalizar(codigo)] = jo("name" to nombre.trim().take(40), "expires" to t + TTL)
        return jo("code" to codigo, "expires" to (t + TTL).toLong(), "ttl" to TTL)
    }

    @Synchronized fun emparejar(codigo: String, nombre: String, ip: String): Pair<String, JSONObject>? {
        val p = pendientes.remove(normalizar(codigo)) ?: return null
        if (p.optDouble("expires") < ahora()) return null
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { azar.nextBytes(it) })
        val id = ByteArray(6).also { azar.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val t = ahora().toLong()
        val dev = jo("name" to nombre.ifBlank { p.optString("name") }.ifBlank { "Dispositivo" }.trim().take(40), "token_hash" to sha(token),
            "created" to t, "last_seen" to t, "last_ip" to ip)
        devs().put(id, dev); porHuella[dev.getString("token_hash")] = id
        guardar()
        return token to publico(id, dev)
    }

    private fun publico(id: String, d: JSONObject) = JSONObject(d.toString()).apply { remove("token_hash"); put("id", id) }

    fun comprobar(token: String?, ip: String = ""): String? {
        if (token.isNullOrEmpty()) return null
        val id = porHuella[sha(token)] ?: return null
        val d = devs().optJSONObject(id) ?: return null
        d.put("last_seen", ahora().toLong()); if (ip.isNotEmpty()) d.put("last_ip", ip)
        if (ahora() - ultimaEscritura > 60) synchronized(this) { guardar() }
        return id
    }

    fun lista(): JSONArray { val d = devs(); return JSONArray(d.keys().asSequence().map { publico(it, d.getJSONObject(it)) }.sortedBy { -it.optLong("last_seen") }.toList()) }

    @Synchronized fun revocar(id: String): Boolean {
        val d = devs().remove(id) as? JSONObject ?: return false
        porHuella.remove(d.optString("token_hash")); guardar(); return true
    }
}

// ------------------------------------------------------------------ UPnP-IGD minimo
object Upnp {
    val SSDP = InetSocketAddress("239.255.255.250", 1900)
    val DESTINOS = listOf("urn:schemas-upnp-org:device:InternetGatewayDevice:1", "urn:schemas-upnp-org:device:InternetGatewayDevice:2")
    val SERVICIOS = listOf("urn:schemas-upnp-org:service:WANIPConnection:2", "urn:schemas-upnp-org:service:WANIPConnection:1",
        "urn:schemas-upnp-org:service:WANPPPConnection:1")

    fun ubicacion(r: String): String? = r.lines().firstOrNull { it.substringBefore(":").trim().equals("location", true) }?.substringAfter(":")?.trim()

    /** Respuestas SSDP: ubicacion -> ip que respondio. */
    fun buscar(destinos: List<String>, timeoutMs: Int = 2500): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            for (st in destinos) {
                val m = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n".toByteArray()
                try { s.send(DatagramPacket(m, m.size, SSDP)) } catch (_: Exception) {}
            }
            val b = ByteArray(4096)
            val fin = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < fin) {
                val p = DatagramPacket(b, b.size)
                try { s.receive(p) } catch (_: SocketTimeoutException) { break } catch (_: Exception) { break }
                ubicacion(String(b, 0, p.length, Charsets.ISO_8859_1))?.let { out.putIfAbsent(it, p.address.hostAddress ?: "") }
            }
        }
        return out
    }

    private fun etiqueta(xml: String, n: String) = Regex("<(?:\\w+:)?$n>(.*?)</(?:\\w+:)?$n>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim() ?: ""

    fun descripcion(xml: String, ubic: String): Pair<String, String>? {
        val base = etiqueta(xml, "URLBase").ifEmpty { ubic }
        val hallados = HashMap<String, String>()
        for (m in Regex("<(?:\\w+:)?service>(.*?)</(?:\\w+:)?service>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
            val st = etiqueta(m.groupValues[1], "serviceType"); val ctl = etiqueta(m.groupValues[1], "controlURL")
            if (st in SERVICIOS && ctl.isNotEmpty()) hallados[st] = URI(base).resolve(ctl).toString()
        }
        return SERVICIOS.firstOrNull { it in hallados }?.let { hallados[it]!! to it }
    }

    fun valorSoap(xml: String, campo: String) = etiqueta(xml, campo)

    class Pasarela(val control: String, val servicio: String) {
        private fun llamar(accion: String, args: List<Pair<String, Any>>): String {
            val dentro = args.joinToString("") { (k, v) -> "<$k>$v</$k>" }
            val cuerpo = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
                "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:$accion xmlns:u=\"$servicio\">$dentro</u:$accion></s:Body></s:Envelope>"
            val r = Red.pedir(control, "POST", cuerpo = cuerpo.toByteArray(), tipo = "text/xml; charset=\"utf-8\"",
                cabeceras = mapOf("SOAPAction" to "\"$servicio#$accion\""), timeoutMs = 6000)
            if (r.codigo != 200) throw RuntimeException("El router rechazó $accion: ${valorSoap(r.texto, "errorDescription").ifEmpty { r.codigo.toString() }}")
            return r.texto
        }
        fun ipExterna() = valorSoap(llamar("GetExternalIPAddress", emptyList()), "NewExternalIPAddress")
        fun abrir(puerto: Int, protocolo: String = "TCP"): String {
            val interna = Direcciones.ipHacia(URI(control).host ?: "8.8.8.8")
            llamar("AddPortMapping", listOf("NewRemoteHost" to "", "NewExternalPort" to puerto, "NewProtocol" to protocolo, "NewInternalPort" to puerto,
                "NewInternalClient" to interna, "NewEnabled" to 1, "NewPortMappingDescription" to "Agente IA acceso remoto", "NewLeaseDuration" to 0))
            return interna
        }
        fun cerrar(puerto: Int, protocolo: String = "TCP") { llamar("DeletePortMapping", listOf("NewRemoteHost" to "", "NewExternalPort" to puerto, "NewProtocol" to protocolo)) }
    }

    fun descubrir(): Pasarela {
        for ((loc, _) in buscar(DESTINOS)) {
            val d = try { descripcion(Red.pedir(loc, timeoutMs = 4000).texto, loc) } catch (_: Exception) { null } ?: continue
            return Pasarela(d.first, d.second)
        }
        throw RuntimeException("No se encontró un router con UPnP activo (actívalo en el router o abre el puerto a mano)")
    }

    /** Dispositivos UPnP que se anuncian (marca, modelo, pagina) y si permiten abrir puertos. */
    fun dispositivos(): List<JSONObject> = buscar(DESTINOS + "upnp:rootdevice").mapNotNull { (loc, ip) ->
        val xml = try { Red.pedir(loc, timeoutMs = 3000).texto } catch (_: Exception) { return@mapNotNull null }
        jo("ip" to ip, "location" to loc, "friendly" to etiqueta(xml, "friendlyName"), "manufacturer" to etiqueta(xml, "manufacturer"),
            "model" to listOf(etiqueta(xml, "modelName"), etiqueta(xml, "modelNumber")).filter { it.isNotEmpty() }.joinToString(" "),
            "presentation" to etiqueta(xml, "presentationURL"), "igd" to (descripcion(xml, loc) != null))
    }
}

// ------------------------------------------------------------------ asistente del router
object Router {
    val GUIAS = linkedMapOf(
        "movistar" to listOf("Movistar (HGU / Askey / Mitrastar)", "Configuración avanzada → NAT / Puertos (Port Mapping)", "También desde la app Smart WiFi de Movistar → Puertos."),
        "vodafone" to listOf("Vodafone (Station / Sercomm / Hitron)", "Ajustes → Internet / Firewall → Mapeo de puertos (Port Forwarding)",
            "En routers de cable antiguos (ONO) la opción está en Básico/Avanzado → Reenvío de puertos."),
        "orange" to listOf("Orange / Jazztel (Livebox)", "Configuración avanzada → NAT/PAT", "Elige este equipo en la lista de dispositivos."),
        "digi" to listOf("Digi", "Avanzado / Red → NAT → Reenvío de puertos", "Los routers de Digi suelen ser ZTE: mira también la guía ZTE."),
        "fritz" to listOf("FRITZ!Box (AVM)", "Internet → Permitir acceso → Uso compartido de puertos → Añadir dispositivo", "Puedes elegir este equipo por su nombre y añadir el puerto."),
        "tplink" to listOf("TP-Link", "Avanzado → NAT Forwarding → Servidores virtuales (Virtual Servers)", ""),
        "asus" to listOf("ASUS", "WAN → Servidor virtual / Reenvío de puertos", ""),
        "netgear" to listOf("Netgear", "Avanzado → Configuración avanzada → Reenvío de puertos / activación de puertos", ""),
        "huawei" to listOf("Huawei", "Avanzado → NAT → Mapeo de puertos (Port Mapping)", ""),
        "zte" to listOf("ZTE", "Internet / Red → Seguridad → Reenvío de puertos (Port Forwarding)", ""),
        "xiaomi" to listOf("Xiaomi (MiWiFi)", "Ajustes avanzados → Reenvío de puertos", ""),
        "mikrotik" to listOf("MikroTik (RouterOS)", "IP → Firewall → NAT → regla dst-nat (TCP, puerto, to-addresses)", ""),
        "dlink" to listOf("D-Link", "Avanzado → Reenvío de puertos / Servidor virtual", ""),
        "linksys" to listOf("Linksys", "Seguridad → Aplicaciones y juegos → Reenvío de un solo puerto", ""),
        "sagemcom" to listOf("Sagemcom", "Acceso avanzado → Red → NAT / Reenvío de puertos", ""),
        "generic" to listOf("Router", "Busca un menú llamado «NAT», «Reenvío de puertos», «Port forwarding», «Port mapping» o «Servidores virtuales»",
            "Suele estar en la configuración avanzada o en Seguridad / Firewall."))
    private val MARCAS = listOf(
        "movistar" to "movistar|askey|mitrastar|\\bhgu\\b|telef[oó]nica", "vodafone" to "vodafone|sercomm|hitron|compal|\\bono\\b",
        "orange" to "livebox|orange|jazztel|arcadyan", "digi" to "\\bdigi\\b", "fritz" to "fritz|\\bavm\\b", "tplink" to "tp-?link|archer|\\bdeco\\b",
        "asus" to "\\basus\\b|\\brt-[a-z]{1,2}\\d", "netgear" to "netgear|nighthawk|orbi", "huawei" to "huawei|\\bhg8\\d", "zte" to "\\bzte\\b|zxhn|\\bf6\\d\\d",
        "xiaomi" to "xiaomi|miwifi|redmi", "mikrotik" to "mikrotik|routeros", "dlink" to "d-link|dlink", "linksys" to "linksys", "sagemcom" to "sagemcom")

    fun identificar(vararg textos: String): String { val t = textos.filter { it.isNotEmpty() }.joinToString(" ").lowercase(); return MARCAS.firstOrNull { Regex(it.second).containsMatchIn(t) }?.first ?: "generic" }

    fun puertaPorDefecto(): String = try {
        File("/proc/net/route").readLines().drop(1).map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size > 2 && it[1] == "00000000" && it[2] != "00000000" }
            ?.let { f -> val h = f[2]; (3 downTo 0).joinToString(".") { i -> Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16).toString() } } ?: ""
    } catch (_: Exception) { "" }

    /** GET tolerante a la pagina del router (solo lee el titulo). */
    fun sondear(host: String, puerto: Int, tls: Boolean): JSONObject? {
        val url = "${if (tls) "https" else "http"}://$host${if (puerto == 80 || puerto == 443) "" else ":$puerto"}/"
        val s = try { Socket().apply { connect(InetSocketAddress(host, puerto), 3000) } } catch (_: Exception) { return null }
        val texto = try {
            val c: Socket = if (tls) Tls.sinVerificar().socketFactory.createSocket(s, host, puerto, true) else s
            c.soTimeout = 3000
            c.getOutputStream().write("GET / HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0 AgenteIA-asistente-router\r\nAccept: text/html\r\nConnection: close\r\n\r\n".toByteArray())
            val b = ByteArrayOutputStream(); val buf = ByteArray(8192)
            try { while (b.size() < 65536) { val k = c.getInputStream().read(buf); if (k < 0) break; b.write(buf, 0, k) } } catch (_: Exception) {}
            c.close(); b.toString("ISO-8859-1")
        } catch (_: Exception) { return jo("url" to url, "responds" to true, "title" to "", "text" to "") } finally { try { s.close() } catch (_: Exception) {} }
        val cab = texto.substringBefore("\r\n\r\n"); val cuerpo = texto.substringAfter("\r\n\r\n", "")
        var t = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(cuerpo)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim()?.take(80) ?: ""
        if (Regex("^\\d{3}\\b.*").matches(t)) t = ""
        val realm = Regex("realm=\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(cab)?.groupValues?.get(1) ?: ""
        val server = Regex("(?im)^server:\\s*(.+)$").find(cab)?.groupValues?.get(1) ?: ""
        return jo("url" to url, "responds" to true, "title" to t.ifEmpty { realm }, "text" to listOf(t, realm, server, cuerpo.take(4000)).filter { it.isNotEmpty() }.joinToString(" "))
    }

    fun detectar(puerto: Int): JSONObject {
        var gw = puertaPorDefecto()
        val local = Direcciones.ipHacia(gw.ifEmpty { "8.8.8.8" })
        if (gw.isEmpty() && local.isNotEmpty()) gw = local.split(".").take(3).joinToString(".") + ".1"
        val devs = try { Upnp.dispositivos().filter { it.optString("ip") == gw } } catch (_: Exception) { emptyList() }
        val paginas = ArrayList<JSONObject>()
        if (gw.isNotEmpty()) listOfNotNull(sondear(gw, 80, false), sondear(gw, 443, true)).let { paginas.addAll(it) }
        for (d in devs) if (d.optString("presentation").startsWith("http")) paginas.add(0, jo("url" to d.optString("presentation"), "responds" to true, "title" to d.optString("friendly"), "text" to ""))
        val marca = identificar(*(paginas.map { it.optString("text") } + devs.map { "${it.optString("manufacturer")} ${it.optString("model")} ${it.optString("friendly")}" }).toTypedArray())
        val (nombre, ruta, consejo) = GUIAS[marca]!!
        val modelo = devs.firstOrNull { it.optString("manufacturer").isNotEmpty() && !it.optString("manufacturer").lowercase().contains("broadcom") }
            ?.let { "${it.optString("manufacturer")} ${it.optString("model")}".trim() } ?: ""
        val titulo = paginas.firstOrNull { it.optString("title").isNotEmpty() }?.optString("title") ?: ""
        return jo("gateway" to gw, "gateway_private" to (gw.isNotEmpty() && Direcciones.privadaOCgnat(gw)), "local_ip" to local,
            "interface" to jo("name" to "", "mac" to ""),
            "admin_urls" to JSONArray(paginas.map { it.optString("url") }.ifEmpty { if (gw.isNotEmpty()) listOf("http://$gw/") else emptyList() }),
            "page_title" to titulo, "brand" to marca, "brand_name" to if (marca != "generic") nombre else modelo.ifEmpty { titulo.ifEmpty { "Router no identificado" } },
            "menu_path" to ruta, "tip" to consejo, "upnp_igd" to devs.any { it.optBoolean("igd") }, "upnp_devices" to JSONArray(devs),
            "rule" to jo("name" to "Agente IA", "protocol" to "TCP", "external_port" to puerto, "internal_ip" to local, "internal_port" to puerto))
    }

    fun alcanzable(ip: String, puerto: Int): Boolean = try {
        (Tls.sinVerificar().socketFactory.createSocket() as SSLSocket).use { s ->
            s.connect(InetSocketAddress(ip, puerto), 4000); s.soTimeout = 4000; s.startHandshake(); s.session.protocol.startsWith("TLS")
        }
    } catch (_: Exception) { false }
}

object Tls {
    /** Solo para leer el titulo de un router o comprobar el propio puerto: nunca para datos. */
    fun sinVerificar(): SSLContext = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
            override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }), SecureRandom())
    }
}

// ------------------------------------------------------------------ acceso remoto
class AccesoRemoto(private val n: Nucleo) {
    private val log = Log("remoto")
    private val carpeta = File(n.plataforma.datos, "remote").apply { mkdirs() }
    val dispositivos = Dispositivos(carpeta)
    val limitador = Limitador()
    @Volatile private var servidor: ServerSocket? = null
    private var ipPublica = ""
    private var trasCgnat = false
    private var upnp: JSONObject = jo("mapped" to false, "external_ip" to "", "error" to "")
    private var fp = ""

    fun puerto() = n.config.ent("remote.port", 8443).toInt()
    val escuchando: Int? get() = servidor?.takeIf { !it.isClosed }?.localPort

    @Synchronized fun certificado(regenerar: Boolean = false): Pair<ByteArray, ByteArray> {
        val fc = File(carpeta, "cert.der"); val fk = File(carpeta, "key.der")
        if (regenerar || !fc.isFile || !fk.isFile) {
            val nombres = Direcciones.overlay().map { it.getString("ip") } + listOfNotNull(ipPublica.ifEmpty { null })
            val (c, k) = CertificadoTls.crear(nombres)
            fk.writeBytes(k); fc.writeBytes(c)
            try { fk.setReadable(false, false); fk.setReadable(true, true) } catch (_: Exception) {}
        }
        val c = fc.readBytes(); fp = CertificadoTls.huella(c)
        return c to fk.readBytes()
    }
    val huella: String get() { if (fp.isEmpty()) certificado(); return fp }

    fun urls(): List<JSONObject> {
        val p = puerto(); val out = ArrayList<JSONObject>()
        val ext = upnp.optString("external_ip").ifEmpty { ipPublica }
        if (ext.isNotEmpty()) out.add(jo("kind" to "internet", "url" to "https://$ext:$p"))
        for (a in Direcciones.overlay().sortedBy { it.optString("kind") != "tailscale" }) if (!a.getString("ip").startsWith("169.254.")) out.add(jo("kind" to a.getString("kind"), "url" to "https://${a.getString("ip")}:$p"))
        return out
    }

    fun invitacion(p: JSONObject, nombre: String = ""): String {
        val raw = jo("u" to JSONArray(urls().map { it.getString("url") }), "f" to huella, "c" to p.getString("code"), "n" to nombre).toString().toByteArray()
        return "NEXUSR1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    fun estado(): JSONObject = jo("enabled" to n.config.bool("remote.enabled", false), "port" to puerto(), "listening" to (escuchando != null),
        "fingerprint" to CertificadoTls.bonita(huella), "urls" to JSONArray(urls()), "upnp" to upnp, "public_ip" to ipPublica, "behind_cgnat" to trasCgnat,
        "devices" to dispositivos.lista(), "crypto" to "TLS 1.3 · ECDHE X25519 · AES-GCM / ChaCha20-Poly1305 · ECDSA P-256 anclado")

    /** Abre el puerto HTTPS si esta activado (al arrancar el nucleo o al activarlo). */
    @Synchronized fun aplicar() {
        val quiere = n.config.bool("remote.enabled", false)
        if (!quiere || escuchando != puerto()) { try { servidor?.close() } catch (_: Exception) {}; servidor = null }
        if (quiere && servidor == null) try {
            val (c, k) = certificado()
            servidor = n.servidor.arrancarTls(n.config.texto("remote.host", "0.0.0.0"), puerto(), CertificadoTls.contexto(c, k))
            log.info("Acceso remoto HTTPS en el puerto ${puerto()} · huella ${CertificadoTls.bonita(huella)}")
        } catch (e: Exception) { log.error("No se pudo abrir el acceso remoto: ${e.message}") }
    }

    fun parar() { try { servidor?.close() } catch (_: Exception) {}; servidor = null }

    private fun consultarIpPublica(): String = try { Red.pedir("https://api.ipify.org", timeoutMs = 6000).texto.trim() } catch (e: Exception) { falla(502, "No se pudo consultar la IP pública: ${e.message}") }

    // ------------------------------------------------------------ puerta del puerto remoto
    private val ABIERTAS = setOf("/api/ping", "/api/remote/pair", "/sw.js", "/favicon.ico")

    /** Devuelve true si la peticion remota puede seguir; si no, lanza la respuesta de rechazo. */
    fun puerta(p: Peticion) {
        val galleta = Regex("(?:^|;\\s*)nexus_dev=([^;]+)").find(p.cabeceras["cookie"] ?: "")?.groupValues?.get(1)
        val id = dispositivos.comprobar(galleta ?: p.cabeceras["x-nexus-device"], p.cliente)
        if (id != null) { p.dispositivo = id; return }
        if (p.ruta in ABIERTAS || p.ruta.startsWith("/static/")) return
        if (p.ruta == "/" && p.metodo == "GET") {
            val html = n.plataforma.recurso("datos/pair.html")?.let { String(it, Charsets.UTF_8) } ?: "<h1>Agente IA</h1><p>Dispositivo no emparejado.</p>"
            throw RespuestaError(Respuesta.texto(html.replace("{{FP}}", CertificadoTls.bonita(huella)), "text/html; charset=utf-8", 401))
        }
        falla(401, "Dispositivo no emparejado")
    }

    fun registrar(s: ServidorHttp) {
        fun admin(p: Peticion) { if (!p.admin) falla(403, "Requiere modo administrador") }
        s.post("/api/remote/pair") { p ->
            val ip = p.cliente
            if (limitador.bloqueado("pair:$ip")) falla(429, "Demasiados intentos fallidos: espera 15 minutos")
            val r = dispositivos.emparejar(p.texto("code"), p.texto("name"), ip)
            if (r == null) { limitador.fallo("pair:$ip"); log.aviso("Emparejamiento remoto rechazado desde $ip"); falla(401, "Código incorrecto o caducado (pide uno nuevo en tu Agente IA)") }
            limitador.limpiar("pair:$ip")
            log.info("Dispositivo emparejado: ${r.second.optString("name")} ($ip)")
            n.difundir(jo("type" to "remote", "event" to "paired", "device" to r.second))
            val galleta = "nexus_dev=${r.first}; Max-Age=31536000; HttpOnly; SameSite=Strict; Path=/" + if (p.remoto) "; Secure" else ""
            Respuesta(200, "application/json", jo("ok" to true, "device" to r.second, "token" to r.first).toString().toByteArray(), mapOf("Set-Cookie" to galleta))
        }
        s.get("/api/remote") { p -> admin(p); estado() }
        s.post("/api/remote/enable") { p ->
            admin(p)
            val b = p.json(); val on = b.optBoolean("enabled"); val puertoN = b.optInt("port", 8443)
            if (puertoN !in 1024..65535 || puertoN == n.servidor.puerto) falla(400, "Puerto no válido (1024-65535 y distinto del puerto local)")
            n.config.poner("remote.enabled", on, false); n.config.poner("remote.port", puertoN)
            certificado(); aplicar()
            estado().put("restart_required", false)
        }
        s.post("/api/remote/pairing") { p ->
            admin(p)
            val nombre = p.texto("name"); val par = dispositivos.nuevoEmparejamiento(nombre); val u = urls()
            JSONObject(par.toString()).put("invite", invitacion(par, nombre)).put("urls", JSONArray(u)).put("fingerprint", CertificadoTls.bonita(huella))
                .put("links", JSONArray(u.map { "${it.getString("url")}/?pair=${par.getString("code")}" }))
        }
        s.delete("/api/remote/devices/{id}") { p ->
            admin(p)
            if (!dispositivos.revocar(p.p("id"))) falla(404, "Dispositivo no encontrado")
            n.servidor.sockets.filter { it.dispositivo == p.p("id") }.forEach { it.cerrar() }
            jo("ok" to true)
        }
        s.post("/api/remote/upnp") { p ->
            admin(p)
            val abrir = p.json().optBoolean("open")
            try {
                val gw = Upnp.descubrir(); val ext = gw.ipExterna()
                upnp = if (abrir) jo("mapped" to true, "external_ip" to ext, "internal" to gw.abrir(puerto()), "error" to "", "cgnat" to Direcciones.privadaOCgnat(ext))
                else { gw.cerrar(puerto()); jo("mapped" to false, "external_ip" to ext, "error" to "", "cgnat" to Direcciones.privadaOCgnat(ext)) }
            } catch (e: Exception) { upnp = jo("mapped" to false, "external_ip" to "", "error" to (e.message ?: "error")) }
            estado()
        }
        s.post("/api/remote/public-ip") { p ->
            admin(p)
            ipPublica = consultarIpPublica()
            val ext = upnp.optString("external_ip")
            trasCgnat = (ext.isNotEmpty() && ext != ipPublica) || Direcciones.privadaOCgnat(ext.ifEmpty { ipPublica })
            estado()
        }
        s.get("/api/remote/router") { p ->
            admin(p)
            Router.detectar(puerto()).put("enabled", n.config.bool("remote.enabled", false)).put("listening", escuchando != null).put("port", puerto())
        }
        s.post("/api/remote/check") { p ->
            admin(p)
            ipPublica = consultarIpPublica()
            val ext = upnp.optString("external_ip")
            trasCgnat = (ext.isNotEmpty() && ext != ipPublica) || Direcciones.privadaOCgnat(ext.ifEmpty { ipPublica })
            val ok = escuchando != null && Router.alcanzable(ipPublica, puerto())
            jo("public_ip" to ipPublica, "port" to puerto(), "listening" to (escuchando != null), "reachable" to ok, "behind_cgnat" to trasCgnat, "url" to "https://$ipPublica:${puerto()}")
        }
        s.post("/api/remote/certificate") { p -> admin(p); certificado(true); parar(); aplicar(); estado().put("restart_required", false) }

        // VPN WireGuard: en el movil no hay tunel de sistema que levantar; se explica y se ofrece el acceso remoto
        val sinVpn = "La VPN WireGuard es del Agente IA de escritorio: en el móvil usa el acceso remoto (HTTPS con dispositivos emparejados) o conéctate a la VPN de tu PC."
        s.get("/api/vpn") { p ->
            admin(p)
            jo("enabled" to false, "port" to n.config.ent("vpn.port", 51820), "subnet" to n.config.texto("vpn.subnet", "10.78.0.0/24"), "server_ip" to "", "public_key" to "",
                "peers" to JSONArray(), "conf_path" to "", "platform" to "android", "wireguard" to false, "tunnel_up" to false,
                "listening_lan" to (n.config.texto("server.host", "127.0.0.1") !in listOf("127.0.0.1", "localhost")),
                "instructions" to jo("android" to jo("title" to "Android", "install" to JSONArray(), "up" to JSONArray())), "unsupported" to sinVpn)
        }
        for (r in listOf("/api/vpn/enable", "/api/vpn/peers", "/api/vpn/apply", "/api/vpn/upnp")) s.post(r) { _ -> falla(400, sinVpn) }
        s.delete("/api/vpn/peers/{id}") { _ -> falla(400, sinVpn) }
        s.get("/api/vpn/server.conf") { _ -> falla(400, sinVpn) }
    }
}

/** Respuesta ya hecha que corta el tratamiento de una peticion (p. ej. la pagina de emparejamiento). */
class RespuestaError(val respuesta: Respuesta) : RuntimeException("respuesta")
