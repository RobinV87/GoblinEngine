package com.goblinengine.android

import android.content.Context
import java.io.File

/** Private, per-application engine directories. No storage permissions required. */
class GoblinDirectories(context: Context) {
    private val app = context.applicationContext
    val assets: File get() = directory(app.filesDir, "goblin-assets")
    val staging: File get() = directory(app.cacheDir, "goblin-staging")
    private fun directory(parent: File, name: String): File {
        val target = File(parent, name)
        check(target.canonicalFile == File(parent.canonicalFile, name)) { "Unexpected directory alias" }
        check(target.isDirectory || target.mkdirs() || target.isDirectory) { "Cannot create " + name }
        return target
    }
}
