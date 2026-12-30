package edu.swun.aci.seat

import java.net.URI
import java.net.URLEncoder
import java.time.LocalDate

/** Browser navigation only. The provider/IdP set their own cookies; Hehe never forwards them. */
object SwunLibraryLogin {
    // Official institution selector: 西南民族大学图书馆 (21333), not 西南民族大学教学 (1865).
    private const val INSTITUTION_ENTRY = "https://unified-auth.chaoxing.com/login_auth/v2/swun/init"

    fun entry(roomId: Int, day: LocalDate): String {
        val destination = ChaoxingSeatEndpoints.entryUrl(roomId, day)
        val refer = URLEncoder.encode(destination, Charsets.UTF_8.name())
        return "$INSTITUTION_ENTRY?refer=$refer"
    }

    /** A landing page only triggers a real read; it never by itself means the student signed in. */
    fun isSeatReturn(url: String?): Boolean {
        val uri = runCatching { URI(url ?: return false) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(ChaoxingCookies.HOST, ignoreCase = true) &&
            (uri.port == -1 || uri.port == 443) && uri.rawUserInfo == null &&
            uri.rawPath?.trimEnd('/') == "/front/apps/seat/select"
    }
}
