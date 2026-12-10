package edu.swun.aci.app.ui.app.pickup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手动「同步」的协调器行为（纯 JVM，#14）。
 *
 * 用假官方网页桥梁扮演已登录的淘宝待取页，只验证提取结果如何与本地记录合并：
 * 首次写入、重复去重、缺失不自动标已取、次要噪声容错，以及未登录 / 风控 /
 * 提取失败 / 本地保存失败的区分。真实 WebView 提取仍属真机验证门。
 */
class PickupSyncCoordinatorTest {

    private class FakeSyncBridge(
        var extraction: OfficialParcelExtraction = OfficialParcelExtraction.Extracted(emptyList()),
    ) : OfficialPickupWebBridge {
        private val flow =
            MutableStateFlow<OfficialIdentityCodeState>(OfficialIdentityCodeState.Loading)
        override val identityCode: StateFlow<OfficialIdentityCodeState> = flow.asStateFlow()

        override fun reload() = Unit

        override suspend fun extractPendingParcels(): OfficialParcelExtraction = extraction
    }

    private class SyncStore(
        var loadResult: ParcelLoad = ParcelLoad.Absent,
    ) : ParcelStore {
        var saveResult: ParcelSaveResult = ParcelSaveResult.Saved
        var saved: List<ParcelRecord> = emptyList()
        var saveCalls: Int = 0

        override suspend fun load(): ParcelLoad = loadResult

        override suspend fun save(records: List<ParcelRecord>): ParcelSaveResult {
            saveCalls += 1
            if (saveResult is ParcelSaveResult.Failed) return saveResult
            saved = records
            return ParcelSaveResult.Saved
        }

        override suspend fun clear(): ParcelClearResult = ParcelClearResult.Cleared
    }

    private class FixedCleaner : ScopedSessionCleaner {
        override suspend fun clearPickupSessions(): ScopedSessionClearResult =
            ScopedSessionClearResult.Cleared
    }

    private class Harness(
        extraction: OfficialParcelExtraction = OfficialParcelExtraction.Extracted(emptyList()),
        load: ParcelLoad = ParcelLoad.Absent,
        withBridge: Boolean = true,
    ) {
        val bridge = FakeSyncBridge(extraction)
        val store = SyncStore(load)
        val coordinator = DefaultPickupCoordinator(
            store = store,
            sessionCleaner = FixedCleaner(),
            now = { 1_000L },
            officialBridge = if (withBridge) bridge else null,
        )
    }

    private fun parcel(code: String, station: String? = null): ParsedParcel =
        ParsedParcel(
            platform = ParcelPlatform.TAOBAO,
            pickupCode = code,
            station = station,
            courier = null,
        )

    private fun pending(code: String): ParcelRecord = ParcelRecord.create(
        platform = ParcelPlatform.TAOBAO,
        pickupCode = code,
        station = null,
        courier = null,
        atMillis = 1L,
    )

    @Test
    fun `首次同步写入待取包裹并保留淘宝平台`() = runBlocking {
        val harness = Harness(
            extraction = OfficialParcelExtraction.Extracted(
                listOf(parcel("1-2-3456", station = "南苑快递驿站")),
            ),
        )
        harness.coordinator.load()

        val outcome = harness.coordinator.sync()
        assertEquals(
            PickupSyncOutcome.Synced(
                added = 1,
                duplicates = 0,
                totalExtracted = 1,
                missingPendingCount = 0,
                secondaryWarning = false,
            ),
            outcome,
        )
        val state = harness.coordinator.state.value
        assertEquals(1, state.pendingCount)
        assertEquals(1, state.items.size)
        assertEquals(ParcelPlatform.TAOBAO, state.items.single().platform)
        assertEquals("南苑快递驿站", state.items.single().station)
        assertEquals(1, harness.store.saveCalls)
        assertEquals(listOf("TAOBAO:1-2-3456"), harness.store.saved.map { it.id })
    }

    @Test
    fun `重复同步同一包裹不会产生重复记录`() = runBlocking {
        val harness = Harness(
            extraction = OfficialParcelExtraction.Extracted(listOf(parcel("0000"))),
        )
        harness.coordinator.load()

        harness.coordinator.sync()
        val second = harness.coordinator.sync()
        assertEquals(
            PickupSyncOutcome.Synced(
                added = 0,
                duplicates = 1,
                totalExtracted = 1,
                missingPendingCount = 0,
                secondaryWarning = false,
            ),
            second,
        )
        assertEquals(1, harness.coordinator.state.value.items.size)
        // 第二次没有新增：不重复写盘。
        assertEquals(1, harness.store.saveCalls)
    }

    @Test
    fun `同步返回空列表时已有待取记录保持待取且不写盘`() = runBlocking {
        val harness = Harness(
            extraction = OfficialParcelExtraction.Extracted(emptyList()),
            load = ParcelLoad.Loaded(listOf(pending("0000"))),
        )
        harness.coordinator.load()

        val outcome = harness.coordinator.sync()
        assertEquals(
            PickupSyncOutcome.Synced(
                added = 0,
                duplicates = 0,
                totalExtracted = 0,
                missingPendingCount = 1,
                secondaryWarning = false,
            ),
            outcome,
        )
        val item = harness.coordinator.state.value.items.single()
        assertEquals(ParcelStatus.PENDING, item.status)
        assertEquals(0, harness.store.saveCalls)
    }

    @Test
    fun `同步缺少此前待取记录时保留待取并报告缺失数`() = runBlocking {
        val harness = Harness(
            extraction = OfficialParcelExtraction.Extracted(listOf(parcel("0000"))),
            load = ParcelLoad.Loaded(listOf(pending("0000"), pending("0001"))),
        )
        harness.coordinator.load()

        val outcome = harness.coordinator.sync()
        assertEquals(
            PickupSyncOutcome.Synced(
                added = 0,
                duplicates = 1,
                totalExtracted = 1,
                missingPendingCount = 1,
                secondaryWarning = false,
            ),
            outcome,
        )
        val state = harness.coordinator.state.value
        assertEquals(2, state.pendingCount)
        assertTrue(state.items.all { it.status == ParcelStatus.PENDING })
        assertEquals(0, harness.store.saveCalls)
    }

    @Test
    fun `已取记录在同步里再次出现也不会被回退处理`() = runBlocking {
        val picked = pending("0000").copy(status = ParcelStatus.PICKED_UP, updatedAtMillis = 2L)
        val harness = Harness(
            extraction = OfficialParcelExtraction.Extracted(listOf(parcel("0000"))),
            load = ParcelLoad.Loaded(listOf(picked)),
        )
        harness.coordinator.load()

        val outcome = harness.coordinator.sync()
        assertEquals(
            PickupSyncOutcome.Synced(
                added = 0,
                duplicates = 1,
                totalExtracted = 1,
                missingPendingCount = 0,
                secondaryWarning = false,
            ),
            outcome,
        )
        assertEquals(
            ParcelStatus.PICKED_UP,
            harness.coordinator.state.value.items.single().status,
        )
        assertEquals(0, harness.store.saveCalls)
    }

    @Test
    fun `次要噪声不影响主列表合并并作为非致命警告上报`() = runBlocking {
        val harness = Harness(
            extraction = OfficialParcelExtraction.Extracted(
                parcels = listOf(parcel("0000")),
                secondaryNoiseIgnored = true,
            ),
        )
        harness.coordinator.load()

        val outcome = harness.coordinator.sync()
        assertEquals(
            PickupSyncOutcome.Synced(
                added = 1,
                duplicates = 0,
                totalExtracted = 1,
                missingPendingCount = 0,
                secondaryWarning = true,
            ),
            outcome,
        )
        assertEquals(1, harness.coordinator.state.value.pendingCount)
    }

    @Test
    fun `未登录与风控分别返回明确结果且不写记录`() = runBlocking {
        val loginHarness = Harness(extraction = OfficialParcelExtraction.LoginRequired)
        loginHarness.coordinator.load()
        assertEquals(PickupSyncOutcome.LoginRequired, loginHarness.coordinator.sync())
        assertTrue(loginHarness.store.saved.isEmpty())

        val challengeHarness = Harness(extraction = OfficialParcelExtraction.ChallengeRequired)
        challengeHarness.coordinator.load()
        assertEquals(PickupSyncOutcome.ChallengeRequired, challengeHarness.coordinator.sync())
        assertTrue(challengeHarness.store.saved.isEmpty())
    }

    @Test
    fun `提取失败与本地保存失败是不同的结果`() = runBlocking {
        val failedHarness = Harness(extraction = OfficialParcelExtraction.Failed("page-changed"))
        failedHarness.coordinator.load()
        assertEquals(
            PickupSyncOutcome.Failed("page-changed"),
            failedHarness.coordinator.sync(),
        )
        assertEquals(0, failedHarness.store.saveCalls)

        val storeFailedHarness = Harness(
            extraction = OfficialParcelExtraction.Extracted(listOf(parcel("0000"))),
        )
        storeFailedHarness.coordinator.load()
        storeFailedHarness.store.saveResult = ParcelSaveResult.Failed("disk-full")
        assertEquals(
            PickupSyncOutcome.StoreFailed("disk-full"),
            storeFailedHarness.coordinator.sync(),
        )
        assertTrue(storeFailedHarness.coordinator.state.value.items.isEmpty())
    }

    @Test
    fun `没有官方桥梁时同步诚实失败而不是假装空列表`() = runBlocking {
        val harness = Harness(withBridge = false)
        harness.coordinator.load()
        assertEquals(
            PickupSyncOutcome.Failed("官方网页桥梁未接入"),
            harness.coordinator.sync(),
        )
    }

    @Test
    fun `同步前没有显式load也会先读回已有记录再合并`() = runBlocking {
        val harness = Harness(
            extraction = OfficialParcelExtraction.Extracted(listOf(parcel("0001"))),
            load = ParcelLoad.Loaded(listOf(pending("0000"))),
        )

        assertEquals(
            PickupSyncOutcome.Synced(
                added = 1,
                duplicates = 0,
                totalExtracted = 1,
                missingPendingCount = 1,
                secondaryWarning = false,
            ),
            harness.coordinator.sync(),
        )
        assertEquals(setOf("TAOBAO:0000", "TAOBAO:0001"), harness.store.saved.map { it.id }.toSet())
        assertFalse(harness.coordinator.state.value.corrupt)
    }
}
