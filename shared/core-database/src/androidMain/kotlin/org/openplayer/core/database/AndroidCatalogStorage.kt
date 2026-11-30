package org.openplayer.core.database

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.model.CacheStateSnapshot
import org.openplayer.core.model.StreamingQualityConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object AndroidCatalogStorage {

    private const val TAG = "AndroidCatalogStorage"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val CONFIG_KEY_ALIAS = "openplayer_server_config_aes_key"
    private const val ENCRYPTED_PREFIX = "enc:v1:"
    private val catalogWriteLock = Any()

    @Volatile
    private var isInitialized = false

    private val jsonSerializer = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun getOrCreateSecretKey(forceRecreate: Boolean = false): SecretKey? = runCatching {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (forceRecreate && keyStore.containsAlias(CONFIG_KEY_ALIAS)) {
            keyStore.deleteEntry(CONFIG_KEY_ALIAS)
        }
        val existing = keyStore.getEntry(CONFIG_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return@runCatching existing.secretKey

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            CONFIG_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        keyGenerator.generateKey()
    }.getOrNull()

    private fun encryptConfigString(plainText: String): String? {
        fun tryEncrypt(secretKey: SecretKey): String? = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val ivBase64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val dataBase64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
            "$ENCRYPTED_PREFIX$ivBase64:$dataBase64"
        }.getOrNull()

        val initialKey = getOrCreateSecretKey(forceRecreate = false)
        val firstAttempt = initialKey?.let { tryEncrypt(it) }
        if (firstAttempt != null) return firstAttempt

        val recreatedKey = getOrCreateSecretKey(forceRecreate = true)
        val secondAttempt = recreatedKey?.let { tryEncrypt(it) }
        if (secondAttempt == null) {
            Log.w(TAG, "Android Keystore encryption unavailable; skipping plaintext credential persistence.")
        }
        return secondAttempt
    }

    private fun decryptConfigString(stored: String): String? {
        if (!stored.startsWith(ENCRYPTED_PREFIX)) {
            // Legacy plaintext JSON; return as-is so it can be migrated on next write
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

    fun setup(context: Context) {
        synchronized(this) {
            if (isInitialized) return
            isInitialized = true
        }
        val appContext = context.applicationContext
        appContext.filesDir.mkdirs()
        val prefs = appContext.getSharedPreferences("openplayer_prefs", Context.MODE_PRIVATE)

        // 0. Ensure unique per-installation UUID for Jellyfin & Party Jam session isolation
        var installUuid = prefs.getString("device_install_uuid", null)
        if (installUuid.isNullOrBlank()) {
            installUuid = UUID.randomUUID().toString().replace("-", "").take(12)
            prefs.edit().putString("device_install_uuid", installUuid).apply()
        }
        ServerConfigRepository.shared.installationUuid = installUuid

        // 1. Setup Server Config persistence (encrypted via Android Keystore, fail-closed)
        ServerConfigRepository.shared.registerPersister(
            persister = { json ->
                if (json == null) {
                    prefs.edit().remove("active_server_config").apply()
                } else {
                    val encrypted = encryptConfigString(json)
                    if (encrypted != null) {
                        prefs.edit().putString("active_server_config", encrypted).apply()
                    }
                }
            },
            loadInitial = {
                val raw = prefs.getString("active_server_config", null)
                if (raw != null) {
                    val decrypted = decryptConfigString(raw)
                    if (decrypted != null && !raw.startsWith(ENCRYPTED_PREFIX)) {
                        // Migrate legacy plaintext credentials to Android Keystore ciphertext immediately
                        val encrypted = encryptConfigString(decrypted)
                        if (encrypted != null) {
                            prefs.edit().putString("active_server_config", encrypted).apply()
                        } else {
                            prefs.edit().remove("active_server_config").apply()
                        }
                    }
                    decrypted
                } else {
                    null
                }
            }
        )

        // 2. Setup Catalog repository file-based persistence
        val catalogFile = File(appContext.filesDir, "openplayer_catalog.json")
        OpenPlayerCatalogRepository.shared.registerPersister(
            persister = { jsonString ->
                synchronized(catalogWriteLock) {
                    if (jsonString == null) {
                        if (catalogFile.exists()) catalogFile.delete()
                    } else {
                        runCatching {
                            val tempFile = File(appContext.filesDir, "openplayer_catalog.json.tmp")
                            tempFile.writeText(jsonString)
                            tempFile.renameTo(catalogFile)
                        }
                    }
                }
            },
            loadInitial = {
                synchronized(catalogWriteLock) {
                    if (catalogFile.exists()) {
                        runCatching { catalogFile.readText() }.getOrNull()
                    } else null
                }
            }
        )

        // 3. Setup Dual-Tier Audio Cache persistence & on-device file store
        val audioCacheDir = File(appContext.filesDir, "audio_cache").apply { mkdirs() }
        val cacheStateFile = File(appContext.filesDir, "openplayer_cache_state.json")

        DualTierCacheManager.shared.registerFileStore(
            cacheDirectoryProvider = { audioCacheDir.absolutePath },
            trackDownloader = { streamUrl, targetFilePath, estimatedSizeBytes ->
                withContext(Dispatchers.IO) {
                    val targetFile = File(targetFilePath)
                    targetFile.parentFile?.mkdirs()
                    if (targetFile.exists() && targetFile.length() > 0L) {
                        return@withContext targetFile.length()
                    }
                    var downloadedBytes = 0L
                    runCatching {
                        val conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 8000
                            readTimeout = 20000
                            instanceFollowRedirects = true
                        }
                        try {
                            val contentType = conn.contentType?.lowercase().orEmpty()
                            val isNonAudioResponse = contentType.startsWith("text/") ||
                                contentType.contains("json") ||
                                contentType.contains("xml") ||
                                contentType.contains("html")
                            if (conn.responseCode in 200..299 && !isNonAudioResponse) {
                                val tempFile = File("${targetFilePath}.part")
                                conn.inputStream.use { input ->
                                    tempFile.outputStream().use { output ->
                                        downloadedBytes = input.copyTo(output)
                                    }
                                }
                                if (downloadedBytes > 0L) {
                                    tempFile.renameTo(targetFile)
                                } else {
                                    tempFile.delete()
                                }
                            }
                        } finally {
                            conn.disconnect()
                        }
                    }
                    if (downloadedBytes > 0L) {
                        downloadedBytes
                    } else {
                        runCatching {
                            if (targetFile.exists() && targetFile.length() == 0L) {
                                targetFile.delete()
                            }
                        }
                        0L
                    }
                }
            },
            fileDeleter = { localFilePath ->
                runCatching {
                    val f = File(localFilePath)
                    if (f.exists()) f.delete()
                }
            }
        )

        DualTierCacheManager.shared.registerPersister(
            persister = { jsonString ->
                if (jsonString == null) {
                    if (cacheStateFile.exists()) cacheStateFile.delete()
                    prefs.edit().remove("quality_config_json").apply()
                } else {
                    runCatching {
                        val snapshot = jsonSerializer.decodeFromString<CacheStateSnapshot>(jsonString)
                        val qualityJson = jsonSerializer.encodeToString(StreamingQualityConfig.serializer(), snapshot.qualityConfig)
                        prefs.edit().putString("quality_config_json", qualityJson).apply()
                    }
                    runCatching {
                        val tempFile = File(appContext.filesDir, "openplayer_cache_state.json.tmp")
                        tempFile.writeText(jsonString)
                        tempFile.renameTo(cacheStateFile)
                    }
                }
            },
            loadInitial = {
                if (cacheStateFile.exists()) {
                    runCatching { cacheStateFile.readText() }.getOrNull()
                } else null
            },
            onCachedTrackIdsChanged = { cachedIds ->
                OpenPlayerCatalogRepository.shared.setCachedTrackIdsImmediate(cachedIds)
            },
            loadInitialQualityConfig = {
                prefs.getString("quality_config_json", null)?.let { json ->
                    runCatching {
                        jsonSerializer.decodeFromString<StreamingQualityConfig>(json)
                    }.getOrNull()
                }
            }
        )
    }
}
