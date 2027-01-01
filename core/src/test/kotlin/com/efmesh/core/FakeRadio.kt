// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core

import com.efmesh.core.proto.FrameDecoder
import com.efmesh.core.proto.Framing
import com.efmesh.core.radio.applying
import com.efmesh.core.rules.B64
import com.efmesh.core.rules.Snapshot
import com.google.protobuf.ByteString
import org.meshtastic.proto.AdminProtos.AdminMessage
import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ChannelProtos.ChannelSettings
import org.meshtastic.proto.ChannelProtos.ModuleSettings
import org.meshtastic.proto.ConfigProtos.Config
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig
import org.meshtastic.proto.Portnums.PortNum
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Channel helper like the JS tests' ch(index, role, name, psk, prec, extra). */
fun ch(index: Int, role: Int, name: String, psk: ByteArray, prec: Int = 0, uplink: Boolean = false, downlink: Boolean = false): Channel =
    Channel.newBuilder().setIndex(index).setRoleValue(role).setSettings(ChannelSettings.newBuilder().setName(name).setPsk(ByteString.copyFrom(psk))
        .setUplinkEnabled(uplink).setDownlinkEnabled(downlink).setModuleSettings(ModuleSettings.newBuilder().setPositionPrecision(prec))).build()

fun bytes(n: Int, fill: Int) = ByteArray(n) { fill.toByte() }
fun b64(s: String) = B64.decode(s)

const val NODE = 0x1234abcd
const val FRIEND = 0x0badbeef

/** A node's code (public key) as the fake radio hands it out: 32 bytes derived from the node number. */
fun codeOf(num: Int): ByteString = ByteString.copyFrom(ByteArray(32) { (num ushr ((it % 4) * 8)).toByte() })

/** A fresh 2.8 node out of the box (fakeconfignode.js freshNodeState): LongTurbo, telemetry off, one default channel. */
fun freshNode(channels: List<Channel?> = listOf(ch(0, 1, "", byteArrayOf(1))), hwModel: Int = MeshProtos.HardwareModel.HELTEC_V3_VALUE, hasWifi: Boolean? = null,
              mqtt: ModuleConfig.MQTTConfig = ModuleConfig.MQTTConfig.getDefaultInstance()) = Snapshot(
    myNodeNum = NODE, firmwareVersion = "2.8.3.65961e2", hwModel = hwModel, hasWifi = hasWifi,
    lora = Config.LoRaConfig.newBuilder().setUsePreset(true).setModemPreset(Config.LoRaConfig.ModemPreset.LONG_TURBO).setRegion(Config.LoRaConfig.RegionCode.US).setHopLimit(3).setTxEnabled(true).build(),
    device = Config.DeviceConfig.newBuilder().setRole(Config.DeviceConfig.Role.CLIENT).build(),
    telemetry = ModuleConfig.TelemetryConfig.newBuilder().setDeviceTelemetryEnabled(false).build(),
    externalNotification = ModuleConfig.ExternalNotificationConfig.newBuilder().setEnabled(true).build(),
    mqtt = mqtt, channels = channels,
)

/**
 * Fake Meshtastic radio on a local TCP port, speaking the real 0x94C3 framing: answers want_config from
 * an editable [state], applies admin writes on commit (as firmware does), hands out a session passkey,
 * acks texts. No device, no radio, nothing transmitted.
 */
class FakeRadio(@Volatile var state: Snapshot = freshNode(), private val requirePasskey: Boolean = true) : AutoCloseable {
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort
    val received = java.util.concurrent.CopyOnWriteArrayList<MeshProtos.ToRadio>()
    val texts = java.util.concurrent.CopyOnWriteArrayList<Triple<Int, Int, String>>() // to, channel, text
    val positions = java.util.concurrent.CopyOnWriteArrayList<Pair<MeshProtos.MeshPacket, MeshProtos.Position>>()
    @Volatile var commits = 0
    /** Times the radio would save and restart: each commit, and each set_owner outside a transaction (firmware saveChanges). */
    @Volatile var restarts = 0
    @Volatile var rejectedForPasskey = 0
    @Volatile var owner: MeshProtos.User = MeshProtos.User.newBuilder().setId("!%08x".format(NODE)).setLongName("Test Node").setShortName("TEST").build()
    /** Ack texts: null = no ack, else the routing error to answer with. */
    @Volatile var ackWith: MeshProtos.Routing.Error? = MeshProtos.Routing.Error.NONE
    private val passkey = ByteString.copyFrom(bytes(8, 0x5a))
    private var pending: MutableList<AdminMessage>? = null
    @Volatile private var client: Socket? = null
    @Volatile var connections = 0
    /** The firmware's phone limits (PhoneAPI): 0 = off (default), else refuse a text / drop a position sooner than this after the last. */
    @Volatile var textLimitMs = 0L
    @Volatile var positionLimitMs = 0L
    @Volatile var rateLimited = 0
    private var lastTextMs = 0L
    private var lastPositionMs = 0L
    val textTimes = java.util.concurrent.CopyOnWriteArrayList<Long>()
    val positionTimes = java.util.concurrent.CopyOnWriteArrayList<Long>()
    /**
     * Processing delay before the next text / position is looked at (one entry per packet, then none): the firmware
     * takes the limit from when it PROCESSES a packet (millis()), which can lag the hand-over (APPS-RESULTS bug 4).
     * The serve thread sleeps, so packets behind it wait too, as in the firmware's single loop.
     */
    val textDelays = java.util.concurrent.ConcurrentLinkedQueue<Long>()
    val positionDelays = java.util.concurrent.ConcurrentLinkedQueue<Long>()
    /** Firmware MeshService::sendToMesh / PhoneAPI: a QueueStatus naming each packet once processed (refused ones too). */
    @Volatile var sendQueueStatus = true
    /** QueueStatus.res for text packets (0 = taken; anything else = the radio's queue refused it). */
    @Volatile var queueRes = 0

    init {
        thread(isDaemon = true, name = "fake-radio") {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                client = s; connections++
                thread(isDaemon = true) { serve(s) }
            }
        }
    }

    /** Hand the phone an MQTT client proxy message, as the firmware does with proxy_to_client on. */
    fun pushProxy(m: MeshProtos.MqttClientProxyMessage) {
        val s = client ?: return
        send(s.getOutputStream(), MeshProtos.FromRadio.newBuilder().setMqttClientProxyMessage(m))
    }

    /** Hand the phone any FromRadio frame (tests of junk or out-of-range fields). */
    fun pushFrame(b: MeshProtos.FromRadio.Builder) {
        val s = client ?: return
        send(s.getOutputStream(), b)
    }

    /** want_config requests answered so far; once this reaches [answerWantConfigs] the radio ignores further ones (a lost download). */
    @Volatile var wantConfigs = 0
    @Volatile var answerWantConfigs = Int.MAX_VALUE
    /** Every want_config as (connection number, nonce), in order. */
    val wantConfigLog = java.util.concurrent.CopyOnWriteArrayList<Pair<Int, Int>>()
    /** A real radio restarts on commit: say "rebooted" and drop the link, as the firmware does. */
    @Volatile var rebootOnCommit = false
    /** A hung radio: it reads but answers nothing at all (not even heartbeats). */
    @Volatile var silent = false
    val heartbeats = java.util.concurrent.CopyOnWriteArrayList<Int>()

    /** Hand the phone a packet the radio heard (as the firmware forwards received packets). */
    fun pushPacket(p: MeshProtos.MeshPacket) {
        val s = client ?: return
        send(s.getOutputStream(), MeshProtos.FromRadio.newBuilder().setPacket(p))
    }

    /** Extra entries of the radio's node list, sent with the config download (after "Friend"). */
    @Volatile var extraNodes: List<MeshProtos.NodeInfo> = emptyList()

    /** "Friend" in the node list; [friendHasCode] = false: the radio has no public key for it yet. */
    @Volatile var friendHasCode = true
    private fun friendUser(): MeshProtos.User = MeshProtos.User.newBuilder().setLongName("Friend").setShortName("FR")
        .apply { if (friendHasCode) publicKey = codeOf(FRIEND) }.build()

    /**
     * Radios this radio has no code for: a DM to one is refused with PKI_SEND_FAIL_PUBLIC_KEY (Router.cpp, 2.7.26+ and
     * EF 2.8: "refuse legacy DM"), nothing on air. A NodeInfo reply from it (see [nodeInfoReplies]) takes it off.
     */
    val noCodeFor: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Answer a NodeInfo request (want_response) to another radio with its NodeInfo, code included, this much later; null = it never answers. */
    @Volatile var nodeInfoReplyMs: Long? = 40
    /** NodeInfo requests the phone sent to other radios, in order. */
    val nodeInfoRequests = java.util.concurrent.CopyOnWriteArrayList<MeshProtos.MeshPacket>()
    /** DMs refused for a missing code. */
    @Volatile var refusedNoCode = 0

    /** Proxy messages the phone gave the radio (downlink). */
    val proxyIn: List<MeshProtos.MqttClientProxyMessage> get() = received.filter { it.hasMqttClientProxyMessage() }.map { it.mqttClientProxyMessage }

    /** Drop the current connection, as a radio does when it restarts. */
    fun dropClient() { client?.close() }

    override fun close() { server.close(); client?.close() }

    private fun serve(s: Socket) {
        val out = s.getOutputStream(); val dec = FrameDecoder()
        val buf = ByteArray(2048)
        try {
            val inp = s.getInputStream()
            while (true) {
                val n = inp.read(buf); if (n < 0) break
                for (f in dec.push(buf.copyOf(n))) handle(MeshProtos.ToRadio.parseFrom(f), out)
            }
        } catch (_: Exception) {} finally { s.close() }
    }

    private fun send(out: OutputStream, b: MeshProtos.FromRadio.Builder) = synchronized(out) { out.write(Framing.encode(b.build().toByteArray())); out.flush() }

    /**
     * The firmware's two-phase nonces (spec/PROTOCOL.md section 2): 69420 = everything but the other nodes, 69421 = no
     * my_info and no settings, our own NodeInfo then every other one; any other nonce = the legacy single dump.
     */
    private fun serveConfig(out: OutputStream, nonce: Int) {
        val st = state
        val fr = { MeshProtos.FromRadio.newBuilder() }
        out.write("DEBUG | phone api up\r\n".toByteArray())
        val nodesOnly = nonce == 69421; val configOnly = nonce == 69420
        if (!nodesOnly) {
            send(out, fr().setMyInfo(MeshProtos.MyNodeInfo.newBuilder().setMyNodeNum(st.myNodeNum!!)))
            val meta = MeshProtos.DeviceMetadata.newBuilder().setFirmwareVersion(st.firmwareVersion).setHwModelValue(st.hwModel)
            st.hasWifi?.let { meta.hasWifi = it }
            send(out, fr().setMetadata(meta))
        }
        send(out, fr().setNodeInfo(MeshProtos.NodeInfo.newBuilder().setNum(st.myNodeNum!!).setUser(owner)))
        if (nodesOnly) {
            send(out, fr().setNodeInfo(MeshProtos.NodeInfo.newBuilder().setNum(FRIEND).setUser(friendUser())))
            for (n in extraNodes) send(out, fr().setNodeInfo(n))
            send(out, fr().setConfigCompleteId(nonce))
            return
        }
        if (!configOnly) {
            send(out, fr().setNodeInfo(MeshProtos.NodeInfo.newBuilder().setNum(FRIEND).setUser(friendUser())))
            for (n in extraNodes) send(out, fr().setNodeInfo(n))
        }
        for (c in listOf(Config.newBuilder().setLora(st.lora), Config.newBuilder().setDevice(st.device), Config.newBuilder().setPosition(st.position),
                         Config.newBuilder().setDisplay(st.display), Config.newBuilder().setNetwork(st.network)))
            send(out, fr().setConfig(c))
        for (m in listOf(ModuleConfig.newBuilder().setMqtt(st.mqtt), ModuleConfig.newBuilder().setTelemetry(st.telemetry), ModuleConfig.newBuilder().setStoreForward(st.storeForward),
                         ModuleConfig.newBuilder().setNeighborInfo(st.neighborInfo), ModuleConfig.newBuilder().setExternalNotification(st.externalNotification)))
            send(out, fr().setModuleConfig(m))
        for (i in 0 until 8) send(out, fr().setChannel(st.channel(i) ?: Channel.newBuilder().setIndex(i).setRoleValue(0).build()))
        send(out, fr().setConfigCompleteId(nonce))
    }

    private fun reply(out: OutputStream, port: PortNum, payload: ByteString, requestId: Int, from: Int = state.myNodeNum!!) =
        send(out, MeshProtos.FromRadio.newBuilder().setPacket(MeshProtos.MeshPacket.newBuilder().setFrom(from).setTo(state.myNodeNum!!).setId(requestId xor 0x7777)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(port).setPayload(payload).setRequestId(requestId))))

    private fun handle(m: MeshProtos.ToRadio, out: OutputStream) {
        received += m
        if (silent) return
        when (m.payloadVariantCase) {
            MeshProtos.ToRadio.PayloadVariantCase.WANT_CONFIG_ID -> {
                wantConfigLog += connections to m.wantConfigId
                if (wantConfigs++ < answerWantConfigs) serveConfig(out, m.wantConfigId)
            }
            // PhoneAPI: a heartbeat with nonce != 1 is answered with a queue status (nonce 1 = broadcast NodeInfo instead).
            MeshProtos.ToRadio.PayloadVariantCase.HEARTBEAT -> {
                heartbeats += m.heartbeat.nonce
                if (m.heartbeat.nonce != 1) send(out, MeshProtos.FromRadio.newBuilder().setQueueStatus(MeshProtos.QueueStatus.newBuilder().setFree(16).setMaxlen(16)))
            }
            MeshProtos.ToRadio.PayloadVariantCase.PACKET -> {
                val p = m.packet; val d = p.decoded
                when (d.portnum) {
                    PortNum.ADMIN_APP -> admin(AdminMessage.parseFrom(d.payload), p, out)
                    PortNum.TEXT_MESSAGE_APP -> {
                        textDelays.poll()?.let { Thread.sleep(it) }
                        val now = System.currentTimeMillis()
                        if (textLimitMs > 0 && lastTextMs != 0L && now - lastTextMs < textLimitMs) { refuseRateLimited(out, p); return } // PhoneAPI: one text per 2 s
                        if (p.to != -1 && p.to in noCodeFor) { // Router.cpp: "Unknown public key ... refuse legacy DM"
                            refusedNoCode++
                            queueStatus(out, p)
                            reply(out, PortNum.ROUTING_APP, MeshProtos.Routing.newBuilder().setErrorReason(MeshProtos.Routing.Error.PKI_SEND_FAIL_PUBLIC_KEY).build().toByteString(), p.id)
                            return
                        }
                        lastTextMs = now; textTimes += now
                        texts += Triple(p.to, p.channel, d.payload.toStringUtf8())
                        queueStatus(out, p, queueRes)
                        ackWith?.let { e -> reply(out, PortNum.ROUTING_APP, MeshProtos.Routing.newBuilder().setErrorReason(e).build().toByteString(), p.id,
                            from = if (p.to == -1) state.myNodeNum!! else p.to) }
                    }
                    PortNum.POSITION_APP -> {
                        positionDelays.poll()?.let { Thread.sleep(it) }
                        val now = System.currentTimeMillis()
                        if (positionLimitMs > 0 && lastPositionMs != 0L && now - lastPositionMs < positionLimitMs) { refuseRateLimited(out, p); return } // one per 10 s
                        lastPositionMs = now; positionTimes += now
                        positions += p to MeshProtos.Position.parseFrom(d.payload)
                        queueStatus(out, p)
                    }
                    PortNum.NODEINFO_APP -> {
                        queueStatus(out, p)
                        if (p.to != -1 && p.to != state.myNodeNum && d.wantResponse) {
                            nodeInfoRequests += p
                            val wait = nodeInfoReplyMs
                            if (wait != null) thread(isDaemon = true) {
                                Thread.sleep(wait)
                                noCodeFor -= p.to
                                val u = (if (p.to == FRIEND) friendUser().toBuilder() else MeshProtos.User.newBuilder().setLongName("Radio %04x".format(p.to and 0xffff)))
                                    .setId("!%08x".format(p.to)).setPublicKey(codeOf(p.to)).build()
                                pushPacket(MeshProtos.MeshPacket.newBuilder().setFrom(p.to).setTo(state.myNodeNum!!).setChannel(p.channel).setId(p.id xor 0x5555)
                                    .setDecoded(MeshProtos.Data.newBuilder().setPortnum(PortNum.NODEINFO_APP).setPayload(u.toByteString()).setRequestId(p.id)).build())
                            }
                        }
                    }
                    else -> queueStatus(out, p)
                }
            }
            else -> Unit
        }
    }

    private fun queueStatus(out: OutputStream, p: MeshProtos.MeshPacket, res: Int = 0) {
        if (sendQueueStatus) send(out, MeshProtos.FromRadio.newBuilder().setQueueStatus(MeshProtos.QueueStatus.newBuilder().setRes(res).setFree(15).setMaxlen(16).setMeshPacketId(p.id)))
    }

    /** PhoneAPI's refusal: a QueueStatus (res 0) for the packet, then a Routing RATE_LIMIT_EXCEEDED from our own node; nothing goes on air. */
    private fun refuseRateLimited(out: OutputStream, p: MeshProtos.MeshPacket) {
        rateLimited++
        queueStatus(out, p)
        reply(out, PortNum.ROUTING_APP, MeshProtos.Routing.newBuilder().setErrorReason(MeshProtos.Routing.Error.RATE_LIMIT_EXCEEDED).build().toByteString(), p.id)
    }

    /** Answer admin writes as the firmware does: a Routing ack (NONE) or a refusal; null = stay silent (test). */
    @Volatile var ackAdmin = true
    /** Extra refusals for tests: return an error to refuse that write. */
    @Volatile var refuse: (AdminMessage) -> MeshProtos.Routing.Error? = { null }
    val refusedWrites = java.util.concurrent.CopyOnWriteArrayList<AdminMessage>()

    private fun answer(out: OutputStream, p: MeshProtos.MeshPacket, e: MeshProtos.Routing.Error) {
        if (ackAdmin && p.wantAck) reply(out, PortNum.ROUTING_APP, MeshProtos.Routing.newBuilder().setErrorReason(e).build().toByteString(), p.id)
    }

    /** The firmware's nanopb buffers (module_config.options max_size, NUL included): a longer string fails the decode of the whole write. */
    private fun overflows(a: AdminMessage): Boolean = a.hasSetModuleConfig() && a.setModuleConfig.hasMqtt() && a.setModuleConfig.mqtt.let {
        it.address.toByteArray().size > 63 || it.username.toByteArray().size > 63 || it.password.toByteArray().size > 31 || it.root.toByteArray().size > 31
    }

    private fun admin(a: AdminMessage, p: MeshProtos.MeshPacket, out: OutputStream) {
        val isSet = a.payloadVariantCase in setOf(AdminMessage.PayloadVariantCase.SET_CHANNEL, AdminMessage.PayloadVariantCase.SET_CONFIG,
            AdminMessage.PayloadVariantCase.SET_MODULE_CONFIG, AdminMessage.PayloadVariantCase.SET_OWNER)
        if (isSet && requirePasskey && a.sessionPasskey != passkey) { rejectedForPasskey++; answer(out, p, MeshProtos.Routing.Error.ADMIN_BAD_SESSION_KEY); return }
        if (overflows(a)) { refusedWrites += a; answer(out, p, MeshProtos.Routing.Error.NO_RESPONSE); return } // "string overflow", Routing error 8
        refuse(a)?.let { e -> refusedWrites += a; answer(out, p, e); return }
        if (!a.hasGetOwnerRequest()) answer(out, p, MeshProtos.Routing.Error.NONE) // a get_x answers with its response instead
        when (a.payloadVariantCase) {
            AdminMessage.PayloadVariantCase.GET_OWNER_REQUEST ->
                reply(out, PortNum.ADMIN_APP, AdminMessage.newBuilder().setGetOwnerResponse(owner).setSessionPasskey(passkey).build().toByteString(), p.id)
            AdminMessage.PayloadVariantCase.BEGIN_EDIT_SETTINGS -> pending = mutableListOf()
            AdminMessage.PayloadVariantCase.COMMIT_EDIT_SETTINGS -> {
                var s = state
                for (w in pending ?: emptyList()) if (w.hasSetOwner()) owner = w.setOwner else s = s.applying(w)
                state = s.copy(channels = s.channels.map { c -> c?.takeIf { it.roleValue != 0 } }); pending = null; commits++; restarts++
                if (rebootOnCommit) { send(out, MeshProtos.FromRadio.newBuilder().setRebooted(true)); client?.close() }
            }
            AdminMessage.PayloadVariantCase.SET_OWNER -> { val q = pending; if (q != null) q += a else { owner = a.setOwner; restarts++ } }
            else -> if (isSet) { val q = pending; if (q != null) q += a else state = state.applying(a) }
        }
    }
}
