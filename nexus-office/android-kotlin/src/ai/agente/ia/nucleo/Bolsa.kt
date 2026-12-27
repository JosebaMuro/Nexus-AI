package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * Mesa de bolsa simulada (nexus/office/bolsa.py) con cotizaciones reales (bolsa_datos.py).
 * Nunca hay dinero ni ordenes reales: en una cartera «real» las ordenes quedan por confirmar por una persona.
 */

object Horarios {
    data class Mercado(val nombre: String, val zona: String, val abre: String, val cierra: String, val festivos: String,
                       val nacional: Boolean = false, val continuo: Boolean = false)
    val MERCADOS = linkedMapOf(
        "BME" to Mercado("Bolsa de Madrid (BME)", "eu", "09:00", "17:30", "eu", nacional = true),
        "XETRA" to Mercado("Xetra (Fráncfort)", "eu", "09:00", "17:30", "eu"),
        "EURONEXT" to Mercado("Euronext (París, Ámsterdam)", "eu", "09:00", "17:30", "eu"),
        "LSE" to Mercado("Bolsa de Londres (LSE)", "uk", "08:00", "16:30", "uk"),
        "NYSE" to Mercado("NYSE (Nueva York)", "us", "09:30", "16:00", "us"),
        "NASDAQ" to Mercado("Nasdaq (Nueva York)", "us", "09:30", "16:00", "us"),
        "CRIPTO" to Mercado("Criptoactivos (24/7)", "utc", "00:00", "24:00", "", continuo = true))

    fun enesimo(y: Int, m: Int, wd: DayOfWeek, n: Int): LocalDate =
        if (n > 0) LocalDate.of(y, m, 1).with(TemporalAdjusters.dayOfWeekInMonth(n, wd)) else LocalDate.of(y, m, 1).with(TemporalAdjusters.lastInMonth(wd))

    fun pascua(y: Int): LocalDate {
        val a = y % 19; val b = y / 100; val c = y % 100; val d = b / 4; val e = b % 4; val f = (b + 8) / 25; val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30; val i = c / 4; val k = c % 4; val l = (32 + 2 * e + 2 * i - h - k) % 7; val m = (a + 11 * h + 22 * l) / 451
        val mes = (h + l - 7 * m + 114) / 31
        return LocalDate.of(y, mes, (h + l - 7 * m + 114) % 31 + 1)
    }
    private fun observado(d: LocalDate) = when (d.dayOfWeek) { DayOfWeek.SATURDAY -> d.minusDays(1); DayOfWeek.SUNDAY -> d.plusDays(1); else -> d }

    private val cacheFestivos = java.util.concurrent.ConcurrentHashMap<String, Set<LocalDate>>()
    fun festivos(tipo: String, y: Int): Set<LocalDate> = cacheFestivos.getOrPut("$tipo$y") {
        val e = pascua(y)
        when (tipo) {
            "eu" -> setOf(LocalDate.of(y, 1, 1), e.minusDays(2), e.plusDays(1), LocalDate.of(y, 5, 1), LocalDate.of(y, 12, 24), LocalDate.of(y, 12, 25),
                LocalDate.of(y, 12, 26), LocalDate.of(y, 12, 31))
            "uk" -> {
                val o = mutableSetOf(e.minusDays(2), e.plusDays(1), enesimo(y, 5, DayOfWeek.MONDAY, 1), enesimo(y, 5, DayOfWeek.MONDAY, -1), enesimo(y, 8, DayOfWeek.MONDAY, -1))
                val ny = LocalDate.of(y, 1, 1)
                o.add(ny.plusDays(when (ny.dayOfWeek) { DayOfWeek.SATURDAY -> 2L; DayOfWeek.SUNDAY -> 1L; else -> 0L }))
                val nav = LocalDate.of(y, 12, 25); val box = LocalDate.of(y, 12, 26)
                when (nav.dayOfWeek) {
                    DayOfWeek.SATURDAY -> o.addAll(listOf(LocalDate.of(y, 12, 27), LocalDate.of(y, 12, 28)))
                    DayOfWeek.SUNDAY -> o.addAll(listOf(box, LocalDate.of(y, 12, 27)))
                    else -> o.addAll(listOf(nav, if (box.dayOfWeek == DayOfWeek.SATURDAY) box.plusDays(2) else box))
                }
                o
            }
            "us" -> {
                val o = mutableSetOf(enesimo(y, 1, DayOfWeek.MONDAY, 3), enesimo(y, 2, DayOfWeek.MONDAY, 3), e.minusDays(2), enesimo(y, 5, DayOfWeek.MONDAY, -1),
                    observado(LocalDate.of(y, 6, 19)), observado(LocalDate.of(y, 7, 4)), enesimo(y, 9, DayOfWeek.MONDAY, 1),
                    enesimo(y, 11, DayOfWeek.THURSDAY, 4), observado(LocalDate.of(y, 12, 25)))
                val ny = LocalDate.of(y, 1, 1)
                if (ny.dayOfWeek != DayOfWeek.SATURDAY) o.add(observado(ny))
                o
            }
            else -> emptySet()
        }
    }

    /** Diferencia con UTC (segundos) de la zona en el instante t (epoch s), con su horario de verano. */
    fun desfase(zona: String, t: Long): Long {
        val y = LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC).year
        fun utc(d: LocalDate, h: Int) = d.atTime(h, 0).toEpochSecond(ZoneOffset.UTC)
        return when (zona) {
            "eu", "uk" -> {
                val verano = t >= utc(enesimo(y, 3, DayOfWeek.SUNDAY, -1), 1) && t < utc(enesimo(y, 10, DayOfWeek.SUNDAY, -1), 1)
                3600L * if (zona == "eu") (if (verano) 2 else 1) else (if (verano) 1 else 0)
            }
            "us" -> if (t >= utc(enesimo(y, 3, DayOfWeek.SUNDAY, 2), 7) && t < utc(enesimo(y, 11, DayOfWeek.SUNDAY, 1), 6)) -4 * 3600L else -5 * 3600L
            else -> 0L
        }
    }
    private fun hm(s: String) = s.substringBefore(":").toLong() * 3600 + s.substringAfter(":").toLong() * 60

    fun sesion(mercado: String, dia: LocalDate): Pair<Long, Long>? {
        val m = MERCADOS[mercado]!!
        val base0 = dia.atStartOfDay().toEpochSecond(ZoneOffset.UTC)
        if (m.continuo) return base0 to base0 + 86400
        if (dia.dayOfWeek.value >= 6 || dia in festivos(m.festivos, dia.year)) return null
        val base = base0 - desfase(m.zona, base0 + 12 * 3600)
        return base + hm(m.abre) to base + hm(m.cierra)
    }
    fun horaLocal(mercado: String, t: Long): LocalDateTime = LocalDateTime.ofEpochSecond(t + desfase(MERCADOS[mercado]!!.zona, t), 0, ZoneOffset.UTC)
    private val DIAS = listOf("lun", "mar", "mié", "jue", "vie", "sáb", "dom")
    fun fmtLocal(mercado: String, t: Long): String { val l = horaLocal(mercado, t); return "%s %02d/%02d %02d:%02d".format(DIAS[l.dayOfWeek.value - 1], l.dayOfMonth, l.monthValue, l.hour, l.minute) }
    fun abierto(mercado: String, t: Long): Boolean { val s = sesion(mercado, horaLocal(mercado, t).toLocalDate()); return s != null && t >= s.first && t < s.second }
    fun siguiente(mercado: String, t: Long): Pair<Long, Long> {
        var d = horaLocal(mercado, t).toLocalDate()
        repeat(15) { val s = sesion(mercado, d); if (s != null && t < s.second) return s; d = d.plusDays(1) }
        throw IllegalStateException("sin sesiones en $mercado")
    }
    /** Segundos de mercado abierto entre t0 y t1 y aperturas entre medias. */
    fun tiempoMercado(mercado: String, t00: Long, t1: Long): Pair<Double, Int> {
        if (t1 <= t00) return 0.0 to 0
        if (MERCADOS[mercado]!!.continuo) return (t1 - t00).toDouble() to 0
        val t0 = max(t00, t1 - 370L * 86400)
        var seg = 0.0; var aperturas = 0
        var d = horaLocal(mercado, t0).toLocalDate().minusDays(1); val fin = horaLocal(mercado, t1).toLocalDate().plusDays(1)
        while (!d.isAfter(fin)) {
            sesion(mercado, d)?.let { s -> val lo = max(s.first, t0); val hi = min(s.second, t1); if (hi > lo) seg += hi - lo; if (s.first in (t0 + 1)..t1) aperturas++ }
            d = d.plusDays(1)
        }
        return seg to aperturas
    }
    fun duracionSesion(mercado: String): Double = MERCADOS[mercado]!!.let { (hm(it.cierra) - hm(it.abre)).toDouble() }
}

/** Cotizaciones reales sin clave: Yahoo Finance, CNBC, Google Finance, Stooq, Coinbase/Kraken y el BCE. */
class DatosMercado(var ttl: Double = 20.0) {
    private val log = Log("bolsa.datos")
    class Fuente(val nombre: String) {
        var fallos = 0; var hasta = 0.0
        fun disponible() = ahora() >= hasta
        fun ok() { fallos = 0; hasta = 0.0 }
        fun fallo() { fallos++; hasta = ahora() + min(900.0, 30.0 * (1 shl min(10, fallos - 1))) }
    }
    val fuentes = listOf("yahoo", "cnbc", "google", "stooq", "coinbase", "kraken", "bce").associateWith { Fuente(it) }
    private val cotizaciones = java.util.concurrent.ConcurrentHashMap<String, Pair<Double, JSONObject>>()
    private val series = java.util.concurrent.ConcurrentHashMap<String, Pair<Double, List<JSONObject>>>()
    private val cambios = java.util.concurrent.ConcurrentHashMap<String, Pair<Double, Double>>()
    val mercadoDe = java.util.concurrent.ConcurrentHashMap<String, String>()
    var ultimaFuente = ""; var ultimoOk = 0.0
    private val ultimoHttp = java.util.concurrent.ConcurrentHashMap<String, Int>()

    companion object {
        val YAHOO = listOf("https://query1.finance.yahoo.com", "https://query2.finance.yahoo.com")
        val STOOQ = mapOf(".MC" to ".es", ".DE" to ".de", ".PA" to ".fr", ".AS" to ".nl", ".L" to ".uk")
        val GOOGLE = mapOf(".MC" to "BME", ".DE" to "ETR", ".PA" to "EPA", ".AS" to "AMS", ".L" to "LON", ".MI" to "BIT", ".SW" to "SWX")
        val CNBC_SUF = mapOf(".MC" to "-ES", ".DE" to "-DE", ".PA" to "-FR", ".AS" to "-NL", ".L" to "-GB", ".MI" to "-IT", ".SW" to "-CH")
        const val CNBC = "https://quote.cnbc.com/quote-html-webservice/restQuote/symbolType/symbol"
        val KRAKEN = mapOf("BTC-EUR" to "XBTEUR", "ETH-EUR" to "ETHEUR", "SOL-EUR" to "SOLEUR", "ADA-EUR" to "ADAEUR")
        val CNBC_RANGO = mapOf("1d" to "1D", "5d" to "5D", "1mo" to "1M", "6mo" to "6M", "1y" to "1Y", "5y" to "5Y")
        val CRIPTO_VELAS = mapOf("1d" to Triple(300, 5, 86400), "5d" to Triple(3600, 30, 5 * 86400), "1mo" to Triple(21600, 240, 30 * 86400),
            "6mo" to Triple(86400, 1440, 182 * 86400), "1y" to Triple(86400, 1440, 365 * 86400), "5y" to Triple(0, 10080, 5 * 365 * 86400))
        val RANGOS = mapOf("1d" to ("1d" to "1m"), "5d" to ("5d" to "5m"), "1mo" to ("1mo" to "30m"), "6mo" to ("6mo" to "1d"), "1y" to ("1y" to "1d"), "5y" to ("5y" to "1wk"))
        fun esCripto(s: String) = Regex("^[A-Z0-9]+-(EUR|USD)$").matches(s.uppercase())
        fun numero(v: Any?): Double? = v?.toString()?.replace(",", "")?.replace("%", "")?.trim()?.toDoubleOrNull()
    }

    fun estado(): JSONObject {
        val t = ahora()
        return jo("fuentes" to JSONObject(fuentes.mapValues { (_, f) -> jo("disponible" to f.disponible(), "fallos" to f.fallos, "reintento_s" to max(0L, Math.round(f.hasta - t))) }),
            "en_linea" to (t - ultimoOk < 300), "ultima_fuente" to ultimaFuente, "cotizaciones" to cotizaciones.size, "http" to JSONObject(ultimoHttp as Map<*, *>))
    }

    private fun get(fuente: String, url: String, params: Map<String, Any?> = emptyMap(), cab: Map<String, String> = emptyMap()): Red.Resp {
        val f = fuentes[fuente]!!
        if (!f.disponible()) throw IllegalStateException("$fuente apartada")
        val r = try { Red.pedir(url, params = params, cabeceras = cab, timeoutMs = 6000) } catch (e: Exception) { f.fallo(); throw e }
        ultimoHttp[fuente] = r.codigo
        if (r.codigo == 404) { f.ok(); throw NoSuchElementException("$fuente: simbolo desconocido") }
        if (r.codigo >= 400) { f.fallo(); throw IllegalStateException("$fuente: HTTP ${r.codigo}") }
        f.ok(); return r
    }

    private fun yahooChart(sym: String, rango: String, intervalo: String): JSONObject {
        var err: Exception? = null
        for (h in YAHOO) try {
            val r = get("yahoo", "$h/v8/finance/chart/$sym", mapOf("range" to rango, "interval" to intervalo, "includePrePost" to "false"))
            val res = r.json().optJSONObject("chart")?.optJSONArray("result")
            if (res == null || res.length() == 0) throw NoSuchElementException("yahoo: sin datos para $sym")
            return res.getJSONObject(0)
        } catch (e: NoSuchElementException) { throw e } catch (e: Exception) { err = e }
        throw err ?: IllegalStateException("yahoo")
    }

    private fun yahooPuntos(res: JSONObject): List<JSONObject> {
        val ts = res.optJSONArray("timestamp") ?: return emptyList()
        val q = res.optJSONObject("indicators")?.optJSONArray("quote")?.optJSONObject(0) ?: JSONObject()
        val out = ArrayList<JSONObject>()
        for (i in 0 until ts.length()) {
            val c = q.optJSONArray("close")?.let { if (it.isNull(i)) null else it.optDouble(i) } ?: continue
            val o = jo("ts" to ts.getDouble(i), "precio" to c)
            for ((k, nombre) in listOf("open" to "apertura", "high" to "maximo", "low" to "minimo", "volume" to "volumen"))
                q.optJSONArray(k)?.let { if (!it.isNull(i)) o.put(nombre, it.optDouble(i)) }
            out.add(o)
        }
        return out
    }

    private fun cotYahoo(sym: String): JSONObject {
        val res = yahooChart(sym, "1d", "1m"); val m = res.optJSONObject("meta") ?: JSONObject()
        val pts = yahooPuntos(res)
        val px = if (m.has("regularMarketPrice")) m.getDouble("regularMarketPrice") else pts.lastOrNull()?.getDouble("precio") ?: throw NoSuchElementException("yahoo: sin precio")
        val prev = m.optDouble("previousClose", m.optDouble("chartPreviousClose", px)).let { if (it.isNaN()) px else it }
        return jo("precio" to px, "cierre_anterior" to prev, "ts" to m.optDouble("regularMarketTime", ahora()), "divisa" to m.optString("currency"),
            "fuente" to "Yahoo Finance", "retraso" to if (sym.endsWith("-EUR") || sym.endsWith("-USD")) "tiempo real" else "≈15 min", "puntos" to JSONArray(pts.takeLast(400)))
    }

    private fun cotStooq(sym: String): JSONObject {
        var s = sym.lowercase()
        val suf = STOOQ.entries.firstOrNull { sym.uppercase().endsWith(it.key) }
        if (suf != null) s = sym.dropLast(suf.key.length).lowercase() + suf.value else if ('.' !in sym && '-' !in sym) s = sym.lowercase() + ".us"
        val r = get("stooq", "https://stooq.com/q/l/", mapOf("s" to s, "f" to "sd2t2ohlcvp", "h" to "", "e" to "csv"))
        val lineas = r.texto.lines().filter { it.isNotBlank() }
        if (lineas.size < 2) throw NoSuchElementException("stooq: sin datos")
        val cab = lineas[0].split(","); val v = lineas[1].split(",")
        fun col(n: String) = cab.indexOf(n).takeIf { it >= 0 }?.let { v.getOrNull(it) }
        val px = col("Close")?.toDoubleOrNull() ?: throw NoSuchElementException("stooq: sin datos para $sym")
        val prev = (col("Prev") ?: col("Open"))?.toDoubleOrNull() ?: px
        return jo("precio" to px, "cierre_anterior" to prev, "ts" to ahora(), "divisa" to "", "fuente" to "Stooq", "retraso" to "≈15 min", "puntos" to JSONArray())
    }

    private fun simboloCnbc(sym: String) = CNBC_SUF.entries.firstOrNull { sym.uppercase().endsWith(it.key) }?.let { sym.dropLast(it.key.length).uppercase() + it.value } ?: sym.uppercase()

    private fun cotCnbc(sym: String): JSONObject {
        val r = get("cnbc", CNBC, mapOf("symbols" to simboloCnbc(sym), "requestMethod" to "itv", "noform" to "1", "partnerId" to "2", "fund" to "1", "exthrs" to "1", "output" to "json"))
        val q = r.json().optJSONObject("FormattedQuoteResult")?.optJSONArray("FormattedQuote")?.optJSONObject(0) ?: JSONObject()
        val px = numero(q.opt("last"))?.takeIf { it > 0 } ?: throw NoSuchElementException("cnbc: sin precio")
        var prev = numero(q.opt("previous_day_closing"))
        if (prev == null || prev == 0.0) { val ch = numero(q.opt("change")); val pct = numero(q.opt("change_pct"))
            prev = if (ch != null) px - ch else if (pct != null && pct != -100.0) px / (1 + pct / 100) else px }
        return jo("precio" to px, "cierre_anterior" to prev, "ts" to ahora(), "divisa" to q.optString("currencyCode"), "fuente" to "CNBC",
            "retraso" to if (q.optString("realTime") != "true") "≈15 min" else "tiempo real", "puntos" to JSONArray())
    }

    private fun puntosCnbc(sym: String, rango: String): List<JSONObject> {
        val r = get("cnbc", "https://ts-api.cnbc.com/harmony/app/charts/${CNBC_RANGO[rango] ?: "1D"}.json", mapOf("symbol" to simboloCnbc(sym)))
        return (r.json().optJSONObject("barData")?.optJSONArray("priceBars") ?: JSONArray()).objetos().mapNotNull { b ->
            val c = numero(b.opt("close")); val t = numero(b.opt("tradeTimeinMills"))
            if (c == null || t == null || c == 0.0) null else jo("ts" to t / 1000, "precio" to c).also { o ->
                for ((k, nm) in listOf("open" to "apertura", "high" to "maximo", "low" to "minimo", "volume" to "volumen")) numero(b.opt(k))?.let { o.put(nm, it) } }
        }
    }

    private fun simboloGoogle(sym: String): String {
        GOOGLE.entries.firstOrNull { sym.uppercase().endsWith(it.key) }?.let { return "${sym.dropLast(it.key.length).uppercase()}:${it.value}" }
        if (esCripto(sym)) return sym.uppercase()
        return "${sym.uppercase()}:${if (mercadoDe[sym.uppercase()] == "NYSE") "NYSE" else "NASDAQ"}"
    }

    private fun cotGoogle(sym: String): JSONObject {
        var gs = simboloGoogle(sym)
        val cookies = mapOf("Cookie" to "CONSENT=YES+cb; SOCS=CAESEwgDEgk0ODE3Nzk3MjQaAmVuIAEaBgiA_LyaBg")
        var r = get("google", "https://www.google.com/finance/quote/$gs", mapOf("hl" to "en"), cookies)
        var m = Regex("data-last-price=\"([0-9.]+)\"").find(r.texto)
        if (m == null && ":NASDAQ" in gs) { gs = gs.replace(":NASDAQ", ":NYSE"); r = get("google", "https://www.google.com/finance/quote/$gs", mapOf("hl" to "en"), cookies); m = Regex("data-last-price=\"([0-9.]+)\"").find(r.texto) }
        m ?: throw NoSuchElementException("google: sin precio")
        val px = m.groupValues[1].toDouble()
        val prev = Regex("Previous close</div>.*?<div[^>]*>[^0-9]*([0-9][0-9,]*\\.?[0-9]*)", RegexOption.DOT_MATCHES_ALL).find(r.texto)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: px
        val div = Regex("data-currency-code=\"([A-Z]{3})\"").find(r.texto)?.groupValues?.get(1) ?: ""
        return jo("precio" to px, "cierre_anterior" to prev, "ts" to ahora(), "divisa" to div, "fuente" to "Google Finance", "retraso" to "≈15 min", "puntos" to JSONArray())
    }

    private fun cotCripto(sym: String): JSONObject = try {
        val px = get("coinbase", "https://api.coinbase.com/v2/prices/$sym/spot").json().getJSONObject("data").getString("amount").toDouble()
        jo("precio" to px, "cierre_anterior" to px, "ts" to ahora(), "divisa" to sym.substringAfterLast("-"), "fuente" to "Coinbase", "retraso" to "tiempo real", "puntos" to JSONArray())
    } catch (e: Exception) {
        val par = KRAKEN[sym.uppercase()] ?: throw e
        val res = get("kraken", "https://api.kraken.com/0/public/Ticker", mapOf("pair" to par)).json().getJSONObject("result")
        val d = res.getJSONObject(res.keys().next())
        jo("precio" to d.getJSONArray("c").getString(0).toDouble(), "cierre_anterior" to d.getString("o").toDouble(), "ts" to ahora(), "divisa" to "EUR",
            "fuente" to "Kraken", "retraso" to "tiempo real", "puntos" to JSONArray())
    }

    private fun puntosCripto(sym: String, rango: String): List<JSONObject> {
        val (gran, intervalo, span) = CRIPTO_VELAS[rango] ?: CRIPTO_VELAS["1d"]!!
        val desde = ahora() - span
        if (gran > 0 && span / gran <= 300) try {
            val rows = get("coinbase", "https://api.exchange.coinbase.com/products/$sym/candles", mapOf("granularity" to gran)).jsonArray()
            val l = (0 until rows.length()).mapNotNull { rows.optJSONArray(it) }.filter { it.length() >= 6 && it.getDouble(0) >= desde }.sortedBy { it.getDouble(0) }
            if (l.isNotEmpty()) return l.map { v -> jo("ts" to v.getDouble(0), "precio" to v.getDouble(4), "apertura" to v.getDouble(3), "maximo" to v.getDouble(2), "minimo" to v.getDouble(1), "volumen" to v.getDouble(5)) }
        } catch (_: Exception) {}
        val par = KRAKEN[sym] ?: return emptyList()
        val res = get("kraken", "https://api.kraken.com/0/public/OHLC", mapOf("pair" to par, "interval" to intervalo)).json().optJSONObject("result") ?: return emptyList()
        val rows = res.keys().asSequence().filter { it != "last" }.mapNotNull { res.optJSONArray(it) }.firstOrNull() ?: return emptyList()
        return (0 until rows.length()).mapNotNull { rows.optJSONArray(it) }.filter { it.length() >= 7 && it.getDouble(0) >= desde }
            .map { v -> jo("ts" to v.getDouble(0), "precio" to v.getString(4).toDouble(), "apertura" to v.getString(1).toDouble(), "maximo" to v.getString(2).toDouble(),
                "minimo" to v.getString(3).toDouble(), "volumen" to v.getString(6).toDouble()) }
    }

    fun cotizacion(sym0: String, maxEdad: Double? = null): JSONObject? {
        val sym = sym0.uppercase(); val edad = maxEdad ?: ttl
        val hit = cotizaciones[sym]
        if (hit != null && ahora() - hit.first < edad) return hit.second
        val cadena: List<(String) -> JSONObject> = listOf(::cotYahoo) + if (esCripto(sym)) listOf(::cotCripto) else listOf(::cotCnbc, ::cotGoogle, ::cotStooq)
        for (fn in cadena) {
            val q = try { fn(sym) } catch (_: Exception) { continue }
            q.put("simbolo", sym)
            cotizaciones[sym] = ahora() to q
            ultimaFuente = q.optString("fuente"); ultimoOk = ahora()
            return q
        }
        return hit?.second
    }

    fun cotizaciones(syms: List<String>, maxEdad: Double? = null): Map<String, JSONObject> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(max(1, min(6, syms.size)))
        try {
            val fut = syms.map { s -> s to pool.submit<JSONObject?> { cotizacion(s, maxEdad) } }
            return fut.mapNotNull { (s, f) -> try { f.get()?.let { s.uppercase() to it } } catch (_: Exception) { null } }.toMap()
        } finally { pool.shutdown() }
    }

    fun serie(sym0: String, rango0: String = "1d"): List<JSONObject> {
        val sym = sym0.uppercase(); val rango = if (rango0 in RANGOS) rango0 else "1d"
        val ttlS = if (rango in setOf("1d", "5d")) 60.0 else 6 * 3600.0
        val clave = "$sym|$rango"; val hit = series[clave]
        if (hit != null && ahora() - hit.first < ttlS) return hit.second
        var pts = try { RANGOS[rango]!!.let { yahooPuntos(yahooChart(sym, it.first, it.second)) } } catch (_: Exception) { emptyList() }
        if (pts.isEmpty()) pts = try { if (esCripto(sym)) puntosCripto(sym, rango) else puntosCnbc(sym, rango) } catch (_: Exception) { emptyList() }
        if (pts.isEmpty()) return hit?.second ?: emptyList()
        series[clave] = ahora() to pts
        return pts
    }

    fun cambio(divisa0: String): Double? {
        val d = divisa0.uppercase(); if (d == "EUR") return 1.0
        val hit = cambios[d]
        if (hit != null && ahora() - hit.first < 300) return hit.second
        var tasa: Double? = try { yahooChart("EUR$d=X", "1d", "5m").getJSONObject("meta").getDouble("regularMarketPrice") } catch (_: Exception) { null }
        if (tasa == null) tasa = try {
            Regex("currency=['\"]$d['\"]\\s+rate=['\"]([0-9.]+)").find(get("bce", "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml").texto)?.groupValues?.get(1)?.toDouble()
        } catch (_: Exception) { null }
        if (tasa != null) { cambios[d] = ahora() to tasa; return tasa }
        return hit?.second
    }
}

class Bolsa(val n: Nucleo, val db: Sql, semilla: Long? = null, val reloj: () -> Long = { System.currentTimeMillis() / 1000 }) {
    private val log = Log("bolsa")
    val rng = if (semilla != null) Random(semilla) else Random()
    var datos: DatosMercado? = null
    private val cerrojo = Any()

    companion object {
        const val AVISO = "Simulación: nunca se usa dinero ni se envían órdenes reales. Con conexión, los precios son cotizaciones reales " +
            "(Yahoo Finance, con el retraso de cada bolsa); sin conexión siguen simulados desde el último precio real. " +
            "No es asesoramiento financiero. Invertir conlleva riesgo de perder dinero; antes de operar con dinero real " +
            "consulta a un asesor registrado en la CNMV."
        const val CONFIRMACION = "CONFIRMO"
        val CATALOGO = listOf(
            arrayOf<Any>("SAN.MC", "Banco Santander", "BME", "EUR", "acción", 6.0, 0.28, 3.0, 4.0e7, 0.2),
            arrayOf<Any>("BBVA.MC", "BBVA", "BME", "EUR", "acción", 10.5, 0.27, 3.0, 1.5e7, 0.2),
            arrayOf<Any>("ITX.MC", "Inditex", "BME", "EUR", "acción", 48.0, 0.24, 3.0, 2.5e6, 0.2),
            arrayOf<Any>("IBE.MC", "Iberdrola", "BME", "EUR", "acción", 14.0, 0.18, 3.0, 1.2e7, 0.2),
            arrayOf<Any>("TEF.MC", "Telefónica", "BME", "EUR", "acción", 4.2, 0.22, 4.0, 1.6e7, 0.2),
            arrayOf<Any>("REP.MC", "Repsol", "BME", "EUR", "acción", 13.0, 0.26, 4.0, 5.0e6, 0.2),
            arrayOf<Any>("SAP.DE", "SAP", "XETRA", "EUR", "acción", 230.0, 0.26, 3.0, 1.5e6, 0.0),
            arrayOf<Any>("SIE.DE", "Siemens", "XETRA", "EUR", "acción", 190.0, 0.24, 3.0, 1.2e6, 0.0),
            arrayOf<Any>("MC.PA", "LVMH", "EURONEXT", "EUR", "acción", 600.0, 0.27, 3.0, 5.0e5, 0.3),
            arrayOf<Any>("ASML.AS", "ASML", "EURONEXT", "EUR", "acción", 650.0, 0.38, 3.0, 6.0e5, 0.0),
            arrayOf<Any>("SHEL.L", "Shell", "LSE", "GBP", "acción", 27.0, 0.24, 4.0, 6.0e6, 0.0),
            arrayOf<Any>("AAPL", "Apple", "NASDAQ", "USD", "acción", 220.0, 0.27, 1.0, 5.0e7, 0.0),
            arrayOf<Any>("MSFT", "Microsoft", "NASDAQ", "USD", "acción", 420.0, 0.25, 1.0, 2.0e7, 0.0),
            arrayOf<Any>("NVDA", "NVIDIA", "NASDAQ", "USD", "acción", 130.0, 0.50, 1.0, 2.0e8, 0.0),
            arrayOf<Any>("AMZN", "Amazon", "NASDAQ", "USD", "acción", 190.0, 0.32, 1.0, 4.0e7, 0.0),
            arrayOf<Any>("KO", "Coca-Cola", "NYSE", "USD", "acción", 65.0, 0.15, 2.0, 1.2e7, 0.0),
            arrayOf<Any>("JNJ", "Johnson & Johnson", "NYSE", "USD", "acción", 155.0, 0.16, 2.0, 7.0e6, 0.0),
            arrayOf<Any>("VWCE.DE", "ETF Vanguard FTSE All-World (acumulación)", "XETRA", "EUR", "fondo cotizado (ETF)", 120.0, 0.15, 6.0, 3.0e5, 0.0),
            arrayOf<Any>("IWDA.AS", "ETF iShares Core MSCI World (acumulación)", "EURONEXT", "EUR", "fondo cotizado (ETF)", 95.0, 0.15, 5.0, 5.0e5, 0.0),
            arrayOf<Any>("IBGL.AS", "ETF iShares bonos del Estado zona euro 15-30 años", "EURONEXT", "EUR", "fondo cotizado (ETF)", 160.0, 0.14, 10.0, 5.0e4, 0.0),
            arrayOf<Any>("BTC-EUR", "Bitcoin", "CRIPTO", "EUR", "criptoactivo", 60000.0, 0.60, 8.0, 2.0e4, 0.0),
            arrayOf<Any>("ETH-EUR", "Ether", "CRIPTO", "EUR", "criptoactivo", 2500.0, 0.75, 10.0, 3.0e5, 0.0))
        val FX_REF = mapOf("EUR" to 1.0, "USD" to 1.10, "GBP" to 0.85, "CHF" to 0.95)
        const val FX_VOL = 0.07
        data class Tramo(val fijo: Double, val pct: Double, val minimo: Double)
        data class Tarifa(val nombre: String, val nacional: Tramo, val internacional: Tramo, val cripto: Tramo, val cambioPct: Double)
        val TARIFAS = linkedMapOf(
            "broker-online" to Tarifa("Bróker online (tarifa típica)", Tramo(2.0, 0.0004, 2.0), Tramo(4.0, 0.0005, 4.0), Tramo(0.0, 0.005, 0.5), 0.0025),
            "banco" to Tarifa("Banco tradicional (tarifa típica)", Tramo(0.0, 0.0025, 8.0), Tramo(0.0, 0.004, 20.0), Tramo(0.0, 0.015, 2.0), 0.006),
            "neobroker" to Tarifa("Neobróker sin comisión (cobra en el cambio y la horquilla)", Tramo(1.0, 0.0, 1.0), Tramo(1.0, 0.0, 1.0), Tramo(0.0, 0.01, 1.0), 0.0015))
        val TIPOS = listOf("mercado", "limitada", "stop", "stop_limitada")
        const val GTC_DIAS = 90
        val ESQUEMA = listOf(
            "CREATE TABLE IF NOT EXISTS carteras (id INTEGER PRIMARY KEY, nombre TEXT, modo TEXT, tarifa TEXT, capital_inicial REAL, efectivo REAL, creada TEXT)",
            "CREATE TABLE IF NOT EXISTS instrumentos (simbolo TEXT PRIMARY KEY, nombre TEXT, mercado TEXT, divisa TEXT, tipo TEXT, precio_ref REAL, vol REAL, spread_bps REAL, adv REAL, impuesto_pct REAL, propio INTEGER DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS precios (simbolo TEXT PRIMARY KEY, precio REAL, ts REAL, cierre_ant REAL, apertura REAL)",
            "CREATE TABLE IF NOT EXISTS ticks (simbolo TEXT, ts REAL, precio REAL)",
            "CREATE INDEX IF NOT EXISTS ticks_s ON ticks(simbolo, ts)",
            "CREATE TABLE IF NOT EXISTS historico (simbolo TEXT, fecha TEXT, cierre REAL, PRIMARY KEY (simbolo, fecha))",
            "CREATE TABLE IF NOT EXISTS fx (divisa TEXT PRIMARY KEY, tasa REAL, ts REAL)",
            "CREATE TABLE IF NOT EXISTS ordenes (id INTEGER PRIMARY KEY, cartera INTEGER, simbolo TEXT, lado TEXT, tipo TEXT, cantidad REAL, limite REAL, stop REAL, validez TEXT, estado TEXT, creada REAL, expira REAL, activada INTEGER DEFAULT 0, motivo TEXT DEFAULT '', precio_ejec REAL, ejecutada REAL, origen TEXT DEFAULT '', estimado_eur REAL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS operaciones (id INTEGER PRIMARY KEY, cartera INTEGER, orden INTEGER, simbolo TEXT, lado TEXT, cantidad REAL, precio REAL, fx REAL, efectivo_eur REAL, comision_eur REAL, impuestos_eur REAL, cambio_eur REAL, deslizamiento_eur REAL, total_eur REAL, ganancia_eur REAL, aviso TEXT DEFAULT '', ts REAL)",
            "CREATE TABLE IF NOT EXISTS lotes (id INTEGER PRIMARY KEY, cartera INTEGER, simbolo TEXT, cantidad REAL, coste_unit_eur REAL, ts REAL)")
        fun r2(x: Double) = redondeo(x + 0.0, 2)
        fun num(x: Any?): Double {
            if (x is Number) return x.toDouble()
            var s = x?.toString()?.trim()?.replace("€", "")?.replace(" ", "") ?: throw IllegalArgumentException("numero vacio")
            if ("," in s && "." in s) s = if (s.lastIndexOf(',') > s.lastIndexOf('.')) s.replace(".", "").replace(",", ".") else s.replace(",", "")
            return s.replace(",", ".").toDoubleOrNull() ?: throw IllegalArgumentException("no es un numero: $x")
        }
        fun iso(t: Double) = Instant.ofEpochSecond(t.toLong()).atOffset(ZoneOffset.UTC).toString().let { if (it.length == 17) it.replace("Z", ":00+00:00") else it.replace("Z", "+00:00") }
    }

    init {
        ESQUEMA.forEach { db.ejecutar(it) }
        for (r in CATALOGO) db.ejecutar("INSERT OR IGNORE INTO instrumentos (simbolo, nombre, mercado, divisa, tipo, precio_ref, vol, spread_bps, adv, impuesto_pct) VALUES (?,?,?,?,?,?,?,?,?,?)",
            r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7], r[8], (r[9] as Double) / 100)
    }

    fun ahoraS() = reloj()

    fun mercados(): JSONArray {
        val t = ahoraS()
        return JSONArray(Horarios.MERCADOS.map { (cod, m) ->
            val s = Horarios.siguiente(cod, t); val ab = Horarios.abierto(cod, t)
            jo("id" to cod, "nombre" to m.nombre, "abierto" to ab, "hora_local" to Horarios.fmtLocal(cod, t),
                "horario" to if (m.continuo) "24 horas, todos los días" else "${m.abre}-${m.cierra}",
                (if (ab) "cierra" else "abre") to Horarios.fmtLocal(cod, if (ab) s.second else s.first))
        })
    }

    fun instrumentos(texto: String = ""): List<Map<String, Any?>> {
        val rows = db.consulta("SELECT * FROM instrumentos ORDER BY mercado, simbolo")
        if (texto.isEmpty()) return rows
        val t = texto.lowercase()
        return rows.filter { t in it.txt("simbolo").lowercase() || t in it.txt("nombre").lowercase() || t in it.txt("tipo").lowercase() || t == it.txt("mercado").lowercase() }
    }

    fun instrumento(simbolo: String): Map<String, Any?> {
        val s = simbolo.trim().uppercase()
        return db.uno("SELECT * FROM instrumentos WHERE simbolo=?", s) ?: run {
            val cerca = instrumentos(simbolo).take(8).map { it.txt("simbolo") }
            throw IllegalArgumentException("no conozco el instrumento $simbolo" + if (cerca.isNotEmpty()) "; ¿quizá ${cerca.joinToString(", ")}?" else
                ". Añádelo en la mesa de bolsa con su precio de referencia o importa sus cierres.")
        }
    }

    fun anadirInstrumento(simbolo: String, nombre: String, mercado0: String, precio0: Any?, divisa0: String = "", tipo: String = "acción", vol0: Any? = 0.25,
                          spread: Any? = 5, adv: Any? = 1e6, impuesto: Any? = 0.0): Map<String, Any?> {
        val mercado = mercado0.uppercase()
        val m = Horarios.MERCADOS[mercado] ?: throw IllegalArgumentException("mercado desconocido: $mercado. Disponibles: ${Horarios.MERCADOS.keys.joinToString()}")
        val divisa = divisa0.ifEmpty { if (m.zona in setOf("eu", "utc")) "EUR" else if (mercado == "LSE") "GBP" else "USD" }.uppercase()
        if (divisa !in FX_REF) throw IllegalArgumentException("divisa no soportada: $divisa. Disponibles: ${FX_REF.keys.joinToString()}")
        val precio = num(precio0); val vol = num(vol0)
        if (precio <= 0 || !(vol > 0 && vol < 5)) throw IllegalArgumentException("el precio debe ser positivo y la volatilidad anual entre 0 y 5 (0,25 = 25 %)")
        val sym = simbolo.trim().uppercase()
        synchronized(cerrojo) {
            db.ejecutar("INSERT OR REPLACE INTO instrumentos VALUES (?,?,?,?,?,?,?,?,?,?,1)", sym, nombre, mercado, divisa, tipo, precio, vol, num(spread), num(adv), num(impuesto) / 100)
            db.ejecutar("DELETE FROM precios WHERE simbolo=?", sym)
        }
        return instrumento(sym)
    }

    private fun paso(inst: Map<String, Any?>, precio: Double, t0: Long, t1: Long): Double {
        val merc = inst.txt("mercado")
        val (seg, aperturas) = Horarios.tiempoMercado(merc, t0, t1)
        if (seg == 0.0 && aperturas == 0) return precio
        val cont = Horarios.MERCADOS[merc]!!.continuo
        val anio = if (cont) 365 * 86400.0 else 252 * Horarios.duracionSesion(merc)
        val vol = inst.num("vol"); val mu = if (cont) 0.0 else 0.05
        val tau = seg / anio
        var lr = (mu - vol * vol / 2) * tau + vol * sqrt(tau) * rng.nextGaussian()
        if (aperturas > 0) repeat(min(aperturas, 60)) { lr += rng.nextGaussian() * vol / sqrt(252.0) * 0.35 }
        return max(precio * exp(lr.coerceIn(-0.5, 0.5)), 1e-6)
    }

    private fun cotReal(sym: String): JSONObject? {
        val d = datos ?: return null
        return try {
            if (!d.mercadoDe.containsKey(sym)) d.mercadoDe[sym] = instrumento(sym).txt("mercado")
            var q = d.cotizacion(sym) ?: return null
            if (q.optDouble("precio", 0.0) <= 0) return null
            if (q.optString("divisa") in setOf("GBp", "GBX")) {
                q = q.copia().put("precio", q.getDouble("precio") / 100).put("cierre_anterior", q.optDouble("cierre_anterior", 0.0) / 100)
                q.put("puntos", JSONArray((q.optJSONArray("puntos") ?: JSONArray()).objetos().map { it.copia().put("precio", it.getDouble("precio") / 100) }))
            }
            q
        } catch (_: Exception) { null }
    }

    fun precio(simbolo: String): JSONObject {
        val inst = instrumento(simbolo); val sym = inst.txt("simbolo"); val t = ahoraS()
        val real = cotReal(sym)
        val merc = inst.txt("mercado")
        var p: Double; var cierreAnt: Double; var apertura: Double; var ts: Double
        synchronized(cerrojo) {
            val st = db.uno("SELECT * FROM precios WHERE simbolo=?", sym)
            if (real != null) {
                p = real.getDouble("precio"); ts = t.toDouble(); cierreAnt = real.optDouble("cierre_anterior", p).let { if (it == 0.0 || it.isNaN()) p else it }
                apertura = st?.num("apertura")?.takeIf { it > 0 } ?: p
            } else if (st == null) {
                val h = db.uno("SELECT fecha, cierre FROM historico WHERE simbolo=? ORDER BY fecha DESC LIMIT 1", sym)
                p = h?.num("cierre") ?: inst.num("precio_ref"); ts = t.toDouble(); cierreAnt = p; apertura = p
            } else {
                val t0 = st.num("ts").toLong()
                val np = paso(inst, st.num("precio"), t0, t)
                val cont = Horarios.MERCADOS[merc]!!.continuo
                val nuevoDia = if (cont) Horarios.horaLocal(merc, t0).toLocalDate() != Horarios.horaLocal(merc, t).toLocalDate() else Horarios.tiempoMercado(merc, t0, t).second > 0
                cierreAnt = st.num("cierre_ant"); apertura = st.num("apertura")
                if (nuevoDia) { cierreAnt = st.num("precio"); apertura = np }
                p = np; ts = t.toDouble()
            }
            db.ejecutar("INSERT OR REPLACE INTO precios VALUES (?,?,?,?,?)", sym, p, ts, cierreAnt, apertura)
            val ultimo = db.uno("SELECT ts FROM ticks WHERE simbolo=? ORDER BY ts DESC LIMIT 1", sym)
            if (ultimo == null || ts - ultimo.num("ts") >= (if (real != null) 10 else 30)) {
                db.ejecutar("INSERT INTO ticks VALUES (?,?,?)", sym, ts, p)
                db.ejecutar("DELETE FROM ticks WHERE simbolo=? AND ts < (SELECT ts FROM ticks WHERE simbolo=? ORDER BY ts DESC LIMIT 1 OFFSET 499)", sym, sym)
            }
        }
        val medio = p * inst.num("spread_bps") / 2e4
        val dec = if (p >= 10) 2 else if (p >= 1) 3 else 4
        return jo("simbolo" to sym, "nombre" to inst.txt("nombre"), "mercado" to merc, "divisa" to inst.txt("divisa"), "tipo" to inst.txt("tipo"),
            "precio" to redondeo(p, dec), "compra" to redondeo(p - medio, dec), "venta" to redondeo(p + medio, dec),
            "variacion_pct" to redondeo((p / cierreAnt - 1) * 100, 2), "cierre_anterior" to redondeo(cierreAnt, dec), "abierto" to Horarios.abierto(merc, t),
            "hora" to iso(t.toDouble()), "fuente" to (real?.optString("fuente") ?: "simulado"), "retraso" to (real?.optString("retraso") ?: ""), "real" to (real != null))
    }

    fun serie(simbolo: String, rango: String = "1d"): JSONObject {
        val inst = instrumento(simbolo); val sym = inst.txt("simbolo")
        var pts: List<JSONObject> = emptyList()
        datos?.let { d ->
            pts = try { d.serie(sym, rango) } catch (_: Exception) { emptyList() }
            if (pts.isNotEmpty() && inst.txt("divisa") == "GBP" && pts.last().getDouble("precio") > 50 * (inst.num("precio_ref").takeIf { it > 0 } ?: 1.0))
                pts = pts.map { it.copia().put("precio", it.getDouble("precio") / 100) }
        }
        val largo = rango in setOf("6mo", "1y", "5y")
        if (pts.isNotEmpty()) { if (largo) guardarHistorico(sym, pts); return jo("simbolo" to sym, "rango" to rango, "real" to true, "puntos" to JSONArray(pts)) }
        if (largo) {
            val rows = db.consulta("SELECT fecha, cierre FROM historico WHERE simbolo=? ORDER BY fecha", sym)
            if (rows.isNotEmpty()) return jo("simbolo" to sym, "rango" to rango, "real" to true, "guardado" to true,
                "puntos" to JSONArray(rows.map { jo("ts" to LocalDate.parse(it.txt("fecha")).atStartOfDay().toEpochSecond(ZoneOffset.UTC).toDouble(), "precio" to it.num("cierre")) }))
        }
        return jo("simbolo" to sym, "rango" to rango, "real" to false, "puntos" to ticks(sym, 400))
    }

    fun guardarHistorico(sym: String, pts: List<JSONObject>): Int {
        synchronized(cerrojo) { db.transaccion { for (p in pts) db.ejecutar("INSERT OR REPLACE INTO historico VALUES (?,?,?)", sym,
            LocalDateTime.ofEpochSecond(p.getDouble("ts").toLong(), 0, ZoneOffset.UTC).toLocalDate().toString(), p.getDouble("precio")) } }
        return pts.size
    }

    fun historicoCierres(sym: String): List<Pair<String, Double>> = db.consulta("SELECT fecha, cierre FROM historico WHERE simbolo=? ORDER BY fecha", sym).map { it.txt("fecha") to it.num("cierre") }

    fun ticks(simbolo: String, n: Int = 200): JSONArray {
        val sym = instrumento(simbolo).txt("simbolo")
        return JSONArray(db.consulta("SELECT ts, precio FROM ticks WHERE simbolo=? ORDER BY ts DESC LIMIT ?", sym, n).reversed().map { jo("ts" to it.num("ts"), "precio" to it.num("precio")) })
    }

    fun fx(divisa: String): Double {
        if (divisa == "EUR") return 1.0
        val t = ahoraS()
        val real = try { datos?.cambio(divisa) } catch (_: Exception) { null }
        synchronized(cerrojo) {
            val r = db.uno("SELECT * FROM fx WHERE divisa=?", divisa)
            var tasa = r?.num("tasa") ?: FX_REF[divisa] ?: 1.0
            if (real != null) tasa = real
            else if (r != null) { val tau = max(0.0, t - r.num("ts")) / (365 * 86400); tasa *= exp(FX_VOL * sqrt(min(tau, 1.0)) * rng.nextGaussian()) }
            db.ejecutar("INSERT OR REPLACE INTO fx VALUES (?,?,?)", divisa, tasa, t.toDouble())
            return tasa
        }
    }

    fun importarCsv(simbolo: String, texto: String): JSONObject {
        val inst = instrumento(simbolo); val sym = inst.txt("simbolo")
        val lineas = texto.lines().filter { it.isNotBlank() }
        val sep = if (lineas.take(5).any { ";" in it }) ";" else if (lineas.take(5).any { "\t" in it }) "\t" else ","
        val cab = lineas.firstOrNull()?.split(sep)?.map { it.trim().lowercase() } ?: emptyList()
        val ci = cab.indexOfFirst { it in setOf("close", "cierre", "adj close", "último", "ultimo", "precio") }.takeIf { it >= 0 }
        val filas = ArrayList<Pair<String, Double>>()
        for (l in lineas) {
            val partes = l.split(sep).map { it.trim().trim('"') }
            val m = Regex("^(\\d{4})-(\\d{2})-(\\d{2})|^(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{4})").find(partes[0])
            if (m == null || partes.size < 2) continue
            val g = m.groupValues
            val fecha = if (g[1].isNotEmpty()) "${g[1]}-${g[2]}-${g[3]}" else "${g[6]}-${g[5].padStart(2, '0')}-${g[4].padStart(2, '0')}"
            val c = try { num(if (ci != null && ci < partes.size) partes[ci] else partes[1]) } catch (_: Exception) { continue }
            if (c > 0) filas.add(fecha to c)
        }
        if (filas.size < 2) throw IllegalArgumentException("no encuentro al menos dos filas «fecha;cierre» en el CSV")
        filas.sortBy { it.first }
        val rets = filas.zipWithNext { a, b -> ln(b.second / a.second) }
        var vol: Double? = null
        if (rets.size >= 10) { val med = rets.average(); vol = sqrt(rets.sumOf { (it - med) * (it - med) } / (rets.size - 1) * 252) }
        val ultimo = filas.last().second; val prev = filas[filas.size - 2].second
        synchronized(cerrojo) {
            db.transaccion { for ((f, c) in filas) db.ejecutar("INSERT OR REPLACE INTO historico VALUES (?,?,?)", sym, f, c) }
            if (vol != null && vol > 0.01 && vol < 5) db.ejecutar("UPDATE instrumentos SET vol=? WHERE simbolo=?", vol, sym)
            db.ejecutar("INSERT OR REPLACE INTO precios VALUES (?,?,?,?,?)", sym, ultimo, ahoraS().toDouble(), prev, ultimo)
        }
        return jo("simbolo" to sym, "filas" to filas.size, "desde" to filas.first().first, "hasta" to filas.last().first, "ultimo_cierre" to ultimo,
            "volatilidad_anual" to (vol?.let { redondeo(it, 4) } ?: JSONObject.NULL))
    }

    // ------------------------------------------------------------ carteras
    fun carteras(): List<Map<String, Any?>> {
        var rows = db.consulta("SELECT * FROM carteras ORDER BY id")
        if (rows.isEmpty()) { crearCartera(); rows = db.consulta("SELECT * FROM carteras ORDER BY id") }
        return rows
    }

    fun crearCartera(nombre: String = "Cartera simulada", capital0: Any? = 10000.0, tarifa: String = "broker-online", modo: String = "simulado"): Map<String, Any?> {
        val capital = num(capital0)
        if (tarifa !in TARIFAS) throw IllegalArgumentException("tarifa desconocida: $tarifa. Disponibles: ${TARIFAS.keys.joinToString()}")
        if (modo !in setOf("simulado", "real")) throw IllegalArgumentException("modo debe ser «simulado» o «real»")
        if (capital < 0 || capital > 1e9) throw IllegalArgumentException("capital fuera de rango")
        val id = db.insertar("INSERT INTO carteras (nombre, modo, tarifa, capital_inicial, efectivo, creada) VALUES (?,?,?,?,?,?)",
            nombre, modo, tarifa, capital, capital, iso(ahoraS().toDouble()).substringBefore("+"))
        return cartera(id)
    }

    fun cartera(cid: Long?): Map<String, Any?> {
        val rows = carteras()
        if (cid == null || cid == 0L) return rows[0]
        return db.uno("SELECT * FROM carteras WHERE id=?", cid) ?: throw IllegalArgumentException("no existe la cartera $cid")
    }

    fun reiniciar(cid: Long?, capital: Any? = null): Map<String, Any?> {
        val c = cartera(cid)
        if (c.txt("modo") != "simulado") throw IllegalArgumentException("solo se reinician carteras simuladas")
        val cap = if (capital == null || capital == JSONObject.NULL) c.num("capital_inicial") else num(capital)
        synchronized(cerrojo) {
            for (t in listOf("ordenes", "operaciones", "lotes")) db.ejecutar("DELETE FROM $t WHERE cartera=?", c.ent("id"))
            db.ejecutar("UPDATE carteras SET capital_inicial=?, efectivo=? WHERE id=?", cap, cap, c.ent("id"))
        }
        return cartera(c.ent("id"))
    }

    fun posiciones(cid: Long?): List<JSONObject> {
        val c = cartera(cid)
        return db.consulta("SELECT simbolo, SUM(cantidad) q, SUM(cantidad*coste_unit_eur) coste FROM lotes WHERE cartera=? AND cantidad > 1e-12 GROUP BY simbolo ORDER BY simbolo", c.ent("id")).map { r ->
            val q = precio(r.txt("simbolo")); val f = fx(q.getString("divisa"))
            val valor = r.num("q") * q.getDouble("compra") / f; val coste = r.num("coste")
            jo("simbolo" to r.txt("simbolo"), "nombre" to q.getString("nombre"), "cantidad" to redondeo(r.num("q"), 8), "coste_medio_eur" to redondeo(coste / r.num("q"), 4),
                "coste_eur" to r2(coste), "precio" to q.getDouble("precio"), "divisa" to q.getString("divisa"), "valor_eur" to r2(valor),
                "plusvalia_eur" to r2(valor - coste), "plusvalia_pct" to if (coste != 0.0) redondeo((valor / coste - 1) * 100, 2) else 0.0,
                "variacion_dia_pct" to q.getDouble("variacion_pct"))
        }
    }

    fun resumen(cid: Long?): JSONObject {
        procesar()
        val c = cartera(cid); val pos = posiciones(c.ent("id"))
        val invertido = pos.sumOf { it.getDouble("valor_eur") }; val total = c.num("efectivo") + invertido
        val real = db.uno("SELECT COALESCE(SUM(ganancia_eur),0) g, COALESCE(SUM(comision_eur+impuestos_eur+cambio_eur),0) gastos FROM operaciones WHERE cartera=?", c.ent("id"))!!
        pos.forEach { it.put("peso_pct", if (total != 0.0) redondeo(it.getDouble("valor_eur") / total * 100, 2) else 0.0) }
        val ci = c.num("capital_inicial")
        return jo("cartera" to c.ent("id"), "nombre" to c.txt("nombre"), "modo" to c.txt("modo"), "tarifa" to c.txt("tarifa"), "efectivo_eur" to r2(c.num("efectivo")),
            "invertido_eur" to r2(invertido), "total_eur" to r2(total), "capital_inicial_eur" to r2(ci), "rentabilidad_pct" to if (ci != 0.0) redondeo((total / ci - 1) * 100, 2) else 0.0,
            "ganancia_realizada_eur" to r2(real.num("g")), "gastos_eur" to r2(real.num("gastos")), "posiciones" to JSONArray(pos),
            "ordenes_pendientes" to ordenes(c.ent("id"), true).length(), "aviso" to AVISO)
    }

    fun costes(cid: Long?, simbolo: String, lado: String, cantidad: Double, precio: Double): JSONObject {
        val c = cartera(cid); val inst = instrumento(simbolo)
        val tar = TARIFAS[c.txt("tarifa")] ?: TARIFAS["broker-online"]!!
        val f = fx(inst.txt("divisa")); val efectivo = cantidad * precio / f
        val merc = inst.txt("mercado")
        val tramo = if (merc == "CRIPTO") "cripto" else if (Horarios.MERCADOS[merc]!!.nacional) "nacional" else "internacional"
        val t = when (tramo) { "cripto" -> tar.cripto; "nacional" -> tar.nacional; else -> tar.internacional }
        var com = max(t.minimo, t.fijo + t.pct * efectivo)
        if (merc == "BME") com += 1.10 + 0.000024 * efectivo
        val imp = if (lado == "compra") efectivo * inst.num("impuesto_pct") else 0.0
        val cambio = if (inst.txt("divisa") != "EUR") efectivo * tar.cambioPct else 0.0
        return jo("efectivo_eur" to r2(efectivo), "comision_eur" to r2(com), "impuestos_eur" to r2(imp), "cambio_eur" to r2(cambio), "fx" to f, "tramo" to tramo)
    }

    private fun precioEjecucion(inst: Map<String, Any?>, q: JSONObject, lado: String, cantidad: Double): Pair<Double, Double> {
        val base = if (lado == "compra") q.getDouble("venta") else q.getDouble("compra")
        val diaria = inst.num("vol") / sqrt(252.0)
        val impacto = 0.1 * diaria * sqrt(max(cantidad, 0.0) / max(inst.num("adv"), 1.0))
        val ruido = abs(rng.nextGaussian() * inst.num("spread_bps") / 1e4 / 4)
        val fr = min(impacto + ruido, 0.05)
        val px = if (lado == "compra") base * (1 + fr) else base * (1 - fr)
        return px to abs(px - q.getDouble("precio")) * cantidad
    }

    fun ordenar(simbolo: String, lado0: String, cantidad0: Any?, tipo0: String = "mercado", limite0: Any? = null, stop0: Any? = null, validez: String = "dia",
                cartera: Long? = null, origen: String = ""): JSONObject {
        val c = cartera(cartera); val inst = instrumento(simbolo); val sym = inst.txt("simbolo"); val merc = inst.txt("mercado")
        val lado = mapOf("comprar" to "compra", "buy" to "compra", "vender" to "venta", "sell" to "venta")[lado0.lowercase()] ?: lado0.lowercase()
        val tipo = tipo0.lowercase().replace(" ", "_").replace("-", "_")
        if (lado !in setOf("compra", "venta")) throw IllegalArgumentException("lado debe ser «compra» o «venta»")
        if (tipo !in TIPOS) throw IllegalArgumentException("tipo de orden desconocido: $tipo. Disponibles: ${TIPOS.joinToString()}")
        if (validez !in setOf("dia", "hasta_cancelar")) throw IllegalArgumentException("validez debe ser «dia» o «hasta_cancelar»")
        val cantidad = num(cantidad0)
        val frac = merc == "CRIPTO"
        if (cantidad <= 0 || (!frac && abs(cantidad - Math.round(cantidad)) > 1e-9)) throw IllegalArgumentException("la cantidad debe ser positiva" + if (frac) "" else " y entera (títulos completos)")
        fun vacio(x: Any?) = x == null || x == JSONObject.NULL || x.toString().isEmpty()
        val limite = if (vacio(limite0)) null else num(limite0); val stop = if (vacio(stop0)) null else num(stop0)
        if (tipo in setOf("limitada", "stop_limitada") && (limite == null || limite == 0.0)) throw IllegalArgumentException("una orden limitada necesita precio límite")
        if (tipo in setOf("stop", "stop_limitada") && (stop == null || stop == 0.0)) throw IllegalArgumentException("una orden stop necesita precio de activación")
        val cid = c.ent("id")
        if (lado == "venta") {
            val disp = tenidos(cid, sym) - reservados(cid, sym)
            if (cantidad > disp + 1e-9) throw IllegalArgumentException("no tienes suficientes $sym para vender (${fmtG(disp)} disponibles); en esta mesa no se permiten ventas en corto")
        }
        var estimado = 0.0
        if (lado == "compra") {
            val q = precio(sym); val px = maxOf(q.getDouble("venta"), limite ?: 0.0, stop ?: 0.0)
            val g = costes(cid, sym, lado, cantidad, px)
            estimado = r2(g.getDouble("efectivo_eur") * 1.01 + g.getDouble("comision_eur") + g.getDouble("impuestos_eur") + g.getDouble("cambio_eur"))
            val reservado = db.uno("SELECT COALESCE(SUM(estimado_eur),0) e FROM ordenes WHERE cartera=? AND lado='compra' AND estado IN ('pendiente','por_confirmar','confirmada')", cid)!!.num("e")
            val libre = c.num("efectivo") - reservado
            if (estimado > libre + 1e-6) throw IllegalArgumentException("efectivo insuficiente: la orden necesita unos %.2f € y hay %.2f € libres".format(java.util.Locale.ROOT, estimado, libre) +
                if (reservado > 0) " (%.2f € reservados en otras órdenes)".format(java.util.Locale.ROOT, reservado) else "")
        }
        val t = ahoraS(); val s = Horarios.siguiente(merc, t)
        val expira = if (validez == "dia") s.second.toDouble() else (t + GTC_DIAS * 86400L).toDouble()
        val estado = if (c.txt("modo") == "real") "por_confirmar" else "pendiente"
        val oid = db.insertar("INSERT INTO ordenes (cartera, simbolo, lado, tipo, cantidad, limite, stop, validez, estado, creada, expira, origen, estimado_eur) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
            cid, sym, lado, tipo, cantidad, limite, stop, validez, estado, t.toDouble(), expira, origen, estimado)
        if (estado == "pendiente") procesar(oid)
        val o = orden(oid)
        if (estado == "por_confirmar") o.put("nota", "Cartera REAL: la orden NO se ha enviado a ningún bróker. Revísala y, si la quieres, confírmala tú escribiendo $CONFIRMACION en la app o la terminal; después la ejecutas en tu bróker y registras la ejecución.")
        else if (o.getString("estado") == "pendiente") o.put("nota", if (!Horarios.abierto(merc, t)) "${Horarios.MERCADOS[merc]!!.nombre} está cerrado: se ejecutará cuando abra (${Horarios.fmtLocal(merc, s.first)} hora local)"
            else "Orden en el libro: espera a que el precio la active")
        o.put("aviso", AVISO)
        return o
    }
    private fun fmtG(x: Double) = if (x == Math.floor(x)) x.toLong().toString() else x.toString()

    private fun tenidos(cid: Long, sym: String) = db.uno("SELECT COALESCE(SUM(cantidad),0) q FROM lotes WHERE cartera=? AND simbolo=?", cid, sym)!!.num("q")
    private fun reservados(cid: Long, sym: String) = db.uno("SELECT COALESCE(SUM(cantidad),0) q FROM ordenes WHERE cartera=? AND simbolo=? AND lado='venta' AND estado IN ('pendiente','por_confirmar','confirmada')", cid, sym)!!.num("q")

    fun orden(oid: Long): JSONObject {
        val o = fila(db.uno("SELECT * FROM ordenes WHERE id=?", oid) ?: throw IllegalArgumentException("no existe la orden $oid"))
        for (k in listOf("creada", "expira", "ejecutada")) if (!o.isNull(k) && o.optDouble(k, 0.0) != 0.0) o.put(k, iso(o.getDouble(k)))
        db.uno("SELECT * FROM operaciones WHERE orden=?", oid)?.let { o.put("operacion", fila(it)) }
        return o
    }

    fun ordenes(cartera: Long?, abiertas: Boolean = false): JSONArray {
        val c = cartera(cartera)
        val sql = "SELECT id FROM ordenes WHERE cartera=?" + (if (abiertas) " AND estado IN ('pendiente','por_confirmar','confirmada')" else "") + " ORDER BY id DESC LIMIT 200"
        return JSONArray(db.consulta(sql, c.ent("id")).map { orden(it.ent("id")) })
    }

    fun cancelar(oid: Long): JSONObject {
        synchronized(cerrojo) {
            val o = db.uno("SELECT * FROM ordenes WHERE id=?", oid) ?: throw IllegalArgumentException("no existe la orden $oid")
            if (o.txt("estado") !in setOf("pendiente", "por_confirmar", "confirmada")) throw IllegalArgumentException("la orden $oid ya está ${o.txt("estado")}")
            db.ejecutar("UPDATE ordenes SET estado='cancelada', motivo='cancelada por el usuario' WHERE id=?", oid)
        }
        return orden(oid)
    }

    fun procesar(solo: Long? = null): List<Long> {
        val hechas = ArrayList<Long>()
        synchronized(cerrojo) {
            val sql = "SELECT o.* FROM ordenes o JOIN carteras c ON c.id=o.cartera WHERE o.estado='pendiente' AND c.modo='simulado'" + (if (solo != null) " AND o.id=?" else "") + " ORDER BY o.id"
            val rows = if (solo != null) db.consulta(sql, solo) else db.consulta(sql)
            for (o in rows) if (procesarUna(o.toMutableMap())) hechas.add(o.ent("id"))
        }
        return hechas
    }

    private fun poner(oid: Long, vararg kv: Pair<String, Any?>) = db.ejecutar("UPDATE ordenes SET ${kv.joinToString(", ") { "${it.first}=?" }} WHERE id=?", *kv.map { it.second }.toTypedArray(), oid)

    private fun procesarUna(o: MutableMap<String, Any?>): Boolean {
        val inst = instrumento(o.txt("simbolo")); val t = ahoraS(); val merc = inst.txt("mercado"); val oid = o.ent("id")
        if (!Horarios.abierto(merc, t)) { if (t >= o.num("expira")) poner(oid, "estado" to "caducada", "motivo" to "fin de la validez sin ejecutarse"); return false }
        val q = precio(o.txt("simbolo"))
        if (t >= o.num("expira")) { poner(oid, "estado" to "caducada", "motivo" to "fin de la validez sin ejecutarse"); return false }
        val compra = o.txt("lado") == "compra"
        val ref = if (compra) q.getDouble("venta") else q.getDouble("compra")
        if (o.txt("tipo") in setOf("stop", "stop_limitada") && o.ent("activada") == 0L) {
            if ((compra && q.getDouble("precio") >= o.num("stop")) || (!compra && q.getDouble("precio") <= o.num("stop"))) { poner(oid, "activada" to 1); o["activada"] = 1L } else return false
        }
        var (px, desl) = precioEjecucion(inst, q, o.txt("lado"), o.num("cantidad"))
        if (o.txt("tipo") in setOf("limitada", "stop_limitada")) {
            if ((compra && ref > o.num("limite")) || (!compra && ref < o.num("limite"))) return false
            px = if (compra) min(px, o.num("limite")) else max(px, o.num("limite"))
            desl = abs(px - q.getDouble("precio")) * o.num("cantidad")
        }
        return ejecutar(o, px, desl / fx(inst.txt("divisa")))
    }

    private fun ejecutar(o: Map<String, Any?>, px: Double, deslEur: Double, gastos: JSONObject? = null): Boolean {
        val c = cartera(o.ent("cartera")); val cid = c.ent("id")
        val sym = o.txt("simbolo"); val qty = o.num("cantidad"); val compra = o.txt("lado") == "compra"
        val g = gastos ?: costes(cid, sym, o.txt("lado"), qty, px)
        val fees = g.getDouble("comision_eur") + g.getDouble("impuestos_eur") + g.getDouble("cambio_eur")
        val total = if (compra) g.getDouble("efectivo_eur") + fees else g.getDouble("efectivo_eur") - fees
        var aviso = ""; var ganancia: Double? = null
        val ahora = ahoraS().toDouble(); val dosMeses = 61 * 86400
        synchronized(cerrojo) {
            if (compra && total > c.num("efectivo") + 1e-6) {
                db.ejecutar("UPDATE ordenes SET estado='rechazada', motivo=? WHERE id=?", "efectivo insuficiente: hacen falta %.2f € y hay %.2f €".format(java.util.Locale.ROOT, total, c.num("efectivo")), o.ent("id"))
                return false
            }
            db.transaccion {
                if (compra) {
                    db.ejecutar("INSERT INTO lotes (cartera, simbolo, cantidad, coste_unit_eur, ts) VALUES (?,?,?,?,?)", cid, sym, qty, total / qty, ahora)
                    if (db.uno("SELECT 1 AS x FROM operaciones WHERE cartera=? AND simbolo=? AND lado='venta' AND ganancia_eur < 0 AND ts >= ?", cid, sym, ahora - dosMeses) != null)
                        aviso = "Recompra antes de dos meses tras vender con pérdidas: esa pérdida no se puede compensar en el IRPF hasta que vendas estos títulos (art. 33.5 LIRPF)."
                } else {
                    var quedan = qty; var coste = 0.0
                    for (lote in db.consulta("SELECT * FROM lotes WHERE cartera=? AND simbolo=? AND cantidad > 1e-12 ORDER BY ts, id", cid, sym)) {
                        val toma = min(quedan, lote.num("cantidad")); coste += toma * lote.num("coste_unit_eur")
                        db.ejecutar("UPDATE lotes SET cantidad=? WHERE id=?", lote.num("cantidad") - toma, lote.ent("id"))
                        quedan -= toma; if (quedan <= 1e-12) break
                    }
                    if (quedan > 1e-9) throw IllegalArgumentException("no hay suficientes $sym para vender")
                    db.ejecutar("DELETE FROM lotes WHERE cartera=? AND cantidad <= 1e-12", cid)
                    ganancia = r2(total - coste)
                    if (ganancia!! < 0 && db.uno("SELECT 1 AS x FROM lotes WHERE cartera=? AND simbolo=? AND cantidad > 1e-12 AND ts >= ?", cid, sym, ahora - dosMeses) != null)
                        aviso = "Pérdida con compras de este valor en los dos meses anteriores: no podrás compensarla en el IRPF hasta vender esos títulos (art. 33.5 LIRPF)."
                }
                db.ejecutar("UPDATE carteras SET efectivo=? WHERE id=?", r2(if (compra) c.num("efectivo") - total else c.num("efectivo") + total), cid)
                db.ejecutar("INSERT INTO operaciones (cartera, orden, simbolo, lado, cantidad, precio, fx, efectivo_eur, comision_eur, impuestos_eur, cambio_eur, deslizamiento_eur, total_eur, ganancia_eur, aviso, ts) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    cid, o.ent("id"), sym, o.txt("lado"), qty, px, g.getDouble("fx"), g.getDouble("efectivo_eur"), g.getDouble("comision_eur"), g.getDouble("impuestos_eur"),
                    g.getDouble("cambio_eur"), r2(deslEur), r2(total), ganancia, aviso, ahora)
                db.ejecutar("UPDATE ordenes SET estado='ejecutada', precio_ejec=?, ejecutada=? WHERE id=?", px, ahora, o.ent("id"))
            }
        }
        log.info("Orden ${o.ent("id")} ejecutada: ${o.txt("lado")} $qty $sym a $px")
        return true
    }

    fun operaciones(cartera: Long?, limite: Int = 100): JSONArray {
        val c = cartera(cartera)
        return JSONArray(db.consulta("SELECT * FROM operaciones WHERE cartera=? ORDER BY ts DESC, id DESC LIMIT ?", c.ent("id"), limite).map { fila(it).put("fecha", iso(it.num("ts"))) })
    }

    fun informeFiscal(cartera: Long?, anio0: Int?): JSONObject {
        val c = cartera(cartera)
        val y = anio0?.takeIf { it > 0 } ?: LocalDateTime.ofEpochSecond(ahoraS(), 0, ZoneOffset.UTC).year
        val a = LocalDate.of(y, 1, 1).atStartOfDay().toEpochSecond(ZoneOffset.UTC); val b = LocalDate.of(y + 1, 1, 1).atStartOfDay().toEpochSecond(ZoneOffset.UTC)
        val rows = db.consulta("SELECT simbolo, SUM(ganancia_eur) g, COUNT(*) n, SUM(CASE WHEN aviso!='' THEN 1 ELSE 0 END) av FROM operaciones WHERE cartera=? AND lado='venta' AND ts>=? AND ts<? GROUP BY simbolo",
            c.ent("id"), a.toDouble(), b.toDouble())
        return jo("cartera" to c.ent("id"), "modo" to c.txt("modo"), "anio" to y, "por_valor" to filas(rows), "neto_eur" to r2(rows.sumOf { it.num("g") }),
            "nota" to "Orientativo: en la Renta las ganancias y pérdidas por transmisión de acciones, ETF y criptoactivos van a la base del ahorro. Los tramos y la normativa foral cambian: confírmalo con tu asesor fiscal. En simulado no hay nada que declarar.",
            "aviso" to AVISO)
    }

    fun confirmar(oid: Long, confirmacion: String): JSONObject {
        if (confirmacion.trim().uppercase() != CONFIRMACION) throw falla(403, "para confirmar una orden real escribe exactamente $CONFIRMACION")
        val o = db.uno("SELECT * FROM ordenes WHERE id=?", oid)
        if (o == null || o.txt("estado") != "por_confirmar") throw IllegalArgumentException("la orden $oid no está por confirmar")
        poner(oid, "estado" to "confirmada", "motivo" to "confirmada por el usuario; ejecútala en tu bróker y registra la ejecución")
        return orden(oid)
    }

    fun registrarEjecucion(oid: Long, precio0: Any?, comision: Any? = 0.0, impuestos0: Any? = null, fx0: Any? = null): JSONObject {
        val o = db.uno("SELECT * FROM ordenes WHERE id=?", oid)
        if (o == null || o.txt("estado") != "confirmada") throw IllegalArgumentException("la orden $oid no está confirmada")
        val inst = instrumento(o.txt("simbolo"))
        fun vacio(x: Any?) = x == null || x == JSONObject.NULL || x.toString().isEmpty() || x.toString() == "0"
        val tasa = if (vacio(fx0)) fx(inst.txt("divisa")) else num(fx0); val px = num(precio0)
        if (px <= 0 || tasa <= 0) throw IllegalArgumentException("precio y tipo de cambio deben ser positivos")
        val efectivo = o.num("cantidad") * px / tasa
        val imp = if (impuestos0 == null || impuestos0 == JSONObject.NULL || impuestos0.toString().isEmpty()) (if (o.txt("lado") == "compra") efectivo * inst.num("impuesto_pct") else 0.0) else num(impuestos0)
        val g = jo("efectivo_eur" to r2(efectivo), "comision_eur" to r2(num(comision ?: 0.0)), "impuestos_eur" to r2(imp), "cambio_eur" to 0.0, "fx" to tasa)
        if (!ejecutar(o, px, 0.0, g)) throw IllegalArgumentException(orden(oid).optString("motivo"))
        return orden(oid)
    }
}
