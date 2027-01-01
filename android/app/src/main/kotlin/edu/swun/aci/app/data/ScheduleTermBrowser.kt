package edu.swun.aci.app.data

import edu.swun.aci.signer.SemesterSync
import kotlinx.coroutines.CancellationException

/**
 * Immutable UI snapshot for multi-semester schedule browsing (Spec #53).
 *
 * Keeps browsing state decoupled from the active/duty semester stored in [SemesterCache].
 */
data class TermBrowserState(
    val browsing: BrowsingUiState = BrowsingUiState.Idle,
    val browsingWeek: Int = 1,
    val termChoices: List<ScheduleTermChoice> = emptyList(),
    val activeTermId: String = "",
) {
    val previewedTermId: String?
        get() = when (val b = browsing) {
            BrowsingUiState.Idle -> null
            is BrowsingUiState.Loading -> b.termId
            is BrowsingUiState.Loaded -> b.termId
            is BrowsingUiState.EmptyUnpublished -> b.termId
            is BrowsingUiState.Error -> b.termId
        }

    val isPreviewing: Boolean
        get() = previewedTermId != null

    val loadedPreview: BrowsingUiState.Loaded?
        get() = browsing as? BrowsingUiState.Loaded

    val isRefreshingPreview: Boolean
        get() = (browsing as? BrowsingUiState.Loading)?.refreshing == true

    fun screenTermName(activeFallback: String): String {
        val target = previewedTermId ?: return activeFallback
        return termChoices.firstOrNull { it.id == target }?.label
            ?: ScheduleTermCatalog.labelFor(target)
    }
}

/**
 * Deep module owning multi-semester schedule browsing state, catalog merging,
 * cache/remote orchestration, stale-request guarding, and account-switch resets.
 *
 * Pure JVM-testable: decoupled from Android Activity and Compose lifecycle.
 */
class ScheduleTermBrowser(
    private val store: BrowsingScheduleStore,
    private val fetchSemester: suspend (term: String, maxWeek: Int) -> SemesterSync.Outcome,
    private val fetchTermIds: suspend () -> List<String> = { emptyList() },
    private val onActiveRefresh: () -> Unit = {},
    private val nowEpochMillis: () -> Long = { System.currentTimeMillis() },
    private val onStateChange: (TermBrowserState) -> Unit = {},
    private val admissionYearProvider: () -> Int? = { null },
    private val usernameProvider: () -> String? = { null },
) {
    var state: TermBrowserState = TermBrowserState()
        private set

    private var generation: Long = 0L
    private var catalogLoaded: Boolean = false
    private var gatewayTermIds: List<String> = emptyList()

    /** Update the active/duty term ID and recompute the merged choice catalog. */
    fun syncActiveTerm(activeTermId: String, activeTermLabel: String) {
        val cleanActive = activeTermId.trim()
        val choices = mergedChoices(cleanActive, activeTermLabel)
        update {
            it.copy(
                activeTermId = cleanActive,
                termChoices = choices,
            )
        }
    }

    /** Update the browsed week number without touching the active term's week. */
    fun setBrowsingWeek(week: Int) {
        update { it.copy(browsingWeek = week.coerceAtLeast(1)) }
    }

    /**
     * Refresh the selectable term catalog: immediately publishes local choices
     * (active + cached terms), then fetches gateway term IDs at most once per session.
     */
    suspend fun refreshCatalog(activeTermLabel: String, force: Boolean = false) {
        if (force) catalogLoaded = false
        val currentActive = state.activeTermId
        update {
            it.copy(termChoices = mergedChoices(currentActive, activeTermLabel))
        }
        if (catalogLoaded) return
        catalogLoaded = true
        val myGen = generation
        val ids = try {
            fetchTermIds()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        if (myGen != generation) return
        gatewayTermIds = ids
        update {
            it.copy(termChoices = mergedChoices(state.activeTermId, activeTermLabel))
        }
    }

    /**
     * Select a term to view on the schedule screen.
     * Selecting empty or the active term returns to [BrowsingUiState.Idle].
     */
    suspend fun selectTerm(
        termId: String,
        maxWeek: Int,
        activeTermLabel: String,
        initialWeek: Int = 1,
    ) {
        val term = termId.trim()
        val myGen = ++generation
        if (term.isEmpty() || term == state.activeTermId) {
            update {
                it.copy(
                    browsing = BrowsingUiState.Idle,
                    browsingWeek = 1,
                )
            }
            return
        }
        val requestedWeek = initialWeek.coerceIn(1, maxWeek.coerceIn(1, 30))
        var firstPublish = true
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = fetchSemester,
            nowEpochMillis = nowEpochMillis,
            fromAcademicSystem = ScheduleBrowsingSource.usesAcademic(term, state.activeTermId),
            isCurrent = { myGen == generation },
            publish = { next ->
                if (myGen == generation) {
                    update { previous ->
                        val week = if (firstPublish) requestedWeek else previous.browsingWeek
                        firstPublish = false
                        previous.copy(browsing = next, browsingWeek = week.clampedTo(next, maxWeek))
                    }
                }
            },
        )
        coordinator.select(term, maxWeek.coerceIn(1, 30), forceRefresh = false)
        if (myGen == generation) {
            update { it.copy(termChoices = mergedChoices(state.activeTermId, activeTermLabel)) }
        }
    }

    /**
     * Force-refresh the currently previewed term, bypassing the browsing cache.
     * When viewing the active term, delegates to [onActiveRefresh].
     */
    suspend fun refreshTerm(maxWeek: Int, activeTermLabel: String) {
        val previewing = state.previewedTermId
        if (previewing == null) {
            onActiveRefresh()
            return
        }
        val myGen = ++generation
        val coordinator = ScheduleBrowsingCoordinator(
            store = store,
            fetch = fetchSemester,
            nowEpochMillis = nowEpochMillis,
            fromAcademicSystem = ScheduleBrowsingSource.usesAcademic(previewing, state.activeTermId),
            isCurrent = { myGen == generation },
            publish = { next ->
                if (myGen == generation) {
                    update { previous ->
                        previous.copy(
                            browsing = next,
                            browsingWeek = previous.browsingWeek.clampedTo(next, maxWeek),
                        )
                    }
                }
            },
        )
        coordinator.select(previewing, maxWeek.coerceIn(1, 30), forceRefresh = true)
        if (myGen == generation) {
            update { it.copy(termChoices = mergedChoices(state.activeTermId, activeTermLabel)) }
        }
    }

    /**
     * Clear browsing cache and reset state on logout or account switch.
     * Increments the generation guard so any in-flight fetch cannot repopulate state.
     */
    fun clearOnAccountSwitch(clearActiveTerm: Boolean = true) {
        generation++
        catalogLoaded = false
        gatewayTermIds = emptyList()
        store.clearAll()
        update {
            TermBrowserState(
                browsing = BrowsingUiState.Idle,
                browsingWeek = 1,
                termChoices = emptyList(),
                activeTermId = if (clearActiveTerm) "" else it.activeTermId,
            )
        }
    }

    private fun Int.clampedTo(browsing: BrowsingUiState, fallbackMaxWeek: Int): Int =
        coerceIn(1, ((browsing as? BrowsingUiState.Loaded)?.maxWeek ?: fallbackMaxWeek).coerceIn(1, 30))

    private fun mergedChoices(activeId: String, activeLabel: String): List<ScheduleTermChoice> {
        val cached = runCatching { store.cachedTerms() }.getOrDefault(emptyList())
        return ScheduleTermCatalog.choices(
            gatewayTermIds = gatewayTermIds,
            activeTermId = activeId,
            activeTermLabel = activeLabel,
            cachedTermIds = cached,
            admissionYear = admissionYearProvider(),
            fallbackUsername = usernameProvider(),
        )
    }

    private fun update(transform: (TermBrowserState) -> TermBrowserState) {
        val next = transform(state)
        state = next
        onStateChange(next)
    }
}
