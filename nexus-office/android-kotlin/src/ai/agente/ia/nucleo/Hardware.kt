package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/*
 * CPU, GPU y NPU del movil y como acelerar el modelo con ellos (nexus/hardware/android_accel.py) y autoajuste
 * continuo (nexus/android_tune.py): nucleos rapidos, hilos medidos con las respuestas reales, temperatura y bateria,
 * contexto segun la RAM libre y consejo de modelo mayor o menor. Orden de aceleradores: NPU -> GPU -> CPU; lo que
 * falla se apunta (android_accel.json) y no se vuelve a probar hasta otra version de la app o de Android.
 */

class Hardware(private val n: Nucleo) {
    private val log = Log("hardware")
    private val p get() = n.plataforma
    private val cache = File(p.datos, "android_accel.json")
    private val ajusteF = File(p.datos, "android_tune.json")
    @Volatile private var deteccion: JSONObject? = null
    val historial = JSONArray()
    private var ajuste: JSONObject = leerTexto(ajusteF)?.let { try { JSONObject(it) } catch (_: Exception) { null } } ?: JSONObject()

    companion object {
        const val GPU_EXE = "libllama-server-gpu.so"
        val LITTLE = setOf("0xd01", "0xd03", "0xd04", "0xd05", "0xd46", "0xd80")
        val MODELOS_MOVIL = listOf("qwen3.5-0.8b", "qwen3.5-2b", "qwen3.5-4b")
        val SNAPDRAGON = mapOf("sm8850" to "Snapdragon 8 Elite Gen 5", "sm8750" to "Snapdragon 8 Elite", "sm8650" to "Snapdragon 8 Gen 3",
            "sm8635" to "Snapdragon 8s Gen 3", "sm8550" to "Snapdragon 8 Gen 2", "sm8475" to "Snapdragon 8+ Gen 1",
            "sm8450" to "Snapdragon 8 Gen 1", "sm8350" to "Snapdragon 888", "sm8250" to "Snapdragon 865", "sm8150" to "Snapdragon 855",
            "sm7675" to "Snapdragon 7+ Gen 3", "sm7550" to "Snapdragon 7 Gen 3", "sm7475" to "Snapdragon 7+ Gen 2",
            "sm7450" to "Snapdragon 7 Gen 1", "sm6450" to "Snapdragon 6 Gen 1", "pineapple" to "Snapdragon 8 Gen 3",
            "kalama" to "Snapdragon 8 Gen 2", "taro" to "Snapdragon 8 Gen 1", "sun" to "Snapdragon 8 Elite",
            "lahaina" to "Snapdragon 888", "kona" to "Snapdragon 865")
        val TENSOR = mapOf("gs101" to "Google Tensor", "gs201" to "Google Tensor G2", "zuma" to "Google Tensor G3",
            "zumapro" to "Google Tensor G4", "laguna" to "Google Tensor G5")
        private val DEV = Regex("^\\s+([\\w.:\\-]+): (.*?) \\((\\d+) MiB, (\\d+) MiB free\\)\\s*$")

        fun esNpu(dev: String?) = Regex("^HTP\\d").containsMatchIn(dev ?: "")

        fun dispositivos(salida: String): List<JSONObject> = salida.lines().mapNotNull { l ->
            val m = DEV.find(l) ?: return@mapNotNull null
            val nombre = m.groupValues[1]
            val backend = when {
                "opencl" in nombre.lowercase() -> "opencl"; nombre.lowercase().startsWith("vulkan") -> "vulkan"
                esNpu(nombre) -> "hexagon"; else -> nombre.lowercase()
            }
            jo("dev" to nombre, "backend" to backend, "name" to m.groupValues[2].trim(), "mem_mb" to m.groupValues[3].toInt(), "free_mb" to m.groupValues[4].toInt())
        }

        /** NPU Hexagon si esta; si no, Adreno por OpenCL o el resto por Vulkan (Vulkan en Adreno va peor que la CPU). */
        fun elegir(devs: List<JSONObject>, npu: Boolean = true, gpu: Boolean = true): JSONObject? {
            if (npu) devs.firstOrNull { it.optString("backend") == "hexagon" }?.let { return it }
            val g = if (gpu) devs.filter { it.optString("backend") != "hexagon" } else return null
            if (g.isEmpty()) return null
            val adreno = g.filter { "adreno" in it.optString("name").lowercase() }
            if (adreno.isNotEmpty()) return adreno.firstOrNull { it.optString("backend") == "opencl" }
            return g.firstOrNull { it.optString("backend") == "vulkan" }
        }

        fun ejecutar(cmd: List<String>, env: Map<String, String> = emptyMap(), segundos: Long = 20): String = try {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            pb.environment().putAll(env)
            val pr = pb.start()
            val out = StringBuilder()
            val lector = Thread { try { out.append(pr.inputStream.bufferedReader().readText()) } catch (_: Exception) {} }
            lector.start()
            if (!pr.waitFor(segundos, TimeUnit.SECONDS)) pr.destroyForcibly()
            lector.join(2000)
            out.toString()
        } catch (_: Exception) { "" }
    }

    // ------------------------------------------------------------ CPU
    fun nucleos(): JSONObject {
        val total = Runtime.getRuntime().availableProcessors()
        val partes = (leerTexto(File("/proc/cpuinfo")) ?: "").lines()
            .filter { it.lowercase().startsWith("cpu part") }.map { it.substringAfter(":").trim().lowercase() }
        if (partes.size >= 2) {
            val rapidos = partes.count { it !in LITTLE }
            if (rapidos > 0) return jo("total" to partes.size, "fast" to rapidos, "source" to "cpuinfo")
        }
        val freqs = (0 until 16).mapNotNull { leerTexto(File("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq"))?.trim()?.toLongOrNull() }
        if (freqs.size >= 2) {
            val bajo = freqs.min()
            val r = freqs.count { it > bajo }
            return jo("total" to freqs.size, "fast" to if (r >= 2) r else minOf(freqs.size, 4), "source" to "cpufreq")
        }
        return jo("total" to total, "fast" to minOf(total, 4), "source" to "none")
    }

    fun caracteristicasCpu(): Set<String> = (leerTexto(File("/proc/cpuinfo")) ?: "").lines()
        .filter { it.lowercase().startsWith("features") }.flatMap { it.substringAfter(":").trim().split(Regex("\\s+")) }.toSet()

    fun nombreCpu(): String = (leerTexto(File("/proc/cpuinfo")) ?: "").lines()
        .firstOrNull { it.startsWith("model name") || it.startsWith("Hardware") }?.substringAfter(":")?.trim()
        ?: System.getProperty("os.arch") ?: "CPU"

    fun ramGb(): Double {
        val mem = leerTexto(File("/proc/meminfo")) ?: return 4.0
        val kb = Regex("MemTotal:\\s+(\\d+)").find(mem)?.groupValues?.get(1)?.toDoubleOrNull() ?: return 4.0
        return redondeo(kb / 1024 / 1024)
    }

    fun ramLibreMb(): Int {
        val mem = leerTexto(File("/proc/meminfo")) ?: return 2048
        return ((Regex("MemAvailable:\\s+(\\d+)").find(mem)?.groupValues?.get(1)?.toLongOrNull() ?: 2_000_000L) / 1024).toInt()
    }

    // ------------------------------------------------------------ SoC, GPU y NPU
    private fun soc(): JSONObject {
        val pr = p.propiedades(); val info = p.infoDispositivo()
        val fab = info.optString("soc_manufacturer").ifEmpty { pr["ro.soc.manufacturer"] ?: "" }.trim()
        val modelo = info.optString("soc_model").ifEmpty { pr["ro.soc.model"] ?: "" }.trim()
        val plataforma = (pr["ro.board.platform"] ?: info.optString("board")).trim()
        val hw = (pr["ro.hardware"] ?: info.optString("hardware")).trim()
        val k = listOf(fab, modelo, plataforma, hw).joinToString(" ").lowercase()
        val familia = when {
            Regex("qti|qualcomm|qcom|\\bsm\\d{4}|\\bsdm\\d|\\bmsm\\d|snapdragon|pineapple|kalama|taro|lahaina|kona|\\bsun\\b").containsMatchIn(k) -> "qualcomm"
            Regex("google|tensor|gs101|gs201|zuma|laguna").containsMatchIn(k) -> "google"
            Regex("mediatek|\\bmt\\d{4}|dimensity|helio").containsMatchIn(k) -> "mediatek"
            Regex("samsung|exynos|s5e\\d|universal\\d").containsMatchIn(k) -> "samsung"
            Regex("unisoc|spreadtrum|\\bums\\d|\\bt\\d{3}\\b").containsMatchIn(k) -> "unisoc"
            else -> ""
        }
        var comercial = ""
        for (c in listOf(modelo.lowercase(), plataforma.lowercase())) if (comercial.isEmpty()) comercial = SNAPDRAGON[c] ?: TENSOR[c] ?: ""
        var etiqueta = listOf(if (fab.lowercase() !in setOf("qti", "")) fab else if (familia == "qualcomm") "Qualcomm" else "",
            modelo.ifEmpty { plataforma }).filter { it.isNotEmpty() }.joinToString(" ")
        if (comercial.isNotEmpty() && comercial !in etiqueta) etiqueta = if (etiqueta.isNotEmpty()) "$etiqueta ($comercial)" else comercial
        return jo("family" to familia, "manufacturer" to fab, "model" to modelo, "platform" to plataforma, "hardware" to hw,
            "name" to etiqueta.ifEmpty { hw.ifEmpty { plataforma.ifEmpty { nombreCpu() } } })
    }

    private fun libFabricante(nombres: List<String>): String {
        for (d in listOf("/vendor/lib64", "/system/vendor/lib64", "/system/lib64")) for (x in nombres) if (File(d, x).exists()) return "$d/$x"
        return ""
    }

    private fun npu(s: JSONObject): JSONObject? {
        fun r(v: String, nombre: String, pista: String, libs: List<String>): JSONObject {
            val f = libFabricante(libs)
            return jo("vendor" to v, "name" to nombre, "runtime_hint" to pista, "source" to if (f.isNotEmpty()) "vendor-lib" else "soc", "lib" to f)
        }
        return when (s.optString("family")) {
            "qualcomm" -> r("qualcomm", "Qualcomm Hexagon NPU · ${s.optString("name")}", "QNN / Hexagon SDK", listOf("libQnnHtp.so", "libcdsprpc.so", "libSNPE.so"))
            "mediatek" -> r("mediatek", "MediaTek APU (NeuroPilot)", "NeuroPilot", listOf("libneuron_adapter.so", "libapu_mdw.so"))
            "google" -> r("google", "${TENSOR[s.optString("platform").lowercase()] ?: "Google Tensor"} TPU", "Edge TPU / NNAPI", listOf("libedgetpu_util.so", "libdarwinn_client.so"))
            "samsung" -> r("samsung", "Samsung Exynos NPU", "Exynos AI Studio (ENN)", listOf("libeden_nn_on_system.so", "libenn_user_driver.so"))
            else -> null
        }
    }

    /** Entorno del llama-server con GPU: sus .so, las del sistema (Vulkan) y las del fabricante (OpenCL, FastRPC). */
    fun entornoGpu(conNpu: Boolean = true): Map<String, String> {
        val libs = p.bibliotecasNativas
        val rutas = listOf(libs) + listOf("/system/lib64", "/vendor/lib64", "/system/vendor/lib64").filter { File(it).isDirectory }
        val env = HashMap<String, String>()
        env["LD_LIBRARY_PATH"] = rutas.joinToString(":")
        env["ADSP_LIBRARY_PATH"] = (listOf(libs) + listOf("/vendor/dsp/cdsp", "/vendor/lib/rfsa/adsp", "/system/lib/rfsa/adsp", "/dsp")).joinToString(";")
        if (!conNpu) env["GGML_HEXAGON_DEVICES"] = "0"
        return env
    }

    private fun sondaGpu(): JSONObject {
        val exe = File(p.bibliotecasNativas, GPU_EXE)
        if (p.bibliotecasNativas.isEmpty() || !exe.isFile) return jo("binary" to false, "devices" to JSONArray(), "error" to "la APK no trae llama-server con GPU")
        var out = ejecutar(listOf(exe.path, "--list-devices"), entornoGpu(), 45)
        var devs = dispositivos(out)
        val res = jo("binary" to true)
        if (devs.isEmpty() && File(p.bibliotecasNativas, "libggml-hexagon.so").isFile) {
            val out2 = ejecutar(listOf(exe.path, "--list-devices"), entornoGpu(false), 45)
            if (dispositivos(out2).isNotEmpty()) {
                devs = dispositivos(out2)
                res.put("npu_error", out.lines().takeLast(3).joinToString(" | ").takeLast(300).ifEmpty { "la sonda con la NPU no respondio" })
                out = out2
            }
        }
        res.put("devices", JSONArray(devs))
        if (devs.isEmpty()) {
            res.put("error", "ningun backend GPU (Vulkan/OpenCL) encontro una GPU utilizable")
            out.lines().filter { it.isNotBlank() && "linker" !in it }.takeLast(4).joinToString(" | ").takeIf { it.isNotEmpty() }?.let { res.put("log", it.takeLast(400)) }
        }
        return res
    }

    private fun leerCache(): JSONObject = leerTexto(cache)?.let { try { JSONObject(it) } catch (_: Exception) { null } } ?: JSONObject()

    /** {"soc", "npu", "gpu": {..., "use"}}: use es el dispositivo de llama.cpp elegido (null = CPU). */
    @Synchronized
    fun detectar(usarCache: Boolean = true): JSONObject {
        if (usarCache) deteccion?.let { return it }
        val pr = p.propiedades()
        val exe = File(p.bibliotecasNativas, GPU_EXE)
        val clave = "$VERSION-$EDICION|${pr["ro.build.fingerprint"] ?: ""}|${if (exe.isFile) exe.length() else 0}"
        var c = if (usarCache) leerCache() else JSONObject()
        val sonda: JSONObject
        if (c.optString("key") == clave && c.has("gpu")) sonda = c.getJSONObject("gpu").optJSONObject("probe") ?: JSONObject()
        else { sonda = if (p.esAndroid) sondaGpu() else jo("binary" to false, "devices" to JSONArray()); c = jo("key" to clave) }
        val s = soc()
        val devs = sonda.optJSONArray("devices")?.objetos() ?: emptyList()
        val roto = c.optString("gpu_broken")
        val npuRota = c.optString("npu_broken").ifEmpty { sonda.optString("npu_error") }
        val uso = elegir(devs, npu = npuRota.isEmpty(), gpu = roto.isEmpty())
        val gpus = devs.filter { it.optString("backend") != "hexagon" }
        val gpuDev = elegir(gpus)
        val egl = p.infoDispositivo().optString("gl_renderer").trim()
        val nombre = (gpuDev ?: gpus.firstOrNull())?.optString("name")?.ifEmpty { null } ?: egl
        val gpu = jo("name" to nombre, "vendor" to fabricanteGpu(nombre), "egl" to egl, "gl_vendor" to p.infoDispositivo().optString("gl_vendor"),
            "vulkan" to p.infoDispositivo().optString("vulkan_version").ifEmpty { pr["ro.hardware.vulkan"] ?: "" },
            "devices" to JSONArray(devs), "use" to uso, "broken" to roto, "npu_broken" to npuRota, "probe" to sonda,
            "binary" to sonda.optBoolean("binary"))
        if (gpus.isNotEmpty() && gpuDev == null && roto.isEmpty() && gpus.any { "adreno" in it.optString("name").lowercase() })
            gpu.put("note", "Adreno sin OpenCL: su Vulkan es mas lento que la CPU en llama.cpp")
        val np = npu(s)
        val htp = devs.firstOrNull { it.optString("backend") == "hexagon" }
        if (np != null && htp != null) { np.put("usable", npuRota.isEmpty()); np.put("device", htp.optString("dev")); np.put("runtime_hint", "llama.cpp Hexagon"); np.put("broken", npuRota) }
        val res = jo("soc" to s, "npu" to np, "gpu" to gpu)
        c.put("key", clave); c.put("gpu", gpu); c.put("soc", s); c.put("npu", np)
        try { escribirAtomico(cache, c.toString(1)) } catch (_: Exception) {}
        deteccion = res
        return res
    }

    private fun fabricanteGpu(nombre: String): String {
        val l = nombre.lowercase()
        for ((k, v) in listOf("adreno" to "qualcomm", "qualcomm" to "qualcomm", "mali" to "arm", "immortalis" to "arm",
                "xclipse" to "samsung", "powervr" to "imagination", "maleoon" to "huawei", "nvidia" to "nvidia", "intel" to "intel"))
            if (k in l) return v
        return "unknown"
    }

    /** La NPU o la GPU fallo con llama-server: se apunta y se pasa a la siguiente (NPU -> GPU -> CPU). */
    @Synchronized
    fun marcarRoto(motivo: String, dispositivo: String) {
        val c = leerCache()
        c.put(if (esNpu(dispositivo)) "npu_broken" else "gpu_broken", motivo.take(300).ifEmpty { "fallo al arrancar" })
        try { escribirAtomico(cache, c.toString(1)) } catch (_: Exception) {}
        deteccion = null
        log.aviso("$motivo: no se vuelve a usar ${if (esNpu(dispositivo)) "la NPU" else "la GPU"} hasta otra version")
    }

    @Synchronized
    fun olvidarCaidas() {
        val c = leerCache(); c.remove("npu_broken"); c.remove("gpu_broken")
        try { escribirAtomico(cache, c.toString(1)) } catch (_: Exception) {}
        deteccion = null
    }

    // ------------------------------------------------------------ eleccion del acelerador y perfil de llama.cpp
    /** Dispositivo de llama.cpp segun la eleccion del usuario (hardware.accel) y el autoajuste. "" = CPU. */
    fun dispositivoElegido(): String {
        val d = detectar()
        val uso = d.optJSONObject("gpu")?.optJSONObject("use")
        val pedido = n.config.texto("hardware.accel", "auto")
        val devs = d.optJSONObject("gpu")?.optJSONArray("devices")?.objetos() ?: emptyList()
        return when (pedido) {
            "cpu" -> ""
            "npu" -> devs.firstOrNull { it.optString("backend") == "hexagon" }?.optString("dev") ?: ""
            "gpu" -> elegir(devs, npu = false)?.optString("dev") ?: ""
            else -> if (ajuste.optString("choice") == "cpu") "" else uso?.optString("dev") ?: ""
        }
    }

    fun estadoMovil(): JSONObject = p.bateria()

    /** Hilos: nucleos rapidos, el mejor medido y recortes por temperatura o bateria. */
    fun hilos(): Pair<Int, String> {
        val lay = nucleos()
        val rapidos = maxOf(1, lay.optInt("fast", 4))
        var h = ajuste.optJSONObject("threads_best")?.optInt(claveAjuste(), 0)?.takeIf { it > 0 } ?: rapidos
        val st = estadoMovil()
        val termico = st.optInt("thermal", 0)
        val bat = st.optInt("battery", 100)
        var motivo = ""
        if (termico >= 3) { h = maxOf(1, (h + 1) / 2); motivo = "movil caliente (estado termico $termico)" }
        else if (st.optBoolean("power_save") || (bat <= 15 && !st.optBoolean("charging"))) {
            h = maxOf(1, (h + 1) / 2); motivo = if (st.optBoolean("power_save")) "ahorro de energia" else "bateria al $bat%"
        } else if (termico == 2) { h = maxOf(1, h - 1); motivo = "movil templado" }
        return h to motivo
    }

    private fun claveAjuste() = "${n.modelos.activo("llm")?.optString("id") ?: ""}|${dispositivoElegido().ifEmpty { "cpu" }}"

    /** Perfil de llama.cpp (n_ctx, hilos, lote, capas y dispositivo) que usa el motor al arrancar. */
    fun perfilLlm(): JSONObject {
        val dev = dispositivoElegido()
        val (h, _) = hilos()
        var ctx = ajuste.optInt("n_ctx", 4096)
        val libre = ramLibreMb()
        if (libre < 1200) ctx = minOf(ctx, 2048) else if (libre > 4000 && ajuste.optInt("estables", 0) > 5) ctx = minOf(8192, maxOf(ctx, 6144))
        return jo("n_ctx" to ctx, "n_threads" to h, "n_batch" to 256, "gpu_layers" to if (dev.isNotEmpty()) -1 else 0, "device" to dev,
            "max_model_b" to (if (ramGb() >= 10) 4 else if (ramGb() >= 6) 2 else 0.8), "quant" to "Q4_K_M",
            "recommended_model_b" to (if (ramGb() >= 10) 4 else if (ramGb() >= 6) 2 else 0.8), "max_ctx" to 8192,
            "llamacpp_wheel" to "llama-server (${if (dev.isNotEmpty()) dev else "cpu"})", "flash_attn" to false)
    }

    /** Tras cada respuesta del modelo local: mide tokens/s para elegir hilos y acelerador (entre respuestas). */
    @Synchronized
    fun anotarRespuesta(tokens: Int, segundos: Double, ttft: Double) {
        if (tokens < 16 || segundos - ttft <= 0.05) return
        val tps = tokens / (segundos - ttft)
        val k = claveAjuste()
        val pruebas = ajuste.optJSONObject("trials") ?: JSONObject().also { ajuste.put("trials", it) }
        val (h, _) = hilos()
        val arr = pruebas.optJSONArray("$k|$h") ?: JSONArray().also { pruebas.put("$k|$h", it) }
        arr.put(redondeo(tps, 1))
        while (arr.length() > 12) arr.remove(0)
        // candidatos de hilos: rapidos-1, rapidos y rapidos+2 (hasta 8); se prueba cada uno 3 veces y se elige la mejor mediana
        val lay = nucleos(); val f = maxOf(1, lay.optInt("fast")); val t = maxOf(1, lay.optInt("total"))
        val cands = sortedSetOf(if (f > 2) maxOf(2, f - 1) else f, f, minOf(t, f + 2, 8)).toList()
        val sinMedir = cands.firstOrNull { (pruebas.optJSONArray("$k|$it")?.length() ?: 0) < 3 }
        val mejores = ajuste.optJSONObject("threads_best") ?: JSONObject().also { ajuste.put("threads_best", it) }
        val elegido = sinMedir ?: cands.maxByOrNull { c -> mediana(pruebas.optJSONArray("$k|$c")) }!!
        if (mejores.optInt(k) != elegido) {
            mejores.put(k, elegido)
            anotarLog("hilos $elegido (${if (sinMedir != null) "midiendo" else "el mas rapido"}, ${redondeo(tps, 1)} tokens/s)")
        }
        ajuste.put("best_tps", maxOf(ajuste.optDouble("best_tps", 0.0), tps))
        ajuste.put("estables", ajuste.optInt("estables", 0) + 1)
        try { escribirAtomico(ajusteF, ajuste.toString(1)) } catch (_: Exception) {}
    }

    private fun mediana(a: JSONArray?): Double {
        val l = (0 until (a?.length() ?: 0)).map { a!!.getDouble(it) }.sorted()
        return if (l.isEmpty()) 0.0 else l[l.size / 2]
    }

    /** Modelo propuesto: uno menor si va lento (< 4 tokens/s), uno mayor si va sobrado (> 14) y hay RAM. */
    fun consejoModelo(): JSONObject? {
        val actual = n.modelos.activo("llm")?.optString("id") ?: return null
        val i = MODELOS_MOVIL.indexOf(actual)
        val tps = ajuste.optDouble("best_tps", 0.0)
        if (i < 0 || tps <= 0) return null
        val cat = n.modelos.recomendados().associateBy { it.optString("id") }
        val (dest, por) = when {
            tps < 4 && i > 0 -> MODELOS_MOVIL[i - 1] to "va a ${redondeo(tps, 1)} tokens/s: uno mas pequeno respondera mas rapido"
            tps > 14 && i + 1 < MODELOS_MOVIL.size && ramGb() >= (cat[MODELOS_MOVIL[i + 1]]?.optDouble("min_ram_gb", 99.0) ?: 99.0) ->
                MODELOS_MOVIL[i + 1] to "va a ${redondeo(tps, 1)} tokens/s y hay RAM: uno mayor dara mejores respuestas"
            else -> return null
        }
        val r = cat[dest] ?: jo("id" to dest)
        return jo("from" to actual, "id" to dest, "name" to r.optString("name", dest), "size_mb" to r.optInt("size_mb"),
            "installed" to r.optBoolean("installed"), "reason" to por)
    }

    /** Modelo para empezar segun la RAM del movil. */
    fun modeloInicial(): String = when {
        ramGb() < 5.5 -> "qwen3.5-0.8b"
        ramGb() < 10 -> "qwen3.5-2b"
        else -> "qwen3.5-4b"
    }

    /** Vuelve a medir los hilos desde cero (tras cambiar de ajustes de rendimiento del movil, por ejemplo). */
    fun reiniciarAjuste() {
        ajuste.remove("trials"); ajuste.remove("threads_best"); ajuste.put("estables", 0)
        anotarLog("medicion de hilos reiniciada")
        try { escribirAtomico(ajusteF, ajuste.toString(1)) } catch (_: Exception) {}
    }

    /** Entrada del registro de ajustes con los dos formatos: t/msg (dialogo Android) y ts/reasons (vista SISTEMA). */
    private fun anotarLog(msg: String) {
        historial.put(jo("t" to ahora(), "msg" to msg, "ts" to ahora(), "reasons" to listOf(msg)))
        while (historial.length() > 50) historial.remove(0)
    }

    /** Pruebas de hilos de la clave actual: {"hilos": [tok/s...]} como thread_trials de la edicion Python. */
    private fun pruebasHilos(): JSONObject {
        val res = JSONObject(); val k = claveAjuste() + "|"
        val pr = ajuste.optJSONObject("trials") ?: return res
        for (c in pr.keys()) if (c.startsWith(k)) res.put(c.removePrefix(k), pr.getJSONArray(c))
        return res
    }

    fun estadoAjuste(): JSONObject = jo("layout" to nucleos(), "threads" to hilos().first, "throttle" to hilos().second,
        "device_state" to estadoMovil(), "profile" to perfilLlm(), "advice" to consejoModelo(), "state" to ajuste, "log" to historial,
        "thread_trials" to pruebasHilos(), "overrides" to JSONObject())

    // ------------------------------------------------------------ respuestas de la API
    fun perfilPublico(): JSONObject {
        val d = detectar()
        val dev = dispositivoElegido()
        val acel = if (esNpu(dev)) "npu" else if (dev.isNotEmpty()) "gpu" else "cpu"
        val np = d.optJSONObject("npu")
        return jo("id" to "android-$acel", "tier" to if (ramGb() >= 10) "alto" else if (ramGb() >= 6) "medio" else "bajo",
            "accelerator" to acel, "device_name" to d.optJSONObject("soc")?.optString("name"), "ram_gb" to ramGb(), "vram_gb" to 0.0,
            "llm" to perfilLlm(), "npu" to jo("present" to (np != null), "name" to (np?.optString("name") ?: ""),
                "vendor" to (np?.optString("vendor") ?: ""), "runtime" to (np?.optString("runtime_hint") ?: ""),
                "ready" to (np?.optBoolean("usable") == true), "offload" to if (np?.optBoolean("usable") == true) listOf("llm") else emptyList<String>(),
                "hint" to ""),
            // imagen, voz y embeddings llegan en la fase 2: se describen para que la vista SISTEMA no falle
            "image" to jo("device" to "fase 2", "resolution" to 0, "neural" to false),
            "stt" to jo("model" to "-", "compute_type" to "-", "device" to "fase 2"),
            "embeddings" to jo("device" to "hash local (fase 2: neural)"))
    }

    fun infoHardware(): JSONObject {
        val d = detectar()
        val g = d.optJSONObject("gpu")
        val gpus = if (!g?.optString("name").isNullOrEmpty()) listOf(jo("name" to g!!.optString("name"), "vendor" to g.optString("vendor"), "vram_gb" to 0)) else emptyList()
        val np = d.optJSONObject("npu")
        return jo("os" to if (p.esAndroid) "Android" else System.getProperty("os.name"), "os_version" to (p.propiedades()["ro.build.version.release"] ?: System.getProperty("os.version")),
            "arch" to System.getProperty("os.arch"), "cpu_name" to d.optJSONObject("soc")?.optString("name"),
            "cores_physical" to nucleos().optInt("total"), "cores_logical" to Runtime.getRuntime().availableProcessors(),
            "cpu_flags" to caracteristicasCpu().filter { it in setOf("asimddp", "i8mm", "sve", "sve2", "bf16", "fphp", "asimdhp", "sme") },
            "ram_gb" to ramGb(), "disk_free_gb" to redondeo(p.datos.usableSpace / 1e9, 1), "gpus" to gpus,
            "npus" to if (np != null) listOf(np) else emptyList<JSONObject>(), "runtimes" to jo("llama_cpp" to n.motor.disponible()),
            "android" to d, "cores_rapidos" to nucleos().optInt("fast"))
    }
}
