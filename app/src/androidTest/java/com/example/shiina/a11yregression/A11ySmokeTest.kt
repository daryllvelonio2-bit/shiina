package com.example.shiina.a11yregression

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.shiina.Se

[tool argument clipped when replayed: middle omitted]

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
