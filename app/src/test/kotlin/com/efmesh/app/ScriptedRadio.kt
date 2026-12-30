// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.core.radio.RadioTransport
import com.efmesh.core.rules.Snapshot
import kotlinx.coroutines.channels.Channel
import org.meshtastic.proto.ChannelProtos
import org.meshtastic.proto.MeshProtos
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A radio in memory for app tests: answers each want_config with [snap] (my_info, own NodeInfo, the 8 channels,
 * config_complete with the same nonce), records everything the phone sends, acks nothing else. No device, nothing sent.
 */
class ScriptedRadio(private val snap: Snapshot) : RadioTransport {
    override val label = "scripted"
    val sent = CopyOnWriteArrayList<MeshProtos.ToRadio>()
    private val inbox = Channel<ByteArray>(Channel.UNLIMITED)
    val packets: List<MeshProtos.MeshPacket> get() = sent.filter { it.hasPacket() }.map { it.packet }

    override suspend fun open() {}
    override suspend fun receive(): ByteArray = inbox.receive()
    override fun close() { inbox.close() }
    override suspend fun send(toRadio: ByteArray) {
        val m = MeshProtos.ToRadio.parseFrom(toRadio); sent += m
        if (!m.hasWantConfigId()) return
        val fr = { MeshProtos.FromRadio.newBuilder() }
        if (m.wantConfigId != 69421) {
            push(fr().setMyInfo(MeshProtos.MyNodeInfo.newBuilder().setMyNodeNum(snap.myNodeNum!!)))
            push(fr().setMetadata(MeshProtos.DeviceMetadata.newBuilder().setFirmwareVersion(snap.firmwareVersion ?: "2.8.4")))
            for (i in 0 until 8) push(fr().setChannel(snap.channel(i) ?: ChannelProtos.Channel.newBuilder().setIndex(i).setRoleValue(0).build()))
        }
        push(fr().setConfigCompleteId(m.wantConfigId))
    }
    private fun push(b: MeshProtos.FromRadio.Builder) { inbox.trySend(b.build().toByteArray()) }
}
