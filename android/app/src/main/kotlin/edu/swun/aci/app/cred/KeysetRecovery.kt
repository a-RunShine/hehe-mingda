package edu.swun.aci.app.cred

import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Keystore / Tink 主密钥坏了时，清掉坏 Keyset 并只重试一次。
 *
 * 第二次仍失败就把异常原样抛回去，调用方负责记日志，不能当成「没发生」。
 * 跟主密钥无关的异常（磁盘满、参数空）不该触发重建。
 */
class KeysetRecovery {

    fun <T> run(resetKeyset: () -> Unit, block: () -> T): T {
        return try {
            block()
        } catch (first: Exception) {
            if (!isCorruptKeyset(first)) throw first
            resetKeyset()
            try {
                block()
            } catch (retry: Exception) {
                throw retry
            }
        }
    }

    companion object {
        fun isCorruptKeyset(error: Throwable): Boolean {
            var current: Throwable? = error
            while (current != null) {
                if (current is GeneralSecurityException) return true
                val name = current.javaClass.name
                if (name.contains("GeneralSecurity") || name.contains("KeyStore") || name.contains("Keyset")) {
                    return true
                }
                if (current is IOException) {
                    val message = (current.message ?: "").lowercase()
                    if (message.contains("keyset") || message.contains("keystore") || message.contains("master key")) {
                        return true
                    }
                }
                current = current.cause
            }
            return false
        }
    }
}
