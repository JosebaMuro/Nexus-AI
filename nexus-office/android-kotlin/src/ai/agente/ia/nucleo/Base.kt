package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Piezas comunes del nucleo de Agente IA en Kotlin: JSON, registro, plataforma y base de datos.
 * El nucleo no depende de Android: la app le da una Plataforma (SQLite de Android, GPS, EGL...) y las pruebas
 * le dan otra para el PC (SQLite por JDBC). Asi se prueba entero en la JVM con la interfaz web real.
 */

const val VERSION = "4.9.0"
const val EDICION = "kotlin"

// ------------------------------------------------------------------ JSON
fun jo(vararg pares: Pair<String, Any?>): JSONObject {
    val o = JSONObject()
    for ((k, v) in pares) o.put(k, aJson(v))
    return o
}

fun ja(vararg items: Any?): JSONArray = JSONArray().also { a -> items.forEach { a.put(aJson(it)) } }

/** Convierte mapas, listas, arrays y nulos de Kotlin a org.json. */
fun aJson(v: Any?): Any = when (v) {
    null -> JSONObject.NULL
    JSONObject.NULL -> JSONObject.NULL
    is JSONObject, is JSONArray, is String, is Boolean, is Int, is Long, is Double, is Float -> v
    is Number -> v.toDouble()
    is Map<*, *> -> JSONObject().also { o -> v.forEach { (k, x) -> o.put(k.toString(), aJson(x)) } }
    is Iterable<*> -> JSONArray().also { a -> v.forEach { a.put(aJson(it)) } }
    is Array<*> -> JSONArray().also { a -> v.forEach { a.put(aJson(it)) } }
    else -> v.toString()
}

/** org.json -> tipos de Kotlin (Map, List, String, Number, Boolean, null). */
fun deJson(v: Any?): Any? = when (v) {
    null, JSONObject.NULL -> null
    is JSONObject -> v.keys().asSequence().associateWith { deJson(v.opt(it)) }
    is JSONArray -> (0 until v.length()).map { deJson(v.opt(it)) }
    else -> v
}

fun JSONObject.copia(): JSONObject = JSONObject(toString())
fun JSONArray.objetos(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray.textos(): List<String> = (0 until length()).map { optString(it) }
fun JSONObject.textoONulo(k: String): String? = if (isNull(k)) null else optString(k)
fun listaTextos(v: Any?): List<String> = when (v) {
    is JSONArray -> v.textos()
    is List<*> -> v.map { it.toString() }
    is String -> if (v.isBlank()) emptyList() else v.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    else -> emptyList()
}

fun ahora(): Double = System.currentTimeMillis() / 1000.0
fun redondeo(x: Double, d: Int = 2): Double { var f = 1.0; repeat(d) { f *= 10 }; return Math.round(x * f) / f }

// ------------------------------------------------------------------ errores con codigo HTTP
class ErrorApi(val codigo: Int, mensaje: String) : RuntimeException(mensaje)

fun falla(codigo: Int, mensaje: String): Nothing = throw ErrorApi(codigo, mensaje)

/** Lo que aun no se ha portado de la edicion Python: la interfaz lo muestra como aviso. */
fun noPortado(que: String = ""): Nothing =
    throw ErrorApi(501, "Aún no disponible en la edición Kotlin${if (que.isNotEmpty()) ": $que" else ""}")

// ------------------------------------------------------------------ registro
object Registro {
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
    private val recientes = ArrayDeque<String>()
    var fichero: File? = null
    var aSistema: ((String, String) -> Unit)? = null

    @Synchronized
    fun log(nivel: String, quien: String, msg: String) {
        val linea = "${fmt.format(Date())} $nivel ${"nexus.$quien".padEnd(18)} $msg"
        recientes.addLast(linea)
        while (recientes.size > 2000) recientes.removeFirst()
        try { fichero?.appendText(linea + "\n") } catch (_: Exception) {}
        aSistema?.invoke(nivel, "$quien: $msg") ?: println(linea)
    }

    @Synchronized
    fun ultimas(n: Int): List<String> = recientes.toList().takeLast(n)
}

class Log(private val quien: String) {
    fun info(m: String) = Registro.log("INFO   ", quien, m)
    fun aviso(m: String) = Registro.log("WARNING", quien, m)
    fun error(m: String) = Registro.log("ERROR  ", quien, m)
}

// ------------------------------------------------------------------ base de datos
/** SQLite: android.database.sqlite en el movil, JDBC en las pruebas del PC. */
interface Sql {
    fun ejecutar(sql: String, vararg args: Any?)
    fun insertar(sql: String, vararg args: Any?): Long
    fun consulta(sql: String, vararg args: Any?): List<Map<String, Any?>>
    fun uno(sql: String, vararg args: Any?): Map<String, Any?>? = consulta(sql, *args).firstOrNull()
    fun <T> transaccion(bloque: () -> T): T
}

fun Map<String, Any?>.num(k: String): Double = (this[k] as? Number)?.toDouble() ?: 0.0
fun Map<String, Any?>.ent(k: String): Long = (this[k] as? Number)?.toLong() ?: 0L
fun Map<String, Any?>.txt(k: String): String = this[k]?.toString() ?: ""

// ------------------------------------------------------------------ plataforma
data class Ubicacion(val lat: Double, val lon: Double, val precision: Double, val fuente: String, val ts: Double)

/** Lo que el nucleo necesita del sistema donde corre. */
interface Plataforma {
    val datos: File                 // carpeta de datos de Agente IA (config, bd, modelos, sandbox...)
    val bibliotecasNativas: String  // carpeta de las .so de la APK (llama-server, proot, motores); "" en el PC
    val esAndroid: Boolean
    fun abrirSql(fichero: File): Sql
    fun recurso(ruta: String): ByteArray?              // ficheros de la APK (assets) o del repositorio en pruebas
    fun infoDispositivo(): JSONObject = JSONObject()   // SoC, GPU (EGL), Vulkan... (device_info de la edicion Python)
    fun propiedades(): Map<String, String> = emptyMap() // getprop
    fun bateria(): JSONObject = JSONObject()            // nivel, cargando, ahorro, temperatura
    fun ubicacion(): Ubicacion? = null
    fun dnsActivos(): List<String> = emptyList()
    fun notificar(titulo: String, texto: String) {}
    fun decodificarImagen(datos: ByteArray): Lienzo? = null           // BitmapFactory en Android, ImageIO en el PC
    fun jpeg(img: Lienzo, calidad: Int): ByteArray? = null           // Bitmap.compress / ImageIO
    fun tts(texto: String, velocidad: Double, voz: String): ByteArray? = null  // WAV con el motor de voz del sistema
    fun vocesSistema(): org.json.JSONArray = org.json.JSONArray()
    fun apkPropia(): File? = null                      // la APK instalada (para repartirla a otros moviles)
}

fun leerTexto(f: File): String? = try { if (f.isFile) f.readText() else null } catch (_: Exception) { null }

fun escribirAtomico(f: File, texto: String) {
    f.parentFile?.mkdirs()
    val tmp = File(f.path + ".tmp")
    tmp.writeText(texto)
    if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
}
