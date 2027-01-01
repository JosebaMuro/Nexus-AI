"""Edicion Kotlin de la APK: datos que genera el empaquetado y piezas que la app espera encontrar."""
import importlib.util
import json
from pathlib import Path

RAIZ = Path(__file__).resolve().parent.parent


def _modulo(nombre):
    spec = importlib.util.spec_from_file_location(nombre, RAIZ / "packaging" / f"{nombre}.py")
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


def test_datos_kotlin(tmp_path):
    _modulo("datos_kotlin").main(str(tmp_path))
    d = tmp_path / "datos"
    cfg = json.loads((d / "config.json").read_text(encoding="utf-8"))
    assert cfg["server"]["port"] == 8781                      # convive con la autonoma Python (8775)
    assert cfg["tools"]["termux_fuera_libre"] is False        # fuera de Termux siempre se pide permiso
    agentes = {a["id"]: a for a in json.loads((d / "agentes.json").read_text(encoding="utf-8"))}
    assert agentes["nexus"].get("enabled", True)
    assert agentes["herrero"].get("enabled", True) and "pendiente_fase" not in agentes["herrero"]   # Efesto (4.8)
    assert json.loads((d / "recomendados.json").read_text(encoding="utf-8"))
    assert json.loads((d / "estilos.json").read_text(encoding="utf-8"))


def test_fuentes_kotlin():
    src = RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia"
    nucleo = {p.name for p in (src / "nucleo").glob("*.kt")}
    assert {"Nucleo.kt", "Api.kt", "Http.kt", "Termux.kt", "Herramientas.kt", "Agentes.kt", "Motor.kt"} <= nucleo
    # el nucleo no depende de Android: se prueba en el PC con PlataformaPc
    for f in (src / "nucleo").glob("*.kt"):
        assert "import android." not in f.read_text(encoding="utf-8"), f.name
    man = (RAIZ / "android-kotlin" / "AndroidManifest.xml").read_text(encoding="utf-8")
    assert 'package="ai.agente.ia.kotlin"' in man


def test_termux_fijado():
    ft = _modulo("fetch_termux")
    assert len(ft.BOOTSTRAP_SHA256) == 64


def test_version_kotlin_igual():
    import nexus
    base = (RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo" / "Base.kt").read_text(encoding="utf-8")
    assert f'const val VERSION = "{nexus.__version__}"' in base


def test_rutas_avatares_kotlin():
    """La app Kotlin sirve las mismas rutas de avatares animados que la edicion Python."""
    import re
    kt = (RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo" / "Avatares.kt").read_text(encoding="utf-8")
    py = (RAIZ / "nexus" / "server" / "rutas_avatares.py").read_text(encoding="utf-8")
    norm = lambda r: re.sub(r"\{[^}]+\}", "{}", r)
    rutas_py = {norm(r) for r in re.findall(r'@app\.\w+\("(/api/avatares[^"]*)"', py)}
    rutas_kt = {norm(r) for r in re.findall(r's\.\w+\("(/api/avatares[^"]*)"', kt)}
    assert rutas_py <= rutas_kt, rutas_py - rutas_kt


def test_mundo_kotlin():
    """Mundo en Kotlin: mismas rutas y mismas fuentes que la edicion Python."""
    import re
    from nexus.mundo import fuentes as fu
    kt = (RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo" / "Mundo.kt").read_text(encoding="utf-8")
    py = (RAIZ / "nexus" / "server" / "rutas_42.py").read_text(encoding="utf-8")
    rutas_py = set(re.findall(r'@app\.\w+\("(/api/mundo[^"]*)"', py))
    rutas_kt = set(re.findall(r's\.\w+\("(/api/mundo[^"]*)"', kt))
    assert rutas_py and rutas_py <= rutas_kt, rutas_py - rutas_kt
    ids_py = {f.id for f in fu.FUENTES}
    ids_kt = set(re.findall(r'FuenteMundo\("(\w+)"', kt))
    assert ids_py == ids_kt, ids_py ^ ids_kt
    # GDACS por su API JSON (el RSS lo tapa un antibot) y GDELT en una sola consulta por todos los paises
    assert "gdacsapi/api/events/geteventlist/SEARCH" in kt and "leerGdacsApi" in kt
    assert 'joinToString(" OR ") { "sourcecountry:$it" }' in kt


def test_freno_y_arranque_kotlin():
    """Fuentes publicas con freno por servidor (429 y sin respuesta) y un solo nucleo aunque se reinicie."""
    nucleo = RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo"
    red = (nucleo / "Red.kt").read_text(encoding="utf-8")
    assert "object Freno" in red and "retry-after" in red and '"Accept-Encoding", "gzip"' in red
    assert "Red.Freno.comprobar(url)" in (nucleo / "Mundo.kt").read_text(encoding="utf-8")
    merc = (nucleo / "Mercados.kt").read_text(encoding="utf-8")
    assert "Red.Freno.comprobar(url)" in merc and "fun tesoroAFred" in merc
    par = (nucleo / "Nucleo.kt").read_text(encoding="utf-8")
    assert "mundo.parar()" in par and "mesa.agente.detener()" in par
    serv = (RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "android" / "ServicioNucleo.kt").read_text(encoding="utf-8")
    assert "newSingleThreadExecutor" in serv


def test_terminal_kotlin():
    """Terminal IA en Kotlin: mismas rutas que la edicion Python."""
    import re
    kt = (RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo" / "TerminalIA.kt").read_text(encoding="utf-8")
    py = (RAIZ / "nexus" / "server" / "rutas_42.py").read_text(encoding="utf-8")
    norm = lambda r: re.sub(r"\{[^}]+\}", "{}", r)
    rutas_py = {norm(r) for r in re.findall(r'@app\.\w+\("(/api/terminal[^"]*)"', py)}
    rutas_kt = {norm(r) for r in re.findall(r'(?:ruta\("\w+", |s\.\w+\()"(/api/terminal[^"]*)"', kt)}
    assert rutas_py and rutas_py <= rutas_kt, rutas_py - rutas_kt


def test_instaladores_kotlin():
    """Instaladores sin conexion en Kotlin: mismas rutas y mismo catalogo (mas la APK Kotlin)."""
    import re
    from nexus.instaladores import CATALOGO
    kt = (RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo" / "Instaladores.kt").read_text(encoding="utf-8")
    py = (RAIZ / "nexus" / "server" / "rutas_instaladores.py").read_text(encoding="utf-8")
    norm = lambda r: re.sub(r"\{[^}]+\}", "{}", r)
    rutas_py = {norm(r) for r in re.findall(r'@app\.\w+\("(/api/instaladores[^"]*)"', py)}
    rutas_kt = {norm(r) for r in re.findall(r's\.\w+\("(/api/instaladores[^"]*)"', kt)}
    assert rutas_py and rutas_py <= rutas_kt, rutas_py - rutas_kt
    ids_kt = set(re.findall(r'listOf\("([\w-]+)", "', kt))
    assert {c[0] for c in CATALOGO} <= ids_kt


def test_red_kotlin():
    """Red en Kotlin: cooperativa, acceso remoto, VPN y red local con las mismas rutas que la Python."""
    import re
    nucleo = RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo"
    kt = "".join((nucleo / f).read_text(encoding="utf-8") for f in ("RedCoop.kt", "RedRemota.kt", "Api.kt"))
    py = (RAIZ / "nexus" / "server" / "app.py").read_text(encoding="utf-8")
    norm = lambda r: re.sub(r"\{[^}]+\}", "{}", r)
    patron = r"/api/(?:coop|remote|vpn|lan)[^\"]*"
    rutas_py = {norm(r) for r in re.findall(r'@app\.\w+\("(' + patron + ')"', py)}
    rutas_kt = {norm(r) for r in re.findall(r'(?:s\.\w+\(|listOf\(|, )"(' + patron + ')"', kt)}
    assert rutas_py and rutas_py <= rutas_kt, rutas_py - rutas_kt
    # mismo cifrado que coop/crypto.py: scrypt, AES-GCM con el tag como AAD e invitacion NEXUS1
    red = (nucleo / "RedCoop.kt").read_text(encoding="utf-8")
    assert '"nexus-lan:$red"' in red and "AES/GCM/NoPadding" in red and '"NEXUS1:"' in red
    assert (RAIZ / "nexus" / "remote" / "pair.html").exists()


def test_dispositivos_y_mcp_kotlin():
    """Dispositivos (luces, reloj, Pico, firmware) y MCP en Kotlin: mismas rutas que la Python y mismos modos."""
    import re
    from nexus.devices.hub import MODOS_DEFECTO
    nucleo = RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo"
    kt = (nucleo / "Dispositivos.kt").read_text(encoding="utf-8") + (nucleo / "Mcp.kt").read_text(encoding="utf-8")
    py = (RAIZ / "nexus" / "server" / "app.py").read_text(encoding="utf-8") + (RAIZ / "nexus" / "server" / "rutas_extra.py").read_text(encoding="utf-8")
    norm = lambda r: re.sub(r"\{[^}]+\}", "{}", r)
    patron = r"/(?:api/dispositivos|api/firmware|api/mcp|mcp)[^\"]*"
    rutas_py = {norm(r) for r in re.findall(r'@app\.\w+\("(' + patron + ')"', py)}
    rutas_kt = {norm(r) for r in re.findall(r'(?:s\.\w+\(|m, )"(' + patron + ')"', kt)}
    assert rutas_py and rutas_py <= rutas_kt, rutas_py - rutas_kt
    assert {m["id"] for m in MODOS_DEFECTO} <= set(re.findall(r'jo\("id" to "(\w+)", "nombre"', kt))


def test_propuestas_kotlin():
    """Propuestas de herramientas en Kotlin: mismas rutas y mismo analisis de riesgo que la Python."""
    import re
    from nexus.tools.proposals import DANGEROUS_CALLS, DANGEROUS_IMPORTS
    kt = (RAIZ / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo" / "Propuestas.kt").read_text(encoding="utf-8")
    py = (RAIZ / "nexus" / "server" / "app.py").read_text(encoding="utf-8")
    norm = lambda r: re.sub(r"\{[^}]+\}", "{}", r)
    patron = r"/api/(?:proposals|tools/community)[^\"]*"
    rutas_py = {norm(r) for r in re.findall(r'@app\.\w+\("(' + patron + ')"', py)}
    rutas_kt = {norm(r) for r in re.findall(r's\.\w+\("(' + patron + ')"', kt)}
    assert rutas_py and rutas_py <= rutas_kt, rutas_py - rutas_kt
    pares = dict(re.findall(r'"(\w+)" to "(low|medium|high)"', kt))
    assert all(pares.get(k) == v for k, v in {**DANGEROUS_IMPORTS, **DANGEROUS_CALLS}.items())
