# 🌿 Org Notes

Aplicación Android **nativa** para trabajar con un repositorio
[Org-Roam](https://www.orgroam.com/) alojado en GitHub, **sin servidor
intermedio**: la app habla directamente con la API de GitHub, cachea las
notas en el dispositivo y funciona offline.

Nace como evolución de la app envoltorio de
[sherlockes/notas](https://github.com/sherlockes/notas) (PWA + WebView):
aquí no hay WebView ni contraseña de proxy que teclear; desbloqueas con
huella y estás dentro de tus notas.

## Estado

**Fase 1 (v0.1.0): lectura, sincronización y captura.**

- Conectar a un repositorio Org-Roam existente de GitHub o **crear uno
  nuevo** desde la app (privado, inicializado con `index.org`,
  `borrador.org` y `.gitignore`).
- Sincronización incremental: solo se descargan los `.org` cuyo SHA ha
  cambiado; los borrados en remoto desaparecen de la caché local.
- Caché local SQLite: lista de notas, búsqueda por título/etiquetas/
  contenido y lectura **offline**.
- Lector nativo de Org: encabezados, negrita/cursiva/código, listas y
  checkboxes, bloques `#+BEGIN_SRC`/`QUOTE`, tablas, enlaces
  `[[id:…]]`/`[[file:…]]` clicables entre notas, enlaces web al navegador
  y sección de **backlinks**.
- Captura al compartir: desde cualquier app, «Compartir → Org Notes»
  añade el enlace o texto a `borrador.org` como
  `[[url][título]]`, sin duplicar la URL.
- Autoactualización desde las Releases de este repositorio (verificación
  SHA-256 con el `digest` del asset cuando existe).

### Plan por fases

1. **Fase 1 (actual):** conexión/creación de repo, sincronización, lista,
   búsqueda, lectura y captura al compartir.
2. **Fase 2:** crear, editar y borrar notas desde la app, con gestión de
   conflictos (SHA) y cola offline.
3. **Fase 3:** grafo de enlaces, notas diarias (dailies) y adjuntos e
   imágenes del repositorio.

## Uso

1. Instala el APK (desde las Releases de este repo).
2. En la primera ejecución elige:
   - **Conectar repo:** propietario, repositorio, rama (por defecto
     `main`), carpeta opcional dentro del repo y tu token de GitHub.
   - **Crear repo nuevo:** nombre y token con permiso para crear
     repositorios; la app lo crea privado y lo inicializa como Org-Roam.
3. Confirma con huella o PIN: el token queda cifrado en el dispositivo.
4. La app sincroniza y ya puedes leer y buscar tus notas, también sin
   conexión. Comparte enlaces a Org Notes para capturarlos en
   `borrador.org`.

### Token de GitHub recomendado

Un token *fine-grained* limitado **solo a tu repositorio de notas**, con
permiso **Contents: Read and write** y fecha de caducidad. Para crear el
repo desde la app hace falta además permiso de administración; después
puedes sustituirlo por el token limitado en Ajustes.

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

## GitHub Actions y releases

El workflow `.github/workflows/build.yml` compila la app en cada push a
`main` con JDK 17 y Gradle 8.9 y sube el APK como artefacto. Si existen
los secrets de firma (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
`KEY_PASSWORD`) compila **release firmado**; si no, **debug**.

Para publicar una versión que la app detecte como actualización: crea una
Release con etiqueta `vX.Y.Z` y adjunta el APK firmado. La app consulta la
última release de `sherlockes/org-notes`, compara la versión, descarga el
APK, verifica su SHA-256 si GitHub publica el `digest` del asset y lo
instala conservando datos y credenciales (Android pide una confirmación).

Guarda el keystore y sus contraseñas en un sitio seguro: **sin esa clave
no se pueden publicar actualizaciones** que Android acepte sobre la app ya
instalada. El keystore nunca debe subirse al repo.

## Licencia

MIT. Ver [`LICENSE`](LICENSE).
