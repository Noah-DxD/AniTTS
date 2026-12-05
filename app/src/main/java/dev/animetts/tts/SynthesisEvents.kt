package dev.animetts.tts

import java.util.concurrent.BlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A worker failure outside the event protocol must still end the request. */
internal fun <T> awaitSynthesisEvent(
    events: BlockingQueue<T>, worker: Future<*>?, waitMs: Long, stopped: AtomicBoolean, failed: (Exception) -> T
): T? {
    val event = events.poll(waitMs, TimeUnit.MILLISECONDS)
    if (stopped.get()) throw CancellationException()
    if (event != null || worker?.isDone != true) return event

    // The worker can enqueue its terminal event between the poll timeout and isDone.
    events.poll()?.let { return it }
    val cause = try {
        worker.get()
        null
    } catch (error: ExecutionException) {
        error.cause ?: error
    } catch (error: CancellationException) {
        error
    }
    if (stopped.get()) throw CancellationException()
    return failed(IllegalStateException("Inference worker exited without completing the request", cause))
}
