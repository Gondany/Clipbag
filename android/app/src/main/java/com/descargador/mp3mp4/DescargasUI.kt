package com.descargador.mp3mp4

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

val FORMATOS_MUSICA = listOf("mp3" to "MP3 · 320 kbps", "original" to "Audio original (Opus/M4A)")
val FORMATOS_VIDEO = listOf("video" to "MKV · mejor calidad", "video_mp4" to "MP4 · compatible con todo", "audio" to "Solo el audio (MP3)")

const val GITHUB = "https://github.com/Gondany/Clipbag"

private val NOVEDADES = listOf(
    "Pantalla de Descargar más limpia: opciones en botones y menos texto.",
    "Cada canción o video que bajas aparece como tarjeta, con su avance y su portada.",
    "Nueva pantalla de Ajustes con carpetas, el descargador, novedades y licencias.",
)

private val LICENCIAS = """
Clipbag — GPL-3.0 (código en GitHub)
yt-dlp — Unlicense
youtubedl-android — GPL-3.0
FFmpeg — LGPL/GPL
Python — PSF License
QuickJS — MIT
AndroidX Media3 (ExoPlayer) y Jetpack Compose — Apache 2.0
Kuromoji (romaji) — Apache 2.0
Íconos de Material Design — Apache 2.0
Letras sincronizadas — LRCLIB (lrclib.net)
""".trim()

/** Chip con menú: muestra lo elegido («MP3 · 320 kbps ▾») y al tocarlo deja cambiarlo. */
@Composable
fun ChipMenu(opciones: List<Pair<String, String>>, elegida: String, alElegir: (String) -> Unit) {
    val p = LocalPaleta.current
    var abierto by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = true,
            onClick = { abierto = true },
            label = { Text(opciones.firstOrNull { it.first == elegida }?.second ?: opciones.first().second, fontSize = 13.sp) },
            trailingIcon = { Icon(Iconos.Desplegar, null, Modifier.size(18.dp)) },
            shape = RoundedCornerShape(50),
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = p.seg, selectedLabelColor = p.texto, selectedTrailingIconColor = p.tenue,
            ),
            border = null,
        )
        DropdownMenu(expanded = abierto, onDismissRequest = { abierto = false }, containerColor = p.superficie) {
            opciones.forEach { (clave, nombre) ->
                DropdownMenuItem(
                    text = {
                        Text(nombre, color = if (clave == elegida) p.acento else p.texto,
                            fontWeight = if (clave == elegida) FontWeight.SemiBold else FontWeight.Normal)
                    },
                    onClick = { alElegir(clave); abierto = false },
                )
            }
        }
    }
}

/** Chip que se prende y se apaga (por ejemplo «Lista completa»). */
@Composable
fun ChipInterruptor(texto: String, activo: Boolean, alCambiar: (Boolean) -> Unit) {
    val p = LocalPaleta.current
    FilterChip(
        selected = activo,
        onClick = { alCambiar(!activo) },
        label = { Text(texto, fontSize = 13.sp) },
        leadingIcon = if (activo) ({ Icon(Iconos.Listo, null, Modifier.size(18.dp)) }) else null,
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = p.seg, labelColor = p.tenue,
            selectedContainerColor = p.acento.copy(alpha = 0.18f), selectedLabelColor = p.acento,
            selectedLeadingIconColor = p.acento,
        ),
        border = null,
    )
}

/** Una canción o video de la descarga: portada (o avance), título y en qué va. */
@Composable
fun TarjetaPieza(pieza: Pieza, alTocar: () -> Unit) {
    val p = LocalPaleta.current
    val lista = pieza.fase == Fase.LISTO && pieza.uri != null
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(p.superficie)
            .then(if (lista) Modifier.clickable(onClick = alTocar) else Modifier)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            when (pieza.fase) {
                Fase.LISTO -> if (pieza.uri != null) Portada(pieza.uri, pieza.video, Modifier.fillMaxSize(), 10.dp, 120)
                    else Icon(Iconos.Listo, null, tint = p.ok, modifier = Modifier.size(30.dp))
                Fase.OMITIDO -> Icon(Iconos.Listo, null, tint = p.tenue, modifier = Modifier.size(30.dp))
                Fase.ERROR -> Icon(Iconos.Alerta, null, tint = p.mal, modifier = Modifier.size(30.dp))
                Fase.BAJANDO -> {
                    val avance = pieza.progreso
                    if (avance != null && avance > 0f) CircularProgressIndicator(
                        progress = { avance.coerceIn(0f, 1f) }, color = p.acento, trackColor = p.seg,
                        strokeWidth = 4.dp, modifier = Modifier.size(36.dp),
                    ) else CircularProgressIndicator(color = p.acento, trackColor = p.seg, strokeWidth = 4.dp, modifier = Modifier.size(36.dp))
                }
                else -> CircularProgressIndicator(color = p.acento, trackColor = p.seg, strokeWidth = 4.dp, modifier = Modifier.size(36.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                pieza.titulo.ifBlank { if (pieza.fase == Fase.ERROR) "No se pudo bajar" else "Revisando el link…" },
                color = p.texto, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val (sub, color) = when (pieza.fase) {
                Fase.BUSCANDO -> (if (pieza.titulo.isBlank()) "Esto tarda unos segundos" else "Buscando…") to p.tenue
                Fase.BAJANDO -> (pieza.progreso?.let { "Bajando · ${(it * 100).toInt()} %" } ?: "Bajando…") to p.tenue
                Fase.CONVIRTIENDO -> "Preparando el audio…" to p.tenue
                Fase.UNIENDO -> "Uniendo video y audio…" to p.tenue
                Fase.LISTO -> (if (pieza.uri != null) "Listo · toca para reproducir" else "Listo") to p.ok
                Fase.OMITIDO -> (pieza.detalle ?: "Ya lo tenías") to p.tenue
                Fase.ERROR -> (pieza.detalle ?: "Error") to p.mal
            }
            Text(sub, color = color, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (lista) Icon(Iconos.Reproducir, "Reproducir", tint = p.texto, modifier = Modifier.padding(start = 6.dp).size(26.dp))
    }
}

private fun abrirWeb(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
    }
}

private fun versionApp(ctx: Context): String = try {
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
} catch (e: Exception) {
    ""
}

/** Ajustes y «Acerca de»: aquí va lo técnico que antes estaba en la pantalla de Descargar. */
@Composable
fun DialogoAjustes(
    version: String, actualizando: Boolean, ocupado: Boolean, listo: Boolean,
    saltarMusica: Boolean, saltarVideos: Boolean,
    carpetaMusica: String, carpetaVideos: String, carpetaAudios: String,
    alCambiarSaltarMusica: (Boolean) -> Unit, alCambiarSaltarVideos: (Boolean) -> Unit,
    alCambiarCarpetaMusica: (String) -> Unit, alCambiarCarpetaVideos: (String) -> Unit,
    alCambiarCarpetaAudios: (String) -> Unit,
    alActualizar: () -> Unit, alCerrar: () -> Unit,
) {
    val p = LocalPaleta.current
    val ctx = LocalContext.current
    var verLicencias by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = alCerrar, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(p.fondo)
                .safeDrawingPadding()
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = alCerrar) { Icon(Iconos.Atras, "Volver", tint = p.texto) }
                Text("Ajustes", color = p.texto, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                BloqueAjustes("Descargas") {
                    Interruptor("Saltar canciones que ya bajé", saltarMusica, alCambiarSaltarMusica)
                    Interruptor("Saltar videos que ya bajé", saltarVideos, alCambiarSaltarVideos)
                    Separador()
                    CampoCarpeta("Carpeta de música", "Música /", carpetaMusica, alCambiarCarpetaMusica)
                    CampoCarpeta("Carpeta de videos", "Películas /", carpetaVideos, alCambiarCarpetaVideos)
                    CampoCarpeta("Carpeta de «Solo el audio»", "Música /", carpetaAudios, alCambiarCarpetaAudios)
                }
                BloqueAjustes("Descargador") {
                    Text("Motor: yt-dlp ${version.ifBlank { "…" }}", color = p.texto, fontSize = 15.sp)
                    Text("Se actualiza solo cada vez que abres la app. Si una descarga falla, búscalo aquí.",
                        color = p.tenue, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
                    BotonSecundario(if (actualizando) "Buscando actualización…" else "Buscar actualización ahora",
                        enabled = listo && !ocupado && !actualizando) { alActualizar() }
                }
                BloqueAjustes("Acerca de Clipbag") {
                    Text("Versión ${versionApp(ctx)}", color = p.texto, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text("Gratis, sin anuncios y de código abierto.", color = p.tenue, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    Text("Novedades", color = p.texto, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    NOVEDADES.forEach { Text("•  $it", color = p.tenue, fontSize = 13.sp, modifier = Modifier.padding(top = 3.dp)) }
                    Separador()
                    Enlace(Iconos.Corazon, "Apoyar el proyecto") { Apoyo.abrir(ctx) }
                    Enlace(Iconos.Abrir, "Ver el código en GitHub") { abrirWeb(ctx, GITHUB) }
                    Enlace(Iconos.Alerta, "Reportar un problema") { abrirWeb(ctx, "$GITHUB/issues") }
                    Enlace(Iconos.Lista, if (verLicencias) "Ocultar licencias" else "Licencias de código abierto") { verLicencias = !verLicencias }
                    if (verLicencias) Text(LICENCIAS, color = p.tenue, fontSize = 12.sp, lineHeight = 18.sp,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun BloqueAjustes(titulo: String, contenido: @Composable ColumnScope.() -> Unit) {
    val p = LocalPaleta.current
    Text(titulo.uppercase(), color = p.tenue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp,
        modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(p.superficie)
            .padding(14.dp),
        content = contenido,
    )
}

@Composable
private fun Separador() {
    HorizontalDivider(color = LocalPaleta.current.borde, thickness = 0.5.dp, modifier = Modifier.padding(vertical = 10.dp))
}

@Composable
private fun Interruptor(texto: String, activo: Boolean, alCambiar: (Boolean) -> Unit) {
    val p = LocalPaleta.current
    Row(
        Modifier.fillMaxWidth().clickable { alCambiar(!activo) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(texto, color = p.texto, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = activo, onCheckedChange = alCambiar,
            colors = SwitchDefaults.colors(
                checkedThumbColor = p.acentoTexto, checkedTrackColor = p.acento,
                uncheckedThumbColor = p.tenue, uncheckedTrackColor = p.seg, uncheckedBorderColor = p.borde,
            ),
        )
    }
}

@Composable
private fun CampoCarpeta(titulo: String, base: String, valor: String, alCambiar: (String) -> Unit) {
    val p = LocalPaleta.current
    Text(titulo, color = p.texto, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)) {
        Text(base, color = p.tenue, fontSize = 14.sp)
        Spacer(Modifier.width(8.dp))
        OutlinedTextField(
            value = valor, onValueChange = alCambiar, singleLine = true,
            modifier = Modifier.weight(1f),
            textStyle = TextStyle(fontSize = 14.sp, color = p.texto),
            shape = RoundedCornerShape(12.dp),
            colors = coloresCampo(),
        )
    }
}

@Composable
private fun Enlace(icono: ImageVector, texto: String, alTocar: () -> Unit) {
    val p = LocalPaleta.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = alTocar).padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(p.seg), contentAlignment = Alignment.Center) {
            Icon(icono, null, tint = p.texto, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(texto, color = p.texto, fontSize = 15.sp)
    }
}
