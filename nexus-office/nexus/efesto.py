"""Efesto dentro de Agente IA: el motor de la ultima version del proyecto Herrero en la pestana HERRERO.

Efesto (https://github.com/josebamuro/herrero) es la oficina tecnica de estructuras metalicas de Joseba en Dart: entiende
el encargo, predimensiona con el CTE DB-SE-A y el Eurocodigo 3 y saca despiece, optimizador de corte, chapas,
tornilleria, soldaduras, memoria de calculo, planos CAD A3 (PDF color y plotter, DXF), modelo 3D (DXF y SketchUp
.dae), render 3D con sombras, presupuesto con la base de precios, apartados por destinatario y proyectos guardados.

Los instaladores llevan en bundled/runtimes/efesto su ejecutable nativo `herrero-tui` (Dart compilado, sin Flutter) y,
en Windows y Linux, la app completa de Efesto (editor grafico 2D/3D, importar planos y facturas, foto con IA). Esta
clase arranca `herrero-tui --servidor` solo en 127.0.0.1 con una clave aleatoria cuando la pestana o el agente lo
necesitan, y nexus/server/rutas_herrero.py le pasa las peticiones (la clave no sale del equipo).

En Android el mismo ejecutable de Linux ARM64 va dentro de la APK con su glibc (libefesto-*.so en las bibliotecas
nativas) y se lanza con el cargador de glibc, sin Python de por medio: ver packaging/fetch_efesto.py.

Si no viene Efesto (o falla), la pestana usa el motor clasico de nexus/office/herrero*.py.
"""
from __future__ import annotations

import json
import os
import secrets
import socket
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from . import log, paths

L = log.get("efesto")
BUNDLED = paths.ROOT / "bundled" / "runtimes" / "efesto"
ORIGEN = "https://github.com/josebamuro/herrero"
WINDOWS = os.name == "nt"
TUI = "herrero-tui.exe" if WINDOWS else "herrero-tui"
APP = "herrero.exe" if WINDOWS else "herrero"
# Android: nombres dentro de las bibliotecas nativas de la APK (solo se extraen los lib*.so); se lanza
# «libefesto-ld.so --library-path <glibc> libefesto-run.so libefesto-aot.so ...» (cargador de glibc + dartaotruntime +
# snapshot AOT de herrero-tui): un ejecutable de Dart lanzado por el cargador no encuentra su snapshot, por eso va aparte
ANDROID_LD = "libefesto-ld.so"
ANDROID_RUN = "libefesto-run.so"
ANDROID_AOT = "libefesto-aot.so"


def _android() -> bool:
    return bool(os.environ.get("ANDROID_ROOT") or os.environ.get("NEXUS_ANDROID") or hasattr(sys, "getandroidapilevel"))


def _puerto_libre() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class EfestoError(RuntimeError):
    def __init__(self, mensaje: str, estado: int = 502) -> None:
        super().__init__(mensaje)
        self.estado = estado


class Efesto:
    def __init__(self, config=None, raiz: Path | None = None, ia=None) -> None:
        self.config = config
        self.raiz = Path(raiz).resolve() if raiz else None
        self.ia = ia                      # funcion -> (url /v1, clave, modelo) o None: endpoint de IA para Efesto
        self._proc: subprocess.Popen | None = None
        self._log_f = None
        self._lock = threading.Lock()
        self._error = ""
        self.puerto = 0
        self.clave = ""
        self._version: dict | None = None

    # ------------------------------------------------------------ donde esta
    def _cfg(self, k: str, defecto=None):
        return self.config.get(f"efesto.{k}", defecto) if self.config is not None else defecto

    def _raices(self) -> list[Path]:
        r = []
        if self.raiz:
            r.append(self.raiz)
        propia = (self._cfg("ruta", "") or os.environ.get("NEXUS_EFESTO") or "").strip()
        if propia:
            p = Path(propia).expanduser()
            r.append(p.parent if p.is_file() else p)
        r.append(BUNDLED)
        return r

    def lanzador(self) -> list[str] | None:
        """Orden para ejecutar herrero-tui (en Android, a traves del cargador de glibc que va en la APK)."""
        libs = os.environ.get("NEXUS_NATIVE_LIB_DIR", "")
        d = Path(libs) if libs else None
        if d and all((d / n).is_file() for n in (ANDROID_LD, ANDROID_RUN, ANDROID_AOT)):
            base = paths.sub("efesto")
            _enlazar_android(d, base)
            return [str(d / ANDROID_LD), "--library-path", f"{base / 'glibc'}:{d}", str(d / ANDROID_RUN),
                    str(d / ANDROID_AOT)]
        for raiz in self._raices():
            exe = raiz / TUI
            if exe.is_file():
                if not WINDOWS and not os.access(exe, os.X_OK):
                    try:
                        exe.chmod(0o755)
                    except OSError:
                        continue
                return [str(exe)]
        return None

    def app(self) -> Path | None:
        """App completa de Efesto (Flutter) si viene en el paquete: editor grafico, importar planos, foto con IA."""
        if _android():
            return None
        for raiz in self._raices():
            p = raiz / APP
            if p.is_file():
                return p
        return None

    def instalado(self) -> bool:
        if os.environ.get("NEXUS_SIN_EFESTO"):
            return False
        return self._cfg("activo", True) is not False and self.lanzador() is not None

    def version(self) -> dict:
        if self._version is None:
            self._version = {}
            for raiz in self._raices():
                try:
                    self._version = json.loads((raiz / "efesto.json").read_text(encoding="utf-8"))
                    break
                except (OSError, ValueError):
                    continue
        return self._version

    def en_marcha(self) -> bool:
        return self._proc is not None and self._proc.poll() is None

    def _entorno_datos(self) -> dict:
        """Por defecto Efesto usa la carpeta de datos de su app (proyectos, base de precios, tarifas del taller y
        modelos), asi la pestana y la app completa de Efesto ven lo mismo. efesto.datos la cambia; en Android, donde
        no hay app de Efesto, va dentro de los datos de Agente IA."""
        propia = (self._cfg("datos", "") or "").strip()
        if propia:
            return {"HERRERO_DATOS": str(Path(propia).expanduser())}
        if _android():
            base = paths.sub("efesto")
            return {"HERRERO_DATOS": str(base / "datos"), "HERRERO_MODELOS": str(base / "modelos"),
                    "HOME": str(base), "XDG_DATA_HOME": str(base)}
        return {}

    def datos(self) -> str:
        """Carpeta de datos que usa Efesto (la de su app salvo efesto.datos o Android)."""
        e = self._entorno_datos()
        if "HERRERO_DATOS" in e:
            return e["HERRERO_DATOS"]
        if WINDOWS:
            return str(Path(os.environ.get("APPDATA", ".")) / "es.herrero" / "herrero" / "datos")
        if sys.platform == "darwin":
            return str(Path.home() / "Library" / "Application Support" / "es.herrero.herrero" / "datos")
        xdg = os.environ.get("XDG_DATA_HOME", "")
        base = Path(xdg) if xdg.startswith("/") else Path.home() / ".local" / "share"
        return str(base / "es.herrero.herrero" / "datos")

    # ------------------------------------------------------------ arrancar y parar
    def arrancar(self, espera: float = 25.0) -> None:
        with self._lock:
            if self.en_marcha():
                return
            orden = self.lanzador()
            if orden is None:
                raise EfestoError("Efesto no viene en este paquete: se usa el motor clásico de Herrero", 503)
            self.puerto = int(self._cfg("puerto", 0) or 0) or _puerto_libre()
            self.clave = secrets.token_urlsafe(18)
            args = list(orden)
            fin = self.ia() if callable(self.ia) else None
            if fin and fin[0]:
                # endpoint compatible con OpenAI (la FreeLLMAPI de Agente IA): Efesto lo guarda en sus ajustes
                args += ["--endpoint", fin[0]] + (["--api-key", fin[1]] if fin[1] else []) + \
                        (["--modelo", fin[2]] if len(fin) > 2 and fin[2] else [])
            else:
                args += ["--sin-ia"]
            args += ["--servidor", "--escuchar", "127.0.0.1", "--puerto", str(self.puerto), "--clave", self.clave]
            env = {**os.environ, "HERRERO_CLAVE": self.clave,
                   # tui.json propio: el endpoint que se le pasa no cambia el de un Efesto instalado aparte
                   "HERRERO_CONFIG": str(paths.sub("efesto"))}
            env.update(self._entorno_datos())
            env.pop("HERRERO_FREELLMAPI", None)
            self._log_f = open(paths.logs_dir() / "efesto.log", "wb")  # noqa: SIM115 - se cierra al parar
            flags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if WINDOWS else 0
            # en Android el directorio de trabajo lleva assets/fonts (Roboto para los PDF)
            exe_dir = paths.sub("efesto") if orden[-1].endswith(ANDROID_AOT) else Path(orden[-1]).parent
            self._proc = subprocess.Popen(args, cwd=str(exe_dir), env=env, stdout=self._log_f,
                                          stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, creationflags=flags,
                                          start_new_session=not WINDOWS)
            L.info("Efesto arrancado (pid %s) en 127.0.0.1:%s", self._proc.pid, self.puerto)
            fin_t = time.time() + espera
            while time.time() < fin_t:
                if self._proc.poll() is not None:
                    self._error = f"Efesto se ha cerrado al arrancar (código {self._proc.returncode}): " + self._cola_log()
                    self._proc = None
                    raise EfestoError(self._error, 503)
                try:
                    self._pedir("GET", "estado", timeout=2)
                    self._error = ""
                    return
                except (OSError, EfestoError):
                    time.sleep(0.15)
            self._error = "Efesto no contesta: " + self._cola_log()
            raise EfestoError(self._error, 504)

    def _cola_log(self) -> str:
        try:
            return (paths.logs_dir() / "efesto.log").read_text(encoding="utf-8", errors="replace")[-400:].strip()
        except OSError:
            return ""

    def parar(self) -> None:
        with self._lock:
            p, self._proc = self._proc, None
            if p is not None and p.poll() is None:
                p.terminate()
                try:
                    p.wait(5)
                except subprocess.TimeoutExpired:
                    p.kill()
            if self._log_f:
                self._log_f.close()
                self._log_f = None

    def reiniciar(self) -> None:
        """Tras cambiar el endpoint de IA: Efesto lo lee al arrancar."""
        self.parar()

    # ------------------------------------------------------------ peticiones
    def _pedir(self, metodo: str, ruta: str, cuerpo=None, timeout: float = 240.0, crudo: bool = False):
        url = f"http://127.0.0.1:{self.puerto}/api/{ruta.lstrip('/')}"
        datos = json.dumps(cuerpo).encode() if cuerpo is not None else None
        req = urllib.request.Request(url, data=datos, method=metodo,
                                     headers={"Authorization": f"Bearer {self.clave}",
                                              "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=timeout) as r:  # noqa: S310 - solo 127.0.0.1
                cuerpo_r = r.read()
                if crudo:
                    return cuerpo_r, r.headers.get("Content-Type", "application/octet-stream"), \
                        r.headers.get("Content-Disposition", "")
                return json.loads(cuerpo_r or b"{}")
        except urllib.error.HTTPError as e:
            try:
                msg = json.loads(e.read() or b"{}").get("error") or str(e)
            except ValueError:
                msg = str(e)
            raise EfestoError(msg, e.code) from e

    def pedir(self, metodo: str, ruta: str, cuerpo=None, timeout: float = 240.0, crudo: bool = False):
        """Peticion a la API de Efesto; lo arranca si hace falta y lo vuelve a arrancar una vez si se cayo."""
        for intento in (1, 2):
            if not self.en_marcha():
                self.arrancar()
            try:
                return self._pedir(metodo, ruta, cuerpo, timeout, crudo)
            except EfestoError:
                raise
            except OSError as e:
                if intento == 2 or self.en_marcha():
                    raise EfestoError(f"Efesto no responde: {e}", 502) from e
        raise EfestoError("Efesto no responde", 502)

    # ------------------------------------------------------------ lo que usan la pestana y el agente
    def estado(self) -> dict:
        r = {"instalado": self.instalado(), "en_marcha": self.en_marcha(), "app": bool(self.app()),
             "origen": ORIGEN, "version": self.version().get("version", ""), "error": self._error,
             "datos": self.datos()}
        if r["instalado"]:
            try:
                r["servidor"] = self.pedir("GET", "estado", timeout=20)
                r["en_marcha"] = True
                r["version"] = r["servidor"].get("version") or r["version"]
            except EfestoError as e:
                r["error"] = str(e)
        return r

    def calcular(self, texto: str, ia: bool = False, tipologia: str = "", cambios: dict | None = None,
                 sesion: str = "") -> dict:
        cuerpo: dict = {"ia": bool(ia)}
        if sesion:
            cuerpo["id"] = sesion
        else:
            cuerpo["texto"] = texto
        if tipologia:
            cuerpo["tipologia"] = tipologia
        if cambios:
            cuerpo["cambios"] = cambios
        return self.pedir("POST", "calcular", cuerpo)

    def guardar_ficheros(self, r: dict, carpeta: Path, nombres=("proyecto.pdf", "planos-a3.pdf", "planos.dxf",
                                                               "modelo.dae", "render.png", "despiece.csv",
                                                               "presupuesto.csv", "memoria.md")) -> dict:
        """Copia los entregables de un calculo a una carpeta de outputs (para el agente y el chat)."""
        carpeta.mkdir(parents=True, exist_ok=True)
        hechos = {}
        for f in r.get("ficheros", []):
            if f["nombre"] not in nombres:
                continue
            datos, _, _ = self.pedir("GET", f"ficheros/{r['id']}/{f['nombre']}", crudo=True)
            (carpeta / f["nombre"]).write_bytes(datos)
            hechos[f["nombre"]] = f["etiqueta"]
        (carpeta / "efesto.json").write_text(json.dumps(r, ensure_ascii=False, indent=1), encoding="utf-8")
        return hechos

    def abrir_app(self) -> dict:
        app = self.app()
        if not app:
            raise EfestoError("La app completa de Efesto no viene en este paquete", 404)
        env = {**os.environ, **self._entorno_datos()}
        flags = getattr(subprocess, "DETACHED_PROCESS", 0) if WINDOWS else 0
        p = subprocess.Popen([str(app)], cwd=str(app.parent), env=env, stdin=subprocess.DEVNULL,
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=flags,
                             start_new_session=not WINDOWS)
        return {"ok": True, "pid": p.pid}


def _enlazar_android(libs: Path, base: Path) -> None:
    """Android: glibc y las fuentes van en la APK como libefesto-glibc-<nombre>.so y libefesto-font-<nombre>.so; el
    programa las pide por su nombre real (libc.so.6, assets/fonts/Roboto-Regular.ttf), asi que se enlazan con ese
    nombre en la carpeta de datos (una vez; se rehacen si cambia la APK)."""
    for patron, destino in (("libefesto-glibc-", base / "glibc"), ("libefesto-font-", base / "assets" / "fonts")):
        destino.mkdir(parents=True, exist_ok=True)
        for f in libs.glob(patron + "*.so"):
            real = f.name[len(patron):-len(".so")]
            enlace = destino / real
            try:
                if enlace.is_symlink() and os.readlink(enlace) == str(f):
                    continue
                if enlace.exists() or enlace.is_symlink():
                    enlace.unlink()
                enlace.symlink_to(f)
            except OSError as e:
                L.warning("No se pudo enlazar %s: %s", real, e)


def resumen(r: dict) -> str:
    """Texto corto de un calculo de Efesto para el agente."""
    res = r.get("resultado") or {}
    s = res.get("resumen", {})
    pres = res.get("presupuesto", {})
    lineas = [f"{s.get('tipologia', '')}: {s.get('medidas', '')}, acero {s.get('acero', '')}, {s.get('acabado', '')}"
              + (f", cubierta {s['cubierta']}" if s.get("cubierta") else ""),
              f"Acero {s.get('acero_kg', 0):.0f} kg ({s.get('ratio', '')}); perfiles {s.get('perfiles_kg', 0):.0f} kg, "
              f"chapas {s.get('chapas_kg', 0):.0f} kg; soldadura {s.get('soldadura_m', 0):.1f} m; "
              f"aprovechamiento maximo {100 * (s.get('eta_max') or 0):.0f} %"]
    for c in res.get("comprobaciones", [])[:12]:
        lineas.append(f"- {c['elemento']}: {c['descripcion']} -> {100 * c['eta']:.0f} %{'' if c['ok'] else ' NO CUMPLE'}")
    if pres:
        lineas.append(f"Presupuesto: total {pres.get('total', 0):.2f} EUR con IVA"
                      + (f" ({pres['sin_precio']} partidas sin precio en la base de precios)" if pres.get("sin_precio") else ""))
    for a in res.get("avisos", [])[:6]:
        lineas.append(f"Aviso: {a}")
    return "\n".join(lineas)
