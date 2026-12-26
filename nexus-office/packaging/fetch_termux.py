"""Termux para la app Android en Kotlin: el bootstrap oficial (aarch64) y proot, listos para la APK.

Deja en .cache/termux/:
  bootstrap-aarch64.zip       bootstrap oficial de termux-packages (bash, coreutils, apt/pkg, curl...), con su SHA256
  jni/libproot.so             proot de los paquetes de Termux, con RUNPATH quitado y libtalloc.so como dependencia
  jni/libproot-loader.so      su cargador (mapea en memoria los programas de Termux: Android no deja ejecutarlos)
  jni/libtalloc.so            dependencia de proot
  jni/libandroid-shmem.so     dependencia de proot
  LICENSES.txt                origen y licencias

Las bibliotecas van en lib/arm64-v8a de la APK (Android solo deja ejecutar desde ahi, con targetSdk 29+). Necesita
patchelf (pip install patchelf). Uso: python packaging/fetch_termux.py
"""
from __future__ import annotations

import hashlib
import io
import lzma
import shutil
import subprocess
import sys
import tarfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / ".cache" / "termux"
BOOTSTRAP_TAG = "bootstrap-2026.12.20-r1+apt.android-7"
BOOTSTRAP_SHA256 = "72825dd591bf09d412bc0f0f1f911c2971a121d9aa8c67e4651d4a595f651309"
BOOTSTRAP_URL = ("https://github.com/termux/termux-packages/releases/download/"
                 + BOOTSTRAP_TAG.replace("+", "%2B") + "/bootstrap-aarch64.zip")
REPO = "https://packages.termux.dev/apt/termux-main"
PAQUETES = ("proot", "libtalloc", "libandroid-shmem")
PREFIX = "data/data/com.termux/files/usr/"


def bajar(url: str) -> bytes:
    print(f"[termux] {url}")
    req = urllib.request.Request(url, headers={"User-Agent": "agente-ia-build"})
    with urllib.request.urlopen(req, timeout=300) as r:
        return r.read()


def indice() -> dict[str, dict]:
    """Packages del repositorio oficial: nombre -> {Filename, SHA256, Version}."""
    texto = bajar(f"{REPO}/dists/stable/main/binary-aarch64/Packages").decode()
    out = {}
    for bloque in texto.split("\n\n"):
        campos = dict(l.split(": ", 1) for l in bloque.splitlines() if ": " in l and not l.startswith(" "))
        if campos.get("Package") in PAQUETES:
            out[campos["Package"]] = campos
    return out


def datos_deb(deb: bytes) -> tarfile.TarFile:
    """El data.tar.* de un .deb (formato ar)."""
    assert deb[:8] == b"!<arch>\n", "no es un .deb"
    i = 8
    while i < len(deb):
        nombre = deb[i:i + 16].decode().strip().rstrip("/")
        tam = int(deb[i + 48:i + 58].decode().strip())
        cuerpo = deb[i + 60:i + 60 + tam]
        if nombre.startswith("data.tar"):
            if nombre.endswith(".xz"):
                cuerpo = lzma.decompress(cuerpo)
            return tarfile.open(fileobj=io.BytesIO(cuerpo))
        i += 60 + tam + (tam % 2)
    raise ValueError("el .deb no tiene data.tar")


def patchelf(*args: str) -> None:
    exe = shutil.which("patchelf") or str(Path(sys.executable).parent / "patchelf")
    subprocess.run([exe, *args], check=True)


def main() -> None:
    jni = OUT / "jni"
    shutil.rmtree(OUT, ignore_errors=True)
    jni.mkdir(parents=True)
    zipf = OUT / "bootstrap-aarch64.zip"
    datos = bajar(BOOTSTRAP_URL)
    huella = hashlib.sha256(datos).hexdigest()
    if huella != BOOTSTRAP_SHA256:
        sys.exit(f"La huella del bootstrap de Termux no coincide ({huella}): descarga cancelada por seguridad.")
    zipf.write_bytes(datos)
    versiones = [f"bootstrap-aarch64.zip  {BOOTSTRAP_TAG}  sha256 {huella}"]
    for nombre, p in sorted(indice().items()):
        deb = bajar(f"{REPO}/{p['Filename']}")
        if hashlib.sha256(deb).hexdigest() != p["SHA256"]:
            sys.exit(f"La huella de {nombre} no coincide: descarga cancelada por seguridad.")
        versiones.append(f"{nombre} {p['Version']}  sha256 {p['SHA256']}")
        with datos_deb(deb) as t:
            for m in t.getmembers():
                ruta = m.name.lstrip("./")
                destino = {f"{PREFIX}bin/proot": "libproot.so", f"{PREFIX}libexec/proot/loader": "libproot-loader.so",
                           f"{PREFIX}lib/libandroid-shmem.so": "libandroid-shmem.so"}.get(ruta)
                if ruta.startswith(f"{PREFIX}lib/libtalloc.so.") and m.isfile():
                    destino = "libtalloc.so"
                if destino and m.isfile():
                    (jni / destino).write_bytes(t.extractfile(m).read())
    for n in ("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so"):
        if not (jni / n).is_file():
            sys.exit(f"Falta {n} en los paquetes de Termux")
    # sin RUNPATH de Termux y con los nombres que Android acepta en lib/ (lib*.so)
    patchelf("--set-soname", "libtalloc.so", "--remove-rpath", str(jni / "libtalloc.so"))
    patchelf("--remove-rpath", str(jni / "libandroid-shmem.so"))
    patchelf("--replace-needed", "libtalloc.so.2", "libtalloc.so", "--remove-rpath", str(jni / "libproot.so"))
    (OUT / "LICENSES.txt").write_text(
        "Termux (https://termux.dev): bootstrap y paquetes de termux-packages, cada uno con su licencia en\n"
        "usr/share/doc/<paquete>/ una vez instalado (bash, coreutils, apt: GPL; curl: MIT...).\n"
        "proot (https://proot-me.github.io, GPL-2.0), talloc (LGPL-3.0), libandroid-shmem (BSD-3-Clause).\n\n"
        + "\n".join(versiones) + "\n", encoding="utf-8")
    print("[termux] listo:", ", ".join(sorted(f.name for f in jni.iterdir())), f"y {zipf.name} ({zipf.stat().st_size / 1e6:.1f} MB)")


if __name__ == "__main__":
    main()
