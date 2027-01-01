package edu.swun.aci.campus.rooms

import edu.swun.aci.campus.CampusReadouts
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import java.time.Duration
import java.time.Instant

/**
 * 空闲教室的默认只读实现：缓存新鲜度 + 来源四态收敛。
 *
 * 不变式：
 * - TTL 内 → `Fresh`；超过 TTL → `Stale(value, age)`，**绝不把旧数据当新数据**；
 * - 来源成功但结果为空 → `Fresh(empty)`，**绝不把空列表当没数据**；
 * - 来源没同步 / 会话失效 / 传输失败 → 各自的 `Missing` / `Failed`，不伪装成空列表；
 * - 只有 `query.forceRefresh` 才绕过缓存；刷新失败保留旧缓存，不清成空。
 */
class CachedEmptyRoomsReadout(
    private val source: EmptyRoomSource,
    private val cache: EmptyRoomCache = MemoryEmptyRoomCache(),
    private val ttl: Duration = DEFAULT_TTL,
) : CampusReadouts {

    override suspend fun emptyRooms(query: EmptyRoomQuery, now: Instant): Readout<EmptyRoomBoard> {
        val key = EmptyRoomKey(query.campus, query.date, query.slot)
        if (!query.forceRefresh) {
            val cached = cache.read(key)
            if (cached != null) {
                val age = Duration.between(cached.storedAt, now)
                // 时钟回拨时 age 为负：按刚写入处理，不把未来时间戳报成 Stale。
                if (age.isNegative || age <= ttl) return Readout.Fresh(cached.board)
                return Readout.Stale(cached.board, age)
            }
        }
        return when (val fetched = source.fetch(query)) {
            is EmptyRoomFetch.Ok -> {
                val board = EmptyRoomBoard.of(query.campus, query.date, query.slot, fetched.records)
                cache.write(key, board, now)
                Readout.Fresh(board)
            }
            EmptyRoomFetch.NotSynced -> Readout.Missing(ReadoutReason.NO_DATA)
            EmptyRoomFetch.SessionExpired -> Readout.Failed(ReadoutReason.SESSION)
            is EmptyRoomFetch.TransportFailed -> Readout.Failed(ReadoutReason.TRANSPORT)
            is EmptyRoomFetch.Corrupt -> Readout.Failed(ReadoutReason.CORRUPT)
        }
    }

    companion object {
        /** 空教室变化不快，10 分钟内直接复用；超过就标「数据较旧」等用户刷新。 */
        val DEFAULT_TTL: Duration = Duration.ofMinutes(10)
    }
}
