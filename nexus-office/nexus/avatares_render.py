"""Dibujo y animacion de los avatares animados (formato Muse) sin IA y sin conexion.

Dos origenes:

* **Retrato del agente** (``pintar``): el mismo personaje que se ve en el salon y en los despachos (piel, pelo,
  peinado, ropa del color del agente, gafas, barba...) dibujado de frente, de medio cuerpo. Como es vectorial, cada
  fotograma se vuelve a dibujar con su expresion (parpadeo, labios, mirada) y su postura (respirar, inclinar la
  cabeza, asentir, mecerse): no se estira ninguna imagen.
* **Imagen propia** (``animar_imagen``): una foto o un dibujo recortado en cuadrado. Se separa el personaje del fondo
  por color, respira solo el personaje (el fondo queda quieto) y, si se conocen los ojos y la boca (``cara``),
  parpadea y mueve los labios.

``aspecto_de_imagen`` saca de una imagen la paleta del personaje (piel, pelo, ropa) y ``cara_de_imagen`` el recorte
redondo de la cabeza: con eso el salon y los despachos dibujan al agente con la estetica de su avatar.

Los clips salen en MP4 H.264 si hay ffmpeg (como los de Muse) y si no en GIF animado.
"""
from __future__ import annotations

import io
import math
import shutil
import subprocess
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

FPS = 12
DUR = 4.0
LADO = 384            # lado de los clips y del retrato
SS = 2                # superresolucion al dibujar el retrato (bordes suaves)

PIELES = ["#f6d3b5", "#eebe96", "#dba57c", "#c08458", "#93603f", "#f3c9a6", "#704a30"]
PELOS = ["#2a1c14", "#5b3620", "#9a5b2a", "#d8b060", "#1d1d24", "#8c2f1e", "#bdb7af", "#4a3466", "#d9773a"]
PANTALONES = ["#3b4a6b", "#2f3542", "#5c4a3a", "#44544a", "#5d4f6e", "#283a52"]
OJOS = ["#5a3a22", "#3d6d9a", "#4f7a46", "#7a5a2e", "#6b7680", "#2e2018"]
# peinados (igual que lounge.js): 0 corto, 1 media melena, 2 mono/flequillo, 3 de punta, 4 melena larga, 5 rizado
PEINADOS = {"mujer": [1, 4, 4, 5, 2, 1], "hombre": [0, 3, 0, 2, 5, 3]}
CONJUNTOS = ["camiseta", "camisa", "americana", "jersey", "sudadera", "polo"]


# ------------------------------------------------------------------------------------------------ colores
def _rgb(h: str) -> tuple[int, int, int]:
    h = (h or "").lstrip("#")
    if len(h) == 3:
        h = "".join(c * 2 for c in h)
    try:
        n = int(h[:6], 16)
    except ValueError:
        n = 0x00F0FF
    return (n >> 16) & 255, (n >> 8) & 255, n & 255


def _hex(c) -> str:
    return "#" + "".join(f"{max(0, min(255, int(round(v)))):02x}" for v in c[:3])


def mezcla(a: str, b: str, t: float) -> str:
    x, y = _rgb(a), _rgb(b)
    return _hex([x[i] + (y[i] - x[i]) * t for i in range(3)])


def tono(h: str, f: float) -> str:
    return mezcla(h, "#ffffff" if f >= 0 else "#000000", abs(f))


def _rgba(h: str, a: float = 1.0) -> tuple[int, int, int, int]:
    r, g, b = _rgb(h)
    return r, g, b, int(255 * max(0.0, min(1.0, a)))


# ------------------------------------------------------------------------------------------------ azar estable
def _hash(s: str) -> int:
    """FNV-1a de 32 bits, el mismo que lounge.js, para que el aspecto por defecto sea estable."""
    h = 2166136261
    for ch in str(s):
        h ^= ord(ch)
        h = (h * 16777619) & 0xFFFFFFFF
    return h


class _Rng:
    """mulberry32, como el de lounge.js."""

    def __init__(self, seed: int):
        self.s = seed & 0xFFFFFFFF

    def __call__(self) -> float:
        self.s = (self.s + 0x6D2B79F5) & 0xFFFFFFFF
        t = self.s
        t = ((t ^ (t >> 15)) * (1 | t)) & 0xFFFFFFFF
        t = (t + (((t ^ (t >> 7)) * (61 | t)) & 0xFFFFFFFF)) & 0xFFFFFFFF ^ t
        return ((t ^ (t >> 14)) & 0xFFFFFFFF) / 4294967296

    def elegir(self, lista):
        return lista[int(self() * len(lista)) % len(lista)]


def aspecto_por_defecto(semilla: str, color: str = "#00f0ff", sexo: str = "") -> dict:
    """Aspecto estable de un personaje a partir de su id (agente) y del color del agente."""
    r = _Rng(_hash(semilla))
    sx = sexo if sexo in ("mujer", "hombre") else ("mujer" if _hash(semilla + "#sexo") % 2 else "hombre")
    fem = sx == "mujer"
    conjunto = int(r() * 6)
    return {
        "sexo": sx,
        "piel": r.elegir(PIELES),
        "pelo": r.elegir(PELOS),
        "peinado": _Rng(_hash(semilla) ^ 0x2F9).elegir(PEINADOS[sx]),
        "pantalon": r.elegir(PANTALONES),
        "ropa": mezcla(color, "#2b2f3a", 0.62) if conjunto == 2 else mezcla(color, "#8d93a0", 0.28),
        "conjunto": CONJUNTOS[conjunto],
        "ojos": r.elegir(OJOS),
        "gafas": r() < 0.2,
        "barba": (not fem) and r() < 0.32,
        "pendientes": r() < (0.7 if fem else 0.08),
        "corbata": conjunto == 2 and r() < 0.55,
        "fondo": color,
    }


def normalizar_aspecto(a: dict, base: dict | None = None) -> dict:
    """Valida un aspecto (de la interfaz o de un paquete) y rellena lo que falte con ``base``."""
    out = dict(base or aspecto_por_defecto("avatar"))
    for k in ("piel", "pelo", "pantalon", "ropa", "ojos", "fondo"):
        v = str((a or {}).get(k, "") or "")
        if len(v.lstrip("#")) in (3, 6) and all(c in "0123456789abcdefABCDEF" for c in v.lstrip("#")):
            out[k] = _hex(_rgb(v))
    if (a or {}).get("sexo") in ("mujer", "hombre"):
        out["sexo"] = a["sexo"]
    try:
        if a and "peinado" in a:
            out["peinado"] = max(0, min(5, int(a["peinado"])))
    except (TypeError, ValueError):
        pass
    if (a or {}).get("conjunto") in CONJUNTOS:
        out["conjunto"] = a["conjunto"]
    for k in ("gafas", "barba", "pendientes", "corbata"):
        if a and k in a:
            out[k] = bool(a[k])
    return out


# ------------------------------------------------------------------------------------------------ movimiento
def _suave(e0: float, e1: float, x: float) -> float:
    t = max(0.0, min(1.0, (x - e0) / (e1 - e0)))
    return t * t * (3 - 2 * t)


def _parpadeo(t: float, *veces: float) -> float:
    o = 1.0
    for c in veces:
        d = abs(t - c)
        if d < 0.09:
            o = min(o, _suave(0, 0.09, d))
    return o


def _habla(t: float, nivel: float) -> float:
    s = abs(math.sin(2 * math.pi * 3.7 * t)) * 0.6 + abs(math.sin(2 * math.pi * 5.3 * t + 1.3)) * 0.4
    pausa = _suave(0.15, 0.35, abs(math.sin(2 * math.pi * 0.45 * t + 0.4)))
    return nivel * s * pausa


def pose(estado: str, t: float, dur: float = DUR) -> dict:
    """Expresion y postura en el segundo ``t`` de un clip. Los clips se repiten en bucle: todo es periodico en
    ``dur`` salvo los estados de una sola vez (despertar y celebrar)."""
    w = 2 * math.pi / dur
    p = {"ojos": _parpadeo(t, 0.9, dur * 0.62, dur * 0.62 + 0.28), "boca": 0.0, "sonrisa": 0.15, "mirada": 0.0,
         "mirada_y": 0.0, "ceja": 0.0, "dx": 0.0, "dy": 0.0, "giro": 0.0, "respira": math.sin(w * t)}
    if estado == "waking":
        p["ojos"] = _suave(0.2, 0.9, t) if t < 1.6 else _parpadeo(t, 1.9)
        p["dy"] = 6 * (1 - _suave(0.0, 1.2, t))
        p["giro"] = 0.06 * (1 - _suave(0.0, 1.2, t))
        p["sonrisa"] = 0.15 + 0.35 * _suave(1.1, 1.5, t) * (1 - _suave(2.6, 3.4, t))
        p["ceja"] = 0.4 * _suave(0.8, 1.2, t) * (1 - _suave(2.0, 2.6, t))
    elif estado == "working":
        p["ojos"] = _parpadeo(t, 0.55, 1.6, 3.1)
        p["boca"] = _habla(t, 0.55)
        p["mirada"] = 0.55 * math.sin(w * t)
        p["mirada_y"] = -0.25
        p["giro"] = 0.07 * math.sin(w * t + 0.6)
        p["dx"] = 1.2 * math.sin(w * t)
        p["ceja"] = 0.25
    elif estado == "waiting_for_subagents":
        p["ojos"] = _parpadeo(t, 1.1, 2.4)
        p["mirada"] = 0.8 * math.sin(w * t)
        p["mirada_y"] = -0.5
        p["giro"] = -0.05 * math.sin(w * t)
        p["ceja"] = 0.3
    elif estado == "making_something":
        p["ojos"] = _parpadeo(t, 0.7, 1.9, 3.3)
        p["boca"] = _habla(t, 0.25)
        p["mirada_y"] = 0.45
        p["dy"] = 2.2 * max(0.0, math.sin(2 * w * t))   # asiente mientras crea
        p["sonrisa"] = 0.3
    elif estado == "milestone_level_up":
        p["ojos"] = _parpadeo(t, 1.8)
        p["sonrisa"] = 0.25 + 0.75 * _suave(0.05, 0.35, t) * (1 - _suave(dur - 0.8, dur - 0.1, t))
        p["boca"] = 0.45 * _suave(0.05, 0.3, t) * (1 - _suave(1.4, 1.9, t))
        p["giro"] = 0.08 * math.sin(2 * w * t)
        p["dx"] = 2.5 * math.sin(2 * w * t)
        p["ceja"] = 0.5 * (1 - _suave(1.2, 2.0, t))
    elif estado in ("idle", "connecting"):
        p["mirada"] = 0.2 * math.sin(w * t * 0.5 + 1)
        p["giro"] = 0.025 * math.sin(w * t)
    return p


# ------------------------------------------------------------------------------------------------ retrato
class _Lienzo:
    """Dibujo en unidades de 0 a 100 sobre un lienzo de ``lado * SS`` pixeles."""

    def __init__(self, lado: int, alto: float = 1.0):
        self.W = lado * SS
        self.u = self.W / 100.0
        self.im = Image.new("RGBA", (self.W, int(self.W * alto)), (0, 0, 0, 0))
        self.d = ImageDraw.Draw(self.im)

    def _b(self, x0, y0, x1, y1):
        u = self.u
        return [x0 * u, y0 * u, x1 * u, y1 * u]

    def _translucido(self, caja, dibujo) -> None:
        """ImageDraw sustituye los pixeles: lo semitransparente se dibuja aparte (solo su caja) y se mezcla encima."""
        x0, y0 = max(0, int(caja[0]) - 2), max(0, int(caja[1]) - 2)
        x1, y1 = min(self.im.width, int(caja[2]) + 3), min(self.im.height, int(caja[3]) + 3)
        if x1 <= x0 or y1 <= y0:
            return
        capa = Image.new("RGBA", (x1 - x0, y1 - y0), (0, 0, 0, 0))
        dibujo(ImageDraw.Draw(capa), [caja[0] - x0, caja[1] - y0, caja[2] - x0, caja[3] - y0])
        self.im.alpha_composite(capa, dest=(x0, y0))

    def elipse(self, cx, cy, rx, ry, color, a=1.0):
        caja = self._b(cx - rx, cy - ry, cx + rx, cy + ry)
        if a < 1:
            self._translucido(caja, lambda d, c: d.ellipse(c, fill=_rgba(color, a)))
        else:
            self.d.ellipse(caja, fill=_rgba(color, a))

    def rect(self, x0, y0, x1, y1, color, r=0.0, a=1.0):
        self.d.rounded_rectangle(self._b(x0, y0, x1, y1), radius=r * self.u, fill=_rgba(color, a))

    def poli(self, pts, color, a=1.0):
        self.d.polygon([(x * self.u, y * self.u) for x, y in pts], fill=_rgba(color, a))

    def linea(self, pts, color, ancho, a=1.0):
        self.d.line([(x * self.u, y * self.u) for x, y in pts], fill=_rgba(color, a), width=max(1, int(ancho * self.u)),
                    joint="curve")

    def arco(self, cx, cy, rx, ry, a0, a1, color, ancho, a=1.0):
        self.d.arc(self._b(cx - rx, cy - ry, cx + rx, cy + ry), a0, a1, fill=_rgba(color, a),
                   width=max(1, int(ancho * self.u)))

    def cuerda(self, cx, cy, rx, ry, a0, a1, color, a=1.0):
        caja = self._b(cx - rx, cy - ry, cx + rx, cy + ry)
        if a < 1:
            self._translucido(caja, lambda d, c: d.chord(c, a0, a1, fill=_rgba(color, a)))
        else:
            self.d.chord(caja, a0, a1, fill=_rgba(color, a))


def _fondo(lado: int, color: str) -> Image.Image:
    """Degradado suave del color del agente con vineta (se calcula una vez por clip)."""
    y = np.linspace(0, 1, lado, dtype=np.float32)[:, None]
    x = np.linspace(-1, 1, lado, dtype=np.float32)[None, :]
    arriba, abajo = np.array(_rgb(tono(color, 0.78)), np.float32), np.array(_rgb(tono(color, 0.42)), np.float32)
    img = arriba[None, None, :] * (1 - y[..., None]) + abajo[None, None, :] * y[..., None]
    vin = 1 - 0.18 * np.clip((x ** 2 + (y * 2 - 0.8) ** 2) - 0.3, 0, 1)[..., None]
    img = np.clip(img * vin, 0, 255).astype(np.uint8)
    return Image.fromarray(np.dstack([img, np.full((lado, lado), 255, np.uint8)]), "RGBA")


def _cuerpo(L: _Lienzo, a: dict, dy: float, dx: float) -> None:
    top, piel = a["ropa"], a["piel"]
    conj = a.get("conjunto", "camiseta")
    oy = 62 + dy
    # cuello
    L.rect(44.5 + dx, 50 + dy * 0.5, 55.5 + dx, oy + 6, tono(piel, -0.1), r=3)
    # torso con hombros redondeados y luz lateral
    L.rect(13 + dx, oy, 87 + dx, 130, tono(top, -0.12), r=20)
    L.rect(15 + dx, oy + 1, 80 + dx, 130, top, r=19)
    L.elipse(30 + dx, oy + 12, 12, 7, tono(top, 0.16), a=0.5)
    if conj in ("americana",):
        inner = "#eef1f5"
        L.poli([(41 + dx, oy), (59 + dx, oy), (50 + dx, oy + 22)], inner)
        L.poli([(37 + dx, oy), (45 + dx, oy), (50 + dx, oy + 24), (44 + dx, oy + 30)], tono(top, -0.25))
        L.poli([(63 + dx, oy), (55 + dx, oy), (50 + dx, oy + 24), (56 + dx, oy + 30)], tono(top, -0.25))
        L.poli([(44.5 + dx, oy), (50 + dx, oy + 6), (55.5 + dx, oy)], piel)
        if a.get("corbata"):
            L.poli([(48.6 + dx, oy + 5), (51.4 + dx, oy + 5), (52.4 + dx, oy + 20), (50 + dx, oy + 23), (47.6 + dx, oy + 20)],
                   mezcla(a.get("fondo", top), "#7a1f2b", 0.5))
    elif conj == "camisa" or conj == "polo":
        L.poli([(44 + dx, oy - 1), (50 + dx, oy + 7), (56 + dx, oy - 1)], piel)
        col = tono(top, 0.55) if conj == "camisa" else tono(top, -0.15)
        L.poli([(43 + dx, oy - 2), (50 + dx, oy + 7), (44 + dx, oy + 9), (39 + dx, oy + 1)], col)
        L.poli([(57 + dx, oy - 2), (50 + dx, oy + 7), (56 + dx, oy + 9), (61 + dx, oy + 1)], col)
        for i in range(3):
            L.elipse(50 + dx, oy + 13 + i * 7, 0.8, 0.8, tono(top, -0.35))
    elif conj == "jersey":
        L.poli([(42 + dx, oy - 1), (58 + dx, oy - 1), (50 + dx, oy + 11)], tono(top, -0.22))
        L.poli([(44 + dx, oy - 1), (56 + dx, oy - 1), (50 + dx, oy + 8)], piel)
    elif conj == "sudadera":
        L.rect(34 + dx, oy - 4, 66 + dx, oy + 6, tono(top, -0.2), r=6)
        L.elipse(50 + dx, oy + 1, 6, 4, piel)
        L.linea([(46 + dx, oy + 5), (45 + dx, oy + 18)], tono(top, 0.4), 0.7)
        L.linea([(54 + dx, oy + 5), (55 + dx, oy + 18)], tono(top, 0.4), 0.7)
    else:   # camiseta de cuello redondo
        L.elipse(50 + dx, oy, 7, 4.2, tono(top, -0.18))
        L.elipse(50 + dx, oy - 0.6, 5.8, 3.2, piel)


def _pelo_detras(L: _Lienzo, a: dict) -> None:
    st, pelo = a.get("peinado", 0), a["pelo"]
    if st == 1:
        L.rect(30, 28, 70, 62, tono(pelo, -0.1), r=8)
    elif st == 4:
        L.rect(29.5, 30, 70.5, 84, tono(pelo, -0.1), r=12)
    elif st == 5:
        L.elipse(50, 36, 23, 22, tono(pelo, -0.1))


def _cabeza(L: _Lienzo, a: dict, p: dict) -> None:
    piel, pelo = a["piel"], a["pelo"]
    st = a.get("peinado", 0)
    fem = a.get("sexo") == "mujer"
    cx, cy = 50, 40
    _pelo_detras(L, a)
    # orejas
    for sd in (-1, 1):
        L.elipse(cx + sd * 16.6, cy + 2, 3.3, 4.8, tono(piel, -0.08))
        L.elipse(cx + sd * 16.9, cy + 2, 1.4, 2.6, tono(piel, -0.22))
        if a.get("pendientes"):
            L.elipse(cx + sd * 16.8, cy + 7.6, 1.1, 1.1, "#f0cc5c")
    # cara con luz arriba a la izquierda
    L.elipse(cx, cy, 16.5, 18.5, tono(piel, -0.1))
    L.elipse(cx - 0.6, cy - 0.8, 15.6, 17.6, piel)
    L.elipse(cx - 5, cy - 7, 7, 6, tono(piel, 0.14), a=0.55)
    # pelo delantero (antes que los rasgos: la frente se recorta con la linea del pelo)
    _pelo_delante(L, a, st, cx, cy)
    # mejillas
    for sd in (-1, 1):
        L.elipse(cx + sd * 9.5, cy + 7, 3.6, 2.2, "#e8838a", a=0.18 + 0.12 * p["sonrisa"])
    # ojos: blanco, iris, pupila y brillo; el parpado baja con el parpadeo
    op = max(0.0, min(1.0, p["ojos"]))
    mx, my = p["mirada"] * 1.2, p["mirada_y"] * 0.8
    for sd in (-1, 1):
        ex, ey = cx + sd * 6.6, cy + 1
        if op > 0.12:
            L.elipse(ex, ey, 3.5, 2.7 * op, "#fbfbfb")
            L.elipse(ex + mx, ey + my, 2.1, 2.1 * min(1, op * 1.2), a["ojos"])
            L.elipse(ex + mx, ey + my, 1.0, 1.0 * min(1, op * 1.2), "#14100e")
            L.elipse(ex + mx - 0.7, ey + my - 0.7, 0.55, 0.55, "#ffffff")
            L.arco(ex, ey, 3.6, 2.8 * op, 190, 350, tono(piel, -0.45), 0.55)
            if fem:   # pestanas
                L.linea([(ex + sd * 3.2, ey - 1.4 * op), (ex + sd * 4.4, ey - 2.4 * op)], "#1d1512", 0.45)
        else:
            L.arco(ex, ey - 0.6, 3.4, 1.6, 20, 160, tono(piel, -0.45), 0.6)
        # ceja (sube al sorprenderse o pensar)
        by = cy - 4.6 - p["ceja"] * 1.6
        fino = 0.35 if fem else 0.6
        L.poli([(ex - sd * 3.4, by + 0.5), (ex + sd * 3.4, by + 0.2), (ex + sd * 3.0, by - fino),
                (ex - sd * 3.0, by - fino * 0.6)], tono(a["pelo"], -0.05))
    # gafas
    if a.get("gafas"):
        for sd in (-1, 1):
            ex = cx + sd * 6.6
            L.d.rounded_rectangle(L._b(ex - 4.6, cy - 2.3, ex + 4.6, cy + 4.1), radius=1.6 * L.u,
                                  outline=_rgba("#1f1b1d"), width=max(1, int(0.7 * L.u)))
        L.arco(cx, cy, 2.0, 1.2, 200, 340, "#1f1b1d", 0.7)
    # nariz
    L.arco(cx + 0.4, cy + 5.4, 1.6, 1.4, 300, 80, tono(piel, -0.3), 0.6)
    L.elipse(cx - 1.1, cy + 7.2, 0.6, 0.4, tono(piel, -0.32))
    L.elipse(cx + 1.3, cy + 7.2, 0.6, 0.4, tono(piel, -0.32))
    # boca: sonrisa y apertura al hablar
    labio = mezcla(piel, "#c23a58" if fem else "#b5485a", 0.62 if fem else 0.36)
    by, bw = cy + 11.2, 4.4 + p["sonrisa"] * 1.6
    ab = max(0.0, min(1.0, p["boca"]))
    if a.get("barba"):   # barba opaca con el hueco de la boca
        L.cuerda(cx, cy + 2, 16.2, 17, 15, 165, a["pelo"])
        L.elipse(cx, by + 0.6, bw + 1.6, 2.4 + 2.6 * ab, piel)
    if ab > 0.06:
        L.elipse(cx, by + 0.6, bw * 0.78, 0.6 + 2.6 * ab, "#5a1d22")
        L.elipse(cx, by + 0.6 + 1.6 * ab, bw * 0.5, 0.5 + 0.9 * ab, "#d36a73")
        L.arco(cx, by + 0.6, bw * 0.82, 0.9 + 2.6 * ab, 180, 360, labio, 0.9)
    else:
        curva = 0.6 + 2.2 * p["sonrisa"]
        L.arco(cx, by - curva * 0.6, bw, curva, 15, 165, labio, 1.0)


def _pelo_delante(L: _Lienzo, a: dict, st: int, cx: float, cy: float) -> None:
    pelo = a["pelo"]
    piel = a["piel"]
    def gorro(raya: float) -> None:
        # casquete de pelo y la frente recortada con una linea curva (raya a un lado)
        L.elipse(cx, cy - 5.5, 17.9, 16.2, pelo)
        L.elipse(cx + raya * 0.45, cy + 3.2, 14.6, 12.6, piel)
        L.elipse(cx - 5 + raya * 0.3, cy - 4, 6, 4, tono(piel, 0.14), a=0.45)
    if st == 0:
        gorro(2)
        for sd in (-1, 1):
            L.rect(cx + sd * 15.6 - 1.4, cy - 4, cx + sd * 15.6 + 1.4, cy + 3, pelo, r=1)
    elif st == 1:
        gorro(0)
        L.rect(cx - 19, cy - 6, cx - 14.6, cy + 20, pelo, r=2)
        L.rect(cx + 14.6, cy - 6, cx + 19, cy + 20, pelo, r=2)
    elif st == 2:
        gorro(-3)
        L.elipse(cx, cy - 21, 6.6, 6.2, pelo)
        L.elipse(cx - 1.6, cy - 23, 2.4, 1.4, tono(pelo, 0.2), a=0.5)
    elif st == 3:
        gorro(3)
        for i in range(-2, 3):
            alto = 25.5 + (0 if i % 2 else 2.5)
            L.poli([(cx + i * 6.4 - 4.2, cy - 14), (cx + i * 7.2, cy - alto), (cx + i * 6.4 + 4.2, cy - 14)], pelo)
    elif st == 4:
        gorro(-5)
        L.rect(cx - 19.4, cy - 6, cx - 14.8, cy + 32, pelo, r=2)
        L.rect(cx + 14.8, cy - 6, cx + 19.4, cy + 32, pelo, r=2)
    else:   # rizado
        for i in range(9):
            ang = math.pi * (1.02 + 0.96 * i / 8)
            L.elipse(cx + math.cos(ang) * 16.5, cy - 4 + math.sin(ang) * 17.5, 5.2, 5.2, pelo)
        gorro(0)
    L.elipse(cx - 6.5, cy - 14.5, 5.8, 2.0, "#ffffff", a=0.16)   # brillo


def _capa_cuerpo(a: dict, lado: int) -> Image.Image:
    L = _Lienzo(lado, alto=1.12)   # mas alto que el cuadro: al subir con la respiracion no asoma el borde
    _cuerpo(L, a, dy=0.0, dx=0.0)
    return L.im


def _capa_cabeza(a: dict, p: dict, lado: int) -> tuple[Image.Image, tuple[int, int]]:
    """La cabeza recortada a su caja (rotar solo eso es mucho mas rapido que rotar el lienzo entero)."""
    L = _Lienzo(lado)
    _cabeza(L, a, p)
    caja = L.im.getbbox() or (0, 0, 1, 1)
    return L.im.crop(caja), (caja[0], caja[1])


def _clave_cara(p: dict) -> tuple:
    # pasos de 1/20: a 384 px no se distinguen y las caras repetidas salen de la cache
    return tuple(round(p[k] * 20) for k in ("ojos", "boca", "sonrisa", "mirada", "mirada_y", "ceja"))


def pintar(aspecto: dict, estado: str = "idle", t: float = 0.0, lado: int = LADO, fondo: Image.Image | None = None,
           dur: float = DUR, cache: dict | None = None, transparente: bool = False) -> Image.Image:
    """Un fotograma del retrato del personaje (RGB, ``lado`` x ``lado``; RGBA sin fondo si ``transparente``).

    ``cache`` (un dict que se pasa entre fotogramas de un mismo clip) guarda el cuerpo, que solo se desplaza, y cada
    expresion de la cara ya dibujada: un clip de 48 fotogramas dibuja el cuerpo una vez y unas pocas caras."""
    a = normalizar_aspecto(aspecto, aspecto)
    p = pose(estado, t, dur)
    cache = {} if cache is None else cache
    respira = p["respira"]
    u = lado * SS / 100.0
    W = lado * SS
    if cache.get("lado") != lado:
        cache.clear()
        cache["lado"] = lado
    cuerpo = cache.get("cuerpo")
    if cuerpo is None:
        cuerpo = cache["cuerpo"] = _capa_cuerpo(a, lado)
    clave = _clave_cara(p)
    caras = cache.setdefault("caras", {})
    cab = caras.get(clave)
    if cab is None:
        if len(caras) > 64:
            caras.clear()
        cab = caras[clave] = _capa_cabeza(a, p, lado)
    img = Image.new("RGBA", (W, W), (0, 0, 0, 0))
    dyc, dxc = respira * 0.7 + p["dy"] * 0.35, p["dx"] * 0.4
    img.alpha_composite(cuerpo, dest=(int(round(dxc * u)), int(round(dyc * u))) if dxc * u > -0.5 and dyc * u > -0.5
                        else (0, 0), source=(max(0, -int(round(dxc * u))), max(0, -int(round(dyc * u)))))
    cabeza, (hx, hy) = cab
    giro = math.degrees(p["giro"])
    if abs(giro) > 0.05:
        # se gira el recorte sobre su centro y se recoloca para que el cuello (50 % / 60 %) no se mueva
        cx, cy = W * 0.5 - hx, W * 0.6 - hy
        ox, oy = cabeza.width / 2, cabeza.height / 2
        rot = cabeza.rotate(giro, resample=Image.BILINEAR, expand=True)
        t_ = math.radians(giro)
        px, py = cx - ox, cy - oy
        nx = rot.width / 2 + px * math.cos(t_) + py * math.sin(t_)
        ny = rot.height / 2 - px * math.sin(t_) + py * math.cos(t_)
        hx, hy = int(round(hx + cx - nx)), int(round(hy + cy - ny))
        cabeza = rot
    dx = int(round(p["dx"] * u)) + hx
    dy = int(round((p["dy"] + respira * 0.45) * u)) + hy
    sx, sy = max(0, -dx), max(0, -dy)
    if sx < cabeza.width and sy < cabeza.height:
        img.alpha_composite(cabeza, dest=(max(0, dx), max(0, dy)), source=(sx, sy))
    img = img.reduce(SS) if SS > 1 else img
    if transparente:
        return img
    base = fondo if fondo is not None else cache.get("fondo")
    if base is None:
        base = cache["fondo"] = _fondo(lado, a.get("fondo", "#00f0ff"))
    out = base.copy()
    # sombra suave del personaje sobre el fondo
    sombra = Image.new("RGBA", out.size, (0, 0, 0, 0))
    sombra.putalpha(img.getchannel("A").point(lambda v: int(v * 0.22)).filter(ImageFilter.GaussianBlur(lado / 60)))
    out.alpha_composite(sombra, dest=(int(lado * 0.012), int(lado * 0.016)))
    out.alpha_composite(img)
    return out.convert("RGB")


def clip_retrato(aspecto: dict, estado: str, lado: int = LADO, fps: int = FPS, dur: float = DUR) -> list[Image.Image]:
    a = normalizar_aspecto(aspecto, aspecto)
    fondo = _fondo(lado, a.get("fondo", "#00f0ff"))
    n = max(2, int(round(fps * dur)))
    cache: dict = {}
    return [pintar(a, estado, i / fps, lado, fondo, dur, cache) for i in range(n)]


def cuadrado(img: Image.Image, lado: int = LADO) -> Image.Image:
    """Recorte cuadrado centrado (un poco por arriba: en los retratos la cara esta en la mitad superior)."""
    img = img.convert("RGBA")
    w, h = img.size
    s = min(w, h)
    x0 = (w - s) // 2
    y0 = max(0, min(h - s, int((h - s) * 0.3)))
    sq = img.crop((x0, y0, x0 + s, y0 + s)).resize((lado, lado), Image.LANCZOS)
    fondo = Image.new("RGBA", sq.size, (255, 255, 255, 255))
    fondo.alpha_composite(sq)
    return fondo.convert("RGB")


def _color_borde(arr: np.ndarray) -> np.ndarray:
    n = arr.shape[0]
    k = max(2, n // 40)
    borde = np.concatenate([arr[:k].reshape(-1, 3), arr[:, :k].reshape(-1, 3), arr[:, -k:].reshape(-1, 3)])
    return np.median(borde, axis=0)


def mascara(img: Image.Image) -> np.ndarray:
    """Cuanto es personaje cada pixel (0-1): lo que se aparta del color de los bordes de arriba y de los lados,
    unido y suavizado. Sirve para fondos lisos o degradados; con fondos muy cargados se mueve la imagen entera."""
    arr = np.asarray(img.convert("RGB"), np.float32)
    bg = _color_borde(arr)
    dist = np.sqrt(((arr - bg) ** 2).sum(-1))
    m = np.clip((dist - 22) / 30, 0, 1)
    mi = Image.fromarray((m * 255).astype(np.uint8)).filter(ImageFilter.MaxFilter(5)).filter(ImageFilter.MinFilter(5))
    mi = mi.filter(ImageFilter.GaussianBlur(max(1, img.size[0] / 200)))
    m = np.asarray(mi, np.float32) / 255
    frac = float(m.mean())
    if frac < 0.05 or frac > 0.92:   # no se distingue el fondo: se mueve todo
        return np.ones(m.shape, np.float32)
    return m


def _placa(img: Image.Image, m: np.ndarray) -> np.ndarray:
    """Fondo sin el personaje: los huecos se rellenan con el color del borde desenfocado."""
    arr = np.asarray(img, np.float32)
    bg = _color_borde(arr)
    hueco = (m > 0.05)[..., None]
    base = np.where(hueco, bg[None, None, :], arr)
    bl = np.asarray(Image.fromarray(base.astype(np.uint8)).filter(ImageFilter.GaussianBlur(img.size[0] / 25)), np.float32)
    return np.where(hueco, bl, arr)


def _muestra(arr: np.ndarray, x: float, y: float, r: float) -> str:
    n = arr.shape[0]
    x0, x1 = int(max(0, (x - r) * n)), int(min(n, (x + r) * n))
    y0, y1 = int(max(0, (y - r) * n)), int(min(n, (y + r) * n))
    if x1 <= x0 or y1 <= y0:
        return "#808080"
    return _hex(np.median(arr[y0:y1, x0:x1].reshape(-1, 3), axis=0))


def cara_valida(c: dict | None) -> bool:
    if not c:
        return False
    try:
        v = [float(c[k]) for k in ("lx", "ly", "rx", "ry", "mx", "my")]
    except (KeyError, TypeError, ValueError):
        return False
    if any(not (0 <= x <= 1) for x in v):
        return False
    iod = math.hypot(v[2] - v[0], v[3] - v[1])
    return 0.03 < iod < 0.8 and v[5] > min(v[1], v[3])


def detectar_cara(img: Image.Image) -> dict | None:
    """Ojos y boca con OpenCV si esta instalado (opcional); si no, None y se marcan a mano en el editor."""
    try:
        import cv2   # noqa: PLC0415
    except Exception:  # noqa: BLE001
        return None
    try:
        g = np.asarray(img.convert("L"))
        n = g.shape[0]
        cas = cv2.CascadeClassifier(cv2.data.haarcascades + "haarcascade_frontalface_default.xml")
        caras = cas.detectMultiScale(g, 1.1, 5, minSize=(n // 8, n // 8))
        if len(caras) == 0:
            return None
        x, y, w, h = max(caras, key=lambda c: c[2] * c[3])
        c = {"lx": (x + 0.32 * w) / n, "ly": (y + 0.40 * h) / n, "rx": (x + 0.68 * w) / n, "ry": (y + 0.40 * h) / n,
             "mx": (x + 0.5 * w) / n, "my": (y + 0.76 * h) / n, "origen": "detectada"}
        return c if cara_valida(c) else None
    except Exception:  # noqa: BLE001
        return None


def _geometria(cara: dict | None) -> tuple[float, float, float]:
    """Centro de la cabeza (x, y) e interocular, en fraccion del lado. Sin cara, la de un retrato tipico."""
    if cara_valida(cara):
        iod = math.hypot(cara["rx"] - cara["lx"], cara["ry"] - cara["ly"])
        return (cara["lx"] + cara["rx"]) / 2, (cara["ly"] + cara["ry"]) / 2 + 0.3 * iod, iod
    return 0.5, 0.42, 0.17


def aspecto_de_imagen(img: Image.Image, cara: dict | None = None, color: str = "#00f0ff") -> dict:
    """Paleta del personaje de una imagen: piel junto a los ojos, pelo encima de la frente y ropa abajo en el centro.
    El resto (peinado, sexo...) se queda como en el aspecto por defecto."""
    sq = cuadrado(img, 128)
    arr = np.asarray(sq, np.float32)
    hx, hy, iod = _geometria(cara)
    a = aspecto_por_defecto("imagen", color)
    a["piel"] = _muestra(arr, hx, hy + 0.15 * iod, 0.12 * iod)
    # pelo: lo que no es fondo en una franja encima de la frente
    n0 = arr.shape[0]
    fondo_ = _color_borde(arr)
    ya, yb = int(max(0, (hy - 2.0 * iod) * n0)), int(max(1, (hy - 1.0 * iod) * n0))
    xa, xb = int(max(0, (hx - 0.4 * iod) * n0)), int(min(n0, (hx + 0.4 * iod) * n0))
    zona = arr[ya:yb, xa:xb].reshape(-1, 3)
    zona = zona[np.sqrt(((zona - fondo_) ** 2).sum(-1)) > 40] if len(zona) else zona
    piel_ = np.array(_rgb(a["piel"]), np.float32)
    if len(zona) > 20:   # la frente no es pelo: se queda lo que mas se aparta de la piel
        dp = np.sqrt(((zona - piel_) ** 2).sum(-1))
        zona = zona[np.argsort(dp)[-max(9, len(zona) * 3 // 5):]]
    a["pelo"] = _hex(np.median(zona, axis=0)) if len(zona) > 8 else _muestra(arr, hx, max(0.02, hy - 1.2 * iod), 0.1 * iod)
    # ropa: lo que no es fondo en la franja de abajo, bajo la cabeza
    n = arr.shape[0]
    bg = _color_borde(arr)
    y0 = int(min(n - 4, (hy + 1.7 * iod) * n))
    x0, x1 = int(max(0, (hx - 0.28) * n)), int(min(n, (hx + 0.28) * n))
    franja = arr[y0:, x0:x1].reshape(-1, 3)
    lejos = franja[(np.sqrt(((franja - bg) ** 2).sum(-1)) > 40) & (np.sqrt(((franja - piel_) ** 2).sum(-1)) > 50)]
    # sin ropa que se distinga (foto de solo la cara, o ropa del color del fondo): la del color del agente
    ropa = _hex(np.median(lejos, axis=0)) if len(lejos) > 20 else a["ropa"]
    a["ropa"] = ropa
    a["pantalon"] = tono(ropa, -0.35)
    a["fondo"] = _hex(_color_borde(arr))
    a["gafas"] = a["barba"] = a["corbata"] = False
    if cara_valida(cara):
        a.update(rasgos_de_imagen(img, cara, a["piel"], a["pelo"]))
    return a


def _lum(c) -> float:
    r, g, b = (_rgb(c) if isinstance(c, str) else c)
    return 0.299 * r + 0.587 * g + 0.114 * b


def _dist(a, b) -> float:
    a, b = (_rgb(a) if isinstance(a, str) else a), (_rgb(b) if isinstance(b, str) else b)
    return math.sqrt(sum((float(x) - float(y)) ** 2 for x, y in zip(a, b)))


def rasgos_de_imagen(img: Image.Image, cara: dict, piel: str, pelo: str) -> dict:
    """Rasgos de la cara marcada para dibujar al mismo personaje en el salon: color de ojos, barba y largo del pelo
    (corto o melena, mirando si a los lados de la mandibula hay pelo o fondo)."""
    sq = cuadrado(img, 256)
    arr = np.asarray(sq, np.float32)
    n = arr.shape[0]
    hx, hy, iod = _geometria(cara)
    out: dict = {}
    # ojos: lo mas oscuro alrededor de cada marca (el iris), sin la pupila negra
    iris = []
    for ex, ey in ((cara["lx"], cara["ly"]), (cara["rx"], cara["ry"])):
        r = max(2, int(0.1 * iod * n))
        x, y = int(ex * n), int(ey * n)
        z = arr[max(0, y - r):y + r + 1, max(0, x - r):x + r + 1].reshape(-1, 3)
        if len(z):
            l = z @ np.array([0.299, 0.587, 0.114], np.float32)
            orden = np.argsort(l)
            iris.append(z[orden[len(z) // 8: len(z) // 2]])
    if iris:
        c = np.median(np.concatenate(iris), axis=0)
        c = c + (np.array([110, 90, 70], np.float32) - c) * 0.15 if c.max() < 40 else c   # muy oscuro: castaño oscuro
        out["ojos"] = _hex(c)
    # barba: la barbilla y las mejillas bajas mucho mas oscuras que la piel y del tono del pelo
    by = min(0.98, cara["my"] + 0.35 * iod)
    mb = min(0.98, cara["my"] + 0.2 * iod)
    zonas = [_muestra(arr, hx, by, 0.12 * iod), _muestra(arr, hx - 0.55 * iod, mb, 0.1 * iod),
             _muestra(arr, hx + 0.55 * iod, mb, 0.1 * iod)]
    oscuras = sum(1 for z in zonas if _lum(z) < _lum(piel) * 0.72 and _dist(z, pelo) < _dist(z, piel))
    out["barba"] = oscuras >= 2
    # melena: pelo a los dos lados de la mandibula
    fondo_ = _color_borde(arr)
    lados = 0
    for sd in (-1, 1):
        z = _muestra(arr, hx + sd * 1.25 * iod, hy + 1.0 * iod, 0.12 * iod)
        if _dist(z, pelo) < 60 and _dist(z, fondo_) > 50 and _dist(z, piel) > 45:
            lados += 1
    out["peinado"] = 4 if lados == 2 else (1 if lados == 1 else 0)
    return out


def cara_de_imagen(img: Image.Image, cara: dict | None = None, lado: int = 128) -> Image.Image:
    """Recorte de la cabeza (PNG con transparencia) que el salon y los despachos dibujan en lugar de la cara.

    Se recorta con la silueta del personaje (pelo incluido) y un ovalo de bordes suaves que deja fuera los hombros:
    asi la cabeza se integra en el cuerpo dibujado, sin el circulo con borde de antes. Si el fondo no se distingue
    del personaje queda solo el ovalo difuminado."""
    sq = cuadrado(img, 512).convert("RGBA")
    hx, hy, iod = _geometria(cara)
    r = max(0.12, 1.55 * iod)
    cx, cy = hx * 512, (hy - 0.2 * iod) * 512
    rp = r * 512
    caja = (int(cx - rp), int(cy - rp), int(cx + rp), int(cy + rp))
    rec = sq.crop(caja).resize((lado, lado), Image.LANCZOS)
    k = 4
    ov = Image.new("L", (lado * k, lado * k), 0)
    ImageDraw.Draw(ov).ellipse([lado * k * 0.1, lado * k * 0.02, lado * k * 0.9, lado * k * 0.98], fill=255)
    ov = ov.resize((lado, lado), Image.LANCZOS).filter(ImageFilter.GaussianBlur(lado / 28))
    sil = mascara(sq)
    alfa = np.asarray(ov, np.float32) / 255
    if sil.mean() < 0.999:   # hay fondo distinguible: manda la silueta
        ms = Image.fromarray((sil * 255).astype(np.uint8)).crop(caja).resize((lado, lado), Image.LANCZOS)
        sil_c = np.clip((np.asarray(ms, np.float32) / 255 - 0.45) / 0.5, 0, 1)   # sin el halo del color de fondo
        alfa = np.minimum(alfa * 1.25, sil_c)
    rec.putalpha(Image.fromarray(np.clip(alfa * 255, 0, 255).astype(np.uint8)))
    return rec


def animar_imagen(img: Image.Image, estado: str, cara: dict | None = None, lado: int = LADO, fps: int = FPS,
                  dur: float = DUR, transparente: bool = False, cada: int = 1) -> list[Image.Image]:
    """Clip de un estado a partir de una imagen: respira solo el personaje (el fondo queda quieto), inclina un poco la
    cabeza al pensar, asiente al crear, se mece al terminar y, con ojos y boca marcados, parpadea y habla."""
    base = cuadrado(img, lado)
    arr = np.asarray(base, np.float32)
    m = mascara(base)
    if transparente and m.min() >= 0.99:   # no se separa del fondo: busto en un ovalo suave
        ov = Image.new("L", (lado, lado), 0)
        ImageDraw.Draw(ov).ellipse([lado * 0.06, lado * 0.04, lado * 0.94, lado * 1.1], fill=255)
        m = np.asarray(ov.filter(ImageFilter.GaussianBlur(lado / 40)), np.float32) / 255
    elif transparente and cara_valida(cara):
        m = _completar_busto(m, cara, lado)
    placa = _placa(base, m) if m.min() < 0.99 else arr
    n = lado
    hx, hy, iod = _geometria(cara)
    yy = np.arange(n, dtype=np.float32)[:, None] / n
    xx = np.arange(n, dtype=np.float32)[None, :] / n
    peso_v = np.clip((1.0 - yy) / 1.0, 0, 1) ** 1.2              # abajo quieto, la cabeza es lo que mas sube
    cuello = min(0.95, hy + 1.6 * iod)
    peso_h = np.clip((cuello - yy) / max(0.1, cuello), 0, 1)       # por encima del cuello se inclina
    ok_cara = cara_valida(cara)
    piel = np.array(_rgb(_muestra(arr, hx, hy + 0.15 * iod, 0.1 * iod)), np.float32) if ok_cara else None
    frames = []
    for i in range(0, max(2, int(round(fps * dur))), max(1, cada)):
        t = i / fps
        p = pose(estado, t, dur)
        sube = (p["respira"] * 0.006 + p["dy"] * 0.0025)            # fraccion del lado
        inc = p["giro"] * 0.25 + p["dx"] * 0.002
        sy = (yy + sube * peso_v) * n
        sx = (xx - inc * peso_h * (1 - yy)) * n
        sy = np.clip(sy, 0, n - 1.001)
        sx = np.clip(np.broadcast_to(sx, (n, n)), 0, n - 1.001)
        sy = np.broadcast_to(sy, (n, n))
        x0, y0 = sx.astype(np.int32), sy.astype(np.int32)
        fx, fy = (sx - x0)[..., None], (sy - y0)[..., None]
        def g(a, yi, xi):
            return a[yi, xi]
        def bil(a):
            return (g(a, y0, x0) * (1 - fx) * (1 - fy) + g(a, y0, x0 + 1) * fx * (1 - fy)
                    + g(a, y0 + 1, x0) * (1 - fx) * fy + g(a, y0 + 1, x0 + 1) * fx * fy)
        fig = bil(arr)
        mm = bil(m[..., None])
        if transparente:   # solo el personaje, con la silueta como transparencia
            alfa = np.clip((mm[..., 0] - 0.35) / 0.6, 0, 1)
            im = Image.fromarray(np.dstack([np.clip(fig, 0, 255), alfa * 255]).astype(np.uint8), "RGBA")
        else:
            out = placa * (1 - mm) + fig * mm
            im = Image.fromarray(np.clip(out, 0, 255).astype(np.uint8))
        if ok_cara:
            d = ImageDraw.Draw(im)
            dy_px = -sube * n * (1 - hy)
            op = p["ojos"]
            if op < 0.85:
                for ex, ey in ((cara["lx"], cara["ly"]), (cara["rx"], cara["ry"])):
                    cx, cy, r = ex * n, ey * n + dy_px, iod * n * 0.26
                    alto = r * 0.62 * (1 - op)
                    d.ellipse([cx - r, cy - r * 0.62, cx + r, cy - r * 0.62 + 2 * alto], fill=tuple(int(v) for v in piel))
                    if op < 0.3:
                        d.arc([cx - r, cy - r * 0.4, cx + r, cy + r * 0.4], 20, 160, fill=tuple(int(v * 0.55) for v in piel),
                              width=max(1, n // 200))
            ab = p["boca"]
            if ab > 0.06:
                cx, cy = cara["mx"] * n, cara["my"] * n + dy_px
                w, h = iod * n * 0.32, iod * n * 0.16 * ab
                d.ellipse([cx - w, cy - h, cx + w, cy + h], fill=(70, 24, 30))
        frames.append(im)
    return frames


# ------------------------------------------------------------------------------------------------ guardar
# ------------------------------------------------------------------------------------------------ figura del salon
FIGURA_FOTOS = 8      # fotogramas por fila
FIGURA_ALTO = 256     # alto de cada fotograma en pixeles


def _completar_busto(m: np.ndarray, cara: dict | None, lado: int) -> np.ndarray:
    """Si la ropa es del color del fondo (camisa blanca sobre pared blanca) la silueta se queda en la cabeza: se le
    añaden los hombros y el pecho con la forma de un busto, desde el cuello hasta abajo."""
    hx, hy, iod = _geometria(cara)
    cuello = min(0.98, hy + 1.55 * iod)
    f0 = int(min(lado * 0.97, (cuello + 0.3 * iod) * lado))
    f1 = int(min(lado, max(f0 + 3, (cuello + 1.3 * iod) * lado)))
    if float(m[f0:f1, :].mean()) > 0.2:   # justo debajo del cuello ya hay hombros: tiene cuerpo
        return m
    ov = Image.new("L", (lado, lado), 0)
    d = ImageDraw.Draw(ov)
    y0 = cuello * lado
    ancho = 2.6 * iod * lado
    d.polygon([(hx * lado - 0.55 * iod * lado, y0 - 0.2 * iod * lado), (hx * lado + 0.55 * iod * lado, y0 - 0.2 * iod * lado),
               (hx * lado + ancho, y0 + 0.9 * iod * lado), (hx * lado + ancho * 1.05, lado), (hx * lado - ancho * 1.05, lado),
               (hx * lado - ancho, y0 + 0.9 * iod * lado)], fill=255)
    b = np.asarray(ov.filter(ImageFilter.GaussianBlur(lado / 60)), np.float32) / 255
    return np.maximum(m, b)


def _dibujo(frames: list[Image.Image]) -> list[Image.Image]:
    """Pasa los fotogramas del avatar al estilo del salon: colores mas planos (la misma paleta en todos, para que no
    parpadeen), sin el grano de la foto y con un trazo oscuro en el contorno, como los personajes dibujados."""
    if not frames:
        return frames
    lisos = [f.convert("RGB").filter(ImageFilter.MedianFilter(5)) for f in frames]
    pal = lisos[0].quantize(32, method=Image.Quantize.MEDIANCUT)
    out = []
    for f, li in zip(frames, lisos):
        plano = li.quantize(palette=pal, dither=Image.Dither.NONE).convert("RGB")
        plano = Image.blend(plano, li, 0.5).filter(ImageFilter.SMOOTH)   # tonos planos pero sin manchas
        alfa = f.getchannel("A").point(lambda v: 255 if v > 110 else 0).filter(ImageFilter.GaussianBlur(0.8))
        dentro = alfa.filter(ImageFilter.MinFilter(5))
        trazo = Image.fromarray(np.clip(np.asarray(alfa, np.int16) - np.asarray(dentro, np.int16), 0, 255).astype(np.uint8))
        plano = Image.composite(Image.new("RGB", plano.size, (38, 26, 24)), plano, trazo.point(lambda v: int(v * 0.8)))
        plano.putalpha(alfa)
        out.append(plano)
    return out


def entero(img: Image.Image, cara: dict | None = None) -> tuple[Image.Image, dict | None]:
    """La imagen original entera en un cuadrado (con el color del fondo a los lados), y las marcas de la cara pasadas
    del recorte de ``cuadrado`` a ese cuadrado: asi una foto de cuerpo entero no pierde la cabeza ni los pies."""
    img = img.convert("RGB")
    w, h = img.size
    if w == h:
        return img, cara
    s = min(w, h)
    x0, y0 = (w - s) // 2, max(0, min(h - s, int((h - s) * 0.3)))
    lado = max(w, h)
    px, py = (lado - w) // 2, (lado - h) // 2
    fondo = Image.new("RGB", (lado, lado), tuple(int(v) for v in _color_borde(np.asarray(img, np.float32))))
    fondo.paste(img, (px, py))
    if not cara_valida(cara):
        return fondo, cara
    c2 = dict(cara)
    for kx, ky in (("lx", "ly"), ("rx", "ry"), ("mx", "my")):
        c2[kx] = (x0 + cara[kx] * s + px) / lado
        c2[ky] = (y0 + cara[ky] * s + py) / lado
    return fondo, c2


def figura(img: Image.Image, cara: dict | None = None) -> tuple[Image.Image, dict]:
    """El personaje del avatar, entero y recortado, para el salon y los despachos: una tira de fotogramas sin fondo
    (fila 0 en reposo, fila 1 hablando) y donde esta su cabeza. Asi en la sala se ve el mismo personaje del avatar,
    con su ropa y su cuerpo, respirando y moviendo la boca, y no una cara pegada a un cuerpo dibujado."""
    lado = 384
    paso = max(1, int(round(FPS * DUR)) // FIGURA_FOTOS)
    filas = [_dibujo(animar_imagen(img, e, cara, lado, transparente=True, cada=paso)[:FIGURA_FOTOS])
             for e in ("idle", "working")]
    caja = None
    for fila in filas:
        for f in fila:
            b = f.getchannel("A").point(lambda v: 255 if v > 24 else 0).getbbox()
            if b:
                caja = b if caja is None else (min(caja[0], b[0]), min(caja[1], b[1]), max(caja[2], b[2]), max(caja[3], b[3]))
    caja = caja or (0, 0, lado, lado)
    w0, h0 = caja[2] - caja[0], caja[3] - caja[1]
    alto = FIGURA_ALTO
    ancho = max(8, int(round(w0 * alto / max(1, h0))))
    tira = Image.new("RGBA", (ancho * FIGURA_FOTOS, alto * 2), (0, 0, 0, 0))
    for r, fila in enumerate(filas):
        for c in range(FIGURA_FOTOS):
            f = fila[c % len(fila)].crop(caja).resize((ancho, alto), Image.LANCZOS)
            tira.paste(f, (c * ancho, r * alto))
    hx, hy, iod = _geometria(cara)
    if not cara_valida(cara):   # sin marcas: la cabeza es lo de arriba de la silueta
        a0 = np.asarray(filas[0][0].getchannel("A"), np.float32) / 255
        filas_on = np.where(a0.max(1) > 0.5)[0]
        if len(filas_on):
            top, bot = int(filas_on[0]), int(filas_on[-1])
            fila_c = min(bot, top + int(0.06 * (bot - top)))
            cols = np.where(a0[fila_c] > 0.5)[0]
            if len(cols):
                ancho_c = float(cols[-1] - cols[0] + 1)
                hx, hy = float(cols.mean()) / lado, (top + ancho_c * 0.6) / lado
                iod = ancho_c / lado / 2.3
    meta = {"n": FIGURA_FOTOS, "w": ancho, "h": alto,
            # centro de la cabeza y su ancho, en fraccion del fotograma
            "cx": round((hx * lado - caja[0]) / w0, 4), "cy": round((hy * lado - caja[1]) / h0, 4),
            "cabeza": round(2.3 * iod * lado / w0, 4)}
    # busto (retrato de cabeza y hombros) o cuerpo entero: con busto el salon dibuja debajo el resto del cuerpo
    bajo = (caja[3] - hy * lado) / max(1.0, 2.3 * iod * lado)
    meta["busto"] = bool(bajo < 2.2)
    return tira, meta


# ------------------------------------------------------------------------------------------------ miniaturas
def formato_miniatura() -> str:
    """WebP si esta Pillow lo sabe escribir (mucho mas ligero); si no, PNG."""
    try:
        from PIL import features
        return "webp" if features.check("webp") else "png"
    except Exception:  # noqa: BLE001
        return "png"


def guardar_miniatura(img: Image.Image, destino: Path) -> Path:
    destino.parent.mkdir(parents=True, exist_ok=True)
    tmp = destino.with_name(destino.name + ".tmp")
    if destino.suffix == ".webp":
        img.save(tmp, "WEBP", quality=86, method=4)
    elif destino.suffix in (".jpg", ".jpeg"):
        img.convert("RGB").save(tmp, "JPEG", quality=88, optimize=True)
    else:
        img.save(tmp, "PNG", optimize=True)
    tmp.replace(destino)
    return destino


def reducir(img: Image.Image, lado: int) -> Image.Image:
    """Cuadrado de ``lado`` pixeles con buen filtro (reduce primero a saltos enteros: rapido y nitido)."""
    w, h = img.size
    if w != h:
        q = min(w, h)
        img = img.crop(((w - q) // 2, 0, (w - q) // 2 + q, q))
    f = img.size[0] // (lado * 2)
    if f >= 2:
        img = img.reduce(f)
    return img.resize((lado, lado), Image.LANCZOS) if img.size[0] != lado else img.copy()


def recorte_imagen(img: Image.Image, lado: int = 512) -> Image.Image:
    """El personaje de una imagen sin su fondo (RGBA): la «pegatina» del avatar."""
    sq = cuadrado(img, lado).convert("RGBA")
    m = mascara(sq)
    if m.mean() >= 0.999:   # no se separa del fondo: ovalo suave
        ov = Image.new("L", (lado, lado), 0)
        ImageDraw.Draw(ov).ellipse([lado * 0.06, lado * 0.04, lado * 0.94, lado * 1.1], fill=255)
        sq.putalpha(ov.filter(ImageFilter.GaussianBlur(lado / 40)))
    else:
        sq.putalpha(Image.fromarray((m * 255).astype(np.uint8)))
    return sq


# momento de cada clip que mejor lo resume (fraccion de la duracion)
MOMENTO = {"waking": 0.55, "idle": 0.3, "connecting": 0.3, "working": 0.42, "waiting_for_subagents": 0.42,
           "making_something": 0.5, "milestone_level_up": 0.3}


def fotograma_estado(aspecto: dict, estado: str, lado: int = 192, transparente: bool = False) -> Image.Image:
    """Un fotograma representativo del estado (para las miniaturas de cada estado)."""
    return pintar(aspecto, estado, DUR * MOMENTO.get(estado, 0.3), lado, transparente=transparente)


def fotograma_de_clip(ruta: Path, fraccion: float = 0.35) -> Image.Image | None:
    """Un fotograma de un clip ya hecho (GIF/WebP con Pillow; MP4 con ffmpeg si lo hay)."""
    try:
        im = Image.open(ruta)
        n = getattr(im, "n_frames", 1)
        im.seek(min(n - 1, int(n * fraccion)))
        return im.convert("RGB")
    except Exception:  # noqa: BLE001
        pass
    ff = ffmpeg()
    if not ff:
        return None
    with tempfile.TemporaryDirectory() as d:
        out = Path(d) / "f.png"
        try:
            subprocess.run([ff, "-y", "-loglevel", "error", "-ss", f"{DUR * fraccion:.2f}", "-i", str(ruta),
                            "-frames:v", "1", str(out)], capture_output=True, timeout=60)
            return Image.open(out).convert("RGB") if out.exists() else None
        except (OSError, subprocess.SubprocessError):
            return None


def _fuente(tam: int):
    from PIL import ImageFont
    try:
        return ImageFont.load_default(tam)
    except TypeError:   # Pillow antiguo
        return ImageFont.load_default()


def hoja(fichas: list[tuple[Image.Image, str, str]], lado: int = 192, columnas: int = 0,
         titulo: str = "") -> Image.Image:
    """Hoja de miniaturas: cada ficha es (imagen, nombre, color). Fondo claro, nombre debajo y un filete del color."""
    n = max(1, len(fichas))
    columnas = columnas or min(6, max(2, math.ceil(math.sqrt(n * 1.4))))
    filas = math.ceil(n / columnas)
    m, pie, cab = max(12, lado // 12), max(26, lado // 6), (max(34, lado // 4) if titulo else 0)
    W = columnas * (lado + m) + m
    H = cab + filas * (lado + pie + m) + m
    out = Image.new("RGB", (W, H), "#f4f1ea")
    d = ImageDraw.Draw(out)
    f, ft = _fuente(max(12, lado // 11)), _fuente(max(16, lado // 7))
    if titulo:
        d.text((m, m // 2 + 4), titulo, fill="#2a2f3a", font=ft)
    for i, (img, nombre, color) in enumerate(fichas):
        x = m + (i % columnas) * (lado + m)
        y = cab + m + (i // columnas) * (lado + pie + m)
        d.rounded_rectangle([x - 3, y - 3, x + lado + 3, y + lado + pie], radius=10, fill="#ffffff",
                            outline="#e2ddd2")
        ficha = reducir(img.convert("RGBA"), lado)
        fondo = Image.new("RGBA", ficha.size, _rgba(tono(color or "#00f0ff", 0.82)))
        fondo.alpha_composite(ficha)
        out.paste(fondo.convert("RGB"), (x, y))
        d.rectangle([x, y + lado, x + lado, y + lado + 3], fill=color or "#00f0ff")
        texto = (nombre or "")[:22]
        try:
            tw = d.textlength(texto, font=f)
        except Exception:  # noqa: BLE001
            tw = len(texto) * lado / 18
        d.text((x + (lado - tw) / 2, y + lado + 7), texto, fill="#2a2f3a", font=f)
    return out


def ffmpeg() -> str | None:
    return shutil.which("ffmpeg")


def formato(preferido: str = "auto") -> str:
    if preferido in ("gif", "mp4"):
        return "mp4" if preferido == "mp4" and ffmpeg() else "gif"
    return "mp4" if ffmpeg() else "gif"


def guardar_gif(frames: list[Image.Image], destino: Path, fps: int = FPS) -> None:
    pal = frames[0].quantize(colors=255, method=Image.Quantize.MEDIANCUT)
    q = [pal] + [f.quantize(palette=pal, dither=Image.Dither.NONE) for f in frames[1:]]
    tmp = destino.with_suffix(destino.suffix + ".tmp")
    q[0].save(tmp, format="GIF", save_all=True, append_images=q[1:], duration=int(1000 / fps), loop=0, disposal=1)
    tmp.replace(destino)


def guardar_mp4(frames: list[Image.Image], destino: Path, fps: int = FPS) -> None:
    ff = ffmpeg()
    if not ff:
        raise RuntimeError("ffmpeg no esta disponible")
    w, h = frames[0].size
    tmp = destino.with_name(destino.stem + ".tmp.mp4")
    cmd = [ff, "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{w}x{h}", "-r", str(fps),
           "-i", "-", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-preset", "veryfast", "-crf", "23",
           "-movflags", "+faststart", str(tmp)]
    datos = b"".join(f.convert("RGB").tobytes() for f in frames)
    r = subprocess.run(cmd, input=datos, capture_output=True, timeout=180)
    if r.returncode != 0 or not tmp.exists():
        tmp.unlink(missing_ok=True)
        raise RuntimeError((r.stderr or b"").decode("utf-8", "replace")[-300:] or "ffmpeg fallo")
    tmp.replace(destino)


def guardar_clip(frames: list[Image.Image], destino: Path, fps: int = FPS) -> Path:
    destino.parent.mkdir(parents=True, exist_ok=True)
    if destino.suffix == ".mp4":
        try:
            guardar_mp4(frames, destino, fps)
            return destino
        except (RuntimeError, OSError, subprocess.SubprocessError):
            destino = destino.with_suffix(".gif")
    guardar_gif(frames, destino, fps)
    return destino


def png(img: Image.Image) -> bytes:
    b = io.BytesIO()
    img.save(b, format="PNG")
    return b.getvalue()


def primer_fotograma(datos: bytes, nombre: str) -> Image.Image | None:
    """Imagen fija de un clip importado: el primer fotograma de un GIF/WebP o, con ffmpeg, de un video."""
    try:
        return Image.open(io.BytesIO(datos)).convert("RGB")
    except Exception:  # noqa: BLE001
        pass
    ff = ffmpeg()
    if not ff:
        return None
    with tempfile.TemporaryDirectory() as d:
        src = Path(d) / ("clip" + Path(nombre).suffix)
        src.write_bytes(datos)
        out = Path(d) / "f.png"
        try:
            subprocess.run([ff, "-y", "-loglevel", "error", "-i", str(src), "-frames:v", "1", str(out)],
                           capture_output=True, timeout=60)
            return Image.open(out).convert("RGB") if out.exists() else None
        except (OSError, subprocess.SubprocessError):
            return None
