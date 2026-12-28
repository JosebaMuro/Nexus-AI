package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/*
 * Terminal IA de la app Kotlin (port de nexus/terminal): sesiones de consola sobre Termux, procesos de fondo,
 * ficheros con deshacer, ordenes personalizadas y el contexto que necesita el agente «terminal».
 *
 * Cada sesion guarda su carpeta (ruta de Termux), su modo (construir o plan), sus tareas y las variables que
 * exporto; cada orden corre en un bash nuevo de Termux y, al acabar, se recoge el codigo de salida, la carpeta
 * en la que quedo y el entorno. Asi «cd» y «export» valen para la orden siguiente sin un proceso colgado.
 *
 * Todo corre dentro de Termux, el sandbox de los agentes (norma de Joseba): las herramientas de ficheros que
 * salen de Termux siguen pidiendo permiso a traves del Supervisor.
 */
class TerminalIA(private val n: Nucleo) {
    companion object {
        val MODOS = listOf("construir", "plan")
        private val NO_ENTORNO = setOf("PWD", "OLDPWD", "SHLVL", "_", "NX_MARCA", "PS1", "PROMPT")
        private val SALTAR = setOf(".git", "node_modules", "__pycache__", ".venv", "venv", ".mypy_cache", ".pytest_cache", "dist", "build", ".gradle", ".idea", "target")
    }

    class Sesion(val id: String, @Volatile var carpeta: String, var modo: String) {
        val entorno = LinkedHashMap<String, String>()
        val quitadas = HashSet<String>()
        val historial = ArrayList<JSONObject>()
        var tareas = JSONArray()
        val creada = ahora(); @Volatile var usada = ahora()
        @Volatile var proceso: Process? = null
        @Volatile var cortada = false
        val candado = java.util.concurrent.Semaphore(1)
        fun publico() = jo("id" to id, "carpeta" to carpeta, "modo" to modo, "ocupada" to (proceso != null), "ordenes" to historial.size,
            "ultima" to (historial.lastOrNull() ?: JSONObject.NULL), "tareas" to tareas, "creada" to creada, "usada" to usada, "interprete" to false)
    }

    private val log = Log("terminal")
    private val t get() = n.termux
    val sesiones = ConcurrentHashMap<String, Sesion>()
    private val datos = File(n.plataforma.datos, "terminal").apply { mkdirs() }
    @Volatile private var base: Map<String, String>? = null

    fun cfg(k: String): Any? = n.config.obtener("terminal.$k")?.takeIf { it != JSONObject.NULL }
    fun activo() = n.config.bool("terminal.activo", true)
    private fun espera(e: Double?) = (e ?: (cfg("espera_s") as? Number)?.toDouble() ?: 120.0).coerceIn(1.0, 3600.0)
    private fun topeSalida() = (cfg("salida_max") as? Number)?.toInt() ?: 30000

    fun carpetaBase(): String {
        val c = cfg("carpeta")?.toString().orEmpty()
        if (c.isNotEmpty() && t.real(c).isDirectory) return t.vista(t.real(c))
        return t.vista(t.home.apply { mkdirs() })
    }

    // ------------------------------------------------------------ sesiones
    fun sesion(sid0: String? = null): Sesion {
        val sid = (sid0 ?: "").trim().take(64).ifEmpty { "principal" }
        synchronized(sesiones) {
            sesiones[sid]?.let { it.usada = ahora(); return it }
            val tope = (cfg("sesiones_max") as? Number)?.toInt() ?: 8
            if (sesiones.size >= tope) sesiones.values.filter { it.proceso == null && it.id != "principal" }.minByOrNull { it.usada }?.let { cerrarSesion(it.id) }
            val modo = cfg("modo")?.toString()?.takeIf { it in MODOS } ?: "construir"
            return Sesion(sid, carpetaBase(), modo).also { sesiones[sid] = it }
        }
    }

    fun cerrarSesion(sid: String): Boolean {
        val s = sesiones.remove(sid) ?: return false
        s.proceso?.let { try { it.destroyForcibly() } catch (_: Exception) {} }
        return true
    }

    fun modo(sid: String?, nuevo: String = ""): String {
        val s = sesion(sid)
        if (nuevo.isNotEmpty()) { require(nuevo in MODOS) { "modo debe ser uno de $MODOS" }; s.modo = nuevo }
        return s.modo
    }

    fun soloLectura(sid: String?): String = if (sesion(sid).modo == "plan")
        "La sesión está en modo plan: solo se puede leer y buscar. Explica el plan y pide pasar al modo construir para aplicarlo." else ""

    /** Ruta del agente o del usuario -> fichero real (relativas: desde la carpeta de la sesion). */
    fun ruta(sid: String?, ruta: String): File = t.real(ruta.ifEmpty { "." }, sesion(sid).carpeta)

    fun cambiarCarpeta(sid: String?, carpeta: String): String {
        val s = sesion(sid); val f = ruta(sid, carpeta)
        if (!f.isDirectory) throw NoSuchElementException("no existe la carpeta ${t.vista(f)}")
        s.carpeta = t.vista(f); return s.carpeta
    }

    // ------------------------------------------------------------ ordenes
    private fun comillas(v: String) = "'" + v.replace("'", "'\\''") + "'"

    private fun entornoBase(): Map<String, String> {
        base?.let { return it }
        val p = t.iniciar("env -0")
        val crudo = p.inputStream.readBytes().toString(Charsets.UTF_8)
        p.waitFor(20, TimeUnit.SECONDS)
        return leerEntorno(crudo).also { if (it.size >= 3) base = it }
    }

    private fun leerEntorno(crudo: String): Map<String, String> {
        val visto = LinkedHashMap<String, String>()
        for (par in crudo.split('\u0000')) {
            val k = par.trim('\r', '\n').substringBefore('=', ""); if (k.isEmpty()) continue
            if (!Regex("[A-Za-z_][A-Za-z0-9_]*").matches(k) || k in NO_ENTORNO || k.startsWith("__nx") || k.startsWith("BASH_FUNC")) continue
            visto[k] = par.trim('\r', '\n').substringAfter('=')
        }
        return visto
    }

    /** Ejecuta una orden en la sesion y espera a que acabe (o la corta al agotar la espera). */
    fun ejecutar(orden0: String, sid: String? = null, esperaS: Double? = null, alSalir: ((String) -> Unit)? = null): JSONObject {
        val orden = orden0.trim()
        require(orden.isNotEmpty()) { "Falta la orden" }
        val s = sesion(sid)
        if (!s.candado.tryAcquire(1500, TimeUnit.MILLISECONDS))
            return jo("error" to "La sesión está ocupada con otra orden. Espera, interrúmpela o usa otra sesión.", "codigo" to JSONObject.NULL, "carpeta" to s.carpeta)
        val t0 = ahora(); val esp = espera(esperaS)
        try {
            if (!t.real(s.carpeta).isDirectory) s.carpeta = carpetaBase()
            val marca = "__NX_" + UUID.randomUUID().toString().replace("-", "").take(16) + "__"
            val guion = StringBuilder()
            for (k in s.quitadas) guion.append("unset $k\n")
            for ((k, v) in s.entorno) guion.append("export $k=${comillas(v)}\n")
            guion.append("cd -- ${comillas(s.carpeta)} 2>/dev/null\n").append(orden)
                .append("\n__nx_c=$?\nprintf '\\n%s %s %s\\n' '$marca' \"\$__nx_c\" \"\$PWD\"\nenv -0 2>/dev/null || true\n")
            try { entornoBase() } catch (_: Exception) {}
            val p = try { t.iniciar(guion.toString(), s.carpeta) } catch (e: Exception) {
                return jo("error" to "No se pudo abrir la consola de Termux: ${e.message}", "codigo" to JSONObject.NULL, "carpeta" to s.carpeta)
            }
            s.proceso = p; s.cortada = false
            p.outputStream.close()
            avisar(jo("evento" to "inicio", "sesion" to s.id, "orden" to orden))
            val todo = StringBuilder(); var emitido = 0; var conMarca = false
            val lector = Thread {
                try {
                    val r = p.inputStream.bufferedReader(Charsets.UTF_8); val buf = CharArray(16384)
                    while (true) {
                        val k = r.read(buf); if (k < 0) break
                        var nuevo = ""
                        synchronized(todo) {
                            todo.append(buf, 0, k)
                            if (!conMarca) {
                                val pos = todo.indexOf("\n$marca ")
                                val hasta = if (pos >= 0) pos else maxOf(emitido, todo.length - marca.length - 3)
                                nuevo = todo.substring(emitido, hasta); emitido = hasta; conMarca = pos >= 0
                            }
                        }
                        if (nuevo.isNotEmpty()) {
                            try { alSalir?.invoke(nuevo) } catch (_: Exception) {}
                            avisar(jo("evento" to "salida", "sesion" to s.id, "texto" to nuevo.takeLast(4000)))
                        }
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
            val termino = p.waitFor((esp * 1000).toLong(), TimeUnit.MILLISECONDS)
            if (!termino) p.destroyForcibly()
            lector.join(if (termino) 1500 else 2500)
            val texto = synchronized(todo) { todo.toString() }
            var codigo: Any = if (termino) p.exitValue() else JSONObject.NULL
            var salida = texto
            Regex("\\r?\\n" + Regex.escape(marca) + " (-?\\d+) ?([^\\r\\n]*)\\r?\\n?").findAll(texto).lastOrNull()?.let { m ->
                salida = texto.substring(0, m.range.first); codigo = m.groupValues[1].toInt()
                val destino = m.groupValues[2].trim()
                if (destino.isNotEmpty() && t.real(destino).isDirectory) s.carpeta = t.vista(t.real(destino))
                recogerEntorno(s, texto.substring(m.range.last + 1))
            }
            salida = salida.replace("\r\n", "\n").trimEnd('\n')
            val tope = topeSalida(); val out = jo()
            if (salida.length > tope) {
                val f = File(datos, "salidas/${s.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(24)}-${t0.toLong()}.txt").apply { parentFile?.mkdirs() }
                f.writeText(salida)
                out.put("cortada", true).put("salida_completa", t.vista(f)).put("caracteres", salida.length)
                salida = salida.take(tope / 3) + "\n[... ${salida.length - tope} caracteres omitidos ...]\n" + salida.takeLast(tope - tope / 3)
            }
            val ms = ((ahora() - t0) * 1000).toLong()
            out.put("salida", salida).put("codigo", codigo).put("carpeta", s.carpeta).put("ms", ms).put("consola", "bash (Termux)")
            if (!termino) out.put("agotada", true).put("nota", "Se cortó a los ${esp.toLong()} s. Para algo largo usa un proceso de fondo.")
            else if (s.cortada) out.put("interrumpida", true)
            synchronized(s.historial) { s.historial.add(jo("ts" to t0, "orden" to orden.take(500), "codigo" to codigo, "ms" to ms)); while (s.historial.size > 200) s.historial.removeAt(0) }
            avisar(jo("evento" to "fin", "sesion" to s.id, "codigo" to codigo, "carpeta" to s.carpeta, "ms" to ms))
            return out
        } finally {
            s.proceso = null; s.usada = ahora(); s.candado.release()
        }
    }

    private fun recogerEntorno(s: Sesion, crudo: String) {
        if (crudo.isEmpty() || crudo.length > 400_000) return
        val visto = leerEntorno(crudo); if (visto.size < 3) return
        val b = base ?: return
        s.entorno.clear(); s.quitadas.clear()
        for ((k, v) in visto) if (b[k] != v) s.entorno[k] = v
        for (k in b.keys) if (k !in visto) s.quitadas.add(k)
    }

    fun interrumpir(sid: String?): Boolean {
        val s = sesion(sid); val p = s.proceso ?: return false
        s.cortada = true; p.destroyForcibly(); return true
    }

    private fun avisar(e: JSONObject) { try { n.difundir(e.put("type", "terminal")) } catch (_: Exception) {} }

    // ------------------------------------------------------------ procesos de fondo (los de Termux)
    private fun publicoProceso(p: Termux.Proceso) = jo("id" to p.id, "nombre" to p.nombre, "orden" to p.orden, "vivo" to p.p.isAlive,
        "codigo" to (if (p.p.isAlive) JSONObject.NULL else p.p.exitValue()), "segundos" to redondeo(ahora() - p.inicio, 1), "caracteres" to p.salida.length())

    fun lanzar(orden: String, sid: String?, nombre: String = ""): JSONObject {
        val s = sesion(sid)
        if (t.procesos.values.count { it.p.isAlive } >= 12) throw IllegalStateException("Hay demasiados procesos de fondo en marcha; para alguno antes de lanzar otro")
        val pre = s.entorno.entries.joinToString("") { "export ${it.key}=${comillas(it.value)}\n" }
        val r = t.lanzar(pre + orden, s.carpeta, nombre.ifEmpty { orden.take(40) })
        return publicoProceso(t.procesos[r.getString("id")]!!)
    }

    fun procesos(): JSONArray = JSONArray(t.procesos.values.sortedBy { it.inicio }.map { publicoProceso(it) })

    fun leerProceso(id: String, desde: Long = 0, esperaS: Double = 0.0): JSONObject {
        val p = t.procesos[id] ?: throw NoSuchElementException("no hay ningún proceso de fondo con id $id")
        val fin = ahora() + esperaS.coerceIn(0.0, 30.0)
        while (ahora() < fin && p.p.isAlive && p.salida.length() <= desde) Thread.sleep(100)
        val b = try { p.salida.readBytes() } catch (_: Exception) { ByteArray(0) }
        val ini = desde.toInt().coerceIn(0, b.size)
        var texto = String(b, ini, b.size - ini, Charsets.UTF_8); val cortada = texto.length > 20000
        if (cortada) texto = texto.takeLast(20000)
        return jo("id" to id, "salida" to texto, "desde" to b.size, "cortada" to cortada, "vivo" to p.p.isAlive,
            "codigo" to (if (p.p.isAlive) JSONObject.NULL else p.p.exitValue()), "segundos" to redondeo(ahora() - p.inicio, 1))
    }

    fun escribirProceso(id: String, texto: String): JSONObject {
        val p = t.procesos[id] ?: throw NoSuchElementException("no hay ningún proceso de fondo con id $id")
        if (!p.p.isAlive) throw IllegalStateException("El proceso ya terminó")
        p.p.outputStream.write(texto.toByteArray()); p.p.outputStream.flush()
        return jo("id" to id, "escrito" to texto.length)
    }

    fun pararProceso(id: String): JSONObject {
        val p = t.procesos[id] ?: throw NoSuchElementException("no hay ningún proceso de fondo con id $id")
        t.pararProceso(id); return publicoProceso(p)
    }

    // ------------------------------------------------------------ codigo
    fun codigo(lenguaje: String, codigo: String, sid: String?, esperaS: Double? = null): JSONObject {
        val leng = lenguaje.trim().lowercase().ifEmpty { "python" }
        val s = sesion(sid)
        if (leng in setOf("shell", "sh", "bash", "consola")) return ejecutar(codigo, sid, esperaS).put("lenguaje", "consola")
        if (leng == "html") {
            val f = File(n.plataforma.datos, "outputs/terminal-${ahora().toLong()}.html").apply { parentFile?.mkdirs(); writeText(codigo) }
            return jo("lenguaje" to "html", "fichero" to f.path, "nota" to "Guardado; ábrelo en el navegador")
        }
        val (ext, interp, paquete, nombre) = when (leng) {
            "python", "py", "python3" -> listOf("py", "python3", "python", "python")
            "javascript", "js", "node" -> listOf("js", "node", "nodejs", "javascript")
            else -> return jo("error" to "Lenguaje no admitido: $lenguaje. Usa python, consola, javascript o html")
        }
        val f = File(t.home, ".agente-ia/codigo/celda-${System.currentTimeMillis()}.$ext").apply { parentFile?.mkdirs(); writeText(codigo) }
        try {
            val r = ejecutar("command -v $interp >/dev/null 2>&1 || (DEBIAN_FRONTEND=noninteractive pkg install -y $paquete >/dev/null 2>&1); $interp ${comillas(t.rutaOrden(f))}", s.id, esperaS)
            if (r.opt("codigo") != 0 && r.has("codigo") && !r.isNull("codigo")) r.put("error", "terminó con código ${r.opt("codigo")}")
            return r.put("lenguaje", nombre)
        } finally { f.delete() }
    }

    // ------------------------------------------------------------ ficheros con deshacer
    private fun textoDe(f: File): String {
        val b = f.readBytes()
        if (b.take(8192).any { it == 0.toByte() }) throw IllegalArgumentException("${f.name} parece un fichero binario")
        val s = String(b, Charsets.UTF_8)
        return s.removePrefix("\uFEFF")
    }

    fun leer(ruta: String, sid: String?, desde0: Int = 1, lineas: Int = 400, numeradas: Boolean = true): JSONObject {
        val f = ruta(sid, ruta)
        if (f.isDirectory) return listar(ruta, sid)
        if (!f.isFile) throw NoSuchElementException("no existe ${t.vista(f)}")
        if (f.length() > 20L * 1024 * 1024) throw IllegalArgumentException("El fichero pasa de 20 MB; búscalo por partes con buscar o con una orden")
        val todas = textoDe(f).lines().let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        val desde = maxOf(1, desde0)
        val trozo = todas.drop(desde - 1).take(lineas.coerceIn(1, 3000))
        var cuerpo = trozo.mapIndexed { i, l -> if (numeradas) "${(desde + i).toString().padStart(5)}  $l" else l }.joinToString("\n")
        val cortada = cuerpo.length > 60000
        if (cortada) cuerpo = cuerpo.take(20000) + "\n[... ${cuerpo.length - 60000} caracteres omitidos ...]\n" + cuerpo.takeLast(40000)
        val out = jo("ruta" to t.vista(f), "desde" to desde, "hasta" to desde + trozo.size - 1, "total_lineas" to todas.size, "texto" to cuerpo)
        if (desde + trozo.size - 1 < todas.size) out.put("siguiente", desde + trozo.size)
        if (cortada) out.put("cortada", true)
        return out
    }

    private val dirCopias get() = File(datos, "copias").apply { mkdirs() }

    private fun indiceCopias(): JSONArray = try { JSONArray(File(dirCopias, "indice.json").readText()) } catch (_: Exception) { JSONArray() }

    @Synchronized private fun copia(f: File, sid: String) {
        val lista = indiceCopias()
        val e = jo("ruta" to f.path, "ts" to ahora(), "sesion" to sid, "existia" to f.isFile, "copia" to "")
        if (f.isFile && f.length() <= 30L * 1024 * 1024) {
            val nombre = "${System.currentTimeMillis()}-" + MessageDigest.getInstance("SHA-1").digest(f.path.toByteArray()).joinToString("") { "%02x".format(it) }.take(10)
            f.copyTo(File(dirCopias, nombre), true); e.put("copia", nombre)
        }
        lista.put(e)
        val todas = lista.objetos()
        for (v in todas.dropLast(200)) v.optString("copia").takeIf { it.isNotEmpty() }?.let { File(dirCopias, it).delete() }
        escribirAtomico(File(dirCopias, "indice.json"), JSONArray(todas.takeLast(200)).toString())
    }

    fun escribir(ruta: String, contenido: String, sid: String?): JSONObject {
        val s = sesion(sid); val f = ruta(sid, ruta); val existia = f.isFile
        copia(f, s.id)
        f.parentFile?.mkdirs()
        val crlf = existia && f.readBytes().take(4096).toByteArray().toString(Charsets.ISO_8859_1).contains("\r\n")
        f.writeText(if (crlf) contenido.replace("\r\n", "\n").replace("\n", "\r\n") else contenido)
        return jo("ruta" to t.vista(f), "creado" to !existia, "lineas" to contenido.count { it == '\n' } + 1, "bytes" to f.length())
    }

    fun editar(ruta: String, buscar: String, reemplazar: String, sid: String?, todas: Boolean = false): JSONObject {
        val s = sesion(sid); val f = ruta(sid, ruta)
        if (!f.isFile) throw NoSuchElementException("no existe ${t.vista(f)}")
        require(buscar != reemplazar) { "El texto nuevo es igual al que se busca" }
        val crudo = textoDe(f); val salto = if ("\r\n" in crudo.take(8192)) "\r\n" else "\n"
        val texto = crudo.replace("\r\n", "\n"); val b = buscar.replace("\r\n", "\n"); val r = reemplazar.replace("\r\n", "\n")
        val veces = if (b.isEmpty()) 0 else texto.split(b).size - 1
        if (veces == 0) throw IllegalArgumentException("No se encuentra el texto en ${f.name}." +
            (if (b.trim().isNotEmpty() && b.trim() in texto) " Revisa los espacios y saltos de línea del principio y del final." else "") + " Lee el fichero y copia el texto exacto.")
        if (veces > 1 && !todas) throw IllegalArgumentException("El texto aparece $veces veces en ${f.name}: añade más contexto para que sea único o usa todas=true")
        copia(f, s.id)
        val nuevo = if (todas) texto.replace(b, r) else texto.replaceFirst(b, r)
        val linea = texto.substring(0, texto.indexOf(b)).count { it == '\n' } + 1
        f.writeText(if (salto != "\n") nuevo.replace("\n", salto) else nuevo)
        return jo("ruta" to t.vista(f), "cambios" to (if (todas) veces else 1), "linea" to linea,
            "lineas_antes" to texto.count { it == '\n' } + 1, "lineas_despues" to nuevo.count { it == '\n' } + 1)
    }

    @Synchronized fun deshacer(sid: String?, ruta: String = ""): JSONObject {
        val lista = indiceCopias().objetos().toMutableList()
        val quiero = if (ruta.isNotEmpty()) ruta(sid, ruta).path else ""
        for (i in lista.indices.reversed()) {
            val e = lista[i]; if (quiero.isNotEmpty() && e.optString("ruta") != quiero) continue
            val f = File(e.optString("ruta")); val c = File(dirCopias, e.optString("copia"))
            val hecho = when {
                e.optString("copia").isNotEmpty() && c.isFile -> { c.copyTo(f, true); c.delete(); "restaurado" }
                !e.optBoolean("existia") -> { f.delete(); "borrado (no existía antes del cambio)" }
                else -> continue
            }
            lista.removeAt(i)
            escribirAtomico(File(dirCopias, "indice.json"), JSONArray(lista).toString())
            return jo("ruta" to t.vista(f), "hecho" to hecho, "quedan" to lista.size)
        }
        return jo("error" to "No hay cambios que deshacer" + if (quiero.isNotEmpty()) " en ${t.vista(File(quiero))}" else "")
    }

    private fun glob(p: String) = Regex("^" + p.replace(".", "\\.").replace("**/", "\u0001").replace("*", "[^/]*").replace("?", ".").replace("\u0001", "(.*/)?") + "$")

    fun listar(ruta: String = ".", sid: String?, patron: String = "", limite: Int = 400): JSONObject {
        val d = ruta(sid, ruta)
        if (!d.isDirectory) throw NoSuchElementException("no existe la carpeta ${t.vista(d)}")
        if (patron.isNotEmpty()) {
            val rx = glob(patron); val rx2 = glob(patron.replace("**/", "")); val fin = ahora() + 15
            val enc = ArrayList<Pair<Long, String>>()
            for (f in d.walkTopDown().onEnter { it == d || it.name !in SALTAR }) {
                if (!f.isFile) continue
                val rel = f.relativeTo(d).path
                if (rx.matches(rel) || rx.matches(f.name) || rx2.matches(rel)) enc.add(f.lastModified() to rel)
                if (ahora() > fin || enc.size > 20000) break
            }
            return jo("carpeta" to t.vista(d), "patron" to patron, "ficheros" to JSONArray(enc.sortedByDescending { it.first }.take(limite).map { it.second }), "total" to enc.size)
        }
        val filas = (d.listFiles() ?: emptyArray()).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })).map {
            jo("nombre" to it.name, "carpeta" to it.isDirectory, "bytes" to (if (it.isDirectory) 0 else it.length()), "modificado" to it.lastModified() / 1000.0)
        }
        return jo("carpeta" to t.vista(d), "padre" to t.vista(d.parentFile ?: d), "entradas" to JSONArray(filas.take(limite)), "total" to filas.size)
    }

    fun arbol(ruta: String = ".", sid: String?, profundidad: Int = 3, tope: Int = 400): JSONObject {
        val d = ruta(sid, ruta)
        if (!d.isDirectory) throw NoSuchElementException("no existe la carpeta ${t.vista(d)}")
        val lineas = ArrayList<String>()
        fun bajar(p: File, nivel: Int) {
            for (e in (p.listFiles() ?: emptyArray()).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))) {
                if (lineas.size >= tope) { lineas.add("  ".repeat(nivel) + "…"); return }
                if (e.isDirectory) {
                    if (e.name in SALTAR) { lineas.add("  ".repeat(nivel) + e.name + "/ (omitida)"); continue }
                    lineas.add("  ".repeat(nivel) + e.name + "/"); if (nivel + 1 < profundidad) bajar(e, nivel + 1)
                } else lineas.add("  ".repeat(nivel) + e.name)
            }
        }
        bajar(d, 0)
        return jo("carpeta" to t.vista(d), "arbol" to lineas.joinToString("\n"), "entradas" to lineas.size)
    }

    fun buscar(patron: String, ruta: String = ".", sid: String?, ficheros: String = "", limite: Int = 120, contexto: Int = 0): JSONObject {
        val base = ruta(sid, ruta)
        val rx = try { Regex(patron, RegexOption.IGNORE_CASE) } catch (_: Exception) { Regex(Regex.escape(patron), RegexOption.IGNORE_CASE) }
        if (!base.exists()) throw NoSuchElementException("no existe ${t.vista(base)}")
        val g = ficheros.takeIf { it.isNotEmpty() }?.let { glob(it) }
        val aciertos = JSONArray(); var vistos = 0; var corte = false; val fin = ahora() + 25
        val lista = if (base.isFile) sequenceOf(base) else base.walkTopDown().onEnter { it == base || it.name !in SALTAR }.filter { it.isFile }
        for (f in lista) {
            if (ahora() > fin || aciertos.length() >= limite) { corte = true; break }
            val rel = if (base.isFile) f.name else f.relativeTo(base).path
            if (g != null && !(g.matches(rel) || g.matches(f.name))) continue
            if (f.length() > 3L * 1024 * 1024) continue
            val ls = try { textoDe(f).lines() } catch (_: Exception) { continue }
            vistos++
            for ((i, l) in ls.withIndex()) if (rx.containsMatchIn(l)) {
                val a = jo("fichero" to rel, "linea" to i + 1, "texto" to l.trim().take(300))
                if (contexto > 0) a.put("contexto", ls.subList(maxOf(0, i - contexto), minOf(ls.size, i + contexto + 1)).joinToString("\n").take(1200))
                aciertos.put(a); if (aciertos.length() >= limite) break
            }
        }
        return jo("patron" to patron, "carpeta" to t.vista(base), "aciertos" to aciertos, "ficheros_leidos" to vistos).also { if (corte) it.put("cortada", true) }
    }

    // ------------------------------------------------------------ tareas, ordenes y contexto del agente
    fun tareas(sid: String?, lista: JSONArray? = null): JSONArray {
        val s = sesion(sid)
        if (lista != null) {
            val limpias = JSONArray()
            for (i in 0 until minOf(40, lista.length())) {
                val x = lista.opt(i); val o = x as? JSONObject ?: jo("texto" to x.toString())
                val texto = o.optString("texto").ifEmpty { o.optString("tarea") }.take(300); if (texto.isEmpty()) continue
                val estado = o.optString("estado", "pendiente").takeIf { it in setOf("pendiente", "en_curso", "hecha") } ?: "pendiente"
                limpias.put(jo("texto" to texto, "estado" to estado))
            }
            s.tareas = limpias
            avisar(jo("evento" to "tareas", "sesion" to s.id, "tareas" to limpias))
        }
        return s.tareas
    }

    private fun carpetasProyecto(carpeta: String): List<File> = generateSequence(t.real(carpeta)) { it.parentFile }.take(5).toList()

    fun instrucciones(carpeta: String): Pair<String, String> {
        for (d in carpetasProyecto(carpeta)) for (nombre in listOf("AGENTS.md", "agents.md")) {
            val f = File(d, nombre)
            if (f.isFile) return try { t.vista(f) to textoDe(f).take(6000) } catch (_: Exception) { "" to "" }
        }
        return "" to ""
    }

    fun habilidades(carpeta: String): JSONArray {
        val out = JSONArray(); val vistas = HashSet<String>()
        val raices = carpetasProyecto(carpeta).map { File(it, ".agents/skills") } + File(datos, "habilidades")
        for (r in raices) {
            if (!r.isDirectory) continue
            for (f in (r.listFiles() ?: emptyArray()).sortedBy { it.name }.map { File(it, "SKILL.md") }.filter { it.isFile }) {
                val texto = try { textoDe(f).take(3000) } catch (_: Exception) { continue }
                val nombre = (Regex("(?m)^name:\\s*(.+)$").find(texto)?.groupValues?.get(1) ?: f.parentFile!!.name).trim().trim('"', '\'')
                if (!vistas.add(nombre)) continue
                out.put(jo("nombre" to nombre, "descripcion" to (Regex("(?m)^description:\\s*(.+)$").find(texto)?.groupValues?.get(1)?.trim()?.trim('"', '\'') ?: "").take(300),
                    "fichero" to t.vista(f)))
            }
        }
        return JSONArray(out.objetos().take(40))
    }

    fun ordenes(carpeta: String? = null): Map<String, JSONObject> {
        val out = LinkedHashMap<String, JSONObject>()
        val raices = listOf(File(datos, "ordenes")) + (carpeta?.let { carpetasProyecto(it).reversed().map { d -> File(d, ".agents/commands") } } ?: emptyList())
        for (r in raices) {
            if (!r.isDirectory) continue
            for (f in (r.listFiles() ?: emptyArray()).filter { it.isFile && it.name.endsWith(".md") }.sortedBy { it.name }) {
                val texto = try { textoDe(f) } catch (_: Exception) { continue }
                val cuerpo = texto.replace(Regex("(?s)\\A---\\n.*?\\n---\\n"), "").trim()
                val desc = Regex("(?m)^description:\\s*(.+)$").find(texto)?.groupValues?.get(1)?.trim() ?: cuerpo.lineSequence().firstOrNull()?.take(120).orEmpty()
                val nombre = f.nameWithoutExtension.lowercase()
                out[nombre] = jo("nombre" to nombre, "texto" to cuerpo, "fichero" to t.vista(f), "descripcion" to desc)
            }
        }
        return out
    }

    fun expandir(texto: String, sid: String?): String {
        val m = Regex("\\s*/([\\w-]+)\\s*(.*)", RegexOption.DOT_MATCHES_ALL).matchEntire(texto) ?: return texto
        val o = ordenes(sesion(sid).carpeta)[m.groupValues[1].lowercase()] ?: return texto
        val args = m.groupValues[2].trim(); val cuerpo = o.getString("texto")
        return if ("\$ARGUMENTOS" in cuerpo || "\$ARGUMENTS" in cuerpo) cuerpo.replace("\$ARGUMENTOS", args).replace("\$ARGUMENTS", args)
        else cuerpo + if (args.isNotEmpty()) "\n\n$args" else ""
    }

    fun contexto(sid: String?): String {
        val s = sesion(sid)
        val partes = arrayListOf("Terminal: Termux dentro de Android (bash, pkg/apt), carpeta de trabajo ${s.carpeta}, modo ${s.modo}. " +
            "Dentro de Termux puedes trabajar libremente; fuera de Termux cada acción pide permiso al usuario.")
        if (s.modo == "plan") partes.add("Estás en modo plan: lee y busca lo que haga falta y propón un plan por pasos; no ejecutes órdenes ni cambies ficheros hasta que el usuario pase al modo construir.")
        val (f, texto) = instrucciones(s.carpeta)
        if (texto.isNotEmpty()) partes.add("Instrucciones del proyecto ($f), que debes seguir:\n$texto")
        val hab = habilidades(s.carpeta).objetos()
        if (hab.isNotEmpty()) partes.add("Habilidades disponibles (lee su fichero con terminal_leer cuando venga al caso):\n" + hab.take(20).joinToString("\n") { "- ${it.optString("nombre")}: ${it.optString("descripcion")} [${it.optString("fichero")}]" })
        val ts = s.tareas.objetos()
        if (ts.isNotEmpty()) partes.add("Lista de tareas de esta sesión:\n" + ts.joinToString("\n") { (mapOf("pendiente" to "[ ]", "en_curso" to "[~]", "hecha" to "[x]")[it.optString("estado")] ?: "[ ]") + " " + it.optString("texto") })
        return partes.joinToString("\n\n")
    }

    fun estado(): JSONObject = jo("activo" to activo(), "consola" to "bash", "ejecutable" to "Termux${if (t.instalado()) "" else " (se instala al usarlo)"}",
        "carpeta_base" to carpetaBase(), "sesiones" to JSONArray(sesiones.values.map { it.publico() }), "procesos" to procesos(), "modos" to JSONArray(MODOS),
        "node" to File(t.usr, "bin/node").exists(), "espera_s" to (cfg("espera_s") ?: 120), "con_ficha" to cfg("ficha")?.toString().orEmpty().isNotEmpty(),
        "termux" to t.estado())

    // ------------------------------------------------------------ API
    private fun acceso(p: Peticion) {
        if (!activo()) falla(403, "El Terminal IA está apagado en Ajustes")
        val ficha = cfg("ficha")?.toString().orEmpty()
        val dada = (p.cabeceras["authorization"] ?: "").removePrefix("Bearer ").trim()
        if (ficha.isNotEmpty() && dada.isNotEmpty() && MessageDigest.isEqual(ficha.toByteArray(), dada.toByteArray())) return
        if (!p.admin) falla(403, "Requiere modo administrador")
    }

    fun registrar(s: ServidorHttp) {
        fun ruta(metodo: String, r: String, f: (Peticion) -> Any?) {
            val g: (Peticion) -> Any? = { p -> acceso(p); try { f(p) } catch (e: NoSuchElementException) { falla(404, e.message ?: "no encontrado") } catch (e: IllegalStateException) { falla(409, e.message ?: "") } }
            when (metodo) { "GET" -> s.get(r, g); "POST" -> s.post(r, g); "PUT" -> s.put(r, g); else -> s.delete(r, g) }
        }
        ruta("GET", "/api/terminal") { p ->
            val e = estado(); val sid = p.q("sesion")
            if (sid.isNotEmpty()) {
                val se = sesion(sid)
                e.put("sesion", se.publico()).put("ordenes", JSONArray(ordenes(se.carpeta).values.map { jo("nombre" to it.opt("nombre"), "descripcion" to it.opt("descripcion")) }))
                    .put("habilidades", habilidades(se.carpeta)).put("instrucciones", instrucciones(se.carpeta).first)
            }
            e
        }
        ruta("POST", "/api/terminal/ejecutar") { p ->
            val b = p.json(); val orden = b.optString("orden"); val sid = b.optString("sesion", "principal")
            val esp = if (b.has("espera_s") && !b.isNull("espera_s")) b.optDouble("espera_s") else null
            when {
                b.optBoolean("fondo") -> jo("proceso" to lanzar(orden, sid))
                !b.optBoolean("flujo") -> ejecutar(orden, sid, esp)
                else -> Respuesta(tipo = "application/x-ndjson", flujo = { f ->
                    val r = ejecutar(orden, sid, esp) { x -> f.linea(jo("t" to "salida", "texto" to x)) }
                    r.remove("salida"); f.linea(r.put("t", "fin"))
                })
            }
        }
        ruta("POST", "/api/terminal/interrumpir") { p -> jo("interrumpida" to interrumpir(p.json().optString("sesion", "principal"))) }
        ruta("POST", "/api/terminal/codigo") { p ->
            val b = p.json()
            codigo(b.optString("lenguaje", "python"), b.optString("codigo"), b.optString("sesion", "principal"), if (b.has("espera_s") && !b.isNull("espera_s")) b.optDouble("espera_s") else null)
        }
        ruta("POST", "/api/terminal/sesion") { p ->
            val b = p.json(); var sid = b.optString("sesion", "principal")
            if (sid.isEmpty() || sid == "nueva") sid = n.memoria.nuevaSesion("Terminal IA")
            val se = sesion(sid)
            b.optString("modo").takeIf { it.isNotEmpty() }?.let { modo(sid, it) }
            b.optString("carpeta").takeIf { it.isNotEmpty() }?.let { cambiarCarpeta(sid, it) }
            b.optJSONArray("tareas")?.let { tareas(sid, it) }
            se.publico()
        }
        ruta("DELETE", "/api/terminal/sesion/{sesion}") { p -> jo("cerrada" to cerrarSesion(p.p("sesion"))) }
        ruta("GET", "/api/terminal/ficheros") { p ->
            val sid = p.q("sesion", "principal")
            if (p.q("arbol") == "true") arbol(p.q("ruta", "."), sid) else listar(p.q("ruta", "."), sid, p.q("patron"))
        }
        ruta("GET", "/api/terminal/fichero") { p -> leer(p.q("ruta"), p.q("sesion", "principal"), p.qEnt("desde", 1), p.qEnt("lineas", 3000), false) }
        ruta("PUT", "/api/terminal/fichero") { p -> val b = p.json(); escribir(b.getString("ruta"), b.getString("contenido"), b.optString("sesion", "principal")) }
        ruta("POST", "/api/terminal/editar") { p ->
            val b = p.json(); editar(b.getString("ruta"), b.getString("buscar"), b.getString("reemplazar"), b.optString("sesion", "principal"), b.optBoolean("todas"))
        }
        ruta("POST", "/api/terminal/deshacer") { p -> val b = p.json(); deshacer(b.optString("sesion", "principal"), b.optString("ruta")) }
        ruta("GET", "/api/terminal/buscar") { p -> buscar(p.q("patron"), p.q("ruta", "."), p.q("sesion", "principal"), p.q("ficheros"), p.qEnt("limite", 120), p.qEnt("contexto", 0)) }
        ruta("GET", "/api/terminal/procesos") { _ -> jo("procesos" to procesos()) }
        ruta("GET", "/api/terminal/procesos/{pid}") { p -> leerProceso(p.p("pid"), p.q("desde", "0").toLongOrNull() ?: 0, p.q("espera_s", "0").toDoubleOrNull() ?: 0.0) }
        ruta("POST", "/api/terminal/procesos/{pid}/entrada") { p -> escribirProceso(p.p("pid"), p.json().optString("texto")) }
        ruta("DELETE", "/api/terminal/procesos/{pid}") { p -> pararProceso(p.p("pid")) }
        ruta("POST", "/api/terminal/expandir") { p -> val b = p.json(); jo("texto" to expandir(b.optString("texto"), b.optString("sesion", "principal"))) }
        s.post("/api/terminal/ficha") { p ->
            if (!p.admin) falla(403, "Requiere modo administrador")
            val nueva = if (p.json().optBoolean("quitar")) "" else Base64Url.aleatorio(24)
            n.config.poner("terminal.ficha", nueva)
            jo("ficha" to nueva, "nota" to if (nueva.isEmpty()) "" else "Guárdala: no se vuelve a mostrar. Se envía en la cabecera «Authorization: Bearer <ficha>» a las rutas /api/terminal/...")
        }
    }
}

object Base64Url {
    fun aleatorio(bytes: Int): String {
        val b = ByteArray(bytes); java.security.SecureRandom().nextBytes(b)
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }
}
