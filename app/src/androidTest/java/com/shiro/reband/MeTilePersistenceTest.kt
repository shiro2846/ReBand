package com.shiro.reband

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Pass -e cacheStage write and then -e cacheStage read to test across process deaths. */
@RunWith(AndroidJUnit4::class)
class MeTilePersistenceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = object : Application() {
        init { attachBaseContext(instrumentation.targetContext.applicationContext) }
        override fun getNoBackupFilesDir() = File(super.getNoBackupFilesDir(), "test-metile-restart")
    }

    private fun withModel(block: (BandViewModel) -> Unit) {
        val store = ViewModelStore()
        lateinit var model: BandViewModel
        instrumentation.runOnMainSync {
            model = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[BandViewModel::class.java]
        }
        try {
            await { model.meTileReady.value }
            block(model)
        } finally {
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    private fun await(ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10000
        while (!ready() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20)
        assertTrue("Me Tile cache did not settle", ready())
    }

    @Test fun restoresCroppedWallpaperAndUnsentLayout() {
        val config = BandMeTileCustom.MeTileCustomConfig(
            customPos = true, posX = 8, posY = -65, customFont = true, fontSlot = 3,
            customColor = true, clockColorRgb565 = 0x07ff, splitMetric = true, metricX = 225, metricY = -45
        )
        val stage = InstrumentationRegistry.getArguments().getString("cacheStage", "both")
        if (stage != "read") {
            app.noBackupFilesDir.deleteRecursively()
            withModel { model ->
                val bitmap = Bitmap.createBitmap(310, 128, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.CYAN)
                bitmap.setPixel(309, 127, Color.RED)
                instrumentation.runOnMainSync {
                    model.applyCrop(bitmap)
                    model.rememberMeTileDraft(config, model.meTileSyncId.value)
                    model.onDisconnected()
                }
                val cache = MeTileCache(app.noBackupFilesDir, model.currentDeviceAddress.value
                    ?: BandBleService.getPrefs(app).getString(BandBleService.PREF_LAST_CONNECTED_ADDRESS, null))
                await { cache.readLayout() == config && cache.readWallpaper() != null }
                assertEquals(config, model.customMeTileConfig.value)
            }
        }
        if (stage != "write") {
            withModel { model ->
                assertEquals(config, model.customMeTileConfig.value)
                val image = requireNotNull(model.wallpaperBitmap.value)
                assertEquals(Color.CYAN, image.getPixel(0, 0))
                assertEquals(Color.RED, image.getPixel(309, 127))
            }
            app.noBackupFilesDir.deleteRecursively()
        }
    }
}
