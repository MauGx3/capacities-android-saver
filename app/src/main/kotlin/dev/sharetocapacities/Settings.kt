package dev.sharetocapacities

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import dev.sharetocapacities.core.Config
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Preferences. The two API keys are stored encrypted with a key that stays in Android Keystore. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var capacitiesToken: String?
        get() = readSecret(TOKEN)
        set(value) {
            writeSecret(TOKEN, value)
            spaceId = null
        }

    var firecrawlKey: String?
        get() = readSecret(FIRECRAWL)
        set(value) = writeSecret(FIRECRAWL, value)

    val hasCapacitiesToken: Boolean get() = prefs.contains(TOKEN)
    val hasFirecrawlKey: Boolean get() = prefs.contains(FIRECRAWL)

    var firecrawlFallback: Boolean
        get() = prefs.getBoolean("firecrawlFallback", true)
        set(value) = prefs.edit { putBoolean("firecrawlFallback", value) }

    var spaceId: String?
        get() = prefs.getString("spaceId", null)
        set(value) = prefs.edit { putString("spaceId", value) }

    var theme: ThemeMode
        get() = ThemeMode.entries.firstOrNull { it.name == prefs.getString("theme", null) } ?: ThemeMode.SYSTEM
        set(value) = prefs.edit { putString("theme", value.name) }

    fun config() = Config(capacitiesToken, firecrawlKey, firecrawlFallback, spaceId)

    private fun writeSecret(name: String, value: String?) {
        if (value == null) {
            prefs.edit { remove(name) }
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = cipher.iv + cipher.doFinal(value.toByteArray())
        prefs.edit { putString(name, Base64.encodeToString(data, Base64.NO_WRAP)) }
    }

    // Null if the Keystore key is gone; the key then has to be entered again.
    private fun readSecret(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        return runCatching {
            val data = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, IV_BYTES))
            String(cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES))
        }.getOrNull()
    }

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(spec) }
            .generateKey()
    }

    private companion object {
        const val TOKEN = "capacitiesToken"
        const val FIRECRAWL = "firecrawlKey"
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "api-keys"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
