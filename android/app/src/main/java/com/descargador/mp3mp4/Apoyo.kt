package com.descargador.mp3mp4

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Apoyo voluntario (la app es y será gratis): un botón «Apoyar» y, cada 20 descargas y como
 * mucho una vez por semana, una invitación amable. Si la persona dice «Ya apoyé», nunca más.
 */
object Apoyo {
    const val URL = "https://ko-fi.com/gondany"
    private const val CADA = 20
    private const val PAUSA_MS = 7L * 24 * 3600 * 1000

    val invitar = MutableStateFlow(false)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("apoyo", Context.MODE_PRIVATE)

    /** Después de cada descarga que bajó algo. */
    fun contar(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("hecho", false)) return
        val n = p.getInt("descargas", 0) + 1
        val ahora = System.currentTimeMillis()
        if (n >= CADA && ahora - p.getLong("ultimo", 0L) >= PAUSA_MS) {
            p.edit().putInt("descargas", 0).putLong("ultimo", ahora).apply()
            invitar.value = true
        } else {
            p.edit().putInt("descargas", n).apply()
        }
    }

    fun yaApoye(ctx: Context) {
        prefs(ctx).edit().putBoolean("hecho", true).apply()
        invitar.value = false
    }

    fun abrir(ctx: Context) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
        }
    }
}

@Composable
fun InvitacionApoyo() {
    val p = LocalPaleta.current
    val ctx = LocalContext.current
    val mostrar by Apoyo.invitar.collectAsState()
    if (!mostrar) return
    AlertDialog(
        onDismissRequest = { Apoyo.invitar.value = false },
        icon = { Icon(Iconos.Corazon, null, tint = p.acento, modifier = Modifier.size(30.dp)) },
        title = { Text("¿Te sirve Clipbag?", color = p.texto) },
        text = {
            Text(
                "Clipbag es gratis y lo seguirá siendo, sin anuncios. Si te ha sido útil y quieres, " +
                    "puedes apoyar el proyecto con lo que gustes. Ayuda a seguir mejorándolo. ¡Gracias por usarlo!",
                color = p.texto,
            )
        },
        confirmButton = {
            TextButton(onClick = { Apoyo.invitar.value = false; Apoyo.abrir(ctx) }) {
                Text("Apoyar", color = p.acento, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { Apoyo.yaApoye(ctx) }) { Text("Ya apoyé", color = p.tenue) }
                TextButton(onClick = { Apoyo.invitar.value = false }) { Text("Ahora no", color = p.tenue) }
            }
        },
        containerColor = p.superficie,
    )
}

/** Botón «♥ Apoyar» del encabezado: se nota (borde y letra rosa) pero no estorba. */
@Composable
fun BotonApoyar() {
    val p = LocalPaleta.current
    val ctx = LocalContext.current
    val forma = RoundedCornerShape(50)
    Row(
        Modifier
            .clip(forma)
            .border(1.dp, p.acento, forma)
            .clickable { Apoyo.abrir(ctx) }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Iconos.Corazon, null, tint = p.acento, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Apoyar", color = p.acento, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
