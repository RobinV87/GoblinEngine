package com.goblinengine.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Authenticate a companion APK using its current signing certificate.
 * Pass only Android framework caller identity, never intent extras or request data.
 * A missing package, missing pin or unsupported signer configuration fails closed.
 */
object AndroidPeerGuard {
    @Suppress("DEPRECATION")
    private fun certificates(pm: PackageManager, packageName: String): List<ByteArray> {
        val info = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners.orEmpty()
        } else info.signatures.orEmpty()
        return signatures.map { it.toByteArray() }
    }

    fun isInstalledPeer(context: Context, expectedPackage: String, expectedSha256: String): Boolean =
        runCatching {
            PeerSignerPolicy.matches(expectedSha256, certificates(context.packageManager, expectedPackage))
        }.getOrDefault(false)

    /** For Activity result requests, pass Activity.callingPackage. Null is rejected. */
    fun isActivityCaller(
        context: Context, frameworkCallingPackage: String?, expectedPackage: String, expectedSha256: String
    ): Boolean = frameworkCallingPackage == expectedPackage &&
        isInstalledPeer(context, expectedPackage, expectedSha256)

    /**
     * For exported ContentProvider/Binder entry points, capture callingPackage and
     * Binder.getCallingUid() synchronously BEFORE clearCallingIdentity or dispatch.
     */
    @Suppress("DEPRECATION")
    fun isBinderCaller(
        context: Context, frameworkCallingPackage: String?, frameworkCallingUid: Int,
        expectedPackage: String, expectedSha256: String
    ): Boolean = runCatching {
        if (frameworkCallingPackage != expectedPackage || frameworkCallingUid < 0) return false
        val pm = context.packageManager
        if (pm.getApplicationInfo(expectedPackage, 0).uid != frameworkCallingUid) return false
        if (pm.getPackagesForUid(frameworkCallingUid)?.toSet() != setOf(expectedPackage)) return false
        isInstalledPeer(context, expectedPackage, expectedSha256)
    }.getOrDefault(false)
}
