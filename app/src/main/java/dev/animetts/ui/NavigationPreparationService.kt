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
import android.util.AtomicFile
import dev.animetts.R
import dev.animetts.tts.Job
import dev.animetts.tts.NavigationPreparationItem
import dev.animetts.tts.NavigationPreparationProgress
import dev.animetts.tts.Runtime
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.CancellationException

/** Explicit, local preparation only. A live TTS request interrupts the current clip. */
class NavigationPreparationService : Service() {
    companion object {
        private const val CHANNEL = "navigation-preparation"
        private const val NOTIFICATION = 13
        private const val PAUSE = "dev.animetts.PAUSE_NAVIGATION_PREPARATION"
        private val lock = Any()
        private var job: Job? = null
        private var discarded = false
        @Volatile internal var state = State()
            private set

        internal data class State(
            val running: Boolean = false,
            val message: String = "",
            val progress: NavigationPreparationProgress = NavigationPreparationProgress()
        )

        private fun plan(context: Context) =
            AtomicFile(File(context.noBackupFilesDir, "navigation-preparation.json"))

        internal fun hasPlan(context: Context) = plan(context).baseFile.isFile

        internal fun start(
            context: Context, items: List<NavigationPreparationItem>, speed: Int, locale: Locale,
            fresh: Boolean = false
        ) = synchronized(lock) {
            check(!state.running) { "A navigation pack is already being prepared" }
            check(!hasPlan(context)) { "Resume or cancel the previous plan before preparing new instructions" }
            val unique = items.distinctBy { Triple(it.text, it.context, it.rate ?: speed) }
            require(unique.size in 1..600) { "Choose between 1 and 600 phrases" }
            val document = JSONObject().put("scope", Runtime.get(context).navigationPreparationScope(speed, locale, fresh))
                .put("fresh", fresh).put("speed", speed).put("language", locale.toLanguageTag()).put("items", JSONArray().apply {
                    for (item in unique) put(JSONObject().put("text", item.text).put("context", item.context)
                        .put("category", item.category).put("label", item.label).put("rate", item.rate))
                })
            val file = plan(context)
            val stream = file.startWrite()
            try {
                stream.write(document.toString().toByteArray(Charsets.UTF_8))
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
            resume(context)
        }

        internal fun resume(context: Context) = synchronized(lock) {
            if (state.running) return@synchronized
            check(hasPlan(context)) { "There is no paused preparation plan" }
            discarded = false
            job = Job()
            state = State(running = true, message = "Preparing navigation audio…")
            try {
                context.startForegroundService(Intent(context, NavigationPreparationService::class.java))
            } catch (e: Exception) {
                job = null
                state = State(message = "Preparation is paused")
                throw e
            }
        }

        internal fun pause(context: Context) {
            val active = synchronized(lock) { job }
            active?.let(Runtime.get(context)::cancel)
        }

        internal fun discard(context: Context) {
            val active = synchronized(lock) {
                discarded = true
                plan(context).delete()
                if (!state.running) state = State(message = "Preparation cancelled")
                job
            }
            active?.let(Runtime.get(context)::cancel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Volatile private var latestStart = 0
    @Volatile private var ownedJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        if (intent?.action == PAUSE) {
            pause(this)
            if (!state.running) stopSelf(startId)
            return START_NOT_STICKY
        }
        val activeJob = synchronized(lock) { job }
        if (activeJob == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (ownedJob === activeJob) return START_NOT_STICKY
        ownedJob = activeJob
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Navigation preparation", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION, notification(state))
        Thread({
            val result = try {
                val json = JSONObject(plan(this).readFully().toString(Charsets.UTF_8))
                val items = json.getJSONArray("items")
                val requested = List(items.length()) { index ->
                    val entry = items.getJSONObject(index)
                    NavigationPreparationItem(entry.getString("text"), if (entry.isNull("context")) null else entry.getString("context"),
                        entry.getString("category"), entry.getString("label"), if (entry.isNull("rate")) null else entry.getInt("rate"))
                }
                var previous = 0L
                val locale = Locale.forLanguageTag(json.optString("language", "ja-JP"))
                Runtime.get(this).prepareNavigationPack(activeJob, requested, json.getInt("speed"), json.getString("scope"), locale,
                    fresh = json.optBoolean("fresh")) { progress ->
                    val next = State(true, "Preparing navigation audio…", progress)
                    state = next
                    val now = SystemClock.elapsedRealtime()
                    if (now - previous >= 750L) {
                        previous = now
                        manager.notify(NOTIFICATION, notification(next))
                    }
                }
                if (state.progress.skipped == 0) {
                    synchronized(lock) { plan(this).delete() }
                    "Navigation pack ready"
                } else "${state.progress.skipped} skipped (${state.progress.timeouts} timed out) · use PC generation for long phrases"
            } catch (_: CancellationException) {
                "Preparation paused · completed audio is saved"
            } catch (_: Exception) {
                if (activeJob.stopped.get()) "Preparation paused · completed audio is saved"
                else "Preparation could not finish. Check the voice, model and available storage."
            }
            state.progress.takeIf { it.generatedBytes > 0 && Runtime.get(this).makerNeeds() == null }?.let {
                Runtime.get(this).prefs.data.edit()
                    .putFloat("makerMsPerByte", it.generationMs.toFloat() / it.generatedBytes).apply()
            }
            synchronized(lock) {
                val message = if (discarded) "Preparation cancelled · completed audio is saved" else result
                state = state.copy(running = false, message = message)
                job = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(latestStart)
            }
        }, "navigation-packs").start()
        return START_NOT_STICKY
    }

    private fun notification(current: State): Notification {
        val activity = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).putExtra("navigation", true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 3, Intent(this, NavigationPreparationService::class.java).setAction(PAUSE),
            PendingIntent.FLAG_IMMUTABLE)
        val progress = current.progress
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_voice)
            .setContentTitle("AniTTS navigation pack").setContentIntent(activity)
            .setContentText(if (progress.total == 0) current.message else "${progress.checked} of ${progress.total} clips checked")
            .setProgress(progress.total, progress.checked, progress.total == 0)
            .addAction(Notification.Action.Builder(null, "Pause", pause).build())
            .setOnlyAlertOnce(true).setOngoing(true).build()
    }

    override fun onDestroy() {
        val activeJob = synchronized(lock) { ownedJob?.takeIf { it === job } }
        activeJob?.let(Runtime.get(this)::cancel)
        super.onDestroy()
    }
}
