package edu.swun.aci.campus

import java.time.Duration
import java.time.Instant
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import edu.swun.aci.campus.rooms.EmptyRoomQuery

/**
 * 只读数据的四态。UI 只按这四态决定文案与动作，不自己推算新鲜度。
 *
 * - [Fresh]：TTL 内的数据；
 * - [Stale]：有数据但超过 TTL，界面必须标注「数据较旧」并给刷新入口；
 * - [Missing]：还没有数据（不是「数据为空」）；
 * - [Failed]：取数失败。失败与空列表是两件事，不能互相冒充。
 */
sealed class Readout<out T> {
    data class Fresh<T>(val value: T) : Readout<T>()
    data class Stale<T>(val value: T, val age: Duration) : Readout<T>()
    data class Missing<T>(val reason: ReadoutReason) : Readout<T>()
    data class Failed<T>(val reason: ReadoutReason) : Readout<T>()
}

/** A successful transport is not proof that the payload belongs to this request. */
fun <T> Readout<T>.requireMatchingScope(reason: ReadoutReason = ReadoutReason.CORRUPT,
    matches: (T) -> Boolean): Readout<T> = when (this) {
    is Readout.Fresh -> if (matches(value)) this else Readout.Failed(reason)
    is Readout.Stale -> if (matches(value)) this else Readout.Failed(reason)
    is Readout.Missing, is Readout.Failed -> this
}

/** 为什么没有数据 / 为什么失败。每一种对应不同的用户动作。 */
enum class ReadoutReason {
    /** 还没同步过。动作是「重新同步」。 */
    NO_DATA,

    /** 不在校历范围内（校历等能力使用）。 */
    OUT_OF_SEMESTER,

    /** 会话 / 验证失效。动作是统一验证卡。 */
    SESSION,

    /** 网络或接口失败。动作是重试。 */
    TRANSPORT,

    /** 本地缓存损坏：显式失败，不回退旧数据。 */
    CORRUPT,
}

/**
 * 校园只读工具的统一接口。四个能力共享同一套新鲜度语义，按来源拆成四个 source。
 *
 * 当前只有空闲教室走这个接口（[emptyRooms]）；校车 / 成绩 / 校历在后续票里分别以
 * `BusReadouts` / `ScoresReadout` / `CalendarBoardBuilder` 落地，**没有**实现本接口。
 * 等四个能力真的需要同一套装配时再收进来，避免为单一实现提前造 seam。
 */
interface CampusReadouts {

    /**
     * 查询某校区、某天、某节次范围的空闲教室。
     *
     * [now] 由调用方传入：模块内不读墙钟，缓存新鲜度与测试都靠它。
     */
    suspend fun emptyRooms(query: EmptyRoomQuery, now: Instant): Readout<EmptyRoomBoard>
}
