package com.slukhayka.audiobooks.ui.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkTabHeader
import com.slukhayka.audiobooks.ui.theme.PaperInkThemedContent
import com.slukhayka.audiobooks.ui.theme.horizonBackground

/** #1235 — below this header width the title gets its own full-width line. */
val NarrowIndexHeaderMaxWidth = 280.dp

/**
 * spec-28 (#202) — the shared pushed-index-screen chrome: one Scaffold with
 * the ONE pushed header of the direction (title, visible back, optional
 * actions, honest count subtitle) that every catalogue index screen («Серії»,
 * «Колекції», «Автори», «Люди», «Рейтинг медіатеки», a person's books, a
 * series page, a shared book list) reuses. Only the chrome is shared — the
 * CONTENT stays per-screen and is handed in as the [content] slot with the
 * scaffold's padding already applied.
 *
 * F10 of the 2026-10-28 device audit: these destinations were the last legacy
 * Material 3 `TopAppBar`s — 21 sp system font over the legacy ground — one tap
 * from a «Папір і голос» root. They now sit in the paper theme (so the bodies
 * read the paper palette; their own type/layout migration stays a separate
 * step) and draw [PaperInkTabHeader] with a large title when space allows.
 * Narrow panes, short windows and large text use the compact header. The subtitle rides the header under the
 * title (v1.4 E6 / R10, ADR-0014 — rendered only when a real count exists).
 *
 * #1235 — a wide window's list pane is 192–208 dp, and the small TopAppBar
 * spent 96 dp of that on the back arrow and one action before the title began.
 * The person page's name is the reason #1235 names the header explicitly, but
 * the rule is the header's: under [NarrowIndexHeaderMaxWidth] the back arrow
 * and actions take their own row and the title (two lines, then ellipsis) keeps
 * the pane's full width. The tags, heading semantics and focus requester are
 * identical in both layouts; only the geometry changes.
 */
@Composable
fun IndexScreenScaffold(
    title: String,
    onBackClick: () -> Unit,
    actions: @Composable () -> Unit = {},
    // v1.4 E6 (ADR-0033): the screen's honest count lives under the title
    // (R10 — the counter rides the canonical header, never a free-standing
    // list row).
    subtitle: String? = null,
    content: @Composable (PaddingValues) -> Unit
) {
    val headingFocusRequester = remember { FocusRequester() }
    LaunchedEffect(title) {
        withFrameNanos { }
        headingFocusRequester.requestFocus()
    }
    val backDescription = stringResource(R.string.secondary_action_back)

    // The theme seam of the migration: the scaffold's own body (and every
    // shared component it hosts) reads the paper palette, exactly as the
    // settings subtree does, while the un-migrated screens around it stay
    // legacy. PaperInkThemedContent follows the OUTER ground, so this screen is
    // paper in a light app and ink in a dark one.
    PaperInkThemedContent {
        Scaffold(
            modifier = Modifier
                .horizonBackground()
                .testTag("secondary_screen_pane")
                .accessibilityPane(title),
            topBar = {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val narrow = maxWidth < NarrowIndexHeaderMaxWidth
                    val roomy = !narrow && maxHeight >= 560.dp &&
                        androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.3f
                    PaperInkTabHeader(
                        title = title,
                        // In the expanded header the back button replaces the wordmark.
                        compact = !roomy,
                        showBrandMark = roomy,
                        subtitle = subtitle,
                        showSubtitleInCompact = true,
                        subtitleTestTag = "secondary_screen_subtitle",
                        onBackClick = onBackClick,
                        backContentDescription = backDescription,
                        backTestTag = "secondary_screen_back",
                        actions = { actions() },
                        headingTestTag = "secondary_screen_heading",
                        returnFocusRequester = headingFocusRequester,
                        // Wide: the header grows with its title instead of
                        // clipping it at 200 % / 320 dp (three lines). Narrow:
                        // the #1235 pane contract keeps two lines and the
                        // pane's full width.
                        maxTitleLines = if (narrow) 2 else 3,
                        narrow = narrow,
                    )
                }
            },
            containerColor = Color.Transparent,
            contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
        ) { padding ->
            content(padding)
        }
    }
}
