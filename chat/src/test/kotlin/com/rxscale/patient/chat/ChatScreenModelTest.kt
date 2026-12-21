package com.rxscale.patient.chat

import com.rxscale.patient.core.RxError
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where the screen's events go while it shows, while it is recreated, and once it left. */
class ChatScreenModelTest {
    private val model = ChatScreenModel()
    private val got = mutableListOf<RxChatEvent>()

    @Test
    fun whileTheScreenShowsAnEventGoesToItAtOnce() {
        model.listen { got += it }
        model.report(RxChatEvent.Opened)
        assertEquals(listOf(RxChatEvent.Opened), got)
    }

    @Test
    fun anEventWhileTheScreenIsRecreatedWaitsForTheRecreatedScreen() {
        model.listen { got += it }
        model.leave(forConfigurationChange = true)
        model.report(RxChatEvent.MessageSent)
        assertEquals(emptyList<RxChatEvent>(), got)
        model.listen { got += it }
        assertEquals(listOf(RxChatEvent.MessageSent), got)
    }

    @Test
    fun aScreenThatLeftKeepsNoMessageTextButRemembersWhatItReported() {
        model.snapshot = ChatSnapshot(messages = listOf(message(1, body = "Good morning.")))
        model.firstShown = setOf("message-0001")
        model.leave(forConfigurationChange = true)
        assertEquals("kept for the recreated screen", 1, model.snapshot?.messages?.size)
        model.leave(forConfigurationChange = false)
        assertEquals("no message text in memory once it left", null, model.snapshot)
        assertEquals("a screen that comes back does not report Opened again", setOf("message-0001"), model.firstShown)
    }

    @Test
    fun anEventAfterTheScreenLeftIsDroppedAlsoWhenItShowsAgain() {
        model.listen { got += it }
        model.leave(forConfigurationChange = true)
        model.report(RxChatEvent.MessageSent)
        // It leaves for good before it comes back: what waited goes too.
        model.leave(forConfigurationChange = false)
        model.report(RxChatEvent.SendFailed(RxError.Server(503)))
        model.listen { got += it }
        assertEquals(emptyList<RxChatEvent>(), got)
        model.report(RxChatEvent.Opened)
        assertEquals("once it shows again, it hears what comes then", listOf(RxChatEvent.Opened), got)
    }
}
