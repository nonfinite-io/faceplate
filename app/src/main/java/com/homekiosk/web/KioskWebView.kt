package com.homekiosk.web

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import com.homekiosk.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The page couldn't be loaded; the view retries by itself. */
data class LoadError(val url: String, val description: String, val attempt: Int, val retryAtMs: Long)

/**
 * The one web view of the kiosk, set up for a Home Assistant dashboard on the home LAN: JavaScript, local storage
 * (where Home Assistant keeps its login), autoplaying camera streams, no zoom. A failed page load shows an error and
 * retries with a growing delay (5 s to 60 s); a crashed renderer asks the activity to restart.
 */
class KioskWebView(
    activity: Activity,
    private val onPageChanged: (String) -> Unit,
    private val onRendererGone: () -> Unit,
) {
    val view: WebView = WebView(activity)
    private val main = Handler(Looper.getMainLooper())
    private val _error = MutableStateFlow<LoadError?>(null)
    val error: StateFlow<LoadError?> = _error.asStateFlow()
    private var attempt = 0
    private var retry: Runnable? = null
    /** The load in progress hit a main-frame error (the WebView still calls onPageFinished for its error page). */
    private var errorThisLoad = false

    init {
        view.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        view.setBackgroundColor(android.graphics.Color.BLACK)
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        configure(view.settings)
        CookieManager.getInstance().setAcceptCookie(true)
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        view.webViewClient = Client()
        view.webChromeClient = Chrome()
    }

    @SuppressLint("SetJavaScriptEnabled") // the whole point: a Home Assistant dashboard
    private fun configure(s: WebSettings) {
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.loadWithOverviewMode = false
        s.useWideViewPort = true
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.userAgentString = "${s.userAgentString} HomeKiosk/${BuildConfig.VERSION_NAME}"
    }

    fun load(url: String) {
        cancelRetry()
        attempt = 0
        _error.value = null
        view.loadUrl(url)
    }

    fun reload() {
        cancelRetry()
        _error.value = null
        view.reload()
    }

    fun clearCache() = view.clearCache(true)

    fun clearWebStorage() {
        WebStorage.getInstance().deleteAllData()
    }

    fun clearCookies() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }

    fun evaluate(code: String) = view.evaluateJavascript(code, null)

    /** The screen is dark or off: stop the page's timers and video. */
    fun setPaused(paused: Boolean) {
        if (paused) view.onPause() else view.onResume()
    }

    fun destroy() {
        cancelRetry()
        (view.parent as? ViewGroup)?.removeView(view) // WebView.destroy() wants the view out of the hierarchy first
        view.destroy()
    }

    private fun cancelRetry() {
        retry?.let { main.removeCallbacks(it) }
        retry = null
    }

    private fun scheduleRetry(url: String, description: String) {
        attempt++
        val delayMs = retryDelayMs(attempt)
        _error.value = LoadError(url, description, attempt, SystemClock.elapsedRealtime() + delayMs)
        cancelRetry()
        retry = Runnable { view.loadUrl(url) }.also { main.postDelayed(it, delayMs) }
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val scheme = request.url.scheme?.lowercase()
            return scheme != "http" && scheme != "https" // stay in the kiosk; intent:, tel:, mailto: do nothing
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            errorThisLoad = false
            onPageChanged(url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            onPageChanged(url)
            if (!errorThisLoad) {
                cancelRetry()
                attempt = 0
                _error.value = null
            }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            onPageChanged(url) // Home Assistant navigates with pushState; this is where those changes show up
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            errorThisLoad = true
            val description = error.description?.toString().orEmpty().ifBlank { "error ${error.errorCode}" }
            Log.w(TAG, "load failed: ${request.url.host} ($description)")
            scheduleRetry(request.url.toString(), description)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            Log.w(TAG, "renderer gone (crash=${detail.didCrash()})")
            onRendererGone()
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) = request.deny() // the page gets no camera or mic

        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Log.d(TAG, "page: ${message.message()}")
            return true
        }
    }

    companion object {
        private const val TAG = "KioskWebView"

        /** 5 s, 10 s, 20 s, 40 s, then every 60 s. */
        fun retryDelayMs(attempt: Int): Long = (5_000L shl (attempt - 1).coerceIn(0, 3)).coerceAtMost(60_000L).let {
            if (attempt >= 5) 60_000L else it
        }
    }
}
