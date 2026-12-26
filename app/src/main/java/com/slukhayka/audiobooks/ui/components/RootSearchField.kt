package com.slukhayka.audiobooks.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.theme.LocalPaperInkDesign
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens
import com.slukhayka.audiobooks.ui.theme.PaperInkType

/**
 * «Search Field on Roots» (CONTEXT.md, ADR-0033 amended 2026-09-18) — ONE
 * permanently visible search row for every root that searches.
 *
 * The «Огляд» row is the canon (F24/F6): 52 dp tall, pill corners, a 22 dp
 * magnifier in the secondary text colour, the scope's own hint, and a 48 dp ✕
 * that only empties the query. «Медіатека» used to draw its own 44 dp pill with
 * its own icon, clear zone and Back handler; both roots now compose this
 * component, so the next change to the pattern lands once.
 *
 * The component is theme-independent by design: shape, height and icon size
 * come from tokens, while every colour is read from the current scheme — the
 * Медіатека root is still on the legacy theme, and the same row must read there
 * without a paper branch of its own. Only typography follows the migration
 * seam ([LocalPaperInkDesign]), so the un-migrated root keeps its body style.
 *
 * The name and hint are scope parameters on purpose: the catalogue search and
 * the personal-library search honestly name different scopes, but their
 * semantics and behaviour are identical — an editable field carrying the
 * scope's name, and a separate clear control with its own name.
 *
 * Back lives here, once: the IME owns the first system Back while the keyboard
 * is visible; the next Back clears a non-empty query and an empty field leaves
 * Back to the navigation contract.
 *
 * @param inputTag test tag of the editable field (tests type into it).
 * @param surfaceTag test tag of the measured 52 dp chrome (layout assertions).
 * @param clearTag test tag of the ✕ control, present only while a query exists.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RootSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    hint: String,
    label: String,
    clearContentDescription: String,
    inputTag: String,
    surfaceTag: String,
    clearTag: String,
    modifier: Modifier = Modifier,
) {
    // The IME owns the first system Back; only the next one clears the query.
    val keyboardVisible = WindowInsets.isImeVisible
    BackHandler(enabled = query.isNotEmpty() && !keyboardVisible) { onQueryChange("") }

    val paperInk = LocalPaperInkDesign.current
    val colorScheme = MaterialTheme.colorScheme
    val textStyle = if (paperInk) {
        // F24/F6 canon: 15/20 body, not the 16/24 default — the field is a
        // chrome row, not body copy.
        PaperInkType.Body.copy(
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Normal,
        )
    } else {
        MaterialTheme.typography.bodyMedium
    }
    val shape = RoundedCornerShape(PaperInkDimens.SearchFieldRadius)

    val fill = if (paperInk && com.slukhayka.audiobooks.ui.theme.LocalHorizonGlass.current) {
        colorScheme.onSurface.copy(alpha = 0.075f)
    } else colorScheme.surfaceContainerHighest
    val edge = Brush.linearGradient(
        listOf(colorScheme.onSurface.copy(alpha = 0.32f), colorScheme.onSurface.copy(alpha = 0.1f), colorScheme.onSurface.copy(alpha = 0.22f))
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = PaperInkDimens.SearchFieldHeight)
            .clip(shape)
            .background(fill)
            .border(width = 1.dp, brush = edge, shape = shape)
            .testTag(surfaceTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = PaperInkIcons.Search,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(start = 14.dp, end = 10.dp)
                .size(PaperInkIconSizes.Chrome),
        )
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            // `BasicTextField` draws with the style it is given and does NOT
            // fall back to `LocalContentColor`, so the ink colour is explicit.
            textStyle = textStyle.copy(color = colorScheme.onSurface),
            cursorBrush = SolidColor(colorScheme.primary),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = PaperInkDimens.TouchTarget)
                .semantics { contentDescription = label }
                .testTag(inputTag),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            text = hint,
                            style = textStyle,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
        // The field stays; ✕ only empties it. 48 dp is the canonical target.
        if (query.isNotEmpty()) {
            IconButton(
                onClick = { onQueryChange("") },
                modifier = Modifier
                    .size(PaperInkDimens.TouchTarget)
                    .testTag(clearTag),
            ) {
                Icon(
                    imageVector = PaperInkIcons.Close,
                    contentDescription = clearContentDescription,
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(PaperInkIconSizes.Inline),
                )
            }
        } else {
            Spacer(modifier = Modifier.width(6.dp))
        }
    }
}
