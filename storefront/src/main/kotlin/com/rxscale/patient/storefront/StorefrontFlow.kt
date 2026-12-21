package com.rxscale.patient.storefront

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rxscale.patient.core.ElapsedRealtime
import com.rxscale.patient.core.RxError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import java.net.URI
import java.net.URISyntaxException
import java.time.LocalDate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Where the storefront flow is; [tag] names its state for UI automation. */
internal enum class StorefrontStep(val tag: String) {
    LOADING("loading"),
    LOAD_FAILED("load_failed"),
    UNAVAILABLE("unavailable"),
    REFUSED("refused"),
    EMAIL("email"),
    CODE("code"),
    QUESTIONNAIRE("questionnaire"),
    DETAILS("details"),
    ADDRESS("address"),
    REVIEW("review"),
    PAYMENT("payment"),
    STATUS("status"),
}

/** Why the storefront could not be loaded, for a step that offers to try again. */
internal enum class LoadProblem { OFFLINE, SERVER, CANNOT_PAY }

/** What a step tells the patient besides its fields. */
internal enum class StorefrontNotice {
    OFFLINE,
    SERVER,
    RATE_LIMITED,
    CODE_SENT_AGAIN,
    CONFIRMATION_EXPIRED,
    REQUEST_REFUSED,
    TOO_LARGE,
    CANNOT_PAY,
    PAYMENT_PAGE_FAILED,
}

/** What is wrong with the status shown. */
internal enum class StatusProblem {
    /** The last read failed for a while; the status shown is the one read before. */
    STALE,

    /** The request is unknown: its tracking token expired or was withdrawn. */
    NOT_FOUND,

    /** The status cannot be read; trying again may help. */
    FAILED,
}

/** The field keys of the flow besides the address fields: profile fields are `profile:<key>`, texts `text:<uid>`. */
internal const val EMAIL_FIELD: String = "email"
internal const val CODE_FIELD: String = "code"
internal const val PHARMACY_EMAIL_FIELD: String = "pharmacy_email"

internal fun profileFieldKey(key: String): String = "profile:$key"

internal fun acknowledgmentKey(textUid: String): String = "text:$textUid"

/** What the flow shows. Its text form leaves out what the patient entered. */
internal data class StorefrontState(
    val step: StorefrontStep = StorefrontStep.LOADING,
    val configurator: StorefrontConfigurator? = null,
    val email: String = "",
    val code: String = "",
    /** The address the patient confirmed, once confirmed. */
    val verifiedEmail: String? = null,
    val profile: Map<String, String> = emptyMap(),
    val address: AddressDraft = AddressDraft(),
    val pharmacyEmail: String = "",
    val accepted: Set<String> = emptySet(),
    val problems: Map<String, FieldProblem> = emptyMap(),
    val notice: StorefrontNotice? = null,
    val loadProblem: LoadProblem? = null,
    val busy: Boolean = false,
    val status: StorefrontRequestStatus? = null,
    val statusProblem: StatusProblem? = null,
    /** Whether the flow holds the request's payment page, so that the patient can open it again. */
    val paymentPageKept: Boolean = false,
    /** The seconds until a new code can be sent to [resendWaitFor]; 0 when it can. */
    val resendWaitSeconds: Int = 0,
    /** The address the resend wait holds for; `null` for every address, after the API limited the rate. */
    val resendWaitFor: String? = null,
) {
    /** The seconds until a code can be sent to [email]: the resend wait, if it holds for that address. */
    fun sendWaitSeconds(email: String): Int =
        if (resendWaitFor == null || resendWaitFor == email.trim()) resendWaitSeconds else 0

    /** Whether the status step offers the payment page again: the request awaits payment, and its page is kept. */
    val canPayAgain: Boolean
        get() = step == StorefrontStep.STATUS && paymentPageKept && status?.status == StorefrontStatus.AWAITING_PAYMENT &&
            (statusProblem == null || statusProblem == StatusProblem.STALE)

    /** Whether the status step offers a new request: nothing more happens to this one, or it is unknown. */
    val canStartNewRequest: Boolean
        get() = step == StorefrontStep.STATUS &&
            (statusProblem == StatusProblem.NOT_FOUND || statusProblem != StatusProblem.FAILED && status?.status in FINISHED_STATUSES)

    override fun toString(): String = "StorefrontState(step=$step, busy=$busy, notice=$notice, problems=${problems.values})"
}

/** The statuses after which nothing more happens to a request. */
internal val FINISHED_STATUSES: Set<StorefrontStatus> =
    setOf(StorefrontStatus.PAYMENT_FAILED, StorefrontStatus.SIGNED, StorefrontStatus.DECLINED, StorefrontStatus.REFUNDED)

/**
 * What the flow keeps when Android ends the app's process, most often while the patient reads the
 * code in their mail app: the step, the address and when the code was asked for, on the device's
 * time since boot ([codeRequestedAt]). Answers, details and the address stay in memory only.
 */
internal data class SavedProgress(
    /** [StorefrontStep.CODE], or [StorefrontStep.EMAIL] for any other step the patient was filling in. */
    val step: StorefrontStep,
    val email: String,
    val codeRequestedAt: Duration?,
)

/** The calls the flow makes; [StorefrontClient]'s in the app. */
internal class StorefrontCalls(
    val configurator: suspend () -> StorefrontConfigurator,
    val requestCode: suspend (email: String) -> Unit,
    val confirm: suspend (email: String, code: String) -> String,
    val submit: suspend (StorefrontRequest) -> SubmittedRequest,
    val status: suspend (trackingToken: String) -> StorefrontRequestStatus,
    val keptRequest: suspend () -> KeptRequest?,
    val dropCheckout: suspend () -> Unit,
)

internal fun StorefrontClient.calls(): StorefrontCalls = StorefrontCalls(
    configurator = ::configurator,
    requestCode = ::requestCode,
    confirm = ::confirm,
    submit = ::submitRequest,
    status = ::status,
    keptRequest = ::keptRequest,
    dropCheckout = ::dropCheckoutUrl,
)

/**
 * The storefront flow: its state, the patient's entries in memory, and the calls behind each step.
 * It runs on the main thread, in [scope], which outlives the screen across configuration changes.
 *
 * One call at a time: while one runs ([StorefrontState.busy]) the steps' actions do nothing, and
 * the busy flag is set before the call starts, so a call that ends at once still clears it.
 *
 * Back goes one step back and keeps what the patient entered, the confirmation too while it lasts;
 * only leaving the screen ([release]) drops it. A confirmation lasts an hour from the code request
 * it came from, on [time]; once the API says it is no longer usable, the patient confirms the
 * address again and comes back to the review.
 */
internal class StorefrontFlow(
    private val calls: StorefrontCalls,
    private val scope: CoroutineScope,
    private val foreground: Flow<Boolean>,
    private val timings: StatusTimings = StatusTimings(),
    private val today: () -> LocalDate = LocalDate::now,
    /** The API's base URL, whose own origin may serve a test payment page. */
    private val apiBaseUrl: String = "https://api.rxscale.com",
    /** The clock of the confirmation's hour: it goes on while the device sleeps. */
    private val time: TimeSource = ElapsedRealtime,
    /** The device's time since boot, which also goes on across the death of the app's process. */
    private val sinceBoot: () -> Duration = { SystemClock.elapsedRealtimeNanos().nanoseconds },
    /** What the flow saved before the app's process ended ([savedProgress]). */
    restored: SavedProgress? = null,
) {
    var state: StorefrontState by mutableStateOf(StorefrontState())
        private set

    /** The payment page to open; the screen opens it and calls [paymentOpened]. */
    var paymentPage: String? by mutableStateOf(null)
        private set

    /** What the confirmed code proves; it goes with the request and nowhere else. */
    private var verificationToken: String? = null

    /** When the newest code was asked for, and so when the confirmation it gives ends. */
    private var codeRequestedAt: TimeMark? = null

    /** The same moment on [sinceBoot], for [savedProgress]. */
    private var codeRequestedSinceBoot: Duration? = null

    /** The step [start] goes to once the storefront is loaded, and the resend wait left from before. */
    private var firstStep = StorefrontStep.EMAIL

    /** What was restored, saved again as it is until the storefront has loaded: it may fail to, and the process die again. */
    private var restoredProgress: SavedProgress? = null
    private var verifiedUntil: TimeMark? = null

    /** The API refused the confirmation at the payment: once confirmed again, the review follows. */
    private var confirmingAgain = false

    /** On the email step, ends the confirmation when its hour is over, so that "Continue" goes. */
    private var confirmationWatch: Job? = null

    /** Counts [StorefrontState.resendWaitSeconds] down. */
    private var resendWait: Job? = null

    /** When the resend wait ends, on the flow's clock; the countdown in the state follows it. */
    private var resendAllowedAt: TimeMark? = null
    private var answers: JsonObject? = null
    private var trackingToken: String? = null
    private var checkoutUrl: String? = null

    private var started = false
    private var polling: Job? = null
    private var reportedStatus: StorefrontStatus? = null

    private var listener: ((RxStorefrontEvent) -> Unit)? = null
    private val waiting = ArrayList<RxStorefrontEvent>()
    private var shown = false

    init {
        if (restored != null) {
            restore(restored)
        }
    }

    /** Whether system back goes back one step inside the flow (or waits for a call), rather than leaving it. */
    val canGoBack: Boolean get() = state.step in STEPS_WITH_BACK

    fun start() {
        if (started) {
            return
        }
        started = true
        run {
            val kept = try {
                calls.keptRequest()
            }
            catch (error: RxError) {
                cannotStart(StorefrontStep.UNAVAILABLE, error)
                return@run
            }
            if (kept != null) {
                checkoutUrl = kept.checkoutUrl
                state = state.copy(paymentPageKept = kept.checkoutUrl != null)
                showStatus(kept.trackingToken)
            }
            else {
                loadEntry()
            }
        }
    }

    /**
     * What to save for the case that Android ends the app's process; `null` when nothing is: before
     * the storefront is loaded, and once the request is submitted.
     */
    fun savedProgress(): SavedProgress? {
        val step = state.step
        if (state.configurator == null) {
            return restoredProgress
        }
        if (step !in ENTRY_STEPS) {
            return null
        }
        val onCode = step == StorefrontStep.CODE
        return SavedProgress(
            step = if (onCode) StorefrontStep.CODE else StorefrontStep.EMAIL,
            email = state.verifiedEmail ?: state.email,
            codeRequestedAt = if (onCode) codeRequestedSinceBoot else null,
        )
    }

    /**
     * Starts where [saved] left: the code step while its code may still be confirmed (within the
     * confirmation's hour, and not across a reboot, which restarts the time since boot), otherwise
     * the email step with the address filled in.
     */
    private fun restore(saved: SavedProgress) {
        restoredProgress = saved
        state = state.copy(email = saved.email)
        val askedAt = saved.codeRequestedAt
        if (saved.step != StorefrontStep.CODE || askedAt == null) {
            return
        }
        val age = sinceBoot() - askedAt
        if (age.isNegative() || age >= VERIFICATION_LIFETIME) {
            return
        }
        codeRequestedAt = time.markNow() - age
        codeRequestedSinceBoot = askedAt
        firstStep = StorefrontStep.CODE
    }

    /**
     * Loads the storefront onto the first step: the email step, or the restored code step while
     * its code may still be confirmed, with what is left of its resend wait.
     */
    private suspend fun loadEntry() {
        val asked = codeRequestedAt
        val onCode = firstStep == StorefrontStep.CODE && asked != null && asked.elapsedNow() < VERIFICATION_LIFETIME
        loadStorefront(then = if (onCode) StorefrontStep.CODE else StorefrontStep.EMAIL)
        if (state.configurator == null) {
            return
        }
        if (onCode) {
            waitBeforeResend(RESEND_WAIT - asked.elapsedNow(), forEmail = state.email.trim())
        }
        firstStep = StorefrontStep.EMAIL
        restoredProgress = null
    }

    fun tryAgain() {
        if (state.busy) {
            return
        }
        when {
            state.step == StorefrontStep.LOAD_FAILED -> run { loadEntry() }
            state.step == StorefrontStep.STATUS && state.statusProblem == StatusProblem.FAILED -> trackingToken?.let(::showStatus)
        }
    }

    fun setEmail(value: String) {
        state = state.copy(email = value, problems = state.problems - EMAIL_FIELD, notice = null)
    }

    /** Sends a code to the address, or goes on if it is confirmed already; no code while [StorefrontState.resendWaitSeconds] counts down. */
    fun sendCode() {
        if (state.step != StorefrontStep.EMAIL || state.busy) {
            return
        }
        emailProblem(state.email)?.let { problem ->
            state = state.copy(problems = mapOf(EMAIL_FIELD to problem))
            return
        }
        val email = state.email.trim()
        if (email == state.verifiedEmail && isVerified()) {
            // The patient came back to this step: the address is confirmed already.
            state = state.copy(step = StorefrontStep.QUESTIONNAIRE, problems = emptyMap(), notice = null)
            return
        }
        if (waitsBeforeSending(email)) {
            return
        }
        val asked = time.markNow()
        val askedSinceBoot = sinceBoot()
        run {
            try {
                calls.requestCode(email)
            }
            catch (error: RxError) {
                codeRequestFailed(error, field = EMAIL_FIELD)
                return@run
            }
            codeRequestedAt = asked
            codeRequestedSinceBoot = askedSinceBoot
            state = state.copy(step = StorefrontStep.CODE, code = "", problems = emptyMap(), notice = null)
            waitBeforeResend(RESEND_WAIT, forEmail = email)
        }
    }

    fun setCode(value: String) {
        state = state.copy(code = value, problems = state.problems - CODE_FIELD, notice = null)
    }

    fun confirmCode() {
        if (state.step != StorefrontStep.CODE || state.busy) {
            return
        }
        codeProblem(state.code)?.let { problem ->
            state = state.copy(problems = mapOf(CODE_FIELD to problem))
            return
        }
        val email = state.email.trim()
        run {
            val token = try {
                calls.confirm(email, state.code.trim())
            }
            catch (error: RxError) {
                when (error) {
                    is RxError.Validation -> state = state.copy(problems = mapOf(CODE_FIELD to FieldProblem.CODE_REFUSED))
                    is RxError.NotFound -> cannotStart(StorefrontStep.UNAVAILABLE, error)
                    else -> state = state.copy(notice = noticeFor(error))
                }
                return@run
            }
            verificationToken = token
            verifiedUntil = (codeRequestedAt ?: time.markNow()) + VERIFICATION_LIFETIME
            state = state.copy(verifiedEmail = email, code = "", problems = emptyMap(), notice = null)
            state = if (confirmingAgain) {
                confirmingAgain = false
                reviewAgain()
            }
            else {
                state.copy(step = StorefrontStep.QUESTIONNAIRE)
            }
            report(RxStorefrontEvent.Verified)
        }
    }

    /** Sends a new code; not while [StorefrontState.resendWaitSeconds] counts down, so that the mailbox is not flooded. */
    fun resendCode() {
        if (state.step != StorefrontStep.CODE || state.busy || waitsBeforeSending(state.email.trim())) {
            return
        }
        val asked = time.markNow()
        val askedSinceBoot = sinceBoot()
        run {
            try {
                calls.requestCode(state.email.trim())
            }
            catch (error: RxError) {
                codeRequestFailed(error, field = null)
                return@run
            }
            codeRequestedAt = asked
            codeRequestedSinceBoot = askedSinceBoot
            state = state.copy(code = "", problems = emptyMap(), notice = StorefrontNotice.CODE_SENT_AGAIN)
            waitBeforeResend(RESEND_WAIT, forEmail = state.email.trim())
        }
    }

    /** The questionnaire's answers, from its submit. */
    fun collectAnswers(answers: JsonObject) {
        if (state.step == StorefrontStep.QUESTIONNAIRE) {
            this.answers = answers
        }
    }

    /** The questionnaire was filled in: its answers were collected. */
    fun questionnaireCompleted() {
        if (state.step != StorefrontStep.QUESTIONNAIRE || answers == null) {
            return
        }
        val next = if (state.configurator?.profileFields.isNullOrEmpty()) StorefrontStep.ADDRESS else StorefrontStep.DETAILS
        state = state.copy(step = next, problems = emptyMap(), notice = null)
    }

    /** The patient closed the questionnaire: like system back. */
    fun questionnaireClosed() {
        if (state.step == StorefrontStep.QUESTIONNAIRE) {
            back()
        }
    }

    /** The questionnaire cannot be filled in. */
    fun questionnaireFailed(error: RxError) {
        if (state.step == StorefrontStep.QUESTIONNAIRE) {
            dropEntries()
            cannotStart(StorefrontStep.UNAVAILABLE, error)
        }
    }

    fun setProfile(key: String, value: String) {
        state = state.copy(profile = state.profile + (key to value), problems = state.problems - profileFieldKey(key), notice = null)
    }

    fun continueDetails() {
        if (state.step != StorefrontStep.DETAILS) {
            return
        }
        val problems = buildMap {
            for (field in state.configurator?.profileFields.orEmpty()) {
                profileProblem(field, state.profile[field.key].orEmpty(), today())?.let { put(profileFieldKey(field.key), it) }
            }
        }
        state = if (problems.isEmpty()) state.copy(step = StorefrontStep.ADDRESS, problems = emptyMap(), notice = null) else state.copy(problems = problems)
    }

    fun setAddress(field: String, value: String) {
        state = state.copy(address = state.address.with(field, value), problems = state.problems - field, notice = null)
    }

    fun setPharmacyEmail(value: String) {
        state = state.copy(pharmacyEmail = value, problems = state.problems - PHARMACY_EMAIL_FIELD, notice = null)
    }

    fun continueAddress() {
        if (state.step != StorefrontStep.ADDRESS) {
            return
        }
        val problems = addressProblems(state.address) +
            listOfNotNull(pharmacyEmailProblem(state.pharmacyEmail, state.verifiedEmail.orEmpty())?.let { PHARMACY_EMAIL_FIELD to it })
        state = if (problems.isEmpty()) state.copy(step = StorefrontStep.REVIEW, problems = emptyMap(), notice = null) else state.copy(problems = problems)
    }

    fun toggleAcknowledgment(textUid: String) {
        if (state.busy) {
            return
        }
        val accepted = if (textUid in state.accepted) state.accepted - textUid else state.accepted + textUid
        state = state.copy(accepted = accepted, problems = state.problems - acknowledgmentKey(textUid), notice = null)
    }

    fun pay() {
        if (state.step != StorefrontStep.REVIEW || state.busy) {
            return
        }
        val configurator = state.configurator ?: return
        val unconfirmed = configurator.acknowledgments.filter { it.isRequired && it.textUid !in state.accepted }
        if (unconfirmed.isNotEmpty()) {
            state = state.copy(problems = unconfirmed.associate { acknowledgmentKey(it.textUid) to FieldProblem.NOT_CONFIRMED })
            return
        }
        val request = StorefrontRequest(
            verificationToken = verificationToken ?: return,
            questionnaireAnswers = answers ?: return,
            pharmacyEmail = state.pharmacyEmail.trim(),
            deliveryAddress = state.address.toAddress(),
            lines = emptyList(),
            acceptedTextUids = configurator.acknowledgments.map { it.textUid }.filter { it in state.accepted },
            profileFields = configurator.profileFields.associate { it.key to profileValue(it, state.profile[it.key].orEmpty()) },
        )
        run {
            val submitted = try {
                calls.submit(request)
            }
            catch (error: RxError) {
                requestRefused(error)
                return@run
            }
            submittedRequest(submitted)
        }
    }

    fun openPaymentAgain() {
        if (state.step == StorefrontStep.PAYMENT || state.canPayAgain) {
            openPaymentPage()
        }
    }

    fun paymentOpened() {
        paymentPage = null
    }

    fun paymentPageFailed() {
        paymentPage = null
        state = state.copy(notice = StorefrontNotice.PAYMENT_PAGE_FAILED)
    }

    /** Starts over with an empty form; only once nothing more happens to the request shown, so that it is never paid twice. */
    fun newRequest() {
        if (!state.canStartNewRequest || state.busy) {
            return
        }
        stopStatus()
        val configurator = state.configurator
        // The resend wait goes on: it is about the codes sent, not about the form.
        state = StorefrontState(configurator = configurator, resendWaitSeconds = state.resendWaitSeconds, resendWaitFor = state.resendWaitFor)
        if (configurator == null) {
            run { loadStorefront(then = StorefrontStep.EMAIL) }
        }
        else {
            state = state.copy(step = StorefrontStep.EMAIL)
        }
    }

    /** Goes back one step; `false` when the flow has none to go back to, so system back is the app's. */
    fun back(): Boolean {
        if (!canGoBack) {
            return false
        }
        if (state.busy) {
            // The call's answer decides where the flow goes; leaving now would lose it.
            return true
        }
        // Everything the patient entered stays; the questionnaire alone starts over when it shows again.
        val step = when (state.step) {
            StorefrontStep.CODE, StorefrontStep.QUESTIONNAIRE -> {
                if (!isVerified()) {
                    dropVerification()
                }
                StorefrontStep.EMAIL
            }
            StorefrontStep.DETAILS -> StorefrontStep.QUESTIONNAIRE
            StorefrontStep.ADDRESS -> if (state.configurator?.profileFields.isNullOrEmpty()) StorefrontStep.QUESTIONNAIRE else StorefrontStep.DETAILS
            StorefrontStep.REVIEW -> StorefrontStep.ADDRESS
            else -> return false
        }
        state = state.copy(step = step, code = "", problems = emptyMap(), notice = null)
        if (step == StorefrontStep.EMAIL) {
            watchConfirmation()
        }
        return true
    }

    /** Passes [event] to the app; while the screen is recreated, when it is back. */
    private fun report(event: RxStorefrontEvent) {
        val to = listener
        if (to != null) {
            to(event)
        }
        else if (shown) {
            waiting += event
        }
    }

    fun listen(onEvent: (RxStorefrontEvent) -> Unit) {
        listener = onEvent
        shown = true
        val queued = waiting.toList()
        waiting.clear()
        queued.forEach(onEvent)
    }

    /** The screen goes: for a configuration change it comes back, so events wait; otherwise they are dropped. */
    fun leave(forConfigurationChange: Boolean) {
        listener = null
        if (!forConfigurationChange) {
            shown = false
            waiting.clear()
        }
    }

    /** Ends the flow: its calls stop and the patient's entries are dropped. */
    fun release() {
        leave(forConfigurationChange = false)
        scope.cancel()
        polling = null
        dropEntries()
        trackingToken = null
        checkoutUrl = null
        paymentPage = null
        state = state.copy(busy = false, loadProblem = null, status = null, statusProblem = null, paymentPageKept = false)
    }

    /** Runs [call] as the flow's one call: busy until it ends. */
    private fun run(call: suspend () -> Unit) {
        state = state.copy(busy = true, notice = null)
        scope.launch {
            try {
                call()
            }
            finally {
                state = state.copy(busy = false)
            }
        }
    }

    private suspend fun loadStorefront(then: StorefrontStep) {
        state = state.copy(step = StorefrontStep.LOADING, loadProblem = null)
        val configurator = try {
            calls.configurator()
        }
        catch (error: RxError) {
            when {
                error is RxError.NotFound || error is RxError.FeatureUnavailable || error is RxError.Server && error.status in 200..299 ->
                    cannotStart(StorefrontStep.UNAVAILABLE, error)
                else -> cannotStart(StorefrontStep.LOAD_FAILED, error, loadProblemFor(error))
            }
            return
        }
        if (asksForFiles(configurator.questionnaire.model)) {
            state = state.copy(configurator = null)
            cannotStart(StorefrontStep.REFUSED, RxError.FeatureUnavailable(FILE_QUESTIONS))
            return
        }
        state = state.copy(step = then, configurator = configurator)
    }

    private fun cannotStart(step: StorefrontStep, error: RxError, problem: LoadProblem? = null) {
        state = state.copy(step = step, loadProblem = problem, problems = emptyMap(), notice = null)
        report(RxStorefrontEvent.Failed(error))
    }

    private fun codeRequestFailed(error: RxError, field: String?) {
        if (error is RxError.RateLimited) {
            waitBeforeResend(error.retryAfter ?: RESEND_WAIT, forEmail = null)
        }
        state = when {
            error is RxError.Validation && field != null -> state.copy(problems = mapOf(field to FieldProblem.EMAIL))
            error is RxError.NotFound -> {
                cannotStart(StorefrontStep.UNAVAILABLE, error)
                state
            }
            else -> state.copy(notice = noticeFor(error))
        }
    }

    private suspend fun requestRefused(error: RxError) {
        when (error) {
            is RxError.NotFound -> {
                // The confirmation expired, was used, or the storefront changed: confirm again, and
                // come back to the review with everything else kept.
                dropVerification()
                confirmingAgain = true
                // The API ended the confirmation: a new code is needed now, whatever the last one's wait.
                endResendWait()
                state = state.copy(step = StorefrontStep.EMAIL, notice = StorefrontNotice.CONFIRMATION_EXPIRED)
            }
            is RxError.Validation -> validationRefused(error)
            else -> state = state.copy(notice = noticeFor(error))
        }
    }

    private suspend fun validationRefused(error: RxError.Validation) {
        val address = error.fields.keys.mapNotNull { ADDRESS_FIELDS[it] }
        val profile = error.fields.keys.mapNotNull { key -> key.removePrefix("$PROFILE_FIELDS.").takeIf { key.startsWith("$PROFILE_FIELDS.") }?.substringBefore('.') }
        when {
            address.isNotEmpty() -> state = state.copy(step = StorefrontStep.ADDRESS, problems = address.associateWith { FieldProblem.NOT_ACCEPTED })
            profile.isNotEmpty() -> state = state.copy(step = StorefrontStep.DETAILS, problems = profile.associate { profileFieldKey(it) to FieldProblem.NOT_ACCEPTED })
            PROFILE_FIELDS in error.fields -> state = state.copy(step = StorefrontStep.DETAILS, notice = StorefrontNotice.REQUEST_REFUSED)
            error.fields.isEmpty() && error.messages == listOf(TOO_LARGE) -> state = state.copy(notice = StorefrontNotice.TOO_LARGE)
            error.fields.isEmpty() && error.messages == listOf(CANNOT_PAY) -> state = state.copy(notice = StorefrontNotice.CANNOT_PAY)
            else -> {
                // A refusal without a field (a text replaced while the patient filled in the form,
                // say): read the storefront again, so its current texts show.
                state = state.copy(notice = StorefrontNotice.REQUEST_REFUSED)
                val configurator = try {
                    calls.configurator()
                }
                catch (_: RxError) {
                    return
                }
                val current = configurator.acknowledgments.map { it.textUid }.toSet()
                state = state.copy(configurator = configurator, accepted = state.accepted intersect current)
            }
        }
    }

    /** The review after a new confirmation, or the address when the new address is the pharmacy's. */
    private fun reviewAgain(): StorefrontState {
        val problem = pharmacyEmailProblem(state.pharmacyEmail, state.verifiedEmail.orEmpty())
        return if (problem == null) state.copy(step = StorefrontStep.REVIEW) else state.copy(step = StorefrontStep.ADDRESS, problems = mapOf(PHARMACY_EMAIL_FIELD to problem))
    }

    private fun isVerified(): Boolean = verificationToken != null && verifiedUntil?.hasPassedNow() == false

    /**
     * While the email step shows a confirmed address, drops the confirmation once its hour is over:
     * the step's button then asks for a new code. It looks at the confirmation's own clock at least
     * once a minute, because a wait does not count the time the device sleeps.
     */
    private fun watchConfirmation() {
        confirmationWatch?.cancel()
        val until = verifiedUntil ?: return
        confirmationWatch = scope.launch {
            while (state.step == StorefrontStep.EMAIL && verifiedUntil === until) {
                val left = -until.elapsedNow()
                if (!left.isPositive()) {
                    dropVerification()
                    return@launch
                }
                delay(minOf(left, CONFIRMATION_CHECK))
            }
        }
    }

    /** Whether no code may be sent to [email] yet: the resend wait holds for it and is not over. */
    private fun waitsBeforeSending(email: String): Boolean {
        val until = resendAllowedAt ?: return false
        return !until.hasPassedNow() && (state.resendWaitFor == null || state.resendWaitFor == email)
    }

    private fun endResendWait() {
        resendWait?.cancel()
        resendAllowedAt = null
        state = state.copy(resendWaitSeconds = 0, resendWaitFor = null)
    }

    /**
     * Counts [StorefrontState.resendWaitSeconds] down from [wait], on the clock that goes on while
     * the device sleeps: for [forEmail], the address the last code went to, or for every address
     * (`null`) after the API limited the rate.
     */
    private fun waitBeforeResend(wait: Duration, forEmail: String?) {
        resendWait?.cancel()
        val until = time.markNow() + wait
        resendAllowedAt = until
        state = state.copy(resendWaitFor = forEmail)
        resendWait = scope.launch {
            while (true) {
                val left = -until.elapsedNow()
                if (!left.isPositive()) {
                    state = state.copy(resendWaitSeconds = 0)
                    return@launch
                }
                state = state.copy(resendWaitSeconds = ((left.inWholeMilliseconds + 999) / 1000).toInt())
                delay(minOf(left, 1.seconds))
            }
        }
    }

    private fun dropVerification() {
        verificationToken = null
        verifiedUntil = null
        state = state.copy(verifiedEmail = null)
    }

    private fun submittedRequest(submitted: SubmittedRequest) {
        trackingToken = submitted.trackingToken
        checkoutUrl = submitted.checkoutUrl
        dropEntries()
        state = state.copy(step = StorefrontStep.PAYMENT, status = null, statusProblem = null, paymentPageKept = true)
        report(RxStorefrontEvent.Submitted)
        openPaymentPage()
        startPolling(submitted.trackingToken)
    }

    private fun openPaymentPage() {
        val url = checkoutUrl
        if (url != null && isPaymentPage(url, apiBaseUrl)) {
            paymentPage = url
        }
        else {
            state = state.copy(notice = StorefrontNotice.PAYMENT_PAGE_FAILED)
        }
    }

    private fun showStatus(token: String) {
        trackingToken = token
        state = state.copy(step = StorefrontStep.STATUS, statusProblem = null)
        startPolling(token)
    }

    private fun startPolling(token: String) {
        polling?.cancel()
        polling = scope.launch {
            pollStatus({ calls.status(token) }, foreground, timings).collect { outcome ->
                when (outcome) {
                    is StatusPoll.Read -> statusRead(outcome.status)
                    is StatusPoll.Failed -> if (state.status != null) state = state.copy(statusProblem = StatusProblem.STALE)
                    is StatusPoll.Ended -> {
                        val notFound = outcome.error is RxError.NotFound
                        state = state.copy(step = StorefrontStep.STATUS, statusProblem = if (notFound) StatusProblem.NOT_FOUND else StatusProblem.FAILED)
                        if (notFound) {
                            dropCheckout()
                        }
                    }
                }
            }
        }
    }

    private fun statusRead(status: StorefrontRequestStatus) {
        val step = if (state.step == StorefrontStep.PAYMENT && status.status == StorefrontStatus.AWAITING_PAYMENT) StorefrontStep.PAYMENT else StorefrontStep.STATUS
        state = state.copy(step = step, status = status, statusProblem = null, notice = if (step == StorefrontStep.PAYMENT) state.notice else null)
        if (status.status != StorefrontStatus.AWAITING_PAYMENT) {
            dropCheckout()
        }
        if (reportedStatus != status.status) {
            reportedStatus = status.status
            report(RxStorefrontEvent.StatusChanged(status.status))
        }
    }

    /** The request no longer awaits payment: its page is not offered again, here or after a restart. */
    private fun dropCheckout() {
        if (checkoutUrl == null) {
            return
        }
        checkoutUrl = null
        paymentPage = null
        state = state.copy(paymentPageKept = false)
        scope.launch {
            try {
                calls.dropCheckout()
            }
            catch (_: RxError) {
                // The kept page goes with the next read that finds the request paid.
            }
        }
    }

    private fun stopStatus() {
        polling?.cancel()
        polling = null
        trackingToken = null
        checkoutUrl = null
        paymentPage = null
        reportedStatus = null
        state = state.copy(paymentPageKept = false)
    }

    /** Drops everything the patient entered, the confirmation and the answers included. */
    private fun dropEntries() {
        verificationToken = null
        codeRequestedAt = null
        codeRequestedSinceBoot = null
        verifiedUntil = null
        confirmingAgain = false
        answers = null
        state = state.copy(
            email = "",
            code = "",
            verifiedEmail = null,
            profile = emptyMap(),
            address = AddressDraft(),
            pharmacyEmail = "",
            accepted = emptySet(),
            problems = emptyMap(),
            notice = null,
        )
    }

    private companion object {
        /** The steps in which the patient fills in the request, before it is sent. */
        val ENTRY_STEPS = setOf(
            StorefrontStep.EMAIL,
            StorefrontStep.CODE,
            StorefrontStep.QUESTIONNAIRE,
            StorefrontStep.DETAILS,
            StorefrontStep.ADDRESS,
            StorefrontStep.REVIEW,
        )

        val STEPS_WITH_BACK = setOf(StorefrontStep.CODE, StorefrontStep.QUESTIONNAIRE, StorefrontStep.DETAILS, StorefrontStep.ADDRESS, StorefrontStep.REVIEW)

        /** The API's fields of the address and the pharmacy, and the flow's keys for them. */
        val ADDRESS_FIELDS: Map<String, String> = AddressDraft.FIELDS.associateBy { "delivery_address.$it" } + ("pharmacy_email" to PHARMACY_EMAIL_FIELD)

        /** How long a confirmation is usable, from the code request it came from. */
        val VERIFICATION_LIFETIME = 60.minutes

        /** How often the email step looks whether the confirmation's hour is over. */
        val CONFIRMATION_CHECK = 1.minutes

        /** How long after a code the patient can ask for a new one, unless the API says how long. */
        val RESEND_WAIT = 60.seconds

        const val PROFILE_FIELDS = "profile_fields"
        const val TOO_LARGE = "Request body too large"
        const val CANNOT_PAY = "This storefront cannot take payments right now"
    }
}

/** The feature [RxError.FeatureUnavailable] names for a questionnaire with file or signature questions. */
internal const val FILE_QUESTIONS: String = "file_questions"

/** Why the storefront could not be loaded, as the patient is told. */
private fun loadProblemFor(error: RxError): LoadProblem = when {
    error is RxError.Network || error is RxError.Timeout -> LoadProblem.OFFLINE
    error is RxError.Validation && error.fields.isEmpty() && error.messages == listOf("This storefront cannot take payments right now") -> LoadProblem.CANNOT_PAY
    else -> LoadProblem.SERVER
}

/** What a step says about a failed call. */
private fun noticeFor(error: RxError): StorefrontNotice = when (error) {
    is RxError.Network, is RxError.Timeout -> StorefrontNotice.OFFLINE
    is RxError.RateLimited -> StorefrontNotice.RATE_LIMITED
    else -> StorefrontNotice.SERVER
}

/**
 * A page the payment can open on: `https` with a host. The only other one is a page on the API's
 * own origin when the API itself is plain `http`, which the production API never is.
 */
internal fun isPaymentPage(url: String, apiBaseUrl: String): Boolean {
    val page = uri(url) ?: return false
    if (page.host.isNullOrEmpty()) {
        return false
    }
    if (page.scheme.equals("https", ignoreCase = true)) {
        return true
    }
    val api = uri(apiBaseUrl) ?: return false
    return page.scheme.equals("http", ignoreCase = true) &&
        api.scheme.equals("http", ignoreCase = true) &&
        page.host.equals(api.host, ignoreCase = true) &&
        page.port == api.port
}

private fun uri(text: String): URI? = try {
    URI(text)
}
catch (_: URISyntaxException) {
    null
}
