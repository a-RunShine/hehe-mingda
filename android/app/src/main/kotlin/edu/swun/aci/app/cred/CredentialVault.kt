package edu.swun.aci.app.cred

import android.content.Context
import android.util.Log
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import edu.swun.aci.signer.CredentialCodec
import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.StoredCredential
import java.io.File

/**
 * 可选测试 CAS 账密的**本地加密存储**。
 *
 * 技术选择：Android Keystore 保管主密钥 + Google Tink AEAD。
 * 明确**不用** `androidx.security:security-crypto`：该类库已废弃（1.1.0 起），
 * 且在部分厂商 ROM 上 Keyset 损坏后会让应用直接崩溃 —— 一个「可选便利功能」
 * 不该有这种失败模式。
 *
 * 三条硬约束（ADR-0004）：
 *  1. 只在用户主动保存时落盘，不自动收集；
 *  2. 密码**绝不**进日志 / 通知 / 崩溃上报（本类只记异常类型）；
 *  3. 只有 [CredentialLoad.Corrupt] 才由调用方清掉废密文。CAS 拒绝（cred_rejected）、
 *     页面契约破裂和超时都保留密文；本轮只提交 1 次，下一轮还可以再试
 *     （ADR-0004，2026-11-30）。
 *
 * [load] 返回**三态**而不是可空值：密文在但解不开是异常，必须能被调用方识别成
 * 「凭据已损坏」并走告警，而不是伪装成「没存过」（CODING_STANDARDS 第 2 / 3 条）。
 * 编解码本身下沉到 [CredentialCodec]，纯函数，JVM 单测直接断言。
 */
class CredentialVault(private val context: Context) : edu.swun.aci.signer.CredentialVault {

    private val ciphertextFile: File
        get() = File(context.noBackupFilesDir, CRED_FILE_NAME)

    @Volatile
    private var aeadCache: Aead? = null

    private fun aead(): Aead = aeadCache ?: buildAead().also { aeadCache = it }

    private fun buildAead(): Aead {
        AeadConfig.register()
        val manager = AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, KEYSET_PREF_FILE)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
        return manager.keysetHandle.getPrimitive(Aead::class.java)
    }

    /**
     * 丢掉坏掉的 Keyset，下次 [buildAead] 会生成一套新的。
     *
     * 卸载重装、清数据或换机之后，Keystore 里的主密钥可能已经没了，
     * 而 SharedPreferences 里的 Keyset 还在。不丢掉它，保存会永远失败。
     *
     * 清理的必须是 Tink 真正读取的那个**配置文件**（[KEYSET_PREF_FILE]），不是
     * keyset 在文件里的**键名**（[KEYSET_NAME]）。两者传反过一次：Tink 的
     * `withSharedPref(context, keysetName, prefFileName)` 第二个参数才是文件名，
     * 清错文件会让恢复流程永远清不到坏 keyset。
     */
    private fun resetKeyset() {
        aeadCache = null
        try {
            context.getSharedPreferences(KEYSET_PREF_FILE, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        } catch (e: Exception) {
            Log.w(TAG, "清理 Keyset 失败：${e.javaClass.simpleName}")
        }
        try {
            val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore")
            keyStore.load(null)
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) keyStore.deleteEntry(MASTER_KEY_ALIAS)
        } catch (e: Exception) {
            Log.w(TAG, "删除主密钥失败：${e.javaClass.simpleName}")
        }
    }

    /**
     * 读取已保存的账密。
     *
     *  - 没有密文文件 -> [CredentialLoad.Absent]（首次运行，正常）
     *  - 有密文但解不开 -> [CredentialLoad.Corrupt]（换机 / 主密钥失效 / 密文半写坏）
     *  - 解开了但结构不符 -> [CredentialLoad.Corrupt]（写坏了）
     */
    override fun load(): CredentialLoad {
        if (!ciphertextFile.isFile) return CredentialLoad.Absent
        val plain = try {
            aead().decrypt(ciphertextFile.readBytes(), ASSOCIATED_DATA)
        } catch (e: Exception) {
            // 只记异常类型：异常消息里可能带密钥材料。
            Log.w(TAG, "读取已保存凭据失败（主密钥可能已失效）：${e.javaClass.simpleName}")
            return CredentialLoad.Corrupt(e.javaClass.simpleName)
        }
        val credential = CredentialCodec.decode(plain)
            ?: return CredentialLoad.Corrupt("malformed-payload")
        return CredentialLoad.Present(credential)
    }

    /**
     * 保存账密。空值拒绝写入（缺 password 的凭据等于没有）。
     *
     * 主密钥损坏时清掉坏 Keyset 并重试一次。第二次仍失败就返回 false，异常类型记进日志。
     */
    override fun save(username: String, password: String): Boolean {
        if (username.isBlank() || password.isEmpty()) return false
        val payload = CredentialCodec.encode(username, password)
        return try {
            val sealed = KeysetRecovery().run(::resetKeyset) {
                aead().encrypt(payload, ASSOCIATED_DATA)
            }
            ciphertextFile.writeBytes(sealed)
            true
        } catch (e: Exception) {
            Log.w(TAG, "保存凭据失败：${e.javaClass.simpleName}")
            false
        }
    }

    /** 清除已保存的账密（凭据被服务端拒绝、凭据损坏、或用户主动清除时调）。 */
    override fun clear() {
        try {
            if (ciphertextFile.exists()) ciphertextFile.delete()
        } catch (e: Exception) {
            Log.w(TAG, "清除凭据失败：${e.javaClass.simpleName}")
        }
    }

    override fun hasCredential(): Boolean = ciphertextFile.isFile

    private companion object {
        const val TAG = "CredentialVault"
        const val CRED_FILE_NAME = "cred.bin"

        /** Tink keyset 在 SharedPreferences 里的键名（`withSharedPref` 第一个字符串）。 */
        const val KEYSET_NAME = "swun_aci_cred_keyset"

        /** Tink keyset 所在的 SharedPreferences 文件名（`withSharedPref` 第二个字符串）。 */
        const val KEYSET_PREF_FILE = "master_key"
        const val MASTER_KEY_URI = "android-keystore://swun_aci_master_key"
        const val MASTER_KEY_ALIAS = "swun_aci_master_key"
        val ASSOCIATED_DATA = "swun-aci-cas-cred".toByteArray(Charsets.UTF_8)
    }
}
