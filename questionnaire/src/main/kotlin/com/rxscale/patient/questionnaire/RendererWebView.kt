package com.rxscale.patient.questionnaire

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Message
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** Receives what the page posts: its text, the posting frame's origin and whether it is the main frame. */
internal fun interface PageMessageListener {
    fun onMessage(data: String?, sourceOrigin: String, isMainFrame: Boolean, reply: (String) -> Unit)
}

/** How the page's messages reach the SDK. */
internal fun interface MessageChannel {
    /** Installs [listener] on [webView] before the page loads; `false` when the WebView cannot. */
    fun install(webView: WebView, listener: PageMessageListener): Boolean
}

/**
 * The page's messages through `WebViewCompat.addWebMessageListener`: the WebView injects
 * `window.rxscaleBridge` only into frames of [Renderer.ALLOWED_ORIGIN_RULES] and names the
 * posting frame's origin and whether it is the main frame. No JavaScript interface is ever added
 * to the WebView, so no object of the app is reachable from the page.
 */
internal class WebMessageChannel(
    private val supported: () -> Boolean = { WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) },
    private val addListener: (WebView, String, Set<String>, WebViewCompat.WebMessageListener) -> Unit = WebViewCompat::addWebMessageListener,
) : MessageChannel {
    override fun install(webView: WebView, listener: PageMessageListener): Boolean {
        if (!supported()) {
            return false
        }
        addListener(webView, Renderer.BRIDGE_NAME, Renderer.ALLOWED_ORIGIN_RULES, pageListener(listener))
        return true
    }

    companion object {
        /**
         * [listener] as a WebView listener; a message that is not text arrives as `null`. A reply
         * proxy exists only for a listener [install] added, after checking WEB_MESSAGE_LISTENER.
         */
        @SuppressLint("RequiresFeature")
        fun pageListener(listener: PageMessageListener): WebViewCompat.WebMessageListener =
            WebViewCompat.WebMessageListener { _, message, sourceOrigin, isMainFrame, replyProxy ->
                val text = if (message.type == WebMessageCompat.TYPE_STRING) message.data else null
                listener.onMessage(text, sourceOrigin.toString(), isMainFrame) { replyProxy.postMessage(it) }
            }
    }
}

/**
 * The page's navigation and requests: the page navigates nowhere, and of its requests only its own
 * files, the app's fonts and questionnaire images are answered. When one of the page's own files
 * does not load, [onPageLoadFailed] says so: the page would never start. Images and fonts that do
 * not load are the page's to handle.
 */
internal class RendererClient(
    private val assets: WebViewAssetLoader,
    private val imageOrigin: String,
    private val onRendererGone: () -> Unit,
    private val onPageLoadFailed: () -> Unit,
) : WebViewClient() {
    /** Every navigation the page starts is cancelled: links, redirects, `location` changes. The SDK loads the page itself. */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        intercept(request.url, request.method)

    fun intercept(url: Uri, method: String): WebResourceResponse? = when (requestPolicy(url, method, imageOrigin)) {
        RequestPolicy.LOCAL -> assets.shouldInterceptRequest(url) ?: emptyResponse(404, "Not Found")
        RequestPolicy.NETWORK -> null
        RequestPolicy.BLOCKED -> emptyResponse(403, "Forbidden")
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (isPageFile(request.url)) {
            onPageLoadFailed()
        }
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
        if (isPageFile(request.url)) {
            onPageLoadFailed()
        }
    }

    /** The page's renderer process died; handling it keeps the app alive. */
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onRendererGone()
        return true
    }
}

/**
 * What the page may ask of the device: no camera, no microphone, no location, no new windows,
 * and nothing of its console reaches the device log. File questions get the system's file picker.
 */
internal class RendererChromeClient(private val files: FileChooser) : WebChromeClient() {
    /** A file question's camera (`getUserMedia`) and every other media or device request is refused. */
    override fun onPermissionRequest(request: PermissionRequest) {
        request.deny()
    }

    override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
        callback?.invoke(origin, false, false)
    }

    override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean = false

    /** Console messages can carry what the page knows, answers included; none goes to logcat. */
    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true

    /**
     * A file question: the system's picker for one file or several. Saving a file and picking a
     * folder, which the page never asks for, are answered with no file and open nothing.
     */
    override fun onShowFileChooser(webView: WebView?, filePathCallback: ValueCallback<Array<Uri>>, fileChooserParams: FileChooserParams): Boolean {
        val mode = fileChooserParams.mode
        if (mode != FileChooserParams.MODE_OPEN && mode != FileChooserParams.MODE_OPEN_MULTIPLE) {
            filePathCallback.onReceiveValue(null)
            return true
        }
        val intent = try {
            fileChooserParams.createIntent()
        }
        catch (_: ActivityNotFoundException) {
            null
        }
        if (intent == null) {
            filePathCallback.onReceiveValue(null)
            return true
        }
        return files.open(filePathCallback, intent, multiple = mode == FileChooserParams.MODE_OPEN_MULTIPLE)
    }
}

/**
 * Sets [webView] up for the questionnaire page and loads it from [Renderer.PAGE_URL]. `false`,
 * with nothing loaded, when the WebView cannot receive the page's messages securely.
 */
// The page needs JavaScript; it is the SDK's own bundle, loaded from the app, under a CSP that
// allows its script only.
@SuppressLint("SetJavaScriptEnabled")
internal fun loadRenderer(
    webView: WebView,
    session: QuestionnaireSession,
    channel: MessageChannel,
    assets: WebViewAssetLoader,
    imageOrigin: String,
    background: Int,
): Boolean {
    webView.settings.apply {
        javaScriptEnabled = true
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        allowFileAccess = false
        allowContentAccess = false
        domStorageEnabled = false
        setGeolocationEnabled(false)
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        mediaPlaybackRequiresUserGesture = true
        cacheMode = WebSettings.LOAD_NO_CACHE
    }
    webView.webViewClient = RendererClient(assets, imageOrigin, session::rendererGone, session::pageLoadFailed)
    webView.webChromeClient = RendererChromeClient(session.fileChooser)
    webView.setBackgroundColor(background)
    if (!channel.install(webView, PageMessageListener(session::onPageMessage))) {
        return false
    }
    webView.loadUrl(Renderer.PAGE_URL)
    return true
}
