// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import com.efmesh.app.model.AppModel
import com.efmesh.core.radio.Link
import com.efmesh.core.radio.RadioSession
import com.efmesh.core.radio.RadioTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** CODE-REVIEW-ANDROID H2: Disconnect then a quick Connect must never orphan the new session. */
class SessionOwnerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun tearDown() { scope.cancel() }

    /** A link that never answers; once [gate] is set, every send waits for it (so close() hangs until released). */
    private class GatedTransport(val order: MutableList<String>, val name: String) : RadioTransport {
        override val label = "fake $name"
        @Volatile var gate: CompletableDeferred<Unit>? = null
        val opens = AtomicInteger()
        @Volatile var closed = false
        override suspend fun open() { opens.incrementAndGet(); synchronized(order) { order += "open $name" } }
        override suspend fun send(toRadio: ByteArray) { gate?.await() }
        override suspend fun receive(): ByteArray = awaitCancellation()
        override fun close() { if (!closed) { closed = true; synchronized(order) { order += "close $name" } } }
    }

    private suspend fun until(ms: Long = 5000, cond: () -> Boolean) = withTimeoutOrNull(ms) { while (!cond()) delay(20); true } ?: false

    @Test fun disconnectThenQuickConnectKeepsTheNewSession() = runBlocking {
        val model = AppModel(null, scope, uplinkAvailable = false)
        val order = mutableListOf<String>()
        val t1 = GatedTransport(order, "one"); val t2 = GatedTransport(order, "two")
        val s1 = RadioSession({ t1 }, scope, reconnect = false)
        val s2 = RadioSession({ t2 }, scope, reconnect = false)
        model.startSession(s1, "Radio one", bluetooth = false).join()
        assertTrue(until { t1.opens.get() == 1 })

        val release = CompletableDeferred<Unit>(); t1.gate = release // the old session's close() now hangs on its "disconnect" write
        model.disconnect()
        model.startSession(s2, "Radio two", bluetooth = false)
        assertSame("the new session is the app's at once", s2, model.current())
        delay(300)
        assertEquals("the new link waits until the old one is closed (a radio takes one Bluetooth client)", 0, t2.opens.get())

        release.complete(Unit)
        assertTrue(until { t2.opens.get() == 1 })
        delay(200)
        assertSame("still the new session after the old close finished", s2, model.current())
        assertEquals(Link.Closed, s1.link.value)
        assertFalse("the new one is alive", s2.link.value == Link.Closed)
        assertEquals(listOf("open one", "close one", "open two"), synchronized(order) { order.toList() })
        assertEquals("Radio two", model.radio.value.radioName)
    }

    @Test fun connectWhileConnectedClosesTheOldFirst() = runBlocking {
        val model = AppModel(null, scope, uplinkAvailable = false)
        val order = mutableListOf<String>()
        val t1 = GatedTransport(order, "one"); val t2 = GatedTransport(order, "two"); val t3 = GatedTransport(order, "three")
        model.startSession(RadioSession({ t1 }, scope, reconnect = false), "1", bluetooth = false).join()
        model.startSession(RadioSession({ t2 }, scope, reconnect = false), "2", bluetooth = false)
        val s3 = RadioSession({ t3 }, scope, reconnect = false)
        model.startSession(s3, "3", bluetooth = false).join()
        assertSame(s3, model.current())
        assertTrue(until { t3.opens.get() == 1 })
        assertEquals("the skipped middle session never opened a link", 0, t2.opens.get())
        assertTrue(t1.closed)
        model.disconnect()
        assertEquals(null, model.current())
        assertTrue(until { t3.closed })
    }
}
