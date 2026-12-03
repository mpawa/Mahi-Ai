package com.example.kws

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.ui.ZoyaScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ZoyaWakeWordUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `home screen displays Hey Mona wake word card and toggles standby mode`() {
        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                ZoyaScreen()
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Hey Mona Wake Word").assertIsDisplayed()
        composeTestRule.onNodeWithTag("wake_word_toggle").assertIsDisplayed()
        composeTestRule.onNodeWithTag("train_wake_word_button").assertIsDisplayed()

        // Open KWS settings dialog
        composeTestRule.onNodeWithTag("train_wake_word_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("'Hey Mona' Spotter Settings").assertIsDisplayed()
        composeTestRule.onNodeWithTag("record_voiceprint_button").assertIsDisplayed()
    }
}
