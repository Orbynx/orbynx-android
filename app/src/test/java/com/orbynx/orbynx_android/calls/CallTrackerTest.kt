package com.orbynx.orbynx_android.calls

import com.orbynx.protocol.CallAction.CALL_ACTION_ANSWER
import com.orbynx.protocol.CallAction.CALL_ACTION_DECLINE
import com.orbynx.protocol.CallAction.CALL_ACTION_END
import com.orbynx.protocol.PhoneCall.State.STATE_ACTIVE
import com.orbynx.protocol.PhoneCall.State.STATE_RINGING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallTrackerTest {
    private var now = 1_000L
    private var ids = 0
    private val tracker = CallTracker({ now }, { "c${++ids}" })

    @Test fun anIncomingCallIsAnsweredAndEnds() {
        tracker.rings("5550100")
        tracker.rings("5550100") // Android can say it again.
        assertEquals(listOf(LiveCall("c1", "5550100", STATE_RINGING, null, listOf(CALL_ACTION_ANSWER, CALL_ACTION_DECLINE))), tracker.calls)
        now = 5_000
        tracker.isInUse("5550100")
        assertEquals(listOf(LiveCall("c1", "5550100", STATE_ACTIVE, 5_000, listOf(CALL_ACTION_END))), tracker.calls)
        now = 9_000
        tracker.isInUse("5550100")
        assertEquals(5_000L, tracker.calls.single().answeredAt)
        tracker.isIdle()
        assertTrue(tracker.calls.isEmpty())
        tracker.rings(null)
        assertEquals("another call", "c2" to null, tracker.calls.single().run { id to number })
    }

    /** Android doesn't say when the other side answers. */
    @Test fun anOutgoingCallHasNoTime() {
        tracker.isInUse(null)
        tracker.isInUse("5550100")
        assertEquals(listOf(LiveCall("c1", "5550100", STATE_ACTIVE, null, listOf(CALL_ACTION_END))), tracker.calls)
    }

    /** Android ends the current call if it is asked to decline the second one. */
    @Test fun aSecondCallerCanOnlyBeAnswered() {
        tracker.isInUse("1111")
        tracker.rings("2222")
        assertEquals(listOf("1111" to listOf(CALL_ACTION_END), "2222" to listOf(CALL_ACTION_ANSWER)), tracker.calls.map { it.number to it.actions })
        tracker.isInUse(null)
        assertEquals("gave up", listOf("1111"), tracker.calls.map { it.number })
        tracker.rings("3333")
        tracker.answering()
        tracker.isInUse(null)
        assertEquals(listOf("3333"), tracker.calls.map { it.number })
    }
}
