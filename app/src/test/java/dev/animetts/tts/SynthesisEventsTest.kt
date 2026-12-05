package dev.animetts.tts

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class SynthesisEventsTest {
    @Test fun unexpectedWorkerExitAfterPcmCannotLeaveConsumerWaiting() {
        val events = ArrayBlockingQueue<Any>(3)
        val publishedAudio = byteArrayOf(1, 0)
        val nativeFailure = AssertionError("Unexpected worker failure")
        val worker = FutureTask<Unit> {
            events.add(publishedAudio)
            throw nativeFailure
        }.apply { run() }

        val window = FirstAudioWindow(start = 0, timeoutMs = 1_000)
        val stopped = AtomicBoolean(false)
        assertSame(publishedAudio, awaitSynthesisEvent(events, worker, 0, stopped) { it })
        window.accept(100)
        val error = awaitSynthesisEvent(events, worker, 0, stopped) { it } as IllegalStateException
        assertSame(nativeFailure, error.cause)
        assertFalse(window.canFallback)
    }

    @Test fun queuedTerminalEventWinsCompletionRace() {
        val events = ArrayBlockingQueue<Any>(3)
        val end = Any()
        val completed = FutureTask<Unit> {}.apply { run() }
        val worker = object : Future<Unit> by completed {
            override fun isDone(): Boolean {
                events.add(end)
                return true
            }
        }

        assertSame(end, awaitSynthesisEvent(events, worker, 0, AtomicBoolean()) { it })
    }

    @Test fun aRunningWorkerCanStillDeliverLater() {
        val events = ArrayBlockingQueue<Any>(3)
        val worker = FutureTask<Unit> {}
        assertNull(awaitSynthesisEvent(events, worker, 0, AtomicBoolean()) { it })
    }

    @Test fun cancellationWinsWorkerExitDuringQueueWait() {
        val events = ArrayBlockingQueue<Any>(3)
        val stopped = AtomicBoolean(false)
        val completed = FutureTask<Unit> {}.apply { run() }
        val worker = object : Future<Unit> by completed {
            override fun isDone(): Boolean {
                stopped.set(true)
                return true
            }
        }

        assertThrows(CancellationException::class.java) {
            awaitSynthesisEvent(events, worker, 0, stopped) { fail("Cancellation reported as inference failure") }
        }
    }
}
