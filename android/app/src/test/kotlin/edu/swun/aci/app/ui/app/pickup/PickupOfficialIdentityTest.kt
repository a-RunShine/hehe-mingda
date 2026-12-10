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
 * 淘宝身份码卡片与官方网页桥梁的协调器行为（纯 JVM，#12）。
 *
 * 真实的 WebView 登录、滑块风控与条码 DOM 投影只能真机验证（ADR 0017 的验证门）；
 * 这一层只钉住「状态如何驱动卡片」与「身份码永远不会被写进包裹存储」。
 */
class PickupOfficialIdentityTest {

    private class FakeOfficialBridge(
        initial: OfficialIdentityCodeState = OfficialIdentityCodeState.Loading,
    ) : OfficialPickupWebBridge {
        private val flow = MutableStateFlow(initial)
        override val identityCode: StateFlow<OfficialIdentityCodeState> = flow.asStateFlow()

        var reloads: Int = 0
        var pauses: Int = 0
        var resumes: Int = 0
        var releases: Int = 0

        override fun reload() {
            reloads += 1
        }

        override fun onHostPaused() {
            pauses += 1
        }

        override fun onHostResumed() {
            resumes += 1
        }

        override fun release() {
            releases += 1
        }
    }

    private class FixedParcelStore : ParcelStore {
        var saveCalls: Int = 0
        var saved: List<ParcelRecord> = emptyList()

        override suspend fun load(): ParcelLoad = ParcelLoad.Absent

        override suspend fun save(records: List<ParcelRecord>): ParcelSaveResult {
            saveCalls += 1
            saved = records
            return ParcelSaveResult.Saved
        }

        override suspend fun clear(): ParcelClearResult = ParcelClearResult.Cleared
    }

    private class FixedCleaner : ScopedSessionCleaner {
        var calls: Int = 0

        override suspend fun clearPickupSessions(): ScopedSessionClearResult {
            calls += 1
            return ScopedSessionClearResult.Cleared
        }
    }

    private class Harness(
        bridge: OfficialPickupWebBridge = FakeOfficialBridge(),
    ) {
        val official: OfficialPickupWebBridge = bridge
        val store = FixedParcelStore()
        val cleaner = FixedCleaner()
        val coordinator = DefaultPickupCoordinator(
            store = store,
            sessionCleaner = cleaner,
            now = { 1_000L },
            officialBridge = bridge,
        )
    }

    @Test
    fun `出码就绪时点击卡片进入全屏大码_身份码字节不写入包裹存储`() = runBlocking {
        val bridge = FakeOfficialBridge(
            OfficialIdentityCodeState.Ready(byteArrayOf(0x7F, 0x11, 0x22)),
        )
        val harness = Harness(bridge)
        harness.coordinator.load()

        assertEquals(PickupIdentityTap.ZOOM_PROJECTED_BARCODE, harness.coordinator.identityTap())
        assertEquals(0, harness.store.saveCalls)
        assertTrue(harness.store.saved.isEmpty())
        assertEquals(0, harness.cleaner.calls)
    }

    @Test
    fun `未登录风控或投影失败时点击卡片打开官方网页`() {
        val fallbacks = listOf(
            OfficialIdentityCodeState.Loading,
            OfficialIdentityCodeState.LoginRequired,
            OfficialIdentityCodeState.ChallengeRequired,
            OfficialIdentityCodeState.ProjectionFailed("official-barcode-not-found"),
        )
        for (state in fallbacks) {
            val harness = Harness(FakeOfficialBridge(state))
            assertEquals(
                "状态 $state 应回落到官方网页",
                PickupIdentityTap.OPEN_OFFICIAL_WEB,
                harness.coordinator.identityTap(),
            )
        }
    }

    @Test
    fun `没有官方桥梁时也不把用户卡在无提示状态`() {
        val coordinator = DefaultPickupCoordinator(
            store = FixedParcelStore(),
            sessionCleaner = FixedCleaner(),
        )
        assertEquals(PickupIdentityTap.OPEN_OFFICIAL_WEB, coordinator.identityTap())
    }

    @Test
    fun `回前台满60秒通知官方网页重载_不足60秒不动`() {
        val harness = Harness()
        harness.coordinator.onHostPaused(1_000L)
        assertEquals(1, (harness.official as FakeOfficialBridge).pauses)

        assertFalse(harness.coordinator.onHostResumed(60_999L))
        assertEquals(0, (harness.official as FakeOfficialBridge).reloads)

        // 没有新的暂停记录时，再次回前台不应重载。
        assertFalse(harness.coordinator.onHostResumed(200_000L))

        harness.coordinator.onHostPaused(10_000L)
        assertTrue(harness.coordinator.onHostResumed(70_000L))
        assertEquals(1, (harness.official as FakeOfficialBridge).reloads)
        assertEquals(3, (harness.official as FakeOfficialBridge).resumes)
    }

    @Test
    fun `离开页面时释放官方网页桥`() {
        val harness = Harness()
        harness.coordinator.release()
        assertEquals(1, (harness.official as FakeOfficialBridge).releases)
    }

    @Test
    fun `一键清空后官方投影桥被复位_卡片不留上一手条码`() = runBlocking {
        val harness = Harness()
        harness.coordinator.load()
        harness.coordinator.clearAll()
        // Cookie 清理之后 reload：投影回到 Loading 再按登录态重出，不过期残留。
        assertEquals(1, (harness.official as FakeOfficialBridge).reloads)
    }

    @Test
    fun `导航白名单与外部scheme不变式仍然成立`() {
        assertEquals(
            PickupNavigationDecision.ALLOW,
            PickupCodePolicy.navigationDecision(PickupCodePolicy.TAOBAO_IDENTITY_URL),
        )
        assertEquals(
            PickupNavigationDecision.BLOCK_INSECURE,
            PickupCodePolicy.navigationDecision("http://page.cainiao.com/identity-code"),
        )
        assertEquals(
            PickupNavigationDecision.BLOCK_EXTERNAL_SCHEME,
            PickupCodePolicy.navigationDecision("taobao://m.taobao.com/tbopen/index.html"),
        )
        assertEquals(
            PickupNavigationDecision.BLOCK_EXTERNAL_SCHEME,
            PickupCodePolicy.navigationDecision("intent://scan/#Intent;scheme=taobao;end"),
        )
        assertEquals(
            PickupNavigationDecision.BLOCK_HOST_NOT_ALLOWED,
            PickupCodePolicy.navigationDecision("https://evil-cainiao.example/"),
        )
    }

    @Test
    fun `未实现待取件提取的桥梁默认诚实失败_不假装空列表`() = runBlocking {
        // #14 的真实实现在 TaobaoIdentityWebBridge；这里的假桥梁不覆盖提取，
        // 必须返回明确失败，避免调用方把「没实现」误当成「没有待取件」。
        val outcome = FakeOfficialBridge().extractPendingParcels()
        assertTrue(outcome is OfficialParcelExtraction.Failed)
        assertEquals(
            "官方网页桥梁未接入待取件提取",
            (outcome as OfficialParcelExtraction.Failed).reason,
        )
    }
}
