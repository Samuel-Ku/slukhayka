package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.theme.PaperInkThemedContent

@Composable
fun FirstLanguageChoiceScreen(
    languages: List<String>,
    onUkrainianOnly: () -> Unit,
    onDone: (Set<String>) -> Unit
) {
    Dialog(
        onDismissRequest = { onDone(emptySet()) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        PaperInkThemedContent {
            FirstLanguageChoiceContent(languages, onUkrainianOnly, onDone)
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun FirstLanguageChoiceContent(
    languages: List<String>,
    onUkrainianOnly: () -> Unit,
    onDone: (Set<String>) -> Unit,
    modifier: Modifier = Modifier
) {
    var selected by rememberSaveable(languages) { mutableStateOf(ArrayList(languages)) }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val title = stringResource(R.string.first_language_choice_title)
    Box(
        modifier.fillMaxSize().background(colors.background).safeDrawingPadding().accessibilityPane(title),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 24.dp)) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(PaperInkIcons.Headphones, null, Modifier.size(PaperInkIconSizes.Header), tint = colors.primary)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { onDone(emptySet()) }) {
                        Text(stringResource(R.string.first_language_choice_skip))
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    stringResource(R.string.first_language_choice_welcome),
                    style = type.labelLarge,
                    color = colors.primary
                )
                Text(title, Modifier.padding(vertical = 8.dp).semantics { heading() }, style = type.headlineLarge)
                Text(
                    stringResource(R.string.first_language_choice_body),
                    style = type.bodyMedium,
                    color = colors.onSurfaceVariant
                )
                FlowRow(
                    Modifier.padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if ("uk" in languages) {
                        OutlinedButton(onClick = onUkrainianOnly) {
                            Text(stringResource(R.string.first_language_choice_ukrainian_only))
                        }
                    }
                    OutlinedButton(onClick = { onDone(emptySet()) }) {
                        Text(stringResource(R.string.first_language_choice_all))
                    }
                }
                TextButton(onClick = { selected = arrayListOf() }, enabled = selected.isNotEmpty()) {
                    Text(stringResource(R.string.first_language_choice_clear))
                }
                languages.forEach { tag ->
                    val checked = tag in selected
                    Surface(
                        modifier = Modifier.padding(vertical = 3.dp),
                        shape = MaterialTheme.shapes.medium,
                        color = if (checked) colors.secondaryContainer else colors.surfaceContainerLow
                    ) {
                        CheckboxRow(
                            checked = checked,
                            onCheckedChange = { enabled ->
                                selected = ArrayList(if (enabled) selected + tag else selected - tag)
                            },
                            testTag = "first_language_choice_$tag",
                            modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 12.dp)
                        ) {
                            Text(contentLanguageLabel(tag), style = type.bodyLarge)
                        }
                    }
                }
                if (selected.isEmpty()) {
                    Text(stringResource(R.string.first_language_choice_hint), color = colors.error)
                }
            }
            Button(
                modifier = Modifier.padding(vertical = 16.dp).fillMaxWidth().heightIn(min = 54.dp),
                enabled = selected.isNotEmpty(),
                onClick = {
                    // An unrestricted catalogue includes languages discovered by future syncs.
                    onDone(if (selected.size == languages.size) emptySet() else selected.toSet())
                }
            ) {
                Text(stringResource(R.string.first_language_choice_done))
            }
        }
    }
}
