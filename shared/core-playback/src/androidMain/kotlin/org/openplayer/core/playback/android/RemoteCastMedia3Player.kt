package org.openplayer.core.playback.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.openplayer.core.model.RepeatMode
import org.openplayer.core.playback.CastBridge
import org.openplayer.core.playback.PlaybackEngineStatus
import org.openplayer.core.playback.PlaybackQueueController
import kotlin.math.roundToInt

/**
 * Media3 [Player] implementation exposed through [MediaLibrarySession] while audio is casting to
 * a nearby remote speaker. Publishes [DeviceInfo.PLAYBACK_TYPE_REMOTE] so Android lock-screen
 * controls and hardware volume keys route directly to the remote speaker via [CastBridge].
 */
@OptIn(UnstableApi::class)
internal class RemoteCastMedia3Player(
    private val context: Context,
    looper: Looper,
    private val queue: PlaybackQueueController
) : SimpleBasePlayer(looper) {

    private val mainHandler = Handler(looper)

    fun notifyStateChanged() {
        if (Looper.myLooper() == applicationLooper) {
            invalidateState()
        } else {
            mainHandler.post { invalidateState() }
        }
    }

    override fun getState(): State {
        val snapshot = queue.state.value
        val castState = CastBridge.state.value
        val track = snapshot.currentTrack

        val hasNext = snapshot.queue.isNotEmpty() &&
            (snapshot.currentIndex + 1 < snapshot.queue.size || snapshot.repeatMode != RepeatMode.OFF)
        val hasPrev = snapshot.queue.isNotEmpty()

        val commandsBuilder = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_SET_REPEAT_MODE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_DEVICE_VOLUME,
                Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS
            )
        if (hasNext) {
            commandsBuilder.addAll(
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
            )
        }
        if (hasPrev) {
            commandsBuilder.addAll(
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
            )
        }

        val repeatMode = when (snapshot.repeatMode) {
            RepeatMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.REPEAT_ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        }

        val deviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
            .setMaxVolume(MAX_VOLUME_STEPS)
            .build()
        val deviceVolume = (castState.volume * MAX_VOLUME_STEPS).roundToInt().coerceIn(0, MAX_VOLUME_STEPS)

        val builder = State.Builder()
            .setAvailableCommands(commandsBuilder.build())
            .setDeviceInfo(deviceInfo)
            .setDeviceVolume(deviceVolume)
            .setIsDeviceMuted(castState.isMuted)
            .setPlayWhenReady(snapshot.isPlaying, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setShuffleModeEnabled(snapshot.shuffleEnabled)
            .setRepeatMode(repeatMode)

        if (track != null) {
            val artId = track.artworkId?.takeIf { it.isNotBlank() }
                ?: track.albumId?.takeIf { it.isNotBlank() }
                ?: track.id
            val artUri = ArtworkContentProvider.getArtworkContentUri(context, artId)
            val subtitle = castState.activeDevice?.name?.let { "Casting to $it" }
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artistName)
                .setAlbumTitle(track.albumTitle)
                .apply {
                    if (subtitle != null) setSubtitle(subtitle)
                    if (track.durationMs > 0L) setDurationMs(track.durationMs)
                    if (artUri != null) setArtworkUri(artUri)
                }
                .build()
            val mediaItem = MediaItem.Builder()
                .setMediaId(track.id)
                .setMediaMetadata(metadata)
                .build()
            val durationUs = if (track.durationMs > 0L) track.durationMs * 1_000L else C.TIME_UNSET
            val itemData = MediaItemData.Builder(snapshot.currentItem?.queueItemId ?: track.id)
                .setMediaItem(mediaItem)
                .setMediaMetadata(metadata)
                .setIsSeekable(true)
                .setDurationUs(durationUs)
                .build()

            val posMs = (PlaybackEngineStatus.currentPositionMs() ?: snapshot.positionMs).coerceAtLeast(0L)
            val positionSupplier = if (snapshot.isPlaying && !castState.isBuffering && !castState.isConnecting) {
                PositionSupplier.getExtrapolating(posMs, 1.0f)
            } else {
                PositionSupplier.getConstant(posMs)
            }

            builder
                .setPlaylist(listOf(itemData))
                .setCurrentMediaItemIndex(0)
                .setPlaybackState(
                    if (castState.isBuffering || castState.isConnecting) Player.STATE_BUFFERING else Player.STATE_READY
                )
                .setContentPositionMs(positionSupplier)
        } else {
            builder
                .setPlaylist(emptyList())
                .setCurrentMediaItemIndex(C.INDEX_UNSET)
                .setPlaybackState(Player.STATE_IDLE)
                .setContentPositionMs(0L)
        }

        return builder.build()
    }

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleStop(): ListenableFuture<*> {
        CastBridge.disconnect(transferToLocal = false)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val pos = PlaybackEngineStatus.currentPositionMs()
        if (playWhenReady) {
            queue.play(pos)
        } else {
            queue.pause(pos)
        }
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int
    ): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> queue.skipToNext(respectRepeatOne = false)
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> queue.skipToPrevious()
            else -> queue.seekTo(positionMs.coerceAtLeast(0L))
        }
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        queue.setShuffleEnabled(shuffleModeEnabled)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        val mode = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> RepeatMode.REPEAT_ONE
            Player.REPEAT_MODE_ALL -> RepeatMode.REPEAT_ALL
            else -> RepeatMode.OFF
        }
        queue.setRepeatMode(mode)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        val normalized = (deviceVolume.toFloat() / MAX_VOLUME_STEPS).coerceIn(0f, 1f)
        CastBridge.setVolume(normalized)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        val next = (CastBridge.state.value.volume + VOLUME_STEP_DELTA).coerceIn(0f, 1f)
        CastBridge.setVolume(next)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        val next = (CastBridge.state.value.volume - VOLUME_STEP_DELTA).coerceIn(0f, 1f)
        CastBridge.setVolume(next)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> {
        CastBridge.setMuted(muted)
        invalidateState()
        return Futures.immediateVoidFuture()
    }

    companion object {
        private const val MAX_VOLUME_STEPS = 100
        private const val VOLUME_STEP_DELTA = 0.05f
    }
}
