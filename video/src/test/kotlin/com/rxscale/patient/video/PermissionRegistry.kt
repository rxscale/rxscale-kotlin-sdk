package com.rxscale.patient.video

import android.Manifest
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat

/**
 * Answers the screen's permission requests the way the system dialog would: each request is
 * recorded and answered with [answer]'s choices, at once, or only on [answerPending] while
 * [waitForPatient] is set (the dialog is still open). This is the Activity Result API's own
 * way to test a request without the system dialog.
 */
internal class PermissionRegistry : ActivityResultRegistry() {
    private var answers: Map<String, Boolean> = emptyMap()
    private val pending = mutableListOf<Pair<Int, List<String>>>()
    val requests = mutableListOf<List<String>>()
    var waitForPatient = false

    fun answer(camera: Boolean, microphone: Boolean) {
        answers = mapOf(Manifest.permission.CAMERA to camera, Manifest.permission.RECORD_AUDIO to microphone)
    }

    fun answerPending() {
        val waiting = pending.toList()
        pending.clear()
        for ((requestCode, asked) in waiting) {
            dispatchResult(requestCode, asked.associateWith { answers.getValue(it) })
        }
    }

    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
        val asked = (input as Array<*>).map { it.toString() }
        requests += asked
        pending += requestCode to asked
        if (!waitForPatient) {
            answerPending()
        }
    }
}

@Composable
internal fun WithPermissionRegistry(registry: PermissionRegistry, content: @Composable () -> Unit) {
    val owner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = registry
    }
    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner, content = content)
}
