package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/*
 * Paises (nexus/mundo/paises.py): codigo ISO, nombres, continente y a que pais pertenece un punto del mapa con los
 * contornos de Natural Earth (datos/paises.json, dentro de la APK).
 */
object Paises {
    @Volatile var nucleo: Nucleo? = null
    private var datos: List<JSONObject>? = null
    private val porCodigo = HashMap<String, JSONObject>()
    private val porNombre = HashMap<String, String>()
    private val ALIAS = mapOf(
        "usa" to "US", "u.s." to "US", "u.s.a." to "US", "united states" to "US", "estados unidos" to "US", "ee. uu." to "US",
        "eeuu" to "US", "uk" to "GB", "united kingdom" to "GB", "great britain" to "GB", "gran bretana" to "GB", "inglaterra" to "GB",
        "russia" to "RU", "russian federation" to "RU", "rusia" to "RU", "south korea" to "KR", "korea, republic of" to "KR",
        "republic of korea" to "KR", "corea del sur" to "KR", "north korea" to "KP", "corea del norte" to "KP",
        "iran" to "IR", "iran, islamic republic of" to "IR", "syria" to "SY", "siria" to "SY", "vietnam" to "VN", "viet nam" to "VN",
        "czech republic" to "CZ", "czechia" to "CZ", "chequia" to "CZ", "republica checa" to "CZ", "turkey" to "TR", "turkiye" to "TR",
        "turquia" to "TR", "ivory coast" to "CI", "cote d'ivoire" to "CI", "costa de marfil" to "CI", "laos" to "LA",
        "moldova" to "MD", "moldavia" to "MD", "tanzania" to "TZ", "bolivia" to "BO", "venezuela" to "VE", "taiwan" to "TW",
        "hong kong" to "HK", "macau" to "MO", "macao" to "MO", "palestine" to "PS", "palestina" to "PS", "holland" to "NL",
        "the netherlands" to "NL", "holanda" to "NL", "paises bajos" to "NL", "uae" to "AE", "united arab emirates" to "AE",
        "emiratos arabes unidos" to "AE", "emiratos" to "AE", "dr congo" to "CD", "democratic republic of the congo" to "CD",
        "congo (kinshasa)" to "CD", "republic of the congo" to "CG", "congo (brazzaville)" to "CG", "burma" to "MM",
        "myanmar" to "MM", "birmania" to "MM", "cape verde" to "CV", "cabo verde" to "CV", "eswatini" to "SZ", "swaziland" to "SZ",
        "north macedonia" to "MK", "macedonia" to "MK", "macedonia del norte" to "MK", "bosnia" to "BA", "kosovo" to "XK",
        "european union" to "EU", "union europea" to "EU", "eurozona" to "EU", "euro area" to "EU", "euro zone" to "EU")
    val MONEDAS = mapOf("USD" to "US", "EUR" to "EU", "GBP" to "GB", "JPY" to "JP", "CHF" to "CH", "CAD" to "CA", "AUD" to "AU", "NZD" to "NZ",
        "CNY" to "CN", "CNH" to "CN", "MXN" to "MX", "BRL" to "BR", "INR" to "IN", "KRW" to "KR", "SEK" to "SE", "NOK" to "NO",
        "DKK" to "DK", "PLN" to "PL", "TRY" to "TR", "ZAR" to "ZA", "RUB" to "RU", "HKD" to "HK", "SGD" to "SG", "ARS" to "AR",
        "CLP" to "CL", "COP" to "CO", "PEN" to "PE", "CZK" to "CZ", "HUF" to "HU", "ILS" to "IL", "THB" to "TH", "IDR" to "ID")
    private val EXTRA = mapOf(
        "EU" to jo("a2" to "EU", "a3" to "EUU", "es" to "Unión Europea", "en" to "European Union", "cont" to "Europa"),
        "XZ" to jo("a2" to "XZ", "a3" to "", "es" to "Aguas internacionales", "en" to "International waters", "cont" to "Océanos"),
        "" to jo("a2" to "", "a3" to "", "es" to "Sin país", "en" to "No country", "cont" to ""))

    fun plano(t: String): String = Normalizer.normalize(t.trim().lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    @Synchronized private fun cargar(): List<JSONObject> {
        datos?.let { return it }
        val j = nucleo?.recursoJson("datos/paises.json") as? JSONObject
        val l = j?.optJSONArray("paises")?.objetos() ?: emptyList()
        for (p in l) {
            porCodigo[p.getString("a2")] = p
            for (k in listOf("es", "en", "largo", "a2", "a3")) { val v = p.optString(k); if (v.isNotEmpty()) porNombre.putIfAbsent(plano(v), p.getString("a2")) }
        }
        for ((a, c) in ALIAS) porNombre[plano(a)] = c
        datos = l
        return l
    }

    fun lista(): JSONArray = JSONArray(cargar().map { p -> JSONObject(listOf("a2", "a3", "es", "en", "cont", "pob").associateWith { p.opt(it) ?: JSONObject.NULL }) })
    fun nombre(cod: String, idioma: String = "es"): String { cargar(); val c = cod.uppercase(); val p = porCodigo[c] ?: EXTRA[c]; return p?.optString(idioma)?.ifEmpty { p.optString("es") } ?: cod }
    fun continente(cod: String): String { cargar(); val c = cod.uppercase(); return (porCodigo[c] ?: EXTRA[c])?.optString("cont") ?: "" }
    fun codigo(texto: String): String {
        cargar(); val t = texto.trim(); if (t.isEmpty()) return ""
        if (t.length == 2 && (t.uppercase() in porCodigo || t.uppercase() in EXTRA)) return t.uppercase()
        return porNombre[plano(t)] ?: ""
    }
    private fun limpio(s: String) = " " + s.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("") + " "
    fun enTexto(texto: String): List<String> {
        cargar()
        val p = limpio(plano(texto))
        val hallados = ArrayList<Pair<Int, String>>()
        for ((n, c) in porNombre) { if (n.length < 4) continue; val i = p.indexOf(limpio(n)); if (i >= 0) hallados.add(i to c) }
        return hallados.sortedBy { it.first }.map { it.second }.distinct()
    }

    private fun dentro(lon: Double, lat: Double, a: JSONArray): Boolean {
        var d = false; var j = a.length() - 1
        for (i in 0 until a.length()) {
            val pi = a.getJSONArray(i); val pj = a.getJSONArray(j)
            val xi = pi.getDouble(0); val yi = pi.getDouble(1); val xj = pj.getDouble(0); val yj = pj.getDouble(1)
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) d = !d
            j = i
        }
        return d
    }
    private fun distAnillo(lon: Double, lat: Double, a: JSONArray): Double {
        var mejor = 1e9; val k = cos(Math.toRadians(lat)).let { if (it == 0.0) 1e-6 else it }
        for (i in 0 until a.length() - 1) {
            val p1 = a.getJSONArray(i); val p2 = a.getJSONArray(i + 1)
            val dx = (p2.getDouble(0) - p1.getDouble(0)) * k; val dy = p2.getDouble(1) - p1.getDouble(1)
            val px = (lon - p1.getDouble(0)) * k; val py = lat - p1.getDouble(1)
            val l = dx * dx + dy * dy; val t = if (l == 0.0) 0.0 else max(0.0, min(1.0, (px * dx + py * dy) / l))
            mejor = min(mejor, hypot(px - t * dx, py - t * dy))
        }
        return mejor
    }
    fun paisDe(lat0: Any?, lon0: Any?, margen: Double = 0.45): String {
        val lat = lat0?.toString()?.toDoubleOrNull() ?: return ""; var lon = lon0?.toString()?.toDoubleOrNull() ?: return ""
        if (lat !in -90.0..90.0 || lon !in -180.0..360.0) return ""
        if (lon > 180) lon -= 360
        var cerca = ""; var cercaD = margen
        val l = cargar()
        for (p in l) {
            if (!p.has("pol")) {
                val c = p.getJSONArray("centro")
                if (hypot((lon - c.getDouble(0)) * cos(Math.toRadians(lat)), lat - c.getDouble(1)) <= p.getDouble("radio")) return p.getString("a2")
                continue
            }
            val caja = p.getJSONArray("caja")
            if (!(caja.getDouble(0) - margen <= lon && lon <= caja.getDouble(2) + margen && caja.getDouble(1) - margen <= lat && lat <= caja.getDouble(3) + margen)) continue
            val pol = p.getJSONArray("pol")
            for (i in 0 until pol.length()) {
                val an = pol.getJSONArray(i)
                if (dentro(lon, lat, an)) {
                    for (q in l) if (q.has("radio")) { val c = q.getJSONArray("centro"); if (hypot((lon - c.getDouble(0)) * cos(Math.toRadians(lat)), lat - c.getDouble(1)) <= q.getDouble("radio") * 0.6) return q.getString("a2") }
                    return p.getString("a2")
                }
                val d = distAnillo(lon, lat, an); if (d < cercaD) { cerca = p.getString("a2"); cercaD = d }
            }
        }
        return cerca
    }
}
