package com.descargador.mp3mp4

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class TipoLinea { OK, MAL, TENUE }

data class Linea(val texto: String, val tipo: TipoLinea)

/** En qué va cada cosa que se está bajando (una tarjeta por canción o video). */
enum class Fase { BUSCANDO, BAJANDO, CONVIRTIENDO, UNIENDO, LISTO, OMITIDO, ERROR }

data class Pieza(
    val id: Int,
    val titulo: String,
    val fase: Fase,
    val progreso: Float? = null,
    val uri: android.net.Uri? = null,
    val detalle: String? = null,
    val video: Boolean = false,
) {
    val activa get() = fase == Fase.BUSCANDO || fase == Fase.BAJANDO || fase == Fase.CONVIRTIENDO || fase == Fase.UNIENDO
}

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

    /** Tarjetas de la descarga en curso (o de la última). */
    val piezas = MutableStateFlow<List<Pieza>>(emptyList())
    private var siguienteId = 0

    private fun clave(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** Crea o actualiza la tarjeta de «titulo» (la activa con ese nombre, o una nueva). */
    fun pieza(titulo: String, fase: Fase, progreso: Float? = null) {
        piezas.update { lista ->
            val i = lista.indexOfLast { it.activa && clave(it.titulo) == clave(titulo) }
            if (i >= 0) lista.toMutableList().also { it[i] = it[i].copy(fase = fase, progreso = progreso) }
            else {
                // una tarjeta «buscando» sin título real se convierte en la de este título
                val j = lista.indexOfLast { it.activa && it.fase == Fase.BUSCANDO && it.titulo.isEmpty() }
                if (j >= 0) lista.toMutableList().also { it[j] = it[j].copy(titulo = titulo, fase = fase, progreso = progreso) }
                else lista + Pieza(siguienteId++, titulo, fase, progreso)
            }
        }
    }

    /** Terminó la tarjeta activa (o se crea una ya lista si no había). */
    fun piezaLista(nombreArchivo: String, uri: android.net.Uri?) {
        val titulo = nombreArchivo.substringBeforeLast('.')
        piezas.update { lista ->
            val i = lista.indexOfLast { it.activa && clave(it.titulo) == clave(titulo) }.takeIf { it >= 0 }
                ?: lista.indexOfLast { it.activa }.takeIf { it >= 0 }
            val video = nombreArchivo.substringAfterLast('.', "").lowercase() in setOf("mp4", "mkv", "webm", "mov")
            if (i != null) lista.toMutableList().also {
                it[i] = it[i].copy(titulo = titulo, fase = Fase.LISTO, progreso = 1f, uri = uri, video = video)
            } else lista + Pieza(siguienteId++, titulo, Fase.LISTO, 1f, uri, video = video)
        }
    }

    fun piezaOmitida(titulo: String) {
        piezas.update { it + Pieza(siguienteId++, titulo, Fase.OMITIDO, detalle = "Ya lo tenías") }
    }

    fun piezaError(texto: String) {
        piezas.update { lista ->
            val i = lista.indexOfLast { it.activa }
            if (i >= 0) lista.toMutableList().also { it[i] = it[i].copy(fase = Fase.ERROR, detalle = texto) }
            else lista + Pieza(siguienteId++, "", Fase.ERROR, detalle = texto)
        }
    }

    /** Quita las tarjetas «buscando…» que no llegaron a tener título (el link no trajo nada nuevo). */
    fun quitarBuscando() {
        piezas.update { lista -> lista.filterNot { it.fase == Fase.BUSCANDO && it.titulo.isEmpty() } }
    }

    /** Al cancelar: lo que seguía a medias queda marcado como cancelado. */
    fun piezasCanceladas() {
        piezas.update { lista -> lista.map { if (it.activa) it.copy(fase = Fase.ERROR, detalle = "Cancelado") else it } }
    }

    fun log(texto: String, tipo: TipoLinea = TipoLinea.TENUE) {
        registro.update { (it + Linea(texto, tipo)).takeLast(400) }
    }

    fun limpiarRegistro() {
        registro.value = emptyList()
    }
}
