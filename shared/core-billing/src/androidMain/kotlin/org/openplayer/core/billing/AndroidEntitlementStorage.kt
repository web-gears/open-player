package org.openplayer.core.billing

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.serialization.json.Json
import org.openplayer.core.model.ProEntitlementState
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persists the last verified Pro entitlement state encrypted via Android Keystore in app-private storage
 * so offline playback and car head units keep Pro features active during offline grace windows.
 */
class AndroidEntitlementStorage(context: Context) : EntitlementStorage {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun getOrCreateSecretKey(forceRecreate: Boolean = false): SecretKey? = runCatching {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (forceRecreate && keyStore.containsAlias(ENTITLEMENT_KEY_ALIAS)) {
            keyStore.deleteEntry(ENTITLEMENT_KEY_ALIAS)
        }
        val existing = keyStore.getEntry(ENTITLEMENT_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return@runCatching existing.secretKey

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            ENTITLEMENT_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        keyGenerator.generateKey()
    }.getOrNull()

    private fun encryptString(plainText: String): String? {
        fun tryEncrypt(secretKey: SecretKey): String? = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val ivBase64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val dataBase64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
            "$ENCRYPTED_PREFIX$ivBase64:$dataBase64"
        }.getOrNull()

        val firstAttempt = getOrCreateSecretKey(forceRecreate = false)?.let { tryEncrypt(it) }
        if (firstAttempt != null) return firstAttempt

        val secondAttempt = getOrCreateSecretKey(forceRecreate = true)?.let { tryEncrypt(it) }
        if (secondAttempt == null) {
            Log.w(TAG, "Android Keystore unavailable for entitlement storage; skipping plaintext persistence.")
        }
        return secondAttempt
    }

    private fun decryptString(stored: String): String? {
        if (!stored.startsWith(ENCRYPTED_PREFIX)) {
            return stored
        }
        val secretKey = getOrCreateSecretKey() ?: return null
        return runCatching {
            val payload = stored.removePrefix(ENCRYPTED_PREFIX)
            val parts = payload.split(":", limit = 2)
            if (parts.size != 2) return@runCatching null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        }.getOrNull()
    }

    override fun load(): ProEntitlementState? {
        val raw = prefs.getString(KEY_ENTITLEMENT_JSON, null) ?: return null
        val decrypted = decryptString(raw) ?: return null
        val parsed = runCatching {
            json.decodeFromString(ProEntitlementState.serializer(), decrypted)
        }.getOrNull()
        if (parsed != null && !raw.startsWith(ENCRYPTED_PREFIX)) {
            // Migrate legacy plaintext JSON to Android Keystore ciphertext
            val encrypted = encryptString(decrypted)
            if (encrypted != null) {
                prefs.edit().putString(KEY_ENTITLEMENT_JSON, encrypted).apply()
            } else {
                prefs.edit().remove(KEY_ENTITLEMENT_JSON).apply()
            }
        }
        return parsed
    }

    override fun save(state: ProEntitlementState) {
        runCatching {
            val encoded = json.encodeToString(ProEntitlementState.serializer(), state)
            val encrypted = encryptString(encoded)
            if (encrypted != null) {
                prefs.edit().putString(KEY_ENTITLEMENT_JSON, encrypted).apply()
            }
        }
    }

    override fun clear() {
        prefs.edit().remove(KEY_ENTITLEMENT_JSON).apply()
    }

    companion object {
        private const val TAG = "AndroidEntitlementStorage"
        private const val PREFS_NAME = "openplayer_entitlements"
        private const val KEY_ENTITLEMENT_JSON = "pro_entitlement_json"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val ENTITLEMENT_KEY_ALIAS = "openplayer_entitlement_aes_key"
        private const val ENCRYPTED_PREFIX = "enc:v1:"
    }
}
