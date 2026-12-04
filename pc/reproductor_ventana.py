# -*- coding: utf-8 -*-
"""Clipbag · el Reproductor en la ventana de la PC (lo mismo que en el celular):

  - pestaña «Reproductor»: Canciones / Audios / Videos, buscar, playlists, menú con clic derecho
  - barra abajo (mini reproductor) mientras suena algo, en cualquier pestaña
  - pantalla «Reproduciendo» con el color de la portada, letra sincronizada, romaji, ajuste de
    tiempo, «Probar otra versión» y temporizador para dormir
  - las teclas multimedia del teclado (▶❚❚ ⏭ ⏮) funcionan aunque la ventana esté minimizada
"""
import bisect
import ctypes
import io
import os
import queue
import random
import subprocess
import threading
import time
import tkinter as tk
import tkinter.font as tkfont
from ctypes import wintypes
from tkinter import messagebox, ttk

import reproductor as rp

# íconos de Windows (Segoe MDL2 Assets / Segoe Fluent Icons); si no están, símbolos normales
GLIFOS = {"play": "", "pausa": "", "anterior": "", "siguiente": "",
          "aleatorio": "", "repetir": "", "repetir1": "", "volumen": "",
          "mudo": "", "abajo": "", "mas": "", "nota": "",
          "ampliar": "", "luna": ""}
SIMBOLOS = {"play": "▶", "pausa": "❚❚", "anterior": "⏮", "siguiente": "⏭", "aleatorio": "⤮",
            "repetir": "↻", "repetir1": "↻¹", "volumen": "🔊", "mudo": "🔇", "abajo": "⌄",
            "mas": "⋯", "nota": "♪", "ampliar": "⤢", "luna": "☾"}
BLANCO, NEGRO = (255, 255, 255), (0, 0, 0)


def formato_tiempo(seg):
    seg = max(0, int(seg or 0))
    h, r = divmod(seg, 3600)
    m, s = divmod(r, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"


# ===================================================================== cola de reproducción
class Cola:
    """Lo que va a sonar, en orden o revuelto, con repetir (0 no, 1 todas, 2 esta)."""

    def __init__(self):
        self.items, self.orden, self.i = [], [], -1
        self.aleatorio, self.repetir = False, 0

    def actual(self):
        if 0 <= self.i < len(self.orden):
            return self.items[self.orden[self.i]]
        return None

    def poner(self, items, inicio=0, mezclar=None):
        self.items = list(items)
        if mezclar is not None:
            self.aleatorio = mezclar
        if not self.items:
            self.orden, self.i = [], -1
            return
        if mezclar and inicio is None:
            inicio = random.randrange(len(self.items))
        inicio = min(max(inicio or 0, 0), len(self.items) - 1)
        self._armar(inicio)

    def _armar(self, actual):
        n = len(self.items)
        if self.aleatorio:
            resto = [k for k in range(n) if k != actual]
            random.shuffle(resto)
            self.orden, self.i = [actual] + resto, 0
        else:
            self.orden, self.i = list(range(n)), actual

    def siguiente(self, auto=False):
        if not self.orden:
            return None
        if auto and self.repetir == 2:
            return self.actual()
        if self.i + 1 < len(self.orden):
            self.i += 1
        elif self.repetir == 1 or not auto:
            if self.aleatorio:
                ultimo = self.orden[self.i]
                self._armar(random.randrange(len(self.items)))
                if len(self.orden) > 1 and self.orden[0] == ultimo:
                    self.orden.append(self.orden.pop(0))
            else:
                self.i = 0
            if not auto or self.repetir == 1:
                return self.actual()
            return None
        else:
            return None
        return self.actual()

    def anterior(self):
        if not self.orden:
            return None
        if self.i > 0:
            self.i -= 1
        elif self.repetir == 1:
            self.i = len(self.orden) - 1
        return self.actual()

    def cambiar_aleatorio(self):
        self.aleatorio = not self.aleatorio
        if self.orden:
            self._armar(self.orden[self.i])

    def quitar(self, clave):
        actual = self.actual()
        quedan = [d for d in self.items if rp.clave_de(d["ruta"]) != clave]
        if len(quedan) == len(self.items):
            return
        if actual is not None and rp.clave_de(actual["ruta"]) != clave:
            self.items = quedan
            self._armar(self.items.index(actual))
        else:
            self.items, self.orden, self.i = quedan, [], -1


# ===================================================================== teclas multimedia
class TeclasMultimedia(threading.Thread):
    """▶❚❚, ⏭, ⏮ y ■ del teclado, aunque la ventana esté minimizada (solo mientras hay música)."""
    TECLAS = {0xB3: "alternar", 0xB0: "siguiente", 0xB1: "anterior", 0xB2: "parar"}

    def __init__(self, cola_eventos):
        super().__init__(daemon=True)
        self.q, self.hilo = cola_eventos, None

    def run(self):
        user32 = ctypes.windll.user32
        self.hilo = ctypes.windll.kernel32.GetCurrentThreadId()
        registradas = {}
        for n, (vk, accion) in enumerate(self.TECLAS.items(), 1):
            if user32.RegisterHotKey(None, n, 0x4000, vk):  # MOD_NOREPEAT
                registradas[n] = accion
        msg = wintypes.MSG()
        while user32.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
            if msg.message == 0x0312 and msg.wParam in registradas:  # WM_HOTKEY
                self.q.put(registradas[msg.wParam])
        for n in registradas:
            user32.UnregisterHotKey(None, n)

    def detener(self):
        if self.hilo:
            ctypes.windll.user32.PostThreadMessageW(self.hilo, 0x0012, 0, 0)  # WM_QUIT


# ===================================================================== control
class Control:
    """Une el motor de audio con la cola, el temporizador y lo guardado (volumen, aleatorio…)."""

    def __init__(self, bib):
        self.bib = bib
        self.motor = rp.Motor()
        self.cola = Cola()
        e = bib.estado
        self.motor.volumen = float(e.get("volumen", 0.8))
        self.cola.aleatorio = bool(e.get("aleatorio", False))
        self.cola.repetir = int(e.get("repetir", 0)) % 3
        self.temporizador = None   # hora (time.time) en que se apaga, o «fin» (al terminar esta)
        self.cambio = 0            # sube cada vez que cambia la canción
        self.error = None
        self._error_desde = 0
        self.teclas = None
        self.eventos = queue.Queue()

    def guardar(self):
        e = self.bib.estado
        e.update(volumen=round(self.motor.volumen, 3), aleatorio=self.cola.aleatorio,
                 repetir=self.cola.repetir)
        self.bib.guardar_estado()

    def actual(self):
        return self.cola.actual()

    def sonando(self):
        return self.motor.estado == "sonando"

    def reproducir(self, items, inicio=0, mezclar=None):
        self.cola.poner(items, inicio, mezclar)
        self._cargar(self.cola.actual())
        self.guardar()

    def _cargar(self, item, pausado=False):
        self.error = None
        if item is None:
            self.motor.parar()
        else:
            self.motor.abrir(item["ruta"], item.get("dur") or 0, pausado=pausado)
            if self.teclas is None:
                self.teclas = TeclasMultimedia(self.eventos)
                self.teclas.start()
        self.cambio += 1

    def alternar(self):
        if self.actual() is None:
            return
        if self.motor.ruta is None:
            self._cargar(self.actual())
        else:
            self.motor.alternar()

    def siguiente(self):
        self._cargar(self.cola.siguiente())

    def anterior(self):
        if self.motor.posicion() > 3 or self.cola.i == 0 and self.cola.repetir != 1:
            self.motor.saltar(0)
            return
        self._cargar(self.cola.anterior())

    def ir(self, seg):
        if self.motor.ruta is None and self.actual() is not None:
            self.motor.abrir(self.actual()["ruta"], self.actual().get("dur") or 0, desde=seg)
        else:
            self.motor.saltar(seg)

    def poner_volumen(self, v):
        self.motor.poner_volumen(v)

    def cambiar_aleatorio(self):
        self.cola.cambiar_aleatorio()
        self.guardar()

    def cambiar_repetir(self):
        self.cola.repetir = (self.cola.repetir + 1) % 3
        self.guardar()

    def quitar(self, ruta):
        """Antes de borrar un archivo: si está sonando, pasa a la siguiente y lo saca de la cola."""
        k = rp.clave_de(ruta)
        actual = self.actual()
        era_actual = actual is not None and rp.clave_de(actual["ruta"]) == k
        if not era_actual:
            self.cola.quitar(k)
            return
        estaba_sonando = self.sonando()
        self.motor.parar()
        if len(self.cola.items) > 1:
            self.cola.siguiente()  # la que seguía pasa a ser la actual
        self.cola.quitar(k)
        nueva = self.cola.actual()
        if nueva is not None and rp.clave_de(nueva["ruta"]) != k:
            self._cargar(nueva, pausado=not estaba_sonando)
        else:
            self.cola.items, self.cola.orden, self.cola.i = [], [], -1
            self.cambio += 1

    def poner_temporizador(self, minutos):
        if minutos is None:
            self.temporizador = None
        elif minutos == "fin":
            self.temporizador = "fin"
        else:
            self.temporizador = time.time() + minutos * 60

    def tick(self):
        """Lo llama la ventana unas 5 veces por segundo."""
        while True:
            try:
                accion = self.eventos.get_nowait()
            except queue.Empty:
                break
            if accion == "alternar":
                self.alternar()
            elif accion == "siguiente" and self.actual() is not None:
                self.siguiente()
            elif accion == "anterior" and self.actual() is not None:
                self.anterior()
            elif accion == "parar":
                self.motor.pausar()
        m = self.motor
        if m.error and self.error is None:
            self.error, self._error_desde = m.error, time.time()
        if self.error and m.termino and time.time() - self._error_desde > 2.5:
            # no se pudo reproducir: si hay más, sigue con la próxima
            if len(self.cola.items) > 1:
                self._cargar(self.cola.siguiente(auto=True) or None)
            else:
                m.termino = False
            return
        if m.termino and not self.error:
            m.termino = False
            if self.temporizador == "fin":
                self.temporizador = None
                m.base = 0.0  # queda lista para empezar de nuevo
                return
            siguiente = self.cola.siguiente(auto=True)
            if siguiente is not None:
                self._cargar(siguiente)
            else:  # terminó la lista: queda en la primera, en pausa
                self.cola.i = 0 if self.cola.orden else -1
                if self.actual() is not None:
                    self._cargar(self.actual(), pausado=True)
        if isinstance(self.temporizador, float) and time.time() >= self.temporizador:
            self.temporizador = None
            m.pausar()

    def cerrar(self):
        self.motor.parar()
        if self.teclas:
            self.teclas.detener()
        self.guardar()


# ===================================================================== imágenes
def _imagen(datos):
    if not datos:
        return None
    try:
        from PIL import Image
        img = Image.open(io.BytesIO(datos))
        img.load()
        return img.convert("RGB")
    except Exception:
        return None


def imagen_de(item):
    if item.get("tipo") == "video":
        ruta = rp.miniatura_video(item["ruta"])
        if ruta:
            try:
                with open(ruta, "rb") as f:
                    return _imagen(f.read())
            except OSError:
                return None
        return None
    if not item.get("portada"):
        return None
    return _imagen(rp.portada_bytes(item["ruta"]))


def cuadrada(img, lado, radio=0, fondo=None):
    """Recorta al centro en cuadrado, la achica y redondea las esquinas (PIL RGBA)."""
    from PIL import Image, ImageDraw
    w, h = img.size
    m = min(w, h)
    img = img.crop(((w - m) // 2, (h - m) // 2, (w - m) // 2 + m, (h - m) // 2 + m))
    img = img.resize((lado, lado), Image.LANCZOS).convert("RGBA")
    if radio:
        mascara = Image.new("L", (lado * 3, lado * 3), 0)
        ImageDraw.Draw(mascara).rounded_rectangle((0, 0, lado * 3 - 1, lado * 3 - 1), radio * 3, fill=255)
        img.putalpha(mascara.resize((lado, lado), Image.LANCZOS))
    if fondo is not None:
        base = Image.new("RGBA", (lado, lado), fondo + (255,))
        base.alpha_composite(img)
        img = base
    return img


def miniatura(img, lado, alto=None, radio=0):
    """Para la lista: videos en 16:9, el resto cuadrado."""
    from PIL import Image, ImageDraw
    if alto is None:
        return cuadrada(img, lado, radio)
    w, h = img.size
    objetivo = lado / alto
    if w / h > objetivo:
        nw = int(h * objetivo)
        img = img.crop(((w - nw) // 2, 0, (w - nw) // 2 + nw, h))
    else:
        nh = int(w / objetivo)
        img = img.crop((0, (h - nh) // 2, w, (h - nh) // 2 + nh))
    img = img.resize((lado, alto), Image.LANCZOS).convert("RGBA")
    if radio:
        mascara = Image.new("L", (lado * 3, alto * 3), 0)
        ImageDraw.Draw(mascara).rounded_rectangle((0, 0, lado * 3 - 1, alto * 3 - 1), radio * 3, fill=255)
        img.putalpha(mascara.resize((lado, alto), Image.LANCZOS))
    return img


def rectangulo_redondo(canvas, x1, y1, x2, y2, r, **kw):
    r = max(0, min(r, (x2 - x1) / 2, (y2 - y1) / 2))
    p = [x1 + r, y1, x2 - r, y1, x2, y1, x2, y1 + r, x2, y2 - r, x2, y2, x2 - r, y2,
         x1 + r, y2, x1, y2, x1, y2 - r, x1, y1 + r, x1, y1]
    return canvas.create_polygon(p, smooth=True, **kw)


def recortar(texto, fuente, ancho):
    if ancho <= 0:
        return ""
    if fuente.measure(texto) <= ancho:
        return texto
    while texto and fuente.measure(texto + "…") > ancho:
        texto = texto[:-1]
    return texto.rstrip() + "…"


# ===================================================================== el panel completo
class PanelReproductor:
    def __init__(self, app, padre_lista, padre_barra, antes_de, carpetas):
        """antes_de(): el widget antes del cual va la barra de abajo; carpetas(): (música, videos)."""
        self.app = app
        self.root = app.root
        self.s = self.root.winfo_fpixels("1i") / 96
        self.carpetas = carpetas
        self.bib = rp.Biblioteca(*carpetas())
        self.ctl = Control(self.bib)
        self.c = None
        fam = set(tkfont.families(self.root))
        self.icon_fam = next((f for f in ("Segoe Fluent Icons", "Segoe MDL2 Assets") if f in fam), None)
        self.ico = GLIFOS if self.icon_fam else SIMBOLOS
        self.cargado = False
        self.cargando = False
        self.que = tk.StringVar(value="canciones")
        self.buscar = tk.StringVar()
        self.playlist = None          # playlist abierta
        self.filas = {}               # iid → item
        self.iid_de = {}              # clave → iid
        self.imgs = {}                # clave → PhotoImage (lista)
        self.pedidas = set()
        self.cola_imgs = queue.Queue()
        self.res_imgs = queue.Queue()
        self.res = queue.Queue()      # resultados de hilos (biblioteca, letras)
        threading.Thread(target=self._trabajador_imagenes, daemon=True).start()
        self.ultimo_cambio = -1
        self.icono_play = {}          # lienzo → dónde va su botón ▶/❚❚
        self.vista_abierta = False
        self.letra = None             # (ruta, Letra base) de lo que suena
        self.letra_mostrada = None
        self.letra_estado = "nada"    # nada / buscando / lista / ninguna / otro
        self.linea_actual = -2
        self.scroll_manual = 0
        self.portada = {"ruta": None, "img": None, "color": (40, 40, 46)}

        self._fuentes()
        self._construir_lista(padre_lista)
        self._construir_barra(padre_barra, antes_de)
        self._construir_vista()
        self.root.bind_all("<space>", self._tecla_espacio, add="+")
        self.root.bind("<Escape>", lambda e: self.cerrar_vista(), add="+")
        self.root.after(200, self._tick)

    def px(self, n):
        return int(round(n * self.s))

    def _fuentes(self):
        f = tkfont.Font
        self.f_titulo = f(family="Segoe UI Semibold", size=18)
        self.f_sub = f(family="Segoe UI", size=12)
        self.f_barra_t = f(family="Segoe UI Semibold", size=10)
        self.f_barra_s = f(family="Segoe UI", size=9)
        self.f_peq = f(family="Segoe UI", size=8)
        self.f_chip = f(family="Segoe UI Semibold", size=9)
        self.f_letra = f(family="Segoe UI Semibold", size=16)
        self.f_letra_t = f(family="Segoe UI Semibold", size=12)
        self.f_cab = f(family="Segoe UI", size=8, weight="bold")
        fam = self.icon_fam or "Segoe UI Symbol"
        self.f_ico = f(family=fam, size=12)
        self.f_ico_peq = f(family=fam, size=10)
        self.f_ico_play = f(family=fam, size=14)
        self.f_ico_grande = f(family=fam, size=18)
        self.f_ico_play_g = f(family=fam, size=20)

    # ================================================================ lista (pestaña)
    def _construir_lista(self, padre):
        self.frame = ttk.Frame(padre)
        arriba = ttk.Frame(self.frame)
        arriba.pack(fill="x", pady=(0, 10))
        for valor, texto in (("canciones", "Canciones"), ("audios", "Audios"), ("videos", "Videos")):
            ttk.Radiobutton(arriba, text=texto, value=valor, variable=self.que,
                            style="Pill.TRadiobutton", command=self._cambiar_que
                            ).pack(side="left", padx=(0, 6))
        self.entrada = ttk.Entry(arriba, textvariable=self.buscar, width=28)
        self.entrada.pack(side="right")
        ttk.Label(arriba, text="Buscar:", style="Muted.TLabel").pack(side="right", padx=(0, 6))
        self.buscar.trace_add("write", lambda *a: self._refrescar_lista())

        self.cab_playlist = ttk.Frame(self.frame)  # cuando hay una playlist abierta
        ttk.Button(self.cab_playlist, text="‹  Volver", command=self.cerrar_playlist).pack(side="left")
        self.lbl_playlist = ttk.Label(self.cab_playlist, style="Heading.TLabel")
        self.lbl_playlist.pack(side="left", padx=(12, 0))
        ttk.Button(self.cab_playlist, text="Eliminar playlist",
                   command=self._borrar_playlist).pack(side="right")
        ttk.Button(self.cab_playlist, text="Cambiar nombre…",
                   command=self._renombrar_playlist).pack(side="right", padx=(0, 6))

        acciones = ttk.Frame(self.frame)
        acciones.pack(fill="x", pady=(0, 8))
        self.acciones = acciones
        self.btn_play = ttk.Button(acciones, text="▶  Reproducir", style="Accent.TButton",
                                   command=lambda: self._reproducir_todo(False))
        self.btn_play.pack(side="left")
        self.btn_mezcla = ttk.Button(acciones, text="⤮  Aleatorio", padding=(16, 7),
                                     command=lambda: self._reproducir_todo(True))
        self.btn_mezcla.pack(side="left", padx=(8, 0))
        self.lbl_cuantas = ttk.Label(acciones, style="Muted.TLabel")
        self.lbl_cuantas.pack(side="right")

        # playlists: una tira de tarjetas que se recorre con la rueda del ratón
        self.zona_pl = ttk.Frame(self.frame)
        ttk.Label(self.zona_pl, text="Tus playlists", style="Total.TLabel").pack(anchor="w")
        self.tira = tk.Canvas(self.zona_pl, height=self.px(50), highlightthickness=0, bd=0)
        self.tira.pack(fill="x", pady=(4, 8))
        self.tira.bind("<Configure>", lambda e: self._dibujar_tira())
        self.tira.bind("<MouseWheel>", lambda e: self.tira.xview_scroll(-1 if e.delta > 0 else 1, "units"))
        self.tira.configure(xscrollincrement=self.px(40))

        cuerpo = ttk.Frame(self.frame)
        cuerpo.pack(fill="both", expand=True)
        self.cuerpo = cuerpo
        self.tree = ttk.Treeview(cuerpo, columns=("titulo", "artista", "dur"), show="tree headings",
                                 style="Lista.Treeview", selectmode="browse")
        self.tree.heading("titulo", text="Título", anchor="w")
        self.tree.heading("artista", text="Artista", anchor="w")
        self.tree.heading("dur", text="Duración", anchor="e")
        self.tree.column("#0", width=self.px(64), stretch=False, anchor="center")
        self.tree.column("titulo", width=self.px(360), anchor="w")
        self.tree.column("artista", width=self.px(180), anchor="w")
        self.tree.column("dur", width=self.px(80), stretch=False, anchor="e")
        self.scroll = ttk.Scrollbar(cuerpo, command=self.tree.yview)
        self.tree.configure(yscrollcommand=self.scroll.set)
        self.tree.bind("<Double-1>", self._doble_clic)
        self.tree.bind("<Return>", lambda e: self._abrir_seleccion())
        self.tree.bind("<Button-3>", self._menu_fila)
        self.tree.bind("<Delete>", lambda e: self._eliminar_seleccion())
        self.vacio = ttk.Label(cuerpo, style="Muted.TLabel", justify="center", anchor="center")
        self.pista = ttk.Label(self.frame, style="Muted.TLabel",
                               text="Doble clic para reproducir · clic derecho para más opciones "
                                    "(playlists, mover, eliminar) · barra espaciadora: pausa")
        self.pista.pack(side="bottom", anchor="w", pady=(6, 0))

    def al_mostrar(self):
        """La ventana muestra la pestaña: se leen (o releen) las carpetas en segundo plano."""
        self.recargar()

    def recargar(self):
        if self.cargando:
            self._recargar_otra_vez = True
            return
        self.cargando, self._recargar_otra_vez = True, False
        self.bib.carpetas_musica, self.bib.carpetas_video = self.carpetas()
        if not self.cargado:
            self._mostrar_vacio("Cargando tu música…")

        def tarea():
            try:
                self.bib.cargar()
            except Exception:
                pass
            self.res.put(("biblioteca",))

        threading.Thread(target=tarea, daemon=True).start()

    def _cambiar_que(self):
        self.playlist = None
        self.cab_playlist.pack_forget()
        self._refrescar_lista()

    def _items_vista(self):
        que = self.que.get()
        if self.playlist is not None:
            items = self.bib.canciones_de(self.playlist, que == "audios")
            b = rp.sin_acentos(self.buscar.get().strip())
            if b:
                items = [d for d in items if b in rp.sin_acentos(f"{d['titulo']} {d.get('artista', '')}")]
            return items
        return self.bib.lista(que, self.buscar.get().strip())

    def _refrescar_lista(self):
        if not self.cargado:
            return
        que = self.que.get()
        items = self._items_vista()
        self.tree.delete(*self.tree.get_children())
        self.filas.clear()
        self.iid_de.clear()
        es_video = que == "videos"
        self.btn_play.configure(text="▶  Reproducir" if not es_video else "▶  Ver el más nuevo")
        if es_video:
            self.btn_mezcla.pack_forget()
        elif not self.btn_mezcla.winfo_ismapped():
            self.btn_mezcla.pack(side="left", padx=(8, 0), after=self.btn_play)
        mostrar_pl = que != "videos" and self.playlist is None and not self.buscar.get().strip()
        if mostrar_pl:
            self.zona_pl.pack(fill="x", before=self.cuerpo)
            self._dibujar_tira()
        else:
            self.zona_pl.pack_forget()
        sonando = self.ctl.actual()
        clave_sonando = rp.clave_de(sonando["ruta"]) if sonando else None
        for d in items:
            k = rp.clave_de(d["ruta"])
            img = self.imgs.get(k)
            titulo = d["titulo"]
            iid = self.tree.insert("", "end", text="", image=img if img else "",
                                   values=(("♫  " if k == clave_sonando else "") + titulo,
                                           d.get("artista") or "—", formato_tiempo(d.get("dur"))),
                                   tags=("sonando",) if k == clave_sonando else ())
            self.filas[iid] = d
            self.iid_de[k] = iid
            if img is None and k not in self.pedidas and (d.get("portada") or d["tipo"] == "video"):
                self.pedidas.add(k)
                self.cola_imgs.put(d)
        n = len(items)
        palabra = {"canciones": ("canción", "canciones"), "audios": ("audio", "audios"),
                   "videos": ("video", "videos")}[que]
        self.lbl_cuantas.configure(text=f"{n} {palabra[0] if n == 1 else palabra[1]}")
        self.btn_play.configure(state="normal" if n else "disabled")
        self.btn_mezcla.configure(state="normal" if n > 1 else "disabled")
        if n:
            self.vacio.place_forget()
            self.tree.pack(side="left", fill="both", expand=True)
            self.scroll.pack(side="right", fill="y")
        elif self.buscar.get().strip():
            self._mostrar_vacio("No encontré nada con esa búsqueda.")
        elif self.playlist is not None:
            self._mostrar_vacio("Esta playlist está vacía.\nAgrega con clic derecho sobre cualquier "
                                + ("audio." if que == "audios" else "canción."))
        elif que == "canciones":
            self._mostrar_vacio("Aún no tienes canciones.\nLo que bajes en la pestaña Música "
                                "aparecerá aquí, listo para escuchar.")
        elif que == "audios":
            self._mostrar_vacio("No hay otros audios.\nAquí van los audios que no son canciones: "
                                "«Solo el audio» de Videos (ASMR, podcasts),\nclips de menos de un "
                                "minuto y efectos de sonido. También puedes mandar aquí cualquier "
                                "canción con clic derecho.")
        else:
            self._mostrar_vacio("Aún no tienes videos.\nLos videos que bajes en la pestaña Videos "
                                "aparecerán aquí.")

    def _mostrar_vacio(self, texto):
        self.tree.pack_forget()
        self.scroll.pack_forget()
        self.vacio.configure(text=texto, wraplength=self.px(600))
        self.vacio.place(relx=0.5, rely=0.35, anchor="center")

    # ---------- tira de playlists
    def _dibujar_tira(self):
        if not self.c:
            return
        t, c = self.tira, self.c
        t.delete("all")
        t.configure(bg=c["bg"])
        audios = self.que.get() == "audios"
        tarjetas = [("+  Nueva playlist", None, None)]
        for nombre in self.bib.playlists(audios):
            n = len(self.bib.canciones_de(nombre, audios))
            palabra = ("audio" if n == 1 else "audios") if audios else ("canción" if n == 1 else "canciones")
            tarjetas.append((nombre, f"{n} {palabra}", nombre))
        x, h = 0, self.px(46)
        for texto, sub, nombre in tarjetas:
            ancho = max(self.f_barra_t.measure(texto), self.f_peq.measure(sub or "")) + self.px(28)
            ancho = min(ancho, self.px(220))
            tag = f"pl{x}"
            fondo = rectangulo_redondo(t, x, 2, x + ancho, h, self.px(10), fill=c["surface"],
                                       outline=c["border"], tags=(tag,))
            if sub is None:
                t.create_text(x + ancho / 2, h / 2 + 1, text=texto, fill=c["accent"],
                              font=self.f_barra_t, tags=(tag,))
            else:
                t.create_text(x + self.px(14), self.px(16), text=recortar(texto, self.f_barra_t, ancho - self.px(24)),
                              anchor="w", fill=c["text"], font=self.f_barra_t, tags=(tag,))
                t.create_text(x + self.px(14), self.px(33), text=sub, anchor="w", fill=c["muted"],
                              font=self.f_peq, tags=(tag,))
            accion = (lambda n=nombre: self.abrir_playlist(n)) if nombre else self._nueva_playlist
            t.tag_bind(tag, "<Button-1>", lambda e, a=accion: a())
            t.tag_bind(tag, "<Enter>", lambda e, f=fondo: (t.itemconfigure(f, fill=c["hover"]),
                                                           t.configure(cursor="hand2")))
            t.tag_bind(tag, "<Leave>", lambda e, f=fondo: (t.itemconfigure(f, fill=c["surface"]),
                                                           t.configure(cursor="")))
            x += ancho + self.px(10)
        t.configure(scrollregion=(0, 0, x, h + 2))

    def abrir_playlist(self, nombre):
        self.playlist = nombre
        self.buscar.set("")
        self.lbl_playlist.configure(text=nombre)
        self.cab_playlist.pack(fill="x", pady=(0, 10), before=self.acciones)
        self._refrescar_lista()

    def cerrar_playlist(self):
        self.playlist = None
        self.cab_playlist.pack_forget()
        self._refrescar_lista()

    def _nueva_playlist(self, agregar=None):
        audios = self.que.get() == "audios" if agregar is None else self.bib.es_otro_audio(agregar)
        nombre = self.pedir_texto("Nueva playlist", "Nombre de la playlist:", "",
                                  self.bib.playlists(audios))
        if not nombre:
            return
        self.bib.crear_playlist(nombre, audios)
        if agregar is not None:
            self.bib.agregar_a_playlist(nombre, agregar["ruta"], audios)
        self._refrescar_lista()

    def _renombrar_playlist(self):
        if self.playlist is None:
            return
        audios = self.que.get() == "audios"
        otras = [n for n in self.bib.playlists(audios) if n != self.playlist]
        nuevo = self.pedir_texto("Cambiar nombre", "Nombre nuevo de la playlist:", self.playlist, otras)
        if nuevo and self.bib.renombrar_playlist(self.playlist, nuevo, audios):
            self.playlist = " ".join(nuevo.split())
            self.lbl_playlist.configure(text=self.playlist)
            self._refrescar_lista()

    def _borrar_playlist(self):
        if self.playlist is None:
            return
        if messagebox.askyesno("Eliminar playlist", f"¿Eliminar la playlist «{self.playlist}»?\n"
                               "Las canciones no se borran, solo la lista.", parent=self.root):
            self.bib.borrar_playlist(self.playlist, self.que.get() == "audios")
            self.cerrar_playlist()

    def pedir_texto(self, titulo, texto, inicial, existentes=()):
        """Ventanita para escribir un nombre (con los colores de la app)."""
        c = self.c
        win = tk.Toplevel(self.root)
        win.title(titulo)
        win.transient(self.root)
        win.resizable(False, False)
        win.configure(bg=c["bg"])
        cuerpo = ttk.Frame(win, padding=(18, 14))
        cuerpo.pack(fill="both", expand=True)
        ttk.Label(cuerpo, text=texto).pack(anchor="w")
        valor = tk.StringVar(value=inicial)
        e = ttk.Entry(cuerpo, textvariable=valor, width=40)
        e.pack(fill="x", pady=(6, 4))
        aviso = ttk.Label(cuerpo, text="", foreground=c["bad"])
        aviso.pack(anchor="w")
        res = {"v": None}

        def aceptar(_e=None):
            v = " ".join(valor.get().split())
            if not v:
                return
            if v in existentes:
                aviso.configure(text="Ya tienes una playlist con ese nombre.")
                return
            res["v"] = v
            win.destroy()

        botones = ttk.Frame(cuerpo)
        botones.pack(fill="x", pady=(8, 0))
        ttk.Button(botones, text="Cancelar", command=win.destroy).pack(side="right")
        ttk.Button(botones, text="Aceptar", style="Accent.TButton", command=aceptar
                   ).pack(side="right", padx=(0, 8))
        e.bind("<Return>", aceptar)
        e.bind("<Escape>", lambda _e: win.destroy())
        e.select_range(0, "end")
        e.focus_set()
        self.app.titulo_oscuro(win)
        win.update_idletasks()
        x = self.root.winfo_rootx() + (self.root.winfo_width() - win.winfo_width()) // 2
        y = self.root.winfo_rooty() + (self.root.winfo_height() - win.winfo_height()) // 3
        win.geometry(f"+{x}+{y}")
        win.grab_set()
        self.root.wait_window(win)
        return res["v"]

    # ---------- acciones sobre la lista
    def _reproducir_todo(self, mezclar):
        items = self._items_vista()
        if not items:
            return
        if self.que.get() == "videos":
            self._abrir_video(items[0])
            return
        self.ctl.reproducir(items, None if mezclar else 0, mezclar)

    def _doble_clic(self, e):
        iid = self.tree.identify_row(e.y)
        if iid:
            self.tree.selection_set(iid)
            self._abrir_seleccion()

    def _abrir_seleccion(self):
        sel = self.tree.selection()
        if not sel or sel[0] not in self.filas:
            return
        d = self.filas[sel[0]]
        if d["tipo"] == "video":
            self._abrir_video(d)
            return
        items = [self.filas[i] for i in self.tree.get_children() if i in self.filas]
        self.ctl.reproducir(items, items.index(d))

    def _abrir_video(self, d):
        """Los videos se abren en el reproductor de video de Windows (pantalla completa,
        subtítulos, etc.). Si suena música, se pausa."""
        self.ctl.motor.pausar()
        try:
            os.startfile(d["ruta"])
        except OSError as e:
            messagebox.showerror("Video", f"No se pudo abrir el video:\n{e}", parent=self.root)

    def _menu_fila(self, e):
        iid = self.tree.identify_row(e.y)
        if not iid or iid not in self.filas:
            return
        self.tree.selection_set(iid)
        self.tree.focus(iid)
        d = self.filas[iid]
        m = self._menu()
        if d["tipo"] == "video":
            m.add_command(label="Ver video", command=lambda: self._abrir_video(d))
        else:
            m.add_command(label="Reproducir", command=self._abrir_seleccion)
            m.add_cascade(label="Agregar a una playlist", menu=self._submenu_playlists(m, d))
            if self.playlist is not None:
                m.add_command(label="Quitar de esta playlist", command=lambda: (
                    self.bib.quitar_de_playlist(self.playlist, d["ruta"], self.que.get() == "audios"),
                    self._refrescar_lista()))
            otro = self.bib.es_otro_audio(d)
            m.add_command(label="Mover a Canciones" if otro else "Mover a Audios",
                          command=lambda: self._mover(d, not otro))
        m.add_command(label="Mostrar en la carpeta", command=lambda: self._mostrar_en_carpeta(d))
        m.add_separator()
        m.add_command(label="Eliminar de la computadora…", command=lambda: self._eliminar(d))
        m.tk_popup(e.x_root, e.y_root)

    def _menu(self):
        c = self.c
        return tk.Menu(self.root, tearoff=False, bg=c["surface"], fg=c["text"],
                       activebackground=c["accent"], activeforeground=c["accent_text"],
                       bd=0, relief="flat", font=("Segoe UI", 10))

    def _submenu_playlists(self, padre, d):
        audios = self.bib.es_otro_audio(d)
        sub = self._menu()
        sub.add_command(label="+ Nueva playlist…", command=lambda: self._nueva_playlist(d))
        nombres = list(self.bib.playlists(audios))
        if nombres:
            sub.add_separator()
        for n in nombres:
            sub.add_command(label=n, command=lambda n=n: (
                self.bib.agregar_a_playlist(n, d["ruta"], audios), self._dibujar_tira()))
        return sub

    def _mover(self, d, a_audios):
        self.bib.poner_tipo(d["ruta"], a_audios)
        self._refrescar_lista()
        self._actualizar_vista(forzar=True)

    def _mostrar_en_carpeta(self, d):
        try:
            subprocess.Popen(["explorer", "/select,", os.path.normpath(d["ruta"])])
        except OSError:
            pass

    def _eliminar_seleccion(self):
        sel = self.tree.selection()
        if sel and sel[0] in self.filas:
            self._eliminar(self.filas[sel[0]])

    def _eliminar(self, d):
        que = "video" if d["tipo"] == "video" else "archivo"
        if not messagebox.askyesno(
                "Eliminar de la computadora",
                f"«{d['titulo']}» se borrará de la computadora para siempre (no va a la Papelera), "
                "junto con su letra guardada, su lugar en tus playlists y la marca de «ya lo bajé» "
                f"(así podrás volver a bajarlo si quieres).\n\nNo se puede deshacer. ¿Eliminar este {que}?",
                icon="warning", parent=self.root):
            return
        self.ctl.quitar(d["ruta"])
        try:
            self.bib.borrar_sin_rastro(d["ruta"])
        except OSError as e:
            messagebox.showerror("Eliminar", "No se pudo borrar el archivo (¿está abierto en otro "
                                 f"programa?).\n\n{e}", parent=self.root)
            return
        self.imgs.pop(rp.clave_de(d["ruta"]), None)
        self._refrescar_lista()

    def _tecla_espacio(self, e):
        w = e.widget
        if isinstance(w, (tk.Entry, ttk.Entry)) or (isinstance(w, tk.Text) and w is not self.texto):
            return None
        if isinstance(w, (ttk.Button, tk.Button)):
            return None
        if self.ctl.actual() is None:
            return None
        if self.app.section != "reproductor" and not self.vista_abierta:
            return None
        self.ctl.alternar()
        return "break"

    # ---------- portadas de la lista (en segundo plano)
    def _trabajador_imagenes(self):
        while True:
            d = self.cola_imgs.get()
            try:
                img = imagen_de(d)
                if img is not None:
                    lado = self.px(44)
                    if d["tipo"] == "video":
                        img = miniatura(img, self.px(64), self.px(36), self.px(4))
                    else:
                        img = cuadrada(img, lado, self.px(5))
                self.res_imgs.put((rp.clave_de(d["ruta"]), img))
            except Exception:
                pass

    def _recibir_imagenes(self):
        from PIL import ImageTk
        for _ in range(40):
            try:
                k, img = self.res_imgs.get_nowait()
            except queue.Empty:
                return
            if img is None:
                continue
            foto = ImageTk.PhotoImage(img)
            self.imgs[k] = foto
            iid = self.iid_de.get(k)
            if iid and self.tree.exists(iid):
                self.tree.item(iid, image=foto)

    # ================================================================ barra de abajo
    def _construir_barra(self, padre, antes_de):
        self.barra = tk.Canvas(padre, height=self.px(76), highlightthickness=0, bd=0)
        self._barra_padre_antes = antes_de
        self.barra.bind("<Configure>", lambda e: self._dibujar_barra(True))
        self.barra_visible = False
        self.barra_img = None
        self.arrastre = None  # (canvas, inicio_x, ancho, valor) mientras se arrastra el progreso

    def _mostrar_barra(self, si):
        if si and not self.barra_visible and not self.vista_abierta:
            self.barra.pack(side="bottom", fill="x", pady=(10, 0), before=self._barra_padre_antes())
            self.barra_visible = True
        elif (not si or self.vista_abierta) and self.barra_visible:
            self.barra.pack_forget()
            self.barra_visible = False

    def _boton(self, cv, x, y, glifo, accion, fuente, color, tag, ayuda=None):
        i = cv.create_text(x, y, text=self.ico[glifo], font=fuente, fill=color, tags=(tag, "boton"))
        cv.tag_bind(i, "<Button-1>", lambda e: accion())
        cv.tag_bind(i, "<Enter>", lambda e: cv.configure(cursor="hand2"))
        cv.tag_bind(i, "<Leave>", lambda e: cv.configure(cursor=""))
        return i

    def _dibujar_barra(self, todo=False):
        cv, c = self.barra, self.c
        if not c:
            return
        item = self.ctl.actual()
        w, h = cv.winfo_width(), cv.winfo_height()
        if w < 50:
            return
        cv.delete("all")
        cv.configure(bg=c["surface"])
        cv.create_line(0, 0, w, 0, fill=c["border"])
        if item is None:
            return
        px = self.px
        lado = px(52)
        y0 = (h - lado) // 2
        foto = self._foto_portada(lado, px(6), c)
        if foto:
            cv.create_image(px(12), y0, image=foto, anchor="nw", tags=("abrir",))
        else:
            rectangulo_redondo(cv, px(12), y0, px(12) + lado, y0 + lado, px(6), fill=c["seg"], tags=("abrir",))
            cv.create_text(px(12) + lado / 2, y0 + lado / 2, text=self.ico["nota"], fill=c["muted"],
                           font=self.f_ico, tags=("abrir",))
        centro = w / 2
        ancho_txt = max(px(60), centro - px(150) - px(80))
        cv.create_text(px(76), h / 2 - px(10), anchor="w", tags=("abrir",), fill=c["text"],
                       font=self.f_barra_t, text=recortar(item["titulo"], self.f_barra_t, ancho_txt))
        sub = self.ctl.error or item.get("artista") or ""
        cv.create_text(px(76), h / 2 + px(10), anchor="w", tags=("abrir",),
                       fill=c["bad"] if self.ctl.error else c["muted"], font=self.f_barra_s,
                       text=recortar(sub, self.f_barra_s, ancho_txt))
        cv.tag_bind("abrir", "<Button-1>", lambda e: self.abrir_vista())
        cv.tag_bind("abrir", "<Enter>", lambda e: cv.configure(cursor="hand2"))
        cv.tag_bind("abrir", "<Leave>", lambda e: cv.configure(cursor=""))

        # controles al centro
        cy = h / 2 - px(10)
        col = lambda activo: c["accent"] if activo else c["muted"]
        self._boton(cv, centro - px(92), cy, "aleatorio", self._aleatorio, self.f_ico_peq,
                    col(self.ctl.cola.aleatorio), "b")
        self._boton(cv, centro - px(46), cy, "anterior", self.ctl.anterior, self.f_ico, c["text"], "b")
        r = px(17)
        cv.create_oval(centro - r, cy - r, centro + r, cy + r, fill=c["text"], outline="",
                       tags=("playb",))
        self.icono_play[cv] = (centro, cy, px(13), c["surface"], "playb")
        self._dibujar_icono_play(cv)
        cv.tag_bind("playb", "<Button-1>", lambda e: self.ctl.alternar())
        cv.tag_bind("playb", "<Enter>", lambda e: cv.configure(cursor="hand2"))
        cv.tag_bind("playb", "<Leave>", lambda e: cv.configure(cursor=""))
        self._boton(cv, centro + px(46), cy, "siguiente", self.ctl.siguiente, self.f_ico, c["text"], "b")
        rep = self.ctl.cola.repetir
        self._boton(cv, centro + px(92), cy, "repetir1" if rep == 2 else "repetir", self._repetir,
                    self.f_ico_peq, col(rep), "b")

        # progreso
        ancho_barra = min(px(460), w - 2 * px(300)) if w > px(900) else max(px(160), w * 0.34)
        x1, x2 = centro - ancho_barra / 2, centro + ancho_barra / 2
        yb = h / 2 + px(20)
        self.barra_prog = (x1, x2, yb)
        cv.create_text(x1 - px(8), yb, anchor="e", font=self.f_peq, fill=c["muted"], tags=("t1",))
        cv.create_text(x2 + px(8), yb, anchor="w", font=self.f_peq, fill=c["muted"], tags=("t2",),
                       text=formato_tiempo(item.get("dur")))
        cv.create_line(x1, yb, x2, yb, fill=c["border"], width=px(4), capstyle="round", tags=("pista",))
        cv.create_line(x1, yb, x1, yb, fill=c["text"], width=px(4), capstyle="round", tags=("lleno",))
        cv.create_oval(0, 0, 0, 0, fill=c["text"], outline="", state="hidden", tags=("perilla",))
        cv.create_rectangle(x1 - px(4), yb - px(8), x2 + px(4), yb + px(8), fill="", outline="",
                            tags=("zona",))
        self._enlazar_progreso(cv, "zona", x1, x2)

        # derecha: volumen, temporizador, ampliar
        xd = w - px(16)
        self._boton(cv, xd - px(6), h / 2, "ampliar", self.abrir_vista, self.f_ico_peq, c["muted"], "b")
        vol_x2 = xd - px(34)
        vol_x1 = vol_x2 - px(90)
        self._dibujar_volumen(cv, vol_x1, vol_x2, h / 2, c["muted"], c["text"], c["border"])
        self._boton(cv, vol_x1 - px(48), h / 2, "luna", lambda: self._menu_temporizador(cv),
                    self.f_ico_peq, c["accent"] if self.ctl.temporizador else c["muted"], "b")
        self._actualizar_progreso()

    def _dibujar_icono_play(self, cv):
        """▶ o ❚❚ dibujados (nítidos en cualquier pantalla, sin bordes de colores)."""
        datos = self.icono_play.get(cv)
        if not datos:
            return
        cx, cy, t, color, tag = datos
        cv.delete("icono_" + tag)
        tags = (tag, "icono_" + tag)
        if self.ctl.sonando():
            ancho, hueco = t * 0.3, t * 0.22
            for x in (cx - hueco / 2 - ancho, cx + hueco / 2):
                rectangulo_redondo(cv, x, cy - t / 2, x + ancho, cy + t / 2, ancho * 0.35,
                                   fill=color, outline="", tags=tags)
        else:
            x0 = cx - t * 0.36
            cv.create_polygon(x0, cy - t / 2, x0, cy + t / 2, x0 + t * 0.9, cy, fill=color,
                              outline=color, width=1, joinstyle="round", tags=tags)

    def _dibujar_volumen(self, cv, x1, x2, y, c_icono, c_lleno, c_pista):
        px = self.px
        v = self.ctl.motor.volumen
        icono = cv.create_text(x1 - px(14), y, text=self.ico["mudo" if v <= 0.001 else "volumen"],
                               font=self.f_ico_peq, fill=c_icono, tags=("vol",))
        cv.create_line(x1, y, x2, y, fill=c_pista, width=px(4), capstyle="round", tags=("vol",))
        lleno = cv.create_line(x1, y, x1 + (x2 - x1) * v, y, fill=c_lleno, width=px(4),
                               capstyle="round", tags=("vol",))
        zona = cv.create_rectangle(x1 - px(4), y - px(8), x2 + px(4), y + px(8), fill="", outline="")

        def poner(ex):
            nv = min(1.0, max(0.0, (ex - x1) / (x2 - x1)))
            self.ctl.poner_volumen(nv)
            cv.coords(lleno, x1, y, x1 + (x2 - x1) * nv, y)
            cv.itemconfigure(icono, text=self.ico["mudo" if nv <= 0.001 else "volumen"])

        def mudo(_e):
            if self.ctl.motor.volumen > 0.001:
                self._vol_antes = self.ctl.motor.volumen
                poner(x1)
            else:
                poner(x1 + (x2 - x1) * getattr(self, "_vol_antes", 0.8))
            self.ctl.guardar()

        cv.tag_bind(zona, "<Button-1>", lambda e: poner(e.x))
        cv.tag_bind(zona, "<B1-Motion>", lambda e: poner(e.x))
        cv.tag_bind(zona, "<ButtonRelease-1>", lambda e: self.ctl.guardar())
        cv.tag_bind(icono, "<Button-1>", mudo)
        for t in (zona, icono):
            cv.tag_bind(t, "<Enter>", lambda e: cv.configure(cursor="hand2"))
            cv.tag_bind(t, "<Leave>", lambda e: cv.configure(cursor=""))

    def _enlazar_progreso(self, cv, tag, x1, x2):
        def valor(ex):
            return min(1.0, max(0.0, (ex - x1) / (x2 - x1))) if x2 > x1 else 0.0

        def mover(e):
            self.arrastre = (cv, valor(e.x))
            self._actualizar_progreso()

        def soltar(e):
            v = valor(e.x)
            self.arrastre = None
            item = self.ctl.actual()
            if item and item.get("dur"):
                self.ctl.ir(v * item["dur"])
                self.linea_actual = -2
            self._actualizar_progreso()

        cv.tag_bind(tag, "<Button-1>", mover)
        cv.tag_bind(tag, "<B1-Motion>", mover)
        cv.tag_bind(tag, "<ButtonRelease-1>", soltar)
        cv.tag_bind(tag, "<Enter>", lambda e: (cv.configure(cursor="hand2"),
                                               cv.itemconfigure("perilla", state="normal")))
        cv.tag_bind(tag, "<Leave>", lambda e: (cv.configure(cursor=""),
                                               cv.itemconfigure("perilla", state="hidden")))

    def _actualizar_progreso(self):
        item = self.ctl.actual()
        dur = (item or {}).get("dur") or 0
        pos = self.ctl.motor.posicion() if item else 0
        for cv, datos in ((self.barra, getattr(self, "barra_prog", None)),
                          (self.lienzo, getattr(self, "vista_prog", None))):
            if not datos or not cv.winfo_ismapped():
                continue
            x1, x2, y = datos
            v = pos / dur if dur else 0
            if self.arrastre and self.arrastre[0] is cv:
                v = self.arrastre[1]
            v = min(1.0, max(0.0, v))
            xv = x1 + (x2 - x1) * v
            cv.coords("lleno", x1, y, xv, y)
            r = self.px(6)
            cv.coords("perilla", xv - r, y - r, xv + r, y + r)
            cv.itemconfigure("t1", text=formato_tiempo(v * dur if self.arrastre else pos))

    def _aleatorio(self):
        self.ctl.cambiar_aleatorio()
        self._redibujar()

    def _repetir(self):
        self.ctl.cambiar_repetir()
        self._redibujar()

    def _menu_temporizador(self, cv):
        m = self._menu()
        t = self.ctl.temporizador
        if t:
            texto = ("Se apagará al terminar esta canción" if t == "fin" else
                     f"Se apagará en {max(1, int((t - time.time()) // 60) + 1)} min")
            m.add_command(label=texto, state="disabled")
            m.add_command(label="Apagar el temporizador", command=lambda: self._temporizador(None))
            m.add_separator()
        for minutos in (15, 30, 45, 60, 90):
            m.add_command(label=f"En {minutos} minutos", command=lambda x=minutos: self._temporizador(x))
        m.add_command(label="Al terminar esta canción", command=lambda: self._temporizador("fin"))
        m.tk_popup(self.root.winfo_pointerx(), self.root.winfo_pointery())

    def _temporizador(self, valor):
        self.ctl.poner_temporizador(valor)
        self._redibujar()

    def _foto_portada(self, lado, radio, c, clave="barra"):
        """PhotoImage de la portada de lo que suena (guardada para que Tk no la pierda)."""
        img = self.portada["img"]
        if img is None:
            return None
        from PIL import ImageTk
        cache = self.portada.setdefault("fotos", {})
        k = (clave, lado, radio)
        if k not in cache:
            cache[k] = ImageTk.PhotoImage(cuadrada(img, lado, radio))
        return cache[k]

    # ================================================================ pantalla «Reproduciendo»
    def _construir_vista(self):
        self.lienzo = tk.Canvas(self.root, highlightthickness=0, bd=0)
        self.texto = tk.Text(self.lienzo, wrap="word", bd=0, highlightthickness=0, cursor="arrow",
                             font=self.f_letra, padx=self.px(4), pady=self.px(6),
                             spacing1=self.px(4), spacing3=self.px(10), state="disabled",
                             takefocus=0, exportselection=False)
        self.texto.bind("<MouseWheel>", lambda e: setattr(self, "scroll_manual", time.time()))
        self.texto.bind("<Button-1>", self._clic_letra)
        self.lienzo.bind("<Configure>", lambda e: self._programar_dibujo())
        self._dibujo_pendiente = None
        self.fondo_foto = None

    def abrir_vista(self):
        if self.ctl.actual() is None:
            return
        self.vista_abierta = True
        self._mostrar_barra(False)
        self.lienzo.place(x=0, y=0, relwidth=1, relheight=1)
        tk.Misc.lift(self.lienzo)  # (Canvas.lift sube dibujos, no la ventana)
        self.linea_actual = -2
        self._dibujar_vista()
        self.lienzo.focus_set()

    def cerrar_vista(self):
        if not self.vista_abierta:
            return
        self.vista_abierta = False
        self.lienzo.place_forget()
        self._mostrar_barra(self.ctl.actual() is not None)
        self._dibujar_barra()

    def _programar_dibujo(self):
        if self._dibujo_pendiente:
            self.root.after_cancel(self._dibujo_pendiente)
        self._dibujo_pendiente = self.root.after(60, self._dibujar_vista)

    def _colores_vista(self):
        base = self.portada["color"]
        return {"arriba": rp.mezclar(base, NEGRO, 0.15), "medio": rp.mezclar(base, NEGRO, 0.65),
                "tarjeta": rp.mezclar(base, NEGRO, 0.4), "base": base}

    def _dibujar_vista(self):
        self._dibujo_pendiente = None
        if not self.vista_abierta:
            return
        item = self.ctl.actual()
        if item is None:
            self.cerrar_vista()
            return
        cv, px = self.lienzo, self.px
        w, h = cv.winfo_width(), cv.winfo_height()
        if w < 100 or h < 100:
            return
        cv.delete("all")
        col = self._colores_vista()
        # fondo degradado con el color de la portada (como Spotify)
        from PIL import Image, ImageTk
        franja = Image.new("RGB", (1, 256))
        for yy in range(256):
            t = yy / 255
            franja.putpixel((0, yy), rp.mezclar(col["arriba"], col["medio"], t / 0.55) if t < 0.55
                            else rp.mezclar(col["medio"], (8, 8, 10), (t - 0.55) / 0.45))
        self.fondo_foto = ImageTk.PhotoImage(franja.resize((w, h), Image.BILINEAR))
        cv.create_image(0, 0, image=self.fondo_foto, anchor="nw")
        blanco, tenue = "#ffffff", rp.hexa(rp.mezclar(BLANCO, col["base"], 0.3))

        # arriba: cerrar, título de la pantalla y menú
        self._boton(cv, px(32), px(30), "abajo", self.cerrar_vista, self.f_ico_grande, blanco, "b")
        cv.create_text(w / 2, px(30), text="REPRODUCIENDO", fill=tenue, font=self.f_cab)
        self._boton(cv, w - px(32), px(30), "mas", lambda: self._menu_vista(item),
                    self.f_ico_grande, blanco, "b")

        es_otro = self.bib.es_otro_audio(item)
        con_letra = not es_otro
        margen = px(36)
        if con_letra:
            izq_ancho = min(px(440), max(px(300), w * 0.42))
            cx = margen + izq_ancho / 2
        else:
            izq_ancho = min(px(520), w - 2 * margen)
            cx = w / 2
        alto_util = h - px(70)
        lado = int(min(izq_ancho - px(20), alto_util - px(250), px(420)))
        lado = max(lado, px(120))
        y = px(64) + max(0, (alto_util - lado - px(230)) / 2)
        foto = self._foto_portada(lado, px(10), None, "vista")
        if foto:
            cv.create_image(cx, y, image=foto, anchor="n")
        else:
            rectangulo_redondo(cv, cx - lado / 2, y, cx + lado / 2, y + lado, px(10),
                               fill=rp.hexa(rp.mezclar(col["base"], BLANCO, 0.12)))
            cv.create_text(cx, y + lado / 2, text=self.ico["nota"], fill=tenue,
                           font=tkfont.Font(family=self.icon_fam or "Segoe UI Symbol", size=48))
        y += lado + px(22)
        x_izq = cx - lado / 2
        cv.create_text(x_izq, y, anchor="nw", fill=blanco, font=self.f_titulo,
                       text=recortar(item["titulo"], self.f_titulo, lado))
        y += px(34)
        sub = self.ctl.error or item.get("artista") or ""
        cv.create_text(x_izq, y, anchor="nw", fill="#ff9b9b" if self.ctl.error else tenue,
                       font=self.f_sub, text=recortar(sub, self.f_sub, lado))
        y += px(40)
        # progreso
        x1, x2 = x_izq, x_izq + lado
        self.vista_prog = (x1, x2, y)
        cv.create_line(x1, y, x2, y, fill=rp.hexa(rp.mezclar(col["base"], BLANCO, 0.3)),
                       width=px(4), capstyle="round")
        cv.create_line(x1, y, x1, y, fill=blanco, width=px(4), capstyle="round", tags=("lleno",))
        cv.create_oval(0, 0, 0, 0, fill=blanco, outline="", state="hidden", tags=("perilla",))
        cv.create_rectangle(x1 - px(4), y - px(9), x2 + px(4), y + px(9), fill="", outline="",
                            tags=("zona",))
        self._enlazar_progreso(cv, "zona", x1, x2)
        y += px(14)
        cv.create_text(x1, y, anchor="nw", fill=tenue, font=self.f_peq, tags=("t1",))
        cv.create_text(x2, y, anchor="ne", fill=tenue, font=self.f_peq,
                       text=formato_tiempo(item.get("dur")))
        y += px(44)
        # controles
        paso = lado / 4.6
        verde = lambda activo: rp.hexa(rp.mezclar(BLANCO, (244, 63, 94), 0.85)) if activo else tenue
        self._boton(cv, cx - paso * 2, y, "aleatorio", self._aleatorio, self.f_ico,
                    verde(self.ctl.cola.aleatorio), "b")
        self._boton(cv, cx - paso, y, "anterior", self.ctl.anterior, self.f_ico_grande, blanco, "b")
        r = px(30)
        cv.create_oval(cx - r, y - r, cx + r, y + r, fill=blanco, outline="", tags=("playv",))
        self.icono_play[cv] = (cx, y, px(22), "#000000", "playv")
        self._dibujar_icono_play(cv)
        cv.tag_bind("playv", "<Button-1>", lambda e: self.ctl.alternar())
        cv.tag_bind("playv", "<Enter>", lambda e: cv.configure(cursor="hand2"))
        cv.tag_bind("playv", "<Leave>", lambda e: cv.configure(cursor=""))
        self._boton(cv, cx + paso, y, "siguiente", self.ctl.siguiente, self.f_ico_grande, blanco, "b")
        rep = self.ctl.cola.repetir
        self._boton(cv, cx + paso * 2, y, "repetir1" if rep == 2 else "repetir", self._repetir,
                    self.f_ico, verde(rep), "b")
        y += px(48)
        self._dibujar_volumen(cv, cx - px(60), cx + px(80), y, tenue, blanco,
                              rp.hexa(rp.mezclar(col["base"], BLANCO, 0.3)))
        self._boton(cv, cx - px(100), y, "luna", lambda: self._menu_temporizador(cv), self.f_ico_peq,
                    verde(self.ctl.temporizador), "b")
        t = self.ctl.temporizador
        if t:
            texto = ("Se apagará al terminar esta canción" if t == "fin" else
                     f"Se apagará en {max(1, int((t - time.time()) // 60) + 1)} min")
            cv.create_text(cx, y + px(26), text=texto, fill=tenue, font=self.f_peq)

        # tarjeta de la letra
        if con_letra:
            lx1 = margen + izq_ancho + px(32)
            lx2, ly1, ly2 = w - margen, px(64), h - px(28)
            if lx2 - lx1 >= px(220):
                self._dibujar_tarjeta_letra(cv, lx1, ly1, lx2, ly2, col)
        self._actualizar_progreso()

    def _dibujar_tarjeta_letra(self, cv, x1, y1, x2, y2, col):
        px = self.px
        fondo = rp.hexa(col["tarjeta"])
        blanco = "#ffffff"
        tenue = rp.hexa(rp.mezclar(BLANCO, col["tarjeta"], 0.4))
        rectangulo_redondo(cv, x1, y1, x2, y2, px(14), fill=fondo, tags=("tarjeta",))
        cv.create_text(x1 + px(20), y1 + px(24), anchor="w", text="Letra", fill=blanco,
                       font=self.f_letra_t)
        # botones de la letra (a la derecha)
        letra = self.letra_mostrada
        sinc = bool(letra and letra.lineas)
        japonesa = bool(self.letra and rp.Romaji.tiene_japones(self.letra[1].texto))
        chips = []
        if self.letra_estado == "lista":
            if japonesa:
                chips.append(("Romaji", self._cambiar_romaji, self.bib.estado.get("romaji", True)))
            if sinc:
                chips += [("−0.5 s", lambda: self._ajustar(-500), False),
                          ("+0.5 s", lambda: self._ajustar(500), False)]
            chips.append(("Probar otra versión", self._otra_version, False))
        elif self.letra_estado == "ninguna":
            chips.append(("Buscar otra vez", self._otra_version, False))
        x = x2 - px(16)
        for texto, accion, activo in reversed(chips):
            ancho = self.f_chip.measure(texto) + px(22)
            tag = f"chip{x}"
            rect = rectangulo_redondo(cv, x - ancho, y1 + px(11), x, y1 + px(37), px(13),
                                      fill=blanco if activo else rp.hexa(rp.mezclar(col["tarjeta"], BLANCO, 0.14)),
                                      tags=(tag,))
            cv.create_text(x - ancho / 2, y1 + px(24), text=texto, font=self.f_chip,
                           fill="#000000" if activo else blanco, tags=(tag,))
            cv.tag_bind(tag, "<Button-1>", lambda e, a=accion: a())
            cv.tag_bind(tag, "<Enter>", lambda e: cv.configure(cursor="hand2"))
            cv.tag_bind(tag, "<Leave>", lambda e: cv.configure(cursor=""))
            x -= ancho + px(6)
        pie = ""
        if self.letra_estado == "lista" and letra:
            if letra.ajuste_ms:
                pie = f"Ajuste de tiempo: {letra.ajuste_ms / 1000:+.1f} s   ·   Reiniciar"
            elif not sinc:
                pie = "Esta letra no tiene tiempos: no se resalta mientras suena."
        alto_pie = px(30) if pie else px(8)
        if pie:
            p = cv.create_text(x1 + px(20), y2 - px(18), anchor="w", text=pie, fill=tenue,
                               font=self.f_barra_s, tags=("pie",))
            if letra.ajuste_ms:
                cv.tag_bind(p, "<Button-1>", lambda e: self._ajustar(None))
                cv.tag_bind(p, "<Enter>", lambda e: cv.configure(cursor="hand2"))
                cv.tag_bind(p, "<Leave>", lambda e: cv.configure(cursor=""))
        self.texto.configure(bg=fondo, fg=tenue, selectbackground=fondo, inactiveselectbackground=fondo,
                             selectforeground=tenue)
        self.texto.tag_configure("actual", foreground=blanco)
        self.texto.tag_configure("pasada", foreground=rp.hexa(rp.mezclar(BLANCO, col["tarjeta"], 0.25)))
        self.texto.tag_configure("plana", foreground=rp.hexa(rp.mezclar(BLANCO, col["tarjeta"], 0.1)))
        self.texto.tag_configure("aviso", foreground=tenue, font=self.f_letra_t)
        cv.create_window(x1 + px(16), y1 + px(48), anchor="nw", window=self.texto,
                         width=x2 - x1 - px(32), height=y2 - y1 - px(48) - alto_pie)
        self._llenar_letra()

    def _menu_vista(self, item):
        m = self._menu()
        m.add_cascade(label="Agregar a una playlist", menu=self._submenu_playlists(m, item))
        otro = self.bib.es_otro_audio(item)
        m.add_command(label="Mover a Canciones" if otro else "Mover a Audios",
                      command=lambda: self._mover(item, not otro))
        m.add_command(label="Temporizador para dormir…", command=lambda: self._menu_temporizador(self.lienzo))
        m.add_command(label="Mostrar en la carpeta", command=lambda: self._mostrar_en_carpeta(item))
        m.tk_popup(self.root.winfo_pointerx(), self.root.winfo_pointery())

    # ---------- letra
    def _pedir_letra(self, item, otra=False):
        ruta = item["ruta"]
        if not otra and self.bib.es_otro_audio(item):
            self.letra, self.letra_mostrada, self.letra_estado = None, None, "otro"
            return
        self.letra_estado = "buscando"
        self.letra_mostrada = None
        romaji = self.bib.estado.get("romaji", True)

        def tarea():
            try:
                if otra:
                    l = rp.otra_version(ruta, item["titulo"], item.get("artista", ""), item.get("dur") or 0)
                else:
                    l = rp.obtener_letra(ruta, item["titulo"], item.get("artista", ""), item.get("dur") or 0)
            except Exception:
                l = None
            mostrada = l
            if l is not None and romaji and rp.Romaji.tiene_japones(l.texto):
                try:
                    mostrada = rp.Romaji.letra(l)
                except Exception:
                    mostrada = l
            self.res.put(("letra", ruta, l, mostrada))

        threading.Thread(target=tarea, daemon=True).start()

    def _cambiar_romaji(self):
        self.bib.estado["romaji"] = not self.bib.estado.get("romaji", True)
        self.bib.guardar_estado()
        if not self.letra:
            return
        ruta, base = self.letra
        if not self.bib.estado["romaji"]:
            self.letra_mostrada = base
            self._redibujar_vista()
            return

        def tarea():
            try:
                m = rp.Romaji.letra(base)
            except Exception:
                m = base
            self.res.put(("letra", ruta, base, m))

        threading.Thread(target=tarea, daemon=True).start()

    def _ajustar(self, delta):
        if not self.letra or self.letra_mostrada is None:
            return
        ruta, base = self.letra
        nuevo = 0 if delta is None else max(-30000, min(30000, base.ajuste_ms + delta))
        base.ajuste_ms = nuevo
        if self.letra_mostrada is not base:
            self.letra_mostrada.ajuste_ms = nuevo
        rp.guardar_ajuste(ruta, nuevo)
        self.linea_actual = -2
        self._redibujar_vista()

    def _otra_version(self):
        item = self.ctl.actual()
        if item:
            self._pedir_letra(item, otra=True)
            self._redibujar_vista()

    def _llenar_letra(self):
        t = self.texto
        t.configure(state="normal")
        t.delete("1.0", "end")
        self.linea_actual = -2
        l = self.letra_mostrada
        if self.letra_estado == "buscando":
            t.insert("end", "Buscando la letra…", "aviso")
        elif self.letra_estado == "ninguna" or (self.letra_estado == "lista" and l is None):
            t.insert("end", "No encontramos la letra de esta canción.\n\nPuedes pulsar «Buscar "
                     "otra vez» más tarde.", "aviso")
        elif l is not None and l.lineas:
            for k, (ms, frase) in enumerate(l.lineas):
                t.insert("end", (frase or "♪") + ("\n" if k < len(l.lineas) - 1 else ""), (f"l{k}",))
        elif l is not None:
            t.insert("end", l.texto, "plana")
        t.configure(state="disabled")
        t.yview_moveto(0)
        self._resaltar(True)

    def _resaltar(self, forzar=False):
        l = self.letra_mostrada
        if not self.vista_abierta or l is None or not l.lineas or self.letra_estado != "lista":
            return
        ms = self.ctl.motor.posicion() * 1000 - l.ajuste_ms
        tiempos = getattr(self, "_tiempos_cache", None)
        if tiempos is None or tiempos[0] is not l:
            self._tiempos_cache = tiempos = (l, [x[0] for x in l.lineas])
        k = bisect.bisect_right(tiempos[1], ms + 150) - 1
        if k == self.linea_actual and not forzar:
            return
        t = self.texto
        t.tag_remove("actual", "1.0", "end")
        t.tag_remove("pasada", "1.0", "end")
        if k >= 0:
            t.tag_add("pasada", "1.0", f"{k + 1}.0")
            t.tag_add("actual", f"{k + 1}.0", f"{k + 1}.end")
        self.linea_actual = k
        if time.time() - self.scroll_manual > 4:
            self._centrar(max(k, 0))

    def _centrar(self, k):
        """Deja la línea que suena a un tercio de la altura (como Spotify)."""
        t = self.texto
        try:
            indice = f"{k + 1}.0"
            t.see(indice)
            info = t.dlineinfo(indice)
            if info:
                mover = int(info[1] - t.winfo_height() * 0.33)
                if mover:
                    t.yview_scroll(mover, "pixels")
        except tk.TclError:
            pass

    def _clic_letra(self, e):
        """Clic en una línea de la letra: la canción salta a esa parte."""
        l = self.letra_mostrada
        if not l or not l.lineas:
            return "break"
        idx = self.texto.index(f"@{e.x},{e.y}")
        k = int(idx.split(".")[0]) - 1
        if 0 <= k < len(l.lineas):
            self.ctl.ir(max(0, (l.lineas[k][0] + l.ajuste_ms) / 1000))
            self.scroll_manual = 0
            self.linea_actual = -2
        return "break"

    # ================================================================ el reloj de la pantalla
    def _redibujar(self):
        self._dibujar_barra()
        self._redibujar_vista()

    def _redibujar_vista(self):
        if self.vista_abierta:
            self._dibujar_vista()

    def _actualizar_vista(self, forzar=False):
        if forzar:
            item = self.ctl.actual()
            if item:
                self._pedir_letra(item)
            self._redibujar()

    def _nueva_cancion(self):
        """Cambió lo que suena: portada, color, letra y la marca ♫ en la lista."""
        item = self.ctl.actual()
        self.portada = {"ruta": None, "img": None, "color": (40, 40, 46)}
        if item is not None:
            img = _imagen(rp.portada_bytes(item["ruta"])) if item.get("portada") else None
            self.portada = {"ruta": item["ruta"], "img": img, "color": rp.color_de_portada(img)}
            if self.letra is None or self.letra[0] != item["ruta"]:
                self.letra = None
                self._pedir_letra(item)
        self._mostrar_barra(item is not None)
        self._marcar_sonando()
        self._redibujar()
        if item is None and self.vista_abierta:
            self.cerrar_vista()

    def _marcar_sonando(self):
        item = self.ctl.actual()
        k_son = rp.clave_de(item["ruta"]) if item else None
        for k, iid in self.iid_de.items():
            if not self.tree.exists(iid):
                continue
            d = self.filas[iid]
            sonando = k == k_son
            self.tree.item(iid, tags=("sonando",) if sonando else (),
                           values=(("♫  " if sonando else "") + d["titulo"], d.get("artista") or "—",
                                   formato_tiempo(d.get("dur"))))

    def _tick(self):
        try:
            self.ctl.tick()
            while True:
                try:
                    msg = self.res.get_nowait()
                except queue.Empty:
                    break
                if msg[0] == "biblioteca":
                    self.cargando = False
                    self.cargado = True
                    self._refrescar_lista()
                    if getattr(self, "_recargar_otra_vez", False):
                        self.recargar()
                elif msg[0] == "letra":
                    _, ruta, base, mostrada = msg
                    item = self.ctl.actual()
                    if item and item["ruta"] == ruta:
                        self.letra = (ruta, base) if base else None
                        self.letra_mostrada = mostrada
                        self.letra_estado = "lista" if base else "ninguna"
                        self._redibujar_vista()
            self._recibir_imagenes()
            if self.ctl.cambio != self.ultimo_cambio:
                self.ultimo_cambio = self.ctl.cambio
                self._nueva_cancion()
            estado = self.ctl.motor.estado
            if estado != getattr(self, "_estado_antes", None) or self.ctl.error != getattr(self, "_error_antes", None):
                self._estado_antes, self._error_antes = estado, self.ctl.error
                if self.barra_visible:
                    if self.ctl.error:
                        self._dibujar_barra()
                    else:
                        self._dibujar_icono_play(self.barra)
                if self.vista_abierta:
                    if self.ctl.error:
                        self._dibujar_vista()
                    else:
                        self._dibujar_icono_play(self.lienzo)
            self._actualizar_progreso()
            self._resaltar()
            t = self.ctl.temporizador
            minuto = int((t - time.time()) // 60) if isinstance(t, float) else t
            if minuto != getattr(self, "_minuto_temp", None):
                self._minuto_temp = minuto
                self._redibujar()
        except Exception:
            import traceback
            traceback.print_exc()
        self.root.after(200, self._tick)

    # ================================================================ desde la ventana principal
    def aplicar_tema(self, c):
        self.c = c
        self.vacio.configure(background=c["bg"])
        self.tree.tag_configure("sonando", foreground=c["accent"])
        self._dibujar_tira()
        self._dibujar_barra()

    def descargas_terminadas(self):
        """Al terminar de bajar algo: se vuelve a leer la biblioteca (si ya estaba cargada)."""
        if self.cargado:
            self.recargar()

    def reproducir_rutas(self, rutas):
        """«Reproducir lo que bajaste»."""
        items = [d for d in (self.bib.agregar(r) for r in rutas if os.path.exists(r)) if d]
        items = [d for d in items if d["tipo"] == "audio"]
        if items:
            self.ctl.reproducir(items, 0, False)
        if self.cargado:
            self.recargar()
        return bool(items)

    def cerrar(self):
        self.ctl.cerrar()
