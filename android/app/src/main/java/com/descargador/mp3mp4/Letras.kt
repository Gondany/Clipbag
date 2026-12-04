package com.descargador.mp3mp4

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.math.abs

data class LineaLetra(val ms: Long, val texto: String)

/**
 * texto: letra completa; lineas: con tiempos (letra sincronizada) o vacía si no los tiene.
 * ajusteMs: corrección de tiempo elegida por la persona (+ = la letra sale más tarde).
 */
data class Letra(val texto: String, val lineas: List<LineaLetra>, val id: Long = 0, val ajusteMs: Long = 0)

/**
 * Letras para cualquier canción: primero busca en LRCLIB (base de datos libre y gratuita de
 * letras, muchas sincronizadas); si no está, usa la que traiga guardada el MP3. Se guardan en el
 * celular para no volver a buscarlas.
 */
object Letras {
    private const val SIN_LETRA_REINTENTAR_MS = 3L * 24 * 3600 * 1000  // si no hubo, reintenta en 3 días
    private const val VERSION_BUSQUEDA = 3  // súbela cuando mejore la búsqueda: se reintentan las «sin letra»
    private val EN_VIVO = Regex("(?i)(en vivo|live|concierto|bellas artes|unplugged|ac[uú]stico|desde el|auditorio)")

    private fun carpeta(ctx: Context) = File(ctx.filesDir, "letras").apply { mkdirs() }

    fun clave(uri: Uri): String =
        MessageDigest.getInstance("SHA-1").digest(uri.toString().toByteArray()).joinToString("") { "%02x".format(it) }

    fun archivo(ctx: Context, uri: Uri) = File(carpeta(ctx), clave(uri) + ".json")

    fun olvidar(ctx: Context, uri: Uri) {
        archivo(ctx, uri).delete()
    }

    private fun leer(ctx: Context, uri: Uri): JSONObject? = try {
        archivo(ctx, uri).takeIf { it.exists() }?.let { JSONObject(it.readText()) }
    } catch (e: Exception) {
        archivo(ctx, uri).delete()
        null
    }

    private fun escribir(ctx: Context, uri: Uri, o: JSONObject) {
        try { archivo(ctx, uri).writeText(o.toString()) } catch (e: Exception) { }
    }

    /** Llamar fuera del hilo principal. */
    fun obtener(ctx: Context, uri: Uri, titulo: String, artista: String, duracionMs: Long): Letra? {
        val o = leer(ctx, uri)
        if (o != null) {
            // las guardadas por la versión anterior (sin «id») se vuelven a buscar con la elección mejorada
            if (!o.optBoolean("ninguna") && o.has("id")) return armar(o)
            if (!o.optBoolean("ninguna")) return buscarYGuardar(ctx, uri, titulo, artista, duracionMs, emptySet(), 0L) ?: armar(o)
            // «sin letra» anotado por una búsqueda más vieja: se vuelve a intentar con la mejorada
            if (o.optInt("v") >= VERSION_BUSQUEDA && System.currentTimeMillis() - o.optLong("fecha") < SIN_LETRA_REINTENTAR_MS) return null
        }
        return buscarYGuardar(ctx, uri, titulo, artista, duracionMs, emptySet(), 0L)
    }

    /**
     * «Probar otra versión»: descarta la letra actual y busca la siguiente que mejor encaje.
     * Si ya no quedan más, vuelve a empezar por la primera.
     */
    fun otraVersion(ctx: Context, uri: Uri, titulo: String, artista: String, duracionMs: Long): Letra? {
        val o = leer(ctx, uri)
        val descartadas = mutableSetOf<Long>()
        o?.optJSONArray("descartadas")?.let { a -> for (k in 0 until a.length()) descartadas += a.optLong(k) }
        o?.optLong("id")?.takeIf { it != 0L }?.let { descartadas += it }
        val nueva = buscarYGuardar(ctx, uri, titulo, artista, duracionMs, descartadas, 0L)
        if (nueva != null && nueva.id != 0L) return nueva
        return buscarYGuardar(ctx, uri, titulo, artista, duracionMs, emptySet(), 0L)  // dio la vuelta
    }

    /** Guarda el ajuste de tiempo de la letra de esta canción. */
    fun guardarAjuste(ctx: Context, uri: Uri, ajusteMs: Long) {
        val o = leer(ctx, uri) ?: return
        escribir(ctx, uri, o.put("ajuste", ajusteMs))
    }

    private fun buscarYGuardar(
        ctx: Context, uri: Uri, titulo: String, artista: String, duracionMs: Long, excluir: Set<Long>, ajuste: Long,
    ): Letra? {
        var redOk = true
        val enLinea = try { buscarEnLinea(titulo, artista, duracionMs, excluir) } catch (e: Exception) { redOk = false; null }
        val guardada = if (excluir.isEmpty()) Biblioteca.letra(ctx, uri) else null
        val o = JSONObject().put("fecha", System.currentTimeMillis()).put("ajuste", ajuste).put("descartadas", JSONArray(excluir.toList()))
        when {
            enLinea != null && enLinea.sinc.isNotBlank() ->
                o.put("texto", enLinea.plana.ifBlank { quitarTiempos(enLinea.sinc) }).put("sincronizada", enLinea.sinc).put("id", enLinea.id)
            guardada != null -> o.put("texto", guardada).put("sincronizada", "").put("id", 0L)
            enLinea != null && enLinea.plana.isNotBlank() -> o.put("texto", enLinea.plana).put("sincronizada", "").put("id", enLinea.id)
            else -> {
                // se buscó y de verdad no hay: no se vuelve a buscar en unos días (sin internet no se anota nada)
                if (redOk && excluir.isEmpty()) {
                    escribir(ctx, uri, JSONObject().put("fecha", System.currentTimeMillis()).put("ninguna", true).put("v", VERSION_BUSQUEDA))
                }
                return null
            }
        }
        escribir(ctx, uri, o)
        return armar(o)
    }

    private fun armar(o: JSONObject): Letra {
        val lineas = mutableListOf<LineaLetra>()
        val marca = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\]")
        for (linea in o.optString("sincronizada").lines()) {
            val tiempos = marca.findAll(linea).toList()
            if (tiempos.isEmpty()) continue
            val frase = linea.substring(tiempos.last().range.last + 1).trim()
            for (t in tiempos) {
                val ms = t.groupValues[1].toLong() * 60_000 + (t.groupValues[2].toDouble() * 1000).toLong()
                lineas += LineaLetra(ms, frase)
            }
        }
        lineas.sortBy { it.ms }
        return Letra(o.optString("texto").trim(), lineas, o.optLong("id"), o.optLong("ajuste"))
    }

    private fun quitarTiempos(s: String) = s.lines().joinToString("\n") { it.replace(Regex("\\[[^\\]]*\\]"), "").trim() }.trim()

    // ------------------------------------------------------------ LRCLIB
    /** Quita lo que estorba para buscar: «(Official Video)», «[Letra]», «ft. …», etc. */
    fun limpiar(t: String): String = t
        .replace('⧸', '/').replace('｜', '|')
        .replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]|【[^】]*】|『|』|「|」"), " ")
        .substringBefore(" | ")
        .replace(Regex("(?i)\\b(ft\\.?|feat\\.?|featuring)\\s.*$"), " ")
        .replace(Regex("(?i)\\b(official\\s*(music\\s*)?video|music[-\\s]video|video\\s*oficial|lyric[s]?\\s*video|letra|lyrics?|audio\\s*oficial|official\\s*audio|hd|4k|visualizer)\\b"), " ")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '-', '–', '—', '.', ',')

    private class Encontrada(val plana: String, val sinc: String, val id: Long)

    private fun buscarEnLinea(titulo: String, artista: String, duracionMs: Long, excluir: Set<Long>): Encontrada? {
        val dur = duracionMs / 1000.0
        val vivo = EN_VIVO.containsMatchIn(titulo)
        val limpio = limpiar(titulo)
        val art = limpiar(artista).takeUnless { it.isBlank() || it.equals("Artista desconocido", true) || it == "<unknown>" }.orEmpty()
        val intentos = mutableListOf<Pair<String, String>>()  // (canción, artista)
        // «Artista - Canción», también con el guion pegado («ClariS- ALIVE»), pero sin partir «Jay-Z»
        val partes = limpio.split(Regex("\\s+[-–—]\\s*|\\s*[-–—]\\s+"), limit = 2).map { it.trim() }.filter { it.isNotEmpty() }
        if (partes.size == 2) {
            intentos += partes[1] to partes[0]   // «Artista - Canción» (lo más común en YouTube)
            intentos += partes[0] to partes[1]
        }
        if (art.isNotBlank()) intentos += limpio to art
        var mejor: JSONObject? = null
        for ((cancion, quien) in intentos.distinct()) {
            if (cancion.isBlank()) continue
            mejor = elegir(pedir("https://lrclib.net/api/search?track_name=${cod(cancion)}&artist_name=${cod(quien)}"), dur, vivo, excluir, mejor)
            if (mejor != null && conTiempos(mejor) && puntaje(mejor, dur, vivo) < 6) break
        }
        // búsqueda general: a veces la versión con tiempos está guardada con otro nombre de artista
        if ((mejor == null || !conTiempos(mejor)) && limpio.isNotBlank()) {
            val q = if (art.isNotBlank() && partes.size < 2) "$art $limpio" else partes.joinToString(" ")
            mejor = elegir(pedir("https://lrclib.net/api/search?q=${cod(q)}"), dur, vivo, excluir, mejor)
        }
        val m = mejor ?: return null
        val id = m.optLong("id")
        if (m.optBoolean("instrumental")) return Encontrada("♪ Canción instrumental (sin letra) ♪", "", id)
        val plana = if (m.isNull("plainLyrics")) "" else m.optString("plainLyrics")
        val sinc = if (m.isNull("syncedLyrics")) "" else m.optString("syncedLyrics")
        if (plana.isBlank() && sinc.isBlank()) return null
        return Encontrada(plana, sinc, id)
    }

    private fun conTiempos(o: JSONObject) = !o.isNull("syncedLyrics") && o.optString("syncedLyrics").isNotBlank()

    /** De los resultados, la versión que mejor encaja con esta grabación. */
    private fun elegir(arr: JSONArray?, dur: Double, vivo: Boolean, excluir: Set<Long>, actual: JSONObject?): JSONObject? {
        var mejor = actual
        var puntos = actual?.let { puntaje(it, dur, vivo) } ?: Double.MAX_VALUE
        if (arr == null) return mejor
        for (k in 0 until arr.length()) {
            val o = arr.optJSONObject(k) ?: continue
            if (o.optLong("id") in excluir) continue
            val pts = puntaje(o, dur, vivo)
            if (pts < puntos) { mejor = o; puntos = pts }
        }
        return mejor?.takeIf { puntos < 1000 }
    }

    /**
     * Menos es mejor. Lo más importante es que dure casi lo mismo (si no, es otra grabación y la
     * letra se desfasa); luego que traiga tiempos, y que sea «en vivo» solo si la canción lo es.
     */
    private fun puntaje(o: JSONObject, dur: Double, vivo: Boolean): Double {
        val d = o.optDouble("duration", 0.0)
        val diferencia = if (dur > 0 && d > 0) abs(d - dur) else 4.0
        if (diferencia > 8) return 10_000.0  // otra versión de la canción
        val sinTiempos = if (conTiempos(o)) 0.0 else 12.0
        val sinLetra = if ((o.isNull("plainLyrics") || o.optString("plainLyrics").isBlank()) && sinTiempos > 0 && !o.optBoolean("instrumental")) 5000.0 else 0.0
        val esVivo = EN_VIVO.containsMatchIn(o.optString("trackName") + " " + o.optString("albumName"))
        val otroTipo = if (esVivo != vivo) 3.0 else 0.0
        return diferencia * 2.5 + sinTiempos + sinLetra + otroTipo
    }

    private fun cod(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun pedir(url: String): JSONArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 8000
            c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "Clipbag/1.3 (reproductor de musica)")
            if (c.responseCode != 200) null else JSONArray(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }
}
