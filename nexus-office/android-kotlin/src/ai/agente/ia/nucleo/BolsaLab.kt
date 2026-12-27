package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * Laboratorio de bolsa (nexus/office/bolsa_lab.py): senales tecnicas, backtest, metricas, optimizacion de cartera,
 * Montecarlo y mesa de analistas. Calculo puro sobre series [{ts, precio}].
 */

fun f2(x: Double, d: Int = 2): String = "%.${d}f".format(Locale.ROOT, x)
fun fs(x: Double, d: Int = 2): String = "%+.${d}f".format(Locale.ROOT, x)

object Lab {
    val ESTRATEGIAS = listOf("senales", "cruce_medias", "comprar_mantener")

    fun pstdev(v: List<Double>): Double { if (v.isEmpty()) return 0.0; val m = v.average(); return sqrt(v.sumOf { (it - m) * (it - m) } / v.size) }
    fun sma(x: List<Double>, n: Int): Double? = if (x.size >= n && n > 0) x.takeLast(n).average() else null
    fun ema(x: List<Double>, n: Int): Double? {
        if (x.size < n || n <= 0) return null
        val k = 2.0 / (n + 1); var e = x.take(n).average()
        for (v in x.drop(n)) e = v * k + e * (1 - k)
        return e
    }
    private fun emaSerie(x: List<Double>, n: Int): List<Double> {
        val k = 2.0 / (n + 1); var e = x.take(n).average()
        return x.mapIndexed { i, v -> if (i >= n) e = v * k + e * (1 - k); e }
    }
    fun rsi(x: List<Double>, n: Int = 14): Double? {
        if (x.size <= n) return null
        var sube = 0.0; var baja = 0.0
        val a = x.subList(x.size - n - 1, x.size - 1); val b = x.takeLast(n)
        for (i in 0 until n) { val d = b[i] - a[i]; sube += max(d, 0.0); baja += max(-d, 0.0) }
        return if (baja == 0.0) 100.0 else 100 - 100 / (1 + sube / baja)
    }
    fun macd(x: List<Double>): Triple<Double, Double, Double>? {
        if (x.size < 35) return null
        val e12 = emaSerie(x, 12); val e26 = emaSerie(x, 26)
        val linea = e12.zip(e26) { a, b -> a - b }.drop(25)
        val senal = emaSerie(linea, 9).last()
        return Triple(linea.last(), senal, linea.last() - senal)
    }
    fun bollinger(x: List<Double>, n: Int = 20, k: Double = 2.0): DoubleArray? {
        if (x.size < n) return null
        val v = x.takeLast(n); val m = v.average(); val d = pstdev(v); val alta = m + k * d; val baja = m - k * d
        return doubleArrayOf(m, alta, baja, if (alta > baja) (x.last() - baja) / (alta - baja) else 0.5)
    }
    fun rentabilidades(x: List<Double>): List<Double> = x.zipWithNext().filter { it.first > 0 }.map { it.second / it.first - 1 }
    fun hurst(x: List<Double>, maxLag: Int = 20): Double? {
        if (x.size < maxLag * 2) return null
        val lx = ArrayList<Double>(); val ly = ArrayList<Double>()
        for (lag in 2 until maxLag) { val s = pstdev((0 until x.size - lag).map { x[it + lag] - x[it] }); if (s > 0) { lx.add(ln(lag.toDouble())); ly.add(ln(s)) } }
        if (lx.size < 3) return null
        val mx = lx.average(); val my = ly.average(); val den = lx.sumOf { (it - mx).pow(2) }
        return if (den != 0.0) lx.indices.sumOf { (lx[it] - mx) * (ly[it] - my) } / den else null
    }
    private fun acotar(v: Double) = v.coerceIn(-1.0, 1.0)
    private fun sg(b: Boolean) = if (b) 1.0 else -1.0

    fun senalesPrecios(x: List<Double>): JSONObject? {
        if (x.size < 60) return null
        val est = linkedMapOf<String, JSONObject>()
        val e8 = ema(x, 8)!!; val e21 = ema(x, 21)!!; val e55 = ema(x, 55)!!
        val t = sg(e8 > e21) * 0.5 + sg(e21 > e55) * 0.5
        est["tendencia"] = jo("senal" to t, "confianza" to min(1.0, abs(e8 - e55) / e55 * 12), "detalle" to "EMA 8/21/55: ${f2(e8)} / ${f2(e21)} / ${f2(e55)}")
        val r = rsi(x)!!; val bb = bollinger(x)!!
        val rev = if (r < 30 || bb[3] < 0.05) 1.0 else if (r > 70 || bb[3] > 0.95) -1.0 else 0.0
        est["reversion"] = jo("senal" to rev, "confianza" to min(1.0, abs(r - 50) / 35), "detalle" to "RSI ${f2(r, 0)}, posición en Bollinger ${f2(bb[3] * 100, 0)} %")
        val m1 = x.last() / x[x.size - 21] - 1; val m3 = x.last() / x[x.size - 60] - 1
        val mc = macd(x)!!
        val mom = acotar(sg(m1 > 0) * 0.35 + sg(m3 > 0) * 0.35 + sg(mc.third > 0) * 0.3)
        est["momento"] = jo("senal" to mom, "confianza" to min(1.0, (abs(m1) + abs(m3)) * 4), "detalle" to "1 mes ${fs(m1 * 100, 1)} %, 3 meses ${fs(m3 * 100, 1)} %, MACD ${fs(mc.third, 3)}")
        val rr = rentabilidades(x)
        val vc = pstdev(rr.takeLast(10)); val vl = pstdev(rr.takeLast(60))
        val regimen = if (vl != 0.0) vc / vl else 1.0
        val vol = if (regimen < 0.8) 0.5 else if (regimen > 1.3) -0.5 else 0.0
        est["volatilidad"] = jo("senal" to vol, "confianza" to min(1.0, abs(regimen - 1)), "detalle" to "volatilidad reciente ${f2(regimen)} veces la habitual")
        val h = hurst(x)
        val sest = if (h == null) 0.0 else if (h > 0.55) t * 0.6 else if (h < 0.45) rev * 0.6 else 0.0
        est["estadistica"] = jo("senal" to sest, "confianza" to min(1.0, abs((h ?: 0.5) - 0.5) * 4), "detalle" to if (h != null) "Hurst ${f2(h)}" else "serie corta para Hurst")
        val pesos = mapOf("tendencia" to 0.3, "reversion" to 0.15, "momento" to 0.3, "volatilidad" to 0.1, "estadistica" to 0.15)
        val comb = pesos.entries.sumOf { (k, w) -> est[k]!!.getDouble("senal") * w * (0.5 + est[k]!!.getDouble("confianza") / 2) }
        val conf = pesos.entries.sumOf { (k, w) -> est[k]!!.getDouble("confianza") * w }
        est.values.forEach { it.put("senal", redondeo(it.getDouble("senal"), 2)).put("confianza", redondeo(it.getDouble("confianza"), 2)) }
        return jo("estrategias" to JSONObject(est as Map<*, *>), "combinada" to redondeo(acotar(comb), 3), "confianza" to redondeo(conf, 2),
            "lectura" to if (comb > 0.2) "alcista" else if (comb < -0.2) "bajista" else "neutral")
    }

    fun precios(puntos: JSONArray): List<Double> = puntos.objetos().mapNotNull { it.optDouble("precio", 0.0).takeIf { p -> p != 0.0 && !p.isNaN() } }
    fun senales(puntos: JSONArray) = senalesPrecios(precios(puntos))

    fun periodosAnio(ts: List<Double>): Double {
        if (ts.size < 3) return 252.0
        val difs = ts.zipWithNext { a, b -> b - a }.sorted()
        val paso = if (difs.size % 2 == 1) difs[difs.size / 2] else (difs[difs.size / 2 - 1] + difs[difs.size / 2]) / 2
        if (paso <= 0) return 252.0
        if (paso < 3600 * 12) return 252 * max(1.0, 8 * 3600 / paso)
        return if (paso < 86400 * 4) 252.0 else if (paso < 86400 * 20) 52.0 else 12.0
    }

    fun metricas(v: List<Double>, periodos: Double = 252.0): JSONObject {
        if (v.size < 3 || v[0] <= 0) return JSONObject()
        val r = rentabilidades(v); val total = v.last() / v[0] - 1; val anios = r.size / periodos
        val media = r.average(); val desv = pstdev(r)
        val dbaja = sqrt(r.sumOf { min(0.0, it).pow(2) } / r.size)
        var pico = v[0]; var caida = 0.0
        for (x in v) { pico = max(pico, x); caida = min(caida, x / pico - 1) }
        val anual = if (anios > 0 && total > -1) (1 + total).pow(1 / anios) - 1 else total
        val orden = r.sorted()
        val var95 = if (orden.size >= 20) orden[max(0, (orden.size * 0.05).toInt() - 1)] else null
        return jo("rentabilidad_pct" to redondeo(total * 100, 2), "anual_pct" to redondeo(anual * 100, 2), "volatilidad_pct" to redondeo(desv * sqrt(periodos) * 100, 2),
            "sharpe" to if (desv != 0.0) redondeo(media / desv * sqrt(periodos), 2) else 0.0, "sortino" to if (dbaja != 0.0) redondeo(media / dbaja * sqrt(periodos), 2) else 0.0,
            "caida_maxima_pct" to redondeo(caida * 100, 2), "calmar" to if (caida != 0.0) redondeo(anual / abs(caida), 2) else 0.0,
            "var95_pct" to (var95?.let { redondeo(it * 100, 2) } ?: JSONObject.NULL), "periodos" to r.size)
    }

    fun metricasOperaciones(g: List<Double>): JSONObject {
        if (g.isEmpty()) return jo("operaciones" to 0)
        val buenas = g.filter { it > 0 }; val malas = g.filter { it <= 0 }
        return jo("operaciones" to g.size, "aciertos_pct" to redondeo(buenas.size * 100.0 / g.size, 1),
            "factor_beneficio" to (if (malas.isNotEmpty() && malas.sum() != 0.0) redondeo(buenas.sum() / abs(malas.sum()), 2) else JSONObject.NULL),
            "esperanza" to redondeo(g.average(), 2), "mejor" to redondeo(g.max(), 2), "peor" to redondeo(g.min(), 2))
    }

    private fun objetivo(e: String, x: List<Double>, p: JSONObject): Double? {
        if (e == "comprar_mantener") return 1.0
        if (e == "cruce_medias") {
            val ra = sma(x, p.optInt("rapida", 20)) ?: return null; val le = sma(x, p.optInt("lenta", 50)) ?: return null
            return if (ra > le) 1.0 else 0.0
        }
        val s = senalesPrecios(x.takeLast(260)) ?: return null
        val u = p.optDouble("umbral", 0.2)
        return if (s.getDouble("combinada") > u) 1.0 else if (s.getDouble("combinada") < -u) 0.0 else null
    }

    fun backtest(series: List<JSONObject>, p: JSONObject): JSONObject {
        val estrategia = p.optString("estrategia", "senales")
        if (estrategia !in ESTRATEGIAS) throw IllegalArgumentException("estrategia debe ser una de $ESTRATEGIAS")
        val capital = p.optDouble("capital", 10000.0)
        val comPct = p.optDouble("comision_pct", 0.1) / 100; val comMin = p.optDouble("comision_min_eur", 1.0)
        val desliz = p.optDouble("deslizamiento_bps", 5.0) / 10000
        val fuera = p.optDouble("fuera_muestra_pct", 30.0).coerceIn(0.0, 80.0) / 100
        var limpias = series.mapNotNull { s -> val pts = s.optJSONArray("puntos")?.objetos()?.filter { it.optDouble("precio", 0.0) != 0.0 }?.map { it.getDouble("ts") to it.getDouble("precio") } ?: emptyList()
            if (pts.size >= 80) s.optString("simbolo", "?") to pts else null }
        if (limpias.isEmpty()) throw IllegalArgumentException("No hay histórico suficiente: hacen falta 80 sesiones o más de cada valor. Prueba el rango de 1 año con conexión (el histórico se guarda para usarlo después sin internet)")
        val n = limpias.minOf { it.second.size }
        limpias = limpias.map { it.first to it.second.takeLast(n) }
        val ts = limpias[0].second.map { it.first }
        val parte = capital / limpias.size
        fun simular(e: String): Triple<DoubleArray, List<JSONObject>, Double> {
            val curva = DoubleArray(n); val ops = ArrayList<JSONObject>(); var gastos = 0.0
            for ((sym, pts) in limpias) {
                val pr = pts.map { it.second }
                var efectivo = parte; var titulos = 0.0; var coste = 0.0; var pendiente: Double? = null
                for (i in 0 until n) {
                    val px = pr[i]
                    if (pendiente != null) {
                        if (pendiente > 0 && titulos == 0.0) {
                            val pc = px * (1 + desliz); val com = max(comMin, efectivo * comPct)
                            titulos = max(0.0, (efectivo - com) / pc); coste = efectivo; gastos += com; efectivo = 0.0
                            ops.add(jo("ts" to ts[i], "simbolo" to sym, "lado" to "compra", "precio" to redondeo(pc, 4)))
                        } else if (pendiente == 0.0 && titulos > 0) {
                            val pv = px * (1 - desliz); val bruto = titulos * pv; val com = max(comMin, bruto * comPct)
                            efectivo = bruto - com; gastos += com
                            ops.add(jo("ts" to ts[i], "simbolo" to sym, "lado" to "venta", "precio" to redondeo(pv, 4), "ganancia" to redondeo(efectivo - coste, 2)))
                            titulos = 0.0
                        }
                        pendiente = null
                    }
                    curva[i] += efectivo + titulos * px
                    if (i < n - 1) { val o = objetivo(e, pr.subList(0, i + 1), p); if (o != null && ((o > 0) != (titulos > 0))) pendiente = o }
                }
            }
            return Triple(curva, ops, gastos)
        }
        val (curva, ops, gastos) = simular(estrategia)
        val ref = simular("comprar_mantener").first
        val per = periodosAnio(ts)
        val corte = if (fuera > 0) (n * (1 - fuera)).toInt() else n
        val ganancias = ops.filter { it.has("ganancia") }.map { it.getDouble("ganancia") }
        val pasoC = max(1, n / 240)
        val out = jo("estrategia" to estrategia, "simbolos" to JSONArray(limpias.map { it.first }), "puntos" to n, "capital" to capital, "desde" to ts[0], "hasta" to ts.last(),
            "valor_final" to redondeo(curva.last(), 2), "gastos" to redondeo(gastos, 2), "metricas" to metricas(curva.toList(), per), "comprar_mantener" to metricas(ref.toList(), per),
            "operaciones" to metricasOperaciones(ganancias), "ultimas_operaciones" to JSONArray(ops.takeLast(12)),
            "curva" to JSONArray((0 until n step pasoC).map { jo("ts" to ts[it], "valor" to redondeo(curva[it], 2), "referencia" to redondeo(ref[it], 2)) }),
            "aviso" to "Resultados pasados con datos históricos: no garantizan resultados futuros.")
        if (fuera > 0 && corte >= 30 && corte < n - 20) { out.put("en_muestra", metricas(curva.toList().subList(0, corte), per)); out.put("fuera_muestra", metricas(curva.toList().subList(corte - 1, n), per)) }
        val m = out.getJSONObject("metricas"); val r = out.getJSONObject("comprar_mantener")
        if (m.length() > 0 && r.length() > 0) {
            val gana = m.getDouble("rentabilidad_pct") > r.getDouble("rentabilidad_pct"); val menos = abs(m.getDouble("caida_maxima_pct")) < abs(r.getDouble("caida_maxima_pct"))
            out.put("veredicto", (if (gana) "La estrategia bate a comprar y mantener" else "Comprar y mantener habría rendido más") +
                if (menos && gana) " y con menos caída." else if (gana) ", aunque con más caída." else if (menos) ", aunque la estrategia cae menos." else ".")
        }
        return out
    }

    fun montecarlo(v: List<Double>, simulaciones0: Int = 500, horizonte0: Int = 252, semilla: Long? = null): JSONObject {
        val r = rentabilidades(v)
        if (r.size < 30) throw IllegalArgumentException("Hacen falta al menos 30 periodos para la simulación")
        val rnd = if (semilla != null) Random(semilla) else Random()
        val sims = simulaciones0.coerceIn(50, 5000); val hor = horizonte0.coerceIn(5, 1260)
        val finales = DoubleArray(sims); val peores = DoubleArray(sims)
        for (s in 0 until sims) {
            var x = 1.0; var pico = 1.0; var caida = 0.0
            repeat(hor) { x *= 1 + r[rnd.nextInt(r.size)]; pico = max(pico, x); caida = min(caida, x / pico - 1) }
            finales[s] = x - 1; peores[s] = caida
        }
        finales.sort(); peores.sort()
        fun pct(l: DoubleArray, q: Double) = redondeo(l[min(l.size - 1, (l.size * q).toInt())] * 100, 2)
        return jo("simulaciones" to sims, "horizonte" to hor, "mediana_pct" to pct(finales, 0.5), "p5_pct" to pct(finales, 0.05), "p25_pct" to pct(finales, 0.25),
            "p75_pct" to pct(finales, 0.75), "p95_pct" to pct(finales, 0.95), "prob_perder_pct" to redondeo(finales.count { it < 0 } * 100.0 / sims, 1),
            "caida_maxima_mediana_pct" to pct(peores, 0.5), "caida_maxima_p5_pct" to pct(peores, 0.05))
    }

    /** Resuelve A x = b (Gauss con pivote). */
    fun resolver(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray {
        val n = b0.size; val a = Array(n) { a0[it].copyOf() }; val b = b0.copyOf()
        for (c in 0 until n) {
            val p = (c until n).maxByOrNull { abs(a[it][c]) }!!
            val t = a[c]; a[c] = a[p]; a[p] = t; val tb = b[c]; b[c] = b[p]; b[p] = tb
            if (abs(a[c][c]) < 1e-300) continue
            for (r in c + 1 until n) { val f = a[r][c] / a[c][c]; for (k in c until n) a[r][k] -= f * a[c][k]; b[r] -= f * b[c] }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) { var s = b[r]; for (k in r + 1 until n) s -= a[r][k] * x[k]; x[r] = if (abs(a[r][r]) > 1e-300) s / a[r][r] else 0.0 }
        return x
    }

    fun covarianza(R: List<List<Double>>): Array<DoubleArray> {
        val k = R.size; val n = R[0].size; val med = R.map { it.average() }
        return Array(k) { i -> DoubleArray(k) { j -> (0 until n).sumOf { (R[i][it] - med[i]) * (R[j][it] - med[j]) } / (n - 1) + if (i == j) 1e-10 else 0.0 } }
    }

    fun optimizar(series: List<JSONObject>, metodo: String, p: JSONObject): JSONObject {
        val nombres = ArrayList<String>(); val rets = ArrayList<List<Double>>()
        for (s in series) { val x = precios(s.optJSONArray("puntos") ?: JSONArray()); if (x.size >= 40) { nombres.add(s.optString("simbolo", "?")); rets.add(rentabilidades(x)) } }
        if (nombres.size < 2) throw IllegalArgumentException("Hacen falta al menos dos valores con 40 puntos o más")
        val n = rets.minOf { it.size }; val R = rets.map { it.takeLast(n) }
        val cov = covarianza(R); val k = nombres.size
        val vol = DoubleArray(k) { sqrt(cov[it][it]) }
        fun covw(w: DoubleArray) = DoubleArray(k) { i -> (0 until k).sumOf { cov[i][it] * w[it] } }
        var w = when (metodo) {
            "igual" -> DoubleArray(k) { 1.0 }
            "inversa_vol" -> DoubleArray(k) { 1 / vol[it] }
            "min_varianza" -> resolver(cov, DoubleArray(k) { 1.0 }).map { max(0.0, it) }.toDoubleArray().let { if (it.sum() <= 0) DoubleArray(k) { i -> 1 / vol[i] } else it }
            "paridad_riesgo" -> {
                var x = DoubleArray(k) { 1 / vol[it] }
                repeat(200) { val cw = covw(x); val ap = DoubleArray(k) { x[it] * cw[it] }; val m = ap.average()
                    x = DoubleArray(k) { x[it] * sqrt(m / max(ap[it], 1e-18)) }; val s = x.sum(); x = DoubleArray(k) { x[it] / s } }
                x
            }
            else -> throw IllegalArgumentException("metodo debe ser igual, inversa_vol, min_varianza o paridad_riesgo")
        }
        w.sum().let { s -> w = DoubleArray(k) { w[it] / s } }
        val tope = p.optDouble("max_peso_pct", 100.0) / 100
        if (tope * k >= 1) for (it in 0 until 20) {
            val sobra = w.sumOf { max(0.0, it - tope) }; if (sobra < 1e-9) break
            w = DoubleArray(k) { min(w[it], tope) }
            val libres = (0 until k).filter { w[it] < tope - 1e-12 }; if (libres.isEmpty()) break
            val sl = libres.sumOf { w[it] }; for (i in libres) w[i] += sobra * w[i] / sl
        }
        val cw = covw(w)
        val riesgo = sqrt((0 until k).sumOf { w[it] * cw[it] }) * sqrt(252.0)
        val rent = (0 until k).sumOf { R[it].average() * w[it] } * 252
        val out = jo("metodo" to metodo, "pesos" to JSONObject(nombres.indices.associate { nombres[it] to redondeo(w[it] * 100, 2) }),
            "volatilidad_anual_pct" to redondeo(riesgo * 100, 2), "rentabilidad_anual_pct" to redondeo(rent * 100, 2),
            "sharpe" to if (riesgo != 0.0) redondeo(rent / riesgo, 2) else 0.0, "periodos" to n)
        val capital = p.optDouble("capital", 0.0)
        if (capital > 0) out.put("importes", JSONObject(nombres.indices.associate { nombres[it] to redondeo(capital * w[it], 2) }))
        return out
    }

    private val POS = listOf("sube", "subida", "récord", "record", "beneficio", "gana", "supera", "mejora", "alza", "compra", "crece", "rally", "surge", "beats", "upgrade", "profit", "growth", "gain", "bullish", "dividendo")
    private val NEG = listOf("cae", "caída", "caida", "pérdida", "perdida", "pierde", "desplome", "recorta", "demanda", "multa", "quiebra", "baja", "fraude", "falls", "drop", "loss", "downgrade", "lawsuit", "bearish", "cuts", "despidos")
    private fun cuenta(t: String, w: String): Int { var c = 0; var i = t.indexOf(w); while (i >= 0) { c++; i = t.indexOf(w, i + w.length) }; return c }
    fun sentimiento(texto: String): Double {
        val t = texto.lowercase(); val p = POS.sumOf { cuenta(t, it) }; val n = NEG.sumOf { cuenta(t, it) }
        return if (p + n > 0) redondeo((p - n).toDouble() / (p + n), 2) else 0.0
    }
    fun extraerJson(r: String): JSONObject? = Regex("\\{[^{}]*\\}", RegexOption.DOT_MATCHES_ALL).findAll(r).toList().reversed().firstNotNullOfOrNull { try { JSONObject(it.value) } catch (_: Exception) { null } }

    fun informeMesa(simbolo: String, puntos: JSONArray, op: JSONObject, llm: ((String) -> String)?, titulares: List<String>?): JSONObject {
        val x = precios(puntos)
        val s = senalesPrecios(x) ?: return jo("error" to "No hay histórico suficiente de $simbolo (hacen falta 60 sesiones): prueba con conexión o con el rango de 1 año")
        val riesgoPct = op.optDouble("riesgo_pct", 1.0); val maxPeso = op.optDouble("max_peso_pct", 20.0)
        val rr = rentabilidades(x)
        val volAnual = pstdev(rr.takeLast(60)) * sqrt(252.0) * 100
        val pico = x.takeLast(120).max(); val caida = (x.last() / pico - 1) * 100
        val sent = sentimiento((titulares ?: emptyList()).joinToString(" "))
        val traza = JSONArray()
        fun preguntar(papel: String, prompt: String): String {
            if (llm == null) return ""
            val t = try { llm(prompt).trim() } catch (e: Exception) { traza.put(jo("papel" to papel, "error" to e.message)); "" }
            if (t.isNotEmpty()) traza.put(jo("papel" to papel, "ia" to true))
            return t.take(1500)
        }
        val est = s.getJSONObject("estrategias")
        val claves = est.keys().asSequence().toList()
        val tecnico = "Lectura ${s.getString("lectura")} (señal combinada ${fs(s.getDouble("combinada"))}, confianza ${f2(s.getDouble("confianza"))}). " +
            claves.joinToString("; ") { "$it: ${est.getJSONObject(it).getString("detalle")}" } + "."
        val noticias = if (!titulares.isNullOrEmpty()) "${titulares.size} titulares recientes, sentimiento ${fs(sent)}." else "Sin titulares disponibles (sin conexión o sin fuente de noticias)."
        val datos = "Valor: $simbolo. Precio ${f2(x.last())}. $tecnico Volatilidad anual ${f2(volAnual, 0)} %. Distancia al máximo de 6 meses: ${f2(caida, 1)} %. $noticias"
        val alcista = preguntar("alcista", "Eres el analista alcista de una mesa de inversión. Con estos datos, da en 3 frases los argumentos a favor de comprar.\n$datos").ifEmpty {
            "A favor: " + claves.filter { est.getJSONObject(it).getDouble("senal") > 0 }.joinToString("; ") { "$it (${est.getJSONObject(it).getString("detalle")})" }.ifEmpty { "no hay señales técnicas a favor ahora mismo" } + "." }
        val bajista = preguntar("bajista", "Eres el analista bajista de una mesa de inversión. Con estos datos, da en 3 frases los riesgos y argumentos para no comprar o vender.\n$datos").ifEmpty {
            "En contra: " + claves.filter { est.getJSONObject(it).getDouble("senal") < 0 }.joinToString("; ") { "$it (${est.getJSONObject(it).getString("detalle")})" }.ifEmpty { "no hay señales técnicas en contra ahora mismo" } +
                (if (volAnual > 40) "; volatilidad alta (${f2(volAnual, 0)} % anual)" else "") + "." }
        val nota = s.getDouble("combinada") + 0.15 * sent
        val accion = if (nota > 0.25) "comprar" else if (nota < -0.25) "vender" else "mantener"
        val parada = max(2.0, pstdev(rr.takeLast(60)) * sqrt(10.0) * 2 * 100)
        val peso = if (accion == "comprar") min(maxPeso, riesgoPct / parada * 100) else 0.0
        val perfiles = jo("agresivo" to redondeo(min(maxPeso, peso * 1.5), 1), "neutral" to redondeo(peso, 1), "conservador" to redondeo(peso * 0.5, 1))
        val decision = jo("accion" to accion, "confianza" to redondeo(min(1.0, abs(nota) * 0.8 + s.getDouble("confianza") * 0.4), 2), "peso_pct" to perfiles.getDouble("neutral"),
            "parada_pct" to redondeo(parada, 1), "motivo" to "Señal combinada ${fs(s.getDouble("combinada"))}" + (if (!titulares.isNullOrEmpty()) " y sentimiento ${fs(sent)}" else "") + ".")
        val gestor = preguntar("gestor", "Eres el gestor de cartera. Decide sobre el valor con los datos y el debate. Responde SOLO con JSON: {\"accion\": \"comprar|mantener|vender\", \"confianza\": 0..1, " +
            "\"peso_pct\": 0..${f2(maxPeso, 0)}, \"motivo\": \"una frase\"}.\nDatos: $datos\nAlcista: $alcista\nBajista: $bajista\nPropuesta por reglas: $decision")
        val j = if (gestor.isNotEmpty()) extraerJson(gestor) else null
        if (j != null && j.optString("accion") in setOf("comprar", "mantener", "vender")) try {
            decision.put("accion", j.getString("accion")).put("confianza", redondeo(j.optDouble("confianza", decision.getDouble("confianza")).coerceIn(0.0, 1.0), 2))
                .put("peso_pct", redondeo(j.optDouble("peso_pct", decision.getDouble("peso_pct")).coerceIn(0.0, maxPeso), 1))
                .put("motivo", j.optString("motivo").ifEmpty { decision.getString("motivo") }.take(300))
            if (decision.getString("accion") != "comprar") decision.put("peso_pct", 0.0)
            decision.put("con_ia", true)
        } catch (_: Exception) {}
        return jo("simbolo" to simbolo, "ts" to ahora(), "precio" to x.last(), "con_ia" to traza.objetos().any { it.optBoolean("ia") },
            "analistas" to jo("tecnico" to tecnico, "noticias" to noticias, "sentimiento" to sent, "senales" to s),
            "debate" to jo("alcista" to alcista, "bajista" to bajista),
            "riesgo" to jo("volatilidad_anual_pct" to redondeo(volAnual, 1), "distancia_maximo_pct" to redondeo(caida, 1), "pesos_por_perfil" to perfiles),
            "decision" to decision, "traza" to traza, "aviso" to "Informe orientativo: no es asesoramiento financiero y nunca da órdenes por su cuenta.")
    }
}
