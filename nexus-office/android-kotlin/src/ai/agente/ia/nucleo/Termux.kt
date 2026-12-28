package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/*
 * Termux dentro de la APK: el PC de los agentes y su sandbox.
 *
 * La APK lleva el bootstrap oficial de Termux (aarch64: bash, coreutils, apt/pkg, curl...) y proot. Android no
 * deja ejecutar programas desde los datos de la app (W^X, targetSdk 29+), asi que todo se lanza a traves de proot,
 * que si esta entre las bibliotecas nativas: su cargador mapea los binarios de Termux en memoria. proot ademas
 * presenta la carpeta de la app como /data/data/com.termux/files, la ruta para la que estan compilados los paquetes
 * de Termux, de modo que `pkg install python nodejs git clang...` funciona con los repositorios oficiales.
 *
 * Norma de Joseba: dentro de Termux los agentes pueden todo (internet, paquetes, ficheros, servidores) sin pedir
 * permiso; cualquier accion fuera de Termux (ficheros del movil, otras carpetas de la app) pide aprobacion.
 *
 * En el PC (pruebas) no hay proot: se usa /bin/sh sobre la misma carpeta para probar las herramientas.
 */
class Termux(private val n: Nucleo) {
    private val log = Log("termux")
    val base: File = File(n.plataforma.datos.parentFile ?: n.plataforma.datos, "termux")
    val usr = File(base, "usr")
    val home = File(base, "home")
    private val tmp = File(base, "usr/tmp")
    @Volatile var estadoInstalacion = "sin instalar"
        private set
    @Volatile var progreso = 0
        private set
    val procesos = ConcurrentHashMap<String, Proceso>()
    private val enPc = !n.plataforma.esAndroid

    companion object {
        const val GUEST = "/data/data/com.termux/files"
        const val PREFIX = "$GUEST/usr"
        const val HOME = "$GUEST/home"
    }

    class Proceso(val id: String, val orden: String, val nombre: String, val p: Process, val salida: File, val inicio: Double)

    // ------------------------------------------------------------ instalacion del bootstrap
    fun instalado(): Boolean = if (enPc) true else File(usr, "bin/bash").exists() && File(usr, ".instalado").exists()

    fun disponible(): Boolean = enPc || (File(n.plataforma.bibliotecasNativas, "libproot.so").isFile &&
        (instalado() || n.plataforma.recurso("termux/bootstrap-aarch64.zip.info") != null))

    @Synchronized
    fun asegurar() {
        home.mkdirs()
        if (instalado()) return
        if (enPc) return
        val zip = n.abrirRecurso("termux/bootstrap-aarch64.zip") ?: throw RuntimeException("La APK no trae el bootstrap de Termux")
        estadoInstalacion = "instalando"
        log.info("Instalando Termux (bootstrap) en ${base.path}")
        val staging = File(base, "usr-staging")
        staging.deleteRecursively(); staging.mkdirs()
        var enlaces = ""
        var n = 0
        ZipInputStream(zip).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name == "SYMLINKS.txt") { enlaces = z.readBytes().toString(Charsets.UTF_8); continue }
                val f = File(staging, e.name)
                if (!f.canonicalPath.startsWith(staging.canonicalPath)) continue
                if (e.isDirectory) { f.mkdirs(); continue }
                f.parentFile?.mkdirs()
                f.outputStream().use { z.copyTo(it) }
                if (++n % 200 == 0) progreso = minOf(90, n / 40)
            }
        }
        // SYMLINKS.txt: "destino←enlace" por linea (rutas relativas a usr)
        for (l in enlaces.lines()) {
            val partes = l.split("←")
            if (partes.size != 2) continue
            val enlace = File(staging, partes[1].removePrefix("./"))
            enlace.parentFile?.mkdirs()
            // los destinos absolutos de Termux (/data/data/com.termux/files/...) pasan a la carpeta real: asi el
            // enlace funciona dentro de proot y fuera (las herramientas de ficheros no lo toman por «fuera de Termux»)
            val destino = if (partes[0].startsWith(GUEST)) base.path + partes[0].removePrefix(GUEST) else partes[0]
            try { java.nio.file.Files.createSymbolicLink(enlace.toPath(), java.nio.file.Paths.get(destino)) } catch (_: Exception) {}
        }
        for (d in listOf("bin", "libexec", "lib/apt/apt-helper", "lib/apt/methods")) File(staging, d).walkTopDown().forEach {
            if (it.isFile) it.setExecutable(true, false)
        }
        File(staging, "tmp").mkdirs()
        if (usr.exists()) usr.deleteRecursively()
        if (!staging.renameTo(usr)) throw RuntimeException("no se pudo colocar el bootstrap de Termux")
        File(usr, ".instalado").writeText("$VERSION\n")
        progreso = 100
        estadoInstalacion = "instalado"
        log.info("Termux instalado ($n ficheros)")
    }

    // ------------------------------------------------------------ rutas: dentro o fuera del sandbox
    /** Ruta que ve el agente (de Termux) -> fichero real. Relativas: desde el home de Termux. */
    fun real(ruta: String, carpeta: String = ""): File {
        val r = ruta.trim().ifEmpty { "." }
        val f = when {
            r.startsWith(GUEST) -> File(base, r.removePrefix(GUEST))
            r == "~" || r.startsWith("~/") -> File(home, r.removePrefix("~").trimStart('/'))
            r.startsWith("/") -> File(r)
            carpeta.isNotEmpty() -> File(real(carpeta), r)
            else -> File(home, r)
        }
        return f.canonicalFile
    }

    /** Ruta del fichero real tal como la ve Termux (para mostrarla al agente). */
    fun vista(f: File): String {
        val c = f.canonicalPath
        val b = base.canonicalPath
        return if (c == b || c.startsWith("$b/")) GUEST + c.removePrefix(b) else c
    }

    /** Ruta de un fichero para usarla en una orden de Termux (en el PC de pruebas, la real). */
    fun rutaOrden(f: File): String = if (enPc) f.path else vista(f)

    fun dentro(f: File): Boolean {
        val c = f.canonicalPath; val b = base.canonicalPath
        return c == b || c.startsWith("$b/")
    }

    // ------------------------------------------------------------ ejecutar
    private fun entorno(): List<String> = listOf("HOME=${if (enPc) home.path else HOME}", "PREFIX=${if (enPc) usr.path else PREFIX}",
        "PATH=${if (enPc) "/usr/local/bin:/usr/bin:/bin" else "$PREFIX/bin"}", "TMPDIR=${if (enPc) System.getProperty("java.io.tmpdir") else "$PREFIX/tmp"}",
        "LANG=C.UTF-8", "TERM=xterm-256color", "COLORTERM=truecolor", "SHELL=${if (enPc) "/bin/sh" else "$PREFIX/bin/bash"}",
        "ANDROID_DATA=/data", "ANDROID_ROOT=/system", "TERMUX_VERSION=0.118.3", "TERMUX_APP__PACKAGE_NAME=com.termux")
    // sin LD_PRELOAD de termux-exec: dentro de proot las rutas de los #! ya existen (/bin y /usr apuntan a usr)

    /** Orden completa para lanzar un comando de bash dentro de Termux (con proot en el movil). */
    fun comando(orden: String, carpeta: String = ""): List<String> {
        val dirGuest = if (carpeta.isEmpty()) (if (enPc) home.path else HOME) else (if (enPc) real(carpeta).path else vista(real(carpeta)))
        if (enPc) return listOf("/usr/bin/env", "-i") + entorno() + listOf("/bin/sh", "-c", "cd \"$dirGuest\" 2>/dev/null; $orden")
        val libs = n.plataforma.bibliotecasNativas
        // -b base:GUEST: los paquetes de Termux estan compilados para /data/data/com.termux/files
        // -b usr/bin:/bin y usr:/usr: los scripts con #!/bin/sh o #!/usr/bin/env funcionan como en un Linux normal
        return listOf("$libs/libproot.so", "--kill-on-exit", "--link2symlink", "-b", "${base.path}:$GUEST",
            "-b", "${usr.path}/bin:/bin", "-b", "${usr.path}:/usr", "-b", "/proc", "-b", "/dev", "-b", "/system", "-w", dirGuest,
            "$PREFIX/bin/env", "-i") + entorno() + listOf("$PREFIX/bin/bash", "-lc", orden)
    }

    private fun proceso(orden: String, carpeta: String): ProcessBuilder {
        asegurar()
        val pb = ProcessBuilder(comando(orden, carpeta)).redirectErrorStream(true)
        if (!enPc) {
            val env = pb.environment()
            env.clear()
            env["PROOT_LOADER"] = "${n.plataforma.bibliotecasNativas}/libproot-loader.so"
            env["PROOT_TMP_DIR"] = tmp.apply { mkdirs() }.path
            env["LD_LIBRARY_PATH"] = n.plataforma.bibliotecasNativas   // libtalloc.so y libandroid-shmem.so de proot
            env["HOME"] = home.path
        }
        pb.directory(home.apply { mkdirs() })
        return pb
    }

    /** Lanza una orden de bash en Termux y devuelve el proceso (salida y errores juntos) para leerlo a medida. */
    fun iniciar(orden: String, carpeta: String = ""): Process = proceso(orden, carpeta).start()

    /** Igual, pero con los errores aparte (descartados): para protocolos por stdout como los servidores MCP. */
    fun iniciarSeparado(orden: String, carpeta: String = ""): Process =
        proceso(orden, carpeta).redirectErrorStream(false).redirectError(File("/dev/null")).start()   // Redirect.DISCARD no existe en la API de Android

    /** Ejecuta y espera (como mucho espera_s). Devuelve salida (recortada), codigo y si se corto. */
    fun ejecutar(orden: String, carpeta: String = "", esperaS: Double = 120.0, maxSalida: Int = 12000): JSONObject {
        val t0 = System.currentTimeMillis()
        val p = proceso(orden, carpeta).start()
        p.outputStream.close()
        val salida = StringBuilder()
        val lector = Thread {
            try {
                val buf = CharArray(4096)
                val r = p.inputStream.bufferedReader()
                while (true) { val k = r.read(buf); if (k < 0) break; synchronized(salida) { salida.append(buf, 0, k) } }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }
        val termino = p.waitFor((esperaS * 1000).toLong(), TimeUnit.MILLISECONDS)
        if (!termino) p.destroyForcibly()
        lector.join(2000)
        var s = synchronized(salida) { salida.toString() }
        if (s.length > maxSalida) s = s.take(maxSalida / 3) + "\n...[${s.length - maxSalida} caracteres omitidos]...\n" + s.takeLast(maxSalida * 2 / 3)
        return jo("salida" to s, "codigo" to if (termino) p.exitValue() else -1, "cortada" to !termino,
            "segundos" to redondeo((System.currentTimeMillis() - t0) / 1000.0, 1),
            "carpeta" to (if (carpeta.isEmpty()) (if (enPc) home.path else HOME) else vista(real(carpeta))))
    }

    fun lanzar(orden: String, carpeta: String = "", nombre: String = ""): JSONObject {
        val id = UUID.randomUUID().toString().take(6)
        val salida = File(base, "procesos/$id.log").apply { parentFile?.mkdirs() }
        val p = proceso(orden, carpeta).redirectOutput(ProcessBuilder.Redirect.appendTo(salida)).start()
        procesos[id] = Proceso(id, orden, nombre.ifEmpty { orden.take(40) }, p, salida, ahora())
        log.info("Proceso de fondo $id: $orden")
        return jo("id" to id, "nombre" to procesos[id]!!.nombre, "en_marcha" to true)
    }

    fun listaProcesos(): JSONArray = JSONArray(procesos.values.sortedBy { it.inicio }.map {
        jo("id" to it.id, "nombre" to it.nombre, "orden" to it.orden, "en_marcha" to it.p.isAlive,
            "codigo" to if (it.p.isAlive) null else it.p.exitValue(), "inicio" to it.inicio, "bytes" to it.salida.length())
    })

    fun leerProceso(id: String, desde: Long = 0): JSONObject {
        val pr = procesos[id] ?: falla(404, "proceso desconocido: $id")
        val b = try { pr.salida.readBytes() } catch (_: Exception) { ByteArray(0) }
        val ini = desde.toInt().coerceIn(0, b.size)
        var t = String(b, ini, b.size - ini)
        if (t.length > 12000) t = "...\n" + t.takeLast(12000)
        return jo("id" to id, "salida" to t, "hasta" to b.size, "en_marcha" to pr.p.isAlive, "codigo" to if (pr.p.isAlive) null else pr.p.exitValue())
    }

    fun escribirProceso(id: String, texto: String): JSONObject {
        val pr = procesos[id] ?: falla(404, "proceso desconocido: $id")
        pr.p.outputStream.write((texto + if (texto.endsWith("\n")) "" else "\n").toByteArray()); pr.p.outputStream.flush()
        return jo("ok" to true)
    }

    fun pararProceso(id: String): JSONObject {
        val pr = procesos[id] ?: falla(404, "proceso desconocido: $id")
        pr.p.destroy()
        if (!pr.p.waitFor(3, TimeUnit.SECONDS)) pr.p.destroyForcibly()
        return jo("id" to id, "parado" to true)
    }

    fun pararTodo() = procesos.values.forEach { try { it.p.destroyForcibly() } catch (_: Exception) {} }

    fun estado(): JSONObject = jo("disponible" to disponible(), "instalado" to instalado(), "estado" to if (instalado()) "instalado" else estadoInstalacion,
        "progreso" to progreso, "raiz" to GUEST, "home" to HOME, "carpeta_real" to base.path, "procesos" to listaProcesos(),
        "proot" to File(n.plataforma.bibliotecasNativas, "libproot.so").isFile,
        "norma" to "Termux es el PC y el sandbox de los agentes: dentro pueden todo; fuera de Termux cada acción pide permiso.")
}
