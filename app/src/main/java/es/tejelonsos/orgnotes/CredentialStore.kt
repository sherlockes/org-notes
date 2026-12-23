package es.tejelonsos.orgnotes

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Configuración del repositorio Org-Roam (sin secretos). */
data class RepoConfig(
    val owner: String,
    val repo: String,
    val branch: String,
    val folder: String
) {
    val fullName: String get() = "$owner/$repo"
    fun pathInRepo(relative: String): String =
        if (folder.isBlank()) relative else "$folder/$relative"
}

/**
 * Guarda el token de GitHub cifrado con una clave AES-256-GCM de Android
 * Keystore que exige autenticación del usuario (huella fuerte o credencial
 * del dispositivo) en cada uso, mediante CryptoObject de BiometricPrompt.
 * La configuración del repo (propietario, nombre, rama, carpeta) no es
 * secreta y va en claro en SharedPreferences junto al IV y el texto cifrado.
 * La clave se invalida si se registra una huella nueva.
 */
class CredentialStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val hasConfig: Boolean
        get() = prefs.contains(KEY_IV) && prefs.contains(KEY_DATA) && savedConfig() != null

    fun savedConfig(): RepoConfig? {
        val owner = prefs.getString(KEY_OWNER, null) ?: return null
        val repo = prefs.getString(KEY_REPO, null) ?: return null
        return RepoConfig(
            owner = owner,
            repo = repo,
            branch = prefs.getString(KEY_BRANCH, "main") ?: "main",
            folder = prefs.getString(KEY_FOLDER, "") ?: ""
        )
    }

    /**
     * Crea una clave nueva y devuelve el Cipher de cifrado listo para el
     * CryptoObject del prompt biométrico. Tras autenticar, [saveEncrypted].
     */
    fun prepareEncryptCipher(): Cipher {
        // Alias nuevo: la clave anterior solo se borra cuando el guardado
        // termina bien, así cancelar el prompt no rompe lo ya guardado.
        val alias = KEY_ALIAS + "_" + System.currentTimeMillis()
        pendingAlias = alias
        val key = generateKey(alias)
        return Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key)
        }
    }

    /** Cifra y guarda el token con el Cipher ya autenticado por el prompt. */
    fun saveEncrypted(config: RepoConfig, cipher: Cipher, token: String) {
        val ciphertext = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val previousAlias = currentAlias()
        val newAlias = pendingAlias ?: KEY_ALIAS
        prefs.edit()
            .putString(KEY_OWNER, config.owner)
            .putString(KEY_REPO, config.repo)
            .putString(KEY_BRANCH, config.branch)
            .putString(KEY_FOLDER, config.folder)
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(KEY_DATA, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .putString(KEY_ALIAS_PREF, newAlias)
            .apply()
        pendingAlias = null
        if (previousAlias != newAlias) deleteKey(previousAlias)
    }

    /**
     * Cipher de descifrado para el CryptoObject, o null si no hay token.
     * @throws android.security.keystore.KeyPermanentlyInvalidatedException
     * si la clave se invalidó (huella nueva registrada): reconfigurar.
     */
    fun prepareDecryptCipher(): Cipher? {
        val ivBase64 = prefs.getString(KEY_IV, null) ?: return null
        if (!prefs.contains(KEY_DATA)) return null
        val key = loadKey() ?: return null
        val iv = runCatching { Base64.decode(ivBase64, Base64.NO_WRAP) }
            .getOrNull() ?: return null
        return Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        }
    }

    /** Descifra el token con el Cipher ya autenticado. */
    fun decryptToken(cipher: Cipher): String? {
        val dataBase64 = prefs.getString(KEY_DATA, null) ?: return null
        val data = runCatching { Base64.decode(dataBase64, Base64.NO_WRAP) }
            .getOrNull() ?: return null
        val plaintext = runCatching { cipher.doFinal(data) }.getOrNull() ?: return null
        return String(plaintext, Charsets.UTF_8)
    }

    /** Borra configuración, token cifrado y claves del Keystore. */
    fun clear() {
        val alias = currentAlias()
        prefs.edit().clear().apply()
        deleteKey(alias)
        pendingAlias?.let { deleteKey(it) }
        pendingAlias = null
    }

    private var pendingAlias: String? = null

    private fun currentAlias(): String = prefs.getString(KEY_ALIAS_PREF, KEY_ALIAS) ?: KEY_ALIAS

    private fun generateKey(alias: String): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            // Autenticación en cada uso (CryptoObject): timeout 0 en
            // setUserAuthenticationParameters significa eso; el -1 era de la
            // API antigua y aquí es inválido.
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(
                0,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
            )
            .setInvalidatedByBiometricEnrollment(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun loadKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return keyStore.getKey(currentAlias(), null) as? SecretKey
    }

    private fun deleteKey(alias: String) {
        runCatching {
            val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        }
    }

    companion object {
        private const val PREFS_NAME = "orgnotes_credentials"
        private const val KEY_OWNER = "owner"
        private const val KEY_REPO = "repo"
        private const val KEY_BRANCH = "branch"
        private const val KEY_FOLDER = "folder"
        private const val KEY_IV = "iv"
        private const val KEY_DATA = "data"
        private const val KEY_ALIAS_PREF = "key_alias"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "orgnotes_token_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
