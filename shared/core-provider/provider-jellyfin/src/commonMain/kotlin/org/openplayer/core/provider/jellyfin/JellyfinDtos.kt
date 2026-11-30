package org.openplayer.core.provider.jellyfin

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class JellyfinAuthRequest(
    @SerialName("Username") val username: String,
    @SerialName("Pw") val password: String
)

@Serializable
data class JellyfinAuthResponse(
    @SerialName("User") val user: JellyfinUserDto,
    @SerialName("AccessToken") val accessToken: String,
    @SerialName("ServerId") val serverId: String
)

@Serializable
data class JellyfinUserDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String
)

@Serializable
data class JellyfinQuickConnectResult(
    @SerialName("Secret") val secret: String,
    @SerialName("Code") val code: String,
    @SerialName("Authenticated") val authenticated: Boolean = false
)

@Serializable
data class JellyfinQuickConnectAuthRequest(
    @SerialName("Secret") val secret: String
)

@Serializable
data class JellyfinItemsResponse(
    @SerialName("Items") val items: List<JellyfinItemDto> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int = 0,
    @SerialName("StartIndex") val startIndex: Int = 0
)

@Serializable
data class JellyfinItemDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String = "",
    @SerialName("AlbumId") val albumId: String? = null,
    @SerialName("Album") val album: String? = null,
    @SerialName("AlbumArtist") val albumArtist: String? = null,
    @SerialName("Artists") val artists: List<String> = emptyList(),
    @SerialName("ArtistItems") val artistItems: List<JellyfinNameIdDto> = emptyList(),
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("Container") val container: String? = null,
    @SerialName("NormalizationGain") val normalizationGain: Float? = null,
    @SerialName("CommunityRating") val communityRating: Float? = null,
    @SerialName("ChildCount") val childCount: Int? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("AlbumPrimaryImageTag") val albumPrimaryImageTag: String? = null,
    @SerialName("UserData") val userData: JellyfinUserDataDto? = null,
    @SerialName("MediaSources") val mediaSources: List<JellyfinMediaSourceDto> = emptyList()
)

@Serializable
data class JellyfinNameIdDto(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String
)

@Serializable
data class JellyfinUserDataDto(
    @SerialName("IsFavorite") val isFavorite: Boolean = false,
    @SerialName("PlayCount") val playCount: Int = 0,
    @SerialName("Rating") val rating: Float? = null
)

@Serializable
data class JellyfinMediaSourceDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("Bitrate") val bitrate: Int? = null,
    @SerialName("NormalizationGain") val normalizationGain: Float? = null
)

@Serializable
data class JellyfinCreatePlaylistRequest(
    @SerialName("Name") val name: String,
    @SerialName("Ids") val ids: List<String>,
    @SerialName("UserId") val userId: String,
    @SerialName("MediaType") val mediaType: String = "Audio"
)

@Serializable
data class JellyfinCreatePlaylistResponse(
    @SerialName("Id") val id: String
)

@Serializable
data class JellyfinPlaybackInfoReport(
    @SerialName("ItemId") val itemId: String,
    @SerialName("PositionTicks") val positionTicks: Long,
    @SerialName("IsPaused") val isPaused: Boolean = false
)

@Serializable
data class JellyfinGeneralCommandPayload(
    @SerialName("Name") val name: String = "DisplayMessage",
    @SerialName("Arguments") val arguments: Map<String, String> = emptyMap()
)

@Serializable
data class JellyfinDisplayPreferencesDto(
    @SerialName("Id") val id: String? = null,
    @SerialName("CustomPrefs") val customPrefs: Map<String, String> = emptyMap(),
    @SerialName("Client") val client: String? = null
)
