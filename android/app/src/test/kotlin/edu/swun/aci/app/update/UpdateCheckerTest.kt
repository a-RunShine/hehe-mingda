package edu.swun.aci.app.update

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 检查更新的外部行为：什么时候发请求、发现什么、弹不弹、记不记录。
 *
 * 不测 HTTP 实现细节，也不联网：端口与偏好容器都换成内存夹具，
 * 「现在」由测试逐毫秒控制。
 */
class UpdateCheckerTest {

    private val manifestV7 = UpdateManifest(
        versionCode = 7,
        versionName = "0.2.0",
        notes = "更新说明",
        pageUrl = "https://example.test/release/7",
    )

    private class FakeStore(
        override var lastCheckAtMillis: Long? = null,
        override var availableManifest: UpdateManifest? = null,
        override var snoozedVersionCode: Int? = null,
        override var snoozedAtMillis: Long? = null,
    ) : UpdateCheckStore

    private class FakePort(var result: UpdateManifest? = null) : UpdateManifestPort {
        var calls = 0
        override fun fetch(): UpdateManifest? {
            calls++
            return result
        }
    }

    private fun checker(
        port: UpdateManifestPort,
        store: UpdateCheckStore,
        now: () -> Long,
        currentVersionCode: Int = 5,
    ) = UpdateChecker(
        port = port,
        store = store,
        currentVersionCode = currentVersionCode,
        nowMillis = now,
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun coldStartWithNoHistoryFetchesAndReportsUpToDate() = runTest {
        var now = 1_000L
        val port = FakePort(result = manifestV7.copy(versionCode = 4, versionName = "0.1.2"))
        val store = FakeStore()
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(1, port.calls)
        assertEquals(UpdateCheckPhase.UP_TO_DATE, checker.state.phase)
        assertNull(checker.state.available)
        assertEquals(now, store.lastCheckAtMillis)
    }

    @Test
    fun coldStartWithinTwentyFourHoursDoesNotFetch() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = manifestV7)
        val store = FakeStore(lastCheckAtMillis = now - 60_000L)
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(0, port.calls)
        assertEquals(UpdateCheckPhase.IDLE, checker.state.phase)
    }

    @Test
    fun coldStartAfterTwentyFourHoursFetches() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = manifestV7)
        val store = FakeStore(lastCheckAtMillis = now - UpdateCheckPolicy.CHECK_INTERVAL_MILLIS)
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(1, port.calls)
    }

    @Test
    fun newVersionOnColdStartOffersPrompt() = runTest {
        var now = 1_000L
        val port = FakePort(result = manifestV7)
        val checker = checker(port, FakeStore(), { now })

        checker.checkOnColdStart()

        assertEquals(UpdateCheckPhase.AVAILABLE, checker.state.phase)
        assertEquals(manifestV7, checker.state.available)
        assertEquals(manifestV7, checker.state.prompt)
    }

    @Test
    fun snoozedVersionWithinSevenDaysDoesNotOfferPromptButStaysVisible() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = manifestV7)
        val store = FakeStore(
            snoozedVersionCode = manifestV7.versionCode,
            snoozedAtMillis = now - 60_000L,
        )
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(manifestV7, checker.state.available)
        assertNull(checker.state.prompt)
    }

    @Test
    fun snoozedVersionAfterSevenDaysOffersPromptAgain() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = manifestV7)
        val store = FakeStore(
            snoozedVersionCode = manifestV7.versionCode,
            snoozedAtMillis = now - UpdateCheckPolicy.SNOOZE_INTERVAL_MILLIS,
        )
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(manifestV7, checker.state.prompt)
    }

    @Test
    fun manualCheckBypassesThrottle() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = manifestV7)
        val store = FakeStore(lastCheckAtMillis = now - 60_000L)
        val checker = checker(port, store, { now })

        checker.checkManually()

        assertEquals(1, port.calls)
        assertEquals(UpdateCheckPhase.AVAILABLE, checker.state.phase)
    }

    @Test
    fun manualCheckOffersPromptEvenWhenSnoozed() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = manifestV7)
        val store = FakeStore(
            snoozedVersionCode = manifestV7.versionCode,
            snoozedAtMillis = now - 60_000L,
        )
        val checker = checker(port, store, { now })

        checker.checkManually()

        assertEquals(manifestV7, checker.state.prompt)
    }

    @Test
    fun onlyOneRequestRunsAtATime() = runTest {
        val port = object : UpdateManifestPort {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            var calls = 0
            override fun fetch(): UpdateManifest? {
                calls++
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
                return null
            }
        }
        val checker = checker(port, FakeStore(), { 1_000L })

        val first = async(Dispatchers.Default) { checker.checkManually() }
        assertTrue(port.started.await(2, TimeUnit.SECONDS))
        checker.checkManually()
        assertEquals(1, port.calls)
        port.release.countDown()
        first.await()
    }

    @Test
    fun fetchFailureIsSilentAndRecordedAsFailed() = runTest {
        var now = 5_000L
        val port = FakePort(result = null)
        val store = FakeStore()
        val checker = checker(port, store, { now })

        checker.checkManually()

        assertEquals(UpdateCheckPhase.FAILED, checker.state.phase)
        assertEquals(now, store.lastCheckAtMillis)
        assertNull(checker.state.prompt)
    }

    @Test
    fun upToDateResultClearsPreviouslyKnownAvailable() = runTest {
        var now = 5_000L
        val port = FakePort(result = manifestV7.copy(versionCode = 4))
        val store = FakeStore(availableManifest = manifestV7)
        val checker = checker(port, store, { now })

        checker.checkManually()

        assertEquals(UpdateCheckPhase.UP_TO_DATE, checker.state.phase)
        assertNull(checker.state.available)
        assertNull(store.availableManifest)
    }

    @Test
    fun consumePromptClearsOnlyThePrompt() = runTest {
        var now = 1_000L
        val checker = checker(FakePort(result = manifestV7), FakeStore(), { now })
        checker.checkOnColdStart()

        checker.consumePrompt()

        assertNull(checker.state.prompt)
        assertEquals(manifestV7, checker.state.available)
        assertEquals(UpdateCheckPhase.AVAILABLE, checker.state.phase)
    }

    @Test
    fun snoozeRecordsVersionAndTimeAndClearsPrompt() = runTest {
        var now = 1_000L
        val store = FakeStore()
        val checker = checker(FakePort(result = manifestV7), store, { now })
        checker.checkOnColdStart()

        checker.snooze(manifestV7)

        assertNull(checker.state.prompt)
        assertEquals(manifestV7.versionCode, store.snoozedVersionCode)
        assertEquals(now, store.snoozedAtMillis)
    }

    @Test
    fun storedAvailableVersionIsRestoredWithoutFetchingWithinThrottle() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = manifestV7)
        val store = FakeStore(
            lastCheckAtMillis = now - 60_000L,
            availableManifest = manifestV7,
            snoozedVersionCode = manifestV7.versionCode,
            snoozedAtMillis = now - 60_000L,
        )
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(0, port.calls)
        assertEquals(manifestV7, checker.state.available)
        assertNull(checker.state.prompt)
    }

    @Test
    fun storedAvailableVersionExpiresWhenAppCatchesUp() = runTest {
        var now = 1_000L
        val store = FakeStore(availableManifest = manifestV7)
        val checker = checker(FakePort(), store, { now }, currentVersionCode = 7)

        assertEquals(UpdateCheckPhase.IDLE, checker.state.phase)
        assertNull(checker.state.available)
        assertNull(store.availableManifest)
    }
}
