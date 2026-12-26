package com.slukhayka.audiobooks.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.data.identity.ListenerIdentity
import com.slukhayka.audiobooks.data.identity.ListenerProfile
import com.slukhayka.audiobooks.data.diagnostics.CrashConsent
import com.slukhayka.audiobooks.data.diagnostics.CrashReporting
import com.slukhayka.audiobooks.data.identity.RecoveryCodeAvailability
import com.slukhayka.audiobooks.data.listening.ProgressSyncSettingsStore
import com.slukhayka.audiobooks.data.source.SourceBrowserPolicy
import com.slukhayka.audiobooks.data.source.sourceDisplayName
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.components.accessibilityModalBackground
import com.slukhayka.audiobooks.ui.theme.AppDimens
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.launch

/**
 * Spec-40 #275 (t1) — the ⚙️ Профіль destination: the one surface where the
 * silent listener identity becomes visible. There are NO login screens by
 * design — the profile bootstraps itself on first launch; here the listener
 * sees the auto-generated nickname and can change it. Reached from the
 * Медіатека ⋮ overflow menu like the storage and privacy destinations beside
 * it (ADR-0018: a rare settings surface is a pushed screen, not a tab).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    identity: ListenerIdentity,
    onBackClick: () -> Unit,
    hiddenAuthors: List<String> = emptyList(),
    onUnhideAuthor: (String) -> Unit = {},
    // ADR-0051 (spec-43 T6): the visible Progress Sync switch — the screen
    // reads the settings store directly (ADR-0008); defaults keep existing
    // call sites and previews unchanged.
    progressSyncSettings: ProgressSyncSettingsStore? = null,
    crashReporting: CrashReporting? = null,
    /** Session cookies stay inside WebView; clearing one source never signs out of another. */
    summary: (@Composable () -> Unit)? = null,
    onNicknameSaved: () -> Unit = {},
    onClearSourceSession: (String) -> Unit = {}
) {
    // The module is read directly (ADR-0008); suspend calls ride the
    // composition scope like every other screen.
    val scope = rememberCoroutineScope()
    var profile by remember { mutableStateOf<ListenerProfile?>(null) }
    LaunchedEffect(identity) {
        profile = identity.current() ?: identity.ensure()
    }

    var editedNickname by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val nicknameDraft = editedNickname ?: profile?.nickname.orEmpty()
    var savedNotice by remember { mutableStateOf<String?>(null) }
    var restoreDialogVisible by remember { mutableStateOf(false) }
    var sourceSessionPendingClear by remember { mutableStateOf<SourceSessionOption?>(null) }
    val loadingDescription = stringResource(R.string.profile_loading)
    val nicknameSavedMessage = stringResource(R.string.profile_nickname_saved)

    SettingsDestinationScaffold(
        destination = SettingsDestination.Profile,
        onBackClick = onBackClick,
        modalVisible = restoreDialogVisible || sourceSessionPendingClear != null
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .testTag("profile_screen")
        ) {
            if (profile == null) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .testTag("profile_loading")
                        .semantics {
                            contentDescription = loadingDescription
                        }
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
            profile?.nickname?.takeIf { it.isNotBlank() }?.let { name ->
                com.slukhayka.audiobooks.ui.components.paperink.HorizonAvatar(
                    name, Modifier.align(Alignment.CenterHorizontally).size(96.dp),
                )
                Text(name, Modifier.align(Alignment.CenterHorizontally).padding(vertical = 14.dp),
                    style = MaterialTheme.typography.headlineLarge)
            }
            summary?.invoke()
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = PaperInkIcons.Person,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.width(24.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.profile_intro),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.profile_nickname_heading),
                style = com.slukhayka.audiobooks.ui.theme.PaperInkType.Heading.Group,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = nicknameDraft,
                onValueChange = {
                    editedNickname = it
                    savedNotice = null
                },
                label = { Text(stringResource(R.string.profile_nickname_label)) },
                supportingText = {
                    Text(stringResource(R.string.profile_nickname_hint))
                },
                singleLine = true,
                isError = nicknameDraft.isBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profile_nickname_field")
            )

            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = {
                    val current = profile ?: return@Button
                    scope.launch {
                        identity.setNickname(nicknameDraft)
                        profile = identity.current()
                        editedNickname = null
                        onNicknameSaved()
                        savedNotice = nicknameSavedMessage
                    }
                },
                enabled = profile != null && nicknameDraft.isNotBlank(),
                shape = RoundedCornerShape(AppDimens.RadiusCard),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("profile_nickname_save")
            ) {
                Text(stringResource(R.string.profile_save_nick))
            }
            if (savedNotice != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = savedNotice.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .testTag("profile_saved_notice")
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // spec-40 #281 (t7) — the reversible local mute: the device's own
            // hidden-reviewers list. Un-muting here restores the author's
            // reviews on THIS phone only; nothing ever leaves for a server.
            if (hiddenAuthors.isNotEmpty()) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.profile_hidden_authors_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() }
                )
                hiddenAuthors.forEach { author ->
                    val unhideDescription = stringResource(
                        R.string.profile_unhide_author_description,
                        author
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text(
                            text = author,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        TextButton(
                            onClick = { onUnhideAuthor(author) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = unhideDescription
                                }
                        ) {
                            Text(stringResource(R.string.profile_unmute))
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // spec-40 #276 (t2): «Код відновлення профілю» — the encoded
            // credential pair. Shown ONLY behind BiometricPrompt, copyable,
            // and the one way onto a phone where neither Auto Backup nor the
            // device binding reached.
            RecoverySection(
                identity = identity,
                scope = scope,
                onDialogVisibilityChange = { restoreDialogVisible = it }
            )

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.profile_sync_heading),
                style = com.slukhayka.audiobooks.ui.theme.PaperInkType.Heading.Group,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(modifier = Modifier.height(8.dp))
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profile_sync_row"),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                if (progressSyncSettings != null) {
                    val syncEnabled by progressSyncSettings.enabled.collectAsState()
                    SettingsSwitchRow(
                        title = stringResource(R.string.profile_sync_title),
                        description = stringResource(R.string.profile_sync_description),
                        checked = syncEnabled,
                        onCheckedChange = progressSyncSettings::setEnabled,
                        testTag = "profile_sync_switch",
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                } else {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.profile_sync_title),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.profile_sync_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                    }
                }
            }

            if (crashReporting != null) {
                Spacer(modifier = Modifier.height(16.dp))
                CrashReportsSettingsRow(crashReporting)
            }

            Spacer(modifier = Modifier.height(24.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.profile_source_sessions_heading),
                style = com.slukhayka.audiobooks.ui.theme.PaperInkType.Heading.Group,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.profile_source_sessions_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            sourceSessionOptions.forEach { source ->
                OutlinedButton(
                    onClick = { sourceSessionPendingClear = source },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("profile_clear_${source.id}_session")
                ) {
                    Text(stringResource(R.string.profile_source_session_clear, source.displayName))
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    sourceSessionPendingClear?.let { source ->
        AlertDialog(
            onDismissRequest = { sourceSessionPendingClear = null },
            title = {
                Text(
                    stringResource(
                        R.string.profile_source_session_clear_dialog_title,
                        source.displayName
                    )
                )
            },
            text = {
                Text(
                    stringResource(
                        R.string.profile_source_session_clear_dialog_body,
                        source.displayName
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onClearSourceSession(source.id)
                        sourceSessionPendingClear = null
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("profile_clear_${source.id}_session_confirm")
                ) { Text(stringResource(R.string.profile_source_session_clear_confirm)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { sourceSessionPendingClear = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.action_cancel)) }
            },
            modifier = Modifier.testTag("profile_clear_${source.id}_session_dialog")
        )
    }
}

/** Browser cookie jars are source-scoped; presenting each separately preserves that boundary. */
private data class SourceSessionOption(
    val id: String,
    val displayName: String
)

private val sourceSessionOptions = SourceBrowserPolicy.browserSourceIds.map { sourceId ->
    SourceSessionOption(sourceId, sourceDisplayName(sourceId))
}

@Composable
internal fun CrashReportsSettingsRow(crashReporting: CrashReporting) {
    val crashState by crashReporting.state.collectAsState()
    SettingsSwitchRow(
        title = stringResource(R.string.crash_reports_setting_title),
        description = stringResource(R.string.crash_reports_setting_description),
        checked = crashState.consent == CrashConsent.ALLOWED,
        onCheckedChange = crashReporting::setAllowedFromSettings,
        testTag = "profile_crash_reports_switch"
    )
}

@Composable
private fun RecoverySection(
    identity: ListenerIdentity,
    scope: kotlinx.coroutines.CoroutineScope,
    onDialogVisibilityChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var recoveryCode by remember { mutableStateOf<String?>(null) }
    var biometricError by remember { mutableStateOf<String?>(null) }
    var copyNotice by remember { mutableStateOf<String?>(null) }
    var restoreDraft by remember { mutableStateOf("") }
    var restoreNotice by remember { mutableStateOf<String?>(null) }
    var restoreFailed by remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    var shouldRestoreFocus by remember { mutableStateOf(false) }
    var recoveryAvailability by remember(identity) {
        mutableStateOf<RecoveryCodeAvailability?>(null)
    }
    val restoreFocusRequester = remember { FocusRequester() }
    val dialogFocusRequester = remember { FocusRequester() }

    val biometricUnavailable = stringResource(R.string.profile_biometric_unavailable)
    val recoveryUnavailable = stringResource(R.string.profile_recovery_unavailable)
    val recoveryFirebaseNotConfigured =
        stringResource(R.string.profile_recovery_firebase_not_configured)
    val biometricTitle = stringResource(R.string.profile_biometric_title)
    val biometricSubtitle = stringResource(R.string.profile_biometric_subtitle)
    val restoreUnavailable =
        recoveryAvailability == RecoveryCodeAvailability.FirebaseNotConfigured

    LaunchedEffect(identity) {
        recoveryAvailability = identity.recoveryCodeAvailability()
    }

    LaunchedEffect(confirmRestore) {
        if (!confirmRestore && shouldRestoreFocus) {
            restoreFocusRequester.requestFocus()
            shouldRestoreFocus = false
        }
    }

    // BiometricPrompt lives on a FragmentActivity (MainActivity is one for
    // exactly this reason); without one the section degrades honestly.
    val fragmentActivity = remember(context) {
        var current: Context = context
        while (current is ContextWrapper) {
            if (current is FragmentActivity) return@remember current
            current = current.baseContext
        }
        current as? FragmentActivity
    }

    fun revealCode() {
        val activity = fragmentActivity ?: run {
            biometricError = biometricUnavailable
            return
        }
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    scope.launch {
                        when (val availability = identity.recoveryCodeAvailability()) {
                            is RecoveryCodeAvailability.Available -> {
                                recoveryAvailability = availability
                                recoveryCode = availability.code
                                biometricError = null
                            }
                            RecoveryCodeAvailability.FirebaseNotConfigured -> {
                                recoveryAvailability = availability
                                recoveryCode = null
                                biometricError = recoveryFirebaseNotConfigured
                            }
                            RecoveryCodeAvailability.AccountNotLinked -> {
                                recoveryAvailability = availability
                                recoveryCode = null
                                biometricError = recoveryUnavailable
                            }
                        }
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                        errorCode == BiometricPrompt.ERROR_USER_CANCELED
                    ) return
                    biometricError = errString.toString()
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(biometricTitle)
            .setSubtitle(biometricSubtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        prompt.authenticate(info)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .accessibilityModalBackground(confirmRestore)
    ) {
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.profile_recovery_heading),
            style = com.slukhayka.audiobooks.ui.theme.PaperInkType.Heading.Group,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = stringResource(R.string.profile_recovery_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))

        OutlinedButton(
            onClick = {
                if (recoveryCode == null) revealCode() else recoveryCode = null
                copyNotice = null
            },
            shape = RoundedCornerShape(AppDimens.RadiusCard),
            enabled = recoveryAvailability != null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("profile_recovery_reveal")
        ) {
            Text(
                if (recoveryCode == null) {
                    stringResource(R.string.profile_recovery_show)
                } else {
                    stringResource(R.string.profile_recovery_hide)
                }
            )
        }

        biometricError?.let { error ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .testTag("profile_recovery_error")
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        recoveryCode?.let { code ->
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = code,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("profile_recovery_code")
                )
                IconButton(
                    onClick = {
                        val clipboard =
                            context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("slukhayka_recovery", code))
                        copyNotice = context.getString(R.string.profile_recovery_copied)
                    },
                    modifier = Modifier.testTag("profile_recovery_copy")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(R.string.profile_recovery_copy)
                    )
                }
            }
            copyNotice?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .testTag("profile_recovery_copy_notice")
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.profile_restore_heading),
            style = com.slukhayka.audiobooks.ui.theme.PaperInkType.Heading.Group,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = stringResource(R.string.profile_restore_consequence),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (restoreUnavailable) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = recoveryFirebaseNotConfigured,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .testTag("profile_restore_unavailable")
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = restoreDraft,
            onValueChange = {
                restoreDraft = it.trim()
                restoreNotice = null
                restoreFailed = false
            },
            label = { Text(stringResource(R.string.profile_restore_field_label)) },
            enabled = recoveryAvailability != null && !restoreUnavailable,
            singleLine = true,
            isError = restoreFailed,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("profile_restore_field")
        )
        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = {
                shouldRestoreFocus = true
                confirmRestore = true
                onDialogVisibilityChange(true)
            },
            enabled = restoreDraft.isNotBlank() &&
                recoveryAvailability != null &&
                !restoreUnavailable,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError
            ),
            shape = RoundedCornerShape(AppDimens.RadiusCard),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .focusRequester(restoreFocusRequester)
                .testTag("profile_restore_button")
        ) {
            Text(stringResource(R.string.profile_restore_action))
        }
        restoreNotice?.let { notice ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = notice,
                style = MaterialTheme.typography.bodySmall,
                color = if (restoreFailed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier
                    .testTag("profile_restore_notice")
                    .semantics {
                        liveRegion = LiveRegionMode.Polite
                    }
            )
        }
    }

    if (confirmRestore) {
        val dialogTitle = stringResource(R.string.profile_restore_dialog_title)
        AlertDialog(
            onDismissRequest = {
                confirmRestore = false
                onDialogVisibilityChange(false)
            },
            modifier = Modifier
                .testTag("profile_restore_dialog")
                .accessibilityPane(dialogTitle),
            title = {
                LaunchedEffect(Unit) {
                    withFrameNanos { }
                    dialogFocusRequester.requestFocus()
                }
                Text(
                    dialogTitle,
                    modifier = Modifier
                        .focusRequester(dialogFocusRequester)
                        .focusable()
                        .testTag("profile_restore_dialog_heading")
                        .semantics { heading() }
                )
            },
            text = { Text(stringResource(R.string.profile_restore_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRestore = false
                        onDialogVisibilityChange(false)
                        restoreNotice = null
                        scope.launch {
                            val restored = identity.restoreFromCode(restoreDraft)
                            restoreFailed = restored == null
                            restoreNotice = if (restored != null) {
                                context.getString(R.string.profile_restore_success, restored.nickname)
                            } else {
                                context.getString(R.string.profile_restore_error)
                            }
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                        .testTag("profile_restore_confirm")
                ) {
                    Text(stringResource(R.string.profile_restore_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        confirmRestore = false
                        onDialogVisibilityChange(false)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun ProfileLink(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    expanded: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(PaperInkIconSizes.Chrome))
        Text(label, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.titleMedium)
        Icon(if (expanded) PaperInkIcons.ChevronDown else PaperInkIcons.ChevronRight,
            contentDescription = null, modifier = Modifier.size(PaperInkIconSizes.Inline))
    }
    androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f))
}

@Composable
internal fun ProfileRatings(
    reviews: List<com.slukhayka.audiobooks.data.reviews.ListenerReview>,
    titles: Map<String, String>,
    onAchievements: () -> Unit,
) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    ProfileLink(PaperInkIcons.Medal, stringResource(R.string.achievements_title), onClick = onAchievements)
    ProfileLink(PaperInkIcons.StarOutline, stringResource(R.string.profile_ratings) + " · " + reviews.size,
        expanded = expanded) { expanded = !expanded }
    Spacer(Modifier.height(16.dp))
    if (!expanded) return
    if (reviews.isEmpty()) {
        Text(stringResource(R.string.profile_ratings_empty), style = MaterialTheme.typography.bodyMedium)
    }
    reviews.forEach { review ->
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            Text(titles[review.workId] ?: review.editionTag ?: stringResource(R.string.feedback_book_rating),
                Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text("★ " + review.rating, color = MaterialTheme.colorScheme.primary)
        }
    }
}
