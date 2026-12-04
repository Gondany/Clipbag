package com.descargador.mp3mp4

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Avisa cuando hay una versión nueva de la app publicada en GitHub (la página desde la que se
 * descarga). El motor de descarga se actualiza solo; la app en sí se actualiza con este aviso.
 */
object VersionNueva {
    const val REPO = "Gondany/Clipbag"
    const val PAGINA = "https://github.com/$REPO/releases/latest"

    /** (versión nueva, link de descarga) o null. */
    val disponible = MutableStateFlow<Pair<String, String>?>(null)

    @Volatile private var ultimaRevision = 0L

    /** Llamar fuera del hilo principal. Revisa como mucho cada 6 horas. */
    fun revisar(ctx: Context) {
        if (System.currentTimeMillis() - ultimaRevision < 6 * 3_600_000L) return
        ultimaRevision = System.currentTimeMillis()
        try {
            val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
            val o = try {
                c.connectTimeout = 8000
                c.readTimeout = 10000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("User-Agent", "Clipbag")
                if (c.responseCode != 200) return
                JSONObject(c.inputStream.bufferedReader().readText())
            } finally {
                c.disconnect()
            }
            val nueva = o.optString("tag_name").removePrefix("v").trim()
            val actual = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: return
            if (nueva.isEmpty() || !esMasNueva(nueva, actual)) return
            // la APK que le toca a este celular (casi todos son de 64 bits)
            val de32 = Build.SUPPORTED_64_BIT_ABIS.isEmpty()
            var link = o.optString("html_url").ifBlank { PAGINA }
            val archivos = o.optJSONArray("assets")
            if (archivos != null) {
                for (k in 0 until archivos.length()) {
                    val a = archivos.optJSONObject(k) ?: continue
                    val nombre = a.optString("name")
                    if (!nombre.endsWith(".apk")) continue
                    if (nombre.contains("32") == de32) {
                        link = a.optString("browser_download_url").ifBlank { link }
                        break
                    }
                }
            }
            disponible.value = nueva to link
        } catch (e: Exception) {
            // sin internet o GitHub no responde: se vuelve a intentar la próxima vez
        }
    }

    /** «1.10» es más nueva que «1.9». */
    fun esMasNueva(nueva: String, actual: String): Boolean {
        val a = nueva.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val b = actual.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

@Composable
fun AvisoVersionNueva() {
    val p = LocalPaleta.current
    val ctx = LocalContext.current
    val nueva by VersionNueva.disponible.collectAsState()
    val (version, link) = nueva ?: return
    AlertDialog(
        onDismissRequest = { VersionNueva.disponible.value = null },
        title = { Text("Hay una versión nueva", color = p.texto) },
        text = {
            Text(
                "Ya salió Clipbag $version. Descárgala e instálala encima de esta: tus canciones, " +
                    "playlists y ajustes se quedan como están.",
                color = p.texto,
            )
        },
        confirmButton = {
            TextButton(onClick = {
                VersionNueva.disponible.value = null
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                }
            }) { Text("Descargar", color = p.acento, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(onClick = { VersionNueva.disponible.value = null }) { Text("Ahora no", color = p.tenue) }
        },
        containerColor = p.superficie,
    )
}
