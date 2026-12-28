# Oficina Herrero: estructuras metálicas

> **Desde la 4.8 la pestaña usa Efesto**, la última versión del proyecto Herrero (ver [Efesto](#efesto-la-última-versión-del-proyecto-herrero)).
> Lo que sigue a continuación describe también el **motor clásico**, que queda de respaldo cuando el paquete no trae
> Efesto y a petición del agente (`motor: clasico`).

La pestaña **HERRERO** (y el agente *Herrero*) es una oficina técnica de cerrajería y estructuras metálicas en
pequeño. Le describes la estructura con sus medidas, por ejemplo:

> Porche para dos coches de 6 x 4 m y 2,6 m de altura, galvanizado, cubierta de panel sándwich, a 650 m de altitud

y en menos de un segundo (también en el móvil y sin conexión) te entrega:

- los **perfiles** recomendados con sus comprobaciones (aprovechamiento de cada uno),
- el **despiece** con marca, cantidad, perfil, longitud y peso de cada pieza, y las chapas y anclajes,
- la **lista de corte** optimizada en barras comerciales de 6 o 12 m,
- las **uniones soldadas** con su garganta, metros de cordón, kilos de hilo y su símbolo ISO 2553,
- el **plano de montaje** A3 (alzado frontal, alzado lateral y planta a escala normalizada, con cotas y marcas),
- la **vista isométrica**,
- un **PDF de 3 hojas** (montaje; isométrica y despiece; lista de corte, chapas y comprobaciones),
- una **imagen realista** de la estructura,
- el despiece en **CSV** para la hoja de cálculo o el programa de presupuestos.

> **Aviso.** Es un **predimensionado orientativo** para presupuestar y preparar el taller. Una estructura real
> necesita el proyecto y la firma de un técnico competente (CTE) y su ejecución con marcado CE según EN 1090.

## Qué estructuras sabe hacer

| Tipo | Se reconoce por | Qué calcula |
|---|---|---|
| Porche, cochera, marquesina | porche, cochera, marquesina, carport, tejadillo, cubierta | Pórticos con jácena y pilares empotrados en la base, correas, placas base y de cabeza, levantamiento por viento |
| Pérgola | pérgola | Como el porche, con lamas |
| Nave | nave, hangar, cobertizo | Pórticos a dos aguas (pilar y dintel), correas, vigas de atado, cruces de San Andrés en cubierta y fachadas |
| Entreplanta | entreplanta, altillo, plataforma | Malla de pilares, vigas, viguetas, suelo (tramex, chapa, tablero o losa colaborante), barandillas, cruces |
| Escalera | escalera | Huella y contrahuella del CTE DB-SUA, zancas, peldaños de chapa lagrimada, barandilla |
| Barandilla | barandilla, baranda, antepecho | Montantes, pasamanos, travesaño y barrotes con hueco < 10 cm; altura 0,90 o 1,10 m según desnivel |
| Pasarela | pasarela, puente peatonal | Vigas, travesaños, suelo de tramex, barandillas a los dos lados, pilares y arriostramiento |

Del texto también se leen: medidas (`6x4x3`, `6 m de largo`, `luz 12 m`, `altura de 3,5 m`, en m, cm o mm),
**acero** (S235, S275, S355), **acabado** (galvanizado, pintado/antracita, oxirón/forja, blanco, verde, corten),
**cubierta** (sándwich, chapa, policarbonato, teja, lamas, sin cubierta), **suelo** (tramex, lagrimada, tablero,
colaborante), **uso** (vivienda, oficinas, almacén, público, comercial, industrial), **altitud** (nieve),
**zona de viento** (A, B, C), **pendiente** (% o grados), **separación** de pórticos (`pórticos cada 6 m`),
**desnivel** de una barandilla y `barandilla a los dos lados`. Lo que no se dice se toma por defecto y la
*Recepción* lo anota como supuesto. En *Ajustar datos* se puede fijar cualquier dato a mano.

## Cómo calcula (todo en código, nada de memoria del modelo)

El cálculo no depende del modelo de lenguaje: es Python determinista en `nexus/office/herrero_*.py`, así que da el
mismo resultado en el ordenador y en el móvil, con un modelo pequeño o sin modelo.

- **Perfiles**: IPE, HEA y HEB calculados con sus dimensiones nominales y los radios de acuerdo; tubos cuadrados,
  rectangulares y redondos EN 10219 con sus esquinas; UPN de tabla; redondos, cuadradillos, pletinas y angulares.
  Coinciden con las tablas de los fabricantes (IPE 200: 28,5 cm², Iy 1943 cm⁴, Wpl 221 cm³).
- **Acciones** (CTE DB-SE-AE): peso propio de cubierta o suelo, sobrecarga de uso (tabla 3.1), nieve aproximada por
  altitud (envolvente de la tabla E.2; si conoces la zona de clima, dásela con `nieve 0,6 kN`), viento con la
  presión dinámica de la zona y la altura, y fuerza horizontal en barandillas (3.2).
- **Combinaciones**: ELU 1,35 G + 1,5 Q principal + 1,5 ψ0 Q acompañantes; la sobrecarga de mantenimiento no se suma
  a la nieve. ELS con las cargas características.
- **Comprobaciones** (CTE DB-SE-A / EN 1993-1-1, γM0 = γM1 = 1,05): flexión plástica, cortante, flecha (L/300 en
  general, L/250 en cubiertas, L/350 en pasarelas), pandeo por flexión con las curvas europeas a, b y c,
  interacción axil-flector y esbeltez. Elige el **perfil más ligero** de las series adecuadas que cumple todas con
  un margen del 5 %.
- **Pilares**: porches y pasarelas en ménsula (Lcr = 2h) con la imperfección de 1/200 y el viento; naves con
  pórtico traslacional (Lcr,y = 2h); entreplantas biarticuladas con arriostramiento.
- **Placas de anclaje**: tamaño por el perfil, espesor por la presión en el hormigón HA-25 y por la tracción de los
  pernos (8.8, M16 a M24).
- **Soldaduras** (EN 1993-1-8): garganta mínima 3 mm (más con espesores gruesos) y máxima 0,7 t; la recomendada
  iguala la resistencia de la chapa más fina con cordón doble. Proceso 135 (MAG), hilo G3Si1 y gas M21.
- **EN 1090**: clase de ejecución recomendada (EXC1 o EXC2) y lo que exige (soldadores ISO 9606-1, WPS/WPQR, END).

## La oficina por puestos

| Puesto | Qué hace |
|---|---|
| Recepción | Entiende el encargo y anota los supuestos |
| Calculista | Cargas, perfiles y comprobaciones |
| Despiece | Piezas con marca, chapas, lista de corte y kilos |
| Delineante | Plano de montaje, isométrica y PDF |
| Soldador | Uniones, gargantas, símbolos ISO 2553, metros de cordón y requisitos EN 1090 |
| Montaje | Secuencia de montaje en obra |
| Fotografía | Imagen de la estructura |

El agente **Herrero** (lista de agentes y chat) usa esta oficina con la herramienta `herrero_proyecto` y explica el
resultado; en la pestaña, *Preguntar a la oficina* abre una conversación con él sobre el proyecto abierto. Las
oficinas de empresa *Estructuras metálicas* y *Herrería y forja* añaden además al **Calculista de estructuras** y al
**Delineante de estructuras metálicas**, que usan las mismas herramientas. El soldador de la oficina usa
`herrero_soldadura`.

## La imagen

- **Sin modelo de imagen** (por defecto, también en el móvil): un render en perspectiva de la geometría calculada,
  con cielo, césped y arboleda al fondo, losa de hormigón, luz del sol con sombras arrojadas, brillo según el acabado
  (el galvanizado brilla más que el oxirón) y una persona de 1,75 m como escala.
- **Con modelo de imagen** (Modelos → imagen, p. ej. SDXS o SD-Turbo con stable-diffusion.cpp) y la casilla *Imagen
  fotográfica con IA* marcada: además, una versión fotográfica que parte del render (imagen a imagen, fuerza 0,42),
  así la foto respeta las medidas y la forma de la estructura calculada.

## Ficheros

Cada proyecto se guarda en `<datos>/outputs/herrero/<id>/`: `proyecto.json` (todo el resultado), `proyecto.pdf`,
`plano-montaje.svg`, `isometrica.svg`, `despiece.csv` (separado por `;` para Excel o LibreOffice), `render.jpg` y,
con IA, `foto-ia.png`. La lista de *Proyectos guardados* los vuelve a abrir; borrarlos pide modo administrador.

## Herramientas y API

| Herramienta | Uso |
|---|---|
| `herrero_proyecto` | Encargo (y datos opcionales) → resumen, despiece, soldaduras y enlaces a los ficheros |
| `herrero_perfil` | Propiedades de un perfil y, con luz y carga o axil, su comprobación como viga o pilar |
| `herrero_soldadura` | Garganta mínima, máxima y recomendada, resistencia por cm, longitud para una fuerza y símbolo |

Rutas: ver [API](API.md#oficina-herrero-43).

## Límites

- Estructuras sencillas y regulares de las siete tipologías; no hace celosías, pórticos con puente grúa, cargas
  puntuales de maquinaria ni cálculo sísmico.
- Uniones atornilladas y nudos rígidos de nave con su descripción, sin cálculo de la tornillería del nudo.
- La nieve por altitud es una envolvente; el viento usa un coeficiente de exposición de entorno rural llano.
- No da precios: el peso y las barras sirven para pedir presupuesto al almacén.


## Efesto: la última versión del proyecto Herrero

[Efesto](https://github.com/josebamuro/herrero) es la app de Joseba de oficina técnica de estructuras metálicas (Dart y
Flutter, para Android, iPhone, Windows y Linux). Desde la 4.8 viene dentro de Agente IA y la pestaña **HERRERO** la usa
por defecto (interruptor *Usar Efesto*).

### Qué añade sobre el motor clásico

| Función | Motor clásico | Efesto |
|---|---|---|
| Tipologías | 7 | 13 (más cubierta de cerchas, torre o bancada, estantería de carga, cancela, valla, pórtico de polipasto y poste) |
| Entender la petición | reglas | reglas, diccionario y, si hay endpoint, IA; ficha «Lo que he entendido» con el origen de cada dato y corrección dato a dato |
| Perfiles | IPE, HEA, HEB, UPN, tubos, macizos y angulares | 37 series (inoxidable y aluminio incluidos) y prontuario |
| Corte | barras de 6 o 12 m | optimizador con plan por barra, retales útiles y merma de sierra |
| Uniones | soldaduras | chapas, tornillería y pernos, soldaduras con consumible, proceso y posición |
| Planos | plano de montaje A3 en SVG y PDF | planos CAD A3 (cajetín ISO 7200, acotación, detalles de uniones ISO 2553) en PDF color y plotter y en DXF |
| 3D | isométrica e imagen | isométrica, render 3D con z-buffer y sombras, modelo 3D en DXF y SketchUp 2017 (.dae) |
| Documentos | PDF de 3 hojas y CSV | proyecto completo, memoria de cálculo y apartados por destinatario (taller, soldador, montador, cliente…) |
| Presupuesto | no | materiales (barras del plan de corte, chapa, tornillería, cerramientos), fabricación, soldadura, acabados, montaje, margen e IVA; cada precio dice de dónde sale y los que faltan salen *sin precio* |
| Proyectos | lista | guardar con cliente y obra, abrir y borrar; los mismos que la app Efesto del equipo |
| Solo en la app completa | — | editor gráfico 2D/3D, importar planos y croquis (OCR y visión), facturas y tarifas, distribuidores cercanos y foto con IA |

### Cómo va dentro

- `bundled/runtimes/efesto/` lleva `herrero-tui` (el servidor de Efesto, Dart compilado sin Flutter) y, en Windows y
  Linux, la app completa (`herrero.exe` / `herrero`). `nexus/efesto.py` lo arranca la primera vez que se abre la
  pestaña o lo pide el agente, **solo en 127.0.0.1** y con una clave aleatoria; `server/rutas_herrero.py` le pasa las
  peticiones en `/api/herrero/efesto/...` (ver [API](API.md#efesto-48)).
- Datos: la carpeta de la app Efesto del equipo (`%APPDATA%\es.herrero\herrero\datos`,
  `~/.local/share/es.herrero.herrero/datos`, `~/Library/Application Support/es.herrero.herrero/datos`), así la pestaña
  y la app completa comparten proyectos, base de precios y tarifas del taller. `efesto.datos` en la configuración la
  cambia. Los ajustes propios del servidor (endpoint de IA) van en `<datos de Agente IA>/efesto/tui.json` y no tocan
  los de un Efesto instalado aparte.
- IA: si FreeLLMAPI tiene clave, se le pasa a Efesto como endpoint compatible con OpenAI (`efesto.ia: false` lo
  apaga); sin ella entiende con reglas y diccionario. Los modelos locales de Efesto (si se bajaron en su app) también
  valen.
- Precios: los presupuestos salen de la base de precios de Efesto. Se rellena en la app completa (*Precios*: facturas,
  tarifas, webs de distribuidores y precios a mano); las partidas sin precio no suman y se dicen.
- Si Efesto no viene en el paquete, no arranca o se apaga (`efesto.activo: false`), la pestaña y el agente usan el
  motor clásico.

### Android y la app Kotlin

El ejecutable de Dart de Linux ARM64 no se puede lanzar tal cual en Android (enlaza con glibc y Android usa bionic).
La APK lleva, con nombres `lib*.so` para que Android los deje ejecutar desde las bibliotecas nativas:

| Fichero | Qué es |
|---|---|
| `libefesto-ld.so` | cargador de glibc de Termux (`termux-glibc`, parcheada para el filtro seccomp de Android) |
| `libefesto-glibc-*.so` | libc, libm, libdl, libpthread, librt, libresolv y libnss_files |
| `libefesto-run.so` | `dartaotruntime` del SDK de Dart para Linux ARM64 |
| `libefesto-aot.so` | snapshot AOT de `herrero-tui` compilado para Linux ARM64 |
| `libefesto-font-*.so` | Roboto para los PDF |

Se lanza `libefesto-ld.so --library-path <glibc> libefesto-run.so libefesto-aot.so --servidor ...` (un ejecutable de
Dart lanzado por el cargador no encuentra su snapshot; por eso va como snapshot aparte). Lo hacen `nexus/efesto.py`
en la APK autónoma y `Efesto.kt` en la app Kotlin, con los datos en `<datos>/efesto/`. En el móvil no hay app completa
de Efesto: todo va en la pestaña.

### ¿Reescribir Efesto en Kotlin?

Se midió antes de decidir (PC de 4 núcleos, nave de 30 × 15 m):

| Paso | Tiempo |
|---|---|
| Cálculo completo de Efesto (ficha, diseño, comprobaciones, corte, presupuesto), con la petición HTTP | 7-9 ms |
| Planos A3 en PDF / DXF / SketchUp | 12 ms / 10 ms / 44 ms |
| Render 3D en PNG (z-buffer por software) | 650 ms |
| Proyecto completo en PDF (con el render dentro) | 950 ms |
| Motor clásico en Python: cálculo / proyecto con PDF, SVG e imagen | < 1 ms / 0,5-0,7 s (hace mucho menos) |

Efesto ya es código máquina (Dart AOT), igual que lo sería Kotlin compilado por ART: reescribir unas 30 000 líneas no
haría más rápido el cálculo (que ya es instantáneo) y dejaría dos copias que se separarían con cada versión de Efesto.
Lo único que pesa es el render por software; si en el móvil hiciera falta más rapidez, lo que compensaría es dibujar
solo el render con la GPU de Android desde Kotlin, no portar el motor.
