"""Efesto (proyecto Herrero) en la pestana HERRERO: arranque del servidor nativo, API, herramienta del agente y
lanzador de Android. Se prueba con un Efesto falso en Python que contesta como `herrero-tui --servidor` (el de verdad
lo arranca la prueba de humo de los instaladores y packaging/fetch_efesto.py --smoke)."""
import json
import sys
import textwrap
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

FALSO = textwrap.dedent(r'''
    import json, sys
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
    a = sys.argv
    puerto, clave = int(a[a.index("--puerto") + 1]), a[a.index("--clave") + 1]
    open(sys.argv[1], "w").write(json.dumps(a[2:]))
    FICHA = [{"campo": "length", "etiqueta": "Largo", "valor": "30,00 m", "origen": "de tu texto"}]
    RES = {"resumen": {"tipologia": "Nave / pórticos a dos aguas", "medidas": "largo 30,00 m", "acero": "S275JR",
                       "acabado": "pintado", "cubierta": "panel sándwich", "acero_kg": 17473.7, "ratio": "38,8 kg/m²",
                       "perfiles_kg": 16124.0, "chapas_kg": 1349.0, "soldadura_m": 171.6, "eta_max": 0.897},
           "comprobaciones": [{"elemento": "Dintel IPE 360", "descripcion": "Flexión", "eta": 0.9, "ok": True}],
           "despiece": [{"marca": "P1", "descripcion": "Pilar", "perfil": "IPE 360", "longitud_mm": 6000, "ud": 12,
                         "corte": "", "kg": 4100.0}],
           "soldaduras": [{"union": "Pilar-placa", "garganta_mm": 6, "uniones": 12, "total_m": 20.0}],
           "presupuesto": {"lineas": [], "total": 0.0, "sin_precio": 21}, "avisos": ["Orientativo"]}
    class H(BaseHTTPRequestHandler):
        def log_message(self, *x): pass
        def _j(self, cod, d):
            b = json.dumps(d).encode(); self.send_response(cod); self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
        def _ok(self):
            if self.headers.get("Authorization") != "Bearer " + clave:
                self._j(401, {"error": "Falta la clave del servidor"}); return False
            return True
        def do_GET(self):
            if not self._ok(): return
            if self.path == "/api/estado":
                return self._j(200, {"version": "4.4.0", "ia": {"activa": False, "endpoint": "desactivado"}})
            if self.path.startswith("/api/ficheros/"):
                b = b"%PDF-1.4 falso"; self.send_response(200); self.send_header("Content-Type", "application/pdf")
                self.send_header("Content-Disposition", 'inline; filename="nave_proyecto.pdf"')
                self.send_header("Content-Length", str(len(b))); self.end_headers(); return self.wfile.write(b)
            if self.path == "/api/proyectos":
                return self._j(200, {"proyectos": []})
            if self.path.startswith("/api/catalogo"):
                return self._j(200, {"series": [{"serie": "HEA", "perfiles": [], "total": 1}]})
            self._j(404, {"error": "Ruta desconocida"})
        def do_POST(self):
            if not self._ok(): return
            n = int(self.headers.get("Content-Length") or 0); b = json.loads(self.rfile.read(n) or b"{}")
            base = {"id": "s1", "texto": b.get("texto", ""), "tipologia": b.get("tipologia") or "nave",
                    "tipologia_texto": "Nave", "tipologia_origen": "de tu texto", "tipologias": [], "alternativas": [],
                    "ficha": FICHA, "editables": [], "notas": [], "ia": [], "recibido": b}
            if self.path == "/api/entender":
                return self._j(200, base)
            if self.path == "/api/calcular":
                fich = [{"nombre": n, "etiqueta": n, "url": "/api/ficheros/s1/" + n}
                        for n in ("proyecto.pdf", "render.png", "planos.dxf", "corte.txt")]
                return self._j(200, {**base, "resultado": RES, "ficheros": fich})
            self._j(404, {"error": "Ruta desconocida"})
    ThreadingHTTPServer(("127.0.0.1", puerto), H).serve_forever()
''')


@pytest.fixture
def efesto_falso(tmp_path, monkeypatch):
    """Efesto incluido = un servidor falso; devuelve el fichero donde deja los argumentos con que se lanzo."""
    from nexus import efesto
    monkeypatch.delenv("NEXUS_SIN_EFESTO", raising=False)
    script = tmp_path / "efesto_falso.py"
    script.write_text(FALSO, encoding="utf-8")
    args = tmp_path / "args.json"
    monkeypatch.setattr(efesto.Efesto, "lanzador", lambda self: [sys.executable, str(script), str(args)])
    return args


def test_sin_efesto_en_el_paquete(data_dir, monkeypatch):
    from nexus import efesto
    monkeypatch.delenv("NEXUS_SIN_EFESTO", raising=False)
    monkeypatch.setattr(efesto, "BUNDLED", data_dir / "no-hay")
    ef = efesto.Efesto(None)
    assert not ef.instalado() and ef.app() is None
    with pytest.raises(efesto.EfestoError) as e:
        ef.arrancar()
    assert e.value.estado == 503
    assert ef.estado()["instalado"] is False


def test_incluido_y_app(tmp_path, monkeypatch):
    from nexus import efesto
    monkeypatch.delenv("NEXUS_SIN_EFESTO", raising=False)
    raiz = tmp_path / "efesto"
    raiz.mkdir()
    (raiz / efesto.TUI).write_bytes(b"#!/bin/sh\n")
    (raiz / efesto.APP).write_bytes(b"")
    (raiz / "efesto.json").write_text('{"version": "4.4.0", "app": true}')
    ef = efesto.Efesto(None, raiz=raiz)
    assert ef.instalado() and ef.lanzador()[0].endswith(efesto.TUI) and ef.app() == raiz / efesto.APP
    assert ef.version()["version"] == "4.4.0"
    monkeypatch.setenv("NEXUS_SIN_EFESTO", "1")
    assert not ef.instalado()


def test_lanzador_android(tmp_path, monkeypatch, data_dir):
    """En la APK: cargador de glibc + dartaotruntime + snapshot, y glibc y fuentes enlazadas con su nombre real."""
    from nexus import efesto
    libs = tmp_path / "lib"
    libs.mkdir()
    for n in ("libefesto-ld.so", "libefesto-run.so", "libefesto-aot.so", "libefesto-glibc-libc.so.6.so",
              "libefesto-font-Roboto-Regular.ttf.so"):
        (libs / n).write_bytes(b"x")
    monkeypatch.setenv("NEXUS_NATIVE_LIB_DIR", str(libs))
    orden = efesto.Efesto(None).lanzador()
    assert orden[0].endswith("libefesto-ld.so") and orden[1] == "--library-path"
    assert orden[3].endswith("libefesto-run.so") and orden[4].endswith("libefesto-aot.so")
    if sys.platform != "win32":
        assert (data_dir / "efesto" / "glibc" / "libc.so.6").resolve() == (libs / "libefesto-glibc-libc.so.6.so").resolve()
        assert (data_dir / "efesto" / "assets" / "fonts" / "Roboto-Regular.ttf").is_symlink()


def test_api_de_la_pestana(services, efesto_falso):
    from nexus.server.app import create_app
    services.config.set("freellmapi.clave", "freellmapi-abc")
    with TestClient(create_app(services)) as c:
        st = c.get("/api/herrero/efesto").json()
        assert st["instalado"] and st["en_marcha"] and st["version"] == "4.4.0" and not st["error"]
        args = json.loads(efesto_falso.read_text())
        # escucha solo en el equipo, con clave, y con la FreeLLMAPI de Agente IA como endpoint de IA
        assert args[args.index("--escuchar") + 1] == "127.0.0.1" and "--clave" in args
        assert args[args.index("--endpoint") + 1].endswith("/v1") and args[args.index("--api-key") + 1] == "freellmapi-abc"
        assert c.post("/api/herrero/efesto/entender", json={"texto": ""}).status_code == 400
        f = c.post("/api/herrero/efesto/entender", json={"texto": "nave de 30 x 15"}).json()
        assert f["tipologia"] == "nave"
        r = c.post("/api/herrero/efesto/calcular", json={"id": f["id"], "cambios": {"height": 7}, "tipologia": "nave",
                                                        "otra": 1}).json()
        assert r["recibido"] == {"id": "s1", "cambios": {"height": 7}, "tipologia": "nave"}
        url = next(x["url"] for x in r["ficheros"] if x["nombre"] == "proyecto.pdf")
        assert url == "/api/herrero/efesto/ficheros/s1/proyecto.pdf"
        pdf = c.get(url)
        assert pdf.status_code == 200 and pdf.content.startswith(b"%PDF") and pdf.headers["content-type"] == "application/pdf"
        assert c.get("/api/herrero/efesto/proyectos").json() == {"proyectos": []}
        assert c.get("/api/herrero/efesto/catalogo?q=HEA").json()["series"][0]["serie"] == "HEA"
        assert c.delete("/api/herrero/efesto/proyectos/x").status_code == 403      # solo administradores
        assert c.post("/api/herrero/efesto/abrir-app").status_code == 404           # el falso no trae la app
    services.efesto.parar()
    assert not services.efesto.en_marcha()


def test_herramienta_del_agente_usa_efesto(services, efesto_falso, data_dir):
    from nexus.tools.base import ToolContext
    out = services.supervisor.execute("herrero_proyecto", {"encargo": "nave de 30 x 15 en Vitoria", "acero": "S355",
                                                           "alto": 6, "tipo": "porche"},
                                      ToolContext(services=services, agent="herrero"))
    try:
        assert out["motor"].startswith("Efesto") and "17474 kg" in out["resumen"] and "Dintel IPE 360" in out["resumen"]
        assert out["ficheros"]["proyecto.pdf"].startswith("/outputs/herrero/efesto-")
        carpeta = data_dir / "outputs" / "herrero" / out["id"]
        assert (carpeta / "proyecto.pdf").read_bytes().startswith(b"%PDF") and (carpeta / "efesto.json").exists()
        rec = json.loads((carpeta / "efesto.json").read_text(encoding="utf-8"))["recibido"]
        assert rec["cambios"] == {"height": 6.0, "grade": "S355J2"} and rec["tipologia"] == "marquesina"
        # motor clasico a peticion
        cl = services.supervisor.execute("herrero_proyecto", {"encargo": "escalera de 2,5 m", "imagen_ia": False,
                                                              "motor": "clasico"},
                                         ToolContext(services=services, agent="herrero"))
        assert "Escalera" in cl["resumen"] and cl["ficheros"]["pdf"].endswith("proyecto.pdf")
    finally:
        services.efesto.parar()


def test_resumen():
    from nexus.efesto import resumen
    r = {"resultado": {"resumen": {"tipologia": "Cancela", "medidas": "3 m", "acero": "S355J2", "acabado": "lacado",
                                   "acero_kg": 126, "eta_max": 0.84},
                       "comprobaciones": [{"elemento": "Placa", "descripcion": "Pernos", "eta": 1.2, "ok": False}],
                       "presupuesto": {"total": 0, "sin_precio": 14}, "avisos": ["Sin hueco libre"]}}
    t = resumen(r)
    assert "Cancela" in t and "NO CUMPLE" in t and "14 partidas sin precio" in t and "Aviso: Sin hueco libre" in t


def test_empaquetado_efesto():
    """fetch_efesto.py cubre todos los destinos de escritorio y Android, y build.py y las APK lo llevan."""
    raiz = Path(__file__).resolve().parents[1]
    sys.path.insert(0, str(raiz / "packaging"))
    import fetch_efesto
    assert {"windows-x64", "windows-arm64", "linux-x86_64", "linux-aarch64", "macos-arm64", "macos-x86_64",
            "android-arm64"} == set(fetch_efesto.DESTINOS)
    assert '("efesto", "Efesto")' in (raiz / "packaging" / "build.py").read_text(encoding="utf-8")
    for f in ("build_apk_autonomo.py", "build_apk_kotlin.py"):
        assert "efesto_native()" in (raiz / "packaging" / f).read_text(encoding="utf-8")
    kt = (raiz / "android-kotlin" / "src" / "ai" / "agente" / "ia" / "nucleo" / "Efesto.kt").read_text(encoding="utf-8")
    for n in ("libefesto-ld.so", "libefesto-run.so", "libefesto-aot.so", "/api/herrero/efesto/calcular", "herrero_proyecto"):
        assert n in kt
