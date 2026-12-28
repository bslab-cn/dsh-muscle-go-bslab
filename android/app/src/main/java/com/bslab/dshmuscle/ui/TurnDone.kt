package com.bslab.dshmuscle.ui

import com.bslab.dshmuscle.Link
import com.bslab.dshmuscle.AppViewModel
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import com.bslab.dshmuscle.data.ChatItem

/**
 * Notices the one moment a whole turn is seen to end: the same conversation, loaded, going from busy
 * to idle under this watch. A new watch, or one told to [forget], starts from nothing.
 */
internal class TurnWatch {
    private var sessionId: String? = null
    private var firstRows: List<ChatItem>? = null
    private var outage = false
    private var doubtful = false
    private var seenBusy = false

    fun forget() {
        sessionId = null
        firstRows = null
        doubtful = false
        seenBusy = false
    }

    /**
     * While [loading], "busy" only repeats what the session list claimed, so it is not looked at.
     * After the computer was out of reach ([online] false) the rows on screen are the old ones until
     * a new snapshot arrives: their "busy" only counts once they move.
     */
    fun finished(session: String, busy: Boolean, rows: List<ChatItem>, loading: Boolean = false, online: Boolean = true): Boolean {
        if (!online) outage = true
        if (loading || !online) {
            forget()
            return false
        }
        if (session != sessionId) {
            forget()
            sessionId = session
            firstRows = rows
            doubtful = busy && outage
            outage = false
            seenBusy = busy && !doubtful
            return false
        }
        if (!busy) {
            val ended = seenBusy
            seenBusy = false
            doubtful = false
            return ended
        }
        if (!doubtful || rows != firstRows) {
            doubtful = false
            seenBusy = true
        }
        return false
    }
}

/**
 * Whether that turn ended well enough to say so: nothing stopped, failed or was cut short since the
 * last message that was actually sent, and the computer is not waiting for an approval or answer.
 */
internal fun turnEndedWell(rows: List<ChatItem>, waiting: Boolean): Boolean {
    if (waiting) return false
    val from = rows.indexOfLast { it is ChatItem.User && !it.pending && !it.queued }
    return rows.drop(from + 1).none { it is ChatItem.Outcome || (it is ChatItem.Assistant && it.interrupted) }
}

/**
 * One buzz when a whole turn ends well; steps finishing inside it stay silent. It reads the state
 * directly and only while the app is in front, with a new watch every time it comes back, so nothing
 * that happened out of sight is reported as if it had just been seen.
 */
@Composable
internal fun TurnDoneBuzz(vm: AppViewModel) {
    val haptics by rememberUpdatedState(LocalHaptics.current)
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(vm, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val watch = TurnWatch()
            vm.state.collect { s ->
                val chat = s.chat
                if (chat == null) {
                    watch.forget()
                } else if (watch.finished(chat.sessionId, chat.running, chat.rows, loading = chat.loading, online = s.link == Link.Online) &&
                    turnEndedWell(chat.rows, waiting = s.requests.any { it.sessionId == chat.sessionId })
                ) {
                    haptics?.confirm()
                }
            }
        }
    }
}
