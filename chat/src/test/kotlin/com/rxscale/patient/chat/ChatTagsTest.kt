package com.rxscale.patient.chat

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
 * The chat screen's test tags are a public contract for UI automation: the names below are the ones
 * the README documents, and a rename has to change this list, the screen and the README together.
 */
class ChatTagsTest {
    private val elements = listOf(
        "rx_chat_logo",
        "rx_chat_title",
        "rx_chat_status",
        "rx_chat_status_detail",
        "rx_chat_try_again",
        "rx_chat_messages",
        "rx_chat_empty",
        "rx_chat_day",
        "rx_chat_message",
        "rx_chat_message_text",
        "rx_chat_message_deleted",
        "rx_chat_message_unavailable",
        "rx_chat_message_time",
        "rx_chat_message_sending",
        "rx_chat_message_failed",
        "rx_chat_send_again",
        "rx_chat_reconnecting",
        "rx_chat_typing",
        "rx_chat_input",
        "rx_chat_send",
        "rx_chat_too_long",
        "rx_chat_announcement",
        "rx_chat_message_sender",
    )
    private val states = listOf("loading", "ready", "empty", "offline", "load_failed", "unavailable", "unauthorized")

    @Test
    fun theScreenHasExactlyTheDocumentedTags() {
        val code = ChatTags::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
        assertEquals(elements.sorted(), code.sorted())
        assertEquals(states.map { "rx_chat_state_$it" }, ChatPhase.entries.map(ChatTags::state))
    }

    @Test
    fun theReadmeDocumentsEveryTagAndNoOther() {
        // The module's tests run in its folder; the README is the SDK's front page.
        val readme = File("../README.md").readText()
        val paragraph = readme.substringAfter("For UI automation, the chat screen's test tags", missingDelimiterValue = "")
            .substringBefore("\n\n")
        assertTrue("the README has the chat's tag paragraph", paragraph.isNotEmpty())
        val documented = Regex("`(rx_chat_[a-z_]+)`").findAll(paragraph).map { it.groupValues[1] }.toSet()
        assertEquals(elements.toSet(), documented)
        assertTrue(paragraph, "`rx_chat_state_<state>`" in paragraph)
        states.forEach { assertTrue("state $it", "`$it`" in paragraph) }
    }
}

/** The screen's texts, pinned literally in both languages: the iOS SDK shows the same ones. */
@RunWith(RobolectricTestRunner::class)
class ChatStringsTest {
    private val app = RuntimeEnvironment.getApplication()

    private val ids = listOf(
        R.string.rx_chat_title,
        R.string.rx_chat_loading,
        R.string.rx_chat_empty,
        R.string.rx_chat_offline,
        R.string.rx_chat_offline_message,
        R.string.rx_chat_load_failed,
        R.string.rx_chat_load_failed_message,
        R.string.rx_chat_unavailable,
        R.string.rx_chat_unavailable_message,
        R.string.rx_chat_unauthorized,
        R.string.rx_chat_unauthorized_message,
        R.string.rx_chat_try_again,
        R.string.rx_chat_reconnecting,
        R.string.rx_chat_typing,
        R.string.rx_chat_input_label,
        R.string.rx_chat_send,
        R.string.rx_chat_too_long,
        R.string.rx_chat_sending,
        R.string.rx_chat_not_sent,
        R.string.rx_chat_send_again,
        R.string.rx_chat_deleted,
        R.string.rx_chat_text_unavailable,
        R.string.rx_chat_today,
        R.string.rx_chat_yesterday,
        R.string.rx_chat_sender_patient,
        R.string.rx_chat_sender_doctor,
        R.string.rx_chat_sender_other,
    )

    private fun texts() = ids.map(app::getString) + app.getString(R.string.rx_chat_message_description, "A", "B", "C")

    @Test
    fun english() {
        assertEquals(
            listOf(
                "Messages",
                "Loading the conversation…",
                "No messages yet. Write to your doctor here.",
                "You are offline",
                "Connect to the internet. The conversation loads as soon as you are back online.",
                "The conversation could not be loaded",
                "Try again in a moment.",
                "This chat is not available",
                "Please contact your practice.",
                "Your access to this chat has ended",
                "Try again to open the chat once more.",
                "Try again",
                "Connection problem. Trying again…",
                "Your doctor is typing…",
                "Message",
                "Send",
                "This message is too long to send.",
                "Sending…",
                "Not sent",
                "Send again",
                "This message was deleted.",
                "This message cannot be shown.",
                "Today",
                "Yesterday",
                "You",
                "Your doctor",
                "Message",
                "A, B: C",
            ),
            texts(),
        )
    }

    @Test
    @Config(qualifiers = "de")
    fun german() {
        assertEquals(
            listOf(
                "Nachrichten",
                "Die Unterhaltung wird geladen …",
                "Noch keine Nachrichten. Schreiben Sie hier Ihrer Ärztin oder Ihrem Arzt.",
                "Keine Internetverbindung",
                "Verbinden Sie sich mit dem Internet. Die Unterhaltung wird geladen, sobald Sie wieder online sind.",
                "Die Unterhaltung konnte nicht geladen werden",
                "Versuchen Sie es gleich noch einmal.",
                "Dieser Chat ist nicht verfügbar",
                "Bitte wenden Sie sich an Ihre Praxis.",
                "Ihr Zugang zu diesem Chat ist abgelaufen",
                "Versuchen Sie es erneut, um den Chat noch einmal zu öffnen.",
                "Erneut versuchen",
                "Verbindungsproblem. Neuer Versuch …",
                "Ihre Ärztin oder Ihr Arzt schreibt …",
                "Nachricht",
                "Senden",
                "Diese Nachricht ist zu lang zum Senden.",
                "Wird gesendet …",
                "Nicht gesendet",
                "Erneut senden",
                "Diese Nachricht wurde gelöscht.",
                "Diese Nachricht kann nicht angezeigt werden.",
                "Heute",
                "Gestern",
                "Sie",
                "Ihre Ärztin oder Ihr Arzt",
                "Nachricht",
                "A, B: C",
            ),
            texts(),
        )
    }
}
