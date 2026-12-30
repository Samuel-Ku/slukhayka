package com.slukhayka.audiobooks.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import com.slukhayka.audiobooks.R
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.focusable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.theme.AppDimens

/**
 * v1.4 C5 (ADR-0033) — the ONE bottom-tab header model: title (+ optional
 * brand mark) and trailing [actions]. The Огляд brand lockup
 * ([showBrandMark]), the Медіатека title+subtitle trio and every bare
 * headline collapse into this composable. The title is the TalkBack heading
 * and can carry the tab's focus-return target ([returnFocusRequester]).
 */
@Composable
fun AppTabHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    showBrandMark: Boolean = false,
    headingTestTag: String? = null,
    returnFocusRequester: FocusRequester? = null,
    // #962 — a landscape phone is 905 dp wide and 411 dp tall, so every wide
    // rule fires while the height cannot pay for the chrome they ask for. In
    // that window the header drops to its name and its actions on one
    // [CompactHeaderHeight] line and the subtitle is not drawn: it is the
    // honest size of the window, not a second header. Portrait and tablet
    // callers keep the default and render byte-for-byte as before.
    compact: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (compact) Modifier.heightIn(min = CompactHeaderHeight) else Modifier)
            .padding(
                start = AppDimens.PageSides,
                end = AppDimens.PageSides,
                top = if (compact) AppDimens.SpaceXs else AppDimens.PageSides,
                bottom = if (compact) AppDimens.SpaceXs else AppDimens.PageSides
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier
                    .then(if (headingTestTag != null) Modifier.testTag(headingTestTag) else Modifier)
                    .then(
                        if (returnFocusRequester != null) {
                            Modifier.focusRequester(returnFocusRequester).focusable()
                        } else {
                            Modifier
                        }
                    )
                    .semantics { heading() }
            ) {
                if (showBrandMark && !compact) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_brand_khvoia),
                            contentDescription = null,
                            modifier = Modifier.size(PaperInkIconSizes.BrandMark)
                        )
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.35.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = title,
                    // #885 (wave 2) — the ONE screen-title style. The brand
                    // lockup no longer adds POSITIVE tracking (+1 sp): the
                    // prototype sets `letter-spacing:-1.2px` on this heading,
                    // and tightening is what makes an expressive name read as
                    // one word rather than letters standing apart.
                    style = if (compact) {
                        MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    } else {
                        com.slukhayka.audiobooks.ui.theme.ScreenTitleStyle
                    },
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (subtitle != null && !compact) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (actions != null) actions()
    }
}

/**
 * #962 — the height a compact header occupies. Named rather than inlined
 * because the landscape gate asserts the row it buys, and a magic number in a
 * `heightIn` could drift from what that test pins.
 */
val CompactHeaderHeight: Dp = 56.dp
