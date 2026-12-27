package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * Agente de bolsa autonomo (nexus/office/bolsa_agente.py): gestiona su propia cartera SIMULADA con precios reales
 * cuando hay conexion. Nunca envia ordenes reales.
 */
class AgenteBolsa(val n: Nucleo, val b: Bolsa) {
    companion object {
        const val NOMBRE_CARTERA = "Agente autónomo (simulada)"
        const val ORIGEN = "agente-autonomo"
        val FACTORES = listOf("tendencia", "momento", "rsi", "volatilidad")
        val PESOS_INICIALES = mapOf("tendencia" to 1.0, "momento" to 1.0, "rsi" to 0.6, "volatilidad" to 0.4)
        const val UMBRAL_COMPRA = 0.9
        const val RSI_MAX_COMPRA = 80.0
        const val ESPERA_RECOMPRA_S = 6 * 3600.0
        const val MIN_PUNTOS = 30
        val ESQUEMA = listOf(
            "CREATE TABLE IF NOT EXISTS agente_estado (clave TEXT PRIMARY KEY, valor TEXT)",
            "CREATE TABLE IF NOT EXISTS agente_diario (id INTEGER PRIMARY KEY, ts REAL, tipo TEXT, simbolo TEXT, texto TEXT, datos TEXT)",
            "CREATE TABLE IF NOT EXISTS agente_valor (ts REAL PRIMARY KEY, total_eur REAL, efectivo_eur REAL)",
            "CREATE TABLE IF NOT EXISTS agente_posiciones (simbolo TEXT PRIMARY KEY, entrada REAL, stop REAL, objetivo REAL, atr REAL, orden_stop INTEGER, orden_entrada INTEGER, abierta REAL, factores TEXT)")

        fun atr(pts: List<JSONObject>, k: Int = 14): Double? {
            if (pts.size <= k) return null
            val a = pts.subList(pts.size - k - 1, pts.size - 1); val c = pts.takeLast(k)
            return (0 until k).sumOf { i ->
                val p = c[i]; val px = p.getDouble("precio"); val hi = p.optDouble("maximo", px); val lo = p.optDouble("minimo", px); val prev = a[i].getDouble("precio")
                max(hi - lo, max(abs(hi - prev), abs(lo - prev)))
            } / k
        }
        fun volatilidad(x: List<Double>, k: Int = 20): Double? {
            if (x.size <= k) return null
            val r = x.subList(x.size - k - 1, x.size).zipWithNext().filter { it.first > 0 && it.second > 0 }.map { ln(it.second / it.first) }
            if (r.size < 2) return null
            val m = r.average(); return sqrt(r.sumOf { (it - m) * (it - m) } / (r.size - 1))
        }
        fun analizar(pts: List<JSONObject>): JSONObject? {
            val x = pts.map { it.optDouble("precio", 0.0) }.filter { it != 0.0 && !it.isNaN() }
            if (x.size < MIN_PUNTOS) return null
            val s20 = Lab.sma(x, 20)!!; val s50 = Lab.sma(x, min(50, x.size))!!
            val r = Lab.rsi(x); val a = atr(pts); val v = volatilidad(x)
            val last = x.last(); val roc = if (x.size > 21) last / x[x.size - 21] - 1 else 0.0; val vol = v ?: 0.02
            val fTend = (if (last > s50) 1.0 else -1.0) * 0.5 + (if (s20 > s50) 0.5 else -0.5)
            val fMom = (roc / (vol * sqrt(20.0) * 1.5)).coerceIn(-1.0, 1.0)
            val fRsi = if (r == null) 0.0 else if (r in 45.0..68.0) 1.0 else if (r >= 78 || r <= 25) -1.0 else if (r < 45) 0.3 else -0.3
            val fVol = ((0.025 - vol) / 0.02).coerceIn(-1.0, 1.0)
            return jo("precio" to last, "sma20" to s20, "sma50" to s50, "rsi" to (r ?: JSONObject.NULL), "atr" to (a ?: (last * vol)), "vol_diaria" to vol, "roc20" to roc,
                "factores" to jo("tendencia" to fTend, "momento" to fMom, "rsi" to fRsi, "volatilidad" to fVol))
        }
        fun correlacion(x: List<Double>, y: List<Double>): Double? {
            val k = min(x.size, y.size); if (k < 31) return null
            var a = Lab.rentabilidades(x.takeLast(k)); var c = Lab.rentabilidades(y.takeLast(k))
            val m = min(a.size, c.size); a = a.takeLast(m); c = c.takeLast(m)
            val ma = a.average(); val mc = c.average()
            val va = a.sumOf { (it - ma) * (it - ma) }; val vc = c.sumOf { (it - mc) * (it - mc) }
            if (va <= 0 || vc <= 0) return null
            return a.indices.sumOf { (a[it] - ma) * (c[it] - mc) } / sqrt(va * vc)
        }
        /** VaR historico al 95 % de un dia, en % del patrimonio. */
        fun varCartera(series: Map<String, List<Double>>, pesos: Map<String, Double>, total: Double): Double? {
            val v = series.filter { it.value.size >= 30 && (pesos[it.key] ?: 0.0) > 0 }
            if (v.isEmpty() || total <= 0) return null
            val rets = v.mapValues { Lab.rentabilidades(it.value) }
            val m = rets.values.minOf { it.size }; if (m < 20) return null
            val inv = v.keys.sumOf { pesos[it]!! }
            val cartera = (0 until m).map { i -> v.keys.sumOf { k -> rets[k]!!.takeLast(m)[i] * pesos[k]!! / inv } }.sorted()
            val p5 = cartera[max(0, (m * 0.05).toInt() - 1)]
            return -p5 * 100 * inv / total
        }
    }

    private val log = Log("bolsa.agente")
    @Volatile var ultimoCiclo = 0.0
    @Volatile var ultimoError = ""
    @Volatile private var hilo: Thread? = null
    @Volatile private var parar = false
    private val cerrojo = Any()

    init { ESQUEMA.forEach { b.db.ejecutar(it) } }

    private fun get(k: String): Any? = b.db.uno("SELECT valor FROM agente_estado WHERE clave=?", k)?.txt("valor")?.let { org.json.JSONTokener(it).nextValue() }
    private fun put(k: String, v: Any?) = b.db.ejecutar("INSERT OR REPLACE INTO agente_estado VALUES (?,?)", k, JSONArray().put(v ?: JSONObject.NULL).toString().let { it.substring(1, it.length - 1) })

    fun cfg(): JSONObject {
        val d = jo("activo" to true, "intervalo_s" to 60, "capital" to 10000.0, "riesgo_pct" to 1.0, "max_posiciones" to 8, "max_peso_pct" to 20.0,
            "reserva_pct" to 10.0, "universo" to JSONArray(), "var_max_pct" to 3.0, "correlacion_max" to 0.85)
        val c = n.config.obj("bolsa").optJSONObject("agente") ?: JSONObject()
        for (k in c.keys()) { val v = c.opt(k); if (v != null && v != JSONObject.NULL && v.toString().isNotEmpty()) d.put(k, v) }
        return d
    }

    fun cartera(): Long {
        val cid = (get("cartera") as? Number)?.toLong()
        if (cid != null && b.db.uno("SELECT id FROM carteras WHERE id=? AND modo='simulado'", cid) != null) return cid
        val c = b.crearCartera(NOMBRE_CARTERA, cfg().optDouble("capital", 10000.0), "broker-online", "simulado")
        put("cartera", c.ent("id"))
        diario("inicio", "", "Cartera simulada creada con ${f2(c.num("capital_inicial"))} € para operar sola.")
        return c.ent("id")
    }

    fun pesos(): MutableMap<String, Double> {
        val m = PESOS_INICIALES.toMutableMap()
        (get("pesos") as? JSONObject)?.let { j -> for (k in j.keys()) m[k] = j.getDouble(k) }
        return m
    }

    fun universo(): List<String> {
        val u = cfg().optJSONArray("universo")?.textos()?.map { it.uppercase() }?.filter { it.isNotBlank() } ?: emptyList()
        return u.ifEmpty { b.instrumentos("").map { it.txt("simbolo") } }
    }

    fun diario(tipo: String, simbolo: String, texto: String, datos: JSONObject? = null) {
        b.db.ejecutar("INSERT INTO agente_diario (ts, tipo, simbolo, texto, datos) VALUES (?,?,?,?,?)", ahora(), tipo, simbolo, texto, (datos ?: JSONObject()).toString())
        b.db.ejecutar("DELETE FROM agente_diario WHERE id < (SELECT MAX(id) - 2000 FROM agente_diario)")
        log.info("Agente de bolsa [$tipo] $simbolo $texto")
        try { n.difundir(jo("type" to "bolsa_agente", "tipo" to tipo, "simbolo" to simbolo, "texto" to texto)) } catch (_: Exception) {}
    }

    private fun recopilar(sym: String): JSONObject? {
        var pts = b.serie(sym, "6mo").getJSONArray("puntos").objetos()
        if (pts.size < MIN_PUNTOS) pts = b.serie(sym, "1d").getJSONArray("puntos").objetos()
        if (pts.size < MIN_PUNTOS) pts = historiaSimulada(sym)
        val an = analizar(pts) ?: return null
        an.put("serie", JSONArray(pts.map { it.optDouble("precio", 0.0) }.filter { it != 0.0 }.takeLast(130)))
        val q = b.precio(sym)
        an.put("precio", q.getDouble("precio")).put("real", q.optBoolean("real")).put("abierto", q.optBoolean("abierto")).put("fuente", q.opt("fuente"))
        return an
    }

    private fun historiaSimulada(sym: String, k: Int = 90): List<JSONObject> {
        val inst = b.instrumento(sym)
        val rng = Random(("$sym-${(ahora() / 86400).toLong()}").hashCode().toLong())
        var p = b.precio(sym).getDouble("precio"); val ya = ahora()
        val dv = inst.num("vol") / sqrt(252.0)
        val out = ArrayList<JSONObject>()
        for (i in 0 until k) { out.add(jo("ts" to ya - i * 86400, "precio" to p)); p /= exp(0.0002 + rng.nextGaussian() * dv) }
        return out.reversed()
    }

    private fun puntuar(an: JSONObject, pesos: Map<String, Double>) = FACTORES.sumOf { (pesos[it] ?: 0.0) * an.getJSONObject("factores").getDouble(it) }
    private fun rsiDe(an: JSONObject): Double? = if (an.isNull("rsi")) null else an.getDouble("rsi")

    fun ciclo(): JSONObject = synchronized(cerrojo) {
        val cid = cartera()
        b.procesar()
        sincronizar(cid)
        val c = cfg(); val pesos = pesos()
        val analisis = linkedMapOf<String, JSONObject>()
        for (sym in universo()) {
            val an = try { recopilar(sym) } catch (e: Exception) { null } ?: continue
            an.put("puntuacion", redondeo(puntuar(an, pesos), 3)); analisis[sym] = an
        }
        val hechos = gestionar(cid, analisis) + abrir(cid, analisis, c)
        val res = b.resumen(cid)
        b.db.ejecutar("INSERT OR REPLACE INTO agente_valor VALUES (?,?,?)", ahora(), res.getDouble("total_eur"), res.getDouble("efectivo_eur"))
        put("ranking", JSONArray(analisis.entries.sortedBy { -it.value.getDouble("puntuacion") }.take(25).map { (s, a) ->
            jo("simbolo" to s, "puntuacion" to a.getDouble("puntuacion"), "precio" to a.getDouble("precio"), "rsi" to (rsiDe(a)?.let { redondeo(it, 1) } ?: JSONObject.NULL),
                "roc20_pct" to redondeo(a.getDouble("roc20") * 100, 2), "real" to a.optBoolean("real")) }))
        ultimoCiclo = ahora()
        jo("cartera" to cid, "acciones" to JSONArray(hechos), "valores_analizados" to analisis.size, "total_eur" to res.getDouble("total_eur"))
    }

    private fun posicionesAgente() = b.db.consulta("SELECT * FROM agente_posiciones")

    private fun sincronizar(cid: Long) {
        val tiene = b.posiciones(cid).map { it.getString("simbolo") }.toSet()
        for (p in posicionesAgente()) {
            val sym = p.txt("simbolo"); if (sym in tiene) continue
            val oe = p.ent("orden_entrada")
            val ent = if (oe > 0) try { b.orden(oe) } catch (_: Exception) { null } else null
            if (ent != null && ent.optString("estado") == "pendiente") continue
            if (ent != null && ent.optString("estado") in setOf("rechazada", "caducada", "cancelada")) { borrar(sym); continue }
            val op = b.db.uno("SELECT * FROM operaciones WHERE cartera=? AND simbolo=? AND lado='venta' ORDER BY ts DESC LIMIT 1", cid, sym)
            if (op != null) {
                aprender(p, op.num("ganancia_eur"))
                diario("stop", sym, "Saltó el stop de protección a ${f2(op.num("precio"), 4)}: resultado ${fs(op.num("ganancia_eur"))} € con gastos.", jo("orden" to op.ent("orden")))
            }
            borrar(sym)
        }
    }

    private fun borrar(sym: String) {
        val v = (get("vendidos") as? JSONObject) ?: JSONObject()
        v.put(sym, ahora())
        put("vendidos", JSONObject(v.keys().asSequence().filter { ahora() - v.getDouble(it) < ESPERA_RECOMPRA_S }.associateWith { v.getDouble(it) }))
        b.db.ejecutar("DELETE FROM agente_posiciones WHERE simbolo=?", sym)
    }

    private fun aprender(p: Map<String, Any?>, ganancia: Double) {
        val f = try { JSONObject(p.txt("factores").ifEmpty { "{}" }) } catch (_: Exception) { JSONObject() }
        if (f.length() == 0) return
        val pesos = pesos(); val sg = if (ganancia > 0) 1.0 else -1.0
        for (k in FACTORES) pesos[k] = redondeo((pesos[k]!! + 0.08 * sg * f.optDouble(k, 0.0)).coerceIn(0.05, 2.5), 4)
        put("pesos", JSONObject(pesos as Map<*, *>))
        val st = (get("estadisticas") as? JSONObject) ?: jo("cerradas" to 0, "ganadoras" to 0, "resultado_eur" to 0.0)
        st.put("cerradas", st.optInt("cerradas") + 1).put("ganadoras", st.optInt("ganadoras") + if (ganancia > 0) 1 else 0)
            .put("resultado_eur", redondeo(st.optDouble("resultado_eur", 0.0) + ganancia, 2))
        put("estadisticas", st)
    }

    private fun vender(cid: Long, sym: String, qty: Double, motivo: String, p: Map<String, Any?>): String? {
        val os = p.ent("orden_stop")
        if (os > 0) try { if (b.orden(os).optString("estado") == "pendiente") b.cancelar(os) } catch (_: Exception) {}
        val o = try { b.ordenar(sym, "venta", qty, "mercado", cartera = cid, origen = ORIGEN) } catch (e: IllegalArgumentException) { diario("error", sym, "No pudo vender: ${e.message}"); return null }
        if (o.optString("estado") == "ejecutada") {
            val g = b.db.uno("SELECT ganancia_eur FROM operaciones WHERE orden=?", o.getLong("id"))?.num("ganancia_eur") ?: 0.0
            aprender(p, g); borrar(sym)
            diario("venta", sym, "$motivo. Vende ${fmtQ(qty)} a ${f2(o.optDouble("precio_ejec"), 4)}: ${fs(g)} € con gastos.", jo("orden" to o.getLong("id")))
        } else diario("venta", sym, "$motivo. Orden de venta #${o.getLong("id")} en espera: ${o.optString("nota")}", jo("orden" to o.getLong("id")))
        return "venta $sym"
    }

    private fun fmtQ(q: Double) = if (q == floor(q)) q.toLong().toString() else redondeo(q, 4).toString()

    private fun gestionar(cid: Long, analisis: Map<String, JSONObject>): List<String> {
        val hechos = ArrayList<String>()
        val pos = b.posiciones(cid).associateBy { it.getString("simbolo") }
        for (p in posicionesAgente()) {
            val sym = p.txt("simbolo"); val ps = pos[sym] ?: continue
            val qty = ps.getDouble("cantidad"); val an = analisis[sym]
            val px = an?.getDouble("precio") ?: b.precio(sym).getDouble("precio")
            if (p.num("objetivo") > 0 && px >= p.num("objetivo")) { vender(cid, sym, qty, "Objetivo alcanzado (${f2(p.num("objetivo"), 4)})", p)?.let { hechos.add(it) }; continue }
            if (an != null && an.getJSONObject("factores").getDouble("tendencia") <= -1.0 && an.getDouble("puntuacion") < 0) {
                vender(cid, sym, qty, "Tendencia rota (precio y media de 20 bajo la de 50)", p)?.let { hechos.add(it) }; continue
            }
            val a = an?.optDouble("atr", p.num("atr")) ?: p.num("atr")
            val nuevo = px - 2 * a
            val os = p.ent("orden_stop")
            if (nuevo > p.num("stop") * 1.002 && px > p.num("entrada")) { ponerStop(cid, sym, qty, nuevo, p); hechos.add("stop $sym") }
            else if (os == 0L || (try { b.orden(os).optString("estado") } catch (_: Exception) { "" }) !in setOf("pendiente", "ejecutada")) ponerStop(cid, sym, qty, p.num("stop"), p)
        }
        return hechos
    }

    private fun ponerStop(cid: Long, sym: String, qty: Double, stop0: Double, p: Map<String, Any?>) {
        val os = p.ent("orden_stop")
        if (os > 0) try { if (b.orden(os).optString("estado") == "pendiente") b.cancelar(os) } catch (_: Exception) {}
        val dec = if (stop0 >= 10) 2 else if (stop0 >= 1) 3 else 4
        val stop = redondeo(stop0, dec)
        val o = try { b.ordenar(sym, "venta", qty, "stop", stop0 = stop, validez = "hasta_cancelar", cartera = cid, origen = ORIGEN) }
        catch (e: IllegalArgumentException) { diario("error", sym, "No pudo poner el stop: ${e.message}"); return }
        b.db.ejecutar("UPDATE agente_posiciones SET stop=?, orden_stop=? WHERE simbolo=?", stop, o.getLong("id"), sym)
        if (p.num("stop") > 0 && stop > p.num("stop")) diario("stop", sym, "Sube el stop de ${f2(p.num("stop"), 4)} a ${f2(stop, 4)} para asegurar beneficio.", jo("orden" to o.getLong("id")))
    }

    private fun abrir(cid: Long, analisis: Map<String, JSONObject>, c: JSONObject): List<String> {
        val res = b.resumen(cid)
        val total = res.getDouble("total_eur"); var libre = res.getDouble("efectivo_eur")
        val reservado = b.db.uno("SELECT COALESCE(SUM(estimado_eur),0) e FROM ordenes WHERE cartera=? AND lado='compra' AND estado='pendiente'", cid)?.num("e") ?: 0.0
        libre -= reservado + total * c.optDouble("reserva_pct", 10.0) / 100
        val posRes = res.getJSONArray("posiciones").objetos()
        val abiertas = posRes.map { it.getString("simbolo") }.toSet() + posicionesAgente().map { it.txt("simbolo") }
        val huecos = c.optInt("max_posiciones", 8) - abiertas.size
        val vend = (get("vendidos") as? JSONObject) ?: JSONObject()
        val recientes = vend.keys().asSequence().filter { ahora() - vend.getDouble(it) < ESPERA_RECOMPRA_S }.toSet()
        val cands = analisis.entries.filter { (s, a) -> s !in abiertas && s !in recientes && a.optBoolean("abierto") && a.getDouble("puntuacion") >= UMBRAL_COMPRA &&
            (rsiDe(a) ?: 0.0) <= RSI_MAX_COMPRA }.sortedBy { -it.value.getDouble("puntuacion") }
        val hechos = ArrayList<String>()
        val series = analisis.mapValues { e -> e.value.optJSONArray("serie")?.let { a -> (0 until a.length()).map { a.getDouble(it) } } ?: emptyList() }
        val pesosEur = posRes.associate { it.getString("simbolo") to abs(it.optDouble("valor_eur", 0.0)) }
        val varMax = c.optDouble("var_max_pct", 3.0)
        if (cands.isNotEmpty() && pesosEur.isNotEmpty()) {
            val v = try { varCartera(series, pesosEur, total) } catch (_: Exception) { null }
            if (v != null && v > varMax) {
                if (ahora() - ((get("ultimo_aviso_var") as? Number)?.toDouble() ?: 0.0) > 1800) {
                    diario("espera", "", "No abre posiciones: el VaR de un día de la cartera es ${f2(v)} % (límite ${f2(varMax, 1)} %).", jo("var_pct" to v))
                    put("ultimo_aviso_var", ahora())
                }
                return hechos
            }
        }
        val elegidos = ArrayList<String>()
        for ((sym, an) in cands) {
            if (elegidos.size >= max(0, huecos)) break
            val tope = c.optDouble("correlacion_max", 0.85)
            var parecido: Pair<String, Double>? = null
            for (otro in pesosEur.keys + elegidos) { val rho = correlacion(series[sym] ?: emptyList(), series[otro] ?: emptyList()); if (rho != null && rho > tope) { parecido = otro to rho; break } }
            if (parecido != null) { diario("espera", sym, "No compra $sym: se mueve casi igual que ${parecido.first} (correlación ${f2(parecido.second)}), que ya está en la cartera."); continue }
            val inst = b.instrumento(sym); val fx = b.fx(inst.txt("divisa"))
            val pxEur = an.getDouble("precio") / fx; val atrV = an.getDouble("atr")
            val riesgoEur = total * c.optDouble("riesgo_pct", 1.0) / 100
            val dist = max(2 * atrV / fx, pxEur * 0.01)
            var qty = minOf(riesgoEur / dist, total * c.optDouble("max_peso_pct", 20.0) / 100 / pxEur, libre * 0.97 / pxEur)
            qty = if (inst.txt("mercado") == "CRIPTO") floor(qty * 1e4) / 1e4 else floor(qty)
            if (qty <= 0 || qty * pxEur < 150) continue
            val o = try { b.ordenar(sym, "compra", qty, "mercado", cartera = cid, origen = ORIGEN) } catch (e: IllegalArgumentException) { diario("espera", sym, "No compra: ${e.message}"); continue }
            val entrada = o.optDouble("precio_ejec", 0.0).takeIf { it > 0 && !it.isNaN() } ?: an.getDouble("precio")
            val stop = entrada - 2 * atrV; val objetivo = entrada + 4 * atrV
            b.db.ejecutar("INSERT OR REPLACE INTO agente_posiciones VALUES (?,?,?,?,?,?,?,?,?)", sym, entrada, stop, objetivo, atrV, null, o.getLong("id"), ahora(), an.getJSONObject("factores").toString())
            libre -= qty * pxEur
            val r = rsiDe(an); val f = an.getJSONObject("factores")
            val motivo = if (r != null) "Puntuación ${f2(an.getDouble("puntuacion"))}: precio ${if (f.getDouble("tendencia") > 0) "sobre" else "bajo"} su media de 50, momento ${fs(an.getDouble("roc20") * 100, 1)} % en 20 sesiones, RSI ${f2(r, 0)}"
                else "Puntuación ${f2(an.getDouble("puntuacion"))}"
            if (o.optString("estado") == "ejecutada") {
                diario("compra", sym, "Compra ${fmtQ(qty)} a ${f2(entrada, 4)}. $motivo. Stop ${f2(stop, 4)}, objetivo ${f2(objetivo, 4)}.", jo("orden" to o.getLong("id")))
                ponerStop(cid, sym, qty, stop, mapOf("stop" to 0.0))
            } else diario("compra", sym, "Orden de compra #${o.getLong("id")} de ${fmtQ(qty)} en espera. $motivo.", jo("orden" to o.getLong("id")))
            hechos.add("compra $sym"); elegidos.add(sym)
        }
        if (hechos.isEmpty() && cands.isEmpty() && analisis.isNotEmpty()) {
            val mejor = analisis.entries.maxBy { it.value.getDouble("puntuacion") }
            if (ahora() - ((get("ultima_espera") as? Number)?.toDouble() ?: 0.0) > 1800) {
                val pm = mejor.value.getDouble("puntuacion")
                diario("espera", "", if (pm >= UMBRAL_COMPRA && !mejor.value.optBoolean("abierto"))
                    "Mercado cerrado: ${mejor.key} tiene la mejor puntuación (${f2(pm)}); esperará a la apertura para decidir con precios del día."
                    else "Sin oportunidades claras: el mejor es ${mejor.key} con ${f2(pm)} (compra desde $UMBRAL_COMPRA).")
                put("ultima_espera", ahora())
            }
        }
        return hechos
    }

    fun estado(): JSONObject {
        val cid = cartera(); val c = cfg(); val res = b.resumen(cid)
        val diario = b.db.consulta("SELECT * FROM agente_diario ORDER BY id DESC LIMIT 60").map { r -> fila(r).also { it.put("datos", try { JSONObject(r.txt("datos")) } catch (_: Exception) { JSONObject() }) } }
        val curva = b.db.consulta("SELECT ts, total_eur FROM agente_valor ORDER BY ts DESC LIMIT 1500").reversed()
        val gest = b.db.consulta("SELECT simbolo, entrada, stop, objetivo, orden_stop FROM agente_posiciones").associateBy { it.txt("simbolo") }
        for (p in res.getJSONArray("posiciones").objetos()) gest[p.getString("simbolo")]?.forEach { (k, v) -> if (k != "simbolo") p.put(k, v ?: JSONObject.NULL) }
        return jo("activo" to (c.optBoolean("activo", true) && vivo()), "configurado" to c.optBoolean("activo", true), "ajustes" to c, "cartera" to cid, "resumen" to res,
            "diario" to JSONArray(diario), "curva" to filas(curva), "pesos" to JSONObject(pesos() as Map<*, *>),
            "estadisticas" to ((get("estadisticas") as? JSONObject) ?: jo("cerradas" to 0, "ganadoras" to 0, "resultado_eur" to 0.0)),
            "ranking" to ((get("ranking") as? JSONArray) ?: JSONArray()), "ultimo_ciclo" to ultimoCiclo, "error" to ultimoError,
            "datos" to (b.datos?.estado() ?: jo("en_linea" to false, "fuentes" to JSONObject())), "aviso" to Bolsa.AVISO)
    }

    fun vivo() = hilo?.isAlive == true
    fun arrancar() {
        if (vivo()) return
        parar = false
        hilo = Thread({
            try { Thread.sleep(5000) } catch (_: InterruptedException) { return@Thread }
            while (!parar && cfg().optBoolean("activo", true)) {
                try { ciclo(); ultimoError = "" } catch (e: Exception) { ultimoError = e.message ?: e.javaClass.simpleName; log.aviso("ciclo fallido: $ultimoError") }
                try { Thread.sleep((max(15.0, cfg().optDouble("intervalo_s", 60.0)) * 1000).toLong()) } catch (_: InterruptedException) { break }
            }
        }, "bolsa-agente").apply { isDaemon = true; start() }
    }
    fun detener() { parar = true; hilo?.interrupt() }
}

/** Noticias RSS por valor (bolsa_noticias.py) guardadas para usarlas sin conexion. */
class NoticiasBolsa(val dir: File) {
    companion object { const val TTL = 1800.0; const val OLVIDO = 120 * 86400.0 }
    private val f = File(dir, "noticias.json")
    private val cerrojo = Any()
    private fun cargar(): JSONObject = try { JSONObject(f.readText()) } catch (_: Exception) { JSONObject() }

    private fun etiqueta(item: String, nombre: String): String {
        val m = Regex("<$nombre(?:\\s[^>]*)?>(.*?)</$nombre>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(item) ?: return ""
        var v = m.groupValues[1].trim()
        if (v.startsWith("<![CDATA[")) v = v.substring(9).substringBeforeLast("]]>")
        return desescapar(v.replace(Regex("<[^>]+>"), "")).trim()
    }
    private fun desescapar(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace(Regex("&#(\\d+);")) { it.groupValues[1].toIntOrNull()?.let { c -> String(Character.toChars(c)) } ?: it.value }.replace("&amp;", "&")
    fun fechaRss(s: String): Double = try { java.time.ZonedDateTime.parse(s.trim(), java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond().toDouble() } catch (_: Exception) { 0.0 }
    fun leerRss(xml: String): List<JSONObject> = Regex("<item[\\s>](.*?)</item>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(xml).mapNotNull { m ->
        val it = m.groupValues[1]; val t = etiqueta(it, "title"); if (t.isEmpty()) null else {
            val fecha = etiqueta(it, "pubDate"); jo("titulo" to t, "enlace" to etiqueta(it, "link"), "fecha" to fecha, "ts" to fechaRss(fecha), "fuente" to etiqueta(it, "source")) }
    }.toList()

    fun noticias(simbolo: String, nombre: String = "", refrescar: Boolean = false, limite: Int = 30): JSONObject {
        val sym = simbolo.trim().uppercase(); if (sym.isEmpty()) throw IllegalArgumentException("indica un valor")
        val ya = ahora()
        val d = synchronized(cerrojo) { cargar() }
        val ent = d.optJSONObject(sym) ?: jo("items" to JSONObject(), "ok" to 0)
        val items = ent.getJSONObject("items"); val errores = ArrayList<String>()
        if (refrescar || ya - ent.optDouble("ok", 0.0) > TTL) {
            val base = sym.substringBefore(".")
            val fuentes = listOf("Yahoo Finance" to ("https://feeds.finance.yahoo.com/rss/2.0/headline?" + Red.consulta(mapOf("s" to sym, "region" to "US", "lang" to "en-US"))),
                "Google Noticias" to ("https://news.google.com/rss/search?" + Red.consulta(mapOf("q" to (nombre.ifEmpty { base } + " bolsa"), "hl" to "es", "gl" to "ES", "ceid" to "ES:es"))))
            for ((fuente, url) in fuentes) {
                val r = try { Red.pedir(url, cabeceras = mapOf("User-Agent" to "Mozilla/5.0 (Agente IA)")) } catch (e: Exception) { null }
                if (r == null || !r.ok) { errores.add("$fuente: " + if (r != null) "HTTP ${r.codigo}" else "sin conexión"); continue }
                for (x in leerRss(r.texto)) {
                    val clave = x.getString("enlace").ifEmpty { x.getString("titulo") }
                    if (!items.has(clave)) items.put(clave, jo("titulo" to x.getString("titulo").take(300), "enlace" to x.getString("enlace"),
                        "ts" to x.getDouble("ts").takeIf { it > 0 }.let { it ?: ya }, "fuente" to x.getString("fuente").ifEmpty { fuente }, "sentimiento" to Lab.sentimiento(x.getString("titulo"))))
                }
            }
            if (errores.size < 2) {
                ent.put("ok", ya)
                for (k in items.keys().asSequence().toList()) if (items.getJSONObject(k).getDouble("ts") <= ya - OLVIDO) items.remove(k)
                synchronized(cerrojo) { val dd = cargar(); dd.put(sym, ent); dir.mkdirs(); escribirAtomico(f, dd.toString()) }
            }
        }
        val lista = items.keys().asSequence().map { items.getJSONObject(it) }.sortedByDescending { it.getDouble("ts") }.take(limite).toList()
        val rec = lista.filter { it.getDouble("ts") > ya - 14 * 86400 }.ifEmpty { lista }.map { it.getDouble("sentimiento") }
        return jo("simbolo" to sym, "noticias" to JSONArray(lista), "errores" to JSONArray(errores), "actualizado" to ent.optDouble("ok", 0.0),
            "sentimiento" to if (rec.isNotEmpty()) redondeo(rec.average(), 2) else 0.0, "sin_conexion" to (errores.size >= 2))
    }

    fun titulares(simbolo: String, nombre: String = "", dias: Int = 14, maximo: Int = 15): List<String> = try {
        val corte = ahora() - dias * 86400
        noticias(simbolo, nombre).getJSONArray("noticias").objetos().filter { it.getDouble("ts") > corte }.map { it.getString("titulo") }.take(maximo)
    } catch (_: Exception) { emptyList() }
}

/** Enlace con un broker (bolsa_broker.py): Alpaca en papel por defecto o «manual». Siempre exige CONFIRMO. */
class Broker(val n: Nucleo, val dir: File) {
    companion object { val URLS = mapOf("papel" to "https://paper-api.alpaca.markets", "real" to "https://api.alpaca.markets"); const val CONFIRMACION = "CONFIRMO" }
    private val reg = File(dir, "broker_ordenes.json")
    private val cerrojo = Any()
    private fun cfg(): JSONObject {
        val c = n.config.obj("broker")
        return jo("tipo" to c.optString("tipo", "manual").ifEmpty { "manual" }.lowercase(), "entorno" to c.optString("entorno", "papel").ifEmpty { "papel" }.lowercase(),
            "clave" to c.optString("clave"), "secreto" to c.optString("secreto"), "permitir_real" to c.optBoolean("permitir_real", false))
    }
    private fun entorno(c: JSONObject) = if (c.getString("entorno") == "real" && c.getBoolean("permitir_real")) "real" else "papel"
    private fun registro(): JSONArray = try { JSONArray(reg.readText()) } catch (_: Exception) { JSONArray() }
    private fun apuntar(o: JSONObject) = synchronized(cerrojo) {
        val l = registro(); val nueva = JSONArray().put(o); for (i in 0 until min(499, l.length())) nueva.put(l.get(i))
        dir.mkdirs(); escribirAtomico(reg, nueva.toString(1))
    }
    private fun pedir(c: JSONObject, metodo: String, ruta: String, params: Map<String, Any?> = emptyMap(), cuerpo: JSONObject? = null): Any {
        if (c.getString("tipo") != "alpaca") throw IllegalArgumentException("el broker es «manual»: no hay ninguna conexión que consultar")
        if (c.getString("clave").isEmpty() || c.getString("secreto").isEmpty()) throw IllegalArgumentException("faltan la clave y el secreto de la API de Alpaca (Ajustes avanzados → broker)")
        val r = try { Red.pedir(URLS[entorno(c)] + ruta, metodo, params, mapOf("APCA-API-KEY-ID" to c.getString("clave"), "APCA-API-SECRET-KEY" to c.getString("secreto")),
            cuerpo?.toString()?.toByteArray(), if (cuerpo != null) "application/json" else null, 10000) } catch (e: Exception) { throw IllegalArgumentException("Alpaca no responde: ${e.message}") }
        if (r.codigo == 401 || r.codigo == 403) falla(403, "Alpaca rechaza las claves (revisa clave, secreto y entorno papel/real)")
        if (r.codigo >= 400) throw IllegalArgumentException("Alpaca: " + (try { r.json().optString("message") } catch (_: Exception) { "" }).ifEmpty { r.texto }.take(300))
        if (r.datos.isEmpty()) return JSONObject()
        return org.json.JSONTokener(r.texto).nextValue()
    }
    fun estado(consultar: Boolean): JSONObject {
        val c = cfg()
        val out = jo("tipo" to c.getString("tipo"), "entorno" to entorno(c), "entorno_pedido" to c.getString("entorno"),
            "configurado" to (c.getString("tipo") == "manual" || (c.getString("clave").isNotEmpty() && c.getString("secreto").isNotEmpty())),
            "confirmacion" to CONFIRMACION, "ordenes" to registro().length())
        if (c.getString("tipo") == "alpaca" && c.getString("entorno") == "real" && !c.getBoolean("permitir_real"))
            out.put("aviso", "Pediste el entorno real pero broker.permitir_real está desactivado: se usa el de papel.")
        if (consultar && c.getString("tipo") == "alpaca") try {
            val a = pedir(c, "GET", "/v2/account") as JSONObject
            out.put("cuenta", JSONObject(listOf("status", "currency", "cash", "buying_power", "equity", "portfolio_value", "pattern_day_trader").associateWith { a.opt(it) ?: JSONObject.NULL }))
        } catch (e: Exception) { out.put("error", e.message) }
        return out
    }
    fun enviar(orden: JSONObject, confirmacion: String, quien: String): JSONObject {
        if (confirmacion.trim().uppercase() != CONFIRMACION) falla(403, "Para enviar una orden de verdad escribe $CONFIRMACION")
        val c = cfg()
        val sym = orden.optString("simbolo").trim().uppercase()
        val lado = mapOf("compra" to "buy", "buy" to "buy", "venta" to "sell", "sell" to "sell")[orden.optString("lado").lowercase()]
        val tipo = mapOf("mercado" to "market", "market" to "market", "limitada" to "limit", "limit" to "limit")[orden.optString("tipo", "mercado").ifEmpty { "mercado" }.lowercase()]
        val qty = orden.optDouble("cantidad", 0.0).let { if (it.isNaN()) 0.0 else it }
        if (sym.isEmpty()) throw IllegalArgumentException("falta el valor")
        if (lado == null) throw IllegalArgumentException("el lado tiene que ser compra o venta")
        if (tipo == null) throw IllegalArgumentException("tipo de orden admitido: mercado o limitada")
        if (qty <= 0) throw IllegalArgumentException("la cantidad tiene que ser mayor que cero")
        val o = jo("simbolo" to sym, "lado" to lado, "tipo" to tipo, "cantidad" to qty, "validez" to if (orden.optString("validez").lowercase() in setOf("gtc", "hasta_cancelar")) "gtc" else "day")
        if (tipo == "limit") { val l = orden.optDouble("limite", Double.NaN); if (l.isNaN()) throw IllegalArgumentException("una orden limitada necesita precio límite"); if (l <= 0) throw IllegalArgumentException("el precio límite tiene que ser mayor que cero"); o.put("limite", l) }
        val r = jo("id" to java.util.UUID.randomUUID().toString().replace("-", "").take(12), "ts" to ahora(), "broker" to c.getString("tipo"), "entorno" to entorno(c), "quien" to quien.ifEmpty { "administrador" })
        for (k in o.keys()) r.put(k, o.get(k))
        if (c.getString("tipo") != "alpaca") { r.put("estado", "pendiente_manual").put("nota", "Ejecútala tú en tu banco o broker; queda apuntada aquí."); apuntar(r); return r }
        val cuerpo = jo("symbol" to sym, "qty" to qty.toString(), "side" to lado, "type" to tipo, "time_in_force" to o.getString("validez"), "client_order_id" to "agente-ia-" + r.getString("id"))
        if (tipo == "limit") cuerpo.put("limit_price", o.getDouble("limite").toString())
        val res = try { pedir(c, "POST", "/v2/orders", cuerpo = cuerpo) as JSONObject } catch (e: Exception) { r.put("estado", "rechazada").put("error", e.message); apuntar(r); throw e }
        r.put("estado", res.optString("status", "enviada")).put("broker_id", res.optString("id")); apuntar(r)
        return r
    }
    fun ordenes(sincronizar: Boolean): JSONObject {
        val c = cfg(); val l = registro()
        val out = jo("registro" to JSONArray((0 until min(100, l.length())).map { l.get(it) }))
        if (sincronizar && c.getString("tipo") == "alpaca") try {
            out.put("broker", JSONArray((pedir(c, "GET", "/v2/orders", mapOf("status" to "all", "limit" to 50)) as JSONArray).objetos().map { x ->
                JSONObject(listOf("id", "client_order_id", "symbol", "side", "type", "qty", "filled_qty", "filled_avg_price", "status", "submitted_at").associateWith { x.opt(it) ?: JSONObject.NULL }) }))
            out.put("posiciones", JSONArray((pedir(c, "GET", "/v2/positions") as JSONArray).objetos().map { x ->
                JSONObject(listOf("symbol", "qty", "avg_entry_price", "current_price", "market_value", "unrealized_pl").associateWith { x.opt(it) ?: JSONObject.NULL }) }))
        } catch (e: Exception) { out.put("error", e.message) }
        return out
    }
    fun cancelar(id: String): JSONObject { pedir(cfg(), "DELETE", "/v2/orders/$id"); return jo("cancelada" to id) }
}
