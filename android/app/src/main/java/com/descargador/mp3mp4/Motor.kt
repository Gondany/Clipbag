package com.descargador.mp3mp4

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.IOException

/** El motor de descargas: la misma lógica que la versión de PC, usando yt-dlp dentro del celular. */
object Motor {
    const val PROCESO = "descarga"
    const val PROCESO_VISTA = "vista"

    /** Para consultas que solo leen datos (título, duración): no hace falta resolver el JavaScript de YouTube. */
    const val SIN_JS = "youtube:player_skip=js"

    @Volatile
    var cancelado = false

    @Volatile
    var cacheDirGlobal: String? = null

    interface Avisos {
        fun estado(texto: String, progreso: Float?)
        /** origen: (archivo del registro de «ya bajados», línea que le corresponde) para poder borrarla. */
        fun terminado(archivo: File, origen: Pair<String, String>? = null)
        fun omitido(que: String)
        fun error(texto: String)
        /** En qué va cada canción o video (para las tarjetas de la pantalla). */
        fun pieza(titulo: String, fase: Fase, progreso: Float? = null) {}
    }

    // ---------------------------------------------------------------- inicio
    fun iniciar(ctx: Context) {
        try {
            cacheDirGlobal = cacheDir(ctx)
            YoutubeDL.init(ctx)
            FFmpeg.init(ctx)
            Estado.versionMotor.value = version()
            Estado.motorListo.value = true
            Estado.texto.value = "Listo. Pega tus links y pulsa Descargar."
            actualizarAlAbrir(ctx)
        } catch (e: Throwable) {
            Estado.errorMotor.value = e.message ?: e.toString()
            Estado.texto.value = "No se pudo preparar el motor de descargas."
        }
    }

    fun version(): String = try {
        val r = YoutubeDLRequest(emptyList<String>()).addOption("--version")
        YoutubeDL.execute(r, null, false, null).out.trim()
    } catch (e: Exception) {
        ""
    }

    @Volatile
    private var ultimaRevision = 0L

    /**
     * Cada vez que se abre la app busca una versión nueva de yt-dlp y la instala (tarda unos
     * segundos; mientras, no se puede descargar). Así sigue funcionando aunque YouTube u otro
     * sitio cambie algo. Sin internet no hace nada. Si la app ya estaba abierta, revisa cada 6 h.
     */
    @Synchronized
    fun actualizarAlAbrir(ctx: Context) {
        if (!Estado.motorListo.value || Estado.ocupado.value || Estado.actualizando.value) return
        if (System.currentTimeMillis() - ultimaRevision < 6 * 3_600_000L) return
        if (!hayInternet(ctx)) return
        ultimaRevision = System.currentTimeMillis()
        Estado.actualizando.value = true
        Estado.texto.value = "Buscando actualización del descargador…"
        try {
            val antes = Estado.versionMotor.value
            try {
                actualizar(ctx)
            } catch (e: Exception) {
                // justo al abrir la red a veces aún no responde: un segundo intento
                android.util.Log.w("Descargador", "actualización automática, 1er intento", e)
                Thread.sleep(5000)
                actualizar(ctx)
            }
            val ahora = Estado.versionMotor.value
            if (ahora != antes) Estado.log("✓ El descargador se actualizó solo (versión $ahora).", TipoLinea.OK)
            else Estado.log("✓ El descargador está al día.")
        } catch (e: Exception) {
            android.util.Log.w("Descargador", "actualización automática falló", e)
            Estado.log("• No se pudo buscar actualizaciones del descargador (revisa tu internet).")
        } finally {
            Estado.texto.value = "Listo. Pega tus links y pulsa Descargar."
            Estado.actualizando.value = false
        }
    }

    private fun hayInternet(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        val red = cm.getNetworkCapabilities(cm.activeNetwork)
        red != null && red.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (e: Exception) {
        true  // si no se puede saber, se intenta
    }

    /** Actualiza yt-dlp. Si la versión nueva no arranca en este celular, deja la anterior. */
    fun actualizar(ctx: Context): String {
        val resultado = YoutubeDL.updateYoutubeDL(ctx, YoutubeDL.UpdateChannel.STABLE)
        val v = version()
        if (v.isBlank()) {
            val dir = File(File(ctx.noBackupFilesDir, YoutubeDL.baseName), YoutubeDL.ytdlpDirName)
            dir.deleteRecursively()
            YoutubeDL.init_ytdlp(ctx, dir)
            ctx.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE).edit()
                .remove("dlpVersion").remove("dlpVersionName").apply()
            Estado.versionMotor.value = version()
            throw IOException("La versión nueva no funciona en este celular, así que dejé la que ya tenías.")
        }
        Estado.versionMotor.value = v
        return if (resultado == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE)
            "Ya tenías la versión más nueva ($v)."
        else "Descargador actualizado a la versión $v."
    }

    fun cancelar() {
        cancelado = true
        YoutubeDL.destroyProcessById(PROCESO)
        cerrarHuerfanos()
    }

    /**
     * Al cancelar, yt-dlp se cierra pero sus procesos hijos (QuickJS, ffmpeg) siguen vivos un rato,
     * gastando batería y frenando lo siguiente que se baje. Cierra los que se quedaron sin su yt-dlp.
     */
    fun cerrarHuerfanos() {
        Thread {
            try {
                Thread.sleep(500)
                val yo = android.os.Process.myPid()
                val procesos = File("/proc").listFiles()?.mapNotNull { d ->
                    val pid = d.name.toIntOrNull() ?: return@mapNotNull null
                    if (pid == yo) return@mapNotNull null
                    val cmd = runCatching { File(d, "cmdline").readText().replace('\u0000', ' ') }.getOrNull()
                        ?: return@mapNotNull null
                    val padre = runCatching {
                        File(d, "stat").readText().substringAfterLast(')').trim().split(' ')[1].toInt()
                    }.getOrDefault(-1)
                    Triple(pid, padre, cmd)
                } ?: return@Thread
                val pythons = procesos.filter { "libpython" in it.third }.map { it.first }.toSet()
                for ((pid, padre, cmd) in procesos) {
                    val hijo = "libqjs.so" in cmd || "libffmpeg.so" in cmd || "libffprobe.so" in cmd
                    if (hijo && padre != yo && padre !in pythons) android.os.Process.killProcess(pid)
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    // ---------------------------------------------------------- opciones
    fun selectorVideo(fmt: String, calidad: String?): String {
        val tope = if (calidad == null || calidad == "max") "" else "[height<=${calidad.toInt()}]"
        val reglas = mutableListOf<String>()
        if (fmt == "video_mp4") {   // H.264 + AAC; si no hay, lo mejor dentro del límite
            // YouTube llama al H.264 «avc1» y al AAC «mp4a»; TikTok y otros, «h264» y «aac»
            val h264 = "[vcodec~='^(avc|h264)']"
            val aac = "[acodec~='^(mp4a|aac)']"
            reglas += listOf("bv*$h264$tope+ba$aac", "b$h264$tope", "bv*$h264$tope+ba", "bv*$tope+ba", "b$tope")
        } else {                    // la mejor imagen y el mejor audio dentro del límite
            reglas += listOf("bv*$tope+ba", "b$tope")
        }
        if (tope.isNotEmpty()) reglas += listOf("wv*+ba", "w")
        return reglas.joinToString("/")
    }

    fun formato(r: YoutubeDLRequest, fmt: String, calidad: String?) {
        when (fmt) {
            // --remux-video: si el sitio da un solo archivo, también queda en el formato elegido
            "video" -> r.addOption("-f", selectorVideo(fmt, calidad)).addOption("--merge-output-format", "mkv")
                .addOption("--remux-video", "mkv").addOption("--embed-chapters").addOption("-N", "4")
            "video_mp4" -> r.addOption("-f", selectorVideo(fmt, calidad)).addOption("--merge-output-format", "mp4")
                .addOption("--remux-video", "mp4").addOption("--embed-chapters").addOption("-N", "4")
            "mp3" -> r.addOption("-f", "bestaudio/best").addOption("-x")
                .addOption("--audio-format", "mp3").addOption("--audio-quality", "320K")
            else -> r.addOption("-f", "bestaudio/best").addOption("-x").addOption("--audio-format", "best")
        }
    }

    fun cacheDir(ctx: Context) = File(ctx.filesDir, "cache-ytdlp").absolutePath

    private fun comunes(ctx: Context, r: YoutubeDLRequest) {
        r.addOption("--newline")
        r.addOption("--no-mtime")
        r.addOption("--embed-metadata")
        r.addOption("--embed-thumbnail")
        r.addOption("--convert-thumbnails", "jpg")
        r.addOption("--ignore-errors")
        r.addOption("--retries", "10")
        r.addOption("--fragment-retries", "10")
        r.addOption("--cache-dir", cacheDir(ctx))
    }

    fun archivo(ctx: Context, seccion: Seccion) =
        File(ctx.filesDir, if (seccion == Seccion.VIDEOS) "descargados_videos.txt" else "descargados_musica.txt")

    /** Lista de «ya bajados» según lo que se baja (el audio de videos va aparte de la música). */
    fun archivo(ctx: Context, op: Opciones) =
        if (op.soloAudio) File(ctx.filesDir, "descargados_audios.txt") else archivo(ctx, op.seccion)

    fun archivoSpotify(ctx: Context) = File(ctx.filesDir, "descargados_spotify.txt")

    private fun carpetaTrabajo(ctx: Context): File =
        File(ctx.cacheDir, "trabajo").apply { deleteRecursively(); mkdirs() }

    /** Mensajes de error útiles a partir de lo que escribió yt-dlp. */
    fun errores(texto: String?): List<String> {
        val lineas = (texto ?: "").lines().map { it.trim() }
            .filter { it.startsWith("ERROR:") }
            .map { amigable(it) }
            .distinct()
        if (lineas.isNotEmpty()) return lineas
        val ultima = (texto ?: "").lines().lastOrNull { it.isNotBlank() }?.trim()
        return listOf(amigable(ultima ?: "Error desconocido"))
    }

    /** (texto que pone yt-dlp, explicación en español): lo mismo que en la versión de PC. */
    val ERRORES_CONOCIDOS = listOf(
        "confirm you're not a bot" to "YouTube pidió comprobar que no eres un robot. Espera unos minutos y vuelve a intentar.",
        "confirm you’re not a bot" to "YouTube pidió comprobar que no eres un robot. Espera unos minutos y vuelve a intentar.",
        "confirm your age" to "tiene restricción de edad y YouTube no deja bajarlo sin iniciar sesión.",
        "private video" to "es un video privado.",
        "members-only" to "es solo para miembros del canal.",
        "join this channel" to "es solo para miembros del canal.",
        "not available in your country" to "no está disponible en tu país.",
        "geo restrict" to "no está disponible en tu país.",
        "live event will begin" to "es un directo o estreno que todavía no empieza.",
        "premieres in" to "es un estreno que todavía no empieza.",
        "video unavailable" to "este video no está disponible (lo borraron o es privado).",
        "this video is unavailable" to "este video no está disponible (lo borraron o es privado).",
        "this video is not available" to "este video no está disponible (lo borraron o es privado).",
        "has been removed" to "este video ya no existe.",
        "unsupported url" to "este link no es de un sitio compatible o no lleva a un video.",
        "http error 404" to "esa página no existe (error 404). Revisa que el link esté completo.",
        "http error 403" to "el sitio no dejó bajarlo (error 403). Ve a Ajustes → «Buscar actualización ahora» y vuelve a intentar.",
        "only works when logged-in" to "este sitio pide iniciar sesión para bajar este video.",
        "authentication is required" to "este sitio pide iniciar sesión para bajar este video.",
        "login required" to "este sitio pide iniciar sesión para bajar este video.",
        "empty media response" to "este sitio pide iniciar sesión para bajar este video.",
        "ip address is blocked" to "el sitio bloqueó este video para tu país o región.",
        "no video could be found" to "esa publicación no tiene video.",
        "does not exist" to "ese video no existe. Revisa el link.",
        "unable to resolve host" to "no hay conexión a internet.",
        "failed to resolve" to "no hay conexión a internet.",
        "getaddrinfo failed" to "no hay conexión a internet.",
        "timed out" to "la página tardó demasiado en responder. Revisa tu internet.",
        "drm protected" to "este video tiene protección anticopia (DRM) y no se puede bajar.",
        "requested format is not available" to "no encontré un formato que se pueda bajar. Ve a Ajustes → «Buscar actualización ahora» y vuelve a intentar.",
        "no video formats found" to "no encontré un formato que se pueda bajar. Ve a Ajustes → «Buscar actualización ahora» y vuelve a intentar.",
    )

    /** Convierte un error de yt-dlp en una frase clara. Si no se conoce, lo deja tal cual. */
    fun amigable(mensaje: String): String {
        val msg = mensaje.removePrefix("ERROR:").trim()
        val bajo = msg.lowercase()
        val explicacion = ERRORES_CONOCIDOS.firstOrNull { bajo.contains(it.first) }?.second ?: return msg
        val quien = Regex("^\\[[^\\]]+\\] ([^:]+):").find(msg)?.groupValues?.get(1)
        return if (quien != null) "$quien: $explicacion" else explicacion.replaceFirstChar { it.uppercase() }
    }

    /** True si el error ya viene explicado (no hace falta sugerir actualizar). */
    fun explicado(texto: String) =
        ERRORES_CONOCIDOS.any { texto.contains(it.second, ignoreCase = true) } ||
            texto.contains("No encontré en YouTube") || texto.contains("Spotify")

    private fun tituloDe(linea: String): String {
        val nombre = File(linea.substringAfter("Destination: ").trim()).name
        return nombre.substringBeforeLast('.').replace(Regex("\\.f[0-9a-z-]+$"), "")
    }

    /**
     * Opciones de yt-dlp que cambian el título (y con él el nombre del archivo) de los videos
     * renombrados en la vista previa. Funciona por id, también dentro de listas: junta
     * «id|título», cambia solo los ids elegidos (con una marca) y vuelve a separar.
     */
    fun opcionesRenombrar(nombres: Map<String, String>): List<String> {
        val ids = nombres.filterKeys { it.startsWith("id:") }.mapKeys { it.key.removePrefix("id:") }
        if (ids.isEmpty()) return emptyList()
        val args = mutableListOf("--parse-metadata", "%(id)s|%(title)s:%(renombre)s")
        for ((id, nombre) in ids) {
            val idSeguro = id.replace(Regex("[^A-Za-z0-9_-]")) { "\\" + it.value }
            args += listOf("--replace-in-metadata", "renombre", "^$idSeguro\\|.*$",
                (id + "|" + MARCA + nombre).replace("\\", "\\\\"))
        }
        args += listOf("--parse-metadata", "renombre:^[^|]*\\|$MARCA(?P<title>.+)$")
        // en YouTube Music el título que se guarda dentro del archivo sale de «track»
        args += listOf("--parse-metadata", "renombre:^[^|]*\\|$MARCA(?P<track>.+)$")
        return args
    }

    private const val MARCA = "~renombrar~"

    // ------------------------------------------------- YouTube y otros sitios
    fun descargarEnlace(ctx: Context, url: String, op: Opciones, prefijo: String, avisos: Avisos,
                        nombres: Map<String, String> = emptyMap()) {
        val trabajo = carpetaTrabajo(ctx)
        val lista = File(trabajo, "terminados.txt")
        val r = YoutubeDLRequest(url)
        formato(r, op.formato, op.calidad)
        comunes(ctx, r)
        r.addOption("-P", trabajo.absolutePath)
        r.addOption("-o", "%(title).150B.%(ext)s")
        r.addOption(if (op.listaCompleta) "--yes-playlist" else "--no-playlist")
        if (op.saltar) r.addOption("--download-archive", archivo(ctx, op).absolutePath)
        // «Youtube ||| abc123 ||| /ruta/archivo.mp3»: con eso se sabe qué línea de «ya bajados» es de cada archivo
        r.addCommands(listOf("--print-to-file", "after_move:%(extractor_key)s ||| %(id)s ||| %(filepath)s", lista.absolutePath))
        r.addCommands(opcionesRenombrar(nombres))

        var titulo = ""
        var posicion = ""
        var procesados = 0
        fun revisar() {
            if (!lista.exists()) return
            val lineas = lista.readLines().filter { it.isNotBlank() }
            while (procesados < lineas.size) {
                val partes = lineas[procesados].trim().split(" ||| ", limit = 3)
                procesados++
                val f = File(partes.last())
                val origen = if (partes.size == 3) archivo(ctx, op).name to "${partes[0].lowercase()} ${partes[1]}" else null
                if (f.exists()) avisos.terminado(f, origen)
            }
        }
        val trabajoTexto = if (op.formato == "mp3") "Convirtiendo a MP3 320" else "Guardando el audio"
        try {
            YoutubeDL.execute(r, PROCESO, false) { pct, _, linea ->
                when {
                    linea.startsWith("[download] Downloading item ") ->
                        posicion = " · " + linea.substringAfter("Downloading item ").replace(" of ", " de ").trim()
                    linea.startsWith("[download] Destination: ") -> {
                        titulo = tituloDe(linea)
                        avisos.pieza(titulo, Fase.BAJANDO, 0f)
                    }
                    linea.contains("has already been recorded in the archive") ->
                        avisos.omitido(linea.removePrefix("[download]").substringBefore(" has already").trim().trimEnd(':'))
                    linea.startsWith("[ExtractAudio]") -> {
                        avisos.estado("$prefijo$posicion · $trabajoTexto: $titulo", 1f)
                        avisos.pieza(titulo, Fase.CONVIRTIENDO)
                    }
                    linea.startsWith("[Merger]") -> {
                        avisos.estado("$prefijo$posicion · Uniendo video y audio: $titulo", 1f)
                        avisos.pieza(titulo, Fase.UNIENDO)
                    }
                    linea.startsWith("[download]") && linea.contains("%") && pct >= 0 -> {
                        avisos.estado("$prefijo$posicion · Bajando: $titulo  ${pct.toInt()} %", pct / 100f)
                        if (titulo.isNotEmpty()) avisos.pieza(titulo, Fase.BAJANDO, pct / 100f)
                    }
                    titulo.isEmpty() && linea.startsWith("[") -> avisos.estado("$prefijo$posicion · Buscando…", null)
                }
                revisar()
            }
        } catch (e: YoutubeDL.CanceledException) {
            revisar()
            throw e
        } catch (e: YoutubeDLException) {
            errores(e.message).forEach { avisos.error(it) }
        }
        revisar()
        trabajo.deleteRecursively()
    }

    // ------------------------------------------------------------ Spotify
    private fun literal(texto: String) = texto.replace("%", "%%")
    private fun reemplazo(texto: String) = texto.replace("\\", "\\\\")
    private fun nombreArchivo(texto: String) =
        texto.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(150).ifBlank { "cancion" }

    fun descargarSpotify(ctx: Context, url: String, op: Opciones, prefijo: String, avisos: Avisos,
                         nombres: Map<String, String> = emptyMap()) {
        avisos.estado("$prefijo · Leyendo Spotify…", null)
        val coleccion = try {
            Spotify.leer(url)
        } catch (e: Exception) {
            avisos.error(e.message ?: "No se pudo leer este link de Spotify.")
            return
        }
        val total = coleccion.canciones.size
        if (total > 1) Estado.log("Spotify: $total canciones en «${coleccion.nombre}»")
        val hechos = if (op.saltar) leerArchivo(archivoSpotify(ctx)) else emptySet()
        val fmt = if (op.formato == "original") "original" else "mp3"
        val trabajoTexto = if (fmt == "mp3") "Convirtiendo a MP3 320" else "Guardando el audio"

        for ((i, c) in coleccion.canciones.withIndex()) {
            if (cancelado) return
            val donde = if (total > 1) "$prefijo · ${i + 1} de $total" else prefijo
            if (c.id in hechos) {
                avisos.omitido(c.nombre)
                continue
            }
            avisos.estado("$donde · Buscando en YouTube Music: ${c.nombre}", null)
            avisos.pieza(c.nombre, Fase.BUSCANDO)
            val enlace = try {
                Spotify.buscarEnYoutube(c)
            } catch (e: YoutubeDL.CanceledException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (cancelado) return
            if (enlace == null) {
                avisos.error("No encontré en YouTube: ${c.nombre}")
                continue
            }

            val trabajo = carpetaTrabajo(ctx)
            val lista = File(trabajo, "terminados.txt")
            val r = YoutubeDLRequest(enlace)
            formato(r, fmt, null)
            comunes(ctx, r)
            r.addOption("--no-playlist")
            r.addOption("-P", trabajo.absolutePath)
            // nombre elegido en la vista previa (opcional): cambia el archivo y el título
            val nuevo = nombres["sp:${c.id}"]
            val titulo = when {
                nuevo == null -> c.titulo
                c.artista.isNotBlank() && nuevo.startsWith(c.artista + " - ") -> nuevo.removePrefix(c.artista + " - ")
                else -> nuevo
            }
            r.addOption("-o", literal(nombreArchivo(nuevo ?: c.nombre)) + ".%(ext)s")
            r.addOption("--parse-metadata", "uploader:%(artist)s")   // que exista el campo artista
            r.addCommands(
                listOf(
                    // «track» manda sobre «title» al guardar el título dentro del archivo
                    "--replace-in-metadata", "title,track", "^[\\s\\S]*$", reemplazo(titulo),
                    "--replace-in-metadata", "artist", "^[\\s\\S]*$", reemplazo(c.artista),
                    "--print-to-file", "after_move:%(filepath)s", lista.absolutePath,
                )
            )
            try {
                YoutubeDL.execute(r, PROCESO, false) { pct, _, linea ->
                    if (linea.startsWith("[download]") && linea.contains("%") && pct >= 0) {
                        avisos.estado("$donde · Bajando: ${c.nombre}  ${pct.toInt()} %", pct / 100f)
                        avisos.pieza(c.nombre, Fase.BAJANDO, pct / 100f)
                    } else if (linea.startsWith("[ExtractAudio]")) {
                        avisos.estado("$donde · $trabajoTexto: ${c.nombre}", 1f)
                        avisos.pieza(c.nombre, Fase.CONVIRTIENDO)
                    }
                }
            } catch (e: YoutubeDL.CanceledException) {
                throw e
            } catch (e: YoutubeDLException) {
                errores(e.message).forEach { avisos.error("${c.nombre}: $it") }
            }
            var guardada = false
            if (lista.exists()) {
                lista.readLines().filter { it.isNotBlank() }.forEach {
                    val f = File(it.trim())
                    if (f.exists()) {
                        avisos.terminado(f, archivoSpotify(ctx).name to c.id)
                        guardada = true
                    }
                }
            }
            if (guardada) archivoSpotify(ctx).appendText(c.id + "\n")
            trabajo.deleteRecursively()
        }
    }
}
