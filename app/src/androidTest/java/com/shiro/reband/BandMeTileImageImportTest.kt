package com.shiro.reband

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BandMeTileImageImportTest {
    @Suppress("DEPRECATION")
    @Test
    fun webpImportBoundsTheBitmapAndKeepsItReadableForWallpaperConversion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("wallpaper", ".webp", context.cacheDir)
        val source = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888)
        try {
            source.eraseColor(Color.RED)
            file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.WEBP, 90, it)) }

            val imported = BandMeTile.loadSafeScaledBitmap(context, Uri.fromFile(file), 200)
            try {
                assertEquals(200, imported.width)
                assertEquals(100, imported.height)
                assertEquals(BandMeTile.BAND2_ME_TILE_BYTE_COUNT, BandMeTile.bitmapToBgr565(imported).size)
            } finally {
                imported.recycle()
            }
        } finally {
            source.recycle()
            file.delete()
        }
    }
}
