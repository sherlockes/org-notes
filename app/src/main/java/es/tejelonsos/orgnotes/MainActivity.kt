package es.tejelonsos.orgnotes

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.method.PasswordTransformationMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher

/**
 * Org Notes: cliente Android nativo de un repositorio Org-Roam en GitHub,
 * sin servidor intermedio. Fase 1: conectar o crear repo, sincronizar a
 * caché local SQLite, listar/buscar/leer notas offline y capturar texto
 * compartido en borrador.org.
 */
class MainActivity : Activity() {

    private lateinit var store: CredentialStore
    private lateinit var db: NotesDb
    private lateinit var updateManager: UpdateManager

    private var config: RepoConfig? = null
    private var token: String? = null
    private var pendingShare: ShareData? = null
    private var promptShowing = false
    private var syncing = false
    private var updateChecked = false

    // Vistas de la pantalla principal (para refrescar tras sincronizar).
    private var notesList: ListView? = null
    private var statusText: TextView? = null
    private var searchField: EditText? = null
    private var displayedNotes: List<Note> = emptyList()

    private data class ShareData(val title: String?, val text: String?, val url: String?)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = CredentialStore(this)
        db = NotesDb(this)
        updateManager = UpdateManager(this)
        pendingShare = extractShare(intent)
        config = store.savedConfig()
        if (store.hasConfig) {
            showLockScreen(autoPrompt = true)
        } else {
            showSetupForm(null)
            checkUpdateOnce()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val share = extractShare(intent) ?: return
        pendingShare = share
        if (token != null) {
            handlePendingShare()
        } else if (store.hasConfig) {
            showLockScreen(autoPrompt = true)
        } else {
            showSetupForm("Configura tu repositorio para guardar lo compartido.")
        }
    }

    override fun onResume() {
        super.onResume()
        if (::updateManager.isInitialized) updateManager.onResume()
    }

    // ------------------------------------------------------------- pantallas

    /** Cabecera estilo PWA: 🧠 Org Notes, chip de usuario/repo y menú ☰. */
    private fun appHeader(showMenu: Boolean = true): LinearLayout {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(SURFACE)
            setPadding(dp(16), dp(10), dp(10), dp(10))
        }
        header.addView(TextView(this).apply {
            text = "🧠 Org Notes"
            setTextColor(Color.WHITE)
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        val chipLabel = config?.owner?.takeIf { it.isNotBlank() }
            ?.let { "👤 $it" } ?: "👤 GitHub"
        header.addView(TextView(this).apply {
            text = chipLabel
            setTextColor(ACCENT)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            background = pillDrawable(Color.argb(38, 56, 189, 248), Color.argb(77, 56, 189, 248))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener { if (token != null) syncNotes(auto = false) }
        })
        if (showMenu) {
            header.addView(iconButton("☰", "Menú") { showAppMenu() })
        }
        return header
    }

    private fun showAppMenu() {
        val options = arrayOf(
            "📝 Notas", "⟳ Sincronizar", "⚙️ Ajustes", "⬇ Buscar actualización"
        )
        styledDialog(
            AlertDialog.Builder(this)
                .setTitle("🧠 Org Notes")
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> if (token != null) showMain() else showLockScreen(autoPrompt = false)
                        1 -> if (token != null) { showMain(); syncNotes(auto = false) }
                            else toast("Desbloquea primero con tu huella.")
                        2 -> showSettings()
                        3 -> updateManager.checkForUpdate(manual = true)
                    }
                }
        )
    }

    /** Pantalla con cabecera PWA fija y contenido desplazable debajo. */
    private fun setScreen(content: LinearLayout, showMenu: Boolean = true) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        root.addView(appHeader(showMenu))
        root.addView(
            ScrollView(this).apply {
                setBackgroundColor(BG)
                addView(content)
            },
            LinearLayout.LayoutParams(MATCH, 0, 1f)
        )
        applySystemBarInsets(root)
        setContentView(root)
    }

    private fun styledDialog(builder: AlertDialog.Builder): AlertDialog {
        val dialog = builder.create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(
            GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(SURFACE)
                setStroke(dp(1), BORDER)
            }
        )
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(ACCENT)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(SECONDARY)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(SECONDARY)
        return dialog
    }

    private fun chip(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Color.parseColor("#d8b4fe"))
        textSize = 12f
        maxLines = 1
        background = pillDrawable(
            Color.argb(31, 168, 85, 247), Color.argb(77, 168, 85, 247)
        )
        setPadding(dp(8), dp(3), dp(8), dp(3))
        layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
            rightMargin = dp(6)
            bottomMargin = dp(4)
        }
    }

    private fun tagsRow(tags: List<String>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            tags.take(4).forEach { addView(chip(it)) }
            if (tags.size > 4) addView(chip("+${tags.size - 4}"))
        }

    private fun showLockScreen(autoPrompt: Boolean) {
        val layout = verticalLayout()
        layout.addView(titleText("Desbloquear"))
        layout.addView(bodyText(
            "Repositorio: ${config?.fullName ?: ""}" +
                (config?.folder?.takeIf { it.isNotBlank() }?.let { " · carpeta $it" } ?: "") +
                "\nDesbloquea con huella o PIN para usar tu token de GitHub."
        ))
        layout.addView(primaryButton("Desbloquear") { unlock() })
        layout.addView(secondaryButton("Cambiar configuración") { showSetupForm(null) })
        setScreen(layout)
        if (autoPrompt) layout.post { unlock() }
    }

    private fun unlock() {
        val cipher = try {
            store.prepareDecryptCipher()
        } catch (e: KeyPermanentlyInvalidatedException) {
            showSetupForm(
                "La clave segura se invalidó (¿huella nueva registrada?). " +
                    "Vuelve a introducir el token."
            )
            return
        } catch (e: Exception) {
            toast("No se pudo preparar el desbloqueo: ${e.message}")
            return
        }
        if (cipher == null) {
            showSetupForm(null)
            return
        }
        authenticate(
            cipher,
            "Desbloquear Org Notes",
            "Huella o PIN para descifrar tu token de GitHub",
            onSuccess = { authenticated ->
                val decrypted = runCatching { store.decryptToken(authenticated) }.getOrNull()
                if (decrypted.isNullOrBlank()) {
                    showSetupForm("No se pudo descifrar el token. Vuelve a configurarlo.")
                } else {
                    token = decrypted
                    config = store.savedConfig()
                    showMain()
                    if (pendingShare != null) handlePendingShare()
                    else syncNotes(auto = true)
                    checkUpdateOnce()
                }
            },
            onError = { toast(it) }
        )
    }

    private fun showSetupForm(message: String?) {
        var createMode = false
        val layout = verticalLayout()
        layout.addView(titleText("Configurar repositorio"))
        layout.addView(bodyText(
            "Cliente nativo de tu repositorio Org-Roam en GitHub, sin servidor " +
                "intermedio. El token se guarda cifrado y solo se descifra con " +
                "tu huella o PIN."
        ))
        if (!message.isNullOrBlank()) layout.addView(errorText(message))

        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val connectTab = tabButton("Conectar repo") {}
        val createTab = tabButton("Crear repo nuevo") {}
        modeRow.addView(connectTab, LinearLayout.LayoutParams(0, WRAP, 1f))
        modeRow.addView(createTab, LinearLayout.LayoutParams(0, WRAP, 1f))
        layout.addView(modeRow)

        // Modo conectar
        val connectBox = verticalLayout(padding = 0)
        val ownerField = field("Propietario (usuario u organización)", config?.owner)
        val repoField = field("Repositorio", config?.repo)
        val branchField = field("Rama", config?.branch ?: "main")
        val folderField = field("Carpeta dentro del repo (opcional)", config?.folder)
        connectBox.addView(ownerField)
        connectBox.addView(repoField)
        connectBox.addView(branchField)
        connectBox.addView(folderField)
        layout.addView(connectBox)

        // Modo crear
        val createBox = verticalLayout(padding = 0)
        val newRepoField = field("Nombre del repositorio nuevo", null)
        val newFolderField = field("Carpeta para las notas (opcional)", null)
        createBox.addView(newRepoField)
        createBox.addView(newFolderField)
        createBox.addView(bodyText(
            "Se creará un repositorio privado con index.org, borrador.org y " +
                ".gitignore. El token necesita permiso para crear repositorios " +
                "(administración); después puedes sustituirlo por uno limitado " +
                "a ese repo."
        ))
        createBox.visibility = View.GONE
        layout.addView(createBox)

        val tokenField = field("Token de GitHub", null, password = true)
        layout.addView(tokenField)
        layout.addView(bodyText(
            "El token es una llave limitada para que la app acceda a tu repo; " +
                "no es tu contraseña de GitHub. Recomendado: token fine-grained " +
                "solo para tu repo de notas, con permiso Contents: Read and write."
        ))
        layout.addView(secondaryButton("¿Cómo consigo el token?") {
            showTokenHelp(createMode)
        })

        val progress = ProgressBar(this).apply { visibility = View.GONE; indeterminateTintList = android.content.res.ColorStateList.valueOf(ACCENT) }
        layout.addView(progress)

        fun refreshTabs() {
            connectBox.visibility = if (createMode) View.GONE else View.VISIBLE
            createBox.visibility = if (createMode) View.VISIBLE else View.GONE
            connectTab.background = tabDrawable(selected = !createMode)
            createTab.background = tabDrawable(selected = createMode)
            connectTab.setTextColor(if (createMode) SECONDARY else ACCENT)
            createTab.setTextColor(if (createMode) ACCENT else SECONDARY)
        }
        connectTab.setOnClickListener { createMode = false; refreshTabs() }
        createTab.setOnClickListener { createMode = true; refreshTabs() }
        refreshTabs()

        layout.addView(primaryButton("Validar y guardar") {
            val tok = tokenField.text.toString().trim()
            if (tok.isBlank()) {
                toast("Introduce el token de GitHub.")
                return@primaryButton
            }
            progress.visibility = View.VISIBLE
            Thread {
                val result = runCatching {
                    val api = GitHubApi(tok)
                    if (createMode) {
                        val name = newRepoField.text.toString().trim()
                        require(name.isNotBlank()) { "Introduce el nombre del repositorio." }
                        val folder = cleanFolder(newFolderField.text.toString())
                        val owner = api.createRepo(name, "Notas Org-Roam (Org Notes)")
                        initRepo(api, owner, name, folder)
                        RepoConfig(owner, name, "main", folder)
                    } else {
                        val cfg = RepoConfig(
                            owner = ownerField.text.toString().trim(),
                            repo = repoField.text.toString().trim(),
                            branch = branchField.text.toString().trim().ifBlank { "main" },
                            folder = cleanFolder(folderField.text.toString())
                        )
                        require(cfg.owner.isNotBlank() && cfg.repo.isNotBlank()) {
                            "Introduce propietario y repositorio."
                        }
                        api.checkRepo(cfg.owner, cfg.repo)
                        cfg
                    }
                }
                runOnUiThread {
                    progress.visibility = View.GONE
                    result.fold(
                        onSuccess = { cfg -> saveConfigWithBiometrics(cfg, tok) },
                        onFailure = { e ->
                            toast(e.message ?: "No se pudo validar la configuración.")
                        }
                    )
                }
            }.start()
        })

        if (store.hasConfig) {
            layout.addView(secondaryButton("Volver sin cambiar") {
                if (token != null) showMain() else showLockScreen(autoPrompt = false)
            })
        }

        setScreen(layout)
    }

    private fun showTokenHelp(createMode: Boolean) {
        val steps = StringBuilder()
        steps.append(
            "El token es una llave limitada: no es tu contraseña de GitHub y " +
                "solo sirve para lo que autorices. Se genera así:\n\n" +
                "1. En github.com, pulsa tu foto de perfil → Settings.\n" +
                "2. Developer settings → Personal access tokens → " +
                "Fine-grained tokens → Generate new token.\n" +
                "3. Nombre: «Org Notes». Caducidad: 90 días o 1 año.\n"
        )
        if (createMode) {
            steps.append(
                "4. Repository access: All repositories (para poder crear " +
                    "el repo nuevo).\n" +
                    "5. Permissions → Repository permissions: Contents y " +
                    "Administration, ambos en Read and write.\n"
            )
        } else {
            steps.append(
                "4. Repository access: Only select repositories → elige " +
                    "solo tu repo de notas.\n" +
                    "5. Permissions → Repository permissions → Contents: " +
                    "Read and write. Nada más.\n"
            )
        }
        steps.append(
            "6. Generate token y cópialo: solo se muestra una vez.\n" +
                "7. Pégalo aquí en el campo «Token de GitHub».\n\n" +
                "No lo compartas con nadie. Si se filtra o caduca, puedes " +
                "revocarlo y generar otro en la misma página de GitHub."
        )
        if (createMode) {
            steps.append(
                "\n\nCuando el repo esté creado, genera un segundo token " +
                    "limitado solo a ese repo (Contents: Read and write) y " +
                    "sustitúyelo en Ajustes."
            )
        }
        styledDialog(AlertDialog.Builder(this)
            .setTitle("Cómo conseguir el token")
            .setMessage(steps.toString())
            .setPositiveButton("Abrir GitHub") { _, _ ->
                runCatching {
                    startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/settings/personal-access-tokens/new")
                        )
                    )
                }.onFailure { toast("No se pudo abrir el navegador.") }
            }
            .setNegativeButton("Cerrar", null))
    }

    private fun initRepo(api: GitHubApi, owner: String, repo: String, folder: String) {
        fun path(name: String) = if (folder.isBlank()) name else "$folder/$name"
        val index = """
            :PROPERTIES:
            :ID:       ${UUID.randomUUID()}
            :END:
            #+title: Index

            * Notas

            Punto de entrada de tu Org-Roam. Crea notas nuevas y enlázalas
            desde aquí con [[id:...][título]].
        """.trimIndent() + "\n"
        val borrador = """
            :PROPERTIES:
            :ID:       ${UUID.randomUUID()}
            :END:
            #+title: Borrador

        """.trimIndent() + "\n"
        api.putFile(owner, repo, path("index.org"), "main", index,
            "Org Notes: index.org inicial", null)
        api.putFile(owner, repo, path("borrador.org"), "main", borrador,
            "Org Notes: borrador.org inicial", null)
        api.putFile(owner, repo, ".gitignore", "main",
            "org-roam.db\n*~\n.#*\n", "Org Notes: .gitignore", null)
    }

    private fun saveConfigWithBiometrics(cfg: RepoConfig, tok: String) {
        val cipher = try {
            store.prepareEncryptCipher()
        } catch (e: Exception) {
            toast("No se pudo crear la clave segura: ${e.message}")
            return
        }
        authenticate(
            cipher,
            "Guardar token",
            "Huella o PIN para cifrar el token de GitHub",
            onSuccess = { authenticated ->
                runCatching { store.saveEncrypted(cfg, authenticated, tok) }
                    .onSuccess {
                        config = cfg
                        token = tok
                        toast("Repositorio ${cfg.fullName} configurado.")
                        showMain()
                        if (pendingShare != null) handlePendingShare()
                        else syncNotes(auto = false)
                        checkUpdateOnce()
                    }
                    .onFailure { toast("No se pudo guardar: ${it.message}") }
            },
            onError = { toast(it) }
        )
    }

    private fun showMain() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        root.addView(appHeader())
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(16), dp(12), dp(16), dp(8))
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        }
        root.addView(content)

        statusText = bodyText(statusLine())
        content.addView(statusText)

        searchField = field("🔍 Buscar por título, etiqueta o contenido…", null).apply {
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = refreshList()
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        content.addView(searchField)

        notesList = ListView(this).apply {
            divider = null
            setOnItemClickListener { _, _, position, _ ->
                displayedNotes.getOrNull(position)?.let { showNote(it.path) }
            }
        }
        content.addView(notesList, LinearLayout.LayoutParams(MATCH, 0, 1f))

        applySystemBarInsets(root)
        setContentView(root)
        refreshList()
    }

    private fun statusLine(): String {
        val cfg = config ?: return ""
        val count = db.allNotes().size
        return "${cfg.fullName} · rama ${cfg.branch}" +
            (if (cfg.folder.isNotBlank()) " · ${cfg.folder}/" else "") +
            " · $count notas en caché"
    }

    private fun refreshList() {
        val list = notesList ?: return
        val query = searchField?.text?.toString().orEmpty()
        displayedNotes = db.search(query)
        list.adapter = NotesAdapter(displayedNotes)
        statusText?.text = statusLine() +
            if (query.isNotBlank()) " · ${displayedNotes.size} resultados" else ""
    }

    private inner class NotesAdapter(private val notes: List<Note>) : BaseAdapter() {
        override fun getCount(): Int = notes.size
        override fun getItem(position: Int): Note = notes[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val note = notes[position]
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(12), dp(12))
                background = roundedSurface()
                layoutParams = ViewGroup.MarginLayoutParams(MATCH, WRAP).apply {
                    bottomMargin = dp(8)
                }
            }
            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
            }
            texts.addView(TextView(this@MainActivity).apply {
                text = note.title
                setTextColor(TEXT)
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(4))
            })
            if (note.tags.isNotEmpty()) texts.addView(tagsRow(note.tags))
            texts.addView(TextView(this@MainActivity).apply {
                text = note.path
                setTextColor(MUTED)
                textSize = 13f
            })
            card.addView(texts)
            card.addView(TextView(this@MainActivity).apply {
                text = "→"
                setTextColor(ACCENT)
                textSize = 20f
                setPadding(dp(8), 0, dp(2), 0)
            })
            return card
        }
    }

    // ---------------------------------------------------------- sincronizar

    private fun syncNotes(auto: Boolean) {
        val cfg = config ?: return
        val tok = token ?: return
        if (syncing) return
        syncing = true
        setStatus("Sincronizando con ${cfg.fullName}…")
        Thread {
            val result = runCatching {
                val api = GitHubApi(tok)
                val prefix = if (cfg.folder.isBlank()) "" else cfg.folder + "/"
                val remote = api.tree(cfg.owner, cfg.repo, cfg.branch)
                    .filter { it.path.startsWith(prefix) && it.path.endsWith(".org", true) }
                val cached = db.shaByPath()
                val remotePaths = remote.map { it.path }.toSet()
                val toDownload = remote.filter { cached[it.path] != it.sha }
                toDownload.forEachIndexed { index, entry ->
                    runOnUiThread {
                        setStatus("Descargando ${index + 1}/${toDownload.size}: ${entry.path}")
                    }
                    val content = String(
                        api.rawFile(cfg.owner, cfg.repo, entry.path, cfg.branch),
                        Charsets.UTF_8
                    )
                    val meta = OrgParser.parse(entry.path, content)
                    db.upsert(
                        Note(
                            path = entry.path,
                            sha = entry.sha,
                            title = meta.title,
                            noteId = meta.noteId,
                            tags = meta.tags,
                            content = content,
                            outgoingIds = meta.outgoingIds,
                            outgoingFiles = meta.outgoingFiles
                        )
                    )
                }
                val gone = cached.keys - remotePaths
                db.deletePaths(gone)
                Triple(remote.size, toDownload.size, gone.size)
            }
            runOnUiThread {
                syncing = false
                result.fold(
                    onSuccess = { (total, downloaded, deleted) ->
                        setStatus(statusLine())
                        refreshList()
                        if (!auto || downloaded > 0 || deleted > 0) {
                            toast(
                                "Sincronizado: $total notas" +
                                    if (downloaded > 0) " ($downloaded actualizadas)" else ""
                            )
                        }
                    },
                    onFailure = { e ->
                        setStatus(statusLine() + " · sin sincronizar")
                        toast(e.message ?: "Error al sincronizar.")
                    }
                )
            }
        }.start()
    }

    private fun setStatus(text: String) {
        statusText?.text = text
    }

    // --------------------------------------------------------------- ajustes

    private fun showSettings() {
        val cfg = config
        val layout = verticalLayout()
        layout.addView(titleText("Ajustes"))
        layout.addView(bodyText(
            "Repositorio: ${cfg?.fullName ?: "—"}\n" +
                "Rama: ${cfg?.branch ?: "—"}\n" +
                "Carpeta: ${cfg?.folder?.ifBlank { "(raíz)" } ?: "—"}\n" +
                "Notas en caché: ${db.allNotes().size}\n" +
                "Versión de la app: ${updateManager.currentVersionName}"
        ))
        layout.addView(primaryButton("⟳ Sincronizar ahora") {
            showMain()
            syncNotes(auto = false)
        })
        layout.addView(secondaryButton("Cambiar repositorio o token") { showSetupForm(null) })
        layout.addView(secondaryButton("Buscar actualización") {
            updateManager.checkForUpdate(manual = true)
        })
        layout.addView(secondaryButton("Borrar credenciales y caché") {
            styledDialog(AlertDialog.Builder(this)
                .setTitle("Borrar credenciales y caché")
                .setMessage(
                    "Se eliminarán el token guardado y las notas en caché de " +
                        "este dispositivo. Tus notas en GitHub no se tocan."
                )
                .setPositiveButton("Borrar") { _, _ ->
                    store.clear()
                    db.clearAll()
                    config = null
                    token = null
                    showSetupForm(null)
                }
                .setNegativeButton("Cancelar", null))
        })
        layout.addView(secondaryButton("← Volver a las notas") { showMain() })
        setScreen(layout)
    }

    // ------------------------------------------------------ captura compartida

    private fun extractShare(intent: Intent?): ShareData? {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return null
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        val title = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        if (text.isNullOrBlank() && title.isNullOrBlank()) return null
        val match = text?.let { URL_REGEX.find(it) }
        val url = match?.value
        val cleanText = if (match != null && text != null) {
            text.removeRange(match.range)
                .replace(Regex("[ \\t]{2,}"), " ")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
                .ifBlank { null }
        } else {
            text?.trim()?.ifBlank { null }
        }
        return ShareData(title = title?.trim()?.ifBlank { null }, text = cleanText, url = url)
    }

    private fun shareEntry(share: ShareData): String {
        val lines = mutableListOf<String>()
        if (share.url != null) {
            val label = share.title?.replace("[", "(")?.replace("]", ")")?.trim()
            if (!label.isNullOrBlank() && label != share.url) {
                lines.add("[[${share.url}][$label]]")
            } else {
                lines.add("[[${share.url}]]")
            }
            if (!share.text.isNullOrBlank() && share.text != share.title) {
                lines.add(share.text)
            }
        } else if (!share.title.isNullOrBlank() && !share.text.isNullOrBlank()) {
            lines.add("*${share.title}*")
            lines.add(share.text)
        } else {
            lines.add(share.text ?: share.title ?: "")
        }
        return lines.joinToString("\n").trim()
    }

    private fun handlePendingShare() {
        val share = pendingShare ?: return
        val cfg = config ?: return
        val tok = token ?: return
        val entry = shareEntry(share)
        showShareScreen(entry, working = true, error = null)
        Thread {
            val result = runCatching { appendToBorrador(cfg, tok, entry) }
            runOnUiThread {
                result.fold(
                    onSuccess = {
                        pendingShare = null
                        toast("Guardado en borrador.org")
                        showMain()
                        syncNotes(auto = true)
                    },
                    onFailure = { e ->
                        showShareScreen(
                            entry,
                            working = false,
                            error = e.message ?: "No se pudo guardar en GitHub."
                        )
                    }
                )
            }
        }.start()
    }

    private fun appendToBorrador(cfg: RepoConfig, tok: String, entry: String) {
        val api = GitHubApi(tok)
        val path = cfg.pathInRepo("borrador.org")
        // Dos intentos: si borrador cambió entre leer y escribir (409/422),
        // se relee y se reintenta una vez.
        var lastError: Exception? = null
        repeat(2) {
            try {
                val existing = api.getFile(cfg.owner, cfg.repo, path, cfg.branch)
                val newContent = if (existing == null) {
                    ":PROPERTIES:\n:ID:       ${UUID.randomUUID()}\n:END:\n" +
                        "#+title: Borrador\n\n$entry\n"
                } else {
                    existing.content.trimEnd() + "\n\n" + entry + "\n"
                }
                api.putFile(
                    cfg.owner, cfg.repo, path, cfg.branch, newContent,
                    "Org Notes: captura en borrador", existing?.sha
                )
                return
            } catch (e: GitHubException) {
                lastError = e
                if (e.code != 409 && e.code != 422) throw e
            }
        }
        throw lastError ?: GitHubException(0, "No se pudo guardar en borrador.org.")
    }

    private fun showShareScreen(entry: String, working: Boolean, error: String?) {
        val layout = verticalLayout()
        layout.addView(titleText("Guardar en borrador"))
        if (working) {
            layout.addView(ProgressBar(this).apply { indeterminateTintList = android.content.res.ColorStateList.valueOf(ACCENT) })
            layout.addView(bodyText("Guardando en GitHub…"))
        }
        if (error != null) layout.addView(errorText(error))
        layout.addView(bodyText("Entrada que se añadirá a borrador.org:"))
        layout.addView(TextView(this).apply {
            text = entry
            setTextColor(TEXT)
            textSize = 16f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            background = roundedSurface()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        })
        if (!working) {
            layout.addView(primaryButton("Reintentar") { handlePendingShare() })
            layout.addView(secondaryButton("Descartar") {
                pendingShare = null
                showMain()
            })
        }
        setScreen(layout)
    }

    // ---------------------------------------------------------------- lector

    private val noteHistory = mutableListOf<String>()

    private fun showNote(path: String, pushHistory: Boolean = true) {
        val note = db.noteByPath(path)
        if (note == null) {
            toast("Nota no encontrada en la caché: $path")
            return
        }
        if (pushHistory && noteHistory.lastOrNull() != path) noteHistory.add(path)
        val layout = verticalLayout()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(iconButton("←", "Volver") { goBack() })
        header.addView(TextView(this).apply {
            text = note.title
            setTextColor(TEXT)
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        layout.addView(header)
        if (note.tags.isNotEmpty()) layout.addView(tagsRow(note.tags))
        layout.addView(bodyText(note.path))
        layout.addView(TextView(this).apply {
            text = renderOrg(note)
            setTextColor(Color.parseColor("#e2e8f0"))
            textSize = 16f
            setLineSpacing(0f, 1.35f)
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            background = roundedSurface()
            setPadding(dp(16), dp(14), dp(16), dp(14))
        })
        val backlinks = db.backlinks(note)
        if (backlinks.isNotEmpty()) {
            layout.addView(TextView(this).apply {
                text = "Backlinks"
                setTextColor(ROAM_LIGHT)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(20), 0, dp(6))
            })
            for (backlink in backlinks) {
                layout.addView(secondaryButton("↩ ${backlink.title}") {
                    showNote(backlink.path)
                })
            }
        }
        setScreen(layout)
    }

    private fun goBack() {
        if (noteHistory.size > 1) {
            noteHistory.removeAt(noteHistory.lastIndex)
            showNote(noteHistory.last(), pushHistory = false)
        } else {
            noteHistory.clear()
            showMain()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (noteHistory.isNotEmpty()) goBack() else super.onBackPressed()
    }

    /** Renderiza Org básico a texto con spans (enlaces clicables incluidos). */
    private fun renderOrg(note: Note): CharSequence {
        val out = SpannableStringBuilder()
        val lines = note.content.lines()
        var i = 0
        var inProperties = false
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                trimmed.equals(":PROPERTIES:", true) -> inProperties = true
                trimmed.equals(":END:", true) && inProperties -> inProperties = false
                inProperties -> Unit
                trimmed.startsWith("#+BEGIN_SRC", true) ||
                    trimmed.startsWith("#+BEGIN_EXAMPLE", true) ||
                    trimmed.startsWith("#+BEGIN_QUOTE", true) -> {
                    val kind = trimmed.substringAfter("#+BEGIN_").substringBefore(' ')
                    val block = mutableListOf<String>()
                    i++
                    while (i < lines.size &&
                        !lines[i].trim().startsWith("#+END_$kind", true)
                    ) {
                        block.add(lines[i])
                        i++
                    }
                    appendBlock(out, block.joinToString("\n"))
                }
                trimmed.startsWith("#+") -> Unit // keywords: title, filetags, date…
                trimmed.startsWith("|") -> appendBlock(out, trimmed)
                else -> {
                    val heading = HEADING_REGEX.find(line)
                    val listItem = LIST_REGEX.find(line)
                    when {
                        heading != null -> {
                            val level = heading.groupValues[1].length
                            val start = out.length
                            appendInline(out, heading.groupValues[2].trim(), note)
                            out.append("\n")
                            out.setSpan(
                                RelativeSizeSpan(
                                    when (level) {
                                        1 -> 1.5f
                                        2 -> 1.3f
                                        3 -> 1.15f
                                        else -> 1.05f
                                    }
                                ),
                                start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            out.setSpan(
                                StyleSpan(Typeface.BOLD), start, out.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            out.setSpan(
                                ForegroundColorSpan(
                                    when (level) {
                                        1 -> ACCENT
                                        2 -> Color.parseColor("#93c5fd")
                                        3 -> SECONDARY
                                        else -> MUTED
                                    }
                                ), start, out.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                        }
                        listItem != null -> {
                            val indent = listItem.groupValues[1].length / 2
                            val checkbox = listItem.groupValues[3]
                            val marker = when {
                                checkbox.equals("[X]", true) -> "☑ "
                                checkbox == "[ ]" -> "☐ "
                                else -> "• "
                            }
                            out.append("  ".repeat(indent)).append(marker)
                            appendInline(out, listItem.groupValues[4], note)
                            out.append("\n")
                        }
                        trimmed.isEmpty() -> out.append("\n")
                        else -> {
                            appendInline(out, line, note)
                            out.append("\n")
                        }
                    }
                }
            }
            i++
        }
        return out.trimEnd()
    }

    private fun appendBlock(out: SpannableStringBuilder, text: String) {
        val start = out.length
        out.append(text).append("\n")
        out.setSpan(
            TypefaceSpan("monospace"), start, out.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        out.setSpan(
            BackgroundColorSpan(CODE_BG), start, out.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        out.setSpan(
            RelativeSizeSpan(0.9f), start, out.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }

    /** Inline: enlaces [[...]], *negrita*, /cursiva/, ~código~, =código=, _subrayado_. */
    private fun appendInline(out: SpannableStringBuilder, text: String, note: Note) {
        var index = 0
        for (match in INLINE_REGEX.findAll(text)) {
            if (match.range.first > index) {
                out.append(text.substring(index, match.range.first))
            }
            val token = match.value
            val start = out.length
            when {
                token.startsWith("[[") -> {
                    val inner = token.removePrefix("[[").removeSuffix("]]")
                    val target = inner.substringBefore("][")
                    val label = inner.substringAfter("][", target)
                    out.append(label)
                    val span = object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            openLink(target, note)
                        }
                    }
                    out.setSpan(span, start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val isRoam = target.startsWith("id:") || target.startsWith("file:")
                    out.setSpan(
                        ForegroundColorSpan(
                            if (isRoam) Color.parseColor("#d8b4fe") else ACCENT
                        ), start, out.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    if (isRoam) {
                        out.setSpan(
                            BackgroundColorSpan(Color.argb(31, 168, 85, 247)),
                            start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    } else {
                        out.setSpan(
                            UnderlineSpan(), start, out.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
                token.startsWith("*") -> {
                    out.append(token.trim('*'))
                    out.setSpan(
                        StyleSpan(Typeface.BOLD), start, out.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                token.startsWith("/") -> {
                    out.append(token.trim('/'))
                    out.setSpan(
                        StyleSpan(Typeface.ITALIC), start, out.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                token.startsWith("~") || token.startsWith("=") -> {
                    out.append(token.trim('~', '='))
                    out.setSpan(
                        ForegroundColorSpan(Color.parseColor("#f472b6")),
                        start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    out.setSpan(
                        TypefaceSpan("monospace"), start, out.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    out.setSpan(
                        BackgroundColorSpan(CODE_BG), start, out.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                token.startsWith("_") -> {
                    out.append(token.trim('_'))
                    out.setSpan(
                        UnderlineSpan(), start, out.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                else -> out.append(token)
            }
            index = match.range.last + 1
        }
        if (index < text.length) out.append(text.substring(index))
    }

    private fun openLink(target: String, fromNote: Note) {
        when {
            target.startsWith("id:") -> {
                val id = target.removePrefix("id:").trim()
                val dest = db.noteById(id)
                if (dest != null) showNote(dest.path)
                else toast("Nota enlazada no está en la caché (id: $id). Sincroniza.")
            }
            target.startsWith("file:") -> {
                val resolved = OrgParser.resolveFileLink(
                    fromNote.path, target.removePrefix("file:")
                )
                if (db.noteByPath(resolved) != null) showNote(resolved)
                else toast("Fichero enlazado no está en la caché: $resolved")
            }
            target.startsWith("https://") || target.startsWith("http://") -> {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                }.onFailure { toast("No se pudo abrir el enlace.") }
            }
            else -> toast("Enlace no soportado: $target")
        }
    }

    // -------------------------------------------------------------- biometría

    private fun authenticate(
        cipher: Cipher,
        title: String,
        subtitle: String,
        onSuccess: (Cipher) -> Unit,
        onError: (String) -> Unit
    ) {
        if (promptShowing) return
        promptShowing = true
        val executor = Executors.newSingleThreadExecutor()
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        prompt.authenticate(
            BiometricPrompt.CryptoObject(cipher),
            CancellationSignal(),
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    promptShowing = false
                    val authenticated = result.cryptoObject?.cipher
                    runOnUiThread {
                        if (authenticated != null) onSuccess(authenticated)
                        else onError("Autenticación sin clave asociada. Inténtalo de nuevo.")
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    promptShowing = false
                    if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                    ) {
                        runOnUiThread { onError(errString.toString()) }
                    }
                }
            }
        )
    }

    private fun checkUpdateOnce() {
        if (updateChecked) return
        updateChecked = true
        updateManager.checkForUpdate(manual = false)
    }

    // ------------------------------------------------------------ utilidades

    private fun cleanFolder(raw: String): String =
        raw.trim().trim('/')

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun verticalLayout(padding: Int = 20): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
        }

    private fun applySystemBarInsets(view: View) {
        val baseLeft = view.paddingLeft
        val baseTop = view.paddingTop
        val baseRight = view.paddingRight
        val baseBottom = view.paddingBottom
        view.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(
                WindowInsets.Type.statusBars() or
                    WindowInsets.Type.navigationBars() or
                    WindowInsets.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(
                baseLeft + bars.left,
                baseTop + bars.top,
                baseRight + bars.right,
                baseBottom + maxOf(bars.bottom, ime.bottom)
            )
            insets
        }
        view.requestApplyInsets()
    }

    private fun titleText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(TEXT)
        textSize = 26f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(8), 0, dp(12))
    }

    private fun bodyText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(SECONDARY)
        textSize = 15f
        setPadding(0, dp(4), 0, dp(10))
    }

    private fun errorText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ERROR)
        textSize = 15f
        setPadding(0, dp(4), 0, dp(10))
    }

    private fun field(hint: String, value: String?, password: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(value ?: "")
            setTextColor(TEXT)
            setHintTextColor(MUTED)
            textSize = 16f
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_TEXT_VARIATION_NORMAL
            if (password) transformationMethod = PasswordTransformationMethod.getInstance()
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(SURFACE)
                setStroke(dp(1), BORDER)
            }
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(10)
            }
        }

    private fun primaryButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setTextColor(ACCENT)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            background = pillDrawable(
                Color.argb(38, 56, 189, 248), Color.argb(89, 56, 189, 248)
            )
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
            setOnClickListener { onClick() }
        }

    private fun secondaryButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setTextColor(SECONDARY)
            textSize = 15f
            background = pillDrawable(SURFACE, BORDER)
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            }
            setOnClickListener { onClick() }
        }

    private fun tabButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setTextColor(TEXT)
            textSize = 15f
            setOnClickListener { onClick() }
        }

    private fun iconButton(text: String, description: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            contentDescription = description
            setTextColor(TEXT)
            textSize = 20f
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), BORDER)
            }
            minWidth = dp(48)
            minHeight = dp(48)
            setOnClickListener { onClick() }
        }

    private fun roundedSurface(): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(SURFACE)
        setStroke(dp(1), BORDER)
    }

    private fun pillDrawable(fill: Int, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(fill)
            setStroke(dp(1), stroke)
        }

    private fun tabDrawable(selected: Boolean): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(
                if (selected) Color.argb(38, 56, 189, 248) else SURFACE
            )
            setStroke(
                dp(1),
                if (selected) Color.argb(89, 56, 189, 248) else BORDER
            )
        }

    companion object {
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        // Paleta de la PWA de notas (style.css / org.css).
        private val BG = Color.parseColor("#0b1120")
        private val SURFACE = Color.parseColor("#1e293b")
        private val BORDER = Color.parseColor("#334155")
        private val CODE_BG = Color.parseColor("#0b1120")
        private val ACCENT = Color.parseColor("#38bdf8")
        private val ROAM = Color.parseColor("#a855f7")
        private val ROAM_LIGHT = Color.parseColor("#c084fc")
        private val TEXT = Color.parseColor("#f8fafc")
        private val SECONDARY = Color.parseColor("#cbd5e1")
        private val MUTED = Color.parseColor("#94a3b8")
        private val ERROR = Color.parseColor("#f87171")
        private val URL_REGEX = Regex("""https?://[^\s]+""")
        private val HEADING_REGEX = Regex("""^(\*+)\s+(.*)$""")
        private val LIST_REGEX =
            Regex("""^(\s*)(?:[-+*]|\d+[.)])\s+(\[[ xX]\])?\s*(.*)$""")
        private val INLINE_REGEX = Regex(
            """\[\[[^\]]+\](?:\[[^\]]*\])?\]|\*[^*\n]+\*|/[^/\n]+/|~[^~\n]+~|=[^=\n]+=|_[^_\n]+_"""
        )
    }
}
