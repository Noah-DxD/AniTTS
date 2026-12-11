package dev.animetts.tts

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Per-request progress for an opted-in debug TTS client. No text, audio or voice identifiers. */
internal class LiveSynthesisTrace(private val stateful: Boolean) {
    private data class Step(val name: String, val atMs: Long = SystemClock.elapsedRealtime())
    private data class Native(val active: Step?, val last: String, val returns: Long)

    private val id = nextId.incrementAndGet()
    private val startMs = SystemClock.elapsedRealtime()
    @Volatile private var worker = Step("queued")
    @Volatile private var consumer = Step("accepted")
    @Volatile private var native = Native(null, "none", 0)
    @Volatile private var queue = Step("idle")
    @Volatile private var termination = Step("idle")
    @Volatile private var stopRequested = false
    @Volatile private var producedBytes = 0L
    @Volatile private var acceptedBytes = 0L
    @Volatile private var firstAcceptedMs = -1L
    @Volatile private var lastAcceptedMs = -1L
    @Volatile private var error = "none"
    @Volatile private var source = "none"

    private val pulse = monitor.scheduleWithFixedDelay({ report("progress") }, 5, 5, TimeUnit.SECONDS)

    init { report("started") }

    fun worker(phase: String) { worker = Step(phase) }
    fun consumer(phase: String) { consumer = Step(phase) }
    fun native(name: String?, opening: Boolean) {
        val before = native
        native = if (name != null) {
            before.copy(active = Step(if (opening) "open/$name" else "run/$name"))
        } else {
            Native(null, before.active?.name ?: before.last, before.returns + 1)
        }
    }
    fun queue(event: String) { queue = Step(event) }
    fun termination(phase: String) { termination = Step(phase) }
    fun requestStop() { stopRequested = true }
    fun produced(bytes: Int) { producedBytes += bytes }
    fun accepted(bytes: Int) {
        val now = SystemClock.elapsedRealtime() - startMs
        if (firstAcceptedMs < 0) firstAcceptedMs = now
        lastAcceptedMs = now
        acceptedBytes += bytes
    }
    fun failed(cause: Throwable) { error = cause.javaClass.simpleName }
    fun completed(path: String) { source = path.replace(' ', '-') }

    fun finish() {
        pulse.cancel(false)
        report("finished")
    }

    private fun report(event: String) {
        val now = SystemClock.elapsedRealtime()
        val currentNative = native
        fun age(step: Step) = "${step.name}/${(now - step.atMs).coerceAtLeast(0)}ms"
        Log.i(TAG, "id=$id mode=${if (stateful) "stateful" else "original"} event=$event elapsedMs=${now - startMs}" +
            " worker=${age(worker)} consumer=${age(consumer)} queue=${age(queue)}" +
            " native=${currentNative.active?.let(::age) ?: "idle"} lastNative=${currentNative.last} nativeReturns=${currentNative.returns}" +
            " stopRequested=$stopRequested termination=${age(termination)} failure=$error source=$source" +
            " producedBytes=$producedBytes acceptedBytes=$acceptedBytes firstPcmMs=$firstAcceptedMs lastPcmMs=$lastAcceptedMs")
    }

    private companion object {
        const val TAG = "AniTtsTrace"
        val nextId = AtomicLong()
        val monitor by lazy {
            ScheduledThreadPoolExecutor(1) { action ->
                Thread(action, "AniTts trace").apply { isDaemon = true }
            }.apply { removeOnCancelPolicy = true }
        }
    }
}
