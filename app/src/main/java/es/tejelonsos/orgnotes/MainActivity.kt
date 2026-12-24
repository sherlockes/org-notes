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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.HorizontalScrollView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    private var searchField: EditText? = null
    private var readerContainer: LinearLayout? = null
    private var displayedNotes: List<NoteSummary> = emptyList()
    private var searchQuery: String = ""
    private var currentPath: String? = null
    private var screen: String = "setup"
    private var selectedTag: String? = null
    private var homeOpenedThisSession = false
    private var homeSyncChecked = false
    // Vista árbol (pantalla principal, como la PWA): cadena desde la raíz,
    // huérfana seleccionada y si la principal es árbol o lista/búsqueda.
    private var mainView: String = "tree"
    private val treeChain = mutableListOf<String>()
    private var treeSelectedOrphan: String? = null
    private var treeLeftScroll: ScrollView? = null
    private var treeRightScroll: ScrollView? = null
    private var tagsBarRow: LinearLayout? = null
    private var emptyStateView: LinearLayout? = null
    private var emptyStateText: TextView? = null
    private var emptyStateClearButton: Button? = null
    // Editor (fase 2)
    private var editingPath: String? = null
    private var editorField: EditText? = null
    private var editorOriginal: String = ""
    private var editorBaseSha: String = ""
    private var editorTitle: String = ""
    private var editorSaving = false
    private var editorStatus: View? = null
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
        savedInstanceState?.getStringArrayList(KEY_TREE_CHAIN)?.let {
            treeChain.clear(); treeChain.addAll(it)
        }
        treeSelectedOrphan = savedInstanceState?.getString(KEY_TREE_ORPHAN)
        mainView = savedInstanceState?.getString(KEY_MAIN_VIEW) ?: "tree"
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
        outState.putStringArrayList(KEY_TREE_CHAIN, ArrayList(treeChain))
        outState.putString(KEY_TREE_ORPHAN, treeSelectedOrphan)
        outState.putString(KEY_MAIN_VIEW, mainView)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // La Activity no se recrea al girar (configChanges): se reconstruye
        // la pantalla principal para pasar de una a dos columnas o al revés,
        // conservando búsqueda, nota abierta e historial.
        if ((screen == "main" || screen == "tree") && token != null) {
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

    /**
     * Navbar compacta (50dp): fondo --bg-secondary con borde inferior,
     * marca 🧠 Org-Notes con la versión en pequeño a continuación,
     * enlaces en pantallas anchas y menú ☰ en estrechas. Sin chip de
     * usuario: no cambia, y sincronizar está en el menú.
     */
    private fun appHeader(showMenu: Boolean = true): LinearLayout {
        // Altura FIJA (HEADER_HEIGHT_DP): la cabecera se ancla arriba en un
        // FrameLayout (framedScreen) con esta altura exacta. En la v0.3.0/
        // 0.3.1, con raíz LinearLayout vertical y cabecera WRAP, en el POCO
        // la navbar se medía a pantalla completa y quedaba centrada,
        // ocultando buscador y notas; con altura fija es imposible.
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(SURFACE)
            layoutParams = FrameLayout.LayoutParams(MATCH, dp(HEADER_HEIGHT_DP))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(12), dp(4))
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(HEADER_HEIGHT_DP - 1))
        }
        val wide = resources.configuration.screenWidthDp >= 600
        // Marca en una línea: «🧠 Org-Notes» y la versión en pequeño a
        // continuación, para poder bajar la cabecera a 50dp.
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            layoutParams = if (wide) LinearLayout.LayoutParams(WRAP, WRAP)
                else LinearLayout.LayoutParams(0, WRAP, 1f)
            setOnClickListener {
                if (token != null) confirmLeaveEditor {
                    leaveEditorCleanup()
                    currentPath = null
                    noteHistory.clear()
                    mainView = "tree"
                    treeChain.clear()
                    treeSelectedOrphan = null
                    showMain()
                }
            }
        }
        brand.addView(TextView(this).apply {
            text = "🧠 Org-Notes"
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP)
        })
        brand.addView(TextView(this).apply {
            text = "v$APP_VERSION"
            setTextColor(MUTED)
            textSize = 11f
            maxLines = 1
            includeFontPadding = false
            setPadding(dp(6), dp(4), 0, 0)
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP)
        })
        header.addView(brand)
        if (showMenu && wide) {
            val links = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
            }
            links.addView(navLink("🌳 Árbol", active = screen == "tree") {
                if (token != null) confirmLeaveEditor {
                    leaveEditorCleanup()
                    mainView = "tree"
                    showMain()
                } else showLockScreen(autoPrompt = false)
            })
            links.addView(navLink("📝 Lista", active = screen == "main") {
                if (token != null) confirmLeaveEditor {
                    leaveEditorCleanup()
                    mainView = "list"
                    showMain()
                } else showLockScreen(autoPrompt = false)
            })
            links.addView(navLink("🕸️ Grafo", active = false) {
                toast("El grafo llegará en una fase posterior.")
            })
            links.addView(navLink("⚙️ Configuración", active = screen == "settings") {
                confirmLeaveEditor {
                    leaveEditorCleanup()
                    showSettings()
                }
            })
            header.addView(links, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        if (showMenu && !wide) {
            header.addView(iconButton("☰", "Menú") { showAppMenu() })
        }
        wrap.addView(header, LinearLayout.LayoutParams(MATCH, dp(HEADER_HEIGHT_DP - 1)))
        wrap.addView(View(this).apply {
            setBackgroundColor(BORDER)
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(1))
        })
        return wrap
    }

    /** Enlace de la navbar: gris azulado, activo blanco sobre --bg-tertiary. */
    private fun navLink(label: String, active: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(if (active) Color.WHITE else SECONDARY)
            textSize = 15f
            setTypeface(typeface, if (active) Typeface.BOLD else Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (active) TERTIARY else Color.TRANSPARENT)
            }
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                leftMargin = dp(4)
                rightMargin = dp(4)
            }
            setOnClickListener { onClick() }
        }

    private fun showAppMenu() {
        val options = arrayOf(
            "🌳 Árbol", "📝 Lista y búsqueda", "➕ Nueva nota", "⟳ Sincronizar",
            "🕸️ Grafo (próximamente)", "⚙️ Configuración"
        )
        styledDialog(
            AlertDialog.Builder(this)
                .setTitle("🧠 Org-Notes")
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> if (token != null) confirmLeaveEditor {
                                leaveEditorCleanup()
                                mainView = "tree"
                                showMain()
                            } else showLockScreen(autoPrompt = false)
                        1 -> if (token != null) confirmLeaveEditor {
                                leaveEditorCleanup()
                                mainView = "list"
                                showMain()
                            } else showLockScreen(autoPrompt = false)
                        2 -> if (token != null) confirmLeaveEditor {
                                leaveEditorCleanup()
                                showNewNote()
                            } else toast("Desbloquea primero con tu huella.")
                        3 -> if (token != null) confirmLeaveEditor {
                                leaveEditorCleanup()
                                showMain(); syncNotes(auto = false)
                            } else toast("Desbloquea primero con tu huella.")
                        4 -> toast("El grafo llegará en una fase posterior.")
                        5 -> confirmLeaveEditor {
                                leaveEditorCleanup()
                                showSettings()
                            }
                    }
                }
        )
    }

    /**
     * Raíz de pantalla estructuralmente garantizada: FrameLayout con la
     * cabecera de ALTURA FIJA anclada arriba (gravity TOP) y el contenido
     * ocupando el resto con marginTop = altura de la cabecera. Sustituye al
     * LinearLayout vertical cabecera-WRAP + contenido-con-peso, que en el
     * POCO de Jorge medía la navbar a pantalla completa (v0.3.0/0.3.1).
     */
    private fun framedScreen(header: View, content: View) {
        val root = FrameLayout(this).apply {
            setBackgroundColor(BG)
            layoutParams = ViewGroup.LayoutParams(MATCH, MATCH)
        }
        root.addView(
            content,
            FrameLayout.LayoutParams(MATCH, MATCH, Gravity.TOP or Gravity.START).apply {
                topMargin = dp(HEADER_HEIGHT_DP)
            }
        )
        root.addView(
            header,
            FrameLayout.LayoutParams(
                MATCH, dp(HEADER_HEIGHT_DP), Gravity.TOP or Gravity.START
            )
        )
        applySystemBarInsets(root)
        setContentView(root)
    }

    /** Pantalla con cabecera PWA fija y contenido desplazable debajo. */
    private fun setScreen(content: LinearLayout, showMenu: Boolean = true) {
        content.layoutParams = FrameLayout.LayoutParams(MATCH, WRAP)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(content)
        }
        framedScreen(appHeader(showMenu), scroll)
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
        setTextColor(ACCENT)
        textSize = 12f
        maxLines = 1
        background = pillDrawable(
            Color.argb(31, 56, 189, 248), Color.argb(64, 56, 189, 248)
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
        val card = cardLayout()
        card.addView(cardHeader("Desbloquear"))
        card.addView(bodyText(
            "Repositorio: ${config?.fullName ?: ""}" +
                (config?.folder?.takeIf { it.isNotBlank() }?.let { " · carpeta $it" } ?: "") +
                "\nDesbloquea con huella o PIN para usar tu token de GitHub."
        ))
        card.addView(primaryButton("Desbloquear") { unlock() })
        card.addView(secondaryButton("Cambiar configuración") { showSetupForm(null) })
        layout.addView(card)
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
                    mainView = "tree"
                    showMain()
                    openHomeNoteIfNeeded()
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
        val card = cardLayout()
        card.addView(cardHeader(
            "Configuración",
            "Cliente nativo de tu repositorio Org-Roam en GitHub"
        ))
        card.addView(bodyText(
            "Cliente nativo de tu repositorio Org-Roam en GitHub, sin servidor " +
                "intermedio. El token se guarda cifrado y solo se descifra con " +
                "tu huella o PIN."
        ))
        if (!message.isNullOrBlank()) card.addView(alertText(message, "error"))

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        val connectTab = tabButton("Conectar repo") {}
        val createTab = tabButton("Crear repo nuevo") {}
        modeRow.addView(connectTab, LinearLayout.LayoutParams(0, WRAP, 1f))
        modeRow.addView(createTab, LinearLayout.LayoutParams(0, WRAP, 1f))
        card.addView(modeRow, LinearLayout.LayoutParams(MATCH, WRAP))

        // Modo conectar
        val connectBox = verticalLayout(padding = 0)
        val ownerField = field("sherlockes", config?.owner)
        val repoField = field("brain", config?.repo)
        val branchField = field("main", config?.branch ?: "main")
        val folderField = field("org-files", config?.folder)
        connectBox.addView(formLabel("Usuario *"))
        connectBox.addView(ownerField)
        connectBox.addView(formLabel("Repo *"))
        connectBox.addView(repoField)
        connectBox.addView(formLabel("Rama *"))
        connectBox.addView(branchField)
        connectBox.addView(formLabel("Carpeta de notas"))
        connectBox.addView(folderField)
        card.addView(connectBox, LinearLayout.LayoutParams(MATCH, WRAP))

        // Modo crear
        val createBox = verticalLayout(padding = 0)
        val newRepoField = field("brain", null)
        val newFolderField = field("org-files", null)
        createBox.addView(formLabel("Nombre del repositorio nuevo *"))
        createBox.addView(newRepoField)
        createBox.addView(formLabel("Carpeta de notas"))
        createBox.addView(newFolderField)
        createBox.addView(bodyText(
            "Se creará un repositorio privado con index.org, borrador.org y " +
                ".gitignore. El token necesita permiso para crear repositorios " +
                "(administración); después puedes sustituirlo por uno limitado " +
                "a ese repo."
        ))
        createBox.visibility = View.GONE
        card.addView(createBox, LinearLayout.LayoutParams(MATCH, WRAP))

        val tokenField = field("github_pat_…", null, password = true)
        card.addView(formLabel("Token de Acceso Personal (PAT) de GitHub *"))
        card.addView(tokenField)
        card.addView(bodyText(
            "El token es una llave limitada para que la app acceda a tu repo; " +
                "no es tu contraseña de GitHub. Recomendado: token fine-grained " +
                "solo para tu repo de notas, con permiso Contents: Read and write."
        ))
        card.addView(secondaryButton("ℹ️ ¿Cómo consigo el token?") {
            showTokenHelp(createMode)
        })

        val progress = ProgressBar(this).apply { visibility = View.GONE; indeterminateTintList = android.content.res.ColorStateList.valueOf(ACCENT) }
        card.addView(progress)

        fun refreshTabs() {
            connectBox.visibility = if (createMode) View.GONE else View.VISIBLE
            createBox.visibility = if (createMode) View.VISIBLE else View.GONE
            connectTab.background = tabDrawable(selected = !createMode)
            createTab.background = tabDrawable(selected = createMode)
            connectTab.setTextColor(if (createMode) SECONDARY else Color.WHITE)
            createTab.setTextColor(if (createMode) Color.WHITE else SECONDARY)
        }
        connectTab.setOnClickListener { createMode = false; refreshTabs() }
        createTab.setOnClickListener { createMode = true; refreshTabs() }
        refreshTabs()

        card.addView(primaryButton("Validar y guardar") {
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
            card.addView(secondaryButton("Volver sin cambiar") {
                if (token != null) showMain() else showLockScreen(autoPrompt = false)
            })
        }
        layout.addView(card)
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
                        openHomeNoteIfNeeded()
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

    /** Pantalla principal: árbol (por defecto, como la PWA) o lista/búsqueda. */
    private fun showMain() {
        if (mainView == "tree") showTree() else showListMain()
    }

    /**
     * Lista/búsqueda estilo PWA: en dos columnas, lista/buscador a la
     * izquierda (~40%) y lector a la derecha; en una columna, lista a
     * pantalla completa y lector al tocar una nota.
     */
    private fun showListMain() {
        screen = "main"
        val twoColumn = isTwoColumn()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(BG)
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        }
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
                gravity = Gravity.TOP or Gravity.START
                setBackgroundColor(BG)
                setPadding(0, 0, 0, dp(20))
                layoutParams = FrameLayout.LayoutParams(MATCH, WRAP)
            }
            readerScroll.addView(readerContainer)
            body.addView(readerScroll, LinearLayout.LayoutParams(0, MATCH, 60f))
            content.addView(body, LinearLayout.LayoutParams(MATCH, 0, 1f))
            framedScreen(appHeader(), content)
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
            emptyStateView = null
            emptyStateText = null
            emptyStateClearButton = null
            val readerScroll = ScrollView(this).apply {
                setBackgroundColor(BG)
                layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            }
            readerContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.TOP or Gravity.START
                setBackgroundColor(BG)
                setPadding(0, 0, 0, dp(20))
                layoutParams = FrameLayout.LayoutParams(MATCH, WRAP)
            }
            readerScroll.addView(readerContainer)
            content.addView(readerScroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
            framedScreen(appHeader(), content)
            renderReaderInto(readerContainer!!, currentPath!!)
        } else {
            currentPath = null
            readerContainer = null
            content.addView(
                buildListPane(compact = false),
                LinearLayout.LayoutParams(MATCH, 0, 1f)
            )
            framedScreen(appHeader(), content)
            refreshList()
        }
    }

    /**
     * Pantalla principal: vista árbol móvil de la PWA (tree.css MOBILE SPLIT
     * VIEW 50/50). Izquierda: cadena desde la raíz y, pegadas abajo, las
     * huérfanas. Derecha: enlaces salientes de la nota activa. Tocar una
     * tarjeta selecciona ese nivel; el botón ↗ (o pulsación larga) abre la
     * nota en el lector, y al volver se regresa al árbol en el mismo estado.
     */
    private fun showTree(scrollLeftToBottom: Boolean = false) {
        screen = "tree"
        notesList = null
        notesAdapter = null
        searchField = null
        readerContainer = null
        emptyStateView = null
        emptyStateText = null
        emptyStateClearButton = null
        val leftScrollY = treeLeftScroll?.scrollY ?: 0
        val rightScrollY = treeRightScroll?.scrollY ?: 0

        val summaries = runCatching { db.allSummaries() }.getOrElse { e ->
            CrashLog.record(this, "árbol: leer caché", e)
            emptyList()
        }
        val infos = summaries.map {
            TreeNoteInfo(it.path, it.title, it.noteId, it.outgoingIds, it.outgoingFiles)
        }
        val byPath = infos.associateBy { it.path }
        val graph = TreeLogic.graph(infos)
        val root = TreeLogic.rootPath(infos, homeNotePath(), config?.folder ?: "")
        val pruned = TreeLogic.pruneChain(treeChain, byPath.keys, root)
        treeChain.clear()
        treeChain.addAll(pruned)
        if (treeSelectedOrphan != null && treeSelectedOrphan !in byPath) {
            treeSelectedOrphan = null
        }
        val orphans = TreeLogic.orphans(infos, graph, root)
        val activePath = TreeLogic.activePath(treeChain, treeSelectedOrphan)
        val activeOutgoing = activePath?.let { graph[it] }.orEmpty()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(BG)
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        }
        val columns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(BG)
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        }

        // ---- Columna izquierda: cadena + huérfanas pegadas abajo.
        val leftContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(BG)
            setPadding(dp(10), dp(10), dp(4), dp(8))
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        }
        if (treeChain.isEmpty()) {
            leftContent.addView(alertText(
                "Todavía no hay notas en el móvil.\nSincroniza para descargarlas de GitHub.",
                "info"
            ))
            leftContent.addView(primaryButton("⟳ Sincronizar ahora") {
                syncNotes(auto = false)
            })
        }
        treeChain.forEachIndexed { index, path ->
            val info = byPath[path] ?: return@forEachIndexed
            val isCurrent = treeSelectedOrphan == null && index == treeChain.lastIndex
            leftContent.addView(treeChainCard(info, isCurrent, showBack = !isCurrent) {
                treeSelectedOrphan = null
                val trimmed = TreeLogic.backtrack(treeChain, index)
                treeChain.clear()
                treeChain.addAll(trimmed)
                showTree()
            })
            if (index < treeChain.lastIndex) {
                leftContent.addView(TextView(this).apply {
                    text = "↓"
                    setTextColor(ACCENT)
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setPadding(0, dp(1), 0, dp(1))
                    layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
                })
            }
        }
        // Espaciador: empuja las huérfanas al fondo (margin-top: auto).
        leftContent.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        })
        if (orphans.isNotEmpty()) {
            leftContent.addView(View(this).apply {
                background = dashedLineDrawable()
                layoutParams = LinearLayout.LayoutParams(MATCH, dp(2)).apply {
                    topMargin = dp(10)
                    bottomMargin = dp(8)
                }
            })
            leftContent.addView(TextView(this).apply {
                text = "HUÉRFANAS"
                setTextColor(MUTED)
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                letterSpacing = 0.08f
                setPadding(0, dp(2), 0, dp(8))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            })
            for (orphan in orphans) {
                leftContent.addView(
                    treeOrphanCard(
                        orphan,
                        selected = treeSelectedOrphan == orphan.path,
                        outgoingCount = graph[orphan.path]?.size ?: 0
                    )
                )
            }
        }
        val leftScroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(leftContent)
        }
        treeLeftScroll = leftScroll
        columns.addView(leftScroll, LinearLayout.LayoutParams(0, MATCH, 1f))
        columns.addView(View(this).apply {
            setBackgroundColor(Color.argb(204, 51, 65, 85))
            layoutParams = LinearLayout.LayoutParams(dp(1), MATCH).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
                leftMargin = dp(2)
                rightMargin = dp(2)
            }
        })

        // ---- Columna derecha: enlaces salientes de la nota activa.
        val rightContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(BG)
            setPadding(dp(4), dp(10), dp(10), dp(8))
            layoutParams = FrameLayout.LayoutParams(MATCH, WRAP)
        }
        if (activeOutgoing.isEmpty()) {
            rightContent.addView(TextView(this).apply {
                text = "(Sin enlaces salientes)"
                setTextColor(MUTED)
                textSize = 13f
                setTypeface(typeface, Typeface.ITALIC)
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(24), dp(8), dp(24))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            })
        } else {
            for (targetPath in activeOutgoing) {
                val target = byPath[targetPath] ?: continue
                rightContent.addView(treeLinkItem(target))
            }
        }
        val rightScroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            addView(rightContent)
        }
        treeRightScroll = rightScroll
        columns.addView(rightScroll, LinearLayout.LayoutParams(0, MATCH, 1f))
        content.addView(columns, LinearLayout.LayoutParams(MATCH, 0, 1f))

        framedScreen(appHeader(), content)
        leftScroll.post {
            leftScroll.scrollTo(
                0,
                if (scrollLeftToBottom) {
                    (leftContent.height - leftScroll.height).coerceAtLeast(0)
                } else leftScrollY
            )
        }
        rightScroll.post { rightScroll.scrollTo(0, rightScrollY) }
    }

    /** Tarjeta .tree-mobile-card de la cadena (activa con borde acento). */
    private fun treeChainCard(
        info: TreeNoteInfo,
        active: Boolean,
        showBack: Boolean,
        onSelect: () -> Unit
    ): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = treeCardDrawable(active, dashed = false)
            setPadding(dp(10), dp(9), dp(6), dp(9))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            setOnClickListener { onSelect() }
            setOnLongClickListener { openNoteFromTree(info.path); true }
        }
        card.addView(TextView(this).apply {
            text = info.title
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        if (showBack) {
            card.addView(treeSmallAction("↩", "Ver enlaces de esta nota") { onSelect() })
        }
        card.addView(treeSmallAction("↗", "Abrir nota ${info.title} en el lector") {
            openNoteFromTree(info.path)
        })
        return card
    }

    /** Tarjeta .tree-orphan-card: borde discontinuo y badge «n →». */
    private fun treeOrphanCard(
        info: TreeNoteInfo,
        selected: Boolean,
        outgoingCount: Int
    ): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = treeCardDrawable(selected, dashed = !selected)
            setPadding(dp(10), dp(9), dp(6), dp(9))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(7)
            }
            setOnClickListener {
                treeSelectedOrphan = if (selected) null else info.path
                showTree()
            }
            setOnLongClickListener { openNoteFromTree(info.path); true }
        }
        card.addView(TextView(this).apply {
            text = info.title
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        if (outgoingCount > 0) {
            card.addView(TextView(this).apply {
                text = "$outgoingCount →"
                setTextColor(ACCENT)
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                background = pillDrawable(
                    Color.argb(31, 56, 189, 248), Color.argb(64, 56, 189, 248)
                )
                setPadding(dp(7), dp(2), dp(7), dp(2))
                layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    rightMargin = dp(4)
                }
            })
        }
        card.addView(treeSmallAction("↗", "Abrir nota ${info.title} en el lector") {
            openNoteFromTree(info.path)
        })
        return card
    }

    /** Enlace .tree-mobile-link-item de la columna derecha. */
    private fun treeLinkItem(target: TreeNoteInfo): LinearLayout {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(SURFACE)
                setStroke(dp(1), BORDER)
            }
            setPadding(dp(10), dp(9), dp(10), dp(9))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(7)
            }
            setOnClickListener {
                treeSelectedOrphan = null
                val next = TreeLogic.selectChild(treeChain, target.path)
                treeChain.clear()
                treeChain.addAll(next)
                showTree(scrollLeftToBottom = true)
            }
            setOnLongClickListener { openNoteFromTree(target.path); true }
        }
        item.addView(TextView(this).apply {
            text = target.title
            setTextColor(SOFT)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        item.addView(TextView(this).apply {
            text = "→"
            setTextColor(Color.argb(191, 56, 189, 248))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP)
        })
        return item
    }

    private fun treeSmallAction(
        label: String,
        description: String,
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        contentDescription = description
        setTextColor(SECONDARY)
        textSize = 15f
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = dp(4).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), BORDER)
        }
        setPadding(dp(7), dp(3), dp(7), dp(3))
        layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
            leftMargin = dp(5)
        }
        setOnClickListener { onClick() }
    }

    /**
     * Abre una nota desde el árbol en el lector a pantalla completa con el
     * Org renderizado (renderReaderInto: encabezados, enlaces, listas,
     * bloques, tablas y backlinks; nunca texto en crudo ni editor).
     * La cadena y la huérfana seleccionada no se tocan, y el historial se
     * reinicia a esta nota para que atrás regrese al árbol en el mismo
     * estado.
     */
    private fun openNoteFromTree(path: String) {
        if (db.summaryByPath(path) == null) {
            toast("Nota no encontrada en la caché: $path")
            return
        }
        mainView = "tree"
        noteHistory.clear()
        noteHistory.add(path)
        currentPath = path
        showReader(path)
    }

    private fun treeCardDrawable(active: Boolean, dashed: Boolean): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(if (active) Color.argb(20, 56, 189, 248) else SURFACE)
            val width = maxOf(1, (1.5f * resources.displayMetrics.density).toInt())
            if (dashed) {
                setStroke(width, BORDER, dp(5).toFloat(), dp(4).toFloat())
            } else {
                setStroke(width, if (active) ACCENT else BORDER)
            }
        }

    private fun dashedLineDrawable(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Color.TRANSPARENT)
        setStroke(dp(1), Color.argb(77, 148, 163, 184), dp(4).toFloat(), dp(4).toFloat())
    }

    /** Lector a pantalla completa (desde el árbol); atrás vuelve al árbol. */
    private fun showReader(path: String) {
        screen = "reader"
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(BG)
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        }
        val readerScroll = ScrollView(this).apply { setBackgroundColor(BG) }
        readerContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(BG)
            setPadding(0, 0, 0, dp(20))
            layoutParams = FrameLayout.LayoutParams(MATCH, WRAP)
        }
        readerScroll.addView(readerContainer)
        content.addView(readerScroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        framedScreen(appHeader(), content)
        renderReaderInto(readerContainer!!, path)
    }

    private fun buildListPane(compact: Boolean): LinearLayout {
        val pane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(BG)
            setPadding(dp(if (compact) 10 else 16), dp(10), dp(if (compact) 10 else 16), dp(8))
        }
        // .search-box de la PWA + botón de nota nueva.
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        searchField = field("🔍 Buscar en títulos, contenido o etiquetas…", searchQuery).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(SURFACE)
                setStroke(dp(1), BORDER)
            }
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                bottomMargin = dp(10)
            }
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
        searchRow.addView(searchField)
        searchRow.addView(smallButton("➕ Nueva", primary = true) { showNewNote() }.apply {
            (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(10)
        })
        pane.addView(searchRow, LinearLayout.LayoutParams(MATCH, WRAP))
        // .tags-bar de la PWA: Todas (n) y #etiqueta (n), activa en acento.
        tagsBarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(4), dp(2), dp(4), dp(2))
            layoutParams = FrameLayout.LayoutParams(WRAP, WRAP)
        }
        pane.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(SURFACE)
                setStroke(dp(1), BORDER)
            }
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(12)
            }
            addView(tagsBarRow)
        })
        notesAdapter = NotesAdapter(compact)
        notesList = ListView(this).apply {
            divider = null
            adapter = notesAdapter
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
            setOnItemClickListener { _, _, position, _ ->
                displayedNotes.getOrNull(position)?.let { openNote(it.path) }
            }
        }
        // Salvaguarda: nunca una lista en blanco sin explicación. Si no hay
        // notas (o el filtro no devuelve ninguna habiéndolas en caché), se
        // muestra este estado vacío con acción para salir de él.
        emptyStateText = TextView(this).apply {
            setTextColor(SECONDARY)
            textSize = 15f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.5f)
            setPadding(dp(16), dp(16), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        emptyStateClearButton = smallButton("Limpiar búsqueda y filtro") {
            searchQuery = ""
            selectedTag = null
            searchField?.setText("")
            refreshList()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(6)
            }
        }
        emptyStateView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(16), dp(24), dp(16), dp(24))
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
            addView(TextView(this@MainActivity).apply {
                text = "🧠"
                textSize = 40f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            })
            addView(emptyStateText)
            addView(smallButton("⟳ Sincronizar ahora", primary = true) {
                syncNotes(auto = false)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(6)
                }
            })
            addView(emptyStateClearButton)
        }
        val listFrame = FrameLayout(this).apply {
            setBackgroundColor(BG)
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            addView(notesList)
            addView(emptyStateView)
        }
        pane.addView(listFrame, LinearLayout.LayoutParams(MATCH, 0, 1f))
        return pane
    }

    /** Reconstruye la barra de etiquetas con conteos, como el index de la PWA. */
    private fun refreshTagsBar() {
        val row = tagsBarRow ?: return
        row.removeAllViews()
        val all = runCatching { db.allSummaries() }.getOrElse { emptyList() }
        val counts = all.flatMap { it.tags }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }
        row.addView(tagFilterChip("Todas (${all.size})", selectedTag == null) {
            selectedTag = null
            refreshList()
        })
        for ((tag, count) in counts.take(30)) {
            row.addView(tagFilterChip("#$tag ($count)", selectedTag == tag) {
                selectedTag = if (selectedTag == tag) null else tag
                refreshList()
            })
        }
    }

    private fun tagFilterChip(label: String, active: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 12f
            maxLines = 1
            setTextColor(if (active) BG else ACCENT)
            if (active) setTypeface(typeface, Typeface.BOLD)
            background = pillDrawable(
                if (active) ACCENT else Color.argb(31, 56, 189, 248),
                Color.argb(64, 56, 189, 248)
            )
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                rightMargin = dp(6)
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
            setOnClickListener { onClick() }
        }

    private fun renderReaderPlaceholder(container: LinearLayout) {
        container.removeAllViews()
        container.setPadding(dp(16), 0, dp(16), dp(20))
        container.addView(TextView(this).apply {
            text = "🧠"
            textSize = 44f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(40), dp(12), dp(6))
        })
        container.addView(TextView(this).apply {
            text = "Selecciona una nota de la izquierda para leerla aquí.\n" +
                "Los enlaces entre notas se abren en esta columna.\n" +
                "La vista 🌳 Árbol está en el menú."
            setTextColor(MUTED)
            textSize = 15f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.5f)
            setPadding(dp(12), dp(4), dp(12), dp(16))
        })
        // Sugerencia de nota de inicio sin imponerla.
        if (!homeNoteConfigured()) {
            val cfg = config
            val suggested = cfg?.let {
                NoteEditing.suggestHomeNote(
                    runCatching { db.allSummaries().map { n -> n.path } }
                        .getOrElse { emptyList() },
                    it.folder
                )
            }
            if (suggested != null) {
                val title = db.summaryByPath(suggested)?.title ?: suggested
                container.addView(alertText(
                    "🏠 ¿Quieres que «$title» sea tu nota de inicio al abrir la app?",
                    "info"
                ))
                container.addView(primaryButton("Usar «$title» como nota de inicio") {
                    setHomeNote(suggested)
                    mainView = "tree"
                    treeChain.clear()
                    treeSelectedOrphan = null
                    showMain()
                })
                container.addView(secondaryButton("No, gracias") {
                    setHomeNote(null)
                    renderReaderPlaceholder(container)
                })
            }
        }
    }

    private fun refreshList() {
        val adapter = notesAdapter ?: return
        val found = runCatching { db.search(searchQuery) }
            .getOrElse { e ->
                CrashLog.record(this, "buscar notas", e)
                emptyList()
            }
        displayedNotes = selectedTag?.let { tag ->
            found.filter { tag in it.tags }
        } ?: found
        adapter.notifyDataSetChanged()
        // Estado vacío visible siempre que la lista no muestre notas.
        val cached = runCatching { db.count() }.getOrDefault(0)
        val filtering = searchQuery.isNotBlank() || selectedTag != null
        emptyStateView?.visibility =
            if (displayedNotes.isEmpty()) View.VISIBLE else View.GONE
        notesList?.visibility =
            if (displayedNotes.isEmpty()) View.GONE else View.VISIBLE
        emptyStateText?.text = when {
            cached > 0 && filtering ->
                "Hay $cached notas en caché, pero ninguna coincide con " +
                    "la búsqueda o el filtro actual."
            cached > 0 ->
                "Hay $cached notas en caché, pero la lista no ha podido " +
                    "mostrarlas. Prueba a sincronizar."
            else ->
                "Todavía no hay notas en el móvil.\n" +
                    "Sincroniza para descargarlas de GitHub."
        }
        emptyStateClearButton?.visibility =
            if (cached > 0 && filtering) View.VISIBLE else View.GONE
        refreshTagsBar()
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
            // .note-card: superficie, borde, radio 12; seleccionada en acento.
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    dp(if (compact) 12 else 18), dp(if (compact) 10 else 16),
                    dp(if (compact) 12 else 18), dp(if (compact) 10 else 14)
                )
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(
                        if (selected) Color.argb(31, 56, 189, 248) else SURFACE
                    )
                    setStroke(dp(if (selected) 2 else 1), if (selected) ACCENT else BORDER)
                }
                layoutParams = ViewGroup.MarginLayoutParams(MATCH, WRAP).apply {
                    bottomMargin = dp(10)
                }
            }
            card.addView(TextView(this@MainActivity).apply {
                text = (if (note.path == homeNotePath()) "🏠 " else "") + note.title
                setTextColor(Color.WHITE)
                textSize = if (compact) 15f else 18f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(4))
            })
            card.addView(TextView(this@MainActivity).apply {
                text = "📄 ${note.path}"
                setTextColor(MUTED)
                textSize = 12f
                typeface = Typeface.MONOSPACE
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setPadding(0, 0, 0, dp(4))
            })
            if (note.tags.isNotEmpty()) {
                card.addView(tagsRow(note.tags.map { "#$it" }))
            }
            if (!compact) {
                // .note-card-footer con Ver / Editar como en la PWA.
                card.addView(View(this@MainActivity).apply {
                    setBackgroundColor(Color.argb(18, 255, 255, 255))
                    layoutParams = LinearLayout.LayoutParams(MATCH, dp(1)).apply {
                        topMargin = dp(10)
                        bottomMargin = dp(10)
                    }
                })
                val footer = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL or Gravity.END
                    layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
                }
                footer.addView(smallButton("Ver") { openNote(note.path) })
                footer.addView(smallButton("Editar", primary = true) {
                    openEditor(note.path)
                })
                card.addView(footer, LinearLayout.LayoutParams(MATCH, WRAP))
            }
            return card
        }
    }

    // ---------------------------------------------------------- sincronizar

    private fun syncNotes(auto: Boolean) {
        if (screen == "editor") {
            if (!auto) toast("Guarda o sal del editor antes de sincronizar.")
            return
        }
        val cfg = config ?: return
        val tok = token ?: return
        if (syncing) return
        syncing = true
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
                        if (screen == "tree") {
                            showTree()
                        } else if (screen == "main" || screen == "reader") {
                            refreshList()
                            val path = currentPath
                            if (path != null && readerContainer != null &&
                                db.summaryByPath(path) != null
                            ) {
                                renderReaderInto(readerContainer!!, path)
                            }
                        }
                        checkHomeNoteAfterSync()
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
                        toast(e.message ?: "Error al sincronizar.")
                    }
                )
            }
        }.start()
    }

    // ---------------------------------------------------------- nota de inicio

    private fun uiPrefs() = getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)

    private fun homeKey(): String? = config?.let {
        NoteEditing.homeNoteKey(it.owner, it.repo, it.branch, it.folder)
    }

    /** true si Jorge ya eligió nota de inicio (o «Ninguna») para este repo. */
    private fun homeNoteConfigured(): Boolean =
        homeKey()?.let { uiPrefs().contains(it) } ?: false

    private fun homeNotePath(): String? =
        homeKey()?.let { uiPrefs().getString(it, null) }?.takeIf { it.isNotBlank() }

    private fun setHomeNote(path: String?) {
        val key = homeKey() ?: return
        uiPrefs().edit().putString(key, path ?: "").apply()
    }

    /**
     * La nota de inicio es la raíz del árbol al desbloquear (como la
     * initial_note de la PWA); ya no se abre en el lector.
     */
    private fun openHomeNoteIfNeeded() {
        if (homeOpenedThisSession) return
        homeOpenedThisSession = true
        // La raíz se resuelve en showTree desde la caché; si aún no está,
        // la sincronización de arranque la traerá y refrescará el árbol.
    }

    /** Tras sincronizar: avisa si la nota de inicio desapareció. */
    private fun checkHomeNoteAfterSync() {
        if (homeSyncChecked) return
        homeSyncChecked = true
        val home = homeNotePath() ?: return
        if (db.summaryByPath(home) == null) {
            if (db.count() > 0) {
                setHomeNote(null)
                toast(
                    "Tu nota de inicio ($home) ya no está en el repositorio. " +
                        "Puedes elegir otra en Ajustes."
                )
                if (screen == "main") {
                    currentPath = null
                    noteHistory.clear()
                    showMain()
                }
            }
        } else if (screen == "tree") {
            showTree()
        }
    }

    /** Selector de nota de inicio con buscador, como el de la PWA + búsqueda. */
    private fun showHomeNoteChooser() {
        val summaries = runCatching { db.allSummaries() }.getOrElse { emptyList() }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(6))
        }
        box.addView(bodyText(
            "Nota raíz del árbol al desbloquear la app, como la nota " +
                "inicial de la PWA. Se guarda para este repositorio " +
                "(${config?.fullName ?: ""})."
        ))
        val search = field("🔍 Buscar nota…", null)
        box.addView(search)
        val listView = ListView(this).apply { divider = null }
        box.addView(listView, LinearLayout.LayoutParams(MATCH, dp(360)))
        var shown: List<NoteSummary?> = listOf(null) + summaries
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = shown.size
            override fun getItem(position: Int): NoteSummary? = shown[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val note = shown[position]
                val current = homeNotePath()
                return TextView(this@MainActivity).apply {
                    text = when {
                        note == null ->
                            (if (current == null) "✓ " else "") +
                                "Ninguna (index o la primera nota)"
                        note.path == current -> "✓ 🏠 ${note.title}\n${note.path}"
                        else -> "${note.title}\n${note.path}"
                    }
                    setTextColor(if (note?.path == current) ACCENT else TEXT)
                    textSize = 15f
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(
                            if (note?.path == current) {
                                Color.argb(31, 56, 189, 248)
                            } else Color.TRANSPARENT
                        )
                    }
                }
            }
        }
        listView.adapter = adapter
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                shown = listOf(null) + summaries.filter {
                    q.isEmpty() || it.title.lowercase().contains(q) ||
                        it.path.lowercase().contains(q) ||
                        it.tags.any { t -> t.lowercase().contains(q) }
                }
                adapter.notifyDataSetChanged()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val dialog = styledDialog(
            AlertDialog.Builder(this)
                .setTitle("🏠 Nota de inicio")
                .setView(box)
                .setNegativeButton("Cancelar", null)
        )
        listView.setOnItemClickListener { _, _, position, _ ->
            val chosen = shown.getOrNull(position)
            setHomeNote(chosen?.path)
            dialog.dismiss()
            toast(
                if (chosen == null) {
                    "Sin nota de inicio: la raíz será index o la primera nota."
                } else {
                    "«${chosen.title}» será la raíz del árbol."
                }
            )
            treeChain.clear()
            treeSelectedOrphan = null
            showSettings()
        }
    }

    // --------------------------------------------------------------- ajustes

    /** Ajustes como settings.html de la PWA: tarjeta «Configuración». */
    private fun showSettings() {
        screen = "settings"
        val cfg = config
        val layout = verticalLayout()
        val card = cardLayout()
        card.addView(cardHeader(
            "Configuración",
            "Configuración para el usuario ${cfg?.owner ?: "—"}"
        ))
        card.addView(TextView(this).apply {
            text = "Github Repo"
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(2), 0, dp(8))
        })
        card.addView(bodyText(
            "Usuario: ${cfg?.owner ?: "—"}\n" +
                "Repo: ${cfg?.repo ?: "—"}\n" +
                "Rama: ${cfg?.branch ?: "—"}\n" +
                "Carpeta de notas: ${cfg?.folder?.ifBlank { "(raíz)" } ?: "—"}\n" +
                "Notas en caché: ${db.count()}\n" +
                "Versión de la app: ${updateManager.currentVersionName}"
        ))
        // Nota inicial, como en la PWA, con buscador.
        card.addView(formLabel("Nota Inicial (raíz del árbol al desbloquear)"))
        val home = homeNotePath()
        val homeTitle = home?.let { db.summaryByPath(it)?.title }
        card.addView(bodyText(
            when {
                home != null && homeTitle != null -> "🏠 $homeTitle ($home)"
                home != null -> "🏠 $home (aún no sincronizada)"
                homeNoteConfigured() -> "Ninguna: la raíz es index o la primera nota."
                else -> "Sin configurar todavía."
            }
        ))
        if (!homeNoteConfigured() && cfg != null) {
            val suggested = NoteEditing.suggestHomeNote(
                runCatching { db.allSummaries().map { it.path } }
                    .getOrElse { emptyList() },
                cfg.folder
            )
            if (suggested != null) {
                val title = db.summaryByPath(suggested)?.title ?: suggested
                card.addView(alertText(
                    "Sugerida por su nombre: «$title» ($suggested). " +
                        "No se aplica hasta que tú la elijas.",
                    "info"
                ))
            }
        }
        card.addView(secondaryButton("🏠 Elegir nota de inicio…") {
            showHomeNoteChooser()
        })
        card.addView(formLabel("Dos columnas (lista y búsqueda)"))
        card.addView(bodyText(
            "Ahora: ${twoColumnModeLabel(twoColumnMode())}. Solo afecta a la " +
                "lista: la vista árbol siempre va a dos columnas 50/50. En " +
                "automático la lista usa dos columnas desde " +
                "${TWO_COLUMN_MIN_WIDTH_DP}dp de ancho (horizontal)."
        ))
        card.addView(secondaryButton("▦ Dos columnas: ${twoColumnModeLabel(twoColumnMode())}") {
            showTwoColumnChooser()
        })
        card.addView(primaryButton("⟳ Sincronizar ahora") {
            showMain()
            syncNotes(auto = false)
        })
        card.addView(secondaryButton("Cambiar repositorio o token") { showSetupForm(null) })
        card.addView(dangerButton("Borrar credenciales y caché") {
            styledDialog(AlertDialog.Builder(this)
                .setTitle("Borrar credenciales y caché")
                .setMessage(
                    "Se eliminarán el token guardado, las notas en caché y " +
                        "los borradores de este dispositivo. Tus notas en " +
                        "GitHub no se tocan."
                )
                .setPositiveButton("Borrar") { _, _ ->
                    store.clear()
                    db.clearAll()
                    clearAllDrafts()
                    config = null
                    token = null
                    currentPath = null
                    noteHistory.clear()
                    homeOpenedThisSession = false
                    showSetupForm(null)
                }
                .setNegativeButton("Cancelar", null))
        })
        val lastError = CrashLog.read(this)
        card.addView(formLabel("Último error"))
        card.addView(bodyText(
            if (lastError.isNullOrBlank()) {
                "Ninguno registrado."
            } else {
                "Registrado (puedes copiarlo y pasarlo para diagnosticar un cierre):"
            }
        ))
        if (!lastError.isNullOrBlank()) {
            card.addView(TextView(this).apply {
                text = lastError
                setTextColor(SOFT)
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(INPUT_BG)
                    setStroke(dp(1), BORDER)
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
            })
            card.addView(secondaryButton("Copiar último error") {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                    as? ClipboardManager
                clipboard?.setPrimaryClip(
                    ClipData.newPlainText("Org Notes: último error", lastError)
                )
                toast("Último error copiado.")
            })
            card.addView(secondaryButton("Borrar último error") {
                CrashLog.clear(this)
                showSettings()
            })
        }
        layout.addView(card)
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

    /**
     * Abre una nota en el lector: dentro del lector si ya estamos ahí, en la
     * columna derecha de la lista si hay dos, o a pantalla completa desde
     * el árbol (atrás regresa al árbol en el mismo estado).
     */
    private fun openNote(path: String, pushHistory: Boolean = true) {
        if (db.summaryByPath(path) == null) {
            toast("Nota no encontrada en la caché: $path")
            return
        }
        if (pushHistory && noteHistory.lastOrNull() != path) noteHistory.add(path)
        currentPath = path
        when {
            screen == "reader" && readerContainer != null ->
                renderReaderInto(readerContainer!!, path)
            mainView == "list" && screen == "main" && isTwoColumn() &&
                readerContainer != null -> {
                renderReaderInto(readerContainer!!, path)
                notesAdapter?.notifyDataSetChanged()
                scrollListTo(path)
            }
            mainView == "list" -> showMain()
            else -> showReader(path)
        }
    }

    /**
     * Lector como note_view.html de la PWA: barra de nota compartida con el editor (icono flat, título
     * (ruta), lápiz editar en acento, info▾ detalles), cajón de detalles
     * #111a28 (fecha, ID, etiquetas, eliminar, nota de inicio), contenido
     * .org-content sin caja exterior y panel de backlinks .backlinks-container.
     * Nunca debe cerrar la app.
     */

    /** Barra de nota compartida por lector y editor: idéntica en ambas
     *  vistas (ancho entero, misma altura, fondo, borde inferior y
     *  botones en las mismas posiciones) para que al cambiar de vista
     *  no salte. Iconos flat monocromos; el hueco del indicador de
     *  cambios existe en las dos vistas (invisible en el lector). */
    private class NoteBar(
        val root: LinearLayout,
        val statusDot: View
    )

    private fun buildNoteBar(
        title: String,
        path: String,
        isHome: Boolean,
        primaryIcon: FlatIcon,
        primaryDescription: String,
        primaryAction: () -> Unit,
        toggleIcon: FlatIcon,
        toggleDescription: String,
        drawer: LinearLayout
    ): NoteBar {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(SURFACE)
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        val mainRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(46))
        }
        mainRow.addView(android.widget.ImageView(this).apply {
            setImageDrawable(FlatIconDrawable(FlatIcon.NOTE, SECONDARY, dp(20)))
            contentDescription = null
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                rightMargin = dp(7)
            }
        })
        mainRow.addView(TextView(this).apply {
            text = title + if (isHome) "  \u2302" else ""
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                rightMargin = dp(7)
            }
        })
        mainRow.addView(TextView(this).apply {
            text = "($path)"
            setTextColor(MUTED)
            textSize = 12f
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        val statusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#f59e0b"))
            }
            visibility = View.INVISIBLE
            contentDescription = "Cambios sin guardar"
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                leftMargin = dp(6)
                rightMargin = dp(2)
            }
        }
        mainRow.addView(statusDot)
        mainRow.addView(FlatIconButton(this, primaryIcon, Color.WHITE).apply {
            contentDescription = primaryDescription
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(ACCENT)
            }
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(34)).apply {
                leftMargin = dp(6)
            }
            setOnClickListener { primaryAction() }
        })
        val toggle = FlatIconButton(this, toggleIcon, TEXT, withChevron = true).apply {
            contentDescription = toggleDescription
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(TERTIARY)
                setStroke(dp(1), BORDER)
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(34)).apply {
                leftMargin = dp(6)
            }
        }
        toggle.setOnClickListener {
            val open = drawer.visibility != View.VISIBLE
            drawer.visibility = if (open) View.VISIBLE else View.GONE
            toggle.expanded = open
        }
        mainRow.addView(toggle)
        bar.addView(mainRow, LinearLayout.LayoutParams(MATCH, dp(46)))
        bar.addView(drawer, LinearLayout.LayoutParams(MATCH, WRAP))
        bar.addView(View(this).apply {
            setBackgroundColor(BORDER)
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(1))
        })
        return NoteBar(bar, statusDot)
    }

    private fun renderReaderInto(container: LinearLayout, path: String) {
        container.removeAllViews()
        // Sin padding lateral: la barra de nota va de borde a borde.
        container.setPadding(0, 0, 0, dp(20))
        val note = runCatching { db.noteByPath(path) }.getOrElse { e ->
            CrashLog.record(this, "leer nota $path", e)
            null
        }
        if (note == null) {
            container.addView(alertText("No se pudo leer la nota de la caché: $path", "error"),
                LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(12)
                })
            return
        }
        val isHome = homeNotePath() == path
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(DRAWER_BG)
            setPadding(dp(14), dp(10), dp(14), dp(12))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        // --- cajón de detalles
        val date = Regex("""(?im)^#\+date:\s*<?([0-9]{4}-[0-9]{2}-[0-9]{2})""")
            .find(note.content)?.groupValues?.get(1)
        if (date != null) {
            details.addView(bodyText("📅 $date"))
        }
        if (!note.noteId.isNullOrBlank()) {
            details.addView(TextView(this).apply {
                text = "ID: ${note.noteId}"
                setTextColor(Color.parseColor("#93c5fd"))
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setPadding(0, dp(2), 0, dp(6))
            })
        }
        if (note.tags.isNotEmpty()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                layoutParams = FrameLayout.LayoutParams(WRAP, WRAP)
            }
            for (tag in note.tags.take(8)) {
                row.addView(tagFilterChip("#$tag", selectedTag == tag) {
                    selectedTag = if (selectedTag == tag) null else tag
                    if (mainView == "list" && isTwoColumn() && screen == "main") {
                        refreshList()
                    } else {
                        mainView = "list"
                        currentPath = null
                        noteHistory.clear()
                        showMain()
                    }
                })
            }
            details.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(0, dp(6), 0, 0)
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        actions.addView(smallButton(
            if (isHome) "🏠 Nota de inicio" else "🏠 Usar como nota de inicio"
        ) {
            setHomeNote(path)
            treeChain.clear()
            treeSelectedOrphan = null
            toast("«${note.title}» será la raíz del árbol.")
            renderReaderInto(container, path)
            notesAdapter?.notifyDataSetChanged()
        })
        actions.addView(smallButton("🗑️ Eliminar", danger = true) {
            confirmDeleteNote(note)
        })
        details.addView(actions, LinearLayout.LayoutParams(MATCH, WRAP))
        val bar = buildNoteBar(
            title = note.title, path = note.path, isHome = isHome,
            primaryIcon = FlatIcon.PENCIL, primaryDescription = "Editar nota",
            primaryAction = { openEditor(path) },
            toggleIcon = FlatIcon.INFO, toggleDescription = "Detalles de la nota",
            drawer = details
        ).root.apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(10)
            }
        }
        container.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))
        // Contenido con el padding lateral que antes ponía el contenedor;
        // la barra de arriba queda a ancho entero, de borde a borde.
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(16), 0, dp(16), 0)
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        container.addView(body, LinearLayout.LayoutParams(MATCH, WRAP))

        if (note.contentTruncated) {
            body.addView(alertText(
                "⚠️ Nota muy grande: se muestran los primeros " +
                    "${NotesDb.MAX_CONTENT_CHARS / 1000} 000 caracteres y no se " +
                    "puede editar desde la app para no perder el resto.",
                "error"
            ))
        }
        val segments = try {
            OrgRenderer.render(note.content)
        } catch (e: Exception) {
            CrashLog.record(this, "renderizar nota $path", e)
            listOf(OrgSegment(OrgRenderer.plainFallback(note.content).take(50_000)))
        } catch (e: OutOfMemoryError) {
            CrashLog.record(this, "renderizar nota $path (memoria)", e)
            listOf(OrgSegment(OrgRenderer.plainFallback(note.content).take(20_000)))
        }
        addOrgContentViews(body, note, segments)
        // --- .backlinks-container
        val backlinks = runCatching { db.backlinks(note) }.getOrElse { e ->
            CrashLog.record(this, "backlinks de $path", e)
            emptyList()
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedSurface()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                // Hueco claro respecto al final de la nota y respiro
                // inferior para no quedar pegado al borde al hacer scroll.
                topMargin = dp(28)
                bottomMargin = dp(24)
            }
        }
        panel.addView(TextView(this).apply {
            text = "🔗 Notas que enlazan aquí (${backlinks.size} Backlinks)"
            setTextColor(Color.parseColor("#d8b4fe"))
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(10))
        })
        if (backlinks.isEmpty()) {
            panel.addView(bodyText(
                "Ninguna otra nota enlaza actualmente a este nodo mediante " +
                    "su ID de Org-Roam."
            ))
        } else {
            for (backlink in backlinks.take(MAX_BACKLINKS_SHOWN)) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(BG)
                        setStroke(dp(1), BORDER)
                    }
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                        bottomMargin = dp(8)
                    }
                    setOnClickListener { openNote(backlink.path) }
                }
                card.addView(TextView(this).apply {
                    text = backlink.title
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    setTypeface(typeface, Typeface.BOLD)
                })
                card.addView(TextView(this).apply {
                    text = "📄 ${backlink.path}"
                    setTextColor(MUTED)
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setPadding(0, dp(2), 0, dp(2))
                })
                if (backlink.tags.isNotEmpty()) {
                    card.addView(tagsRow(backlink.tags.map { "#$it" }))
                }
                panel.addView(card)
            }
            if (backlinks.size > MAX_BACKLINKS_SHOWN) {
                panel.addView(bodyText(
                    "…y ${backlinks.size - MAX_BACKLINKS_SHOWN} backlinks más."
                ))
            }
        }
        // Sin pasar LayoutParams: hacerlo sustituía los del panel y se
        // perdían sus márgenes (el hueco superior nunca se aplicaba).
        body.addView(panel)
    }

    private fun goBack() {
        when {
            noteHistory.size > 1 -> {
                noteHistory.removeAt(noteHistory.lastIndex)
                openNote(noteHistory.last(), pushHistory = false)
            }
            screen == "reader" -> {
                noteHistory.clear()
                currentPath = null
                showMain()
            }
            currentPath != null && mainView == "list" && !isTwoColumn() -> {
                noteHistory.clear()
                currentPath = null
                showMain()
            }
            currentPath != null && mainView == "list" && isTwoColumn() -> {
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

    /** Atrás en el árbol: primero la huérfana, luego recorta la cadena. */
    private fun treeBack(): Boolean = when {
        treeSelectedOrphan != null -> {
            treeSelectedOrphan = null
            showTree()
            true
        }
        treeChain.size > 1 -> {
            treeChain.removeAt(treeChain.lastIndex)
            showTree()
            true
        }
        else -> false
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen == "editor") {
            confirmLeaveEditor { leaveEditorToReader() }
        } else if (screen == "new") {
            showMain()
        } else if (screen == "tree") {
            if (!treeBack()) super.onBackPressed()
        } else if ((screen == "main" || screen == "reader") &&
            (noteHistory.isNotEmpty() || currentPath != null)
        ) {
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

    /**
     * Renderiza Org a spans a partir de los segmentos puros de OrgRenderer
     * (probados en JVM). Antes la lógica vivía aquí y leía groupValues[4]
     * de una regex de lista de 3 grupos: toda nota con lista caía al
     * fallback en crudo.
     */
    private fun renderOrg(note: Note, segments: List<OrgSegment>): CharSequence {
        spanBudget = MAX_SPANS
        val out = SpannableStringBuilder()
        for (segment in segments) {
            val start = out.length
            if (segment.style == OrgStyle.CODE_INLINE) {
                out.append("\u2009").append(segment.text).append("\u2009")
            } else {
                out.append(segment.text)
            }
            val end = out.length
            if (start >= end) continue
            if (segment.headingLevel > 0) {
                val (size, color) = when (segment.headingLevel) {
                    1 -> 1.5f to ACCENT
                    2 -> 1.3f to Color.parseColor("#93c5fd")
                    3 -> 1.15f to SECONDARY
                    else -> 1.05f to MUTED
                }
                safeSpan(out, RelativeSizeSpan(size), start, end)
                safeSpan(out, StyleSpan(Typeface.BOLD), start, end)
                safeSpan(out, ForegroundColorSpan(color), start, end)
            }
            when (segment.style) {
                OrgStyle.PLAIN -> Unit
                OrgStyle.HEADING1, OrgStyle.HEADING2,
                OrgStyle.HEADING3, OrgStyle.HEADING4 -> {
                    val (size, color) = when (segment.style) {
                        OrgStyle.HEADING1 -> 1.5f to ACCENT
                        OrgStyle.HEADING2 -> 1.3f to Color.parseColor("#93c5fd")
                        OrgStyle.HEADING3 -> 1.15f to SECONDARY
                        else -> 1.05f to MUTED
                    }
                    safeSpan(out, RelativeSizeSpan(size), start, end)
                    safeSpan(out, StyleSpan(Typeface.BOLD), start, end)
                    safeSpan(out, ForegroundColorSpan(color), start, end)
                }
                OrgStyle.BOLD ->
                    safeSpan(out, StyleSpan(Typeface.BOLD), start, end)
                OrgStyle.ITALIC ->
                    safeSpan(out, StyleSpan(Typeface.ITALIC), start, end)
                OrgStyle.UNDERLINE ->
                    safeSpan(out, UnderlineSpan(), start, end)
                OrgStyle.CODE_INLINE -> {
                    // .org-content code: rosa mono sobre #0b1120; los
                    // espacios finos imitan el padding de la píldora sin
                    // impedir que un código largo parta de línea.
                    safeSpan(
                        out, ForegroundColorSpan(Color.parseColor("#f472b6")),
                        start, end
                    )
                    safeSpan(out, TypefaceSpan("monospace"), start, end)
                    safeSpan(out, BackgroundColorSpan(CODE_BG), start, end)
                    safeSpan(out, RelativeSizeSpan(0.92f), start, end)
                }
                OrgStyle.BLOCK, OrgStyle.TABLE -> {
                    safeSpan(out, TypefaceSpan("monospace"), start, end)
                    safeSpan(
                        out, ForegroundColorSpan(Color.parseColor("#f472b6")),
                        start, end
                    )
                    safeSpan(out, BackgroundColorSpan(CODE_BG), start, end)
                    safeSpan(out, RelativeSizeSpan(0.9f), start, end)
                }
                OrgStyle.QUOTE -> {
                    safeSpan(out, StyleSpan(Typeface.ITALIC), start, end)
                    safeSpan(out, ForegroundColorSpan(SOFT), start, end)
                    safeSpan(
                        out,
                        BackgroundColorSpan(Color.argb(13, 56, 189, 248)),
                        start, end
                    )
                }
                OrgStyle.TAG -> {
                    // .tag-pill en línea (etiquetas de lista, p. ej. :code:).
                    safeSpan(out, ForegroundColorSpan(ACCENT), start, end)
                    safeSpan(
                        out,
                        BackgroundColorSpan(Color.argb(31, 56, 189, 248)),
                        start, end
                    )
                    safeSpan(out, RelativeSizeSpan(0.85f), start, end)
                }
                OrgStyle.TOC -> Unit
                OrgStyle.LINK_ROAM, OrgStyle.LINK_WEB, OrgStyle.LINK_WEB_EXT -> {
                    val target = segment.linkTarget ?: continue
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
                    safeSpan(out, span, start, end)
                    if (segment.style == OrgStyle.LINK_ROAM) {
                        safeSpan(
                            out,
                            ForegroundColorSpan(Color.parseColor("#d8b4fe")),
                            start, end
                        )
                        safeSpan(
                            out,
                            BackgroundColorSpan(Color.argb(31, 168, 85, 247)),
                            start, end
                        )
                    } else {
                        safeSpan(out, ForegroundColorSpan(ACCENT), start, end)
                        if (segment.style == OrgStyle.LINK_WEB_EXT) {
                            // .ext-icon: ↗ pequeño y tenue, sin subrayar.
                            safeSpan(out, RelativeSizeSpan(0.75f), start, end)
                        } else {
                            safeSpan(out, UnderlineSpan(), start, end)
                        }
                    }
                }
            }
        }
        return out
    }

    /**
     * .org-content por bloques: caja TOC, encabezados (con separador en
     * nivel 1 y píldoras de etiquetas debajo) y texto corrido. Las anclas
     * del TOC hacen scroll hasta su encabezado.
     */
    private fun addOrgContentViews(
        container: LinearLayout, note: Note, segments: List<OrgSegment>
    ) {
        val anchors = mutableMapOf<Int, View>()
        var firstBlock = true
        var i = 0
        fun textView(segs: List<OrgSegment>): TextView = TextView(this).apply {
            text = renderOrg(note, segs)
            setTextColor(BODY)
            textSize = 15f
            setLineSpacing(0f, 1.55f)
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        while (i < segments.size) {
            val seg = segments[i]
            when {
                seg.style == OrgStyle.TOC -> {
                    container.addView(tocBox(seg.tocEntries, container, anchors))
                    firstBlock = false
                    i++
                }
                seg.style == OrgStyle.BLOCK -> {
                    container.addView(codeBlockBox(seg))
                    firstBlock = false
                    i++
                }
                seg.style == OrgStyle.QUOTE -> {
                    container.addView(quoteBox(note, seg))
                    firstBlock = false
                    i++
                }
                seg.style == OrgStyle.TABLE -> {
                    container.addView(tableBox(seg))
                    firstBlock = false
                    i++
                }
                seg.headingLevel > 0 -> {
                    // Un encabezado por vista: el primer segmento de cada
                    // encabezado lleva anchorIndex >= 0 y los demás -1.
                    // Agrupar todos los headingLevel > 0 seguidos pegaba
                    // encabezados consecutivos sin línea en blanco en la
                    // misma línea («(Firebase)1.1. Creación…», v0.5.0).
                    val group = mutableListOf<OrgSegment>()
                    while (i < segments.size && segments[i].headingLevel > 0 &&
                        (group.isEmpty() || segments[i].anchorIndex < 0)
                    ) {
                        group.add(segments[i])
                        i++
                    }
                    val level = seg.headingLevel
                    val headingView = textView(
                        group.map { it.copy(text = it.text.trimEnd('\n')) }
                            .filter { it.text.isNotEmpty() }
                    )
                    headingView.layoutParams =
                        LinearLayout.LayoutParams(MATCH, WRAP).apply {
                            topMargin = if (firstBlock) dp(2) else dp(20)
                            // Separación tras el encabezado aunque el
                            // siguiente bloque (texto, lista, código, TOC,
                            // otro encabezado) no lleve línea en blanco;
                            // los saltos del grupo siguiente se recortan,
                            // así que no se duplica si la hay. En nivel 1
                            // la línea separadora ya aporta su margen.
                            bottomMargin = if (level == 1) dp(4) else dp(8)
                        }
                    if (seg.anchorIndex >= 0) anchors[seg.anchorIndex] = headingView
                    container.addView(headingView)
                    if (seg.tags.isNotEmpty()) {
                        container.addView(tagPillsRow(seg.tags))
                    }
                    if (level == 1) {
                        // .org-h1: línea separadora inferior fina.
                        container.addView(View(this).apply {
                            setBackgroundColor(BORDER)
                            layoutParams = LinearLayout.LayoutParams(MATCH, dp(1)).apply {
                                topMargin = dp(2)
                                bottomMargin = dp(8)
                            }
                        })
                    }
                    firstBlock = false
                }
                else -> {
                    val group = mutableListOf<OrgSegment>()
                    while (i < segments.size &&
                        segments[i].headingLevel == 0 &&
                        segments[i].style != OrgStyle.TOC &&
                        segments[i].style != OrgStyle.BLOCK &&
                        segments[i].style != OrgStyle.QUOTE &&
                        segments[i].style != OrgStyle.TABLE
                    ) {
                        group.add(segments[i])
                        i++
                    }
                    // Recorta saltos de línea sobrantes entre bloques.
                    val trimmedGroup = group.mapIndexed { idx, s ->
                        var t = s.text
                        if (idx == 0) t = t.trimStart('\n')
                        if (idx == group.lastIndex) t = t.trimEnd('\n')
                        s.copy(text = t)
                    }.filter { it.text.isNotEmpty() }
                    if (trimmedGroup.isNotEmpty()) {
                        container.addView(textView(trimmedGroup))
                        firstBlock = false
                    }
                }
            }
        }
    }

    /** .org-toc: caja superficie con borde izquierdo acento grueso. */
    private fun tocBox(
        entries: List<TocEntry>,
        container: LinearLayout,
        anchors: Map<Int, View>
    ): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(SURFACE)
                setStroke(dp(1), BORDER)
            }
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(4)
                bottomMargin = dp(16)
            }
        }
        box.addView(View(this).apply {
            setBackgroundColor(ACCENT)
            layoutParams = LinearLayout.LayoutParams(dp(3), MATCH)
        })
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        }
        inner.addView(TextView(this).apply {
            text = "📑 TABLA DE CONTENIDOS"
            setTextColor(ACCENT)
            textSize = 13f
            letterSpacing = 0.04f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        })
        val minLevel = entries.minOfOrNull { it.level } ?: 1
        for (entry in entries) {
            val depth = (entry.level - minLevel).coerceIn(0, 5)
            inner.addView(TextView(this).apply {
                text = entry.title
                setTextColor(SOFT)
                textSize = 14f
                if (depth == 0) setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(16 * depth), dp(3), 0, dp(3))
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
                setOnClickListener {
                    val target = anchors[entry.anchorIndex] ?: return@setOnClickListener
                    var parent = container.parent
                    while (parent != null && parent !is ScrollView) {
                        parent = parent.parent
                    }
                    val scroll = parent as? ScrollView ?: return@setOnClickListener
                    scroll.post {
                        // Posición acumulada hasta el hijo del ScrollView
                        // (el contenido vive en un contenedor con padding).
                        var y = target.top
                        var p = target.parent
                        while (p != null && p !is ScrollView) {
                            y += (p as View).top
                            p = p.parent
                        }
                        scroll.smoothScrollTo(0, maxOf(0, y - dp(8)))
                    }
                }
            })
        }
        box.addView(inner)
        return box
    }

    /**
     * .code-block-wrapper de la PWA: caja #0b1120 con cabecera superficie
     * (lenguaje en mayúsculas + botón Copiar) y cuerpo monoespaciado rosa
     * con scroll horizontal propio, sin wrap.
     */
    private fun codeBlockBox(seg: OrgSegment): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(CODE_BG)
                setStroke(dp(1), BORDER)
            }
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(10)
                bottomMargin = dp(14)
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(SURFACE)
            setPadding(dp(14), dp(5), dp(8), dp(5))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        header.addView(TextView(this).apply {
            text = seg.blockLabel ?: "TEXT"
            setTextColor(SECONDARY)
            textSize = 12f
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.05f
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        header.addView(TextView(this).apply {
            text = "Copiar"
            setTextColor(SECONDARY)
            textSize = 12f
            background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(TERTIARY)
                setStroke(dp(1), BORDER)
            }
            setPadding(dp(10), dp(3), dp(10), dp(3))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP)
            setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                    as? ClipboardManager
                clipboard?.setPrimaryClip(
                    ClipData.newPlainText("Org Notes: código", seg.text)
                )
                text = "Copiado!"
                postDelayed({ text = "Copiar" }, 2000)
            }
        })
        box.addView(header)
        box.addView(View(this).apply {
            setBackgroundColor(BORDER)
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(1))
        })
        val code = TextView(this).apply {
            text = seg.text
            setTextColor(Color.parseColor("#f472b6"))
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.45f)
            setHorizontallyScrolling(true)
            setTextIsSelectable(true)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP)
        }
        box.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            addView(code)
        })
        return box
    }

    /** blockquote de la PWA: borde izquierdo acento, fondo tenue, cursiva. */
    private fun quoteBox(note: Note, seg: OrgSegment): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.argb(13, 56, 189, 248))
            }
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(10)
                bottomMargin = dp(14)
            }
        }
        box.addView(View(this).apply {
            setBackgroundColor(ACCENT)
            layoutParams = LinearLayout.LayoutParams(dp(4), MATCH)
        })
        val segs = seg.text.lines().flatMapIndexed { idx, line ->
            val inlineSegs = OrgRenderer.inline(line)
            if (idx == 0) inlineSegs
            else listOf(OrgSegment("\n")) + inlineSegs
        }
        box.addView(TextView(this).apply {
            text = renderOrg(note, segs)
            setTextColor(SOFT)
            textSize = 15f
            setTypeface(typeface, Typeface.ITALIC)
            setLineSpacing(0f, 1.55f)
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        })
        return box
    }

    /** Tabla Org: monoespaciada con scroll horizontal si no cabe. */
    private fun tableBox(seg: OrgSegment): HorizontalScrollView =
        HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(CODE_BG)
                setStroke(dp(1), BORDER)
            }
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(10)
                bottomMargin = dp(14)
            }
            addView(TextView(this@MainActivity).apply {
                text = seg.text
                setTextColor(SOFT)
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setLineSpacing(0f, 1.45f)
                setHorizontallyScrolling(true)
                setTextIsSelectable(true)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(WRAP, WRAP)
            })
        }

    /** .tag-pill de la PWA bajo un encabezado: #etiqueta en píldora. */
    private fun tagPillsRow(tags: List<String>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(2)
                bottomMargin = dp(6)
            }
            for (tag in tags) {
                addView(TextView(this@MainActivity).apply {
                    text = "#$tag"
                    setTextColor(ACCENT)
                    textSize = 12f
                    background = pillDrawable(
                        Color.argb(31, 56, 189, 248),
                        Color.argb(64, 56, 189, 248)
                    )
                    setPadding(dp(9), dp(2), dp(9), dp(2))
                    layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                        rightMargin = dp(6)
                    }
                })
            }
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

    // ------------------------------------------------- edición (fase 2)

    private fun draftPrefs() =
        getSharedPreferences(PREFS_DRAFTS, Context.MODE_PRIVATE)

    private fun draftKey(path: String): String =
        (config?.let { "${it.owner}/${it.repo}@${it.branch}" } ?: "") + "|" + path

    private fun saveDraft(path: String, text: String, baseSha: String) {
        draftPrefs().edit()
            .putString(draftKey(path), text)
            .putString(draftKey(path) + "::sha", baseSha)
            .apply()
    }

    private fun loadDraft(path: String): Pair<String, String>? {
        val text = draftPrefs().getString(draftKey(path), null) ?: return null
        val sha = draftPrefs().getString(draftKey(path) + "::sha", "") ?: ""
        return text to sha
    }

    private fun clearDraft(path: String) {
        draftPrefs().edit()
            .remove(draftKey(path))
            .remove(draftKey(path) + "::sha")
            .apply()
    }

    private fun clearAllDrafts() {
        draftPrefs().edit().clear().apply()
    }

    private fun editorDirty(): Boolean {
        val field = editorField ?: return false
        return screen == "editor" &&
            NoteEditing.isDirty(editorOriginal, field.text.toString())
    }

    override fun onPause() {
        super.onPause()
        // Borrador persistente: si la app muere editando, no se pierde texto.
        val path = editingPath
        val field = editorField
        if (screen == "editor" && path != null && field != null && editorDirty()) {
            saveDraft(path, field.text.toString(), editorBaseSha)
        }
    }

    /** Abre el editor de una nota, ofreciendo recuperar un borrador previo. */
    private fun openEditor(path: String) {
        if (token == null) {
            toast("Desbloquea primero con tu huella.")
            return
        }
        val note = runCatching { db.noteByPath(path) }.getOrNull()
        if (note == null) {
            toast("Nota no encontrada en la caché: $path")
            return
        }
        if (note.contentTruncated) {
            styledDialog(
                AlertDialog.Builder(this)
                    .setTitle("Nota demasiado grande para editar aquí")
                    .setMessage(
                        "Esta nota supera los ${NotesDb.MAX_CONTENT_CHARS / 1000} 000 " +
                            "caracteres que la app carga para leerla. Editar una " +
                            "versión recortada perdería el resto al guardar, así " +
                            "que la edición está bloqueada en la app. Edítala " +
                            "desde Emacs o la web de GitHub."
                    )
                    .setPositiveButton("Entendido", null)
            )
            return
        }
        val draft = loadDraft(path)
        if (draft != null && draft.first != note.content) {
            styledDialog(
                AlertDialog.Builder(this)
                    .setTitle("Borrador sin guardar")
                    .setMessage(
                        "Hay un borrador local de «${note.title}» que no llegó " +
                            "a guardarse en GitHub. ¿Quieres recuperarlo?"
                    )
                    .setPositiveButton("Recuperar borrador") { _, _ ->
                        showEditor(path, note.title, draft.first, note.content, draft.second.ifBlank { note.sha })
                    }
                    .setNegativeButton("Descartar borrador") { _, _ ->
                        clearDraft(path)
                        showEditor(path, note.title, note.content, note.content, note.sha)
                    }
                    .setNeutralButton("Cancelar", null)
            )
        } else {
            showEditor(path, note.title, note.content, note.content, note.sha)
        }
    }

    /**
     * Editor como note_edit.html: misma barra que el lector (título (ruta),
     * guardar en acento, herramientas▾), cajón con la toolbar de la
     * PWA y área monoespaciada a todo el ancho/alto, sin cuadro exterior.
     */
    private fun showEditor(
        path: String, title: String, initialText: String,
        originalText: String, baseSha: String
    ) {
        screen = "editor"
        editingPath = path
        editorOriginal = originalText
        editorBaseSha = baseSha
        editorTitle = title
        editorSaving = false

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(BG)
            layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
        }

        // Misma barra que el lector: guardar + herramientas.
        val toolsDrawer = buildEditorToolbar()
        toolsDrawer.visibility = View.GONE
        val noteBar = buildNoteBar(
            title = title, path = path, isHome = homeNotePath() == path,
            primaryIcon = FlatIcon.SAVE,
            primaryDescription = "Guardar cambios en GitHub",
            primaryAction = { saveEditor() },
            toggleIcon = FlatIcon.WRENCH,
            toggleDescription = "Herramientas de edición",
            drawer = toolsDrawer
        )
        editorStatus = noteBar.statusDot
        content.addView(noteBar.root, LinearLayout.LayoutParams(MATCH, WRAP))

        // Texto a pantalla completa: sin cuadro, borde ni márgenes
        // exteriores, para aprovechar todo el espacio disponible.
        editorField = EditText(this).apply {
            setText(initialText)
            setTextColor(TEXT)
            setHintTextColor(MUTED)
            hint = "Escribe tu nota en Org…"
            // Letra algo menor y sin ajuste de línea: cada línea
            // original ocupa una sola línea, con scroll horizontal
            // (el cursor se sigue al escribir líneas largas).
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.5f)
            setHorizontallyScrolling(true)
            isHorizontalScrollBarEnabled = true
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setBackgroundColor(INPUT_BG)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    updateEditorStatus()
                    val current = s?.toString().orEmpty()
                    if (NoteEditing.isDirty(editorOriginal, current)) {
                        saveDraft(path, current, editorBaseSha)
                    } else {
                        clearDraft(path)
                    }
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        content.addView(editorField, LinearLayout.LayoutParams(MATCH, 0, 1f))
        framedScreen(appHeader(), content)
        updateEditorStatus()
        editorField?.post {
            editorField?.requestFocus()
            val len = editorField?.text?.length ?: 0
            editorField?.setSelection(len.coerceAtMost(initialText.length))
        }
    }

    private fun updateEditorStatus() {
        val dirty = editorSaving || editorDirty()
        editorStatus?.visibility = if (dirty) View.VISIBLE else View.INVISIBLE
        editorStatus?.contentDescription =
            if (editorSaving) "Guardando…" else "Cambios sin guardar"
    }

    /** Toolbar de la PWA en dos filas, sobre cajón #111a28. */
    private fun buildEditorToolbar(): LinearLayout {
        val drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(DRAWER_BG)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        fun toolRow(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(WRAP, WRAP)
        }
        fun tool(label: String, roam: Boolean = false, icon: FlatIcon? = null, action: () -> Unit): Button =
            Button(this).apply {
                text = label
                textSize = 13f
                isAllCaps = false
                minWidth = 0
                minHeight = 0
                if (roam) {
                    setTextColor(Color.parseColor("#d8b4fe"))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(Color.argb(31, 168, 85, 247))
                        setStroke(dp(1), Color.argb(102, 168, 85, 247))
                    }
                } else {
                    setTextColor(TEXT)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(Color.TRANSPARENT)
                        setStroke(dp(1), Color.TRANSPARENT)
                    }
                }
                if (icon != null) {
                    val tint = if (roam) Color.parseColor("#d8b4fe") else TEXT
                    setCompoundDrawablesWithIntrinsicBounds(
                        FlatIconDrawable(icon, tint, dp(19)), null, null, null
                    )
                    compoundDrawablePadding = dp(5)
                }
                setPadding(dp(9), dp(6), dp(9), dp(6))
                layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    rightMargin = dp(2)
                }
                setOnClickListener { action() }
            }
        fun sep(): TextView = TextView(this).apply {
            text = "|"
            setTextColor(BORDER)
            setPadding(dp(4), 0, dp(4), 0)
        }
        val row1 = toolRow()
        row1.addView(tool("* H1") { applyEdit { t, s, _ -> NoteEditing.insertHeading(t, s, 1) } })
        row1.addView(tool("** H2") { applyEdit { t, s, _ -> NoteEditing.insertHeading(t, s, 2) } })
        row1.addView(tool("*** H3") { applyEdit { t, s, _ -> NoteEditing.insertHeading(t, s, 3) } })
        row1.addView(sep())
        row1.addView(tool("B") { applyEdit { t, s, e -> NoteEditing.wrapFormat(t, s, e, "*") } })
        row1.addView(tool("I") { applyEdit { t, s, e -> NoteEditing.wrapFormat(t, s, e, "/") } })
        row1.addView(tool("~C~") { applyEdit { t, s, e -> NoteEditing.wrapFormat(t, s, e, "~") } })
        row1.addView(sep())
        row1.addView(tool("TOC", icon = FlatIcon.TOC) { applyEdit { t, s, _ -> NoteEditing.insertToc(t, s) } })
        drawer.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row1)
        })
        val row2 = toolRow()
        row2.addView(tool("Código", icon = FlatIcon.CODE) { applyEdit { t, s, _ -> NoteEditing.insertCodeBlock(t, s) } })
        row2.addView(tool("Tarea", icon = FlatIcon.TASK) { applyEdit { t, s, _ -> NoteEditing.insertTask(t, s) } })
        row2.addView(tool("Web", icon = FlatIcon.GLOBE) { showWebLinkDialog() })
        row2.addView(tool("Nota Org", roam = true, icon = FlatIcon.LINK) { showLinkPicker() })
        drawer.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row2)
        })
        return drawer
    }

    private fun applyEdit(
        transform: (text: String, selStart: Int, selEnd: Int) -> NoteEditing.EditResult
    ) {
        val field = editorField ?: return
        val result = runCatching {
            transform(
                field.text.toString(),
                field.selectionStart.coerceAtLeast(0),
                field.selectionEnd.coerceAtLeast(0)
            )
        }.getOrElse { e ->
            CrashLog.record(this, "herramienta de edición", e)
            return
        }
        field.setText(result.text)
        field.setSelection(result.cursor.coerceIn(0, result.text.length))
        field.requestFocus()
    }

    /** Selector de nota para insertar [[id:…][título]], como el modal PWA. */
    private fun showLinkPicker() {
        val summaries = runCatching { db.allSummaries() }.getOrElse { emptyList() }
            .filter { !it.noteId.isNullOrBlank() && it.path != editingPath }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(6))
        }
        val search = field("Escribe para buscar por título o etiqueta…", null)
        box.addView(search)
        val listView = ListView(this).apply { divider = null }
        box.addView(listView, LinearLayout.LayoutParams(MATCH, dp(340)))
        var shown = summaries
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = shown.size
            override fun getItem(position: Int): NoteSummary = shown[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val note = shown[position]
                return TextView(this@MainActivity).apply {
                    text = "🔗 ${note.title}\n${note.path}"
                    setTextColor(TEXT)
                    textSize = 15f
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                }
            }
        }
        listView.adapter = adapter
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                shown = summaries.filter {
                    q.isEmpty() || it.title.lowercase().contains(q) ||
                        it.tags.any { t -> t.lowercase().contains(q) }
                }
                adapter.notifyDataSetChanged()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val dialog = styledDialog(
            AlertDialog.Builder(this)
                .setTitle("🔗 Insertar Enlace a Nota Org-Roam")
                .setView(box)
                .setNegativeButton("Cerrar", null)
        )
        listView.setOnItemClickListener { _, _, position, _ ->
            val chosen = shown.getOrNull(position) ?: return@setOnItemClickListener
            val id = chosen.noteId ?: return@setOnItemClickListener
            dialog.dismiss()
            applyEdit { t, s, _ -> NoteEditing.insertOrgLink(t, s, id, chosen.title) }
        }
    }

    private fun showWebLinkDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(6))
        }
        box.addView(formLabel("Dirección URL *"))
        val urlField = field("https://ejemplo.com", null)
        box.addView(urlField)
        box.addView(formLabel("Texto visible del enlace"))
        val labelField = field("Ej: Documentación oficial", null)
        box.addView(labelField)
        styledDialog(
            AlertDialog.Builder(this)
                .setTitle("🌐 Insertar Enlace Web")
                .setView(box)
                .setPositiveButton("Insertar Enlace") { _, _ ->
                    val url = urlField.text.toString().trim()
                    if (url.isBlank()) {
                        toast("Introduce una dirección URL.")
                    } else {
                        applyEdit { t, s, _ ->
                            NoteEditing.insertWebLink(
                                t, s, url, labelField.text.toString()
                            )
                        }
                    }
                }
                .setNegativeButton("Cancelar", null)
        )
    }

    /**
     * Guarda en GitHub con el SHA base. Conflicto (409/422): diálogo con
     * recargar remota / sobrescribir / seguir editando. Sin conexión: el
     * borrador queda guardado localmente y se puede reintentar.
     */
    private fun saveEditor(overwrite: Boolean = false) {
        val cfg = config ?: return
        val tok = token ?: return
        val path = editingPath ?: return
        val field = editorField ?: return
        if (editorSaving) return
        val content = field.text.toString()
        editorSaving = true
        updateEditorStatus()
        Thread {
            val result = runCatching {
                val api = GitHubApi(tok)
                val sha = if (overwrite) {
                    api.getFile(cfg.owner, cfg.repo, path, cfg.branch)?.sha
                } else {
                    editorBaseSha.takeIf { it.isNotBlank() }
                }
                val newSha = api.putFile(
                    cfg.owner, cfg.repo, path, cfg.branch, content,
                    "Update note: $editorTitle", sha
                )
                // SHA definitivo: el de la respuesta o releyendo el fichero.
                newSha ?: api.getFile(cfg.owner, cfg.repo, path, cfg.branch)?.sha
                    ?: sha ?: ""
            }
            runOnUiThread {
                editorSaving = false
                if (!alive()) return@runOnUiThread
                result.fold(
                    onSuccess = { newSha ->
                        val meta = OrgParser.parse(path, content)
                        db.upsert(
                            Note(
                                path = path,
                                sha = newSha,
                                title = meta.title,
                                noteId = meta.noteId,
                                tags = meta.tags,
                                content = content,
                                outgoingIds = meta.outgoingIds,
                                outgoingFiles = meta.outgoingFiles
                            )
                        )
                        clearDraft(path)
                        editorOriginal = content
                        editorBaseSha = newSha
                        toast("Nota guardada en GitHub.")
                        leaveEditorToReader()
                    },
                    onFailure = { e ->
                        updateEditorStatus()
                        saveDraft(path, content, editorBaseSha)
                        if (e is GitHubException && NoteEditing.isConflict(e.code)) {
                            showConflictDialog(path)
                        } else {
                            CrashLog.record(this, "guardar nota $path", e)
                            toast(
                                (e.message ?: "No se pudo guardar.") +
                                    " Tu borrador queda guardado en el móvil; " +
                                    "pulsa guardar para reintentar."
                            )
                        }
                    }
                )
            }
        }.start()
    }

    private fun showConflictDialog(path: String) {
        styledDialog(
            AlertDialog.Builder(this)
                .setTitle("⚠️ Conflicto al guardar")
                .setMessage(
                    "La nota cambió en GitHub desde que la abriste (quizá " +
                        "desde Emacs o la PWA). Tu texto sigue aquí y en el " +
                        "borrador local; no se ha perdido nada.\n\n" +
                        "¿Qué quieres hacer?"
                )
                .setPositiveButton("Sobrescribir con lo mío") { _, _ ->
                    saveEditor(overwrite = true)
                }
                .setNeutralButton("Seguir editando", null)
                .setNegativeButton("Recargar versión remota") { _, _ ->
                    confirmReloadRemote(path)
                }
        )
    }

    private fun confirmReloadRemote(path: String) {
        styledDialog(
            AlertDialog.Builder(this)
                .setTitle("Recargar versión remota")
                .setMessage(
                    "Se descartará tu texto local sin guardar y se cargará " +
                        "la versión actual de GitHub. ¿Seguro?"
                )
                .setPositiveButton("Descartar lo mío") { _, _ -> reloadRemote(path) }
                .setNegativeButton("Cancelar", null)
        )
    }

    private fun reloadRemote(path: String) {
        val cfg = config ?: return
        val tok = token ?: return
        editorSaving = true
        updateEditorStatus()
        Thread {
            val result = runCatching {
                GitHubApi(tok).getFile(cfg.owner, cfg.repo, path, cfg.branch)
                    ?: throw GitHubException(404, "La nota ya no existe en GitHub.")
            }
            runOnUiThread {
                editorSaving = false
                if (!alive()) return@runOnUiThread
                result.fold(
                    onSuccess = { remote ->
                        val meta = OrgParser.parse(path, remote.content)
                        db.upsert(
                            Note(
                                path = path, sha = remote.sha, title = meta.title,
                                noteId = meta.noteId, tags = meta.tags,
                                content = remote.content,
                                outgoingIds = meta.outgoingIds,
                                outgoingFiles = meta.outgoingFiles
                            )
                        )
                        clearDraft(path)
                        toast("Versión remota cargada.")
                        showEditor(path, meta.title, remote.content, remote.content, remote.sha)
                    },
                    onFailure = { e ->
                        updateEditorStatus()
                        toast(e.message ?: "No se pudo recargar la nota.")
                    }
                )
            }
        }.start()
    }

    private fun leaveEditorCleanup() {
        editingPath = null
        editorField = null
        editorStatus = null
    }

    private fun leaveEditorToReader() {
        val path = editingPath
        leaveEditorCleanup()
        if (path != null && db.summaryByPath(path) != null) {
            if (noteHistory.lastOrNull() != path) noteHistory.add(path)
            currentPath = path
            if (mainView == "tree") {
                showReader(path)
                return
            }
        }
        showMain()
    }

    /** Aviso al salir del editor con cambios sin guardar. */
    private fun confirmLeaveEditor(onLeave: () -> Unit) {
        if (!editorDirty()) {
            onLeave()
            return
        }
        val path = editingPath
        val text = editorField?.text?.toString().orEmpty()
        styledDialog(
            AlertDialog.Builder(this)
                .setTitle("Cambios sin guardar")
                .setMessage(
                    "Tienes cambios sin guardar en GitHub. El borrador " +
                        "queda guardado en el móvil y podrás recuperarlo al " +
                        "volver a editar la nota."
                )
                .setPositiveButton("Guardar ahora") { _, _ -> saveEditor() }
                .setNeutralButton("Seguir editando", null)
                .setNegativeButton("Salir sin guardar") { _, _ ->
                    if (path != null) saveDraft(path, text, editorBaseSha)
                    onLeave()
                }
        )
    }

    // ------------------------------------------------------------ nota nueva

    /** Nueva nota como note_new.html de la PWA, con vista previa. */
    private fun showNewNote() {
        if (token == null) {
            toast("Desbloquea primero con tu huella.")
            return
        }
        screen = "new"
        val cfg = config
        val layout = verticalLayout()
        layout.addView(smallButton("← Cancelar") { showMain() })
        val card = cardLayout()
        card.addView(cardHeader("➕ Crear Nueva Nota Org-Roam"))
        card.addView(formLabel("Título de la Nota *"))
        val titleField = field("Ej: Docker Compose Avanzado", null)
        card.addView(titleField)
        card.addView(bodyText(
            "Se creará con un identificador único :ID: (UUID v4) compatible con Org-Roam."
        ))
        card.addView(formLabel("Etiquetas (Opcional)"))
        val tagsField = field("Ej: apps, docker, devops", null)
        card.addView(tagsField)
        card.addView(bodyText(
            "Separadas por comas o espacios. Se guardarán en el encabezado #+filetags."
        ))
        card.addView(formLabel("Nombre del Archivo .org"))
        val filenameField = field("auto-generado-del-titulo.org", null)
        card.addView(filenameField)
        card.addView(bodyText(
            "Se guardará en la carpeta configurada: " +
                (cfg?.folder?.takeIf { it.isNotBlank() }?.let { "$it/" } ?: "/ (raíz)")
        ))
        card.addView(formLabel("Vista Previa de la Estructura Org-Roam Generada"))
        val preview = TextView(this).apply {
            setTextColor(ACCENT)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(INPUT_BG)
                setStroke(dp(1), BORDER)
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        card.addView(preview)
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        var filenameManual = false
        fun refreshPreview() {
            val title = titleField.text.toString().trim()
            if (!filenameManual) {
                filenameField.setText(
                    if (title.isBlank()) "" else NoteEditing.slugify(title) + ".org"
                )
            }
            preview.text = NoteEditing.newNoteTemplate(
                title.ifBlank { "(Título)" },
                NoteEditing.parseTags(tagsField.text.toString()),
                "(se generará un UUID único v4)",
                today
            )
        }
        titleField.addTextChangedListener(simpleWatcher { refreshPreview() })
        tagsField.addTextChangedListener(simpleWatcher { refreshPreview() })
        filenameField.addTextChangedListener(simpleWatcher {
            if (filenameField.isFocused) filenameManual = true
        })
        refreshPreview()
        val progress = ProgressBar(this).apply {
            visibility = View.GONE
            indeterminateTintList =
                android.content.res.ColorStateList.valueOf(ACCENT)
        }
        card.addView(progress)
        card.addView(primaryButton("🚀 Crear y Sincronizar en GitHub") {
            val title = titleField.text.toString().trim()
            if (title.isBlank()) {
                toast("Por favor introduce un título")
                return@primaryButton
            }
            progress.visibility = View.VISIBLE
            createNote(
                title,
                NoteEditing.parseTags(tagsField.text.toString()),
                NoteEditing.sanitizeFilename(filenameField.text.toString(), title),
                today
            ) { progress.visibility = View.GONE }
        })
        card.addView(secondaryButton("Cancelar") { showMain() })
        layout.addView(card)
        setScreen(layout)
    }

    private fun simpleWatcher(onChange: () -> Unit): TextWatcher =
        object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = onChange()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        }

    private fun createNote(
        title: String, tags: List<String>, filename: String, today: String,
        onDone: () -> Unit
    ) {
        val cfg = config ?: return
        val tok = token ?: return
        val id = UUID.randomUUID().toString()
        val content = NoteEditing.newNoteTemplate(title, tags, id, today)
        Thread {
            val result = runCatching {
                val api = GitHubApi(tok)
                var name = filename
                var lastError: Exception? = null
                // Si el nombre ya existe, sufijo _2, _3… como en la PWA.
                for (attempt in 0 until 6) {
                    val path = cfg.pathInRepo(name)
                    try {
                        val newSha = api.putFile(
                            cfg.owner, cfg.repo, path, cfg.branch, content,
                            "Create note: $title", null
                        )
                        val sha = newSha
                            ?: api.getFile(cfg.owner, cfg.repo, path, cfg.branch)?.sha
                            ?: ""
                        return@runCatching Triple(path, sha, name)
                    } catch (e: GitHubException) {
                        lastError = e
                        if (!NoteEditing.isConflict(e.code)) throw e
                        val base = filename.removeSuffix(".org")
                        name = "${base}_${attempt + 2}.org"
                    }
                }
                throw lastError ?: GitHubException(0, "No se pudo crear la nota.")
            }
            runOnUiThread {
                if (!alive()) return@runOnUiThread
                onDone()
                result.fold(
                    onSuccess = { (path, sha, name) ->
                        val meta = OrgParser.parse(path, content)
                        db.upsert(
                            Note(
                                path = path, sha = sha, title = meta.title,
                                noteId = meta.noteId, tags = meta.tags,
                                content = content,
                                outgoingIds = meta.outgoingIds,
                                outgoingFiles = meta.outgoingFiles
                            )
                        )
                        toast("Nota creada exitosamente en GitHub ($name)")
                        if (noteHistory.lastOrNull() != path) noteHistory.add(path)
                        currentPath = path
                        showEditor(path, meta.title, content, content, sha)
                    },
                    onFailure = { e ->
                        CrashLog.record(this, "crear nota", e)
                        toast("Error al crear nota: ${e.message}")
                    }
                )
            }
        }.start()
    }

    // ------------------------------------------------------------ borrar nota

    /** Confirmación y borrado como el modal de note_view.html. */
    private fun confirmDeleteNote(note: Note) {
        styledDialog(
            AlertDialog.Builder(this)
                .setTitle("¿Eliminar nota?")
                .setMessage(
                    "Esta acción eliminará el archivo ${note.path} del " +
                        "repositorio en GitHub mediante un commit.\n\n" +
                        "Esta acción no se puede deshacer directamente desde la app."
                )
                .setPositiveButton("Eliminar Definitivamente") { _, _ ->
                    deleteNote(note)
                }
                .setNegativeButton("Cancelar", null)
        )
    }

    private fun deleteNote(note: Note) {
        val cfg = config ?: return
        val tok = token ?: return
        Thread {
            val result = runCatching {
                val api = GitHubApi(tok)
                // SHA fresco: si la nota cambió en GitHub, se borra la actual.
                val remote = api.getFile(cfg.owner, cfg.repo, note.path, cfg.branch)
                if (remote != null) {
                    api.deleteFile(
                        cfg.owner, cfg.repo, note.path, cfg.branch, remote.sha,
                        "Delete note: ${note.title}"
                    )
                }
            }
            runOnUiThread {
                if (!alive()) return@runOnUiThread
                result.fold(
                    onSuccess = {
                        db.deletePath(note.path)
                        clearDraft(note.path)
                        noteHistory.removeAll { it == note.path }
                        treeChain.removeAll { it == note.path }
                        if (treeSelectedOrphan == note.path) treeSelectedOrphan = null
                        if (homeNotePath() == note.path) setHomeNote(null)
                        if (currentPath == note.path) currentPath = null
                        toast("Nota eliminada correctamente")
                        showMain()
                    },
                    onFailure = { e ->
                        CrashLog.record(this, "eliminar nota ${note.path}", e)
                        toast("Error al eliminar: ${e.message}")
                    }
                )
            }
        }.start()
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
            gravity = Gravity.TOP or Gravity.START
            setBackgroundColor(BG)
            setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
            layoutParams = FrameLayout.LayoutParams(MATCH, WRAP)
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
        textSize = 22f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(10))
    }

    private fun bodyText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(SECONDARY)
        textSize = 14f
        setLineSpacing(0f, 1.45f)
        setPadding(0, dp(3), 0, dp(8))
    }

    private fun errorText(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(ERROR)
        textSize = 15f
        setPadding(0, dp(4), 0, dp(10))
    }

    /** Campo como .form-input de la PWA: fondo #0b1120, borde, radio 8. */
    private fun field(hint: String, value: String?, password: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(value ?: "")
            setTextColor(TEXT)
            setHintTextColor(MUTED)
            textSize = 15f
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_TEXT_VARIATION_NORMAL
            if (password) transformationMethod = PasswordTransformationMethod.getInstance()
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(INPUT_BG)
                setStroke(dp(1), BORDER)
            }
            setPadding(dp(14), dp(11), dp(14), dp(11))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(12)
            }
        }

    /** Etiqueta .form-label de la PWA sobre un campo. */
    private fun formLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(SECONDARY)
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(6), 0, dp(5))
    }

    /** Tarjeta .card de la PWA: superficie, borde, radio 12, padding amplio. */
    private fun cardLayout(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedSurface()
        setPadding(dp(20), dp(18), dp(20), dp(18))
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
            bottomMargin = dp(16)
        }
    }

    /** Cabecera de tarjeta .card-header con título .card-title. */
    private fun cardHeader(title: String, subtitle: String? = null): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.START
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        box.addView(TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        })
        if (!subtitle.isNullOrBlank()) {
            box.addView(TextView(this).apply {
                text = subtitle
                setTextColor(SECONDARY)
                textSize = 13f
                setPadding(0, dp(2), 0, 0)
            })
        }
        box.addView(View(this).apply {
            setBackgroundColor(BORDER)
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(1)).apply {
                topMargin = dp(12)
                bottomMargin = dp(14)
            }
        })
        return box
    }

    /** Aviso .alert de la PWA (info/success/error). */
    private fun alertText(text: String, kind: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setLineSpacing(0f, 1.4f)
        val (fg, bg, stroke) = when (kind) {
            "success" -> Triple(
                Color.parseColor("#6ee7b7"),
                Color.argb(31, 16, 185, 129), Color.argb(77, 16, 185, 129)
            )
            "error" -> Triple(
                Color.parseColor("#fca5a5"),
                Color.argb(31, 239, 68, 68), Color.argb(77, 239, 68, 68)
            )
            else -> Triple(
                Color.parseColor("#7dd3fc"),
                Color.argb(31, 56, 189, 248), Color.argb(77, 56, 189, 248)
            )
        }
        setTextColor(fg)
        background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(bg)
            setStroke(dp(1), stroke)
        }
        setPadding(dp(14), dp(11), dp(14), dp(11))
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
            bottomMargin = dp(12)
        }
    }

    /** .btn-primary: fondo acento, texto oscuro, radio 8. */
    private fun primaryButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setTextColor(BG)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            isAllCaps = false
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(ACCENT)
            }
            setPadding(dp(16), dp(11), dp(16), dp(11))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            }
            setOnClickListener { onClick() }
        }

    /** .btn-secondary: fondo --bg-tertiary con borde. */
    private fun secondaryButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setTextColor(TEXT)
            textSize = 15f
            isAllCaps = false
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(TERTIARY)
                setStroke(dp(1), BORDER)
            }
            setPadding(dp(16), dp(11), dp(16), dp(11))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(5)
                bottomMargin = dp(5)
            }
            setOnClickListener { onClick() }
        }

    /** .btn-danger: rojo translúcido. */
    private fun dangerButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#f87171"))
            textSize = 15f
            isAllCaps = false
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.argb(38, 239, 68, 68))
                setStroke(dp(1), Color.argb(77, 239, 68, 68))
            }
            setPadding(dp(16), dp(11), dp(16), dp(11))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
                topMargin = dp(5)
                bottomMargin = dp(5)
            }
            setOnClickListener { onClick() }
        }

    /** Botón pequeño en línea (.btn-sm) para tarjetas y barras. */
    private fun smallButton(
        text: String, primary: Boolean = false, danger: Boolean = false,
        onClick: () -> Unit
    ): Button = Button(this).apply {
        this.text = text
        textSize = 13f
        isAllCaps = false
        minWidth = 0
        minHeight = 0
        when {
            primary -> {
                setTextColor(BG)
                setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(ACCENT)
                }
            }
            danger -> {
                setTextColor(Color.parseColor("#f87171"))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(Color.argb(38, 239, 68, 68))
                    setStroke(dp(1), Color.argb(77, 239, 68, 68))
                }
            }
            else -> {
                setTextColor(TEXT)
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(TERTIARY)
                    setStroke(dp(1), BORDER)
                }
            }
        }
        setPadding(dp(12), dp(6), dp(12), dp(6))
        layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply {
            leftMargin = dp(6)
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
            minWidth = 0
            minHeight = 0
            minimumWidth = 0
            minimumHeight = 0
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(38))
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
            cornerRadius = dp(8).toFloat()
            setColor(
                if (selected) TERTIARY else Color.TRANSPARENT
            )
            setStroke(
                dp(1),
                if (selected) Color.argb(89, 56, 189, 248) else BORDER
            )
        }

    companion object {
        private const val APP_VERSION = "0.5.2"
        private const val HEADER_HEIGHT_DP = 50
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        // Paleta de la PWA de notas (style.css / org.css).
        private val BG = Color.parseColor("#0f172a") // --bg-primary
        private val SURFACE = Color.parseColor("#1e293b")
        private val BORDER = Color.parseColor("#334155")
        private val CODE_BG = Color.parseColor("#0b1120")
        private val INPUT_BG = Color.parseColor("#0b1120")
        private val DRAWER_BG = Color.parseColor("#111a28")
        private val TERTIARY = Color.parseColor("#334155") // --bg-tertiary
        private val BODY = Color.parseColor("#e2e8f0") // .org-content
        private val SUCCESS = Color.parseColor("#10b981")
        private val DANGER = Color.parseColor("#ef4444")
        private val ACCENT = Color.parseColor("#38bdf8")
        private val ROAM = Color.parseColor("#a855f7")
        private val ROAM_LIGHT = Color.parseColor("#c084fc")
        private val TEXT = Color.parseColor("#f8fafc")
        private val SECONDARY = Color.parseColor("#94a3b8") // --text-secondary
        private val MUTED = Color.parseColor("#64748b") // --text-muted
        private val SOFT = Color.parseColor("#cbd5e1")
        private val ERROR = Color.parseColor("#f87171")
        private val URL_REGEX = Regex("""https?://[^\s]+""")
        private const val PREFS_UI = "orgnotes_ui"
        private const val PREFS_DRAFTS = "orgnotes_drafts"
        private const val KEY_TWO_COLUMNS = "two_columns"
        private const val KEY_CURRENT_PATH = "current_path"
        private const val KEY_SEARCH_QUERY = "search_query"
        private const val KEY_HISTORY = "note_history"
        private const val KEY_TREE_CHAIN = "tree_chain"
        private const val KEY_TREE_ORPHAN = "tree_orphan"
        private const val KEY_MAIN_VIEW = "main_view"
        private const val MODE_AUTO = "auto"
        private const val MODE_ALWAYS = "always"
        private const val MODE_NEVER = "never"
        private const val TWO_COLUMN_MIN_WIDTH_DP = 600
        private const val MAX_SPANS = 6000
        private const val MAX_BACKLINKS_SHOWN = 100
        private const val MAX_NOTE_BYTES = 8L * 1024 * 1024
        private const val MAX_SHARE_CHARS = 100_000
    }
}
