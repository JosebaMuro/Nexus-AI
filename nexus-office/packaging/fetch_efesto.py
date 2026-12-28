"""Efesto (la ultima version del proyecto Herrero) para los paquetes offline de Agente IA (bundled/runtimes/efesto).

Efesto (https://github.com/josebamuro/herrero) es la oficina tecnica de estructuras metalicas de Joseba en Dart. La
pestana HERRERO arranca su servidor nativo (`herrero-tui --servidor`, ver nexus/efesto.py) y, en Windows y Linux,
abre su app completa (editor grafico, importar planos y facturas, base de precios, foto con IA).

    python packaging/fetch_efesto.py --target linux-x86_64 [--ref v4.4.0-f] [--smoke]
    python packaging/fetch_efesto.py --target all
    python packaging/fetch_efesto.py --target macos-arm64 --compilar      # en un Mac (CI: macos-15)
    python packaging/fetch_efesto.py --target android-arm64               # desde Linux x86_64

De donde sale cada destino:
    windows-x64 / -arm64   Efesto-windows-portable.zip de la Release de Efesto (app + herrero-tui.exe; en ARM64 va
                           por la emulacion x64 de Windows)
    linux-x86_64           Efesto-linux-x64.tar.gz (app GTK + herrero-tui)
    linux-aarch64          Efesto-linux-arm64.deb (/opt/herrero)
    macos-*                no hay app de Efesto para macOS: se compila herrero-tui del codigo de la misma version con
                           el SDK de Dart (tiene que ser en un Mac de esa arquitectura)
    android-arm64          snapshot AOT de herrero-tui compilado para Linux ARM64, dartaotruntime del SDK de Dart y la
                           glibc de Termux (termux-glibc) para ARM64, todo con nombres lib*.so para las bibliotecas nativas de la APK:
                           nexus/efesto.py lo lanza con el cargador de glibc (ld.so dartaotruntime snapshot), sin Python
                           ni Flutter. Lo usan la APK autonoma y la app Kotlin.

La FreeLLMAPI que trae Efesto se quita (Agente IA lleva la suya y se la pasa como endpoint). Deja
.cache/desktop-runtimes/<destino>/efesto/ con efesto.json (version, ref, modo); lo copia build.py.
"""
from __future__ import annotations

import argparse
import io
import json
import os
import platform
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CACHE = ROOT / ".cache"
DESKTOP_RT = CACHE / "desktop-runtimes"
REPO = "josebamuro/herrero"
REF = os.environ.get("EFESTO_REF", "v4.4.0-f")
DART = os.environ.get("EFESTO_DART", "3.14.5")
# glibc para Android: la de Termux (termux-glibc, parcheada para el filtro seccomp y las rutas de Android)
GLIBC_REPO = os.environ.get("EFESTO_GLIBC_REPO", "https://packages.termux.dev/apt/termux-glibc")
GLIBC_LIBS = ["ld-linux-aarch64.so.1", "libc.so.6", "libm.so.6", "libdl.so.2", "libpthread.so.0", "librt.so.1",
              "libresolv.so.2", "libnss_files.so.2"]

DESTINOS = {
    "windows-x64": ("release", "Efesto-windows-portable.zip"),
    "windows-arm64": ("release", "Efesto-windows-portable.zip"),
    "linux-x86_64": ("release", "Efesto-linux-x64.tar.gz"),
    "linux-aarch64": ("release", "Efesto-linux-arm64.deb"),
    "macos-arm64": ("compilar", "macos-arm64"),
    "macos-x86_64": ("compilar", "macos-x64"),
    "android-arm64": ("android", "linux-arm64"),
}

# plataforma de Dart que compila cada destino de escritorio (dart compile exe no compila para otro sistema)
HOST = {"windows-x64": "windows-x64", "windows-arm64": "windows-x64", "linux-x86_64": "linux-x64",
        "linux-aarch64": "linux-arm64", "macos-arm64": "macos-arm64", "macos-x86_64": "macos-x64"}


def log(msg: str) -> None:
    print(f"[efesto] {msg}", flush=True)


def run(cmd: list[str], cwd: Path, env: dict | None = None) -> str:
    log("$ " + " ".join(cmd))
    p = subprocess.run(cmd, cwd=cwd, env={**os.environ, **(env or {})}, capture_output=True, text=True)
    if p.returncode:
        sys.stderr.write(p.stdout[-4000:] + p.stderr[-4000:])
        raise RuntimeError(f"fallo ({p.returncode}): {' '.join(cmd)}")
    return p.stdout


def _get(url: str, dest: Path, cabeceras: dict | None = None) -> Path:
    if not dest.exists():
        log(f"descargando {url}")
        dest.parent.mkdir(parents=True, exist_ok=True)
        tmp = dest.with_suffix(dest.suffix + ".part")
        req = urllib.request.Request(url, headers={"User-Agent": "agente-ia", **(cabeceras or {})})
        with urllib.request.urlopen(req, timeout=300) as r, open(tmp, "wb") as f:  # noqa: S310
            shutil.copyfileobj(r, f)
        tmp.rename(dest)
    return dest


def _asset(ref: str, nombre: str) -> Path:
    """Fichero de la Release de Efesto (REST de GitHub; con GH_TOKEN si lo hay)."""
    dest = CACHE / "efesto" / ref / nombre
    if dest.exists():
        return dest
    cab = {"Accept": "application/vnd.github+json"}
    tok = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if tok:
        cab["Authorization"] = f"Bearer {tok}"
    req = urllib.request.Request(f"https://api.github.com/repos/{REPO}/releases/tags/{ref}", headers=cab)
    with urllib.request.urlopen(req, timeout=60) as r:  # noqa: S310
        rel = json.load(r)
    a = next((x for x in rel["assets"] if x["name"] == nombre), None)
    if a is None:
        raise RuntimeError(f"la Release {ref} de Efesto no tiene {nombre}")
    return _get(a["url"], dest, {**cab, "Accept": "application/octet-stream"})


def _fuera_freellmapi(n: str) -> bool:
    return "/freellmapi/" in "/" + n or n.startswith("freellmapi/")


def _version_codigo(ref: str, fuente: Path | None) -> str:
    try:
        src = fuente or _fuente(ref)
        for linea in (src / "pubspec.yaml").read_text(encoding="utf-8").splitlines():
            if linea.startswith("version:"):
                return linea.split(":", 1)[1].strip().split("+")[0]
    except (OSError, RuntimeError):
        pass
    return ref.lstrip("v")


# ------------------------------------------------------------------ desde la Release
def desde_release(target: str, ref: str, dest: Path) -> None:
    nombre = DESTINOS[target][1]
    f = _asset(ref, nombre)
    if nombre.endswith(".zip"):
        with zipfile.ZipFile(f) as z:
            for m in z.infolist():
                if not m.is_dir() and not _fuera_freellmapi(m.filename):
                    z.extract(m, dest)
    elif nombre.endswith(".tar.gz"):
        with tarfile.open(f) as t:
            for m in t.getmembers():
                rel = m.name.split("/", 1)[1] if "/" in m.name else ""
                if not rel or _fuera_freellmapi(rel) or not (m.isfile() or m.issym()):
                    continue
                m.name = rel
                t.extract(m, dest, filter="tar") if sys.version_info >= (3, 12) else t.extract(m, dest)  # noqa: S202
    elif nombre.endswith(".deb"):
        datos = _deb_datos(f)
        with tarfile.open(fileobj=datos, mode="r|*") as t:
            for m in t:
                n = m.name.lstrip("./")
                if not n.startswith("opt/herrero/") or not (m.isfile() or m.issym()):
                    continue
                rel = n[len("opt/herrero/"):]
                if _fuera_freellmapi(rel):
                    continue
                m.name = rel
                t.extract(m, dest, filter="tar") if sys.version_info >= (3, 12) else t.extract(m, dest)  # noqa: S202
    tui = dest / ("herrero-tui.exe" if target.startswith("windows") else "herrero-tui")
    if not tui.exists():
        raise RuntimeError(f"{nombre} no trae herrero-tui")
    _fuentes(dest, ref)


def _deb_datos(f: Path) -> io.BytesIO:
    """data.tar.* de un .deb (ar), descomprimido (zstd, xz o gzip)."""
    b = f.read_bytes()
    assert b[:8] == b"!<arch>\n", "no es un .deb"
    i = 8
    while i < len(b):
        nombre = b[i:i + 16].decode().strip().rstrip("/")
        tam = int(b[i + 48:i + 58].decode().strip())
        cuerpo = b[i + 60:i + 60 + tam]
        i += 60 + tam + (tam & 1)
        if nombre.startswith("data.tar"):
            if nombre.endswith(".zst"):
                import zstandard  # pip install zstandard (solo para el .deb de ARM64)
                return io.BytesIO(zstandard.ZstdDecompressor().stream_reader(io.BytesIO(cuerpo)).read())
            if nombre.endswith(".xz"):
                import lzma
                return io.BytesIO(lzma.decompress(cuerpo))
            if nombre.endswith(".gz"):
                import gzip
                return io.BytesIO(gzip.decompress(cuerpo))
            return io.BytesIO(cuerpo)
    raise RuntimeError("el .deb no tiene data.tar")


def _fuentes(dest: Path, ref: str, fuente: Path | None = None) -> None:
    """Roboto para los PDF (sin ella Efesto cae a Helvetica y no puede escribir «…» ni «≤»)."""
    if (dest / "data" / "flutter_assets" / "assets" / "fonts" / "Roboto-Regular.ttf").exists():
        return
    src = (fuente or _fuente(ref)) / "assets" / "fonts"
    (dest / "fonts").mkdir(parents=True, exist_ok=True)
    for n in ("Roboto-Regular.ttf", "Roboto-Bold.ttf"):
        shutil.copy2(src / n, dest / "fonts" / n)


# ------------------------------------------------------------------ compilar del codigo
def _fuente(ref: str) -> Path:
    """Codigo de Efesto en esa version (tarball de GitHub, una vez)."""
    d = CACHE / "efesto" / ref / "src"
    if (d / "pubspec.yaml").exists():
        return d
    tgz = _get(f"https://codeload.github.com/{REPO}/tar.gz/{ref}", CACHE / "efesto" / ref / "src.tar.gz")
    tmp = Path(tempfile.mkdtemp(dir=CACHE / "efesto" / ref))
    with tarfile.open(tgz) as t:
        t.extractall(tmp, filter="data") if sys.version_info >= (3, 12) else t.extractall(tmp)  # noqa: S202
    raiz = next(tmp.iterdir())
    shutil.rmtree(d, ignore_errors=True)
    raiz.rename(d)
    shutil.rmtree(tmp, ignore_errors=True)
    return d


def _dart_host() -> str:
    so = {"linux": "linux", "darwin": "macos", "win32": "windows"}[sys.platform]
    m = platform.machine().lower()
    return f"{so}-{'arm64' if m in ('arm64', 'aarch64') else 'x64'}"


def _sdk(nombre: str) -> Path:
    """SDK de Dart (o solo dartaotruntime de otra plataforma): dartsdk-<nombre>-release.zip."""
    d = CACHE / "dart" / f"{DART}-{nombre}"
    if (d / "dart-sdk" / "bin").exists():
        return d / "dart-sdk"
    z = _get(f"https://storage.googleapis.com/dart-archive/channels/stable/release/{DART}/sdk/"
             f"dartsdk-{nombre}-release.zip", CACHE / "dart" / f"dartsdk-{DART}-{nombre}.zip")
    with zipfile.ZipFile(z) as zz:
        zz.extractall(d)
    for f in (d / "dart-sdk" / "bin").rglob("*"):
        if f.is_file() and os.name != "nt":
            f.chmod(0o755)
    return d / "dart-sdk"


def _ver_lock(src: Path, paquete: str) -> str:
    import re
    txt = (src / "pubspec.lock").read_text(encoding="utf-8")
    m = re.search(r"\n  " + re.escape(paquete) + r':\n(?:    .*\n)*?    version: "([^"]+)"', txt)
    return m.group(1) if m else "any"


def _paquete(src: Path) -> Path:
    """Paquete minimo con lib/ y bin/ de Efesto y solo lo que usa la TUI (como scripts/build_tui.sh de Efesto, pero
    sin Flutter: onnxruntime se baja de pub.dev y se le quita el import de Flutter)."""
    w = Path(tempfile.mkdtemp(prefix="efesto-pkg-", dir=CACHE))
    shutil.copytree(src / "lib", w / "lib")
    shutil.copytree(src / "bin", w / "bin")
    v = _ver_lock(src, "onnxruntime")
    tgz = _get(f"https://pub.dev/api/archives/onnxruntime-{v}.tar.gz", CACHE / "efesto" / f"onnxruntime-{v}.tar.gz")
    ort = w / "onnxruntime"
    with tarfile.open(tgz) as t:
        t.extractall(ort, filter="data") if sys.version_info >= (3, 12) else t.extractall(ort)  # noqa: S202
    ses = ort / "lib" / "src" / "ort_session.dart"
    ses.write_text(ses.read_text(encoding="utf-8").replace("import 'package:flutter/services.dart';",
                                                            "import 'dart:typed_data';"), encoding="utf-8")
    (ort / "pubspec.yaml").write_text(f"name: onnxruntime\nversion: {v}\nenvironment:\n  sdk: '>=2.17.0 <4.0.0'\n"
                                      f"dependencies:\n  ffi: {_ver_lock(src, 'ffi')}\n", encoding="utf-8")
    sdk_req = next((ln.split(":", 1)[1].strip() for ln in (src / "pubspec.yaml").read_text(encoding="utf-8").splitlines()
                    if ln.startswith("  sdk:")), "^3.0.0")
    deps = "".join(f"  {p}: {_ver_lock(src, p)}\n" for p in ("ffi", "http", "crypto", "archive", "pdf", "vector_math"))
    (w / "pubspec.yaml").write_text(f"name: herrero\npublish_to: none\nenvironment:\n  sdk: {sdk_req}\ndependencies:\n"
                                    f"  onnxruntime:\n    path: onnxruntime\n{deps}", encoding="utf-8")
    return w


def compilar(target: str, ref: str, dest: Path, fuente: Path | None = None) -> None:
    """herrero-tui nativo de la plataforma que compila (macOS) o snapshot AOT para Linux ARM64 (Android)."""
    src = fuente or _fuente(ref)
    sdk = _sdk(_dart_host())
    dart = str(sdk / "bin" / ("dart.exe" if os.name == "nt" else "dart"))
    w = _paquete(src)
    try:
        run([dart, "pub", "get"], w)
        dest.mkdir(parents=True, exist_ok=True)
        if target == "android-arm64":
            run([dart, "compile", "aot-snapshot", "--target-os", "linux", "--target-arch", "arm64",
                 "bin/herrero_tui.dart", "-o", str(dest / "libefesto-aot.so")], w)
            run_arm = _sdk("linux-arm64") / "bin" / "dartaotruntime"
            shutil.copy2(run_arm, dest / "libefesto-run.so")
        else:
            esperado = HOST[target]
            if _dart_host() != esperado:
                raise RuntimeError(f"{target}: hay que compilar en un {esperado} (este es {_dart_host()})")
            exe = "herrero-tui.exe" if target.startswith("windows") else "herrero-tui"
            run([dart, "compile", "exe", "bin/herrero_tui.dart", "-o", str(dest / exe)], w)
    finally:
        shutil.rmtree(w, ignore_errors=True)
    if target == "android-arm64":
        for n in ("Roboto-Regular.ttf", "Roboto-Bold.ttf"):
            shutil.copy2(src / "assets" / "fonts" / n, dest / f"libefesto-font-{n}.so")
    else:
        _fuentes(dest, ref, src)


def glibc_android(dest: Path) -> None:
    """glibc de Termux para ARM64 con nombres lib*.so: libefesto-ld.so (cargador) y libefesto-glibc-<nombre>.so."""
    import hashlib
    import re
    idx = CACHE / "efesto" / "termux-glibc-Packages"
    if not idx.exists():
        _get(f"{GLIBC_REPO}/dists/glibc/stable/binary-aarch64/Packages", idx)
    bloque = next((b for b in idx.read_text(encoding="utf-8").split("\n\n") if re.search(r"^Package: glibc$", b, re.M)), "")
    fichero = re.search(r"^Filename: (.+)$", bloque, re.M)
    sha = re.search(r"^SHA256: (\w+)$", bloque, re.M)
    if not fichero:
        raise RuntimeError(f"no encuentro el paquete glibc en {GLIBC_REPO}")
    deb = _get(f"{GLIBC_REPO}/{fichero.group(1)}", CACHE / "efesto" / Path(fichero.group(1)).name)
    if sha and hashlib.sha256(deb.read_bytes()).hexdigest() != sha.group(1):
        deb.unlink()
        raise RuntimeError("SHA256 del paquete glibc de Termux no coincide")
    miembros, enlaces = {}, {}
    with tarfile.open(fileobj=_deb_datos(deb), mode="r|*") as t:
        for m in t:
            if "/glibc/lib/" not in m.name or "/" in m.name.split("/glibc/lib/", 1)[1]:
                continue
            base = m.name.rsplit("/", 1)[-1]
            if m.issym():
                enlaces[base] = m.linkname.rsplit("/", 1)[-1]
            elif m.isfile():
                miembros[base] = t.extractfile(m).read()
    for base in GLIBC_LIBS:
        real, saltos = base, 0
        while real not in miembros and real in enlaces and saltos < 5:
            real, saltos = enlaces[real], saltos + 1
        if real not in miembros:
            raise RuntimeError(f"el paquete glibc de Termux no trae {base}")
        nombre = "libefesto-ld.so" if base.startswith("ld-linux") else f"libefesto-glibc-{base}.so"
        (dest / nombre).write_bytes(miembros[real])
    log(f"glibc de Termux: {Path(fichero.group(1)).name} ({len(GLIBC_LIBS)} bibliotecas)")


# ------------------------------------------------------------------ comun
def instalar(target: str, ref: str, forzar_compilar: bool = False, fuente: Path | None = None) -> Path:
    modo = DESTINOS[target][0]
    dest = DESKTOP_RT / target / "efesto"
    shutil.rmtree(dest, ignore_errors=True)
    dest.mkdir(parents=True)
    if modo == "release" and not forzar_compilar:
        desde_release(target, ref, dest)
    elif modo == "android":
        compilar(target, ref, dest, fuente)
        glibc_android(dest)
    else:
        compilar(target, ref, dest, fuente)
    info = {"version": _version_codigo(ref, fuente), "ref": ref, "origen": f"https://github.com/{REPO}",
            "modo": "compilado" if modo != "release" or forzar_compilar else "release", "destino": target,
            "app": (dest / "herrero.exe").exists() or (dest / "herrero").exists(), "dart": DART}
    (dest / "efesto.json").write_text(json.dumps(info, indent=1), encoding="utf-8")
    mb = sum(f.stat().st_size for f in dest.rglob("*") if f.is_file()) >> 20
    log(f"{target}: Efesto {info['version']} ({info['modo']}{', con la app completa' if info['app'] else ''}) "
        f"en {dest} ({mb} MB)")
    return dest


def smoke(dest: Path) -> None:
    """Arranca el servidor incluido (destino de esta plataforma) y calcula una nave."""
    sys.path.insert(0, str(ROOT))
    os.environ.setdefault("NEXUS_DATA_DIR", tempfile.mkdtemp(prefix="nexus-ef-"))
    from nexus import efesto
    ef = efesto.Efesto(None, raiz=dest)
    t = time.time()
    try:
        r = ef.calcular("nave a dos aguas de 30 x 15 m, 6 m al alero, panel sándwich, en Vitoria")
        kg = r["resultado"]["resumen"]["acero_kg"]
        pdf, tipo, _ = ef.pedir("GET", f"ficheros/{r['id']}/proyecto.pdf", crudo=True)
        assert pdf[:4] == b"%PDF" and kg > 1000, (tipo, kg)
        log(f"humo: nave de {kg:.0f} kg y PDF de {len(pdf) >> 10} KB en {time.time() - t:.1f} s")
    finally:
        ef.parar()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--target", required=True, help="destino o «all» (sin macOS ni Android): " + ", ".join(DESTINOS))
    ap.add_argument("--ref", default=REF, help="version de Efesto (tag de su Release)")
    ap.add_argument("--compilar", action="store_true", help="compilar herrero-tui del codigo aunque haya Release")
    ap.add_argument("--fuente", help="carpeta con el codigo de Efesto en vez de bajarlo")
    ap.add_argument("--smoke", action="store_true", help="arranca el servidor (destino de esta plataforma)")
    a = ap.parse_args()
    targets = [t for t, (m, _) in DESTINOS.items() if m == "release"] if a.target == "all" else [a.target]
    for t in targets:
        d = instalar(t, a.ref, a.compilar, Path(a.fuente).resolve() if a.fuente else None)
        if a.smoke:
            smoke(d)


if __name__ == "__main__":
    main()
