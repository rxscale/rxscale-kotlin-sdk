package com.rxscale.patient.video.waitingroom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * The waiting-room screen's test tags are a public contract for UI automation: the names below are
 * the ones the README documents, and a rename has to change this list, the screen and the README
 * together.
 */
class WaitingRoomTagsTest {
    private val elements = listOf(
        "rx_waiting_logo",
        "rx_waiting_title",
        "rx_waiting_status",
        "rx_waiting_message",
        "rx_waiting_position",
        "rx_waiting_estimated_wait",
        "rx_waiting_doctors_online",
        "rx_waiting_visit_reason",
        "rx_waiting_keep_open",
        "rx_waiting_leave_warning",
        "rx_waiting_reconnecting",
        "rx_waiting_phone_on_file",
        "rx_waiting_phone_prompt",
        "rx_waiting_phone_input",
        "rx_waiting_phone_save",
        "rx_waiting_phone_error",
        "rx_waiting_leave",
        "rx_waiting_leave_failed",
        "rx_waiting_retry",
        "rx_waiting_rejoin",
    )
    private val states = listOf("checking", "waiting", "connecting", "connect_failed", "timed_out", "cancelled", "left", "unavailable")

    @Test
    fun theScreenHasExactlyTheDocumentedTags() {
        val code = WaitingRoomTags::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
        assertEquals(elements.sorted(), code.sorted())
        assertEquals(
            states.map { "rx_waiting_state_$it" },
            WaitingPhase.entries.filter { it != WaitingPhase.CALL }.map(WaitingRoomTags::state),
        )
    }

    @Test
    fun theReadmeDocumentsEveryTagAndNoOther() {
        // The module's tests run in its folder; the README is the SDK's front page.
        val readme = File("../README.md").readText()
        val paragraph = readme.substringAfter("For UI automation, the waiting-room screen's test tags", missingDelimiterValue = "")
            .substringBefore("\n\n")
        assertTrue("the README has the waiting room's tag paragraph", paragraph.isNotEmpty())
        val documented = Regex("`(rx_waiting_[a-z_]+)`").findAll(paragraph).map { it.groupValues[1] }.toSet()
        assertEquals(elements.toSet(), documented)
        assertTrue(paragraph, "`rx_waiting_state_<state>`" in paragraph)
        states.forEach { assertTrue("state $it", "`$it`" in paragraph) }
    }
}
