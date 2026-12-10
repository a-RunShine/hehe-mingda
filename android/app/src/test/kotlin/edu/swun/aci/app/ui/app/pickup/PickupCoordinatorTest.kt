package edu.swun.aci.app.ui.app.pickup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 取件码协调器的外部行为（纯 JVM）。
 *
 * 这里只用内存替身扮演加密存储与作用域 Cookie 清理，不碰 Android 平台；
 * 真机登录、条码投影与出库仪识别不在这一层，见 ADR 0017 的验证门。
 */
class PickupCoordinatorTest {

    private class FakeParcelStore(
        var loadResult: ParcelLoad = ParcelLoad.Absent,
    ) : ParcelStore {
        var saveResult: ParcelSaveResult = ParcelSaveResult.Saved
        var clearResult: ParcelClearResult = ParcelClearResult.Cleared
        var loadThrowable: Throwable? = null
        var saveThrowable: Throwable? = null
        var clearThrowable: Throwable? = null
        var saved: List<ParcelRecord> = emptyList()
        var loadCalls: Int = 0

        override suspend fun load(): ParcelLoad {
            loadCalls += 1
            loadThrowable?.let { throw it }
            return loadResult
        }

        override suspend fun save(records: List<ParcelRecord>): ParcelSaveResult {
            saveThrowable?.let { throw it }
            if (saveResult is ParcelSaveResult.Failed) return saveResult
            saved = records
            return ParcelSaveResult.Saved
        }

        override suspend fun clear(): ParcelClearResult {
            clearThrowable?.let { throw it }
            if (clearResult is ParcelClearResult.Cleared) {
                saved = emptyList()
                loadResult = ParcelLoad.Absent
            }
            return clearResult
        }
    }

    private class FakeCleaner(
        var result: ScopedSessionClearResult = ScopedSessionClearResult.Cleared,
    ) : ScopedSessionCleaner {
        var calls: Int = 0

        override suspend fun clearPickupSessions(): ScopedSessionClearResult {
            calls += 1
            return result
        }
    }

    private class Harness(
        load: ParcelLoad = ParcelLoad.Absent,
    ) {
        val store = FakeParcelStore(load)
        val cleaner = FakeCleaner()
        var clock: Long = 1_000L
        val coordinator = DefaultPickupCoordinator(store, cleaner, now = { clock })
    }

    @Test
    fun `首次加载没有记录时两项计数都是零`() = runBlocking {
        val harness = Harness()
        val state = harness.coordinator.load()
        assertEquals(0, state.pendingCount)
        assertEquals(0, state.pickedUpCount)
        assertTrue(state.items.isEmpty())
        assertFalse(state.corrupt)
    }

    @Test
    fun `粘贴通知导入待取包裹_默认打码并写入存储`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        val outcome = harness.coordinator.importNotification(
            "【菜鸟驿站】您的包裹已到南苑快递驿站，取件码：1-2-3456，请及时取件。",
        )
        assertEquals(PickupImportOutcome.Imported(added = 1, duplicates = 0), outcome)
        val state = harness.coordinator.state.value
        assertEquals(1, state.pendingCount)
        assertEquals(0, state.pickedUpCount)
        val item = state.items.single()
        assertEquals("•-•-••••", item.displayCode)
        assertTrue(item.masked)
        assertEquals(ParcelPlatform.TAOBAO, item.platform)
        assertEquals("南苑快递驿站", item.station)
        assertEquals(ParcelStatus.PENDING, item.status)
        assertEquals(1, harness.store.saved.size)
    }

    @Test
    fun `重复导入同一取件码只算重复_不会新增也不会改状态`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        val text = "取件码：1-2-3456，请到南区驿站取件。"
        harness.coordinator.importNotification(text)
        harness.clock = 2_000L
        val outcome = harness.coordinator.importNotification(text)
        assertEquals(PickupImportOutcome.Imported(added = 0, duplicates = 1), outcome)
        val state = harness.coordinator.state.value
        assertEquals(1, state.items.size)
        assertEquals(ParcelStatus.PENDING, state.items.single().status)
        assertEquals(1, harness.store.saved.size)
    }

    @Test
    fun `空文本与无法识别的文本都干净失败且不写脏数据`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()

        assertEquals(PickupImportOutcome.EmptyText, harness.coordinator.importNotification("  "))
        assertEquals(
            PickupImportOutcome.Unrecognized,
            harness.coordinator.importNotification("订单号 12345678901234 已发货。"),
        )
        assertTrue(harness.coordinator.state.value.items.isEmpty())
        assertTrue(harness.store.saved.isEmpty())
    }

    @Test
    fun `点击单条在打码与明文之间切换`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        harness.coordinator.importNotification("取件码：1-2-3456，请到南区驿站取件。")
        val id = harness.coordinator.state.value.items.single().id

        var state = harness.coordinator.toggleReveal(id)
        assertEquals("1-2-3456", state.items.single().displayCode)
        assertFalse(state.items.single().masked)

        state = harness.coordinator.toggleReveal(id)
        assertEquals("•-•-••••", state.items.single().displayCode)
        assertTrue(state.items.single().masked)
    }

    @Test
    fun `手动标为已取只改这一条_重复标记返回已取`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        harness.coordinator.importNotification("取件码：0000，请到南区驿站取件。")
        harness.coordinator.importNotification("取件码：0001，请到南区驿站取件。")
        val target = harness.coordinator.state.value.items.first { it.displayCode == "••••" }.id

        harness.clock = 3_000L
        assertEquals(PickupMarkOutcome.MARKED, harness.coordinator.markPickedUp(target))
        val state = harness.coordinator.state.value
        assertEquals(1, state.pendingCount)
        assertEquals(1, state.pickedUpCount)
        assertEquals(ParcelStatus.PICKED_UP, state.items.first { it.id == target }.status)
        assertEquals(PickupMarkOutcome.ALREADY_PICKED_UP, harness.coordinator.markPickedUp(target))
        assertEquals(PickupMarkOutcome.NOT_FOUND, harness.coordinator.markPickedUp("missing"))
    }

    @Test
    fun `后续导入不会把消失的记录自动改成已取_也不会回退已取`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        harness.coordinator.importNotification("取件码：0000，请到南区驿站取件。")
        val pickedId = harness.coordinator.state.value.items.single().id
        harness.coordinator.markPickedUp(pickedId)

        // 再导入同一通知与一条新通知：已取保持已取，旧的待取不会因为「这次没出现」而改变。
        harness.coordinator.importNotification("取件码：0000，请到南区驿站取件。")
        harness.coordinator.importNotification("取件码：0001，请到南区驿站取件。")

        val state = harness.coordinator.state.value
        assertEquals(2, state.items.size)
        assertEquals(ParcelStatus.PICKED_UP, state.items.first { it.id == pickedId }.status)
        assertEquals(1, state.pickedUpCount)
        assertEquals(1, state.pendingCount)
    }

    @Test
    fun `重开页面后记录仍在且重新默认打码`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        harness.coordinator.importNotification("取件码：0000，请到南区驿站取件。")
        val id = harness.coordinator.state.value.items.single().id
        harness.coordinator.toggleReveal(id)
        assertFalse(harness.coordinator.state.value.items.single().masked)

        // 模拟进程重启：新协调器从同一份存储读回记录，展开状态不落盘。
        harness.store.loadResult = ParcelLoad.Loaded(harness.store.saved)
        val reopened = DefaultPickupCoordinator(harness.store, harness.cleaner, now = { harness.clock })
        val state = reopened.load()
        assertEquals(1, state.pendingCount)
        assertTrue(state.items.single().masked)
        assertEquals("••••", state.items.single().displayCode)
    }

    @Test
    fun `存储损坏时给出corrupt状态而不是崩溃`() = runBlocking {
        val harness = Harness(ParcelLoad.Corrupt("bad-payload"))
        val state = harness.coordinator.load()
        assertTrue(state.corrupt)
        assertTrue(state.items.isEmpty())
    }

    @Test
    fun `保存失败时导入不进入内存状态`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        harness.store.saveResult = ParcelSaveResult.Failed("disk-full")

        val outcome = harness.coordinator.importNotification("取件码：0000，请到南区驿站取件。")
        assertEquals(PickupImportOutcome.StoreFailed("disk-full"), outcome)
        assertTrue(harness.coordinator.state.value.items.isEmpty())
    }

    @Test
    fun `一键清空同时删记录与清理作用域会话`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        harness.coordinator.importNotification("取件码：0000，请到南区驿站取件。")

        val outcome = harness.coordinator.clearAll()
        assertEquals(PickupClearOutcome.Cleared(ScopedSessionClearResult.Cleared), outcome)
        assertEquals(1, harness.cleaner.calls)
        assertTrue(harness.coordinator.state.value.items.isEmpty())
        assertEquals(0, harness.coordinator.state.value.pendingCount)
        assertTrue(harness.store.saved.isEmpty())
    }

    @Test
    fun `本地记录清空成功但会话清理失败时如实区分`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        harness.coordinator.importNotification("取件码：0000，请到南区驿站取件。")
        harness.cleaner.result = ScopedSessionClearResult.Failed("cookie-manager-unavailable")

        val outcome = harness.coordinator.clearAll()
        assertEquals(
            PickupClearOutcome.Cleared(ScopedSessionClearResult.Failed("cookie-manager-unavailable")),
            outcome,
        )
        assertTrue(harness.coordinator.state.value.items.isEmpty())
    }

    @Test
    fun `存储抛取消异常时直接传播_不吞成失败结果`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()

        harness.store.saveThrowable = CancellationException("leaving-screen")
        try {
            harness.coordinator.importNotification("取件码：0000，请到南区驿站取件。")
            fail("取消异常必须直接传播，不能被协调器吞掉")
        } catch (e: CancellationException) {
            assertEquals("leaving-screen", e.message)
        }
        // 取消不写内存状态：界面不会看到一条其实没落盘的记录。
        assertTrue(harness.coordinator.state.value.items.isEmpty())

        // 同步入口同样不得把取消吞成失败结果。
        val syncBridge = object : OfficialPickupWebBridge {
            override val identityCode =
                kotlinx.coroutines.flow.MutableStateFlow<OfficialIdentityCodeState>(
                    OfficialIdentityCodeState.Loading,
                )
            override fun reload() = Unit
            override suspend fun extractPendingParcels(): OfficialParcelExtraction {
                throw CancellationException("sync-cancelled")
            }
        }
        val syncCoordinator = DefaultPickupCoordinator(
            harness.store,
            harness.cleaner,
            now = { harness.clock },
            officialBridge = syncBridge,
        )
        syncCoordinator.load()
        try {
            syncCoordinator.sync()
            fail("同步里的取消异常必须直接传播")
        } catch (e: CancellationException) {
            assertEquals("sync-cancelled", e.message)
        }
    }

    @Test
    fun `剪贴板读取结果区分空与失败`() {
        assertEquals(ClipboardReadResult.Empty, ClipboardReadResult.ofText(null))
        assertEquals(ClipboardReadResult.Empty, ClipboardReadResult.ofText("  \n "))
        assertEquals(
            ClipboardReadResult.Text("取件码：0000"),
            ClipboardReadResult.ofText("取件码：0000"),
        )
    }

    @Test
    fun `本地记录清不掉时保留状态并报告失败原因`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        harness.coordinator.importNotification("取件码：0000，请到南区驿站取件。")
        harness.store.clearResult = ParcelClearResult.Failed("io-error")

        val outcome = harness.coordinator.clearAll()
        assertEquals(
            PickupClearOutcome.RecordsFailed(
                reason = "io-error",
                sessions = ScopedSessionClearResult.Cleared,
            ),
            outcome,
        )
        assertEquals(1, harness.coordinator.state.value.items.size)
        assertEquals(1, harness.cleaner.calls)
    }

    // ---------------------------------------------------------- #13 分享 / 剪贴板

    @Test
    fun `剪贴板空白与不可识别文本分别说明原因且不写记录`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()

        assertEquals(PickupClipboardInspection.Empty, harness.coordinator.inspectClipboard("  \n\t "))
        assertEquals(
            PickupClipboardInspection.Unrecognized,
            harness.coordinator.inspectClipboard("订单号 12345678901234 已发货。"),
        )
        assertTrue(harness.coordinator.state.value.items.isEmpty())
        assertTrue(harness.store.saved.isEmpty())
    }

    @Test
    fun `剪贴板里的新取件码可一键导入_再查即视为已知`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        val text = "取件码：1-2-3456，请到南区驿站取件。"

        val inspected = harness.coordinator.inspectClipboard(text)
        assertTrue(inspected is PickupClipboardInspection.Actionable)
        assertEquals(
            listOf("1-2-3456"),
            (inspected as PickupClipboardInspection.Actionable).parcels.map { it.pickupCode },
        )

        assertEquals(
            PickupImportOutcome.Imported(added = 1, duplicates = 0),
            harness.coordinator.importSharedText(text),
        )
        assertEquals(PickupClipboardInspection.AlreadyKnown(1), harness.coordinator.inspectClipboard(text))
    }

    @Test
    fun `本会话忽略过的剪贴板提示不再重复出现`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        val text = "取件码：0000，请到南区驿站取件。"

        val inspected = harness.coordinator.inspectClipboard(text)
        val parcels = (inspected as PickupClipboardInspection.Actionable).parcels
        harness.coordinator.dismissClipboard(parcels)

        assertEquals(PickupClipboardInspection.AlreadyKnown(1), harness.coordinator.inspectClipboard(text))
        // 忽略只是不再提示，不会凭空写入记录。
        assertTrue(harness.store.saved.isEmpty())
        assertTrue(harness.coordinator.state.value.items.isEmpty())
    }

    @Test
    fun `外部超长分享文本明确拒绝_不解析也不落盘`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        val tooLong = "取件码：0000" + "填充".repeat(10_000)

        assertEquals(PickupImportOutcome.InputTooLong, harness.coordinator.importSharedText(tooLong))
        assertEquals(PickupClipboardInspection.TooLong, harness.coordinator.inspectClipboard(tooLong))
        assertTrue(harness.store.saved.isEmpty())
        assertTrue(harness.coordinator.state.value.items.isEmpty())
    }

    @Test
    fun `分享导入前没显式load也不会覆盖已有记录`() = runBlocking {
        val existing = ParcelRecord.create(
            platform = ParcelPlatform.TAOBAO,
            pickupCode = "0001",
            station = null,
            courier = null,
            atMillis = 1L,
        )
        val harness = Harness(ParcelLoad.Loaded(listOf(existing)))

        // 页面还没调 load() 就先收到系统分享：协调器必须先读回顾有记录再合并。
        assertEquals(
            PickupImportOutcome.Imported(added = 1, duplicates = 0),
            harness.coordinator.importSharedText("取件码：0002，请到南区驿站取件。"),
        )
        assertEquals(
            setOf("TAOBAO:0001", "TAOBAO:0002"),
            harness.store.saved.map { it.id }.toSet(),
        )
        assertEquals(2, harness.coordinator.state.value.items.size)
    }

    @Test
    fun `分享文本里的多个取件码一起导入并保留平台字段`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()

        val outcome = harness.coordinator.importSharedText(
            "取件码：1-2-3456、7-8-9012，请到北区快递驿站取件。",
        )
        assertEquals(PickupImportOutcome.Imported(added = 2, duplicates = 0), outcome)
        val items = harness.coordinator.state.value.items
        assertEquals(listOf("TAOBAO:1-2-3456", "TAOBAO:7-8-9012"), items.map { it.id })
        assertTrue(items.all { it.platform == ParcelPlatform.TAOBAO })
    }
}
