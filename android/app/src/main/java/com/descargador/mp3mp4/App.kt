package com.descargador.mp3mp4

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import kotlin.concurrent.thread

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val canal = NotificationChannel(CANAL, "Descargas", NotificationManager.IMPORTANCE_LOW)
            canal.description = "Progreso de las descargas"
            getSystemService(NotificationManager::class.java).createNotificationChannel(canal)
        }
        // Python, yt-dlp y ffmpeg se preparan en segundo plano (la primera vez tarda unos segundos)
        thread(name = "inicio-motor") { Motor.iniciar(this) }
    }

    companion object {
        const val CANAL = "descargas"
    }
}
