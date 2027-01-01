package com.elymbot.android.session

import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import com.elymbot.android.R

/** Shows only the host-owned official page while the user completes login or verification. */
class PlatformWebLoginActivity : ComponentActivity() {
    private var token: String? = null
    private var web: WebView? = null
    private lateinit var done: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        token = intent.getStringExtra(PlatformWebProtocol.SESSION)
        val view = PlatformWebWorkerState.worker?.attach(this, token) ?: run {
            finish()
            return
        }
        web = view
        onBackPressedDispatcher.addCallback(this) { complete(false) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.setOnApplyWindowInsetsListener { target, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                target.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                target.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cancel = Button(this).apply {
            setText(R.string.platform_web_cancel)
            setOnClickListener { complete(false) }
        }
        done = Button(this).apply {
            setText(R.string.platform_web_done)
            isEnabled = false
            setOnClickListener { complete(true) }
        }
        actions.addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(done, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(actions)
        (view.parent as? ViewGroup)?.removeView(view)
        root.addView(FrameLayout(this).apply {
            addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        updateReady()
    }

    internal fun updateReady() {
        if (::done.isInitialized) done.isEnabled = PlatformWebWorkerState.worker?.loginReady(token) == true
    }

    internal fun releaseWeb() { web = null }

    override fun onResume() {
        super.onResume()
        web?.onResume()
    }

    override fun onStop() {
        web?.onPause()
        super.onStop()
    }

    private fun complete(completed: Boolean) {
        PlatformWebWorkerState.worker?.finishLogin(token, completed)
        finish()
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) PlatformWebWorkerState.worker?.finishLogin(token, false)
        web = null
        super.onDestroy()
    }
}
