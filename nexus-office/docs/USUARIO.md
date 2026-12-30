# Guía de usuario

Esta guía explica cómo instalar Nexus-Office en cada equipo y cómo usarlo en el día a día. Para la configuración avanzada,
ver la [guía de administrador](ADMINISTRADOR.md); para montar la oficina de tu empresa, [Oficina para pymes](OFICINA.md).

## Instalación

Todos los instaladores son **100 % portables**: llevan dentro Python, todo lo que necesita Nexus-Office y el motor de IA
(llama-server y sd-cli, para CPU y para la tarjeta gráfica). **Se instalan sin internet.** Lo único que se descarga
es el modelo de IA, elegido según tu equipo, y solo si hay conexión (ver [más abajo](#modelo-de-ia-elegido-según-tu-equipo)).

Elige el fichero de tu equipo (versión 4.2.0; los nombres de fichero conservan «Nexus-Office»):

| Equipo | Fichero |
|---|---|
| PC con Windows 10/11 de 64 bits (Intel o AMD) | `Nexus-Office-Setup-4.2.0-windows-x64.exe` |
| PC con Windows 11 en ARM (Snapdragon X) | `Nexus-Office-Setup-4.2.0-windows-arm64.exe` |
| PC con Linux (Ubuntu, Debian, Fedora, Steam Deck…) | `Nexus-Office-4.2.0-linux-x86_64.run`, `.AppImage` o `.flatpak`; en Debian y Ubuntu también `nexus-office_4.2.0_amd64.deb` |
| Raspberry Pi 4/5 y otros Linux ARM de 64 bits | `Nexus-Office-4.2.0-linux-aarch64.run`, `.AppImage`, `.flatpak` o `nexus-office_4.2.0_arm64.deb` |
| Mac con Apple Silicon (M1, M2, M3…) | `Nexus-Office-4.2.0-macos-arm64.tar.gz` |
| Mac con Intel | `Nexus-Office-4.2.0-macos-x86_64.tar.gz` |
| Móvil Android: Agente IA dentro del móvil y conexión al PC de la oficina | `Nexus-Office-4.2.0-android-autonomo.apk` |
| Móvil Android modesto: solo usar el Agente IA del PC | `Nexus-Office-4.2.0-android-vpn.apk` |
| Servidor con Ubuntu: instalación mínima con Agente IA como servicio | `rehacer-ubuntu.sh` con el `.deb` (ver [Ubuntu mínima](UBUNTU.md)) |

`SHA256SUMS.txt` trae la huella de cada fichero, para comprobar que se ha copiado bien. Si Nexus-Office ya está instalado
en un PC de la oficina, los demás equipos y móviles pueden descargar su instalador desde él (ver
[Descargar los instaladores desde el móvil](#descargar-los-instaladores-desde-el-móvil)).

### Windows

1. Haz doble clic en `Nexus-Office-Setup-2.2.0-windows-x64.exe` (o `-arm64.exe` en un PC con Snapdragon X).
2. El instalador no está firmado. Si Windows muestra «Windows protegió su PC», pulsa **Más información →
   Ejecutar de todas formas**.
3. Acepta la licencia y elige la carpeta. Por defecto es `%LOCALAPPDATA%\Nexus-Office` y no hace falta ser administrador.
   La carpeta es portable: puedes elegir un disco USB.
4. En la página **Opciones** eliges:
   - **Perfil de oficina**: el tipo de empresa (herrería, calderería, reformas…), o *ninguno* para los agentes
     generales. Se puede cambiar después en *Agentes → Perfil de oficina*.
   - **Elegir y descargar el modelo de IA adecuado a este equipo** (necesita internet).
   - **Arrancar Nexus-Office como servicio al encender el equipo**: solo este paso pide permiso de administrador. Si no lo
     das, Nexus-Office arranca al iniciar sesión. Ver [Arranque automático](#arranque-automático).
   - **Accesible desde la red local**, para entrar desde los móviles y los otros PC de la oficina.
   - **Crear acceso directo en el escritorio**.
5. Al terminar, marca **Abrir Nexus-Office**. Se abre el navegador en `http://127.0.0.1:8775`.

En el menú Inicio quedan *Nexus-Office*, *Nexus-Office (consola)* (la misma aplicación, con una ventana de registro), el
*Manual de usuario* y *Desinstalar Nexus-Office*. Nexus-Office aparece también en *Configuración → Aplicaciones*. Al
desinstalar, se quita el servicio y te pregunta si borras también tus datos (conversaciones, documentos, modelos y
configuración); si dices que no, quedan en la carpeta `data`.

**Instalación desatendida** (por ejemplo, en varios PC):

```bat
Nexus-Office-Setup-2.2.0-windows-x64.exe /S /OFICINA=herreria /SERVICIO /RED /MODELOS=auto /D=C:\Nexus-Office
```

| Opción | Qué hace |
|---|---|
| `/S` | Sin ventanas. |
| `/OFICINA=<perfil>` | Perfil de oficina (lista en [OFICINA.md](OFICINA.md)). |
| `/SERVICIO` | Arranque automático. Pide permiso de administrador salvo que el instalador ya se ejecute como administrador. |
| `/RED` | El servicio escucha en la red local. |
| `/MODELOS=auto\|todos\|no` | `auto` (por defecto): modelo de chat, documentos y voz; `todos`: también el de imagen; `no`: no descarga nada. |
| `/D=<carpeta>` | Carpeta de instalación. Va siempre la última. |

### Linux (PC, Steam Deck, Raspberry Pi)

**Con el instalador `.run`** (cualquier distribución):

```bash
sh Nexus-Office-2.2.0-linux-x86_64.run                   # en Raspberry Pi y ARM: Nexus-Office-2.2.0-linux-aarch64.run
sh Nexus-Office-2.2.0-linux-x86_64.run ~/Nexus-Office --oficina=herreria --servicio --red
```

Se instala en `~/.local/share/nexus-office` si no indicas otra carpeta. Opciones:

- `--oficina=<perfil>`: perfil de oficina.
- `--modelos=auto|todos|no`: igual que en Windows.
- `--servicio`: arranque automático, como servicio de tu usuario que arranca al encender el equipo (si el sistema
  permite `loginctl enable-linger`; si no, al iniciar sesión). Con `sudo` se instala
  para todo el equipo en `/opt/nexus-office` (a nombre de tu usuario) y el servicio es del sistema:
  `sudo sh Nexus-Office-2.2.0-linux-x86_64.run --servicio --red`.
- `--red` (junto con `--servicio`): el servicio escucha en la red local.

Después, abre *Nexus-Office* desde el menú de aplicaciones o ejecuta `start.sh` en la carpeta de instalación. En Steam
Deck, instálalo en modo escritorio y añade `start.sh` como *juego no‑Steam*.

**Con AppImage** (cualquier distribución, sin instalar nada): un único fichero que se ejecuta tal cual. Nexus-Office ya
va instalado dentro; tus datos quedan en `~/.local/share/nexus-office`.

```bash
chmod +x Nexus-Office-2.2.0-linux-x86_64.AppImage      # en Raspberry Pi y ARM: Nexus-Office-2.2.0-linux-aarch64.AppImage
./Nexus-Office-2.2.0-linux-x86_64.AppImage              # arranca Nexus-Office y abre el navegador
./Nexus-Office-2.2.0-linux-x86_64.AppImage oficina herreria
./Nexus-Office-2.2.0-linux-x86_64.AppImage servicio instalar --red   # arranque automático (usa la ruta del AppImage: no lo muevas después)
```

Si tu sistema no tiene FUSE (aparece «libfuse.so.2 not found»), ejecútalo con `--appimage-extract-and-run` delante
de los argumentos, o instala `libfuse2`.

**Con Flatpak** (Fedora, Ubuntu, Linux Mint, Steam Deck…): la primera vez descarga de Flathub el runtime
`org.freedesktop.Platform 24.08` (si no lo tienes ya).

```bash
flatpak install --user Nexus-Office-2.2.0-linux-x86_64.flatpak     # o -aarch64.flatpak
flatpak run ai.nexus.NexusOffice                                   # o desde el menú de aplicaciones
flatpak run ai.nexus.NexusOffice servicio instalar                 # deja lista la unidad; actívala con:
systemctl --user enable --now nexus-office
```

Los datos quedan en `~/.var/app/ai.nexus.NexusOffice/data/nexus-office`.

**Con el paquete `.deb`** (Debian, Ubuntu, Linux Mint, Raspberry Pi OS de 64 bits):

```bash
sudo apt install ./nexus-office_2.2.0_amd64.deb         # en Raspberry Pi y ARM: nexus-office_2.2.0_arm64.deb
nexus-office                                            # arranca Nexus-Office y abre el navegador
sudo nexus-office servicio instalar --red               # opcional: arranque automático accesible desde la red
```

El programa queda en `/opt/nexus-office` y los datos de cada usuario en `~/.local/share/nexus-office`. La primera vez que
lo abres, evalúa el hardware y descarga el modelo de IA si hay internet. Se desinstala con `sudo apt remove nexus-office`,
que quita también el servicio; tus datos se conservan.

**Raspberry Pi**: hace falta una Raspberry Pi 4 o 5 con **sistema de 64 bits** (Raspberry Pi OS 64‑bit o Ubuntu) y
mejor con 4 GB de RAM o más. Los sistemas de 32 bits no están soportados. Guarda los modelos en un disco SSD o USB 3
si puedes: cargan mucho más rápido que desde la tarjeta SD.

### macOS

1. Descomprime `Nexus-Office-2.2.0-macos-arm64.tar.gz` (o `-macos-x86_64` en un Mac con Intel) donde quieras.
2. Abre **Nexus-Office.command**. Como no está firmado por Apple, la primera vez haz **clic derecho → Abrir** y confirma.
3. La primera vez se prepara Nexus-Office (sin internet salvo para el modelo de IA) y después se abre el navegador.

Desde la terminal también puedes elegir las opciones:

```bash
./install.sh --oficina=herreria --servicio && ./start.sh
```

### Android

Desde la 2.2 hay **una sola app** para todo, `Nexus-Office-2.2.0-android-autonomo.apk` (Android 9 o superior, ARM64):

- **Nexus-Office en el móvil**, sin PC y sin conexión. La APK lo lleva todo y solo descarga el modelo de IA adecuado a la RAM del móvil (Qwen3‑VL 2B o 4B Thinking). Detecta la CPU, la GPU y la NPU: en los Snapdragon 8 Gen 2 o posteriores pone el modelo en la NPU; si no hay NPU utilizable o falla, en la GPU (Adreno, Mali, Immortalis, Xclipse…), y si tampoco, en la CPU. Lo ves en *Sistema → Hardware* y en el menú **IA** de la barra superior. Ver [su guía](../android-autonomo/README.md).
- **Motores de IA en el móvil** (desde la 4.0.2): además de llama.cpp, la app trae Qualcomm Genie (NPU Hexagon de los Snapdragon), LiteRT-LM (NPU de Snapdragon, Tensor y Dimensity, y GPU), ONNX Runtime GenAI (NPU por QNN o CPU) y ExecuTorch. En *Sistema → Motores* ves cuáles están listos; TensorRT-LLM, OpenVINO y MLC aparecen aparte como «no aplican a este equipo» porque son para gráficas NVIDIA, procesadores Intel o necesitan compilar cada modelo. Para usar la NPU descarga un modelo de motor del catálogo (por ejemplo *Gemma 4 E2B · LiteRT-LM*, que se baja en la versión para tu chip si existe) o importa una carpeta de Qualcomm AI Hub para Genie.
- **Conectar a mi ordenador**: en el menú **RED** de la barra superior. Abre el Nexus-Office de tu PC (Windows, Linux o macOS) en la Wi‑Fi, desde internet con un código `NEXUSR1:` o por **VPN cifrada WireGuard** con un código `NEXUSV1:` (en el PC: *Red COOP → VPN cifrada → GENERAR CÓDIGO VPN*). El botón **USAR NEXUS-OFFICE EN ESTE MÓVIL** vuelve a la IA del teléfono. Ver [VPN](VPN.md) y [Acceso remoto](ACCESO_REMOTO.md).

- **Nueva en la 4.6: Agente IA en Kotlin** (`…-android-kotlin.apk`, beta): la misma app reescrita sin Python, que arranca en segundos, pesa unos 40 MB más los motores y trae **Termux** como ordenador de los agentes (dentro hacen todo; para salir de Termux te piden permiso). Se instala junto a la autónoma. Ver [Agente IA en Kotlin](ANDROID-KOTLIN.md).

Se sigue publicando la app ligera `Nexus-Office-2.2.0-android-vpn.apk` (Android 7 o superior) para móviles que no pueden con la IA local y solo quieren usar la del PC.

1. Copia la APK al móvil o descárgala desde el PC de la oficina (*Sistema → Descargas*) o desde la web de descargas.
2. Ábrela. Android pedirá permiso para **instalar apps desconocidas** desde esa app (el navegador o el gestor de
   archivos): concédelo.
3. Si tenías una autónoma anterior a la 2.0 o la app Nexus-Office 1.3, desinstálala antes: estaban firmadas con otra clave. Desde la 2.0 se actualiza encima sin perder nada.

## Modelo de IA elegido según tu equipo

Al instalar, Nexus-Office **evalúa el hardware** (memoria, tarjeta gráfica, procesador) y elige el mejor modelo de cada tipo
que funciona con fluidez en ese equipo:

| Tipo | Para qué | Modelos posibles |
|---|---|---|
| Chat y visión | Conversar, razonar y entender imágenes | Qwen3‑VL 2B Thinking (1,5 GB, desde 3 GB de RAM), 4B (2,8 GB) u 8B (5,5 GB, con GPU de 8 GB o más) |
| Documentos | Buscar y ordenar tu biblioteca y la memoria | Qwen3‑Embedding 0.6B (639 MB) |
| Voz | Leer las respuestas en voz alta | Piper, voz española (61 MB) |
| Imagen | Generar imágenes (solo con la opción *todos*) | SDXS‑512 en CPU; SD‑Turbo o SDXL‑Turbo con más memoria o GPU |

Si hay internet, los descarga al momento. **Sin internet**, el instalador solo muestra la recomendación y Nexus-Office
funciona igualmente con su núcleo integrado (herramientas, memoria, imagen compuesta a partir del prompt, música y la voz del
navegador). Los modelos se descargan después, cuando haya red, desde **Modelos → Recomendados** (el marcado con ★) o
desde la terminal:

```bash
venv/bin/python3 -m nexus modelos                  # muestra el equipo y el modelo elegido de cada tipo
venv/bin/python3 -m nexus modelos --descargar      # y los descarga (chat, documentos y voz)
venv/bin/python3 -m nexus modelos --descargar --todos   # también el de imagen
```

En Windows, `venv\python.exe` en lugar de `venv/bin/python3`; con el `.deb`, `nexus-office modelos --descargar`.

## Arranque automático

Con el **arranque automático**, Nexus-Office se inicia solo al encender el equipo, sin ventana, y se reinicia si falla. Es
lo recomendable en el PC de la oficina, para que los móviles y los demás equipos lo encuentren siempre.

- Se activa al instalar (opción *Arrancar Nexus-Office como servicio* en Windows, `--servicio` en Linux y macOS) o después,
  en **Sistema → Arranque automático** → **INSTALAR SERVICIO** (modo administrador). Marca *accesible desde la red
  local* si lo vas a usar desde otros dispositivos.
- Con el servicio en marcha, el acceso directo solo abre el navegador: no arranca un segundo Nexus-Office.
- En la app **Nexus-Office autónomo**: *Sistema → Arranque automático* → **ARRANCAR AL ENCENDER**.
- Para quitarlo: **QUITAR** en el mismo panel (o **DESACTIVAR** en la app). Nexus-Office sigue instalado.

Detalles por sistema, comandos y problemas frecuentes: [Servicio](SERVICIO.md).

## Descargar los instaladores desde el móvil

El PC de la oficina puede repartir los instaladores a los demás equipos y móviles de la red, sin cables ni memorias
USB:

1. En el PC donde corre Nexus-Office, copia la carpeta de instaladores (`windows/`, `linux/`, `macos/`, `android/`…) dentro
   de la carpeta `descargas` de los datos de Nexus-Office: `data/descargas/` (con el `.deb`, `~/.local/share/nexus-office/descargas/`).
   La ruta exacta aparece en el panel mientras está vacío.
2. Nexus-Office tiene que ser accesible desde la red: servicio con *accesible desde la red local*, o *Red COOP → Conectar
   dispositivos → Permitir acceso desde la red*.
3. Desde el móvil o el otro PC, abre Nexus-Office (en el navegador con la clave de red, o con la app Nexus-Office VPN) y ve a
   **Sistema → Descargas**.

La lista marca con **anfitrión** el instalador del equipo donde corre Nexus-Office y con **este dispositivo** el que
corresponde al móvil o PC desde el que miras. Pulsa **DESCARGAR**. En la app Android, eliges dónde guardar el fichero;
después ábrelo para instalarlo.

## Avatares animados por agente

Cada agente tiene su **avatar animado** (formato Muse, el sistema de avatares de «9000 tokens»): una imagen y un clip
por estado (despertando, en reposo, pensando, esperando a sus ayudantes, creando algo y ¡hecho!). En la pestaña
**AVATARES** eliges el de cada agente, lo retocas (peinado, colores, gafas…), creas uno desde una foto, un dibujo o una
petición a la IA, e importas o exportas paquetes Muse (.zip). El agente se ve con la **estética de su avatar** en el
chat, en su despacho y en la sala de reuniones del salón. Ver [AVATARES-ANIMADOS.md](AVATARES-ANIMADOS.md).

**Miniaturas** (4.9): cada avatar tiene su miniatura, una por estado y otra **recortada sin fondo** (PNG
transparente). En el editor las descargas a 256 o 512 px, sin fondo o todas en un ZIP; en *AVATARES > Miniaturas de
los agentes* ves una **hoja** con todos o te bajas el ZIP con las de todos los agentes. Los clips y las miniaturas se
preparan solos en segundo plano al crear o retocar un avatar, así que el chat y el editor ya no esperan.

El **salón** se ve más real: la luz sigue la hora del equipo (mañana, día, atardecer y noche con las lámparas
encendidas), entra el sol por la ventana con motas de polvo, los personajes proyectan sombras suaves, la mesa refleja
la ventana y cada personaje se genera a partir de su avatar (4.9.1): con una foto de cara se dibuja con su piel, su
pelo (y su largo), sus ojos, su barba y su ropa; con una foto de cuerpo entero o un paquete sale el propio personaje
del avatar pasado a dibujo. Ya no se pega la cara recortada.

## Lo nuevo de la 4.3

- **Turnos de modelos** (Sistema): si la memoria no da para todos los modelos a la vez, se cargan según el paso del
  trabajo para que cada uno tenga toda la memoria. Ver [Turnos de modelos](TURNOS.md).
- **FreeLLMAPI** (Ajustes): endpoint con los planes gratis de muchos proveedores de IA, incluido en los instaladores
  de escritorio; viene como modelo principal y arranca sola (si no puede contestar, contesta el modelo local). Ver [FreeLLMAPI](FREELLMAPI.md).
- **HERRERO**: oficina de estructuras metálicas con Efesto: entiende la petición, calcula con el CTE y el Eurocódigo 3
  y entrega despiece, corte, soldaduras, planos CAD, DXF, SketchUp, render, memoria y presupuesto. Ver [Herrero](HERRERO.md).

## Lo nuevo de la 4.2

- **MUNDO**: lo que pasa en el mundo (terremotos, desastres, aviones, barcos, tiempo, satélites, noticias, mercados...)
  por categoría y país, con los intervalos que elijas. Los agentes lo consultan solos. Ver [Mundo](MUNDO.md).
- **TERMINAL DE BOLSA** (dentro de BOLSA): opciones con griegas, riesgo y estrés de carteras, valoración por DCF,
  cribas, alertas, expedientes e informes oficiales. Ver [Bolsa](BOLSA.md#terminal-financiero).
- **TERMINAL IA** (administrador): consola, intérprete, ficheros y un agente que programa en tu equipo. Ver
  [Terminal IA](TERMINAL.md).
- En BOLSA, **NOTICIAS** del valor con su sentimiento y el panel **Bróker** (administrador): órdenes apuntadas a mano o
  enviadas a Alpaca en papel, siempre escribiendo CONFIRMO. En Vídeo, **EDITOR DE VÍDEO** en el navegador. En la app
  Android, **Usar el GPS de este móvil** (Ajustes > Ubicación).
- Arranca antes, sobre todo en Windows. Resumen completo en [Novedades de la 4.2](NOVEDADES-4.2.md).

## Uso diario (modo sencillo)

El modo **USUARIO** (arriba a la derecha) muestra solo lo necesario. Nada de lo que hagas en este modo puede romper la configuración avanzada.

### La barra superior
Las cuatro píldoras de arriba son menús que se abren con un toque y muestran lo que tu equipo tiene de verdad:

- **IA**: el motor (llama.cpp, el integrado, Ollama, LM Studio…), dónde corre (CPU, GPU o NPU, solo las que hay) y el modelo activo. Con **dos o más GPU** eliges en cuál va el modelo; las tarjetas «de software» (llvmpipe, lavapipe, SwiftShader) no aparecen porque irían más lentas que la CPU.
- **PERFIL**: el perfil de hardware (*Automático*, *Rendimiento*, *Equilibrado*, *Modelo grande*, *Ahorro*, *Solo CPU* o los tuyos). Cada perfil fija motor, acelerador, modelo, contexto, capas en la GPU y si la memoria de la conversación (caché KV) va en la VRAM o en la RAM. **Editar perfiles** crea o cambia los tuyos.
- **MEMORIA**: el modelo de *embeddings*, cuánto sabe Nexus-Office y cómo lee las páginas web (*Automático*, *Siempre como navegador* o *Nunca*).
- **RED**: la red COOP, el acceso desde la red local y, en el móvil, **Conectar a mi ordenador**.

En el móvil el menú se abre a pantalla completa con pestañas.

### Chat

El botón **HILO** guarda notas fijas y el resumen de las conversaciones largas (ver [Novedades de la 4.1](NOVEDADES-4.1.md),
donde también están la ubicación, MCP, el laboratorio de bolsa, el vídeo y el laboratorio beta).
- Escribe y pulsa **Enter** (Shift+Enter = nueva línea). El selector de la izquierda elige agente; *Automático* deja que Nexus-Office decida.
- **📎** adjunta imágenes (también puedes pegarlas): Nexus-Office las describe, lee texto (OCR) y responde preguntas sobre ellas.
- **🎤** habla; **🔊** activa la lectura en voz alta de las respuestas.
- **Modo en vivo** (botón de ondas junto al micrófono): conversación por voz manos libres. Hablas, Nexus-Office te escucha, responde en voz alta y vuelve a escuchar. Si hablas mientras responde, se calla y te atiende (*interrumpir hablando*). **PAUSAR** y **TERMINAR** abajo. Para ir rápido responde sin razonar y en frases cortas (como máximo `live.max_tokens`, 400 por defecto; `live.reasoning: true` le deja razonar un poco). Escucha con Whisper local si está instalado, con la voz del sistema en la app Android o con el reconocimiento del navegador (Chrome, Edge, Safari). El micrófono del navegador solo funciona en este mismo equipo o por https.
- Bajo cada respuesta: **👍 / 👎** enseñan a Nexus-Office qué te gusta (aprende ejemplos, lecciones y la longitud preferida), **🔊** lee, **⧉** copia.
- Las líneas verdes “⟡ aprendido” muestran lo que acaba de memorizar de ti.
- Si un agente necesita una herramienta con riesgo, aparece una tarjeta **APROBACIÓN REQUERIDA**: tú decides.

Prueba: *«Me llamo Ane y me gusta el surf»*, *«¿Qué sabes de mí?»*, *«Genera una imagen de un faro bajo la tormenta»*, *«Compón una música relajante»*, *«Cuánto es 2^16 / 7»*.

### El avatar
A la derecha del chat está el **núcleo cognitivo**: cada punto es algo que Nexus-Office ha aprendido (personas, lugares, gustos, conceptos) y las líneas son relaciones. Cambia de color según su estado: cian (en línea), violeta (pensando), ámbar (herramienta), magenta (hablando, late con la voz), verde (escuchando).

En *Ajustes > Avatar* puedes **buscar y descargar avatares 3D gratuitos** de Internet: cientos de avatares VRM de Open Source Avatars (casi todos CC0), los modelos de referencia de VRM Consortium, Khronos y three.js, y modelos con licencia Creative Commons de Sketchfab (para descargar de Sketchfab hace falta la clave de API gratuita de tu cuenta). Lo descargado queda en tu equipo con su autor y su licencia, y se puede elegir como avatar en cualquier momento, también sin conexión.

El avatar 3D se encuadra solo, sea del tamaño que sea el modelo descargado: en el chat siempre se ve entero dentro de su hueco. Ver [AVATAR.md](AVATAR.md).

### Salón
Representación gráfica de los agentes reunidos. Mira cómo conversan, cómo se delegan tareas y qué habilidades han demostrado. Pulsa **Convocar reunión** o escribe algo en el salón. Mientras dura una reunión el botón muestra *REUNIÓN EN CURSO…* y no se puede convocar otra encima. La **Transcripción** recoge todo lo dicho y funciona igual en ordenador, móvil y tableta.

La pestaña **DESPACHOS** muestra a cada agente en su despacho haciendo lo que hace de verdad en ese momento: piensa con un café, escribe, busca en internet, lee, dibuja con el lápiz, compone con los cascos, habla por teléfono con el Profesor o sale por la puerta hacia la reunión del salón. La ventana sigue la hora real y la pantalla de la pared muestra el trabajo en curso.

Cada personaje, **tú incluido**, puede ser mujer u hombre: el de cada agente en *Agentes → editar → Sexo* y el tuyo en *Ajustes → Tu personaje*. Cambia peinado, complexión, barba, pestañas y labios. Ver [SALON.md](SALON.md).

### Núcleo
Explora tu grafo de conocimiento en 3D (arrastra para girar, rueda para acercar), busca recuerdos, borra los que no quieras y enséñale datos nuevos.

### Estudio
Genera imágenes y música, analiza imágenes y revisa la galería.

### Bolsa
Mesa de bolsa **simulada** para practicar sin dinero: cartera ficticia de 10.000 €, órdenes a mercado, limitadas y stop, comisiones, impuestos, cambio de divisa y deslizamiento. **Con conexión, los precios son cotizaciones reales** (Yahoo Finance, con el retraso de cada bolsa; CNBC, Google Finance, Stooq, Coinbase y Kraken de respaldo, también para los gráficos) y el cambio de divisa es el real; sin conexión la mesa sigue simulada desde el último precio real, solo con la bolsa abierta (en su hora local y con sus festivos). Nunca se usa dinero ni se envían órdenes reales, y nada de esto es asesoramiento financiero.

El **agente de bolsa autónomo** gestiona su propia cartera simulada con esos datos reales: analiza cada valor (medias de 20 y 50 sesiones, RSI, momento y volatilidad), arriesga como mucho el 1 % del patrimonio por operación, pone un stop de protección y lo sube cuando el precio sube, vende en el objetivo o si se rompe la tendencia, y aprende de sus operaciones cerradas. Su diario explica por qué compra, vende o espera, y la curva de patrimonio y los gráficos de cada orden se ven en vivo. Se ajusta (o se para) en la vista Bolsa o con `POST /api/bolsa/agente`. Con el perfil *Bolsa e inversiones* los agentes de la oficina también usan la mesa. Una cartera **real** solo sirve de seguimiento: ninguna orden se ejecuta sin que escribas `CONFIRMO`, y Nexus-Office no se conecta a ningún bróker. Ver [BOLSA.md](BOLSA.md).

### Herrero
Oficina técnica de **estructuras metálicas**: escribe el encargo con sus medidas («porche de 6 x 4 m y 2,6 m de altura, galvanizado», «escalera de 3 m de altura», «entreplanta de 6 x 4 m para almacén») y pulsa *CALCULAR PROYECTO*. Obtienes los perfiles recomendados con sus comprobaciones, el despiece con marcas, la lista de corte en barras de 6 o 12 m, las soldaduras con su símbolo, el plano de montaje, la vista isométrica, un PDF de 3 hojas, el CSV del despiece y una imagen realista. Funciona en el móvil y sin conexión. *Preguntar a la oficina* abre una conversación con el agente Herrero sobre el proyecto. Es un predimensionado para presupuestar y preparar el taller: la obra necesita la firma de un técnico competente. Ver [HERRERO.md](HERRERO.md).

**Con Efesto** (desde la 4.8, activado por defecto con *Usar Efesto*): escribe la petición y pulsa *ENTENDER* para ver
**Lo que he entendido** (cada dato con su origen: de tu texto, valor habitual o cambiado por ti) y corregirlo, o
*CALCULAR PROYECTO* directamente. El resultado trae el render 3D, la isométrica y pestañas con el cálculo, el despiece,
el optimizador de corte, chapas y tornillería, soldadura, montaje, presupuesto, normativa y todos los ficheros:
proyecto en PDF, planos A3 (también para plotter), DXF, modelo para SketchUp, CSV, memoria y apartados por separado
para cada destinatario. *GUARDAR PROYECTO* lo guarda con cliente y obra en *Proyectos de Efesto*, y el *Prontuario*
busca cualquier perfil. En el ordenador, *ABRIR EFESTO COMPLETO* abre la app de Efesto (editor gráfico, importar
planos y facturas, precios, distribuidores y foto con IA), que comparte proyectos y precios con la pestaña.

### Modelos
En modo usuario verás los **recomendados para tu equipo** con una etiqueta: *ideal*, *compatible*, *pesado* o *no cabe*. Si el instalador no pudo descargar el modelo elegido (por ejemplo, sin internet), pulsa **Descargar** en el marcado con ★ y después **Activar**. Descarga también el modelo de **embeddings** (Qwen3-Embedding, 639 MB): mejora la búsqueda en tu biblioteca y en la memoria y se activa solo.

### Ajustes
Nombre del asistente, idioma, estilo de respuesta (breve/equilibrado/detallado), agente por defecto, memoria, voz, velocidad de voz, avatar y color de acento.

En modo administrador aparece el **Gestor de conocimiento**: lo que Nexus-Office sabe de ti y es común a todos los agentes, lo que sabe cada agente de su especialidad, importar grafos y leer un ZIP. Ver [MEMORIA.md](MEMORIA.md).

Puedes **importar como conocimiento un grafo de cualquier formato** (Gephi, Cytoscape, Neo4j, RDF/OWL, Excel, Mermaid, mapas mentales, la base de otro Nexus-Office…): usa el botón **IMPORTAR GRAFO DE CONOCIMIENTO** de la *Biblioteca RAG* (va al grafo elegido en «Importar en»), suéltalo en *Gestor de conocimiento > Importar / exportar*, pídeselo a un agente en el chat o usa `python -m nexus grafo importar fichero`. El formato se reconoce solo y lo importado se suma a lo que Nexus-Office ya sabe. Ver [GRAFOS.md](GRAFOS.md). Para probarlo, los paquetes traen en `ejemplos/grafo-wikipedia-es/` un **grafo multicapa de la Wikipedia en español** (temas, artículos, enlaces y hechos de Wikidata): `python -m nexus grafo importar ejemplos/grafo-wikipedia-es/grafo.graphml --en auto`.

En `ejemplos/resumen-proyecto/` está **Nexus-Office-resumen.md**, un resumen de todo el programa. Súbelo a la **Biblioteca** y los agentes sabrán responder preguntas sobre el propio Nexus-Office.

Nexus-Office recuerda las pautas que le pidas («no uses emojis», «respóndeme siempre con ejemplos», «llámame Joseba») y todos los agentes las respetan.

### Profesor (IA online)
El agente **Profesor** enseña y resuelve dudas. Si un administrador pone en *Ajustes → Profesor* la clave de una IA online (Google Gemini, ChatGPT, Perplexity, Claude, Mistral, DeepSeek, Groq, OpenRouter u otra compatible con OpenAI), el Profesor la usa; si no, responde con el modelo local. Los demás agentes le preguntan cuando no saben algo y guardan la lección en su memoria. Ninguna otra parte de Nexus-Office usa la IA online, y la clave nunca se muestra. Desde la terminal: `curl -X PUT -H "X-Admin-Token: ..." -H "Content-Type: application/json" -d '{"proveedor":"gemini","clave":"..."}' http://127.0.0.1:8775/api/nube`.

### Dispositivos: luces, reloj y Pico W
Nexus-Office reparte su estado (escuchando, pensando, hablando...) a las **luces NexusLED** (ESP32 con tiras WS2812/SK6812), al **reloj NexusWatch** (ESP32-2424S012C) y al **avatar de bolsillo NexusPico** (Pico W con pantalla de tinta). En *Dispositivos* buscas las luces de tu red, eliges efectos y brillo, y cambias de **modo** (Normal, Manos libres, Silencio, Concentración, Rendimiento, Ahorro, Noche) desde el ordenador, el móvil o el reloj. El reloj muestra qué hace cada agente. Desde *Dispositivos > Grabar firmware* (o con `python firmware/flash.py`) se graba el firmware por USB sin internet: los binarios y esptool vienen en la carpeta `firmware/` del paquete, y Nexus le pone la Wi-Fi y su dirección. Ver [DISPOSITIVOS.md](DISPOSITIVOS.md).

### Motor y acelerador
Al abrir Nexus-Office puedes elegir el motor de IA y si usa la CPU, la GPU o la NPU, probarlo y ver dónde ha quedado el modelo de verdad. Después lo cambias cuando quieras en los menús **IA** y **PERFIL** de la barra superior. Ver [ACELERADOR.md](ACELERADOR.md).

### Leer páginas web como un navegador
Muchas webs se pintan con JavaScript y por debajo están vacías. Cuando la Biblioteca, *URL a PDF* o un agente leen una de ellas, Nexus-Office la abre con el Chrome, Edge o Chromium del equipo, sin ventana, y se queda con lo que verías tú. Usa un perfil propio que se limpia antes de cada lectura y solo llega a direcciones públicas. Se elige en el menú **MEMORIA**. Ver [RAG.md](RAG.md).

### Usarlo desde el móvil, tablet o consola
Nexus-Office tiene que escuchar en la red local: instala el [arranque automático](#arranque-automático) con *accesible desde la red local*, activa *Red COOP → Conectar dispositivos → Permitir acceso desde la red* o arráncalo con `--host 0.0.0.0`. Después abre `http://IP-DEL-PC:8775` desde el navegador del otro dispositivo e introduce la **clave de red** que aparece en *Conectar dispositivos*. Puedes **instalarlo como app** (PWA) desde el menú del navegador, o usar la **app Nexus-Office** (menú **RED → Conectar a mi ordenador**).

La interfaz se adapta sola al dispositivo:

- **Móvil:**
  - Chat, Salón, Núcleo y Estudio están en la barra inferior. El resto de secciones está en **Más** (⋯).
  - El avatar aparece en una franja sobre el chat. Se pliega con el botón de la persona y se recoge solo al abrir el teclado.
  - Intro hace un salto de línea; para enviar, pulsa el botón de enviar.
  - En horizontal, las secciones pasan a una barra lateral.
- **Tablet:** el avatar va arriba en vertical y a la derecha en horizontal.
- **Desde fuera de casa:** en la app Android, *Conectar desde internet* y pega el código que te dé el administrador. Más detalles en [Acceso remoto](ACCESO_REMOTO.md).
- **App Android:**
  - El botón **Atrás** cierra menús y diálogos y vuelve al chat antes de salir.
  - Las barras del sistema toman el color del tema.
  - **Cambiar de servidor** está en **Más**.
- **Móviles modestos:** se desactivan los efectos pesados para que todo vaya fluido.

Si prefieres otro diseño, cámbialo en *Ajustes → Diseño de la interfaz* (Automático, Móvil, Tablet o Escritorio). El cambio solo afecta a ese dispositivo.
