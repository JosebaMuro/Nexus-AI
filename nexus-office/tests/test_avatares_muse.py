"""Avatares animados con formato Muse (sistema de avatares de «9000 tokens»), uno por agente."""
import io
import json
import zipfile

import pytest
from PIL import Image, ImageDraw

from nexus import avatares_muse as M
from nexus import avatares_render as R


def _retrato_png(fondo=(40, 90, 200)) -> bytes:
    """Una foto de mentira: fondo liso, cabeza de piel, pelo oscuro y jersey rojo."""
    im = Image.new("RGB", (300, 400), fondo)
    d = ImageDraw.Draw(im)
    d.rectangle([40, 300, 260, 400], fill=(200, 30, 40))       # ropa
    d.ellipse([95, 90, 205, 230], fill=(235, 190, 150))         # cara
    d.chord([90, 70, 210, 190], 180, 360, fill=(30, 20, 15))     # pelo
    return _png(im)


def _png(im) -> bytes:
    b = io.BytesIO()
    im.save(b, format="PNG")
    return b.getvalue()


def _gif(n=3, color=(10, 200, 10)) -> bytes:
    fr = [Image.new("RGB", (64, 64), tuple(min(255, c + i * 30) for c in color)) for i in range(n)]
    b = io.BytesIO()
    fr[0].save(b, format="GIF", save_all=True, append_images=fr[1:], duration=100, loop=0)
    return b.getvalue()


def test_aspecto_estable_y_como_el_salon():
    a = R.aspecto_por_defecto("programador", "#22c55e")
    assert a == R.aspecto_por_defecto("programador", "#22c55e")
    assert a["piel"] in R.PIELES and a["pelo"] in R.PELOS and a["peinado"] in range(6)
    assert R.aspecto_por_defecto("programador", "#22c55e", "mujer")["sexo"] == "mujer"
    n = R.normalizar_aspecto({"piel": "zzz", "pelo": "#abc", "peinado": 9, "gafas": 1}, a)
    assert n["piel"] == a["piel"] and n["pelo"] == "#aabbcc" and n["peinado"] == 5 and n["gafas"] is True


def test_retrato_y_estados_se_mueven():
    a = R.aspecto_por_defecto("artista", "#e0569b")
    f = R.clip_retrato(a, "working", lado=96, fps=4, dur=2)
    assert len(f) == 8 and f[0].size == (96, 96)
    assert any(f[0].tobytes() != x.tobytes() for x in f[1:])        # habla y se mueve
    assert R.pose("waking", 0.0)["ojos"] < 0.2 < R.pose("waking", 1.2)["ojos"]
    assert R.pose("milestone_level_up", 1.0)["sonrisa"] > R.pose("idle", 1.0)["sonrisa"]


def test_clip_gif_sin_ffmpeg(tmp_path, monkeypatch):
    monkeypatch.setattr(R, "ffmpeg", lambda: None)
    assert R.formato("mp4") == "gif"
    fr = R.clip_retrato(R.aspecto_por_defecto("x"), "idle", lado=64, fps=4, dur=1)
    p = R.guardar_clip(fr, tmp_path / "idle.mp4")
    assert p.suffix == ".gif" and Image.open(p).n_frames == 4


def test_avatar_automatico_de_cada_agente(services):
    s = services
    ag = s.agents.get("nexus")
    a = M.avatar_de_agente(ag)
    assert a["id"] == "agente-nexus" and a["origen"] == "agente" and a["still"] == "avatar.png"
    asp = M.aspecto_escena(a)
    assert asp["piel"] and asp["ropa"] and "cara" not in asp
    # cambia el color del agente: su avatar automatico se pone al dia
    from dataclasses import asdict
    rev = a["rev"]
    s.agents.save({**asdict(ag), "color": "#ff0000"})
    b = M.avatar_de_agente(s.agents.get("nexus"))
    assert b["rev"] != rev and b["aspecto"]["fondo"] == "#ff0000"
    # editado a mano: ya no se toca al cambiar el color
    M.cambiar_aspecto("agente-nexus", {"peinado": 2, "gafas": True})
    s.agents.save({**asdict(s.agents.get("nexus")), "color": "#00ff00"})
    c = M.avatar_de_agente(s.agents.get("nexus"))
    assert c["aspecto"]["peinado"] == 2 and c["aspecto"]["gafas"] and c["aspecto"]["fondo"] == "#ff0000"
    # restablecer vuelve al automatico con el color actual
    d = M.restablecer_agente(s.agents.get("nexus"))
    assert d["aspecto"]["fondo"] == "#00ff00" and not (d.get("auto") or {}).get("editado")


def test_clip_bajo_demanda_y_respaldos(services):
    a = M.avatar_de_agente(services.agents.get("nexus"))
    r = M.resumen(a)
    assert set(r["estados"]) == set(M.ESTADOS)
    assert r["estados"]["connecting"].split("?")[0].endswith("/idle." + a["ext_clip"])
    assert r["estados"]["waiting_for_subagents"].split("?")[0].endswith("/working." + a["ext_clip"])
    p = M.generar_clip(a["id"], f"animations/working.{a['ext_clip']}")
    assert p and p.exists() and p.stat().st_size > 1000
    assert M.generar_clip(a["id"], "animations/../../x.gif") is None
    assert M.fichero(a["id"], "../avatar.json") is None


def test_desde_imagen_estetica_y_cara(services):
    a = M.crear_desde_imagen("Ane", _retrato_png(), "#3366ff")
    assert a["origen"] == "imagen" and a["cara"] == "cara.png"
    asp = a["aspecto"]
    r, g, b = R._rgb(asp["ropa"])
    assert r > 150 and g < 90                       # el jersey rojo de la imagen
    pr, pg, pb = R._rgb(asp["piel"])
    assert pr > 180 and pg > 140                      # piel clara de la cara
    cara = Image.open(M.carpeta() / a["id"] / "cara.png")
    assert cara.mode == "RGBA" and cara.getpixel((0, 0))[3] == 0      # recorte redondo
    # se anima desde la imagen (el fondo queda quieto)
    p = M.generar_clip(a["id"], "animations/idle.gif")
    assert p.exists()
    # marcar ojos y boca a mano
    b2 = M.marcar_cara(a["id"], {"lx": 0.42, "ly": 0.4, "rx": 0.58, "ry": 0.4, "mx": 0.5, "my": 0.55})
    assert b2["face"]["origen"] == "manual"
    with pytest.raises(ValueError):
        M.marcar_cara(a["id"], {"lx": 2, "ly": 0, "rx": 0, "ry": 0, "mx": 0, "my": 0})
    fr = R.animar_imagen(Image.open(M.carpeta() / a["id"] / "avatar.png"), "working", b2["face"], lado=96, fps=4, dur=2)
    assert len(fr) == 8


def test_importar_paquete_de_la_comunidad_y_exportar(services):
    creados = M.importar_ficheros({
        "Geisha/idle-and-connecting.gif": _gif(),
        "Geisha/making-something.gif": _gif(color=(200, 10, 10)),
        "Geisha/milestone.gif": _gif(color=(10, 10, 200)),
        "Geisha/idle_dark.gif": _gif(color=(5, 5, 5)),
        "Geisha/avatar.png": _retrato_png(),
    })
    assert len(creados) == 1
    a = creados[0]
    assert a["name"] == "Geisha" and a["origen"] == "paquete"
    assert {"idle", "connecting", "making_something", "milestone_level_up"} <= set(a["states"])
    assert "idle" in a["dark"] and a["still"].startswith("avatar.") and a.get("aspecto")
    assert M.clip(a, "working") == a["states"]["idle"]                  # respaldo
    nombre, datos = M.exportar(a["id"])
    z = zipfile.ZipFile(io.BytesIO(datos))
    man = json.loads(z.read("manifest.json"))
    assert man["format"] == "muse-avatar" and "idle" in man["states"] and "README.txt" in z.namelist()
    sumas = z.read("SHA256SUMS").decode()
    assert man["states"]["idle"] in sumas
    # y se vuelve a importar igual (con su manifiesto)
    otra = M.importar_zip(datos)[0]
    assert set(otra["states"]) == set(a["states"]) and otra["aspecto"] == a["aspecto"]


def test_zip_con_varios_temas_y_nombres():
    assert M.estados_por_nombre("working-and-waiting.mp4") == (["working", "waiting_for_subagents"], False)
    assert M.estados_por_nombre("idle-dark.mp4") == (["idle"], True)
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w") as z:
        for tema in ("rojo", "azul"):
            z.writestr(f"temas/{tema}/idle.gif", _gif())
            z.writestr(f"temas/{tema}/working.gif", _gif())
        z.writestr("LICENSE.txt", "x")
    creados = M.importar_zip(b.getvalue())
    assert sorted(a["name"] for a in creados) == ["azul", "rojo"]


def test_exportar_avatar_dibujado_genera_lo_que_falta(services):
    a = M.crear_retrato("Robota", R.aspecto_por_defecto("robota", "#8b5cf6"))
    _, datos = M.exportar(a["id"])
    z = zipfile.ZipFile(io.BytesIO(datos))
    man = json.loads(z.read("avatar.json"))
    assert set(M.GENERADOS) <= set(man["states"]) and not man["incomplete"]


def test_api_lista_asignar_y_salon(services):
    from fastapi.testclient import TestClient
    from nexus.server import create_app
    with TestClient(create_app(services)) as c:
        h = {"X-Admin-Token": c.post("/api/admin/setup", json={"pin": "1234"}).json()["token"]}
        d = c.get("/api/avatares-animados").json()
        ids = {x["id"] for x in d["avatares"]}
        assert all(ag["avatar"] in ids for ag in d["agentes"])                # cada agente tiene el suyo
        # ajustes de aspecto: tambien sin modo administrador (en la 4.7.0 no se veia como asignarlos)
        assert c.post("/api/avatares-animados/crear", data={"nombre": "x"}).status_code == 200
        assert c.post("/api/avatares-animados/importar-carpeta", json={"ruta": "/"}).status_code == 403
        r = c.post("/api/avatares-animados/crear", headers=h, data={"nombre": "Ane", "agente": "programador"},
                   files={"imagen": ("ane.png", _retrato_png(), "image/png")}).json()
        aid = r["avatar"]["id"]
        assert services.agents.get("programador").avatar == aid
        lounge = c.get("/api/lounge").json()
        prog = next(a for a in lounge["agents"] if a["id"] == "programador")
        assert prog["aspecto"]["avatar"] == aid and "cara" not in prog["aspecto"]   # se dibuja, no se pega la cara
        assert c.get(r["avatar"]["cara"]).headers["content-type"] == "image/png"
        # el clip que falta se genera al pedirlo
        url = r["avatar"]["estados"]["working"]
        g = c.get(url)
        assert g.status_code == 200 and g.headers["content-type"] in ("image/gif", "video/mp4")
        # tu personaje
        c.post("/api/avatares-animados/asignar", headers=h, json={"avatar": aid, "quien": "yo"})
        assert c.get("/api/avatares-animados-escena").json()["yo"]["avatar"] == aid
        # borrar un avatar asignado devuelve al agente su automatico
        c.delete(f"/api/avatares-animados/{aid}", headers=h)
        assert services.agents.get("programador").avatar == ""
        assert c.get("/api/avatares-animados-escena").json()["agentes"]["programador"]["avatar"] == "agente-programador"
        # exportar e importar por la API
        z = c.get("/api/avatares-animados/agente-nexus/exportar")
        assert z.headers["content-type"] == "application/zip"
        imp = c.post("/api/avatares-animados/importar", headers=h,
                     files=[("ficheros", ("nexus.zip", z.content, "application/zip"))]).json()
        assert imp["importados"] and imp["importados"][0]["origen"] == "paquete"


def test_chat_con_avatar_animado_una_vez(services):
    cfg = services.config
    assert cfg.get("user.avatar_style") == "muse" and cfg.get("avatares_animados.chat_puesto")
    cfg.set("user.avatar_style", "grafo")
    M.predeterminar(cfg)
    assert cfg.get("user.avatar_style") == "grafo"            # lo elegido despues se respeta
    cfg.set("avatares_animados.chat_puesto", False)
    cfg.set("user.avatar_style", "geisha")                     # una instalacion de la 4.7.0 con la geisha
    M.predeterminar(cfg)
    assert cfg.get("user.avatar_style") == "muse"


def test_clip_rapido_con_cache_igual_que_sin_ella():
    """El cuerpo y las caras se reutilizan entre fotogramas sin cambiar lo que se ve."""
    import time
    a = R.aspecto_por_defecto("rapido", "#e0569b", "mujer")
    t0 = time.time()
    fr = R.clip_retrato(a, "working")
    assert len(fr) == R.FPS * R.DUR and time.time() - t0 < 6
    sin = R.pintar(a, "working", 10 / R.FPS)
    dif = sum(abs(p - q) for p, q in zip(fr[10].tobytes()[::97], sin.tobytes()[::97])) / (len(sin.tobytes()) // 97)
    assert dif < 3                                              # practicamente el mismo fotograma
    # sin fondo: RGBA con transparencia alrededor
    tr = R.pintar(a, "idle", 0.0, 128, transparente=True)
    assert tr.mode == "RGBA" and tr.getpixel((2, 2))[3] == 0 and tr.getpixel((64, 120))[3] == 255


def test_miniaturas_de_un_avatar_y_de_sus_estados():
    a = M.crear_retrato("Mini", R.aspecto_por_defecto("mini", "#3b82f6"))
    aid = a["id"]
    p96 = M.miniatura(aid, 96)
    assert p96 and Image.open(p96).size == (96, 96)
    assert M.miniatura(aid, 90) == p96                          # se redondea a un tamano conocido y se reutiliza
    rec = M.miniatura(aid, 512, recorte=True)
    im = Image.open(rec)
    assert rec.suffix == ".png" and im.mode == "RGBA" and im.getpixel((3, 3))[3] == 0
    est = M.miniatura(aid, 192, estado="milestone_level_up", formato="png")
    assert Image.open(est).size == (192, 192)
    with pytest.raises(ValueError):
        M.miniatura(aid, 96, estado="bailando")
    r = M.resumen(M.cargar(aid))
    assert "miniatura?lado=96" in r["miniatura"] and set(r["miniaturas"]) == set(M.ESTADOS)
    # al cambiar el avatar se rehacen (la carpeta lleva la marca de su version)
    antes = p96.read_bytes()
    M.cambiar_aspecto(aid, {"ropa": "#ff0000"})
    assert M.miniatura(aid, 96).read_bytes() != antes


def test_miniaturas_de_imagen_zip_y_hoja():
    a = M.crear_desde_imagen("Foto", _retrato_png())
    b = M.crear_retrato("Dibujo", R.aspecto_por_defecto("dibujo", "#22c55e"))
    rec = Image.open(M.miniatura(a["id"], 256, recorte=True))
    assert rec.getpixel((2, 2))[3] == 0 and rec.getpixel((128, 140))[3] > 200   # fondo fuera, personaje dentro
    z = zipfile.ZipFile(io.BytesIO(M.zip_miniaturas([a["id"], b["id"]], 128)))
    n = z.namelist()
    assert "hoja.png" in n and "foto/foto-128.png" in n and "dibujo/dibujo-recorte.png" in n
    assert "dibujo/estados/working.png" in n
    assert Image.open(io.BytesIO(z.read("hoja.png"))).size[0] > 300


def test_preparar_deja_clips_y_miniaturas_y_recorta_caras_viejas():
    a = M.crear_desde_imagen("Vieja", _retrato_png())
    aid = a["id"]
    a["cara_v"] = 1                                             # como las de la 4.8: circulo
    M.guardar(a)
    M.preparar(aid)
    a = M.cargar(aid)
    assert a["cara_v"] == M.CARA_V
    d = M.carpeta() / aid
    for e in M.GENERADOS:
        assert (d / "animations" / f"{e}.{a['ext_clip']}").exists()
    assert (d / "miniaturas" / "avatar-96.webp").exists() or (d / "miniaturas" / "avatar-96.png").exists()
    cara = Image.open(d / "cara.png")
    assert cara.getpixel((2, 2))[3] == 0                        # esquina transparente (silueta, no cuadrado)


def test_api_miniaturas(services):
    from fastapi.testclient import TestClient
    from nexus.server import create_app
    with TestClient(create_app(services)) as c:
        d = c.get("/api/avatares-animados").json()
        a = d["avatares"][0]
        r = c.get(a["miniatura"])
        assert r.status_code == 200 and r.headers["content-type"] in ("image/webp", "image/png")
        r = c.get(a["recorte"] + "&descargar=1")
        assert r.headers["content-type"] == "image/png" and "attachment" in r.headers["content-disposition"]
        assert c.get(a["miniaturas"]["working"]).status_code == 200
        assert c.post(f"/api/avatares-animados/{a['id']}/miniaturas").json()["avatar"]["id"] == a["id"]
        z = c.get("/api/avatares-animados/miniaturas.zip?agentes=1&lado=96")
        assert z.headers["content-type"] == "application/zip"
        nombres = zipfile.ZipFile(io.BytesIO(z.content)).namelist()
        assert "hoja.png" in nombres and len([x for x in nombres if x.endswith("-recorte.png")]) == len(d["agentes"])
        h = c.get("/api/avatares-animados/hoja.png")
        assert h.headers["content-type"] == "image/png"
        assert c.get("/api/avatares-animados/no-existe/miniatura").status_code == 404


def _cuerpo_png() -> bytes:
    """Una foto de cuerpo entero de mentira: cabeza, jersey rosa y pantalon azul sobre fondo claro."""
    im = Image.new("RGB", (400, 800), (235, 240, 245))
    d = ImageDraw.Draw(im)
    d.ellipse([150, 60, 250, 180], fill=(225, 180, 150))
    d.chord([145, 50, 255, 150], 180, 360, fill=(90, 50, 30))
    d.rounded_rectangle([120, 195, 280, 470], 30, fill=(200, 40, 120))
    d.rectangle([140, 460, 195, 760], fill=(40, 60, 120))
    d.rectangle([205, 460, 260, 760], fill=(40, 60, 120))
    return _png(im)


def test_figura_del_salon_de_cuerpo_entero_y_de_busto():
    tira, meta = R.figura(R.entero(Image.open(io.BytesIO(_cuerpo_png())))[0])
    assert tira.mode == "RGBA" and tira.size == (meta["w"] * meta["n"], meta["h"] * 2)
    assert not meta["busto"] and meta["cy"] < 0.2          # la cabeza arriba del todo: cuerpo entero
    assert tira.getpixel((0, 0))[3] == 0                    # sin fondo
    marcas = {"lx": 0.42, "ly": 0.4, "rx": 0.58, "ry": 0.4, "mx": 0.5, "my": 0.57}
    _, m2 = R.figura(Image.open(io.BytesIO(_retrato_png())), marcas)
    assert m2["busto"]


def test_rasgos_de_la_foto_para_dibujar_al_personaje():
    im = Image.new("RGB", (300, 300), (240, 240, 240))
    d = ImageDraw.Draw(im)
    d.ellipse([60, 20, 240, 290], fill=(40, 25, 15))             # melena larga a los lados
    d.ellipse([95, 60, 205, 230], fill=(235, 190, 150))          # cara
    d.chord([95, 120, 205, 240], 0, 180, fill=(45, 30, 20))      # barba
    for x in (128, 172):
        d.ellipse([x - 7, 113, x + 7, 127], fill=(60, 110, 170))  # ojos azules
    marcas = {"lx": 128 / 300, "ly": 0.4, "rx": 172 / 300, "ry": 0.4, "mx": 0.5, "my": 0.6}
    a = R.aspecto_de_imagen(im, marcas)
    assert a["barba"] and a["peinado"] == 4
    r, g, b = R._rgb(a["ojos"])
    assert b > r
    assert R._lum(a["pelo"]) < 80


def test_salon_genera_el_personaje_del_avatar_sin_pegar_la_cara(services):
    a = M.crear_desde_imagen("Cara", _retrato_png(), "#3366ff")
    a = M.marcar_cara(a["id"], {"lx": 0.42, "ly": 0.4, "rx": 0.58, "ry": 0.4, "mx": 0.5, "my": 0.57})
    M.preparar(a["id"])
    e = M.aspecto_escena(M.cargar(a["id"]))
    assert "cara" not in e and "figura" not in e            # de cara: se dibuja con sus rasgos
    assert e["piel"] and e["pelo"] and "ojos" in e
    b = M.crear_desde_imagen("Cuerpo", _cuerpo_png(), "#3366ff")
    M.preparar(b["id"])
    e2 = M.aspecto_escena(M.cargar(b["id"]))
    assert e2["figura"]["url"].endswith(f"figura.png?v={M.cargar(b['id'])['rev']}")
    assert (M.carpeta() / b["id"] / "miniaturas" / "figura.png").exists()
    # un retoque la deja vieja y se rehace
    M.marcar_cara(b["id"], None)
    assert "figura" not in (M.aspecto_escena(M.cargar(b["id"])) or {})
    assert M.hacer_figura(b["id"])["n"] == R.FIGURA_FOTOS
