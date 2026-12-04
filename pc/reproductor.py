# -*- coding: utf-8 -*-
"""Clipbag · lo que hay detrás del Reproductor (sin ventanas):

  Motor       reproduce cualquier audio (MP3, M4A, Opus, FLAC, WAV…): ffmpeg lo decodifica y
              Windows lo suena directo (waveOut), sin instalar nada más.
  Biblioteca  canciones, otros audios y videos de las carpetas Música y Videos, con sus datos y
              portadas; playlists; borrar sin dejar rastro.
  Letras      letras de LRCLIB (muchas sincronizadas) o las que traiga guardadas el archivo,
              con ajuste de tiempo y «Probar otra versión».
  Romaji      letras en japonés escritas con letras latinas (diccionario Janome, sin internet).
"""
import ctypes
import hashlib
import io
import json
import os
import random
import re
import subprocess
import threading
import time
import unicodedata
import urllib.parse
import urllib.request
from ctypes import wintypes

NO_WINDOW = 0x08000000
APP_DIR = os.path.dirname(os.path.abspath(__file__))
DATA_DIR = os.path.join(APP_DIR, "datos")
FFMPEG_DIR = os.path.join(APP_DIR, "herramientas", "ffmpeg")
ESTADO_PATH = os.path.join(DATA_DIR, "reproductor.json")
CACHE_PATH = os.path.join(DATA_DIR, "biblioteca.json")
LETRAS_DIR = os.path.join(DATA_DIR, "letras")
PORTADAS_DIR = os.path.join(DATA_DIR, "portadas")
ORIGENES_PATH = os.path.join(DATA_DIR, "origenes.json")
_LOCK_ARCHIVOS = threading.RLock()

AUDIO_EXTS = {".mp3", ".m4a", ".aac", ".opus", ".ogg", ".oga", ".flac", ".wav", ".wma", ".webm",
              ".mka", ".aiff", ".aif", ".alac"}
VIDEO_EXTS = {".mp4", ".mkv", ".webm", ".mov", ".avi", ".wmv", ".m4v", ".flv", ".3gp"}


def ffmpeg_exe(nombre="ffmpeg"):
    ruta = os.path.join(FFMPEG_DIR, nombre + ".exe")
    return ruta if os.path.exists(ruta) else nombre


def leer_json(ruta, defecto):
    try:
        with open(ruta, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return defecto


def escribir_json(ruta, datos):
    """Escribe de forma segura (primero a un archivo aparte y luego lo cambia)."""
    with _LOCK_ARCHIVOS:
        try:
            os.makedirs(os.path.dirname(ruta), exist_ok=True)
            tmp = ruta + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(datos, f, ensure_ascii=False)
            os.replace(tmp, ruta)
        except OSError:
            pass


def clave_de(ruta):
    return os.path.normcase(os.path.abspath(ruta))


def sha1(texto):
    return hashlib.sha1(texto.encode("utf-8")).hexdigest()


# ===================================================================== motor de audio
class _WAVEFORMATEX(ctypes.Structure):
    _fields_ = [("wFormatTag", wintypes.WORD), ("nChannels", wintypes.WORD),
                ("nSamplesPerSec", wintypes.DWORD), ("nAvgBytesPerSec", wintypes.DWORD),
                ("nBlockAlign", wintypes.WORD), ("wBitsPerSample", wintypes.WORD),
                ("cbSize", wintypes.WORD)]


class _WAVEHDR(ctypes.Structure):
    pass


_WAVEHDR._fields_ = [("lpData", ctypes.c_void_p), ("dwBufferLength", wintypes.DWORD),
                     ("dwBytesRecorded", wintypes.DWORD), ("dwUser", ctypes.c_size_t),
                     ("dwFlags", wintypes.DWORD), ("dwLoops", wintypes.DWORD),
                     ("lpNext", ctypes.POINTER(_WAVEHDR)), ("reserved", ctypes.c_size_t)]


class _MMTIME(ctypes.Structure):
    _fields_ = [("wType", wintypes.UINT), ("u", wintypes.DWORD), ("pad", wintypes.DWORD)]


_winmm = ctypes.WinDLL("winmm")
_winmm.waveOutOpen.argtypes = [ctypes.POINTER(ctypes.c_void_p), wintypes.UINT,
                               ctypes.POINTER(_WAVEFORMATEX), ctypes.c_size_t, ctypes.c_size_t,
                               wintypes.DWORD]
for _f in ("waveOutPrepareHeader", "waveOutUnprepareHeader", "waveOutWrite"):
    getattr(_winmm, _f).argtypes = [ctypes.c_void_p, ctypes.POINTER(_WAVEHDR), wintypes.UINT]
for _f in ("waveOutReset", "waveOutClose", "waveOutPause", "waveOutRestart"):
    getattr(_winmm, _f).argtypes = [ctypes.c_void_p]
_winmm.waveOutGetPosition.argtypes = [ctypes.c_void_p, ctypes.POINTER(_MMTIME), wintypes.UINT]
_winmm.waveOutSetVolume.argtypes = [ctypes.c_void_p, wintypes.DWORD]

TASA, CANALES = 44100, 2
BYTES_SEG = TASA * CANALES * 2
WHDR_DONE = 1
TIME_BYTES = 4


class Motor:
    """Reproduce un archivo de audio. Todo se puede llamar desde la ventana (no bloquea).

    estado: «parado», «sonando», «pausa». Cuando una canción termina sola, `termino` pasa a True
    (la ventana lo revisa y pasa a la siguiente).
    """
    N_BUFFERS, TAM_BUFFER = 6, BYTES_SEG // 8   # 6 × 125 ms

    def __init__(self):
        self.lock = threading.RLock()
        self.ruta = None
        self.estado = "parado"
        self.duracion = 0.0
        self.base = 0.0           # segundo desde el que empezó a sonar (tras saltar)
        self.volumen = 0.8
        self.termino = False
        self.error = None
        self._hw = None
        self._proc = None
        self._hilo = None
        self._parar = threading.Event()
        self._sesion = 0

    # ---------- lo que usa la ventana
    def abrir(self, ruta, duracion=0.0, desde=0.0, pausado=False):
        with self.lock:
            self._detener()
            self.ruta, self.duracion = ruta, duracion or 0.0
            self.termino, self.error = False, None
            self._arrancar(max(0.0, desde), pausado)

    def pausar(self):
        with self.lock:
            if self.estado == "sonando" and self._hw:
                _winmm.waveOutPause(self._hw)
                self.estado = "pausa"

    def seguir(self):
        with self.lock:
            if self.estado == "pausa" and self._hw:
                _winmm.waveOutRestart(self._hw)
                self.estado = "sonando"
            elif self.estado == "parado" and self.ruta:
                self._arrancar(0.0 if self.termino else self.posicion(), False)

    def alternar(self):
        if self.estado == "sonando":
            self.pausar()
        else:
            self.seguir()

    def saltar(self, segundo):
        with self.lock:
            if not self.ruta:
                return
            if self.duracion:
                segundo = min(segundo, max(0.0, self.duracion - 0.3))
            pausado = self.estado == "pausa"
            self._detener()
            self.termino = False
            self._arrancar(max(0.0, segundo), pausado)

    def parar(self):
        with self.lock:
            self._detener()
            self.ruta = None

    def posicion(self):
        with self.lock:
            if not self._hw:
                return self.base
            t = _MMTIME(TIME_BYTES, 0, 0)
            if _winmm.waveOutGetPosition(self._hw, ctypes.byref(t), ctypes.sizeof(t)) != 0:
                return self.base
            pos = self.base + t.u / BYTES_SEG
            return min(pos, self.duracion) if self.duracion else pos

    def poner_volumen(self, v):
        self.volumen = max(0.0, min(1.0, v))
        with self.lock:
            if self._hw:
                n = int(self.volumen * 0xFFFF)
                _winmm.waveOutSetVolume(self._hw, n | (n << 16))

    # ---------- interno
    def _arrancar(self, desde, pausado):
        hw = ctypes.c_void_p()
        fmt = _WAVEFORMATEX(1, CANALES, TASA, BYTES_SEG, CANALES * 2, 16, 0)
        if _winmm.waveOutOpen(ctypes.byref(hw), 0xFFFFFFFF, ctypes.byref(fmt), 0, 0, 0) != 0:
            self.error = "No encontré una salida de sonido (¿bocinas o audífonos conectados?)."
            self.estado = "parado"
            return
        self._hw = hw
        self.poner_volumen(self.volumen)
        if pausado:
            _winmm.waveOutPause(hw)
        self.base = desde
        try:
            self._proc = subprocess.Popen(
                [ffmpeg_exe(), "-v", "quiet", "-nostdin", "-ss", f"{desde:.3f}", "-i", self.ruta,
                 "-vn", "-f", "s16le", "-acodec", "pcm_s16le", "-ac", str(CANALES),
                 "-ar", str(TASA), "-"],
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, stdin=subprocess.DEVNULL,
                creationflags=NO_WINDOW)
        except OSError as e:
            self.error = f"No pude abrir ffmpeg: {e}"
            self._cerrar_salida()
            self.estado = "parado"
            return
        self.estado = "pausa" if pausado else "sonando"
        self._parar = threading.Event()
        self._sesion += 1
        self._hilo = threading.Thread(target=self._alimentar,
                                      args=(self._proc, hw, self._parar, self._sesion),
                                      daemon=True)
        self._hilo.start()

    def _alimentar(self, proc, hw, parar, sesion):
        """Lee el sonido que da ffmpeg y se lo pasa a Windows en trozos de 125 ms."""
        bufs = [ctypes.create_string_buffer(self.TAM_BUFFER) for _ in range(self.N_BUFFERS)]
        hdrs = [_WAVEHDR() for _ in range(self.N_BUFFERS)]
        en_uso = [False] * self.N_BUFFERS
        tam_hdr = ctypes.sizeof(_WAVEHDR)
        algo_sono = False
        i = 0
        try:
            while not parar.is_set():
                h = hdrs[i]
                while en_uso[i] and not (h.dwFlags & WHDR_DONE):
                    if parar.wait(0.01):
                        return
                if en_uso[i]:
                    _winmm.waveOutUnprepareHeader(hw, ctypes.byref(h), tam_hdr)
                    en_uso[i] = False
                datos = proc.stdout.read(self.TAM_BUFFER)
                if not datos:
                    break
                n = len(datos) - len(datos) % 4
                if n <= 0:
                    break
                ctypes.memmove(bufs[i], datos, n)
                h.lpData = ctypes.cast(bufs[i], ctypes.c_void_p)
                h.dwBufferLength, h.dwFlags = n, 0
                _winmm.waveOutPrepareHeader(hw, ctypes.byref(h), tam_hdr)
                _winmm.waveOutWrite(hw, ctypes.byref(h), tam_hdr)
                en_uso[i] = True
                algo_sono = True
                i = (i + 1) % self.N_BUFFERS
            # se acabó el archivo: espera a que suene lo último
            while not parar.is_set() and any(en_uso[k] and not (hdrs[k].dwFlags & WHDR_DONE)
                                             for k in range(self.N_BUFFERS)):
                parar.wait(0.02)
            # (si la ventana está cambiando de canción en este momento, se hace a un lado)
            while not self.lock.acquire(timeout=0.05):
                if parar.is_set():
                    return
            try:
                if parar.is_set() or sesion != self._sesion:
                    return
                if not algo_sono and proc.wait() != 0:
                    self.error = "No se pudo reproducir este archivo (¿está dañado?)."
                for k in range(self.N_BUFFERS):
                    if en_uso[k]:
                        _winmm.waveOutUnprepareHeader(hw, ctypes.byref(hdrs[k]), tam_hdr)
                        en_uso[k] = False
                self._cerrar_salida()
                self.base = self.duracion or self.base
                self.estado = "parado"
                self.termino = True
            finally:
                self.lock.release()
        finally:
            if parar.is_set():  # se paró a propósito: _detener ya reinició la salida
                for k in range(self.N_BUFFERS):
                    if en_uso[k]:
                        _winmm.waveOutUnprepareHeader(hw, ctypes.byref(hdrs[k]), tam_hdr)
            # los buffers viven hasta aquí, así Windows nunca lee memoria liberada
            del bufs

    def _detener(self):
        self.base = self.posicion() if self._hw else self.base
        self._parar.set()
        if self._hw:
            _winmm.waveOutReset(self._hw)  # devuelve todos los trozos pendientes
        if self._proc:
            try:
                self._proc.kill()
            except OSError:
                pass
        if self._hilo and self._hilo is not threading.current_thread():
            self._hilo.join(2)
        self._hilo = None
        if self._proc:
            try:
                self._proc.wait(2)
                self._proc.stdout.close()
            except Exception:
                pass
        self._proc = None
        self._cerrar_salida()
        self.estado = "parado"

    def _cerrar_salida(self):
        if self._hw:
            _winmm.waveOutReset(self._hw)
            _winmm.waveOutClose(self._hw)
            self._hw = None


# ===================================================================== etiquetas de los archivos
def _primero(valor):
    if valor is None:
        return ""
    if isinstance(valor, (list, tuple)):
        valor = valor[0] if valor else ""
    texto = getattr(valor, "text", None)
    if texto is not None:  # marcos ID3
        valor = texto[0] if isinstance(texto, list) and texto else texto
    if isinstance(valor, bytes):
        valor = valor.decode("utf-8", "replace")
    return str(valor).strip()


def _abrir_tags(ruta):
    try:
        import mutagen
        return mutagen.File(ruta)
    except Exception:
        return None


def _tag(m, *claves):
    tags = getattr(m, "tags", None)
    if not tags:
        return ""
    for k in claves:
        try:
            if k.endswith("*"):  # todas las que empiezan así (COMM::und, USLT::eng…)
                for real in tags.keys():
                    if real.startswith(k[:-1]):
                        v = _primero(tags[real])
                        if v:
                            return v
                continue
            if k in tags:
                v = _primero(tags[k])
                if v:
                    return v
        except Exception:
            continue
    return ""


def leer_datos(ruta):
    """Título, artista, álbum, duración y link de origen de un archivo de audio o video."""
    m = _abrir_tags(ruta)
    nombre = os.path.splitext(os.path.basename(ruta))[0]
    d = {"titulo": nombre, "artista": "", "album": "", "dur": 0.0, "url": "", "portada": False}
    if m is None:
        return d
    try:
        d["dur"] = float(getattr(m.info, "length", 0) or 0)
    except Exception:
        pass
    d["titulo"] = _tag(m, "TIT2", "\xa9nam", "title", "TITLE") or nombre
    d["artista"] = _tag(m, "TPE1", "TPE2", "\xa9ART", "aART", "artist", "ARTIST", "albumartist")
    d["album"] = _tag(m, "TALB", "\xa9alb", "album", "ALBUM")
    d["url"] = _tag(m, "WOAS", "TXXX:purl", "purl", "PURL", "COMM*", "\xa9cmt", "comment",
                    "COMMENT", "----:com.apple.iTunes:purl")
    if not d["url"].startswith("http"):
        d["url"] = ""
    d["portada"] = portada_bytes(ruta, m) is not None
    return d


def portada_bytes(ruta, m=None):
    """La imagen de portada guardada dentro del archivo (bytes) o None."""
    m = m if m is not None else _abrir_tags(ruta)
    tags = getattr(m, "tags", None) if m is not None else None
    try:
        if tags is not None:
            for k in list(tags.keys()):
                if str(k).startswith("APIC"):
                    return tags[k].data
            if "covr" in tags and tags["covr"]:
                return bytes(tags["covr"][0])
            for k in ("metadata_block_picture", "METADATA_BLOCK_PICTURE"):
                if k in tags and tags[k]:
                    import base64
                    from mutagen.flac import Picture
                    return Picture(base64.b64decode(tags[k][0])).data
        pics = getattr(m, "pictures", None)
        if pics:
            return pics[0].data
    except Exception:
        pass
    return None


def letra_guardada(ruta):
    """Letra que trae el propio archivo (spotDL la guarda en los MP3), sin tiempos."""
    m = _abrir_tags(ruta)
    if m is None:
        return None
    texto = _tag(m, "USLT*", "\xa9lyr", "lyrics", "LYRICS", "unsyncedlyrics", "UNSYNCEDLYRICS")
    if not texto or len(texto) < 10:
        return None
    if re.search(r"\[\d+:\d+(?:\.\d+)?\]", texto):  # a veces guardan la versión con tiempos
        return texto
    return texto


def miniatura_video(ruta):
    """Un cuadro del video (para la lista), guardado en datos\\portadas. Ruta del JPG o None."""
    destino = os.path.join(PORTADAS_DIR, "v_" + sha1(clave_de(ruta)) + ".jpg")
    if os.path.exists(destino):
        return destino
    os.makedirs(PORTADAS_DIR, exist_ok=True)
    for segundo in ("8", "1", "0"):
        try:
            subprocess.run([ffmpeg_exe(), "-v", "quiet", "-nostdin", "-y", "-ss", segundo, "-i", ruta,
                            "-frames:v", "1", "-vf", "scale=320:-2", destino],
                           stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL, creationflags=NO_WINDOW, timeout=30)
        except Exception:
            pass
        if os.path.exists(destino) and os.path.getsize(destino) > 0:
            return destino
    return None


# ===================================================================== biblioteca
PALABRAS_AUDIO = re.compile(r"(?i)(sound ?effect|efecto de sonido|efectos de sonido|sfx|ringtone|"
                            r"tono de llamada|notification sound|meme)")
CARPETAS_IGNORADAS = {"$recycle.bin", "system volume information", "node_modules"}
# como en el celular: en Videos no van capturas de juegos ni grabaciones de pantalla
CARPETAS_NO_VIDEO = {"captures", "capturas", "screen recordings", "grabaciones de pantalla"}


def sin_acentos(texto):
    return "".join(c for c in unicodedata.normalize("NFD", texto.lower())
                   if unicodedata.category(c) != "Mn")


class Biblioteca:
    """Todo lo que hay para reproducir. `cargar()` lee las carpetas (en un hilo aparte)."""

    def __init__(self, carpetas_musica, carpetas_video):
        self.carpetas_musica = carpetas_musica
        self.carpetas_video = carpetas_video
        self.lock = threading.RLock()
        self.items = {}           # clave → datos
        self.estado = leer_json(ESTADO_PATH, {})
        self.estado.setdefault("playlists", {})          # las de Canciones
        self.estado.setdefault("playlists_audios", {})   # las de Audios van aparte
        self.estado.setdefault("tipos", {})

    # ---------- leer carpetas
    @staticmethod
    def _recorrer(raiz, exts, ignorar=()):
        for base, dirs, files in os.walk(raiz):
            dirs[:] = [d for d in dirs if not d.startswith(".") and d.lower() not in CARPETAS_IGNORADAS
                       and d.lower() not in ignorar]
            for f in files:
                if os.path.splitext(f)[1].lower() in exts and not f.lower().endswith(".part"):
                    yield os.path.join(base, f)

    def cargar(self, al_avanzar=None):
        cache = leer_json(CACHE_PATH, {})
        nuevos, vistos = {}, set()
        listas = [(r, AUDIO_EXTS, "audio") for r in self.carpetas_musica] + \
                 [(r, VIDEO_EXTS, "video") for r in self.carpetas_video]
        hechos = 0
        for raiz, exts, tipo in listas:
            if not raiz or not os.path.isdir(raiz):
                continue
            for ruta in self._recorrer(raiz, exts, CARPETAS_NO_VIDEO if tipo == "video" else ()):
                k = clave_de(ruta)
                if k in vistos:
                    continue
                vistos.add(k)
                try:
                    st = os.stat(ruta)
                except OSError:
                    continue
                if st.st_size < 1024:
                    continue
                c = cache.get(k)
                if c and c.get("mtime") == st.st_mtime and c.get("tam") == st.st_size \
                        and c.get("tipo") == tipo:
                    d = c
                else:
                    d = leer_datos(ruta)
                    d.update(mtime=st.st_mtime, tam=st.st_size, tipo=tipo)
                    # un .webm sin imagen en la carpeta de videos es audio, y al revés
                hechos += 1
                d["ruta"] = ruta
                d["carpeta"] = os.path.basename(os.path.dirname(ruta))
                nuevos[k] = d
                if al_avanzar and hechos % 25 == 0:
                    al_avanzar(hechos)
        with self.lock:
            self.items = nuevos
        escribir_json(CACHE_PATH, {k: {x: y for x, y in v.items() if x != "ruta"}
                                   for k, v in nuevos.items()})
        return len(nuevos)

    def agregar(self, ruta):
        """Suma un archivo recién bajado sin volver a leer todas las carpetas."""
        try:
            st = os.stat(ruta)
        except OSError:
            return None
        ext = os.path.splitext(ruta)[1].lower()
        tipo = "video" if ext in VIDEO_EXTS and ext != ".webm" else "audio"
        if ext == ".webm":
            tipo = "audio" if any(clave_de(ruta).startswith(clave_de(c) + os.sep)
                                  for c in self.carpetas_musica if c) else "video"
        d = leer_datos(ruta)
        d.update(mtime=st.st_mtime, tam=st.st_size, tipo=tipo, ruta=ruta,
                 carpeta=os.path.basename(os.path.dirname(ruta)))
        with self.lock:
            self.items[clave_de(ruta)] = d
        return d

    # ---------- listas
    def es_otro_audio(self, d):
        t = self.estado["tipos"].get(clave_de(d["ruta"]))
        if t == "cancion":
            return False
        if t == "otro":
            return True
        if d.get("carpeta", "").lower() == "yt audios":  # «Solo el audio» de videos
            return True
        if 0 < (d.get("dur") or 0) < 60:
            return True
        return bool(PALABRAS_AUDIO.search(f"{d.get('titulo', '')} {d.get('album', '')}"))

    def lista(self, que, buscar=""):
        """que: «canciones», «audios» o «videos». Más nuevas primero."""
        with self.lock:
            todos = list(self.items.values())
        if que == "videos":
            r = [d for d in todos if d["tipo"] == "video"]
        else:
            otro = que == "audios"
            r = [d for d in todos if d["tipo"] == "audio" and self.es_otro_audio(d) == otro]
        if buscar:
            b = sin_acentos(buscar)
            r = [d for d in r if b in sin_acentos(f"{d['titulo']} {d.get('artista', '')} "
                                                   f"{d.get('album', '')}")]
        r.sort(key=lambda d: d.get("mtime", 0), reverse=True)
        return r

    def item(self, ruta):
        with self.lock:
            return self.items.get(clave_de(ruta))

    def poner_tipo(self, ruta, otro):
        self.estado["tipos"][clave_de(ruta)] = "otro" if otro else "cancion"
        self.guardar_estado()

    def guardar_estado(self):
        escribir_json(ESTADO_PATH, self.estado)

    # ---------- playlists (las de Canciones y las de Audios van separadas)
    def playlists(self, audios=False):
        return self.estado["playlists_audios" if audios else "playlists"]

    def canciones_de(self, nombre, audios=False):
        with self.lock:
            return [self.items[k] for k in self.playlists(audios).get(nombre, [])
                    if k in self.items]

    def crear_playlist(self, nombre, audios=False):
        nombre = " ".join(nombre.split())
        if nombre and nombre not in self.playlists(audios):
            self.playlists(audios)[nombre] = []
            self.guardar_estado()
        return nombre

    def renombrar_playlist(self, viejo, nuevo, audios=False):
        nuevo = " ".join(nuevo.split())
        pl = self.playlists(audios)
        if not nuevo or viejo not in pl or (nuevo in pl and nuevo != viejo):
            return False
        self.estado["playlists_audios" if audios else "playlists"] = {
            (nuevo if k == viejo else k): v for k, v in pl.items()}
        self.guardar_estado()
        return True

    def borrar_playlist(self, nombre, audios=False):
        self.playlists(audios).pop(nombre, None)
        self.guardar_estado()

    def agregar_a_playlist(self, nombre, ruta, audios=False):
        lista = self.playlists(audios).setdefault(nombre, [])
        k = clave_de(ruta)
        if k in lista:
            return False
        lista.append(k)
        self.guardar_estado()
        return True

    def quitar_de_playlist(self, nombre, ruta, audios=False):
        lista = self.playlists(audios).get(nombre, [])
        k = clave_de(ruta)
        if k in lista:
            lista.remove(k)
            self.guardar_estado()

    # ---------- borrar sin rastro
    def borrar_sin_rastro(self, ruta):
        """Borra el archivo para siempre y todo lo que la app guardaba de él: playlists, letra,
        portada, la marca de «ya lo bajé» (para poder volver a bajarlo) y sus datos."""
        k = clave_de(ruta)
        d = self.item(ruta) or leer_datos(ruta)
        os.remove(ruta)  # si falla (archivo abierto en otro programa), no se toca nada más
        base = os.path.splitext(ruta)[0]
        for extra in (".lrc", ".jpg", ".webp", ".png", ".info.json", ".description"):
            if os.path.exists(base + extra):
                try:
                    os.remove(base + extra)
                except OSError:
                    pass
        with self.lock:
            self.items.pop(k, None)
        todas = list(self.estado["playlists"].values()) + list(self.estado["playlists_audios"].values())
        for lista in todas:
            while k in lista:
                lista.remove(k)
        self.estado["tipos"].pop(k, None)
        self.estado.get("ajustes_letra", {}).pop(k, None)
        self.guardar_estado()
        quitar_de_registros(ruta, d.get("url", ""))
        for f in (os.path.join(LETRAS_DIR, sha1(k) + ".json"),
                  os.path.join(PORTADAS_DIR, "v_" + sha1(k) + ".jpg")):
            try:
                os.remove(f)
            except OSError:
                pass
        cache = leer_json(CACHE_PATH, {})
        if cache.pop(k, None) is not None:
            escribir_json(CACHE_PATH, cache)


# ===================================================================== registro de «ya bajados»
def guardar_origen(ruta, registro, linea):
    """La descarga avisa: este archivo corresponde a esta línea de este registro."""
    if not ruta or not registro or not linea:
        return
    with _LOCK_ARCHIVOS:
        o = leer_json(ORIGENES_PATH, {})
        o[clave_de(ruta)] = [registro, linea]
        escribir_json(ORIGENES_PATH, o)


def _quitar_linea(registro, linea):
    if not registro or not linea or not os.path.exists(registro):
        return
    try:
        with open(registro, encoding="utf-8-sig") as f:
            lineas = f.read().splitlines()
        quedan = [l for l in lineas if l.strip() != linea.strip()]
        if len(quedan) != len(lineas):
            with open(registro, "w", encoding="utf-8") as f:
                f.write("".join(l + "\n" for l in quedan))
    except OSError:
        pass


def quitar_de_registros(ruta, url=""):
    carpeta = os.path.dirname(ruta)
    with _LOCK_ARCHIVOS:
        o = leer_json(ORIGENES_PATH, {})
        origen = o.pop(clave_de(ruta), None)
        if origen:
            escribir_json(ORIGENES_PATH, o)
    if origen:
        _quitar_linea(*origen)
    # archivos bajados antes de que la app anotara su origen: se reconocen por su link
    yt = re.search(r"(?:v=|youtu\.be/|/shorts/)([\w-]{11})", url or "")
    if yt:
        _quitar_linea(os.path.join(carpeta, "descargadas.txt"), "youtube " + yt.group(1))
    if "open.spotify.com" in (url or ""):
        _quitar_linea(os.path.join(carpeta, "spotify_descargadas.txt"), url.split("?")[0])


# ===================================================================== letras
SIN_LETRA_REINTENTAR = 3 * 24 * 3600
VERSION_BUSQUEDA = 3
EN_VIVO = re.compile(r"(?i)(en vivo|live|concierto|bellas artes|unplugged|ac[uú]stico|desde el|auditorio)")
USER_AGENT = "Clipbag/1.3 (reproductor de musica)"
_MARCA_TIEMPO = re.compile(r"\[(\d+):(\d+(?:\.\d+)?)\]")


class Letra:
    def __init__(self, texto, lineas, id_=0, ajuste_ms=0):
        self.texto = texto            # letra completa
        self.lineas = lineas          # [(ms, frase)] si es sincronizada; si no, []
        self.id = id_
        self.ajuste_ms = ajuste_ms    # + = la letra sale más tarde


def _archivo_letra(ruta):
    return os.path.join(LETRAS_DIR, sha1(clave_de(ruta)) + ".json")


def _armar(o):
    lineas = []
    for linea in (o.get("sincronizada") or "").splitlines():
        tiempos = list(_MARCA_TIEMPO.finditer(linea))
        if not tiempos:
            continue
        frase = linea[tiempos[-1].end():].strip()
        for t in tiempos:
            lineas.append((int(t.group(1)) * 60000 + int(float(t.group(2)) * 1000), frase))
    lineas.sort(key=lambda x: x[0])
    return Letra((o.get("texto") or "").strip(), lineas, o.get("id") or 0, o.get("ajuste") or 0)


def _quitar_tiempos(s):
    return "\n".join(re.sub(r"\[[^\]]*\]", "", l).strip() for l in s.splitlines()).strip()


def limpiar_titulo(t):
    """Quita lo que estorba para buscar: «(Official Video)», «[Letra]», «ft. …», etc."""
    t = t.replace("⧸", "/").replace("｜", "|")
    t = re.sub(r"\([^)]*\)|\[[^\]]*\]|【[^】]*】|『|』|「|」", " ", t)
    t = t.split(" | ")[0]
    t = re.sub(r"(?i)\b(ft\.?|feat\.?|featuring)\s.*$", " ", t)
    t = re.sub(r"(?i)\b(official\s*(music\s*)?video|music[-\s]video|video\s*oficial|lyric[s]?\s*video|"
               r"letra|lyrics?|audio\s*oficial|official\s*audio|hd|4k|visualizer)\b", " ", t)
    t = re.sub(r"\s+", " ", t)
    return t.strip(" -–—.,")


def _pedir(url):
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=10) as r:
        if r.status != 200:
            return None
        return json.load(r)


def _con_tiempos(o):
    return bool((o.get("syncedLyrics") or "").strip())


def _puntaje(o, dur, vivo):
    """Menos es mejor: que dure casi lo mismo (si no, la letra se desfasa), que traiga tiempos y
    que sea «en vivo» solo si la canción lo es."""
    d = o.get("duration") or 0
    diferencia = abs(d - dur) if dur > 0 and d > 0 else 4.0
    if diferencia > 8:
        return 10000.0
    sin_tiempos = 0.0 if _con_tiempos(o) else 12.0
    sin_letra = 5000.0 if (not (o.get("plainLyrics") or "").strip() and sin_tiempos > 0
                           and not o.get("instrumental")) else 0.0
    es_vivo = bool(EN_VIVO.search(f"{o.get('trackName') or ''} {o.get('albumName') or ''}"))
    return diferencia * 2.5 + sin_tiempos + sin_letra + (3.0 if es_vivo != vivo else 0.0)


def _elegir(arr, dur, vivo, excluir, actual):
    mejor = actual
    puntos = _puntaje(actual, dur, vivo) if actual else float("inf")
    for o in arr or []:
        if not isinstance(o, dict) or o.get("id") in excluir:
            continue
        p = _puntaje(o, dur, vivo)
        if p < puntos:
            mejor, puntos = o, p
    return mejor if mejor is not None and puntos < 1000 else None


def _buscar_en_linea(titulo, artista, dur, excluir):
    vivo = bool(EN_VIVO.search(titulo))
    limpio = limpiar_titulo(titulo)
    art = limpiar_titulo(artista or "")
    if art.lower() in ("artista desconocido", "<unknown>"):
        art = ""
    intentos = []
    # «Artista - Canción», también con el guion pegado («ClariS- ALIVE»), sin partir «Jay-Z»
    partes = [p.strip() for p in re.split(r"\s+[-–—]\s*|\s*[-–—]\s+", limpio, maxsplit=1) if p.strip()]
    if len(partes) == 2:
        intentos += [(partes[1], partes[0]), (partes[0], partes[1])]
    if art:
        intentos.append((limpio, art))
    mejor = None
    q = urllib.parse.quote
    for cancion, quien in dict.fromkeys(intentos):
        if not cancion:
            continue
        mejor = _elegir(_pedir(f"https://lrclib.net/api/search?track_name={q(cancion)}"
                               f"&artist_name={q(quien)}"), dur, vivo, excluir, mejor)
        if mejor and _con_tiempos(mejor) and _puntaje(mejor, dur, vivo) < 6:
            break
    if (mejor is None or not _con_tiempos(mejor)) and limpio:
        consulta = f"{art} {limpio}" if art and len(partes) < 2 else " ".join(partes)
        mejor = _elegir(_pedir(f"https://lrclib.net/api/search?q={q(consulta)}"),
                        dur, vivo, excluir, mejor)
    if not mejor:
        return None
    if mejor.get("instrumental"):
        return ("♪ Canción instrumental (sin letra) ♪", "", mejor.get("id") or 0)
    plana, sinc = mejor.get("plainLyrics") or "", mejor.get("syncedLyrics") or ""
    if not plana.strip() and not sinc.strip():
        return None
    return (plana, sinc, mejor.get("id") or 0)


def _buscar_y_guardar(ruta, titulo, artista, dur, excluir, ajuste):
    red_ok = True
    try:
        en_linea = _buscar_en_linea(titulo, artista, dur, excluir)
    except Exception:
        red_ok, en_linea = False, None
    guardada = letra_guardada(ruta) if not excluir else None
    o = {"fecha": time.time(), "ajuste": ajuste, "descartadas": sorted(excluir)}
    if en_linea and en_linea[1].strip():
        o.update(texto=en_linea[0].strip() or _quitar_tiempos(en_linea[1]),
                 sincronizada=en_linea[1], id=en_linea[2])
    elif guardada:
        sinc = guardada if _MARCA_TIEMPO.search(guardada) else ""
        o.update(texto=_quitar_tiempos(guardada) if sinc else guardada, sincronizada=sinc, id=0)
    elif en_linea and en_linea[0].strip():
        o.update(texto=en_linea[0], sincronizada="", id=en_linea[2])
    else:
        if red_ok and not excluir:  # de verdad no hay: no se vuelve a buscar en unos días
            escribir_json(_archivo_letra(ruta), {"fecha": time.time(), "ninguna": True,
                                                 "v": VERSION_BUSQUEDA})
        return None
    escribir_json(_archivo_letra(ruta), o)
    return _armar(o)


def obtener_letra(ruta, titulo, artista, dur):
    """Llamar fuera de la ventana (puede tardar unos segundos)."""
    o = leer_json(_archivo_letra(ruta), None)
    if isinstance(o, dict):
        if not o.get("ninguna"):
            return _armar(o)
        if o.get("v", 0) >= VERSION_BUSQUEDA and time.time() - o.get("fecha", 0) < SIN_LETRA_REINTENTAR:
            return None
    return _buscar_y_guardar(ruta, titulo, artista, dur, set(), 0)


def otra_version(ruta, titulo, artista, dur):
    """Descarta la letra actual y busca la siguiente que mejor encaje (al final, da la vuelta)."""
    o = leer_json(_archivo_letra(ruta), {}) or {}
    descartadas = set(o.get("descartadas") or [])
    if o.get("id"):
        descartadas.add(o["id"])
    nueva = _buscar_y_guardar(ruta, titulo, artista, dur, descartadas, 0)
    if nueva and nueva.id:
        return nueva
    return _buscar_y_guardar(ruta, titulo, artista, dur, set(), 0)


def guardar_ajuste(ruta, ajuste_ms):
    o = leer_json(_archivo_letra(ruta), None)
    if isinstance(o, dict) and not o.get("ninguna"):
        o["ajuste"] = int(ajuste_ms)
        escribir_json(_archivo_letra(ruta), o)


# ===================================================================== romaji
class Romaji:
    """Japonés (kanji, hiragana, katakana) → letras latinas (Hepburn), con el diccionario de
    Janome (va dentro de la app; el mismo que usa la app del celular)."""
    JAPONES = re.compile(r"[぀-ヿ㐀-䶿一-鿿]")
    _analizador = None
    _lock = threading.Lock()

    DOBLES = {
        "キャ": "kya", "キュ": "kyu", "キョ": "kyo", "シャ": "sha", "シュ": "shu", "ショ": "sho",
        "チャ": "cha", "チュ": "chu", "チョ": "cho", "ニャ": "nya", "ニュ": "nyu", "ニョ": "nyo",
        "ヒャ": "hya", "ヒュ": "hyu", "ヒョ": "hyo", "ミャ": "mya", "ミュ": "myu", "ミョ": "myo",
        "リャ": "rya", "リュ": "ryu", "リョ": "ryo", "ギャ": "gya", "ギュ": "gyu", "ギョ": "gyo",
        "ジャ": "ja", "ジュ": "ju", "ジョ": "jo", "ヂャ": "ja", "ヂュ": "ju", "ヂョ": "jo",
        "ビャ": "bya", "ビュ": "byu", "ビョ": "byo", "ピャ": "pya", "ピュ": "pyu", "ピョ": "pyo",
        "シェ": "she", "チェ": "che", "ジェ": "je", "ティ": "ti", "ディ": "di", "トゥ": "tu",
        "ドゥ": "du", "ファ": "fa", "フィ": "fi", "フェ": "fe", "フォ": "fo", "ウィ": "wi",
        "ウェ": "we", "ウォ": "wo", "ヴァ": "va", "ヴィ": "vi", "ヴェ": "ve", "ヴォ": "vo",
        "ツァ": "tsa", "ツェ": "tse", "ツォ": "tso", "イェ": "ye", "クァ": "kwa", "グァ": "gwa",
    }
    SIMPLES = dict(zip(
        "アイウエオカキクケコガギグゲゴサシスセソザジズゼゾタチツテトダヂヅデドナニヌネノハヒフヘホ"
        "バビブベボパピプペポマミムメモヤユヨラリルレロワヰヱヲンヴァィゥェォャュョヮヵヶ、。！？「」・　",
        ["a", "i", "u", "e", "o", "ka", "ki", "ku", "ke", "ko", "ga", "gi", "gu", "ge", "go",
         "sa", "shi", "su", "se", "so", "za", "ji", "zu", "ze", "zo", "ta", "chi", "tsu", "te", "to",
         "da", "ji", "zu", "de", "do", "na", "ni", "nu", "ne", "no", "ha", "hi", "fu", "he", "ho",
         "ba", "bi", "bu", "be", "bo", "pa", "pi", "pu", "pe", "po", "ma", "mi", "mu", "me", "mo",
         "ya", "yu", "yo", "ra", "ri", "ru", "re", "ro", "wa", "i", "e", "o", "n", "vu",
         "a", "i", "u", "e", "o", "ya", "yu", "yo", "wa", "ka", "ke",
         ",", ".", "!", "?", '"', '"', " ", " "]))

    @classmethod
    def tiene_japones(cls, texto):
        return bool(cls.JAPONES.search(texto or ""))

    @classmethod
    def convertir(cls, texto):
        """Llamar fuera de la ventana (la primera vez carga el diccionario, ~1 s)."""
        if not cls.tiene_japones(texto):
            return texto
        with cls._lock:
            if cls._analizador is None:
                from janome.tokenizer import Tokenizer
                cls._analizador = Tokenizer()
            t = cls._analizador
            return "\n".join(cls._linea(t, l) for l in texto.split("\n"))

    @classmethod
    def _linea(cls, t, linea):
        if not cls.tiene_japones(linea):
            return linea
        sb = ""
        for tok in t.tokenize(linea):
            pos = (tok.part_of_speech or "").split(",")
            pos1, pos2 = pos[0], (pos[1] if len(pos) > 1 else "")
            lectura = tok.reading
            if pos1 == "助詞" and tok.surface == "は":
                pieza = "wa"
            elif pos1 == "助詞" and tok.surface == "へ":
                pieza = "e"
            elif pos1 == "助詞" and tok.surface == "を":
                pieza = "o"
            elif not lectura or lectura == "*":
                pieza = cls.kana(tok.surface)
            else:
                pieza = cls.kana(lectura)
            if not pieza.strip():
                if not tok.surface.strip():
                    sb += " "
                continue
            # las terminaciones (te, ta, masu, nai…) van pegadas a su palabra
            pegada = pos1 == "助動詞" or pos2 in ("接続助詞", "非自立", "接尾")
            if sb and sb[-1] != " " and pieza[0].isalnum() and not pegada:
                sb += " "
            sb += pieza
        return re.sub(r" +", " ", sb).strip()

    @classmethod
    def kana(cls, s):
        k = "".join(chr(ord(c) + 0x60) if "ぁ" <= c <= "ゖ" else c for c in s)
        sb, i, doblar = "", 0, False
        while i < len(k):
            c = k[i]
            if c == "ッ":
                doblar, i = True, i + 1
                continue
            if c == "ー":
                vocal = next((x for x in reversed(sb) if x in "aeiou"), None)
                if vocal:
                    sb += vocal
                i += 1
                continue
            r = cls.DOBLES.get(k[i:i + 2]) if i + 1 < len(k) else None
            if r:
                i += 2
            else:
                r = cls.SIMPLES.get(c, c)
                i += 1
            if doblar and r and r[0] not in "aeiou,.!? ":
                sb += "t" if r.startswith("ch") else r[0]
            doblar = False
            sb += r
        return sb.lower()

    @classmethod
    def letra(cls, l):
        return Letra(cls.convertir(l.texto), [(ms, cls.convertir(f)) for ms, f in l.lineas],
                     l.id, l.ajuste_ms)


# ===================================================================== colores de portada
def color_de_portada(img, defecto=(40, 40, 46)):
    """El color principal de una portada (PIL.Image), oscurecido si hace falta para que el
    texto blanco se lea bien (como el fondo de Spotify)."""
    if img is None:
        return defecto
    try:
        peq = img.convert("RGB").resize((48, 48))
        cuantos = peq.quantize(colors=12, method=2).convert("RGB").getcolors(48 * 48) or []
        mejor, puntos = None, -1.0
        for n, (r, g, b) in cuantos:
            mx, mn = max(r, g, b), min(r, g, b)
            sat = (mx - mn) / mx if mx else 0
            brillo = mx / 255
            # vivos y no muy oscuros, pesando cuánto ocupan
            p = n * (0.35 + sat) * (0.3 + min(brillo, 0.85))
            if p > puntos:
                mejor, puntos = (r, g, b), p
        c = mejor or defecto
    except Exception:
        c = defecto
    return para_texto_blanco(c)


def luminancia(c):
    def canal(v):
        v /= 255
        return v / 12.92 if v <= 0.03928 else ((v + 0.055) / 1.055) ** 2.4
    r, g, b = c
    return 0.2126 * canal(r) + 0.7152 * canal(g) + 0.0722 * canal(b)


def para_texto_blanco(c):
    n = 0
    while luminancia(c) > 0.18 and n < 8:
        c = tuple(int(v * 0.8) for v in c)
        n += 1
    return c


def mezclar(c1, c2, t):
    """t=0 → c1, t=1 → c2."""
    return tuple(int(a + (b - a) * t) for a, b in zip(c1, c2))


def hexa(c):
    return "#%02x%02x%02x" % tuple(max(0, min(255, int(v))) for v in c)
