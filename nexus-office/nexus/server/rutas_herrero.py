"""Rutas de la oficina Herrero (estructuras metalicas): calcular un encargo, ver y borrar proyectos y consultar
perfiles y soldaduras. Los ficheros (PDF, SVG, CSV, imagenes) se sirven desde /outputs/herrero/<id>/.

/api/herrero/efesto/... pasa las peticiones al motor de Efesto (nexus/efesto.py), que escucha solo en 127.0.0.1 con
una clave propia: entender el encargo, calcular, catalogo de perfiles, proyectos y ficheros (PDF, planos CAD, DXF,
SketchUp, render, CSV, memoria y apartados)."""
from __future__ import annotations

import asyncio

from fastapi import Body, Depends, HTTPException, Request
from fastapi.responses import Response

from ..tools.base import ToolContext

_HERRAMIENTAS = {"herrero_perfil", "herrero_soldadura"}


def registrar(app, S, require_admin) -> None:
    admin = [Depends(require_admin)]
    registrar_efesto(app, S, require_admin)

    @app.get("/api/herrero")
    def herrero_estado():
        from ..office import herrero
        from ..office import herrero_calculo as C
        from ..office import herrero_modelo as M
        try:
            motor = S().images.status()
        except Exception:  # noqa: BLE001
            motor = {"engine": "escena"}
        return {"aviso": herrero.AVISO,
                "tipos": {k: v[1] for k, v in M.TIPOS.items()},
                "aceros": list(C.ACEROS), "acabados": {k: v[0] for k, v in M.ACABADOS.items()},
                "cubiertas": {k: v[0] for k, v in C.CUBIERTAS.items()}, "usos": {k: v[0] for k, v in C.USOS.items()},
                "forjados": {k: v[0] for k, v in C.FORJADOS.items()}, "zonas_viento": C.ZONAS_VIENTO,
                "series": {s: [p.nombre for p in lista] for s, lista in C.SERIES.items()},
                "imagen_ia": motor.get("engine") == "sd.cpp", "proyectos": herrero.proyectos()}

    @app.post("/api/herrero/proyecto")
    async def herrero_proyecto(encargo: str = Body("", embed=True), parametros: dict = Body(default={}, embed=True),
                               imagen_ia: bool = Body(True, embed=True)):
        from ..office import herrero
        if not encargo.strip() and not parametros.get("tipo"):
            raise HTTPException(400, "Describe la estructura o elige el tipo")
        try:
            return await asyncio.to_thread(herrero.proyecto, encargo, parametros, S(), imagen_ia)
        except ValueError as e:
            raise HTTPException(400, str(e)) from e

    @app.get("/api/herrero/proyectos")
    def herrero_proyectos(limite: int = 30):
        from ..office import herrero
        return {"proyectos": herrero.proyectos(min(max(1, limite), 200))}

    @app.get("/api/herrero/proyecto/{pid}")
    def herrero_ver(pid: str):
        from ..office import herrero
        try:
            return herrero.cargar(pid)
        except KeyError as e:
            raise HTTPException(404, "proyecto no encontrado") from e

    @app.delete("/api/herrero/proyecto/{pid}", dependencies=admin)
    def herrero_borrar(pid: str):
        from ..office import herrero
        try:
            return {"borrado": herrero.borrar(pid)}
        except KeyError as e:
            raise HTTPException(404, "proyecto no encontrado") from e

    @app.post("/api/herrero/herramienta/{nombre}")
    async def herrero_herramienta(nombre: str, args: dict = Body(default={})):
        if nombre not in _HERRAMIENTAS:
            raise HTTPException(404, "herramienta no disponible aquí")
        s = S()
        ctx = ToolContext(services=s, agent="interfaz", session_id="herrero")
        r = await asyncio.to_thread(s.supervisor.execute, nombre, args, ctx)
        if isinstance(r, dict) and r.get("error") and len(r) == 1:
            raise HTTPException(400, str(r["error"]))
        return r


def _url_fichero(r: dict) -> dict:
    """Las URL de los ficheros de Efesto (/api/ficheros/...) pasan por esta API."""
    for f in r.get("ficheros", []) or []:
        if str(f.get("url", "")).startswith("/api/ficheros/"):
            f["url"] = "/api/herrero/efesto" + f["url"][len("/api"):]
    return r


def registrar_efesto(app, S, require_admin) -> None:
    from ..efesto import EfestoError
    admin = [Depends(require_admin)]

    async def llamar(fn, *a, **k):
        try:
            return await asyncio.to_thread(fn, *a, **k)
        except EfestoError as e:
            raise HTTPException(e.estado if 400 <= e.estado < 600 else 502, str(e)) from e

    @app.get("/api/herrero/efesto")
    async def efesto_estado():
        return await asyncio.to_thread(S().efesto.estado)

    @app.post("/api/herrero/efesto/entender")
    async def efesto_entender(texto: str = Body("", embed=True), ia: bool = Body(False, embed=True)):
        if not texto.strip():
            raise HTTPException(400, "Describe la estructura")
        return await llamar(S().efesto.pedir, "POST", "entender", {"texto": texto, "ia": ia})

    @app.post("/api/herrero/efesto/calcular")
    async def efesto_calcular(cuerpo: dict = Body(default={})):
        c = {k: cuerpo[k] for k in ("id", "texto", "tipologia", "cambios", "ia") if k in cuerpo}
        if not c.get("id") and not str(c.get("texto", "")).strip():
            raise HTTPException(400, "Describe la estructura")
        return _url_fichero(await llamar(S().efesto.pedir, "POST", "calcular", c))

    @app.get("/api/herrero/efesto/catalogo")
    async def efesto_catalogo(q: str = ""):
        from urllib.parse import quote
        return await llamar(S().efesto.pedir, "GET", "catalogo?q=" + quote(q), timeout=30)

    @app.get("/api/herrero/efesto/proyectos")
    async def efesto_proyectos():
        return await llamar(S().efesto.pedir, "GET", "proyectos", timeout=30)

    @app.post("/api/herrero/efesto/proyectos")
    async def efesto_guardar(id: str = Body(..., embed=True), nombre: str = Body("", embed=True),
                             cliente: str = Body("", embed=True), obra: str = Body("", embed=True)):
        return await llamar(S().efesto.pedir, "POST", "proyectos",
                            {"id": id, "nombre": nombre, "cliente": cliente, "obra": obra}, timeout=60)

    @app.get("/api/herrero/efesto/proyectos/{pid}")
    async def efesto_abrir(pid: str):
        from urllib.parse import quote
        return _url_fichero(await llamar(S().efesto.pedir, "GET", "proyectos/" + quote(pid, safe=""), timeout=60))

    @app.delete("/api/herrero/efesto/proyectos/{pid}", dependencies=admin)
    async def efesto_borrar(pid: str):
        from urllib.parse import quote
        return await llamar(S().efesto.pedir, "DELETE", "proyectos/" + quote(pid, safe=""), timeout=30)

    @app.get("/api/herrero/efesto/ficheros/{sid}/{nombre}")
    async def efesto_fichero(sid: str, nombre: str):
        from urllib.parse import quote
        datos, tipo, disp = await llamar(S().efesto.pedir, "GET",
                                         f"ficheros/{quote(sid, safe='')}/{quote(nombre, safe='')}", crudo=True)
        cab = {"Content-Disposition": disp} if disp else {}
        return Response(content=datos, media_type=tipo, headers=cab)

    @app.post("/api/herrero/efesto/abrir-app")
    async def efesto_app(request: Request):
        # abre la app completa de Efesto en el escritorio de este equipo: solo desde el propio equipo
        host = request.client.host if request.client else ""
        if host not in ("127.0.0.1", "::1", "localhost", "testclient"):
            raise HTTPException(403, "La app completa de Efesto solo se abre desde el propio equipo")
        return await llamar(S().efesto.abrir_app)
