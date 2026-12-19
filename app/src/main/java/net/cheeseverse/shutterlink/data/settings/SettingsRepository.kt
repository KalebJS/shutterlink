package net.cheeseverse.shutterlink.data.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.cheeseverse.shutterlink.data.model.AppSettings
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM key backed by Android Keystore. The API key never lands in preferences in plaintext. */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    fun getApiKey(): String {
        val encoded = prefs.getString(KEY_ENTRY, null) ?: return ""
        return runCatching { decrypt(encoded) }.getOrDefault("")
    }

    fun setApiKey(key: String) {
        if (key.isBlank()) {
            prefs.edit().remove(KEY_ENTRY).apply()
        } else {
            runCatching { prefs.edit().putString(KEY_ENTRY, encrypt(key)).apply() }
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val body = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "$iv:$body"
    }

    private fun decrypt(encoded: String): String {
        val parts = encoded.split(":", limit = 2)
        if (parts.size != 2) return ""
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val body = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    private companion object {
        const val ALIAS = "shutterlink_immich_key"
        const val KEY_ENTRY = "immich_api_key"
    }
}

class SettingsRepository(context: Context, private val secretStore: SecretStore) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val deviceUuid: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_UUID, null)
            if (existing != null) return existing
            val generated = "4D454930-0100-1000-8001-" + UUID.randomUUID().toString().substring(24).uppercase()
            prefs.edit().putString(KEY_DEVICE_UUID, generated).apply()
            return generated
        }

    fun immichApiKey(): String = secretStore.getApiKey()

    fun saveImmichConfig(baseUrl: String, apiKey: String?) {
        val editor = prefs.edit().putString(KEY_IMMICH_URL, baseUrl.trim())
        if (!apiKey.isNullOrBlank()) secretStore.setApiKey(apiKey.trim())
        editor.apply()
        refresh()
    }

    fun clearImmichConfig() {
        prefs.edit().remove(KEY_IMMICH_URL).apply()
        secretStore.setApiKey("")
        refresh()
    }

    fun setAutoUpload(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_UPLOAD, enabled).apply()
        refresh()
    }

    fun setKeepImportCopies(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_COPIES, enabled).apply()
        refresh()
    }

    fun setUploadWifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_UPLOAD_WIFI_ONLY, enabled).apply()
        refresh()
    }

    fun setLastCameraHost(host: String) {
        prefs.edit().putString(KEY_LAST_CAMERA_HOST, host).apply()
        refresh()
    }

    /** Newest item covered by a complete camera scan, keyed per camera. */
    fun importWatermark(cameraKey: String): String? =
        prefs.getString(KEY_IMPORT_WATERMARK_PREFIX + cameraKey, null)

    fun setImportWatermark(cameraKey: String, sourceKey: String) {
        prefs.edit().putString(KEY_IMPORT_WATERMARK_PREFIX + cameraKey, sourceKey).apply()
    }

    fun refresh() {
        _settings.value = read()
    }

    private fun read(): AppSettings {
        val url = prefs.getString(KEY_IMMICH_URL, "").orEmpty()
        return AppSettings(
            immichBaseUrl = url,
            immichConfigured = url.isNotBlank() && secretStore.getApiKey().isNotBlank(),
            autoUpload = prefs.getBoolean(KEY_AUTO_UPLOAD, true),
            keepImportCopies = prefs.getBoolean(KEY_KEEP_COPIES, false),
            uploadWifiOnly = prefs.getBoolean(KEY_UPLOAD_WIFI_ONLY, true),
            lastCameraHost = prefs.getString(KEY_LAST_CAMERA_HOST, null),
        )
    }

    private companion object {
        const val KEY_DEVICE_UUID = "device_uuid"
        const val KEY_IMMICH_URL = "immich_url"
        const val KEY_AUTO_UPLOAD = "auto_upload"
        const val KEY_KEEP_COPIES = "keep_import_copies"
        const val KEY_UPLOAD_WIFI_ONLY = "upload_wifi_only"
        const val KEY_LAST_CAMERA_HOST = "last_camera_host"
        const val KEY_IMPORT_WATERMARK_PREFIX = "import_watermark_"
    }
}
