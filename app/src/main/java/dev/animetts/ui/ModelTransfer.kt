package dev.animetts.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.os.SystemClock
import dev.animetts.R
import dev.animetts.engine.BackendId
import dev.animetts.tts.Runtime
import java.util.concurrent.atomic.AtomicBoolean

class ModelTransfer : Service() {
    companion object {
        private val active = AtomicBoolean(false)
        private val cancelled = AtomicBoolean(false)
        @Volatile var message = ""
            private set
        val busy get() = active.get()
        fun start(context: Context, operation: String, uri: Uri? = null,
                  backend: BackendId = Runtime.get(context).backend) {
            if (!active.compareAndSet(false, true)) return
            cancelled.set(false)
            message = "Preparing model files…"
            try {
                val intent = Intent(context, ModelTransfer::class.java).setAction(operation).setData(uri)
                    .putExtra("backend", backend.name)
                if (uri != null) {
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (android.provider.DocumentsContract.isTreeUri(uri)) intent.addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                }
                context.startForegroundService(intent)
            } catch (e: Exception) { active.set(false); throw e }
        }
        fun cancel() { cancelled.set(true); message = "Cancelling…" }
        fun clearResult() { if (!busy) message = "" }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    private fun notification(text: String, percent: Int): Notification {
        val intent = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java).putExtra("models", true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "model-transfer").setSmallIcon(R.drawable.ic_voice)
            .setContentTitle("Anime Voice model").setContentText(text).setContentIntent(intent)
            .setOnlyAlertOnce(true).setOngoing(true).setProgress(100, percent.coerceAtLeast(0), percent < 0).build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("model-transfer", "Model installation", NotificationManager.IMPORTANCE_LOW))
        startForeground(12, notification(message, -1))
        val op = intent?.action
        val uri = intent?.data
        Thread({
            try {
                val rt = Runtime.get(this)
                val id = intent?.getStringExtra("backend")?.let(BackendId::valueOf) ?: rt.backend
                val pack = rt.model(id)
                var last = 0L
                val progress: (Long, Long) -> Unit = { done, total ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - last >= 500) {
                        last = now
                        val percent = (100 * done / total.coerceAtLeast(1)).toInt()
                        message = "$percent% · ${done / 1048576} of ${total / 1048576} MiB"
                        notifications.notify(12, notification(message, percent))
                    }
                }
                if (op == "verify") {
                    check(pack.verify(cancelled::get, progress)) { "Model integrity check failed" }
                } else rt.install(id) {
                    when (op) {
                        "download" -> pack.download(cancelled::get, progress)
                        "directory" -> pack.importDirectory(requireNotNull(uri), cancelled::get, progress)
                        "zip" -> pack.importZip(requireNotNull(uri), cancelled::get, progress)
                        else -> error("Unknown install method")
                    }
                }
                message = "${id.label} integrity verified"
            } catch (e: Exception) {
                val reason = e.cause ?: e
                message = if (cancelled.get()) "Cancelled · staged downloads can resume" else reason.message ?: "Model installation failed"
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                active.set(false)
                stopSelf(startId)
            }
        }, "model-transfer").start()
        return START_NOT_STICKY
    }
    override fun onDestroy() { if (active.get()) cancelled.set(true); super.onDestroy() }
    override fun onTimeout(startId: Int, fgsType: Int) {
        cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }
}
