package com.descargador.mp3mp4

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow

/** Lo que la pantalla necesita del reproductor: qué suena, controles y temporizador para dormir. */
object Reproductor {
    val actual = MutableStateFlow<MediaItem?>(null)
    val sonando = MutableStateFlow(false)
    val aleatorio = MutableStateFlow(false)
    val repetir = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val duracion = MutableStateFlow(0L)
    /** Hora (ms) en que se apaga, -1 = al terminar la canción, null = sin temporizador. */
    val temporizador = MutableStateFlow<Long?>(null)
    /** Video abierto en pantalla (su mediaId) o null. */
    val videoAbierto = MutableStateFlow<String?>(null)

    @Volatile
    var jugador: ExoPlayer? = null  // lo pone el servicio (mismo proceso)
    var control: MediaController? = null
        private set
    private var futuro: ListenableFuture<MediaController>? = null
    private val pendientes = mutableListOf<(MediaController) -> Unit>()
    private val principal = Handler(Looper.getMainLooper())

    private val oyente = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refrescar(player)
    }

    private fun refrescar(p: Player) {
        actual.value = p.currentMediaItem
        sonando.value = p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)
        aleatorio.value = p.shuffleModeEnabled
        repetir.value = p.repeatMode
        duracion.value = p.duration.takeIf { it > 0 } ?: 0L
    }

    fun conectar(ctx: Context) {
        if (futuro != null) return
        val token = SessionToken(ctx, ComponentName(ctx, ReproductorServicio::class.java))
        val f = MediaController.Builder(ctx, token).buildAsync()
        futuro = f
        f.addListener({
            val c = try { f.get() } catch (e: Exception) { null }
            if (c == null || futuro !== f) return@addListener
            control = c
            c.addListener(oyente)
            refrescar(c)
            pendientes.toList().forEach { it(c) }
            pendientes.clear()
        }, ContextCompat.getMainExecutor(ctx))
    }

    fun desconectar() {
        control?.removeListener(oyente)
        futuro?.let { MediaController.releaseFuture(it) }
        futuro = null
        control = null
    }

    private fun con(accion: (MediaController) -> Unit) {
        val c = control
        if (c != null) accion(c) else pendientes += accion
    }

    // ------------------------------------------------------------ acciones
    fun reproducir(items: List<MediaItem>, inicio: Int = 0, mezclar: Boolean = false, desde: Long = 0L) {
        if (items.isEmpty()) return
        con { c ->
            c.shuffleModeEnabled = mezclar
            val primero = if (mezclar && inicio == 0) items.indices.random() else inicio.coerceIn(items.indices)
            c.setMediaItems(items, primero, desde)
            c.prepare()
            c.play()
        }
    }

    fun alternar() = con { c ->
        if (c.isPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
            c.prepare()
            c.play()
        }
    }

    fun pausar() = con { it.pause() }
    fun siguiente() = con { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }
    fun anterior() = con { it.seekToPrevious() }  // si ya avanzó unos segundos, vuelve al inicio de la canción
    fun ir(ms: Long) = con { it.seekTo(ms) }
    fun cambiarAleatorio() = con { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun cambiarRepetir() = con {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun posicion(): Long = control?.currentPosition ?: 0L

    /** Quita de la cola lo que está sonando (por ejemplo, porque se borró del celular). */
    fun quitarActual() = con { c ->
        if (c.mediaItemCount <= 1) {
            c.stop()
            c.clearMediaItems()
        } else c.removeMediaItem(c.currentMediaItemIndex)
    }

    fun detener() = con {
        it.stop()
        it.clearMediaItems()
    }

    // ------------------------------------------------------------ temporizador para dormir
    private val apagar = Runnable {
        jugador?.pause()
        temporizador.value = null
    }
    private val alTerminar = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val porSiSola = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            if (temporizador.value == -1L && porSiSola) apagar.run()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (temporizador.value == -1L && playbackState == Player.STATE_ENDED) temporizador.value = null
        }
    }

    /** minutos > 0: apagar en ese tiempo; -1: al terminar la canción actual; 0: quitar. */
    fun ponerTemporizador(minutos: Int) {
        principal.removeCallbacks(apagar)
        jugador?.removeListener(alTerminar)
        when {
            minutos > 0 -> {
                temporizador.value = System.currentTimeMillis() + minutos * 60_000L
                principal.postDelayed(apagar, minutos * 60_000L)
            }
            minutos == -1 -> {
                temporizador.value = -1L
                jugador?.addListener(alTerminar)
            }
            else -> temporizador.value = null
        }
    }
}
