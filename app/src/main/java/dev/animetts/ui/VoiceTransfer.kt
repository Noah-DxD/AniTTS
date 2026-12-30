package dev.animetts.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import android.text.format.Formatter
import dev.animetts.R
import dev.animetts.tts.Runtime
import dev.animetts.voices.Phase
import dev.animetts.voices.Problem
import dev.animetts.voices.Tier
import dev.animetts.voices.describe
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** Keeps a library download alive in the background. One voice at a time. */
class VoiceTransfer : Service() {
    internal data class State(val voice: String = "", val running: Boolean = false, val message: String = "",
                              val done: Long = 0, val total: Long = 0, val failed: Boolean = false)
    companion object {
        private val active = AtomicBoolean(false)
        private val cancelled = AtomicBoolean(false)
        @Volatile internal var state = State()
            private set

        internal fun start(context: Context, voice: String, tier: Tier) {
            check(active.compareAndSet(false, true)) { Problem.BUSY.text }
            cancelled.set(false)
            state = State(voice, true, "Preparing…")
            try {
                context.startForegroundService(Intent(context, VoiceTransfer::class.java)
                    .putExtra("voice", voice).putExtra("tier", tier.id))
            } catch (e: Exception) { active.set(false); state = State(); throw e }
        }
        fun cancel() {
            if (!active.get()) return
            cancelled.set(true)
            state = state.copy(message = "Cancelling…")
        }
        fun clear() { if (!active.get()) state = State() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(voice: String, state: State): Notification {
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java).putExtra("voice", voice)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val percent = if (state.total > 0) (100 * state.done / state.total).toInt() else -1
        return Notification.Builder(this, "voice-transfer").setSmallIcon(R.drawable.ic_voice)
            .setContentTitle("Installing navigation voice").setContentText(state.message).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true).setProgress(100, percent.coerceAtLeast(0), percent < 0).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val voice = intent?.getStringExtra("voice").orEmpty()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("voice-transfer", "Voice downloads", NotificationManager.IMPORTANCE_LOW))
        startForeground(15, notification(voice, state))
        Thread({
            try {
                val rt = Runtime.get(this)
                val tier = requireNotNull(Tier.of(intent?.getStringExtra("tier")))
                var last = 0L
                val installed = rt.voices.install(voice, tier, cancelled::get) { phase, done, total ->
                    val now = SystemClock.elapsedRealtime()
                    if (!cancelled.get() && (phase == Phase.VERIFYING || done == total || now - last >= 250)) {
                        last = now
                        fun size(n: Long) = Formatter.formatShortFileSize(this, n)
                        state = if (phase == Phase.VERIFYING) State(voice, true, "Checking recordings…")
                            else State(voice, true, "Downloading · ${size(done)} of ${size(total)}", done, total)
                        notifications.notify(15, notification(voice, state))
                    }
                }
                state = State(voice, message = "${installed.tier?.label} library installed.")
            } catch (_: CancellationException) {
                state = State(voice, message = Problem.CANCELLED.text)
            } catch (e: Exception) {
                android.util.Log.w("AniTTS", "Voice install failed", e)
                state = State(voice, message = describe(e), failed = true)
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                active.set(false)
                stopSelf(startId)
            }
        }, "voice-transfer").start()
        return START_NOT_STICKY
    }

    override fun onDestroy() { cancel(); super.onDestroy() }
    override fun onTimeout(startId: Int, fgsType: Int) {
        cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }
}
