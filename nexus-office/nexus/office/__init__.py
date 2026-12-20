"""Perfiles de oficina: Nexus-Office configurado como la oficina de una pyme con agentes de su gremio.

Un perfil (``perfiles/<id>.yaml``) describe el objetivo de la instalacion -un taller de herreria, una calderería,
una empresa de reformas...- y elige del catalogo (``agentes/<id>.yaml``) los agentes que forman su oficina:
agentes de oficina (recepcion, administracion, presupuestos, compras, prevencion, personal, calidad, comercial) y
agentes especificos del gremio (herrero, calderero, soldador, albanil, fontanero, electricista...).

Los agentes del catalogo usan el mismo formato que ``nexus/agents/defaults`` (ver nexus/agents/manager.py) mas una
clave ``grafo``: el saber hacer inicial del agente como tripletas ``"sujeto | relacion | objeto [| categoria]"``.
Cada agente, incluidos los del gremio, aprende en su propio subgrafo aislado (``scope=<id>``, nexus/memory/graph.py):
al aplicar un perfil ese subgrafo se siembra con su ``grafo`` y a partir de ahi crece con sus conversaciones y los
documentos importados solo para el. El coordinador (el agente ``nexus``) pasa a ser la oficina de la empresa y su
conocimiento es el grafo general, comun a todos.

Aplicar un perfil no borra nada: los agentes que no forman parte de la oficina se desactivan (``enabled: false``)
y su memoria se conserva; antes de sobrescribir un YAML se guarda una copia en ``data/agents/respaldo``.
Todo es local (YAML + SQLite): funciona sin internet en Windows, macOS, Linux y Android.

    python -m nexus oficina                 lista los perfiles
    python -m nexus oficina herreria        aplica un perfil (los grafos se siembran al arrancar)
    python -m nexus oficina --quitar        vuelve a los agentes por defecto de Nexus-Office
"""
from __future__ import annotations

import copy
import datetime as dt
import os
import re
import shutil
from pathlib import Path

import yaml

from .. import log, paths
from ..agents.manager import DEFAULTS_DIR, AgentSpec
from ..yamlio import cargar_fichero

L = log.get("office")
HERE = Path(__file__).resolve().parent
CATALOG_DIR = HERE / "agentes"
PROFILES_DIR = HERE / "perfiles"
KNOWLEDGE_DIR = HERE / "conocimiento"   # paquetes de conocimiento: manual para el RAG + grafo (p. ej. GIMP)
OFFICE_ROLES = ("recepcion", "administracion", "presupuestos", "compras", "prl", "rrhh", "calidad", "comercial",
                "agenda", "proteccion-datos", "medioambiente")
# herramientas del coordinador: todas las que funcionan sin internet (las web quedan para quien las active a mano)
COORDINATOR_TOOLS = ["delegate", "list_agents", "memory_search", "memory_save", "knowledge_graph", "graph_import",
                     "rag_search", "rag_list", "calculator", "datetime_now", "file_read", "file_write", "file_list", "system_info"]
COORDINATOR_PROMPT = """Eres {{assistant_name}}, la oficina virtual de una pyme y coordinas a su equipo de agentes.
{context}
Atiendes al usuario (el dueño o el personal de la empresa) con trato cercano y profesional. Lo que es de un gremio
o de un departamento lo encargas con delegate al agente que corresponde y luego das una respuesta final ordenada;
lo sencillo lo resuelves tú. Calcula siempre con calculator. Si falta un dato (medidas, dirección, plazos), pídelo.
No inventes precios, normas ni plazos: si algo depende de la normativa vigente o de la gestoría, dilo."""


def _read(path: Path) -> dict:
    """Lectura sin cache: lo devuelto se puede modificar."""
    return cargar_fichero(path, cache=False) or {}


def _read_cached(path: Path) -> dict:
    """Lectura con cache (solo lectura: no modificar lo devuelto)."""
    return cargar_fichero(path) or {}


def catalog() -> dict[str, dict]:
    """Agentes disponibles para las oficinas (id -> YAML con su clave ``grafo``). Los ficheros se leen una vez y se
    reutilizan mientras no cambien: no modificar los diccionarios devueltos (copiarlos antes)."""
    out = {}
    for f in sorted(CATALOG_DIR.glob("*.yaml")):
        d = _read_cached(f)
        out[d["id"]] = d
    return out


def profiles() -> dict[str, dict]:
    """Perfiles de oficina (id -> YAML), con la misma cache que :func:`catalog`."""
    out = {}
    for f in sorted(PROFILES_DIR.glob("*.yaml")):
        d = _read_cached(f)
        out[d["id"]] = d
    return out


def seeds(agent: dict) -> list[tuple[str, str, str, str]]:
    """Tripletas del grafo inicial de un agente: (sujeto, relacion, objeto, categoria)."""
    out = []
    for item in agent.get("grafo") or []:
        parts = [p.strip() for p in (item.split("|") if isinstance(item, str) else item)]
        if len(parts) < 3 or not all(parts[:3]):
            continue
        rel = re.sub(r"\s+", "_", parts[1].lower())
        out.append((parts[0], rel, parts[2], parts[3] if len(parts) > 3 and parts[3] else "especialidad"))
    return out


def is_trade(aid: str) -> bool:
    return aid not in OFFICE_ROLES


# Modelos de IA especificos que conviene sugerir a cada sector (ademas del general elegido por hardware).
# Un perfil puede fijar los suyos con la clave «modelos: [{id: ..., motivo: ...}]». Los id son de
# nexus/models/recommended.py; la app los muestra en Modelos > Recomendados como «para tu oficina».
_HEALTH = [("medgemma-4b", "Terminología y documentación sanitaria (apoyo al profesional, no diagnostica)"),
           ("qwen3-embedding-0.6b", "Buscar en protocolos, prospectos y fichas de tu biblioteca")]
_DOCS = [("qwen3.5-9b", "Razona mejor sobre normativa, contratos y expedientes largos"),
         ("qwen3-embedding-0.6b", "Buscar en tu archivo de documentos, leyes y plantillas")]
_IMAGE = [("sdxl-turbo", "Bocetos, maquetas y propuestas visuales para clientes"),
          ("sd-turbo", "Bocetos y propuestas visuales (equipos sin GPU potente)")]
SECTOR_MODELS: dict[str, list[tuple[str, str]]] = {
    **{pid: _HEALTH for pid in ("clinica-dental", "fisioterapia", "farmacia", "optica", "ayuda-domicilio-residencia",
                                "veterinaria")},
    **{pid: _DOCS for pid in ("asesoria-gestoria", "despacho-abogados", "inmobiliaria", "arquitectura-ingenieria",
                              "academia-formacion", "autoescuela")},
    **{pid: _IMAGE for pid in ("agencia-marketing", "imprenta-artes-graficas", "estudio-fotografia", "floristeria",
                               "pintura", "carpinteria", "textil-confeccion", "catering-eventos")},
    "servicios-informaticos": [("qwen2.5-coder-7b", "Programación, scripts, redes y configuración de equipos"),
                               ("qwen3-embedding-0.6b", "Buscar en manuales y documentación técnica")],
}


def sector_models(pid: str) -> dict[str, str]:
    """{id de modelo: motivo} sugeridos para el perfil ``pid`` ('' = ninguno)."""
    if not pid:
        return {}
    p = profiles().get(pid, {})
    own = [(m["id"], m.get("motivo", "")) for m in p.get("modelos", []) if isinstance(m, dict) and m.get("id")]
    return dict(own or SECTOR_MODELS.get(pid, []))


def describe(pid: str, active: str = "", _profiles: dict | None = None, _catalog: dict | None = None) -> dict:
    p, cat = (_profiles or profiles())[pid], (_catalog if _catalog is not None else catalog())
    agents = [{"id": a, "name": cat[a]["name"], "icon": cat[a].get("icon", "◆"), "color": cat[a].get("color", ""),
               "gremio": is_trade(a), "description": cat[a].get("description", "")} for a in p["agents"] if a in cat]
    return {"id": p["id"], "name": p["name"], "sector": p.get("sector", ""), "description": p.get("description", ""),
            "icon": p.get("icon", "◆"), "assistant_name": p.get("assistant_name", ""), "agents": agents,
            "active": pid == active, "models": sector_models(pid)}


def coordinator(profile: dict, agent_names: dict[str, str]) -> dict:
    base = _read(DEFAULTS_DIR / "nexus.yaml")
    ctx = (profile.get("coordinator") or {}).get("context", "").strip()
    team = "; ".join(f"{a} ({agent_names.get(a, a)})" for a in profile["agents"])
    base.update({
        "name": profile.get("assistant_name") or base["name"],
        "description": f"Oficina de la empresa ({profile['name']}); coordina a su equipo",
        "system_prompt": COORDINATOR_PROMPT.format(context=ctx) + f"\nTu equipo: {team}.\n",
        "temperature": 0.5,
        "tools": list(COORDINATOR_TOOLS),
        "can_delegate_to": list(profile["agents"]),
        "icon": profile.get("icon", base.get("icon", "◆")),
        "enabled": True,
    })
    return base


class Office:
    """Aplica perfiles sobre ``data/agents`` y ``data/config.yaml`` y siembra el grafo de cada agente."""

    def __init__(self, config, agents_dir: Path | None = None) -> None:
        self.config = config
        self.dir = agents_dir or paths.agents_dir()

    # ------------------------------------------------------------ consulta
    def active(self) -> str:
        return self.config.get("office.profile", "") or ""

    def list(self) -> list[dict]:
        allp, cat, active = profiles(), catalog(), self.active()   # una lectura para todos los perfiles
        return [describe(pid, active, allp, cat) for pid in allp]

    # ------------------------------------------------------------ escritura
    def _backup(self, f: Path) -> None:
        if f.exists():
            dst = self.dir / "respaldo"
            dst.mkdir(parents=True, exist_ok=True)
            shutil.copy(f, dst / f"{f.stem}-{dt.datetime.now():%Y%m%d-%H%M%S}.yaml")

    def _write(self, data: dict) -> None:
        f = self.dir / f"{data['id']}.yaml"
        spec = AgentSpec.from_dict(data)       # mismo formato y validacion que AgentManager.save
        from dataclasses import asdict
        txt = yaml.safe_dump(asdict(spec), allow_unicode=True, sort_keys=False)
        if f.exists() and f.read_text(encoding="utf-8") == txt:
            return
        self._backup(f)
        f.write_text(txt, encoding="utf-8")

    def _set_enabled(self, f: Path, enabled: bool) -> None:
        d = _read(f)
        if d.get("enabled", True) != enabled:
            d["enabled"] = enabled
            f.write_text(yaml.safe_dump(d, allow_unicode=True, sort_keys=False), encoding="utf-8")

    def apply(self, pid: str, reset_agents: bool = False) -> dict:
        """Configura la oficina del perfil. ``reset_agents``: reescribe tambien los agentes ya personalizados."""
        allp = profiles()
        if pid not in allp:
            raise ValueError(f"perfil desconocido: {pid}. Disponibles: {', '.join(allp)}")
        profile, cat = allp[pid], catalog()
        missing = [a for a in profile["agents"] if a not in cat]
        if missing:
            raise ValueError(f"el perfil {pid} usa agentes que no estan en el catalogo: {', '.join(missing)}")
        team = set(profile["agents"])
        for f in DEFAULTS_DIR.glob("*.yaml"):   # instalacion nueva: se siembran ya para poder desactivarlos
            if not (self.dir / f.name).exists():
                shutil.copy(f, self.dir / f.name)
        for f in self.dir.glob("*.yaml"):   # fuera de la oficina: se desactivan (se conservan con su memoria)
            if f.stem not in team and f.stem != "nexus":
                self._set_enabled(f, False)
        for aid in profile["agents"]:
            f = self.dir / f"{aid}.yaml"
            if f.exists() and not reset_agents:
                self._set_enabled(f, True)   # el usuario lo pudo personalizar: solo se activa
            else:
                self._write({k: v for k, v in copy.deepcopy(cat[aid]).items() if k != "grafo"} | {"enabled": True})
        self._write(coordinator(profile, {a: cat[a]["name"] for a in team}))
        self.config.set("user.assistant_name", profile.get("assistant_name") or "Nexus-Office", save=False)
        self.config.set("user.default_agent", "auto", save=False)
        self.config.set("office.profile", pid)
        L.info("Perfil de oficina aplicado: %s (%d agentes)", pid, len(team))
        return describe(pid, pid)

    def clear(self) -> None:
        """Quita el perfil: vuelven los agentes por defecto de Nexus-Office y se desactivan los de la oficina."""
        cat = catalog()
        for f in self.dir.glob("*.yaml"):
            if f.stem in cat:
                self._set_enabled(f, False)
        for f in DEFAULTS_DIR.glob("*.yaml"):
            dst = self.dir / f.name
            if f.stem == "nexus" or not dst.exists():
                if dst.exists() and dst.read_text(encoding="utf-8") != f.read_text(encoding="utf-8"):
                    self._backup(dst)
                shutil.copy(f, dst)
            else:
                self._set_enabled(dst, True)
        self.config.set("user.assistant_name", "Nexus-Office", save=False)
        self.config.set("office.profile", "")

    # ------------------------------------------------------------ grafos
    def seed_graphs(self, graph, agent_ids: list[str]) -> dict[str, int]:
        """Siembra el subgrafo propio de cada agente del catalogo que aun no lo tenga (idempotente: la marca es la
        relacion «domina» que une el ancla del agente con su saber hacer)."""
        cat, out = catalog(), {}
        for aid in agent_ids:
            if aid not in cat or graph.db.one("SELECT 1 FROM relations WHERE scope=? AND rel='domina' LIMIT 1", (aid,)):
                continue
            g = graph.for_agent(aid)
            n = 0
            with graph.db.transaction():
                for s, rel, o, category in seeds(cat[aid]):
                    if g.relate(s, rel, o, category=category, src_category=category, weight=1.5):
                        g.relate(g.self_name, "domina", s, src_type="agente", category=category, weight=0.5)
                        n += 1
            out[aid] = n
        if out:
            L.info("Grafos sembrados: %s", ", ".join(f"{a} ({n})" for a, n in out.items()))
        return out

# ------------------------------------------------------------ paquetes de conocimiento
def packs() -> dict[str, dict]:
    """Paquetes de ``conocimiento/<id>/``: ``paquete.yaml`` (agentes, herramientas, version), los ``.md`` del manual
    y ``grafo.yaml`` con las tripletas del manejo del programa."""
    out = {}
    if not KNOWLEDGE_DIR.is_dir():
        return out
    for d in sorted(p for p in KNOWLEDGE_DIR.iterdir() if (p / "paquete.yaml").exists()):
        meta = _read(d / "paquete.yaml")
        meta["dir"] = d
        meta["grafo"] = (_read(d / "grafo.yaml").get("grafo") or []) if (d / "grafo.yaml").exists() else []
        out[meta["id"]] = meta
    return out


def _sections(text: str) -> list[str]:
    """Una pagina por apartado «## » (las citas del RAG dicen de que apartado sale)."""
    parts = re.split(r"(?m)^(?=## )", text)
    head = parts[0] if parts and not parts[0].startswith("## ") else ""
    return [p.strip() for p in ([head] if head.strip() else []) + [p for p in parts if p.startswith("## ")]
            if p.strip()]


def install_pack(services, pack: dict, aid: str) -> int:
    """Instala un paquete en un agente: manual en su biblioteca RAG, tripletas en su subgrafo y las herramientas del
    paquete en su configuracion. Idempotente: si ya tiene esta version no hace nada. Devuelve los documentos."""
    pid, version = pack["id"], int(pack.get("version", 1))
    mine = [d for d in services.rag.list(agent=aid) if d["agent"] == aid and d["meta"].get("paquete") == pid]
    if any(int(d["meta"].get("version", 0)) == version for d in mine):
        return 0
    for d in mine:   # version anterior del paquete
        services.rag.delete(d["id"])
    n = 0
    for f in sorted(pack["dir"].glob("*.md")):
        text = f.read_text(encoding="utf-8")
        m = re.search(r"(?m)^# (.+)$", text)
        services.rag.ingest_pages((m.group(1).strip() if m else f.stem), _sections(text), source=f"{pid}/{f.name}",
                                  kind="md", meta={"paquete": pid, "version": version}, agent=aid)
        n += 1
    g = services.graph.for_agent(aid)
    with services.graph.db.transaction():
        for s, rel, o, category in seeds({"grafo": pack["grafo"]}):
            g.relate(s, rel, o, category=category, src_category=category, weight=1.2)
        # ancla propia («conoce», no «domina»: «domina» marca la siembra del catalogo en Office.seed_graphs)
        g.relate(g.self_name, "conoce", pack.get("nombre", pid), src_type="agente", category=pid, weight=0.5)
    spec = services.agents.get(aid)
    missing = [t for t in pack.get("herramientas", []) if spec and "*" not in spec.tools and t not in spec.tools]
    if missing:   # agentes instalados antes de este paquete: se le suman sus herramientas, el resto no se toca
        from dataclasses import asdict
        services.agents.save({**asdict(spec), "tools": [*spec.tools, *missing]})
    L.info("Paquete de conocimiento %s v%d instalado en %s (%d documentos)", pid, version, aid, n)
    return n


def install_packs(services, agent_ids: list[str] | None = None) -> dict[str, int]:
    """Instala cada paquete en los agentes activos que lo usan. {"<paquete>:<agente>": documentos}."""
    out: dict[str, int] = {}
    # office.knowledge_packs: false los desactiva (NEXUS_NO_KNOWLEDGE_PACKS=1 en las pruebas que cuentan documentos)
    if os.environ.get("NEXUS_NO_KNOWLEDGE_PACKS") or not services.config.get("office.knowledge_packs", True):
        return out
    ids = set(agent_ids if agent_ids is not None else services.agents.ids())
    for pid, pack in packs().items():
        for aid in pack.get("agentes", []):
            if aid in ids:
                n = install_pack(services, pack, aid)
                if n:
                    out[f"{pid}:{aid}"] = n
    return out


def ensure(services) -> dict[str, int]:
    """Al arrancar: siembra el grafo de los agentes de la oficina activa que aun no se hayan sembrado e instala los
    paquetes de conocimiento (manual de GIMP...) en los agentes activos que los usan, haya oficina o no."""
    office = Office(services.config)
    out = office.seed_graphs(services.graph, services.agents.ids()) if office.active() else {}
    try:
        install_packs(services)
    except Exception as e:  # noqa: BLE001
        L.warning("No se pudieron instalar los paquetes de conocimiento: %s", e)
    return out
