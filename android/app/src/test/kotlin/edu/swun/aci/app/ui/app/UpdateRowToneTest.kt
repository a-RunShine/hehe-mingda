package edu.swun.aci.app.ui.app

import edu.swun.aci.app.update.UpdateCheckPhase
import edu.swun.aci.app.update.UpdateFetchFailure
import edu.swun.aci.app.update.UpdateManifest
import edu.swun.aci.app.update.UpdateUiState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 关于页「检查更新」行的文案 + 颜色投影（#361）。
 *
 * 五态 × 浅/深两套都在 JVM 上断言。此前同类断言只在 androidTest 里，
 * 而 CI 不编译、不运行 instrumentation 测试。
 */
class UpdateRowToneTest {

    private val palettes = listOf("浅色" to Palettes.Light, "深色" to Palettes.Dark)
    private val manifest = UpdateManifest(
        versionCode = 7,
        versionName = "0.2.0",
        notes = "修复若干问题",
        pageUrl = "https://example.test/release/7",
    )

    @Test
    fun `五态文案在深浅两套色板下一致`() {
        val cases = listOf(
            UpdateUiState() to "点此检查最新版本",
            UpdateUiState(phase = UpdateCheckPhase.CHECKING) to "检查中…",
            UpdateUiState(phase = UpdateCheckPhase.UP_TO_DATE) to "已是最新",
            UpdateUiState(phase = UpdateCheckPhase.FAILED) to "检查失败，点此重试",
            UpdateUiState(phase = UpdateCheckPhase.AVAILABLE, available = manifest)
                to "发现新版本 0.2.0",
        )
        for ((name, palette) in palettes) {
            for ((state, expected) in cases) {
                assertEquals(name, expected, updateRowTone(state, palette, nowMillis = 0L).label)
            }
        }
    }

    @Test
    fun `已是最新时按 lastCheckAtMillis 附相对时间`() {
        val now = 1_000_000_000L
        fun label(checkedAt: Long?) = updateRowTone(
            UpdateUiState(phase = UpdateCheckPhase.UP_TO_DATE, lastCheckAtMillis = checkedAt),
            Palettes.Light,
            nowMillis = now,
        ).label

        assertEquals("已是最新 · 刚刚检查", label(now - 30_000L))
        assertEquals("已是最新 · 5 分钟前检查", label(now - 5 * 60_000L))
        assertEquals("已是最新 · 2 小时前检查", label(now - 2 * 3_600_000L))
        assertEquals("已是最新 · 3 天前检查", label(now - 3 * 86_400_000L))
        assertEquals("已是最新", label(null))
    }

    @Test
    fun `失败时给出可重试的简短原因`() {
        val now = 1_000_000_000L
        fun label(reason: UpdateFetchFailure?) = updateRowTone(
            UpdateUiState(phase = UpdateCheckPhase.FAILED, failure = reason),
            Palettes.Light,
            nowMillis = now,
        ).label

        assertEquals("连接超时，点此重试", label(UpdateFetchFailure.TIMEOUT))
        assertEquals("当前无网络，点此重试", label(UpdateFetchFailure.NETWORK))
        assertEquals("检查失败，点此重试", label(UpdateFetchFailure.HTTP_STATUS))
        assertEquals("检查失败，点此重试", label(UpdateFetchFailure.PARSE))
        assertEquals("检查失败，点此重试", label(null))
    }

    @Test
    fun `状态行副标题保持中性色_不靠颜色单独表达`() {
        // DESIGN_STANDARDS §3/§4：状态必须有结果文字；失败红不铺在普通设置行上。
        val phases = listOf(
            UpdateCheckPhase.IDLE,
            UpdateCheckPhase.CHECKING,
            UpdateCheckPhase.UP_TO_DATE,
            UpdateCheckPhase.FAILED,
            UpdateCheckPhase.AVAILABLE,
        )
        for ((name, palette) in palettes) {
            for (phase in phases) {
                assertEquals(
                    "$name $phase",
                    palette.surface.ink3,
                    updateRowTone(
                        UpdateUiState(phase = phase, available = manifest),
                        palette,
                        nowMillis = 0L,
                    ).color,
                )
            }
        }
    }
}
