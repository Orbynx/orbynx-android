package com.orbynx.orbynx_android.calls

import android.os.SystemClock
import com.orbynx.orbynx_android.communication.CallLimits
import com.orbynx.orbynx_android.communication.PhotoLimits
import com.orbynx.orbynx_android.communication.TimePosition
import com.orbynx.orbynx_android.communication.after
import com.orbynx.orbynx_android.communication.callResult
import com.orbynx.orbynx_android.communication.callsMessage
import com.orbynx.orbynx_android.communication.firstPage
import com.orbynx.orbynx_android.communication.listFailed
import com.orbynx.orbynx_android.messages.ContactNames
import com.orbynx.orbynx_android.messages.PhoneNumbers
import com.orbynx.orbynx_android.shared.printable
import com.orbynx.protocol.CallAudio
import com.orbynx.protocol.CallAudioKt
import com.orbynx.protocol.CallListRequest
import com.orbynx.protocol.CallRecord
import com.orbynx.protocol.CallResult
import com.orbynx.protocol.CallResult.Failure
import com.orbynx.protocol.CallState
import com.orbynx.protocol.FileListFailure.Reason
import com.orbynx.protocol.PeerMessage
import com.orbynx.protocol.PeerMessage.ContentCase
import com.orbynx.protocol.PhoneCall
import com.orbynx.protocol.PhoneContact
import com.orbynx.protocol.callAudio
import com.orbynx.protocol.callRecord
import com.orbynx.protocol.callState
import com.orbynx.protocol.phoneCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A call in the history. */
data class StoredCall(
    val id: Long,
    /** `null` if the caller hid it. */
    val number: String?,
    /** As the system saved it back then. */
    val name: String?,
    val kind: CallRecord.Kind,
    /** Unix milliseconds. */
    val time: Long,
    val seconds: Long,
)

/** The history that the system keeps. Everything is blocking, and `null` means that it can't be read. */
interface CallStore {
    /** Whether this phone's user lets Orbynx read the history, and make and handle calls. */
    fun isAllowed(): Boolean

    /** In any order. */
    fun calls(): List<StoredCall>?

    /** Every number of every contact. */
    fun contacts(): List<PhoneContact>?

    /** Whenever the history or the contacts may have changed. It never fails. */
    fun changes(): Flow<Unit>
}

/**
 * This phone's calls: which ones there are now, what a Mac's user wants with
 * them, and the history. Their sound never leaves the phone, because Android
 * gives it to no other app.
 *
 * Names and numbers are private: never log them.
 */
class PhoneCalls(
    private val store: CallStore,
    /** Handles calls while there is no [PhoneCallService]. */
    private val system: CallController,
    /** Whether Android starts [PhoneCallService] during a call. */
    private val canManageCalls: () -> Boolean,
    /** Calls a number. It can throw a runtime exception. */
    private val place: (String) -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val access = MutableStateFlow(false)
    private val audioAccess = MutableStateFlow(false)
    private val service = MutableStateFlow<CallController?>(null)
    private val live = MutableStateFlow(LiveCalls())

    /** Counts the changes of the history. */
    private val history = MutableStateFlow(0)

    /** Reading all contacts takes a while, so it doesn't happen again for each change of a call. */
    @Volatile private var names: ContactNames? = null

    /** The system doesn't tell when the user allows it. Call it when that may have happened. */
    fun checkAccess(): Boolean {
        audioAccess.value = canManageCalls()
        return store.isAllowed().also { access.value = it }
    }

    fun connected(controller: CallController) {
        audioAccess.value = canManageCalls() // It can have been allowed since the last call.
        service.value = controller
    }

    fun disconnected(controller: CallController) {
        service.update { if (it === controller) null else it }
    }

    /** Follows the calls until cancelled. Without it, [states] never changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run() {
        checkAccess()
        access.collectLatest { isAllowed ->
            live.value = LiveCalls()
            if (!isAllowed) return@collectLatest
            coroutineScope {
                launch {
                    store.changes().conflate().collect {
                        names = null
                        history.update { it + 1 }
                        // The end of a call changes several things in a row.
                        delay(PAUSE_MILLIS)
                    }
                }
                val seen = system.live.stateIn(this)
                service.flatMapLatest { controller ->
                    controller?.live ?: seen.transformLatest {
                        // The service is on its way, or has just gone, and knows more. Without this,
                        // the same call would come up twice.
                        if (it.calls.isNotEmpty() && canManageCalls()) delay(SERVICE_MILLIS)
                        emit(it)
                    }
                }.collect { live.value = it }
            }
        }
    }

    /** Now, and after every change. Never fails. */
    fun states(): Flow<CallState> = flow {
        checkAccess()
        emitAll(
            combine(access, audioAccess, live, history, ::Snapshot).distinctUntilChanged().conflate().map(::message),
        )
    }

    private data class Snapshot(val access: Boolean, val audioAccess: Boolean, val live: LiveCalls, val history: Int)

    private fun message(snapshot: Snapshot): CallState = callState {
        if (!snapshot.access) return@callState
        access = true
        history = snapshot.history
        audioAccess = snapshot.audioAccess
        calls += snapshot.live.calls.takeLast(CallLimits.MAX_CALLS).map(::message)
        snapshot.live.audio?.let { audio = message(it) }
    }

    private fun message(call: LiveCall): PhoneCall = phoneCall {
        id = call.id
        cleaned(call.number)?.let { number = it }
        cleaned(call.number?.let(::name) ?: call.name)?.let { name = it }
        state = call.state
        call.answeredAt?.let { seconds = ((now() - it) / 1_000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt() }
        actions += call.actions
    }

    private fun message(audio: LiveAudio): CallAudio = callAudio {
        muted = audio.isMuted
        devices += audio.devices.take(CallLimits.MAX_DEVICES).map {
            CallAudioKt.device {
                id = it.id
                name = cleaned(it.name) ?: "Headset"
                kind = it.kind
            }
        }
        audio.device?.let { device = it }
    }

    private fun name(number: String): String? {
        val known = names ?: ContactNames(store.contacts().orEmpty()).also { names = it }
        return known.name(number)
    }

    /** Blocking. Always has an answer: `calls` or `filesFailed`. */
    fun list(request: CallListRequest): PeerMessage {
        if (!store.isAllowed()) return listFailed(request.id, Reason.REASON_NO_ACCESS)
        val query = printable(request.query, CallLimits.MAX_QUERY).ifEmpty { null }
        val contacts = ContactNames(store.contacts().orEmpty()) // Without the contacts, there are only numbers.
        val stored = store.calls() ?: return listFailed(request.id, Reason.REASON_UNREADABLE)
        val all = stored
            .filter { !request.missed || it.kind == CallRecord.Kind.KIND_MISSED }
            // Someone may have been renamed since then.
            .map { call -> call.copy(number = cleaned(call.number), name = cleaned(call.number?.let(contacts::name) ?: call.name)) }
            .filter { call ->
                query == null || call.name?.contains(query, ignoreCase = true) == true || call.number?.let { PhoneNumbers.matches(it, query) } == true
            }
            .sortedByDescending { it.position }
        val rest = all.after(request.page) { it.position } ?: return listFailed(request.id, Reason.REASON_UNREADABLE)
        return callsMessage(request.id, firstPage(rest, request.page, all.size, { it.position.toString() }) { call ->
            callRecord {
                id = call.id.toString()
                call.number?.let { number = it }
                call.name?.let { name = it }
                kind = call.kind
                time = (call.time / 1_000).coerceIn(0, PhotoLimits.MAX_TIME)
                seconds = call.seconds.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
            }
        })
    }

    /** Carries out a valid request for calls. It always has an answer. */
    suspend fun perform(request: PeerMessage): CallResult = when (request.contentCase) {
        ContentCase.PLACE_CALL -> callResult(request.placeCall.request, attempt {
            place(request.placeCall.to)
            null
        })
        ContentCase.CONTROL_CALL -> callResult(request.controlCall.request, attempt {
            controller.control(request.controlCall.call, request.controlCall.action)
        })
        ContentCase.CHANGE_CALL_AUDIO -> {
            val change = request.changeCallAudio
            callResult(change.request, attempt {
                (if (change.hasMuted()) controller.mute(change.muted) else null) ?: if (change.hasDevice()) controller.use(change.device) else null
            })
        }
        else -> error("Not a request for calls")
    }

    private val controller get() = service.value ?: system

    private suspend fun attempt(work: suspend () -> Failure?): Failure? = try {
        if (store.isAllowed()) work() else Failure.FAILURE_NO_ACCESS
    } catch (e: CancellationException) {
        throw e
    } catch (_: SecurityException) {
        Failure.FAILURE_NO_ACCESS
    } catch (_: RuntimeException) {
        Failure.FAILURE_FAILED
    }

    private val StoredCall.position get() = TimePosition(time, id)

    /** `null` if nothing is left. */
    private fun cleaned(text: String?) = printable(text, CallLimits.MAX_NAME).replace('\n', ' ').trim().ifEmpty { null }

    private companion object {
        const val PAUSE_MILLIS = 500L
        const val SERVICE_MILLIS = 1_500L
    }
}
