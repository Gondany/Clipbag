package com.descargador.mp3mp4

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val NEGRO = Color(0xFF0D0D0F)
private val BLANCO = Color.White

// ------------------------------------------------------------------ utilidades
fun tiempo(ms: Long): String {
    if (ms <= 0) return "0:00"
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val r = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
}

@Composable
fun imagenDe(uri: Uri?, video: Boolean, lado: Int): Bitmap? {
    val ctx = LocalContext.current
    val imagen by produceState<Bitmap?>(null, uri, lado) {
        value = if (uri == null) null else withContext(Dispatchers.IO) { Biblioteca.imagen(ctx, uri, lado, video) }
    }
    return imagen
}

/** Portada de canción o cuadro de video; si no tiene, un fondo con el ícono. */
@Composable
fun Portada(uri: Uri?, video: Boolean, modifier: Modifier, esquina: Dp = 8.dp, lado: Int = 160) {
    val p = LocalPaleta.current
    val bmp = imagenDe(uri, video, lado)
    Box(modifier.clip(RoundedCornerShape(esquina)).background(p.seg), contentAlignment = Alignment.Center) {
        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(if (video) Iconos.Video else Iconos.Nota, null, tint = p.tenue, modifier = Modifier.fillMaxSize(0.42f))
    }
}

@Composable
private fun BotonIcono(icono: ImageVector, descripcion: String, tinte: Color, tam: Dp = 26.dp, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icono, descripcion, tint = tinte, modifier = Modifier.size(tam)) }
}

@Composable
private fun BotonPildora(texto: String, icono: ImageVector, principal: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalPaleta.current
    Button(
        onClick = onClick, modifier = modifier, shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (principal) p.acento else p.seg,
            contentColor = if (principal) p.acentoTexto else p.texto,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Icon(icono, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(texto, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

// ------------------------------------------------------------------ pantalla Reproductor
@Composable
fun PantallaReproductor(
    oscuro: Boolean,
    cambiarTema: () -> Unit,
    alAbrirVideo: (Video) -> Unit,
    alIrADescargar: () -> Unit,
) {
    val ctx = LocalContext.current
    val p = LocalPaleta.current
    var seccion by rememberSaveable { mutableStateOf("musica") }
    var recarga by remember { mutableIntStateOf(0) }
    var tipos by remember { mutableIntStateOf(0) }  // cambia al mover algo entre Canciones y Audios
    var canciones by remember { mutableStateOf<List<Cancion>?>(null) }
    var videos by remember { mutableStateOf<List<Video>?>(null) }
    var playlists by remember(seccion) { mutableStateOf(Biblioteca.playlists(ctx, seccion == "audios")) }
    var playlistAbierta by rememberSaveable { mutableStateOf<String?>(null) }
    var busqueda by rememberSaveable { mutableStateOf("") }
    var paraAgregar by remember { mutableStateOf<Cancion?>(null) }
    var nuevaPlaylist by remember { mutableStateOf(false) }
    var borrarPlaylist by remember { mutableStateOf<String?>(null) }
    var paraEliminar by remember { mutableStateOf<Triple<Uri, String, String>?>(null) }  // uri, mediaId, nombre
    var eliminando by remember { mutableStateOf<Triple<Uri, String, String>?>(null) }

    // ---------- permiso para ver toda la música y videos del celular
    val permisos = if (Build.VERSION.SDK_INT >= 33)
        arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VIDEO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    fun faltaPermiso() = permisos.any { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
    var sinPermiso by remember { mutableStateOf(faltaPermiso()) }
    var yaPedido by rememberSaveable { mutableStateOf(false) }
    val pedir = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        sinPermiso = faltaPermiso()
        recarga++
    }
    LaunchedEffect(Unit) {
        if (sinPermiso && !yaPedido) {
            yaPedido = true
            pedir.launch(permisos)
        }
    }

    // ---------- borrar canción o video
    fun terminarBorrado(t: Triple<Uri, String, String>) {
        if (Reproductor.actual.value?.mediaId == t.second) Reproductor.quitarActual()
        Biblioteca.quitarRastro(ctx, t.first, t.second)
        playlists = Biblioteca.playlists(ctx, seccion == "audios")
        recarga++
    }
    val confirmarBorrado = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val t = eliminando
        eliminando = null
        if (r.resultCode == Activity.RESULT_OK && t != null) terminarBorrado(t)
    }
    fun eliminar(t: Triple<Uri, String, String>) {
        if (Reproductor.actual.value?.mediaId == t.second) Reproductor.quitarActual()
        if (Biblioteca.borrarArchivo(ctx, t.first)) {
            terminarBorrado(t)
        } else {
            val pregunta = Biblioteca.pedirPermisoBorrar(ctx, t.first)
            if (pregunta != null) {
                eliminando = t
                confirmarBorrado.launch(IntentSenderRequest.Builder(pregunta).build())
            } else if (!Biblioteca.borrarArchivo(ctx, t.first)) {
                recarga++
            } else terminarBorrado(t)
        }
    }

    // ---------- se actualiza solo (descargas nuevas, archivos borrados)
    DisposableEffect(Unit) {
        val observador = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { recarga++ }
        }
        ctx.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observador)
        ctx.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observador)
        onDispose { ctx.contentResolver.unregisterContentObserver(observador) }
    }
    LaunchedEffect(recarga) {
        delay(if (recarga == 0) 0 else 350)
        val todas = withContext(Dispatchers.IO) { Biblioteca.canciones(ctx).also { Biblioteca.moverPlaylistsDeAudios(ctx, it) } }
        canciones = todas
        playlists = Biblioteca.playlists(ctx, seccion == "audios")
        videos = withContext(Dispatchers.IO) { Biblioteca.videos(ctx) }
    }

    fun guardar(nuevo: Map<String, List<Long>>) {
        playlists = LinkedHashMap(nuevo)
        Biblioteca.guardarPlaylists(ctx, nuevo, seccion == "audios")
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(p.fondo)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(8.dp))
        Encabezado(oscuro, cambiarTema)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pestana("Canciones", seccion == "musica") { seccion = "musica"; playlistAbierta = null }
            Pestana("Audios", seccion == "audios") { seccion = "audios"; playlistAbierta = null }
            Pestana("Videos", seccion == "videos") { seccion = "videos"; playlistAbierta = null }
        }
        Spacer(Modifier.height(12.dp))
        if (sinPermiso) AvisoPermiso {
            if (Build.VERSION.SDK_INT >= 23 && permisos.any { (ctx as? Activity)?.shouldShowRequestPermissionRationale(it) == true }) {
                pedir.launch(permisos)
            } else {
                // Android ya no vuelve a preguntar: se abre la pantalla de permisos de la app
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
            }
        }

        if (seccion == "musica" || seccion == "audios") {
            val esAudios = seccion == "audios"
            val separadas = remember(canciones, tipos) { canciones?.partition { !Biblioteca.esOtroAudio(ctx, it) } }
            val todas = if (esAudios) separadas?.second else separadas?.first
            val abierta = playlistAbierta
            when {
                todas == null -> Cargando()
                abierta != null && playlists.containsKey(abierta) -> {
                    val porId = canciones.orEmpty().associateBy { it.id }
                    VistaPlaylist(
                        nombre = abierta, canciones = playlists[abierta].orEmpty().mapNotNull { porId[it] }, esAudios = esAudios,
                        alVolver = { playlistAbierta = null },
                        alQuitar = { c -> guardar(playlists.toMutableMap().also { it[abierta] = it[abierta].orEmpty() - c.id }) },
                        alBorrar = { borrarPlaylist = abierta },
                    )
                }
                todas.isEmpty() -> if (esAudios) Vacio(
                    "No hay otros audios",
                    "Aquí van los audios que no son canciones: clips de menos de un minuto y efectos de sonido. " +
                        "También puedes mandar aquí cualquier canción con su menú ⋮.",
                    alIrADescargar,
                ) else Vacio(
                    "Aún no tienes canciones",
                    "Las canciones que bajes en Descargar aparecerán aquí, listas para escuchar.",
                    alIrADescargar,
                )
                else -> {
                    val q = Biblioteca.normalizar(busqueda.trim())
                    val filtradas = if (q.isEmpty()) todas else todas.filter {
                        Biblioteca.normalizar("${it.titulo} ${it.artista} ${it.album}").contains(q)
                    }
                    ListaMusica(
                        canciones = filtradas, total = todas.size, busqueda = busqueda, esAudios = esAudios,
                        alBuscar = { busqueda = it },
                        alMover = { c -> Biblioteca.ponerTipo(ctx, c.id, !esAudios); tipos++ },
                        playlists = playlists, todas = canciones.orEmpty(),
                        alAbrirPlaylist = { playlistAbierta = it },
                        alNuevaPlaylist = { nuevaPlaylist = true },
                        alAgregarAPlaylist = { paraAgregar = it },
                        alEliminar = { c -> paraEliminar = Triple(c.uri, "a${c.id}", c.titulo) },
                    )
                }
            }
        } else {
            val lista = videos
            when {
                lista == null -> Cargando()
                lista.isEmpty() -> Vacio(
                    "Aún no tienes videos",
                    "Los videos que bajes en Descargar aparecerán aquí.",
                    alIrADescargar,
                )
                else -> ListaVideos(lista, alAbrirVideo) { v -> paraEliminar = Triple(v.uri, "v${v.id}", v.titulo) }
            }
        }
    }

    // ---------- diálogos
    if (nuevaPlaylist) {
        DialogoNombrePlaylist(
            existentes = playlists.keys,
            alCerrar = { nuevaPlaylist = false },
            alCrear = { nombre ->
                val m = LinkedHashMap(playlists)
                m[nombre] = paraAgregar?.let { listOf(it.id) } ?: emptyList()
                guardar(m)
                nuevaPlaylist = false
                paraAgregar = null
            },
        )
    } else paraAgregar?.let { c ->
        DialogoElegirPlaylist(
            playlists = playlists,
            alCerrar = { paraAgregar = null },
            alElegir = { nombre ->
                val m = LinkedHashMap(playlists)
                val ids = m[nombre].orEmpty()
                if (c.id !in ids) m[nombre] = ids + c.id
                guardar(m)
                paraAgregar = null
            },
            alNueva = { nuevaPlaylist = true },
        )
    }
    borrarPlaylist?.let { nombre ->
        AlertDialog(
            onDismissRequest = { borrarPlaylist = null },
            title = { Text("Eliminar playlist", color = p.texto) },
            text = { Text("¿Eliminar «$nombre»? Las canciones no se borran, solo la lista.", color = p.texto) },
            confirmButton = {
                TextButton(onClick = {
                    guardar(LinkedHashMap(playlists).also { it.remove(nombre) })
                    borrarPlaylist = null
                    playlistAbierta = null
                }) { Text("Eliminar", color = p.mal) }
            },
            dismissButton = { TextButton(onClick = { borrarPlaylist = null }) { Text("Cancelar", color = p.tenue) } },
            containerColor = p.superficie,
        )
    }
    paraEliminar?.let { t ->
        AlertDialog(
            onDismissRequest = { paraEliminar = null },
            title = { Text("Eliminar del celular", color = p.texto) },
            text = {
                Text(
                    "«${t.third}» se borrará del celular para siempre, junto con su letra guardada y de tus playlists. " +
                        "No se puede deshacer.",
                    color = p.texto,
                )
            },
            confirmButton = {
                TextButton(onClick = { paraEliminar = null; eliminar(t) }) { Text("Eliminar", color = p.mal, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { paraEliminar = null }) { Text("Cancelar", color = p.tenue) } },
            containerColor = p.superficie,
        )
    }
}

@Composable
private fun AvisoPermiso(alPermitir: () -> Unit) {
    val p = LocalPaleta.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(p.superficie)
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Permite el acceso para ver también la música y los videos que ya tenías en el celular.",
            color = p.texto, fontSize = 13.sp, modifier = Modifier.weight(1f),
        )
        TextButton(onClick = alPermitir) { Text("Permitir", color = p.acento, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
private fun Cargando() {
    val p = LocalPaleta.current
    Text("Cargando…", color = p.tenue, fontSize = 14.sp, modifier = Modifier.padding(vertical = 24.dp))
}

@Composable
private fun Vacio(titulo: String, texto: String, alIrADescargar: () -> Unit) {
    val p = LocalPaleta.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 56.dp, start = 12.dp, end = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(84.dp).clip(CircleShape).background(p.superficie), contentAlignment = Alignment.Center) {
            Icon(Iconos.Nota, null, tint = p.acento, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(titulo, color = p.texto, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(texto, color = p.tenue, fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        BotonPildora("Ir a Descargar", Iconos.Descargar, true, onClick = alIrADescargar)
    }
}

// ------------------------------------------------------------------ música
@Composable
private fun ListaMusica(
    canciones: List<Cancion>,
    total: Int,
    busqueda: String,
    esAudios: Boolean,
    alBuscar: (String) -> Unit,
    alMover: (Cancion) -> Unit,
    playlists: Map<String, List<Long>>,
    todas: List<Cancion>,
    alAbrirPlaylist: (String) -> Unit,
    alNuevaPlaylist: () -> Unit,
    alAgregarAPlaylist: (Cancion) -> Unit,
    alEliminar: (Cancion) -> Unit,
) {
    val p = LocalPaleta.current
    val actual by Reproductor.actual.collectAsState()
    val porId = remember(todas) { todas.associateBy { it.id } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
        item {
            OutlinedTextField(
                value = busqueda, onValueChange = alBuscar, singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Buscar en tus $total " + if (esAudios) "audios" else "canciones", color = p.tenue) },
                leadingIcon = { Icon(Iconos.Buscar, null, tint = p.tenue) },
                trailingIcon = {
                    if (busqueda.isNotEmpty()) IconButton(onClick = { alBuscar("") }) { Icon(Iconos.Cerrar, "Borrar", tint = p.tenue) }
                },
                textStyle = TextStyle(fontSize = 15.sp, color = p.texto),
                shape = RoundedCornerShape(50),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = p.borde, unfocusedBorderColor = Color.Transparent,
                    focusedContainerColor = p.seg, unfocusedContainerColor = p.seg,
                    focusedTextColor = p.texto, unfocusedTextColor = p.texto, cursorColor = p.acento,
                ),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BotonPildora("Reproducir", Iconos.Reproducir, true, Modifier.weight(1f)) {
                    Reproductor.reproducir(canciones.map { Biblioteca.item(it) })
                }
                BotonPildora("Aleatorio", Iconos.Aleatorio, false, Modifier.weight(1f)) {
                    Reproductor.reproducir(canciones.map { Biblioteca.item(it) }, mezclar = true)
                }
            }
            if (busqueda.isBlank()) {
                Spacer(Modifier.height(20.dp))
                Text("Tus playlists", color = p.texto, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { TarjetaPlaylist("Nueva playlist", "", null, true, alNuevaPlaylist) }
                    items(playlists.keys.toList()) { nombre ->
                        val ids = playlists[nombre].orEmpty()
                        val n = ids.count { it in porId }
                        val portada = ids.firstNotNullOfOrNull { porId[it] }?.uri
                        TarjetaPlaylist(nombre, "$n " + when { esAudios && n == 1 -> "audio"; esAudios -> "audios"; n == 1 -> "canción"; else -> "canciones" }, portada, false) { alAbrirPlaylist(nombre) }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                if (busqueda.isNotBlank()) "${canciones.size} resultado" + (if (canciones.size == 1) "" else "s")
                else if (esAudios) "Otros audios" else "Canciones",
                color = p.texto, fontSize = 18.sp, fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
        }
        items(canciones, key = { it.id }) { c ->
            FilaCancion(
                c, sonando = actual?.mediaId == "a${c.id}",
                alTocar = { Reproductor.reproducir(canciones.map { Biblioteca.item(it) }, canciones.indexOf(c)) },
                menu = listOf(
                    "Agregar a una playlist" to { alAgregarAPlaylist(c) },
                    (if (esAudios) "Mover a Canciones" else "Mover a Audios") to { alMover(c) },
                    "Eliminar del celular" to { alEliminar(c) },
                ),
            )
        }
    }
}

@Composable
private fun TarjetaPlaylist(titulo: String, sub: String, portada: Uri?, nueva: Boolean, onClick: () -> Unit) {
    val p = LocalPaleta.current
    Column(
        Modifier
            .width(124.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        if (portada != null) {
            Portada(portada, false, Modifier.size(124.dp), 10.dp, 300)
        } else {
            Box(
                Modifier
                    .size(124.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (nueva) Brush.linearGradient(listOf(p.seg, p.seg))
                        else Brush.linearGradient(listOf(p.acento, p.acentoOscuro.copy(alpha = 0.6f)))
                    ),
                contentAlignment = Alignment.Center,
            ) { Icon(if (nueva) Iconos.Agregar else Iconos.Lista, null, tint = if (nueva) p.texto else Color.White, modifier = Modifier.size(40.dp)) }
        }
        Spacer(Modifier.height(8.dp))
        Text(titulo, color = p.texto, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (sub.isNotEmpty()) Text(sub, color = p.tenue, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun FilaCancion(c: Cancion, sonando: Boolean, alTocar: () -> Unit, menu: List<Pair<String, () -> Unit>>) {
    val p = LocalPaleta.current
    var abierto by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = alTocar)
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Portada(c.uri, false, Modifier.size(52.dp), 6.dp, 160)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(c.titulo, color = if (sonando) p.acento else p.texto, fontSize = 15.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (sonando) {
                    Icon(Iconos.Reproducir, null, tint = p.acento, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text("${c.artista} • ${tiempo(c.duracionMs)}", color = p.tenue, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            BotonIcono(Iconos.Mas, "Más opciones", p.tenue, 22.dp) { abierto = true }
            DropdownMenu(expanded = abierto, onDismissRequest = { abierto = false }, containerColor = p.superficie) {
                menu.forEach { (texto, accion) ->
                    DropdownMenuItem(
                        text = { Text(texto, color = if (texto.startsWith("Eliminar")) p.mal else p.texto) },
                        onClick = { abierto = false; accion() },
                    )
                }
            }
        }
    }
}

@Composable
private fun VistaPlaylist(
    nombre: String, canciones: List<Cancion>, esAudios: Boolean, alVolver: () -> Unit, alQuitar: (Cancion) -> Unit, alBorrar: () -> Unit,
) {
    val p = LocalPaleta.current
    val actual by Reproductor.actual.collectAsState()
    BackHandler(onBack = alVolver)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BotonIcono(Iconos.Atras, "Volver", p.texto) { alVolver() }
                Column(Modifier.weight(1f)) {
                    Text(nombre, color = p.texto, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${canciones.size} " + when { esAudios && canciones.size == 1 -> "audio"; esAudios -> "audios"; canciones.size == 1 -> "canción"; else -> "canciones" }, color = p.tenue, fontSize = 13.sp)
                }
                TextButton(onClick = alBorrar) { Text("Eliminar", color = p.mal) }
            }
            Spacer(Modifier.height(10.dp))
            if (canciones.isEmpty()) {
                Text(if (esAudios) "Esta playlist está vacía. Agrega audios con el botón ⋮ de cada audio." else "Esta playlist está vacía. Agrega canciones con el botón ⋮ de cada canción.",
                    color = p.tenue, fontSize = 14.sp, modifier = Modifier.padding(vertical = 16.dp))
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BotonPildora("Reproducir", Iconos.Reproducir, true, Modifier.weight(1f)) {
                        Reproductor.reproducir(canciones.map { Biblioteca.item(it) })
                    }
                    BotonPildora("Aleatorio", Iconos.Aleatorio, false, Modifier.weight(1f)) {
                        Reproductor.reproducir(canciones.map { Biblioteca.item(it) }, mezclar = true)
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        items(canciones, key = { it.id }) { c ->
            FilaCancion(c, sonando = actual?.mediaId == "a${c.id}",
                alTocar = { Reproductor.reproducir(canciones.map { Biblioteca.item(it) }, canciones.indexOf(c)) },
                menu = listOf("Quitar de esta playlist" to { alQuitar(c) }))
        }
    }
}

@Composable
private fun DialogoNombrePlaylist(existentes: Set<String>, alCerrar: () -> Unit, alCrear: (String) -> Unit) {
    val p = LocalPaleta.current
    var nombre by remember { mutableStateOf("") }
    val limpio = nombre.trim()
    val repetido = limpio in existentes
    AlertDialog(
        onDismissRequest = alCerrar,
        title = { Text("Nueva playlist", color = p.texto) },
        text = {
            Column {
                OutlinedTextField(
                    value = nombre, onValueChange = { nombre = it.take(60).replace("\n", " ") }, singleLine = true,
                    placeholder = { Text("Por ejemplo: Para el gym", color = p.tenue) },
                    textStyle = TextStyle(fontSize = 15.sp, color = p.texto), colors = coloresCampo(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (repetido) Text("Ya tienes una playlist con ese nombre.", color = p.mal, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = { alCrear(limpio) }, enabled = limpio.isNotEmpty() && !repetido) {
                Text("Crear", color = if (limpio.isNotEmpty() && !repetido) p.acento else p.tenue)
            }
        },
        dismissButton = { TextButton(onClick = alCerrar) { Text("Cancelar", color = p.tenue) } },
        containerColor = p.superficie,
    )
}

@Composable
private fun DialogoElegirPlaylist(
    playlists: Map<String, List<Long>>, alCerrar: () -> Unit, alElegir: (String) -> Unit, alNueva: () -> Unit,
) {
    val p = LocalPaleta.current
    AlertDialog(
        onDismissRequest = alCerrar,
        title = { Text("Agregar a una playlist", color = p.texto) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = alNueva).padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Iconos.Agregar, null, tint = p.acento)
                    Spacer(Modifier.width(12.dp))
                    Text("Nueva playlist", color = p.acento, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                playlists.keys.forEach { nombre ->
                    HorizontalDivider(color = p.borde)
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { alElegir(nombre) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Iconos.Lista, null, tint = p.tenue)
                        Spacer(Modifier.width(12.dp))
                        Text(nombre, color = p.texto, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = alCerrar) { Text("Cancelar", color = p.tenue) } },
        containerColor = p.superficie,
    )
}

// ------------------------------------------------------------------ videos
@Composable
private fun ListaVideos(videos: List<Video>, alAbrir: (Video) -> Unit, alEliminar: (Video) -> Unit) {
    val p = LocalPaleta.current
    val ctx = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        items(videos, key = { it.id }) { v ->
            val guardado = remember(v.id) { Biblioteca.posicionGuardada(ctx, "v${v.id}") }
            var abierto by remember { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.clip(RoundedCornerShape(12.dp)).clickable { alAbrir(v) }) {
                    Portada(v.uri, true, Modifier.fillMaxWidth().aspectRatio(16f / 9f), 12.dp, 640)
                    Text(
                        tiempo(v.duracionMs), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    if (guardado > 0 && v.duracionMs > 0) {
                        LinearProgressIndicator(
                            progress = { (guardado.toFloat() / v.duracionMs).coerceIn(0f, 1f) },
                            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp),
                            color = p.acento, trackColor = Color.White.copy(alpha = 0.3f), drawStopIndicator = {},
                        )
                    }
                }
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f).clickable { alAbrir(v) }) {
                        Text(v.titulo, color = p.texto, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (guardado > 0) Text("Continuar en ${tiempo(guardado)}", color = p.acento, fontSize = 12.sp)
                    }
                    Box {
                        BotonIcono(Iconos.Mas, "Más opciones", p.tenue, 22.dp) { abierto = true }
                        DropdownMenu(expanded = abierto, onDismissRequest = { abierto = false }, containerColor = p.superficie) {
                            DropdownMenuItem(text = { Text("Eliminar del celular", color = p.mal) }, onClick = { abierto = false; alEliminar(v) })
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ mini barra (abajo, mientras suena algo)
@Composable
fun MiniReproductor(alAbrir: () -> Unit) {
    val actual by Reproductor.actual.collectAsState()
    val sonando by Reproductor.sonando.collectAsState()
    val duracion by Reproductor.duracion.collectAsState()
    val item = actual ?: return
    val posicion by produceState(0L, item.mediaId, sonando) {
        while (true) {
            value = Reproductor.posicion()
            delay(500)
        }
    }
    val uri = Biblioteca.uriDe(item)
    val bmp = imagenDe(uri, false, 300)
    val fondo = oscurecer(paraTextoBlanco(colorDePortada(bmp, Color(0xFF2A2A30))), NEGRO, 0.45f)
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(fondo).clickable(onClick = alAbrir)) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Portada(uri, false, Modifier.size(42.dp), 6.dp, 160)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.mediaMetadata.title?.toString().orEmpty(), color = BLANCO, fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.mediaMetadata.artist?.toString().orEmpty(), color = BLANCO.copy(alpha = 0.7f), fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BotonIcono(if (sonando) Iconos.Pausa else Iconos.Reproducir, if (sonando) "Pausar" else "Reproducir", BLANCO, 30.dp) {
                    Reproductor.alternar()
                }
                BotonIcono(Iconos.Siguiente, "Siguiente", BLANCO, 26.dp) { Reproductor.siguiente() }
            }
            LinearProgressIndicator(
                progress = { if (duracion > 0) (posicion.toFloat() / duracion).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(2.dp).clip(RoundedCornerShape(1.dp)),
                color = BLANCO, trackColor = BLANCO.copy(alpha = 0.2f), drawStopIndicator = {},
            )
            Spacer(Modifier.height(2.dp))
        }
    }
}

// ------------------------------------------------------------------ reproductor completo (estilo Spotify)
@Composable
fun ReproductorCompleto(alCerrar: () -> Unit) {
    val ctx = LocalContext.current
    val actual by Reproductor.actual.collectAsState()
    val sonando by Reproductor.sonando.collectAsState()
    val duracion by Reproductor.duracion.collectAsState()
    val aleatorio by Reproductor.aleatorio.collectAsState()
    val repetir by Reproductor.repetir.collectAsState()
    val temporizador by Reproductor.temporizador.collectAsState()
    var arrastrando by remember { mutableStateOf<Float?>(null) }
    var verTemporizador by remember { mutableStateOf(false) }
    var paraPlaylist by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var letraCompleta by remember { mutableStateOf(false) }
    val item = actual
    val posicion by produceState(0L, item?.mediaId, sonando) {
        while (true) {
            value = Reproductor.posicion()
            delay(200)
        }
    }
    val uri = Biblioteca.uriDe(item)
    val bmp = imagenDe(uri, false, 900)
    val color = paraTextoBlanco(colorDePortada(bmp, Color(0xFF3A3A44)))
    val titulo = item?.mediaMetadata?.title?.toString().orEmpty()
    val artista = item?.mediaMetadata?.artist?.toString().orEmpty()
    val alcance = androidx.compose.runtime.rememberCoroutineScope()
    var letraBase by remember(uri) { mutableStateOf<Letra?>(null) }
    var letraCargada by remember(uri) { mutableStateOf(false) }
    // los «otros audios» (ASMR, efectos, clips) no son canciones: no llevan letra
    val idAudio = item?.mediaId?.takeIf { it.startsWith("a") }?.removePrefix("a")?.toLongOrNull()
    var esOtro by remember(idAudio) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(uri, idAudio) {
        val u = uri ?: return@LaunchedEffect
        val otro = idAudio != null && withContext(Dispatchers.IO) { Biblioteca.esOtroAudio(ctx, idAudio) }
        esOtro = otro
        if (otro) return@LaunchedEffect
        val dur = Reproductor.duracion.value
        letraBase = withContext(Dispatchers.IO) { Letras.obtener(ctx, u, titulo, artista, dur) }
        letraCargada = true
    }
    val prefs = remember { ctx.getSharedPreferences("reproductor", android.content.Context.MODE_PRIVATE) }
    var romaji by remember { mutableStateOf(prefs.getBoolean("romaji", true)) }
    val japonesa = letraBase?.let { Romaji.tieneJapones(it.texto) } == true
    // la letra en romaji se prepara aparte; mientras, se ve la original
    val letraMostrada by produceState(letraBase, letraBase, romaji) {
        value = letraBase
        val l = letraBase
        if (romaji && l != null && Romaji.tieneJapones(l.texto)) {
            value = try { withContext(Dispatchers.IO) { Romaji.convertir(l) } } catch (e: Throwable) { l }
        }
    }
    val letra = letraCargada to letraMostrada
    fun cambiarRomaji() {
        romaji = !romaji
        prefs.edit().putBoolean("romaji", romaji).apply()
    }
    fun ajustar(deltaMs: Long) {
        val l = letraBase ?: return
        val u = uri ?: return
        val nuevo = (l.ajusteMs + deltaMs).coerceIn(-30_000L, 30_000L)
        letraBase = l.copy(ajusteMs = nuevo)
        Letras.guardarAjuste(ctx, u, nuevo)
    }
    fun otraVersion() {
        val u = uri ?: return
        val dur = Reproductor.duracion.value
        letraCargada = false
        alcance.launch {
            letraBase = withContext(Dispatchers.IO) { Letras.otraVersion(ctx, u, titulo, artista, dur) }
            letraCargada = true
        }
    }

    // Ocupa toda la pantalla (también detrás de la barra de estado), con íconos claros arriba
    BackHandler(onBack = alCerrar)
    val vista = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) {
        val ventana = ctx.actividad()?.window
        val barras = ventana?.let { androidx.core.view.WindowCompat.getInsetsController(it, vista) }
        val antes = barras?.isAppearanceLightStatusBars
        barras?.isAppearanceLightStatusBars = false
        barras?.isAppearanceLightNavigationBars = false
        onDispose {
            if (antes != null) {
                barras.isAppearanceLightStatusBars = antes
                barras.isAppearanceLightNavigationBars = antes
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(oscurecer(color, NEGRO, 0.25f), oscurecer(color, NEGRO, 0.7f), NEGRO)))
        ) {
            val alto = maxHeight
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Column(
                    Modifier.height(alto).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BotonIcono(Iconos.Abajo, "Cerrar", BLANCO, 32.dp, alCerrar)
                        Text("REPRODUCIENDO", color = BLANCO.copy(alpha = 0.8f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.5.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                        Box {
                            BotonIcono(Iconos.Mas, "Más opciones", BLANCO, 26.dp) { menu = true }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = Color(0xFF26262B)) {
                                if (item?.mediaId?.startsWith("a") == true) {
                                    DropdownMenuItem(text = { Text("Agregar a una playlist", color = BLANCO) }, onClick = { menu = false; paraPlaylist = true })
                                }
                                DropdownMenuItem(text = { Text("Temporizador para dormir", color = BLANCO) }, onClick = { menu = false; verTemporizador = true })
                            }
                        }
                    }
                    if (item == null) {
                        Spacer(Modifier.weight(1f))
                        Text("No hay nada sonando.", color = BLANCO.copy(alpha = 0.7f))
                        Spacer(Modifier.weight(1f))
                        return@Column
                    }
                    Spacer(Modifier.weight(0.4f))
                    Box(
                        Modifier.fillMaxWidth().widthIn(max = 420.dp).aspectRatio(1f)
                            .shadow(24.dp, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(Color(0xFF26262B)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Icon(Iconos.Nota, null, tint = BLANCO.copy(alpha = 0.5f), modifier = Modifier.fillMaxSize(0.35f))
                    }
                    Spacer(Modifier.weight(0.5f))
                    Column(Modifier.fillMaxWidth()) {
                        Text(titulo, color = BLANCO, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(artista, color = BLANCO.copy(alpha = 0.7f), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(14.dp))
                    val dur = duracion.coerceAtLeast(1L)
                    BarraProgreso(
                        valor = arrastrando ?: (posicion.toFloat() / dur).coerceIn(0f, 1f),
                        alArrastrar = { arrastrando = it },
                        alSoltar = { arrastrando?.let { Reproductor.ir((it * dur).toLong()) }; arrastrando = null },
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(tiempo(arrastrando?.let { (it * dur).toLong() } ?: posicion), color = BLANCO.copy(alpha = 0.7f), fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        Text(tiempo(duracion), color = BLANCO.copy(alpha = 0.7f), fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        BotonIcono(Iconos.Aleatorio, if (aleatorio) "Aleatorio activado" else "Aleatorio",
                            if (aleatorio) LocalPaleta.current.acento else BLANCO.copy(alpha = 0.8f), 26.dp) { Reproductor.cambiarAleatorio() }
                        BotonIcono(Iconos.Anterior, "Anterior", BLANCO, 40.dp) { Reproductor.anterior() }
                        Box(
                            Modifier.size(70.dp).clip(CircleShape).background(BLANCO).clickable { Reproductor.alternar() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(if (sonando) Iconos.Pausa else Iconos.Reproducir, if (sonando) "Pausar" else "Reproducir",
                                tint = NEGRO, modifier = Modifier.size(38.dp))
                        }
                        BotonIcono(Iconos.Siguiente, "Siguiente", BLANCO, 40.dp) { Reproductor.siguiente() }
                        BotonIcono(
                            if (repetir == Player.REPEAT_MODE_ONE) Iconos.RepetirUna else Iconos.Repetir,
                            when (repetir) { Player.REPEAT_MODE_ONE -> "Repetir esta"; Player.REPEAT_MODE_ALL -> "Repetir todas"; else -> "Repetir" },
                            if (repetir == Player.REPEAT_MODE_OFF) BLANCO.copy(alpha = 0.8f) else LocalPaleta.current.acento, 26.dp,
                        ) { Reproductor.cambiarRepetir() }
                    }
                    Spacer(Modifier.height(6.dp))
                    temporizador?.let { t ->
                        val texto = if (t == -1L) "Se apagará al terminar esta canción"
                        else "Se apagará en ${((t - System.currentTimeMillis()) / 60_000L + 1).coerceAtLeast(1)} min"
                        Text(texto, color = BLANCO.copy(alpha = 0.75f), fontSize = 12.sp, modifier = Modifier.clickable { verTemporizador = true })
                    }
                    Spacer(Modifier.weight(0.3f))
                    if (esOtro == false) Text("Desliza hacia arriba para ver la letra", color = BLANCO.copy(alpha = 0.5f), fontSize = 11.sp)
                    Spacer(Modifier.height(8.dp))
                }
                // tarjeta de letra (como Spotify), debajo de los controles
                if (item != null && esOtro == false) {
                    TarjetaLetra(
                        cargada = letra.first, letra = letra.second, posicion = posicion,
                        fondo = oscurecer(color, NEGRO, 0.35f),
                        japonesa = japonesa, romaji = romaji, alRomaji = { cambiarRomaji() },
                        alExpandir = { letraCompleta = true },
                        modifier = Modifier.padding(horizontal = 16.dp).windowInsetsPadding(WindowInsets.safeDrawing),
                    )
                    Spacer(Modifier.height(24.dp))
                }
            }
        }

        if (letraCompleta && item != null && esOtro == false) {
            Dialog(onDismissRequest = { letraCompleta = false }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                Column(Modifier.fillMaxSize().background(oscurecer(color, NEGRO, 0.35f)).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BotonIcono(Iconos.Abajo, "Cerrar", BLANCO, 30.dp) { letraCompleta = false }
                        Column(Modifier.weight(1f)) {
                            Text(titulo, color = BLANCO, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(artista, color = BLANCO.copy(alpha = 0.7f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (!letra.first) Text("Buscando la letra…", color = BLANCO.copy(alpha = 0.7f), fontSize = 16.sp, modifier = Modifier.weight(1f))
                    else if (letra.second == null) Text("No encontramos otra letra para esta canción.", color = BLANCO.copy(alpha = 0.7f),
                        fontSize = 16.sp, modifier = Modifier.weight(1f))
                    else LineasLetra(letra.second, posicion, grande = true, modifier = Modifier.weight(1f))
                    ControlesLetra(
                        letra = letra.second, japonesa = japonesa, romaji = romaji,
                        alRomaji = { cambiarRomaji() }, alAjustar = { ajustar(it) }, alOtraVersion = { otraVersion() },
                    )
                }
            }
        }
        if (verTemporizador) DialogoTemporizador(temporizador != null) { verTemporizador = false }
        if (paraPlaylist && item != null) {
            val deAudios = esOtro == true
            var lista by remember { mutableStateOf(Biblioteca.playlists(ctx, deAudios)) }
            var nueva by remember { mutableStateOf(false) }
            val id = item.mediaId.removePrefix("a").toLongOrNull()
            fun agregar(nombre: String) {
                if (id != null) {
                    val m = LinkedHashMap(lista)
                    val ids = m[nombre].orEmpty()
                    if (id !in ids) m[nombre] = ids + id
                    Biblioteca.guardarPlaylists(ctx, m, deAudios)
                    lista = m
                }
                paraPlaylist = false
            }
            if (nueva) DialogoNombrePlaylist(lista.keys, alCerrar = { nueva = false }) { nombre -> agregar(nombre) }
            else DialogoElegirPlaylist(lista, alCerrar = { paraPlaylist = false }, alElegir = { agregar(it) }, alNueva = { nueva = true })
        }
    }
}

/** Barra de progreso delgada (como Spotify): se toca o se arrastra para adelantar. */
@Composable
private fun BarraProgreso(valor: Float, alArrastrar: (Float) -> Unit, alSoltar: () -> Unit) {
    var ancho by remember { mutableIntStateOf(1) }
    val arrastrar by androidx.compose.runtime.rememberUpdatedState(alArrastrar)
    val soltar by androidx.compose.runtime.rememberUpdatedState(alSoltar)
    var tocando by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxWidth()
            .height(30.dp)
            .onSizeChanged { ancho = it.width.coerceAtLeast(1) }
            .pointerInput(Unit) {
                detectTapGestures(onPress = { o ->
                    tocando = true
                    arrastrar((o.x / ancho).coerceIn(0f, 1f))
                    tryAwaitRelease()
                    tocando = false
                    soltar()
                })
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { tocando = true },
                    onDragEnd = { tocando = false; soltar() },
                    onDragCancel = { tocando = false; soltar() },
                ) { cambio, _ -> arrastrar((cambio.position.x / ancho).coerceIn(0f, 1f)) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val grosor = if (tocando) 6.dp else 4.dp
        Box(Modifier.fillMaxWidth().height(grosor).clip(RoundedCornerShape(3.dp)).background(BLANCO.copy(alpha = 0.25f)))
        Box(Modifier.fillMaxWidth(valor.coerceIn(0f, 1f)).height(grosor).clip(RoundedCornerShape(3.dp)).background(BLANCO))
        val lado = if (tocando) 16.dp else 12.dp
        Box(
            Modifier
                .offset { IntOffset((valor.coerceIn(0f, 1f) * ancho).toInt() - (lado / 2).roundToPx(), 0) }
                .size(lado)
                .clip(CircleShape)
                .background(BLANCO)
        )
    }
}

@Composable
private fun TarjetaLetra(
    cargada: Boolean, letra: Letra?, posicion: Long, fondo: Color,
    japonesa: Boolean, romaji: Boolean, alRomaji: () -> Unit,
    alExpandir: () -> Unit, modifier: Modifier,
) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(fondo).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Letra", color = BLANCO, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (japonesa) ChipLetra("Romaji", romaji, alRomaji)
            if (letra != null) TextButton(onClick = alExpandir) { Text("Ver completa", color = BLANCO, fontWeight = FontWeight.SemiBold) }
        }
        Spacer(Modifier.height(6.dp))
        when {
            !cargada -> Text("Buscando la letra…", color = BLANCO.copy(alpha = 0.7f), fontSize = 16.sp)
            letra == null -> Text(
                "No encontramos la letra de esta canción. Con internet se busca sola; si es muy nueva o poco conocida, puede que no exista.",
                color = BLANCO.copy(alpha = 0.7f), fontSize = 15.sp,
            )
            else -> LineasLetra(letra, posicion, grande = false, modifier = Modifier.height(320.dp))
        }
    }
}

@Composable
private fun ChipLetra(texto: String, activo: Boolean, onClick: () -> Unit) {
    Text(
        texto, color = if (activo) NEGRO else BLANCO, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (activo) BLANCO else BLANCO.copy(alpha = 0.15f))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** Abajo de la letra completa: romaji, ajustar el tiempo y probar otra versión. */
@Composable
private fun ControlesLetra(
    letra: Letra?, japonesa: Boolean, romaji: Boolean,
    alRomaji: () -> Unit, alAjustar: (Long) -> Unit, alOtraVersion: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (letra != null && letra.lineas.isNotEmpty()) {
            Text("¿La letra no va a tiempo? Si se adelanta toca «+», si se atrasa toca «−».",
                color = BLANCO.copy(alpha = 0.75f), fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChipLetra("− 0.5 s", false) { alAjustar(-500) }
                Spacer(Modifier.width(8.dp))
                val s = letra.ajusteMs / 1000.0
                Text(if (letra.ajusteMs == 0L) "a tiempo" else (if (s > 0) "+" else "") + "%.1f s".format(s),
                    color = BLANCO, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    modifier = Modifier.width(80.dp))
                Spacer(Modifier.width(8.dp))
                ChipLetra("+ 0.5 s", false) { alAjustar(500) }
                if (letra.ajusteMs != 0L) {
                    Spacer(Modifier.width(8.dp))
                    ChipLetra("Reiniciar", false) { alAjustar(-letra.ajusteMs) }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChipLetra("Probar otra versión", false, alOtraVersion)
            if (japonesa) {
                Spacer(Modifier.width(8.dp))
                ChipLetra("Romaji", romaji, alRomaji)
            }
        }
    }
}

/** Letra con la línea que suena resaltada (si tiene tiempos); tocar una línea salta a ese momento. */
@Composable
private fun LineasLetra(letra: Letra?, posicion: Long, grande: Boolean, modifier: Modifier) {
    if (letra == null) return
    val tam = if (grande) 24.sp else 19.sp
    if (letra.lineas.isEmpty()) {
        Text(letra.texto, color = BLANCO, fontSize = tam, fontWeight = FontWeight.Bold, lineHeight = tam * 1.35f,
            modifier = modifier.verticalScroll(rememberScrollState()))
        return
    }
    val actual = letra.lineas.indexOfLast { it.ms + letra.ajusteMs <= posicion + 300 }
    val estado = rememberLazyListState()
    LaunchedEffect(actual) { if (actual >= 0) estado.animateScrollToItem((actual - 2).coerceAtLeast(0)) }
    LazyColumn(modifier.fillMaxWidth(), state = estado, verticalArrangement = Arrangement.spacedBy(if (grande) 14.dp else 10.dp)) {
        itemsIndexed(letra.lineas) { i, l ->
            Text(
                l.texto.ifBlank { "♪" },
                color = when {
                    i == actual -> BLANCO
                    i < actual -> BLANCO.copy(alpha = 0.55f)
                    else -> Color.Black.copy(alpha = 0.55f)
                },
                fontSize = tam, fontWeight = FontWeight.Bold, lineHeight = tam * 1.3f,
                modifier = Modifier.fillMaxWidth().clickable { Reproductor.ir((l.ms + letra.ajusteMs).coerceAtLeast(0)) },
            )
        }
        item { Spacer(Modifier.height(if (grande) 200.dp else 120.dp)) }
    }
}

@Composable
private fun DialogoTemporizador(activo: Boolean, alCerrar: () -> Unit) {
    val p = LocalPaleta.current
    val opciones = listOf(15, 30, 45, 60, 90)
    AlertDialog(
        onDismissRequest = alCerrar,
        title = { Text("Apagar la música…", color = p.texto) },
        text = {
            Column {
                opciones.forEach { min ->
                    Text("En $min minutos", color = p.texto, fontSize = 16.sp,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .clickable { Reproductor.ponerTemporizador(min); alCerrar() }.padding(vertical = 12.dp))
                }
                Text("Al terminar esta canción", color = p.texto, fontSize = 16.sp,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .clickable { Reproductor.ponerTemporizador(-1); alCerrar() }.padding(vertical = 12.dp))
                if (activo) {
                    HorizontalDivider(color = p.borde)
                    Text("Quitar temporizador", color = p.mal, fontSize = 16.sp,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .clickable { Reproductor.ponerTemporizador(0); alCerrar() }.padding(vertical = 12.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = alCerrar) { Text("Cancelar", color = p.tenue) } },
        containerColor = p.superficie,
    )
}
