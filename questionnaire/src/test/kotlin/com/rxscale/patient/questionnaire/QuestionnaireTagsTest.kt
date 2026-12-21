package com.rxscale.patient.questionnaire

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Modifier

/**
 * The questionnaire screen's test tags are a public contract for UI automation: the names below
 * are the ones the README documents, and a rename has to change this list, the screen and the
 * README together.
 */
class QuestionnaireTagsTest {
    private val elements = listOf(
        "rx_questionnaire_logo",
        "rx_questionnaire_close",
        "rx_questionnaire_progress",
        "rx_questionnaire_page",
        "rx_questionnaire_status",
        "rx_questionnaire_message",
        "rx_questionnaire_retry",
    )
    private val states = listOf("loading", "ready", "submitting", "sent", "load_failed", "unavailable", "closed")

    @Test
    fun theScreenHasExactlyTheDocumentedTags() {
        val code = QuestionnaireTags::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
        assertEquals(elements.sorted(), code.sorted())
        assertEquals(states.map { "rx_questionnaire_state_$it" }, QuestionnairePhase.entries.map(QuestionnaireTags::state))
    }

    @Test
    fun theReadmeDocumentsEveryTagAndNoOther() {
        // The module's tests run in its folder; the README is the SDK's front page.
        val readme = File("../README.md").readText()
        val paragraph = readme.substringAfter("For UI automation, the questionnaire screen's test tags", missingDelimiterValue = "")
            .substringBefore("\n\n")
        assertTrue("the README has the questionnaire's tag paragraph", paragraph.isNotEmpty())
        val documented = Regex("`(rx_questionnaire_[a-z_]+)`").findAll(paragraph).map { it.groupValues[1] }.toSet()
        assertEquals(elements.toSet(), documented)
        assertTrue(paragraph, "`rx_questionnaire_state_<state>`" in paragraph)
        states.forEach { assertTrue("state $it", "`$it`" in paragraph) }
    }
}

/** The texts the page shows after a failed submit, pinned in both languages the SDK ships. */
@RunWith(RobolectricTestRunner::class)
class QuestionnaireStringsTest {
    private val app = RuntimeEnvironment.getApplication()

    private fun texts(): List<String> = listOf(
        R.string.rx_questionnaire_submit_invalid,
        R.string.rx_questionnaire_submit_offline,
        R.string.rx_questionnaire_submit_failed,
        R.string.rx_questionnaire_submit_too_large,
        R.string.rx_questionnaire_load_failed,
        R.string.rx_questionnaire_close,
    ).map(app::getString) + app.getString(R.string.rx_questionnaire_progress, 2, 5)

    @Test
    fun english() {
        assertEquals(
            listOf(
                "Some answers were not accepted. Check your answers and send them again.",
                "Your answers could not be sent. Check your connection and try again.",
                "Your answers could not be sent. Try again in a moment.",
                "The answers are too large to send. Use smaller files and send them again.",
                "The questionnaire could not be loaded",
                "Close",
                "Page 2 of 5",
            ),
            texts(),
        )
    }

    @Test
    @Config(qualifiers = "de")
    fun german() {
        assertEquals(
            listOf(
                "Einige Antworten wurden nicht angenommen. Prüfen Sie Ihre Antworten und senden Sie sie erneut.",
                "Ihre Antworten konnten nicht gesendet werden. Prüfen Sie Ihre Verbindung und versuchen Sie es dann erneut.",
                "Ihre Antworten konnten nicht gesendet werden. Versuchen Sie es gleich noch einmal.",
                "Die Antworten sind zu groß zum Senden. Verwenden Sie kleinere Dateien und senden Sie sie erneut.",
                "Der Fragebogen konnte nicht geladen werden",
                "Schließen",
                "Seite 2 von 5",
            ),
            texts(),
        )
    }
}
