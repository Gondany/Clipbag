package com.descargador.mp3mp4

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

data class FilaVista(
    val titulo: String,
    val duracion: Double? = null,
    val calidad: String = "",
    val tamano: Long? = null,
    val aproximado: Boolean = false,
    val yaLoTienes: Boolean = false,
    val error: Boolean = false,
    val grupo: Boolean = false,
    /** Para cambiarle el nombre: «id:<id del video>» o «sp:<id de Spotify>». */
    val clave: String? = null,
)

/** Vista previa: revisa los links sin bajar nada (igual que en la PC). */
object Vista {
    @Volatile
    var cancelada = false

    private val KBPS_VIDEO = mapOf("360" to 600, "480" to 1000, "720" to 2000, "1080" to 4000, "1440" to 8000, "2160" to 14000)
    private val CODECS = mapOf("av01" to "AV1", "vp09" to "VP9", "vp9" to "VP9", "avc1" to "H.264", "hev1" to "H.265", "hvc1" to "H.265")

    fun cancelar() {
        cancelada = true
        YoutubeDL.destroyProcessById(Motor.PROCESO_VISTA)
        Motor.cerrarHuerfanos()
    }

    fun duracion(segundos: Double?): String {
        if (segundos == null || segundos <= 0) return "—"
        val s = segundos.toLong()
        val h = s / 3600
        val m = (s % 3600) / 60
        val r = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
    }

    fun tamano(bytes: Long?): String {
        if (bytes == null || bytes <= 0) return "—"
        val gb = 1024.0 * 1024 * 1024
        return if (bytes >= gb) "%.2f GB".format(bytes / gb) else "%.1f MB".format(bytes / (1024.0 * 1024))
    }

    fun etiqueta(fmt: String, calidad: String?): String {
        if (fmt == "mp3") return "MP3 320 kbps"
        if (fmt == "original") return "Audio original"
        val contenedor = if (fmt == "video_mp4") "MP4" else "MKV"
        val q = when {
            calidad == null || calidad == "max" -> if (fmt == "video_mp4") "hasta 1080p" else "Máxima"
            fmt == "video_mp4" && calidad.toInt() > 1080 -> "1080p"
            else -> CALIDADES.firstOrNull { it.first == calidad }?.second ?: calidad
        }
        return "$q · $contenedor"
    }

    fun estimar(segundos: Double?, fmt: String, calidad: String?): Long? {
        if (segundos == null || segundos <= 0) return null
        val kbps = when (fmt) {
            "mp3" -> 320
            "original" -> 140
            else -> {
                var q = if (calidad != null && calidad in KBPS_VIDEO) calidad else "2160"
                if (fmt == "video_mp4" && q.toInt() > 1080) q = "1080"
                KBPS_VIDEO.getValue(q) + 140
            }
        }
        return (segundos * kbps * 1000 / 8).toLong()
    }

    private fun JSONObject.texto(clave: String) = if (isNull(clave)) "" else optString(clave)
    private fun JSONObject.numero(clave: String): Double =
        if (isNull(clave)) 0.0 else optDouble(clave, 0.0).let { if (it.isNaN()) 0.0 else it }

    private data class Detalle(val etiqueta: String, val tamano: Long?, val aproximado: Boolean)

    private fun describir(info: JSONObject, fmt: String, calidad: String?): Detalle {
        val dur = info.numero("duration").takeIf { it > 0 }
        val lista = info.optJSONArray("requested_formats")
        val partes = if (lista != null) (0 until lista.length()).map { lista.getJSONObject(it) } else listOf(info)
        var tam = partes.sumOf { p -> p.numero("filesize").takeIf { it > 0 } ?: p.numero("filesize_approx") }.toLong()
        var aprox = partes.any { it.numero("filesize") <= 0 }
        when (fmt) {
            "mp3" -> return Detalle("MP3 320 kbps", dur?.let { (it * 40000).toLong() } ?: tam.takeIf { it > 0 }, true)
            "original" -> {
                val c = info.texto("acodec").substringBefore(".")
                val codec = if (c == "mp4a") "AAC" else c.uppercase().ifBlank { "Audio" }
                val abr = info.numero("abr")
                return Detalle(if (abr > 0) "$codec ${abr.roundToInt()} kbps" else codec, tam.takeIf { it > 0 }, aprox)
            }
        }
        val vcodec = partes.map { it.texto("vcodec") }.firstOrNull { it.isNotBlank() && it != "none" }.orEmpty()
            .substringBefore(".")
        val alto = info.numero("height").toInt()
        val fps = info.numero("fps")
        var etiqueta = if (alto > 0) "${alto}p" else "Video"
        if (fps > 30) etiqueta += fps.roundToInt()
        etiqueta += " · " + (CODECS[vcodec] ?: vcodec.uppercase()) + " · " + (if (fmt == "video_mp4") "MP4" else "MKV")
        if (tam <= 0 && dur != null) {
            tam = estimar(dur, fmt, calidad) ?: 0
            aprox = true
        }
        return Detalle(etiqueta, tam.takeIf { it > 0 }, aprox)
    }

    fun revisar(ctx: Context, urls: List<String>, op: Opciones, alAgregar: (FilaVista) -> Unit, alEstado: (String) -> Unit) {
        cancelada = false
        val hechos = if (op.saltar) leerArchivo(Motor.archivo(ctx, op)) else emptySet()
        val hechosSpotify = if (op.saltar) leerArchivo(Motor.archivoSpotify(ctx)) else emptySet()
        for ((i, url) in urls.withIndex()) {
            if (cancelada) return
            alEstado("Revisando link ${i + 1} de ${urls.size}…")

            if (Spotify.esSpotify(url)) {
                try {
                    val col = Spotify.leer(url)
                    val fmt = if (op.formato == "original") "original" else "mp3"
                    if (col.canciones.size > 1) alAgregar(FilaVista("${col.nombre}  (${col.canciones.size} canciones)", grupo = true))
                    for (c in col.canciones) {
                        val seg = c.duracionMs / 1000.0
                        alAgregar(FilaVista(c.nombre, seg, etiqueta(fmt, null) + " · Spotify", estimar(seg, fmt, null), true,
                            c.id in hechosSpotify, clave = "sp:${c.id}"))
                    }
                } catch (e: Exception) {
                    alAgregar(FilaVista(e.message ?: "No se pudo leer este link de Spotify.", error = true))
                }
                continue
            }

            val r = YoutubeDLRequest(url)
            Motor.formato(r, op.formato, op.calidad)
            r.addOption("-J")
            r.addOption("--flat-playlist")
            r.addOption(if (op.listaCompleta) "--yes-playlist" else "--no-playlist")
            r.addOption("--cache-dir", Motor.cacheDir(ctx))
            // La vista previa solo necesita título, duración y tamaños: sin resolver el JavaScript de YouTube
            // (QuickJS tarda unos 15 s en el celular) da el mismo resultado en un tercio del tiempo.
            r.addOption("--extractor-args", Motor.SIN_JS)
            try {
                val info = JSONObject(YoutubeDL.execute(r, Motor.PROCESO_VISTA, false, null).out)
                if (info.texto("_type") == "playlist") {
                    val entradas = info.optJSONArray("entries") ?: JSONArray()
                    alAgregar(FilaVista("${info.texto("title").ifBlank { "Lista de reproducción" }}  (${entradas.length()} elementos)", grupo = true))
                    for (k in 0 until entradas.length()) {
                        val e = entradas.optJSONObject(k) ?: continue
                        val seg = e.numero("duration").takeIf { it > 0 }
                        val clave = "${e.texto("ie_key").lowercase()} ${e.texto("id")}"
                        alAgregar(FilaVista(e.texto("title").ifBlank { e.texto("id") }, seg, etiqueta(op.formato, op.calidad),
                            estimar(seg, op.formato, op.calidad), true, clave in hechos,
                            clave = e.texto("id").takeIf { it.isNotBlank() }?.let { "id:$it" }))
                    }
                } else {
                    val d = describir(info, op.formato, op.calidad)
                    val clave = "${info.texto("extractor_key").lowercase()} ${info.texto("id")}"
                    alAgregar(FilaVista(info.texto("title").ifBlank { url }, info.numero("duration").takeIf { it > 0 },
                        d.etiqueta, d.tamano, d.aproximado, clave in hechos,
                        clave = info.texto("id").takeIf { it.isNotBlank() }?.let { "id:$it" }))
                }
            } catch (e: YoutubeDL.CanceledException) {
                return
            } catch (e: Exception) {
                if (cancelada) return
                alAgregar(FilaVista(Motor.errores(e.message).first(), error = true))
            }
        }
    }
}
