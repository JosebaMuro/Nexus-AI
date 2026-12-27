package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max

/*
 * Mesa de bolsa completa: mesa simulada, laboratorio, agente autonomo, noticias y broker, con sus rutas /api/bolsa/...
 * y las herramientas de los agentes (nexus/server/app.py, rutas_extra.py y tools/builtin/bolsa_tools.py).
 */
class Mesa(val n: Nucleo) {
    private val dir = File(n.plataforma.datos, "bolsa").apply { mkdirs() }
    val bolsa: Bolsa by lazy {
        Bolsa(n, n.plataforma.abrirSql(File(dir, "bolsa.db"))).also { b ->
            if (n.config.obj("bolsa").optString("datos") != "simulados") b.datos = DatosMercado(n.config.obj("bolsa").optDouble("refresco_s", 20.0))
        }
    }
    val agente: AgenteBolsa by lazy { AgenteBolsa(n, bolsa) }
    val noticias by lazy { NoticiasBolsa(dir) }
    val broker by lazy { Broker(n, dir) }
    val mercados by lazy { Mercados(n) }
    val terminal by lazy { TerminalBolsa(n, mercados) }
    val seguimiento by lazy { Seguimiento(n, mercados) }
    val informes by lazy { InformesSec(n) }
    private val herrBolsa = setOf("mercado_consulta", "mercado_panel", "bolsa_verificar", "bolsa_opciones", "bolsa_riesgo", "bolsa_valoracion",
        "bolsa_criba", "bolsa_alerta", "bolsa_expediente", "bolsa_informe_oficial", "bolsa_validar", "bolsa_senales", "bolsa_backtest")

    /** Arranca el agente autonomo si esta activado (por defecto no, para no gastar datos sin pedirlo). */
    fun arrancar() {
        val c = n.config.obj("bolsa").optJSONObject("agente")
        if (c != null && c.optBoolean("activo", false)) agente.arrancar()
    }

    private fun cid(v: Any?): Long? = when (v) { null, JSONObject.NULL -> null; is Number -> v.toLong().takeIf { it > 0 }; else -> v.toString().toLongOrNull()?.takeIf { it > 0 } }
    private fun nombreValor(s: String) = try { bolsa.instrumento(s).txt("nombre") } catch (_: Exception) { "" }

    private fun series(simbolos: List<String>, rango: String): List<JSONObject> = simbolos.take(12).map { s ->
        val d = bolsa.serie(s, rango); jo("simbolo" to d.getString("simbolo"), "puntos" to d.getJSONArray("puntos"), "real" to d.optBoolean("real"))
    }
    private fun simbolos(d: JSONObject): List<String> {
        val v = d.opt("simbolos") ?: d.opt("simbolo")
        val l = when (v) { is JSONArray -> v.textos(); null, JSONObject.NULL -> emptyList(); else -> v.toString().replace(";", ",").replace(" ", ",").split(",") }.filter { it.isNotBlank() }
        if (l.isEmpty()) falla(400, "Indica al menos un valor")
        return l.map { it.uppercase() }
    }
    private fun admin(p: Peticion) { if (!p.admin) falla(401, "Requiere PIN de administrador") }

    fun estado(cartera: Long?): JSONObject {
        val res = bolsa.resumen(cartera); val c = res.optLong("cartera")
        return jo("aviso" to Bolsa.AVISO, "confirmacion" to Bolsa.CONFIRMACION, "mercados" to bolsa.mercados(), "carteras" to filas(bolsa.carteras()),
            "tarifas" to JSONObject(Bolsa.TARIFAS.mapValues { it.value.nombre }), "tipos" to JSONArray(Bolsa.TIPOS), "resumen" to res,
            "ordenes" to bolsa.ordenes(c), "operaciones" to bolsa.operaciones(c, 50))
    }

    fun registrar(s: ServidorHttp) {
        s.get("/api/bolsa") { p -> estado(cid(p.query["cartera"])) }
        s.get("/api/bolsa/instrumentos") { p -> filas(bolsa.instrumentos(p.query["q"] ?: "")) }
        s.get("/api/bolsa/cotizacion/{simbolo}") { p -> bolsa.precio(p.p("simbolo")).put("ticks", bolsa.ticks(p.p("simbolo"))) }
        s.post("/api/bolsa/costes") { p ->
            val d = p.json(); val q = bolsa.precio(d.optString("simbolo")); val lado = d.optString("lado", "compra")
            val px = d.optDouble("precio", 0.0).takeIf { it > 0 } ?: q.getDouble(if (lado == "compra") "venta" else "compra")
            bolsa.costes(cid(d.opt("cartera")), q.getString("simbolo"), lado, d.optDouble("cantidad", 0.0), px)
        }
        s.post("/api/bolsa/orden") { p ->
            val d = p.json()
            bolsa.ordenar(d.optString("simbolo"), d.optString("lado"), d.opt("cantidad") ?: 0, d.optString("tipo", "mercado"), d.opt("limite"), d.opt("stop"),
                d.optString("validez", "dia"), cid(d.opt("cartera")), "usuario")
        }
        s.post("/api/bolsa/orden/{oid}/cancelar") { p -> bolsa.cancelar(p.p("oid").toLong()) }
        s.post("/api/bolsa/orden/{oid}/confirmar") { p -> admin(p); bolsa.confirmar(p.p("oid").toLong(), p.json().optString("confirmacion")) }
        s.post("/api/bolsa/orden/{oid}/ejecucion") { p ->
            admin(p); val d = p.json()
            bolsa.registrarEjecucion(p.p("oid").toLong(), d.opt("precio") ?: 0, d.opt("comision_eur") ?: 0, d.opt("impuestos_eur"), d.opt("fx"))
        }
        s.get("/api/bolsa/serie/{simbolo}") { p -> bolsa.serie(p.p("simbolo"), p.query["rango"] ?: "1d") }
        s.get("/api/bolsa/orden/{oid}/grafico") { p ->
            val oid = p.p("oid").toLong(); val rango = p.query["rango"] ?: "1d"
            if (bolsa.orden(oid).optString("estado") == "pendiente") bolsa.procesar(oid)
            val o = bolsa.orden(oid); val q = bolsa.precio(o.getString("simbolo"))
            val niveles = JSONArray()
            fun tiene(k: String) = !o.isNull(k) && o.optDouble(k, 0.0) != 0.0
            if (tiene("limite")) niveles.put(jo("tipo" to "limite", "precio" to o.getDouble("limite"), "texto" to "Límite"))
            if (tiene("stop")) niveles.put(jo("tipo" to "stop", "precio" to o.getDouble("stop"), "texto" to "Stop" + if (o.optInt("activada") != 0) " (activado)" else ""))
            if (tiene("precio_ejec")) niveles.put(jo("tipo" to "ejecucion", "precio" to o.getDouble("precio_ejec"), "texto" to "Ejecutada", "ts" to o.opt("ejecutada")))
            agente // crea las tablas del agente si faltan
            bolsa.db.uno("SELECT entrada, objetivo FROM agente_posiciones WHERE simbolo=? AND (orden_stop=? OR orden_entrada=?)", o.getString("simbolo"), oid, oid)?.let { g ->
                niveles.put(jo("tipo" to "entrada", "precio" to g.num("entrada"), "texto" to "Entrada del agente"))
                niveles.put(jo("tipo" to "objetivo", "precio" to g.num("objetivo"), "texto" to "Objetivo del agente"))
            }
            val se = bolsa.serie(o.getString("simbolo"), rango)
            jo("orden" to o, "cotizacion" to q, "niveles" to niveles, "puntos" to se.getJSONArray("puntos"), "real" to se.optBoolean("real"), "agente" to (o.optString("origen") == AgenteBolsa.ORIGEN))
        }
        s.get("/api/bolsa/agente") { _ -> agente.estado() }
        s.post("/api/bolsa/agente") { p ->
            val d = p.json()
            val tipos = mapOf("activo" to "b", "intervalo_s" to "n", "riesgo_pct" to "n", "max_posiciones" to "i", "max_peso_pct" to "n", "reserva_pct" to "n", "universo" to "l", "capital" to "n")
            val bo = n.config.obj("bolsa"); val ag = bo.optJSONObject("agente") ?: JSONObject()
            for ((k, t) in tipos) if (d.has(k)) {
                val v = d.get(k)
                ag.put(k, when (t) {
                    "b" -> v == true || v.toString() == "true"
                    "i" -> v.toString().toDoubleOrNull()?.toInt() ?: falla(400, "$k: valor no valido")
                    "n" -> v.toString().toDoubleOrNull() ?: falla(400, "$k: valor no valido")
                    else -> JSONArray(((v as? JSONArray)?.textos() ?: v.toString().split(",")).map { it.trim().uppercase() }.filter { it.isNotEmpty() })
                })
            }
            bo.put("agente", ag); n.config.poner("bolsa", bo)
            if (d.optBoolean("activo", false) && d.opt("activo") == true) agente.arrancar()
            if (d.opt("activo") == false) agente.detener()
            if (d.optBoolean("ciclo", false)) agente.ciclo()
            agente.estado()
        }
        s.post("/api/bolsa/cartera") { p ->
            val d = p.json()
            if (d.optString("modo") == "real" && !p.admin) falla(403, "Una cartera real requiere modo administrador")
            fila(bolsa.crearCartera(d.optString("nombre").ifEmpty { "Cartera simulada" }, d.opt("capital") ?: 10000, d.optString("tarifa").ifEmpty { "broker-online" }, d.optString("modo").ifEmpty { "simulado" }))
        }
        s.post("/api/bolsa/cartera/{cid}/reiniciar") { p -> val d = try { p.json() } catch (_: Exception) { JSONObject() }; fila(bolsa.reiniciar(p.p("cid").toLong(), d.opt("capital")?.takeIf { it != JSONObject.NULL })) }
        s.post("/api/bolsa/instrumento") { p ->
            val d = p.json()
            fila(bolsa.anadirInstrumento(d.optString("simbolo"), d.optString("nombre"), d.optString("mercado"), d.opt("precio") ?: 0, d.optString("divisa"),
                d.optString("tipo").ifEmpty { "acción" }, d.opt("vol")?.takeIf { it != JSONObject.NULL && it.toString() != "0" } ?: 0.25,
                d.opt("spread_bps")?.takeIf { it != JSONObject.NULL } ?: 5, d.opt("adv")?.takeIf { it != JSONObject.NULL } ?: 1e6, d.opt("impuesto_pct")?.takeIf { it != JSONObject.NULL } ?: 0))
        }
        s.post("/api/bolsa/importar") { p -> val d = p.json(); bolsa.importarCsv(d.optString("simbolo"), d.optString("csv")) }
        s.get("/api/bolsa/fiscal") { p -> bolsa.informeFiscal(cid(p.query["cartera"]), p.query["anio"]?.toIntOrNull()?.takeIf { it > 0 }) }

        // laboratorio
        s.get("/api/bolsa/lab/senales/{simbolo}") { p ->
            val se = series(listOf(p.p("simbolo")), p.query["rango"] ?: "1y")[0]
            val r = Lab.senales(se.getJSONArray("puntos")) ?: falla(400, "No hay histórico suficiente (hacen falta 60 sesiones)")
            r.put("simbolo", se.getString("simbolo")).put("real", se.getBoolean("real"))
        }
        s.post("/api/bolsa/lab/backtest") { p ->
            val d = p.json(); val se = series(simbolos(d), d.optString("rango", "1y"))
            Lab.backtest(se, d).put("datos_reales", se.all { it.getBoolean("real") })
        }
        s.post("/api/bolsa/lab/montecarlo") { p ->
            val d = p.json(); val se = series(simbolos(d).take(1), d.optString("rango", "1y"))[0]
            Lab.montecarlo(Lab.precios(se.getJSONArray("puntos")), d.optInt("simulaciones", 500), d.optInt("horizonte", 252)).put("simbolo", se.getString("simbolo"))
        }
        s.post("/api/bolsa/lab/optimizar") { p -> val d = p.json(); Lab.optimizar(series(simbolos(d), d.optString("rango", "1y")), d.optString("metodo", "paridad_riesgo"), d) }
        s.post("/api/bolsa/lab/mesa") { p ->
            val d = p.json(); val se = series(simbolos(d).take(1), d.optString("rango", "1y"))[0]; val sym = se.getString("simbolo")
            val llm: ((String) -> String)? = if (d.optBoolean("ia", true) && n.llm.tieneModeloReal()) { pr -> n.llm.completar(pr, 320) } else null
            val tit = if (d.optBoolean("noticias", true)) noticias.titulares(sym, nombreValor(sym)) else null
            val r = Lab.informeMesa(sym, se.getJSONArray("puntos"), d, llm, tit)
            if (r.has("error")) falla(400, r.getString("error"))
            r.put("datos_reales", se.getBoolean("real"))
        }
        s.get("/api/bolsa/noticias/{simbolo}") { p -> val sym = p.p("simbolo"); noticias.noticias(sym, nombreValor(sym), p.query["refrescar"] == "true") }

        // broker: solo administradores y siempre con CONFIRMO
        s.get("/api/bolsa/broker") { p -> admin(p); broker.estado(p.query["consultar"] == "true") }
        s.get("/api/bolsa/broker/ordenes") { p -> admin(p); broker.ordenes(p.query["sincronizar"] == "true") }
        s.post("/api/bolsa/broker/orden") { p -> admin(p); val d = p.json(); broker.enviar(d.optJSONObject("orden") ?: d, d.optString("confirmacion"), "administrador") }
        s.delete("/api/bolsa/broker/orden/{bid}") { p -> admin(p); broker.cancelar(p.p("bid")) }

        // terminal de bolsa
        s.get("/api/mercados/recetas") { _ -> jo("recetas" to JSONArray(mercados.RECETAS.map { (k, v) -> jo("receta" to k, "para" to v.first, "parametros" to JSONArray(v.second)) }),
            "cribas" to JSONObject(Analisis.CRIBAS.mapValues { it.value[0] }), "estrategias" to JSONObject(Analisis.ESTRATEGIAS.mapValues { it.value.first }),
            "escenarios" to JSONObject(Analisis.ESCENARIOS.mapValues { it.value.first })) }
        s.post("/api/mercados/herramienta/{nombre}") { p ->
            val nombre = p.p("nombre"); if (nombre !in herrBolsa) falla(404, "herramienta no disponible aquí")
            val args = try { p.json() } catch (_: Exception) { JSONObject() }
            val ctx = Contexto(n, "interfaz", p.query["sesion"] ?: "bolsa", {})
            val r = n.supervisor.ejecutar(nombre, args, ctx)
            if (r is JSONObject && r.has("error") && r.length() == 1) falla(400, r.optString("error"))
            r
        }
        s.get("/api/mercados/escritorio") { p -> jo("paneles" to if (p.query["datos"] == "false") terminal.escritorio() else terminal.escritorioDatos(p.query["sesion"] ?: "bolsa")) }
        s.post("/api/mercados/escritorio") { p -> admin(p); jo("paneles" to terminal.escritorioGuardar(p.json().optJSONArray("paneles") ?: JSONArray())) }
    }

    fun herramientas(sup: Supervisor) {
        val sym = tipo("string", "símbolo del valor, p. ej. SAN.MC, AAPL, VWCE.DE, BTC-EUR")
        val cart = tipo("integer", "id de la cartera (vacío = la primera)")
        sup.registrar(Herramienta("bolsa_mercados", "Estado de las bolsas (abiertas o cerradas, hora local, próxima apertura o cierre)", props(), "low", Ambito.INTERNO) { _, _ ->
            jo("mercados" to bolsa.mercados(), "aviso" to Bolsa.AVISO) })
        sup.registrar(Herramienta("bolsa_cotizacion", "Cotización de un valor (precio, compra/venta, variación) o busca valores por nombre",
            props("simbolo" to sym, "buscar" to tipo("string", "texto para buscar valores por nombre")), "low", Ambito.INTERNO) { a, _ ->
            if (a.optString("buscar").isNotEmpty()) jo("instrumentos" to filas(bolsa.instrumentos(a.getString("buscar")))) else bolsa.precio(a.optString("simbolo")) })
        sup.registrar(Herramienta("bolsa_cartera", "Resumen de una cartera: efectivo, posiciones, plusvalías, rentabilidad, órdenes abiertas y últimas operaciones",
            props("cartera" to cart), "low", Ambito.INTERNO) { a, _ ->
            val r = bolsa.resumen(cid(a.opt("cartera"))); r.put("ordenes_abiertas", bolsa.ordenes(r.optLong("cartera"), true)).put("ultimas_operaciones", bolsa.operaciones(r.optLong("cartera"), 10)) })
        sup.registrar(Herramienta("bolsa_costes", "Calcula antes de operar la comisión, el canon, el impuesto sobre transacciones, el cambio de divisa y el total",
            props("simbolo" to sym, "lado" to tipo("string", "compra | venta", "compra"), "cantidad" to tipo("number"), "precio" to tipo("number"), "cartera" to cart, req = listOf("simbolo", "cantidad")), "low", Ambito.INTERNO) { a, _ ->
            val q = bolsa.precio(a.getString("simbolo")); val lado = a.optString("lado", "compra")
            bolsa.costes(cid(a.opt("cartera")), q.getString("simbolo"), lado, a.getDouble("cantidad"), a.optDouble("precio", 0.0).takeIf { it > 0 } ?: q.getDouble(if (lado == "compra") "venta" else "compra")) })
        sup.registrar(Herramienta("bolsa_orden", "Da una orden en la mesa de bolsa. En una cartera simulada se ejecuta como en un bróker; en una real queda por confirmar y nunca se envía",
            props("simbolo" to sym, "lado" to tipo("string", "compra | venta"), "cantidad" to tipo("number"), "tipo" to tipo("string", "mercado | limitada | stop | stop_limitada", "mercado"),
                "limite" to tipo("number", "precio límite (limitada y stop_limitada)"), "stop" to tipo("number", "precio de activación (stop y stop_limitada)"),
                "validez" to tipo("string", "dia | hasta_cancelar", "dia"), "cartera" to cart, req = listOf("simbolo", "lado", "cantidad")), "low", Ambito.INTERNO) { a, ctx ->
            bolsa.ordenar(a.getString("simbolo"), a.getString("lado"), a.get("cantidad"), a.optString("tipo", "mercado"), a.opt("limite"), a.opt("stop"), a.optString("validez", "dia"),
                cid(a.opt("cartera")), "agente:${ctx.agente}") })
        sup.registrar(Herramienta("bolsa_cancelar", "Cancela una orden abierta de la mesa de bolsa", props("orden" to tipo("integer"), req = listOf("orden")), "low", Ambito.INTERNO) { a, _ ->
            bolsa.cancelar(a.getLong("orden")) })
        sup.registrar(Herramienta("bolsa_informe_fiscal", "Ganancias y pérdidas realizadas en un año por valor (FIFO), con comisiones e impuestos, para la declaración",
            props("cartera" to cart, "anio" to tipo("integer")), "low", Ambito.INTERNO) { a, _ ->
            bolsa.informeFiscal(cid(a.opt("cartera")), a.optInt("anio", 0).takeIf { it > 0 }) })
        sup.registrar(Herramienta("bolsa_senales", "Señales técnicas de un valor (tendencia, reversión, momento, volatilidad, estadística) y lectura combinada",
            props("simbolo" to sym, "rango" to tipo("string", "1y, 6mo, 5y", "1y"), req = listOf("simbolo")), "low", Ambito.RED) { a, _ ->
            val se = series(listOf(a.getString("simbolo")), a.optString("rango", "1y"))[0]
            (Lab.senales(se.getJSONArray("puntos")) ?: jo("error" to "No hay histórico suficiente (hacen falta 60 sesiones)")).put("simbolo", se.getString("simbolo")) })
        sup.registrar(Herramienta("bolsa_backtest", "Prueba una estrategia (senales, cruce_medias, comprar_mantener) con el histórico de uno o varios valores",
            props("simbolos" to tipo("string", "símbolos separados por comas"), "estrategia" to tipo("string", "senales | cruce_medias | comprar_mantener", "senales"),
                "rango" to tipo("string", "1y | 5y", "1y"), "capital" to tipo("number", def = 10000), req = listOf("simbolos")), "low", Ambito.RED) { a, _ ->
            val r = Lab.backtest(series(simbolos(a), a.optString("rango", "1y")), a); r.remove("curva"); r })
        sup.registrar(Herramienta("bolsa_analistas", "Mesa de analistas sobre un valor: técnico, noticias, debate alcista/bajista y decisión del gestor con su peso",
            props("simbolo" to sym, req = listOf("simbolo")), "low", Ambito.RED) { a, _ ->
            val se = series(listOf(a.getString("simbolo")), "1y")[0]; val s0 = se.getString("simbolo")
            Lab.informeMesa(s0, se.getJSONArray("puntos"), a, null, noticias.titulares(s0, nombreValor(s0))) })
        sup.registrar(Herramienta("bolsa_noticias", "Titulares recientes de un valor con su sentimiento", props("simbolo" to sym, req = listOf("simbolo")), "low", Ambito.RED) { a, _ ->
            val s0 = a.getString("simbolo"); noticias.noticias(s0, nombreValor(s0)) })

        // terminal de bolsa: datos por recetas, opciones, riesgo, valoracion, cribas, alertas y expedientes
        val syms = JSONObject().put("type", "array").put("items", jo("type" to "string")).put("description", "símbolos")
        val sym1 = tipo("string", "símbolo (AAPL, SAN.MC, ^IBEX, BTC-USD)")
        fun seriesDe(v: Any?, rango: String): List<JSONObject> = Mercados.lista(v).take(12).map { s0 ->
            try { val d = bolsa.serie(s0, rango); jo("simbolo" to d.getString("simbolo"), "puntos" to d.getJSONArray("puntos"), "real" to d.optBoolean("real")) }
            catch (_: IllegalArgumentException) { jo("simbolo" to s0, "puntos" to JSONArray(mercados.velas(s0, rango)), "real" to true) } }
        fun datosReales(se: List<JSONObject>): JSONObject { val sim = se.filter { !it.optBoolean("real") }.map { it.getString("simbolo") }
            return jo("datos" to if (sim.isNotEmpty()) "simulados (sin conexión)" else "reales").also { if (sim.isNotEmpty()) it.put("simulados", JSONArray(sim)) } }
        fun mezclar(a: JSONObject, b: JSONObject): JSONObject { for (k in b.keys()) a.put(k, b.get(k)); return a }

        sup.registrar(Herramienta("mercado_consulta", "Datos de mercado al día por receta: buscar, cotizacion, velas, indicadores, metricas, perfil, noticias, opciones, resultados, " +
            "historial_bpa, estimaciones, financieros, dividendos, internos, instituciones, cortos, criba, sectores, movimientos, cripto, macro, calendario, salidas_bolsa. Con receta «lista» explica cada una. Cada respuesta lleva su fuente y hora",
            props("receta" to tipo("string"), "simbolo" to sym1, "simbolos" to syms, "rango" to tipo("string", "1d, 5d, 1mo, 6mo, 1y, 5y"), "mercado" to tipo("string", "país o mercado de la criba y los sectores (US, ES, DE...)"),
                "filtros" to tipo("string", "criba: «per < 15, roe_pct > 20»"), "fecha" to tipo("string"), "pais" to tipo("string"), "texto" to tipo("string"), "limite" to tipo("integer"),
                "parametros" to jo("type" to "object"), req = listOf("receta")), "low", Ambito.RED) { a, ctx ->
            val nombre = a.optString("receta").trim().lowercase()
            if (nombre in setOf("", "lista", "recetas", "ayuda")) return@Herramienta jo("recetas" to JSONArray(mercados.RECETAS.map { (k, v) -> jo("receta" to k, "para" to v.first, "parametros" to JSONArray(v.second)) }))
            val params = a.optJSONObject("parametros")?.let { JSONObject(it.toString()) } ?: JSONObject()
            for (k in listOf("simbolo", "simbolos", "rango", "mercado", "filtros", "fecha", "pais", "texto", "limite", "vencimiento")) if (a.has(k) && !a.isNull(k) && a.get(k).toString().isNotEmpty() && !params.has(k)) params.put(k, a.get(k))
            val marco = mercados.receta(nombre, params); terminal.recordar(ctx.sesion, listOf(marco))
            val f = marco.getJSONArray("filas"); if (f.length() > 60) { marco.put("filas_totales", f.length()); marco.put("filas", JSONArray(f.objetos().take(60))) }
            marco })
        sup.registrar(Herramienta("mercado_panel", "Responde a una pregunta de bolsa en lenguaje corriente eligiendo y ejecutando las recetas de datos que hagan falta (cotización, noticias, opciones, criba, macro...)",
            props("pregunta" to tipo("string"), req = listOf("pregunta")), "low", Ambito.RED) { a, ctx ->
            val p = terminal.panel(a.getString("pregunta"), ctx.sesion)
            for (m in p.getJSONArray("marcos").objetos()) { val f = m.getJSONArray("filas"); if (f.length() > 25) { m.put("filas_totales", f.length()); m.put("filas", JSONArray(f.objetos().take(25))) } }
            p })
        sup.registrar(Herramienta("bolsa_verificar", "Comprueba que las cifras de un texto salen de los datos de mercado consultados en esta conversación. Úsala antes de dar una respuesta con precios o ratios",
            props("texto" to tipo("string"), req = listOf("texto")), "low", Ambito.INTERNO) { a, ctx -> terminal.verificar(a.getString("texto"), ctx.sesion, a.opt("datos")) })
        sup.registrar(Herramienta("bolsa_opciones", "Estrategia con opciones: coste, beneficio y pérdida máximos, puntos de equilibrio, griegas y probabilidad de beneficio. Plantillas: " +
            Analisis.ESTRATEGIAS.keys.joinToString() + "; o patas a medida",
            props("simbolo" to sym1, "estrategia" to tipo("string"), "vencimiento" to tipo("string"), "patas" to jo("type" to "array", "items" to jo("type" to "object"), "description" to "[{tipo: call|put|accion, lado: compra|venta, strike, prima, cantidad}]"),
                "subyacente" to tipo("number"), "dias" to tipo("number"), "volatilidad_pct" to tipo("number"), "multiplicador" to tipo("integer", def = 100)), "low", Ambito.RED) { a, _ ->
            val sym = a.optString("simbolo").trim().uppercase()
            var sub = a.optDouble("subyacente", Double.NaN).takeIf { !it.isNaN() && it > 0 }; var dias = a.optDouble("dias", Double.NaN).takeIf { !it.isNaN() && it > 0 }
            var vol = a.optDouble("volatilidad_pct", Double.NaN).takeIf { !it.isNaN() && it > 0 }; var cadena: List<JSONObject>? = null
            val patas0 = a.optJSONArray("patas")
            if (sym.isNotEmpty() && (sub == null || patas0 == null)) try {
                val c = mercados.opciones(sym, a.optString("vencimiento"), 40)
                sub = sub ?: numero(c.opt("subyacente")); dias = dias ?: numero(c.opt("dias")); cadena = c.getJSONArray("filas").objetos()
                val vis = cadena.flatMap { f -> listOf("call", "put").mapNotNull { numero(f.getJSONObject(it).opt("vi_pct")) } }.sorted()
                if (vis.isNotEmpty() && vol == null) vol = vis[vis.size / 2]
            } catch (e: Exception) { if (sub == null) return@Herramienta jo("error" to "No hay cadena de opciones de $sym (${e.message}). Da el precio del subyacente y las patas.") }
            if (sub == null) return@Herramienta jo("error" to "Hace falta el símbolo o el precio del subyacente", "estrategias" to JSONObject(Analisis.ESTRATEGIAS.mapValues { it.value.first }))
            val d = dias ?: 30.0; val v = (vol ?: 25.0) / 100
            val patas = if (patas0 != null && patas0.length() > 0) patas0 else Analisis.patasDe(a.optString("estrategia", "call_comprada").ifEmpty { "call_comprada" }, sub, d, v, cadena = cadena)
            Analisis.estrategiaOpciones(patas, sub, a.optInt("multiplicador", 100), d, v).put("simbolo", sym).put("subyacente", sub).put("dias", d).put("volatilidad_pct", redondeo(v * 100, 2))
                .put("primas", if (cadena != null) "de mercado (Nasdaq)" else "teóricas (Black-Scholes)") })
        sup.registrar(Herramienta("bolsa_riesgo", "Riesgo: modo «cartera» (VaR, CVaR, volatilidad, caída máxima, beta y correlaciones de varios valores), «estres» (qué pasaría en 2008, 2020, 2022...) " +
            "o «posicion» (cuántas acciones comprar para arriesgar un % del capital entre la entrada y el stop, con Kelly)",
            props("modo" to tipo("string", "cartera | estres | posicion", "cartera"), "simbolos" to syms, "pesos" to jo("type" to "object"), "capital" to tipo("number"),
                "confianza" to tipo("number", def = 0.95), "horizonte" to tipo("integer", def = 1), "referencia" to tipo("string", def = "^GSPC"), "rango" to tipo("string", def = "1y"),
                "posiciones" to jo("type" to "array", "items" to jo("type" to "object"), "description" to "estres: [{simbolo, valor, clase, beta}]"), "cartera" to tipo("string"),
                "escenarios" to jo("type" to "array", "items" to jo("type" to "string")), "riesgo_pct" to tipo("number"), "entrada" to tipo("number"), "stop" to tipo("number"),
                "objetivo" to tipo("number"), "prob_acierto" to tipo("number"), "max_peso_pct" to tipo("number")), "low", Ambito.RED) { a, _ ->
            fun d(k: String, def: Double) = a.optDouble(k, def).let { if (it.isNaN() || it == 0.0) def else it }
            when (a.optString("modo", "cartera")) {
                "posicion" -> Analisis.tamanoPosicion(d("capital", 10000.0), d("riesgo_pct", 1.0), a.getDouble("entrada"), a.getDouble("stop"),
                    a.optDouble("objetivo", Double.NaN).takeIf { !it.isNaN() }, a.optDouble("prob_acierto", Double.NaN).takeIf { !it.isNaN() }, d("max_peso_pct", 100.0))
                "estres" -> {
                    var pos = a.optJSONArray("posiciones")?.objetos() ?: emptyList()
                    if (pos.isEmpty()) { pos = bolsa.resumen(cid(a.opt("cartera"))).getJSONArray("posiciones").objetos().map { p ->
                        jo("simbolo" to p.optString("simbolo"), "valor" to p.optDouble("valor_eur", 0.0), "clase" to if ("-USD" in p.optString("simbolo") || "-EUR" in p.optString("simbolo")) "cripto" else "renta_variable") }
                        if (pos.isEmpty()) return@Herramienta jo("error" to "La cartera no tiene posiciones; pasa «posiciones» con su valor") }
                    Analisis.estres(pos, a.optJSONArray("escenarios")?.textos())
                }
                else -> { val rango = a.optString("rango", "1y").ifEmpty { "1y" }; val se = seriesDe(a.opt("simbolos"), rango)
                    val ref = try { seriesDe(a.optString("referencia", "^GSPC").ifEmpty { "^GSPC" }, rango)[0].getJSONArray("puntos") } catch (_: Exception) { null }
                    mezclar(Analisis.riesgo(se, a.optJSONObject("pesos"), d("capital", 10000.0), d("confianza", 0.95), a.optInt("horizonte", 1).coerceAtLeast(1), ref), datosReales(se)) }
            } })
        sup.registrar(Herramienta("bolsa_valoracion", "Valoración por descuento de flujos de caja: «dcf» da el valor por acción con tus supuestos; «dcf_inverso» dice qué crecimiento descuenta ya el precio",
            props("modo" to tipo("string", "dcf | dcf_inverso", "dcf"), "flujo_caja" to tipo("number", "flujo de caja libre del último año"), "crecimiento_pct" to tipo("number"),
                "descuento_pct" to tipo("number", def = 9), "terminal_pct" to tipo("number", def = 2), "anios" to tipo("integer", def = 10), "deuda_neta" to tipo("number"),
                "acciones" to tipo("number"), "precio" to tipo("number"), req = listOf("flujo_caja")), "low", Ambito.INTERNO) { a, _ ->
            fun d(k: String, def: Double) = a.optDouble(k, def).let { if (it.isNaN() || it == 0.0) def else it }
            if (a.optString("modo") == "dcf_inverso") Analisis.dcfInverso(a.getDouble("precio"), a.getDouble("acciones"), a.getDouble("flujo_caja"), d("descuento_pct", 9.0), d("terminal_pct", 2.0), a.optInt("anios", 10).let { if (it == 0) 10 else it }, d("deuda_neta", 0.0))
            else Analisis.dcf(a.getDouble("flujo_caja"), d("crecimiento_pct", 5.0), d("descuento_pct", 9.0), d("terminal_pct", 2.0), a.optInt("anios", 10).let { if (it == 0) 10 else it }, d("deuda_neta", 0.0), d("acciones", 0.0)) })
        sup.registrar(Herramienta("bolsa_criba", "Busca valores con las cribas de inversores conocidos (" + Analisis.CRIBAS.keys.joinToString() + ") o con filtros y una fórmula propios. Sin argumentos lista las cribas y los campos",
            props("criba" to tipo("string"), "mercado" to tipo("string", def = "US"), "filtros" to tipo("string"), "formula" to tipo("string", "orden: «roe_pct / per»"),
                "descendente" to tipo("boolean"), "limite" to tipo("integer", def = 20)), "low", Ambito.RED) { a, ctx ->
            val nombre = a.optString("criba").trim().lowercase()
            if (nombre.isEmpty() && a.optString("filtros").isEmpty() && a.optString("formula").isEmpty()) return@Herramienta jo("cribas" to JSONObject(Analisis.CRIBAS.mapValues { it.value[0] }),
                "campos" to JSONArray(Mercados.TV_NOMBRES.values.toSortedSet().toList()), "nota" to "Elige una criba o da filtros («per < 15, roe_pct > 20») y, si quieres, una fórmula para ordenar")
            var filtros = a.optString("filtros"); var formula = a.optString("formula"); var desc = true; var titulo = "Criba a medida"
            if (nombre.isNotEmpty()) { val c = Analisis.CRIBAS[nombre] ?: throw IllegalArgumentException("criba desconocida; disponibles: ${Analisis.CRIBAS.keys.joinToString()}")
                filtros = filtros.ifEmpty { c[1] }; formula = formula.ifEmpty { c[2] }; desc = c[3] == "true"; titulo = c[0] }
            val f = Mercados.leerFiltros(filtros); val lim = a.optInt("limite", 20).let { if (it <= 0) 20 else it }
            var filas = mercados.cribar(a.optString("mercado", "america").ifEmpty { "america" }, f, "capitalizacion", true, if (formula.isNotEmpty()) max(lim * 6, 120) else lim)
            if (formula.isNotEmpty()) filas = Analisis.puntuar(filas, formula, if (a.has("descendente")) a.getBoolean("descendente") else desc, lim)
            val corto = listOf("simbolo", "nombre", "precio", "cambio_pct", "capitalizacion", "per", "roe_pct", "rentabilidad_dividendo_pct", "precio_valor_contable", "sector", "puntuacion")
            val marco = jo("receta" to "criba", "titulo" to titulo, "filtros" to f, "formula" to formula, "filas" to JSONArray(filas.map { x -> JSONObject(corto.filter { x.has(it) && !x.isNull(it) }.associateWith { x.get(it) }) }),
                "fuente" to "TradingView", "aviso" to Analisis.AVISO)
            terminal.recordar(ctx.sesion, listOf(marco)); marco })
        sup.registrar(Herramienta("bolsa_alerta", "Alertas de bolsa con una o varias condiciones (precio, cambio_pct, volumen, rsi, sma20, sma50, sma200, distancia_maximo_pct): crear, listar, borrar o revisar ahora",
            props("accion" to tipo("string", "crear | listar | borrar | revisar", "listar"), "simbolo" to sym1, "condiciones" to tipo("string", "«precio > 200, rsi < 30»"),
                "todas" to tipo("boolean", def = true), "nota" to tipo("string"), "repetir_h" to tipo("number", def = 24), "id" to tipo("integer")), "low", Ambito.RED) { a, _ ->
            when (a.optString("accion", "listar")) {
                "crear" -> jo("alerta" to seguimiento.alertaGuardar(a.optString("simbolo"), a.opt("condiciones"), a.optString("nota"), a.optBoolean("todas", true), a.optDouble("repetir_h", 24.0)),
                    "nota" to "Se revisa con la acción «revisar» y queda guardada en el móvil")
                "borrar" -> jo("borrada" to seguimiento.alertaBorrar(a.optInt("id")))
                "revisar" -> jo("saltan" to JSONArray(seguimiento.evaluar()))
                else -> jo("alertas" to seguimiento.alertas(), "campos" to JSONArray(listOf("precio", "cambio_pct", "volumen", "rsi", "sma20", "sma50", "sma200", "distancia_maximo_pct")))
            } })
        sup.registrar(Herramienta("bolsa_expediente", "Expediente de un valor: tesis de inversión, supuestos, evidencias con su fuente, riesgos y revisiones. Acciones: leer, guardar (añade lo que se pase) y listar",
            props("accion" to tipo("string", "leer | guardar | listar", "leer"), "simbolo" to sym1, "tesis" to tipo("string"), "supuesto" to tipo("string"), "evidencia" to tipo("string"),
                "fuente" to tipo("string"), "url" to tipo("string"), "a_favor" to tipo("boolean"), "riesgo" to tipo("string"), "revision" to tipo("string")), "low", Ambito.INTERNO) { a, _ ->
            val acc = a.optString("accion", "leer"); val sym = a.optString("simbolo")
            if (acc == "listar" || sym.isEmpty()) return@Herramienta jo("expedientes" to seguimiento.expedientes())
            if (acc == "guardar") { var ev: Any? = a.opt("evidencia")
                if (ev is String && ev.isNotEmpty() && a.optString("fuente").isNotEmpty()) ev = jo("texto" to ev, "fuente" to a.getString("fuente"), "url" to a.optString("url"), "a_favor" to a.optBoolean("a_favor", true))
                return@Herramienta seguimiento.expedienteGuardar(sym, a.optString("tesis").ifEmpty { null }, a.optString("supuesto").ifEmpty { null }, ev, a.optString("riesgo").ifEmpty { null }, a.optString("revision").ifEmpty { null }) }
            seguimiento.expediente(sym) })
        sup.registrar(Herramienta("bolsa_validar", "Valida una estrategia por tramos sucesivos del histórico (walk-forward) para ver si aguanta fuera del periodo en que se eligió",
            props("simbolos" to syms, "estrategia" to tipo("string"), "tramos" to tipo("integer", def = 4), "rango" to tipo("string", def = "5y"), req = listOf("simbolos")), "low", Ambito.RED) { a, _ ->
            val se = seriesDe(a.opt("simbolos"), a.optString("rango", "5y").ifEmpty { "5y" })
            val params = JSONObject(); for (k in listOf("estrategia", "capital", "comision_pct")) if (a.has(k) && !a.isNull(k)) params.put(k, a.get(k))
            mezclar(Analisis.validarPorTramos(se, params, a.optInt("tramos", 4).let { if (it == 0) 4 else it }), datosReales(se)) })
        sup.registrar(Herramienta("bolsa_informe_oficial", "Informes oficiales de empresas que presentan en Estados Unidos (SEC EDGAR): «lista» de presentaciones, «leer» un 10-K o 10-Q, «texto» de un apartado, «cifras» contables por ejercicio y «verificar» citas",
            props("accion" to tipo("string", "lista | leer | texto | cifras | verificar", "lista"), "simbolo" to sym1, "tipo" to tipo("string", def = "10-K"), "indice" to tipo("integer", def = 0),
                "apartado" to tipo("string", "negocio | riesgos | analisis_direccion | riesgo_mercado | litigios | completo"), "desde" to tipo("integer"), "largo" to tipo("integer"),
                "comparar" to tipo("boolean"), "trimestral" to tipo("boolean"), "citas" to jo("type" to "array", "items" to jo("type" to "string")), "limite" to tipo("integer"), req = listOf("simbolo")), "low", Ambito.RED) { a, _ ->
            informes.ejecutar(a) })
    }
}
