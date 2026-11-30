package org.openplayer.core.database

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.model.CacheStateSnapshot
import org.openplayer.core.model.StreamingQualityConfig
import platform.CoreFoundation.*
import platform.Foundation.*
import platform.Security.*

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
object IosCatalogStorage {
    private const val KEY_INSTALL_UUID = "device_install_uuid"
    private const val KEY_ACTIVE_SERVER_CONFIG = "active_server_config"
    private const val KEY_QUALITY_CONFIG_JSON = "quality_config_json"
    private const val KEYCHAIN_SERVICE = "org.openplayer.credentials"

    private var isInitialized = false

    private val jsonSerializer = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun readKeychainString(account: String): String? = memScoped {
        val serviceRef = CFBridgingRetain(NSString.create(string = KEYCHAIN_SERVICE))
        val accountRef = CFBridgingRetain(NSString.create(string = account))
        val query = CFDictionaryCreateMutable(null, 5, null, null)
        try {
            if (query == null || serviceRef == null || accountRef == null) return null
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, serviceRef)
            CFDictionaryAddValue(query, kSecAttrAccount, accountRef)
            CFDictionaryAddValue(query, kSecReturnData, kCFBooleanTrue)
            CFDictionaryAddValue(query, kSecMatchLimit, kSecMatchLimitOne)

            val resultRef = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, resultRef.ptr)
            if (status != errSecSuccess) return null

            val data = CFBridgingRelease(resultRef.value) as? NSData ?: return null
            return NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString()
        } finally {
            if (query != null) CFRelease(query)
            if (serviceRef != null) CFRelease(serviceRef)
            if (accountRef != null) CFRelease(accountRef)
        }
    }

    private fun writeKeychainString(account: String, value: String): Boolean {
        val data = NSString.create(string = value).dataUsingEncoding(NSUTF8StringEncoding) ?: return false
        deleteKeychainItem(account)

        val serviceRef = CFBridgingRetain(NSString.create(string = KEYCHAIN_SERVICE))
        val accountRef = CFBridgingRetain(NSString.create(string = account))
        val dataRef = CFBridgingRetain(data)
        val query = CFDictionaryCreateMutable(null, 5, null, null)
        return try {
            if (query == null || serviceRef == null || accountRef == null || dataRef == null) return false
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, serviceRef)
            CFDictionaryAddValue(query, kSecAttrAccount, accountRef)
            CFDictionaryAddValue(query, kSecValueData, dataRef)
            CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)

            SecItemAdd(query, null) == errSecSuccess
        } finally {
            if (query != null) CFRelease(query)
            if (serviceRef != null) CFRelease(serviceRef)
            if (accountRef != null) CFRelease(accountRef)
            if (dataRef != null) CFRelease(dataRef)
        }
    }

    private fun deleteKeychainItem(account: String) {
        val serviceRef = CFBridgingRetain(NSString.create(string = KEYCHAIN_SERVICE))
        val accountRef = CFBridgingRetain(NSString.create(string = account))
        val query = CFDictionaryCreateMutable(null, 3, null, null)
        try {
            if (query == null || serviceRef == null || accountRef == null) return
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, serviceRef)
            CFDictionaryAddValue(query, kSecAttrAccount, accountRef)
            SecItemDelete(query)
        } finally {
            if (query != null) CFRelease(query)
            if (serviceRef != null) CFRelease(serviceRef)
            if (accountRef != null) CFRelease(accountRef)
        }
    }

    fun setup() {
        if (isInitialized) return
        isInitialized = true
        val userDefaults = NSUserDefaults.standardUserDefaults
        val fileManager = NSFileManager.defaultManager

        // 0. Ensure unique per-installation UUID
        var installUuid = userDefaults.stringForKey(KEY_INSTALL_UUID)
        if (installUuid.isNullOrBlank()) {
            installUuid = NSUUID.UUID().UUIDString.replace("-", "").take(12)
            userDefaults.setObject(installUuid, forKey = KEY_INSTALL_UUID)
            userDefaults.synchronize()
        }
        ServerConfigRepository.shared.installationUuid = installUuid

        // 1. Setup Server Config persistence (encrypted in iOS Keychain)
        ServerConfigRepository.shared.registerPersister(
            persister = { json ->
                userDefaults.removeObjectForKey(KEY_ACTIVE_SERVER_CONFIG)
                userDefaults.synchronize()
                if (json == null) {
                    deleteKeychainItem(KEY_ACTIVE_SERVER_CONFIG)
                } else {
                    writeKeychainString(KEY_ACTIVE_SERVER_CONFIG, json)
                }
            },
            loadInitial = {
                val fromKeychain = readKeychainString(KEY_ACTIVE_SERVER_CONFIG)
                if (!fromKeychain.isNullOrBlank()) {
                    if (userDefaults.objectForKey(KEY_ACTIVE_SERVER_CONFIG) != null) {
                        userDefaults.removeObjectForKey(KEY_ACTIVE_SERVER_CONFIG)
                        userDefaults.synchronize()
                    }
                    fromKeychain
                } else {
                    // Migrate legacy NSUserDefaults credentials into Keychain and scrub plaintext entry
                    val legacy = userDefaults.stringForKey(KEY_ACTIVE_SERVER_CONFIG)
                    if (!legacy.isNullOrBlank() && writeKeychainString(KEY_ACTIVE_SERVER_CONFIG, legacy)) {
                        userDefaults.removeObjectForKey(KEY_ACTIVE_SERVER_CONFIG)
                        userDefaults.synchronize()
                    }
                    legacy
                }
            }
        )

        // 2. Setup Catalog repository file-based persistence
        val documentsPath = (NSSearchPathForDirectoriesInDomains(
            NSDocumentDirectory,
            NSUserDomainMask,
            true
        ).firstOrNull() as? String) ?: NSTemporaryDirectory()

        val catalogPath = "$documentsPath/openplayer_catalog.json"
        val catalogTempPath = "$documentsPath/openplayer_catalog.json.tmp"

        OpenPlayerCatalogRepository.shared.registerPersister(
            persister = { jsonString ->
                if (jsonString == null) {
                    if (fileManager.fileExistsAtPath(catalogPath)) {
                        fileManager.removeItemAtPath(catalogPath, null)
                    }
                } else {
                    runCatching {
                        val nsString = NSString.create(string = jsonString)
                        nsString.writeToFile(catalogTempPath, atomically = true, encoding = NSUTF8StringEncoding, error = null)
                        if (fileManager.fileExistsAtPath(catalogPath)) {
                            fileManager.removeItemAtPath(catalogPath, null)
                        }
                        fileManager.moveItemAtPath(catalogTempPath, toPath = catalogPath, error = null)
                    }
                }
            },
            loadInitial = {
                if (fileManager.fileExistsAtPath(catalogPath)) {
                    runCatching {
                        NSString.stringWithContentsOfFile(catalogPath, encoding = NSUTF8StringEncoding, error = null)
                    }.getOrNull()
                } else null
            }
        )

        // 3. Setup Dual-Tier Audio Cache persistence & on-device file store
        val audioCacheDir = "$documentsPath/audio_cache"
        if (!fileManager.fileExistsAtPath(audioCacheDir)) {
            fileManager.createDirectoryAtPath(audioCacheDir, withIntermediateDirectories = true, attributes = null, error = null)
        }
        val cacheStatePath = "$documentsPath/openplayer_cache_state.json"
        val cacheStateTempPath = "$documentsPath/openplayer_cache_state.json.tmp"

        DualTierCacheManager.shared.registerFileStore(
            cacheDirectoryProvider = { audioCacheDir },
            trackDownloader = { streamUrl, targetFilePath, _ ->
                withContext(Dispatchers.IO) {
                    val nsUrl = NSURL.URLWithString(streamUrl) ?: return@withContext 0L
                    if (fileManager.fileExistsAtPath(targetFilePath)) {
                        val attrs = fileManager.attributesOfItemAtPath(targetFilePath, null)
                        val size = (attrs?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L
                        if (size > 0L) return@withContext size
                    }
                    val parentDir = (targetFilePath as NSString).stringByDeletingLastPathComponent
                    if (!fileManager.fileExistsAtPath(parentDir)) {
                        fileManager.createDirectoryAtPath(parentDir, withIntermediateDirectories = true, attributes = null, error = null)
                    }
                    val partPath = "$targetFilePath.part"
                    val data = NSData.dataWithContentsOfURL(nsUrl)
                    if (data != null && data.length > 0u) {
                        data.writeToFile(partPath, atomically = true)
                        if (fileManager.fileExistsAtPath(targetFilePath)) {
                            fileManager.removeItemAtPath(targetFilePath, null)
                        }
                        fileManager.moveItemAtPath(partPath, toPath = targetFilePath, error = null)
                        data.length.toLong()
                    } else {
                        if (fileManager.fileExistsAtPath(partPath)) {
                            fileManager.removeItemAtPath(partPath, null)
                        }
                        0L
                    }
                }
            },
            fileDeleter = { localFilePath ->
                runCatching {
                    if (fileManager.fileExistsAtPath(localFilePath)) {
                        fileManager.removeItemAtPath(localFilePath, null)
                    }
                }
            }
        )

        DualTierCacheManager.shared.registerPersister(
            persister = { jsonString ->
                if (jsonString == null) {
                    if (fileManager.fileExistsAtPath(cacheStatePath)) {
                        fileManager.removeItemAtPath(cacheStatePath, null)
                    }
                    userDefaults.removeObjectForKey(KEY_QUALITY_CONFIG_JSON)
                } else {
                    runCatching {
                        val snapshot = jsonSerializer.decodeFromString<CacheStateSnapshot>(jsonString)
                        val qualityJson = jsonSerializer.encodeToString(StreamingQualityConfig.serializer(), snapshot.qualityConfig)
                        userDefaults.setObject(qualityJson, forKey = KEY_QUALITY_CONFIG_JSON)
                    }
                    runCatching {
                        val nsString = NSString.create(string = jsonString)
                        nsString.writeToFile(cacheStateTempPath, atomically = true, encoding = NSUTF8StringEncoding, error = null)
                        if (fileManager.fileExistsAtPath(cacheStatePath)) {
                            fileManager.removeItemAtPath(cacheStatePath, null)
                        }
                        fileManager.moveItemAtPath(cacheStateTempPath, toPath = cacheStatePath, error = null)
                    }
                }
                userDefaults.synchronize()
            },
            loadInitial = {
                if (fileManager.fileExistsAtPath(cacheStatePath)) {
                    runCatching {
                        NSString.stringWithContentsOfFile(cacheStatePath, encoding = NSUTF8StringEncoding, error = null)
                    }.getOrNull()
                } else null
            },
            onCachedTrackIdsChanged = { cachedIds ->
                OpenPlayerCatalogRepository.shared.setCachedTrackIdsImmediate(cachedIds)
            },
            loadInitialQualityConfig = {
                userDefaults.stringForKey(KEY_QUALITY_CONFIG_JSON)?.let { json ->
                    runCatching {
                        jsonSerializer.decodeFromString<StreamingQualityConfig>(json)
                    }.getOrNull()
                }
            }
        )
    }
}
