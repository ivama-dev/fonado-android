package ai.fonado.android.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import ai.fonado.android.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Actual Android Compose UI with no network, native SIP engine or production account. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h800dp-notnight-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FonadoRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun renderTabsAndDispatchDialOnlyAfterExplicitCall() {
        val actions = mutableListOf<AppAction>()
        compose.setContent { FonadoApp(fixture(), actions::add) }
        screenshot("light-favorites")
        for (tab in listOf("Anrufliste", "Wählen", "Kontakte", "Team")) {
            compose.onNodeWithContentDescription(tab).performClick()
            screenshot("light-" + tab.lowercase())
        }
        assertTrue(actions.none { it is AppAction.Dial })
        compose.onNodeWithContentDescription("Wählen").performClick()
        compose.onNodeWithContentDescription("1").performScrollTo().performClick()
        compose.onNodeWithContentDescription("0").performScrollTo().performClick()
        compose.onNodeWithContentDescription("1").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Nummer anrufen").performScrollTo().performClick()
        assertEquals("101", actions.filterIsInstance<AppAction.Dial>().single().number)
        screenshot("light-dial-101")
        compose.onNodeWithContentDescription("Einstellungen").performClick()
        screenshot("light-settings")
        compose.onNodeWithText("Fonado-Konto").performClick()
        screenshot("light-account")
    }

    @Test fun signedOutShowsPermissionAndLoginInsteadOfPretendingToBeReady() {
        val actions = mutableListOf<AppAction>()
        compose.setContent { FonadoApp(AppState(), actions::add) }
        screenshot("signed-out-dialpad")
        compose.onNodeWithContentDescription("Nummer anrufen").performScrollTo().assertIsNotEnabled()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Mit Fonado-Konto anmelden"))
        compose.onNodeWithText("Mit Fonado-Konto anmelden").performClick()
        compose.onNodeWithText("Willkommen bei Fonado").assertExists()
        assertTrue(actions.none { it is AppAction.Dial || it is AppAction.RequestCode })
        screenshot("signed-out-account")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-notnight-xhdpi")
    fun narrowScreenLargeTypeCanScrollToAndUseDialpad() {
        val actions = mutableListOf<AppAction>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.6f)) {
                FonadoApp(fixture().copy(startTab = "Wählen"), actions::add)
            }
        }
        screenshot("narrow-large-type")
        compose.onNodeWithContentDescription("1").performScrollTo().performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Nummer anrufen"))
        compose.onNodeWithContentDescription("Nummer anrufen").performClick()
        assertEquals("1", actions.filterIsInstance<AppAction.Dial>().single().number)
    }

    @Test
    @Config(qualifiers = "w320dp-h720dp-notnight-xhdpi")
    fun companyAddressBookOpensContactActionsAtLargeType() {
        val actions = mutableListOf<AppAction>()
        val requests = mutableListOf<String>()
        val flags = AddressBookStatus(enabled = true, configured = true, resolveIncoming = true)
        val contact = AddressBookContact(
            "partner-1797", "Testorganisation, Anita Beispiel", "anita+buero@example.invalid", "Testorganisation",
            listOf(ContactNumber("Festnetz", "+43 1234567"), ContactNumber("Handy", "+43 6761234567")),
            firstName = "Anita", lastName = "Beispiel", website = "https://example.invalid/odoo/contacts/1797"
        )
        val directory = object : AddressBookDirectory {
            override suspend fun addressBookStatus(userId: String, tenantId: String): AddressBookStatus {
                assertEquals("test-user", userId)
                assertEquals("test-tenant", tenantId)
                return flags
            }

            override suspend fun searchAddressBook(userId: String, tenantId: String, query: String): AddressBookResult {
                requests += "$userId/$tenantId/$query"
                return AddressBookResult(listOf(contact), truncated = false)
            }
        }
        val account = mutableStateOf(fixture().let { initial ->
            initial.copy(memberships = listOf(initial.memberships.single().copy(addressBook = flags), Membership("other", "Andere Firma")))
        })
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.5f)) {
                FonadoApp(account.value, actions::add, directory)
            }
        }
        compose.onNodeWithContentDescription("Kontakte").performClick()
        compose.onNodeWithText("Adressbuch").performClick()
        val field = compose.onNode(hasSetTextAction())
        field.performTextInput("A")
        compose.onNodeWithText("Adressbuch durchsuchen").assertExists()
        assertTrue(requests.isEmpty())
        field.performTextInput("nita")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Anita Beispiel").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("test-user/test-tenant/Anita"), requests)
        compose.onNodeWithText("Testorganisation").assertExists()
        screenshot("narrow-large-type-addressbook")
        compose.onNodeWithText(contact.email).performScrollTo().performClick()
        val email = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO, email.action)
        assertEquals("mailto:anita%2Bbuero@example.invalid", email.dataString)
        compose.onNodeWithContentDescription("Festnetz +43 1234567 anrufen").performScrollTo().performClick()
        assertEquals(AppAction.Dial("+43 1234567", "Testorganisation, Anita Beispiel"), actions.last())
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("In Odoo öffnen"))
        compose.onNodeWithText("In Odoo öffnen").performClick()
        val website = shadowOf(compose.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, website.action)
        assertEquals(contact.website, website.dataString)

        compose.runOnIdle { account.value = account.value.copy(selectedTenantId = "other") }
        compose.onNodeWithText("Anita Beispiel").assertDoesNotExist()
        compose.onNodeWithContentDescription("Zurück").performClick()
        compose.onNodeWithText("Adressbuch").assertDoesNotExist()
    }

    @Test fun historyShowsDirectoryNameAndKeepsOriginalDialNumber() {
        val actions = mutableListOf<AppAction>()
        val requests = mutableListOf<Pair<HistoryAddressBookScope, String>>()
        val flags = AddressBookStatus(enabled = true, configured = true, resolveIncoming = true)
        val number = "0043 676-1234567"
        val name = "Anita Beispiel"
        val initial = fixture()
        val state = initial.copy(
            memberships = listOf(initial.memberships.single().copy(addressBook = flags)),
            history = listOf(HistoryEntry("history-1", number, number, "outgoing", 1_795_000_000_000L))
        )
        val directory = object : AddressBookDirectory, HistoryAddressBook {
            override suspend fun addressBookStatus(userId: String, tenantId: String) = flags

            override suspend fun searchAddressBook(userId: String, tenantId: String, query: String): AddressBookResult =
                error("History should use exact phone lookup")

            override suspend fun lookupHistoryAddressBook(scope: HistoryAddressBookScope, number: String): String? {
                requests += scope to number
                return name
            }
        }
        compose.setContent { FonadoApp(state, actions::add, directory) }
        compose.onNodeWithContentDescription("Anrufliste").performClick()
        val row = compose.onNode(hasText(name) and hasClickAction())
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(name) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        row.assertIsDisplayed().performClick()
        assertEquals(AppAction.Dial(number, number), actions.filterIsInstance<AppAction.Dial>().single())

        compose.onNodeWithContentDescription("Details zu $name").performClick()
        compose.onNodeWithText("Ausgehender Anruf").assertExists()
        compose.onNode(hasText(name) and !hasClickAction()).assertIsDisplayed()
        assertEquals(listOf(HistoryAddressBookScope("test-user", "test-tenant", 0L) to "+436761234567"), requests)
    }

    @Test
    // Robolectric issue8460: platform-width dialogs with TextField oscillate at widths>320dp.
    // Keep this real dialog test at the supported320dp width; other screen tests remain360dp.
    @Config(qualifiers = "w320dp-h800dp-night-xhdpi")
    fun darkThemeRendersRealTeamAndProfileControls() {
        val actions = mutableListOf<AppAction>()
        compose.setContent { FonadoApp(fixture().copy(startTab = "Team"), actions::add) }
        screenshot("dark-team")
        compose.onNodeWithContentDescription("Einstellungen").performClick()
        compose.onNodeWithText("Anrufprofile & Rufteams").performScrollTo().performClick()
        screenshot("dark-profiles")
        compose.onNodeWithText("Profil anlegen").performScrollTo().performClick()
        compose.onNodeWithText("Neues Profil").assertExists()
        screenshot("dark-profile-editor")
        assertTrue(actions.isEmpty())
    }

    @Test fun sipCaptureDefaultsOffAndRequiresExplicitOptIn() {
        val actions = mutableListOf<AppAction>()
        val current = mutableStateOf(fixture())
        compose.setContent { FonadoApp(current.value, actions::add) }
        compose.onNodeWithContentDescription("Einstellungen").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Verbindungsdetails"))
        compose.onNodeWithText("Verbindungsdetails").performClick()
        compose.onNodeWithText("SIP-Meldungen").performClick()
        compose.onNodeWithContentDescription("SIP-Mitschnitt aktiv").assertIsOff()
        assertTrue(actions.none { it is AppAction.SetSipCapture })
        compose.onNodeWithContentDescription("SIP-Mitschnitt aktiv").performClick()
        assertEquals(AppAction.SetSipCapture(true), actions.last())
        val packet = "INVITE sip:101@example.invalid SIP/2.0\nAuthorization: [ausgeblendet]"
        compose.runOnIdle {
            current.value = current.value.copy(telephony = current.value.telephony.copy(
                sipCaptureEnabled = true, sipMessages = listOf(SipTrace(1_795_000_000_000L, "Senden", packet))))
        }
        compose.onNodeWithContentDescription("SIP-Mitschnitt aktiv").assertIsOn()
        compose.onNodeWithText(packet).assertExists()
        screenshot("light-sip-messages")
        compose.onNodeWithContentDescription("SIP-Meldungen löschen").performClick()
        assertEquals(AppAction.ClearSipMessages, actions.last())
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        compose.runOnUiThread {
            // PixelCopy waits for a hardware draw that host-side Robolectric does not schedule.
            // Draw the same attached Android view into its native Canvas instead.
            val view = WindowInspector.getGlobalWindowViews().lastOrNull { it.isShown && it.width > 0 && it.height > 0 }
                ?: compose.activity.window.decorView
            check(view.width > 0 && view.height > 0)
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            val output = File("build/reports/fonado-ui/$name.png")
            output.parentFile!!.mkdirs()
            output.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }

    private fun fixture() = AppState(
        signedIn = true, email = "android-test@example.invalid", userId = "test-user", accountName = "Testperson",
        memberships = listOf(Membership("test-tenant", "Fonado Testfirma", extension = "100", ready = true)),
        selectedTenantId = "test-tenant", networkLabel = "WLAN",
        sipConfiguration = SipConfiguration("sip.example.invalid", "sip.example.invalid", "100", "100", "synthetic-test-only"),
        telephony = TelephonyState(registration = "Registriert"),
        favoriteGroups = listOf(FavoriteGroup("ungrouped", "Allgemein"), FavoriteGroup("office", "Büro")),
        favorites = listOf(Favorite("team:test-tenant:test-colleague", "Testkontakt", "101", "Intern", "ungrouped")),
        team = listOf(TeamMember("test-colleague", "Testkontakt", "colleague@example.invalid", "101", "idle")),
        profiles = listOf(CallProfile("standard", "Standard", active = true)),
        ownDevices = listOf(PersonalDevice("test-device", "Fonado auf Android"))
    )
}
