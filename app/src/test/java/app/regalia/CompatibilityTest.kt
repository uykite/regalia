package app.regalia

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[26],qualifiers="en-rUS-w360dp-h720dp-xhdpi")
class CompatibilityTest {
    @get:Rule(order=0) val session = BindPlayer()
    @get:Rule(order=1) val ui = createAndroidComposeRule<MainActivity>()

    @Test fun startOnAndroidEight() {
        val icon=ui.activity.getDrawable(ui.activity.applicationInfo.icon)
        org.junit.Assert.assertTrue(icon is android.graphics.drawable.AdaptiveIconDrawable)
        ui.onNodeWithText("Wave").assertIsDisplayed()
        ui.onNodeWithContentDescription("Appearance").assertIsDisplayed()
        ui.onNodeWithContentDescription("Library").assertIsDisplayed()
    }
}
