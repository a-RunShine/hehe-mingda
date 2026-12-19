package edu.swun.aci.app.ui.app

import androidx.compose.ui.graphics.Color
import edu.swun.aci.app.update.UpdateCheckPhase
import edu.swun.aci.app.update.UpdateFetchFailure
import edu.swun.aci.app.update.UpdateUiState

/**
 * 关于页「检查更新」行的唯一投影：状态 -> 副行文案 + 颜色（#361）。
 *
 * 原来 `phase` 在 `MeSubPage` 里被两个 `when` 各判一次（文案一个、颜色一个），
 * 而唯一断言在 CI 不跑的 androidTest 里。这里收成一个纯函数，JVM 单测按
 * 五态 × 浅/深两套直接断言。
 *
 * 颜色按 `DESIGN_STANDARDS.md` §3/§4 取中性色：状态已经由结果文字表达
 * （「检查超时，点此重试」/「发现新版本 X」），不再把失败红铺在普通设置行上；
 * 「有新版本」由版本行的状态色与文字共同表达。
 */
internal data class UpdateRowTone(
    val label: String,
    val color: Color,
)

internal fun updateRowTone(
    update: UpdateUiState,
    palette: AppPalette,
    nowMillis: Long = System.currentTimeMillis(),
): UpdateRowTone {
    val label = when (update.phase) {
        UpdateCheckPhase.CHECKING -> "检查中…"
        UpdateCheckPhase.FAILED -> failedLabel(update.failure)
        UpdateCheckPhase.UP_TO_DATE -> relativeCheckLabel(nowMillis, update.lastCheckAtMillis)
        UpdateCheckPhase.AVAILABLE,
        UpdateCheckPhase.IDLE,
        -> update.available?.let { "发现新版本 ${it.versionName}" } ?: "点此检查最新版本"
    }
    return UpdateRowTone(label = label, color = palette.surface.ink3)
}

internal fun failedLabel(reason: UpdateFetchFailure?): String = when (reason) {
    UpdateFetchFailure.TIMEOUT -> "连接超时，点此重试"
    UpdateFetchFailure.NETWORK -> "当前无网络，点此重试"
    UpdateFetchFailure.HTTP_STATUS,
    UpdateFetchFailure.PARSE,
    null,
    -> "检查失败，点此重试"
}

/** 「已是最新」附一句相对时间；没有成功检查记录时只写「已是最新」。 */
internal fun relativeCheckLabel(nowMillis: Long, lastCheckAtMillis: Long?): String {
    if (lastCheckAtMillis == null) return "已是最新"
    val elapsed = (nowMillis - lastCheckAtMillis).coerceAtLeast(0L)
    val suffix = when {
        elapsed < 60_000L -> "刚刚检查"
        elapsed < 3_600_000L -> "${elapsed / 60_000L} 分钟前检查"
        elapsed < 86_400_000L -> "${elapsed / 3_600_000L} 小时前检查"
        else -> "${elapsed / 86_400_000L} 天前检查"
    }
    return "已是最新 · $suffix"
}
