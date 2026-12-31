package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * Terminal de bolsa (nexus/office/mercados.py, bolsa_terminal.py y bolsa_analisis.py): recetas de datos de mercado
 * con su fuente y hora (Nasdaq, TradingView, Yahoo, CoinGecko, FRED, Forex Factory), ruta de una pregunta a sus
 * recetas, escritorio de paneles y calculo local de opciones, riesgo, valoracion, cribas, alertas y expedientes.
 */
class SinDatos(m: String) : RuntimeException(m)

internal fun numero(v: Any?): Double? {
    if (v == null || v == JSONObject.NULL) return null
    if (v is Number) return v.toDouble()
    var s = v.toString().trim().replace("$", "").replace("%", "").replace(",", "").replace("+", "")
    if (s in setOf("", "N/A", "NA", "--", "-", ".")) return null
    var mult = 1.0
    if (s.length > 1 && s.last() in "KMBT" && s.dropLast(1).replaceFirst(".", "").replaceFirst("-", "").all { it.isDigit() }) {
        mult = mapOf('K' to 1e3, 'M' to 1e6, 'B' to 1e9, 'T' to 1e12)[s.last()]!!; s = s.dropLast(1)
    }
    return s.toDoubleOrNull()?.times(mult)
}

private fun r4(v: Double?, n: Int = 4): Any = if (v == null || v.isNaN() || v.isInfinite()) JSONObject.NULL else redondeo(v, n)

object Analisis {
    const val AVISO = "Cálculo orientativo con datos públicos; no es asesoramiento financiero."

    fun atr(pts: List<JSONObject>, n: Int = 14): Double? {
        val tr = pts.zipWithNext { a, b -> val c0 = a.getDouble("precio"); val c1 = b.getDouble("precio")
            val hi = b.optDouble("maximo", 0.0).takeIf { it > 0 } ?: max(c0, c1); val lo = b.optDouble("minimo", 0.0).takeIf { it > 0 } ?: min(c0, c1)
            max(hi - lo, max(abs(hi - c0), abs(lo - c0))) }
        if (tr.size < n) return null
        var v = tr.take(n).average(); for (x in tr.drop(n)) v = (v * (n - 1) + x) / n
        return v
    }
    fun vwap(pts: List<JSONObject>): Double? {
        var num = 0.0; var den = 0.0
        for (p in pts) { val vol = p.optDouble("volumen", 0.0); if (vol.isNaN() || vol <= 0) continue
            val px = p.getDouble("precio"); num += (p.optDouble("maximo", px) + p.optDouble("minimo", px) + px) / 3 * vol; den += vol }
        return if (den > 0) num / den else null
    }
    fun estocastico(pts: List<JSONObject>, n: Int = 14): Double? {
        if (pts.size < n) return null
        val v = pts.takeLast(n); val hi = v.maxOf { it.optDouble("maximo", it.getDouble("precio")) }; val lo = v.minOf { it.optDouble("minimo", it.getDouble("precio")) }
        return if (hi == lo) 50.0 else (pts.last().getDouble("precio") - lo) / (hi - lo) * 100
    }
    fun ewma(r: List<Double>, lam: Double = 0.94): Double { if (r.isEmpty()) return 0.0; var v = r[0] * r[0]; for (x in r.drop(1)) v = lam * v + (1 - lam) * x * x; return sqrt(v) }

    fun indicadores(pts: List<JSONObject>): List<JSONObject> {
        val x = pts.map { it.optDouble("precio", 0.0) }.filter { it != 0.0 && !it.isNaN() }
        if (x.size < 15) throw IllegalArgumentException("Hacen falta al menos 15 precios para calcular indicadores")
        val px = x.last(); val filas = arrayListOf(jo("indicador" to "Precio", "valor" to r4(px), "lectura" to ""))
        fun fila(n: String, v: Double?, l: String = "") { if (v != null) filas.add(jo("indicador" to n, "valor" to r4(v), "lectura" to l)) }
        for (k in listOf(20, 50, 200)) { val m = Lab.sma(x, k); fila("Media simple $k", m, if (m == null) "" else if (px > m) "precio por encima" else "precio por debajo") }
        for (k in listOf(12, 26)) fila("Media exponencial $k", Lab.ema(x, k))
        val r = Lab.rsi(x); fila("RSI 14", r, if (r == null) "" else if (r > 70) "sobrecompra" else if (r < 30) "sobreventa" else "neutral")
        Lab.macd(x)?.let { (m, s, h) -> fila("MACD", m); fila("MACD señal", s); fila("MACD histograma", h, if (h > 0) "impulso alcista" else "impulso bajista") }
        Lab.bollinger(x)?.let { b -> fila("Bollinger alta", b[1]); fila("Bollinger baja", b[2])
            if (b[1] > b[2]) { val pos = (px - b[2]) / (b[1] - b[2]) * 100; fila("Posición en las bandas (%)", pos, if (pos > 85) "cerca de la banda alta" else if (pos < 15) "cerca de la banda baja" else "zona media") } }
        val a = atr(pts); fila("ATR 14", a, if (a == null) "" else "${f2(a / px * 100)} % del precio")
        fila("VWAP del periodo", vwap(pts))
        val k = estocastico(pts); fila("Estocástico 14", k, if (k == null) "" else if (k > 80) "sobrecompra" else if (k < 20) "sobreventa" else "neutral")
        val rets = Lab.rentabilidades(x)
        if (rets.size > 10) { val per = Lab.periodosAnio(pts.mapNotNull { it.optDouble("ts", Double.NaN).takeIf { t -> !t.isNaN() } })
            fila("Volatilidad anualizada (%)", Lab.pstdev(rets) * sqrt(per) * 100); fila("Volatilidad EWMA (%)", ewma(rets) * sqrt(per) * 100) }
        fila("Máximo del periodo", x.max(), "${fs((px / x.max() - 1) * 100, 1)} % desde el máximo")
        fila("Mínimo del periodo", x.min(), "${fs((px / x.min() - 1) * 100, 1)} % desde el mínimo")
        fila("Rentabilidad del periodo (%)", (px / x[0] - 1) * 100)
        return filas
    }

    private fun erf(z: Double): Double {   // Abramowitz-Stegun 7.1.26 con refinado (error < 1e-7)
        val t = 1.0 / (1.0 + 0.5 * abs(z))
        val y = 1 - t * exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806 + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277)))))))))
        return if (z >= 0) y else -y
    }
    fun N(x: Double) = 0.5 * (1.0 + erf(x / sqrt(2.0)))
    fun n(x: Double) = exp(-0.5 * x * x) / sqrt(2 * Math.PI)

    fun blackScholes(S0: Double, K: Double, t0: Double, r: Double, sig0: Double, tipo: String = "call", q: Double = 0.0): JSONObject {
        val t = max(t0, 1e-6); val sigma = max(sig0, 1e-6); val call = tipo.lowercase().startsWith("c"); val S = S0
        val d1 = (ln(S / K) + (r - q + sigma * sigma / 2) * t) / (sigma * sqrt(t)); val d2 = d1 - sigma * sqrt(t)
        val df = exp(-r * t); val dq = exp(-q * t)
        val precio: Double; val delta: Double; val theta: Double; val rho: Double
        if (call) { precio = S * dq * N(d1) - K * df * N(d2); delta = dq * N(d1); theta = (-S * dq * n(d1) * sigma / (2 * sqrt(t)) - r * K * df * N(d2) + q * S * dq * N(d1)) / 365; rho = K * t * df * N(d2) / 100 }
        else { precio = K * df * N(-d2) - S * dq * N(-d1); delta = -dq * N(-d1); theta = (-S * dq * n(d1) * sigma / (2 * sqrt(t)) + r * K * df * N(-d2) - q * S * dq * N(-d1)) / 365; rho = -K * t * df * N(-d2) / 100 }
        return jo("precio" to r4(precio), "delta" to r4(delta), "gamma" to r4(dq * n(d1) / (S * sigma * sqrt(t)), 6), "theta" to r4(theta),
            "vega" to r4(S * dq * n(d1) * sqrt(t) / 100), "rho" to r4(rho), "prob_en_dinero_pct" to r4((if (call) N(d2) else N(-d2)) * 100, 2))
    }
    fun volImplicita(precio: Double, S: Double, K: Double, t0: Double, r: Double = 0.04, tipo: String = "call"): Double? {
        val t = max(t0, 1e-6); val call = tipo.lowercase().startsWith("c")
        val intr = if (call) max(0.0, S - K * exp(-r * t)) else max(0.0, K * exp(-r * t) - S)
        if (precio <= intr + 1e-9 || precio >= (if (call) S else K)) return null
        var lo = 0.005; var hi = 6.0
        repeat(70) { val mid = (lo + hi) / 2; if (blackScholes(S, K, t, r, mid, tipo).getDouble("precio") > precio) hi = mid else lo = mid }
        val v = (lo + hi) / 2; return if (v > 5.9 || v < 0.006) null else v
    }

    data class Pata(val tipo: String, val lado: String, val desp: Int, val cant: Int)
    val ESTRATEGIAS = linkedMapOf(
        "call_comprada" to ("Call comprada: alcista con pérdida limitada a la prima" to listOf(Pata("call", "compra", 0, 1))),
        "put_comprada" to ("Put comprada: bajista o seguro" to listOf(Pata("put", "compra", 0, 1))),
        "call_cubierta" to ("Call cubierta: acciones más call vendida; renta a cambio de limitar la subida" to listOf(Pata("accion", "compra", 0, 1), Pata("call", "venta", 5, 1))),
        "put_protectora" to ("Put protectora: acciones más put comprada; seguro contra caídas" to listOf(Pata("accion", "compra", 0, 1), Pata("put", "compra", -5, 1))),
        "collar" to ("Collar: acciones, put comprada y call vendida" to listOf(Pata("accion", "compra", 0, 1), Pata("put", "compra", -5, 1), Pata("call", "venta", 5, 1))),
        "diferencial_alcista" to ("Diferencial alcista con calls" to listOf(Pata("call", "compra", 0, 1), Pata("call", "venta", 5, 1))),
        "diferencial_bajista" to ("Diferencial bajista con puts" to listOf(Pata("put", "compra", 0, 1), Pata("put", "venta", -5, 1))),
        "cono" to ("Cono comprado (straddle): gana si se mueve mucho en cualquier sentido" to listOf(Pata("call", "compra", 0, 1), Pata("put", "compra", 0, 1))),
        "cuna" to ("Cuna comprada (strangle): como el cono pero más barata" to listOf(Pata("call", "compra", 5, 1), Pata("put", "compra", -5, 1))),
        "mariposa" to ("Mariposa con calls: gana si el precio se queda quieto" to listOf(Pata("call", "compra", -5, 1), Pata("call", "venta", 0, 2), Pata("call", "compra", 5, 1))),
        "condor_hierro" to ("Cóndor de hierro: cobra prima si el precio se queda en un rango" to listOf(Pata("put", "compra", -10, 1), Pata("put", "venta", -5, 1), Pata("call", "venta", 5, 1), Pata("call", "compra", 10, 1))))

    private fun prima(o: JSONObject?): Double? { if (o == null) return null; val c = numero(o.opt("compra")); val v = numero(o.opt("venta")); return if (c != null && v != null && c > 0 && v > 0) (c + v) / 2 else numero(o.opt("ultimo")) }

    fun patasDe(est: String, S: Double, dias: Double = 30.0, vol: Double = 0.25, r: Double = 0.04, cadena: List<JSONObject>? = null): JSONArray {
        val e = ESTRATEGIAS[est] ?: throw IllegalArgumentException("estrategia desconocida; disponibles: ${ESTRATEGIAS.keys.joinToString()}")
        val t = max(dias, 0.5) / 365; val out = JSONArray()
        for (p in e.second) {
            if (p.tipo == "accion") { out.put(jo("tipo" to "accion", "lado" to p.lado, "precio" to S, "cantidad" to p.cant)); continue }
            var strike = S * (1 + p.desp / 100.0); var pr: Double? = null
            if (!cadena.isNullOrEmpty()) { val f = cadena.minBy { abs(it.getDouble("strike") - strike) }; strike = f.getDouble("strike"); pr = prima(f.optJSONObject(p.tipo)) }
            if (pr == null || pr == 0.0) pr = blackScholes(S, strike, t, r, vol, p.tipo).getDouble("precio")
            out.put(jo("tipo" to p.tipo, "lado" to p.lado, "strike" to redondeo(strike, 2), "prima" to redondeo(pr, 4), "cantidad" to p.cant))
        }
        return out
    }

    fun estrategiaOpciones(patas: JSONArray, S0: Double, mult: Int = 100, dias: Double? = null, vol: Double? = null, r: Double = 0.04): JSONObject {
        if (patas.length() == 0) throw IllegalArgumentException("Hace falta al menos una pata")
        data class P(val tipo: String, val signo: Int, val k: Double, val prima: Double, val cant: Double)
        val norm = patas.objetos().map { p ->
            val tipo = p.optString("tipo", "call").lowercase(); val signo = if (p.optString("lado", "compra").lowercase().startsWith("c")) 1 else -1
            val cant = p.optDouble("cantidad", 1.0).let { if (it.isNaN() || it == 0.0) 1.0 else it }
            if (tipo.startsWith("a")) P("accion", signo, p.optDouble("precio", S0).let { if (it.isNaN()) S0 else it }, 0.0, cant)
            else {
                if (p.isNull("strike") || !p.has("strike")) throw IllegalArgumentException("Cada opción necesita su strike")
                val k = p.getDouble("strike"); val t = if (tipo.startsWith("c")) "call" else "put"
                val pr = if (p.has("prima") && !p.isNull("prima")) p.getDouble("prima") else { if (dias == null || vol == null) throw IllegalArgumentException("Sin prima hay que dar dias y vol para calcularla"); blackScholes(S0, k, dias / 365, r, vol, t).getDouble("precio") }
                P(t, signo, k, pr, cant)
            }
        }
        fun res(S: Double) = norm.sumOf { p -> if (p.tipo == "accion") p.signo * (S - p.k) * p.cant * mult else p.signo * ((if (p.tipo == "call") max(0.0, S - p.k) else max(0.0, p.k - S)) - p.prima) * p.cant * mult }
        val niveles = (norm.filter { it.tipo != "accion" }.map { it.k } + S0).toSortedSet()
        val lo = niveles.first() * 0.5; val hi = niveles.last() * 1.5; val paso = (hi - lo) / 240
        val xs = ((0..240).map { lo + it * paso } + niveles).toSortedSet().toList(); val ys = xs.map { res(it) }
        val eq = ArrayList<Double>()
        for (i in 0 until xs.size - 1) { val y0 = ys[i]; val y1 = ys[i + 1]; if (y0 == 0.0) eq.add(xs[i]) else if (y0 * y1 < 0) eq.add(xs[i] - y0 * (xs[i + 1] - xs[i]) / (y1 - y0)) }
        val pend = norm.filter { it.tipo in setOf("call", "accion") }.sumOf { it.signo * it.cant }
        val enCero = res(0.0)
        val maximo = if (pend > 1e-9) null else max(ys.max(), enCero); val minimo = if (pend < -1e-9) null else min(ys.min(), enCero)
        val coste = norm.filter { it.tipo != "accion" }.sumOf { it.signo * it.prima * it.cant * mult }
        val out = jo("coste_neto" to r4(coste, 2), "tipo_coste" to if (coste > 0) "se paga" else "se cobra",
            "beneficio_maximo" to (maximo?.let { r4(it, 2) } ?: "ilimitado"), "perdida_maxima" to (minimo?.let { r4(it, 2) } ?: "ilimitada"),
            "puntos_equilibrio" to JSONArray(eq.map { r4(it, 2) }), "resultado_al_precio_actual" to r4(res(S0), 2),
            "curva" to JSONArray(xs.indices.filter { it % 12 == 0 }.map { jo("precio" to r4(xs[it], 2), "resultado" to r4(ys[it], 2)) }),
            "patas" to JSONArray(norm.map { jo("tipo" to it.tipo, "lado" to if (it.signo > 0) "compra" else "venta", "strike" to (if (it.tipo != "accion") it.k else JSONObject.NULL),
                "prima" to (if (it.tipo != "accion") it.prima else JSONObject.NULL), "cantidad" to it.cant) }), "aviso" to AVISO)
        if (dias != null && vol != null && dias > 0 && vol > 0) {
            val t = max(dias, 0.5) / 365; val g = linkedMapOf("delta" to 0.0, "gamma" to 0.0, "theta" to 0.0, "vega" to 0.0)
            for (p in norm) { if (p.tipo == "accion") { g["delta"] = g["delta"]!! + p.signo * p.cant * mult; continue }
                val b = blackScholes(S0, p.k, t, r, vol, p.tipo); for (k in g.keys.toList()) g[k] = g[k]!! + p.signo * p.cant * mult * b.getDouble(k) }
            out.put("griegas", JSONObject(g.mapValues { r4(it.value, 3) }))
            val mu = ln(S0) + (r - vol * vol / 2) * t; val sd = vol * sqrt(t)
            var prob = 0.0; var prev: Pair<Double, Double>? = null
            for (i in xs.indices) { val c = if (xs[i] > 0) N((ln(xs[i]) - mu) / sd) else 0.0
                if (prev != null && (ys[i] > 0 || prev.second > 0)) prob += (c - prev.first) * if (ys[i] > 0 && prev.second > 0) 1.0 else 0.5
                prev = c to ys[i] }
            out.put("prob_beneficio_pct", r4(prob * 100, 1))
        }
        return out
    }

    fun cuantil(o: List<Double>, q: Double): Double { if (o.isEmpty()) return 0.0; val pos = q * (o.size - 1); val i = pos.toInt(); return o[i] + (o[min(i + 1, o.size - 1)] - o[i]) * (pos - i) }
    fun caidaMaxima(v: List<Double>): Double { var pico = v[0]; var peor = 0.0; for (x in v) { pico = max(pico, x); peor = min(peor, x / pico - 1) }; return peor }
    fun corr(a0: List<Double>, b0: List<Double>): Double? {
        val k = min(a0.size, b0.size); if (k < 5) return null
        val a = a0.takeLast(k); val b = b0.takeLast(k); val ma = a.average(); val mb = b.average()
        val va = a.sumOf { (it - ma).pow(2) }; val vb = b.sumOf { (it - mb).pow(2) }
        return if (va <= 0 || vb <= 0) null else a.indices.sumOf { (a[it] - ma) * (b[it] - mb) } / sqrt(va * vb)
    }
    fun beta(r0: List<Double>, m0: List<Double>): Double? {
        val k = min(r0.size, m0.size); if (k < 10) return null
        val a = r0.takeLast(k); val b = m0.takeLast(k); val mb = b.average(); val ma = a.average(); val v = b.sumOf { (it - mb).pow(2) }
        return if (v <= 0) null else a.indices.sumOf { (a[it] - ma) * (b[it] - mb) } / v
    }

    fun riesgo(series: List<JSONObject>, pesos: JSONObject?, capital: Double = 10000.0, confianza: Double = 0.95, horizonte: Int = 1, referencia: JSONArray? = null): JSONObject {
        val limpias = series.map { it.optString("simbolo", "?") to Lab.precios(it.optJSONArray("puntos") ?: JSONArray()) }.filter { it.second.size >= 30 }
        if (limpias.isEmpty()) throw IllegalArgumentException("Hacen falta al menos 30 precios de cada valor")
        val k = limpias.minOf { it.second.size }
        val rets = linkedMapOf<String, List<Double>>().apply { for ((nm, x) in limpias) put(nm, Lab.rentabilidades(x.takeLast(k))) }
        val m = rets.values.minOf { it.size }
        var w = rets.keys.associateWith { pesos?.optDouble(it, 1.0)?.takeIf { v -> !v.isNaN() } ?: 1.0 }
        val tot = w.values.sumOf { abs(it) }.let { if (it == 0.0) 1.0 else it }; w = w.mapValues { it.value / tot }
        val cartera = (0 until m).map { i -> rets.keys.sumOf { s -> w[s]!! * rets[s]!!.takeLast(m)[i] } }
        val orden = cartera.sorted(); val q = cuantil(orden, 1 - confianza)
        val cola = orden.filter { it <= q }.ifEmpty { listOf(q) }; val raiz = sqrt(max(1, horizonte).toDouble())
        val sd = Lab.pstdev(cartera)
        val z = mapOf(0.9 to 1.2816, 0.95 to 1.6449, 0.975 to 1.96, 0.99 to 2.3263)[redondeo(confianza, 3)] ?: 1.6449
        val valor = ArrayList<Double>().apply { add(1.0); for (x in cartera) add(last() * (1 + x)) }
        val out = jo("valores" to JSONArray(rets.keys.toList()), "pesos_pct" to JSONObject(w.mapValues { r4(it.value * 100, 2) }), "sesiones" to m,
            "confianza_pct" to confianza * 100, "horizonte_sesiones" to horizonte, "var_historico_pct" to r4(-q * raiz * 100, 3), "var_historico" to r4(-q * raiz * capital, 2),
            "var_parametrico_pct" to r4((z * sd - cartera.average()) * raiz * 100, 3), "cvar_pct" to r4(-cola.average() * raiz * 100, 3), "cvar" to r4(-cola.average() * raiz * capital, 2),
            "volatilidad_anual_pct" to r4(sd * sqrt(252.0) * 100, 2), "volatilidad_ewma_anual_pct" to r4(ewma(cartera) * sqrt(252.0) * 100, 2),
            "caida_maxima_pct" to r4(caidaMaxima(valor) * 100, 2), "peor_sesion_pct" to r4(orden.first() * 100, 2), "mejor_sesion_pct" to r4(orden.last() * 100, 2), "aviso" to AVISO)
        if (referencia != null && referencia.length() > 0) { val ref = Lab.rentabilidades(Lab.precios(referencia)); out.put("beta", r4(beta(cartera, ref), 3)).put("correlacion_con_referencia", r4(corr(cartera, ref), 3)) }
        val nombres = rets.keys.toList()
        if (nombres.size > 1) {
            out.put("correlaciones", JSONArray(nombres.indices.flatMap { i -> (i + 1 until nombres.size).map { j -> jo("a" to nombres[i], "b" to nombres[j], "correlacion" to r4(corr(rets[nombres[i]]!!, rets[nombres[j]]!!), 3)) } }))
            val suma = nombres.sumOf { abs(w[it]!!) * Lab.pstdev(rets[it]!!) }
            out.put("ratio_diversificacion", if (sd > 0) r4(suma / sd, 3) else JSONObject.NULL)
        }
        return out
    }

    val ESCENARIOS = linkedMapOf(
        "crisis_2008" to ("Crisis financiera de 2008" to mapOf("renta_variable" to -45.0, "bonos" to 6.0, "oro" to 5.0, "cripto" to -60.0, "materias_primas" to -35.0, "inmobiliario" to -40.0, "efectivo" to 0.0)),
        "covid_2020" to ("Desplome del covid (febrero-marzo de 2020)" to mapOf("renta_variable" to -34.0, "bonos" to 3.0, "oro" to -3.0, "cripto" to -50.0, "materias_primas" to -30.0, "inmobiliario" to -40.0, "efectivo" to 0.0)),
        "subida_tipos_2022" to ("Subida de tipos de 2022" to mapOf("renta_variable" to -25.0, "bonos" to -17.0, "oro" to -1.0, "cripto" to -65.0, "materias_primas" to 16.0, "inmobiliario" to -26.0, "efectivo" to 0.0)),
        "punto_com_2000" to ("Pinchazo de las puntocom" to mapOf("renta_variable" to -49.0, "bonos" to 12.0, "oro" to 0.0, "cripto" to 0.0, "materias_primas" to -10.0, "inmobiliario" to 10.0, "efectivo" to 0.0)),
        "inflacion_70" to ("Estanflación de los años setenta" to mapOf("renta_variable" to -40.0, "bonos" to -20.0, "oro" to 70.0, "cripto" to 0.0, "materias_primas" to 60.0, "inmobiliario" to -10.0, "efectivo" to 0.0)),
        "correccion" to ("Corrección corriente del 10 %" to mapOf("renta_variable" to -10.0, "bonos" to 1.0, "oro" to 1.0, "cripto" to -20.0, "materias_primas" to -5.0, "inmobiliario" to -8.0, "efectivo" to 0.0)))

    fun estres(pos: List<JSONObject>, escenarios: List<String>?): JSONObject {
        val total = pos.sumOf { it.optDouble("valor", 0.0).let { v -> if (v.isNaN()) 0.0 else v } }
        if (total <= 0) throw IllegalArgumentException("Las posiciones necesitan su valor")
        val filas = (escenarios ?: ESCENARIOS.keys.toList()).mapNotNull { c -> ESCENARIOS[c]?.let { (nombre, ch) ->
            var perd = 0.0
            val det = pos.map { p -> val clase = p.optString("clase", "renta_variable").ifEmpty { "renta_variable" }
                var choque = ch[clase] ?: ch["renta_variable"]!!; if (clase == "renta_variable") choque *= p.optDouble("beta", 1.0).let { if (it.isNaN() || it == 0.0) 1.0 else it }
                choque = max(choque, -100.0); val d = p.optDouble("valor", 0.0) * choque / 100; perd += d
                jo("simbolo" to p.optString("simbolo", "?"), "choque_pct" to r4(choque, 1), "resultado" to r4(d, 2)) }
            jo("escenario" to c, "nombre" to nombre, "resultado" to r4(perd, 2), "resultado_pct" to r4(perd / total * 100, 2), "detalle" to JSONArray(det)) } }
        return jo("valor_cartera" to r4(total, 2), "escenarios" to JSONArray(filas.sortedBy { it.getDouble("resultado") }), "aviso" to AVISO)
    }

    fun kelly(p0: Double, ratio: Double): JSONObject {
        val p = if (p0 > 1) p0 / 100 else p0; val f = if (ratio > 0) p - (1 - p) / ratio else 0.0
        return jo("fraccion_pct" to r4(max(f, 0.0) * 100, 2), "media_kelly_pct" to r4(max(f, 0.0) * 50, 2), "esperanza_por_unidad_arriesgada" to r4(p * ratio - (1 - p), 3),
            "lectura" to if (f <= 0) "sin ventaja: no operar" else "hay ventaja si la probabilidad estimada es cierta")
    }
    fun tamanoPosicion(capital: Double, riesgoPct: Double, entrada: Double, stop: Double, objetivo: Double?, prob: Double?, maxPeso: Double = 100.0): JSONObject {
        val por = abs(entrada - stop); if (por <= 0 || entrada <= 0) throw IllegalArgumentException("La entrada y el stop tienen que ser distintos y positivos")
        var acc = floor(capital * riesgoPct / 100 / por); val tope = floor(capital * maxPeso / 100 / entrada); val lim = acc > tope; acc = min(acc, tope)
        val out = jo("acciones" to acc.toLong(), "importe" to r4(acc * entrada, 2), "peso_pct" to r4(acc * entrada / capital * 100, 2), "riesgo_por_accion" to r4(por, 4),
            "perdida_si_salta_el_stop" to r4(acc * por, 2), "riesgo_real_pct" to r4(acc * por / capital * 100, 3), "limitado_por_peso_maximo" to lim,
            "lado" to if (stop < entrada) "largo" else "corto", "aviso" to AVISO)
        if (objetivo != null) { val ratio = abs(objetivo - entrada) / por
            out.put("ratio_beneficio_riesgo", r4(ratio, 2)).put("beneficio_en_objetivo", r4(acc * abs(objetivo - entrada), 2)).put("acierto_minimo_pct", r4(100 / (1 + ratio), 1))
            if (prob != null) out.put("kelly", kelly(prob, ratio)) }
        return out
    }
    fun dcf(fcf: Double, crec: Double, desc: Double, term: Double = 2.0, anios: Int = 10, deuda: Double = 0.0, acciones: Double = 0.0, desvanecer: Boolean = true): JSONObject {
        val g = crec / 100; val r = desc / 100; val gt = term / 100
        if (r <= gt) throw IllegalArgumentException("La tasa de descuento tiene que ser mayor que el crecimiento terminal")
        var flujo = fcf; var valor = 0.0; val filas = JSONArray()
        for (i in 1..anios) { val gi = if (desvanecer) g + (gt - g) * (i - 1) / max(1, anios - 1) else g; flujo *= 1 + gi; val act = flujo / (1 + r).pow(i); valor += act
            filas.put(jo("anio" to i, "crecimiento_pct" to r4(gi * 100, 2), "flujo" to r4(flujo, 2), "valor_actual" to r4(act, 2))) }
        val terminal = flujo * (1 + gt) / (r - gt) / (1 + r).pow(anios); val emp = valor + terminal; val cap = emp - deuda
        val out = jo("valor_empresa" to r4(emp, 2), "valor_capital" to r4(cap, 2), "valor_flujos" to r4(valor, 2), "valor_terminal" to r4(terminal, 2),
            "peso_terminal_pct" to (if (emp != 0.0) r4(terminal / emp * 100, 1) else JSONObject.NULL), "flujos" to filas, "aviso" to AVISO)
        if (acciones != 0.0) out.put("valor_por_accion", r4(cap / acciones, 2))
        return out
    }
    fun dcfInverso(precio: Double, acciones: Double, fcf: Double, desc: Double, term: Double = 2.0, anios: Int = 10, deuda: Double = 0.0): JSONObject {
        val obj = precio * acciones + deuda
        if (fcf <= 0) throw IllegalArgumentException("El DCF inverso necesita un flujo de caja positivo")
        fun v(g: Double) = dcf(fcf, g, desc, term, anios).getDouble("valor_empresa")
        var lo = -50.0; var hi = 150.0
        if (v(hi) < obj) return jo("crecimiento_implicito_pct" to JSONObject.NULL, "lectura" to "ni con un 150 % anual se justifica el precio", "aviso" to AVISO)
        repeat(60) { val mid = (lo + hi) / 2; if (v(mid) > obj) hi = mid else lo = mid }
        val g = (lo + hi) / 2
        return jo("crecimiento_implicito_pct" to r4(g, 2), "valor_empresa_objetivo" to r4(obj, 2),
            "lectura" to if (g > 20) "el precio descuenta un crecimiento muy alto" else if (g > 10) "el precio descuenta un crecimiento alto" else if (g > 3) "el precio descuenta un crecimiento moderado" else "el precio descuenta poco o ningún crecimiento",
            "supuestos" to jo("descuento_pct" to desc, "terminal_pct" to term, "anios" to anios), "aviso" to AVISO)
    }

    /** Formula segura sobre los campos de una fila: numeros, campos, + - * / % ** //, comparaciones, and/or/not y abs min max round sqrt log exp. */
    class Formula(texto: String, private val fila: JSONObject) {
        private val toks: List<String>; private var i = 0
        init {
            val t = (" " + texto + " ").replace(" y ", " and ").replace(" o ", " or ")
            toks = Regex("\\d+\\.?\\d*(?:[eE][-+]?\\d+)?|[A-Za-z_][\\w.]*|\\*\\*|//|>=|<=|==|!=|'[^']*'|\"[^\"]*\"|[-+*/%()<>,=]").findAll(t).map { it.value }.toList()
        }
        private fun ver() = toks.getOrNull(i); private fun tomar() = toks[i++]
        fun evaluar(): Any? { val v = orx(); if (i < toks.size) throw IllegalArgumentException("la fórmula solo admite campos, números, operaciones y comparaciones"); return v }
        private fun verdad(v: Any?) = when (v) { null -> false; is Boolean -> v; is Double -> v != 0.0; is String -> v.isNotEmpty(); else -> true }
        private fun orx(): Any? { var v = andx(); while (ver() == "or") { tomar(); val d = andx(); v = verdad(v) || verdad(d) }; return v }
        private fun andx(): Any? { var v = notx(); while (ver() == "and") { tomar(); val d = notx(); v = verdad(v) && verdad(d) }; return v }
        private fun notx(): Any? = if (ver() == "not") { tomar(); !verdad(notx()) } else cmp()
        private fun cmp(): Any? {
            var izq = suma(); if (ver() !in setOf(">", "<", ">=", "<=", "==", "!=", "=")) return izq
            var ok = true
            while (ver() in setOf(">", "<", ">=", "<=", "==", "!=", "=")) {
                val op = tomar(); val d = suma()
                if (izq == null || d == null) ok = false
                else { val c = if (izq is Double && d is Double) izq.compareTo(d) else izq.toString().compareTo(d.toString())
                    if (!when (op) { ">" -> c > 0; "<" -> c < 0; ">=" -> c >= 0; "<=" -> c <= 0; "!=" -> c != 0; else -> c == 0 }) ok = false }
                izq = d
            }
            return ok
        }
        private fun suma(): Any? { var v = prod(); while (ver() == "+" || ver() == "-") { val op = tomar(); val d = prod(); v = if (v == null || d == null) null else if (op == "+") (v as Double) + (d as Double) else (v as Double) - (d as Double) }; return v }
        private fun prod(): Any? {
            var v = unario()
            while (ver() in setOf("*", "/", "%", "//")) { val op = tomar(); val d = unario()
                v = if (v == null || d == null) null else { val a = v as Double; val b = d as Double
                    when (op) { "*" -> a * b; "/" -> if (b == 0.0) null else a / b; "%" -> if (b == 0.0) null else a.mod(b); else -> if (b == 0.0) null else floor(a / b) } } }
            return v
        }
        private fun unario(): Any? = when (ver()) { "-" -> { tomar(); (unario() as Double?)?.let { -it } }; "+" -> { tomar(); unario() }; else -> pot() }
        private fun pot(): Any? { val b = atomo(); if (ver() == "**") { tomar(); val e = unario() as Double?; if (e != null && abs(e) > 16) throw IllegalArgumentException("exponente demasiado grande"); return if (b == null || e == null) null else (b as Double).pow(e) }; return b }
        private fun atomo(): Any? {
            val t = ver() ?: throw IllegalArgumentException("fórmula incompleta"); tomar()
            if (t == "(") { val v = orx(); if (ver() != ")") throw IllegalArgumentException("falta un paréntesis"); tomar(); return v }
            if (t[0].isDigit()) return t.toDouble()
            if (t.startsWith("'") || t.startsWith("\"")) return t.substring(1, t.length - 1)
            if (t == "True" || t == "true") return true; if (t == "False" || t == "false") return false
            if (ver() == "(") {
                tomar(); val args = ArrayList<Any?>()
                if (ver() != ")") { args.add(orx()); while (ver() == ",") { tomar(); args.add(orx()) } }
                if (ver() != ")") throw IllegalArgumentException("falta un paréntesis"); tomar()
                if (args.any { it == null }) return null
                val d = args.map { it as Double }
                return when (t) { "abs" -> abs(d[0]); "min" -> d.min(); "max" -> d.max(); "round" -> if (d.size > 1) redondeo(d[0], d[1].toInt()) else Math.round(d[0]).toDouble()
                    "sqrt" -> sqrt(d[0]); "log" -> ln(d[0]); "exp" -> exp(d[0]); else -> throw IllegalArgumentException("función no admitida: $t") }
            }
            if (!fila.has(t)) throw NoSuchElementException(t)
            val v = fila.opt(t)
            return when (v) { null, JSONObject.NULL -> null; is Number -> v.toDouble(); is Boolean -> v; else -> v.toString() }
        }
    }
    fun evaluar(expr: String, fila: JSONObject): Any? = Formula(expr, fila).evaluar()

    val CRIBAS = linkedMapOf(
        "graham" to listOf("Valor defensivo (Benjamin Graham): barato, solvente y con dividendo", "per < 15, precio_valor_contable < 1.5, ratio_corriente > 2, rentabilidad_dividendo_pct > 0", "per * precio_valor_contable", "false"),
        "lynch" to listOf("Crecimiento a precio razonable (Peter Lynch): PEG bajo", "per > 0, per < 25, crecimiento_bpa_pct > 10, deuda_sobre_fondos_propios < 1", "per / crecimiento_bpa_pct", "false"),
        "greenblatt" to listOf("Fórmula mágica (Joel Greenblatt): buenos negocios a buen precio", "roe_pct > 15, per > 0, per < 20, capitalizacion > 1000000000", "roe_pct / per", "true"),
        "buffett" to listOf("Calidad duradera (Warren Buffett): rentabilidad alta, poca deuda, márgenes amplios", "roe_pct > 15, margen_neto_pct > 10, deuda_sobre_fondos_propios < 0.8, capitalizacion > 5000000000", "roe_pct + margen_neto_pct", "true"),
        "dividendo" to listOf("Rentas: dividendo alto y sostenible", "rentabilidad_dividendo_pct > 3.5, per > 0, per < 25, deuda_sobre_fondos_propios < 1.5", "rentabilidad_dividendo_pct", "true"),
        "impulso" to listOf("Impulso: lo que más sube con volumen", "semestre_pct > 15, volumen_relativo > 1, capitalizacion > 2000000000", "semestre_pct", "true"),
        "pequenas_valor" to listOf("Pequeñas empresas baratas", "capitalizacion < 2000000000, capitalizacion > 100000000, per > 0, per < 12, precio_valor_contable < 1.5", "per", "false"))

    fun puntuar(filas: List<JSONObject>, formula: String, desc: Boolean = true, limite: Int = 25): List<JSONObject> {
        val con = ArrayList<JSONObject>(); val sin = ArrayList<JSONObject>()
        for (f in filas) { val v = try { evaluar(formula, f) } catch (_: Exception) { null }
            val c = JSONObject(f.toString()); if (v is Double && !v.isNaN() && !v.isInfinite()) { c.put("puntuacion", r4(v)); con.add(c) } else { c.put("puntuacion", JSONObject.NULL); sin.add(c) } }
        con.sortBy { it.getDouble("puntuacion") }; if (desc) con.reverse()
        return (con + sin).take(limite)
    }

    fun validarPorTramos(series: List<JSONObject>, params: JSONObject, tramos0: Int = 4): JSONObject {
        val n = series.minOfOrNull { it.optJSONArray("puntos")?.length() ?: 0 } ?: 0
        val tramos = tramos0.coerceIn(2, 8); val largo = n / tramos
        if (largo < 80) throw IllegalArgumentException("No hay histórico para tantos tramos: hacen falta 80 sesiones por tramo")
        val filas = JSONArray()
        for (i in 0 until tramos) {
            val trozo = series.map { s -> val pts = s.getJSONArray("puntos").objetos().takeLast(n).subList(i * largo, (i + 1) * largo); jo("simbolo" to s.optString("simbolo"), "puntos" to JSONArray(pts)) }
            try {
                val p = JSONObject(params.toString()).put("fuera_muestra_pct", 0)
                val r = Lab.backtest(trozo, p); val m = r.optJSONObject("metricas") ?: JSONObject()
                val f = jo("tramo" to i + 1, "desde" to trozo[0].getJSONArray("puntos").getJSONObject(0).opt("ts"), "hasta" to trozo[0].getJSONArray("puntos").let { it.getJSONObject(it.length() - 1).opt("ts") })
                for (k in listOf("rentabilidad_pct", "sharpe", "caida_maxima_pct")) if (m.has(k)) f.put(k, m.get(k))
                f.put("operaciones", r.optJSONObject("operaciones")?.optInt("operaciones") ?: 0)
                f.put("resumen", JSONObject(r.keys().asSequence().filter { r.get(it) is Number || r.get(it) is String }.associateWith { r.get(it) }))
                filas.put(f)
            } catch (e: Exception) { filas.put(jo("tramo" to i + 1, "error" to (e.message ?: "").take(160))) }
        }
        val buenos = filas.objetos().filter { it.has("rentabilidad_pct") }; val pos = buenos.count { it.getDouble("rentabilidad_pct") > 0 }
        return jo("tramos" to filas, "tramos_en_positivo" to pos, "tramos_validos" to buenos.size,
            "lectura" to if (buenos.isEmpty()) "sin datos suficientes" else if (pos == buenos.size) "consistente" else if (pos > 0) "irregular: gana en unos tramos y pierde en otros" else "pierde en todos los tramos", "aviso" to AVISO)
    }
}

/** Datos de mercado al dia, con cache y cadena de fuentes. */
class Mercados(val n: Nucleo) {
    companion object {
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        const val NASDAQ = "https://api.nasdaq.com/api"
        const val TV_SCAN = "https://scanner.tradingview.com"
        val BOLSAS = linkedMapOf(".MC" to listOf("BME", "spain", "ES"), ".DE" to listOf("XETR", "germany", "DE"), ".PA" to listOf("EURONEXT", "france", "FR"),
            ".AS" to listOf("EURONEXT", "netherlands", "NL"), ".L" to listOf("LSE", "uk", "GB"), ".MI" to listOf("MIL", "italy", "IT"), ".SW" to listOf("SIX", "switzerland", "CH"),
            ".LS" to listOf("EURONEXT", "portugal", "PT"), ".BR" to listOf("EURONEXT", "belgium", "BE"), ".T" to listOf("TSE", "japan", "JP"), ".HK" to listOf("HKEX", "hongkong", "HK"),
            ".TO" to listOf("TSX", "canada", "CA"), ".AX" to listOf("ASX", "australia", "AU"), ".SA" to listOf("BMFBOVESPA", "brazil", "BR"), ".MX" to listOf("BMV", "mexico", "MX"))
        val MERCADOS_TV = mapOf("US" to "america", "ES" to "spain", "DE" to "germany", "FR" to "france", "GB" to "uk", "IT" to "italy", "NL" to "netherlands", "CH" to "switzerland",
            "PT" to "portugal", "JP" to "japan", "CA" to "canada", "AU" to "australia", "BR" to "brazil", "MX" to "mexico", "IN" to "india", "CN" to "china", "KR" to "korea",
            "SE" to "sweden", "BE" to "belgium", "AR" to "argentina", "CL" to "chile", "CO" to "colombia", "HK" to "hongkong")
        val INDICES = linkedMapOf("^GSPC" to ("S&P 500" to "US"), "^NDX" to ("Nasdaq 100" to "US"), "^DJI" to ("Dow Jones" to "US"), "^IBEX" to ("IBEX 35" to "ES"),
            "^STOXX50E" to ("Euro Stoxx 50" to "EU"), "^GDAXI" to ("DAX" to "DE"), "^FCHI" to ("CAC 40" to "FR"), "^FTSE" to ("FTSE 100" to "GB"), "^N225" to ("Nikkei 225" to "JP"),
            "^HSI" to ("Hang Seng" to "HK"), "^VIX" to ("Volatilidad VIX" to "US"), "GC=F" to ("Oro" to ""), "CL=F" to ("Petróleo WTI" to ""), "BZ=F" to ("Petróleo Brent" to ""),
            "EURUSD=X" to ("Euro/dólar" to "EU"), "BTC-USD" to ("Bitcoin" to ""), "ETH-USD" to ("Ether" to ""))
        val SIMBOLOS_FABRICA = listOf("^GSPC", "^NDX", "^IBEX", "^STOXX50E", "^GDAXI", "^FTSE", "^N225", "^VIX", "GC=F", "BZ=F", "EURUSD=X", "BTC-USD")
        val CURVA = listOf(Triple("DGS1MO", "1 mes", 1 / 12.0), Triple("DGS3MO", "3 meses", 0.25), Triple("DGS6MO", "6 meses", 0.5), Triple("DGS1", "1 año", 1.0),
            Triple("DGS2", "2 años", 2.0), Triple("DGS5", "5 años", 5.0), Triple("DGS10", "10 años", 10.0), Triple("DGS30", "30 años", 30.0))
        val TV_NOMBRES = linkedMapOf("name" to "simbolo", "description" to "nombre", "close" to "precio", "change" to "cambio_pct", "volume" to "volumen", "market_cap_basic" to "capitalizacion",
            "price_earnings_ttm" to "per", "earnings_per_share_basic_ttm" to "bpa", "dividend_yield_recent" to "rentabilidad_dividendo_pct", "sector" to "sector", "industry" to "industria",
            "beta_1_year" to "beta", "price_52_week_high" to "max_52s", "price_52_week_low" to "min_52s", "Recommend.All" to "recomendacion_tecnica", "RSI" to "rsi", "Perf.W" to "semana_pct",
            "Perf.1M" to "mes_pct", "Perf.3M" to "trimestre_pct", "Perf.YTD" to "anio_en_curso_pct", "Perf.Y" to "anio_pct", "relative_volume_10d_calc" to "volumen_relativo",
            "return_on_equity" to "roe_pct", "debt_to_equity" to "deuda_sobre_fondos_propios", "price_book_fq" to "precio_valor_contable", "gross_margin" to "margen_bruto_pct",
            "operating_margin" to "margen_operativo_pct", "earnings_release_next_date" to "proximos_resultados", "exchange" to "bolsa", "currency" to "divisa", "Perf.6M" to "semestre_pct",
            "after_tax_margin" to "margen_neto_pct", "current_ratio" to "ratio_corriente", "earnings_per_share_diluted_yoy_growth_ttm" to "crecimiento_bpa_pct")
        val TV_COLUMNAS = TV_NOMBRES.keys.toList()
        val TV_INV = TV_NOMBRES.entries.associate { it.value to it.key }
        val OPS = mapOf("mayor" to "greater", ">" to "greater", "menor" to "less", "<" to "less", "igual" to "equal", "=" to "equal", "==" to "equal", "mayor_igual" to "egreater",
            ">=" to "egreater", "menor_igual" to "eless", "<=" to "eless", "entre" to "in_range", "distinto" to "nequal", "!=" to "nequal", "contiene" to "match")

        private val ISO_FECHA = Regex("\\d{4}-\\d{2}-\\d{2}")
        /** Ultimo y penultimo valor de cada columna de un CSV de series (fecha en la primera columna, en orden de fecha). */
        fun leerSeries(texto: String, fecha: Regex): Pair<HashMap<String, Pair<String, Double>>, HashMap<String, Double>> {
            val lineas = texto.lines().filter { it.isNotBlank() }
            val ultimo = HashMap<String, Pair<String, Double>>(); val previo = HashMap<String, Double>()
            if (lineas.size < 2) return ultimo to previo
            val cab = lineas[0].split(",").map { it.trim().trim('"') }
            for (l in lineas.drop(1).filter { fecha.containsMatchIn(it.substringBefore(',')) }.sortedBy { it.substringBefore(',') }) {
                val c = l.split(","); for (i in 1 until min(c.size, cab.size)) { val x = numero(c[i]) ?: continue; ultimo[cab[i]]?.let { previo[cab[i]] = it.second }; ultimo[cab[i]] = c[0] to x }
            }
            return ultimo to previo
        }
        private val TESORO = mapOf("1 Mo" to "DGS1MO", "3 Mo" to "DGS3MO", "6 Mo" to "DGS6MO", "1 Yr" to "DGS1", "2 Yr" to "DGS2", "5 Yr" to "DGS5", "10 Yr" to "DGS10", "30 Yr" to "DGS30")
        /** CSV del Tesoro (MM/DD/AAAA y columnas «2 Yr») con las fechas y los nombres de serie de FRED. */
        fun tesoroAFred(texto: String): String {
            val lineas = texto.lines().filter { it.isNotBlank() }; if (lineas.isEmpty()) return ""
            val cab = lineas[0].split(",").map { it.trim().trim('"') }
            val cols = cab.indices.filter { it == 0 || cab[it] in TESORO }
            val out = StringBuilder("DATE," + cols.drop(1).joinToString(",") { TESORO.getValue(cab[it]) })
            for (l in lineas.drop(1)) {
                val c = l.split(","); val f = Regex("(\\d{2})/(\\d{2})/(\\d{4})").matchEntire(c[0].trim()) ?: continue
                out.append("\n${f.groupValues[3]}-${f.groupValues[1]}-${f.groupValues[2]}," + cols.drop(1).joinToString(",") { c.getOrElse(it) { "" } })
            }
            return out.toString()
        }

        fun paisDeSimbolo(s0: String): String {
            val s = s0.uppercase(); INDICES[s]?.let { return it.second }
            for ((suf, b) in BOLSAS) if (s.endsWith(suf)) return b[2]
            return if ("=" in s || "-" in s) "" else "US"
        }
        fun leerFiltros(t0: String): JSONArray {
            val out = JSONArray(); val t = t0.replace(Regex("(\\d),(\\d{1,2})(?!\\d)"), "$1.$2")
            for (trozo in t.split(Regex(";|,\\s| y "))) {
                val m = Regex("([A-Za-z_][\\w.]*)\\s*(>=|<=|!=|==|=|>|<)\\s*(-?\\d[\\d.]*\\s?[KMBT]?)(?![\\w])").find(trozo)
                if (m != null) { val v = numero(m.groupValues[3].replace(" ", "")); if (v != null) { out.put(jo("campo" to m.groupValues[1], "op" to m.groupValues[2], "valor" to v)); continue } }
                val m2 = Regex("([A-Za-z_][\\w.]*)\\s*(==|=|!=)\\s*([\\w .&-]+?)\\s*$").find(trozo)
                if (m2 != null) out.put(jo("campo" to m2.groupValues[1], "op" to m2.groupValues[2], "valor" to m2.groupValues[3]))
            }
            return out
        }
        fun lista(v: Any?): List<String> = when (v) { null, JSONObject.NULL -> emptyList(); is JSONArray -> v.textos().map { it.trim().uppercase() }.filter { it.isNotEmpty() }
            else -> v.toString().split(Regex("[,; ]+")).map { it.trim().uppercase() }.filter { it.isNotEmpty() } }
    }

    private val cache = ConcurrentHashMap<String, Pair<Double, Any>>()
    val procedencia = ConcurrentHashMap<String, JSONObject>()
    private val datos = DatosMercado(20.0)

    private val cerrojos = ConcurrentHashMap<String, Any>()
    private val fallos = ConcurrentHashMap<String, Pair<Double, Exception>>()   // clave -> (cuando, error) para no repetir en seguida

    /**
     * Dato de cache si es reciente; si la fuente falla, el ultimo bueno (marcado como antiguo). Una sola peticion a
     * la vez por clave (las demas esperan y usan su resultado) y, si falla sin dato previo, el mismo error durante
     * un rato en vez de volver a pedirlo (la terminal de bolsa, el agente y Mundo piden lo mismo a la vez).
     */
    fun <T : Any> conCache(clave: String, ttl: Double, fn: () -> T): T { synchronized(cerrojos.getOrPut(clave) { Any() }) {
        val ya = ahora(); val prev = cache[clave]
        @Suppress("UNCHECKED_CAST") if (prev != null && ya - prev.first < ttl) return prev.second as T
        fallos[clave]?.let { (t, e) -> if (prev == null && ya - t < min(ttl, 120.0)) throw e }
        val v = try { fn() } catch (e: Exception) {
            fallos[clave] = ya to e
            @Suppress("UNCHECKED_CAST") if (prev != null) { procedencia[clave] = jo("de_cache" to true, "ts" to prev.first, "motivo" to (e.message ?: "").take(120)); return prev.second as T }
            throw e
        }
        fallos.remove(clave)
        cache[clave] = ya to v
        if (cache.size > 600) cache.entries.sortedBy { it.value.first }.take(200).forEach { cache.remove(it.key) }
        procedencia[clave] = jo("de_cache" to false, "ts" to ya)
        return v
    } }
    private fun vacio(v: Any?) = v == null || (v is JSONArray && v.length() == 0) || (v is JSONObject && v.length() == 0) || (v is Collection<*> && v.isEmpty()) || (v is Map<*, *> && v.isEmpty())
    fun cadena(clave: String, ttl: Double, pasos: List<Pair<String, () -> Any?>>): Pair<String, Any> = conCache(clave, ttl) {
        val errores = ArrayList<String>()
        for ((nombre, fn) in pasos) {
            try { val v = fn(); if (!vacio(v)) return@conCache nombre to v!!; errores.add("$nombre: sin datos") }
            catch (e: Exception) { errores.add("$nombre: ${e.javaClass.simpleName}: ${e.message}".take(140)) }
        }
        throw SinDatos(errores.joinToString("; ").ifEmpty { "sin fuentes" })
    }

    private fun get(url: String, params: Map<String, Any?> = emptyMap(), cab: Map<String, String> = emptyMap(), timeout: Int = 12000): Red.Resp {
        try { Red.Freno.comprobar(url) } catch (e: Red.EnPausa) { throw SinDatos(e.message ?: "en pausa") }
        val r = try { Red.pedir(url, params = params, cabeceras = mapOf("User-Agent" to UA, "Accept-Language" to "en-US,en;q=0.9,es;q=0.8") + cab, timeoutMs = timeout) }
            catch (e: java.net.SocketTimeoutException) { Red.Freno.sinRespuesta(url, "sin respuesta"); throw SinDatos("${java.net.URI(url).host} no ha respondido a tiempo") }
        Red.Freno.anotar(url, r)
        if (r.codigo >= 400) throw SinDatos("HTTP ${r.codigo} de ${java.net.URI(url).host}")
        return r
    }
    private fun nasdaq(ruta: String, params: Map<String, Any?> = emptyMap()): Any {
        val j = get("$NASDAQ/$ruta", params, mapOf("Accept" to "application/json, text/plain, */*", "Origin" to "https://www.nasdaq.com", "Referer" to "https://www.nasdaq.com/")).json()
        val d = j.opt("data")
        if (d == null || d == JSONObject.NULL || vacio(d)) {
            val m = j.optJSONObject("status")?.optJSONArray("bCodeMessage")?.optJSONObject(0)?.optString("errorMessage")
            throw SinDatos(m?.ifEmpty { null } ?: "Nasdaq no tiene ese dato")
        }
        return d
    }
    fun tablas(d: Any?, ruta: String = ""): LinkedHashMap<String, JSONArray> {
        val out = LinkedHashMap<String, JSONArray>()
        if (d is JSONObject) {
            val filas = d.optJSONArray("rows")
            if (filas != null && filas.length() > 0 && filas.opt(0) is JSONObject) {
                val cab = d.optJSONObject("headers") ?: JSONObject()
                out[ruta.ifEmpty { "tabla" }] = JSONArray(filas.objetos().map { f -> JSONObject().also { o -> for (k in f.keys()) { val v = f.opt(k); if (v != null && v != JSONObject.NULL && v.toString().isNotEmpty()) o.put(cab.optString(k).ifEmpty { k }, v) } } })
            }
            for (k in d.keys()) if (k != "rows" && k != "headers") out.putAll(tablas(d.opt(k), if (ruta.isNotEmpty()) "$ruta.$k" else k))
        }
        return out
    }
    private fun nasdaqTabla(ruta: String, params: Map<String, Any?> = emptyMap(), prefiero: String = ""): JSONArray {
        val t = tablas(nasdaq(ruta, params)); if (t.isEmpty()) throw SinDatos("sin filas")
        if (prefiero.isNotEmpty()) t.entries.firstOrNull { prefiero.lowercase() in it.key.lowercase() }?.let { return it.value }
        return t.values.maxBy { it.length() }
    }

    private fun cotNasdaq(sym: String): JSONObject {
        if ("." in sym || "=" in sym || "-" in sym || sym.startsWith("^")) throw SinDatos("Nasdaq solo tiene valores de Estados Unidos")
        val d = (try { nasdaq("quote/$sym/info", mapOf("assetclass" to "stocks")) } catch (_: SinDatos) { nasdaq("quote/$sym/info", mapOf("assetclass" to "etf")) }) as JSONObject
        val p = d.optJSONObject("primaryData") ?: JSONObject()
        val precio = numero(p.opt("lastSalePrice")) ?: throw SinDatos("sin precio")
        val est = d.optJSONObject("keyStats") ?: JSONObject()
        return jo("simbolo" to sym, "nombre" to d.optString("companyName").ifEmpty { sym }, "precio" to precio, "divisa" to "USD", "cambio" to (numero(p.opt("netChange")) ?: JSONObject.NULL),
            "cambio_pct" to (numero(p.opt("percentageChange")) ?: JSONObject.NULL), "compra" to (numero(p.optString("bidPrice").split("*")[0]) ?: JSONObject.NULL),
            "venta" to (numero(p.optString("askPrice").split("*")[0]) ?: JSONObject.NULL), "volumen" to (numero(p.opt("volume")) ?: JSONObject.NULL), "bolsa" to d.optString("exchange"),
            "estado_mercado" to d.optString("marketStatus"), "rango_dia" to (est.optJSONObject("dayrange")?.optString("value") ?: ""),
            "rango_52s" to (est.optJSONObject("fiftyTwoWeekHighLow")?.optString("value") ?: ""), "tiempo_real" to p.optBoolean("isRealTime"), "pais" to "US")
    }
    private fun cotBasica(sym: String): JSONObject {
        val q = datos.cotizacion(sym) ?: throw SinDatos("sin cotización")
        val ant = numero(q.opt("cierre_anterior")); val precio = numero(q.opt("precio"))
        var cp = numero(q.opt("cambio_pct")); if (cp == null && ant != null && ant != 0.0 && precio != null) cp = redondeo((precio / ant - 1) * 100, 3)
        return jo("simbolo" to sym, "nombre" to q.optString("nombre").ifEmpty { INDICES[sym]?.first ?: sym }, "precio" to (precio ?: JSONObject.NULL), "divisa" to q.optString("divisa"),
            "cambio_pct" to (cp ?: JSONObject.NULL), "volumen" to (numero(q.opt("volumen")) ?: JSONObject.NULL), "pais" to paisDeSimbolo(sym), "fuente_precio" to q.optString("fuente"))
    }
    fun cotizacion(s: String): JSONObject {
        val sym = s.trim().uppercase()
        val (f, v) = cadena("cot:$sym", 20.0, listOf("Nasdaq" to { cotNasdaq(sym) }, "Yahoo, Stooq u otra" to { cotBasica(sym) }))
        val o = JSONObject((v as JSONObject).toString())
        return o.put("fuente", if (f == "Nasdaq") f else o.optString("fuente_precio").ifEmpty { f })
    }
    fun resumenValor(s: String): JSONObject {
        val sym = s.trim().uppercase()
        val d = conCache("res:$sym", 3600.0) { nasdaq("quote/$sym/summary", mapOf("assetclass" to "stocks")) as JSONObject }
        val sd = d.optJSONObject("summaryData") ?: JSONObject(); val out = JSONObject()
        for (k in sd.keys()) { val v = sd.optJSONObject(k) ?: continue; val val0 = v.opt("value"); if (val0 != null && val0 != JSONObject.NULL && val0.toString() !in setOf("", "N/A")) out.put(v.optString("label").ifEmpty { k }, val0) }
        return out
    }
    private fun tv(mercado: String, cuerpo0: JSONObject): List<JSONObject> {
        val cols = (cuerpo0.optJSONArray("columns")?.textos() ?: TV_COLUMNAS).toMutableList()
        repeat(8) {
            val cuerpo = JSONObject(cuerpo0.toString()).put("columns", JSONArray(cols))
            val r = Red.pedir("$TV_SCAN/$mercado/scan", "POST", cabeceras = mapOf("User-Agent" to UA, "Origin" to "https://www.tradingview.com", "Referer" to "https://www.tradingview.com/"),
                cuerpo = cuerpo.toString().toByteArray(), tipo = "application/json", timeoutMs = 15000)
            if (r.codigo == 400) { val m = Regex("[Uu]nknown field \"?([\\w.|]+)\"?").find(r.texto); if (m != null && m.groupValues[1] in cols && cols.size > 2) { cols.remove(m.groupValues[1]); return@repeat } }
            if (r.codigo >= 400) throw SinDatos("TradingView HTTP ${r.codigo}: ${r.texto.take(120)}")
            return (r.json().optJSONArray("data") ?: JSONArray()).objetos().map { x ->
                val f = jo("_tv" to x.optString("s")); val d = x.optJSONArray("d") ?: JSONArray()
                for (i in cols.indices) { val v = d.opt(i); f.put(TV_NOMBRES[cols[i]] ?: cols[i], if (v is Double) redondeo(v, 4) else v ?: JSONObject.NULL) }
                f
            }
        }
        throw SinDatos("TradingView rechaza las columnas")
    }
    fun fundamentales(s: String): JSONObject {
        val sym = s.trim().uppercase()
        return conCache("fun:$sym", 900.0) {
            val suf = BOLSAS.keys.firstOrNull { sym.endsWith(it) }
            val filas = if (suf != null) tv("global", jo("symbols" to jo("tickers" to JSONArray(listOf("${BOLSAS[suf]!![0]}:${sym.dropLast(suf.length)}")))))
                else tv("america", jo("filter" to JSONArray(listOf(jo("left" to "name", "operation" to "equal", "right" to sym))), "options" to jo("lang" to "es"), "range" to JSONArray(listOf(0, 3))))
            if (filas.isEmpty()) throw SinDatos("TradingView no conoce el valor")
            val f = JSONObject(); val a = filas[0]; for (k in a.keys()) if (k != "_tv" && !a.isNull(k)) f.put(k, a.get(k))
            numero(f.opt("proximos_resultados"))?.let { f.put("proximos_resultados", java.time.Instant.ofEpochSecond(it.toLong()).toString().take(10)) }
            f
        }
    }
    fun cribar(mercado0: String = "america", filtros: JSONArray? = null, orden: String = "capitalizacion", desc: Boolean = true, limite: Int = 40, columnas: List<String>? = null): List<JSONObject> {
        val mercado = if (mercado0.isEmpty()) "america" else MERCADOS_TV[mercado0.uppercase()] ?: mercado0.lowercase()
        val filtro = JSONArray().put(jo("left" to "type", "operation" to "equal", "right" to "stock"))
        for (f in filtros?.objetos() ?: emptyList()) {
            val campo = TV_INV[f.optString("campo")] ?: f.optString("campo"); val op = OPS[f.optString("op").lowercase()]
            if (campo.isEmpty() || op == null) throw IllegalArgumentException("filtro no válido: $f")
            filtro.put(jo("left" to campo, "operation" to op, "right" to f.opt("valor")))
        }
        val cols = columnas?.map { TV_INV[it] ?: it } ?: TV_COLUMNAS
        val cuerpo = jo("filter" to filtro, "options" to jo("lang" to "es"), "columns" to JSONArray(cols),
            "sort" to jo("sortBy" to (TV_INV[orden] ?: orden), "sortOrder" to if (desc) "desc" else "asc"), "range" to JSONArray(listOf(0, limite.coerceIn(1, 500))))
        return conCache("criba:$mercado:$filtro:$orden:$desc:$limite:$cols", 120.0) { tv(mercado, cuerpo).map { f -> JSONObject(f.toString()).apply { remove("_tv") } } }
    }
    fun sectores(mercado: String = "america", k: Int = 600): List<JSONObject> {
        data class G(var cap: Double = 0.0, var suma: Double = 0.0, var n: Int = 0, var mejor: Pair<String, Double>? = null, var peor: Pair<String, Double>? = null)
        val grupos = linkedMapOf<String, G>()
        for (f in cribar(mercado, limite = k, columnas = listOf("simbolo", "sector", "capitalizacion", "cambio_pct"))) {
            val cap = numero(f.opt("capitalizacion")); val c = numero(f.opt("cambio_pct")); val sec = f.optString("sector")
            if (cap == null || cap == 0.0 || c == null || sec.isEmpty()) continue
            val g = grupos.getOrPut(sec) { G() }; g.cap += cap; g.suma += cap * c; g.n++
            val s = f.optString("simbolo"); if (g.mejor == null || c > g.mejor!!.second) g.mejor = s to c; if (g.peor == null || c < g.peor!!.second) g.peor = s to c
        }
        return grupos.filter { it.value.cap > 0 }.map { (s, g) -> jo("sector" to s, "valores" to g.n, "capitalizacion" to Math.round(g.cap), "cambio_pct" to redondeo(g.suma / g.cap, 3),
            "mejor" to "${g.mejor!!.first} (${fs(g.mejor!!.second)} %)", "peor" to "${g.peor!!.first} (${fs(g.peor!!.second)} %)") }.sortedBy { -it.getDouble("cambio_pct") }
    }
    fun buscar(texto: String): JSONArray {
        val (_, v) = cadena("buscar:${texto.lowercase()}", 3600.0, listOf(
            "TradingView" to { JSONArray(get("https://symbol-search.tradingview.com/symbol_search/v3/", mapOf("text" to texto, "hl" to "0", "lang" to "es", "domain" to "production"),
                mapOf("Origin" to "https://www.tradingview.com", "Referer" to "https://www.tradingview.com/")).json().optJSONArray("symbols")?.objetos()?.take(12)?.map { x ->
                jo("simbolo" to x.opt("symbol"), "nombre" to x.opt("description"), "tipo" to x.opt("type"), "bolsa" to x.opt("exchange"), "divisa" to x.opt("currency_code"), "pais" to x.opt("country")) } ?: emptyList<JSONObject>()) },
            "Yahoo" to { JSONArray(get("https://query2.finance.yahoo.com/v1/finance/search", mapOf("q" to texto, "quotesCount" to "10", "newsCount" to "0")).json().optJSONArray("quotes")?.objetos()?.map { x ->
                jo("simbolo" to x.opt("symbol"), "nombre" to (x.opt("shortname") ?: x.opt("longname")), "tipo" to x.opt("typeDisp"), "bolsa" to x.opt("exchDisp")) } ?: emptyList<JSONObject>()) }))
        return v as JSONArray
    }
    fun velas(s: String, rango: String = "6mo"): List<JSONObject> {
        val sym = s.trim().uppercase(); val r = if (rango in setOf("1d", "5d", "1mo", "6mo", "1y", "5y")) rango else "6mo"
        var pts = datos.serie(sym, r)
        if (pts.isEmpty()) pts = try { n.mesa.bolsa.serie(sym, r).getJSONArray("puntos").objetos() } catch (_: Exception) { emptyList() }
        if (pts.isEmpty()) throw SinDatos("sin histórico")
        return pts
    }
    private fun diasHasta(t: String): Double? {
        for (f in listOf("MMMM d, yyyy", "MMM d, yyyy", "yyyy-MM-dd", "MMMM d yyyy")) try {
            val d = LocalDate.parse(t.trim(), DateTimeFormatter.ofPattern(f, Locale.ENGLISH)); return (d.toEpochDay() - LocalDate.now().toEpochDay()).toDouble()
        } catch (_: Exception) {}
        return null
    }
    fun opciones(s: String, venc: String = "", alrededor: Int = 8): JSONObject {
        val sym = s.trim().uppercase()
        val d = conCache("opc:$sym", 300.0) { nasdaq("quote/$sym/option-chain", mapOf("assetclass" to "stocks", "limit" to "400", "fromdate" to "all", "todate" to "undefined",
            "excode" to "oprac", "callput" to "callput", "money" to "all", "type" to "all")) as JSONObject }
        var sub = Regex("\\$?([\\d,]+\\.\\d+)").find(d.optString("lastTrade"))?.let { numero(it.groupValues[1]) }
        if (sub == null) sub = try { cotizacion(sym).getDouble("precio") } catch (_: Exception) { null }
        val grupos = linkedMapOf<String, MutableList<JSONObject>>(); var actual = ""
        for (f in d.optJSONObject("table")?.optJSONArray("rows")?.objetos() ?: emptyList()) {
            if (f.optString("expirygroup").isNotEmpty()) { actual = f.getString("expirygroup"); continue }
            val k = numero(f.opt("strike")) ?: continue
            fun lado(p: String) = jo("ultimo" to (numero(f.opt("${p}_Last")) ?: JSONObject.NULL), "compra" to (numero(f.opt("${p}_Bid")) ?: JSONObject.NULL), "venta" to (numero(f.opt("${p}_Ask")) ?: JSONObject.NULL),
                "volumen" to (numero(f.opt("${p}_Volume")) ?: JSONObject.NULL), "interes_abierto" to (numero(f.opt("${p}_Openinterest")) ?: JSONObject.NULL))
            grupos.getOrPut(actual) { ArrayList() }.add(jo("strike" to k, "call" to lado("c"), "put" to lado("p")))
        }
        if (grupos.isEmpty()) throw SinDatos("sin cadena de opciones")
        val vencs = grupos.keys.toList(); val elegido = vencs.firstOrNull { venc.isNotEmpty() && venc.lowercase() in it.lowercase() } ?: vencs[0]
        var filas = grupos[elegido]!!.sortedBy { it.getDouble("strike") }
        if (sub != null && alrededor > 0) { val c = filas.indices.minBy { abs(filas[it].getDouble("strike") - sub) }; filas = filas.subList(max(0, c - alrededor), min(filas.size, c + alrededor + 1)) }
        val dias = diasHasta(elegido)
        if (sub != null && dias != null) {
            val t = max(dias, 0.5) / 365
            for (f in filas) { for (tipo in listOf("call", "put")) { val o = f.getJSONObject(tipo)
                val c = numero(o.opt("compra")); val v = numero(o.opt("venta")); val pr = if (c != null && v != null && c > 0 && v > 0) (c + v) / 2 else numero(o.opt("ultimo")) ?: continue
                if (pr <= 0) continue
                val vi = Analisis.volImplicita(pr, sub, f.getDouble("strike"), t, 0.04, tipo) ?: continue
                val g = Analisis.blackScholes(sub, f.getDouble("strike"), t, 0.04, vi, tipo)
                o.put("vi_pct", redondeo(vi * 100, 2)).put("delta", g.get("delta")).put("gamma", g.get("gamma")).put("theta", g.get("theta")).put("vega", g.get("vega")) }
                f.put("en_dinero", if (f.getDouble("strike") < sub) "call" else "put") }
        }
        return jo("simbolo" to sym, "subyacente" to (sub ?: JSONObject.NULL), "vencimiento" to elegido, "dias" to (dias ?: JSONObject.NULL), "vencimientos" to JSONArray(vencs.take(12)),
            "filas" to JSONArray(filas), "fuente" to "Nasdaq")
    }
    fun noticias(sym: String = "", limite: Int = 20, idioma: String = "es"): List<JSONObject> {
        val rss = NoticiasBolsa(File(n.plataforma.datos, "bolsa"))
        fun leer(url: String, medio: String) = rss.leerRss(get(url).texto).map { x -> jo("titulo" to x.getString("titulo").take(240), "url" to x.optString("enlace"), "ts" to x.getDouble("ts"),
            "medio" to x.optString("fuente").ifEmpty { medio }, "resumen" to "") }
        val (_, v) = cadena("not:$sym:$idioma", 300.0, listOf(
            "Yahoo Finance" to { if (sym.isEmpty()) throw SinDatos("Yahoo necesita un símbolo"); leer("https://feeds.finance.yahoo.com/rss/2.0/headline?" + Red.consulta(mapOf("s" to sym, "region" to "US", "lang" to "en-US")), "Yahoo Finance") },
            "Google Noticias" to { val q = if (sym.isNotEmpty()) "$sym acciones" else if (idioma == "es") "bolsa mercados" else "stock market"
                leer("https://news.google.com/rss/search?" + Red.consulta(mapOf("q" to q, "hl" to idioma, "gl" to if (idioma == "es") "ES" else "US", "ceid" to if (idioma == "es") "ES:es" else "US:en")), "Google Noticias") }))
        @Suppress("UNCHECKED_CAST") val l = v as List<JSONObject>
        val vistos = HashSet<String>(); val out = ArrayList<JSONObject>()
        for (x in l.sortedByDescending { it.optDouble("ts", 0.0) }) {
            val clave = x.getString("titulo").lowercase().replace(Regex("\\W+"), "").take(60)
            if (clave.isNotEmpty() && vistos.add(clave)) out.add(JSONObject(x.toString()).put("fecha", if (x.optDouble("ts", 0.0) > 0) java.time.Instant.ofEpochSecond(x.getDouble("ts").toLong()).toString().take(16).replace("T", " ") else ""))
        }
        return out.take(limite)
    }
    fun cripto(limite: Int = 40): JSONObject {
        val (f, v) = cadena("cripto:$limite", 120.0, listOf(
            "CoinGecko" to {
                val m = JSONArray(get("https://api.coingecko.com/api/v3/coins/markets", mapOf("vs_currency" to "usd", "order" to "market_cap_desc", "per_page" to "$limite", "page" to "1",
                    "sparkline" to "false", "price_change_percentage" to "24h,7d")).texto)
                val mon = JSONArray(m.objetos().map { x -> jo("simbolo" to x.optString("symbol").uppercase(), "nombre" to x.opt("name"), "precio_usd" to x.opt("current_price"),
                    "cambio_24h_pct" to x.opt("price_change_percentage_24h"), "cambio_7d_pct" to x.opt("price_change_percentage_7d_in_currency"), "capitalizacion" to x.opt("market_cap"), "volumen_24h" to x.opt("total_volume")) })
                val dom = try { val g = get("https://api.coingecko.com/api/v3/global").json().optJSONObject("data") ?: JSONObject(); val p = g.optJSONObject("market_cap_percentage") ?: JSONObject()
                    jo("btc_pct" to redondeo(p.optDouble("btc", 0.0), 2), "eth_pct" to redondeo(p.optDouble("eth", 0.0), 2), "capitalizacion_total_usd" to g.optJSONObject("total_market_cap")?.opt("usd")) } catch (_: Exception) { JSONObject() }
                jo("monedas" to mon, "dominancia" to dom) },
            "Binance" to {
                val t = JSONArray(get("https://api.binance.com/api/v3/ticker/24hr").texto).objetos().filter { it.optString("symbol").endsWith("USDT") && (numero(it.opt("quoteVolume")) ?: 0.0) > 0 }
                    .sortedBy { -(numero(it.opt("quoteVolume")) ?: 0.0) }.take(limite)
                jo("monedas" to JSONArray(t.map { x -> val s = x.getString("symbol").dropLast(4); jo("simbolo" to s, "nombre" to s, "precio_usd" to numero(x.opt("lastPrice")),
                    "cambio_24h_pct" to numero(x.opt("priceChangePercent")), "volumen_24h" to numero(x.opt("quoteVolume"))) }), "dominancia" to JSONObject()) }))
        return JSONObject((v as JSONObject).toString()).put("fuente", f)
    }
    /**
     * Curva de tipos del Tesoro de EE. UU. y VIX: FRED (sin clave) y, si FRED no responde (le pasa a menudo desde
     * redes moviles), el CSV diario del propio Tesoro con el VIX de la cadena de cotizaciones.
     */
    fun macro(): JSONObject = conCache("macro", 3600.0) {
        val (ultimo, previo, fuente) = try { fred() } catch (e: Exception) {
            try { tesoro() } catch (e2: Exception) { throw SinDatos("FRED: ${e.message}; Tesoro: ${e2.message}") }
        }
        if (fuente != "FRED" && "VIXCLS" !in ultimo) try {
            val q = cotizacion("^VIX"); numero(q.opt("precio"))?.let { ultimo["VIXCLS"] = LocalDate.now().toString() to it }
        } catch (_: Exception) {}
        val curva = CURVA.filter { it.first in ultimo }.map { (sid, nom, an) -> jo("plazo" to nom, "anios" to an, "tipo_pct" to ultimo[sid]!!.second, "fecha" to ultimo[sid]!!.first,
            "cambio" to (previo[sid]?.let { redondeo(ultimo[sid]!!.second - it, 3) } ?: JSONObject.NULL)) }
        val d2 = curva.firstOrNull { it.getDouble("anios") == 2.0 }?.getDouble("tipo_pct"); val d10 = curva.firstOrNull { it.getDouble("anios") == 10.0 }?.getDouble("tipo_pct")
        jo("curva" to JSONArray(curva), "diferencial_10a_2a" to (if (d2 != null && d10 != null) redondeo(d10 - d2, 3) else JSONObject.NULL),
            "curva_invertida" to (d2 != null && d10 != null && d10 < d2), "vix" to (ultimo["VIXCLS"]?.second ?: JSONObject.NULL), "fuente" to fuente)
    }
    private fun fred(): Triple<HashMap<String, Pair<String, Double>>, HashMap<String, Double>, String> {
        val ids = CURVA.map { it.first } + "VIXCLS"
        val texto = get("https://fred.stlouisfed.org/graph/fredgraph.csv", mapOf("id" to ids.joinToString(","), "cosd" to LocalDate.now().minusDays(45).toString()), timeout = 25000).texto
        val (u, p) = leerSeries(texto, ISO_FECHA); if (u.isEmpty()) throw SinDatos("FRED sin datos")
        return Triple(u, p, "FRED")
    }
    private fun tesoro(): Triple<HashMap<String, Pair<String, Double>>, HashMap<String, Double>, String> {
        val hoy = LocalDate.now(); var texto = ""
        for (anio in listOf(hoy.year, hoy.year - 1)) {
            val t = get("https://home.treasury.gov/resource-center/data-chart-center/interest-rates/daily-treasury-rates.csv/$anio/all",
                mapOf("type" to "daily_treasury_yield_curve", "field_tdr_date_value" to "$anio", "page" to "", "_format" to "csv"), timeout = 20000).texto
            texto = if (texto.isEmpty()) t else texto + "\n" + t.lines().drop(1).joinToString("\n")
            if (texto.lines().count { it.isNotBlank() } >= 3) break
        }
        val (u, p) = leerSeries(tesoroAFred(texto), ISO_FECHA); if (u.isEmpty()) throw SinDatos("el Tesoro no ha dado datos")
        return Triple(u, p, "Tesoro de EE. UU.")
    }
    private fun fechaIso(s: String): Double = try { java.time.OffsetDateTime.parse(s).toEpochSecond().toDouble() } catch (_: Exception) { 0.0 }
    fun calendario(pais: String = "", importancia: String = ""): List<JSONObject> {
        var filas = conCache("calendario", 1800.0) {
            JSONArray(get("https://nfs.faireconomy.media/ff_calendar_thisweek.json").texto).objetos().map { e -> val ts = fechaIso(e.optString("date")); val mon = e.optString("country").uppercase()
                jo("ts" to ts, "fecha" to (if (ts > 0) java.time.Instant.ofEpochSecond(ts.toLong()).toString().take(16).replace("T", " ") + " UTC" else ""), "pais" to (Paises.MONEDAS[mon] ?: ""),
                    "moneda" to mon, "dato" to e.optString("title"), "importancia" to (mapOf("high" to "alta", "medium" to "media", "low" to "baja", "holiday" to "festivo")[e.optString("impact").lowercase()] ?: e.optString("impact").lowercase()),
                    "prevision" to e.optString("forecast"), "anterior" to e.optString("previous"), "real" to e.optString("actual")) }.sortedBy { it.getDouble("ts") }
        }
        if (pais.isNotEmpty()) { val c = Paises.codigo(pais); filas = filas.filter { it.getString("pais") == c } }
        if (importancia.isNotEmpty()) filas = filas.filter { it.getString("importancia") == importancia.lowercase() }
        return filas
    }
    fun resultadosDia(fecha: String = ""): JSONArray { val f = fecha.ifEmpty { LocalDate.now().toString() }; return conCache("resdia:$f", 3600.0) { nasdaqTabla("calendar/earnings", mapOf("date" to f)) } }
    fun historialBpa(s: String) = conCache("bpa:$s", 21600.0) { nasdaqTabla("company/${s.uppercase()}/earnings-surprise", prefiero = "earningsSurprise") }
    fun dividendos(s: String) = conCache("div:$s", 21600.0) { nasdaqTabla("quote/${s.uppercase()}/dividends", mapOf("assetclass" to "stocks"), "dividends") }
    fun internos(s: String) = conCache("int:$s", 21600.0) { nasdaqTabla("company/${s.uppercase()}/insider-trades", mapOf("limit" to "20", "type" to "ALL", "sortColumn" to "lastDate", "sortOrder" to "DESC"), "transactionTable") }
    fun instituciones(s: String) = conCache("ins:$s", 21600.0) { nasdaqTabla("company/${s.uppercase()}/institutional-holdings", mapOf("limit" to "20", "type" to "TOTAL", "sortColumn" to "marketValue", "sortOrder" to "DESC"), "holdingsTransactions") }
    fun cortos(s: String) = conCache("cor:$s", 21600.0) { nasdaqTabla("quote/${s.uppercase()}/short-interest", mapOf("assetClass" to "stocks"), "shortInterest") }
    fun estimaciones(s: String): JSONObject = conCache("est:$s", 21600.0) {
        val out = JSONObject()
        try { val c = (nasdaq("analyst/${s.uppercase()}/targetprice") as JSONObject).optJSONObject("consensusOverview") ?: JSONObject()
            out.put("consenso", JSONObject().also { o -> for (k in c.keys()) { val v = c.opt(k); if (v != null && v != JSONObject.NULL && v.toString().isNotEmpty()) o.put(k, v) } }) } catch (e: Exception) { out.put("consenso_error", (e.message ?: "").take(100)) }
        try { out.put("previsiones", JSONObject(tablas(nasdaq("analyst/${s.uppercase()}/earnings-forecast")) as Map<*, *>)) } catch (e: Exception) { out.put("previsiones_error", (e.message ?: "").take(100)) }
        if ((out.optJSONObject("consenso")?.length() ?: 0) == 0 && (out.optJSONObject("previsiones")?.length() ?: 0) == 0) throw SinDatos("sin estimaciones")
        out
    }
    fun financieros(s: String, trim: Boolean = false) = conCache("fin:$s:$trim", 43200.0) { tablas(nasdaq("company/${s.uppercase()}/financials", mapOf("frequency" to if (trim) "2" else "1"))) }
    fun salidasBolsa(mes: String = ""): LinkedHashMap<String, JSONArray> { val m = mes.ifEmpty { LocalDate.now().toString().take(7) }; return conCache("ipo:$m", 21600.0) { tablas(nasdaq("ipo/calendar", mapOf("date" to m))) } }
    fun movimientos() = conCache("mov", 300.0) { tablas(nasdaq("marketmovers", mapOf("assetclass" to "stocks"))) }

    // ------------------------------------------------------------------ recetas
    val RECETAS = linkedMapOf(
        "buscar" to ("Encontrar el símbolo de una empresa, fondo o cripto por su nombre" to listOf("texto")),
        "cotizacion" to ("Precio, cambio del día, horquilla y volumen de uno o varios símbolos" to listOf("simbolos")),
        "velas" to ("Histórico de precios de un símbolo (rango: 1d, 5d, 1mo, 6mo, 1y, 5y)" to listOf("simbolo", "rango")),
        "indicadores" to ("Medias, RSI, MACD, bandas de Bollinger y ATR de un símbolo" to listOf("simbolo", "rango")),
        "metricas" to ("Valoración y calidad: capitalización, PER, BPA, dividendo, beta, márgenes, ROE" to listOf("simbolos")),
        "perfil" to ("Ficha del valor: sector, industria, objetivo a un año, dividendo" to listOf("simbolo")),
        "noticias" to ("Titulares recientes de un símbolo o del mercado" to listOf("simbolo")),
        "opciones" to ("Cadena de opciones con volatilidad implícita y griegas" to listOf("simbolo", "vencimiento")),
        "resultados" to ("Empresas que publican resultados en una fecha (AAAA-MM-DD; por defecto hoy)" to listOf("fecha")),
        "historial_bpa" to ("Beneficio por acción publicado frente al esperado y la sorpresa" to listOf("simbolo")),
        "estimaciones" to ("Consenso de analistas: precio objetivo y previsiones de beneficio" to listOf("simbolo")),
        "financieros" to ("Cuenta de resultados, balance y flujos de caja" to listOf("simbolo", "trimestral")),
        "dividendos" to ("Historial de dividendos" to listOf("simbolo")),
        "internos" to ("Compras y ventas de directivos y consejeros" to listOf("simbolo")),
        "instituciones" to ("Mayores accionistas institucionales" to listOf("simbolo")),
        "cortos" to ("Posiciones cortas publicadas" to listOf("simbolo")),
        "criba" to ("Buscar valores por condiciones (mercado y filtros de campo, operador y valor)" to listOf("mercado", "filtros", "orden", "limite")),
        "sectores" to ("Cómo va cada sector de un mercado hoy" to listOf("mercado")),
        "movimientos" to ("Valores que más suben, bajan y se negocian en Estados Unidos" to emptyList()),
        "cripto" to ("Principales criptomonedas y dominancia" to listOf("limite")),
        "macro" to ("Curva de tipos del Tesoro de Estados Unidos, diferencial 10-2 y VIX" to emptyList()),
        "calendario" to ("Calendario económico de la semana (país e importancia opcionales)" to listOf("pais", "importancia")),
        "salidas_bolsa" to ("Salidas a bolsa de un mes (AAAA-MM)" to listOf("mes")))

    fun marco(receta: String, titulo: String, filas0: Any, fuente: String = "", extra: JSONObject? = null): JSONObject {
        val filas = when (filas0) { is JSONObject -> JSONArray().put(filas0); is JSONArray -> filas0; is List<*> -> JSONArray(filas0); else -> JSONArray() }
        val cols = LinkedHashSet<String>(); for (f in filas.objetos().take(50)) cols.addAll(f.keys().asSequence())
        val o = jo("receta" to receta, "titulo" to titulo, "columnas" to JSONArray(cols.toList()), "filas" to filas, "fuente" to fuente,
            "recibido" to java.time.Instant.now().toString().take(19).replace("T", " ") + " UTC")
        extra?.let { for (k in it.keys()) o.put(k, it.get(k)) }
        return o
    }
    private fun cortar(a: JSONArray, k: Int) = JSONArray(a.objetos().take(k))

    fun receta(nombre0: String, p: JSONObject): JSONObject {
        val nombre = nombre0.trim().lowercase()
        val syms = lista(p.opt("simbolos") ?: p.opt("simbolo")); val sym = syms.firstOrNull() ?: ""
        val lim = p.optInt("limite", 0)
        if (nombre in setOf("velas", "indicadores", "perfil", "opciones", "historial_bpa", "estimaciones", "financieros", "dividendos", "internos", "instituciones", "cortos", "cotizacion", "metricas") && sym.isEmpty())
            throw IllegalArgumentException("la receta «$nombre» necesita un símbolo (búscalo con la receta «buscar»)")
        return when (nombre) {
            "buscar" -> marco(nombre, "Símbolos para «${p.optString("texto")}»", buscar(p.optString("texto").ifEmpty { sym }))
            "cotizacion" -> marco(nombre, "Cotización de " + syms.take(15).joinToString(", "), syms.take(15).map { s -> try { cotizacion(s) } catch (e: Exception) { jo("simbolo" to s, "sin_dato" to (e.message ?: "").take(120)) } })
            "velas" -> marco(nombre, "Precios de $sym", velas(sym, p.optString("rango", "6mo").ifEmpty { "6mo" }).takeLast(if (lim > 0) lim else 260), extra = jo("simbolo" to sym))
            "indicadores" -> marco(nombre, "Indicadores técnicos de $sym", Analisis.indicadores(velas(sym, p.optString("rango", "1y").ifEmpty { "1y" })), extra = jo("simbolo" to sym))
            "metricas" -> marco(nombre, "Métricas de " + syms.take(10).joinToString(", "), syms.take(10).map { s -> try { fundamentales(s) } catch (e: Exception) { jo("simbolo" to s, "sin_dato" to (e.message ?: "").take(120)) } }, "TradingView")
            "perfil" -> marco(nombre, "Ficha de $sym", resumenValor(sym).put("simbolo", sym), "Nasdaq")
            "noticias" -> marco(nombre, if (sym.isNotEmpty()) "Noticias de $sym" else "Noticias del mercado", noticias(sym, if (lim > 0) lim else 15))
            "opciones" -> { val c = opciones(sym, p.optString("vencimiento"), p.optInt("alrededor", 6))
                val filas = c.getJSONArray("filas").objetos().map { f -> val o = jo("strike" to f.get("strike"))
                    for (t in listOf("call", "put")) { val x = f.getJSONObject(t); for (k in x.keys()) if (!x.isNull(k)) o.put("${t}_$k", x.get(k)) }; o }
                marco(nombre, "Opciones de $sym · ${c.getString("vencimiento")}", filas, "Nasdaq", jo("subyacente" to c.get("subyacente"), "vencimientos" to c.get("vencimientos"), "dias" to c.get("dias"))) }
            "resultados" -> marco(nombre, "Resultados del " + p.optString("fecha").ifEmpty { "día" }, cortar(resultadosDia(p.optString("fecha")), if (lim > 0) lim else 60), "Nasdaq")
            "estimaciones" -> { val e = estimaciones(sym); val c = e.optJSONObject("consenso") ?: JSONObject()
                marco(nombre, "Estimaciones de $sym", c.keys().asSequence().map { jo("dato" to it, "valor" to c.get(it)) }.toList(), "Nasdaq", jo("previsiones" to (e.optJSONObject("previsiones") ?: JSONObject()))) }
            "financieros" -> { val t = financieros(sym, p.optBoolean("trimestral")); marco(nombre, "Estados financieros de $sym", t.values.firstOrNull() ?: JSONArray(), "Nasdaq", jo("tablas" to JSONObject(t as Map<*, *>))) }
            "historial_bpa" -> marco(nombre, "Sorpresas de beneficios de $sym", cortar(historialBpa(sym), if (lim > 0) lim else 20), "Nasdaq")
            "dividendos" -> marco(nombre, "Dividendos de $sym", cortar(dividendos(sym), if (lim > 0) lim else 20), "Nasdaq")
            "internos" -> marco(nombre, "Operaciones de directivos de $sym", cortar(internos(sym), if (lim > 0) lim else 20), "Nasdaq")
            "instituciones" -> marco(nombre, "Accionistas institucionales de $sym", cortar(instituciones(sym), if (lim > 0) lim else 20), "Nasdaq")
            "cortos" -> marco(nombre, "Posiciones cortas de $sym", cortar(cortos(sym), if (lim > 0) lim else 20), "Nasdaq")
            "criba" -> { val f = p.opt("filtros"); val filtros = when (f) { is JSONArray -> f; null, JSONObject.NULL -> JSONArray(); else -> f.toString().trim().let { if (it.startsWith("[")) JSONArray(it) else leerFiltros(it) } }
                marco(nombre, "Criba de valores", cribar(p.optString("mercado", "america").ifEmpty { "america" }, filtros, p.optString("orden", "capitalizacion").ifEmpty { "capitalizacion" },
                    p.optString("ascendente").lowercase() !in setOf("1", "true", "si", "sí"), if (lim > 0) lim else 25), "TradingView") }
            "sectores" -> marco(nombre, "Sectores", sectores(p.optString("mercado", "america").ifEmpty { "america" }), "TradingView")
            "movimientos" -> { val t = movimientos(); marco(nombre, "Movimientos del día", t.values.firstOrNull() ?: JSONArray(), "Nasdaq", jo("tablas" to JSONObject(t as Map<*, *>))) }
            "cripto" -> { val c = cripto(if (lim > 0) lim else 30); marco(nombre, "Criptomonedas", c.getJSONArray("monedas"), c.getString("fuente"), jo("dominancia" to c.get("dominancia"))) }
            "macro" -> { val d = macro(); marco(nombre, "Curva de tipos de Estados Unidos", d.getJSONArray("curva"), "FRED", jo("diferencial_10a_2a" to d.get("diferencial_10a_2a"), "curva_invertida" to d.get("curva_invertida"), "vix" to d.get("vix"))) }
            "calendario" -> marco(nombre, "Calendario económico", calendario(p.optString("pais"), p.optString("importancia")).take(80), "Forex Factory")
            "salidas_bolsa" -> { val t = salidasBolsa(p.optString("mes")); marco(nombre, "Salidas a bolsa", t.values.firstOrNull() ?: JSONArray(), "Nasdaq", jo("tablas" to JSONObject(t as Map<*, *>))) }
            else -> throw IllegalArgumentException("receta desconocida: $nombre. Disponibles: ${RECETAS.keys.joinToString()}")
        }
    }

    // ------------------------------------------------------------------ verificar cifras
    private val NUMERO = Regex("(?<![\\w.,])[-+]?\\d{1,3}(?:[.,]\\d{3})+(?:[.,]\\d+)?|(?<![\\w.,])[-+]?\\d+(?:[.,]\\d+)?")
    private fun aNumero(s0: String): Double? {
        var s = s0.trim().trimStart('+')
        s = if (Regex("-?\\d{1,3}(\\.\\d{3})+(,\\d+)?").matches(s)) s.replace(".", "").replace(",", ".") else if (Regex("-?\\d{1,3}(,\\d{3})+(\\.\\d+)?").matches(s)) s.replace(",", "") else s.replace(",", ".")
        return s.toDoubleOrNull()
    }
    private fun valores(o: Any?, out: MutableList<Double>) {
        when (o) { is Boolean -> {}; is Number -> out.add(o.toDouble()); is String -> NUMERO.findAll(o).forEach { m -> aNumero(m.value)?.let { out.add(it) } }
            is JSONObject -> o.keys().forEach { valores(o.opt(it), out) }; is JSONArray -> for (i in 0 until o.length()) valores(o.opt(i), out); is List<*> -> o.forEach { valores(it, out) } }
    }
    fun verificarCifras(texto: String, datos: Any?, tol: Double = 0.006): JSONObject {
        val base = ArrayList<Double>(); valores(datos, base)
        val conj = base.flatMap { x -> listOf(x, x * 100, x / 100, x / 1e3, x / 1e6, x / 1e9, x / 1e12) }.toSortedSet().toList()
        val sin = ArrayList<String>(); var total = 0
        for (m in NUMERO.findAll(texto)) {
            val x = aNumero(m.value) ?: continue
            if (x == floor(x) && (abs(x) in 0.0..12.0 || x in 1900.0..2100.0)) continue
            total++
            val dec = if (Regex("[.,]\\d{1,2}$").containsMatchIn(m.value)) m.value.split(Regex("[.,]")).last().length else 0
            val margen = max(abs(x) * tol, 0.5 * 10.0.pow(-dec))
            val ok = listOf(x, -x).any { c -> var lo = 0; var hi = conj.size; while (lo < hi) { val mid = (lo + hi) / 2; if (conj[mid] < c - margen) lo = mid + 1 else hi = mid }; lo < conj.size && conj[lo] <= c + margen }
            if (!ok) sin.add(m.value)
        }
        return jo("cifras" to total, "respaldadas" to total - sin.size, "sin_respaldo" to JSONArray(sin.take(20)))
    }
}

/** Terminal de bolsa: de una pregunta a sus recetas, sesiones para verificar cifras y escritorio de paneles. */
class TerminalBolsa(val n: Nucleo, val m: Mercados) {
    companion object {
        val CONOCIDOS = mapOf("ibex" to "^IBEX", "ibex 35" to "^IBEX", "s&p" to "^GSPC", "s&p 500" to "^GSPC", "sp500" to "^GSPC", "nasdaq" to "^NDX", "dow" to "^DJI", "dow jones" to "^DJI",
            "dax" to "^GDAXI", "cac" to "^FCHI", "ftse" to "^FTSE", "nikkei" to "^N225", "eurostoxx" to "^STOXX50E", "euro stoxx" to "^STOXX50E", "vix" to "^VIX", "bitcoin" to "BTC-USD",
            "ether" to "ETH-USD", "ethereum" to "ETH-USD", "oro" to "GC=F", "petroleo" to "BZ=F", "brent" to "BZ=F", "euro" to "EURUSD=X", "eurodolar" to "EURUSD=X")
        val RUTAS = listOf(
            "opciones" to listOf("opciones", "opcion ", "call", "put", "griegas", "volatilidad implicita", "strike"),
            "historial_bpa" to listOf("sorpresa", "beneficio por accion", "bpa", "batio", "resultados de"),
            "resultados" to listOf("publican resultados", "resultados de hoy", "resultados del dia", "presentan resultados"),
            "dividendos" to listOf("dividendo"), "internos" to listOf("directivo", "insider", "consejero", "internos"),
            "instituciones" to listOf("institucion", "accionistas", "fondos que", "quien tiene"), "cortos" to listOf("cortos", "en corto", "short", "bajistas"),
            "estimaciones" to listOf("estimacion", "consenso", "precio objetivo", "analistas", "prevision"),
            "financieros" to listOf("balance", "cuenta de resultados", "flujo de caja", "flujos de caja", "estados financieros", "ingresos"),
            "sectores" to listOf("sector"), "cripto" to listOf("cripto", "criptomoneda", "dominancia", "altcoin"),
            "macro" to listOf("curva de tipos", "tipos de interes", "bono", "tesoro", "macro", "diferencial"),
            "calendario" to listOf("calendario", "ipc", "pib", "empleo", "banco central", "bce", "fed ", "datos de la semana"),
            "salidas_bolsa" to listOf("salida a bolsa", "salidas a bolsa", "opv", "ipo", "debut"),
            "movimientos" to listOf("mas suben", "mas bajan", "mas negociad", "ganadores", "perdedores", "movimientos"),
            "criba" to listOf("criba", "filtra", "busca valores", "empresas con", "valores con", "acciones con", "screener"),
            "indicadores" to listOf("indicador", "rsi", "macd", "media movil", "tecnico", "bollinger", "sobrecompra", "sobreventa", "atr"),
            "velas" to listOf("grafico", "historico", "evolucion", "velas", "ultimo ano", "ultimos meses"),
            "metricas" to listOf("metrica", "valoracion", "per ", "ratio", "fundamental", "capitalizacion", "margen", "roe", "beta"),
            "perfil" to listOf("perfil", "ficha", "a que se dedica", "que es ", "que hace"),
            "noticias" to listOf("noticia", "titular", "que ha pasado", "que pasa con", "novedades"),
            "cotizacion" to listOf("cotiza", "precio", "cuanto vale", "a cuanto", "como va"))
        val NO_SIMBOLO = setOf("PER", "BPA", "RSI", "MACD", "ATR", "IPC", "PIB", "BCE", "FED", "OPV", "IPO", "ROE", "USD", "EUR", "ETF", "DCF", "VAR", "CEO", "IA", "EE", "UU", "VIX")
        val FABRICA = listOf(jo("id" to 1, "titulo" to "Índices", "receta" to "cotizacion", "params" to jo("simbolos" to JSONArray(listOf("^GSPC", "^NDX", "^IBEX", "^STOXX50E", "^VIX")))),
            jo("id" to 2, "titulo" to "Sectores", "receta" to "sectores", "params" to jo("mercado" to "america")),
            jo("id" to 3, "titulo" to "Calendario económico", "receta" to "calendario", "params" to jo("importancia" to "alta")),
            jo("id" to 4, "titulo" to "Noticias del mercado", "receta" to "noticias", "params" to JSONObject()))
    }
    private val sesiones = ConcurrentHashMap<String, MutableList<JSONObject>>()
    private val fich = File(n.plataforma.datos, "bolsa/escritorio.json")

    fun simbolos(pregunta: String): List<String> {
        val out = ArrayList<String>(); val plano = Paises.plano(pregunta)
        for ((nom, s) in CONOCIDOS.entries.sortedBy { -it.key.length }) if (Regex("(?<![a-z0-9])${Regex.escape(nom)}(?![a-z0-9])").containsMatchIn(plano) && s !in out) out.add(s)
        for (mm in Regex("(?<![A-Za-z0-9^])(\\^?[A-Z][A-Z0-9]{0,5}(?:[.\\-=][A-Z]{1,3})?)(?![A-Za-z0-9])").findAll(pregunta)) {
            val s = mm.groupValues[1]; if (s in NO_SIMBOLO || (s.length == 1 && s !in setOf("F", "T", "V", "C"))) continue; if (s !in out) out.add(s)
        }
        return out.take(8)
    }
    private fun pais(pregunta: String) = Paises.enTexto(pregunta).firstOrNull { it in Mercados.MERCADOS_TV } ?: ""

    fun ruta(pregunta: String): List<JSONObject> {
        val plano = " " + Paises.plano(pregunta) + " "; val syms = simbolos(pregunta); val out = ArrayList<JSONObject>()
        for ((receta, palabras) in RUTAS) {
            val hit = palabras.firstOrNull { Regex("(?<![a-z0-9])" + Regex.escape(it)).containsMatchIn(plano) } ?: continue
            val params = JSONObject(); val info = m.RECETAS[receta]!!.second
            if ("simbolo" in info || "simbolos" in info) { if (syms.isEmpty() && receta != "noticias") continue
                if ("simbolos" in info) params.put("simbolos", JSONArray(syms)) else params.put("simbolo", syms.firstOrNull() ?: "") }
            if (receta == "criba") { params.put("filtros", Mercados.leerFiltros(pregunta)); pais(pregunta).takeIf { it.isNotEmpty() }?.let { params.put("mercado", it) } }
            if (receta == "sectores") pais(pregunta).takeIf { it.isNotEmpty() }?.let { params.put("mercado", it) }
            if (receta == "calendario") pais(pregunta).takeIf { it.isNotEmpty() }?.let { params.put("pais", it) }
            if (receta == "velas") params.put("rango", if ("5 anos" in plano) "5y" else if ("ano" in plano) "1y" else "6mo")
            out.add(jo("receta" to receta, "params" to params, "motivo" to "la pregunta habla de «${hit.trim()}»"))
            if (out.size >= 4) break
        }
        if (out.isEmpty()) return if (syms.isNotEmpty()) listOf(jo("receta" to "cotizacion", "params" to jo("simbolos" to JSONArray(syms)), "motivo" to "símbolos sin más detalle"),
            jo("receta" to "noticias", "params" to jo("simbolo" to syms[0]), "motivo" to "contexto reciente"))
            else listOf(jo("receta" to "buscar", "params" to jo("texto" to pregunta.trim().take(60)), "motivo" to "no hay símbolo: se busca por nombre"))
        return out
    }
    fun panel(pregunta: String, sesion: String = ""): JSONObject {
        val marcos = ArrayList<JSONObject>(); val errores = JSONArray()
        for (p in ruta(pregunta)) try { marcos.add(m.receta(p.getString("receta"), p.getJSONObject("params")).put("motivo", p.get("motivo")).put("params", p.get("params"))) }
            catch (e: Exception) { errores.put(jo("receta" to p.getString("receta"), "error" to "${e.javaClass.simpleName}: ${e.message}".take(200))) }
        recordar(sesion, marcos)
        return jo("pregunta" to pregunta, "marcos" to JSONArray(marcos), "errores" to errores, "aviso" to "Datos públicos con retraso posible; cada marco indica su fuente y su hora.")
    }
    fun recordar(sesion: String, marcos: List<JSONObject>) {
        if (sesion.isEmpty() || marcos.isEmpty()) return
        val l = sesiones.getOrPut(sesion) { java.util.Collections.synchronizedList(ArrayList()) }
        synchronized(l) { l.addAll(marcos); while (l.size > 12) l.removeAt(0) }
        if (sesiones.size > 200) sesiones.keys.take(50).forEach { sesiones.remove(it) }
    }
    fun verificar(texto: String, sesion: String = "", datos: Any? = null): JSONObject {
        val base = ArrayList<Any?>(sesiones[sesion]?.let { synchronized(it) { it.toList() } } ?: emptyList())
        if (datos != null && datos != JSONObject.NULL) base.add(datos)
        if (base.isEmpty()) return jo("cifras" to 0, "respaldadas" to 0, "sin_respaldo" to JSONArray(), "nota" to "No hay datos consultados en esta sesión")
        val r = m.verificarCifras(texto, base)
        return r.put("veredicto", if (r.getJSONArray("sin_respaldo").length() == 0) "todas las cifras salen de los datos consultados" else "hay cifras que no aparecen en los datos consultados: revísalas o consúltalas antes de darlas")
    }
    fun escritorio(): JSONArray = try { JSONArray(fich.readText()) } catch (_: Exception) { JSONArray(FABRICA.map { JSONObject(it.toString()) }) }
    fun escritorioGuardar(paneles: JSONArray): JSONArray {
        val l = JSONArray()
        for ((i, w) in paneles.objetos().take(24).withIndex()) {
            val r = w.optString("receta"); if (r !in m.RECETAS) throw IllegalArgumentException("receta desconocida: $r")
            l.put(jo("id" to i + 1, "titulo" to w.optString("titulo").ifEmpty { m.RECETAS[r]!!.first }.take(80), "receta" to r, "params" to (w.optJSONObject("params") ?: JSONObject())))
        }
        fich.parentFile?.mkdirs(); escribirAtomico(fich, l.toString(1)); return l
    }
    fun escritorioDatos(sesion: String = ""): JSONArray {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val fut = escritorio().objetos().map { w -> pool.submit<JSONObject> { val t0 = System.currentTimeMillis()
                val o = JSONObject(w.toString())
                try { o.put("marco", m.receta(w.getString("receta"), w.optJSONObject("params") ?: JSONObject())).put("ms", System.currentTimeMillis() - t0) } catch (e: Exception) { o.put("error", "${e.javaClass.simpleName}: ${e.message}".take(200)) } } }
            val out = fut.map { it.get() }
            recordar(sesion, out.mapNotNull { it.optJSONObject("marco") })
            return JSONArray(out)
        } finally { pool.shutdown() }
    }
}

/** Alertas y expedientes de valores (bolsa_analisis.py), guardados en datos/bolsa. */
class Seguimiento(val n: Nucleo, val m: Mercados) {
    private val dir = File(n.plataforma.datos, "bolsa")
    private val cerrojo = Any()
    private fun leer(nombre: String): Any? = try { org.json.JSONTokener(File(dir, nombre).readText()).nextValue() } catch (_: Exception) { null }
    private fun escribir(nombre: String, d: Any) { dir.mkdirs(); escribirAtomico(File(dir, nombre), if (d is JSONObject) d.toString(1) else (d as JSONArray).toString(1)) }
    private val OPS = mapOf<String, (Double, Double) -> Boolean>(">" to { a, b -> a > b }, ">=" to { a, b -> a >= b }, "<" to { a, b -> a < b }, "<=" to { a, b -> a <= b },
        "=" to { a, b -> a == b }, "==" to { a, b -> a == b }, "!=" to { a, b -> a != b })

    fun alertas(): JSONArray = leer("alertas.json") as? JSONArray ?: JSONArray()
    fun alertaGuardar(simbolo: String, condiciones: Any?, nota: String = "", todas: Boolean = true, repetirH: Double = 24.0): JSONObject {
        val cs = when (condiciones) { is JSONArray -> condiciones; null, JSONObject.NULL -> JSONArray(); else -> Mercados.leerFiltros(condiciones.toString()) }
        val conds = JSONArray(cs.objetos().filter { it.optString("campo").isNotEmpty() && it.optString("op", ">") in OPS && it.has("valor") && numero(it.opt("valor")) != null }
            .map { jo("campo" to it.getString("campo"), "op" to it.optString("op", ">"), "valor" to numero(it.opt("valor"))) })
        if (simbolo.isBlank() || conds.length() == 0) throw IllegalArgumentException("Una alerta necesita símbolo y al menos una condición (campo, op, valor)")
        synchronized(cerrojo) {
            val t = alertas()
            val a = jo("id" to (t.objetos().maxOfOrNull { it.getInt("id") } ?: 0) + 1, "simbolo" to simbolo.trim().uppercase(), "condiciones" to conds, "todas" to todas, "nota" to nota.take(300),
                "creada" to ahora(), "activa" to true, "repetir_h" to repetirH, "ultima" to 0.0, "veces" to 0)
            t.put(a); escribir("alertas.json", t); return a
        }
    }
    fun alertaBorrar(id: Int): Boolean = synchronized(cerrojo) { val t = alertas(); val q = JSONArray(t.objetos().filter { it.getInt("id") != id }); escribir("alertas.json", q); q.length() != t.length() }
    private fun campos(sym: String): Map<String, Double?> {
        val q = m.cotizacion(sym); val c = HashMap<String, Double?>()
        c["precio"] = numero(q.opt("precio")); c["cambio_pct"] = numero(q.opt("cambio_pct")); c["volumen"] = numero(q.opt("volumen"))
        try { val x = m.velas(sym, "1y").map { it.getDouble("precio") }
            c["rsi"] = Lab.rsi(x); c["sma20"] = Lab.sma(x, 20); c["sma50"] = Lab.sma(x, 50); c["sma200"] = Lab.sma(x, 200)
            val p = c["precio"]; if (x.isNotEmpty() && p != null) c["distancia_maximo_pct"] = (p / x.max() - 1) * 100 } catch (_: Exception) {}
        return c
    }
    fun evaluar(): List<JSONObject> {
        val ya = ahora(); val saltan = ArrayList<JSONObject>(); val cache = HashMap<String, Map<String, Double?>>()
        val t = synchronized(cerrojo) { alertas() }
        for (a in t.objetos()) {
            if (!a.optBoolean("activa") || ya - a.optDouble("ultima", 0.0) < a.optDouble("repetir_h", 24.0) * 3600) continue
            val sym = a.getString("simbolo"); val c = cache[sym] ?: try { campos(sym).also { cache[sym] = it } } catch (_: Exception) { continue }
            val res = a.getJSONArray("condiciones").objetos().map { k -> val v = c[k.getString("campo")]; v != null && OPS[k.getString("op")]!!(v, k.getDouble("valor")) }
            if (res.isNotEmpty() && (if (a.optBoolean("todas", true)) res.all { it } else res.any { it })) {
                a.put("ultima", ya).put("veces", a.optInt("veces") + 1)
                saltan.add(JSONObject(a.toString()).put("valores", JSONObject(a.getJSONArray("condiciones").objetos().associate { it.getString("campo") to r4(c[it.getString("campo")]) })))
            }
        }
        if (saltan.isNotEmpty()) synchronized(cerrojo) {
            val act = alertas(); for (x in act.objetos()) saltan.firstOrNull { it.getInt("id") == x.getInt("id") }?.let { x.put("ultima", it.get("ultima")).put("veces", it.get("veces")) }
            escribir("alertas.json", act)
        }
        return saltan
    }
    private fun todos(): JSONObject = leer("expedientes.json") as? JSONObject ?: JSONObject()
    fun expediente(s: String): JSONObject { val sym = s.trim().uppercase(); return todos().optJSONObject(sym) ?: jo("simbolo" to sym, "tesis" to "", "supuestos" to JSONArray(), "evidencias" to JSONArray(),
        "riesgos" to JSONArray(), "revisiones" to JSONArray(), "creado" to JSONObject.NULL) }
    fun expedientes(): JSONArray { val t = todos(); return JSONArray(t.keys().asSequence().sorted().map { k -> val v = t.getJSONObject(k)
        jo("simbolo" to k, "tesis" to v.optString("tesis").take(160), "evidencias" to (v.optJSONArray("evidencias")?.length() ?: 0), "actualizado" to v.opt("actualizado")) }.toList()) }
    fun expedienteGuardar(s: String, tesis: String?, supuesto: String?, evidencia: Any?, riesgo: String?, revision: String?): JSONObject {
        val sym = s.trim().uppercase(); if (sym.isEmpty()) throw IllegalArgumentException("Falta el símbolo")
        val ya = ahora()
        synchronized(cerrojo) {
            val t = todos()
            val e = t.optJSONObject(sym) ?: jo("simbolo" to sym, "tesis" to "", "supuestos" to JSONArray(), "evidencias" to JSONArray(), "riesgos" to JSONArray(), "revisiones" to JSONArray(), "creado" to ya)
            if (!tesis.isNullOrBlank() && tesis.trim() != e.optString("tesis")) { if (e.optString("tesis").isNotEmpty()) e.getJSONArray("revisiones").put(jo("ts" to ya, "texto" to "Tesis anterior: " + e.getString("tesis"))); e.put("tesis", tesis.trim().take(2000)) }
            if (!supuesto.isNullOrBlank()) e.getJSONArray("supuestos").put(jo("ts" to ya, "texto" to supuesto.trim().take(500), "vigente" to true))
            if (evidencia != null && evidencia != JSONObject.NULL && evidencia.toString().isNotEmpty()) { val ev = evidencia as? JSONObject ?: jo("texto" to evidencia.toString())
                e.getJSONArray("evidencias").put(jo("ts" to ya, "texto" to ev.optString("texto").take(800), "fuente" to ev.optString("fuente").take(200), "url" to ev.optString("url").take(400), "a_favor" to ev.optBoolean("a_favor", true))) }
            if (!riesgo.isNullOrBlank()) e.getJSONArray("riesgos").put(jo("ts" to ya, "texto" to riesgo.trim().take(500)))
            if (!revision.isNullOrBlank()) e.getJSONArray("revisiones").put(jo("ts" to ya, "texto" to revision.trim().take(800)))
            e.put("actualizado", ya); t.put(sym, e); escribir("expedientes.json", t); return e
        }
    }
}
