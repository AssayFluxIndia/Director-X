package com.directorx.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createComposeRule
import com.directorx.editor.engine.UiCustomization
import com.directorx.editor.ui.DirectorXTestTags
import com.directorx.editor.ui.settings.AppearanceCustomizationPanel
import com.directorx.editor.ui.theme.DirectorXTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppearanceCustomizationColorInputTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun invalidHexShowsInlineErrorAndDoesNotPersistUntilValid() {
        val customization = mutableStateOf(UiCustomization())
        compose.setContent {
            DirectorXTheme(uiCustomization = customization.value) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AppearanceCustomizationPanel(
                        value = customization.value,
                        onChange = { customization.value = it },
                        onPreset = {},
                        onReset = {},
                    )
                }
            }
        }

        val accent = compose.onNodeWithTag(
            DirectorXTestTags.SETTINGS_CUSTOMIZATION_COLOR_PREFIX + "accent"
        ).performScrollTo()
        accent.performTextClearance()
        accent.performTextInput("not-a-color")

        compose.onNodeWithText("Use #RRGGBB or #AARRGGBB.")
            .performScrollTo()
            .assertIsDisplayed()
        assertEquals(null, customization.value.accentColorHex)

        accent.performTextClearance()
        accent.performTextInput("#123456")
        assertEquals("#123456", customization.value.accentColorHex)

        accent.performTextClearance()
        assertEquals(null, customization.value.accentColorHex)
    }
}
