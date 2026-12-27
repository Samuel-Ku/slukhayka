package com.slukhayka.audiobooks.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.theme.AppDimens
import com.slukhayka.audiobooks.ui.theme.PaperInkType
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens

/**
 * ADR-0018 — the canonical NAVIGATION chip: a filled pill with NO outline
 * that moves the user to another screen, as opposed to the outlined
 * `FilterChip` which filters the current list. The form difference IS the
 * signal (design guide §5.2): filled = «перейти», outlined = «фільтрувати»,
 * even when the labels match — «Роман» can legitimately be both a
 * NavigationChip (open the genre) and a FilterChip (narrow the feed).
 *
 * spec-28 (#198): the Огляд nav row (Рейтинг / Виконавці / Автори / Серії /
 * Колекції) and the «Жанри» row navigate → they use this chip, never a
 * filter-shaped chip.
 */
@Composable
fun NavigationChip(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val paperInk = com.slukhayka.audiobooks.ui.theme.LocalPaperInkDesign.current
    if (paperInk) {
        // Keep a full touch target and let the pill grow with accessibility text.
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(percent = 50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = modifier
                .heightIn(min = PaperInkDimens.TouchTarget)
                .testTag("navigation_chip_$title")
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = title,
                    style = PaperInkType.Meta,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    } else {
        // Un-migrated screens keep the legacy chip until their own step.
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(AppDimens.RadiusCardLg),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = modifier.testTag("navigation_chip_$title")
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}
