"""Lectura rapida de YAML.

PyYAML en Python puro tarda ~7 ms por fichero de agente; con libyaml (CSafeLoader, incluido en las ruedas de PyPI)
es unas 10 veces mas rapido. ``cargar_fichero`` ademas recuerda lo ya leido mientras el fichero no cambie
(fecha y tamaño), asi que los catalogos de la oficina (76 agentes y 59 perfiles) se leen una vez y no en cada
peticion. Lo devuelto por la cache se comparte: quien lo vaya a modificar debe copiarlo antes.
"""
from __future__ import annotations

import threading
from pathlib import Path
from typing import Any

import yaml

try:
    _Loader = yaml.CSafeLoader          # libyaml
    CON_LIBYAML = True
except AttributeError:                  # pragma: no cover - PyYAML compilado sin libyaml (algunos Android)
    _Loader = yaml.SafeLoader
    CON_LIBYAML = False

_cache: dict[str, tuple[tuple[int, int], Any]] = {}
_lock = threading.Lock()
_MAX = 2048


def cargar(texto: str) -> Any:
    """Igual que ``yaml.safe_load`` pero con libyaml si esta disponible."""
    return yaml.load(texto, Loader=_Loader)  # noqa: S506 - es el cargador seguro (CSafeLoader / SafeLoader)


def cargar_todos(texto: str) -> list[Any]:
    return list(yaml.load_all(texto, Loader=_Loader))  # noqa: S506


def cargar_fichero(path: Path | str, cache: bool = True) -> Any:
    """Lee y analiza un YAML. Con ``cache`` reutiliza el resultado mientras no cambien su fecha ni su tamaño."""
    p = Path(path)
    if not cache:
        return cargar(p.read_text(encoding="utf-8"))
    st = p.stat()
    firma = (st.st_mtime_ns, st.st_size)
    clave = str(p)
    hit = _cache.get(clave)
    if hit and hit[0] == firma:
        return hit[1]
    data = cargar(p.read_text(encoding="utf-8"))
    with _lock:
        if len(_cache) >= _MAX:
            _cache.clear()
        _cache[clave] = (firma, data)
    return data


def olvidar() -> None:
    """Vacia la cache (pruebas)."""
    with _lock:
        _cache.clear()
