package edu.swun.aci.signer

/**
 * 测试用教室表（**只在测试里存在**）。
 *
 * 生产侧的内置教室表已于 2026-12-01 删除（见 [RoomRegistry.builtIn]）：那 25 间教室带的是
 * 旧片区的 4 个点，偏 57~327m。但「教室表有内容时行为如何」这件事仍必须被测到 ——
 * 匹配、确认闸门、拒签、迁移都需要一张有内容的表，所以把它搬到这里，只做夹具。
 *
 * 坐标与 verified 保持删除前的原值，测试断言的数字不用跟着改。
 */
object SampleRooms {

    val rooms: List<RoomRule> = listOf(
        configured("BS-217", 30.567822, 103.97127, verified = true),
        configured("BS-224", 30.567822, 103.97127, verified = true),
        configured("BS-225", 30.567822, 103.97127, verified = true, jasdm = "BSJK0021"),
        configured("BS-226", 30.567822, 103.97127, verified = true),
        configured("BS-241", 30.567822, 103.97127, verified = true),
        configured("BS-329", 30.567822, 103.97127, verified = true),
        configured("BS-355", 30.567822, 103.97127, verified = true),
        configured("BW-102", 30.568142, 103.969406, verified = true),
        configured("BW-201", 30.568142, 103.969406, verified = true),
        configured("BW-210", 30.568142, 103.969406, verified = true),
        configured("BW-411", 30.568142, 103.969406, verified = true),
        configured("BX-109", 30.568142, 103.969406, verified = true),
        configured("BX-112", 30.568142, 103.969406, verified = true),
        configured("BX-201", 30.568142, 103.969406, verified = true),
        configured("BX-202", 30.568142, 103.969406, verified = true),
        configured("BX-210", 30.568142, 103.969406, verified = true),
        configured("BX-309", 30.568142, 103.969406, verified = true),
        configured("BX-310", 30.568142, 103.969406, verified = true, jasdm = "ASLX1310"),
        configured("H-204", 30.56483, 103.96864, verified = false),
        configured("H-302", 30.56483, 103.96864, verified = false),
        configured("M-205", 30.56483, 103.96864, verified = false),
        configured("M-207", 30.56483, 103.96864, verified = false),
        configured("M-222", 30.56483, 103.96864, verified = false),
        configured("群言堂", 30.564713, 103.969864, verified = false),
        configured("同辉堂", 30.564713, 103.969864, verified = false),
    )

    /** 有内容的注册表（默认兜底与生产一致：开启，指向旧 BW/BX 点）。 */
    fun registry(confirmed: Set<String> = emptySet()): RoomRegistry = RoomRegistry.of(
        rooms = rooms,
        fallback = FallbackRule(
            enabled = true,
            latitude = 30.568142,
            longitude = 103.969406,
            accuracy = 30,
        ),
        confirmedRooms = confirmed,
    )

    private fun configured(
        jasmc: String,
        latitude: Double,
        longitude: Double,
        verified: Boolean,
        jasdm: String = "",
    ): RoomRule.Configured = RoomRule.Configured(
        jasmc = jasmc,
        jasdm = jasdm,
        latitude = latitude,
        longitude = longitude,
        accuracy = 30,
        verified = verified,
    )
}
