package com.descargador.mp3mp4

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        recibir(intent)
        val ajustes = Ajustes(this)
        setContent {
            val sistemaOscuro = isSystemInDarkTheme()
            var tema by remember { mutableStateOf(ajustes.tema) }
            val oscuro = when (tema) {
                "oscuro" -> true
                "claro" -> false
                else -> sistemaOscuro
            }
            val vista = LocalView.current
            SideEffect {
                val barras = WindowCompat.getInsetsController(window, vista)
                barras.isAppearanceLightStatusBars = !oscuro
                barras.isAppearanceLightNavigationBars = !oscuro
            }
            TemaApp(oscuro) {
                AppClipbag(ajustes, oscuro) {
                    tema = if (oscuro) "claro" else "oscuro"
                    ajustes.tema = tema
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Reproductor.conectar(this)
    }

    override fun onResume() {
        super.onResume()
        // si la app se queda abierta mucho tiempo, vuelve a buscar actualización (cada 6 h)
        kotlin.concurrent.thread(name = "revisar-actualizacion") { Motor.actualizarAlAbrir(applicationContext) }
        kotlin.concurrent.thread(name = "revisar-version") { VersionNueva.revisar(applicationContext) }
        VersionNueva.alVolver(this)  // si fue a dar el permiso para instalar, sigue con la instalación
    }

    override fun onStop() {
        super.onStop()
        // Los videos no siguen en segundo plano (salvo en la ventana flotante): se pausan y se
        // recuerda dónde ibas. La música sí sigue sonando.
        Reproductor.videoAbierto.value?.let { id ->
            Biblioteca.guardarPosicion(this, id, Reproductor.posicion(), Reproductor.duracion.value)
            Reproductor.pausar()
        }
        Reproductor.desconectar()
    }

    /** Al salir de la app con un video sonando, sigue en una ventana flotante. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Reproductor.videoAbierto.value != null && Reproductor.sonando.value) entrarVentanita()
    }

    fun entrarVentanita() {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            val tam = Reproductor.jugador?.videoSize
            var proporcion = if (tam != null && tam.width > 0 && tam.height > 0) tam.width.toFloat() / tam.height else 16f / 9f
            proporcion = proporcion.coerceIn(1f / 2.39f, 2.39f)  // límites que pide Android
            val params = PictureInPictureParams.Builder().setAspectRatio(Rational((proporcion * 1000).toInt(), 1000)).build()
            enterPictureInPictureMode(params)
        } catch (e: Exception) {
            // el celular no permite ventana flotante: no pasa nada
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        Estado.enVentanita.value = isInPictureInPictureMode
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        recibir(intent)
    }

    /** Links que llegan desde «Compartir» en YouTube, TikTok, Spotify, el navegador, etc. */
    private fun recibir(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val texto = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val links = extraerLinks(texto)
        if (links.isNotEmpty()) Estado.compartido.value = Estado.compartido.value + links
    }
}

/** La app completa: pestañas Descargar y Reproductor, mini barra y video a pantalla completa. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppClipbag(ajustes: Ajustes, oscuro: Boolean, cambiarTema: () -> Unit) {
    val p = LocalPaleta.current
    val ctx = LocalContext.current
    val alcance = rememberCoroutineScope()
    var pestana by rememberSaveable { mutableStateOf("descargar") }
    var completo by rememberSaveable { mutableStateOf(false) }
    val videoAbierto by Reproductor.videoAbierto.collectAsState()
    val enVentanita by Estado.enVentanita.collectAsState()
    val actual by Reproductor.actual.collectAsState()
    val teclado = WindowInsets.isImeVisible
    AvisoVersionNueva()
    InvitacionApoyo()

    fun abrirVideo(v: Video) {
        val id = "v${v.id}"
        Reproductor.videoAbierto.value = id
        Reproductor.reproducir(listOf(Biblioteca.item(v)), 0, false, Biblioteca.posicionGuardada(ctx, id))
    }

    fun cerrarVideo() {
        val id = Reproductor.videoAbierto.value ?: return
        Biblioteca.guardarPosicion(ctx, id, Reproductor.posicion(), Reproductor.duracion.value)
        Reproductor.detener()
        Reproductor.videoAbierto.value = null
    }

    /** «Reproducir lo que bajaste»: abre el Reproductor con esas canciones (o el video). */
    fun reproducirRecientes(uris: List<Uri>) {
        alcance.launch {
            val ids = uris.mapNotNull { it.lastPathSegment?.toLongOrNull() }
            val (deVideo, deAudio) = uris.partition { it.toString().contains("/video/") }
            if (deAudio.isNotEmpty()) {
                val todas = withContext(Dispatchers.IO) { Biblioteca.canciones(ctx) }
                val porId = todas.associateBy { it.id }
                val lista = ids.mapNotNull { porId[it] }
                if (lista.isNotEmpty()) {
                    pestana = "reproductor"
                    Reproductor.reproducir(lista.map { Biblioteca.item(it) })
                    completo = true
                }
            } else if (deVideo.isNotEmpty()) {
                val todos = withContext(Dispatchers.IO) { Biblioteca.videos(ctx) }
                todos.firstOrNull { it.id in ids }?.let { pestana = "reproductor"; abrirVideo(it) }
            }
        }
    }

    if (videoAbierto != null) {
        PantallaVideo(
            enVentanita = enVentanita,
            alCerrar = { cerrarVideo() },
            alVentanita = { (ctx.actividad() as? MainActivity)?.entrarVentanita() },
        )
        return
    }

    if (completo && actual != null && !Biblioteca.esVideo(actual)) {
        ReproductorCompleto { completo = false }
        return
    }

    val arriba = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    Column(
        Modifier
            .fillMaxSize()
            .background(p.fondo)
    ) {
        Box(Modifier.weight(1f)) {
            if (pestana == "descargar") {
                PantallaPrincipal(
                    ajustes, oscuro, cambiarTema,
                    insets = if (teclado) WindowInsets.safeDrawing else arriba,
                    alReproducir = { reproducirRecientes(it) },
                )
            } else {
                Box(Modifier.windowInsetsPadding(arriba)) {
                    PantallaReproductor(oscuro, cambiarTema, alAbrirVideo = { abrirVideo(it) }, alIrADescargar = { pestana = "descargar" })
                }
            }
        }
        if (!teclado) {
            if (actual != null && !Biblioteca.esVideo(actual)) MiniReproductor { completo = true }
            BarraInferior(pestana) { pestana = it }
        }
    }
}
