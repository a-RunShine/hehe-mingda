package edu.swun.aci.app.update

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** APK 完整性校验结果。 */
sealed interface ApkVerifyResult {
    data class Verified(val sha256: String) : ApkVerifyResult
    data class Rejected(val reason: String, val actualSha256: String? = null) : ApkVerifyResult
}

/**
 * 纯 JVM APK SHA-256 校验器：
 * 流式计算下载文件的 SHA-256，与 `expectedSha256` 忽略大小写精确比对；
 * 缺失、格式非法、读取失败或不匹配一律 fail-closed 返回 [ApkVerifyResult.Rejected]。
 */
object ApkUpdateVerifier {

    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private const val BUFFER_SIZE = 64 * 1024

    fun verifyFile(file: File, expectedSha256: String?): ApkVerifyResult {
        val expected = normalizeExpected(expectedSha256)
            ?: return ApkVerifyResult.Rejected("缺少合法的 SHA-256 校验值")
        if (!file.isFile) {
            return ApkVerifyResult.Rejected("安装包文件不存在")
        }
        return try {
            file.inputStream().use { verifyStream(it, expected) }
        } catch (e: Exception) {
            ApkVerifyResult.Rejected("读取安装包失败：${e.message ?: e::class.java.simpleName}")
        }
    }

    fun verifyStream(input: InputStream, expectedSha256: String?): ApkVerifyResult {
        val expected = normalizeExpected(expectedSha256)
            ?: return ApkVerifyResult.Rejected("缺少合法的 SHA-256 校验值")
        val actual = sha256Hex(input)
        return if (actual.equals(expected, ignoreCase = true)) {
            ApkVerifyResult.Verified(actual)
        } else {
            ApkVerifyResult.Rejected(
                reason = "安装包校验失败，请重新下载",
                actualSha256 = actual,
            )
        }
    }

    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun normalizeExpected(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        return trimmed.takeIf { SHA256_REGEX.matches(it) }?.lowercase()
    }
}
