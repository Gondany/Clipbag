package com.descargador.mp3mp4

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

data class Cancion(
    val id: Long, val uri: Uri, val titulo: String, val artista: String, val album: String,
    val duracionMs: Long, val fecha: Long, val carpeta: String = "",
)

data class Video(val id: Long, val uri: Uri, val titulo: String, val duracionMs: Long, val fecha: Long)

/** Lo que ya se bajó: canciones de Música/<carpeta>, videos de Películas/<carpeta>, playlists y más. */
object Biblioteca {
    const val EXTRA_VIDEO = "es_video"

    // ------------------------------------------------------------ consultas
    /**
     * Toda la música del celular (lo bajado con Clipbag y lo que ya tenías), sin notas de voz,
     * audios de WhatsApp/Telegram, tonos ni grabaciones. Sin permiso, Android solo deja ver lo
     * que bajó esta app.
     */
    @Suppress("DEPRECATION")
    fun canciones(ctx: Context, soloId: Long? = null): List<Cancion> {
        val coleccion = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val ruta = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
        var filtro = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND $ruta NOT LIKE ? AND $ruta NOT LIKE ? AND $ruta NOT LIKE ?"
        var args = arrayOf("%Android/%", "%WhatsApp%", "%Recordings%")
        if (soloId != null) {
            filtro = "${MediaStore.Audio.Media._ID} = ?"
            args = arrayOf(soloId.toString())
        }
        val columnas = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DISPLAY_NAME, ruta,
        )
        val lista = mutableListOf<Cancion>()
        try {
            ctx.contentResolver.query(coleccion, columnas, filtro, args, "${MediaStore.Audio.Media.DATE_ADDED} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val nombre = c.getString(6).orEmpty().substringBeforeLast('.')
                    val artista = c.getString(2).orEmpty().takeUnless { it.isBlank() || it == "<unknown>" }
                        ?: nombre.substringBefore(" - ", "").ifBlank { "Artista desconocido" }
                    lista += Cancion(
                        id, ContentUris.withAppendedId(coleccion, id),
                        c.getString(1).orEmpty().ifBlank { nombre }, artista, c.getString(3).orEmpty(),
                        c.getLong(4), c.getLong(5), c.getString(7).orEmpty(),
                    )
                }
            }
        } catch (e: Exception) {
            // sin almacenamiento: lista vacía
        }
        return lista
    }

    /** Videos de Películas y Descargas (no los de la cámara, capturas ni los que guarda WhatsApp). */
    @Suppress("DEPRECATION")
    fun videos(ctx: Context): List<Video> {
        val coleccion = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val (filtro, args) = if (Build.VERSION.SDK_INT >= 29)
            "(${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?) AND ${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE ?" to arrayOf("Movies/%", "Download/%", "%WhatsApp%")
        else "(${MediaStore.MediaColumns.DATA} LIKE ? OR ${MediaStore.MediaColumns.DATA} LIKE ?) AND ${MediaStore.MediaColumns.DATA} NOT LIKE ?" to arrayOf("%/Movies/%", "%/Download/%", "%WhatsApp%")
        val columnas = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.TITLE, MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DISPLAY_NAME,
        )
        val lista = mutableListOf<Video>()
        try {
            ctx.contentResolver.query(coleccion, columnas, filtro, args, "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val nombre = c.getString(4).orEmpty().substringBeforeLast('.')
                    lista += Video(
                        id, ContentUris.withAppendedId(coleccion, id),
                        nombre.ifBlank { c.getString(1).orEmpty() }, c.getLong(2), c.getLong(3),
                    )
                }
            }
        } catch (e: Exception) {
        }
        return lista
    }

    /** Para buscar sin importar mayúsculas ni acentos. */
    fun normalizar(texto: String): String =
        Normalizer.normalize(texto.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    // ------------------------------------------------------------ para el reproductor
    fun item(c: Cancion): MediaItem = MediaItem.Builder()
        .setMediaId("a${c.id}")
        .setUri(c.uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(c.uri).build())
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(c.titulo).setArtist(c.artista).setAlbumTitle(c.album)
                .setExtras(Bundle().apply { putBoolean(EXTRA_VIDEO, false) }).build()
        )
        .build()

    fun item(v: Video): MediaItem = MediaItem.Builder()
        .setMediaId("v${v.id}")
        .setUri(v.uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(v.uri).build())
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(v.titulo)
                .setExtras(Bundle().apply { putBoolean(EXTRA_VIDEO, true) }).build()
        )
        .build()

    fun esVideo(item: MediaItem?): Boolean =
        item?.mediaMetadata?.extras?.getBoolean(EXTRA_VIDEO) == true || item?.mediaId?.startsWith("v") == true

    fun uriDe(item: MediaItem?): Uri? = item?.localConfiguration?.uri ?: item?.requestMetadata?.mediaUri

    // ------------------------------------------------------------ portadas y miniaturas
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val sinImagen = mutableSetOf<String>()

    /** Portada de una canción o cuadro de un video (null si no tiene). Llamar fuera del hilo principal. */
    fun imagen(ctx: Context, uri: Uri, lado: Int, video: Boolean): Bitmap? {
        val clave = "$uri@$lado"
        cache.get(clave)?.let { return it }
        if (synchronized(sinImagen) { clave in sinImagen }) return null
        val bmp = try {
            if (Build.VERSION.SDK_INT >= 29) ctx.contentResolver.loadThumbnail(uri, Size(lado, lado), null)
            else viejo(ctx, uri, lado, video)
        } catch (e: Exception) {
            try { viejo(ctx, uri, lado, video) } catch (e2: Exception) { null }
        }
        if (bmp != null) cache.put(clave, bmp) else synchronized(sinImagen) { sinImagen += clave }
        return bmp
    }

    private fun viejo(ctx: Context, uri: Uri, lado: Int, video: Boolean): Bitmap? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            if (!video) {
                val bytes = r.embeddedPicture ?: return null
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                var escala = 1
                while (o.outWidth / (escala * 2) >= lado && o.outHeight / (escala * 2) >= lado) escala *= 2
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = escala })
            }
            val cuadro = r.getFrameAtTime(1_000_000) ?: return null
            val f = lado.toFloat() / maxOf(cuadro.width, cuadro.height)
            return if (f < 1f) Bitmap.createScaledBitmap(cuadro, (cuadro.width * f).toInt(), (cuadro.height * f).toInt(), true) else cuadro
        } finally {
            try { r.release() } catch (e: Exception) { }
        }
    }

    fun olvidarImagenes() {
        cache.evictAll()
        synchronized(sinImagen) { sinImagen.clear() }
    }

    // ------------------------------------------------------------ letra (dentro del MP3)
    /** Lee la letra guardada en el MP3 (etiqueta ID3 «USLT», la que pone spotDL). */
    fun letra(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.openInputStream(uri)?.use { entrada ->
            val cab = ByteArray(10)
            if (entrada.read(cab) != 10 || cab[0] != 'I'.code.toByte() || cab[1] != 'D'.code.toByte() || cab[2] != '3'.code.toByte())
                return@use null
            val version = cab[3].toInt()
            val tam = sincro(cab, 6)
            if (tam <= 0 || tam > 64 * 1024 * 1024) return@use null
            val tag = ByteArray(tam)
            var leido = 0
            while (leido < tam) {
                val n = entrada.read(tag, leido, tam - leido)
                if (n <= 0) break
                leido += n
            }
            var i = 0
            if (cab[5].toInt() and 0x40 != 0) {  // encabezado extendido
                i += if (version >= 4) sincro(tag, 0) else entero(tag, 0) + 4
            }
            var encontrada: String? = null
            while (i + 10 <= leido && encontrada == null) {
                if (tag[i].toInt() == 0) break
                val idFrame = String(tag, i, 4, Charsets.ISO_8859_1)
                val tamFrame = if (version >= 4) sincro(tag, i + 4) else entero(tag, i + 4)
                if (tamFrame <= 0 || i + 10 + tamFrame > leido) break
                if (idFrame == "USLT") encontrada = textoUslt(tag, i + 10, tamFrame)
                i += 10 + tamFrame
            }
            encontrada?.trim()?.takeIf { it.isNotEmpty() }
        }
    } catch (e: Exception) {
        null
    }

    private fun sincro(b: ByteArray, i: Int) =
        (b[i].toInt() and 0x7f shl 21) or (b[i + 1].toInt() and 0x7f shl 14) or (b[i + 2].toInt() and 0x7f shl 7) or (b[i + 3].toInt() and 0x7f)

    private fun entero(b: ByteArray, i: Int) =
        (b[i].toInt() and 0xff shl 24) or (b[i + 1].toInt() and 0xff shl 16) or (b[i + 2].toInt() and 0xff shl 8) or (b[i + 3].toInt() and 0xff)

    private fun textoUslt(b: ByteArray, inicio: Int, tam: Int): String? {
        if (tam < 5) return null
        val cod = b[inicio].toInt()
        val juego = when (cod) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        val anchoFin = if (cod == 1 || cod == 2) 2 else 1
        var j = inicio + 4  // codificación (1) + idioma (3)
        val fin = inicio + tam
        // salta la descripción, que termina en 0 (o 00 en UTF-16)
        while (j + anchoFin <= fin) {
            if (anchoFin == 1 && b[j].toInt() == 0) { j += 1; break }
            if (anchoFin == 2 && b[j].toInt() == 0 && b[j + 1].toInt() == 0) { j += 2; break }
            j += anchoFin
        }
        if (j >= fin) return null
        var texto = String(b, j, fin - j, juego).trimEnd('\u0000')
        if (cod == 1 && texto.isNotEmpty() && texto[0] == '﻿') texto = texto.substring(1)
        return texto
    }

    // ------------------------------------------------------------ playlists
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("reproductor", Context.MODE_PRIVATE)

    /** Nombre → ids de canciones, en orden. */
    /** audios: las playlists de la pestaña Audios van aparte de las de Canciones. */
    private fun clavePlaylists(audios: Boolean) = if (audios) "playlists_audios" else "playlists"

    fun playlists(ctx: Context, audios: Boolean = false): LinkedHashMap<String, List<Long>> {
        val mapa = LinkedHashMap<String, List<Long>>()
        try {
            val arr = JSONArray(prefs(ctx).getString(clavePlaylists(audios), "[]"))
            for (k in 0 until arr.length()) {
                val o = arr.getJSONObject(k)
                val ids = o.getJSONArray("ids")
                mapa[o.getString("nombre")] = (0 until ids.length()).map { ids.getLong(it) }
            }
        } catch (e: Exception) {
        }
        return mapa
    }

    fun guardarPlaylists(ctx: Context, mapa: Map<String, List<Long>>, audios: Boolean = false) {
        val arr = JSONArray()
        for ((nombre, ids) in mapa) arr.put(JSONObject().put("nombre", nombre).put("ids", JSONArray(ids)))
        prefs(ctx).edit().putString(clavePlaylists(audios), arr.toString()).apply()
    }

    // ------------------------------------------------------------ de dónde salió cada archivo
    private const val SEP = " ||| "

    /** Recuerda qué línea del registro de «ya bajados» corresponde a este archivo (para borrarla). */
    fun guardarOrigen(ctx: Context, uri: Uri, registro: String, clave: String) {
        prefs(ctx).edit().putString("origen_${uri.lastPathSegment}", "$registro$SEP$clave").apply()
    }

    /** Intenta borrar el archivo. true si ya se borró; si Android pide permiso, lanza la pregunta. */
    fun borrarArchivo(ctx: Context, uri: Uri): Boolean = try {
        ctx.contentResolver.delete(uri, null, null) > 0
    } catch (e: SecurityException) {
        false
    }

    /** Pregunta de Android para borrar archivos que no bajó esta app (Android 10 o más nuevo). */
    fun pedirPermisoBorrar(ctx: Context, uri: Uri): android.content.IntentSender? = try {
        if (Build.VERSION.SDK_INT >= 30) MediaStore.createDeleteRequest(ctx.contentResolver, listOf(uri)).intentSender
        else if (Build.VERSION.SDK_INT == 29) {
            try {
                ctx.contentResolver.delete(uri, null, null)
                null
            } catch (e: android.app.RecoverableSecurityException) {
                e.userAction.actionIntent.intentSender
            }
        } else null
    } catch (e: Exception) {
        null
    }

    /** Después de borrar: quita la canción de playlists, letras, portadas, «ya bajados», etc. */
    fun quitarRastro(ctx: Context, uri: Uri, mediaId: String) {
        val id = uri.lastPathSegment?.toLongOrNull()
        if (id != null) {
            for (audios in listOf(false, true)) {
                val listas = playlists(ctx, audios)
                if (listas.values.any { id in it }) guardarPlaylists(ctx, listas.mapValues { (_, ids) -> ids.filter { it != id } }, audios)
            }
        }
        val p = prefs(ctx)
        val origen = p.getString("origen_${uri.lastPathSegment}", null)
        p.edit().remove("pos_$mediaId").remove("origen_${uri.lastPathSegment}").apply()
        if (origen != null) {
            val (registro, clave) = origen.split(SEP, limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val f = java.io.File(ctx.filesDir, registro)
            if (clave.isNotBlank() && f.exists()) {
                val fin = System.lineSeparator()
                try { f.writeText(f.readLines().filter { it.trim() != clave }.joinToString(fin, postfix = fin)) } catch (e: Exception) { }
            }
        }
        Letras.olvidar(ctx, uri)
        olvidarImagenes()
    }

    // ------------------------------------------------------------ canciones u «otros audios»
    private val PALABRAS_AUDIO = Regex("(?i)(sound ?effect|efecto de sonido|efectos de sonido|sfx|ringtone|tono de llamada|notification sound|meme)")

    /**
     * «Otros audios»: clips cortos (menos de 1 minuto) o efectos de sonido, para que no se
     * mezclen con las canciones. Lo que elija la persona con el menú siempre manda.
     */
    fun esOtroAudio(ctx: Context, c: Cancion): Boolean {
        when (prefs(ctx).getString("tipo_${c.id}", null)) {
            "cancion" -> return false
            "otro" -> return true
        }
        if (c.carpeta.contains("YT Audios", ignoreCase = true)) return true  // «Solo el audio» de videos
        if (c.duracionMs in 1 until 60_000) return true
        return PALABRAS_AUDIO.containsMatchIn("${c.titulo} ${c.album}")
    }

    /**
     * Antes todas las playlists iban en Canciones. Una sola vez: las que solo tienen «otros audios»
     * (por ejemplo una de ASMR creada desde Audios) se pasan a la pestaña Audios.
     */
    fun moverPlaylistsDeAudios(ctx: Context, todas: List<Cancion>) {
        val p = prefs(ctx)
        if (p.getBoolean("playlists_separadas", false)) return
        val otros = todas.filter { esOtroAudio(ctx, it) }.map { it.id }.toSet()
        val canciones = playlists(ctx, false)
        val audios = playlists(ctx, true)
        val mover = canciones.filter { (_, ids) -> ids.isNotEmpty() && ids.all { it in otros } }
        if (mover.isNotEmpty()) {
            for ((nombre, ids) in mover) {
                var destino = nombre
                var n = 2
                while (destino in audios) destino = "$nombre (${n++})"
                audios[destino] = ids
                canciones.remove(nombre)
            }
            guardarPlaylists(ctx, canciones, false)
            guardarPlaylists(ctx, audios, true)
        }
        p.edit().putBoolean("playlists_separadas", true).apply()
    }

    /** Para el reproductor: ¿lo que está sonando es un «otro audio» (ASMR, efecto…) y no una canción? */
    fun esOtroAudio(ctx: Context, id: Long): Boolean = canciones(ctx, id).firstOrNull()?.let { esOtroAudio(ctx, it) } == true

    fun ponerTipo(ctx: Context, id: Long, otro: Boolean) {
        prefs(ctx).edit().putString("tipo_$id", if (otro) "otro" else "cancion").apply()
    }

    // ------------------------------------------------------------ continuar videos donde te quedaste
    fun posicionGuardada(ctx: Context, mediaId: String): Long = prefs(ctx).getLong("pos_$mediaId", 0L)

    fun guardarPosicion(ctx: Context, mediaId: String, ms: Long, duracion: Long) {
        val e = prefs(ctx).edit()
        // al final del video (o muy al principio) se empieza de cero la próxima vez
        if (ms < 5_000 || (duracion > 0 && ms > duracion - 10_000)) e.remove("pos_$mediaId") else e.putLong("pos_$mediaId", ms)
        e.apply()
    }
}
