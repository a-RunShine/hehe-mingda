package edu.swun.aci.app.probe

/**
 * Android 平台侧的**只属于平台层**的契约常量。
 *
 * 为什么这些要单独成一处：`:app:testDebugUnitTest` 跑在 JVM 上，拿不到
 * `CookieManager` 与真实 `NotificationChannel` 实例。把「前台服务类型」「唤醒锁标签」
 * 「探测节拍」这类**事实**抽成纯数据，才能在免真机的 CI 里守住它们。
 *
 * **这里不再有通知渠道表。** 旧版把渠道 ID 与重要性在本类里抄了第二份，
 * 单测断言的是这份副本，于是「把 NotificationHelper 的渠道 ID 改名」时测试全绿、
 * 真机上 `notify()` 落到一个不存在的渠道上。渠道常量与重要性的唯一真源是
 * [edu.swun.aci.app.notify.NotificationHelper]，测试直接测它。
 *
 * 同理，这里不再有 `mayClearCookie` / `COOKIE_CLEAR_SET` 这类纯转发 ——
 * 删掉并内联后复杂度并没有扩散，它们只是把 `AuthSessionCookies` 包了一层
 * （#72 §8 第 4 条：消灭仅服务测试的常量镜像壳）。
 */
object PlatformContracts {

    /** 前台服务类型与唤醒锁标签。 */
    const val FOREGROUND_SERVICE_TYPE = "specialUse"
    const val SPECIAL_USE_SUBTYPE_PROPERTY = "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
    const val WAKE_LOCK_TAG = "swun-aci:probe"

    /** 探测节拍：每 15 秒 1 轮共 4 轮（由 Kotlin 协程 delay 驱动，绝不用 JS setInterval）。 */
    const val PROBE_ROUNDS = 4
    const val PROBE_INTERVAL_MS = 15_000L

    /** 预约「2 分钟后」的锁屏探活测试。 */
    const val SCHEDULE_TEST_DELAY_MS = 2 * 60_000L
}
