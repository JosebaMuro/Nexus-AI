# Agente IA en Kotlin para Android (beta, fases 1 a 3)

Desde la 4.6.0 hay una tercera APK, `Nexus-Office-4.6.0-android-kotlin.apk`, con Agente IA **reescrito entero en
Kotlin**: el móvil ya no lleva Python. La interfaz es la misma de siempre, pero quien la sirve es un servidor propio
en Kotlin dentro de la app. Se instala **junto** a la autónoma de Python (otro identificador, `ai.agente.ia.kotlin`, y
otro puerto, el 8781), así que puedes probarla sin perder nada.

## Qué ganas

- **Arranque en segundos**: no hay que descomprimir 350 MB de Python la primera vez ni cargar el intérprete.
- **APK más pequeña**: unos 40 MB más los motores de llama.cpp (la autónoma de Python pesa 239 MB).
- **Menos batería y memoria**: el servidor es un hilo de la propia app, sin procesos intermedios.
- **Termux dentro**: los agentes tienen su propio ordenador Linux en el móvil (ver abajo).

## Qué funciona en esta fase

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
| Mundo, Herrero, Terminal IA, instaladores, red cooperativa, VPN y escritorio remoto | fase 4 (4.8) |
| Motores Genie/QNN, LiteRT-LM, ONNX GenAI y ExecuTorch | más adelante |

Las pestañas que aún no están se ven apagadas: al pulsarlas aparece «Aún no disponible en la edición Kotlin: llega en
la fase N».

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

1. Descarga `Nexus-Office-4.7.0-android-kotlin.apk` de la Release y ábrela (Android 9 o superior, ARM64).
2. Al abrirla elige un modelo recomendado (o importa un GGUF). El autoajuste mide la velocidad con tus respuestas.
3. Si te pide permiso de notificaciones o de ubicación, concédelo para el servicio en segundo plano y el GPS.

> Beta: las fases 1 a 3 están probadas en un PC (núcleo, chat, herramientas, Termux y permisos con la interfaz real), pero aún
> no en un móvil real. Si algo falla, en la pantalla de arranque está **COPIAR REGISTRO**.
