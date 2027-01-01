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

    private class FakePort(
        var result: UpdateFetchResult = UpdateFetchResult.Success(
            UpdateManifest(
                versionCode = 4,
                versionName = "0.1.2",
                notes = "",
                pageUrl = "https://example.test/release/4",
            ),
        ),
    ) : UpdateManifestPort {
        var calls = 0
        override fun fetch(): UpdateFetchResult {
            calls++
            return result
        }
    }

    private fun ok(manifest: UpdateManifest): UpdateFetchResult = UpdateFetchResult.Success(manifest)
    private fun fail(reason: UpdateFetchFailure = UpdateFetchFailure.NETWORK): UpdateFetchResult =
        UpdateFetchResult.Failure(reason)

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
        val port = FakePort(result = ok(manifestV7.copy(versionCode = 4, versionName = "0.1.2")))
        val store = FakeStore()
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(1, port.calls)
        assertEquals(UpdateCheckPhase.UP_TO_DATE, checker.state.phase)
        assertNull(checker.state.available)
        assertEquals(now, store.lastCheckAtMillis)
        assertEquals(now, checker.state.lastCheckAtMillis)
    }

    @Test
    fun coldStartWithinCheckIntervalDoesNotFetch() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = ok(manifestV7))
        val store = FakeStore(lastCheckAtMillis = now - 60_000L)
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(0, port.calls)
        assertEquals(UpdateCheckPhase.IDLE, checker.state.phase)
    }

    @Test
    fun coldStartAfterCheckIntervalFetches() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = ok(manifestV7))
        val store = FakeStore(lastCheckAtMillis = now - UpdateCheckPolicy.CHECK_INTERVAL_MILLIS)
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(1, port.calls)
    }

    @Test fun sameDayNewReleaseIsDiscoveredAfterForegroundInterval() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = ok(manifestV7))
        val store = FakeStore()
        val checker = checker(port, store, { now }, currentVersionCode = 7)
        checker.checkOnColdStart()
        assertNull(checker.state.available)
        now += 20 * 60 * 1000L
        port.result = ok(manifestV7.copy(versionCode = 8))
        checker.checkOnColdStart()
        assertEquals(2, port.calls)
        assertEquals(8, checker.state.prompt?.versionCode)
    }

    @Test fun foregroundDoesNotRepeatConsumedPromptButNewVersionStillPrompts() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = ok(manifestV7))
        val checker = checker(port, FakeStore(), { now })
        checker.checkOnColdStart()
        checker.consumePrompt()
        checker.checkOnColdStart()
        assertNull(checker.state.prompt)
        now += UpdateCheckPolicy.CHECK_INTERVAL_MILLIS
        checker.checkOnColdStart()
        assertNull(checker.state.prompt)
        now += UpdateCheckPolicy.CHECK_INTERVAL_MILLIS
        port.result = ok(manifestV7.copy(versionCode = 8))
        checker.checkOnColdStart()
        assertEquals(8, checker.state.prompt?.versionCode)
    }

    @Test
    fun newVersionOnColdStartOffersPrompt() = runTest {
        var now = 1_000L
        val port = FakePort(result = ok(manifestV7))
        val checker = checker(port, FakeStore(), { now })

        checker.checkOnColdStart()

        assertEquals(UpdateCheckPhase.AVAILABLE, checker.state.phase)
        assertEquals(manifestV7, checker.state.available)
        assertEquals(manifestV7, checker.state.prompt)
    }

    @Test
    fun snoozedVersionWithinSevenDaysDoesNotOfferPromptButStaysVisible() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = ok(manifestV7))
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
        val port = FakePort(result = ok(manifestV7))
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
        val port = FakePort(result = ok(manifestV7))
        val store = FakeStore(lastCheckAtMillis = now - 60_000L)
        val checker = checker(port, store, { now })

        checker.checkManually()

        assertEquals(1, port.calls)
        assertEquals(UpdateCheckPhase.AVAILABLE, checker.state.phase)
    }

    @Test
    fun manualCheckOffersPromptEvenWhenSnoozed() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = ok(manifestV7))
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
            override fun fetch(): UpdateFetchResult {
                calls++
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
                return ok(manifestV7)
            }
        }
        val checker = checker(port, FakeStore(), { 1_000L })

        val first = async(Dispatchers.Default) { checker.checkManually() }
        assertTrue(port.started.await(2, TimeUnit.SECONDS))
        checker.checkManually()
        // 不再重复发请求，但这次手动点击挂着，由正在跑的请求按手动语义呈现结果。
        assertEquals(1, port.calls)
        port.release.countDown()
        first.await()
        assertEquals(1, port.calls)
        assertEquals(manifestV7, checker.state.prompt)
    }

    @Test
    fun failedFetchKeepsPreviousLastCheckAtSoNextColdStartRetries() = runTest {
        val previous = 1_000L
        // 距上次成功检查已过 24 小时：这次冷启动会请求，失败后不能把节流刷新成现在。
        var now = previous + UpdateCheckPolicy.CHECK_INTERVAL_MILLIS + 1L
        val port = FakePort(result = fail(UpdateFetchFailure.NETWORK))
        val store = FakeStore(lastCheckAtMillis = previous)
        val checker = checker(port, store, { now })

        checker.checkOnColdStart()

        assertEquals(UpdateCheckPhase.FAILED, checker.state.phase)
        assertEquals(UpdateFetchFailure.NETWORK, checker.state.failure)
        assertEquals("失败不应更新 lastCheckAtMillis", previous, store.lastCheckAtMillis)
        // 24 小时节流没被失败锁死：下一次冷启动仍会尝试。
        val port2 = FakePort(result = ok(manifestV7.copy(versionCode = 4)))
        val checker2 = checker(port2, store, { now })
        checker2.checkOnColdStart()
        assertEquals(1, port2.calls)
        assertEquals(UpdateCheckPhase.UP_TO_DATE, checker2.state.phase)
    }

    @Test
    fun failedManualCheckPreservesKnownAvailableVersion() = runTest {
        var now = 5_000L
        val store = FakeStore(availableManifest = manifestV7, lastCheckAtMillis = 900L)
        val checker = checker(FakePort(result = fail(UpdateFetchFailure.TIMEOUT)), store, { now })

        checker.checkManually()

        assertEquals(UpdateCheckPhase.FAILED, checker.state.phase)
        assertEquals(UpdateFetchFailure.TIMEOUT, checker.state.failure)
        assertEquals(manifestV7, checker.state.available)
        assertEquals("失败不更新 lastCheckAtMillis", 900L, store.lastCheckAtMillis)
    }

    @Test
    fun fetchFailureWithoutHistoryDoesNotRecordCheckTime() = runTest {
        var now = 5_000L
        val port = FakePort(result = fail(UpdateFetchFailure.PARSE))
        val store = FakeStore()
        val checker = checker(port, store, { now })

        checker.checkManually()

        assertEquals(UpdateCheckPhase.FAILED, checker.state.phase)
        assertNull(store.lastCheckAtMillis)
        assertNull(checker.state.prompt)
    }

    @Test
    fun manualCheckDuringColdStartUpgradesToManualPromptEvenWhenSnoozed() = runTest {
        var now = 10_000_000_000L
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val port = object : UpdateManifestPort {
            @Volatile
            var calls = 0
            override fun fetch(): UpdateFetchResult {
                calls++
                started.countDown()
                release.await(2, TimeUnit.SECONDS)
                return ok(manifestV7)
            }
        }
        val store = FakeStore(
            snoozedVersionCode = manifestV7.versionCode,
            snoozedAtMillis = now - 60_000L,
        )
        val checker = checker(port, store, { now })

        // 冷启动检查正在跑的时候用户点了「检查更新」：不重复请求，但这次按手动语义呈现。
        val cold = async(Dispatchers.Default) { checker.checkOnColdStart() }
        assertTrue(started.await(2, TimeUnit.SECONDS))
        checker.checkManually()
        release.countDown()
        cold.await()

        assertEquals("并发点击不应重复发请求", 1, port.calls)
        assertEquals(UpdateCheckPhase.AVAILABLE, checker.state.phase)
        assertEquals("手动升级后即使已 snooze 也要弹框", manifestV7, checker.state.prompt)
        assertEquals(manifestV7, checker.state.available)
    }

    @Test
    fun upToDateResultClearsPreviouslyKnownAvailable() = runTest {
        var now = 5_000L
        val port = FakePort(result = ok(manifestV7.copy(versionCode = 4)))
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
        val checker = checker(FakePort(result = ok(manifestV7)), FakeStore(), { now })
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
        val checker = checker(FakePort(result = ok(manifestV7)), store, { now })
        checker.checkOnColdStart()

        checker.snooze(manifestV7)

        assertNull(checker.state.prompt)
        assertEquals(manifestV7.versionCode, store.snoozedVersionCode)
        assertEquals(now, store.snoozedAtMillis)
    }

    @Test
    fun storedAvailableVersionIsRestoredWithoutFetchingWithinThrottle() = runTest {
        var now = 10_000_000_000L
        val port = FakePort(result = ok(manifestV7))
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
        assertEquals(now - 60_000L, checker.state.lastCheckAtMillis)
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
