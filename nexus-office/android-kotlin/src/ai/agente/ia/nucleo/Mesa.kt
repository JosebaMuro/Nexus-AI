package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
    }
}
