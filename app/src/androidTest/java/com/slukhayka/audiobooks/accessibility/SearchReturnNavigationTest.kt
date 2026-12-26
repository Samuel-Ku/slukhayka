package com.slukhayka.audiobooks.accessibility

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.rule.GrantPermissionRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import com.slukhayka.audiobooks.MainActivity
import com.slukhayka.audiobooks.ui.MainViewModel
import com.slukhayka.audiobooks.ui.SelectedTab
import org.junit.Rule
import org.junit.Test

/** Search remains visible and can be cleared after leaving Overview. */
class SearchReturnNavigationTest {
    // The app asks for POST_NOTIFICATIONS in MainActivity.onCreate. Without the
    // grant the system dialog takes the foreground, the activity never reaches
    // RESUMED and NO Compose root exists — every semantics query then fails on
    // an empty hierarchy (docs/runbooks/instrumented-suites.md, trap 2).
    @get:Rule(order = 0)
    val notificationPermission: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    @Test fun permanentSearchFieldIsEditableOnArrival() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        rule.runOnUiThread {
            vm.updateSearchQuery("")
            vm.selectTab(SelectedTab.EXPLORE)
        }
        // IA §4 «Огляд» / expressive: the field is visible without any action.
        rule.onNodeWithTag("home_search_input").assertIsDisplayed()
        try {
            rule.runOnUiThread { vm.updateSearchQuery("Absolute") }
            rule.onNodeWithTag("home_search_input")
                .assertIsDisplayed().assertTextContains("Absolute")
            rule.onNodeWithTag("home_search_input").performTextClearance()
            rule.onNodeWithTag("home_search_input").assertIsDisplayed().performTextInput("Wonder")
            rule.onNodeWithTag("home_search_input").assertTextContains("Wonder")
        } finally {
            rule.runOnUiThread { vm.updateSearchQuery("") }
        }
    }

    @Test fun returningToOverviewKeepsTheQueryEditable() {
        val vm = ViewModelProvider(rule.activity)[MainViewModel::class.java]
        rule.runOnUiThread {
            vm.updateSearchQuery("")
            vm.selectTab(SelectedTab.EXPLORE)
        }
        try {
            rule.runOnUiThread { vm.updateSearchQuery("Absolute") }
            rule.onNodeWithTag("home_search_input")
                .assertIsDisplayed().assertTextContains("Absolute")
            // Active search replaces the avatar with search actions. Leave
            // through the dock, then open the profile from Library.
            rule.onNodeWithTag("tab_library").performClick()
            rule.onNodeWithTag("open_profile").performClick()
            rule.onNodeWithTag("profile_settings").performScrollTo().performClick()
            rule.onNodeWithTag("settings_screen").assertIsDisplayed()
            rule.onNodeWithTag("tab_explore").performClick()
            rule.onNodeWithTag("home_search_input")
                .assertIsDisplayed().assertTextContains("Absolute")
            // ✕ only empties the query — the field stays on screen.
            rule.onNodeWithTag("home_search_clear").performClick()
            rule.onNodeWithTag("home_search_input").assertIsDisplayed().assert(
                SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(""))
            )
        } finally {
            rule.runOnUiThread { vm.updateSearchQuery("") }
        }
    }
}
