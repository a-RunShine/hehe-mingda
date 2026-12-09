package edu.swun.aci.signer

/**
 * 已保存的 CAS 账密（**明文只活在内存里**，落盘一律走 AEAD 密文）。
 *
 * [toString] 被覆写成不回显密码：这个类的实例会经过日志、异常信息与调试器，
 * 任何一处漏打都会把用户密码写进 logcat。
 */
data class StoredCredential(val username: String, val password: String) {
    override fun toString(): String = "StoredCredential(username=" + username + ", password=<REDACTED>)"
}

/**
 * 读取本地凭据的**三态**结果。
 *
 * 为什么必须是三态（CODING_STANDARDS 第 2 / 3 条）：原先 [CredentialVault.load]
 * 把「首次运行没存过」与「密文在但解不开（换机后 Keystore 主密钥失效）」压成同一个
 * `null`，调用方只能猜，于是「主密钥丢了」被报告成「服务端拒绝了你的密码」并顺手
 * 删档——用户按提示去改密码，而真正的处置是重新保存一次凭据。
 *
 *  - [Absent]：没存过。正常状态，提示用户「尚未保存凭据」即可。
 *  - [Present]：读出来了，可用。
 *  - [Corrupt]：密文在但读不出来。**异常**：必须高优告警 + 清掉废密文，绝不伪装成被拒。
 */
sealed class CredentialLoad {
    data object Absent : CredentialLoad()
    data class Present(val credential: StoredCredential) : CredentialLoad()
    data class Corrupt(val reason: String) : CredentialLoad()
}

/**
 * 明文账密与密文字节之间的编解码。**纯函数**，无 Android 依赖，可在 JVM 上直接断言。
 *
 * 帧格式：`[userLen:int32][user:utf8][passLen:int32][pass:utf8]`（大端）。
 * 两段各带长度前缀，是为了避免「粘贴内容里含分隔符」把用户名与密码切错。
 */
object CredentialCodec {

    /** 头两段长度字段的字节数：userLen + passLen。 */
    const val HEADER_BYTES: Int = 8

    fun encode(username: String, password: String): ByteArray {
        val userBytes = username.toByteArray(Charsets.UTF_8)
        val passBytes = password.toByteArray(Charsets.UTF_8)
        val out = ByteArray(HEADER_BYTES + userBytes.size + passBytes.size)
        writeInt(out, 0, userBytes.size)
        userBytes.copyInto(out, 4)
        writeInt(out, 4 + userBytes.size, passBytes.size)
        passBytes.copyInto(out, 8 + userBytes.size)
        return out
    }

    /**
     * 解码。返回 `null` = **结构不符**（长度字段越界 / 字节不足）。
     *
     * 注意调用方必须把 `null` 当成 [CredentialLoad.Corrupt]，不能当成「没存过」：
     * 长度字段坏掉说明密文本身被截断或写坏，重试一万次也读不出来。
     */
    fun decode(bytes: ByteArray): StoredCredential? {
        if (bytes.size < HEADER_BYTES) return null
        val userLen = readInt(bytes, 0)
        // 空用户名 / 空密码不是「一份凭据」：`save()` 也拒绝写这种值。全零的 8 字节块
        // 恰好能通过「长度字段自洽」这一关，所以必须在这里显式挡掉。
        if (userLen <= 0 || 4 + userLen + 4 > bytes.size) return null
        val passLen = readInt(bytes, 4 + userLen)
        if (passLen <= 0 || HEADER_BYTES + userLen + passLen > bytes.size) return null
        val user = String(bytes, 4, userLen, Charsets.UTF_8)
        val pass = String(bytes, 8 + userLen, passLen, Charsets.UTF_8)
        if (user.isBlank() || pass.isEmpty()) return null
        return StoredCredential(user, pass)
    }

    private fun writeInt(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 24 and 0xFF).toByte()
        target[offset + 1] = (value ushr 16 and 0xFF).toByte()
        target[offset + 2] = (value ushr 8 and 0xFF).toByte()
        target[offset + 3] = (value and 0xFF).toByte()
    }

    private fun readInt(source: ByteArray, offset: Int): Int =
        (source[offset].toInt() and 0xFF shl 24) or
            (source[offset + 1].toInt() and 0xFF shl 16) or
            (source[offset + 2].toInt() and 0xFF shl 8) or
            (source[offset + 3].toInt() and 0xFF)
}
