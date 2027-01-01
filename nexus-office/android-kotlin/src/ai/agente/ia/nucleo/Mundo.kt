package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/*
 * Servicio «Mundo» (port de nexus/mundo/fuentes.py y servicio.py): informacion publica al dia ordenada por categoria y
 * pais. Cada fuente pide datos a un servicio publico y devuelve registros normalizados
 * {uid, titulo, detalle, pais, lat, lon, ts, url, valor, datos}; el servicio los guarda en mundo/mundo.db, los pone a
 * disposicion de la interfaz, de la API y de los agentes (mundo_resumen, mundo_consultar, mundo_fuentes) y anade un
 * resumen al agente cuando la pregunta nombra un pais o un tema que las fuentes cubren.
 */

class SinClave(m: String) : RuntimeException(m)

class FuenteMundo(val id: String, val nombre: String, val categoria: String, val intervaloS: Int, val minimoS: Int, val origen: String,
                  val descripcion: String, val clave: String = "", val peso: String = "ligera", val acumula: Boolean = false,
                  val activa: Boolean = true, val obtener: (CtxMundo) -> List<JSONObject>) {
    fun publico() = jo("id" to id, "nombre" to nombre, "categoria" to categoria, "intervalo_s" to intervaloS, "minimo_s" to minimoS,
        "origen" to origen, "descripcion" to descripcion, "clave" to clave, "peso" to peso, "acumula" to acumula, "activa" to activa)
}

/** Lo que una fuente necesita: red con limites, configuracion, claves y avisos. */
class CtxMundo(val m: Mundo, val fuente: FuenteMundo) {
    val avisos = ArrayList<String>()
    fun cfg(k: String): Any? = m.cfg(k)
    fun clave(nombre: String): String = m.n.config.obj("mundo.claves").optString(nombre).trim().ifEmpty { throw SinClave("falta la clave «$nombre»") }
    fun paisesInteres() = m.paisesInteres()
    fun aviso(t: String) { avisos.add(t.take(200)) }
    fun texto(url: String, params: Map<String, Any?> = emptyMap(), topeMb: Double = 12.0, espera: Int = 25, cabeceras: Map<String, String> = emptyMap()): String {
        Red.Freno.comprobar(url)   // servidor en pausa por 429 o por no responder: ni se le pide
        val r = try {
            Red.pedir(url, params = params, cabeceras = mapOf("Accept" to "application/json, text/plain, */*", "Accept-Language" to "es-ES,es;q=0.9,en;q=0.8") + cabeceras,
                timeoutMs = espera * 1000 / 2, max = (topeMb * 1024 * 1024).toInt() + 1)
        } catch (e: java.net.SocketTimeoutException) { Red.Freno.sinRespuesta(url, "sin respuesta"); throw e }
        Red.Freno.anotar(url, r)
        val host = try { java.net.URL(r.url).host } catch (_: Exception) { url }
        if (r.codigo >= 400) throw RuntimeException("HTTP ${r.codigo} de $host")
        if (r.datos.size > topeMb * 1024 * 1024) throw RuntimeException("respuesta de más de ${topeMb.toInt()} MB de $host")
        return r.texto
    }
    fun json(url: String, params: Map<String, Any?> = emptyMap(), topeMb: Double = 12.0, espera: Int = 25, cabeceras: Map<String, String> = emptyMap()): Any {
        val t = texto(url, params, topeMb, espera, cabeceras).trim()
        return if (t.startsWith("[")) JSONArray(t) else JSONObject(t)
    }
    fun obj(url: String, params: Map<String, Any?> = emptyMap(), topeMb: Double = 12.0, espera: Int = 25, cabeceras: Map<String, String> = emptyMap()): JSONObject =
        json(url, params, topeMb, espera, cabeceras) as? JSONObject ?: JSONObject()
    fun arr(url: String, params: Map<String, Any?> = emptyMap(), topeMb: Double = 12.0, cabeceras: Map<String, String> = emptyMap()): JSONArray =
        json(url, params, topeMb, cabeceras = cabeceras) as? JSONArray ?: JSONArray()
}

/** Lectores de las fuentes: funciones puras para poder probarlas sin red. */
object Fuentes {
    val CATEGORIAS = linkedMapOf("movimiento" to "Movimiento (aviones, barcos, bicicletas)", "sucesos" to "Sucesos (terremotos, incendios, desastres)",
        "clima" to "Clima (tiempo, ciclones, aire)", "espacio" to "Espacio (satélites y lanzamientos)", "noticias" to "Noticias",
        "camaras" to "Cámaras públicas", "audio" to "Radio", "naturaleza" to "Naturaleza", "mercados" to "Mercados y economía")

    // ------------------------------------------------------------ utilidades
    fun num(v: Any?): Double? {
        if (v == null || v == JSONObject.NULL) return null
        if (v is Number) return v.toDouble().takeIf { !it.isNaN() && !it.isInfinite() }
        return v.toString().replace(",", "").replace("%", "").replace("$", "").trim().toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
    }

    fun fecha(v: Any?): Double? {
        if (v == null || v == JSONObject.NULL || v == "") return null
        if (v is Number) { val d = v.toDouble(); return if (d > 1e11) d / 1000 else d }
        val s = v.toString().trim()
        if (Regex("\\d{10,13}").matches(s)) return fecha(s.toLong())
        Regex("(\\d{4})(\\d{2})(\\d{2})T?(\\d{2})(\\d{2})(\\d{2})Z?").matchEntire(s)?.let { m ->
            val g = m.groupValues.drop(1).map { it.toInt() }
            return java.time.LocalDateTime.of(g[0], g[1], g[2], g[3], g[4], g[5]).toEpochSecond(ZoneOffset.UTC).toDouble()
        }
        try { return OffsetDateTime.parse(s.replace("Z", "+00:00")).toEpochSecond().toDouble() } catch (_: Exception) {}
        try { return java.time.LocalDateTime.parse(s).toEpochSecond(ZoneOffset.UTC).toDouble() } catch (_: Exception) {}
        try { return java.time.LocalDate.parse(s).atStartOfDay().toEpochSecond(ZoneOffset.UTC).toDouble() } catch (_: Exception) {}
        try { return ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond().toDouble() } catch (_: Exception) {}
        return null
    }

    fun sinHtml(s: String?, n: Int = 400) = (s ?: "").replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(n)

    private fun desescapar(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace(Regex("&#(\\d+);")) { it.groupValues[1].toIntOrNull()?.let { c -> String(Character.toChars(c)) } ?: it.value }.replace("&amp;", "&")

    /** Entradas de un RSS o Atom como mapas planos (etiqueta sin prefijo, en minusculas -> texto). */
    fun leerRss(xml: String): List<Map<String, String>> {
        val out = ArrayList<Map<String, String>>()
        val reItem = Regex("<(?:[\\w-]+:)?(item|entry)(?:\\s[^>]*)?>(.*?)</(?:[\\w-]+:)?\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val reHoja = Regex("<((?:[\\w-]+:)?[\\w-]+)((?:\\s[^>]*?)?)(?:/>|>(.*?)</\\1>)", RegexOption.DOT_MATCHES_ALL)
        for (m in reItem.findAll(xml)) {
            val d = LinkedHashMap<String, String>()
            fun recorrer(t: String, prof: Int) {
                for (h in reHoja.findAll(t)) {
                    val k = h.groupValues[1].substringAfter(':').lowercase()
                    var v = h.groupValues[3].trim()
                    if (v.contains('<') && !v.startsWith("<![CDATA[") && prof < 3) { recorrer(v, prof + 1); if (!d.containsKey(k)) d[k] = desescapar(sinHtml(v, 2000)); continue }
                    if (v.startsWith("<![CDATA[")) v = v.substring(9).substringBeforeLast("]]>")
                    if (k == "link" && v.isEmpty()) Regex("href=\"([^\"]+)\"").find(h.groupValues[2])?.let { d.putIfAbsent("link", desescapar(it.groupValues[1])) }
                    else if (v.isNotEmpty()) d.putIfAbsent(k, desescapar(v).trim())
                }
            }
            recorrer(m.groupValues[2], 0)
            out.add(d)
        }
        return out
    }

    /** CSV con cabecera (comillas dobles con comas dentro). */
    fun leerCsv(texto: String): List<Map<String, String>> {
        val filas = ArrayList<List<String>>()
        var campo = StringBuilder(); var fila = ArrayList<String>(); var comillas = false; var i = 0
        while (i < texto.length) {
            val c = texto[i]
            if (comillas) {
                if (c == '"') { if (i + 1 < texto.length && texto[i + 1] == '"') { campo.append('"'); i++ } else comillas = false } else campo.append(c)
            } else when (c) {
                '"' -> comillas = true
                ',' -> { fila.add(campo.toString()); campo = StringBuilder() }
                '\n' -> { fila.add(campo.toString()); campo = StringBuilder(); filas.add(fila); fila = ArrayList() }
                '\r' -> {}
                else -> campo.append(c)
            }
            i++
        }
        if (campo.isNotEmpty() || fila.isNotEmpty()) { fila.add(campo.toString()); filas.add(fila) }
        if (filas.isEmpty()) return emptyList()
        val cab = filas[0].map { it.trim().trimStart('\uFEFF') }
        return filas.drop(1).filter { it.size > 1 || (it.size == 1 && it[0].isNotEmpty()) }.map { f -> cab.indices.associate { cab[it] to (f.getOrNull(it) ?: "") } }
    }

    private fun campo(d: JSONObject, vararg sufijos: String): Any? {
        val claves = d.keys().asSequence().toList()
        for (s in sufijos) for (k in claves) if (k.equals(s, true) || k.lowercase().endsWith(s.lowercase())) { val v = d.opt(k); if (v != null && v != JSONObject.NULL && v != "") return v }
        return null
    }

    fun r(uid: Any?, titulo: String, detalle: String = "", pais: String = "", lat: Any? = null, lon: Any? = null, ts: Double? = null, url: String = "",
          valor: Double? = null, datos: JSONObject = JSONObject()) = jo("uid" to (uid?.toString() ?: titulo), "titulo" to titulo, "detalle" to detalle, "pais" to pais,
        "lat" to (num(lat) ?: JSONObject.NULL), "lon" to (num(lon) ?: JSONObject.NULL), "ts" to (ts ?: JSONObject.NULL), "url" to url, "valor" to (valor ?: JSONObject.NULL), "datos" to datos)

    private fun f1(v: Double) = "%.1f".format(java.util.Locale.ROOT, v)
    private fun f0(v: Double) = "%.0f".format(java.util.Locale.ROOT, v)
    private fun g(v: Double) = if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
    private fun miles(v: Long) = "%,d".format(java.util.Locale.ROOT, v).replace(",", ".")
    private fun ahora() = System.currentTimeMillis() / 1000.0

    // ------------------------------------------------------------ sucesos
    fun leerSismos(d: JSONObject): List<JSONObject> = (d.optJSONArray("features") ?: JSONArray()).objetos().map { f ->
        val p = f.optJSONObject("properties") ?: JSONObject()
        val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: JSONArray()
        val lon = num(c.opt(0)); val lat = num(c.opt(1)); val prof = num(c.opt(2))
        val mag = num(p.opt("mag")); val lugar = p.optString("place")
        val pais = Paises.paisDe(lat, lon, 1.5).ifEmpty { if ("," in lugar) Paises.codigo(lugar.substringAfterLast(",")) else "" }
        r(f.opt("id") ?: p.opt("code") ?: p.opt("time"), if (mag != null) "Terremoto M${f1(mag)} · $lugar" else "Terremoto · $lugar",
            if (prof != null) "Profundidad ${f0(prof)} km" + (if (p.optInt("tsunami") != 0) " · aviso de tsunami" else "") else "",
            pais, lat, lon, fecha(p.opt("time")), p.optString("url"), mag,
            jo("magnitud" to mag, "profundidad_km" to prof, "alerta" to p.optString("alert").takeIf { it != "null" }.orEmpty(), "tsunami" to (p.optInt("tsunami") != 0), "sentido" to p.opt("felt")))
    }

    private val EONET_ES = mapOf("wildfires" to "Incendio forestal", "volcanoes" to "Volcán", "severeStorms" to "Tormenta severa", "seaLakeIce" to "Hielo marino",
        "earthquakes" to "Terremoto", "floods" to "Inundación", "landslides" to "Deslizamiento", "drought" to "Sequía", "dustHaze" to "Polvo o calima",
        "snow" to "Nevada", "tempExtremes" to "Temperatura extrema", "waterColor" to "Color del agua", "manmade" to "Origen humano")

    fun leerEonet(d: JSONObject): List<JSONObject> = (d.optJSONArray("events") ?: JSONArray()).objetos().map { e ->
        val geos = e.optJSONArray("geometry") ?: JSONArray()
        val geo = geos.optJSONObject(geos.length() - 1) ?: JSONObject()
        var c: JSONArray = geo.optJSONArray("coordinates") ?: JSONArray()
        while (c.length() > 0 && c.opt(0) is JSONArray) c = c.getJSONArray(0)
        val cat = e.optJSONArray("categories")?.optJSONObject(0) ?: JSONObject()
        val tipo = EONET_ES[cat.optString("id")] ?: cat.optString("title", "Evento")
        val mag = num(geo.opt("magnitudeValue"))
        val lat = if (c.length() >= 2) num(c.opt(1)) else null; val lon = if (c.length() >= 2) num(c.opt(0)) else null
        r(e.opt("id"), "$tipo: ${e.optString("title")}", if (mag != null) "${g(mag)} ${geo.optString("magnitudeUnit").takeIf { it != "null" }.orEmpty()}".trim() else "",
            if (lat != null) Paises.paisDe(lat, lon, 1.0) else "", lat, lon, fecha(geo.opt("date")), e.optString("link"), mag,
            jo("tipo" to tipo, "fuentes" to JSONArray((e.optJSONArray("sources") ?: JSONArray()).objetos().take(4).map { it.optString("id") })))
    }

    private val GDACS_TIPO = mapOf("EQ" to "Terremoto", "TC" to "Ciclón tropical", "FL" to "Inundación", "VO" to "Volcán", "DR" to "Sequía", "WF" to "Incendio forestal", "TS" to "Tsunami")
    private val GDACS_NIVEL = mapOf("green" to 1.0, "orange" to 2.0, "red" to 3.0)

    fun leerGdacs(xml: String): List<JSONObject> = leerRss(xml).map { it ->
        var lat = num(it["lat"]); var lon = num(it["long"])
        if (lat == null && it["point"] != null) { val p = it["point"]!!.split(Regex("\\s+")); lat = num(p.getOrNull(0)); lon = num(p.getOrNull(1)) }
        val pais = Paises.codigo(it["iso3"] ?: "").ifEmpty { Paises.codigo((it["country"] ?: "").substringBefore(",")) }.ifEmpty { if (lat != null) Paises.paisDe(lat, lon, 1.5) else "" }
        val nivel = (it["alertlevel"] ?: "").lowercase()
        val tipo = GDACS_TIPO[(it["eventtype"] ?: "").uppercase()] ?: it["eventtype"] ?: "Desastre"
        val nivelEs = mapOf("green" to "verde", "orange" to "naranja", "red" to "roja")[nivel] ?: nivel.ifEmpty { "?" }
        r(it["guid"] ?: it["link"] ?: it["title"], "$tipo · alerta $nivelEs: ${it["title"] ?: ""}".take(240), sinHtml(it["description"], 300), pais, lat, lon,
            fecha(it["pubdate"] ?: it["fromdate"]), it["link"] ?: "", GDACS_NIVEL[nivel], jo("tipo" to tipo, "nivel" to nivel, "paises" to (it["country"] ?: "")))
    }

    /** Eventos de la API de GDACS (GeoJSON de geteventlist/SEARCH), la que no bloquea su antibot. */
    fun leerGdacsApi(d: JSONObject): List<JSONObject> = (d.optJSONArray("features") ?: JSONArray()).objetos().mapNotNull { f ->
        val p = f.optJSONObject("properties") ?: return@mapNotNull null
        if (p.optString("iscurrent", "true") == "false") return@mapNotNull null
        val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: JSONArray()
        val lon = if (c.length() >= 2) num(c.opt(0)) else null; val lat = if (c.length() >= 2) num(c.opt(1)) else null
        val nivel = p.optString("alertlevel").lowercase()
        val tipo = GDACS_TIPO[p.optString("eventtype").uppercase()] ?: p.optString("eventtype").ifEmpty { "Desastre" }
        val nivelEs = mapOf("green" to "verde", "orange" to "naranja", "red" to "roja")[nivel] ?: nivel.ifEmpty { "?" }
        val afectados = (p.optJSONArray("affectedcountries") ?: JSONArray()).objetos()
        val pais = Paises.codigo(p.optString("iso3")).ifEmpty { afectados.firstOrNull()?.optString("iso2")?.let { Paises.codigo(it) } ?: "" }
            .ifEmpty { if (lat != null) Paises.paisDe(lat, lon, 1.5) else "" }
        val sev = p.optJSONObject("severitydata")?.optString("severitytext").orEmpty()
        val url = p.optJSONObject("url")?.optString("report").orEmpty().ifEmpty { "https://www.gdacs.org/" }
        r("${p.optString("eventtype")}${p.opt("eventid")}", "$tipo · alerta $nivelEs: ${p.optString("name").ifEmpty { p.optString("description") }}".take(240),
            listOf(sinHtml(p.optString("htmldescription"), 300), sev).filter { it.isNotEmpty() }.distinct().joinToString(" · "), pais, lat, lon,
            fecha(p.optString("datemodified").ifEmpty { p.optString("fromdate") }), url, GDACS_NIVEL[nivel],
            jo("tipo" to tipo, "nivel" to nivel, "paises" to p.optString("country"), "desde" to p.optString("fromdate"), "hasta" to p.optString("todate")))
    }.sortedWith(compareByDescending<JSONObject> { it.optDouble("valor", 0.0).let { v -> if (v.isNaN()) 0.0 else v } }.thenByDescending { it.optDouble("ts", 0.0).let { v -> if (v.isNaN()) 0.0 else v } })

    fun leerPerimetros(d: JSONObject): List<JSONObject> = (d.optJSONArray("features") ?: JSONArray()).objetos().map { f ->
        val a = f.optJSONObject("attributes") ?: f.optJSONObject("properties") ?: JSONObject()
        val nombre = campo(a, "IncidentName")?.toString() ?: "Incendio"
        val acres = num(campo(a, "GISAcres", "IncidentSize", "DailyAcres")); val cont = num(campo(a, "PercentContained"))
        val ha = acres?.let { (it * 0.404686).roundToLong() }
        val estado = (campo(a, "POOState")?.toString() ?: "").replace("US-", "")
        r(campo(a, "IrwinID", "GlobalID", "OBJECTID") ?: nombre, "Incendio ${nombre.lowercase().split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }}" + (if (estado.isNotEmpty()) " ($estado)" else ""),
            listOfNotNull(ha?.let { "${miles(it)} ha" }, cont?.let { "contenido al ${f0(it)} %" }).joinToString(", "), "US",
            campo(a, "InitialLatitude"), campo(a, "InitialLongitude"), fecha(campo(a, "FireDiscoveryDateTime", "DateCurrent", "CreateDate")), "", ha?.toDouble(),
            jo("hectareas" to ha, "contenido_pct" to cont, "estado" to estado))
    }.sortedByDescending { it.optDouble("valor", 0.0).let { v -> if (v.isNaN()) 0.0 else v } }.take(250)

    fun leerFirms(texto: String): List<JSONObject> {
        class G(var n: Int = 0, var frp: Double = 0.0, var max: Triple<Double, Pair<Double, Double>, String>? = null)
        val grupos = LinkedHashMap<String, G>()
        for (fila in leerCsv(texto)) {
            val lat = num(fila["latitude"]) ?: continue; val lon = num(fila["longitude"]) ?: continue
            val pais = Paises.paisDe(lat, lon, 0.3)
            val gr = grupos.getOrPut(pais) { G() }; val frp = num(fila["frp"]) ?: 0.0
            gr.n++; gr.frp += frp
            if (gr.max == null || frp > gr.max!!.first) gr.max = Triple(frp, lat to lon, "${fila["acq_date"] ?: ""} ${fila["acq_time"] ?: ""}".trim())
        }
        return grupos.map { (pais, gr) ->
            val (frp, pos, cuando) = gr.max!!
            r("firms-${pais.ifEmpty { "mar" }}", "Focos de fuego en ${Paises.nombre(pais)}: ${gr.n} detecciones en 24 h",
                "Potencia radiativa total ${f0(gr.frp)} MW; el mayor, ${f0(frp)} MW ($cuando UTC)", pais, pos.first, pos.second, ahora(),
                "https://firms.modaps.eosdis.nasa.gov/map/", gr.n.toDouble(), jo("detecciones" to gr.n, "frp_total_mw" to redondeo(gr.frp, 1), "frp_max_mw" to frp))
        }.sortedByDescending { it.getDouble("valor") }
    }

    // ------------------------------------------------------------ movimiento
    fun leerVuelos(d: JSONObject, topePaises: Int = 400): List<JSONObject> {
        class G(var aire: Int = 0, var tierra: Int = 0, val matriculas: HashMap<String, Int> = HashMap(), var alt: Double = 0.0)
        val grupos = LinkedHashMap<String, G>(); val alertas = ArrayList<Pair<JSONArray, String>>()
        val ya = fecha(d.opt("time")) ?: ahora()
        for (e in (d.optJSONArray("states") ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONArray(it) } }) {
            if (e.length() < 15) continue
            val lon = num(e.opt(5)) ?: continue; val lat = num(e.opt(6)) ?: continue
            val pais = Paises.paisDe(lat, lon, 0.2).ifEmpty { "XZ" }
            val gr = grupos.getOrPut(pais) { G() }
            if (e.optBoolean(8)) gr.tierra++ else { gr.aire++; gr.alt += num(e.opt(7)) ?: 0.0 }
            val mat = e.optString(2); gr.matriculas[mat] = (gr.matriculas[mat] ?: 0) + 1
            if (e.optString(14) in setOf("7500", "7600", "7700")) alertas.add(e to pais)
        }
        val out = ArrayList<JSONObject>()
        for ((pais, gr) in grupos.entries.sortedByDescending { it.value.aire }.take(topePaises)) {
            val top = gr.matriculas.entries.sortedByDescending { it.value }.take(4)
            out.add(r("vuelos-$pais", "Aviones sobre ${Paises.nombre(pais)}: ${gr.aire} en vuelo y ${gr.tierra} en tierra",
                "Por país de matrícula: " + top.joinToString(", ") { "${it.key} (${it.value})" }, pais, null, null, ya, "https://opensky-network.org/", gr.aire.toDouble(),
                jo("en_vuelo" to gr.aire, "en_tierra" to gr.tierra, "altitud_media_m" to (if (gr.aire > 0) (gr.alt / gr.aire).roundToLong() else JSONObject.NULL))))
        }
        val motivo = mapOf("7500" to "interferencia ilícita", "7600" to "fallo de radio", "7700" to "emergencia general")
        for ((e, pais) in alertas.take(40)) out.add(r("alerta-${e.optString(0)}", "Avión ${e.optString(1).trim().ifEmpty { e.optString(0) }} con código ${e.optString(14)} (${motivo[e.optString(14)]})",
            "Matrícula de ${e.optString(2)}; altitud ${f0(num(e.opt(7)) ?: 0.0)} m", pais, e.opt(6), e.opt(5), fecha(e.opt(4)) ?: ya,
            "https://opensky-network.org/aircraft-profile?icao24=${e.optString(0)}", 1e6, jo("icao24" to e.optString(0), "codigo" to e.optString(14), "velocidad_ms" to e.opt(9))))
        return out
    }

    fun leerMilitares(d: JSONObject): List<JSONObject> {
        val ya = (num(d.opt("now")) ?: (ahora() * 1000)) / 1000
        return (d.optJSONArray("ac") ?: JSONArray()).objetos().mapNotNull { a ->
            val lat = num(a.opt("lat")) ?: return@mapNotNull null; val lon = num(a.opt("lon")) ?: return@mapNotNull null
            val nombre = listOf("flight", "r", "hex").map { a.optString(it).trim() }.firstOrNull { it.isNotEmpty() } ?: ""
            val alt = a.opt("alt_baro"); val emer = a.optString("emergency", "none").let { it.isNotEmpty() && it != "none" && it != "null" }
            r(a.opt("hex"), "Aeronave militar $nombre" + (if (a.optString("t").isNotEmpty()) " (${a.optString("t")})" else "") + (if (emer) " · EMERGENCIA" else ""),
                listOf(a.optString("desc"), if (alt is Number) "altitud $alt ft" else (alt?.toString() ?: ""), num(a.opt("gs"))?.let { "${f0(it)} nudos" } ?: "")
                    .filter { it.isNotEmpty() && it != "null" }.joinToString(", "),
                Paises.paisDe(lat, lon, 0.2).ifEmpty { "XZ" }, lat, lon, ya - (num(a.opt("seen")) ?: 0.0), "https://globe.adsb.lol/?icao=${a.optString("hex")}",
                if (emer) 1e6 else 1.0, jo("tipo" to a.opt("t"), "matricula" to a.opt("r"), "rumbo" to a.opt("track"), "codigo" to a.opt("squawk")))
        }.take(600)
    }

    fun leerGbfsSistemas(texto: String): List<JSONObject> {
        val grupos = LinkedHashMap<String, MutableList<List<String>>>()
        for (f in leerCsv(texto)) grupos.getOrPut(Paises.codigo(f["Country Code"] ?: "")) { ArrayList() }
            .add(listOf(f["Name"] ?: "", f["Location"] ?: "", f["System ID"] ?: "", f["Auto-Discovery URL"] ?: ""))
        return grupos.map { (pais, s) ->
            r("bicis-$pais", "Bicicleta y patinete compartidos en ${Paises.nombre(pais)}: ${s.size} sistemas", s.take(12).joinToString("; ") { "${it[0]} (${it[1]})" },
                pais, null, null, ahora(), "https://github.com/MobilityData/gbfs/blob/master/systems.csv", s.size.toDouble(),
                jo("sistemas" to JSONArray(s.take(60).map { jo("nombre" to it[0], "lugar" to it[1], "id" to it[2], "gbfs" to it[3]) })))
        }.sortedByDescending { it.getDouble("valor") }
    }

    fun leerGbfsEstado(nombre: String, pais: String, d: JSONObject, sid: String): JSONObject? {
        val est = d.optJSONObject("data")?.optJSONArray("stations")?.objetos() ?: return null
        if (est.isEmpty()) return null
        val bicis = est.sumOf { (num(it.opt("num_bikes_available")) ?: 0.0).toInt() }; val anc = est.sumOf { (num(it.opt("num_docks_available")) ?: 0.0).toInt() }
        return r("gbfs-$sid", "$nombre: $bicis bicicletas libres en ${est.size} estaciones", "$anc anclajes libres", pais, null, null,
            fecha(d.opt("last_updated")) ?: ahora(), "", bicis.toDouble(), jo("bicicletas" to bicis, "anclajes" to anc, "estaciones" to est.size))
    }

    // ------------------------------------------------------------ clima
    fun leerCiclones(d: JSONObject): List<JSONObject> = (d.optJSONArray("activeStorms") ?: JSONArray()).objetos().map { t ->
        val lat = num(t.opt("latitudeNumeric")) ?: num(t.opt("latitude")); val lon = num(t.opt("longitudeNumeric")) ?: num(t.opt("longitude"))
        val viento = num(t.opt("intensity"))
        val clase = mapOf("HU" to "Huracán", "TS" to "Tormenta tropical", "TD" to "Depresión tropical", "STS" to "Tormenta subtropical", "PTC" to "Ciclón postropical",
            "MH" to "Huracán mayor")[t.optString("classification").uppercase()] ?: t.optString("classification").ifEmpty { "Ciclón" }
        r(t.opt("id") ?: t.opt("binNumber") ?: t.opt("name"), "$clase ${t.optString("name")}".trim(),
            listOfNotNull(viento?.let { "vientos de ${f0(it * 1.852)} km/h" }, t.opt("pressure")?.takeIf { it != JSONObject.NULL && it.toString().isNotEmpty() }?.let { "presión $it hPa" },
                if (t.has("movementDir") && !t.isNull("movementDir")) "se mueve hacia ${t.opt("movementDir")}° a ${t.opt("movementSpeed")} nudos" else null).joinToString(", "),
            if (lat != null) Paises.paisDe(lat, lon, 2.0) else "", lat, lon, fecha(t.opt("lastUpdate")),
            t.optJSONObject("publicAdvisory")?.optString("url")?.ifEmpty { null } ?: "https://www.nhc.noaa.gov/", viento,
            jo("clase" to clase, "viento_nudos" to viento, "presion_hpa" to t.opt("pressure")))
    }

    private val WMO = mapOf(0 to "despejado", 1 to "poco nuboso", 2 to "intervalos nubosos", 3 to "cubierto", 45 to "niebla", 48 to "niebla con escarcha",
        51 to "llovizna débil", 53 to "llovizna", 55 to "llovizna intensa", 61 to "lluvia débil", 63 to "lluvia", 65 to "lluvia intensa", 66 to "lluvia helada",
        67 to "lluvia helada intensa", 71 to "nieve débil", 73 to "nieve", 75 to "nieve intensa", 77 to "granizo fino", 80 to "chubascos débiles", 81 to "chubascos",
        82 to "chubascos fuertes", 85 to "chubascos de nieve", 86 to "chubascos de nieve fuertes", 95 to "tormenta", 96 to "tormenta con granizo", 99 to "tormenta con granizo fuerte")

    fun leerTiempo(lugares: List<JSONObject>, datos: Any?, aire: Any?): List<JSONObject> {
        fun lista(x: Any?): List<JSONObject?> = when (x) { is JSONArray -> (0 until x.length()).map { x.optJSONObject(it) }; is JSONObject -> listOf(x); else -> emptyList() }
        val ds = lista(datos); val ai = lista(aire)
        return lugares.indices.mapNotNull { i ->
            val lugar = lugares[i]; val c = ds.getOrNull(i)?.optJSONObject("current") ?: return@mapNotNull null
            val a = ai.getOrNull(i)?.optJSONObject("current") ?: JSONObject()
            val estado = WMO[c.optInt("weather_code", 0)] ?: ""
            fun v(k: String) = c.opt(k)?.takeIf { it != JSONObject.NULL }
            val partes = listOf("${v("temperature_2m")} °C", estado, "viento ${v("wind_speed_10m")} km/h",
                v("relative_humidity_2m")?.let { "humedad $it %" } ?: "", (num(v("precipitation")) ?: 0.0).takeIf { it > 0 }?.let { "lluvia ${v("precipitation")} mm" } ?: "",
                a.opt("european_aqi")?.takeIf { it != JSONObject.NULL }?.let { "índice europeo de calidad del aire $it" } ?: "")
            r("tiempo-${lugar.getString("nombre")}", "Tiempo en ${lugar.getString("nombre")}: " + partes.take(2).filter { it.isNotEmpty() }.joinToString(", "),
                partes.drop(2).filter { it.isNotEmpty() }.joinToString(", "), lugar.optString("pais"), lugar.opt("lat"), lugar.opt("lon"), fecha(c.opt("time")) ?: ahora(),
                "https://open-meteo.com/", num(v("temperature_2m")), jo("temperatura_c" to v("temperature_2m"), "viento_kmh" to v("wind_speed_10m"),
                    "humedad_pct" to v("relative_humidity_2m"), "lluvia_mm" to v("precipitation"), "estado" to estado, "calidad_aire" to a.opt("european_aqi"),
                    "pm2_5" to a.opt("pm2_5"), "pm10" to a.opt("pm10")))
        }
    }

    // ------------------------------------------------------------ espacio
    val GRUPOS_SAT = linkedMapOf("stations" to "Estaciones espaciales", "resource" to "Observación de la Tierra", "weather" to "Meteorológicos",
        "gnss" to "Navegación (GPS, Galileo...)", "science" to "Científicos", "last-30-days" to "Lanzados en los últimos 30 días")

    fun altitudKm(vueltasDia: Double): Double? { if (vueltasDia <= 0) return null; val n = vueltasDia * 2 * PI / 86400.0; return (398600.4418 / (n * n)).pow(1.0 / 3) - 6371.0 }

    fun leerSatelites(grupo: String, datos: JSONArray): List<JSONObject> {
        val nombre = GRUPOS_SAT[grupo] ?: grupo; val obj = datos.objetos()
        val out = arrayListOf(r("sat-$grupo", "Satélites · $nombre: ${obj.size} objetos en órbita", obj.take(10).joinToString(", ") { it.optString("OBJECT_NAME") },
            "", null, null, ahora(), "https://celestrak.org/", obj.size.toDouble(), jo("grupo" to grupo, "objetos" to obj.size)))
        if (grupo == "stations" || grupo == "last-30-days") for (o in obj.take(60)) {
            val alt = altitudKm(num(o.opt("MEAN_MOTION")) ?: 0.0)
            out.add(r("sat-${o.opt("NORAD_CAT_ID")}", "${o.optString("OBJECT_NAME")} (NORAD ${o.opt("NORAD_CAT_ID")})",
                (alt?.let { "órbita a unos ${f0(it)} km, " } ?: "") + "inclinación ${o.opt("INCLINATION")}°, ${o.opt("MEAN_MOTION")} vueltas al día",
                "", null, null, fecha(o.opt("EPOCH")), "https://celestrak.org/satcat/table-satcat.php?CATNR=${o.opt("NORAD_CAT_ID")}", alt,
                jo("grupo" to grupo, "norad" to o.opt("NORAD_CAT_ID"), "inclinacion" to o.opt("INCLINATION"))))
        }
        return out
    }

    fun leerLanzamientos(d: JSONObject): List<JSONObject> = (d.optJSONArray("results") ?: JSONArray()).objetos().map { x ->
        val pad = x.optJSONObject("pad") ?: JSONObject(); val lugar = pad.optJSONObject("location") ?: JSONObject()
        var pais = Paises.codigo(lugar.optString("country_code").ifEmpty { pad.optJSONObject("country")?.optString("alpha_2_code").orEmpty() }.ifEmpty { pad.optString("country_code") })
        val lat = num(pad.opt("latitude")); val lon = num(pad.opt("longitude"))
        if (pais.isEmpty() && lat != null) pais = Paises.paisDe(lat, lon, 1.0)
        val mision = x.optJSONObject("mission") ?: JSONObject()
        r(x.opt("id"), "Lanzamiento: ${x.optString("name")}", listOf(x.optJSONObject("status")?.optString("name").orEmpty(), x.optJSONObject("launch_service_provider")?.optString("name").orEmpty(),
            lugar.optString("name").ifEmpty { pad.optString("name") }, mision.optJSONObject("orbit")?.optString("name").orEmpty(), sinHtml(mision.optString("description"), 200))
            .filter { it.isNotEmpty() && it != "null" }.joinToString(", "), pais, lat, lon, fecha(x.opt("net")), x.optString("url"), null,
            jo("estado" to x.optJSONObject("status")?.opt("abbrev"), "en_directo" to x.opt("webcast_live")))
    }

    // ------------------------------------------------------------ noticias
    fun leerGdelt(d: JSONObject, tema: String = ""): List<JSONObject> = (d.optJSONArray("articles") ?: JSONArray()).objetos().mapNotNull { a ->
        val titulo = a.optString("title").trim(); if (titulo.isEmpty()) return@mapNotNull null
        val nombrados = Paises.enTexto(titulo); val origen = Paises.codigo(a.optString("sourcecountry"))
        r(a.optString("url").ifEmpty { titulo }, titulo.take(240), "${a.optString("domain")} (${a.optString("language")})", nombrados.firstOrNull() ?: origen,
            null, null, fecha(a.opt("seendate")), a.optString("url"), null, jo("medio" to a.opt("domain"), "pais_del_medio" to origen, "idioma" to a.opt("language"),
                "tema" to tema, "paises_nombrados" to JSONArray(nombrados.take(5))))
    }

    // ------------------------------------------------------------ camaras, radio, fauna
    fun leerCamarasTfl(d: JSONArray): List<JSONObject> = d.objetos().mapNotNull { c ->
        val extra = (c.optJSONArray("additionalProperties") ?: JSONArray()).objetos().associate { it.optString("key") to it.optString("value") }
        if (extra["available"]?.lowercase() == "false" || extra["imageUrl"].isNullOrEmpty()) return@mapNotNull null
        r(c.opt("id"), "Cámara de tráfico de Londres: ${c.optString("commonName")}", extra["view"] ?: "", "GB", c.opt("lat"), c.opt("lon"), ahora(), extra["imageUrl"]!!, null,
            jo("imagen" to extra["imageUrl"], "video" to extra["videoUrl"]))
    }.take(500)

    fun leerCamarasFi(d: JSONObject): List<JSONObject> = (d.optJSONArray("features") ?: JSONArray()).objetos().mapNotNull { f ->
        val p = f.optJSONObject("properties") ?: JSONObject(); val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: JSONArray()
        val presets = (p.optJSONArray("presets") ?: JSONArray()).objetos().map { it.optString("id") }.filter { it.isNotEmpty() }
        if (presets.isEmpty() || p.optString("collectionStatus") == "REMOVED_PERMANENTLY") return@mapNotNull null
        r(p.opt("id") ?: f.opt("id"), "Cámara de carretera de Finlandia: ${p.optString("name")}", "", "FI", c.opt(1), c.opt(0), ahora(),
            "https://weathercam.digitraffic.fi/${presets[0]}.jpg", null, jo("imagenes" to JSONArray(presets.take(4).map { "https://weathercam.digitraffic.fi/$it.jpg" })))
    }.take(500)

    fun leerRadio(d: JSONArray): List<JSONObject> = d.objetos().mapNotNull { e ->
        val url = e.optString("url_resolved").ifEmpty { e.optString("url") }; if (url.isEmpty()) return@mapNotNull null
        r(e.opt("stationuuid"), "Radio ${e.optString("name").trim()}", listOf(e.optString("tags"), e.optString("language"), "${e.optString("codec")} ${e.optString("bitrate")} kbps".trim())
            .filter { it.isNotEmpty() }.joinToString(", ").take(200), Paises.codigo(e.optString("countrycode")), num(e.opt("geo_lat")), num(e.opt("geo_long")), ahora(), url,
            num(e.opt("clickcount")), jo("web" to e.opt("homepage"), "idioma" to e.opt("language")))
    }

    fun leerFauna(d: JSONObject): List<JSONObject> = (d.optJSONArray("results") ?: JSONArray()).objetos().mapNotNull { o ->
        val pos = o.optString("location").split(","); val lat = num(pos.getOrNull(0)) ?: return@mapNotNull null; val lon = num(pos.getOrNull(1)) ?: return@mapNotNull null
        val t = o.optJSONObject("taxon") ?: JSONObject()
        val nombre = t.optString("preferred_common_name").ifEmpty { o.optString("species_guess") }.ifEmpty { t.optString("name") }.ifEmpty { "Especie" }
        val foto = (o.optJSONArray("photos")?.optJSONObject(0)?.optString("url") ?: "").replace("square", "medium")
        r(o.opt("id"), "Avistamiento: $nombre" + (if (t.optString("name").isNotEmpty() && t.optString("name") != nombre) " (${t.optString("name")})" else ""),
            o.optString("place_guess").takeIf { it != "null" }.orEmpty(), Paises.paisDe(lat, lon, 0.5), lat, lon,
            fecha(o.optString("time_observed_at").ifEmpty { o.optString("observed_on") }.ifEmpty { o.optString("created_at") }.takeIf { it != "null" }), o.optString("uri"), null,
            jo("grupo" to t.opt("iconic_taxon_name"), "foto" to foto))
    }
}

class Mundo(val n: Nucleo) {
    companion object {
        const val INTERVALO_MIN = 30
        private val TEMAS = mapOf(
            "sucesos" to listOf("terremoto", "sismo", "seismo", "temblor", "incendio", "volcan", "erupcion", "inundacion", "desastre", "tsunami", "catastrofe"),
            "movimiento" to listOf("vuelo", "avion", "aviones", "aeronave", "barco", "buque", "trafico aereo", "trafico maritimo", "bicicleta compartida"),
            "clima" to listOf("tiempo hace", "temperatura", "lluvia", "huracan", "ciclon", "tormenta", "calidad del aire", "clima"),
            "espacio" to listOf("satelite", "lanzamiento", "cohete", "estacion espacial", "orbita"),
            "noticias" to listOf("noticia", "titular", "conflicto", "guerra", "protesta", "que pasa en", "que esta pasando", "actualidad"),
            "mercados" to listOf("bolsa", "indice", "bitcoin", "cripto", "tipos de interes", "curva de tipos", "calendario economico", "resultados empresariales", "sector"),
            "audio" to listOf("radio", "emisora"), "camaras" to listOf("camara de trafico", "camaras de trafico"),
            "naturaleza" to listOf("avistamiento", "fauna", "especie"))
        private val GDELT_MU = Any()
        @Volatile private var gdeltUltima = 0.0
        private const val GDELT_PAUSA = 5.5
        private const val GDELT = "https://api.gdeltproject.org/api/v2/doc/doc"
    }

    private val log = Log("mundo")
    private val db: Sql by lazy {
        n.plataforma.abrirSql(File(n.plataforma.datos, "mundo").apply { mkdirs() }.let { File(it, "mundo.db") }).also { s ->
            s.ejecutar("CREATE TABLE IF NOT EXISTS registros (fuente TEXT NOT NULL, uid TEXT NOT NULL, categoria TEXT NOT NULL, pais TEXT NOT NULL DEFAULT '', " +
                "titulo TEXT NOT NULL, detalle TEXT DEFAULT '', lat REAL, lon REAL, ts REAL, url TEXT DEFAULT '', valor REAL, datos TEXT DEFAULT '{}', recibido REAL NOT NULL, " +
                "PRIMARY KEY (fuente, uid))")
            s.ejecutar("CREATE INDEX IF NOT EXISTS ix_reg_cat_pais ON registros(categoria, pais)")
            s.ejecutar("CREATE INDEX IF NOT EXISTS ix_reg_pais ON registros(pais)")
            s.ejecutar("CREATE TABLE IF NOT EXISTS estado (fuente TEXT PRIMARY KEY, ultimo REAL, ultimo_ok REAL, registros INTEGER DEFAULT 0, error TEXT DEFAULT '', " +
                "ms REAL DEFAULT 0, fallos INTEGER DEFAULT 0, avisos TEXT DEFAULT '')")
        }
    }
    private val mu = Any()
    private val enCurso = HashSet<String>()
    private val grupo = Executors.newFixedThreadPool(3) { r -> Thread(r, "mundo").apply { isDaemon = true } }
    @Volatile private var sinRedHasta = 0.0
    @Volatile private var fallosRed = 0
    @Volatile private var hilo: Thread? = null

    fun cfg(k: String): Any? = n.config.obtener("mundo.$k")?.takeIf { it != JSONObject.NULL }
    fun activo() = n.config.bool("mundo.activo", true)
    private fun ahora() = System.currentTimeMillis() / 1000.0

    fun paisesInteres(): List<String> {
        val out = ArrayList<String>()
        for (x in n.config.lista("mundo.paises").textos()) { val c = Paises.codigo(x); if (c.isNotEmpty() && c !in out) out.add(c) }
        return out.ifEmpty { listOf("ES") }
    }

    // ------------------------------------------------------------ fuentes
    private fun gdelt(ctx: CtxMundo, consulta: String, tema: String, nmax: Int = 75, plazo: String = "6h"): List<JSONObject> {
        val params = mapOf("query" to consulta, "mode" to "artlist", "format" to "json", "maxrecords" to "$nmax", "timespan" to plazo, "sort" to "datedesc")
        // una consulta cada 5,5 s entre todas las fuentes; si aun asi contesta 429, el freno lo deja en pausa
        // (1, 2, 4... min) y las siguientes fuentes de GDELT ni lo intentan hasta que pase
        synchronized(GDELT_MU) {
            Red.Freno.comprobar(GDELT)
            val espera = gdeltUltima + GDELT_PAUSA - ahora()
            if (espera > 0) Thread.sleep((espera * 1000).toLong())
            try { return Fuentes.leerGdelt(ctx.obj(GDELT, params), tema) }
            finally { gdeltUltima = ahora() }
        }
    }

    private fun lugares(ctx: CtxMundo): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (x in n.config.lista("mundo.lugares").objetos()) {
            val lat = Fuentes.num(x.opt("lat")) ?: continue; val lon = Fuentes.num(x.opt("lon")) ?: continue
            out.add(jo("nombre" to x.optString("nombre").ifEmpty { "$lat,$lon" }, "lat" to lat, "lon" to lon, "pais" to Paises.paisDe(lat, lon)))
        }
        val ciudades = n.recursoJson("datos/ciudades.json") as? JSONArray ?: JSONArray()
        val interes = ctx.paisesInteres()
        for (i in 0 until ciudades.length()) {
            val c = ciudades.optJSONArray(i) ?: continue; if (c.length() < 5) continue
            val pais = Paises.codigo(c.optString(2))
            if (pais in interes && out.count { it.optString("pais") == pais } < 3) out.add(jo("nombre" to c.optString(0), "lat" to c.getDouble(3), "lon" to c.getDouble(4), "pais" to pais))
        }
        return out.take(40)
    }

    private fun conAvisos(nombre: String, ctx: CtxMundo, f: () -> List<JSONObject>): List<JSONObject> = try { f() } catch (e: Exception) { ctx.aviso("$nombre: ${e.message}"); emptyList() }

    private fun deMercados(f: (CtxMundo, Mercados) -> List<JSONObject>): (CtxMundo) -> List<JSONObject> = { ctx -> f(ctx, n.mesa.mercados) }

    private fun rr(uid: Any?, titulo: String, detalle: String = "", pais: String = "", ts: Double? = null, url: String = "", valor: Double? = null, datos: JSONObject = JSONObject()) =
        Fuentes.r(uid, titulo, detalle, pais, null, null, ts ?: ahora(), url, valor, datos)

    private fun fmt(v: Double, d: Int = 2) = "%,.${d}f".format(java.util.Locale.ROOT, v)
    private fun signo(v: Double) = "%+.2f".format(java.util.Locale.ROOT, v)

    val fuentes: Map<String, FuenteMundo> by lazy {
        listOf(
            FuenteMundo("sismos", "Terremotos de las últimas 24 horas", "sucesos", 300, 60, "USGS", "Terremotos de magnitud 2,5 o más en todo el mundo") { ctx ->
                val umbral = if ((Fuentes.num(ctx.cfg("sismos_magnitud_min")) ?: 2.5) < 4.5) "2.5" else "4.5"
                Fuentes.leerSismos(ctx.obj("https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/${umbral}_day.geojson")) },
            FuenteMundo("eventos_naturales", "Incendios, volcanes y tormentas en curso", "sucesos", 1800, 600, "NASA EONET", "Sucesos naturales abiertos que sigue la NASA") { ctx ->
                Fuentes.leerEonet(ctx.obj("https://eonet.gsfc.nasa.gov/api/v3/events?status=open&days=20&limit=300")) },
            FuenteMundo("desastres", "Alertas de desastres", "sucesos", 900, 300, "GDACS (ONU y Comisión Europea)",
                "Alertas verdes, naranjas y rojas de terremotos, ciclones, inundaciones, volcanes y sequías") { ctx ->
                // la API JSON (sin «TS» en eventlist: con el contesta 204 vacio); el RSS (www.gdacs.org/xml/rss.xml) lo tapa un antibot que devuelve JavaScript
                val hoy = java.time.LocalDate.now(ZoneOffset.UTC)
                val api = try {
                    Fuentes.leerGdacsApi(ctx.obj("https://www.gdacs.org/gdacsapi/api/events/geteventlist/SEARCH", mapOf("eventlist" to "EQ;TC;FL;VO;DR;WF",
                        "alertlevel" to "Green;Orange;Red", "fromDate" to hoy.minusDays(10).toString(), "toDate" to hoy.plusDays(1).toString())))
                } catch (e: Exception) { ctx.aviso("API de GDACS: ${e.message}"); null }
                if (api != null) return@FuenteMundo api
                val t = ctx.texto("https://www.gdacs.org/xml/rss.xml"); val out = Fuentes.leerGdacs(t)
                if (out.isEmpty() && "<rss" !in t.take(2000)) throw RuntimeException("GDACS no responde: su API ha fallado (${ctx.avisos.lastOrNull() ?: "?"}) y el RSS devuelve una página antibot")
                out },
            FuenteMundo("perimetros_incendio", "Perímetros de incendios de Estados Unidos", "sucesos", 3600, 900, "WFIGS / NIFC",
                "Superficie quemada y contención de los incendios activos", activa = false) { ctx ->
                Fuentes.leerPerimetros(ctx.obj("https://services3.arcgis.com/T4QMspbfLg3qTGWY/arcgis/rest/services/WFIGS_Interagency_Perimeters_Current/FeatureServer/0/query",
                    mapOf("where" to "1=1", "outFields" to "*", "returnGeometry" to "false", "resultRecordCount" to "400", "f" to "json"))) },
            FuenteMundo("focos_fuego", "Focos de fuego detectados por satélite", "sucesos", 3600, 900, "NASA FIRMS",
                "Detecciones VIIRS de las últimas 24 horas agrupadas por país", clave = "firms", peso = "pesada") { ctx ->
                Fuentes.leerFirms(ctx.texto("https://firms.modaps.eosdis.nasa.gov/api/area/csv/${ctx.clave("firms")}/VIIRS_SNPP_NRT/world/1")) },
            FuenteMundo("vuelos", "Aviones en vuelo por país", "movimiento", 1800, 900, "OpenSky Network",
                "Cuántos aviones hay sobre cada país y los que emiten un código de emergencia", peso = "pesada") { ctx ->
                Fuentes.leerVuelos(ctx.obj("https://opensky-network.org/api/states/all", topeMb = 24.0, espera = 40)) },
            FuenteMundo("vuelos_militares", "Aeronaves militares con transpondedor", "movimiento", 600, 120, "adsb.lol",
                "Aeronaves militares que emiten su posición por ADS-B", peso = "media") { ctx -> Fuentes.leerMilitares(ctx.obj("https://api.adsb.lol/v2/mil")) },
            FuenteMundo("buques", "Barcos por país", "movimiento", 1800, 600, "AISStream", "Muestra del tráfico marítimo mundial agrupada por país",
                clave = "aisstream", peso = "media", activa = false) { ctx -> ctx.clave("aisstream"); throw RuntimeException("el flujo de AISStream aún no está en la app Kotlin (sí en el escritorio)") },
            FuenteMundo("bicis", "Bicicleta y patinete compartidos", "movimiento", 86400, 3600, "MobilityData GBFS",
                "Sistemas de cada país y, de los que elijas en mundo.gbfs_sistemas, las bicicletas libres") { ctx ->
                val texto = ctx.texto("https://raw.githubusercontent.com/MobilityData/gbfs/master/systems.csv")
                val out = ArrayList(Fuentes.leerGbfsSistemas(texto))
                val quiero = n.config.lista("mundo.gbfs_sistemas").textos().map { it.lowercase() }.toSet()
                if (quiero.isNotEmpty()) for (f in Fuentes.leerCsv(texto)) {
                    val sid = (f["System ID"] ?: "").lowercase(); val auto = f["Auto-Discovery URL"] ?: ""
                    if (sid !in quiero || auto.isEmpty()) continue
                    try {
                        val ind = ctx.obj(auto).optJSONObject("data") ?: JSONObject()
                        val feeds = ind.optJSONArray("feeds") ?: ind.keys().asSequence().firstNotNullOfOrNull { ind.optJSONObject(it)?.optJSONArray("feeds") } ?: JSONArray()
                        val url = feeds.objetos().first { it.optString("name") == "station_status" }.getString("url")
                        Fuentes.leerGbfsEstado(f["Name"] ?: sid, Paises.codigo(f["Country Code"] ?: ""), ctx.obj(url), sid)?.let { out.add(0, it) }
                    } catch (e: Exception) { ctx.aviso("GBFS $sid: ${e.message}") }
                }
                out },
            FuenteMundo("ciclones", "Ciclones tropicales activos", "clima", 1800, 600, "NOAA NHC / CPHC",
                "Posición, viento y presión de los ciclones del Atlántico y del Pacífico norte") { ctx -> Fuentes.leerCiclones(ctx.obj("https://www.nhc.noaa.gov/CurrentStorms.json")) },
            FuenteMundo("tiempo", "Tiempo y calidad del aire", "clima", 1800, 600, "Open-Meteo",
                "Tiempo actual y calidad del aire de las ciudades de tus países de interés y de tus lugares") { ctx ->
                val ls = lugares(ctx); if (ls.isEmpty()) return@FuenteMundo emptyList()
                val lat = ls.joinToString(",") { "%.3f".format(java.util.Locale.ROOT, it.getDouble("lat")) }
                val lon = ls.joinToString(",") { "%.3f".format(java.util.Locale.ROOT, it.getDouble("lon")) }
                val datos = ctx.json("https://api.open-meteo.com/v1/forecast", mapOf("latitude" to lat, "longitude" to lon, "timezone" to "UTC",
                    "current" to "temperature_2m,relative_humidity_2m,precipitation,weather_code,wind_speed_10m"))
                val aire = try { ctx.json("https://air-quality-api.open-meteo.com/v1/air-quality", mapOf("latitude" to lat, "longitude" to lon, "current" to "european_aqi,pm10,pm2_5", "timezone" to "UTC")) }
                catch (e: Exception) { ctx.aviso("calidad del aire: ${e.message}"); null }
                Fuentes.leerTiempo(ls, datos, aire) },
            FuenteMundo("satelites", "Satélites en órbita", "espacio", 43200, 7200, "CelesTrak",
                "Recuento por clase y elementos orbitales de estaciones y lanzamientos recientes", peso = "media") { ctx ->
                val grupos = n.config.lista("mundo.satelites_grupos").textos().ifEmpty { Fuentes.GRUPOS_SAT.keys.toList() }
                val out = ArrayList<JSONObject>()
                for (gr in grupos) out += conAvisos("satelites $gr", ctx) { Fuentes.leerSatelites(gr, ctx.arr("https://celestrak.org/NORAD/elements/gp.php", mapOf("GROUP" to gr, "FORMAT" to "json"))) }
                if (out.isEmpty()) throw RuntimeException("CelesTrak no ha devuelto ningún grupo")
                out },
            FuenteMundo("lanzamientos", "Próximos lanzamientos espaciales", "espacio", 3600, 900, "Launch Library 2",
                "Los próximos lanzamientos con su base, cohete y misión") { ctx ->
                Fuentes.leerLanzamientos(ctx.obj("https://ll.thespacedevs.com/2.2.0/launch/upcoming/", mapOf("limit" to "25", "mode" to "normal"))) },
            FuenteMundo("conflictos", "Noticias de conflictos", "noticias", 900, 300, "GDELT",
                "Titulares de las últimas horas sobre conflictos y protestas, por país nombrado", acumula = true) { ctx ->
                gdelt(ctx, "(conflict OR airstrike OR \"military attack\" OR ceasefire OR protest OR coup)", "conflictos") },
            FuenteMundo("noticias_pais", "Noticias de tus países", "noticias", 1800, 600, "GDELT", "Titulares recientes de los medios de cada país de interés", acumula = true) { ctx ->
                // una sola consulta con todos los paises (antes una por pais: 8 seguidas acababan en 429)
                val interes = ctx.paisesInteres().take(8)
                val nombres = interes.associateBy { Paises.nombre(it, "en").lowercase().replace(" ", "") }
                val consulta = nombres.keys.joinToString(" OR ") { "sourcecountry:$it" }.let { if (nombres.size > 1) "($it)" else it }
                val porPais = HashMap<String, Int>()
                gdelt(ctx, consulta, "local", 250, "12h").mapNotNull { x ->
                    val p = x.optJSONObject("datos")?.optString("pais_del_medio").orEmpty().takeIf { it in interes } ?: interes.singleOrNull() ?: return@mapNotNull null
                    if ((porPais[p] ?: 0) >= 30) return@mapNotNull null
                    porPais[p] = (porPais[p] ?: 0) + 1; x.put("pais", p)
                } },
            FuenteMundo("camaras", "Cámaras públicas de tráfico", "camaras", 21600, 3600, "TfL y Fintraffic",
                "Cámaras de Londres y de las carreteras de Finlandia con el enlace a su imagen", peso = "media", activa = false) { ctx ->
                val out = ArrayList<JSONObject>(); val fallos = ArrayList<String>(); val cab = mapOf("Digitraffic-User" to "AgenteIA")
                try { out += Fuentes.leerCamarasTfl(ctx.arr("https://api.tfl.gov.uk/Place/Type/JamCam", topeMb = 20.0, cabeceras = cab)) } catch (e: Exception) { fallos.add("TfL: ${e.message}"); ctx.aviso("cámaras TfL: ${e.message}") }
                try { out += Fuentes.leerCamarasFi(ctx.obj("https://tie.digitraffic.fi/api/weathercam/v1/stations", topeMb = 20.0, cabeceras = cab)) } catch (e: Exception) { fallos.add("Fintraffic: ${e.message}"); ctx.aviso("cámaras Fintraffic: ${e.message}") }
                if (out.isEmpty() && fallos.isNotEmpty()) throw RuntimeException(fallos.joinToString("; "))
                out },
            FuenteMundo("radio", "Emisoras de radio del mundo", "audio", 86400, 3600, "Radio Browser",
                "Las emisoras más escuchadas del mundo y de tus países, con su enlace", peso = "media") { ctx ->
                val base = "https://de1.api.radio-browser.info/json/stations/search"
                val comun = mapOf("order" to "clickcount", "reverse" to "true", "hidebroken" to "true")
                val out = ArrayList(Fuentes.leerRadio(ctx.arr(base, comun + ("limit" to "150")))); val vistos = out.map { it.getString("uid") }.toMutableSet()
                for (p in ctx.paisesInteres().take(6)) for (x in conAvisos("radio $p", ctx) { Fuentes.leerRadio(ctx.arr(base, comun + mapOf("limit" to "40", "countrycode" to p))) })
                    if (vistos.add(x.getString("uid"))) out.add(x)
                out },
            FuenteMundo("fauna", "Avistamientos de fauna y flora", "naturaleza", 3600, 600, "iNaturalist", "Observaciones recientes verificadas, con foto") { ctx ->
                Fuentes.leerFauna(ctx.obj("https://api.inaturalist.org/v1/observations", mapOf("order" to "desc", "order_by" to "created_at", "per_page" to "100",
                    "quality_grade" to "research", "photos" to "true", "geo" to "true", "locale" to "es", "geoprivacy" to "open"))) },
            FuenteMundo("indices", "Índices, materias primas y divisas", "mercados", 300, 60, "Yahoo Finance, Stooq y otros",
                "Cotización de los valores de mundo.mercados.simbolos", obtener = deMercados { ctx, m ->
                    val sims = n.config.lista("mundo.mercados_simbolos").textos().ifEmpty { Mercados.SIMBOLOS_FABRICA }
                    val out = ArrayList<JSONObject>()
                    for (s in sims.take(40)) {
                        val q = try { m.cotizacion(s) } catch (e: Exception) { ctx.aviso("$s: ${e.message}"); continue }
                        val nombre = Mercados.INDICES[s]?.first ?: q.optString("nombre").ifEmpty { s }
                        val cambio = Fuentes.num(q.opt("cambio_pct"))
                        out.add(rr(s, "$nombre ($s): ${fmt(q.optDouble("precio", 0.0))} ${q.optString("divisa")}".trim() + (cambio?.let { ", ${signo(it)} % hoy" } ?: ""),
                            "Fuente: ${q.optString("fuente")}", q.optString("pais").ifEmpty { Mercados.paisDeSimbolo(s) }, valor = cambio,
                            datos = jo("precio" to q.opt("precio"), "cambio_pct" to q.opt("cambio_pct"), "divisa" to q.opt("divisa"), "volumen" to q.opt("volumen"), "fuente" to q.opt("fuente"))))
                    }
                    if (out.isEmpty()) throw SinDatos("ninguna cotización disponible")
                    out }),
            FuenteMundo("cripto", "Criptomonedas", "mercados", 300, 60, "CoinGecko y Binance", "Las principales criptomonedas y la dominancia de Bitcoin y Ether",
                obtener = deMercados { _, m ->
                    val c = m.cripto(40); val out = ArrayList<JSONObject>()
                    val dom = c.optJSONObject("dominancia") ?: JSONObject()
                    if (dom.length() > 0) out.add(rr("dominancia", "Dominancia: Bitcoin ${dom.opt("btc_pct")} %, Ether ${dom.opt("eth_pct")} %", valor = Fuentes.num(dom.opt("btc_pct")), datos = dom))
                    for (x in c.getJSONArray("monedas").objetos()) {
                        val p = Fuentes.num(x.opt("precio_usd")) ?: continue; val cambio = Fuentes.num(x.opt("cambio_24h_pct"))
                        out.add(rr(x.optString("simbolo"), "${x.optString("nombre")} (${x.optString("simbolo")}): ${"%.4g".format(java.util.Locale.ROOT, p)} USD" + (cambio?.let { ", ${signo(it)} % en 24 h" } ?: ""),
                            "Fuente: ${c.optString("fuente")}", valor = cambio, datos = x))
                    }
                    out }),
            FuenteMundo("macro", "Tipos de interés y volatilidad", "mercados", 21600, 3600, "FRED (Reserva Federal)", "Curva de tipos del Tesoro de Estados Unidos y VIX",
                obtener = deMercados { _, m ->
                    val d = m.macro()
                    val out = ArrayList(d.getJSONArray("curva").objetos().map { c -> rr(c.optString("plazo"), "Bono de Estados Unidos a ${c.optString("plazo")}: ${c.opt("tipo_pct")} %",
                        "Dato del ${c.optString("fecha")}", "US", url = "https://fred.stlouisfed.org/", valor = Fuentes.num(c.opt("tipo_pct")), datos = c) })
                    Fuentes.num(d.opt("diferencial_10a_2a"))?.let { out.add(0, rr("diferencial", "Diferencial 10 años - 2 años: $it puntos" + (if (d.optBoolean("curva_invertida")) " (curva invertida)" else ""), pais = "US", valor = it)) }
                    Fuentes.num(d.opt("vix"))?.let { out.add(0, rr("vix", "Índice de volatilidad VIX: $it", pais = "US", valor = it)) }
                    out }),
            FuenteMundo("calendario_economico", "Calendario económico", "mercados", 3600, 900, "Forex Factory", "Datos de la semana con previsión, dato anterior e importancia",
                obtener = deMercados { _, m ->
                    m.calendario().filter { it.optString("importancia") != "baja" }.map { e ->
                        val pais = e.optString("pais")
                        rr("${e.opt("ts")}-${e.optString("moneda")}-${e.optString("dato")}", "${e.optString("dato")} (${if (pais.isNotEmpty()) Paises.nombre(pais) else e.optString("moneda")}, importancia ${e.optString("importancia")})",
                            listOf("previsión" to "prevision", "anterior" to "anterior", "real" to "real").mapNotNull { (et, k) -> e.optString(k).takeIf { it.isNotEmpty() }?.let { "$et $it" } }.joinToString(", "),
                            pais, Fuentes.num(e.opt("ts")), valor = mapOf("alta" to 3.0, "media" to 2.0)[e.optString("importancia")] ?: 1.0, datos = e)
                    } }),
            FuenteMundo("noticias_mercado", "Noticias de mercado", "mercados", 900, 300, "Yahoo Finance y Google Noticias", "Titulares de los valores seguidos y del mercado",
                acumula = true, obtener = deMercados { ctx, m ->
                    val out = ArrayList<JSONObject>()
                    for (s in listOf("") + n.config.lista("mundo.mercados_noticias").textos().filter { it.isNotEmpty() }.take(6)) try {
                        for (x in m.noticias(s, 15)) {
                            val nombrados = Paises.enTexto(x.optString("titulo"))
                            out.add(rr(x.optString("url").ifEmpty { x.optString("titulo") }, x.optString("titulo"), (if (s.isNotEmpty()) "$s · " else "") + x.optString("medio"),
                                nombrados.firstOrNull() ?: if (s.isNotEmpty()) Mercados.paisDeSimbolo(s) else "", Fuentes.num(x.opt("ts")), x.optString("url"), datos = jo("simbolo" to s)))
                        }
                    } catch (e: Exception) { ctx.aviso("noticias ${s.ifEmpty { "mercado" }}: ${e.message}") }
                    if (out.isEmpty()) throw SinDatos("sin noticias")
                    out }),
            FuenteMundo("sectores", "Sectores de la bolsa", "mercados", 900, 300, "TradingView", "Cómo va cada sector en los mercados elegidos",
                obtener = deMercados { ctx, m ->
                    val out = ArrayList<JSONObject>()
                    for (p in (listOf("US") + ctx.paisesInteres().filter { it in Mercados.MERCADOS_TV && it != "US" }).take(4)) try {
                        for (s in m.sectores(Mercados.MERCADOS_TV.getValue(p))) {
                            val c = s.optDouble("cambio_pct", 0.0)
                            out.add(rr("$p-${s.optString("sector")}", "Sector ${s.optString("sector")} en ${Paises.nombre(p)}: ${signo(c)} % hoy",
                                "${s.opt("valores")} valores; mejor ${s.opt("mejor")}, peor ${s.opt("peor")}", p, valor = c, datos = s))
                        }
                    } catch (e: Exception) { ctx.aviso("sectores $p: ${e.message}") }
                    if (out.isEmpty()) throw SinDatos("sin sectores")
                    out }),
            FuenteMundo("resultados", "Resultados empresariales del día", "mercados", 21600, 3600, "Nasdaq", "Empresas que publican resultados hoy, con el beneficio por acción esperado",
                obtener = deMercados { _, m ->
                    m.resultadosDia().objetos().take(120).mapNotNull { f ->
                        val sym = f.optString("symbol").ifEmpty { f.optString("Symbol") }; if (sym.isEmpty()) return@mapNotNull null
                        rr(sym, "Resultados de ${f.optString("name").ifEmpty { f.optString("Company Name") }.ifEmpty { sym }} ($sym)",
                            f.keys().asSequence().filter { it !in setOf("symbol", "name", "Symbol", "Company Name") }.joinToString(", ") { "$it: ${f.opt(it)}" }.take(300),
                            "US", url = "https://www.nasdaq.com/market-activity/stocks/${sym.lowercase()}/earnings", valor = Fuentes.num(f.opt("marketCap") ?: f.opt("Market Cap")), datos = f)
                    } }),
            FuenteMundo("alertas_bolsa", "Alertas de bolsa", "mercados", 300, 60, "Agente IA", "Las alertas de precio e indicadores que has creado, cuando se cumplen",
                acumula = true) { _ ->
                n.mesa.seguimiento.evaluar().map { a ->
                    val cond = a.getJSONArray("condiciones").objetos().joinToString(", ") { "${it.optString("campo")} ${it.optString("op")} ${it.opt("valor")}" }
                    val vals = a.optJSONObject("valores") ?: JSONObject()
                    rr("alerta-${a.opt("id")}-${a.optDouble("ultima").toLong()}", "Alerta de ${a.optString("simbolo")}: $cond",
                        a.optString("nota") + " Valores: " + vals.keys().asSequence().joinToString(", ") { "$it ${vals.opt(it)}" }, Mercados.paisDeSimbolo(a.optString("simbolo")),
                        Fuentes.num(a.opt("ultima")), valor = 3.0, datos = a)
                } },
        ).associateBy { it.id }
    }

    // ------------------------------------------------------------ ajustes
    private fun esMovil() = n.plataforma.javaClass.simpleName != "PlataformaPc"

    fun ajustes(f: FuenteMundo): JSONObject {
        val propio = n.config.obj("mundo.fuentes").optJSONObject(f.id) ?: JSONObject()
        val activa = if (propio.has("activa") && !propio.isNull("activa")) propio.optBoolean("activa") else f.activa && !(f.peso == "pesada" && esMovil())
        val base = Fuentes.num(propio.opt("intervalo_s"))?.takeIf { it > 0 } ?: f.intervaloS.toDouble()
        val factor = (Fuentes.num(cfg("factor")) ?: 1.0).coerceIn(0.1, 20.0)
        val conClave = f.clave.isEmpty() || n.config.obj("mundo.claves").optString(f.clave).isNotBlank()
        return jo("activa" to activa, "intervalo_s" to max(max(f.minimoS, INTERVALO_MIN).toDouble(), base * factor).toInt(), "intervalo_base_s" to base.toInt(), "con_clave" to conClave)
    }

    fun configurar(c: JSONObject): JSONObject {
        if (c.has("activo")) n.config.poner("mundo.activo", c.optBoolean("activo"), false)
        if (c.has("contexto")) n.config.poner("mundo.contexto", c.optBoolean("contexto"), false)
        if (c.has("factor")) n.config.poner("mundo.factor", c.optDouble("factor", 1.0).coerceIn(0.1, 20.0), false)
        if (c.has("retencion_h")) n.config.poner("mundo.retencion_h", c.optInt("retencion_h", 48).coerceIn(1, 720), false)
        if (c.has("paises")) {
            val crudo: List<String> = when (val v = c.opt("paises")) { is JSONArray -> v.textos(); else -> v.toString().replace(";", ",").split(",") }
            val l = ArrayList<String>(); for (x in crudo) { val k = Paises.codigo(x.trim()); if (k.isNotEmpty() && k !in l) l.add(k) }
            n.config.poner("mundo.paises", JSONArray(l.take(25)), false)
        }
        c.optJSONObject("claves")?.let { cl ->
            val claves = JSONObject(n.config.obj("mundo.claves").toString()); val validas = fuentes.values.map { it.clave }.filter { it.isNotEmpty() }.toSet()
            for (k in cl.keys()) if (k in validas && "•" !in cl.optString(k)) claves.put(k, cl.optString(k).trim().take(200))
            n.config.poner("mundo.claves", claves, false)
        }
        c.optJSONObject("fuentes")?.let { fs ->
            val actual = JSONObject(n.config.obj("mundo.fuentes").toString())
            for (fid in fs.keys()) {
                val f = fuentes[fid] ?: continue; val cc = fs.optJSONObject(fid) ?: continue
                val propio = actual.optJSONObject(fid) ?: JSONObject().also { actual.put(fid, it) }
                if (cc.has("activa")) propio.put("activa", cc.optBoolean("activa"))
                Fuentes.num(cc.opt("intervalo_s"))?.let { propio.put("intervalo_s", max(max(f.minimoS, INTERVALO_MIN).toDouble(), min(7 * 86400.0, it)).toInt()) }
            }
            n.config.poner("mundo.fuentes", actual, false)
        }
        n.config.guardar()
        return estado()
    }

    // ------------------------------------------------------------ actualizar
    private fun filaEstado(fid: String): Map<String, Any?> = db.uno("SELECT * FROM estado WHERE fuente=?", fid)
        ?: mapOf("fuente" to fid, "ultimo" to null, "ultimo_ok" to null, "registros" to 0L, "error" to "", "ms" to 0.0, "fallos" to 0L, "avisos" to "")

    fun actualizar(fid: String): JSONObject {
        val f = fuentes[fid] ?: throw NoSuchElementException("fuente desconocida: $fid")
        synchronized(mu) { if (fid in enCurso) return fila(filaEstado(fid)).put("en_curso", true); enCurso.add(fid) }
        val t0 = ahora(); val ctx = CtxMundo(this, f)
        var error = ""; var registros: List<JSONObject>? = null
        try { registros = f.obtener(ctx) }
        catch (e: SinClave) { error = e.message ?: "falta la clave" }
        catch (e: Exception) { error = "${e.javaClass.simpleName}: ${e.message}".take(300) }
        finally { synchronized(mu) { enCurso.remove(fid) } }
        val ms = redondeo((ahora() - t0) * 1000, 1); val previo = filaEstado(fid); val avisos = ctx.avisos.joinToString("; ").take(500)
        if (registros != null) {
            val nreg = guardar(f, registros)
            db.ejecutar("INSERT OR REPLACE INTO estado(fuente, ultimo, ultimo_ok, registros, error, ms, fallos, avisos) VALUES(?,?,?,?,?,?,0,?)", fid, t0, t0, nreg, "", ms, avisos)
            fallosRed = 0
        } else {
            db.ejecutar("INSERT OR REPLACE INTO estado(fuente, ultimo, ultimo_ok, registros, error, ms, fallos, avisos) VALUES(?,?,?,?,?,?,?,?)",
                fid, t0, previo["ultimo_ok"], previo["registros"] ?: 0L, error, ms, previo.ent("fallos") + 1, avisos)
            if (listOf("UnknownHost", "ConnectException", "NoRouteToHost", "Network is unreachable").any { it in error }) {
                fallosRed++; if (fallosRed >= 3) sinRedHasta = ahora() + 300
            }
            // al registro solo el primer fallo o un error distinto: los reintentos iguales y las pausas del freno no
            if (previo.txt("error") != error && "en pausa" !in error) log.info("Fuente $fid: $error")
        }
        val est = filaEstado(fid)
        try { n.difundir(jo("type" to "mundo", "fuente" to fid, "registros" to est["registros"], "error" to est["error"])) } catch (_: Exception) {}
        return fila(est)
    }

    private fun guardar(f: FuenteMundo, registros: List<JSONObject>): Long {
        val ya = ahora(); val tope = (Fuentes.num(cfg("max_por_fuente")) ?: 1500.0).toInt()
        val vistos = HashSet<String>()
        val filas = registros.take(tope).mapNotNull { r ->
            val uid = r.optString("uid").ifEmpty { r.optString("titulo") }.take(300); val titulo = r.optString("titulo").trim()
            if (uid.isEmpty() || titulo.isEmpty() || !vistos.add(uid)) return@mapNotNull null
            fun nul(k: String) = r.opt(k)?.takeIf { it != JSONObject.NULL }?.let { Fuentes.num(it) }
            arrayOf<Any?>(f.id, uid, f.categoria, r.optString("pais").uppercase().take(2), titulo.take(300), r.optString("detalle").take(600), nul("lat"), nul("lon"),
                nul("ts") ?: ya, r.optString("url").take(500), nul("valor"), (r.optJSONObject("datos") ?: JSONObject()).toString().take(4000), ya)
        }
        return db.transaccion {
            if (f.acumula) {
                db.ejecutar("DELETE FROM registros WHERE fuente=? AND recibido<?", f.id, ya - (Fuentes.num(cfg("retencion_h")) ?: 48.0) * 3600)
                val existentes = db.consulta("SELECT uid FROM registros WHERE fuente=?", f.id).map { it.txt("uid") }.toHashSet()
                for (x in filas) {
                    if (x[1] in existentes) db.ejecutar("UPDATE registros SET titulo=?, detalle=?, pais=?, valor=?, datos=? WHERE fuente=? AND uid=?", x[4], x[5], x[3], x[10], x[11], f.id, x[1])
                    else db.ejecutar("INSERT OR REPLACE INTO registros VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)", *x)
                }
            } else {
                db.ejecutar("DELETE FROM registros WHERE fuente=?", f.id)
                for (x in filas) db.ejecutar("INSERT OR REPLACE INTO registros VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)", *x)
            }
            db.uno("SELECT COUNT(*) n FROM registros WHERE fuente=?", f.id)?.ent("n") ?: 0L
        }
    }

    fun pendientes(): List<String> {
        val ya = ahora()
        if (!activo() || ya < sinRedHasta) return emptyList()
        return fuentes.values.filter { f ->
            val a = ajustes(f)
            if (!a.getBoolean("activa") || !a.getBoolean("con_clave") || synchronized(mu) { f.id in enCurso }) return@filter false
            val e = filaEstado(f.id); var espera = a.getInt("intervalo_s").toDouble()
            val fallos = e.ent("fallos"); if (fallos > 0) espera = min(3600.0, max(espera, 60.0 * 2.0.pow(min(6L, fallos).toDouble())))
            e["ultimo"] == null || ya - e.num("ultimo") >= espera
        }.map { it.id }
    }

    fun ciclo(): List<String> { if (parado) return emptyList(); val ids = pendientes(); ids.forEach { fid -> grupo.submit { try { actualizar(fid) } catch (e: Exception) { log.aviso("$fid: ${e.message}") } } }; return ids }

    @Volatile private var parado = false

    /** Para el planificador y las peticiones en curso (al reiniciar el nucleo no deben quedar dos Mundos pidiendo). */
    fun parar() {
        parado = true
        hilo?.interrupt(); hilo = null
        grupo.shutdownNow()
    }

    fun iniciar(retrasoS: Double = 25.0) {
        if (hilo != null || parado) return
        hilo = Thread({
            try {
                Thread.sleep((retrasoS * 1000).toLong())
                while (!parado) { try { ciclo() } catch (e: Exception) { log.aviso("Planificador de Mundo: ${e.message}") }; Thread.sleep(10_000) }
            } catch (_: InterruptedException) {}
        }, "mundo-planificador").apply { isDaemon = true; start() }
    }

    // ------------------------------------------------------------ consulta
    private fun fechaTexto(ts: Double) = Instant.ofEpochSecond(ts.toLong()).toString().take(16).replace("T", " ") + " UTC"

    private fun publico(r: Map<String, Any?>, corto: Boolean = false): JSONObject {
        val pais = r.txt("pais")
        val d = jo("categoria" to r["categoria"], "fuente" to r["fuente"], "pais" to pais, "pais_nombre" to (if (pais.isNotEmpty()) Paises.nombre(pais) else ""),
            "titulo" to r["titulo"], "detalle" to r["detalle"], "fecha" to ((r["ts"] as? Number)?.let { fechaTexto(it.toDouble()) } ?: ""), "url" to r["url"])
        if (!corto) {
            d.put("lat", r["lat"]).put("lon", r["lon"]).put("valor", r["valor"]).put("ts", r["ts"])
            d.put("datos", try { JSONObject(r.txt("datos").ifEmpty { "{}" }) } catch (_: Exception) { JSONObject() })
        }
        for (k in d.keys().asSequence().toList()) { val v = d.opt(k); if (v == null || v == JSONObject.NULL || v == "" || (v is JSONObject && v.length() == 0)) d.remove(k) }
        return d
    }

    fun categoria(texto: String): String {
        val t = Texto.normalizar(texto).trim()
        if (t in Fuentes.CATEGORIAS) return t
        for ((cid, nombre) in Fuentes.CATEGORIAS) if (t.isNotEmpty() && (t in Texto.normalizar(nombre) || Texto.normalizar(nombre).startsWith(t))) return cid
        return t
    }

    fun consultar(categoria: String = "", pais: String = "", texto: String = "", fuente: String = "", limite: Int = 20, horas: Double = 0.0,
                  orden: String = "reciente", corto: Boolean = false): List<JSONObject> {
        val cond = ArrayList<String>(); val args = ArrayList<Any?>()
        if (categoria.isNotEmpty()) { cond.add("categoria=?"); args.add(categoria(categoria)) }
        if (fuente.isNotEmpty()) { cond.add("fuente=?"); args.add(fuente) }
        if (pais.isNotEmpty()) { val c = Paises.codigo(pais); if (c.isEmpty()) return emptyList(); cond.add("pais=?"); args.add(c) }
        if (horas > 0) { cond.add("ts>=?"); args.add(ahora() - horas * 3600) }
        val palabras = Texto.normalizar(texto).split(Regex("\\s+")).filter { it.isNotEmpty() }.take(6)
        for (p in palabras) { cond.add("(lower(titulo) LIKE ? OR lower(detalle) LIKE ?)"); args.add("%$p%"); args.add("%$p%") }
        val lim = limite.coerceIn(1, 500)
        var filas = db.consulta("SELECT * FROM registros" + (if (cond.isNotEmpty()) " WHERE " + cond.joinToString(" AND ") else "") +
            " ORDER BY " + (if (orden == "valor") "valor DESC, ts DESC" else "ts DESC") + " LIMIT ?", *(args + lim).toTypedArray())
        if (texto.isNotEmpty() && filas.isEmpty() && palabras.isNotEmpty()) {   // titulos con tildes: comparar sin ellas
            filas = db.consulta("SELECT * FROM registros ORDER BY ts DESC LIMIT 4000").filter { r -> palabras.all { it in Texto.normalizar(r.txt("titulo") + " " + r.txt("detalle")) } }.take(lim)
        }
        return filas.map { publico(it, corto) }
    }

    fun resumen(pais: String = "", categoria: String = ""): JSONObject {
        val cond = ArrayList<String>(); val args = ArrayList<Any?>()
        if (pais.isNotEmpty()) { cond.add("pais=?"); args.add(Paises.codigo(pais).ifEmpty { "??" }) }
        if (categoria.isNotEmpty()) { cond.add("categoria=?"); args.add(categoria(categoria)) }
        val donde = if (cond.isNotEmpty()) " WHERE " + cond.joinToString(" AND ") else ""
        val a = args.toTypedArray()
        val porCat = db.consulta("SELECT categoria, COUNT(*) n, MAX(recibido) t FROM registros$donde GROUP BY categoria ORDER BY n DESC", *a)
        val porPais = db.consulta("SELECT pais, COUNT(*) n FROM registros$donde GROUP BY pais ORDER BY n DESC LIMIT 60", *a)
        val tabla = JSONObject()
        for (r in db.consulta("SELECT categoria, pais, COUNT(*) n FROM registros$donde GROUP BY categoria, pais", *a))
            (tabla.optJSONObject(r.txt("categoria")) ?: JSONObject().also { tabla.put(r.txt("categoria"), it) }).put(r.txt("pais"), r.ent("n"))
        val destacados = JSONObject()
        for (r in porCat) {
            val cat = r.txt("categoria")
            val fs = db.consulta("SELECT * FROM registros$donde${if (donde.isNotEmpty()) " AND" else " WHERE"} categoria=? ORDER BY (valor IS NULL), ts DESC LIMIT 60", *(args + cat).toTypedArray())
                .sortedWith(compareBy({ if (cat == "sucesos" || cat == "movimiento") -((it["valor"] as? Number)?.toDouble() ?: 0.0) else 0.0 }, { -((it["ts"] as? Number)?.toDouble() ?: 0.0) }))
            destacados.put(cat, JSONArray(fs.take(4).map { publico(it, true) }))
        }
        return jo("categorias" to JSONArray(porCat.map { jo("id" to it.txt("categoria"), "nombre" to (Fuentes.CATEGORIAS[it.txt("categoria")] ?: it.txt("categoria")),
            "registros" to it.ent("n"), "actualizado" to fechaTexto(it.num("t"))) }),
            "paises" to JSONArray(porPais.map { jo("pais" to it.txt("pais"), "nombre" to Paises.nombre(it.txt("pais")), "registros" to it.ent("n")) }),
            "por_categoria_y_pais" to tabla, "destacados" to destacados, "total" to porCat.sumOf { it.ent("n") })
    }

    fun estado(): JSONObject {
        val ya = ahora()
        val filas = fuentes.values.map { f ->
            val a = ajustes(f); val e = filaEstado(f.id)
            val o = f.publico(); a.keys().forEach { o.put(it, a.get(it)) }
            o.put("ultimo", e["ultimo"] ?: JSONObject.NULL).put("ultimo_ok", e["ultimo_ok"] ?: JSONObject.NULL).put("registros", e.ent("registros"))
                .put("error", e.txt("error")).put("avisos", e.txt("avisos")).put("ms", e.num("ms"))
                .put("hace_s", (e["ultimo_ok"] as? Number)?.let { (ya - it.toDouble()).roundToLong() } ?: JSONObject.NULL)
                .put("en_curso", synchronized(mu) { f.id in enCurso }).put("categoria_nombre", Fuentes.CATEGORIAS[f.categoria] ?: f.categoria)
        }
        val claves = JSONObject(); val cl = n.config.obj("mundo.claves")
        for (k in cl.keys()) { val v = cl.optString(k); claves.put(k, if (v.isNotEmpty()) "••••" + v.takeLast(3) else "") }
        for (f in fuentes.values) if (f.clave.isNotEmpty() && !claves.has(f.clave)) claves.put(f.clave, "")
        return jo("activo" to activo(), "factor" to (Fuentes.num(cfg("factor")) ?: 1.0), "paises" to JSONArray(paisesInteres()),
            "retencion_h" to (Fuentes.num(cfg("retencion_h")) ?: 48.0).toInt(), "contexto" to n.config.bool("mundo.contexto", true), "claves" to claves,
            "fuentes" to JSONArray(filas), "categorias" to JSONObject(Fuentes.CATEGORIAS as Map<*, *>), "sin_red" to (ya < sinRedHasta),
            "total" to (db.uno("SELECT COUNT(*) n FROM registros")?.ent("n") ?: 0L))
    }

    /** Resumen breve para el prompt cuando la pregunta nombra un pais o un tema que las fuentes cubren. */
    fun contextoPara(texto: String, tope: Int = 900): String {
        if (!activo() || !n.config.bool("mundo.contexto", true)) return ""
        val plano = Texto.normalizar(texto)
        val temas = TEMAS.filter { (_, ps) -> ps.any { it in plano } }.keys.toList()
        if (temas.isEmpty()) return ""
        val nombrados = Paises.enTexto(texto).take(2)
        val lineas = ArrayList<String>()
        for (cat in temas.take(2)) for (pais in nombrados.ifEmpty { listOf("") }) {
            for (r in consultar(cat, pais, limite = 4, orden = if (cat == "sucesos" || cat == "movimiento") "valor" else "reciente", corto = true))
                lineas.add("- [${(Fuentes.CATEGORIAS[cat] ?: cat).substringBefore(" (")}" + (r.optString("pais_nombre").takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") +
                    "] ${r.optString("titulo")}" + (r.optString("fecha").takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""))
        }
        if (lineas.isEmpty()) return ""
        return ("Información del mundo recibida de fuentes públicas (para más, usa mundo_consultar o mundo_resumen):\n" + lineas.joinToString("\n")).take(tope)
    }

    // ------------------------------------------------------------ herramientas y rutas
    fun herramientas(sup: Supervisor) {
        val cat = tipo("string", "movimiento, sucesos, clima, espacio, noticias, camaras, audio, naturaleza o mercados")
        val pais = tipo("string", "país por nombre o código ISO (España, FR, Japón)")
        sup.registrar(Herramienta("mundo_resumen", "Qué información del mundo hay recibida ahora mismo, contada por categoría y por país, con lo más destacado de cada " +
            "categoría (terremotos, desastres, tiempo, vuelos, noticias, mercados...). Empieza por aquí", props("pais" to pais, "categoria" to cat), "low", Ambito.INTERNO) { a, _ ->
            val r = resumen(a.optString("pais"), a.optString("categoria"))
            if (r.optLong("total") == 0L) r.put("nota", "Todavía no hay información recibida. " + if (!activo()) "Mundo está apagado en Ajustes." else
                "Las fuentes se piden cada cierto tiempo; mira mundo_fuentes para ver su estado.")
            r })
        sup.registrar(Herramienta("mundo_consultar", "Consulta la información del mundo recibida de fuentes públicas, filtrada por categoría, país, texto o fuente. " +
            "Cada registro lleva fecha, país y enlace", props("categoria" to cat, "pais" to pais, "texto" to tipo("string", "palabras que debe contener"),
            "fuente" to tipo("string", "id de la fuente (sismos, tiempo, vuelos, indices...)"), "horas" to tipo("number", "solo lo de las últimas N horas"),
            "orden" to tipo("string", "reciente | valor", "reciente"), "limite" to tipo("integer", "", 20), "detalle" to tipo("boolean", "", false)), "low", Ambito.INTERNO) { a, _ ->
            val fs = consultar(a.optString("categoria"), a.optString("pais"), a.optString("texto"), a.optString("fuente"), a.optInt("limite", 20), a.optDouble("horas", 0.0),
                a.optString("orden", "reciente"), !a.optBoolean("detalle"))
            val out = jo("registros" to JSONArray(fs), "total" to fs.size)
            if (fs.isEmpty()) out.put("nota", "Sin registros con esos filtros. Prueba sin país o sin categoría, o mira mundo_resumen.")
            out })
        sup.registrar(Herramienta("mundo_fuentes", "Fuentes de información del mundo con su estado: cada cuánto se piden, cuándo llegaron por última vez y si fallan. " +
            "Con «actualizar» pide una ahora", props("categoria" to cat, "actualizar" to tipo("string", "id de la fuente que pedir ahora")), "low", Ambito.RED) { a, _ ->
            val fid = a.optString("actualizar"); var hecho: JSONObject? = null
            if (fid.isNotEmpty()) {
                val est = estado().getJSONArray("fuentes").objetos().associateBy { it.getString("id") }
                val f = est[fid] ?: return@Herramienta jo("error" to "fuente desconocida: $fid", "fuentes" to JSONArray(est.keys.toList()))
                hecho = if (!f.isNull("ultimo_ok") && ahora() - f.getDouble("ultimo_ok") < f.getInt("minimo_s"))
                    jo("fuente" to fid, "nota" to "Recién actualizada: se usa lo que ya hay", "registros" to f.opt("registros")) else actualizar(fid)
            }
            val e = estado(); val campos = listOf("id", "nombre", "categoria", "activa", "intervalo_s", "registros", "hace_s", "error", "con_clave", "origen")
            val out = jo("activo" to e.get("activo"), "factor" to e.get("factor"), "paises" to e.get("paises"),
                "fuentes" to JSONArray(e.getJSONArray("fuentes").objetos().filter { a.optString("categoria").isEmpty() || it.getString("categoria") == categoria(a.optString("categoria")) }
                    .map { f -> JSONObject().also { o -> campos.forEach { o.put(it, f.opt(it)) } } }))
            if (hecho != null) out.put("actualizada", hecho)
            out })
    }

    fun registrar(s: ServidorHttp) {
        s.get("/api/mundo") { _ -> estado() }
        s.get("/api/mundo/resumen") { p -> resumen(p.q("pais", ""), p.q("categoria", "")) }
        s.get("/api/mundo/registros") { p -> jo("registros" to JSONArray(consultar(p.q("categoria", ""), p.q("pais", ""), p.q("texto", ""), p.q("fuente", ""),
            (p.query["limite"]?.toIntOrNull() ?: 50).coerceIn(1, 500), p.query["horas"]?.toDoubleOrNull() ?: 0.0, p.q("orden", "reciente")))) }
        s.get("/api/mundo/paises") { _ -> jo("paises" to JSONArray(Paises.lista().objetos().sortedBy { Texto.normalizar(it.optString("es")) }
            .map { jo("codigo" to it.opt("a2"), "nombre" to it.opt("es"), "continente" to it.optString("cont").takeIf { c -> c != "null" }.orEmpty()) })) }
        s.post("/api/mundo/config") { p -> if (!p.admin) falla(403, "Requiere modo administrador"); configurar(p.json()) }
        s.post("/api/mundo/actualizar") { p ->
            if (!p.admin) falla(403, "Requiere modo administrador")
            val fid = p.json().optString("fuente")
            if (fid.isNotEmpty()) { if (fid !in fuentes) falla(404, "fuente desconocida: $fid"); actualizar(fid) } else jo("pedidas" to JSONArray(ciclo()))
        }
    }
}
