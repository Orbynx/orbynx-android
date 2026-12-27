package com.orbynx.orbynx_android.calls

import android.os.Build
import android.os.OutcomeReceiver
import android.os.SystemClock
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import androidx.annotation.RequiresApi
import com.orbynx.orbynx_android.app.OrbynxApplication
import com.orbynx.protocol.CallAction
import com.orbynx.protocol.CallAudio
import com.orbynx.protocol.CallResult.Failure
import com.orbynx.protocol.PhoneCall
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * How Android lets an app next to the one for calls see and handle them
 * completely: also mute them, hold them, and choose the microphone. The system
 * starts it during a call, but only if Orbynx has the special access
 * `MANAGE_ONGOING_CALLS`. Without it, [SystemCalls] does what it can.
 *
 * It shows nothing on this phone. Everything here happens on the main thread.
 */
class PhoneCallService : InCallService(), CallController {
    /** What stays the same for as long as a call exists. */
    private class Known(val id: String, var answeredAt: Long? = null)

    private val phoneCalls get() = (application as OrbynxApplication).calls
    private val known = LinkedHashMap<Call, Known>()
    private val _live = MutableStateFlow(LiveCalls())
    override val live: StateFlow<LiveCalls> = _live.asStateFlow()

    private var audio = LiveAudio(isMuted = false, devices = emptyList(), device = null)

    /** By their ids. Since Android 14. */
    private var endpoints = emptyMap<String, CallEndpoint>()

    private val listener = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) = update()
        override fun onDetailsChanged(call: Call, details: Call.Details) = update()
        override fun onParentChanged(call: Call, parent: Call?) = update()
        override fun onConferenceableCallsChanged(call: Call, others: MutableList<Call>) = update()
    }

    override fun onCallAdded(call: Call) {
        known[call] = Known(UUID.randomUUID().toString())
        call.registerCallback(listener)
        update()
        phoneCalls.connected(this)
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(listener)
        known.remove(call)
        update()
    }

    override fun onDestroy() {
        _live.value = LiveCalls()
        phoneCalls.disconnected(this)
        super.onDestroy()
    }

    private fun update() {
        val calls = known.mapNotNull { (call, known) -> read(call, known) }
        _live.value = LiveCalls(calls, if (calls.isEmpty()) null else audio)
    }

    /** `null` for one that is over or part of a conference, or that is on another device. */
    private fun read(call: Call, known: Known): LiveCall? {
        val details = call.details ?: return null
        if (call.parent != null || details.hasProperty(Call.Details.PROPERTY_IS_EXTERNAL_CALL)) return null
        val state = when (details.state) {
            Call.STATE_RINGING, Call.STATE_SIMULATED_RINGING -> PhoneCall.State.STATE_RINGING
            Call.STATE_NEW, Call.STATE_CONNECTING, Call.STATE_DIALING, Call.STATE_PULLING_CALL, Call.STATE_SELECT_PHONE_ACCOUNT ->
                PhoneCall.State.STATE_DIALING
            Call.STATE_ACTIVE -> PhoneCall.State.STATE_ACTIVE
            Call.STATE_HOLDING -> PhoneCall.State.STATE_HOLDING
            else -> return null
        }
        if (known.answeredAt == null && details.connectTimeMillis > 0 && (state == PhoneCall.State.STATE_ACTIVE || state == PhoneCall.State.STATE_HOLDING)) {
            known.answeredAt = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - details.connectTimeMillis).coerceAtLeast(0)
        }
        return LiveCall(
            id = known.id,
            number = details.handle?.takeIf { it.scheme == "tel" && details.handlePresentation == TelecomManager.PRESENTATION_ALLOWED }?.schemeSpecificPart,
            state = state,
            answeredAt = known.answeredAt,
            actions = when (state) {
                PhoneCall.State.STATE_RINGING -> listOf(CallAction.CALL_ACTION_ANSWER, CallAction.CALL_ACTION_DECLINE)
                PhoneCall.State.STATE_HOLDING -> listOf(CallAction.CALL_ACTION_END, CallAction.CALL_ACTION_RESUME)
                PhoneCall.State.STATE_ACTIVE if details.can(Call.Details.CAPABILITY_HOLD) ->
                    listOf(CallAction.CALL_ACTION_END, CallAction.CALL_ACTION_HOLD)
                else -> listOf(CallAction.CALL_ACTION_END)
            },
            name = details.contactDisplayName
                ?: details.callerDisplayName?.takeIf { details.callerDisplayNamePresentation == TelecomManager.PRESENTATION_ALLOWED },
        )
    }

    override suspend fun control(call: String, action: CallAction): Failure? = withContext(Dispatchers.Main) {
        val target = known.entries.find { it.value.id == call }?.key ?: return@withContext Failure.FAILURE_GONE
        val actions = _live.value.calls.find { it.id == call }?.actions ?: return@withContext Failure.FAILURE_GONE
        if (action !in actions) return@withContext Failure.FAILURE_FAILED
        when (action) {
            CallAction.CALL_ACTION_ANSWER -> target.answer(VideoProfile.STATE_AUDIO_ONLY)
            CallAction.CALL_ACTION_DECLINE -> target.reject(Call.REJECT_REASON_DECLINED)
            CallAction.CALL_ACTION_END -> target.disconnect()
            CallAction.CALL_ACTION_HOLD -> target.hold()
            CallAction.CALL_ACTION_RESUME -> target.unhold()
            else -> return@withContext Failure.FAILURE_FAILED
        }
        null
    }

    override suspend fun mute(isMuted: Boolean): Failure? = withContext(Dispatchers.Main) {
        if (known.isEmpty()) return@withContext Failure.FAILURE_GONE
        setMuted(isMuted)
        null
    }

    @Suppress("DEPRECATION") // Android 13 has nothing else.
    override suspend fun use(device: String): Failure? = withContext(Dispatchers.Main) {
        if (audio.devices.none { it.id == device }) return@withContext Failure.FAILURE_GONE
        if (Build.VERSION.SDK_INT >= 34) return@withContext switchTo(endpoints[device] ?: return@withContext Failure.FAILURE_GONE)
        setAudioRoute(device.toInt())
        null
    }

    @RequiresApi(34)
    private suspend fun switchTo(endpoint: CallEndpoint): Failure? = withTimeoutOrNull(SWITCH_MILLIS) {
        suspendCancellableCoroutine { continuation ->
            requestCallEndpointChange(endpoint, mainExecutor, object : OutcomeReceiver<Void, CallEndpointException> {
                override fun onResult(result: Void?) {
                    if (continuation.isActive) continuation.resume(Result.success(Unit))
                }

                override fun onError(error: CallEndpointException) {
                    if (continuation.isActive) continuation.resume(Result.failure(error))
                }
            })
        }
    }.let { if (it?.isSuccess == true) null else Failure.FAILURE_FAILED }

    // Where the sound goes. Since Android 14, headsets have names here.

    @RequiresApi(34)
    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        endpoints = availableEndpoints.associateBy { it.identifier.toString() }
        audio = audio.copy(devices = endpoints.mapNotNull { (id, endpoint) ->
            val kind = when (endpoint.endpointType) {
                CallEndpoint.TYPE_EARPIECE -> CallAudio.Kind.KIND_EARPIECE
                CallEndpoint.TYPE_SPEAKER -> CallAudio.Kind.KIND_SPEAKER
                CallEndpoint.TYPE_WIRED_HEADSET -> CallAudio.Kind.KIND_WIRED
                CallEndpoint.TYPE_BLUETOOTH -> CallAudio.Kind.KIND_BLUETOOTH
                else -> return@mapNotNull null
            }
            CallDevice(id, endpoint.endpointName.toString(), kind)
        })
        update()
    }

    @RequiresApi(34)
    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        audio = audio.copy(device = callEndpoint.identifier.toString())
        update()
    }

    @RequiresApi(34)
    override fun onMuteStateChanged(isMuted: Boolean) {
        audio = audio.copy(isMuted = isMuted)
        update()
    }

    @Deprecated("Android 13 has nothing else")
    @Suppress("DEPRECATION")
    override fun onCallAudioStateChanged(state: CallAudioState) {
        if (Build.VERSION.SDK_INT >= 34) return
        audio = LiveAudio(state.isMuted, ROUTES.filter { state.supportedRouteMask and it.id.toInt() != 0 }, state.route.toString())
        update()
    }

    private companion object {
        /** A headset needs a moment to connect. Shorter than the Mac waits. */
        const val SWITCH_MILLIS = 8_000L

        @Suppress("DEPRECATION")
        val ROUTES = listOf(
            CallDevice(CallAudioState.ROUTE_EARPIECE.toString(), "Phone", CallAudio.Kind.KIND_EARPIECE),
            CallDevice(CallAudioState.ROUTE_SPEAKER.toString(), "Speaker", CallAudio.Kind.KIND_SPEAKER),
            CallDevice(CallAudioState.ROUTE_WIRED_HEADSET.toString(), "Wired headset", CallAudio.Kind.KIND_WIRED),
            CallDevice(CallAudioState.ROUTE_BLUETOOTH.toString(), "Bluetooth", CallAudio.Kind.KIND_BLUETOOTH),
        )
    }
}
