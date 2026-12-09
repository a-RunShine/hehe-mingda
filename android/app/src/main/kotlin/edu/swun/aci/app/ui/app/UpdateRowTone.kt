package edu.swun.aci.app.ui.app

import androidx.compose.ui.graphics.Color
import edu.swun.aci.app.update.UpdateCheckPhase
import edu.swun.aci.app.update.UpdateUiState

/**
 * 关于页「检查更新」行的唯一投影：状态 -> 副行文案 + 颜色（#361）。
 *
 * 原来 `phase` 在 `MeSubPage` 里被两个 `when` 各判一次（文案一个、颜色一个），
 * 而唯一断言在 CI 不跑的 androidTest 里。这里收成一个纯函数，JVM 单测按
 * 五态 × 浅/深两套直接断言。
 *
 * 颜色按 `DESIGN_STANDARDS.md` §3/§4 取中性色：状态已经由结果文字表达
 * （「检查失败，稍后再试」/「发现新版本 X」），不再把失败红铺在普通设置行上；
 * 「有新版本」由版本行的状态色与文字共同表达。
 */
internal data class UpdateRowTone(
    val label: String,
    val color: Color,
)

internal fun updateRowTone(update: UpdateUiState, palette: AppPalette): UpdateRowTone {
    val label = when (update.phase) {
        UpdateCheckPhase.CHECKING -> "检查中…"
        UpdateCheckPhase.FAILED -> "检查失败，稍后再试"
        UpdateCheckPhase.UP_TO_DATE -> "已是最新"
        UpdateCheckPhase.AVAILABLE,
        UpdateCheckPhase.IDLE,
        -> update.available?.let { "发现新版本 ${it.versionName}" } ?: "点此检查最新版本"
    }
    return UpdateRowTone(label = label, color = palette.ink3)
}
