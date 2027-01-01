package com.elymbot.android.session

import android.graphics.Canvas
import android.view.Display
import android.view.View
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 28)
class PlatformWebReadWindowTest {
    @Test
    fun drawsBeyondBufferCapacityAndReleasesViewForLogin() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val frames = CountDownLatch(8)
        lateinit var view: View
        lateinit var target: PlatformWebReadWindow
        var lost = false
        // Keep WebView initialization confined to the real worker processes.
        withContext(Dispatchers.Main) {
            view = object : View(context) {
                override fun onDraw(canvas: Canvas) {
                    canvas.drawColor(android.graphics.Color.BLACK)
                    frames.countDown()
                    if (frames.count > 0) postInvalidateOnAnimation()
                }
            }
            view.layout(0, 0, 360, 640)
            target = PlatformWebReadWindow(context, view)
        }
        try {
            withContext(Dispatchers.Main) { target.show { lost = true } }
            assertTrue("Private read window stopped drawing", frames.await(5, TimeUnit.SECONDS))
            withContext(Dispatchers.Main) {
                assertFalse(lost)
                assertTrue(view.isAttachedToWindow && view.isShown)
                assertEquals(View.VISIBLE, view.windowVisibility)
                assertFalse(view.hasWindowFocus())
                val screen = checkNotNull(view.display)
                assertTrue(screen.displayId != Display.DEFAULT_DISPLAY)
                assertTrue((screen.flags and Display.FLAG_PRIVATE) != 0)
            }
        } finally {
            withContext(Dispatchers.Main) { target.close() }
        }
        withContext(Dispatchers.Main) {
            assertFalse(lost)
            assertFalse(view.isAttachedToWindow)
            assertNull(view.parent)
            val loginParent = FrameLayout(context)
            loginParent.addView(view)
            loginParent.removeView(view)
        }
    }
}
