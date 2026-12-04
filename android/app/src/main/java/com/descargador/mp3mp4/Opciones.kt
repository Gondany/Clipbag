package com.descargador.mp3mp4

import android.content.Context
import java.io.File

enum class Seccion { MUSICA, VIDEOS }

data class Opciones(
    val seccion: Seccion,
    val formato: String,        // mp3 | original | video | video_mp4
    val calidad: String?,       // solo videos: max | 2160 | 1440 | 1080 | 720 | 480 | 360
    val listaCompleta: Boolean,
    val saltar: Boolean,
    val subcarpeta: String,
    /** «Solo el audio» de un video: tiene su propia lista de «ya bajados». */
    val soloAudio: Boolean = false,
)

val CALIDADES = listOf(
    "max" to "Máxima", "2160" to "4K", "1440" to "1440p", "1080" to "1080p",
    "720" to "720p", "480" to "480p", "360" to "360p",
)

/** Preferencias guardadas en el celular (como el config.json de la PC). */
class Ajustes(context: Context) {
    private val p = context.getSharedPreferences("ajustes", Context.MODE_PRIVATE)

    private fun texto(clave: String, defecto: String) = p.getString(clave, defecto) ?: defecto
    private fun poner(clave: String, valor: String?) = p.edit().putString(clave, valor).apply()
    private fun poner(clave: String, valor: Boolean) = p.edit().putBoolean(clave, valor).apply()

    var tema: String?
        get() = p.getString("tema", null)
        set(v) = poner("tema", v)
    var seccion: String
        get() = texto("seccion", "musica")
        set(v) = poner("seccion", v)
    var formatoMusica: String
        get() = texto("formato", "mp3").takeIf { it == "mp3" || it == "original" } ?: "mp3"
        set(v) = poner("formato", v)
    var formatoVideo: String
        get() = texto("formato_video", "video").takeIf { it == "video" || it == "video_mp4" || it == "audio" } ?: "video"
        set(v) = poner("formato_video", v)
    var calidadVideo: String
        get() = texto("calidad_video", "max").takeIf { c -> CALIDADES.any { it.first == c } } ?: "max"
        set(v) = poner("calidad_video", v)
    var listaMusica: Boolean
        get() = p.getBoolean("lista_completa", false)
        set(v) = poner("lista_completa", v)
    var listaVideos: Boolean
        get() = p.getBoolean("lista_completa_videos", false)
        set(v) = poner("lista_completa_videos", v)
    var saltarMusica: Boolean
        get() = p.getBoolean("saltar_repetidas", true)
        set(v) = poner("saltar_repetidas", v)
    var saltarVideos: Boolean
        get() = p.getBoolean("saltar_repetidos_videos", true)
        set(v) = poner("saltar_repetidos_videos", v)
    var carpetaMusica: String
        get() = texto("carpeta", "YT MP3")
        set(v) = poner("carpeta", v)
    /** Donde va «Solo el audio» de los videos (ASMR, podcasts…), separado de las canciones. */
    var carpetaAudios: String
        get() = texto("carpeta_audios", "YT Audios")
        set(v) = poner("carpeta_audios", v)
    var carpetaVideos: String
        get() = texto("carpeta_videos", "YT Videos")
        set(v) = poner("carpeta_videos", v)
}

/** Links únicos, en orden. Acepta links sin https:// si son de YouTube, Spotify o TikTok. */
fun extraerLinks(texto: String): List<String> {
    val urls = LinkedHashSet<String>()
    for (crudo in texto.split(Regex("\\s+"))) {
        val t = crudo.trim('<', '>', '"', '\'', '(', ')', ',', ';')
        val bajo = t.lowercase()
        val url = when {
            bajo.startsWith("http://") || bajo.startsWith("https://") || bajo.startsWith("spotify:") -> t
            "youtu" in bajo || "spotify.com" in bajo || "tiktok.com" in bajo -> "https://$t"
            else -> continue
        }
        urls += url
    }
    return urls.toList()
}

fun leerArchivo(f: File): Set<String> = try {
    if (f.exists()) f.readLines().map { it.trim().removePrefix("﻿") }.filter { it.isNotEmpty() }.toSet()
    else emptySet()
} catch (e: Exception) {
    emptySet()
}

/** Nombre de carpeta seguro (sin / ni caracteres raros). */
fun limpiarCarpeta(nombre: String, defecto: String): String {
    val limpio = nombre.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().trim('.')
    return limpio.ifBlank { defecto }
}
