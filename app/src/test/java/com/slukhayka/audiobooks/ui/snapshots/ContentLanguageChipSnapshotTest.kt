package com.slukhayka.audiobooks.ui.snapshots

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.slukhayka.audiobooks.ui.screens.ContentLanguageChip
import com.slukhayka.audiobooks.ui.theme.AudiobookTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #1773 — the chip's glyph+code states, including the no-emoji all/multi globe. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "uk-rUA-" + RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class ContentLanguageChipSnapshotTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun chip_states_render_glyph_and_code_without_emoji() {
        compose.setContent {
            AudiobookTheme(darkTheme = false) {
                Surface {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ContentLanguageChip(emptySet()) {}
                        ContentLanguageChip(setOf("uk")) {}
                        ContentLanguageChip(setOf("en")) {}
                    }
                }
            }
        }
        compose.onRoot().captureRoboImage("src/test/snapshots/content_language_chip_states.png")
    }
}
