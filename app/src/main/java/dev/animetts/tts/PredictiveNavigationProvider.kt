package dev.animetts.tts

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import java.io.FileNotFoundException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal const val KEY_PREDICTIVE_PLAN = "plan"
internal const val KEY_PREDICTIVE_GENERATION = "generation"
internal const val KEY_PREDICTIVE_TEXT = "text"
internal const val KEY_PREDICTIVE_SPEED = "speed"
internal const val KEY_PREDICTIVE_SCOPE = "scope"
internal const val KEY_PREDICTIVE_URI = "uri"
internal const val KEY_PREDICTIVE_RATE = "rate"
internal const val KEY_PREDICTIVE_BYTES = "bytes"
internal const val KEY_PREDICTIVE_READY = "ready"
internal const val KEY_PREDICTIVE_OK = "ok"
internal const val KEY_PREDICTIVE_HIT = "hit"

/**
 * The client owns the route. Submission checks availability only. A miss always
 * leaves playback to the client, even if no compatible library is installed.
 */
class PredictiveNavigationProvider : ContentProvider() {
    companion object {
        private val pipes = ThreadPoolExecutor(1, 2, 20L, TimeUnit.SECONDS, ArrayBlockingQueue(2))
        internal const val MAPS_PACKAGE = "app.morphe.android.apps.maps"
    }

    override fun onCreate(): Boolean = true

    private fun requireCaller() {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return
        val app = context ?: throw SecurityException("Provider unavailable")
        val packages = app.packageManager.getPackagesForUid(uid).orEmpty()
        if (packages.singleOrNull() != MAPS_PACKAGE || !NavigationAccess.allowed(app)) {
            throw SecurityException("Enable access for a trusted client in Navigation mode first")
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        requireCaller()
        val app = context?.applicationContext ?: throw IllegalStateException("Provider context unavailable")
        return when (method) {
            "submit" -> submit(app, extras)
            // No provider-side plan or generation worker to cancel.
            "cancel" -> Bundle().apply { putBoolean(KEY_PREDICTIVE_OK, true) }
            "scope" -> scope(app)
            "lookup" -> lookup(app, extras)
            "played" -> played(app, extras)
            else -> Bundle().apply { putBoolean(KEY_PREDICTIVE_OK, false) }
        }
    }

    private fun submit(app: android.content.Context, extras: Bundle?): Bundle {
        val bundle = Bundle()
        return try {
            val json = extras?.getString(KEY_PREDICTIVE_PLAN) ?: error("Missing predictive plan")
            val submission = PredictivePlanCodec.parse(json)
            val runtime = Runtime.get(app)
            val scopeId = runtime.predictiveScopeId(submission.speed)
            bundle.putBoolean(KEY_PREDICTIVE_OK, true)
            bundle.putString(KEY_PREDICTIVE_SCOPE, scopeId)
            bundle
        } catch (error: Exception) {
            bundle.putBoolean(KEY_PREDICTIVE_OK, false)
            bundle.putString("error", error.javaClass.simpleName)
            bundle
        }
    }

    private fun scope(app: android.content.Context): Bundle {
        val bundle = Bundle()
        val runtime = Runtime.get(app)
        return runCatching {
            val scope = runtime.predictiveScope(100)
            bundle.putBoolean(KEY_PREDICTIVE_OK, true)
            bundle.putBoolean(KEY_PREDICTIVE_READY, true)
            bundle.putBoolean("indexed", runtime.libraryScope(100) != null)
            bundle.putString(KEY_PREDICTIVE_SCOPE, PredictiveClipCodec.scopeId(scope))
            bundle.putString("dialogueProfile", runtime.dialogueProfileName)
            bundle.putString("backend", runtime.backend.name)
            bundle.putInt(KEY_PREDICTIVE_RATE, runtime.backend.sampleRate)
            bundle
        }.getOrElse {
            bundle.putBoolean(KEY_PREDICTIVE_OK, false)
            bundle.putBoolean(KEY_PREDICTIVE_READY, false)
            bundle
        }
    }

    private fun played(app: android.content.Context, extras: Bundle?): Bundle {
        val accepted = runCatching {
            requireNotNull(extras)
            val text = requireNotNull(extras.getString(KEY_PREDICTIVE_TEXT))
            val speed = extras.getInt(KEY_PREDICTIVE_SPEED, -1)
            val token = requireNotNull(extras.getString("token"))
            val scope = requireNotNull(extras.getString(KEY_PREDICTIVE_SCOPE))
            require(text.length in 1..4000 && speed == 100 && token.length == 36)
            val runtime = Runtime.get(app)
            val bank = runtime.libraryScope(speed) ?: return@runCatching false
            scope == runtime.predictiveScopeId(speed) &&
                runtime.confirmLibraryPlayback(text, speed, bank, token)
        }.getOrDefault(false)
        return Bundle().apply { putBoolean(KEY_PREDICTIVE_OK, accepted) }
    }

    private fun lookup(app: android.content.Context, extras: Bundle?): Bundle {
        val bundle = Bundle()
        val text = extras?.getString(KEY_PREDICTIVE_TEXT).orEmpty()
        val speed = extras?.getInt(KEY_PREDICTIVE_SPEED, 100) ?: 100
        val expectedScope = extras?.getString(KEY_PREDICTIVE_SCOPE)
        if (text.isBlank() || text.length > 4000 || speed !in 25..400) return bundle.apply { putBoolean(KEY_PREDICTIVE_HIT, false) }
        val runtime = Runtime.get(app)
        val scopeId = runCatching { runtime.predictiveScopeId(speed) }.getOrNull()
        fun miss() = Bundle().apply { putBoolean(KEY_PREDICTIVE_HIT, false) }
        if (scopeId == null || scopeId != expectedScope) return miss()
        val bank = runtime.libraryScope(speed)
        val offer = bank?.let { runtime.preloadLibrary(text, speed, it) }
        val prepared = if (bank == null) runtime.predictivePrepared(text, speed) else null
        if (prepared == null && offer == null) return miss()
        if (runCatching { runtime.predictiveScopeId(speed) }.getOrNull() != scopeId) return miss()
        val uri = Uri.Builder().scheme("content").authority(PREDICTIVE_AUTHORITY)
            .appendPath(PREDICTIVE_CLIP_PATH)
            .appendPath(PredictiveClipCodec.encodeToken(text))
            .appendQueryParameter("speed", speed.toString())
            .appendQueryParameter("scope", scopeId)
            .apply { offer?.let { appendQueryParameter("token", it.token) } }
            .build().toString()
        bundle.putBoolean(KEY_PREDICTIVE_HIT, true)
        bundle.putString(KEY_PREDICTIVE_URI, uri)
        offer?.let {
            bundle.putString("token", it.token)
            // Both processes use SystemClock.elapsedRealtime on the same device.
            bundle.putLong("expiresAt", it.expiresAtMs)
        }
        bundle.putInt(KEY_PREDICTIVE_RATE, offer?.rate ?: requireNotNull(prepared).sampleRate)
        bundle.putLong(KEY_PREDICTIVE_BYTES, offer?.bytes ?: requireNotNull(prepared).file.length())
        bundle.putString(KEY_PREDICTIVE_SCOPE, scopeId)
        return bundle
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        requireCaller()
        if (mode != "r") throw SecurityException("Predictive audio is read-only")
        if (uri.authority != PREDICTIVE_AUTHORITY) throw FileNotFoundException("Unknown provider")
        val segments = uri.pathSegments
        if (segments.size != 2 || segments[0] != PREDICTIVE_CLIP_PATH) {
            throw FileNotFoundException("Unknown predictive clip")
        }
        val rawText = PredictiveClipCodec.decodeToken(segments[1]) ?: throw FileNotFoundException("Invalid clip")
        val speed = uri.getQueryParameter("speed")?.toIntOrNull() ?: throw FileNotFoundException("Invalid speed")
        if (speed !in 25..400) throw FileNotFoundException("Invalid speed")
        val requestedScope = uri.getQueryParameter("scope").orEmpty()
        val app = context?.applicationContext ?: throw FileNotFoundException("Provider context unavailable")
        val runtime = Runtime.get(app)
        val scopeId = runCatching { runtime.predictiveScopeId(speed) }.getOrNull()
        if (scopeId == null || requestedScope != scopeId) throw FileNotFoundException("Voice scope changed")
        if (rawText.length !in 1..4000) throw FileNotFoundException("Invalid length")
        val bank = runtime.libraryScope(speed)
        val token = uri.getQueryParameter("token")
        if (bank != null) {
            if (token == null || token.length != 36) throw FileNotFoundException("Missing offer")
            val offer = runtime.preloadLibrary(rawText, speed, bank, token)
            if (offer == null || offer.token != token ||
                runCatching { runtime.predictiveScopeId(speed) }.getOrNull() != scopeId)
                throw FileNotFoundException("Offer retired")
            // Stream only the verified PCM slice, never a descriptor for the whole bank.
            val pipe = ParcelFileDescriptor.createReliablePipe()
            try {
                pipes.execute {
                    runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(offer.pcm) } }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                pipe.forEach { it.close() }
                throw FileNotFoundException("Handoff busy")
            }
            return pipe[0]
        }
        if (token != null) throw FileNotFoundException("Bank removed")
        val prepared = runtime.predictivePrepared(rawText, speed) ?: throw FileNotFoundException("Clip unavailable")
        return ParcelFileDescriptor.open(prepared.file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "audio/L16"

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
