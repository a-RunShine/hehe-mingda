package edu.swun.aci.seat

import java.net.URI
import java.net.URLDecoder
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SwunLibraryLoginTest {
    @Test
    fun `school institution entry preserves room and date through one query decode`() {
        val route = URI(SwunLibraryLogin.entry(12611, LocalDate.of(2027, 1, 2)))
        assertEquals("https", route.scheme)
        assertEquals("unified-auth.chaoxing.com", route.host)
        assertEquals("/login_auth/v2/swun/init", route.path)
        assertTrue(route.rawQuery.startsWith("refer="))
        assertFalse(route.rawQuery.contains("&"))
        val dest = URLDecoder.decode(route.rawQuery.removePrefix("refer="), "UTF-8")
        assertEquals("https://office.chaoxing.com/front/apps/seat/select?id=12611&day=2027-01-02", dest)
        assertTrue(SwunLibraryLogin.isSeatReturn(dest))
    }

    @Test
    fun `intermediate and unrelated pages do not trigger seat session probe`() {
        listOf(null, "not a URL", "https://authserver.swun.edu.cn/authserver/login",
            "https://unified-auth.chaoxing.com/login_auth/v2/cas/swun/index",
            "https://passport2.chaoxing.com/login", "https://office.chaoxing.com/error",
            "http://office.chaoxing.com/front/apps/seat/select",
            "https://office.chaoxing.com.example.org/front/apps/seat/select",
            "https://office.chaoxing.com:444/front/apps/seat/select").forEach {
            assertFalse(SwunLibraryLogin.isSeatReturn(it), it)
        }
    }
}
