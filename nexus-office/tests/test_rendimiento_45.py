"""Agente IA 4.5.0: optimizaciones de rendimiento (YAML con cache, clientes HTTP persistentes, SQLite, oficina)."""
import http.server
import math
import os
import random
import statistics
import threading
import time

from nexus import httpcomun, office, yamlio


def test_yaml_cache_se_invalida_al_cambiar_el_fichero(tmp_path):
    f = tmp_path / "a.yaml"
    f.write_text("id: uno\nlista: [1, 2]\n", encoding="utf-8")
    a = yamlio.cargar_fichero(f)
    assert a == {"id": "uno", "lista": [1, 2]}
    assert yamlio.cargar_fichero(f) is a                       # segunda lectura: de la cache
    f.write_text("id: dos\nlista: [1, 2, 3]\n", encoding="utf-8")
    os.utime(f, ns=(time.time_ns() + 10**9, time.time_ns() + 10**9))
    assert yamlio.cargar_fichero(f)["id"] == "dos"
    assert yamlio.cargar_fichero(f, cache=False) is not yamlio.cargar_fichero(f)
    assert yamlio.cargar("- a\n- b\n") == ["a", "b"]
    assert yamlio.cargar_todos("a: 1\n---\nb: 2\n") == [{"a": 1}, {"b": 2}]


def test_lista_de_perfiles_rapida_y_sin_mutar_la_cache(services):
    o = office.Office(services.config)
    o.list()
    t = time.perf_counter()
    perfiles = o.list()
    assert time.perf_counter() - t < 1.0, "la lista de perfiles no debe releer los YAML en cada perfil"
    assert len(perfiles) >= 10
    # aplicar un perfil copia los datos del catalogo: la cache queda intacta
    antes = {k: dict(v) for k, v in office.catalog().items()}
    o.apply("herreria")
    assert office.catalog() == antes


def test_cliente_http_compartido_y_sin_proxy_en_local(monkeypatch):
    monkeypatch.setenv("HTTP_PROXY", "http://127.0.0.1:9")   # un proxy roto no debe afectar a lo local
    httpcomun.cerrar()

    class H(http.server.BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def do_GET(self):  # noqa: N802
            cuerpo = b"ok"
            self.send_response(200)
            self.send_header("Content-Length", str(len(cuerpo)))
            self.end_headers()
            self.wfile.write(cuerpo)

        def log_message(self, *a):
            pass

    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    try:
        url = f"http://127.0.0.1:{srv.server_address[1]}/"
        assert httpcomun.es_local(url) and not httpcomun.es_local("https://api.example.com/v1")
        c = httpcomun.cliente(url)
        assert c is httpcomun.cliente(url) and c is not httpcomun.cliente("https://api.example.com")
        for _ in range(5):
            assert c.get(url, timeout=5).text == "ok"
    finally:
        srv.shutdown()
        httpcomun.cerrar()
    assert httpcomun.cliente("http://localhost:1") is not c          # se recrea tras cerrar


def test_sqlite_con_pragmas_de_rendimiento(services):
    db = services.db
    assert db.one("PRAGMA journal_mode")["journal_mode"] == "wal"
    assert db.one("PRAGMA temp_store")["temp_store"] == 2           # MEMORY
    assert db.one("PRAGMA cache_size")["cache_size"] == -16000
    assert db.one("PRAGMA busy_timeout")["timeout"] == 5000


def test_desviacion_tipica_rapida_igual_que_statistics():
    from nexus.office import bolsa_analisis, bolsa_lab
    random.seed(3)
    serie = [100 + random.gauss(0, 2) for _ in range(500)]
    for f in (bolsa_lab._pstdev, bolsa_analisis._pstdev):
        assert math.isclose(f(serie), statistics.pstdev(serie), rel_tol=1e-12)
        assert f([5.0]) == 0.0
    precios = [100 * math.exp(0.001 * i + 0.02 * math.sin(i / 3)) for i in range(400)]
    t = time.perf_counter()
    bolsa_lab.senales_precios(precios)
    assert time.perf_counter() - t < 0.5
