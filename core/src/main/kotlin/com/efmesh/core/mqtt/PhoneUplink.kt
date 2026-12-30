// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.mqtt

import com.efmesh.core.radio.Link
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.rules.Checker
import com.efmesh.core.rules.EfMqtt
import com.efmesh.core.rules.Snapshot
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.meshtastic.proto.ChannelProtos.Channel as MeshChannel
import org.meshtastic.proto.ConfigProtos.Config.LoRaConfig.ModemPreset
import org.meshtastic.proto.MQTTProtos.ServiceEnvelope
import org.meshtastic.proto.MeshProtos.MqttClientProxyMessage
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig
import kotlin.math.min
import kotlin.random.Random

/** Why the phone uplink isn't running, or that it is. Plain enough for the Advanced screen. */
sealed interface UplinkStatus {
    data class Off(val why: OffReason) : UplinkStatus
    data object Connecting : UplinkStatus
    data object Connected : UplinkStatus
    data class Waiting(val reason: String, val retryInMs: Long) : UplinkStatus
}

enum class OffReason {
    /** The app's setting ("Share network health through my phone") or the build flag is off. */
    SETTING_OFF,
    /** No radio, or it hasn't finished sending its settings (the radio drops proxy messages before that). */
    NO_RADIO,
    /** The radio is set up on Wi-Fi: it sends over its own Wi-Fi (efmesh-setup checker wifiSet). */
    RADIO_ON_WIFI,
    /** MQTT or "MQTT via phone" (proxy_to_client_enabled) is off on the radio. */
    RADIO_PROXY_OFF,
    /** The radio's MQTT points somewhere else than EF Mesh's broker: the app only ever talks to that one. */
    NOT_EF_BROKER,
    /** The radio's MQTT has encryption off: it would hand over readable packets, so the phone carries nothing. */
    RADIO_NOT_ENCRYPTED,
}

/** What the uplink should do for one radio state; equal values mean "keep the connection you have". */
sealed interface UplinkPlan {
    data class Off(val why: OffReason) : UplinkPlan
    data class Run(val endpoint: MqttEndpoint, val root: String, val uplinkChannels: Set<String>, val mapReports: Boolean, val subscriptions: List<String>,
                   /** Topic channel name -> the channel hash its encrypted packets carry (checked in every envelope). */
                   val channelHashes: Map<String, Int> = emptyMap()) : UplinkPlan
}

/** Counters for tests and the debug log. Never message contents. */
data class UplinkStats(
    val fromRadio: Int = 0, val published: Int = 0,
    /** Topics the app won't publish (not an uplink channel of this radio, a squad, a DM). */
    val refused: Int = 0,
    /** Dropped because there was no broker connection for too long, or the queue was full. */
    val droppedOffline: Int = 0,
    val toRadio: Int = 0, val droppedDownlink: Int = 0, val connects: Int = 0,
)

/**
 * The phone uplink: Meshtastic's MQTT client proxy (spec/PROTOCOL.md section 7). The radio hands the phone each
 * MQTT message it would publish over Wi-Fi; this publishes it to EF Mesh's broker as given (topic, payload,
 * retained), and hands broker messages for subscribed topics back to the radio.
 *
 * Runs only when [allowed] (build flag && the user's setting), the radio is ready, its MQTT and "MQTT via phone"
 * are on, it is not set up on Wi-Fi, and its MQTT points at EF Mesh's broker. Then:
 * - publishes only topics under the radio's root for its own uplink channels that are public (never a squad, never
 *   PKI/DMs), plus map reports if the radio has them on;
 * - subscribes to `<root>/2/e/<channel>/+` for each downlink channel (+ PKI) and to nothing when downlink is off
 *   everywhere (the EF profile: uplink only);
 * - reconnects with exponential backoff (2 s .. 5 min, jittered); while offline, keeps at most [maxQueue] messages
 *   for at most [maxAgeMs], then drops them (the next report comes anyway);
 * - downlink: empty payloads dropped, hop_limit set to 0 so broker traffic is not re-flooded over the air, one
 *   message to the radio at a time and at most [maxDownlinkQueue] waiting.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneUplink(
    private val session: RadioSession,
    private val scope: CoroutineScope,
    private val allowed: StateFlow<Boolean>,
    private val connector: MqttConnector = MiniMqttConnector(),
    /** Where a radio's MQTT settings point. Default: EF Mesh's broker over TLS, or null (not EF's: don't connect). */
    private val endpointFor: (ModuleConfig.MQTTConfig) -> MqttEndpoint? = ::efEndpoint,
    /** The gateway login (EfMqtt: a release build injects the real one). */
    private val login: () -> Pair<String, String> = { EfMqtt.USERNAME to EfMqtt.password },
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxQueue: Int = 32,
    private val maxAgeMs: Long = 60_000,
    private val minBackoffMs: Long = 2_000,
    private val maxBackoffMs: Long = 300_000,
    /** A connection that lasted this long resets the backoff. */
    private val stableMs: Long = 30_000,
    private val maxDownlinkQueue: Int = 4,
    private val log: (String) -> Unit = {},
) {
    private val _status = MutableStateFlow<UplinkStatus>(UplinkStatus.Off(OffReason.NO_RADIO))
    val status: StateFlow<UplinkStatus> = _status.asStateFlow()
    private val _stats = MutableStateFlow(UplinkStats())
    val stats: StateFlow<UplinkStats> = _stats.asStateFlow()

    private class Queued(val msg: MqttClientProxyMessage, val atMs: Long)
    private val qLock = Mutex()
    private val queue = ArrayDeque<Queued>()
    private val wake = Channel<Unit>(1, BufferOverflow.DROP_OLDEST)
    @Volatile private var plan: UplinkPlan = UplinkPlan.Off(OffReason.NO_RADIO)
    private var job: Job? = null

    private fun bump(f: UplinkStats.() -> UplinkStats) { synchronized(_stats) { _stats.value = _stats.value.f() } }

    fun start() {
        check(job == null) { "already started" }
        job = scope.launch {
            launch { session.proxyFromRadio.collect { fromRadio(it) } }
            combine(allowed, session.link, session.state) { a, l, st -> decide(a, l == Link.Ready && st.configComplete, st.snapshot, endpointFor) }
                .distinctUntilChanged()
                .collectLatest { p ->
                    plan = p
                    if (p is UplinkPlan.Off) {
                        _status.value = UplinkStatus.Off(p.why)
                        qLock.withLock { if (queue.isNotEmpty()) { val n = queue.size; bump { copy(droppedOffline = droppedOffline + n) } }; queue.clear() }
                    } else run(p as UplinkPlan.Run)
                }
        }
    }

    fun stop() { job?.cancel(); job = null; _status.value = UplinkStatus.Off(OffReason.NO_RADIO) }

    private suspend fun fromRadio(m: MqttClientProxyMessage) {
        bump { copy(fromRadio = fromRadio + 1) }
        val p = plan
        if (p !is UplinkPlan.Run) { bump { copy(droppedOffline = droppedOffline + 1) }; return }
        val payload = if (m.payloadVariantCase == MqttClientProxyMessage.PayloadVariantCase.TEXT) m.text.toByteArray(Charsets.UTF_8) else m.data.toByteArray()
        if (!mayPublish(m.topic, payload, p)) { bump { copy(refused = refused + 1) }; log("phone uplink: not publishing ${topicKind(m.topic)}"); return }
        qLock.withLock {
            val now = clock()
            while (queue.isNotEmpty() && now - queue.first().atMs > maxAgeMs) { queue.removeFirst(); bump { copy(droppedOffline = droppedOffline + 1) } }
            queue.addLast(Queued(m, now))
            while (queue.size > maxQueue) { queue.removeFirst(); bump { copy(droppedOffline = droppedOffline + 1) } }
        }
        wake.trySend(Unit)
    }

    private suspend fun run(p: UplinkPlan.Run) {
        var attempt = 0
        while (true) {
            attempt++
            _status.value = UplinkStatus.Connecting
            val started = clock()
            var link: MqttLink? = null
            val reason = try {
                val who = login()
                link = connector.connect(p.endpoint, Mqtt.randomClientId(), who.first, who.second)
                bump { copy(connects = connects + 1) }
                _status.value = UplinkStatus.Connected
                log("phone uplink: connected to ${p.endpoint}")
                link.subscribe(p.subscriptions)
                serve(link)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { e.message ?: e.javaClass.simpleName } finally { link?.close() }
            if (clock() - started >= stableMs) attempt = 1
            val base = min(maxBackoffMs, minBackoffMs shl (min(attempt, 20) - 1))
            val wait = (base * (0.8 + 0.4 * Random.nextDouble())).toLong().coerceIn(minBackoffMs / 2, maxBackoffMs)
            _status.value = UplinkStatus.Waiting(reason, wait)
            log("phone uplink: $reason; again in ${wait / 1000} s")
            delay(wait)
        }
    }

    /** Publish the queue and pass downlink to the radio until the connection ends. Returns why it ended. */
    private suspend fun serve(link: MqttLink): String = coroutineScope {
        val downlink = Channel<MqttClientProxyMessage>(maxDownlinkQueue, BufferOverflow.DROP_LATEST)
        val toRadio = launch { for (m in downlink) { if (session.sendProxyToRadio(m)) bump { copy(toRadio = toRadio + 1) } else bump { copy(droppedDownlink = droppedDownlink + 1) } } }
        val fromBroker = launch {
            for (msg in link.incoming) {
                // Only what we subscribed to (none at all in the EF profile), whatever the broker sends (L8).
                val m = if (matchesAny(msg.topic, plan.let { it as? UplinkPlan.Run }?.subscriptions.orEmpty())) forRadio(msg) else null
                if (m == null || !downlink.trySend(m).isSuccess) bump { copy(droppedDownlink = droppedDownlink + 1) }
            }
        }
        try {
            while (true) {
                val next = qLock.withLock {
                    val now = clock()
                    while (queue.isNotEmpty() && now - queue.first().atMs > maxAgeMs) { queue.removeFirst(); bump { copy(droppedOffline = droppedOffline + 1) } }
                    queue.removeFirstOrNull()
                }
                if (next == null) {
                    if (link.closed.isCompleted) break
                    val ended = select<Boolean> { wake.onReceive { false }; link.closed.onAwait { true } }
                    if (ended) break else continue
                }
                val m = next.msg
                val payload = if (m.payloadVariantCase == MqttClientProxyMessage.PayloadVariantCase.TEXT) m.text.toByteArray(Charsets.UTF_8) else m.data.toByteArray()
                try { link.publish(m.topic, payload, m.retained) }
                catch (e: Exception) { qLock.withLock { queue.addFirst(next) }; throw e } // kept (until too old) for the next connection
                bump { copy(published = published + 1) }
            }
            link.closed.getCompleted()?.message ?: "the broker closed the connection"
        } finally { fromBroker.cancel(); toRadio.cancel(); downlink.close() }
    }

    companion object {
        const val TLS_PORT = 8883
        const val PLAIN_PORT = 1883

        /** host[:port] from the radio's address (IOS MqttClientProxyManager: a port in the address overrides the default). */
        fun hostPort(address: String, tls: Boolean): Pair<String, Int> {
            val a = address.trim()
            val i = a.lastIndexOf(':')
            if (i > 0 && a.indexOf(':') == i) a.substring(i + 1).toIntOrNull()?.let { return a.substring(0, i) to it }
            return a to if (tls) TLS_PORT else PLAIN_PORT
        }

        /** EF Mesh's broker, always over TLS with the system trust store; null for any other broker. */
        fun efEndpoint(c: ModuleConfig.MQTTConfig): MqttEndpoint? {
            val (host, given) = hostPort(c.address, true)
            if (!host.equals(EfMqtt.ADDRESS, ignoreCase = true)) return null
            // The plain-MQTT port with TLS can never connect (it would back off forever): EF's broker is TLS on 8883.
            val port = if (given == PLAIN_PORT) TLS_PORT else given
            return MqttEndpoint(EfMqtt.ADDRESS, port, tls = true)
        }

        /** The name the firmware puts in the topic for a channel (Channels::getName: a blank name is the preset's). */
        fun globalId(ch: MeshChannel, snap: Snapshot): String {
            val n = ch.settings.name
            if (n.isNotEmpty()) return n
            if (!snap.lora.usePreset) return "Custom"
            return PRESET_NAMES[snap.lora.modemPreset] ?: "Invalid"
        }

        /** DisplayFormatters::getModemPresetDisplayName (long names). */
        private val PRESET_NAMES = mapOf(
            ModemPreset.SHORT_TURBO to "ShortTurbo", ModemPreset.SHORT_SLOW to "ShortSlow", ModemPreset.SHORT_FAST to "ShortFast",
            ModemPreset.MEDIUM_SLOW to "MediumSlow", ModemPreset.MEDIUM_FAST to "MediumFast", ModemPreset.LONG_SLOW to "LongSlow",
            ModemPreset.LONG_FAST to "LongFast", ModemPreset.LONG_TURBO to "LongTurbo", ModemPreset.LONG_MODERATE to "LongMod",
            ModemPreset.LITE_FAST to "LiteFast", ModemPreset.LITE_SLOW to "LiteSlow",
        )

        /**
         * The only channels the phone ever carries: EF's public set, matched by name AND key (setup profile: the blank
         * default channel, forest-chat and Weather). A private primary, any other public-looking channel and every squad
         * are never uplinked, whatever their uplink flag (CODE-REVIEW-ANDROID M4).
         */
        private val EF_PUBLIC: List<Pair<Set<String>, ByteArray>> = listOf(
            setOf("", "MediumFast") to byteArrayOf(1),
            setOf("forest-chat") to com.efmesh.core.rules.B64.decode(com.efmesh.core.rules.SquadRules.FOREST_CHAT_KEY_B64),
            setOf("Weather") to com.efmesh.core.rules.B64.decode("Ww=="),
        )

        fun isEfPublic(ch: MeshChannel): Boolean = ch.roleValue != 0 && EF_PUBLIC.any { (names, key) ->
            ch.settings.name in names && ch.settings.psk.toByteArray().contentEquals(key)
        }

        private val DEFAULT_PSK = byteArrayOf(0xd4.toByte(), 0xf1.toByte(), 0xbb.toByte(), 0x3a, 0x20, 0x29, 0x07, 0x59,
            0xf0.toByte(), 0xbc.toByte(), 0xff.toByte(), 0xab.toByte(), 0xcf.toByte(), 0x4e, 0x69, 0x01)

        /** The firmware's channel hash (Channels::generateHash): xor of the topic name's bytes and the expanded key's bytes. */
        fun channelHash(name: String, psk: ByteArray): Int {
            val key = when {
                psk.isEmpty() -> ByteArray(0)
                psk.size == 1 -> { val i = psk[0].toInt() and 0xff; if (i == 0) ByteArray(0) else DEFAULT_PSK.copyOf().also { it[15] = (it[15] + i - 1).toByte() } }
                psk.size < 16 -> psk.copyOf(16)
                psk.size in 17..31 -> psk.copyOf(32)
                else -> psk
            }
            var h = 0
            for (b in name.toByteArray(Charsets.UTF_8)) h = h xor (b.toInt() and 0xff)
            for (b in key) h = h xor (b.toInt() and 0xff)
            return h
        }

        /** MQTT topic filter match (+ one level, # the rest). */
        fun matches(topic: String, filter: String): Boolean {
            val t = topic.split('/'); val f = filter.split('/')
            for (i in f.indices) {
                if (f[i] == "#") return true
                if (i >= t.size) return false
                if (f[i] != "+" && f[i] != t[i]) return false
            }
            return t.size == f.size
        }
        fun matchesAny(topic: String, filters: List<String>) = filters.any { matches(topic, it) }

        /** The one decision: run (and with what) or stay off (and why). Pure, so tests and the UI share it. */
        fun decide(allowed: Boolean, radioReady: Boolean, snap: Snapshot,
                   endpointFor: (ModuleConfig.MQTTConfig) -> MqttEndpoint? = ::efEndpoint): UplinkPlan {
            if (!allowed) return UplinkPlan.Off(OffReason.SETTING_OFF)
            if (!radioReady) return UplinkPlan.Off(OffReason.NO_RADIO)
            if (Checker.wifiSet(snap)) return UplinkPlan.Off(OffReason.RADIO_ON_WIFI)
            val mq = snap.mqtt
            if (!mq.enabled || !mq.proxyToClientEnabled) return UplinkPlan.Off(OffReason.RADIO_PROXY_OFF)
            val root = mq.root.ifEmpty { "msh" }
            val ep = endpointFor(mq)
            if (ep == null || root != EfMqtt.ROOT) return UplinkPlan.Off(OffReason.NOT_EF_BROKER)
            if (!mq.encryptionEnabled) return UplinkPlan.Off(OffReason.RADIO_NOT_ENCRYPTED)
            val live = snap.liveChannels
            // Decided from the radio's channel settings (name and key), never from a topic: see isEfPublic.
            val privateNames = live.filter { !isEfPublic(it) }.map { globalId(it, snap) }.toSet()
            val pub = live.filter { it.settings.uplinkEnabled && isEfPublic(it) }
                // A name shared with a private channel makes the topic ambiguous; "PKI" is the DM topic.
                .filter { globalId(it, snap) !in privateNames && globalId(it, snap) != "PKI" }
            val up = pub.map { globalId(it, snap) }.toSet()
            val hashes = pub.associate { globalId(it, snap) to channelHash(globalId(it, snap), it.settings.psk.toByteArray()) }
            val down = live.filter { it.settings.downlinkEnabled }.map { globalId(it, snap) }.distinct()
            // Subscribe only to the radio's own downlink channels (none in the EF profile): never the PKI (DM) topic,
            // which the uplink never publishes either (spec/PROTOCOL.md "Phone uplink gates").
            val subs = down.filter { it != "PKI" }.map { "$root/2/e/$it/+" }
            return UplinkPlan.Run(ep, root, up, mq.mapReportingEnabled, subs, hashes)
        }

        /**
         * [mayPublish] on the topic, and for `<root>/2/e/` the envelope inside too (CODE-REVIEW-ANDROID M5): its
         * channel_id and gateway_id match the topic, the packet is encrypted with that channel's key (the hash matches)
         * and is not a PKI direct message.
         */
        fun mayPublish(topic: String, payload: ByteArray, p: UplinkPlan.Run): Boolean {
            if (!mayPublish(topic, p)) return false
            val e = "${p.root}/2/e/"
            if (!topic.startsWith(e)) return true // map report (topic checked above)
            val (chan, gw) = topic.removePrefix(e).split('/')
            val env = try { ServiceEnvelope.parseFrom(payload) } catch (_: InvalidProtocolBufferException) { return false }
            if (!env.hasPacket() || env.channelId != chan || env.gatewayId != gw) return false
            val pkt = env.packet
            if (pkt.pkiEncrypted || pkt.payloadVariantCase != org.meshtastic.proto.MeshProtos.MeshPacket.PayloadVariantCase.ENCRYPTED) return false
            return p.channelHashes[chan] == pkt.channel
        }

        /** `<root>/2/e/<uplink channel>/<!gateway>` or, with map reports on, `<root>/2/map/...`. Nothing else. */
        fun mayPublish(topic: String, p: UplinkPlan.Run): Boolean {
            if ('+' in topic || '#' in topic) return false
            val e = "${p.root}/2/e/"
            if (topic.startsWith(e)) {
                val rest = topic.removePrefix(e).split('/')
                return rest.size == 2 && rest[0] in p.uplinkChannels && rest[1].isNotEmpty()
            }
            return p.mapReports && topic.startsWith("${p.root}/2/map/")
        }

        /** For the log: what kind of topic was refused, without the node id. */
        fun topicKind(topic: String): String = topic.split('/').take(4).joinToString("/")

        /** A broker message as the radio wants it, or null to drop (empty, not an envelope). hop_limit 0: no re-flood over the air. */
        fun forRadio(msg: MqttIncoming): MqttClientProxyMessage? {
            if (msg.payload.isEmpty()) return null
            val env = try { ServiceEnvelope.parseFrom(msg.payload) } catch (_: InvalidProtocolBufferException) { return null }
            if (!env.hasPacket()) return null
            val fixed = env.toBuilder().setPacket(env.packet.toBuilder().setHopLimit(0)).build()
            return MqttClientProxyMessage.newBuilder().setTopic(msg.topic).setData(ByteString.copyFrom(fixed.toByteArray())).setRetained(msg.retained).build()
        }
    }
}
