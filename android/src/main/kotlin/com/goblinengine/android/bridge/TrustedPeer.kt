package com.goblinengine.android.bridge

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.goblinengine.bridge.BookBridge
import java.security.MessageDigest

/** Trust is explicit: the integrating app supplies independently verified certificate pins. */
class TrustedPeer(private val packageName: String, private val certificatePins: Set<String>) {
    init {
        require(certificatePins.isNotEmpty() && certificatePins.all(BookBridge::validFileId))
    }

    @Suppress("DEPRECATION")
    fun isInstalledAndTrusted(context: Context): Boolean = try {
        val pm = context.packageManager
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners.orEmpty()
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures.orEmpty()
        }
        signatures.isNotEmpty() && signatures.all { signature ->
            val hash = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
            hash in certificatePins
        }
    } catch (_: PackageManager.NameNotFoundException) { false }
      catch (_: SecurityException) { false }

    fun openBookIntent(context: Context, fileId: String): Intent? {
        require(BookBridge.validFileId(fileId))
        if (!isInstalledAndTrusted(context)) return null
        return Intent(BookBridge.ACTION_OPEN_BOOK).setPackage(packageName)
            .putExtra(BookBridge.EXTRA_VERSION, BookBridge.VERSION)
            .putExtra(BookBridge.EXTRA_FILE_ID, fileId)
    }
}
