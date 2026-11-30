package org.openplayer.core.playback.ios

import kotlinx.serialization.json.Json
import org.openplayer.core.model.DspConfig
import org.openplayer.core.model.QueueBehaviorConfig
import org.openplayer.core.model.SavedPlaybackSession
import org.openplayer.core.playback.PlaybackQueueController
import platform.Foundation.NSDate
import platform.Foundation.NSUserDefaults
import platform.Foundation.timeIntervalSince1970

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
object IosPlaybackStorage {

    private const val KEY_PLAYBACK_SESSION_JSON = "playback_session_json"
    private const val KEY_PLAYBACK_POSITION_MS = "playback_position_ms"
    private const val KEY_PLAYBACK_WAS_PLAYING = "playback_was_playing"
    private const val KEY_DSP_CONFIG_JSON = "dsp_config_json"
    private const val KEY_QUEUE_BEHAVIOR_CONFIG_JSON = "queue_behavior_config_json"

    private var isInitialized = false

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun setup() {
        if (isInitialized) return
        isInitialized = true
        val userDefaults = NSUserDefaults.standardUserDefaults

        // 1. Setup DSP persistence
        PlaybackQueueController.shared.registerDspPersister(
            persister = { config ->
                runCatching {
                    val serialized = json.encodeToString(DspConfig.serializer(), config)
                    userDefaults.setObject(serialized, forKey = KEY_DSP_CONFIG_JSON)
                    userDefaults.synchronize()
                }
            },
            loadInitial = {
                userDefaults.stringForKey(KEY_DSP_CONFIG_JSON)?.let { saved ->
                    runCatching {
                        json.decodeFromString(DspConfig.serializer(), saved)
                    }.getOrNull()
                }
            }
        )

        // 1b. Setup Queue Behavior persistence
        PlaybackQueueController.shared.registerQueueBehaviorPersister(
            persister = { config ->
                runCatching {
                    val serialized = json.encodeToString(QueueBehaviorConfig.serializer(), config)
                    userDefaults.setObject(serialized, forKey = KEY_QUEUE_BEHAVIOR_CONFIG_JSON)
                    userDefaults.synchronize()
                }
            },
            loadInitial = {
                userDefaults.stringForKey(KEY_QUEUE_BEHAVIOR_CONFIG_JSON)?.let { saved ->
                    runCatching {
                        json.decodeFromString(QueueBehaviorConfig.serializer(), saved)
                    }.getOrNull()
                }
            }
        )

        // 2. Setup Playback Session & Position persistence
        var lastSavedPosTime = 0.0
        PlaybackQueueController.shared.registerSessionPersister(
            sessionPersister = { session ->
                if (session == null) {
                    userDefaults.removeObjectForKey(KEY_PLAYBACK_SESSION_JSON)
                    userDefaults.removeObjectForKey(KEY_PLAYBACK_POSITION_MS)
                    userDefaults.removeObjectForKey(KEY_PLAYBACK_WAS_PLAYING)
                } else {
                    runCatching {
                        val serialized = json.encodeToString(SavedPlaybackSession.serializer(), session)
                        userDefaults.setObject(serialized, forKey = KEY_PLAYBACK_SESSION_JSON)
                        userDefaults.setDouble(session.snapshot.positionMs.toDouble(), forKey = KEY_PLAYBACK_POSITION_MS)
                        userDefaults.setBool(session.wasPlaying, forKey = KEY_PLAYBACK_WAS_PLAYING)
                    }
                }
                userDefaults.synchronize()
            },
            positionPersister = { pos ->
                val now = NSDate().timeIntervalSince1970
                if (now - lastSavedPosTime >= 1.0) {
                    lastSavedPosTime = now
                    userDefaults.setDouble(pos.toDouble(), forKey = KEY_PLAYBACK_POSITION_MS)
                    userDefaults.synchronize()
                }
            },
            loadInitial = {
                userDefaults.stringForKey(KEY_PLAYBACK_SESSION_JSON)?.let { savedJson ->
                    runCatching {
                        val session = json.decodeFromString(SavedPlaybackSession.serializer(), savedJson)
                        val savedPos = userDefaults.doubleForKey(KEY_PLAYBACK_POSITION_MS).toLong()
                        val wasPlaying = userDefaults.boolForKey(KEY_PLAYBACK_WAS_PLAYING)
                        val effectivePos = if (savedPos >= 0L) savedPos else session.snapshot.positionMs
                        session.copy(
                            snapshot = session.snapshot.copy(positionMs = effectivePos),
                            wasPlaying = wasPlaying
                        )
                    }.getOrNull()
                }
            }
        )
    }
}
