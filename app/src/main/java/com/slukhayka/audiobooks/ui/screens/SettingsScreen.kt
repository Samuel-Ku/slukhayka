package com.slukhayka.audiobooks.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import com.slukhayka.audiobooks.ui.theme.horizonBackground
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.personbookmarks.PeopleNewArrivalWorker
import com.slukhayka.audiobooks.data.watch.SourceWatchNotifier
import com.slukhayka.audiobooks.ui.icons.PaperInkIcon
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkTabHeader
import com.slukhayka.audiobooks.ui.theme.AppThemeMode
import com.slukhayka.audiobooks.ui.theme.ContentDensity
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens
import com.slukhayka.audiobooks.ui.theme.PaperInkThemedContent
import com.slukhayka.audiobooks.ui.theme.PaperInkType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first

/** Settings keeps its title in view while the preference groups scroll. */
@Composable
internal fun SettingsScreen(
    returnDestination: SettingsDestination? = null,
    themeMode: AppThemeMode = AppThemeMode.AUTO,
    onThemeModeChange: (AppThemeMode) -> Unit = {},
    glass: Boolean = true,
    onGlassChange: (Boolean) -> Unit = {},
    playerAlwaysInk: Boolean = true,
    onPlayerAlwaysInkChange: (Boolean) -> Unit = {},
    notificationSourceAppearance: Boolean = true,
    onNotificationSourceAppearanceChange: (Boolean) -> Unit = {},
    notificationPeopleNewArrivals: Boolean = true,
    onNotificationPeopleNewArrivalsChange: (Boolean) -> Unit = {},
    // ADR-0052 — Android is the only party that can silence a channel, so the
    // section says so instead of pretending the app switch does it. The flag is
    // observed by the caller: false replaces the two event switches with an
    // honest notice (see NotificationsSection).
    systemNotificationsEnabled: Boolean = true,
    onOpenNotificationSettings: (String?) -> Unit = {},
    density: ContentDensity = ContentDensity.COMFORTABLE,
    onDensityChange: (ContentDensity) -> Unit = {},
    // The same destination the system Back returns to; a visible door for the
    // listener who does not know/use gestures.
    onBackClick: () -> Unit = {},
    // LAST on purpose: the trailing lambda is the navigation callback.
    onOpen: (SettingsDestination) -> Unit,
) {
    val title = stringResource(R.string.nav_settings)
    // spec-54 T05 (#866) — the SAME eight destinations, grouped so the listener
    // knows WHERE to look: the group name answers "where", and every row stays
    // one tap from here (so never more than two from anywhere).
    val groups = remember {
        listOf(
            // F18: «Досягнення» is the listener's own record, so it belongs beside
            // «Профіль» — the destination existed in the enum and in MainActivity
            // (its pane was wired), but no row ever opened it: a dead screen.
            SettingsGroup(R.string.settings_group_data, listOf(SettingsDestination.Storage)),
            SettingsGroup(
                R.string.settings_group_recommendations,
                listOf(SettingsDestination.Recommendations)
            ),
            SettingsGroup(
                R.string.settings_group_network,
                listOf(SettingsDestination.NetworkPrivacy, SettingsDestination.SourceAudioRefusal)
            ),
            SettingsGroup(
                R.string.settings_group_language,
                listOf(SettingsDestination.ContentLanguages, SettingsDestination.AppLocale)
            )
        )
    }
    val destinations = SettingsDestination.entries
    val headingFocus = remember { FocusRequester() }
    val rowFocus = remember(destinations) { destinations.associateWith { FocusRequester() } }
    LaunchedEffect(returnDestination) {
        withFrameNanos { }
        (rowFocus[returnDestination] ?: headingFocus).requestFocus()
    }

    val scrollState = rememberScrollState()
    // #1873/#1765 — the mini player is the host's bottomBar, and a text-size
    // change reflows the list. Either change moves `maxValue`; when the
    // listener was pinned at the previous end, the last rows slide out of
    // sight unless the list follows the new max. Remember the previous max
    // across save/restore (a tab switch or activity recreation restores the
    // scroll offset but not this state), and compare the listener's offset
    // with it before each change: an end-pinned listener re-anchors to the
    // new max, while a mid-list offset stays where the listener put it. -1
    // means "not laid out yet", so a clean start arms the anchor instead of
    // jumping to the end. `viewportSize` gates the first real max before
    // layout; nothing is added to the content, so the clearance stays the
    // bar's own height and disappears with the bar.
    var previousMax by rememberSaveable { mutableIntStateOf(-1) }
    LaunchedEffect(scrollState) {
        snapshotFlow {
            if (scrollState.viewportSize > 0) scrollState.maxValue else null
        }.collect { max ->
            if (max == null) return@collect
            val oldMax = previousMax
            if (oldMax < 0) {
                previousMax = max
            } else if (max != oldMax) {
                val wasAtEnd = scrollState.value >= oldMax - 1
                previousMax = max
                if (wasAtEnd) pinToEnd(scrollState, oldMax)
            }
        }
    }
    PaperInkThemedContent {
        Column(
            Modifier
                .fillMaxSize()
                .horizonBackground()
                .testTag("settings_screen")
                .accessibilityPane(title)
        ) {
            PaperInkTabHeader(
                title = title,
                headingTestTag = "settings_heading",
                compact = true,
                showBrandMark = false,
                maxTitleLines = 3,
                returnFocusRequester = headingFocus,
                onBackClick = onBackClick,
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = PaperInkDimens.SpacePage)
                    .padding(bottom = PaperInkDimens.SpaceLg)
            ) {
                // Both personal destinations live together, without repeating the profile name.
                listOf(SettingsDestination.Profile, SettingsDestination.Achievements).forEach { destination ->
                    SettingsRow(
                        destination = destination,
                        focusRequester = rowFocus.getValue(destination),
                        onClick = { onOpen(destination) },
                    )
                }
                GroupLabel(R.string.settings_group_appearance)
                ThemeChoiceRow(themeMode = themeMode, onThemeModeChange = onThemeModeChange)
                DensityChoiceRow(density = density, onDensityChange = onDensityChange)
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.settings_glass),
                        description = stringResource(R.string.settings_glass_desc),
                        checked = glass,
                        onCheckedChange = onGlassChange,
                        testTag = "settings_glass",
                    )
                }
                PlayerInkRow(
                    playerAlwaysInk = playerAlwaysInk,
                    onPlayerAlwaysInkChange = onPlayerAlwaysInkChange,
                )

                groups.forEach { group ->
                    GroupLabel(group.titleRes)
                    group.destinations.forEach { destination ->
                        SettingsRow(
                            destination = destination,
                            focusRequester = rowFocus.getValue(destination),
                            onClick = { onOpen(destination) },
                        )
                    }
                    // ADR-0052 — the notification controls sit after the
                    // network group: a separate section for a separate kind
                    // (event vs service), not another destination row.
                    if (group.titleRes == R.string.settings_group_network) {
                        NotificationsSection(
                            sourceAppearance = notificationSourceAppearance,
                            onSourceAppearanceChange = onNotificationSourceAppearanceChange,
                            peopleNewArrivals = notificationPeopleNewArrivals,
                            onPeopleNewArrivalsChange = onNotificationPeopleNewArrivalsChange,
                            systemNotificationsEnabled = systemNotificationsEnabled,
                            onOpenNotificationSettings = onOpenNotificationSettings,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Re-anchor the list to the end after its max changed while the listener was
 * at [anchorMax]'s end. A Default-priority [ScrollState.scrollTo] cannot
 * interrupt a UserInput gesture: MutatorMutex refuses it with a
 * CancellationException. Ignore only that refusal ([ensureActive] rethrows a
 * real structural cancellation), wait for the gesture to finish, and pin only
 * if the listener is still at the anchored end.
 */
private suspend fun pinToEnd(scrollState: ScrollState, anchorMax: Int) {
    while (true) {
        try {
            if (scrollState.value < anchorMax - 1) return
            scrollState.scrollTo(scrollState.maxValue)
            return
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            snapshotFlow { scrollState.isScrollInProgress }.first { !it }
        }
    }
}

@Composable
private fun GroupLabel(titleRes: Int) {
    Text(
        text = stringResource(titleRes),
        style = PaperInkType.SectionTitle,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .padding(top = 24.dp, bottom = 12.dp)
            .testTag("settings_group_$titleRes")
            .semantics { heading() }
    )
}

@Composable
private fun PaperDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f))
}

/** Keep options aligned. At accessibility sizes the labels have the full line. */
@Composable
private fun <T> SettingsChoices(
    values: List<T>,
    selection: T,
    label: (T) -> Int,
    tag: (T) -> String,
    onSelect: (T) -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(shape)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .padding(4.dp)
            .selectableGroup()
    ) {
        val option: @Composable (T, Modifier) -> Unit = { value, modifier ->
            val selected = value == selection
            Box(
                modifier = modifier.heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(value) })
                    .testTag(tag(value))
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(label(value)),
                    style = PaperInkType.BodyStrong,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        if (maxWidth < 264.dp * scale) {
            Column { values.forEach { option(it, Modifier.fillMaxWidth()) } }
        } else {
            Row(Modifier.height(IntrinsicSize.Min)) {
                values.forEach { option(it, Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }
}

@Composable
private fun ThemeChoiceRow(
    themeMode: AppThemeMode,
    onThemeModeChange: (AppThemeMode) -> Unit,
) {
    Text(
        stringResource(R.string.settings_theme),
        style = PaperInkType.RowTitle,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    SettingsChoices(
        values = AppThemeMode.entries,
        selection = themeMode,
        label = {
            when (it) {
                AppThemeMode.AUTO -> R.string.settings_theme_auto
                AppThemeMode.PAPER -> R.string.settings_theme_paper
                AppThemeMode.INK -> R.string.settings_theme_ink
            }
        },
        tag = { "settings_theme_${it.name.lowercase()}" },
        onSelect = onThemeModeChange,
    )
}

@Composable
private fun DensityChoiceRow(
    density: ContentDensity,
    onDensityChange: (ContentDensity) -> Unit,
) {
    Text(
        stringResource(R.string.settings_density),
        style = PaperInkType.RowTitle,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp).testTag("settings_density"),
    )
    Text(
        stringResource(R.string.settings_density_desc),
        style = PaperInkType.Meta,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    SettingsChoices(
        values = ContentDensity.entries,
        selection = density,
        label = {
            when (it) {
                ContentDensity.COMFORTABLE -> R.string.settings_density_comfortable
                ContentDensity.COMPACT -> R.string.settings_density_compact
            }
        },
        tag = { "settings_density_${it.name.lowercase()}" },
        onSelect = onDensityChange,
    )
    Spacer(Modifier.height(8.dp))
}

/** Decision A made visible: the player is ink unless the listener says otherwise. */
@Composable
private fun PlayerInkRow(
    playerAlwaysInk: Boolean,
    onPlayerAlwaysInkChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = playerAlwaysInk,
                role = Role.Switch,
                onValueChange = onPlayerAlwaysInkChange,
            )
            .testTag("settings_player_always_ink_row")
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PaperInkDimens.SpaceXs)) {
            Text(
                text = stringResource(R.string.settings_player_always_ink),
                style = PaperInkType.RowTitle,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_player_always_ink_desc),
                style = PaperInkType.Meta,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = playerAlwaysInk,
            onCheckedChange = null,
            modifier = Modifier.testTag("settings_player_always_ink"),
        )
    }
}

/**
 * ADR-0052 §1–4, §8–9 — the notification section: the two EVENT families are
 * switches (the app stops posting; the system channel stays untouched), the two
 * SERVICE families are read-only rows with an explanation and a quiet link to
 * the Android channel. When Android blocks notifications outright the event
 * switches are replaced by an honest notice, because a live-looking switch
 * there would do nothing.
 */
@Composable
private fun NotificationsSection(
    sourceAppearance: Boolean,
    onSourceAppearanceChange: (Boolean) -> Unit,
    peopleNewArrivals: Boolean,
    onPeopleNewArrivalsChange: (Boolean) -> Unit,
    systemNotificationsEnabled: Boolean,
    onOpenNotificationSettings: (String?) -> Unit,
) {
    GroupLabel(R.string.settings_group_notifications)
    if (systemNotificationsEnabled) {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_notifications_source_appearance),
            description = stringResource(R.string.settings_notifications_source_appearance_desc),
            checked = sourceAppearance,
            onCheckedChange = onSourceAppearanceChange,
            testTag = "settings_notification_source_appearance",
        )
        NotificationChannelLink(
            testTag = "settings_notification_source_appearance_channel",
            onClick = { onOpenNotificationSettings(SourceWatchNotifier.CHANNEL_ID) },
        )
        PaperDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.settings_notifications_people_new_arrivals),
            description = stringResource(R.string.settings_notifications_people_new_arrivals_desc),
            checked = peopleNewArrivals,
            onCheckedChange = onPeopleNewArrivalsChange,
            testTag = "settings_notification_people_new_arrivals",
        )
        NotificationChannelLink(
            testTag = "settings_notification_people_new_arrivals_channel",
            onClick = { onOpenNotificationSettings(PeopleNewArrivalWorker.CHANNEL_ID) },
        )
    } else {
        SystemNotificationsDisabledNotice(
            onOpenSettings = { onOpenNotificationSettings(null) },
        )
    }
    PaperDivider()
    ServiceNotificationRow(
        title = stringResource(R.string.settings_notifications_playback_title),
        description = stringResource(R.string.settings_notifications_playback_desc),
        rowTag = "settings_notification_playback_row",
        linkTag = "settings_notification_playback_channel",
        onClick = { onOpenNotificationSettings(PLAYBACK_NOTIFICATION_CHANNEL_ID) },
    )
    PaperDivider()
    ServiceNotificationRow(
        title = stringResource(R.string.settings_notifications_downloads_title),
        description = stringResource(R.string.settings_notifications_downloads_desc),
        rowTag = "settings_notification_downloads_row",
        linkTag = "settings_notification_downloads_channel",
        onClick = { onOpenNotificationSettings(DOWNLOADS_NOTIFICATION_CHANNEL_ID) },
    )
}

/** A quiet door into the Android channel the app cannot change after creation. */
@Composable
private fun NotificationChannelLink(
    testTag: String,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).testTag(testTag),
        colors = ButtonDefaults.textButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Text(
            text = stringResource(R.string.settings_notifications_open_channel),
            style = PaperInkType.Meta,
        )
    }
}

/**
 * A service family is shown, never offered as a switch: playback is required by
 * Android while audio plays, and downloads ride the same foreground work.
 */
@Composable
private fun ServiceNotificationRow(
    title: String,
    description: String,
    rowTag: String,
    linkTag: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(rowTag)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(PaperInkDimens.SpaceXs),
    ) {
        Text(
            text = title,
            style = PaperInkType.RowTitle,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = description,
            style = PaperInkType.Meta,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        NotificationChannelLink(testTag = linkTag, onClick = onClick)
    }
}

/**
 * ADR-0052 — the honest state when the system permission is off. The listener
 * still sees WHY there is no switch and where the real one lives.
 */
@Composable
private fun SystemNotificationsDisabledNotice(onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_notifications_disabled_notice")
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(PaperInkDimens.SpaceXs),
    ) {
        Text(
            text = stringResource(R.string.settings_notifications_disabled_title),
            style = PaperInkType.RowTitle,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(R.string.settings_notifications_disabled_desc),
            style = PaperInkType.Meta,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            onClick = onOpenSettings,
            modifier = Modifier.heightIn(min = 48.dp).testTag("settings_notifications_system_settings"),
        ) {
            Text(
                text = stringResource(R.string.settings_notifications_open_system),
                style = PaperInkType.Meta,
            )
        }
    }
}

@Composable
private fun SettingsRow(
    destination: SettingsDestination,
    focusRequester: FocusRequester,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .focusRequester(focusRequester)
            .focusProperties { canFocus = true }
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("settings_${destination.name}")
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PaperInkIcon(
            imageVector = destination.icon,
            contentDescription = null,
            size = PaperInkIconSizes.Inline,
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PaperInkDimens.SpaceXs)) {
            val nickname = if (destination == SettingsDestination.Profile) {
                com.slukhayka.audiobooks.ui.components.paperink.LocalHeaderProfile.current?.name?.takeIf { it.isNotBlank() }
            } else null
            Text(
                text = nickname ?: stringResource(destination.titleRes),
                style = PaperInkType.RowTitle,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(if (nickname != null) destination.titleRes else destination.descriptionRes),
                style = PaperInkType.Meta,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        PaperInkIcon(
            imageVector = PaperInkIcons.ChevronRight,
            contentDescription = null,
            size = PaperInkIconSizes.Inline,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** #866 — one labelled group of settings rows: the name answers "where to look". */
private data class SettingsGroup(
    val titleRes: Int,
    val destinations: List<SettingsDestination>
)
