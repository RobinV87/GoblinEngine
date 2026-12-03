package com.goblinengine.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class AssetRuntimeTest {
    @Test fun thumbnailIsBoundedAndDecodable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val image = Bitmap.createBitmap(640,320,Bitmap.Config.ARGB_8888)
        val output = ByteArrayOutputStream()
        try { assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,output)) } finally { image.recycle() }
        val assets = AndroidAssets(context)
        val asset = assets.thumbnail(output.toByteArray().inputStream(),128)
        assertTrue(assets.permanent.verify(asset.sha256))
        val decoded = requireNotNull(BitmapFactory.decodeFile(assets.permanent.find(asset.sha256)!!.toString()))
        try { assertEquals(128,decoded.width); assertEquals(64,decoded.height) } finally { decoded.recycle() }
    }
}
