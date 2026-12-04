package com.descargador.mp3mp4

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Spotify sin spotDL: lee los datos públicos del reproductor incrustado de Spotify
 * y busca cada canción en YouTube Music (como hace spotDL en la PC).
 */
object Spotify {
    data class Cancion(val id: String, val titulo: String, val artistas: List<String>, val duracionMs: Long) {
        val artista: String get() = artistas.firstOrNull().orEmpty()
        val nombre: String get() = listOf(artista, titulo).filter { it.isNotBlank() }.joinToString(" - ")
    }

    data class Coleccion(val nombre: String, val tipo: String, val canciones: List<Cancion>)

    private val patron =
        Regex("""(?:open\.spotify\.com/(?:intl-[a-zA-Z-]+/)?(?:embed/)?|spotify:)(track|album|playlist)[/:]([A-Za-z0-9]{22})""")
    private val datosPagina =
        Regex("""<script id="__NEXT_DATA__" type="application/json">(.+?)</script>""", RegexOption.DOT_MATCHES_ALL)

    fun esSpotify(url: String) = url.contains("spotify.com/", true) || url.startsWith("spotify:", true)

    private fun JSONObject.texto(clave: String) = if (isNull(clave)) "" else optString(clave)

    private fun descargarTexto(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 25000
        c.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"
        )
        c.setRequestProperty("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
        try {
            if (c.responseCode !in 200..299) throw IOException("Spotify respondió con el código ${c.responseCode}.")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    fun leer(url: String): Coleccion {
        val m = patron.find(url)
            ?: throw IOException("No reconozco este link de Spotify. Sirven canciones, álbumes y playlists.")
        val (tipo, id) = m.destructured
        val html = descargarTexto("https://open.spotify.com/embed/$tipo/$id")
        val json = datosPagina.find(html)?.groupValues?.get(1)
            ?: throw IOException("No se pudo leer este link de Spotify. Revisa que esté bien copiado y que sea público.")
        val entidad = JSONObject(json).getJSONObject("props").getJSONObject("pageProps")
            .getJSONObject("state").getJSONObject("data").getJSONObject("entity")
        val nombre = entidad.texto("name").ifBlank { entidad.texto("title") }
        if (tipo == "track") {
            val lista = entidad.optJSONArray("artists") ?: JSONArray()
            val artistas = (0 until lista.length()).map { lista.getJSONObject(it).texto("name") }
                .filter { it.isNotBlank() }
            return Coleccion(nombre, tipo, listOf(Cancion(id, nombre, artistas, entidad.optLong("duration"))))
        }
        val pistas = entidad.optJSONArray("trackList") ?: JSONArray()
        val canciones = (0 until pistas.length()).map { i ->
            val t = pistas.getJSONObject(i)
            Cancion(
                id = t.texto("uri").substringAfterLast(":"),
                titulo = t.texto("title"),
                artistas = t.texto("subtitle").split(",").map { it.trim() }.filter { it.isNotEmpty() },
                duracionMs = t.optLong("duration"),
            )
        }.filter { it.id.isNotBlank() && it.titulo.isNotBlank() }
        if (canciones.isEmpty()) throw IOException("Este link de Spotify no tiene canciones disponibles.")
        return Coleccion(nombre, tipo, canciones)
    }

    // Versiones que no queremos, salvo que la canción de Spotify también lo diga
    private val evitar = listOf(
        "remix", "live", "en vivo", "sped up", "speed up", "slowed", "nightcore", "karaoke", "cover",
        "instrumental", "8d", "reverb", "acapella", "a cappella", "fast", "tiktok", "bass boosted",
    ).map { Regex("\\b${Regex.escape(it)}\\b", RegexOption.IGNORE_CASE) }

    /** Busca la canción en YouTube Music y elige la versión cuya duración coincide. */
    fun buscarEnYoutube(c: Cancion): String? {
        val segundos = c.duracionMs / 1000.0
        var respaldo: String? = null
        var mejor: Pair<String, Double>? = null
        val consulta = URLEncoder.encode(listOf(c.artista, c.titulo).joinToString(" ").trim(), "UTF-8")
        for (seccion in listOf("songs", "videos")) {
            if (Motor.cancelado) return null
            val busqueda = YoutubeDLRequest("https://music.youtube.com/search?q=$consulta#$seccion")
                .addOption("--flat-playlist").addOption("--playlist-items", "1-5").addOption("-J")
            Motor.cacheDirGlobal?.let { busqueda.addOption("--cache-dir", it) }
            val datos = try {
                JSONObject(YoutubeDL.execute(busqueda, Motor.PROCESO, false, null).out)
            } catch (e: YoutubeDL.CanceledException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            val entradas = datos.optJSONArray("entries") ?: continue
            val ids = (0 until entradas.length()).map { entradas.getJSONObject(it) }
                .filter { e ->
                    val t = e.texto("title")
                    evitar.none { it.containsMatchIn(t) && !it.containsMatchIn(c.titulo) }
                }
                .map { it.texto("id") }.filter { it.isNotBlank() }.take(3)
            if (ids.isEmpty()) continue
            if (respaldo == null) respaldo = "https://music.youtube.com/watch?v=${ids.first()}"
            if (segundos <= 0) return respaldo

            val duraciones = YoutubeDLRequest(ids.map { "https://music.youtube.com/watch?v=$it" })
                .addOption("--skip-download").addOption("--no-warnings").addOption("--ignore-errors")
                .addOption("-O", "%(id)s|%(duration)s").addOption("--extractor-args", Motor.SIN_JS)
            val salida = try {
                YoutubeDL.execute(duraciones, Motor.PROCESO, false, null).out
            } catch (e: YoutubeDL.CanceledException) {
                throw e
            } catch (e: YoutubeDLException) {
                ""
            }
            for (l in salida.lines()) {
                val partes = l.trim().split("|")
                if (partes.size != 2) continue
                val dur = partes[1].toDoubleOrNull() ?: continue
                val dif = abs(dur - segundos)
                if (dif <= 7) return "https://music.youtube.com/watch?v=${partes[0]}"
                if (mejor == null || dif < mejor.second) mejor = partes[0] to dif
            }
        }
        mejor?.let { if (it.second <= 30) return "https://music.youtube.com/watch?v=${it.first}" }
        return respaldo
    }
}
