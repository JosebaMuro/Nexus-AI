# Agente IA en Kotlin para Android (beta, completa desde la 4.8)

Desde la 4.6.0 hay una tercera APK, `Nexus-Office-4.6.0-android-kotlin.apk`, con Agente IA **reescrito entero en
Kotlin**: el móvil ya no lleva Python. La interfaz es la misma de siempre, pero quien la sirve es un servidor propio
en Kotlin dentro de la app. Se instala **junto** a la autónoma de Python (otro identificador, `ai.agente.ia.kotlin`, y
otro puerto, el 8781), así que puedes probarla sin perder nada.

## Qué ganas

- **Arranque en segundos**: no hay que descomprimir 350 MB de Python la primera vez ni cargar el intérprete.
- **APK más pequeña**: unos 40 MB más los motores de llama.cpp (la autónoma de Python pesa 239 MB).
- **Menos batería y memoria**: el servidor es un hilo de la propia app, sin procesos intermedios.
- **Termux dentro**: los agentes tienen su propio ordenador Linux en el móvil (ver abajo).

## Qué funciona

| Función | Estado |
|---|---|
| Chat con agentes, delegación, razonamiento, voz del navegador | ✓ |
| Herramientas: calculadora, fecha, ficheros, web, notas, recordatorios, ubicación, memoria | ✓ |
| Terminal de los agentes (Termux) y `python_exec` dentro de Termux | ✓ |
| Modelos GGUF: recomendados por RAM, descarga con reanudación, importar | ✓ |
| Motor llama.cpp con NPU (Hexagon) → GPU (OpenCL/Vulkan) → CPU y autoajuste por respuesta | ✓ |
| Memoria, hechos, lecciones y grafo básico | ✓ |
| Ajustes, PIN de administrador, servicio en segundo plano, arranque al encender, GPS | ✓ |
| Biblioteca RAG completa, grafo de conocimiento y rastreo web | ✓ (4.7) |
| Imagen, música, vídeo y voces | ✓ (4.7) |
| Oficina (perfiles, salón, despachos, reuniones) | ✓ (4.7) |
| Bolsa: mesa, laboratorio, agente autónomo, noticias, bróker y terminal de bolsa | ✓ (4.7) |
| Avatares animados por agente (clips en SVG animado) | ✓ (4.7) |
| Mundo (fuentes públicas por categoría y país) | ✓ (4.8) |
| Herrero con el motor de Efesto | ✓ (4.8) |
| Terminal IA sobre Termux | ✓ (4.8) |
| Instaladores sin conexión y reparto por la red local | ✓ (4.8) |
| LAN virtual con el escritorio, acceso remoto HTTPS, UPnP y asistente del router | ✓ (4.8) |
| Dispositivos: luces NexusLED, reloj y modos | ✓ (4.8) |
| MCP (servidor y cliente) y herramientas propuestas por los agentes | ✓ (4.8) |
| VPN WireGuard y grabar firmware por USB | solo escritorio |
| Motores Genie/QNN, LiteRT-LM, ONNX GenAI y ExecuTorch | más adelante |

Desde la 4.8.0 no queda ninguna pestaña apagada. Lo único que sigue siendo del escritorio es la VPN WireGuard (el
móvil no puede levantar el túnel del sistema; usa el acceso remoto) y grabar placas por USB: sus paneles lo explican.

## Red, MCP y herramientas nuevas

- **LAN virtual**: el móvil entra en la misma red cifrada que el PC (código `NEXUS1:` de la pestaña RED COOP) y
  comparte chat, modelo, agentes, memoria y herramientas con él.
- **Acceso remoto**: puerto HTTPS propio (8443) con certificado anclado; solo entran los dispositivos emparejados con
  un código de un solo uso. El puerto local (8781) no cambia.
- **MCP**: otros programas usan las herramientas de la app en `http://IP:8781/mcp` (fuera del propio móvil, con el
  token de *Ajustes > MCP*). Los servidores MCP que añadas con una orden se arrancan dentro de Termux.
- **Forjador**: las herramientas que proponen los agentes se revisan en HERRAMIENTAS y, aprobadas, corren con el
  Python de Termux (instálalo con `pkg install python`).

## Avatares en el móvil

El móvil no lleva ffmpeg ni Pillow: el retrato de cada agente y sus clips (despertar, reposo, pensar, crear, terminar)
se dibujan en **SVG animado**, con el mismo personaje del escritorio. Un avatar creado desde una imagen se anima sobre
la propia imagen (respira, inclina la cabeza, asiente y se mece). Los paquetes Muse (.zip con mp4, webm, gif o webp)
se importan y exportan igual que en el escritorio, y los clips SVG exportados se ven en cualquier navegador.

## Termux: el ordenador de los agentes

La APK lleva el **bootstrap oficial de Termux** (aarch64) y `proot`. Al primer uso se instala en los datos de la app y
los agentes trabajan en él como en un PC Linux: gestionan ficheros, instalan paquetes con `pkg install` (Python, Node,
Git, compiladores...), montan entornos de desarrollo y salen a internet.

**Norma de seguridad**: Termux es el *sandbox* de los agentes.

- **Dentro de Termux** pueden hacer todo sin pedir permiso: ejecutar órdenes, instalar, descargar, crear y borrar
  ficheros en su carpeta de trabajo (`~`).
- **Fuera de Termux** cualquier acción pide tu aprobación: leer o escribir ficheros del resto del móvil, abrir apps,
  notificaciones, etc. Aparece una tarjeta **APROBACIÓN REQUERIDA** con el motivo («fuera de Termux: /ruta») y los
  botones DENEGAR / APROBAR.

En el chat puedes mandar una orden directa a Termux empezando el mensaje con `$` (por ejemplo `$ pkg install git`).

## Instalar

1. Descarga `Nexus-Office-4.8.0-android-kotlin.apk` de la Release y ábrela (Android 9 o superior, ARM64).
2. Al abrirla elige un modelo recomendado (o importa un GGUF). El autoajuste mide la velocidad con tus respuestas.
3. Si te pide permiso de notificaciones o de ubicación, concédelo para el servicio en segundo plano y el GPS.

> Beta: todo está probado en un PC (núcleo, chat, herramientas, Termux y permisos con la interfaz real), pero aún
> no en un móvil real. Si algo falla, en la pantalla de arranque está **COPIAR REGISTRO**.
