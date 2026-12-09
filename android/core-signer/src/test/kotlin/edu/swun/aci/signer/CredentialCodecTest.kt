package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 凭据编解码与三态读取契约（评审 P1-2 / Standards H2 / CODING_STANDARDS #2 #3）。
 *
 * 核心判据：**「没存过」与「读不出来」必须是两个返回值**。压在同一个 null 上，
 * 换机后主密钥失效会被报告成「服务端拒绝了你的密码」，然后清掉用户正确的凭据。
 */
class CredentialCodecTest {

    @Test
    @DisplayName("编解码往返：含中文、引号、分隔符的账密都不变形")
    fun roundTrip() {
        val cases = listOf(
            "user" to "pass",
            "测试账号" to "密码含中文",
            "a=b;c" to "d:e,f",
            " quote\"single'" to "line\nbreak",
        )
        for ((user, pass) in cases) {
            val decoded = CredentialCodec.decode(CredentialCodec.encode(user, pass))
            assertEquals(StoredCredential(user, pass), decoded)
        }
    }

    @Test
    @DisplayName("截断 / 越界 / 空字节一律返回 null（调用方必须把它当 Corrupt，不是 Absent）")
    fun malformedPayloadsReturnNull() {
        val good = CredentialCodec.encode("user", "pass")
        assertNull(CredentialCodec.decode(ByteArray(0)))
        assertNull(CredentialCodec.decode(good.copyOf(good.size - 1)), "少一个字节应判为写坏")
        assertNull(CredentialCodec.decode(ByteArray(CredentialCodec.HEADER_BYTES)))
        // 长度字段被写成天文数字（截断的典型形态）
        val corrupted = good.copyOf()
        corrupted[0] = 0x7F
        corrupted[1] = 0xFF.toByte()
        assertNull(CredentialCodec.decode(corrupted))
    }

    @Test
    @DisplayName("三种读取结果彼此可区分（红证明：把它们当成同一个值就永远分不出来）")
    fun triStateIsDistinguishable() {
        val absent: CredentialLoad = CredentialLoad.Absent
        val corrupt: CredentialLoad = CredentialLoad.Corrupt("GeneralSecurityException")
        val present: CredentialLoad = CredentialLoad.Present(StoredCredential("u", "p"))

        assertFalse(absent is CredentialLoad.Present)
        assertFalse(corrupt is CredentialLoad.Present)
        assertTrue(present is CredentialLoad.Present)
        // Corrupt 必须带上原因：告警正文要能说清是「主密钥失效」还是「密文写坏」。
        assertTrue((corrupt as CredentialLoad.Corrupt).reason.isNotBlank())
    }

    @Test
    @DisplayName("StoredCredential.toString 绝不回显密码")
    fun toStringNeverLeaksPassword() {
        val secret = "super-secret-password"
        val text = StoredCredential("u", secret).toString()
        assertFalse(text.contains(secret), text)
        assertTrue(text.contains("REDACTED"), text)
    }
}
