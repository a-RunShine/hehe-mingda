package edu.swun.aci.app.ui.app.pickup

/**
 * 本地「包裹记录」的两态与平台标识。
 *
 * 状态严格只有两种：待取 / 已取。没有「在途」——在途是快递公司的运输事实，
 * 不是用户在本机确认过的取件事实，混进来会让顶部统计说谎。
 *
 * `platform` 现在只有淘宝，但记录与去重键都带上它；以后接入菜鸟、京东等平台时，
 * 同一个取件码在不同平台下不会被误合并。界面第一版仍只展示淘宝。
 */
enum class ParcelStatus {
    PENDING,
    PICKED_UP,
}

enum class ParcelPlatform {
    TAOBAO,
}

/**
 * 一条本机包裹记录。
 *
 * 取件码本身属于需要保护的数据：它只以密文落盘、只在用户点开时才显示明文，
 * 也绝不写日志或通知。`id` 由「平台 + 规范化取件码」派生，重装/重启后仍然稳定，
 * 因而重复导入能可靠去重。
 */
data class ParcelRecord(
    val id: String,
    val platform: ParcelPlatform,
    val pickupCode: String,
    val station: String?,
    val courier: String?,
    val status: ParcelStatus,
    val importedAtMillis: Long,
    val updatedAtMillis: Long,
) {
    companion object {
        /** 去重键：同平台、忽略空白后的取件码视为同一条记录。 */
        fun key(platform: ParcelPlatform, pickupCode: String): String =
            "${platform.name}:${ParcelCodes.normalize(pickupCode)}"

        fun create(
            platform: ParcelPlatform,
            pickupCode: String,
            station: String?,
            courier: String?,
            atMillis: Long,
        ): ParcelRecord {
            val normalized = ParcelCodes.normalize(pickupCode)
            return ParcelRecord(
                id = key(platform, normalized),
                platform = platform,
                pickupCode = normalized,
                station = station?.trim()?.takeIf { it.isNotEmpty() },
                courier = courier?.trim()?.takeIf { it.isNotEmpty() },
                status = ParcelStatus.PENDING,
                importedAtMillis = atMillis,
                updatedAtMillis = atMillis,
            )
        }
    }
}

/** 取件码的规范化与默认打码；纯函数，便于单测钉住。 */
object ParcelCodes {

    /** 去掉所有空白并转大写：`"1 - 2 - 3456"` 与 `"1-2-3456"` 得到同一个键。 */
    fun normalize(raw: String): String =
        raw.filterNot { it.isWhitespace() }.uppercase()

    /**
     * 默认打码：数字换成圆点，保留连字符结构。
     *
     * `"1-2-3456"` → `"•-•-••••"`。保留分隔结构只是为了让用户看出「这是一串
     * 分组码」，不泄露任何一位数字。
     */
    fun mask(code: String): String = buildString {
        for (ch in normalize(code)) {
            append(if (ch.isDigit()) '•' else ch)
        }
    }
}
