"""Compila la app Android «Agente IA, edicion Kotlin» (APK firmada, ARM64) sin Gradle ni Android Studio.

    python packaging/fetch_termux.py                 # una vez: bootstrap de Termux y proot en .cache/termux
    python packaging/build_apk_kotlin.py             # -> dist/Nexus-Office-<version>-android-kotlin.apk

La app entera esta en Kotlin (android-kotlin/src): el nucleo (servidor HTTP/WebSocket, agentes, herramientas,
memoria, modelos, motores, autoajuste) y la parte Android (actividad, servicio, GPS, arranque). No lleva Python.
  lib/arm64-v8a/   llama-server (CPU en 3 variantes y GPU/NPU) del runtime de la autonoma y proot de Termux
  assets/web/      la misma interfaz web que el escritorio (nexus/web) y kotlin.js
  assets/datos/    valores por defecto, agentes, modelos recomendados y estilos (packaging/datos_kotlin.py)
  assets/termux/   bootstrap oficial de Termux (se instala la primera vez que un agente usa su PC)
El compilador de Kotlin se baja de Maven Central a .cache/kotlin. Usa las herramientas de Android de build_apk.py.
"""
from __future__ import annotations

import os
import shutil
import subprocess
import sys
import time
import urllib.request
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_apk as base  # noqa: E402
import build_apk_autonomo as auto  # noqa: E402
import datos_kotlin  # noqa: E402

ROOT = base.ROOT
SRC = ROOT / "android-kotlin"
OUT = ROOT / "build" / "apk-kotlin"
TERMUX = ROOT / ".cache" / "termux"
KOTLIN_DIR = ROOT / ".cache" / "kotlin"
VERSION = base.VERSION
MIN_SDK = 28
KOTLIN = "2.1.21"
MAVEN = "https://repo1.maven.org/maven2"
# compilador embebible y lo que necesita para correr (sin Gradle). Kotlin 2.1: sus metadatos los entiende el d8 de
# build-tools 35 en adelante sin avisos
COMPILADOR = {
    f"kotlin-compiler-embeddable-{KOTLIN}.jar": f"org/jetbrains/kotlin/kotlin-compiler-embeddable/{KOTLIN}",
    f"kotlin-stdlib-{KOTLIN}.jar": f"org/jetbrains/kotlin/kotlin-stdlib/{KOTLIN}",
    f"kotlin-daemon-embeddable-{KOTLIN}.jar": f"org/jetbrains/kotlin/kotlin-daemon-embeddable/{KOTLIN}",
    f"kotlin-build-tools-api-{KOTLIN}.jar": f"org/jetbrains/kotlin/kotlin-build-tools-api/{KOTLIN}",
    "kotlin-reflect-1.6.10.jar": "org/jetbrains/kotlin/kotlin-reflect/1.6.10",
    "kotlinx-coroutines-core-jvm-1.8.0.jar": "org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.8.0",
    "annotations-13.0.jar": "org/jetbrains/annotations/13.0",
    "trove4j-1.0.20200330.jar": "org/jetbrains/intellij/deps/trove4j/1.0.20200330",
}
# llama-server del runtime de la autonoma: las variantes de CPU son estaticas (no necesitan el cargador de musl)
LLAMA_CPU = ("libllama-server.so", "libllama-server-dotprod.so", "libllama-server-i8mm.so")


def compilador() -> list[Path]:
    KOTLIN_DIR.mkdir(parents=True, exist_ok=True)
    jars = []
    for nombre, ruta in COMPILADOR.items():
        f = KOTLIN_DIR / nombre
        if not f.is_file():
            print(f"[kotlin] descargando {nombre}")
            for intento in range(5):   # Maven Central limita las descargas seguidas (429): se reintenta con espera
                try:
                    with urllib.request.urlopen(f"{MAVEN}/{ruta}/{nombre}", timeout=300) as r:
                        f.write_bytes(r.read())
                    break
                except OSError as e:
                    if intento == 4:
                        raise
                    print(f"[kotlin] {e}: reintento en {15 * (intento + 1)} s")
                    time.sleep(15 * (intento + 1))
        jars.append(f)
    return jars


def kotlinc(jars: list[Path], api_jar: Path, fuentes: Path, destino: Path) -> None:
    java = (base.JDK / "bin" / f"java{base.EXE}") if base.JDK.exists() else Path(shutil.which("java") or "java")
    stdlib = KOTLIN_DIR / f"kotlin-stdlib-{KOTLIN}.jar"
    env = {k: v for k, v in base.ENV.items() if k not in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS")}
    subprocess.run([str(java), "-Xmx3g", "-cp", os.pathsep.join(str(j) for j in jars), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                    "-no-stdlib", "-no-reflect", "-jvm-target", "1.8", "-nowarn", "-cp", f"{stdlib}{os.pathsep}{api_jar}",
                    str(fuentes), "-d", str(destino)], check=True, env=env)


def assets(dest: Path) -> None:
    """Interfaz web, datos de la edicion Python y lo propio de la edicion Kotlin."""
    shutil.rmtree(dest, ignore_errors=True)
    shutil.copytree(ROOT / "nexus" / "web", dest / "web", ignore=shutil.ignore_patterns("*.map", "__pycache__"))
    shutil.copytree(SRC / "assets", dest, dirs_exist_ok=True, ignore=shutil.ignore_patterns("datos"))
    datos_kotlin.main(str(dest))
    # el service worker de la interfaz guarda en cache los ficheros: otra version para que no sirva los del escritorio
    sw = dest / "web" / "sw.js"
    if sw.is_file():
        sw.write_text(sw.read_text(encoding="utf-8").replace("const CACHE = \"", "const CACHE = \"kotlin-", 1), encoding="utf-8")


def build() -> Path:
    faltan = [n for n in LLAMA_CPU if not (auto.RUNTIME / "lib" / n).is_file()]
    if faltan:
        sys.exit(f"Falta llama-server del runtime de Android ({', '.join(faltan)}) en {auto.RUNTIME / 'lib'}: "
                 "ejecuta antes bash packaging/build_android_runtime.sh (o copia lib/arm64-v8a de la APK autonoma)")
    if not (TERMUX / "bootstrap-aarch64.zip").is_file():
        sys.exit("Falta Termux: ejecuta antes python packaging/fetch_termux.py")
    aapt2, zipalign = base.tool("aapt2"), base.tool("zipalign")
    apksigner, d8 = base.tool("apksigner", bat=True), base.tool("d8", bat=True)
    if not all((aapt2, zipalign, apksigner, d8)):
        sys.exit("Faltan herramientas de Android (aapt2, zipalign, apksigner, d8). Ver docs/PLATAFORMAS.md.")
    api_jar = base.android_jar()
    shutil.rmtree(OUT, ignore_errors=True)
    for d in ("classes", "dex"):
        (OUT / d).mkdir(parents=True)

    print("[apk-kotlin] datos e interfaz web ...")
    assets(OUT / "assets")
    base.icons(SRC / "res", shield=False)
    code = base.version_code()
    base.run([aapt2, "compile", "--dir", SRC / "res", "-o", OUT / "res.zip"])
    base.run([aapt2, "link", "-o", OUT / "base.apk", "-I", base.link_jar(api_jar), "--manifest", SRC / "AndroidManifest.xml",
              "-A", OUT / "assets", "--min-sdk-version", str(MIN_SDK), "--target-sdk-version", "34",
              "--version-code", str(code), "--version-name", VERSION, OUT / "res.zip"])

    print(f"[apk-kotlin] compilando Kotlin {KOTLIN} ...")
    jars = compilador()
    kotlinc(jars, api_jar, SRC / "src", OUT / "classes")
    clases = [str(p) for p in (OUT / "classes").rglob("*.class")]
    base.run([d8, "--release", "--min-api", str(MIN_SDK), "--lib", api_jar, "--output", OUT / "dex", *clases,
              KOTLIN_DIR / f"kotlin-stdlib-{KOTLIN}.jar"])

    with zipfile.ZipFile(OUT / "base.apk", "a", zipfile.ZIP_DEFLATED) as z:
        for dex in sorted((OUT / "dex").glob("classes*.dex")):
            z.write(dex, dex.name)
        gpu = auto.gpu_native()
        print(f"[apk-kotlin] llama.cpp con GPU/NPU: {'si, ' + str(len(gpu)) + ' bibliotecas' if gpu else 'no'}")
        for n in list(LLAMA_CPU) + gpu:
            z.write(auto.RUNTIME / "lib" / n, f"lib/arm64-v8a/{n}")
        for f in sorted((TERMUX / "jni").glob("*.so")):
            z.write(f, f"lib/arm64-v8a/{f.name}")
        # Efesto (proyecto Herrero) para la pestana HERRERO: snapshot AOT + dartaotruntime + glibc de Termux
        # (packaging/fetch_efesto.py --target android-arm64); nexus/efesto.py y Efesto.kt lo lanzan con el cargador
        ef = auto.efesto_native()
        print(f"[apk-kotlin] Efesto: {len(ef)} bibliotecas ({sum(f.stat().st_size for f in ef) / 1e6:.0f} MB)" if ef
              else "[apk-kotlin] Efesto: no (la pestana HERRERO usa el motor clasico)")
        for f in ef:
            z.write(f, f"lib/arm64-v8a/{f.name}")
        if ef:
            z.write(ef[0].parent / "efesto.json", "assets/efesto.json")
        # el bootstrap ya va comprimido: se guarda tal cual y la app lo lee en streaming
        z.write(TERMUX / "bootstrap-aarch64.zip", "assets/termux/bootstrap-aarch64.zip", compress_type=zipfile.ZIP_STORED)
        z.writestr("assets/termux/bootstrap-aarch64.zip.info", (TERMUX / "LICENSES.txt").read_text(encoding="utf-8"))
        z.writestr("assets/LICENSES/LEEME.txt",
                   "Agente IA, edicion Kotlin. Kotlin stdlib (Apache 2.0), llama.cpp y ggml (MIT), LLVM libc++ (Apache 2.0 con "
                   "excepcion LLVM).\n\n" + (TERMUX / "LICENSES.txt").read_text(encoding="utf-8"))
    base.run([zipalign, "-f", "-p", "4", OUT / "base.apk", OUT / "aligned.apk"])
    ks, pw = base.keystore()
    dest = ROOT / "dist" / f"Nexus-Office-{VERSION}-android-kotlin.apk"
    dest.parent.mkdir(exist_ok=True)
    base.run([apksigner, "sign", "--ks", ks, "--ks-key-alias", "nexus", "--ks-pass", f"pass:{pw}", "--key-pass", f"pass:{pw}",
              "--min-sdk-version", str(MIN_SDK), "--out", dest, OUT / "aligned.apk"])
    base.run([apksigner, "verify", "--min-sdk-version", str(MIN_SDK), dest])
    print(f"[apk-kotlin] -> {dest} ({dest.stat().st_size / 1e6:.1f} MB)")
    return dest


if __name__ == "__main__":
    build()
