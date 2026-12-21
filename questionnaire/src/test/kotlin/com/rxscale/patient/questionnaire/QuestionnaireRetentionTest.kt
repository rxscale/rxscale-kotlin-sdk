package com.rxscale.patient.questionnaire

import android.content.MutableContextWrapper
import android.os.Looper
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.util.Locale

/**
 * The page holds the patient's answers, so a configuration change (a rotation, a dark-mode
 * switch) keeps it: the same WebView, no second load, and a submit under way when the activity
 * is recreated still reaches the new screen, once.
 */
@RunWith(RobolectricTestRunner::class)
class QuestionnaireRetentionTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = RuntimeEnvironment.getApplication()
    private val server = QuestionnaireServer()
    private val channel = RecordingChannel()
    private val webViews = mutableListOf<WebView>()
    private val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom(server.url)))

    @After
    fun stopServer() {
        server.close()
    }

    /** What the app's activity does in `onCreate`: show the questionnaire, reporting to [results]. */
    private fun ComponentActivity.showQuestionnaire(results: MutableList<RxQuestionnaireResult>) {
        val client = rx.questionnaires
        setContent {
            QuestionnaireView(
                rx = rx,
                instance = "id:$QUESTIONNAIRE_ID",
                locale = Locale.ENGLISH,
                onResult = { results += it },
                load = { loadContent(client, QUESTIONNAIRE_ID) },
                submit = { client.submit(QUESTIONNAIRE_ID, it) },
                channel = channel,
                createWebView = { context -> WebView(context).also { webViews += it } },
            )
        }
    }

    private fun until(condition: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun exists(tag: String): Boolean = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun post(message: String) {
        channel.post(message)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aRotationKeepsThePageAndASubmitUnderWayReachesTheNewScreenOnce() {
        val before = mutableListOf<RxQuestionnaireResult>()
        val after = mutableListOf<RxQuestionnaireResult>()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.showQuestionnaire(before) }
            until { channel.listener != null }
            post("""{"type":"ready"}""")
            until { channel.replies.isNotEmpty() }
            post("""{"type":"pageChanged","index":1,"count":2}""")
            until { exists("rx_questionnaire_state_ready") }
            server.holdSubmits()
            post("""{"type":"submit","data":{"height_cm":172}}""")
            until { server.requestsTo(SUBMIT_ROUTE).isNotEmpty() }

            scenario.recreate()
            scenario.onActivity { it.showQuestionnaire(after) }
            until { exists("rx_questionnaire_state_submitting") }
            assertEquals("one WebView for both activities", 1, webViews.size)
            assertFalse(shadowOf(webViews.single()).wasDestroyCalled())
            assertEquals("the page got one init only", listOf("init"), channel.replies.map(::messageType))
            assertEquals("the questionnaire was read once", 1, server.requestsTo(QUESTIONNAIRE_ROUTE).size)
            scenario.onActivity { activity -> assertSame("the WebView now runs on the new activity", activity, (webViews.single().context as MutableContextWrapper).baseContext) }

            server.release()
            until { after.isNotEmpty() }
            assertEquals(listOf(RxQuestionnaireResult.Completed("anamnesis-0001")), after)
            assertEquals("the old screen gets nothing", emptyList<RxQuestionnaireResult>(), before)
            assertEquals(listOf("init", "submitResult"), channel.replies.map(::messageType))
        }
    }

    @Test
    fun aNewActivityThatDoesNotShowThePageHoldsNoActivityAndItsEndDestroysThePage() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.showQuestionnaire(mutableListOf()) }
            until { webViews.isNotEmpty() }
            // The new activity shows something else, as a layout that differs by orientation can.
            scenario.recreate()
            scenario.onActivity { it.setContent {} }
            shadowOf(Looper.getMainLooper()).idle()
            val wrapper = webViews.single().context as MutableContextWrapper
            assertSame("the page holds no activity while no screen shows it", app, wrapper.baseContext)
            assertFalse("the page is kept for a screen that may show it again", shadowOf(webViews.single()).wasDestroyCalled())

            scenario.moveToState(Lifecycle.State.DESTROYED)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("the activity's end destroys the page", shadowOf(webViews.single()).wasDestroyCalled())
        }
    }

    @Test
    fun anActivityThatEndsForGoodDestroysThePage() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.showQuestionnaire(mutableListOf()) }
            until { webViews.isNotEmpty() }
            scenario.moveToState(Lifecycle.State.DESTROYED)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(true, shadowOf(webViews.single()).wasDestroyCalled())
        }
    }
}
