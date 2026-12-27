package ai.agente.ia.nucleo

import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Imagen sin modelo neuronal (nexus/media/scene.py e image.py): lienzo propio con poligonos, elipses, lineas gruesas,
 * desenfoque y codificador PNG, el compositor de escenas que dibuja lo que dice el prompt (hora, clima, lugar y
 * sujetos con su color y cantidad) y el arte abstracto de campo de flujo.
 */

typealias Rgb = IntArray   // [r, g, b]

fun rgb(r: Int, g: Int, b: Int): Rgb = intArrayOf(r, g, b)
fun mezcla(a: Rgb, b: Rgb, t: Double): Rgb = IntArray(3) { (a[it] + (b[it] - a[it]) * t).toInt() }
fun sombra(c: Rgb, f: Double): Rgb = IntArray(3) { (c[it] * f).toInt().coerceIn(0, 255) }

class Lienzo(val w: Int, val h: Int, fondo: Rgb = rgb(0, 0, 0)) {
    val px = IntArray(w * h) { (fondo[0] shl 16) or (fondo[1] shl 8) or fondo[2] }

    fun punto(x: Int, y: Int, c: Rgb) { if (x in 0 until w && y in 0 until h) px[y * w + x] = (c[0] shl 16) or (c[1] shl 8) or c[2] }

    private fun tramo(y: Int, x0: Double, x1: Double, c: Rgb) {
        if (y !in 0 until h) return
        val a = max(0, min(x0, x1).roundToInt()); val b = min(w - 1, max(x0, x1).roundToInt() - 1)
        val v = (c[0] shl 16) or (c[1] shl 8) or c[2]
        for (x in a..b) px[y * w + x] = v
    }

    /** Poligono relleno por lineas de barrido (regla par-impar). */
    fun poligono(pts: List<Pair<Double, Double>>, c: Rgb) {
        if (pts.size < 3) return
        val y0 = max(0, pts.minOf { it.second }.toInt()); val y1 = min(h - 1, pts.maxOf { it.second }.toInt() + 1)
        val xs = DoubleArray(pts.size)
        for (y in y0..y1) {
            val yc = y + 0.5; var n = 0
            for (i in pts.indices) {
                val (ax, ay) = pts[i]; val (bx, by) = pts[(i + 1) % pts.size]
                if ((ay <= yc && by > yc) || (by <= yc && ay > yc)) xs[n++] = ax + (yc - ay) / (by - ay) * (bx - ax)
            }
            xs.sort(0, n)
            var k = 0
            while (k + 1 < n) { tramo(y, xs[k], xs[k + 1], c); k += 2 }
        }
    }

    private fun caja(x0: Double, y0: Double, x1: Double, y1: Double) = doubleArrayOf(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))

    fun rect(x0: Double, y0: Double, x1: Double, y1: Double, c: Rgb) {
        val b = caja(x0, y0, x1, y1)
        for (y in max(0, b[1].roundToInt()) until min(h, b[3].roundToInt() + 1)) tramo(y, b[0], b[2] + 1, c)
    }

    fun elipse(x0: Double, y0: Double, x1: Double, y1: Double, c: Rgb) {
        val b = caja(x0, y0, x1, y1)
        val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2; val rx = (b[2] - b[0]) / 2; val ry = (b[3] - b[1]) / 2
        if (rx <= 0 || ry <= 0) return
        for (y in max(0, (cy - ry).toInt()) .. min(h - 1, (cy + ry).toInt())) {
            val dy = (y + 0.5 - cy) / ry; if (abs(dy) > 1) continue
            val dx = rx * sqrt(1 - dy * dy)
            tramo(y, cx - dx, cx + dx, c)
        }
    }

    fun anillo(x0: Double, y0: Double, x1: Double, y1: Double, c: Rgb, grosor: Double) {
        val b = caja(x0, y0, x1, y1)
        val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2; val rx = (b[2] - b[0]) / 2; val ry = (b[3] - b[1]) / 2
        val pasos = 180
        val pts = (0..pasos).map { k -> val a = 2 * PI * k / pasos; (cx + rx * cos(a)) to (cy + ry * sin(a)) }
        linea(pts, c, grosor)
    }

    /** Media elipse superior (chord 180-360 de PIL). */
    fun cuerda(x0: Double, y0: Double, x1: Double, y1: Double, c: Rgb) {
        val b = caja(x0, y0, x1, y1)
        val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2; val rx = (b[2] - b[0]) / 2; val ry = (b[3] - b[1]) / 2
        poligono((0..48).map { k -> val a = PI + PI * k / 48; (cx + rx * cos(a)) to (cy + ry * sin(a)) }, c)
    }

    fun rectRedondo(x0: Double, y0: Double, x1: Double, y1: Double, r0: Double, c: Rgb) {
        val b = caja(x0, y0, x1, y1)
        val r = min(r0, min((b[2] - b[0]) / 2, (b[3] - b[1]) / 2))
        rect(b[0] + r, b[1], b[2] - r, b[3], c); rect(b[0], b[1] + r, b[2], b[3] - r, c)
        for ((ex, ey) in listOf(b[0] + r to b[1] + r, b[2] - r to b[1] + r, b[0] + r to b[3] - r, b[2] - r to b[3] - r)) elipse(ex - r, ey - r, ex + r, ey + r, c)
    }

    /** Linea quebrada con grosor y uniones redondeadas. */
    fun linea(pts: List<Pair<Double, Double>>, c: Rgb, grosor: Double) {
        val g = max(1.0, grosor) / 2
        for (i in 0 until pts.size - 1) {
            val (ax, ay) = pts[i]; val (bx, by) = pts[i + 1]
            val l = sqrt((bx - ax).pow(2) + (by - ay).pow(2)); if (l < 1e-6) continue
            val nx = -(by - ay) / l * g; val ny = (bx - ax) / l * g
            poligono(listOf(ax + nx to ay + ny, bx + nx to by + ny, bx - nx to by - ny, ax - nx to ay - ny), c)
            if (g > 1.5) elipse(bx - g, by - g, bx + g, by + g, c)
        }
    }

    fun r(i: Int) = (px[i] shr 16) and 255
    fun g(i: Int) = (px[i] shr 8) and 255
    fun b(i: Int) = px[i] and 255

    /** Desenfoque aproximado a gaussiano con tres pasadas de caja (horizontal y vertical). */
    fun desenfocar(radio: Int): Lienzo {
        if (radio < 1) return this
        val canales = Array(3) { ch -> IntArray(w * h) { i -> (px[i] shr (16 - 8 * ch)) and 255 } }
        val tmp = IntArray(w * h)
        repeat(3) {
            for (c in canales) {
                for (y in 0 until h) { var s = 0; val o = y * w
                    for (x in -radio..radio) s += c[o + x.coerceIn(0, w - 1)]
                    for (x in 0 until w) { tmp[o + x] = s / (2 * radio + 1); s += c[o + (x + radio + 1).coerceAtMost(w - 1)] - c[o + (x - radio).coerceAtLeast(0)] } }
                for (x in 0 until w) { var s = 0
                    for (y in -radio..radio) s += tmp[y.coerceIn(0, h - 1) * w + x]
                    for (y in 0 until h) { c[y * w + x] = s / (2 * radio + 1); s += tmp[(y + radio + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - radio).coerceAtLeast(0) * w + x] } }
            }
        }
        val out = Lienzo(w, h)
        for (i in 0 until w * h) out.px[i] = (canales[0][i] shl 16) or (canales[1][i] shl 8) or canales[2][i]
        return out
    }

    /** Suma otra capa (resplandor). */
    fun sumar(o: Lienzo) { for (i in px.indices) px[i] = (min(255, r(i) + o.r(i)) shl 16) or (min(255, g(i) + o.g(i)) shl 8) or min(255, b(i) + o.b(i)) }

    fun fundir(c: Rgb, t: Double) { for (i in px.indices) px[i] = ((r(i) + (c[0] - r(i)) * t).toInt() shl 16) or ((g(i) + (c[1] - g(i)) * t).toInt() shl 8) or (b(i) + (c[2] - b(i)) * t).toInt() }

    /** Reduce a la mitad promediando 2x2 (se dibuja al doble para suavizar los bordes). */
    fun mitad(): Lienzo {
        val o = Lienzo(w / 2, h / 2)
        for (y in 0 until o.h) for (x in 0 until o.w) {
            val i = (2 * y) * w + 2 * x; val idx = listOf(i, i + 1, i + w, i + w + 1)
            o.px[y * o.w + x] = ((idx.sumOf { r(it) } / 4) shl 16) or ((idx.sumOf { g(it) } / 4) shl 8) or (idx.sumOf { b(it) } / 4)
        }
        return o
    }

    fun png(): ByteArray {
        val raw = ByteArray(h * (1 + w * 3))
        var k = 0
        for (y in 0 until h) { raw[k++] = 0; for (x in 0 until w) { val v = px[y * w + x]; raw[k++] = (v shr 16).toByte(); raw[k++] = (v shr 8).toByte(); raw[k++] = v.toByte() } }
        val def = Deflater(6); def.setInput(raw); def.finish()
        val comp = ByteArrayOutputStream(); val buf = ByteArray(65536)
        while (!def.finished()) comp.write(buf, 0, def.deflate(buf))
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        fun trozo(tipo: String, d: ByteArray) {
            val t = tipo.toByteArray()
            out.write(byteArrayOf((d.size ushr 24).toByte(), (d.size ushr 16).toByte(), (d.size ushr 8).toByte(), d.size.toByte()))
            out.write(t); out.write(d)
            val crc = CRC32(); crc.update(t); crc.update(d); val c = crc.value
            out.write(byteArrayOf((c ushr 24).toByte(), (c ushr 16).toByte(), (c ushr 8).toByte(), c.toByte()))
        }
        val ihdr = ByteArray(13).also { b -> listOf(w, h).forEachIndexed { j, v -> for (s in 0..3) b[j * 4 + s] = (v ushr (24 - 8 * s)).toByte() }; b[8] = 8; b[9] = 2 }
        trozo("IHDR", ihdr); trozo("IDAT", comp.toByteArray()); trozo("IEND", ByteArray(0))
        return out.toByteArray()
    }
}

object Escena {
    private fun c(r: Int, g: Int, b: Int) = rgb(r, g, b)
    val COLORES: Map<String, Rgb> = mapOf(
        "rojo" to c(210, 40, 45), "roja" to c(210, 40, 45), "red" to c(210, 40, 45), "azul" to c(40, 90, 210), "blue" to c(40, 90, 210),
        "verde" to c(40, 160, 70), "green" to c(40, 160, 70), "amarillo" to c(245, 205, 40), "amarilla" to c(245, 205, 40),
        "yellow" to c(245, 205, 40), "naranja" to c(245, 130, 30), "orange" to c(245, 130, 30), "morado" to c(130, 60, 190),
        "morada" to c(130, 60, 190), "purple" to c(130, 60, 190), "violeta" to c(150, 80, 210), "violet" to c(150, 80, 210),
        "rosa" to c(240, 110, 170), "pink" to c(240, 110, 170), "negro" to c(28, 28, 32), "negra" to c(28, 28, 32), "black" to c(28, 28, 32),
        "blanco" to c(240, 240, 235), "blanca" to c(240, 240, 235), "white" to c(240, 240, 235), "gris" to c(130, 130, 135),
        "gray" to c(130, 130, 135), "grey" to c(130, 130, 135), "marron" to c(120, 75, 40), "brown" to c(120, 75, 40),
        "dorado" to c(230, 185, 60), "dorada" to c(230, 185, 60), "gold" to c(230, 185, 60), "golden" to c(230, 185, 60),
        "plateado" to c(190, 195, 205), "plateada" to c(190, 195, 205), "silver" to c(190, 195, 205), "cian" to c(0, 200, 220),
        "cyan" to c(0, 200, 220), "turquesa" to c(30, 200, 190), "turquoise" to c(30, 200, 190))

    private fun grupo(cat: String, clave: String, vararg ws: String) = ws.map { it to (cat to clave) }
    val PALABRAS: Map<String, Pair<String, String>> = (
        grupo("time", "night", "noche", "night", "nocturno", "nocturna", "medianoche", "midnight") + grupo("sky", "moon", "luna", "moon") +
        grupo("time", "sunset", "atardecer", "sunset", "ocaso", "crepusculo", "dusk") + grupo("time", "sunrise", "amanecer", "sunrise", "alba", "dawn") +
        grupo("time", "day", "dia", "day", "mediodia", "soleado", "sunny") +
        grupo("weather", "rain", "lluvia", "rain", "lloviendo", "rainy") + grupo("weather", "snow", "nieve", "snow", "nevando", "snowy", "invierno", "winter") +
        grupo("weather", "fog", "niebla", "fog", "bruma", "mist", "foggy") + grupo("weather", "storm", "tormenta", "storm", "rayo", "lightning") +
        grupo("sky", "cloud", "nube", "cloud", "nublado", "cloudy") +
        grupo("place", "sea", "mar", "sea", "oceano", "ocean", "ola", "wave") + grupo("place", "beach", "playa", "beach", "costa", "coast", "arena") +
        grupo("place", "mountain", "montana", "mountain", "monte", "sierra", "pico", "peak", "volcan") +
        grupo("place", "forest", "bosque", "forest", "selva", "jungle", "woods") +
        grupo("place", "city", "ciudad", "city", "edificio", "building", "rascacielo", "skyscraper", "calle", "street", "urbano", "urban", "town") +
        grupo("place", "space", "espacio", "space", "galaxia", "galaxy", "universo", "universe", "nebulosa", "nebula", "cosmos") +
        grupo("place", "desert", "desierto", "desert", "duna", "dune") + grupo("place", "lake", "lago", "lake", "rio", "river", "estanque", "pond") +
        grupo("place", "garden", "jardin", "garden", "parque", "park") +
        grupo("place", "field", "campo", "field", "prado", "meadow", "pradera", "colina", "hill") +
        grupo("sky", "sun", "sol", "sun") + grupo("sky", "star", "estrella", "star", "estrellado", "starry") + grupo("sky", "planet", "planeta", "planet") +
        grupo("subj", "bird", "pajaro", "bird", "ave", "gaviota", "seagull") + grupo("subj", "rocket", "cohete", "rocket", "nave", "spaceship") +
        grupo("subj", "ufo", "ovni", "ufo") + grupo("subj", "cat", "gato", "gata", "gatito", "cat", "kitten") +
        grupo("subj", "dog", "perro", "perra", "perrito", "cachorro", "dog", "puppy") +
        grupo("subj", "house", "casa", "house", "cabana", "cabin", "hogar", "home") + grupo("subj", "castle", "castillo", "castle", "palacio", "palace") +
        grupo("subj", "tree", "arbol", "tree") + grupo("subj", "pine", "pino", "pine") +
        grupo("subj", "flower", "flor", "flower", "rosa_flor", "tulipan", "tulip", "girasol", "sunflower") +
        grupo("subj", "car", "coche", "car", "auto", "carro", "automovil") + grupo("subj", "boat", "barco", "boat", "velero", "sailboat", "ship", "barca") +
        grupo("subj", "fish", "pez", "peces", "fish") +
        grupo("subj", "person", "persona", "person", "gente", "people", "hombre", "man", "men", "mujer", "woman", "women", "chico", "chica") +
        grupo("subj", "child", "nino", "nina", "child", "children", "kid", "boy", "girl") + grupo("subj", "astronaut", "astronauta", "astronaut") +
        grupo("subj", "robot", "robot", "androide", "android") + grupo("subj", "lighthouse", "faro", "lighthouse") + grupo("subj", "heart", "corazon", "heart") +
        grupo("subj", "butterfly", "mariposa", "butterfly") + grupo("subj", "cactus", "cactus") + grupo("subj", "mushroom", "seta", "hongo", "mushroom") +
        grupo("subj", "horse", "caballo", "horse") + grupo("subj", "cow", "vaca", "cow") +
        grupo("style", "abstract", "abstracto", "abstract", "fractal", "patron", "pattern")).toMap()
    val NUMEROS = mapOf("un" to 1, "una" to 1, "uno" to 1, "a" to 1, "an" to 1, "one" to 1, "dos" to 2, "two" to 2, "tres" to 3, "three" to 3,
        "cuatro" to 4, "four" to 4, "cinco" to 5, "five" to 5, "varios" to 3, "varias" to 3, "several" to 3, "muchos" to 5, "muchas" to 5, "many" to 5,
        "some" to 3, "unos" to 2, "unas" to 2)
    val CIELO = setOf("bird", "rocket", "ufo", "butterfly"); val AGUA = setOf("boat", "fish")
    val COLOR_DEF: Map<String, Rgb> = mapOf("cat" to c(225, 135, 55), "dog" to c(165, 115, 70), "house" to c(232, 205, 165), "castle" to c(150, 150, 162),
        "tree" to c(45, 140, 60), "pine" to c(30, 110, 60), "flower" to c(230, 60, 90), "car" to c(200, 40, 40), "boat" to c(240, 240, 235),
        "fish" to c(250, 140, 30), "person" to c(60, 110, 200), "child" to c(240, 170, 40), "astronaut" to c(238, 238, 240),
        "robot" to c(175, 182, 195), "lighthouse" to c(240, 240, 235), "heart" to c(220, 40, 70), "butterfly" to c(250, 150, 40),
        "cactus" to c(60, 150, 70), "mushroom" to c(210, 40, 40), "horse" to c(130, 80, 45), "cow" to c(245, 245, 240),
        "bird" to c(40, 40, 50), "rocket" to c(235, 235, 240), "ufo" to c(170, 180, 195))
    val TAM = mapOf("house" to 0.30, "castle" to 0.36, "tree" to 0.34, "pine" to 0.36, "lighthouse" to 0.46, "person" to 0.24, "child" to 0.17,
        "astronaut" to 0.24, "robot" to 0.24, "cat" to 0.13, "dog" to 0.15, "horse" to 0.24, "cow" to 0.2, "car" to 0.13,
        "flower" to 0.12, "cactus" to 0.22, "mushroom" to 0.1, "heart" to 0.2, "boat" to 0.18, "fish" to 0.09, "bird" to 0.05,
        "rocket" to 0.22, "ufo" to 0.12, "butterfly" to 0.07)

    data class Sujeto(val tipo: String, val color: Rgb?, val n: Int)
    class Analisis(var hora: String?, val clima: MutableList<String>, val lugares: MutableList<String>, val cielo: MutableList<String>,
                   val sujetos: MutableList<Sujeto>, val colores: MutableList<Rgb>, var abstracto: Boolean)

    private fun buscar(t: String): Pair<String, String>? = listOfNotNull(t, if (t.endsWith("s")) t.dropLast(1) else null, if (t.endsWith("es")) t.dropLast(2) else null)
        .firstNotNullOfOrNull { PALABRAS[it] }
    private fun color(t: String): Rgb? = COLORES[t] ?: if (t.endsWith("s")) COLORES[t.dropLast(1)] else null
    fun tokens(p: String) = Regex("[a-z0-9]+").findAll(Texto.normalizar(p)).map { it.value }.toList()

    fun analizar(prompt: String): Analisis {
        val tk = tokens(prompt)
        val e = Analisis(null, ArrayList(), ArrayList(), ArrayList(), ArrayList(), ArrayList(), false)
        tk.forEachIndexed { i, t ->
            color(t)?.let { e.colores.add(it) }
            val hit = if (t in setOf("rosa", "rosas") && i > 0 && tk[i - 1] in setOf("una", "unas", "las", "la", "de", "con") && !(i + 1 < tk.size && tk[i + 1] in PALABRAS))
                PALABRAS["rosa_flor"] else buscar(t)
            hit ?: return@forEachIndexed
            val (cat, clave) = hit
            when (cat) {
                "time" -> if (e.hora == null) e.hora = clave
                "weather" -> e.clima.add(clave)
                "place" -> if (clave !in e.lugares) e.lugares.add(clave)
                "sky" -> if (clave !in e.cielo) e.cielo.add(clave)
                "style" -> e.abstracto = true
                else -> {
                    var col: Rgb? = null
                    for (j in listOf(i + 1, i - 1, i + 2, i - 2)) if (j in tk.indices && color(tk[j]) != null && !(j > i && buscar(tk[j - 1]) != null && j - 1 != i)) { col = color(tk[j]); break }
                    var n = 1; var hallado = false
                    for (j in listOf(i - 1, i - 2)) {
                        if (j in tk.indices && tk[j] in NUMEROS) { n = NUMEROS[tk[j]]!!; hallado = true; break }
                        if (j in tk.indices && tk[j].all { it.isDigit() }) { n = min(tk[j].toInt(), 6); hallado = true; break }
                    }
                    if (!hallado && t.endsWith("s") && t !in PALABRAS) n = 2
                    if (clave in setOf("person", "child") && t in setOf("gente", "people", "children")) n = max(n, 3)
                    e.sujetos.add(Sujeto(clave, col, n))
                }
            }
        }
        if (e.hora == null) e.hora = if ("moon" in e.cielo || "star" in e.cielo || "space" in e.lugares) "night" else "day"
        return e
    }

    fun entendido(p: String): Boolean { val s = analizar(p); return s.lugares.isNotEmpty() || s.sujetos.isNotEmpty() || s.cielo.isNotEmpty() || s.clima.isNotEmpty() ||
        tokens(p).any { buscar(it)?.first == "time" } }

    val CIELOS = mapOf("day" to listOf(c(70, 140, 225), c(170, 210, 245)), "sunset" to listOf(c(55, 45, 115), c(230, 105, 85), c(255, 190, 110)),
        "sunrise" to listOf(c(110, 140, 215), c(250, 175, 150), c(255, 215, 160)), "night" to listOf(c(6, 8, 28), c(30, 36, 85)),
        "storm" to listOf(c(55, 60, 72), c(105, 110, 125)), "space" to listOf(c(2, 2, 10), c(14, 10, 34)))
    val LUZ = mapOf("day" to 1.0, "sunrise" to 0.85, "sunset" to 0.75, "night" to 0.42, "storm" to 0.62, "space" to 0.8)

    fun componer(prompt: String, semilla: Int, tam: Int = 512): Lienzo {
        val e = analizar(prompt)
        val clave = "${e.lugares}|${e.hora}|${e.clima}|${e.cielo}"
        val crc = CRC32().apply { update(clave.toByteArray()) }.value.toInt()
        return Pintor(e, crc xor semilla, tam).pintar()
    }

    private class Pintor(val e: Analisis, semilla: Int, tam: Int) {
        val W = tam * 2
        val rng = Random(semilla.toLong())
        val lugar = e.lugares.firstOrNull() ?: if (e.sujetos.any { it.tipo == "flower" }) "garden" else "field"
        val modo = if (lugar == "space") "space" else if ("storm" in e.clima) "storm" else e.hora!!
        val luz = LUZ[modo]!!
        val H = if (lugar == "space") W else (W * if (lugar in setOf("sea", "beach", "lake")) 0.55 else 0.62).toInt()
        val d = Lienzo(W, W); val g = Lienzo(W, W)
        var orilla = H to H
        val Wd = W.toDouble(); val Hd = H.toDouble()

        fun u(a: Double, b: Double) = a + rng.nextDouble() * (b - a)
        fun lit(c: Rgb): Rgb { val s = sombra(c, luz); return if (modo == "night") mezcla(s, rgb(20, 30, 70), 0.25) else s }
        fun pt(x: Double, y: Double) = x to y

        fun cielo() {
            val st = CIELOS[modo]!!
            val tinte = e.colores.firstOrNull() ?: rgb(110, 60, 200)
            val cx = u(0.3, 0.7); val cy = u(0.3, 0.7)
            for (y in 0 until W) {
                val t = y / (W - 1.0)
                val col = if (st.size == 2) mezcla(st[0], st[1], t) else if (t < 0.5) mezcla(st[0], st[1], t * 2) else mezcla(st[1], st[2], t * 2 - 1)
                for (x in 0 until W) {
                    if (modo == "space") {
                        val xx = x / Wd; val yy = y / Wd
                        val nb = exp(-(((xx - cx) * 1.6).pow(2) + ((yy - cy) * 2.6).pow(2)) * 3) * (0.6 + 0.4 * sin(xx * 9 + yy * 5))
                        d.px[y * W + x] = (((col[0] + nb * tinte[0] * 0.55).toInt().coerceIn(0, 255)) shl 16) or
                            (((col[1] + nb * tinte[1] * 0.55).toInt().coerceIn(0, 255)) shl 8) or (col[2] + nb * tinte[2] * 0.55).toInt().coerceIn(0, 255)
                    } else d.px[y * W + x] = (col[0] shl 16) or (col[1] shl 8) or col[2]
                }
            }
        }
        fun estrellas(n: Int) = repeat(n) { val x = u(0.0, Wd); val y = u(0.0, Hd * 0.9); val r = u(1.0, 3.2); d.elipse(x - r, y - r, x + r, y + r, rgb(255, 255, 235)) }
        fun sol(x: Double, y: Double, r: Double) {
            val col = when (modo) { "sunset" -> rgb(255, 150, 70); "sunrise" -> rgb(255, 200, 120); else -> rgb(255, 230, 120) }
            g.elipse(x - r * 2.2, y - r * 2.2, x + r * 2.2, y + r * 2.2, sombra(col, 0.55)); d.elipse(x - r, y - r, x + r, y + r, col)
        }
        fun luna(x: Double, y: Double, r: Double) {
            g.elipse(x - r * 2, y - r * 2, x + r * 2, y + r * 2, rgb(70, 80, 110)); d.elipse(x - r, y - r, x + r, y + r, rgb(245, 242, 220))
            for ((dx, dy, rr) in listOf(Triple(-0.3, -0.2, 0.18), Triple(0.25, 0.15, 0.12), Triple(-0.05, 0.35, 0.1))) {
                val cx = x + dx * r; val cy = y + dy * r; d.elipse(cx - rr * r, cy - rr * r, cx + rr * r, cy + rr * r, rgb(215, 212, 195)) }
        }
        fun nube(x: Double, y: Double, s: Double) {
            val col = if (modo != "storm") lit(rgb(245, 245, 250)) else rgb(85, 88, 100)
            for ((dx, dy, r) in listOf(Triple(0.0, 0.0, 0.5), Triple(0.45, 0.1, 0.38), Triple(-0.45, 0.12, 0.36), Triple(0.2, -0.25, 0.4), Triple(-0.2, -0.2, 0.32))) {
                val cx = x + dx * s; val cy = y + dy * s; val rr = r * s; d.elipse(cx - rr, cy - rr, cx + rr, cy + rr, col) }
        }
        fun planeta(x: Double, y: Double, r: Double) {
            val base = e.colores.lastOrNull() ?: rgb(220, 150, 90)
            g.elipse(x - r * 1.5, y - r * 1.5, x + r * 1.5, y + r * 1.5, sombra(base, 0.35)); d.elipse(x - r, y - r, x + r, y + r, base)
            for (k in 0 until 3) { val yy = y - r * 0.5 + k * r * 0.45; val w = sqrt(max(r * r - (yy - y).pow(2), 0.0))
                d.linea(listOf(pt(x - w * 0.95, yy), pt(x + w * 0.95, yy)), sombra(base, 0.8), r * 0.12) }
            d.anillo(x - r * 1.8, y - r * 0.35, x + r * 1.8, y + r * 0.35, rgb(235, 225, 200), max(2.0, r * 0.08))
        }
        fun colinas(base: Double, col: Rgb, amp: Double) {
            val ph = u(0.0, 6.3)
            val pts = (0..W step 12).map { x -> pt(x.toDouble(), base - (sin(x / Wd * 5 + ph) * 0.5 + 0.5) * amp * Wd) }
            d.poligono(pts + listOf(pt(Wd, Wd), pt(0.0, Wd)), col)
        }
        fun suelo() {
            val nieve = "snow" in e.clima
            if (lugar == "space") return
            if (lugar in setOf("sea", "beach", "lake")) {
                val agua = lit(if (lugar != "lake") rgb(30, 110, 175) else rgb(50, 120, 150))
                val fondo = if (lugar == "sea") Hd else Hd + (Wd - Hd) * if (lugar == "beach") 0.45 else 0.55
                if (lugar == "lake") colinas(Hd - Wd * 0.06, lit(rgb(60, 130, 60)), 0.03)
                d.rect(0.0, Hd, Wd, Wd, agua)
                for (k in 0 until 40) { val y = Hd + (k / 40.0).pow(1.5) * (Wd - Hd); val x = u(-50.0, Wd); val w = 20 + (y - Hd) * 0.4
                    d.linea(listOf(pt(x, y), pt(x + w, y)), sombra(agua, 1.35), max(2.0, (y - Hd) * 0.02 + 2)) }
                if (lugar == "beach") {
                    val arena = lit(if (!nieve) rgb(235, 210, 150) else rgb(240, 240, 245))
                    val pts = listOf(pt(0.0, fondo)) + (0..W step 16).map { x -> pt(x.toDouble(), fondo + sin(x / Wd * 6 + 1) * Wd * 0.02) }
                    d.poligono(pts + listOf(pt(Wd, Wd), pt(0.0, Wd)), arena); d.linea(pts, rgb(250, 250, 245), 6.0)
                }
                orilla = H to fondo.toInt(); return
            }
            when (lugar) {
                "mountain" -> {
                    for ((capa, sp) in listOf(0.7 to 4, 1.0 to 3).withIndex()) {
                        val (tono, picos) = sp
                        val pts = ArrayList<Pair<Double, Double>>(); pts.add(pt(0.0, Hd))
                        for (k in 0..picos * 2) { val x = k * Wd / (picos * 2); val alto = if (k % 2 == 1) u(0.28, 0.42) else u(0.08, 0.16)
                            pts.add(pt(x, Hd - alto * Wd * (1.15 - capa * 0.25))) }
                        pts.add(pt(Wd, Hd))
                        d.poligono(pts, lit(sombra(rgb(110, 112, 130), tono)))
                        var k = 1
                        while (k < pts.size - 1) { val (x0, y0) = pts[k - 1]; val (x1, y1) = pts[k]; val (x2, y2) = pts[k + 1]; val f = 0.28
                            d.poligono(listOf(pt(x1, y1), pt(x1 + (x2 - x1) * f, y1 + (y2 - y1) * f), pt(x1 + (x0 - x1) * f, y1 + (y0 - y1) * f)), lit(rgb(245, 245, 250))); k += 2 }
                    }
                    colinas(Hd, lit(if (nieve) rgb(240, 240, 245) else rgb(70, 135, 65)), 0.02)
                }
                "desert" -> { colinas(Hd - Wd * 0.04, lit(rgb(215, 170, 100)), 0.05); colinas(Hd + Wd * 0.08, lit(rgb(235, 195, 120)), 0.04) }
                "city" -> {
                    var x = -10.0
                    while (x < Wd) {
                        val w = u(0.07, 0.14) * Wd; val h = u(0.18, 0.5) * Wd
                        d.rect(x, Hd - h, x + w, Hd, lit(sombra(rgb(80, 90, 115), u(0.8, 1.2))))
                        val luces = modo in setOf("night", "sunset", "storm")
                        var wy = Hd - h + 12
                        while (wy < Hd - 10) { var wx = x + 8
                            while (wx < x + w - 10) { val on = luces && rng.nextDouble() < 0.55
                                d.rect(wx, wy, wx + 9, wy + 12, if (on) rgb(255, 215, 120) else lit(rgb(150, 175, 205)))
                                if (on) g.rect(wx - 4, wy - 4, wx + 13, wy + 16, rgb(90, 70, 30)); wx += 18 }
                            wy += 22 }
                        x += w + u(2.0, 10.0)
                    }
                    d.rect(0.0, Hd, Wd, Wd, lit(if (!nieve) rgb(60, 62, 70) else rgb(225, 228, 235)))
                    for (k in 0 until 6) { val xx = k * Wd / 6 + 20; d.rect(xx, Hd + (Wd - Hd) * 0.55, xx + Wd / 14, Hd + (Wd - Hd) * 0.58, lit(rgb(230, 220, 150))) }
                }
                else -> {
                    val verde = if (nieve) rgb(240, 240, 245) else if (lugar != "garden") rgb(75, 150, 60) else rgb(70, 160, 70)
                    colinas(Hd - Wd * 0.05, lit(sombra(verde, 0.8)), 0.04); colinas(Hd, lit(verde), 0.025)
                    if (lugar == "garden") { val cols = e.colores.ifEmpty { listOf(rgb(230, 60, 90), rgb(250, 200, 40), rgb(150, 80, 210), rgb(245, 245, 240)) }
                        for (k in 0 until 18) flor(u(0.0, Wd), Hd + (Wd - Hd) * u(0.15, 0.95), Wd * u(0.05, 0.08), cols[k % cols.size]) }
                    if (lugar == "forest") for (k in 0 until 14) pino((k + u(-0.3, 0.3)) * Wd / 13, Hd + u(-0.02, 0.03) * Wd, Wd * u(0.22, 0.32), sombra(rgb(30, 110, 60), u(0.7, 1.0)))
                }
            }
        }
        // ------------------------------------------------------------ sujetos
        fun pino(x: Double, y: Double, h: Double, c0: Rgb? = null) {
            val col = lit(c0 ?: rgb(30, 110, 60))
            d.rect(x - h * 0.04, y - h * 0.2, x + h * 0.04, y, lit(rgb(90, 60, 35)))
            for (k in 0 until 3) { val top = y - h * (1 - k * 0.22); val w = h * (0.22 + k * 0.08)
                d.poligono(listOf(pt(x, top), pt(x - w, top + h * 0.45), pt(x + w, top + h * 0.45)), sombra(col, 1 - k * 0.08)) }
            if ("snow" in e.clima) d.poligono(listOf(pt(x, y - h), pt(x - h * 0.1, y - h * 0.82), pt(x + h * 0.1, y - h * 0.82)), rgb(250, 250, 255))
        }
        fun arbol(x: Double, y: Double, h: Double, col: Rgb) {
            d.rect(x - h * 0.06, y - h * 0.5, x + h * 0.06, y, lit(rgb(100, 65, 35)))
            for ((dx, dy, r) in listOf(Triple(0.0, -0.72, 0.3), Triple(-0.2, -0.55, 0.22), Triple(0.2, -0.55, 0.22), Triple(0.0, -0.92, 0.2))) {
                val cx = x + dx * h; val cy = y + dy * h; val rr = r * h; d.elipse(cx - rr, cy - rr, cx + rr, cy + rr, lit(col)) }
        }
        fun casa(x: Double, y: Double, h: Double, col: Rgb) {
            val w = h * 1.1
            d.rect(x - w / 2, y - h * 0.6, x + w / 2, y, lit(col))
            d.poligono(listOf(pt(x - w * 0.62, y - h * 0.58), pt(x, y - h), pt(x + w * 0.62, y - h * 0.58)), lit(rgb(165, 55, 45)))
            d.rect(x - w * 0.1, y - h * 0.3, x + w * 0.1, y, lit(rgb(110, 70, 40)))
            val noche = modo in setOf("night", "sunset", "storm")
            val win = if (noche) rgb(255, 215, 120) else lit(rgb(160, 200, 235))
            for (wx in listOf(x - w * 0.32, x + w * 0.2)) { d.rect(wx, y - h * 0.45, wx + w * 0.13, y - h * 0.32, win)
                if (noche) g.rect(wx - 8, y - h * 0.45 - 8, wx + w * 0.13 + 8, y - h * 0.32 + 8, rgb(110, 80, 30)) }
        }
        fun castillo(x: Double, y: Double, h: Double, col: Rgb) {
            val c = lit(col); val w = h * 1.2
            d.rect(x - w / 2, y - h * 0.55, x + w / 2, y, c)
            for (tx in listOf(x - w / 2, x + w / 2 - w * 0.22, x - w * 0.11)) {
                val th = if (tx == x - w * 0.11) h else h * 0.8
                d.rect(tx, y - th, tx + w * 0.22, y, sombra(c, 0.92))
                for (k in 0 until 3) { val bx = tx + k * w * 0.08; d.rect(bx, y - th - h * 0.06, bx + w * 0.05, y - th, sombra(c, 0.92)) }
                d.poligono(listOf(pt(tx - 4, y - th - h * 0.06), pt(tx + w * 0.11, y - th - h * 0.3), pt(tx + w * 0.22 + 4, y - th - h * 0.06)), lit(rgb(60, 70, 150)))
            }
            d.cuerda(x - w * 0.1, y - h * 0.32, x + w * 0.1, y + h * 0.05, lit(rgb(60, 40, 30))); d.rect(x - w * 0.1, y - h * 0.14, x + w * 0.1, y, lit(rgb(60, 40, 30)))
        }
        fun faro(x: Double, y: Double, h: Double, col: Rgb) {
            val w0 = h * 0.16; val w1 = h * 0.1
            d.poligono(listOf(pt(x - w0, y), pt(x - w1, y - h * 0.8), pt(x + w1, y - h * 0.8), pt(x + w0, y)), lit(col))
            for (k in listOf(0.2, 0.5)) { val yy = y - h * k; val ww = w0 - (w0 - w1) * k
                d.poligono(listOf(pt(x - ww, yy), pt(x - ww * 0.95, yy - h * 0.12), pt(x + ww * 0.95, yy - h * 0.12), pt(x + ww, yy)), lit(rgb(200, 40, 40))) }
            d.rect(x - w1, y - h * 0.92, x + w1, y - h * 0.8, rgb(255, 225, 120))
            d.poligono(listOf(pt(x - w1 * 1.2, y - h * 0.92), pt(x, y - h), pt(x + w1 * 1.2, y - h * 0.92)), lit(rgb(60, 60, 70)))
            if (modo in setOf("night", "storm", "sunset")) {
                g.poligono(listOf(pt(x, y - h * 0.86), pt(x + Wd, y - h * 1.05), pt(x + Wd, y - h * 0.65)), rgb(90, 80, 40))
                g.elipse(x - h * 0.15, y - h, x + h * 0.15, y - h * 0.72, rgb(160, 140, 60))
            }
        }
        fun gato(x: Double, y: Double, h: Double, col: Rgb) {
            val c = lit(col)
            d.elipse(x - h * 0.45, y - h * 0.55, x + h * 0.35, y, c)
            d.linea(listOf(pt(x + h * 0.3, y - h * 0.15), pt(x + h * 0.6, y - h * 0.35), pt(x + h * 0.55, y - h * 0.7)), c, max(3.0, h * 0.09))
            val hx = x - h * 0.35; val hy = y - h * 0.7; val r = h * 0.25
            d.elipse(hx - r, hy - r, hx + r, hy + r, c)
            for (s in listOf(-1, 1)) {
                d.poligono(listOf(pt(hx + s * r * 0.9, hy - r * 0.2), pt(hx + s * r * 0.75, hy - r * 1.45), pt(hx + s * r * 0.15, hy - r * 0.75)), c)
                val ex = hx + s * r * 0.4
                d.elipse(ex - r * 0.16, hy - r * 0.2, ex + r * 0.16, hy + r * 0.12, rgb(120, 220, 90)); d.elipse(ex - r * 0.05, hy - r * 0.16, ex + r * 0.05, hy + r * 0.08, rgb(10, 10, 10))
            }
        }
        fun perro(x: Double, y: Double, h: Double, col: Rgb) {
            val c = lit(col)
            d.rectRedondo(x - h * 0.45, y - h * 0.62, x + h * 0.35, y - h * 0.28, h * 0.15, c)
            for (lx in listOf(-0.38, -0.2, 0.12, 0.28)) d.rect(x + lx * h, y - h * 0.35, x + lx * h + h * 0.09, y, c)
            d.linea(listOf(pt(x + h * 0.33, y - h * 0.55), pt(x + h * 0.55, y - h * 0.8)), c, max(3.0, h * 0.07))
            val hx = x - h * 0.5; val hy = y - h * 0.8; val r = h * 0.22
            d.elipse(hx - r, hy - r, hx + r, hy + r, c); d.elipse(hx - r * 1.5, hy - r * 0.1, hx - r * 0.4, hy + r * 0.6, c)
            d.elipse(hx + r * 0.2, hy - r * 0.6, hx + r * 0.75, hy + r * 0.9, sombra(c, 0.7))
            d.elipse(hx - r * 0.35, hy - r * 0.35, hx - r * 0.1, hy - r * 0.1, rgb(15, 15, 15)); d.elipse(hx - r * 1.6, hy - r * 0.05, hx - r * 1.25, hy + r * 0.25, rgb(15, 15, 15))
        }
        fun caballo(x: Double, y: Double, h: Double, col: Rgb, vaca: Boolean) {
            val c = lit(col)
            d.elipse(x - h * 0.5, y - h * 0.75, x + h * 0.45, y - h * 0.35, c)
            for (lx in listOf(-0.42, -0.28, 0.2, 0.33)) d.rect(x + lx * h, y - h * 0.45, x + lx * h + h * 0.08, y, c)
            if (vaca) {
                for ((sx, sy) in listOf(-0.2 to -0.6, 0.15 to -0.5)) d.elipse(x + sx * h, y + sy * h, x + sx * h + h * 0.18, y + sy * h + h * 0.12, rgb(30, 30, 30))
                d.elipse(x - h * 0.75, y - h * 0.8, x - h * 0.45, y - h * 0.5, c); d.elipse(x - h * 0.8, y - h * 0.65, x - h * 0.55, y - h * 0.48, lit(rgb(240, 170, 170)))
                return
            }
            d.poligono(listOf(pt(x - h * 0.4, y - h * 0.68), pt(x - h * 0.55, y - h * 1.05), pt(x - h * 0.42, y - h * 1.1), pt(x - h * 0.25, y - h * 0.7)), c)
            d.poligono(listOf(pt(x - h * 0.55, y - h * 1.05), pt(x - h * 0.82, y - h * 0.9), pt(x - h * 0.78, y - h * 0.82), pt(x - h * 0.48, y - h * 0.9)), c)
            d.linea(listOf(pt(x - h * 0.43, y - h * 1.08), pt(x - h * 0.25, y - h * 0.75)), sombra(c, 0.5), max(3.0, h * 0.05))
            d.linea(listOf(pt(x + h * 0.45, y - h * 0.65), pt(x + h * 0.58, y - h * 0.3)), sombra(c, 0.5), max(3.0, h * 0.05))
        }
        fun persona(x: Double, y: Double, h: Double, col: Rgb, casco: Boolean = false) {
            val piel = lit(rgb(230, 185, 150)); val c = lit(col)
            val pierna = if (!casco) lit(rgb(50, 55, 80)) else c
            d.rect(x - h * 0.12, y - h * 0.38, x - h * 0.03, y, pierna); d.rect(x + h * 0.03, y - h * 0.38, x + h * 0.12, y, pierna)
            d.rectRedondo(x - h * 0.17, y - h * 0.75, x + h * 0.17, y - h * 0.35, h * 0.06, c)
            d.linea(listOf(pt(x - h * 0.16, y - h * 0.7), pt(x - h * 0.28, y - h * 0.42)), c, max(3.0, h * 0.07))
            d.linea(listOf(pt(x + h * 0.16, y - h * 0.7), pt(x + h * 0.28, y - h * 0.42)), c, max(3.0, h * 0.07))
            val r = h * 0.12
            if (casco) {
                d.elipse(x - r * 1.4, y - h * 0.9 - r * 1.4, x + r * 1.4, y - h * 0.9 + r * 1.4, c)
                d.elipse(x - r, y - h * 0.9 - r * 0.7, x + r, y - h * 0.9 + r * 0.7, rgb(40, 60, 110))
                d.rect(x + h * 0.15, y - h * 0.72, x + h * 0.25, y - h * 0.45, sombra(c, 0.85)); return
            }
            d.elipse(x - r, y - h * 0.88 - r, x + r, y - h * 0.88 + r, piel)
            d.cuerda(x - r * 1.05, y - h * 0.88 - r * 1.1, x + r * 1.05, y - h * 0.88 + r * 0.6, lit(rgb(70, 45, 30)))
        }
        fun robot(x: Double, y: Double, h: Double, col: Rgb) {
            val c = lit(col)
            d.rect(x - h * 0.13, y - h * 0.3, x - h * 0.04, y, sombra(c, 0.8)); d.rect(x + h * 0.04, y - h * 0.3, x + h * 0.13, y, sombra(c, 0.8))
            d.rectRedondo(x - h * 0.22, y - h * 0.68, x + h * 0.22, y - h * 0.28, h * 0.04, c)
            d.rect(x - h * 0.08, y - h * 0.58, x + h * 0.08, y - h * 0.45, rgb(80, 200, 240))
            for (s in listOf(-1, 1)) d.rect(x + s * h * 0.22, y - h * 0.65, x + s * h * 0.3, y - h * 0.38, sombra(c, 0.85))
            d.rectRedondo(x - h * 0.15, y - h * 0.92, x + h * 0.15, y - h * 0.7, h * 0.03, c)
            for (s in listOf(-1, 1)) { val ex = x + s * h * 0.07
                d.elipse(ex - h * 0.035, y - h * 0.85, ex + h * 0.035, y - h * 0.78, rgb(90, 230, 255)); g.elipse(ex - h * 0.07, y - h * 0.88, ex + h * 0.07, y - h * 0.75, rgb(30, 100, 130)) }
            d.linea(listOf(pt(x, y - h * 0.92), pt(x, y - h)), c, max(2.0, h * 0.02)); d.elipse(x - h * 0.03, y - h * 1.03, x + h * 0.03, y - h * 0.97, rgb(240, 60, 60))
        }
        fun coche(x: Double, y: Double, h: Double, col: Rgb) {
            val c = lit(col); val w = h * 2.4
            d.rectRedondo(x - w / 2, y - h * 0.75, x + w / 2, y - h * 0.2, h * 0.15, c)
            d.poligono(listOf(pt(x - w * 0.28, y - h * 0.72), pt(x - w * 0.16, y - h * 1.15), pt(x + w * 0.2, y - h * 1.15), pt(x + w * 0.32, y - h * 0.72)), c)
            d.poligono(listOf(pt(x - w * 0.22, y - h * 0.75), pt(x - w * 0.13, y - h * 1.07), pt(x + w * 0.17, y - h * 1.07), pt(x + w * 0.26, y - h * 0.75)), lit(rgb(170, 210, 235)))
            for (wx in listOf(x - w * 0.3, x + w * 0.3)) { d.elipse(wx - h * 0.25, y - h * 0.45, wx + h * 0.25, y + h * 0.05, rgb(25, 25, 28)); d.elipse(wx - h * 0.1, y - h * 0.3, wx + h * 0.1, y - h * 0.1, rgb(170, 170, 175)) }
            if (modo in setOf("night", "storm")) g.poligono(listOf(pt(x - w / 2, y - h * 0.55), pt(x - w * 1.3, y - h * 0.9), pt(x - w * 1.3, y)), rgb(110, 100, 50))
        }
        fun flor(x: Double, y: Double, h: Double, col: Rgb) {
            d.linea(listOf(pt(x, y), pt(x, y - h * 0.7)), lit(rgb(50, 140, 50)), max(2.0, h * 0.06))
            d.elipse(x, y - h * 0.4, x + h * 0.25, y - h * 0.3, lit(rgb(50, 140, 50)))
            val cx = x; val cy = y - h * 0.78; val r = h * 0.13
            for (k in 0 until 6) { val a = k * PI / 3; val px = cx + cos(a) * r * 1.3; val py = cy + sin(a) * r * 1.3; d.elipse(px - r, py - r, px + r, py + r, lit(col)) }
            d.elipse(cx - r * 0.8, cy - r * 0.8, cx + r * 0.8, cy + r * 0.8, lit(rgb(250, 210, 60)))
        }
        fun cactus(x: Double, y: Double, h: Double, col: Rgb) {
            val c = lit(col); val w = h * 0.1
            d.rectRedondo(x - w, y - h, x + w, y, w, c)
            d.rectRedondo(x - w * 3.2, y - h * 0.7, x - w * 1.6, y - h * 0.35, w * 0.8, c); d.rect(x - w * 3.2, y - h * 0.45, x - w * 0.5, y - h * 0.35, c)
            d.rectRedondo(x + w * 1.6, y - h * 0.8, x + w * 3.2, y - h * 0.45, w * 0.8, c); d.rect(x + w * 0.5, y - h * 0.55, x + w * 3.2, y - h * 0.45, c)
        }
        fun seta(x: Double, y: Double, h: Double, col: Rgb) {
            d.rect(x - h * 0.12, y - h * 0.55, x + h * 0.12, y, lit(rgb(240, 230, 210)))
            d.cuerda(x - h * 0.45, y - h * 1.0, x + h * 0.45, y - h * 0.2, lit(col))
            for ((dx, dy) in listOf(-0.2 to -0.75, 0.12 to -0.82, 0.25 to -0.67)) d.elipse(x + dx * h - h * 0.05, y + dy * h - h * 0.05, x + dx * h + h * 0.05, y + dy * h + h * 0.05, rgb(250, 250, 245))
        }
        fun corazon(x: Double, y: Double, h: Double, col: Rgb) {
            val c = if (modo != "night") lit(col) else col; val r = h * 0.27
            g.elipse(x - h * 0.6, y - h * 1.1, x + h * 0.6, y + h * 0.1, sombra(col, 0.4))
            d.elipse(x - 2 * r, y - h * 0.9, x, y - h * 0.9 + 2 * r, c); d.elipse(x, y - h * 0.9, x + 2 * r, y - h * 0.9 + 2 * r, c)
            d.poligono(listOf(pt(x - 2 * r + 2, y - h * 0.9 + r * 1.3), pt(x + 2 * r - 2, y - h * 0.9 + r * 1.3), pt(x, y)), c)
        }
        fun barco(x: Double, y: Double, h: Double, col: Rgb) {
            d.poligono(listOf(pt(x - h * 0.6, y - h * 0.22), pt(x + h * 0.6, y - h * 0.22), pt(x + h * 0.42, y), pt(x - h * 0.42, y)), lit(rgb(120, 70, 40)))
            d.linea(listOf(pt(x, y - h * 0.22), pt(x, y - h * 1.1)), lit(rgb(90, 60, 35)), max(2.0, h * 0.04))
            d.poligono(listOf(pt(x + h * 0.03, y - h * 1.05), pt(x + h * 0.03, y - h * 0.3), pt(x + h * 0.5, y - h * 0.3)), lit(col))
            d.poligono(listOf(pt(x - h * 0.03, y - h * 0.9), pt(x - h * 0.03, y - h * 0.32), pt(x - h * 0.38, y - h * 0.32)), sombra(lit(col), 0.9))
        }
        fun pez(x: Double, y: Double, h: Double, col: Rgb) {
            val c = lit(col)
            d.elipse(x - h * 0.6, y - h * 0.3, x + h * 0.4, y + h * 0.3, c)
            d.poligono(listOf(pt(x + h * 0.3, y), pt(x + h * 0.75, y - h * 0.35), pt(x + h * 0.75, y + h * 0.35)), c)
            d.elipse(x - h * 0.42, y - h * 0.1, x - h * 0.28, y + h * 0.04, rgb(15, 15, 15))
        }
        fun pajaro(x: Double, y: Double, h: Double, col: Rgb) {
            val c = if (modo == "day") col else sombra(col, 0.5)
            d.linea(listOf(pt(x - h, y - h * 0.4), pt(x - h * 0.4, y - h * 0.5), pt(x, y)), c, max(3.0, h * 0.15))
            d.linea(listOf(pt(x, y), pt(x + h * 0.4, y - h * 0.5), pt(x + h, y - h * 0.4)), c, max(3.0, h * 0.15))
        }
        fun mariposa(x: Double, y: Double, h: Double, col: Rgb) {
            val c = if (modo != "night") lit(col) else col
            for (s in listOf(-1, 1)) { d.elipse(x, y - h * 0.55, x + s * h * 0.6, y + h * 0.05, c); d.elipse(x, y, x + s * h * 0.45, y + h * 0.4, sombra(c, 0.8)) }
            d.linea(listOf(pt(x, y - h * 0.5), pt(x, y + h * 0.4)), rgb(30, 30, 30), max(2.0, h * 0.08))
        }
        fun cohete(x: Double, y: Double, h: Double, col: Rgb) {
            val c = if (modo != "space") lit(col) else col; val w = h * 0.16
            g.poligono(listOf(pt(x - w, y), pt(x + w, y), pt(x, y + h * 0.7)), rgb(160, 90, 20))
            d.poligono(listOf(pt(x - w * 0.7, y), pt(x + w * 0.7, y), pt(x, y + h * 0.45)), rgb(255, 170, 40))
            d.rectRedondo(x - w, y - h * 0.75, x + w, y, w * 0.5, c)
            d.poligono(listOf(pt(x - w, y - h * 0.72), pt(x, y - h), pt(x + w, y - h * 0.72)), rgb(210, 40, 45))
            for (s in listOf(-1, 1)) d.poligono(listOf(pt(x + s * w, y - h * 0.25), pt(x + s * w * 2, y + h * 0.02), pt(x + s * w, y)), rgb(210, 40, 45))
            d.elipse(x - w * 0.5, y - h * 0.58, x + w * 0.5, y - h * 0.58 + w, rgb(80, 170, 230))
        }
        fun ovni(x: Double, y: Double, h: Double, col: Rgb) {
            g.poligono(listOf(pt(x - h * 0.3, y), pt(x + h * 0.3, y), pt(x + h * 0.8, y + h * 3), pt(x - h * 0.8, y + h * 3)), rgb(60, 110, 70))
            d.elipse(x - h * 0.35, y - h * 0.55, x + h * 0.35, y + h * 0.05, rgb(150, 220, 240)); d.elipse(x - h, y - h * 0.25, x + h, y + h * 0.25, col)
            for (k in 0 until 5) { val lx = x - h * 0.7 + k * h * 0.35; d.elipse(lx - h * 0.06, y - h * 0.05, lx + h * 0.06, y + h * 0.07, rgb(255, 230, 90)) }
        }
        fun sujeto(t: String, x: Double, y: Double, h: Double, col: Rgb) = when (t) {
            "cat" -> gato(x, y, h, col); "dog" -> perro(x, y, h, col); "house" -> casa(x, y, h, col); "castle" -> castillo(x, y, h, col)
            "tree" -> arbol(x, y, h, col); "pine" -> pino(x, y, h, col); "flower" -> flor(x, y, h, col); "car" -> coche(x, y, h, col)
            "boat" -> barco(x, y, h, col); "fish" -> pez(x, y, h, col); "person", "child" -> persona(x, y, h, col); "astronaut" -> persona(x, y, h, col, true)
            "robot" -> robot(x, y, h, col); "lighthouse" -> faro(x, y, h, col); "heart" -> corazon(x, y, h, col); "cactus" -> cactus(x, y, h, col)
            "mushroom" -> seta(x, y, h, col); "bird" -> pajaro(x, y, h, col); "rocket" -> cohete(x, y, h, col); "ufo" -> ovni(x, y, h, col)
            "butterfly" -> mariposa(x, y, h, col); "horse" -> caballo(x, y, h, col, false); "cow" -> caballo(x, y, h, col, true); else -> {}
        }
        fun sombraSuelo(x: Double, y: Double, h: Double, t: String) {
            if (modo in setOf("night", "space") || t in setOf("fish", "boat")) return
            val w = h * if (t !in setOf("car", "castle", "house")) 0.7 else 1.3
            val m = Lienzo(W, W); m.elipse(x - w * 0.5, y - h * 0.04, x + w * 0.5, y + h * 0.05, rgb(90, 90, 90))
            val bm = m.desenfocar(3)
            for (i in d.px.indices) { val a = bm.r(i); if (a > 0) { val f = 1 - a / 255.0
                d.px[i] = ((d.r(i) * f).toInt() shl 16) or ((d.g(i) * f).toInt() shl 8) or (d.b(i) * f).toInt() } }
        }
        fun tiempo() {
            if ("rain" in e.clima || "storm" in e.clima) repeat(500) { val x = u(-40.0, Wd); val y = u(0.0, Wd); d.linea(listOf(pt(x, y), pt(x + 8, y + 34)), rgb(175, 190, 215), 2.0) }
            if ("storm" in e.clima) { var x = u(0.2, 0.8) * Wd; var y = Wd * 0.12; val pts = arrayListOf(pt(x, y))
                repeat(6) { x += u(-40.0, 40.0); y += Wd * 0.06; pts.add(pt(x, y)) }
                g.linea(pts, rgb(160, 160, 220), 14.0); d.linea(pts, rgb(250, 250, 255), 5.0) }
            if ("snow" in e.clima) repeat(350) { val x = u(0.0, Wd); val y = u(0.0, Wd); val r = u(2.0, 6.0); d.elipse(x - r, y - r, x + r, y + r, rgb(250, 250, 255)) }
        }

        fun pintar(): Lienzo {
            cielo()
            if (modo in setOf("night", "space") || "star" in e.cielo) estrellas(if (modo == "space") 260 else 120)
            val cx = Wd * u(0.62, 0.82); val top = min(Hd, Wd * 0.62)
            when {
                "moon" in e.cielo || (modo == "night" && "sun" !in e.cielo) -> luna(cx, top * u(0.22, 0.32), Wd * 0.07)
                modo in setOf("sunset", "sunrise") -> sol(cx, Hd - Wd * 0.06, Wd * 0.09)
                "sun" in e.cielo || (modo == "day" && "cloud" !in e.cielo && "rain" !in e.clima) -> sol(cx, top * 0.25, Wd * 0.065)
            }
            if ("planet" in e.cielo || modo == "space") planeta(Wd * u(0.25, 0.4), Wd * u(0.3, 0.45), Wd * 0.13)
            if ("cloud" in e.cielo || modo == "storm" || "rain" in e.clima) repeat(if (modo == "storm" || "rain" in e.clima) 5 else 3) { nube(u(0.0, Wd), u(0.08, 0.3) * Wd, Wd * u(0.12, 0.2)) }
            else if (modo == "day") repeat(2) { nube(u(0.0, Wd * 0.5), u(0.1, 0.25) * Wd, Wd * u(0.07, 0.1)) }
            suelo()
            var items = e.sujetos.flatMap { s -> List(max(1, min(s.n, 6))) { s } }
            if (items.isEmpty() && lugar in setOf("field", "garden") && e.cielo.isEmpty()) items = List(2) { Sujeto("tree", null, 1) }
            val conAgua = lugar in setOf("sea", "beach", "lake")
            val tierra = items.filter { it.tipo !in CIELO && !(it.tipo in AGUA && conAgua) }.sortedByDescending { TAM[it.tipo] ?: 0.2 }
            val agua = items.filter { it.tipo in AGUA && conAgua }
            val vuelan = items.filter { it.tipo in CIELO }
            var suelo = if (!conAgua) Hd else orilla.second.toDouble()
            if (lugar == "sea" && tierra.isNotEmpty()) { suelo = Hd + (Wd - Hd) * 0.55; d.elipse(Wd * 0.05, suelo - Wd * 0.04, Wd * 0.95, suelo + Wd * 0.1, lit(rgb(205, 185, 135))) }
            val n = tierra.size
            tierra.forEachIndexed { k, s ->
                val hueco = (k + 0.5) / n
                val x = Wd * (0.12 + 0.76 * hueco) + u(-0.04, 0.04) * Wd
                val y = if (n > 1) suelo + (Wd - suelo) * (0.25 + 0.5 * ((k * 0.37) % 1)) else suelo + (Wd - suelo) * 0.45
                val base = TAM[s.tipo] ?: 0.2
                val h = Wd * base * (if (n == 1) (if (base < 0.2) 1.6 else 1.15) else 1.0) * u(0.92, 1.08)
                var col = s.color ?: COLOR_DEF[s.tipo] ?: rgb(200, 200, 200)
                if (s.tipo in setOf("flower", "tree") && s.color == null && e.colores.isNotEmpty()) col = e.colores[k % e.colores.size]
                sombraSuelo(x, y, h, s.tipo); sujeto(s.tipo, x, y, h, col)
            }
            agua.forEachIndexed { k, s ->
                val y = if (s.tipo == "boat") Hd + (Wd - Hd) * (0.2 + 0.25 * (k % 2)) else Hd + (Wd - Hd) * u(0.5, 0.9)
                sujeto(s.tipo, Wd * (0.2 + 0.6 * (k + 0.5) / agua.size), y, Wd * TAM[s.tipo]!!, s.color ?: COLOR_DEF[s.tipo]!!)
            }
            vuelan.forEachIndexed { k, s -> sujeto(s.tipo, Wd * (0.15 + 0.7 * (k + 0.5) / vuelan.size) + u(-30.0, 30.0), Wd * u(0.12, 0.35), Wd * TAM[s.tipo]!!, s.color ?: COLOR_DEF[s.tipo]!!) }
            tiempo()
            // resplandor a un cuarto de tamano (mas barato) y se suma
            val gq = g.mitad().mitad().desenfocar(maxOf(1, W / 160))
            for (y in 0 until W) for (x in 0 until W) { val i = y * W + x; val j = min(gq.h - 1, y / 4) * gq.w + min(gq.w - 1, x / 4)
                d.px[i] = (min(255, d.r(i) + gq.r(j)) shl 16) or (min(255, d.g(i) + gq.g(j)) shl 8) or min(255, d.b(i) + gq.b(j)) }
            if ("fog" in e.clima) d.fundir(rgb(200, 205, 212), 0.35)
            return d.mitad()
        }
    }

    /** Arte abstracto determinista (campo de flujo con la paleta del prompt): solo si se pide algo abstracto. */
    fun procedural(prompt: String, semilla: Int, tam: Int = 512): Lienzo {
        val rng = Random((CRC32().apply { update(prompt.toByteArray()) }.value.toInt() xor semilla).toLong())
        val bajo = Texto.normalizar(prompt)
        val paleta = COLORES.filterKeys { it in bajo }.values.toList().ifEmpty { List(3) { rgb(40 + rng.nextInt(215), 40 + rng.nextInt(215), 40 + rng.nextInt(215)) } }
        val img = Lienzo(tam, tam, sombra(paleta[0], 0.12)); val glow = Lienzo(tam, tam)
        val f = 1.5 + rng.nextDouble() * 3; val f0 = rng.nextDouble() * 6.28; val f1 = rng.nextDouble() * 6.28
        for (i in 0 until 260) {
            var x = rng.nextDouble() * tam; var y = rng.nextDouble() * tam
            val col = paleta[i % paleta.size]; val pts = arrayListOf(x to y)
            repeat(20 + rng.nextInt(50)) { val a = sin(x / tam * f * 3.1 + f0) * 3 + cos(y / tam * f * 3.1 + f1) * 3; x += cos(a) * 4; y += sin(a) * 4; pts.add(x to y) }
            img.linea(pts, col, 1.0); glow.linea(pts, col, 3.0)
        }
        repeat(3 + rng.nextInt(5)) { val cx = rng.nextDouble() * tam; val cy = rng.nextDouble() * tam; val r = tam * (0.03 + rng.nextDouble() * 0.09)
            glow.anillo(cx - r, cy - r, cx + r, cy + r, paleta.last(), 2.0) }
        img.sumar(glow.desenfocar(4))
        return img
    }
}
