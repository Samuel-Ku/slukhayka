package com.slukhayka.audiobooks.ui.components.paperink

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalWindowInfo
import com.slukhayka.audiobooks.ui.theme.LocalHorizonGlass
import com.slukhayka.audiobooks.ui.theme.isPaperInkInkTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.icons.PaperInkIcon
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens
import androidx.compose.ui.res.stringResource
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.ui.theme.PaperInkType

/** Labelled continuation action used by the library resume card. */
@Composable
fun PaperInkResumeAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = PaperInkDimens.PrimaryButtonHeight),
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.onBackground,
            contentColor = MaterialTheme.colorScheme.background,
        ),
    ) {
        Icon(
            imageVector = if (isPlaying) PaperInkIcons.Pause else PaperInkIcons.Play,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.background,
            modifier = Modifier.size(PaperInkIconSizes.Chrome),
        )
        Spacer(modifier = Modifier.width(PaperInkDimens.SpaceSm))
        Text(
            text = text,
            style = PaperInkType.Label,
            color = MaterialTheme.colorScheme.background,
        )
    }
}

/** The root-tab title: 34/36 Onest ExtraBold, the one loud line on a screen. */
@Composable
fun PaperInkScreenTitle(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = PaperInkType.ScreenTitle,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    )
}

/**
 * The shelf/block heading of the direction: 21/26 Onest Bold on the paper ground
 * with an optional quiet action on the right. No all-caps, no tracking games.
 *
 * Horizontal page inset is the CALLER's: the heading carries none of its own, so
 * it can line up with whatever it heads (a shelf owns its inset through
 * `contentPadding`). A caller that forgets it renders text at x=0 — see #1615.
 */
@Composable
fun PaperInkSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = PaperInkType.SectionTitle,
                color = MaterialTheme.colorScheme.onSurface,
                // ADR-0033 / spec-44 T2 — the canonical section title is the
                // heading, so TalkBack's heading navigation stops on every
                // shelf; subtitle and action stay ordinary text.
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = PaperInkType.Micro,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (action != null && onActionClick != null) {
            Text(
                text = action,
                style = PaperInkType.Label,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(PaperInkDimens.RadiusMicro))
                    .clickable(onClick = onActionClick)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * The semantic progress line. One component per meaning:
 * a shelf/hero bar is 3 dp and never has a thumb (it is not a slider).
 */
@Composable
fun PaperInkProgress(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = PaperInkDimens.ShelfProgressLine,
    color: Color = MaterialTheme.colorScheme.tertiary,
) {
    val clamped = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f) },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(clamped)
                .fillMaxHeight()
                .background(color),
        )
    }
}

/**
 * The listening hero shares its ground with the page. A large font moves
 * the identity under a thumbnail to leave the full line available.
 *
 * [onClick] makes the whole card open the book; [playContentDescription] carries
 * the contextual "resume THIS book" name for a screen reader.
 */
@Composable
fun PaperInkHeroCard(
    title: String,
    author: String,
    narrator: String,
    chapterLabel: String,
    remainingLabel: String,
    progress: Float?,
    onPlayClick: () -> Unit,
    modifier: Modifier = Modifier,
    eyebrow: String = "Продовжити",
    progressLabel: String? = null,
    shortProgressLabel: String? = null,
    progressDescription: String? = null,
    onClick: (() -> Unit)? = null,
    playContentDescription: String? = null,
    cardContentDescription: String? = null,
    eyebrowHeading: Boolean = false,
    artworkAccent: Color? = null,
    isPlaying: Boolean = false,
    /**
     * Real artwork for the cover slot, or null for the paper letter placeholder.
     *
     * F29 of the 2026-10-28 device audit: the «Продовжити слухати» hero — the
     * main card of the app — drew a letter tile while the same Work had real
     * art on every other surface. The primitive stays typography-agnostic: the
     * caller owns image loading/resolution and this card owns the slot, its
     * size and radius. At large font sizes the cover shrinks to a row thumbnail.
     */
    cover: (@Composable () -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics {
                if (cardContentDescription != null) contentDescription = cardContentDescription
                if (progressDescription != null) stateDescription = progressDescription
            },
    ) {
        val fontScale = LocalDensity.current.fontScale
        val windowHeight = LocalWindowInfo.current.containerSize.height
        val screenHeight = with(LocalDensity.current) { windowHeight.toDp() }
        // The card may sit inside a scrolling shelf or a height-constrained pane.
        // On short windows reserve room for metadata and the full resume target.
        val compactHeight = maxHeight < 560.dp || (screenHeight > 0.dp && screenHeight < 560.dp)
        val stacked = fontScale >= 1.5f || maxWidth < 274.dp || compactHeight
        val titleStyle = PaperInkType.BookTitlePlayer.copy(
            fontSize = if (stacked) 28.sp else 34.sp,
            lineHeight = if (stacked) 32.sp else 39.sp,
            lineBreak = LineBreak.Heading,
        )
        val coverWidth = if (stacked) 40.dp else {
            val titleLayout = rememberTextMeasurer().measure(
                text = title,
                style = titleStyle,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                constraints = Constraints(maxWidth = constraints.maxWidth),
            )
            // Reclaim each extra title line from the 2:3 artwork.
            val extraHeight = with(LocalDensity.current) {
                (titleLayout.size.height - titleLayout.getLineBottom(0)).toDp()
            }
            val fullWidth = minOf(maxWidth * .56f, (screenHeight * .245f).coerceAtLeast(92.dp), 224.dp)
            (fullWidth - extraHeight * (2f / 3f)).coerceAtLeast(40.dp)
        }
        val glow = artworkAccent ?: horizonCoverAccent(title)
        val glowAlpha = if (isPaperInkInkTheme()) .66f else .24f
        val glass = LocalHorizonGlass.current
        Column(Modifier.fillMaxWidth()) {
            if (!stacked) {
                Box(
                    modifier = Modifier.fillMaxWidth().drawWithCache {
                        val radius = (size.height * .8f).coerceAtLeast(1f)
                        val wash = Brush.radialGradient(
                            colors = listOf(glow.copy(alpha = glowAlpha), glow.copy(alpha = 0f)),
                            center = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f),
                            radius = radius,
                        )
                        onDrawBehind {
                            if (glass) drawCircle(wash, radius)
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    HeroCoverSlot(cover, title, coverWidth)
                }
                Spacer(Modifier.height(24.dp))
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HeroCoverSlot(cover, title, coverWidth)
                    Text(
                        text = eyebrow,
                        style = PaperInkType.Label,
                        color = colorScheme.primary,
                        modifier = if (eyebrowHeading) Modifier.semantics { heading() } else Modifier,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
            Text(
                text = title,
                style = titleStyle,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = colorScheme.onSurface,
                modifier = if (!stacked && eyebrowHeading) Modifier.semantics { heading() } else Modifier,
            )
            if (author.isNotBlank()) {
                Spacer(Modifier.height(if (stacked) 4.dp else 8.dp))
                Text(
                    text = author,
                    style = if (stacked) PaperInkType.Meta else PaperInkType.Body,
                    color = colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (narrator.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = narrator,
                    style = if (stacked) PaperInkType.Micro else PaperInkType.Meta,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("hero_narrator"),
                )
            }
            Spacer(Modifier.height(if (stacked) 4.dp else 20.dp))
            if (!stacked && shortProgressLabel != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = chapterLabel,
                        style = PaperInkType.Meta,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).testTag("hero_chapter"),
                    )
                    Text(shortProgressLabel, style = PaperInkType.Tab, color = colorScheme.onSurface)
                }
            } else {
                if (progressLabel != null) {
                    Text(text = progressLabel, style = PaperInkType.Label, color = colorScheme.onSurface)
                }
                Text(
                    text = chapterLabel,
                    style = PaperInkType.Meta,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("hero_chapter"),
                )
            }
            if (progress != null) {
                Spacer(Modifier.height(8.dp))
                PaperInkProgress(progress, height = 4.dp, color = colorScheme.primary)
            }
            if (remainingLabel.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(text = remainingLabel, style = PaperInkType.Meta, color = colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(if (stacked) 8.dp else 16.dp))
            PaperInkResumeAction(
                text = stringResource(if (isPlaying) R.string.book_detail_play_pause else R.string.lib_continue_label),
                isPlaying = isPlaying,
                onClick = onPlayClick,
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .testTag("hero_play")
                    .semantics {
                        if (playContentDescription != null) contentDescription = playContentDescription
                    },
            )
        }
    }
}

/** F29/#1675 — the hero's cover slot, shared by both text-size layouts. */
@Composable
private fun HeroCoverSlot(cover: (@Composable () -> Unit)?, title: String, width: Dp) {
    val size = Modifier.width(width).aspectRatio(2f / 3f)
    PaperInkCover(
        title = title,
        modifier = size.testTag(if (cover == null) "hero_cover_placeholder" else "hero_cover_art")
            .clearAndSetSemantics { },
        radius = 12.dp,
        content = cover,
    )
}

/**
 * A shelf poster: 132×198 cover, UI-sans title (the serif is reserved for the
 * display sizes), 3 dp progress, and a solid "playing" pill — never a
 * translucent badge over artwork.
 *
 * The optional dismiss slot is a 32 dp visual inside the 48 dp interactive
 * floor (#1703); [dismissTestTag] names both nodes, following the legacy
 * `PosterCard` convention (`not_interested_<id>` / `..._visual_<id>`).
 */
@Composable
fun PaperInkPosterCard(
    title: String,
    author: String,
    meta: String,
    modifier: Modifier = Modifier,
    /**
     * Real artwork for the 132×198 cover slot, or null for the paper letter
     * placeholder. Unslop audit 2026-11-01 (U16): the shelf used to draw the
     * letter while the same Work had art in the library, on the book page and in
     * the mini player — the card simply had no cover parameter. The fallback
     * branch stays byte-identical for Works that really have no art.
     */
    cover: (@Composable () -> Unit)? = null,
    progress: Float? = null,
    nowPlaying: Boolean = false,
    onClick: (() -> Unit)? = null,
    onNotInterested: (() -> Unit)? = null,
    dismissContentDescription: String? = null,
    dismissTestTag: String? = null,
    stateDescription: String? = null,
    testTag: String? = null,
    progressTestTag: String? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .width(PaperInkDimens.CoverShelfWidth)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .then(
                if (stateDescription != null) {
                    Modifier.semantics { this.stateDescription = stateDescription }
                } else {
                    Modifier
                },
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Box(
            modifier = Modifier
                .width(PaperInkDimens.CoverShelfWidth)
                .height(PaperInkDimens.CoverShelfHeight),
        ) {
            // Unslop U16: the art rides PaperInkCover's own `content` slot
            // instead of replacing the frame — that slot exists precisely so a
            // screen can swap in the Coil image without changing the layout. The
            // art therefore inherits the frame's shadow, gradient ground, 1 dp
            // border and 16 dp radius, so a mixed shelf cannot read as two
            // different materials.
            PaperInkCover(
                title = title,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(if (cover != null) "shelf_cover_art" else "shelf_cover_placeholder")
                    .clearAndSetSemantics { },
                radius = 7.dp,
                content = cover,
            )
            if (nowPlaying) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(colorScheme.tertiaryContainer)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // The five-bar wave at 16 dp: below that the bars merge,
                    // and this is a state mark, not the wordmark.
                    PaperInkIcon(
                        imageVector = PaperInkIcons.Wave,
                        contentDescription = null,
                        size = PaperInkIconSizes.CompactDisclosure,
                        tint = colorScheme.onTertiaryContainer,
                    )
                    Text(text = "слухаєш", style = PaperInkType.Micro, color = colorScheme.onTertiaryContainer)
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = title,
            style = PaperInkType.RowTitle,
            color = colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = author,
            style = PaperInkType.Meta,
            color = colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (meta.isNotBlank()) Spacer(modifier = Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = meta,
                style = PaperInkType.Micro,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onNotInterested != null) {
                // #1703 — the dismissed action stays OFF the artwork (the
                // reference design has no «×» over the cover), but it remains
                // a real visible target with its contextual name. The quiet
                // 32 dp disc is only the VISUAL: the interactive zone is the
                // 48 dp floor (ADR-0044 / spec §7), exactly as the legacy
                // `PosterCard` kept it (#372). A 32 dp target made a miss
                // destructive until the undo snackbar learned to repair it.
                Box(
                    modifier = Modifier
                        .size(PaperInkDimens.TouchTarget)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onNotInterested)
                        .then(
                            if (dismissTestTag != null) {
                                Modifier.testTag(dismissTestTag)
                            } else {
                                Modifier
                            },
                        )
                        .then(
                            if (dismissContentDescription != null) {
                                Modifier.semantics { contentDescription = dismissContentDescription }
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .then(
                                if (dismissTestTag != null) {
                                    // Mirrors the #372 contract: the visible
                                    // disc stays `not_interested_visual_<id>`.
                                    Modifier.testTag(
                                        dismissTestTag.replaceFirst(
                                            "not_interested_",
                                            "not_interested_visual_",
                                        ),
                                    )
                                } else {
                                    Modifier
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        PaperInkIcon(
                            imageVector = PaperInkIcons.Close,
                            contentDescription = null,
                            size = PaperInkIconSizes.Inline,
                            tint = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (progress != null && progress > 0f) {
            Spacer(modifier = Modifier.height(8.dp))
            PaperInkProgress(
                progress = progress,
                modifier = if (progressTestTag != null) Modifier.testTag(progressTestTag) else Modifier,
            )
        }
    }
}

/**
 * A library row on paper, 112 dp: cover back as the anchor, one metadata split,
 * progress 3 dp and the source as a micro label on the right — no stacked
 * cards, no "×" over the art.
 */
@Composable
fun PaperInkBookRow(
    title: String,
    author: String,
    series: String,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    remainingLabel: String? = null,
    sourceLabel: String? = null,
    showDivider: Boolean = true,
    onClick: (() -> Unit)? = null,
    onPlayClick: (() -> Unit)? = null,
    playContentDescription: String? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    // The click belongs to the WHOLE row: the caller's testTag lands on the
    // same node, so the merged text (title, author, chapter) is announced and
    // findable, exactly as the old Card did.
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        if (showDivider) {
            HorizontalDivider(color = colorScheme.outlineVariant)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = PaperInkDimens.BookRowHeight)
                .padding(vertical = 12.dp),
        ) {
            PaperInkCoverFlat(
                title = title,
                modifier = Modifier
                    .width(PaperInkDimens.CoverRowWidth)
                    .height(PaperInkDimens.CoverRowHeight)
                    .clearAndSetSemantics { },
                radius = PaperInkDimens.RadiusSmall,
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = PaperInkType.RowTitle,
                    color = colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = author,
                    style = PaperInkType.Meta,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = series,
                    style = PaperInkType.Micro,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (progress != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    PaperInkProgress(progress = progress)
                }
                if (remainingLabel != null || sourceLabel != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = remainingLabel.orEmpty(),
                            style = PaperInkType.Timer,
                            color = colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (sourceLabel != null) {
                            Text(text = sourceLabel, style = PaperInkType.Micro, color = colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (onPlayClick != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(PaperInkDimens.TouchTarget)
                        .clip(CircleShape)
                        .background(colorScheme.primaryContainer)
                        .clickable(onClick = onPlayClick)
                        .then(
                            if (playContentDescription != null) {
                                Modifier.semantics { contentDescription = playContentDescription }
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    PaperInkIcon(
                        imageVector = PaperInkIcons.Play,
                        contentDescription = null,
                        size = PaperInkIconSizes.Inline,
                        tint = colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}
