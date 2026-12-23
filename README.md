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

**Fase 2 (v0.3.2): lectura, edición y captura**, con la misma apariencia
que la PWA de notas, formato en dos columnas, nota de inicio configurable
y autoactualización desde este repositorio. La v0.3.2 corrige la pantalla
sin notas de la v0.3.0/0.3.1 (la navbar se medía a pantalla completa y
quedaba centrada, ocultando buscador y lista) con una estructura de
pantalla de cabecera de altura fija anclada arriba, y muestra la versión
en la línea de estado. También hay estado vacío con botón de sincronizar
cuando no hay notas que mostrar.

- Conectar a un repositorio Org-Roam existente de GitHub o **crear uno
  nuevo** desde la app (privado, inicializado con `index.org`,
  `borrador.org` y `.gitignore`).
- Sincronización incremental: solo se descargan los `.org` cuyo SHA ha
  cambiado; los borrados en remoto desaparecen de la caché local.
- Caché local SQLite: lista de notas, búsqueda por título/etiquetas/
  contenido y lectura **offline**.
- **Dos columnas** como en la PWA: buscador y lista a la izquierda y la
  nota abierta a la derecha, navegando entre notas por sus enlaces y
  backlinks sin cambiar de pantalla; el botón atrás recorre el historial
  de notas visitadas. En automático se activa desde ~600dp de ancho (el
  móvil en horizontal); en Ajustes → «Dos columnas» se puede forzar
  siempre (también en vertical) o nunca.
- Lector nativo de Org: encabezados, negrita/cursiva/código, listas y
  checkboxes, bloques `#+BEGIN_SRC`/`QUOTE`, tablas, enlaces
  `[[id:…]]`/`[[file:…]]` clicables entre notas, enlaces web al navegador
  y sección de **backlinks**.
- Captura al compartir: desde cualquier app, «Compartir → Org Notes»
  añade el enlace o texto a `borrador.org` como
  `[[url][título]]`, sin duplicar la URL.
- Autoactualización desde este repositorio público: la app comprueba
  `version.json` al abrir, descarga el APK de `releases/org-notes.apk`,
  verifica su SHA-256 y lo instala conservando datos y credenciales.
- Si algo falla, Ajustes → «Último error» muestra el último cierre o
  error recuperado con botón para copiarlo y poder diagnosticarlo.
- **Apariencia como la PWA de notas**: navbar 🧠 Notas con enlaces
  📝 Notas / 🕸️ Grafo (próximamente) / ⚙️ Configuración y chip de
  usuario que sincroniza, tarjetas de nota con ruta y etiquetas y pie
  Ver/Editar, barra de etiquetas con conteos, barra de nota con ✏️ y
  cajón de detalles ℹ️ (fecha, ID, etiquetas, eliminar), panel de
  backlinks, y editor con la misma barra de herramientas (encabezados,
  B/I/código, TOC, bloque de código, tarea, enlace web y enlace a nota).
- **Nota de inicio**: en Ajustes → «Nota Inicial» se elige con buscador
  cualquier nota sincronizada (o «Ninguna»); se guarda por repositorio y
  se abre al desbloquear. También desde el cajón ℹ️ de una nota con
  «🏠 Usar como nota de inicio». Si existe una nota `index`/`inicio`/
  `home`, la app la sugiere sin imponerla. Si la nota de inicio
  desaparece del repo, avisa una vez y vuelve a la lista.
- **Edición completa contra GitHub** (ver abajo): editar, crear y borrar
  notas con gestión de conflictos y borradores locales.

### Plan por fases

1. **Fase 1:** conexión/creación de repo, sincronización, lista,
   búsqueda, lectura y captura al compartir.
2. **Fase 2 (actual):** crear, editar y borrar notas desde la app, con
   gestión de conflictos (SHA) y borradores locales persistentes.
3. **Fase 3:** grafo de enlaces, notas diarias (dailies) y adjuntos e
   imágenes del repositorio.

### Edición de notas

- **Editar:** botón ✏️ en la barra de la nota (o «Editar» en su tarjeta).
  Editor Org monoespaciado con la barra de herramientas de la PWA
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
4. La app sincroniza y ya puedes leer, buscar y **editar** tus notas.
   Elige tu nota de inicio en Ajustes si quieres que una nota concreta
   se abra al desbloquear. Comparte enlaces a Org Notes para
   capturarlos en `borrador.org`.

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

La app se actualiza sola, sin servidor: al abrir (y manualmente en
Ajustes → «Buscar actualización») comprueba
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
