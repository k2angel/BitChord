package com.music.bitchord.data.discord

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Serializes Discord presence writes into one latest-wins stream.
 *
 * Presence updates are full activity replacements, and they can be triggered
 * independently by track changes, seeks, setting edits, measured audio quality
 * and delayed artwork arrival. Sending those concurrently risks an older
 * payload landing last. This keeps one pending command and one sender: newer
 * commands replace anything not yet sent, while an already-running send is
 * allowed to finish before the latest one goes out.
 */
internal class DiscordPresencePublisher(
    private val scope: CoroutineScope,
    private val send: suspend (DiscordPresence) -> Unit,
    private val clear: suspend () -> Unit,
    private val onError: (Throwable) -> Unit = {},
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private sealed interface Command {
        data class Show(val presence: DiscordPresence) : Command

        data object Clear : Command
    }

    private val lock = Any()
    private var pending: Command? = null
    private var draining = false
    private var generation = 0L
    private var job: Job? = null

    fun show(presence: DiscordPresence) = enqueue(Command.Show(presence))

    fun clear() = enqueue(Command.Clear)

    /**
     * Drops pending work and aborts an in-flight sender when the RPC session
     * itself is being replaced or torn down.
     */
    fun reset() {
        synchronized(lock) {
            generation++
            pending = null
            draining = false
            job?.cancel()
            job = null
        }
    }

    private fun enqueue(command: Command) {
        val start =
            synchronized(lock) {
                pending = command
                if (!draining) {
                    draining = true
                    true
                } else {
                    false
                }
            }
        if (start) {
            val activeGeneration = synchronized(lock) { generation }
            job =
                scope.launch(dispatcher) {
                    drain(activeGeneration)
                }
        }
    }

    private suspend fun drain(activeGeneration: Long) {
        while (true) {
            val command =
                synchronized(lock) {
                    if (activeGeneration != generation) return
                    val next = pending
                    if (next == null) {
                        draining = false
                        return
                    }
                    pending = null
                    next
                }
            try {
                when (command) {
                    is Command.Show -> send(command.presence)
                    Command.Clear -> clear()
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                onError(failure)
            }
        }
    }
}
