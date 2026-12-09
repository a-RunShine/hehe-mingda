package edu.swun.aci.signer

/** 安全写入展示性日事件：吞掉非取消异常，避免日志写失败阻断值守或导致重复提交。 */
internal suspend fun safeAppendDailyEvent(
    stateStore: StateStore,
    event: DailyEvent,
) {
    try {
        stateStore.appendDailyEvent(event)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
    }
}
