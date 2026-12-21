package com.rxscale.patient.questionnaire

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.view.ViewGroup
import android.webkit.WebView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Keeps one questionnaire screen's session and its WebView, and with it the page and the
 * patient's answers, across configuration changes: a rotation, a dark-mode switch (the page
 * keeps the colours it started with rather than lose the answers to a reload). The WebView
 * runs on a context wrapper whose activity is swapped for the new one, and for the application
 * while no screen shows it. The screen calls [release] when it leaves for good.
 */
internal class QuestionnaireHolder : ViewModel() {
    var session: QuestionnaireSession = newSession()
        private set

    // Kept on purpose, and without leaking an activity: the WebView's context is [context], which
    // holds an activity only while that activity's screen shows the page ([detach] swaps in the
    // application), and [release] or [onCleared] destroys the WebView.
    @SuppressLint("StaticFieldLeak")
    private var webView: WebView? = null

    @SuppressLint("StaticFieldLeak")
    private var context: MutableContextWrapper? = null
    private var generation = -1

    /**
     * The WebView of the session's current page, on [activity]. Made with [create] the first time,
     * and again after the page had to be loaded anew; `null` when [create] cannot make one.
     */
    fun webView(activity: Context, create: (Context) -> WebView?): WebView? {
        val current = webView
        if (current != null && generation == session.pageGeneration) {
            (current.parent as? ViewGroup)?.removeView(current)
            context?.baseContext = activity
            return current
        }
        destroyWebView()
        val wrapper = MutableContextWrapper(activity)
        val created = create(wrapper) ?: return null
        webView = created
        context = wrapper
        generation = session.pageGeneration
        return created
    }

    /** No screen shows the WebView any more: it lets go of the activity. */
    fun detach(application: Context) {
        context?.baseContext = application
    }

    /** The screen left for good: the page, its answers and the session's work end here. */
    fun release() {
        // An open picker is answered while its page is alive.
        session.fileChooser.cancel()
        destroyWebView()
        session.scope.cancel()
        session = newSession()
    }

    override fun onCleared() {
        session.fileChooser.cancel()
        destroyWebView()
    }

    private fun newSession(): QuestionnaireSession =
        QuestionnaireSession(CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job])))

    private fun destroyWebView() {
        val current = webView ?: return
        webView = null
        context = null
        (current.parent as? ViewGroup)?.removeView(current)
        current.stopLoading()
        current.destroy()
    }
}
