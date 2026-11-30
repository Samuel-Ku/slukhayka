package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.facets.orderContentLanguages
import com.slukhayka.audiobooks.ui.icons.PaperInkIcon
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons

/**
 * The chip's glyph and code describe the Edition language preference, never the
 * interface locale.
 *
 * Spec-51 (#742) T3: the chip stopped cycling (two languages cycled; forty do
 * not) and became an honest STATE INDICATOR whose tap opens the one «Мови
 * контенту» destination — one tool, one place. #1773 (unslop U12) replaced the
 * emoji flag/globe with the direction's monochrome icon family: exactly one
 * language is the `Translate` glyph plus that language's short code, while
 * «Усі» (the empty selection) and any multi-language subset are the `Globe`
 * glyph with no code. The accessible name always spells the selection out, so
 * a partial choice is never silently "All".
 */
@Composable
internal fun ContentLanguageChip(languages: Set<String>, onClick: () -> Unit) {
    val ordered = orderContentLanguages(languages)
    val single = ordered.singleOrNull()
    val symbol = if (single != null) PaperInkIcons.Translate else PaperInkIcons.Globe
    val code = single?.let(::contentLanguageCode)
    val names = ordered.map { contentLanguageLabel(it) }
    val name = if (names.isEmpty()) {
        stringResource(R.string.content_language_all)
    } else {
        names.joinToString(", ")
    }
    val description = stringResource(R.string.content_language_chip_label, name)
    FilterChip(
        selected = ordered.isNotEmpty(),
        onClick = onClick,
        label = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PaperInkIcon(
                    imageVector = symbol,
                    contentDescription = null,
                    size = PaperInkIconSizes.Inline,
                    modifier = Modifier.testTag("feed_language_symbol"),
                )
                if (code != null) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = code,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        modifier = Modifier.testTag("feed_language_code"),
                    )
                }
            }
        },
        modifier = Modifier.widthIn(min = 76.dp).height(48.dp)
            .testTag("feed_language")
            .semantics { contentDescription = description }
    )
}
