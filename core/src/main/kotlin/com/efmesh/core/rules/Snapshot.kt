// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.rules

import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ConfigProtos.Config
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig

/**
 * What the rules read from a radio: the same shape as efmesh-setup's snapshot (client.js readSnapshot).
 * Missing sections are the protobuf defaults, exactly like `snap.x ?? {}` in the JS.
 * [channels] is indexed by channel index (0..7); a null entry means "never reported".
 */
data class Snapshot(
    val firmwareVersion: String? = null,
    val hwModel: Int = 0,
    val hasWifi: Boolean? = null,
    val myNodeNum: Int? = null,
    val lora: Config.LoRaConfig = Config.LoRaConfig.getDefaultInstance(),
    val device: Config.DeviceConfig = Config.DeviceConfig.getDefaultInstance(),
    val position: Config.PositionConfig = Config.PositionConfig.getDefaultInstance(),
    val display: Config.DisplayConfig = Config.DisplayConfig.getDefaultInstance(),
    val network: Config.NetworkConfig = Config.NetworkConfig.getDefaultInstance(),
    val telemetry: ModuleConfig.TelemetryConfig = ModuleConfig.TelemetryConfig.getDefaultInstance(),
    val mqtt: ModuleConfig.MQTTConfig = ModuleConfig.MQTTConfig.getDefaultInstance(),
    val storeForward: ModuleConfig.StoreForwardConfig = ModuleConfig.StoreForwardConfig.getDefaultInstance(),
    val neighborInfo: ModuleConfig.NeighborInfoConfig = ModuleConfig.NeighborInfoConfig.getDefaultInstance(),
    val externalNotification: ModuleConfig.ExternalNotificationConfig = ModuleConfig.ExternalNotificationConfig.getDefaultInstance(),
    val channels: List<Channel?> = emptyList(),
) {
    fun channel(i: Int): Channel? = channels.getOrNull(i)

    /** Live channels (role != DISABLED), in index order. */
    val liveChannels: List<Channel> get() = channels.filterNotNull().filter { it.roleValue != 0 }.sortedBy { it.index }
}
