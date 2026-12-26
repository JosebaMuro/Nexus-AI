# android-kotlin: Agente IA para Android sin Python

App Android escrita entera en Kotlin (paquete `ai.agente.ia.kotlin`, puerto 8781). Sirve la misma interfaz web
(`nexus/web`) con un servidor HTTP/WebSocket propio y reimplementa el núcleo de la edición Python. Guía de usuario en
[docs/ANDROID-KOTLIN.md](../docs/ANDROID-KOTLIN.md).

## Estructura

| Carpeta | Qué hay |
|---|---|
| `src/ai/agente/ia/nucleo/` | Núcleo **sin dependencias de Android** (solo org.json): `Http.kt` (servidor HTTP/1.1 + WebSocket), `Api.kt` (rutas), `Nucleo.kt` (servicios y monitor), `Config.kt`, `Memoria.kt` (SQLite, hechos, lecciones), `Llm.kt` (OpenAI compatible, FreeLLMAPI, llama-server local), `Motor.kt` (llama-server NPU/GPU/CPU), `Hardware.kt` (SoC, GPU, NPU, autoajuste), `Modelos.kt` (catálogo y descargas), `Termux.kt`, `Herramientas.kt` (supervisor y herramientas), `Agentes.kt` (bucle de chat) |
| `src/ai/agente/ia/android/` | Capa Android: `MainActivity.kt` (WebView y puente `NexusApp`), `ServicioNucleo.kt` (servicio en primer plano), `PlataformaAndroid.kt` (SQLite, GPS, EGL, batería), `GpsMovil.kt`, `BootReceiver.kt` |
| `pruebas/` | `PlataformaPc.kt`: arranca el núcleo en un PC (JVM + sqlite-jdbc) para probarlo con la interfaz real |
| `assets/` | `arranque.html`, `web/js/kotlin.js` (marca las vistas pendientes) y `datos/` (generado) |

## Construir

```bash
python packaging/fetch_termux.py          # bootstrap de Termux + proot (fijados por SHA256)
python packaging/build_apk_kotlin.py      # genera datos/, compila Kotlin, d8, empaqueta, firma -> dist/*-android-kotlin.apk
```

Necesita `aapt2`, `d8`, `zipalign` y `apksigner` (build-tools) en el PATH y `NEXUS_ANDROID_JAR`. Kotlin se descarga
de Maven Central a `.cache/kotlin`. Los llama-server vienen de `.cache/android-runtime/lib` (los deja
`build_apk_autonomo.py`). En Actions lo hace `apk.yml`.

## Termux

`fetch_termux.py` baja el bootstrap oficial y los paquetes `proot`, `libtalloc` y `libandroid-shmem` del índice de
Termux, comprueba sus SHA256 y los deja como `lib*.so` en `jniLibs` (Android solo deja ejecutar desde
`nativeLibraryDir` con targetSdk 29+). `Termux.kt` instala el bootstrap en `datos/termux` y ejecuta cada orden con
`proot` mapeando esa carpeta a `/data/data/com.termux/files`, así `pkg` funciona con los repositorios oficiales.

Norma: dentro de Termux las herramientas no piden permiso; cualquier ruta o acción fuera de él pide aprobación
(`Supervisor` en `Herramientas.kt`).

## Probar en el PC

```bash
python packaging/datos_kotlin.py android-kotlin/assets
# compilar nucleo + pruebas con kotlinc (classpath: kotlin-stdlib, org.json, sqlite-jdbc) y arrancar:
java -cp ... ai.agente.ia.pc.PlataformaPcKt <datos> nexus/web android-kotlin/assets 8781
```
