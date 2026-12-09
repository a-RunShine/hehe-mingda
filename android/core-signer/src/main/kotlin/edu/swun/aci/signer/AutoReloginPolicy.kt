package edu.swun.aci.signer

/**
 * 「自动重登是否启用」的**可持久化契约**。
 *
 * Slice 0 里这个开关恒为开启（还没有设置页），但它必须**存在一个落点**：
 * 熔断之后系统要说得出「已停用自动重登」这件事，而不是只在日志里念一句
 * 「没成功」。没有落点的后果是 Slice 2 接上开关时会误以为这套语义已经实现。
 *
 * 为什么是常量而非可变状态：Slice 0 没有任何持久化存储（DataStore 属于 Slice 2），
 * 一个「内存里改了、重启就回去」的开关比没有开关更危险 —— 它看起来有效。
 *
 * **2026-11-30 / `#91` 起 Android 不再使用这个 object**：Android 侧的自动重登没有
 * 可持久化熔断（一次超时 / 一次验证码不得让用户一整天失去值守），用户开关直接读
 * [SignerConfig.autoReloginEnabled]。本 object 只剩 `cloud/` 的 Python 无人值守脚本
 * 语义与 [ReloginContractTest] 的契约断言在用 —— 不要在 Android 生产路径上引用它。
 */
object AutoReloginPolicy {

    /** Slice 0：恒为开启。Slice 2 接设置页时改为从 DataStore 读取。 */
    const val ENABLED: Boolean = true

    /**
     * 熔断后的停用语义（写进告警正文，让用户知道下一步该做什么）。
     *
     * 措辞刻意分成两件事：「这份凭据不再自动使用」+「需要人工登录一次」。
     * 把它们合成一句「自动重登失败」会让用户以为是网络问题，然后等着它自己好。
     */
    fun stoppedNotice(): String =
        "自动重登已停用（本次熔断后不再自动尝试），请人工登录一次并在应用内重新保存测试凭据。"
}
