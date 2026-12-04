package com.descargador.mp3mp4

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

fun Context.actividad(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Video a pantalla completa. En «ventana flotante» (PiP) solo se ve la imagen. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PantallaVideo(enVentanita: Boolean, alCerrar: () -> Unit, alVentanita: () -> Unit) {
    val ctx = LocalContext.current
    val actividad = remember { ctx.actividad() }
    val actual by Reproductor.actual.collectAsState()
    var controlesVisibles by remember { mutableStateOf(true) }
    val control = Reproductor.control

    BackHandler(enabled = !enVentanita, onBack = alCerrar)
    DisposableEffect(Unit) {
        onDispose { actividad?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShowSubtitleButton(false)
                    keepScreenOn = true
                    setFullscreenButtonClickListener { completa ->
                        actividad?.requestedOrientation =
                            if (completa) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                    setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
                        controlesVisibles = v == View.VISIBLE
                    })
                }
            },
            update = { vista ->
                if (vista.player !== control) vista.player = control
                vista.useController = !enVentanita
                if (enVentanita) vista.hideController()
            },
            onRelease = { it.player = null },
            modifier = Modifier.fillMaxSize(),
        )

        if (!enVentanita && controlesVisibles) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = alCerrar, modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.45f))) {
                    Icon(Iconos.Atras, "Cerrar video", tint = Color.White)
                }
                Text(
                    actual?.mediaMetadata?.title?.toString().orEmpty(), color = Color.White, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    IconButton(onClick = alVentanita, modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.45f))) {
                        Icon(Iconos.Ventanita, "Ventana flotante", tint = Color.White, modifier = Modifier.size(22.dp))
                    }
                }
                Spacer(Modifier.size(4.dp))
            }
        }
    }
}
