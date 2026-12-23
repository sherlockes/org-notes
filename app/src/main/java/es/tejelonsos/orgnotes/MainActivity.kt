package es.tejelonsos.orgnotes

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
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
    private var notesAdapter: NotesAdapter? = null
    private var statusText: TextView? = null
    private var searchField: EditText? = null
    private var readerContainer: LinearLayout? = null
    private var displayedNotes: List<NoteSummary> = emptyList()
    private var searchQuery: String = ""
    private var currentPath: String? = null
    private var screen: String = "setup"
    private var biometricSignal: CancellationSignal? = null
    private var biometricExecutor: java.util.concurrent.ExecutorService? = null

    private data class ShareData(val title: String?, val text: String?, val url: String?)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        store = CredentialStore(this)
        db = NotesDb(this)
        updateManager = UpdateManager(this)
        pendingShare = extractShare(intent)
        currentPath = savedInstanceState?.getString(KEY_CURRENT_PATH)
        searchQuery = savedInstanceState?.getString(KEY_SEARCH_QUERY) ?: ""
        savedInstanceState?.getStringArrayList(KEY_HISTORY)?.let {
            noteHistory.clear(); noteHistory.addAll(it)
        }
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_CURRENT_PATH, currentPath)
        outState.putString(KEY_SEARCH_QUERY, searchField?.text?.toString() ?: searchQuery)
        outState.putStringArrayList(KEY_HISTORY, ArrayList(noteHistory))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // La Activity no se recrea al girar (configChanges): se reconstruye
        // la pantalla principal para pasar de una a dos columnas o al revés,
        // conservando búsqueda, nota abierta e historial.
        if (screen == "main" && token != null) {
            searchQuery = searchField?.text?.toString() ?: searchQuery
            showMain()
        }
    }

    override fun onDestroy() {
        runCatching { biometricSignal?.cancel() }
        runCatching { biometricExecutor?.shutdownNow() }
        promptShowing = false
        super.onDestroy()
    }

    private fun alive(): Boolean = !isFinishing && !isDestroyed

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
                        0 -> if (token != null) {
                                currentPath = null
                                noteHistory.clear()
                                showMain()
                            } else showLockScreen(autoPrompt = false)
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
        if (!alive()) return dialog
        runCatching { dialog.show() }.onFailure { return dialog }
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
        screen = "lock"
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
        screen = "setup"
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
                    if (!alive()) return@runOnUiThread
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

    // ------------------------------------------------- pantalla principal

    private fun twoColumnMode(): String =
        getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
            .getString(KEY_TWO_COLUMNS, MODE_AUTO) ?: MODE_AUTO

    private fun setTwoColumnMode(mode: String) {
        getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
            .edit().putString(KEY_TWO_COLUMNS, mode).apply()
    }

    /** Dos columnas según el ajuste: automático desde ~600dp de ancho. */
    private fun isTwoColumn(): Boolean = when (twoColumnMode()) {
        MODE_ALWAYS -> true
        MODE_NEVER -> false
        else -> resources.configuration.screenWidthDp >= TWO_COLUMN_MIN_WIDTH_DP
    }

    /**
     * Pantalla principal estilo PWA: en dos columnas, lista/buscador a la
     * izquierda (~40%) y lector a la derecha; en una columna, lista a
     * pantalla completa y lector al tocar una nota.
     */
    private fun showMain() {
        screen = "main"
        val twoColumn = isTwoColumn()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        root.addView(appHeader())
        statusText = bodyText(statusLine()).apply {
            setPadding(dp(16), dp(8), dp(16), dp(2))
        }
        root.addView(statusText)

        if (twoColumn) {
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(BG)
                layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            }
            body.addView(
                buildListPane(compact = true),
                LinearLayout.LayoutParams(0, MATCH, 40f)
            )
            body.addView(View(this).apply {
                setBackgroundColor(BORDER)
                layoutParams = LinearLayout.LayoutParams(dp(1), MATCH)
            })
            val readerScroll = ScrollView(this).apply { setBackgroundColor(BG) }
            readerContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(BG)
                setPadding(dp(16), dp(12), dp(16), dp(20))
            }
            readerScroll.addView(readerContainer)
            body.addView(readerScroll, LinearLayout.LayoutParams(0, MATCH, 60f))
            root.addView(body)
            applySystemBarInsets(root)
            setContentView(root)
            refreshList()
            val path = currentPath
            if (path != null && db.summaryByPath(path) != null) {
                renderReaderInto(readerContainer!!, path)
                scrollListTo(path)
            } else {
                currentPath = null
                renderReaderPlaceholder(readerContainer!!)
            }
        } else if (currentPath != null && db.summaryByPath(currentPath!!) != null) {
            // Una columna con nota abierta: lector a pantalla completa.
            notesList = null
            notesAdapter = null
            searchField = null
            val readerScroll = ScrollView(this).apply {
                setBackgroundColor(BG)
                layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            }
            readerContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(BG)
                setPadding(dp(16), dp(12), dp(16), dp(20))
            }
            readerScroll.addView(readerContainer)
            root.addView(readerScroll)
            applySystemBarInsets(root)
            setContentView(root)
            renderReaderInto(readerContainer!!, currentPath!!)
        } else {
            currentPath = null
            readerContainer = null
            root.addView(
                buildListPane(compact = false),
                LinearLayout.LayoutParams(MATCH, 0, 1f)
            )
            applySystemBarInsets(root)
            setContentView(root)
            refreshList()
        }
    }

    private fun buildListPane(compact: Boolean): LinearLayout {
        val pane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(if (compact) 10 else 16), dp(8), dp(if (compact) 10 else 16), dp(8))
        }
        searchField = field("🔍 Buscar…", searchQuery).apply {
            if (searchQuery.isNotEmpty()) setSelection(searchQuery.length)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString().orEmpty()
                    refreshList()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        pane.addView(searchField)
        notesAdapter = NotesAdapter(compact)
        notesList = ListView(this).apply {
            divider = null
            adapter = notesAdapter
            setOnItemClickListener { _, _, position, _ ->
                displayedNotes.getOrNull(position)?.let { openNote(it.path) }
            }
        }
        pane.addView(notesList, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return pane
    }

    private fun renderReaderPlaceholder(container: LinearLayout) {
        container.removeAllViews()
        container.addView(TextView(this).apply {
            text = "🧠\n\nSelecciona una nota de la izquierda para leerla aquí.\n" +
                "Los enlaces entre notas se abren en esta columna."
            setTextColor(MUTED)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(48), dp(12), dp(12))
        })
    }

    private fun statusLine(): String {
        val cfg = config ?: return ""
        return "${cfg.fullName} · rama ${cfg.branch}" +
            (if (cfg.folder.isNotBlank()) " · ${cfg.folder}/" else "") +
            " · ${db.count()} notas en caché"
    }

    private fun refreshList() {
        val adapter = notesAdapter ?: return
        displayedNotes = runCatching { db.search(searchQuery) }
            .getOrElse { e ->
                CrashLog.record(this, "buscar notas", e)
                emptyList()
            }
        adapter.notifyDataSetChanged()
        statusText?.text = statusLine() +
            if (searchQuery.isNotBlank()) " · ${displayedNotes.size} resultados" else ""
    }

    private fun scrollListTo(path: String) {
        val index = displayedNotes.indexOfFirst { it.path == path }
        if (index >= 0) notesList?.post { notesList?.smoothScrollToPosition(index) }
    }

    private inner class NotesAdapter(private val compact: Boolean) : BaseAdapter() {
        override fun getCount(): Int = displayedNotes.size
        override fun getItem(position: Int): NoteSummary = displayedNotes[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val note = displayedNotes[position]
            val selected = note.path == currentPath
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(
                    dp(if (compact) 10 else 14), dp(if (compact) 9 else 12),
                    dp(10), dp(if (compact) 9 else 12)
                )
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(
                        if (selected) Color.argb(46, 56, 189, 248) else SURFACE
                    )
                    setStroke(dp(if (selected) 2 else 1), if (selected) ACCENT else BORDER)
                }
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
                textSize = if (compact) 15f else 17f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(4))
            })
            if (note.tags.isNotEmpty()) texts.addView(tagsRow(note.tags))
            texts.addView(TextView(this@MainActivity).apply {
                text = note.path
                setTextColor(MUTED)
                textSize = 12f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            })
            card.addView(texts)
            if (!compact) {
                card.addView(TextView(this@MainActivity).apply {
                    text = "→"
                    setTextColor(ACCENT)
                    textSize = 20f
                    setPadding(dp(8), 0, dp(2), 0)
                })
            }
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
                val changed = remote.filter { cached[it.path] != it.sha }
                val tooBig = changed.filter { it.size > MAX_NOTE_BYTES }
                val toDownload = changed.filter { it.size <= MAX_NOTE_BYTES }
                toDownload.forEachIndexed { index, entry ->
                    runOnUiThread {
                        if (alive()) {
                            setStatus(
                                "Descargando ${index + 1}/${toDownload.size}: ${entry.path}"
                            )
                        }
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
                listOf(remote.size, toDownload.size, gone.size, tooBig.size)
            }
            runOnUiThread {
                syncing = false
                if (!alive()) return@runOnUiThread
                result.fold(
                    onSuccess = { counts ->
                        val (total, downloaded, deleted, skipped) = counts
                        if (screen == "main") {
                            refreshList()
                            val path = currentPath
                            if (path != null && readerContainer != null &&
                                db.summaryByPath(path) != null
                            ) {
                                renderReaderInto(readerContainer!!, path)
                            }
                        }
                        setStatus(statusLine())
                        if (!auto || downloaded > 0 || deleted > 0 || skipped > 0) {
                            toast(
                                "Sincronizado: $total notas" +
                                    (if (downloaded > 0) " ($downloaded actualizadas)" else "") +
                                    (if (skipped > 0) " · $skipped demasiado grandes, omitidas" else "")
                            )
                        }
                    },
                    onFailure = { e ->
                        CrashLog.record(this, "sincronizar", e)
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
        screen = "settings"
        val cfg = config
        val layout = verticalLayout()
        layout.addView(titleText("Ajustes"))
        layout.addView(bodyText(
            "Repositorio: ${cfg?.fullName ?: "—"}\n" +
                "Rama: ${cfg?.branch ?: "—"}\n" +
                "Carpeta: ${cfg?.folder?.ifBlank { "(raíz)" } ?: "—"}\n" +
                "Notas en caché: ${db.count()}\n" +
                "Versión de la app: ${updateManager.currentVersionName}"
        ))
        layout.addView(bodyText(
            "Dos columnas: ${twoColumnModeLabel(twoColumnMode())}. " +
                "En automático se usan dos columnas desde " +
                "${TWO_COLUMN_MIN_WIDTH_DP}dp de ancho (horizontal); " +
                "puedes forzarlo siempre, también en vertical."
        ))
        layout.addView(secondaryButton("▦ Dos columnas: ${twoColumnModeLabel(twoColumnMode())}") {
            showTwoColumnChooser()
        })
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
        val lastError = CrashLog.read(this)
        layout.addView(bodyText(
            if (lastError.isNullOrBlank()) {
                "Último error: ninguno registrado."
            } else {
                "Último error registrado (puedes copiarlo y pasarlo para " +
                    "diagnosticar un cierre):"
            }
        ))
        if (!lastError.isNullOrBlank()) {
            layout.addView(TextView(this).apply {
                text = lastError
                setTextColor(SECONDARY)
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                background = roundedSurface()
                setPadding(dp(12), dp(10), dp(12), dp(10))
            })
            layout.addView(secondaryButton("Copiar último error") {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                    as? ClipboardManager
                clipboard?.setPrimaryClip(
                    ClipData.newPlainText("Org Notes: último error", lastError)
                )
                toast("Último error copiado.")
            })
            layout.addView(secondaryButton("Borrar último error") {
                CrashLog.clear(this)
                showSettings()
            })
        }
        layout.addView(secondaryButton("← Volver a las notas") {
            if (token != null) showMain() else showLockScreen(autoPrompt = false)
        })
        setScreen(layout)
    }

    private fun twoColumnModeLabel(mode: String): String = when (mode) {
        MODE_ALWAYS -> "Siempre"
        MODE_NEVER -> "Nunca"
        else -> "Automático"
    }

    private fun showTwoColumnChooser() {
        val modes = arrayOf(MODE_AUTO, MODE_ALWAYS, MODE_NEVER)
        val labels = arrayOf(
            "Automático (dos columnas en horizontal)",
            "Siempre (también en vertical)",
            "Nunca (una columna)"
        )
        styledDialog(
            AlertDialog.Builder(this)
                .setTitle("Dos columnas")
                .setSingleChoiceItems(labels, modes.indexOf(twoColumnMode())) { dialog, which ->
                    setTwoColumnMode(modes[which])
                    dialog.dismiss()
                    if (token != null) showMain() else showSettings()
                }
                .setNegativeButton("Cancelar", null)
        )
    }

    // ------------------------------------------------------ captura compartida

    private fun extractShare(intent: Intent?): ShareData? {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return null
        val text = runCatching { intent.getStringExtra(Intent.EXTRA_TEXT) }
            .getOrNull()?.take(MAX_SHARE_CHARS)
        val title = runCatching { intent.getStringExtra(Intent.EXTRA_SUBJECT) }
            .getOrNull()?.take(500)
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
                if (!alive()) return@runOnUiThread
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
        screen = "share"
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

    /** Abre una nota: en la columna derecha si hay dos, o a pantalla completa. */
    private fun openNote(path: String, pushHistory: Boolean = true) {
        if (db.summaryByPath(path) == null) {
            toast("Nota no encontrada en la caché: $path")
            return
        }
        if (pushHistory && noteHistory.lastOrNull() != path) noteHistory.add(path)
        currentPath = path
        if (screen == "main" && isTwoColumn() && readerContainer != null) {
            renderReaderInto(readerContainer!!, path)
            notesAdapter?.notifyDataSetChanged()
            scrollListTo(path)
        } else {
            showMain()
        }
    }

    /** Renderiza el lector dentro de [container]. Nunca debe cerrar la app. */
    private fun renderReaderInto(container: LinearLayout, path: String) {
        container.removeAllViews()
        val note = runCatching { db.noteByPath(path) }.getOrElse { e ->
            CrashLog.record(this, "leer nota $path", e)
            null
        }
        if (note == null) {
            container.addView(errorText("No se pudo leer la nota de la caché: $path"))
            return
        }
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
        container.addView(header)
        if (note.tags.isNotEmpty()) container.addView(tagsRow(note.tags))
        container.addView(bodyText(note.path))
        if (note.contentTruncated) {
            container.addView(errorText(
                "Nota muy grande: se muestran los primeros " +
                    "${NotesDb.MAX_CONTENT_CHARS / 1000} 000 caracteres."
            ))
        }
        val rendered: CharSequence = try {
            renderOrg(note)
        } catch (e: Exception) {
            // Defensa: si el render falla con una nota concreta, se muestra
            // el texto tal cual en vez de cerrar la app, y queda registrado.
            CrashLog.record(this, "renderizar nota $path", e)
            note.content.take(50_000)
        } catch (e: OutOfMemoryError) {
            CrashLog.record(this, "renderizar nota $path (memoria)", e)
            note.content.take(20_000)
        }
        container.addView(TextView(this).apply {
            text = rendered
            setTextColor(Color.parseColor("#e2e8f0"))
            textSize = 16f
            setLineSpacing(0f, 1.35f)
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            background = roundedSurface()
            setPadding(dp(16), dp(14), dp(16), dp(14))
        })
        val backlinks = runCatching { db.backlinks(note) }.getOrElse { e ->
            CrashLog.record(this, "backlinks de $path", e)
            emptyList()
        }
        if (backlinks.isNotEmpty()) {
            container.addView(TextView(this).apply {
                text = "Backlinks (${backlinks.size})"
                setTextColor(ROAM_LIGHT)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(20), 0, dp(6))
            })
            for (backlink in backlinks.take(MAX_BACKLINKS_SHOWN)) {
                container.addView(secondaryButton("↩ ${backlink.title}") {
                    openNote(backlink.path)
                })
            }
            if (backlinks.size > MAX_BACKLINKS_SHOWN) {
                container.addView(bodyText(
                    "…y ${backlinks.size - MAX_BACKLINKS_SHOWN} backlinks más."
                ))
            }
        }
    }

    private fun goBack() {
        when {
            noteHistory.size > 1 -> {
                noteHistory.removeAt(noteHistory.lastIndex)
                openNote(noteHistory.last(), pushHistory = false)
            }
            currentPath != null && !isTwoColumn() -> {
                noteHistory.clear()
                currentPath = null
                showMain()
            }
            currentPath != null && isTwoColumn() -> {
                noteHistory.clear()
                currentPath = null
                if (screen == "main" && readerContainer != null) {
                    renderReaderPlaceholder(readerContainer!!)
                    notesAdapter?.notifyDataSetChanged()
                } else showMain()
            }
            else -> showMain()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen == "main" && (noteHistory.isNotEmpty() || currentPath != null)) {
            goBack()
        } else if (screen == "settings" || screen == "share") {
            if (token != null) showMain() else super.onBackPressed()
        } else {
            super.onBackPressed()
        }
    }

    /** Presupuesto de spans para que una nota enorme no bloquee el lector. */
    private var spanBudget = 0

    private fun safeSpan(
        out: SpannableStringBuilder, span: Any, start: Int, end: Int
    ) {
        if (start < 0 || end > out.length || start >= end) return
        if (spanBudget <= 0) return
        spanBudget--
        runCatching {
            out.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** Renderiza Org básico a texto con spans (enlaces clicables incluidos). */
    private fun renderOrg(note: Note): CharSequence {
        spanBudget = MAX_SPANS
        val out = SpannableStringBuilder()
        val lines = note.content.lines()
        var i = 0
        var inDrawer = false
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            val begin = BEGIN_BLOCK_REGEX.find(trimmed)
            when {
                trimmed.equals(":PROPERTIES:", true) ||
                    trimmed.equals(":LOGBOOK:", true) -> inDrawer = true
                trimmed.equals(":END:", true) && inDrawer -> inDrawer = false
                inDrawer -> Unit
                begin != null -> {
                    // El tipo se extrae sin distinguir mayúsculas: las notas
                    // reales usan #+begin_src en minúsculas y antes el bloque
                    // no se cerraba nunca, tragándose el resto de la nota.
                    val kind = begin.groupValues[1]
                    val block = mutableListOf<String>()
                    i++
                    while (i < lines.size &&
                        !END_BLOCK_REGEX.matches(lines[i].trim()) &&
                        !lines[i].trim().equals("#+END_$kind", true)
                    ) {
                        block.add(lines[i])
                        i++
                    }
                    appendBlock(out, block.joinToString("\n"))
                }
                trimmed.startsWith("#+") -> Unit // keywords: title, filetags, date…
                trimmed.startsWith("|") -> {
                    val table = mutableListOf<String>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        table.add(lines[i].trim())
                        i++
                    }
                    i-- // el bucle exterior suma uno
                    appendBlock(out, table.joinToString("\n"))
                }
                else -> {
                    val heading =
                        if (line.length <= MAX_INLINE_LINE) HEADING_REGEX.find(line) else null
                    val listItem =
                        if (line.length <= MAX_INLINE_LINE) LIST_REGEX.find(line) else null
                    when {
                        heading != null -> {
                            val level = heading.groupValues[1].length
                            val start = out.length
                            appendInline(out, heading.groupValues[2].trim(), note)
                            out.append("\n")
                            safeSpan(
                                out,
                                RelativeSizeSpan(
                                    when (level) {
                                        1 -> 1.5f
                                        2 -> 1.3f
                                        3 -> 1.15f
                                        else -> 1.05f
                                    }
                                ),
                                start, out.length
                            )
                            safeSpan(out, StyleSpan(Typeface.BOLD), start, out.length)
                            safeSpan(
                                out,
                                ForegroundColorSpan(
                                    when (level) {
                                        1 -> ACCENT
                                        2 -> Color.parseColor("#93c5fd")
                                        3 -> SECONDARY
                                        else -> MUTED
                                    }
                                ), start, out.length
                            )
                        }
                        listItem != null -> {
                            val indent = (listItem.groupValues[1].length / 2)
                                .coerceAtMost(12)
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
        if (text.isEmpty()) return
        val start = out.length
        out.append(text).append("\n")
        safeSpan(out, TypefaceSpan("monospace"), start, out.length)
        safeSpan(out, BackgroundColorSpan(CODE_BG), start, out.length)
        safeSpan(out, RelativeSizeSpan(0.9f), start, out.length)
    }

    /** Inline: enlaces [[...]], *negrita*, /cursiva/, ~código~, =código=, _subrayado_. */
    private fun appendInline(out: SpannableStringBuilder, text: String, note: Note) {
        // Líneas enormes (base64, minificado) o presupuesto agotado: texto
        // plano, sin regex ni spans. Es lo que hacía inusable el lector con
        // notas grandes de comandos.
        if (text.length > MAX_INLINE_LINE || spanBudget <= 0) {
            out.append(text)
            return
        }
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
                    val target = inner.substringBefore("][").trim()
                    val label = inner.substringAfter("][", target).trim()
                        .ifBlank { target }
                    if (isOrgLinkTarget(target)) {
                        out.append(label)
                        val span = object : ClickableSpan() {
                            override fun onClick(widget: View) {
                                runCatching { openLink(target, note) }
                                    .onFailure {
                                        CrashLog.record(
                                            this@MainActivity,
                                            "abrir enlace $target", it
                                        )
                                        toast("No se pudo abrir el enlace.")
                                    }
                            }
                        }
                        safeSpan(out, span, start, out.length)
                        val isRoam = target.startsWith("id:") || target.startsWith("file:")
                        safeSpan(
                            out,
                            ForegroundColorSpan(
                                if (isRoam) Color.parseColor("#d8b4fe") else ACCENT
                            ), start, out.length
                        )
                        if (isRoam) {
                            safeSpan(
                                out,
                                BackgroundColorSpan(Color.argb(31, 168, 85, 247)),
                                start, out.length
                            )
                        } else {
                            safeSpan(out, UnderlineSpan(), start, out.length)
                        }
                    } else {
                        // No es un enlace Org: es sintaxis de shell [[ -f x ]]
                        // u otro corchete. Se muestra tal cual, sin span.
                        out.append(token)
                    }
                }
                token.startsWith("*") -> {
                    out.append(token.trim('*'))
                    safeSpan(out, StyleSpan(Typeface.BOLD), start, out.length)
                }
                token.startsWith("/") -> {
                    out.append(token.trim('/'))
                    safeSpan(out, StyleSpan(Typeface.ITALIC), start, out.length)
                }
                token.startsWith("~") || token.startsWith("=") -> {
                    out.append(token.trim('~', '='))
                    safeSpan(
                        out, ForegroundColorSpan(Color.parseColor("#f472b6")),
                        start, out.length
                    )
                    safeSpan(out, TypefaceSpan("monospace"), start, out.length)
                    safeSpan(out, BackgroundColorSpan(CODE_BG), start, out.length)
                }
                token.startsWith("_") -> {
                    out.append(token.trim('_'))
                    safeSpan(out, UnderlineSpan(), start, out.length)
                }
                else -> out.append(token)
            }
            index = match.range.last + 1
            if (spanBudget <= 0 && index < text.length) {
                out.append(text.substring(index))
                return
            }
        }
        if (index < text.length) out.append(text.substring(index))
    }

    /**
     * Solo son enlaces Org los destinos con tipo conocido o rutas a notas.
     * Así `[[ -f fichero ]]` de bash no se convierte en enlace clicable.
     */
    private fun isOrgLinkTarget(target: String): Boolean {
        if (target.isBlank() || target.contains(' ')) return false
        val lower = target.lowercase()
        return lower.startsWith("id:") || lower.startsWith("file:") ||
            lower.startsWith("https://") || lower.startsWith("http://") ||
            lower.startsWith("mailto:") || lower.endsWith(".org") ||
            lower.contains(".org::")
    }

    private fun openLink(target: String, fromNote: Note) {
        when {
            target.startsWith("id:", true) -> {
                val id = target.substring(3).trim()
                val dest = db.summaryById(id)
                if (dest != null) openNote(dest.path)
                else toast("Nota enlazada no está en la caché (id: $id). Sincroniza.")
            }
            target.startsWith("file:", true) -> {
                val resolved = OrgParser.resolveFileLink(
                    fromNote.path, target.substring(5)
                )
                if (db.summaryByPath(resolved) != null) openNote(resolved)
                else toast("Fichero enlazado no está en la caché: $resolved")
            }
            target.startsWith("https://", true) || target.startsWith("http://", true) -> {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                }.onFailure { toast("No se pudo abrir el enlace.") }
            }
            target.endsWith(".org", true) || target.contains(".org::", true) -> {
                val resolved = OrgParser.resolveFileLink(fromNote.path, target)
                if (db.summaryByPath(resolved) != null) openNote(resolved)
                else toast("Fichero enlazado no está en la caché: $resolved")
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
        if (promptShowing || !alive()) return
        promptShowing = true
        val executor = biometricExecutor
            ?: Executors.newSingleThreadExecutor().also { biometricExecutor = it }
        val signal = CancellationSignal().also { biometricSignal = it }
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        runCatching {
            prompt.authenticate(
                BiometricPrompt.CryptoObject(cipher),
                signal,
                executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    promptShowing = false
                    val authenticated = result.cryptoObject?.cipher
                    runOnUiThread {
                        if (!alive()) return@runOnUiThread
                        if (authenticated != null) onSuccess(authenticated)
                        else onError("Autenticación sin clave asociada. Inténtalo de nuevo.")
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    promptShowing = false
                    if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                    ) {
                        runOnUiThread { if (alive()) onError(errString.toString()) }
                    }
                }
            }
            )
        }.onFailure { e ->
            promptShowing = false
            CrashLog.record(this, "biometría", e)
            onError("No se pudo abrir el desbloqueo: ${e.message}")
        }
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
        if (!alive()) return
        runCatching { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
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
        private const val PREFS_UI = "orgnotes_ui"
        private const val KEY_TWO_COLUMNS = "two_columns"
        private const val KEY_CURRENT_PATH = "current_path"
        private const val KEY_SEARCH_QUERY = "search_query"
        private const val KEY_HISTORY = "note_history"
        private const val MODE_AUTO = "auto"
        private const val MODE_ALWAYS = "always"
        private const val MODE_NEVER = "never"
        private const val TWO_COLUMN_MIN_WIDTH_DP = 600
        private const val MAX_SPANS = 6000
        private const val MAX_INLINE_LINE = 4000
        private const val MAX_BACKLINKS_SHOWN = 100
        private const val MAX_NOTE_BYTES = 8L * 1024 * 1024
        private const val MAX_SHARE_CHARS = 100_000
        private val BEGIN_BLOCK_REGEX =
            Regex("""^#\+BEGIN_([A-Za-z]+)(?:\s|$)""", RegexOption.IGNORE_CASE)
        private val END_BLOCK_REGEX =
            Regex("""^#\+END_[A-Za-z]+\s*$""", RegexOption.IGNORE_CASE)
        private val HEADING_REGEX = Regex("""^(\*+)\s+(.*)$""")
        private val LIST_REGEX =
            Regex("""^(\s*)(?:[-+*]|\d+[.)])\s+(\[[ xX]\])?\s*(.*)$""")
        private val INLINE_REGEX = Regex(
            """\[\[[^\]]+\](?:\[[^\]]*\])?\]|\*[^*\n]+\*|/[^/\n]+/|~[^~\n]+~|=[^=\n]+=|_[^_\n]+_"""
        )
    }
}
