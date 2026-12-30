// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.radio

import com.efmesh.core.rules.Snapshot
import org.meshtastic.proto.MeshProtos

/** Where the link is, in words the UI can map to plain language. */
sealed interface Link {
    data object Idle : Link
    data class Connecting(val attempt: Int) : Link
    /** Connected, reading the radio's settings (want_config). */
    data object Downloading : Link
    data object Ready : Link
    /** Lost the radio; will try again after [retryInMs]. */
    data class Lost(val reason: String, val attempt: Int, val retryInMs: Long) : Link
    data object Closed : Link
}

/** One radio we have heard of (ourselves included). Times are epoch milliseconds. */
data class NodeEntry(
    val num: Int,
    val user: MeshProtos.User? = null,
    val position: MeshProtos.Position? = null,
    /** Local channel index the last position came in on (squad = exact), or null when unknown / from the node DB. */
    val positionChannel: Int? = null,
    val positionTimeMs: Long? = null,
    val lastHeardMs: Long? = null,
    val snr: Float? = null,
    val hopsAway: Int? = null,
    /** Battery percent from device metrics (101 = plugged in), or null when the radio never said. */
    val batteryLevel: Int? = null,
    /**
     * Local channel index -> when we last heard this radio on that channel (any packet the radio could read with
     * that channel's key, direct messages excluded). Squad membership comes from here, never from the channel of
     * the last packet (TROUBLESHOOT-AUDIT G3).
     */
    val heardOnChannelMs: Map<Int, Long> = emptyMap(),
    /** Local channel index -> the last position that came on it, so a rough forest-chat copy never replaces the squad's exact one. */
    val positionsByChannel: Map<Int, ChannelFix> = emptyMap(),
) {
    val name: String get() = user?.longName?.ifEmpty { null } ?: user?.shortName?.ifEmpty { null } ?: idString(num)
    val latitude: Double? get() = position?.takeIf { it.hasLatitudeI() && it.latitudeI != 0 }?.latitudeI?.let { it / 1e7 }
    val longitude: Double? get() = position?.takeIf { it.hasLongitudeI() && it.longitudeI != 0 }?.longitudeI?.let { it / 1e7 }

    companion object { fun idString(num: Int) = "!%08x".format(num) }
}

/** A position as it came on one channel, and when it arrived (epoch ms). */
data class ChannelFix(val position: MeshProtos.Position, val timeMs: Long)

/** Everything the app knows about the connected radio. Built from the config download, then kept current. */
data class RadioState(
    val snapshot: Snapshot = Snapshot(),
    val owner: MeshProtos.User? = null,
    val nodes: Map<Int, NodeEntry> = emptyMap(),
    /** True once config_complete_id for our nonce arrived. */
    val configComplete: Boolean = false,
    val rebootCount: Int = 0,
) {
    val myNodeNum: Int? get() = snapshot.myNodeNum
    val me: NodeEntry? get() = myNodeNum?.let { nodes[it] }
    /** Our own radio's battery percent (101 = plugged in), or null. */
    val batteryLevel: Int? get() = me?.batteryLevel
}

/**
 * A text's delivery state (spec/PROTOCOL.md "Delivery states"). Direct messages: SENT, DELIVERED (the addressee's own
 * radio acked) or NOT_DELIVERED. Squad and forest-chat texts (broadcasts) have no addressee to ack them: HEARD (our
 * radio heard another radio repeat it), NOT_REPEATED (the radio gave up hearing no repeat; friends nearby may still
 * have it) or NOT_SENT (the radio refused it), never NOT_DELIVERED.
 */
enum class Delivery { SENDING, SENT, DELIVERED, NOT_DELIVERED, HEARD, NOT_REPEATED, NOT_SENT }

/** A text in a conversation. [channel] is the local channel index; [to] is BROADCAST for channel chat. */
data class ChatMessage(
    val packetId: Int,
    val from: Int,
    val to: Int,
    val channel: Int,
    val text: String,
    val timeMs: Long,
    val mine: Boolean,
    val delivery: Delivery? = null,
    val failReason: String? = null,
) {
    val isDirect: Boolean get() = to != RadioSession.BROADCAST
}
