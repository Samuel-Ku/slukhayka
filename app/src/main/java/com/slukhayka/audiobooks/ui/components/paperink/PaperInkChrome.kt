package com.slukhayka.audiobooks.ui.components.paperink

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import com.slukhayka.audiobooks.ui.theme.horizonPanel
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.icons.PaperInkIcon
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens
import com.slukhayka.audiobooks.ui.theme.PaperInkType

internal val LocalJoinedDock = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
internal fun ListeningDock(
    joined: Boolean,
    backdrop: DockBackdrop? = null,
    content: @Composable () -> Unit,
) {
    androidx.compose.runtime.CompositionLocalProvider(
        LocalJoinedDock provides joined,
        LocalDockBackdrop provides backdrop,
    ) {
        if (joined) {
            DockGlass(
                Modifier.fillMaxWidth().navigationBarsPadding()
                    .padding(start = PaperInkDimens.SpacePage, end = PaperInkDimens.SpacePage, bottom = 8.dp),
                radiusDp = 32,
            ) { Column { content() } }
        } else {
            content()
        }
    }
}

/**
 * The chapter line sits below the book summary. Play reports the same progress
 * to TalkBack. Listen and book details already have their own playback actions.
 */
@Composable
fun PaperInkMiniPlayerBar(
    title: String,
    meta: String,
    progress: Float,
    isPlaying: Boolean,
    onPlayPauseClick: () -> Unit,
    playContentDescription: String,
    modifier: Modifier = Modifier,
    // The screen supplies the real artwork; null falls back to the paper cover.
    cover: (@Composable () -> Unit)? = null,
    onBarClick: (() -> Unit)? = null,
    summaryStateDescription: String? = null,
    // TalkBack cannot swipe: the close action rides the summary node.
    closeActionDescription: String? = null,
    onCloseAction: (() -> Unit)? = null,
    offline: Boolean = false,
    titleTestTag: String? = null,
    summaryTestTag: String? = null,
    playTestTag: String? = null,
    onRewind: (() -> Unit)? = null,
    rewindDescription: String? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val metaColor = if (LocalJoinedDock.current && LocalDockBackdrop.current != null) {
        colorScheme.onSurface
    } else colorScheme.onSurfaceVariant
    val clampedProgress = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier.fillMaxWidth().heightIn(min = PaperInkDimens.MiniPlayerHeight)
            .then(if (LocalJoinedDock.current) Modifier else Modifier.horizonPanel(RoundedCornerShape(20.dp))),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(
                horizontal = PaperInkDimens.SpaceMd, vertical = PaperInkDimens.SpaceSm,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (cover != null) {
                cover()
            } else {
                PaperInkCoverFlat(
                    title = title,
                    modifier = Modifier
                        .width(48.dp)
                        .height(48.dp)
                        .clearAndSetSemantics { },
                    radius = PaperInkDimens.RadiusSmall,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Box(Modifier.weight(1f)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth().heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(PaperInkDimens.RadiusMicro))
                        .then(if (onBarClick != null) Modifier.clickable(onClick = onBarClick) else Modifier)
                        .then(if (summaryTestTag != null) Modifier.testTag(summaryTestTag) else Modifier)
                        .then(
                            if (summaryStateDescription != null || onCloseAction != null) {
                                Modifier.semantics {
                                    if (summaryStateDescription != null) stateDescription = summaryStateDescription
                                    if (closeActionDescription != null && onCloseAction != null) {
                                        customActions = listOf(
                                            CustomAccessibilityAction(closeActionDescription) {
                                                onCloseAction()
                                                true
                                            },
                                        )
                                    }
                                }
                            } else {
                                Modifier
                            },
                        )
                        .padding(top = 2.dp, bottom = 8.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = title,
                            style = PaperInkType.MiniTitle,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier,
                        )
                        if (offline) {
                            Spacer(modifier = Modifier.width(6.dp))
                            // 16 dp is the audit's floor for a readable state
                            // mark: the tray-with-check is a state beside the title,
                            // not a target, and the offline state has its own a11y
                            // string.
                            PaperInkIcon(
                                imageVector = PaperInkIcons.Downloaded,
                                contentDescription = null,
                                size = PaperInkIconSizes.CompactDisclosure,
                                tint = colorScheme.primary,
                            )
                        }
                    }
                    Text(
                        text = meta,
                        modifier = Modifier.padding(top = 2.dp),
                        style = PaperInkType.Label,
                        color = metaColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                LinearProgressIndicator(
                    progress = { clampedProgress },
                    modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp)
                        .testTag("mini_player_progress").clearAndSetSemantics {},
                    color = colorScheme.tertiary,
                    trackColor = colorScheme.outlineVariant,
                    drawStopIndicator = {},
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (onRewind != null) {
                Box(
                    modifier = Modifier.size(48.dp).clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onRewind)
                        .testTag("mini_player_rewind"),
                    contentAlignment = Alignment.Center,
                ) {
                    PaperInkIcon(PaperInkIcons.Rew15, contentDescription = rewindDescription,
                        size = com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes.Chrome, tint = colorScheme.onSurface)
                }
            }
            val progressPercent = (clampedProgress * 100).toInt()
            val progressDescription = stringResource(R.string.listen_progress_percent, progressPercent)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colorScheme.onSurface)
                    .clickable(role = Role.Button, onClick = onPlayPauseClick)
                    .then(if (playTestTag != null) Modifier.testTag(playTestTag) else Modifier)
                    .semantics {
                        contentDescription = playContentDescription
                        stateDescription = progressDescription
                        progressBarRangeInfo = ProgressBarRangeInfo(clampedProgress, 0f..1f)
                    },
                contentAlignment = Alignment.Center,
            ) {
                PaperInkIcon(
                    imageVector = if (isPlaying) PaperInkIcons.Pause else PaperInkIcons.Play,
                    contentDescription = null,
                    // The prototype's `.mp-play svg` measured 21 dp; keep that
                    // geometry inside the 48 dp target.
                    size = PaperInkIconSizes.MiniTransport,
                    tint = colorScheme.surface,
                )
            }
        }
    }
}

/** One tab of [PaperInkNavigationBar]. */
@Immutable
data class PaperInkNavItem(
    val label: String,
    val icon: ImageVector,
    val testTag: String? = null,
)

/**
 * The 4-tab navigation of the direction (ADR-0049 keeps every shipped tab):
 * icon 23 dp inside a 50×30 tonal pill, label always visible at 11 sp.
 * 86 dp total with the system gesture inset lives in [PaperInkDimens]; this
 * component is the visible 64 dp row and the screen adds its own inset padding.
 */
@Composable
fun PaperInkNavigationBar(
    items: List<PaperInkNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val glassBackdrop = LocalDockBackdrop.current != null
    if (LocalJoinedDock.current) {
        androidx.compose.material3.HorizontalDivider(
            modifier = Modifier.padding(horizontal = PaperInkDimens.SpaceLg),
            color = colorScheme.onSurface.copy(alpha = 0.12f),
        )
    }
    val perRow = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) {
        2
    } else {
        items.size
    }
    val tabs: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth().padding(4.dp).heightIn(min = 56.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            items.withIndex().chunked(perRow).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    row.forEach { (index, item) ->
                        val selected = index == selectedIndex
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (selected) colorScheme.primary.copy(alpha = .15f) else Color.Transparent)
                                .selectable(
                                    selected = selected,
                                    role = Role.Tab,
                                    onClick = { onSelect(index) },
                                )
                                .then(if (item.testTag != null) Modifier.testTag(item.testTag) else Modifier)
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(50.dp)
                                    .height(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = null,
                                    tint = if (selected) colorScheme.primary else colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(PaperInkIconSizes.Navigation),
                                )
                            }
                            // F13 — the label follows the reader's text size. The
                            // old 1.3× cap clipped the scale itself, which §7 of
                            // the direction forbids; the two-row layout above
                            // (now from >1.3×) is what makes 200 % fit.
                            Text(
                                text = item.label,
                                style = PaperInkType.Label,
                                color = when {
                                    glassBackdrop -> colorScheme.onSurface
                                    selected -> colorScheme.primary
                                    else -> colorScheme.onSurfaceVariant
                                },
                                maxLines = 2,
                                textAlign = TextAlign.Center,
                                modifier = if (item.testTag != null) {
                                    Modifier.testTag("${item.testTag}_label")
                                } else {
                                    Modifier
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    if (LocalJoinedDock.current) {
        Box(modifier.fillMaxWidth()) { tabs() }
    } else {
        DockGlass(
            modifier.fillMaxWidth()
                .padding(start = PaperInkDimens.SpacePage, end = PaperInkDimens.SpacePage, bottom = 8.dp),
            radiusDp = if (perRow == items.size) 30 else 26,
        ) { tabs() }
    }
}
