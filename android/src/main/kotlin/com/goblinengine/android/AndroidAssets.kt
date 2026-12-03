package com.goblinengine.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.goblinengine.AssetStore
import com.goblinengine.AssetMetadata
import com.goblinengine.ArtworkCache
import com.goblinengine.Storage
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.File

class AndroidAssets(context: Context) {
    private val app = context.applicationContext
    val permanent = AssetStore(GoblinDirectories(app).assets.toPath())
    val artwork = ArtworkCache(File(app.cacheDir, "goblin-artwork").apply {
        check(canonicalFile == File(app.cacheDir.canonicalFile, "goblin-artwork"))
        check(isDirectory || mkdirs() || isDirectory)
    })

    /** Optional lossy thumbnail. Never substitutes for an original asset. */
    fun thumbnail(input: InputStream, maxDimension: Int = 1024, quality: Int = 85): AssetMetadata {
        require(maxDimension in 64..2048 && quality in 1..100)
        val bytes = Storage.readBounded(input, 16 * 1024 * 1024)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..32768 && bounds.outHeight in 1..32768) { "Invalid image dimensions" }
        var sample = 1
        // Keep enough decoded pixels for the final resize without upscaling.
        while (maxOf(bounds.outWidth, bounds.outHeight).toLong() >= maxDimension.toLong() * sample * 2) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)) { "Invalid image" }
        try {
            val scale = minOf(1.0, maxDimension.toDouble() / maxOf(bitmap.width, bitmap.height))
            val scaled = if (scale < 1.0) Bitmap.createScaledBitmap(bitmap,
                maxOf(1, (bitmap.width * scale).toInt()), maxOf(1, (bitmap.height * scale).toInt()), true) else bitmap
            try {
                val output = ByteArrayOutputStream()
                check(scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)) { "Image encoding failed" }
                return permanent.put(output.toByteArray().inputStream())
            } finally { if (scaled !== bitmap) scaled.recycle() }
        } finally { bitmap.recycle() }
    }
}
