package edu.swun.aci.app.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EcardWebBridgeProfileTest {

    @Test
    fun parseSkipLoginProfile_readsCurSchoolIdAndInfoId() {
        val raw = """
            {
              "curSchoolId": "SCHOOL_DEMO_01",
              "infoId": "USER_DEMO_99",
              "campusType": 1
            }
        """.trimIndent()

        val parsed = EcardWebBridge.parseSkipLoginProfile(raw)
        assertEquals("SCHOOL_DEMO_01", parsed?.schoolId)
        assertEquals("USER_DEMO_99", parsed?.userId)
        assertEquals("1", parsed?.campusType)
    }

    @Test
    fun parseSkipLoginProfile_readsNestedSchoolInfoAndUserId() {
        val raw = """
            {
              "data": {
                "schoolInfo": { "schoolId": "SCHOOL_NESTED_02" },
                "userId": "UID_DEMO_02"
              }
            }
        """.trimIndent()

        val parsed = EcardWebBridge.parseSkipLoginProfile(raw)
        assertEquals("SCHOOL_NESTED_02", parsed?.schoolId)
        assertEquals("UID_DEMO_02", parsed?.userId)
        assertEquals("1", parsed?.campusType)
    }

    @Test
    fun parseSkipLoginProfile_returnsNullWhenSchoolIdMissingOrInvalidJson() {
        assertNull(EcardWebBridge.parseSkipLoginProfile(""))
        assertNull(EcardWebBridge.parseSkipLoginProfile("{invalid"))
        assertNull(EcardWebBridge.parseSkipLoginProfile("""{"infoId":"USER_ONLY"}"""))
    }
}
