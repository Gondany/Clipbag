package com.descargador.mp3mp4

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class TipoLinea { OK, MAL, TENUE }

data class Linea(val texto: String, val tipo: TipoLinea)

/** Estado que comparten la pantalla y el servicio de descargas. */
object Estado {
    val motorListo = MutableStateFlow(false)
    val errorMotor = MutableStateFlow<String?>(null)
    val versionMotor = MutableStateFlow("")
    val ocupado = MutableStateFlow(false)
    val actualizando = MutableStateFlow(false)
    val texto = MutableStateFlow("Preparando el motor de descargas…")
    val progreso = MutableStateFlow(0f)
    val registro = MutableStateFlow<List<Linea>>(emptyList())
    /** Links que llegaron desde «Compartir» en otra app. */
    val compartido = MutableStateFlow<List<String>>(emptyList())
    /** Lo que se bajó en la última descarga (para el botón «Reproducir lo que bajaste»). */
    val recientes = MutableStateFlow<List<android.net.Uri>>(emptyList())
    /** La app está en «ventana flotante» (video). */
    val enVentanita = MutableStateFlow(false)

    fun log(texto: String, tipo: TipoLinea = TipoLinea.TENUE) {
        registro.update { (it + Linea(texto, tipo)).takeLast(400) }
    }

    fun limpiarRegistro() {
        registro.value = emptyList()
    }
}
