package com.descargador.mp3mp4

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Versión nueva de la app: la busca en GitHub (la página desde la que se descarga), la baja
 * dentro de la app (con barra de progreso, sin pasar por el navegador ni dejar copias en
 * Descargas) y abre el instalador de Android. El motor de descarga se actualiza aparte, solo.
 */
object VersionNueva {
    const val REPO = "Gondany/Clipbag"
    const val PAGINA = "https://github.com/$REPO/releases/latest"

    sealed class Paso {
        data class Hay(val version: String, val link: String) : Paso()
        data class Bajando(val version: String, val bajado: Long, val total: Long) : Paso()
        data class Lista(val version: String) : Paso()          // bajada: falta instalar
        data class Permiso(val version: String) : Paso()        // Android pide permitir instalar
        data class Fallo(val version: String, val link: String) : Paso()
    }

    val paso = MutableStateFlow<Paso?>(null)

    @Volatile private var ultimaRevision = 0L
    @Volatile private var idDescarga = -1L
    /** La persona tocó «Seguir en segundo plano»: no se vuelve a mostrar hasta que termine. */
    @Volatile var oculto = false
    private var link = ""
    private var version = ""

    private fun carpeta(ctx: Context): File? = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
    private fun archivo(ctx: Context, v: String) = carpeta(ctx)?.let { File(it, "Clipbag-$v.apk") }
    private fun versionActual(ctx: Context) = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"

    /** Llamar fuera del hilo principal. Revisa como mucho cada 6 horas. */
    fun revisar(ctx: Context) {
        limpiar(ctx)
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
            if (nueva.isEmpty() || !esMasNueva(nueva, versionActual(ctx))) return
            // la APK que le toca a este celular (casi todos son de 64 bits)
            val de32 = Build.SUPPORTED_64_BIT_ABIS.isEmpty()
            var enlace = ""
            val archivos = o.optJSONArray("assets")
            if (archivos != null) {
                for (k in 0 until archivos.length()) {
                    val a = archivos.optJSONObject(k) ?: continue
                    val nombre = a.optString("name")
                    if (nombre.endsWith(".apk") && nombre.contains("32") == de32) {
                        enlace = a.optString("browser_download_url")
                        break
                    }
                }
            }
            if (enlace.isBlank()) return  // esa versión no trae app para celular
            if (idDescarga != -1L) return  // ya se está bajando
            version = nueva
            link = enlace
            // si ya se había bajado completa (por ejemplo, se cerró la app antes de instalar)
            val f = archivo(ctx, nueva)
            paso.value = if (f != null && f.exists() && idDescarga == -1L && f.length() > 1_000_000) Paso.Lista(nueva)
            else Paso.Hay(nueva, enlace)
        } catch (e: Exception) {
            // sin internet o GitHub no responde: se vuelve a intentar la próxima vez
        }
    }

    /** Borra instaladores viejos (de versiones que ya están instaladas o a medias). */
    private fun limpiar(ctx: Context) {
        val actual = versionActual(ctx)
        carpeta(ctx)?.listFiles()?.forEach { f ->
            val v = f.name.removePrefix("Clipbag-").removeSuffix(".apk")
            if (f.name.endsWith(".apk") && !esMasNueva(v, actual)) f.delete()
        }
    }

    /** Baja la versión nueva con el administrador de descargas de Android (sigue aunque cierres la app). */
    fun descargar(ctx: Context) {
        val f = archivo(ctx, version) ?: run { paso.value = Paso.Fallo(version, link); return }
        carpeta(ctx)?.listFiles()?.forEach { if (it.name.endsWith(".apk")) it.delete() }
        val dm = ctx.getSystemService(DownloadManager::class.java)
        val pedido = DownloadManager.Request(Uri.parse(link))
            .setTitle("Clipbag $version")
            .setDescription("Descargando la versión nueva")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(f))
        idDescarga = try { dm.enqueue(pedido) } catch (e: Exception) { -1L }
        if (idDescarga == -1L) {
            paso.value = Paso.Fallo(version, link)
            return
        }
        oculto = false
        paso.value = Paso.Bajando(version, 0, 0)
        kotlin.concurrent.thread(name = "bajar-version") { seguir(ctx.applicationContext, dm) }
    }

    private fun seguir(ctx: Context, dm: DownloadManager) {
        val v = version
        while (true) {
            Thread.sleep(400)
            val c = dm.query(DownloadManager.Query().setFilterById(idDescarga)) ?: break
            c.use {
                if (!it.moveToFirst()) {
                    idDescarga = -1L
                    paso.value = Paso.Fallo(v, link)
                    return
                }
                val estado = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val bajado = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                when (estado) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        idDescarga = -1L
                        oculto = false
                        paso.value = Paso.Lista(v)
                        instalar(ctx)
                        return
                    }
                    DownloadManager.STATUS_FAILED -> {
                        idDescarga = -1L
                        oculto = false
                        paso.value = Paso.Fallo(v, link)
                        return
                    }
                    else -> if (!oculto) paso.value = Paso.Bajando(v, bajado, total)
                }
            }
        }
    }

    /** Abre el instalador de Android con la versión ya bajada. */
    fun instalar(ctx: Context) {
        val f = archivo(ctx, version)
        if (f == null || !f.exists()) {
            paso.value = Paso.Fallo(version, link)
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            paso.value = Paso.Permiso(version)
            return
        }
        try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".archivos", f)
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            paso.value = Paso.Lista(version)
        } catch (e: Exception) {
            paso.value = Paso.Fallo(version, link)
        }
    }

    /** Pantalla de Android para permitir que Clipbag instale su versión nueva (solo la primera vez). */
    fun pedirPermiso(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
        }
    }

    /** Al volver a la app (por ejemplo, después de dar el permiso): sigue con la instalación. */
    fun alVolver(ctx: Context) {
        val p = paso.value
        if (p is Paso.Permiso && (Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls())) instalar(ctx)
    }

    fun abrirPagina(ctx: Context, enlace: String) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(enlace)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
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
    val paso by VersionNueva.paso.collectAsState()
    val actual = paso ?: return
    val cerrar = { if (actual !is VersionNueva.Paso.Bajando) VersionNueva.paso.value = null }
    fun mb(b: Long) = "%.1f".format(b / 1_048_576.0)
    val (titulo, texto) = when (actual) {
        is VersionNueva.Paso.Hay -> "Hay una versión nueva" to
            "Ya salió Clipbag ${actual.version}. Se descarga aquí mismo y se instala encima de esta: tus canciones, playlists y ajustes se quedan como están."
        is VersionNueva.Paso.Bajando -> "Descargando Clipbag ${actual.version}" to
            (if (actual.total > 0) "${mb(actual.bajado)} de ${mb(actual.total)} MB" else "Empezando…") +
            "\nPuedes seguir usando la app: al terminar se abre el instalador."
        is VersionNueva.Paso.Lista -> "Lista para instalar" to
            "Clipbag ${actual.version} ya se descargó. Toca «Instalar» y luego «Actualizar» en la ventana de Android."
        is VersionNueva.Paso.Permiso -> "Un permiso, solo esta vez" to
            "Android pide permitir que Clipbag instale su versión nueva. Toca «Dar permiso», activa «Permitir de esta fuente» y vuelve a Clipbag."
        is VersionNueva.Paso.Fallo -> "No se pudo descargar" to
            "Revisa tu internet e intenta de nuevo, o descárgala desde la página de Clipbag."
    }
    AlertDialog(
        onDismissRequest = cerrar,
        title = { Text(titulo, color = p.texto) },
        text = {
            Column {
                Text(texto, color = p.texto, fontSize = 15.sp)
                if (actual is VersionNueva.Paso.Bajando) {
                    Spacer(Modifier.height(14.dp))
                    if (actual.total > 0) LinearProgressIndicator(
                        progress = { (actual.bajado.toFloat() / actual.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(), color = p.acento, trackColor = p.seg,
                    ) else LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.acento, trackColor = p.seg)
                }
            }
        },
        confirmButton = {
            when (actual) {
                is VersionNueva.Paso.Hay -> TextButton(onClick = { VersionNueva.descargar(ctx) }) {
                    Text("Actualizar", color = p.acento, fontWeight = FontWeight.SemiBold)
                }
                is VersionNueva.Paso.Bajando -> TextButton(onClick = { VersionNueva.oculto = true; VersionNueva.paso.value = null }) {
                    Text("Seguir en segundo plano", color = p.acento, fontWeight = FontWeight.SemiBold)
                }
                is VersionNueva.Paso.Lista -> TextButton(onClick = { VersionNueva.instalar(ctx) }) {
                    Text("Instalar", color = p.acento, fontWeight = FontWeight.SemiBold)
                }
                is VersionNueva.Paso.Permiso -> TextButton(onClick = { VersionNueva.pedirPermiso(ctx) }) {
                    Text("Dar permiso", color = p.acento, fontWeight = FontWeight.SemiBold)
                }
                is VersionNueva.Paso.Fallo -> TextButton(onClick = { VersionNueva.descargar(ctx) }) {
                    Text("Reintentar", color = p.acento, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            when (actual) {
                is VersionNueva.Paso.Bajando -> {}
                is VersionNueva.Paso.Fallo -> TextButton(onClick = {
                    VersionNueva.paso.value = null
                    VersionNueva.abrirPagina(ctx, VersionNueva.PAGINA)
                }) { Text("Abrir la página", color = p.tenue) }
                else -> TextButton(onClick = { VersionNueva.paso.value = null }) { Text("Ahora no", color = p.tenue) }
            }
        },
        containerColor = p.superficie,
    )
}
