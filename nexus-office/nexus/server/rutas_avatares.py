"""Rutas de los avatares animados con formato Muse (nexus/avatares_muse.py): lista con el avatar de cada agente,
ficheros (los clips que faltan se generan al pedirlos), miniaturas (de cada avatar, de cada estado, recortadas sin
fondo, en ZIP o en una hoja), crear, importar, exportar, editar y asignar.

Son ajustes de aspecto: cualquier usuario de la oficina los puede cambiar (en la 4.7.0 pedian modo administrador y
no se veia como asignar un avatar a cada agente). Solo importar desde una carpeta del equipo lo pide."""
from __future__ import annotations

import asyncio
import mimetypes
from dataclasses import asdict

from fastapi import Body, Depends, File, Form, HTTPException, UploadFile
from fastapi.responses import FileResponse, Response

from .. import avatares_muse as M

TIPOS = {".mp4": "video/mp4", ".webm": "video/webm", ".gif": "image/gif", ".webp": "image/webp", ".png": "image/png",
         ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".mov": "video/quicktime", ".m4v": "video/mp4"}


def _no_existe(e: KeyError) -> HTTPException:
    return HTTPException(404, f"No existe el avatar {e.args[0] if e.args else ''}".strip())


def registrar(app, S, require_admin) -> None:
    admin = [Depends(require_admin)]

    def formato() -> str:
        return str(S().config.get("avatares_animados.formato", "auto") or "auto")

    def estado() -> dict:
        s = S()
        agentes = s.agents.list()
        asignados = {}
        for ag in agentes:
            a = M.avatar_de_agente(ag)
            asignados[ag.id] = a["id"] if a else ""
        avs = M.lista()
        return {
            "avatares": [M.resumen(a) for a in avs],
            "agentes": [{"id": ag.id, "nombre": ag.name, "color": ag.color, "icono": ag.icon, "avatar": asignados[ag.id],
                         "elegido": ag.avatar or ""} for ag in agentes],
            "ia": s.config.get("avatares_animados.ia", "") or "", "yo": s.config.get("avatares_animados.yo", "") or "",
            "estados": M.ESTADOS, "etiquetas": M.ETIQUETAS, "respaldo": M.RESPALDO, "formato": formato(),
            "conjuntos": M.R.CONJUNTOS, "pieles": M.R.PIELES, "pelos": M.R.PELOS,
            "ffmpeg": bool(M.R.ffmpeg()), "miniaturas": True,
        }

    async def hilo(fn, *a):
        try:
            return await asyncio.to_thread(fn, *a)
        except KeyError as e:
            raise _no_existe(e) from e
        except ValueError as e:
            raise HTTPException(400, str(e)) from e

    @app.get("/api/avatares-animados")
    async def av_lista():
        return await asyncio.to_thread(estado)

    @app.get("/api/avatares-animados/{aid}/f/{rel:path}")
    async def av_fichero(aid: str, rel: str):
        p = M.fichero(aid, rel)
        if p is None:
            raise HTTPException(404, "Fichero no válido")
        if not p.exists() and rel == "miniaturas/figura.png":   # la figura del salon, si aun no estaba
            await hilo(M.hacer_figura, aid)
        if not p.exists():
            hecho = await asyncio.to_thread(M.generar_clip, aid, rel)
            if hecho is None or not hecho.exists():
                raise HTTPException(404, "No existe")
            p = hecho
        tipo = TIPOS.get(p.suffix.lower()) or mimetypes.guess_type(p.name)[0] or "application/octet-stream"
        return FileResponse(p, media_type=tipo, headers={"Cache-Control": "public, max-age=86400"})

    @app.post("/api/avatares-animados/crear")
    async def av_crear(nombre: str = Form(""), peticion: str = Form(""), color: str = Form("#00f0ff"),
                       aspecto: str = Form(""), agente: str = Form(""), imagen: UploadFile | None = File(None)):
        """Desde una imagen (se anima en local), desde una peticion (la imagen la dibuja la IA, si la hay) o, sin
        nada, un personaje dibujado con el aspecto dado (o al azar)."""
        import json
        datos = await imagen.read() if imagen is not None else b""
        if not datos and peticion.strip():
            try:
                datos = await asyncio.to_thread(M.imagen_con_ia, S(), peticion.strip())
            except RuntimeError as e:
                raise HTTPException(503, str(e)) from e
        if datos:
            a = await hilo(M.crear_desde_imagen, nombre or (peticion[:40] if peticion else "Mi avatar"), datos, color,
                           formato())
        else:
            try:
                asp = json.loads(aspecto) if aspecto else {}
            except ValueError:
                asp = {}
            if not asp:
                import secrets
                asp = M.R.aspecto_por_defecto(secrets.token_hex(4), color)
            asp.setdefault("fondo", color)
            a = await hilo(M.crear_retrato, nombre or "Personaje", asp, None, "retrato", formato())
        if agente:
            await asyncio.to_thread(_asignar, a["id"], f"agente:{agente}")
        return {"avatar": M.resumen(a), **(await asyncio.to_thread(estado))}

    @app.post("/api/avatares-animados/importar")
    async def av_importar(ficheros: list[UploadFile] = File(...), nombre: str = Form("")):
        datos = {}
        for f in ficheros:
            datos[(f.filename or "fichero").replace("\\", "/")] = await f.read()
        creados = await hilo(M.importar_ficheros, datos, nombre)
        return {"importados": [M.resumen(a) for a in creados], **(await asyncio.to_thread(estado))}

    @app.post("/api/avatares-animados/importar-carpeta", dependencies=admin)
    async def av_importar_carpeta(ruta: str = Body(..., embed=True)):
        creados = await hilo(M.importar_carpeta, ruta)
        return {"importados": [M.resumen(a) for a in creados], **(await asyncio.to_thread(estado))}

    @app.post("/api/avatares-animados/asignar")
    async def av_asignar(avatar: str = Body(""), quien: str = Body(...)):
        await hilo(_asignar, avatar, quien)
        return await asyncio.to_thread(estado)

    def _seleccion(ids: str, agentes: bool) -> tuple[list[str], dict, dict]:
        """Avatares de una lista de ids o, con ``agentes``, el de cada agente con su nombre y su color."""
        if agentes or not ids:
            orden, nombres, colores = [], {}, {}
            for ag in S().agents.list():
                a = M.avatar_de_agente(ag)
                if a and a["id"] not in nombres:
                    orden.append(a["id"])
                    nombres[a["id"]], colores[a["id"]] = ag.name, ag.color
            if not agentes:   # sin ids ni agentes: todos los avatares
                orden += [a["id"] for a in M.lista() if a["id"] not in nombres]
            return orden, nombres, colores
        return [i for i in ids.split(",") if M.id_valido(i)], {}, {}

    @app.get("/api/avatares-animados/miniaturas.zip")
    async def av_miniaturas_zip(ids: str = "", agentes: bool = False, lado: int = 256):
        """ZIP con las miniaturas (PNG) de los avatares elegidos, de los agentes o de todos, y una hoja con todas."""
        orden, nombres, colores = await asyncio.to_thread(_seleccion, ids, agentes)
        if not orden:
            raise HTTPException(404, "No hay avatares")
        datos = await hilo(M.zip_miniaturas, orden, max(48, min(512, lado)), nombres, colores)
        nombre = "miniaturas-agentes.zip" if agentes else "miniaturas-avatares.zip"
        return Response(datos, media_type="application/zip",
                        headers={"Content-Disposition": f'attachment; filename="{nombre}"'})

    @app.get("/api/avatares-animados/hoja.png")
    async def av_hoja(ids: str = "", agentes: bool = True, lado: int = 192, recorte: bool = True):
        """Hoja con la miniatura de cada agente (o de los avatares elegidos) y su nombre."""
        def hacer():
            orden, nombres, colores = _seleccion(ids, agentes)
            fichas = []
            for aid in orden:
                p = M.miniatura(aid, 512 if recorte else 256, recorte=recorte, formato="png")
                a = M.cargar(aid) or {}
                if p:
                    fichas.append((M.Image.open(p), nombres.get(aid) or a.get("name", aid),
                                   colores.get(aid) or (a.get("aspecto") or {}).get("fondo", "#00f0ff")))
            if not fichas:
                raise KeyError("ninguno")
            return M.R.png(M.R.hoja(fichas, max(64, min(384, lado)), titulo="Agente IA · avatares"))
        datos = await hilo(hacer)
        return Response(datos, media_type="image/png", headers={"Content-Disposition": 'inline; filename="hoja.png"'})

    @app.get("/api/avatares-animados/{aid}/miniatura")
    async def av_miniatura(aid: str, lado: int = 96, estado: str = "", recorte: bool = False, formato: str = "",
                           descargar: bool = False):
        p = await hilo(M.miniatura, aid, lado, estado, recorte, formato)
        if p is None or not p.exists():
            raise HTTPException(404, "No hay imagen para la miniatura")
        cab = {"Cache-Control": "public, max-age=86400"}
        if descargar:
            cab["Content-Disposition"] = f'attachment; filename="{aid}-{p.name}"'
        return FileResponse(p, media_type=TIPOS.get(p.suffix, "image/png"), headers=cab)

    @app.post("/api/avatares-animados/{aid}/miniaturas")
    async def av_hacer_miniaturas(aid: str):
        return {"avatar": await hilo(M.miniaturas, aid)}

    @app.get("/api/avatares-animados/{aid}/exportar")
    async def av_exportar(aid: str):
        nombre, datos = await hilo(M.exportar, aid)
        return Response(datos, media_type="application/zip",
                        headers={"Content-Disposition": f'attachment; filename="{nombre}"'})

    @app.post("/api/avatares-animados/{aid}")
    async def av_editar(aid: str, body: dict = Body(...)):
        if "nombre" in body:
            await hilo(M.renombrar, aid, str(body["nombre"]))
        if isinstance(body.get("aspecto"), dict):
            await hilo(M.cambiar_aspecto, aid, body["aspecto"])
        if "marcas" in body:
            await hilo(M.marcar_cara, aid, body["marcas"] or None)
        if body.get("rehacer"):
            await hilo(M.rehacer, aid)
        return await asyncio.to_thread(estado)

    @app.post("/api/avatares-animados/{aid}/imagen")
    async def av_imagen(aid: str, imagen: UploadFile = File(...)):
        await hilo(M.cambiar_imagen, aid, await imagen.read())
        return await asyncio.to_thread(estado)

    @app.post("/api/avatares-animados/{aid}/clip/{est}")
    async def av_clip(aid: str, est: str, clip: UploadFile = File(...), oscuro: bool = Form(False)):
        await hilo(M.poner_clip, aid, est, clip.filename or "clip.mp4", await clip.read(), oscuro)
        return await asyncio.to_thread(estado)

    @app.delete("/api/avatares-animados/{aid}/clip/{est}")
    async def av_quitar_clip(aid: str, est: str, oscuro: bool = False):
        await hilo(M.quitar_clip, aid, est, oscuro)
        return await asyncio.to_thread(estado)

    @app.delete("/api/avatares-animados/{aid}")
    async def av_borrar(aid: str):
        s = S()
        for ag in s.agents.list():
            if ag.avatar == aid:
                s.agents.save({**asdict(ag), "avatar": ""})
        for k in ("ia", "yo"):
            if s.config.get(f"avatares_animados.{k}", "") == aid:
                s.config.set(f"avatares_animados.{k}", "")
        a = M.cargar(aid)
        if a and a.get("origen") == "agente":
            ag = s.agents.get((a.get("auto") or {}).get("agente", ""))
            if ag:   # el automatico de un agente no se borra: vuelve a su aspecto de siempre
                await asyncio.to_thread(M.restablecer_agente, ag)
                return await asyncio.to_thread(estado)
        await hilo(M.borrar, aid)
        return await asyncio.to_thread(estado)

    def _asignar(aid: str, quien: str) -> None:
        s = S()
        if aid and not M.cargar(aid):
            raise KeyError(aid)
        if quien in ("ia", "yo"):
            s.config.set(f"avatares_animados.{quien}", aid)
            return
        if quien.startswith("agente:"):
            ag = s.agents.get(quien.split(":", 1)[1])
            if not ag:
                raise ValueError("No existe ese agente")
            # su automatico equivale a no elegir ninguno
            s.agents.save({**asdict(ag), "avatar": "" if aid == M.id_de_agente(ag.id) else aid})
            return
        raise ValueError("Asigna a «ia», «yo» o «agente:<id>»")

    @app.get("/api/avatares-animados-escena")
    async def av_escena():
        """Aspecto de cada agente (y el tuyo) para el salon y los despachos."""
        def leer():
            s = S()
            out = {"agentes": {}}
            for ag in s.agents.list():
                out["agentes"][ag.id] = M.aspecto_escena(M.avatar_de_agente(ag))
            yo = s.config.get("avatares_animados.yo", "") or ""
            out["yo"] = M.aspecto_escena(M.cargar(yo)) if yo else None
            return out
        return await asyncio.to_thread(leer)
