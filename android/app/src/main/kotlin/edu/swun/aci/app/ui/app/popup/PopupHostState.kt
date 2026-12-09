package edu.swun.aci.app.ui.app.popup

/**
 * 宿主的两项即时状态：正在渲染谁、是否可见。
 *
 * 队列在 dismiss 的瞬间就推进了，但退场动画还要 180ms，所以「渲染谁」和
 * 「控制器里的当前是谁」会短暂不一致。这个状态机把那段不一致写成纯逻辑，
 * 让「退场未完成时同一对象又被 show」这类路径能在 JVM 单测里直接钉住。
 */
internal data class PopupHostState<T : PopupItem>(
    val rendered: T? = null,
    val visible: Boolean = false,
)

internal object PopupHostStateMachine {

    /**
     * `controller.current` 变化后，宿主应立即落到的新状态。
     *
     * - **首次展示**：渲染新请求并可见；
     * - **同一对象更新**：换上最新内容并保持 / 恢复可见。这里也覆盖
     *   「退场动画还没走完、同一个对象又被 show」——此时旧状态是
     *   `rendered != null && visible == false`，必须把 `visible` 设回 true，
     *   否则弹窗会停在「仍是 current 但看不见」，后续 show 也无法正常进场；
     * - **不同对象 / 关闭**：先置为不可见，保留旧的 `rendered` 让退场动画画完；
     *   等动画结束后宿主再推进到新请求或清空。
     */
    fun <T : PopupItem> onCurrentChange(
        state: PopupHostState<T>,
        next: T?,
    ): PopupHostState<T> = when {
        state.rendered == null -> if (next == null) state else PopupHostState(next, visible = true)
        next != null && next.objectId == state.rendered.objectId ->
            PopupHostState(next, visible = true)
        else -> state.copy(visible = false)
    }
}
