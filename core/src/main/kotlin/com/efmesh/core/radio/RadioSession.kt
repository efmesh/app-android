// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.core.radio

import com.efmesh.core.rules.Snapshot
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.meshtastic.proto.AdminProtos.AdminMessage
import org.meshtastic.proto.ChannelProtos.Channel
import org.meshtastic.proto.ConfigProtos.Config
import org.meshtastic.proto.MeshProtos
import org.meshtastic.proto.TelemetryProtos
import org.meshtastic.proto.MeshProtos.FromRadio
import org.meshtastic.proto.MeshProtos.MeshPacket
import org.meshtastic.proto.MeshProtos.ToRadio
import org.meshtastic.proto.ModuleConfigProtos.ModuleConfig
import org.meshtastic.proto.Portnums.PortNum
import java.io.IOException
import java.security.SecureRandom
import kotlin.math.min

/**
 * One conversation with one radio over any [RadioTransport]: config download into [state], text with
 * delivery state, admin writes (owner, channels, config) with the session passkey, phone position,
 * heartbeat, and reconnect with backoff. Nothing here transmits on its own except what callers ask for
 * (texts, positions) and the heartbeat to the radio itself (which stays on the link, not the air).
 */
class RadioSession(
    private val transportFactory: () -> RadioTransport,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    /** spec/PROTOCOL.md section 5: one heartbeat before each want_config, then one every 30 s on every transport. */
    private val heartbeatMs: Long = 30_000L,
    /** Each stage of a config download (69420, then 69421) must finish within this, or the link is dropped and reconnected. */
    private val configTimeoutMs: Long = 30_000L,
    /** Nothing at all from the radio for this long (heartbeats are answered with a queue status) = a dead link. */
    private val deadLinkMs: Long = 60_000L,
    /** Node table cap: past it the longest-unheard radios are forgotten (never us, never someone heard on the squad). */
    private val maxNodes: Int = 3000,
    /** Messages kept per conversation (a channel or one DM peer), and in all. */
    private val maxPerConversation: Int = 500,
    private val maxMessages: Int = 5000,
    private val ackTimeoutMs: Long = 120_000L,
    private val reconnect: Boolean = true,
    /** Reconnect backoff (Lead decision after PARITY-REVIEW): 2 s doubling to 5 min, each wait jittered by up to 20 %. */
    private val minBackoffMs: Long = 2_000L,
    private val maxBackoffMs: Long = 300_000L,
    /** After the rename announce, ONE retry this much later if still connected (the firmware drops a nonce-1 within 60 s of its last NodeInfo). */
    private val renameRetryMs: Long = 65_000L,
    /** How long an admin write may take to be answered (the radio acks each one, or refuses it with a Routing error). */
    private val adminAckTimeoutMs: Long = 8_000L,
    /**
     * The firmware takes one text per 2 s from the phone (PhoneAPI TWO_SECONDS_MS), counted from when it PROCESSES each
     * one, and refuses the rest. The next text goes this long after the radio's own answer for the previous one (its
     * QueueStatus or Routing packet naming that id), which comes only once it was processed.
     */
    private val textGapMs: Long = 2_200L,
    /** No answer for the previous text: go this long after its hand-over. */
    private val textFallbackMs: Long = 3_000L,
    /** A text refused with RATE_LIMIT_EXCEEDED (nothing went on air) is sent once more this much later, with a new id. */
    private val textRetryMs: Long = 2_500L,
    /** ... and one position per 10 s (TEN_SECONDS_MS, phone fixes and shares alike: same port), same three rules. */
    private val positionGapMs: Long = 10_200L,
    private val positionFallbackMs: Long = 11_000L,
    private val positionRetryMs: Long = 10_500L,
    /**
     * A DM to a radio whose code (public key) we don't have: ask for its NodeInfo first and wait this long for the code
     * (spec/PROTOCOL.md "The first direct message to a radio whose code we don't have"). Radios refuse or drop a DM
     * that isn't PKI-encrypted (2.7.15+ / 2.7.26+).
     */
    private val keyWaitMs: Long = 10_000L,
    /** At most one NodeInfo request per radio in this long; a DM inside it waits for the same answer. */
    private val keyRequestGapMs: Long = 60_000L,
) {
    companion object {
        const val BROADCAST = -1 // 0xFFFFFFFF
        const val PASSKEY_TTL_MS = 240_000L // node keeps it 300 s; refresh early
        /** Every packet we send carries hop_limit 3: left at 0 (no want_ack) the firmware sends it 0-hop. */
        const val HOP_LIMIT = 3
        const val MAX_TEXT_BYTES = 200 // Meshtastic DATA_PAYLOAD_LEN is 233; keep headroom like the official apps
        /** spec/PROTOCOL.md section 2, two-phase nonces: settings first (no other nodes), then the node list. */
        const val NONCE_ONLY_CONFIG = 69420
        const val NONCE_ONLY_NODES = 69421

        /** The wait before reconnect [attempt] (1-based): [minMs] doubling up to [maxMs], jittered by +-20 %, never past [maxMs]. */
        fun backoffMs(attempt: Int, minMs: Long, maxMs: Long, rnd: java.util.Random = java.util.concurrent.ThreadLocalRandom.current()): Long {
            val base = minOf(maxMs.toDouble(), minMs * Math.pow(2.0, (attempt - 1).coerceIn(0, 30).toDouble()))
            return minOf(maxMs, (base * (0.8 + 0.4 * rnd.nextDouble())).toLong()).coerceAtLeast(1)
        }

        /** Why a text wasn't delivered, in the words the bubble shows (same words as the iPhone app). */
        fun failWords(e: MeshProtos.Routing.Error): String = when (e) {
            MeshProtos.Routing.Error.MAX_RETRANSMIT, MeshProtos.Routing.Error.TIMEOUT -> "no radio answered"
            MeshProtos.Routing.Error.NO_RESPONSE -> "no answer"
            MeshProtos.Routing.Error.NO_ROUTE, MeshProtos.Routing.Error.GOT_NAK -> "no way to reach them right now"
            MeshProtos.Routing.Error.DUTY_CYCLE_LIMIT -> "the radio has used its sending time; try again in a bit"
            MeshProtos.Routing.Error.TOO_LARGE -> "the message is too long"
            MeshProtos.Routing.Error.RATE_LIMIT_EXCEEDED -> "the radio was busy; send it again"
            // TROUBLESHOOT-AUDIT P7 (G10): a direct message before the two radios swapped keys.
            // W10-DMKEY: PKI_SEND_FAIL_PUBLIC_KEY is our own radio refusing to send without their key (2.7.26+, EF 2.8).
            MeshProtos.Routing.Error.PKI_UNKNOWN_PUBKEY, MeshProtos.Routing.Error.PKI_FAILED,
            MeshProtos.Routing.Error.PKI_SEND_FAIL_PUBLIC_KEY -> "your radios haven't swapped codes yet. Wait a minute and send again, or use your squad chat"
            else -> "the radio couldn't send it"
        }

        /** A DM refused because one of the two radios lacks the other's code (public key). */
        fun missingCode(e: MeshProtos.Routing.Error) = e == MeshProtos.Routing.Error.PKI_SEND_FAIL_PUBLIC_KEY ||
            e == MeshProtos.Routing.Error.PKI_UNKNOWN_PUBKEY || e == MeshProtos.Routing.Error.PKI_FAILED

        /** The radio gave up waiting: on a broadcast that only means nobody repeated it. */
        fun gaveUp(e: MeshProtos.Routing.Error) = e == MeshProtos.Routing.Error.MAX_RETRANSMIT || e == MeshProtos.Routing.Error.TIMEOUT

        /**
         * What a text's bubble becomes when the radio answers for it with [e] (spec/PROTOCOL.md "Delivery states"; the
         * same table as the iPhone app). [fromAddressee]: the answer came from a DM's addressee, not our own radio.
         */
        fun answered(direct: Boolean, fromAddressee: Boolean, e: MeshProtos.Routing.Error): Pair<Delivery, String?> = when {
            e == MeshProtos.Routing.Error.NONE -> when { !direct -> Delivery.HEARD; fromAddressee -> Delivery.DELIVERED; else -> Delivery.SENT } to null
            else -> failed(direct, gaveUp(e), failWords(e))
        }

        /** A text that didn't get through: a DM is "not delivered"; a broadcast nobody repeated is quiet, one the radio refused is "not sent". */
        fun failed(direct: Boolean, nobodyRepeated: Boolean, reason: String?): Pair<Delivery, String?> = when {
            direct -> Delivery.NOT_DELIVERED to reason
            nobodyRepeated -> Delivery.NOT_REPEATED to null
            else -> Delivery.NOT_SENT to reason
        }
    }

    private val _link = MutableStateFlow<Link>(Link.Idle)
    val link: StateFlow<Link> = _link.asStateFlow()
    private val _state = MutableStateFlow(RadioState())
    val state: StateFlow<RadioState> = _state.asStateFlow()
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private val _log = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val log: SharedFlow<String> = _log
    /**
     * MQTT client proxy messages the radio hands the phone to publish (FromRadio.mqttClientProxyMessage). Nothing
     * is published here: [com.efmesh.core.mqtt.PhoneUplink] decides. Never buffered for long: a slow collector
     * loses the oldest.
     */
    private val _proxyFromRadio = MutableSharedFlow<MeshProtos.MqttClientProxyMessage>(extraBufferCapacity = 32,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val proxyFromRadio: SharedFlow<MeshProtos.MqttClientProxyMessage> = _proxyFromRadio

    private val rng = SecureRandom()
    private val writeLock = Mutex()
    @Volatile private var transport: RadioTransport? = null
    @Volatile private var closed = false
    @Volatile private var nonce = 0
    @Volatile private var configDone: CompletableDeferred<Unit>? = null
    @Volatile private var passkey: ByteString? = null
    @Volatile private var passkeyAtMs = 0L
    @Volatile private var passkeyWaiter: CompletableDeferred<Unit>? = null
    private var download: Download? = null
    private var job: Job? = null
    /** Admin writes waiting for the radio's answer: packet id -> the Routing error it answered with (NONE = taken). */
    private val adminAnswers = java.util.concurrent.ConcurrentHashMap<Int, CompletableDeferred<MeshProtos.Routing.Error>>()
    private val textPace = Pace(textGapMs, textFallbackMs)
    private val positionPace = Pace(positionGapMs, positionFallbackMs)
    /** Packets handed to the radio and waiting for its first answer naming them: id -> when it came (monotonic ms). */
    private val paceAnswers = java.util.concurrent.ConcurrentHashMap<Int, CompletableDeferred<Long>>()
    /** Ids of texts that already are the one resend: refused again = "not sent" (a DM: "not delivered"), never a third try. */
    private val resentTexts = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Int, Boolean>())
    /** Ids of DM bubbles that already had their one code swap (NodeInfo request + wait): refused again = "not delivered". */
    private val keySwapped = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Int, Boolean>())
    /** When we last asked each radio for its NodeInfo (monotonic ms). */
    private val keyAskedAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    /** When each radio's NodeInfo last came over the air (monotonic ms). */
    private val nodeInfoAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    /** Positions we handed over, for the one resend after a RATE_LIMIT_EXCEEDED (newest few only). */
    private class SentPosition(val to: Int, val channel: Int, val payload: ByteString, val resend: Boolean, val stillWanted: () -> Boolean)
    private val sentPositions = object : LinkedHashMap<Int, SentPosition>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, SentPosition>?) = size > 16
    } // guarded by itself
    /** Bumped by every phone fix: a fix still waiting for its slot when a newer one comes is dropped (only the newest matters). */
    @Volatile private var phoneFixGen = 0
    /** Heartbeat nonces: incrementing from 2, never 1 (nonce 1 makes the radio broadcast its NodeInfo) and never a repeat (BLE drops identical writes). */
    private val heartbeatNonce = java.util.concurrent.atomic.AtomicInteger(1)
    @Volatile private var lastRxNs = System.nanoTime()
    @Volatile private var downloadStartedNs = 0L
    /** Set by [reread]: the link is being closed on purpose, so reconnect at once (no backoff, no "lost"). */
    @Volatile private var quickReconnect = false
    /** Ids of admin requests we sent; an ADMIN_APP answer must name one of them (and come from our own radio). */
    private val sentAdminIds = LinkedHashSet<Int>() // guarded by itself
    /** Recent (from, packet id) of received texts, for dedup without scanning the list. */
    private val recentTexts = LinkedHashSet<Long>()
    /** Admin and routing packets dropped because they didn't come from our own radio or answer nothing we asked. */
    @Volatile var droppedForeign = 0
        private set

    /**
     * Holds sends of one kind apart, in call order (Mutex is fair), instead of letting the radio refuse them with
     * RATE_LIMIT_EXCEEDED. The radio counts its limit from when it processes a packet, which can be ~0.4 s after the
     * hand-over (APPS-RESULTS bug 4), so the next send goes [gapMs] after the radio's first answer naming the previous
     * packet (QueueStatus or Routing, sent only once processed); with no answer, [fallbackMs] after the hand-over.
     * Only a send that reached the radio counts. Monotonic time: the session clock may be a test's frozen one.
     */
    private inner class Pace(private val gapMs: Long, private val fallbackMs: Long) {
        private val m = Mutex()
        private var lastId = 0
        private var lastHandMs = 0L
        private var lastAnswer: CompletableDeferred<Long>? = null
        suspend fun <T> run(id: Int, skip: () -> Boolean = { false }, block: suspend () -> T): T? = m.withLock {
            lastAnswer?.let { ans ->
                val deadline = lastHandMs + fallbackMs
                val at = if (ans.isCompleted) ans.await() else withTimeoutOrNull((deadline - monoMs()).coerceAtLeast(1)) { ans.await() }
                val wait = (if (at != null) at + gapMs else deadline) - monoMs()
                if (wait > 0) delay(wait)
                paceAnswers.remove(lastId)
            }
            if (skip()) return@withLock null
            val ans = CompletableDeferred<Long>()
            paceAnswers[id] = ans // before the send: the answer can beat the return of block()
            val r = try { block() } catch (e: Throwable) { paceAnswers.remove(id); throw e }
            lastId = id; lastHandMs = monoMs(); lastAnswer = ans
            r
        }
    }

    private fun monoMs(): Long = System.nanoTime() / 1_000_000
    /** The radio answered for a packet we handed over (it has processed it): the pacing clock starts here. */
    private fun answered(id: Int) { if (id != 0) paceAnswers[id]?.complete(monoMs()) }

    /** Settings arriving during one want_config, folded into the state at config_complete. */
    private class Download {
        var snap = Snapshot()
        val channels = arrayOfNulls<Channel>(8)
        var owner: MeshProtos.User? = null
    }

    private fun note(s: String) { _log.tryEmit(s) }

    private fun nextHeartbeat(): ToRadio {
        var n = heartbeatNonce.incrementAndGet()
        if (n == 0 || n == 1) { heartbeatNonce.compareAndSet(n, 2); n = 2 } // wrapped: skip 0 and 1
        return ToRadio.newBuilder().setHeartbeat(MeshProtos.Heartbeat.newBuilder().setNonce(n)).build()
    }

    /** The number of the radio we are connected to, as far as we know yet (during the first download too). */
    private fun ourNum(): Int? = download?.snap?.myNodeNum ?: _state.value.myNodeNum

    /** Packets our own radio made (admin answers, its routing answers) carry its number, or 0 on the local path. */
    private fun fromOwnRadio(p: MeshPacket): Boolean = p.from == 0 || p.from == ourNum()
    private fun newId(): Int = 1 + rng.nextInt(0x7ffffffe)

    fun start() {
        check(job == null) { "already started" }
        job = scope.launch { runLoop() }
    }

    suspend fun close() {
        closed = true
        try { transport?.let { t -> writeLock.withLock { t.send(ToRadio.newBuilder().setDisconnect(true).build().toByteArray()) } } } catch (_: Exception) {}
        transport?.close()
        job?.cancel(); job?.join()
        _link.value = Link.Closed
    }

    /** Waits until the config download finished (or returns null after [timeoutMs]). */
    suspend fun awaitReady(timeoutMs: Long = configTimeoutMs): RadioState? =
        withTimeoutOrNull(timeoutMs) { link.first { it == Link.Ready }; state.value }

    private suspend fun runLoop() {
        var attempt = 0
        while (scope.isActive && !closed) {
            attempt++
            _link.value = Link.Connecting(attempt)
            val t = transportFactory()
            try {
                t.open()
                transport = t
                connections++
                note("connected ${t.label}")
                lastRxNs = System.nanoTime()
                coroutineScope {
                    val reader = launch { while (true) handle(t.receive()) }
                    launch { while (true) { delay(heartbeatMs); sendRaw(nextHeartbeat()) } }
                    // One watchdog for every download (first or re-read) and for a radio that went silent: throwing here
                    // ends this connection and the normal reconnect path takes over.
                    launch {
                        val tick = min(1000L, min(configTimeoutMs, deadLinkMs) / 4).coerceAtLeast(10L)
                        while (true) {
                            delay(tick)
                            val now = System.nanoTime()
                            // Close first: a reader blocked in the transport's read only returns once the link is closed.
                            if (download != null && (now - downloadStartedNs) / 1_000_000 > configTimeoutMs) { t.close(); throw IOException("the radio didn't finish sending its settings") }
                            if ((now - lastRxNs) / 1_000_000 > deadLinkMs) { t.close(); throw IOException("the radio stopped answering") }
                        }
                    }
                    requestConfig()
                    val ok = withTimeoutOrNull(2 * configTimeoutMs + 1000) { _link.first { it == Link.Ready } }
                    if (ok == null) { t.close(); throw IOException("the radio didn't finish sending its settings") }
                    attempt = 0
                    reader.join()
                }
            } catch (e: CancellationException) {
                t.close(); throw e
            } catch (e: Exception) {
                t.close(); transport = null; download = null
                if (closed) { _link.value = Link.Closed; return }
                if (quickReconnect) { quickReconnect = false; attempt = 0; note("reconnecting to read the settings again"); continue }
                note("link lost: ${e.message}")
                if (!reconnect) { _link.value = Link.Closed; return }
                val wait = backoffMs(attempt, minBackoffMs, maxBackoffMs)
                _link.value = Link.Lost(e.message ?: e.javaClass.simpleName, attempt, wait)
                delay(wait)
            }
        }
    }

    /**
     * The config download of a new link, in two stages (spec/PROTOCOL.md section 2): heartbeat + want_config 69420 (the
     * settings), then heartbeat + want_config 69421 (the node list); Ready after the second. Each stage is asked ONCE per
     * link: a second want_config on the same link restarts the radio's state machine (it crashed 2.7.25), so a re-read
     * is always a new connection ([reread]).
     */
    private suspend fun requestConfig() {
        download = Download()
        configDone = CompletableDeferred()
        _link.value = Link.Downloading
        askStage(NONCE_ONLY_CONFIG)
    }

    private suspend fun askStage(n: Int) {
        nonce = n
        downloadStartedNs = System.nanoTime()
        sendRaw(nextHeartbeat()) // spec section 5: a heartbeat before each want_config (also makes the write differ from the last)
        sendRaw(ToRadio.newBuilder().setWantConfigId(n).build())
    }

    /**
     * Read everything again on a fresh link: close this one and reconnect at once (never a second want_config on the
     * same link). Used on "rebooted" and by tests. Returns at once; [link] leaves Ready right away.
     */
    fun reread() {
        val t = transport ?: return
        quickReconnect = true
        _link.value = Link.Connecting(0)
        t.close()
    }

    private suspend fun sendRaw(msg: ToRadio) {
        val t = transport ?: throw IOException("no radio connected")
        writeLock.withLock { t.send(msg.toByteArray()) }
    }

    // ---------------------------------------------------------------- receiving

    private suspend fun handle(bytes: ByteArray) {
        lastRxNs = System.nanoTime()
        val m = try { FromRadio.parseFrom(bytes) } catch (e: InvalidProtocolBufferException) { note("bad frame: ${e.message}"); return }
        val d = download
        when (m.payloadVariantCase) {
            FromRadio.PayloadVariantCase.MY_INFO -> d?.let { it.snap = it.snap.copy(myNodeNum = m.myInfo.myNodeNum) }
                ?: _state.update { it.copy(snapshot = it.snapshot.copy(myNodeNum = m.myInfo.myNodeNum)) }
            FromRadio.PayloadVariantCase.METADATA -> d?.let {
                it.snap = it.snap.copy(firmwareVersion = m.metadata.firmwareVersion, hasWifi = m.metadata.hasWifi,
                    hwModel = if (m.metadata.hwModelValue != 0) m.metadata.hwModelValue else it.snap.hwModel)
            }
            FromRadio.PayloadVariantCase.NODE_INFO -> {
                val ni = m.nodeInfo
                if (d != null && d.snap.myNodeNum == ni.num) {
                    d.owner = ni.user
                    if (d.snap.hwModel == 0 && ni.user.hwModelValue != 0) d.snap = d.snap.copy(hwModel = ni.user.hwModelValue)
                }
                _state.update { st ->
                    val old = st.nodes[ni.num] ?: NodeEntry(ni.num)
                    val e = old.copy(
                        user = if (ni.hasUser()) ni.user else old.user,
                        position = if (ni.hasPosition() && ni.position.hasLatitudeI()) ni.position else old.position,
                        positionTimeMs = if (ni.hasPosition() && ni.position.time != 0) ni.position.time * 1000L else old.positionTimeMs,
                        lastHeardMs = if (ni.lastHeard != 0) ni.lastHeard * 1000L else old.lastHeardMs,
                        snr = if (ni.snr != 0f) ni.snr else old.snr,
                        hopsAway = if (ni.hasHopsAway()) ni.hopsAway else old.hopsAway,
                        batteryLevel = if (ni.hasDeviceMetrics() && ni.deviceMetrics.hasBatteryLevel()) ni.deviceMetrics.batteryLevel else old.batteryLevel,
                        // The radio's node list says which channel it last heard this node on (0 = the default chat, or unknown).
                        heardOnChannelMs = if (ni.channel != 0 && ni.lastHeard != 0) old.heardOnChannelMs.heard(ni.channel, ni.lastHeard * 1000L) else old.heardOnChannelMs,
                    )
                    st.withNode(ni.num, e)
                }
            }
            FromRadio.PayloadVariantCase.CONFIG -> applyConfig(m.config)
            FromRadio.PayloadVariantCase.MODULECONFIG -> applyModule(m.moduleConfig)
            FromRadio.PayloadVariantCase.CHANNEL -> {
                val c = m.channel
                if (c.index in 0..7) {
                    if (d != null) d.channels[c.index] = c
                    else _state.update { it.copy(snapshot = it.snapshot.withChannel(c)) }
                }
            }
            FromRadio.PayloadVariantCase.CONFIG_COMPLETE_ID -> if (m.configCompleteId == nonce && d != null && nonce == NONCE_ONLY_CONFIG) {
                // Stage 1 done (the settings): ask for the node list on the same link, once.
                try { askStage(NONCE_ONLY_NODES) } catch (_: IOException) {}
            } else if (m.configCompleteId == nonce && d != null) {
                download = null
                _state.update { st ->
                    st.copy(snapshot = d.snap.copy(channels = d.channels.toList()), owner = d.owner ?: st.owner, configComplete = true)
                }
                _link.value = Link.Ready
                configDone?.complete(Unit)
                announceIfRenamed()
                note("settings downloaded")
            }
            FromRadio.PayloadVariantCase.REBOOTED -> {
                note("radio restarted")
                _state.update { it.copy(rebootCount = it.rebootCount + 1) }
                passkey = null
                // The radio's session state is gone: download again on a fresh link (spec section 2), never a second want_config here.
                reread()
            }
            FromRadio.PayloadVariantCase.PACKET -> handlePacket(m.packet)
            FromRadio.PayloadVariantCase.QUEUESTATUS -> {
                val q = m.queueStatus
                answered(q.meshPacketId) // sent after PhoneAPI processed it, accepted or refused
                if (q.res != 0 && q.meshPacketId != 0) markFailed(q.meshPacketId, nobodyRepeated = false, "the radio's send queue is full")
                else taken(q.meshPacketId) // "sending…" becomes "sent"
            }
            FromRadio.PayloadVariantCase.LOG_RECORD -> note("radio: ${m.logRecord.message}")
            FromRadio.PayloadVariantCase.MQTTCLIENTPROXYMESSAGE -> _proxyFromRadio.tryEmit(m.mqttClientProxyMessage)
            else -> Unit
        }
    }

    private fun applyConfig(c: Config) {
        val d = download
        fun Snapshot.with(): Snapshot = when (c.payloadVariantCase) {
            Config.PayloadVariantCase.LORA -> copy(lora = c.lora)
            Config.PayloadVariantCase.DEVICE -> copy(device = c.device)
            Config.PayloadVariantCase.POSITION -> copy(position = c.position)
            Config.PayloadVariantCase.DISPLAY -> copy(display = c.display)
            Config.PayloadVariantCase.NETWORK -> copy(network = c.network)
            else -> this
        }
        if (d != null) d.snap = d.snap.with() else _state.update { it.copy(snapshot = it.snapshot.with()) }
    }

    private fun applyModule(c: ModuleConfig) {
        val d = download
        fun Snapshot.with(): Snapshot = when (c.payloadVariantCase) {
            ModuleConfig.PayloadVariantCase.MQTT -> copy(mqtt = c.mqtt)
            ModuleConfig.PayloadVariantCase.TELEMETRY -> copy(telemetry = c.telemetry)
            ModuleConfig.PayloadVariantCase.STORE_FORWARD -> copy(storeForward = c.storeForward)
            ModuleConfig.PayloadVariantCase.NEIGHBOR_INFO -> copy(neighborInfo = c.neighborInfo)
            ModuleConfig.PayloadVariantCase.EXTERNAL_NOTIFICATION -> copy(externalNotification = c.externalNotification)
            else -> this
        }
        if (d != null) d.snap = d.snap.with() else _state.update { it.copy(snapshot = it.snapshot.with()) }
    }

    private fun handlePacket(p: MeshPacket) {
        val now = clock()
        // Heard on a channel = the radio could read the packet with that channel's key. Direct messages (PKI) carry
        // channel 0 and say nothing about which chats someone is in.
        // A local channel index is 0..7; anything else is junk and counts for nothing.
        val channelOk = p.channel in 0..7
        val onChannel = p.hasDecoded() && !p.pkiEncrypted && channelOk
        if (p.from != 0) _state.update { st ->
            val old = st.nodes[p.from] ?: NodeEntry(p.from)
            st.withNode(p.from, old.copy(lastHeardMs = now, snr = if (p.rxSnr != 0f) p.rxSnr else old.snr,
                heardOnChannelMs = if (onChannel) old.heardOnChannelMs.heard(p.channel, now) else old.heardOnChannelMs))
        }
        if (!p.hasDecoded()) return // encrypted for a channel we don't have
        if (!channelOk) return
        val data = p.decoded
        when (data.portnum) {
            PortNum.TEXT_MESSAGE_APP -> {
                // Our own text echoed back by the radio is not a received message (it would notify us of ourselves).
                if (p.from == ourNum()) return
                val text = data.payload.toStringUtf8()
                // The phone's arrival time, not the radio's rx_time: a radio with a wrong clock must not expire a meeting point at
                // once or order received texts against our own sends (CODE-REVIEW-ANDROID L5).
                val msg = ChatMessage(p.id, p.from, p.to, p.channel, text, now, mine = false)
                val key = (p.from.toLong() shl 32) or (p.id.toLong() and 0xffffffffL)
                val dup = p.id != 0 && synchronized(recentTexts) {
                    if (!recentTexts.add(key)) true else { if (recentTexts.size > 4096) recentTexts.remove(recentTexts.first()); false }
                }
                if (!dup) _messages.update { list -> capped(list + msg) }
            }
            PortNum.POSITION_APP -> try {
                val pos = MeshProtos.Position.parseFrom(data.payload)
                if (pos.hasLatitudeI() && pos.latitudeI != 0) _state.update { st ->
                    val old = st.nodes[p.from] ?: NodeEntry(p.from)
                    val byChannel = if (onChannel) old.positionsByChannel + (p.channel to ChannelFix(pos, now)) else old.positionsByChannel
                    st.withNode(p.from, old.copy(position = pos, positionChannel = p.channel, positionTimeMs = now, positionsByChannel = byChannel))
                }
            } catch (_: InvalidProtocolBufferException) {}
            PortNum.TELEMETRY_APP -> try {
                val t = TelemetryProtos.Telemetry.parseFrom(data.payload)
                if (t.hasDeviceMetrics() && t.deviceMetrics.hasBatteryLevel()) _state.update { st ->
                    st.withNode(p.from, (st.nodes[p.from] ?: NodeEntry(p.from)).copy(batteryLevel = t.deviceMetrics.batteryLevel))
                }
            } catch (_: InvalidProtocolBufferException) {}
            PortNum.NODEINFO_APP -> try {
                val u = MeshProtos.User.parseFrom(data.payload)
                _state.update { st -> st.withNode(p.from, (st.nodes[p.from] ?: NodeEntry(p.from)).copy(user = u)) }
                if (p.from != 0) nodeInfoAt[p.from] = monoMs()
            } catch (_: InvalidProtocolBufferException) {}
            PortNum.ROUTING_APP -> try {
                val r = MeshProtos.Routing.parseFrom(data.payload)
                val reqId = data.requestId
                if (reqId != 0 && r.variantCase == MeshProtos.Routing.VariantCase.ERROR_REASON) {
                    val own = fromOwnRadio(p)
                    if (own) answered(reqId)
                    val admin = adminAnswers[reqId]
                    val msg = _messages.value.find { it.mine && it.packetId == reqId }
                    val pos = if (own && r.errorReason == MeshProtos.Routing.Error.RATE_LIMIT_EXCEEDED) synchronized(sentPositions) { sentPositions.remove(reqId) } else null
                    when {
                        // Admin writes go to our own radio only: only it answers them.
                        admin != null -> if (own) admin.complete(r.errorReason) else droppedForeign++
                        pos != null -> resendPosition(pos)
                        // Ids we have no record of: nothing to mark (packet ids are visible on the air).
                        msg == null -> Unit
                        // Channel text: our radio's implicit ack (it heard a relay) or its own refusal. DM: our radio or the addressee.
                        !(own || (msg.to != BROADCAST && p.from == msg.to)) -> droppedForeign++
                        // Refused by our own radio's phone limit: nothing went on air, so one resend can't duplicate.
                        own && r.errorReason == MeshProtos.Routing.Error.RATE_LIMIT_EXCEEDED && resendText(msg) -> Unit
                        // A DM refused for a missing code: swap codes (NodeInfo request) and send once more, once per bubble.
                        msg.isDirect && missingCode(r.errorReason) && resendAfterKeySwap(msg) -> Unit
                        // DM: delivered only when the person's own radio acks. Channel: our radio heard another repeat it
                        // ("heard by another radio"), or gave up hearing none ("no radio nearby repeated this").
                        else -> answered(msg.isDirect, msg.isDirect && p.from == msg.to, r.errorReason).let { (d, why) -> markDelivery(reqId, d, why) }
                    }
                }
            } catch (_: InvalidProtocolBufferException) {}
            PortNum.ADMIN_APP -> try {
                // Only our own radio's answers to requests we sent (CODE-REVIEW-ANDROID H1): stock firmware hands the phone
                // any broadcast or DM, so a stranger's ADMIN_APP packet must never touch the passkey, owner or channels.
                if (!fromOwnRadio(p) || data.requestId == 0 || !synchronized(sentAdminIds) { data.requestId in sentAdminIds }) {
                    droppedForeign++
                    note("ignored an admin message that didn't come from your radio")
                    return
                }
                val a = AdminMessage.parseFrom(data.payload)
                if (!a.sessionPasskey.isEmpty) { passkey = a.sessionPasskey; passkeyAtMs = clock(); passkeyWaiter?.complete(Unit) }
                when (a.payloadVariantCase) {
                    AdminMessage.PayloadVariantCase.GET_OWNER_RESPONSE -> _state.update { it.copy(owner = a.getOwnerResponse) }
                    AdminMessage.PayloadVariantCase.GET_CONFIG_RESPONSE -> if (download == null) applyConfig(a.getConfigResponse)
                    AdminMessage.PayloadVariantCase.GET_MODULE_CONFIG_RESPONSE -> if (download == null) applyModule(a.getModuleConfigResponse)
                    AdminMessage.PayloadVariantCase.GET_CHANNEL_RESPONSE -> _state.update { it.copy(snapshot = it.snapshot.withChannel(a.getChannelResponse)) }
                    else -> Unit
                }
            } catch (_: InvalidProtocolBufferException) {}
            else -> Unit
        }
    }

    private fun markDelivery(id: Int, d: Delivery, reason: String?) {
        _messages.update { list -> list.map {
            if (it.mine && it.packetId == id && it.delivery != Delivery.DELIVERED && it.delivery != Delivery.HEARD) it.copy(delivery = d, failReason = reason) else it
        } }
    }

    /** [failed] for the message with packet [id] (a DM or a broadcast). [onlyIf]: change it only from this state. */
    private fun markFailed(id: Int, nobodyRepeated: Boolean, reason: String?, onlyIf: Delivery? = null) {
        val m = _messages.value.find { it.mine && it.packetId == id } ?: return
        if (onlyIf != null && m.delivery != onlyIf) return
        val (d, why) = failed(m.isDirect, nobodyRepeated, reason)
        markDelivery(id, d, why)
    }

    // ---------------------------------------------------------------- sending

    private fun myNum(): Int = _state.value.myNodeNum ?: throw IOException("the radio hasn't said who it is yet")

    private suspend fun sendPacket(to: Int, channel: Int, port: PortNum, payload: ByteString, wantAck: Boolean, wantResponse: Boolean = false,
                                   priority: MeshPacket.Priority? = null, id: Int = newId()): Int {
        val pkt = MeshPacket.newBuilder().setTo(to).setChannel(channel).setId(id).setWantAck(wantAck).setHopLimit(HOP_LIMIT)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(port).setPayload(payload).setWantResponse(wantResponse))
        if (priority != null) pkt.priority = priority
        sendRaw(ToRadio.newBuilder().setPacket(pkt).build())
        return id
    }

    /** Text on a channel (to = BROADCAST) or to one radio. Returns the message as shown in the chat. */
    suspend fun sendText(text: String, channel: Int = 0, to: Int = BROADCAST): ChatMessage {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.isNotEmpty()) { "empty message" }
        require(bytes.size <= MAX_TEXT_BYTES) { "message is ${bytes.size} bytes; the limit is $MAX_TEXT_BYTES" }
        val id = newId()
        val me = myNum()
        val msg = ChatMessage(id, me, to, channel, text, clock(), mine = true, delivery = Delivery.SENDING)
        _messages.update { capped(it + msg) }
        // A DM to a radio whose code we don't have: ask for it first (still "sending…"), then send either way.
        if (to != BROADCAST && !hasCode(to)) {
            keySwapped += id
            if (keySwapped.size > 64) keySwapped.remove(keySwapped.first())
            try { swapCodes(to, channel) } catch (e: IOException) { markFailed(id, nobodyRepeated = false, "no radio connected"); throw e }
        }
        // Shown at once as "sending…"; handed to the radio when its 2 s slot comes (two quick Sends both go out). It
        // stays "sending…" until the radio takes it (its QueueStatus or Routing answer naming the id), then "sent".
        try { textPace.run(id) { sendRaw(textPacket(id, msg)) } }
        catch (e: IOException) { markFailed(id, nobodyRepeated = false, "no radio connected"); throw e }
        handedOver(id)
        return _messages.value.last { it.packetId == id && it.mine }
    }

    /** We have [num]'s code: a 32-byte public key in the node list. */
    fun hasCode(num: Int): Boolean = _state.value.nodes[num]?.user?.publicKey?.size() == 32

    /**
     * Ask [to] for its NodeInfo on [channel] (our own User as payload, so it gets our code too) unless we asked it
     * within [keyRequestGapMs], then wait up to [keyWaitMs] for its code; [fresh]: for its answer to that request (it
     * got our code), even when we have its code already. True = it came.
     */
    private suspend fun swapCodes(to: Int, channel: Int, fresh: Boolean = false): Boolean {
        val now = monoMs()
        val last = keyAskedAt[to]
        val askedAt = if (last == null || now - last >= keyRequestGapMs) now else last
        if (askedAt == now) {
            keyAskedAt[to] = now
            val me = _state.value.owner ?: _state.value.myNodeNum?.let { _state.value.nodes[it]?.user } ?: MeshProtos.User.getDefaultInstance()
            note("asking ${NodeEntry.idString(to)} for its code before a direct message")
            sendPacket(to, channel, PortNum.NODEINFO_APP, me.toByteString(), wantAck = false, wantResponse = true)
        }
        return withTimeoutOrNull(keyWaitMs) {
            while (!(hasCode(to) && (!fresh || (nodeInfoAt[to] ?: Long.MIN_VALUE) >= askedAt))) delay(20)
            true
        } ?: false
    }

    /**
     * DM [m] was refused for a missing code: if its bubble hasn't had its swap yet, swap codes and send the same text
     * once more under a new id the bubble takes over. False = it already had its swap ("not delivered").
     */
    private fun resendAfterKeySwap(m: ChatMessage): Boolean {
        if (m.packetId in keySwapped) return false
        val id = newId()
        keySwapped += id
        if (keySwapped.size > 64) keySwapped.remove(keySwapped.first())
        if (resentTexts.remove(m.packetId)) resentTexts += id // the rate-limit resend stays used
        _messages.update { list -> list.map { if (it.mine && it.packetId == m.packetId) it.copy(packetId = id, delivery = Delivery.SENDING, failReason = null) else it } }
        note("a direct message needs the radios to swap codes first; asking, then sending it once more")
        scope.launch {
            try { swapCodes(m.to, m.channel, fresh = true); textPace.run(id) { sendRaw(textPacket(id, m)) }; handedOver(id) }
            catch (_: IOException) { markFailed(id, nobodyRepeated = false, "no radio connected") }
        }
        return true
    }

    /** The radio took text [id] (its QueueStatus said so): "sending…" becomes "sent". Later states are kept. */
    private fun taken(id: Int) {
        if (id == 0) return
        _messages.update { list -> list.map { if (it.packetId == id && it.mine && it.delivery == Delivery.SENDING) it.copy(delivery = Delivery.SENT) else it } }
    }

    /**
     * Text [id] went to the radio: with no QueueStatus or Routing answer within the pacing fallback ([textFallbackMs],
     * old firmware may send no QueueStatus) it shows "sent" anyway; then the ack watch.
     */
    private fun handedOver(id: Int) {
        scope.launch { delay(textFallbackMs); taken(id) }
        watchAck(id)
    }

    private fun textPacket(id: Int, m: ChatMessage): ToRadio = ToRadio.newBuilder().setPacket(
        MeshPacket.newBuilder().setTo(m.to).setChannel(m.channel).setId(id).setWantAck(true).setHopLimit(HOP_LIMIT)
            .setDecoded(MeshProtos.Data.newBuilder().setPortnum(PortNum.TEXT_MESSAGE_APP).setPayload(ByteString.copyFrom(m.text.toByteArray(Charsets.UTF_8))))).build()

    private fun watchAck(id: Int) = scope.launch {
        delay(ackTimeoutMs)
        // No answer at all: a DM is "not delivered" ("no answer yet"); a broadcast, nobody repeated it.
        markFailed(id, nobodyRepeated = true, "no answer yet", onlyIf = Delivery.SENT)
        markFailed(id, nobodyRepeated = true, "no answer yet", onlyIf = Delivery.SENDING)
    }

    /**
     * Our radio refused [m] with RATE_LIMIT_EXCEEDED: send the same text once more after [textRetryMs] (through the
     * pace, so it keeps its slot), under a new packet id that the bubble takes over. False = this was the resend already.
     */
    private fun resendText(m: ChatMessage): Boolean {
        if (resentTexts.remove(m.packetId)) return false
        val id = newId()
        resentTexts += id
        if (resentTexts.size > 64) resentTexts.remove(resentTexts.first())
        if (keySwapped.remove(m.packetId)) keySwapped += id // the code swap stays used
        _messages.update { list -> list.map { if (it.mine && it.packetId == m.packetId) it.copy(packetId = id, delivery = Delivery.SENDING, failReason = null) else it } }
        note("the radio refused a text (too soon after the last); sending it once more")
        scope.launch {
            delay(textRetryMs)
            try { textPace.run(id) { sendRaw(textPacket(id, m)) }; handedOver(id) }
            catch (_: IOException) { markFailed(id, nobodyRepeated = false, "no radio connected") }
        }
        return true
    }

    /** One position through the 10 s pace, remembered for the one resend; null = skipped (a newer fix came). */
    private suspend fun sendPosition(to: Int, channel: Int, payload: ByteString, resend: Boolean = false, stillWanted: () -> Boolean = { true }): Int? {
        val id = newId()
        return positionPace.run(id, skip = { !stillWanted() }) {
            synchronized(sentPositions) { sentPositions[id] = SentPosition(to, channel, payload, resend, stillWanted) }
            try { sendPacket(to, channel, PortNum.POSITION_APP, payload, wantAck = false, priority = MeshPacket.Priority.BACKGROUND, id = id) }
            catch (e: Exception) { synchronized(sentPositions) { sentPositions.remove(id) }; throw e }
        }
    }

    /** Refused with RATE_LIMIT_EXCEEDED: once more after [positionRetryMs], same position, new id; refused again = dropped. */
    private fun resendPosition(p: SentPosition) {
        if (p.resend || !p.stillWanted()) return
        note("the radio refused a position (too soon after the last); sending it once more")
        scope.launch {
            delay(positionRetryMs)
            try { sendPosition(p.to, p.channel, p.payload, resend = true, stillWanted = p.stillWanted) } catch (_: IOException) {}
        }
    }

    private suspend fun admin(msg: AdminMessage, wantResponse: Boolean = false, track: Boolean = false): Int {
        val withKey = passkey?.takeIf { clock() - passkeyAtMs < PASSKEY_TTL_MS }?.let { msg.toBuilder().setSessionPasskey(it).build() } ?: msg
        val id = newId()
        if (track) adminAnswers[id] = CompletableDeferred()
        synchronized(sentAdminIds) { sentAdminIds.add(id); while (sentAdminIds.size > 64) sentAdminIds.remove(sentAdminIds.first()) }
        try { return sendPacket(myNum(), 0, PortNum.ADMIN_APP, withKey.toByteString(), wantAck = true, wantResponse = wantResponse, id = id) }
        catch (e: Exception) { adminAnswers.remove(id); throw e }
    }

    /** The radio's answer to each tracked write, waiting at most [adminAckTimeoutMs] in all; null = no answer. */
    private suspend fun answers(ids: List<Int>): List<MeshProtos.Routing.Error?> {
        val end = clock() + adminAckTimeoutMs
        return ids.map { id ->
            val d = adminAnswers[id]
            val left = end - clock()
            val a = if (d == null) null else if (left > 0) withTimeoutOrNull(left) { d.await() } else if (d.isCompleted) d.await() else null
            adminAnswers.remove(id); a
        }
    }

    /** Get a fresh session passkey (the node sends one with any get_x_response). Older firmware may not: we go on without. */
    suspend fun ensurePasskey(timeoutMs: Long = 5000): Boolean {
        if (passkey != null && clock() - passkeyAtMs < PASSKEY_TTL_MS) return true
        val w = CompletableDeferred<Unit>(); passkeyWaiter = w
        admin(AdminMessage.newBuilder().setGetOwnerRequest(true).build(), wantResponse = true)
        return withTimeoutOrNull(timeoutMs) { w.await() } != null
    }

    /**
     * Apply admin writes in one edit transaction (the radio saves and restarts once on commit), then
     * re-read the settings. The local snapshot is updated right away so the UI doesn't flicker.
     */
    suspend fun applyWrites(writes: List<AdminMessage>, transaction: Boolean = writes.size > 1 || writes.any { !it.hasSetChannel() }) {
        if (writes.isEmpty()) return
        ensurePasskey()
        // A lone set_channel is applied without a transaction: the radio saves it without restarting.
        // Every write asks for an ack; the radio answers each one as it takes it (or refuses it with a Routing error,
        // e.g. a string longer than its buffer: then it drops that whole section). All are answered before the commit.
        val begin = if (transaction) admin(AdminMessage.newBuilder().setBeginEditSettings(true).build(), track = true) else null
        val ids = writes.map { admin(it, track = true) }
        val got = answers(listOfNotNull(begin) + ids).let { if (begin != null) it.drop(1) else it }
        var commitAnswer: MeshProtos.Routing.Error? = MeshProtos.Routing.Error.NONE
        if (transaction) {
            // Commit even after a refusal, so the radio isn't left with an open edit: it saves what it took and restarts.
            val c = admin(AdminMessage.newBuilder().setCommitEditSettings(true).build(), track = true)
            commitAnswer = answers(listOf(c)).single() // no answer is fine here: the radio may restart first
        }
        val taken = writes.filterIndexed { i, _ -> got[i] == MeshProtos.Routing.Error.NONE }
        _state.update { st -> st.copy(snapshot = taken.fold(st.snapshot) { s, w -> s.applying(w) }) }
        // No re-read here: our copy follows what the radio took, and a commit restarts the radio, which drops the link
        // (or says "rebooted"); the reconnect then downloads everything fresh. Never a second want_config on this link.
        val refused = writes.indices.filter { got[it] != null && got[it] != MeshProtos.Routing.Error.NONE }
        val silent = writes.indices.filter { got[it] == null }
        if (commitAnswer != null && commitAnswer != MeshProtos.Routing.Error.NONE)
            throw WriteRefused(writes.map(::sectionName), "Your radio didn't save the changes (it said ${commitAnswer.name}). Try again.")
        if (refused.isNotEmpty()) {
            note("radio refused: " + refused.joinToString { "${sectionName(writes[it])} (${got[it]!!.name})" })
            val what = refused.map { sectionName(writes[it]) }
            throw WriteRefused(what, "Your radio didn't take ${what.joinToString(" and ")}, so ${if (what.size == 1) "that wasn't" else "those weren't"} saved." +
                (if (taken.isNotEmpty()) " Everything else was." else "") + " Try again; if it keeps happening, update the radio's firmware.")
        }
        if (silent.isNotEmpty()) {
            note("no answer for: " + silent.joinToString { sectionName(writes[it]) })
            throw WriteRefused(silent.map { sectionName(writes[it]) }, "Your radio didn't confirm the save. Check it's still connected and try again.")
        }
    }

    @Volatile private var connections = 0
    /** Set by [setOwner]: (connection count, reboot count) at the rename, until the NodeInfo nudge is sent. */
    @Volatile private var renamedAt: Pair<Int, Int>? = null

    /**
     * After a rename the radio's NodeInfo throttle survives the restart, so others could see the old name for
     * up to 30 minutes. Once reconnected (new link or a restart since the rename) send ONE heartbeat with
     * nonce 1, which makes the radio broadcast its NodeInfo. The firmware ignores a nonce-1 request within 60 s
     * of its last NodeInfo (a join or a quick second rename hits that), so [renameRetryMs] later, if still
     * connected, ONE more follows, then never again; a newer rename cancels a pending retry (same as iOS).
     * Never otherwise: each one goes over the air.
     */
    private fun announceIfRenamed() {
        val r = renamedAt ?: return
        if (connections <= r.first && _state.value.rebootCount <= r.second) return
        renamedAt = null
        val gen = renameGen
        scope.launch {
            try { sendNonceOne(); note("sent NodeInfo nudge after rename") }
            catch (_: IOException) { if (gen == renameGen) renamedAt = r; return@launch }
            delay(renameRetryMs)
            if (gen != renameGen || renamedAt != null || _link.value != Link.Ready || transport == null) return@launch
            try { sendNonceOne(); note("sent the one NodeInfo nudge retry") } catch (_: IOException) {}
        }
    }

    /** Bumped by every rename: a retry from an older rename sees a different number and stays quiet. */
    @Volatile private var renameGen = 0

    private suspend fun sendNonceOne() = sendRaw(ToRadio.newBuilder().setHeartbeat(MeshProtos.Heartbeat.newBuilder().setNonce(1)).build())

    /**
     * A rename carries the two names (cut to the firmware's 24 and 4 bytes) and the radio's own two licence flags, and
     * nothing else: never a stored User round-tripped, so nothing that reached our state from a packet can be written
     * back (CODE-REVIEW H1). The flags come from our own radio's answer ([RadioState.owner]: its config download or a
     * get_owner reply); dropping them would clear a licensed operator's setting (PARITY-REVIEW B19).
     */
    private fun ownerUser(longName: String, shortName: String): MeshProtos.User {
        val own = _state.value.owner
        val u = MeshProtos.User.newBuilder().setLongName(com.efmesh.core.rules.TextLimits.clip(longName, com.efmesh.core.rules.TextLimits.LONG_NAME_BYTES))
            .setShortName(com.efmesh.core.rules.TextLimits.clip(shortName, com.efmesh.core.rules.TextLimits.SHORT_NAME_BYTES))
            .setIsLicensed(own?.isLicensed ?: false)
        if (own != null && own.hasIsUnmessagable()) u.isUnmessagable = own.isUnmessagable
        return u.build()
    }

    private fun noteOwner(u: MeshProtos.User) {
        renameGen++
        renamedAt = connections to _state.value.rebootCount
        _state.update { st ->
            val n = st.myNodeNum
            val old = st.owner
            // Our local copy keeps what the radio told us (id, hardware, licence) with the new names on top.
            val shown = old?.toBuilder()?.setLongName(u.longName)?.setShortName(u.shortName)?.build() ?: u
            val s2 = st.copy(owner = shown)
            if (n != null) s2.withNode(n, (st.nodes[n] ?: NodeEntry(n)).copy(user = shown)) else s2
        }
    }

    /** "Your name on the radio". On its own, the radio saves it and restarts (so no answer in time is fine; a refusal isn't). */
    suspend fun setOwner(longName: String, shortName: String) {
        val u = ownerUser(longName, shortName)
        ensurePasskey()
        val a = answers(listOf(admin(AdminMessage.newBuilder().setSetOwner(u).build(), track = true))).single()
        if (a != null && a != MeshProtos.Routing.Error.NONE) {
            note("radio refused the name (${a.name})")
            throw WriteRefused(listOf("your name"), "Your radio didn't take the new name. Try again.")
        }
        noteOwner(u)
    }

    /**
     * First-run set-up: the EF writes (and squad) plus the radio's name in ONE edit transaction, so the
     * radio saves everything and restarts once on commit instead of once for the settings and again for
     * the name. With no name it is [applyWrites]; with no writes it is [setOwner].
     */
    suspend fun applySetup(writes: List<AdminMessage>, longName: String?, shortName: String?) {
        if (longName.isNullOrBlank()) return applyWrites(writes)
        if (writes.isEmpty()) return setOwner(longName, shortName.orEmpty())
        val u = ownerUser(longName, shortName.orEmpty())
        try { applyWrites(writes + AdminMessage.newBuilder().setSetOwner(u).build(), transaction = true) }
        catch (e: WriteRefused) { if ("your name" !in e.sections) noteOwner(u); throw e } // the name was saved: still announce it
        noteOwner(u)
    }

    /**
     * A broker message for the radio (ToRadio.mqttClientProxyMessage). The radio drops proxy messages before its
     * config_complete (PhoneAPI), so this sends only while [Link.Ready]; returns false otherwise.
     */
    suspend fun sendProxyToRadio(msg: MeshProtos.MqttClientProxyMessage): Boolean {
        if (_link.value != Link.Ready || transport == null) return false
        return try { sendRaw(ToRadio.newBuilder().setMqttClientProxyMessage(msg).build()); true } catch (_: IOException) { false }
    }

    suspend fun setChannel(ch: Channel) = applyWrites(listOf(AdminMessage.newBuilder().setSetChannel(ch).build()))

    /**
     * Give the radio the phone's position (for radios without GPS). Goes to our own radio only, not the air.
     * Waits for the radio's 10 s position slot; a newer fix arriving meanwhile replaces this one (returns false).
     */
    suspend fun sendPhonePosition(latitude: Double, longitude: Double, altitudeM: Int? = null, timeSec: Int = (clock() / 1000).toInt()): Boolean {
        val gen = ++phoneFixGen
        // A precise fix (precision_bits 32, the radio truncates per channel), altitude only when the phone has one, and the
        // fix's own time (PARITY-REVIEW B23, as the iPhone app).
        val pos = MeshProtos.Position.newBuilder().setLatitudeI(Math.round(latitude * 1e7).toInt()).setLongitudeI(Math.round(longitude * 1e7).toInt())
            .setTime(timeSec).setPrecisionBits(32).setLocationSource(MeshProtos.Position.LocSource.LOC_EXTERNAL)
        if (altitudeM != null) pos.altitude = altitudeM
        return sendPosition(myNum(), 0, pos.build().toByteString(), stillWanted = { gen == phoneFixGen }) != null
    }

    /**
     * Send our position now on one channel, at that channel's precision (never finer: the app must not
     * weaken the privacy settings). Returns false when the channel has position off.
     */
    suspend fun sharePosition(channel: Int, latitude: Double, longitude: Double, timeSec: Int = (clock() / 1000).toInt()): Boolean {
        val prec = _state.value.snapshot.channel(channel)?.settings?.moduleSettings?.positionPrecision ?: 0
        if (prec == 0) return false
        val lat = truncate(Math.round(latitude * 1e7).toInt(), prec); val lon = truncate(Math.round(longitude * 1e7).toInt(), prec)
        val pos = MeshProtos.Position.newBuilder().setLatitudeI(lat).setLongitudeI(lon).setTime(timeSec).setPrecisionBits(prec)
            .setLocationSource(MeshProtos.Position.LocSource.LOC_EXTERNAL).build()
        // Same 10 s slot as the phone fixes: held until then, never refused.
        sendPosition(BROADCAST, channel, pos.toByteString())
        return true
    }

    // ---------------------------------------------------------------- bounds (CODE-REVIEW M2)

    private fun conversationKey(m: ChatMessage): Long =
        if (m.to == BROADCAST) m.channel.toLong() else (1L shl 40) or ((if (m.mine) m.to else m.from).toLong() and 0xffffffffL)

    /** Newest [maxPerConversation] per conversation and [maxMessages] in all; the list is in arrival order. */
    private fun capped(list: List<ChatMessage>): List<ChatMessage> {
        if (list.isEmpty()) return list
        val key = conversationKey(list.last())
        var out = list
        val inConv = out.count { conversationKey(it) == key }
        if (inConv > maxPerConversation) {
            var drop = inConv - maxPerConversation
            out = out.filter { m -> if (drop > 0 && conversationKey(m) == key) { drop--; false } else true }
        }
        if (out.size > maxMessages) {
            // Past the total, the oldest non-squad messages go first (the squad chat is what people came for).
            val squads = _state.value.snapshot.liveChannels.filter { com.efmesh.core.rules.Checker.classify(it) == "squad" }.map { it.index.toLong() }.toSet()
            var drop = out.size - maxMessages
            out = out.filter { m -> if (drop > 0 && conversationKey(m) !in squads) { drop--; false } else true }
            if (out.size > maxMessages) out = out.drop(out.size - maxMessages)
        }
        return out
    }

    /** Put one node, then forget the longest-unheard ones past [maxNodes] (never us, never a radio heard on a squad channel). */
    private fun RadioState.withNode(num: Int, e: NodeEntry): RadioState {
        val m = nodes + (num to e)
        if (m.size <= maxNodes) return copy(nodes = m)
        val squads = snapshot.liveChannels.filter { com.efmesh.core.rules.Checker.classify(it) == "squad" }.map { it.index }.toSet()
        val me = myNodeNum
        val keep = (maxNodes * 9) / 10
        val evictable = m.values.filter { it.num != me && it.num != num && squads.none { s -> s in it.heardOnChannelMs } }
            .sortedBy { it.lastHeardMs ?: 0L }
        val gone = evictable.take(m.size - keep).map { it.num }.toSet()
        return copy(nodes = m - gone)
    }
}

/** The radio refused (or never answered) an admin write. [message] is plain words for the setup screen. */
class WriteRefused(val sections: List<String>, message: String) : IOException(message)

/** What a write changes, in words a person knows. */
fun sectionName(w: AdminMessage): String = when (w.payloadVariantCase) {
    AdminMessage.PayloadVariantCase.SET_MODULE_CONFIG -> when (w.setModuleConfig.payloadVariantCase) {
        ModuleConfig.PayloadVariantCase.MQTT -> "the Forest gateway (MQTT) settings"
        ModuleConfig.PayloadVariantCase.TELEMETRY -> "the battery report settings"
        ModuleConfig.PayloadVariantCase.NEIGHBOR_INFO -> "the signal report settings"
        ModuleConfig.PayloadVariantCase.STORE_FORWARD -> "the message store settings"
        ModuleConfig.PayloadVariantCase.EXTERNAL_NOTIFICATION -> "the buzzer settings"
        else -> "a module setting"
    }
    AdminMessage.PayloadVariantCase.SET_CONFIG -> when (w.setConfig.payloadVariantCase) {
        Config.PayloadVariantCase.LORA -> "the radio (LoRa) settings"
        Config.PayloadVariantCase.DEVICE -> "the device settings"
        Config.PayloadVariantCase.POSITION -> "the position settings"
        Config.PayloadVariantCase.DISPLAY -> "the display settings"
        Config.PayloadVariantCase.NETWORK -> "the Wi-Fi settings"
        else -> "a radio setting"
    }
    AdminMessage.PayloadVariantCase.SET_CHANNEL -> w.setChannel.settings.name.ifEmpty { if (w.setChannel.index == 0) "the default chat" else "" }
        .let { if (it.isEmpty()) "chat ${w.setChannel.index}" else if (it.startsWith("the ")) it else "the $it chat" }
    AdminMessage.PayloadVariantCase.SET_OWNER -> "your name"
    else -> "a setting"
}

/** Firmware's precision truncation (PositionModule): keep the top [bits] bits, then move to the cell centre. */
/** Keep the newest time per channel. */
internal fun Map<Int, Long>.heard(channel: Int, atMs: Long): Map<Int, Long> = if ((this[channel] ?: Long.MIN_VALUE) >= atMs) this else this + (channel to atMs)

fun truncate(valueI: Int, bits: Int): Int {
    if (bits <= 0 || bits >= 32) return valueI
    return (valueI and (-1 shl (32 - bits))) + (1 shl (31 - bits))
}

fun Snapshot.withChannel(c: Channel): Snapshot {
    if (c.index !in 0..7) return this
    val list = channels.toMutableList()
    while (list.size <= c.index) list += null
    list[c.index] = c
    return copy(channels = list)
}

/** What a write does to our local copy of the settings (mirrors what the radio stores). */
fun Snapshot.applying(w: AdminMessage): Snapshot = when (w.payloadVariantCase) {
    AdminMessage.PayloadVariantCase.SET_CHANNEL -> withChannel(w.setChannel)
    AdminMessage.PayloadVariantCase.SET_CONFIG -> w.setConfig.let { c -> when (c.payloadVariantCase) {
        Config.PayloadVariantCase.LORA -> copy(lora = c.lora); Config.PayloadVariantCase.DEVICE -> copy(device = c.device)
        Config.PayloadVariantCase.POSITION -> copy(position = c.position); Config.PayloadVariantCase.DISPLAY -> copy(display = c.display)
        Config.PayloadVariantCase.NETWORK -> copy(network = c.network); else -> this } }
    AdminMessage.PayloadVariantCase.SET_MODULE_CONFIG -> w.setModuleConfig.let { c -> when (c.payloadVariantCase) {
        ModuleConfig.PayloadVariantCase.MQTT -> copy(mqtt = c.mqtt); ModuleConfig.PayloadVariantCase.TELEMETRY -> copy(telemetry = c.telemetry)
        ModuleConfig.PayloadVariantCase.STORE_FORWARD -> copy(storeForward = c.storeForward); ModuleConfig.PayloadVariantCase.NEIGHBOR_INFO -> copy(neighborInfo = c.neighborInfo)
        ModuleConfig.PayloadVariantCase.EXTERNAL_NOTIFICATION -> copy(externalNotification = c.externalNotification); else -> this } }
    else -> this
}
