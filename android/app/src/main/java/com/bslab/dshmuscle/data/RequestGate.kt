package com.bslab.dshmuscle.data

import kotlinx.coroutines.CancellationException

/**
 * Hands out request tokens. A token stays current only until the next [begin] or [invalidate],
 * so a slow answer to an old request can never write into a newer round or another session.
 */
class RequestGate {
    private var seq = 0L

    @Synchronized
    fun begin(): Long {
        seq += 1
        return seq
    }

    @Synchronized
    fun invalidate() {
        seq += 1
    }

    @Synchronized
    fun isCurrent(token: Long): Boolean = token == seq
}

sealed interface GuardedLoad<out T> {
    data class Success<T>(val value: T) : GuardedLoad<T>
    data class Failed(val error: Throwable) : GuardedLoad<Nothing>
    data object Stale : GuardedLoad<Nothing>
}

/**
 * Runs [block] and reports how it ended for [token]. Cancellation is rethrown untouched so it is
 * never shown as an error; anything the old request produced after being superseded is [GuardedLoad.Stale].
 */
suspend fun <T> RequestGate.runGuarded(token: Long, block: suspend () -> T): GuardedLoad<T> {
    val value = try {
        block()
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Throwable) {
        return if (isCurrent(token)) GuardedLoad.Failed(e) else GuardedLoad.Stale
    }
    return if (isCurrent(token)) GuardedLoad.Success(value) else GuardedLoad.Stale
}
