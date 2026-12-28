package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64

/*
 * Efesto (la ultima version del proyecto Herrero, https://github.com/josebamuro/herrero) dentro de la app Kotlin:
 * la pestana HERRERO y el agente Herrero usan su motor nativo, el mismo codigo Dart de la app Efesto compilado AOT
 * para ARM64 (no se reescribe en Kotlin: Dart AOT ya es codigo maquina y daria lo mismo o mas lento; ver
 * docs/HERRERO.md). Va en las bibliotecas nativas de la APK (packaging/fetch_efesto.py --target android-arm64):
 *   libefesto-ld.so          cargador de glibc (termux-glibc)
 *   libefesto-glibc-*.so     libc.so.6, libm.so.6... con otro nombre (solo se extraen los lib*.so)
 *   libefesto-run.so         dartaotruntime
 *   libefesto-aot.so         snapshot AOT de herrero-tui
 *   libefesto-font-*.so      Roboto para los PDF
 * Se lanza «ld --library-path glibc run aot --servidor» solo en 127.0.0.1 con una clave aleatoria, como hace
 * nexus/efesto.py en la edicion Python. Es un proceso propio de la app (fuera de Termux), no lo controla ningun agente.
 */
class Efesto(private val n: Nucleo) {
    private val log = Log("efesto")
    @Volatile private var proc: Process? = null
    @Volatile var puerto = 0; private set
    @Volatile private var clave = ""
    @Volatile var error = ""; private set
    private val base get() = File(n.plataforma.datos, "efesto")

    companion object {
        const val LD = "libefesto-ld.so"
        const val RUN = "libefesto-run.so"
        const val AOT = "libefesto-aot.so"
    }

    /** Orden para lanzar herrero-tui: en Android con el cargador; en el PC (pruebas) un herrero-tui de NEXUS_EFESTO. */
    fun lanzador(): List<String>? {
        val libs = n.plataforma.bibliotecasNativas
        if (libs.isNotEmpty() && listOf(LD, RUN, AOT).all { File(libs, it).isFile }) {
            enlazar(File(libs))
            return listOf(File(libs, LD).path, "--library-path", "${File(base, "glibc").path}:$libs",
                File(libs, RUN).path, File(libs, AOT).path)
        }
        val propio = System.getenv("NEXUS_EFESTO") ?: n.config.texto("efesto.ruta")
        if (propio.isNotEmpty()) {
            val f = File(propio).let { if (it.isDirectory) File(it, "herrero-tui") else it }
            if (f.isFile && f.canExecute()) return listOf(f.path)
        }
        return null
    }

    fun instalado(): Boolean = n.config.obj("efesto").optBoolean("activo", true) && lanzador() != null
    fun enMarcha(): Boolean = proc?.isAlive == true

    /** glibc y fuentes con su nombre real (libc.so.6, assets/fonts/Roboto-Regular.ttf) en la carpeta de datos. */
    private fun enlazar(libs: File) {
        for ((prefijo, destino) in listOf("libefesto-glibc-" to File(base, "glibc"), "libefesto-font-" to File(base, "assets/fonts"))) {
            destino.mkdirs()
            libs.listFiles { f -> f.name.startsWith(prefijo) && f.name.endsWith(".so") }?.forEach { f ->
                val enlace = File(destino, f.name.removePrefix(prefijo).removeSuffix(".so")).toPath()
                try {
                    val actual = try { java.nio.file.Files.readSymbolicLink(enlace).toString() } catch (_: Exception) { "" }
                    if (actual != f.path) {
                        java.nio.file.Files.deleteIfExists(enlace)
                        java.nio.file.Files.createSymbolicLink(enlace, f.toPath())
                    }
                } catch (e: Exception) { log.aviso("No se pudo enlazar ${f.name}: ${e.message}") }
            }
        }
    }

    @Synchronized
    fun arrancar() {
        if (enMarcha()) return
        val orden = lanzador() ?: falla(503, "Efesto no viene en esta APK")
        puerto = ServerSocket(0).use { it.localPort }
        clave = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(18).also { SecureRandom().nextBytes(it) })
        val args = ArrayList(orden)
        val fl = n.config.obj("freellmapi")
        val url = fl.optString("url", ""); val k = fl.optString("clave", "")
        if (n.config.obj("efesto").optBoolean("ia", true) && url.isNotEmpty() && k.isNotEmpty()) {
            args += listOf("--endpoint", if (url.trimEnd('/').endsWith("/v1")) url.trimEnd('/') else url.trimEnd('/') + "/v1", "--api-key", k)
        } else args += "--sin-ia"
        args += listOf("--servidor", "--escuchar", "127.0.0.1", "--puerto", "$puerto", "--clave", clave)
        base.mkdirs()
        val logF = File(n.plataforma.datos, "logs/efesto.log").also { it.parentFile?.mkdirs() }
        val pb = ProcessBuilder(args).directory(base).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.to(logF))
        pb.environment().apply {
            remove("LD_PRELOAD"); remove("LD_LIBRARY_PATH")
            put("HOME", base.path); put("XDG_DATA_HOME", base.path); put("HERRERO_CONFIG", base.path)
            put("HERRERO_DATOS", File(base, "datos").path); put("HERRERO_MODELOS", File(base, "modelos").path)
            put("HERRERO_CLAVE", clave); put("TMPDIR", File(base, "tmp").also { it.mkdirs() }.path)
        }
        val p = pb.start()
        proc = p
        log.info("Efesto arrancado en 127.0.0.1:$puerto")
        val fin = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < fin) {
            if (!p.isAlive) {
                error = "Efesto se ha cerrado al arrancar (codigo ${p.exitValue()}): ${cola(logF)}"
                proc = null
                falla(503, error)
            }
            try { pedir("GET", "estado", null, 2000); error = ""; return } catch (_: Exception) { Thread.sleep(150) }
        }
        error = "Efesto no contesta: ${cola(logF)}"
        falla(504, error)
    }

    private fun cola(f: File): String = try { f.readText().takeLast(400).trim() } catch (_: Exception) { "" }

    fun parar() { proc?.destroy(); proc = null }

    /** Peticion a la API de Efesto (JSON o bytes con su tipo). */
    private fun pedir(metodo: String, ruta: String, cuerpo: JSONObject?, timeoutMs: Int = 240_000): Triple<ByteArray, String, String> {
        val c = URL("http://127.0.0.1:$puerto/api/${ruta.trimStart('/')}").openConnection() as HttpURLConnection
        c.requestMethod = metodo; c.connectTimeout = timeoutMs.coerceAtMost(10_000); c.readTimeout = timeoutMs
        c.setRequestProperty("Authorization", "Bearer $clave")
        if (cuerpo != null) {
            c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(cuerpo.toString().toByteArray()) }
        }
        val cod = c.responseCode
        val datos = (if (cod >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
        if (cod >= 400) {
            val msg = try { JSONObject(String(datos)).optString("error") } catch (_: Exception) { "" }
            falla(cod, msg.ifEmpty { "Efesto: HTTP $cod" })
        }
        return Triple(datos, c.contentType ?: "application/octet-stream", c.getHeaderField("Content-Disposition") ?: "")
    }

    fun api(metodo: String, ruta: String, cuerpo: JSONObject? = null, timeoutMs: Int = 240_000): Triple<ByteArray, String, String> {
        if (!enMarcha()) arrancar()
        return try { pedir(metodo, ruta, cuerpo, timeoutMs) } catch (e: java.io.IOException) {
            if (enMarcha()) falla(502, "Efesto no responde: ${e.message}")
            arrancar(); pedir(metodo, ruta, cuerpo, timeoutMs)
        }
    }

    fun json(metodo: String, ruta: String, cuerpo: JSONObject? = null): JSONObject =
        JSONObject(String(api(metodo, ruta, cuerpo).first, Charsets.UTF_8)).also { urls(it) }

    /** /api/ficheros/... de Efesto pasa por /api/herrero/efesto/ficheros/... */
    private fun urls(r: JSONObject) {
        val fs = r.optJSONArray("ficheros") ?: return
        for (i in 0 until fs.length()) {
            val f = fs.optJSONObject(i) ?: continue
            val u = f.optString("url")
            if (u.startsWith("/api/ficheros/")) f.put("url", "/api/herrero/efesto" + u.removePrefix("/api"))
        }
    }

    fun estado(): JSONObject {
        val r = jo("instalado" to instalado(), "en_marcha" to enMarcha(), "app" to false, "origen" to "https://github.com/josebamuro/herrero",
            "version" to "", "error" to error, "datos" to File(base, "datos").path)
        if (r.getBoolean("instalado")) try {
            val s = json("GET", "estado")
            r.put("servidor", s); r.put("en_marcha", true); r.put("version", s.optString("version")); r.put("error", "")
        } catch (e: Exception) { r.put("error", e.message ?: "$e") }
        return r
    }

    // ------------------------------------------------------------ API para la pestana (las mismas rutas que la Python)
    fun rutas(s: ServidorHttp) {
        s.get("/api/herrero/efesto") { _ -> estado() }
        s.post("/api/herrero/efesto/entender") { p ->
            if (p.texto("texto").isBlank()) falla(400, "Describe la estructura")
            json("POST", "entender", jo("texto" to p.texto("texto"), "ia" to (p.campo("ia") == true)))
        }
        s.post("/api/herrero/efesto/calcular") { p ->
            val b = p.json(); val c = JSONObject()
            for (k in listOf("id", "texto", "tipologia", "cambios", "ia")) if (b.has(k)) c.put(k, b.get(k))
            if (c.optString("id").isEmpty() && c.optString("texto").isBlank()) falla(400, "Describe la estructura")
            json("POST", "calcular", c)
        }
        s.get("/api/herrero/efesto/catalogo") { p -> json("GET", "catalogo?q=" + URLEncoder.encode(p.q("q"), "UTF-8")) }
        s.get("/api/herrero/efesto/proyectos") { _ -> json("GET", "proyectos") }
        s.post("/api/herrero/efesto/proyectos") { p ->
            json("POST", "proyectos", jo("id" to p.texto("id"), "nombre" to p.texto("nombre"), "cliente" to p.texto("cliente"), "obra" to p.texto("obra")))
        }
        s.get("/api/herrero/efesto/proyectos/{pid}") { p -> json("GET", "proyectos/" + URLEncoder.encode(p.p("pid"), "UTF-8")) }
        s.delete("/api/herrero/efesto/proyectos/{pid}") { p ->
            if (!p.admin) falla(401, "Hace falta el modo administrador")
            json("DELETE", "proyectos/" + URLEncoder.encode(p.p("pid"), "UTF-8"))
        }
        s.get("/api/herrero/efesto/ficheros/{sid}/{nombre}") { p ->
            val (d, tipo, disp) = api("GET", "ficheros/${URLEncoder.encode(p.p("sid"), "UTF-8")}/${URLEncoder.encode(p.p("nombre"), "UTF-8")}")
            Respuesta(200, tipo, d, if (disp.isNotEmpty()) mapOf("Content-Disposition" to disp) else emptyMap())
        }
        s.post("/api/herrero/efesto/abrir-app") { _ -> falla(404, "En el movil no hay app de escritorio de Efesto: todo va en esta pestana") }
        // pestana HERRERO: sin el motor clasico (es de la edicion Python) la parte clasica sale vacia
        s.get("/api/herrero") { _ ->
            jo("aviso" to "Predimensionado orientativo según el CTE y el Eurocódigo 3 para presupuestar y preparar el taller. Una " +
                "estructura real necesita el proyecto y la firma de un técnico competente y su ejecución según EN 1090.",
                "tipos" to JSONObject(), "aceros" to JSONArray(), "acabados" to JSONObject(), "cubiertas" to JSONObject(),
                "usos" to JSONObject(), "forjados" to JSONObject(), "zonas_viento" to JSONObject(), "series" to JSONObject(),
                "imagen_ia" to false, "proyectos" to JSONArray(), "clasico" to false)
        }
        s.post("/api/herrero/proyecto") { _ -> falla(501, "En la edicion Kotlin el Herrero calcula con Efesto (arriba en esta pestaña)") }
    }

    // ------------------------------------------------------------ herramienta del agente Herrero
    fun herramientas(sup: Supervisor) {
        val tipos = listOf("nave", "marquesina", "entreplanta", "escalera", "pasarela", "barandilla", "cercha", "torre",
            "estanteria", "cancela", "valla", "portico", "poste")
        sup.registrar(Herramienta("herrero_proyecto",
            "Oficina Herrero con Efesto: a partir de un encargo de estructura metálica («nave de 30x15 en Vitoria», «porche de 6x4 " +
                "galvanizado», «cancela corredera de 5 m»...) calcula cargas (CTE) y perfiles (Eurocódigo 3) y genera despiece, corte, " +
                "chapas, tornillería, soldaduras, planos CAD (PDF y DXF), modelo 3D para SketchUp, render, memoria y presupuesto",
            props("encargo" to tipo("string", "lo que pide el cliente, con medidas"), "tipo" to jo("type" to "string", "enum" to JSONArray(tipos)),
                "largo" to tipo("number", "m"), "ancho" to tipo("number", "m"), "alto" to tipo("number", "m"),
                "ubicacion" to tipo("string", "población"), req = listOf("encargo")),
            "low", Ambito.INTERNO) { a, c ->
            if (!instalado()) falla(503, "Efesto no viene en esta APK")
            val cambios = JSONObject()
            for ((k, campo) in listOf("largo" to "length", "ancho" to "width", "alto" to "height")) if (a.has(k)) cambios.put(campo, a.optDouble(k))
            if (a.optString("ubicacion").isNotEmpty()) cambios.put("city", a.optString("ubicacion"))
            val cuerpo = jo("texto" to a.optString("encargo"), "cambios" to cambios)
            if (a.optString("tipo") in tipos) cuerpo.put("tipologia", a.optString("tipo"))
            val r = json("POST", "calcular", cuerpo)
            val id = "efesto-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date()) + "-" + r.optString("tipologia")
            val dir = File(n.plataforma.datos, "outputs/herrero/$id").also { it.mkdirs() }
            val ficheros = JSONObject()
            val quiero = setOf("proyecto.pdf", "planos-a3.pdf", "planos.dxf", "modelo.dae", "render.png", "despiece.csv", "presupuesto.csv", "memoria.md")
            val fs = r.optJSONArray("ficheros") ?: JSONArray()
            for (i in 0 until fs.length()) {
                val f = fs.getJSONObject(i); val nom = f.optString("nombre")
                if (nom !in quiero) continue
                File(dir, nom).writeBytes(api("GET", "ficheros/${r.optString("id")}/$nom").first)
                ficheros.put(nom, "/outputs/herrero/$id/$nom")
            }
            try { c.emitir(jo("type" to "herrero", "id" to id, "ficheros" to ficheros, "motor" to "efesto")) } catch (_: Exception) {}
            jo("id" to id, "motor" to "Efesto", "resumen" to resumen(r), "ficheros" to ficheros,
                "aviso" to "Predimensionado orientativo (CTE DB-SE-A / EC3): la obra necesita proyecto y firma de un técnico competente y ejecución según EN 1090.")
        })
    }

    fun resumen(r: JSONObject): String {
        val res = r.optJSONObject("resultado") ?: return ""
        val s = res.optJSONObject("resumen") ?: JSONObject()
        val sb = StringBuilder()
        sb.append("${s.optString("tipologia")}: ${s.optString("medidas")}, acero ${s.optString("acero")}, ${s.optString("acabado")}\n")
        sb.append("Acero ${"%.0f".format(s.optDouble("acero_kg"))} kg (${s.optString("ratio")}); soldadura ${"%.1f".format(s.optDouble("soldadura_m"))} m; " +
            "aprovechamiento maximo ${"%.0f".format(100 * s.optDouble("eta_max", 0.0))} %\n")
        val cs = res.optJSONArray("comprobaciones") ?: JSONArray()
        for (i in 0 until minOf(12, cs.length())) {
            val c = cs.getJSONObject(i)
            sb.append("- ${c.optString("elemento")}: ${c.optString("descripcion")} -> ${"%.0f".format(100 * c.optDouble("eta"))} %${if (c.optBoolean("ok")) "" else " NO CUMPLE"}\n")
        }
        res.optJSONObject("presupuesto")?.let { p ->
            sb.append("Presupuesto: total ${"%.2f".format(p.optDouble("total"))} EUR con IVA" +
                (if (p.optInt("sin_precio") > 0) " (${p.optInt("sin_precio")} partidas sin precio)" else "") + "\n")
        }
        val av = res.optJSONArray("avisos") ?: JSONArray()
        for (i in 0 until minOf(6, av.length())) sb.append("Aviso: ${av.optString(i)}\n")
        return sb.toString().trim()
    }
}
