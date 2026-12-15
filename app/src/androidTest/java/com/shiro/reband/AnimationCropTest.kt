package com.shiro.reband

import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnimationCropTest {
    @Test fun gif() = checkLoop("gif")
    @Test fun webp() = checkLoop("webp")

    @Test fun cropDialogRequiresConfirmationAndUsesChosenRegion() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val clip = MeTileAnimation(listOf(Color.RED, Color.GREEN).map { top ->
            android.graphics.Bitmap.createBitmap(40, 44, android.graphics.Bitmap.Config.ARGB_8888).apply {
                eraseColor(top)
                android.graphics.Canvas(this).drawRect(0f, 22f, 40f, 44f, android.graphics.Paint().apply { color = Color.BLUE })
            }
        }, 6)
        val selected = java.util.concurrent.atomic.AtomicReference<MeTileCrop>()
        fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.text?.toString() == label) return node
            for (i in 0 until node.childCount) find(node.getChild(i), label)?.let { return it }
            return null
        }
        fun tap(label: String) {
            val deadline = SystemClock.elapsedRealtime() + 15000
            while (SystemClock.elapsedRealtime() < deadline) {
                var node = find(automation.rootInActiveWindow, label)
                while (node != null && !node.isClickable) node = node.parent
                if (node != null && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(150)
                    return
                }
                SystemClock.sleep(100)
            }
            fail("Missing button: $label")
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    MeTileCropDialog(clip.frames.first(), onCropApplied = { error("Static handler") },
                        onDismiss = {}, animation = clip,
                        onAnimationApplied = { crop, _ -> selected.set(crop) })
                }
            }
            tap("Bottom")
            assertNull(selected.get())
            tap("Apply to Band")
            val crop = requireNotNull(selected.get())
            for (frame in clip.frames) assertEquals(Color.BLUE, crop.render(frame).getPixel(155, 64))
        }
    }

    // Two frames with red/green top halves and blue/yellow bottom halves.
    private fun checkLoop(ext: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("metile", ".$ext", context.cacheDir)
        try {
            instrumentation.context.assets.open("metile-crop.$ext").use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            val fw = "2.0.5202.16"
            val clip = requireNotNull(MeTileAnimation.load(context, Uri.fromFile(file), fw))
            val top = MeTileCrop(7.75f, 0f, 91f, 310f, 128f)
            val bottom = top.copy(y = -91f)
            val frames = clip.frames.map { top.render(it) }
            assertEquals(Color.RED, frames.first().getPixel(155, 64))
            assertEquals(Color.GREEN, frames.last().getPixel(155, 64))
            assertEquals(Color.BLUE, bottom.render(clip.frames.first()).getPixel(155, 64))
            assertEquals(Color.YELLOW, bottom.render(clip.frames.last()).getPixel(155, 64))
            val codec = BandMeTileAnimCodec
            val data = codec.encodeBitmapsToB2an(frames, clip.ticks, fw)
            val buffer = ShortArray(codec.PIXEL_COUNT)
            for (index in frames.indices) {
                codec.decodeFrameInto(data, index, buffer)
                val expected = BandMeTileCustom.argbToRgb565(frames[index].getPixel(155, 64))
                assertEquals(expected, buffer[64 * 310 + 155].toInt() and 65535)
            }
        } finally {
            file.delete()
        }
    }
}
