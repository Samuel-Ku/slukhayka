package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.slukhayka.audiobooks.data.identity.FakeListenerIdentity
import com.slukhayka.audiobooks.data.identity.ListenerProfile
import com.slukhayka.audiobooks.data.reviews.ListenerReview
import com.slukhayka.audiobooks.data.social.BlockState
import com.slukhayka.audiobooks.testing.TestDataFactory
import com.slukhayka.audiobooks.ui.screens.FriendsFeedState
import com.slukhayka.audiobooks.ui.screens.FriendsScreen
import com.slukhayka.audiobooks.ui.screens.ListeningStatsCard
import com.slukhayka.audiobooks.ui.screens.ProfileRatings
import com.slukhayka.audiobooks.ui.screens.ProfileScreen
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Reach the nested states via the same controls used by a listener. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class SocialRoutesSnapshotTest {
    @get:Rule val compose = createComposeRule()

    private fun openFriendsTab(tab: Int) {
        val feed = FriendsFeedState(
            friendsNow = setOf("Оксана", "Микола", "Ірина", "Антон"),
            incoming = setOf("Соломія", "Андрій"),
            outgoing = setOf("Ярина"),
            blocks = BlockState(blocked = setOf("Антон"), blockedBy = setOf("Андрій")),
        )
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    FriendsScreen(
                        feed = feed,
                        viewerPseudonym = "Слухач-0042",
                        onOpenBook = {},
                        onAnswer = { _, _ -> },
                    )
                }
            }
        }
        compose.onNodeWithTag("friends_tab_$tab").performClick().assertIsSelected()
    }

    @Test
    fun contactsExcludeBlockedListeners() {
        openFriendsTab(1)
        compose.onNodeWithText("Оксана").assertIsDisplayed()
        compose.onNodeWithText("Антон").assertDoesNotExist()
        compose.onRoot().captureRoboImage(filePath = "src/test/snapshots/friends_contacts.png")
    }

    @Test
    fun incomingAndSentRequestsHaveDifferentActions() {
        openFriendsTab(2)
        compose.onNodeWithContentDescription("Прийняти · Соломія").assertIsDisplayed()
        compose.onNodeWithContentDescription("Відхилити · Соломія").assertIsDisplayed()
        compose.onNodeWithText("Ярина").assertIsDisplayed()
        compose.onNodeWithContentDescription("Прийняти · Ярина").assertDoesNotExist()
        compose.onNodeWithText("Андрій").assertDoesNotExist()
        compose.onRoot().captureRoboImage(filePath = "src/test/snapshots/friends_requests.png")
    }

    @Test
    fun contactOpensTheirOwnPageWithoutInventedPosts() {
        openFriendsTab(1)
        compose.onNodeWithText("Оксана").performClick()
        compose.onNodeWithTag("friends_heading").assertIsDisplayed()
        compose.onNodeWithText("Оксана").assertIsDisplayed()
        compose.onNodeWithTag("friends_empty_no_posts").assertIsDisplayed()
        compose.onNodeWithTag("friends_tab_1").assertDoesNotExist()
        compose.onRoot().captureRoboImage(filePath = "src/test/snapshots/friend_detail.png")
    }

    private fun openProfile() {
        val listener = ListenerProfile(uid = "reader", nickname = "Марія")
        val identity = FakeListenerIdentity(seededProfile = listener)
        val titles = mapOf("city" to "Місто", "shadows" to "Тіні забутих предків")
        val reviews = titles.keys.mapIndexed { index, id ->
            ListenerReview(
                workId = id,
                uid = listener.uid,
                authorName = listener.nickname,
                rating = 5 - index,
                createdAt = 1_700_000_000_000L - index,
            )
        }
        val today = LocalDate.parse(TestDataFactory.FIXED_DATE_ISO)
        val week = listOf(22L, 15L, 0L, 38L, 9L, 12L, 32L).mapIndexed { index, minutes ->
            TestDataFactory.seedListeningStats(minutes * 60L).single()
                .copy(dateIso = today.minusDays(6L - index).toString())
        }
        compose.setContent {
            AudiobookTheme(darkTheme = true) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ProfileScreen(
                        identity = identity,
                        onBackClick = {},
                        summary = {
                            com.slukhayka.audiobooks.ui.screens.ProfileDestinations({}, {}, {})
                            ListeningStatsCard(week, totalBooks = titles.size, today = today, compact = true)
                            ProfileRatings(reviews, titles)
                        },
                    )
                }
            }
        }
        compose.onNodeWithTag("profile_loading").assertDoesNotExist()
        compose.onNodeWithText("Друзі").assertIsDisplayed()
    }

    @Test
    fun profileShowsActivityBeforeAccountControls() {
        openProfile()
        compose.onNodeWithText("За останні 7 днів").assertIsDisplayed()
        compose.onNodeWithText("Місто").assertDoesNotExist()
        compose.onRoot().captureRoboImage(filePath = "src/test/snapshots/profile_overview.png")
    }

    @Test
    fun expandingRatingsPairsWorksWithOwnScores() {
        openProfile()
        compose.onNodeWithText("Мої оцінки на пристрої · 2").performScrollTo().performClick()
        compose.onNodeWithText("Тіні забутих предків").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Місто").assertIsDisplayed()
        compose.onNodeWithText("★ 5").assertIsDisplayed()
        compose.onNodeWithText("★ 4").assertIsDisplayed()
        compose.onRoot().captureRoboImage(filePath = "src/test/snapshots/profile_ratings.png")
    }
}
