package com.goblinengine.security

import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidPeerGuardTest {
    @Suppress("DEPRECATION")
    @Test fun currentSignerAndFrameworkIdentityMustMatch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = context.packageName
        val pm = context.packageManager
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo!!.apkContentsSigners
        } else pm.getPackageInfo(name, PackageManager.GET_SIGNATURES).signatures!!
        val pin = MessageDigest.getInstance("SHA-256").digest(signatures.single().toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertTrue(AndroidPeerGuard.isInstalledPeer(context, name, pin))
        assertFalse(AndroidPeerGuard.isInstalledPeer(context, name, "unconfigured"))
        assertFalse(AndroidPeerGuard.isInstalledPeer(context, "invalid.goblin.missing", pin))
        assertTrue(AndroidPeerGuard.isActivityCaller(context, name, name, pin))
        assertFalse(AndroidPeerGuard.isActivityCaller(context, null, name, pin))
        assertFalse(AndroidPeerGuard.isActivityCaller(context, "wrong.package", name, pin))
        assertFalse(AndroidPeerGuard.isBinderCaller(context, name, -1, name, pin))
        assertFalse(AndroidPeerGuard.isBinderCaller(context, name, context.applicationInfo.uid + 1, name, pin))
        assertFalse(AndroidPeerGuard.isBinderCaller(context, name, context.applicationInfo.uid, name, "0".repeat(64)))
    }
}
