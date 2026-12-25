package org.viptv.app.cast

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.JsonObject
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.artFor
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.format.decodeHtmlEntities
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal const val CAST_NAMESPACE = "urn:x-cast:org.viptv.cast"
internal const val DEFAULT_MEDIA_RECEIVER = "CC1AD845"

@Immutable
internal data class CastDevice(val name: String)

internal fun castReceiver(friendlyName: String?): CastDevice =
    CastDevice(friendlyName?.let(::decodeHtmlEntities)?.trim()?.takeIf { it.isNotEmpty() } ?: "TV")

@Immutable
internal sealed interface CastLink {
    data object None : CastLink
    data object Available : CastLink
    data class Connecting(val device: CastDevice) : CastLink
    data class Connected(val device: CastDevice) : CastLink
}

internal val CastLink.device: CastDevice? get() = when (this) {
    is CastLink.Connecting -> device
    is CastLink.Connected -> device
    else -> null
}

internal val CastLink.accessibleName: String get() = when (this) {
    is CastLink.Connecting -> "Connecting to ${device.name}"
    is CastLink.Connected -> "Casting to ${device.name}"
    else -> "Cast"
}

@Immutable
internal data class CastProgramme(val title: String, val time: String, val progress: Float)

@Immutable
internal data class CastTarget(
    val card: Card,
    val source: SourceCandidate? = null,
    val channelId: String? = null,
    val number: String? = null,
    val programme: CastProgramme? = null,
) {
    val live: Boolean get() = channelId != null
    val heading: String get() = if (number != null) "$number · ${card.title}" else card.title
    val art: String? get() = if (live) card.logo ?: card.poster else card.artFor(PictureFrame.Wide).firstOrNull()?.url
    fun sameMedia(other: CastTarget?): Boolean = other != null && card.identity.id == other.card.identity.id && channelId == other.channelId
}

@Immutable
internal data class CastTrack(val id: Long, val label: String, val text: Boolean, val image: Boolean = false, val active: Boolean = false)

internal interface CastKeepAlive {
    suspend fun renew()
    suspend fun firstFrame()
    suspend fun progress(positionMillis: Long, durationMillis: Long?, ended: Boolean)
}

internal class CastLease(
    val playbackId: String,
    val url: String,
    val mimeType: String?,
    val live: Boolean,
    val durationMillis: Long?,
    val customData: JsonObject,
    val renewSeconds: Long = 20,
    val art: String? = null,
    val keepAlive: CastKeepAlive? = null,
    private val release: suspend () -> Unit,
) {
    suspend fun release() = release.invoke()
}

@Immutable
internal data class CastLoad(
    val playbackId: String,
    val url: String,
    val mimeType: String,
    val live: Boolean,
    val title: String,
    val subtitle: String?,
    val art: String?,
    val positionMillis: Long?,
    val durationMillis: Long?,
    val customData: JsonObject,
    val defaultReceiver: Boolean = false,
)

internal sealed interface CastEvent {
    data class Facts(val client: JsonObject) : CastEvent
    data class Status(val positionMillis: Long?, val durationMillis: Long?, val playing: Boolean?, val volume: Float?, val muted: Boolean?,
        val tracks: List<CastTrack>? = null) : CastEvent
    data class FirstFrame(val playbackId: String?) : CastEvent
    data class LoadFailed(val playbackId: String?) : CastEvent
    data class PlayingFor(val playbackId: String?, val profileId: String, val profileName: String, val title: String, val playing: Boolean = true,
        val server: ServerIdentity? = null) : CastEvent
    data object Finished : CastEvent
    data object Ended : CastEvent
    data class LeaseLost(val playbackId: String?, val code: String?) : CastEvent
    data class ChannelStep(val step: Int) : CastEvent
    data class Lost(val otherSender: Boolean) : CastEvent
}

@Immutable
internal sealed interface CastPhase {
    data object Preparing : CastPhase
    data object Playing : CastPhase
    data object Disconnected : CastPhase
    data class OtherProfile(val profileName: String, val title: String) : CastPhase
    data object ChannelFailed : CastPhase
    data object Unplayable : CastPhase
    data class Refused(val message: String) : CastPhase
}

@Immutable
internal data class CastSession(
    val device: CastDevice,
    val target: CastTarget,
    val phase: CastPhase = CastPhase.Preparing,
    val positionMillis: Long? = null,
    val durationMillis: Long? = null,
    val playing: Boolean = true,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val tracks: List<CastTrack> = emptyList(),
    val channels: List<CastTarget> = emptyList(),
) {
    val castingLine: String get() = when (phase) {
        CastPhase.Disconnected -> "Disconnected from ${device.name}"
        is CastPhase.OtherProfile -> "${device.name} is playing for ${phase.profileName}"
        CastPhase.Preparing -> "Preparing on TV"
        else -> "Casting to ${device.name}"
    }
    val failure: String? get() = when (phase) {
        CastPhase.ChannelFailed -> "${target.card.title} didn't start on ${device.name}."
        CastPhase.Unplayable -> "This source can't play on ${device.name}."
        is CastPhase.Refused -> phase.message
        else -> null
    }
}

@Immutable
internal data class CastState(
    val link: CastLink = CastLink.None,
    val session: CastSession? = null,
    val expanded: Boolean = false,
    val notice: String? = null,
) {
    val available: Boolean get() = link != CastLink.None
    val connected: Boolean get() = link is CastLink.Connected
    val onTvChannel: String? get() = session?.takeIf { it.phase != CastPhase.Disconnected && it.phase !is CastPhase.OtherProfile }?.target?.channelId
}
