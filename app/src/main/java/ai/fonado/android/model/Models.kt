package ai.fonado.android.model

data class Membership(
    val id: String, val name: String, val role: String = "", val extension: String = "", val ready: Boolean = false,
    val addressBook: AddressBookStatus = AddressBookStatus()
)
data class TeamMember(val id: String, val name: String, val email: String = "", val number: String = "", val presence: String = "", val picture: String? = null, val role: String = "", val isSelf: Boolean = false, val mobile: String = "", val position: String = "", val availabilityText: String = "", val devices: List<PersonalDevice> = emptyList(), val callCount: Int = 0, val peerNumber: String? = null, val peerUserId: String? = null)
data class ContactNumber(val label: String, val number: String)
data class DeviceContact(val id: String, val name: String, val numbers: List<ContactNumber>)
data class Favorite(val id: String, val name: String, val number: String, val role: String = "", val groupId: String = "general")
data class FavoriteGroup(val id: String, val name: String)
data class HistoryEntry(val id: String, val name: String, val number: String, val direction: String, val timestamp: Long, val duration: Int = 0, val missed: Boolean = false)
data class CallProfile(val id: String, val name: String, val active: Boolean = false, val deviceIds: List<String>? = null)
data class PersonalDevice(val id: String, val name: String, val enabled: Boolean = true, val status: String = "")
data class WorkSchedule(val id: String, val name: String)
data class AudioRoute(val id: String, val name: String, val selected: Boolean = false)
data class DiagnosticEvent(val timestamp: Long, val category: String, val message: String)
data class SipTrace(val timestamp: Long, val direction: String, val text: String)
data class AudioStatistics(val codec: String = "", val sampleRate: Int = 0, val downloadKbps: Float = 0f, val uploadKbps: Float = 0f, val lossPercent: Float = 0f, val jitterMs: Float = 0f)
data class CallTeam(val id: String, val name: String, val paused: Boolean = false, val canPause: Boolean = false)
data class Forwarding(val mode: String = "off", val target: String = "", val externalAvailable: Boolean = false, val revision: Int = 0)
data class SipConfiguration(
    val server: String, val domain: String, val username: String, val authenticationName: String,
    val password: String, val port: Int = 5061, val stunServer: String = "", val stunPort: Int = 3478,
    val turnServer: String = "", val turnPort: Int = 3478, val turnUsername: String = "", val turnPassword: String = "",
    val turnTransport: String = "TCP", val iceEnabled: Boolean = true, val turnEnabled: Boolean = false,
    val forceTurn: Boolean = false, val tenantId: String = "", val deviceId: String = ""
)
data class ActiveCall(
    val id: String, val name: String, val number: String, val incoming: Boolean, val status: String,
    val connectedAt: Long = 0, val held: Boolean = false, val muted: Boolean = false, val tenantId: String? = null
)
data class TelephonyState(val registration: String = "Nicht verbunden", val call: ActiveCall? = null, val consultation: ActiveCall? = null, val speaker: Boolean = false, val error: String? = null, val audioRoutes: List<AudioRoute> = emptyList(), val diagnostics: List<DiagnosticEvent> = emptyList(), val audioStatistics: AudioStatistics? = null, val sipCaptureEnabled: Boolean = false, val sipMessages: List<SipTrace> = emptyList())
data class AppState(
    val loading: Boolean = false, val signedIn: Boolean = false, val email: String = "", val userId: String = "",
    val accountName: String = "", val codeSent: Boolean = false, val message: String? = null,
    val memberships: List<Membership> = emptyList(), val selectedTenantId: String? = null,
    val team: List<TeamMember> = emptyList(), val contacts: List<DeviceContact> = emptyList(),
    val contactsPermission: Boolean = false, val favorites: List<Favorite> = emptyList(),
    val favoriteGroups: List<FavoriteGroup> = listOf(FavoriteGroup("ungrouped", "Allgemein")),
    val favoriteSyncMessage: String? = null, val history: List<HistoryEntry> = emptyList(),
    val profiles: List<CallProfile> = emptyList(), val callTeams: List<CallTeam> = emptyList(),
    val availabilityLabel: String = "Verfügbar", val availabilityEditable: Boolean = false,
    val forwarding: Forwarding = Forwarding(), val sipConfiguration: SipConfiguration? = null,
    val telephony: TelephonyState = TelephonyState(), val networkLabel: String = "Netzwerk prüfen",
    val startTab: String = "Favoriten", val deletionReceipt: String? = null,
    val passwordConfigured: Boolean = false, val passwordManaged: Boolean = false,
    val ownDevices: List<PersonalDevice> = emptyList(), val standaloneDevices: List<PersonalDevice> = emptyList(),
    val schedules: List<WorkSchedule> = emptyList(), val workMode: String = "all", val scheduleId: String? = null,
    val presenceDescription: String = "", val presenceValidUntil: Long? = null, val doNotDisturb: Boolean = false,
    val backgroundCallsReady: Boolean = false, val pendingDialNumber: String? = null, val dialRequestId: Long = 0,
    val historyDirectoryGeneration: Long = 0
) {
    val currentMembership: Membership? get() = memberships.firstOrNull { it.id == selectedTenantId }
}

sealed interface AppAction {
    data class RequestCode(val email: String) : AppAction
    data class SignInCode(val email: String, val code: String, val remember: Boolean = true) : AppAction
    data class SignInPassword(val email: String, val password: String, val remember: Boolean = true) : AppAction
    data class SetPassword(val password: String) : AppAction
    data object SignOut : AppAction
    data object Refresh : AppAction
    data class SelectTenant(val id: String) : AppAction
    data class Dial(val number: String, val name: String = "") : AppAction
    data class PrepareDial(val number: String) : AppAction
    data object Answer : AppAction
    data object Decline : AppAction
    data object EndCall : AppAction
    data object ToggleMute : AppAction
    data object ToggleHold : AppAction
    data object ToggleSpeaker : AppAction
    data class SelectAudioRoute(val id: String) : AppAction
    data class SetSipCapture(val enabled: Boolean) : AppAction
    data object ClearSipMessages : AppAction
    data class Dtmf(val digit: Char) : AppAction
    data class Transfer(val number: String, val attended: Boolean = false) : AppAction
    data object CompleteTransfer : AppAction
    data object CancelTransfer : AppAction
    data class AddFavorite(val favorite: Favorite) : AppAction
    data class RemoveFavorite(val id: String) : AppAction
    data class SaveFavorite(val favorite: Favorite) : AppAction
    data class MoveFavorite(val id: String, val groupId: String, val index: Int) : AppAction
    data class AddGroup(val name: String) : AppAction
    data class RenameGroup(val id: String, val name: String) : AppAction
    data class DeleteGroup(val id: String) : AppAction
    data class MoveGroup(val id: String, val index: Int) : AppAction
    data class SaveForwarding(val mode: String, val target: String) : AppAction
    data class SelectProfile(val id: String) : AppAction
    data class SaveProfiles(val profiles: List<CallProfile>, val activeProfileId: String) : AppAction
    data class SetAvailability(val mode: String) : AppAction
    data class SavePresence(val state: String, val description: String, val validUntil: Long?) : AppAction
    data class SetWorkMode(val mode: String, val scheduleId: String? = null) : AppAction
    data class PauseCallTeam(val id: String, val paused: Boolean) : AppAction
    data class PauseCallTeamUntil(val id: String, val until: Long?) : AppAction
    data class DeleteHistory(val ids: List<String> = emptyList(), val clearAll: Boolean = false) : AppAction
    data class SaveOwnName(val name: String) : AppAction
    data class SetStartTab(val tab: String) : AppAction
    data class DeleteAccount(val emailConfirmation: String) : AppAction
    data object RequestContacts : AppAction
    data object ClearMessage : AppAction
}
