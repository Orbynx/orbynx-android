package com.orbynx.orbynx_android.calls

import com.orbynx.orbynx_android.communication.Page
import com.orbynx.orbynx_android.communication.callAudioChanged
import com.orbynx.orbynx_android.communication.callControlled
import com.orbynx.orbynx_android.communication.callListRequest
import com.orbynx.orbynx_android.communication.callPlaced
import com.orbynx.orbynx_android.communication.callResult
import com.orbynx.orbynx_android.communication.fileListFailure
import com.orbynx.orbynx_android.communication.page
import com.orbynx.orbynx_android.communication.pageRequest
import com.orbynx.orbynx_android.communication.phoneContact
import com.orbynx.protocol.CallAction
import com.orbynx.protocol.CallAudio
import com.orbynx.protocol.CallRecord
import com.orbynx.protocol.CallRecord.Kind
import com.orbynx.protocol.CallResult.Failure
import com.orbynx.protocol.CallState
import com.orbynx.protocol.FileListFailure.Reason
import com.orbynx.protocol.PhoneCall.State
import com.orbynx.protocol.PhoneContact
import com.orbynx.protocol.callState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneCallsTest {
    private class FakeStore : CallStore {
        var allowed = true
        var calls: List<StoredCall>? = emptyList()
        var contacts: List<PhoneContact>? = emptyList()
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 100)
        override fun isAllowed() = allowed
        override fun calls() = calls
        override fun contacts() = contacts
        override fun changes() = changes
    }

    private class FakeController : CallController {
        override val live = MutableStateFlow(LiveCalls())
        val done = ArrayList<String>()
        var failure: Failure? = null
        override suspend fun control(call: String, action: CallAction) = failure.also { done += "$action $call" }
        override suspend fun mute(isMuted: Boolean) = failure.also { done += "mute $isMuted" }
        override suspend fun use(device: String) = failure.also { done += "use $device" }
    }

    private val store = FakeStore()
    private val system = FakeController()
    private val service = FakeController()
    private var canManage = false
    private val placed = ArrayList<String>()
    private var onPlace: () -> Unit = {}
    private var now = 100_000L
    private val calls = PhoneCalls(store, system, { canManage }, { onPlace(); placed += it }, { now })

    private fun live(id: String, number: String? = "5550100", name: String? = null, answeredAt: Long? = null) =
        LiveCall(id, number, State.STATE_ACTIVE, answeredAt, listOf(CallAction.CALL_ACTION_END), name)

    /** What a Mac gets. */
    private fun TestScope.states(): ArrayList<CallState> {
        val states = ArrayList<CallState>()
        backgroundScope.launch { calls.run() }
        backgroundScope.launch { calls.states().collect { states += it } }
        runCurrent()
        return states
    }

    // Now

    @Test fun tellsWhoCalls() = runTest {
        store.contacts = listOf(phoneContact("Maya Chen", "+1 555 5550100"))
        val states = states()
        assertEquals(callState { access = true }, states.single())
        system.live.value = LiveCalls(listOf(live("c1", "+15555550100", name = "SOMEONE", answeredAt = 40_000)))
        runCurrent()
        val call = states.last().callsList.single()
        assertEquals(listOf("c1", "+15555550100", "Maya Chen", 60), listOf(call.id, call.number, call.name, call.seconds))
        system.live.value = LiveCalls(listOf(live("c2", null)))
        runCurrent()
        val hidden = states.last().callsList.single()
        assertFalse(hidden.hasNumber() || hidden.hasName() || hidden.hasSeconds())
        system.live.value = LiveCalls()
        runCurrent()
        assertEquals(0, states.last().callsCount)
    }

    @Test fun withoutAccessItTellsNothing() = runTest {
        store.allowed = false
        val states = states()
        system.live.value = LiveCalls(listOf(live("c1")))
        runCurrent()
        assertEquals(listOf(callState { }), states)
        store.allowed = true
        calls.checkAccess()
        runCurrent()
        assertTrue(states.last().access)
        assertEquals(1, states.last().callsCount)
    }

    /** The service knows more, so the simple way only fills in if it doesn't come. */
    @Test fun theServiceReplacesTheSimpleWay() = runTest {
        canManage = true
        val states = states()
        system.live.value = LiveCalls(listOf(live("simple")))
        runCurrent()
        assertEquals("waits for the service", 0, states.last().callsCount)
        service.live.value = LiveCalls(
            listOf(live("full")), LiveAudio(true, listOf(CallDevice("b1", "Buds", CallAudio.Kind.KIND_BLUETOOTH)), "b1"),
        )
        calls.connected(service)
        runCurrent()
        assertEquals("full", states.last().callsList.single().id)
        assertTrue(states.last().audioAccess && states.last().audio.muted)
        assertEquals("Buds", states.last().audio.devicesList.single().name)

        // The call ends: first here, then for the simple way.
        service.live.value = LiveCalls()
        calls.disconnected(service)
        runCurrent()
        system.live.value = LiveCalls()
        advanceTimeBy(5_000)
        assertFalse(states.any { state -> state.callsList.any { it.id == "simple" } })

        system.live.value = LiveCalls(listOf(live("simple")))
        advanceTimeBy(5_000)
        assertEquals("it never came", "simple", states.last().callsList.single().id)
    }

    @Test fun tellsThatTheHistoryChanged() = runTest {
        val states = states()
        store.changes.tryEmit(Unit)
        runCurrent()
        assertEquals(listOf(0, 1), states.map { it.history })
        repeat(5) { store.changes.tryEmit(Unit) }
        advanceTimeBy(10_000)
        assertEquals("several changes in a row are one or two", listOf(0, 1, 2), states.map { it.history })
    }

    // Commands

    @Test fun handlesCallsAndTheirAudio() = runTest {
        assertEquals(callResult(1, null), calls.perform(callPlaced(1, "+15550100")))
        assertEquals(listOf("+15550100"), placed)
        assertEquals(callResult(2, null), calls.perform(callControlled(2, "c1", CallAction.CALL_ACTION_END)))
        calls.connected(service)
        assertEquals(callResult(3, null), calls.perform(callAudioChanged(3, muted = false, device = "b1")))
        assertEquals(listOf("CALL_ACTION_END c1"), system.done)
        assertEquals(listOf("mute false", "use b1"), service.done)
        service.failure = Failure.FAILURE_GONE
        assertEquals(callResult(4, Failure.FAILURE_GONE), calls.perform(callControlled(4, "c1", CallAction.CALL_ACTION_END)))
    }

    @Test fun saysWhyItDidNotWork() = runTest {
        onPlace = { throw SecurityException() }
        assertEquals(Failure.FAILURE_NO_ACCESS, calls.perform(callPlaced(1, "+15550100")).failure)
        onPlace = { throw IllegalStateException() }
        assertEquals(Failure.FAILURE_FAILED, calls.perform(callPlaced(1, "+15550100")).failure)
        store.allowed = false
        onPlace = {}
        assertEquals(Failure.FAILURE_NO_ACCESS, calls.perform(callPlaced(1, "+15550100")).failure)
        assertTrue(placed.isEmpty())
    }

    // History

    private fun list(query: String? = null, missed: Boolean = false, limit: Int = 100, cursor: String? = null): Page<CallRecord> =
        calls.list(callListRequest(7, pageRequest(limit, cursor), query, missed)).calls.also { assertEquals(7, it.id) }.page

    private fun fillHistory() {
        store.contacts = listOf(phoneContact("Maya Chen", "098765 43210"))
        store.calls = listOf(
            StoredCall(1, "+919876543210", "Old Name", Kind.KIND_INCOMING, 1_000, 75),
            StoredCall(2, null, null, Kind.KIND_MISSED, 3_000, 0),
            StoredCall(3, "5550100", "Saved then", Kind.KIND_MISSED, 2_000, 0),
            StoredCall(4, "9876543210", null, Kind.KIND_OUTGOING, 3_000, 5),
        )
    }

    @Test fun listsTheNewestCallFirst() {
        fillHistory()
        val page = list()
        assertEquals(listOf("4", "2", "3", "1"), page.items.map { it.id })
        assertEquals(listOf("Maya Chen", "", "Saved then", "Maya Chen"), page.items.map { it.name })
        assertEquals(75 to 1L, page.items.last().run { seconds to time })
        assertFalse(page.items[1].hasNumber())
        assertNull(page.next)
    }

    @Test fun searchesAndFiltersTheHistory() {
        fillHistory()
        assertEquals(listOf("4", "1"), list("maya").items.map { it.id })
        assertEquals("the name of today counts", 0, list("old name").total)
        assertEquals(listOf("3"), list("555-01").items.map { it.id })
        assertEquals(listOf("2", "3"), list(missed = true).items.map { it.id })
        assertEquals(listOf("3"), list("saved", missed = true).items.map { it.id })
    }

    /** A new call moves all others, but no page skips or repeats one. */
    @Test fun pagesGoOnWhereTheLastEnded() {
        fillHistory()
        val first = list(limit = 2)
        assertEquals(4, first.total)
        store.calls = store.calls.orEmpty() + StoredCall(5, "1", null, Kind.KIND_INCOMING, 9_000, 1)
        assertEquals(listOf("3", "1"), list(limit = 2, cursor = first.next).items.map { it.id })
    }

    @Test fun saysWhyThereIsNoHistory() {
        val request = callListRequest(7, pageRequest(10))
        store.calls = null
        assertEquals(fileListFailure(7, Reason.REASON_UNREADABLE), calls.list(request).filesFailed)
        store.calls = emptyList()
        assertEquals(fileListFailure(7, Reason.REASON_UNREADABLE), calls.list(callListRequest(7, pageRequest(10, "x"))).filesFailed)
        store.allowed = false
        assertEquals(fileListFailure(7, Reason.REASON_NO_ACCESS), calls.list(request).filesFailed)
    }
}
