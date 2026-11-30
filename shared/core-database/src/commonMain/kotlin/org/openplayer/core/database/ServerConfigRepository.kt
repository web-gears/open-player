package org.openplayer.core.database

import org.openplayer.core.provider.ServerConnectionConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Manages the active music server connection configuration across modules.
 * Allows persisting to local storage (e.g. SharedPreferences) and reactive state observation.
 */
class ServerConfigRepository {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _activeConfig = MutableStateFlow<ServerConnectionConfig?>(null)
    val activeConfig: StateFlow<ServerConnectionConfig?> = _activeConfig.asStateFlow()

    private var persister: ((String?) -> Unit)? = null

    /**
     * Per-installation unique suffix populated by platform storage on startup.
     * Prevents Jellyfin session collisions and Party Jam echo filtering bugs when multiple
     * phones or head units connect to the same server.
     */
    var installationUuid: String = ""

    fun resolveDeviceId(prefix: String): String {
        val cleanPrefix = prefix.trim().ifEmpty { "openplayer" }
        val suffix = installationUuid.trim()
        return if (suffix.isNotEmpty() && !cleanPrefix.endsWith(suffix)) {
            "$cleanPrefix-$suffix"
        } else {
            cleanPrefix
        }
    }

    private fun ensureUniqueDeviceId(config: ServerConnectionConfig): ServerConnectionConfig {
        val suffix = installationUuid.trim()
        if (suffix.isEmpty()) return config
        val currentId = config.deviceId
        val isLegacyGeneric = currentId == "openplayer-phone" ||
            currentId == "openplayer-automotive" ||
            currentId == "openplayer-default-device"
        return if (isLegacyGeneric) {
            config.copy(deviceId = "$currentId-$suffix")
        } else {
            config
        }
    }

    val isConfigured: Boolean
        get() = _activeConfig.value != null

    /**
     * Registers a storage persister (e.g. SharedPreferences) and loads any previously saved configuration.
     */
    fun registerPersister(
        persister: (String?) -> Unit,
        loadInitial: () -> String?
    ) {
        this.persister = persister
        val initialJson = loadInitial()
        if (!initialJson.isNullOrBlank() && _activeConfig.value == null) {
            runCatching {
                val parsed = ensureUniqueDeviceId(json.decodeFromString<ServerConnectionConfig>(initialJson))
                _activeConfig.value = parsed
                if (parsed.deviceId != json.decodeFromString<ServerConnectionConfig>(initialJson).deviceId) {
                    persister(json.encodeToString(parsed))
                }
            }
        }
    }

    /**
     * Updates the active server configuration and persists it.
     */
    fun setServerConfig(config: ServerConnectionConfig?) {
        val normalized = config?.let { ensureUniqueDeviceId(it) }
        _activeConfig.value = normalized
        persister?.let { p ->
            val jsonString = normalized?.let { json.encodeToString(it) }
            p(jsonString)
        }
    }

    /**
     * Clears active server configuration and persisted storage.
     */
    fun clearServerConfig() {
        setServerConfig(null)
    }

    companion object {
        val shared = ServerConfigRepository()
    }
}
