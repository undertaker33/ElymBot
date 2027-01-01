package com.elymbot.android.session

import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.UUID
import org.json.JSONObject

/** The service and login activity live in the same private process. */
class AuthenticatedPlatformWebService : PlatformWebService(PlatformWebMode.AUTH)
class AnonymousPlatformWebService : PlatformWebService(PlatformWebMode.PUBLIC)

abstract class PlatformWebService internal constructor(private val mode: PlatformWebMode) : Service() {
    private lateinit var worker: PlatformWebWorker
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        worker = PlatformWebWorker(applicationContext, mode)
        PlatformWebWorkerState.worker = worker
        messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
            worker.handle(message)
            true
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onUnbind(intent: Intent?): Boolean {
        worker.shutdown()
        return false
    }
}

internal object PlatformWebWorkerState {
    var worker: PlatformWebWorker? = null
}

internal class PlatformWebWorker(private val context: Context, private val mode: PlatformWebMode) {
    private var session: String? = null
    private var origin: String? = null
    private var scripts = emptyMap<String, String>()
    private var web: WebView? = null
    private var readWindow: PlatformWebReadWindow? = null
    private var webContext: MutableContextWrapper? = null
    private var pendingOpen: Messenger? = null
    private var pendingNavigation: Messenger? = null
    private var pendingLogin: Messenger? = null
    private var loginToken: String? = null
    private var completedLogin: Pair<String, String>? = null
    private var activity: java.lang.ref.WeakReference<PlatformWebLoginActivity>? = null
    private var shuttingDown = false
    private var navigated = false

    fun handle(message: Message) {
        val reply = message.replyTo
        val data = message.data
        when (message.what) {
            PlatformWebProtocol.HELLO -> send(reply, PlatformWebProtocol.READY, Bundle().apply {
                putString(PlatformWebProtocol.PROFILE, PlatformWebProcess.initializedProfile)
            })
            PlatformWebProtocol.SHUTDOWN -> shutdown()
            PlatformWebProtocol.CLEAR -> clear(reply)
            PlatformWebProtocol.OPEN -> open(data, reply)
            else -> {
                if (shuttingDown || session == null || data.getString(PlatformWebProtocol.SESSION) != session) {
                    // Session IDs are installed by the client on each operation.
                    send(reply, PlatformWebProtocol.DENIED)
                    return
                }
                when (message.what) {
                    PlatformWebProtocol.NAVIGATE -> navigate(data.getString(PlatformWebProtocol.URL), reply)
                    PlatformWebProtocol.EVALUATE -> evaluate(data, reply)
                    PlatformWebProtocol.PREPARE_LOGIN -> prepareLogin(data.getString(PlatformWebProtocol.URL), reply)
                    PlatformWebProtocol.LOGIN -> awaitLogin(data.getString(PlatformWebProtocol.TOKEN), reply)
                    else -> send(reply, PlatformWebProtocol.DENIED)
                }
            }
        }
    }

    private fun clear(reply: Messenger?) {
        if (shuttingDown || session != null || PlatformWebProcess.initializedProfile == null) {
            send(reply, PlatformWebProtocol.DENIED)
            return
        }
        val view = createWeb() ?: run { send(reply, PlatformWebProtocol.UNAVAILABLE); return }
        try {
            view.clearCache(true)
            WebStorage.getInstance().deleteAllData()
            WebViewDatabase.getInstance(context).apply {
                clearHttpAuthUsernamePassword()
                @Suppress("DEPRECATION")
                clearUsernamePassword()
                @Suppress("DEPRECATION")
                clearFormData()
            }
            CookieManager.getInstance().removeAllCookies {
                runCatching {
                    CookieManager.getInstance().flush()
                    destroyWeb()
                    send(reply, PlatformWebProtocol.READY)
                }.onFailure {
                    destroyWeb()
                    send(reply, PlatformWebProtocol.FAILED)
                }
            }
        } catch (_: RuntimeException) {
            destroyWeb()
            send(reply, PlatformWebProtocol.FAILED)
        } catch (_: LinkageError) {
            destroyWeb()
            send(reply, PlatformWebProtocol.UNAVAILABLE)
        }
    }

    private fun open(data: Bundle, reply: Messenger?) {
        val target = data.getString(PlatformWebProtocol.ORIGIN)?.let(PlatformWebProtocol::origin)
        val id = data.getString(PlatformWebProtocol.SESSION)?.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
        val names = data.getStringArrayList("names")
        val values = data.getStringArrayList("scripts")
        val indices = data.getIntArray("indices")
        if (shuttingDown || session != null || PlatformWebProcess.initializedProfile == null ||
            target == null || id == null || names == null || values == null || indices == null ||
            names.size != indices.size || names.distinct().size != names.size ||
            indices.any { it !in values.indices }) {
            send(reply, PlatformWebProtocol.UNAVAILABLE)
            return
        }
        val operations = names.indices.associate { names[it] to values[indices[it]] }
        if (!PlatformWebProtocol.validOperations(operations)) {
            send(reply, PlatformWebProtocol.DENIED)
            return
        }
        session = id
        origin = target
        scripts = operations
        pendingOpen = reply
        val view = createWeb() ?: run {
            pendingOpen = null
            send(reply, PlatformWebProtocol.UNAVAILABLE)
            return
        }
        view.loadUrl("about:blank")
    }

    private fun createWeb(): WebView? {
        web?.let { return it }
        return try {
            WebView.setWebContentsDebuggingEnabled(false)
            val wrapper = MutableContextWrapper(context)
            val view = WebView(wrapper)
            web = view
            webContext = wrapper
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setGeolocationEnabled(false)
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                // Match the tested desktop layout while retaining the installed engine version.
                val version = Regex("Chrome/([0-9.]+)").find(userAgentString)?.groupValues?.get(1)
                if (version != null) {
                    userAgentString = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                        "KHTML, like Gecko) Chrome/$version Safari/537.36"
                }
            }
            CookieManager.getInstance().apply {
                setAcceptCookie(mode == PlatformWebMode.AUTH)
                setAcceptThirdPartyCookies(view, false)
            }
            view.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean,
                    resultMsg: android.os.Message): Boolean = false
                override fun onGeolocationPermissionsShowPrompt(origin: String,
                    callback: android.webkit.GeolocationPermissions.Callback) = callback.invoke(origin, false, false)
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    if (request.isForMainFrame) !allowed(request.url.toString()) else request.url.scheme != "https"

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url
                    return if (url.scheme != "https" || request.isForMainFrame && !allowed(url.toString())) {
                        WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(),
                            ByteArrayInputStream(ByteArray(0)))
                    } else null
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    if (web !== view) return
                    navigated = false
                    if (url != "about:blank" && (url == null || !allowed(url))) {
                        view.stopLoading()
                        finishNavigation(PlatformWebProtocol.DENIED)
                    }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (web !== view) return
                    if (pendingOpen != null && url == "about:blank") {
                        val reply = pendingOpen
                        pendingOpen = null
                        send(reply, PlatformWebProtocol.READY)
                        return
                    }
                    if (url != null && allowed(url)) {
                        navigated = true
                        finishNavigation(PlatformWebProtocol.READY)
                        activity?.get()?.updateReady()
                    }
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (web === view && request.isForMainFrame) finishNavigation(PlatformWebProtocol.FAILED)
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (web !== view || !request.isForMainFrame) return
                    when (response.statusCode) {
                        401 -> finishNavigation(PlatformWebProtocol.AUTHENTICATION)
                        403 -> finishNavigation(PlatformWebProtocol.DENIED)
                        429 -> finishNavigation(PlatformWebProtocol.RATE_LIMITED)
                        in 500..599 -> finishNavigation(PlatformWebProtocol.FAILED)
                    }
                }

                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                    handler.cancel()
                    if (web === view) finishNavigation(PlatformWebProtocol.DENIED)
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (web === view) {
                        finishNavigation(PlatformWebProtocol.UNAVAILABLE)
                        val opening = pendingOpen
                        pendingOpen = null
                        send(opening, PlatformWebProtocol.UNAVAILABLE)
                        finishLogin(loginToken, false)
                        destroyWeb()
                    }
                    return true
                }
            }
            // The initial blank page needs no display. Only navigation starts a read window.
            val metrics = context.resources.displayMetrics
            val width = metrics.widthPixels.coerceIn(320, 4096)
            val height = metrics.heightPixels.coerceIn(480, 4096)
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            view
        } catch (_: RuntimeException) {
            destroyWeb()
            null
        } catch (_: LinkageError) {
            destroyWeb()
            null
        }
    }

    private fun allowed(url: String): Boolean = origin?.let { PlatformWebProtocol.permits(it, url) } == true

    private fun navigate(url: String?, reply: Messenger?) {
        if (url == null || !allowed(url) || pendingNavigation != null || loginToken != null) {
            send(reply, PlatformWebProtocol.DENIED)
            return
        }
        val view = createWeb() ?: run { send(reply, PlatformWebProtocol.UNAVAILABLE); return }
        navigated = false
        pendingNavigation = reply
        if (readWindow == null) {
            val target = PlatformWebReadWindow(context, view)
            readWindow = target
            try {
                target.show {
                    if (readWindow === target) {
                        finishNavigation(PlatformWebProtocol.UNAVAILABLE)
                        destroyWeb()
                    }
                }
            } catch (_: RuntimeException) {
                finishNavigation(PlatformWebProtocol.UNAVAILABLE)
                destroyWeb()
                return
            }
        }
        view.loadUrl(url)
    }

    private fun evaluate(data: Bundle, reply: Messenger?) {
        val view = web
        val operation = data.getString(PlatformWebProtocol.OPERATION)
        val arguments = data.getString(PlatformWebProtocol.ARGUMENTS)
        val script = operation?.let(scripts::get)
        if (view == null || !navigated || loginToken != null || view.url?.let(::allowed) != true ||
            script == null || arguments == null || arguments.length > PlatformWebProtocol.MAX_ARGUMENT_CHARS ||
            runCatching { JSONObject(arguments) }.isFailure) {
            send(reply, PlatformWebProtocol.DENIED)
            return
        }
        val expectedOrigin = origin ?: run { send(reply, PlatformWebProtocol.DENIED); return }
        val quotedOrigin = quote(expectedOrigin)
        val quotedArguments = quote(arguments)
        // The only executable text is the fixed script registered when the session opened.
        val source = "(function(){if(location.origin!==$quotedOrigin)return null;" +
            "return ($script)(JSON.parse($quotedArguments));})()"
        view.evaluateJavascript(source) { value ->
            if (web !== view || loginToken != null || view.url?.let(::allowed) != true) {
                send(reply, PlatformWebProtocol.DENIED)
            } else if (value == null || value.length > PlatformWebProtocol.MAX_RESULT_CHARS) {
                send(reply, PlatformWebProtocol.FAILED)
            } else {
                send(reply, PlatformWebProtocol.DATA, Bundle().apply { putString(PlatformWebProtocol.VALUE, value) })
            }
        }
    }

    private fun quote(value: String): String = JSONObject.quote(value)
        .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    private fun prepareLogin(url: String?, reply: Messenger?) {
        if (mode != PlatformWebMode.AUTH || url == null || !allowed(url) || loginToken != null ||
            pendingNavigation != null) {
            send(reply, PlatformWebProtocol.DENIED)
            return
        }
        closeReadWindow()
        val view = createWeb() ?: run { send(reply, PlatformWebProtocol.UNAVAILABLE); return }
        val token = UUID.randomUUID().toString()
        loginToken = token
        completedLogin = null
        navigated = false
        if (view.url != url) view.loadUrl(url)
        send(reply, PlatformWebProtocol.READY, Bundle().apply { putString(PlatformWebProtocol.TOKEN, token) })
    }

    private fun awaitLogin(token: String?, reply: Messenger?) {
        val completed = completedLogin
        when {
            token != null && completed != null && completed.first == token -> send(reply, completed.second)
            token != null && token == loginToken && pendingLogin == null -> pendingLogin = reply
            else -> send(reply, PlatformWebProtocol.DENIED)
        }
    }

    fun attach(activity: PlatformWebLoginActivity, token: String?): WebView? {
        if (token == null || token != loginToken || shuttingDown) return null
        val view = web ?: return null
        this.activity = java.lang.ref.WeakReference(activity)
        webContext?.baseContext = activity
        return view
    }

    fun loginReady(token: String?): Boolean =
        token != null && token == loginToken && web?.progress == 100 && web?.url?.let(::allowed) == true

    fun finishLogin(token: String?, completed: Boolean) {
        if (token == null || token != loginToken) return
        val ready = completed && loginReady(token)
        val reply = pendingLogin
        pendingLogin = null
        loginToken = null
        val result = if (ready) PlatformWebProtocol.READY else PlatformWebProtocol.AUTHENTICATION
        completedLogin = token to result
        val owner = activity?.get()
        activity = null
        owner?.releaseWeb()
        owner?.finish()
        // A login page is never left in a hidden WebView after the user leaves it.
        runCatching { CookieManager.getInstance().flush() }
        destroyWeb()
        navigated = false
        send(reply, result)
    }

    private fun finishNavigation(result: String) {
        val reply = pendingNavigation ?: return
        pendingNavigation = null
        send(reply, result)
    }

    private fun closeReadWindow() {
        val target = readWindow ?: return
        readWindow = null
        target.close()
    }

    private fun destroyWeb() {
        closeReadWindow()
        val view = web ?: return
        web = null
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        runCatching {
            view.stopLoading()
            view.webViewClient = WebViewClient()
            view.webChromeClient = null
            view.destroy()
        }
        webContext?.baseContext = context
        webContext = null
    }

    fun shutdown() {
        if (shuttingDown) return
        shuttingDown = true
        finishLogin(loginToken, false)
        finishNavigation(PlatformWebProtocol.FAILED)
        val opening = pendingOpen
        pendingOpen = null
        send(opening, PlatformWebProtocol.UNAVAILABLE)
        runCatching { if (PlatformWebProcess.initializedProfile != null) CookieManager.getInstance().flush() }
        destroyWeb()
        scripts = emptyMap()
        session = null
        origin = null
        PlatformWebWorkerState.worker = null
        // WebView's data-directory suffix cannot be changed in a running process.
        Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 100)
    }

    private fun send(target: Messenger?, result: String, data: Bundle = Bundle()) {
        if (target == null) return
        data.putString(PlatformWebProtocol.RESULT, result)
        runCatching { target.send(Message.obtain().apply { this.data = data }) }
    }
}
