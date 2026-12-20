# -*- coding: utf-8 -*-
"""Clipbag · piezas de diseño para la ventana de PC (el mismo estilo que la app del celular):
botones redondeados, tarjetas, píldoras, interruptores, barra de progreso, buscador, menú
lateral y avisos dentro de la ventana. Todo cambia de color con el modo claro/oscuro.
"""
import tkinter as tk
import tkinter.font as tkfont
import weakref

C = {}                       # colores del tema actual (los pone aplicar_tema)
S = 1.0                      # escala de la pantalla (125 %, 150 %…)
_PIEZAS = weakref.WeakSet()  # todo lo que hay que repintar al cambiar de tema
ICONOS_FAM = None

GLIFOS = {"musica": "", "video": "", "audifonos": "", "descargar": "",
          "corazon": "", "sol": "", "luna": "", "actualizar": "",
          "carpeta": "", "pegar": "", "borrar": "", "buscar": "",
          "ver": "", "play": "", "cerrar": "", "ok": "",
          "info": "", "error": "", "atras": "", "aleatorio": "",
          "lapiz": "", "basura": "", "ajustes": "\ue713", "abrir": "\ue8a7", "lista": "\ue8fd"}
SIMBOLOS = {"musica": "♪", "video": "▶", "audifonos": "♫", "descargar": "⤓", "corazon": "♥",
            "sol": "☀", "luna": "☾", "actualizar": "↻", "carpeta": "📁", "pegar": "📋",
            "borrar": "✕", "buscar": "⌕", "ver": "◉", "play": "▶", "cerrar": "✕", "ok": "✓",
            "info": "i", "error": "!", "atras": "‹", "aleatorio": "⤮", "lapiz": "✎",
            "basura": "🗑", "ajustes": "⚙", "abrir": "↗", "lista": "≡"}


def iniciar(root):
    global S, ICONOS_FAM
    S = root.winfo_fpixels("1i") / 96
    fam = set(tkfont.families(root))
    ICONOS_FAM = next((f for f in ("Segoe Fluent Icons", "Segoe MDL2 Assets") if f in fam), None)


def px(n):
    return int(round(n * S))


def glifo(nombre):
    return (GLIFOS if ICONOS_FAM else SIMBOLOS).get(nombre, "")


def fuente_iconos(tam):
    return (ICONOS_FAM or "Segoe UI Symbol", tam)


def aplicar_tema(c):
    C.clear()
    C.update(c)
    for p in list(_PIEZAS):
        try:
            p.tema()
        except tk.TclError:
            pass


def _registrar(pieza):
    _PIEZAS.add(pieza)


def redondo(cv, x1, y1, x2, y2, r, **kw):
    """Rectángulo con esquinas redondeadas en un Canvas."""
    r = max(0, min(r, (x2 - x1) / 2, (y2 - y1) / 2))
    p = [x1 + r, y1, x2 - r, y1, x2, y1, x2, y1 + r, x2, y2 - r, x2, y2, x2 - r, y2,
         x1 + r, y2, x1, y2, x1, y2 - r, x1, y1 + r, x1, y1]
    return cv.create_polygon(p, smooth=True, **kw)


class _Lienzo(tk.Canvas):
    def __init__(self, padre, fondo="bg", **kw):
        super().__init__(padre, highlightthickness=0, bd=0, **kw)
        self.fondo = fondo  # color de lo que hay detrás («bg», «surface»…)
        _registrar(self)

    def color_fondo(self):
        return C.get(self.fondo, self.fondo)


# ===================================================================== textos
class Etiqueta(tk.Label):
    """Texto con los colores del tema. estilo: texto, tenue, titulo, subtitulo, seccion, chico."""
    FUENTES = {"texto": ("Segoe UI", 10), "tenue": ("Segoe UI", 10),
               "titulo": ("Segoe UI Semibold", 20), "subtitulo": ("Segoe UI Semibold", 13),
               "seccion": ("Segoe UI Semibold", 9), "chico": ("Segoe UI", 9),
               "fuerte": ("Segoe UI Semibold", 10), "logo": ("Segoe UI Black", 17)}

    def __init__(self, padre, texto="", estilo="texto", fondo="bg", color=None, **kw):
        kw.setdefault("anchor", "w")
        kw.setdefault("justify", "left")
        super().__init__(padre, text=texto, font=self.FUENTES.get(estilo, self.FUENTES["texto"]),
                         bd=0, padx=0, pady=0, **kw)
        self.estilo, self.fondo, self.color = estilo, fondo, color
        _registrar(self)
        self.tema()

    def tema(self):
        if not C:
            return
        col = self.color or ("muted" if self.estilo in ("tenue", "seccion", "chico") else "text")
        self.configure(bg=C.get(self.fondo, self.fondo), fg=C.get(col, col))


class Marco(tk.Frame):
    """Frame del color del tema (para no usar el gris de Windows)."""

    def __init__(self, padre, fondo="bg", **kw):
        super().__init__(padre, bd=0, highlightthickness=0, **kw)
        self.fondo = fondo
        _registrar(self)
        self.tema()

    def tema(self):
        if C:
            self.configure(bg=C.get(self.fondo, self.fondo))


# ===================================================================== botón
class Boton(_Lienzo):
    """Botón redondeado (píldora). tipo: acento, suave, borde, texto."""

    def __init__(self, padre, texto, comando=None, tipo="suave", icono=None, fondo="bg",
                 alto=36, grande=False, ancho=None, izquierda=False):
        self.texto, self.comando, self.tipo, self.icono = texto, comando, tipo, icono
        self.izquierda = izquierda  # texto pegado a la izquierda (en el menú lateral)
        self.estado, self.encima = "normal", False
        self.f = tkfont.Font(family="Segoe UI Semibold", size=11 if grande else 10)
        self.fi = tkfont.Font(family=ICONOS_FAM or "Segoe UI Symbol", size=11 if grande else 10)
        self.alto = px(alto + (6 if grande else 0))
        self.ancho_fijo = px(ancho) if ancho else None
        super().__init__(padre, fondo=fondo, height=self.alto, width=self._ancho(), cursor="hand2")
        self.bind("<Enter>", lambda e: self._hover(True))
        self.bind("<Leave>", lambda e: self._hover(False))
        self.bind("<ButtonRelease-1>", self._clic)
        self.bind("<Configure>", lambda e: self.dibujar())

    def _ancho(self):
        if self.ancho_fijo:
            return self.ancho_fijo
        w = self.f.measure(self.texto) + px(36 if self.tipo != "texto" else 16)
        if self.icono:
            w += self.fi.measure(glifo(self.icono)) + px(8)
        return w

    def _hover(self, si):
        self.encima = si
        self.configure(cursor="hand2" if self.estado == "normal" else "")
        self.dibujar()

    def _clic(self, e):
        if self.estado != "normal" or not self.comando:
            return
        if 0 <= e.x <= self.winfo_width() and 0 <= e.y <= self.winfo_height():
            self.comando()

    def invoke(self):
        if self.estado == "normal" and self.comando:
            self.comando()

    def configure(self, cnf=None, **kw):
        cambio = False
        if "text" in kw:
            self.texto = kw.pop("text")
            cambio = True
        if "state" in kw:
            self.estado = kw.pop("state")
            cambio = True
        if "command" in kw:
            self.comando = kw.pop("command")
        if cnf or kw:
            super().configure(cnf, **kw)
        if cambio:
            super().configure(width=self._ancho())
            self.dibujar()

    config = configure

    def cget(self, clave):
        if clave == "text":
            return self.texto
        if clave == "state":
            return self.estado
        return super().cget(clave)

    def tema(self):
        self.dibujar()

    def dibujar(self):
        if not C:
            return
        self.delete("all")
        fondo = self.color_fondo()
        tk.Canvas.configure(self, bg=fondo)
        w, h = max(self.winfo_width(), 2), self.alto
        if w < 4:
            w = self._ancho()
        apagado = self.estado != "normal"
        t = self.tipo
        if t == "acento":
            relleno = C["border"] if apagado else (C["accent_hover"] if self.encima else C["accent"])
            letra = C["muted"] if apagado else C["accent_text"]
            borde = relleno
        elif t == "borde":
            relleno = C["accent"] if self.encima and not apagado else fondo
            letra = C["muted"] if apagado else (C["accent_text"] if self.encima else C["accent"])
            borde = C["border"] if apagado else C["accent"]
        elif t == "texto":
            relleno = C["hover"] if self.encima and not apagado else fondo
            letra = C["muted"] if apagado else (C["text"] if self.encima else C["muted"])
            borde = relleno
        else:  # suave
            relleno = C["hover"] if self.encima and not apagado else C["seg"]
            letra = C["muted"] if apagado else C["text"]
            borde = relleno
        redondo(self, 1, 1, w - 1, h - 1, h / 2, fill=relleno, outline=borde, width=1)
        ancho_txt = self.f.measure(self.texto)
        x = w / 2 - ancho_txt / 2
        if self.icono:
            gi = glifo(self.icono)
            wi = self.fi.measure(gi) + px(8)
            x = w / 2 - (ancho_txt + wi) / 2
            if self.izquierda:
                x = px(18)
            self.create_text(x, h / 2 + 1, text=gi, font=self.fi, fill=letra, anchor="w")
            x += wi
        self.create_text(x, h / 2, text=self.texto, font=self.f, fill=letra, anchor="w")


# ===================================================================== tarjeta
class Tarjeta(_Lienzo):
    """Recuadro redondeado. Lo de adentro va en `self.cuerpo` (un Marco). Si expandir=True,
    el cuerpo ocupa todo el alto que le den a la tarjeta (para el cuadro de links)."""

    def __init__(self, padre, relleno=16, radio=14, color="surface", fondo="bg", expandir=False):
        super().__init__(padre, fondo=fondo)
        self.r, self.p, self.color, self.expandir = px(radio), px(relleno), color, expandir
        self.cuerpo = Marco(self, fondo=color)
        self.ventana = self.create_window(self.p, self.p, window=self.cuerpo, anchor="nw")
        self.bind("<Configure>", lambda e: self.dibujar())
        if not expandir:
            self.cuerpo.bind("<Configure>", self._ajustar_alto)

    def _ajustar_alto(self, e=None):
        alto = self.cuerpo.winfo_reqheight() + 2 * self.p
        if int(self.cget("height")) != alto:
            tk.Canvas.configure(self, height=alto)

    def tema(self):
        self.dibujar()

    def dibujar(self):
        if not C:
            return
        w, h = self.winfo_width(), self.winfo_height()
        tk.Canvas.configure(self, bg=self.color_fondo())
        self.delete("fondo")
        redondo(self, 0, 0, w, h, self.r, fill=C.get(self.color, self.color), outline="",
                tags=("fondo",))
        self.tag_lower("fondo")
        self.itemconfigure(self.ventana, width=max(1, w - 2 * self.p))
        if self.expandir:
            self.itemconfigure(self.ventana, height=max(1, h - 2 * self.p))


# ===================================================================== píldoras
class Pildoras(_Lienzo):
    """Opciones como píldoras (una elegida), unidas a una StringVar."""

    def __init__(self, padre, opciones, variable, fondo="surface", al_cambiar=None, chicas=False):
        self.opciones, self.var, self.al_cambiar = list(opciones), variable, al_cambiar
        self.f = tkfont.Font(family="Segoe UI Semibold", size=9 if chicas else 10)
        self.alto = px(30 if chicas else 34)
        self.sep = px(6)
        self.encima = None
        super().__init__(padre, fondo=fondo, height=self.alto)
        self.zonas = []
        self.bind("<Motion>", self._mover)
        self.bind("<Leave>", lambda e: self._poner_encima(None))
        self.bind("<ButtonRelease-1>", self._clic)
        self.bind("<Configure>", lambda e: self.dibujar())
        self._traza = variable.trace_add("write", lambda *a: self.dibujar())
        tk.Canvas.configure(self, width=self._ancho_total())

    def _ancho_pildora(self, texto):
        return self.f.measure(texto) + px(28)

    def _ancho_total(self):
        return sum(self._ancho_pildora(t) for _, t in self.opciones) + self.sep * (len(self.opciones) - 1) + 2

    def _cual(self, x):
        for valor, x1, x2 in self.zonas:
            if x1 <= x <= x2:
                return valor
        return None

    def _mover(self, e):
        self._poner_encima(self._cual(e.x))

    def _poner_encima(self, v):
        if v != self.encima:
            self.encima = v
            self.configure(cursor="hand2" if v else "")
            self.dibujar()

    def _clic(self, e):
        v = self._cual(e.x)
        if v is not None and v != self.var.get():
            self.var.set(v)
            if self.al_cambiar:
                self.al_cambiar(v)

    def tema(self):
        self.dibujar()

    def dibujar(self):
        if not C:
            return
        self.delete("all")
        tk.Canvas.configure(self, bg=self.color_fondo())
        x, h, self.zonas = 1, self.alto, []
        for valor, texto in self.opciones:
            w = self._ancho_pildora(texto)
            elegida = self.var.get() == valor
            if elegida:
                relleno, letra = C["accent"], C["accent_text"]
            else:
                relleno = C["hover"] if self.encima == valor else C["seg"]
                letra = C["text"]
            redondo(self, x, 1, x + w, h - 1, h / 2, fill=relleno, outline="")
            self.create_text(x + w / 2, h / 2, text=texto, font=self.f, fill=letra)
            self.zonas.append((valor, x, x + w))
            x += w + self.sep


# ===================================================================== interruptor
class Interruptor(Marco):
    """Interruptor redondo (como en el celular) con su texto, unido a una BooleanVar."""

    def __init__(self, padre, texto, variable, fondo="surface"):
        super().__init__(padre, fondo=fondo)
        self.var = variable
        self.w, self.h = px(40), px(22)
        self.cv = _Lienzo(self, fondo=fondo, width=self.w, height=self.h, cursor="hand2")
        self.cv.tema = self._dibujar
        self.cv.pack(side="left")
        self.lbl = Etiqueta(self, texto, "texto", fondo=fondo, cursor="hand2")
        self.lbl.pack(side="left", padx=(px(10), 0))
        for w in (self.cv, self.lbl):
            w.bind("<ButtonRelease-1>", lambda e: self.var.set(not self.var.get()))
        variable.trace_add("write", lambda *a: self._dibujar())
        self._dibujar()

    def tema(self):
        super().tema()
        self._dibujar()

    def _dibujar(self):
        if not C:
            return
        cv, w, h = self.cv, self.w, self.h
        cv.delete("all")
        tk.Canvas.configure(cv, bg=cv.color_fondo())
        on = bool(self.var.get())
        redondo(cv, 1, 1, w - 1, h - 1, h / 2, fill=C["accent"] if on else C["border"], outline="")
        r = h / 2 - px(3)
        cx = w - h / 2 if on else h / 2
        cv.create_oval(cx - r, h / 2 - r, cx + r, h / 2 + r, fill="#ffffff", outline="")


# ===================================================================== progreso
class BarraProgreso(_Lienzo):
    def __init__(self, padre, fondo="surface"):
        super().__init__(padre, fondo=fondo, height=px(6))
        self.valor = 0
        self.bind("<Configure>", lambda e: self.dibujar())

    def configure(self, cnf=None, **kw):
        if "value" in kw:
            self.valor = max(0.0, min(100.0, float(kw.pop("value") or 0)))
            self.dibujar()
        if cnf or kw:
            super().configure(cnf, **kw)

    config = configure

    def tema(self):
        self.dibujar()

    def dibujar(self):
        if not C:
            return
        self.delete("all")
        tk.Canvas.configure(self, bg=self.color_fondo())
        w, h = self.winfo_width(), self.winfo_height()
        redondo(self, 0, 0, w, h, h / 2, fill=C["seg"], outline="")
        if self.valor > 0:
            redondo(self, 0, 0, max(h, w * self.valor / 100), h, h / 2, fill=C["accent"], outline="")


# ===================================================================== buscador / entrada
class Caja(_Lienzo):
    """Cuadro de texto redondeado (con lupa si es buscador y texto de ejemplo)."""

    def __init__(self, padre, variable, ejemplo="", fondo="bg", icono=None, ancho=260):
        self.ejemplo, self.icono = ejemplo, icono
        self.h = px(36)
        super().__init__(padre, fondo=fondo, height=self.h, width=px(ancho))
        self.var = variable
        self.entrada = tk.Entry(self, textvariable=variable, bd=0, relief="flat",
                                font=("Segoe UI", 10), highlightthickness=0)
        self.ventana = self.create_window(0, self.h / 2, window=self.entrada, anchor="w")
        self.ejemplo_lbl = tk.Label(self, text=ejemplo, font=("Segoe UI", 10), bd=0, cursor="xterm")
        self.ejemplo_id = self.create_window(0, self.h / 2, window=self.ejemplo_lbl, anchor="w")
        self.ejemplo_lbl.bind("<Button-1>", lambda e: self.entrada.focus_set())
        self.bind("<Button-1>", lambda e: self.entrada.focus_set())
        self.bind("<Configure>", lambda e: self.dibujar())
        variable.trace_add("write", lambda *a: self._ejemplo())
        self.entrada.bind("<FocusIn>", lambda e: self.dibujar())
        self.entrada.bind("<FocusOut>", lambda e: self.dibujar())

    def _ejemplo(self):
        self.itemconfigure(self.ejemplo_id, state="hidden" if self.var.get() else "normal")

    def tema(self):
        self.dibujar()

    def dibujar(self):
        if not C:
            return
        self.delete("fondo")
        tk.Canvas.configure(self, bg=self.color_fondo())
        w, h = self.winfo_width(), self.h
        foco = self.focus_get() is self.entrada
        redondo(self, 1, 1, w - 1, h - 1, h / 2, fill=C["seg"],
                outline=C["accent"] if foco else C["seg"], width=1, tags=("fondo",))
        self.tag_lower("fondo")
        x = px(14)
        self.delete("icono")
        if self.icono:
            self.create_text(x, h / 2, text=glifo(self.icono), font=fuente_iconos(10),
                             fill=C["muted"], anchor="w", tags=("icono",))
            x += px(24)
        self.coords(self.ventana, x, h / 2)
        self.itemconfigure(self.ventana, width=max(10, w - x - px(14)))
        self.coords(self.ejemplo_id, x, h / 2)
        self.entrada.configure(bg=C["seg"], fg=C["text"], insertbackground=C["text"],
                               selectbackground=C["accent"], selectforeground=C["accent_text"])
        self.ejemplo_lbl.configure(bg=C["seg"], fg=C["muted"])
        self._ejemplo()


# ===================================================================== menú lateral
class ItemMenu(_Lienzo):
    def __init__(self, padre, texto, icono, comando, fondo="surface"):
        self.texto, self.icono, self.comando = texto, icono, comando
        self.activo, self.encima = False, False
        self.h = px(42)
        self.f = tkfont.Font(family="Segoe UI Semibold", size=10)
        super().__init__(padre, fondo=fondo, height=self.h, cursor="hand2")
        self.bind("<Enter>", lambda e: self._hover(True))
        self.bind("<Leave>", lambda e: self._hover(False))
        self.bind("<ButtonRelease-1>", lambda e: self.comando())
        self.bind("<Configure>", lambda e: self.dibujar())

    def _hover(self, si):
        self.encima = si
        self.dibujar()

    def poner_activo(self, si):
        self.activo = si
        self.dibujar()

    def tema(self):
        self.dibujar()

    def dibujar(self):
        if not C:
            return
        self.delete("all")
        tk.Canvas.configure(self, bg=self.color_fondo())
        w, h = self.winfo_width(), self.h
        if self.activo or self.encima:
            redondo(self, 0, 0, w, h, px(10), fill=C["seg"] if self.activo else C["hover"], outline="")
        if self.activo:
            redondo(self, 0, px(10), px(4), h - px(10), px(2), fill=C["accent"], outline="")
        color = C["text"] if self.activo or self.encima else C["muted"]
        self.create_text(px(18), h / 2 + 1, text=glifo(self.icono), font=fuente_iconos(12),
                         fill=C["accent"] if self.activo else color, anchor="w")
        self.create_text(px(48), h / 2, text=self.texto, font=self.f, fill=color, anchor="w")


# ===================================================================== avisos (toasts)
class Avisos:
    """Mensajes cortos dentro de la ventana (abajo al centro) que se quitan solos."""

    def __init__(self, root):
        self.root = root
        self.cv = None
        self.tarea = None

    def mostrar(self, texto, tipo="info", segundos=4.5):
        if not C:
            return
        if self.cv is not None:
            self.cv.destroy()
        if self.tarea:
            self.root.after_cancel(self.tarea)
        f = tkfont.Font(family="Segoe UI Semibold", size=10)
        fi = tkfont.Font(family=ICONOS_FAM or "Segoe UI Symbol", size=11)
        ancho_max = min(px(560), self.root.winfo_width() - px(80))
        lineas = self._partir(texto, f, ancho_max - px(70))
        alto_linea = f.metrics("linespace")
        w = max(f.measure(l) for l in lineas) + px(70)
        h = alto_linea * len(lineas) + px(26)
        cv = tk.Canvas(self.root, width=w, height=h, highlightthickness=0, bd=0, bg=C["bg"])
        oscuro = sum(int(C["bg"][i:i + 2], 16) for i in (1, 3, 5)) < 384
        globo = "#f4f4f5" if oscuro else "#18181b"
        letra = "#18181b" if oscuro else "#f4f4f5"
        color_icono = {"error": C["bad"], "ok": C["ok"]}.get(tipo, C["accent"])
        redondo(cv, 0, 0, w, h, px(12), fill=globo, outline="")
        cv.create_text(px(20), h / 2 + 1, text=glifo({"error": "error", "ok": "ok"}.get(tipo, "info")),
                       font=fi, fill=color_icono, anchor="w")
        cv.create_text(px(48), h / 2, text="\n".join(lineas), font=f, fill=letra, anchor="w")
        cv.place(relx=0.5, rely=1.0, y=-px(100), anchor="s")
        tk.Misc.lift(cv)
        cv.bind("<Button-1>", lambda e: self.quitar())
        self.cv = cv
        self.tarea = self.root.after(int(segundos * 1000), self.quitar)

    @staticmethod
    def _partir(texto, f, ancho):
        lineas = []
        for parrafo in texto.split("\n"):
            actual = ""
            for palabra in parrafo.split(" "):
                prueba = (actual + " " + palabra).strip()
                if f.measure(prueba) <= ancho or not actual:
                    actual = prueba
                else:
                    lineas.append(actual)
                    actual = palabra
            lineas.append(actual)
        return lineas[:6]

    def quitar(self):
        if self.cv is not None:
            self.cv.destroy()
            self.cv = None
        self.tarea = None
