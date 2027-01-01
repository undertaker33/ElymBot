package com.elymbot.android.session

import android.app.Presentation
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import kotlin.math.roundToInt

/** One main-thread, non-interactive rendering target per active read session. */
internal class PlatformWebReadWindow(private val context: Context, private val view: View) {
    private var output: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null

    fun show(onLost: () -> Unit) {
        val metrics = context.resources.displayMetrics
        val scale = minOf(1f, 720f / view.width, 1280f / view.height)
        val width = (view.width * scale).roundToInt().coerceAtLeast(1)
        val height = (view.height * scale).roundToInt().coerceAtLeast(1)
        val density = (metrics.densityDpi * scale).roundToInt().coerceAtLeast(1)

        // Drain the compositor queue without accessing pixels or retaining any frame.
        val sink = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        output = sink
        sink.setOnImageAvailableListener({ reader ->
            if (reader === output) {
                try {
                    reader.acquireLatestImage()?.close()
                } catch (_: RuntimeException) {
                    onLost()
                }
            }
        }, null)
        val manager = checkNotNull(context.getSystemService(DisplayManager::class.java))
        val target = checkNotNull(manager.createVirtualDisplay(
            "PlatformWebRead", width, height, density, sink.surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
        ))
        display = target
        val screen = checkNotNull(target.display)
        check(screen.displayId != Display.DEFAULT_DISPLAY && (screen.flags and Display.FLAG_PRIVATE) != 0)
        val dialog = Presentation(context, screen)
        presentation = dialog
        checkNotNull(dialog.window).addFlags(
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        )
        dialog.setOnDismissListener { if (presentation === dialog) onLost() }
        dialog.setContentView(view)
        dialog.show()
        check(dialog.isShowing)
    }

    fun close() {
        val dialog = presentation
        presentation = null
        val sink = output
        output = null
        runCatching { sink?.setOnImageAvailableListener(null, null) }
        runCatching { (view.parent as? ViewGroup)?.removeView(view) }
        runCatching { dialog?.dismiss() }
        runCatching { display?.release() }
        display = null
        runCatching { sink?.close() }
    }
}
