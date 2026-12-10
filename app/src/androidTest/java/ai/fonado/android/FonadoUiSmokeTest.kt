package ai.fonado.android

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.fonado.android.model.*
import ai.fonado.android.ui.FonadoApp
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic data exists only in the test APK, never in the installed Fonado app. */
@RunWith(AndroidJUnit4::class)
class FonadoUiSmokeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun signedOutExplainsLoginAndDoesNotPlaceACall() {
        val actions = mutableListOf<AppAction>()
        compose.setContent { FonadoApp(AppState(), actions::add) }
        compose.onNodeWithContentDescription("Wählen, ausgewählt").assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Mit Fonado-Konto anmelden"))
        compose.onNodeWithText("Mit Fonado-Konto anmelden").assertExists()
        assertTrue(actions.none { it is AppAction.Dial })
        screenshot("signed-out")
    }

    @Test fun allFiveTabsRenderAndDialpadUsesRealAction() {
        val actions = mutableListOf<AppAction>()
        val state = AppState(signedIn = true, email = "android-test@example.invalid", userId = "test-user",
            accountName = "Testperson", memberships = listOf(Membership("test", "Fonado Testfirma", extension = "100", ready = true)),
            selectedTenantId = "test", networkLabel = "WLAN", sipConfiguration = SipConfiguration("sip.example.invalid", "sip.example.invalid", "100", "100", "synthetic-test-only"), telephony = TelephonyState(registration = "Registriert"),
            favorites = listOf(Favorite("test-contact", "Testkontakt", "101", groupId = "ungrouped")),
            team = listOf(TeamMember("test-colleague", "Testkontakt", "colleague@example.invalid", "101", "idle")))
        compose.setContent { FonadoApp(state, actions::add) }
        screenshot("favorites")
        for (label in listOf("Anrufliste", "Wählen", "Kontakte", "Team")) {
            compose.onNodeWithContentDescription(label).performClick()
            compose.waitForIdle()
            screenshot(label.lowercase())
        }
        assertTrue(actions.none { it is AppAction.Dial })
        compose.onNodeWithContentDescription("Wählen").performClick()
        compose.onNodeWithContentDescription("1").performScrollTo().performClick()
        compose.onNodeWithContentDescription("0").performScrollTo().performClick()
        compose.onNodeWithContentDescription("1").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Nummer anrufen").performScrollTo().performClick()
        assertTrue(actions.filterIsInstance<AppAction.Dial>().single().number == "101")
        screenshot("waehlen-101")
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val output = File(target.getExternalFilesDir(null), "screenshots/$name.png")
        output.parentFile!!.mkdirs()
        output.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
