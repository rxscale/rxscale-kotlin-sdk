package com.rxscale.patient.questionnaire

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback

/**
 * The file picker of the page's file questions: one at a time, through the screen's activity.
 * The page gets the files the patient picked, or none when the picker was cancelled or cannot be
 * opened. The picker never gives the page the camera itself; a photo comes through the apps the
 * system offers for the picked file type.
 */
internal class FileChooser {
    private var pending: ValueCallback<Array<Uri>>? = null
    private var multiple = false

    /** Starts [Intent] for a result; `false` when no app can handle it. Set while a screen is shown. */
    var launcher: ((Intent) -> Boolean)? = null

    /**
     * Opens the picker [intent] for [callback], for one file or, when [multiple], several. An
     * earlier picker still open gets no files. Always handled: [callback] gets an answer in every
     * case.
     */
    fun open(callback: ValueCallback<Array<Uri>>, intent: Intent, multiple: Boolean = false): Boolean {
        cancel()
        val launch = launcher
        if (launch == null) {
            callback.onReceiveValue(null)
            return true
        }
        pending = callback
        this.multiple = multiple
        if (!launch(intent) && pending === callback) {
            pending = null
            callback.onReceiveValue(null)
        }
        return true
    }

    /** The picker activity's answer, as the Activity Result API delivers it. */
    fun onActivityResult(resultCode: Int, data: Intent?) {
        onResult(pickedFiles(resultCode, data, multiple))
    }

    /** The picker's answer: the picked files, or `null` when the patient cancelled. */
    fun onResult(files: Array<Uri>?) {
        val callback = pending ?: return
        pending = null
        callback.onReceiveValue(files)
    }

    /** Answers an open picker with no files. */
    fun cancel() {
        onResult(null)
    }
}

/**
 * The files of a picker's answer, in the order the picker gave them, or `null` when it gave none.
 * A picker answers a selection of several files with `ClipData` and no data, one file with its
 * data (and sometimes a one-item `ClipData` as well). Only the first file when not [multiple].
 */
internal fun pickedFiles(resultCode: Int, data: Intent?, multiple: Boolean): Array<Uri>? {
    if (resultCode != Activity.RESULT_OK || data == null) {
        return null
    }
    val clip = data.clipData
    val fromClip = if (clip == null) emptyList() else (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
    val uris = fromClip.ifEmpty { listOfNotNull(data.data) }
    val files = if (multiple) uris else uris.take(1)
    return files.takeIf { it.isNotEmpty() }?.toTypedArray()
}
