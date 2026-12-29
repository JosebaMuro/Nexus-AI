"""Avatares animados con el formato de Meta Muse (el sistema de avatares del proyecto «9000 tokens»), con un avatar
para cada agente.

Cada avatar es un «paquete Muse»: una carpeta en ``data/avatares-animados/<id>/`` con

    avatar.json              manifiesto (format: "muse-avatar")
    avatar.png | .webp       imagen fija
    animations/<estado>.mp4  un clip por estado (.mp4, .webm o .gif), en bucle
    animations/<estado>-dark.*  variantes oscuras (opcional)
    cara.png                 recorte redondo de la cabeza (lo usan el salon y los despachos)

Estados de Muse: waking, idle, connecting, working, waiting_for_subagents, making_something y milestone_level_up. Si
falta el clip de un estado se usa el de respaldo (``RESPALDO``) y si no hay ninguno, la imagen fija.

Ademas del formato Muse, el manifiesto lleva ``aspecto``: la paleta y los rasgos del personaje (piel, pelo, peinado,
ropa...). El salon y los despachos dibujan a cada agente con el aspecto de su avatar y, si el avatar sale de una
imagen, con la cara de esa imagen. Asi el agente tiene la misma estetica en el chat, en su despacho y en las reuniones.

Origen de cada avatar (``origen``):

* ``agente``: el avatar automatico de un agente. Se dibuja sin IA con su aspecto (``avatares_render.pintar``) y se
  rehace solo si cambia el color o el sexo del agente, mientras no se haya editado.
* ``retrato``: un personaje dibujado con un aspecto elegido en el editor.
* ``imagen``: creado desde una foto o un dibujo (o una imagen hecha con IA a partir de una peticion).
* ``paquete``: importado (ZIP, carpeta o ficheros sueltos, tambien los paquetes de la comunidad de Muse).

Los clips que faltan de los avatares dibujados o creados desde imagen se generan la primera vez que se piden, sin IA y
sin conexion.
"""
from __future__ import annotations

import hashlib
import io
import json
import re
import shutil
import threading
import time
import unicodedata
import zipfile
from pathlib import Path

from PIL import Image

from . import avatares_render as R
from . import log, paths

L = log.get("avatares-animados")

FORMATO = "muse-avatar"
ESTADOS = ["waking", "idle", "connecting", "working", "waiting_for_subagents", "making_something", "milestone_level_up"]
RESPALDO = {"connecting": "idle", "waking": "idle", "waiting_for_subagents": "working", "working": "idle",
            "making_something": "working", "milestone_level_up": "idle"}
ETIQUETAS = {"waking": "despertando", "idle": "en reposo", "connecting": "conectando", "working": "pensando",
             "waiting_for_subagents": "esperando a sus ayudantes", "making_something": "creando algo",
             "milestone_level_up": "¡hecho!"}
CARA_V = 2   # 2: cabeza recortada con la silueta (la 1 era un circulo)
# rasgos que se sacan de la foto para dibujar al personaje en el salon; 1: + ojos, barba y largo del pelo (4.9.1)
RASGOS = ("piel", "pelo", "ropa", "pantalon", "ojos", "barba", "peinado")
RASGOS_V = 1
# estados que se generan solos (connecting y waiting_for_subagents usan el de respaldo, como en Muse)
GENERADOS = ["waking", "idle", "working", "making_something", "milestone_level_up"]
EXT_CLIP = (".mp4", ".webm", ".gif", ".webp", ".mov", ".m4v")
EXT_IMG = (".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp")
MAX_FICHERO = 64 * 1024 * 1024
MAX_ZIP = 256 * 1024 * 1024
_ID_OK = re.compile(r"^[a-z0-9][a-z0-9-]{0,63}$")
_RUTA_OK = re.compile(r"^[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$")

_cerrojos: dict[str, threading.Lock] = {}
_cerrojo_global = threading.Lock()


def _cerrojo(aid: str) -> threading.Lock:
    with _cerrojo_global:
        return _cerrojos.setdefault(aid, threading.Lock())


def carpeta() -> Path:
    return paths.sub("avatares-animados")


def id_valido(aid: str) -> bool:
    return bool(_ID_OK.match(aid or "")) and ".." not in aid


def _plano(s: str) -> str:
    return unicodedata.normalize("NFKD", s).encode("ascii", "ignore").decode().lower()


def nuevo_id(nombre: str) -> str:
    base = re.sub(r"[^a-z0-9]+", "-", _plano(nombre or "avatar")).strip("-")[:40] or "avatar"
    aid, n = base, 2
    while (carpeta() / aid).exists():
        aid, n = f"{base}-{n}", n + 1
    return aid


def id_de_agente(agente_id: str) -> str:
    base = re.sub(r"[^a-z0-9]+", "-", _plano(agente_id)).strip("-")[:50] or "agente"
    return f"agente-{base}"


# ------------------------------------------------------------------------------------------------ manifiesto
def cargar(aid: str) -> dict | None:
    if not id_valido(aid):
        return None
    p = carpeta() / aid / "avatar.json"
    try:
        a = json.loads(p.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    a["id"] = aid
    a.setdefault("states", {})
    a.setdefault("dark", {})
    return a


def guardar(a: dict) -> dict:
    a["format"], a["version"] = FORMATO, 1
    a["rev"] = int(time.time() * 1000)
    d = carpeta() / a["id"]
    d.mkdir(parents=True, exist_ok=True)
    tmp = d / "avatar.json.tmp"
    tmp.write_text(json.dumps(a, ensure_ascii=False, indent=1), encoding="utf-8")
    tmp.replace(d / "avatar.json")
    preparar_en_fondo(a["id"])
    return a


def lista() -> list[dict]:
    out = []
    for d in sorted(carpeta().iterdir()) if carpeta().exists() else []:
        if d.is_dir():
            a = cargar(d.name)
            if a:
                out.append(a)
    return out


def fichero(aid: str, rel: str) -> Path | None:
    """Ruta segura de un fichero del paquete (no sale de su carpeta)."""
    if not id_valido(aid) or not _RUTA_OK.match(rel or "") or ".." in rel.split("/"):
        return None
    base = (carpeta() / aid).resolve()
    p = (base / rel).resolve()
    try:
        p.relative_to(base)
    except ValueError:
        return None
    return p


def clip(a: dict, estado: str, oscuro: bool = False) -> str:
    """Ruta relativa del clip de un estado siguiendo los respaldos; "" si no hay ninguno (se usa la imagen fija)."""
    visto = set()
    e = estado
    while e and e not in visto:
        visto.add(e)
        if oscuro and a.get("dark", {}).get(e):
            return a["dark"][e]
        if a.get("states", {}).get(e):
            return a["states"][e]
        e = RESPALDO.get(e, "")
    return ""


def resumen(a: dict) -> dict:
    """Lo que necesita la interfaz: estados con su URL (los que faltan se generan al pedirlos)."""
    aid, rev = a["id"], a.get("rev", 0)
    url = lambda rel: f"/api/avatares-animados/{aid}/f/{rel}?v={rev}"   # noqa: E731
    estados = {}
    for e in ESTADOS:
        rel = clip(a, e)
        if not rel and _generable(a):
            rel = clip(a, e) or f"animations/{_estado_generado(e)}.{_ext_generada(a)}"
        estados[e] = url(rel) if rel else ""
    return {
        "id": aid, "nombre": a.get("name", aid), "origen": a.get("origen", "paquete"), "rev": rev,
        "agente": (a.get("auto") or {}).get("agente", ""), "editado": bool((a.get("auto") or {}).get("editado")),
        "imagen": url(a["still"]) if a.get("still") else "", "cara": url("cara.png") if a.get("cara") else "",
        "estados": estados, "propios": sorted(a.get("states", {})), "oscuros": sorted(a.get("dark", {})),
        "aspecto": a.get("aspecto") or {}, "marcas": a.get("face") or None, "creado": a.get("created", 0),
        "miniatura": url_miniatura(aid, rev, 96), "miniatura2x": url_miniatura(aid, rev, 192),
        "recorte": url_miniatura(aid, rev, 512, recorte=True, formato="png"),
        "miniaturas": {e: url_miniatura(aid, rev, 192, estado=e) for e in ESTADOS},
    }


def _generable(a: dict) -> bool:
    return a.get("origen") in ("agente", "retrato", "imagen") and bool(a.get("aspecto") or a.get("still"))


def _estado_generado(e: str) -> str:
    return e if e in GENERADOS else RESPALDO.get(e, "idle")


def _ext_generada(a: dict) -> str:
    return a.get("ext_clip") or "gif"


# ------------------------------------------------------------------------------------------------ crear
def _base(nombre: str, origen: str, aid: str | None = None) -> dict:
    return {"format": FORMATO, "version": 1, "id": aid or nuevo_id(nombre), "name": (nombre or "Avatar")[:60],
            "states": {}, "dark": {}, "origen": origen, "created": int(time.time())}


def _escribir_fija(a: dict, img: Image.Image) -> None:
    d = carpeta() / a["id"]
    d.mkdir(parents=True, exist_ok=True)
    img.convert("RGB").save(d / "avatar.png")
    a["still"] = "avatar.png"


def _escribir_cara(a: dict, img: Image.Image | None) -> None:
    d = carpeta() / a["id"]
    if img is None:
        (d / "cara.png").unlink(missing_ok=True)
        a.pop("cara", None)
        return
    img.save(d / "cara.png")
    a["cara"] = "cara.png"
    a["cara_v"] = CARA_V


def _borrar_generados(a: dict) -> None:
    """Quita los clips generados (no los propios) para que se rehagan al pedirlos."""
    d = carpeta() / a["id"] / "animations"
    propios = set(a.get("states", {}).values()) | set(a.get("dark", {}).values())
    if d.exists():
        for f in d.iterdir():
            if f"animations/{f.name}" not in propios:
                f.unlink(missing_ok=True)


def crear_retrato(nombre: str, aspecto: dict, aid: str | None = None, origen: str = "retrato",
                  formato: str = "auto") -> dict:
    a = _base(nombre, origen, aid)
    a["aspecto"] = R.normalizar_aspecto(aspecto, R.aspecto_por_defecto(a["id"], aspecto.get("fondo", "#00f0ff")))
    a["ext_clip"] = R.formato(formato)
    _escribir_fija(a, R.pintar(a["aspecto"], "idle", 0.0))
    return guardar(a)


def crear_desde_imagen(nombre: str, datos: bytes, color: str = "#00f0ff", formato: str = "auto",
                       aid: str | None = None) -> dict:
    img = _abrir_imagen(datos)
    a = _base(nombre, "imagen", aid)
    sq = R.cuadrado(img, 512)
    a["face"] = R.detectar_cara(sq)
    a["aspecto"] = R.aspecto_de_imagen(sq, a["face"], color)
    a["ext_clip"] = R.formato(formato)
    _escribir_fija(a, sq)
    (carpeta() / a["id"] / "original.png").write_bytes(R.png(img.convert("RGB")))
    _escribir_cara(a, R.cara_de_imagen(sq, a["face"]))
    return guardar(a)


def _abrir_imagen(datos: bytes) -> Image.Image:
    if len(datos) > MAX_FICHERO:
        raise ValueError("La imagen es demasiado grande (máximo 64 MB)")
    try:
        img = Image.open(io.BytesIO(datos))
        img.load()
        return img
    except Exception as e:  # noqa: BLE001
        raise ValueError(f"No se reconoce la imagen: {e}") from e


# ------------------------------------------------------------------------------------------------ agentes
def asegurar_agente(agente) -> dict:
    """El avatar automatico de un agente (lo crea o lo pone al dia si cambio su color o su sexo)."""
    aid = id_de_agente(agente.id)
    color, sexo = getattr(agente, "color", "") or "#00f0ff", getattr(agente, "sexo", "") or ""
    with _cerrojo(aid):
        a = cargar(aid)
        if a and a.get("origen") == "agente":
            auto = a.get("auto") or {}
            if auto.get("editado") or (auto.get("color") == color and auto.get("sexo") == sexo):
                return a
            base = R.aspecto_por_defecto(agente.id, color, sexo)
            a["aspecto"] = base
            a["auto"] = {"agente": agente.id, "color": color, "sexo": sexo}
            _escribir_fija(a, R.pintar(base, "idle", 0.0))
            _borrar_generados(a)
            return guardar(a)
        if a:   # existe otro avatar con ese id (importado a mano): se respeta
            return a
        a = crear_retrato(getattr(agente, "name", agente.id) or agente.id, R.aspecto_por_defecto(agente.id, color, sexo),
                          aid=aid, origen="agente")
        a["auto"] = {"agente": agente.id, "color": color, "sexo": sexo}
        return guardar(a)


def avatar_de_agente(agente) -> dict | None:
    """El avatar que usa un agente: el elegido (``agente.avatar``) o, si no hay, su avatar automatico."""
    elegido = getattr(agente, "avatar", "") or ""
    if elegido:
        a = cargar(elegido)
        if a:
            return a
    try:
        return asegurar_agente(agente)
    except Exception as e:  # noqa: BLE001
        L.warning("No se pudo preparar el avatar de %s: %s", getattr(agente, "id", "?"), e)
        return None


def aspecto_escena(a: dict | None) -> dict | None:
    """Lo que el salon y los despachos necesitan para dibujar al personaje con la estetica de su avatar.

    El personaje se genera a partir del avatar, no se pega su cara: los avatares dibujados se pintan con su aspecto (es
    el mismo personaje); los de foto de cabeza y hombros, con los rasgos que se sacan de la foto (piel, pelo y su largo,
    ojos, barba, ropa) en el mismo dibujo que los demas; y los de cuerpo entero (fotos o paquetes) llevan su ``figura``,
    el propio personaje del avatar recortado, pasado a dibujo y animado."""
    if not a:
        return None
    asp = dict(a.get("aspecto") or {})
    fig = None if _es_dibujo(a) else figura_hecha(a)
    if not asp and not fig:
        if a.get("still"):
            preparar_en_fondo(a["id"])
        return None
    out = {"avatar": a["id"], "rev": a.get("rev", 0), **asp}
    if fig and not fig.get("busto"):
        out["figura"] = fig   # cuerpo entero: el propio personaje del avatar, pasado a dibujo
    elif not _es_dibujo(a) and a.get("still"):
        preparar_en_fondo(a["id"])
    return out


def figura_hecha(a: dict) -> dict | None:
    """La figura del salon si ya esta hecha para la version actual del avatar (url y medidas)."""
    d = carpeta() / a["id"] / "miniaturas"
    try:
        if (d / ".rev").read_text() != str(a.get("rev", 0)):
            return None
        meta = json.loads((d / "figura.json").read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    if not (d / "figura.png").exists():
        return None
    return {**meta, "url": f"/api/avatares-animados/{a['id']}/f/miniaturas/figura.png?v={a.get('rev', 0)}"}


def hacer_figura(aid: str) -> dict | None:
    """Crea la figura del salon de un avatar de foto o de paquete: el personaje entero del avatar, sin fondo, en una
    tira de fotogramas en reposo y hablando (``miniaturas/figura.png`` y ``figura.json``)."""
    a = cargar(aid)
    if not a or _es_dibujo(a):
        return None
    hecha = figura_hecha(a)
    if hecha:
        return hecha
    img, cara = None, a.get("face")
    orig = carpeta() / aid / "original.png"
    if orig.exists():   # la foto entera: si es de cuerpo entero, el recorte cuadrado le quitaria la cabeza o los pies
        try:
            img, cara = R.entero(Image.open(orig), cara)
        except OSError:
            img = None
    if img is None:
        img = _imagen_fija(a)
    if img is None:
        return None
    with _cerrojo(aid):
        d = _carpeta_mini(a)
        tira, meta = R.figura(img, cara)
        R.guardar_miniatura(tira, d / "figura.png")
        (d / "figura.json").write_text(json.dumps(meta), encoding="utf-8")
    return figura_hecha(a)


# ------------------------------------------------------------------------------------------------ clips bajo demanda
def generar_clip(aid: str, rel: str) -> Path | None:
    """Genera un clip que falta (``animations/<estado>.<ext>``) de un avatar dibujado o creado desde imagen."""
    m = re.match(r"^animations/([a-z_]+)\.(gif|mp4)$", rel or "")
    if not m or m.group(1) not in ESTADOS:
        return None
    with _cerrojo(aid):
        a = cargar(aid)
        if not a or not _generable(a):
            return None
        estado = _estado_generado(m.group(1))
        destino = carpeta() / aid / "animations" / f"{estado}.{m.group(2)}"
        if destino.exists():
            return destino
        alt = destino.with_suffix(".gif")
        if alt.exists():
            return alt
        t0 = time.time()
        if (a.get("origen") == "imagen" or a.get("imagen_propia")) and a.get("still"):
            base = Image.open(carpeta() / aid / a["still"]).convert("RGB")
            frames = R.animar_imagen(base, estado, a.get("face"))
        else:
            frames = R.clip_retrato(a["aspecto"], estado)
        hecho = R.guardar_clip(frames, destino)
        L.info("Clip %s de %s en %.1f s (%s)", estado, aid, time.time() - t0, hecho.suffix)
        return hecho


# ------------------------------------------------------------------------------------------------ miniaturas
LADOS_MINI = (48, 64, 96, 128, 192, 256, 384, 512)


def url_miniatura(aid: str, rev: int, lado: int = 96, estado: str = "", recorte: bool = False,
                  formato: str = "") -> str:
    q = f"lado={lado}"
    if estado:
        q += f"&estado={estado}"
    if recorte:
        q += "&recorte=1"
    if formato:
        q += f"&formato={formato}"
    return f"/api/avatares-animados/{aid}/miniatura?{q}&v={rev}"


def _carpeta_mini(a: dict) -> Path:
    """Carpeta de miniaturas del avatar; se vacia sola si el avatar cambio (marca con su ``rev``)."""
    d = carpeta() / a["id"] / "miniaturas"
    marca = d / ".rev"
    rev = str(a.get("rev", 0))
    try:
        vigente = marca.read_text() == rev
    except OSError:
        vigente = False
    if not vigente:
        shutil.rmtree(d, ignore_errors=True)
        d.mkdir(parents=True, exist_ok=True)
        marca.write_text(rev)
    return d


def _es_dibujo(a: dict) -> bool:
    return a.get("origen") in ("agente", "retrato") and not a.get("imagen_propia") and bool(a.get("aspecto"))


def _imagen_fija(a: dict) -> Image.Image | None:
    if a.get("still"):
        p = fichero(a["id"], a["still"])
        if p and p.exists():
            try:
                return Image.open(p).convert("RGB")
            except Exception:  # noqa: BLE001
                return None
    return None


def _clip_de_estado(a: dict, estado: str) -> Path | None:
    rel = clip(a, estado)
    if not rel and _generable(a):
        rel = f"animations/{_estado_generado(estado)}.{_ext_generada(a)}"
        p = fichero(a["id"], rel)
        if p and not p.exists():
            p = generar_clip(a["id"], rel)
        return p
    p = fichero(a["id"], rel) if rel else None
    return p if p and p.exists() else None


def _pintar_miniatura(a: dict, lado: int, estado: str, recorte: bool) -> Image.Image | None:
    if _es_dibujo(a):
        if estado:
            return R.fotograma_estado(a["aspecto"], estado, lado, transparente=recorte)
        return R.pintar(a["aspecto"], "idle", 0.0, lado, transparente=recorte)
    img = None
    if estado:
        p = _clip_de_estado(a, estado)
        if p:
            img = R.fotograma_de_clip(p, R.MOMENTO.get(estado, 0.35))
    if img is None:
        img = _imagen_fija(a)
    if img is None:
        return None
    if recorte:
        return R.reducir(R.recorte_imagen(img, max(lado, 256)), lado)
    return R.reducir(R.cuadrado(img, max(lado, min(512, max(img.size)))), lado)


def miniatura(aid: str, lado: int = 96, estado: str = "", recorte: bool = False, formato: str = "") -> Path | None:
    """Miniatura del avatar (o de uno de sus estados, o recortada sin fondo). Se hace una vez y se guarda en
    ``miniaturas/`` hasta que el avatar cambia."""
    if estado and estado not in ESTADOS:
        raise ValueError("Estado desconocido")
    lado = min(LADOS_MINI, key=lambda v: abs(v - int(lado or 96)))
    ext = formato if formato in ("png", "webp", "jpg") else ("png" if recorte else R.formato_miniatura())
    if ext == "webp" and R.formato_miniatura() != "webp":
        ext = "png"
    if recorte and ext == "jpg":
        ext = "png"
    a = cargar(aid)
    if not a:
        return None
    d = _carpeta_mini(a)
    destino = d / f"{estado or 'avatar'}{'-recorte' if recorte else ''}-{lado}.{ext}"
    if destino.exists():
        return destino
    img = _pintar_miniatura(a, lado, estado, recorte)
    if img is None:
        return None
    if not recorte:
        img = img.convert("RGB")
    return R.guardar_miniatura(img, destino)


def miniaturas(aid: str, lados: tuple[int, ...] = (96, 192)) -> dict:
    """Crea de una vez las miniaturas de un avatar: la del avatar en cada tamano, la recortada sin fondo y la de
    cada estado. Devuelve las URL."""
    a = _exigir(aid)
    for lado in lados:
        miniatura(aid, lado)
    miniatura(aid, 512, recorte=True, formato="png")
    for e in ESTADOS:
        miniatura(aid, 192, estado=e)
    return resumen(cargar(aid) or a)


def zip_miniaturas(ids: list[str], lado: int = 256, nombres: dict | None = None,
                   colores: dict | None = None) -> bytes:
    """ZIP con las miniaturas (PNG) de varios avatares: por avatar la miniatura, la recortada sin fondo y la de cada
    estado, mas una hoja con todas (``hoja.png``)."""
    buf = io.BytesIO()
    fichas = []
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for aid in ids:
            a = cargar(aid)
            if not a:
                continue
            nombre = (nombres or {}).get(aid) or a.get("name", aid)
            carpeta_zip = re.sub(r"[^a-z0-9]+", "-", _plano(nombre)).strip("-")[:40] or aid
            p = miniatura(aid, lado, formato="png")
            if not p:
                continue
            z.write(p, f"{carpeta_zip}/{carpeta_zip}-{lado}.png")
            r = miniatura(aid, 512, recorte=True, formato="png")
            if r:
                z.write(r, f"{carpeta_zip}/{carpeta_zip}-recorte.png")
            for e in GENERADOS:
                q = miniatura(aid, 192, estado=e, formato="png")
                if q:
                    z.write(q, f"{carpeta_zip}/estados/{e}.png")
            color = (colores or {}).get(aid) or (a.get("aspecto") or {}).get("fondo", "#00f0ff")
            fichas.append((Image.open(r if r else p), nombre, color))
        if fichas:
            z.writestr("hoja.png", R.png(R.hoja(fichas, 192, titulo="Agente IA · avatares")))
        z.writestr("LEEME.txt", "Miniaturas de los avatares de Agente IA.\n\n"
                   "<nombre>-<lado>.png  miniatura con su fondo\n<nombre>-recorte.png  el personaje sin fondo (PNG "
                   "transparente)\nestados/<estado>.png  un fotograma de cada estado\nhoja.png  todos juntos\n")
    return buf.getvalue()


# ------------------------------------------------------------------------------------------------ en segundo plano
_cola: dict[str, tuple[float, str]] = {}
_cola_cv = threading.Condition()
_hilo: threading.Thread | None = None


def _fondo_activo() -> bool:
    import os
    return os.environ.get("NEXUS_AVATARES_FONDO", "1") not in ("0", "no", "false")


def preparar(aid: str) -> None:
    """Deja hechos los clips que se generan solos y las miniaturas (asi abrir el chat o el editor no espera)."""
    a = cargar(aid)
    if not a:
        return
    if a.get("cara") and a.get("cara_v", 1) < CARA_V and a.get("still"):
        with _cerrojo(aid):   # cara del salon hecha con una version anterior: se recorta otra vez
            a = cargar(aid) or a
            img = _imagen_fija(a)
            if img is not None:
                _escribir_cara(a, R.cara_de_imagen(img, a.get("face")))
                a = guardar(a)
    if a.get("still") and not _es_dibujo(a) and a.get("rasgos_v", 0) < RASGOS_V and R.cara_valida(a.get("face")):
        with _cerrojo(aid):   # rasgos sacados con una version anterior: se vuelven a mirar en la foto
            a = cargar(aid) or a
            img = _imagen_fija(a)
            if img is not None:
                sq = R.cuadrado(img, 512)
                nuevo = R.aspecto_de_imagen(sq, a.get("face"))
                a["aspecto"] = {**(a.get("aspecto") or {}), **{k: nuevo[k] for k in RASGOS if k in nuevo}}
                a["rasgos_v"] = RASGOS_V
                a = guardar(a)
    hacer_figura(aid)   # primero lo que se ve en el salon
    if _generable(a):
        ext = _ext_generada(a)
        for e in GENERADOS:
            if not clip(a, e):
                generar_clip(aid, f"animations/{e}.{ext}")
    miniaturas(aid)


def preparar_en_fondo(aid: str, retraso: float = 1.5) -> None:
    """Pone el avatar en la cola del hilo de fondo (se agrupan los cambios seguidos: espera 1,5 s). Lo que se pone al
    arrancar lleva mas retraso, para que lo que se acaba de crear o retocar pase delante."""
    global _hilo
    if not _fondo_activo():
        return
    with _cola_cv:
        cuando = time.time() + retraso
        if aid in _cola:
            cuando = min(cuando, _cola[aid][0])
        _cola[aid] = (cuando, str(carpeta()))
        if _hilo is None or not _hilo.is_alive():
            _hilo = threading.Thread(target=_trabajar, name="avatares-fondo", daemon=True)
            _hilo.start()
        _cola_cv.notify()


def _trabajar() -> None:
    while True:
        with _cola_cv:
            while not _cola:
                if not _cola_cv.wait(timeout=60):
                    return
            aid, (cuando, base) = min(_cola.items(), key=lambda kv: kv[1][0])
            espera = cuando - time.time()
            if espera > 0:
                _cola_cv.wait(timeout=espera)
                continue
            _cola.pop(aid, None)
        if str(carpeta()) != base:   # cambio el directorio de datos
            continue
        try:
            t0 = time.time()
            preparar(aid)
            L.info("Avatar %s preparado en %.1f s", aid, time.time() - t0)
        except Exception as e:  # noqa: BLE001
            L.warning("No se pudo preparar el avatar %s: %s", aid, e)


# ------------------------------------------------------------------------------------------------ editar
def renombrar(aid: str, nombre: str) -> dict:
    a = _exigir(aid)
    a["name"] = (nombre or "").strip()[:60] or a.get("name", aid)
    return guardar(a)


def cambiar_aspecto(aid: str, aspecto: dict) -> dict:
    """Nuevo aspecto: rehace la imagen fija (si es un personaje dibujado) y los clips generados."""
    with _cerrojo(aid):
        a = _exigir(aid)
        a["aspecto"] = R.normalizar_aspecto(aspecto, a.get("aspecto") or R.aspecto_por_defecto(aid))
        if a.get("origen") == "agente":
            a.setdefault("auto", {})["editado"] = True
        if a.get("origen") in ("agente", "retrato") and not a.get("imagen_propia"):
            _escribir_fija(a, R.pintar(a["aspecto"], "idle", 0.0))
            _borrar_generados(a)
        return guardar(a)


def restablecer_agente(agente) -> dict:
    """Vuelve al avatar automatico del agente (quita lo editado)."""
    aid = id_de_agente(agente.id)
    a = cargar(aid)
    if a and a.get("origen") == "agente":
        a["auto"] = {}
        for k in ("imagen_propia", "face"):
            a.pop(k, None)
        _escribir_cara(a, None)
        (carpeta() / aid / "original.png").unlink(missing_ok=True)
        guardar(a)
    return asegurar_agente(agente)


def marcar_cara(aid: str, marcas: dict | None) -> dict:
    """Ojos y boca marcados a mano (para parpadear y mover los labios); rehace la cara del salon y los clips."""
    with _cerrojo(aid):
        a = _exigir(aid)
        if marcas is not None and not R.cara_valida(marcas):
            raise ValueError("Marca los dos ojos y la boca dentro de la imagen")
        a["face"] = ({**{k: float(marcas[k]) for k in ("lx", "ly", "rx", "ry", "mx", "my")}, "origen": "manual"}
                     if marcas else None)
        if a.get("still"):
            sq = Image.open(carpeta() / aid / a["still"]).convert("RGB")
            if a.get("origen") == "imagen" or a.get("cara"):
                _escribir_cara(a, R.cara_de_imagen(sq, a["face"]))
                color = (a.get("aspecto") or {}).get("fondo", "#00f0ff")
                viejo = a.get("aspecto") or {}
                nuevo = R.aspecto_de_imagen(sq, a["face"], color)
                a["aspecto"] = {**viejo, **{k: nuevo[k] for k in RASGOS if k in nuevo}}
                a["rasgos_v"] = RASGOS_V
        _borrar_generados(a)
        return guardar(a)


def cambiar_imagen(aid: str, datos: bytes) -> dict:
    """Nueva imagen fija: el avatar pasa a ser de imagen (sus clips generados se rehacen desde ella)."""
    with _cerrojo(aid):
        a = _exigir(aid)
        img = _abrir_imagen(datos)
        sq = R.cuadrado(img, 512)
        a["face"] = R.detectar_cara(sq)
        color = (a.get("aspecto") or {}).get("fondo", "#00f0ff")
        a["aspecto"] = {**(a.get("aspecto") or {}), **R.aspecto_de_imagen(sq, a["face"], color)}
        if a.get("origen") == "agente":
            a.setdefault("auto", {})["editado"] = True   # sigue siendo el avatar del agente, ahora con su imagen
        else:
            a["origen"] = "imagen"
        a["imagen_propia"] = True
        _escribir_fija(a, sq)
        _escribir_cara(a, R.cara_de_imagen(sq, a["face"]))
        _borrar_generados(a)
        a.setdefault("ext_clip", R.formato())
        return guardar(a)


def poner_clip(aid: str, estado: str, nombre: str, datos: bytes, oscuro: bool = False) -> dict:
    if estado not in ESTADOS:
        raise ValueError("Estado desconocido")
    ext = Path(nombre or "").suffix.lower()
    if ext not in EXT_CLIP:
        raise ValueError("El clip tiene que ser .mp4, .webm, .gif o .webp")
    if len(datos) > MAX_FICHERO:
        raise ValueError("El clip es demasiado grande (máximo 64 MB)")
    with _cerrojo(aid):
        a = _exigir(aid)
        rel = f"animations/{estado}{'-dark' if oscuro else ''}-propio{ext}"
        p = carpeta() / aid / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(datos)
        tabla = a.setdefault("dark" if oscuro else "states", {})
        viejo = tabla.get(estado)
        tabla[estado] = rel
        if viejo and viejo != rel:
            _quitar_si_no_se_usa(a, viejo)
        if not a.get("still"):
            f = R.primer_fotograma(datos, nombre)
            if f is not None:
                _escribir_fija(a, R.cuadrado(f, 512))
        return guardar(a)


def quitar_clip(aid: str, estado: str, oscuro: bool = False) -> dict:
    with _cerrojo(aid):
        a = _exigir(aid)
        tabla = a.get("dark" if oscuro else "states", {})
        rel = tabla.pop(estado, None)
        if rel:
            _quitar_si_no_se_usa(a, rel)
        return guardar(a)


def rehacer(aid: str) -> dict:
    """Borra los clips generados: se vuelven a hacer (sin IA) la proxima vez que se vean."""
    with _cerrojo(aid):
        a = _exigir(aid)
        if not _generable(a):
            raise ValueError("Este avatar es un paquete importado: sus clips son los del paquete")
        _borrar_generados(a)
        return guardar(a)


def borrar(aid: str) -> None:
    a = _exigir(aid)
    shutil.rmtree(carpeta() / a["id"], ignore_errors=True)


def _quitar_si_no_se_usa(a: dict, rel: str) -> None:
    usados = set(a.get("states", {}).values()) | set(a.get("dark", {}).values()) | {a.get("still")}
    if rel not in usados:
        p = fichero(a["id"], rel)
        if p:
            p.unlink(missing_ok=True)


def _exigir(aid: str) -> dict:
    a = cargar(aid)
    if not a:
        raise KeyError(aid)
    return a


# ------------------------------------------------------------------------------------------------ importar
def estados_por_nombre(nombre: str) -> tuple[list[str], bool]:
    """Estados que nombra un fichero de un paquete de la comunidad: idle.mp4, idle-and-connecting.mp4,
    working_and_waiting.mp4, making-something.mp4, milestone.mp4, idle-dark.mp4..."""
    base = _plano(Path(nombre).stem)
    oscuro = bool(re.search(r"(^|[-_ .])(dark|oscuro|noche|night)($|[-_ .])", base))
    base = re.sub(r"(^|[-_ .])(dark|oscuro|noche|night)($|[-_ .])", r"\1", base)
    palabras = re.split(r"[-_ .]+", base)
    texto = " ".join(palabras)
    out = []
    claves = [("waking", ["waking", "wake", "despertar", "despertando", "intro", "hello"]),
              ("idle", ["idle", "reposo", "loop", "rest"]),
              ("connecting", ["connecting", "connect", "conectando"]),
              ("working", ["working", "work", "thinking", "pensando", "think"]),
              ("waiting_for_subagents", ["waiting", "subagents", "esperando"]),
              ("making_something", ["making", "creating", "creando", "something"]),
              ("milestone_level_up", ["milestone", "level", "celebrate", "celebrando", "done", "hecho"])]
    for estado, palabras_clave in claves:
        if any(p in palabras for p in palabras_clave) and estado not in out:
            out.append(estado)
    if not out and texto in ("", "avatar", "clip", "animation"):
        out = ["idle"]
    return out, oscuro


def _grupos(nombres: list[str]) -> dict[str, list[str]]:
    """Un ZIP con varias carpetas de temas da un avatar por carpeta (la que contiene los clips)."""
    g: dict[str, list[str]] = {}
    for n in nombres:
        partes = [p for p in n.split("/") if p]
        if not partes or partes[-1].startswith(".") or "__MACOSX" in partes:
            continue
        carpeta_ = "/".join(partes[:-1])
        if partes[:-1] and partes[-2].lower() in ("animations", "animaciones", "clips", "videos"):
            carpeta_ = "/".join(partes[:-2])
        g.setdefault(carpeta_, []).append(n)
    if len(g) > 1 and "" in g and not any(Path(n).suffix.lower() in EXT_CLIP for n in g[""]):
        g.pop("")   # sueltos en la raiz sin clips (portadas, licencias...) cuando hay carpetas de temas
    return g


def importar_ficheros(ficheros: dict[str, bytes], nombre: str = "") -> list[dict]:
    """Importa un paquete Muse: ficheros sueltos (imagen y clips) o el contenido de un ZIP o carpeta."""
    if not ficheros:
        raise ValueError("No hay ficheros que importar")
    if len(ficheros) == 1:
        (n, datos), = ficheros.items()
        if n.lower().endswith(".zip"):
            return importar_zip(datos, nombre)
    creados = []
    for prefijo, nombres in _grupos(sorted(ficheros)).items():
        a = _importar_grupo({n: ficheros[n] for n in nombres}, prefijo, nombre)
        if a:
            creados.append(a)
    if not creados:
        raise ValueError("No he encontrado ninguna imagen ni clip de avatar")
    return creados


def importar_zip(datos: bytes, nombre: str = "") -> list[dict]:
    if len(datos) > MAX_ZIP:
        raise ValueError("El ZIP es demasiado grande (máximo 256 MB)")
    try:
        z = zipfile.ZipFile(io.BytesIO(datos))
    except zipfile.BadZipFile as e:
        raise ValueError("El fichero no es un ZIP válido") from e
    ficheros, total = {}, 0
    for info in z.infolist():
        if info.is_dir() or info.file_size > MAX_FICHERO:
            continue
        ext = Path(info.filename).suffix.lower()
        if ext not in EXT_CLIP + EXT_IMG + (".json",):
            continue
        total += info.file_size
        if total > MAX_ZIP:
            raise ValueError("El ZIP descomprimido es demasiado grande")
        ficheros[info.filename.replace("\\", "/")] = z.read(info)
    return importar_ficheros(ficheros, nombre) if ficheros else []


def importar_carpeta(ruta: str, nombre: str = "") -> list[dict]:
    p = Path(ruta).expanduser()
    if p.is_file():
        return importar_ficheros({p.name: p.read_bytes()}, nombre)
    if not p.is_dir():
        raise ValueError("No existe esa carpeta o fichero")
    ficheros = {}
    for f in p.rglob("*"):
        if f.is_file() and f.suffix.lower() in EXT_CLIP + EXT_IMG + (".json",) and f.stat().st_size <= MAX_FICHERO:
            ficheros[f.relative_to(p).as_posix()] = f.read_bytes()
    return importar_ficheros(ficheros, nombre or p.name)


def _importar_grupo(ficheros: dict[str, bytes], prefijo: str, nombre: str) -> dict | None:
    manifiesto = None
    for n, b in ficheros.items():
        if Path(n).name in ("avatar.json", "manifest.json"):
            try:
                m = json.loads(b.decode("utf-8"))
                if isinstance(m, dict) and (m.get("format") == FORMATO or "states" in m):
                    manifiesto = (n, m)
                    break
            except (ValueError, UnicodeDecodeError):
                continue
    titulo = nombre or (manifiesto[1].get("name") if manifiesto else "") or (prefijo.split("/")[-1] if prefijo else "")
    a = _base(titulo or "Avatar importado", "paquete")
    d = carpeta() / a["id"]
    (d / "animations").mkdir(parents=True, exist_ok=True)

    def copiar(n: str, destino: str) -> str:
        (d / destino).parent.mkdir(parents=True, exist_ok=True)
        (d / destino).write_bytes(ficheros[n])
        return destino

    def limpio(n: str) -> str:
        return re.sub(r"[^A-Za-z0-9._-]+", "-", Path(n).name)

    if manifiesto:
        raiz = str(Path(manifiesto[0]).parent).replace(".", "") if "/" in manifiesto[0] else ""
        m = manifiesto[1]
        def buscar(rel: str) -> str | None:
            for cand in (f"{raiz}/{rel}" if raiz else rel, rel):
                if cand in ficheros:
                    return cand
            return None
        for tabla in ("states", "dark"):
            for e, rel in (m.get(tabla) or {}).items():
                n = buscar(str(rel)) if e in ESTADOS else None
                if n and Path(n).suffix.lower() in EXT_CLIP:
                    a[tabla][e] = copiar(n, f"animations/{e}{'-dark' if tabla == 'dark' else ''}{Path(n).suffix.lower()}")
        if m.get("still") and buscar(str(m["still"])):
            n = buscar(str(m["still"]))
            a["still"] = copiar(n, "avatar" + Path(n).suffix.lower())
        if isinstance(m.get("aspecto"), dict):
            a["aspecto"] = R.normalizar_aspecto(m["aspecto"], R.aspecto_por_defecto(a["id"]))
        if R.cara_valida(m.get("face")):
            a["face"] = m["face"]
    else:
        fijas = []
        for n in sorted(ficheros):
            ext = Path(n).suffix.lower()
            animada = ext in (".mp4", ".webm", ".mov", ".m4v") or (ext in (".gif", ".webp") and _animada(ficheros[n]))
            if animada:
                estados, oscuro = estados_por_nombre(n)
                tabla = a["dark" if oscuro else "states"]
                pendientes = [e for e in estados if e not in tabla]
                if not pendientes and not estados and "idle" not in a["states"]:
                    pendientes = ["idle"]
                if pendientes:
                    rel = copiar(n, f"animations/{limpio(n)}")
                    for e in pendientes:
                        tabla[e] = rel
            elif ext in EXT_IMG:
                fijas.append(n)
        if fijas:
            n = next((f for f in fijas if Path(f).stem.lower() in ("avatar", "still", "profile", "perfil")), fijas[0])
            a["still"] = copiar(n, "avatar" + Path(n).suffix.lower())
    if not a["states"] and not a.get("still"):
        shutil.rmtree(d, ignore_errors=True)
        return None
    # imagen fija desde el primer clip si el paquete no trae una
    if not a.get("still"):
        rel = clip(a, "idle") or next(iter(a["states"].values()))
        f = R.primer_fotograma((d / rel).read_bytes(), rel)
        if f is not None:
            _escribir_fija(a, R.cuadrado(f, 512))
    # estetica para el salon: de la imagen fija (salvo que el manifiesto ya la traiga)
    try:
        sq = R.cuadrado(Image.open(d / a["still"]), 512) if a.get("still") else None
    except Exception:  # noqa: BLE001
        sq = None
    if sq is not None:
        if not a.get("face"):
            a["face"] = R.detectar_cara(sq)
        if not a.get("aspecto"):
            a["aspecto"] = R.aspecto_de_imagen(sq, a.get("face"))
        _escribir_cara(a, R.cara_de_imagen(sq, a.get("face")))
    if not a["states"] and a.get("still"):   # solo una imagen: se anima como un avatar de imagen
        a["origen"] = "imagen"
        a["ext_clip"] = R.formato()
    return guardar(a)


def _animada(datos: bytes) -> bool:
    try:
        return getattr(Image.open(io.BytesIO(datos)), "n_frames", 1) > 1
    except Exception:  # noqa: BLE001
        return False


# ------------------------------------------------------------------------------------------------ exportar
def exportar(aid: str) -> tuple[str, bytes]:
    """ZIP en formato Muse con manifest.json, README.txt y SHA256SUMS. Los clips generados que falten se hacen ahora
    para que el paquete este completo."""
    a = _exigir(aid)
    if _generable(a):
        for e in GENERADOS:
            if not clip(a, e):
                generar_clip(aid, f"animations/{e}.{_ext_generada(a)}")
    a = _exigir(aid)
    d = carpeta() / aid
    estados = {}
    for e in ESTADOS:
        rel = a["states"].get(e)
        if not rel and _generable(a):
            cand = [d / "animations" / f"{_estado_generado(e)}.{x}" for x in ("mp4", "gif")]
            hecho = next((c for c in cand if c.exists()), None)
            if hecho and _estado_generado(e) == e:
                rel = f"animations/{hecho.name}"
        if rel:
            estados[e] = rel
    faltan = [e for e in ("idle", "working") if not clip({"states": estados}, e)]
    man = {"format": FORMATO, "version": 1, "name": a.get("name", aid), "still": a.get("still", ""),
           "states": estados, "dark": a.get("dark", {}), "aspecto": a.get("aspecto") or {},
           "face": a.get("face"), "source": "Agente IA", "incomplete": bool(faltan)}
    if faltan:
        man["missing"] = faltan
    rels = sorted({v for v in list(estados.values()) + list(a.get("dark", {}).values()) if v}
                  | ({a["still"]} if a.get("still") else set()) | ({"cara.png"} if a.get("cara") else set()))
    buf = io.BytesIO()
    sumas = []
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for rel in rels:
            p = d / rel
            if p.exists():
                b = p.read_bytes()
                z.writestr(rel, b)
                sumas.append(f"{hashlib.sha256(b).hexdigest()}  {rel}")
        texto_man = json.dumps(man, ensure_ascii=False, indent=1)
        z.writestr("avatar.json", texto_man)
        z.writestr("manifest.json", texto_man)
        z.writestr("README.txt", _leeme(man, faltan))
        z.writestr("SHA256SUMS", "\n".join(sumas) + "\n")
    nombre = re.sub(r"[^A-Za-z0-9._-]+", "-", _plano(a.get("name", aid))).strip("-") or aid
    return f"{nombre}-avatar-muse.zip", buf.getvalue()


def _leeme(man: dict, faltan: list[str]) -> str:
    lineas = [f"Avatar «{man['name']}» en formato Muse (muse-avatar v1), exportado desde Agente IA.", "",
              "avatar.json / manifest.json  manifiesto con la imagen fija y un clip por estado",
              f"{man.get('still') or '(sin imagen fija)'}  imagen fija", ""]
    for e, rel in man["states"].items():
        lineas.append(f"{rel}  {e} ({ETIQUETAS.get(e, e)})")
    for e, rel in (man.get("dark") or {}).items():
        lineas.append(f"{rel}  {e}, modo oscuro")
    lineas += ["", "Los estados que faltan usan otro como respaldo (connecting -> idle, waiting_for_subagents -> working).",
               "aspecto: paleta y rasgos del personaje que usan el salon y los despachos de Agente IA."]
    if faltan:
        lineas += ["", "INCOMPLETO: faltan " + ", ".join(faltan)]
    return "\n".join(lineas) + "\n"


# ------------------------------------------------------------------------------------------------ chat
def predeterminar(config) -> None:
    """Una vez: el chat pasa a mostrar el avatar animado del agente que contesta (en la 4.7.0 seguia la geisha y no
    se veian los avatares). Si se habia elegido otro a proposito (grafo o modelo propio) se respeta.

    Ademas, en cada arranque, pone en la cola de fondo los avatares que existan: los que ya tienen sus clips y
    miniaturas no cuestan nada; los de versiones anteriores quedan listos sin esperar a que se abran."""
    try:
        for i, a in enumerate(lista()):
            preparar_en_fondo(a["id"], retraso=20 + i)
    except OSError:
        pass
    if config is None or config.get("avatares_animados.chat_puesto", False):
        return
    if (config.get("user.avatar_style", "geisha") or "geisha") == "geisha":
        config.set("user.avatar_style", "muse", save=False)
    config.set("avatares_animados.chat_puesto", True)


# ------------------------------------------------------------------------------------------------ IA (opcional)
def imagen_con_ia(servicios, peticion: str) -> bytes:
    """Dibuja con IA la imagen de referencia de un avatar: FreeLLMAPI (/v1/images/generations) y, si no responde,
    el motor de imagen local (stable-diffusion.cpp) si hay modelo. Sin IA disponible lanza RuntimeError."""
    import base64   # noqa: PLC0415

    import httpx   # noqa: PLC0415
    prompt = (f"Retrato de medio cuerpo, de frente, centrado, fondo liso, para un avatar animado: {peticion}").strip()
    fallos = []
    fl = getattr(servicios, "freellmapi", None)
    if fl is not None:
        try:
            cab = {"Authorization": f"Bearer {fl.clave()}"} if fl.clave() else {}
            r = httpx.post(fl.url() + "/images/generations", headers=cab, timeout=180,
                           json={"model": "auto", "prompt": prompt, "n": 1, "size": "1024x1024",
                                 "response_format": "b64_json"})
            r.raise_for_status()
            d = (r.json().get("data") or [{}])[0]
            if d.get("b64_json"):
                return base64.b64decode(d["b64_json"])
            if d.get("url"):
                return httpx.get(d["url"], timeout=120).content
            fallos.append("FreeLLMAPI no devolvió imagen")
        except Exception as e:  # noqa: BLE001
            fallos.append(f"FreeLLMAPI: {e}")
    img = getattr(servicios, "images", None)
    if img is not None:
        try:
            if img.status().get("engine") == "sd.cpp":
                r = img.generate(prompt, size=512, idea=peticion)
                if r.get("engine") == "sd.cpp" and r.get("path"):
                    return Path(r["path"]).read_bytes()
            fallos.append("no hay modelo de imagen local")
        except Exception as e:  # noqa: BLE001
            fallos.append(f"imagen local: {e}")
    raise RuntimeError("No hay IA de imagen disponible (" + "; ".join(fallos) + ")")
