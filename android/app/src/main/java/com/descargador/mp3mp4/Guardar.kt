package com.descargador.mp3mp4

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException

/** Pasa el archivo terminado a Música/… o Películas/… para que lo vean la galería y los reproductores. */
object Guardar {
    private val AUDIO = setOf("mp3", "m4a", "opus", "ogg", "oga", "aac", "flac", "wav")

    fun carpetaVisible(op: Opciones) =
        (if (op.seccion == Seccion.VIDEOS) "Películas" else "Música") + " / " + op.subcarpeta

    fun guardar(ctx: Context, archivo: File, op: Opciones, alGuardar: (android.net.Uri) -> Unit = {}): String {
        val ext = archivo.extension.lowercase()
        val esVideo = op.seccion == Seccion.VIDEOS && ext !in AUDIO
        val base = if (esVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC
        var mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "mkv" -> "video/x-matroska"
            "opus", "oga" -> "audio/ogg"
            else -> if (esVideo) "video/mp4" else "audio/mpeg"
        }
        // La colección de audio solo acepta tipos audio/…, y la de video solo video/…
        if (!esVideo && !mime.startsWith("audio/")) mime = if (ext == "webm") "audio/webm" else "audio/mpeg"
        if (esVideo && !mime.startsWith("video/")) mime = "video/mp4"

        if (Build.VERSION.SDK_INT >= 29) {
            val coleccion = if (esVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val valores = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, archivo.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$base/${op.subcarpeta}/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(coleccion, valores) ?: throw IOException("Android no permitió crear el archivo.")
            try {
                val salida = resolver.openOutputStream(uri) ?: throw IOException("No se pudo escribir el archivo.")
                salida.use { s -> archivo.inputStream().use { it.copyTo(s, 256 * 1024) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                Estado.recientes.value = Estado.recientes.value + uri
                alGuardar(uri)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val carpeta = File(Environment.getExternalStoragePublicDirectory(base), op.subcarpeta)
            if (!carpeta.exists() && !carpeta.mkdirs()) throw IOException("No se pudo crear la carpeta ${carpeta.path}.")
            var destino = File(carpeta, archivo.name)
            var n = 1
            while (destino.exists()) {
                destino = File(carpeta, "${archivo.nameWithoutExtension} ($n).${archivo.extension}")
                n++
            }
            archivo.copyTo(destino)
            MediaScannerConnection.scanFile(ctx, arrayOf(destino.absolutePath), arrayOf(mime)) { _, uri ->
                if (uri != null) {
                    Estado.recientes.value = Estado.recientes.value + uri
                    alGuardar(uri)
                }
            }
        }
        archivo.delete()
        return "$base/${op.subcarpeta}/${archivo.name}"
    }
}
