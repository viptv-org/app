package org.viptv.app.state

import org.viptv.app.components.NextEpisodes
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.engine.wire.HomeBrowseAction
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.AddonFailure
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.DetailSnapshot
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LiveGuide
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery
import org.viptv.engine.wire.SourceCandidate
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.crash.CrashReport

// One Reconfigure request: the link while it is being fetched, the QR/address once the server answered, or the failure.
data class AddonConfigureRequest(val addon: String, val name: String, val link: String? = null,
    val expiresInSeconds: Long = 300L, val failure: String? = null)

enum class Screen { Connect, RecoveryCodes, Profiles, ProfilePin, ProfileEdit, Home, Discover, Movies, Series, Anime, Calendar, Search, Details, Sources, Player, Live, Library, History, Settings,
    ContinueWatching, Downloads }
data class ApplicationState(
    val starting: Boolean = false,
    val startupRetryable: Boolean = false,
    val recoveryKit: RecoveryKit? = null,
    val profileSetup: ProfileSetup? = null,
    val registrationEnabled: Boolean = true,
    val screen: Screen = Screen.Connect,
    val navBack: List<BackEntry> = emptyList(),
    val navForward: List<BackEntry> = emptyList(),
    val settingsEntrySection: String? = null,
    val settingsAddonTarget: String? = null,
    val configurableAddons: Set<String> = emptySet(),
    val addonsReorderable: Boolean = false,
    val addonConfigure: AddonConfigureRequest? = null,
    val settingsPage: SettingsPage? = null,
    val settingsReturnsToPlayer: Boolean = false,
    val busy: Boolean = false,
    val mutations: PendingMutations = PendingMutations(),
    val savedOverrides: Map<String, Boolean> = emptyMap(),
    val error: String? = null,
    val errorCode: String? = null,
    val updateRequired: Boolean = false,
    val backendUnreachableSince: Long? = null,
    val backendRetrySeconds: Int = 0,
    val profiles: List<Profile> = emptyList(),
    val profileToOpen: String? = null,
    val profileToEdit: String? = null,
    val accountDevices: AccountDevices? = null,
    val devicesRetryable: Boolean = true,
    val accountIdentity: AccountIdentity? = null,
    val signInCode: SignInCodeState? = null,
    val passkeySignIn: Boolean = false,
    val serverRegistrationEnabled: Boolean? = null,
    val serverRegistrationUnread: Boolean = false,
    val serverRegistrationAsked: Boolean = false,
    val newRecoveryCode: NewRecoveryCode? = null,
    val manageAccount: Boolean = false,
    val manageIntegrations: Boolean? = null,
    val manageOwnAccount: Boolean? = null,
    val accountOwner: Boolean = false,
    val accountRole: String = "member",
    val accountAccess: AccountAccess? = null,
    val accountAccessRead: PartRead = PartRead.Reading,
    val profileManagement: ProfileManagement? = null,
    val parentSettings: ProfileManagement? = null,
    val parentControls: Map<String, ParentProfileControls> = emptyMap(),
    val parentControlsAsked: Set<String> = emptySet(),
    val parentTitles: ParentTitlesState? = null,
    val vodMatches: VodMatchesState? = null,
    val parentSettingsNotice: String? = null,
    val parentSettingsSaved: Long = 0,
    val profileApprovals: Int? = null,
    val profilePageSaved: Long = 0,
    val policyRefreshNeeded: Boolean = false,
    val listingRules: Long = 0,
    val listedUnder: Map<Screen, Long> = emptyMap(),
    val listAnswers: Map<Screen, ListQuestion> = emptyMap(),
    val managingProfiles: Boolean = false,
    val profilesFromHome: Boolean = false,
    val selectedProfile: String? = null,
    val leavePinFrom: String? = null,
    val householdPinTitle: String? = null,
    val home: HomeSnapshot? = null,
    val summaryCardsRead: SummaryCardsRead = SummaryCardsRead(),
    val homeRowBusy: Set<String> = emptySet(),
    val homeRowErrors: Map<String, String> = emptyMap(),
    val wholeLists: Set<HomeBrowseAction> = emptySet(),
    val continueWatchingRead: ContinueWatchingRead? = null,
    // The page's own first load; an unrelated action's failure stays in `error` and never becomes this page state.
    val continueWatchingError: String? = null,
    val continueWatchingPageError: String? = null,
    val continueUndo: ContinueUndo? = null,
    val myListUndo: MyListUndo? = null,
    val notice: AppNotice? = null,
    val playerNotice: AppNotice? = null,
    val waitNotice: org.viptv.app.player.PlaybackWaitNotice? = null,
    val continueNext: NextEpisodes = NextEpisodes.Empty,
    val results: List<Card> = emptyList(),
    val searchRows: List<SearchResultRow> = emptyList(),
    val library: List<Card> = emptyList(),
    val favoriteKeys: Set<Pair<String, String>>? = null,
    val libraryMembership: org.viptv.engine.wire.LibraryMembershipSnapshot? = null,
    val libraryQuery: org.viptv.engine.wire.LibraryQuery = defaultLibraryQuery(),
    val libraryPage: org.viptv.engine.wire.LibrarySnapshot? = null,
    val libraryPageError: String? = null,
    val browseQuery: BrowseQuery = BrowseQuery("movie"),
    val browseControls: DiscoveryControls? = null,
    val discoveryMediaTypes: List<String>? = null,
    val browseCards: List<Card> = emptyList(),
    val browseAsked: Pair<Screen, BrowseQuery>? = null,
    val browseNext: String? = null,
    val browseFailures: List<AddonFailure> = emptyList(),
    val browsePageError: String? = null,
    val homeGenres: HomeGenres? = null,
    val livePage: LivePage? = null,
    val livePageError: String? = null,
    val liveRecent: List<LiveChannel> = emptyList(),
    val liveQuery: LiveQuery = LiveQuery(offset = 0),
    val liveGuides: Map<String, LiveGuide> = emptyMap(),
    val liveGuideChannel: String? = null,
    val liveGuideLoading: Boolean = false,
    val liveFavorites: Set<String> = emptySet(),
    val liveFavoritesAvailable: Boolean = false,
    val liveFavoritesCanRetry: Boolean = false,
    val liveFavoriteError: String? = null,
    val liveFavoritesOnly: Boolean = false,
    val liveSetupReturnFocus: Boolean = false,
    val liveOrganize: LiveOrganizeState = LiveOrganizeState(),
    val calendarType: String = org.viptv.app.features.calendar.CALENDAR_DEFAULT_TYPE,
    val calendarWeek: Int = 0,
    val calendarMonth: Int = 0,
    val calendarMonthLabel: String? = null,
    val calendarUseWeek: Boolean = false,
    val calendarFilter: org.viptv.app.features.calendar.CalendarFilter = org.viptv.app.features.calendar.CALENDAR_DEFAULT_FILTER,
    val calendarAvailable: Boolean = true,
    val calendarDays: List<org.viptv.app.features.calendar.CalendarDay> = emptyList(),
    val calendarEntries: List<org.viptv.app.features.calendar.CalendarEntry> = emptyList(),
    val calendarSources: Set<org.viptv.app.features.calendar.CalendarSource>? = null,
    val calendarEpisode: Card? = null,
    val searchTerm: String = "",
    val searchFilters: Set<String> = emptySet(),
    val searchFocusResults: Boolean = false,
    val systemSearch: Long = 0,
    val recentSearches: List<String> = emptyList(),
    val trendingSearches: List<String> = emptyList(),
    val pendingDetailSeason: Long? = null,
    val detailReturnScreen: Screen = Screen.Home,
    val playTapTitle: Card? = null,
    val detailFailure: String? = null,
    val detailRetryable: Boolean = true,
    val detail: DetailSnapshot? = null,
    val episodeFiller: EpisodeFiller? = null,
    val detailFailures: List<AddonFailure> = emptyList(),
    val detailShell: Boolean = false,
    val detailFocus: DetailFocus? = null,
    val pickedDetailSeason: Pair<String, Long>? = null,
    val titleVisit: Long = 0,
    val detailSourcePreview: DetailSourcePreview? = null,
    val detailLoadingOffset: Long? = null,
    val detailPageError: String? = null,
    val detailPageRetryOffset: Long? = null,
    val detailHistory: List<DetailVisit> = emptyList(),
    val localMode: Boolean = false,
    val sessionNotice: String? = null,
    val devicePairing: DevicePairingDisplay? = null,
    val plugins: List<org.viptv.engine.wire.PluginDescriptor> = emptyList(),
    val profileConfiguration: org.viptv.engine.wire.ProfileConfiguration? = null,
    val profileConfigurationRead: PartRead = PartRead.Reading,
    val addons: List<IntegrationConnection> = emptyList(),
    val addonsLoaded: Boolean = false,
    val addonLogos: Map<String, String> = emptyMap(),
    val addonTracking: Map<String, AddonTrackingStatus> = emptyMap(),
    val preferences: PreferencesSnapshot? = null,
    val preferencesSaved: PreferencesSnapshot? = null,
    val preferencesError: String? = null,
    val sourceIntegrations: SourceIntegrationSnapshot = SourceIntegrationSnapshot(),
    val sourceIntegrationsLoaded: Boolean = false,
    val sourceIntegrationError: String? = null,
    val xtreamConnections: List<XtreamConnection>? = null,
    val xtreamConnectionsError: String? = null,
    val xtreamDefaultLive: Long? = null,
    val xtreamNotice: String? = null,
    val gateways: GatewaySnapshot? = null,
    val gatewaysError: String? = null,
    val gatewayChecks: Map<String, GatewayCheck> = emptyMap(),
    val gatewayGrants: Map<String, List<Long>> = emptyMap(),
    val enabledAddonIds: Set<String> = emptySet(),
    val sourceTitle: Card? = null,
    val sourcesStartOver: Boolean = false,
    val sourceReturnScreen: Screen = Screen.Home,
    val playerReturn: Screen = Screen.Home,
    val sources: List<SourceCandidate> = emptyList(),
    val sourceProducers: List<org.viptv.app.connection.SourceProducerOutcome> = emptyList(),
    val sourceGroups: org.viptv.app.connection.SourceGroups = org.viptv.app.connection.SourceGroups(),
    val torrentOnlySources: Int = 0,
    val sourceListOwner: SourceListOwner? = null,
    val sourcesForDownload: Boolean = false,
    val sourcesForCast: Boolean = false,
    val downloadableSources: Map<String, String?> = emptyMap(),
    val streamedSources: Set<String> = emptySet(),
    val downloadedSources: Map<String, String> = emptyMap(),
    val pickerDownload: String? = null,
    val findingSources: Boolean = false,
    val playerSources: Boolean = false,
    val playingSource: SourceCandidate? = null,
    val openingSource: SourceCandidate? = null,
    val pendingAction: String? = null,
    val bestMatch: BestMatchSession? = null,
    val fallbackNotice: BestMatchFallback? = null,
    val openFailure: OpenFailure? = null,
    val failedOpens: List<String> = emptyList(),
    val audioNotice: String? = null,
    val openingStage: String? = null,
    val startup: StartupProgress? = null,
    val playback: PlaybackInput? = null,
    val liveReconnecting: Boolean = false,
    val playbackFailure: PlaybackFailure? = null,
    val playbackSegments: PlaybackSegments = PlaybackSegments(),
    val nextEpisode: Card? = null,
    val nextEpisodeStatus: org.viptv.engine.wire.ContinuationStatus? = null,
    val nextEpisodeLoading: Boolean = false,
    val nextEpisodePreparation: NextEpisodePreparation? = null,
    val playbackSeason: List<Card> = emptyList(),
    val paused: Boolean = false,
    val playbackEnded: Boolean = false,
    val presentation: PlayerFact.Presentation? = null,
    val history: List<HistoryDisplay> = emptyList(),
    val pendingCrashReport: CrashReport? = null,
    val downloads: List<org.viptv.app.downloads.DownloadItem> = emptyList(),
    val offline: Boolean = false,
    val offlineCause: OfflineCause = OfflineCause.ServerUnreachable,
    val offlineSession: Boolean = false,
    val offlineRetrying: Boolean = false,
    val lastProfile: Profile? = null,
)

val ApplicationState.currentProfile: Profile?
    get() = profiles.find { it.id == selectedProfile } ?: lastProfile?.takeIf { selectedProfile == null }

val ApplicationState.offlinePicker: Boolean get() = offline && !localMode

val ApplicationState.pickerProfiles: List<Profile>
    get() = if (offlinePicker && profiles.isEmpty()) listOfNotNull(lastProfile) else profiles

// A page that drops the catalog it cached keeps what belongs to the session: where Back goes, the settings page,
// the account reads, the add-ons, the preferences and the writes in flight.
internal fun ApplicationState.keepShell(): ApplicationState = ApplicationState(
    navBack = navBack, navForward = navForward,
    settingsEntrySection = settingsEntrySection, settingsAddonTarget = settingsAddonTarget, settingsPage = settingsPage, settingsReturnsToPlayer = settingsReturnsToPlayer,
    configurableAddons = configurableAddons, addonsReorderable = addonsReorderable, addonConfigure = addonConfigure,
    mutations = mutations,
    accountIdentity = accountIdentity, serverRegistrationEnabled = serverRegistrationEnabled,
    serverRegistrationUnread = serverRegistrationUnread, serverRegistrationAsked = serverRegistrationAsked, accountDevices = accountDevices, devicesRetryable = devicesRetryable,
    sessionNotice = sessionNotice,
    localMode = localMode,
    manageAccount = manageAccount, accountOwner = accountOwner, accountRole = accountRole, accountAccess = accountAccess,
    accountAccessRead = accountAccessRead, manageIntegrations = manageIntegrations, manageOwnAccount = manageOwnAccount,
    addons = addons, addonLogos = addonLogos, addonTracking = addonTracking, enabledAddonIds = enabledAddonIds, plugins = plugins,
    preferences = preferences, preferencesSaved = preferencesSaved, preferencesError = preferencesError, profileConfiguration = profileConfiguration,
    profileConfigurationRead = profileConfigurationRead,
    discoveryMediaTypes = discoveryMediaTypes,
    sourceIntegrations = sourceIntegrations, sourceIntegrationsLoaded = sourceIntegrationsLoaded, sourceIntegrationError = sourceIntegrationError,
    xtreamConnections = xtreamConnections, xtreamConnectionsError = xtreamConnectionsError, xtreamDefaultLive = xtreamDefaultLive, xtreamNotice = xtreamNotice,
    gateways = gateways, gatewaysError = gatewaysError, gatewayChecks = gatewayChecks, gatewayGrants = gatewayGrants,
    updateRequired = updateRequired, backendUnreachableSince = backendUnreachableSince,
    backendRetrySeconds = backendRetrySeconds,
    pendingCrashReport = pendingCrashReport,
    downloads = downloads, offline = offline, offlineCause = offlineCause, offlineSession = offlineSession, offlineRetrying = offlineRetrying,
)

internal val ApplicationState.availableDiscoveryTypes: List<String>
    get() {
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<String>()
        fun add(raw: String) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty() && seen.add(trimmed.lowercase())) result += trimmed
        }
        browseControls?.availableTypes()?.forEach(::add)
        discoveryMediaTypes?.forEach(::add)
        home?.rows.orEmpty().forEach { row -> row.pageQuery()?.type?.let(::add) }
        return result
    }

internal val Screen.browseType: String?
    get() = when (this) {
        Screen.Movies -> "movie"
        Screen.Series -> "series"
        Screen.Anime -> "anime"
        else -> null
    }

internal fun ApplicationState.defaultDiscoverType(): String =
    availableDiscoveryTypes.firstOrNull() ?: "movie"

internal val ApplicationState.animeAvailable: Boolean
    get() {
        val controls = browseControls
        if (controls != null) return controls.hasMediaType("anime")
        val knownTypes = discoveryMediaTypes
        if (knownTypes != null) return knownTypes.any { it.equals("anime", ignoreCase = true) }
        if (home?.rows.orEmpty().any { it.pageQuery()?.type.equals("anime", ignoreCase = true) }) return true
        return profileConfiguration == null
    }

internal fun ApplicationState.detailsPending(): Boolean =
    (detail == null || detailShell) && error == null && detailFailure == null && playTapTitle != null

internal fun ApplicationState.detailsBusy(): Boolean =
    detailsPending() || (busy && screen == Screen.Details && (detail == null || detailShell))

internal fun ApplicationState.isSaved(card: Card?): Boolean {
    card ?: return false
    savedOverrides[cardLookupKey(card)]?.let { return it }
    libraryMembership?.let { return it.containsCard(card) }
    // Only an exact saved lookup may match a card with a metadata origin; older hosts send no membership.
    if (card.metadata_origin != null) return savedCardsContain(library, card)
    val identity = card.parent_identity ?: card.identity
    return favoriteKeys?.contains(identity.kind to identity.id) ?: savedCardsContain(library, card)
}
