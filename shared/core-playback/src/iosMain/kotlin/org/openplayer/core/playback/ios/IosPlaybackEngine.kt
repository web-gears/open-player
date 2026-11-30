package org.openplayer.core.playback.ios

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.openplayer.core.billing.SubscriptionManager
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.model.AudioStreamPreset
import org.openplayer.core.model.NetworkTransportType
import org.openplayer.core.model.PlaybackStateSnapshot
import org.openplayer.core.model.RepeatMode
import org.openplayer.core.model.Track
import org.openplayer.core.playback.CastBridge
import org.openplayer.core.playback.CastConnectionState
import org.openplayer.core.playback.CastDevice
import org.openplayer.core.playback.CastDeviceType
import org.openplayer.core.playback.PlaybackEngineState
import org.openplayer.core.playback.PlaybackEngineStatus
import org.openplayer.core.playback.PlaybackQueueController
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import org.openplayer.core.provider.resolveProvider
import platform.AVFAudio.*
import platform.AVFoundation.*
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.*
import platform.MediaPlayer.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin



/**
 * Unified native iOS Audio Playback Engine for OpenPlayer.
 *
 * Drives playback using Apple's AVPlayer, connects to iOS lock-screen and Control Center
 * media controls via MPRemoteCommandCenter and MPNowPlayingInfoCenter, supports Apple CarPlay,
 * and maintains continuous bidirectional synchronization with [PlaybackQueueController.shared].
 */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
object IosPlaybackEngine {

    private var activePlayer = AVPlayer()
    private var secondaryPlayer = AVPlayer()
    private val queue = PlaybackQueueController.shared
    private val jellyfinProvider = JellyfinMusicProvider()
    private val navidromeProvider = NavidromeMusicProvider()

    private var scope: CoroutineScope? = null
    private var isStarted = false
    private var loadedTrackId: String? = null
    private var lastAppliedPositionMs: Long = 0L
    private var lastHandledSeekSeq: Long = 0L
    private var isAdvancingAfterEnd = false
    private var isApplyingState = false
    private var endObserverToken: Any? = null
    private var interruptionObserverToken: Any? = null
    private var routeChangeObserverToken: Any? = null
    private var crossfadeJob: Job? = null
    private var preloadedNextTrackId: String? = null

    fun start() {
        if (isStarted) return
        isStarted = true

        val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = jobScope

        // 1. Configure AVAudioSession for background playback & AirPlay 2 long-form audio route sharing
        runCatching {
            val audioSession = AVAudioSession.sharedInstance()
            val configured = audioSession.setCategory(
                category = AVAudioSessionCategoryPlayback,
                mode = AVAudioSessionModeDefault,
                routeSharingPolicy = AVAudioSessionRouteSharingPolicyLongFormAudio,
                options = 0u,
                error = null
            )
            if (!configured) {
                audioSession.setCategory(AVAudioSessionCategoryPlayback, error = null)
            }
            audioSession.setActive(true, error = null)
        }
        activePlayer.allowsExternalPlayback = true
        secondaryPlayer.allowsExternalPlayback = true
        syncAirPlayRouteState()

        // 2. Register position provider for the unified playback status
        PlaybackEngineStatus.positionProvider = {
            val seconds = CMTimeGetSeconds(activePlayer.currentTime())
            if (seconds.isNaN() || seconds < 0.0) 0L else (seconds * 1000.0).toLong()
        }

        // 3. Setup Remote Command Center (Control Center, Lock Screen, CarPlay)
        setupRemoteCommandCenter()

        // 4. Observe track completion (only for the currently active deck item)
        endObserverToken = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVPlayerItemDidPlayToEndTimeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { notification ->
            val finishedItem = notification?.`object`
            if (finishedItem === activePlayer.currentItem) {
                advanceAfterTrackEnd()
            }
        }

        // 5. Observe audio session interruptions (phone calls, Siri, etc.)
        interruptionObserverToken = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVAudioSessionInterruptionNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { notification ->
            handleAudioInterruption(notification)
        }

        // 5b. Observe audio route changes to reflect active AirPlay 2 speaker state in shared UI
        routeChangeObserverToken = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVAudioSessionRouteChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { _ ->
            syncAirPlayRouteState()
        }

        // 6. Observe queue local audio suppression (e.g. Guest Controller Mode)
        jobScope.launch {
            queue.isLocalAudioSuppressed.collect { suppressed ->
                if (suppressed) {
                    cancelCrossfade()
                    activePlayer.pause()
                    activePlayer.replaceCurrentItemWithPlayerItem(null)
                    loadedTrackId = null
                    PlaybackEngineStatus.update { PlaybackEngineState() }
                    MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
                } else if (crossfadeJob == null) {
                    val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
                    activePlayer.volume = gain
                }
            }
        }

        // 7. Observe Pro subscription status changes (ReplayGain + Crossfade gating)
        jobScope.launch {
            SubscriptionManager.shared.isPro.collect { isPro ->
                if (!isPro) {
                    cancelCrossfade()
                }
                if (!queue.isLocalAudioSuppressed.value && crossfadeJob == null) {
                    val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
                    activePlayer.volume = gain
                }
            }
        }

        // 8. Observe playback queue state updates
        jobScope.launch {
            queue.state.collect { apply(it) }
        }

        // 8b. Observe explicit seek requests (decoupled from periodic progress updates)
        jobScope.launch {
            queue.seekRequest.collect { req ->
                if (req == null || req.seq <= lastHandledSeekSeq) return@collect
                lastHandledSeekSeq = req.seq
                if (isAdvancingAfterEnd || queue.isLocalAudioSuppressed.value) return@collect
                if (req.trackId != null && req.trackId == loadedTrackId) {
                    cancelCrossfade()
                    lastAppliedPositionMs = req.positionMs
                    val time = CMTimeMakeWithSeconds(req.positionMs / 1000.0, 1000)
                    activePlayer.seekToTime(time)
                    updateNowPlayingElapsed(req.positionMs)
                }
            }
        }

        // 9. Observe DSP / ReplayGain configuration changes
        jobScope.launch {
            queue.dspConfig.collect {
                if (queue.effectiveCrossfadeDurationSeconds() <= 0) {
                    cancelCrossfade()
                }
                if (!queue.isLocalAudioSuppressed.value && crossfadeJob == null) {
                    val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
                    activePlayer.volume = gain
                }
            }
        }

        // 10. Observe retry trigger
        jobScope.launch {
            PlaybackEngineStatus.retryTick.drop(1).collect {
                if (queue.isLocalAudioSuppressed.value) return@collect
                cancelCrossfade()
                loadedTrackId = null
                activePlayer.pause()
                activePlayer.replaceCurrentItemWithPlayerItem(null)
                queue.clearPlaybackError()
                queue.play()
                apply(queue.state.value.copy(isPlaying = true), forceReload = true)
            }
        }

        // 11. Periodic position tracker syncing AVPlayer progress & driving smart crossfade
        jobScope.launch {
            while (isActive) {
                val cfSec = queue.effectiveCrossfadeDurationSeconds()
                delay(if (cfSec > 0) 150 else 500)
                if (!queue.isLocalAudioSuppressed.value && activePlayer.rate > 0f) {
                    val seconds = CMTimeGetSeconds(activePlayer.currentTime())
                    if (!seconds.isNaN() && seconds >= 0.0) {
                        val posMs = (seconds * 1000.0).toLong()
                        lastAppliedPositionMs = posMs
                        queue.updatePlaybackPosition(posMs)
                        updateNowPlayingElapsed(posMs)
                        evaluateCrossfade(posMs, cfSec)
                    }
                }
            }
        }
    }

    fun stop() {
        isStarted = false
        cancelCrossfade()
        activePlayer.pause()
        activePlayer.replaceCurrentItemWithPlayerItem(null)
        endObserverToken?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        endObserverToken = null
        interruptionObserverToken?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        interruptionObserverToken = null
        routeChangeObserverToken?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        routeChangeObserverToken = null
        PlaybackEngineStatus.positionProvider = null
        PlaybackEngineStatus.update { PlaybackEngineState() }
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
    }

    private fun setupRemoteCommandCenter() {
        val commandCenter = MPRemoteCommandCenter.sharedCommandCenter()

        commandCenter.playCommand.setEnabled(true)
        commandCenter.playCommand.addTargetWithHandler { _ ->
            queue.play()
            MPRemoteCommandHandlerStatusSuccess
        }

        commandCenter.pauseCommand.setEnabled(true)
        commandCenter.pauseCommand.addTargetWithHandler { _ ->
            queue.pause()
            MPRemoteCommandHandlerStatusSuccess
        }

        commandCenter.togglePlayPauseCommand.setEnabled(true)
        commandCenter.togglePlayPauseCommand.addTargetWithHandler { _ ->
            queue.togglePlayPause()
            MPRemoteCommandHandlerStatusSuccess
        }

        commandCenter.nextTrackCommand.setEnabled(true)
        commandCenter.nextTrackCommand.addTargetWithHandler { _ ->
            queue.skipToNext(respectRepeatOne = false)
            MPRemoteCommandHandlerStatusSuccess
        }

        commandCenter.previousTrackCommand.setEnabled(true)
        commandCenter.previousTrackCommand.addTargetWithHandler { _ ->
            queue.skipToPrevious()
            MPRemoteCommandHandlerStatusSuccess
        }

        commandCenter.changePlaybackPositionCommand.setEnabled(true)
        commandCenter.changePlaybackPositionCommand.addTargetWithHandler { event ->
            val changeEvent = event as? MPChangePlaybackPositionCommandEvent
            if (changeEvent != null) {
                val targetMs = (changeEvent.positionTime * 1000.0).toLong()
                queue.seekTo(targetMs)
            }
            MPRemoteCommandHandlerStatusSuccess
        }
    }

    private fun syncAirPlayRouteState() {
        val outputs = AVAudioSession.sharedInstance().currentRoute.outputs
        var airPlayDevice: CastDevice? = null
        for (item in outputs) {
            val port = item as? AVAudioSessionPortDescription ?: continue
            if (port.portType == AVAudioSessionPortAirPlay) {
                airPlayDevice = CastDevice(
                    id = port.UID,
                    name = port.portName.ifBlank { "AirPlay Speaker" },
                    description = "AirPlay 2",
                    type = CastDeviceType.AIRPLAY,
                    isSelected = true
                )
                break
            }
        }
        CastBridge.updateState { prev ->
            prev.copy(
                isSupported = true,
                usesNativePicker = true,
                connectionState = if (airPlayDevice != null) CastConnectionState.CONNECTED else CastConnectionState.DISCONNECTED,
                activeDevice = airPlayDevice,
                availableDevices = listOfNotNull(airPlayDevice)
            )
        }
    }

    private fun handleAudioInterruption(notification: NSNotification?) {
        val userInfo = notification?.userInfo ?: return
        val typeValue = (userInfo[AVAudioSessionInterruptionTypeKey] as? NSNumber)?.unsignedIntegerValue ?: return
        if (typeValue == AVAudioSessionInterruptionTypeBegan) {
            queue.pause()
        } else if (typeValue == AVAudioSessionInterruptionTypeEnded) {
            val options = (userInfo[AVAudioSessionInterruptionOptionKey] as? NSNumber)?.unsignedIntegerValue ?: 0u
            if (options.toUInt() and AVAudioSessionInterruptionOptionShouldResume.toUInt() != 0u) {
                queue.play()
            }
        }
    }

    private fun advanceAfterTrackEnd() {
        if (queue.isLocalAudioSuppressed.value) return
        cancelCrossfade()
        val before = queue.state.value.currentTrack?.id
        isAdvancingAfterEnd = true
        val advanced = try {
            queue.skipToNext()
        } finally {
            queue.seekRequest.value?.seq?.let { seq ->
                lastHandledSeekSeq = maxOf(lastHandledSeekSeq, seq)
            }
            isAdvancingAfterEnd = false
        }
        val after = queue.state.value.currentTrack?.id
        if (advanced && before != null && before == after) {
            lastAppliedPositionMs = 0L
            val zero = CMTimeMakeWithSeconds(0.0, 1000)
            activePlayer.seekToTime(zero)
            activePlayer.play()
        }
    }

    private fun apply(snapshot: PlaybackStateSnapshot, forceReload: Boolean = false) {
        if (isApplyingState) return
        if (queue.isLocalAudioSuppressed.value) {
            if (loadedTrackId != null) {
                cancelCrossfade()
                loadedTrackId = null
                activePlayer.pause()
                activePlayer.replaceCurrentItemWithPlayerItem(null)
                PlaybackEngineStatus.update { PlaybackEngineState() }
            }
            return
        }

        isApplyingState = true
        try {
            val track = snapshot.currentTrack
            if (track == null) {
                if (loadedTrackId != null) {
                    cancelCrossfade()
                    loadedTrackId = null
                    activePlayer.pause()
                    activePlayer.replaceCurrentItemWithPlayerItem(null)
                    MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
                }
                PlaybackEngineStatus.update { PlaybackEngineState() }
                return
            }

            if (forceReload || loadedTrackId != track.id) {
                cancelCrossfade()
                loadTrack(track, snapshot)
                return
            }

            // Track is the same: synchronize play/pause and elapsed info (seeks handled via seekRequest)
            lastAppliedPositionMs = snapshot.positionMs

            val isActuallyPlaying = activePlayer.rate > 0f
            if (isActuallyPlaying != snapshot.isPlaying) {
                if (!snapshot.isPlaying) {
                    cancelCrossfade()
                    activePlayer.pause()
                } else {
                    activePlayer.play()
                }
            }

            updateNowPlayingElapsed(snapshot.positionMs, snapshot.isPlaying)
        } finally {
            isApplyingState = false
        }
    }

    private fun loadTrack(track: Track, snapshot: PlaybackStateSnapshot) {
        loadedTrackId = track.id
        lastAppliedPositionMs = snapshot.positionMs
        PlaybackEngineStatus.update {
            PlaybackEngineState(trackId = track.id, isPreparing = true, isPrepared = false, errorMessage = null)
        }

        val config = ServerConfigRepository.shared.activeConfig.value
        val playerItem = buildPlayerItem(track)
        if (config == null || playerItem == null) {
            activePlayer.pause()
            activePlayer.replaceCurrentItemWithPlayerItem(null)
            queue.pause()
            val msg = "Track unavailable offline. Disable Offline Mode or connect to server."
            PlaybackEngineStatus.update {
                it.copy(isPreparing = false, isPrepared = false, errorMessage = msg)
            }
            queue.reportPlaybackError(msg)
            return
        }

        val cacheManager = DualTierCacheManager.shared
        if (!isLocallyCached(track) && !cacheManager.qualityConfig.value.offlineOnlyMode) {
            val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
            scope?.launch {
                cacheManager.cacheStreamedTrackToRolling(
                    track = track,
                    provider = provider,
                    serverConfig = config,
                    networkType = NetworkTransportType.AUTOMOTIVE_CELLULAR
                )
            }
        }

        val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
        activePlayer.volume = gain
        activePlayer.replaceCurrentItemWithPlayerItem(playerItem)

        if (snapshot.positionMs > 0L) {
            val targetTime = CMTimeMakeWithSeconds(snapshot.positionMs / 1000.0, 1000)
            activePlayer.seekToTime(targetTime)
        }

        if (snapshot.isPlaying) {
            activePlayer.play()
        } else {
            activePlayer.pause()
        }

        PlaybackEngineStatus.update {
            it.copy(isPreparing = false, isPrepared = true)
        }
        updateNowPlayingMetadata(track, snapshot.positionMs, snapshot.isPlaying)
    }

    private fun evaluateCrossfade(posMs: Long, cfSec: Int) {
        if (cfSec <= 0 || crossfadeJob != null) {
            if (cfSec <= 0 && preloadedNextTrackId != null) {
                preloadedNextTrackId = null
                secondaryPlayer.pause()
                secondaryPlayer.replaceCurrentItemWithPlayerItem(null)
            }
            return
        }
        val snapshot = queue.state.value
        val currentTrack = snapshot.currentTrack ?: return
        val nextTrack = queue.peekNextTrackForCrossfade() ?: return
        val dsp = queue.dspConfig.value
        if (!dsp.shouldCrossfade(currentTrack, nextTrack, snapshot.shuffleEnabled)) return

        val itemDurationSec = activePlayer.currentItem?.duration?.let { CMTimeGetSeconds(it) } ?: Double.NaN
        val durationMs = if (!itemDurationSec.isNaN() && itemDurationSec > 0.0) {
            (itemDurationSec * 1000.0).toLong()
        } else {
            currentTrack.durationMs
        }
        val cfMs = cfSec * 1000L
        if (durationMs <= cfMs * 2L) return

        val remainingMs = durationMs - posMs
        if (remainingMs in (cfMs + 500L)..(cfMs + 8_000L) && preloadedNextTrackId != nextTrack.id) {
            val nextItem = buildPlayerItem(nextTrack) ?: return
            preloadedNextTrackId = nextTrack.id
            secondaryPlayer.volume = 0f
            secondaryPlayer.pause()
            secondaryPlayer.replaceCurrentItemWithPlayerItem(nextItem)
        } else if (remainingMs in 50L..cfMs &&
            preloadedNextTrackId == nextTrack.id &&
            secondaryPlayer.currentItem != null &&
            secondaryPlayer.currentItem?.status != AVPlayerItemStatusFailed
        ) {
            startCrossfadeToPreloaded(nextTrack, cfMs)
        }
    }

    private fun startCrossfadeToPreloaded(nextTrack: Track, cfMs: Long) {
        val jobScope = scope ?: return
        val outgoing = activePlayer
        val incoming = secondaryPlayer
        val gainOut = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)

        activePlayer = incoming
        secondaryPlayer = outgoing
        preloadedNextTrackId = null
        loadedTrackId = nextTrack.id
        lastAppliedPositionMs = 0L

        isApplyingState = true
        val advanced = try {
            queue.skipToNext()
        } finally {
            isApplyingState = false
        }
        if (!advanced) {
            activePlayer = outgoing
            secondaryPlayer = incoming
            return
        }

        val gainIn = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
        incoming.volume = 0f
        incoming.play()

        PlaybackEngineStatus.update {
            PlaybackEngineState(trackId = nextTrack.id, isPreparing = false, isPrepared = true, errorMessage = null)
        }
        updateNowPlayingMetadata(nextTrack, 0L, true)

        crossfadeJob = jobScope.launch {
            val stepMs = 50L
            var elapsed = 0L
            while (isActive && elapsed < cfMs) {
                val progress = (elapsed.toDouble() / cfMs.toDouble()).coerceIn(0.0, 1.0)
                val outCurve = cos(progress * (PI / 2.0)).toFloat()
                val inCurve = sin(progress * (PI / 2.0)).toFloat()
                outgoing.volume = (gainOut * outCurve).coerceIn(0f, 1f)
                incoming.volume = (gainIn * inCurve).coerceIn(0f, 1f)
                delay(stepMs)
                elapsed += stepMs
            }
            outgoing.volume = 0f
            outgoing.pause()
            outgoing.replaceCurrentItemWithPlayerItem(null)
            outgoing.volume = 1f
            incoming.volume = gainIn
            crossfadeJob = null
        }
    }

    private fun cancelCrossfade() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        preloadedNextTrackId = null
        secondaryPlayer.pause()
        secondaryPlayer.replaceCurrentItemWithPlayerItem(null)
        secondaryPlayer.volume = 1f
        if (!queue.isLocalAudioSuppressed.value) {
            val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
            activePlayer.volume = gain
        }
    }

    private fun localFileFor(track: Track): String? {
        val entry = DualTierCacheManager.shared.entriesByTrackId.value[track.id] ?: return null
        val fileManager = NSFileManager.defaultManager
        if (!fileManager.fileExistsAtPath(entry.localFilePath)) return null
        val attrs = fileManager.attributesOfItemAtPath(entry.localFilePath, null)
        val size = (attrs?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L
        return if (size >= 8192L) entry.localFilePath else null
    }

    private fun isLocallyCached(track: Track): Boolean = localFileFor(track) != null

    private fun buildPlayerItem(track: Track, forceDirectPlay: Boolean = false): AVPlayerItem? {
        val config = ServerConfigRepository.shared.activeConfig.value ?: return null
        val cacheManager = DualTierCacheManager.shared
        val localFilePath = localFileFor(track)
        val preset = if (forceDirectPlay) {
            AudioStreamPreset.ORIGINAL_DIRECT
        } else {
            cacheManager.qualityConfig.value.presetFor(NetworkTransportType.AUTOMOTIVE_CELLULAR)
        }
        val nsUrl: NSURL = when {
            localFilePath != null -> NSURL.fileURLWithPath(localFilePath)
            cacheManager.qualityConfig.value.offlineOnlyMode -> return null
            else -> {
                val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
                val streamUrl = provider.buildAudioStreamUrl(config, track, preset)
                NSURL.URLWithString(streamUrl) ?: return null
            }
        }
        return AVPlayerItem.playerItemWithURL(nsUrl)
    }

    private fun updateNowPlayingMetadata(track: Track, positionMs: Long, isPlaying: Boolean) {
        val info = mutableMapOf<Any?, Any?>()
        info[MPMediaItemPropertyTitle] = track.title
        info[MPMediaItemPropertyArtist] = track.artistName
        info[MPMediaItemPropertyAlbumTitle] = track.albumTitle
        if (track.durationMs > 0L) {
            info[MPMediaItemPropertyPlaybackDuration] = NSNumber(double = track.durationMs / 1000.0)
        }
        info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = NSNumber(double = positionMs / 1000.0)
        info[MPNowPlayingInfoPropertyPlaybackRate] = NSNumber(double = if (isPlaying) 1.0 else 0.0)
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = info
    }

    private fun updateNowPlayingElapsed(positionMs: Long, isPlaying: Boolean? = null) {
        val current = MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo ?: return
        val updated = current.toMutableMap()
        updated[MPNowPlayingInfoPropertyElapsedPlaybackTime] = NSNumber(double = positionMs / 1000.0)
        if (isPlaying != null) {
            updated[MPNowPlayingInfoPropertyPlaybackRate] = NSNumber(double = if (isPlaying) 1.0 else 0.0)
        }
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = updated
    }
}
