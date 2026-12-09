package edu.swun.aci.signer.session

import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.ReloginResult
import edu.swun.aci.signer.StoredCredential

/**
 * 站点驱动的内部 seam：会话的恢复策略只认这四个动作。
 *
 * 生产适配器（WebView / HTTP）与测试脚本各实现一份；摄像头、CookieManager、CAS 表单
 * 细节全部留在适配器里。这个接口**只对 `:core-signer` 内部与它的测试可见**，不下发
 * 给 `:core-campus` / `:core-clockin`。
 */
internal interface SiteDriver {

    suspend fun warmUp(): SiteReadiness

    suspend fun execute(request: SiteRequest): SiteResponse

    /** 只清本站点白名单里的认证 Cookie，不碰瑞数通行证，也不碰其他站点。 */
    suspend fun clearAuthCookies(): CookieClearOutcome

    /** 用本机凭据做唯一一次 CAS 表单提交。 */
    suspend fun relogin(credential: StoredCredential): ReloginResult
}
