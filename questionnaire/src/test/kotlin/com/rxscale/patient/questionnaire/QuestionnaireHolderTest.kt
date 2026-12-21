package com.rxscale.patient.questionnaire

import android.content.Intent
import android.content.MutableContextWrapper
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The holder keeps the WebView for the next screen, without holding on to an activity. */
@RunWith(RobolectricTestRunner::class)
class QuestionnaireHolderTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun activity(): ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    @Test
    fun theWebViewMovesFromActivityToActivityAndLetsGoOfEachInBetween() {
        val holder = QuestionnaireHolder()
        val first = activity()
        var made = 0
        val webView = holder.webView(first) { context -> WebView(context).also { made += 1 } }!!
        val wrapper = webView.context as MutableContextWrapper
        assertSame(first, wrapper.baseContext)
        val oldParent = FrameLayout(first).apply { addView(webView) }

        holder.detach(app)
        assertSame("no screen shows it: no activity is held", app, wrapper.baseContext)

        val second = activity()
        assertSame(webView, holder.webView(second) { error("the page is kept") })
        assertSame(second, wrapper.baseContext)
        assertNull("taken off the old screen", webView.parent)
        assertEquals(0, oldParent.childCount)
        assertEquals(1, made)
    }

    @Test
    fun releaseDestroysTheWebViewAndStartsANewSession() {
        val holder = QuestionnaireHolder()
        val webView = holder.webView(activity()) { WebView(it) }!!
        val session = holder.session
        holder.release()
        assertTrue(shadowOf(webView).wasDestroyCalled())
        assertNotSame(session, holder.session)
        val next = holder.webView(activity()) { WebView(it) }!!
        assertNotSame(webView, next)
    }

    /** [end] ends the holder's page while a file picker is open; the page gets its answer first. */
    private fun anOpenPickerIsAnsweredBeforeThePageIsDestroyed(holder: QuestionnaireHolder, end: () -> Unit) {
        val webView = holder.webView(activity()) { WebView(it) }!!
        val chooser = holder.session.fileChooser
        chooser.launcher = { true }
        val destroyedWhenAnswered = mutableListOf<Boolean>()
        chooser.open({ destroyedWhenAnswered += shadowOf(webView).wasDestroyCalled() }, Intent())
        end()
        assertEquals("answered once, while the page was alive", listOf(false), destroyedWhenAnswered)
        assertTrue(shadowOf(webView).wasDestroyCalled())
    }

    @Test
    fun releaseAnswersAnOpenPickerBeforeItDestroysThePage() {
        val holder = QuestionnaireHolder()
        anOpenPickerIsAnsweredBeforeThePageIsDestroyed(holder) { holder.release() }
    }

    @Test
    fun theActivitysEndAnswersAnOpenPickerBeforeItDestroysThePage() {
        val store = ViewModelStore()
        val holder = ViewModelProvider(store, ViewModelProvider.NewInstanceFactory())[QuestionnaireHolder::class.java]
        anOpenPickerIsAnsweredBeforeThePageIsDestroyed(holder) { store.clear() }
    }

    @Test
    fun aPageLoadedAnewGetsANewWebView() {
        val holder = QuestionnaireHolder()
        val session = holder.session
        val webView = holder.webView(activity()) { WebView(it) }!!
        session.start { TEST_CONTENT }
        session.rendererGone()
        session.retry()
        val next = holder.webView(activity()) { WebView(it) }!!
        assertNotSame(webView, next)
        assertTrue(shadowOf(webView).wasDestroyCalled())
    }
}
