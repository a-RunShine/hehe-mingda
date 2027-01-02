package edu.swun.aci.app.update

/**
 * 检查更新的纯时间 / 版本判定（#361）。
 *
 * 所有函数只吃显式传入的「现在」与已记录时间，不读墙钟、不读磁盘，
 * 所以 15 分钟节流、7 天冷却与版本比较都能在 JVM 单测里直接断言。
 */
object UpdateCheckPolicy {

    /** 冷启动检查间隔：15 分钟内不重复请求。 */
    const val CHECK_INTERVAL_MILLIS: Long = 15L * 60L * 1000L

    /** 「以后再说」冷却期：同一版本 7 天内不再主动弹。 */
    const val SNOOZE_INTERVAL_MILLIS: Long = 7L * 24L * 60L * 60L * 1000L

    /** 以 `versionCode` 比较新旧；`versionName` 只用于展示。 */
    fun isNewer(remoteVersionCode: Int, currentVersionCode: Int): Boolean =
        remoteVersionCode > currentVersionCode

    /** 冷启动是否需要发请求：从没检查过，或距上次检查已满 15 分钟。 */
    fun isColdStartDue(nowMillis: Long, lastCheckAtMillis: Long?): Boolean {
        if (lastCheckAtMillis == null) return true
        return nowMillis < lastCheckAtMillis || nowMillis - lastCheckAtMillis >= CHECK_INTERVAL_MILLIS
    }

    /** 该版本是否仍在「以后再说」冷却期内。冷却只作用于同一个版本。 */
    fun isSnoozed(
        nowMillis: Long,
        versionCode: Int,
        snoozedVersionCode: Int?,
        snoozedAtMillis: Long?,
    ): Boolean {
        if (snoozedVersionCode == null || snoozedVersionCode != versionCode) return false
        if (snoozedAtMillis == null) return false
        return nowMillis >= snoozedAtMillis && nowMillis - snoozedAtMillis < SNOOZE_INTERVAL_MILLIS
    }
}
