package com.descargador.mp3mp4

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- vista previa
class EstadoVista {
    val filas = mutableStateListOf<FilaVista>()
    var texto by mutableStateOf("")
    var terminado by mutableStateOf(false)
    var abierta by mutableStateOf(false)
    var seccion by mutableStateOf(Seccion.MUSICA)
    var soloAudio by mutableStateOf(false)  // «Solo el audio» de un video: se baja como audio
    /** Nombres nuevos elegidos en la vista previa (opcional): clave de la fila → nombre. */
    val nombres = mutableStateMapOf<String, String>()
    private var generacion = 0
    private val principal = Handler(Looper.getMainLooper())

    fun abrir(ctx: Context, alcance: CoroutineScope, urls: List<String>, op: Opciones) {
        cerrar()
        val gen = ++generacion
        filas.clear()
        nombres.clear()
        terminado = false
        texto = "Buscando información…"
        seccion = op.seccion
        soloAudio = op.soloAudio
        abierta = true
        alcance.launch(Dispatchers.IO) {
            Vista.revisar(
                ctx, urls, op,
                alAgregar = { f -> principal.post { if (gen == generacion) filas.add(f) } },
                alEstado = { t -> principal.post { if (gen == generacion) texto = t } },
            )
            principal.post {
                if (gen == generacion && abierta) {
                    terminado = true
                    val total = filas.count { !it.grupo && !it.error }
                    val errores = filas.count { it.error }
                    texto = "Listo: encontré $total elemento(s)" + (if (errores > 0) ", $errores link(s) con error" else "") + "."
                }
            }
        }
    }

    fun cerrar() {
        if (abierta) {
            generacion++
            Vista.cancelar()
            abierta = false
        }
    }
}

private fun unir(actual: String, nuevo: String): String {
    val a = actual.trimEnd()
    return (if (a.isEmpty()) "" else "$a\n") + nuevo.trim() + "\n"
}

// ------------------------------------------------------------ pantalla
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PantallaPrincipal(
    ajustes: Ajustes, oscuro: Boolean, cambiarTema: () -> Unit,
    insets: WindowInsets = WindowInsets.safeDrawing,
    alReproducir: (List<android.net.Uri>) -> Unit = {},
) {
    val ctx = LocalContext.current
    val p = LocalPaleta.current
    val alcance = rememberCoroutineScope()
    val portapapeles = LocalClipboardManager.current

    val listo by Estado.motorListo.collectAsState()
    val errorMotor by Estado.errorMotor.collectAsState()
    val ocupado by Estado.ocupado.collectAsState()
    val actualizando by Estado.actualizando.collectAsState()
    val texto by Estado.texto.collectAsState()
    val progreso by Estado.progreso.collectAsState()
    val registro by Estado.registro.collectAsState()
    val version by Estado.versionMotor.collectAsState()
    val compartido by Estado.compartido.collectAsState()
    val recientes by Estado.recientes.collectAsState()

    var seccion by remember { mutableStateOf(if (ajustes.seccion == "videos") Seccion.VIDEOS else Seccion.MUSICA) }
    var linksMusica by rememberSaveable { mutableStateOf("") }
    var linksVideos by rememberSaveable { mutableStateOf("") }
    var fmtMusica by remember { mutableStateOf(ajustes.formatoMusica) }
    var fmtVideo by remember { mutableStateOf(ajustes.formatoVideo) }
    var calidad by remember { mutableStateOf(ajustes.calidadVideo) }
    var listaMusica by remember { mutableStateOf(ajustes.listaMusica) }
    var listaVideos by remember { mutableStateOf(ajustes.listaVideos) }
    var saltarMusica by remember { mutableStateOf(ajustes.saltarMusica) }
    var saltarVideos by remember { mutableStateOf(ajustes.saltarVideos) }
    var carpetaMusica by remember { mutableStateOf(ajustes.carpetaMusica) }
    var carpetaVideos by remember { mutableStateOf(ajustes.carpetaVideos) }
    var carpetaAudios by remember { mutableStateOf(ajustes.carpetaAudios) }
    var aviso by remember { mutableStateOf<Pair<String, String>?>(null) }
    val vista = remember { EstadoVista() }
    val musica = seccion == Seccion.MUSICA

    // Permisos: notificaciones (Android 13+) y, solo en Android 9 o anterior, almacenamiento
    val pedirNotificaciones = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) pedirNotificaciones.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    var pendiente by remember { mutableStateOf<(() -> Unit)?>(null) }
    val pedirAlmacenamiento = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pendiente?.invoke()
        else aviso = "Falta un permiso" to "Sin permiso de almacenamiento no puedo guardar en Música ni en Películas."
        pendiente = null
    }

    // Links que llegaron con «Compartir»
    LaunchedEffect(compartido) {
        if (compartido.isNotEmpty()) {
            val nuevos = compartido.joinToString("\n")
            if (compartido.any { Spotify.esSpotify(it) }) seccion = Seccion.MUSICA
            if (seccion == Seccion.MUSICA) linksMusica = unir(linksMusica, nuevos) else linksVideos = unir(linksVideos, nuevos)
            Estado.compartido.value = emptyList()
        }
    }

    fun opciones() = when {
        musica -> Opciones(Seccion.MUSICA, fmtMusica, null, listaMusica, saltarMusica, limpiarCarpeta(carpetaMusica, "YT MP3"))
        // «Solo el audio» de un video: se baja como MP3 y se guarda en Música / YT Audios (aparte de las canciones)
        fmtVideo == "audio" -> Opciones(Seccion.MUSICA, "mp3", null, listaVideos, saltarVideos, limpiarCarpeta(carpetaAudios, "YT Audios"), soloAudio = true)
        else -> Opciones(Seccion.VIDEOS, fmtVideo, calidad, listaVideos, saltarVideos, limpiarCarpeta(carpetaVideos, "YT Videos"))
    }

    fun guardarAjustes() {
        ajustes.seccion = if (musica) "musica" else "videos"
        ajustes.formatoMusica = fmtMusica
        ajustes.formatoVideo = fmtVideo
        ajustes.calidadVideo = calidad
        ajustes.listaMusica = listaMusica
        ajustes.listaVideos = listaVideos
        ajustes.saltarMusica = saltarMusica
        ajustes.saltarVideos = saltarVideos
        ajustes.carpetaMusica = limpiarCarpeta(carpetaMusica, "YT MP3")
        ajustes.carpetaVideos = limpiarCarpeta(carpetaVideos, "YT Videos")
        ajustes.carpetaAudios = limpiarCarpeta(carpetaAudios, "YT Audios")
    }

    fun enlaces(): List<String>? {
        var urls = extraerLinks(if (musica) linksMusica else linksVideos)
        if (!musica) {
            val deSpotify = urls.filter { Spotify.esSpotify(it) }
            if (deSpotify.isNotEmpty()) {
                urls = urls - deSpotify.toSet()
                aviso = "Spotify no tiene videos" to "Quité ${deSpotify.size} link(s) de Spotify, porque Spotify solo tiene " +
                    "audio. Pégalos en la sección Música MP3."
            }
        }
        if (urls.isEmpty()) {
            if (aviso == null) aviso = "Sin links" to "Pega al menos un link."
            return null
        }
        return urls
    }

    fun conPermiso(accion: () -> Unit) {
        if (Build.VERSION.SDK_INT <= 28 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            pendiente = accion
            pedirAlmacenamiento.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else accion()
    }

    fun descargar(nombres: Map<String, String> = emptyMap()) {
        if (ocupado || !listo) return
        if (actualizando) {
            aviso = "Actualizar descargador" to "Espera a que termine la actualización y vuelve a intentar."
            return
        }
        val urls = enlaces() ?: return
        guardarAjustes()
        val op = opciones()
        conPermiso { DescargaServicio.iniciar(ctx, op, urls, nombres) }
    }

    fun abrirVista() {
        if (ocupado || !listo) return
        val urls = enlaces() ?: return
        guardarAjustes()
        vista.abrir(ctx.applicationContext, alcance, urls, opciones())
    }

    fun actualizar() {
        if (actualizando || ocupado) return
        Estado.actualizando.value = true
        alcance.launch(Dispatchers.IO) {
            val mensaje = try {
                "Listo" to Motor.actualizar(ctx.applicationContext)
            } catch (e: Exception) {
                "No se pudo actualizar" to (e.message ?: "Revisa tu conexión a internet e intenta de nuevo.")
            }
            Estado.actualizando.value = false
            aviso = mensaje
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(p.fondo)
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // Encabezado
            Encabezado(oscuro, cambiarTema)
            Text(
                "Descarga música y videos de YouTube, Spotify, TikTok y más, en la mejor calidad.",
                color = p.tenue, fontSize = 13.sp
            )
            Spacer(Modifier.height(14.dp))

            // Pestañas
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pestana("Música", musica) { seccion = Seccion.MUSICA; ajustes.seccion = "musica" }
                Pestana("Videos", !musica) { seccion = Seccion.VIDEOS; ajustes.seccion = "videos" }
            }
            Spacer(Modifier.height(14.dp))

            Text(
                if (musica) "Pega links de YouTube, Spotify, SoundCloud, TikTok y más, uno por línea. Sirven canciones, álbumes y listas."
                else "Pega links de YouTube, TikTok, Facebook, Twitter/X, Reddit y más, uno por línea. También sirven listas.",
                color = p.tenue, fontSize = 13.sp
            )
            Text("Tip: en YouTube o TikTok toca «Compartir» y elige esta app.", color = p.tenue, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            val links = if (musica) linksMusica else linksVideos
            OutlinedTextField(
                value = links,
                onValueChange = { if (musica) linksMusica = it else linksVideos = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 110.dp, max = 220.dp),
                textStyle = TextStyle(fontSize = 14.sp, color = p.texto),
                placeholder = { Text("Pega aquí tus links…", color = p.tenue) },
                shape = RoundedCornerShape(16.dp),
                colors = coloresCampo(),
            )
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BotonSecundario("Pegar") {
                    portapapeles.getText()?.text?.let { pegado ->
                        if (musica) linksMusica = unir(linksMusica, pegado) else linksVideos = unir(linksVideos, pegado)
                    }
                }
                Spacer(Modifier.width(8.dp))
                BotonSecundario("Limpiar") { if (musica) linksMusica = "" else linksVideos = "" }
                Spacer(Modifier.weight(1f))
                val n = extraerLinks(links).size
                Text("$n link" + if (n == 1) "" else "s", color = p.tenue, fontSize = 13.sp)
            }
            Spacer(Modifier.height(12.dp))

            // Calidad y opciones
            Tarjeta("Calidad y opciones") {
                if (musica) {
                    Opcion("MP3 a 320 kbps: la máxima calidad en MP3, se reproduce en todo", fmtMusica == "mp3") { fmtMusica = "mp3"; ajustes.formatoMusica = "mp3" }
                    Opcion("Audio original sin recodificar (Opus o M4A): máxima fidelidad", fmtMusica == "original") { fmtMusica = "original"; ajustes.formatoMusica = "original" }
                } else {
                    Opcion("MKV: la mejor imagen y sonido posibles", fmtVideo == "video") { fmtVideo = "video"; ajustes.formatoVideo = "video" }
                    Opcion("MP4: compatible con todo (galería, WhatsApp); llega hasta 1080p", fmtVideo == "video_mp4") { fmtVideo = "video_mp4"; ajustes.formatoVideo = "video_mp4" }
                    Opcion("Solo el audio (MP3): para ASMR, podcasts o música de un video. Va a Música / YT Audios", fmtVideo == "audio") { fmtVideo = "audio"; ajustes.formatoVideo = "audio" }
                    if (fmtVideo != "audio") {
                        Text("Calidad:", color = p.texto, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CALIDADES.forEach { (clave, nombre) -> Pildora(nombre, calidad == clave) { calidad = clave; ajustes.calidadVideo = clave } }
                        }
                        Text("Si el video no llega a esa calidad, se baja la mejor que tenga por debajo.", color = p.tenue, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Casilla(
                    if (musica) "Si el link de una canción trae una lista, bajar la lista completa (las de Spotify siempre bajan completas)"
                    else "Si el link de un video trae una lista, bajar la lista completa",
                    if (musica) listaMusica else listaVideos
                ) { if (musica) listaMusica = it else listaVideos = it }
                Casilla(
                    if (musica) "Saltar canciones que ya bajé antes" else "Saltar videos que ya bajé antes",
                    if (musica) saltarMusica else saltarVideos
                ) { if (musica) saltarMusica = it else saltarVideos = it }
                Spacer(Modifier.height(6.dp))
                val soloAudio = !musica && fmtVideo == "audio"
                Text(
                    when {
                        musica -> "Guardar música en:  Música /"
                        soloAudio -> "Guardar audios en:  Música /"
                        else -> "Guardar videos en:  Películas /"
                    },
                    color = p.texto, fontSize = 14.sp,
                )
                OutlinedTextField(
                    value = when { musica -> carpetaMusica; soloAudio -> carpetaAudios; else -> carpetaVideos },
                    onValueChange = { when { musica -> carpetaMusica = it; soloAudio -> carpetaAudios = it; else -> carpetaVideos = it } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = TextStyle(fontSize = 14.sp, color = p.texto),
                    colors = coloresCampo(),
                )
            }
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { descargar() },
                    enabled = listo && !ocupado && !actualizando,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = p.acento, contentColor = p.acentoTexto,
                        disabledContainerColor = p.borde, disabledContentColor = p.tenue
                    ),
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                    modifier = Modifier.weight(1f),
                ) { Text(when { musica -> "Descargar música"; fmtVideo == "audio" -> "Descargar audios"; else -> "Descargar videos" }, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
                Spacer(Modifier.width(8.dp))
                BotonSecundario("Vista previa", enabled = listo && !ocupado) { abrirVista() }
            }
            Spacer(Modifier.height(14.dp))

            // Progreso y registro (compartidos por las dos secciones)
            Text(texto, color = p.texto, fontSize = 14.sp)
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { progreso.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = p.acento,
                trackColor = p.seg,
                drawStopIndicator = {},
            )
            errorMotor?.let {
                Text("No se pudo preparar el motor: $it\nCierra la app y vuelve a abrirla.", color = p.mal, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 6.dp))
            }
            // al terminar: escuchar o ver al instante lo que se acaba de bajar
            if (!ocupado && recientes.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { alReproducir(recientes) },
                    colors = ButtonDefaults.buttonColors(containerColor = p.acento, contentColor = p.acentoTexto),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    androidx.compose.material3.Icon(Iconos.Reproducir, null, Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    val n = recientes.size
                    Text(if (n == 1) "Reproducir lo que bajaste" else "Reproducir lo que bajaste ($n)", fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(8.dp))
            Registro(registro)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                BotonSecundario("Cancelar", enabled = ocupado) { Motor.cancelar() }
                Spacer(Modifier.weight(1f))
                BotonSecundario(if (actualizando) "Actualizando…" else "Actualizar descargador",
                    enabled = listo && !ocupado && !actualizando) { actualizar() }
            }
            if (version.isNotBlank()) {
                Text("Motor: yt-dlp $version", color = p.tenue, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(12.dp))
        }
    }

    aviso?.let { (titulo, mensaje) ->
        AlertDialog(
            onDismissRequest = { aviso = null },
            confirmButton = { TextButton(onClick = { aviso = null }) { Text("Entendido", color = p.acento) } },
            title = { Text(titulo, color = p.texto) },
            text = { Text(mensaje, color = p.texto) },
            containerColor = p.superficie,
        )
    }

    if (vista.abierta) {
        DialogoVista(vista) {
            val nombres = vista.nombres.toMap()
            vista.cerrar()
            descargar(nombres)
        }
    }
}

// ---------------------------------------------------------- componentes
@Composable
internal fun coloresCampo() = LocalPaleta.current.let { p ->
    OutlinedTextFieldDefaults.colors(
        focusedBorderColor = p.acento, unfocusedBorderColor = p.borde,
        focusedTextColor = p.texto, unfocusedTextColor = p.texto, cursorColor = p.acento,
        focusedContainerColor = p.superficie, unfocusedContainerColor = p.superficie,
    )
}

@Composable
internal fun BotonSecundario(texto: String, enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalPaleta.current
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = p.seg, contentColor = p.texto,
            disabledContainerColor = p.seg.copy(alpha = 0.5f), disabledContentColor = p.tenue
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) { Text(texto, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
}

@Composable
internal fun Pestana(texto: String, activa: Boolean, onClick: () -> Unit) {
    val p = LocalPaleta.current
    // como los filtros de YouTube Music: el elegido resalta en blanco (o negro en modo claro)
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (activa) p.texto else p.seg,
            contentColor = if (activa) p.fondo else p.texto,
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
    ) { Text(texto, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) }
}

@Composable
private fun Tarjeta(titulo: String, contenido: @Composable ColumnScope.() -> Unit) {
    val p = LocalPaleta.current
    val forma = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(forma)
            .background(p.superficie)
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        Text(titulo, color = p.texto, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        contenido()
    }
}

@Composable
private fun Opcion(texto: String, elegida: Boolean, onClick: () -> Unit) {
    val p = LocalPaleta.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = elegida, onClick = onClick,
            colors = RadioButtonDefaults.colors(selectedColor = p.acento, unselectedColor = p.tenue))
        Text(texto, color = p.texto, fontSize = 14.sp)
    }
}

@Composable
private fun Casilla(texto: String, marcada: Boolean, alCambiar: (Boolean) -> Unit) {
    val p = LocalPaleta.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { alCambiar(!marcada) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = marcada, onCheckedChange = alCambiar,
            colors = CheckboxDefaults.colors(checkedColor = p.acento, uncheckedColor = p.tenue, checkmarkColor = p.acentoTexto))
        Text(texto, color = p.texto, fontSize = 14.sp)
    }
}

@Composable
private fun Pildora(texto: String, elegida: Boolean, onClick: () -> Unit) {
    val p = LocalPaleta.current
    FilterChip(
        selected = elegida,
        onClick = onClick,
        label = { Text(texto, fontSize = 13.sp) },
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = p.seg, labelColor = p.texto,
            selectedContainerColor = p.texto, selectedLabelColor = p.fondo,
        ),
        border = null,
    )
}

@Composable
private fun Registro(lineas: List<Linea>) {
    val p = LocalPaleta.current
    val scroll = rememberScrollState()
    LaunchedEffect(Unit) { snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) } }
    val forma = RoundedCornerShape(16.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .height(150.dp)
            .clip(forma)
            .background(p.superficie)
            .padding(12.dp)
    ) {
        Column(Modifier.verticalScroll(scroll)) {
            lineas.forEach {
                Text(
                    it.texto, fontSize = 12.sp,
                    color = when (it.tipo) {
                        TipoLinea.OK -> p.ok
                        TipoLinea.MAL -> p.mal
                        TipoLinea.TENUE -> p.tenue
                    }
                )
            }
        }
    }
}

@Composable
private fun DialogoVista(vista: EstadoVista, alDescargar: () -> Unit) {
    val p = LocalPaleta.current
    var editando by remember { mutableStateOf<FilaVista?>(null) }
    editando?.let { fila -> DialogoNombre(vista, fila) { editando = null } }
    Dialog(onDismissRequest = { vista.cerrar() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(p.fondo)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(16.dp)
        ) {
            Text(
                "Vista previa · " + when { vista.soloAudio -> "Audios"; vista.seccion == Seccion.VIDEOS -> "Videos"; else -> "Música" },
                color = p.texto, fontSize = 20.sp, fontWeight = FontWeight.SemiBold
            )
            Text(vista.texto, color = p.tenue, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
            if (!vista.terminado) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.acento, trackColor = p.seg)
                Spacer(Modifier.height(8.dp))
            }
            LazyColumn(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.superficie)
                    .border(1.dp, p.borde, RoundedCornerShape(8.dp))
            ) {
                items(vista.filas) { f ->
                    FilaDeVista(f, f.clave?.let { vista.nombres[it] }) {
                        if (f.clave != null && vista.terminado) editando = f
                    }
                }
            }
            Text("Los tamaños con ≈ son aproximados. Nada se baja hasta que pulses Descargar. " +
                "Toca un título para cambiarle el nombre (opcional).",
                color = p.tenue, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))

            val elementos = vista.filas.filter { !it.grupo && !it.error }
            val tienes = elementos.count { it.yaLoTienes }
            val porBajar = elementos.filter { !it.yaLoTienes }
            val bytes = porBajar.sumOf { it.tamano ?: 0L }
            val aproximado = porBajar.any { it.aproximado || it.tamano == null }
            var total = "Se bajarán ${porBajar.size} archivo(s)"
            if (bytes > 0) total += " · " + (if (aproximado) "≈ " else "") + Vista.tamano(bytes)
            if (tienes > 0) total += " · $tienes ya los tienes"
            if (vista.terminado) {
                Text(total, color = p.texto, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
            }
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = alDescargar,
                    enabled = vista.terminado && porBajar.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = p.acento, contentColor = p.acentoTexto,
                        disabledContainerColor = p.borde, disabledContentColor = p.tenue
                    ),
                    shape = RoundedCornerShape(8.dp),
                ) { Text(when { vista.soloAudio -> "Descargar audios"; vista.seccion == Seccion.VIDEOS -> "Descargar videos"; else -> "Descargar música" }, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.width(8.dp))
                BotonSecundario("Cerrar") { vista.cerrar() }
            }
        }
    }
}

/** Cuadro para escribir el nombre nuevo de una canción o video. */
@Composable
private fun DialogoNombre(vista: EstadoVista, fila: FilaVista, cerrar: () -> Unit) {
    val p = LocalPaleta.current
    val clave = fila.clave ?: return
    // el nombre aparece seleccionado: lo que escribas lo reemplaza
    var campo by remember {
        val inicial = vista.nombres[clave] ?: fila.titulo
        mutableStateOf(TextFieldValue(inicial, TextRange(0, inicial.length)))
    }
    val foco = remember { FocusRequester() }
    LaunchedEffect(Unit) { foco.requestFocus() }  // que salga el teclado
    fun guardar() {
        val nuevo = campo.text.trim().split(' ', '\t').filter { it.isNotEmpty() }.joinToString(" ")
        if (nuevo.isEmpty() || nuevo == fila.titulo) vista.nombres.remove(clave) else vista.nombres[clave] = nuevo
        cerrar()
    }
    AlertDialog(
        onDismissRequest = cerrar,
        title = { Text("Cambiar nombre", color = p.texto) },
        text = {
            Column {
                Text("Así se llamará el archivo:", color = p.tenue, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = campo,
                    onValueChange = { campo = it.copy(text = it.text.replace("\n", " ")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(foco),
                    textStyle = TextStyle(fontSize = 15.sp, color = p.texto),
                    colors = coloresCampo(),
                )
                if (vista.nombres.containsKey(clave)) {
                    TextButton(onClick = { vista.nombres.remove(clave); cerrar() }) {
                        Text("Volver al nombre original", color = p.tenue)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { guardar() }) { Text("Guardar", color = p.acento) } },
        dismissButton = { TextButton(onClick = cerrar) { Text("Cancelar", color = p.tenue) } },
        containerColor = p.superficie,
    )
}

@Composable
private fun FilaDeVista(f: FilaVista, nuevoNombre: String? = null, alTocar: () -> Unit = {}) {
    val p = LocalPaleta.current
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = f.clave != null, onClick = alTocar)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            (if (f.grupo) "▸ " else if (f.error) "✗ " else if (nuevoNombre != null) "✎ " else "") +
                (nuevoNombre ?: f.titulo),
            color = when {
                f.error -> p.mal
                f.grupo -> p.acento
                f.yaLoTienes -> p.tenue
                else -> p.texto
            },
            fontSize = 14.sp,
            fontWeight = if (f.grupo) FontWeight.SemiBold else FontWeight.Normal,
        )
        if (!f.grupo && !f.error) {
            val tam = Vista.tamano(f.tamano).let { if (f.tamano != null && f.aproximado) "≈ $it" else it }
            Text(
                "${Vista.duracion(f.duracion)} · ${f.calidad} · $tam · " + if (f.yaLoTienes) "Ya lo tienes" else "Se bajará",
                color = p.tenue, fontSize = 12.sp
            )
        }
    }
    HorizontalDivider(color = p.borde)
}
