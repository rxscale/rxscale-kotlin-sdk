package com.rxscale.patient.storefront

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rxscale.patient.ui.RxScaleTheme
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** The logo's height in the storefront's header; its width follows the image. */
private val LOGO_HEIGHT = 28.dp

/**
 * The screen's test tags, a stable contract for UI automation: the screen exposes them as
 * resource ids. The screen itself carries the tag of its step, `rx_storefront_state_<step>`
 * ([StorefrontStep.tag]), on a node of its own.
 */
internal object StorefrontTags {
    const val LOGO = "rx_storefront_logo"
    const val BACK = "rx_storefront_back"
    const val TITLE = "rx_storefront_title"
    const val TEXT = "rx_storefront_text"
    const val NOTICE = "rx_storefront_notice"
    const val PROGRESS = "rx_storefront_progress"
    const val EMAIL = "rx_storefront_email"
    const val SEND_CODE = "rx_storefront_send_code"
    const val CODE = "rx_storefront_code"
    const val CONFIRM = "rx_storefront_confirm"
    const val RESEND = "rx_storefront_resend"
    const val CONTINUE = "rx_storefront_continue"
    const val PHARMACY_EMAIL = "rx_storefront_pharmacy_email"
    const val FEE = "rx_storefront_fee"
    const val TEST_MODE = "rx_storefront_test_mode"
    const val PAY = "rx_storefront_pay"
    const val OPEN_PAYMENT = "rx_storefront_open_payment"
    const val STATUS = "rx_storefront_status"
    const val STATUS_DETAIL = "rx_storefront_status_detail"
    const val STATUS_STALE = "rx_storefront_status_stale"
    const val DESTINATION = "rx_storefront_destination"
    const val NEW_REQUEST = "rx_storefront_new_request"
    const val TRY_AGAIN = "rx_storefront_try_again"

    /** The node through which screen readers hear a change of status and the step's notices. It draws nothing. */
    const val ANNOUNCEMENT = "rx_storefront_announcement"

    /** A field of the delivery address, by the API's name: `rx_storefront_first_name`, …, `rx_storefront_country`. */
    fun address(field: String): String = "rx_storefront_$field"

    /** A detail the storefront asks for, by its key. */
    fun profile(key: String): String = "rx_storefront_profile_$key"

    /** The text to confirm at [index], from 0 in the order shown. */
    fun acknowledgment(index: Int): String = "rx_storefront_acknowledgment_$index"

    fun state(step: StorefrontStep): String = "rx_storefront_state_${step.tag}"
}

/** What the patient can do on the storefront's steps. */
internal class StorefrontActions(
    val onBack: () -> Unit = {},
    val onTryAgain: () -> Unit = {},
    val onEmail: (String) -> Unit = {},
    val onSendCode: () -> Unit = {},
    val onCode: (String) -> Unit = {},
    val onConfirm: () -> Unit = {},
    val onResend: () -> Unit = {},
    val onProfile: (key: String, value: String) -> Unit = { _, _ -> },
    val onContinueDetails: () -> Unit = {},
    val onAddress: (field: String, value: String) -> Unit = { _, _ -> },
    val onPharmacyEmail: (String) -> Unit = {},
    val onContinueAddress: () -> Unit = {},
    val onAcknowledgment: (textUid: String) -> Unit = {},
    val onPay: () -> Unit = {},
    val onOpenPayment: () -> Unit = {},
    val onNewRequest: () -> Unit = {},
)

/**
 * The storefront flow's screen for [state], in the app's theme. [questionnaire] shows the
 * questionnaire step, which brings its own header.
 *
 * Screen readers hear a new step by its pane title, and a change of status or a notice through one
 * node that stays from step to step ([StorefrontTags.ANNOUNCEMENT]): a node that appears with the
 * change is not announced.
 */
@Composable
internal fun StorefrontScreen(
    state: StorefrontState,
    actions: StorefrontActions,
    canGoBack: Boolean,
    modifier: Modifier = Modifier,
    questionnaire: @Composable () -> Unit = {},
) {
    val colors = RxScaleTheme.colors
    val paneTitle = stringResource(state.step.paneTitle)
    // As on the other screens: the step's tag sits on a node of its own, so a test tag the app
    // passes in with [modifier] does not replace it. The tags are resource ids for the whole screen,
    // the announcement beside the step's column included.
    Box(
        modifier.fillMaxSize().background(colors.background).semantics { testTagsAsResourceId = true },
        propagateMinConstraints = true,
    ) {
        Column(
            Modifier
                .semantics { this.paneTitle = paneTitle }
                .testTag(StorefrontTags.state(state.step))
                .imePadding(),
        ) {
            if (state.step == StorefrontStep.QUESTIONNAIRE) {
                questionnaire()
                return@Column
            }
            Header(showBack = canGoBack, enabled = !state.busy, onBack = actions.onBack)
            HorizontalDivider(color = colors.border)
            when (state.step) {
                StorefrontStep.LOADING -> Centered { Loading() }
                StorefrontStep.LOAD_FAILED -> Centered {
                    Outcome(
                        R.string.rx_storefront_load_failed,
                        when (state.loadProblem) {
                            LoadProblem.OFFLINE -> R.string.rx_storefront_load_failed_offline
                            LoadProblem.CANNOT_PAY -> R.string.rx_storefront_load_failed_cannot_pay
                            else -> R.string.rx_storefront_load_failed_server
                        },
                    )
                    Spacer(Modifier.height(24.dp))
                    PrimaryButton(R.string.rx_storefront_try_again, StorefrontTags.TRY_AGAIN, enabled = !state.busy, onClick = actions.onTryAgain)
                }
                StorefrontStep.UNAVAILABLE -> Centered { Outcome(R.string.rx_storefront_unavailable, R.string.rx_storefront_unavailable_message) }
                StorefrontStep.REFUSED -> Centered { Outcome(R.string.rx_storefront_unavailable, R.string.rx_storefront_refused_message) }
                else -> Step(state, actions)
            }
        }
        Announcement(announcement(state))
    }
}

/**
 * Screen readers hear a change of status, and the step's notice, through this one node: it is always
 * there, a polite live region whose description changes. It draws nothing and takes no room.
 */
@Composable
private fun Announcement(description: String?) {
    Box(
        Modifier
            .wrapContentSize(Alignment.TopStart)
            .width(1.dp)
            .height(1.dp)
            .testTag(StorefrontTags.ANNOUNCEMENT)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                if (description != null) {
                    contentDescription = description
                }
            },
    )
}

/** What the announcement says for [state]: its notice, else on the payment and status steps the status. */
@Composable
private fun announcement(state: StorefrontState): String? {
    state.notice?.let { return stringResource(it.text) }
    if (state.step != StorefrontStep.PAYMENT && state.step != StorefrontStep.STATUS) {
        return null
    }
    val headline = stringResource(statusTexts(state).first)
    return if (state.statusProblem == StatusProblem.STALE) "$headline. ${stringResource(R.string.rx_storefront_status_stale)}" else headline
}

/** The step's title, which screen readers announce when the step shows. */
@get:StringRes
private val StorefrontStep.paneTitle: Int
    get() = when (this) {
        StorefrontStep.LOADING -> R.string.rx_storefront_loading
        StorefrontStep.LOAD_FAILED -> R.string.rx_storefront_load_failed
        StorefrontStep.UNAVAILABLE, StorefrontStep.REFUSED -> R.string.rx_storefront_unavailable
        StorefrontStep.EMAIL -> R.string.rx_storefront_email_title
        StorefrontStep.CODE -> R.string.rx_storefront_code_title
        StorefrontStep.QUESTIONNAIRE -> R.string.rx_storefront_questionnaire_title
        StorefrontStep.DETAILS -> R.string.rx_storefront_details_title
        StorefrontStep.ADDRESS -> R.string.rx_storefront_address_title
        StorefrontStep.REVIEW -> R.string.rx_storefront_review_title
        StorefrontStep.PAYMENT -> R.string.rx_storefront_payment_title
        StorefrontStep.STATUS -> R.string.rx_storefront_status_title
    }

@Composable
private fun Header(showBack: Boolean, enabled: Boolean, onBack: () -> Unit) {
    val colors = RxScaleTheme.colors
    Row(
        Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack) {
            TextButton(onClick = onBack, enabled = enabled, modifier = Modifier.testTag(StorefrontTags.BACK)) {
                Text(stringResource(R.string.rx_storefront_back), color = colors.text, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.width(4.dp))
        }
        else {
            Spacer(Modifier.width(8.dp))
        }
        RxScaleTheme.logo?.let { logo ->
            Image(
                painter = painterResource(logo.drawableRes),
                contentDescription = logo.contentDescription,
                modifier = Modifier.height(LOGO_HEIGHT).testTag(StorefrontTags.LOGO),
            )
        }
    }
}

@Composable
private fun Centered(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

@Composable
private fun Loading() {
    CircularProgressIndicator(color = RxScaleTheme.colors.primary, modifier = Modifier.testTag(StorefrontTags.PROGRESS))
    Spacer(Modifier.height(16.dp))
    Text(
        stringResource(R.string.rx_storefront_loading),
        modifier = Modifier.testTag(StorefrontTags.STATUS),
        color = RxScaleTheme.colors.textSecondary,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** A state without a form: what happened, and what it means. */
@Composable
private fun Outcome(@StringRes headline: Int, @StringRes message: Int) {
    val colors = RxScaleTheme.colors
    Text(
        stringResource(headline),
        modifier = Modifier.widthIn(max = 480.dp).testTag(StorefrontTags.STATUS).semantics { heading() },
        color = colors.text,
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(4.dp))
    Text(
        stringResource(message),
        modifier = Modifier.widthIn(max = 480.dp).testTag(StorefrontTags.STATUS_DETAIL),
        color = colors.textSecondary,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )
}

/** A step with a form: its heading, its text, its fields and its button, scrolling as one. */
@Composable
private fun Step(state: StorefrontState, actions: StorefrontActions) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
            when (state.step) {
                StorefrontStep.EMAIL -> EmailStep(state, actions)
                StorefrontStep.CODE -> CodeStep(state, actions)
                StorefrontStep.DETAILS -> DetailsStep(state, actions)
                StorefrontStep.ADDRESS -> AddressStep(state, actions)
                StorefrontStep.REVIEW -> ReviewStep(state, actions)
                StorefrontStep.PAYMENT -> PaymentStep(state, actions)
                StorefrontStep.STATUS -> StatusStep(state, actions)
                else -> Unit
            }
        }
    }
}

@Composable
private fun Title(@StringRes title: Int, @StringRes text: Int? = null, textArgument: String? = null) {
    val colors = RxScaleTheme.colors
    Text(
        stringResource(title),
        modifier = Modifier.testTag(StorefrontTags.TITLE).semantics { heading() },
        color = colors.text,
        style = MaterialTheme.typography.headlineSmall,
    )
    if (text != null) {
        Spacer(Modifier.height(8.dp))
        Text(
            if (textArgument == null) stringResource(text) else stringResource(text, textArgument),
            modifier = Modifier.testTag(StorefrontTags.TEXT),
            color = colors.textSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun EmailStep(state: StorefrontState, actions: StorefrontActions) {
    Title(R.string.rx_storefront_email_title, R.string.rx_storefront_email_text)
    Field(
        value = state.email,
        onValue = actions.onEmail,
        label = R.string.rx_storefront_email_label,
        tag = StorefrontTags.EMAIL,
        problem = state.problems[EMAIL_FIELD],
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
    )
    Notice(state.notice)
    Spacer(Modifier.height(16.dp))
    // Back on this step with the address confirmed already: it goes on without a new code.
    val confirmed = state.verifiedEmail != null && state.email.trim() == state.verifiedEmail
    val wait = if (confirmed) 0 else state.sendWaitSeconds(state.email)
    PrimaryButton(
        when {
            confirmed -> stringResource(R.string.rx_storefront_continue)
            wait > 0 -> stringResource(R.string.rx_storefront_send_code_in, wait)
            else -> stringResource(R.string.rx_storefront_send_code)
        },
        StorefrontTags.SEND_CODE,
        enabled = !state.busy && wait == 0,
        onClick = actions.onSendCode,
    )
}

@Composable
private fun CodeStep(state: StorefrontState, actions: StorefrontActions) {
    Title(R.string.rx_storefront_code_title, R.string.rx_storefront_code_text, state.email.trim())
    Field(
        value = state.code,
        onValue = actions.onCode,
        label = R.string.rx_storefront_code_label,
        tag = StorefrontTags.CODE,
        problem = state.problems[CODE_FIELD],
        keyboard = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
    )
    Notice(state.notice)
    Spacer(Modifier.height(16.dp))
    PrimaryButton(R.string.rx_storefront_confirm, StorefrontTags.CONFIRM, enabled = !state.busy, onClick = actions.onConfirm)
    Spacer(Modifier.height(8.dp))
    val wait = state.resendWaitSeconds
    SecondaryButton(
        text = if (wait > 0) stringResource(R.string.rx_storefront_resend_in, wait) else stringResource(R.string.rx_storefront_resend),
        tag = StorefrontTags.RESEND,
        enabled = !state.busy && wait == 0,
        onClick = actions.onResend,
    )
}

@Composable
private fun DetailsStep(state: StorefrontState, actions: StorefrontActions) {
    Title(R.string.rx_storefront_details_title, R.string.rx_storefront_details_text)
    for (field in state.configurator?.profileFields.orEmpty()) {
        val keyboard = when (field.type) {
            PHONE_NUMBER -> KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next)
            DATE_OF_BIRTH -> KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next)
            else -> KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next)
        }
        Field(
            value = state.profile[field.key].orEmpty(),
            onValue = { actions.onProfile(field.key, it) },
            labelText = field.name,
            tag = StorefrontTags.profile(field.key),
            problem = state.problems[profileFieldKey(field.key)],
            keyboard = keyboard,
            hint = if (field.type == DATE_OF_BIRTH) R.string.rx_storefront_date_hint else null,
        )
        Spacer(Modifier.height(8.dp))
    }
    Notice(state.notice)
    Spacer(Modifier.height(16.dp))
    PrimaryButton(R.string.rx_storefront_continue, StorefrontTags.CONTINUE, enabled = !state.busy, onClick = actions.onContinueDetails)
}

private val ADDRESS_LABELS = mapOf(
    FIRST_NAME to R.string.rx_storefront_first_name,
    LAST_NAME to R.string.rx_storefront_last_name,
    STREET to R.string.rx_storefront_street,
    HOUSE_NUMBER to R.string.rx_storefront_house_number,
    ZIP_CODE to R.string.rx_storefront_zip_code,
    CITY to R.string.rx_storefront_city,
    COUNTRY to R.string.rx_storefront_country,
)

/**
 * The keyboard of an address field. The postcode's takes letters too, because the country is not
 * always Germany (a Dutch or a British postcode has letters).
 */
internal fun addressKeyboard(field: String): KeyboardOptions = when (field) {
    ZIP_CODE -> KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next)
    COUNTRY -> KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Next)
    else -> KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next)
}

@Composable
private fun AddressStep(state: StorefrontState, actions: StorefrontActions) {
    Title(R.string.rx_storefront_address_title, R.string.rx_storefront_address_text)
    for (field in AddressDraft.FIELDS) {
        val keyboard = addressKeyboard(field)
        Field(
            value = state.address[field],
            onValue = { actions.onAddress(field, it) },
            label = ADDRESS_LABELS.getValue(field),
            tag = StorefrontTags.address(field),
            problem = state.problems[field],
            keyboard = keyboard,
        )
        Spacer(Modifier.height(8.dp))
    }
    Spacer(Modifier.height(12.dp))
    Text(
        stringResource(R.string.rx_storefront_pharmacy_text),
        color = RxScaleTheme.colors.textSecondary,
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(8.dp))
    Field(
        value = state.pharmacyEmail,
        onValue = actions.onPharmacyEmail,
        label = R.string.rx_storefront_pharmacy_email,
        tag = StorefrontTags.PHARMACY_EMAIL,
        problem = state.problems[PHARMACY_EMAIL_FIELD],
        keyboard = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
    )
    Notice(state.notice)
    Spacer(Modifier.height(16.dp))
    PrimaryButton(R.string.rx_storefront_continue, StorefrontTags.CONTINUE, enabled = !state.busy, onClick = actions.onContinueAddress)
}

@Composable
private fun ReviewStep(state: StorefrontState, actions: StorefrontActions) {
    val colors = RxScaleTheme.colors
    val configurator = state.configurator ?: return
    val fee = formatMoney(configurator.reviewFee, locale())
    Title(R.string.rx_storefront_review_title, R.string.rx_storefront_review_text)
    Text(
        stringResource(R.string.rx_storefront_fee, fee),
        modifier = Modifier.testTag(StorefrontTags.FEE),
        color = colors.text,
        style = MaterialTheme.typography.titleMedium,
    )
    if (configurator.isTestMode) {
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.rx_storefront_test_mode),
            modifier = Modifier.testTag(StorefrontTags.TEST_MODE),
            color = colors.textSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    Spacer(Modifier.height(16.dp))
    configurator.acknowledgments.forEachIndexed { index, acknowledgment ->
        Acknowledgment(
            acknowledgment = acknowledgment,
            checked = acknowledgment.textUid in state.accepted,
            problem = state.problems[acknowledgmentKey(acknowledgment.textUid)],
            enabled = !state.busy,
            tag = StorefrontTags.acknowledgment(index),
            onToggle = { actions.onAcknowledgment(acknowledgment.textUid) },
        )
        Spacer(Modifier.height(8.dp))
    }
    Notice(state.notice)
    Spacer(Modifier.height(16.dp))
    PrimaryButton(stringResource(R.string.rx_storefront_pay, fee), StorefrontTags.PAY, enabled = !state.busy, onClick = actions.onPay)
}

/** A text to confirm: one element for screen readers, a checkbox with the text and its problem. */
@Composable
private fun Acknowledgment(
    acknowledgment: StorefrontAcknowledgment,
    checked: Boolean,
    problem: FieldProblem?,
    enabled: Boolean,
    tag: String,
    onToggle: () -> Unit,
) {
    val colors = RxScaleTheme.colors
    val problemText = problem?.let { stringResource(it.text) }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics(mergeDescendants = true) {
                if (problemText != null) {
                    error(problemText)
                }
            },
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = CheckboxDefaults.colors(checkedColor = colors.primary, checkmarkColor = colors.onPrimary, uncheckedColor = if (problem != null) colors.error else colors.border),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.padding(top = 12.dp)) {
                Text(acknowledgment.body, color = colors.text, style = MaterialTheme.typography.bodyMedium)
                if (acknowledgment.isRequired) {
                    Text(stringResource(R.string.rx_storefront_required), color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (problemText != null) {
            Text(problemText, modifier = Modifier.padding(start = 48.dp), color = colors.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PaymentStep(state: StorefrontState, actions: StorefrontActions) {
    Title(R.string.rx_storefront_payment_title, R.string.rx_storefront_payment_text)
    StatusText(state)
    if (state.configurator?.isTestMode == true) {
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.rx_storefront_test_mode),
            modifier = Modifier.testTag(StorefrontTags.TEST_MODE),
            color = RxScaleTheme.colors.textSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    Notice(state.notice)
    Spacer(Modifier.height(16.dp))
    PrimaryButton(R.string.rx_storefront_open_payment, StorefrontTags.OPEN_PAYMENT, enabled = true, onClick = actions.onOpenPayment)
}

@Composable
private fun StatusStep(state: StorefrontState, actions: StorefrontActions) {
    Title(R.string.rx_storefront_status_title)
    StatusText(state)
    when {
        state.statusProblem == StatusProblem.FAILED -> {
            Spacer(Modifier.height(16.dp))
            PrimaryButton(R.string.rx_storefront_try_again, StorefrontTags.TRY_AGAIN, enabled = !state.busy, onClick = actions.onTryAgain)
        }
        state.canPayAgain -> {
            Spacer(Modifier.height(16.dp))
            PrimaryButton(R.string.rx_storefront_open_payment, StorefrontTags.OPEN_PAYMENT, enabled = !state.busy, onClick = actions.onOpenPayment)
        }
        state.canStartNewRequest -> {
            Spacer(Modifier.height(16.dp))
            SecondaryButton(R.string.rx_storefront_new_request, StorefrontTags.NEW_REQUEST, enabled = !state.busy, onClick = actions.onNewRequest)
        }
    }
}

/** The status as the patient reads it: a headline, what it means, and where the prescription goes. */
@Composable
private fun StatusText(state: StorefrontState) {
    val colors = RxScaleTheme.colors
    val (headline, detail) = statusTexts(state)
    Text(
        stringResource(headline),
        modifier = Modifier.testTag(StorefrontTags.STATUS),
        color = colors.text,
        style = MaterialTheme.typography.titleMedium,
    )
    if (detail != null) {
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(detail),
            modifier = Modifier.testTag(StorefrontTags.STATUS_DETAIL),
            color = colors.textSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    val pharmacy = state.status?.destination?.pharmacyEmail
    val destination = state.status?.status?.destinationText
    if (pharmacy != null && destination != null && state.statusProblem != StatusProblem.NOT_FOUND && state.statusProblem != StatusProblem.FAILED) {
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(destination, pharmacy),
            modifier = Modifier.testTag(StorefrontTags.DESTINATION),
            color = colors.text,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (state.statusProblem == StatusProblem.STALE) {
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.rx_storefront_status_stale),
            modifier = Modifier.testTag(StorefrontTags.STATUS_STALE),
            color = colors.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * Where the prescription of a request in this status goes, or went; nothing for a request that
 * sends none (declined, refunded, or not paid).
 */
@get:StringRes
private val StorefrontStatus.destinationText: Int?
    get() = when (this) {
        StorefrontStatus.SIGNED -> R.string.rx_storefront_destination_sent
        StorefrontStatus.DECLINED, StorefrontStatus.REFUNDED, StorefrontStatus.PAYMENT_FAILED -> null
        StorefrontStatus.AWAITING_PAYMENT, StorefrontStatus.AWAITING_REVIEW, StorefrontStatus.IN_REVIEW,
        StorefrontStatus.NEEDS_ATTENTION, StorefrontStatus.UNKNOWN -> R.string.rx_storefront_destination
    }

/** The headline and the text of the status [state] shows. */
private fun statusTexts(state: StorefrontState): Pair<Int, Int?> = when {
    state.statusProblem == StatusProblem.NOT_FOUND -> R.string.rx_storefront_status_not_found to R.string.rx_storefront_status_not_found_detail
    state.statusProblem == StatusProblem.FAILED -> R.string.rx_storefront_status_failed to R.string.rx_storefront_status_failed_detail
    else -> when (state.status?.status) {
        null -> R.string.rx_storefront_status_checking to null
        StorefrontStatus.AWAITING_PAYMENT -> R.string.rx_storefront_status_awaiting_payment to
            if (state.canPayAgain) R.string.rx_storefront_status_awaiting_payment_open_detail else R.string.rx_storefront_status_awaiting_payment_detail
        StorefrontStatus.PAYMENT_FAILED -> R.string.rx_storefront_status_payment_failed to R.string.rx_storefront_status_payment_failed_detail
        StorefrontStatus.AWAITING_REVIEW -> R.string.rx_storefront_status_awaiting_review to R.string.rx_storefront_status_awaiting_review_detail
        StorefrontStatus.IN_REVIEW -> R.string.rx_storefront_status_in_review to R.string.rx_storefront_status_in_review_detail
        StorefrontStatus.SIGNED -> R.string.rx_storefront_status_signed to R.string.rx_storefront_status_signed_detail
        StorefrontStatus.DECLINED -> R.string.rx_storefront_status_declined to R.string.rx_storefront_status_declined_detail
        StorefrontStatus.REFUNDED -> R.string.rx_storefront_status_refunded to R.string.rx_storefront_status_refunded_detail
        StorefrontStatus.NEEDS_ATTENTION -> R.string.rx_storefront_status_needs_attention to R.string.rx_storefront_status_needs_attention_detail
        StorefrontStatus.UNKNOWN -> R.string.rx_storefront_status_unknown to R.string.rx_storefront_status_unknown_detail
    }
}

/** What the step says about a failed call; nothing without one. Screen readers hear it through the announcement. */
@Composable
private fun Notice(notice: StorefrontNotice?) {
    val colors = RxScaleTheme.colors
    Box(Modifier.fillMaxWidth()) {
        if (notice != null) {
            Text(
                stringResource(notice.text),
                modifier = Modifier.padding(top = 12.dp).testTag(StorefrontTags.NOTICE),
                color = if (notice == StorefrontNotice.CODE_SENT_AGAIN) colors.text else colors.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/**
 * One form field, one element for screen readers: its label, its value and, when the patient's
 * entry has one, its problem, which the field also shows below it.
 */
@Composable
private fun Field(
    value: String,
    onValue: (String) -> Unit,
    tag: String,
    problem: FieldProblem?,
    keyboard: KeyboardOptions,
    @StringRes label: Int? = null,
    labelText: String? = null,
    @StringRes hint: Int? = null,
) {
    val colors = RxScaleTheme.colors
    val problemText = problem?.let { stringResource(it.text) }
    val labelString = labelText ?: stringResource(requireNotNull(label))
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .semantics {
                if (problemText != null) {
                    error(problemText)
                }
            },
        label = { Text(labelString) },
        supportingText = when {
            problemText != null -> {
                { Text(problemText) }
            }
            hint != null -> {
                { Text(stringResource(hint)) }
            }
            else -> null
        },
        isError = problem != null,
        singleLine = true,
        keyboardOptions = keyboard,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.text,
            unfocusedTextColor = colors.text,
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.border,
            focusedLabelColor = colors.primary,
            unfocusedLabelColor = colors.textSecondary,
            cursorColor = colors.primary,
            errorBorderColor = colors.error,
            errorLabelColor = colors.error,
            errorSupportingTextColor = colors.error,
            focusedSupportingTextColor = colors.textSecondary,
            unfocusedSupportingTextColor = colors.textSecondary,
        ),
    )
}

@Composable
private fun PrimaryButton(@StringRes text: Int, tag: String, enabled: Boolean, onClick: () -> Unit) {
    PrimaryButton(stringResource(text), tag, enabled, onClick)
}

@Composable
private fun PrimaryButton(text: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = RxScaleTheme.colors
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().widthIn(min = 200.dp).testTag(tag),
        colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary),
    ) {
        Text(text)
    }
}

@Composable
private fun SecondaryButton(@StringRes text: Int, tag: String, enabled: Boolean, onClick: () -> Unit) {
    SecondaryButton(stringResource(text), tag, enabled, onClick)
}

@Composable
private fun SecondaryButton(text: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        // The text colour, not the brand colour: it is readable on the background in light and dark.
        Text(text, color = if (enabled) RxScaleTheme.colors.text else Color.Unspecified, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun locale(): Locale = LocalConfiguration.current.locales[0]

/** [money] in [locale]'s format, such as `29,00 €`; an unknown currency as `29.00 XYZ`. */
internal fun formatMoney(money: StorefrontMoney, locale: Locale): String {
    val currency = try {
        Currency.getInstance(money.currency)
    }
    catch (_: IllegalArgumentException) {
        null
    }
    val digits = currency?.defaultFractionDigits?.takeIf { it >= 0 } ?: 2
    val amount = BigDecimal.valueOf(money.amount.toLong()).movePointLeft(digits)
    if (currency == null) {
        return "${amount.toPlainString()} ${money.currency}"
    }
    return NumberFormat.getCurrencyInstance(locale).apply {
        this.currency = currency
        minimumFractionDigits = digits
        maximumFractionDigits = digits
    }.format(amount)
}

@get:StringRes
private val FieldProblem.text: Int
    get() = when (this) {
        FieldProblem.REQUIRED -> R.string.rx_storefront_problem_required
        FieldProblem.EMAIL -> R.string.rx_storefront_problem_email
        FieldProblem.CODE -> R.string.rx_storefront_problem_code
        FieldProblem.CODE_REFUSED -> R.string.rx_storefront_problem_code_refused
        FieldProblem.NAME_TOO_SHORT -> R.string.rx_storefront_problem_name_too_short
        FieldProblem.COUNTRY -> R.string.rx_storefront_problem_country
        FieldProblem.DATE -> R.string.rx_storefront_problem_date
        FieldProblem.TOO_YOUNG -> R.string.rx_storefront_problem_too_young
        FieldProblem.OWN_ADDRESS -> R.string.rx_storefront_problem_own_address
        FieldProblem.NOT_CONFIRMED -> R.string.rx_storefront_problem_not_confirmed
        FieldProblem.NOT_ACCEPTED -> R.string.rx_storefront_problem_not_accepted
    }

@get:StringRes
private val StorefrontNotice.text: Int
    get() = when (this) {
        StorefrontNotice.OFFLINE -> R.string.rx_storefront_notice_offline
        StorefrontNotice.SERVER -> R.string.rx_storefront_notice_server
        StorefrontNotice.RATE_LIMITED -> R.string.rx_storefront_notice_rate_limited
        StorefrontNotice.CODE_SENT_AGAIN -> R.string.rx_storefront_notice_code_sent_again
        StorefrontNotice.CONFIRMATION_EXPIRED -> R.string.rx_storefront_notice_confirmation_expired
        StorefrontNotice.REQUEST_REFUSED -> R.string.rx_storefront_notice_request_refused
        StorefrontNotice.TOO_LARGE -> R.string.rx_storefront_notice_too_large
        StorefrontNotice.CANNOT_PAY -> R.string.rx_storefront_notice_cannot_pay
        StorefrontNotice.PAYMENT_PAGE_FAILED -> R.string.rx_storefront_notice_payment_page_failed
    }
