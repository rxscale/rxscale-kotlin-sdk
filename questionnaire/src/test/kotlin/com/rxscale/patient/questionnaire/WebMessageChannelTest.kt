package com.rxscale.patient.questionnaire

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewOutcomeReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

private class RecordingReplyProxy : JavaScriptReplyProxy() {
    val posted = mutableListOf<String>()

    override fun postMessage(message: String) {
        posted += message
    }

    override fun postMessage(arrayBuffer: ByteArray) = error("the SDK answers with text only")

    override fun executeJavaScript(script: String, callback: WebViewOutcomeReceiver<String, JavaScriptExecutionException>?) =
        error("the SDK never runs script in the page")
}

private class Received(val data: String?, val origin: String, val isMainFrame: Boolean, val reply: (String) -> Unit)

/**
 * The page's messages arrive only through `WebViewCompat.addWebMessageListener`, for the page's
 * own origin; the SDK checks the origin and the frame again on every message.
 */
@RunWith(RobolectricTestRunner::class)
class WebMessageChannelTest {
    private val webView = WebView(RuntimeEnvironment.getApplication())

    @Test
    fun theListenerIsAddedForThePagesOriginOnly() {
        val added = mutableListOf<Triple<WebView, String, Set<String>>>()
        val channel = WebMessageChannel(supported = { true }, addListener = { view, name, rules, _ -> added += Triple(view, name, rules) })
        assertTrue(channel.install(webView) { _, _, _, _ -> })
        assertEquals(1, added.size)
        val (view, name, rules) = added.single()
        assertSame(webView, view)
        assertEquals("rxscaleBridge", name)
        assertEquals(setOf("https://appassets.androidplatform.net"), rules)
    }

    @Test
    fun aWebViewWithoutMessageListenersGetsNone() {
        var added = 0
        val channel = WebMessageChannel(supported = { false }, addListener = { _, _, _, _ -> added += 1 })
        assertFalse(channel.install(webView) { _, _, _, _ -> })
        assertEquals(0, added)
    }

    @Test
    fun theListenerPassesTheOriginTheFrameAndTheText() {
        val received = mutableListOf<Received>()
        val listener: WebViewCompat.WebMessageListener = WebMessageChannel.pageListener { data, origin, main, reply -> received += Received(data, origin, main, reply) }
        val proxy = RecordingReplyProxy()
        listener.onPostMessage(webView, WebMessageCompat("""{"type":"ready"}"""), Uri.parse("https://appassets.androidplatform.net"), true, proxy)
        listener.onPostMessage(webView, WebMessageCompat("""{"type":"ready"}"""), Uri.parse("https://example.com"), false, proxy)
        listener.onPostMessage(webView, WebMessageCompat(byteArrayOf(1, 2, 3)), Uri.parse("https://appassets.androidplatform.net"), true, proxy)

        assertEquals(listOf("""{"type":"ready"}""", """{"type":"ready"}""", null), received.map { it.data })
        assertEquals(listOf("https://appassets.androidplatform.net", "https://example.com", "https://appassets.androidplatform.net"), received.map { it.origin })
        assertEquals(listOf(true, false, true), received.map { it.isMainFrame })
        received.first().reply("""{"type":"init"}""")
        assertEquals(listOf("""{"type":"init"}"""), proxy.posted)
    }

    @Test
    fun theSessionRefusesWhatTheListenerPassesFromAnotherFrameOrOrigin() {
        val session = QuestionnaireSession(kotlinx.coroutines.test.TestScope())
        session.settings = PageSettings(TEST_COLORS, hasAppFont = false, locale = java.util.Locale.ENGLISH)
        session.start { TEST_CONTENT }
        val listener = WebMessageChannel.pageListener(PageMessageListener(session::onPageMessage))
        val proxy = RecordingReplyProxy()
        listener.onPostMessage(webView, WebMessageCompat("""{"type":"ready"}"""), Uri.parse("https://example.com"), true, proxy)
        listener.onPostMessage(webView, WebMessageCompat("""{"type":"ready"}"""), Uri.parse("https://appassets.androidplatform.net"), false, proxy)
        assertEquals(emptyList<String>(), proxy.posted)
    }
}
