package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

/*
 * Informes oficiales de empresas cotizadas en Estados Unidos (nexus/office/bolsa_informes.py, SEC EDGAR): lista de
 * presentaciones, texto por apartados, impulsores con citas literales verificadas y cifras XBRL. EDGAR pide que el
 * cliente se identifique: se usa un nombre generico (bolsa.sec_agente), nunca datos del usuario.
 */
class InformesSec(val n: Nucleo) {
    companion object {
        const val AGENTE = "AgenteIA/4.7 (consulta personal de informes; contacto en la configuracion)"
        val IMPULSORES = linkedMapOf(
            "demanda" to ("Demanda y ventas" to listOf("demand", "sales volume", "net sales", "revenue growth", "unit sales", "orders", "bookings", "backlog", "customer adoption")),
            "precios" to ("Precios" to listOf("pricing", "price increase", "price reduction", "average selling price", "discounting", "promotional")),
            "costes" to ("Costes" to listOf("cost of sales", "input costs", "inflation", "raw material", "freight", "component costs", "operating expenses", "cost reduction", "restructuring")),
            "margenes" to ("Márgenes" to listOf("gross margin", "operating margin", "margin expansion", "margin compression", "profitability")),
            "competencia" to ("Competencia" to listOf("competition", "competitor", "competitive", "market share", "new entrants")),
            "regulacion" to ("Regulación" to listOf("regulation", "regulatory", "antitrust", "compliance", "legislation", "tariff", "export control", "data protection", "privacy law")),
            "litigios" to ("Litigios" to listOf("litigation", "lawsuit", "legal proceeding", "settlement", "class action", "subpoena", "investigation by")),
            "divisa" to ("Divisa" to listOf("foreign currency", "exchange rate", "currency fluctuation", "stronger u.s. dollar", "weaker u.s. dollar", "hedging")),
            "tipos_interes" to ("Tipos de interés" to listOf("interest rate", "interest expense", "borrowing cost", "monetary policy")),
            "deuda_liquidez" to ("Deuda y liquidez" to listOf("indebtedness", "liquidity", "credit facility", "debt maturities", "covenant", "refinanc", "cash and cash equivalents", "free cash flow")),
            "cadena_suministro" to ("Cadena de suministro" to listOf("supply chain", "supplier", "shortage", "single-source", "manufacturing capacity", "logistics", "inventory")),
            "mano_obra" to ("Personal" to listOf("labor", "workforce", "headcount", "talent", "employees", "layoff", "union", "wage")),
            "tecnologia_ia" to ("Tecnología e IA" to listOf("artificial intelligence", "machine learning", "generative ai", "cloud", "data center", "semiconductor", "research and development", "innovation")),
            "ciberseguridad" to ("Ciberseguridad" to listOf("cybersecurity", "cyberattack", "data breach", "ransomware", "security incident")),
            "clima_energia" to ("Clima y energía" to listOf("climate", "emissions", "energy costs", "renewable", "natural disaster", "extreme weather")),
            "geopolitica" to ("Geopolítica" to listOf("geopolitical", "sanctions", "war", "conflict", "china", "taiwan", "trade tension", "political instability")),
            "adquisiciones" to ("Adquisiciones" to listOf("acquisition", "merger", "divestiture", "integration of", "goodwill impairment")),
            "accionista" to ("Retribución al accionista" to listOf("share repurchase", "buyback", "dividend", "capital return")),
            "inversion" to ("Inversión" to listOf("capital expenditure", "capex", "investment in", "capacity expansion", "new facilities")),
            "clientes" to ("Concentración de clientes" to listOf("significant customer", "customer concentration", "largest customers", "a small number of customers")),
            "perspectivas" to ("Perspectivas" to listOf("we expect", "outlook", "guidance", "we anticipate", "we believe that", "going forward", "fiscal year 20")))
        val POSITIVAS = listOf("increase", "increased", "growth", "grew", "higher", "improve", "improved", "strong", "record", "expand", "expansion", "benefit", "favorable", "gain", "accelerat", "exceed", "robust")
        val NEGATIVAS = listOf("decrease", "decreased", "decline", "declined", "lower", "adverse", "adversely", "weak", "loss", "impairment", "risk", "uncertain", "unfavorable", "harm",
            "shortage", "delay", "disrupt", "pressure", "could reduce", "negatively")
        val CONCEPTOS = linkedMapOf("ingresos" to listOf("Revenues", "RevenueFromContractWithCustomerExcludingAssessedTax", "SalesRevenueNet"), "beneficio_bruto" to listOf("GrossProfit"),
            "resultado_explotacion" to listOf("OperatingIncomeLoss"), "beneficio_neto" to listOf("NetIncomeLoss"), "bpa_diluido" to listOf("EarningsPerShareDiluted"),
            "flujo_operativo" to listOf("NetCashProvidedByUsedInOperatingActivities"), "inversion_capital" to listOf("PaymentsToAcquirePropertyPlantAndEquipment"),
            "efectivo" to listOf("CashAndCashEquivalentsAtCarryingValue"), "deuda_largo_plazo" to listOf("LongTermDebtNoncurrent", "LongTermDebt"), "activos" to listOf("Assets"),
            "pasivos" to listOf("Liabilities"), "patrimonio" to listOf("StockholdersEquity"), "acciones" to listOf("CommonStockSharesOutstanding", "EntityCommonStockSharesOutstanding"),
            "investigacion_desarrollo" to listOf("ResearchAndDevelopmentExpense"))
        val APARTADOS = listOf("negocio" to "item\\s*1\\.?\\s*business", "riesgos" to "item\\s*1a\\.?\\s*risk\\s*factors", "analisis_direccion" to "item\\s*[27]\\.?\\s*management.s\\s*discussion",
            "riesgo_mercado" to "item\\s*(?:7a|3)\\.?\\s*quantitative\\s*and\\s*qualitative", "litigios" to "item\\s*(?:3|1)\\.?\\s*legal\\s*proceedings")
    }
    private val cache = ConcurrentHashMap<String, Pair<Double, String>>()

    private fun pedir(url: String, ttl: Double): String {
        val ya = ahora(); cache[url]?.let { if (ya - it.first < ttl) return it.second }
        val agente = n.config.texto("bolsa.sec_agente").ifEmpty { AGENTE }
        val r = Red.pedir(url, cabeceras = mapOf("User-Agent" to agente), timeoutMs = 25000, max = 60_000_000)
        if (r.codigo >= 400) throw IllegalArgumentException("EDGAR respondió ${r.codigo}")
        cache[url] = ya to r.texto
        if (cache.size > 60) cache.entries.sortedBy { it.value.first }.take(20).forEach { cache.remove(it.key) }
        return r.texto
    }

    fun cik(simbolo: String): JSONObject {
        val sym = simbolo.trim().uppercase().replace(".", "-")
        val d = JSONObject(pedir("https://www.sec.gov/files/company_tickers.json", 86400.0))
        for (k in d.keys()) { val v = d.getJSONObject(k); if (v.optString("ticker").uppercase() == sym) return jo("cik" to v.getLong("cik_str"), "simbolo" to sym, "nombre" to v.optString("title", sym)) }
        throw IllegalArgumentException("EDGAR no conoce el símbolo $sym (solo hay empresas que presentan informes en Estados Unidos)")
    }
    private fun cik10(e: JSONObject) = "%010d".format(e.getLong("cik"))

    fun presentaciones(simbolo: String, tipos: List<String>?, limite: Int = 12): JSONObject {
        val e = cik(simbolo); val d = JSONObject(pedir("https://data.sec.gov/submissions/CIK${cik10(e)}.json", 1800.0))
        val rec = d.optJSONObject("filings")?.optJSONObject("recent") ?: JSONObject()
        val quiero = tipos?.map { it.uppercase() }?.toSet() ?: emptySet()
        val formas = rec.optJSONArray("form") ?: JSONArray(); val filas = JSONArray()
        fun col(k: String, i: Int) = rec.optJSONArray(k)?.optString(i) ?: ""
        for (i in 0 until formas.length()) {
            val f = formas.getString(i); if (quiero.isNotEmpty() && f.uppercase() !in quiero) continue
            val acc = col("accessionNumber", i)
            filas.put(jo("tipo" to f, "fecha" to col("filingDate", i), "periodo" to col("reportDate", i), "descripcion" to col("primaryDocDescription", i), "acceso" to acc,
                "url" to "https://www.sec.gov/Archives/edgar/data/${e.getLong("cik")}/${acc.replace("-", "")}/${col("primaryDocument", i)}"))
            if (filas.length() >= limite) break
        }
        return JSONObject(e.toString()).put("sector", d.optString("sicDescription")).put("ejercicio_acaba", d.optString("fiscalYearEnd")).put("presentaciones", filas).put("fuente", "SEC EDGAR")
    }

    fun limpiar(doc0: String): String {
        var doc = doc0.replace(Regex("(?is)<(script|style|ix:header|head)\\b.*?</\\1>"), " ")
        doc = doc.replace(Regex("(?i)<(br|/p|/div|/tr|/li|/h[1-6])\\s*/?>"), "\n")
        doc = doc.replace(Regex("<[^>]+>"), " ").replace("&nbsp;", " ").replace("&#160;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&#8217;", "’").replace("&#8220;", "“").replace("&#8221;", "”").replace("\u00a0", " ")
            .replace(Regex("&#(\\d+);")) { it.groupValues[1].toIntOrNull()?.let { c -> String(Character.toChars(c)) } ?: it.value }
        doc = doc.replace(Regex("[ \\t\\r\\u000c]+"), " ")
        return doc.replace(Regex("\\n\\s*\\n+"), "\n").trim()
    }
    fun apartados(texto: String): LinkedHashMap<String, String> {
        val marcas = ArrayList<Pair<Int, String>>()
        for ((nom, pat) in APARTADOS) Regex(pat, RegexOption.IGNORE_CASE).findAll(texto).forEach { marcas.add(it.range.first to nom) }
        val cortes = (Regex("(?im)^\\s*item\\s*\\d+[ab]?\\.").findAll(texto).map { it.range.first }.toSet() + marcas.map { it.first }).sorted()
        val out = LinkedHashMap<String, String>()
        for ((pos, nom) in marcas) { val fin = cortes.firstOrNull { it > pos + 40 } ?: texto.length; val t = texto.substring(pos, fin).trim(); if (t.length > (out[nom]?.length ?: 0)) out[nom] = t }
        return out
    }
    fun frases(t: String): List<String> = t.replace(Regex("\\s+"), " ").split(Regex("(?<=[.!?])\\s+(?=[A-Z(\"“])")).map { it.trim() }.filter { it.length in 60..600 }
    private fun normal(s: String) = s.replace(Regex("\\s+"), " ").trim().lowercase()
    private fun cuenta(t: String, w: String): Int { var c = 0; var i = t.indexOf(w); while (i >= 0) { c++; i = t.indexOf(w, i + w.length) }; return c }
    fun verificarCitas(texto: String, citas: List<String>): JSONArray { val base = normal(texto); return JSONArray(citas.map { jo("cita" to it, "verificada" to (it.isNotBlank() && normal(it) in base)) }) }

    fun impulsores(texto: String, por: Int = 2, tope: Int = 16): JSONArray {
        data class F(val peso: Double, val sentido: String, val f: String)
        val grupos = linkedMapOf<String, MutableList<F>>()
        for (f in frases(texto)) {
            val b = f.lowercase(); val pos = POSITIVAS.sumOf { cuenta(b, it) }; val neg = NEGATIVAS.sumOf { cuenta(b, it) }
            for ((clave, v) in IMPULSORES) {
                val ac = v.second.count { it in b }; if (ac == 0) continue
                val cifras = Regex("\\d+(?:\\.\\d+)?\\s?%|\\$\\s?\\d").findAll(f).count()
                val peso = ac * 2 + cifras * 1.5 + minOf(pos + neg, 4) * 0.5 - if (b.startsWith("we may") || b.startsWith("if we")) 0.6 else 0.0
                grupos.getOrPut(clave) { ArrayList() }.add(F(peso, if (pos > neg) "impulso" else if (neg > pos) "freno" else "neutro", f))
            }
        }
        val base = normal(texto); val out = ArrayList<JSONObject>()
        for ((clave, l) in grupos) {
            val citas = JSONArray(); val vistos = HashSet<String>()
            for (x in l.sortedBy { -it.peso }) { if (normal(x.f) !in base || !vistos.add(x.f.take(60))) continue
                citas.put(jo("cita" to x.f, "sentido" to x.sentido, "peso" to redondeo(x.peso, 1), "verificada" to true)); if (citas.length() >= por) break }
            if (citas.length() > 0) { val af = l.count { it.sentido == "impulso" }; val ec = l.count { it.sentido == "freno" }
                out.add(jo("impulsor" to clave, "nombre" to IMPULSORES[clave]!!.first, "menciones" to l.size, "a_favor" to af, "en_contra" to ec,
                    "balance" to if (af > ec * 1.3) "impulso" else if (ec > af * 1.3) "freno" else "mixto", "citas" to citas)) }
        }
        return JSONArray(out.sortedBy { -it.getInt("menciones") }.take(tope))
    }
    fun novedades(nuevo: String, anterior: String, tope: Int = 12): List<String> {
        val antes = frases(anterior).map { normal(it).take(160) }.toSet()
        return frases(nuevo).filter { normal(it).take(160) !in antes }.sortedBy { f -> -IMPULSORES.values.sumOf { v -> v.second.count { it in f.lowercase() } } }.take(tope)
    }
    fun leerInforme(simbolo: String, tipo: String = "10-K", indice: Int = 0, comparar: Boolean = false): JSONObject {
        val p = presentaciones(simbolo, listOf(tipo), maxOf(2, indice + 2)); val l = p.getJSONArray("presentaciones")
        if (l.length() <= indice) throw IllegalArgumentException("${p.getString("nombre")} no tiene un informe $tipo en esa posición")
        val pres = l.getJSONObject(indice); val texto = limpiar(pedir(pres.getString("url"), 86400.0)); val ap = apartados(texto)
        val cuerpo = listOf("analisis_direccion", "riesgos", "negocio").joinToString("\n") { ap[it] ?: "" }.ifBlank { texto }
        val out = jo("simbolo" to p.getString("simbolo"), "nombre" to p.getString("nombre"), "informe" to pres, "caracteres" to texto.length,
            "apartados" to JSONObject(ap.mapValues { it.value.length }), "impulsores" to impulsores(cuerpo), "fuente" to "SEC EDGAR",
            "nota" to "Las citas son literales del informe (en inglés) y se han comprobado contra el texto original. La clasificación en impulsores es léxica, no una opinión.")
        if (comparar && l.length() > indice + 1) { val ap2 = apartados(limpiar(pedir(l.getJSONObject(indice + 1).getString("url"), 86400.0)))
            out.put("riesgos_nuevos", JSONArray(if (ap["riesgos"] != null) novedades(ap["riesgos"]!!, ap2["riesgos"] ?: "") else emptyList())); out.put("comparado_con", l.getJSONObject(indice + 1)) }
        return out
    }
    fun textoInforme(simbolo: String, tipo: String, apartado: String, indice: Int, desde: Int, largo: Int): JSONObject {
        val p = presentaciones(simbolo, listOf(tipo), indice + 1); val l = p.getJSONArray("presentaciones")
        if (l.length() <= indice) throw IllegalArgumentException("${p.getString("nombre")} no tiene un informe $tipo en esa posición")
        val pres = l.getJSONObject(indice); val texto = limpiar(pedir(pres.getString("url"), 86400.0)); val ap = apartados(texto); val cuerpo = ap[apartado] ?: texto
        val d0 = desde.coerceIn(0, cuerpo.length); val fin = minOf(cuerpo.length, d0 + largo.coerceIn(500, 20000))
        return jo("simbolo" to p.getString("simbolo"), "informe" to pres, "apartado" to if (apartado in ap) apartado else "completo", "apartados_disponibles" to JSONArray(ap.keys.toList()),
            "total" to cuerpo.length, "desde" to d0, "texto" to cuerpo.substring(d0, fin), "fuente" to "SEC EDGAR")
    }
    fun cifras(simbolo: String, anuales: Boolean = true, limite: Int = 6): JSONObject {
        val e = cik(simbolo); val d = JSONObject(pedir("https://data.sec.gov/api/xbrl/companyfacts/CIK${cik10(e)}.json", 21600.0))
        val hechos = d.optJSONObject("facts") ?: JSONObject(); val gaap = JSONObject()
        for (g in listOf("dei", "ifrs-full", "us-gaap")) hechos.optJSONObject(g)?.let { o -> for (k in o.keys()) gaap.put(k, o.get(k)) }
        val series = linkedMapOf<String, MutableMap<String, JSONObject>>()
        fun dias(a: String, b: String) = try { ChronoUnit.DAYS.between(LocalDate.parse(a), LocalDate.parse(b)).toDouble() } catch (_: Exception) { null }
        for ((nombre, alts) in CONCEPTOS) {
            for (c in alts) {
                val u = gaap.optJSONObject(c)?.optJSONObject("units") ?: continue
                val datos = u.keys().asSequence().firstOrNull { it in setOf("USD", "USD/shares", "shares", "EUR") }?.let { u.getJSONArray(it) } ?: continue
                for (x in datos.objetos()) {
                    val forma = x.optString("form"); val anual = forma.startsWith("10-K") || forma.startsWith("20-F") || forma.startsWith("40-F")
                    if (anual != anuales || x.isNull("val") || !x.has("val")) continue
                    val di = if (x.has("start") && x.has("end")) dias(x.getString("start"), x.getString("end")) else null
                    if (di != null && ((anuales && di < 300) || (!anuales && di > 100))) continue
                    val fin = x.optString("end"); val prev = series.getOrPut(nombre) { LinkedHashMap() }[fin]
                    if (prev == null || x.optString("filed") > prev.getString("presentado")) series[nombre]!![fin] = jo("valor" to x.get("val"), "presentado" to x.optString("filed"), "informe" to forma, "acceso" to x.optString("accn"))
                }
                if (!series[nombre].isNullOrEmpty()) break
            }
        }
        val fechas = series.values.flatMap { it.keys }.toSortedSet().reversed().take(limite)
        val filas = fechas.map { f -> val fila = jo("periodo" to f)
            for (nm in CONCEPTOS.keys) series[nm]?.get(f)?.let { fila.put(nm, it.get("valor")) }
            if (fila.optDouble("ingresos", 0.0) != 0.0 && fila.has("beneficio_neto")) fila.put("margen_neto_pct", redondeo(fila.getDouble("beneficio_neto") / fila.getDouble("ingresos") * 100, 2))
            if (fila.has("flujo_operativo") && fila.has("inversion_capital")) fila.put("flujo_caja_libre", fila.getDouble("flujo_operativo") - fila.getDouble("inversion_capital"))
            fila }
        for (i in 0 until filas.size - 1) { val a = filas[i]; val b = filas[i + 1]
            if (a.optDouble("ingresos", 0.0) != 0.0 && b.optDouble("ingresos", 0.0) != 0.0) a.put("crecimiento_ingresos_pct", redondeo((a.getDouble("ingresos") / b.getDouble("ingresos") - 1) * 100, 2)) }
        if (filas.isEmpty()) throw IllegalArgumentException("EDGAR no tiene cifras XBRL ${if (anuales) "anuales" else "trimestrales"} de ${e.getString("simbolo")}")
        return JSONObject(e.toString()).put("periodicidad", if (anuales) "anual" else "trimestral").put("filas", JSONArray(filas)).put("fuente", "SEC EDGAR (XBRL)")
            .put("nota", "Cifras tal como las presentó la empresa, en su divisa de presentación.")
    }

    fun ejecutar(a: JSONObject): JSONObject {
        val acc = a.optString("accion", "lista"); val sym = a.optString("simbolo"); val tipo = a.optString("tipo", "10-K").ifEmpty { "10-K" }; val ind = a.optInt("indice", 0)
        return when (acc) {
            "leer" -> leerInforme(sym, tipo, ind, a.optBoolean("comparar"))
            "texto" -> textoInforme(sym, tipo, a.optString("apartado", "analisis_direccion").ifEmpty { "analisis_direccion" }, ind, a.optInt("desde", 0), a.optInt("largo", 6000).let { if (it == 0) 6000 else it })
            "cifras" -> cifras(sym, !a.optBoolean("trimestral"), a.optInt("limite", 6).let { if (it == 0) 6 else it })
            "verificar" -> { val t = textoInforme(sym, tipo, "completo", ind, 0, 20000); val completo = limpiar(pedir(t.getJSONObject("informe").getString("url"), 86400.0))
                jo("citas" to verificarCitas(completo, a.optJSONArray("citas")?.textos() ?: emptyList()), "informe" to t.get("informe")) }
            else -> { val ti = a.opt("tipos"); presentaciones(sym, when (ti) { is JSONArray -> ti.textos(); is String -> ti.split(Regex("[,; ]+")).filter { it.isNotBlank() }; else -> null }, a.optInt("limite", 12).let { if (it == 0) 12 else it }) }
        }
    }
}
