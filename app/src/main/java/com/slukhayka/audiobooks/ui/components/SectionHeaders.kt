package com.slukhayka.audiobooks.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.theme.AppDimens

/**
 * v1.4 C1 (ADR-0033) — the canonical two-level section header; the only
 * section-heading composable in the app. The a11y heading contract rides on
 * the title itself, so TalkBack navigation by headings survives every
 * migration (ADR-0018).
 *
 * - [AppSectionHeader] `SectionHeaderLevel.GROUP` — top-level feed groups
 *   («Для вас», «Відкрити нове»): headlineSmall bold, sentence case.
 * - [AppSectionHeader] `SectionHeaderLevel.SECTION` — shelves, rails and
 *   blocks: titleSmall bold, sentence case (the forced caps died in #885),
 *   optionally with a [count] subtitle
 *   (R10: «12 книг у жанрі» — the counter lives in the header, never as a
 *   free-standing row) and/or an [action] slot (a 48 dp control; the
 *   Listen blocks used one for their ⋮ menu until v1.4 E1 replaced the
 *   menus with the shelf-management sheet).
 *
 * The [subtitle] slot carries a small secondary line under the title (the
 * Listen block reason, «чому це тут»); [count] and [subtitle] are mutually
 * exclusive in practice — a header shows one secondary line.
 *
 * Each title also carries [SectionHeaderTags.of] as a test tag, so a surface
 * can be proven free of ad-hoc headings (#562) and each level can be pinned
 * by name.
 */
enum class SectionHeaderLevel { GROUP, SECTION }

/**
 * Stable test seam for the canonical header: every title carries the tag of
 * its own [SectionHeaderLevel] right next to the [heading] semantics. A
 * surface test can therefore prove «no ad-hoc headers left» by requiring
 * every heading on the surface to carry one of these tags (#562 AC), and a
 * component pin can address each level by name.
 */
object SectionHeaderTags {
    const val GROUP = "app_section_header_group"
    const val SECTION = "app_section_header_section"

    fun of(level: SectionHeaderLevel): String = when (level) {
        SectionHeaderLevel.GROUP -> GROUP
        SectionHeaderLevel.SECTION -> SECTION
    }
}

@Composable
fun AppSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    level: SectionHeaderLevel = SectionHeaderLevel.SECTION,
    count: String? = null,
    subtitle: String? = null,
    horizontalPadding: Dp = AppDimens.PageSides,
    topPadding: Dp = if (com.slukhayka.audiobooks.ui.theme.LocalPaperInkDesign.current)
        com.slukhayka.audiobooks.ui.theme.PaperInkDimens.SpaceSection else AppDimens.SpaceLg,
    action: (@Composable RowScope.() -> Unit)? = null
) {
    // #885 (wave 2) — each level gets ITS OWN style. Before this, GROUP and the
    // screen title shared `headlineSmall`; the prototype sizes them far apart
    // (a screen title at 32 px, a shelf heading at 20 px), so one of the two
    // was always wrong. The SECTION level also carried +1 sp tracking, while
    // the prototype tightens (−0.5 px) — expressive headings read as one
    // phrase, not as letters standing apart.
    val newDesign = com.slukhayka.audiobooks.ui.theme.LocalPaperInkDesign.current
    val titleStyle = if (newDesign) {
        // The direction's one section role: the ladder's second step, 21/26
        // Onest Bold, sentence case.
        com.slukhayka.audiobooks.ui.theme.PaperInkType.Heading.Section
    } else {
        when (level) {
            SectionHeaderLevel.GROUP -> com.slukhayka.audiobooks.ui.theme.SectionGroupTitleStyle
            SectionHeaderLevel.SECTION -> MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.Bold
            )
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = horizontalPadding,
                end = horizontalPadding,
                top = topPadding,
                bottom = AppDimens.SpaceSm,
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                // #885 — the prototype writes section titles as a sentence, not
                // as shouted caps («Читаю та слухаю зараз»), so the shared header
                // stops forcing upper case on every screen at once.
                text = title,
                style = titleStyle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .testTag(SectionHeaderTags.of(level))
                    .semantics { heading() }
            )
            val secondary = count ?: subtitle
            if (secondary != null) {
                Text(
                    text = secondary,
                    style = if (newDesign) {
                        com.slukhayka.audiobooks.ui.theme.PaperInkType.Micro
                    } else {
                        MaterialTheme.typography.labelMedium
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (action != null) action()
    }
}

/**
 * Convenience overload for the old `AppSectionHeader(title, action)` call
 * shape (the wayfinder-era section header). Rendered at the SECTION level.
 */
@Composable
fun AppSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: (@Composable RowScope.() -> Unit)? = null
) {
    AppSectionHeader(
        title = title,
        modifier = modifier,
        level = SectionHeaderLevel.SECTION,
        action = action
    )
}
