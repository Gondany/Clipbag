# -*- coding: utf-8 -*-
"""Abre spotDL con un arreglo de velocidad (lo usa descargador.pyw en lugar de «-m spotdl»).

Para elegir entre varios videos de YouTube, spotDL consulta las vistas de cada uno
abriendo el video completo con yt-dlp (unos 4 s cada uno, hasta 16 veces por canción).
Aquí se piden solo las vistas a YouTube Music (menos de 1 s) y se recuerdan.
Si algo de esto falla, spotDL hace lo de siempre.
"""
import re
import sys


def acelerar_spotdl():
    try:
        from spotdl.providers.audio.base import AudioProvider
    except Exception:
        return  # otra versión de spotDL: se usa tal cual
    original = AudioProvider.get_views
    vistas = {}
    cliente = []

    def get_views(self, url):
        if url in vistas:
            return vistas[url]
        try:
            video_id = re.search(r"(?:v=|youtu\.be/|shorts/)([\w-]{11})", url).group(1)
            if not cliente:
                from ytmusicapi import YTMusic
                cliente.append(YTMusic())
            valor = int(cliente[0].get_song(video_id)["videoDetails"]["viewCount"])
        except Exception:
            valor = original(self, url)
        vistas[url] = valor
        return valor

    AudioProvider.get_views = get_views

    # Para leer Spotify, spotapi pide una «clave» a un servidor externo. Si ese servidor no
    # responde, espera unos 8 s y usa la que trae incluida... y lo vuelve a intentar en cada
    # paso. Aquí se pregunta una sola vez por cada descarga y se recuerda la respuesta.
    try:
        import spotapi.client as cliente_spotify
    except Exception:
        return
    original_clave = cliente_spotify.get_latest_totp_secret
    clave = []

    def get_latest_totp_secret():
        if not clave:
            clave.append(original_clave())
        return clave[0]

    cliente_spotify.get_latest_totp_secret = get_latest_totp_secret


if __name__ == "__main__":
    acelerar_spotdl()
    from spotdl.console import console_entry_point
    sys.argv[0] = "spotdl"
    console_entry_point()
