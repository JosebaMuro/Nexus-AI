package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Avatares animados con formato Muse (port de nexus/avatares_muse.py y avatares_render.py): un avatar por agente,
 * con su imagen fija y un clip en bucle por estado. En el movil no hay Pillow ni ffmpeg: el retrato y sus clips se
 * dibujan en SVG (el mismo personaje, fotograma a fotograma, con SMIL), y los avatares de imagen se animan con
 * transformaciones SVG sobre la imagen. Los paquetes importados (mp4, webm, gif, webp) se sirven tal cual.
 */

/** Dibujo del retrato en SVG con unidades de 0 a 100 (las mismas que _Lienzo en avatares_render.py). */
object Retrato {
    const val FPS = 8
    const val DUR = 4.0
    val PIELES = listOf("#f6d3b5", "#eebe96", "#dba57c", "#c08458", "#93603f", "#f3c9a6", "#704a30")
    val PELOS = listOf("#2a1c14", "#5b3620", "#9a5b2a", "#d8b060", "#1d1d24", "#8c2f1e", "#bdb7af", "#4a3466", "#d9773a")
    val PANTALONES = listOf("#3b4a6b", "#2f3542", "#5c4a3a", "#44544a", "#5d4f6e", "#283a52")
    val OJOS = listOf("#5a3a22", "#3d6d9a", "#4f7a46", "#7a5a2e", "#6b7680", "#2e2018")
    val PEINADOS = mapOf("mujer" to listOf(1, 4, 4, 5, 2, 1), "hombre" to listOf(0, 3, 0, 2, 5, 3))
    val CONJUNTOS = listOf("camiseta", "camisa", "americana", "jersey", "sudadera", "polo")

    // ------------------------------------------------------------ colores
    fun rgb(h: String): IntArray {
        var s = h.trimStart('#')
        if (s.length == 3) s = s.map { "$it$it" }.joinToString("")
        val n = s.take(6).toIntOrNull(16) ?: 0x00F0FF
        return intArrayOf((n shr 16) and 255, (n shr 8) and 255, n and 255)
    }
    fun hex(c: IntArray) = "#" + c.take(3).joinToString("") { "%02x".format(it.coerceIn(0, 255)) }
    fun mezcla(a: String, b: String, t: Double): String {
        val x = rgb(a); val y = rgb(b)
        return hex(IntArray(3) { (x[it] + (y[it] - x[it]) * t).roundToInt() })
    }
    fun tono(h: String, f: Double) = mezcla(h, if (f >= 0) "#ffffff" else "#000000", abs(f))
    private fun esHex(v: String) = v.trimStart('#').let { (it.length == 3 || it.length == 6) && it.all { c -> c in "0123456789abcdefABCDEF" } }

    // ------------------------------------------------------------ azar estable (FNV-1a y mulberry32, como lounge.js)
    fun hash(s: String): Long {
        var h = 2166136261L
        for (ch in s) { h = h xor ch.code.toLong(); h = (h * 16777619L) and 0xFFFFFFFFL }
        return h
    }

    class Rng(seed: Long) {
        private var s = seed and 0xFFFFFFFFL
        private val M = 0xFFFFFFFFL
        fun sig(): Double {
            s = (s + 0x6D2B79F5L) and M
            var t = s
            t = ((t xor (t ushr 15)) * (1L or t)) and M
            t = ((t + (((t xor (t ushr 7)) * (61L or t)) and M)) and M) xor t
            return ((t xor (t ushr 14)) and M).toDouble() / 4294967296.0
        }
        fun <T> elegir(l: List<T>): T = l[(sig() * l.size).toInt() % l.size]
    }

    fun aspectoPorDefecto(semilla: String, color: String = "#00f0ff", sexo: String = ""): JSONObject {
        val r = Rng(hash(semilla))
        val sx = if (sexo == "mujer" || sexo == "hombre") sexo else if (hash("$semilla#sexo") % 2 == 1L) "mujer" else "hombre"
        val fem = sx == "mujer"
        val conjunto = (r.sig() * 6).toInt()
        val piel = r.elegir(PIELES); val pelo = r.elegir(PELOS)
        val peinado = Rng(hash(semilla) xor 0x2F9L).elegir(PEINADOS.getValue(sx))
        val pantalon = r.elegir(PANTALONES)
        val ropa = if (conjunto == 2) mezcla(color, "#2b2f3a", 0.62) else mezcla(color, "#8d93a0", 0.28)
        val ojos = r.elegir(OJOS)
        val gafas = r.sig() < 0.2
        val barba = (!fem) && r.sig() < 0.32
        val pendientes = r.sig() < (if (fem) 0.7 else 0.08)
        val corbata = conjunto == 2 && r.sig() < 0.55
        return jo("sexo" to sx, "piel" to piel, "pelo" to pelo, "peinado" to peinado, "pantalon" to pantalon, "ropa" to ropa,
            "conjunto" to CONJUNTOS[conjunto], "ojos" to ojos, "gafas" to gafas, "barba" to barba, "pendientes" to pendientes,
            "corbata" to corbata, "fondo" to color)
    }

    fun normalizar(a: JSONObject?, base: JSONObject? = null): JSONObject {
        val out = JSONObject((base ?: aspectoPorDefecto("avatar")).toString())
        val x = a ?: JSONObject()
        for (k in listOf("piel", "pelo", "pantalon", "ropa", "ojos", "fondo")) {
            val v = x.optString(k, "")
            if (v.isNotEmpty() && esHex(v)) out.put(k, hex(rgb(v)))
        }
        if (x.optString("sexo") in setOf("mujer", "hombre")) out.put("sexo", x.optString("sexo"))
        if (x.has("peinado")) x.optString("peinado").toDoubleOrNull()?.let { out.put("peinado", it.toInt().coerceIn(0, 5)) }
        if (x.optString("conjunto") in CONJUNTOS) out.put("conjunto", x.optString("conjunto"))
        for (k in listOf("gafas", "barba", "pendientes", "corbata")) if (x.has(k)) out.put(k, x.optBoolean(k, x.optString(k) == "true"))
        return out
    }

    // ------------------------------------------------------------ movimiento
    private fun suave(e0: Double, e1: Double, x: Double): Double { val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
    private fun parpadeo(t: Double, vararg veces: Double): Double {
        var o = 1.0
        for (c in veces) { val d = abs(t - c); if (d < 0.09) o = min(o, suave(0.0, 0.09, d)) }
        return o
    }
    private fun habla(t: Double, nivel: Double): Double {
        val s = abs(sin(2 * PI * 3.7 * t)) * 0.6 + abs(sin(2 * PI * 5.3 * t + 1.3)) * 0.4
        val pausa = suave(0.15, 0.35, abs(sin(2 * PI * 0.45 * t + 0.4)))
        return nivel * s * pausa
    }

    class Pose(var ojos: Double, var boca: Double = 0.0, var sonrisa: Double = 0.15, var mirada: Double = 0.0, var miradaY: Double = 0.0,
               var ceja: Double = 0.0, var dx: Double = 0.0, var dy: Double = 0.0, var giro: Double = 0.0, var respira: Double = 0.0)

    fun pose(estado: String, t: Double, dur: Double = DUR): Pose {
        val w = 2 * PI / dur
        val p = Pose(ojos = parpadeo(t, 0.9, dur * 0.62, dur * 0.62 + 0.28), respira = sin(w * t))
        when (estado) {
            "waking" -> {
                p.ojos = if (t < 1.6) suave(0.2, 0.9, t) else parpadeo(t, 1.9)
                p.dy = 6 * (1 - suave(0.0, 1.2, t)); p.giro = 0.06 * (1 - suave(0.0, 1.2, t))
                p.sonrisa = 0.15 + 0.35 * suave(1.1, 1.5, t) * (1 - suave(2.6, 3.4, t))
                p.ceja = 0.4 * suave(0.8, 1.2, t) * (1 - suave(2.0, 2.6, t))
            }
            "working" -> {
                p.ojos = parpadeo(t, 0.55, 1.6, 3.1); p.boca = habla(t, 0.55); p.mirada = 0.55 * sin(w * t); p.miradaY = -0.25
                p.giro = 0.07 * sin(w * t + 0.6); p.dx = 1.2 * sin(w * t); p.ceja = 0.25
            }
            "waiting_for_subagents" -> {
                p.ojos = parpadeo(t, 1.1, 2.4); p.mirada = 0.8 * sin(w * t); p.miradaY = -0.5; p.giro = -0.05 * sin(w * t); p.ceja = 0.3
            }
            "making_something" -> {
                p.ojos = parpadeo(t, 0.7, 1.9, 3.3); p.boca = habla(t, 0.25); p.miradaY = 0.45
                p.dy = 2.2 * max(0.0, sin(2 * w * t)); p.sonrisa = 0.3
            }
            "milestone_level_up" -> {
                p.ojos = parpadeo(t, 1.8)
                p.sonrisa = 0.25 + 0.75 * suave(0.05, 0.35, t) * (1 - suave(dur - 0.8, dur - 0.1, t))
                p.boca = 0.45 * suave(0.05, 0.3, t) * (1 - suave(1.4, 1.9, t))
                p.giro = 0.08 * sin(2 * w * t); p.dx = 2.5 * sin(2 * w * t); p.ceja = 0.5 * (1 - suave(1.2, 2.0, t))
            }
            else -> { p.mirada = 0.2 * sin(w * t * 0.5 + 1); p.giro = 0.025 * sin(w * t) }
        }
        return p
    }

    // ------------------------------------------------------------ primitivas SVG
    private class Svg {
        val sb = StringBuilder()
        private fun f(v: Double) = if (abs(v - v.roundToInt()) < 1e-3) v.roundToInt().toString() else "%.2f".format(java.util.Locale.ROOT, v)
        private fun op(a: Double) = if (a < 1) " fill-opacity=\"${f(a)}\"" else ""
        fun elipse(cx: Double, cy: Double, rx: Double, ry: Double, c: String, a: Double = 1.0) {
            if (rx <= 0 || ry <= 0) return
            sb.append("<ellipse cx=\"${f(cx)}\" cy=\"${f(cy)}\" rx=\"${f(rx)}\" ry=\"${f(ry)}\" fill=\"$c\"${op(a)}/>")
        }
        fun rect(x0: Double, y0: Double, x1: Double, y1: Double, c: String, r: Double = 0.0, a: Double = 1.0) =
            sb.append("<rect x=\"${f(x0)}\" y=\"${f(y0)}\" width=\"${f(x1 - x0)}\" height=\"${f(y1 - y0)}\"${if (r > 0) " rx=\"${f(r)}\"" else ""} fill=\"$c\"${op(a)}/>")
        fun marco(x0: Double, y0: Double, x1: Double, y1: Double, c: String, r: Double, ancho: Double) =
            sb.append("<rect x=\"${f(x0)}\" y=\"${f(y0)}\" width=\"${f(x1 - x0)}\" height=\"${f(y1 - y0)}\" rx=\"${f(r)}\" fill=\"none\" stroke=\"$c\" stroke-width=\"${f(ancho)}\"/>")
        fun poli(pts: List<Pair<Double, Double>>, c: String, a: Double = 1.0) =
            sb.append("<polygon points=\"${pts.joinToString(" ") { "${f(it.first)},${f(it.second)}" }}\" fill=\"$c\"${op(a)}/>")
        fun linea(pts: List<Pair<Double, Double>>, c: String, ancho: Double) =
            sb.append("<polyline points=\"${pts.joinToString(" ") { "${f(it.first)},${f(it.second)}" }}\" fill=\"none\" stroke=\"$c\" stroke-width=\"${f(ancho)}\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>")
        private fun camino(cx: Double, cy: Double, rx: Double, ry: Double, a0: Double, a1: Double): String {
            var fin = a1; while (fin <= a0) fin += 360.0
            val r0 = Math.toRadians(a0); val r1 = Math.toRadians(fin)
            val grande = if (fin - a0 > 180) 1 else 0
            return "M${f(cx + rx * cos(r0))},${f(cy + ry * sin(r0))} A${f(rx)},${f(ry)} 0 $grande 1 ${f(cx + rx * cos(r1))},${f(cy + ry * sin(r1))}"
        }
        fun arco(cx: Double, cy: Double, rx: Double, ry: Double, a0: Double, a1: Double, c: String, ancho: Double) {
            if (rx <= 0 || ry <= 0) return
            sb.append("<path d=\"${camino(cx, cy, rx, ry, a0, a1)}\" fill=\"none\" stroke=\"$c\" stroke-width=\"${f(ancho)}\"/>")
        }
        fun cuerda(cx: Double, cy: Double, rx: Double, ry: Double, a0: Double, a1: Double, c: String) =
            sb.append("<path d=\"${camino(cx, cy, rx, ry, a0, a1)} Z\" fill=\"$c\"/>")
        fun abrir(t: String) = sb.append(t)
    }

    private fun cuerpo(L: Svg, a: JSONObject, dy: Double, dx: Double) {
        val top = a.optString("ropa"); val piel = a.optString("piel")
        val conj = a.optString("conjunto", "camiseta")
        val oy = 62 + dy
        fun p(x: Double, y: Double) = (x + dx) to y
        L.rect(44.5 + dx, 50 + dy * 0.5, 55.5 + dx, oy + 6, tono(piel, -0.1), r = 3.0)
        L.rect(13 + dx, oy, 87 + dx, 130.0, tono(top, -0.12), r = 20.0)
        L.rect(15 + dx, oy + 1, 80 + dx, 130.0, top, r = 19.0)
        L.elipse(30 + dx, oy + 12, 12.0, 7.0, tono(top, 0.16), a = 0.5)
        when (conj) {
            "americana" -> {
                L.poli(listOf(p(41.0, oy), p(59.0, oy), p(50.0, oy + 22)), "#eef1f5")
                L.poli(listOf(p(37.0, oy), p(45.0, oy), p(50.0, oy + 24), p(44.0, oy + 30)), tono(top, -0.25))
                L.poli(listOf(p(63.0, oy), p(55.0, oy), p(50.0, oy + 24), p(56.0, oy + 30)), tono(top, -0.25))
                L.poli(listOf(p(44.5, oy), p(50.0, oy + 6), p(55.5, oy)), piel)
                if (a.optBoolean("corbata")) L.poli(listOf(p(48.6, oy + 5), p(51.4, oy + 5), p(52.4, oy + 20), p(50.0, oy + 23), p(47.6, oy + 20)),
                    mezcla(a.optString("fondo", top), "#7a1f2b", 0.5))
            }
            "camisa", "polo" -> {
                L.poli(listOf(p(44.0, oy - 1), p(50.0, oy + 7), p(56.0, oy - 1)), piel)
                val col = if (conj == "camisa") tono(top, 0.55) else tono(top, -0.15)
                L.poli(listOf(p(43.0, oy - 2), p(50.0, oy + 7), p(44.0, oy + 9), p(39.0, oy + 1)), col)
                L.poli(listOf(p(57.0, oy - 2), p(50.0, oy + 7), p(56.0, oy + 9), p(61.0, oy + 1)), col)
                for (i in 0 until 3) L.elipse(50 + dx, oy + 13 + i * 7, 0.8, 0.8, tono(top, -0.35))
            }
            "jersey" -> {
                L.poli(listOf(p(42.0, oy - 1), p(58.0, oy - 1), p(50.0, oy + 11)), tono(top, -0.22))
                L.poli(listOf(p(44.0, oy - 1), p(56.0, oy - 1), p(50.0, oy + 8)), piel)
            }
            "sudadera" -> {
                L.rect(34 + dx, oy - 4, 66 + dx, oy + 6, tono(top, -0.2), r = 6.0)
                L.elipse(50 + dx, oy + 1, 6.0, 4.0, piel)
                L.linea(listOf(p(46.0, oy + 5), p(45.0, oy + 18)), tono(top, 0.4), 0.7)
                L.linea(listOf(p(54.0, oy + 5), p(55.0, oy + 18)), tono(top, 0.4), 0.7)
            }
            else -> { L.elipse(50 + dx, oy, 7.0, 4.2, tono(top, -0.18)); L.elipse(50 + dx, oy - 0.6, 5.8, 3.2, piel) }
        }
    }

    private fun peloDetras(L: Svg, a: JSONObject) {
        val pelo = a.optString("pelo")
        when (a.optInt("peinado", 0)) {
            1 -> L.rect(30.0, 28.0, 70.0, 62.0, tono(pelo, -0.1), r = 8.0)
            4 -> L.rect(29.5, 30.0, 70.5, 84.0, tono(pelo, -0.1), r = 12.0)
            5 -> L.elipse(50.0, 36.0, 23.0, 22.0, tono(pelo, -0.1))
        }
    }

    private fun peloDelante(L: Svg, a: JSONObject, st: Int, cx: Double, cy: Double) {
        val pelo = a.optString("pelo"); val piel = a.optString("piel")
        fun gorro(raya: Double) {
            L.elipse(cx, cy - 5.5, 17.9, 16.2, pelo)
            L.elipse(cx + raya * 0.45, cy + 3.2, 14.6, 12.6, piel)
            L.elipse(cx - 5 + raya * 0.3, cy - 4, 6.0, 4.0, tono(piel, 0.14), a = 0.45)
        }
        when (st) {
            0 -> { gorro(2.0); for (sd in listOf(-1, 1)) L.rect(cx + sd * 15.6 - 1.4, cy - 4, cx + sd * 15.6 + 1.4, cy + 3, pelo, r = 1.0) }
            1 -> { gorro(0.0); L.rect(cx - 19, cy - 6, cx - 14.6, cy + 20, pelo, r = 2.0); L.rect(cx + 14.6, cy - 6, cx + 19, cy + 20, pelo, r = 2.0) }
            2 -> { gorro(-3.0); L.elipse(cx, cy - 21, 6.6, 6.2, pelo); L.elipse(cx - 1.6, cy - 23, 2.4, 1.4, tono(pelo, 0.2), a = 0.5) }
            3 -> {
                gorro(3.0)
                for (i in -2..2) {
                    val alto = 25.5 + (if (i % 2 != 0) 0.0 else 2.5)
                    L.poli(listOf((cx + i * 6.4 - 4.2) to (cy - 14), (cx + i * 7.2) to (cy - alto), (cx + i * 6.4 + 4.2) to (cy - 14)), pelo)
                }
            }
            4 -> { gorro(-5.0); L.rect(cx - 19.4, cy - 6, cx - 14.8, cy + 32, pelo, r = 2.0); L.rect(cx + 14.8, cy - 6, cx + 19.4, cy + 32, pelo, r = 2.0) }
            else -> {
                for (i in 0 until 9) {
                    val ang = PI * (1.02 + 0.96 * i / 8)
                    L.elipse(cx + cos(ang) * 16.5, cy - 4 + sin(ang) * 17.5, 5.2, 5.2, pelo)
                }
                gorro(0.0)
            }
        }
        L.elipse(cx - 6.5, cy - 14.5, 5.8, 2.0, "#ffffff", a = 0.16)
    }

    private fun cabeza(L: Svg, a: JSONObject, p: Pose) {
        val piel = a.optString("piel"); val st = a.optInt("peinado", 0)
        val fem = a.optString("sexo") == "mujer"
        val cx = 50.0; val cy = 40.0
        peloDetras(L, a)
        for (sd in listOf(-1, 1)) {
            L.elipse(cx + sd * 16.6, cy + 2, 3.3, 4.8, tono(piel, -0.08))
            L.elipse(cx + sd * 16.9, cy + 2, 1.4, 2.6, tono(piel, -0.22))
            if (a.optBoolean("pendientes")) L.elipse(cx + sd * 16.8, cy + 7.6, 1.1, 1.1, "#f0cc5c")
        }
        L.elipse(cx, cy, 16.5, 18.5, tono(piel, -0.1))
        L.elipse(cx - 0.6, cy - 0.8, 15.6, 17.6, piel)
        L.elipse(cx - 5, cy - 7, 7.0, 6.0, tono(piel, 0.14), a = 0.55)
        peloDelante(L, a, st, cx, cy)
        for (sd in listOf(-1, 1)) L.elipse(cx + sd * 9.5, cy + 7, 3.6, 2.2, "#e8838a", a = 0.18 + 0.12 * p.sonrisa)
        val op = p.ojos.coerceIn(0.0, 1.0)
        val mx = p.mirada * 1.2; val my = p.miradaY * 0.8
        for (sd in listOf(-1, 1)) {
            val ex = cx + sd * 6.6; val ey = cy + 1
            if (op > 0.12) {
                L.elipse(ex, ey, 3.5, 2.7 * op, "#fbfbfb")
                L.elipse(ex + mx, ey + my, 2.1, 2.1 * min(1.0, op * 1.2), a.optString("ojos"))
                L.elipse(ex + mx, ey + my, 1.0, 1.0 * min(1.0, op * 1.2), "#14100e")
                L.elipse(ex + mx - 0.7, ey + my - 0.7, 0.55, 0.55, "#ffffff")
                L.arco(ex, ey, 3.6, 2.8 * op, 190.0, 350.0, tono(piel, -0.45), 0.55)
                if (fem) L.linea(listOf((ex + sd * 3.2) to (ey - 1.4 * op), (ex + sd * 4.4) to (ey - 2.4 * op)), "#1d1512", 0.45)
            } else L.arco(ex, ey - 0.6, 3.4, 1.6, 20.0, 160.0, tono(piel, -0.45), 0.6)
            val by = cy - 4.6 - p.ceja * 1.6
            val fino = if (fem) 0.35 else 0.6
            L.poli(listOf((ex - sd * 3.4) to (by + 0.5), (ex + sd * 3.4) to (by + 0.2), (ex + sd * 3.0) to (by - fino), (ex - sd * 3.0) to (by - fino * 0.6)),
                tono(a.optString("pelo"), -0.05))
        }
        if (a.optBoolean("gafas")) {
            for (sd in listOf(-1, 1)) { val ex = cx + sd * 6.6; L.marco(ex - 4.6, cy - 2.3, ex + 4.6, cy + 4.1, "#1f1b1d", 1.6, 0.7) }
            L.arco(cx, cy, 2.0, 1.2, 200.0, 340.0, "#1f1b1d", 0.7)
        }
        L.arco(cx + 0.4, cy + 5.4, 1.6, 1.4, 300.0, 80.0, tono(piel, -0.3), 0.6)
        L.elipse(cx - 1.1, cy + 7.2, 0.6, 0.4, tono(piel, -0.32))
        L.elipse(cx + 1.3, cy + 7.2, 0.6, 0.4, tono(piel, -0.32))
        val labio = mezcla(piel, if (fem) "#c23a58" else "#b5485a", if (fem) 0.62 else 0.36)
        val by = cy + 11.2; val bw = 4.4 + p.sonrisa * 1.6
        val ab = p.boca.coerceIn(0.0, 1.0)
        if (a.optBoolean("barba")) {
            L.cuerda(cx, cy + 2, 16.2, 17.0, 15.0, 165.0, a.optString("pelo"))
            L.elipse(cx, by + 0.6, bw + 1.6, 2.4 + 2.6 * ab, piel)
        }
        if (ab > 0.06) {
            L.elipse(cx, by + 0.6, bw * 0.78, 0.6 + 2.6 * ab, "#5a1d22")
            L.elipse(cx, by + 0.6 + 1.6 * ab, bw * 0.5, 0.5 + 0.9 * ab, "#d36a73")
            L.arco(cx, by + 0.6, bw * 0.82, 0.9 + 2.6 * ab, 180.0, 360.0, labio, 0.9)
        } else {
            val curva = 0.6 + 2.2 * p.sonrisa
            L.arco(cx, by - curva * 0.6, bw, curva, 15.0, 165.0, labio, 1.0)
        }
    }

    private fun defs(fondo: String, sinFondo: Boolean = false) =
        "<defs><linearGradient id=\"g\" x1=\"0\" y1=\"0\" x2=\"0\" y2=\"1\"><stop offset=\"0\" stop-color=\"${tono(fondo, 0.78)}\"/>" +
            "<stop offset=\"1\" stop-color=\"${tono(fondo, 0.42)}\"/></linearGradient>" +
            "<radialGradient id=\"v\" cx=\"0.5\" cy=\"0.4\" r=\"0.75\"><stop offset=\"0.55\" stop-color=\"#000\" stop-opacity=\"0\"/>" +
            "<stop offset=\"1\" stop-color=\"#000\" stop-opacity=\"0.18\"/></radialGradient>" +
            "<filter id=\"s\" x=\"-10%\" y=\"-10%\" width=\"130%\" height=\"130%\"><feDropShadow dx=\"1.2\" dy=\"1.6\" stdDeviation=\"1.4\" flood-opacity=\"0.22\"/></filter>" +
            "<clipPath id=\"k\"><rect width=\"100\" height=\"100\"/></clipPath></defs>" +
            (if (sinFondo) "" else "<rect width=\"100\" height=\"100\" fill=\"url(#g)\"/><rect width=\"100\" height=\"100\" fill=\"url(#v)\"/>")

    /** Un fotograma del personaje (sin fondo): cuerpo, y la cabeza girada y desplazada. */
    private fun fotograma(a: JSONObject, estado: String, t: Double): String {
        val p = pose(estado, t)
        val L = Svg()
        L.abrir("<g filter=\"url(#s)\">")
        cuerpo(L, a, dy = p.respira * 0.7 + p.dy * 0.35, dx = p.dx * 0.4)
        val giro = Math.toDegrees(p.giro)
        L.abrir("<g transform=\"translate(${"%.2f".format(java.util.Locale.ROOT, p.dx)} ${"%.2f".format(java.util.Locale.ROOT, p.dy + p.respira * 0.45)})" +
            (if (abs(giro) > 0.05) " rotate(${"%.2f".format(java.util.Locale.ROOT, -giro)} 50 60)" else "") + "\">")
        cabeza(L, a, p)
        L.abrir("</g></g>")
        return L.sb.toString()
    }

    private fun envolver(fondo: String, cuerpo: String, lado: Int = 384, sinFondo: Boolean = false) =
        "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" viewBox=\"0 0 100 100\" width=\"$lado\" height=\"$lado\">" +
            defs(fondo, sinFondo) + "<g clip-path=\"url(#k)\">" + cuerpo + "</g></svg>"

    // ------------------------------------------------------------ miniaturas (como avatares_render.fotograma_estado)
    /** momento de cada clip que mejor lo resume (fraccion de la duracion) */
    val MOMENTO = mapOf("waking" to 0.55, "idle" to 0.3, "connecting" to 0.3, "working" to 0.42, "waiting_for_subagents" to 0.42,
        "making_something" to 0.5, "milestone_level_up" to 0.3)

    /** Miniatura del retrato (o de un estado): un fotograma en SVG del lado pedido, con o sin fondo. */
    fun miniatura(aspecto: JSONObject, estado: String, lado: Int, sinFondo: Boolean): String {
        val a = normalizar(aspecto, aspecto)
        val t = if (estado.isEmpty()) 0.0 else DUR * (MOMENTO[estado] ?: 0.3)
        return envolver(a.optString("fondo", "#00f0ff"), fotograma(a, estado.ifEmpty { "idle" }, t), lado, sinFondo)
    }

    /** Miniatura de un avatar de imagen; sin fondo, un ovalo de bordes suaves (en el movil no se separa por color). */
    fun miniaturaImagen(d: ByteArray, lado: Int, sinFondo: Boolean): String {
        val img = imagenCuadrada(uriDatos(d))
        val cuerpo = if (!sinFondo) img else
            "<defs><radialGradient id=\"o\" cx=\"0.5\" cy=\"0.5\" r=\"0.5\"><stop offset=\"0.8\" stop-color=\"#fff\"/>" +
                "<stop offset=\"1\" stop-color=\"#fff\" stop-opacity=\"0\"/></radialGradient><mask id=\"m\">" +
                "<ellipse cx=\"50\" cy=\"56\" rx=\"45\" ry=\"54\" fill=\"url(#o)\"/></mask></defs><g mask=\"url(#m)\">$img</g>"
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" viewBox=\"0 0 100 100\" width=\"$lado\" height=\"$lado\">$cuerpo</svg>"
    }

    /** Un SVG ya hecho a otro tamano (cambia solo el primer width/height). */
    fun reescalar(svg: String, lado: Int): String =
        svg.replaceFirst(Regex("width=\"\\d+\""), "width=\"$lado\"").replaceFirst(Regex("height=\"\\d+\""), "height=\"$lado\"")

    /** Hoja con varias miniaturas (SVG): cada ficha es (svg, nombre, color). */
    fun hoja(fichas: List<Triple<String, String, String>>, lado: Int = 192, titulo: String = "Agente IA · avatares"): String {
        val n = max(1, fichas.size)
        val cols = min(6, max(2, kotlin.math.ceil(kotlin.math.sqrt(n * 1.4)).toInt()))
        val filas = (n + cols - 1) / cols
        val m = max(12, lado / 12); val pie = max(26, lado / 6); val cab = max(34, lado / 4)
        val w = cols * (lado + m) + m; val h = cab + filas * (lado + pie + m) + m
        fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val sb = StringBuilder("<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" width=\"$w\" height=\"$h\" viewBox=\"0 0 $w $h\">")
        sb.append("<rect width=\"$w\" height=\"$h\" fill=\"#f4f1ea\"/><text x=\"$m\" y=\"${cab - 8}\" font-family=\"sans-serif\" font-size=\"${max(16, lado / 7)}\" fill=\"#2a2f3a\">${esc(titulo)}</text>")
        fichas.forEachIndexed { i, (svg, nombre, color) ->
            val x = m + (i % cols) * (lado + m); val y = cab + m + (i / cols) * (lado + pie + m)
            val uri = "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg.toByteArray())
            sb.append("<rect x=\"${x - 3}\" y=\"${y - 3}\" width=\"${lado + 6}\" height=\"${lado + pie + 3}\" rx=\"10\" fill=\"#fff\" stroke=\"#e2ddd2\"/>")
            sb.append("<rect x=\"$x\" y=\"$y\" width=\"$lado\" height=\"$lado\" fill=\"${tono(color, 0.82)}\"/>")
            sb.append("<image href=\"$uri\" xlink:href=\"$uri\" x=\"$x\" y=\"$y\" width=\"$lado\" height=\"$lado\"/>")
            sb.append("<rect x=\"$x\" y=\"${y + lado}\" width=\"$lado\" height=\"3\" fill=\"${esc(color)}\"/>")
            sb.append("<text x=\"${x + lado / 2}\" y=\"${y + lado + pie - 8}\" text-anchor=\"middle\" font-family=\"sans-serif\" font-size=\"${max(12, lado / 11)}\" fill=\"#2a2f3a\">${esc(nombre.take(22))}</text>")
        }
        return sb.append("</svg>").toString()
    }

    /** Imagen fija del retrato. */
    fun fija(aspecto: JSONObject): String { val a = normalizar(aspecto, aspecto); return envolver(a.optString("fondo", "#00f0ff"), fotograma(a, "idle", 0.0)) }

    /** Clip en bucle: los fotogramas del estado, uno tras otro con SMIL (se ve en un <img> y en un canvas). */
    fun clip(aspecto: JSONObject, estado: String): String {
        val a = normalizar(aspecto, aspecto)
        val n = max(2, (FPS * DUR).roundToInt())
        val sb = StringBuilder()
        for (i in 0 until n) {
            val keys = (0..n).joinToString(";") { if (it == i) "inline" else "none" }
            val tiempos = (0..n).joinToString(";") { "%.4f".format(java.util.Locale.ROOT, it.toDouble() / n) }
            sb.append("<g display=\"${if (i == 0) "inline" else "none"}\"><set attributeName=\"display\" to=\"none\" begin=\"0s\"/>")
            sb.append("<animate attributeName=\"display\" values=\"$keys\" keyTimes=\"$tiempos\" dur=\"${DUR}s\" calcMode=\"discrete\" repeatCount=\"indefinite\"/>")
            sb.append(fotograma(a, estado, i.toDouble() / FPS)).append("</g>")
        }
        return envolver(a.optString("fondo", "#00f0ff"), sb.toString())
    }

    // ------------------------------------------------------------ avatares de imagen
    fun tipoImagen(d: ByteArray): String? = when {
        d.size > 8 && d[0] == 0x89.toByte() && d[1] == 'P'.code.toByte() -> "image/png"
        d.size > 3 && d[0] == 0xFF.toByte() && d[1] == 0xD8.toByte() -> "image/jpeg"
        d.size > 6 && String(d, 0, 3, Charsets.ISO_8859_1) == "GIF" -> "image/gif"
        d.size > 12 && String(d, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(d, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "image/webp"
        d.size > 2 && String(d, 0, 2, Charsets.ISO_8859_1) == "BM" -> "image/bmp"
        else -> null
    }
    fun extDe(tipo: String) = when (tipo) { "image/png" -> "png"; "image/jpeg" -> "jpg"; "image/gif" -> "gif"; "image/webp" -> "webp"; else -> "bmp" }

    private fun uriDatos(d: ByteArray) = "data:${tipoImagen(d) ?: "image/png"};base64," + Base64.getEncoder().encodeToString(d)

    /** Centro de la cabeza (x, y) e interocular, en fraccion del lado. Sin cara, la de un retrato tipico. */
    fun geometria(cara: JSONObject?): Triple<Double, Double, Double> {
        if (caraValida(cara)) {
            val c = cara!!
            val iod = hypot(c.getDouble("rx") - c.getDouble("lx"), c.getDouble("ry") - c.getDouble("ly"))
            return Triple((c.getDouble("lx") + c.getDouble("rx")) / 2, (c.getDouble("ly") + c.getDouble("ry")) / 2 + 0.3 * iod, iod)
        }
        return Triple(0.5, 0.42, 0.17)
    }

    fun caraValida(c: JSONObject?): Boolean {
        if (c == null) return false
        val v = listOf("lx", "ly", "rx", "ry", "mx", "my").map { c.optString(it).toDoubleOrNull() ?: return false }
        if (v.any { it < 0 || it > 1 }) return false
        val iod = hypot(v[2] - v[0], v[3] - v[1])
        return iod > 0.03 && iod < 0.8 && v[5] > min(v[1], v[3])
    }

    private fun imagenCuadrada(uri: String) =
        "<image href=\"$uri\" xlink:href=\"$uri\" x=\"0\" y=\"0\" width=\"100\" height=\"100\" preserveAspectRatio=\"xMidYMin slice\"/>"

    fun fijaImagen(d: ByteArray) = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" viewBox=\"0 0 100 100\" width=\"512\" height=\"512\">${imagenCuadrada(uriDatos(d))}</svg>"

    /** Recorte redondo de la cabeza (lo usan el salon y los despachos). */
    fun caraImagen(d: ByteArray, cara: JSONObject?): String {
        val (cx, cy, iod) = geometria(cara)
        val r = (iod * 1.9).coerceIn(0.12, 0.5)
        val lado = 100.0 / (2 * r)
        val x = 50 - cx * lado; val y = 50 - cy * lado
        val uri = uriDatos(d)
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" viewBox=\"0 0 100 100\" width=\"128\" height=\"128\">" +
            "<defs><clipPath id=\"c\"><circle cx=\"50\" cy=\"50\" r=\"50\"/></clipPath></defs><g clip-path=\"url(#c)\">" +
            "<image href=\"$uri\" xlink:href=\"$uri\" x=\"${"%.2f".format(java.util.Locale.ROOT, x)}\" y=\"${"%.2f".format(java.util.Locale.ROOT, y)}\" " +
            "width=\"${"%.2f".format(java.util.Locale.ROOT, lado)}\" height=\"${"%.2f".format(java.util.Locale.ROOT, lado)}\" preserveAspectRatio=\"xMidYMin slice\"/></g></svg>"
    }

    /** Clip de un avatar de imagen: la imagen respira, inclina la cabeza al pensar, asiente al crear y se mece al terminar. */
    fun clipImagen(d: ByteArray, estado: String, cara: JSONObject?): String {
        val (cx, cy, _) = geometria(cara)
        val px = cx * 100; val py = cy * 100
        val dur = "${DUR}s"
        val anim = when (estado) {
            "working" -> "<animateTransform attributeName=\"transform\" type=\"rotate\" values=\"0 $px $py;-2 $px $py;0 $px $py;2 $px $py;0 $px $py\" dur=\"$dur\" repeatCount=\"indefinite\"/>"
            "making_something" -> "<animateTransform attributeName=\"transform\" type=\"translate\" values=\"0 0;0 1.6;0 0;0 1.6;0 0\" dur=\"$dur\" repeatCount=\"indefinite\"/>"
            "milestone_level_up" -> "<animateTransform attributeName=\"transform\" type=\"rotate\" values=\"0 50 95;-3 50 95;0 50 95;3 50 95;0 50 95\" dur=\"2s\" repeatCount=\"indefinite\"/>"
            "waking" -> "<animate attributeName=\"opacity\" values=\"0.2;1;1\" keyTimes=\"0;0.3;1\" dur=\"$dur\" repeatCount=\"indefinite\"/>" +
                "<animateTransform attributeName=\"transform\" type=\"translate\" values=\"0 4;0 0;0 0\" keyTimes=\"0;0.3;1\" dur=\"$dur\" repeatCount=\"indefinite\"/>"
            else -> "<animateTransform attributeName=\"transform\" type=\"scale\" values=\"1 1;1.006 1.012;1 1\" dur=\"$dur\" repeatCount=\"indefinite\" additive=\"sum\"/>"
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" viewBox=\"0 0 100 100\" width=\"384\" height=\"384\">" +
            "<defs><clipPath id=\"k\"><rect width=\"100\" height=\"100\"/></clipPath></defs><g clip-path=\"url(#k)\"><rect width=\"100\" height=\"100\" fill=\"#fff\"/>" +
            "<g transform=\"translate(0 0)\">$anim${imagenCuadrada(uriDatos(d))}</g></g></svg>"
    }
}

/** Biblioteca de avatares (data/avatares-animados/<id>/avatar.json + ficheros) y sus rutas. */
class Avatares(private val n: Nucleo) {
    companion object {
        const val FORMATO = "muse-avatar"
        val ESTADOS = listOf("waking", "idle", "connecting", "working", "waiting_for_subagents", "making_something", "milestone_level_up")
        val RESPALDO = mapOf("connecting" to "idle", "waking" to "idle", "waiting_for_subagents" to "working", "working" to "idle",
            "making_something" to "working", "milestone_level_up" to "idle")
        val ETIQUETAS = mapOf("waking" to "despertando", "idle" to "en reposo", "connecting" to "conectando", "working" to "pensando",
            "waiting_for_subagents" to "esperando a sus ayudantes", "making_something" to "creando algo", "milestone_level_up" to "¡hecho!")
        val GENERADOS = listOf("waking", "idle", "working", "making_something", "milestone_level_up")
        val EXT_CLIP = listOf(".mp4", ".webm", ".gif", ".webp", ".mov", ".m4v", ".svg")
        val EXT_IMG = listOf(".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".svg")
        const val MAX_FICHERO = 64 * 1024 * 1024
        const val MAX_ZIP = 256 * 1024 * 1024
        private val ID_OK = Regex("^[a-z0-9][a-z0-9-]{0,63}$")
        private val RUTA_OK = Regex("^[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$")
        val TIPOS = mapOf(".mp4" to "video/mp4", ".webm" to "video/webm", ".gif" to "image/gif", ".webp" to "image/webp", ".png" to "image/png",
            ".jpg" to "image/jpeg", ".jpeg" to "image/jpeg", ".mov" to "video/quicktime", ".m4v" to "video/mp4", ".svg" to "image/svg+xml",
            ".bmp" to "image/bmp")
    }

    private val log = Log("avatares")
    val dir: File get() = File(n.plataforma.datos, "avatares-animados")
    private val cerrojos = HashMap<String, Any>()
    private fun cerrojo(aid: String): Any = synchronized(cerrojos) { cerrojos.getOrPut(aid) { Any() } }

    private fun plano(s: String) = Texto.normalizar(s)
    fun idValido(aid: String) = ID_OK.matches(aid)
    fun nuevoId(nombre: String): String {
        val base = plano(nombre).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "avatar" }
        var aid = base; var i = 2
        while (File(dir, aid).exists()) { aid = "$base-$i"; i++ }
        return aid
    }
    fun idDeAgente(agenteId: String) = "agente-" + (plano(agenteId).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(50).ifEmpty { "agente" })
    private fun ext(nombre: String) = nombre.substringAfterLast('/').let { if ('.' in it) "." + it.substringAfterLast('.').lowercase() else "" }

    // ------------------------------------------------------------ manifiesto
    fun cargar(aid: String): JSONObject? {
        if (!idValido(aid)) return null
        val a = try { JSONObject(File(dir, "$aid/avatar.json").readText()) } catch (_: Exception) { return null }
        a.put("id", aid)
        if (a.optJSONObject("states") == null) a.put("states", JSONObject())
        if (a.optJSONObject("dark") == null) a.put("dark", JSONObject())
        return a
    }

    fun guardar(a: JSONObject): JSONObject {
        a.put("format", FORMATO).put("version", 1).put("rev", System.currentTimeMillis())
        val d = File(dir, a.getString("id")).apply { mkdirs() }
        escribirAtomico(File(d, "avatar.json"), a.toString(1))
        return a
    }

    fun lista(): List<JSONObject> = (dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: emptyList()).mapNotNull { cargar(it.name) }

    fun fichero(aid: String, rel: String): File? {
        if (!idValido(aid) || !RUTA_OK.matches(rel) || ".." in rel.split("/")) return null
        val base = File(dir, aid).canonicalFile
        val f = File(base, rel).canonicalFile
        return if (f.path.startsWith(base.path + File.separator)) f else null
    }

    private fun tabla(a: JSONObject, k: String): JSONObject = a.optJSONObject(k) ?: JSONObject().also { a.put(k, it) }

    fun clip(a: JSONObject, estado: String, oscuro: Boolean = false): String {
        val visto = HashSet<String>(); var e = estado
        while (e.isNotEmpty() && visto.add(e)) {
            if (oscuro) a.optJSONObject("dark")?.optString(e)?.takeIf { it.isNotEmpty() }?.let { return it }
            a.optJSONObject("states")?.optString(e)?.takeIf { it.isNotEmpty() }?.let { return it }
            e = RESPALDO[e] ?: ""
        }
        return ""
    }

    private fun generable(a: JSONObject) = a.optString("origen") in setOf("agente", "retrato", "imagen") &&
        (a.optJSONObject("aspecto")?.length() ?: 0) > 0 || (a.optString("origen") == "imagen" && a.optString("still").isNotEmpty())
    private fun estadoGenerado(e: String) = if (e in GENERADOS) e else RESPALDO[e] ?: "idle"

    fun resumen(a: JSONObject): JSONObject {
        val aid = a.getString("id"); val rev = a.optLong("rev")
        fun url(rel: String) = "/api/avatares-animados/$aid/f/$rel?v=$rev"
        val estados = JSONObject()
        for (e in ESTADOS) {
            var rel = clip(a, e)
            if (rel.isEmpty() && generable(a)) rel = "animations/${estadoGenerado(e)}.svg"
            estados.put(e, if (rel.isNotEmpty()) url(rel) else "")
        }
        val auto = a.optJSONObject("auto") ?: JSONObject()
        return jo("id" to aid, "nombre" to a.optString("name", aid), "origen" to a.optString("origen", "paquete"), "rev" to rev,
            "agente" to auto.optString("agente"), "editado" to auto.optBoolean("editado"),
            "imagen" to (a.optString("still").takeIf { it.isNotEmpty() }?.let { url(it) } ?: ""),
            "cara" to (a.optString("cara").takeIf { it.isNotEmpty() }?.let { url(it) } ?: ""),
            "estados" to estados, "propios" to JSONArray(a.optJSONObject("states")?.keys()?.asSequence()?.sorted()?.toList() ?: emptyList<String>()),
            "oscuros" to JSONArray(a.optJSONObject("dark")?.keys()?.asSequence()?.sorted()?.toList() ?: emptyList<String>()),
            "aspecto" to (a.optJSONObject("aspecto") ?: JSONObject()), "marcas" to (a.optJSONObject("face") ?: JSONObject.NULL),
            "creado" to a.optLong("created"),
            "miniatura" to urlMini(aid, rev, 96), "miniatura2x" to urlMini(aid, rev, 192), "recorte" to urlMini(aid, rev, 512, recorte = true),
            "miniaturas" to JSONObject().also { o -> ESTADOS.forEach { o.put(it, urlMini(aid, rev, 192, it)) } })
    }

    // ------------------------------------------------------------ miniaturas (SVG: en el movil no hay Pillow)
    fun urlMini(aid: String, rev: Long, lado: Int, estado: String = "", recorte: Boolean = false) =
        "/api/avatares-animados/$aid/miniatura?lado=$lado" + (if (estado.isNotEmpty()) "&estado=$estado" else "") +
            (if (recorte) "&recorte=1" else "") + "&v=$rev"

    fun miniatura(aid: String, lado: Int = 96, estado: String = "", recorte: Boolean = false): String {
        if (estado.isNotEmpty() && estado !in ESTADOS) throw IllegalArgumentException("Estado desconocido")
        val a = exigir(aid)
        val l = lado.coerceIn(48, 512)
        val asp = a.optJSONObject("aspecto")
        if (a.optString("origen") in setOf("agente", "retrato") && !a.optBoolean("imagen_propia") && asp != null && asp.length() > 0)
            return Retrato.miniatura(asp, estado, l, recorte)
        val still = a.optString("still")
        val f = (if (still.isNotEmpty()) fichero(aid, still) else null)?.takeIf { it.exists() } ?: falla(404, "No hay imagen para la miniatura")
        return if (f.name.endsWith(".svg")) Retrato.reescalar(f.readText(), l) else Retrato.miniaturaImagen(f.readBytes(), l, recorte)
    }

    /** ZIP con las miniaturas (SVG) de varios avatares y una hoja con todas. */
    fun zipMiniaturas(ids: List<String>, lado: Int, nombres: Map<String, String> = emptyMap(), colores: Map<String, String> = emptyMap()): ByteArray {
        val bos = ByteArrayOutputStream()
        val fichas = ArrayList<Triple<String, String, String>>()
        ZipOutputStream(bos).use { z ->
            fun poner(nombre: String, datos: ByteArray) { z.putNextEntry(ZipEntry(nombre)); z.write(datos); z.closeEntry() }
            for (aid in ids) {
                val a = cargar(aid) ?: continue
                val nombre = nombres[aid] ?: a.optString("name", aid)
                val c = plano(nombre).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { aid }
                val mini = try { miniatura(aid, lado) } catch (_: Exception) { continue }
                poner("$c/$c-$lado.svg", mini.toByteArray())
                val rec = miniatura(aid, 512, recorte = true)
                poner("$c/$c-recorte.svg", rec.toByteArray())
                for (e in GENERADOS) poner("$c/estados/$e.svg", miniatura(aid, 192, e).toByteArray())
                fichas.add(Triple(rec, nombre, colores[aid] ?: a.optJSONObject("aspecto")?.optString("fondo", "#00f0ff") ?: "#00f0ff"))
            }
            if (fichas.isNotEmpty()) poner("hoja.svg", Retrato.hoja(fichas).toByteArray())
            poner("LEEME.txt", ("Miniaturas de los avatares de Agente IA (app Kotlin: en SVG).\n\n<nombre>-<lado>.svg  miniatura con su fondo\n" +
                "<nombre>-recorte.svg  sin fondo\nestados/<estado>.svg  un fotograma de cada estado\nhoja.svg  todos juntos\n").toByteArray())
        }
        return bos.toByteArray()
    }

    private fun seleccion(ids: String, agentes: Boolean): Triple<List<String>, Map<String, String>, Map<String, String>> {
        if (agentes || ids.isEmpty()) {
            val orden = ArrayList<String>(); val nombres = HashMap<String, String>(); val colores = HashMap<String, String>()
            for (ag in todosAgentes()) {
                val a = deAgente(ag) ?: continue; val id = a.getString("id")
                if (id !in nombres) { orden.add(id); nombres[id] = ag.optString("name"); colores[id] = ag.optString("color") }
            }
            if (!agentes) lista().map { it.getString("id") }.filter { it !in nombres }.forEach { orden.add(it) }
            return Triple(orden, nombres, colores)
        }
        return Triple(ids.split(",").filter { idValido(it) }, emptyMap(), emptyMap())
    }

    // ------------------------------------------------------------ crear
    private fun base(nombre: String, origen: String, aid: String? = null) = jo("format" to FORMATO, "version" to 1, "id" to (aid ?: nuevoId(nombre)),
        "name" to nombre.ifEmpty { "Avatar" }.take(60), "states" to JSONObject(), "dark" to JSONObject(), "origen" to origen,
        "created" to System.currentTimeMillis() / 1000)

    private fun carpetaDe(a: JSONObject) = File(dir, a.getString("id")).apply { mkdirs() }

    private fun escribirFijaRetrato(a: JSONObject) {
        val d = carpetaDe(a)
        File(d, "avatar.svg").writeText(Retrato.fija(a.getJSONObject("aspecto")))
        a.put("still", "avatar.svg")
    }

    private fun escribirImagen(a: JSONObject, datos: ByteArray) {
        val d = carpetaDe(a)
        val tipo = Retrato.tipoImagen(datos) ?: throw IllegalArgumentException("No se reconoce la imagen (PNG, JPG, GIF, WEBP o BMP)")
        d.listFiles()?.filter { it.name.startsWith("avatar.") && it.name != "avatar.json" }?.forEach { it.delete() }
        val nombre = "avatar.${Retrato.extDe(tipo)}"
        File(d, nombre).writeBytes(datos)
        a.put("still", nombre)
        escribirCara(a, datos)
    }

    private fun escribirCara(a: JSONObject, datos: ByteArray?) {
        val f = File(carpetaDe(a), "cara.svg")
        if (datos == null) { f.delete(); a.remove("cara"); return }
        f.writeText(Retrato.caraImagen(datos, a.optJSONObject("face")))
        a.put("cara", "cara.svg")
    }

    private fun borrarGenerados(a: JSONObject) {
        val d = File(dir, "${a.getString("id")}/animations")
        val propios = HashSet<String>()
        for (k in listOf("states", "dark")) a.optJSONObject(k)?.let { t -> t.keys().forEach { propios.add(t.optString(it)) } }
        d.listFiles()?.forEach { if ("animations/${it.name}" !in propios) it.delete() }
    }

    fun crearRetrato(nombre: String, aspecto: JSONObject, aid: String? = null, origen: String = "retrato"): JSONObject {
        val a = base(nombre, origen, aid)
        a.put("aspecto", Retrato.normalizar(aspecto, Retrato.aspectoPorDefecto(a.getString("id"), aspecto.optString("fondo", "#00f0ff"))))
        escribirFijaRetrato(a)
        return guardar(a)
    }

    fun crearDesdeImagen(nombre: String, datos: ByteArray, color: String = "#00f0ff"): JSONObject {
        if (datos.size > MAX_FICHERO) throw IllegalArgumentException("La imagen es demasiado grande (máximo 64 MB)")
        val a = base(nombre, "imagen")
        a.put("aspecto", Retrato.aspectoPorDefecto(a.getString("id"), color))
        escribirImagen(a, datos)
        return guardar(a)
    }

    // ------------------------------------------------------------ agentes
    fun asegurarAgente(ag: JSONObject): JSONObject {
        val agId = ag.optString("id")
        val aid = idDeAgente(agId)
        val color = ag.optString("color").ifEmpty { "#00f0ff" }; val sexo = ag.optString("sexo")
        synchronized(cerrojo(aid)) {
            val a = cargar(aid)
            if (a != null && a.optString("origen") == "agente") {
                val auto = a.optJSONObject("auto") ?: JSONObject()
                if (auto.optBoolean("editado") || (auto.optString("color") == color && auto.optString("sexo") == sexo)) return a
                a.put("aspecto", Retrato.aspectoPorDefecto(agId, color, sexo))
                a.put("auto", jo("agente" to agId, "color" to color, "sexo" to sexo))
                escribirFijaRetrato(a); borrarGenerados(a)
                return guardar(a)
            }
            if (a != null) return a
            val nuevo = crearRetrato(ag.optString("name").ifEmpty { agId }, Retrato.aspectoPorDefecto(agId, color, sexo), aid, "agente")
            nuevo.put("auto", jo("agente" to agId, "color" to color, "sexo" to sexo))
            return guardar(nuevo)
        }
    }

    fun deAgente(ag: JSONObject): JSONObject? {
        val elegido = ag.optString("avatar")
        if (elegido.isNotEmpty()) cargar(elegido)?.let { return it }
        return try { asegurarAgente(ag) } catch (e: Exception) { log.aviso("No se pudo preparar el avatar de ${ag.optString("id")}: $e"); null }
    }

    fun aspectoEscena(a: JSONObject?): Any {
        if (a == null) return JSONObject.NULL
        val asp = a.optJSONObject("aspecto") ?: return JSONObject.NULL
        if (asp.length() == 0) return JSONObject.NULL
        val out = JSONObject(asp.toString()).put("avatar", a.getString("id")).put("rev", a.optLong("rev"))
        if (a.optString("cara").isNotEmpty()) out.put("cara", "/api/avatares-animados/${a.getString("id")}/f/${a.optString("cara")}?v=${a.optLong("rev")}")
        return out
    }

    fun escenaYo(): Any { val yo = n.config.texto("avatares_animados.yo"); return if (yo.isEmpty()) JSONObject.NULL else aspectoEscena(cargar(yo)) }

    // ------------------------------------------------------------ clips bajo demanda
    fun generarClip(aid: String, rel: String): File? {
        val m = Regex("^animations/([a-z_]+)\\.svg$").find(rel) ?: return null
        if (m.groupValues[1] !in ESTADOS) return null
        synchronized(cerrojo(aid)) {
            val a = cargar(aid) ?: return null
            if (!generable(a)) return null
            val estado = estadoGenerado(m.groupValues[1])
            val destino = File(dir, "$aid/animations/$estado.svg")
            if (destino.exists()) return destino
            destino.parentFile.mkdirs()
            val still = a.optString("still")
            val t0 = System.nanoTime()
            val svg = if ((a.optString("origen") == "imagen" || a.optBoolean("imagen_propia")) && still.isNotEmpty() && !still.endsWith(".svg"))
                Retrato.clipImagen(File(dir, "$aid/$still").readBytes(), estado, a.optJSONObject("face"))
            else Retrato.clip(a.getJSONObject("aspecto"), estado)
            destino.writeText(svg)
            log.info("Clip $estado de $aid en ${"%.2f".format(java.util.Locale.ROOT, (System.nanoTime() - t0) / 1e9)} s")
            return destino
        }
    }

    // ------------------------------------------------------------ editar
    private fun exigir(aid: String): JSONObject = cargar(aid) ?: falla(404, "No existe el avatar $aid")

    fun renombrar(aid: String, nombre: String): JSONObject {
        val a = exigir(aid); a.put("name", nombre.trim().take(60).ifEmpty { a.optString("name", aid) }); return guardar(a)
    }

    fun cambiarAspecto(aid: String, aspecto: JSONObject): JSONObject = synchronized(cerrojo(aid)) {
        val a = exigir(aid)
        a.put("aspecto", Retrato.normalizar(aspecto, a.optJSONObject("aspecto") ?: Retrato.aspectoPorDefecto(aid)))
        if (a.optString("origen") == "agente") tabla(a, "auto").put("editado", true)
        if (a.optString("origen") in setOf("agente", "retrato") && !a.optBoolean("imagen_propia")) { escribirFijaRetrato(a); borrarGenerados(a) }
        guardar(a)
    }

    fun restablecerAgente(ag: JSONObject): JSONObject {
        val aid = idDeAgente(ag.optString("id"))
        val a = cargar(aid)
        if (a != null && a.optString("origen") == "agente") {
            a.put("auto", JSONObject()); a.remove("imagen_propia"); a.remove("face")
            escribirCara(a, null)
            File(dir, aid).listFiles()?.filter { it.name.startsWith("avatar.") && it.name != "avatar.json" && it.name != "avatar.svg" }?.forEach { it.delete() }
            guardar(a)
        }
        return asegurarAgente(ag)
    }

    fun marcarCara(aid: String, marcas: JSONObject?): JSONObject = synchronized(cerrojo(aid)) {
        val a = exigir(aid)
        if (marcas != null && !Retrato.caraValida(marcas)) throw IllegalArgumentException("Marca los dos ojos y la boca dentro de la imagen")
        if (marcas != null) {
            val c = JSONObject(); for (k in listOf("lx", "ly", "rx", "ry", "mx", "my")) c.put(k, marcas.getDouble(k)); c.put("origen", "manual")
            a.put("face", c)
        } else a.remove("face")
        val still = a.optString("still")
        if (still.isNotEmpty() && !still.endsWith(".svg") && (a.optString("origen") == "imagen" || a.optString("cara").isNotEmpty()))
            escribirCara(a, File(dir, "$aid/$still").readBytes())
        borrarGenerados(a)
        guardar(a)
    }

    fun cambiarImagen(aid: String, datos: ByteArray): JSONObject = synchronized(cerrojo(aid)) {
        val a = exigir(aid)
        if (datos.size > MAX_FICHERO) throw IllegalArgumentException("La imagen es demasiado grande (máximo 64 MB)")
        a.remove("face")
        if (a.optString("origen") == "agente") tabla(a, "auto").put("editado", true) else a.put("origen", "imagen")
        if (a.optJSONObject("aspecto") == null) a.put("aspecto", Retrato.aspectoPorDefecto(aid))
        a.put("imagen_propia", true)
        File(dir, "$aid/avatar.svg").delete()
        escribirImagen(a, datos)
        borrarGenerados(a)
        guardar(a)
    }

    fun ponerClip(aid: String, estado: String, nombre: String, datos: ByteArray, oscuro: Boolean = false): JSONObject {
        if (estado !in ESTADOS) throw IllegalArgumentException("Estado desconocido")
        val e = ext(nombre)
        if (e !in EXT_CLIP) throw IllegalArgumentException("El clip tiene que ser .mp4, .webm, .gif o .webp")
        if (datos.size > MAX_FICHERO) throw IllegalArgumentException("El clip es demasiado grande (máximo 64 MB)")
        synchronized(cerrojo(aid)) {
            val a = exigir(aid)
            val rel = "animations/$estado${if (oscuro) "-dark" else ""}-propio$e"
            File(dir, "$aid/$rel").apply { parentFile.mkdirs() }.writeBytes(datos)
            val t = tabla(a, if (oscuro) "dark" else "states")
            val viejo = t.optString(estado)
            t.put(estado, rel)
            if (viejo.isNotEmpty() && viejo != rel) quitarSiNoSeUsa(a, viejo)
            if (a.optString("still").isEmpty() && e == ".gif") a.put("still", rel)
            return guardar(a)
        }
    }

    fun quitarClip(aid: String, estado: String, oscuro: Boolean = false): JSONObject = synchronized(cerrojo(aid)) {
        val a = exigir(aid)
        val t = tabla(a, if (oscuro) "dark" else "states")
        val rel = t.optString(estado); t.remove(estado)
        if (rel.isNotEmpty()) quitarSiNoSeUsa(a, rel)
        guardar(a)
    }

    fun rehacer(aid: String): JSONObject = synchronized(cerrojo(aid)) {
        val a = exigir(aid)
        if (!generable(a)) throw IllegalArgumentException("Este avatar es un paquete importado: sus clips son los del paquete")
        borrarGenerados(a); guardar(a)
    }

    fun borrar(aid: String) { exigir(aid); File(dir, aid).deleteRecursively() }

    private fun quitarSiNoSeUsa(a: JSONObject, rel: String) {
        val usados = HashSet<String>()
        for (k in listOf("states", "dark")) a.optJSONObject(k)?.let { t -> t.keys().forEach { usados.add(t.optString(it)) } }
        usados.add(a.optString("still"))
        if (rel !in usados) fichero(a.getString("id"), rel)?.delete()
    }

    // ------------------------------------------------------------ importar
    fun estadosPorNombre(nombre: String): Pair<List<String>, Boolean> {
        var base = plano(nombre.substringAfterLast('/').substringBeforeLast('.'))
        val reOscuro = Regex("(^|[-_ .])(dark|oscuro|noche|night)($|[-_ .])")
        val oscuro = reOscuro.containsMatchIn(base)
        base = reOscuro.replace(base) { it.groupValues[1] }
        val palabras = base.split(Regex("[-_ .]+"))
        val texto = palabras.joinToString(" ")
        val claves = listOf("waking" to listOf("waking", "wake", "despertar", "despertando", "intro", "hello"),
            "idle" to listOf("idle", "reposo", "loop", "rest"), "connecting" to listOf("connecting", "connect", "conectando"),
            "working" to listOf("working", "work", "thinking", "pensando", "think"), "waiting_for_subagents" to listOf("waiting", "subagents", "esperando"),
            "making_something" to listOf("making", "creating", "creando", "something"),
            "milestone_level_up" to listOf("milestone", "level", "celebrate", "celebrando", "done", "hecho"))
        val out = ArrayList<String>()
        for ((e, pc) in claves) if (pc.any { it in palabras } && e !in out) out.add(e)
        if (out.isEmpty() && texto in setOf("", "avatar", "clip", "animation")) out.add("idle")
        return out to oscuro
    }

    private fun grupos(nombres: List<String>): Map<String, List<String>> {
        val g = LinkedHashMap<String, MutableList<String>>()
        for (nm in nombres) {
            val partes = nm.split("/").filter { it.isNotEmpty() }
            if (partes.isEmpty() || partes.last().startsWith(".") || "__MACOSX" in partes) continue
            var c = partes.dropLast(1).joinToString("/")
            if (partes.size >= 2 && partes[partes.size - 2].lowercase() in setOf("animations", "animaciones", "clips", "videos")) c = partes.dropLast(2).joinToString("/")
            g.getOrPut(c) { ArrayList() }.add(nm)
        }
        if (g.size > 1 && "" in g && g.getValue("").none { ext(it) in EXT_CLIP }) g.remove("")
        return g
    }

    fun importarFicheros(ficheros: Map<String, ByteArray>, nombre: String = ""): List<JSONObject> {
        if (ficheros.isEmpty()) throw IllegalArgumentException("No hay ficheros que importar")
        if (ficheros.size == 1) { val (k, v) = ficheros.entries.first(); if (k.lowercase().endsWith(".zip")) return importarZip(v, nombre) }
        val creados = grupos(ficheros.keys.sorted()).mapNotNull { (pre, nombres) -> importarGrupo(nombres.associateWith { ficheros.getValue(it) }, pre, nombre) }
        if (creados.isEmpty()) throw IllegalArgumentException("No he encontrado ninguna imagen ni clip de avatar")
        return creados
    }

    fun importarZip(datos: ByteArray, nombre: String = ""): List<JSONObject> {
        if (datos.size > MAX_ZIP) throw IllegalArgumentException("El ZIP es demasiado grande (máximo 256 MB)")
        val ficheros = LinkedHashMap<String, ByteArray>(); var total = 0L; var alguna = false
        ZipInputStream(datos.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                alguna = true
                if (e.isDirectory) continue
                val nm = e.name.replace('\\', '/')
                if (ext(nm) !in EXT_CLIP + EXT_IMG + ".json") continue
                val b = z.readBytes()
                if (b.size > MAX_FICHERO) continue
                total += b.size
                if (total > MAX_ZIP) throw IllegalArgumentException("El ZIP descomprimido es demasiado grande")
                ficheros[nm] = b
            }
        }
        if (!alguna) throw IllegalArgumentException("El fichero no es un ZIP válido")
        return if (ficheros.isNotEmpty()) importarFicheros(ficheros, nombre) else emptyList()
    }

    fun importarCarpeta(ruta: String, nombre: String = ""): List<JSONObject> {
        val raiz = File(ruta.trim().replaceFirst(Regex("^~"), System.getProperty("user.home") ?: ""))
        if (!raiz.isDirectory) throw IllegalArgumentException("No existe la carpeta $ruta")
        val ficheros = LinkedHashMap<String, ByteArray>()
        raiz.walkTopDown().filter { it.isFile && it.length() <= MAX_FICHERO && ext(it.name) in EXT_CLIP + EXT_IMG + ".json" }.take(500)
            .forEach { ficheros[it.relativeTo(raiz).path.replace('\\', '/')] = it.readBytes() }
        return importarFicheros(ficheros, nombre.ifEmpty { raiz.name })
    }

    private fun animada(d: ByteArray): Boolean {
        if (String(d, 0, min(d.size, 400), Charsets.ISO_8859_1).contains("<svg")) return String(d, Charsets.UTF_8).contains("<animate")
        val tipo = Retrato.tipoImagen(d)
        if (tipo == "image/webp") return String(d, 0, min(d.size, 64), Charsets.ISO_8859_1).contains("ANIM")
        if (tipo != "image/gif") return false
        var cuenta = 0; var i = 0
        while (i < d.size - 2) { if (d[i] == 0x21.toByte() && d[i + 1] == 0xF9.toByte() && d[i + 2] == 0x04.toByte()) { cuenta++; if (cuenta > 1) return true }; i++ }
        return false
    }

    private fun importarGrupo(ficheros: Map<String, ByteArray>, prefijo: String, nombre: String): JSONObject? {
        var manifiesto: Pair<String, JSONObject>? = null
        for ((nm, b) in ficheros) {
            if (nm.substringAfterLast('/') in setOf("avatar.json", "manifest.json")) {
                val m = try { JSONObject(String(b, Charsets.UTF_8)) } catch (_: Exception) { continue }
                if (m.optString("format") == FORMATO || m.has("states")) { manifiesto = nm to m; break }
            }
        }
        val titulo = nombre.ifEmpty { manifiesto?.second?.optString("name").orEmpty() }.ifEmpty { prefijo.substringAfterLast('/') }
        val a = base(titulo.ifEmpty { "Avatar importado" }, "paquete")
        val d = carpetaDe(a); File(d, "animations").mkdirs()
        fun copiar(nm: String, destino: String): String { File(d, destino).apply { parentFile.mkdirs() }.writeBytes(ficheros.getValue(nm)); return destino }
        fun limpio(nm: String) = nm.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]+"), "-")
        if (manifiesto != null) {
            val raiz = if ('/' in manifiesto.first) manifiesto.first.substringBeforeLast('/') else ""
            val m = manifiesto.second
            fun buscar(rel: String): String? = listOf(if (raiz.isNotEmpty()) "$raiz/$rel" else rel, rel).firstOrNull { it in ficheros }
            for (t in listOf("states", "dark")) {
                val tm = m.optJSONObject(t) ?: continue
                for (e in tm.keys()) {
                    val nm = if (e in ESTADOS) buscar(tm.optString(e)) else null
                    if (nm != null && ext(nm) in EXT_CLIP) tabla(a, t).put(e, copiar(nm, "animations/$e${if (t == "dark") "-dark" else ""}${ext(nm)}"))
                }
            }
            m.optString("still").takeIf { it.isNotEmpty() }?.let { buscar(it) }?.let { a.put("still", copiar(it, "avatar" + ext(it))) }
            m.optJSONObject("aspecto")?.let { a.put("aspecto", Retrato.normalizar(it, Retrato.aspectoPorDefecto(a.getString("id")))) }
            m.optJSONObject("face")?.takeIf { Retrato.caraValida(it) }?.let { a.put("face", it) }
        } else {
            val fijas = ArrayList<String>()
            for (nm in ficheros.keys.sorted()) {
                val e = ext(nm)
                val anim = e in setOf(".mp4", ".webm", ".mov", ".m4v") || (e in setOf(".gif", ".webp", ".svg") && animada(ficheros.getValue(nm)))
                if (anim) {
                    val (estados, oscuro) = estadosPorNombre(nm)
                    val t = tabla(a, if (oscuro) "dark" else "states")
                    var pend = estados.filter { !t.has(it) }
                    if (pend.isEmpty() && estados.isEmpty() && !tabla(a, "states").has("idle")) pend = listOf("idle")
                    if (pend.isNotEmpty()) { val rel = copiar(nm, "animations/${limpio(nm)}"); pend.forEach { t.put(it, rel) } }
                } else if (e in EXT_IMG) fijas.add(nm)
            }
            if (fijas.isNotEmpty()) {
                val nm = fijas.firstOrNull { it.substringAfterLast('/').substringBeforeLast('.').lowercase() in setOf("avatar", "still", "profile", "perfil") } ?: fijas[0]
                a.put("still", copiar(nm, "avatar" + ext(nm)))
            }
        }
        val estados = tabla(a, "states")
        if (estados.length() == 0 && a.optString("still").isEmpty()) { d.deleteRecursively(); return null }
        if (a.optString("still").isEmpty()) {   // sin imagen fija: un gif del paquete hace de imagen
            val rel = clip(a, "idle").ifEmpty { estados.optString(estados.keys().next()) }
            if (rel.endsWith(".gif") || rel.endsWith(".webp")) a.put("still", rel)
        }
        val still = a.optString("still")
        if (still.isNotEmpty() && ext(still) in EXT_IMG) {
            val datos = File(d, still).readBytes()
            if (a.optJSONObject("aspecto") == null) a.put("aspecto", Retrato.aspectoPorDefecto(a.getString("id")))
            if (Retrato.tipoImagen(datos) != null) escribirCara(a, datos)
        }
        if (estados.length() == 0 && still.isNotEmpty()) a.put("origen", "imagen")
        return guardar(a)
    }

    // ------------------------------------------------------------ exportar
    fun exportar(aid: String): Pair<String, ByteArray> {
        var a = exigir(aid)
        if (generable(a)) for (e in GENERADOS) if (clip(a, e).isEmpty()) generarClip(aid, "animations/$e.svg")
        a = exigir(aid)
        val d = File(dir, aid)
        val estados = JSONObject()
        for (e in ESTADOS) {
            var rel = a.getJSONObject("states").optString(e)
            if (rel.isEmpty() && generable(a) && estadoGenerado(e) == e && File(d, "animations/$e.svg").exists()) rel = "animations/$e.svg"
            if (rel.isNotEmpty()) estados.put(e, rel)
        }
        val faltan = listOf("idle", "working").filter { clip(jo("states" to estados), it).isEmpty() }
        val man = jo("format" to FORMATO, "version" to 1, "name" to a.optString("name", aid), "still" to a.optString("still"),
            "states" to estados, "dark" to a.getJSONObject("dark"), "aspecto" to (a.optJSONObject("aspecto") ?: JSONObject()),
            "face" to (a.optJSONObject("face") ?: JSONObject.NULL), "source" to "Agente IA", "incomplete" to faltan.isNotEmpty())
        if (faltan.isNotEmpty()) man.put("missing", JSONArray(faltan))
        val rels = sortedSetOf<String>()
        estados.keys().forEach { rels.add(estados.optString(it)) }
        a.getJSONObject("dark").let { t -> t.keys().forEach { rels.add(t.optString(it)) } }
        a.optString("still").takeIf { it.isNotEmpty() }?.let { rels.add(it) }
        a.optString("cara").takeIf { it.isNotEmpty() }?.let { rels.add(it) }
        val buf = ByteArrayOutputStream(); val sumas = ArrayList<String>()
        ZipOutputStream(buf).use { z ->
            fun poner(nombre: String, b: ByteArray) { z.putNextEntry(ZipEntry(nombre)); z.write(b); z.closeEntry() }
            for (rel in rels) {
                val f = File(d, rel); if (!f.isFile) continue
                val b = f.readBytes(); poner(rel, b)
                sumas.add(MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) } + "  " + rel)
            }
            val texto = man.toString(1).toByteArray()
            poner("avatar.json", texto); poner("manifest.json", texto)
            poner("README.txt", leeme(man, faltan).toByteArray())
            poner("SHA256SUMS", (sumas.joinToString("\n") + "\n").toByteArray())
        }
        val nombre = plano(a.optString("name", aid)).replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').ifEmpty { aid }
        return "$nombre-avatar-muse.zip" to buf.toByteArray()
    }

    private fun leeme(man: JSONObject, faltan: List<String>): String {
        val l = arrayListOf("Avatar «${man.optString("name")}» en formato Muse (muse-avatar v1), exportado desde Agente IA.", "",
            "avatar.json / manifest.json  manifiesto con la imagen fija y un clip por estado",
            "${man.optString("still").ifEmpty { "(sin imagen fija)" }}  imagen fija", "")
        val st = man.getJSONObject("states"); st.keys().forEach { l.add("${st.optString(it)}  $it (${ETIQUETAS[it] ?: it})") }
        val dk = man.getJSONObject("dark"); dk.keys().forEach { l.add("${dk.optString(it)}  $it, modo oscuro") }
        l += listOf("", "Los estados que faltan usan otro como respaldo (connecting -> idle, waiting_for_subagents -> working).",
            "Los clips generados en el móvil son SVG animados (se ven en cualquier navegador).",
            "aspecto: paleta y rasgos del personaje que usan el salon y los despachos de Agente IA.")
        if (faltan.isNotEmpty()) l += listOf("", "INCOMPLETO: faltan " + faltan.joinToString(", "))
        return l.joinToString("\n") + "\n"
    }

    // ------------------------------------------------------------ IA (opcional)
    fun imagenConIa(peticion: String): ByteArray {
        val prompt = "Retrato de medio cuerpo, de frente, centrado, fondo liso, para un avatar animado: $peticion".trim()
        val fallos = ArrayList<String>()
        val url = n.config.texto("freellmapi.url").trimEnd('/')
        if (url.isNotEmpty()) {
            try {
                val clave = n.config.texto("freellmapi.clave")
                val cab = if (clave.isNotEmpty()) mapOf("Authorization" to "Bearer $clave") else emptyMap()
                val cuerpo = jo("model" to "auto", "prompt" to prompt, "n" to 1, "size" to "1024x1024", "response_format" to "b64_json")
                val r = Red.pedir("$url/images/generations", "POST", cabeceras = cab, cuerpo = cuerpo.toString().toByteArray(),
                    tipo = "application/json", timeoutMs = 180_000)
                if (!r.ok) throw IllegalStateException("HTTP ${r.codigo}")
                val d0 = r.json().optJSONArray("data")?.optJSONObject(0) ?: JSONObject()
                if (d0.optString("b64_json").isNotEmpty()) return Base64.getDecoder().decode(d0.optString("b64_json"))
                if (d0.optString("url").isNotEmpty()) return Red.pedir(d0.optString("url"), timeoutMs = 120_000).datos
                fallos.add("FreeLLMAPI no devolvió imagen")
            } catch (e: Exception) { fallos.add("FreeLLMAPI: ${e.message}") }
        } else fallos.add("FreeLLMAPI sin configurar")
        fallos.add("en el móvil no hay modelo de imagen local")
        falla(503, "No hay IA de imagen disponible (" + fallos.joinToString("; ") + ")")
    }

    // ------------------------------------------------------------ estado y rutas
    private fun todosAgentes(): List<JSONObject> = n.agentes.todos()

    fun estado(): JSONObject {
        val ags = todosAgentes()
        val asignados = ags.associate { it.optString("id") to (deAgente(it)?.getString("id") ?: "") }
        return jo("avatares" to JSONArray(lista().map { resumen(it) }),
            "agentes" to JSONArray(ags.map { jo("id" to it.optString("id"), "nombre" to it.optString("name"), "color" to it.optString("color"),
                "icono" to it.optString("icon"), "avatar" to asignados[it.optString("id")], "elegido" to it.optString("avatar")) }),
            "ia" to n.config.texto("avatares_animados.ia"), "yo" to n.config.texto("avatares_animados.yo"),
            "estados" to JSONArray(ESTADOS), "etiquetas" to JSONObject(ETIQUETAS), "respaldo" to JSONObject(RESPALDO), "formato" to "svg",
            "conjuntos" to JSONArray(Retrato.CONJUNTOS), "pieles" to JSONArray(Retrato.PIELES), "pelos" to JSONArray(Retrato.PELOS), "ffmpeg" to false, "miniaturas" to true)
    }

    private fun asignar(aid: String, quien: String) {
        if (aid.isNotEmpty() && cargar(aid) == null) falla(404, "No existe el avatar $aid")
        when {
            quien == "ia" || quien == "yo" -> n.config.poner("avatares_animados.$quien", aid)
            quien.startsWith("agente:") -> {
                val ag = n.agentes.obtener(quien.substringAfter(":")) ?: throw IllegalArgumentException("No existe ese agente")
                n.agentes.guardar(JSONObject(ag.toString()).put("avatar", if (aid == idDeAgente(ag.optString("id"))) "" else aid))
            }
            else -> throw IllegalArgumentException("Asigna a «ia», «yo» o «agente:<id>»")
        }
    }

    private fun exigirAdmin(p: Peticion) { if (!p.admin) falla(403, "Requiere modo administrador") }

    fun registrar(s: ServidorHttp) {
        s.get("/api/avatares-animados") { _ -> estado() }
        s.get("/api/avatares-animados-escena") { _ ->
            val ags = JSONObject(); todosAgentes().forEach { ags.put(it.optString("id"), aspectoEscena(deAgente(it))) }
            jo("agentes" to ags, "yo" to escenaYo())
        }
        s.get("/api/avatares-animados/{aid}/f/{rel:path}") { p ->
            val aid = p.p("aid"); val rel = p.p("rel")
            var f = fichero(aid, rel) ?: falla(404, "Fichero no válido")
            if (!f.exists()) f = generarClip(aid, rel)?.takeIf { it.exists() } ?: falla(404, "No existe")
            Respuesta(200, TIPOS[ext(f.name)] ?: ServidorHttp.tipoMime(f.name), fichero = f, cabeceras = mapOf("Cache-Control" to "public, max-age=86400"))
        }
        s.post("/api/avatares-animados/crear") { p ->
            exigirAdmin(p)
            val f = p.formulario()
            val nombre = f["nombre"]?.texto.orEmpty(); val peticion = f["peticion"]?.texto.orEmpty().trim()
            val color = f["color"]?.texto?.ifEmpty { null } ?: "#00f0ff"
            var datos = f["imagen"]?.datos ?: ByteArray(0)
            if (datos.isEmpty() && peticion.isNotEmpty()) datos = imagenConIa(peticion)
            val a = if (datos.isNotEmpty()) crearDesdeImagen(nombre.ifEmpty { if (peticion.isNotEmpty()) peticion.take(40) else "Mi avatar" }, datos, color)
            else {
                var asp = try { JSONObject(f["aspecto"]?.texto.orEmpty().ifEmpty { "{}" }) } catch (_: Exception) { JSONObject() }
                if (asp.length() == 0) asp = Retrato.aspectoPorDefecto(java.lang.Long.toHexString(java.util.Random().nextLong()), color)
                if (!asp.has("fondo")) asp.put("fondo", color)
                crearRetrato(nombre.ifEmpty { "Personaje" }, asp)
            }
            f["agente"]?.texto?.takeIf { it.isNotEmpty() }?.let { asignar(a.getString("id"), "agente:$it") }
            estado().put("avatar", resumen(a))
        }
        s.post("/api/avatares-animados/importar") { p ->
            exigirAdmin(p)
            val f = p.formulario()
            val ficheros = LinkedHashMap<String, ByteArray>()
            f.values.filter { it.nombre == "ficheros" && it.fichero != null }.forEach { ficheros[(it.fichero ?: "fichero").replace('\\', '/')] = it.datos }
            val creados = importarFicheros(ficheros, f["nombre"]?.texto.orEmpty())
            estado().put("importados", JSONArray(creados.map { resumen(it) }))
        }
        s.post("/api/avatares-animados/importar-carpeta") { p ->
            exigirAdmin(p)
            estado().put("importados", JSONArray(importarCarpeta(p.json().optString("ruta")).map { resumen(it) }))
        }
        s.post("/api/avatares-animados/asignar") { p ->
            exigirAdmin(p)
            val d = p.json(); if (!d.has("quien")) falla(422, "Falta «quien»")
            asignar(d.optString("avatar"), d.optString("quien")); estado()
        }
        s.get("/api/avatares-animados/miniaturas.zip") { p ->
            val ag = p.query["agentes"] in setOf("1", "true")
            val (orden, nombres, colores) = seleccion(p.query["ids"].orEmpty(), ag)
            if (orden.isEmpty()) falla(404, "No hay avatares")
            val lado = (p.query["lado"]?.toIntOrNull() ?: 256).coerceIn(48, 512)
            Respuesta(200, "application/zip", zipMiniaturas(orden, lado, nombres, colores),
                mapOf("Content-Disposition" to "attachment; filename=\"${if (ag) "miniaturas-agentes.zip" else "miniaturas-avatares.zip"}\""))
        }
        s.get("/api/avatares-animados/hoja.png") { p ->
            // en el movil la hoja sale en SVG (la misma ruta que el escritorio)
            val (orden, nombres, colores) = seleccion(p.query["ids"].orEmpty(), p.query["agentes"] !in setOf("0", "false"))
            val fichas = orden.mapNotNull { aid ->
                val a = cargar(aid) ?: return@mapNotNull null
                val svg = try { miniatura(aid, 512, recorte = true) } catch (_: Exception) { return@mapNotNull null }
                Triple(svg, nombres[aid] ?: a.optString("name", aid), colores[aid] ?: a.optJSONObject("aspecto")?.optString("fondo", "#00f0ff") ?: "#00f0ff")
            }
            if (fichas.isEmpty()) falla(404, "No hay avatares")
            Respuesta(200, "image/svg+xml", Retrato.hoja(fichas, (p.query["lado"]?.toIntOrNull() ?: 192).coerceIn(64, 384)).toByteArray())
        }
        s.get("/api/avatares-animados/{aid}/miniatura") { p ->
            val svg = miniatura(p.p("aid"), p.query["lado"]?.toIntOrNull() ?: 96, p.query["estado"].orEmpty(), p.query["recorte"] in setOf("1", "true"))
            val cab = HashMap(mapOf("Cache-Control" to "public, max-age=86400"))
            if (p.query["descargar"] in setOf("1", "true")) cab["Content-Disposition"] = "attachment; filename=\"${p.p("aid")}-miniatura.svg\""
            Respuesta(200, "image/svg+xml", svg.toByteArray(), cab)
        }
        s.post("/api/avatares-animados/{aid}/miniaturas") { p -> jo("avatar" to resumen(exigir(p.p("aid")))) }
        s.get("/api/avatares-animados/{aid}/exportar") { p ->
            val (nombre, datos) = exportar(p.p("aid"))
            Respuesta(200, "application/zip", datos, mapOf("Content-Disposition" to "attachment; filename=\"$nombre\""))
        }
        s.post("/api/avatares-animados/{aid}/imagen") { p ->
            exigirAdmin(p)
            val img = p.formulario()["imagen"] ?: falla(422, "Falta la imagen")
            cambiarImagen(p.p("aid"), img.datos); estado()
        }
        s.post("/api/avatares-animados/{aid}/clip/{est}") { p ->
            exigirAdmin(p)
            val f = p.formulario(); val c = f["clip"] ?: falla(422, "Falta el clip")
            ponerClip(p.p("aid"), p.p("est"), c.fichero ?: "clip.mp4", c.datos, f["oscuro"]?.texto in setOf("true", "1", "on")); estado()
        }
        s.delete("/api/avatares-animados/{aid}/clip/{est}") { p ->
            exigirAdmin(p); quitarClip(p.p("aid"), p.p("est"), p.query["oscuro"] in setOf("true", "1")); estado()
        }
        s.post("/api/avatares-animados/{aid}") { p ->
            exigirAdmin(p)
            val aid = p.p("aid"); val b = p.json()
            if (b.has("nombre")) renombrar(aid, b.optString("nombre"))
            b.optJSONObject("aspecto")?.let { cambiarAspecto(aid, it) }
            if (b.has("marcas")) marcarCara(aid, b.optJSONObject("marcas"))
            if (b.optBoolean("rehacer")) rehacer(aid)
            estado()
        }
        s.delete("/api/avatares-animados/{aid}") { p ->
            exigirAdmin(p)
            val aid = p.p("aid")
            for (ag in todosAgentes()) if (ag.optString("avatar") == aid) n.agentes.guardar(JSONObject(ag.toString()).put("avatar", ""))
            for (k in listOf("ia", "yo")) if (n.config.texto("avatares_animados.$k") == aid) n.config.poner("avatares_animados.$k", "")
            val a = cargar(aid)
            val agId = a?.optJSONObject("auto")?.optString("agente").orEmpty()
            val ag = if (a?.optString("origen") == "agente") n.agentes.obtener(agId.ifEmpty { aid.removePrefix("agente-") }) else null
            if (ag != null) restablecerAgente(ag) else borrar(aid)
            estado()
        }
    }
}
