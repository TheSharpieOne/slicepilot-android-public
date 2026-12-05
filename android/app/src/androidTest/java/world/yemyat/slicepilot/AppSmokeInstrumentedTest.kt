package world.yemyat.slicepilot

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold-start and top-level navigation smoke test for [MainActivity].
 * Guards against launch crashes, Compose runtime/lifecycle wiring regressions,
 * and broken tab navigation across Home, Printer, and Files.
 */
@RunWith(AndroidJUnit4::class)
class AppSmokeInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun coldStartRendersTopLevelTabsAndNavigatesCleanly() {
        // Dismiss the first-launch notification rationale dialog if present on Android 13+.
        val notNowNodes = composeRule.onAllNodesWithText("Not now", ignoreCase = true)
        if (notNowNodes.fetchSemanticsNodes().isNotEmpty()) {
            notNowNodes.onFirst().performClick()
            composeRule.waitForIdle()
        }

        // Top-level navigation labels exist on both bottom NavigationBar (phone) and NavigationRail (tablet).
        composeRule.onAllNodesWithText("Home").onFirst().assertIsDisplayed()
        composeRule.onAllNodesWithText("Printer").onFirst().assertIsDisplayed()
        composeRule.onAllNodesWithText("Files").onFirst().assertIsDisplayed()

        // Navigate Printer -> Files -> Home to exercise lifecycle-aware StateFlow collection on each tab.
        composeRule.onAllNodesWithText("Printer").onFirst().performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Files").onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Models ·", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("G-code ·", substring = true).performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Home").onFirst().performClick()
        composeRule.waitForIdle()
    }
}
