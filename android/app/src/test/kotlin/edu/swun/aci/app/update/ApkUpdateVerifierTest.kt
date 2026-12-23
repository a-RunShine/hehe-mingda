package edu.swun.aci.app.update

import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkUpdateVerifierTest {

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun matchingHashCaseInsensitivePasses() {
        val payload = "hello apk payload".toByteArray()
        val expected = sha256(payload).uppercase()
        val result = ApkUpdateVerifier.verifyStream(ByteArrayInputStream(payload), expected)
        assertTrue(result is ApkVerifyResult.Verified)
        assertEquals(expected.lowercase(), (result as ApkVerifyResult.Verified).sha256)
    }

    @Test
    fun tamperedPayloadIsRejected() {
        val original = "original apk".toByteArray()
        val tampered = "tampered apk".toByteArray()
        val expected = sha256(original)
        val result = ApkUpdateVerifier.verifyStream(ByteArrayInputStream(tampered), expected)
        assertTrue(result is ApkVerifyResult.Rejected)
    }

    @Test
    fun blankOrInvalidExpectedHashIsRejected() {
        val payload = "payload".toByteArray()
        assertTrue(ApkUpdateVerifier.verifyStream(ByteArrayInputStream(payload), null) is ApkVerifyResult.Rejected)
        assertTrue(ApkUpdateVerifier.verifyStream(ByteArrayInputStream(payload), "") is ApkVerifyResult.Rejected)
        assertTrue(ApkUpdateVerifier.verifyStream(ByteArrayInputStream(payload), "abc") is ApkVerifyResult.Rejected)
    }

    @Test
    fun verifyFileWorksAndRejectsMissingFile() {
        val tmp = File.createTempFile("apk-verify-test-", ".apk")
        try {
            val payload = "file-bytes-123".toByteArray()
            tmp.writeBytes(payload)
            assertTrue(ApkUpdateVerifier.verifyFile(tmp, sha256(payload)) is ApkVerifyResult.Verified)
            tmp.delete()
            assertTrue(ApkUpdateVerifier.verifyFile(tmp, sha256(payload)) is ApkVerifyResult.Rejected)
        } finally {
            tmp.delete()
        }
    }
}
