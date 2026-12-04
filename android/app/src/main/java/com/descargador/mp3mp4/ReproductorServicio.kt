package com.descargador.mp3mp4

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Reproduce música y videos aunque la app esté cerrada o la pantalla apagada.
 * Android muestra solo los controles en la notificación, la pantalla de bloqueo y
 * los audífonos/Bluetooth, porque es una «MediaSession».
 */
class ReproductorServicio : MediaSessionService() {
    private var sesion: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val jugador = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,  // se pausa si entra una llamada u otra app pone audio
            )
            .setHandleAudioBecomingNoisy(true)  // se pausa al desconectar los audífonos
            .setWakeMode(C.WAKE_MODE_LOCAL)  // sigue sonando con la pantalla apagada
            .build()

        val abrirApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        sesion = MediaSession.Builder(this, jugador)
            .setSessionActivity(abrirApp)
            .setCallback(object : MediaSession.Callback {
                // Las canciones llegan desde la pantalla con su dirección en «requestMetadata»
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
                    mediaItems.map { item ->
                        val uri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
                        if (uri != null) item.buildUpon().setUri(uri).build() else item
                    }.toMutableList()
                )
            })
            .build()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_notificacion) }
        )
        Reproductor.jugador = jugador
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = sesion

    /** Si se cierra la app desde «recientes» y no está sonando nada, el servicio se apaga. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = sesion?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        Reproductor.jugador = null
        sesion?.run {
            player.release()
            release()
        }
        sesion = null
        super.onDestroy()
    }
}
