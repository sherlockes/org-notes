# 🧠 Org Notes

Aplicación Android **nativa** para trabajar con un repositorio
[Org-Roam](https://www.orgroam.com/) alojado en GitHub, **sin servidor
intermedio**: la app habla directamente con la API de GitHub, cachea las
notas en el dispositivo y funciona offline.

Nace como evolución de la app envoltorio de
[sherlockes/notas](https://github.com/sherlockes/notas) (PWA + WebView):
aquí no hay WebView ni contraseña de proxy que teclear; desbloqueas con
huella y estás dentro de tus notas.

## Estado

**Fase 3 en marcha (v0.7.2): grafo de notas y sincronización
automática al abrir** (la v0.7.1 corrige el salto del zoom del grafo
al soltar el pellizco; la v0.7.2 hace el borde de los nodos y las
etiquetas proporcionales al zoom), sobre la fase 2 (lectura, edición y captura),
con la misma apariencia
que la PWA de notas y autoactualización desde este repositorio. La
pantalla principal es la **vista árbol móvil de la PWA** (ver abajo), con
la lista/búsqueda accesible desde el menú. La estructura de pantalla es
de cabecera de altura fija anclada arriba (corrección de la pantalla sin
notas de la v0.3.0/0.3.1). La cabecera es compacta (50dp): «🧠
Org-Notes» con la versión en pequeño a continuación en la misma línea
y sin chip de usuario (el repo se sincroniza solo al abrir la app,
sin opción en el menú ☰); no hay línea de
estado (repo y caché se ven en Ajustes) y el editor usa todo el ancho/alto sin cuadro
exterior alrededor del texto. La barra de la nota es **la misma en la vista renderizada y en la de
edición** (ancho entero bajo la navbar, misma altura y botones en las
mismas posiciones, sin botón de atrás: se vuelve con el gesto/botón del
sistema), con iconos **flat monocromos** dibujados como vectores en
código (`FlatIcons.kt`: nota, lápiz diagonal, «I» de información,
disquete clásico y llave fija de boca abierta, contornos tipo
Feather/Lucide de trazo 2,0 sin macizar —los rellenos se empastaban—,
verificados renderizando las rutas a tamaño grande y de botón; en la
v0.4.9 se corrigió el doble escalado del trazo que los macizaba) en
lugar de emojis de
colores; el mismo estilo se aplica a los iconos del cajón de
herramientas del editor. En el lector los botones son editar e info ▾;
en el editor, guardar y herramientas ▾, con un punto ámbar de cambios
sin guardar en un hueco fijo para que la barra no salte al cambiar de
vista. Los **bloques de código** se renderizan como en la PWA: caja
`#0b1120` con cabecera superficie (lenguaje en mayúsculas y botón
«Copiar» que copia el código completo y confirma con «Copiado!») y
cuerpo monoespaciado rosa con **scroll horizontal propio**, sin partir
las líneas largas; `#+begin_example` lleva cabecera «EJEMPLO», las
citas van como bloque diferenciado con borde acento, las tablas
monoespaciadas con scroll horizontal y el código en línea `~…~`/`=…=`
como píldora rosa. Cada encabezado se renderiza como bloque propio con
separación inferior, también cuando el siguiente encabezado o bloque va
sin línea en blanco en el `.org` (v0.5.1; antes los encabezados
consecutivos se pegaban en la misma línea), y la negrita acepta tanto
`*…*` Org como `**…**` estilo Markdown (p. ej. `- **Función:** …`).
El panel de backlinks lleva un hueco claro respecto al final de la
nota y respiro inferior (v0.5.2; antes sus márgenes se perdían al
añadirlo a la vista). Los párrafos **refluyen** al ancho de pantalla
(v0.5.3): el salto de línea simple del `.org` se convierte en espacio
—también en continuaciones de ítems de lista y dentro de citas, y los
enlaces/énfasis que cruzan el salto se reconocen—, la línea en blanco
sigue separando párrafos y código/tablas conservan sus líneas. Los
delimitadores de énfasis van pegados a palabra al estilo Org, para que
rutas como `sherlockes/brain` o `snake_case` no se lean como cursiva
o subrayado. En la v0.6.0 desaparece la opción «Dos columnas» de
Ajustes (el árbol va siempre 50/50 y la lista a pantalla completa) y
las fichas de la lista son compactas, sin botones Ver/Editar: tocarlas
abre el lector.
En la v0.6.1 el hueco entre fichas va como divisor
transparente de la lista (el margen de cada ficha no lo honra
`ListView` y no se veía), «Lista y búsqueda» del menú lleva siempre a
la pantalla de todas las notas (no a la nota seleccionada) y «Nueva
nota» sale del menú principal (crear sigue en el botón «➕ Nueva» junto
al buscador).
En la v0.7.0 «Sincronizar» sale del menú de navegación: el repositorio
se sincroniza **solo cada vez que se abre la app** (tras desbloquear
con huella, una vez por sesión, en segundo plano sin bloquear: la
vista se ve al instante desde la caché y se refresca al terminar si
hubo cambios, con aviso discreto solo si cambió algo o si falló; la
manual queda en Ajustes). Y llega el **grafo de notas** (menú ☰ →
«🕸️ Grafo»), nativo en Canvas sin librerías, como el de la PWA:
nodos punto con borde azul y tamaño según conexiones, aristas índigo
con flecha, layout de fuerzas (repulsión + muelles + gravedad, con
semilla fija para que el dibujo sea estable entre aperturas) animado
hasta estabilizar, huérfanas visibles, arrastrar para desplazar,
pellizcar para zoom, tocar un nodo lo resalta con sus vecinos y
tocarlo otra vez (o doble toque) abre la nota renderizada; botón
«⛶ Encuadrar» para recentrar. La lógica del layout vive en
`GraphLayout.kt` (código puro, probado en JVM).

- Conectar a un repositorio Org-Roam existente de GitHub o **crear uno
  nuevo** desde la app (privado, inicializado con `index.org`,
  `borrador.org` y `.gitignore`).
- Sincronización incremental **automática al abrir la app** (tras el
  desbloqueo, una vez por sesión, en segundo plano): solo se descargan
  los `.org` cuyo SHA ha cambiado; los borrados en remoto desaparecen
  de la caché local. Sin opción en el menú; manual en Ajustes.
- Caché local SQLite: lista de notas, búsqueda por título/etiquetas/
  contenido y lectura **offline**.
- **Vista árbol 50/50** como la móvil de la PWA, pantalla principal tras
  desbloquear: a la izquierda la cadena de navegación desde la raíz
  (tarjetas con ↓ entre ellas, activa con borde azul) y abajo, pegadas al
  fondo, las notas **huérfanas** (sin enlaces entrantes, borde
  discontinuo y badge «n →»); a la derecha los enlaces salientes de la
  nota activa («título →»). Tocar un enlace lo añade a la cadena y carga
  sus salientes; tocar una tarjeta de la cadena vuelve a ese nivel;
  tocar una huérfana muestra sus enlaces. Para **abrir una nota** en
  formato lectura, con el Org renderizado (encabezados, enlaces, listas,
  bloques, tablas y backlinks): botón **↗** discreto de su tarjeta en la
  columna izquierda (también en huérfanas) o
  pulsación larga en tarjeta o enlace; atrás regresa al árbol en el
  mismo estado, con la cadena y la huérfana seleccionada intactas. El botón
  atrás recorta primero la cadena. Todo desde la caché local, offline.
- **Lista y búsqueda** (menú ☰ → «📝 Lista y búsqueda»): buscador,
  barra de etiquetas y fichas **compactas** a pantalla completa, con un
  aire mínimo entre ellas y sin botones: tocar una ficha abre la nota
  en el lector renderizado a pantalla completa, y atrás vuelve a la
  lista conservando búsqueda y posición (el botón atrás también recorre
  el historial de notas enlazadas). No hay opción de columnas en
  Ajustes: las dos columnas 50/50 son solo de la vista árbol, siempre.
- **Grafo de notas** (menú ☰ → «🕸️ Grafo»): pantalla completa con
  todas las notas de la caché como nodos (también las huérfanas) y
  aristas por enlaces `[[id:…]]`/`[[file:…]]`, como el grafo vis.js de
  la PWA pero dibujado en Canvas propio. Arrastrar desplaza, pellizcar
  hace zoom, tocar un nodo lo resalta con sus vecinos (aristas
  moradas) y muestra su título y nº de enlaces abajo; tocarlo otra vez
  o doble toque abre la nota en el lector y atrás vuelve al grafo.
- Lector nativo de Org como la PWA: barra de nota fina bajo la navbar
  (icono de nota flat, «título (ruta)», lápiz azul e info ▾), encabezados de nivel 1 en
  azul con línea separadora, `#+TOC: headlines N` renderizado como caja
  «📑 TABLA DE CONTENIDOS» (borde izquierdo acento, entradas indentadas
  que hacen scroll a su encabezado), etiquetas de encabezado
  (`* Título :tag:`) como píldoras `#tag` bajo el título —y en listas
  como píldora en línea—, negrita/cursiva/código, listas y checkboxes,
  bloques `#+BEGIN_SRC`/`QUOTE`, tablas, enlaces `[[id:…]]`/`[[file:…]]`
  clicables entre notas, enlaces web azules subrayados con «↗» al
  navegador y sección de **backlinks**. El render vive en `OrgRenderer.kt` (código
  puro, probado en JVM con notas tipo index/bash); cajones
  `:PROPERTIES:` y keywords `#+…` no se muestran. (Hasta la v0.4.1 un
  índice de grupo erróneo en la regex de listas hacía que toda nota con
  lista se viera en crudo; corregido en la v0.4.2.)
- Captura al compartir: desde cualquier app, «Compartir → Org Notes»
  añade el enlace o texto a `borrador.org` como
  `[[url][título]]`, sin duplicar la URL.
- Autoactualización desde este repositorio público: la app comprueba
  `version.json` al abrir, descarga el APK de `releases/org-notes.apk`,
  verifica su SHA-256 y lo instala conservando datos y credenciales.
- Si algo falla, Ajustes → «Último error» muestra el último cierre o
  error recuperado con botón para copiarlo y poder diagnosticarlo.
- **Apariencia como la PWA de notas**: navbar compacta 🧠 Org-Notes
  (con la versión al lado, sin chip de usuario) con enlaces
  🌳 Árbol / 📝 Lista / 🕸️ Grafo / ⚙️ Configuración,
  tarjetas de nota con ruta y etiquetas y pie
  Ver/Editar, barra de etiquetas con conteos, barra de nota con ✏️ y
  cajón de detalles ℹ️ (fecha, ID, etiquetas, eliminar), panel de
  backlinks, y editor con la misma barra de herramientas (encabezados,
  B/I/código, TOC, bloque de código, tarea, enlace web y enlace a nota).
- **Nota de inicio**: es la **raíz del árbol** al desbloquear, como la
  nota inicial de la PWA. En Ajustes → «Nota Inicial» se elige con
  buscador cualquier nota sincronizada (o «Ninguna»); se guarda por
  repositorio. También desde el cajón ℹ️ de una nota con «🏠 Usar como
  nota de inicio». Sin configurar, la raíz es la nota
  `index`/`_index`/`inicio`/`home` si existe, o la primera nota. Si la
  nota de inicio desaparece del repo, avisa una vez y la raíz vuelve a
  resolverse sola.
- **Edición completa contra GitHub** (ver abajo): editar, crear y borrar
  notas con gestión de conflictos y borradores locales.

### Plan por fases

1. **Fase 1:** conexión/creación de repo, sincronización, lista,
   búsqueda, lectura y captura al compartir.
2. **Fase 2 (actual):** crear, editar y borrar notas desde la app, con
   gestión de conflictos (SHA) y borradores locales persistentes.
3. **Fase 3 (en marcha):** grafo de enlaces (v0.7.0, nativo en Canvas
   con layout de fuerzas), notas diarias (dailies) y adjuntos e
   imágenes del repositorio.

### Edición de notas

- **Editar:** botón ✏️ en la barra de la nota (o «Editar» en su tarjeta).
  Editor Org monoespaciado (13sp, sin ajuste de línea: cada línea
  original ocupa una sola línea, con scroll horizontal y vertical)
  con la barra de herramientas de la PWA
  (🛠️): encabezados H1–H3, negrita, cursiva, código en línea, TOC,
  bloque `#+begin_src`, tarea `- [ ]`, enlace web y enlace a otra nota
  Org-Roam con buscador (`[[id:…][título]]`). Guardar con 💾 sube el
  cambio a GitHub con el SHA actual (commit `Update note: <título>`) y
  actualiza la caché e índice locales sin resincronizar todo.
- **Conflictos:** si la nota cambió en GitHub desde que la abriste
  (Emacs, PWA…), al guardar aparece un diálogo: sobrescribir con tu
  versión, recargar la remota descartando la local (con confirmación) o
  seguir editando. Nunca se pierde texto en silencio.
- **Sin conexión:** si guardar falla, el texto queda como **borrador
  local persistente** en el móvil (indicador «● sin guardar» y aviso al
  salir del editor); al volver a editar la nota se ofrece recuperarlo y
  se reintenta con 💾. El borrador conserva el SHA base, así que si el
  remoto cambió entretanto saltará el diálogo de conflicto.
- **Nueva nota:** botón «➕ Nueva» junto al buscador, como en la PWA:
  título, etiquetas opcionales y nombre de fichero autogenerado
  (`slug.org`, con sufijo `_2`, `_3`… si ya existe) con vista previa de
  la plantilla Org-Roam (`:ID:` UUID, `#+title:`, `#+date:`,
  `#+filetags:`). Se crea en GitHub en la carpeta configurada y se abre
  en el editor.
- **Borrar:** en el cajón ℹ️ de la nota, «🗑️ Eliminar» con confirmación;
  borra el fichero en GitHub y limpia caché, historial y nota de inicio
  si era esa.
- Las notas enormes que la app lee recortadas no se pueden editar desde
  la app (guardar perdería el resto); se explica al intentarlo.

## Uso

1. Instala el APK (`releases/org-notes.apk` de este repo). A partir de
   la v0.2.0 la app se actualiza sola; las v0.1.x buscaban en GitHub
   Releases, así que la 0.2.0 hay que instalarla a mano una vez.
2. En la primera ejecución elige:
   - **Conectar repo:** propietario, repositorio, rama (por defecto
     `main`), carpeta opcional dentro del repo y tu token de GitHub.
   - **Crear repo nuevo:** nombre y token con permiso para crear
     repositorios; la app lo crea privado y lo inicializa como Org-Roam.
3. Confirma con huella o PIN: el token queda cifrado en el dispositivo.
4. La app sincroniza y abre la **vista árbol** desde tu nota raíz
   (`index` o la nota de inicio que elijas en Ajustes): navega por los
   enlaces de la derecha y abre notas con ↗. La lista y el buscador
   están en el menú ☰. Comparte enlaces a Org Notes para capturarlos en
   `borrador.org`.

### El token de GitHub, paso a paso (para novatos)

Org Notes habla directamente con GitHub, sin servidor intermedio, y para
ello necesita permiso para leer y escribir en tu repositorio de notas.
Ese permiso se da con un **token**: piensa en él como una llave especial
que solo abre una puerta concreta. **No es tu contraseña de GitHub** (esa
no debes dársela a ninguna app): el token solo sirve para lo que tú
autorices, puedes ponerle fecha de caducidad y puedes cancelarlo en
cualquier momento sin afectar a tu cuenta.

En la app, el token se guarda cifrado en tu teléfono y solo se descifra
con tu huella o PIN. Nunca sale del dispositivo salvo para hablar con
`api.github.com` por HTTPS.

#### Generar el token

1. Entra en [github.com](https://github.com) con tu cuenta.
2. Pulsa tu **foto de perfil** (arriba a la derecha) y entra en
   **Settings**.
3. En el menú de la izquierda, baja hasta **Developer settings**.
4. Entra en **Personal access tokens → Fine-grained tokens**.
5. Pulsa **Generate new token**.

   Atajo: este enlace te lleva directo al formulario, ya con la sesión
   iniciada: <https://github.com/settings/personal-access-tokens/new>
   (la app también tiene un botón que lo abre en el navegador).

#### Qué poner en cada campo

- **Token name:** un nombre para reconocerlo, por ejemplo `Org Notes`.
- **Expiration:** la fecha de caducidad. Recomendado: **90 días** o
  **1 año** si no quieres repetir el proceso a menudo. Cuando caduque,
  la app dejará de sincronizar y solo tendrás que generar otro token y
  pegarlo en Ajustes → «Cambiar repositorio o token».
- **Repository access:** elige **Only select repositories** y selecciona
  **solo tu repositorio de notas**. Así, aunque el token se filtrara,
  no daría acceso a ningún otro repositorio tuyo.
- **Permissions → Repository permissions:** busca **Contents** y ponlo en
  **Read and write**. Es el único permiso que necesita la app: leer tus
  notas para sincronizar y escribir cuando capturas un enlace a
  `borrador.org`. Todo lo demás déjalo como está (sin acceso).
- Pulsa **Generate token** y confirma.

#### Copiarlo y pegarlo en la app

GitHub te mostrará el token (una cadena larga que empieza por
`github_pat_`) **una sola vez**. Cópialo en ese momento: si cierras la
página sin copiarlo, no podrás volver a verlo y tendrás que generar
otro. Después abre Org Notes, pégalo en el campo «Token de GitHub» de la
pantalla de configuración y pulsa «Validar y guardar».

#### Advertencias

- **No compartas el token con nadie**: ni por chat, ni por correo, ni lo
  subas a ningún repositorio. Quien lo tenga puede leer y modificar tu
  repositorio de notas hasta que caduque o lo revoques.
- Si crees que se ha filtrado, entra en la misma página de *Fine-grained
  tokens*, pulsa **Revoke** sobre el token y genera uno nuevo.
- No necesitas guardar una copia: si lo pierdes, generas otro en un
  minuto y lo pegas en la app.

#### Caso especial: crear el repositorio desde la app

Si aún no tienes repositorio de notas y quieres que la app lo cree,
el token necesita además poder crear repositorios: en **Repository
access** elige **All repositories** (un token limitado a repos concretos
no puede crear uno nuevo) y en **Repository permissions** añade
**Administration: Read and write**, además de **Contents: Read and
write**.

Ese token es más poderoso de lo que la app necesita en el día a día, así
que una vez creado el repositorio te recomendamos generar un segundo
token limitado solo a ese repo (como se explica arriba) y sustituirlo en
Ajustes → «Cambiar repositorio o token». Después puedes revocar el token
de administración.

## Seguridad

- El token se cifra con **AES-256-GCM** usando una clave de **Android
  Keystore** que exige autenticación biométrica fuerte (o PIN/patrón) en
  cada uso y se invalida si se registra una huella nueva.
- El token solo se envía a `api.github.com` por HTTPS. Sin tráfico en
  claro, `allowBackup=false`.
- En el dispositivo solo quedan la configuración del repo (no secreta), el
  IV, el token cifrado y la caché de notas.
- Cada guardado en GitHub es un commit: el historial del repo es tu red de
  seguridad.

## Compatibilidad Org-Roam

No hay formato propio: son los mismos ficheros `.org` con `:ID:` en el
cajón `:PROPERTIES:` y `#+filetags:` que usa Emacs. Puedes trabajar con el
mismo repositorio desde Emacs y desde la app; si editas la misma nota en
ambos sitios a la vez, GitHub detectará el conflicto por SHA.

## Compilar

Requiere JDK 17, Android SDK (platform 35, build-tools 35) y Gradle 8.9.
No hay gradle wrapper en el repo; se usa el Gradle instalado:

```bash
gradle assembleDebug        # APK debug
gradle assembleRelease      # APK release (firmado si hay variables de firma)
```

La firma release se lee de variables de entorno; si falta alguna, el build
release queda sin firmar:

| Variable            | Contenido                          |
|---------------------|------------------------------------|
| `KEYSTORE_FILE`     | Ruta al keystore (`.keystore`)     |
| `KEYSTORE_PASSWORD` | Contraseña del keystore            |
| `KEY_ALIAS`         | Alias de la clave                  |
| `KEY_PASSWORD`      | Contraseña de la clave             |

Sin dependencias de terceros: solo el framework de Android (Kotlin, sin
AndroidX). minSdk 30 (Android 11+), targetSdk 35.

## Autoactualización y publicación de versiones

La app se actualiza sola, sin servidor: al arrancar (tras desbloquear,
sin opción manual en el menú ni en Ajustes) comprueba
`https://raw.githubusercontent.com/sherlockes/org-notes/main/version.json`.
Si el `versionCode` publicado es mayor que el instalado, ofrece
actualizar con las novedades, descarga el APK, verifica su SHA-256 y lo
instala con `PackageInstaller` conservando datos y credenciales (Android
pide una única confirmación, y la primera vez el permiso de instalar
aplicaciones desconocidas para Org Notes).

Contrato de `version.json` (en la raíz del repo):

```json
{
  "versionCode": 4,
  "versionName": "0.2.1",
  "apk": "https://raw.githubusercontent.com/sherlockes/org-notes/main/releases/org-notes.apk",
  "sha256": "<hex del APK>",
  "notes": "Novedades de esta versión"
}
```

Para publicar una versión nueva:

1. Sube `versionCode`/`versionName` en `app/build.gradle.kts` y compila
   el APK firmado con la misma clave de siempre.
2. Copia el APK a `releases/org-notes.apk` en el repo.
3. Actualiza `version.json` con el nuevo `versionCode`, `versionName`,
   el `sha256` del APK (`sha256sum releases/org-notes.apk`) y las
   novedades en `notes`.
4. Commit y push a `main`. Las apps instaladas (v0.2.0+) detectarán la
   actualización al abrirse.

Nota: las v0.1.x buscaban actualizaciones en GitHub Releases y no
encontrarán la 0.2.0; quien las tenga debe instalar la 0.2.0 a mano una
vez, y desde ahí la autoactualización funciona como se describe arriba.

## GitHub Actions

El workflow `.github/workflows/build.yml` compila la app en cada push a
`main` con JDK 17 y Gradle 8.9 y sube el APK como artefacto. Si existen
los secrets de firma (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
`KEY_PASSWORD`) compila **release firmado**; si no, **debug**.

Guarda el keystore y sus contraseñas en un sitio seguro: **sin esa clave
no se pueden publicar actualizaciones** que Android acepte sobre la app ya
instalada. El keystore nunca debe subirse al repo.

## Licencia

MIT. Ver [`LICENSE`](LICENSE).
