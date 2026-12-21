package com.rxscale.patient.questionnaire

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.rxscale.patient.core.RxEnvironment
import com.rxscale.patient.core.RxScale
import com.rxscale.patient.core.RxScaleConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.util.Locale

/** What a file question asks the WebView for: [mode], and the picker intent the WebView would build. */
internal class ChooserParams(private val mode: Int, private val intent: Intent = Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)) :
    WebChromeClient.FileChooserParams() {
    override fun getMode(): Int = mode

    override fun getAcceptTypes(): Array<String> = arrayOf("*/*")

    override fun isCaptureEnabled(): Boolean = false

    override fun getTitle(): CharSequence? = null

    override fun getFilenameHint(): String? = null

    override fun createIntent(): Intent = intent
}

private const val MODE_OPEN_FOLDER = 2 // WebChromeClient.FileChooserParams.MODE_OPEN_FOLDER, hidden in the SDK
private val PHOTO_ONE: Uri = Uri.parse("content://com.example.provider/photo-one.png")
private val PHOTO_TWO: Uri = Uri.parse("content://com.example.provider/photo-two.png")
private val PHOTO_THREE: Uri = Uri.parse("content://com.example.provider/photo-three.png")

/**
 * The file questions' picker through the screen: the picker's answer reaches the page as the
 * files the patient picked, in their order, whether the picker answers with one file or several.
 */
@RunWith(RobolectricTestRunner::class)
class FilePickerScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val webViews = mutableListOf<WebView>()
    private val picked = mutableListOf<List<Uri>?>()

    private fun show() {
        val rx = RxScale(app, RxScaleConfiguration(environment = RxEnvironment.custom("https://example.com")))
        compose.setContent {
            QuestionnaireView(
                rx = rx,
                instance = "id:$QUESTIONNAIRE_ID",
                locale = Locale.ENGLISH,
                onResult = {},
                load = { TEST_CONTENT },
                submit = { "anamnesis-0001" },
                channel = RecordingChannel(),
                createWebView = { context -> WebView(context).also { webViews += it } },
            )
        }
        compose.waitForIdle()
    }

    /** The page's file question opens the picker in [mode]; `true` when the WebView handed it over. */
    private fun openPicker(mode: Int, intent: Intent = ChooserParams(mode).createIntent()): Boolean {
        var handled = false
        compose.runOnUiThread {
            val chrome = shadowOf(webViews.single()).webChromeClient
            handled = chrome.onShowFileChooser(webViews.single(), ValueCallback { picked += it?.toList() }, ChooserParams(mode, intent))
        }
        compose.waitForIdle()
        return handled
    }

    /** The picker activity answers [resultCode] with [data]. */
    private fun answer(resultCode: Int, data: Intent?) {
        compose.runOnUiThread {
            val shadow = shadowOf(compose.activity)
            val started = requireNotNull(shadow.nextStartedActivityForResult) { "no picker was started" }
            shadow.receiveResult(started.intent, resultCode, data)
        }
        compose.waitForIdle()
    }

    private fun clip(vararg uris: Uri): ClipData = ClipData.newRawUri(null, uris.first()).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }

    @Test
    fun oneFileReachesThePage() {
        show()
        assertTrue(openPicker(WebChromeClient.FileChooserParams.MODE_OPEN))
        answer(Activity.RESULT_OK, Intent().setData(PHOTO_ONE))
        assertEquals(listOf(listOf(PHOTO_ONE)), picked)
    }

    @Test
    fun severalFilesReachThePageInThePickersOrder() {
        show()
        assertTrue(openPicker(WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE))
        // The system picker answers a selection of several files with ClipData and no data.
        answer(Activity.RESULT_OK, Intent().apply { clipData = clip(PHOTO_TWO, PHOTO_ONE, PHOTO_THREE) })
        assertEquals(listOf(listOf(PHOTO_TWO, PHOTO_ONE, PHOTO_THREE)), picked)
    }

    @Test
    fun oneFilePickedForAQuestionThatTakesSeveralReachesThePage() {
        show()
        assertTrue(openPicker(WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE))
        answer(Activity.RESULT_OK, Intent().setData(PHOTO_ONE))
        assertEquals(listOf(listOf(PHOTO_ONE)), picked)
    }

    @Test
    fun aQuestionForOneFileGetsOneFileEvenFromAPickerThatGaveSeveral() {
        show()
        assertTrue(openPicker(WebChromeClient.FileChooserParams.MODE_OPEN))
        answer(Activity.RESULT_OK, Intent().apply { clipData = clip(PHOTO_TWO, PHOTO_ONE) })
        assertEquals(listOf(listOf(PHOTO_TWO)), picked)
    }

    @Test
    fun aCancelledPickerGivesThePageNoFile() {
        show()
        assertTrue(openPicker(WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE))
        answer(Activity.RESULT_CANCELED, null)
        assertEquals(listOf<List<Uri>?>(null), picked)
    }

    @Test
    fun aPickerThatAnswersWithoutAFileGivesThePageNoFile() {
        show()
        assertTrue(openPicker(WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE))
        answer(Activity.RESULT_OK, Intent())
        assertEquals(listOf<List<Uri>?>(null), picked)
    }

    @Test
    fun savingAFileOrPickingAFolderIsRefusedWithoutAPicker() {
        show()
        for ((mode, action) in listOf(
            WebChromeClient.FileChooserParams.MODE_SAVE to Intent.ACTION_CREATE_DOCUMENT,
            MODE_OPEN_FOLDER to Intent.ACTION_OPEN_DOCUMENT_TREE,
        )) {
            picked.clear()
            assertTrue("$mode is handled", openPicker(mode, Intent(action)))
            assertEquals("$mode is answered with no file", listOf<List<Uri>?>(null), picked)
            assertNull("$mode starts no picker", shadowOf(compose.activity).nextStartedActivityForResult)
        }
    }
}

/** One file picker at a time, and the page always gets an answer. */
@RunWith(RobolectricTestRunner::class)
class FileChooserTest {
    private val answers = mutableListOf<List<Uri>?>()
    private val callback = ValueCallback<Array<Uri>> { answers += it?.toList() }

    @Test
    fun withoutAScreenThePickerAnswersAtOnceWithNoFiles() {
        assertTrue(FileChooser().open(callback, Intent()))
        assertEquals(listOf<List<Uri>?>(null), answers)
    }

    @Test
    fun aPickerNoAppCanOpenAnswersWithNoFiles() {
        val chooser = FileChooser().apply { launcher = { false } }
        assertTrue(chooser.open(callback, Intent()))
        assertEquals(listOf<List<Uri>?>(null), answers)
    }

    @Test
    fun aSecondPickerAnswersTheFirstWithNoFiles() {
        val chooser = FileChooser().apply { launcher = { true } }
        val second = mutableListOf<List<Uri>?>()
        chooser.open(callback, Intent())
        chooser.open({ second += it?.toList() }, Intent())
        assertEquals(listOf<List<Uri>?>(null), answers)
        chooser.onResult(null)
        assertEquals(listOf<List<Uri>?>(null), second)
        chooser.onResult(null)
        assertEquals("answered once", 1, second.size)
    }

    @Test
    fun cancelAnswersAnOpenPickerWithNoFiles() {
        val chooser = FileChooser().apply { launcher = { true } }
        chooser.open(callback, Intent())
        chooser.cancel()
        chooser.cancel()
        assertEquals(listOf<List<Uri>?>(null), answers)
    }
}
