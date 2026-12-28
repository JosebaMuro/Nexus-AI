package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest

/*
 * Instaladores sin conexion, el «maletin» (port de nexus/instaladores.py).
 *
 * Junta los instaladores de todas las plataformas para pasarlos a otros equipos sin internet: la propia APK (Android
 * da su ruta), y los grandes (Windows, Linux, macOS...), que se bajan UNA vez de la Release de GitHub de esta
 * version, se comprueban con su SHA256 y desde entonces estan disponibles sin conexion. Tambien se pueden importar
 * de una carpeta. Un servidor de solo lectura en la red local (puerto 8776) los reparte con una pagina de descarga
 * reanudable, sin tocar la API de Agente IA.
 */
class Instaladores(private val n: Nucleo) {
    companion object {
        const val REPO = "JosebaMuro/Nexus-AI"
        const val PUERTO = 8776
        const val MARGEN = 300L * 1024 * 1024
        // id, plataforma, detalle, patron del nombre ({v} es la version)
        val CATALOGO = listOf(
            listOf("android-kotlin", "Android", "APK Kotlin (todo dentro, ARM64, con Termux)", "Nexus-Office-{v}-android-kotlin.apk"),
            listOf("android-autonomo", "Android", "APK autónoma (todo dentro, ARM64)", "Nexus-Office-{v}-android-autonomo.apk"),
            listOf("android-cliente", "Android", "APK cliente (se conecta a un ordenador)", "Nexus-Office-{v}-android-vpn.apk"),
            listOf("windows-x64", "Windows", "x64 (Intel/AMD)", "Nexus-Office-Setup-{v}-windows-x64.exe"),
            listOf("windows-arm64", "Windows", "ARM64 (Snapdragon X)", "Nexus-Office-Setup-{v}-windows-arm64.exe"),
            listOf("linux-x86_64-run", "Linux x86_64", "instalador .run", "Nexus-Office-{v}-linux-x86_64.run"),
            listOf("linux-x86_64-deb", "Linux x86_64", "paquete .deb (Debian, Ubuntu)", "nexus-office_{v}_amd64.deb"),
            listOf("linux-x86_64-appimage", "Linux x86_64", "AppImage", "Nexus-Office-{v}-linux-x86_64.AppImage"),
            listOf("linux-x86_64-flatpak", "Linux x86_64", "Flatpak", "Nexus-Office-{v}-linux-x86_64.flatpak"),
            listOf("linux-aarch64-run", "Linux ARM64 / Raspberry Pi", "instalador .run", "Nexus-Office-{v}-linux-aarch64.run"),
            listOf("linux-aarch64-deb", "Linux ARM64 / Raspberry Pi", "paquete .deb", "nexus-office_{v}_arm64.deb"),
            listOf("linux-aarch64-appimage", "Linux ARM64 / Raspberry Pi", "AppImage", "Nexus-Office-{v}-linux-aarch64.AppImage"),
            listOf("linux-aarch64-flatpak", "Linux ARM64 / Raspberry Pi", "Flatpak", "Nexus-Office-{v}-linux-aarch64.flatpak"),
            listOf("macos-arm64", "macOS", "Apple Silicon (M1 y posteriores)", "Nexus-Office-{v}-macos-arm64.tar.gz"),
            listOf("macos-x86_64", "macOS", "Intel", "Nexus-Office-{v}-macos-x86_64.tar.gz"),
            listOf("ubuntu-minima", "Ubuntu mínima", "script que rehace la Ubuntu mínima con el demonio", "rehacer-ubuntu.sh"),
            listOf("codigo-fuente", "Código fuente", "zip del proyecto limpio", "Nexus-Office-{v}-codigo-fuente.zip"),
            listOf("manual-usuario", "Documentación", "manual de usuario (PDF)", "Manual-de-usuario.pdf"),
            listOf("doc-tecnica", "Documentación", "documentación técnica (PDF)", "Documentacion-tecnica.pdf"),
            listOf("leeme", "Documentación", "qué fichero bajar para cada equipo", "LEEME.txt"),
        )
        val COMO = mapOf(
            "Android" to "Abre la APK en el otro móvil y permite instalar apps de origen desconocido.",
            "Windows" to "Ejecuta el .exe; puede instalarse como servicio de Windows.",
            "Linux x86_64" to "sh fichero.run, o sudo apt install ./fichero.deb, o la AppImage con chmod +x.",
            "Linux ARM64 / Raspberry Pi" to "sh fichero.run, o sudo apt install ./fichero.deb, o la AppImage con chmod +x.",
            "macOS" to "tar xzf fichero.tar.gz y abre Agente IA.",
            "Ubuntu mínima" to "sudo bash rehacer-ubuntu.sh en una Ubuntu Server mínima.")
        private val NOMBRE_SEGURO = Regex("^[A-Za-z0-9._-]{1,160}$")

        fun humano(n0: Long): String {
            var n = n0.toDouble()
            for (u in listOf("B", "KB", "MB", "GB")) {
                if (n < 1024 || u == "GB") return if (u == "B" || u == "KB") "${n.toLong()} $u" else "%.1f $u".format(java.util.Locale.ROOT, n).replace(".", ",")
                n /= 1024
            }
            return n0.toString()
        }

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { i -> val b = ByteArray(1 shl 20); while (true) { val k = i.read(b); if (k < 0) break; md.update(b, 0, k) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun ipsLocales(): List<String> {
            val ips = ArrayList<String>()
            try {
                for (ni in NetworkInterface.getNetworkInterfaces()) {
                    if (!ni.isUp || ni.isLoopback || ni.name.startsWith("docker") || ni.name.startsWith("veth") || ni.name.startsWith("br-")) continue
                    for (a in ni.inetAddresses) if (a is Inet4Address && !a.isLoopbackAddress) ips.add(a.hostAddress ?: continue)
                }
            } catch (_: Exception) {}
            return ips.distinct().sortedWith(compareBy({ ip -> !(ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) }, { it }))
        }
    }

    private val log = Log("instaladores")
    val version = VERSION
    val carpeta = File(n.plataforma.datos, "instaladores").apply { mkdirs() }
    private val mu = Any()
    private val cola = ArrayList<String>()
    @Volatile private var hilo: Thread? = null
    @Volatile private var cancelado = false
    @Volatile var descarga = JSONObject()
    private val errores = HashMap<String, String>()
    private var srv: ServidorHttp? = null

    private fun nombre(patron: String, v: String) = patron.replace("{v}", v)
    private fun entrada(id: String) = CATALOGO.firstOrNull { it[0] == id } ?: throw IllegalArgumentException("instalador desconocido: $id")

    // ------------------------------------------------------------ catalogo de la Release (cache local)
    private val releaseJson get() = File(carpeta, "release.json")
    fun release(): JSONObject = try { JSONObject(releaseJson.readText()) } catch (_: Exception) { JSONObject() }

    fun actualizarRelease(): JSONObject {
        val api = "https://api.github.com/repos/$REPO/releases"
        var aviso = ""
        val cab = mapOf("Accept" to "application/vnd.github+json", "User-Agent" to "AgenteIA/$VERSION")
        var r = Red.pedir("$api/tags/v$version", cabeceras = cab, timeoutMs = 15000)
        if (!r.ok) {
            r = Red.pedir("$api/latest", cabeceras = cab, timeoutMs = 15000)
            if (!r.ok) throw RuntimeException("GitHub respondió HTTP ${r.codigo}")
            aviso = "La versión $version no tiene Release; se usa ${r.json().optString("tag_name")}."
        }
        val rel = r.json()
        val assets = JSONObject()
        for (a in (rel.optJSONArray("assets") ?: JSONArray()).objetos()) assets.put(a.optString("name"), jo("tam" to a.optLong("size"), "url" to a.optString("browser_download_url")))
        val sumas = JSONObject()
        assets.optJSONObject("SHA256SUMS.txt")?.let { s ->
            val t = Red.pedir(s.getString("url"), cabeceras = mapOf("User-Agent" to "AgenteIA/$VERSION"), timeoutMs = 15000)
            if (!t.ok) throw RuntimeException("SHA256SUMS.txt: HTTP ${t.codigo}")
            for (l in t.texto.lines()) { val p = l.trim().split(Regex("\\s+")); if (p.size == 2) sumas.put(p[1].trimStart('*'), p[0].lowercase()) }
        }
        val tag = rel.optString("tag_name", "v$version")
        val info = jo("tag" to tag, "version" to tag.removePrefix("v"), "url" to rel.optString("html_url"), "assets" to assets, "sha256" to sumas,
            "consultado" to java.time.LocalDateTime.now().toString().take(16).replace("T", " "), "aviso" to aviso)
        escribirAtomico(releaseJson, info.toString(1))
        return info
    }

    fun versionRelease(): String = release().optString("version").ifEmpty { version }

    // ------------------------------------------------------------ que hay
    private val verificadosJson get() = File(carpeta, "verificados.json")
    private fun verificados(): JSONObject = try { JSONObject(verificadosJson.readText()) } catch (_: Exception) { JSONObject() }
    @Synchronized private fun marcar(nombre: String, estado: String?) {
        val v = verificados(); if (estado == null) v.remove(nombre) else v.put(nombre, estado); escribirAtomico(verificadosJson, v.toString(1))
    }

    /** (fichero, nombre, origen) de un elemento; origen: app, equipo o "". */
    fun localizar(id: String): Triple<File?, String, String> {
        val patron = entrada(id)[3]
        for (v in linkedSetOf(version, versionRelease())) {
            val nom = nombre(patron, v)
            if (id == "android-kotlin" && v == version) n.plataforma.apkPropia()?.takeIf { it.isFile }?.let { return Triple(it, nom, "app") }
            File(carpeta, nom).takeIf { it.isFile }?.let { return Triple(it, nom, "equipo") }
        }
        return Triple(null, nombre(patron, versionRelease()), "")
    }

    fun estado(): JSONObject {
        val rel = release(); val assets = rel.optJSONObject("assets") ?: JSONObject(); val sumas = rel.optJSONObject("sha256") ?: JSONObject(); val ver = verificados()
        val (enCola, desc) = synchronized(mu) { cola.toList() to JSONObject(descarga.toString()) }
        val items = CATALOGO.map { (id, plataforma, detalle, _) ->
            val (f, nom, origen) = localizar(id)
            val tam = f?.length() ?: assets.optJSONObject(nom)?.optLong("tam") ?: 0L
            val est = when {
                desc.optString("id") == id -> "descargando"; id in enCola -> "en cola"; f != null -> "listo"
                assets.has(nom) -> "falta"; assets.length() > 0 -> "no publicado"; else -> "falta"
            }
            jo("id" to id, "plataforma" to plataforma, "detalle" to detalle, "nombre" to nom, "tam" to tam, "estado" to est, "origen" to origen,
                "ruta" to (f?.path ?: ""), "sha256" to sumas.optString(nom), "verificado" to (if (origen == "equipo") ver.optString(nom) else if (origen == "app") "app" else ""),
                "error" to synchronized(mu) { errores[id] ?: "" })
        }
        val listos = items.filter { it.getString("estado") == "listo" }
        return jo("version" to version, "release" to jo("tag" to rel.opt("tag"), "url" to rel.opt("url"), "consultado" to rel.opt("consultado"), "aviso" to rel.opt("aviso")),
            "carpeta" to carpeta.path, "libre" to carpeta.usableSpace, "items" to JSONArray(items), "descarga" to desc, "cola" to JSONArray(enCola),
            "listos" to listos.size, "bytes_listos" to listos.sumOf { it.getLong("tam") },
            "faltan_bytes" to items.filter { it.getString("estado") == "falta" }.sumOf { it.getLong("tam") }, "compartir" to compartirEstado())
    }

    // ------------------------------------------------------------ descargas (una vez, luego sin conexion)
    fun descargar(ids: List<String>): JSONObject {
        val rel = release().takeIf { it.has("assets") } ?: actualizarRelease()
        val assets = rel.getJSONObject("assets")
        synchronized(mu) {
            val nuevos = ArrayList<String>()
            for (i in ids) {
                entrada(i)
                val (f, nom, _) = localizar(i)
                if (f != null || i in cola || descarga.optString("id") == i) continue
                require(assets.has(nom)) { "$nom no está en la Release ${rel.optString("tag")}" }
                nuevos.add(i)
            }
            val necesita = (nuevos + cola).sumOf { assets.optJSONObject(localizar(it).second)?.optLong("tam") ?: 0L }
            val libre = carpeta.usableSpace
            require(necesita + MARGEN <= libre) { "No hay espacio: hacen falta ${humano(necesita)} y quedan ${humano(libre)} libres" }
            cola.addAll(nuevos); cancelado = false
            if (nuevos.isNotEmpty() && hilo?.isAlive != true) hilo = Thread({ bucle() }, "maletin-descargas").apply { isDaemon = true; start() }
        }
        return estado()
    }

    fun cancelar() { synchronized(mu) { cola.clear(); cancelado = true } }

    private fun bucle() {
        while (true) {
            val id: String; val nom: String; val url: String; val esperado: String
            synchronized(mu) {
                if (cola.isEmpty()) { descarga = JSONObject(); return }
                id = cola.removeAt(0); nom = localizar(id).second
                val rel = release(); val a = rel.getJSONObject("assets").getJSONObject(nom)
                url = a.getString("url"); esperado = rel.optJSONObject("sha256")?.optString(nom).orEmpty()
                descarga = jo("id" to id, "nombre" to nom, "hecho" to 0, "total" to a.optLong("tam"), "t0" to ahora())
                errores.remove(id)
            }
            val dest = File(carpeta, nom)
            try {
                bajar(url, dest) { hecho, total -> descarga.put("hecho", hecho).put("total", if (total > 0) total else descarga.optLong("total")) }
                comprobar(dest, esperado)
            } catch (e: InterruptedException) {
                synchronized(mu) { descarga = JSONObject() }; return   // el .part se queda: la proxima vez se reanuda
            } catch (e: Exception) {
                synchronized(mu) { errores[id] = (e.message ?: e.javaClass.simpleName).take(300) }
            }
        }
    }

    /** Descarga con reanudacion (.part + Range), reintentos y cancelacion. */
    private fun bajar(url: String, dest: File, avance: (Long, Long) -> Unit) {
        val part = File(dest.path + ".part"); var intentos = 0
        while (true) {
            try {
                val ya = if (part.exists()) part.length() else 0L
                val c = URL(url).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true; c.connectTimeout = 20000; c.readTimeout = 60000
                c.setRequestProperty("User-Agent", "AgenteIA/$VERSION")
                if (ya > 0) c.setRequestProperty("Range", "bytes=$ya-")
                val cod = c.responseCode
                if (cod == 416) { part.renameTo(dest); return }
                if (cod >= 400) throw RuntimeException("HTTP $cod al descargar ${dest.name}")
                val reanuda = cod == 206
                val total = (if (reanuda) ya else 0L) + c.contentLengthLong.coerceAtLeast(0)
                RandomAccessFile(part, "rw").use { raf ->
                    if (reanuda) raf.seek(ya) else raf.setLength(0)
                    var hecho = if (reanuda) ya else 0L; val buf = ByteArray(1 shl 16)
                    c.inputStream.use { ins ->
                        while (true) {
                            if (cancelado) throw InterruptedException()
                            val k = ins.read(buf); if (k < 0) break
                            raf.write(buf, 0, k); hecho += k; avance(hecho, total)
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

    private fun comprobar(f: File, esperado: String): String {
        if (esperado.isEmpty()) { marcar(f.name, "sin suma"); return "sin suma" }
        if (sha256(f) != esperado) { f.delete(); marcar(f.name, null); throw IllegalArgumentException("${f.name}: el SHA256 no coincide; se ha borrado (vuelve a descargarlo)") }
        marcar(f.name, "sha256"); return "sha256"
    }

    private fun nombresConocidos(): Set<String> = CATALOGO.flatMap { c -> linkedSetOf(version, versionRelease()).map { nombre(c[3], it) } }.toSet()

    fun revisar(): JSONObject {
        val sumas = release().optJSONObject("sha256") ?: JSONObject(); val nombres = nombresConocidos()
        val hechos = JSONArray(); val malos = JSONArray()
        for (f in (carpeta.listFiles() ?: emptyArray()).sortedBy { it.name }) {
            if (!f.isFile || f.name !in nombres || verificados().optString(f.name).isNotEmpty()) continue
            try { hechos.put(ja(f.name, comprobar(f, sumas.optString(f.name)))) } catch (e: IllegalArgumentException) { malos.put(e.message) }
        }
        val e = estado(); e.put("comprobados", hechos).put("errores", malos); return e
    }

    fun importar(origen: String): JSONObject {
        val src = File(origen.trim().replaceFirst(Regex("^~"), System.getProperty("user.home") ?: ""))
        require(src.isDirectory) { "No existe la carpeta $origen (o la app no tiene permiso para leerla)" }
        val nombres = nombresConocidos() + "SHA256SUMS.txt"
        val copiados = JSONArray()
        for (f in (src.listFiles() ?: emptyArray()).sortedBy { it.name }) {
            if (!f.isFile || f.name !in nombres || File(carpeta, f.name).isFile) continue
            require(f.length() + MARGEN <= carpeta.usableSpace) { "No hay espacio para ${f.name}" }
            val tmp = File(carpeta, f.name + ".part"); f.copyTo(tmp, true)
            if (!tmp.renameTo(File(carpeta, f.name))) throw RuntimeException("no se pudo copiar ${f.name}")
            copiados.put(f.name)
        }
        val sums = File(carpeta, "SHA256SUMS.txt")
        if (sums.isFile) {   // sumas de la Release copiadas con los ficheros: sirven sin conexion
            val rel = release().takeIf { it.length() > 0 } ?: jo("tag" to "v$version", "version" to version, "assets" to JSONObject())
            val s = rel.optJSONObject("sha256") ?: JSONObject().also { rel.put("sha256", it) }
            for (l in sums.readText().lines()) { val p = l.trim().split(Regex("\\s+")); if (p.size == 2 && !s.has(p[1].trimStart('*'))) s.put(p[1].trimStart('*'), p[0].lowercase()) }
            escribirAtomico(releaseJson, rel.toString(1))
        }
        return revisar().put("copiados", copiados)
    }

    fun borrar(id: String) {
        val (f, nom, origen) = localizar(id)
        require(origen == "equipo" && f != null) { "Solo se pueden borrar los instaladores guardados en el equipo" }
        f.delete(); File(carpeta, "$nom.part").delete(); marcar(nom, null)
    }

    // ------------------------------------------------------------ repartir por la red local
    fun disponibles(): Map<String, Pair<File, JSONObject>> = estado().getJSONArray("items").objetos()
        .filter { it.getString("estado") == "listo" && it.getString("ruta").isNotEmpty() }.associate { it.getString("nombre") to (File(it.getString("ruta")) to it) }

    @Synchronized fun compartir(activo: Boolean, puerto: Int = PUERTO): JSONObject {
        if (!activo) { srv?.parar(); srv = null; return compartirEstado() }
        if (srv != null) return compartirEstado()
        val s = ServidorHttp(Log("maletin-red"))
        s.get("/") { _ -> Respuesta.texto(pagina(), "text/html; charset=utf-8") }
        s.get("/index.html") { _ -> Respuesta.texto(pagina(), "text/html; charset=utf-8") }
        s.get("/SHA256SUMS.txt") { _ -> Respuesta.texto(disponibles().entries.filter { it.value.second.optString("sha256").isNotEmpty() }
            .joinToString("") { "${it.value.second.getString("sha256")}  ${it.key}\n" }) }
        s.get("/f/{nombre}") { p ->
            val nom = p.p("nombre"); val d = disponibles()
            if (!NOMBRE_SEGURO.matches(nom) || nom !in d) Respuesta.texto("No encontrado", codigo = 404)
            else Respuesta(tipo = if (nom.endsWith(".apk")) "application/vnd.android.package-archive" else "application/octet-stream",
                cabeceras = mapOf("Content-Disposition" to "attachment; filename=\"$nom\""), fichero = d.getValue(nom).first)
        }
        try { s.arrancar("0.0.0.0", puerto) } catch (e: Exception) { throw IllegalStateException("No se puede abrir el puerto $puerto: ${e.message}") }
        srv = s
        return compartirEstado()
    }

    fun compartirEstado(): JSONObject {
        val s = srv ?: return jo("activo" to false, "urls" to JSONArray())
        return jo("activo" to true, "puerto" to s.puerto, "urls" to JSONArray(ipsLocales().map { "http://$it:${s.puerto}/" }))
    }

    fun parar() { cancelar(); compartir(false) }

    private fun pagina(): String {
        fun e(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val grupos = LinkedHashMap<String, MutableList<JSONObject>>()
        for ((_, par) in disponibles()) grupos.getOrPut(par.second.getString("plataforma")) { ArrayList() }.add(par.second)
        val filas = StringBuilder()
        for ((plat, its) in grupos) {
            filas.append("<h2>${e(plat)}</h2>"); COMO[plat]?.let { filas.append("<p class=c>${e(it)}</p>") }
            for (it in its) {
                val sha = it.optString("sha256").takeIf { s -> s.isNotEmpty() }?.let { s -> "<div class=s>SHA256 ${e(s)}</div>" } ?: ""
                filas.append("<a class=f href=\"/f/${URLEncoder.encode(it.getString("nombre"), "UTF-8")}\"><b>${e(it.getString("detalle"))}</b>" +
                    "<span>${e(it.getString("nombre"))} · ${humano(it.getLong("tam"))}</span>$sha</a>")
            }
        }
        val cuerpo = filas.toString().ifEmpty { "<p>Todavía no hay instaladores guardados en este equipo.</p>" }
        return """<!doctype html><html lang=es><head><meta charset=utf-8>
<meta name=viewport content="width=device-width,initial-scale=1"><title>Agente IA · instaladores</title>
<style>body{font-family:system-ui,sans-serif;max-width:760px;margin:0 auto;padding:16px;background:#0f1216;color:#e8edf2}
h1{font-size:22px}h2{font-size:16px;margin:22px 0 4px;color:#7fd1ff}.c{margin:0 0 8px;color:#9aa7b4;font-size:14px}
a.f{display:block;padding:12px 14px;margin:8px 0;border-radius:10px;background:#1a2027;color:inherit;text-decoration:none;border:1px solid #2a333d}
a.f span{display:block;color:#9aa7b4;font-size:13px;margin-top:2px}.s{font:11px monospace;color:#6b7785;word-break:break-all;margin-top:4px}
</style></head><body><h1>Agente IA ${e(version)} · instaladores</h1>
<p class=c>Descarga sin internet desde el equipo que comparte. Las descargas se pueden reanudar. <a href="/SHA256SUMS.txt" style="color:#7fd1ff">SHA256SUMS.txt</a></p>
$cuerpo</body></html>"""
    }

    // ------------------------------------------------------------ API
    fun registrar(s: ServidorHttp) {
        fun admin(p: Peticion) { if (!p.admin) falla(403, "Requiere modo administrador") }
        s.get("/api/instaladores") { _ -> estado() }
        s.post("/api/instaladores/release") { p ->
            admin(p)
            try { actualizarRelease() } catch (e: Exception) { falla(502, "No se ha podido consultar la Release (hace falta conexión una vez): ${e.message}") }
            estado()
        }
        s.post("/api/instaladores/descargar") { p ->
            admin(p)
            try { descargar(p.json().optJSONArray("ids")?.textos() ?: emptyList()) }
            catch (e: IllegalArgumentException) { throw e } catch (e: Exception) { falla(502, "Sin conexión con GitHub: ${e.message}") }
        }
        s.post("/api/instaladores/cancelar") { p -> admin(p); cancelar(); estado() }
        s.post("/api/instaladores/revisar") { p -> admin(p); revisar() }
        s.post("/api/instaladores/importar") { p -> admin(p); importar(p.json().optString("carpeta")) }
        s.delete("/api/instaladores/{ident}") { p -> admin(p); borrar(URLDecoder.decode(p.p("ident"), "UTF-8")); estado() }
        s.post("/api/instaladores/compartir") { p ->
            admin(p)
            val b = p.json(); val puerto = b.optInt("puerto", PUERTO)
            if (puerto !in 1024..65535) falla(400, "Puerto entre 1024 y 65535")
            try { compartir(b.optBoolean("activo", true), puerto) } catch (e: IllegalStateException) { falla(409, e.message ?: "") }
        }
        s.get("/api/instaladores/fichero/{ident}") { p ->
            val id = p.p("ident")
            if (CATALOGO.none { it[0] == id }) falla(404, "instalador desconocido")
            val (f, nom, _) = localizar(id)
            if (f == null) falla(404, "no está en este equipo")
            Respuesta(tipo = "application/octet-stream", cabeceras = mapOf("Content-Disposition" to "attachment; filename=\"$nom\""), fichero = f)
        }
    }
}
