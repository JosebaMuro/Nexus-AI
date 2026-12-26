package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Configuracion en dos niveles, como la edicion Python (nexus/config.py): el usuario ve y cambia solo user.*;
 * el administrador (PIN) todo el arbol. Los valores por defecto salen de nexus.config.DEFAULTS al construir la APK
 * (assets/datos/config.json), asi las dos ediciones comparten claves. Se guarda en datos/config.json.
 */
class Config(private val fichero: File, defectos: JSONObject) {
    private val defectos = defectos.copia()
    var datos: JSONObject = JSONObject()
        private set

    init { cargar() }

    @Synchronized
    fun cargar() {
        val guardado = leerTexto(fichero)?.let { try { JSONObject(it) } catch (_: Exception) { null } } ?: JSONObject()
        datos = mezclar(defectos, guardado)
        if (!fichero.exists()) guardar()
    }

    @Synchronized
    fun guardar() = escribirAtomico(fichero, datos.toString(1))

    @Synchronized
    fun obtener(clave: String): Any? {
        var nodo: Any? = datos
        for (p in clave.split(".")) {
            nodo = (nodo as? JSONObject)?.opt(p) ?: return null
        }
        return if (nodo == JSONObject.NULL) null else nodo
    }

    fun texto(clave: String, def: String = ""): String = obtener(clave)?.toString() ?: def
    fun bool(clave: String, def: Boolean = false): Boolean = when (val v = obtener(clave)) {
        is Boolean -> v; is String -> v == "true"; is Number -> v.toInt() != 0; else -> def
    }
    fun num(clave: String, def: Double = 0.0): Double = when (val v = obtener(clave)) {
        is Number -> v.toDouble(); is String -> v.toDoubleOrNull() ?: def; else -> def
    }
    fun ent(clave: String, def: Int = 0): Int = num(clave, def.toDouble()).toInt()
    fun obj(clave: String): JSONObject = obtener(clave) as? JSONObject ?: JSONObject()
    fun lista(clave: String): JSONArray = obtener(clave) as? JSONArray ?: JSONArray()

    @Synchronized
    fun poner(clave: String, valor: Any?, guardarYa: Boolean = true) {
        val partes = clave.split(".")
        var nodo = datos
        for (p in partes.dropLast(1)) {
            val hijo = nodo.optJSONObject(p) ?: JSONObject().also { nodo.put(p, it) }
            nodo = hijo
        }
        nodo.put(partes.last(), aJson(valor))
        if (guardarYa) guardar()
    }

    /** Aplica {"seccion.clave": valor} respetando el nivel de acceso. */
    @Synchronized
    fun actualizar(cambios: JSONObject, admin: Boolean): JSONObject {
        val aplicados = JSONObject()
        for (k in cambios.keys()) {
            if (k.startsWith("admin.")) continue
            if (!admin && k !in claveUsuario()) falla(403, "'$k' requiere modo administrador")
            val v = cambios.opt(k)
            if (k in SECRETAS && v == "********") continue
            poner(k, v, false)
            aplicados.put(k, v)
        }
        guardar()
        return aplicados
    }

    private fun claveUsuario(): Set<String> =
        defectos.optJSONObject("user")?.keys()?.asSequence()?.map { "user.$it" }?.toSet().orEmpty() + "avatares.sketchfab_token"

    /** Lo visible para el nivel indicado, sin secretos en claro. */
    @Synchronized
    fun vista(admin: Boolean): JSONObject {
        val d = datos.copia()
        if (!admin) return jo("user" to d.optJSONObject("user"))
        for (k in SECRETAS) {
            val (sec, c) = k.split(".", limit = 2)
            val s = d.optJSONObject(sec) ?: continue
            if (s.optString(c).isNotEmpty()) s.put(c, "********")
        }
        d.remove("admin")
        return d
    }

    // ---------------------------------------------------------- PIN de administrador
    fun tienePin(): Boolean = texto("admin.pin_hash").isNotEmpty()

    fun ponerPin(pin: String) {
        if (pin.length < 4) falla(400, "El PIN debe tener al menos 4 caracteres")
        val sal = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        poner("admin.pin_salt", sal, false)
        poner("admin.pin_hash", hashPin(pin, sal))
    }

    fun comprobarPin(pin: String): Boolean {
        if (!tienePin()) return false
        val a = hashPin(pin, texto("admin.pin_salt"))
        val b = texto("admin.pin_hash")
        if (a.length != b.length) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].code xor b[i].code)
        return r == 0
    }

    companion object {
        val SECRETAS = setOf("admin.pin_hash", "admin.pin_salt", "llm.openai_api_key", "models.huggingface_token",
            "models.civitai_token", "avatares.sketchfab_token", "models.kaggle_key", "models.modelscope_token",
            "coop.passphrase", "server.lan_key", "mcp.token", "nube.clave_gemini", "nube.clave_openai",
            "nube.clave_perplexity", "nube.clave_claude", "nube.clave_mistral", "nube.clave_deepseek", "nube.clave_groq",
            "nube.clave_openrouter", "nube.clave_compatible", "terminal.ficha", "broker.clave", "broker.secreto",
            "freellmapi.clave", "freellmapi.clave_cifrado")

        /** Mismo hash que la edicion Python: PBKDF2-HMAC-SHA256, 200.000 vueltas, sal en hexadecimal. */
        fun hashPin(pin: String, salHex: String): String {
            val sal = salHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val spec = PBEKeySpec(pin.toCharArray(), sal, 200_000, 256)
            val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return k.joinToString("") { "%02x".format(it) }
        }

        fun mezclar(base: JSONObject, extra: JSONObject): JSONObject {
            val out = base.copia()
            for (k in extra.keys()) {
                val v = extra.opt(k)
                val b = out.opt(k)
                if (v is JSONObject && b is JSONObject) out.put(k, mezclar(b, v)) else out.put(k, v)
            }
            return out
        }
    }
}
