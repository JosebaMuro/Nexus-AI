package ai.agente.ia.nucleo

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Random
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Estudio: imagen (compositor de escenas), analisis de imagen (modelo con vision o estadisticas), musica procedural
 * con WAV y MIDI (nexus/media/music.py), mejorador de prompts (prompt_enhancer.py), voz con el motor del sistema y
 * video Motion JPEG en AVI (media/video.py). Todo sin red y sin modelos extra.
 */

object Musica {
    const val SR = 32000
    val NOTAS = listOf("Do", "Do#", "Re", "Re#", "Mi", "Fa", "Fa#", "Sol", "Sol#", "La", "La#", "Si")
    val ESCALAS = mapOf("major" to intArrayOf(0, 2, 4, 5, 7, 9, 11), "minor" to intArrayOf(0, 2, 3, 5, 7, 8, 10),
        "dorian" to intArrayOf(0, 2, 3, 5, 7, 9, 10), "phrygian" to intArrayOf(0, 1, 3, 5, 7, 8, 10))
    data class Animo(val modo: String, val tempo: IntRange, val prog: IntArray, val lead: String, val pad: String, val drums: String, val arp: Boolean)
    val ANIMOS = mapOf(
        "feliz" to Animo("major", 112..127, intArrayOf(0, 4, 5, 3), "pluck", "soft", "pop", false),
        "triste" to Animo("minor", 64..77, intArrayOf(0, 5, 2, 6), "sine", "warm", "none", false),
        "epica" to Animo("minor", 88..99, intArrayOf(0, 5, 2, 6), "brass", "strings", "epic", true),
        "calma" to Animo("major", 70..83, intArrayOf(0, 5, 1, 4), "sine", "warm", "soft", false),
        "misterio" to Animo("phrygian", 80..91, intArrayOf(0, 1, 0, 6), "sine", "dark", "soft", true),
        "electronica" to Animo("minor", 120..127, intArrayOf(0, 5, 3, 4), "saw", "soft", "edm", true),
        "jazz" to Animo("dorian", 96..115, intArrayOf(1, 4, 0, 5), "sine", "warm", "soft", false))
    val CLAVES = mapOf(
        "feliz" to "feliz alegre happy alegria fiesta verano sol positiva upbeat divertida pop",
        "triste" to "triste sad melancolica melancolia lluvia nostalgia llanto lenta",
        "epica" to "epica epic heroica batalla cine cinematografica orquestal aventura poderosa trailer",
        "calma" to "calma relajante tranquila relax chill paz meditacion dormir lofi suave ambient",
        "misterio" to "misterio misteriosa oscura terror suspense tensa dark horror noche",
        "electronica" to "electronica cyberpunk futurista synthwave techno edm dance robot neon espacial",
        "jazz" to "jazz swing blues bar cafe")

    fun animo(prompt: String): String {
        val p = Texto.normalizar(prompt)
        val puntos = CLAVES.mapValues { (_, kw) -> kw.split(" ").count { it in p } }
        val mejor = puntos.maxByOrNull { it.value }!!
        return if (mejor.value > 0) mejor.key else "calma"
    }

    private fun freq(n: Double) = 440.0 * 2.0.pow((n - 69) / 12)

    private fun adsr(n: Int, a: Double, d: Double, s: Double, r: Double): DoubleArray {
        val an = (a * SR).toInt(); val dn = (d * SR).toInt(); val rn = (r * SR).toInt(); val sn = max(0, n - an - dn - rn)
        return DoubleArray(n) { i -> when {
            i < an -> i.toDouble() / max(1, an)
            i < an + dn -> 1 + (s - 1) * (i - an) / max(1, dn)
            i < an + dn + sn -> s
            i < an + dn + sn + rn -> s * (1 - (i - an - dn - sn).toDouble() / max(1, rn))
            else -> 0.0 } }
    }

    private fun osc(tipo: String, f: Double, n: Int, rng: Random): DoubleArray {
        val fases = if (tipo == "strings") DoubleArray(3) { rng.nextDouble() * 6 } else null
        return DoubleArray(n) { i ->
            val t = i.toDouble() / SR; val ph = 2 * PI * f * t
            when (tipo) {
                "saw" -> (1..8).sumOf { k -> sin(k * ph) / k } * 0.5
                "square" -> (1..9 step 2).sumOf { k -> sin(k * ph) / k } * 0.6
                "brass" -> (sin(ph) + 0.5 * sin(2 * ph) + 0.3 * sin(3 * ph) + 0.15 * sin(4 * ph)) * 0.5
                "strings" -> listOf(-0.004, 0.0, 0.005).withIndex().sumOf { (j, dd) -> sin(2 * PI * f * (1 + dd) * t + fases!![j]) } / 3
                "pluck" -> (sin(ph) + 0.4 * sin(2 * ph)) * exp(-t * 6)
                "dark" -> (sin(ph) + 0.3 * sin(1.5 * ph)) * 0.7
                else -> sin(ph) + 0.15 * sin(2 * ph)
            }
        }
    }

    private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(a.size) { a[it] * b[it] }

    class Nota(val inicio: Double, val dur: Double, val nota: Int, val canal: Int)

    /** Compone y escribe WAV + MIDI en la carpeta dada; devuelve los datos de la pieza. */
    fun componer(prompt: String, segundos: Double?, carpeta: File, semilla0: Int? = null): JSONObject {
        val semilla = semilla0 ?: (CRC32().apply { update(prompt.toByteArray()) }.value.toInt() xor (System.currentTimeMillis() / 1000).toInt() and 0xFFFF)
        val rng = Random(semilla.toLong())
        val nombreAnimo = animo(prompt); val m = ANIMOS[nombreAnimo]!!
        val tempo = m.tempo.first + rng.nextInt(m.tempo.last - m.tempo.first + 1)
        val raiz = intArrayOf(57, 60, 62, 64, 65, 67)[rng.nextInt(6)]
        val escala = ESCALAS[m.modo]!!
        val beat = 60.0 / tempo
        val compases = if (segundos == null || segundos <= 0) 16 else max(4, (segundos / (beat * 4)).toInt())
        val total = (compases * 4 * beat * SR).toInt() + SR * 2
        val izq = DoubleArray(total); val der = DoubleArray(total)
        val notas = ArrayList<Nota>()
        fun grado(d: Int, oct: Int = 0) = raiz + escala[Math.floorMod(d, 7)] + 12 * (Math.floorDiv(d, 7) + oct)
        fun poner(sig: DoubleArray, inicio: Double, pan: Double = 0.0, ganancia: Double = 1.0) {
            val i = (inicio * beat * SR).toInt(); val j = min(total, i + sig.size)
            val gi = ganancia * (1 - max(0.0, pan)); val gd = ganancia * (1 + min(0.0, pan))
            for (k in i until j) { izq[k] += sig[k - i] * gi; der[k] += sig[k - i] * gd }
        }
        var prev = 7
        val bombo = run { val n = (0.35 * SR).toInt(); DoubleArray(n) { i -> val t = i.toDouble() / SR; sin(2 * PI * (50 + 120 * exp(-t * 30)) * t) * exp(-t * 9) } }
        fun caja(): DoubleArray { val n = (0.2 * SR).toInt(); return DoubleArray(n) { i -> val t = i.toDouble() / SR; (rng.nextGaussian() * 0.6 + sin(2 * PI * 190 * t) * 0.4) * exp(-t * 18) } }
        fun charles(): DoubleArray { val n = (0.05 * SR).toInt(); val x = DoubleArray(n) { rng.nextGaussian() }
            return DoubleArray(n) { i -> val med = (max(0, i - 2) .. min(n - 1, i + 1)).sumOf { x[it] } / 4; (x[i] - med) * exp(-i.toDouble() / SR * 80) } }
        for (bar in 0 until compases) {
            val gc = m.prog[bar % m.prog.size]
            val acorde = intArrayOf(grado(gc), grado(gc + 2), grado(gc + 4))
            val b0 = bar * 4.0
            var n = (4 * beat * SR).toInt()
            for (nota in acorde) {
                val tipo = when (m.pad) { "strings" -> "strings"; "dark" -> "dark"; else -> "sine" }
                poner(mul(osc(tipo, freq(nota - 12.0), n, rng), adsr(n, 0.3, 0.5, 0.6, 0.6)), b0, rng.nextDouble() * 0.8 - 0.4, 0.10)
                notas.add(Nota(b0, 4.0, nota - 12, 1))
            }
            val paso = if (tempo < 90) 2 else 1
            for (q in 0 until 4 step paso) {
                n = (beat * SR * paso * 0.9).toInt()
                poner(mul(osc("square", freq(acorde[0] - 24.0), n, rng), adsr(n, 0.005, 0.1, 0.5, 0.08)), b0 + q, 0.0, 0.16)
                notas.add(Nota(b0 + q, 0.9, acorde[0] - 24, 2))
            }
            if (m.arp) for (s in 0 until 8) {
                val nota = acorde[s % 3] + if (s >= 4) 12 else 0
                n = (beat * SR * 0.45).toInt()
                poner(mul(osc("pluck", freq(nota.toDouble()), n, rng), adsr(n, 0.002, 0.05, 0.3, 0.1)), b0 + s * 0.5, if (s % 2 == 1) 0.5 else -0.5, 0.08)
            }
            if (bar % 8 < 6 || compases < 8) {
                var t = 0.0
                while (t < 4) {
                    val opciones = if (tempo < 100) doubleArrayOf(0.5, 1.0, 1.0, 1.5, 2.0) else doubleArrayOf(0.5, 0.5, 1.0, 1.0)
                    val dur = opciones[rng.nextInt(opciones.size)]
                    if (rng.nextDouble() < 0.15) { t += dur; continue }
                    val objetivo = if (t == 0.0 || t == 2.0) gc + intArrayOf(0, 2, 4)[rng.nextInt(3)] + 7 else prev + intArrayOf(-2, -1, 1, 2, 0)[rng.nextInt(5)]
                    prev = objetivo.coerceIn(4, 13)
                    val nota = grado(prev)
                    n = (dur * beat * SR).toInt()
                    poner(mul(osc(m.lead, freq(nota.toDouble()), n, rng), adsr(n, 0.01, 0.12, 0.6, min(0.25, dur * beat * 0.4))), b0 + t, 0.1, 0.22)
                    notas.add(Nota(b0 + t, dur, nota, 0))
                    t += dur
                }
            }
            if (m.drums != "none") {
                val g = mapOf("soft" to 0.35, "pop" to 0.6, "edm" to 0.75, "epic" to 0.8)[m.drums] ?: 0.5
                for (q in 0 until 4) {
                    if (m.drums == "edm" || q == 0 || q == 2 || (m.drums == "epic" && q == 3)) poner(bombo, b0 + q, 0.0, g)
                    if ((q == 1 || q == 3) && m.drums != "soft") poner(caja(), b0 + q, 0.0, g * 0.5)
                    if (m.drums in setOf("pop", "edm", "soft")) poner(charles(), b0 + q + 0.5, 0.3, g * 0.25)
                }
                if (m.drums == "epic" && bar % 4 == 3) for (i in 0 until 4) poner(caja(), b0 + 3 + i * 0.25, 0.0, g * 0.35)
            }
        }
        // paso bajo suave, fundido final y normalizado
        for (c in listOf(izq, der)) {
            val k = 2; val nucleo = DoubleArray(k * 4) { exp(-it.toDouble() / k) }; val sum = nucleo.sum()
            val copia = c.copyOf()
            for (i in c.indices) { var s = 0.0; for (j in nucleo.indices) { val idx = i + j - nucleo.size / 2; if (idx in c.indices) s += copia[idx] * nucleo[j] }
                c[i] = s / sum * 0.5 + copia[i] * 0.5 }
        }
        val fundido = (1.5 * SR).toInt()
        for (i in 0 until fundido) { val f = 1 - i.toDouble() / fundido; izq[total - fundido + i] *= f; der[total - fundido + i] *= f }
        var pico = 1e-6; for (i in 0 until total) pico = max(pico, max(abs(izq[i]), abs(der[i])))
        val esc = 0.9 / pico
        val nombre = "${System.currentTimeMillis() / 1000}_${Texto.normalizar(prompt).replace(Regex("[^a-z0-9]+"), "-").take(30).trim('-').ifEmpty { "tema" }}"
        carpeta.mkdirs()
        val wav = File(carpeta, "$nombre.wav"); val mid = File(carpeta, "$nombre.mid")
        escribirWav(wav, total, 2) { i, ch -> (if (ch == 0) izq[i] else der[i]) * esc }
        mid.writeBytes(midi(notas, tempo))
        val modo = when (m.modo) { "major" -> "mayor"; "minor" -> "menor"; else -> m.modo }
        return jo("engine" to "procedural", "path" to wav.path, "url" to "/outputs/music/${wav.name}", "midi_url" to "/outputs/music/${mid.name}",
            "mood" to nombreAnimo, "tempo" to tempo, "key" to "${NOTAS[raiz % 12]} $modo", "duration" to redondeo(total.toDouble() / SR, 1),
            "bars" to compases, "seed" to semilla)
    }

    fun escribirWav(f: File, muestras: Int, canales: Int, sr: Int = SR, valor: (Int, Int) -> Double) {
        val datos = muestras * canales * 2
        val b = java.nio.ByteBuffer.allocate(44 + datos).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + datos).put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(canales.toShort()).putInt(sr).putInt(sr * canales * 2).putShort((canales * 2).toShort()).putShort(16)
            .put("data".toByteArray()).putInt(datos)
        for (i in 0 until muestras) for (c in 0 until canales) b.putShort((valor(i, c).coerceIn(-1.0, 1.0) * 32767).toInt().toShort())
        f.writeBytes(b.array())
    }

    fun midi(notas: List<Nota>, tempo: Int, tpq: Int = 480): ByteArray {
        data class Ev(val t: Int, val st: Int, val nota: Int, val vel: Int)
        val ev = ArrayList<Ev>()
        for (x in notas) { ev.add(Ev((x.inicio * tpq).toInt(), 0x90 or x.canal, x.nota, 90)); ev.add(Ev(((x.inicio + x.dur) * tpq).toInt(), 0x80 or x.canal, x.nota, 0)) }
        ev.sortWith(compareBy({ it.t }, { if (it.st and 0xF0 == 0x90) 1 else 0 }))
        val pista = ByteArrayOutputStream()
        fun vlq(v0: Int) { var v = v0; val o = arrayListOf(v and 0x7F); while (v > 0x7F) { v = v shr 7; o.add(0, (v and 0x7F) or 0x80) }; o.forEach { pista.write(it) } }
        val us = 60_000_000 / tempo
        pista.write(byteArrayOf(0, 0xFF.toByte(), 0x51, 3, (us shr 16).toByte(), (us shr 8).toByte(), us.toByte()))
        var ultimo = 0
        for (e in ev) { vlq(e.t - ultimo); pista.write(e.st); pista.write(e.nota and 0x7F); pista.write(e.vel); ultimo = e.t }
        pista.write(byteArrayOf(0, 0xFF.toByte(), 0x2F, 0))
        val p = pista.toByteArray()
        val out = java.nio.ByteBuffer.allocate(22 + p.size)
        out.put("MThd".toByteArray()).putInt(6).putShort(0).putShort(1).putShort(tpq.toShort()).put("MTrk".toByteArray()).putInt(p.size).put(p)
        return out.array()
    }
}

object Mejorador {
    val ESTILOS = linkedMapOf(
        "cinematografico" to "cinematic still, dramatic lighting, shallow depth of field, film grain, anamorphic",
        "fotorrealista" to "photorealistic, ultra detailed, natural lighting, 85mm lens, high dynamic range",
        "anime" to "anime style, clean line art, vibrant colors, cel shading, studio quality",
        "oleo" to "oil painting, thick brush strokes, rich textures, classical composition",
        "acuarela" to "watercolor painting, soft washes, paper texture, delicate colors",
        "cyberpunk" to "cyberpunk, neon lights, rain, reflections, futuristic city, high contrast",
        "fantasia" to "epic fantasy art, magical atmosphere, volumetric light, intricate details",
        "3d" to "3d render, octane render, global illumination, subsurface scattering, physically based",
        "pixel" to "pixel art, 16-bit, limited palette, crisp pixels",
        "gotico" to "dark gothic, moody, chiaroscuro, ornate details, eclipse light")
    const val CALIDAD = "highly detailed, sharp focus, masterpiece, best quality"
    const val NEGATIVO = "blurry, low quality, lowres, deformed, bad anatomy, extra fingers, watermark, text, signature, jpeg artifacts"
    private val ES_EN: Map<String, String> = ("un:a una:a el:the la:the los:the las:the de:of con:with y:and en:in sobre:on bajo:under entre:between " +
        "noche:night dia:day ciudad:city bosque:forest mar:sea playa:beach montana:mountain cielo:sky lluvia:rain nieve:snow niebla:fog sol:sun " +
        "luna:moon estrellas:stars estrella:star rio:river lago:lake castillo:castle templo:temple casa:house calle:street jardin:garden " +
        "flores:flowers flor:flower arbol:tree arboles:trees mujer:woman hombre:man nina:girl nino:boy gato:cat perro:dog dragon:dragon " +
        "caballo:horse pajaro:bird robot:robot astronauta:astronaut guerrero:warrior retrato:portrait paisaje:landscape cristal:crystal fuego:fire " +
        "agua:water hielo:ice oro:gold plata:silver rojo:red roja:red azul:blue verde:green negro:black negra:black blanco:white blanca:white " +
        "amarillo:yellow morado:purple violeta:violet rosa:pink naranja:orange gris:gray oscuro:dark oscura:dark brillante:glowing antiguo:ancient " +
        "antigua:ancient futurista:futuristic magico:magical grande:huge pequeno:small hermoso:beautiful hermosa:beautiful neon:neon tormenta:storm " +
        "atardecer:sunset amanecer:sunrise volando:flying nave:spaceship espacio:outer-space planeta:planet galaxia:galaxy nebulosa:nebula")
        .split(" ").associate { it.substringBefore(":") to it.substringAfter(":").replace("-", " ") }
    val PISTAS_MUSICA = mapOf(
        "epica" to "orchestral, epic taiko drums, brass, choir, 90 bpm, minor key, cinematic build-up",
        "triste" to "solo piano, soft strings, 70 bpm, minor key, melancholic, reverb",
        "feliz" to "upbeat pop, acoustic guitar, claps, 120 bpm, major key, bright",
        "calma" to "ambient pads, soft piano, 75 bpm, major key, lo-fi, relaxing",
        "misterio" to "dark ambient, low drones, sparse percussion, 85 bpm, phrygian mode, suspense",
        "electronica" to "synthwave, analog synths, arpeggios, 124 bpm, four-on-the-floor, neon",
        "jazz" to "jazz trio, upright bass, brushed drums, 110 bpm, dorian, swing")
    private val PLANTILLAS = mapOf(
        "image" to "Eres un experto en prompts para generadores de imagen. Reescribe la idea del usuario como UN prompt en ingles, conciso y visual: " +
            "sujeto, accion, entorno, estilo, iluminacion, color, composicion y calidad, separados por comas. Despues una linea 'NEGATIVE:' con lo que hay " +
            "que evitar. Formato exacto:\nPROMPT: ...\nNEGATIVE: ...",
        "music" to "Eres productor musical. Convierte la idea en una descripcion para un generador de musica: genero, estado de animo, instrumentos, " +
            "tempo (BPM), tonalidad y estructura. Una sola linea en espanol empezando por 'PROMPT:'.",
        "chat" to "Mejora la peticion del usuario para un asistente de IA sin cambiar su intencion: aclara el objetivo, anade contexto util, el formato " +
            "de respuesta deseado y restricciones. Responde solo con 'PROMPT:' seguido del prompt mejorado, en el mismo idioma del usuario.")

    fun pareceEspanol(t: String) = Regex("\\b(de|una|un|con|el|la|los|las|del|que|y|en|sobre|muy)\\b|[áéíóúñ¿¡]", RegexOption.IGNORE_CASE).containsMatchIn(t)
    fun traducir(t: String): String {
        var s = Regex("\\w+|[^\\w\\s]").findAll(t.lowercase()).joinToString(" ") { w -> ES_EN[w.value] ?: ES_EN[Texto.normalizar(w.value)] ?: w.value }
        s = s.replace(Regex("\\s+([,.;:!?])"), "$1").replace(Regex("\\b(a|the) (a|the)\\b"), "$1").replace(Regex("\\ba ([aeiou])"), "an $1")
        return s
    }

    fun reglas(texto: String, destino: String, estilo: String): JSONObject {
        val t = texto.trim()
        return when (destino) {
            "image" -> {
                val sujeto = if (pareceEspanol(t)) traducir(t) else t
                val partes = listOf(sujeto, ESTILOS[estilo] ?: estilo, "dramatic lighting, rich colors, centered composition", CALIDAD).filter { it.isNotEmpty() }
                jo("prompt" to partes.joinToString(", "), "negative" to NEGATIVO, "engine" to "reglas")
            }
            "music" -> { val a = Musica.animo(t); jo("prompt" to "${t.trimEnd('.')}. ${PISTAS_MUSICA[a] ?: ""}".trim(), "negative" to "", "engine" to "reglas", "mood" to a) }
            else -> jo("prompt" to "Objetivo: ${t.trimEnd('.')}.\nContexto: responde teniendo en cuenta lo que sabes de mi y de la conversacion.\n" +
                "Formato: estructura la respuesta con puntos claros y un resumen final breve.\nRestricciones: si falta informacion, indica los supuestos; no inventes datos.",
                "negative" to "", "engine" to "reglas")
        }
    }

    fun mejorar(n: Nucleo, texto0: String, destino0: String, estilo: String, usarLlm: Boolean): JSONObject {
        val texto = texto0.trim()
        if (texto.isEmpty()) return jo("prompt" to "", "negative" to "", "engine" to "vacio")
        val destino = if (destino0 in PLANTILLAS) destino0 else "image"
        if (usarLlm && n.llm.tieneModeloReal()) try {
            val extra = if (estilo.isNotEmpty()) "\nEstilo deseado: ${ESTILOS[estilo] ?: estilo}" else ""
            val raw = n.llm.completar("${PLANTILLAS[destino]}$extra\n\nIdea del usuario: $texto", 220).replace("**", "")
            val m = Regex("PROMPT:\\s*(.+?)(?:\\n\\s*NEGATIVE:|\\z)", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(raw)
            var prompt = (m?.groupValues?.get(1) ?: raw).trim().trim('"')
            val neg = Regex("NEGATIVE:\\s*(.+)", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)?.trim()
            if (prompt.length > 8) {
                if (destino == "image" && ESTILOS[estilo] != null && ESTILOS[estilo]!! !in prompt) prompt += ", " + ESTILOS[estilo]
                return jo("prompt" to prompt.take(900), "negative" to (neg ?: if (destino == "image") NEGATIVO else ""), "engine" to "llm")
            }
        } catch (_: Exception) {}
        return reglas(texto, destino, estilo)
    }
}

/** AVI con fotogramas JPEG (Motion JPEG): lo abren VLC, Android, Windows y los editores. */
class AviMjpeg(f: File, val w: Int, val h: Int, val fps: Int) {
    private val raf = RandomAccessFile(f, "rw").apply { setLength(0) }
    private val indice = ArrayList<IntArray>()
    private var maxFrame = 0
    private val moviPos: Long

    init { raf.write(cabecera(0, 0)); moviPos = raf.filePointer - 4 }

    private fun le(vararg v: Int): ByteArray { val b = java.nio.ByteBuffer.allocate(v.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); v.forEach { b.putInt(it) }; return b.array() }
    private fun le16(vararg v: Int): ByteArray { val b = java.nio.ByteBuffer.allocate(v.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN); v.forEach { b.putShort(it.toShort()) }; return b.array() }
    private fun cabecera(frames: Int, movi: Int): ByteArray {
        val avih = le(1_000_000 / fps, maxFrame * fps, 0, 0x10, frames, 0, 1, maxFrame, w, h, 0, 0, 0, 0)
        val strh = "vids".toByteArray() + "MJPG".toByteArray() + le(0) + le16(0, 0) + le(0, 1, fps, 0, frames, maxFrame, -1, 0) + le16(0, 0, w, h)
        val strf = le(40, w, h) + le16(1, 24) + "MJPG".toByteArray() + le(w * h * 3, 0, 0, 0, 0)
        val strl = "strl".toByteArray() + "strh".toByteArray() + le(strh.size) + strh + "strf".toByteArray() + le(strf.size) + strf
        val hdrl = "hdrl".toByteArray() + "avih".toByteArray() + le(avih.size) + avih + "LIST".toByteArray() + le(strl.size) + strl
        val idx = if (frames > 0) 8 + 16 * frames else 0
        return "RIFF".toByteArray() + le(4 + 8 + hdrl.size + 8 + 4 + movi + idx) + "AVI ".toByteArray() + "LIST".toByteArray() + le(hdrl.size) + hdrl +
            "LIST".toByteArray() + le(4 + movi) + "movi".toByteArray()
    }
    fun fotograma(jpeg: ByteArray) {
        val pos = (raf.filePointer - moviPos).toInt()
        raf.write("00dc".toByteArray()); raf.write(le(jpeg.size)); raf.write(jpeg); if (jpeg.size % 2 == 1) raf.write(0)
        indice.add(intArrayOf(pos, jpeg.size)); maxFrame = max(maxFrame, jpeg.size)
    }
    fun cerrar() {
        val movi = (raf.filePointer - moviPos - 4).toInt()
        raf.write("idx1".toByteArray()); raf.write(le(16 * indice.size))
        for ((pos, tam) in indice) { raf.write("00dc".toByteArray()); raf.write(le(0x10, pos, tam)) }
        raf.seek(0); raf.write(cabecera(indice.size, movi)); raf.close()
    }
}

class Medios(val n: Nucleo) {
    private val log = Log("medios")
    val salidas = File(n.plataforma.datos, "outputs")
    fun carpeta(tipo: String) = File(salidas, tipo).apply { mkdirs() }
    private fun slug(t: String) = Texto.normalizar(t).replace(Regex("[^a-z0-9]+"), "-").take(40).trim('-').ifEmpty { "imagen" }

    fun generarImagen(prompt: String, negativo: String = "", semilla0: Int? = null, tam: Int = 512): JSONObject {
        val t0 = System.nanoTime()
        val semilla = semilla0 ?: Random().nextInt(Int.MAX_VALUE)
        val abstracto = Escena.analizar(prompt).abstracto || !Escena.entendido(prompt)
        val lienzo = if (abstracto) Escena.procedural(prompt, semilla, tam) else Escena.componer(prompt, semilla, tam)
        val f = File(carpeta("images"), "${System.currentTimeMillis() / 1000}_${slug(prompt)}.png")
        f.writeBytes(lienzo.png())
        val motor = if (abstracto) "procedural" else "escena"
        val nota = if (abstracto) "Arte abstracto generado (no se han reconocido sujetos ni lugares en el prompt)."
        else "Escena compuesta sin modelo neuronal: dibuja la hora, el clima, el lugar y los sujetos que nombra el prompt."
        return jo("engine" to motor, "url" to "/outputs/images/${f.name}", "path" to f.path, "seed" to semilla,
            "seconds" to redondeo((System.nanoTime() - t0) / 1e9, 1), "note" to nota, "negative" to negativo)
    }

    fun estadisticas(img: Lienzo): JSONObject {
        val paso = max(1, max(img.w, img.h) / 128)
        val cuenta = HashMap<Int, Int>(); var brillo = 0.0; var bordes = 0.0; var k = 0
        var y = 0
        while (y < img.h) { var x = 0
            while (x < img.w) { val i = y * img.w + x
                val l = 0.299 * img.r(i) + 0.587 * img.g(i) + 0.114 * img.b(i); brillo += l; k++
                if (x + paso < img.w && y + paso < img.h) { val j = i + paso; val jj = i + paso * img.w
                    val lj = 0.299 * img.r(j) + 0.587 * img.g(j) + 0.114 * img.b(j); val ljj = 0.299 * img.r(jj) + 0.587 * img.g(jj) + 0.114 * img.b(jj)
                    bordes += (abs(l - lj) + abs(l - ljj)) / 2 }
                val q = ((img.r(i) shr 6) shl 4) or ((img.g(i) shr 6) shl 2) or (img.b(i) shr 6)
                cuenta[q] = (cuenta[q] ?: 0) + 1; x += paso }
            y += paso }
        val colores = cuenta.entries.sortedByDescending { it.value }.take(5).map { e ->
            val q = e.key; "#%02x%02x%02x".format(((q shr 4) and 3) * 85, ((q shr 2) and 3) * 85, (q and 3) * 85) }
        val b = brillo / max(1, k) / 255; val ed = bordes / max(1, k) / 255
        val animo = if (b > 0.6) "luminosa" else if (b < 0.35) "oscura" else "de luz media"
        val detalle = if (ed > 0.12) "muy detallada" else if (ed > 0.05) "con detalle moderado" else "suave/minimalista"
        return jo("size" to ja(img.w, img.h), "dominant_colors" to JSONArray(colores), "brightness" to redondeo(b, 2), "edge_density" to redondeo(ed, 3),
            "summary" to "Imagen ${img.w}x${img.h}, $animo, $detalle; colores dominantes ${colores.take(3).joinToString(", ")}.")
    }

    fun analizar(datos: ByteArray, pregunta: String): JSONObject {
        val img = n.plataforma.decodificarImagen(datos) ?: throw falla(400, "No se ha podido leer la imagen (PNG, JPEG o WebP)")
        val st = estadisticas(img)
        val conVision = !n.modelos.activo("llm")?.optString("mmproj").isNullOrEmpty()
        if (conVision) try {
            val b64 = java.util.Base64.getEncoder().encodeToString(n.plataforma.jpeg(reducir(img, 896), 88) ?: img.png())
            val msg = jo("role" to "user", "content" to pregunta.ifEmpty { "Describe esta imagen con detalle en espanol." }, "images" to ja(b64))
            val r = n.llm.charlar(listOf(msg), "local", OpcionesLlm(maxTokens = 400, cuerpoExtra = null)) {}
            if (r.isNotBlank()) return jo("engine" to "vision-llm", "description" to r, "stats" to st)
        } catch (e: Exception) { log.aviso("analisis con vision fallo: ${e.message}") }
        return jo("engine" to "estadisticas", "description" to st.getString("summary"), "stats" to st)
    }

    fun reducir(img: Lienzo, lado: Int): Lienzo {
        val f = max(img.w, img.h).toDouble() / lado
        if (f <= 1) return img
        val w = (img.w / f).toInt(); val h = (img.h / f).toInt(); val o = Lienzo(w, h)
        for (y in 0 until h) for (x in 0 until w) o.px[y * w + x] = img.px[min(img.h - 1, (y * f).toInt()) * img.w + min(img.w - 1, (x * f).toInt())]
        return o
    }

    fun musica(prompt: String, segundos: Double) = Musica.componer(prompt, segundos.coerceIn(4.0, 180.0), carpeta("music"))

    val FORMATOS = mapOf("16:9" to (1280 to 720), "720p" to (1280 to 720), "1080p" to (1920 to 1080), "9:16" to (720 to 1280), "1:1" to (1080 to 1080), "4:3" to (1024 to 768))

    /** Video de una secuencia de imagenes con zoom lento (Ken Burns) y fundidos; JPEG del sistema (Bitmap) o de ImageIO. */
    fun video(args: JSONObject): JSONObject {
        val t0 = System.nanoTime()
        val imgDir = carpeta("images")
        var rutas = args.optJSONArray("imagenes")?.textos()?.map { File(imgDir, it.substringAfterLast("/")) }?.filter { it.isFile } ?: emptyList()
        if (rutas.isEmpty()) rutas = (imgDir.listFiles() ?: emptyArray()).filter { it.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp") }
            .sortedByDescending { it.lastModified() }.take(args.optInt("ultimas", 6).coerceIn(1, 60)).reversed()
        if (rutas.isEmpty()) return jo("error" to "No hay imagenes: genera alguna en el Estudio o elige las de la galeria")
        val (w0, h0) = FORMATOS[args.optString("formato", "16:9")] ?: (1280 to 720)
        // en el movil se reduce a la mitad para que sea rapido
        val red = if (n.plataforma.esAndroid && w0 * h0 > 1280 * 720) 2 else 1
        val w = w0 / red; val h = h0 / red
        val fps = 24; val seg = args.optDouble("segundos", 3.0).coerceIn(0.5, 20.0); val trans = 0.8
        val titulo = args.optString("titulo", "video").ifEmpty { "video" }
        val out = File(carpeta("videos"), "${System.currentTimeMillis() / 1000}_${slug(titulo)}.avi")
        val imgs = rutas.mapNotNull { f -> n.plataforma.decodificarImagen(f.readBytes()) }
        if (imgs.isEmpty()) return jo("error" to "No se han podido leer las imagenes")
        val porImg = (seg * fps).toInt(); val nt = (trans * fps).toInt()
        val avi = AviMjpeg(out, w, h, fps)
        fun encuadre(img: Lienzo, t: Double, sentido: Int): Lienzo {
            val z = 1.0 + 0.08 * t
            val esc = max(w.toDouble() / img.w, h.toDouble() / img.h) * z
            val dx = (img.w * esc - w) * (if (sentido % 2 == 0) t else 1 - t); val dy = (img.h * esc - h) / 2
            val o = Lienzo(w, h)
            for (y in 0 until h) { val sy = ((y + dy) / esc).toInt().coerceIn(0, img.h - 1)
                for (x in 0 until w) o.px[y * w + x] = img.px[sy * img.w + ((x + dx) / esc).toInt().coerceIn(0, img.w - 1)] }
            return o
        }
        var fotogramas = 0
        imgs.forEachIndexed { k, img ->
            for (i in 0 until porImg) {
                val t = i.toDouble() / porImg
                var f = encuadre(img, t, k)
                if (k + 1 < imgs.size && i >= porImg - nt) {
                    val a = (i - (porImg - nt) + 1).toDouble() / (nt + 1)
                    val g = encuadre(imgs[k + 1], 0.0, k + 1)
                    val mix = Lienzo(w, h)
                    for (p in mix.px.indices) mix.px[p] = ((f.r(p) + (g.r(p) - f.r(p)) * a).toInt() shl 16) or ((f.g(p) + (g.g(p) - f.g(p)) * a).toInt() shl 8) or (f.b(p) + (g.b(p) - f.b(p)) * a).toInt()
                    f = mix
                }
                avi.fotograma(n.plataforma.jpeg(f, 85) ?: run { avi.cerrar(); out.delete(); return jo("error" to "Este equipo no puede codificar JPEG") })
                fotogramas++
            }
        }
        avi.cerrar()
        return jo("url" to "/outputs/videos/${out.name}", "path" to out.path, "imagenes" to imgs.size, "seconds" to redondeo(fotogramas.toDouble() / fps, 1),
            "width" to w, "height" to h, "fps" to fps, "frames" to fotogramas, "bytes" to out.length(), "tarda" to redondeo((System.nanoTime() - t0) / 1e9, 1))
    }

    fun listaSalidas(limite: Int): JSONObject {
        val ext = setOf("png", "jpg", "jpeg", "webp", "wav", "mid", "pdf")
        val o = JSONObject()
        for (tipo in listOf("images", "music", "docs"))
            o.put(tipo, JSONArray((carpeta(tipo).listFiles() ?: emptyArray()).filter { it.extension.lowercase() in ext }
                .sortedByDescending { it.lastModified() }.take(limite).map { "/outputs/$tipo/${it.name}" }))
        return o
    }

    fun videos(limite: Int) = JSONArray((carpeta("videos").listFiles() ?: emptyArray()).filter { it.extension.lowercase() in setOf("avi", "webm", "mp4") }
        .sortedByDescending { it.lastModified() }.take(limite).map { jo("url" to "/outputs/videos/${it.name}", "nombre" to it.name, "bytes" to it.length(), "ts" to it.lastModified() / 1000.0) })

    fun infoVoz(): JSONObject {
        val tts = if (n.plataforma.vocesSistema().length() > 0 || n.plataforma.esAndroid) listOf("sistema", "browser") else listOf("browser")
        val pt = n.config.texto("media.tts_engine", "auto")
        return jo("tts" to JSONArray(tts), "stt" to ja("browser"), "tts_active" to if (pt == "auto") tts[0] else if (pt in tts) pt else "browser",
            "stt_active" to "browser", "stt_model" to "")
    }

    fun registrar(s: ServidorHttp) {
        s.post("/api/image/generate") { p -> val d = p.json()
            generarImagen(d.optString("prompt").ifBlank { throw falla(422, "Falta el prompt") }, d.optString("negative"), if (d.has("seed") && !d.isNull("seed")) d.optInt("seed") else null) }
        s.post("/api/image/analyze") { p -> val f = p.formulario()
            val img = f["file"] ?: throw falla(422, "Falta la imagen"); analizar(img.datos, f["question"]?.texto ?: "") }
        s.post("/api/music/generate") { p -> val d = p.json(); musica(d.optString("prompt", "relajante"), d.optDouble("seconds", 20.0)).apply { remove("path") } }
        s.get("/api/outputs") { p -> listaSalidas(p.qEnt("limit", 60)) }
        s.post("/api/prompt/enhance") { p -> val d = p.json(); Mejorador.mejorar(n, d.optString("text"), d.optString("target", "image"), d.optString("style"), d.optBoolean("use_llm", true)) }
        s.get("/api/prompt/styles") { _ -> JSONObject(Mejorador.ESTILOS as Map<*, *>) }
        s.get("/api/voice") { _ -> infoVoz() }
        s.get("/api/voice/voces") { _ -> n.plataforma.vocesSistema() }
        s.post("/api/voice/tts") { p -> val d = p.json()
            val wav = if (n.config.texto("media.tts_engine", "auto") == "browser") null
                else n.plataforma.tts(d.optString("text").take(4000), d.optDouble("rate", 1.0), d.optString("voice"))
            if (wav == null) Respuesta(204, "text/plain", ByteArray(0), mapOf("X-TTS-Engine" to "browser"))
            else Respuesta(200, "audio/wav", wav, mapOf("X-TTS-Engine" to "sistema")) }
        s.post("/api/voice/stt") { _ -> jo("error" to "No hay motor de voz local; usa el reconocimiento del navegador", "engine" to "browser") }
        s.get("/api/video") { p -> videos(p.qEnt("limite", 40)) }
        s.post("/api/video/rapido") { p -> val r = video(p.json()); if (r.has("error")) throw falla(400, r.getString("error")); r }
        s.post("/api/video/guardar") { p -> val f = p.formulario(); val v = f["video"] ?: throw falla(422, "Falta el video")
            val ext = (v.fichero ?: "").substringAfterLast(".", "").lowercase().let { if (it in setOf("webm", "mp4")) it else if ("mp4" in v.tipo) "mp4" else "webm" }
            val titulo = f["titulo"]?.texto ?: "video"
            val out = File(carpeta("videos"), "${System.currentTimeMillis() / 1000}_${slug(titulo)}.$ext"); out.writeBytes(v.datos)
            jo("url" to "/outputs/videos/${out.name}", "nombre" to out.name, "bytes" to out.length()) }
        s.post("/api/avatar/upload") { p -> val f = p.formulario()["file"] ?: throw falla(422, "Falta el fichero")
            val nombre = (f.fichero ?: "").substringAfterLast("/").substringAfterLast("\\").ifEmpty { "avatar.glb" }
            if (!nombre.lowercase().let { it.endsWith(".glb") || it.endsWith(".gltf") || it.endsWith(".vrm") }) throw falla(400, "Formatos admitidos: GLB, GLTF (embebido) o VRM")
            if (f.datos.size > 200_000_000) throw falla(400, "Modelo demasiado grande (max. 200 MB)")
            val out = File(carpeta("avatars"), "${System.currentTimeMillis() / 1000}_${nombre.replace(Regex("[^A-Za-z0-9._-]+"), "_")}"); out.writeBytes(f.datos)
            jo("url" to "/outputs/avatars/${out.name}", "size" to f.datos.size) }
    }

    fun herramientas(s: Supervisor) {
        s.registrar(Herramienta("generate_image", "Genera una imagen a partir de una descripcion (hora, clima, lugar y sujetos con su color)",
            props("prompt" to tipo("string"), "negative" to tipo("string"), req = listOf("prompt")), "low", Ambito.INTERNO) { a, ctx ->
            generarImagen(a.getString("prompt"), a.optString("negative")) })
        s.registrar(Herramienta("compose_music", "Compone una pieza musical (estado de animo/estilo en el prompt) y devuelve WAV y MIDI",
            props("prompt" to tipo("string"), "seconds" to tipo("number", def = 20), req = listOf("prompt")), "low", Ambito.INTERNO) { a, _ ->
            musica(a.getString("prompt"), a.optDouble("seconds", 20.0)).apply { remove("path") } })
        s.registrar(Herramienta("enhance_prompt", "Mejora un prompt para imagen, musica o chat (estilo, detalle, calidad, traduccion)",
            props("text" to tipo("string"), "target" to tipo("string", "image | music | chat", "image"), "style" to tipo("string"), req = listOf("text")), "low", Ambito.INTERNO) { a, _ ->
            Mejorador.mejorar(n, a.getString("text"), a.optString("target", "image"), a.optString("style"), false) })
        s.registrar(Herramienta("crear_video", "Crea un video (AVI) con una secuencia de imagenes ya generadas: zoom lento y fundidos. Sin imagenes usa las ultimas",
            props("imagenes" to tipo("array", "rutas /outputs/images/..."), "ultimas" to tipo("integer", def = 6), "segundos" to tipo("number", def = 3),
                "formato" to tipo("string", "16:9 | 9:16 | 1:1 | 4:3 | 1080p", "16:9"), "titulo" to tipo("string")), "low", Ambito.INTERNO) { a, _ -> video(a) })
        s.registrar(Herramienta("analyze_image", "Describe una imagen de la carpeta de salidas o de Termux (ruta)",
            props("path" to tipo("string"), "question" to tipo("string"), req = listOf("path")), "low", Ambito.TERMUX) { a, _ ->
            val ruta = a.getString("path")
            val f = if (ruta.startsWith("/outputs/")) File(salidas, ruta.removePrefix("/outputs/")) else n.termux.real(ruta)
            if (!f.isFile) throw falla(404, "No existe: $ruta")
            analizar(f.readBytes(), a.optString("question")) })
    }
}
