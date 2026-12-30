package dev.animetts.voices

import java.io.EOFException
import java.io.IOException
import java.util.concurrent.ExecutionException

/** What a person can do about a failed library operation. Details stay in the cause. */
internal enum class Problem(val text: String) {
    NO_SOURCE("No download source is set up yet. You can add one in Settings under Advanced."),
    OFFLINE("Can’t reach the voice server. Check your connection and try again."),
    SERVER("The voice server isn’t responding correctly. Try again later."),
    GONE("This download is no longer available. Refresh the voice list and try again."),
    INTERRUPTED("The download stopped early. Try again to continue from where it left off."),
    DAMAGED("The download was damaged, so it wasn’t installed. Try again to get a fresh copy."),
    CATALOG("The voice list couldn’t be read. Try again later or check the download source."),
    SPACE("There isn’t enough free space on this phone. Free some space or choose a smaller size."),
    LIMIT("This size is over your voice storage limit. Choose a smaller size or raise the limit in Settings."),
    IN_USE("Installed voices already use more than this. Remove one or make it smaller first."),
    UNSUPPORTED("This voice needs a newer version of this app."),
    INCOMPATIBLE("This file isn’t a navigation voice this app can use."),
    MISSING("The files for this voice are missing. Install it again to repair it."),
    CANCELLED("Cancelled. Anything already downloaded is kept for next time."),
    BUSY("Another voice is being installed. Wait for it to finish."),
    UNKNOWN("Something went wrong. Your installed voices weren’t changed."),
}

internal class VoiceException(val problem: Problem, detail: String? = null, cause: Throwable? = null) :
    IOException(listOfNotNull(problem.text, detail).joinToString(" "), cause)

internal fun problem(problem: Problem, detail: String? = null, cause: Throwable? = null): Nothing =
    throw VoiceException(problem, detail, cause)

/** Never show parser or file system messages to someone installing a voice. */
internal fun describe(error: Throwable): String {
    var cause: Throwable? = error
    while (cause is ExecutionException) cause = cause.cause
    return when (cause) {
        is VoiceException -> requireNotNull(cause.message)
        is EOFException, is IllegalArgumentException, is org.json.JSONException -> Problem.INCOMPATIBLE.text
        else -> Problem.UNKNOWN.text
    }
}
