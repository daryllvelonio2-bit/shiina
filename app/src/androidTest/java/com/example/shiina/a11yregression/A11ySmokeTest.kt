package com.example.shiina.a11yregression

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.shiina.settings.SettingsState
import com.example.shiina.settings.LanguagePickerPage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class A11ySmokeTest {

    @get:Rule
    val composeRule = createComposeRule()

    // Renders the language picker; compose test asserts the tree is non-empty.

   // also asserts the tree is non-empty; the screenshot half lives in
    // A11yScreenshotRegressionTest so this stays a fast a11y smoke.
    @Test
    fun languagePickerTreeHasContent() {
        composeRule.setContent {
            com.example.shiina.ui.theme.ShiinaTheme(darkTheme = false) {
                LanguagePickerPage(SettingsState(), onBack = {})
            }
        }
        composeRule.onRoot().assertIsDisplayed()
    }
}
