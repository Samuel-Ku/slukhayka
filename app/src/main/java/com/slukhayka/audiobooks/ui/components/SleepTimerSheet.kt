package com.slukhayka.audiobooks.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.slukhayka.audiobooks.ui.theme.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerSheet(
    currentTimerMinutes: Int,
    isEndOfChapter: Boolean = false,
    remainingSeconds: Int = 0,
    onSelectTimer: (Int) -> Unit,
    onExtendTimer: () -> Unit = {},
    onDismiss: () -> Unit
) {
    // v1.4 (ADR-0033): the option labels ride resources, not code.
    val options = listOf(
        0 to stringResource(R.string.timer_off),
        -1 to stringResource(R.string.timer_until_chapter_end),
        5 to stringResource(R.string.timer_minutes, 5),
        15 to stringResource(R.string.timer_minutes, 15),
        30 to stringResource(R.string.timer_minutes, 30),
        45 to stringResource(R.string.timer_minutes, 45),
        60 to stringResource(R.string.timer_minutes, 60),
        90 to stringResource(R.string.timer_minutes, 90)
    )
    val headingFocusRequester = remember { FocusRequester() }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val paneTitle = stringResource(R.string.a11y_timer_pane)
    val closeDescription = stringResource(R.string.a11y_timer_close)
    val extendDescription = stringResource(R.string.a11y_timer_extend)
    val activeLabel = stringResource(R.string.timer_active)
    val chapterEndCountdown = stringResource(R.string.timer_until_chapter_end_countdown, remainingSeconds / 60, remainingSeconds % 60)
    val remainingCountdown = stringResource(R.string.timer_remaining_countdown, remainingSeconds / 60, remainingSeconds % 60)
    val currentMode = options.firstOrNull { it.first == currentTimerMinutes }?.second
        ?: if (remainingSeconds > 0) activeLabel else options.first().second

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        modifier = Modifier
            .accessibilityPane(paneTitle)
            .testTag("sleep_timer_sheet")
    ) {
        LaunchedEffect(headingFocusRequester) {
            withFrameNanos { }
            headingFocusRequester.requestFocus()
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = PaperInkIcons.Moon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(PaperInkIconSizes.Transport)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = paneTitle,
                        style = PaperInkType.SectionTitle,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .focusRequester(headingFocusRequester)
                            .focusable()
                            .semantics {
                                heading()
                                stateDescription = currentMode
                            }
                            .testTag("sleep_timer_heading")
                    )
                    if (remainingSeconds > 0) {
                        Text(
                            text = if (isEndOfChapter) chapterEndCountdown else remainingCountdown,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .testTag("sleep_timer_countdown")
                                .clearAndSetSemantics { hideFromAccessibility() }
                        )
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                    Icon(PaperInkIcons.Close, contentDescription = closeDescription)
                }
            }

            Spacer(modifier = Modifier.height(AppDimens.SpaceLg))
            Column(
                modifier = Modifier.fillMaxWidth().selectableGroup().testTag("sleep_timer_options"),
                verticalArrangement = Arrangement.spacedBy(AppDimens.SpaceSm)
            ) {
                val presets = options.filter { it.first > 0 }
                val columns = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) 2 else 3
                val rows = presets.chunked(columns) + options.filter { it.first <= 0 }.map { listOf(it) }
                rows.forEach { choices ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AppDimens.SpaceSm),
                    ) {
                        choices.forEach { (mins, label) ->
                            val isSelected = currentTimerMinutes == mins
                            val palette = MaterialTheme.colorScheme
                            val surface = if (isSelected) palette.primaryContainer else palette.surfaceContainerHigh
                            val ink = if (isSelected) palette.onPrimaryContainer else palette.onSurface
                            Row(
                                modifier = Modifier.weight(1f)
                                    .heightIn(min = PaperInkDimens.TouchTarget)
                                    .clip(RoundedCornerShape(PaperInkDimens.RadiusLarge))
                                    .background(surface)
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = {
                                            onSelectTimer(mins)
                                            onDismiss()
                                        }
                                    )
                                    .semantics { contentDescription = label }
                                    .padding(horizontal = AppDimens.SpaceSm, vertical = AppDimens.SpaceSm)
                                    .testTag("sleep_timer_option_$mins"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null,
                                    modifier = Modifier.testTag("sleep_timer_radio_$mins")
                                        .clearAndSetSemantics { hideFromAccessibility() },
                                    colors = RadioButtonDefaults.colors(selectedColor = ink, unselectedColor = ink)
                                )
                                Spacer(Modifier.width(AppDimens.SpaceXs))
                                Text(
                                    text = if (mins > 0) stringResource(R.string.player_timer_minutes_value, mins) else label,
                                    style = PaperInkType.Label,
                                    color = ink,
                                    modifier = Modifier.clearAndSetSemantics { hideFromAccessibility() },
                                )
                            }
                        }
                    }
                }
            }

            if (remainingSeconds > 0) {
                Button(
                    onClick = onExtendTimer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = extendDescription }
                        .testTag("extend_sleep_timer_button")
                ) {
                    Text(extendDescription, modifier = Modifier.clearAndSetSemantics { })
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
