package ai.agente.ia.pc

import ai.agente.ia.nucleo.Lienzo
import ai.agente.ia.nucleo.Nucleo
import ai.agente.ia.nucleo.Plataforma
import ai.agente.ia.nucleo.Sql
import ai.agente.ia.nucleo.Ubicacion
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/*
 * El nucleo en el PC, para las pruebas: SQLite por JDBC, la interfaz web del repositorio (nexus/web) y los datos
 * generados por packaging/datos_kotlin.py. Asi se prueba la edicion Kotlin entera con Playwright sin movil.
 */
class SqlJdbc(f: File) : Sql {
    private val c: Connection = DriverManager.getConnection("jdbc:sqlite:${f.path}").apply {
        createStatement().use { it.execute("PRAGMA journal_mode=WAL") }
    }
    private fun preparar(sql: String, args: Array<out Any?>) = c.prepareStatement(sql).apply {
        args.forEachIndexed { i, a -> setObject(i + 1, if (a is Boolean) (if (a) 1 else 0) else a) }
    }
    @Synchronized override fun ejecutar(sql: String, vararg args: Any?) { preparar(sql, args).use { it.execute() } }
    @Synchronized override fun insertar(sql: String, vararg args: Any?): Long = preparar(sql, args).use { st ->
        st.executeUpdate()
        c.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { r -> r.next(); r.getLong(1) } }
    }
    @Synchronized override fun consulta(sql: String, vararg args: Any?): List<Map<String, Any?>> = preparar(sql, args).use { st ->
        st.executeQuery().use { r ->
            val md = r.metaData
            val out = ArrayList<Map<String, Any?>>()
            while (r.next()) out.add((1..md.columnCount).associate { md.getColumnLabel(it) to r.getObject(it) })
            out
        }
    }
    @Synchronized override fun <T> transaccion(bloque: () -> T): T {
        val auto = c.autoCommit
        c.autoCommit = false
        try { val v = bloque(); c.commit(); return v } catch (e: Exception) { c.rollback(); throw e } finally { c.autoCommit = auto }
    }
}

class PlataformaPc(override val datos: File, private val web: File, private val assets: File) : Plataforma {
    override val bibliotecasNativas = System.getenv("NEXUS_LIBS") ?: ""
    override val esAndroid = false
    override fun abrirSql(fichero: File): Sql = SqlJdbc(fichero)
    override fun recurso(ruta: String): ByteArray? {
        val f = if (ruta.startsWith("web/")) File(web, ruta.removePrefix("web/")).takeIf { it.isFile } ?: File(assets, ruta) else File(assets, ruta)
        return if (f.isFile && f.canonicalPath.startsWith(web.canonicalPath) || f.canonicalPath.startsWith(assets.canonicalPath)) f.takeIf { it.isFile }?.readBytes() else null
    }
    override fun decodificarImagen(datos: ByteArray): Lienzo? = try {
        javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(datos))?.let { b ->
            Lienzo(b.width, b.height).also { l -> b.getRGB(0, 0, b.width, b.height, l.px, 0, b.width); for (i in l.px.indices) l.px[i] = l.px[i] and 0xFFFFFF } }
    } catch (_: Exception) { null }
    override fun jpeg(img: Lienzo, calidad: Int): ByteArray? {
        val b = java.awt.image.BufferedImage(img.w, img.h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        b.setRGB(0, 0, img.w, img.h, img.px, 0, img.w)
        val out = java.io.ByteArrayOutputStream()
        val w = javax.imageio.ImageIO.getImageWritersByFormatName("jpeg").next()
        val p = w.defaultWriteParam.apply { compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT; compressionQuality = calidad / 100f }
        javax.imageio.ImageIO.createImageOutputStream(out).use { s -> w.output = s; w.write(null, javax.imageio.IIOImage(b, null, null), p) }
        w.dispose(); return out.toByteArray()
    }
    override fun ubicacion(): Ubicacion? = System.getenv("NEXUS_POSICION")?.split(",")?.let { Ubicacion(it[0].toDouble(), it[1].toDouble(), 10.0, "prueba", System.currentTimeMillis() / 1000.0) }
}

/** java ... ai.agente.ia.pc.PrincipalKt <datos> <web> <assets> [puerto] */
fun main(args: Array<String>) {
    val n = Nucleo(PlataformaPc(File(args[0]), File(args[1]), File(args[2])))
    n.arrancar("127.0.0.1", args.getOrNull(3)?.toInt() ?: 8781)
    Runtime.getRuntime().addShutdownHook(Thread { n.parar() })
    Thread.currentThread().join()
}
