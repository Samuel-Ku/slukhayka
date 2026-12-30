package com.slukhayka.audiobooks.ui.screens.bookdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.metadata.SourceContentConfidence
import com.slukhayka.audiobooks.data.metadata.SourceContentFinding
import com.slukhayka.audiobooks.ui.screens.BookDetailSourcePresentation
import com.slukhayka.audiobooks.ui.screens.formatCheckedAt

/** Device-local listener actions for one exact Source × Edition row. */
class SourceAssessmentActions(
    val onReport: (BookDetailSourcePresentation, SourceContentFinding, String) -> Unit,
    val onRecheckAfterListening: (BookDetailSourcePresentation, SourceContentFinding, String) -> Unit,
    val onOpenSource: (BookDetailSourcePresentation) -> Unit = {}
)

private val reportableFindings = listOf(
    SourceContentFinding.EXCERPT,
    SourceContentFinding.ABRIDGED,
    SourceContentFinding.ADVERTISEMENT,
    SourceContentFinding.WRONG_WORK,
    SourceContentFinding.DUPLICATE_AUDIO,
    SourceContentFinding.MISSING_CHAPTER
)

/**
 * Shows the recorded state, time and basis for this exact Source × Edition.
 * Reporting only marks suspicion; confirmation requires the listener's own
 * explicit after-listening statement in the recheck dialog.
 */
@Composable
internal fun SourceAssessmentBlock(
    source: BookDetailSourcePresentation,
    actions: SourceAssessmentActions?
) {
    val assessment = source.assessment
    val targetReady = source.editionId != null && source.assessmentSourceId != null
    if (assessment == null && (actions == null || !targetReady)) return

    var showReport by remember(source.sourceId, source.editionId) { mutableStateOf(false) }
    var showRecheck by remember(source.sourceId, source.editionId) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("source_assessment_${source.sourceId}")
    ) {
        val status = stringResource(
            when {
                assessment == null -> R.string.book_source_state_unchecked
                assessment.confirmedMismatch -> R.string.book_source_state_blocked
                assessment.verifiedClean -> R.string.book_source_state_checked
                else -> R.string.book_source_state_needs_action
            }
        )
        Text(
            text = status,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = if (assessment?.confirmedMismatch == true) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.testTag("source_assessment_status_${source.sourceId}")
        )
        if (assessment != null) {
            val finding = stringResource(findingLabelRes(assessment.finding))
            val confidence = stringResource(
                if (assessment.confidence == SourceContentConfidence.SUSPECTED) {
                    R.string.book_source_confidence_suspected
                } else {
                    R.string.book_source_confidence_confirmed
                }
            )
            Text(
                text = "$finding · $confidence",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(
                    R.string.book_source_checked_at,
                    formatCheckedAt(assessment.checkedAtMillis, LocalConfiguration.current.locales[0])
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.book_source_evidence, assessment.evidence),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (actions != null && targetReady) {
            AssessmentActionsRow(
                source = source,
                onOpenSource = { actions.onOpenSource(source) },
                onReport = { showReport = true },
                onRecheck = { showRecheck = true }
            )
        }
    }

    if (showReport && actions != null) {
        ReportProblemDialog(
            source = source,
            onDismiss = { showReport = false },
            onConfirm = { finding, evidence ->
                actions.onReport(source, finding, evidence)
                showReport = false
            }
        )
    }
    if (showRecheck && actions != null) {
        RecheckAfterListeningDialog(
            onDismiss = { showRecheck = false },
            onConfirm = { finding, evidence ->
                actions.onRecheckAfterListening(source, finding, evidence)
                showRecheck = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssessmentActionsRow(
    source: BookDetailSourcePresentation,
    onOpenSource: () -> Unit,
    onReport: () -> Unit,
    onRecheck: () -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (source.url.isNotBlank()) {
            TextButton(
                onClick = onOpenSource,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("source_open_${source.sourceId}")
            ) {
                Text(stringResource(R.string.book_source_open_action))
            }
        }
        TextButton(
            onClick = onReport,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("source_report_problem_${source.sourceId}")
        ) {
            Text(stringResource(R.string.book_source_report_action))
        }
        TextButton(
            onClick = onRecheck,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("source_recheck_after_listening_${source.sourceId}")
        ) {
            Text(stringResource(R.string.book_source_recheck_action))
        }
    }
}

@Composable
private fun ReportProblemDialog(
    source: BookDetailSourcePresentation,
    onDismiss: () -> Unit,
    onConfirm: (SourceContentFinding, String) -> Unit
) {
    var selected by remember { mutableStateOf<SourceContentFinding?>(null) }
    var note by remember { mutableStateOf("") }
    val selectedLabel = selected?.let { stringResource(findingLabelRes(it)) }
    val defaultEvidence = selectedLabel
        ?.let { stringResource(R.string.book_source_report_default_evidence, it) }
        .orEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("source_report_dialog"),
        title = { Text(stringResource(R.string.book_source_report_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(R.string.book_source_report_dialog_body, source.name))
                reportableFindings.forEach { finding ->
                    FindingChoice(
                        finding = finding,
                        selected = selected == finding,
                        onSelect = { selected = finding }
                    )
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.book_source_evidence_note)) },
                    modifier = Modifier.fillMaxWidth().testTag("source_assessment_evidence")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val finding = selected ?: return@TextButton
                    onConfirm(finding, note.trim().ifBlank { defaultEvidence })
                },
                enabled = selected != null,
                modifier = Modifier.testTag("source_report_confirm")
            ) {
                Text(stringResource(R.string.book_source_confirm_report))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.book_source_cancel))
            }
        }
    )
}

@Composable
private fun RecheckAfterListeningDialog(
    onDismiss: () -> Unit,
    onConfirm: (SourceContentFinding, String) -> Unit
) {
    var heard by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<SourceContentFinding?>(null) }
    var note by remember { mutableStateOf("") }
    val selectedLabel = selected?.let { stringResource(findingLabelRes(it)) }
    val defaultEvidence = selectedLabel
        ?.let { stringResource(R.string.book_source_heard_default_evidence, it) }
        .orEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("source_recheck_dialog"),
        title = { Text(stringResource(R.string.book_source_recheck_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(R.string.book_source_recheck_dialog_body))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = heard,
                            onValueChange = { heard = it },
                            role = Role.Checkbox
                        )
                        .testTag("source_recheck_heard"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = heard, onCheckedChange = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.book_source_recheck_heard))
                }
                SourceContentFinding.values().forEach { finding ->
                    FindingChoice(
                        finding = finding,
                        selected = selected == finding,
                        onSelect = { selected = finding }
                    )
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.book_source_evidence_note)) },
                    modifier = Modifier.fillMaxWidth().testTag("source_assessment_evidence")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val finding = selected ?: return@TextButton
                    if (!heard) return@TextButton
                    onConfirm(finding, note.trim().ifBlank { defaultEvidence })
                },
                enabled = heard && selected != null,
                modifier = Modifier.testTag("source_recheck_confirm")
            ) {
                Text(stringResource(R.string.book_source_confirm_recheck))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.book_source_cancel))
            }
        }
    )
}

@Composable
private fun FindingChoice(
    finding: SourceContentFinding,
    selected: Boolean,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .testTag("source_finding_${finding.name}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(findingLabelRes(finding)))
    }
}

internal fun findingLabelRes(finding: SourceContentFinding): Int = when (finding) {
    SourceContentFinding.FULL_TEXT -> R.string.book_source_finding_full_text
    SourceContentFinding.EXCERPT -> R.string.book_source_finding_excerpt
    SourceContentFinding.ABRIDGED -> R.string.book_source_finding_abridged
    SourceContentFinding.ADVERTISEMENT -> R.string.book_source_finding_advertisement
    SourceContentFinding.WRONG_WORK -> R.string.book_source_finding_wrong_work
    SourceContentFinding.DUPLICATE_AUDIO -> R.string.book_source_finding_duplicate_audio
    SourceContentFinding.MISSING_CHAPTER -> R.string.book_source_finding_missing_chapter
}
