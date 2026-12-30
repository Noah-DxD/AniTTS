package dev.animetts.tts

import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest

/** Only the installed client explicitly approved by the owner can request clips. */
internal object NavigationAccess {
    private const val KEY = "navigationClientSigner"

    @Suppress("DEPRECATION")
    fun signer(context: Context): String? = try {
        val info = context.packageManager.getPackageInfo(
            PredictiveNavigationProvider.MAPS_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES
        )
        info.signingInfo?.apkContentsSigners?.singleOrNull()?.let { certificate ->
            MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun hasGrant(context: Context) = Preferences(context).data.contains(KEY)

    fun allowed(context: Context): Boolean {
        val prefs = Preferences(context)
        val trusted = prefs.data.getString(KEY, null) ?: return false
        return prefs.navigationOnly && signer(context) == trusted
    }

    fun set(context: Context, expected: String?) {
        check(expected == null || signer(context) == expected) { "Maps client changed. Check it again." }
        check(Preferences(context).data.edit().putString(KEY, expected).commit()) { "Could not save access." }
    }
}
