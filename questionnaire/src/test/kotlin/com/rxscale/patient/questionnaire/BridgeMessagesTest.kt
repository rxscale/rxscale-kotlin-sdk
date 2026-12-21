package com.rxscale.patient.questionnaire

import androidx.compose.ui.graphics.Color
import com.rxscale.patient.ui.RxResolvedColors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

internal val TEST_COLORS = RxResolvedColors(
    primary = Color(0xFF0B5FFF),
    onPrimary = Color(0xFFFFFFFF),
    background = Color(0xFFFAFAFA),
    surface = Color(0xFFFFFFFF),
    text = Color(0xFF1B1B1F),
    textSecondary = Color(0xFF45464F),
    border = Color(0x8075777F),
    error = Color(0xFFBA1A1A),
    success = Color(0xFF2E7D32),
)

internal val TEST_MODEL = buildJsonObject {
    put("title", "Example questionnaire")
}

internal val TEST_THEME = buildJsonObject {
    put("themeName", "default")
}

internal val TEST_CONTENT = QuestionnaireContent(
    model = TEST_MODEL,
    theme = TEST_THEME,
    products = listOf(QuestionnaireProduct("product-0001", "Example Product One"), QuestionnaireProduct("product-0002", "Example Product Two")),
)

class BridgeMessagesTest {
    @Test
    fun readsEveryMessageOfThePage() {
        assertEquals(PageMessage.Ready, parsePageMessage("""{"type":"ready"}"""))
        assertEquals(PageMessage.PageChanged(1, 3), parsePageMessage("""{"type":"pageChanged","index":1,"count":3}"""))
        assertEquals(PageMessage.PageChanged(0, 0), parsePageMessage("""{"type":"pageChanged","index":0,"count":0}"""))
        val submit = parsePageMessage("""{"type":"submit","data":{"height_cm":172}}""")
        assertTrue(submit is PageMessage.Submit)
        assertEquals(buildJsonObject { put("height_cm", 172) }, (submit as PageMessage.Submit).data)
        assertEquals(PageMessage.CloseRequested, parsePageMessage("""{"type":"closeRequested"}"""))
        assertEquals(PageMessage.Error("render_failed"), parsePageMessage("""{"type":"error","code":"render_failed"}"""))
    }

    @Test
    fun noMessageCompletesTheQuestionnaire() {
        // The page has no completed message; a forged one, or a native message sent back, is none of the page's.
        for (forged in listOf(
            """{"type":"completed","anamnesis_uid":"anamnesis-9999"}""",
            """{"type":"completed","anamnesisUid":"anamnesis-9999"}""",
            """{"type":"submitResult","ok":true}""",
            """{"type":"init","model":{}}""",
        )) {
            assertNull(forged, parsePageMessage(forged))
        }
    }

    @Test
    fun refusesAnythingThatIsNotAPageMessageWithValidFields() {
        for (invalid in listOf(
            null,
            "",
            "ready",
            "[]",
            "null",
            """"ready"""",
            """{"type":"unknown"}""",
            """{"type":1}""",
            """{"kind":"ready"}""",
            """{"type":"pageChanged","index":-1,"count":3}""",
            """{"type":"pageChanged","index":0,"count":-1}""",
            """{"type":"pageChanged","index":"1","count":3}""",
            """{"type":"pageChanged","index":1.5,"count":3}""",
            """{"type":"pageChanged","count":3}""",
            """{"type":"submit"}""",
            """{"type":"submit","data":[1]}""",
            """{"type":"submit","data":"answers"}""",
            """{"type":"error"}""",
            """{"type":"error","code":7}""",
        )) {
            assertNull(invalid, parsePageMessage(invalid))
        }
    }

    /** A submit whose answers nest [depth] objects (one value at the bottom), so the message nests `depth + 1`. */
    private fun submitNested(depth: Int): String = """{"type":"submit","data":""" + "{\"a\":".repeat(depth) + "1" + "}".repeat(depth) + "}"

    @Test
    fun aMessageNestedDeeperThanTheLimitIsRefusedWithoutBeingParsed() {
        // 20,000 levels, a message of 40 to 120 KB, overflow the parser's stack on the main thread.
        for (deep in listOf(
            submitNested(20_000),
            """{"type":"submit","data":{"a":""" + "[".repeat(20_000) + "1" + "]".repeat(20_000) + "}}",
            "[".repeat(20_000),
            submitNested(MAX_MESSAGE_DEPTH),
        )) {
            assertNull(deep.take(40), parsePageMessage(deep))
        }
    }

    @Test
    fun answersNestedAsDeepAsTheServerTakesAreRead() {
        // The API accepts answers nested at most 100 levels deep; the envelope adds one level.
        assertTrue(parsePageMessage(submitNested(100)) is PageMessage.Submit)
        assertTrue(parsePageMessage(submitNested(MAX_MESSAGE_DEPTH - 1)) is PageMessage.Submit)
    }

    @Test
    fun bracketsInsideAnswersDoNotCountAsNesting() {
        val text = "[".repeat(500) + "\\\" {" + "{".repeat(500)
        val message = buildJsonObject {
            put("type", "submit")
            put("data", buildJsonObject { put("notes", text) })
        }.toString()
        val submit = parsePageMessage(message)
        assertTrue(submit is PageMessage.Submit)
        assertEquals(text, ((submit as PageMessage.Submit).data["notes"] as JsonPrimitive).content)
    }

    @Test
    fun aMessageLongerThanAnySubmitTheServerTakesIsNotParsed() {
        val answers = "a".repeat(MAX_MESSAGE_LENGTH)
        assertEquals(PageMessage.Oversized, parsePageMessage("""{"type":"submit","data":{"file":"$answers"}}"""))
        assertEquals(PageMessage.Oversized, parsePageMessage("[".repeat(MAX_MESSAGE_LENGTH + 1)))
        val longest = """{"type":"submit","data":{"file":""}}"""
        assertTrue(parsePageMessage(longest.replace("\"\"}}", "\"" + "a".repeat(MAX_MESSAGE_LENGTH - longest.length) + "\"}}")) is PageMessage.Submit)
    }

    @Test
    fun printingASubmitLeavesOutTheAnswers() {
        val submit = parsePageMessage("""{"type":"submit","data":{"symptoms":"Persistent example symptom"}}""")
        assertEquals("Submit(data=<redacted>)", submit.toString())
    }

    @Test
    fun initCarriesTheContentTheTokensTheLocaleAndTheProducts() {
        val init = initMessage(TEST_CONTENT, PageSettings(TEST_COLORS, hasAppFont = false, locale = Locale.GERMANY))
        assertEquals(
            Json.parseToJsonElement(
                """
                {
                  "type": "init",
                  "model": {"title": "Example questionnaire"},
                  "theme": {"themeName": "default"},
                  "tokens": {
                    "colors": {
                      "primary": "#0B5FFF",
                      "onPrimary": "#FFFFFF",
                      "background": "#FAFAFA",
                      "surface": "#FFFFFF",
                      "text": "#1B1B1F",
                      "textSecondary": "#45464F",
                      "border": "#75777F80",
                      "error": "#BA1A1A",
                      "success": "#2E7D32"
                    }
                  },
                  "locale": "de-DE",
                  "products": [
                    {"uid": "product-0001", "display_name": "Example Product One"},
                    {"uid": "product-0002", "display_name": "Example Product Two"}
                  ]
                }
                """,
            ),
            Json.parseToJsonElement(init),
        )
    }

    @Test
    fun theAppsFontGoesAsAFamilyNameAndItsUrlsOnThePagesOrigin() {
        val init = Json.parseToJsonElement(initMessage(TEST_CONTENT, PageSettings(TEST_COLORS, hasAppFont = true, locale = Locale.ENGLISH))).jsonObject
        assertEquals(Json.parseToJsonElement("\"RxScaleAppFont\""), init.getValue("tokens").jsonObject["fontFamily"])
        assertEquals(
            Json.parseToJsonElement(
                """
                {
                  "regular": "https://appassets.androidplatform.net/fonts/regular",
                  "medium": "https://appassets.androidplatform.net/fonts/medium",
                  "bold": "https://appassets.androidplatform.net/fonts/bold"
                }
                """,
            ),
            init["fontUrls"],
        )
        assertEquals(Json.parseToJsonElement("\"en\""), init["locale"])
    }

    @Test
    fun aQuestionnaireWithoutThemeSendsNull() {
        val init = Json.parseToJsonElement(
            initMessage(QuestionnaireContent(TEST_MODEL, null, emptyList()), PageSettings(TEST_COLORS, hasAppFont = false, locale = Locale.ENGLISH)),
        ).jsonObject
        assertEquals(Json.parseToJsonElement("null"), init["theme"])
        assertEquals(Json.parseToJsonElement("[]"), init["products"])
        assertFalse("no font without an app font", "fontUrls" in init)
    }

    @Test
    fun submitResultsAreThePagesTwoAnswers() {
        assertEquals("""{"type":"submitResult","ok":true}""", submitResultMessage(null))
        assertEquals(
            Json.parseToJsonElement("""{"type":"submitResult","ok":false,"message":"Try again <b>later</b>."}"""),
            Json.parseToJsonElement(submitResultMessage("Try again <b>later</b>.")),
        )
    }

    @Test
    fun coloursAreHexWithTheAlphaLastOnlyWhenTranslucent() {
        assertEquals("#0B5FFF", Color(0xFF0B5FFF).toHex())
        assertEquals("#00000000", Color(0x00000000).toHex())
        assertEquals("#12345678", Color(0x78123456).toHex())
        assertEquals("#FFFFFF", Color.White.toHex())
    }
}
