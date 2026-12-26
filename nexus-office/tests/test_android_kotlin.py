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
    assert agentes["herrero"]["enabled"] is False and agentes["herrero"]["pendiente_fase"] == 4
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
