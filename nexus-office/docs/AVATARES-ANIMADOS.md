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

## Miniaturas

Cada avatar tiene sus miniaturas, que se hacen una vez y se guardan en `miniaturas/` dentro de su paquete hasta que el
avatar cambia:

- la del avatar (96 y 192 px en WebP para las listas; 256 o 512 px en PNG para descargar);
- la **recortada sin fondo** (PNG transparente de 512 px): en los dibujados sale tal cual, en los de foto se separa el
  personaje del fondo por color;
- una **por estado**, con el momento que mejor lo resume (en los de foto, un fotograma de su clip).

En el editor, las miniaturas de los estados sustituyen a los botones (pulsa una para ver su clip) y debajo están
*256 PX*, *512 PX*, *SIN FONDO* y *TODAS (.zip)*. En la pestaña, *VER HOJA* abre una hoja con la miniatura y el nombre
de cada agente y *DESCARGAR TODAS (.zip)* baja las de todos los agentes con la hoja (`hoja.png`).

**En segundo plano**: al crear o retocar un avatar (y al arrancar, para los que vengan de versiones anteriores) un
hilo deja hechos sus clips y sus miniaturas. Dibujar un clip cuesta ahora menos de la mitad (el cuerpo se dibuja una vez
por clip, las caras repetidas salen de una caché y solo se gira la cabeza). `NEXUS_AVATARES_FONDO=0` lo desactiva.

## El salón y los despachos

El salón sigue la hora del equipo: mañana, día, atardecer (lámparas a media luz) y noche (estrellas y luna en la
ventana, lámparas encendidas que iluminan por encima del tinte). Entra el sol por la ventana con motas de polvo, la
pared se oscurece hacia la esquina y el suelo, el barniz del suelo y de la mesa refleja la luz y cada personaje
proyecta una sombra suave alejada de la ventana. Con *bajo consumo* solo queda el tinte.

**Cada personaje se genera a partir de su avatar** (4.9.1), sin pegar la cara recortada:

- Avatares dibujados (el automático de cada agente y los retratos): el mismo personaje, con su aspecto.
- Fotos de cara o de cabeza y hombros: el personaje se dibuja con los **rasgos sacados de la foto**: piel, color y
  largo del pelo (corto o melena, según haya pelo a los lados de la mandíbula), color de ojos, barba y ropa. Los
  rasgos salen mejor con los ojos y la boca marcados en el editor; los avatares de antes se vuelven a mirar solos.
- Fotos de cuerpo entero y paquetes: su **figura**, el propio personaje del avatar recortado sin fondo, **pasado a
  dibujo** (colores planos y trazo en el contorno, como los demás), respirando y moviendo la boca al hablar. Se hace en
  segundo plano (`miniaturas/figura.png` y `figura.json`) y se pone a la escala de los demás, con las piernas y la
  silla dibujadas. Mientras se prepara se ve el personaje dibujado con sus rasgos.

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
| `GET /api/avatares-animados/{id}/miniatura` | `lado`, `estado`, `recorte=1` (sin fondo), `formato` (`png`, `webp`, `jpg`), `descargar=1` |
| `POST /api/avatares-animados/{id}/miniaturas` | hace todas las de un avatar |
| `GET /api/avatares-animados/miniaturas.zip` | `ids=a,b` o `agentes=1` (por defecto todos), `lado` |
| `GET /api/avatares-animados/hoja.png` | hoja con la miniatura y el nombre de cada agente (`ids`, `lado`, `recorte`) |
| `GET /api/avatares-animados-escena` | aspecto de cada agente para el salón y los despachos |

`GET /api/lounge` incluye `aspecto` en cada agente y `yo`. Son ajustes de aspecto y no piden modo administrador, salvo `importar-carpeta` (lee carpetas del equipo).

Código: `nexus/avatares_muse.py` (paquetes, agentes, importar y exportar), `nexus/avatares_render.py` (dibujo y
animación), `nexus/server/rutas_avatares.py`, `nexus/web/js/avatares.js`; el salón y los despachos leen el aspecto en
`lounge.js` (`_aplicarAspecto`).
