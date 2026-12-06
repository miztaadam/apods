package com.fenix.apods.engine.transport

import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.model.ControlCommand
import com.fenix.apods.protocol.model.ControlId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface CommandResult {
    data class Confirmed(val echoedValue: ByteArray) : CommandResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Confirmed) return false
            return echoedValue.contentEquals(other.echoedValue)
        }

        override fun hashCode(): Int = echoedValue.contentHashCode()
    }

    data object TimedOut : CommandResult

    data class TransportError(val reason: String) : CommandResult
}

/**
 * Serializes outbound AACP control commands via a FIFO [Channel], waits for the matching hardware
 * `CONTROL_COMMAND` echo up to [ackTimeoutMs], retries up to [maxRetries] times (re-sending any
 * [preflight] packet before each attempt), and leaves zero background coroutines running when idle.
 */
class AacpCommandQueue(
    private val scope: CoroutineScope,
    private val writePacket: suspend (ByteArray) -> Boolean,
    private val ackTimeoutMs: Long = 800L,
    private val maxRetries: Int = 2
) {
    init {
        require(ackTimeoutMs > 0L) { "ackTimeoutMs must be > 0, got $ackTimeoutMs" }
        require(maxRetries >= 0) { "maxRetries must be >= 0, got $maxRetries" }
    }

    private sealed interface AttemptOutcome {
        data class Confirmed(val echoedValue: ByteArray) : AttemptOutcome
        data class Aborted(val reason: String) : AttemptOutcome
    }

    private class QueuedCommand(
        val id: ControlId,
        val value: ByteArray,
        val preflight: (() -> ByteArray)?,
        val requireHardwareEcho: Boolean,
        val silentApplyWaitMs: Long,
        val completion: CompletableDeferred<CommandResult> = CompletableDeferred()
    ) {
        @Volatile
        var cancelled: Boolean = false
    }

    private class ActiveWaiter(
        val command: QueuedCommand
    ) {
        var currentSignal: CompletableDeferred<AttemptOutcome>? = null
        var resolvedOutcome: AttemptOutcome? = null

        fun completeAttempt(outcome: AttemptOutcome) {
            resolvedOutcome = outcome
            currentSignal?.complete(outcome)
        }
    }

    private val lock = Any()
    private val channel = Channel<QueuedCommand>(Channel.UNLIMITED)
    private var workerJob: Job? = null
    private var activeWaiter: ActiveWaiter? = null

    suspend fun sendVerified(
        id: ControlId,
        value: ByteArray,
        preflight: (() -> ByteArray)? = null,
        requireHardwareEcho: Boolean = true,
        silentApplyWaitMs: Long = DEFAULT_SILENT_APPLY_WAIT_MS
    ): CommandResult {
        if (!scope.isActive) {
            return CommandResult.TransportError("Command queue scope inactive")
        }
        val cmd = QueuedCommand(
            id = id,
            value = value.copyOf(),
            preflight = preflight,
            requireHardwareEcho = requireHardwareEcho,
            silentApplyWaitMs = silentApplyWaitMs.coerceAtLeast(1L)
        )
        var jobToStart: Job? = null
        val launchedJob = synchronized(lock) {
            if (!scope.isActive) {
                null
            } else {
                channel.trySend(cmd)
                if (workerJob?.isActive != true) {
                    val created = scope.launch(start = CoroutineStart.LAZY) { runWorker() }
                    workerJob = created
                    jobToStart = created
                }
                workerJob
            }
        }
        jobToStart?.start()
        if (launchedJob == null || launchedJob.isCancelled || !scope.isActive) {
            synchronized(lock) {
                cmd.cancelled = true
                cmd.completion.complete(CommandResult.TransportError("Command queue scope inactive"))
            }
            return CommandResult.TransportError("Command queue scope inactive")
        }
        return try {
            cmd.completion.await()
        } catch (ce: CancellationException) {
            synchronized(lock) {
                cmd.cancelled = true
                val active = activeWaiter
                if (active != null && active.command === cmd) {
                    active.completeAttempt(AttemptOutcome.Aborted("Caller cancelled"))
                }
            }
            throw ce
        }
    }

    fun onControlEcho(command: ControlCommand) {
        synchronized(lock) {
            val active = activeWaiter ?: return
            if (active.currentSignal == null) return
            if (active.command.id == command.id && matchesControlValue(active.command.value, command.value)) {
                active.completeAttempt(AttemptOutcome.Confirmed(command.value.copyOf()))
            }
        }
    }

    fun cancelAll(reason: String) {
        synchronized(lock) {
            activeWaiter?.let { active ->
                activeWaiter = null
                active.completeAttempt(AttemptOutcome.Aborted(reason))
                active.command.completion.complete(CommandResult.TransportError(reason))
            }
            while (true) {
                val queued = channel.tryReceive().getOrNull() ?: break
                queued.cancelled = true
                queued.completion.complete(CommandResult.TransportError(reason))
            }
        }
    }

    private suspend fun runWorker() {
        val myJob = currentCoroutineContext()[Job]
        try {
            while (currentCoroutineContext().isActive) {
                val waiter = synchronized(lock) {
                    val item = channel.tryReceive().getOrNull()
                    if (item == null) {
                        if (workerJob === myJob) workerJob = null
                        null
                    } else {
                        ActiveWaiter(item).also { activeWaiter = it }
                    }
                } ?: break

                if (waiter.command.cancelled || waiter.command.completion.isCompleted) {
                    synchronized(lock) {
                        if (activeWaiter === waiter) activeWaiter = null
                    }
                    continue
                }
                executeCommand(waiter)
            }
        } finally {
            val wasCancelled = myJob?.isCancelled == true
            synchronized(lock) {
                if (workerJob === myJob) {
                    workerJob = null
                }
            }
            if (wasCancelled) {
                cancelAll("Command queue worker cancelled")
            }
        }
    }

    private suspend fun executeCommand(waiter: ActiveWaiter) {
        val cmd = waiter.command
        val totalRetries = if (cmd.requireHardwareEcho) maxRetries else 0
        val waitMs = if (cmd.requireHardwareEcho) ackTimeoutMs else cmd.silentApplyWaitMs
        try {
            for (attempt in 0..totalRetries) {
                synchronized(lock) {
                    if (cmd.cancelled || cmd.completion.isCompleted) {
                        if (activeWaiter === waiter) activeWaiter = null
                        return
                    }
                    waiter.resolvedOutcome = null
                    waiter.currentSignal = null
                }

                val preflightBytes = cmd.preflight?.invoke()
                if (preflightBytes != null) {
                    val preflightWrite = safeWrite(preflightBytes)
                    if (!preflightWrite.first) {
                        finishWithResult(waiter, CommandResult.TransportError(preflightWrite.second))
                        return
                    }
                }

                val attemptSignal = synchronized(lock) {
                    if (cmd.cancelled || cmd.completion.isCompleted) {
                        if (activeWaiter === waiter) activeWaiter = null
                        return
                    }
                    CompletableDeferred<AttemptOutcome>().also {
                        waiter.currentSignal = it
                    }
                }

                val cmdPacket = AacpPacketCodec.encodeControlCommand(cmd.id, cmd.value)
                val cmdWrite = safeWrite(cmdPacket)
                if (!cmdWrite.first) {
                    finishWithResult(waiter, CommandResult.TransportError(cmdWrite.second))
                    return
                }

                val timedOutcome = withTimeoutOrNull(waitMs) {
                    attemptSignal.await()
                }

                val resultToComplete = synchronized(lock) {
                    val finalOutcome = timedOutcome ?: waiter.resolvedOutcome
                    waiter.currentSignal = null
                    when (finalOutcome) {
                        is AttemptOutcome.Confirmed -> {
                            if (activeWaiter === waiter) activeWaiter = null
                            CommandResult.Confirmed(finalOutcome.echoedValue)
                        }
                        is AttemptOutcome.Aborted -> {
                            if (activeWaiter === waiter) activeWaiter = null
                            CommandResult.TransportError(finalOutcome.reason)
                        }
                        null -> {
                            if (!cmd.requireHardwareEcho) {
                                if (activeWaiter === waiter) activeWaiter = null
                                CommandResult.Confirmed(padControlValue(cmd.value))
                            } else if (attempt >= totalRetries) {
                                if (activeWaiter === waiter) activeWaiter = null
                                CommandResult.TimedOut
                            } else {
                                null
                            }
                        }
                    }
                }

                if (resultToComplete != null) {
                    cmd.completion.complete(resultToComplete)
                    return
                }
            }
        } catch (ce: CancellationException) {
            synchronized(lock) {
                if (activeWaiter === waiter) activeWaiter = null
            }
            if (!cmd.completion.isCompleted && !cmd.cancelled) {
                cmd.completion.complete(CommandResult.TransportError("Command worker cancelled"))
            }
            throw ce
        } catch (t: Throwable) {
            finishWithResult(
                waiter,
                CommandResult.TransportError(t.message ?: t::class.simpleName ?: "Command failure")
            )
        }
    }

    private fun finishWithResult(waiter: ActiveWaiter, result: CommandResult) {
        synchronized(lock) {
            waiter.currentSignal = null
            if (activeWaiter === waiter) {
                activeWaiter = null
            }
        }
        waiter.command.completion.complete(result)
    }

    private suspend fun safeWrite(packet: ByteArray): Pair<Boolean, String> {
        return try {
            if (writePacket(packet)) {
                true to ""
            } else {
                false to "AACP transport write rejected"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            false to (t.message ?: t::class.simpleName ?: "AACP write failure")
        }
    }

    private fun matchesControlValue(expected: ByteArray, actual: ByteArray): Boolean {
        if (expected.contentEquals(actual)) return true
        val sentWire = expected.copyOf(minOf(expected.size, MAX_CONTROL_VALUE_BYTES))
        if (trimTrailingZeros(sentWire).contentEquals(trimTrailingZeros(actual))) return true
        // Single-byte bool/enum controls may echo extra firmware status metadata in bytes 1..3.
        return sentWire.size == 1 && actual.isNotEmpty() && actual[0] == sentWire[0]
    }

    private fun padControlValue(value: ByteArray): ByteArray {
        val out = ByteArray(MAX_CONTROL_VALUE_BYTES)
        val copyLen = minOf(value.size, MAX_CONTROL_VALUE_BYTES)
        value.copyInto(out, destinationOffset = 0, startIndex = 0, endIndex = copyLen)
        return out
    }

    private fun trimTrailingZeros(bytes: ByteArray): ByteArray {
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == 0x00.toByte()) {
            end--
        }
        return if (end == bytes.size) bytes else bytes.copyOf(end)
    }

    private companion object {
        const val MAX_CONTROL_VALUE_BYTES: Int = 4
        const val DEFAULT_SILENT_APPLY_WAIT_MS: Long = 250L
    }
}
