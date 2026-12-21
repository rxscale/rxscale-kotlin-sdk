package com.rxscale.patient.video

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import org.jitsi.meet.sdk.BroadcastEvent
import java.util.UUID

/**
 * The video call this process started, tracked outside any composition.
 *
 * From the start of the call until its end, Jitsi's broadcasts are received at application
 * scope, so a screen that is destroyed during the call cannot lose them. Each event is handed to
 * the screen that listens, or kept until a screen with the call's id listens again. Every event
 * is handed over once; `Joined` once per call, and nothing after the call's end.
 *
 * The events arrive on the main thread, where the screens listen; the lock keeps the state
 * consistent should another thread start a call.
 */
internal object CallTracker {
    private val lock = Any()
    private var call: TrackedCall? = null

    private class TrackedCall(val id: String, val broadcasts: LocalBroadcastManager) {
        val pending = ArrayDeque<RxVideoEvent>()
        var listener: ((RxVideoEvent) -> Unit)? = null
        var joined = false
        var ended = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val event = BroadcastEvent(intent)
                videoEvent(event.type, event.data)?.let { receive(id, it) }
            }
        }
    }

    /** Starts tracking a new call and returns its id. A call tracked before is no longer followed. */
    fun start(context: Context): String {
        val next = TrackedCall(UUID.randomUUID().toString(), LocalBroadcastManager.getInstance(context.applicationContext))
        val filter = IntentFilter()
        for (type in REPORTED_JITSI_EVENTS) {
            filter.addAction(type.action)
        }
        synchronized(lock) {
            call?.let(::stopReceiving)
            call = next
            next.broadcasts.registerReceiver(next.receiver, filter)
        }
        return next.id
    }

    /**
     * Hands [listener] the events of call [id]: first those that arrived while no screen listened,
     * then the next ones. Returns `false` when this process tracks no such call: it was started
     * by a process that has since died, or its end was already handed over.
     */
    fun attach(id: String, listener: (RxVideoEvent) -> Unit): Boolean {
        val missed: List<RxVideoEvent>
        synchronized(lock) {
            val current = call?.takeIf { it.id == id } ?: return false
            current.listener = listener
            missed = current.pending.toList()
            current.pending.clear()
            if (current.ended) {
                call = null
            }
        }
        missed.forEach(listener)
        return true
    }

    /** Stops handing events to [listener]; the call's next events are kept for the next screen. */
    fun detach(id: String, listener: (RxVideoEvent) -> Unit) {
        synchronized(lock) {
            val current = call?.takeIf { it.id == id && it.listener === listener } ?: return
            current.listener = null
        }
    }

    private fun receive(id: String, event: RxVideoEvent) {
        val listener: ((RxVideoEvent) -> Unit)?
        synchronized(lock) {
            val current = call?.takeIf { it.id == id && !it.ended } ?: return
            if (event == RxVideoEvent.Joined) {
                if (current.joined) {
                    return
                }
                current.joined = true
            }
            else {
                current.ended = true
                stopReceiving(current)
            }
            listener = current.listener
            if (listener == null) {
                current.pending.addLast(event)
            }
            else if (current.ended) {
                call = null
            }
        }
        listener?.invoke(event)
    }

    private fun stopReceiving(call: TrackedCall) {
        call.broadcasts.unregisterReceiver(call.receiver)
    }

    /** Forgets the tracked call, as a new process would. */
    @VisibleForTesting
    fun clear() {
        synchronized(lock) {
            call?.let(::stopReceiving)
            call = null
        }
    }
}

/**
 * While [callId] is set, hands its events to [onEvent], including those that arrived while this
 * screen did not exist; calls [onUnknown] when this process does not know the call.
 */
@Composable
internal fun TrackedCallEvents(callId: String?, onEvent: (RxVideoEvent) -> Unit, onUnknown: () -> Unit) {
    val currentOnEvent by rememberUpdatedState(onEvent)
    val currentOnUnknown by rememberUpdatedState(onUnknown)
    DisposableEffect(callId) {
        if (callId == null) {
            return@DisposableEffect onDispose {}
        }
        val listener: (RxVideoEvent) -> Unit = { currentOnEvent(it) }
        if (!CallTracker.attach(callId, listener)) {
            currentOnUnknown()
        }
        onDispose { CallTracker.detach(callId, listener) }
    }
}
