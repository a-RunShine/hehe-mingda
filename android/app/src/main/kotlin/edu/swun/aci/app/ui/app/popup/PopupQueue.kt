package edu.swun.aci.app.ui.app.popup

/** 当前弹窗 + 排队中的请求。空态是两者都为空。 */
data class PopupQueueState<T : PopupItem>(
    val current: T? = null,
    val waiting: List<T> = emptyList(),
) {
    val isEmpty: Boolean get() = current == null && waiting.isEmpty()
}

/**
 * 纯排队状态机：一次只开一张；同对象就地更新；不同对象排队；阻塞优先；关闭后推进下一条。
 *
 * 不碰 Compose，不碰协程，可以在 JVM 单测里直接驱动。
 *
 * 两个取舍写在这里，免得以后被当成 bug：
 * - **阻塞替换普通弹窗时，被替换的那张直接丢弃**，不回到队尾。规格只承诺「阻塞优先、
 *   不允许两层模态」；让被顶掉的普通弹窗稍后自己冒出来，会在用户处理完阻塞后突然弹一张
 *   过期内容，比丢掉更难解释。
 * - **同一个对象始终就地更新，即使新请求是阻塞、旧的是普通**。「同对象更新」优先于
 *   优先级规则，否则同一张签到失败卡会因为一次阻塞级刷新被拆成两张。
 */
object PopupQueue {

    /** 展示一个请求；同一对象更新当前这张，不新增窗口。 */
    fun <T : PopupItem> show(state: PopupQueueState<T>, request: T): PopupQueueState<T> {
        val current = state.current
        if (current == null) return state.copy(current = request)
        if (current.objectId == request.objectId) return state.copy(current = request)

        if (request.priority == PopupPriority.BLOCKING && current.priority == PopupPriority.NORMAL) {
            return state.copy(
                current = request,
                waiting = state.waiting
                    .withoutObject(request.objectId)
                    .sortedBy(::blockingFirst),
            )
        }

        val existing = state.waiting.indexOfFirst { it.objectId == request.objectId }
        val waiting = if (existing >= 0) {
            // 同一对象已在排队：原地替换，不因内容更新而改变先后。
            state.waiting.toMutableList().apply { this[existing] = request }
        } else {
            state.waiting + request
        }
        return state.copy(waiting = waiting.sortedBy(::blockingFirst))
    }

    /**
     * 只更新已经在队列里的同一对象；对象不在队列里时返回 null（不凭空创建弹窗）。
     */
    fun <T : PopupItem> update(state: PopupQueueState<T>, request: T): PopupQueueState<T>? {
        if (state.current?.objectId == request.objectId) {
            return state.copy(current = request)
        }
        val index = state.waiting.indexOfFirst { it.objectId == request.objectId }
        if (index < 0) return null
        return state.copy(
            waiting = state.waiting.toMutableList()
                .apply { this[index] = request }
                .sortedBy(::blockingFirst),
        )
    }

    /**
     * 关闭当前弹窗（[objectId] 为空表示关当前这张）并推进下一条。
     * 重复关闭、关闭一个不存在的对象都不改变状态，也不会越界。
     */
    fun <T : PopupItem> dismiss(state: PopupQueueState<T>, objectId: String? = null): PopupQueueState<T> {
        val current = state.current ?: return state
        if (objectId != null && current.objectId != objectId) {
            // 关的是排队中的对象：只移除它，当前这张不动。
            val waiting = state.waiting.withoutObject(objectId)
            return if (waiting.size == state.waiting.size) state else state.copy(waiting = waiting)
        }
        return PopupQueueState(
            current = state.waiting.firstOrNull(),
            waiting = state.waiting.drop(1),
        )
    }

    private fun <T : PopupItem> List<T>.withoutObject(objectId: String): List<T> =
        filterNot { it.objectId == objectId }

    /** 阻塞请求排在普通请求之前；同优先级内部顺序由稳定排序保持。 */
    private fun blockingFirst(item: PopupItem): Int =
        if (item.priority == PopupPriority.BLOCKING) 0 else 1
}
