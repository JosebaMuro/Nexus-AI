package ai.agente.ia.nucleo

import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

/*
 * Motor local: llama-server (llama.cpp) como proceso aparte, lanzado directamente desde las bibliotecas nativas de
 * la APK (Android solo deja ejecutar desde ahi). Sin Python de por medio: la app lo arranca y le habla por la API
 * OpenAI en 127.0.0.1. Variantes:
 *   libllama-server-gpu.so   libc de Android, backends NPU Hexagon, OpenCL (Adreno) y Vulkan, CPU por variantes de ARM
 *   libllama-server-i8mm.so / -dotprod.so / libllama-server.so   CPU estaticos (musl), el mas rapido que admita la CPU
 * Si la NPU o la GPU no arrancan, se apunta y se sigue con la siguiente (NPU -> GPU -> CPU) sin cortar la conversacion.
 */
class MotorLlama(private val n: Nucleo) {
    private val log = Log("llamaserver")
    private var proc: Process? = null
    private var clave: String? = null
    var puerto = 0
        private set
    var efectivo = jo()
        private set
    private val logF get() = File(n.plataforma.datos, "logs/llama-server.log")

    /** El ejecutable para el dispositivo pedido: el de GPU si hay dispositivo y existe; si no, el de CPU mas rapido. */
    fun ejecutable(dispositivo: String): Pair<File, Boolean>? {
        val dir = n.plataforma.bibliotecasNativas
        System.getenv("NEXUS_LLAMA_SERVER")?.let { return File(it) to false }   // pruebas en el PC
        if (dir.isEmpty()) return null
        val gpu = File(dir, Hardware.GPU_EXE)
        if (dispositivo.isNotEmpty() && gpu.isFile) return gpu to true
        val f = n.hardware.caracteristicasCpu()
        val nombres = (if ("i8mm" in f && "asimddp" in f) listOf("libllama-server-i8mm.so") else emptyList()) +
            (if ("asimddp" in f) listOf("libllama-server-dotprod.so") else emptyList()) + "libllama-server.so"
        nombres.map { File(dir, it) }.firstOrNull { it.isFile }?.let { return it to false }
        return if (gpu.isFile) gpu to true else null
    }

    fun disponible(): Boolean = ejecutable("") != null && n.modelos.activo("llm")?.let { n.modelos.rutaLocal(it) } != null

    fun vivo(): Boolean = proc?.isAlive == true

    @Synchronized
    fun parar() {
        proc?.let { p ->
            p.destroy()
            try { if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly() } catch (_: Exception) {}
        }
        proc = null; clave = null
    }

    /** Arranca (o reutiliza) llama-server con el modelo activo y el perfil actual; devuelve su cliente. */
    fun asegurar(): ClienteOpenAI {
        repeat(3) {
            val perfil = n.hardware.perfilLlm()
            val dev = perfil.optString("device")
            try {
                return arrancar(perfil)
            } catch (e: FalloAcelerador) {
                n.hardware.marcarRoto(e.message ?: "fallo", dev)
            }
        }
        return arrancar(n.hardware.perfilLlm().put("device", "").put("gpu_layers", 0))
    }

    fun caidaDurante() {
        val dev = n.hardware.perfilLlm().optString("device")
        if (dev.isNotEmpty()) n.hardware.marcarRoto("llama-server con ${if (Hardware.esNpu(dev)) "NPU" else "GPU"} ($dev) se detuvo durante una respuesta", dev)
        clave = null
    }

    private class FalloAcelerador(m: String) : RuntimeException(m)

    @Synchronized
    private fun arrancar(perfil: org.json.JSONObject): ClienteOpenAI {
        val entrada = n.modelos.activo("llm") ?: throw RuntimeException("No hay modelo GGUF activo. Descarga uno en Modelos.")
        val ruta = n.modelos.rutaLocal(entrada) ?: throw RuntimeException("El modelo activo no está descargado. Descárgalo en Modelos.")
        var dev = perfil.optString("device")
        val (exe, esGpu) = ejecutable(dev) ?: throw RuntimeException("La APK no trae llama-server")
        if (!esGpu) dev = ""
        val ngl = if (dev.isNotEmpty()) 999 else 0
        val mmproj = n.modelos.rutaMmproj(entrada)
        val k = listOf(exe.path, ruta.path, mmproj?.path, perfil.optInt("n_ctx"), perfil.optInt("n_threads"), ngl, dev).joinToString("|")
        if (proc?.isAlive == true && clave == k) return ClienteOpenAI("http://127.0.0.1:$puerto/v1", timeoutS = n.config.ent("llm.request_timeout", 180))
        parar()
        puerto = ServerSocket(0).use { it.localPort }
        val ram = n.hardware.ramGb()
        val cmd = mutableListOf(exe.path, "-m", ruta.path, "--host", "127.0.0.1", "--port", "$puerto",
            "-c", "${perfil.optInt("n_ctx", 4096)}", "-b", "256", "-ub", "256", "-ngl", "$ngl", "--jinja", "--no-webui",
            "--cache-ram", "${maxOf(256, minOf(8192, (ram * 1024 * 0.05).toInt()))}",
            "-t", "${perfil.optInt("n_threads", 4)}", "-np", "1")
        if (dev.isNotEmpty()) cmd += listOf("--device", dev)
        if (mmproj != null) cmd += listOf("--mmproj", mmproj.path) else cmd += listOf("--cache-reuse", "256")
        logF.parentFile?.mkdirs()
        val desde = if (logF.exists()) logF.length() else 0L
        log.info("Arrancando llama-server [${if (dev.isEmpty()) "cpu" else dev}]: ${cmd.drop(1).joinToString(" ")}")
        val pb = ProcessBuilder(cmd).directory(exe.parentFile).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logF))
        if (esGpu) pb.environment().putAll(n.hardware.entornoGpu(Hardware.esNpu(dev)))
        pb.environment().remove("LD_PRELOAD")
        var p = pb.start()
        proc = p
        val t0 = System.currentTimeMillis()
        var visto = desde; var crecio = t0
        while (true) {
            val ahoraMs = System.currentTimeMillis()
            val tam = logF.length()
            if (tam != visto) { visto = tam; crecio = ahoraMs }
            if (ahoraMs - t0 > 900_000 || (ahoraMs - t0 > 300_000 && ahoraMs - crecio > 30_000)) break
            if (!p.isAlive) {
                val cola = colaLog(desde)
                val viejo = listOf("--cache-ram", "--no-webui").firstOrNull { it in cmd && it in cola }
                if (viejo != null) {   // version antigua sin esa opcion: se quita y se vuelve a arrancar
                    val i = cmd.indexOf(viejo); repeat(if (viejo == "--cache-ram") 2 else 1) { cmd.removeAt(i) }
                    p = pb.command(cmd).start(); proc = p; continue
                }
                proc = null
                if (dev.isNotEmpty()) throw FalloAcelerador("llama-server con ${if (Hardware.esNpu(dev)) "NPU" else "GPU"} ($dev) termino al arrancar: ${cola.takeLast(300)}")
                throw RuntimeException("llama-server termino al arrancar: ${cola.takeLast(600)}")
            }
            if (salud()) {
                clave = k
                efectivo = efectivoDesdeLog(colaLog(desde, 200_000), dev, ngl)
                log.info("llama-server listo en ${(System.currentTimeMillis() - t0) / 1000.0} s (${efectivo.optString("device")})")
                return ClienteOpenAI("http://127.0.0.1:$puerto/v1", timeoutS = n.config.ent("llm.request_timeout", 180))
            }
            Thread.sleep(500)
        }
        parar()
        if (dev.isNotEmpty()) throw FalloAcelerador("llama-server con $dev no respondio a tiempo")
        throw RuntimeException("llama-server no respondio a tiempo")
    }

    private fun salud(): Boolean = try {
        val c = URL("http://127.0.0.1:$puerto/health").openConnection() as HttpURLConnection
        c.connectTimeout = 1000; c.readTimeout = 1000
        c.responseCode == 200
    } catch (_: Exception) { false }

    private fun colaLog(desde: Long, max: Int = 4000): String = try {
        val b = logF.readBytes()
        val ini = desde.toInt().coerceIn(0, b.size)
        String(b, ini, b.size - ini).takeLast(max)
    } catch (_: Exception) { "" }

    /** Donde ha quedado el modelo de verdad, segun el registro de llama-server. */
    private fun efectivoDesdeLog(log: String, dev: String, ngl: Int): org.json.JSONObject {
        val capas = Regex("offloaded (\\d+)/(\\d+) layers to GPU").find(log)
        val pedido = if (Hardware.esNpu(dev)) "NPU" else if (ngl > 0) "GPU" else "CPU"
        val disp = when {
            capas != null && capas.groupValues[1] != "0" -> if (Hardware.esNpu(dev)) "NPU ($dev)" else "GPU ($dev)"
            else -> "CPU"
        }
        return jo("requested" to pedido, "device" to disp, "layers" to (capas?.value ?: ""), "ok" to (pedido == "CPU" || disp.startsWith(pedido)), "at" to ahora())
    }
}
