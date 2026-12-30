// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.AppModel
import com.efmesh.app.model.Conversation
import com.efmesh.app.model.NO_SQUAD_FOR_DM
import com.efmesh.app.model.RadioView
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.RadioState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.meshtastic.proto.Portnums.PortNum

/** PARITY-REVIEW B2 / Lead decision: a direct message goes out on the squad's slot, never on slot 0 (the public key). */
class DirectMessageTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun tearDown() { scope.cancel() }
    private suspend fun until(ms: Long = 5000, cond: () -> Boolean) = withTimeoutOrNull(ms) { while (!cond()) delay(20); true } ?: false

    @Test fun dmChannelIsTheSquadSlot() {
        val v = RadioView(state = RadioState(snapshot = Samples.ready, configComplete = true))
        assertEquals(Samples.squadIndex, v.dmChannel)
        assertTrue(Samples.squadIndex != 0)
        assertNull("no squad: no slot, never the public one", RadioView(state = RadioState(snapshot = Samples.fresh, configComplete = true)).dmChannel)
    }

    @Test fun aDirectMessageGoesOutOnTheSquadSlot() = runBlocking {
        val model = AppModel(null, scope, uplinkAvailable = false)
        val radio = ScriptedRadio(Samples.ready)
        model.startSession(RadioSession({ radio }, scope, reconnect = false), "Radio", bluetooth = false).join()
        assertTrue(until { model.radio.value.link == Link.Ready })
        assertTrue(model.send("hi Alex", Conversation.Direct(0x22)))
        assertTrue(until { radio.packets.any { it.decoded.portnum == PortNum.TEXT_MESSAGE_APP } })
        val p = radio.packets.first { it.decoded.portnum == PortNum.TEXT_MESSAGE_APP }
        assertEquals(0x22, p.to); assertEquals(Samples.squadIndex, p.channel)
        model.disconnect()
    }

    @Test fun noSquadNoDirectMessage() = runBlocking {
        val model = AppModel(null, scope, uplinkAvailable = false)
        val radio = ScriptedRadio(Samples.fresh)
        model.startSession(RadioSession({ radio }, scope, reconnect = false), "Radio", bluetooth = false).join()
        assertTrue(until { model.radio.value.link == Link.Ready })
        assertFalse(model.send("hi", Conversation.Direct(0x22)))
        assertEquals(NO_SQUAD_FOR_DM, model.lastError.value)
        delay(300)
        assertTrue("nothing went out on slot 0", radio.packets.none { it.decoded.portnum == PortNum.TEXT_MESSAGE_APP })
        model.disconnect()
    }
}
