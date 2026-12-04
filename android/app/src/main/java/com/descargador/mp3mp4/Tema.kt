package com.descargador.mp3mp4

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Los mismos colores que la app de PC. */
data class Paleta(
    val fondo: Color, val superficie: Color, val texto: Color, val tenue: Color, val borde: Color,
    val hover: Color, val seg: Color, val acento: Color, val acentoOscuro: Color, val acentoTexto: Color,
    val ok: Color, val mal: Color,
)

val CLARO = Paleta(
    fondo = Color(0xFFF6F6F7), superficie = Color(0xFFFFFFFF), texto = Color(0xFF18181B),
    tenue = Color(0xFF63636B), borde = Color(0xFFE2E2E6), hover = Color(0xFFEDEDF0), seg = Color(0xFFECECEF),
    acento = Color(0xFFE11D48), acentoOscuro = Color(0xFFBE123C), acentoTexto = Color.White,
    ok = Color(0xFF1A7F37), mal = Color(0xFFC62828),
)

val OSCURO = Paleta(
    fondo = Color(0xFF0D0D0F), superficie = Color(0xFF18181B), texto = Color(0xFFF4F4F5),
    tenue = Color(0xFFA1A1AA), borde = Color(0xFF2A2A2F), hover = Color(0xFF26262B), seg = Color(0xFF222226),
    acento = Color(0xFFF43F5E), acentoOscuro = Color(0xFFE11D48), acentoTexto = Color.White,
    ok = Color(0xFF3FB950), mal = Color(0xFFFF6B6B),
)

val LocalPaleta = staticCompositionLocalOf { CLARO }

@Composable
fun TemaApp(oscuro: Boolean, contenido: @Composable () -> Unit) {
    val p = if (oscuro) OSCURO else CLARO
    val esquema = if (oscuro) darkColorScheme(
        primary = p.acento, onPrimary = p.acentoTexto, background = p.fondo, onBackground = p.texto,
        surface = p.superficie, onSurface = p.texto, surfaceVariant = p.seg, onSurfaceVariant = p.tenue,
        outline = p.borde, error = p.mal, surfaceContainerHigh = p.superficie,
    ) else lightColorScheme(
        primary = p.acento, onPrimary = p.acentoTexto, background = p.fondo, onBackground = p.texto,
        surface = p.superficie, onSurface = p.texto, surfaceVariant = p.seg, onSurfaceVariant = p.tenue,
        outline = p.borde, error = p.mal, surfaceContainerHigh = p.superficie,
    )
    CompositionLocalProvider(LocalPaleta provides p) {
        MaterialTheme(colorScheme = esquema, content = contenido)
    }
}
