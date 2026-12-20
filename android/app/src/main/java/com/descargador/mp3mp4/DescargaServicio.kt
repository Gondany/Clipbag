package com.descargador.mp3mp4

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Mantiene la descarga viva aunque cierres la app o apagues la pantalla. */
class DescargaServicio : Service() {
    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var trabajando = false
    private var bloqueo: PowerManager.WakeLock? = null
    @Volatile private var ultimaNotificacion = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACCION_CANCELAR) {
            Motor.cancelar()
            if (!trabajando) stopSelf()
            return START_NOT_STICKY
        }
        val tipo = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, ID, notificacion("Preparando la descarga…", null), tipo)
        if (trabajando || intent == null) return START_NOT_STICKY

        val op = Opciones(
            seccion = if (intent.getStringExtra("seccion") == Seccion.VIDEOS.name) Seccion.VIDEOS else Seccion.MUSICA,
            formato = intent.getStringExtra("formato") ?: "mp3",
            calidad = intent.getStringExtra("calidad"),
            listaCompleta = intent.getBooleanExtra("lista", false),
            saltar = intent.getBooleanExtra("saltar", true),
            subcarpeta = intent.getStringExtra("carpeta") ?: "YT MP3",
            soloAudio = intent.getBooleanExtra("solo_audio", false),
        )
        val urls = intent.getStringArrayListExtra("urls") ?: arrayListOf()
        val claves = intent.getStringArrayListExtra("nombres_claves") ?: arrayListOf()
        val valores = intent.getStringArrayListExtra("nombres_valores") ?: arrayListOf()
        val nombres = claves.zip(valores).toMap()
        trabajando = true
        bloqueo = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "descargador:descarga")
            .apply { acquire(6 * 60 * 60 * 1000L) }

        alcance.launch {
            var resumen = ""
            try {
                resumen = ejecutar(op, urls, nombres)
            } finally {
                bloqueo?.let { if (it.isHeld) it.release() }
                trabajando = false
                Estado.ocupado.value = false
                ServiceCompat.stopForeground(this@DescargaServicio, ServiceCompat.STOP_FOREGROUND_REMOVE)
                if (resumen.isNotBlank()) avisoFinal(resumen)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        alcance.cancel()
        super.onDestroy()
    }

    private fun ejecutar(op: Opciones, urls: List<String>, nombres: Map<String, String>): String {
        Motor.cancelado = false
        Estado.ocupado.value = true
        Estado.limpiarRegistro()
        Estado.piezas.value = emptyList()
        Estado.recientes.value = emptyList()
        Estado.progreso.value = 0f
        val ok = AtomicInteger()
        val omitidos = AtomicInteger()
        val errores = AtomicInteger()
        val sinExplicar = AtomicInteger()
        val que = if (op.seccion == Seccion.VIDEOS) "videos" else "música"
        Estado.log("Empezando $que: ${urls.size} link(s). Se guardan en ${Guardar.carpetaVisible(op)}")
        if (nombres.isNotEmpty()) Estado.log("✎ ${nombres.size} " +
            (if (nombres.size == 1) "nombre cambiado" else "nombres cambiados") + " en la vista previa.")

        val avisos = object : Motor.Avisos {
            override fun estado(texto: String, progreso: Float?) {
                Estado.texto.value = texto
                if (progreso != null) Estado.progreso.value = progreso.coerceIn(0f, 1f)
                actualizarNotificacion(texto, progreso)
            }

            override fun terminado(archivo: File, origen: Pair<String, String>?) {
                try {
                    var guardado: android.net.Uri? = null
                    Guardar.guardar(this@DescargaServicio, archivo, op) { uri ->
                        guardado = uri
                        origen?.let { (registro, clave) -> Biblioteca.guardarOrigen(this@DescargaServicio, uri, registro, clave) }
                    }
                    ok.incrementAndGet()
                    Estado.log("✓ ${archivo.name}", TipoLinea.OK)
                    Estado.piezaLista(archivo.name, guardado)
                } catch (e: Exception) {
                    errores.incrementAndGet()
                    Estado.log("✗ No se pudo guardar ${archivo.name}: ${e.message}", TipoLinea.MAL)
                    Estado.piezaError("No se pudo guardar: ${e.message}")
                }
            }

            override fun omitido(que: String) {
                omitidos.incrementAndGet()
                Estado.log("• Ya lo tenías, se omite: $que")
                Estado.piezaOmitida(que)
            }

            override fun error(texto: String) {
                errores.incrementAndGet()
                if (!Motor.explicado(texto)) sinExplicar.incrementAndGet()
                Estado.log("✗ $texto", TipoLinea.MAL)
                Estado.piezaError(texto)
            }

            override fun pieza(titulo: String, fase: Fase, progreso: Float?) {
                Estado.pieza(titulo, fase, progreso)
            }
        }

        var cancelado = false
        try {
            for ((i, url) in urls.withIndex()) {
                if (Motor.cancelado) {
                    cancelado = true
                    break
                }
                val prefijo = "Link ${i + 1} de ${urls.size}"
                avisos.estado("$prefijo: buscando…", 0f)
                Estado.pieza("", Fase.BUSCANDO)
                if (Spotify.esSpotify(url)) Motor.descargarSpotify(this, url, op, prefijo, avisos, nombres)
                else Motor.descargarEnlace(this, url, op, prefijo, avisos, nombres)
                Estado.quitarBuscando()
            }
        } catch (e: YoutubeDL.CanceledException) {
            cancelado = true
        } catch (e: InterruptedException) {
            cancelado = true
        } catch (e: Exception) {
            avisos.error(e.message ?: e.toString())
        }
        if (Motor.cancelado) cancelado = true
        if (cancelado) Estado.piezasCanceladas() else Estado.quitarBuscando()

        val resumen = "${if (cancelado) "Cancelado" else "Terminado"}: ${ok.get()} descargado(s), " +
            "${omitidos.get()} omitido(s), ${errores.get()} con error."
        Estado.texto.value = resumen
        Estado.log(resumen, if (errores.get() > 0) TipoLinea.MAL else TipoLinea.OK)
        if (!cancelado && ok.get() > 0) Apoyo.contar(this)
        if (sinExplicar.get() > 0) Estado.log("Si fallan varios, ve a Ajustes → «Buscar actualización ahora» y vuelve a intentar.")
        Estado.progreso.value = if (cancelado) 0f else 1f
        return resumen
    }

    // ------------------------------------------------------- notificaciones
    private fun abrirApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notificacion(texto: String, progreso: Float?): Notification {
        val cancelar = PendingIntent.getService(
            this, 1, Intent(this, DescargaServicio::class.java).setAction(ACCION_CANCELAR),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, App.CANAL)
            .setSmallIcon(R.drawable.ic_notificacion)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(texto)
            .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(abrirApp())
            .addAction(0, "Cancelar", cancelar)
            .setProgress(100, ((progreso ?: 0f) * 100).toInt(), progreso == null)
            .build()
    }

    private fun actualizarNotificacion(texto: String, progreso: Float?) {
        val ahora = System.currentTimeMillis()
        if (ahora - ultimaNotificacion < 800) return
        ultimaNotificacion = ahora
        val nm = getSystemService(NotificationManager::class.java)
        try {
            nm.notify(ID, notificacion(texto, progreso))
        } catch (e: SecurityException) {
            // sin permiso de notificaciones: la descarga sigue igual
        }
    }

    private fun avisoFinal(resumen: String) {
        val n = NotificationCompat.Builder(this, App.CANAL)
            .setSmallIcon(R.drawable.ic_notificacion)
            .setContentTitle("Descargas terminadas")
            .setContentText(resumen)
            .setAutoCancel(true)
            .setContentIntent(abrirApp())
            .build()
        try {
            getSystemService(NotificationManager::class.java).notify(ID_FINAL, n)
        } catch (e: SecurityException) {
        }
    }

    companion object {
        private const val ID = 7
        private const val ID_FINAL = 8
        private const val ACCION_CANCELAR = "com.descargador.mp3mp4.CANCELAR"

        fun iniciar(ctx: Context, op: Opciones, urls: List<String>, nombres: Map<String, String> = emptyMap()) {
            val i = Intent(ctx, DescargaServicio::class.java).apply {
                putExtra("seccion", op.seccion.name)
                putExtra("formato", op.formato)
                putExtra("calidad", op.calidad)
                putExtra("lista", op.listaCompleta)
                putExtra("saltar", op.saltar)
                putExtra("carpeta", op.subcarpeta)
                putExtra("solo_audio", op.soloAudio)
                putStringArrayListExtra("urls", ArrayList(urls))
                putStringArrayListExtra("nombres_claves", ArrayList(nombres.keys))
                putStringArrayListExtra("nombres_valores", ArrayList(nombres.keys.map { nombres.getValue(it) }))
            }
            Estado.ocupado.value = true
            Estado.texto.value = "Preparando la descarga…"
            ContextCompat.startForegroundService(ctx, i)
        }
    }
}
