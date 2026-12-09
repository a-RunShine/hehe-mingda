package edu.swun.aci.app.ui.app

import edu.swun.aci.app.update.UpdateCheckPhase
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
            UpdateUiState(phase = UpdateCheckPhase.FAILED) to "检查失败，稍后再试",
            UpdateUiState(phase = UpdateCheckPhase.AVAILABLE, available = manifest)
                to "发现新版本 0.2.0",
        )
        for ((name, palette) in palettes) {
            for ((state, expected) in cases) {
                assertEquals(name, expected, updateRowTone(state, palette).label)
            }
        }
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
                    palette.ink3,
                    updateRowTone(
                        UpdateUiState(phase = phase, available = manifest),
                        palette,
                    ).color,
                )
            }
        }
    }
}
