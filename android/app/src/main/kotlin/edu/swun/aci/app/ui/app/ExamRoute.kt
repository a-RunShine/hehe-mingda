package edu.swun.aci.app.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import edu.swun.aci.app.ui.campus.exams.ExamScheduleScreen
import edu.swun.aci.app.ui.campus.exams.ExamScreenState
import edu.swun.aci.campus.exams.ExamFetch
import edu.swun.aci.campus.scores.ScoreTerm
import edu.swun.aci.signer.filterTermsByAdmissionYear
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One exam query owns one visible result. A changed term, account, verification or retry
 * starts with Loading in the same composition, before asynchronous work can resume.
 */
@Composable
internal fun ExamRoute(
    activeTermId: String,
    username: String,
    loginCommittedCount: Int,
    termsLoader: (suspend () -> List<ScoreTerm>)?,
    examsLoader: (suspend (String) -> ExamFetch)?,
    onBack: () -> Unit,
) {
    val active = activeTermId.trim()
    var requestedTerm by remember(username, loginCommittedCount) { mutableStateOf("") }
    var catalogReload by remember(username, loginCommittedCount) { mutableIntStateOf(0) }
    var examReload by remember(username, loginCommittedCount) { mutableIntStateOf(0) }
    val catalogResult = remember(active, username, loginCommittedCount, termsLoader, catalogReload) {
        mutableStateOf<List<String>?>(null)
    }
    val provisionalTerms = remember(active, username, requestedTerm) {
        filterTermsByAdmissionYear(
            listOf(active, requestedTerm).filter(String::isNotBlank).distinct(),
            admissionYear = null,
            fallbackUsername = username,
        )
    }
    val terms = catalogResult.value ?: provisionalTerms
    val selected = requestedTerm.takeIf { it in terms } ?: terms.firstOrNull().orEmpty()

    LaunchedEffect(catalogResult) {
        val loaded = try {
            termsLoader?.invoke()?.map { it.id }.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        currentCoroutineContext().ensureActive()
        catalogResult.value = filterTermsByAdmissionYear(
            terms = (listOf(active) + loaded).filter(String::isNotBlank).distinct(),
            admissionYear = null,
            fallbackUsername = username,
        )
    }

    val result = remember(selected, username, loginCommittedCount, examsLoader, examReload) {
        mutableStateOf<ExamScreenState>(ExamScreenState.Loading)
    }
    LaunchedEffect(result) {
        if (selected.isBlank()) return@LaunchedEffect
        val fetched = try {
            examsLoader?.invoke(selected) ?: ExamFetch.NoData
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ExamFetch.TransportFailed(error.message ?: "获取考试安排失败")
        }
        currentCoroutineContext().ensureActive()
        result.value = ExamScreenState.Loaded(fetched)
    }

    ExamScheduleScreen(
        terms = terms,
        selectedTermId = selected,
        state = if (selected.isBlank() && catalogResult.value != null) {
            ExamScreenState.Loaded(ExamFetch.NoData)
        } else {
            result.value
        },
        onSelectTerm = { selectedTerm ->
            if (selectedTerm in terms) requestedTerm = selectedTerm
        },
        onRetry = {
            if (selected.isBlank()) catalogReload++ else examReload++
        },
        onBack = onBack,
    )
}
