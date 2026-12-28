package edu.swun.aci.seat

/** 超星会话端口：是否已有 Cookie（粗判）与按白名单清理。 */
interface ChaoxingSessionPort {
    fun hasCookie(): Boolean
    fun clear(): ChaoxingClearOutcome
}

/**
 * 超星会话的默认实现：把 Cookie 容器端口（[ChaoxingCookieJar]）接到会话操作上。
 *
 * 生产由 App 侧 `CookieManager` 实现 [ChaoxingCookieJar]；测试用内存实现。
 */
class ChaoxingSession(private val jar: ChaoxingCookieJar) : ChaoxingSessionPort {

    override fun hasCookie(): Boolean = ChaoxingCookieCleaner.hasAnyCookie(jar)

    override fun clear(): ChaoxingClearOutcome = ChaoxingCookieCleaner.clear(jar)
}
