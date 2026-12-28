# Avatares animados por agente (formato Muse)

Desde la 4.7 cada agente tiene su **avatar animado**, con el mismo sistema de avatares del proyecto «9000 tokens»
(formato de Meta Muse): una imagen fija y un clip en bucle por cada estado. Y el agente **se ve igual en todas
partes**: en el chat, en su despacho y en la sala de reuniones del salón.

## Qué es un avatar

Un «paquete Muse», guardado en `data/avatares-animados/<id>/`:

```
avatar.json              manifiesto (format: "muse-avatar")
avatar.png               imagen fija
animations/idle.mp4      un clip por estado (.mp4 H.264 o .gif; también .webm y .webp al importar)
animations/working.mp4
animations/idle-dark.mp4 variantes oscuras (opcional)
cara.png                 recorte redondo de la cabeza (lo usan el salón y los despachos)
```

| Estado | Cuándo | Si falta usa |
| --- | --- | --- |
| `waking` | al abrir, una vez | `idle` |
| `idle` | en reposo | (imagen fija) |
| `connecting` | conectando | `idle` |
| `working` | pensando o hablando | `idle` |
| `waiting_for_subagents` | esperando a sus ayudantes | `working` |
| `making_something` | usando herramientas, creando algo | `working` |
| `milestone_level_up` | al terminar, una vez | `idle` |

Además del formato Muse, el manifiesto lleva `aspecto`: piel, pelo, peinado, ropa y su color, pantalón, ojos, gafas,
barba, pendientes, corbata y fondo. Con eso se dibuja al agente en el salón y en los despachos.

## El avatar de cada agente

- **Automático**: cada agente tiene el suyo (`agente-<id>`), un retrato de medio cuerpo dibujado sin IA con el mismo
  personaje del salón, la ropa del color del agente y el sexo elegido en su ficha. Si cambias el color o el sexo del
  agente, su avatar se pone al día solo (mientras no lo hayas retocado).
- **Retocado**: en *AVATARES > EDITAR* cambias el aspecto (peinado, colores, gafas…) y se redibuja la imagen, los
  clips y el personaje del salón y del despacho. *VOLVER AL ORIGINAL* deshace los retoques.
- **Otro avatar**: botón *AVATAR* de cada agente (pestaña AGENTES), *AVATARES DE LOS AGENTES* en el salón, la pestaña *AVATARES* o *Asignar a* en el editor eliges cualquier avatar de la
  biblioteca. Si sale de una imagen, en el salón y en los despachos el agente lleva **la cara de esa imagen** en un
  medallón redondo y los colores de la imagen en la ropa y el pelo.

## Crear, importar y exportar

- **CREAR AVATAR**: con una imagen (foto o dibujo) se recorta en cuadrado y se anima en el equipo: respira solo el
  personaje (el fondo se queda quieto), inclina la cabeza al pensar, asiente al crear y se mece al terminar. Con
  *MARCAR OJOS Y BOCA* (pulsas el ojo izquierdo, el derecho y la boca) además parpadea y mueve los labios. Si OpenCV
  está instalado, los ojos y la boca se encuentran solos.
- Con solo una **petición**, la IA dibuja la imagen: FreeLLMAPI (`/v1/images/generations`) y, si no responde, el
  modelo de imagen local (stable-diffusion.cpp). Sin nada, sale un personaje dibujado al azar que luego se retoca.
- **IMPORTAR**: un `.zip` o ficheros sueltos. Sin manifiesto, los estados se reconocen por el nombre de cada clip
  (`idle.mp4`, `idle-and-connecting.mp4`, `working-and-waiting.mp4`, `making-something.mp4`, `milestone.mp4`,
  `_dark`…), como los paquetes de la comunidad de Muse, y un ZIP con varias carpetas da un avatar por carpeta.
- **EXPORTAR**: `.zip` Muse con `avatar.json`, `manifest.json`, `README.txt` y `SHA256SUMS`. Los clips que falten se
  generan antes para que el paquete vaya completo (si aun así falta alguno, `incomplete: true`).
- En el editor se puede **subir un clip propio** para cualquier estado, quitarlo (vuelve al generado o al de respaldo),
  cambiar la imagen y **rehacer las animaciones**.

Los clips se generan la primera vez que se ven, sin IA y sin conexión: en MP4 H.264 si hay `ffmpeg` en el equipo y si
no en GIF (`avatares_animados.formato`: `auto`, `mp4` o `gif`).

## En el chat

*AVATARES > USAR EN EL CHAT* (o *Ajustes > Avatar > Avatar animado*) pone en el hueco del avatar el del agente que
contesta: despierta al abrir, piensa mientras escribe, «crea algo» con las herramientas y celebra al terminar. En
*La IA en el chat* puedes fijar uno para todos.

## Tu personaje

*Tu personaje* elige el avatar con el que te ves tú en el salón (sentado frente a la mesa).

## API

| Ruta | Para qué |
| --- | --- |
| `GET /api/avatares-animados` | biblioteca, avatar de cada agente, IA y tú |
| `GET /api/avatares-animados/{id}/f/{ruta}` | ficheros del paquete (los clips que faltan se generan al pedirlos) |
| `POST /api/avatares-animados/crear` | multipart: `imagen`, `peticion`, `nombre`, `color`, `aspecto`, `agente` |
| `POST /api/avatares-animados/importar` | multipart: `ficheros` (zip, imágenes, clips) |
| `GET /api/avatares-animados/{id}/exportar` | `.zip` Muse |
| `POST /api/avatares-animados/{id}` | `nombre`, `aspecto`, `marcas` (ojos y boca), `rehacer` |
| `POST /api/avatares-animados/{id}/imagen` | cambiar la imagen fija |
| `POST`/`DELETE /api/avatares-animados/{id}/clip/{estado}` | clip propio de un estado (`oscuro`) |
| `POST /api/avatares-animados/asignar` | `avatar` y `quien`: `agente:<id>`, `ia` o `yo` |
| `GET /api/avatares-animados-escena` | aspecto de cada agente para el salón y los despachos |

`GET /api/lounge` incluye `aspecto` en cada agente y `yo`. Son ajustes de aspecto y no piden modo administrador, salvo `importar-carpeta` (lee carpetas del equipo).

Código: `nexus/avatares_muse.py` (paquetes, agentes, importar y exportar), `nexus/avatares_render.py` (dibujo y
animación), `nexus/server/rutas_avatares.py`, `nexus/web/js/avatares.js`; el salón y los despachos leen el aspecto en
`lounge.js` (`_aplicarAspecto`).
