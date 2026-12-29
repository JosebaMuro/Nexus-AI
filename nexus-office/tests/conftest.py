import os
import sys
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))


@pytest.fixture(autouse=True)
def data_dir(tmp_path, monkeypatch):
    """Cada test usa un directorio de datos aislado."""
    monkeypatch.setenv("NEXUS_DATA_DIR", str(tmp_path / "data"))
    monkeypatch.setenv("NEXUS_NO_KNOWLEDGE_PACKS", "1")   # el manual de GIMP se prueba en test_gimp.py
    monkeypatch.setenv("NEXUS_BOLSA_OFFLINE", "1")         # la mesa no pide cotizaciones reales en las pruebas
    monkeypatch.setenv("NEXUS_SIN_MUNDO", "1")             # las fuentes de Mundo no salen a la red en las pruebas
    monkeypatch.setenv("NEXUS_SIN_EFESTO", "1")            # motor clasico de Herrero salvo en test_efesto.py
    monkeypatch.setenv("NEXUS_AVATARES_FONDO", "0")        # los avatares no se preparan en un hilo aparte
    from nexus import config
    config.reset_config()
    yield tmp_path / "data"
    config.reset_config()


@pytest.fixture
def services(data_dir):
    from nexus.core import Services
    s = Services(detect_hardware=False)
    yield s
    s.monitor.stop()
    s.db.close()
