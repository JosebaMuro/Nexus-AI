# Cambios

## Agente IA 4.9.2: las fuentes del Mundo vuelven a llegar y la app Kotlin no se duplica al reiniciar (2027-01-01)

- **Alertas de desastres (GDACS)**: su RSS lo tapa ahora un antibot que devuelve una página de JavaScript. Se usa la
  API de GDACS (las alertas en curso de los últimos diez días) y el RSS queda de respaldo. En las dos ediciones.
- **Noticias de tus países (GDELT)**: una sola consulta con todos los países en vez de una por país, que acababan en
  «HTTP 429» y «GDELT no ha respondido para ningún país». En las dos ediciones.
- **App Kotlin**:
  - Cada servidor tiene un **freno**: si contesta «demasiadas peticiones» (429) se respeta la espera que pide, y si
    no responde se deja en pausa un rato, en vez de volver a pedirle cada pocos segundos (calendario económico,
    resultados empresariales, tipos de interés).
  - Las respuestas se piden comprimidas, como en el escritorio: sin eso Nasdaq y FRED se quedaban colgados.
  - Si FRED no responde, la curva de tipos sale de los datos diarios del **Tesoro de EE. UU.** y el VIX de las
    cotizaciones.
  - Una misma consulta de mercado se pide una sola vez aunque la hagan a la vez la terminal, el agente y el Mundo.
  - El registro apunta el primer fallo de cada fuente o un error nuevo, no cada reintento.
  - **Reintentar o Reiniciar** mientras arrancaba dejaba el núcleo anterior vivo: quedaban dos o más con su Mundo y
    su agente de bolsa pidiendo lo mismo (líneas repetidas y «listo» varias veces). Ahora arranca y para en orden y
    al parar se detienen también el Mundo y el agente de bolsa.

## Agente IA 4.9.1: el salón genera cada personaje a partir de su avatar (2026-12-29)

- En el salón y los despachos los personajes ya no llevan la **cara de la foto recortada y pegada** sobre un cuerpo
  dibujado: se **generan a partir del avatar**.
- **Fotos de cara**: se sacan de la foto los rasgos (piel, color y largo del pelo, color de ojos, barba y ropa) y el
  personaje se dibuja con ellos, en el mismo estilo que los demás. El color del pelo ya no se confunde con la frente
  y la ropa del color del fondo no se toma por ropa. Los avatares de antes se vuelven a mirar solos al arrancar.
- **Fotos de cuerpo entero y paquetes**: su **figura**, el propio personaje del avatar entero, recortado sin fondo y
  pasado a dibujo (colores planos y contorno), en una tira animada (reposo y hablando) que se hace en segundo plano.
  Se usa la foto original entera, así el recorte cuadrado no le quita la cabeza ni los pies. Sin marcas de la cara,
  la cabeza se busca arriba de la silueta.
- La app Kotlin tampoco manda la cara recortada al salón.

### Importar grafos de conocimiento desde la Biblioteca

- En **NÚCLEO > Biblioteca RAG**, junto a «Importar conocimiento de dominio (.zip)», está el botón **IMPORTAR GRAFO
  DE CONOCIMIENTO**: un grafo en cualquier formato (JSON, CSV de nodos y aristas, Excel, GraphML, GEXF, GML, DOT,
  RDF/Turtle, Cypher, Mermaid, SQLite, ZIP…), uno o varios ficheros a la vez. El formato se reconoce por el contenido
  y lo importado se fusiona con lo que ya sabe, en el grafo general o en el del agente elegido en «Importar en».
  Antes solo se podía desde el gestor de conocimiento, más abajo. Igual en la app Kotlin.

## Agente IA 4.9.0: miniaturas de los avatares y un salón más real (2026-12-29)

### Miniaturas

- Cada avatar tiene su **miniatura**, una **por estado** y otra **recortada sin fondo** (PNG transparente). En el
  editor se descargan a 256 o 512 px, sin fondo o todas en un ZIP; las de los estados sustituyen a los botones.
- *AVATARES > Miniaturas de los agentes*: **hoja** con la miniatura y el nombre de cada agente y **ZIP** con las de
  todos (con la hoja). Rutas `/{id}/miniatura`, `/{id}/miniaturas`, `miniaturas.zip` y `hoja.png`.
- Las listas (pestaña AVATARES y tarjetas de AGENTES) cargan miniaturas ligeras de 96/192 px en lugar de la imagen
  grande.
- La app Kotlin sirve las mismas rutas; allí las miniaturas, el ZIP y la hoja salen en SVG (en el móvil no hay
  Pillow) y el recorte de las fotos es un óvalo difuminado.

### Más rápido

- Un clip dibujado tarda menos de la mitad: el cuerpo se dibuja una vez por clip, las caras repetidas salen de una
  caché, solo se gira el recorte de la cabeza y lo semitransparente se mezcla solo en su caja.
- Los clips y las miniaturas se preparan **en segundo plano** al crear o retocar un avatar y, al arrancar, los de
  versiones anteriores: abrir el chat o el editor ya no espera a que se generen.

### Un salón más real

- La luz sigue la **hora del equipo**: mañana, día, atardecer y noche (estrellas y luna en la ventana, apliques
  encendidos que iluminan la sala y la mesa).
- Rayo de sol por la ventana con **motas de polvo**, oclusión en las esquinas y junto al suelo, brillo del barniz,
  **reflejo** de la ventana en la mesa y **sombras suaves** de cada personaje alejadas de la ventana; viñeta suave.
- Los avatares de foto llevan su **cabeza recortada** con la silueta (pelo incluido, sin el círculo con borde),
  sombreada con la luz de la sala; las caras de versiones anteriores se recortan otra vez solas.
- Los despachos comparten las sombras y el tinte de la hora. Con *bajo consumo* solo queda el tinte.

## Agente IA 4.8.0: app Kotlin completa, Efesto en Herrero y avatares más a mano (2026-12-28)

### App Android en Kotlin (fase 4: ya no queda nada pendiente)

- **Mundo** en Kotlin: las mismas fuentes públicas por categoría y país (sismos, fenómenos naturales, incendios,
  vuelos, satélites, lanzamientos, tiempo, radio, fauna, mercados...), su resumen, su base de datos y sus herramientas
  para los agentes.
- **Terminal IA** sobre Termux: sesiones con carpeta y variables que se conservan, salida en directo, procesos en
  segundo plano, ficheros con deshacer, búsqueda, tareas, AGENTS.md, modo plan y código en Python, JavaScript o HTML.
- **Instaladores sin conexión**: el catálogo de la Release se descarga una vez (con SHA256 y reanudación), se importa
  y se reparte a los demás equipos por la red local desde el móvil (incluida la propia APK Kotlin).
- **Red**: LAN virtual cifrada **compatible con el escritorio** (mismo scrypt + AES-256-GCM e invitación `NEXUS1:`):
  chat, ping, inferencia y agentes remotos, memoria y herramientas compartidas. **Acceso remoto HTTPS** (TLS 1.3,
  certificado ECDSA P-256 propio anclado por huella) con dispositivos emparejados por código, UPnP, asistente del
  router y comprobación desde internet. La red local (otros dispositivos de casa con la clave de red) se activa desde
  la app. La VPN WireGuard sigue siendo del escritorio: el panel lo explica.
- **Dispositivos**: luces NexusLED (búsqueda en la red, control y estado en directo por UDP), reloj, modos (normal,
  manos libres, silencio, concentración, rendimiento, ahorro, noche) y vista previa del Pico W. Grabar firmware por USB
  sigue siendo del escritorio.
- **MCP en los dos sentidos**: servidor `POST /mcp` con las herramientas de la app y cliente de servidores MCP externos
  (los de orden se arrancan dentro de Termux; los de URL van por la red).
- **Herramientas propuestas por los agentes** (Forjador): mismo formato que el escritorio (`TOOL` y `run(args, ctx)`),
  se prueban y se aprueban en HERRAMIENTAS y se ejecutan con el Python de Termux, dentro del sandbox. Se comparten por
  la LAN virtual entre PC y móvil.
- Se encienden los agentes Artista, Forjador, Profesor y Herrero, que en la 4.7 esperaban su fase.

### Avatares animados, más a mano

- La 4.7.0 traía los avatares animados por agente, pero asignarlos y crearlos pedía el modo administrador, así que
  en modo usuario no se veía cómo poner un avatar a cada agente, y el chat seguía con la geisha. Ahora:
  - cualquier usuario asigna, crea, importa y retoca avatares (solo importar desde una carpeta del equipo pide
    administrador);
  - el chat muestra por defecto el avatar animado del agente que contesta (una vez; si elegiste grafo o modelo propio,
    se respeta);
  - accesos directos: botón **AVATAR** y miniatura en cada agente (pestaña AGENTES), **AVATARES DE LOS AGENTES** en
    el salón y en *Ajustes > Avatar*, y **Asignar a** dentro del editor de cada avatar.

### Efesto en la pestaña Herrero

- La pestaña **HERRERO** lleva dentro **Efesto 4.4.0** (la última versión del proyecto Herrero,
  https://github.com/josebamuro/herrero): su motor nativo (Dart compilado, el mismo de la app Efesto) entiende la
  petición, enseña **«Lo que he entendido»** con el origen de cada dato y deja corregir la ficha, y calcula **13
  tipologías** (nave, marquesina/porche/pérgola, entreplanta, escalera, pasarela, barandilla, cubierta de cerchas,
  torre o bancada, estantería de carga, cancela, valla, pórtico de polipasto y poste).
- Resultado por pestañas: resumen, cálculo (aprovechamiento η), despiece, **optimizador de corte** (barras de 12 y 6 m,
  retales y merma), chapas y tornillería, soldadura, montaje, **presupuesto** con la base de precios de Efesto,
  normativa y ficheros: **proyecto en PDF**, **planos CAD A3** (color y plotter), **DXF 2D**, **modelo 3D en DXF y
  SketchUp 2017 (.dae)**, **render 3D con sombras**, isométrica, despiece y presupuesto en CSV, memoria de cálculo y
  **apartados por destinatario** (resumen, cálculo, materiales, fabricación, soldadura, montaje, planos y presupuesto).
- **Proyectos de Efesto** (guardar con cliente y obra, abrir, borrar) y **prontuario de 37 series de perfiles**. La
  pestaña usa la carpeta de datos de la app Efesto del equipo: proyectos y base de precios son los mismos.
- En Windows y Linux viene además la **app completa de Efesto** (botón *ABRIR EFESTO COMPLETO*): editor gráfico 2D/3D,
  importar planos y croquis, facturas y tarifas, distribuidores cercanos y foto con IA.
- El **agente Herrero** calcula con Efesto (deja PDF, planos, DXF, SketchUp, render, CSV y memoria en
  `outputs/herrero/`); el motor clásico sigue de respaldo y a petición (`motor: clasico`).
- Si hay clave de FreeLLMAPI, Efesto la usa como endpoint de IA para entender mejor la petición.
- **Android**: el mismo motor va dentro de la APK autónoma y de la **app Kotlin** (snapshot AOT de Dart para ARM64 con
  la glibc de Termux, unos 18 MB): en la app Kotlin la pestaña Herrero y el agente Herrero dejan de estar pendientes.
  No se reescribe en Kotlin: el cálculo ya tarda 7-9 ms y Kotlin no lo mejoraría (ver docs/HERRERO.md).
- Empaquetado: `packaging/fetch_efesto.py` (Release de Efesto en Windows y Linux; compilado del código en macOS y
  Android); la prueba de humo de cada instalador arranca Efesto y calcula una nave con su PDF.

## Agente IA 4.7.0: avatares animados por agente y app Kotlin con RAG, medios, oficina y bolsa (2026-12-27)

### App Android en Kotlin (fases 2 y 3)

- **Biblioteca RAG completa** en Kotlin: ingesta de documentos, fragmentos, búsqueda híbrida, grafo de conocimiento y
  rastreo web (también por lista de URLs).
- **Imagen, música, vídeo y voz** sin Python: escenas e imagen procedural, análisis de imágenes, generador de vídeo y
  voces del equipo.
- **Oficina**: perfiles de pymes, salón con reuniones, despachos y grafos por agente.
- **Bolsa**: mesa simulada con datos reales, laboratorio (señales, backtest, Montecarlo, optimizador de cartera, mesa
  de analistas), agente autónomo, noticias y bróker (Alpaca en papel o manual).
- **Terminal de bolsa**: recetas de datos (Nasdaq, Yahoo, TradingView, FRED, SEC EDGAR), opciones, riesgo y estrés,
  valoración DCF, cribas, alertas, expedientes y verificación de cifras, con las mismas herramientas de los agentes.
- **Avatares animados** también en la app Kotlin: los retratos y sus clips se dibujan en SVG animado (sin ffmpeg ni
  Pillow), los avatares de imagen se animan sobre la propia imagen y los paquetes Muse se importan y exportan igual.

### Avatares animados por agente


- **Sistema de avatares de «9000 tokens»** (formato Meta Muse): imagen fija y un clip en bucle por estado (waking,
  idle, connecting, working, waiting_for_subagents, making_something, milestone_level_up) con sus respaldos. Nueva
  pestaña **AVATARES**: crear desde una imagen (se anima en el equipo, sin IA), desde una petición (FreeLLMAPI o el
  modelo de imagen local) o como personaje dibujado; importar paquetes Muse (.zip, carpetas de temas, clips con los
  nombres de la comunidad) y exportarlos con manifiesto, README y SHA256SUMS; editor con cada estado, aspecto,
  imagen, ojos y boca (parpadeo y labios) y clips propios.
- **Un avatar por agente**: cada agente tiene el suyo automático (su personaje con la ropa de su color), que se puede
  retocar o cambiar por cualquiera de la biblioteca (también desde su ficha).
- **Despachos y sala de reuniones con la estética del avatar**: piel, pelo, peinado, ropa, gafas, barba… salen del
  avatar de cada agente y, si el avatar es de imagen, el agente lleva esa cara. También tu personaje.
- **Avatar animado en el chat** (*Ajustes > Avatar > Avatar animado*): el del agente que contesta, que cambia de clip
  según piensa, usa herramientas o termina.
- Clips en MP4 H.264 con ffmpeg y, sin él, en GIF; se generan la primera vez que se ven. Guía: `docs/AVATARES-ANIMADOS.md`.

## Agente IA 4.6.0: app Android en Kotlin con Termux (2026-12-26)

- **Nueva APK `…-android-kotlin.apk` (beta, fase 1)**: Agente IA reescrito entero en Kotlin, sin Python en el móvil.
  Sirve la misma interfaz con un servidor HTTP/WebSocket propio: chat con agentes y herramientas, modelos GGUF
  recomendados y descargas, llama.cpp en NPU → GPU → CPU con autoajuste, memoria y aprendizaje, ajustes con PIN,
  servicio en segundo plano, arranque al encender y GPS. Arranca en segundos y pesa unos 40 MB más los motores
  (la autónoma de Python, 239 MB). Se instala junto a la autónoma (`ai.agente.ia.kotlin`, puerto 8781).
- **Termux dentro de la APK** (bootstrap oficial + proot): es el ordenador de los agentes. Dentro de Termux trabajan
  sin pedir permiso (órdenes, `pkg install`, entornos de desarrollo, internet, ficheros); cualquier acción fuera de
  Termux pide aprobación con una tarjeta que dice el motivo. `python_exec` funciona dentro de Termux.
- Lo que aún no está portado (RAG completo, imagen y voz: fase 2; oficina y bolsa: fase 3; Mundo, Herrero, Terminal
  IA, instaladores y red: fase 4) aparece apagado con el aviso «Aún no disponible en la edición Kotlin».
- La tarjeta de aprobación de herramientas muestra el motivo cuando lo hay (también en el escritorio).
- Guía: `docs/ANDROID-KOTLIN.md`; código y construcción: `android-kotlin/README.md`.

## Agente IA 4.5.0: revisión de rendimiento (2026-12-20)

Revisión del proyecto entero midiendo dónde se pierde el tiempo. Mismas funciones, más rápido y con menos consumo.

- **Oficinas para pymes**: la lista de perfiles (pestaña de oficinas y primer arranque) leía unos 8.000 ficheros
  YAML en cada petición (cada perfil volvía a leer los 76 agentes y los 59 perfiles). Ahora se leen una vez y se
  reutilizan mientras no cambien: de unos 50 s a menos de 1 s en un PC (en el móvil la diferencia es aún mayor).
  Aplicar un perfil también es varias veces más rápido.
- **YAML con libyaml**: agentes, configuración, catálogos e importación de grafos en YAML se leen con el analizador
  en C que ya viene con PyYAML (unas 10 veces más rápido); si no está, se usa el de Python como antes.
- **Conexiones persistentes**: llama-server, el servidor de embeddings, los motores auxiliares de Android (Genie/QNN,
  LiteRT-LM, ONNX GenAI, ExecuTorch), FreeLLMAPI, Ollama, LM Studio y la IA en la nube reutilizan la conexión en
  vez de abrir una nueva (con su TLS) en cada petición: unos 15 ms menos por petición en un PC y bastante más en el
  móvil; con la nube se ahorra el saludo TLS de cada respuesta. Lo local nunca pasa por el proxy del sistema.
- **Base de datos**: SQLite con caché de 16 MB, lectura por mmap, temporales en memoria, espera en vez de error si
  otro proceso escribe y `PRAGMA optimize` al cerrar.
- **Interfaz**: con la pestaña oculta o la app en segundo plano deja de consultar estado, monitor, grafo y bolsa en
  vivo (ahorra batería en el móvil y CPU en el servidor) y se pone al día al volver.
- **Bolsa**: el laboratorio y el análisis de riesgo calculan la desviación típica en coma flotante en vez de con
  fracciones exactas (unas 100 veces más rápido en series largas; el resultado es el mismo salvo redondeo).
- Las pruebas pasan de 3 min 15 s a 1 min 25 s.

## Agente IA 4.4.1: FreeLLMAPI predeterminada y lista para usarse (2026-11-29)

- **FreeLLMAPI es el modelo principal** en los equipos que la llevan incluida (instaladores de escritorio): arranca
  sola al abrir Agente IA, copia su clave única y queda elegida en Ajustes sin pasos manuales. Al actualizar desde
  la 4.4.0 se aplica una vez; el modelo local de antes queda guardado y vuelve con «VOLVER A LOS MODELOS LOCALES».
- **Respaldo local**: si FreeLLMAPI no contesta (arrancando, sin internet o sin claves de proveedores) contesta el
  modelo local sin error y se vuelve a probar al minuto. Ajustes avisa de quién contesta en cada momento.
- La visión, el banco de pruebas, el selector de motor y el autoajuste usan siempre el modelo local.
- La APK no cambia de modelo (no lleva Node.js); sí si se apunta a la FreeLLMAPI de un PC.
- La prueba de humo de cada instalador comprueba que, recién instalado, FreeLLMAPI es el principal, arranca sola y
  tiene su clave.

## Agente IA 4.4.0: FreeLLMAPI como endpoint (2026-11-28)

Detalle en [docs/FREELLMAPI.md](docs/FREELLMAPI.md).

- **FreeLLMAPI incluida** (la pasarela del proyecto «9000 tokens», <https://github.com/tashfeenahmed/freellmapi>):
  cada instalador de escritorio lleva su Node.js y el servidor ya compilado con su panel web, sin descargar nada.
  Junta los planes gratis de muchos proveedores (Groq, Gemini, Mistral, OpenRouter, Cerebras…) en un endpoint `/v1`
  compatible con OpenAI y salta al siguiente cuando uno llega a su límite.
- **Ajustes > FreeLLMAPI**: URL, clave única y modelo (`auto` o uno de la lista), arrancar y parar la incluida,
  panel web, ver modelos, probar, arrancarla al abrir y hacerla accesible en la red local. La clave única se copia
  sola desde la incluida. También sirve una FreeLLMAPI que ya esté en marcha (app de escritorio, Docker, otro equipo).
- **Motor `freellmapi`**: «USAR COMO MODELO PRINCIPAL» o `freellmapi:auto` en el modelo de un agente. Nunca entra en
  el respaldo automático: los modelos locales siguen siendo los de siempre mientras no se elija.
- `python -m nexus freellmapi estado | arrancar | probar` y API `/api/freellmapi/*`.
- La prueba de humo de cada instalador arranca FreeLLMAPI desde el paquete instalado en su propio sistema.

## Agente IA 4.3.1: turnos de modelos con la RAM justa (2026-11-24)

Detalle en [docs/TURNOS.md](docs/TURNOS.md). Esta versión junta en `main` todo lo de la 4.3.0 (oficina Herrero e
instaladores sin conexión, que estaban pendientes de fusionar).

- **Turnos de modelos**: si la RAM (o la VRAM de la GPU dedicada) no da para tener cargados a la vez el modelo de
  texto, el de imagen, la voz y los embeddings, se cargan y descargan según la etapa del trabajo (texto, visión,
  imagen, voz a texto, texto a voz, búsqueda semántica). Antes de cada paso se liberan los modelos que no usa, del
  menos usado al más, y se vuelven a cargar solos cuando hacen falta; un modelo que está trabajando nunca se descarga.
- **Cada paso hace lo mejor que puede con la memoria que tiene**: el texto ajusta el contexto, la imagen usa el VAE
  troceado y, si no basta, baja la resolución, y la voz elige el whisper más grande que cabe.
- La indexación semántica de fondo espera su turno y no echa a ningún modelo.
- **Convive con el Autoajuste adaptativo**: lo anuncia al arrancar, apunta las recargas de cada sesión y, si el modelo
  de texto se recarga demasiado, el siguiente arranque reduce el contexto y recomienda un modelo más pequeño.
- Panel *Sistema > Turnos de modelos* con el estado, los modelos y sus recargas, y el modo `auto` / `siempre` /
  `nunca` (`hardware.alternar_modelos`); API `GET/POST /api/turnos`.
- El motor Transformers ya puede descargar su modelo (antes se quedaba siempre en memoria).

## Agente IA 4.3.0: oficina Herrero de estructuras metálicas (2026-11-16)

Detalle en [docs/HERRERO.md](docs/HERRERO.md).

- **Instaladores sin conexión** (pestaña INSTALADORES, detalle en [docs/INSTALADORES.md](docs/INSTALADORES.md)): la APK
  autónoma lleva dentro la APK cliente, el código fuente, el script de la Ubuntu mínima, el LEEME y los manuales, y
  ofrece la propia APK instalada. Los de escritorio (Windows, Linux, macOS; unos 14 GB, no caben en una APK) se bajan una
  vez de la Release con comprobación SHA256 y reanudación, o se importan de un USB o una carpeta, y desde entonces están
  disponibles sin internet: se guardan en Descargas o se reparten por la wifi o el punto de acceso del móvil con un
  servidor de solo lectura, página de descarga y código QR. También funciona en el escritorio.
- **Pestaña HERRERO y agente Herrero**: una oficina técnica de estructuras metálicas con sus puestos (recepción,
  calculista, despiece, delineante, soldador, montaje y fotografía). A partir de un encargo en lenguaje corriente
  («porche de 6 x 4 m galvanizado») calcula cargas (CTE DB-SE-AE) y perfiles (CTE DB-SE-A / Eurocódigo 3: flexión,
  cortante, flecha, pandeo con las curvas europeas), y entrega despiece con marcas, lista de corte en barras
  comerciales, chapas y anclajes, uniones soldadas con su símbolo ISO 2553, plano de montaje A3 con cotas,
  isométrica, PDF de 3 hojas, CSV e imagen realista.
- Porches y cocheras, pérgolas, naves a dos aguas, entreplantas, escaleras (CTE DB-SUA), barandillas y pasarelas.
- Todo el cálculo y el dibujo son código determinista (sin dependencias nuevas): funciona igual en el móvil, con un
  modelo pequeño o sin modelo. La imagen es un render de la geometría calculada y, si hay modelo de imagen, una
  versión fotográfica a partir de él (stable-diffusion.cpp imagen a imagen).
- Herramientas `herrero_proyecto`, `herrero_perfil` y `herrero_soldadura`; agentes de oficina *Calculista de
  estructuras* y *Delineante de estructuras metálicas* en los perfiles *Estructuras metálicas* y *Herrería y forja*.

## Agente IA 4.2.0: mundo, terminal de bolsa, Terminal IA y lo que faltaba de la C++ (2026-11-15)

Detalle en [docs/NOVEDADES-4.2.md](docs/NOVEDADES-4.2.md).

- **Mundo**: 26 fuentes públicas (terremotos, desastres, incendios, vuelos, barcos, ciclones, tiempo, satélites,
  lanzamientos, noticias, radio, fauna y mercados) ordenadas por categoría y país, con intervalos regulables por
  fuente y un factor global. Vista MUNDO, herramientas `mundo_resumen`, `mundo_consultar` y `mundo_fuentes`, contexto
  automático para los agentes y `nexus mundo` en la terminal ([MUNDO](docs/MUNDO.md)).
- **Bolsa con funciones de terminal financiero**: panel por pregunta, verificación de cifras, opciones con griegas y
  estrategias, VaR y escenarios de estrés, DCF, cribas, informes de la SEC, alertas, expedientes y validación por
  tramos. El agente autónomo no abre posiciones si el VaR de su cartera supera el límite ni compra valores casi
  idénticos a los que tiene ([BOLSA](docs/BOLSA.md#terminal-financiero)).
- **Terminal IA**: consola con sesión, intérprete de Python con memoria, ficheros con deshacer, procesos de fondo,
  modos plan y construir, `AGENTS.md`, habilidades y órdenes propias; agente `terminal`, vista TERMINAL IA y
  `nexus terminal` ([TERMINAL](docs/TERMINAL.md)).
- **Más rápido en Windows y Android**: arranque con el hardware detectado la vez anterior (se revisa en segundo
  plano), prioridad alta y sin EcoQoS en Windows, un hilo por núcleo de rendimiento en procesadores híbridos,
  interfaz comprimida con gzip y código precompilado en el instalador de Windows.
- **Ubuntu mínima**: `packaging/ubuntu/rehacer-ubuntu.sh` rehace la ISO de Ubuntu Server con Agente IA (o cualquier
  proyecto Python) preinstalado como servicio activo en la instalación mínima ([UBUNTU](docs/UBUNTU.md)).
- **Lo que faltaba de la C++ 3.x**: noticias de la mesa de analistas por RSS (Yahoo Finance y Google Noticias) con
  su sentimiento y guardadas para usarlas sin conexión; **bróker** desde la sección Bolsa (solo administrador y
  escribiendo CONFIRMO), apuntado a mano o con Alpaca en papel (el real exige `broker.permitir_real`); **editor de
  vídeo** en el navegador (`/static/video.html`); **GPS del móvil** en la APK autónoma, también con la app cerrada.
  No se porta la capa `hal/` con los pipelines ni la difusión ONNX propia (piezas nativas de la C++).
- **Limpieza**: la edición C++ de referencia sale del repositorio (tag `v3.2.3-cpp`, commit `59fa50d` y zip en la
  Release), con sus flujos de trabajo; las pruebas ya no van dentro de los instaladores.

## Agente IA 4.1.0: lo que faltaba de la edición C++ 3.x (2026-11-13)

Detalle en [docs/NOVEDADES-4.1.md](docs/NOVEDADES-4.1.md).

- **Conversaciones largas**: resumen progresivo, notas fijas y presupuesto por `n_ctx` (botón HILO del chat).
- **Ubicación en tiempo real**: herramienta `ubicacion_actual` y panel en Ajustes (gpsd, GPS por puerto serie,
  Windows, GeoClue, navegador o posición fija); la posición no sale del equipo.
- **MCP**: servidor (`POST /mcp` y `nexus mcp`) y cliente de servidores externos (`mcp_<servidor>_<herramienta>`).
- **Rastreador web**: lista de URLs pegada o en un `.txt`, en cola de dos en dos (`rag.crawl_parallel`).
- **Luz del grafo**: lo que se consulta del grafo para responder se ve recorrer el avatar (evento `graph_trace`).
- **Voces por agente**: voz y velocidad propias de cada agente.
- **Laboratorio de bolsa**: señales, backtest frente a comprar y mantener, mesa de analistas, Montecarlo y reparto
  de cartera; herramientas `bolsa_senales`, `bolsa_backtest` y `bolsa_analistas`.
- **Vídeo**: AVI con las imágenes generadas (zoom lento y fundidos), sin ffmpeg; herramienta `crear_video`.
- **Laboratorio beta**: banco de pruebas (`nexus bench`), tiempos por ruta con `Server-Timing`, opiniones e informe.
- Arreglo: la mesa de bolsa leía su base de datos desde varios hilos sin cerrojo y a veces fallaba con error 500.
- No portado: GPS nativo de Android en segundo plano, bróker en papel y noticias RSS de la mesa, editor de vídeo en
  el navegador, y la capa `hal/` con los pipelines y la difusión ONNX (son piezas nativas de la C++).

## Agente IA 4.0.3: herramientas y agentes sin sandbox (2026-11-13)

- Se quita el **sandbox** en el que se ejecutaban las herramientas y los agentes (lo pidió Joseba):
  - `file_list`, `file_read`, `file_write` y `graph_import` ya no están confinadas a `data/sandbox`: las rutas
    relativas siguen partiendo de esa carpeta de trabajo, pero se aceptan rutas absolutas y con `..`.
  - `python_exec` usa el intérprete normal (sin `-I`) con el entorno completo del servicio.
  - Las herramientas de la comunidad y la prueba de propuestas se cargan y ejecutan en el propio proceso; desaparecen
    `nexus/tools/runner.py` y la opción `tools.sandbox_community_tools`.
  - Las herramientas de GIMP leen y guardan imágenes en cualquier ruta del equipo.
- Se mantiene todo lo demás: políticas por riesgo, aprobaciones, límite de tiempo, auditoría, análisis de propuestas,
  bloqueo de la red local en `web_fetch` y descompresión segura de archivos. La carpeta `data/sandbox` conserva el
  nombre para no romper los proyectos importados. Detalles en [HERRAMIENTAS](docs/HERRAMIENTAS.md#sin-sandbox).

## Agente IA 4.0.2: motores por hardware en el móvil (2026-11-11)

- **App Android**: la APK trae Qualcomm Genie (QNN), LiteRT-LM y ONNX Runtime GenAI, que corren en un proceso nativo
  aparte (el Python de la app no puede cargar bibliotecas de Android), y ExecuTorch por un puente Java de la propia
  app. En un Snapdragon (p. ej. 8 Elite) el modelo puede ir en la NPU Hexagon; en Tensor y Dimensity, en su NPU por
  LiteRT-LM. Antes en el móvil solo estaba llama.cpp.
- **Sistema → Motores**: TensorRT-LLM (solo NVIDIA), OpenVINO GenAI (solo Intel) y MLC LLM ya no salen como «faltan»
  en Android: se muestran aparte como «no aplican a este equipo», con el motivo. Debajo se explica por qué falta cada
  motor que sí aplica.
- **LiteRT-LM**: el catálogo descarga el `.litertlm` compilado para la NPU del SoC del móvil si existe; la NPU solo se
  prueba con esos modelos (con uno general iba directo a fallar antes de pasar a la GPU).

## Agente IA 4.0.1: revisión de configuración, motores, flujos y rendimiento (2026-11-10)

- **llama.cpp con GPU que falla**: si la gráfica no arrancaba, cada mensaje volvía a intentarla, esperaba el fallo y
  caía a la CPU. Ahora sigue en la CPU 10 minutos y entonces la prueba otra vez.
- **Lote físico** (`-ub`) de 1024 tokens con gráfica dedicada de 12 GB o más: el prompt de los agentes se procesa antes.
- **Caché de prompts** de llama-server acotada al 10 % de la RAM (5 % en el móvil), entre 256 MB y 8 GB: por defecto
  reservaba hasta 8 GB y llenaba los equipos de 8-16 GB.
- **Carga de modelos grandes**: se espera hasta 15 minutos mientras llama-server siga escribiendo en su registro.
- **Selector de motor**: entre los modelos medidos que van cómodos (8 tokens/s o más) se elige el mayor y, a igual
  tamaño, el motor más rápido; antes ganaba siempre el modelo más pequeño.
- **Banco**: una respuesta de calentamiento antes de medir; el tiempo de carga se apunta aparte (`carga_s`).
- **Memoria**: al cambiar de motor local se descarga el modelo del anterior (con GPU siempre; sin GPU, si la RAM pasa
  del 50 %), para no tener dos modelos cargados a la vez.
- **OpenVINO**: prioridad a la latencia en CPU y GPU, y los hilos del perfil en la CPU.
- **Instaladores de Linux**: ExecuTorch pasa a instalarse aparte (`nexus setup --all`); arrastraba PyTorch con CUDA y
  los `.run` y `.deb` pesaban 4,5 GB.
- **Actions**: las pruebas de Python corren en cada cambio (Linux y Windows) con caché de pip; un empuje nuevo
  cancela las ejecuciones anteriores de la misma rama; `entrega.yml` falla si un fichero pasa de 2 GB.

## Agente IA 4.0.0: motores de inferencia por hardware (2026-11-10)

La edición Python vuelve a ser la base del proyecto (la C++ 3.2.3 queda como referencia).

- **Capa de motores** (`nexus/motores/`): ONNX Runtime GenAI (CUDA, DirectML, QNN, OpenVINO, VitisAI, CPU), OpenVINO
  GenAI (NPU Intel, iGPU, CPU), LiteRT-LM (NPU Tensor/Snapdragon/MediaTek, GPU, CPU), ExecuTorch, MLC LLM,
  TensorRT-LLM, Qualcomm Genie (NPU Hexagon) y llama.cpp de respaldo. Cada motor prueba sus aceleradores en orden y
  cae al siguiente si uno falla.
- **Matriz por chip** (`chips.py`): Snapdragon, Tensor, MediaTek/Exynos, NVIDIA, AMD, Intel, Apple Silicon y solo CPU.
- **Banco de motores**: `nexus motores banco` o *Sistema → Motores de inferencia → MEDIR* mide tokens/s y tiempo hasta
  el primer token de cada modelo en su motor; desde entonces se usa el más rápido medido en el equipo.
- **Caídas recordadas**: si un driver de NPU o GPU tumba el proceso, esa combinación no se vuelve a usar hasta
  *OLVIDAR CAÍDAS*.
- **Modelos recomendados por motor** (OpenVINO, ONNX, LiteRT-LM, MLC, ExecuTorch, TensorRT-LLM) e importación de
  carpetas de cualquiera de esos formatos.
- Ruedas offline de los motores en el paquete de cada plataforma y paso de setup según el chip.
- Nombre visible «Agente IA» en toda la interfaz.
- Prueba con modelos reales en Actions (`motores-python.yml`) y manual nuevo `docs/MOTORES.md`.

## Nexus-Office 2.2.0: la versión de referencia

Une la 1.9, la 2.0 y lo hecho para la edición C++ 2.1 en Windows, Linux, macOS y Android, sin quitar nada de la
1.8.1. Comparación completa en [docs/NOVEDADES-2.2.md](docs/NOVEDADES-2.2.md).

- **Perfiles de hardware** (motor, modelo, contexto, capas en GPU, caché KV en VRAM o RAM) y **elección de GPU** con
  `--device`; en Linux ya no se usan llvmpipe ni lavapipe y, si la GPU falla, se sigue en la CPU.
- **Barra superior** con menús IA, PERFIL, MEMORIA y RED que muestran lo que tiene el equipo.
- **RAG que lee como un navegador**: Chrome, Edge o Chromium sin ventana para webs con JavaScript, con perfil propio
  y proxy que solo deja salir a direcciones públicas (`rag.browser`).
- **Despachos** con una escena animada de lo que hace cada agente, y **sexo** elegible de cada personaje y del usuario.
- **APK única**: la autónoma también se conecta al ordenador por red local, internet o VPN WireGuard.
- **Avatares**: encuadre de modelos grandes en el chat y biblioteca de avatares 3D gratuitos.
- **Bolsa**: velas de CNBC para acciones y de Coinbase o Kraken para cripto cuando Yahoo limita; variación correcta
  sin cierre anterior.
- Los instaladores llevan el **firmware** de los dispositivos y los **ejemplos** para importar.

## Nexus-Office 2.0.0

### Todo un dominio, sin excepciones, convertido en conocimiento para un agente
- **Antes**: *todo el dominio* recorría solo el host de la URL, hasta 100 000 páginas y 50 saltos, sin PDF ni documentos, y descartaba las páginas cortas.
- **Ahora** lee el dominio entero, tenga las páginas que tenga: sin límite de páginas ni de profundidad, con todos sus subdominios (cada uno con su `robots.txt`), los documentos enlazados (PDF, Word, LibreOffice, PowerPoint, Excel, EPUB, RTF, texto, CSV, Markdown) y las URL que aparecen dentro de esos documentos. Siempre en segundo plano y por lotes; si se cierra Nexus-Office, se reanuda solo al volver a arrancar.
- Al terminar construye un **grafo de conocimiento multicapa** propio del dominio: fuentes (secciones, páginas, documentos y enlaces), conceptos relacionados, afirmaciones **contrastadas entre fuentes** (contrastada, fuente única o discrepante, también cotejadas con el resto de la biblioteca), temas y, con el modelo de IA, una síntesis razonada de cada tema con sus conclusiones.
- El grafo se descarga como **paquete ZIP** importable y con **DAR A AGENTE** pasa al subgrafo y a la biblioteca de un agente, que adquiere ese conocimiento. Otro Nexus-Office lo importa con *IMPORTAR CONOCIMIENTO DE DOMINIO (.zip)*. Ver [docs/RAG.md](docs/RAG.md).

### Selector de motor y CPU/GPU/NPU al arrancar
- **Antes**: Nexus-Office decidía solo el motor y el acelerador; no se podía forzar la CPU, la GPU o la NPU sin tocar la configuración, ni saber si de verdad se estaba usando.
- **Ahora**, al abrir, la ventana **MOTOR Y ACELERADOR** deja elegir motor (*automático*, *llama-server* o *llama.cpp integrado*) y acelerador (*automático*, *CPU*, *GPU* o *NPU*), probarlo (tokens por segundo) y ver dónde ha quedado el modelo, leído del registro de llama-server. Lo que no está disponible en el equipo dice por qué y se usa lo siguiente que funcione.
- NPU: Intel Core Ultra con OpenVINO (Windows x64 y Linux x86_64) y Snapdragon con Hexagon en la app Android autónoma.
- **Cada opción lleva su runtime en los instaladores offline**: llama-server en sus variantes, el motor integrado (llama-cpp-python) y llama-server con OpenVINO. Ollama sale del selector porque es una aplicación aparte que no viene en el paquete; se sigue usando si está instalado.
- También desde la terminal: `python -m nexus run --motor … --acelerador …`. Ver [docs/ACELERADOR.md](docs/ACELERADOR.md).

### Modo en vivo por voz en el chat
- Conversación manos libres: escucha, responde en voz alta y vuelve a escuchar; si hablas mientras responde, se calla y te atiende. Responde sin razonar y en frases cortas para contestar enseguida (`live.max_tokens`, `live.reasoning`). Funciona con Whisper local, con la voz del sistema en Android o con el reconocimiento del navegador.

### Qwen3.5 con razonamiento y visión, y una IA de apoyo para todas las herramientas
- Los modelos recomendados pasan a **Qwen3.5** (0.8B, 2B, 4B y 9B), que razonan y ven imágenes en un solo modelo. Los Qwen3-VL Thinking siguen en el catálogo como anteriores.
- El modelo de embeddings multilingüe (Qwen3-Embedding) ayuda a todas las herramientas en cualquier idioma: elige qué herramientas pasan al modelo, enruta al agente adecuado, corrige nombres de herramienta y valores mal escritos, reduce resultados largos a lo relevante y reordena búsquedas.

### Avatar, salón y reuniones
- **Encuadre automático del avatar**: busto o cuerpo entero siempre dentro del hueco libre, con modelos propios en cualquier unidad y orientación. Ver [docs/AVATAR.md](docs/AVATAR.md).
- **Agentes del salón más realistas** (proporciones, ropa, pelo, brazos y mirada) sin coste apreciable: alrededor de 1,3 ms por fotograma.
- **Convocar reunión** ya no se puede pulsar encima de otra reunión (*REUNIÓN EN CURSO…*), la ronda de presentaciones se limita a los agentes más activos y las intervenciones van sin razonar para no hacer esperar. **Convocar reunión** y **Transcripción** funcionan en ordenador, móvil (también Android 7 a 9) y tableta en vertical y horizontal.

## Nexus-Office 1.9.0: importar grafos de cualquier formato como conocimiento

### Cualquier grafo se convierte en conocimiento de los agentes
- **Antes**: el gestor de conocimiento leía diez formatos (JSON, CSV, GraphML, GEXF, DOT, Turtle básico…), un fichero cada vez, y había que dar la extensión correcta. Las propiedades de los nodos se perdían.
- **Ahora** lee más de 50 formatos y los reconoce por el contenido: JSON node-link (D3, vis.js, NetworkX), Cytoscape (.cyjs, CX, SIF, XGMML), Neo4j (Browser, API HTTP, APOC, CSV de neo4j-admin y scripts Cypher), JSON-LD, GraphSON, Arrows.app, Obsidian Canvas, XMind, RDF completo (Turtle con nodos anónimos, N-Triples, N-Quads, TriG, N3, RDF/XML y OWL), GraphML de yEd, GEXF con atributos, GML, Pajek, GDF, UCINET DL, TGF, LGL, NCOL, listas de aristas y de adyacencia, matrices de adyacencia, hojas Excel y ODS, bases SQLite (también la de otro Nexus-Office, con sus ámbitos), Mermaid, PlantUML, texto con flechas, mapas mentales (FreeMind, Freeplane, OPML), esquemas con sangría, YAML, TOML y cualquiera de ellos comprimido (gz, bz2, xz) o varios dentro de un ZIP o TAR.
- Se pueden importar **varios ficheros a la vez** y se unen en un solo grafo: `nodes.csv` + `edges.csv` de Gephi o Neo4j, o una hoja de nodos y otra de aristas.
- Lo importado se **fusiona** con lo que ya se sabe y el aviso final dice cuántos nodos son nuevos y cuántos se han unido a los que ya había. Las relaciones repetidas se refuerzan.
- Los **atributos** de cada nodo (propiedades, literales, columnas) se guardan en su nota y los agentes los usan al responder sobre esa entidad.
- Tres formas de importar, todas sin internet: la app (*Gestor de conocimiento > Importar / exportar*), la orden `python -m nexus grafo importar …` y la herramienta `graph_import`, con la que un agente importa un grafo de su carpeta de trabajo o del texto que le das. Al leer un ZIP, los grafos que trae se importan en cualquiera de estos formatos.
- Ver [docs/GRAFOS.md](docs/GRAFOS.md).

## Nexus-Office 1.8.1: GIMP para los agentes

### Los agentes editan imágenes con GIMP
- **Antes**: los agentes podían generar imágenes, pero no retocar las del cliente: ni recortar una foto para Instagram, ni corregir el color de una foto de producto, ni poner el logo o un texto encima, ni preparar una foto de carnet o un original para la imprenta.
- **Ahora** tienen GIMP como herramienta. Los instaladores de escritorio (Windows x64 y ARM64, macOS, Linux x86_64 y ARM64, Raspberry Pi) traen el GIMP 3 oficial dentro, sin instalar nada y sin internet; si el equipo ya tiene GIMP 3 o 2.10 también vale. GIMP trabaja sin ventana, con un perfil propio que no toca el del usuario.
- Herramientas nuevas: `imagen_editar` (25 operaciones encadenables y 9 recetas: foto de carnet, formatos de redes, banner, producto con fondo blanco, mejora rápida, web ligera, A4 para imprimir), `imagen_info`, `gimp_estado` y `gimp_script` (scripts propios en Python-Fu o Script-Fu, con aprobación de un administrador).
- Trabajan sobre la carpeta de trabajo de los agentes. Las imágenes que adjuntas en el chat se guardan en `adjuntos/` para poder editarlas, los resultados van a `imagenes/`, se ven en el chat y nunca sobrescriben el original.
- Sin GIMP (en Android, por ejemplo) las mismas operaciones se hacen con Pillow; solo el formato XCF y los scripts necesitan GIMP.

### Diseñador gráfico y manual de GIMP
- Agente nuevo **Diseñador gráfico** en las oficinas de agencia de marketing, imprenta y estudio de fotografía. El fotógrafo, el estratega de marketing, el impresor, el comercial y el artista también usan GIMP y le delegan lo complejo.
- **Manual de GIMP** en nueve capítulos (interfaz y formatos, capas y máscaras, color, retoque, recorte y tamaño, texto y diseño con las medidas de redes e imprenta, automatización, atajos y recetas para pymes) en la biblioteca RAG de esos agentes, y un **grafo de conocimiento** de 119 relaciones sobre su manejo en el subgrafo de cada uno. Así pueden explicar a una persona cómo hacerlo ella misma en GIMP, con menús y atajos.
- Los paquetes de conocimiento (`nexus/office/conocimiento/`) se instalan solos al arrancar en los agentes que los usan y se actualizan al cambiar de versión. Ver [docs/GIMP.md](docs/GIMP.md).

## Nexus-Office 1.8.0: oficina de bolsa e inversiones

### Nueva oficina «Bolsa e inversiones» con mesa simulada
- **Antes**: ninguna oficina trabajaba con bolsa ni inversiones, y no había forma de practicar sin arriesgar dinero.
- **Ahora** hay un perfil más, `bolsa-inversiones` (59 en total), con cinco agentes propios: Analista de mercados, Gestor de carteras, Operador de mesa, Riesgos y cumplimiento, y Fiscalidad de inversiones, más los de oficina comunes. Cada uno con su grafo sembrado.
- Sección nueva **BOLSA** en la app y orden `python -m nexus bolsa`: una mesa simulada que imita un mercado real, sin dinero y sin internet. Cartera ficticia de 10.000 €, valores de BME, Xetra, Euronext, Londres, NYSE, Nasdaq y cripto; precios que solo se mueven con la bolsa abierta, en su hora local, con horario de verano y festivos; órdenes a mercado, limitadas, stop y stop limitadas; horquilla y deslizamiento; tres tarifas de comisión, canon, impuesto sobre transacciones financieras y coste del cambio de divisa; lotes FIFO, ganancia realizada, informe fiscal anual y aviso de la regla de los dos meses.
- Se pueden importar cierres reales de un valor (CSV) para anclar su precio y su volatilidad, y añadir valores propios.
- **Cartera real** solo para seguimiento: las órdenes quedan por confirmar, solo una persona las confirma escribiendo `CONFIRMO` (en la app con ADMIN o en la terminal) y Nexus-Office no se conecta a ningún bróker. Ningún agente puede confirmar.
- Siete herramientas nuevas para los agentes (`bolsa_mercados`, `bolsa_cotizacion`, `bolsa_cartera`, `bolsa_costes`, `bolsa_orden`, `bolsa_cancelar`, `bolsa_informe_fiscal`), todas sin internet. Ver [docs/BOLSA.md](docs/BOLSA.md).
- Aviso visible en la app y en cada respuesta de la mesa: los precios son ficticios y no es asesoramiento financiero.

### NPU de Snapdragon en la app Android autónoma
- **Antes**: la app detectaba la NPU del móvil pero no la usaba; el modelo iba en la GPU o en la CPU.
- **Ahora**, en los Snapdragon 8 Gen 2 o posteriores, el modelo va en la NPU Hexagon con el backend Hexagon de llama.cpp (compilado con el Hexagon SDK de Qualcomm). El orden es NPU, GPU y CPU: si la NPU no arranca, la app pasa sola a la GPU, y si la GPU tampoco, a la CPU, sin cortar la conversación. El autoajuste mide si la NPU va más rápida que la CPU.
- El backend Hexagon de llama.cpp es experimental y no se ha probado en un móvil real. En los demás móviles nada cambia.

### La imagen sin modelo ya sigue el prompt
- **Antes**: sin modelo de imagen descargado (y siempre en la app Android, que no lleva stable-diffusion.cpp) se dibujaba un campo de flujo abstracto. Solo cambiaban los colores si el prompt nombraba alguno, así que casi todo salía como el mismo «fractal». Con sd.cpp, el prompt en español llegaba sin traducir a un modelo que solo entiende inglés.
- **Ahora** un compositor de escenas (`nexus/media/scene.py`) lee el prompt en español o inglés y dibuja lo que pide: la hora (día, noche, atardecer, amanecer), el clima (lluvia, nieve, niebla, tormenta), el lugar (mar, playa, montaña, bosque, ciudad, desierto, lago, jardín, espacio) y los sujetos con su color y cuántos hay (gato, perro, casa, castillo, árbol, flor, coche, barco, persona, robot, astronauta, faro, caballo…). El arte abstracto queda solo para cuando se pide («abstracto», «fractal»).
- Antes de llamar a stable-diffusion.cpp, el prompt en español se traduce al inglés (con el LLM si lo hay; si no, con el diccionario del mejorador de prompts).
- La app explica debajo de la imagen por qué no es neuronal (no hay modelo, no hay motor o sd.cpp falló, con el error) y cómo conseguirlo.

## Nexus-Office 1.7.0: la oficina para pymes cambia de nombre

### Antes NEXUS AI, ahora Nexus-Office
- **Antes**: la oficina para pymes se llamaba igual que la IA particular, NEXUS AI, y compartía con ella los nombres de los instaladores, del paquete `.deb`, de las apps Android, del servicio y de las carpetas de datos. Instalar las dos en el mismo equipo o en el mismo móvil hacía que una pisara a la otra.
- **Ahora** se llama **Nexus-Office** en la app, los instaladores, la web de descarga y la documentación, y tiene identificadores propios, así que convive con NexusAI:

| | NexusAI (IA particular) | Nexus-Office 1.7.0 |
|---|---|---|
| Instaladores | `NexusAI-…` | `Nexus-Office-…` |
| Paquete Debian y orden | `nexus-ai` | `nexus-office` (en `/opt/nexus-office`) |
| Datos del usuario (Linux) | `~/.local/share/nexus-ai` | `~/.local/share/nexus-office` |
| Windows | `%LOCALAPPDATA%\NexusAI` | `%LOCALAPPDATA%\Nexus-Office` |
| Servicio | `nexus-ai` / `ai.nexus.server` / tarea «NEXUS AI» | `nexus-office` / `ai.nexus.office.server` / tarea «Nexus-Office» |
| Flatpak | `ai.nexus.NexusAI` | `ai.nexus.NexusOffice` |
| Apps Android | `ai.nexus.client`, `ai.nexus.autonomo` | `ai.nexus.office.client`, `ai.nexus.office.autonomo` |
| Puerto de la webui | 8765 | **8775** |

- El puerto cambia para que las dos puedan funcionar a la vez como servicio en el mismo equipo. La red cooperativa, el acceso remoto y la VPN mantienen sus puertos, que están apagados por defecto; si usas los dos programas con ellos activos, cambia el puerto en *Ajustes* de uno de ellos.
- Las apps Android de Nexus-Office no se instalan encima de las de NexusAI 1.6.0 (el identificador es otro). Si instalaste la oficina 1.6.0 en el móvil, desinstala esa app solo si era la de la oficina.
- Los datos de la oficina 1.6.0 no se mueven solos, para no mezclarlos con los de la IA particular. Para llevarlos a Nexus-Office, copia la carpeta de datos (`data/` de la instalación, o `~/.local/share/nexus-ai`) a la de Nexus-Office antes del primer arranque.
- Por dentro el paquete de Python sigue siendo `nexus` (`python -m nexus …`) y las variables de entorno siguen empezando por `NEXUS_`.

## Android: CPU, GPU y NPU (1.6.0, APK revisión 1)

### El modelo puede ir en la GPU del móvil
- **Antes**: la app Nexus-Office autónomo solo usaba la CPU. En el móvil no veía la GPU ni la NPU (Android no deja leer `/sys/class/drm`), así que *Sistema → Hardware* mostraba solo la CPU.
- **Ahora** la APK lleva también `libllama-server-gpu.so`: llama.cpp enlazado con la libc de Android, con **OpenCL** para Adreno (kernels de Qualcomm), **Vulkan** para Mali, Immortalis, Xclipse, PowerVR y demás, y la CPU en siete variantes de ARM (hasta ARMv9.2 con SVE2/SME). Cada backend se carga solo si el móvil tiene su driver.
- Nexus-Office detecta al arrancar (`nexus/hardware/android_accel.py`):
  - **CPU**: el SoC con su nombre comercial («Qualcomm SM8650 (Snapdragon 8 Gen 3)», «Google Tensor G3»…).
  - **GPU**: su nombre por EGL y, con `--list-devices`, si llama.cpp puede usarla de verdad. Adreno va por OpenCL; su Vulkan no se usa porque en llama.cpp es más lento que la CPU.
  - **NPU**: Hexagon (Qualcomm), APU (MediaTek), TPU (Google Tensor) o NPU de Exynos, por el SoC y las bibliotecas del fabricante. Se muestra, pero llama.cpp no puede usarla en Android sin los SDK propietarios, y el perfil lo explica.
- Con GPU, el perfil pone todas las capas en ella (`--device GPUOpenCL` o `Vulkan0`), y el **autoajuste mide** 3 respuestas con GPU y 3 con CPU y se queda con lo más rápido. Después mide los hilos como antes.
- Si el driver falla al arrancar llama-server, no responde o se cae a mitad de respuesta, Nexus-Office sigue en la CPU sin cortar la conversación y lo apunta en `android_accel.json` hasta la próxima versión de la app o de Android.
- La app escribe `device_info.json` con el SoC (`Build.SOC_*`), la GPU (EGL) y la versión de Vulkan.
- La APK pasa a versionCode 10601 (misma versión 1.6.0, misma firma): se instala encima conservando datos y modelos. Pesa unos 116 MB (antes 96 MB).
- `build_android_runtime.sh` compila el llama-server con GPU si encuentra el NDK; sin él la APK sale como antes, solo CPU.

### Otros arreglos
- El zip de código fuente no llevaba `tests/data/` (los RAR de prueba), porque la regla que deja fuera los datos del usuario (`data/`) también quitaba esa carpeta, y `test_archives` fallaba. Ahora solo se excluye el `data/` de la raíz, y los RAR de prueba (de rarfile, licencia ISC) vuelven a `tests/data/rar/`.
- RAR con el 7‑Zip de Debian/Ubuntu: ese paquete lista el formato RAR pero no trae sus códecs y fallaba con «Unsupported Method». Nexus-Office lo comprueba (`7z i`) y, si no puede, usa bsdtar o unar.

## Oficina portable (sobre 1.6.0)

### 58 perfiles de oficina y modelos sugeridos por sector
- **Antes**: 14 perfiles, todos de oficios (construcción, metal, instalaciones, panadería, taller y jardinería).
- **Ahora**: 58 perfiles. Se suman comercio y hostelería (restaurante, bar, hotel, catering, peluquería, estética, tienda, carnicería, frutería, floristería, óptica, farmacia, lavandería, fotografía), servicios profesionales, salud y cuidados (asesoría, abogados, inmobiliaria, arquitectura, clínica dental, fisioterapia, veterinaria, academia, escuela infantil, ayuda a domicilio, marketing, informática, autoescuela) y agro, transporte, industria y servicios técnicos (transporte, mudanzas, agricultura, ganadería, bodega y almazara, solar, telecomunicaciones, cristalería, tapicería, marmolería, piscinas, plagas, limpieza, imprenta, confección, aluminio y PVC, residuos). Hay 46 agentes de sector nuevos, cada uno con su grafo, y 3 agentes de oficina compartidos más: agenda y reservas, protección de datos y medio ambiente.
- Si hay un modelo específico para el sector, Nexus-Office lo **sugiere** una vez instalado: MedGemma 4B para salud, Qwen2.5‑Coder 7B para informática, el de razonamiento grande para despachos y el de imagen para diseño. Aparece en *Modelos → Recomendados* («◆ para tu oficina»), al aplicar el perfil y en `python -m nexus modelos`. Ver `docs/OFICINA.md`.

### Solo instaladores 100 % portables
- **Antes**: había paquetes *online* de unos 3 MB que descargaban Python y las dependencias al instalar, paquetes *offline* en `.zip`/`.tar.gz`, un zip maestro y un paquete para Termux.
- **Ahora** solo se entregan instaladores **completos**: llevan Python, las wheels y llama-server/sd-cli (CPU y Vulkan; CUDA en Windows x64 y Linux x86_64; Metal en macOS con Apple Silicon) y se instalan **sin internet**. Lo único que se descarga es el modelo de IA, si hay conexión.
- Ficheros de la 1.6.0, en `dist/{windows,linux,macos,android}`:
  - **Windows**: `Nexus-Office-Setup-1.6.0-windows-x64.exe` y `-windows-arm64.exe`. Instalador gráfico NSIS, generado en Linux con `makensis`, sin permisos de administrador (`%LOCALAPPDATA%\Nexus-Office`). Página de opciones: perfil de oficina, descargar el modelo, servicio al encender (solo ese paso pide UAC), acceso desde la red local y acceso directo en el escritorio. Silencioso: `/S /OFICINA=<perfil> /SERVICIO /RED /MODELOS=auto|todos|no /D=<carpeta>`. No está firmado: SmartScreen pide *Más información → Ejecutar de todas formas*.
  - **Linux**: `Nexus-Office-1.6.0-linux-x86_64.run` y `-linux-aarch64.run` (`sh … [carpeta] [--oficina=] [--servicio [--red]] [--modelos=]`), y `nexus-office_1.6.0_amd64.deb` y `_arm64.deb`: programa en `/opt/nexus-office`, lanzador `nexus-office`, datos de cada usuario en `~/.local/share/nexus-office`, servicio con `sudo nexus-office servicio instalar`.
  - **macOS**: `Nexus-Office-1.6.0-macos-arm64.tar.gz` y `-macos-x86_64.tar.gz`, con `Nexus-Office.command`.
  - **Android**: `Nexus-Office-1.6.0-android-autonomo.apk` (todo en el móvil) y `Nexus-Office-1.6.0-android-vpn.apk` (cliente ligero del PC de la oficina).
  - **Código fuente** limpio: `Nexus-Office-1.6.0-codigo-fuente.zip`.
- **ARM**: Windows en ARM (Snapdragon X), Linux ARM64 y Raspberry Pi 4/5 con sistema de 64 bits (Raspberry Pi OS 64‑bit). Los sistemas de 32 bits no están soportados.
- Ya no se entrega el paquete de Termux; `install-termux.sh` sigue en el código fuente y la app Nexus-Office VPN puede bajarlo del PC.
- `packaging/build.py [--targets …] [--apk …] [--docs …] [--keep]` construye todo, con los runtimes preparados antes por `build_python_runtimes.py`, `build_desktop_runtimes.sh` y `build_gpu_runtimes.py`. Ver `docs/PLATAFORMAS.md`.

### El instalador elige el modelo de IA según el equipo
- Nuevo `python -m nexus modelos [--descargar] [--todos]`: muestra el equipo (RAM, VRAM, acelerador, gama) y el modelo elegido de cada tipo: chat y visión (Qwen3‑VL Thinking 2B, 4B u 8B), documentos (Qwen3‑Embedding) y voz (Piper); el de imagen, con `--todos`. Con `--descargar` los baja si hay internet.
- Lo llaman todos los instaladores (`--modelos=auto|todos|no`, `-Modelos`, `/MODELOS=`). Sin internet solo recomienda, y se descargan después desde *Modelos → Recomendados*.

### Nexus-Office como servicio en todas las plataformas
- Nuevo `python -m nexus servicio instalar|quitar|estado [--red] [--puerto P]` (`nexus/service.py`): arranca Nexus-Office solo al encender el equipo, sin ventana, y lo reinicia si falla.
  - **Linux**: systemd del sistema (con `sudo`) o de usuario con `loginctl enable-linger`; sin systemd, cron `@reboot`.
  - **macOS**: LaunchDaemon (con `sudo`) o LaunchAgent.
  - **Windows**: tarea programada al arrancar el equipo como SYSTEM si eres administrador, o al iniciar sesión si no; reinicio ante fallos, sin límite de tiempo y regla de firewall con `--red`.
  - **Termux**: termux-services y Termux:Boot.
- En los instaladores: `--servicio --red` / `-Servicio -Red` / `/SERVICIO /RED`. En la web: *Sistema → Arranque automático* (cambiarlo exige modo administrador).
- Si el servicio ya está en marcha, el acceso directo o `start.sh` solo abren el navegador.
- App **Nexus-Office autónomo**: *Sistema → Arranque automático* → **ARRANCAR AL ENCENDER** inicia su servicio en primer plano al encender el móvil.
- Guía en `docs/SERVICIO.md`. API: `GET/POST /api/service`.

### Descargas para la oficina
- *Sistema → Descargas* lista los instaladores copiados en `<datos>/descargas/` (por ejemplo, `data/descargas/windows/…`), marca el del sistema **anfitrión** y el del **dispositivo** que mira la página, y deja descargarlos desde los móviles y PC de la red, también desde la app Nexus-Office VPN.
- API: `GET /api/downloads` y `GET /descargas/<ruta>`.

### Documentación
- `docs/USUARIO.md` explica la instalación en cada sistema, el modelo elegido según el equipo, el arranque automático y las descargas desde el móvil. Nuevo `docs/SERVICIO.md`.

## Oficina para pymes (sobre 1.6.0)

### Perfiles de oficina por tipo de empresa
- **Antes**: Nexus-Office traía cinco agentes generalistas (Nexus-Office, Artista, Investigador, Forjador, Programador).
- **Ahora** la instalación puede ser **la oficina de una pyme**: eliges un perfil (14 incluidos: herrería, calderería, estructuras metálicas, reformas, construcción, carpintería, electricidad, fontanería y climatización, taller mecánico, cerrajería, pintura, panadería, jardinería y mantenimiento integral) y Nexus-Office monta su equipo con **agentes de oficina** (recepción, administración, presupuestos, compras, prevención, personal, calidad, comercial) y **agentes del gremio** (herrero, calderero, soldador, albañil, fontanero, electricista, carpintero, pintor, cerrajero, climatización, mecánico, panadero, jardinero).
- Cada agente, también los del gremio, tiene **su propio grafo**, que nace sembrado con el saber hacer básico de su oficio y crece con su trabajo.
- Se elige en *Agentes → Perfil de oficina*, con `python -m nexus oficina <perfil>`, al instalar (`--oficina=` / `-Oficina` / `NEXUS_OFICINA`, también en Termux), en la app Android autónoma desde *Agentes* o por API (`/api/office/…`). No borra nada y funciona sin internet. Guía en `docs/OFICINA.md`.

## 1.6.0 — 2026-10-13

### Memoria común y memoria propia de cada agente
- **Antes**: lo que sabía del usuario iba al grafo general y todo lo demás que aprendía un agente (temas, definiciones) iba a su subgrafo, fuera o no de su especialidad. Si hablabas de Django con Nexus-Office, lo aprendía Nexus-Office y no el programador.
- **Ahora** el **grafo general** guarda lo común: tu perfil, tus gustos, las **pautas de comportamiento** que pides, tus **relaciones** con otras personas, las **interacciones** con los agentes y el conocimiento general para razonar. El **subgrafo de cada agente** guarda solo el saber hacer de su especialidad: conceptos, procedimientos, documentos y experiencia.
- Nuevo **organizador** (`nexus/memory/organizer.py`): decide dónde va cada cosa comparándola con la especialidad de cada agente. Usa el modelo de embeddings si lo hay, y si no, palabras clave. Funciona en la conversación, con `memory_save`, al importar grafos y al leer un ZIP.
- Cada agente tiene un campo **Especialidad** (*Agentes → Editar*). Los agentes de serie ya lo traen.
- Las **pautas** («no uses emojis», «respóndeme siempre con ejemplos», «llámame Joseba») se guardan una vez y van en el prompt de todos los agentes.
- Cada nodo tiene **categoría**, **nota** y **origen**. Las bases de datos de la 1.5 se migran solas.

### Gestor de conocimiento en Ajustes (modo administrador)
- **Resumen** de cada grafo por categoría, **explorar y editar** nodos (también buscando por significado), moverlos entre grafos, fusionarlos y editar sus relaciones.
- **Importar grafos** de conocimiento: JSON (Nexus-Office, D3/vis.js, Cytoscape, JSON Graph Format, tripletas), JSONL, CSV/TSV, GraphML, GEXF, DOT, N-Triples/Turtle básico y notas Markdown con `[[enlaces]]` (Obsidian, Logseq). Al general, a un agente o en automático. **Exportar** en JSON, GraphML o CSV.
- **Leer un ZIP** (también RAR, 7z y TAR): descomprime de forma segura, inserta los grafos que traiga, agrupa los documentos por temas, **razona** con el LLM los más representativos (resumen, hechos y procedimientos), lo añade a la biblioteca RAG y escribe una síntesis. Lo común va al general y el saber hacer, al especialista.
- **Mantenimiento**: reorganizar lo aprendido en versiones anteriores (primero muestra la propuesta), buscar duplicados y mover recuerdos entre ámbitos.
- Los trabajos van en segundo plano, con progreso en vivo. API nueva en `/api/kg/…` (ver `docs/API.md`). Guía completa en `docs/MEMORIA.md`.

### Embeddings especializados en documentación: Qwen3-Embedding 0.6B
- Nuevo modelo recomendado `qwen3-embedding-0.6b` (GGUF Q8_0, 639 MB): multilingüe, entrenado para buscar, clasificar y organizar documentación, con **instrucciones por tarea**. Se descarga desde *Modelos* o *Ajustes → Gestor de conocimiento → Embeddings* y queda disponible sin conexión. Si es el único, se activa solo.
- Corre **en CPU** con el mismo `llama-server` de los paquetes offline (o `llama-cpp-python`), en un proceso aparte que se para tras 10 minutos sin uso.
- **Indexado progresivo**: lo nuevo se indexa al momento con vectores rápidos y se recalcula con el modelo en segundo plano, cediendo el turno al chat. En un portátil sin GPU, importar una biblioteca no bloquea las respuestas. Cambiar de modelo reindexa igual.
- `memory.embed_dims` recorta los vectores (Matryoshka) para ahorrar RAM.

### Correcciones
- Los nombres propios ya no se juntan a través de saltos de línea (un título de Markdown y la primera palabra del párrafo formaban un nodo «Despliegue Primero»).

### Paquetes offline con GPU y NPU de cualquier fabricante
- **Antes**: los paquetes offline solo traían llama-server y sd-cli para CPU. La GPU necesitaba descargar la variante desde *Sistema → Runtimes*, y los extras de NPU de Qualcomm o PyTorch, internet.
- **Ahora** cada paquete trae su aceleración, y solo faltan los modelos:
  - **Vulkan** (Windows y Linux, x64 y ARM64) para llama-server y sd-cli: GPU NVIDIA, AMD, Intel, Qualcomm Adreno, Mali... con su driver normal. Compilado con zig desde PyPI.
  - **CUDA 12.9** con cuBLAS para NVIDIA en Windows x64, Linux x64 y Jetson Orin (conda-forge).
  - **Metal** en Mac con Apple Silicon (conda-forge).
  - Wheels de **OpenVINO** (Intel CPU/GPU/NPU), **onnxruntime-qnn** (NPU Snapdragon), **PyTorch con DirectML** (cualquier GPU en Windows) y **PyTorch con Metal** (Mac).
- Nexus-Office prueba la variante de GPU que toca a tu hardware. Si al equipo le falta el driver, pasa a la siguiente y, al final, a la CPU. *Sistema → Runtimes* muestra todas las variantes incluidas y cuál está en uso.
- PyTorch se instala sin preguntar si sus wheels vienen en el paquete y tu GPU lo aprovecha.
- No se incluyen ROCm, SYCL ni PyTorch con CUDA/ROCm (varios GB cada uno): esas GPU van por Vulkan, y con internet siguen pudiendo instalarse.
- Nuevos `packaging/build_gpu_runtimes.py` (CUDA y Metal) y variante `vulkan` en `packaging/build_desktop_runtimes.sh`.

### Limpieza al final de la instalación
- `install.sh` e `install.bat` preguntan al terminar si quieres borrar lo que tu equipo no usa (wheels no instaladas y runtimes de otras GPU) y si guardas lo usado para reinstalar sin internet.
- `--clean` / `-Clean` limpia sin preguntar y `--no-clean` / `-NoClean` no limpia. Sin terminal no se limpia nada.
- `python -m nexus cleanup [--dry-run] [--no-keep]` hace lo mismo en cualquier momento. El runtime en uso y su respaldo CPU nunca se borran.

### Paquetes
- Las 6 plataformas offline, el zip python y las dos APK (Nexus-Office VPN y Nexus-Office autónomo) pasan a la 1.6.0. La APK autónoma lleva el código nuevo, incluido el gestor de conocimiento.

## 1.5.0 — 2026-10-13

### RAG web: dominios enteros por lotes correlativos
- **Antes**: `crawl_docs` y el botón *Rastrear* paraban a las 500 páginas y lo metían todo en un solo documento, así que un dominio grande quedaba a medias o agotaba la memoria.
- **Ahora** un dominio de hasta 100 000 páginas se procesa por **lotes ordenados**. Cada lote es un documento propio de la biblioteca: «Documentación: X · lote 003 (págs. 401-600)». El tamaño del lote se ajusta a la RAM: 50 páginas con menos de 4 GB, 100 en móviles o con menos de 8 GB, 200 con menos de 16 GB y 300 a partir de ahí. Se puede fijar con `rag.crawl_batch_pages`.
- **Reanudable**: el trabajo se guarda en `data/rag/crawls/` después de cada lote, con la cola de URLs en el orden de descubrimiento, las páginas visitadas y las huellas del contenido. Si se pausa, se reinicia Nexus-Office o se corta, al reanudar sigue por la página siguiente, sin repetir ninguna y en el mismo orden que si se hubiera hecho de una vez.
- **Panel de rastreos** en *Biblioteca RAG*: muestra el progreso de cada trabajo (páginas, lotes y cola pendiente) y tiene botones **PAUSAR**, **REANUDAR** y **✕** (borrar el trabajo y, si quieres, sus documentos). El botón *Rastrear* trabaja en segundo plano.
- **Chat y agentes**: «aprende todo el dominio X» o «toda la documentación de X» lanza el rastreo por lotes en segundo plano. «sigue rastreando X» reanuda el último trabajo sin terminar. La herramienta `crawl_docs` admite `job`, `continue` y `background`.
- Volver a rastrear la misma URL sustituye todos los lotes anteriores en cuanto termina el primer lote nuevo.
- API: `GET /api/rag/crawls`, `POST /api/rag/crawls/{id}/resume`, `POST /api/rag/crawls/{id}/pause` y `DELETE /api/rag/crawls/{id}?docs=true`. `POST /api/rag/crawl` admite `background` y `batch_pages`.

### Otras herramientas que ya no se quedan cortas
- **Proyectos grandes en el RAG** (zip, tar, 7z, rar): hasta 20 000 ficheros y 1 GB. Se indexan por grupos de 200 ficheros, en partes correlativas («· parte 2 (ficheros 201-400)»). Borrar la primera parte borra todas.
- **Embeddings por bloques** de 2048 fragmentos, para que un documento enorme no dispare la memoria.
- `web_fetch`: descarga en streaming con un tope de 5 MB, vuelve a comprobar la URL tras cada redirección y pagina el texto con `offset` y `next_offset`.
- `file_read` lee por tramos (`offset`, `max_chars`, `next_offset`) y `file_list` pagina de 500 en 500.
- `rag.allow_private_urls` (desactivado por defecto) permite rastrear la intranet o `localhost`.

### Modelos LLM con visión y razonamiento
- El catálogo recomendado pasa a **Qwen3-VL Thinking** (2B, 4B y 8B, en GGUF Q4_K_M con su proyector de visión). Los tres ven imágenes y razonan antes de contestar. Se retira SmolVLM, que no razonaba. El modelo «mejor» para cada equipo es siempre uno de ellos, también con poca RAM (2B desde 3 GB).
- Si Hugging Face cambia el nombre de los ficheros, Nexus-Office lista el repositorio y elige el Q4_K_M y el proyector equivalentes en vez de fallar.
- **Razonamiento separado de la respuesta**: llega aparte (`reasoning_content` de llama-server y OpenAI, `thinking` de Ollama, o `<think>…</think>` en el texto) y la web lo muestra en un bloque plegable «Razonamiento» encima de la respuesta.
- **Presupuesto de razonamiento**: `llm.reasoning_budget` (2048 tokens en el chat) y `llm.reasoning_budget_tasks` (768 en tareas internas como resúmenes). Se suma a `max_tokens`, así que el razonamiento no deja la respuesta sin espacio. Con llama-server se usa el límite nativo (`reasoning_budget_tokens`). `llm.reasoning: off` lo desactiva.
- App Android autónoma: propone Qwen3-VL 2B o 4B Thinking según la RAM, y sugiere el cambio si tenías un modelo anterior.

### Paquetes offline completos: solo faltan los modelos
- Los paquetes `-offline` de Windows (x64 y ARM64), Linux (x86_64 y ARM64) y macOS (Apple Silicon e Intel) llevan el **Python portable**, **todas las wheels** (base y extras de voz y NPU) y **llama-server y sd-cli precompilados** (solo CPU) para chatear y generar imágenes. Se instalan y funcionan sin internet: solo hay que descargar los modelos.
- El Python portable se arma ahora desde conda-forge (`packaging/build_python_runtimes.py`) si GitHub no está disponible. llama-server y sd-cli se compilan para las 8 combinaciones con `packaging/build_desktop_runtimes.sh` (zig, desde las fuentes que publican llama-cpp-python y stable-diffusion-cpp-python en PyPI, sin GitHub). En x86_64 hay dos variantes: `cpu` (AVX2) y `cpu-compat` (cualquier CPU de 64 bits); Nexus-Office elige sola.
- *Sistema → Runtimes* marca lo incluido con «✓ incluido», y `nexus setup` ya no intenta descargarlo. En modo offline, lo que no venga incluido se omite con un aviso en vez de dar error. Para usar la GPU (CUDA, Vulkan, Metal) se sigue pudiendo instalar la variante oficial desde ahí.
- **Corregido: faltaban wheels en Windows y macOS.** `pip download` decide las dependencias según el equipo donde se ejecuta, no según la plataforma destino. Por eso el wheelhouse de Windows no traía `colorama` (lo pide click), `comtypes` ni `pywin32` (pyttsx3), y el de macOS no traía `pyobjc`: la instalación offline habría fallado. Ahora `nexus wheels` recorre las dependencias con los marcadores de la plataforma destino, baja las que falten y `--check` lo comprueba. Probado instalando el paquete de Windows sin red con wine.
- **Windows ARM64**: el paquete offline usa el Python x64, que Windows 11 ARM emula, y sus wheels. llama-server y sd-cli son nativos ARM64.

### Instalación sin compilar y sin internet (Linux, WSL, Windows y macOS)
- **Windows**: `install.ps1` / `install.bat` también instalan solo wheels binarias (no hace falta Visual Studio). Tienen `-FetchWheels` (prepara `wheelhouse\` y `runtime\`) y `-Offline`, con el mismo comportamiento que en Linux.
- **Windows ARM64**: PyYAML no tiene wheel para esta plataforma, y pip habría tenido que compilarlo. `vendor/wheels/` trae la misma versión en puro Python, y solo se usa donde falta la binaria.
- **macOS**: usa `install.sh` con las mismas opciones. En Mac Intel no existen wheels de piper-tts, faster-whisper ni onnxruntime: `nexus setup` lo dice y sigue, sin compilar.
- **Termux**: pydantic-core y pyyaml también salen de `pkg`. Antes, pydantic-core se compilaba con Rust. Si a tu repositorio le falta alguno, se instala `rust` para compilarlo. Ahora instala `requirements.txt` completo; antes faltaban fpdf2 y pypdf, necesarios para los PDF.
- **Docker**: `pip install --only-binary=:all:`.
- Comprobado con `nexus wheels --check` (instalación simulada sin red) en Linux x86_64 y ARM64, Windows x64 y ARM64, y macOS ARM e Intel. El flujo de `install.ps1` se probó con PowerShell 7. El script de Termux se ha revisado, pero no se ha probado en un móvil.
- **Nunca compila** (Linux/WSL): `install.sh` y `nexus setup` instalan solo wheels binarias (`--only-binary=:all:`). Si falta una, lo dicen claramente en vez de intentar compilar con gcc. `NEXUS_ALLOW_BUILD=1` lo permite.
- **Wheels offline**: `bash install.sh --fetch-wheels` baja a `wheelhouse/` las dependencias y los extras de voz y NPU (piper-tts, faster-whisper, pyttsx3, onnxruntime, openvino), y el Python portable a `runtime/`. Luego `bash install.sh --offline` instala sin red. Se cubren glibc 2.39 y 2.28 (Ubuntu 20.04 en adelante). Nuevo comando `python -m nexus wheels` (`--target`, `--runtime`, `--check`) y `wheelhouse/SHA256SUMS`.
- Los extras de `nexus setup` (también desde *Sistema*) usan primero `wheelhouse/` sin red. Antes iban siempre a internet, incluso en los paquetes offline.
- Los paquetes offline de `packaging/build.py` incluyen ahora los extras de voz y NPU, y se comprueba que instalan sin internet antes de empaquetar.
- **WSL**: `install.sh` ya no borra el runtime de Windows si la carpeta es la misma (`venv\python.exe`), y avisa si Nexus-Office está en `/mnt/c` (más lento). Si falta `curl`, dice cómo instalarlo.
- `install.sh` y `start.sh` vuelven a ser ejecutables dentro del zip.

## 1.4.3 — 2026-10-12

### App Android autónoma: corregido el «Error 159» al arrancar
- **Qué pasaba**: Android mata con la señal SIGSYS a cualquier programa de una app que use una llamada al sistema fuera de su lista permitida. El proceso termina con el código 159 (128 + 31). Al importar numpy, OpenBLAS usa `mbind` para colocar su memoria, y Android no la permite. Por eso Nexus-Office moría al arrancar, por ejemplo en un OnePlus 13 con Android 16. Se reproduce en un PC con un filtro seccomp igual, y da el mismo código 159.
- **Solución**: un manejador de SIGSYS (`android-autonomo/native/nexus_sigsys.c`) hace que esas llamadas devuelvan `ENOSYS`, como si el kernel no las tuviera, y los programas siguen sin ellas. Va en la APK como `libnexussys.so`: Python lo carga con el cargador de musl (`--preload`), también los Python hijos, y `llama-server` lo lleva enlazado. Cada llamada bloqueada se anota una vez en `nexus.log`.
- Si Nexus-Office se cierra por una señal, el mensaje dice cuál (por ejemplo «código 159, señal 31»).
- Todos los binarios están alineados a 64 KB, así que también valen para móviles con páginas de memoria de 16 KB.

## 1.4.2 — 2026-10-12

### App Android autónoma: primer arranque sin cuelgues
- **Espacio**: antes de preparar nada comprueba que hay sitio (unos 350 MB). Si falta, lo dice con los MB que necesita y los que hay.
- **Descompresión en paralelo y verificada**: copia el entorno de ejecución de la APK y lo descomprime con 2 a 4 hilos en una carpeta temporal. Comprueba ficheros y bytes contra `assets/runtime.json` y solo entonces lo da por bueno. Si la app se cierra a medias, la siguiente vez empieza de cero en lugar de usar un entorno incompleto. En un PC tarda unos 2 s; en el móvil, segundos en vez de minutos.
- **Comprobación en cada arranque**: si falta algún fichero imprescindible (Python, la biblioteca estándar o Nexus-Office), lo vuelve a preparar solo.
- **Arranque vigilado**: si Nexus-Office no responde en 4 minutos, lo detiene y explica qué pasó con las últimas líneas del registro. Si se cierra al arrancar, lo reintenta una vez, y si el registro indica ficheros dañados, repara antes el entorno.
- **Pantalla de arranque**: muestra la fase («Copiando…», «Descomprimiendo… (4 hilos)», «Comprobando…») y la última línea del registro de Nexus-Office. Si algo falla, ofrece **Reintentar**, **Reparar** (vuelve a descomprimir el entorno sin tocar datos ni modelos) y **Copiar registro**. *Reintentar* ahora para de verdad un arranque colgado, también a mitad de la descompresión.
- El registro anterior se guarda como `nexus.prev.log`.

### Optimización después de cada inicio
- Cuando Nexus-Office ya responde, en segundo plano:
  - borra temporales de más de un día y recorta los registros grandes;
  - optimiza la base de datos (`PRAGMA optimize` y compacta el WAL);
  - aplica los hilos medidos y los límites por temperatura o batería;
  - precarga el modelo con una petición de un token, para que la primera respuesta no espere a leerlo del disco. Solo lo hace si el móvil no está caliente, tiene batería (o está cargando) y hay RAM libre.
- Lo hecho aparece en *Sistema → Autoajuste adaptativo*.

## 1.4.1 — 2026-10-12

### App Android autónoma que se optimiza sola
- **Núcleos rápidos**: detecta cuántos núcleos grandes tiene el móvil, por el modelo de CPU (`/proc/cpuinfo`) o por la frecuencia máxima de cada núcleo, y empieza con esos hilos. Los núcleos pequeños frenan a llama.cpp.
- **Hilos medidos con tus respuestas**: prueba 2 o 3 números de hilos (por ejemplo 3, 4 y 6) con la velocidad real de generación de cada respuesta y se queda con el más rápido. Lo recuerda entre arranques y vuelve a medir al cambiar de modelo, de variante de llama.cpp o de versión de la app, y de vez en cuando por si el móvil ha cambiado. Los cambios se aplican entre respuestas, nunca a mitad.
- **Temperatura y batería**: la app comunica cada 30 s el estado térmico de Android, la batería y el ahorro de energía. Con el móvil caliente, la batería por debajo del 15 % sin cargar o el ahorro activado, usa la mitad de hilos (redondeando hacia arriba); con el móvil templado, uno menos. Al normalizarse los recupera. Mientras está limitado no cuenta como medida.
- **Memoria**: si Android se queda con menos de 0,6 GB libres, reduce el contexto para el siguiente arranque de llama-server. En el móvil el contexto empieza en 4096 como máximo y no pasa de 8192.
- **Modelo**: si el modelo va a menos de 4 tokens/s, la app propone uno más pequeño; si va a más de 14 y hay RAM, uno mayor. Al aceptar, lo descarga y lo activa al terminar. Si se rechaza, no vuelve a preguntar en 7 días.
- La variante de llama.cpp (ARMv8, dotprod o i8mm) se sigue eligiendo por la CPU en cada arranque.
- API: `GET /api/android/autoajuste` (núcleos, hilos, velocidades medidas, límites y consejo), `POST /api/android/autoajuste/medir` y `POST /api/android/autoajuste/modelo/{id}`. Lo que decide aparece también en *Sistema → Autoajuste*.
- **Actualizar**: instalar la APK nueva encima conserva los datos y los modelos. La app prepara su runtime nuevo aunque la versión coincida, porque lo distingue por fecha de instalación.

## 1.4.0 — 2026-10-12

### Un grafo aislado para cada agente, dentro del grafo general
- El grafo de conocimiento tiene ahora **ámbitos**: el **general**, común a todos los agentes, y un **subgrafo aislado por agente** donde cada uno acumula su propio conocimiento.
- Qué va a cada sitio:
  - Lo que se sabe **del usuario** (nombre, gustos, dónde vive...) va al general: todos los agentes lo conocen.
  - Los **temas, definiciones y respuestas** de una conversación van al subgrafo del agente que conversa.
- Cada agente consulta el general y el suyo, **nunca el de otro agente**. Lo mismo vale para sus recuerdos privados.
- Al borrar un agente se borra su subgrafo y sus documentos pasan al general, así que no se pierde ninguno.
- **Núcleo**: un selector sobre el grafo 3D muestra *Todo* (cada agente es un racimo con su color, enlazado al núcleo), *General* o el grafo individual de un agente.
- Las bases de datos anteriores se migran solas al arrancar: lo existente queda en el general y se conservan los ids.

### RAG al grafo general o al de un agente
- La Biblioteca tiene un selector **Importar en**: *grafo general* (lo consultan todos) o *solo un agente* (solo lo consulta él y entra en su grafo individual). Vale para documentos sueltos, comprimidos, URL → PDF y rastreo web.
- Cada documento muestra en qué grafo está y se puede **mover** a otro; su nodo de conocimiento se mueve con él.
- Todo documento importado se enlaza en su grafo (`ha_leido`, `trata_de`), no solo los de URL y rastreo.
- API: campo `agent` en `/api/rag/upload`, `/api/rag/import`, `/api/rag/url` y `/api/rag/crawl`. Nuevos `PATCH /api/rag/{id}`, `GET /api/graph?scope=` y `GET /api/graph/scopes`. Herramientas `url_to_pdf` y `crawl_docs` con `target: general|agente`.

### Optimización del grafo y de la búsqueda
- Aprender de un mensaje es unas 2 veces más rápido: cada entidad se guarda con una sola sentencia (`INSERT ... ON CONFLICT ... RETURNING`) y todo el mensaje se confirma en una sola transacción, en lugar de una por escritura. En discos lentos la ganancia es mayor.
- Índices nuevos en relaciones (origen, destino, ámbito) y entidades (ámbito, peso). `facts_about` y la vista del grafo filtran en SQL.
- La búsqueda RAG ya no carga el texto de todos los fragmentos en memoria y selecciona los mejores con `argpartition`.
- Poda periódica de co-ocurrencias débiles y antiguas para que el grafo no crezca sin límite.

### Salón de reuniones con estética de Los Sims
- La mesa de reuniones del Salón es ahora una sala isométrica: suelo de tablas, paredes con zócalo, puerta, ventana, plantas, alfombra y una mesa ovalada de madera con jarrón de flores.
- Cada agente es un personaje con su rombo verde encima, ropa del color del agente, una tarjeta con su nombre, taza de café y portátil o libreta. El aspecto (piel, pelo, peinado) sale de su id, así que siempre es el mismo.
- Movimiento sin rigidez: todo se anima por tiempo real con transiciones amortiguadas. Los agentes entran andando por la puerta y se sientan, respiran, parpadean, miran a quien habla, asienten, gesticulan, teclean y beben café.
- Bocadillos blancos que se escriben poco a poco y se apartan para no taparse (como mucho 3 a la vez; 2 en el móvil). Las delegaciones vuelan como avión de papel, los aprendizajes encienden una bombilla y las propuestas ponen el rombo en ámbar.
- Tú te sientas de espaldas en primer plano. En pantallas estrechas se recortan las paredes, no la mesa.

### Importación de documentos y rastreo web: procesador al máximo
- **Importación en lote**: `POST /api/rag/import` con muchos ficheros a la vez. Cada documento suelto se lee en un núcleo distinto (`nexus/parallel.py`: pool de procesos, o de hilos en Android y con `NEXUS_NO_PROCESSES=1`). Si un fichero falla, los demás se importan igualmente. La Biblioteca envía los ficheros soltados en tandas de 20 y muestra el resumen.
- **Archivos comprimidos**: además de ZIP, ahora **RAR, 7z y TAR** (`.tar.gz`, `.tgz`, `.tar.bz2`, `.tar.xz`).
  - RAR y 7z usan la herramienta del sistema: `unrar`, `7z`/`7zz`, `bsdtar` o `unar`.
  - Se descomprimen en cuarentena con los mismos límites anti‑bomba y anti‑*zip slip*. Los ficheros cifrados o dañados se descartan y se informa de ellos.
  - Si falta la herramienta, Nexus-Office dice cuál instalar en cada sistema.
- **Nuevos formatos de documento**: OpenDocument (ODT, ODS, ODP), PowerPoint (PPTX), Excel (XLSX), EPUB y RTF, además de texto y código (`nexus/rag/readers.py`). `GET /api/rag/formats` los lista.
- **Rastreo web en paralelo**:
  - Descarga varias páginas a la vez por conexiones reutilizadas (`performance.crawl_connections`, de 4 a 8 por defecto).
  - Analiza las páginas en varios núcleos.
  - Mantiene el mismo orden y resultado que el rastreo secuencial.
  - Con `Crawl-delay` en robots.txt va de una en una, como antes.
- **Embeddings más rápidos**: el motor *hashing* reparte los lotes grandes entre núcleos. Ollama recibe lotes de 128. Los fragmentos se guardan con una sola transacción.
- Nueva sección de configuración `performance`: `workers` y `crawl_connections`, con 0 = automático.

### Descargar además de copiar
- Cada bloque de código del chat tiene los botones **COPIAR** y **DESCARGAR**. El fichero se guarda con la extensión del lenguaje.
- Cada respuesta se puede descargar en `.md`.
- Las propuestas de herramientas se pueden descargar en `.py`.
- En las apps Android, el sistema pregunta dónde guardar.

### Dos apps Android (versión 1.4.0)
- **Nexus-Office VPN** (`Nexus-Office-1.4.0-android-vpn.apk`, `ai.nexus.office.client`, Android 7+): sustituye a la app cliente 1.3.
  - Conecta con el Nexus-Office del PC (Windows, Linux o macOS) por un **túnel WireGuard cifrado**: Curve25519, ChaCha20‑Poly1305 y clave precompartida por móvil.
  - Funciona en casa y fuera. Solo pasa por el túnel el tráfico de la app.
  - Mantiene la conexión por Wi‑Fi y por HTTPS anclado.
  - Se compila sin Gradle con `packaging/build_apk.py` e incluye `libwg-go.so` oficial, con la huella comprobada.
  - **Firmada con una clave nueva**: desinstala la app 1.3 antes de instalarla.
- **Nexus-Office autónomo** (`Nexus-Office-1.4.0-android-autonomo.apk`, `ai.nexus.office.autonomo`, Android 9+): Nexus-Office completo dentro del móvil, sin PC.
  - **La APK lo lleva todo menos los modelos**: Python 3.12 para ARM64, Nexus-Office, sus dependencias y `llama-server`.
    - `llama-server` va en tres variantes (ARMv8, dotprod, i8mm) y se elige según la CPU.
  - **Modelo según el móvil**: solo descarga el modelo adecuado a su RAM (SmolVLM 500M, Qwen3‑VL 2B o 4B). Con Wi‑Fi empieza solo; con datos móviles pregunta.
  - Servidor en `127.0.0.1` dentro de un servicio en primer plano.
  - **Sin SDK, NDK ni Gradle de Google**:
    - `packaging/build_android_runtime.sh` compila Python y llama.cpp para `aarch64-linux-musl` con zig y lo prueba emulando ARM64 con qemu.
    - `packaging/build_apk_autonomo.py` monta la APK.
  - Resolvedor DNS propio (`nexus/android_dns.py`), porque Android no tiene `/etc/resolv.conf`.
  - Las herramientas que ejecutan Python lanzan el intérprete a través del cargador (`nexus/proc.py: python_cmd`).
- `nexus/android_main.py`: arranque de Nexus-Office dentro de la app, con datos privados, ajustes para móvil, certificados raíz y la variante de `llama-server` adecuada a la CPU.
- Perfil de hardware para Android: modelos más pequeños según la RAM, como mucho 4 hilos, y solo modelos que la app puede usar.

### VPN cifrada en el PC
- Nuevo `nexus/remote/vpn.py` y panel *Red COOP → VPN cifrada para la app Android*.
  - Genera las claves y la configuración `wg-quick` del PC.
  - Genera un código `NEXUSV1:` (o un `.conf` para la app oficial de WireGuard) por móvil.
- Levanta o recarga el túnel solo si Nexus-Office tiene permisos. Si no, da los comandos para Windows, Linux, macOS y WSL.
- Abre el puerto UDP por UPnP.
- Red del túnel `10.78.0.0/24`, distinta de la red cooperativa.
- API `/api/vpn…`, documentación en [VPN](docs/VPN.md).
- Prueba de extremo a extremo con WireGuard real: `packaging/test_vpn_e2e.sh`.

### También en esta versión
- **ZIP con proyectos o documentación** como entrada, desde el chat (📎) o la Biblioteca RAG. Se descomprime de forma segura en `data/sandbox/proyectos/<nombre>/` y sus documentos y código se indexan en el RAG con la ruta de cada fichero. El mensaje del chat indica al agente dónde está. Detalles en [RAG](docs/RAG.md#archivos-zip-rar-7z-y-tar-con-proyectos-o-documentación).
- **Rastreo (crawling) de sitios de documentación** para el RAG: desde la Biblioteca (*RASTREAR*), el chat (*«rastrea la documentación de https://…»*) o la herramienta `crawl_docs` del Investigador. Recorre la sección (o todo el dominio) respetando robots.txt y el sitemap, indexa las páginas como un documento con la URL en cada fragmento y aprende un resumen. Volver a rastrear actualiza. El agente Nexus-Office la tiene siempre; el Investigador, en instalaciones nuevas. Detalles en [RAG](docs/RAG.md#rastreo-crawling-de-un-sitio-de-documentación).
- `file_list` acepta una subcarpeta. Programador gana `rag_search`, e Investigador gana `file_list`/`file_read` (solo en instalaciones nuevas: los agentes ya creados en `data/agents` no cambian).

### Pruebas
- 127 pruebas: grafos por agente, archivos (incluidos RAR reales: RAR3, RAR5 sólido, cifrado y con enlace malicioso), formatos, importación en lote, rastreo paralelo idéntico al secuencial, VPN, app Android autónoma (DNS propio, variante de CPU, modelos por RAM) y arranque autónomo.
- La APK autónoma se probó emulando ARM64 con qemu, arrancada igual que la app:
  - descompresión del runtime;
  - Nexus-Office responde en unos 16 s;
  - importación de un ZIP;
  - Python hijo lanzado por el cargador;
  - `llama-server` de la variante adecuada;
  - parada limpia con SIGTERM.

## 1.3.0 — 2026-10-12
- **Acceso remoto por internet** (`nexus/remote/`): un segundo puerto HTTPS (8443 por defecto) sobre la misma aplicación; el puerto local no cambia.
  - **Cifrado:** solo TLS 1.3. El intercambio de claves es post‑cuántico (X25519MLKEM768) o X25519, con secreto hacia adelante. Los datos van con AES‑GCM, o con ChaCha20‑Poly1305 si el cliente lo prefiere.
  - **Identidad del servidor:** certificado propio ECDSA P‑256 anclado por su huella SHA‑256.
  - **Dispositivos emparejados:** código de un solo uso de 60 bits que caduca en 10 minutos. Cada dispositivo recibe una llave de 256 bits (el servidor solo guarda su huella) y se puede revocar al momento.
  - **Protección del puerto:** `RemoteGate` exige la llave en HTTP y WebSocket aunque la conexión venga del propio equipo. Añade cabeceras de seguridad y una cookie `HttpOnly`/`Secure`/`SameSite=Strict`.
  - **Fuerza bruta:** 8 fallos en 15 minutos bloquean la IP, tanto en códigos como en el PIN de administrador. No se aplica en el propio equipo.
  - **Router:** apertura del puerto por UPnP (solo a petición), IP pública y aviso de CGNAT con alternativas (Tailscale, ZeroTier, túnel).
  - Panel en *Red COOP → Acceso remoto*.
  - Apagado limpio de ambos puertos en 3 segundos como máximo, aunque un móvil se haya quedado sin cobertura.
- **Asistente del router** (*Ajustes*, y botón en *Red COOP → Acceso remoto*):
  - Detecta la puerta de enlace, la IP y la MAC de este equipo.
  - Identifica la marca del router (15 fabricantes y operadores) y abre su configuración en el navegador.
  - Si el router admite UPnP, abre el puerto con un clic. Si no, muestra la ruta del menú y la regla exacta para copiar, y aconseja la reserva DHCP.
  - Comprueba la IP pública y el CGNAT, y genera el código para la app.
  - Solo lee: nunca inicia sesión en el router.
  - Tolera routers con cabeceras HTTP no estándar o TLS antiguo.
- **App Android 1.3:** *Conectar desde internet* con el código `NEXUSR1:…`.
  - Ancla la huella del certificado: rechaza cualquier otro servidor.
  - Elige sola la dirección que responde (internet, casa o Tailscale).
  - Se empareja automáticamente y guarda la llave.
- Guía [Acceso remoto](docs/ACCESO_REMOTO.md) y API documentada.

## 1.2.0 — 2026-10-11
- **Interfaz adaptativa para móvil y tablet**: `js/device.js` detecta antes del primer pintado el cliente (app Android, PWA o navegador), el tipo de pantalla, la orientación, si es táctil y si el equipo es modesto, y elige el diseño.
  - **Móvil**: barra inferior con Chat, Salón, Núcleo y Estudio más la hoja **«Más»** con el resto de secciones; avatar en franja plegable sobre el chat (se recoge sola con el teclado abierto); controles de 44 px; en horizontal, barra lateral compacta.
  - **Tablet**: avatar en franja en vertical y en columna lateral en horizontal; rejillas a una o dos columnas.
  - En pantallas táctiles, Intro hace salto de línea y se envía con el botón; acciones de los mensajes siempre visibles.
  - Equipos modestos: sin desenfoques ni animaciones de fondo, estrellas a 30 fps y avatar 3D sin antialias; los avatares dejan de dibujar cuando no se ven.
  - Ajuste **«Diseño de la interfaz»** (automático, móvil, tablet, escritorio), guardado solo en ese dispositivo; también `?layout=phone|tablet|desktop|auto`.
- **App Android 1.2**: informa de la clase de pantalla oficial (móvil o tablet, ≥ 600 dp), botón **Atrás** integrado (cierra hojas y diálogos y vuelve al chat antes de salir), barras del sistema con el color del tema, respuesta háptica y aviso de giros, plegables y multiventana.

- `packaging/split_parts.py`: prepara `dist/envio/` para enviar los paquetes al móvil. Divide los grandes en partes de menos de 25 MB, con scripts para unirlas y comprobación SHA-256.
- **`requirements.txt` de referencia completa**, generado por `packaging/requirements_ref.py`:
  - Paquetes pip con su versión mínima y la versión probada.
  - Python portable (python-build-standalone 3.11.17, build 20261009, para las 6 plataformas).
  - llama.cpp y stable-diffusion.cpp, con sus versiones probadas y variantes de binario.
  - Extras de voz y NPU, y herramientas de compilación.
  - Catálogo de pesos de IA y los pesos sugeridos para 11 perfiles de hardware.
- Los instaladores usan como Python de reserva esa misma versión probada (antes 3.11.10 de 2024).
- **Carpeta de código fuente limpio** en cada compilación (`dist/Nexus-Office-<versión>-codigo-fuente/` y su `.zip`): sin entorno, datos, modelos, cachés ni compilados. La compilación se detiene si encuentra claves de firma, configuración con secretos o logs.
- Corregido: si fallaba la red, la caché de la app instalada (service worker) devolvía la página principal en lugar de un script nuevo, y la interfaz se rompía.

## 1.1.0 — 2026-10-10
- Avatar **Geisha** reconstruido a partir de la hoja de personaje: segmentación de cada plano, rig de siluetas (casco visual) y proyección multivista por shader; busto y cuerpo entero (`packaging/geisha_assets.py` lo regenera desde otra hoja).
- **Mejorador de prompts** (LLM o reglas) para chat, imagen y música; herramienta `enhance_prompt` y mejora automática de prompts de imagen.
- **Gestor de modelos abierto** a cualquier modelo: repositorios completos, GGUF multiparte, emparejado automático de `mmproj`, `ollama pull`, anotaciones de compatibilidad/ajuste/velocidad y ★ recomendado.
- **Gestor de drivers** de la GPU con actualizadores oficiales (Intel DSA, páginas de NVIDIA/AMD, Windows Update, ubuntu-drivers/Mesa).
- **Editor de temas** con 7 plantillas, vista previa en vivo y exportación/importación.
- **App Android (APK)** cliente con descubrimiento en red, voz nativa y guía Termux; **clave de red local** para el acceso desde otros dispositivos; paquete Termux servido por el propio Nexus-Office.
- Instaladores **`.run`** autoextraíbles para Linux (normal y offline), paquete **Python** multiplataforma y **zip maestro** por plataformas.

## 1.0.0 — 2026-10-10
- Primera versión: agente multimodal portable (texto, visión, imagen, música, voz).
- Memoria semántica, grafo de conocimiento, aprendizaje por retroalimentación y avatar 3D del grafo.
- Sistema de agentes configurable con delegación y **salón virtual** (habilidades aprendidas y propuesta de nuevos agentes).
- Herramientas modulares supervisadas, sandbox, auditoría y propuestas de herramientas por los agentes.
- Detección de hardware (NVIDIA, AMD, Intel, Apple, NPU), perfiles óptimos, monitorización y autoajuste en cada arranque.
- Runtimes nativos llama.cpp / stable-diffusion.cpp por variante de hardware; llamadas nativas a herramientas.
- Gestor de modelos con Hugging Face, Ollama, ModelScope, Civitai y Kaggle; importación local; lector GGUF.
- Red cooperativa: LAN virtual cifrada entre instancias a través de internet.
- Modos Usuario y Administrador; webui futurista instalable como PWA.
- Instaladores para Windows (x64/ARM64, .exe gráfico), Linux (x86_64/ARM64, .deb), macOS, Android (Termux) y Docker.
- Biblioteca **RAG** (PDF/TXT/MD/HTML/DOCX, búsqueda híbrida, citas) y herramienta **URL → PDF estructurado** que publica, archiva y asimila el contenido.
- **Avatares seleccionables**: geisha del eclipse 3D animada, grafo neuronal y modelos GLB/GLTF/VRM propios con sincronía labial.
