package com.slukhayka.audiobooks.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.slukhayka.audiobooks.ui.components.paperink.HorizonAvatar
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.material3.Icon
import com.slukhayka.audiobooks.ui.icons.PaperInkIcons
import com.slukhayka.audiobooks.ui.icons.PaperInkIconSizes
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.slukhayka.audiobooks.ui.theme.horizonBackground
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.slukhayka.audiobooks.R
import com.slukhayka.audiobooks.data.social.Audience
import com.slukhayka.audiobooks.data.social.BlockState
import com.slukhayka.audiobooks.data.social.FriendsFeedPolicy
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkCoverFlat
import com.slukhayka.audiobooks.ui.components.paperink.PaperInkTabHeader
import com.slukhayka.audiobooks.ui.components.EmptyStatePanel
import com.slukhayka.audiobooks.ui.components.accessibilityPane
import com.slukhayka.audiobooks.ui.theme.AppDimens
import com.slukhayka.audiobooks.ui.theme.PaperInkDimens
import com.slukhayka.audiobooks.ui.theme.PaperInkThemedContent
import com.slukhayka.audiobooks.ui.theme.PaperInkType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * #898 — one row of the «Друзі» feed, shaped for display.
 *
 * The author is a **pseudonym**, never a uid (spec §5): the same hashed
 * identifier the curatorial collections already publish under. The book is
 * pointed at by [sourceId] and never copied — a post is not a review and does
 * not duplicate its fields.
 *
 * This is deliberately NOT `SocialModel.Post` (#897): that type owns the stored
 * shape, while the feed additionally needs the post's [audience] and the instant
 * it was [postedAtMs]. The field names are kept identical to `Post` so the
 * mapping is mechanical once #897 lands; nothing here is persisted.
 */
data class FriendsFeedRow(
    val id: String,
    val authorPseudonym: String,
    val audience: Audience,
    val text: String,
    /** The record this post shares (a review, a published collection), if any. */
    val sourceId: String? = null,
    /** When it was posted; `0` (unknown) renders no time rather than a fake one. */
    val postedAtMs: Long = 0L
)

/**
 * Everything the «Друзі» screen needs to render **honestly**.
 *
 * [friendsNow] is the accepted-friends set *at the moment of display* (§3), and
 * [blocks] carries both directions of the block (§2). The screen feeds both into
 * [FriendsFeedPolicy], so a post the listener may not see is never rendered —
 * and a feed emptied by those rules stays visibly empty instead of being padded
 * (§6.4).
 */
data class FriendsFeedState(
    val friendsNow: Set<String> = emptySet(),
    val posts: List<FriendsFeedRow> = emptyList(),
    val blocks: BlockState = BlockState(),
    /** `sourceId` → the book's title. An unresolved id renders no book line. */
    val bookTitles: Map<String, String> = emptyMap(),
    val incoming: Set<String> = emptySet(),
    val outgoing: Set<String> = emptySet(),
)

/**
 * #898 — the root «Друзі» section: feed, local contacts and requests.
 *
 * First-version scope (the owner's decision on #898): posts whose audience is
 * **Друзі**. Reactions and comments are a *new social layer* (§7), not a current
 * contract, so no placeholder for them is drawn — a dead affordance would be
 * worse than an absent one. A reader's profile is a separate entity from «Люди»
 * (§6.3) and is not mixed in here either.
 *
 * The empty state distinguishes the two genuinely different situations — no
 * friends at all, versus friends who have not posted — and invents neither
 * acquaintances nor posts (§6.4). The direction doc's intended first actions
 * (find a reader by name, share one's own profile) need a data source this
 * version does not have, so they are described in the copy rather than offered
 * as buttons that would do nothing.
 *
 * F17: in the 2026 direction an empty state is Literata 20 + a 12.5
 * description, with NO placeholder glyph (§4); the old M3 `Group` icon made an
 * absence look like a decorated feature. The single next action §4 asks for is
 * deliberately absent until the friend-search/profile data source exists —
 * «одна дія, яка нічого не робить» would be worse than none (ADR-0014).
 */
@Composable
fun FriendsScreen(
    feed: FriendsFeedState,
    viewerPseudonym: String,
    onOpenBook: (String) -> Unit,
    onOpenSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
    playerOpen: Boolean = false,
    onBack: (() -> Unit)? = null,
    onAnswer: ((String, Boolean) -> Unit)? = null,
) {
    // The audience/block/friendship rule is applied HERE, at the moment of
    // display — so the empty state below describes what the listener can
    // actually see, not what happens to be stored.
    val visiblePosts = FriendsFeedPolicy.visibleFeed(
        posts = feed.posts,
        viewer = viewerPseudonym,
        friendsNow = feed.friendsNow,
        blocks = feed.blocks,
        authorOf = { it.authorPseudonym },
        audienceOf = { it.audience }
    )

    PaperInkThemedContent {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var selected by rememberSaveable { mutableStateOf<String?>(null) }
        val contacts = feed.friendsNow.filterNot(feed.blocks::hides).sorted()
        val person = selected?.takeIf { it in contacts && tab == 1 }
        BackHandler(enabled = person != null && !playerOpen) { selected = null }
        Column(
            modifier.fillMaxSize().horizonBackground().testTag("friends_screen")
                .accessibilityPane(stringResource(R.string.a11y_friends_pane))
        ) {
            PaperInkTabHeader(
                title = person ?: stringResource(R.string.nav_friends),
                headingTestTag = "friends_heading",
                onSettingsClick = if (onBack == null) onOpenSettings else null,
                onBackClick = if (person != null) ({ selected = null }) else onBack,
                showBrandMark = person == null && onBack == null,
                compact = person != null || onBack != null,
            )
            val posts = if (person == null) visiblePosts else visiblePosts.filter { it.authorPseudonym == person }
            val incoming = feed.incoming.filterNot(feed.blocks::hides).sorted()
            val outgoing = feed.outgoing.filterNot(feed.blocks::hides).sorted()
            if (person == null) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()
                        .padding(horizontal = PaperInkDimens.SpacePage),
                ) {
                    listOf(R.string.social_feed, R.string.social_contacts, R.string.social_requests)
                        .forEachIndexed { index, label ->
                            val active = tab == index
                            val count = when (index) {
                                1 -> contacts.size
                                2 -> incoming.size
                                else -> 0
                            }
                            if (index != 0) Spacer(Modifier.width(PaperInkDimens.SpaceXl))
                            Column(
                                Modifier.testTag("friends_tab_$index")
                                    .selectable(selected = active, role = Role.Tab) {
                                        selected = null
                                        tab = index
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        stringResource(label),
                                        style = PaperInkType.BodyStrong,
                                        color = if (active) MaterialTheme.colorScheme.onSurface
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (count > 0) {
                                        Spacer(Modifier.width(6.dp))
                                        Text(count.toString(), style = PaperInkType.Meta, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                if (active) {
                                    Box(Modifier.width(28.dp).height(3.dp)
                                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp)))
                                }
                            }
                        }
                }
            }
            val reserve = PaddingValues(bottom = AppDimens.SpaceAboveMiniPlayer)
            when {
                tab == 2 && incoming.isEmpty() && outgoing.isEmpty() -> Box(
                    Modifier.weight(1f).fillMaxWidth().padding(vertical = PaperInkDimens.SpaceLg),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyStatePanel(title = stringResource(R.string.social_no_requests), body = "")
                }
                tab == 2 -> LazyColumn(Modifier.weight(1f), contentPadding = reserve) {
                    if (incoming.isNotEmpty()) item { SocialLabel(R.string.social_incoming) }
                    items(incoming) { name ->
                        SocialName(name)
                        if (onAnswer != null) Row(Modifier.padding(horizontal = PaperInkDimens.SpacePage)) {
                            for (accept in listOf(true, false)) {
                                val label = stringResource(if (accept) R.string.social_accept else R.string.social_decline)
                                TextButton(
                                    onClick = { onAnswer(name, accept) },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                        .semantics { contentDescription = "$label · $name" },
                                ) {
                                    Text(label, color = if (accept) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (outgoing.isNotEmpty()) item { SocialLabel(R.string.social_sent) }
                    items(outgoing) { SocialName(it) }
                }
                tab == 1 && person == null && contacts.isNotEmpty() -> LazyColumn(Modifier.weight(1f), contentPadding = reserve) {
                    items(contacts, key = { it }) { name ->
                        SocialName(name, onClick = { selected = name })
                    }
                }
                posts.isEmpty() || (tab == 1 && person == null) -> Box(
                    Modifier.weight(1f).fillMaxWidth().padding(vertical = PaperInkDimens.SpaceLg),
                    contentAlignment = Alignment.Center
                ) {
                    if (contacts.isEmpty()) {
                        EmptyStatePanel(
                            title = stringResource(R.string.friends_empty_no_friends_title),
                            body = stringResource(R.string.friends_empty_no_friends_body),
                            modifier = Modifier.testTag("friends_empty_no_friends")
                        )
                    } else {
                        EmptyStatePanel(
                            title = stringResource(if (person == null) R.string.friends_empty_no_posts_title else R.string.friend_empty_title),
                            body = stringResource(if (person == null) R.string.friends_empty_no_posts_body else R.string.friend_empty_body),
                            modifier = Modifier.testTag("friends_empty_no_posts")
                        )
                    }
                }
                else -> LazyColumn(Modifier.weight(1f), contentPadding = reserve) {
                    items(posts, key = { it.id }) { post ->
                        FriendsPostCard(post, post.sourceId?.let { feed.bookTitles[it] }, onOpenBook)
                    }
                }
            }
        }
    }
}

@Composable
private fun SocialLabel(label: Int) {
    Text(stringResource(label), Modifier.padding(PaperInkDimens.SpacePage).semantics { heading() }, style = PaperInkType.SectionTitle)
}

@Composable
private fun SocialName(name: String, onClick: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = PaperInkDimens.SpacePage, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizonAvatar(name, Modifier.size(44.dp))
        Text(name, Modifier.weight(1f).padding(horizontal = 14.dp), style = PaperInkType.BodyStrong)
        if (onClick != null) Icon(
            PaperInkIcons.ChevronRight, null, modifier = Modifier.size(PaperInkIconSizes.Inline),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One post: the author's pseudonym, the text, the book it shares and the time.
 *
 * When the book resolves, the whole card is the tap target — the direction doc
 * makes touching the book open that Work's page, and one target is friendlier
 * to TalkBack and to a thumb than a small chip. An unresolved book renders no
 * book line at all (ADR-0014: no filler) and leaves the card inert.
 */
@Composable
private fun FriendsPostCard(
    post: FriendsFeedRow,
    bookTitle: String?,
    onOpenBook: (String) -> Unit
) {
    val time = formatFriendsPostTime(post.postedAtMs)
    val sourceId = post.sourceId
    val openable = sourceId != null && bookTitle != null
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PaperInkDimens.SpacePage)
            .testTag("friends_post_${post.id}")
            .then(
                if (openable) {
                    Modifier
                        .semantics(mergeDescendants = true) {}
                        .clickable(
                            onClickLabel = stringResource(R.string.a11y_library_open_book, bookTitle!!)
                        ) { onOpenBook(sourceId!!) }
                } else {
                    Modifier.semantics(mergeDescendants = true) {}
                }
            )
    ) {
        Column(modifier = Modifier.padding(vertical = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HorizonAvatar(post.authorPseudonym, Modifier.size(40.dp))
                Spacer(modifier = Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = post.authorPseudonym,
                        style = PaperInkType.BodyStrong,
                        color = colorScheme.onSurface,
                        modifier = Modifier.testTag("friends_post_author_${post.id}")
                    )
                    if (time.isNotBlank()) {
                        Text(time, style = PaperInkType.Meta, color = colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (post.text.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = post.text,
                    style = PaperInkType.Body,
                    color = colorScheme.onSurface,
                )
            }

            if (bookTitle != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(PaperInkDimens.RadiusMedium))
                        .background(colorScheme.onSurface.copy(alpha = .06f))
                        .padding(12.dp)
                        .testTag("friends_post_book_${post.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PaperInkCoverFlat(
                        title = bookTitle,
                        modifier = Modifier
                            .width(44.dp)
                            .height(66.dp)
                            .clearAndSetSemantics { },
                        radius = PaperInkDimens.RadiusMicro,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = bookTitle,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        style = PaperInkType.BodyStrong,
                        color = colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(PaperInkIcons.ChevronRight, null, modifier = Modifier.size(PaperInkIconSizes.Inline))
                }
            }
        }
        HorizontalDivider(color = colorScheme.onSurface.copy(alpha = .12f))
    }
}

/**
 * The post's time, in the device's locale. Deliberately absolute and derived
 * from one stored instant: a "5 minutes ago" label needs a ticking clock and a
 * refresh trigger the feed does not have, and a stale relative label lies.
 * An unknown instant renders nothing.
 */
internal fun formatFriendsPostTime(postedAtMs: Long): String =
    if (postedAtMs <= 0L) {
        ""
    } else {
        SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(postedAtMs))
    }
