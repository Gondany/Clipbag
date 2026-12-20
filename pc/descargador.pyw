# -*- coding: utf-8 -*-
"""Clipbag (antes «Descargador MP3 y MP4»): música y videos (YouTube, Spotify y los demás sitios que admite
yt-dlp) en la mejor calidad.

Todo lo que usa vive en esta misma carpeta:
  python\\       Python propio (no depende del que tenga instalado Windows)
  librerias\\    yt-dlp, spotDL y sus partes (se actualizan solas)
  complementos\\ piezas del Reproductor: portadas (Pillow), etiquetas (mutagen), japonés (Janome)
  herramientas\\ ffmpeg y Deno
  datos\\        cachés internas, playlists y letras guardadas
  reproductor.py, reproductor_ventana.py   el Reproductor (música, audios y videos)
Se abre con doble clic en «Clipbag.exe».
"""
import ctypes
import glob
import json
import os
import queue
import re
import shutil
import subprocess
import sys
import threading
import tkinter as tk
import tkinter.font as tkfont
import uuid
from tkinter import filedialog, messagebox, ttk

# Con pythonw no hay consola: evita que cualquier print de yt-dlp haga fallar la app.
if sys.stdout is None:
    sys.stdout = open(os.devnull, "w", encoding="utf-8")
if sys.stderr is None:
    sys.stderr = open(os.devnull, "w", encoding="utf-8")

try:  # texto nítido en pantallas con escala
    ctypes.windll.shcore.SetProcessDpiAwareness(1)
except Exception:
    pass
try:  # la barra de tareas muestra el ícono de la app y no el de Python
    ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("Clipbag.App")
except Exception:
    pass

APP_NAME = "Clipbag"
APP_VERSION = "1.7"
REPO = "Gondany/Clipbag"   # donde se publican las versiones (GitHub)
APOYO_URL = "https://ko-fi.com/gondany"  # donaciones voluntarias (la app siempre es gratis)
APOYO_CADA = 20             # descargas entre cada recordatorio
APOYO_PAUSA = 7 * 24 * 3600  # y nunca más de uno por semana
APP_DIR = os.path.dirname(os.path.abspath(__file__))
LIB_DIR = os.path.join(APP_DIR, "librerias")
TOOLS_DIR = os.path.join(APP_DIR, "herramientas")
DATA_DIR = os.path.join(APP_DIR, "datos")
LIB_NEW = os.path.join(APP_DIR, "librerias_nuevas")   # actualización descargada, aún sin usar
LIB_OLD = os.path.join(APP_DIR, "librerias_viejas")
MARCA_LISTA = ".actualizacion_lista"
PIP_CACHE = os.path.join(DATA_DIR, "pip-cache")


def hay_otra_ventana_abierta():
    """True si ya hay otra ventana de la app abierta (usa un «mutex» de Windows con nombre)."""
    global _MUTEX
    try:
        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        _MUTEX = kernel32.CreateMutexW(None, False, "Local\\Clipbag")
        return ctypes.get_last_error() == 183  # ERROR_ALREADY_EXISTS
    except Exception:
        return False


_MUTEX = None
OTRA_VENTANA = hay_otra_ventana_abierta()


def aplicar_actualizacion_pendiente():
    """Antes de cargar nada: si hay una actualización ya probada, la pone en su lugar.

    Windows no deja reemplazar archivos que la app está usando, por eso la actualización
    se descarga aparte y se cambia aquí, al abrir. Si algo falla, se queda la que funciona.
    Si hay otra ventana de la app abierta, espera a la próxima vez para no mezclar versiones.
    """
    if OTRA_VENTANA:
        return False
    shutil.rmtree(LIB_OLD, ignore_errors=True)
    if not os.path.isdir(LIB_NEW):
        return False
    if not os.path.exists(os.path.join(LIB_NEW, MARCA_LISTA)):
        try:  # descarga a medias de hace rato (se cerró la app a mitad): se descarta
            import time
            if time.time() - os.path.getmtime(LIB_NEW) > 3600:
                shutil.rmtree(LIB_NEW, ignore_errors=True)
        except OSError:
            pass
        return False
    return cambiar_librerias()


def cambiar_librerias():
    """Pone «librerias_nuevas» (ya probada) en lugar de «librerias». True si se cambió.
    Solo se puede si esta ventana todavía no cargó nada de «librerias» (ver librerias_en_uso)."""
    if not os.path.exists(os.path.join(LIB_NEW, MARCA_LISTA)):
        return False
    shutil.rmtree(LIB_OLD, ignore_errors=True)
    try:
        if os.path.isdir(LIB_DIR):
            os.replace(LIB_DIR, LIB_OLD)
    except OSError:
        return False  # alguien la está usando: se intenta la próxima vez
    try:
        os.replace(LIB_NEW, LIB_DIR)
    except OSError:
        if os.path.isdir(LIB_OLD) and not os.path.isdir(LIB_DIR):
            os.replace(LIB_OLD, LIB_DIR)
        return False
    try:
        os.remove(os.path.join(LIB_DIR, MARCA_LISTA))
    except OSError:
        pass
    shutil.rmtree(LIB_OLD, ignore_errors=True)
    import importlib
    importlib.invalidate_caches()  # que Python vea los archivos nuevos
    return True


def librerias_en_uso():
    """True si esta ventana ya cargó algo de «librerias» (Windows tiene esos archivos tomados)."""
    raiz = os.path.normcase(os.path.join(LIB_DIR, ""))
    for modulo in list(sys.modules.values()):
        archivo = getattr(modulo, "__file__", None)
        if archivo and os.path.normcase(os.path.abspath(archivo)).startswith(raiz):
            return True
    return False


ACTUALIZACION_APLICADA = aplicar_actualizacion_pendiente()
sys.path.insert(0, LIB_DIR)
# piezas del reproductor (portadas, etiquetas, japonés): van aparte para que la actualización
# automática de «librerias» nunca las toque ni quede bloqueada por ellas
COMP_DIR = os.path.join(APP_DIR, "complementos")
sys.path.insert(0, COMP_DIR)
sys.path.append(APP_DIR)  # reproductor.py y reproductor_ventana.py
os.environ["DENO_DIR"] = os.path.join(DATA_DIR, "deno")  # caché de Deno dentro de la app
CONFIG_PATH = os.path.join(APP_DIR, "config.json")
ICON_PATH = os.path.join(APP_DIR, "icono.ico")
ARCHIVE_NAME = "descargadas.txt"
SPOTIFY_ARCHIVE_NAME = "spotify_descargadas.txt"
NO_WINDOW = 0x08000000
CURRENT = {"proc": None}  # proceso de spotDL en curso, para poder cancelarlo


def known_folder(folder_id, fallback):
    """Ruta real de una carpeta de Windows (Música, Videos), aunque esté movida."""
    try:
        from ctypes import wintypes

        class GUID(ctypes.Structure):
            _fields_ = [("Data1", wintypes.DWORD), ("Data2", wintypes.WORD),
                        ("Data3", wintypes.WORD), ("Data4", ctypes.c_ubyte * 8)]

        u = uuid.UUID(folder_id)
        guid = GUID(u.time_low, u.time_mid, u.time_hi_version,
                    (ctypes.c_ubyte * 8).from_buffer_copy(u.bytes[8:]))
        path = ctypes.c_wchar_p()
        if ctypes.windll.shell32.SHGetKnownFolderPath(
                ctypes.byref(guid), 0, None, ctypes.byref(path)) == 0:
            result = path.value
            ctypes.windll.ole32.CoTaskMemFree(ctypes.cast(path, ctypes.c_void_p))
            return result
    except Exception:
        pass
    return fallback


HOME = os.path.expanduser("~")
MUSIC_ROOT = known_folder("4BD8D571-6D19-48D3-BE97-422220080E43", os.path.join(HOME, "Music"))
VIDEOS_ROOT = known_folder("18989B1D-99B5-455B-841C-AB7C74E4DDFC", os.path.join(HOME, "Videos"))
DEFAULT_MUSIC = os.path.join(MUSIC_ROOT, "YT MP3")
DEFAULT_AUDIOS = os.path.join(MUSIC_ROOT, "YT Audios")   # «Solo el audio» de videos
DEFAULT_VIDEOS = os.path.join(VIDEOS_ROOT, "YT Videos")

MUSIC_FORMATS = {
    "mp3": "MP3 a 320 kbps: la máxima calidad en MP3, se reproduce en todo",
    "original": "Audio original sin recodificar (Opus o M4A): máxima fidelidad",
}
VIDEO_FORMATS = {
    "video": "MKV: la mejor imagen y sonido posibles, ideal para la computadora",
    "video_mp4": "MP4: compatible con todo (TV, celular, WhatsApp); llega hasta 1080p",
    "audio": "Solo el audio (MP3): para ASMR, podcasts o música de un video. "
             "Va a Música\\YT Audios",
}
VIDEO_QUALITIES = [("max", "Máxima"), ("2160", "4K"), ("1440", "1440p"), ("1080", "1080p"),
                   ("720", "720p"), ("480", "480p"), ("360", "360p")]
WORKING_TEXT = {
    "mp3": "Convirtiendo a MP3 320",
    "original": "Guardando el audio",
    "video": "Uniendo video y audio",
    "video_mp4": "Uniendo video y audio",
}

THEMES = {  # los mismos colores que la app del celular
    "claro": dict(bg="#f6f6f7", surface="#ffffff", text="#18181b", muted="#63636b",
                  border="#e2e2e6", hover="#ededf0", seg="#ececef", accent="#e11d48",
                  accent_hover="#be123c", accent_text="#ffffff", ok="#1a7f37", bad="#c62828"),
    "oscuro": dict(bg="#0d0d0f", surface="#18181b", text="#f4f4f5", muted="#a1a1aa",
                   border="#2a2a2f", hover="#26262b", seg="#222226", accent="#f43f5e",
                   accent_hover="#e11d48", accent_text="#ffffff", ok="#3fb950", bad="#ff6b6b"),
}


# ----------------------------------------------------------------- utilidades
def find_ffmpeg():
    """Carpeta que contiene ffmpeg.exe y ffprobe.exe, o None."""
    bundled = os.path.join(TOOLS_DIR, "ffmpeg")
    if os.path.exists(os.path.join(bundled, "ffmpeg.exe")):
        return bundled
    on_path = shutil.which("ffmpeg")
    return os.path.dirname(on_path) if on_path else None


def find_deno():
    """Ruta de deno.exe (lo usa yt-dlp para leer YouTube), o None."""
    bundled = os.path.join(TOOLS_DIR, "deno", "deno.exe")
    if os.path.exists(bundled):
        return bundled
    return shutil.which("deno")


def extract_urls(text):
    """Links únicos, en orden. Acepta links sin https:// si son de YouTube o Spotify."""
    urls = []
    for token in text.split():
        token = token.strip("<>\"'(),;")
        if token.lower().startswith(("http://", "https://", "spotify:")):
            url = token
        elif "youtu" in token.lower() or "spotify.com" in token.lower():
            url = "https://" + token
        else:
            continue
        # Vimeo ya no deja leer «vimeo.com/123» sin cuenta, pero sí su reproductor
        vimeo = re.match(r"^https?://(?:www\.)?vimeo\.com/(\d+)/?(?:[?#].*)?$", url, re.I)
        if vimeo:
            url = f"https://player.vimeo.com/video/{vimeo.group(1)}"
        if url not in urls:
            urls.append(url)
    return urls


def is_spotify(url):
    return "spotify.com/" in url.lower() or url.lower().startswith("spotify:")


def python_console():
    """python.exe (no pythonw) para correr spotDL y pip sin ventana pero con salida legible."""
    candidate = os.path.join(os.path.dirname(sys.executable), "python.exe")
    return candidate if os.path.exists(candidate) else sys.executable


def kill_current_proc():
    proc = CURRENT.get("proc")
    if proc and proc.poll() is None:
        subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"],
                       capture_output=True, creationflags=NO_WINDOW)


def versiones_instaladas(carpeta):
    versiones = {}
    if os.path.isdir(carpeta):
        for nombre in os.listdir(carpeta):
            if nombre.endswith(".dist-info"):
                paquete, _, version = nombre[:-len(".dist-info")].rpartition("-")
                versiones[paquete.lower().replace("_", "-")] = version
    return versiones


def paquetes_incompletos(carpeta):
    """Paquetes a los que les falta algún archivo (por ejemplo, tras una actualización a medias)."""
    rotos = []
    if not os.path.isdir(carpeta):
        return ["librerias"]
    for nombre in os.listdir(carpeta):
        if not nombre.endswith(".dist-info"):
            continue
        try:
            with open(os.path.join(carpeta, nombre, "RECORD"), encoding="utf-8") as f:
                rutas = [linea.split(",")[0] for linea in f.read().splitlines()]
        except OSError:
            continue
        for ruta in rutas:
            if not ruta or ruta.startswith("..") or ".dist-info/" in ruta or "__pycache__" in ruta:
                continue
            if not os.path.exists(os.path.join(carpeta, ruta)):
                rotos.append(nombre[:-len(".dist-info")])
                break
    return rotos


def ultima_version_pypi(paquete):
    import urllib.request
    with urllib.request.urlopen(f"https://pypi.org/pypi/{paquete}/json", timeout=20) as r:
        return json.load(r)["info"]["version"]


def preparar_actualizacion(automatica=False):
    """Descarga yt-dlp y spotDL nuevos en «librerias_nuevas» y comprueba que arrancan.

    Devuelve (estado, mensaje); estado es «al_dia», «lista» o «error».
    automatica: la revisión que se hace sola al abrir la app (sin internet, no insiste).
    """
    if os.path.exists(os.path.join(LIB_NEW, MARCA_LISTA)):
        return "lista", ("Ya hay una actualización descargada y probada. Cierra y vuelve a "
                         "abrir la app para empezar a usarla.")
    rotos = paquetes_incompletos(LIB_DIR)
    if not rotos:
        try:
            nuevas = {p: ultima_version_pypi(p) for p in ("yt-dlp", "spotdl")}
        except Exception:
            if automatica:
                return "error", "No pude buscar actualizaciones (¿hay internet?)."
            nuevas = None  # sin poder consultar: se intenta la descarga igual
        actuales = versiones_instaladas(LIB_DIR)
        if nuevas and all(actuales.get(p) == v for p, v in nuevas.items()):
            return "al_dia", (f"Ya tienes la versión más nueva (yt-dlp {nuevas['yt-dlp']}, "
                              f"spotDL {nuevas['spotdl']}).")

    shutil.rmtree(LIB_NEW, ignore_errors=True)
    os.makedirs(PIP_CACHE, exist_ok=True)
    env = dict(os.environ, PIP_USER="0", PYTHONNOUSERSITE="1")
    pip = subprocess.Popen(
        [python_console(), "-m", "pip", "install", "--target", LIB_NEW,
         "--no-warn-script-location", "--disable-pip-version-check", "--cache-dir", PIP_CACHE,
         "spotdl", "yt-dlp[default]"],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8",
        errors="replace", creationflags=NO_WINDOW, env=env)
    CURRENT["pip"] = pip  # para detenerlo si se cierra la app a mitad
    try:
        salida, errores = pip.communicate(timeout=1800)
    except subprocess.TimeoutExpired:
        pip.kill()
        salida, errores = pip.communicate()
    finally:
        CURRENT["pip"] = None
    r = subprocess.CompletedProcess(pip.args, pip.returncode, salida, errores)
    if r.returncode != 0:
        shutil.rmtree(LIB_NEW, ignore_errors=True)
        lineas = [l for l in (r.stdout + "\n" + r.stderr).splitlines()
                  if l.strip() and not l.startswith("[notice]")]
        errores = [l for l in lineas if "error" in l.lower()]
        return "error", ("\n".join((errores or lineas)[-4:]) or "pip terminó con un error.") + \
            "\n\nRevisa tu conexión a internet e intenta de nuevo."

    prueba = subprocess.run(
        [python_console(), "-c",
         "import sys; sys.path.insert(0, sys.argv[1]); import yt_dlp, spotdl; "
         "print(yt_dlp.version.__version__)", LIB_NEW],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
        creationflags=NO_WINDOW, timeout=300, env=env)
    if prueba.returncode != 0:
        shutil.rmtree(LIB_NEW, ignore_errors=True)
        detalle = (prueba.stderr.strip().splitlines() or [""])[-1]
        return "error", f"La versión nueva no arrancó, así que dejé la que ya tenías.\n{detalle}"
    with open(os.path.join(LIB_NEW, MARCA_LISTA), "w", encoding="utf-8") as f:
        f.write("ok")
    que = "Reparé las piezas dañadas y descargué" if rotos else "Descargué"
    return "lista", (f"{que} la versión nueva (yt-dlp {prueba.stdout.strip()}). "
                     "Cierra y vuelve a abrir la app para empezar a usarla.")


def es_mas_nueva(nueva, actual):
    """«1.10» es más nueva que «1.9»."""
    def partes(v):
        return [int(x) if x.isdigit() else 0 for x in re.split(r"[.\-]", v)]
    a, b = partes(nueva), partes(actual)
    n = max(len(a), len(b))
    return a + [0] * (n - len(a)) > b + [0] * (n - len(b))


def buscar_version_nueva():
    """(versión, página de descarga) si en GitHub hay una versión de la app de PC más nueva."""
    import urllib.request
    req = urllib.request.Request(f"https://api.github.com/repos/{REPO}/releases/latest",
                                 headers={"Accept": "application/vnd.github+json",
                                          "User-Agent": APP_NAME})
    with urllib.request.urlopen(req, timeout=15) as r:
        datos = json.load(r)
    version = (datos.get("tag_name") or "").lstrip("vV").strip()
    tiene_pc = any((a.get("name") or "").lower().startswith("clipbag-pc")
                   for a in datos.get("assets") or [])
    if version and tiene_pc and es_mas_nueva(version, APP_VERSION):
        return version, datos.get("html_url") or f"https://github.com/{REPO}/releases/latest"
    return None


def load_config():
    try:
        with open(CONFIG_PATH, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def save_config(cfg):
    try:
        with open(CONFIG_PATH, "w", encoding="utf-8") as f:
            json.dump(cfg, f, ensure_ascii=False, indent=2)
    except OSError:
        pass


def human_speed(bps):
    if not bps:
        return ""
    if bps >= 1024 * 1024:
        return f"{bps / 1024 / 1024:.1f} MB/s"
    return f"{bps / 1024:.0f} KB/s"


def windows_prefers_dark():
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER,
                            r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize") as k:
            return winreg.QueryValueEx(k, "AppsUseLightTheme")[0] == 0
    except OSError:
        return False


def work_area(root):
    """Zona útil de la pantalla principal (sin la barra de tareas): x, y, ancho, alto."""
    try:
        from ctypes import wintypes
        rect = wintypes.RECT()
        if ctypes.windll.user32.SystemParametersInfoW(48, 0, ctypes.byref(rect), 0):
            return rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top
    except Exception:
        pass
    return 0, 0, root.winfo_screenwidth(), root.winfo_screenheight()


def set_dark_titlebar(root, dark):
    """Barra de título oscura o clara (Windows 10/11)."""
    try:
        root.update_idletasks()
        hwnd = ctypes.windll.user32.GetParent(root.winfo_id())
        value = ctypes.c_int(1 if dark else 0)
        for attribute in (20, 19):
            if ctypes.windll.dwmapi.DwmSetWindowAttribute(
                    hwnd, attribute, ctypes.byref(value), ctypes.sizeof(value)) == 0:
                break
        w, h = root.winfo_width(), root.winfo_height()
        if w > 1:  # pequeño ajuste para que Windows repinte la barra
            root.geometry(f"{w + 1}x{h}")
            root.update_idletasks()
            root.geometry(f"{w}x{h}")
    except Exception:
        pass


# ------------------------------------------------------------ descarga (hilo)
ERRORES_CONOCIDOS = [  # (texto que pone yt-dlp, explicación en español)
    ("confirm you're not a bot", "YouTube pidió comprobar que no eres un robot. Espera unos "
                                 "minutos y vuelve a intentar."),
    ("confirm you’re not a bot", "YouTube pidió comprobar que no eres un robot. Espera unos "
                                 "minutos y vuelve a intentar."),
    ("confirm your age", "tiene restricción de edad y YouTube no deja bajarlo sin iniciar sesión."),
    ("private video", "es un video privado."),
    ("members-only", "es solo para miembros del canal."),
    ("join this channel", "es solo para miembros del canal."),
    ("not available in your country", "no está disponible en tu país."),
    ("geo restrict", "no está disponible en tu país."),
    ("live event will begin", "es un directo o estreno que todavía no empieza."),
    ("premieres in", "es un estreno que todavía no empieza."),
    ("video unavailable", "este video no está disponible (lo borraron o es privado)."),
    ("this video is unavailable", "este video no está disponible (lo borraron o es privado)."),
    ("this video is not available", "este video no está disponible (lo borraron o es privado)."),
    ("has been removed", "este video ya no existe."),
    ("unsupported url", "este link no es de un sitio compatible o no lleva a un video."),
    ("http error 404", "esa página no existe (error 404). Revisa que el link esté completo."),
    ("http error 403", "el sitio no dejó bajarlo (error 403). Ve a Ajustes → «Buscar actualización» "
                       "y vuelve a intentar."),
    ("only works when logged-in", "este sitio pide iniciar sesión para bajar este video."),
    ("authentication is required", "este sitio pide iniciar sesión para bajar este video."),
    ("login required", "este sitio pide iniciar sesión para bajar este video."),
    ("empty media response", "este sitio pide iniciar sesión para bajar este video."),
    ("ip address is blocked", "el sitio bloqueó este video para tu país o región."),
    ("no video could be found", "esa publicación no tiene video."),
    ("does not exist", "ese video no existe. Revisa el link."),
    ("getaddrinfo failed", "no hay conexión a internet."),
    ("failed to resolve", "no hay conexión a internet."),
    ("timed out", "la página tardó demasiado en responder. Revisa tu internet."),
    ("drm protected", "este video tiene protección anticopia (DRM) y no se puede bajar."),
    ("requested format is not available", "no encontré un formato que se pueda bajar. Pulsa "
                                          "Ajustes → «Buscar actualización» y vuelve a intentar."),
    ("no video formats found", "no encontré un formato que se pueda bajar. Pulsa "
                               "Ajustes → «Buscar actualización» y vuelve a intentar."),
]


def error_amigable(msg):
    """Convierte un error de yt-dlp en una frase clara. Si no se conoce, lo deja tal cual."""
    msg = str(msg).replace("ERROR: ", "").strip()
    bajo = msg.lower()
    for clave, explicacion in ERRORES_CONOCIDOS:
        if clave in bajo:
            quien = re.match(r"^\[[^\]]+\] ([^:]+):", msg)  # «[youtube] abc123: …»
            return f"{quien.group(1)}: {explicacion}" if quien else explicacion[0].upper() + \
                explicacion[1:]
    return msg


class QueueLogger:
    """Recibe los mensajes de yt-dlp y pasa a la ventana solo los útiles."""

    def __init__(self, q):
        self.q = q

    def debug(self, msg):
        if msg.startswith("[debug] "):
            return
        if "has already been recorded in the archive" in msg:
            video_id = msg.replace("[download]", "").replace(
                "has already been recorded in the archive", "").strip(" :")
            self.q.put(("skip", f"video {video_id}"))

    def info(self, msg):
        self.debug(msg)

    def warning(self, msg):
        if "JavaScript runtime" in msg or "js-runtimes" in msg:
            self.q.put(("jswarn",))
        elif ("Falling back" in msg or "nsig" in msg or "Unknown codec" in msg
              or "unavailable videos are hidden" in msg):
            return
        else:
            self.q.put(("log", "Aviso: " + msg.replace("WARNING: ", "")))

    def error(self, msg):
        self.q.put(("error", error_amigable(msg)))


def video_selector(fmt, quality):
    """Regla de yt-dlp para elegir el video. quality: 'max' o altura máxima ('1080')."""
    cap = "" if quality in (None, "", "max") else f"[height<={int(quality)}]"
    if fmt == "video_mp4":  # H.264 + AAC; si no hay, lo mejor que exista dentro del límite
        # YouTube llama al H.264 «avc1» y al AAC «mp4a»; TikTok y otros, «h264» y «aac»
        h264, aac = "[vcodec~='^(avc|h264)']", "[acodec~='^(mp4a|aac)']"
        rules = [f"bv*{h264}{cap}+ba{aac}", f"b{h264}{cap}", f"bv*{h264}{cap}+ba",
                 f"bv*{cap}+ba", f"b{cap}"]
    else:                   # la mejor imagen y el mejor audio dentro del límite
        rules = [f"bv*{cap}+ba", f"b{cap}"]
    if cap:                 # si el video no tiene nada tan bajo, lo más cercano que haya
        rules += ["wv*+ba", "w"]
    return "/".join(rules)


def build_argv(out, fmt, whole_list, skip_repeated, ffmpeg_dir, quality=None):
    if fmt == "video":          # la mejor imagen y el mejor audio que haya, unidos en MKV
        argv = ["-f", video_selector(fmt, quality), "--merge-output-format", "mkv",
                "--remux-video", "mkv",  # si el sitio da un solo archivo, también queda en MKV
                "--embed-chapters", "-N", "4"]
    elif fmt == "video_mp4":    # H.264 + AAC: se reproduce en cualquier aparato
        argv = ["-f", video_selector(fmt, quality), "--merge-output-format", "mp4",
                "--remux-video", "mp4",
                "--embed-chapters", "-N", "4"]
    elif fmt == "mp3":
        argv = ["-f", "bestaudio/best", "-x", "--audio-format", "mp3",
                "--audio-quality", "320K"]
    else:                       # audio original, sin recodificar
        argv = ["-f", "bestaudio/best", "-x", "--audio-format", "best"]
    argv += [
        "--embed-metadata",              # título, artista, fecha
        "--embed-thumbnail",             # portada
        "--convert-thumbnails", "jpg",
        "-o", os.path.join(out, "%(title)s.%(ext)s"),
        "--ffmpeg-location", ffmpeg_dir,
        "--ignore-errors",               # si uno falla, sigue con los demás
        "--retries", "10",
        "--fragment-retries", "10",
        "--cache-dir", os.path.join(DATA_DIR, "cache"),
        "--yes-playlist" if whole_list else "--no-playlist",
    ]
    if skip_repeated:
        argv += ["--download-archive", os.path.join(out, ARCHIVE_NAME)]
    deno = find_deno()
    if deno:
        argv += ["--js-runtimes", f"deno:{deno}"]
    return argv


BOX_CHARS = "│└┌├─╭╰╮╯┃━┏┗┓┛"


def spotdl_cmd(*args):
    """Orden para abrir spotDL (con el arreglo de velocidad de spotdl_rapido.py)."""
    rapido = os.path.join(TOOLS_DIR, "spotdl_rapido.py")
    start = [rapido] if os.path.exists(rapido) else ["-m", "spotdl"]
    return [python_console(), *start, *args]


def spotdl_env():
    os.makedirs(DATA_DIR, exist_ok=True)
    return dict(os.environ, PYTHONIOENCODING="utf-8", COLUMNS="1000",
                NO_COLOR="1", TERM="dumb", PYTHONPATH=LIB_DIR,
                # spotDL guarda su configuración en la carpeta "home": la apuntamos a la app
                USERPROFILE=DATA_DIR, HOME=DATA_DIR)


def run_spotify(url, out, fmt, skip_repeated, ffmpeg_dir, q, cancel, renames=None):
    """Descarga un link de Spotify con spotDL: lee los datos en Spotify y baja
    el audio equivalente de YouTube Music."""
    args = spotdl_cmd("download", url) + [
            "--output", os.path.join(out, "{artist} - {title}.{output-ext}"),
            "--ffmpeg", os.path.join(ffmpeg_dir, "ffmpeg.exe"),
            # letras: «synced» (lrclib) es la que hoy encuentra letras; Genius de respaldo
            "--lyrics", "synced", "genius",
            "--simple-tui", "--print-errors", "--headless"]
    if fmt == "mp3":
        args += ["--format", "mp3", "--bitrate", "320k"]
    else:
        args += ["--format", "opus", "--bitrate", "disable"]
    if skip_repeated:
        args += ["--overwrite", "skip",
                 "--archive", os.path.join(out, SPOTIFY_ARCHIVE_NAME)]
    else:
        args += ["--overwrite", "force"]
    deno = find_deno()
    if deno:  # entre comillas y con / porque la ruta tiene espacios
        args += ["--yt-dlp-args", f'--js-runtimes "deno:{deno.replace(os.sep, "/")}"']

    env = spotdl_env()
    import time
    inicio = time.time()  # para reconocer los archivos que baje esta vez
    try:
        proc = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, encoding="utf-8", errors="replace",
                                creationflags=NO_WINDOW, env=env, cwd=out)
    except OSError as e:
        q.put(("error", f"No se pudo iniciar spotDL: {e}"))
        return
    CURRENT["proc"] = proc

    downloaded, total, not_found, failed = 0, None, [], {}
    for raw in proc.stdout:
        line = raw.strip()
        if not line or line[0] in BOX_CHARS:
            continue
        song_error = re.match(r"^(https://open\.spotify\.com/\S+) - (\w+): (.*)$", line)
        if line.startswith('Downloaded "'):
            downloaded += 1
            ext = "mp3" if fmt == "mp3" else "opus"
            display = line[len('Downloaded "'):].split('":')[0]
            nuevo = (renames or {}).get("sp:" + display)
            final = None
            if nuevo:
                try:
                    final = renombrar_cancion_spotify(out, display, ext, nuevo, inicio)
                except OSError:
                    final = None
            nombre = final or (display + "." + ext)
            q.put(("done", nombre, os.path.join(out, nombre)))
        elif "No results found for song:" in line:
            not_found.append(line.split("No results found for song:", 1)[1].strip())
        elif song_error:  # una canción que falló (spotDL las lista al final)
            failed[song_error.group(1)] = song_error.group(3)
        elif re.match(r"^\d+/\d+ complete", line):
            done, of = line.split()[0].split("/")
            q.put(("spotify_progress", int(done), int(of)))
        elif re.match(r"^Found \d+ songs", line):
            total = int(line.split()[1])
            q.put(("log", "Spotify: " + line.replace("Found", "encontré", 1)
                   .replace("songs in", "canciones en")))
        elif line.endswith(": Downloading"):
            q.put(("spotify_now", line[:-len(": Downloading")]))
    proc.wait()
    CURRENT["proc"] = None
    if cancel.is_set():
        return

    not_found = list(dict.fromkeys(not_found))
    for song in not_found:
        q.put(("error", f"No encontré en YouTube: {song}"))
    for song_url, reason in failed.items():
        q.put(("error", f"No se pudo bajar {song_url} ({reason[:150]})"))
    if proc.returncode != 0 and not downloaded:
        q.put(("error", "No se pudo leer este link de Spotify. Revisa que esté bien "
                        f"copiado y que sea público: {url}"))
        return
    # las que ya estaban en la carpeta: spotDL las salta sin avisar
    skipped = (total or 1) - downloaded - len(not_found) - len(failed)
    if skip_repeated and skipped > 0:
        q.put(("skip_many", skipped))


def rename_args(renames):
    """Opciones de yt-dlp que cambian el título (y con él el nombre del archivo) de los videos
    renombrados en la vista previa. Funciona por id, también dentro de listas:
    junta «id|título», cambia solo los ids elegidos (marcados con ✎) y vuelve a separar."""
    ids = {k[3:]: v for k, v in (renames or {}).items() if k.startswith("id:")}
    if not ids:
        return []
    args = ["--parse-metadata", "%(id)s|%(title)s:%(renombre)s"]
    for vid, nombre in ids.items():
        args += ["--replace-in-metadata", "renombre", "^" + re.escape(vid) + r"\|.*$",
                 (vid + "|✎" + nombre).replace("\\", "\\\\")]
    # en YouTube Music el título que se guarda dentro del archivo sale de «track»
    return args + ["--parse-metadata", r"renombre:^[^|]*\|✎(?P<title>.+)$",
                   "--parse-metadata", r"renombre:^[^|]*\|✎(?P<track>.+)$"]


def renombrar_cancion_spotify(out, display, ext, nuevo, desde):
    """spotDL guarda «Artista - Título.ext». Si en la vista previa se eligió otro nombre,
    renombra el archivo y cambia el título guardado dentro de él. Devuelve el nombre final."""
    def norma(texto):
        return re.sub(r"\W+", "", texto).lower()
    objetivo = norma(display)
    for f in os.listdir(out):
        ruta = os.path.join(out, f)
        if (f.lower().endswith("." + ext) and norma(os.path.splitext(f)[0]) == objetivo
                and os.path.getmtime(ruta) >= desde - 5):
            break
    else:
        return None
    limpio = re.sub(r'[<>:"/\\|?*]', "_", nuevo).strip(" .") or "cancion"
    destino, n = os.path.join(out, f"{limpio}.{ext}"), 2
    while os.path.exists(destino) and os.path.normcase(destino) != os.path.normcase(ruta):
        destino, n = os.path.join(out, f"{limpio} ({n}).{ext}"), n + 1
    os.replace(ruta, destino)
    try:
        import mutagen
        artista = display.split(" - ", 1)[0]
        titulo = nuevo[len(artista) + 3:] if nuevo.startswith(artista + " - ") else nuevo
        audio = mutagen.File(destino, easy=True)
        if audio is not None:
            audio["title"] = [titulo]
            audio.save()
    except Exception:
        pass  # el archivo ya tiene el nombre nuevo; el título interno queda como estaba
    return os.path.basename(destino)


def run_downloads(urls, out, fmt, whole_list, skip_repeated, ffmpeg_dir, q, cancel,
                  quality=None, renames=None):
    """Descarga todos los links. Se comunica con la ventana solo por la cola q."""
    cancelled = False
    try:
        import yt_dlp
        from yt_dlp.utils import DownloadCancelled
    except Exception as e:  # yt-dlp no instalado o roto
        q.put(("error", f"No se pudo cargar yt-dlp: {e}"))
        q.put(("finish", False))
        return
    is_video = fmt.startswith("video")

    def progress_hook(d):
        if cancel.is_set():
            raise DownloadCancelled("Cancelado por el usuario")
        info = d.get("info_dict") or {}
        title = info.get("title") or "…"
        index, total = info.get("playlist_index"), info.get("n_entries")
        part = ""
        if is_video:
            part = "audio" if info.get("vcodec") in (None, "none") else "imagen"
        if d.get("status") == "downloading":
            size = d.get("total_bytes") or d.get("total_bytes_estimate")
            done = d.get("downloaded_bytes") or 0
            pct = done * 100 / size if size else None
            q.put(("progress", title, pct, d.get("speed"), index, total, part))
        elif d.get("status") == "finished":
            q.put(("working", title, fmt))

    def postprocessor_hook(d):
        if d.get("status") == "finished" and d.get("postprocessor") == "MoveFiles":
            info = d.get("info_dict") or {}
            ruta = info.get("filepath")
            if skip_repeated and ruta and info.get("id") and info.get("extractor_key"):
                try:  # para que «Eliminar» del reproductor también quite la marca de «ya lo bajé»
                    import reproductor
                    reproductor.guardar_origen(ruta, os.path.join(out, ARCHIVE_NAME),
                                               f"{info['extractor_key'].lower()} {info['id']}")
                except Exception:
                    pass
            q.put(("done", info.get("title") or "Archivo", ruta))

    try:
        _, _, _, ydl_opts = yt_dlp.parse_options(
            build_argv(out, fmt, whole_list, skip_repeated, ffmpeg_dir, quality)
            + rename_args(renames))
    except Exception as e:
        q.put(("error", f"Opciones inválidas: {e}"))
        q.put(("finish", False))
        return

    ydl_opts.update({
        "logger": QueueLogger(q),
        "progress_hooks": [progress_hook],
        "postprocessor_hooks": [postprocessor_hook],
        "noprogress": True,
        "consoletitle": False,
    })

    for i, url in enumerate(urls, 1):
        if cancel.is_set():
            cancelled = True
            break
        q.put(("link", i, len(urls), url))
        if is_spotify(url):
            run_spotify(url, out, fmt, skip_repeated, ffmpeg_dir, q, cancel, renames)
            if cancel.is_set():
                cancelled = True
                break
            continue
        before = set(os.listdir(out))
        try:
            with yt_dlp.YoutubeDL(ydl_opts) as ydl:
                ydl.download([url])
        except DownloadCancelled:
            cancelled = True
        except Exception as e:
            q.put(("error", f"{url}: {error_amigable(e)}"))
        clean_leftovers(out, before)
        if cancelled:
            break
    q.put(("finish", cancelled))


LEFTOVER_EXTS = (".part", ".ytdl", ".temp", ".jpg", ".jpeg", ".webp", ".png")


def clean_leftovers(out, before):
    """Borra lo que quedó a medias de una descarga que falló o se canceló: partes sin
    terminar y portadas sueltas (la portada se baja antes que el video)."""
    try:
        new = set(os.listdir(out)) - before
    except OSError:
        return
    finished = {os.path.splitext(f)[0] for f in new | before
                if not f.lower().endswith(LEFTOVER_EXTS)}
    for f in new:
        low = f.lower()
        is_part = low.endswith((".part", ".ytdl", ".temp")) or ".part-frag" in low
        is_orphan_image = low.endswith(LEFTOVER_EXTS) and not is_part and \
            os.path.splitext(f)[0] not in finished
        if is_part or is_orphan_image:
            try:
                os.remove(os.path.join(out, f))
            except OSError:
                pass


# --------------------------------------------------------------- vista previa
APPROX_VIDEO_KBPS = {"360": 600, "480": 1000, "720": 2000, "1080": 4000, "1440": 8000,
                     "2160": 14000}
CODEC_NAMES = {"av01": "AV1", "vp09": "VP9", "vp9": "VP9", "avc1": "H.264", "hev1": "H.265",
               "hvc1": "H.265"}


def format_duration(seconds):
    if not seconds:
        return "—"
    seconds = int(seconds)
    h, rest = divmod(seconds, 3600)
    m, s = divmod(rest, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"


def format_size(size):
    if not size:
        return "—"
    if size >= 1024 ** 3:
        return f"{size / 1024 ** 3:.2f} GB"
    return f"{size / 1024 ** 2:.1f} MB"


def quality_label(fmt, quality):
    if fmt == "mp3":
        return "MP3 320 kbps"
    if fmt == "original":
        return "Audio original"
    container = "MP4" if fmt == "video_mp4" else "MKV"
    if quality in (None, "", "max"):
        q = "hasta 1080p" if fmt == "video_mp4" else "Máxima"
    elif fmt == "video_mp4" and int(quality) > 1080:
        q = "1080p"
    else:
        q = dict(VIDEO_QUALITIES).get(quality, quality)
    return f"{q} · {container}"


def estimate_bytes(duration, fmt, quality):
    """Tamaño aproximado cuando YouTube no da el exacto (listas, Spotify, MP3)."""
    if not duration:
        return None
    if fmt == "mp3":
        kbps = 320
    elif fmt == "original":
        kbps = 140
    else:
        q = quality if quality in APPROX_VIDEO_KBPS else "2160"
        if fmt == "video_mp4" and int(q) > 1080:
            q = "1080"
        kbps = APPROX_VIDEO_KBPS[q] + 140
    return duration * kbps * 1000 / 8


def describe_single(info, fmt, quality):
    """Calidad y tamaño de un video ya analizado, con el formato que elegiría la descarga."""
    duration = info.get("duration")
    parts = info.get("requested_formats") or [info]
    size = sum((p.get("filesize") or p.get("filesize_approx") or 0) for p in parts) or None
    approx = any(not p.get("filesize") for p in parts)
    if fmt == "mp3":  # el MP3 final siempre va a 320 kbps
        return "MP3 320 kbps", (duration * 40000 if duration else size), True
    if fmt == "original":
        codec = (info.get("acodec") or "").split(".")[0]
        codec = {"mp4a": "AAC"}.get(codec, codec.upper() or "Audio")
        abr = info.get("abr")
        return (f"{codec} {abr:.0f} kbps" if abr else codec), size, approx
    vcodec = next((p.get("vcodec") for p in parts if p.get("vcodec") not in (None, "none")), "")
    short = vcodec.split(".")[0]
    label = f"{info.get('height')}p" if info.get("height") else "Video"
    if info.get("fps") and info["fps"] > 30:
        label += f"{info['fps']:.0f}"
    label += f" · {CODEC_NAMES.get(short, short.upper())} · " \
             f"{'MP4' if fmt == 'video_mp4' else 'MKV'}"
    if not size and duration:
        size, approx = estimate_bytes(duration, fmt, quality), True
    return label, size, approx


def read_archive(path):
    try:
        with open(path, encoding="utf-8-sig") as f:
            return {line.strip() for line in f if line.strip()}
    except OSError:
        return set()


class SilentLogger:
    def __init__(self):
        self.last_error = ""

    def debug(self, msg):
        pass

    info = warning = debug

    def error(self, msg):
        self.last_error = msg.replace("ERROR: ", "")


def preview_spotify(url, fmt, sp_archive, q, ffmpeg_dir):
    """Lista las canciones de un link de Spotify sin bajarlas (spotDL «save»)."""
    save = os.path.join(DATA_DIR, "vista_previa.spotdl")
    songs = None
    try:
        subprocess.run(spotdl_cmd("save", url) + ["--save-file", save,
                        "--ffmpeg", os.path.join(ffmpeg_dir or "", "ffmpeg.exe"),
                        "--headless", "--simple-tui"],
                       capture_output=True, text=True, encoding="utf-8", errors="replace",
                       creationflags=NO_WINDOW, env=spotdl_env(), cwd=DATA_DIR, timeout=900)
        with open(save, encoding="utf-8") as f:
            songs = json.load(f)
    except Exception:
        pass
    finally:
        try:
            os.remove(save)
        except OSError:
            pass
    if not songs:
        q.put(("pv_error", url, "No se pudo leer este link de Spotify. Revisa que esté bien "
                                "copiado y que sea público."))
        return
    sp_fmt = fmt if fmt in ("mp3", "original") else "mp3"
    if len(songs) > 1:
        q.put(("pv_group", songs[0].get("list_name") or "Spotify", len(songs)))
    for s in songs:
        duration = s.get("duration")
        title = f"{s.get('artist') or ''} - {s.get('name') or ''}".strip(" -")
        q.put(("pv_item", {"title": title or s.get("url"), "duration": duration,
                           "key": "sp:" + (title or s.get("url") or ""),
                           "quality": quality_label(sp_fmt, None) + " · Spotify",
                           "size": estimate_bytes(duration, sp_fmt, None), "approx": True,
                           "have": s.get("url") in sp_archive}))


def run_preview(urls, out, fmt, quality, whole_list, skip_repeated, ffmpeg_dir, q, stop):
    """Revisa los links sin bajar nada y manda a la ventana lo que encontró."""
    try:
        import yt_dlp
        _, _, _, opts = yt_dlp.parse_options(
            build_argv(out, fmt, whole_list, False, ffmpeg_dir or "", quality))
    except Exception as e:
        q.put(("pv_error", "", f"No se pudo cargar yt-dlp: {e}"))
        q.put(("pv_done",))
        return
    archive = read_archive(os.path.join(out, ARCHIVE_NAME)) if skip_repeated else set()
    sp_archive = read_archive(os.path.join(out, SPOTIFY_ARCHIVE_NAME)) if skip_repeated else set()
    logger = SilentLogger()
    opts.update({"logger": logger, "skip_download": True, "noprogress": True,
                 "consoletitle": False, "extract_flat": "in_playlist"})

    for i, url in enumerate(urls, 1):
        if stop.is_set():
            return
        q.put(("pv_status", i, len(urls)))
        if is_spotify(url):
            preview_spotify(url, fmt, sp_archive, q, ffmpeg_dir)
            continue
        logger.last_error = ""
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(url, download=False)
        except Exception as e:
            info, logger.last_error = None, logger.last_error or str(e)
        if stop.is_set():
            return
        if not info:
            q.put(("pv_error", url, error_amigable(logger.last_error or "No se pudo leer este link.")))
            continue
        if info.get("_type") == "playlist":
            entries = [e for e in (info.get("entries") or []) if e]
            q.put(("pv_group", info.get("title") or "Lista de reproducción", len(entries)))
            for e in entries:
                duration = e.get("duration")
                q.put(("pv_item", {"title": e.get("title") or e.get("id") or "—",
                                   "key": f"id:{e.get('id')}" if e.get("id") else None,
                                   "duration": duration, "quality": quality_label(fmt, quality),
                                   "size": estimate_bytes(duration, fmt, quality),
                                   "approx": True,
                                   "have": f"youtube {e.get('id')}" in archive}))
        else:
            label, size, approx = describe_single(info, fmt, quality)
            key = f"{(info.get('extractor_key') or 'youtube').lower()} {info.get('id')}"
            q.put(("pv_item", {"title": info.get("title") or url,
                               "key": f"id:{info.get('id')}" if info.get("id") else None,
                               "duration": info.get("duration"), "quality": label,
                               "size": size, "approx": approx, "have": key in archive}))
    q.put(("pv_done",))


# ------------------------------------------------------------- lista de descargas
NOVEDADES = [
    "Pantalla de descargas más limpia: menos texto y opciones a la vista.",
    "Cada canción o video aparece en una lista con su avance; al terminar, «Reproducir».",
    "Nueva sección Ajustes: carpetas, el descargador, novedades y licencias.",
]

LICENCIAS = (
    "Clipbag — GPL-3.0 (código en GitHub)\n"
    "yt-dlp — Unlicense\n"
    "spotDL — MIT\n"
    "FFmpeg — LGPL/GPL\n"
    "Python — PSF License\n"
    "mutagen — GPL-2.0\n"
    "Pillow — MIT-CMU (HPND)\n"
    "Janome (romaji) — Apache 2.0\n"
    "Letras sincronizadas — LRCLIB (lrclib.net)"
)

VIDEO_EXTS = (".mp4", ".mkv", ".webm", ".mov")


class ListaDescargas:
    """Una fila por canción o video: en qué va y, al terminar, un botón para reproducirla."""
    ACTIVAS = ("buscando", "bajando", "procesando")

    def __init__(self, app, padre):
        self.app, self.ui = app, app.ui
        ui = self.ui
        self.cv = tk.Canvas(padre, height=ui.px(190), highlightthickness=0, bd=0)
        self.cv.pack(fill="both", expand=True)
        self.dentro = ui.Marco(self.cv, fondo="surface")
        self.ventana = self.cv.create_window(0, 0, window=self.dentro, anchor="nw")
        self.dentro.bind("<Configure>", lambda e: self.cv.configure(scrollregion=self.cv.bbox("all")))
        self.cv.bind("<Configure>", lambda e: self.cv.itemconfigure(self.ventana, width=e.width))
        self._rueda_en(self.cv)
        self._rueda_en(self.dentro)
        self.filas = []

    # ----- desplazamiento con la rueda del mouse (solo sobre la lista)
    def _rueda(self, e):
        if self.dentro.winfo_height() > self.cv.winfo_height():
            self.cv.yview_scroll(int(-e.delta / 120), "units")
        return "break"

    def _rueda_en(self, w):
        w.bind("<MouseWheel>", self._rueda)
        for hijo in w.winfo_children():
            self._rueda_en(hijo)

    def tema(self, c):
        self.cv.configure(bg=c["surface"])

    @staticmethod
    def _clave(t):
        return re.sub(r"[\W_]+", " ", (t or "").lower()).strip()

    # ----- filas
    def _crear(self, titulo, fase, pct=None, detalle=None):
        ui = self.ui
        fila = ui.Marco(self.dentro, fondo="surface")
        fila.pack(fill="x", pady=(0, ui.px(8)))
        icono = ui.Etiqueta(fila, "", "fuerte", fondo="surface", width=5, anchor="center")
        icono.pack(side="left", padx=(0, ui.px(8)))
        textos = ui.Marco(fila, fondo="surface")
        textos.pack(side="left", fill="x", expand=True)
        t = ui.Etiqueta(textos, "", "fuerte", fondo="surface")
        t.pack(anchor="w", fill="x")
        sub = ui.Etiqueta(textos, "", "chico", fondo="surface")
        sub.pack(anchor="w", fill="x")
        d = {"titulo": titulo, "fase": fase, "pct": pct, "detalle": detalle, "ruta": None,
             "fila": fila, "icono": icono, "t": t, "sub": sub, "boton": None}
        self.filas.append(d)
        self._pintar(d)
        self._rueda_en(fila)
        self.app.root.after(30, lambda: self.cv.yview_moveto(1.0))
        return d

    def _pintar(self, d):
        ui = self.ui
        fase = d["fase"]
        titulo = d["titulo"] or ("No se pudo bajar" if fase == "error" else "Revisando el link…")
        d["t"].configure(text=titulo if len(titulo) <= 90 else titulo[:87] + "…")
        if fase == "bajando" and d["pct"] is not None:
            d["icono"].configure(text=f"{d['pct']:.0f}%", font=("Segoe UI Semibold", 9))
            d["icono"].color = "accent"
        else:
            nombre = {"listo": "ok", "omitido": "ok", "error": "error"}.get(fase, "descargar")
            d["icono"].configure(text=ui.glifo(nombre), font=ui.fuente_iconos(13))
            d["icono"].color = {"listo": "ok", "omitido": "muted", "error": "bad"}.get(fase, "accent")
        sub, color = {
            "buscando": ("Esto tarda unos segundos", "muted"),
            "bajando": ("Bajando" + (f" · {d['pct']:.0f} %" if d["pct"] is not None else "…")
                        + (f" · {d['detalle']}" if d["detalle"] else ""), "muted"),
            "procesando": ((d["detalle"] or "Procesando") + "…", "muted"),
            "listo": ("Listo", "ok"),
            "omitido": (d["detalle"] or "Ya lo tenías", "muted"),
            "error": (d["detalle"] or "Error", "bad"),
        }[fase]
        d["sub"].configure(text=sub, wraplength=max(200, self.cv.winfo_width() - ui.px(200)))
        d["sub"].color = color
        for w in (d["icono"], d["sub"]):
            w.tema()
        if fase == "listo" and d["ruta"] and d["boton"] is None and os.path.exists(d["ruta"]):
            d["boton"] = ui.Boton(d["fila"], "Reproducir", lambda r=d["ruta"]: self._reproducir(r),
                                  tipo="suave", icono="play", fondo="surface", alto=30)
            d["boton"].pack(side="right", before=d["t"].master)
            self._rueda_en(d["boton"])

    def _reproducir(self, ruta):
        if os.path.splitext(ruta)[1].lower() in VIDEO_EXTS:
            try:
                os.startfile(ruta)
            except OSError as e:
                self.app.aviso(f"No se pudo abrir el video: {e}", "error")
        elif not self.app.panel.reproducir_rutas([ruta]):
            self.app.aviso("No encontré el archivo.", "error")

    def _activa(self, titulo=None):
        clave = self._clave(titulo) if titulo is not None else None
        for d in reversed(self.filas):
            if d["fase"] in self.ACTIVAS and (clave is None or self._clave(d["titulo"]) == clave):
                return d
        return None

    # ----- lo que llama la ventana
    def pieza(self, titulo, fase, pct=None, velocidad=None, texto=None):
        d = self._activa(titulo)
        if d is None and titulo:
            d = next((x for x in reversed(self.filas) if x["fase"] == "buscando" and not x["titulo"]), None)
        if d is None:
            d = self._crear(titulo, fase)
        d.update(titulo=titulo or d["titulo"], fase=fase, pct=pct,
                 detalle=texto if fase == "procesando" else velocidad)
        self._pintar(d)

    def lista(self, titulo, ruta):
        d = self._activa(titulo) or self._activa()
        if d is None:
            d = self._crear(titulo, "listo")
        nombre = os.path.splitext(os.path.basename(ruta))[0] if ruta else titulo
        d.update(titulo=nombre or titulo, fase="listo", pct=100, ruta=ruta, detalle=None)
        self._pintar(d)

    def agregar(self, titulo, fase, detalle=None):
        self._crear(titulo, fase, detalle=detalle)

    def error(self, texto):
        d = self._activa()
        if d is None:
            d = self._crear("", "error")
        d.update(fase="error", detalle=texto, pct=None)
        self._pintar(d)

    def quitar_buscando(self):
        for d in [x for x in self.filas if x["fase"] == "buscando" and not x["titulo"]]:
            d["fila"].destroy()
            self.filas.remove(d)

    def cancelar(self):
        self.quitar_buscando()
        for d in self.filas:
            if d["fase"] in self.ACTIVAS:
                d.update(fase="error", detalle="Cancelado", pct=None)
                self._pintar(d)

    def limpiar(self):
        for d in self.filas:
            d["fila"].destroy()
        self.filas = []
        self.cv.yview_moveto(0)


# ------------------------------------------------------------------- ventana
SECTIONS = {
    "musica": dict(
        tab="♪  Música",
        hint="Pega links de canciones, álbumes o playlists (YouTube, Spotify, TikTok…)",
        formats=MUSIC_FORMATS,
        list_text="Si el link de una canción trae una lista, bajar la lista completa "
                  "(las de Spotify siempre bajan completas)",
        skip_text="Saltar canciones que ya bajé antes a esta carpeta",
        folder_text="Guardar música en:",
        button="Descargar música",
        default_out=DEFAULT_MUSIC,
        keys=("formato", "carpeta", "lista_completa", "saltar_repetidas"),
        default_fmt="mp3",
    ),
    "videos": dict(
        tab="▶  Videos",
        hint="Pega links de videos (YouTube, TikTok, Facebook, X…)",
        formats=VIDEO_FORMATS,
        list_text="Si el link de un video trae una lista, bajar la lista completa",
        skip_text="Saltar videos que ya bajé antes a esta carpeta",
        folder_text="Guardar videos en:",
        button="Descargar videos",
        default_out=DEFAULT_VIDEOS,
        keys=("formato_video", "carpeta_videos", "lista_completa_videos",
              "saltar_repetidos_videos"),
        default_fmt="video",
    ),
}


class App:
    def __init__(self, root):
        self.root = root
        self.q = queue.Queue()
        self.cancel = threading.Event()
        self.running = False
        self.updating = False  # «Actualizar descargador» trabajando
        self.auto_updating = False  # la revisión automática que se hace al abrir
        self.js_warned = False
        self.link_prefix = ""
        self.counts = {"ok": 0, "skip": 0, "error": 0}
        self.unexplained = 0
        self.ffmpeg = find_ffmpeg()
        self.texts = []
        self.registro = []
        self.pv = None  # ventana de vista previa abierta

        cfg = load_config()
        self.theme = cfg.get("tema") if cfg.get("tema") in THEMES else (
            "oscuro" if windows_prefers_dark() else "claro")
        self.section = cfg.get("seccion") if cfg.get("seccion") in list(SECTIONS) + ["reproductor", "ajustes"] \
            else "musica"
        self.audios_out = tk.StringVar(value=cfg.get("carpeta_audios") or DEFAULT_AUDIOS)
        # apoyo voluntario: cuántas descargas van, cuándo se recordó y si ya apoyó
        self.apoyo = {k: cfg[k] for k in ("apoyo_descargas", "apoyo_ultimo", "apoyo_hecho")
                      if k in cfg}
        self.bajados = []  # archivos que bajó la última descarga (para «Reproducir lo que bajaste»)
        self.vars = {}
        for name, spec in SECTIONS.items():
            k_fmt, k_out, k_list, k_skip = spec["keys"]
            fmt = cfg.get(k_fmt) if cfg.get(k_fmt) in spec["formats"] else spec["default_fmt"]
            quality = cfg.get("calidad_video")
            if quality not in dict(VIDEO_QUALITIES):
                quality = "max"
            self.vars[name] = {
                "quality": tk.StringVar(value=quality),
                "fmt": tk.StringVar(value=fmt),
                "out": tk.StringVar(value=cfg.get(k_out) or spec["default_out"]),
                "list": tk.BooleanVar(value=cfg.get(k_list, False)),
                "skip": tk.BooleanVar(value=cfg.get(k_skip, True)),
            }

        root.title(APP_NAME)
        scale = root.winfo_fpixels("1i") / 96
        ax, ay, aw, ah = work_area(root)  # pantalla sin la barra de tareas
        title_h = int(40 * scale)
        width = min(int(1080 * scale), aw - int(20 * scale))
        height = min(int(860 * scale), ah - title_h - int(10 * scale))
        x = ax + (aw - width) // 2
        y = ay + max(0, (ah - height - title_h) // 2)
        root.geometry(f"{width}x{height}+{x}+{y}")
        root.minsize(int(900 * scale), int(620 * scale))
        root.protocol("WM_DELETE_WINDOW", self.on_close)
        if os.path.exists(ICON_PATH):
            try:
                root.iconbitmap(default=ICON_PATH)
            except tk.TclError:
                pass

        self.style = ttk.Style()
        self.style.theme_use("clam")
        self.build()
        self.apply_theme(self.theme)
        self.show_section(self.section)
        if ACTUALIZACION_APLICADA:
            self.estado_motor.configure(text="✓ Se instaló la actualización del descargador.")
        root.after(100, self.poll)
        root.after(1500, self.auto_update)  # cada vez que se abre, busca versión nueva
        root.after(4000, self.revisar_version_app)  # y si hay una versión nueva de la app
        if not self.ffmpeg:
            messagebox.showwarning("Falta ffmpeg",
                                   "No encontré ffmpeg en la carpeta herramientas\\ffmpeg.")

    # ---------- construcción
    def build(self):
        import interfaz as ui
        ui.iniciar(self.root)
        self.ui = ui
        self.avisos = ui.Avisos(self.root)
        self.marco = ui.Marco(self.root)
        self.marco.pack(fill="both", expand=True)
        # zona de arriba: menú lateral + contenido. La barra del reproductor va debajo de todo.
        self.zona = ui.Marco(self.marco)
        self.zona.pack(side="top", fill="both", expand=True)

        # ----- menú lateral (como Spotify de escritorio)
        lateral = ui.Tarjeta(self.zona, relleno=14, color="surface", expandir=True)
        tk.Canvas.configure(lateral, width=ui.px(224))
        lateral.pack(side="left", fill="y", padx=(ui.px(12), 0), pady=ui.px(12))
        lat = lateral.cuerpo
        logo = ui.Marco(lat, fondo="surface")
        logo.pack(fill="x", pady=(ui.px(4), ui.px(18)))
        self.logo_img = None
        self.logo_lbl_img = None
        try:
            from PIL import Image, ImageTk
            img = Image.open(ICON_PATH)
            img = img.resize((ui.px(30), ui.px(30)), Image.LANCZOS)
            self.logo_img = ImageTk.PhotoImage(img)
            self.logo_lbl_img = tk.Label(logo, image=self.logo_img, bd=0)
            self.logo_lbl_img.pack(side="left", padx=(ui.px(4), ui.px(10)))
        except Exception:
            pass
        ui.Etiqueta(logo, APP_NAME, "logo", fondo="surface").pack(side="left")
        self.tab_buttons = {}
        for name, texto, icono in (("musica", "Música", "musica"), ("videos", "Videos", "video"),
                                   ("reproductor", "Reproductor", "audifonos"),
                                   ("ajustes", "Ajustes", "ajustes")):
            item = ui.ItemMenu(lat, texto, icono, lambda n=name: self.show_section(n))
            item.pack(fill="x", pady=ui.px(2))
            self.tab_buttons[name] = item

        abajo = ui.Marco(lat, fondo="surface")
        abajo.pack(side="bottom", fill="x")
        ui.Boton(abajo, "Apoyar el proyecto", self.abrir_apoyo, tipo="borde", icono="corazon",
                 fondo="surface").pack(fill="x", pady=(0, ui.px(8)))
        self.theme_btn = ui.Boton(abajo, "Modo claro", self.toggle_theme, tipo="texto",
                                  icono="sol", fondo="surface", izquierda=True)
        self.theme_btn.pack(fill="x")

        # ----- contenido
        contenido = ui.Marco(self.zona)
        contenido.pack(side="left", fill="both", expand=True,
                       padx=(ui.px(26), ui.px(24)), pady=(ui.px(20), ui.px(14)))
        self.contenido = contenido

        # progreso y registro: una tarjeta que aparece al descargar (se acomoda antes que las
        # secciones para que, si falta espacio, se encoja el cuadro de links y no esto)
        self.bottom = ui.Tarjeta(contenido, relleno=14, color="surface")
        self.progreso_visible = False
        tarjeta = self.bottom.cuerpo
        fila = ui.Marco(tarjeta, fondo="surface")
        fila.pack(fill="x")
        self.status = ui.Etiqueta(fila, "Descargas", "subtitulo", fondo="surface")
        self.status.pack(side="left", fill="x", expand=True)
        self.cerrar_prog_btn = ui.Boton(fila, "", self.ocultar_progreso, tipo="texto",
                                        icono="cerrar", fondo="surface", alto=30)
        self.cerrar_prog_btn.pack(side="right")
        self.play_btn = ui.Boton(fila, "Reproducir lo que bajaste", self.reproducir_bajados,
                                 tipo="acento", icono="play", fondo="surface", alto=32)
        self.stop_btn = ui.Boton(fila, "Cancelar", self.request_cancel, tipo="suave",
                                 icono="cerrar", fondo="surface", alto=32)
        self.bar = ui.BarraProgreso(tarjeta)
        self.bar.pack(fill="x", pady=(ui.px(10), ui.px(8)))
        self.descargas = ListaDescargas(self, tarjeta)

        self.body = ui.Marco(contenido)
        self.body.pack(fill="both", expand=True)
        self.sections = {name: self.build_section(self.body, name, spec)
                         for name, spec in SECTIONS.items()}
        self.sections["ajustes"] = {"frame": self.build_ajustes(self.body)}
        self.update_video_options()

        import reproductor_ventana
        self.panel = reproductor_ventana.PanelReproductor(
            self, self.body, self.marco, lambda: self.zona, self.carpetas_reproductor)
        self.sections["reproductor"] = {"frame": self.panel.frame}

    # ---------- Ajustes: carpetas, descargador y «Acerca de»
    def build_ajustes(self, parent):
        import webbrowser
        ui = self.ui
        frame = ui.Marco(parent)
        ui.Etiqueta(frame, "Ajustes", "titulo").pack(anchor="w")
        cols = ui.Marco(frame)
        cols.pack(fill="both", expand=True, pady=(ui.px(14), 0))
        izq = ui.Marco(cols)
        izq.pack(side="left", fill="both", expand=True)
        der = ui.Marco(cols)
        der.pack(side="left", fill="both", expand=True, padx=(ui.px(14), 0))

        t = ui.Tarjeta(izq, relleno=16, color="surface")
        t.pack(fill="x")
        b = t.cuerpo
        ui.Etiqueta(b, "CARPETAS", "seccion", fondo="surface").pack(anchor="w")
        for titulo, var, defecto in (("Música", self.vars["musica"]["out"], DEFAULT_MUSIC),
                                     ("Videos", self.vars["videos"]["out"], DEFAULT_VIDEOS),
                                     ("Solo el audio de videos", self.audios_out, DEFAULT_AUDIOS)):
            ui.Etiqueta(b, titulo, "fuerte", fondo="surface").pack(anchor="w", pady=(ui.px(12), 0))
            linea = ui.Marco(b, fondo="surface")
            linea.pack(fill="x", pady=(ui.px(4), 0))
            ui.Boton(linea, "Abrir", lambda v=var, d=defecto: self.open_folder(v, d), tipo="texto",
                     icono="carpeta", fondo="surface", alto=30).pack(side="right")
            ui.Boton(linea, "Cambiar…", lambda v=var, d=defecto: (self.choose_folder(v, d), self.save_settings()),
                     tipo="suave", fondo="surface", alto=30).pack(side="right", padx=(0, ui.px(6)))
            ui.Etiqueta(linea, "", "tenue", fondo="surface", textvariable=var).pack(side="left", fill="x", expand=True)

        t2 = ui.Tarjeta(izq, relleno=16, color="surface")
        t2.pack(fill="x", pady=(ui.px(12), 0))
        b = t2.cuerpo
        ui.Etiqueta(b, "AL DESCARGAR", "seccion", fondo="surface").pack(anchor="w")
        for texto, var in (("Saltar canciones que ya bajé", self.vars["musica"]["skip"]),
                           ("Saltar videos que ya bajé", self.vars["videos"]["skip"])):
            ui.Interruptor(b, texto, var).pack(anchor="w", pady=(ui.px(10), 0))
            var.trace_add("write", lambda *a: self.save_settings())

        t3 = ui.Tarjeta(der, relleno=16, color="surface")
        t3.pack(fill="x")
        b = t3.cuerpo
        ui.Etiqueta(b, "DESCARGADOR", "seccion", fondo="surface").pack(anchor="w")
        self.info_motor = ui.Etiqueta(b, "", "fuerte", fondo="surface")
        self.info_motor.pack(anchor="w", pady=(ui.px(10), ui.px(2)))
        ui.Etiqueta(b, "Se actualiza solo cada vez que abres la app. Si una descarga falla, "
                       "búscalo aquí.", "chico", fondo="surface", wraplength=ui.px(340)).pack(anchor="w")
        self.update_btn = ui.Boton(b, "Buscar actualización", self.update_ytdlp, tipo="suave",
                                   icono="actualizar", fondo="surface")
        self.update_btn.pack(anchor="w", pady=(ui.px(12), ui.px(6)))
        self.estado_motor = ui.Etiqueta(b, "", "chico", fondo="surface", wraplength=ui.px(340))
        self.estado_motor.pack(anchor="w")

        t4 = ui.Tarjeta(der, relleno=16, color="surface")
        t4.pack(fill="x", pady=(ui.px(12), 0))
        b = t4.cuerpo
        ui.Etiqueta(b, "ACERCA DE", "seccion", fondo="surface").pack(anchor="w")
        ui.Etiqueta(b, f"{APP_NAME} {APP_VERSION}", "subtitulo", fondo="surface").pack(anchor="w", pady=(ui.px(8), 0))
        ui.Etiqueta(b, "Gratis, sin anuncios y de código abierto.", "tenue", fondo="surface").pack(anchor="w")
        ui.Etiqueta(b, "Novedades", "fuerte", fondo="surface").pack(anchor="w", pady=(ui.px(12), ui.px(2)))
        for n in NOVEDADES:
            ui.Etiqueta(b, "•  " + n, "chico", fondo="surface", wraplength=ui.px(340)).pack(anchor="w", pady=(ui.px(2), 0))
        fila = ui.Marco(b, fondo="surface")
        fila.pack(fill="x", pady=(ui.px(14), 0))
        ui.Boton(fila, "Apoyar", self.abrir_apoyo, tipo="borde", icono="corazon", fondo="surface",
                 alto=32).pack(side="left")
        ui.Boton(fila, "GitHub", lambda: webbrowser.open(f"https://github.com/{REPO}"), tipo="suave",
                 icono="abrir", fondo="surface", alto=32).pack(side="left", padx=(ui.px(6), 0))
        fila2 = ui.Marco(b, fondo="surface")
        fila2.pack(fill="x", pady=(ui.px(6), 0))
        ui.Boton(fila2, "Reportar un problema", lambda: webbrowser.open(f"https://github.com/{REPO}/issues"),
                 tipo="texto", icono="error", fondo="surface", alto=32).pack(side="left")
        ui.Boton(fila2, "Licencias", self.mostrar_licencias, tipo="texto", icono="lista",
                 fondo="surface", alto=32).pack(side="left", padx=(ui.px(6), 0))
        self.actualizar_info_motor()
        return frame

    def actualizar_info_motor(self):
        version = versiones_instaladas(LIB_DIR).get("yt-dlp", "")
        self.info_motor.configure(text=f"Motor: yt-dlp {version}" if version else "Motor: yt-dlp")

    def mostrar_licencias(self):
        self.dialogo("Licencias de código abierto", LICENCIAS, [("Cerrar", None, "suave")], icono="lista")

    def mostrar_progreso(self):
        self.progreso_visible = True
        if self.section != "reproductor" and not self.bottom.winfo_manager():
            self.bottom.pack(side="bottom", fill="x", pady=(self.ui.px(14), 0), before=self.body)

    def ocultar_progreso(self):
        if self.running:
            return
        self.progreso_visible = False
        self.bottom.pack_forget()

    def aviso(self, texto, tipo="info"):
        self.avisos.mostrar(texto, tipo)

    # nombres cortos para las píldoras de formato
    FORMATOS_CORTOS = {"mp3": "MP3 320 kbps", "original": "Audio original",
                       "video": "MKV · máxima calidad", "video_mp4": "MP4 · compatible",
                       "audio": "Solo el audio"}

    def build_section(self, parent, name, spec):
        ui = self.ui
        v = self.vars[name]
        frame = ui.Marco(parent)
        ui.Etiqueta(frame, "Descargar música" if name == "musica" else "Descargar videos",
                    "titulo").pack(anchor="w")

        # Lo de abajo se acomoda primero (desde abajo) y el cuadro de links al final,
        # así es lo único que se encoge si la ventana es baja.
        botones = ui.Marco(frame)
        botones.pack(side="bottom", fill="x", pady=(ui.px(14), 0))
        go = ui.Boton(botones, spec["button"], lambda: self.start(name), tipo="acento",
                      icono="descargar", grande=True)
        go.pack(side="left")
        preview = ui.Boton(botones, "Vista previa", lambda: self.open_preview(name), tipo="suave",
                           icono="ver", grande=True)
        preview.pack(side="left", padx=(ui.px(10), 0))

        opciones = ui.Tarjeta(frame, relleno=16, color="surface")
        opciones.pack(side="bottom", fill="x", pady=(ui.px(12), 0))
        o = opciones.cuerpo

        # formato
        ui.Etiqueta(o, "FORMATO", "seccion", fondo="surface").pack(anchor="w")
        ui.Pildoras(o, [(k, self.FORMATOS_CORTOS.get(k, k)) for k in spec["formats"]], v["fmt"]
                    ).pack(anchor="w", pady=(ui.px(6), 0))

        calidad = None
        if name == "videos":  # (se esconde con «Solo el audio»)
            calidad = ui.Marco(o, fondo="surface")
            calidad.pack(fill="x", pady=(ui.px(12), 0))
            ui.Etiqueta(calidad, "CALIDAD", "seccion", fondo="surface").pack(anchor="w")
            ui.Pildoras(calidad, [(k, t) for k, t in VIDEO_QUALITIES], v["quality"], chicas=True
                        ).pack(anchor="w", pady=(ui.px(6), 0))

        interruptores = ui.Marco(o, fondo="surface")
        interruptores.pack(fill="x", pady=(ui.px(14), 0))
        ui.Interruptor(interruptores, "Álbum o lista completa" if name == "musica" else "Lista completa",
                       v["list"]).pack(side="left")
        ui.Boton(interruptores, "Abrir carpeta", lambda: self.open_folder(*self.carpeta_de(name)),
                 tipo="texto", icono="carpeta", fondo="surface", alto=32).pack(side="right")

        # links
        caja = ui.Tarjeta(frame, relleno=16, color="surface", expandir=True)
        caja.pack(fill="both", expand=True, pady=(ui.px(14), 0))
        c = caja.cuerpo
        cab = ui.Marco(c, fondo="surface")
        cab.pack(fill="x")
        ui.Etiqueta(cab, "LINKS", "seccion", fondo="surface").pack(side="left")
        count = ui.Etiqueta(cab, "0 links", "chico", fondo="surface")
        count.pack(side="right")
        pie = ui.Marco(c, fondo="surface")
        pie.pack(side="bottom", fill="x", pady=(ui.px(8), 0))
        links = tk.Text(c, height=3, wrap="none", undo=True, font=("Segoe UI", 10),
                        relief="flat", borderwidth=0, highlightthickness=0, padx=0, pady=ui.px(6))
        links.pack(fill="both", expand=True)
        self.texts.append(links)
        ejemplo = ui.Etiqueta(links, spec["hint"], "tenue", fondo="surface", cursor="xterm")
        ejemplo.bind("<Button-1>", lambda e: links.focus_set())

        def ver_ejemplo(*_):
            if links.get("1.0", "end").strip():
                ejemplo.place_forget()
            else:
                ejemplo.place(x=0, y=ui.px(6))

        ver_ejemplo()
        links.bind("<Configure>", lambda e: ejemplo.configure(wraplength=max(100, e.width - 4)))
        ui.Boton(pie, "Pegar", lambda: self.paste(links), tipo="suave", icono="pegar",
                 fondo="surface", alto=32).pack(side="left")
        ui.Boton(pie, "Limpiar", lambda: links.delete("1.0", "end"), tipo="texto", icono="borrar",
                 fondo="surface", alto=32).pack(side="left", padx=(ui.px(6), 0))
        ui.Etiqueta(pie, "Ctrl+Enter para descargar", "chico", fondo="surface").pack(side="right")

        def cambio(e=None):
            self.on_links_changed(links, count)
            ver_ejemplo()

        links.bind("<<Modified>>", cambio)
        links.bind("<Control-Return>", lambda e: (self.start(name), "break")[1])
        if name == "videos":
            v["fmt"].trace_add("write", lambda *a: self.update_video_options())
        return {"frame": frame, "links": links, "go": go, "preview": preview,
                "calidad": calidad, "list_chk": interruptores}

    def carpeta_de(self, name):
        """(variable, carpeta por defecto) donde se guarda lo de esta sección."""
        if name == "videos" and self.vars["videos"]["fmt"].get() == "audio":
            return self.audios_out, DEFAULT_AUDIOS
        return self.vars[name]["out"], SECTIONS[name]["default_out"]

    def destino(self, name):
        """Formato, carpeta, calidad y nombre de lo que se va a bajar en esta sección."""
        v = self.vars[name]
        var, default = self.carpeta_de(name)
        out = os.path.normpath(var.get().strip() or default)
        if name == "videos" and v["fmt"].get() == "audio":
            return "mp3", out, None, "audios"
        if name == "videos":
            return v["fmt"].get(), out, v["quality"].get(), "videos"
        return v["fmt"].get(), out, None, "música"

    def update_video_options(self):
        """«Solo el audio»: sin calidad de video, carpeta de audios y botón «Descargar audios»."""
        sec = self.sections["videos"]
        audio = self.vars["videos"]["fmt"].get() == "audio"
        if audio:
            sec["calidad"].pack_forget()
        elif not sec["calidad"].winfo_manager():
            sec["calidad"].pack(fill="x", before=sec["list_chk"])
        sec["go"].configure(text="Descargar audios" if audio else SECTIONS["videos"]["button"])

    def carpetas_reproductor(self):
        """Dónde busca el Reproductor: toda la carpeta Música y Videos, y las elegidas."""
        def unicas(rutas):
            rutas = [os.path.normpath(r) for r in rutas if r and r.strip()]
            fuera = []
            for r in rutas:  # si una está dentro de otra, basta con la de afuera
                rc = os.path.normcase(r)
                if not any(rc != os.path.normcase(o) and rc.startswith(os.path.normcase(o) + os.sep)
                           for o in rutas) and rc not in [os.path.normcase(f) for f in fuera]:
                    fuera.append(r)
            return fuera
        musica = unicas([MUSIC_ROOT, self.vars["musica"]["out"].get(), self.audios_out.get()])
        videos = unicas([VIDEOS_ROOT, self.vars["videos"]["out"].get()])
        return musica, videos

    def titulo_oscuro(self, win):
        dark = self.theme == "oscuro"
        set_dark_titlebar(win, dark)
        win.after(60, lambda: win.winfo_exists() and set_dark_titlebar(win, dark))

    def reproducir_bajados(self):
        if not self.panel.reproducir_rutas(self.bajados):
            self.aviso("No encontré los archivos que se bajaron.", "error")

    # ---------- tema
    def apply_theme(self, name):
        self.theme = name
        c = THEMES[name]
        s = self.style
        self.root.configure(bg=c["bg"])
        self.ui.aplicar_tema(c)
        if self.logo_lbl_img is not None:
            self.logo_lbl_img.configure(bg=c["surface"])
        s.configure(".", background=c["bg"], foreground=c["text"], fieldbackground=c["surface"],
                    bordercolor=c["border"], lightcolor=c["bg"], darkcolor=c["bg"],
                    troughcolor=c["surface"], focuscolor=c["accent"],
                    selectbackground=c["accent"], selectforeground=c["accent_text"],
                    insertcolor=c["text"], font=("Segoe UI", 10))
        s.configure("TFrame", background=c["bg"])
        s.configure("TLabel", background=c["bg"], foreground=c["text"])
        s.configure("Title.TLabel", font=("Segoe UI Semibold", 17))
        s.configure("Muted.TLabel", foreground=c["muted"])

        flat = dict(lightcolor=c["surface"], darkcolor=c["surface"])
        s.configure("TButton", background=c["surface"], foreground=c["text"],
                    bordercolor=c["border"], padding=(12, 5), **flat)
        s.map("TButton",
              background=[("disabled", c["bg"]), ("pressed", c["border"]),
                          ("active", c["hover"])],
              foreground=[("disabled", c["muted"])],
              lightcolor=[("active", c["hover"])], darkcolor=[("active", c["hover"])])

        accent = dict(background=c["accent"], bordercolor=c["accent"],
                      lightcolor=c["accent"], darkcolor=c["accent"])
        s.configure("Accent.TButton", foreground=c["accent_text"], padding=(20, 7),
                    font=("Segoe UI Semibold", 10), **accent)
        hover_state = [("disabled", c["border"]), ("pressed", c["accent_hover"]),
                       ("active", c["accent_hover"])]
        s.map("Accent.TButton", background=hover_state, bordercolor=hover_state,
              lightcolor=hover_state, darkcolor=hover_state,
              foreground=[("disabled", c["muted"])])

        # «♥ Apoyar»: se nota (borde y letra rosa) sin gritar como el botón principal
        s.configure("Apoyo.TButton", background=c["surface"], foreground=c["accent"],
                    bordercolor=c["accent"], padding=(12, 5), font=("Segoe UI Semibold", 10),
                    lightcolor=c["surface"], darkcolor=c["surface"])
        s.map("Apoyo.TButton", background=[("pressed", c["accent_hover"]), ("active", c["accent"])],
              foreground=[("active", c["accent_text"])],
              lightcolor=[("active", c["accent"])], darkcolor=[("active", c["accent"])])

        seg = dict(background=c["seg"], bordercolor=c["seg"], lightcolor=c["seg"],
                   darkcolor=c["seg"])
        s.configure("Seg.TButton", foreground=c["muted"], padding=(18, 7),
                    font=("Segoe UI Semibold", 10), **seg)
        s.map("Seg.TButton",
              background=[("active", c["hover"])], lightcolor=[("active", c["hover"])],
              darkcolor=[("active", c["hover"])], foreground=[("active", c["text"])])
        s.configure("SegOn.TButton", foreground=c["accent_text"], padding=(18, 7),
                    font=("Segoe UI Semibold", 10), **accent)
        s.map("SegOn.TButton", background=hover_state, lightcolor=hover_state,
              darkcolor=hover_state, bordercolor=hover_state)

        for widget in ("TRadiobutton", "TCheckbutton"):
            s.configure(widget, background=c["bg"], foreground=c["text"],
                        indicatorbackground=c["surface"], indicatorforeground=c["accent_text"],
                        upperbordercolor=c["border"], lowerbordercolor=c["border"],
                        indicatorsize=15, indicatormargin=(1, 1, 8, 1))
            s.map(widget, background=[("active", c["bg"])],
                  indicatorbackground=[("selected", c["accent"]), ("pressed", c["hover"])],
                  upperbordercolor=[("selected", c["accent"])],
                  lowerbordercolor=[("selected", c["accent"])])

        # botones de calidad tipo "píldora": sin círculo, se rellenan al elegirlos
        s.layout("Pill.TRadiobutton", [("Button.border", {"sticky": "nswe", "children": [
            ("Radiobutton.padding", {"sticky": "nswe", "children": [
                ("Radiobutton.label", {"sticky": "nswe"})]})]})])
        pill_state = [("selected", c["accent"]), ("active", c["hover"])]
        s.configure("Pill.TRadiobutton", background=c["seg"], foreground=c["text"],
                    bordercolor=c["seg"], lightcolor=c["seg"], darkcolor=c["seg"],
                    padding=(12, 4), anchor="center")
        s.map("Pill.TRadiobutton", background=pill_state, bordercolor=pill_state,
              lightcolor=pill_state, darkcolor=pill_state,
              foreground=[("selected", c["accent_text"])])

        s.configure("TLabelframe", background=c["bg"], bordercolor=c["border"],
                    lightcolor=c["bg"], darkcolor=c["bg"])
        s.configure("TLabelframe.Label", background=c["bg"], foreground=c["muted"])
        s.configure("TEntry", fieldbackground=c["surface"], foreground=c["text"],
                    bordercolor=c["border"], insertcolor=c["text"], padding=4, **flat)
        s.map("TEntry", bordercolor=[("focus", c["accent"])],
              lightcolor=[("focus", c["surface"])])
        s.configure("Horizontal.TProgressbar", background=c["accent"], troughcolor=c["surface"],
                    bordercolor=c["border"], lightcolor=c["accent"], darkcolor=c["accent"])
        s.configure("Vertical.TScrollbar", background=c["surface"], troughcolor=c["bg"],
                    bordercolor=c["bg"], arrowcolor=c["muted"], **flat)
        s.map("Vertical.TScrollbar", background=[("active", c["hover"])])

        scale = self.root.winfo_fpixels("1i") / 96
        row_h = tkfont.Font(family="Segoe UI", size=9).metrics("linespace") + int(10 * scale)
        s.configure("Treeview", background=c["surface"], fieldbackground=c["surface"],
                    foreground=c["text"], bordercolor=c["border"], rowheight=row_h,
                    font=("Segoe UI", 9), **flat)
        s.map("Treeview", background=[("selected", c["accent"])],
              foreground=[("selected", c["accent_text"])])
        s.configure("Treeview.Heading", background=c["seg"], foreground=c["text"],
                    bordercolor=c["border"], lightcolor=c["seg"], darkcolor=c["seg"],
                    font=("Segoe UI Semibold", 9), padding=(6, 4))
        s.map("Treeview.Heading", background=[("active", c["hover"])])
        s.configure("Heading.TLabel", font=("Segoe UI Semibold", 14))
        s.configure("Total.TLabel", font=("Segoe UI Semibold", 10))
        # lista del reproductor: filas altas con portada, sin bordes (estilo Spotify)
        s.configure("Lista.Treeview", background=c["bg"], fieldbackground=c["bg"],
                    foreground=c["text"], bordercolor=c["bg"], rowheight=int(52 * scale),
                    font=("Segoe UI", 10), lightcolor=c["bg"], darkcolor=c["bg"])
        s.map("Lista.Treeview", background=[("selected", c["hover"])],
              foreground=[("selected", c["text"])])
        s.configure("Lista.Treeview.Heading", background=c["bg"], foreground=c["muted"],
                    bordercolor=c["border"], lightcolor=c["bg"], darkcolor=c["bg"],
                    font=("Segoe UI Semibold", 9), padding=(6, 4), relief="flat")
        s.map("Lista.Treeview.Heading", background=[("active", c["bg"])])
        s.layout("Lista.Treeview", [("Treeview.treearea", {"sticky": "nswe"})])
        if hasattr(self, "panel"):
            self.panel.aplicar_tema(c)

        for t in self.texts:
            t.configure(bg=c["surface"], fg=c["text"], insertbackground=c["text"],
                        selectbackground=c["accent"], selectforeground=c["accent_text"],
                        highlightbackground=c["border"], highlightcolor=c["accent"])
        if hasattr(self, "descargas"):
            self.descargas.tema(c)

        self.theme_btn.icono = "sol" if name == "oscuro" else "luna"
        self.theme_btn.configure(text="Modo claro" if name == "oscuro" else "Modo oscuro")
        set_dark_titlebar(self.root, name == "oscuro")
        self.style_preview()

    def toggle_theme(self):
        self.apply_theme("claro" if self.theme == "oscuro" else "oscuro")
        self.save_settings()

    def show_section(self, name):
        self.section = name
        for key, sec in self.sections.items():
            sec["frame"].pack_forget()
            self.tab_buttons[key].poner_activo(key == name)
        if name in ("reproductor", "ajustes"):  # el panel de descargas no hace falta aquí
            self.bottom.pack_forget()
        elif self.progreso_visible:
            self.mostrar_progreso()
        self.sections[name]["frame"].pack(fill="both", expand=True)
        if name == "reproductor":
            self.panel.al_mostrar()
            self.panel.tree.focus_set()
        elif name == "ajustes":
            self.actualizar_info_motor()
        else:
            self.sections[name]["links"].focus_set()

    # ---------- acciones de la interfaz
    def save_settings(self):
        cfg = {"tema": self.theme, "seccion": self.section,
               "calidad_video": self.vars["videos"]["quality"].get(),
               "carpeta_audios": self.audios_out.get()}
        for name, spec in SECTIONS.items():
            k_fmt, k_out, k_list, k_skip = spec["keys"]
            v = self.vars[name]
            cfg.update({k_fmt: v["fmt"].get(), k_out: v["out"].get(),
                        k_list: v["list"].get(), k_skip: v["skip"].get()})
        cfg.update(self.apoyo)
        save_config(cfg)

    # ---------- apoyo voluntario (la app es y será gratis)
    def abrir_apoyo(self):
        import webbrowser
        webbrowser.open(APOYO_URL)

    def contar_para_apoyo(self):
        """Tras cada descarga que bajó algo: cada 20, como mucho una vez por semana, una
        invitación amable a apoyar. Si ya apoyó, nunca más."""
        import time
        if self.apoyo.get("apoyo_hecho"):
            return
        n = int(self.apoyo.get("apoyo_descargas", 0)) + 1
        self.apoyo["apoyo_descargas"] = n
        if n >= APOYO_CADA and time.time() - float(self.apoyo.get("apoyo_ultimo", 0)) >= APOYO_PAUSA:
            self.apoyo["apoyo_descargas"] = 0
            self.apoyo["apoyo_ultimo"] = time.time()
            self.root.after(700, self.invitar_apoyo)
        self.save_settings()

    def invitar_apoyo(self):
        def ya_apoye():
            self.apoyo["apoyo_hecho"] = True
            self.save_settings()

        self.invitacion = self.dialogo(
            "¿Te sirve Clipbag?",
            "Clipbag es gratis y lo seguirá siendo, sin anuncios. Si te ha sido útil y quieres, "
            "puedes apoyar el proyecto con lo que gustes. Ayuda a seguir mejorándolo. "
            "¡Gracias por usarlo!",
            [("Apoyar", self.abrir_apoyo, "acento"), ("Ya apoyé", ya_apoye, "suave"),
             ("Ahora no", None, "texto")], icono="corazon")

    def dialogo(self, titulo, texto, botones, icono=None):
        """Ventanita con el estilo de la app. botones: [(texto, acción o None, tipo)]."""
        ui = self.ui
        win = tk.Toplevel(self.root)
        win.title(APP_NAME)
        win.transient(self.root)
        win.resizable(False, False)
        win.configure(bg=THEMES[self.theme]["bg"])
        cuerpo = ui.Marco(win)
        cuerpo.pack(fill="both", expand=True, padx=ui.px(24), pady=ui.px(20))
        cab = ui.Marco(cuerpo)
        cab.pack(fill="x")
        if icono:
            tk.Label(cab, text=ui.glifo(icono), font=ui.fuente_iconos(15), bd=0,
                     bg=THEMES[self.theme]["bg"], fg=THEMES[self.theme]["accent"]
                     ).pack(side="left", padx=(0, ui.px(10)))
        ui.Etiqueta(cab, titulo, "subtitulo").pack(side="left")
        ui.Etiqueta(cuerpo, texto, "texto", wraplength=ui.px(420)).pack(anchor="w",
                                                                       pady=(ui.px(10), ui.px(18)))
        fila = ui.Marco(cuerpo)
        fila.pack(fill="x")
        for k, (t, accion, tipo) in enumerate(botones):
            def pulsar(a=accion):
                win.destroy()
                if a:
                    a()
            b = ui.Boton(fila, t, pulsar, tipo=tipo)
            if k == 0:
                b.pack(side="left")
            else:
                b.pack(side="right", padx=(ui.px(6), 0))
        self.titulo_oscuro(win)
        win.update_idletasks()
        x = self.root.winfo_rootx() + (self.root.winfo_width() - win.winfo_width()) // 2
        y = self.root.winfo_rooty() + (self.root.winfo_height() - win.winfo_height()) // 3
        win.geometry(f"+{x}+{y}")
        win.bind("<Escape>", lambda e: win.destroy())
        return win

    def write(self, text, tag=None):
        self.mostrar_progreso()
        self.registro.append(text)

    def paste(self, links):
        try:
            clip = self.root.clipboard_get()
        except tk.TclError:
            return
        current = links.get("1.0", "end").strip()
        links.insert("end", ("\n" if current else "") + clip.strip() + "\n")
        links.see("end")

    def on_links_changed(self, links, count):
        links.edit_modified(False)
        n = len(extract_urls(links.get("1.0", "end")))
        count.configure(text=f"{n} link" + ("" if n == 1 else "s"))

    def choose_folder(self, var, default):
        chosen = filedialog.askdirectory(initialdir=var.get() or default)
        if chosen:
            var.set(os.path.normpath(chosen))

    def open_folder(self, var, default):
        out = var.get().strip() or default
        try:
            os.makedirs(out, exist_ok=True)
            os.startfile(out)
        except OSError as e:
            self.aviso(f"No se pudo abrir la carpeta: {e}", "error")

    def set_running(self, running):
        self.running = running
        state = "disabled" if running else "normal"
        busy = "disabled" if running or self.updating else "normal"
        for sec in self.sections.values():
            if "go" in sec:
                sec["go"].configure(state=busy)
                sec["preview"].configure(state=state)
        self.update_btn.configure(state="disabled" if self.auto_updating else busy)
        if running:
            self.play_btn.pack_forget()
            self.cerrar_prog_btn.pack_forget()
            self.stop_btn.configure(state="normal")
            self.stop_btn.pack(side="right")
        else:
            self.stop_btn.pack_forget()
            if not self.cerrar_prog_btn.winfo_manager():
                self.cerrar_prog_btn.pack(side="right")

    def collect_urls(self, name):
        """Links de la sección; en Videos quita los de Spotify (no tienen video)."""
        urls = extract_urls(self.sections[name]["links"].get("1.0", "end"))
        if name == "videos":
            spotify = [u for u in urls if is_spotify(u)]
            if spotify:
                urls = [u for u in urls if not is_spotify(u)]
                self.aviso(f"Quité {len(spotify)} link(s) de Spotify: Spotify solo tiene audio. "
                           "Pégalos en la sección Música.")
        if not urls:
            self.aviso("Pega al menos un link.")
            return None
        return urls

    # ---------- vista previa
    def open_preview(self, name):
        if self.running:
            return
        if self.pv:
            self.close_preview()
        urls = self.collect_urls(name)
        if not urls:
            return
        spec, v = SECTIONS[name], self.vars[name]
        fmt, out, quality, que = self.destino(name)
        boton = "Descargar audios" if que == "audios" else spec["button"]
        scale = self.root.winfo_fpixels("1i") / 96

        win = tk.Toplevel(self.root)
        win.title("Vista previa")
        win.transient(self.root)
        win.geometry(f"{int(860 * scale)}x{int(500 * scale)}")
        win.minsize(int(560 * scale), int(320 * scale))
        win.protocol("WM_DELETE_WINDOW", self.close_preview)

        body = ttk.Frame(win, padding=(16, 12))
        body.pack(fill="both", expand=True)
        ttk.Label(body, text=f"Vista previa · {que.capitalize()}",
                  style="Heading.TLabel").pack(anchor="w")
        status = ttk.Label(body, text="Buscando información…", style="Muted.TLabel")
        status.pack(anchor="w", pady=(2, 8))
        bar = ttk.Progressbar(body, mode="indeterminate")
        bar.pack(fill="x", pady=(0, 8))
        bar.start(12)

        footer = ttk.Frame(body)
        footer.pack(side="bottom", fill="x", pady=(10, 0))
        total = ttk.Label(footer, text="", style="Total.TLabel")
        total.pack(side="left")
        ui = self.ui
        ui.Boton(footer, "Cerrar", self.close_preview, tipo="texto").pack(side="right")
        go = ui.Boton(footer, boton, lambda: self.preview_download(name), tipo="acento",
                      icono="descargar")
        go.configure(state="disabled")
        go.pack(side="right", padx=(0, ui.px(8)))
        rename_btn = ui.Boton(footer, "Cambiar nombre…", self.rename_selected, tipo="suave",
                              icono="lapiz")
        rename_btn.configure(state="disabled")
        rename_btn.pack(side="right", padx=(0, ui.px(8)))
        ttk.Label(body, style="Muted.TLabel",
                  text="Los tamaños con ≈ son aproximados. Nada se baja hasta que pulses "
                       "Descargar. Para cambiarle el nombre a una canción o video, haz doble "
                       "clic en su título (opcional).",
                  wraplength=int(820 * scale)).pack(side="bottom", anchor="w", pady=(6, 0))

        box = ttk.Frame(body)
        box.pack(fill="both", expand=True)
        columns = (("titulo", "Título", 340, "w", True), ("duracion", "Duración", 80, "e", False),
                   ("calidad", "Calidad", 190, "w", False), ("tamano", "Tamaño", 95, "e", False),
                   ("estado", "Estado", 105, "w", False))
        tree = ttk.Treeview(box, columns=[c[0] for c in columns], show="headings",
                            selectmode="browse")
        for key, text, width, anchor, stretch in columns:
            tree.heading(key, text=text, anchor=anchor)
            tree.column(key, width=int(width * scale), anchor=anchor, stretch=stretch)
        scroll = ttk.Scrollbar(box, command=tree.yview)
        tree.configure(yscrollcommand=scroll.set)
        tree.pack(side="left", fill="both", expand=True)
        scroll.pack(side="right", fill="y")

        self.pv = {"win": win, "tree": tree, "status": status, "bar": bar, "total": total,
                   "go": go, "q": queue.Queue(), "stop": threading.Event(), "count": 0,
                   "have": 0, "size": 0, "approx": False, "errors": 0, "group_left": 0,
                   "rename_btn": rename_btn, "items": {}, "renames": {}, "editor": None}
        tree.bind("<Double-1>", self.on_preview_double_click)
        tree.bind("<<TreeviewSelect>>", lambda e: self.update_rename_button())
        self.style_preview()
        threading.Thread(
            target=run_preview, daemon=True,
            args=(urls, out, fmt, quality, v["list"].get(), v["skip"].get(),
                  self.ffmpeg or find_ffmpeg(), self.pv["q"], self.pv["stop"])).start()

    def style_preview(self):
        if not self.pv:
            return
        c = THEMES[self.theme]
        self.pv["win"].configure(bg=c["bg"])
        tree = self.pv["tree"]
        tree.tag_configure("have", foreground=c["muted"])
        tree.tag_configure("error", foreground=c["bad"])
        tree.tag_configure("group", foreground=c["accent"])
        win, dark = self.pv["win"], self.theme == "oscuro"
        set_dark_titlebar(win, dark)
        # recién creada, Windows aún no le dio su barra de título: se repite al mostrarse
        win.after(60, lambda: win.winfo_exists() and set_dark_titlebar(win, dark))

    def close_preview(self):
        if self.pv:
            self.pv["stop"].set()
            self.pv["win"].destroy()
            self.pv = None

    def preview_download(self, name):
        if self.pv and self.pv["editor"]:
            self.pv["editor"]["guardar"]()  # si estaba escribiendo un nombre, se guarda
        renames = dict(self.pv["renames"]) if self.pv else {}
        self.close_preview()
        self.start(name, renames)

    # ---------- cambiar nombre (opcional) en la vista previa
    def update_rename_button(self):
        if not self.pv:
            return
        sel = self.pv["tree"].selection()
        ok = bool(sel) and sel[0] in self.pv["items"]
        self.pv["rename_btn"].configure(state="normal" if ok else "disabled")

    def on_preview_double_click(self, event):
        tree = self.pv["tree"]
        iid = tree.identify_row(event.y)
        if iid in self.pv["items"]:
            tree.selection_set(iid)
            self.edit_title(iid)

    def rename_selected(self):
        sel = self.pv["tree"].selection() if self.pv else ()
        if sel and sel[0] in self.pv["items"]:
            self.edit_title(sel[0])

    def edit_title(self, iid):
        """Pone un cuadro de texto encima del título para escribir el nombre nuevo."""
        pv = self.pv
        if pv["editor"]:
            pv["editor"]["guardar"]()
        tree, item = pv["tree"], pv["items"][iid]
        tree.see(iid)
        tree.update_idletasks()
        caja = tree.bbox(iid, "titulo")
        if not caja:
            return
        x, y, w, h = caja
        entry = ttk.Entry(tree)
        entry.insert(0, pv["renames"].get(item["key"], item["title"]))
        entry.select_range(0, "end")
        entry.place(x=x, y=y, width=w, height=h)
        entry.focus_set()

        def guardar(_e=None):
            if pv["editor"] is not editor:
                return
            nuevo = " ".join(entry.get().split())  # sin espacios de más
            if nuevo and nuevo != item["title"]:
                pv["renames"][item["key"]] = nuevo
            else:
                pv["renames"].pop(item["key"], None)
            self.show_title(iid)
            cerrar()

        def cerrar(_e=None):
            pv["editor"] = None
            entry.destroy()
            tree.focus_set()

        editor = {"guardar": guardar}
        pv["editor"] = editor
        entry.bind("<Return>", guardar)
        entry.bind("<KP_Enter>", guardar)
        entry.bind("<Escape>", cerrar)
        entry.bind("<FocusOut>", guardar)

    def show_title(self, iid):
        pv = self.pv
        item = pv["items"][iid]
        nuevo = pv["renames"].get(item["key"])
        texto = f"✎ {nuevo}" if nuevo else item["title"]
        pv["tree"].set(iid, "titulo", item["indent"] + texto)

    def handle_preview(self, msg):
        pv, kind = self.pv, msg[0]
        tree = pv["tree"]
        if kind == "pv_status":
            pv["status"].configure(text=f"Revisando link {msg[1]} de {msg[2]}…")
        elif kind == "pv_group":
            pv["group_left"] = msg[2]
            tree.insert("", "end", tags=("group",),
                        values=(f"▸ {msg[1]}  ({msg[2]} elementos)", "", "", "", ""))
        elif kind == "pv_item":
            d = msg[1]
            pv["count"] += 1
            if d["have"]:
                pv["have"] += 1
                state = "Ya lo tienes"
            else:
                state = "Se bajará"
                pv["size"] += d["size"] or 0
                pv["approx"] = pv["approx"] or d["approx"] or not d["size"]
            size = format_size(d["size"])
            if d["size"] and d["approx"]:
                size = "≈ " + size
            indent = "      " if pv["group_left"] > 0 else ""
            pv["group_left"] = max(0, pv["group_left"] - 1)
            iid = tree.insert("", "end", tags=("have",) if d["have"] else (),
                              values=(indent + d["title"], format_duration(d["duration"]),
                                      d["quality"], size, state))
            if d.get("key"):
                pv["items"][iid] = {"key": d["key"], "title": d["title"], "indent": indent}
        elif kind == "pv_error":
            pv["errors"] += 1
            tree.insert("", "end", tags=("error",),
                        values=(f"✗ {msg[2]}", "", "", "", "Error"))
        elif kind == "pv_done":
            pv["bar"].stop()
            pv["bar"].pack_forget()
            to_get = pv["count"] - pv["have"]
            errors = f", {pv['errors']} link(s) con error" if pv["errors"] else ""
            pv["status"].configure(text=f"Listo: encontré {pv['count']} elemento(s){errors}.")
            text = f"Se bajarán {to_get} archivo(s)"
            if pv["size"]:
                text += f" · {'≈ ' if pv['approx'] else ''}{format_size(pv['size'])}"
            if pv["have"]:
                text += f" · {pv['have']} ya los tienes"
            pv["total"].configure(text=text)
            if to_get:
                pv["go"].configure(state="normal")

    # ---------- descarga
    def start(self, name, renames=None):
        if self.running:
            return
        if self.updating:
            self.aviso("Espera a que termine la actualización del descargador y vuelve a intentar.")
            return
        spec, v = SECTIONS[name], self.vars[name]
        urls = self.collect_urls(name)
        if not urls:
            return
        self.ffmpeg = self.ffmpeg or find_ffmpeg()
        if not self.ffmpeg:
            messagebox.showerror("Falta ffmpeg",
                                 "No encontré ffmpeg en la carpeta herramientas\\ffmpeg.")
            return
        fmt, out, quality, what = self.destino(name)
        try:
            os.makedirs(out, exist_ok=True)
        except OSError as e:
            self.aviso(f"No se pudo crear la carpeta: {e}", "error")
            return
        self.carpeta_de(name)[0].set(out)
        self.save_settings()

        self.counts = {"ok": 0, "skip": 0, "error": 0}
        self.unexplained = 0
        self.bajados = []
        self.play_btn.pack_forget()
        self.cancel.clear()
        self.set_running(True)
        self.bar.configure(value=0)
        self.registro = []
        self.descargas.limpiar()
        self.status.configure(text="Descargando")
        self.write(f"Empezando {what}: {len(urls)} link(s). Carpeta: {out}", "dim")

        threading.Thread(
            target=run_downloads, daemon=True,
            args=(urls, out, fmt, v["list"].get(), v["skip"].get(),
                  self.ffmpeg, self.q, self.cancel, quality, renames or {})).start()
        if renames:
            n = len(renames)
            self.write(f"✎ {n} {'nombre cambiado' if n == 1 else 'nombres cambiados'} "
                       "en la vista previa.", "dim")

    def request_cancel(self):
        self.cancel.set()
        kill_current_proc()
        self.stop_btn.configure(state="disabled")
        self.status.configure(text="Cancelando…")

    def auto_update(self):
        """Al abrir: busca versión nueva de yt-dlp y spotDL sin estorbar (se puede descargar
        mientras tanto). Si esta ventana aún no usó el descargador, la instala al momento;
        si no, queda lista para la próxima vez que se abra la app."""
        if self.updating or self.auto_updating:
            return
        self.auto_updating = True
        self.set_running(self.running)
        self.update_btn.configure(text="Buscando…")

        def task():
            try:
                estado, mensaje = preparar_actualizacion(automatica=True)
            except Exception as e:
                estado, mensaje = "error", str(e)
            self.q.put(("auto_updated", estado, mensaje))

        threading.Thread(target=task, daemon=True).start()

    def revisar_version_app(self):
        """La app en sí (no el descargador): si salió una versión nueva en GitHub, avisa."""
        def task():
            try:
                nueva = buscar_version_nueva()
            except Exception:
                nueva = None  # sin internet: se revisa la próxima vez
            if nueva:
                self.q.put(("version_nueva",) + nueva)

        threading.Thread(target=task, daemon=True).start()

    def instalar_ahora(self):
        """Pone en uso la actualización ya descargada si nada la está usando. True si se pudo."""
        if self.running or self.pv or librerias_en_uso():
            return False
        return cambiar_librerias()

    def update_ytdlp(self):
        if self.running or self.updating or self.auto_updating:
            return
        self.updating = True
        self.set_running(False)
        self.update_btn.configure(text="Buscando…")

        def task():
            # Nunca toca «librerias» mientras la app está abierta (Windows bloquea esos archivos):
            # descarga aparte y el cambio se hace al volver a abrir la app.
            try:
                estado, mensaje = preparar_actualizacion()
            except Exception as e:
                estado, mensaje = "error", str(e)
            self.q.put(("updated", estado, mensaje))

        threading.Thread(target=task, daemon=True).start()

    def on_close(self):
        if self.running and not messagebox.askyesno(
                "Salir", "Hay una descarga en curso. ¿Cancelarla y salir?"):
            return
        self.cancel.set()
        kill_current_proc()
        pip = CURRENT.get("pip")
        if pip and pip.poll() is None:  # actualización a medias: se detiene y se descarta
            subprocess.run(["taskkill", "/PID", str(pip.pid), "/T", "/F"],
                           capture_output=True, creationflags=NO_WINDOW)
            shutil.rmtree(LIB_NEW, ignore_errors=True)
        self.save_settings()
        try:
            self.panel.cerrar()  # detiene la música y suelta las teclas multimedia
        except Exception:
            pass
        self.root.destroy()

    # ---------- mensajes del hilo de descarga
    def poll(self):
        try:
            while True:
                self.handle(self.q.get_nowait())
        except queue.Empty:
            pass
        try:
            while self.pv:
                self.handle_preview(self.pv["q"].get_nowait())
        except queue.Empty:
            pass
        self.root.after(100, self.poll)

    def handle(self, msg):
        kind = msg[0]
        if kind == "link":
            _, i, n, url = msg
            self.link_prefix = f"Link {i} de {n}"
            self.descargas.quitar_buscando()
            self.descargas.pieza("", "buscando")
            self.bar.configure(value=0)
        elif kind == "progress":
            _, title, pct, speed, index, total, part = msg
            where = self.link_prefix
            if index and total:
                where += f" · {index} de {total}"
            extra = f"  {pct:.0f} %" if pct is not None else ""
            sp = human_speed(speed)
            piece = f" ({part})" if part else ""
            self.descargas.pieza(title, "bajando", pct, sp)
            if pct is not None:
                self.bar.configure(value=pct)
        elif kind == "spotify_now":
            self.descargas.pieza(msg[1], "bajando")
        elif kind == "spotify_progress":
            _, done, total = msg
            self.bar.configure(value=done * 100 / total if total else 0)
        elif kind == "working":
            _, title, fmt = msg
            self.descargas.pieza(title, "procesando", texto=WORKING_TEXT.get(fmt, "Procesando"))
            self.bar.configure(value=100)
        elif kind == "done":
            _, title, path = msg
            self.counts["ok"] += 1
            if path:
                self.bajados.append(path)
            self.write(f"✓ {os.path.basename(path) if path else title}", "ok")
            self.descargas.lista(title, path)
        elif kind == "skip":
            self.counts["skip"] += 1
            self.write(f"• Ya lo tenías, se omite: {msg[1]}", "dim")
            self.descargas.agregar(msg[1], "omitido", "Ya lo tenías")
        elif kind == "skip_many":
            self.counts["skip"] += msg[1]
            n = msg[1]
            self.write(f"• Ya tenías {n} {'canción' if n == 1 else 'canciones'} de este link "
                       "de Spotify, se omite" + ("" if n == 1 else "n") + ".", "dim")
            self.descargas.agregar(f"{n} {'canción' if n == 1 else 'canciones'} de Spotify", "omitido",
                                   "Ya las tenías" if n > 1 else "Ya la tenías")
        elif kind == "error":
            self.counts["error"] += 1
            self.write(f"✗ {msg[1]}", "bad")
            self.descargas.error(msg[1])
            explicados = [e for _, e in ERRORES_CONOCIDOS] + ["No encontré en YouTube"]
            if not any(e.lower() in msg[1].lower() for e in explicados):
                self.unexplained += 1  # error raro: puede arreglarse actualizando
        elif kind == "log":
            self.write(msg[1], "dim")
        elif kind == "jswarn":
            if not self.js_warned:
                self.js_warned = True
                self.write("Aviso: no encontré el complemento Deno en herramientas\\deno. "
                           "La mayoría de las descargas funcionan igual.", "dim")
        elif kind == "finish":
            cancelled = msg[1]
            self.set_running(False)
            c = self.counts
            if cancelled:
                self.descargas.cancelar()
            else:
                self.descargas.quitar_buscando()
            partes = []
            if c["ok"]:
                partes.append(f"{c['ok']} {'lista' if c['ok'] == 1 else 'listas'}")
            if c["skip"]:
                partes.append(f"{c['skip']} ya {'la tenías' if c['skip'] == 1 else 'las tenías'}")
            if c["error"]:
                partes.append(f"{c['error']} con error")
            resumen = " · ".join(partes) or "Nada nuevo"
            self.status.configure(text=("Cancelado · " if cancelled else "Descargas · ") + resumen)
            self.write(resumen, "bad" if c["error"] else "ok")
            if self.unexplained:
                self.aviso("Si fallan varios, ve a Ajustes → «Buscar actualización» y vuelve a "
                           "intentar.", "error")
            import reproductor
            audios = [p for p in self.bajados
                      if os.path.splitext(p)[1].lower() in reproductor.AUDIO_EXTS and os.path.exists(p)]
            if len(audios) > 1:  # con uno solo basta su botón «Reproducir» en la lista
                self.play_btn.configure(text=f"Reproducir todo ({len(audios)})")
                self.play_btn.pack(side="right", padx=(0, self.ui.px(6)))
            self.panel.descargas_terminadas()
            if not cancelled and c["ok"]:
                self.contar_para_apoyo()
        elif kind == "updated":
            _, estado, mensaje = msg
            self.updating = False
            self.update_btn.configure(text="Buscar actualización")
            self.set_running(self.running)
            if estado == "error":
                self.estado_motor.configure(text="No se pudo actualizar el descargador.")
                self.aviso(mensaje.split("\n\n")[0], "error")
                return
            if estado == "lista":
                version = versiones_instaladas(LIB_NEW).get("yt-dlp", "")
                if self.instalar_ahora():
                    mensaje = (f"Listo: el descargador ya está actualizado (yt-dlp {version}). "
                               "Puedes seguir descargando.")
            self.estado_motor.configure(text=mensaje.split(".")[0] + ".")
            self.aviso(mensaje, "ok")
        elif kind == "version_nueva":
            _, version, pagina = msg
            import webbrowser
            self.estado_motor.configure(text=f"★ Ya salió {APP_NAME} {version}.")
            self.dialogo("Hay una versión nueva",
                         f"Ya salió {APP_NAME} {version} (tienes la {APP_VERSION}). Descárgala y "
                         "descomprime el archivo encima de esta carpeta: tus ajustes, playlists y "
                         "letras se quedan como están.",
                         [("Descargar", lambda: webbrowser.open(pagina), "acento"),
                          ("Ahora no", None, "texto")], icono="descargar")
        elif kind == "auto_updated":
            _, estado, mensaje = msg
            self.auto_updating = False
            self.update_btn.configure(text="Buscar actualización")
            self.set_running(self.running)
            if estado == "lista":
                version = versiones_instaladas(LIB_NEW).get("yt-dlp", "")
                if self.instalar_ahora():
                    self.estado_motor.configure(text=f"✓ Descargador actualizado (yt-dlp {version}).")
                else:
                    self.estado_motor.configure(text="✓ Hay una versión nueva del descargador: se "
                                                     "usará al volver a abrir la app.")
            elif estado == "al_dia":
                self.estado_motor.configure(text="✓ Descargador al día.")
            else:
                self.estado_motor.configure(text="• " + mensaje.splitlines()[0])


def mostrar_ventana_abierta():
    """Si la app ya está abierta, la trae al frente en vez de abrir otra igual."""
    try:
        user32 = ctypes.windll.user32
        hwnd = user32.FindWindowW("TkTopLevel", APP_NAME)
        if not hwnd:
            return False
        if user32.IsIconic(hwnd):
            user32.ShowWindow(hwnd, 9)  # SW_RESTORE: la saca de la barra de tareas
        user32.SetForegroundWindow(hwnd)
        return True
    except Exception:
        return False


def main():
    if OTRA_VENTANA and mostrar_ventana_abierta():
        return
    root = tk.Tk()
    App(root)
    root.mainloop()


if __name__ == "__main__":
    main()
