package org.openplayer.core.playback.android

import android.content.Context
import kotlinx.serialization.json.Json
import org.openplayer.core.model.DspConfig
import org.openplayer.core.model.QueueBehaviorConfig
import org.openplayer.core.model.SavedPlaybackSession
import org.openplayer.core.playback.PlaybackQueueController

/**
 * Storage coordinator for persistent playback and Audio DSP settings.
 */
object AndroidPlaybackStorage {

    private const val KEY_PLAYBACK_SESSION_JSON = "playback_session_json"
    private const val KEY_PLAYBACK_POSITION_MS = "playback_position_ms"
    private const val KEY_PLAYBACK_WAS_PLAYING = "playback_was_playing"
    private const val KEY_DSP_CONFIG_JSON = "dsp_config_json"
    private const val KEY_QUEUE_BEHAVIOR_CONFIG_JSON = "queue_behavior_config_json"

    @Volatile
    private var isInitialized = false

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun setup(context: Context) {
        synchronized(this) {
            if (isInitialized) return
            isInitialized = true
        }
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences("openplayer_prefs", Context.MODE_PRIVATE)

        // 1. Setup DSP persistence
        PlaybackQueueController.shared.registerDspPersister(
            persister = { config ->
                runCatching {
                    val serialized = json.encodeToString(DspConfig.serializer(), config)
                    prefs.edit().putString(KEY_DSP_CONFIG_JSON, serialized).apply()
                }
            },
            loadInitial = {
                prefs.getString(KEY_DSP_CONFIG_JSON, null)?.let { saved ->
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
                    prefs.edit().putString(KEY_QUEUE_BEHAVIOR_CONFIG_JSON, serialized).apply()
                }
            },
            loadInitial = {
                prefs.getString(KEY_QUEUE_BEHAVIOR_CONFIG_JSON, null)?.let { saved ->
                    runCatching {
                        json.decodeFromString(QueueBehaviorConfig.serializer(), saved)
                    }.getOrNull()
                }
            }
        )

        // 2. Setup Playback Session & Position persistence
        var lastSavedPosTime = 0L
        PlaybackQueueController.shared.registerSessionPersister(
            sessionPersister = { session ->
                if (session == null) {
                    android.util.Log.d("AndroidPlaybackStorage", "Clearing playback session")
                    prefs.edit()
                        .remove(KEY_PLAYBACK_SESSION_JSON)
                        .remove(KEY_PLAYBACK_POSITION_MS)
                        .remove(KEY_PLAYBACK_WAS_PLAYING)
                        .apply()
                } else {
                    runCatching {
                        val serialized = json.encodeToString(SavedPlaybackSession.serializer(), session)
                        android.util.Log.d(
                            "AndroidPlaybackStorage",
                            "Saving playback session: track='${session.snapshot.currentTrack?.title}' wasPlaying=${session.wasPlaying} pos=${session.snapshot.positionMs} queueSize=${session.snapshot.queue.size}"
                        )
                        prefs.edit()
                            .putString(KEY_PLAYBACK_SESSION_JSON, serialized)
                            .putLong(KEY_PLAYBACK_POSITION_MS, session.snapshot.positionMs)
                            .putBoolean(KEY_PLAYBACK_WAS_PLAYING, session.wasPlaying)
                            .apply()
                    }.onFailure {
                        android.util.Log.e("AndroidPlaybackStorage", "Failed to persist playback session", it)
                    }
                }
            },
            positionPersister = { pos ->
                val now = System.currentTimeMillis()
                if (now - lastSavedPosTime >= 1000L) {
                    lastSavedPosTime = now
                    prefs.edit().putLong(KEY_PLAYBACK_POSITION_MS, pos).apply()
                }
            },
            loadInitial = {
                prefs.getString(KEY_PLAYBACK_SESSION_JSON, null)?.let { savedJson ->
                    runCatching {
                        val session = json.decodeFromString(SavedPlaybackSession.serializer(), savedJson)
                        val savedPos = prefs.getLong(KEY_PLAYBACK_POSITION_MS, -1L)
                        val wasPlaying = prefs.getBoolean(KEY_PLAYBACK_WAS_PLAYING, session.wasPlaying)
                        val effectivePos = if (savedPos >= 0L) savedPos else session.snapshot.positionMs
                        android.util.Log.d(
                            "AndroidPlaybackStorage",
                            "Restoring session: track='${session.snapshot.currentTrack?.title}' wasPlaying=$wasPlaying pos=$effectivePos"
                        )
                        session.copy(
                            snapshot = session.snapshot.copy(positionMs = effectivePos),
                            wasPlaying = wasPlaying
                        )
                    }.onFailure {
                        android.util.Log.e("AndroidPlaybackStorage", "Failed to restore playback session", it)
                    }.getOrNull()
                }
            }
        )
    }

    fun clearPlaybackSession(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences("openplayer_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .remove(KEY_PLAYBACK_SESSION_JSON)
            .remove(KEY_PLAYBACK_POSITION_MS)
            .remove(KEY_PLAYBACK_WAS_PLAYING)
            .apply()
    }
}
