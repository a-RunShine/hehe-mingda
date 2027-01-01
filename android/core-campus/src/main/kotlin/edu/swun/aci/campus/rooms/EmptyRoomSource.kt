package edu.swun.aci.campus.rooms

import java.time.Instant

/**
 * 空闲教室来源端口。生产实现走 `CampusSession(JWXT)`；测试注入固定记录。
 *
 * 来源负责三件**与报文形状绑定**的事：翻页（正方 `queryModel.currentPage/showCount`）、
 * 把楼栋代码映射成中文名、把教室字段拆成 [EmptyRoomRecord]。本模块只消费合并后的
 * 记录，缓存、新鲜度与四态在 [CachedEmptyRoomsReadout] 里统一处理。
 */
fun interface EmptyRoomSource {
    suspend fun fetch(query: EmptyRoomQuery): EmptyRoomFetch
}

/** 一次取数的结局。失败是返回值，不抛异常。 */
sealed interface EmptyRoomFetch {

    /** 成功。`records` 为空表示「确实一间都空着」，是正常数据。 */
    data class Ok(val records: List<EmptyRoomRecord>) : EmptyRoomFetch

    /** 还没同步过（没有可用会话或从未拉取）。 */
    data object NotSynced : EmptyRoomFetch

    /** 会话 / 验证失效。 */
    data object SessionExpired : EmptyRoomFetch

    /** 网络或接口失败。 */
    data class TransportFailed(val detail: String = "") : EmptyRoomFetch

    /** 响应字段、记录或者分页不完整，不能作为已确认空列表/数量。 */
    data class Corrupt(val detail: String) : EmptyRoomFetch
}

/** 缓存键：按校区、日期、节次分开；换条件不串数据。 */
data class EmptyRoomKey(
    val campus: Campus,
    val date: java.time.LocalDate,
    val slot: SlotRange,
)

/** 一条带时间戳的缓存。 */
data class CachedEmptyRoomBoard(
    val board: EmptyRoomBoard,
    val storedAt: Instant,
)

/** 缓存端口。生产实现落 DataStore / 文件；测试用 [MemoryEmptyRoomCache]。 */
interface EmptyRoomCache {
    fun read(key: EmptyRoomKey): CachedEmptyRoomBoard?
    fun write(key: EmptyRoomKey, board: EmptyRoomBoard, at: Instant)
}

/** 进程内缓存。只给测试与尚未接入持久层的装配使用。 */
class MemoryEmptyRoomCache : EmptyRoomCache {

    private val entries = mutableMapOf<EmptyRoomKey, CachedEmptyRoomBoard>()

    override fun read(key: EmptyRoomKey): CachedEmptyRoomBoard? = entries[key]

    override fun write(key: EmptyRoomKey, board: EmptyRoomBoard, at: Instant) {
        entries[key] = CachedEmptyRoomBoard(board, at)
    }
}
