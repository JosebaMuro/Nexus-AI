"""Datos de la edicion Kotlin (app Android sin Python): los saca de la edicion Python al construir la APK.

Escribe en <carpeta>/datos: config.json (DEFAULTS con los ajustes del movil), agentes.json (agents/defaults en
JSON), recomendados.json (catalogo de modelos recomendados) y estilos.json (estilos del mejorador de prompts).
Asi la app Kotlin y el escritorio comparten valores por defecto, agentes y modelos sin copiarlos a mano.

Uso: python packaging/datos_kotlin.py <carpeta-assets>
"""
from __future__ import annotations

import copy
import json
import sys
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(RAIZ))

# agentes cuyas herramientas llegan en fases siguientes de la edicion Kotlin: se siembran apagados
AGENTES_PENDIENTES: dict = {}   # desde la 4.8.0 todos los agentes funcionan en la app Kotlin
PUERTO = 8781   # distinto de la app autonoma Python (8775) para que puedan convivir en el mismo movil


def config_movil() -> dict:
    from nexus.config import DEFAULTS
    c = copy.deepcopy(DEFAULTS)
    c["server"]["port"] = PUERTO
    c["user"]["assistant_name"] = "Agente IA"
    c["server"]["open_browser"] = False
    c["llm"]["default_model"] = ""
    c.setdefault("freellmapi", {})["arrancar"] = False      # en el movil no hay Node: se usa como endpoint
    c["freellmapi"]["url"] = ""
    c.setdefault("tools", {})["termux_fuera_libre"] = False  # norma: salir de Termux pide permiso
    c["tools"].setdefault("disabled", [])
    c.setdefault("hardware", {})["accel"] = c["hardware"].get("accel", "auto") or "auto"
    return c


def agentes() -> list[dict]:
    import yaml
    out = []
    for f in sorted((RAIZ / "nexus" / "agents" / "defaults").glob("*.yaml")):
        a = yaml.safe_load(f.read_text(encoding="utf-8"))
        if a.get("id") in AGENTES_PENDIENTES:
            a["enabled"] = False
            a["pendiente_fase"] = AGENTES_PENDIENTES[a["id"]]
        out.append(a)
    return out


def recomendados() -> list[dict]:
    from nexus.models.recommended import RECOMMENDED
    return [dict(r) for r in RECOMMENDED]


def estilos() -> dict:
    from nexus.prompt_enhancer import STYLES
    return {k: v for k, v in STYLES.items() if k}


def oficina() -> dict:
    """Catalogo de agentes de oficina, perfiles de pyme (con sus modelos sugeridos) y paquetes de conocimiento."""
    from nexus import office
    cat = {k: dict(v) for k, v in office.catalog().items()}
    perfiles = {}
    for pid, p in office.profiles().items():
        d = dict(p)
        d["models"] = office.sector_models(pid)
        perfiles[pid] = d
    paquetes = []
    for pid, pk in office.packs().items():
        docs = []
        for f in sorted(pk["dir"].glob("*.md")):
            texto = f.read_text(encoding="utf-8")
            docs.append({"fichero": f.name, "secciones": office._sections(texto), "titulo": (texto.split("\n", 1)[0].lstrip("# ").strip() or f.stem)})
        paquetes.append({k: v for k, v in pk.items() if k != "dir"} | {"docs": docs})
    return {"catalogo": cat, "perfiles": perfiles, "paquetes": paquetes, "roles_oficina": list(office.OFFICE_ROLES),
            "herramientas_coordinador": office.COORDINATOR_TOOLS, "prompt_coordinador": office.COORDINATOR_PROMPT}


def main(destino: str) -> None:
    d = Path(destino) / "datos"
    d.mkdir(parents=True, exist_ok=True)
    for nombre, datos in (("config.json", config_movil()), ("agentes.json", agentes()),
                          ("recomendados.json", recomendados()), ("estilos.json", estilos()), ("oficina.json", oficina())):
        (d / nombre).write_text(json.dumps(datos, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
        print(f"  datos/{nombre}")
    import shutil
    shutil.copyfile(RAIZ / "nexus" / "mundo" / "paises.json", d / "paises.json")   # contornos de Natural Earth
    print("  datos/paises.json")
    shutil.copyfile(RAIZ / "nexus" / "devices" / "ciudades.json", d / "ciudades.json")   # ciudades para el tiempo de Mundo
    print("  datos/ciudades.json")
    shutil.copyfile(RAIZ / "nexus" / "remote" / "pair.html", d / "pair.html")   # pagina de emparejamiento del acceso remoto
    print("  datos/pair.html")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else str(RAIZ / "android-kotlin" / "assets"))
