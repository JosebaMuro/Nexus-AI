"""Clientes HTTP compartidos (conexiones persistentes).

``httpx.get``/``httpx.post`` crean un cliente nuevo en cada llamada: contexto TLS, proxy y conexion TCP desde cero
(~15 ms en un PC, bastante mas en un movil). Los motores locales (llama-server, servidor de embeddings, procesos
auxiliares de Android, FreeLLMAPI, Ollama, LM Studio) se consultan muchas veces por respuesta, asi que se reutiliza
un cliente con la conexion abierta (keep-alive): ~1 ms por peticion.

- Destinos locales (127.0.0.1, localhost, ::1): cliente sin proxy del entorno (un HTTP_PROXY del sistema no debe
  desviar el trafico de la propia maquina).
- Resto: cliente que respeta el proxy y los certificados del sistema, como ``httpx`` por defecto.

Uso: ``cliente(url).get(url, timeout=...)``, ``cliente(url).stream("POST", url, json=...)``.
"""
from __future__ import annotations

import threading
from urllib.parse import urlsplit

import httpx

_LOCALES = {"127.0.0.1", "localhost", "::1", "0.0.0.0"}
_clientes: dict[bool, httpx.Client] = {}
_lock = threading.Lock()


def es_local(url: str) -> bool:
    try:
        return (urlsplit(url).hostname or "") in _LOCALES
    except ValueError:
        return False


def cliente(url: str = "") -> httpx.Client:
    """Cliente compartido para ``url`` (local o externo)."""
    local = es_local(url)
    c = _clientes.get(local)
    if c is None or c.is_closed:
        with _lock:
            c = _clientes.get(local)
            if c is None or c.is_closed:
                c = httpx.Client(trust_env=not local, timeout=30.0, follow_redirects=False,
                                 limits=httpx.Limits(max_connections=64, max_keepalive_connections=16,
                                                     keepalive_expiry=30.0))
                _clientes[local] = c
    return c


def cerrar() -> None:
    """Cierra los clientes (al apagar el servicio)."""
    with _lock:
        for c in _clientes.values():
            try:
                c.close()
            except Exception:  # noqa: BLE001
                pass
        _clientes.clear()
