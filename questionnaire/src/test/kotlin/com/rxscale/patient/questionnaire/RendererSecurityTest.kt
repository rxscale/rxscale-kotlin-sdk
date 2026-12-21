@file:OptIn(ExperimentalCoroutinesApi::class)

package com.rxscale.patient.questionnaire

import android.content.Intent
import android.net.Uri
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.TestWebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.rxscale.patient.core.RxFont
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream

/** A request of the page, as the WebView hands it to its client. */
internal class PageRequest(private val url: String, private val method: String = "GET", private val mainFrame: Boolean = true) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(url)

    override fun isForMainFrame(): Boolean = mainFrame

    override fun isRedirect(): Boolean = false

    override fun hasGesture(): Boolean = true

    override fun getMethod(): String = method

    override fun getRequestHeaders(): Map<String, String> = emptyMap()
}

/** A channel that records what it was asked to install and can post as the page. */
internal class RecordingChannel(private val supported: Boolean = true) : MessageChannel {
    var listener: PageMessageListener? = null
    var webView: WebView? = null
    var urlAtInstall: String? = "not installed"
    val replies = mutableListOf<String>()

    override fun install(webView: WebView, listener: PageMessageListener): Boolean {
        this.webView = webView
        urlAtInstall = shadowOf(webView).lastLoadedUrl
        if (!supported) {
            return false
        }
        this.listener = listener
        return true
    }

    fun post(message: String, origin: String = Renderer.ORIGIN, isMainFrame: Boolean = true) {
        requireNotNull(listener) { "no listener installed" }.onMessage(message, origin, isMainFrame) { replies += it }
    }
}

private fun WebResourceResponse.bytes(): ByteArray = data.use { it.readBytes() }

/** A crashed renderer process; the platform's own instances come from the WebView, a test subclasses. */
@Suppress("DEPRECATION")
internal fun renderProcessGone(): RenderProcessGoneDetail = object : RenderProcessGoneDetail() {
    override fun didCrash(): Boolean = true

    override fun rendererPriorityAtExit(): Int = 0
}

private const val PRODUCTION_IMAGES = "https://api.rxscale.com"

@RunWith(RobolectricTestRunner::class)
class RendererSecurityTest {
    private val app = RuntimeEnvironment.getApplication()
    private val session = QuestionnaireSession(TestScope(UnconfinedTestDispatcher()))

    private fun loaded(channel: RecordingChannel = RecordingChannel(), font: RxFont? = null, fonts: FontFiles = FontFiles { null }): Pair<WebView, Boolean> {
        val webView = WebView(app)
        val ok = loadRenderer(webView, session, channel, rendererAssets(app, font, PRODUCTION_IMAGES, fonts), PRODUCTION_IMAGES, background = 0xFFFFFFFF.toInt())
        return webView to ok
    }

    private fun client(
        font: RxFont? = null,
        fonts: FontFiles = FontFiles { null },
        imageOrigin: String = PRODUCTION_IMAGES,
        onGone: () -> Unit = {},
        onLoadFailed: () -> Unit = {},
    ) = RendererClient(rendererAssets(app, font, imageOrigin, fonts), imageOrigin, onGone, onLoadFailed)

    private fun servedPage(imageOrigin: String): String =
        requireNotNull(client(imageOrigin = imageOrigin).intercept(Uri.parse(Renderer.PAGE_URL), "GET")).bytes().decodeToString()

    @Test
    fun theImageOriginIsTheEnvironmentsOrigin() {
        for ((baseUrl, origin) in listOf(
            "https://api.rxscale.com" to "https://api.rxscale.com",
            "https://api-dev.example.com/" to "https://api-dev.example.com",
            "HTTPS://API.Example.COM:443/v1" to "https://api.example.com",
            "https://api.example.com:8443" to "https://api.example.com:8443",
            "http://10.0.2.2:5000/base/" to "http://10.0.2.2:5000",
        )) {
            assertEquals(baseUrl, origin, imageOrigin(baseUrl))
        }
    }

    @Test
    fun thePagesPolicyAllowsImagesFromTheEnvironmentAndStillNoConnections() {
        val production = servedPage(PRODUCTION_IMAGES)
        assertTrue(production, "img-src https://api.rxscale.com data:;" in production)

        val dev = servedPage("https://api-dev.example.com")
        assertTrue(dev, "img-src https://api-dev.example.com data:;" in dev)
        assertFalse("production is not allowed on another environment", "api.rxscale.com" in dev)
        assertTrue("connect-src 'none'" in dev)
        assertEquals("only the image source changes", production.replace("https://api.rxscale.com", "https://api-dev.example.com"), dev)
    }

    @Test
    fun imagesLoadFromTheConfiguredEnvironmentOnly() {
        val client = client(imageOrigin = "http://10.0.2.2:5000")
        assertNull(client.intercept(Uri.parse("http://10.0.2.2:5000/v4/anamnesis/questionnaires/q/files/a.png"), "GET"))
        for (url in listOf("https://api.rxscale.com/a.png", "http://10.0.2.2:5001/a.png", "https://10.0.2.2:5000/a.png")) {
            assertEquals(url, 403, requireNotNull(client.intercept(Uri.parse(url), "GET")).statusCode)
        }
    }

    @Test
    fun theWebViewLoadsOnlyTheBundledRendererFromTheAssetOrigin() {
        val channel = RecordingChannel()
        val (webView, ok) = loaded(channel)
        assertTrue(ok)
        assertEquals("https://appassets.androidplatform.net/renderer/renderer.html", shadowOf(webView).lastLoadedUrl)
        assertNull("the message listener is in place before the page loads", channel.urlAtInstall)
        assertTrue(shadowOf(webView).webViewClient is RendererClient)
        assertTrue(shadowOf(webView).webChromeClient is RendererChromeClient)
    }

    @Test
    fun theWebViewGetsNoJavaScriptInterface() {
        val (webView, _) = loaded()
        assertNull(shadowOf(webView).getJavascriptInterface(Renderer.BRIDGE_NAME))
        // The shadow names every interface added; none is.
        for (name in listOf("rxscaleBridge", "rxscaleRenderer", "Android", "bridge")) {
            assertNull(name, shadowOf(webView).getJavascriptInterface(name))
        }
    }

    @Test
    fun withoutAMessageListenerNothingIsLoaded() {
        val (webView, ok) = loaded(RecordingChannel(supported = false))
        assertFalse(ok)
        assertNull(shadowOf(webView).lastLoadedUrl)
    }

    @Test
    fun theSettingsGiveThePageJavaScriptAndNoFileContentStorageWindowsOrLocation() {
        val (webView, _) = loaded()
        val settings = webView.settings
        assertTrue(settings.javaScriptEnabled)
        assertFalse(settings.javaScriptCanOpenWindowsAutomatically)
        assertFalse(settings.supportMultipleWindows())
        assertFalse(settings.allowFileAccess)
        assertFalse(settings.allowContentAccess)
        assertFalse(settings.domStorageEnabled)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, settings.mixedContentMode)
        assertTrue(settings.mediaPlaybackRequiresUserGesture)
        assertEquals(WebSettings.LOAD_NO_CACHE, settings.cacheMode)
    }

    @Test
    fun everyNavigationThePageStartsIsCancelled() {
        val client = client()
        val webView = WebView(app)
        for (url in listOf(
            "https://appassets.androidplatform.net/renderer/renderer.html",
            "https://appassets.androidplatform.net/renderer/other.html",
            "https://api.rxscale.com/v4/anamnesis/questionnaires/questionnaire-0001",
            "https://example.com/?answer=172",
            "http://example.com/",
            "javascript:alert(1)",
            "intent://example.com#Intent;scheme=https;end",
            "file:///android_asset/renderer/renderer.html",
            "content://com.example.provider/file",
            "data:text/html,<p>x</p>",
            "tel:5550100",
            "mailto:jane.doe@example.com",
        )) {
            assertTrue(url, client.shouldOverrideUrlLoading(webView, PageRequest(url)))
            assertTrue("$url in a frame", client.shouldOverrideUrlLoading(webView, PageRequest(url, mainFrame = false)))
        }
    }

    @Test
    fun thePagesFilesAreServedFromTheModulesAssets() {
        val client = client()
        for ((file, type) in mapOf("renderer.html" to "text/html", "renderer.js" to "text/javascript", "renderer.css" to "text/css")) {
            val response = requireNotNull(client.intercept(Uri.parse("https://appassets.androidplatform.net/renderer/$file"), "GET")) { file }
            assertEquals(file, type, response.mimeType)
            // In a folder named after the module: an app's or another library's assets/renderer/ cannot replace it.
            val asset = app.assets.open("com.rxscale.patient.questionnaire/renderer/$file").use { it.readBytes() }
            assertTrue("$file is not empty", asset.isNotEmpty())
            assertArrayEquals(file, asset, response.bytes())
        }
    }

    @Test
    fun nothingElseOnTheAssetOriginIsServed() {
        val client = client()
        for (path in listOf(
            "/renderer/THIRD_PARTY_NOTICES.txt",
            "/renderer/../renderer/renderer.js",
            "/renderer/sub/renderer.js",
            "/renderer/",
            "/renderer.html",
            "/assets/renderer/renderer.html",
            "/com.rxscale.patient.questionnaire/renderer/renderer.html",
            "/fonts/regular",
            "/",
        )) {
            val response = requireNotNull(client.intercept(Uri.parse("https://appassets.androidplatform.net$path"), "GET")) { path }
            assertEquals(path, 404, response.statusCode)
            assertEquals(path, 0, response.bytes().size)
        }
    }

    @Test
    fun questionnaireImagesLoadFromTheImageHostAndEveryOtherRequestIsRefused() {
        val client = client()
        assertNull("an image on the image host goes to the network", client.intercept(Uri.parse("https://api.rxscale.com/v4/anamnesis/questionnaires/q/files/a.png"), "GET"))
        for ((url, method) in listOf(
            "https://api.rxscale.com/v4/anamnesis/questionnaires/q/submissions" to "POST",
            "http://api.rxscale.com/a.png" to "GET",
            "https://api.rxscale.com:8443/a.png" to "GET",
            "https://user@api.rxscale.com/a.png" to "GET",
            "https://api.rxscale.com.example.com/a.png" to "GET",
            "https://example.com/a.png?answer=172" to "GET",
            "http://appassets.androidplatform.net/renderer/renderer.html" to "GET",
            "https://appassets.androidplatform.net.example.com/renderer/renderer.html" to "GET",
            "wss://example.com/socket" to "GET",
        )) {
            val response = requireNotNull(client.intercept(Uri.parse(url), method)) { url }
            assertEquals(url, 403, response.statusCode)
        }
    }

    @Test
    fun theAppsFontsAreServedAndNothingElseUnderFonts() {
        val opened = mutableListOf<Int>()
        val fonts = FontFiles { res ->
            opened += res
            FontFile("font/ttf", ByteArrayInputStream(byteArrayOf(res.toByte())))
        }
        val client = client(RxFont(regular = 11, medium = 12, bold = 13), fonts)
        for ((weight, res) in mapOf("regular" to 11, "medium" to 12, "bold" to 13)) {
            val response = requireNotNull(client.intercept(Uri.parse("https://appassets.androidplatform.net/fonts/$weight"), "GET"))
            assertEquals(weight, "font/ttf", response.mimeType)
            assertArrayEquals(weight, byteArrayOf(res.toByte()), response.bytes())
        }
        for (path in listOf("/fonts/italic", "/fonts/", "/fonts/regular/x", "/fonts/../renderer/renderer.js")) {
            assertEquals(path, 404, client.intercept(Uri.parse("https://appassets.androidplatform.net$path"), "GET")!!.statusCode)
        }
        assertEquals(listOf(11, 12, 13), opened)
    }

    @Test
    fun aResourceThatIsNotAFontFileIsNotServedAsOne() {
        val files = ResourceFontFiles(app)
        assertNull("a drawable", files.open(android.R.drawable.star_big_on))
        assertNull("no resource", files.open(0x7f999999))
        val client = client(RxFont(android.R.drawable.star_big_on, android.R.drawable.star_big_on, android.R.drawable.star_big_on), files)
        assertEquals(404, client.intercept(Uri.parse("https://appassets.androidplatform.net/fonts/regular"), "GET")!!.statusCode)
    }

    @Test
    fun fontTypesFollowTheFileName() {
        assertEquals("font/ttf", fontMimeType("res/font/inter_regular.ttf"))
        assertEquals("font/otf", fontMimeType("res/font/inter.OTF"))
        assertEquals("font/collection", fontMimeType("res/font/family.ttc"))
        assertNull(fontMimeType("res/font/inter.xml"))
        assertNull(fontMimeType("res/drawable/logo.png"))
        assertNull(fontMimeType("res/font/inter"))
        assertNull(fontMimeType(null))
    }

    @Test
    fun aPageFileThatDoesNotLoadTellsTheSessionAndNothingElseDoes() {
        var failures = 0
        val client = client(onLoadFailed = { failures += 1 })
        val webView = WebView(app)
        val notFound = emptyResponse(404, "Not Found")
        for ((request, counts) in listOf(
            PageRequest(Renderer.PAGE_URL) to true,
            PageRequest("https://appassets.androidplatform.net/renderer/renderer.js", mainFrame = false) to true,
            PageRequest("https://appassets.androidplatform.net/renderer/renderer.css", mainFrame = false) to true,
            PageRequest("https://api.rxscale.com/v4/anamnesis/questionnaires/q/files/a.png", mainFrame = false) to false,
            PageRequest("https://appassets.androidplatform.net/fonts/regular", mainFrame = false) to false,
            PageRequest("https://appassets.androidplatform.net/renderer/other.js", mainFrame = false) to false,
            PageRequest("https://example.com/renderer/renderer.js", mainFrame = false) to false,
        )) {
            for (report in listOf<() -> Unit>(
                { client.onReceivedHttpError(webView, request, notFound) },
                { client.onReceivedError(webView, request, TestWebResourceError(WebViewClient.ERROR_FILE_NOT_FOUND, "net::ERR_FILE_NOT_FOUND")) },
            )) {
                val before = failures
                report()
                assertEquals(request.url.toString(), if (counts) before + 1 else before, failures)
            }
        }
    }

    @Test
    fun aDeadRendererKeepsTheAppAliveAndTellsTheSession() {
        var gone = 0
        val client = client(onGone = { gone += 1 })
        assertTrue("handled, so the app is not killed", client.onRenderProcessGone(WebView(app), renderProcessGone()))
        assertEquals(1, gone)
    }

    @Test
    fun thePageGetsNoCameraMicrophoneOrOtherDevice() {
        val chrome = RendererChromeClient(FileChooser())
        var denied = 0
        var granted = 0
        val request = object : PermissionRequest() {
            override fun getOrigin(): Uri = Uri.parse(Renderer.ORIGIN)

            override fun getResources(): Array<String> = arrayOf(
                RESOURCE_VIDEO_CAPTURE,
                RESOURCE_AUDIO_CAPTURE,
                RESOURCE_PROTECTED_MEDIA_ID,
                RESOURCE_MIDI_SYSEX,
            )

            override fun grant(resources: Array<out String>?) {
                granted += 1
            }

            override fun deny() {
                denied += 1
            }
        }
        chrome.onPermissionRequest(request)
        assertEquals(1, denied)
        assertEquals(0, granted)

        var allowed: Boolean? = null
        chrome.onGeolocationPermissionsShowPrompt(Renderer.ORIGIN, GeolocationPermissions.Callback { _, allow, _ -> allowed = allow })
        assertEquals(false, allowed)
    }

    @Test
    fun thePageOpensNoWindowAndLogsNothing() {
        val chrome = RendererChromeClient(FileChooser())
        assertFalse(chrome.onCreateWindow(WebView(app), isDialog = false, isUserGesture = true, resultMsg = null))
        assertTrue("console messages are consumed, not written to the device log", chrome.onConsoleMessage(null))
    }

    @Test
    fun aFileQuestionOpensTheSystemPickerAndGetsWhatThePatientPicked() {
        val files = FileChooser()
        val launched = mutableListOf<Intent>()
        files.launcher = { launched += it; true }
        val chrome = RendererChromeClient(files)
        val picked = mutableListOf<Array<Uri>?>()
        val params = object : WebChromeClient.FileChooserParams() {
            override fun getMode(): Int = MODE_OPEN

            override fun getAcceptTypes(): Array<String> = arrayOf("image/*")

            override fun isCaptureEnabled(): Boolean = true

            override fun getTitle(): CharSequence? = null

            override fun getFilenameHint(): String? = null

            override fun createIntent(): Intent = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        }
        assertTrue(chrome.onShowFileChooser(WebView(app), ValueCallback { picked += it }, params))
        assertEquals(1, launched.size)
        assertEquals(Intent.ACTION_GET_CONTENT, launched.single().action)
        assertEquals("the page waits for the picker", 0, picked.size)
        val photo = Uri.parse("content://com.example.provider/photo.png")
        files.onResult(arrayOf(photo))
        assertEquals(listOf(photo), picked.single()?.toList())
    }
}
