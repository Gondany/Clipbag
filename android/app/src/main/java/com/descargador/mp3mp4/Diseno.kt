package com.descargador.mp3mp4

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette

/** Encabezado común: el nombre de la app y el botón de modo claro/oscuro. */
@Composable
fun Encabezado(oscuro: Boolean, cambiarTema: () -> Unit, alAjustes: (() -> Unit)? = null) {
    val p = LocalPaleta.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Clipbag", color = p.texto, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
        BotonApoyar()
        IconButton(onClick = cambiarTema) {
            Icon(if (oscuro) Iconos.Sol else Iconos.Luna, if (oscuro) "Modo claro" else "Modo oscuro", tint = p.texto)
        }
        if (alAjustes != null) IconButton(onClick = alAjustes) { Icon(Iconos.Ajustes, "Ajustes", tint = p.texto) }
    }
}

/** Barra de abajo, compacta (como Spotify): ícono y nombre, sin espacio de más. */
@Composable
fun BarraInferior(pestana: String, alElegir: (String) -> Unit) {
    val p = LocalPaleta.current
    Column(
        Modifier
            .fillMaxWidth()
            .background(p.fondo)
            .navigationBarsPadding()
    ) {
        HorizontalDivider(color = p.borde, thickness = 0.5.dp)
        Row(Modifier.fillMaxWidth().height(58.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            ItemBarra(Iconos.Descargar, "Descargar", pestana == "descargar", Modifier.weight(1f)) { alElegir("descargar") }
            ItemBarra(Iconos.Nota, "Reproductor", pestana == "reproductor", Modifier.weight(1f)) { alElegir("reproductor") }
        }
    }
}

@Composable
private fun ItemBarra(icono: ImageVector, texto: String, activo: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPaleta.current
    val color = if (activo) p.texto else p.tenue
    Column(
        modifier
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(width = 52.dp, height = 26.dp), contentAlignment = Alignment.Center) {
            Icon(icono, null, tint = if (activo) p.acento else color, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.height(2.dp))
        Text(texto, color = color, fontSize = 11.sp, fontWeight = if (activo) FontWeight.SemiBold else FontWeight.Normal)
    }
}

/** Color principal de una portada (para el fondo del reproductor, como Spotify). */
fun colorDePortada(bmp: Bitmap?, defecto: Color): Color {
    if (bmp == null) return defecto
    return try {
        val paleta = Palette.from(bmp).maximumColorCount(16).generate()
        val muestra = paleta.darkVibrantSwatch ?: paleta.vibrantSwatch ?: paleta.dominantSwatch ?: paleta.darkMutedSwatch
        muestra?.rgb?.let { Color(it) } ?: defecto
    } catch (e: Exception) {
        defecto
    }
}

/** Si la portada es muy clara (blanca, gris claro), se oscurece para que el texto blanco se lea bien. */
fun paraTextoBlanco(c: Color): Color {
    var r = c
    var n = 0
    while (r.luminance() > 0.18f && n < 8) {
        r = Color(r.red * 0.8f, r.green * 0.8f, r.blue * 0.8f, 1f)
        n++
    }
    return r
}

/** Oscurece un color mezclándolo con el fondo (para que el texto blanco siempre se lea). */
fun oscurecer(c: Color, fondo: Color, cuanto: Float): Color = c.copy(alpha = 1f - cuanto).compositeOver(fondo)
